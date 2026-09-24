package app.olauncher.ui.terminal

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.graphics.Color
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import android.Manifest
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.util.Log
import app.olauncher.service.TerminalNotificationListenerService
import app.olauncher.BuildConfig
import app.olauncher.data.AppModel
import app.olauncher.data.Prefs
import app.olauncher.helper.openAppInfo
import app.olauncher.helper.openSearch
import app.olauncher.helper.openUrl
import app.olauncher.helper.uninstall
import org.json.JSONArray
import org.json.JSONObject
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class TerminalCommandHandler(
    private val context: Context,
    private val prefs: Prefs,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        fun onAddLog(item: TerminalLogItem)
        fun onClearLogs()
        fun onLaunchApp(app: AppModel.App)
        fun onThemeChanged(theme: TerminalTheme)
        fun onSwitchLauncherMode(terminalMode: Boolean)
        fun onOpenSettings()
        fun getInstalledApps(): List<AppModel.App>
        fun onPinnedAppsChanged()
        fun onPathChanged(displayPath: String)
        fun onRunningStateChanged(isRunning: Boolean)
        fun onRequestPermissions(permissions: Array<String>)
    }

    private var currentWorkingDir: File = getDefaultDirectory()
    private var previousDirectory: File? = null

    private val commandHistory = ArrayList<String>()
    private var historyIndex = -1

    private val shellExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentProcess: Process? = null

    private fun getDefaultDirectory(): File {
        val home = File(context.filesDir, "home")
        if (!home.exists()) {
            home.mkdirs()
        }
        return home
    }

    fun getDisplayPath(): String {
        val path = currentWorkingDir.absolutePath
        val homePath = getDefaultDirectory().absolutePath
        val filesPath = context.filesDir.absolutePath
        return when {
            path == homePath -> "~"
            path.startsWith("$homePath/") -> "~" + path.removePrefix(homePath)
            path == filesPath -> "~"
            path.startsWith("$filesPath/") -> "~" + path.removePrefix(filesPath)
            path == "/sdcard" || path == "/storage/emulated/0" -> "/sdcard"
            path.startsWith("/storage/emulated/0/") -> path.replaceFirst("/storage/emulated/0", "/sdcard")
            else -> path
        }
    }

    fun getPromptText(): CharSequence {
        val theme = TerminalTheme.fromId(prefs.terminalTheme)
        val ssb = SpannableStringBuilder()

        val userPart = "naim@android:"
        val pathPart = getDisplayPath()
        val symbolPart = "$ "

        val startUser = ssb.length
        ssb.append(userPart)
        ssb.setSpan(
            ForegroundColorSpan(theme.promptColor),
            startUser,
            ssb.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        val startPath = ssb.length
        ssb.append(pathPart)
        ssb.setSpan(
            ForegroundColorSpan(theme.pathColor),
            startPath,
            ssb.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        val startSymbol = ssb.length
        ssb.append(symbolPart)
        ssb.setSpan(
            ForegroundColorSpan(theme.promptColor),
            startSymbol,
            ssb.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        return ssb
    }

    fun getInitialBanner(): List<TerminalLogItem> {
        val banner = mutableListOf<TerminalLogItem>()
        banner.add(TerminalLogItem("==========================================", TerminalItemType.BANNER))
        banner.add(TerminalLogItem("Welcome Naim", TerminalItemType.SUCCESS))
        banner.add(TerminalLogItem("term_lunch Linux Terminal", TerminalItemType.BANNER))
        banner.add(TerminalLogItem("Type 'help' for commands, type app name, or run shell tools.", TerminalItemType.OUTPUT))

        val batteryLevel = getBatteryPercentage()
        val appsCount = callbacks.getInstalledApps().size
        banner.add(TerminalLogItem("Dir: ${getDisplayPath()} | Battery: $batteryLevel% | Apps: $appsCount", TerminalItemType.BANNER))
        banner.add(TerminalLogItem("Engine: Android Native Shell (/system/bin/sh)", TerminalItemType.BANNER))
        banner.add(TerminalLogItem("------------------------------------------", TerminalItemType.BANNER))
        return banner
    }

    fun getPreviousCommand(): String? {
        if (commandHistory.isEmpty()) return null
        if (historyIndex > 0) {
            historyIndex--
        } else if (historyIndex == -1) {
            historyIndex = commandHistory.size - 1
        }
        return commandHistory.getOrNull(historyIndex)
    }

    fun getNextCommand(): String? {
        if (commandHistory.isEmpty()) return null
        if (historyIndex < commandHistory.size - 1) {
            historyIndex++
            return commandHistory[historyIndex]
        } else {
            historyIndex = commandHistory.size
            return ""
        }
    }

    fun sendCtrlC() {
        if (currentProcess != null) {
            try {
                currentProcess?.destroyForcibly()
                callbacks.onAddLog(TerminalLogItem("^C", TerminalItemType.ERROR))
            } catch (e: Exception) {
                e.printStackTrace()
            }
            currentProcess = null
            callbacks.onRunningStateChanged(false)
        } else {
            callbacks.onAddLog(TerminalLogItem("^C", TerminalItemType.OUTPUT))
        }
    }

    fun addNotification(record: TerminalNotificationListenerService.NotificationRecord) {
        val item = formatNotificationItem(
            id = record.id,
            time = record.time,
            appLabel = record.appLabel,
            packageName = record.packageName,
            title = record.title,
            text = record.text,
            canReply = record.canReply
        )
        callbacks.onAddLog(item)
    }

    fun addNotification(
        appLabel: String,
        packageName: String,
        title: String,
        text: String,
        time: Long
    ) {
        val item = formatNotificationItem(0, time, appLabel, packageName, title, text, false)
        callbacks.onAddLog(item)
    }

    fun addNotificationLog(message: String) {
        callbacks.onAddLog(TerminalLogItem(message, TerminalItemType.NOTIFICATION))
    }

    fun formatNotificationItem(
        time: Long,
        appLabel: String,
        packageName: String,
        title: String,
        text: String
    ): TerminalLogItem {
        return formatNotificationItem(0, time, appLabel, packageName, title, text, false)
    }

    fun formatNotificationItem(
        id: Int,
        time: Long,
        appLabel: String,
        packageName: String,
        title: String,
        text: String,
        canReply: Boolean
    ): TerminalLogItem {
        val theme = TerminalTheme.fromId(prefs.terminalTheme)
        val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        val timeStr = timeFormat.format(Date(time))
        val ssb = SpannableStringBuilder()

        // 1. Time bracket: [10:45]
        val tOpen = "["
        ssb.append(tOpen)
        ssb.setSpan(ForegroundColorSpan(theme.secondaryColor), ssb.length - tOpen.length, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        ssb.append(timeStr)
        ssb.setSpan(ForegroundColorSpan(Color.parseColor("#8BE9FD")), ssb.length - timeStr.length, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        val tClose = "]"
        ssb.append(tClose)
        ssb.setSpan(ForegroundColorSpan(theme.secondaryColor), ssb.length - tClose.length, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        // 2. Notification ID badge: only if repliable
        if (canReply && id > 0) {
            val idStr = " #$id"
            ssb.append(idStr)
            ssb.setSpan(ForegroundColorSpan(theme.accentColor), ssb.length - idStr.length, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            ssb.setSpan(StyleSpan(Typeface.BOLD), ssb.length - idStr.length, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        // 3. Icon: 💬 for repliable messages, 🔔 for regular alerts
        val icon = if (canReply) " 💬 " else " 🔔 "
        ssb.append(icon)
        val iconColor = if (canReply) Color.parseColor("#69F0AE") else Color.parseColor("#FFD54F")
        ssb.setSpan(ForegroundColorSpan(iconColor), ssb.length - icon.length, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        // 4. App Badge [AppName]
        val appColor = getAppNotificationColor(packageName, appLabel, theme)
        val bOpen = "["
        ssb.append(bOpen)
        ssb.setSpan(ForegroundColorSpan(theme.secondaryColor), ssb.length - bOpen.length, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        val appStart = ssb.length
        ssb.append(appLabel)
        ssb.setSpan(ForegroundColorSpan(appColor), appStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        ssb.setSpan(StyleSpan(Typeface.BOLD), appStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        val bClose = "]"
        ssb.append(bClose)
        ssb.setSpan(ForegroundColorSpan(theme.secondaryColor), ssb.length - bClose.length, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        // 5. Title (e.g. Sender or Subject)
        if (title.isNotBlank()) {
            ssb.append(" ")
            val titleStart = ssb.length
            ssb.append(title)
            ssb.setSpan(ForegroundColorSpan(theme.promptColor), titleStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            ssb.setSpan(StyleSpan(Typeface.BOLD), titleStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

            if (text.isNotBlank()) {
                val sep = ": "
                ssb.append(sep)
                ssb.setSpan(ForegroundColorSpan(theme.secondaryColor), ssb.length - sep.length, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else if (text.isNotBlank()) {
            ssb.append(" ")
        }

        // 6. Message Body
        if (text.isNotBlank()) {
            val bodyStart = ssb.length
            ssb.append(text)
            ssb.setSpan(ForegroundColorSpan(theme.textColor), bodyStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        // 7. Quick Reply hint tag if repliable
        if (canReply) {
            val replyHint = if (id > 0) " ↳[r $id <msg>]" else " ↳[r <msg>]"
            val hintStart = ssb.length
            ssb.append(replyHint)
            ssb.setSpan(ForegroundColorSpan(Color.parseColor("#50FA7B")), hintStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        // Link appModel so tapping the log item opens the corresponding application
        val appModel = callbacks.getInstalledApps().firstOrNull {
            it.appPackage.equals(packageName, ignoreCase = true) || it.appLabel.equals(appLabel, ignoreCase = true)
        }

        return TerminalLogItem(
            text = ssb,
            type = TerminalItemType.NOTIFICATION,
            appModel = appModel,
            notificationId = if (canReply && id > 0) id else null,
            canReply = canReply
        )
    }

    private fun getAppNotificationColor(packageName: String, appLabel: String, theme: TerminalTheme): Int {
        val pkg = packageName.lowercase()
        val label = appLabel.lowercase()
        return when {
            pkg.contains("whatsapp") || label.contains("whatsapp") -> Color.parseColor("#25D366") // WhatsApp Green
            pkg.contains("youtube") || label.contains("youtube") -> Color.parseColor("#FF5252") // YouTube Red
            pkg.contains("telegram") || label.contains("telegram") -> Color.parseColor("#29B6F6") // Telegram Sky Blue
            pkg.contains("messaging") || pkg.contains("mms") || label.contains("message") || label.contains("sms") -> Color.parseColor("#00E5FF") // Messages Cyan
            pkg.contains("gmail") || pkg.contains("email") || label.contains("gmail") || label.contains("mail") -> Color.parseColor("#FF5252") // Mail Red
            pkg.contains("instagram") || label.contains("instagram") -> Color.parseColor("#FF4081") // Instagram Pink
            pkg.contains("discord") || label.contains("discord") -> Color.parseColor("#7C4DFF") // Discord Purple
            pkg.contains("twitter") || label.contains("twitter") || label == "x" -> Color.parseColor("#1DA1F2") // Twitter Blue
            pkg.contains("facebook") || pkg.contains("orca") || label.contains("messenger") -> Color.parseColor("#0084FF") // Messenger Blue
            pkg.contains("phone") || pkg.contains("dialer") || label.contains("phone") || label.contains("call") -> Color.parseColor("#00E676") // Phone Green
            pkg.contains("spotify") || label.contains("spotify") -> Color.parseColor("#1ED760") // Spotify Green
            pkg.contains("reddit") || label.contains("reddit") -> Color.parseColor("#FF4500") // Reddit Orange
            pkg.contains("github") || label.contains("github") -> Color.parseColor("#E0E0E0") // GitHub White
            pkg.contains("chrome") || label.contains("chrome") -> Color.parseColor("#FFCA28") // Chrome Yellow
            else -> {
                val palette = intArrayOf(
                    Color.parseColor("#FF79C6"), // Neon Pink
                    Color.parseColor("#BD93F9"), // Neon Purple
                    Color.parseColor("#50FA7B"), // Mint Green
                    Color.parseColor("#FFB86C"), // Amber Orange
                    Color.parseColor("#8BE9FD"), // Electric Cyan
                    Color.parseColor("#F1FA8C"), // Pastel Yellow
                    Color.parseColor("#69F0AE"), // Spring Green
                    Color.parseColor("#40C4FF"), // Light Blue
                    Color.parseColor("#FF6E40"), // Deep Orange
                    Color.parseColor("#B388FF"), // Lavender
                    Color.parseColor("#EEFF41"), // Electric Lime
                    Color.parseColor("#EA80FC")  // Orchid
                )
                val key = if (packageName.isNotBlank()) packageName else appLabel
                val index = (key.hashCode().and(0x7FFFFFFF)) % palette.size
                palette[index]
            }
        }
    }

    fun destroy() {
        currentProcess?.destroyForcibly()
        currentProcess = null
    }

    fun execute(rawInput: String) {
        val input = rawInput.trim()
        if (input.isEmpty()) return

        // Record command in history
        if (commandHistory.isEmpty() || commandHistory.last() != input) {
            commandHistory.add(input)
        }
        historyIndex = commandHistory.size

        val promptStr = "${getDisplayPath()} $ "
        callbacks.onAddLog(TerminalLogItem("$promptStr$input", TerminalItemType.COMMAND_ECHO))

        // Check custom aliases
        val aliases = loadAliases()
        val resolvedInput = aliases[input.lowercase()] ?: input

        val tokens = resolvedInput.split("\\s+".toRegex()).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return

        val command = tokens[0].lowercase()
        val args = if (tokens.size > 1) tokens.subList(1, tokens.size) else emptyList()

        when (command) {
            "help", "?" -> showHelp()
            "clear", "cls" -> {
                callbacks.onClearLogs()
            }
            "apps" -> showApps(args.joinToString(" "))
            "cd" -> handleCd(args)
            "pwd" -> callbacks.onAddLog(TerminalLogItem(currentWorkingDir.absolutePath, TerminalItemType.OUTPUT))
            "history" -> showHistory()
            "open", "launch" -> {
                if (args.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("Usage: open <app_name>", TerminalItemType.ERROR))
                } else {
                    launchByName(args.joinToString(" "))
                }
            }
            "info" -> {
                if (args.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("Usage: info <app_name>", TerminalItemType.ERROR))
                } else {
                    showAppInfoByName(args.joinToString(" "))
                }
            }
            "uninstall", "remove" -> {
                if (args.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("Usage: uninstall <app_name>", TerminalItemType.ERROR))
                } else {
                    uninstallByName(args.joinToString(" "))
                }
            }
            "theme", "color" -> handleTheme(args)
            "pin" -> handlePin(args)
            "unpin" -> handleUnpin(args)
            "battery" -> showBattery()
            "notif", "notifications" -> handleNotificationCommand(args)
            "reply", "r" -> handleReplyCommand(args)
            "time", "date" -> showTimeAndDate()
            "device", "uname", "neofetch" -> showDeviceInfo()
            "alias" -> handleAlias(args)
            "search" -> {
                val query = args.joinToString(" ")
                if (query.isBlank()) {
                    callbacks.onAddLog(TerminalLogItem("Usage: search <query>", TerminalItemType.ERROR))
                } else {
                    callbacks.onAddLog(TerminalLogItem("Searching: $query", TerminalItemType.OUTPUT))
                    context.openSearch(query)
                }
            }
            "settings" -> {
                callbacks.onAddLog(TerminalLogItem("Opening settings...", TerminalItemType.OUTPUT))
                callbacks.onOpenSettings()
            }
            "mode" -> {
                if (args.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("Current mode: Terminal. Usage: mode [gui|cli]", TerminalItemType.OUTPUT))
                } else {
                    when (args[0].lowercase()) {
                        "gui", "minimal", "classic" -> {
                            callbacks.onAddLog(TerminalLogItem("Switching to GUI mode...", TerminalItemType.SUCCESS))
                            callbacks.onSwitchLauncherMode(false)
                        }
                        "cli", "terminal" -> {
                            callbacks.onAddLog(TerminalLogItem("Already in Terminal mode.", TerminalItemType.OUTPUT))
                        }
                        else -> {
                            callbacks.onAddLog(TerminalLogItem("Unknown mode '${args[0]}'. Use: mode [gui|cli]", TerminalItemType.ERROR))
                        }
                    }
                }
            }
            "echo" -> {
                callbacks.onAddLog(TerminalLogItem(args.joinToString(" "), TerminalItemType.OUTPUT))
            }
            "ping" -> handlePing(args)
            "net", "internet", "ip" -> handleNetStatus()
            "curl", "fetch" -> handleCurl(args)
            "call", "dial" -> {
                val number = args.joinToString(" ").trim()
                handleCall(number)
            }
            "callb", "dialb", "brilliant" -> {
                val target = args.joinToString(" ").trim()
                handleCallBrilliant(target)
            }
            "whatsapp", "wa" -> {
                handleWhatsApp(args)
            }
            "wac" -> {
                handleWhatsApp(listOf("call") + args)
            }
            "wam" -> {
                handleWhatsApp(listOf("msg") + args)
            }
            "chrome" -> {
                handleChrome(args)
            }
            else -> {
                // If it starts with ! (e.g. !g query), treat as duckduckgo or web search
                if (rawInput.startsWith("!")) {
                    callbacks.onAddLog(TerminalLogItem("Web search: $rawInput", TerminalItemType.OUTPUT))
                    context.openUrl("https://duckduckgo.com/?q=" + rawInput.replace(" ", "%20"))
                    return
                }

                // Check if user typed an installed app name directly (e.g. chrome, youtube, camera)
                val matched = findApp(resolvedInput)
                if (matched != null && !isLikelyShellCommand(command)) {
                    callbacks.onAddLog(TerminalLogItem("Launching ${matched.appLabel}...", TerminalItemType.SUCCESS))
                    callbacks.onLaunchApp(matched)
                    return
                }

                // Run as real native Linux shell process!
                executeShellCommand(resolvedInput)
            }
        }
    }


    private fun isLikelyShellCommand(cmd: String): Boolean {
        val commonLinuxCommands = setOf(
            "ls", "cat", "grep", "df", "ps", "top", "ping", "mkdir",
            "rm", "cp", "mv", "touch", "chmod", "chown", "stat", "find",
            "wc", "head", "tail", "sort", "uniq", "tar", "gzip", "gunzip",
            "ip", "ifconfig", "netstat", "whoami", "id", "getprop", "setprop",
            "logcat", "dumpsys", "pm", "am", "sh", "su", "uptime", "free"
        )
        return commonLinuxCommands.contains(cmd)
    }

    private fun executeShellCommand(cmd: String) {
        callbacks.onRunningStateChanged(true)
        shellExecutor.execute {
            try {
                val launchDir = context.filesDir
                val shellCmd = if (currentWorkingDir.absolutePath != launchDir.absolutePath) {
                    "cd \"${currentWorkingDir.absolutePath}\" 2>/dev/null; $cmd"
                } else {
                    cmd
                }

                val pb = ProcessBuilder("/system/bin/sh", "-c", shellCmd)
                    .directory(launchDir)
                    .redirectErrorStream(true)

                val env = pb.environment()
                env["HOME"] = getDefaultDirectory().absolutePath
                env["PATH"] = "${getDefaultDirectory().absolutePath}/bin:/system/bin:/system/xbin"
                env["TERM"] = "xterm-256color"
                env["TMPDIR"] = context.cacheDir.absolutePath

                val proc = pb.start()
                currentProcess = proc

                val reader = BufferedReader(InputStreamReader(proc.inputStream))
                var line: String?
                var lineCount = 0
                val maxLines = 500

                while (reader.readLine().also { line = it } != null) {
                    lineCount++
                    if (lineCount > maxLines) {
                        mainHandler.post {
                            callbacks.onAddLog(TerminalLogItem("[Output truncated: exceeded $maxLines lines]", TerminalItemType.ERROR))
                        }
                        proc.destroyForcibly()
                        break
                    }
                    val outputLine = line ?: ""
                    mainHandler.post {
                        callbacks.onAddLog(TerminalLogItem(outputLine, TerminalItemType.OUTPUT))
                    }
                }
                proc.waitFor()
                val exitCode = proc.exitValue()
                if (exitCode != 0 && lineCount == 0) {
                    mainHandler.post {
                        callbacks.onAddLog(TerminalLogItem("Process exited with code $exitCode", TerminalItemType.ERROR))
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    callbacks.onAddLog(TerminalLogItem("Error: ${e.message}", TerminalItemType.ERROR))
                }
            } finally {
                currentProcess = null
                mainHandler.post {
                    callbacks.onRunningStateChanged(false)
                }
            }
        }
    }


    data class ContactEntry(
        val name: String,
        val number: String,
        val normalizedNumber: String
    )

    private var cachedContacts: List<ContactEntry>? = null
    private var lastContactsLoadTime: Long = 0L

    fun getContacts(): List<ContactEntry> {
        val now = System.currentTimeMillis()
        val cached = cachedContacts
        if (cached != null && (now - lastContactsLoadTime) < 30_000L) {
            return cached
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }

        val list = mutableListOf<ContactEntry>()
        val seen = mutableSetOf<String>()

        try {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            val sortOrder = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"

            context.contentResolver.query(uri, projection, null, null, sortOrder)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)

                while (cursor.moveToNext()) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "" else ""
                    val rawNum = if (numIdx >= 0) cursor.getString(numIdx) ?: "" else ""
                    val cleaned = rawNum.replace("[^0-9+]".toRegex(), "")
                    if (name.isNotBlank() && cleaned.isNotBlank()) {
                        val key = "${name.lowercase()}|$cleaned"
                        if (seen.add(key)) {
                            list.add(ContactEntry(name.trim(), rawNum.trim(), cleaned))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("TerminalContact", "Error querying contacts: ${e.message}")
        }

        cachedContacts = list
        lastContactsLoadTime = now
        return list
    }

    private fun findMatchingContacts(target: String): List<ContactEntry> {
        val trimmed = target.trim()
        if (trimmed.isEmpty()) return emptyList()

        val contacts = getContacts()
        if (contacts.isEmpty()) return emptyList()

        val q = trimmed.lowercase()
        val qClean = q.replace("[^a-z0-9]".toRegex(), "")

        // 1. Exact match
        var matches = contacts.filter { it.name.equals(trimmed, ignoreCase = true) }

        // 2. Alphanumeric exact match (e.g. "sam1" matches "Sam 1")
        if (matches.isEmpty() && qClean.isNotEmpty()) {
            matches = contacts.filter {
                it.name.lowercase().replace("[^a-z0-9]".toRegex(), "") == qClean
            }
        }

        // 3. Starts with match
        if (matches.isEmpty()) {
            matches = contacts.filter { it.name.lowercase().startsWith(q) }
        }

        // 4. Starts with alphanumeric match
        if (matches.isEmpty() && qClean.isNotEmpty()) {
            matches = contacts.filter {
                it.name.lowercase().replace("[^a-z0-9]".toRegex(), "").startsWith(qClean)
            }
        }

        // 5. Contains match
        if (matches.isEmpty()) {
            matches = contacts.filter { it.name.lowercase().contains(q) }
        }

        // 6. Contains alphanumeric match
        if (matches.isEmpty() && qClean.length >= 2) {
            matches = contacts.filter {
                it.name.lowercase().replace("[^a-z0-9]".toRegex(), "").contains(qClean)
            }
        }

        return matches
    }

    private fun filterContactsForSuggestions(target: String, maxCount: Int = 8): List<ContactEntry> {
        val contacts = getContacts()
        if (contacts.isEmpty()) return emptyList()

        if (target.isBlank()) {
            return contacts.take(maxCount)
        }

        val targetLower = target.lowercase().trim()
        val targetClean = targetLower.replace("[^a-z0-9]".toRegex(), "")
        val targetDigits = target.replace("[^0-9+]".toRegex(), "")

        return contacts.filter { c ->
            val nameLower = c.name.lowercase()
            val nameClean = nameLower.replace("[^a-z0-9]".toRegex(), "")
            nameLower.contains(targetLower) ||
            (targetClean.isNotEmpty() && nameClean.contains(targetClean)) ||
            (targetDigits.isNotEmpty() && c.normalizedNumber.contains(targetDigits))
        }.sortedWith(compareBy(
            { c ->
                val nameLower = c.name.lowercase()
                val nameClean = nameLower.replace("[^a-z0-9]".toRegex(), "")
                when {
                    nameLower == targetLower || (targetClean.isNotEmpty() && nameClean == targetClean) -> 0
                    nameLower.startsWith(targetLower) || (targetClean.isNotEmpty() && nameClean.startsWith(targetClean)) -> 1
                    nameLower.contains(targetLower) -> 2
                    else -> 3
                }
            },
            { it.name.lowercase() }
        )).take(maxCount)
    }

    private fun handleCall(rawTarget: String) {
        val trimmed = rawTarget.trim()
        if (trimmed.isEmpty()) {
            try {
                val intent = Intent(Intent.ACTION_DIAL).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(intent)
                callbacks.onAddLog(TerminalLogItem("Opening phone dialer...", TerminalItemType.SUCCESS))
            } catch (e: Exception) {
                callbacks.onAddLog(TerminalLogItem("Failed to open dialer: ${e.message}", TerminalItemType.ERROR))
            }
            return
        }

        val digitsOnly = trimmed.replace("[^0-9+]".toRegex(), "")
        val isDirectPhoneNumber = trimmed.matches("^[+*#0-9\\s\\-()]+$".toRegex()) && digitsOnly.length >= 3

        if (isDirectPhoneNumber) {
            dialOrCallNumber(digitsOnly, digitsOnly)
            return
        }

        // Target is a name (e.g. "sam1", "Sam", "Mom")
        val hasContactPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        if (!hasContactPerm) {
            callbacks.onAddLog(TerminalLogItem("Contacts permission required to search by contact name.", TerminalItemType.ERROR))
            callbacks.onRequestPermissions(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE))
            callbacks.onAddLog(TerminalLogItem("Please allow Contacts permission in the prompt, or use: call <phone_number>", TerminalItemType.OUTPUT))
            dialOrCallNumber(trimmed, trimmed)
            return
        }

        val contacts = getContacts()
        if (contacts.isEmpty()) {
            callbacks.onAddLog(TerminalLogItem("No contacts found in phonebook.", TerminalItemType.ERROR))
            dialOrCallNumber(trimmed, trimmed)
            return
        }

        val matches = findMatchingContacts(trimmed)

        when {
            matches.isEmpty() -> {
                callbacks.onAddLog(TerminalLogItem("No contact found matching '$trimmed'.", TerminalItemType.ERROR))
                callbacks.onAddLog(TerminalLogItem("Usage: call <name> or call <phone_number>", TerminalItemType.OUTPUT))
            }
            matches.size == 1 || matches.map { it.normalizedNumber }.distinct().size == 1 -> {
                val match = matches[0]
                dialOrCallNumber(match.normalizedNumber, match.name)
            }
            else -> {
                callbacks.onAddLog(TerminalLogItem("Found ${matches.size} contacts matching '$trimmed':", TerminalItemType.BANNER))
                matches.take(6).forEachIndexed { idx, c ->
                    callbacks.onAddLog(TerminalLogItem("  ${idx + 1}. ${c.name} (${c.number})", TerminalItemType.OUTPUT))
                }
                val topMatch = matches[0]
                callbacks.onAddLog(TerminalLogItem("Calling top match: ${topMatch.name} (${topMatch.number})...", TerminalItemType.SUCCESS))
                dialOrCallNumber(topMatch.normalizedNumber, topMatch.name)
            }
        }
    }

    private fun dialOrCallNumber(number: String, displayName: String) {
        val cleanNumber = number.replace("[^0-9+*#]".toRegex(), "")
        val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

        try {
            val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
            val intent = Intent(action, Uri.parse("tel:$cleanNumber")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            val actionStr = if (hasCallPerm) "Calling" else "Opening dialer for"
            callbacks.onAddLog(TerminalLogItem("$actionStr $displayName ($cleanNumber)...", TerminalItemType.SUCCESS))
        } catch (e: Exception) {
            try {
                val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$cleanNumber")).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(dialIntent)
                callbacks.onAddLog(TerminalLogItem("Opening dialer for $displayName ($cleanNumber)...", TerminalItemType.SUCCESS))
            } catch (e2: Exception) {
                callbacks.onAddLog(TerminalLogItem("Failed to make call: ${e2.message}", TerminalItemType.ERROR))
            }
        }
    }

    private fun handleCallBrilliant(rawTarget: String) {
        val brilliantPkg = "com.brilliant.connect.com.bd"
        val trimmed = rawTarget.trim()

        if (trimmed.isEmpty()) {
            try {
                val launchIntent = context.packageManager.getLaunchIntentForPackage(brilliantPkg)
                if (launchIntent != null) {
                    launchIntent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    context.startActivity(launchIntent)
                    callbacks.onAddLog(TerminalLogItem("Opening Brilliant Connect...", TerminalItemType.SUCCESS))
                } else {
                    callbacks.onAddLog(TerminalLogItem("Brilliant Connect is not installed ($brilliantPkg).", TerminalItemType.ERROR))
                }
            } catch (e: Exception) {
                callbacks.onAddLog(TerminalLogItem("Failed to open Brilliant Connect: ${e.message}", TerminalItemType.ERROR))
            }
            return
        }

        val digitsOnly = trimmed.replace("[^0-9+]".toRegex(), "")
        val isDirectPhoneNumber = trimmed.matches("^[+*#0-9\\s\\-()]+$".toRegex()) && digitsOnly.length >= 3

        if (isDirectPhoneNumber) {
            dialBrilliantNumber(digitsOnly, digitsOnly)
            return
        }

        // Target is a contact name (e.g. "sam1", "Mom")
        val hasContactPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        if (!hasContactPerm) {
            callbacks.onAddLog(TerminalLogItem("Contacts permission required to search by contact name.", TerminalItemType.ERROR))
            callbacks.onRequestPermissions(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE))
            callbacks.onAddLog(TerminalLogItem("Please allow Contacts permission, or use: callb <phone_number>", TerminalItemType.OUTPUT))
            dialBrilliantNumber(trimmed, trimmed)
            return
        }

        val contacts = getContacts()
        if (contacts.isEmpty()) {
            callbacks.onAddLog(TerminalLogItem("No contacts found in phonebook.", TerminalItemType.ERROR))
            dialBrilliantNumber(trimmed, trimmed)
            return
        }

        val matches = findMatchingContacts(trimmed)

        when {
            matches.isEmpty() -> {
                callbacks.onAddLog(TerminalLogItem("No contact found matching '$trimmed'.", TerminalItemType.ERROR))
                callbacks.onAddLog(TerminalLogItem("Usage: callb <name> or callb <phone_number>", TerminalItemType.OUTPUT))
            }
            matches.size == 1 || matches.map { it.normalizedNumber }.distinct().size == 1 -> {
                val match = matches[0]
                dialBrilliantNumber(match.normalizedNumber, match.name)
            }
            else -> {
                callbacks.onAddLog(TerminalLogItem("Found ${matches.size} contacts matching '$trimmed':", TerminalItemType.BANNER))
                matches.take(6).forEachIndexed { idx, c ->
                    callbacks.onAddLog(TerminalLogItem("  ${idx + 1}. ${c.name} (${c.number})", TerminalItemType.OUTPUT))
                }
                val topMatch = matches[0]
                callbacks.onAddLog(TerminalLogItem("Opening Brilliant for top match: ${topMatch.name} (${topMatch.number})...", TerminalItemType.SUCCESS))
                dialBrilliantNumber(topMatch.normalizedNumber, topMatch.name)
            }
        }
    }

    private fun dialBrilliantNumber(number: String, displayName: String) {
        val brilliantPkg = "com.brilliant.connect.com.bd"
        val cleanNumber = number.replace("[^0-9+*#]".toRegex(), "")

        try {
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$cleanNumber")).apply {
                setPackage(brilliantPkg)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            callbacks.onAddLog(TerminalLogItem("Opening Brilliant Connect for $displayName ($cleanNumber)...", TerminalItemType.SUCCESS))
        } catch (e: Exception) {
            try {
                val fallbackIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$cleanNumber")).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(fallbackIntent)
                callbacks.onAddLog(TerminalLogItem("Brilliant Connect unavailable; opened default dialer for $displayName.", TerminalItemType.OUTPUT))
            } catch (e2: Exception) {
                callbacks.onAddLog(TerminalLogItem("Failed to dial: ${e2.message}", TerminalItemType.ERROR))
            }
        }
    }

    private fun handleWhatsApp(args: List<String>) {
        if (args.isEmpty()) {
            val matched = findApp("whatsapp")
            if (matched != null) {
                callbacks.onAddLog(TerminalLogItem("Opening WhatsApp...", TerminalItemType.SUCCESS))
                callbacks.onLaunchApp(matched)
            } else {
                try {
                    val intent = context.packageManager.getLaunchIntentForPackage("com.whatsapp")
                    if (intent != null) {
                        context.startActivity(intent)
                        callbacks.onAddLog(TerminalLogItem("Opening WhatsApp...", TerminalItemType.SUCCESS))
                    } else {
                        callbacks.onAddLog(TerminalLogItem("WhatsApp is not installed.", TerminalItemType.ERROR))
                    }
                } catch (e: Exception) {
                    callbacks.onAddLog(TerminalLogItem("Error: ${e.message}", TerminalItemType.ERROR))
                }
            }
            return
        }

        val firstToken = args[0].lowercase()
        val isCall = firstToken == "call"
        val isMsg = firstToken == "msg" || firstToken == "message" || firstToken == "text"

        val (targetQuery, messageText) = when {
            isCall -> {
                val target = args.drop(1).joinToString(" ").trim()
                Pair(target, "")
            }
            isMsg -> {
                if (args.size <= 1) {
                    Pair("", "")
                } else {
                    val target = args[1]
                    val msg = args.drop(2).joinToString(" ").trim()
                    Pair(target, msg)
                }
            }
            else -> {
                // e.g. "wa sam1" or "wa sam1 hello" or "wa 01712..."
                val target = args[0]
                val msg = args.drop(1).joinToString(" ").trim()
                Pair(target, msg)
            }
        }

        if (targetQuery.isBlank()) {
            callbacks.onAddLog(TerminalLogItem("Usage: wa call <name|number> or wa msg <name|number> [message]", TerminalItemType.ERROR))
            return
        }

        val digitsOnly = targetQuery.replace("[^0-9+]".toRegex(), "")
        val isDirectPhoneNumber = targetQuery.matches("^[+*#0-9\\s\\-()]+$".toRegex()) && digitsOnly.length >= 7

        if (isDirectPhoneNumber) {
            if (isCall) {
                callWhatsApp(digitsOnly, digitsOnly)
            } else {
                messageWhatsApp(digitsOnly, digitsOnly, messageText)
            }
            return
        }

        // Target is a contact name
        val hasContactPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        if (!hasContactPerm) {
            callbacks.onAddLog(TerminalLogItem("Contacts permission required to search by contact name.", TerminalItemType.ERROR))
            callbacks.onRequestPermissions(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE))
            callbacks.onAddLog(TerminalLogItem("Please allow Contacts permission, or use: wa ${if (isCall) "call" else "msg"} <phone_number>", TerminalItemType.OUTPUT))
            return
        }

        val matches = findMatchingContacts(targetQuery)
        when {
            matches.isEmpty() -> {
                callbacks.onAddLog(TerminalLogItem("No contact found matching '$targetQuery'.", TerminalItemType.ERROR))
                callbacks.onAddLog(TerminalLogItem("Usage: wa ${if (isCall) "call" else "msg"} <name|number>", TerminalItemType.OUTPUT))
            }
            matches.size == 1 || matches.map { it.normalizedNumber }.distinct().size == 1 -> {
                val match = matches[0]
                if (isCall) {
                    callWhatsApp(match.normalizedNumber, match.name)
                } else {
                    messageWhatsApp(match.normalizedNumber, match.name, messageText)
                }
            }
            else -> {
                callbacks.onAddLog(TerminalLogItem("Found ${matches.size} contacts matching '$targetQuery':", TerminalItemType.BANNER))
                matches.take(6).forEachIndexed { idx, c ->
                    callbacks.onAddLog(TerminalLogItem("  ${idx + 1}. ${c.name} (${c.number})", TerminalItemType.OUTPUT))
                }
                val topMatch = matches[0]
                val actionDesc = if (isCall) "Calling" else "Opening chat with"
                callbacks.onAddLog(TerminalLogItem("$actionDesc top match: ${topMatch.name} (${topMatch.number})...", TerminalItemType.SUCCESS))
                if (isCall) {
                    callWhatsApp(topMatch.normalizedNumber, topMatch.name)
                } else {
                    messageWhatsApp(topMatch.normalizedNumber, topMatch.name, messageText)
                }
            }
        }
    }

    private fun callWhatsApp(phoneNumber: String, displayName: String) {
        val cleanNumber = phoneNumber.replace("[^0-9+]".toRegex(), "")
        val formatted = cleanNumber.removePrefix("+")

        val dataId = getWhatsAppCallDataId(cleanNumber)
        if (dataId != null) {
            try {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse("content://com.android.contacts/data/$dataId"), "vnd.android.cursor.item/vnd.com.whatsapp.voip.call")
                    setPackage("com.whatsapp")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(intent)
                callbacks.onAddLog(TerminalLogItem("Calling $displayName on WhatsApp...", TerminalItemType.SUCCESS))
                return
            } catch (e: Exception) {
                Log.e("TerminalWA", "Direct WhatsApp call failed, falling back: ${e.message}")
            }
        }

        // Fallback: Open WhatsApp chat
        try {
            val url = "https://api.whatsapp.com/send?phone=$formatted"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage("com.whatsapp")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            callbacks.onAddLog(TerminalLogItem("Opening WhatsApp chat with $displayName ($cleanNumber)...", TerminalItemType.SUCCESS))
        } catch (e: Exception) {
            callbacks.onAddLog(TerminalLogItem("Failed to open WhatsApp: ${e.message}", TerminalItemType.ERROR))
        }
    }

    private fun messageWhatsApp(phoneNumber: String, displayName: String, messageText: String) {
        val cleanNumber = phoneNumber.replace("[^0-9+]".toRegex(), "")
        val formatted = cleanNumber.removePrefix("+")

        try {
            val url = if (messageText.isNotBlank()) {
                "https://api.whatsapp.com/send?phone=$formatted&text=${Uri.encode(messageText)}"
            } else {
                "https://api.whatsapp.com/send?phone=$formatted"
            }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage("com.whatsapp")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            val actionStr = if (messageText.isNotBlank()) "Sending WhatsApp message to" else "Opening WhatsApp chat with"
            callbacks.onAddLog(TerminalLogItem("$actionStr $displayName ($cleanNumber)...", TerminalItemType.SUCCESS))
        } catch (e: Exception) {
            callbacks.onAddLog(TerminalLogItem("Failed to open WhatsApp: ${e.message}", TerminalItemType.ERROR))
        }
    }

    private fun getWhatsAppCallDataId(phoneNumber: String): Long? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val cleanDigits = phoneNumber.replace("[^0-9]".toRegex(), "")
        if (cleanDigits.length < 6) return null
        val shortDigits = cleanDigits.takeLast(8)
        try {
            val projection = arrayOf(
                ContactsContract.Data._ID,
                ContactsContract.Data.DATA1
            )
            val selection = "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.Data.DATA1} LIKE ?"
            val selectionArgs = arrayOf(
                "vnd.android.cursor.item/vnd.com.whatsapp.voip.call",
                "%$shortDigits%"
            )
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idIdx = cursor.getColumnIndex(ContactsContract.Data._ID)
                    if (idIdx >= 0) return cursor.getLong(idIdx)
                }
            }
        } catch (e: Exception) {
            Log.e("TerminalWA", "Error querying WhatsApp voip data: ${e.message}")
        }
        return null
    }

    private fun handleChrome(args: List<String>) {
        if (args.isEmpty()) {
            val matched = findApp("chrome")
            if (matched != null) {
                callbacks.onAddLog(TerminalLogItem("Opening Chrome...", TerminalItemType.SUCCESS))
                callbacks.onLaunchApp(matched)
            } else {
                context.openUrl("https://www.google.com")
            }
            return
        }

        var urlOrQuery = args.joinToString(" ").trim()
        if (urlOrQuery.startsWith("open ", ignoreCase = true)) {
            urlOrQuery = urlOrQuery.substring(5).trim()
        }

        val targetUrl = if (urlOrQuery.contains(".") && !urlOrQuery.contains(" ")) {
            if (urlOrQuery.startsWith("http://") || urlOrQuery.startsWith("https://")) {
                urlOrQuery
            } else {
                "https://$urlOrQuery"
            }
        } else {
            "https://www.google.com/search?q=" + Uri.encode(urlOrQuery)
        }

        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
                setPackage("com.android.chrome")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            callbacks.onAddLog(TerminalLogItem("Opening Chrome: $targetUrl", TerminalItemType.SUCCESS))
        } catch (e: Exception) {
            context.openUrl(targetUrl)
            callbacks.onAddLog(TerminalLogItem("Opening browser: $targetUrl", TerminalItemType.SUCCESS))
        }
    }


    private fun handlePing(args: List<String>) {
        if (args.isEmpty()) {
            callbacks.onAddLog(TerminalLogItem("Usage: ping <host> [count]", TerminalItemType.ERROR))
            return
        }
        val rawHost = args[0]
        val host = rawHost.removePrefix("http://").removePrefix("https://").substringBefore("/")
        val count = args.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 20) ?: 4

        callbacks.onRunningStateChanged(true)
        callbacks.onAddLog(TerminalLogItem("PING $host: 56 data bytes", TerminalItemType.OUTPUT))

        shellExecutor.execute {
            var sent = 0
            var received = 0
            val times = mutableListOf<Long>()

            try {
                val address = InetAddress.getByName(host)
                val ipStr = address.hostAddress ?: host

                for (i in 1..count) {
                    sent++
                    val startTime = System.currentTimeMillis()
                    var success = false

                    val ports = listOf(443, 80, 53)
                    for (port in ports) {
                        try {
                            Socket().use { socket ->
                                socket.connect(InetSocketAddress(address, port), 2500)
                                success = true
                            }
                            if (success) break
                        } catch (e: Exception) {
                            // try next port
                        }
                    }

                    if (!success) {
                        try {
                            if (address.isReachable(2000)) {
                                success = true
                            }
                        } catch (e: Exception) {
                            // ignore
                        }
                    }

                    val elapsed = System.currentTimeMillis() - startTime
                    if (success) {
                        received++
                        times.add(elapsed)
                        mainHandler.post {
                            callbacks.onAddLog(TerminalLogItem("64 bytes from $ipStr: seq=$i time=${elapsed} ms", TerminalItemType.OUTPUT))
                        }
                    } else {
                        mainHandler.post {
                            callbacks.onAddLog(TerminalLogItem("Request timeout for seq $i", TerminalItemType.ERROR))
                        }
                    }

                    if (i < count) {
                        Thread.sleep(600)
                    }
                }

                val loss = if (sent > 0) ((sent - received) * 100) / sent else 0
                val stats = buildString {
                    appendLine("--- $host ping statistics ---")
                    append("$sent packets transmitted, $received received, $loss% packet loss")
                    if (times.isNotEmpty()) {
                        val min = times.minOrNull() ?: 0
                        val max = times.maxOrNull() ?: 0
                        val avg = times.average().toLong()
                        append(", min/avg/max = $min/$avg/$max ms")
                    }
                }

                mainHandler.post {
                    callbacks.onAddLog(TerminalLogItem(stats, if (received > 0) TerminalItemType.SUCCESS else TerminalItemType.ERROR))
                    callbacks.onRunningStateChanged(false)
                }
            } catch (e: Exception) {
                mainHandler.post {
                    callbacks.onAddLog(TerminalLogItem("ping: cannot resolve $host: ${e.message}", TerminalItemType.ERROR))
                    callbacks.onRunningStateChanged(false)
                }
            }
        }
    }

    private fun handleNetStatus() {
        callbacks.onRunningStateChanged(true)
        callbacks.onAddLog(TerminalLogItem("Inspecting network connectivity...", TerminalItemType.OUTPUT))

        shellExecutor.execute {
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val activeNetwork = cm?.activeNetwork
                val caps = cm?.getNetworkCapabilities(activeNetwork)

                val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                val hasCell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
                val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

                val transportStr = when {
                    hasWifi -> "Wi-Fi"
                    hasCell -> "Cellular Mobile Data"
                    else -> "Unknown / None"
                }

                var dnsOk = false
                var latency = -1L
                try {
                    val start = System.currentTimeMillis()
                    val addr = InetAddress.getByName("one.one.one.one")
                    Socket().use { s ->
                        s.connect(InetSocketAddress(addr, 53), 2000)
                    }
                    latency = System.currentTimeMillis() - start
                    dnsOk = true
                } catch (e: Exception) {
                    try {
                        val start = System.currentTimeMillis()
                        val addr = InetAddress.getByName("google.com")
                        Socket().use { s ->
                            s.connect(InetSocketAddress(addr, 443), 2000)
                        }
                        latency = System.currentTimeMillis() - start
                        dnsOk = true
                    } catch (e2: Exception) {
                        // ignore
                    }
                }

                val statusText = buildString {
                    appendLine("Network Status:")
                    appendLine("  Connection : $transportStr")
                    appendLine("  Internet   : ${if (hasInternet) "AVAILABLE" else "NO CONNECTION"}")
                    appendLine("  Validated  : ${if (validated) "YES (Full Web Access)" else "NO"}")
                    appendLine("  DNS Query  : ${if (dnsOk) "RESOLVED (OK)" else "FAILED"}")
                    if (latency >= 0) {
                        appendLine("  RTT Latency: ${latency} ms")
                    }
                }

                mainHandler.post {
                    callbacks.onAddLog(TerminalLogItem(statusText.trimEnd(), if (hasInternet && dnsOk) TerminalItemType.SUCCESS else TerminalItemType.ERROR))
                    callbacks.onRunningStateChanged(false)
                }
            } catch (e: Exception) {
                mainHandler.post {
                    callbacks.onAddLog(TerminalLogItem("Network check error: ${e.message}", TerminalItemType.ERROR))
                    callbacks.onRunningStateChanged(false)
                }
            }
        }
    }

    private fun handleCurl(args: List<String>) {
        if (args.isEmpty()) {
            callbacks.onAddLog(TerminalLogItem("Usage: curl <url> [-I]", TerminalItemType.ERROR))
            return
        }
        val headOnly = args.contains("-I") || args.contains("-i")
        val targetArg = args.firstOrNull { it != "-I" && it != "-i" }
        if (targetArg == null) {
            callbacks.onAddLog(TerminalLogItem("Usage: curl <url>", TerminalItemType.ERROR))
            return
        }
        val urlStr = if (!targetArg.startsWith("http://") && !targetArg.startsWith("https://")) {
            "https://$targetArg"
        } else {
            targetArg
        }

        callbacks.onRunningStateChanged(true)
        callbacks.onAddLog(TerminalLogItem("Connecting to $urlStr...", TerminalItemType.OUTPUT))

        shellExecutor.execute {
            try {
                val url = URL(urlStr)
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.requestMethod = if (headOnly) "HEAD" else "GET"
                conn.setRequestProperty("User-Agent", "term_lunch/1.0 (Linux; Android CLI)")

                val code = conn.responseCode
                val msg = conn.responseMessage

                mainHandler.post {
                    callbacks.onAddLog(TerminalLogItem("HTTP/1.1 $code $msg", if (code in 200..399) TerminalItemType.SUCCESS else TerminalItemType.ERROR))
                }

                if (headOnly) {
                    val headerFields = conn.headerFields
                    for ((k, v) in headerFields) {
                        if (k != null) {
                            mainHandler.post {
                                callbacks.onAddLog(TerminalLogItem("$k: ${v.joinToString(", ")}", TerminalItemType.OUTPUT))
                            }
                        }
                    }
                } else {
                    val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader()?.use { it.readLines().take(20).joinToString("\n") } ?: ""
                    if (body.isNotBlank()) {
                        mainHandler.post {
                            callbacks.onAddLog(TerminalLogItem(body, TerminalItemType.OUTPUT))
                        }
                    }
                }
                conn.disconnect()
                mainHandler.post {
                    callbacks.onRunningStateChanged(false)
                }
            } catch (e: Exception) {
                mainHandler.post {
                    callbacks.onAddLog(TerminalLogItem("curl error: ${e.message}", TerminalItemType.ERROR))
                    callbacks.onRunningStateChanged(false)
                }
            }
        }
    }


    private fun handleCd(args: List<String>) {
        val targetPath = if (args.isEmpty() || args[0] == "~") {
            getDefaultDirectory()
        } else if (args[0] == "-") {
            previousDirectory ?: getDefaultDirectory()
        } else {
            val p = args[0]
            if (p.startsWith("/")) File(p) else File(currentWorkingDir, p)
        }

        try {
            val canonical = targetPath.canonicalFile
            if (!canonical.exists()) {
                callbacks.onAddLog(TerminalLogItem("cd: no such file or directory: ${args.getOrNull(0) ?: ""}", TerminalItemType.ERROR))
                return
            }
            if (!canonical.isDirectory) {
                callbacks.onAddLog(TerminalLogItem("cd: not a directory: ${args[0]}", TerminalItemType.ERROR))
                return
            }
            if (!canonical.canRead()) {
                callbacks.onAddLog(TerminalLogItem("cd: permission denied: ${args[0]}", TerminalItemType.ERROR))
                return
            }
            previousDirectory = currentWorkingDir
            currentWorkingDir = canonical
            callbacks.onPathChanged(getDisplayPath())
        } catch (e: Exception) {
            callbacks.onAddLog(TerminalLogItem("cd: ${e.message}", TerminalItemType.ERROR))
        }
    }

    private fun showHistory() {
        if (commandHistory.isEmpty()) {
            callbacks.onAddLog(TerminalLogItem("No command history.", TerminalItemType.OUTPUT))
            return
        }
        callbacks.onAddLog(TerminalLogItem("Command History (${commandHistory.size}):", TerminalItemType.SUCCESS))
        commandHistory.takeLast(30).forEachIndexed { idx, cmd ->
            callbacks.onAddLog(TerminalLogItem("  ${idx + 1}  $cmd", TerminalItemType.OUTPUT))
        }
    }

    private fun showHelp() {
        val helpLines = listOf(
            "Terminal Launcher & Linux Shell (/system/bin/sh):",
            "  <app_name>      : Launch app directly (e.g. 'chrome', 'camera')",
            "  apps [query]    : List installed applications (tap to open)",
            "  cd <path>       : Change working directory (~, .., /sdcard)",
            "  pwd             : Print working directory",
            "  history         : View command history (or use ▲ / ▼ keys)",
            "  pin <app>       : Pin app to suggestion bar (rm | list | clear)",
            "  unpin <app>     : Remove app from suggestion bar",
            "  theme [name]    : Switch theme (dracula, synthwave, tokyo, nord,",
            "                    gruvbox, solarized, cyberpunk, green, amber, red...)",
            "  battery         : Battery level, charging rate, wattage, voltage & time remaining",
            "  notif [on|off]  : In-terminal notifications (apps, history, replies, test)",
            "  reply <message> : Quick reply to latest incoming message (or 'r <msg>')",
            "  reply <id> <msg>: Reply to specific notification by #ID (or 'r <id> <msg>')",
            "  device, uname   : Device hardware info & RAM",
            "  settings        : Open launcher settings",
            "  mode [gui|cli]  : Switch between Terminal and GUI mode",
            "  clear, cls      : Clear terminal screen",
            "",
            "Actions & Shortcuts:",
            "  call [name|num] : Call contact by name or number (e.g. 'call sam1', 'call 017...')",
            "  callb [name|num]: Call via Brilliant Connect (e.g. 'callb sam1', 'callb 017...')",
            "  wa call <name>  : Call contact on WhatsApp (or 'wac <name>')",
            "  wa msg <name>   : Message contact on WhatsApp (or 'wam <name> [text]')",
            "  chrome [url]    : Open URL in Chrome (e.g. 'chrome open facebook.com')",
            "",
            "Networking & Internet:",
            "  ping <host> [n] : Ping host with latency metrics (e.g. 'ping google.com')",
            "  net, ip         : Inspect network connection, Wi-Fi/Cellular, DNS & status",
            "  curl <url> [-I] : Fetch HTTP/HTTPS headers or web content",
            "",
            "Linux Shell Builtins & Utilities (/system/bin/sh):",
            "  ls, cat, mkdir, rm, touch, df, ps, top, grep, echo, |",
            "  Accessories: ESC, ^C (SIGINT), ▲ (Prev), ▼ (Next), |, /, ~, ."
        )
        helpLines.forEach {
            callbacks.onAddLog(TerminalLogItem(it, TerminalItemType.OUTPUT))
        }
    }

    fun showApps(filterQuery: String) {
        val apps = callbacks.getInstalledApps()
        val filtered = if (filterQuery.isBlank()) {
            apps
        } else {
            apps.filter { it.appLabel.contains(filterQuery, ignoreCase = true) }
        }

        if (filtered.isEmpty()) {
            callbacks.onAddLog(TerminalLogItem("No apps found matching '$filterQuery'.", TerminalItemType.ERROR))
            return
        }

        callbacks.onAddLog(TerminalLogItem("Installed Apps (${filtered.size}): [tap to open]", TerminalItemType.SUCCESS))

        for (app in filtered.sortedBy { it.appLabel.lowercase() }) {
            callbacks.onAddLog(TerminalLogItem("  > ${app.appLabel}", TerminalItemType.APP_ENTRY, app))
        }
    }

    private fun launchByName(appName: String) {
        val app = findApp(appName)
        if (app != null) {
            callbacks.onAddLog(TerminalLogItem("Launching ${app.appLabel}...", TerminalItemType.SUCCESS))
            callbacks.onLaunchApp(app)
        } else {
            callbacks.onAddLog(TerminalLogItem("App '$appName' not found. Type 'apps' to see all apps.", TerminalItemType.ERROR))
        }
    }

    private fun showAppInfoByName(appName: String) {
        val app = findApp(appName)
        if (app != null) {
            callbacks.onAddLog(TerminalLogItem("Opening info for ${app.appLabel}...", TerminalItemType.OUTPUT))
            openAppInfo(context, app.user, app.appPackage)
        } else {
            callbacks.onAddLog(TerminalLogItem("App '$appName' not found.", TerminalItemType.ERROR))
        }
    }

    private fun uninstallByName(appName: String) {
        val app = findApp(appName)
        if (app != null) {
            callbacks.onAddLog(TerminalLogItem("Uninstalling ${app.appLabel}...", TerminalItemType.OUTPUT))
            context.uninstall(app.appPackage)
        } else {
            callbacks.onAddLog(TerminalLogItem("App '$appName' not found.", TerminalItemType.ERROR))
        }
    }

    private fun handleTheme(args: List<String>) {
        if (args.isEmpty()) {
            val current = prefs.terminalTheme
            val currentTheme = TerminalTheme.fromId(current)
            val sb = StringBuilder("Current theme: ${currentTheme.displayName} (${currentTheme.id})\n\nAvailable themes (${TerminalTheme.ALL_THEMES.size}):\n")
            for (t in TerminalTheme.ALL_THEMES) {
                val mark = if (t.id == currentTheme.id) " [*]" else ""
                sb.append("  %-16s : %s%s\n".format(t.id, t.displayName, mark))
            }
            sb.append("\nUsage: theme <id> (e.g. 'theme onedark', 'theme catppuccin')")
            callbacks.onAddLog(TerminalLogItem(sb.toString().trim(), TerminalItemType.OUTPUT))
            return
        }
        val themeId = args[0].lowercase()
        val theme = TerminalTheme.fromId(themeId)
        prefs.terminalTheme = theme.id
        callbacks.onThemeChanged(theme)
        callbacks.onAddLog(TerminalLogItem("Theme set to ${theme.displayName} (${theme.id}).", TerminalItemType.SUCCESS))
    }

    private fun showBattery() {
        val ifilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val batteryStatus: Intent? = context.registerReceiver(null, ifilter)
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager

        val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) (level * 100 / scale.toFloat()).toInt() else -1

        val status = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val isFull = status == BatteryManager.BATTERY_STATUS_FULL

        val chargePlug = batteryStatus?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
        val source = when (chargePlug) {
            BatteryManager.BATTERY_PLUGGED_AC -> "AC Adapter"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB Cable"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless Qi"
            else -> if (isCharging) "Charging" else "Unplugged"
        }

        // 10-block visual battery gauge
        val filledBlocks = if (pct >= 0) (pct / 10).coerceIn(0, 10) else 0
        val emptyBlocks = 10 - filledBlocks
        val progressBar = "█".repeat(filledBlocks) + "░".repeat(emptyBlocks)

        // Voltage in millivolts and volts
        val voltageMv = batteryStatus?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
        val voltageStr = if (voltageMv > 0) {
            val volts = voltageMv / 1000.0
            String.format(Locale.US, "%.2f V (%d mV)", volts, voltageMv)
        } else {
            "N/A"
        }

        // Temperature in tenths of Celsius
        val tempTenths = batteryStatus?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val tempStr = if (tempTenths > 0) {
            val tempC = tempTenths / 10.0
            val tempF = (tempC * 9.0 / 5.0) + 32.0
            String.format(Locale.US, "%.1f °C (%.1f °F)", tempC, tempF)
        } else {
            "N/A"
        }

        // Health
        val healthCode = batteryStatus?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
        val healthStr = when (healthCode) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheat ⚠️"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Dead ⚠️"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over Voltage ⚠️"
            BatteryManager.BATTERY_HEALTH_COLD -> "Cold ❄️"
            else -> "Normal"
        }

        // Technology
        val tech = batteryStatus?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY) ?: "Li-poly"

        // Current in microamperes
        val currentNowMicro = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        val chargeCounterMicro = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: 0

        // Remaining capacity in mAh
        val capacityMah = if (chargeCounterMicro > 0) chargeCounterMicro / 1000 else 0

        // Current in mA
        val currentMa = if (currentNowMicro != 0 && currentNowMicro != Int.MIN_VALUE && currentNowMicro != Int.MAX_VALUE) {
            kotlin.math.abs(currentNowMicro) / 1000
        } else {
            0
        }

        // Wattage: P = V * I
        val powerWatts = if (voltageMv > 0 && currentMa > 0) {
            (voltageMv / 1000.0) * (currentMa / 1000.0)
        } else {
            0.0
        }

        val rateStr = when {
            isFull -> "Full (Trickle)"
            isCharging && currentMa > 0 -> String.format(Locale.US, "+%d mA (%.2f W)", currentMa, powerWatts)
            !isCharging && currentMa > 0 -> String.format(Locale.US, "-%d mA (%.2f W)", currentMa, powerWatts)
            isCharging -> "Charging"
            else -> "Discharging"
        }

        // Remaining time calculation
        var timeRemainingStr: String
        if (isFull) {
            timeRemainingStr = "Fully Charged (100%)"
        } else if (isCharging) {
            var chargeTimeMs = -1L
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    chargeTimeMs = bm?.computeChargeTimeRemaining() ?: -1L
                } catch (e: Exception) {
                    chargeTimeMs = -1L
                }
            }
            if (chargeTimeMs > 0) {
                val hours = chargeTimeMs / (1000 * 60 * 60)
                val mins = (chargeTimeMs / (1000 * 60)) % 60
                timeRemainingStr = if (hours > 0) "${hours}h ${mins}m until full" else "${mins}m until full"
            } else if (currentMa > 0 && scale > 0 && level >= 0) {
                val missingPct = (100 - pct).coerceAtLeast(0)
                val estimatedCapacityTotal = if (capacityMah > 0 && pct > 0) (capacityMah * 100) / pct else 4500
                val missingMah = (estimatedCapacityTotal * missingPct) / 100
                val estHours = missingMah.toDouble() / currentMa.toDouble()
                val totalMins = (estHours * 60).toInt().coerceIn(1, 600)
                val h = totalMins / 60
                val m = totalMins % 60
                timeRemainingStr = if (h > 0) "~${h}h ${m}m until full" else "~${m}m until full"
            } else {
                timeRemainingStr = "Charging..."
            }
        } else {
            // Discharging estimate
            if (capacityMah > 0 && currentMa > 0) {
                val estHours = capacityMah.toDouble() / currentMa.toDouble()
                val totalMins = (estHours * 60).toInt().coerceIn(1, 6000)
                val h = totalMins / 60
                val m = totalMins % 60
                timeRemainingStr = if (h > 0) "~${h}h ${m}m remaining" else "~${m}m remaining"
            } else {
                timeRemainingStr = "Normal discharge"
            }
        }

        callbacks.onAddLog(TerminalLogItem("── Battery Status ───────────────────", TerminalItemType.BANNER))
        callbacks.onAddLog(TerminalLogItem("Level:       [$progressBar] $pct%", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("State:       ${if (isFull) "Full" else if (isCharging) "Charging ($source)" else "Discharging"}", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("Rate:        $rateStr", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("Voltage:     $voltageStr", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("Remaining:   $timeRemainingStr", TerminalItemType.OUTPUT))
        if (capacityMah > 0) {
            callbacks.onAddLog(TerminalLogItem("Capacity:    ~$capacityMah mAh remaining", TerminalItemType.OUTPUT))
        }
        callbacks.onAddLog(TerminalLogItem("Temperature: $tempStr", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("Health:      $healthStr ($tech)", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
    }

    private fun handleNotificationCommand(args: List<String>) {
        val history = synchronized(TerminalNotificationListenerService.recentHistory) {
            TerminalNotificationListenerService.recentHistory.toList()
        }

        if (args.isEmpty()) {
            val isEnabled = prefs.terminalNotificationsEnabled
            val isGranted = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            val appsCount = prefs.terminalNotificationApps.size
            val appsStr = if (appsCount == 0) "All Apps" else "$appsCount selected apps"
            val repliableCount = history.count { it.canReply }

            callbacks.onAddLog(TerminalLogItem("── Terminal Notifications ───────────", TerminalItemType.BANNER))
            callbacks.onAddLog(TerminalLogItem("Status:      ${if (isEnabled) "Enabled (Active)" else "Disabled"}", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("Permission:  ${if (isGranted) "Granted" else "Missing (tap Settings to enable)"}", if (isGranted) TerminalItemType.OUTPUT else TerminalItemType.ERROR))
            callbacks.onAddLog(TerminalLogItem("Filter:      $appsStr", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("Intercepted: ${history.size} notifications ($repliableCount repliable)", TerminalItemType.OUTPUT))

            if (history.isNotEmpty()) {
                callbacks.onAddLog(TerminalLogItem("Recent Feed:", TerminalItemType.BANNER))
                val recentFive = history.takeLast(5)
                for (rec in recentFive) {
                    callbacks.onAddLog(formatNotificationItem(rec.id, rec.time, rec.appLabel, rec.packageName, rec.title, rec.text, rec.canReply))
                }
            }

            callbacks.onAddLog(TerminalLogItem("Commands:", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  r <message>    : Quick reply to latest incoming message", TerminalItemType.SUCCESS))
            callbacks.onAddLog(TerminalLogItem("  r <id> <msg>   : Reply to notification by #ID", TerminalItemType.SUCCESS))
            callbacks.onAddLog(TerminalLogItem("  notif replies  : Show all repliable messages", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif on / off : Toggle notifications", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif history  : Show notification history with #IDs", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif apps     : List allowed notification apps", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif test     : Send a test repliable notification", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif settings : Open Android Notification Access", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
            return
        }

        when (args[0].lowercase()) {
            "reply", "r" -> {
                handleReplyCommand(args.drop(1))
            }
            "replies", "repliable" -> {
                showRepliableNotifications()
            }
            "on", "enable" -> {
                prefs.terminalNotificationsEnabled = true
                val isGranted = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
                if (!isGranted) {
                    callbacks.onAddLog(TerminalLogItem("Terminal notifications enabled, but Notification Access is not granted yet.", TerminalItemType.ERROR))
                    callbacks.onAddLog(TerminalLogItem("Opening Notification Access settings...", TerminalItemType.OUTPUT))
                    openNotificationListenerSettings()
                } else {
                    TerminalNotificationListenerService.ensureServiceBound(context)
                    callbacks.onAddLog(TerminalLogItem("Terminal notifications enabled! Incoming messages will appear in terminal.", TerminalItemType.SUCCESS))
                }
            }
            "off", "disable" -> {
                prefs.terminalNotificationsEnabled = false
                callbacks.onAddLog(TerminalLogItem("Terminal notifications disabled.", TerminalItemType.OUTPUT))
            }
            "history", "log", "recent" -> {
                if (history.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("No notifications captured yet.", TerminalItemType.OUTPUT))
                } else {
                    callbacks.onAddLog(TerminalLogItem("── Notification History (${history.size}) ───────────", TerminalItemType.BANNER))
                    for (rec in history) {
                        callbacks.onAddLog(formatNotificationItem(rec.id, rec.time, rec.appLabel, rec.packageName, rec.title, rec.text, rec.canReply))
                    }
                    callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
                }
            }
            "clear" -> {
                synchronized(TerminalNotificationListenerService.recentHistory) {
                    TerminalNotificationListenerService.recentHistory.clear()
                }
                callbacks.onAddLog(TerminalLogItem("Notification history cleared.", TerminalItemType.SUCCESS))
            }
            "settings", "perm", "permission" -> {
                callbacks.onAddLog(TerminalLogItem("Opening Notification Access settings...", TerminalItemType.OUTPUT))
                openNotificationListenerSettings()
            }
            "apps" -> {
                val apps = prefs.terminalNotificationApps
                if (apps.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("All apps are allowed. (Configure specific apps in Settings)", TerminalItemType.OUTPUT))
                } else {
                    callbacks.onAddLog(TerminalLogItem("Allowed Notification Apps (${apps.size}):", TerminalItemType.BANNER))
                    val pm = context.packageManager
                    for (pkg in apps) {
                        val label = try {
                            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        } catch (e: Exception) {
                            pkg
                        }
                        callbacks.onAddLog(TerminalLogItem("  • $label ($pkg)", TerminalItemType.OUTPUT))
                    }
                }
            }
            "test" -> {
                val now = System.currentTimeMillis()
                // 1. Non-repliable notification (e.g. YouTube video notification)
                val nonRepliableRecord = TerminalNotificationListenerService.NotificationRecord(
                    id = 0,
                    key = "app.olauncher.test:yt",
                    appLabel = "YouTube",
                    packageName = "com.google.android.youtube",
                    title = "Cyberpunk Studio",
                    text = "Retro Synthwave Beats - Live 24/7",
                    time = now - 60_000,
                    canReply = false
                )
                // 2. Repliable notification (e.g. WhatsApp message)
                val testId = TerminalNotificationListenerService.getNextNotificationId()
                val repliableRecord = TerminalNotificationListenerService.NotificationRecord(
                    id = testId,
                    key = "app.olauncher.test:$testId",
                    appLabel = "WhatsApp",
                    packageName = "app.olauncher.test",
                    title = "Naim",
                    text = "Hey baby! Notification quick reply is now live!",
                    time = now,
                    canReply = true
                )
                synchronized(TerminalNotificationListenerService.recentHistory) {
                    TerminalNotificationListenerService.recentHistory.add(nonRepliableRecord)
                    TerminalNotificationListenerService.recentHistory.add(repliableRecord)
                }
                // Print both to show contrast: YouTube has no reply option, WhatsApp has reply option
                callbacks.onAddLog(
                    formatNotificationItem(
                        nonRepliableRecord.id,
                        nonRepliableRecord.time,
                        nonRepliableRecord.appLabel,
                        nonRepliableRecord.packageName,
                        nonRepliableRecord.title,
                        nonRepliableRecord.text,
                        false
                    )
                )
                callbacks.onAddLog(
                    formatNotificationItem(
                        repliableRecord.id,
                        repliableRecord.time,
                        repliableRecord.appLabel,
                        "com.whatsapp",
                        repliableRecord.title,
                        repliableRecord.text,
                        true
                    )
                )
                callbacks.onAddLog(TerminalLogItem("💡 Test notifications created! Notice YouTube has NO reply option, while WhatsApp has reply option. Type 'r Got it!' to test.", TerminalItemType.SUCCESS))
            }
            else -> {
                callbacks.onAddLog(TerminalLogItem("Usage: notif [on|off|history|replies|clear|apps|test|settings]", TerminalItemType.ERROR))
            }
        }
    }

    private fun handleReplyCommand(args: List<String>) {
        if (args.isEmpty()) {
            val latest = TerminalNotificationListenerService.getLatestRepliableRecord()
            callbacks.onAddLog(TerminalLogItem("── Quick Reply ──────────────────────", TerminalItemType.BANNER))
            if (latest != null) {
                val sender = if (latest.title.isNotBlank()) latest.title else latest.appLabel
                callbacks.onAddLog(TerminalLogItem("Latest Message:", TerminalItemType.SUCCESS))
                callbacks.onAddLog(TerminalLogItem("  #${latest.id} [${latest.appLabel}] $sender: \"${latest.text}\"", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("Usage:", TerminalItemType.BANNER))
                callbacks.onAddLog(TerminalLogItem("  r <message>         : Reply directly to $sender", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  r <id> <message>    : Reply to notification by #ID", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  reply <message>     : Same as 'r <message>'", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("Example: r On my way!", TerminalItemType.SUCCESS))
            } else {
                callbacks.onAddLog(TerminalLogItem("No repliable notifications found in recent history.", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("When a message arrives (WhatsApp, Telegram, SMS, etc.),", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("type 'r <message>' or 'reply <message>' to reply instantly.", TerminalItemType.OUTPUT))
            }
            callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
            return
        }

        val firstArg = args[0]
        val targetId = firstArg.toIntOrNull()

        val (idToReply, messageText) = if (targetId != null) {
            if (args.size == 1) {
                // User just gave an ID with no message, e.g. "reply 1"
                val record = TerminalNotificationListenerService.getRecordById(targetId)
                if (record != null) {
                    val sender = if (record.title.isNotBlank()) record.title else record.appLabel
                    callbacks.onAddLog(TerminalLogItem("── Replying to #${record.id} [${record.appLabel}] ──", TerminalItemType.BANNER))
                    callbacks.onAddLog(TerminalLogItem("$sender: \"${record.text}\"", TerminalItemType.OUTPUT))
                    callbacks.onAddLog(TerminalLogItem("Type: r ${record.id} <your reply message>", TerminalItemType.SUCCESS))
                    callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
                } else {
                    callbacks.onAddLog(TerminalLogItem("Notification #$targetId not found. Type 'notif history' to check active IDs.", TerminalItemType.ERROR))
                }
                return
            }
            Pair(targetId, args.drop(1).joinToString(" "))
        } else {
            // First arg is part of the message, reply to the latest repliable notification
            Pair(null, args.joinToString(" "))
        }

        if (messageText.isBlank()) {
            callbacks.onAddLog(TerminalLogItem("Usage: r <message> or r <id> <message>", TerminalItemType.ERROR))
            return
        }

        callbacks.onAddLog(TerminalLogItem("Sending reply...", TerminalItemType.OUTPUT))

        when (val result = TerminalNotificationListenerService.sendReply(context, idToReply, messageText)) {
            is TerminalNotificationListenerService.ReplyResult.Success -> {
                val target = result.record
                val recipient = if (target.title.isNotBlank()) "${target.appLabel} (${target.title})" else target.appLabel
                callbacks.onAddLog(TerminalLogItem("✓ Sent reply to $recipient: \"${result.message}\"", TerminalItemType.SUCCESS))
            }
            is TerminalNotificationListenerService.ReplyResult.Failure -> {
                callbacks.onAddLog(TerminalLogItem("✗ ${result.error}", TerminalItemType.ERROR))
            }
        }
    }

    private fun showRepliableNotifications() {
        val repliable = TerminalNotificationListenerService.getAllRepliableRecords()
        if (repliable.isEmpty()) {
            callbacks.onAddLog(TerminalLogItem("No repliable notifications found in history.", TerminalItemType.OUTPUT))
            return
        }
        callbacks.onAddLog(TerminalLogItem("── Repliable Notifications (${repliable.size}) ──", TerminalItemType.BANNER))
        for (rec in repliable) {
            callbacks.onAddLog(formatNotificationItem(rec.id, rec.time, rec.appLabel, rec.packageName, rec.title, rec.text, true))
        }
        callbacks.onAddLog(TerminalLogItem("Use 'r <id> <message>' to reply.", TerminalItemType.SUCCESS))
        callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
    }

    private fun openNotificationListenerSettings() {
        try {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            try {
                val intent = Intent(Settings.ACTION_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(intent)
            } catch (err: Exception) {
                callbacks.onAddLog(TerminalLogItem("Could not open settings: ${err.message}", TerminalItemType.ERROR))
            }
        }
    }

    private fun showTimeAndDate() {
        val now = Date()
        val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val dateFormat = SimpleDateFormat("EEEE, dd MMMM yyyy", Locale.getDefault())
        val tzFormat = SimpleDateFormat("z (ZZZZ)", Locale.getDefault())
        val uptimeHours = SystemClock.elapsedRealtime() / (1000 * 60 * 60)
        val uptimeMins = (SystemClock.elapsedRealtime() / (1000 * 60)) % 60

        callbacks.onAddLog(TerminalLogItem("Time:    ${timeFormat.format(now)}", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("Date:    ${dateFormat.format(now)}", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("Zone:    ${tzFormat.format(now)}", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("Uptime:  ${uptimeHours}h ${uptimeMins}m", TerminalItemType.OUTPUT))
    }

    private fun showDeviceInfo() {
        val manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val model = Build.MODEL
        val androidVer = Build.VERSION.RELEASE
        val sdkInt = Build.VERSION.SDK_INT

        val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        actManager?.getMemoryInfo(memInfo)

        val totalRam = memInfo.totalMem / (1024 * 1024)
        val availRam = memInfo.availMem / (1024 * 1024)

        callbacks.onAddLog(TerminalLogItem("--- System Information ---", TerminalItemType.SUCCESS))
        callbacks.onAddLog(TerminalLogItem("Host:      $manufacturer $model", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("OS:        Android $androidVer (API $sdkInt)", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("RAM:       ${totalRam - availRam}MB / ${totalRam}MB used", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("Shell:     /system/bin/sh", TerminalItemType.OUTPUT))
        callbacks.onAddLog(TerminalLogItem("CWD:       ${currentWorkingDir.absolutePath}", TerminalItemType.OUTPUT))
    }

    private fun handleAlias(args: List<String>) {
        val currentAliases = loadAliases().toMutableMap()
        if (args.isEmpty() || args[0].equals("list", ignoreCase = true)) {
            if (currentAliases.isEmpty()) {
                callbacks.onAddLog(TerminalLogItem("No aliases defined. Use: alias add <key> <app_or_command>", TerminalItemType.OUTPUT))
            } else {
                callbacks.onAddLog(TerminalLogItem("Aliases (${currentAliases.size}):", TerminalItemType.SUCCESS))
                for ((k, v) in currentAliases) {
                    callbacks.onAddLog(TerminalLogItem("  $k -> $v", TerminalItemType.OUTPUT))
                }
            }
            return
        }

        when (args[0].lowercase()) {
            "add" -> {
                if (args.size < 3) {
                    callbacks.onAddLog(TerminalLogItem("Usage: alias add <key> <command_or_app>", TerminalItemType.ERROR))
                    return
                }
                val key = args[1].lowercase()
                val target = args.subList(2, args.size).joinToString(" ")
                currentAliases[key] = target
                saveAliases(currentAliases)
                callbacks.onAddLog(TerminalLogItem("Alias added: $key -> $target", TerminalItemType.SUCCESS))
            }
            "rm", "remove", "delete" -> {
                if (args.size < 2) {
                    callbacks.onAddLog(TerminalLogItem("Usage: alias rm <key>", TerminalItemType.ERROR))
                    return
                }
                val key = args[1].lowercase()
                if (currentAliases.remove(key) != null) {
                    saveAliases(currentAliases)
                    callbacks.onAddLog(TerminalLogItem("Alias removed: $key", TerminalItemType.SUCCESS))
                } else {
                    callbacks.onAddLog(TerminalLogItem("Alias '$key' not found.", TerminalItemType.ERROR))
                }
            }
            else -> {
                callbacks.onAddLog(TerminalLogItem("Usage: alias [add <k> <v> | rm <k> | list]", TerminalItemType.ERROR))
            }
        }
    }

    private fun loadAliases(): Map<String, String> {
        val raw = prefs.terminalAliases
        if (raw.isBlank()) return emptyMap()
        return try {
            val json = JSONObject(raw)
            val map = mutableMapOf<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = json.getString(k)
            }
            map
        } catch (e: Exception) {
            emptyMap()
        }
    }

    private fun saveAliases(aliases: Map<String, String>) {
        val json = JSONObject(aliases)
        prefs.terminalAliases = json.toString()
    }

    private fun handlePin(args: List<String>) {
        if (args.isEmpty()) {
            val pinned = getPinnedApps()
            val listStr = if (pinned.isEmpty()) "None" else pinned.joinToString(", ")
            callbacks.onAddLog(
                TerminalLogItem(
                    "Suggestion Bar Apps:\n" +
                    "  Current: $listStr\n\n" +
                    "Usage:\n" +
                    "  pin <app>        : Pin an app\n" +
                    "  pin rm <app>     : Unpin an app\n" +
                    "  pin list         : Show pinned apps\n" +
                    "  pin clear        : Clear all pinned apps\n" +
                    "  pin reset        : Reset to default apps\n" +
                    "Tip: Tap [+ Add] in suggestion bar to pick an app!",
                    TerminalItemType.OUTPUT
                )
            )
            return
        }

        when (args[0].lowercase()) {
            "list" -> {
                val pinned = getPinnedApps()
                if (pinned.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("No apps pinned in suggestion bar.", TerminalItemType.OUTPUT))
                } else {
                    callbacks.onAddLog(TerminalLogItem("Pinned apps (${pinned.size}):\n" + pinned.joinToString(", "), TerminalItemType.OUTPUT))
                }
            }
            "clear" -> {
                savePinnedApps(emptyList())
                callbacks.onAddLog(TerminalLogItem("Cleared all pinned apps from suggestion bar.", TerminalItemType.SUCCESS))
            }
            "reset" -> {
                prefs.terminalPinnedApps = ""
                callbacks.onPinnedAppsChanged()
                callbacks.onAddLog(TerminalLogItem("Reset suggestion bar apps to default.", TerminalItemType.SUCCESS))
            }
            "rm", "remove", "delete" -> {
                val appName = args.drop(1).joinToString(" ")
                if (appName.isBlank()) {
                    callbacks.onAddLog(TerminalLogItem("Usage: pin rm <app_name>", TerminalItemType.ERROR))
                } else if (unpinApp(appName)) {
                    callbacks.onAddLog(TerminalLogItem("Unpinned '$appName' from suggestion bar.", TerminalItemType.SUCCESS))
                } else {
                    callbacks.onAddLog(TerminalLogItem("App '$appName' not found in suggestion bar.", TerminalItemType.ERROR))
                }
            }
            else -> {
                val appName = args.joinToString(" ")
                val app = findApp(appName)
                if (app != null) {
                    if (pinApp(app.appLabel)) {
                        callbacks.onAddLog(TerminalLogItem("Pinned '${app.appLabel}' to suggestion bar.", TerminalItemType.SUCCESS))
                    } else {
                        callbacks.onAddLog(TerminalLogItem("'${app.appLabel}' is already pinned.", TerminalItemType.OUTPUT))
                    }
                } else {
                    callbacks.onAddLog(TerminalLogItem("App not found: '$appName'", TerminalItemType.ERROR))
                }
            }
        }
    }

    private fun handleUnpin(args: List<String>) {
        if (args.isEmpty()) {
            callbacks.onAddLog(TerminalLogItem("Usage: unpin <app_name>", TerminalItemType.ERROR))
            return
        }
        val appName = args.joinToString(" ")
        if (unpinApp(appName)) {
            callbacks.onAddLog(TerminalLogItem("Unpinned '$appName' from suggestion bar.", TerminalItemType.SUCCESS))
        } else {
            callbacks.onAddLog(TerminalLogItem("App '$appName' not found in suggestion bar.", TerminalItemType.ERROR))
        }
    }

    fun getPinnedApps(): List<String> {
        val raw = prefs.terminalPinnedApps.trim()
        if (raw.isNotEmpty()) {
            return try {
                val array = JSONArray(raw)
                val list = mutableListOf<String>()
                for (i in 0 until array.length()) {
                    list.add(array.getString(i))
                }
                list
            } catch (e: Exception) {
                raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            }
        }

        val defaults = mutableListOf<String>()
        for (i in 1..8) {
            val name = prefs.getAppName(i)
            if (name.isNotBlank() && !defaults.contains(name)) {
                defaults.add(name)
            }
        }

        if (defaults.isNotEmpty()) return defaults

        val installed = callbacks.getInstalledApps()
        val popular = listOf("Phone", "Messages", "Chrome", "Camera", "Settings", "Gallery", "Files", "YouTube")
        for (pop in popular) {
            val found = installed.firstOrNull { it.appLabel.equals(pop, ignoreCase = true) }
            if (found != null && !defaults.contains(found.appLabel)) {
                defaults.add(found.appLabel)
            }
            if (defaults.size >= 5) break
        }

        if (defaults.isEmpty()) {
            defaults.addAll(installed.take(4).map { it.appLabel })
        }

        return defaults
    }

    fun savePinnedApps(apps: List<String>) {
        val array = JSONArray(apps.distinct())
        prefs.terminalPinnedApps = array.toString()
        callbacks.onPinnedAppsChanged()
    }

    fun pinApp(appName: String): Boolean {
        val app = findApp(appName)
        val nameToPin = app?.appLabel ?: appName
        val current = getPinnedApps().toMutableList()
        val exists = current.any { it.equals(nameToPin, ignoreCase = true) }
        if (!exists) {
            current.add(nameToPin)
            savePinnedApps(current)
            return true
        }
        return false
    }

    fun unpinApp(appName: String): Boolean {
        val current = getPinnedApps().toMutableList()
        val match = current.firstOrNull { it.equals(appName, ignoreCase = true) }
        return if (match != null) {
            current.remove(match)
            savePinnedApps(current)
            true
        } else {
            false
        }
    }

    fun findApp(query: String): AppModel.App? {
        val q = query.trim().lowercase()
        val apps = callbacks.getInstalledApps()

        val exact = apps.firstOrNull { it.appLabel.equals(q, ignoreCase = true) }
        if (exact != null) return exact

        val startsWith = apps.firstOrNull { it.appLabel.lowercase().startsWith(q) }
        if (startsWith != null) return startsWith

        val contains = apps.firstOrNull { it.appLabel.lowercase().contains(q) }
        if (contains != null) return contains

        val packageMatch = apps.firstOrNull { it.appPackage.lowercase().contains(q) }
        return packageMatch
    }

    fun getSuggestions(query: String): List<TerminalSuggestion> {
        val q = query.trim().lowercase()
        val list = mutableListOf<TerminalSuggestion>()

        val commands = listOf(
            "help", "apps", "call", "callb", "wa", "wac", "wam", "whatsapp", "chrome",
            "cd", "pwd", "ls", "open", "info", "uninstall",
            "history", "pin", "unpin", "theme", "battery", "notif", "reply", "r", "time", "date",
            "device", "alias", "search", "settings", "mode", "clear"
        )

        if (q.isEmpty()) {
            val pinned = getPinnedApps()
            for (appName in pinned) {
                list.add(
                    TerminalSuggestion(
                        displayText = appName,
                        commandToFill = appName,
                        executeImmediately = true,
                        isPinnedApp = true
                    )
                )
            }

            list.add(
                TerminalSuggestion(
                    displayText = "+ Add",
                    commandToFill = "pin ",
                    executeImmediately = false,
                    isAction = true
                )
            )

            list.add(TerminalSuggestion("help", "help", executeImmediately = true))
            list.add(TerminalSuggestion("apps", "apps", executeImmediately = true))
            list.add(TerminalSuggestion("ls", "ls", executeImmediately = true))
            list.add(TerminalSuggestion("pwd", "pwd", executeImmediately = true))
            list.add(TerminalSuggestion("battery", "battery", executeImmediately = true))
            list.add(TerminalSuggestion("clear", "clear", executeImmediately = true))

            return list
        }

        if (q == "r" || q == "reply" || q.startsWith("r ") || q.startsWith("reply ")) {
            val repliables = TerminalNotificationListenerService.getAllRepliableRecords()
            if (repliables.isNotEmpty()) {
                val latest = repliables.last()
                val targetName = if (latest.title.isNotBlank()) latest.title else latest.appLabel
                list.add(
                    TerminalSuggestion(
                        displayText = "💬 Reply: $targetName (\"${latest.text.take(20)}\")",
                        commandToFill = "r ",
                        executeImmediately = false
                    )
                )
                for (rec in repliables.takeLast(3).reversed()) {
                    val name = if (rec.title.isNotBlank()) rec.title else rec.appLabel
                    list.add(
                        TerminalSuggestion(
                            displayText = "#${rec.id} [${rec.appLabel}] $name",
                            commandToFill = "r ${rec.id} ",
                            executeImmediately = false
                        )
                    )
                }
                return list
            }
        }

        if (q.startsWith("pin ") || q.startsWith("unpin ")) {
            val isUnpin = q.startsWith("unpin ")
            val prefix = if (isUnpin) "unpin " else "pin "
            val sub = q.removePrefix(prefix).trim()

            if (isUnpin) {
                val pinned = getPinnedApps()
                val matched = if (sub.isEmpty()) pinned else pinned.filter { it.lowercase().contains(sub) }
                for (app in matched) {
                    list.add(TerminalSuggestion("unpin $app", "unpin $app", executeImmediately = true))
                }
            } else {
                if (sub.isEmpty() || "rm".startsWith(sub)) list.add(TerminalSuggestion("pin rm ", "pin rm ", executeImmediately = false))
                if (sub.isEmpty() || "list".startsWith(sub)) list.add(TerminalSuggestion("pin list", "pin list", executeImmediately = true))
                if (sub.isEmpty() || "clear".startsWith(sub)) list.add(TerminalSuggestion("pin clear", "pin clear", executeImmediately = true))
                if (sub.isEmpty() || "reset".startsWith(sub)) list.add(TerminalSuggestion("pin reset", "pin reset", executeImmediately = true))

                val apps = callbacks.getInstalledApps()
                val matchedApps = if (sub.isEmpty()) apps.take(8) else apps.filter { it.appLabel.lowercase().contains(sub) }.take(8)
                for (app in matchedApps) {
                    list.add(TerminalSuggestion("pin ${app.appLabel}", "pin ${app.appLabel}", executeImmediately = true))
                }
            }
            return list
        }

        if (q.startsWith("theme ")) {
            val sub = q.removePrefix("theme ").trim()
            val themeIds = TerminalTheme.ALL_THEMES.map { it.id }
            for (t in themeIds) {
                if (t.startsWith(sub)) {
                    list.add(TerminalSuggestion("theme $t", "theme $t", executeImmediately = true))
                }
            }
            return list
        }

        if (q == "wac" || q == "wa call" || q == "whatsapp call" ||
            q.startsWith("wac ") || q.startsWith("wa call ") || q.startsWith("whatsapp call ")
        ) {
            val prefix = when {
                q.startsWith("whatsapp call ") -> "whatsapp call "
                q.startsWith("wa call ") -> "wa call "
                q.startsWith("wac ") -> "wac "
                q == "wac" -> "wac "
                q.startsWith("whatsapp") -> "whatsapp call "
                else -> "wa call "
            }
            val target = q.removePrefix(prefix).trim()
            val matched = filterContactsForSuggestions(target)
            for (c in matched) {
                list.add(
                    TerminalSuggestion(
                        displayText = "🟢 WA Call: ${c.name} (${c.number})",
                        commandToFill = "$prefix${c.name}",
                        executeImmediately = true
                    )
                )
            }
            return list
        }

        if (q == "wam" || q == "wa msg" || q == "wa message" || q == "whatsapp msg" || q == "whatsapp message" ||
            q.startsWith("wam ") || q.startsWith("wa msg ") || q.startsWith("wa message ") ||
            q.startsWith("whatsapp msg ") || q.startsWith("whatsapp message ")
        ) {
            val prefix = when {
                q.startsWith("whatsapp message ") -> "whatsapp message "
                q.startsWith("whatsapp msg ") -> "whatsapp msg "
                q.startsWith("wa message ") -> "wa message "
                q.startsWith("wa msg ") -> "wa msg "
                q.startsWith("wam ") -> "wam "
                q == "wam" -> "wam "
                q.contains("message") -> if (q.startsWith("whatsapp")) "whatsapp message " else "wa message "
                else -> if (q.startsWith("whatsapp")) "whatsapp msg " else "wa msg "
            }
            val target = q.removePrefix(prefix).trim()
            if (!target.contains(" ")) {
                val matched = filterContactsForSuggestions(target)
                for (c in matched) {
                    list.add(
                        TerminalSuggestion(
                            displayText = "🟢 WA Msg: ${c.name} (${c.number})",
                            commandToFill = "$prefix${c.name} ",
                            executeImmediately = false
                        )
                    )
                }
            }
            return list
        }

        if (q == "wa" || q == "whatsapp" || q.startsWith("wa ") || q.startsWith("whatsapp ")) {
            val prefix = if (q.startsWith("whatsapp")) "whatsapp " else "wa "
            val sub = q.removePrefix(prefix).trim()

            if (sub.isEmpty()) {
                list.add(TerminalSuggestion("🟢 ${prefix}call ", "${prefix}call ", executeImmediately = false))
                list.add(TerminalSuggestion("🟢 ${prefix}msg ", "${prefix}msg ", executeImmediately = false))

                val topContacts = filterContactsForSuggestions("", 4)
                for (c in topContacts) {
                    list.add(
                        TerminalSuggestion(
                            displayText = "🟢 WA Call: ${c.name} (${c.number})",
                            commandToFill = "${prefix}call ${c.name}",
                            executeImmediately = true
                        )
                    )
                    list.add(
                        TerminalSuggestion(
                            displayText = "🟢 WA Msg: ${c.name} (${c.number})",
                            commandToFill = "${prefix}msg ${c.name} ",
                            executeImmediately = false
                        )
                    )
                }
            } else {
                if ("call".startsWith(sub)) {
                    list.add(TerminalSuggestion("🟢 ${prefix}call ", "${prefix}call ", executeImmediately = false))
                }
                if ("msg".startsWith(sub) || "message".startsWith(sub)) {
                    list.add(TerminalSuggestion("🟢 ${prefix}msg ", "${prefix}msg ", executeImmediately = false))
                }

                val matched = filterContactsForSuggestions(sub, 5)
                for (c in matched) {
                    list.add(
                        TerminalSuggestion(
                            displayText = "🟢 WA Call: ${c.name} (${c.number})",
                            commandToFill = "${prefix}call ${c.name}",
                            executeImmediately = true
                        )
                    )
                    list.add(
                        TerminalSuggestion(
                            displayText = "🟢 WA Msg: ${c.name} (${c.number})",
                            commandToFill = "${prefix}msg ${c.name} ",
                            executeImmediately = false
                        )
                    )
                }
            }
            return list
        }

        if (q == "callb" || q == "dialb" || q.startsWith("callb ") || q.startsWith("dialb ")) {
            val prefix = if (q.startsWith("dialb")) "dialb " else "callb "
            val target = when {
                q.startsWith("callb ") -> q.removePrefix("callb ").trim()
                q.startsWith("dialb ") -> q.removePrefix("dialb ").trim()
                else -> ""
            }

            val hasContactPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            if (!hasContactPerm) {
                list.add(
                    TerminalSuggestion(
                        displayText = "📞 Grant Contacts Permission",
                        commandToFill = prefix,
                        executeImmediately = false
                    )
                )
                return list
            }

            val matched = filterContactsForSuggestions(target)
            for (c in matched) {
                list.add(
                    TerminalSuggestion(
                        displayText = "✨ Brilliant: ${c.name} (${c.number})",
                        commandToFill = "$prefix${c.name}",
                        executeImmediately = true
                    )
                )
            }
            val targetDigits = target.replace("[^0-9+]".toRegex(), "")
            if (targetDigits.isNotEmpty() && matched.none { it.normalizedNumber == targetDigits }) {
                list.add(
                    TerminalSuggestion(
                        displayText = "✨ Brilliant: Dial $target",
                        commandToFill = "$prefix$target",
                        executeImmediately = true
                    )
                )
            }
            return list
        }

        if (q == "call" || q == "dial" || q.startsWith("call ") || q.startsWith("dial ")) {
            val prefix = if (q.startsWith("dial")) "dial " else "call "
            val target = when {
                q.startsWith("call ") -> q.removePrefix("call ").trim()
                q.startsWith("dial ") -> q.removePrefix("dial ").trim()
                else -> ""
            }

            val hasContactPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            if (!hasContactPerm) {
                list.add(
                    TerminalSuggestion(
                        displayText = "📞 Grant Contacts Permission",
                        commandToFill = prefix,
                        executeImmediately = false
                    )
                )
                return list
            }

            val matched = filterContactsForSuggestions(target)
            for (c in matched) {
                list.add(
                    TerminalSuggestion(
                        displayText = "📞 ${c.name} (${c.number})",
                        commandToFill = "$prefix${c.name}",
                        executeImmediately = true
                    )
                )
            }
            val targetDigits = target.replace("[^0-9+]".toRegex(), "")
            if (targetDigits.isNotEmpty() && matched.none { it.normalizedNumber == targetDigits }) {
                list.add(
                    TerminalSuggestion(
                        displayText = "📞 Dial $target",
                        commandToFill = "$prefix$target",
                        executeImmediately = true
                    )
                )
            }
            return list
        }

        for (cmd in commands) {
            if (cmd.startsWith(q)) {
                list.add(TerminalSuggestion(cmd, cmd, executeImmediately = false))
            }
        }

        val appQuery = if (q.startsWith("open ")) q.removePrefix("open ") else q
        val apps = callbacks.getInstalledApps()
        val matchedApps = apps.filter { it.appLabel.lowercase().contains(appQuery) }.take(6)

        for (app in matchedApps) {
            list.add(
                TerminalSuggestion(
                    displayText = app.appLabel,
                    commandToFill = app.appLabel,
                    executeImmediately = true
                )
            )
        }

        return list
    }

    private fun getBatteryPercentage(): Int {
        val ifilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val batteryStatus: Intent? = context.registerReceiver(null, ifilter)
        val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100 / scale.toFloat()).toInt() else 100
    }
}
