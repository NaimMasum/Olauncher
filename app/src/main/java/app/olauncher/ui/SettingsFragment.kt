package app.olauncher.ui

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import org.json.JSONArray
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.NotificationManagerCompat
import androidx.core.os.bundleOf
import androidx.activity.result.contract.ActivityResultContracts
import android.provider.DocumentsContract
import android.widget.EditText
import app.olauncher.service.TerminalMusicManager
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.findNavController
import app.olauncher.BuildConfig
import app.olauncher.MainViewModel
import app.olauncher.R
import app.olauncher.data.AppModel
import app.olauncher.data.Constants
import app.olauncher.data.Prefs
import app.olauncher.databinding.DialogTextSizeBinding
import app.olauncher.databinding.FragmentSettingsBinding
import app.olauncher.helper.appUsagePermissionGranted
import app.olauncher.helper.createDialog
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.hideStatusBar
import app.olauncher.helper.isAccessServiceEnabled
import app.olauncher.helper.isDarkThemeOn
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isOlauncherDefault
import app.olauncher.helper.isTablet
import app.olauncher.helper.openAppInfo
import app.olauncher.helper.openUrl
import app.olauncher.helper.rateApp
import app.olauncher.helper.setPlainWallpaper
import app.olauncher.helper.shareApp
import app.olauncher.helper.OlDialog
import app.olauncher.helper.showPopupMenu
import app.olauncher.helper.showStatusBar
import app.olauncher.helper.showToast
import app.olauncher.listener.DeviceAdmin
import app.olauncher.ui.terminal.TerminalTheme

class SettingsFragment : BaseFragment(), View.OnClickListener, View.OnLongClickListener {

    private lateinit var prefs: Prefs
    private lateinit var viewModel: MainViewModel
    private lateinit var deviceManager: DevicePolicyManager
    private lateinit var componentName: ComponentName

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!
    private val showPentastic = System.currentTimeMillis() % 2 == 0L
    private var dialog: OlDialog? = null

    private val selectMusicFolderSettingsLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
            val path = try {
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
            prefs.terminalMusicFolder = path
            TerminalMusicManager.getInstance(requireContext()).currentFolder = path
            populateTerminalMusicFolder()
            requireContext().showToast("Music folder updated")
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = Prefs(requireContext())
        viewModel = activity?.run {
            ViewModelProvider(this)[MainViewModel::class.java]
        } ?: throw Exception("Invalid Activity")
        viewModel.isOlauncherDefault()

        deviceManager = requireContext().getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        componentName = ComponentName(requireContext(), DeviceAdmin::class.java)
        checkAdminPermission()

        binding.homeAppsNum.text = prefs.homeAppsNum.toString()
        populateLauncherMode()
        populateTerminalTheme()
        populateProMessage()
        populateKeyboardText()
        populateScreenTimeOnOff()
        populateLockSettings()
        // Home button for recents feature disabled
        // populateHomeButtonRecents()
        populateWallpaperText()
        populateAppThemeText()
        populateTextSize()
        populateBoldFont()
        populateAlignment()
        populateStatusBar()
        populateDateTime()
        populateSwipeApps()
        populateActionHints()
        initClickListeners()
        initObservers()
    }

    override fun onResume() {
        super.onResume()
        if (prefs.terminalMode) {
            populateTerminalNotifications()
            populateTerminalNotificationApps()
        }
    }

    override fun onClick(view: View) {
        when (view.id) {
            R.id.tvLauncherMode -> toggleLauncherMode()
            R.id.tvTerminalTheme, R.id.flTerminalTheme -> showTerminalThemeMenu(view)
            R.id.tvTerminalWallpaper, R.id.flTerminalWallpaper -> toggleTerminalWallpaper()
            R.id.tvTerminalWallpaperOpacity, R.id.flTerminalWallpaperOpacity -> showTerminalWallpaperOpacityDialog()
            R.id.tvTerminalPinnedApps, R.id.flTerminalPinnedApps -> showManagePinnedAppsDialog()
            R.id.tvTerminalNotifications, R.id.flTerminalNotifications -> toggleTerminalNotifications()
            R.id.tvTerminalNotificationApps -> showNotificationAppsDialog()
            R.id.tvTerminalMusicFolder, R.id.flTerminalMusicFolder -> showMusicFolderDialog()
            R.id.olauncherHiddenApps -> showHiddenApps()
            R.id.moreFeatures -> viewModel.showDialog.postValue(Constants.Dialog.PRO_MESSAGE)
            R.id.screenTimeOnOff -> viewModel.showDialog.postValue(Constants.Dialog.DIGITAL_WELLBEING)
            R.id.appInfo -> openAppInfo(requireContext(), Process.myUserHandle(), BuildConfig.APPLICATION_ID)
            R.id.setLauncher -> viewModel.resetLauncherLiveData.call()
            R.id.toggleLock -> toggleLockMode()
            // Home button for recents feature disabled
            // R.id.homeButtonRecents -> toggleHomeButtonRecents()
            R.id.autoShowKeyboard -> toggleKeyboardText()
            R.id.homeAppsNum -> showHomeAppsNumMenu(view)
            R.id.dailyWallpaperUrl -> requireContext().openUrl(prefs.dailyWallpaperUrl)
            R.id.dailyWallpaper -> toggleDailyWallpaperUpdate()
            R.id.alignment -> showAlignmentMenu(view)
            R.id.statusBar -> toggleStatusBar()
            R.id.dateTime -> showDateTimeMenu(view)
            R.id.appThemeText -> showAppThemeMenu(view, showSystem = false)
            R.id.textSizeValue -> showTextSizeDialog()
            R.id.boldFont -> toggleBoldFont()

            R.id.swipeLeftApp -> showAppListIfEnabled(Constants.FLAG_SET_SWIPE_LEFT_APP)
            R.id.swipeRightApp -> showAppListIfEnabled(Constants.FLAG_SET_SWIPE_RIGHT_APP)

            R.id.aboutOlauncher -> {
                prefs.aboutClicked = true
                requireContext().openUrl(Constants.URL_ABOUT_OLAUNCHER)
            }

            R.id.facebook -> requireContext().openUrl(Constants.URL_FACEBOOK)
            R.id.github -> requireContext().openUrl(Constants.URL_OLAUNCHER_GITHUB)
        }
    }

