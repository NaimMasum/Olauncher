package app.olauncher.ui.terminal

import android.app.ActivityManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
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
import app.olauncher.service.TerminalMusicManager
import app.olauncher.BuildConfig
import app.olauncher.data.AppModel
import app.olauncher.data.Prefs
import app.olauncher.data.SavedNotificationDatabase
import app.olauncher.data.SavedNotification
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
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TerminalCommandHandler(
    private val context: Context,
    private val prefs: Prefs,
    private val callbacks: Callbacks
) {

    companion object {
        private val SUGGESTION_COMMANDS = listOf(
            "help", "apps", "music", "player", "mp", "call", "callb", "wa", "wac", "wam", "whatsapp", "chrome",
            "cd", "pwd", "ls", "open", "info", "uninstall",
            "history", "pin", "unpin", "theme", "battery", "notif", "saved", "reply", "r", "time", "date",
            "device", "alias", "keycap", "hackanim", "hack", "matrix", "search", "settings", "mode", "clear", "stats", "status", "top", "ps"
        )
    }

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
        fun onRequestStoragePermission()
        fun onOpenMusicPlayer()
        fun onSelectMusicFolder()
        fun onAddLogs(items: List<TerminalLogItem>)
        fun onUpdateLiveLog(startIndex: Int, items: List<TerminalLogItem>)
        fun getCurrentLogCount(): Int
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
        if (isLiveStatsActive) {
            stopLiveStats()
            return
        }
        if (isHackAnimActive) {
            stopHackAnim()
            return
        }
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
        stopLiveStats()
        stopHackAnim()
        currentProcess?.destroyForcibly()
        currentProcess = null
    }

    private fun parseCommandTokens(input: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inDoubleQuotes = false
        var inSingleQuotes = false
        var escaped = false

        for (ch in input) {
            if (escaped) {
                current.append(ch)
                escaped = false
                continue
            }
            if (ch == '\\') {
                escaped = true
                continue
            }
            if (ch == '"' && !inSingleQuotes) {
                inDoubleQuotes = !inDoubleQuotes
                continue
            }
            if (ch == '\'' && !inDoubleQuotes) {
                inSingleQuotes = !inSingleQuotes
                continue
            }
            if (ch.isWhitespace() && !inDoubleQuotes && !inSingleQuotes) {
                if (current.isNotEmpty()) {
                    tokens.add(current.toString())
                    current.clear()
                }
            } else {
                current.append(ch)
            }
        }
        if (current.isNotEmpty()) {
            tokens.add(current.toString())
        }
        return tokens
    }

    // Suggestion result cache — avoids recomputing for the same query
    @Volatile private var lastSuggestionQuery: String? = null
    @Volatile private var lastSuggestions: List<TerminalSuggestion> = emptyList()

    fun execute(rawInput: String) {
        val input = rawInput.trim()
        if (input.isEmpty()) return

        if (isLiveStatsActive) {
            if (input.equals("q", ignoreCase = true) ||
                input.equals("quit", ignoreCase = true) ||
                input.equals("exit", ignoreCase = true) ||
                input.equals("esc", ignoreCase = true) ||
                input.equals("stop", ignoreCase = true) ||
                input.equals(":q", ignoreCase = true)
            ) {
                stopLiveStats()
                return
            }
            stopLiveStats()
        }

        if (isHackAnimActive) {
            if (input.equals("q", ignoreCase = true) ||
                input.equals("quit", ignoreCase = true) ||
                input.equals("exit", ignoreCase = true) ||
                input.equals("esc", ignoreCase = true) ||
                input.equals("stop", ignoreCase = true) ||
                input.equals(":q", ignoreCase = true)
            ) {
                stopHackAnim()
                return
            }
            stopHackAnim()
        }

        // Invalidate suggestion cache on command execution
        lastSuggestionQuery = null
        lastSuggestions = emptyList()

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

        val tokens = parseCommandTokens(resolvedInput)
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
            "saved" -> handleNotificationCommand(listOf("saved") + args)
            "reply", "r" -> handleReplyCommand(args)
            "time", "date" -> showTimeAndDate()
            "device", "uname", "neofetch" -> showDeviceInfo()
            "stats", "status", "top", "hud", "ps" -> handleSystemStatsCommand(args)
            "hackanim", "hack", "matrix", "cmatrix", "hollywood" -> handleHackAnimCommand(if (command == "matrix" || command == "cmatrix") listOf("matrix") + args else args)
            "alias" -> handleAlias(args)
            "keycap" -> handleKeycapCommand(args)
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
            "music", "player", "mp" -> {
                handleMusicCommand(args)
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

    /** Call once after terminal init to warm up the contacts cache in the background. */
    fun preloadContactsAsync() {
        shellExecutor.execute { getContacts() }
    }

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
        val trimmed = target.trim().trim('"', '\'')
        if (trimmed.isEmpty()) return emptyList()

        val contacts = getContacts()
        if (contacts.isEmpty()) return emptyList()

        val q = trimmed.lowercase()
        val qClean = q.replace("[^a-z0-9]".toRegex(), "")
        val qWords = q.split("\\s+".toRegex()).filter { it.isNotBlank() }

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

        // 7. Multi-word match (e.g. "John Doe" or "Doe John" matching contact "John Doe")
        if (matches.isEmpty() && qWords.size > 1) {
            matches = contacts.filter { c ->
                val nameLower = c.name.lowercase()
                qWords.all { word -> nameLower.contains(word) }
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

        val targetCleanQuotes = target.trim().trim('"', '\'')
        val targetLower = targetCleanQuotes.lowercase().trim()
        val targetClean = targetLower.replace("[^a-z0-9]".toRegex(), "")
        val targetDigits = target.replace("[^0-9+]".toRegex(), "")
        val targetWords = targetLower.split("\\s+".toRegex()).filter { it.isNotBlank() }

        return contacts.filter { c ->
            val nameLower = c.name.lowercase()
            val nameClean = nameLower.replace("[^a-z0-9]".toRegex(), "")
            nameLower.contains(targetLower) ||
            (targetClean.isNotEmpty() && nameClean.contains(targetClean)) ||
            (targetDigits.isNotEmpty() && c.normalizedNumber.contains(targetDigits)) ||
            (targetWords.size > 1 && targetWords.all { word -> nameLower.contains(word) })
        }.sortedWith(compareBy(
            { c ->
                val nameLower = c.name.lowercase()
                val nameClean = nameLower.replace("[^a-z0-9]".toRegex(), "")
                when {
                    nameLower == targetLower || (targetClean.isNotEmpty() && nameClean == targetClean) -> 0
                    nameLower.startsWith(targetLower) || (targetClean.isNotEmpty() && nameClean.startsWith(targetClean)) -> 1
                    nameLower.contains(targetLower) -> 2
                    targetWords.size > 1 && targetWords.all { nameLower.contains(it) } -> 3
                    targetClean.isNotEmpty() && nameClean.contains(targetClean) -> 4
                    else -> 5
                }
            },
            { it.name.lowercase() }
        )).take(maxCount)
    }

    private fun handleCall(rawTarget: String) {
        val trimmed = rawTarget.trim().trim('"', '\'')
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
        val trimmed = rawTarget.trim().trim('"', '\'')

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

    private data class WhatsAppMsgInput(
        val targetRaw: String,
        val messageRaw: String,
        val isQuoted: Boolean,
        val isQuoteOpen: Boolean
    )

    private fun parseWhatsAppMsgInput(sub: String): WhatsAppMsgInput {
        val trimmed = sub.trimStart()
        if (trimmed.isEmpty()) {
            return WhatsAppMsgInput("", "", isQuoted = false, isQuoteOpen = false)
        }

        val firstChar = trimmed[0]
        if (firstChar == '"' || firstChar == '\'') {
            val quoteChar = firstChar
            val closeIdx = trimmed.indexOf(quoteChar, 1)
            return if (closeIdx != -1) {
                val target = trimmed.substring(1, closeIdx).trim()
                val msg = trimmed.substring(closeIdx + 1).trim()
                WhatsAppMsgInput(target, msg, isQuoted = true, isQuoteOpen = false)
            } else {
                val target = trimmed.substring(1).trim()
                WhatsAppMsgInput(target, "", isQuoted = true, isQuoteOpen = true)
            }
        }

        // Check if starting token is a phone number (e.g. +88017... or 017...)
        val tokens = trimmed.split("\\s+".toRegex()).filter { it.isNotBlank() }
        if (tokens.isNotEmpty()) {
            val firstToken = tokens[0]
            val digitsOnly = firstToken.replace("[^0-9+]".toRegex(), "")
            if (firstToken.matches("^[+*#0-9\\s\\-()]+$".toRegex()) && digitsOnly.length >= 7) {
                val msg = tokens.drop(1).joinToString(" ").trim()
                return WhatsAppMsgInput(digitsOnly, msg, isQuoted = false, isQuoteOpen = false)
            }
        }

        // Unquoted contact matching: check from longest word prefix down to 1
        val contacts = getContacts()
        if (contacts.isNotEmpty() && tokens.isNotEmpty()) {
            for (i in tokens.size downTo 1) {
                val candidate = tokens.take(i).joinToString(" ")
                val hasMatch = contacts.any { it.name.equals(candidate, ignoreCase = true) }
                if (hasMatch) {
                    val msg = tokens.drop(i).joinToString(" ").trim()
                    return WhatsAppMsgInput(candidate, msg, isQuoted = false, isQuoteOpen = false)
                }
            }
        }

        // Fallback: entire string as target search query
        return WhatsAppMsgInput(trimmed.trim(), "", isQuoted = false, isQuoteOpen = false)
    }

    private fun parseWhatsAppTargetAndMessage(subArgs: List<String>): Pair<String, String> {
        if (subArgs.isEmpty()) return Pair("", "")
        if (subArgs.size == 1) return Pair(subArgs[0].trim().trim('"', '\''), "")

        // If the first argument was already a single quoted/clean token that matches a contact:
        val firstCandidate = subArgs[0].trim().trim('"', '\'')
        val firstMatches = findMatchingContacts(firstCandidate)
        if (firstMatches.any { it.name.equals(firstCandidate, ignoreCase = true) }) {
            return Pair(firstCandidate, subArgs.drop(1).joinToString(" ").trim())
        }

        // Reconstruct string to allow multi-token prefix detection
        val sub = subArgs.joinToString(" ")
        val parsed = parseWhatsAppMsgInput(sub)
        return Pair(parsed.targetRaw.trim('"', '\''), parsed.messageRaw)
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
                val target = args.drop(1).joinToString(" ").trim().trim('"', '\'')
                Pair(target, "")
            }
            isMsg -> {
                parseWhatsAppTargetAndMessage(args.drop(1))
            }
            else -> {
                parseWhatsAppTargetAndMessage(args)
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

    private fun handleMusicCommand(args: List<String>) {
        val musicMgr = TerminalMusicManager.getInstance(context)
        if (args.isEmpty()) {
            callbacks.onOpenMusicPlayer()
            val track = musicMgr.getCurrentTrack()
            if (track != null) {
                val state = if (musicMgr.isPlaying) "▶ Playing" else "⏸ Paused"
                callbacks.onAddLog(TerminalLogItem("♫ Terminal Music Player: ${track.title} ($state)", TerminalItemType.SUCCESS))
            } else {
                val count = musicMgr.getPlaylist().size
                callbacks.onAddLog(TerminalLogItem("♫ Terminal Music Player: $count tracks found in ${musicMgr.currentFolder}", TerminalItemType.SUCCESS))
            }
            callbacks.onAddLog(TerminalLogItem("Tip: Press ESC or tap [ESC: Bg] to return to terminal (plays in background).", TerminalItemType.OUTPUT))
            return
        }

        when (args[0].lowercase()) {
            "play", "start" -> {
                if (args.size > 1) {
                    val target = args.drop(1).joinToString(" ").trim()
                    val playlist = musicMgr.getPlaylist()
                    val idx = target.toIntOrNull()
                    if (idx != null && idx in 1..playlist.size) {
                        musicMgr.playTrack(idx - 1)
                        val t = musicMgr.getCurrentTrack()
                        callbacks.onOpenMusicPlayer()
                        callbacks.onAddLog(TerminalLogItem("▶ Playing [$idx/${playlist.size}]: ${t?.title}", TerminalItemType.SUCCESS))
                    } else {
                        val matchedIdx = playlist.indexOfFirst {
                            it.title.contains(target, ignoreCase = true) || it.artist.contains(target, ignoreCase = true)
                        }
                        if (matchedIdx >= 0) {
                            musicMgr.playTrack(matchedIdx)
                            val t = musicMgr.getCurrentTrack()
                            callbacks.onOpenMusicPlayer()
                            callbacks.onAddLog(TerminalLogItem("▶ Playing [${matchedIdx + 1}/${playlist.size}]: ${t?.title}", TerminalItemType.SUCCESS))
                        } else {
                            callbacks.onAddLog(TerminalLogItem("Track '$target' not found in current playlist.", TerminalItemType.ERROR))
                        }
                    }
                } else {
                    if (!musicMgr.isPlaying) {
                        musicMgr.togglePlayPause()
                    }
                    callbacks.onOpenMusicPlayer()
                    val t = musicMgr.getCurrentTrack()
                    if (t != null) {
                        callbacks.onAddLog(TerminalLogItem("▶ Playing: ${t.title}", TerminalItemType.SUCCESS))
                    } else {
                        callbacks.onAddLog(TerminalLogItem("No track loaded. Use 'music list' or 'music folder'.", TerminalItemType.OUTPUT))
                    }
                }
            }
            "pause" -> {
                if (musicMgr.isPlaying) {
                    musicMgr.togglePlayPause()
                    callbacks.onAddLog(TerminalLogItem("⏸ Playback paused.", TerminalItemType.OUTPUT))
                } else {
                    callbacks.onAddLog(TerminalLogItem("Music is already paused.", TerminalItemType.OUTPUT))
                }
            }
            "toggle" -> {
                musicMgr.togglePlayPause()
                val state = if (musicMgr.isPlaying) "▶ Playing" else "⏸ Paused"
                callbacks.onAddLog(TerminalLogItem(state, TerminalItemType.OUTPUT))
            }
            "next", "n" -> {
                musicMgr.playNext()
                val t = musicMgr.getCurrentTrack()
                callbacks.onAddLog(TerminalLogItem("⏭ Next: ${t?.title ?: "None"}", TerminalItemType.SUCCESS))
            }
            "prev", "p", "previous" -> {
                musicMgr.playPrev()
                val t = musicMgr.getCurrentTrack()
                callbacks.onAddLog(TerminalLogItem("⏮ Prev: ${t?.title ?: "None"}", TerminalItemType.SUCCESS))
            }
            "stop" -> {
                musicMgr.stop()
                callbacks.onAddLog(TerminalLogItem("⏹ Music playback stopped.", TerminalItemType.OUTPUT))
            }
            "list", "ls" -> {
                val list = musicMgr.getPlaylist()
                if (list.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("No music files found in: ${musicMgr.currentFolder}", TerminalItemType.OUTPUT))
                    callbacks.onAddLog(TerminalLogItem("Type 'music folder select' or 'music folder <path>' to choose a folder.", TerminalItemType.BANNER))
                } else {
                    callbacks.onAddLog(TerminalLogItem("♫ Music Folder: ${musicMgr.currentFolder} (${list.size} tracks):", TerminalItemType.BANNER))
                    list.take(30).forEachIndexed { index, track ->
                        val activeMarker = if (index == musicMgr.getCurrentIndex()) "▶ " else "  "
                        val durSec = track.durationMs / 1000
                        val durStr = String.format("%02d:%02d", durSec / 60, durSec % 60)
                        callbacks.onAddLog(TerminalLogItem("$activeMarker${index + 1}. ${track.title} - ${track.artist} [$durStr]", TerminalItemType.OUTPUT))
                    }
                    if (list.size > 30) {
                        callbacks.onAddLog(TerminalLogItem("... and ${list.size - 30} more tracks.", TerminalItemType.OUTPUT))
                    }
                    callbacks.onAddLog(TerminalLogItem("Type 'music play <#>' to play a track.", TerminalItemType.BANNER))
                }
            }
            "folder", "dir" -> {
                val discovered = musicMgr.discoverAudioFolders()
                if (args.size > 1) {
                    val sub = args[1]
                    if (sub.equals("select", ignoreCase = true) || sub.equals("choose", ignoreCase = true)) {
                        callbacks.onSelectMusicFolder()
                    } else {
                        val num = sub.toIntOrNull()
                        val path = if (num != null && num in 1..discovered.size) {
                            discovered[num - 1].path
                        } else {
                            args.drop(1).joinToString(" ").trim()
                        }
                        val count = musicMgr.scanMusicFolder(path)
                        musicMgr.currentFolder = path
                        callbacks.onAddLog(TerminalLogItem("📁 Music folder set to: $path ($count tracks found)", TerminalItemType.SUCCESS))
                    }
                } else {
                    val count = musicMgr.getPlaylist().size
                    callbacks.onAddLog(TerminalLogItem("Current music folder: ${musicMgr.currentFolder} ($count tracks)", TerminalItemType.OUTPUT))
                    if (discovered.isNotEmpty()) {
                        callbacks.onAddLog(TerminalLogItem("Discovered audio folders on device:", TerminalItemType.BANNER))
                        discovered.take(5).forEachIndexed { idx, df ->
                            val marker = if (df.path == musicMgr.currentFolder) "▶ " else "  "
                            callbacks.onAddLog(TerminalLogItem("$marker${idx + 1}. ${df.path} (${df.trackCount} tracks)", TerminalItemType.OUTPUT))
                        }
                        callbacks.onAddLog(TerminalLogItem("Type 'music folder <#>' or 'music folder select' or 'music folder <path>'", TerminalItemType.BANNER))
                    } else {
                        callbacks.onAddLog(TerminalLogItem("Usage: music folder <path> or music folder select", TerminalItemType.BANNER))
                    }
                }
            }
            "loop", "repeat" -> {
                val mode = musicMgr.cycleLoopMode()
                val label = when (mode) {
                    1 -> "🔁 Loop All"
                    2 -> "🔂 Loop One"
                    else -> "➡️ Loop Off"
                }
                callbacks.onAddLog(TerminalLogItem("Loop mode: $label", TerminalItemType.SUCCESS))
            }
            "shuffle", "shuf" -> {
                musicMgr.isShuffle = !musicMgr.isShuffle
                val state = if (musicMgr.isShuffle) "🔀 Shuffle On" else "Shuffle Off"
                callbacks.onAddLog(TerminalLogItem("Shuffle mode: $state", TerminalItemType.SUCCESS))
            }
            "status" -> {
                val t = musicMgr.getCurrentTrack()
                val state = if (musicMgr.isPlaying) "▶ Playing" else "⏸ Paused"
                val backendName = if (musicMgr.backend == TerminalMusicManager.MusicBackend.MUSICOLET) "Musicolet" else "Standalone"
                if (t != null) {
                    callbacks.onAddLog(TerminalLogItem("♫ [$backendName] $state: ${t.title} by ${t.artist}", TerminalItemType.SUCCESS))
                } else {
                    callbacks.onAddLog(TerminalLogItem("No track currently loaded ($backendName).", TerminalItemType.OUTPUT))
                }
            }
            "app", "musicolet", "openapp" -> {
                if (musicMgr.isMusicoletInstalled()) {
                    callbacks.onAddLog(TerminalLogItem("Launching Musicolet App...", TerminalItemType.SUCCESS))
                    musicMgr.openMusicoletApp(context)
                } else {
                    callbacks.onAddLog(TerminalLogItem("Musicolet is not installed on this device.", TerminalItemType.ERROR))
                }
            }
            "backend" -> {
                if (args.size > 1) {
                    when (args[1].lowercase()) {
                        "musicolet", "m" -> {
                            if (musicMgr.isMusicoletInstalled()) {
                                musicMgr.backend = TerminalMusicManager.MusicBackend.MUSICOLET
                                callbacks.onAddLog(TerminalLogItem("♫ Music backend set to: Musicolet [in.krosbits.musicolet]", TerminalItemType.SUCCESS))
                            } else {
                                callbacks.onAddLog(TerminalLogItem("Musicolet app is not installed on this device.", TerminalItemType.ERROR))
                            }
                        }
                        "local", "standalone", "s" -> {
                            musicMgr.backend = TerminalMusicManager.MusicBackend.STANDALONE
                            callbacks.onAddLog(TerminalLogItem("♫ Music backend set to: Standalone Local Player", TerminalItemType.SUCCESS))
                        }
                        else -> {
                            callbacks.onAddLog(TerminalLogItem("Usage: music backend [musicolet|local]", TerminalItemType.OUTPUT))
                        }
                    }
                } else {
                    val current = if (musicMgr.backend == TerminalMusicManager.MusicBackend.MUSICOLET) "Musicolet" else "Standalone Local Player"
                    callbacks.onAddLog(TerminalLogItem("Current music backend: $current", TerminalItemType.SUCCESS))
                    callbacks.onAddLog(TerminalLogItem("Usage: music backend musicolet | music backend local", TerminalItemType.OUTPUT))
                }
            }
            "open", "ui", "show" -> {
                callbacks.onOpenMusicPlayer()
            }
            "help", "-h", "--help" -> {
                callbacks.onAddLog(TerminalLogItem("♫ Terminal Music Player Commands:", TerminalItemType.BANNER))
                callbacks.onAddLog(TerminalLogItem("  music                     : Open interactive music player card", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music play [index|title]  : Play track or resume playback", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music pause               : Pause current playback", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music toggle              : Toggle play / pause", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music next | prev         : Play next / previous track", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music stop                : Stop playback", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music list                : List all tracks in current folder", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music folder [path|#|sel] : View or change music folder", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music loop                : Toggle loop (Off / All / One)", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music shuffle             : Toggle shuffle on / off", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music status              : View current track status", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music app                 : Launch Musicolet app directly", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  music backend [m|local]   : Switch backend (Musicolet / Local)", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("Tip: Press ESC or tap [ESC: Bg] to let music play in background.", TerminalItemType.SUCCESS))
            }
            else -> {
                callbacks.onAddLog(TerminalLogItem("Unknown music subcommand: '${args[0]}'", TerminalItemType.ERROR))
                callbacks.onAddLog(TerminalLogItem("Commands: music [play|pause|next|prev|stop|list|folder|loop|shuffle|status|app|backend|help]", TerminalItemType.OUTPUT))
            }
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
            "  notif [cmd]     : Notifications center & archive (saved, search, app, export, count, on/off, replies)",
            "  saved [n]       : View saved notifications from database (or 'notif saved')",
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
            "  music [cmd]     : Terminal Music Player (play, pause, next, prev, list, folder, loop, shuffle)",
            "  chrome [url]    : Open URL in Chrome (e.g. 'chrome open facebook.com')",
            "  keycap [cmd]    : Assign keyboard key to app on hold (e.g. 'keycap set f facebook')",
            "  hackanim [mode] : Live hacker animation & Matrix stream (exit with ESC or 'q')",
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
        val notifDb = SavedNotificationDatabase.getInstance(context)
        val savedCount = notifDb.getCount()

        if (args.isEmpty()) {
            val isEnabled = prefs.terminalNotificationsEnabled
            val isGranted = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            val appsCount = prefs.terminalNotificationApps.size
            val appsStr = if (appsCount == 0) "All Apps" else "$appsCount selected apps"
            val repliableCount = history.count { it.canReply }

            callbacks.onAddLog(TerminalLogItem("── Terminal Notifications ───────────", TerminalItemType.BANNER))
            callbacks.onAddLog(TerminalLogItem("Status:       ${if (isEnabled) "Enabled (Live Feed Active)" else "Disabled (Live feed off)"}", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("Save Mode:    ${if (prefs.saveAllNotifications) "Enabled (Auto-saving all notifications)" else "Disabled"}", TerminalItemType.SUCCESS))
            callbacks.onAddLog(TerminalLogItem("Database:     $savedCount saved notifications in history", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("Permission:   ${if (isGranted) "Granted" else "Missing (tap Settings to enable)"}", if (isGranted) TerminalItemType.OUTPUT else TerminalItemType.ERROR))
            callbacks.onAddLog(TerminalLogItem("Filter:       $appsStr", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("Live Session: ${history.size} notifications ($repliableCount repliable)", TerminalItemType.OUTPUT))

            if (history.isNotEmpty()) {
                callbacks.onAddLog(TerminalLogItem("Recent Feed:", TerminalItemType.BANNER))
                val recentFive = history.takeLast(5)
                for (rec in recentFive) {
                    callbacks.onAddLog(formatNotificationItem(rec.id, rec.time, rec.appLabel, rec.packageName, rec.title, rec.text, rec.canReply))
                }
            }

            callbacks.onAddLog(TerminalLogItem("Commands:", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif saved [n]     : View saved notifications from database", TerminalItemType.SUCCESS))
            callbacks.onAddLog(TerminalLogItem("  notif search <term> : Search saved notifications", TerminalItemType.SUCCESS))
            callbacks.onAddLog(TerminalLogItem("  notif app <name>    : Filter saved notifications by app", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif export        : Export all saved notifications to ~/saved_notifications.txt", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif count         : Show total count of saved notifications", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  r <message>         : Quick reply to latest incoming message", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  r <id> <msg>        : Reply to notification by #ID", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif on / off      : Toggle live notifications in terminal", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif history       : Show session notification history with #IDs", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif clear saved   : Clear saved notifications database", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("  notif settings      : Open Android Notification Access", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
            return
        }

        when (args[0].lowercase()) {
            "saved", "all", "archive", "list" -> {
                val limit = if (args.size > 1) {
                    if (args[1].lowercase() == "all") 200 else args[1].toIntOrNull() ?: 20
                } else {
                    20
                }
                val savedList = notifDb.getAll(limit = limit)
                if (savedList.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("No saved notifications found in database yet.", TerminalItemType.OUTPUT))
                } else {
                    callbacks.onAddLog(TerminalLogItem("── Saved Notifications (${savedList.size} of $savedCount) ───────────", TerminalItemType.BANNER))
                    for (n in savedList) {
                        callbacks.onAddLog(formatNotificationItem(n.replyId, n.timestamp, n.appLabel, n.packageName, n.title, n.text, n.canReply))
                    }
                    callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
                }
            }
            "search", "find" -> {
                val query = args.drop(1).joinToString(" ").trim()
                if (query.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("Usage: notif search <keyword/app/name>", TerminalItemType.ERROR))
                    return
                }
                val results = notifDb.search(query, limit = 50)
                if (results.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("No saved notifications matching '$query'.", TerminalItemType.OUTPUT))
                } else {
                    callbacks.onAddLog(TerminalLogItem("── Search Results for '$query' (${results.size}) ───────────", TerminalItemType.BANNER))
                    for (n in results) {
                        callbacks.onAddLog(formatNotificationItem(n.replyId, n.timestamp, n.appLabel, n.packageName, n.title, n.text, n.canReply))
                    }
                    callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
                }
            }
            "app" -> {
                val appName = args.drop(1).joinToString(" ").trim()
                if (appName.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("Usage: notif app <app_name>", TerminalItemType.ERROR))
                    return
                }
                val results = notifDb.getByPackage(appName, limit = 50)
                if (results.isEmpty()) {
                    callbacks.onAddLog(TerminalLogItem("No saved notifications found for app '$appName'.", TerminalItemType.OUTPUT))
                } else {
                    callbacks.onAddLog(TerminalLogItem("── Saved Notifications for '$appName' (${results.size}) ───────────", TerminalItemType.BANNER))
                    for (n in results) {
                        callbacks.onAddLog(formatNotificationItem(n.replyId, n.timestamp, n.appLabel, n.packageName, n.title, n.text, n.canReply))
                    }
                    callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
                }
            }
            "count" -> {
                callbacks.onAddLog(TerminalLogItem("Total saved notifications in database: $savedCount", TerminalItemType.SUCCESS))
            }
            "export" -> {
                val exportFile = File(getDefaultDirectory(), "saved_notifications.txt")
                val count = notifDb.exportToFile(exportFile)
                if (count >= 0) {
                    callbacks.onAddLog(TerminalLogItem("✓ Exported $count notifications to ~/saved_notifications.txt", TerminalItemType.SUCCESS))
                    callbacks.onAddLog(TerminalLogItem("Use 'cat saved_notifications.txt' to view in terminal.", TerminalItemType.OUTPUT))
                } else {
                    callbacks.onAddLog(TerminalLogItem("Failed to export notifications.", TerminalItemType.ERROR))
                }
            }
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
                    callbacks.onAddLog(TerminalLogItem("Terminal live notifications enabled! Incoming messages will stream to terminal.", TerminalItemType.SUCCESS))
                }
            }
            "off", "disable" -> {
                prefs.terminalNotificationsEnabled = false
                callbacks.onAddLog(TerminalLogItem("Terminal live notifications disabled. (Notifications are still saved in database)", TerminalItemType.OUTPUT))
            }
            "history", "log", "recent" -> {
                if (history.isEmpty()) {
                    val saved = notifDb.getAll(limit = 20)
                    if (saved.isEmpty()) {
                        callbacks.onAddLog(TerminalLogItem("No notifications captured yet.", TerminalItemType.OUTPUT))
                    } else {
                        callbacks.onAddLog(TerminalLogItem("── Saved Notification History (${saved.size}) ───────────", TerminalItemType.BANNER))
                        for (rec in saved) {
                            callbacks.onAddLog(formatNotificationItem(rec.replyId, rec.timestamp, rec.appLabel, rec.packageName, rec.title, rec.text, rec.canReply))
                        }
                        callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
                    }
                } else {
                    callbacks.onAddLog(TerminalLogItem("── Notification History (${history.size}) ───────────", TerminalItemType.BANNER))
                    for (rec in history) {
                        callbacks.onAddLog(formatNotificationItem(rec.id, rec.time, rec.appLabel, rec.packageName, rec.title, rec.text, rec.canReply))
                    }
                    callbacks.onAddLog(TerminalLogItem("─────────────────────────────────────", TerminalItemType.BANNER))
                }
            }
            "clear" -> {
                if (args.size > 1 && (args[1].lowercase() == "saved" || args[1].lowercase() == "db" || args[1].lowercase() == "all")) {
                    val count = notifDb.clearAll()
                    callbacks.onAddLog(TerminalLogItem("Cleared $count saved notifications from database.", TerminalItemType.SUCCESS))
                } else {
                    synchronized(TerminalNotificationListenerService.recentHistory) {
                        TerminalNotificationListenerService.recentHistory.clear()
                    }
                    callbacks.onAddLog(TerminalLogItem("Live notification feed cleared. (Use 'notif clear saved' to clear database)", TerminalItemType.SUCCESS))
                }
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
                // Also save to database
                notifDb.save(nonRepliableRecord)
                notifDb.save(repliableRecord)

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
                callbacks.onAddLog(TerminalLogItem("💡 Test notifications created and saved to DB! Type 'r Got it!' to test.", TerminalItemType.SUCCESS))
            }
            else -> {
                callbacks.onAddLog(TerminalLogItem("Usage: notif [saved|search|app|export|count|on|off|history|replies|clear|apps|test|settings]", TerminalItemType.ERROR))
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

    private fun renderGraphBar(percent: Int, width: Int = 12): String {
        val clamped = percent.coerceIn(0, 100)
        val filled = (clamped * width) / 100
        val empty = (width - filled).coerceAtLeast(0)
        return "█".repeat(filled) + "░".repeat(empty)
    }

    private var liveStatsScheduler: ScheduledExecutorService? = null
    @Volatile private var isLiveStatsActive: Boolean = false
    private var liveStatsStartIndex: Int = -1

    fun isLiveStatsRunning(): Boolean = isLiveStatsActive

    fun stopLiveStats() {
        if (!isLiveStatsActive) return
        isLiveStatsActive = false
        try {
            liveStatsScheduler?.shutdownNow()
            liveStatsScheduler = null
        } catch (e: Exception) {
            // Ignore
        }
        liveStatsStartIndex = -1
        callbacks.onRunningStateChanged(false)
        callbacks.onAddLog(TerminalLogItem("[Live status ended. Press 'status' to restart]", TerminalItemType.OUTPUT))
    }

    fun startLiveStats() {
        stopLiveStats()
        isLiveStatsActive = true
        callbacks.onRunningStateChanged(true)

        liveStatsStartIndex = callbacks.getCurrentLogCount()
        val initialItems = buildSystemStatsItems(isLive = true)
        callbacks.onAddLogs(initialItems)

        liveStatsScheduler = Executors.newSingleThreadScheduledExecutor().apply {
            scheduleWithFixedDelay({
                if (!isLiveStatsActive) return@scheduleWithFixedDelay
                try {
                    val updatedItems = buildSystemStatsItems(isLive = true)
                    mainHandler.post {
                        if (isLiveStatsActive && liveStatsStartIndex >= 0) {
                            callbacks.onUpdateLiveLog(liveStatsStartIndex, updatedItems)
                        }
                    }
                } catch (e: Exception) {
                    // Ignore
                }
            }, 1200L, 1200L, TimeUnit.MILLISECONDS)
        }
    }

    private fun handleSystemStatsCommand(args: List<String>) {
        if (args.contains("once") || args.contains("-1") || args.contains("static")) {
            val items = buildSystemStatsItems(isLive = false)
            callbacks.onAddLogs(items)
        } else {
            startLiveStats()
        }
    }

    private fun buildSystemStatsItems(isLive: Boolean = true): List<TerminalLogItem> {
        val result = mutableListOf<TerminalLogItem>()
        val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        actManager?.getMemoryInfo(memInfo)

        val totalRamMb = memInfo.totalMem / (1024 * 1024)
        val availRamMb = memInfo.availMem / (1024 * 1024)
        val usedRamMb = (totalRamMb - availRamMb).coerceAtLeast(0L)
        val ramPercent = if (totalRamMb > 0) ((usedRamMb * 100) / totalRamMb).toInt() else 0

        val cores = Runtime.getRuntime().availableProcessors()
        var totalLoadSum = 0f
        var validCores = 0
        for (i in 0 until cores) {
            val cur = try { File("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq").readText().trim().toLong() } catch (e: Exception) { 0L }
            val max = try { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() } catch (e: Exception) { 0L }
            val min = try { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_min_freq").readText().trim().toLong() } catch (e: Exception) { 0L }
            if (cur > 0 && max > min) {
                totalLoadSum += ((cur - min).toFloat() / (max - min).toFloat()) * 100f
                validCores++
            }
        }
        val cpuAvg = if (validCores > 0) (totalLoadSum / validCores).toInt().coerceIn(1, 100) else 15

        // GPU load sampling
        val gpuPercent = try {
            val gpuSysfs = listOf(
                "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
                "/sys/devices/platform/kgsl-3d0.0/kgsl/kgsl-3d0/gpu_busy_percentage",
                "/sys/class/misc/mali0/device/utilization"
            )
            var found = -1
            for (p in gpuSysfs) {
                val f = File(p)
                if (f.exists()) {
                    val raw = f.readText().trim().filter { it.isDigit() }
                    if (raw.isNotEmpty()) {
                        found = raw.toInt().coerceIn(0, 100)
                        break
                    }
                }
            }
            if (found >= 0) found else (cpuAvg / 2).coerceIn(4, 50)
        } catch (e: Exception) {
            (cpuAvg / 2).coerceIn(4, 50)
        }

        // Device Usage today
        var usagePercent = 0
        val deviceUsageStr = try {
            val eventLogWrapper = app.olauncher.helper.usageStats.EventLogWrapper(context)
            val cal = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            val timeSpent = eventLogWrapper.aggregateSimpleUsageStats(
                eventLogWrapper.aggregateForegroundStats(
                    eventLogWrapper.getForegroundStatsByTimestamps(cal.timeInMillis, System.currentTimeMillis())
                )
            )
            usagePercent = if (timeSpent > 0L) {
                ((timeSpent * 100L) / (8 * 3600 * 1000L)).toInt().coerceIn(1, 100)
            } else 0
            val totalM = timeSpent / (1000 * 60)
            val h = totalM / 60
            val m = totalM % 60
            if (h > 0) "${h}h ${m}m" else "${m}m"
        } catch (e: Exception) {
            "No permission"
        }

        val uptimeHours = SystemClock.elapsedRealtime() / (1000 * 60 * 60)
        val uptimeMins = (SystemClock.elapsedRealtime() / (1000 * 60)) % 60

        // Visual Graphs Section
        val title = if (isLive) "── Live Resource Monitor [LIVE] ─────" else "── System Status & Resource Graph ────"
        result.add(TerminalLogItem(title, TerminalItemType.BANNER))
        result.add(TerminalLogItem("CPU  [${renderGraphBar(cpuAvg)}] ${cpuAvg.toString().padStart(3)}%  ($cores Cores)", TerminalItemType.OUTPUT))
        result.add(TerminalLogItem("GPU  [${renderGraphBar(gpuPercent)}] ${gpuPercent.toString().padStart(3)}%  (3D Engine)", TerminalItemType.OUTPUT))
        result.add(TerminalLogItem("RAM  [${renderGraphBar(ramPercent)}] ${ramPercent.toString().padStart(3)}%  ($usedRamMb MB / $totalRamMb MB)", TerminalItemType.OUTPUT))
        result.add(TerminalLogItem("USE  [${renderGraphBar(usagePercent)}] ${usagePercent.toString().padStart(3)}%  ($deviceUsageStr / 8h)", TerminalItemType.ERROR))
        result.add(TerminalLogItem("Uptime: ${uptimeHours}h ${uptimeMins}m | Free: ${availRamMb}MB | LowMem: ${if (memInfo.lowMemory) "YES" else "No"}", TerminalItemType.SUCCESS))

        // Running & Recent Apps Section
        val pm = context.packageManager
        val now = System.currentTimeMillis()
        val ownPid = android.os.Process.myPid()
        val ownMemMb = try {
            val pMems = actManager?.getProcessMemoryInfo(intArrayOf(ownPid))
            if (!pMems.isNullOrEmpty()) pMems[0].totalPss / 1024 else 0
        } catch (e: Exception) { 0 }

        // Query active services (e.g. music player, foreground services)
        val activeServicePackages = try {
            @Suppress("DEPRECATION")
            actManager?.getRunningServices(30)?.map { it.service.packageName }?.toSet() ?: emptySet()
        } catch (e: Exception) { emptySet() }

        // Query usage stats for today
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        val usageStats = try {
            val cal = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            usm?.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, cal.timeInMillis, now)
                ?.filter { it.lastTimeUsed > 0 && it.packageName != context.packageName }
                ?.sortedByDescending { it.lastTimeUsed } ?: emptyList()
        } catch (e: Exception) { emptyList() }

        fun resolveName(pkg: String): String {
            return try {
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(ai).toString()
            } catch (e: Exception) {
                pkg.substringAfterLast(".").replaceFirstChar { it.uppercase() }
            }
        }

        fun formatTimeAgo(ts: Long): String {
            val diff = now - ts
            if (diff < 30_000L) return "Active"
            val mins = diff / (60 * 1000L)
            if (mins < 60) return "${mins}m ago"
            val hours = mins / 60
            if (hours < 24) return "${hours}h ago"
            return "${hours / 24}d ago"
        }

        fun formatDuration(ms: Long): String {
            if (ms <= 0L) return "--"
            val totalM = ms / (60 * 1000L)
            val h = totalM / 60
            val m = totalM % 60
            return if (h > 0) "${h}h ${m}m" else "${m}m"
        }

        data class ProcessRow(
            val name: String,
            val state: String,
            val timeUsed: String,
            val lastActive: String,
            val isHighlight: Boolean
        )

        val rows = mutableListOf<ProcessRow>()
        // 1. Own Launcher Process (PID & real PSS memory)
        val ownMemStr = if (ownMemMb > 0) "FG(${ownMemMb}M)" else "FG"
        rows.add(ProcessRow(
            name = "term_lunch",
            state = ownMemStr,
            timeUsed = "--",
            lastActive = "Active",
            isHighlight = true
        ))

        // 2. Recent & Active Apps from UsageStats
        val seenPackages = mutableSetOf(context.packageName)
        for (u in usageStats) {
            if (seenPackages.contains(u.packageName)) continue
            seenPackages.add(u.packageName)
            val appName = resolveName(u.packageName)
            val isSvc = activeServicePackages.contains(u.packageName)
            val diff = now - u.lastTimeUsed
            val stateStr = when {
                isSvc -> "FG-SVC"
                diff < 60_000L -> "ACTIVE"
                diff < 5 * 60_000L -> "RECENT"
                else -> "CACHED"
            }
            rows.add(ProcessRow(
                name = appName,
                state = stateStr,
                timeUsed = formatDuration(u.totalTimeInForeground),
                lastActive = formatTimeAgo(u.lastTimeUsed),
                isHighlight = stateStr == "ACTIVE" || stateStr == "FG-SVC"
            ))
            if (rows.size >= 10) break
        }

        // 3. Fallback to runningAppProcesses if usageStats was empty
        if (rows.size <= 1) {
            val runningProcesses = actManager?.runningAppProcesses ?: emptyList()
            for (proc in runningProcesses) {
                if (proc.processName == context.packageName) continue
                val name = resolveName(proc.processName)
                rows.add(ProcessRow(
                    name = name,
                    state = if (proc.importance <= 100) "FG" else "BG",
                    timeUsed = "--",
                    lastActive = "Active",
                    isHighlight = proc.importance <= 100
                ))
                if (rows.size >= 10) break
            }
        }

        result.add(TerminalLogItem("── Active & Recent Processes (${rows.size}) ─────────", TerminalItemType.BANNER))
        result.add(TerminalLogItem(String.format("%-13s %-9s %-8s %s", "NAME", "STATE", "USED", "ACTIVE"), TerminalItemType.OUTPUT))
        for (row in rows) {
            val line = String.format("%-13s %-9s %-8s %s", row.name.take(12), row.state.take(9), row.timeUsed.take(7), row.lastActive)
            val itemType = if (row.isHighlight) TerminalItemType.SUCCESS else TerminalItemType.OUTPUT
            result.add(TerminalLogItem(line, itemType))
        }
        if (isLive) {
            result.add(TerminalLogItem("[LIVE • 1.2s refresh • Press ESC or type 'q' to exit]", TerminalItemType.BANNER))
        }
        result.add(TerminalLogItem("──────────────────────────────────────", TerminalItemType.BANNER))
        return result
    }

    private var hackAnimScheduler: ScheduledExecutorService? = null
    @Volatile private var isHackAnimActive: Boolean = false
    private var hackAnimStartIndex: Int = -1
    private var hackAnimFrame: Int = 0
    private var hackAnimMode: String = "cyber"

    fun isHackAnimRunning(): Boolean = isHackAnimActive

    fun stopHackAnim() {
        if (!isHackAnimActive) return
        isHackAnimActive = false
        try {
            hackAnimScheduler?.shutdownNow()
            hackAnimScheduler = null
        } catch (e: Exception) {
            // Ignore
        }
        hackAnimStartIndex = -1
        hackAnimFrame = 0
        callbacks.onRunningStateChanged(false)
        callbacks.onAddLog(TerminalLogItem("[Hacking sequence terminated. Press 'hackanim' to restart]", TerminalItemType.OUTPUT))
    }

    fun startHackAnim(mode: String = "cyber") {
        stopLiveStats()
        stopHackAnim()
        isHackAnimActive = true
        hackAnimMode = mode
        hackAnimFrame = 0
        callbacks.onRunningStateChanged(true)

        hackAnimStartIndex = callbacks.getCurrentLogCount()
        val initialItems = buildHackAnimItems()
        callbacks.onAddLogs(initialItems)

        hackAnimScheduler = Executors.newSingleThreadScheduledExecutor().apply {
            scheduleWithFixedDelay({
                if (!isHackAnimActive) return@scheduleWithFixedDelay
                try {
                    hackAnimFrame++
                    val updatedItems = buildHackAnimItems()
                    mainHandler.post {
                        if (isHackAnimActive && hackAnimStartIndex >= 0) {
                            callbacks.onUpdateLiveLog(hackAnimStartIndex, updatedItems)
                        }
                    }
                } catch (e: Exception) {
                    // Ignore
                }
            }, 150L, 150L, TimeUnit.MILLISECONDS)
        }
    }

    private fun handleHackAnimCommand(args: List<String>) {
        if (args.isNotEmpty()) {
            when (args[0].lowercase()) {
                "matrix", "rain", "cmatrix" -> startHackAnim("matrix")
                "brute", "crack", "hash" -> startHackAnim("brute")
                "stop", "quit", "exit" -> stopHackAnim()
                "help", "?" -> {
                    callbacks.onAddLog(TerminalLogItem("HackAnim - Cyber Intrusion Live Animation:", TerminalItemType.SUCCESS))
                    callbacks.onAddLog(TerminalLogItem("  hackanim         : Launch full cyber intrusion HUD", TerminalItemType.OUTPUT))
                    callbacks.onAddLog(TerminalLogItem("  hackanim matrix  : Matrix cascading digital rain", TerminalItemType.OUTPUT))
                    callbacks.onAddLog(TerminalLogItem("  hackanim brute   : Cryptographic key brute-force stream", TerminalItemType.OUTPUT))
                    callbacks.onAddLog(TerminalLogItem("  ESC or 'q'       : Stop live animation at any time", TerminalItemType.OUTPUT))
                }
                else -> startHackAnim("cyber")
            }
        } else {
            startHackAnim("cyber")
        }
    }

    private val hackTargets = listOf(
        Pair("192.168.0.102:443", "GOV_MAINFRAME.SEC"),
        Pair("10.0.88.254:8080", "NEURAL_NET_GATEWAY"),
        Pair("172.16.4.19:9000", "QUANTUM_CIPHER_VAULT"),
        Pair("192.168.1.1:22", "CORE_ROUTER_KERNEL"),
        Pair("10.244.0.1:6443", "K8S_CLUSTER_CONTROL")
    )

    private val hackVectors = listOf(
        "KERNEL HEAP OVERFLOW (ROP CHAIN)",
        "RSA-4096 FACTORIZATION BYPASS",
        "ZERO-DAY BUFFER INJECTION [CVE-2026-991]",
        "BGP ROUTE HIJACK & PACKET SNIFF",
        "SIDE-CHANNEL CACHE TIMING ATTACK",
        "ROOTKIT MEMORY RESIDENT INJECTION"
    )

    private val hackLogPool = listOf(
        Pair("[>] Port 8443 TLS handshake spoofed", TerminalItemType.OUTPUT),
        Pair("[+] Memory segment 0x7fff0000 unlocked", TerminalItemType.SUCCESS),
        Pair("[+] Injected ROP-gadget: 2048 bytes", TerminalItemType.SUCCESS),
        Pair("[*] SHA-512 crypt cracked: 'sys_root_alpha'", TerminalItemType.BANNER),
        Pair("[!] ROOT PRIVILEGES ACQUIRED (uid=0)", TerminalItemType.ERROR),
        Pair("[+] Shadow password table dumped", TerminalItemType.SUCCESS),
        Pair("[>] Hijacking TLS session tokens...", TerminalItemType.OUTPUT),
        Pair("[+] Bypassing firewall rule #4092... OK", TerminalItemType.SUCCESS),
        Pair("[*] AES-256 master key extracted", TerminalItemType.BANNER),
        Pair("[!] KERNEL INTEGRITY COMPROMISED", TerminalItemType.ERROR),
        Pair("[+] Remote backdoor shell established", TerminalItemType.SUCCESS),
        Pair("[>] Exfiltrating encrypted payload (34 MB)...", TerminalItemType.OUTPUT)
    )

    private fun renderHackerProgressBar(percent: Int, width: Int = 16): String {
        val filled = ((percent.coerceIn(0, 100) * width) / 100)
        val empty = (width - filled).coerceAtLeast(0)
        return "█".repeat(filled) + "░".repeat(empty)
    }

    private fun buildHackAnimItems(): List<TerminalLogItem> {
        val result = mutableListOf<TerminalLogItem>()

        if (hackAnimMode == "matrix") {
            val glyphs = "0101100101010101ABCDEF0123456789XYZ#$%&*+-=<>~"
            val lines = 13
            val cols = 28
            val rand = java.util.Random(hackAnimFrame.toLong() * 31L)
            result.add(TerminalLogItem("── 🟢 MATRIX DIGITAL CASCADE [LIVE • ESC to exit] ──", TerminalItemType.BANNER))
            for (i in 0 until lines) {
                val sb = StringBuilder()
                for (c in 0 until cols) {
                    if (rand.nextInt(10) > 2) {
                        sb.append(glyphs[rand.nextInt(glyphs.length)])
                    } else {
                        sb.append(' ')
                    }
                }
                result.add(TerminalLogItem(sb.toString(), if (i % 2 == 0) TerminalItemType.SUCCESS else TerminalItemType.OUTPUT))
            }
            return result
        }

        if (hackAnimMode == "brute") {
            val hashChars = "abcdef0123456789"
            val spinners = arrayOf("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏")
            val sp = spinners[hackAnimFrame % spinners.size]
            val rand = java.util.Random(hackAnimFrame.toLong() * 17L)
            val crackPercent = ((hackAnimFrame * 4) % 102).coerceAtMost(100)
            val speed = ((hackAnimFrame % 23) * 0.4 + 12.6).toString().take(4)
            result.add(TerminalLogItem("── 🔑 CRYPTOGRAPHIC HASH CRACKER $sp ────────────────", TerminalItemType.BANNER))
            result.add(TerminalLogItem("TARGET : /etc/shadow [ALGORITHM: SHA-512 crypt]", TerminalItemType.OUTPUT))
            val curHash = (0 until 32).map { hashChars[rand.nextInt(hashChars.length)] }.joinToString("")
            result.add(TerminalLogItem("HASH   : $curHash...", TerminalItemType.OUTPUT))
            result.add(TerminalLogItem("SPEED  : ${speed}M hashes/sec | THREADS: 16", TerminalItemType.OUTPUT))
            result.add(TerminalLogItem("STATUS : [${renderHackerProgressBar(crackPercent, 18)}] $crackPercent%", TerminalItemType.SUCCESS))
            result.add(TerminalLogItem("── CANDIDATE KEY CYCLES ────────────────────────────", TerminalItemType.BANNER))
            val words = listOf("alpha_root", "delta#2026", "matrix_k9", "neural!sys", "zero_day$", "quantum_42", "admin_omega")
            for (w in words.take(5)) {
                val status = if (rand.nextBoolean()) "[CHECKING]" else "[MISMATCH]"
                result.add(TerminalLogItem("  > $w ... $status", TerminalItemType.OUTPUT))
            }
            if (crackPercent >= 90) {
                result.add(TerminalLogItem("[!] MATCH FOUND: 'sys_root_2026#omega'", TerminalItemType.ERROR))
                result.add(TerminalLogItem("[+] HASH PLAINTEXT RETRIEVED SUCCESSFULLY", TerminalItemType.SUCCESS))
            } else {
                result.add(TerminalLogItem("[>] Mutating wordlist with rule set 'best64'...", TerminalItemType.OUTPUT))
            }
            result.add(TerminalLogItem("── [LIVE BRUTE FORCE • Press ESC or 'q' to abort] ──", TerminalItemType.OUTPUT))
            return result
        }

        // Default mode: "cyber"
        val spinners = arrayOf("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏")
        val spinner = spinners[hackAnimFrame % spinners.size]
        val targetIdx = (hackAnimFrame / 40) % hackTargets.size
        val target = hackTargets[targetIdx]
        val vectorIdx = (hackAnimFrame / 40) % hackVectors.size
        val vector = hackVectors[vectorIdx]

        val cycleProgress = (hackAnimFrame % 40)
        val progressPercent = ((cycleProgress * 100) / 39).coerceIn(0, 100)
        val speedMb = ((hackAnimFrame % 19) * 0.7 + 11.2).toString().take(4)

        val statusTag = if ((hackAnimFrame / 4) % 2 == 0) "[BREACHING]" else "[INFILTRATE]"

        result.add(TerminalLogItem("─── ⚡ CYBER INTRUSION SUITE $spinner $statusTag ───", TerminalItemType.BANNER))
        result.add(TerminalLogItem("TARGET : ${target.first} [${target.second}]", TerminalItemType.OUTPUT))
        result.add(TerminalLogItem("VECTOR : $vector", TerminalItemType.OUTPUT))
        result.add(TerminalLogItem("PAYLOAD: [${renderHackerProgressBar(progressPercent, 16)}] ${progressPercent.toString().padStart(3)}% ($speedMb Gb/s)", TerminalItemType.SUCCESS))

        result.add(TerminalLogItem("── MATRIX MEMORY DUMP ──────────────────────", TerminalItemType.BANNER))
        val hexRand = java.util.Random(hackAnimFrame.toLong() * 43L)
        val hexChars = "0123456789ABCDEF"
        fun randHexByte(): String = "" + hexChars[hexRand.nextInt(16)] + hexChars[hexRand.nextInt(16)]

        val offset1 = "0x7fff" + (1000 + (hackAnimFrame * 11) % 8999).toString(16)
        val offset2 = "0x7fff" + (1000 + (hackAnimFrame * 11 + 16) % 8999).toString(16)
        result.add(TerminalLogItem("$offset1: ${randHexByte()} ${randHexByte()} ${randHexByte()} ${randHexByte()}  ${randHexByte()} ${randHexByte()} ${randHexByte()} ${randHexByte()}  [EXPLOIT]", TerminalItemType.OUTPUT))
        result.add(TerminalLogItem("$offset2: ${randHexByte()} ${randHexByte()} ${randHexByte()} ${randHexByte()}  ${randHexByte()} ${randHexByte()} ${randHexByte()} ${randHexByte()}  [OVERFLOW]", TerminalItemType.OUTPUT))

        val rainGlyphs = "010110010101ABCDEFXYZ#*+-~"
        val rainLine = (0 until 24).map { if (hexRand.nextInt(6) > 1) rainGlyphs[hexRand.nextInt(rainGlyphs.length)] else ' ' }.joinToString(" ")
        result.add(TerminalLogItem(rainLine.take(34), TerminalItemType.SUCCESS))

        result.add(TerminalLogItem("── LIVE EXPLOIT LOGS ─────────────────────", TerminalItemType.BANNER))
        val logOffset = (hackAnimFrame / 6) % hackLogPool.size
        for (i in 0 until 4) {
            val logItem = hackLogPool[(logOffset + i) % hackLogPool.size]
            result.add(TerminalLogItem(logItem.first, logItem.second))
        }

        result.add(TerminalLogItem("─── [LIVE HACK • Press ESC or 'q' to abort] ───", TerminalItemType.OUTPUT))
        return result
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

    @Volatile private var cachedAliases: Map<String, String>? = null
    @Volatile private var cachedKeycaps: Map<String, String>? = null

    private fun loadAliases(): Map<String, String> {
        cachedAliases?.let { return it }
        val raw = prefs.terminalAliases
        val parsed = if (raw.isBlank()) {
            emptyMap()
        } else {
            try {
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
        cachedAliases = parsed
        return parsed
    }

    private fun saveAliases(aliases: Map<String, String>) {
        cachedAliases = aliases.toMap()
        val json = JSONObject(aliases)
        prefs.terminalAliases = json.toString()
    }

    fun loadKeycaps(): MutableMap<String, String> {
        cachedKeycaps?.let { return it.toMutableMap() }
        val raw = prefs.terminalKeycaps
        val parsed = if (raw.isBlank()) {
            emptyMap()
        } else {
            try {
                val json = JSONObject(raw)
                val map = mutableMapOf<String, String>()
                val keys = json.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k.lowercase()] = json.getString(k)
                }
                map
            } catch (e: Exception) {
                emptyMap()
            }
        }
        cachedKeycaps = parsed
        return parsed.toMutableMap()
    }

    private fun saveKeycaps(map: Map<String, String>) {
        cachedKeycaps = map.toMap()
        val json = JSONObject(map)
        prefs.terminalKeycaps = json.toString()
    }

    fun getKeycapApp(key: String): AppModel.App? {
        val keycaps = cachedKeycaps ?: loadKeycaps()
        val appName = keycaps[key.lowercase()] ?: return null
        return findApp(appName)
    }

    fun logKeycapLaunch(key: String, app: AppModel.App) {
        if (isLiveStatsActive) {
            stopLiveStats()
        }
        if (isHackAnimActive) {
            stopHackAnim()
        }
        callbacks.onAddLog(TerminalLogItem("⚡ [$key] Launching ${app.appLabel}...", TerminalItemType.SUCCESS))
    }

    private fun handleKeycapCommand(args: List<String>) {
        val keycaps = loadKeycaps()

        if (args.isEmpty() || args[0].equals("list", ignoreCase = true)) {
            if (keycaps.isEmpty()) {
                callbacks.onAddLog(TerminalLogItem("No keycaps assigned.", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("Usage: keycap set <key> <app_name>", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("Example: keycap set f facebook", TerminalItemType.OUTPUT))
            } else {
                callbacks.onAddLog(TerminalLogItem("Keycap Quick-Launch Bindings (${keycaps.size}):", TerminalItemType.SUCCESS))
                for ((k, v) in keycaps.toSortedMap()) {
                    val app = findApp(v)
                    val label = app?.appLabel ?: v
                    callbacks.onAddLog(TerminalLogItem("  [$k] -> $label", TerminalItemType.OUTPUT))
                }
                callbacks.onAddLog(TerminalLogItem("Hold any assigned key on the keyboard to launch.", TerminalItemType.OUTPUT))
            }
            return
        }

        when (args[0].lowercase()) {
            "set", "add" -> {
                if (args.size < 3) {
                    callbacks.onAddLog(TerminalLogItem("Usage: keycap set <key> <app_name>", TerminalItemType.ERROR))
                    callbacks.onAddLog(TerminalLogItem("Example: keycap set f facebook", TerminalItemType.ERROR))
                    return
                }
                val key = args[1].lowercase()
                if (key.length != 1) {
                    callbacks.onAddLog(TerminalLogItem("Error: Key must be a single letter or number (e.g. 'f', 'c', '1').", TerminalItemType.ERROR))
                    return
                }
                val appQuery = args.subList(2, args.size).joinToString(" ")
                val app = findApp(appQuery)
                if (app == null) {
                    callbacks.onAddLog(TerminalLogItem("App '$appQuery' not found. Type 'apps' to see all installed apps.", TerminalItemType.ERROR))
                    return
                }
                keycaps[key] = app.appLabel
                saveKeycaps(keycaps)
                callbacks.onAddLog(TerminalLogItem("Keycap set: [$key] -> ${app.appLabel}", TerminalItemType.SUCCESS))
                callbacks.onAddLog(TerminalLogItem("Hold '$key' on keyboard to launch ${app.appLabel}.", TerminalItemType.OUTPUT))
            }
            "unset", "rm", "remove", "delete" -> {
                if (args.size < 2) {
                    callbacks.onAddLog(TerminalLogItem("Usage: keycap unset <key>", TerminalItemType.ERROR))
                    return
                }
                val key = args[1].lowercase()
                if (keycaps.remove(key) != null) {
                    saveKeycaps(keycaps)
                    callbacks.onAddLog(TerminalLogItem("Keycap removed for [$key].", TerminalItemType.SUCCESS))
                } else {
                    callbacks.onAddLog(TerminalLogItem("No keycap assigned for [$key].", TerminalItemType.ERROR))
                }
            }
            "clear" -> {
                keycaps.clear()
                saveKeycaps(keycaps)
                callbacks.onAddLog(TerminalLogItem("All keycaps cleared.", TerminalItemType.SUCCESS))
            }
            "help", "?" -> {
                callbacks.onAddLog(TerminalLogItem("Keycap Quick-Launch Usage:", TerminalItemType.SUCCESS))
                callbacks.onAddLog(TerminalLogItem("  keycap set <key> <app>  : Assign key to app (e.g. 'keycap set f facebook')", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  keycap unset <key>      : Remove key assignment (or 'keycap rm <key>')", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  keycap list             : Show all key bindings", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  keycap clear            : Clear all key bindings", TerminalItemType.OUTPUT))
            }
            else -> {
                if (args.size >= 2 && args[0].length == 1) {
                    val key = args[0].lowercase()
                    val appQuery = args.subList(1, args.size).joinToString(" ")
                    val app = findApp(appQuery)
                    if (app == null) {
                        callbacks.onAddLog(TerminalLogItem("App '$appQuery' not found. Type 'apps' to see all installed apps.", TerminalItemType.ERROR))
                        return
                    }
                    keycaps[key] = app.appLabel
                    saveKeycaps(keycaps)
                    callbacks.onAddLog(TerminalLogItem("Keycap set: [$key] -> ${app.appLabel}", TerminalItemType.SUCCESS))
                    callbacks.onAddLog(TerminalLogItem("Hold '$key' on keyboard to launch ${app.appLabel}.", TerminalItemType.OUTPUT))
                } else {
                    callbacks.onAddLog(TerminalLogItem("Unknown keycap command: ${args[0]}", TerminalItemType.ERROR))
                    callbacks.onAddLog(TerminalLogItem("Usage: keycap set <key> <app_name> (e.g. 'keycap set f facebook')", TerminalItemType.OUTPUT))
                }
            }
        }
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

        // Return cached results instantly when query hasn't changed
        if (query == lastSuggestionQuery) {
            return lastSuggestions
        }

        val list = mutableListOf<TerminalSuggestion>()

        val commands = SUGGESTION_COMMANDS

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

        if (q == "notif" || q == "notifications" || q.startsWith("notif ") || q.startsWith("notifications ") ||
            q == "saved" || q.startsWith("saved ")
        ) {
            val prefix = if (q.startsWith("notifications")) "notifications " else if (q.startsWith("saved")) "notif " else "notif "
            list.add(TerminalSuggestion("💾 ${prefix}saved (View saved notifications)", "${prefix}saved", executeImmediately = true))
            list.add(TerminalSuggestion("🔍 ${prefix}search <term> (Search notification history)", "${prefix}search ", executeImmediately = false))
            list.add(TerminalSuggestion("📱 ${prefix}app <name> (Filter by app)", "${prefix}app ", executeImmediately = false))
            list.add(TerminalSuggestion("📄 ${prefix}export (Export to ~/saved_notifications.txt)", "${prefix}export", executeImmediately = true))
            list.add(TerminalSuggestion("📊 ${prefix}count (Total count of saved notifications)", "${prefix}count", executeImmediately = true))
            list.add(TerminalSuggestion("💬 ${prefix}replies (Show repliable messages)", "${prefix}replies", executeImmediately = true))
            list.add(TerminalSuggestion("📜 ${prefix}history (Show recent history)", "${prefix}history", executeImmediately = true))
            list.add(TerminalSuggestion("⚡ ${prefix}on (Enable live feed in terminal)", "${prefix}on", executeImmediately = true))
            list.add(TerminalSuggestion("🛑 ${prefix}off (Disable live feed in terminal)", "${prefix}off", executeImmediately = true))
            list.add(TerminalSuggestion("🧹 ${prefix}clear saved (Clear saved database)", "${prefix}clear saved", executeImmediately = true))
            return list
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

        if (q == "keycap" || q.startsWith("keycap ")) {
            val sub = q.removePrefix("keycap").trim()
            val parts = sub.split("\\s+".toRegex()).filter { it.isNotEmpty() }
            if (parts.isEmpty()) {
                list.add(TerminalSuggestion("keycap set ", "keycap set ", executeImmediately = false))
                list.add(TerminalSuggestion("keycap list", "keycap list", executeImmediately = true))
                list.add(TerminalSuggestion("keycap clear", "keycap clear", executeImmediately = true))
                return list
            }
            when (parts[0].lowercase()) {
                "set", "add" -> {
                    if (parts.size == 1) {
                        list.add(TerminalSuggestion("keycap set f ", "keycap set f ", executeImmediately = false))
                    } else if (parts.size == 2) {
                        val key = parts[1]
                        val allApps = callbacks.getInstalledApps()
                        for (app in allApps.take(6)) {
                            list.add(TerminalSuggestion("keycap set $key ${app.appLabel}", "keycap set $key ${app.appLabel}", executeImmediately = true))
                        }
                    } else {
                        val key = parts[1]
                        val appQuery = parts.subList(2, parts.size).joinToString(" ")
                        val allApps = callbacks.getInstalledApps()
                        val matches = allApps.filter { it.appLabel.contains(appQuery, ignoreCase = true) }
                        for (app in matches.take(6)) {
                            list.add(TerminalSuggestion("keycap set $key ${app.appLabel}", "keycap set $key ${app.appLabel}", executeImmediately = true))
                        }
                    }
                }
                "rm", "remove", "unset" -> {
                    val currentKeycaps = loadKeycaps()
                    for (k in currentKeycaps.keys) {
                        list.add(TerminalSuggestion("keycap unset $k", "keycap unset $k", executeImmediately = true))
                    }
                }
                else -> {
                    if ("set".startsWith(parts[0])) list.add(TerminalSuggestion("keycap set ", "keycap set ", executeImmediately = false))
                    if ("list".startsWith(parts[0])) list.add(TerminalSuggestion("keycap list", "keycap list", executeImmediately = true))
                    if ("unset".startsWith(parts[0])) list.add(TerminalSuggestion("keycap unset ", "keycap unset ", executeImmediately = false))
                    if ("clear".startsWith(parts[0])) list.add(TerminalSuggestion("keycap clear", "keycap clear", executeImmediately = true))
                }
            }
            return list
        }

        if (q == "hack" || q == "hackanim" || q.startsWith("hack ") || q.startsWith("hackanim ") || q == "matrix" || q == "cmatrix") {
            list.add(TerminalSuggestion("⚡ hackanim (Cyber Intrusion Live HUD)", "hackanim", executeImmediately = true))
            list.add(TerminalSuggestion("🟢 hackanim matrix (Cascading Digital Rain)", "hackanim matrix", executeImmediately = true))
            list.add(TerminalSuggestion("🔑 hackanim brute (Crypto Key Cracker)", "hackanim brute", executeImmediately = true))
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
            val target = q.removePrefix(prefix).trim().trim('"', '\'')
            val matched = filterContactsForSuggestions(target)
            for (c in matched) {
                val fillName = if (c.name.contains(" ")) "\"${c.name}\"" else c.name
                list.add(
                    TerminalSuggestion(
                        displayText = "🟢 WA Call: ${c.name} (${c.number})",
                        commandToFill = "$prefix$fillName",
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
            val sub = q.removePrefix(prefix)
            val parsed = parseWhatsAppMsgInput(sub)

            if (parsed.isQuoted && !parsed.isQuoteOpen) {
                val contactName = parsed.targetRaw
                val msg = parsed.messageRaw
                if (msg.isEmpty()) {
                    list.add(TerminalSuggestion("🟢 Open chat with $contactName", "$prefix\"$contactName\"", executeImmediately = true))
                    list.add(TerminalSuggestion("📞 WA Call: $contactName", "wa call \"$contactName\"", executeImmediately = true))
                    list.add(TerminalSuggestion("💬 \"Hello\"", "$prefix\"$contactName\" Hello", executeImmediately = true))
                    list.add(TerminalSuggestion("💬 \"Call me\"", "$prefix\"$contactName\" Call me", executeImmediately = true))
                    list.add(TerminalSuggestion("💬 \"Where are you?\"", "$prefix\"$contactName\" Where are you?", executeImmediately = true))
                } else {
                    list.add(TerminalSuggestion("🟢 Send to $contactName: \"$msg\"", "$prefix\"$contactName\" $msg", executeImmediately = true))
                }
            } else {
                val target = parsed.targetRaw.trim().trim('"', '\'')
                val msg = parsed.messageRaw

                if (msg.isNotEmpty()) {
                    val fillName = if (target.contains(" ")) "\"$target\"" else target
                    list.add(TerminalSuggestion("🟢 Send to $target: \"$msg\"", "$prefix$fillName $msg", executeImmediately = true))
                } else {
                    val matched = filterContactsForSuggestions(target)
                    for (c in matched) {
                        val fillName = if (c.name.contains(" ")) "\"${c.name}\"" else c.name
                        list.add(
                            TerminalSuggestion(
                                displayText = "🟢 WA Msg: ${c.name} (${c.number})",
                                commandToFill = "$prefix$fillName ",
                                executeImmediately = false
                            )
                        )
                    }

                    val exactMatch = matched.firstOrNull { it.name.equals(target, ignoreCase = true) }
                    if (exactMatch != null) {
                        val fillName = if (exactMatch.name.contains(" ")) "\"${exactMatch.name}\"" else exactMatch.name
                        list.add(TerminalSuggestion("🟢 Open chat with ${exactMatch.name}", "$prefix$fillName", executeImmediately = true))
                        list.add(TerminalSuggestion("📞 WA Call: ${exactMatch.name}", "wa call $fillName", executeImmediately = true))
                    }
                }
            }
            return list
        }

        if (q == "wa" || q == "whatsapp" || q.startsWith("wa ") || q.startsWith("whatsapp ")) {
            val prefix = if (q.startsWith("whatsapp")) "whatsapp " else "wa "
            val sub = q.removePrefix(prefix).trim().trim('"', '\'')

            if (sub.isEmpty()) {
                list.add(TerminalSuggestion("🟢 ${prefix}call ", "${prefix}call ", executeImmediately = false))
                list.add(TerminalSuggestion("🟢 ${prefix}msg ", "${prefix}msg ", executeImmediately = false))

                val topContacts = filterContactsForSuggestions("", 4)
                for (c in topContacts) {
                    val fillName = if (c.name.contains(" ")) "\"${c.name}\"" else c.name
                    list.add(
                        TerminalSuggestion(
                            displayText = "🟢 WA Call: ${c.name} (${c.number})",
                            commandToFill = "${prefix}call $fillName",
                            executeImmediately = true
                        )
                    )
                    list.add(
                        TerminalSuggestion(
                            displayText = "🟢 WA Msg: ${c.name} (${c.number})",
                            commandToFill = "${prefix}msg $fillName ",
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
                    val fillName = if (c.name.contains(" ")) "\"${c.name}\"" else c.name
                    list.add(
                        TerminalSuggestion(
                            displayText = "🟢 WA Call: ${c.name} (${c.number})",
                            commandToFill = "${prefix}call $fillName",
                            executeImmediately = true
                        )
                    )
                    list.add(
                        TerminalSuggestion(
                            displayText = "🟢 WA Msg: ${c.name} (${c.number})",
                            commandToFill = "${prefix}msg $fillName ",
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
                q.startsWith("callb ") -> q.removePrefix("callb ").trim().trim('"', '\'')
                q.startsWith("dialb ") -> q.removePrefix("dialb ").trim().trim('"', '\'')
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
                val fillName = if (c.name.contains(" ")) "\"${c.name}\"" else c.name
                list.add(
                    TerminalSuggestion(
                        displayText = "✨ Brilliant: ${c.name} (${c.number})",
                        commandToFill = "$prefix$fillName",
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
                q.startsWith("call ") -> q.removePrefix("call ").trim().trim('"', '\'')
                q.startsWith("dial ") -> q.removePrefix("dial ").trim().trim('"', '\'')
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
                val fillName = if (c.name.contains(" ")) "\"${c.name}\"" else c.name
                list.add(
                    TerminalSuggestion(
                        displayText = "📞 ${c.name} (${c.number})",
                        commandToFill = "$prefix$fillName",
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

        if (q == "music" || q == "player" || q == "mp" || q.startsWith("music ") || q.startsWith("player ") || q.startsWith("mp ")) {
            val musicMgr = TerminalMusicManager.getInstance(context)
            val prefix = when {
                q.startsWith("player ") -> "player "
                q.startsWith("mp ") -> "mp "
                q.startsWith("music ") -> "music "
                else -> "music "
            }
            val sub = q.removePrefix(prefix).trim()

            if (sub.isEmpty()) {
                list.add(TerminalSuggestion("♫ Open Music Player", "${prefix}open", executeImmediately = true))
                val isPlaying = musicMgr.isPlaying
                if (isPlaying) {
                    list.add(TerminalSuggestion("⏸ Pause", "${prefix}pause", executeImmediately = true))
                } else {
                    list.add(TerminalSuggestion("▶ Play", "${prefix}play", executeImmediately = true))
                }
                list.add(TerminalSuggestion("⏭ Next", "${prefix}next", executeImmediately = true))
                list.add(TerminalSuggestion("⏮ Prev", "${prefix}prev", executeImmediately = true))
                if (musicMgr.isMusicoletInstalled()) {
                    list.add(TerminalSuggestion("🎵 Open Musicolet App", "${prefix}app", executeImmediately = true))
                }
                list.add(TerminalSuggestion("📋 List Tracks", "${prefix}list", executeImmediately = true))
                list.add(TerminalSuggestion("📁 Select Folder", "${prefix}folder", executeImmediately = true))
                list.add(TerminalSuggestion("⚙️ Backend (Musicolet/Local)", "${prefix}backend", executeImmediately = false))
                list.add(TerminalSuggestion("🔁 Toggle Loop", "${prefix}loop", executeImmediately = true))
                list.add(TerminalSuggestion("🔀 Toggle Shuffle", "${prefix}shuffle", executeImmediately = true))
                list.add(TerminalSuggestion("❓ Music Help", "${prefix}help", executeImmediately = true))
                list.add(TerminalSuggestion("⏹ Stop", "${prefix}stop", executeImmediately = true))
            } else if (sub.startsWith("backend")) {
                list.add(TerminalSuggestion("🎵 ${prefix}backend musicolet (Use Musicolet)", "${prefix}backend musicolet", executeImmediately = true))
                list.add(TerminalSuggestion("📁 ${prefix}backend local (Use Local Folder)", "${prefix}backend local", executeImmediately = true))
            } else if (sub.startsWith("play")) {
                val query = sub.removePrefix("play").trim()
                val playlist = musicMgr.getPlaylist()
                if (query.isEmpty()) {
                    list.add(TerminalSuggestion("▶ Play/Resume", "${prefix}play", executeImmediately = true))
                    playlist.take(5).forEachIndexed { idx, track ->
                        list.add(TerminalSuggestion("▶ ${idx + 1}. ${track.title}", "${prefix}play ${idx + 1}", executeImmediately = true))
                    }
                } else {
                    val filtered = playlist.filter {
                        it.title.lowercase().contains(query) || it.artist.lowercase().contains(query)
                    }.take(5)
                    for (t in filtered) {
                        val originalIdx = playlist.indexOf(t) + 1
                        list.add(TerminalSuggestion("▶ $originalIdx. ${t.title}", "${prefix}play $originalIdx", executeImmediately = true))
                    }
                }
            } else if (sub.startsWith("folder") || sub.startsWith("dir")) {
                list.add(TerminalSuggestion("📁 ${prefix}folder select (Browse folders)", "${prefix}folder select", executeImmediately = true))
                val discovered = musicMgr.discoverAudioFolders()
                discovered.take(4).forEachIndexed { idx, df ->
                    list.add(TerminalSuggestion("📁 ${idx + 1}. ${df.name} (${df.trackCount} tracks)", "${prefix}folder ${idx + 1}", executeImmediately = true))
                }
            } else {
                val subcommands = listOf("play", "pause", "next", "prev", "list", "folder", "loop", "shuffle", "stop", "status", "app", "backend", "help")
                for (sc in subcommands) {
                    if (sc.startsWith(sub)) {
                        list.add(TerminalSuggestion("♫ $prefix$sc", "$prefix$sc", executeImmediately = sc != "play" && sc != "folder"))
                    }
                }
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

        // Cache the result for this query
        lastSuggestionQuery = query
        lastSuggestions = list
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
