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
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.provider.ContactsContract
import android.util.Log
import app.olauncher.service.TerminalNotificationListenerService
import app.olauncher.service.TerminalMusicManager
import app.olauncher.BuildConfig
import app.olauncher.data.AppModel
import app.olauncher.data.Prefs
import app.olauncher.data.SavedNotificationDatabase
import app.olauncher.data.SavedNotification
import app.olauncher.helper.getUserHandleFromString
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
            "help", "t", "apps", "music", "player", "mp", "call", "callb", "wa", "wac", "wam", "whatsapp", "chrome",
            "cd", "pwd", "ls", "open", "info", "uninstall",
            "history", "pin", "unpin", "theme", "prompt", "font", "wallpaper", "battery", "notif", "saved", "reply", "r", "time", "date",
            "device", "alias", "keycap", "mute", "unmute", "ufo", "dino", "bloxx", "tetris", "breaker", "games", "hackanim", "hack", "matrix", "search", "setting", "settings", "mode", "clear", "stats", "status", "top", "ps"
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
        fun onKeyboardVisibilityChanged(visible: Boolean)
        fun onStatusBarChanged(show: Boolean)
        fun onFontChanged()
        fun onPickFontFile()
        fun onPickCustomColor(slotKey: String, slotLabel: String, currentHex: String)
        fun onFluidFullScreenFrame(active: Boolean, content: CharSequence? = null)
        fun getFluidFullScreenGridSize(): Pair<Int, Int>?
    }

    private var currentWorkingDir: File = getDefaultDirectory()
    private var previousDirectory: File? = null

    private val commandHistory = loadSavedHistory()
    private var historyIndex = commandHistory.size

    private fun loadSavedHistory(): ArrayList<String> {
        val list = ArrayList<String>()
        val raw = prefs.terminalCommandHistory
        if (raw.isNotBlank()) {
            try {
                val arr = org.json.JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i, "")
                    if (item.isNotBlank()) list.add(item)
                }
            } catch (_: Exception) {}
        }
        return list
    }

    private fun saveCommandHistory() {
        try {
            val arr = org.json.JSONArray()
            for (cmd in commandHistory) arr.put(cmd)
            prefs.terminalCommandHistory = arr.toString()
        } catch (_: Exception) {}
    }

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
        val theme = TerminalTheme.resolve(prefs)
        val pathPart = getDisplayPath()
        val ssb = SpannableStringBuilder()

        fun appendColored(text: String, color: Int) {
            val start = ssb.length
            ssb.append(text)
            val dimmed = TerminalTheme.applyFontDarkness(color, prefs.terminalFontDarkness)
            ssb.setSpan(ForegroundColorSpan(dimmed), start, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        when (prefs.terminalPromptStyle.lowercase()) {
            "kali", "kalizsh", "zsh" -> {
                appendColored("┌──(", theme.promptColor)
                appendColored("naim㉿android", theme.accentColor)
                appendColored(")-[", theme.promptColor)
                appendColored(pathPart, theme.pathColor)
                appendColored("]\n└─$ ", theme.promptColor)
            }
            "parrot" -> {
                appendColored("┌─[", theme.promptColor)
                appendColored("naim@android", theme.accentColor)
                appendColored("]─[", theme.promptColor)
                appendColored(pathPart, theme.pathColor)
                appendColored("]\n└──╼ $ ", theme.promptColor)
            }
            "arch" -> {
                appendColored("[", theme.secondaryColor)
                appendColored("naim@android ", theme.promptColor)
                appendColored(pathPart, theme.pathColor)
                appendColored("]$ ", theme.secondaryColor)
            }
            "powerline", "omz" -> {
                appendColored("╭─ ", theme.promptColor)
                appendColored("naim@android ", theme.accentColor)
                appendColored(pathPart, theme.pathColor)
                appendColored("\n╰─❯ ", theme.promptColor)
            }
            "cyber", "hacker" -> {
                appendColored("╔═[", theme.accentColor)
                appendColored("naim@android", theme.promptColor)
                appendColored("]═[", theme.accentColor)
                appendColored(pathPart, theme.pathColor)
                appendColored("]\n╚═► ", theme.accentColor)
            }
            "dos", "cmd" -> {
                val dosPath = if (pathPart == "~") "C:\\naim" else "C:${pathPart.replace('/', '\\')}"
                appendColored("$dosPath> ", theme.promptColor)
            }
            "minimal" -> {
                appendColored("$pathPart ", theme.pathColor)
                appendColored("❯ ", theme.promptColor)
            }
            else -> {
                appendColored("naim@android:", theme.promptColor)
                appendColored(pathPart, theme.pathColor)
                appendColored("$ ", theme.promptColor)
            }
        }
        return ssb
    }

    fun getInitialBanner(): List<TerminalLogItem> {
        val banner = mutableListOf<TerminalLogItem>()
        banner.add(TerminalLogItem("==========================================", TerminalItemType.BANNER))
        banner.add(TerminalLogItem("Welcome Naim", TerminalItemType.SUCCESS))
        banner.add(TerminalLogItem("Term Home Linux Terminal", TerminalItemType.BANNER))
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
        if (isTimerActive) {
            stopTerminalTimer()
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
        notifyUserActivity()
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
        val theme = TerminalTheme.resolve(prefs)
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
        stopFluidSensors()
        try {
            sfxExecutor.shutdownNow()
        } catch (_: Exception) {}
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
            while (commandHistory.size > 200) {
                commandHistory.removeAt(0)
            }
            saveCommandHistory()
        }
        historyIndex = commandHistory.size

        val echoBuilder = SpannableStringBuilder(getPromptText()).append(input)
        callbacks.onAddLog(TerminalLogItem(echoBuilder, TerminalItemType.COMMAND_ECHO))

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
            "ufo" -> handleUfoCommand(args)
            "dino", "trex", "runner" -> handleDinoCommand(args)
            "bloxx", "breaker", "brick", "bricks", "breakout" -> handleBloxxCommand(args)
            "tetris", "tet", "blocks" -> handleTetrisCommand(args)
            "mute" -> handleMuteCommand(args, forceUnmute = false)
            "unmute" -> handleMuteCommand(args, forceUnmute = true)
            "game", "games" -> handleGamesCommand(args)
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
            "setting", "settings" -> handleSettingsCommand(args)
            "wallpaper" -> handleWallpaperCommand(args)
            "font" -> handleFontCommand(args)
            "prompt" -> handlePromptCommand(args)
            "t", "toolbox", "tool" -> handleToolboxCommand(args)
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

    @Volatile private var isTorchEnabled: Boolean = false

    private fun handleToolboxCommand(args: List<String>) {
        if (args.isEmpty() || args[0].equals("help", ignoreCase = true) || args[0] == "?") {
            val items = listOf(
                TerminalLogItem("=== TOOLBOX (t) (tap any tool) ===", TerminalItemType.BANNER),
                TerminalLogItem("  [bt]   t bt       : Bluetooth settings / status", TerminalItemType.APP_ENTRY, actionCommand = "__t:bt"),
                TerminalLogItem("  [wifi] t wifi     : Wi-Fi quick panel / settings", TerminalItemType.APP_ENTRY, actionCommand = "__t:wifi"),
                TerminalLogItem("  [gps]  t gps      : Location / GPS settings", TerminalItemType.APP_ENTRY, actionCommand = "__t:gps"),
                TerminalLogItem("  [trc]  t trc      : Toggle Flashlight / Torch (${if (isTorchEnabled) "ON" else "OFF"})", TerminalItemType.APP_ENTRY, actionCommand = "__t:trc"),
                TerminalLogItem("  [vol]  t vol      : Sound / Volume panel", TerminalItemType.APP_ENTRY, actionCommand = "__t:vol"),
                TerminalLogItem("  [disp] t disp     : Display settings", TerminalItemType.APP_ENTRY, actionCommand = "__t:disp"),
                TerminalLogItem("  [alm]  t alm 10:20pm  (or 't alm 20min' timer)", TerminalItemType.SUCCESS),
                TerminalLogItem("  [tmr]  t tmr 20min    (terminal big red timer)", TerminalItemType.SUCCESS),
                TerminalLogItem("  Extra: t nfc | t data | t airplane", TerminalItemType.OUTPUT)
            )
            callbacks.onAddLogs(items)
            return
        }

        when (args[0].lowercase()) {
            "bt", "bluetooth" -> {
                val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(intent)
                    callbacks.onAddLog(TerminalLogItem("Opening Bluetooth controls...", TerminalItemType.SUCCESS))
                } catch (e: Exception) {
                    callbacks.onAddLog(TerminalLogItem("Failed to open Bluetooth: ${e.message}", TerminalItemType.ERROR))
                }
            }
            "wifi", "wf" -> {
                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_WIFI)
                } else {
                    Intent(Settings.ACTION_WIFI_SETTINGS)
                }.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                try {
                    context.startActivity(intent)
                    callbacks.onAddLog(TerminalLogItem("Opening Wi-Fi controls...", TerminalItemType.SUCCESS))
                } catch (e: Exception) {
                    callbacks.onAddLog(TerminalLogItem("Failed to open Wi-Fi: ${e.message}", TerminalItemType.ERROR))
                }
            }
            "gps", "loc", "location" -> {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
                val enabled = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm?.isLocationEnabled == true
                    else lm?.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) == true
                } catch (_: Exception) { false }
                val intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(intent)
                    callbacks.onAddLog(TerminalLogItem("GPS/Location is ${if (enabled) "ON" else "OFF"} — opening settings...", TerminalItemType.SUCCESS))
                } catch (e: Exception) {
                    callbacks.onAddLog(TerminalLogItem("Failed to open Location settings: ${e.message}", TerminalItemType.ERROR))
                }
            }
            "trc", "torch", "flash", "flashlight" -> {
                val targetState = when (args.getOrNull(1)?.lowercase()) {
                    "on", "1", "true" -> true
                    "off", "0", "false" -> false
                    else -> !isTorchEnabled
                }
                try {
                    val cm = context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
                    var torchCameraId: String? = null
                    for (id in cm.cameraIdList) {
                        val chars = cm.getCameraCharacteristics(id)
                        val hasFlash = chars.get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                        val facing = chars.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)
                        if (hasFlash && facing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK) {
                            torchCameraId = id
                            break
                        }
                        if (hasFlash && torchCameraId == null) {
                            torchCameraId = id
                        }
                    }
                    if (torchCameraId == null) {
                        callbacks.onAddLog(TerminalLogItem("No flashlight hardware found.", TerminalItemType.ERROR))
                    } else {
                        cm.setTorchMode(torchCameraId, targetState)
                        isTorchEnabled = targetState
                        callbacks.onAddLog(TerminalLogItem("Torch turned ${if (targetState) "ON" else "OFF"}.", TerminalItemType.SUCCESS))
                    }
                } catch (e: Exception) {
                    callbacks.onAddLog(TerminalLogItem("Torch error: ${e.message}", TerminalItemType.ERROR))
                }
            }
            "alm", "alarm" -> handleToolboxAlarm(args.drop(1))
            "tmr", "timer" -> handleTerminalTimer(args.drop(1))
            "vol", "volume", "sound" -> {
                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_VOLUME)
                } else {
                    Intent(Settings.ACTION_SOUND_SETTINGS)
                }.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                try {
                    context.startActivity(intent)
                    callbacks.onAddLog(TerminalLogItem("Opening Volume controls...", TerminalItemType.SUCCESS))
                } catch (e: Exception) {
                    callbacks.onAddLog(TerminalLogItem("Failed to open Volume: ${e.message}", TerminalItemType.ERROR))
                }
            }
            "nfc" -> {
                try {
                    context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    callbacks.onAddLog(TerminalLogItem("Opening NFC settings...", TerminalItemType.SUCCESS))
                } catch (e: Exception) {
                    callbacks.onAddLog(TerminalLogItem("NFC settings unavailable: ${e.message}", TerminalItemType.ERROR))
                }
            }
            "data" -> {
                try {
                    context.startActivity(Intent(Settings.ACTION_DATA_USAGE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    callbacks.onAddLog(TerminalLogItem("Opening Data Usage settings...", TerminalItemType.SUCCESS))
                } catch (e: Exception) {
                    callbacks.onAddLog(TerminalLogItem("Data settings unavailable: ${e.message}", TerminalItemType.ERROR))
                }
            }
            "airplane", "flight" -> {
                try {
                    context.startActivity(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    callbacks.onAddLog(TerminalLogItem("Opening Airplane Mode settings...", TerminalItemType.SUCCESS))
                } catch (e: Exception) {
                    callbacks.onAddLog(TerminalLogItem("Airplane settings unavailable: ${e.message}", TerminalItemType.ERROR))
                }
            }
            "disp", "display" -> {
                try {
                    context.startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    callbacks.onAddLog(TerminalLogItem("Opening Display settings...", TerminalItemType.SUCCESS))
                } catch (e: Exception) {
                    callbacks.onAddLog(TerminalLogItem("Display settings unavailable: ${e.message}", TerminalItemType.ERROR))
                }
            }
            else -> {
                callbacks.onAddLog(TerminalLogItem("Unknown tool '${args[0]}'. Type 't' to see all tools.", TerminalItemType.ERROR))
            }
        }
    }

    private fun handleToolboxAlarm(args: List<String>) {
        if (args.isEmpty()) {
            callbacks.onAddLog(TerminalLogItem("Usage: t alm <10:20pm | 22:15 | 20min | 1h30m | 45s> [label]", TerminalItemType.OUTPUT))
            return
        }
        val rawSpec = args[0].trim().lowercase()
        val label = if (args.size > 1) args.drop(1).joinToString(" ") else "Terminal Alarm"

        // 1. Check relative duration (e.g., 20min, 20m, 45s, 1h, 1h30m)
        val durationRegex = Regex("^(?:(\\d+)h)?(?:(\\d+)(?:min|m))?(?:(\\d+)s)?$")
        val durMatch = if (!rawSpec.contains(":") && !rawSpec.endsWith("am") && !rawSpec.endsWith("pm")) {
            durationRegex.matchEntire(rawSpec)
        } else null

        if (durMatch != null && (durMatch.groupValues[1].isNotEmpty() || durMatch.groupValues[2].isNotEmpty() || durMatch.groupValues[3].isNotEmpty())) {
            val hours = durMatch.groupValues[1].toIntOrNull() ?: 0
            val mins = durMatch.groupValues[2].toIntOrNull() ?: 0
            val secs = durMatch.groupValues[3].toIntOrNull() ?: 0
            val totalSeconds = hours * 3600 + mins * 60 + secs
            if (totalSeconds <= 0) {
                callbacks.onAddLog(TerminalLogItem("Duration must be greater than 0.", TerminalItemType.ERROR))
                return
            }
            val intent = Intent(android.provider.AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(android.provider.AlarmClock.EXTRA_LENGTH, totalSeconds)
                putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
                putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(intent)
                callbacks.onAddLog(TerminalLogItem("Timer set for $rawSpec ($label).", TerminalItemType.SUCCESS))
            } catch (e: Exception) {
                callbacks.onAddLog(TerminalLogItem("Failed to set timer: ${e.message}", TerminalItemType.ERROR))
            }
            return
        }

        // 2. Check clock time (e.g., 10:20pm, 7:30am, 6pm, 22:15)
        val timeStr = if (args.size >= 2 && (args[1].equals("am", true) || args[1].equals("pm", true))) {
            (args[0] + args[1]).lowercase()
        } else {
            rawSpec
        }
        val timeRegex = Regex("^(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?$")
        val timeMatch = timeRegex.matchEntire(timeStr)
        if (timeMatch == null) {
            callbacks.onAddLog(TerminalLogItem("Invalid time '$rawSpec'. Examples: 't alm 10:20pm' or 't alm 20min'", TerminalItemType.ERROR))
            return
        }

        var hour = timeMatch.groupValues[1].toIntOrNull() ?: -1
        val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
        val ampm = timeMatch.groupValues[3]

        if (ampm.isNotEmpty()) {
            if (hour !in 1..12 || minute !in 0..59) {
                callbacks.onAddLog(TerminalLogItem("Invalid 12-hour time '$timeStr'.", TerminalItemType.ERROR))
                return
            }
            hour = when {
                ampm == "am" && hour == 12 -> 0
                ampm == "pm" && hour != 12 -> hour + 12
                else -> hour
            }
        } else if (hour !in 0..23 || minute !in 0..59) {
            callbacks.onAddLog(TerminalLogItem("Invalid 24-hour time '$timeStr'.", TerminalItemType.ERROR))
            return
        }

        val intent = Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
            putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
            putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
            putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
            val formatted = String.format(Locale.getDefault(), "%02d:%02d", hour, minute)
            callbacks.onAddLog(TerminalLogItem("Alarm set for $formatted ($label).", TerminalItemType.SUCCESS))
        } catch (e: Exception) {
            callbacks.onAddLog(TerminalLogItem("Failed to set alarm: ${e.message}", TerminalItemType.ERROR))
        }
    }

    private var timerScheduler: ScheduledExecutorService? = null
    @Volatile private var isTimerActive: Boolean = false
    private var timerStartIndex: Int = -1
    private var timerTotalSeconds: Int = 0
    private var timerEndTimeMs: Long = 0L
    private var timerLabel: String = "TIMER"
    private var lastTimerTickSec: Int = -1
    private val sfxExecutor = Executors.newSingleThreadExecutor()
    private val sfxCache = HashMap<String, ShortArray>()

    private fun buildSfxPcm(kind: String): ShortArray {
        val sr = 22050
        fun synth(durationSec: Double, fn: (Double) -> Double): ShortArray {
            val n = (sr * durationSec).toInt().coerceAtLeast(1)
            val out = ShortArray(n)
            for (i in 0 until n) {
                val t = i.toDouble() / n
                out[i] = (fn(t) * 14000.0).toInt().coerceIn(-32767, 32767).toShort()
            }
            return out
        }
        return when (kind) {
            "tick" -> {
                var ph = 0.0
                synth(0.018) { t ->
                    ph += 2.0 * Math.PI * 1200.0 / sr
                    kotlin.math.sin(ph) * kotlin.math.exp(-t * 10.0)
                }
            }
            "shoot" -> {
                var ph = 0.0
                synth(0.045) { t ->
                    val f = 980.0 - 660.0 * t
                    ph += 2.0 * Math.PI * f / sr
                    kotlin.math.sin(ph) * kotlin.math.exp(-t * 5.0) * 0.75
                }
            }
            "hit" -> {
                var ph = 0.0
                synth(0.055) { t ->
                    val f = 320.0 - 210.0 * t
                    ph += 2.0 * Math.PI * f / sr
                    kotlin.math.sin(ph) * kotlin.math.exp(-t * 6.0)
                }
            }
            "jump" -> {
                var ph = 0.0
                synth(0.055) { t ->
                    val f = 380.0 + 420.0 * t
                    ph += 2.0 * Math.PI * f / sr
                    kotlin.math.sin(ph) * kotlin.math.sin(t * Math.PI) * 0.85
                }
            }
            "bounce" -> {
                var ph = 0.0
                synth(0.030) { t ->
                    val f = 520.0 + 180.0 * t
                    ph += 2.0 * Math.PI * f / sr
                    kotlin.math.sin(ph) * kotlin.math.exp(-t * 6.5) * 0.85
                }
            }
            "rotate" -> {
                var ph = 0.0
                synth(0.022) { t ->
                    ph += 2.0 * Math.PI * 720.0 / sr
                    kotlin.math.sin(ph) * kotlin.math.exp(-t * 8.0) * 0.7
                }
            }
            "drop" -> {
                var ph = 0.0
                synth(0.042) { t ->
                    val f = 260.0 - 130.0 * t
                    ph += 2.0 * Math.PI * f / sr
                    kotlin.math.sin(ph) * kotlin.math.exp(-t * 6.0) * 0.85
                }
            }
            "clear" -> {
                var ph = 0.0
                synth(0.140) { t ->
                    val f = when {
                        t < 0.33 -> 523.25
                        t < 0.66 -> 659.25
                        else -> 783.99
                    }
                    ph += 2.0 * Math.PI * f / sr
                    kotlin.math.sin(ph) * (1.0 - t * 0.4) * 0.85
                }
            }
            else -> { // "damage" / "gameover"
                var ph = 0.0
                synth(0.180) { t ->
                    val f = 420.0 - 240.0 * t
                    ph += 2.0 * Math.PI * f / sr
                    kotlin.math.sin(ph) * (1.0 - t * 0.35) * 0.9
                }
            }
        }
    }

    private fun playTerminalSfx(kind: String) {
        if (prefs.terminalMuted) return
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
        if (am != null && am.ringerMode != android.media.AudioManager.RINGER_MODE_NORMAL) return
        val pcm = synchronized(sfxCache) { sfxCache.getOrPut(kind) { buildSfxPcm(kind) } }
        try {
            sfxExecutor.execute {
                try {
                    val attrs = android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    val fmt = android.media.AudioFormat.Builder()
                        .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(22050)
                        .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                    val track = android.media.AudioTrack(
                        attrs,
                        fmt,
                        pcm.size * 2,
                        android.media.AudioTrack.MODE_STATIC,
                        android.media.AudioManager.AUDIO_SESSION_ID_GENERATE
                    )
                    track.write(pcm, 0, pcm.size)
                    track.play()
                    val sleepMs = ((pcm.size * 1000L) / 22050L) + 25L
                    Thread.sleep(sleepMs)
                    track.stop()
                    track.release()
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    fun isTimerRunning(): Boolean = isTimerActive

    private fun handleTerminalTimer(args: List<String>) {
        if (args.isEmpty()) {
            if (isTimerActive) {
                val remSec = ((timerEndTimeMs - System.currentTimeMillis()).coerceAtLeast(0L) / 1000L).toInt()
                callbacks.onAddLog(TerminalLogItem("Timer running: ${formatTimerClock(remSec)} left. Use 't tmr stop' or ESC to stop.", TerminalItemType.OUTPUT))
            } else {
                callbacks.onAddLog(TerminalLogItem("Usage: t tmr <duration> [label]  (e.g. 't tmr 20min', 't tmr 45s', 't tmr 1h30m')", TerminalItemType.OUTPUT))
            }
            return
        }

        val first = args[0].trim().lowercase()
        if (first == "stop" || first == "cancel" || first == "off" || first == "quit") {
            if (isTimerActive) {
                stopTerminalTimer()
            } else {
                callbacks.onAddLog(TerminalLogItem("No terminal timer is running.", TerminalItemType.OUTPUT))
            }
            return
        }

        val durationRegex = Regex("^(?:(\\d+)h)?(?:(\\d+)(?:min|m))?(?:(\\d+)s)?$")
        val match = durationRegex.matchEntire(first)
        val totalSeconds = if (match != null && (match.groupValues[1].isNotEmpty() || match.groupValues[2].isNotEmpty() || match.groupValues[3].isNotEmpty())) {
            val h = match.groupValues[1].toIntOrNull() ?: 0
            val m = match.groupValues[2].toIntOrNull() ?: 0
            val s = match.groupValues[3].toIntOrNull() ?: 0
            h * 3600 + m * 60 + s
        } else {
            // Plain number defaults to minutes (e.g. 't tmr 5' -> 5 min)
            val plain = first.toIntOrNull()
            if (plain != null && plain > 0) plain * 60 else -1
        }

        if (totalSeconds <= 0) {
            callbacks.onAddLog(TerminalLogItem("Invalid duration '$first'. Examples: 't tmr 20min', 't tmr 45s', 't tmr 1h15m'", TerminalItemType.ERROR))
            return
        }

        val label = if (args.size > 1) args.drop(1).joinToString(" ") else "TERMINAL TIMER"
        startTerminalTimer(totalSeconds, label)
    }

    private fun startTerminalTimer(totalSeconds: Int, label: String) {
        stopTerminalTimer(silent = true)
        isTimerActive = true
        timerTotalSeconds = totalSeconds
        timerLabel = label
        timerEndTimeMs = System.currentTimeMillis() + totalSeconds * 1000L

        timerStartIndex = callbacks.getCurrentLogCount()
        lastTimerTickSec = -1
        playTerminalSfx("tick")
        callbacks.onAddLogs(buildTimerItems(finished = false))

        timerScheduler = Executors.newSingleThreadScheduledExecutor().apply {
            scheduleWithFixedDelay({
                if (!isTimerActive) return@scheduleWithFixedDelay
                val remainingMs = timerEndTimeMs - System.currentTimeMillis()
                if (remainingMs <= 0L) {
                    mainHandler.post {
                        if (!isTimerActive) return@post
                        isTimerActive = false
                        try {
                            timerScheduler?.shutdownNow()
                            timerScheduler = null
                        } catch (_: Exception) {}
                        if (timerStartIndex >= 0) {
                            callbacks.onUpdateLiveLog(timerStartIndex, buildTimerItems(finished = true))
                        }
                        timerStartIndex = -1
                        playTimerDoneAlert()
                    }
                } else {
                    val remSec = ((remainingMs + 999L) / 1000L).toInt()
                    if (remSec in 1..5 && remSec != lastTimerTickSec) {
                        lastTimerTickSec = remSec
                        playTerminalSfx("tick")
                    }
                    mainHandler.post {
                        if (isTimerActive && timerStartIndex >= 0) {
                            callbacks.onUpdateLiveLog(timerStartIndex, buildTimerItems(finished = false))
                        }
                    }
                }
            }, 500L, 500L, TimeUnit.MILLISECONDS)
        }
    }

    fun stopTerminalTimer(silent: Boolean = false) {
        if (!isTimerActive) return
        isTimerActive = false
        try {
            timerScheduler?.shutdownNow()
            timerScheduler = null
        } catch (_: Exception) {}
        val prevStart = timerStartIndex
        timerStartIndex = -1
        if (!silent && prevStart >= 0) {
            callbacks.onUpdateLiveLog(prevStart, listOf(TerminalLogItem("⏱ $timerLabel [STOPPED]", TerminalItemType.OUTPUT)))
        }
    }

    private fun formatTimerClock(totalSeconds: Int): String {
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) {
            String.format(Locale.getDefault(), "%02d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", m, s)
        }
    }

    private fun buildTimerItems(finished: Boolean): List<TerminalLogItem> {
        val theme = TerminalTheme.resolve(prefs)
        val remainingSec = if (finished) 0 else ((timerEndTimeMs - System.currentTimeMillis() + 999L).coerceAtLeast(0L) / 1000L).toInt()
        val elapsedSec = (timerTotalSeconds - remainingSec).coerceIn(0, timerTotalSeconds)
        val pct = if (timerTotalSeconds > 0) ((elapsedSec * 100) / timerTotalSeconds).coerceIn(0, 100) else 100

        val clockStr = "  " + formatTimerClock(remainingSec)
        val bigRedClock = SpannableStringBuilder(clockStr).apply {
            setSpan(ForegroundColorSpan(Color.parseColor("#FF2E2E")), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        val barWidth = 18
        val filled = (pct * barWidth) / 100
        val barStr = "█".repeat(filled) + "░".repeat((barWidth - filled).coerceAtLeast(0))
        val statusBar = SpannableStringBuilder().apply {
            val s1 = "[$barStr] "
            append(s1)
            setSpan(ForegroundColorSpan(theme.secondaryColor), 0, s1.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            val s2 = "$pct%"
            val st = length
            append(s2)
            setSpan(ForegroundColorSpan(Color.parseColor("#FF2E2E")), st, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        return if (finished) {
            listOf(
                TerminalLogItem("⏱ $timerLabel [DONE!]", TerminalItemType.ERROR),
                TerminalLogItem(bigRedClock, TerminalItemType.ERROR, textSizeSp = 44f),
                TerminalLogItem("🔔 TIME'S UP! (${formatTimerClock(timerTotalSeconds)})", TerminalItemType.ERROR)
            )
        } else {
            listOf(
                TerminalLogItem("⏱ $timerLabel [TAP TO STOP • ESC]", TerminalItemType.BANNER, actionCommand = "__tmr:stop"),
                TerminalLogItem(bigRedClock, TerminalItemType.ERROR, actionCommand = "__tmr:stop", textSizeSp = 44f),
                TerminalLogItem(statusBar, TerminalItemType.OUTPUT, actionCommand = "__tmr:stop")
            )
        }
    }

    private fun playTimerDoneAlert() {
        if (!prefs.terminalMuted) {
            try {
                val uri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
                    ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                val ringtone = android.media.RingtoneManager.getRingtone(context, uri)
                ringtone?.play()
            } catch (_: Exception) {}
        }
        try {
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(android.os.VibrationEffect.createOneShot(450L, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(450L)
            }
        } catch (_: Exception) {}
    }

    private var promptBlockStartIndex: Int = -1

    private val promptStyleEntries = listOf(
        "kali" to "Kali Zsh Box (2-line ┌──(naim㉿android)-[~])",
        "parrot" to "Parrot OS Box (2-line ┌─[naim@android]─[~])",
        "powerline" to "Powerline (2-line ╭─ naim@android ~)",
        "cyber" to "Cyberpunk Box (2-line ╔═[naim@android]═[~])",
        "classic" to "Classic Linux (naim@android:~$)",
        "arch" to "Arch Bracket ([naim@android ~]$)",
        "dos" to "Retro MS-DOS (C:\\naim>)",
        "minimal" to "Minimal (~ ❯)"
    )

    private fun buildPromptMenuItems(): List<TerminalLogItem> {
        val current = prefs.terminalPromptStyle.lowercase()
        val items = mutableListOf<TerminalLogItem>()
        items.add(TerminalLogItem("=== PROMPT STYLES (tap to apply) ===", TerminalItemType.BANNER))
        for ((id, label) in promptStyleEntries) {
            val isActive = current == id
            val mark = if (isActive) "[*]" else "[ ]"
            items.add(
                TerminalLogItem(
                    text = "  $mark %-10s : %s".format(id, label),
                    type = if (isActive) TerminalItemType.SUCCESS else TerminalItemType.APP_ENTRY,
                    actionCommand = "__prompt:$id"
                )
            )
        }
        items.add(TerminalLogItem("Usage: prompt <kali|parrot|powerline|cyber|classic|arch|dos|minimal>", TerminalItemType.OUTPUT))
        return items
    }

    private fun handlePromptCommand(args: List<String>) {
        if (args.isEmpty()) {
            promptBlockStartIndex = callbacks.getCurrentLogCount()
            callbacks.onAddLogs(buildPromptMenuItems())
            return
        }
        val style = args[0].lowercase()
        val valid = promptStyleEntries.any { it.first == style }
        if (!valid) {
            callbacks.onAddLog(TerminalLogItem("Unknown prompt style '$style'. Type 'prompt' to choose.", TerminalItemType.ERROR))
            return
        }
        prefs.terminalPromptStyle = style
        callbacks.onPathChanged(getDisplayPath())
        callbacks.onAddLog(TerminalLogItem("Prompt style set to: $style", TerminalItemType.SUCCESS))
    }

    private var themeBlockStartIndex: Int = -1
    private var paletteBlockStartIndex: Int = -1

    private val paletteSlots = listOf(
        "bg" to "Background",
        "text" to "Main Text",
        "prompt" to "Prompt / User",
        "path" to "Directory Path",
        "accent" to "Accent / Clock",
        "command" to "Command Echo",
        "secondary" to "Secondary / Dim",
        "error" to "Error / Alert"
    )

    private fun colorToHex(color: Int): String = String.format("#%06X", 0xFFFFFF and color)

    private fun getCustomPaletteMap(): MutableMap<String, String> {
        val raw = prefs.terminalCustomPalette
        val map = mutableMapOf<String, String>()
        if (raw.isNotBlank()) {
            try {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = obj.getString(k)
                }
            } catch (_: Exception) {}
        }
        return map
    }

    private fun saveCustomPaletteMap(map: Map<String, String>) {
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        prefs.terminalCustomPalette = obj.toString()
    }

    private fun getSlotColor(theme: TerminalTheme, slotKey: String): Int = when (slotKey) {
        "bg" -> theme.bgColor
        "text" -> theme.textColor
        "prompt" -> theme.promptColor
        "path" -> theme.pathColor
        "accent" -> theme.accentColor
        "command" -> theme.commandColor
        "secondary" -> theme.secondaryColor
        "error" -> theme.errorColor
        else -> theme.textColor
    }

    fun setCustomColorSlot(slotKey: String, hexColor: String) {
        val clean = if (hexColor.startsWith("#")) hexColor else "#$hexColor"
        try {
            Color.parseColor(clean)
        } catch (_: Exception) {
            callbacks.onAddLog(TerminalLogItem("Invalid hex color '$hexColor'. Use #RRGGBB.", TerminalItemType.ERROR))
            return
        }
        val map = getCustomPaletteMap()
        if (map.isEmpty()) {
            // Seed from current theme so other slots stay intact
            val cur = TerminalTheme.resolve(prefs)
            for ((k, _) in paletteSlots) {
                map[k] = colorToHex(getSlotColor(cur, k))
            }
        }
        map[slotKey] = clean.uppercase()
        saveCustomPaletteMap(map)
        prefs.terminalTheme = "custom"
        callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
        refreshLivePaletteBlock()
    }

    private fun buildPaletteMenuItems(): List<TerminalLogItem> {
        val uiTheme = TerminalTheme.resolve(prefs)
        val customTheme = TerminalTheme.loadCustomTheme(prefs.terminalCustomPalette)

        fun span(vararg parts: Triple<String, Int, Boolean>): SpannableStringBuilder {
            val ssb = SpannableStringBuilder()
            for ((txt, col, bold) in parts) {
                val start = ssb.length
                ssb.append(txt)
                ssb.setSpan(ForegroundColorSpan(col), start, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (bold) ssb.setSpan(StyleSpan(Typeface.BOLD), start, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            return ssb
        }

        val items = mutableListOf<TerminalLogItem>()
        items.add(TerminalLogItem(span(
            Triple("╭─── ", uiTheme.secondaryColor, false),
            Triple("🎨 CUSTOM COLOR PALETTE", uiTheme.accentColor, true),
            Triple(" ───╮", uiTheme.secondaryColor, false)
        )))
        items.add(TerminalLogItem(span(
            Triple("│ ", uiTheme.secondaryColor, false),
            Triple("Tap any option to pick or enter #HEX", uiTheme.textColor, false)
        )))
        items.add(TerminalLogItem(span(
            Triple("├────────────────────────────────────┤", uiTheme.secondaryColor, false)
        )))
        for ((key, label) in paletteSlots) {
            val col = getSlotColor(customTheme, key)
            val hex = colorToHex(col)
            items.add(
                TerminalLogItem(
                    text = span(
                        Triple("│ ", uiTheme.secondaryColor, false),
                        Triple("● ", col, true),
                        Triple("%-15s ".format(label), uiTheme.textColor, false),
                        Triple(hex, uiTheme.pathColor, true),
                        Triple("  [████]", col, true)
                    ),
                    actionCommand = "__palette:slot:$key"
                )
            )
        }
        items.add(TerminalLogItem(span(
            Triple("├────────────────────────────────────┤", uiTheme.secondaryColor, false)
        )))
        items.add(TerminalLogItem(
            text = span(
                Triple("│ ", uiTheme.secondaryColor, false),
                Triple("[ ✓ Apply Custom ]  ", uiTheme.promptColor, true),
                Triple("(Active: ${if (prefs.terminalTheme == "custom") "YES" else "NO"})", uiTheme.accentColor, false)
            ),
            actionCommand = "__palette:apply"
        ))
        items.add(TerminalLogItem(
            text = span(
                Triple("│ ", uiTheme.secondaryColor, false),
                Triple("[ 📋 Copy Current Theme Colors ]", uiTheme.pathColor, true)
            ),
            actionCommand = "__palette:copy"
        ))
        items.add(TerminalLogItem(
            text = span(
                Triple("╰─── ", uiTheme.secondaryColor, false),
                Triple("[ ↺ Reset Palette ]", uiTheme.errorColor, true),
                Triple(" ────────────╯", uiTheme.secondaryColor, false)
            ),
            actionCommand = "__palette:reset"
        ))
        items.add(TerminalLogItem("Tip: theme set <bg|text|prompt|path|accent|command|secondary|error> #HEX", TerminalItemType.OUTPUT))
        return items
    }

    private fun refreshLivePaletteBlock() {
        val idx = paletteBlockStartIndex
        if (idx >= 0) {
            callbacks.onUpdateLiveLog(idx, buildPaletteMenuItems())
        }
    }

    private fun buildThemeMenuItems(): List<TerminalLogItem> {
        val currentTheme = TerminalTheme.resolve(prefs)
        val items = mutableListOf<TerminalLogItem>()
        items.add(TerminalLogItem("=== COLOR SCHEMES (${TerminalTheme.ALL_THEMES.size}) (tap to apply) ===", TerminalItemType.BANNER))
        items.add(TerminalLogItem("Current: ${currentTheme.displayName} (${currentTheme.id})", TerminalItemType.OUTPUT))
        items.add(TerminalLogItem("  🎨 [ CUSTOMIZE COLOR PALETTE ] (theme custom)", TerminalItemType.SUCCESS, actionCommand = "__theme:palette"))
        for (t in TerminalTheme.ALL_THEMES) {
            val isActive = t.id == currentTheme.id
            val mark = if (isActive) "[*]" else "[ ]"
            items.add(
                TerminalLogItem(
                    text = "  $mark %-14s : %s".format(t.id, t.displayName),
                    type = if (isActive) TerminalItemType.SUCCESS else TerminalItemType.APP_ENTRY,
                    actionCommand = "__theme:${t.id}"
                )
            )
        }
        items.add(TerminalLogItem("Usage: theme <id> | theme custom | tap any scheme above", TerminalItemType.OUTPUT))
        return items
    }

    private fun handleTheme(args: List<String>) {
        if (args.isEmpty()) {
            themeBlockStartIndex = callbacks.getCurrentLogCount()
            callbacks.onAddLogs(buildThemeMenuItems())
            return
        }
        val first = args[0].lowercase()
        if (first == "custom" || first == "palette" || first == "plate") {
            when (args.getOrNull(1)?.lowercase()) {
                "copy" -> {
                    val cur = TerminalTheme.resolve(prefs)
                    val map = mutableMapOf<String, String>()
                    for ((k, _) in paletteSlots) map[k] = colorToHex(getSlotColor(cur, k))
                    saveCustomPaletteMap(map)
                    prefs.terminalTheme = "custom"
                    callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
                    callbacks.onAddLog(TerminalLogItem("Copied '${cur.displayName}' into Custom Palette.", TerminalItemType.SUCCESS))
                }
                "reset" -> {
                    prefs.terminalCustomPalette = ""
                    prefs.terminalTheme = "custom"
                    callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
                    callbacks.onAddLog(TerminalLogItem("Custom Palette reset to default.", TerminalItemType.SUCCESS))
                }
                else -> {
                    paletteBlockStartIndex = callbacks.getCurrentLogCount()
                    callbacks.onAddLogs(buildPaletteMenuItems())
                }
            }
            return
        }
        if (first == "set" && args.size >= 3) {
            val slot = args[1].lowercase()
            val hex = args[2]
            if (paletteSlots.none { it.first == slot }) {
                callbacks.onAddLog(TerminalLogItem("Unknown slot '$slot'. Valid: bg, text, prompt, path, accent, command, secondary, error", TerminalItemType.ERROR))
                return
            }
            setCustomColorSlot(slot, hex)
            callbacks.onAddLog(TerminalLogItem("Custom '$slot' set to $hex.", TerminalItemType.SUCCESS))
            return
        }
        val theme = TerminalTheme.fromId(first)
        prefs.terminalTheme = theme.id
        callbacks.onThemeChanged(theme)
        callbacks.onAddLog(TerminalLogItem("Theme set to ${theme.displayName} (${theme.id}).", TerminalItemType.SUCCESS))
    }

    private var fontBlockStartIndex: Int = -1

    private fun getFontsDir(): File {
        val dir = File(context.filesDir, "fonts")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun getInstalledCustomFonts(): List<String> {
        val dir = getFontsDir()
        return dir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".ttf", true) || it.name.endsWith(".otf", true)) }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
    }

    private fun buildFontMenuItems(): List<TerminalLogItem> {
        val theme = TerminalTheme.resolve(prefs)
        val currentFont = prefs.terminalFont
        val currentSize = prefs.terminalFontSize
        val currentDarkness = prefs.terminalFontDarkness
        val currentShadow = prefs.terminalFontShadow
        val isBold = prefs.terminalFontBold
        val currentBold = if (isBold) "ON" else "OFF"

        fun span(vararg parts: Triple<String, Int, Boolean>): SpannableStringBuilder {
            val ssb = SpannableStringBuilder()
            for ((txt, col, bold) in parts) {
                val start = ssb.length
                ssb.append(txt)
                ssb.setSpan(ForegroundColorSpan(col), start, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (bold) {
                    ssb.setSpan(StyleSpan(Typeface.BOLD), start, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            return ssb
        }

        fun meter(value: Int, minVal: Int, maxVal: Int, width: Int = 10): String {
            val frac = ((value - minVal).toFloat() / (maxVal - minVal).coerceAtLeast(1)).coerceIn(0f, 1f)
            val filled = (frac * width).toInt().coerceIn(0, width)
            return "█".repeat(filled) + "░".repeat(width - filled)
        }

        val builtInFonts = listOf(
            "theme" to "Theme Default",
            "mono" to "System Monospace",
            "crt" to "Old Computer CRT (VT323)",
            "pressstart" to "8-Bit Arcade (Press Start 2P)",
            "silkscreen" to "Retro Pixel (Silkscreen)",
            "courier" to "Classic Typewriter (Courier Prime)",
            "ibm" to "IBM Mainframe (IBM Plex Mono)",
            "sharetech" to "Sci-Fi HUD (Share Tech Mono)",
            "spacemono" to "Retro Space (Space Mono)",
            "jetbrains" to "JetBrains Mono",
            "firacode" to "Fira Code",
            "majormono" to "Futuristic (Major Mono)",
            "sans" to "System Sans-Serif",
            "serif" to "System Serif"
        )
        val customFonts = getInstalledCustomFonts()

        val items = mutableListOf<TerminalLogItem>()
        items.add(TerminalLogItem(span(
            Triple("╭─── ", theme.secondaryColor, false),
            Triple("🎨 FONT STUDIO", theme.accentColor, true),
            Triple(" (tap any row) ───╮", theme.secondaryColor, false)
        )))
        items.add(TerminalLogItem(span(
            Triple("│ ", theme.secondaryColor, false),
            Triple("Font: ", theme.secondaryColor, false),
            Triple(currentFont, theme.promptColor, true),
            Triple("  │  ", theme.secondaryColor, false),
            Triple("AaBbCc 0123 @#$", theme.textColor, isBold)
        )))
        items.add(TerminalLogItem(span(
            Triple("├──── ", theme.secondaryColor, false),
            Triple("📐 SIZE / DARKNESS / BOLD", theme.accentColor, true),
            Triple(" ─────┤", theme.secondaryColor, false)
        )))
        items.add(TerminalLogItem(
            text = span(
                Triple("│ ", theme.secondaryColor, false),
                Triple("[ - ]", theme.errorColor, true),
                Triple(" Size ", theme.textColor, false),
                Triple("[${meter(currentSize, 8, 28)}]", theme.promptColor, false),
                Triple(" ${currentSize}sp ", theme.commandColor, true),
                Triple("(tap -1)", theme.secondaryColor, false)
            ),
            actionCommand = "__font:size_dec"
        ))
        items.add(TerminalLogItem(
            text = span(
                Triple("│ ", theme.secondaryColor, false),
                Triple("[ + ]", theme.promptColor, true),
                Triple(" Size +1sp  ", theme.textColor, false),
                Triple("│ ", theme.secondaryColor, false),
                Triple("[ R ] Reset 13sp", theme.pathColor, false)
            ),
            actionCommand = "__font:size_inc"
        ))
        items.add(TerminalLogItem(
            text = span(
                Triple("│ ", theme.secondaryColor, false),
                Triple("[D- ]", theme.pathColor, true),
                Triple(" Dark ", theme.textColor, false),
                Triple("[${meter(currentDarkness, 0, 90)}]", theme.accentColor, false),
                Triple(" ${currentDarkness}% ", theme.commandColor, true),
                Triple("(tap -10%)", theme.secondaryColor, false)
            ),
            actionCommand = "__font:dark_dec"
        ))
        items.add(TerminalLogItem(
            text = span(
                Triple("│ ", theme.secondaryColor, false),
                Triple("[D+ ]", theme.accentColor, true),
                Triple(" Dark +10% ", theme.textColor, false),
                Triple("│ ", theme.secondaryColor, false),
                Triple("[DR] Reset 0%", theme.secondaryColor, false)
            ),
            actionCommand = "__font:dark_inc"
        ))
        items.add(TerminalLogItem(
            text = span(
                Triple("│ ", theme.secondaryColor, false),
                Triple("[S- ]", theme.pathColor, true),
                Triple(" Shdw ", theme.textColor, false),
                Triple("[${meter(currentShadow, 0, 100)}]", theme.accentColor, false),
                Triple(" ${currentShadow}% ", theme.commandColor, true),
                Triple("(tap -10%)", theme.secondaryColor, false)
            ),
            actionCommand = "__font:shadow_dec"
        ))
        items.add(TerminalLogItem(
            text = span(
                Triple("│ ", theme.secondaryColor, false),
                Triple("[S+ ]", theme.accentColor, true),
                Triple(" Shdw +10% ", theme.textColor, false),
                Triple("│ ", theme.secondaryColor, false),
                Triple("[SR] Reset 0%", theme.secondaryColor, false)
            ),
            actionCommand = "__font:shadow_inc"
        ))
        items.add(TerminalLogItem(
            text = span(
                Triple("│ ", theme.secondaryColor, false),
                Triple("[ B ]", theme.accentColor, true),
                Triple(" Bold Weight        ", theme.textColor, false),
                Triple("[ $currentBold ]", if (isBold) theme.promptColor else theme.secondaryColor, true)
            ),
            actionCommand = "__font:bold_toggle"
        ))
        items.add(TerminalLogItem(span(
            Triple("├──── ", theme.secondaryColor, false),
            Triple("🔤 BUILT-IN FONTS", theme.accentColor, true),
            Triple(" ──────────────┤", theme.secondaryColor, false)
        )))
        for ((id, label) in builtInFonts) {
            val isActive = currentFont.equals(id, ignoreCase = true)
            items.add(
                TerminalLogItem(
                    text = span(
                        Triple("│ ", theme.secondaryColor, false),
                        Triple(if (isActive) "● " else "○ ", if (isActive) theme.promptColor else theme.secondaryColor, isActive),
                        Triple("%-10s ".format(id), if (isActive) theme.promptColor else theme.pathColor, isActive),
                        Triple(label, if (isActive) theme.textColor else theme.secondaryColor, isActive)
                    ),
                    actionCommand = "__font:set:$id"
                )
            )
        }
        if (customFonts.isNotEmpty()) {
            items.add(TerminalLogItem(span(
                Triple("├──── ", theme.secondaryColor, false),
                Triple("📂 INSTALLED FONTS", theme.accentColor, true),
                Triple(" ─────────────┤", theme.secondaryColor, false)
            )))
            for (fileName in customFonts) {
                val isActive = currentFont.equals(fileName, ignoreCase = true)
                items.add(
                    TerminalLogItem(
                        text = span(
                            Triple("│ ", theme.secondaryColor, false),
                            Triple(if (isActive) "● " else "○ ", if (isActive) theme.promptColor else theme.secondaryColor, isActive),
                            Triple(fileName, if (isActive) theme.promptColor else theme.textColor, isActive)
                        ),
                        actionCommand = "__font:set:$fileName"
                    )
                )
            }
        }
        items.add(TerminalLogItem(
            text = span(
                Triple("╰─── ", theme.secondaryColor, false),
                Triple("➕ [ INSTALL NEW (.ttf/.otf) ]", theme.promptColor, true),
                Triple(" ──╯", theme.secondaryColor, false)
            ),
            actionCommand = "__font:install"
        ))
        items.add(TerminalLogItem(span(
            Triple("Tip: ", theme.secondaryColor, false),
            Triple("font size <8..28> | font dark <0..90> | font bold", theme.pathColor, false)
        )))
        return items
    }

    private fun refreshLiveFontBlock() {
        val startIdx = fontBlockStartIndex
        if (startIdx >= 0) {
            callbacks.onUpdateLiveLog(startIdx, buildFontMenuItems())
        }
    }

    private fun handleFontCommand(args: List<String>) {
        if (args.isEmpty() || args[0].equals("list", ignoreCase = true)) {
            fontBlockStartIndex = callbacks.getCurrentLogCount()
            callbacks.onAddLogs(buildFontMenuItems())
            return
        }

        when (args[0].lowercase()) {
            "install", "add" -> {
                if (args.size < 2) {
                    callbacks.onAddLog(TerminalLogItem("Opening font file picker (.ttf / .otf)...", TerminalItemType.OUTPUT))
                    callbacks.onPickFontFile()
                } else {
                    val path = args.drop(1).joinToString(" ")
                    installFontFromPath(path)
                }
            }
            "size" -> {
                val arg = args.getOrNull(1)?.lowercase()
                when (arg) {
                    null -> {
                        callbacks.onAddLog(TerminalLogItem("Current font size: ${prefs.terminalFontSize}sp (range: 8..28)", TerminalItemType.OUTPUT))
                        callbacks.onAddLog(TerminalLogItem("Usage: font size <8..28 | + | - | reset>", TerminalItemType.OUTPUT))
                    }
                    "+", "up", "inc" -> {
                        prefs.terminalFontSize = prefs.terminalFontSize + 1
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Font size set to ${prefs.terminalFontSize}sp.", TerminalItemType.SUCCESS))
                    }
                    "-", "down", "dec" -> {
                        prefs.terminalFontSize = prefs.terminalFontSize - 1
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Font size set to ${prefs.terminalFontSize}sp.", TerminalItemType.SUCCESS))
                    }
                    "reset", "default" -> {
                        prefs.terminalFontSize = 13
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Font size reset to 13sp.", TerminalItemType.SUCCESS))
                    }
                    else -> {
                        val sp = arg.removeSuffix("sp").toIntOrNull()
                        if (sp == null || sp !in 8..28) {
                            callbacks.onAddLog(TerminalLogItem("Invalid size '$arg'. Choose between 8 and 28.", TerminalItemType.ERROR))
                            return
                        }
                        prefs.terminalFontSize = sp
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Font size set to ${prefs.terminalFontSize}sp.", TerminalItemType.SUCCESS))
                    }
                }
            }
            "shadow" -> {
                val arg = args.getOrNull(1)?.lowercase()
                when (arg) {
                    null -> {
                        callbacks.onAddLog(TerminalLogItem("Current text shadow: ${prefs.terminalFontShadow}% (range: 0..100)", TerminalItemType.OUTPUT))
                        callbacks.onAddLog(TerminalLogItem("Usage: font shadow <0..100 | + | - | reset>", TerminalItemType.OUTPUT))
                    }
                    "+", "up", "inc" -> {
                        prefs.terminalFontShadow = prefs.terminalFontShadow + 10
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Text shadow set to ${prefs.terminalFontShadow}%.", TerminalItemType.SUCCESS))
                    }
                    "-", "down", "dec" -> {
                        prefs.terminalFontShadow = prefs.terminalFontShadow - 10
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Text shadow set to ${prefs.terminalFontShadow}%.", TerminalItemType.SUCCESS))
                    }
                    "reset", "default", "off" -> {
                        prefs.terminalFontShadow = 0
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Text shadow reset to 0%.", TerminalItemType.SUCCESS))
                    }
                    else -> {
                        val pct = arg.removeSuffix("%").toIntOrNull()
                        if (pct == null || pct !in 0..100) {
                            callbacks.onAddLog(TerminalLogItem("Invalid shadow '$arg'. Choose between 0 and 100.", TerminalItemType.ERROR))
                            return
                        }
                        prefs.terminalFontShadow = pct
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Text shadow set to ${prefs.terminalFontShadow}%.", TerminalItemType.SUCCESS))
                    }
                }
            }
            "bold" -> {
                val arg = args.getOrNull(1)?.lowercase()
                val newState = when (arg) {
                    "on", "true", "1" -> true
                    "off", "false", "0" -> false
                    else -> !prefs.terminalFontBold
                }
                prefs.terminalFontBold = newState
                callbacks.onFontChanged()
                callbacks.onAddLog(TerminalLogItem("Font boldness turned ${if (newState) "ON" else "OFF"}.", TerminalItemType.SUCCESS))
            }
            "dark", "darkness", "dim" -> {
                val arg = args.getOrNull(1)?.lowercase()
                when (arg) {
                    null -> {
                        callbacks.onAddLog(TerminalLogItem("Current font darkness: ${prefs.terminalFontDarkness}% (range: 0..90)", TerminalItemType.OUTPUT))
                        callbacks.onAddLog(TerminalLogItem("Usage: font dark <0..90 | + | - | reset>", TerminalItemType.OUTPUT))
                    }
                    "+", "up", "inc" -> {
                        prefs.terminalFontDarkness = prefs.terminalFontDarkness + 10
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Font darkness set to ${prefs.terminalFontDarkness}%.", TerminalItemType.SUCCESS))
                    }
                    "-", "down", "dec" -> {
                        prefs.terminalFontDarkness = prefs.terminalFontDarkness - 10
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Font darkness set to ${prefs.terminalFontDarkness}%.", TerminalItemType.SUCCESS))
                    }
                    "reset", "default" -> {
                        prefs.terminalFontDarkness = 0
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Font darkness reset to 0%.", TerminalItemType.SUCCESS))
                    }
                    else -> {
                        val pct = arg.removeSuffix("%").toIntOrNull()
                        if (pct == null || pct !in 0..90) {
                            callbacks.onAddLog(TerminalLogItem("Invalid darkness '$arg'. Choose between 0 and 90.", TerminalItemType.ERROR))
                            return
                        }
                        prefs.terminalFontDarkness = pct
                        callbacks.onFontChanged()
                        callbacks.onAddLog(TerminalLogItem("Font darkness set to ${prefs.terminalFontDarkness}%.", TerminalItemType.SUCCESS))
                    }
                }
            }
            "set", "use" -> {
                val target = args.drop(1).joinToString(" ").trim()
                if (target.isBlank()) {
                    callbacks.onAddLog(TerminalLogItem("Usage: font set <theme|mono|crt|sans|serif|filename>", TerminalItemType.ERROR))
                    return
                }
                applyFontSelection(target)
            }
            "rm", "remove", "delete" -> {
                val target = args.drop(1).joinToString(" ").trim()
                if (target.isBlank()) {
                    callbacks.onAddLog(TerminalLogItem("Usage: font rm <filename>", TerminalItemType.ERROR))
                    return
                }
                val file = getInstalledCustomFonts().firstOrNull { it.equals(target, true) || it.startsWith(target, true) }
                if (file == null) {
                    callbacks.onAddLog(TerminalLogItem("Custom font '$target' not found.", TerminalItemType.ERROR))
                    return
                }
                File(getFontsDir(), file).delete()
                TerminalTheme.clearCustomFontCache(file)
                if (prefs.terminalFont.equals(file, true)) {
                    prefs.terminalFont = "theme"
                    callbacks.onFontChanged()
                }
                callbacks.onAddLog(TerminalLogItem("Removed custom font: $file", TerminalItemType.SUCCESS))
            }
            "help", "?" -> {
                callbacks.onAddLog(TerminalLogItem("Font Command Usage:", TerminalItemType.SUCCESS))
                callbacks.onAddLog(TerminalLogItem("  font                  : Open touchable font manager", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  font set <name>       : Set font (theme|mono|crt|sans|serif|<file>)", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  font size <8..28|+|-|reset> : Change terminal font size", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  font install [path]   : Pick or install a .ttf/.otf font", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  font rm <name>        : Delete an installed custom font", TerminalItemType.OUTPUT))
            }
            else -> {
                val query = args.joinToString(" ").trim()
                val sp = query.removeSuffix("sp").toIntOrNull()
                if (sp != null && sp in 8..28) {
                    prefs.terminalFontSize = sp
                    callbacks.onFontChanged()
                    callbacks.onAddLog(TerminalLogItem("Font size set to ${prefs.terminalFontSize}sp.", TerminalItemType.SUCCESS))
                } else {
                    applyFontSelection(query)
                }
            }
        }
    }

    private fun applyFontSelection(query: String) {
        val q = query.trim().lowercase()
        val builtIn = listOf(
            "theme", "default", "mono", "monospace",
            "crt", "oldterminal", "vt323",
            "pressstart", "8bit", "arcade",
            "silkscreen", "pixel",
            "courier", "typewriter",
            "ibm", "ibmplex",
            "sharetech", "scifi", "hud",
            "spacemono", "space",
            "jetbrains", "jb",
            "firacode", "fira",
            "majormono", "major",
            "sans", "sans-serif", "serif"
        )
        val resolved = when {
            q in builtIn -> when (q) {
                "default" -> "theme"
                "monospace" -> "mono"
                "oldterminal", "vt323" -> "crt"
                "8bit", "arcade" -> "pressstart"
                "pixel" -> "silkscreen"
                "typewriter" -> "courier"
                "ibmplex" -> "ibm"
                "scifi", "hud" -> "sharetech"
                "space" -> "spacemono"
                "jb" -> "jetbrains"
                "fira" -> "firacode"
                "major" -> "majormono"
                "sans-serif" -> "sans"
                else -> q
            }
            else -> {
                val custom = getInstalledCustomFonts()
                custom.firstOrNull { it.equals(query, true) }
                    ?: custom.firstOrNull { it.lowercase().startsWith(q) }
                    ?: custom.firstOrNull { it.lowercase().contains(q) }
            }
        }
        if (resolved == null) {
            callbacks.onAddLog(TerminalLogItem("Font '$query' not found. Type 'font' to see installed fonts.", TerminalItemType.ERROR))
            return
        }
        prefs.terminalFont = resolved
        callbacks.onFontChanged()
        callbacks.onAddLog(TerminalLogItem("Terminal font set to: $resolved", TerminalItemType.SUCCESS))
    }

    private fun installFontFromPath(rawPath: String) {
        val expanded = if (rawPath.startsWith("~")) {
            getDefaultDirectory().absolutePath + rawPath.removePrefix("~")
        } else {
            rawPath
        }
        val source = if (expanded.startsWith("/")) File(expanded) else File(currentWorkingDir, expanded)
        if (!source.exists() || !source.isFile) {
            callbacks.onAddLog(TerminalLogItem("File not found: ${source.absolutePath}", TerminalItemType.ERROR))
            return
        }
        if (!source.name.endsWith(".ttf", true) && !source.name.endsWith(".otf", true)) {
            callbacks.onAddLog(TerminalLogItem("Only .ttf and .otf font files are supported.", TerminalItemType.ERROR))
            return
        }
        try {
            val dest = File(getFontsDir(), source.name)
            source.copyTo(dest, overwrite = true)
            android.graphics.Typeface.createFromFile(dest)
            TerminalTheme.clearCustomFontCache(dest.name)
            prefs.terminalFont = dest.name
            callbacks.onFontChanged()
            refreshLiveFontBlock()
            callbacks.onAddLog(TerminalLogItem("Installed & activated font: ${dest.name}", TerminalItemType.SUCCESS))
        } catch (e: Exception) {
            callbacks.onAddLog(TerminalLogItem("Failed to install font: ${e.message}", TerminalItemType.ERROR))
        }
    }

    fun installFontFromUri(uri: android.net.Uri) {
        try {
            var fileName: String? = null
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    fileName = cursor.getString(idx)
                }
            }
            val cleanName = (fileName ?: "custom_font_${System.currentTimeMillis()}.ttf")
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            if (!cleanName.endsWith(".ttf", true) && !cleanName.endsWith(".otf", true)) {
                callbacks.onAddLog(TerminalLogItem("Please select a .ttf or .otf font file (got: $cleanName).", TerminalItemType.ERROR))
                return
            }
            val dest = File(getFontsDir(), cleanName)
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: throw Exception("Cannot open selected file")
            android.graphics.Typeface.createFromFile(dest)
            TerminalTheme.clearCustomFontCache(dest.name)
            prefs.terminalFont = dest.name
            callbacks.onFontChanged()
            refreshLiveFontBlock()
            callbacks.onAddLog(TerminalLogItem("Installed & activated font: ${dest.name}", TerminalItemType.SUCCESS))
        } catch (e: Exception) {
            callbacks.onAddLog(TerminalLogItem("Failed to install font: ${e.message}", TerminalItemType.ERROR))
        }
    }

    private var settingsBlockStartIndex: Int = -1

    private fun buildSettingsMenuItems(): List<TerminalLogItem> {
        val themeName = TerminalTheme.resolve(prefs).displayName
        val wallpaperState = if (prefs.terminalWallpaper) "ON" else "OFF"
        val opacityState = "${prefs.terminalWallpaperOpacity}%"
        val keyboardState = if (prefs.terminalKeyboardVisible) "ON" else "OFF"
        val autoKbState = if (prefs.autoShowKeyboard) "ON" else "OFF"
        val notifState = if (prefs.terminalNotificationsEnabled) "ON" else "OFF"
        val statusBarState = if (prefs.showStatusBar) "ON" else "OFF"
        val appThemeState = when (prefs.appTheme) {
            androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES -> "DARK"
            androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO -> "LIGHT"
            else -> "SYSTEM"
        }

        return listOf(
            TerminalLogItem("=== TOUCH CLI SETTINGS (tap any row) ===", TerminalItemType.BANNER),
            TerminalLogItem(
                text = "  [1] Launcher Mode      : ${if (prefs.terminalMode) "TERMINAL" else "GUI"}",
                type = TerminalItemType.APP_ENTRY,
                actionCommand = "__setting:mode"
            ),
            TerminalLogItem(
                text = "  [2] Terminal Theme     : $themeName",
                type = TerminalItemType.APP_ENTRY,
                actionCommand = "__setting:theme"
            ),
            TerminalLogItem(
                text = "  [P] Prompt Style       : ${prefs.terminalPromptStyle}",
                type = TerminalItemType.APP_ENTRY,
                actionCommand = "__setting:prompt"
            ),
            TerminalLogItem(
                text = "  [3] Terminal Wallpaper : $wallpaperState",
                type = TerminalItemType.APP_ENTRY,
                actionCommand = "__setting:wallpaper"
            ),
            TerminalLogItem(
                text = "  [4] Wallpaper Opacity  : $opacityState",
                type = TerminalItemType.APP_ENTRY,
                actionCommand = "__setting:opacity"
            ),
            TerminalLogItem(
                text = "  [5] Built-in Keyboard  : $keyboardState",
                type = TerminalItemType.APP_ENTRY,
                actionCommand = "__setting:keyboard"
            ),
            TerminalLogItem(
                text = "  [6] Auto-Show Keyboard : $autoKbState",
                type = TerminalItemType.APP_ENTRY,
                actionCommand = "__setting:autokb"
            ),
            TerminalLogItem(
                text = "  [7] Terminal Notifs    : $notifState",
                type = TerminalItemType.APP_ENTRY,
                actionCommand = "__setting:notif"
            ),
            TerminalLogItem(
                text = "  [8] Status Bar         : $statusBarState",
                type = TerminalItemType.APP_ENTRY,
                actionCommand = "__setting:statusbar"
            ),
            TerminalLogItem(
                text = "  [S] Hack Screensaver   : ${if (prefs.terminalHackScreensaver) "ON (${prefs.terminalHackScreensaverSec}s)" else "OFF"}",
                type = TerminalItemType.APP_ENTRY,
                actionCommand = "__setting:screensaver"
            ),
            TerminalLogItem(
                text = "  [9] App Theme          : $appThemeState",
                type = TerminalItemType.APP_ENTRY,
                actionCommand = "__setting:apptheme"
            ),
            TerminalLogItem(
                text = "  [0] Open Full GUI      : settings gui",
                type = TerminalItemType.SUCCESS,
                actionCommand = "__setting:gui"
            ),
            TerminalLogItem(
                text = "  [x] Close Menu",
                type = TerminalItemType.OUTPUT,
                actionCommand = "__setting:close"
            ),
            TerminalLogItem("========================================", TerminalItemType.BANNER)
        )
    }

    private fun refreshLiveSettingsBlock() {
        val startIdx = settingsBlockStartIndex
        if (startIdx >= 0) {
            callbacks.onUpdateLiveLog(startIdx, buildSettingsMenuItems())
        }
    }

    private fun handleWallpaperCommand(args: List<String>) {
        if (args.isEmpty()) {
            val state = if (prefs.terminalWallpaper) "ON" else "OFF"
            callbacks.onAddLog(TerminalLogItem("Terminal wallpaper: $state | Opacity: ${prefs.terminalWallpaperOpacity}%", TerminalItemType.OUTPUT))
            callbacks.onAddLog(TerminalLogItem("Usage: wallpaper [on|off|opacity <10..100>]", TerminalItemType.OUTPUT))
            return
        }
        when (args[0].lowercase()) {
            "on", "true", "1" -> {
                prefs.terminalWallpaper = true
                callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
                callbacks.onAddLog(TerminalLogItem("Terminal wallpaper turned ON (${prefs.terminalWallpaperOpacity}%).", TerminalItemType.SUCCESS))
            }
            "off", "false", "0" -> {
                prefs.terminalWallpaper = false
                callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
                callbacks.onAddLog(TerminalLogItem("Terminal wallpaper turned OFF.", TerminalItemType.SUCCESS))
            }
            "opacity", "alpha" -> {
                val pct = args.getOrNull(1)?.toIntOrNull()
                if (pct == null || pct !in 0..100) {
                    callbacks.onAddLog(TerminalLogItem("Usage: wallpaper opacity <0..100>", TerminalItemType.ERROR))
                    return
                }
                prefs.terminalWallpaper = true
                prefs.terminalWallpaperOpacity = pct
                callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
                callbacks.onAddLog(TerminalLogItem("Wallpaper opacity set to $pct%.", TerminalItemType.SUCCESS))
            }
            else -> {
                val pct = args[0].toIntOrNull()
                if (pct != null && pct in 0..100) {
                    prefs.terminalWallpaper = true
                    prefs.terminalWallpaperOpacity = pct
                    callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
                    callbacks.onAddLog(TerminalLogItem("Wallpaper opacity set to $pct%.", TerminalItemType.SUCCESS))
                } else {
                    callbacks.onAddLog(TerminalLogItem("Usage: wallpaper [on|off|opacity <10..100>]", TerminalItemType.ERROR))
                }
            }
        }
    }

    private fun handleSettingsCommand(args: List<String>) {
        if (args.isEmpty()) {
            settingsBlockStartIndex = callbacks.getCurrentLogCount()
            callbacks.onAddLogs(buildSettingsMenuItems())
            return
        }

        when (args[0].lowercase()) {
            "gui", "full" -> {
                callbacks.onAddLog(TerminalLogItem("Opening GUI settings...", TerminalItemType.OUTPUT))
                callbacks.onOpenSettings()
            }
            "wallpaper", "wp" -> handleWallpaperCommand(args.drop(1))
            "opacity" -> handleWallpaperCommand(listOf("opacity") + args.drop(1))
            "theme" -> handleTheme(args.drop(1))
            "mode" -> {
                val sub = args.getOrNull(1)?.lowercase()
                if (sub == "gui" || sub == "classic") {
                    callbacks.onSwitchLauncherMode(false)
                } else {
                    callbacks.onAddLog(TerminalLogItem("Usage: setting mode gui", TerminalItemType.OUTPUT))
                }
            }
            else -> {
                settingsBlockStartIndex = callbacks.getCurrentLogCount()
                callbacks.onAddLogs(buildSettingsMenuItems())
            }
        }
    }

    fun executeAction(action: String) {
        if (action.startsWith("__palette:")) {
            val sub = action.removePrefix("__palette:")
            when {
                sub == "apply" -> {
                    prefs.terminalTheme = "custom"
                    callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
                    refreshLivePaletteBlock()
                }
                sub == "copy" -> {
                    val cur = TerminalTheme.resolve(prefs)
                    val map = mutableMapOf<String, String>()
                    for ((k, _) in paletteSlots) map[k] = colorToHex(getSlotColor(cur, k))
                    saveCustomPaletteMap(map)
                    prefs.terminalTheme = "custom"
                    callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
                    refreshLivePaletteBlock()
                }
                sub == "reset" -> {
                    prefs.terminalCustomPalette = ""
                    prefs.terminalTheme = "custom"
                    callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
                    refreshLivePaletteBlock()
                }
                sub.startsWith("slot:") -> {
                    val slotKey = sub.removePrefix("slot:")
                    val slotLabel = paletteSlots.firstOrNull { it.first == slotKey }?.second ?: slotKey
                    val customTheme = TerminalTheme.loadCustomTheme(prefs.terminalCustomPalette)
                    val hex = colorToHex(getSlotColor(customTheme, slotKey))
                    callbacks.onPickCustomColor(slotKey, slotLabel, hex)
                }
            }
            return
        }
        if (action.startsWith("__theme:")) {
            val themeId = action.removePrefix("__theme:")
            if (themeId == "palette") {
                paletteBlockStartIndex = callbacks.getCurrentLogCount()
                callbacks.onAddLogs(buildPaletteMenuItems())
                return
            }
            val theme = TerminalTheme.fromId(themeId)
            prefs.terminalTheme = theme.id
            callbacks.onThemeChanged(theme)
            if (themeBlockStartIndex >= 0) {
                callbacks.onUpdateLiveLog(themeBlockStartIndex, buildThemeMenuItems())
            }
            refreshLiveSettingsBlock()
            return
        }
        if (action == "__tmr:stop") {
            stopTerminalTimer()
            return
        }
        if (action.startsWith("__setscn:")) {
            val cmd = action.removePrefix("__setscn:")
            when {
                cmd == "on" -> {
                    prefs.terminalHackScreensaver = true
                    lastTerminalActivityMs = System.currentTimeMillis()
                    scheduleScreensaverCheck()
                }
                cmd == "off" -> {
                    prefs.terminalHackScreensaver = false
                    stopScreensaverWatcher()
                    if (isHackAnimScreensaver) stopHackAnim(silent = true)
                }
                cmd == "preview" -> {
                    startHackAnim(mode = prefs.terminalHackScreensaverMode, asScreensaver = true)
                    return
                }
                cmd.startsWith("mode:") -> {
                    val m = cmd.removePrefix("mode:")
                    prefs.terminalHackScreensaverMode = m
                    prefs.terminalHackScreensaver = true
                    lastTerminalActivityMs = System.currentTimeMillis()
                    scheduleScreensaverCheck()
                }
                cmd.startsWith("sec:") -> {
                    val s = cmd.removePrefix("sec:").toIntOrNull()
                    if (s != null && s in 5..600) {
                        prefs.terminalHackScreensaverSec = s
                        prefs.terminalHackScreensaver = true
                        lastTerminalActivityMs = System.currentTimeMillis()
                        scheduleScreensaverCheck()
                    }
                }
            }
            if (setScnBlockStartIndex >= 0) {
                callbacks.onUpdateLiveLog(setScnBlockStartIndex, buildSetScnMenuItems())
            }
            return
        }
        if (action.startsWith("__t:")) {
            val sub = action.removePrefix("__t:")
            handleToolboxCommand(listOf(sub))
            return
        }
        if (action.startsWith("__prompt:")) {
            val style = action.removePrefix("__prompt:")
            prefs.terminalPromptStyle = style
            callbacks.onPathChanged(getDisplayPath())
            if (promptBlockStartIndex >= 0) {
                callbacks.onUpdateLiveLog(promptBlockStartIndex, buildPromptMenuItems())
            }
            refreshLiveSettingsBlock()
            return
        }
        if (action.startsWith("__font:")) {
            when {
                action == "__font:install" -> callbacks.onPickFontFile()
                action == "__font:size_inc" -> {
                    prefs.terminalFontSize = prefs.terminalFontSize + 1
                    callbacks.onFontChanged()
                    refreshLiveFontBlock()
                }
                action == "__font:size_dec" -> {
                    prefs.terminalFontSize = prefs.terminalFontSize - 1
                    callbacks.onFontChanged()
                    refreshLiveFontBlock()
                }
                action == "__font:size_reset" -> {
                    prefs.terminalFontSize = 13
                    callbacks.onFontChanged()
                    refreshLiveFontBlock()
                }
                action == "__font:dark_inc" -> {
                    prefs.terminalFontDarkness = prefs.terminalFontDarkness + 10
                    callbacks.onFontChanged()
                    refreshLiveFontBlock()
                }
                action == "__font:dark_dec" -> {
                    prefs.terminalFontDarkness = prefs.terminalFontDarkness - 10
                    callbacks.onFontChanged()
                    refreshLiveFontBlock()
                }
                action == "__font:dark_reset" -> {
                    prefs.terminalFontDarkness = 0
                    callbacks.onFontChanged()
                    refreshLiveFontBlock()
                }
                action == "__font:bold_toggle" -> {
                    prefs.terminalFontBold = !prefs.terminalFontBold
                    callbacks.onFontChanged()
                    refreshLiveFontBlock()
                }
                action == "__font:shadow_inc" -> {
                    prefs.terminalFontShadow = prefs.terminalFontShadow + 10
                    callbacks.onFontChanged()
                    refreshLiveFontBlock()
                }
                action == "__font:shadow_dec" -> {
                    prefs.terminalFontShadow = prefs.terminalFontShadow - 10
                    callbacks.onFontChanged()
                    refreshLiveFontBlock()
                }
                action == "__font:shadow_reset" -> {
                    prefs.terminalFontShadow = 0
                    callbacks.onFontChanged()
                    refreshLiveFontBlock()
                }
                action.startsWith("__font:set:") -> {
                    val fontId = action.removePrefix("__font:set:")
                    prefs.terminalFont = fontId
                    callbacks.onFontChanged()
                    refreshLiveFontBlock()
                }
            }
            return
        }
        when (action) {
            "__setting:mode" -> {
                callbacks.onSwitchLauncherMode(false)
            }
            "__setting:theme" -> {
                val themes = TerminalTheme.ALL_THEMES
                val idx = themes.indexOfFirst { it.id == prefs.terminalTheme }.coerceAtLeast(0)
                val next = themes[(idx + 1) % themes.size]
                prefs.terminalTheme = next.id
                callbacks.onThemeChanged(next)
                refreshLiveSettingsBlock()
            }
            "__setting:prompt" -> {
                val idx = promptStyleEntries.indexOfFirst { it.first == prefs.terminalPromptStyle }.coerceAtLeast(0)
                val next = promptStyleEntries[(idx + 1) % promptStyleEntries.size].first
                prefs.terminalPromptStyle = next
                callbacks.onPathChanged(getDisplayPath())
                refreshLiveSettingsBlock()
            }
            "__setting:wallpaper" -> {
                prefs.terminalWallpaper = !prefs.terminalWallpaper
                callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
                refreshLiveSettingsBlock()
            }
            "__setting:opacity" -> {
                val options = listOf(10, 20, 35, 50, 65, 80, 100)
                val idx = options.indexOf(prefs.terminalWallpaperOpacity)
                val next = options[(idx + 1) % options.size]
                prefs.terminalWallpaper = true
                prefs.terminalWallpaperOpacity = next
                callbacks.onThemeChanged(TerminalTheme.resolve(prefs))
                refreshLiveSettingsBlock()
            }
            "__setting:keyboard" -> {
                prefs.terminalKeyboardVisible = !prefs.terminalKeyboardVisible
                callbacks.onKeyboardVisibilityChanged(prefs.terminalKeyboardVisible)
                refreshLiveSettingsBlock()
            }
            "__setting:autokb" -> {
                prefs.autoShowKeyboard = !prefs.autoShowKeyboard
                refreshLiveSettingsBlock()
            }
            "__setting:notif" -> {
                prefs.terminalNotificationsEnabled = !prefs.terminalNotificationsEnabled
                if (prefs.terminalNotificationsEnabled) {
                    TerminalNotificationListenerService.ensureServiceBound(context)
                }
                refreshLiveSettingsBlock()
            }
            "__setting:statusbar" -> {
                prefs.showStatusBar = !prefs.showStatusBar
                callbacks.onStatusBarChanged(prefs.showStatusBar)
                refreshLiveSettingsBlock()
            }
            "__setting:screensaver" -> {
                prefs.terminalHackScreensaver = !prefs.terminalHackScreensaver
                if (prefs.terminalHackScreensaver) {
                    notifyUserActivity()
                    scheduleScreensaverCheck()
                } else {
                    stopScreensaverWatcher()
                    if (isHackAnimScreensaver) stopHackAnim(silent = true)
                }
                refreshLiveSettingsBlock()
            }
            "__setting:apptheme" -> {
                val modes = listOf(
                    androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
                    androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES,
                    androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                )
                val idx = modes.indexOf(prefs.appTheme).coerceAtLeast(0)
                val next = modes[(idx + 1) % modes.size]
                prefs.appTheme = next
                androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(next)
                refreshLiveSettingsBlock()
            }
            "__setting:gui" -> {
                callbacks.onOpenSettings()
            }
            "__setting:close" -> {
                val startIdx = settingsBlockStartIndex
                if (startIdx >= 0) {
                    callbacks.onUpdateLiveLog(startIdx, listOf(TerminalLogItem("[Settings closed]", TerminalItemType.BANNER)))
                    settingsBlockStartIndex = -1
                }
            }
        }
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
    @Volatile private var isHackAnimScreensaver: Boolean = false
    @Volatile private var lastTerminalActivityMs: Long = System.currentTimeMillis()
    @Volatile private var isTerminalResumed: Boolean = false
    private var hackAnimStartIndex: Int = -1
    private var hackAnimFrame: Int = 0
    private var hackAnimMode: String = "cyber"
    private val matrixDrops = IntArray(32) { (it * 5) % 14 }

    // Gyroscope + Accelerometer ASCII Fluid Simulation state
    @Volatile private var fluidAccelX: Float = 0f
    @Volatile private var fluidAccelY: Float = 9.8f
    @Volatile private var fluidGyroX: Float = 0f
    @Volatile private var fluidGyroY: Float = 0f
    @Volatile private var fluidGyroZ: Float = 0f
    @Volatile private var fluidCols = 28
    @Volatile private var fluidRows = 11
    @Volatile private var fluidWaveY = FloatArray(28)
    @Volatile private var fluidWaveV = FloatArray(28)
    private val fluidLock = Any()
    private var fluidSensorListener: SensorEventListener? = null

    // Sensor-Controlled UFO Shooter Game state
    private data class UfoBullet(var x: Int, var y: Float)
    private data class UfoObstacle(var x: Int, var y: Float, var speed: Float, var hp: Int, val maxHp: Int, val kind: Int)
    private data class UfoParticle(var x: Int, var y: Int, var life: Int, val ch: Char)

    private val ufoLock = Any()
    private var ufoX: Float = 0.5f
    private var ufoScore: Int = 0
    private var ufoHp: Int = 3
    private var ufoGameOver: Boolean = false
    private var ufoInvulnFrames: Int = 0
    private var ufoFireCooldown: Int = 0
    private var ufoLastCols: Int = 44
    private var ufoLastRows: Int = 22
    private val ufoBullets = mutableListOf<UfoBullet>()
    private val ufoObstacles = mutableListOf<UfoObstacle>()
    private val ufoParticles = mutableListOf<UfoParticle>()
    private val ufoRand = java.util.Random()

    private fun resetUfoGame() {
        synchronized(ufoLock) {
            ufoX = 0.5f
            ufoScore = 0
            ufoHp = 3
            ufoGameOver = false
            ufoInvulnFrames = 0
            ufoFireCooldown = 0
            ufoBullets.clear()
            ufoObstacles.clear()
            ufoParticles.clear()
        }
    }

    private fun fireUfoLaserLocked() {
        val cols = ufoLastCols.coerceAtLeast(24)
        val rows = ufoLastRows.coerceAtLeast(12)
        val cx = (ufoX * (cols - 5)).toInt().coerceIn(2, cols - 3) + 2
        val startY = (rows - 3).toFloat()
        ufoBullets.add(UfoBullet(cx, startY))
        if (ufoScore >= 150) {
            if (cx - 2 >= 0) ufoBullets.add(UfoBullet(cx - 2, startY + 0.4f))
            if (cx + 2 < cols) ufoBullets.add(UfoBullet(cx + 2, startY + 0.4f))
        }
        ufoFireCooldown = 3
    }

    // Chrome-style Dino Runner state
    private data class DinoObstacle(var x: Float, val width: Int, val height: Int, val isBird: Boolean, val yOffset: Int)
    private val dinoLock = Any()
    private var dinoY: Float = 0f // height above ground (0 = on ground)
    private var dinoVy: Float = 0f
    private var dinoScore: Int = 0
    private var dinoGameOver: Boolean = false
    private var dinoLastCols: Int = 44
    private var dinoLastRows: Int = 22
    private var dinoSpawnDist: Float = 0f
    private val dinoObstacles = mutableListOf<DinoObstacle>()

    // Bloxx Breaker (Brick Breaker) state
    private data class BloxxBrick(val row: Int, val col: Int, val width: Int, var hp: Int, val maxHp: Int)
    private val bloxxLock = Any()
    private var bloxxPaddleX: Float = 0.5f
    private var bloxxBallX: Float = 22f
    private var bloxxBallY: Float = 18f
    private var bloxxBallVx: Float = 0.35f
    private var bloxxBallVy: Float = -0.35f
    private var bloxxBallStuck: Boolean = true
    private var bloxxScore: Int = 0
    private var bloxxLives: Int = 3
    private var bloxxLevel: Int = 1
    private var bloxxGameOver: Boolean = false
    private var bloxxLastCols: Int = 44
    private var bloxxLastRows: Int = 22
    private val bloxxBricks = mutableListOf<BloxxBrick>()

    private fun resetDinoGame() {
        synchronized(dinoLock) {
            dinoY = 0f
            dinoVy = 0f
            dinoScore = 0
            dinoGameOver = false
            dinoSpawnDist = 18f
            dinoObstacles.clear()
        }
    }

    private fun resetBloxxGame(cols: Int = bloxxLastCols, rows: Int = bloxxLastRows, keepScore: Boolean = false) {
        synchronized(bloxxLock) {
            bloxxLastCols = cols.coerceAtLeast(24)
            bloxxLastRows = rows.coerceAtLeast(14)
            bloxxPaddleX = 0.5f
            bloxxBallStuck = true
            if (!keepScore) {
                bloxxScore = 0
                bloxxLives = 3
                bloxxLevel = 1
            }
            bloxxGameOver = false
            val speedScale = (1f + (bloxxLevel - 1) * 0.14f).coerceAtMost(1.8f)
            bloxxBallVx = 0.32f * speedScale * (if (ufoRand.nextBoolean()) 1f else -1f)
            bloxxBallVy = -0.34f * speedScale
            bloxxBricks.clear()
            val brickW = 4
            val gap = 1
            val step = brickW + gap
            val margin = 2
            val usableW = (bloxxLastCols - margin * 2).coerceAtLeast(step)
            val perRow = usableW / step
            val startCol = ((bloxxLastCols - (perRow * step - gap)) / 2).coerceAtLeast(1)
            val brickRows = (3 + (bloxxLevel - 1).coerceAtMost(3)).coerceAtMost((bloxxLastRows / 3).coerceAtLeast(3))
            for (r in 0 until brickRows) {
                val rowIdx = 2 + r
                val hp = if (r == 0 && bloxxLevel >= 2) 2 else 1
                for (i in 0 until perRow) {
                    bloxxBricks.add(BloxxBrick(rowIdx, startCol + i * step, brickW, hp, hp))
                }
            }
        }
    }

    // Tetris state (10 cols x up to 20 rows)
    private val tetrisLock = Any()
    private val tetrisBoardW = 10
    private var tetrisBoardH = 20
    private var tetrisBoard = Array(20) { IntArray(10) } // 0 = empty, 1..7 = piece id
    private var tetrisPieceId = 1
    private var tetrisRot = 0
    private var tetrisPx = 3
    private var tetrisPy = 0
    private var tetrisNextId = 2
    private var tetrisScore = 0
    private var tetrisLines = 0
    private var tetrisLevel = 1
    private var tetrisGameOver = false
    private var tetrisDropTick = 0
    private var tetrisSensorMoveCooldown = 0
    private var tetrisSensorRotCooldown = 0
    private var tetrisLastCols = 44
    private var tetrisLastRows = 22

    // 7 Tetrominoes (I, O, T, S, Z, J, L), 4 rotations each, 4 (dx, dy) cells
    private val tetrominoes = arrayOf(
        // 1: I
        arrayOf(
            intArrayOf(0, 1, 1, 1, 2, 1, 3, 1),
            intArrayOf(2, 0, 2, 1, 2, 2, 2, 3),
            intArrayOf(0, 2, 1, 2, 2, 2, 3, 2),
            intArrayOf(1, 0, 1, 1, 1, 2, 1, 3)
        ),
        // 2: O
        arrayOf(
            intArrayOf(1, 0, 2, 0, 1, 1, 2, 1),
            intArrayOf(1, 0, 2, 0, 1, 1, 2, 1),
            intArrayOf(1, 0, 2, 0, 1, 1, 2, 1),
            intArrayOf(1, 0, 2, 0, 1, 1, 2, 1)
        ),
        // 3: T
        arrayOf(
            intArrayOf(1, 0, 0, 1, 1, 1, 2, 1),
            intArrayOf(1, 0, 1, 1, 2, 1, 1, 2),
            intArrayOf(0, 1, 1, 1, 2, 1, 1, 2),
            intArrayOf(1, 0, 0, 1, 1, 1, 1, 2)
        ),
        // 4: S
        arrayOf(
            intArrayOf(1, 0, 2, 0, 0, 1, 1, 1),
            intArrayOf(1, 0, 1, 1, 2, 1, 2, 2),
            intArrayOf(1, 1, 2, 1, 0, 2, 1, 2),
            intArrayOf(0, 0, 0, 1, 1, 1, 1, 2)
        ),
        // 5: Z
        arrayOf(
            intArrayOf(0, 0, 1, 0, 1, 1, 2, 1),
            intArrayOf(2, 0, 1, 1, 2, 1, 1, 2),
            intArrayOf(0, 1, 1, 1, 1, 2, 2, 2),
            intArrayOf(1, 0, 0, 1, 1, 1, 0, 2)
        ),
        // 6: J
        arrayOf(
            intArrayOf(0, 0, 0, 1, 1, 1, 2, 1),
            intArrayOf(1, 0, 2, 0, 1, 1, 1, 2),
            intArrayOf(0, 1, 1, 1, 2, 1, 2, 2),
            intArrayOf(1, 0, 1, 1, 0, 2, 1, 2)
        ),
        // 7: L
        arrayOf(
            intArrayOf(2, 0, 0, 1, 1, 1, 2, 1),
            intArrayOf(1, 0, 1, 1, 1, 2, 2, 2),
            intArrayOf(0, 1, 1, 1, 2, 1, 0, 2),
            intArrayOf(0, 0, 1, 0, 1, 1, 1, 2)
        )
    )

    private fun tetrisCanPlaceLocked(pieceId: Int, rot: Int, px: Int, py: Int): Boolean {
        val cells = tetrominoes[(pieceId - 1).coerceIn(0, 6)][rot and 3]
        for (i in 0 until 4) {
            val x = px + cells[i * 2]
            val y = py + cells[i * 2 + 1]
            if (x !in 0 until tetrisBoardW || y < 0 || y >= tetrisBoardH) return false
            if (tetrisBoard[y][x] != 0) return false
        }
        return true
    }

    private fun resetTetrisGame(rows: Int = tetrisLastRows) {
        synchronized(tetrisLock) {
            tetrisBoardH = (rows - 3).coerceIn(14, 48)
            tetrisBoard = Array(tetrisBoardH) { IntArray(tetrisBoardW) }
            tetrisScore = 0
            tetrisLines = 0
            tetrisLevel = 1
            tetrisGameOver = false
            tetrisDropTick = 0
            tetrisPieceId = ufoRand.nextInt(7) + 1
            tetrisNextId = ufoRand.nextInt(7) + 1
            tetrisRot = 0
            tetrisPx = 3
            tetrisPy = 0
        }
    }

    private fun tetrisSpawnNextLocked() {
        tetrisPieceId = tetrisNextId
        tetrisNextId = ufoRand.nextInt(7) + 1
        tetrisRot = 0
        tetrisPx = 3
        tetrisPy = 0
        if (!tetrisCanPlaceLocked(tetrisPieceId, tetrisRot, tetrisPx, tetrisPy)) {
            tetrisGameOver = true
            playTerminalSfx("gameover")
        }
    }

    private fun tetrisLockAndClearLocked() {
        val cells = tetrominoes[(tetrisPieceId - 1).coerceIn(0, 6)][tetrisRot and 3]
        for (i in 0 until 4) {
            val x = tetrisPx + cells[i * 2]
            val y = tetrisPy + cells[i * 2 + 1]
            if (y in 0 until tetrisBoardH && x in 0 until tetrisBoardW) {
                tetrisBoard[y][x] = tetrisPieceId
            }
        }
        var cleared = 0
        var y = tetrisBoardH - 1
        while (y >= 0) {
            if (tetrisBoard[y].all { it != 0 }) {
                cleared++
                for (yy in y downTo 1) {
                    tetrisBoard[yy] = tetrisBoard[yy - 1].copyOf()
                }
                tetrisBoard[0] = IntArray(tetrisBoardW)
            } else {
                y--
            }
        }
        if (cleared > 0) {
            tetrisLines += cleared
            val basePts = when (cleared) {
                1 -> 100
                2 -> 300
                3 -> 500
                else -> 800
            }
            tetrisScore += basePts * tetrisLevel
            tetrisLevel = 1 + (tetrisLines / 10)
            if (tetrisScore > prefs.terminalTetrisHighScore) {
                prefs.terminalTetrisHighScore = tetrisScore
            }
            playTerminalSfx("clear")
        }
        tetrisSpawnNextLocked()
    }

    private fun tetrisRotateLocked() {
        val nextRot = (tetrisRot + 1) and 3
        val kicks = intArrayOf(0, -1, 1, -2, 2)
        for (dx in kicks) {
            if (tetrisCanPlaceLocked(tetrisPieceId, nextRot, tetrisPx + dx, tetrisPy)) {
                tetrisRot = nextRot
                tetrisPx += dx
                playTerminalSfx("rotate")
                return
            }
        }
    }

    private fun tetrisHardDropLocked() {
        var dropped = 0
        while (tetrisCanPlaceLocked(tetrisPieceId, tetrisRot, tetrisPx, tetrisPy + 1)) {
            tetrisPy++
            dropped++
        }
        tetrisScore += dropped * 2
        if (tetrisScore > prefs.terminalTetrisHighScore) {
            prefs.terminalTetrisHighScore = tetrisScore
        }
        playTerminalSfx("drop")
        tetrisLockAndClearLocked()
    }

    private fun ensureFluidGrid(cols: Int, rows: Int) {
        synchronized(fluidLock) {
            if (fluidWaveY.size != cols) {
                fluidWaveY = FloatArray(cols)
                fluidWaveV = FloatArray(cols)
            }
            fluidCols = cols
            fluidRows = rows
        }
    }

    fun isInteractiveGameRunning(): Boolean =
        isHackAnimActive && (hackAnimMode == "dino" || hackAnimMode == "ufo" || hackAnimMode == "bloxx" || hackAnimMode == "tetris")

    fun isTetrisRunning(): Boolean = isHackAnimActive && hackAnimMode == "tetris"

    fun handleGameSpaceAction(): Boolean {
        if (!isInteractiveGameRunning()) return false
        if (hackAnimMode == "tetris") {
            synchronized(tetrisLock) {
                if (tetrisGameOver) resetTetrisGame(tetrisLastRows) else tetrisHardDropLocked()
            }
            return true
        }
        injectFluidTouch(0.5f, 0.5f)
        return true
    }

    fun handleGameUpAction(): Boolean {
        if (!isInteractiveGameRunning()) return false
        if (hackAnimMode == "tetris") {
            synchronized(tetrisLock) {
                if (tetrisGameOver) resetTetrisGame(tetrisLastRows) else tetrisRotateLocked()
            }
            return true
        }
        injectFluidTouch(0.5f, 0.5f)
        return true
    }

    fun handleGameDownAction(): Boolean {
        if (!isHackAnimActive || hackAnimMode != "tetris") return false
        synchronized(tetrisLock) {
            if (!tetrisGameOver) {
                if (tetrisCanPlaceLocked(tetrisPieceId, tetrisRot, tetrisPx, tetrisPy + 1)) {
                    tetrisPy++
                    tetrisScore++
                    if (tetrisScore > prefs.terminalTetrisHighScore) {
                        prefs.terminalTetrisHighScore = tetrisScore
                    }
                } else {
                    tetrisLockAndClearLocked()
                }
            }
        }
        return true
    }

    fun handleGameNudge(deltaX: Float): Boolean {
        if (!isHackAnimActive) return false
        return when (hackAnimMode) {
            "ufo" -> {
                synchronized(ufoLock) {
                    ufoX = (ufoX + deltaX).coerceIn(0.03f, 0.97f)
                }
                true
            }
            "bloxx" -> {
                synchronized(bloxxLock) {
                    bloxxPaddleX = (bloxxPaddleX + deltaX).coerceIn(0.05f, 0.95f)
                }
                true
            }
            "tetris" -> {
                synchronized(tetrisLock) {
                    if (!tetrisGameOver) {
                        val step = if (deltaX < 0f) -1 else 1
                        if (tetrisCanPlaceLocked(tetrisPieceId, tetrisRot, tetrisPx + step, tetrisPy)) {
                            tetrisPx += step
                        }
                    }
                }
                true
            }
            else -> false
        }
    }

    fun injectFluidTouch(normX: Float, normY: Float) {
        if (!isHackAnimActive) return
        if (hackAnimMode == "tetris") {
            synchronized(tetrisLock) {
                if (tetrisGameOver) {
                    resetTetrisGame(tetrisLastRows)
                } else if (normY >= 0.72f) {
                    tetrisHardDropLocked()
                } else if (normX < 0.33f) {
                    if (tetrisCanPlaceLocked(tetrisPieceId, tetrisRot, tetrisPx - 1, tetrisPy)) tetrisPx--
                } else if (normX > 0.67f) {
                    if (tetrisCanPlaceLocked(tetrisPieceId, tetrisRot, tetrisPx + 1, tetrisPy)) tetrisPx++
                } else {
                    tetrisRotateLocked()
                }
            }
            return
        }
        if (hackAnimMode == "ufo") {
            synchronized(ufoLock) {
                if (ufoGameOver) {
                    resetUfoGame()
                } else if (ufoFireCooldown <= 0) {
                    fireUfoLaserLocked()
                    playTerminalSfx("shoot")
                }
            }
            return
        }
        if (hackAnimMode == "dino") {
            synchronized(dinoLock) {
                if (dinoGameOver) {
                    resetDinoGame()
                } else if (dinoY <= 0.05f) {
                    dinoVy = 1.05f
                    playTerminalSfx("jump")
                }
            }
            return
        }
        if (hackAnimMode == "bloxx") {
            synchronized(bloxxLock) {
                if (bloxxGameOver) {
                    resetBloxxGame(bloxxLastCols, bloxxLastRows, keepScore = false)
                } else {
                    bloxxPaddleX = normX.coerceIn(0.08f, 0.92f)
                    if (bloxxBallStuck) {
                        bloxxBallStuck = false
                        playTerminalSfx("jump")
                    }
                }
            }
            return
        }
        if (hackAnimMode != "fluid") return
        synchronized(fluidLock) {
            val cols = fluidCols.coerceAtLeast(8)
            val center = (normX.coerceIn(0f, 1f) * (cols - 1)).toInt()
            val strength = (2.8f - normY.coerceIn(0f, 1f) * 1.4f).coerceIn(1.0f, 2.8f)
            for (d in -3..3) {
                val idx = center + d
                if (idx in 0 until cols) {
                    val falloff = 1f - (kotlin.math.abs(d) / 4f)
                    fluidWaveV[idx] += strength * falloff
                }
            }
        }
    }

    private fun startFluidSensors() {
        if (fluidSensorListener != null) return
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                when (event.sensor.type) {
                    Sensor.TYPE_ACCELEROMETER -> {
                        fluidAccelX = fluidAccelX * 0.45f + event.values[0] * 0.55f
                        fluidAccelY = fluidAccelY * 0.45f + event.values[1] * 0.55f
                    }
                    Sensor.TYPE_GYROSCOPE -> {
                        fluidGyroX = event.values[0]
                        fluidGyroY = event.values[1]
                        fluidGyroZ = event.values[2]
                        val spin = kotlin.math.abs(fluidGyroX) + kotlin.math.abs(fluidGyroY) + kotlin.math.abs(fluidGyroZ)
                        if (spin > 0.5f) {
                            synchronized(fluidLock) {
                                val cols = fluidCols
                                if (fluidWaveV.size == cols && cols > 2) {
                                    val hitCol = ((cols / 2) + (fluidGyroZ * (cols / 7f)).toInt()).coerceIn(1, cols - 2)
                                    fluidWaveV[hitCol] += (spin * 0.65f).coerceAtMost(3.2f)
                                }
                            }
                        }
                    }
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        fluidSensorListener = listener
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
        }
        sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    private fun stopFluidSensors() {
        val listener = fluidSensorListener ?: return
        fluidSensorListener = null
        try {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            sm?.unregisterListener(listener)
        } catch (_: Exception) {}
    }

    private val screensaverCheckRunnable = object : Runnable {
        override fun run() {
            if (!isTerminalResumed || !prefs.terminalMode || !prefs.terminalHackScreensaver) return
            val thresholdMs = prefs.terminalHackScreensaverSec * 1000L
            val idleMs = System.currentTimeMillis() - lastTerminalActivityMs
            val busy = currentProcess != null || isLiveStatsActive || isHackAnimActive || isTimerActive
            if (!busy && idleMs >= thresholdMs) {
                startHackAnim(mode = prefs.terminalHackScreensaverMode, asScreensaver = true)
                return
            }
            mainHandler.postDelayed(this, 1000L)
        }
    }

    fun setTerminalResumed(resumed: Boolean) {
        isTerminalResumed = resumed
        if (resumed) {
            lastTerminalActivityMs = System.currentTimeMillis()
            if (prefs.terminalHackScreensaver) {
                scheduleScreensaverCheck()
            }
        } else {
            stopScreensaverWatcher()
            if (isHackAnimScreensaver) {
                stopHackAnim(silent = true)
            }
        }
    }

    fun notifyUserActivity() {
        lastTerminalActivityMs = System.currentTimeMillis()
        if (isHackAnimScreensaver) {
            stopHackAnim(silent = true)
        }
        if (isTerminalResumed && prefs.terminalHackScreensaver) {
            scheduleScreensaverCheck()
        }
    }

    private fun scheduleScreensaverCheck() {
        mainHandler.removeCallbacks(screensaverCheckRunnable)
        if (isTerminalResumed && prefs.terminalMode && prefs.terminalHackScreensaver) {
            mainHandler.postDelayed(screensaverCheckRunnable, 1000L)
        }
    }

    private fun stopScreensaverWatcher() {
        mainHandler.removeCallbacks(screensaverCheckRunnable)
    }

    fun isHackAnimRunning(): Boolean = isHackAnimActive

    private var lastVsyncNanos: Long = 0L
    private val vsyncFrameCallback = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isHackAnimActive) return
            if (lastVsyncNanos == 0L || frameTimeNanos - lastVsyncNanos >= 15_500_000L) {
                lastVsyncNanos = frameTimeNanos
                hackAnimFrame++
                when (hackAnimMode) {
                    "fluid" -> {
                        val (cols, rows) = callbacks.getFluidFullScreenGridSize() ?: (fluidCols to fluidRows)
                        ensureFluidGrid(cols, rows)
                        callbacks.onFluidFullScreenFrame(true, buildFluidFullScreenSpannable())
                    }
                    "ufo" -> {
                        val (cols, rows) = callbacks.getFluidFullScreenGridSize() ?: (ufoLastCols to ufoLastRows)
                        callbacks.onFluidFullScreenFrame(true, buildUfoSpannable(cols, rows))
                    }
                    "dino" -> {
                        val (cols, rows) = callbacks.getFluidFullScreenGridSize() ?: (dinoLastCols to dinoLastRows)
                        callbacks.onFluidFullScreenFrame(true, buildDinoSpannable(cols, rows))
                    }
                    "bloxx" -> {
                        val (cols, rows) = callbacks.getFluidFullScreenGridSize() ?: (bloxxLastCols to bloxxLastRows)
                        callbacks.onFluidFullScreenFrame(true, buildBloxxSpannable(cols, rows))
                    }
                    "tetris" -> {
                        val (cols, rows) = callbacks.getFluidFullScreenGridSize() ?: (tetrisLastCols to tetrisLastRows)
                        callbacks.onFluidFullScreenFrame(true, buildTetrisSpannable(cols, rows))
                    }
                }
            }
            if (isHackAnimActive && (hackAnimMode == "ufo" || hackAnimMode == "dino" || hackAnimMode == "bloxx" || hackAnimMode == "tetris" || hackAnimMode == "fluid")) {
                android.view.Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    fun stopHackAnim(silent: Boolean = false) {
        if (!isHackAnimActive) return
        val wasScreensaver = isHackAnimScreensaver
        val wasOverlay = hackAnimMode == "fluid" || hackAnimMode == "ufo" || hackAnimMode == "dino" || hackAnimMode == "bloxx" || hackAnimMode == "tetris"
        isHackAnimActive = false
        isHackAnimScreensaver = false
        stopFluidSensors()
        mainHandler.post {
            try {
                android.view.Choreographer.getInstance().removeFrameCallback(vsyncFrameCallback)
            } catch (_: Exception) {}
        }
        if (wasOverlay) {
            callbacks.onFluidFullScreenFrame(false, null)
        }
        try {
            hackAnimScheduler?.shutdownNow()
            hackAnimScheduler = null
        } catch (e: Exception) {
            // Ignore
        }
        val prevStart = hackAnimStartIndex
        hackAnimStartIndex = -1
        hackAnimFrame = 0
        callbacks.onRunningStateChanged(false)
        if (wasScreensaver && !wasOverlay && prevStart >= 0) {
            callbacks.onUpdateLiveLog(prevStart, listOf(TerminalLogItem("[screensaver paused]", TerminalItemType.OUTPUT)))
        } else if (!silent && !wasScreensaver) {
            callbacks.onAddLog(TerminalLogItem("^C [session closed]", TerminalItemType.OUTPUT))
        }
        if (isTerminalResumed && prefs.terminalHackScreensaver) {
            lastTerminalActivityMs = System.currentTimeMillis()
            scheduleScreensaverCheck()
        }
    }

    fun startHackAnim(mode: String = "cyber", asScreensaver: Boolean = false) {
        stopLiveStats()
        stopHackAnim(silent = true)
        isHackAnimActive = true
        isHackAnimScreensaver = asScreensaver
        hackAnimMode = mode
        hackAnimFrame = 0
        callbacks.onRunningStateChanged(!asScreensaver)

        hackAnimStartIndex = callbacks.getCurrentLogCount()
        if (mode == "fluid" || mode == "cyber" || mode == "ufo" || mode == "dino" || mode == "bloxx") {
            startFluidSensors()
        }

        if (mode == "fluid") {
            val (cols, rows) = callbacks.getFluidFullScreenGridSize() ?: (44 to 22)
            ensureFluidGrid(cols, rows)
            if (!asScreensaver) {
                callbacks.onAddLogs(listOf(TerminalLogItem("[fluid working-area active — tilt, shake, or touch]", TerminalItemType.SUCCESS)))
            }
            callbacks.onFluidFullScreenFrame(true, buildFluidFullScreenSpannable())
        } else if (mode == "ufo") {
            resetUfoGame()
            val (cols, rows) = callbacks.getFluidFullScreenGridSize() ?: (44 to 22)
            ufoLastCols = cols
            ufoLastRows = rows
            callbacks.onAddLogs(listOf(TerminalLogItem("[UFO SHOOTER: tilt phone to steer, tap screen to shoot, Back/ESC to quit]", TerminalItemType.SUCCESS)))
            callbacks.onFluidFullScreenFrame(true, buildUfoSpannable(cols, rows))
        } else if (mode == "dino") {
            resetDinoGame()
            val (cols, rows) = callbacks.getFluidFullScreenGridSize() ?: (44 to 22)
            dinoLastCols = cols
            dinoLastRows = rows
            callbacks.onAddLogs(listOf(TerminalLogItem("[DINO RUNNER: tap screen or flick phone to jump, Back/ESC to quit]", TerminalItemType.SUCCESS)))
            callbacks.onFluidFullScreenFrame(true, buildDinoSpannable(cols, rows))
        } else if (mode == "bloxx") {
            val (cols, rows) = callbacks.getFluidFullScreenGridSize() ?: (44 to 22)
            resetBloxxGame(cols, rows, keepScore = false)
            callbacks.onAddLogs(listOf(TerminalLogItem("[BLOXX BREAKER: tilt or drag to move paddle, tap to launch, Back/ESC to quit]", TerminalItemType.SUCCESS)))
            callbacks.onFluidFullScreenFrame(true, buildBloxxSpannable(cols, rows))
        } else if (mode == "tetris") {
            val (cols, rows) = callbacks.getFluidFullScreenGridSize() ?: (44 to 22)
            tetrisLastCols = cols
            tetrisLastRows = rows
            resetTetrisGame(rows)
            callbacks.onAddLogs(listOf(TerminalLogItem("[TETRIS: tap left/right/center/bottom or use ◀ ▶ ▲ ▼ + SPACE, Back/ESC to quit]", TerminalItemType.SUCCESS)))
            callbacks.onFluidFullScreenFrame(true, buildTetrisSpannable(cols, rows))
        } else {
            ensureFluidGrid(28, 11)
            val initialItems = buildHackAnimItems()
            callbacks.onAddLogs(initialItems)
        }

        if (mode == "ufo" || mode == "dino" || mode == "bloxx" || mode == "tetris" || mode == "fluid") {
            lastVsyncNanos = 0L
            mainHandler.post {
                if (isHackAnimActive && (hackAnimMode == "ufo" || hackAnimMode == "dino" || hackAnimMode == "bloxx" || hackAnimMode == "tetris" || hackAnimMode == "fluid")) {
                    android.view.Choreographer.getInstance().removeFrameCallback(vsyncFrameCallback)
                    android.view.Choreographer.getInstance().postFrameCallback(vsyncFrameCallback)
                }
            }
            return
        }

        val frameDelayMs = 120L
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
            }, frameDelayMs, frameDelayMs, TimeUnit.MILLISECONDS)
        }
    }

    private fun handleHackAnimCommand(args: List<String>) {
        if (args.isNotEmpty()) {
            when (args[0].lowercase()) {
                "setscn", "screensaver", "saver", "idle" -> handleHackScreensaverCommand(args.drop(1))
                "matrix", "rain", "cmatrix" -> startHackAnim("matrix")
                "brute", "crack", "hash", "hashcat" -> startHackAnim("brute")
                "fluid", "water", "liquid", "gyro" -> startHackAnim("fluid")
                "ufo" -> startHackAnim("ufo")
                "dino", "trex", "runner" -> startHackAnim("dino")
                "bloxx", "breaker", "brick", "breakout" -> startHackAnim("bloxx")
                "tetris", "tet", "blocks" -> startHackAnim("tetris")
                "stop", "quit", "exit" -> stopHackAnim()
                "help", "?" -> {
                    callbacks.onAddLog(TerminalLogItem("hackanim - Live Linux/Pentest Telemetry & Screensaver:", TerminalItemType.SUCCESS))
                    callbacks.onAddLog(TerminalLogItem("  hackanim                  : Live nmap/tcpdump/ssh/fluid", TerminalItemType.OUTPUT))
                    callbacks.onAddLog(TerminalLogItem("  hackanim fluid            : Gyro+Accel ASCII fluid sim", TerminalItemType.OUTPUT))
                    callbacks.onAddLog(TerminalLogItem("  hackanim matrix           : Cascading digital rain", TerminalItemType.OUTPUT))
                    callbacks.onAddLog(TerminalLogItem("  hackanim brute            : Hashcat SHA-512 audit stream", TerminalItemType.OUTPUT))
                    callbacks.onAddLog(TerminalLogItem("  hackanim setscn <on|off|sec> : Set as idle screensaver", TerminalItemType.OUTPUT))
                    callbacks.onAddLog(TerminalLogItem("  ESC or Ctrl+C             : Stop animation", TerminalItemType.OUTPUT))
                }
                else -> startHackAnim("cyber")
            }
        } else {
            startHackAnim("cyber")
        }
    }

    private var setScnBlockStartIndex: Int = -1

    private fun buildSetScnMenuItems(): List<TerminalLogItem> {
        val state = if (prefs.terminalHackScreensaver) "ON" else "OFF"
        val curMode = prefs.terminalHackScreensaverMode
        val sec = prefs.terminalHackScreensaverSec
        val items = mutableListOf<TerminalLogItem>()
        items.add(TerminalLogItem("=== SCREENSAVER SELECTOR ($state | mode: $curMode | ${sec}s) ===", TerminalItemType.BANNER))
        val modes = listOf(
            "fluid" to "Closed-Cube ASCII Fluid (Gyro + Accel)",
            "cyber" to "Linux / Pentest Recon & Telemetry",
            "matrix" to "Matrix Digital Rain",
            "brute" to "Hashcat SHA-512 Audit Stream"
        )
        for ((id, desc) in modes) {
            val mark = if (curMode == id) "[*]" else "[ ]"
            val type = if (curMode == id) TerminalItemType.SUCCESS else TerminalItemType.OUTPUT
            items.add(TerminalLogItem("  $mark $id — $desc", type, actionCommand = "__setscn:mode:$id"))
        }
        items.add(TerminalLogItem("  [Turn ON]   [Preview Now]", TerminalItemType.SUCCESS, actionCommand = if (prefs.terminalHackScreensaver) "__setscn:preview" else "__setscn:on"))
        items.add(TerminalLogItem("  [Turn OFF]", TerminalItemType.ERROR, actionCommand = "__setscn:off"))
        items.add(TerminalLogItem("  Idle Timeout: [10s] (tap for 10s)", if (sec == 10) TerminalItemType.SUCCESS else TerminalItemType.OUTPUT, actionCommand = "__setscn:sec:10"))
        items.add(TerminalLogItem("                [15s] (tap for 15s)", if (sec == 15) TerminalItemType.SUCCESS else TerminalItemType.OUTPUT, actionCommand = "__setscn:sec:15"))
        items.add(TerminalLogItem("                [30s] (tap for 30s)", if (sec == 30) TerminalItemType.SUCCESS else TerminalItemType.OUTPUT, actionCommand = "__setscn:sec:30"))
        items.add(TerminalLogItem("                [60s] (tap for 60s)", if (sec == 60) TerminalItemType.SUCCESS else TerminalItemType.OUTPUT, actionCommand = "__setscn:sec:60"))
        return items
    }

    private fun handleHackScreensaverCommand(args: List<String>) {
        if (args.isEmpty() || args[0].lowercase() in listOf("select", "list", "menu", "choose")) {
            setScnBlockStartIndex = callbacks.getCurrentLogCount()
            callbacks.onAddLogs(buildSetScnMenuItems())
            return
        }
        val first = args[0].lowercase()
        when (first) {
            "off", "false", "0", "disable" -> {
                prefs.terminalHackScreensaver = false
                stopScreensaverWatcher()
                if (isHackAnimScreensaver) stopHackAnim(silent = true)
                callbacks.onAddLog(TerminalLogItem("HackAnim screensaver disabled.", TerminalItemType.SUCCESS))
            }
            "on", "true", "enable" -> {
                for (arg in args.drop(1)) {
                    val low = arg.lowercase()
                    val secArg = low.removeSuffix("s").toIntOrNull()
                    if (secArg != null && secArg in 5..600) {
                        prefs.terminalHackScreensaverSec = secArg
                    } else if (low in listOf("fluid", "cyber", "matrix", "brute")) {
                        prefs.terminalHackScreensaverMode = low
                    }
                }
                prefs.terminalHackScreensaver = true
                lastTerminalActivityMs = System.currentTimeMillis()
                scheduleScreensaverCheck()
                callbacks.onAddLog(TerminalLogItem("HackAnim screensaver ON (mode: ${prefs.terminalHackScreensaverMode}, ${prefs.terminalHackScreensaverSec}s idle).", TerminalItemType.SUCCESS))
            }
            "fluid", "cyber", "matrix", "brute" -> {
                prefs.terminalHackScreensaverMode = first
                val secArg = args.getOrNull(1)?.removeSuffix("s")?.toIntOrNull()
                if (secArg != null && secArg in 5..600) {
                    prefs.terminalHackScreensaverSec = secArg
                }
                prefs.terminalHackScreensaver = true
                lastTerminalActivityMs = System.currentTimeMillis()
                scheduleScreensaverCheck()
                callbacks.onAddLog(TerminalLogItem("HackAnim screensaver set to '$first' (ON, ${prefs.terminalHackScreensaverSec}s idle).", TerminalItemType.SUCCESS))
            }
            else -> {
                val sec = first.removeSuffix("s").toIntOrNull()
                if (sec != null && sec in 5..600) {
                    prefs.terminalHackScreensaverSec = sec
                    prefs.terminalHackScreensaver = true
                    lastTerminalActivityMs = System.currentTimeMillis()
                    scheduleScreensaverCheck()
                    callbacks.onAddLog(TerminalLogItem("HackAnim screensaver ON (mode: ${prefs.terminalHackScreensaverMode}, ${sec}s idle).", TerminalItemType.SUCCESS))
                } else {
                    callbacks.onAddLog(TerminalLogItem("Usage: hackanim setscn [fluid|cyber|matrix|brute|on|off|5..600]", TerminalItemType.ERROR))
                }
            }
        }
    }

    private val realisticHosts = listOf(
        Triple("10.14.2.48", "edge-gw-01.internal", "Ubuntu 24.04.1 LTS"),
        Triple("172.16.8.19", "db-replica-02.prod", "Debian 12 (bookworm)"),
        Triple("192.168.10.5", "k8s-ctrl-01.cluster", "Linux 6.8.0-45-generic"),
        Triple("10.0.4.112", "auth-vault.corp", "Alpine Linux 3.20")
    )

    private val realisticPorts = listOf(
        "22/tcp   open   ssh       OpenSSH 9.6p1",
        "80/tcp   open   http      nginx 1.24.0",
        "443/tcp  open   ssl/https nginx 1.24.0 (TLSv1.3)",
        "5432/tcp open   postgresql PostgreSQL 16.2",
        "6379/tcp filtered redis   no-response",
        "9090/tcp open   prometheus metrics-exporter"
    )

    private val realisticJournalEvents = listOf(
        Pair("sshd[4182]: Accepted publickey for ops from 10.14.0.9 port 51924 ssh2: ED25519", TerminalItemType.SUCCESS),
        Pair("kernel: [UFW AUDIT] IN=wlan0 OUT= SRC=185.220.101.4 DST=192.168.0.102 PROTO=TCP DPT=443", TerminalItemType.OUTPUT),
        Pair("nginx[1904]: 10.14.2.1 - GET /api/v2/health HTTP/2.0 200 1.4ms", TerminalItemType.OUTPUT),
        Pair("systemd[1]: Started session-842.scope - Session 842 of User ops.", TerminalItemType.SUCCESS),
        Pair("sudo[4210]: ops : TTY=pts/2 ; PWD=/var/log ; COMMAND=/usr/sbin/tcpdump -i any", TerminalItemType.BANNER),
        Pair("kernel: tcp_v4_rcv: SYN backlog 12/1024 rtt=1.82ms cwnd=10", TerminalItemType.OUTPUT),
        Pair("audit[4215]: SYSCALL arch=c000003e syscall=59 success=yes exit=0 comm=\"openssl\"", TerminalItemType.SUCCESS),
        Pair("sshd[4229]: Invalid user admin from 45.155.205.93 port 44102 [preauth]", TerminalItemType.ERROR)
    )

    private fun renderHackerProgressBar(percent: Int, width: Int = 16): String {
        val filled = ((percent.coerceIn(0, 100) * width) / 100)
        val empty = (width - filled).coerceAtLeast(0)
        return "=".repeat((filled - 1).coerceAtLeast(0)) + (if (filled > 0) ">" else "") + " ".repeat(empty)
    }

    private val fluidDeepChars = charArrayOf('#', '@', '%', '&', 'M', 'W', '8', 'B', '$', '0')
    private val fluidMidChars = charArrayOf('=', '+', '*', 'x', 'X', '/', '\\', '|', '{', '}', '(', ')', 'H', 'N')
    private val fluidUpperChars = charArrayOf('~', '-', '_', ':', ';', '<', '>', '?', '!', 's', 'z', 'c', 'v')
    private val fluidCrestChars = charArrayOf('~', '^', '-', '`', '=', '*', '+', 'v', 'w', 'm')
    private val fluidSprayChars = charArrayOf('.', ',', '\'', '`', '^', '*', 'o', '+', '!', '"', ':')

    private var fluidSmoothGx: Float = 0f
    private var fluidSmoothGy: Float = 9.8f
    private var fluidWaterVx: Float = 0f
    private var fluidWaterVy: Float = 0f
    private var fluidLastUx: Float = 0f
    private var fluidLastUy: Float = 1f
    @Volatile private var fluidFlowX: Float = 0f
    @Volatile private var fluidFlowY: Float = 0f

    private fun stepAndSnapshotFluid(cols: Int, rows: Int): Triple<FloatArray, FloatArray, Pair<Float, Float>> {
        synchronized(fluidLock) {
            if (fluidWaveY.size != cols) {
                fluidWaveY = FloatArray(cols)
                fluidWaveV = FloatArray(cols)
            }
            fluidCols = cols
            fluidRows = rows

            // Second-order spring-damper gravity inertia so water accelerates, overshoots slightly, and settles like real liquid
            val axForce = (fluidAccelX - fluidSmoothGx) * 0.032f
            val ayForce = (fluidAccelY - fluidSmoothGy) * 0.032f
            fluidWaterVx = (fluidWaterVx + axForce) * 0.85f
            fluidWaterVy = (fluidWaterVy + ayForce) * 0.85f
            fluidSmoothGx += fluidWaterVx
            fluidSmoothGy += fluidWaterVy

            val gLen = kotlin.math.hypot(fluidSmoothGx.toDouble(), fluidSmoothGy.toDouble()).toFloat()
            if (gLen > 1.0f) {
                fluidLastUx = fluidSmoothGx / gLen
                fluidLastUy = fluidSmoothGy / gLen
            }

            // Couple rotational slosh + gyro directly into surface waves
            val sloshImpulse = (fluidWaterVx * 0.22f) + (fluidGyroZ * 0.55f) + (fluidGyroY * 0.40f)
            val gyroEnergy = (fluidGyroX * 0.28f) + sloshImpulse
            for (i in 0 until cols) {
                val ambient = kotlin.math.sin(hackAnimFrame * 0.12 + i * 0.30).toFloat() * 0.018f
                val waveTilt = ((cols / 2f - i) / (cols * 0.5f)) * sloshImpulse * 0.28f
                val gyroKick = kotlin.math.sin(i * 0.38 + hackAnimFrame * 0.26).toFloat() * gyroEnergy * 0.14f
                fluidWaveV[i] += ambient + waveTilt + gyroKick
            }
            if (kotlin.math.abs(sloshImpulse) > 0.22f) {
                fluidWaveV[0] += sloshImpulse * 0.35f
                fluidWaveV[cols - 1] -= sloshImpulse * 0.35f
            }

            repeat(2) {
                val nextY = FloatArray(cols)
                for (i in 0 until cols) {
                    val left = if (i > 0) fluidWaveY[i - 1] else fluidWaveY[i]
                    val right = if (i < cols - 1) fluidWaveY[i + 1] else fluidWaveY[i]
                    val neighborForce = (left + right - 2f * fluidWaveY[i]) * 0.34f
                    val restoreForce = -fluidWaveY[i] * 0.055f
                    fluidWaveV[i] = (fluidWaveV[i] + neighborForce + restoreForce) * 0.945f
                    nextY[i] = (fluidWaveY[i] + fluidWaveV[i]).coerceIn(-5.5f, 5.5f)
                }
                for (i in 0 until cols) fluidWaveY[i] = nextY[i]
            }

            // Accumulate continuous character flow offset from water momentum + gyro + tilt
            val vx = (-fluidAccelX * 0.05f) + (fluidWaterVx * 0.45f) + (fluidGyroZ * 0.38f) + (fluidGyroY * 0.25f)
            val vy = (-fluidGyroX * 0.30f) + (fluidWaterVy * 0.40f) + (fluidWaveV[cols / 2] * 0.25f)
            if (kotlin.math.abs(vx) > 0.025f) fluidFlowX += vx
            if (kotlin.math.abs(vy) > 0.025f) fluidFlowY += vy

            return Triple(fluidWaveY.copyOf(), fluidWaveV.copyOf(), fluidLastUx to fluidLastUy)
        }
    }

    private fun pickFluidAsciiChar(
        diff: Float,
        vel: Float,
        r: Int,
        c: Int,
        frame: Int,
        theme: TerminalTheme
    ): Pair<Char, Int> {
        // Stable spatial hash shifted by continuous motion flow so ASCII chars visibly slide with the liquid
        val fc = c - fluidFlowX.toInt()
        val fr = r - fluidFlowY.toInt() + (vel * 2.5f).toInt()
        var h = (fr * 19349663) xor (fc * 83492791) xor ((vel * 12f).toInt() * 2971)
        h = (h xor (h ushr 13)) * 1274126177
        val idx = (h ushr 16) and 0x7FFF

        return when {
            diff >= 4.0f -> fluidDeepChars[idx % fluidDeepChars.size] to theme.accentColor
            diff >= 2.0f -> fluidMidChars[idx % fluidMidChars.size] to theme.accentColor
            diff >= 0.85f -> fluidUpperChars[idx % fluidUpperChars.size] to theme.promptColor
            diff >= 0.0f -> fluidCrestChars[idx % fluidCrestChars.size] to theme.textColor
            diff > -1.8f && vel > 0.14f && (idx % 3 != 0) -> fluidSprayChars[idx % fluidSprayChars.size] to theme.textColor
            diff > -3.5f && vel > 0.55f && (idx % 11 == 0) -> fluidSprayChars[idx % fluidSprayChars.size] to theme.secondaryColor
            else -> ' ' to theme.textColor
        }
    }

    private fun buildFluidFullScreenSpannable(): SpannableStringBuilder {
        val theme = TerminalTheme.resolve(prefs)
        val cols = fluidCols.coerceIn(20, 96)
        val rows = fluidRows.coerceIn(10, 72)
        val (waveY, waveV, gravityUnit) = stepAndSnapshotFluid(cols, rows)
        val (ux, uy) = gravityUnit

        val halfW = (cols - 1) * 0.5f * 0.55f
        val halfH = (rows - 1) * 0.5f
        val scale = kotlin.math.max(halfW, halfH).coerceAtLeast(1f)

        val out = SpannableStringBuilder()
        fun appendCol(text: String, color: Int) {
            val start = out.length
            out.append(text)
            out.setSpan(ForegroundColorSpan(color), start, out.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        for (r in (rows - 1) downTo 0) {
            var curColor = theme.textColor
            val sb = StringBuilder(cols)
            val ny = (r - (rows - 1) * 0.5f) / scale
            for (c in 0 until cols) {
                val nx = ((c - (cols - 1) * 0.5f) * 0.55f) / scale
                val baseDepth = (-(nx * ux + ny * uy) - 0.04f) * scale
                val tNorm = ((nx * uy - ny * ux) + 1.0f) * 0.5f
                val wIdx = (tNorm * (cols - 1)).toInt().coerceIn(0, cols - 1)
                val diff = baseDepth + waveY[wIdx]
                val vel = kotlin.math.abs(waveV[wIdx])
                val (ch, col) = pickFluidAsciiChar(diff, vel, r, c, hackAnimFrame, theme)
                if (sb.isNotEmpty() && col != curColor) {
                    appendCol(sb.toString(), curColor)
                    sb.clear()
                }
                curColor = col
                sb.append(ch)
            }
            if (sb.isNotEmpty()) {
                appendCol(sb.toString(), curColor)
            }
            if (r > 0) {
                out.append('\n')
            }
        }
        return out
    }

    private fun handleUfoCommand(args: List<String>) {
        when (args.firstOrNull()?.lowercase()) {
            "stop", "quit", "exit" -> stopHackAnim()
            "best", "high", "score" -> {
                callbacks.onAddLog(TerminalLogItem("UFO High Score: ${prefs.terminalUfoHighScore}", TerminalItemType.SUCCESS))
            }
            "help", "?" -> {
                callbacks.onAddLog(TerminalLogItem("ufo - Sensor-Controlled ASCII UFO Shooter:", TerminalItemType.SUCCESS))
                callbacks.onAddLog(TerminalLogItem("  ufo          : Launch UFO shooter in working area", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  ufo best     : Show high score", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  ufo stop     : Stop game (or press Back / ESC)", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  Controls     : Tilt phone to steer, tap screen to shoot", TerminalItemType.OUTPUT))
            }
            else -> startHackAnim("ufo")
        }
    }

    private fun buildUfoSpannable(rawCols: Int, rawRows: Int): SpannableStringBuilder {
        val theme = TerminalTheme.resolve(prefs)
        val cols = rawCols.coerceIn(24, 96)
        val rows = rawRows.coerceIn(12, 72)

        val charGrid = Array(rows) { CharArray(cols) { ' ' } }
        val colorGrid = Array(rows) { IntArray(cols) { theme.textColor } }

        fun putStr(r: Int, c: Int, text: String, color: Int) {
            if (r !in 0 until rows) return
            for (i in text.indices) {
                val cc = c + i
                if (cc in 0 until cols) {
                    charGrid[r][cc] = text[i]
                    colorGrid[r][cc] = color
                }
            }
        }

        // Scrolling ASCII starfield
        val starChars = charArrayOf('.', '+', '*', '`')
        for (r in 1 until rows) {
            for (c in 0 until cols) {
                val sr = (r - (hackAnimFrame / 3) + 10000)
                val h = ((sr * 73856093) xor (c * 19349663)) and 0x7FFF
                if (h % 47 == 0) {
                    charGrid[r][c] = starChars[h % starChars.size]
                    colorGrid[r][c] = theme.secondaryColor
                }
            }
        }

        val scoreSnap: Int
        val bestSnap: Int
        val hpSnap: Int
        val gameOverSnap: Boolean

        synchronized(ufoLock) {
            ufoLastCols = cols
            ufoLastRows = rows

            if (!ufoGameOver) {
                // Accelerometer steering: tilting phone right gives negative accelX
                val deadX = if (kotlin.math.abs(fluidAccelX) < 0.25f) 0f else fluidAccelX
                ufoX = (ufoX - (deadX / 9.81f) * 0.06f).coerceIn(0.03f, 0.97f)

                if (ufoInvulnFrames > 0) ufoInvulnFrames--
                if (ufoFireCooldown > 0) ufoFireCooldown--

                // Smooth auto-fire + gyro flick fire
                if (hackAnimFrame % 12 == 0 && ufoFireCooldown <= 0) {
                    fireUfoLaserLocked()
                } else if (kotlin.math.abs(fluidGyroZ) > 2.2f && ufoFireCooldown <= 0) {
                    fireUfoLaserLocked()
                }

                val ufoLeft = (ufoX * (cols - 5)).toInt().coerceIn(0, cols - 5)
                val ufoCenter = ufoLeft + 2
                val ufoRow = rows - 2

                // Move bullets up smoothly at 60 FPS
                val bulletIt = ufoBullets.iterator()
                while (bulletIt.hasNext()) {
                    val b = bulletIt.next()
                    b.y -= 0.80f
                    if (b.y < 1f) {
                        bulletIt.remove()
                    }
                }

                // Spawn obstacles: starts slow & relaxed, speeds up with score
                val spawnModulo = (18 - (ufoScore / 50)).coerceIn(6, 18)
                if (hackAnimFrame % spawnModulo == 0 && ufoObstacles.size < 22) {
                    val roll = ufoRand.nextInt(100)
                    val kind = when {
                        roll < 62 -> 0
                        roll < 90 -> 1
                        else -> 2
                    }
                    val obsW = when (kind) {
                        0 -> 1
                        1 -> 3
                        else -> 5
                    }
                    val maxHp = when (kind) {
                        0 -> 1
                        1 -> 2
                        else -> 4
                    }
                    val x = ufoRand.nextInt((cols - obsW).coerceAtLeast(1))
                    val speedBoost = (ufoScore / 450f).coerceAtMost(0.24f)
                    val spd = 0.06f + ufoRand.nextFloat() * 0.04f + speedBoost
                    ufoObstacles.add(UfoObstacle(x, 1.0f, spd, maxHp, maxHp, kind))
                }

                // Bullet vs Obstacle collisions (generous +-1 col hitbox radius)
                val obsIt = ufoObstacles.iterator()
                while (obsIt.hasNext()) {
                    val obs = obsIt.next()
                    val obsW = when (obs.kind) {
                        0 -> 1
                        1 -> 3
                        else -> 5
                    }
                    var destroyed = false
                    val bIt = ufoBullets.iterator()
                    while (bIt.hasNext()) {
                        val b = bIt.next()
                        if (b.x in (obs.x - 1)..(obs.x + obsW) && kotlin.math.abs(b.y - obs.y) <= 1.25f) {
                            bIt.remove()
                            obs.hp--
                            if (obs.hp <= 0) {
                                destroyed = true
                                val pts = when (obs.kind) {
                                    0 -> 10
                                    1 -> 25
                                    else -> 50
                                }
                                ufoScore += pts
                                if (ufoScore > prefs.terminalUfoHighScore) {
                                    prefs.terminalUfoHighScore = ufoScore
                                }
                                playTerminalSfx("hit")
                                val py = obs.y.toInt().coerceIn(1, rows - 1)
                                val burst = charArrayOf('*', '+', 'x', '.', '\'')
                                for (k in 0 until 5) {
                                    val px = (obs.x + obsW / 2 + ufoRand.nextInt(5) - 2).coerceIn(0, cols - 1)
                                    val pry = (py + ufoRand.nextInt(3) - 1).coerceIn(1, rows - 1)
                                    ufoParticles.add(UfoParticle(px, pry, 5, burst[k % burst.size]))
                                }
                                break
                            }
                        }
                    }
                    if (destroyed) {
                        obsIt.remove()
                        continue
                    }

                    // Move obstacle down
                    obs.y += obs.speed
                    val oy = obs.y.toInt()
                    if (oy >= ufoRow - 1 && oy <= ufoRow + 1) {
                        val overlapsUfo = (obs.x < ufoLeft + 5) && (obs.x + obsW > ufoLeft)
                        if (overlapsUfo && ufoInvulnFrames == 0) {
                            ufoHp--
                            ufoInvulnFrames = 18
                            obsIt.remove()
                            for (k in 0 until 6) {
                                val px = (ufoCenter + ufoRand.nextInt(7) - 3).coerceIn(0, cols - 1)
                                val pry = (ufoRow + ufoRand.nextInt(3) - 1).coerceIn(1, rows - 1)
                                ufoParticles.add(UfoParticle(px, pry, 6, if (k % 2 == 0) '#' else '*'))
                            }
                            if (ufoHp <= 0) {
                                ufoHp = 0
                                ufoGameOver = true
                                playTerminalSfx("gameover")
                            } else {
                                playTerminalSfx("damage")
                            }
                            continue
                        }
                    }
                    if (obs.y >= rows.toFloat()) {
                        obsIt.remove()
                    }
                }

                // Update explosion particles
                val pIt = ufoParticles.iterator()
                while (pIt.hasNext()) {
                    val p = pIt.next()
                    p.life--
                    if (p.life <= 0) pIt.remove()
                }
            }

            // Draw particles
            for (p in ufoParticles) {
                if (p.y in 1 until rows && p.x in 0 until cols) {
                    charGrid[p.y][p.x] = p.ch
                    colorGrid[p.y][p.x] = theme.errorColor
                }
            }

            // Draw bullets
            for (b in ufoBullets) {
                val br = b.y.toInt()
                if (br in 1 until rows && b.x in 0 until cols) {
                    charGrid[br][b.x] = '|'
                    colorGrid[br][b.x] = theme.promptColor
                }
            }

            // Draw obstacles
            for (obs in ufoObstacles) {
                val orow = obs.y.toInt()
                if (orow in 1 until rows) {
                    val sprite = when (obs.kind) {
                        0 -> if ((obs.x + hackAnimFrame) % 2 == 0) "*" else "@"
                        1 -> if (obs.hp == 1) "(x)" else "[#]"
                        else -> if (obs.hp <= 2) "{---}" else "{===}"
                    }
                    val col = if (obs.hp < obs.maxHp) theme.errorColor else if (obs.kind == 2) theme.accentColor else theme.errorColor
                    putStr(orow, obs.x, sprite, col)
                }
            }

            // Draw UFO
            val ufoLeft = (ufoX * (cols - 5)).toInt().coerceIn(0, cols - 5)
            val ufoRow = rows - 2
            if (ufoInvulnFrames == 0 || (ufoInvulnFrames % 2 == 0)) {
                val ufoSprite = if (ufoFireCooldown > 0) "<=O=>" else "<(O)>"
                putStr(ufoRow, ufoLeft, ufoSprite, theme.promptColor)
            }

            scoreSnap = ufoScore
            bestSnap = prefs.terminalUfoHighScore
            hpSnap = ufoHp
            gameOverSnap = ufoGameOver
        }

        // Draw HUD on row 0
        val hpBar = "#".repeat(hpSnap) + "-".repeat((3 - hpSnap).coerceAtLeast(0))
        val hud = String.format(Locale.US, "UFO  SCORE:%05d  BEST:%05d  HP:[%s]", scoreSnap, bestSnap, hpBar)
        putStr(0, 0, hud.take(cols), theme.accentColor)

        // Draw Game Over box if needed
        if (gameOverSnap) {
            drawGameOverBox(charGrid, colorGrid, rows, cols, scoreSnap, bestSnap, theme)
        }
        return renderGameGridToSpannable(charGrid, colorGrid, rows, cols)
    }

    private fun drawGameOverBox(
        charGrid: Array<CharArray>,
        colorGrid: Array<IntArray>,
        rows: Int,
        cols: Int,
        score: Int,
        best: Int,
        theme: TerminalTheme
    ) {
        fun putStr(r: Int, c: Int, text: String, color: Int) {
            if (r !in 0 until rows) return
            for (i in text.indices) {
                val cc = c + i
                if (cc in 0 until cols) {
                    charGrid[r][cc] = text[i]
                    colorGrid[r][cc] = color
                }
            }
        }
        val cy = (rows / 2).coerceIn(3, rows - 4)
        val boxW = 22.coerceAtMost(cols - 2)
        val cx = ((cols - boxW) / 2).coerceAtLeast(0)
        putStr(cy - 2, cx, "+--------------------+", theme.errorColor)
        putStr(cy - 1, cx, "|     GAME OVER      |", theme.errorColor)
        putStr(cy, cx, String.format(Locale.US, "|  SCORE: %05d      |", score), theme.textColor)
        putStr(cy + 1, cx, String.format(Locale.US, "|   BEST: %05d      |", best), theme.promptColor)
        putStr(cy + 2, cx, "|  [TAP TO RESTART]  |", theme.accentColor)
        putStr(cy + 3, cx, "+--------------------+", theme.errorColor)
    }

    private fun renderGameGridToSpannable(
        charGrid: Array<CharArray>,
        colorGrid: Array<IntArray>,
        rows: Int,
        cols: Int
    ): SpannableStringBuilder {
        val out = SpannableStringBuilder()
        fun appendCol(text: String, color: Int) {
            val start = out.length
            out.append(text)
            out.setSpan(ForegroundColorSpan(color), start, out.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (r in 0 until rows) {
            var curColor = colorGrid[r][0]
            val sb = StringBuilder(cols)
            for (c in 0 until cols) {
                val col = colorGrid[r][c]
                if (sb.isNotEmpty() && col != curColor) {
                    appendCol(sb.toString(), curColor)
                    sb.clear()
                }
                curColor = col
                sb.append(charGrid[r][c])
            }
            if (sb.isNotEmpty()) {
                appendCol(sb.toString(), curColor)
            }
            if (r < rows - 1) {
                out.append('\n')
            }
        }
        return out
    }

    private fun handleMuteCommand(args: List<String>, forceUnmute: Boolean = false) {
        val sub = args.firstOrNull()?.lowercase()
        when {
            forceUnmute || sub == "off" || sub == "false" || sub == "0" -> {
                prefs.terminalMuted = false
                callbacks.onAddLog(TerminalLogItem("Launcher sounds: UNMUTED (keycap, games, timer).", TerminalItemType.SUCCESS))
            }
            sub == "status" || sub == "?" -> {
                val state = if (prefs.terminalMuted) "MUTED" else "UNMUTED"
                callbacks.onAddLog(TerminalLogItem("Launcher sounds: $state", TerminalItemType.OUTPUT))
            }
            sub == "toggle" -> {
                prefs.terminalMuted = !prefs.terminalMuted
                val state = if (prefs.terminalMuted) "MUTED" else "UNMUTED"
                callbacks.onAddLog(TerminalLogItem("Launcher sounds: $state", TerminalItemType.SUCCESS))
            }
            else -> {
                prefs.terminalMuted = true
                callbacks.onAddLog(TerminalLogItem("Launcher sounds: MUTED (keycap, games, timer). Use 'unmute' or 'mute off' to restore.", TerminalItemType.SUCCESS))
            }
        }
    }

    private fun handleGamesCommand(args: List<String>) {
        when (args.firstOrNull()?.lowercase()) {
            "ufo" -> handleUfoCommand(args.drop(1))
            "dino", "trex", "runner" -> handleDinoCommand(args.drop(1))
            "bloxx", "breaker", "brick", "breakout" -> handleBloxxCommand(args.drop(1))
            "tetris", "tet", "blocks" -> handleTetrisCommand(args.drop(1))
            "stop", "quit", "exit" -> stopHackAnim()
            else -> {
                callbacks.onAddLog(TerminalLogItem("=== TERMINAL ARCADE GAMES (60 FPS) ===", TerminalItemType.BANNER))
                callbacks.onAddLog(TerminalLogItem("  ufo    : Sensor UFO Shooter (tilt to steer, tap to shoot) [Best: ${prefs.terminalUfoHighScore}]", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  dino   : Chrome Dino Runner (space/tap/flick to jump)     [Best: ${prefs.terminalDinoHighScore}]", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  bloxx  : Bloxx Breaker (tilt or drag paddle to smash)   [Best: ${prefs.terminalBloxxHighScore}]", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  tetris : Classic ASCII Tetris (arrows/tap + space drop) [Best: ${prefs.terminalTetrisHighScore}]", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("Tip: Press Back / ESC / Ctrl+C anytime to exit a game.", TerminalItemType.OUTPUT))
            }
        }
    }

    private fun handleDinoCommand(args: List<String>) {
        when (args.firstOrNull()?.lowercase()) {
            "stop", "quit", "exit" -> stopHackAnim()
            "best", "high", "score" -> callbacks.onAddLog(TerminalLogItem("Dino High Score: ${prefs.terminalDinoHighScore}", TerminalItemType.SUCCESS))
            "help", "?" -> {
                callbacks.onAddLog(TerminalLogItem("dino - Chrome-style ASCII Dino Runner:", TerminalItemType.SUCCESS))
                callbacks.onAddLog(TerminalLogItem("  dino         : Start Dino runner", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  dino best    : Show high score", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  Controls     : Tap screen or flick phone upward to jump", TerminalItemType.OUTPUT))
            }
            else -> startHackAnim("dino")
        }
    }

    private fun buildDinoSpannable(rawCols: Int, rawRows: Int): SpannableStringBuilder {
        val theme = TerminalTheme.resolve(prefs)
        val cols = rawCols.coerceIn(24, 96)
        val rows = rawRows.coerceIn(12, 72)
        val charGrid = Array(rows) { CharArray(cols) { ' ' } }
        val colorGrid = Array(rows) { IntArray(cols) { theme.textColor } }

        fun putStr(r: Int, c: Int, text: String, color: Int) {
            if (r !in 0 until rows) return
            for (i in text.indices) {
                val cc = c + i
                if (cc in 0 until cols) {
                    charGrid[r][cc] = text[i]
                    colorGrid[r][cc] = color
                }
            }
        }

        val groundRow = rows - 2
        val dinoCol = 5
        val scoreSnap: Int
        val bestSnap: Int
        val gameOverSnap: Boolean
        val dinoYSnap: Float

        synchronized(dinoLock) {
            dinoLastCols = cols
            dinoLastRows = rows

            if (!dinoGameOver) {
                // Gyroscope upward flick jump
                if (dinoY <= 0.05f && kotlin.math.abs(fluidGyroX) > 2.4f) {
                    dinoVy = 1.05f
                    playTerminalSfx("jump")
                }

                // Jump physics
                dinoY += dinoVy
                dinoVy -= 0.085f
                if (dinoY <= 0f) {
                    dinoY = 0f
                    dinoVy = 0f
                }

                // Score & speed progression
                if (hackAnimFrame % 3 == 0) {
                    dinoScore++
                    if (dinoScore > prefs.terminalDinoHighScore) {
                        prefs.terminalDinoHighScore = dinoScore
                    }
                }
                val runSpeed = (0.28f + (dinoScore / 700f)).coerceAtMost(0.62f)

                // Spawn cacti / pterodactyls
                dinoSpawnDist -= runSpeed
                if (dinoSpawnDist <= 0f) {
                    val spawnBird = dinoScore >= 120 && ufoRand.nextInt(100) < 28
                    if (spawnBird) {
                        val yOff = if (ufoRand.nextBoolean()) 2 else 3
                        dinoObstacles.add(DinoObstacle(cols.toFloat(), 3, 1, true, yOff))
                    } else {
                        val w = if (ufoRand.nextInt(100) < 35) 2 else 1
                        val h = if (ufoRand.nextInt(100) < 40) 2 else 1
                        dinoObstacles.add(DinoObstacle(cols.toFloat(), w, h, false, 0))
                    }
                    dinoSpawnDist = (16 + ufoRand.nextInt(16)).toFloat()
                }

                // Move obstacles & check collision
                val it = dinoObstacles.iterator()
                val dBottom = dinoY
                val dTop = dinoY + 2.4f
                while (it.hasNext()) {
                    val obs = it.next()
                    obs.x -= runSpeed
                    if (obs.x + obs.width < 0f) {
                        it.remove()
                        continue
                    }
                    val obsLeft = obs.x
                    val obsRight = obs.x + obs.width - 0.3f
                    val dinoLeft = dinoCol + 0.5f
                    val dinoRight = dinoCol + 3.2f
                    if (obsLeft <= dinoRight && obsRight >= dinoLeft) {
                        val obsBottom = obs.yOffset.toFloat()
                        val obsTop = obs.yOffset + obs.height - 0.2f
                        if (obsBottom <= dTop && obsTop >= dBottom) {
                            dinoGameOver = true
                            playTerminalSfx("gameover")
                        }
                    }
                }
            }

            scoreSnap = dinoScore
            bestSnap = prefs.terminalDinoHighScore
            gameOverSnap = dinoGameOver
            dinoYSnap = dinoY

            // Draw clouds
            val cloudRow1 = (rows / 4).coerceIn(2, groundRow - 4)
            val c1 = ((cols - ((hackAnimFrame / 4) % (cols + 12))) + cols + 12) % (cols + 12) - 6
            putStr(cloudRow1, c1, "~~~~", theme.secondaryColor)
            val c2 = ((cols - ((hackAnimFrame / 6 + cols / 2) % (cols + 12))) + cols + 12) % (cols + 12) - 6
            putStr(cloudRow1 + 2, c2, "~~~", theme.secondaryColor)

            // Draw scrolling ground
            val groundOffset = (hackAnimFrame / 2) % 4
            for (c in 0 until cols) {
                charGrid[groundRow][c] = '='
                colorGrid[groundRow][c] = theme.secondaryColor
                if (groundRow + 1 < rows) {
                    val gch = when ((c + groundOffset) % 7) {
                        0 -> '.'
                        3 -> ','
                        5 -> '-'
                        else -> ' '
                    }
                    charGrid[groundRow + 1][c] = gch
                    colorGrid[groundRow + 1][c] = theme.secondaryColor
                }
            }

            // Draw obstacles
            for (obs in dinoObstacles) {
                val ox = obs.x.toInt()
                if (obs.isBird) {
                    val br = groundRow - 1 - obs.yOffset
                    val bird = if ((hackAnimFrame / 5) % 2 == 0) "<^>" else "<v>"
                    putStr(br, ox, bird, theme.accentColor)
                } else {
                    for (hh in 0 until obs.height) {
                        val cr = groundRow - 1 - hh
                        val cStr = if (obs.width >= 2) "##" else "#"
                        putStr(cr, ox, cStr, theme.errorColor)
                    }
                }
            }
        }

        // Draw Dino sprite
        val baseRow = groundRow - 1 - dinoYSnap.toInt()
        val legSprite = when {
            dinoYSnap > 0.2f -> "/||\\"
            (hackAnimFrame / 4) % 2 == 0 -> "/\\ \\"
            else -> "| /\\"
        }
        val dCol = if (gameOverSnap) theme.errorColor else theme.promptColor
        putStr(baseRow - 2, dinoCol + 1, "__", dCol)
        putStr(baseRow - 1, dinoCol, "/oo|", dCol)
        putStr(baseRow, dinoCol, legSprite, dCol)

        // HUD
        val hud = String.format(Locale.US, "DINO  SCORE:%05d  BEST:%05d  [TAP/FLICK: JUMP]", scoreSnap, bestSnap)
        putStr(0, 0, hud.take(cols), theme.accentColor)

        if (gameOverSnap) {
            drawGameOverBox(charGrid, colorGrid, rows, cols, scoreSnap, bestSnap, theme)
        }
        return renderGameGridToSpannable(charGrid, colorGrid, rows, cols)
    }

    private fun handleBloxxCommand(args: List<String>) {
        when (args.firstOrNull()?.lowercase()) {
            "stop", "quit", "exit" -> stopHackAnim()
            "best", "high", "score" -> callbacks.onAddLog(TerminalLogItem("Bloxx Breaker High Score: ${prefs.terminalBloxxHighScore}", TerminalItemType.SUCCESS))
            "help", "?" -> {
                callbacks.onAddLog(TerminalLogItem("bloxx - ASCII Brick Breaker:", TerminalItemType.SUCCESS))
                callbacks.onAddLog(TerminalLogItem("  bloxx        : Start Bloxx Breaker", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  bloxx best   : Show high score", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  Controls     : Tilt phone or drag to move paddle, tap to launch", TerminalItemType.OUTPUT))
            }
            else -> startHackAnim("bloxx")
        }
    }

    private fun buildBloxxSpannable(rawCols: Int, rawRows: Int): SpannableStringBuilder {
        val theme = TerminalTheme.resolve(prefs)
        val cols = rawCols.coerceIn(24, 96)
        val rows = rawRows.coerceIn(14, 72)
        val charGrid = Array(rows) { CharArray(cols) { ' ' } }
        val colorGrid = Array(rows) { IntArray(cols) { theme.textColor } }

        fun putStr(r: Int, c: Int, text: String, color: Int) {
            if (r !in 0 until rows) return
            for (i in text.indices) {
                val cc = c + i
                if (cc in 0 until cols) {
                    charGrid[r][cc] = text[i]
                    colorGrid[r][cc] = color
                }
            }
        }

        val paddleW = 8.coerceAtMost(cols - 4)
        val paddleRow = rows - 2
        val scoreSnap: Int
        val bestSnap: Int
        val livesSnap: Int
        val levelSnap: Int
        val gameOverSnap: Boolean

        synchronized(bloxxLock) {
            bloxxLastCols = cols
            bloxxLastRows = rows

            if (!bloxxGameOver) {
                // Accelerometer steering
                val deadX = if (kotlin.math.abs(fluidAccelX) < 0.25f) 0f else fluidAccelX
                bloxxPaddleX = (bloxxPaddleX - (deadX / 9.81f) * 0.065f).coerceIn(0.05f, 0.95f)

                val paddleLeft = ((bloxxPaddleX * (cols - paddleW)).toInt()).coerceIn(0, cols - paddleW)

                if (bloxxBallStuck) {
                    bloxxBallX = (paddleLeft + paddleW / 2f)
                    bloxxBallY = (paddleRow - 1).toFloat()
                    if (kotlin.math.abs(fluidGyroX) > 2.2f || kotlin.math.abs(fluidGyroZ) > 2.2f) {
                        bloxxBallStuck = false
                    }
                } else {
                    bloxxBallX += bloxxBallVx
                    bloxxBallY += bloxxBallVy

                    // Wall bounces
                    if (bloxxBallX <= 0.2f) {
                        bloxxBallX = 0.2f
                        bloxxBallVx = kotlin.math.abs(bloxxBallVx)
                    } else if (bloxxBallX >= cols - 1.2f) {
                        bloxxBallX = cols - 1.2f
                        bloxxBallVx = -kotlin.math.abs(bloxxBallVx)
                    }
                    if (bloxxBallY <= 1.2f) {
                        bloxxBallY = 1.2f
                        bloxxBallVy = kotlin.math.abs(bloxxBallVy)
                    }

                    // Paddle bounce
                    val bx = bloxxBallX.toInt()
                    val by = bloxxBallY.toInt()
                    if (bloxxBallVy > 0f && by >= paddleRow - 1 && by <= paddleRow && bx in (paddleLeft - 1)..(paddleLeft + paddleW)) {
                        val hitRel = ((bloxxBallX - (paddleLeft + paddleW / 2f)) / (paddleW / 2f)).coerceIn(-1f, 1f)
                        val speed = kotlin.math.hypot(bloxxBallVx.toDouble(), bloxxBallVy.toDouble()).toFloat().coerceIn(0.38f, 0.72f)
                        bloxxBallVx = (hitRel * speed * 0.85f).let { if (kotlin.math.abs(it) < 0.14f) (if (it >= 0f) 0.14f else -0.14f) else it }
                        bloxxBallVy = -kotlin.math.sqrt((speed * speed - bloxxBallVx * bloxxBallVx).coerceAtLeast(0.08f))
                        bloxxBallY = (paddleRow - 1).toFloat()
                        playTerminalSfx("bounce")
                    }

                    // Brick collisions
                    val bIt = bloxxBricks.iterator()
                    while (bIt.hasNext()) {
                        val brick = bIt.next()
                        if (bx in (brick.col - 1)..(brick.col + brick.width) && kotlin.math.abs(bloxxBallY - brick.row) <= 0.85f) {
                            brick.hp--
                            bloxxBallVy = -bloxxBallVy
                            if (brick.hp <= 0) {
                                bIt.remove()
                                bloxxScore += 15 * brick.maxHp
                                if (bloxxScore > prefs.terminalBloxxHighScore) {
                                    prefs.terminalBloxxHighScore = bloxxScore
                                }
                                playTerminalSfx("hit")
                            } else {
                                playTerminalSfx("bounce")
                            }
                            break
                        }
                    }

                    // Level clear check
                    if (bloxxBricks.isEmpty()) {
                        bloxxLevel++
                        bloxxScore += 100
                        if (bloxxScore > prefs.terminalBloxxHighScore) {
                            prefs.terminalBloxxHighScore = bloxxScore
                        }
                        playTerminalSfx("clear")
                        resetBloxxGame(cols, rows, keepScore = true)
                    }

                    // Missed ball
                    if (bloxxBallY >= rows.toFloat()) {
                        bloxxLives--
                        if (bloxxLives <= 0) {
                            bloxxLives = 0
                            bloxxGameOver = true
                            playTerminalSfx("gameover")
                        } else {
                            playTerminalSfx("damage")
                            bloxxBallStuck = true
                            bloxxBallX = (paddleLeft + paddleW / 2f)
                            bloxxBallY = (paddleRow - 1).toFloat()
                        }
                    }
                }
            }

            // Draw bricks
            for (brick in bloxxBricks) {
                val sprite = if (brick.hp >= 2) "[##]" else "[==]"
                val col = when {
                    brick.hp >= 2 -> theme.errorColor
                    brick.row % 2 == 0 -> theme.accentColor
                    else -> theme.promptColor
                }
                putStr(brick.row, brick.col, sprite, col)
            }

            // Draw paddle
            val paddleLeft = ((bloxxPaddleX * (cols - paddleW)).toInt()).coerceIn(0, cols - paddleW)
            val paddleSprite = "[" + "=".repeat((paddleW - 2).coerceAtLeast(1)) + "]"
            putStr(paddleRow, paddleLeft, paddleSprite, theme.promptColor)

            // Draw ball
            val br = bloxxBallY.toInt().coerceIn(1, rows - 1)
            val bc = bloxxBallX.toInt().coerceIn(0, cols - 1)
            charGrid[br][bc] = 'O'
            colorGrid[br][bc] = theme.textColor

            scoreSnap = bloxxScore
            bestSnap = prefs.terminalBloxxHighScore
            livesSnap = bloxxLives
            levelSnap = bloxxLevel
            gameOverSnap = bloxxGameOver
        }

        val livesBar = "#".repeat(livesSnap) + "-".repeat((3 - livesSnap).coerceAtLeast(0))
        val hud = String.format(Locale.US, "BLOXX L%d  SCORE:%05d  BEST:%05d  [%s]", levelSnap, scoreSnap, bestSnap, livesBar)
        putStr(0, 0, hud.take(cols), theme.accentColor)

        if (gameOverSnap) {
            drawGameOverBox(charGrid, colorGrid, rows, cols, scoreSnap, bestSnap, theme)
        }
        return renderGameGridToSpannable(charGrid, colorGrid, rows, cols)
    }

    private fun handleTetrisCommand(args: List<String>) {
        when (args.firstOrNull()?.lowercase()) {
            "stop", "quit", "exit" -> stopHackAnim()
            "best", "high", "score" -> callbacks.onAddLog(TerminalLogItem("Tetris High Score: ${prefs.terminalTetrisHighScore}", TerminalItemType.SUCCESS))
            "help", "?" -> {
                callbacks.onAddLog(TerminalLogItem("tetris - Classic ASCII Tetris:", TerminalItemType.SUCCESS))
                callbacks.onAddLog(TerminalLogItem("  tetris       : Start Tetris", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  tetris best  : Show high score", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  Touch        : Tap left/right to move, center to rotate, bottom to drop", TerminalItemType.OUTPUT))
                callbacks.onAddLog(TerminalLogItem("  Keyboard     : ◀ ▶ move, ▲ rotate, ▼ soft drop, SPACE hard drop", TerminalItemType.OUTPUT))
            }
            else -> startHackAnim("tetris")
        }
    }

    private fun buildTetrisSpannable(rawCols: Int, rawRows: Int): SpannableStringBuilder {
        val theme = TerminalTheme.resolve(prefs)
        val cols = rawCols.coerceIn(24, 96)
        val rows = rawRows.coerceIn(16, 72)
        val charGrid = Array(rows) { CharArray(cols) { ' ' } }
        val colorGrid = Array(rows) { IntArray(cols) { theme.textColor } }

        fun putStr(r: Int, c: Int, text: String, color: Int) {
            if (r !in 0 until rows) return
            for (i in text.indices) {
                val cc = c + i
                if (cc in 0 until cols) {
                    charGrid[r][cc] = text[i]
                    colorGrid[r][cc] = color
                }
            }
        }

        fun pieceColor(id: Int): Int = when (id) {
            1 -> theme.accentColor
            2 -> theme.promptColor
            3 -> theme.textColor
            4 -> theme.promptColor
            5 -> theme.errorColor
            6 -> theme.accentColor
            else -> theme.errorColor
        }

        val scoreSnap: Int
        val bestSnap: Int
        val linesSnap: Int
        val levelSnap: Int
        val nextSnap: Int
        val gameOverSnap: Boolean
        val boardH: Int
        val cellW = when {
            cols >= 34 -> 3
            cols >= 24 -> 2
            else -> 1
        }
        val boardPixelW = tetrisBoardW * cellW + 2
        val showSidePanel = cols >= boardPixelW + 12
        val boardStartCol = if (showSidePanel) ((cols - (boardPixelW + 11)) / 2).coerceAtLeast(0) else ((cols - boardPixelW) / 2).coerceAtLeast(0)
        val blockSprite = when (cellW) {
            3 -> "[#]"
            2 -> "[]"
            else -> "#"
        }
        val emptySprite = when (cellW) {
            3 -> " . "
            2 -> " ."
            else -> "."
        }
        val ghostSprite = when (cellW) {
            3 -> ":::"
            2 -> "::"
            else -> ":"
        }

        synchronized(tetrisLock) {
            tetrisLastCols = cols
            tetrisLastRows = rows
            val targetH = (rows - 3).coerceIn(14, 48)
            if (targetH != tetrisBoardH) {
                val newBoard = Array(targetH) { IntArray(tetrisBoardW) }
                val copyRows = minOf(targetH, tetrisBoardH)
                for (i in 0 until copyRows) {
                    newBoard[targetH - 1 - i] = tetrisBoard[tetrisBoardH - 1 - i].copyOf()
                }
                tetrisPy = (tetrisPy + (targetH - tetrisBoardH)).coerceAtLeast(0)
                tetrisBoard = newBoard
                tetrisBoardH = targetH
            }
            boardH = tetrisBoardH

            if (!tetrisGameOver) {
                // Sensor controls: tilt left/right to move, wrist flick to rotate
                if (tetrisSensorMoveCooldown > 0) tetrisSensorMoveCooldown--
                if (tetrisSensorRotCooldown > 0) tetrisSensorRotCooldown--
                if (tetrisSensorMoveCooldown == 0) {
                    if (fluidAccelX > 2.3f && tetrisCanPlaceLocked(tetrisPieceId, tetrisRot, tetrisPx - 1, tetrisPy)) {
                        tetrisPx--
                        tetrisSensorMoveCooldown = 8
                    } else if (fluidAccelX < -2.3f && tetrisCanPlaceLocked(tetrisPieceId, tetrisRot, tetrisPx + 1, tetrisPy)) {
                        tetrisPx++
                        tetrisSensorMoveCooldown = 8
                    }
                }
                if (tetrisSensorRotCooldown == 0 && (kotlin.math.abs(fluidGyroZ) > 2.3f || kotlin.math.abs(fluidGyroX) > 2.3f)) {
                    tetrisRotateLocked()
                    tetrisSensorRotCooldown = 16
                }

                tetrisDropTick++
                val dropEvery = (28 - (tetrisLevel - 1) * 3).coerceIn(5, 28)
                if (tetrisDropTick >= dropEvery) {
                    tetrisDropTick = 0
                    if (tetrisCanPlaceLocked(tetrisPieceId, tetrisRot, tetrisPx, tetrisPy + 1)) {
                        tetrisPy++
                    } else {
                        tetrisLockAndClearLocked()
                    }
                }
            }

            // Ghost piece Y
            var ghostY = tetrisPy
            while (tetrisCanPlaceLocked(tetrisPieceId, tetrisRot, tetrisPx, ghostY + 1)) {
                ghostY++
            }

            // Draw top/bottom board borders
            val topRow = 1
            val bottomRow = (topRow + boardH + 1).coerceAtMost(rows - 1)
            putStr(topRow, boardStartCol, "+" + "-".repeat(tetrisBoardW * cellW) + "+", theme.secondaryColor)
            putStr(bottomRow, boardStartCol, "+" + "-".repeat(tetrisBoardW * cellW) + "+", theme.secondaryColor)

            // Draw board cells
            for (y in 0 until boardH) {
                val r = topRow + 1 + y
                if (r >= bottomRow) break
                putStr(r, boardStartCol, "|", theme.secondaryColor)
                putStr(r, boardStartCol + 1 + tetrisBoardW * cellW, "|", theme.secondaryColor)
                for (x in 0 until tetrisBoardW) {
                    val v = tetrisBoard[y][x]
                    val cc = boardStartCol + 1 + x * cellW
                    if (v != 0) {
                        putStr(r, cc, blockSprite, pieceColor(v))
                    } else {
                        putStr(r, cc, emptySprite, theme.secondaryColor)
                    }
                }
            }

            // Draw ghost piece
            if (!tetrisGameOver && ghostY > tetrisPy) {
                val gCells = tetrominoes[(tetrisPieceId - 1).coerceIn(0, 6)][tetrisRot and 3]
                for (i in 0 until 4) {
                    val gx = tetrisPx + gCells[i * 2]
                    val gy = ghostY + gCells[i * 2 + 1]
                    val r = topRow + 1 + gy
                    if (gy in 0 until boardH && gx in 0 until tetrisBoardW && r < bottomRow) {
                        putStr(r, boardStartCol + 1 + gx * cellW, ghostSprite, theme.secondaryColor)
                    }
                }
            }

            // Draw active piece
            if (!tetrisGameOver) {
                val aCells = tetrominoes[(tetrisPieceId - 1).coerceIn(0, 6)][tetrisRot and 3]
                for (i in 0 until 4) {
                    val ax = tetrisPx + aCells[i * 2]
                    val ay = tetrisPy + aCells[i * 2 + 1]
                    val r = topRow + 1 + ay
                    if (ay in 0 until boardH && ax in 0 until tetrisBoardW && r < bottomRow) {
                        putStr(r, boardStartCol + 1 + ax * cellW, blockSprite, pieceColor(tetrisPieceId))
                    }
                }
            }

            scoreSnap = tetrisScore
            bestSnap = prefs.terminalTetrisHighScore
            linesSnap = tetrisLines
            levelSnap = tetrisLevel
            nextSnap = tetrisNextId
            gameOverSnap = tetrisGameOver
        }

        // HUD on row 0
        val hud = String.format(Locale.US, "TETRIS L%d  SCORE:%05d  BEST:%05d  LN:%d", levelSnap, scoreSnap, bestSnap, linesSnap)
        putStr(0, 0, hud.take(cols), theme.accentColor)

        // Side preview panel if space allows
        if (showSidePanel) {
            val sx = boardStartCol + boardPixelW + 2
            putStr(2, sx, "NEXT:", theme.secondaryColor)
            val nCells = tetrominoes[(nextSnap - 1).coerceIn(0, 6)][0]
            for (i in 0 until 4) {
                val nx = nCells[i * 2]
                val ny = nCells[i * 2 + 1]
                putStr(4 + ny, sx + nx * 2, "[]", pieceColor(nextSnap))
            }
            putStr(9, sx, "SCORE", theme.secondaryColor)
            putStr(10, sx, "$scoreSnap", theme.promptColor)
            putStr(12, sx, "LINES", theme.secondaryColor)
            putStr(13, sx, "$linesSnap", theme.textColor)
            putStr(15, sx, "LEVEL", theme.secondaryColor)
            putStr(16, sx, "$levelSnap", theme.accentColor)
        }

        if (gameOverSnap) {
            drawGameOverBox(charGrid, colorGrid, rows, cols, scoreSnap, bestSnap, theme)
        }
        return renderGameGridToSpannable(charGrid, colorGrid, rows, cols)
    }

    private fun buildHackAnimItems(): List<TerminalLogItem> {
        val result = mutableListOf<TerminalLogItem>()
        val theme = TerminalTheme.resolve(prefs)
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val nowStr = timeFmt.format(Date())

        fun spanLine(vararg parts: Pair<String, Int>): SpannableStringBuilder {
            val ssb = SpannableStringBuilder()
            for ((txt, col) in parts) {
                val start = ssb.length
                ssb.append(txt)
                ssb.setSpan(ForegroundColorSpan(col), start, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            return ssb
        }

        val sparks = charArrayOf('▁', '▂', '▃', '▄', '▅', '▆', '▇', '█')
        fun buildSparkGraph(seed: Int, len: Int = 18): SpannableStringBuilder {
            val ssb = SpannableStringBuilder()
            val r = java.util.Random(seed.toLong() * 97L)
            for (i in 0 until len) {
                val idx = ((kotlin.math.sin((hackAnimFrame + i) * 0.45) + 1.0) * 3.2 + r.nextInt(2)).toInt().coerceIn(0, 7)
                val col = when {
                    idx >= 6 -> theme.errorColor
                    idx >= 4 -> theme.pathColor
                    else -> theme.promptColor
                }
                val start = ssb.length
                ssb.append(sparks[idx])
                ssb.setSpan(ForegroundColorSpan(col), start, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            return ssb
        }

        if (hackAnimMode == "matrix") {
            val glyphs = "01アイウエオカキクケコサシスセソタチツテトナニヌネノ0123456789ABCDEF"
            val rows = 13
            val cols = 28
            val rand = java.util.Random(hackAnimFrame.toLong() * 31L)
            for (c in 0 until cols) {
                matrixDrops[c] = (matrixDrops[c] + 1 + (c % 2)) % (rows + 6)
            }
            result.add(TerminalLogItem(spanLine("[$nowStr] " to theme.secondaryColor, "cmatrix -b -u 4" to theme.accentColor, "  [ESC to exit]" to theme.secondaryColor)))
            for (r in 0 until rows) {
                val ssb = SpannableStringBuilder()
                for (c in 0 until cols) {
                    val head = matrixDrops[c]
                    val dist = head - r
                    val start = ssb.length
                    if (dist in 0..5) {
                        ssb.append(glyphs[rand.nextInt(glyphs.length)])
                        val col = when (dist) {
                            0 -> Color.WHITE
                            1, 2 -> theme.promptColor
                            else -> theme.secondaryColor
                        }
                        ssb.setSpan(ForegroundColorSpan(col), start, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    } else {
                        ssb.append(' ')
                    }
                }
                result.add(TerminalLogItem(ssb))
            }
            return result
        }

        if (hackAnimMode == "brute") {
            val hashChars = "abcdef0123456789"
            val spinners = arrayOf("|", "/", "-", "\\")
            val sp = spinners[hackAnimFrame % spinners.size]
            val rand = java.util.Random(hackAnimFrame.toLong() * 17L)
            val pct = ((hackAnimFrame * 3) % 101).coerceIn(0, 100)
            val khs = (398 + (hackAnimFrame % 37)).toString() + "." + (hackAnimFrame % 9)
            val curHash = (0 until 22).map { hashChars[rand.nextInt(hashChars.length)] }.joinToString("")
            result.add(TerminalLogItem(spanLine("hashcat " to theme.accentColor, "-m 1800 -a 0 /etc/shadow " to theme.textColor, sp to theme.promptColor)))
            result.add(TerminalLogItem(spanLine("Session..: " to theme.secondaryColor, "hashcat-audit" to theme.pathColor, "  Mode: " to theme.secondaryColor, "sha512crypt" to theme.commandColor)))
            result.add(TerminalLogItem(spanLine("Target...: " to theme.secondaryColor, "\$6\$9kL2xP...$curHash" to theme.textColor)))
            val graphLine = SpannableStringBuilder().apply {
                append(spanLine("Speed.#1.: " to theme.secondaryColor, "${khs} kH/s " to theme.promptColor))
                append(buildSparkGraph(hackAnimFrame, 12))
            }
            result.add(TerminalLogItem(graphLine))
            result.add(TerminalLogItem(spanLine("Progress.: " to theme.secondaryColor, "[${renderHackerProgressBar(pct, 16)}] " to theme.promptColor, "$pct%" to theme.accentColor)))
            if (pct >= 92) {
                result.add(TerminalLogItem(spanLine("[+] " to theme.promptColor, "\$6\$9kL2xP..:" to theme.textColor, "recovered (ops_k8s_2026!)" to theme.errorColor)))
            }
            result.add(TerminalLogItem(spanLine("[s]tatus [q]uit " to theme.secondaryColor, "(ESC to stop)" to theme.pathColor)))
            return result
        }

        fun buildFluidRows(): List<TerminalLogItem> {
            val cols = 28
            val rowsCount = 11
            val (waveY, waveV, gravityUnit) = stepAndSnapshotFluid(cols, rowsCount)
            val (ux, uy) = gravityUnit
            val halfW = (cols - 1) * 0.5f * 0.55f
            val halfH = (rowsCount - 1) * 0.5f
            val scale = kotlin.math.max(halfW, halfH).coerceAtLeast(1f)
            val rows = mutableListOf<TerminalLogItem>()

            val accXStr = String.format(java.util.Locale.US, "%+.1f", fluidAccelX)
            val accYStr = String.format(java.util.Locale.US, "%+.1f", fluidAccelY)
            val gyroZStr = String.format(java.util.Locale.US, "%+.1f", fluidGyroZ)
            rows.add(
                TerminalLogItem(
                    spanLine(
                        "[$nowStr] " to theme.secondaryColor,
                        "FLUID_ASCII " to theme.promptColor,
                        "ACC($accXStr,$accYStr) GYRO($gyroZStr)" to theme.accentColor
                    )
                )
            )
            rows.add(TerminalLogItem(spanLine("+${"-".repeat(cols)}+" to theme.secondaryColor)))

            for (r in (rowsCount - 1) downTo 0) {
                val segments = mutableListOf<Pair<String, Int>>()
                segments.add("|" to theme.secondaryColor)
                var curColor = theme.textColor
                val sb = StringBuilder()

                val ny = (r - (rowsCount - 1) * 0.5f) / scale
                for (c in 0 until cols) {
                    val nx = ((c - (cols - 1) * 0.5f) * 0.55f) / scale
                    val baseDepth = (-(nx * ux + ny * uy) - 0.04f) * scale
                    val tNorm = ((nx * uy - ny * ux) + 1.0f) * 0.5f
                    val wIdx = (tNorm * (cols - 1)).toInt().coerceIn(0, cols - 1)
                    val diff = baseDepth + waveY[wIdx]
                    val vel = kotlin.math.abs(waveV[wIdx])
                    val (ch, col) = pickFluidAsciiChar(diff, vel, r, c, hackAnimFrame, theme)
                    if (sb.isNotEmpty() && col != curColor) {
                        segments.add(sb.toString() to curColor)
                        sb.clear()
                    }
                    curColor = col
                    sb.append(ch)
                }
                if (sb.isNotEmpty()) {
                    segments.add(sb.toString() to curColor)
                }
                segments.add("|" to theme.secondaryColor)
                rows.add(TerminalLogItem(spanLine(*segments.toTypedArray())))
            }

            rows.add(TerminalLogItem(spanLine("+${"-".repeat(cols)}+" to theme.secondaryColor)))
            return rows
        }

        if (hackAnimMode == "fluid") {
            result.addAll(buildFluidRows())
            result.add(TerminalLogItem(spanLine("[tilt/shake phone] " to theme.secondaryColor, "(ESC to stop)" to theme.pathColor)))
            return result
        }

        // Realistic multi-phase Linux / Pentest / Network Recon with live CLI graphs & topology figure
        val phase = (hackAnimFrame / 45) % 4
        val subFrame = hackAnimFrame % 45
        val hostIdx = (hackAnimFrame / 45) % realisticHosts.size
        val host = realisticHosts[hostIdx]
        val hexRand = java.util.Random(hackAnimFrame.toLong() * 43L)
        val hexChars = "0123456789abcdef"
        fun randHex(n: Int): String = (0 until n).map { hexChars[hexRand.nextInt(16)] }.joinToString("")
        val footer = if (isHackAnimScreensaver) "[screensaver • touch/notify to wake]" else "[ESC or ^C to stop]"

        // Animated CLI Network Topology Figure + Live Sparkline Graph (always visible at top)
        val pulseFrames = arrayOf("●───", "─●──", "──●─", "───●")
        val pulse = pulseFrames[hackAnimFrame % pulseFrames.size]
        val rttMs = 11 + (hackAnimFrame % 9)
        val rxMbps = "${(2 + (hackAnimFrame % 6))}.${(hackAnimFrame * 3) % 10}"
        val txMbps = "${(1 + (hackAnimFrame % 3))}.${(hackAnimFrame * 7) % 10}"

        result.add(TerminalLogItem(spanLine(
            "[wlan0]" to theme.promptColor,
            " $pulse▶ " to theme.accentColor,
            "[tun0]" to theme.pathColor,
            " $pulse▶ " to theme.accentColor,
            "[${host.first}]" to theme.commandColor
        )))
        val netGraphLine = SpannableStringBuilder().apply {
            append(spanLine("IO rx:" to theme.secondaryColor, "${rxMbps}M " to theme.promptColor, "tx:" to theme.secondaryColor, "${txMbps}M " to theme.pathColor))
            append(buildSparkGraph(hackAnimFrame, 14))
            append(spanLine(" ${rttMs}ms" to theme.accentColor))
        }
        result.add(TerminalLogItem(netGraphLine))

        when (phase) {
            0 -> {
                val pct = ((subFrame * 100) / 44).coerceIn(0, 100)
                result.add(TerminalLogItem(spanLine("[$nowStr] " to theme.secondaryColor, "nmap -sS -sV -T4 " to theme.accentColor, host.first to theme.commandColor)))
                result.add(TerminalLogItem(spanLine("Host: " to theme.secondaryColor, host.second to theme.textColor, " (${host.third})" to theme.pathColor)))
                result.add(TerminalLogItem(spanLine("Scan: " to theme.secondaryColor, "[${renderHackerProgressBar(pct, 16)}] " to theme.promptColor, "$pct%" to theme.accentColor)))
                result.add(TerminalLogItem(spanLine("PORT     STATE    SERVICE   VERSION" to theme.secondaryColor)))
                val visiblePorts = (subFrame / 6 + 2).coerceAtMost(realisticPorts.size)
                for (i in 0 until visiblePorts) {
                    val line = realisticPorts[i]
                    val stateColor = if (line.contains("open")) theme.promptColor else theme.errorColor
                    val portPart = line.substring(0, 9)
                    val statePart = line.substring(9, 18)
                    val restPart = line.substring(18)
                    result.add(TerminalLogItem(spanLine(portPart to theme.accentColor, statePart to stateColor, restPart to theme.textColor)))
                }
            }
            1 -> {
                val seqBase = 1024 + hackAnimFrame * 144
                val srcPort = 49152 + (hackAnimFrame * 17) % 10000
                result.add(TerminalLogItem(spanLine("[$nowStr] " to theme.secondaryColor, "tcpdump -i wlan0 -nn -X " to theme.accentColor, "host ${host.first}" to theme.commandColor)))
                result.add(TerminalLogItem(spanLine("IP 192.168.0.102.$srcPort" to theme.promptColor, " > " to theme.secondaryColor, "${host.first}.443" to theme.pathColor, " seq $seqBase" to theme.textColor)))
                for (row in 0 until 4) {
                    val off = "0x%04x: ".format(row * 16)
                    val hexCols = (0 until 4).joinToString(" ") { randHex(4) }
                    val ascii = (0 until 10).map {
                        val ch = 33 + hexRand.nextInt(90)
                        if (ch in 48..122) ch.toChar() else '.'
                    }.joinToString("")
                    result.add(TerminalLogItem(spanLine("  $off" to theme.secondaryColor, hexCols to theme.textColor, "  |$ascii|" to theme.pathColor)))
                }
                val cpuPct = 35 + ((hackAnimFrame * 7) % 52)
                val memPct = 48 + ((hackAnimFrame * 3) % 24)
                result.add(TerminalLogItem(spanLine(
                    "CPU " to theme.secondaryColor, "█".repeat(cpuPct / 15) + "░".repeat(6 - cpuPct / 15) to theme.promptColor, " $cpuPct%  " to theme.accentColor,
                    "MEM " to theme.secondaryColor, "█".repeat(memPct / 15) + "░".repeat(6 - memPct / 15) to theme.pathColor, " $memPct%" to theme.commandColor
                )))
            }
            2 -> {
                result.add(TerminalLogItem(spanLine("[$nowStr] " to theme.secondaryColor, "journalctl -f -u sshd -u kernel" to theme.accentColor)))
                val logOffset = (hackAnimFrame / 4) % realisticJournalEvents.size
                for (i in 0 until 5) {
                    val ev = realisticJournalEvents[(logOffset + i) % realisticJournalEvents.size]
                    val msgCol = when (ev.second) {
                        TerminalItemType.SUCCESS -> theme.promptColor
                        TerminalItemType.ERROR -> theme.errorColor
                        TerminalItemType.BANNER -> theme.accentColor
                        else -> theme.textColor
                    }
                    result.add(TerminalLogItem(spanLine("$nowStr " to theme.secondaryColor, ev.first to msgCol)))
                }
            }
            else -> {
                result.addAll(buildFluidRows())
            }
        }

        result.add(TerminalLogItem(spanLine(footer to theme.secondaryColor)))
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
    @Volatile private var cachedKeycapTargets: Map<String, KeycapTarget>? = null

    private data class KeycapTarget(
        val label: String,
        val appPackage: String,
        val activityClassName: String?,
        val userString: String
    )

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

    private fun loadKeycapTargets(): MutableMap<String, KeycapTarget> {
        cachedKeycapTargets?.let { return it.toMutableMap() }
        val raw = prefs.terminalKeycapTargets
        val parsed = if (raw.isBlank()) {
            emptyMap()
        } else {
            try {
                val json = JSONObject(raw)
                val map = mutableMapOf<String, KeycapTarget>()
                val keys = json.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val obj = json.optJSONObject(k) ?: continue
                    val pkg = obj.optString("pkg", "")
                    if (pkg.isBlank()) continue
                    map[k.lowercase()] = KeycapTarget(
                        label = obj.optString("label", pkg),
                        appPackage = pkg,
                        activityClassName = obj.optString("cls", "").ifBlank { null },
                        userString = obj.optString("user", "")
                    )
                }
                map
            } catch (e: Exception) {
                emptyMap()
            }
        }
        cachedKeycapTargets = parsed
        return parsed.toMutableMap()
    }

    private fun saveKeycapTargets(map: Map<String, KeycapTarget>) {
        cachedKeycapTargets = map.toMap()
        val json = JSONObject()
        for ((k, target) in map) {
            val obj = JSONObject().apply {
                put("label", target.label)
                put("pkg", target.appPackage)
                put("cls", target.activityClassName ?: "")
                put("user", target.userString)
            }
            json.put(k, obj)
        }
        prefs.terminalKeycapTargets = json.toString()
    }

    private fun saveKeycapTarget(key: String, app: AppModel.App) {
        val targets = loadKeycapTargets()
        targets[key.lowercase()] = KeycapTarget(
            label = app.appLabel,
            appPackage = app.appPackage,
            activityClassName = app.activityClassName,
            userString = app.user.toString()
        )
        saveKeycapTargets(targets)
    }

    fun syncKeycapTargets() {
        val keycaps = loadKeycaps()
        if (keycaps.isEmpty()) return
        val targets = loadKeycapTargets()
        var changed = false
        for ((k, label) in keycaps) {
            if (!targets.containsKey(k)) {
                val app = findApp(label) ?: continue
                targets[k] = KeycapTarget(
                    label = app.appLabel,
                    appPackage = app.appPackage,
                    activityClassName = app.activityClassName,
                    userString = app.user.toString()
                )
                changed = true
            }
        }
        if (changed) {
            saveKeycapTargets(targets)
        }
    }

    fun getKeycapApp(key: String): AppModel.App? {
        val normalizedKey = key.lowercase()
        val keycaps = cachedKeycaps ?: loadKeycaps()
        val appName = keycaps[normalizedKey] ?: return null

        // Fast path when installed apps are already loaded
        if (callbacks.getInstalledApps().isNotEmpty()) {
            val found = findApp(appName)
            if (found != null) return found
        }

        // Instant path on cold start before getAppsList() finishes
        val targets = cachedKeycapTargets ?: loadKeycapTargets()
        targets[normalizedKey]?.let { target ->
            val userHandle = if (target.userString.isNotBlank()) {
                getUserHandleFromString(context, target.userString)
            } else {
                android.os.Process.myUserHandle()
            }
            return AppModel.App(
                appLabel = target.label,
                key = null,
                appPackage = target.appPackage,
                activityClassName = target.activityClassName,
                isNew = false,
                user = userHandle
            )
        }

        // One-time fallback if keycap was saved before target cache existed
        return try {
            val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
            val user = android.os.Process.myUserHandle()
            val q = appName.trim().lowercase()
            val activities = launcherApps.getActivityList(null, user)
            val match = activities.firstOrNull { it.label.toString().equals(q, ignoreCase = true) }
                ?: activities.firstOrNull { it.label.toString().lowercase().startsWith(q) }
                ?: activities.firstOrNull { it.label.toString().lowercase().contains(q) }
            match?.let { activityInfo ->
                val resolved = AppModel.App(
                    appLabel = activityInfo.label.toString(),
                    key = null,
                    appPackage = activityInfo.applicationInfo.packageName,
                    activityClassName = activityInfo.componentName.className,
                    isNew = false,
                    user = user
                )
                saveKeycapTarget(normalizedKey, resolved)
                resolved
            }
        } catch (e: Exception) {
            null
        }
    }

    fun logKeycapLaunch(key: String, app: AppModel.App) {
        if (isLiveStatsActive) {
            stopLiveStats()
        }
        if (isHackAnimActive) {
            stopHackAnim()
        }
        notifyUserActivity()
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
                saveKeycapTarget(key, app)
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
                    val targets = loadKeycapTargets()
                    if (targets.remove(key) != null) saveKeycapTargets(targets)
                    callbacks.onAddLog(TerminalLogItem("Keycap removed for [$key].", TerminalItemType.SUCCESS))
                } else {
                    callbacks.onAddLog(TerminalLogItem("No keycap assigned for [$key].", TerminalItemType.ERROR))
                }
            }
            "clear" -> {
                keycaps.clear()
                saveKeycaps(keycaps)
                saveKeycapTargets(emptyMap())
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
                    saveKeycapTarget(key, app)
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
