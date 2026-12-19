package app.olauncher.ui

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.setPadding
import androidx.core.view.updatePadding
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.findNavController
import app.olauncher.MainViewModel
import app.olauncher.R
import app.olauncher.data.AppModel
import app.olauncher.data.Constants
import app.olauncher.data.Prefs
import app.olauncher.databinding.FragmentHomeBinding
import app.olauncher.helper.appUsagePermissionGranted
import app.olauncher.helper.dpToPx
import app.olauncher.helper.expandNotificationDrawer
import app.olauncher.helper.getChangedAppTheme
import app.olauncher.helper.getUserHandleFromString
import app.olauncher.helper.isPackageInstalled
import app.olauncher.helper.openAlarmApp
import app.olauncher.helper.openCalendar
import app.olauncher.helper.openCameraApp
import app.olauncher.helper.openDialerApp
import app.olauncher.helper.setPlainWallpaperByTheme
import app.olauncher.helper.showToast
import app.olauncher.listener.OnSwipeTouchListener
import app.olauncher.listener.ViewSwipeTouchListener
import android.text.Editable
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import androidx.recyclerview.widget.LinearLayoutManager
import app.olauncher.helper.hideKeyboard
import app.olauncher.helper.showKeyboard
import app.olauncher.service.TerminalNotificationListenerService
import app.olauncher.ui.terminal.TerminalCommandHandler
import app.olauncher.ui.terminal.TerminalKeyboardView
import app.olauncher.ui.terminal.TerminalLogAdapter
import app.olauncher.ui.terminal.TerminalLogItem
import app.olauncher.ui.terminal.TerminalSuggestion
import app.olauncher.ui.terminal.TerminalSuggestionAdapter
import app.olauncher.ui.terminal.TerminalTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import android.provider.DocumentsContract
import android.widget.EditText
import android.widget.SeekBar
import androidx.activity.result.contract.ActivityResultContracts
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import app.olauncher.service.TerminalMusicManager
import app.olauncher.service.MusicTrack
import app.olauncher.ui.terminal.TerminalItemType

class HomeFragment : BaseFragment(), View.OnClickListener, View.OnLongClickListener {

    private lateinit var prefs: Prefs
    private lateinit var viewModel: MainViewModel
    private lateinit var deviceManager: DevicePolicyManager

    private var terminalLogAdapter: TerminalLogAdapter? = null
    private var terminalSuggestionAdapter: TerminalSuggestionAdapter? = null
    private var terminalCommandHandler: TerminalCommandHandler? = null
    private var terminalKeyboardView: TerminalKeyboardView? = null
    private var installedAppsList: List<AppModel.App> = emptyList()
    private var isTerminalInitialized = false
    private var isReceiverRegistered = false
    private var lastLoggedNotificationMsg: String? = null
    private var lastLoggedNotificationTime: Long = 0L
    private var systemStatsMonitor: app.olauncher.ui.terminal.SystemStatsMonitor? = null
    private var terminalGlobalLayoutListener: android.view.ViewTreeObserver.OnGlobalLayoutListener? = null

