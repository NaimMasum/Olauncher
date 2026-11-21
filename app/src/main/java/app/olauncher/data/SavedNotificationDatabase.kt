package app.olauncher.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import app.olauncher.service.TerminalNotificationListenerService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SavedNotification(
    val dbId: Long = 0,
    val replyId: Int = 0,
    val key: String = "",
    val appLabel: String = "",
    val packageName: String = "",
    val title: String = "",
    val text: String = "",
    val timestamp: Long = 0L,
    val canReply: Boolean = false
) {
    fun getFormattedDateTime(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        return sdf.format(Date(if (timestamp > 0) timestamp else System.currentTimeMillis()))
    }

    fun getShortTime(): String {
        val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
        return sdf.format(Date(if (timestamp > 0) timestamp else System.currentTimeMillis()))
    }
}

class SavedNotificationDatabase private constructor(private val context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val TAG = "SavedNotifDb"
        private const val DATABASE_NAME = "terminal_saved_notifications.db"
        private const val DATABASE_VERSION = 1

        const val TABLE_NAME = "notifications"
        const val COL_ID = "_id"
        const val COL_REPLY_ID = "reply_id"
        const val COL_KEY = "notif_key"
        const val COL_APP_LABEL = "app_label"
        const val COL_PACKAGE_NAME = "package_name"
        const val COL_TITLE = "title"
        const val COL_TEXT = "text"
        const val COL_TIMESTAMP = "timestamp"
        const val COL_CAN_REPLY = "can_reply"

        @Volatile
        private var INSTANCE: SavedNotificationDatabase? = null

        fun getInstance(context: Context): SavedNotificationDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SavedNotificationDatabase(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        val sql = """
            CREATE TABLE $TABLE_NAME (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_REPLY_ID INTEGER DEFAULT 0,
                $COL_KEY TEXT,
                $COL_APP_LABEL TEXT,
                $COL_PACKAGE_NAME TEXT,
                $COL_TITLE TEXT,
                $COL_TEXT TEXT,
                $COL_TIMESTAMP INTEGER,
                $COL_CAN_REPLY INTEGER DEFAULT 0
            )
        """.trimIndent()
        db.execSQL(sql)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_notif_time ON $TABLE_NAME ($COL_TIMESTAMP DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_notif_pkg ON $TABLE_NAME ($COL_PACKAGE_NAME)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Migration logic for future schema changes
    }

    fun save(record: TerminalNotificationListenerService.NotificationRecord): Long {
        return try {
            val db = writableDatabase

            val now = if (record.time > 0) record.time else System.currentTimeMillis()
            val fifteenSecAgo = now - 15_000L

            // Deduplicate: check if same package, title, and text was saved within 15 seconds
            val cursor = db.query(
                TABLE_NAME,
                arrayOf(COL_ID),
                "$COL_PACKAGE_NAME = ? AND $COL_TITLE = ? AND $COL_TEXT = ? AND $COL_TIMESTAMP > ?",
                arrayOf(record.packageName, record.title, record.text, fifteenSecAgo.toString()),
                null, null, null, "1"
            )
            val exists = cursor.use { it.moveToFirst() }
            if (exists) {
                return -1L
            }

            val values = ContentValues().apply {
                put(COL_REPLY_ID, record.id)
                put(COL_KEY, record.key)
                put(COL_APP_LABEL, record.appLabel)
                put(COL_PACKAGE_NAME, record.packageName)
                put(COL_TITLE, record.title)
                put(COL_TEXT, record.text)
                put(COL_TIMESTAMP, now)
                put(COL_CAN_REPLY, if (record.canReply) 1 else 0)
            }
            val insertId = db.insert(TABLE_NAME, null, values)
            if (insertId > 0) {
                appendToFileLog(record, now)
            }
            insertId
        } catch (e: Exception) {
            Log.e(TAG, "Error saving notification: ${e.message}", e)
            -1L
        }
    }

    private fun appendToFileLog(record: TerminalNotificationListenerService.NotificationRecord, time: Long) {
        try {
            val home = File(context.filesDir, "home")
            if (!home.exists()) home.mkdirs()
            val logFile = File(home, "notifications.log")
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val timeStr = sdf.format(Date(time))
            val replyTag = if (record.canReply) " [REPLY]" else ""
            val titlePart = if (record.title.isNotBlank()) "${record.title}: " else ""
            val line = "[$timeStr] [${record.appLabel}]$replyTag $titlePart${record.text}\n"
            logFile.appendText(line)
        } catch (e: Exception) {
            Log.w(TAG, "Error appending to file log: ${e.message}")
        }
    }

    fun getAll(limit: Int = 50, offset: Int = 0): List<SavedNotification> {
        return try {
            val db = readableDatabase
            val cursor = db.query(
                TABLE_NAME,
                null,
                null,
                null,
                null,
                null,
                "$COL_TIMESTAMP DESC",
                "$offset, $limit"
            )
            cursorToNotifications(cursor)
        } catch (e: Exception) {
            Log.e(TAG, "Error querying all notifications: ${e.message}")
            emptyList()
        }
    }

    fun search(query: String, limit: Int = 50): List<SavedNotification> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return getAll(limit)
        return try {
            val db = readableDatabase
            val pattern = "%$trimmed%"
            val cursor = db.query(
                TABLE_NAME,
                null,
                "$COL_APP_LABEL LIKE ? OR $COL_TITLE LIKE ? OR $COL_TEXT LIKE ? OR $COL_PACKAGE_NAME LIKE ?",
                arrayOf(pattern, pattern, pattern, pattern),
                null,
                null,
                "$COL_TIMESTAMP DESC",
                limit.toString()
            )
            cursorToNotifications(cursor)
        } catch (e: Exception) {
            Log.e(TAG, "Error searching notifications: ${e.message}")
            emptyList()
        }
    }

    fun getByPackage(packageOrLabel: String, limit: Int = 50): List<SavedNotification> {
        val trimmed = packageOrLabel.trim()
        if (trimmed.isEmpty()) return getAll(limit)
        return try {
            val db = readableDatabase
            val pattern = "%$trimmed%"
            val cursor = db.query(
                TABLE_NAME,
                null,
                "$COL_PACKAGE_NAME = ? OR $COL_PACKAGE_NAME LIKE ? OR $COL_APP_LABEL LIKE ?",
                arrayOf(trimmed, pattern, pattern),
                null,
                null,
                "$COL_TIMESTAMP DESC",
                limit.toString()
            )
            cursorToNotifications(cursor)
        } catch (e: Exception) {
            Log.e(TAG, "Error querying package notifications: ${e.message}")
            emptyList()
        }
    }

    fun getCount(): Long {
        return try {
            val db = readableDatabase
            val cursor = db.rawQuery("SELECT COUNT(*) FROM $TABLE_NAME", null)
            cursor.use {
                if (it.moveToFirst()) it.getLong(0) else 0L
            }
        } catch (e: Exception) {
            0L
        }
    }

    fun clearAll(): Int {
        return try {
            val db = writableDatabase
            db.delete(TABLE_NAME, null, null)
        } catch (e: Exception) {
            Log.e(TAG, "Error clearing notifications: ${e.message}")
            0
        }
    }

    fun deleteById(dbId: Long): Boolean {
        return try {
            val db = writableDatabase
            db.delete(TABLE_NAME, "$COL_ID = ?", arrayOf(dbId.toString())) > 0
        } catch (e: Exception) {
            false
        }
    }

    fun exportToFile(targetFile: File): Int {
        return try {
            targetFile.parentFile?.mkdirs()
            val all = getAll(limit = 10000)
            targetFile.bufferedWriter().use { writer ->
                writer.write("=== Saved Notifications Log (${all.size} entries) ===\n")
                writer.write("Exported: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())}\n\n")
                for (n in all) {
                    val replyTag = if (n.canReply) " [REPLIABLE]" else ""
                    writer.write("[${n.getFormattedDateTime()}] [${n.appLabel}]${replyTag}\n")
                    if (n.title.isNotBlank()) {
                        writer.write("  Title: ${n.title}\n")
                    }
                    if (n.text.isNotBlank()) {
                        writer.write("  Text:  ${n.text}\n")
                    }
                    writer.write("  Pkg:   ${n.packageName}\n\n")
                }
            }
            all.size
        } catch (e: Exception) {
            Log.e(TAG, "Error exporting notifications: ${e.message}", e)
            -1
        }
    }

    private fun cursorToNotifications(cursor: Cursor): List<SavedNotification> {
        val list = mutableListOf<SavedNotification>()
        cursor.use {
            val idIdx = it.getColumnIndex(COL_ID)
            val replyIdIdx = it.getColumnIndex(COL_REPLY_ID)
            val keyIdx = it.getColumnIndex(COL_KEY)
            val appLabelIdx = it.getColumnIndex(COL_APP_LABEL)
            val pkgIdx = it.getColumnIndex(COL_PACKAGE_NAME)
            val titleIdx = it.getColumnIndex(COL_TITLE)
            val textIdx = it.getColumnIndex(COL_TEXT)
            val timeIdx = it.getColumnIndex(COL_TIMESTAMP)
            val replyIdx = it.getColumnIndex(COL_CAN_REPLY)

            while (it.moveToNext()) {
                val dbId = if (idIdx >= 0) it.getLong(idIdx) else 0L
                val replyId = if (replyIdIdx >= 0) it.getInt(replyIdIdx) else 0
                val key = if (keyIdx >= 0) it.getString(keyIdx) ?: "" else ""
                val appLabel = if (appLabelIdx >= 0) it.getString(appLabelIdx) ?: "" else ""
                val pkg = if (pkgIdx >= 0) it.getString(pkgIdx) ?: "" else ""
                val title = if (titleIdx >= 0) it.getString(titleIdx) ?: "" else ""
                val text = if (textIdx >= 0) it.getString(textIdx) ?: "" else ""
                val time = if (timeIdx >= 0) it.getLong(timeIdx) else 0L
                val canReply = if (replyIdx >= 0) it.getInt(replyIdx) == 1 else false

                list.add(
                    SavedNotification(
                        dbId = dbId,
                        replyId = replyId,
                        key = key,
                        appLabel = appLabel,
                        packageName = pkg,
                        title = title,
                        text = text,
                        timestamp = time,
                        canReply = canReply
                    )
                )
            }
        }
        return list
    }
}