    override fun onLongClick(view: View): Boolean {
        when (view.id) {
            R.id.alignment -> {
                prefs.appLabelAlignment = prefs.homeAlignment
                findNavController().navigate(R.id.action_settingsFragment_to_appListFragment)
                requireContext().showToast(getString(R.string.alignment_changed))
            }

            R.id.dailyWallpaper -> removeWallpaper()
            R.id.appThemeText -> showAppThemeMenu(view, showSystem = true)
            R.id.swipeLeftApp -> toggleSwipeLeft()
            R.id.swipeRightApp -> toggleSwipeRight()
            R.id.toggleLock -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        return true
    }

    private fun initClickListeners() {
        binding.olauncherHiddenApps.setOnClickListener(this)
        binding.appInfo.setOnClickListener(this)
        binding.setLauncher.setOnClickListener(this)
        binding.aboutOlauncher.setOnClickListener(this)
        binding.moreFeatures.setOnClickListener(this)
        binding.autoShowKeyboard.setOnClickListener(this)
        binding.toggleLock.setOnClickListener(this)
        // Home button for recents feature disabled
        // binding.homeButtonRecents.setOnClickListener(this)
        binding.homeAppsNum.setOnClickListener(this)
        binding.screenTimeOnOff.setOnClickListener(this)
        binding.dailyWallpaperUrl.setOnClickListener(this)
        binding.dailyWallpaper.setOnClickListener(this)
        binding.alignment.setOnClickListener(this)
        binding.statusBar.setOnClickListener(this)
        binding.dateTime.setOnClickListener(this)
        binding.swipeLeftApp.setOnClickListener(this)
        binding.swipeRightApp.setOnClickListener(this)
        binding.appThemeText.setOnClickListener(this)
        binding.textSizeValue.setOnClickListener(this)
        binding.boldFont.setOnClickListener(this)
        binding.tvLauncherMode?.setOnClickListener(this)
        binding.tvTerminalTheme?.setOnClickListener(this)
        binding.flTerminalTheme?.setOnClickListener(this)
        binding.tvTerminalWallpaper?.setOnClickListener(this)
        binding.flTerminalWallpaper?.setOnClickListener(this)
        binding.tvTerminalWallpaperOpacity?.setOnClickListener(this)
        binding.flTerminalWallpaperOpacity?.setOnClickListener(this)
        binding.tvTerminalPinnedApps?.setOnClickListener(this)
        binding.flTerminalPinnedApps?.setOnClickListener(this)
        binding.tvTerminalNotifications?.setOnClickListener(this)
        binding.flTerminalNotifications?.setOnClickListener(this)
        binding.tvTerminalNotificationApps?.setOnClickListener(this)
        binding.tvTerminalMusicFolder?.setOnClickListener(this)
        binding.flTerminalMusicFolder?.setOnClickListener(this)

        binding.facebook.setOnClickListener(this)
        binding.github.setOnClickListener(this)

        binding.dailyWallpaper.setOnLongClickListener(this)
        binding.alignment.setOnLongClickListener(this)
        binding.appThemeText.setOnLongClickListener(this)
        binding.swipeLeftApp.setOnLongClickListener(this)
        binding.swipeRightApp.setOnLongClickListener(this)
        binding.toggleLock.setOnLongClickListener(this)
    }

    private fun initObservers() {
        if (prefs.firstSettingsOpen) {
            viewModel.showDialog.postValue(Constants.Dialog.ABOUT)
            prefs.firstSettingsOpen = false
        }
        viewModel.isOlauncherDefault.observe(viewLifecycleOwner) {
            if (it) {
                binding.setLauncher.text = getString(R.string.change_default_launcher)
                prefs.toShowHintCounter += 1
            }
        }
        viewModel.homeAppAlignment.observe(viewLifecycleOwner) {
            populateAlignment()
        }
        viewModel.updateSwipeApps.observe(viewLifecycleOwner) {
            populateSwipeApps()
        }
    }

    // Popup menus

    private fun showHomeAppsNumMenu(anchor: View) {
        anchor.showPopupMenu(
            configure = { menu ->
                for (num in 0..8) menu.add(Menu.NONE, num, num, num.toString())
            }
        ) { item -> updateHomeAppsNum(item.itemId) }
    }

    private fun showDateTimeMenu(anchor: View) {
        anchor.showPopupMenu(R.menu.date_time) { item ->
            when (item.itemId) {
                R.id.dateTimeOn -> toggleDateTime(Constants.DateTime.ON)
                R.id.dateTimeOff -> toggleDateTime(Constants.DateTime.OFF)
                R.id.dateOnly -> toggleDateTime(Constants.DateTime.DATE_ONLY)
            }
        }
    }

    private fun showAlignmentMenu(anchor: View) {
        anchor.showPopupMenu(
            R.menu.alignment,
            configure = { menu ->
                menu.findItem(R.id.alignmentBottom).setTitle(
                    if (prefs.homeBottomAlignment) R.string.bottom_on else R.string.bottom_off
                )
            }
        ) { item ->
            when (item.itemId) {
                R.id.alignmentLeft -> viewModel.updateHomeAlignment(Gravity.START)
                R.id.alignmentCenter -> viewModel.updateHomeAlignment(Gravity.CENTER)
                R.id.alignmentRight -> viewModel.updateHomeAlignment(Gravity.END)
                R.id.alignmentBottom -> updateHomeBottomAlignment()
            }
        }
    }

    // "System" stays hidden unless the row is long pressed
    private fun showAppThemeMenu(anchor: View, showSystem: Boolean) {
        anchor.showPopupMenu(
            R.menu.app_theme,
            configure = { menu -> menu.findItem(R.id.themeSystem).isVisible = showSystem }
        ) { item ->
            when (item.itemId) {
                R.id.themeLight -> updateTheme(AppCompatDelegate.MODE_NIGHT_NO)
                R.id.themeDark -> updateTheme(AppCompatDelegate.MODE_NIGHT_YES)
                R.id.themeSystem -> updateTheme(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            }
        }
    }

    // Dialogs

    private fun showDialog(newDialog: OlDialog) {
        dialog?.dismiss()
        dialog = newDialog
        newDialog.showRespectingStatusBar()
    }

    private fun showTextSizeDialog() {
        var stepper: DialogTextSizeBinding? = null
        val dialog = requireContext().createDialog(R.string.text_size, R.string.okay) { container ->
            DialogTextSizeBinding.inflate(layoutInflater, container, false).also { stepper = it }.root
        }
        stepper?.apply {
            textSizeCurrent.text = formatScale(pendingOrCurrentTextSizeScale())
            textSizeMinus.setOnClickListener { adjustTextSizePreview(-0.1f, this) }
            textSizePlus.setOnClickListener { adjustTextSizePreview(0.1f, this) }
        }
        dialog.setOnDismissListener { applyTextSizeScale() }
        showDialog(dialog)
    }

    // Prominent disclosure before sending the user to accessibility settings
    private fun showAccessibilityDialog() {
        val serviceEnabled = isAccessServiceEnabled(requireContext())
        showDialog(
            requireContext().createDialog(
                title = R.string.gestures,
                action = if (serviceEnabled) R.string.disable else R.string.enable,
                message = R.string.accessibility_disclosure,
                neutral = R.string.not_working,
                onNeutral = { requireContext().openUrl(Constants.URL_DOUBLE_TAP) },
                onAction = { openAccessibilityService() },
            )
        )
    }

    private fun toggleSwipeLeft() {
        prefs.swipeLeftEnabled = !prefs.swipeLeftEnabled
        if (prefs.swipeLeftEnabled) {
            binding.swipeLeftApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
            requireContext().showToast(getString(R.string.swipe_left_app_enabled))
        } else {
            binding.swipeLeftApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
            requireContext().showToast(getString(R.string.swipe_left_app_disabled))
        }
    }

    private fun toggleSwipeRight() {
        prefs.swipeRightEnabled = !prefs.swipeRightEnabled
        if (prefs.swipeRightEnabled) {
            binding.swipeRightApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
            requireContext().showToast(getString(R.string.swipe_right_app_enabled))
        } else {
            binding.swipeRightApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
            requireContext().showToast(getString(R.string.swipe_right_app_disabled))
        }
    }

    private fun toggleStatusBar() {
        prefs.showStatusBar = !prefs.showStatusBar
        populateStatusBar()
    }

    private fun populateStatusBar() {
        if (prefs.showStatusBar) {
            requireActivity().window.showStatusBar()
            binding.statusBar.text = getString(R.string.on)
        } else {
            requireActivity().window.hideStatusBar()
            binding.statusBar.text = getString(R.string.off)
        }
    }

    private fun toggleDateTime(selected: Int) {
        prefs.dateTimeVisibility = selected
        populateDateTime()
        viewModel.toggleDateTime()
    }

    private fun populateDateTime() {
        binding.dateTime.text = getString(
            when (prefs.dateTimeVisibility) {
                Constants.DateTime.DATE_ONLY -> R.string.date
                Constants.DateTime.ON -> R.string.on
                else -> R.string.off
            }
        )
    }

    private fun populateLauncherMode() {
        binding.tvLauncherMode?.text = if (prefs.terminalMode) {
            getString(R.string.mode_terminal)
        } else {
            getString(R.string.mode_classic)
        }
        binding.flTerminalTheme?.visibility = if (prefs.terminalMode) View.VISIBLE else View.GONE
        binding.flTerminalWallpaper?.visibility = if (prefs.terminalMode) View.VISIBLE else View.GONE
        binding.flTerminalWallpaperOpacity?.visibility = if (prefs.terminalMode && prefs.terminalWallpaper) View.VISIBLE else View.GONE
        binding.flTerminalPinnedApps?.visibility = if (prefs.terminalMode) View.VISIBLE else View.GONE
        binding.flTerminalNotifications?.visibility = if (prefs.terminalMode) View.VISIBLE else View.GONE
        binding.flTerminalNotificationApps?.visibility = if (prefs.terminalMode && prefs.terminalNotificationsEnabled) View.VISIBLE else View.GONE
        binding.flTerminalMusicFolder?.visibility = if (prefs.terminalMode) View.VISIBLE else View.GONE
        populateTerminalWallpaper()
        populateTerminalPinnedApps()
        populateTerminalNotifications()
        populateTerminalNotificationApps()
        populateTerminalMusicFolder()
    }

    private fun populateTerminalMusicFolder() {
        val folder = prefs.terminalMusicFolder
        val display = if (folder.length > 25) "..." + folder.takeLast(22) else folder
        binding.tvTerminalMusicFolder?.text = display
    }

    private fun showMusicFolderDialog() {
        val musicMgr = TerminalMusicManager.getInstance(requireContext())
        val discovered = musicMgr.discoverAudioFolders()
        val optionsList = mutableListOf<String>()
        val actionsList = mutableListOf<() -> Unit>()

        for (df in discovered.take(5)) {
            val isCurrent = df.path == prefs.terminalMusicFolder
            val marker = if (isCurrent) "✓ " else ""
            optionsList.add("$marker${df.name} (${df.trackCount} tracks)")
            actionsList.add {
                prefs.terminalMusicFolder = df.path
                musicMgr.currentFolder = df.path
                populateTerminalMusicFolder()
                requireContext().showToast("Music folder: ${df.name}")
            }
        }

        optionsList.add("📁 Browse Folders... (System File Picker)")
        actionsList.add {
            try {
                selectMusicFolderSettingsLauncher.launch(null)
            } catch (e: Exception) {
                requireContext().showToast("Could not open file picker")
            }
        }

        optionsList.add("✏️ Custom Path (Type in dialog)")
        actionsList.add {
            val input = EditText(requireContext()).apply {
                setText(prefs.terminalMusicFolder)
                setSelection(text.length)
            }
            AlertDialog.Builder(requireContext())
                .setTitle("Enter Music Folder Path")
                .setView(input)
                .setPositiveButton("Set") { _, _ ->
                    val path = input.text.toString().trim()
                    if (path.isNotEmpty()) {
                        prefs.terminalMusicFolder = path
                        musicMgr.currentFolder = path
                        populateTerminalMusicFolder()
                        requireContext().showToast("Music folder updated")
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        AlertDialog.Builder(requireContext())
            .setTitle("Select Music Folder")
            .setItems(optionsList.toTypedArray()) { _, which ->
                actionsList.getOrNull(which)?.invoke()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun isNotificationAccessGranted(): Boolean {
        return NotificationManagerCompat.getEnabledListenerPackages(requireContext())
            .contains(requireContext().packageName)
    }

    private fun populateTerminalNotifications() {
        binding.tvTerminalNotifications?.text = if (prefs.terminalNotificationsEnabled) "On" else "Off"
        binding.flTerminalNotificationApps?.visibility = if (prefs.terminalMode && prefs.terminalNotificationsEnabled) View.VISIBLE else View.GONE
    }

    private fun populateTerminalNotificationApps() {
        val count = prefs.terminalNotificationApps.size
        binding.tvTerminalNotificationApps?.text = if (count == 0) "All Apps" else "$count apps"
    }

    private fun toggleTerminalNotifications() {
        if (!prefs.terminalNotificationsEnabled) {
            if (!isNotificationAccessGranted()) {
                AlertDialog.Builder(requireContext())
                    .setTitle("Notification Access Required")
                    .setMessage("To display incoming notifications in the terminal, term_lunch needs Notification Access permission. Tap 'Open Settings' to enable it.")
                    .setPositiveButton("Open Settings") { _, _ ->
                        try {
                            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        } catch (e: Exception) {
                            startActivity(Intent(Settings.ACTION_SETTINGS))
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
                prefs.terminalNotificationsEnabled = true
            } else {
                prefs.terminalNotificationsEnabled = true
                requireContext().showToast("Terminal notifications enabled")
            }
        } else {
            prefs.terminalNotificationsEnabled = false
            requireContext().showToast("Terminal notifications disabled")
        }
        populateTerminalNotifications()
        populateTerminalNotificationApps()
    }

    private fun showNotificationAppsDialog() {
        val apps = viewModel.appList.value?.filterIsInstance<AppModel.App>()?.sortedBy { it.appLabel.lowercase() } ?: emptyList()
        if (apps.isEmpty()) {
            requireContext().showToast("No apps available")
            return
        }

        val appNames = apps.map { it.appLabel }.toTypedArray()
        val currentSelected = prefs.terminalNotificationApps.toMutableSet()
        val checkedItems = BooleanArray(apps.size) { i ->
            currentSelected.contains(apps[i].appPackage)
        }

        AlertDialog.Builder(requireContext())
            .setTitle("Select Notification Apps")
            .setMultiChoiceItems(appNames, checkedItems) { _, which, isChecked ->
                val pkg = apps[which].appPackage
                if (isChecked) {
                    currentSelected.add(pkg)
                } else {
                    currentSelected.remove(pkg)
                }
            }
            .setNeutralButton("All Apps") { _, _ ->
                prefs.terminalNotificationApps = emptySet()
                populateTerminalNotificationApps()
                requireContext().showToast("All apps allowed for notifications")
            }
            .setPositiveButton("Save") { _, _ ->
                prefs.terminalNotificationApps = currentSelected
                populateTerminalNotificationApps()
                val msg = if (currentSelected.isEmpty()) "All apps allowed" else "${currentSelected.size} apps selected"
                requireContext().showToast(msg)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun populateTerminalPinnedApps() {
        val raw = prefs.terminalPinnedApps.trim()
        val count = if (raw.isEmpty()) {
            "Default"
        } else {
            try {
                val len = JSONArray(raw).length()
                "$len apps"
            } catch (e: Exception) {
                "Custom"
            }
        }
        binding.tvTerminalPinnedApps.text = count
    }

    private fun showManagePinnedAppsDialog() {
        val options = arrayOf(
            "Add App to Suggestion Bar",
            "Remove an App",
            "Reset to Default Apps",
            "Clear All Pinned Apps"
        )
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.suggestion_bar_apps)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showAddPinnedAppDialog()
                    1 -> showRemovePinnedAppDialog()
                    2 -> {
                        prefs.terminalPinnedApps = ""
                        populateTerminalPinnedApps()
                        viewModel.refreshHome.postValue(true)
                        requireContext().showToast("Reset to default suggestion apps")
                    }
                    3 -> {
                        prefs.terminalPinnedApps = "[]"
                        populateTerminalPinnedApps()
                        viewModel.refreshHome.postValue(true)
                        requireContext().showToast("Cleared suggestion apps")
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddPinnedAppDialog() {
        val apps = viewModel.appList.value?.filterIsInstance<AppModel.App>()?.sortedBy { it.appLabel.lowercase() } ?: emptyList()
        if (apps.isEmpty()) {
            requireContext().showToast("No apps available")
            return
        }
        val appNames = apps.map { it.appLabel }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle("Add App")
            .setItems(appNames) { _, which ->
                val selected = apps[which]
                val current = getPinnedAppsList().toMutableList()
                if (!current.contains(selected.appLabel)) {
                    current.add(selected.appLabel)
                    prefs.terminalPinnedApps = JSONArray(current).toString()
                    populateTerminalPinnedApps()
                    viewModel.refreshHome.postValue(true)
                    requireContext().showToast("Added ${selected.appLabel}")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showRemovePinnedAppDialog() {
        val current = getPinnedAppsList()
        if (current.isEmpty()) {
            requireContext().showToast("No pinned apps to remove")
            return
        }
        val names = current.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle("Remove App")
            .setItems(names) { _, which ->
                val toRemove = names[which]
                val updated = current.filter { it != toRemove }
                prefs.terminalPinnedApps = JSONArray(updated).toString()
                populateTerminalPinnedApps()
                viewModel.refreshHome.postValue(true)
                requireContext().showToast("Removed $toRemove")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun getPinnedAppsList(): List<String> {
        val raw = prefs.terminalPinnedApps.trim()
        if (raw.isNotEmpty()) {
            return try {
                val array = JSONArray(raw)
                val list = mutableListOf<String>()
                for (i in 0 until array.length()) list.add(array.getString(i))
                list
            } catch (e: Exception) {
                emptyList()
            }
        }
        val list = mutableListOf<String>()
        for (i in 1..8) {
            val name = prefs.getAppName(i)
            if (name.isNotBlank()) list.add(name)
        }
        return list
    }

    private fun populateTerminalTheme() {
        binding.tvTerminalTheme.text = TerminalTheme.resolve(prefs).displayName
    }

    private fun populateTerminalWallpaper() {
        binding.tvTerminalWallpaper?.text = getString(if (prefs.terminalWallpaper) R.string.on else R.string.off)
        binding.flTerminalWallpaperOpacity?.visibility = if (prefs.terminalMode && prefs.terminalWallpaper) View.VISIBLE else View.GONE
        binding.tvTerminalWallpaperOpacity?.text = "${prefs.terminalWallpaperOpacity}%"
    }

    private fun toggleTerminalWallpaper() {
        prefs.terminalWallpaper = !prefs.terminalWallpaper
        populateTerminalWallpaper()
        viewModel.refreshHome.postValue(true)
    }

    private fun showTerminalWallpaperOpacityDialog() {
        val options = listOf(10, 20, 35, 50, 65, 80, 100)
        val labels = options.map { "$it%" }.toTypedArray()
        val currentIndex = options.indexOf(prefs.terminalWallpaperOpacity).let {
            if (it >= 0) it else options.indexOf(35)
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.terminal_wallpaper_opacity)
            .setSingleChoiceItems(labels, currentIndex) { dialog, which ->
                val selected = options.getOrNull(which)
                if (selected != null) {
                    prefs.terminalWallpaperOpacity = selected
                    populateTerminalWallpaper()
                    viewModel.refreshHome.postValue(true)
                }
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toggleLauncherMode() {
        prefs.terminalMode = !prefs.terminalMode
        populateLauncherMode()
        viewModel.refreshHome.postValue(true)
    }

    private fun showTerminalThemeMenu(anchor: View) {
        val themes = TerminalTheme.ALL_THEMES
        val themeNames = themes.map { it.displayName }.toTypedArray()
        val currentIndex = themes.indexOfFirst { it.id == prefs.terminalTheme }.coerceAtLeast(0)

        AlertDialog.Builder(requireContext())
            .setTitle(R.string.terminal_theme)
            .setSingleChoiceItems(themeNames, currentIndex) { dialog, which ->
                val selected = themes.getOrNull(which)
                if (selected != null) {
                    prefs.terminalTheme = selected.id
                    populateTerminalTheme()
                    viewModel.refreshHome.postValue(true)
                }
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showHiddenApps() {
        if (prefs.hiddenApps.isEmpty()) {
            requireContext().showToast(getString(R.string.no_hidden_apps))
            return
        }
        viewModel.getHiddenApps()
        findNavController().navigate(
            R.id.action_settingsFragment_to_appListFragment,
            bundleOf(Constants.Key.FLAG to Constants.FLAG_HIDDEN_APPS)
        )
    }

    private fun checkAdminPermission() {
        val isAdmin: Boolean = deviceManager.isAdminActive(componentName)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P)
            prefs.lockModeOn = isAdmin
    }

    private fun openAccessibilityService() {
        // prefs.lockModeOn = true
        populateLockSettings()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun toggleLockMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (!prefs.lockModeOn && !isAccessServiceEnabled(requireContext())) {
                showAccessibilityDialog()
                return
            }
            prefs.lockModeOn = !prefs.lockModeOn
        } else {
            val isAdmin: Boolean = deviceManager.isAdminActive(componentName)
            if (isAdmin) {
                removeActiveAdmin("Admin permission removed.")
                prefs.lockModeOn = false
            } else {
                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, componentName)
                intent.putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    getString(R.string.admin_permission_message)
                )
                requireActivity().startActivityForResult(intent, Constants.REQUEST_CODE_ENABLE_ADMIN)
            }
        }
        populateLockSettings()
    }

    private fun removeActiveAdmin(toastMessage: String? = null) {
        try {
            deviceManager.removeActiveAdmin(componentName) // for backward compatibility
            requireContext().showToast(toastMessage)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun removeWallpaper() {
        if (requireContext().isEinkDisplay()) {
            prefs.appTheme = AppCompatDelegate.MODE_NIGHT_NO
            setPlainWallpaper(requireContext(), android.R.color.white)
        } else {
            prefs.appTheme = AppCompatDelegate.MODE_NIGHT_YES
            setPlainWallpaper(requireContext(), android.R.color.black)
        }
        if (!prefs.dailyWallpaper) return
        prefs.dailyWallpaper = false
        populateWallpaperText()
        viewModel.cancelWallpaperWorker()
    }

    private fun toggleDailyWallpaperUpdate() {
        if (prefs.dailyWallpaper.not() && prefs.appTheme == AppCompatDelegate.MODE_NIGHT_YES && viewModel.isOlauncherDefault.value == false) {
            requireContext().showToast(R.string.set_as_default_launcher_first)
            return
        }
        prefs.dailyWallpaper = !prefs.dailyWallpaper
        populateWallpaperText()
        if (prefs.dailyWallpaper) {
            viewModel.setWallpaperWorker()
            showWallpaperToasts()
        } else viewModel.cancelWallpaperWorker()
    }

    private fun showWallpaperToasts() {
        if (isOlauncherDefault(requireContext()))
            requireContext().showToast(getString(R.string.your_wallpaper_will_update_shortly))
        else
            requireContext().showToast(getString(R.string.olauncher_is_not_default_launcher), Toast.LENGTH_LONG)
    }

    private fun updateHomeAppsNum(num: Int) {
        binding.homeAppsNum.text = num.toString()
        prefs.homeAppsNum = num
        viewModel.refreshHome(true)
    }

    private var pendingTextSizeScale: Float = -1f

    private fun pendingOrCurrentTextSizeScale(): Float =
        if (pendingTextSizeScale > 0) pendingTextSizeScale else prefs.textSizeScale

    private fun formatScale(scale: Float): String = String.format("%.1f", scale)

    private fun adjustTextSizePreview(delta: Float, dialogBinding: DialogTextSizeBinding) {
        val maxScale = if (isTablet(requireContext())) 2.0f else 1.5f
        val current = pendingOrCurrentTextSizeScale()
        val newScale = Math.round((current + delta) * 10f) / 10f
        val clamped = newScale.coerceIn(0.5f, maxScale)
        if (clamped == current) return
        pendingTextSizeScale = clamped
        val formatted = formatScale(clamped)
        binding.textSizeValue.text = formatted
        dialogBinding.textSizeCurrent.text = formatted
    }

    private fun applyTextSizeScale() {
        if (pendingTextSizeScale < 0 || prefs.textSizeScale == pendingTextSizeScale) {
            pendingTextSizeScale = -1f
            return
        }
        prefs.textSizeScale = pendingTextSizeScale
        pendingTextSizeScale = -1f
        val activity = activity ?: return
        if (activity.isChangingConfigurations.not())
            activity.recreate()
    }

    private fun toggleKeyboardText() {
        if (prefs.autoShowKeyboard && prefs.keyboardMessageShown.not()) {
            viewModel.showDialog.postValue(Constants.Dialog.KEYBOARD)
            prefs.keyboardMessageShown = true
        } else {
            prefs.autoShowKeyboard = !prefs.autoShowKeyboard
            populateKeyboardText()
        }
    }

    private fun updateTheme(appTheme: Int) {
        if (AppCompatDelegate.getDefaultNightMode() == appTheme) return
        prefs.appTheme = appTheme
        populateAppThemeText(appTheme)
        setAppTheme(appTheme)
    }

    private fun setAppTheme(theme: Int) {
        if (AppCompatDelegate.getDefaultNightMode() == theme) return
        if (prefs.dailyWallpaper) {
            setPlainWallpaper(theme)
            viewModel.setWallpaperWorker()
        }
        requireActivity().recreate()
    }

    private fun setPlainWallpaper(appTheme: Int) {
        when (appTheme) {
            AppCompatDelegate.MODE_NIGHT_YES -> setPlainWallpaper(requireContext(), android.R.color.black)
            AppCompatDelegate.MODE_NIGHT_NO -> setPlainWallpaper(requireContext(), android.R.color.white)
            else -> {
                if (requireContext().isDarkThemeOn())
                    setPlainWallpaper(requireContext(), android.R.color.black)
                else setPlainWallpaper(requireContext(), android.R.color.white)
            }
        }
    }

    private fun populateAppThemeText(appTheme: Int = prefs.appTheme) {
        when (appTheme) {
            AppCompatDelegate.MODE_NIGHT_YES -> binding.appThemeText.text = getString(R.string.dark)
            AppCompatDelegate.MODE_NIGHT_NO -> binding.appThemeText.text = getString(R.string.light)
            else -> binding.appThemeText.text = getString(R.string.system_default)
        }
    }

    private fun populateTextSize() {
        binding.textSizeValue.text = formatScale(prefs.textSizeScale)
    }

    private fun toggleBoldFont() {
        prefs.boldFont = !prefs.boldFont
        populateBoldFont()
        requireActivity().recreate()
    }

    private fun populateBoldFont() {
        binding.boldFont.text = getString(if (prefs.boldFont) R.string.on else R.string.off)
    }

    private fun populateScreenTimeOnOff() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (requireContext().appUsagePermissionGranted()) binding.screenTimeOnOff.text = getString(R.string.on)
            else binding.screenTimeOnOff.text = getString(R.string.off)
        } else binding.screenTimeLayout.visibility = View.GONE
    }

    private fun populateKeyboardText() {
        if (prefs.autoShowKeyboard) binding.autoShowKeyboard.text = getString(R.string.on)
        else binding.autoShowKeyboard.text = getString(R.string.off)
    }

    private fun populateWallpaperText() {
        if (prefs.dailyWallpaper) binding.dailyWallpaper.text = getString(R.string.on)
        else binding.dailyWallpaper.text = getString(R.string.off)
    }

    private fun updateHomeBottomAlignment() {
        if (viewModel.isOlauncherDefault.value != true) {
            requireContext().showToast(getString(R.string.please_set_olauncher_as_default_first), Toast.LENGTH_LONG)
            return
        }
        prefs.homeBottomAlignment = !prefs.homeBottomAlignment
        populateAlignment()
        viewModel.updateHomeAlignment(prefs.homeAlignment)
    }

    private fun populateAlignment() {
        when (prefs.homeAlignment) {
            Gravity.START -> binding.alignment.text = getString(R.string.left)
            Gravity.CENTER -> binding.alignment.text = getString(R.string.center)
            Gravity.END -> binding.alignment.text = getString(R.string.right)
        }
    }

    // Home button for recents feature disabled
    // private fun toggleHomeButtonRecents() {
    //     if (!prefs.homeButtonShowRecents && !isAccessServiceEnabled(requireContext())) {
    //         showAccessibilityDialog()
    //         return
    //     }
    //     prefs.homeButtonShowRecents = !prefs.homeButtonShowRecents
    //     populateHomeButtonRecents()
    // }

    // private fun populateHomeButtonRecents() {
    //     binding.homeButtonRecents.text = getString(
    //         if (prefs.homeButtonShowRecents && isAccessServiceEnabled(requireContext())) R.string.on
    //         else R.string.off
    //     )
    // }

    private fun populateLockSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            binding.toggleLock.text = getString(
                if (prefs.lockModeOn && isAccessServiceEnabled(requireContext())) R.string.on
                else R.string.off
            )
        } else {
            binding.toggleLock.text = getString(
                if (prefs.lockModeOn) R.string.on
                else R.string.off
            )
        }
    }

    private fun populateSwipeApps() {
        binding.swipeLeftApp.text = prefs.appNameSwipeLeft
        binding.swipeRightApp.text = prefs.appNameSwipeRight
        if (!prefs.swipeLeftEnabled)
            binding.swipeLeftApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
        if (!prefs.swipeRightEnabled)
            binding.swipeRightApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
    }

//    private fun populateDigitalWellbeing() {
//        binding.digitalWellbeing.isVisible = requireContext().isPackageInstalled(Constants.DIGITAL_WELLBEING_PACKAGE_NAME).not()
//                && requireContext().isPackageInstalled(Constants.DIGITAL_WELLBEING_SAMSUNG_PACKAGE_NAME).not()
//                && prefs.hideDigitalWellbeing.not()
//    }

    private fun showAppListIfEnabled(flag: Int) {
        if ((flag == Constants.FLAG_SET_SWIPE_LEFT_APP) and !prefs.swipeLeftEnabled) {
            requireContext().showToast(getString(R.string.long_press_to_enable))
            return
        }
        if ((flag == Constants.FLAG_SET_SWIPE_RIGHT_APP) and !prefs.swipeRightEnabled) {
            requireContext().showToast(getString(R.string.long_press_to_enable))
            return
        }
        viewModel.getAppList(true)
        findNavController().navigate(
            R.id.action_settingsFragment_to_appListFragment,
            bundleOf(Constants.Key.FLAG to flag)
        )
    }

    private fun populateActionHints() {
        if (prefs.aboutClicked.not())
            binding.aboutOlauncher.setCompoundDrawablesWithIntrinsicBounds(0, 0, R.drawable.ic_info, 0)
    }

    private fun populateProMessage() {
        if (prefs.proMessageShown.not() && prefs.userState == Constants.UserState.SHARE) {
            prefs.proMessageShown = true
            viewModel.showDialog.postValue(Constants.Dialog.PRO_MESSAGE)
        }
    }

    override fun onDestroyView() {
        // Dismissing the text size dialog applies any pending scale via its dismiss listener
        dialog?.dismiss()
        dialog = null
        applyTextSizeScale()
        super.onDestroyView()
        _binding = null
    }

    override fun onDestroy() {
        viewModel.checkForMessages.call()
        super.onDestroy()
    }
}