    // Debounce handler for suggestion refresh — prevents blocking UI on every keystroke
    private val suggestionDebounceHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val suggestionDebounceRunnable = Runnable { refreshSuggestionsAsync() }
    private val suggestionExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    private val selectFontLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            terminalCommandHandler?.installFontFromUri(uri)
        }
    }

    private val selectMusicFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
            val path = resolveTreeUriToPath(uri)
            val musicMgr = TerminalMusicManager.getInstance(requireContext())
            val count = musicMgr.scanMusicFolder(path)
            musicMgr.currentFolder = path
            terminalLogAdapter?.addItem(TerminalLogItem("♫ Music folder set to: $path (Found $count tracks)", TerminalItemType.SUCCESS))
            binding.rvTerminalLog.scrollToPosition(terminalLogAdapter?.itemCount?.minus(1) ?: 0)
        }
    }

    private val requestAudioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions.entries.any { it.value }
        if (granted) {
            val musicMgr = TerminalMusicManager.getInstance(requireContext())
            val count = musicMgr.scanMusicFolder(musicMgr.currentFolder)
            if (count == 0) {
                val discovered = musicMgr.discoverAudioFolders(forceRefresh = true)
                val best = discovered.firstOrNull { it.trackCount > 0 }
                if (best != null) {
                    musicMgr.currentFolder = best.path
                }
            }
        }
    }

    private fun checkAudioPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestAudioPermissionIfNeeded() {
        if (!checkAudioPermission()) {
            val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
            } else {
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            requestAudioPermissionLauncher.launch(perms)
        }
    }

    private fun checkStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestStoragePermissionIfNeeded() {
        if (!checkStoragePermission()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:${requireContext().packageName}")
                    }
                    startActivity(intent)
                } catch (e: Exception) {
                    val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    startActivity(intent)
                }
            } else {
                requestPermissions(
                    arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ),
                    1004
                )
            }
        }
    }

    private val terminalBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                "app.olauncher.RUN_TERMINAL_COMMAND" -> {
                    val command = intent.getStringExtra("command")
                    if (!command.isNullOrBlank()) {
                        terminalCommandHandler?.execute(command)
                    }
                }
                TerminalNotificationListenerService.ACTION_TERMINAL_NOTIFICATION -> {
                    val id = intent.getIntExtra(TerminalNotificationListenerService.EXTRA_ID, 0)
                    val key = intent.getStringExtra(TerminalNotificationListenerService.EXTRA_KEY) ?: ""
                    val appLabel = intent.getStringExtra(TerminalNotificationListenerService.EXTRA_APP_LABEL) ?: ""
                    val packageName = intent.getStringExtra(TerminalNotificationListenerService.EXTRA_PACKAGE_NAME) ?: ""
                    val title = intent.getStringExtra(TerminalNotificationListenerService.EXTRA_TITLE) ?: ""
                    val text = intent.getStringExtra(TerminalNotificationListenerService.EXTRA_TEXT) ?: ""
                    val time = intent.getLongExtra(TerminalNotificationListenerService.EXTRA_POST_TIME, System.currentTimeMillis())
                    val canReply = intent.getBooleanExtra(TerminalNotificationListenerService.EXTRA_CAN_REPLY, false)
                    val record = TerminalNotificationListenerService.NotificationRecord(
                        id = id,
                        key = key,
                        appLabel = appLabel,
                        packageName = packageName,
                        title = title,
                        text = text,
                        time = time,
                        canReply = canReply
                    )
                    handleIncomingTerminalNotification(record)
                }
            }
        }
    }

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = Prefs(requireContext())
        viewModel = activity?.run {
            ViewModelProvider(this)[MainViewModel::class.java]
        } ?: throw Exception("Invalid Activity")

        TerminalNotificationListenerService.liveNotificationCallback = { record ->
            activity?.runOnUiThread {
                handleIncomingTerminalNotification(record)
            }
        }

        if (prefs.terminalNotificationsEnabled) {
            TerminalNotificationListenerService.ensureServiceBound(requireContext())
        }

        deviceManager = context?.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

        initObservers()
        setHomeAlignment(prefs.homeAlignment)
        initSwipeTouchListener()
        initClickListeners()
    }

    private var lastAppListRefreshMs: Long = 0L
    private var lastAppliedThemeSig: String? = null

    override fun onResume() {
        super.onResume()
        val now = System.currentTimeMillis()
        if (installedAppsList.isEmpty() || now - lastAppListRefreshMs > 20_000L) {
            lastAppListRefreshMs = now
            viewModel.getAppList()
        }
        populateHomeScreen(false)
        viewModel.isOlauncherDefault()
        if (prefs.showStatusBar) showStatusBar()
        else hideStatusBar()
        if (prefs.terminalMode) {
            updateTerminalInsets()
            systemStatsMonitor?.start()
            terminalCommandHandler?.setTerminalResumed(true)
            binding.etTerminalInput.requestFocus()
            if (prefs.terminalKeyboardVisible) {
                binding.etTerminalInput.showSoftInputOnFocus = false
                binding.etTerminalInput.hideKeyboard()
            } else if (prefs.autoShowKeyboard) {
                binding.etTerminalInput.showSoftInputOnFocus = true
                binding.etTerminalInput.showKeyboard()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        systemStatsMonitor?.stop()
        terminalCommandHandler?.setTerminalResumed(false)
        terminalCommandHandler?.stopLiveStats()
    }

    override fun onClick(view: View) {
        when (view.id) {
            R.id.lock -> {}
            // Home button for recents feature disabled
            // R.id.recents -> {}
            R.id.clock -> openClockApp()
            R.id.date -> openCalendarApp()
            R.id.setDefaultLauncher -> viewModel.resetLauncherLiveData.call()
            R.id.tvScreenTime -> openScreenTimeDigitalWellbeing()
            R.id.btnGuiToggleCli -> {
                prefs.terminalMode = true
                populateHomeScreen(true)
            }

            else -> {
                try { // Launch app
                    val appLocation = view.tag.toString().toInt()
                    homeAppClicked(appLocation)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    private fun openClockApp() {
        if (prefs.clockAppPackage.isBlank())
            openAlarmApp(requireContext())
        else
            launchApp(
                "Clock",
                prefs.clockAppPackage,
                prefs.clockAppClassName,
                prefs.clockAppUser
            )
    }

    private fun openCalendarApp() {
        if (prefs.calendarAppPackage.isBlank())
            openCalendar(requireContext())
        else
            launchApp(
                "Calendar",
                prefs.calendarAppPackage,
                prefs.calendarAppClassName,
                prefs.calendarAppUser
            )
    }

    override fun onLongClick(view: View): Boolean {
        when (view.id) {
            R.id.homeApp1 -> showAppList(Constants.FLAG_SET_HOME_APP_1, prefs.appName1.isNotEmpty(), true)
            R.id.homeApp2 -> showAppList(Constants.FLAG_SET_HOME_APP_2, prefs.appName2.isNotEmpty(), true)
            R.id.homeApp3 -> showAppList(Constants.FLAG_SET_HOME_APP_3, prefs.appName3.isNotEmpty(), true)
            R.id.homeApp4 -> showAppList(Constants.FLAG_SET_HOME_APP_4, prefs.appName4.isNotEmpty(), true)
            R.id.homeApp5 -> showAppList(Constants.FLAG_SET_HOME_APP_5, prefs.appName5.isNotEmpty(), true)
            R.id.homeApp6 -> showAppList(Constants.FLAG_SET_HOME_APP_6, prefs.appName6.isNotEmpty(), true)
            R.id.homeApp7 -> showAppList(Constants.FLAG_SET_HOME_APP_7, prefs.appName7.isNotEmpty(), true)
            R.id.homeApp8 -> showAppList(Constants.FLAG_SET_HOME_APP_8, prefs.appName8.isNotEmpty(), true)
            R.id.clock -> {
                showAppList(Constants.FLAG_SET_CLOCK_APP)
                prefs.clockAppPackage = ""
                prefs.clockAppClassName = ""
                prefs.clockAppUser = ""
            }

            R.id.date -> {
                showAppList(Constants.FLAG_SET_CALENDAR_APP)
                prefs.calendarAppPackage = ""
                prefs.calendarAppClassName = ""
                prefs.calendarAppUser = ""
            }

            R.id.tvScreenTime -> {
                showAppList(Constants.FLAG_SET_SCREEN_TIME_APP)
                prefs.screenTimeAppPackage = ""
                prefs.screenTimeAppClassName = ""
                prefs.screenTimeAppUser = ""
            }

            R.id.setDefaultLauncher -> {
                prefs.hideSetDefaultLauncher = true
                binding.setDefaultLauncher.visibility = View.GONE
                if (viewModel.isOlauncherDefault.value != true) {
                    requireContext().showToast(R.string.set_as_default_launcher)
                    findNavController().navigate(R.id.action_mainFragment_to_settingsFragment)
                }
            }
        }
        return true
    }

    private fun initObservers() {
        if (prefs.firstSettingsOpen) {
            binding.firstRunTips.visibility = View.VISIBLE
            binding.setDefaultLauncher.visibility = View.GONE
        } else binding.firstRunTips.visibility = View.GONE

        viewModel.refreshHome.observe(viewLifecycleOwner) {
            populateHomeScreen(it)
        }
        viewModel.isOlauncherDefault.observe(viewLifecycleOwner, Observer {
            if (it != true) {
                if (prefs.dailyWallpaper && prefs.appTheme == AppCompatDelegate.MODE_NIGHT_YES) {
                    prefs.dailyWallpaper = false
                    viewModel.cancelWallpaperWorker()
                }
                prefs.homeBottomAlignment = false
                setHomeAlignment()
            }
            if (binding.firstRunTips.isVisible) return@Observer
            binding.setDefaultLauncher.isVisible = it.not() && prefs.hideSetDefaultLauncher.not()
        })
        viewModel.homeAppAlignment.observe(viewLifecycleOwner) {
            setHomeAlignment(it)
        }
        viewModel.toggleDateTime.observe(viewLifecycleOwner) {
            populateDateTime()
        }
        viewModel.screenTimeValue.observe(viewLifecycleOwner) {
            it?.let { binding.tvScreenTime.text = it }
        }
        viewModel.appList.observe(viewLifecycleOwner) { list ->
            installedAppsList = list?.filterIsInstance<AppModel.App>() ?: emptyList()
            if (prefs.terminalMode && isTerminalInitialized) {
                terminalCommandHandler?.syncKeycapTargets()
                refreshSuggestionsAsync()
            }
        }
        // Home button for recents feature disabled
        // viewModel.showRecentApps.observe(viewLifecycleOwner) {
        //     binding.recents.performClick()
        // }
    }

    private fun initSwipeTouchListener() {
        val context = requireContext()
        binding.mainLayout.setOnTouchListener(getSwipeGestureListener(context))
        binding.homeApp1.setOnTouchListener(getViewSwipeTouchListener(context, binding.homeApp1))
        binding.homeApp2.setOnTouchListener(getViewSwipeTouchListener(context, binding.homeApp2))
        binding.homeApp3.setOnTouchListener(getViewSwipeTouchListener(context, binding.homeApp3))
        binding.homeApp4.setOnTouchListener(getViewSwipeTouchListener(context, binding.homeApp4))
        binding.homeApp5.setOnTouchListener(getViewSwipeTouchListener(context, binding.homeApp5))
        binding.homeApp6.setOnTouchListener(getViewSwipeTouchListener(context, binding.homeApp6))
        binding.homeApp7.setOnTouchListener(getViewSwipeTouchListener(context, binding.homeApp7))
        binding.homeApp8.setOnTouchListener(getViewSwipeTouchListener(context, binding.homeApp8))
    }

    private fun initClickListeners() {
        binding.lock.setOnClickListener(this)
        // Home button for recents feature disabled
        // binding.recents.setOnClickListener(this)
        binding.clock.setOnClickListener(this)
        binding.date.setOnClickListener(this)
        binding.clock.setOnLongClickListener(this)
        binding.date.setOnLongClickListener(this)
        binding.setDefaultLauncher.setOnClickListener(this)
        binding.setDefaultLauncher.setOnLongClickListener(this)
        binding.tvScreenTime.setOnClickListener(this)
        binding.tvScreenTime.setOnLongClickListener(this)
        binding.btnGuiToggleCli.setOnClickListener(this)

        // These fire only on d-pad/keyboard events; touch is consumed by ViewSwipeTouchListener
        binding.homeApp1.setOnClickListener(this)
        binding.homeApp2.setOnClickListener(this)
        binding.homeApp3.setOnClickListener(this)
        binding.homeApp4.setOnClickListener(this)
        binding.homeApp5.setOnClickListener(this)
        binding.homeApp6.setOnClickListener(this)
        binding.homeApp7.setOnClickListener(this)
        binding.homeApp8.setOnClickListener(this)
        binding.homeApp1.setOnLongClickListener(this)
        binding.homeApp2.setOnLongClickListener(this)
        binding.homeApp3.setOnLongClickListener(this)
        binding.homeApp4.setOnLongClickListener(this)
        binding.homeApp5.setOnLongClickListener(this)
        binding.homeApp6.setOnLongClickListener(this)
        binding.homeApp7.setOnLongClickListener(this)
        binding.homeApp8.setOnLongClickListener(this)
    }

    private fun setHomeAlignment(horizontalGravity: Int = prefs.homeAlignment) {
        val verticalGravity = if (prefs.homeBottomAlignment) Gravity.BOTTOM else Gravity.CENTER_VERTICAL
        binding.homeAppsLayout.gravity = horizontalGravity or verticalGravity
        binding.dateTimeLayout.gravity = horizontalGravity
        binding.homeApp1.gravity = horizontalGravity
        binding.homeApp2.gravity = horizontalGravity
        binding.homeApp3.gravity = horizontalGravity
        binding.homeApp4.gravity = horizontalGravity
        binding.homeApp5.gravity = horizontalGravity
        binding.homeApp6.gravity = horizontalGravity
        binding.homeApp7.gravity = horizontalGravity
        binding.homeApp8.gravity = horizontalGravity
    }

    private fun populateDateTime() {
        binding.dateTimeLayout.isVisible = prefs.dateTimeVisibility != Constants.DateTime.OFF
        binding.clock.isVisible = Constants.DateTime.isTimeVisible(prefs.dateTimeVisibility)
        binding.date.isVisible = Constants.DateTime.isDateVisible(prefs.dateTimeVisibility)

//        var dateText = SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(Date())
        val dateFormat = SimpleDateFormat("EEE, d MMM", Locale.getDefault())
        var dateText = dateFormat.format(Date())

        if (!prefs.showStatusBar) {
            val battery = (requireContext().getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (battery > 0)
                dateText = getString(R.string.day_battery, dateText, battery)
        }
        binding.date.text = dateText.replace(".,", ",")
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun populateScreenTime() {
        if (requireContext().appUsagePermissionGranted().not()) return

        viewModel.getTodaysScreenTime()
        binding.tvScreenTime.visibility = View.VISIBLE

        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val horizontalMargin = if (isLandscape) 64.dpToPx() else 10.dpToPx()
        val marginTop = if (isLandscape) {
            if (prefs.dateTimeVisibility == Constants.DateTime.DATE_ONLY) 36.dpToPx() else 56.dpToPx()
        } else {
            if (prefs.dateTimeVisibility == Constants.DateTime.DATE_ONLY) 45.dpToPx() else 72.dpToPx()
        }
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = marginTop
            marginStart = horizontalMargin
            marginEnd = horizontalMargin
            gravity = if (prefs.homeAlignment == Gravity.END) Gravity.START else Gravity.END
        }
        binding.tvScreenTime.layoutParams = params
        binding.tvScreenTime.setPadding(10.dpToPx())
    }

    private fun populateHomeScreen(appCountUpdated: Boolean) {
        if (prefs.terminalMode) {
            val wasGone = binding.terminalLayout.visibility != View.VISIBLE
            binding.terminalLayout.visibility = View.VISIBLE
            binding.btnGuiToggleCli.visibility = View.GONE
            binding.dateTimeLayout.visibility = View.GONE
            binding.tvScreenTime.visibility = View.GONE
            binding.homeAppsLayout.visibility = View.GONE
            binding.firstRunTips.visibility = View.GONE
            binding.setDefaultLauncher.visibility = View.GONE
            val needsInit = terminalCommandHandler == null
            if (needsInit) {
                initTerminal()
            }
            val theme = TerminalTheme.resolve(prefs)
            val sig = "${theme.id}|${prefs.terminalFont}|${prefs.terminalFontSize}|${prefs.terminalFontDarkness}|${prefs.terminalFontBold}|${prefs.terminalFontShadow}|${prefs.terminalWallpaper}|${prefs.terminalWallpaperOpacity}|${prefs.terminalCustomPalette}"
            if (wasGone || needsInit || sig != lastAppliedThemeSig) {
                lastAppliedThemeSig = sig
                applyTerminalTheme(theme)
            }
            return
        } else {
            binding.terminalLayout.visibility = View.GONE
            binding.btnGuiToggleCli.visibility = View.VISIBLE
            binding.homeAppsLayout.visibility = View.VISIBLE
        }

        if (appCountUpdated) hideHomeApps()
        populateDateTime()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            populateScreenTime()

        val homeAppsNum = prefs.homeAppsNum
        if (homeAppsNum == 0) return

        binding.homeApp1.visibility = View.VISIBLE
        if (!setHomeAppText(binding.homeApp1, prefs.appName1, prefs.appPackage1, prefs.appUser1, prefs.isShortcut1, prefs.shortcutId1)) {
            prefs.appName1 = ""
            prefs.appPackage1 = ""
        }
        if (homeAppsNum == 1) return

        binding.homeApp2.visibility = View.VISIBLE
        if (!setHomeAppText(binding.homeApp2, prefs.appName2, prefs.appPackage2, prefs.appUser2, prefs.isShortcut2, prefs.shortcutId2)) {
            prefs.appName2 = ""
            prefs.appPackage2 = ""
        }
        if (homeAppsNum == 2) return

        binding.homeApp3.visibility = View.VISIBLE
        if (!setHomeAppText(binding.homeApp3, prefs.appName3, prefs.appPackage3, prefs.appUser3, prefs.isShortcut3, prefs.shortcutId3)) {
            prefs.appName3 = ""
            prefs.appPackage3 = ""
        }
        if (homeAppsNum == 3) return

        binding.homeApp4.visibility = View.VISIBLE
        if (!setHomeAppText(binding.homeApp4, prefs.appName4, prefs.appPackage4, prefs.appUser4, prefs.isShortcut4, prefs.shortcutId4)) {
            prefs.appName4 = ""
            prefs.appPackage4 = ""
        }
        if (homeAppsNum == 4) return

        binding.homeApp5.visibility = View.VISIBLE
        if (!setHomeAppText(binding.homeApp5, prefs.appName5, prefs.appPackage5, prefs.appUser5, prefs.isShortcut5, prefs.shortcutId5)) {
            prefs.appName5 = ""
            prefs.appPackage5 = ""
        }
        if (homeAppsNum == 5) return

        binding.homeApp6.visibility = View.VISIBLE
        if (!setHomeAppText(binding.homeApp6, prefs.appName6, prefs.appPackage6, prefs.appUser6, prefs.isShortcut6, prefs.shortcutId6)) {
            prefs.appName6 = ""
            prefs.appPackage6 = ""
        }
        if (homeAppsNum == 6) return

        binding.homeApp7.visibility = View.VISIBLE
        if (!setHomeAppText(binding.homeApp7, prefs.appName7, prefs.appPackage7, prefs.appUser7, prefs.isShortcut7, prefs.shortcutId7)) {
            prefs.appName7 = ""
            prefs.appPackage7 = ""
        }
        if (homeAppsNum == 7) return

        binding.homeApp8.visibility = View.VISIBLE
        if (!setHomeAppText(binding.homeApp8, prefs.appName8, prefs.appPackage8, prefs.appUser8, prefs.isShortcut8, prefs.shortcutId8)) {
            prefs.appName8 = ""
            prefs.appPackage8 = ""
        }
    }

    private fun setHomeAppText(
        textView: TextView,
        appName: String,
        packageName: String,
        userString: String,
        isShortcut: Boolean,
        shortcutId: String?,
    ): Boolean {
        // Get user handle for the app/shortcut
        val userHandle = getUserHandleFromString(requireContext(), userString)

        // If it's a shortcut, verify it still exists
        if (isShortcut) {
            val launcherApps = requireContext().getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps

            // Query for the specific shortcut
            val query = LauncherApps.ShortcutQuery().apply {
                setPackage(packageName)
                setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            }

            try {
                val shortcuts = launcherApps.getShortcuts(query, userHandle)
                // Check if our shortcut still exists
                if (shortcuts?.any { it.id == shortcutId } == true) {
                    textView.text = appName
                    return true
                }
                textView.text = ""
                return false
            } catch (e: Exception) {
                e.printStackTrace()
                textView.text = ""
                return false
            }
        }

        // Regular app check
        if (isPackageInstalled(requireContext(), packageName, userString)) {
            textView.text = appName
            return true
        }
        textView.text = ""
        return false
    }

    private fun hideHomeApps() {
        binding.homeApp1.visibility = View.GONE
        binding.homeApp2.visibility = View.GONE
        binding.homeApp3.visibility = View.GONE
        binding.homeApp4.visibility = View.GONE
        binding.homeApp5.visibility = View.GONE
        binding.homeApp6.visibility = View.GONE
        binding.homeApp7.visibility = View.GONE
        binding.homeApp8.visibility = View.GONE
    }

    private fun launchAppOrShortcut(
        appName: String,
        packageName: String,
        activityClassName: String?,
        shortcutId: String?,
        isShortcut: Boolean,
        userString: String,
        fallback: (() -> Unit)? = null,
    ) {
        if (appName.isEmpty()) {
            showLongPressToast()
            return
        }
        if (isShortcut && !shortcutId.isNullOrEmpty()) {
            launchShortcut(
                packageName = packageName,
                shortcutId = shortcutId,
                shortcutLabel = appName,
                userString = userString
            )
        } else if (packageName.isNotEmpty()) {
            launchApp(
                appName = appName,
                packageName = packageName,
                activityClassName = activityClassName,
                userString = userString
            )
        } else {
            fallback?.invoke()
        }
    }

    private fun launchShortcut(shortcutId: String, packageName: String, shortcutLabel: String, userString: String) {
        viewModel.selectedApp(
            AppModel.PinnedShortcut(
                shortcutId = shortcutId,
                appLabel = shortcutLabel,
                user = getUserHandleFromString(requireContext(), userString),
                key = null,
                appPackage = packageName,
                isNew = false,
            ),
            Constants.FLAG_LAUNCH_APP
        )
    }

    private fun launchApp(appName: String, packageName: String, activityClassName: String?, userString: String) {
        viewModel.selectedApp(
            AppModel.App(
                appLabel = appName,
                key = null,
                appPackage = packageName,
                activityClassName = activityClassName,
                isNew = false,
                user = getUserHandleFromString(requireContext(), userString)
            ),
            Constants.FLAG_LAUNCH_APP
        )
    }

    private fun homeAppClicked(location: Int) {
        launchAppOrShortcut(
            appName = prefs.getAppName(location),
            packageName = prefs.getAppPackage(location),
            activityClassName = prefs.getAppActivityClassName(location),
            shortcutId = prefs.getShortcutId(location),
            isShortcut = prefs.getIsShortcut(location),
            userString = prefs.getAppUser(location)
        )
    }

    private fun openSwipeRightApp() {
        if (!prefs.swipeRightEnabled) return
        launchAppOrShortcut(
            appName = prefs.appNameSwipeRight,
            packageName = prefs.appPackageSwipeRight,
            activityClassName = prefs.appActivityClassNameRight,
            shortcutId = prefs.shortcutIdSwipeRight,
            isShortcut = prefs.isShortcutSwipeRight,
            userString = prefs.appUserSwipeRight,
            fallback = { openDialerApp(requireContext()) }
        )
    }

    private fun openSwipeLeftApp() {
        if (!prefs.swipeLeftEnabled) return
        launchAppOrShortcut(
            appName = prefs.appNameSwipeLeft,
            packageName = prefs.appPackageSwipeLeft,
            activityClassName = prefs.appActivityClassNameSwipeLeft,
            shortcutId = prefs.shortcutIdSwipeLeft,
            isShortcut = prefs.isShortcutSwipeLeft,
            userString = prefs.appUserSwipeLeft,
            fallback = { openCameraApp(requireContext()) }
        )
    }

    private fun showAppList(flag: Int, rename: Boolean = false, includeHiddenApps: Boolean = false) {
        viewModel.getAppList(includeHiddenApps)
        try {
            findNavController().navigate(
                R.id.action_mainFragment_to_appListFragment,
                bundleOf(
                    Constants.Key.FLAG to flag,
                    Constants.Key.RENAME to rename
                )
            )
        } catch (e: Exception) {
            findNavController().navigate(
                R.id.appListFragment,
                bundleOf(
                    Constants.Key.FLAG to flag,
                    Constants.Key.RENAME to rename
                )
            )
            e.printStackTrace()
        }
    }

    private fun lockPhone() {
        requireActivity().runOnUiThread {
            try {
                deviceManager.lockNow()
            } catch (e: SecurityException) {
                requireContext().showToast(getString(R.string.please_turn_on_double_tap_to_unlock), Toast.LENGTH_LONG)
                findNavController().navigate(R.id.action_mainFragment_to_settingsFragment)
            } catch (e: Exception) {
                requireContext().showToast(getString(R.string.launcher_failed_to_lock_device), Toast.LENGTH_LONG)
                prefs.lockModeOn = false
            }
        }
    }

    private fun showStatusBar() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            requireActivity().window.insetsController?.show(WindowInsets.Type.statusBars())
        else
            @Suppress("DEPRECATION", "InlinedApi")
            requireActivity().window.decorView.apply {
                systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            }
    }

    private fun hideStatusBar() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            requireActivity().window.insetsController?.hide(WindowInsets.Type.statusBars())
        else {
            @Suppress("DEPRECATION")
            requireActivity().window.decorView.apply {
                systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE or View.SYSTEM_UI_FLAG_FULLSCREEN
            }
        }
    }

    private fun changeAppTheme() {
        if (prefs.dailyWallpaper.not()) return
        val changedAppTheme = getChangedAppTheme(requireContext(), prefs.appTheme)
        prefs.appTheme = changedAppTheme
        if (prefs.dailyWallpaper) {
            setPlainWallpaperByTheme(requireContext(), changedAppTheme)
            viewModel.setWallpaperWorker()
        }
        requireActivity().recreate()
    }

    private fun openScreenTimeDigitalWellbeing() {
        if (prefs.screenTimeAppPackage.isNotBlank()) {
            launchApp(
                "Screen Time",
                prefs.screenTimeAppPackage,
                prefs.screenTimeAppClassName,
                prefs.screenTimeAppUser
            )
            return
        }
        val intent = Intent()
        try {
            intent.setClassName(
                Constants.DIGITAL_WELLBEING_PACKAGE_NAME,
                Constants.DIGITAL_WELLBEING_ACTIVITY
            )
            startActivity(intent)
        } catch (e: Exception) {
            e.printStackTrace()
            try {
                intent.setClassName(
                    Constants.DIGITAL_WELLBEING_SAMSUNG_PACKAGE_NAME,
                    Constants.DIGITAL_WELLBEING_SAMSUNG_ACTIVITY
                )
                startActivity(intent)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun showLongPressToast() = requireContext().showToast(getString(R.string.long_press_to_select_app))

    private fun textOnClick(view: View) = onClick(view)

    private fun textOnLongClick(view: View) = onLongClick(view)

    private fun getSwipeGestureListener(context: Context): View.OnTouchListener {
        return object : OnSwipeTouchListener(context) {
            override fun onSwipeLeft() {
                super.onSwipeLeft()
                openSwipeLeftApp()
            }

            override fun onSwipeRight() {
                super.onSwipeRight()
                openSwipeRightApp()
            }

            override fun onSwipeUp() {
                super.onSwipeUp()
                showAppList(Constants.FLAG_LAUNCH_APP)
            }

            override fun onSwipeDown() {
                super.onSwipeDown()
                expandNotificationDrawer(requireContext())
            }

            override fun onLongClick() {
                super.onLongClick()
                try {
                    findNavController().navigate(R.id.action_mainFragment_to_settingsFragment)
                    viewModel.firstOpen(false)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            override fun onDoubleClick() {
                super.onDoubleClick()
                if (!prefs.lockModeOn) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                    binding.lock.performClick()
                else
                    lockPhone()
            }

            override fun onClick() {
                super.onClick()
                viewModel.checkForMessages.call()
            }
        }
    }

    private fun getViewSwipeTouchListener(context: Context, view: View): View.OnTouchListener {
        return object : ViewSwipeTouchListener(context, view) {
            override fun onSwipeLeft() {
                super.onSwipeLeft()
                openSwipeLeftApp()
            }

            override fun onSwipeRight() {
                super.onSwipeRight()
                openSwipeRightApp()
            }

            override fun onSwipeUp() {
                super.onSwipeUp()
                showAppList(Constants.FLAG_LAUNCH_APP)
            }

            override fun onSwipeDown() {
                super.onSwipeDown()
                expandNotificationDrawer(requireContext())
            }

            override fun onLongClick(view: View) {
                super.onLongClick(view)
                textOnLongClick(view)
            }

            override fun onClick(view: View) {
                super.onClick(view)
                textOnClick(view)
            }
        }
    }

    private fun updateTerminalInsets(imeBottomFromInsets: Int = 0) {
        if (_binding == null || binding.terminalLayout.visibility != View.VISIBLE) return

        val rootView = binding.terminalLayout.rootView ?: return
        val rect = android.graphics.Rect()
        rootView.getWindowVisibleDisplayFrame(rect)
        val screenHeight = rootView.height
        val displayFrameDiff = if (screenHeight > 0) (screenHeight - rect.bottom).coerceAtLeast(0) else 0

        val windowInsets = ViewCompat.getRootWindowInsets(binding.terminalLayout)
        val sysBars = windowInsets?.getInsets(WindowInsetsCompat.Type.systemBars())
        val navBarBottom = sysBars?.bottom ?: 0
        val statusBarTop = sysBars?.top ?: 0

        val customKeyboardVisible = binding.includedKeyboard.llKeyboardRoot.visibility == View.VISIBLE

        val effectiveImeHeight = maxOf(imeBottomFromInsets, displayFrameDiff)

        val bottomPadding = if (!customKeyboardVisible && effectiveImeHeight > navBarBottom + 40.dpToPx()) {
            effectiveImeHeight + 6.dpToPx()
        } else {
            kotlin.math.max(navBarBottom + 8.dpToPx(), 16.dpToPx())
        }

        val topPadding = kotlin.math.max(statusBarTop + 8.dpToPx(), 36.dpToPx())

        if (binding.terminalLayout.paddingBottom != bottomPadding || binding.terminalLayout.paddingTop != topPadding) {
            binding.terminalLayout.updatePadding(
                bottom = bottomPadding,
                top = topPadding
            )
            if (bottomPadding > navBarBottom + 40.dpToPx()) {
                binding.rvTerminalLog.post {
                    binding.rvTerminalLog.scrollToPosition(terminalLogAdapter?.itemCount?.minus(1) ?: 0)
                }
            }
        }
    }

    private fun initTerminal() {
        if (isTerminalInitialized) return
        isTerminalInitialized = true

        val currentTheme = TerminalTheme.resolve(prefs)

        terminalLogAdapter = TerminalLogAdapter(
            theme = currentTheme,
            onAppClicked = { app ->
                viewModel.selectedApp(app, Constants.FLAG_LAUNCH_APP)
            },
            onItemClicked = { text ->
                if (terminalCommandHandler?.isLiveStatsRunning() == true && text.contains("Press ESC", ignoreCase = true)) {
                    terminalCommandHandler?.stopLiveStats()
                } else {
                    binding.etTerminalInput.append(text)
                }
            },
            onNotificationReplyRequested = { notifId ->
                binding.etTerminalInput.setText("r $notifId ")
                binding.etTerminalInput.setSelection(binding.etTerminalInput.text?.length ?: 0)
                binding.etTerminalInput.requestFocus()
            },
            onActionCommand = { action ->
                terminalCommandHandler?.executeAction(action)
            }
        )
        binding.rvTerminalLog.layoutManager = LinearLayoutManager(requireContext()).apply {
            stackFromEnd = true
        }
        binding.rvTerminalLog.itemAnimator = null
        binding.rvTerminalLog.setHasFixedSize(true)
        binding.rvTerminalLog.setItemViewCacheSize(24)
        binding.rvTerminalLog.adapter = terminalLogAdapter

        terminalSuggestionAdapter = TerminalSuggestionAdapter(
            theme = currentTheme,
            onSuggestionClicked = { suggestion ->
                if (suggestion.isAction) {
                    showPinAppDialog()
                } else if (suggestion.displayText.contains("Contacts Permission")) {
                    requestPermissions(
                        arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE),
                        1002
                    )
                } else if (suggestion.executeImmediately) {
                    terminalCommandHandler?.execute(suggestion.commandToFill)
                    binding.etTerminalInput.setText("")
                } else {
                    binding.etTerminalInput.setText(suggestion.commandToFill)
                    binding.etTerminalInput.setSelection(suggestion.commandToFill.length)
                }
            }
        )
        binding.rvTerminalSuggestions.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.rvTerminalSuggestions.itemAnimator = null
        binding.rvTerminalSuggestions.setHasFixedSize(true)
        binding.rvTerminalSuggestions.adapter = terminalSuggestionAdapter

        val fluidBackCallback = object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                terminalCommandHandler?.stopHackAnim()
            }
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, fluidBackCallback)

        terminalCommandHandler = TerminalCommandHandler(
            context = requireContext(),
            prefs = prefs,
            callbacks = object : TerminalCommandHandler.Callbacks {
                override fun onAddLog(item: TerminalLogItem) {
                    requireActivity().runOnUiThread {
                        terminalLogAdapter?.addItem(item)
                        binding.rvTerminalLog.scrollToPosition(terminalLogAdapter?.itemCount?.minus(1) ?: 0)
                    }
                }

                override fun onAddLogs(items: List<TerminalLogItem>) {
                    requireActivity().runOnUiThread {
                        terminalLogAdapter?.addItems(items)
                        binding.rvTerminalLog.scrollToPosition(terminalLogAdapter?.itemCount?.minus(1) ?: 0)
                    }
                }

                override fun onUpdateLiveLog(startIndex: Int, items: List<TerminalLogItem>) {
                    requireActivity().runOnUiThread {
                        terminalLogAdapter?.updateLiveBlock(startIndex, items)
                    }
                }

                override fun getCurrentLogCount(): Int {
                    return terminalLogAdapter?.itemCount ?: 0
                }

                override fun onClearLogs() {
                    requireActivity().runOnUiThread {
                        terminalLogAdapter?.clear()
                    }
                }

                override fun onLaunchApp(app: AppModel.App) {
                    requireActivity().runOnUiThread {
                        viewModel.selectedApp(app, Constants.FLAG_LAUNCH_APP)
                    }
                }

                override fun onThemeChanged(theme: TerminalTheme) {
                    requireActivity().runOnUiThread {
                        applyTerminalTheme(theme)
                    }
                }

                override fun onSwitchLauncherMode(terminalMode: Boolean) {
                    requireActivity().runOnUiThread {
                        prefs.terminalMode = terminalMode
                        populateHomeScreen(true)
                    }
                }

                override fun onOpenSettings() {
                    requireActivity().runOnUiThread {
                        try {
                            findNavController().navigate(R.id.action_mainFragment_to_settingsFragment)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }

                override fun getInstalledApps(): List<AppModel.App> {
                    return installedAppsList
                }

                override fun onPinnedAppsChanged() {
                    requireActivity().runOnUiThread {
                        refreshSuggestionsAsync()
                    }
                }

                override fun onPathChanged(displayPath: String) {
                    requireActivity().runOnUiThread {
                        binding.tvTerminalPrompt.text = terminalCommandHandler?.getPromptText() ?: "naim@android:$ "
                    }
                }

                override fun onRunningStateChanged(isRunning: Boolean) {
                    requireActivity().runOnUiThread {
                        if (isRunning) {
                            binding.tvTerminalPrompt.text = "[busy] "
                        } else {
                            binding.tvTerminalPrompt.text = terminalCommandHandler?.getPromptText() ?: "naim@android:$ "
                        }
                    }
                }

                override fun onRequestPermissions(permissions: Array<String>) {
                    requireActivity().runOnUiThread {
                        requestPermissions(permissions, 1002)
                    }
                }

                override fun onRequestStoragePermission() {
                    requireActivity().runOnUiThread {
                        requestStoragePermissionIfNeeded()
                    }
                }

                override fun onOpenMusicPlayer() {
                    requireActivity().runOnUiThread {
                        requestAudioPermissionIfNeeded()
                        binding.includedMusicPlayer?.llMusicPlayerRoot?.visibility = View.VISIBLE
                    }
                }

                override fun onSelectMusicFolder() {
                    requireActivity().runOnUiThread {
                        requestAudioPermissionIfNeeded()
                        showMusicFolderSelectionDialog()
                    }
                }

                override fun onKeyboardVisibilityChanged(visible: Boolean) {
                    requireActivity().runOnUiThread {
                        updateTerminalKeyboardVisibility(visible)
                    }
                }

                override fun onStatusBarChanged(show: Boolean) {
                    requireActivity().runOnUiThread {
                        if (show) showStatusBar() else hideStatusBar()
                    }
                }

                override fun onFontChanged() {
                    requireActivity().runOnUiThread {
                        applyTerminalTheme(TerminalTheme.resolve(prefs))
                    }
                }

                override fun onPickFontFile() {
                    requireActivity().runOnUiThread {
                        try {
                            selectFontLauncher.launch(arrayOf("*/*"))
                        } catch (e: Exception) {
                            terminalLogAdapter?.addItem(TerminalLogItem("Could not open file picker: ${e.message}", TerminalItemType.ERROR))
                        }
                    }
                }

                override fun onPickCustomColor(slotKey: String, slotLabel: String, currentHex: String) {
                    requireActivity().runOnUiThread {
                        showCustomColorPickerDialog(slotKey, slotLabel, currentHex)
                    }
                }

                private var lastGameGlowState = false

                override fun onFluidFullScreenFrame(active: Boolean, content: CharSequence?) {
                    requireActivity().runOnUiThread {
                        if (!isAdded) return@runOnUiThread
                        fluidBackCallback.isEnabled = active
                        val isGame = active && (terminalCommandHandler?.isInteractiveGameRunning() == true)
                        if (isGame != lastGameGlowState) {
                            lastGameGlowState = isGame
                            terminalKeyboardView?.setGameArrowGlow(isGame)
                        }
                        val overlay = binding.fluidFullScreenOverlay ?: return@runOnUiThread
                        val tv = binding.tvFluidFullScreen ?: return@runOnUiThread
                        if (!active) {
                            overlay.visibility = View.GONE
                            binding.rvTerminalLog.visibility = View.VISIBLE
                            return@runOnUiThread
                        }
                        if (overlay.visibility != View.VISIBLE) {
                            val theme = TerminalTheme.resolve(prefs)
                            val typeface = theme.resolveTypeface(requireContext(), prefs.terminalFont)
                            val fontStyle = if (prefs.terminalFontBold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
                            tv.setTypeface(typeface, fontStyle)
                            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, prefs.terminalFontSize.toFloat())
                            TerminalTheme.applyTextShadow(tv, prefs.terminalFontShadow)
                            binding.rvTerminalLog.visibility = View.INVISIBLE
                            overlay.visibility = View.VISIBLE
                        }
                        if (content != null) {
                            tv.text = content
                        }
                    }
                }

                override fun getFluidFullScreenGridSize(): Pair<Int, Int>? {
                    val tv = binding.tvFluidFullScreen ?: return null
                    val logView = binding.rvTerminalLog
                    val w = when {
                        tv.width > 0 -> tv.width - tv.paddingLeft - tv.paddingRight
                        logView.width > 0 -> logView.width
                        else -> resources.displayMetrics.widthPixels - 32.dpToPx()
                    }
                    val h = when {
                        tv.height > 0 -> tv.height - tv.paddingTop - tv.paddingBottom
                        logView.height > 0 -> logView.height
                        else -> (resources.displayMetrics.heightPixels * 0.45f).toInt()
                    }
                    val charW = tv.paint.measureText("M").coerceAtLeast(10f)
                    val lineH = tv.lineHeight.takeIf { it > 0 }?.toFloat() ?: (tv.textSize * 1.15f).coerceAtLeast(16f)
                    val cols = (w / charW).toInt().coerceIn(24, 96)
                    val rows = (h / lineH).toInt().coerceIn(10, 72)
                    return cols to rows
                }
            }
        )

        binding.tvFluidFullScreen?.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    val w = v.width.coerceAtLeast(1).toFloat()
                    val h = v.height.coerceAtLeast(1).toFloat()
                    terminalCommandHandler?.injectFluidTouch(event.x / w, event.y / h)
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (terminalCommandHandler?.isTetrisRunning() != true) {
                        val w = v.width.coerceAtLeast(1).toFloat()
                        val h = v.height.coerceAtLeast(1).toFloat()
                        terminalCommandHandler?.injectFluidTouch(event.x / w, event.y / h)
                    }
                    true
                }
                else -> false
            }
        }

        // Warm up the contact cache in background immediately after terminal init
        // so the first "wa" / "call" suggestion is instant instead of blocking main thread
        terminalCommandHandler?.preloadContactsAsync()
        if (isResumed) {
            terminalCommandHandler?.setTerminalResumed(true)
        }

        binding.etTerminalInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_NULL) {
                val command = binding.etTerminalInput.text.toString()
                if (command.isNotBlank()) {
                    terminalCommandHandler?.execute(command)
                    binding.etTerminalInput.setText("")
                }
                true
            } else {
                false
            }
        }

        binding.etTerminalInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                terminalCommandHandler?.notifyUserActivity()
                // Debounce: cancel any pending refresh and schedule a new one after 25ms
                suggestionDebounceHandler.removeCallbacks(suggestionDebounceRunnable)
                suggestionDebounceHandler.postDelayed(suggestionDebounceRunnable, 25L)
            }
            override fun afterTextChanged(s: Editable?) {
                if (s != null && terminalCommandHandler?.isInteractiveGameRunning() == true) {
                    val spaceIdx = s.indexOf(' ')
                    if (spaceIdx >= 0) {
                        s.delete(spaceIdx, spaceIdx + 1)
                        terminalCommandHandler?.handleGameSpaceAction()
                    }
                }
            }
        })

        terminalKeyboardView = TerminalKeyboardView(
            rootView = binding.includedKeyboard.llKeyboardRoot,
            onSendInput = { text ->
                if (text == " " && terminalCommandHandler?.handleGameSpaceAction() == true) {
                    return@TerminalKeyboardView
                }
                val start = binding.etTerminalInput.selectionStart.coerceAtLeast(0)
                val end = binding.etTerminalInput.selectionEnd.coerceAtLeast(0)
                binding.etTerminalInput.text.replace(kotlin.math.min(start, end), kotlin.math.max(start, end), text)
            },
            onSendBackspace = {
                val start = binding.etTerminalInput.selectionStart
                val end = binding.etTerminalInput.selectionEnd
                if (start != end) {
                    binding.etTerminalInput.text.delete(kotlin.math.min(start, end), kotlin.math.max(start, end))
                } else if (start > 0) {
                    binding.etTerminalInput.text.delete(start - 1, start)
                }
            },
            onEnterPressed = {
                val command = binding.etTerminalInput.text.toString()
                if (command.isNotBlank()) {
                    terminalCommandHandler?.execute(command)
                    binding.etTerminalInput.setText("")
                }
            },
            onTabPressed = {
                val query = binding.etTerminalInput.text.toString()
                val suggestions = terminalCommandHandler?.getSuggestions(query) ?: emptyList()
                if (suggestions.isNotEmpty()) {
                    val first = suggestions[0]
                    if (first.executeImmediately) {
                        terminalCommandHandler?.execute(first.commandToFill)
                        binding.etTerminalInput.setText("")
                    } else {
                        binding.etTerminalInput.setText(first.commandToFill)
                        binding.etTerminalInput.setSelection(first.commandToFill.length)
                    }
                }
            },
            onAppsPressed = {
                terminalCommandHandler?.execute("apps")
            },
            onCtrlCPressed = {
                terminalCommandHandler?.sendCtrlC()
            },
            onCtrlKeyPressed = { char ->
                when (char.lowercaseChar()) {
                    'c' -> terminalCommandHandler?.sendCtrlC()
                    'l' -> terminalLogAdapter?.clear()
                    'u' -> binding.etTerminalInput.setText("")
                    'd' -> {
                        if (binding.etTerminalInput.text.isNullOrEmpty()) {
                            prefs.terminalMode = false
                            populateHomeScreen(true)
                        } else {
                            binding.etTerminalInput.setText("")
                        }
                    }
                }
            },
            onUpPressed = {
                if (terminalCommandHandler?.handleGameUpAction() != true) {
                    terminalCommandHandler?.getPreviousCommand()?.let {
                        binding.etTerminalInput.setText(it)
                        binding.etTerminalInput.setSelection(it.length)
                    }
                }
            },
            onDownPressed = {
                if (terminalCommandHandler?.handleGameDownAction() != true) {
                    terminalCommandHandler?.getNextCommand()?.let {
                        binding.etTerminalInput.setText(it)
                        binding.etTerminalInput.setSelection(it.length)
                    }
                }
            },
            onLeftPressed = {
                if (terminalCommandHandler?.handleGameNudge(-0.08f) != true) {
                    val pos = (binding.etTerminalInput.selectionStart - 1).coerceAtLeast(0)
                    binding.etTerminalInput.setSelection(pos)
                }
            },
            onRightPressed = {
                if (terminalCommandHandler?.handleGameNudge(0.08f) != true) {
                    val pos = (binding.etTerminalInput.selectionStart + 1).coerceAtMost(binding.etTerminalInput.text?.length ?: 0)
                    binding.etTerminalInput.setSelection(pos)
                }
            },
            onEscPressed = {
                if (terminalCommandHandler?.isLiveStatsRunning() == true) {
                    terminalCommandHandler?.stopLiveStats()
                } else if (terminalCommandHandler?.isHackAnimRunning() == true) {
                    terminalCommandHandler?.stopHackAnim()
                } else if (terminalCommandHandler?.isTimerRunning() == true) {
                    terminalCommandHandler?.stopTerminalTimer()
                } else {
                    val mpRoot = binding.includedMusicPlayer?.llMusicPlayerRoot
                    if (mpRoot != null && mpRoot.visibility == View.VISIBLE) {
                        mpRoot.visibility = View.GONE
                        terminalLogAdapter?.addItem(TerminalLogItem("♫ Music playing in background. Type 'music' to return.", TerminalItemType.BANNER))
                        binding.rvTerminalLog.scrollToPosition(terminalLogAdapter?.itemCount?.minus(1) ?: 0)
                    } else {
                        binding.etTerminalInput.setText("")
                    }
                }
            },
            onKeyLongPressed = { key ->
                val app = terminalCommandHandler?.getKeycapApp(key)
                if (app != null) {
                    requireActivity().runOnUiThread {
                        terminalCommandHandler?.logKeycapLaunch(key, app)
                        viewModel.selectedApp(app, Constants.FLAG_LAUNCH_APP)
                    }
                    true
                } else {
                    false
                }
            }
        )

        // Top Bar: Clock, Date, Mode Toggle
        binding.tcTerminalClock.setOnClickListener { openClockApp() }
        binding.tcTerminalDate.setOnClickListener { openCalendarApp() }
        binding.btnToggleMode.setOnClickListener {
            prefs.terminalMode = false
            populateHomeScreen(true)
        }

        // Top Bar: System Stats (CPU / GPU / RAM / Device Usage) Bar on left of the time
        var lastStats: app.olauncher.ui.terminal.SystemStats? = null
        systemStatsMonitor = app.olauncher.ui.terminal.SystemStatsMonitor(requireContext(), activity?.window) { stats ->
            if (isAdded && stats != lastStats) {
                val prev = lastStats
                lastStats = stats
                if (prev == null || stats.cpuPercent != prev.cpuPercent) {
                    binding.tvStatCpu?.text = "${stats.cpuPercent}%"
                    binding.pbStatCpu?.progress = stats.cpuPercent
                }
                if (prev == null || stats.gpuPercent != prev.gpuPercent) {
                    binding.tvStatGpu?.text = "${stats.gpuPercent}%"
                    binding.pbStatGpu?.progress = stats.gpuPercent
                }
                if (prev == null || stats.ramPercent != prev.ramPercent) {
                    binding.tvStatRam?.text = "${stats.ramPercent}%"
                    binding.pbStatRam?.progress = stats.ramPercent
                }
                if (prev == null || stats.deviceUsage != prev.deviceUsage || stats.deviceUsagePercent != prev.deviceUsagePercent) {
                    binding.tvStatUsage?.text = stats.deviceUsage
                    binding.pbStatUsage?.progress = stats.deviceUsagePercent
                }
            }
        }
        systemStatsMonitor?.start()

        binding.llSystemStatsBox?.setOnClickListener {
            terminalCommandHandler?.execute("stats")
        }

        updateTerminalKeyboardVisibility(prefs.terminalKeyboardVisible)
        setupMusicPlayerUI()

        binding.btnToggleKeyboard.setOnClickListener {
            prefs.terminalKeyboardVisible = !prefs.terminalKeyboardVisible
            updateTerminalKeyboardVisibility(prefs.terminalKeyboardVisible)
        }

        binding.tvTerminalPrompt.setOnLongClickListener {
            try {
                findNavController().navigate(R.id.action_mainFragment_to_settingsFragment)
            } catch (e: Exception) {
                e.printStackTrace()
            }
            true
        }

        binding.terminalLayout.setOnClickListener {
            binding.etTerminalInput.requestFocus()
            if (!prefs.terminalKeyboardVisible) {
                binding.etTerminalInput.showKeyboard()
            }
        }

        refreshSuggestionsAsync()

        ViewCompat.setOnApplyWindowInsetsListener(binding.terminalLayout) { _, windowInsets ->
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val imeVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime())
            val imeBottom = if (imeVisible || ime.bottom > 0) ime.bottom else 0
            updateTerminalInsets(imeBottom)
            windowInsets
        }

        terminalGlobalLayoutListener?.let {
            binding.terminalLayout.viewTreeObserver.removeOnGlobalLayoutListener(it)
        }
        terminalGlobalLayoutListener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            updateTerminalInsets()
        }
        binding.terminalLayout.viewTreeObserver.addOnGlobalLayoutListener(terminalGlobalLayoutListener)

        if (!isReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction("app.olauncher.RUN_TERMINAL_COMMAND")
                addAction(TerminalNotificationListenerService.ACTION_TERMINAL_NOTIFICATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requireContext().registerReceiver(terminalBroadcastReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                requireContext().registerReceiver(terminalBroadcastReceiver, filter)
            }
            isReceiverRegistered = true
        }
    }

    private fun handleIncomingTerminalNotification(record: TerminalNotificationListenerService.NotificationRecord) {
        if (!prefs.terminalNotificationsEnabled) return
        val rawKey = "${record.packageName}:${record.title}:${record.text}"
        val now = System.currentTimeMillis()
        if (rawKey == lastLoggedNotificationMsg && (now - lastLoggedNotificationTime) < 5_000L) {
            return
        }
        lastLoggedNotificationMsg = rawKey
        lastLoggedNotificationTime = now

        terminalCommandHandler?.addNotification(record)
    }

    private fun updateTerminalKeyboardVisibility(visible: Boolean) {
        if (_binding == null) return
        binding.includedKeyboard.llKeyboardRoot.visibility = if (visible) View.VISIBLE else View.GONE
        binding.btnToggleKeyboard.text = if (visible) "[KB]" else "[kb]"
        binding.etTerminalInput.showSoftInputOnFocus = !visible
        if (visible) {
            binding.etTerminalInput.hideKeyboard()
        } else {
            binding.etTerminalInput.requestFocus()
            binding.etTerminalInput.showKeyboard()
        }
        updateTerminalInsets()
    }

    private fun refreshSuggestions() {
        // Immediate synchronous refresh — used for pinned-app updates and direct calls
        if (!isTerminalInitialized) return
        val query = binding.etTerminalInput.text?.toString() ?: ""
        val suggestions = terminalCommandHandler?.getSuggestions(query) ?: emptyList()
        terminalSuggestionAdapter?.setSuggestions(suggestions)
        binding.rvTerminalSuggestions.visibility = if (suggestions.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun refreshSuggestionsAsync() {
        // Async version — runs getSuggestions() off the main thread to avoid typing lag
        if (!isTerminalInitialized) return
        val query = binding.etTerminalInput.text?.toString() ?: ""
        suggestionExecutor.execute {
            val suggestions = terminalCommandHandler?.getSuggestions(query) ?: emptyList()
            activity?.runOnUiThread {
                if (isAdded) {
                    terminalSuggestionAdapter?.setSuggestions(suggestions)
                    binding.rvTerminalSuggestions.visibility =
                        if (suggestions.isNotEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun showPinAppDialog() {
        val apps = installedAppsList.sortedBy { it.appLabel.lowercase() }
        if (apps.isEmpty()) {
            Toast.makeText(requireContext(), "No apps available yet", Toast.LENGTH_SHORT).show()
            return
        }
        val appNames = apps.map { it.appLabel }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle("Add App to Suggestion Bar")
            .setItems(appNames) { _, which ->
                val selected = apps[which]
                terminalCommandHandler?.pinApp(selected.appLabel)
                refreshSuggestionsAsync()
                Toast.makeText(requireContext(), "Pinned ${selected.appLabel}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun applyTerminalTheme(theme: TerminalTheme) {
        terminalLogAdapter?.setTheme(theme)
        terminalSuggestionAdapter?.setTheme(theme)
        terminalKeyboardView?.applyTheme(theme)
        val terminalBgColor = if (prefs.terminalWallpaper) {
            val overlayAlpha = ((100 - prefs.terminalWallpaperOpacity.coerceIn(0, 100)) * 255 / 100)
            androidx.core.graphics.ColorUtils.setAlphaComponent(theme.bgColor, overlayAlpha)
        } else {
            theme.bgColor
        }
        binding.terminalLayout.setBackgroundColor(terminalBgColor)
        binding.tcTerminalClock.setTextColor(theme.accentColor)
        binding.tcTerminalDate.setTextColor(theme.secondaryColor)
        binding.btnToggleMode.setTextColor(theme.promptColor)

        // System Stats Box Theme Styling
        val boxBg = binding.llSystemStatsBox?.background?.mutate() as? android.graphics.drawable.GradientDrawable
        val strokeWidth = (1 * resources.displayMetrics.density).toInt().coerceAtLeast(1)
        boxBg?.setStroke(strokeWidth, theme.secondaryColor)

        val trackColor = (theme.secondaryColor and 0x00FFFFFF) or (0x33 shl 24)
        val trackCsl = android.content.res.ColorStateList.valueOf(trackColor)

        binding.tvLabelCpu?.setTextColor(theme.accentColor)
        binding.tvStatCpu?.setTextColor(theme.accentColor)
        binding.pbStatCpu?.progressTintList = android.content.res.ColorStateList.valueOf(theme.accentColor)
        binding.pbStatCpu?.progressBackgroundTintList = trackCsl

        binding.tvLabelGpu?.setTextColor(theme.promptColor)
        binding.tvStatGpu?.setTextColor(theme.promptColor)
        binding.pbStatGpu?.progressTintList = android.content.res.ColorStateList.valueOf(theme.promptColor)
        binding.pbStatGpu?.progressBackgroundTintList = trackCsl

        binding.tvLabelRam?.setTextColor(theme.textColor)
        binding.tvStatRam?.setTextColor(theme.textColor)
        binding.pbStatRam?.progressTintList = android.content.res.ColorStateList.valueOf(theme.textColor)
        binding.pbStatRam?.progressBackgroundTintList = trackCsl

        binding.tvLabelUsage?.setTextColor(theme.errorColor)
        binding.tvStatUsage?.setTextColor(theme.errorColor)
        binding.pbStatUsage?.progressTintList = android.content.res.ColorStateList.valueOf(theme.errorColor)
        val redTrackColor = (theme.errorColor and 0x00FFFFFF) or (0x33 shl 24)
        binding.pbStatUsage?.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(redTrackColor)
        binding.tvTerminalPrompt.text = terminalCommandHandler?.getPromptText() ?: "naim@android:$ "
        binding.etTerminalInput.setTextColor(theme.textColor)
        binding.etTerminalInput.setHintTextColor(theme.secondaryColor)
        binding.btnToggleKeyboard.setTextColor(theme.accentColor)

        val typeface = theme.resolveTypeface(requireContext(), prefs.terminalFont)
        val fontSizeSp = prefs.terminalFontSize
        val fontDarkness = prefs.terminalFontDarkness
        val fontBold = prefs.terminalFontBold
        val fontShadow = prefs.terminalFontShadow
        val fontStyle = if (fontBold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
        fun dim(c: Int) = TerminalTheme.applyFontDarkness(c, fontDarkness)
        terminalLogAdapter?.setFont(prefs.terminalFont, fontSizeSp, fontDarkness, fontBold, fontShadow)
        terminalSuggestionAdapter?.setFont(prefs.terminalFont, fontSizeSp, fontDarkness, fontBold, fontShadow)
        binding.tcTerminalClock.setTextColor(dim(theme.accentColor))
        binding.tcTerminalDate.setTextColor(dim(theme.secondaryColor))
        binding.btnToggleMode.setTextColor(dim(theme.promptColor))
        binding.etTerminalInput.setTextColor(dim(theme.textColor))
        binding.etTerminalInput.setHintTextColor(dim(theme.secondaryColor))
        binding.btnToggleKeyboard.setTextColor(dim(theme.accentColor))
        binding.tcTerminalClock.typeface = typeface
        binding.tcTerminalDate.typeface = typeface
        binding.btnToggleMode.typeface = typeface
        binding.tvTerminalPrompt.setTypeface(typeface, fontStyle)
        binding.tvTerminalPrompt.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, (fontSizeSp + 1).toFloat())
        binding.etTerminalInput.setTypeface(typeface, fontStyle)
        binding.etTerminalInput.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, (fontSizeSp + 1).toFloat())
        binding.btnToggleKeyboard.typeface = typeface
        TerminalTheme.applyTextShadow(binding.tcTerminalClock, fontShadow)
        TerminalTheme.applyTextShadow(binding.tcTerminalDate, fontShadow)
        TerminalTheme.applyTextShadow(binding.btnToggleMode, fontShadow)
        TerminalTheme.applyTextShadow(binding.tvTerminalPrompt, fontShadow)
        TerminalTheme.applyTextShadow(binding.etTerminalInput, fontShadow)
        TerminalTheme.applyTextShadow(binding.btnToggleKeyboard, fontShadow)
        binding.tvLabelCpu?.typeface = typeface
        binding.tvStatCpu?.typeface = typeface
        binding.tvLabelGpu?.typeface = typeface
        binding.tvStatGpu?.typeface = typeface
        binding.tvLabelRam?.typeface = typeface
        binding.tvStatRam?.typeface = typeface
        binding.tvLabelUsage?.typeface = typeface
        binding.tvStatUsage?.typeface = typeface

        binding.includedMusicPlayer?.let { mp ->
            mp.llMusicPlayerRoot.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            mp.tvMusicHeaderTitle.typeface = typeface
            mp.btnMusicEsc.typeface = typeface
            mp.tvMusicTitle.typeface = typeface
            mp.tvMusicArtist.typeface = typeface
            mp.tvMusicSoundWave.typeface = typeface
            mp.tvMusicTimeElapsed.typeface = typeface
            mp.tvMusicTimeTotal.typeface = typeface
            mp.btnMusicPrev.typeface = typeface
            mp.btnMusicPlayPause.typeface = typeface
            mp.btnMusicNext.typeface = typeface
            mp.btnMusicLoop.typeface = typeface
            mp.btnMusicShuffle.typeface = typeface
            mp.btnMusicFolder.typeface = typeface
            mp.tvMusicStatusTip.typeface = typeface
            mp.tvMusicHeaderTitle.setTextColor(theme.accentColor)
            mp.btnMusicEsc.setTextColor(theme.promptColor)
            mp.tvMusicTitle.setTextColor(theme.textColor)
            mp.tvMusicArtist.setTextColor(theme.secondaryColor)
            mp.tvMusicSoundWave.setTextColor(theme.promptColor)
            mp.tvMusicTimeElapsed.setTextColor(theme.secondaryColor)
            mp.tvMusicTimeTotal.setTextColor(theme.secondaryColor)
            mp.btnMusicPrev.setTextColor(theme.accentColor)
            mp.btnMusicPlayPause.setTextColor(theme.promptColor)
            mp.btnMusicNext.setTextColor(theme.accentColor)
            mp.btnMusicLoop.setTextColor(theme.secondaryColor)
            mp.btnMusicShuffle.setTextColor(theme.secondaryColor)
            mp.btnMusicFolder.setTextColor(theme.secondaryColor)
            mp.tvMusicStatusTip.setTextColor(theme.secondaryColor)
        }
    }

    private fun showCustomColorPickerDialog(slotKey: String, slotLabel: String, currentHex: String) {
        val presets = listOf(
            "#000000" to "Pure Black",
            "#08141E" to "Kali Navy",
            "#0A0F0A" to "Matrix Dark",
            "#1A1B26" to "Tokyo Night",
            "#282A36" to "Dracula",
            "#FFFFFF" to "Pure White",
            "#E6F1F8" to "Ice White",
            "#00FF66" to "Matrix Green",
            "#50FA7B" to "Neon Mint",
            "#00D4FF" to "Electric Cyan",
            "#4DA6FF" to "Kali Blue",
            "#FF2E4C" to "Crimson Red",
            "#FF5555" to "Coral Red",
            "#FFB000" to "Retro Amber",
            "#FFD700" to "Gold",
            "#BD93F9" to "Purple",
            "#FF79C6" to "Hot Pink",
            "#6272A4" to "Slate Dim"
        )
        val container = android.widget.LinearLayout(requireContext()).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(40, 24, 40, 8)
        }
        val hexInput = EditText(requireContext()).apply {
            setText(currentHex)
            hint = "#RRGGBB"
            setSelection(text.length)
        }
        container.addView(hexInput)

        val grid = android.widget.GridLayout(requireContext()).apply {
            columnCount = 6
            setPadding(0, 20, 0, 8)
        }
        var dialogRef: AlertDialog? = null
        val sizePx = (40 * resources.displayMetrics.density).toInt()
        val marginPx = (4 * resources.displayMetrics.density).toInt()
        for ((hex, _) in presets) {
            val swatch = View(requireContext()).apply {
                val bg = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 12f
                    setColor(android.graphics.Color.parseColor(hex))
                    setStroke(2, android.graphics.Color.GRAY)
                }
                background = bg
                layoutParams = android.widget.GridLayout.LayoutParams().apply {
                    width = sizePx
                    height = sizePx
                    setMargins(marginPx, marginPx, marginPx, marginPx)
                }
                setOnClickListener {
                    terminalCommandHandler?.setCustomColorSlot(slotKey, hex)
                    dialogRef?.dismiss()
                }
            }
            grid.addView(swatch)
        }
        container.addView(grid)

        dialogRef = AlertDialog.Builder(requireContext())
            .setTitle("Pick $slotLabel Color")
            .setView(container)
            .setPositiveButton("Apply Hex") { _, _ ->
                val typed = hexInput.text.toString().trim()
                if (typed.isNotEmpty()) {
                    terminalCommandHandler?.setCustomColorSlot(slotKey, typed)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogRef.show()
    }

    private fun setupMusicPlayerUI() {
        val musicMgr = TerminalMusicManager.getInstance(requireContext())
        val mp = binding.includedMusicPlayer ?: return

        mp.btnMusicEsc.setOnClickListener {
            mp.llMusicPlayerRoot.visibility = View.GONE
            terminalLogAdapter?.addItem(TerminalLogItem("♫ Music playing in background. Type 'music' to return.", TerminalItemType.BANNER))
            binding.rvTerminalLog.scrollToPosition(terminalLogAdapter?.itemCount?.minus(1) ?: 0)
        }

        mp.btnMusicPlayPause.setOnClickListener {
            musicMgr.togglePlayPause()
        }

        mp.btnMusicPrev.setOnClickListener {
            musicMgr.playPrev()
        }

        mp.btnMusicNext.setOnClickListener {
            musicMgr.playNext()
        }

        mp.btnMusicLoop.setOnClickListener {
            val mode = musicMgr.cycleLoopMode()
            mp.btnMusicLoop.text = when (mode) {
                1 -> "[🔁 ALL]"
                2 -> "[🔂 ONE]"
                else -> "[➡️ OFF]"
            }
        }

        mp.btnMusicShuffle.setOnClickListener {
            musicMgr.isShuffle = !musicMgr.isShuffle
            mp.btnMusicShuffle.text = if (musicMgr.isShuffle) "[🔀 ON]" else "[🔀 OFF]"
        }

        mp.btnMusicFolder.setOnClickListener {
            showMusicFolderSelectionDialog()
        }

        mp.sbMusicProgress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val track = musicMgr.getCurrentTrack()
                    if (track != null && track.durationMs > 0) {
                        val seekMs = (progress / 1000f * track.durationMs).toLong()
                        mp.tvMusicTimeElapsed.text = formatDuration(seekMs)
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val track = musicMgr.getCurrentTrack()
                if (seekBar != null && track != null && track.durationMs > 0) {
                    val seekMs = (seekBar.progress / 1000f * track.durationMs).toLong()
                    musicMgr.seekTo(seekMs)
                }
            }
        })

        musicMgr.addListener(object : TerminalMusicManager.MusicListener {
            override fun onTrackChanged(track: MusicTrack?, isPlaying: Boolean) {
                activity?.runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    val isMusicolet = musicMgr.backend == TerminalMusicManager.MusicBackend.MUSICOLET
                    mp.tvMusicHeaderTitle.text = if (isMusicolet) "♫ MUSICOLET PLAYER" else "♫ TERMINAL MUSIC PLAYER"
                    if (track != null) {
                        if (isMusicolet) {
                            mp.tvMusicTitle.text = track.title
                            mp.tvMusicArtist.text = "${track.artist} • [Musicolet]"
                        } else {
                            val currIdx = musicMgr.getCurrentIndex() + 1
                            val total = musicMgr.getPlaylist().size
                            mp.tvMusicTitle.text = "$currIdx. ${track.title}"
                            mp.tvMusicArtist.text = "${track.artist} • [$currIdx/$total]"
                        }
                        mp.tvMusicTimeTotal.text = formatDuration(track.durationMs)
                    } else {
                        mp.tvMusicTitle.text = "No Track Loaded"
                        mp.tvMusicArtist.text = if (isMusicolet) "Open Musicolet or tap Play" else "Select folder or type 'music play'"
                        mp.tvMusicTimeElapsed.text = "00:00"
                        mp.tvMusicTimeTotal.text = "00:00"
                        mp.sbMusicProgress.progress = 0
                    }
                    mp.btnMusicPlayPause.text = if (isPlaying) "[⏸ PAUSE]" else "[▶ PLAY]"
                }
            }

            override fun onPlaybackStateChanged(isPlaying: Boolean) {
                activity?.runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    mp.btnMusicPlayPause.text = if (isPlaying) "[⏸ PAUSE]" else "[▶ PLAY]"
                    if (!isPlaying) {
                        mp.tvMusicSoundWave.text = " ▂▃▅▆▇█▇▆▅▃▂ ▄▆█▇▅▃▂ "
                    }
                }
            }

            override fun onProgressUpdate(positionMs: Long, durationMs: Long) {
                activity?.runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    mp.tvMusicTimeElapsed.text = formatDuration(positionMs)
                    if (durationMs > 0) {
                        mp.tvMusicTimeTotal.text = formatDuration(durationMs)
                        val ratio = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                        mp.sbMusicProgress.progress = (ratio * 1000).toInt()
                    }
                }
            }

            override fun onSoundWaveUpdate(waveFrame: String) {
                activity?.runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    mp.tvMusicSoundWave.text = waveFrame
                }
            }

            override fun onFolderScanned(trackCount: Int, folderPath: String) {
                activity?.runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    if (musicMgr.backend == TerminalMusicManager.MusicBackend.STANDALONE && musicMgr.getCurrentTrack() == null) {
                        mp.tvMusicArtist.text = "$trackCount tracks found in $folderPath"
                    }
                }
            }
        })
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = ms / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        return String.format(Locale.getDefault(), "%02d:%02d", min, sec)
    }

    private fun resolveTreeUriToPath(uri: Uri): String {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            if (docId.contains(":")) {
                val parts = docId.split(":", limit = 2)
                val volume = parts[0]
                val subPath = if (parts.size > 1) parts[1].trimStart('/') else ""
                if (volume.equals("primary", ignoreCase = true)) {
                    "/storage/emulated/0" + if (subPath.isNotEmpty()) "/$subPath" else ""
                } else {
                    "/storage/$volume" + if (subPath.isNotEmpty()) "/$subPath" else ""
                }
            } else {
                "/storage/emulated/0/$docId"
            }
        } catch (e: Exception) {
            "/storage/emulated/0/Music"
        }
    }

    private fun showMusicFolderSelectionDialog() {
        requestAudioPermissionIfNeeded()
        val musicMgr = TerminalMusicManager.getInstance(requireContext())
        val optionsList = mutableListOf<String>()
        val actionsList = mutableListOf<() -> Unit>()

        if (musicMgr.isMusicoletInstalled()) {
            val isMusicolet = musicMgr.backend == TerminalMusicManager.MusicBackend.MUSICOLET
            optionsList.add("🎵 Open Musicolet App")
            actionsList.add {
                musicMgr.openMusicoletApp(requireContext())
            }

            val toggleBackendLabel = if (isMusicolet) {
                "🔄 Switch to Standalone Local Player"
            } else {
                "🔄 Switch to Musicolet Backend"
            }
            optionsList.add(toggleBackendLabel)
            actionsList.add {
                val newBackend = if (isMusicolet) TerminalMusicManager.MusicBackend.STANDALONE else TerminalMusicManager.MusicBackend.MUSICOLET
                musicMgr.backend = newBackend
                val name = if (newBackend == TerminalMusicManager.MusicBackend.MUSICOLET) "Musicolet" else "Standalone Local Player"
                terminalLogAdapter?.addItem(TerminalLogItem("♫ Music backend switched to: $name", TerminalItemType.SUCCESS))
                binding.rvTerminalLog.scrollToPosition(terminalLogAdapter?.itemCount?.minus(1) ?: 0)
            }
        }

        val discovered = musicMgr.discoverAudioFolders()
        for (df in discovered.take(4)) {
            val isCurrent = df.path == musicMgr.currentFolder && musicMgr.backend == TerminalMusicManager.MusicBackend.STANDALONE
            val marker = if (isCurrent) "✓ " else ""
            optionsList.add("$marker${df.name} (${df.trackCount} tracks)")
            actionsList.add {
                musicMgr.backend = TerminalMusicManager.MusicBackend.STANDALONE
                val count = musicMgr.scanMusicFolder(df.path)
                musicMgr.currentFolder = df.path
                terminalLogAdapter?.addItem(TerminalLogItem("♫ Music folder set to: ${df.path} (Found $count tracks)", TerminalItemType.SUCCESS))
                binding.rvTerminalLog.scrollToPosition(terminalLogAdapter?.itemCount?.minus(1) ?: 0)
            }
        }

        optionsList.add("📁 Browse Folders... (System File Picker)")
        actionsList.add {
            try {
                selectMusicFolderLauncher.launch(null)
            } catch (e: Exception) {
                Toast.makeText(requireContext(), "Could not open folder picker: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        optionsList.add("✏️ Custom Path (Type in dialog)")
        actionsList.add {
            showCustomFolderInputDialog()
        }

        AlertDialog.Builder(requireContext())
            .setTitle("Music Options & Folders")
            .setItems(optionsList.toTypedArray()) { _, which ->
                actionsList.getOrNull(which)?.invoke()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showCustomFolderInputDialog() {
        val musicMgr = TerminalMusicManager.getInstance(requireContext())
        val input = EditText(requireContext()).apply {
            setText(musicMgr.currentFolder)
            setSelection(text.length)
        }
        AlertDialog.Builder(requireContext())
            .setTitle("Enter Music Folder Path")
            .setView(input)
            .setPositiveButton("Set") { _, _ ->
                val path = input.text.toString().trim()
                if (path.isNotEmpty()) {
                    val count = musicMgr.scanMusicFolder(path)
                    musicMgr.currentFolder = path
                    terminalLogAdapter?.addItem(TerminalLogItem("♫ Music folder set to: $path (Found $count tracks)", TerminalItemType.SUCCESS))
                    binding.rvTerminalLog.scrollToPosition(terminalLogAdapter?.itemCount?.minus(1) ?: 0)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1002) {
            refreshSuggestionsAsync()
        }
    }

    override fun onDestroyView() {
        terminalGlobalLayoutListener?.let { listener ->
            try {
                if (_binding != null && binding.terminalLayout.viewTreeObserver.isAlive) {
                    binding.terminalLayout.viewTreeObserver.removeOnGlobalLayoutListener(listener)
                }
            } catch (e: Exception) {
                // ignore
            }
            terminalGlobalLayoutListener = null
        }
        systemStatsMonitor?.stop()
        systemStatsMonitor = null
        TerminalNotificationListenerService.liveNotificationCallback = null
        if (isReceiverRegistered) {
            try {
                requireContext().unregisterReceiver(terminalBroadcastReceiver)
            } catch (e: Exception) {
                // ignore
            }
            isReceiverRegistered = false
        }
        suggestionDebounceHandler.removeCallbacksAndMessages(null)
        terminalCommandHandler?.destroy()
        super.onDestroyView()
        isTerminalInitialized = false
        _binding = null
    }
}