package app.olauncher.service

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.olauncher.data.Prefs
import app.olauncher.data.SavedNotificationDatabase
import android.util.Log

class TerminalNotificationListenerService : NotificationListenerService() {

    sealed class ReplyResult {
        data class Success(val record: NotificationRecord, val message: String) : ReplyResult()
        data class Failure(val error: String) : ReplyResult()
    }

    data class NotificationRecord(
        val id: Int,
        val key: String,
        val appLabel: String,
        val packageName: String,
        val title: String,
        val text: String,
        val time: Long,
        val canReply: Boolean = false,
        val replyAction: Notification.Action? = null,
        val remoteInput: RemoteInput? = null
    )

    companion object {
        const val TAG = "TerminalNotif"
        const val ACTION_TERMINAL_NOTIFICATION = "app.olauncher.TERMINAL_NOTIFICATION"
        const val EXTRA_ID = "extra_id"
        const val EXTRA_APP_LABEL = "extra_app_label"
        const val EXTRA_PACKAGE_NAME = "extra_package_name"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_POST_TIME = "extra_post_time"
        const val EXTRA_CAN_REPLY = "extra_can_reply"
        const val EXTRA_KEY = "extra_key"

        var instance: TerminalNotificationListenerService? = null
        var liveNotificationCallback: ((record: NotificationRecord) -> Unit)? = null
        val recentHistory = mutableListOf<NotificationRecord>()
        private var notificationIdCounter = 0

        fun getNextNotificationId(): Int {
            synchronized(recentHistory) {
                return ++notificationIdCounter
            }
        }

        fun getLatestRepliableRecord(): NotificationRecord? {
            synchronized(recentHistory) {
                return recentHistory.lastOrNull { it.canReply }
            }
        }

        fun getRecordById(id: Int): NotificationRecord? {
            synchronized(recentHistory) {
                return recentHistory.firstOrNull { it.id == id }
            }
        }

        fun getAllRepliableRecords(): List<NotificationRecord> {
            synchronized(recentHistory) {
                return recentHistory.filter { it.canReply }
            }
        }

        fun extractReplyAction(notification: Notification): Pair<Notification.Action, RemoteInput>? {
            val actions = notification.actions ?: return null

            // 1. Semantic action SEMANTIC_ACTION_REPLY with free-form text input (Android 9+)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                for (action in actions) {
                    if (action.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY) {
                        val freeFormInput = action.remoteInputs?.firstOrNull { it.allowFreeFormInput }
                        if (freeFormInput != null) {
                            return Pair(action, freeFormInput)
                        }
                    }
                }
            }

            // 2. Direct free-form RemoteInput (WhatsApp, Telegram, Signal, Messages, Discord, Slack)
            for (action in actions) {
                val remoteInputs = action.remoteInputs ?: continue
                for (remoteInput in remoteInputs) {
                    if (remoteInput.allowFreeFormInput) {
                        return Pair(action, remoteInput)
                    }
                }
            }

            return null
        }

        fun sendReply(context: Context, id: Int?, message: String): ReplyResult {
            val cleanMsg = message.trim()
            if (cleanMsg.isEmpty()) {
                return ReplyResult.Failure("Reply message cannot be empty.")
            }

            val record = synchronized(recentHistory) {
                if (id != null) {
                    recentHistory.firstOrNull { it.id == id }
                } else {
                    recentHistory.lastOrNull { it.canReply }
                }
            }

            if (record == null) {
                return if (id != null) {
                    ReplyResult.Failure("Notification #$id not found in recent history. Type 'notif history' to view active notifications.")
                } else {
                    ReplyResult.Failure("No repliable notifications found in recent history.")
                }
            }

            if (!record.canReply) {
                return ReplyResult.Failure("Notification #${record.id} (${record.appLabel}) does not support inline quick replies.")
            }

            // Simulated test notification reply
            if (record.packageName == "app.olauncher.test") {
                return ReplyResult.Success(record, cleanMsg)
            }

            // Attempt to locate live action from active notifications
            var actionToUse = record.replyAction
            var remoteInputToUse = record.remoteInput

            val activeService = instance
            if (activeService != null) {
                try {
                    val activeNotifications = activeService.activeNotifications
                    val matchSbn = activeNotifications?.firstOrNull { it.key == record.key }
                        ?: activeNotifications?.firstOrNull { it.packageName == record.packageName }

                    if (matchSbn != null) {
                        val extracted = extractReplyAction(matchSbn.notification)
                        if (extracted != null) {
                            actionToUse = extracted.first
                            remoteInputToUse = extracted.second
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to query activeNotifications: ${e.message}")
                }
            }

            if (actionToUse == null || remoteInputToUse == null) {
                return ReplyResult.Failure("Quick reply action is no longer active for #${record.id} (${record.appLabel}).")
            }

            return try {
                val fillInIntent = Intent()
                val bundle = Bundle()
                bundle.putCharSequence(remoteInputToUse.resultKey, cleanMsg)
                RemoteInput.addResultsToIntent(arrayOf(remoteInputToUse), fillInIntent, bundle)
                fillInIntent.putExtra(remoteInputToUse.resultKey, cleanMsg)

                actionToUse.actionIntent.send(context, 0, fillInIntent)
                Log.i(TAG, "Reply sent successfully to ${record.appLabel} (${record.packageName}) for #${record.id}: '$cleanMsg'")
                ReplyResult.Success(record, cleanMsg)
            } catch (e: Exception) {
                Log.e(TAG, "Failed sending reply intent to ${record.appLabel}: ${e.message}", e)
                ReplyResult.Failure("Failed to send reply to ${record.appLabel}: ${e.localizedMessage ?: e.message}")
            }
        }

        fun ensureServiceBound(context: Context) {
            val appCtx = context.applicationContext
            Thread {
                val component = ComponentName(appCtx, TerminalNotificationListenerService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    try {
                        requestRebind(component)
                        Log.d(TAG, "requestRebind triggered for $component")
                        return@Thread
                    } catch (e: Exception) {
                        Log.e(TAG, "requestRebind failed: ${e.message}")
                    }
                }
                try {
                    val pm = appCtx.packageManager
                    pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                    pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                    Log.d(TAG, "Component enabled state cycled to force system bind")
                } catch (e: Exception) {
                    Log.e(TAG, "Component cycle failed: ${e.message}")
                }
            }.start()
        }
    }

    // Cache of recent notification signatures -> timestamp to prevent duplicates across updates
    private val recentNotifications = mutableMapOf<String, Long>()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return

        val packageName = sbn.packageName ?: return
        if (packageName == applicationContext.packageName) return

        val notification = sbn.notification ?: return

        // 1. Filter ongoing notifications (persistent background services, music, pedometer, etc.)
        if (sbn.isOngoing || (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) {
            Log.d(TAG, "Filtered ongoing notification from $packageName (flags=${notification.flags})")
            return
        }

        // 2. Filter Android notification group summaries (e.g. "2 new messages" or account headers)
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) {
            Log.d(TAG, "Filtered group summary from $packageName")
            return
        }

        val extras = notification.extras ?: return

        val title = (extras.getCharSequence(Notification.EXTRA_TITLE)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG))?.toString()?.trim() ?: ""

        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT))?.toString()?.trim() ?: ""

        if (title.isBlank() && text.isBlank()) {
            Log.d(TAG, "Filtered blank notification from $packageName")
            return
        }

        val now = System.currentTimeMillis()

        // 3. Robust content deduplication: clean up entries older than 3 minutes
        recentNotifications.entries.removeIf { now - it.value > 180_000L }

        // Deduplicate notifications with identical package, title, and body within 60 seconds
        val contentSignature = "$packageName|$title|$text"
        val lastSeen = recentNotifications[contentSignature]
        if (lastSeen != null && (now - lastSeen) < 60_000L) {
            Log.d(TAG, "Filtered duplicate notification within 60s: $contentSignature")
            return
        }
        recentNotifications[contentSignature] = now

        val pm = packageManager
        val appLabel = try {
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        } catch (e: Exception) {
            packageName
        }

        val postTime = if (sbn.postTime > 0) sbn.postTime else now

        val replyPair = extractReplyAction(notification)
        val canReply = replyPair != null
        val id = if (canReply) getNextNotificationId() else 0
        val sbnKey = sbn.key ?: "$packageName:${if (id > 0) id else postTime}"

        val record = NotificationRecord(
            id = id,
            key = sbnKey,
            appLabel = appLabel,
            packageName = packageName,
            title = title,
            text = text,
            time = postTime,
            canReply = canReply,
            replyAction = replyPair?.first,
            remoteInput = replyPair?.second
        )

        // 4. PERSIST ALL NOTIFICATIONS TO DATABASE (default enabled)
        val prefs = Prefs(applicationContext)
        if (prefs.saveAllNotifications) {
            SavedNotificationDatabase.getInstance(applicationContext).save(record)
        }

        // 5. Check if terminal live feed is enabled
        if (!prefs.terminalNotificationsEnabled) {
            Log.d(TAG, "Saved notification to DB, but terminal live stream is disabled")
            return
        }

        // 6. Filter by selected apps if user configured an app allowlist for live feed
        val allowedApps = prefs.terminalNotificationApps
        if (allowedApps.isNotEmpty() && !allowedApps.contains(packageName)) {
            Log.d(TAG, "Filtered unallowed app for live feed: $packageName (allowed: $allowedApps)")
            return
        }

        Log.i(TAG, "Intercepted notification ${if (id > 0) "#$id" else ""}: [$appLabel ($packageName)] '$title': '$text' (canReply=$canReply)")

        synchronized(recentHistory) {
            recentHistory.add(record)
            if (recentHistory.size > 50) {
                recentHistory.removeAt(0)
            }
        }

        // 7. Send to live callback if launcher is active, OR send broadcast if in background (never both)
        val callback = liveNotificationCallback
        if (callback != null) {
            Log.d(TAG, "Dispatching to live callback in HomeFragment")
            callback.invoke(record)
        } else {
            Log.d(TAG, "Launcher not foregrounded; dispatching ACTION_TERMINAL_NOTIFICATION broadcast")
            val intent = Intent(ACTION_TERMINAL_NOTIFICATION).apply {
                setPackage(applicationContext.packageName)
                putExtra(EXTRA_ID, id)
                putExtra(EXTRA_KEY, sbnKey)
                putExtra(EXTRA_APP_LABEL, appLabel)
                putExtra(EXTRA_PACKAGE_NAME, packageName)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_POST_TIME, postTime)
                putExtra(EXTRA_CAN_REPLY, canReply)
            }
            sendBroadcast(intent)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        Log.i(TAG, "onListenerConnected: TerminalNotificationListenerService is successfully BOUND and LISTENING")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance == this) instance = null
        Log.w(TAG, "onListenerDisconnected: TerminalNotificationListenerService was disconnected. Attempting rebind...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                requestRebind(ComponentName(this, TerminalNotificationListenerService::class.java))
            } catch (e: Exception) {
                Log.e(TAG, "requestRebind on disconnected failed: ${e.message}")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance == this) instance = null
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
    }
}
