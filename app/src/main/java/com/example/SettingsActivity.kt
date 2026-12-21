package com.example

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.text.format.Formatter
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.databinding.ActivitySettingsBinding
import com.example.download.VideoDownloadManager
import com.example.download.VideoDownloadStatus
import com.example.ui.ImagesActivity
import com.example.version.VersionGateBinder
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var downloadHelper: DownloadManagerHelper

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && ThemeManager.isNewGameNotificationsEnabled(this)) {
            NewGamePushManager.initializeAndSync(this)
        }
        refreshPermissionAndDeviceInfo()
    }

    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshPermissionAndDeviceInfo()
    }

    private val legacyStorageLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        refreshPermissionAndDeviceInfo()
    }

    private val obbSafLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        result.data?.data?.let { uri ->
            ObbManager.saveSafTreeUri(this, uri)
        }
        refreshPermissionAndDeviceInfo()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        downloadHelper = DownloadManagerHelper.getInstance(this)

        applyWindowInsets()
        setupAppearanceControls()
        setupNotificationControls()
        setupDownloadControls()
        setupInstallationControls()
        setupApplicationRows()
        setupBottomNavigation()
        setupBackNavigation()
        observeDownloadsBadge()
        refreshPermissionAndDeviceInfo()
        VersionGateBinder.bind(this)
    }

    override fun onResume() {
        super.onResume()
        if (binding.settingsBottomNavigation.selectedItemId != R.id.nav_settings) {
            binding.settingsBottomNavigation.selectedItemId = R.id.nav_settings
        }
        refreshPermissionAndDeviceInfo()
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.settingsToolbar.updatePadding(top = systemBars.top)
            binding.settingsBottomNavigation.updatePadding(bottom = systemBars.bottom)
            insets
        }
    }

    private fun setupAppearanceControls() {
        var syncingTheme = true
        val initialCheckedId = when (ThemeManager.getThemeMode(this)) {
            ThemeManager.ThemeMode.FOLLOW_SYSTEM -> R.id.btnThemeSystem
            ThemeManager.ThemeMode.LIGHT -> R.id.btnThemeLight
            ThemeManager.ThemeMode.DARK -> R.id.btnThemeDark
        }
        binding.themeToggleGroup.check(initialCheckedId)
        syncingTheme = false

        binding.themeToggleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || syncingTheme) return@addOnButtonCheckedListener
            val selectedMode = when (checkedId) {
                R.id.btnThemeLight -> ThemeManager.ThemeMode.LIGHT
                R.id.btnThemeDark -> ThemeManager.ThemeMode.DARK
                else -> ThemeManager.ThemeMode.FOLLOW_SYSTEM
            }
            if (selectedMode != ThemeManager.getThemeMode(this)) {
                ThemeManager.setThemeMode(this, selectedMode)
            }
        }
    }

    private fun setupNotificationControls() {
        var syncingSwitch = true
        binding.switchNewGameNotifications.isChecked = ThemeManager.isNewGameNotificationsEnabled(this)
        syncingSwitch = false

        binding.switchNewGameNotifications.setOnCheckedChangeListener { _, isChecked ->
            if (syncingSwitch) return@setOnCheckedChangeListener
            NewGamePushManager.setNewGameNotificationsEnabled(this, isChecked)
            if (isChecked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !DownloadNotificationHelper.hasNotificationPermission(this)
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            refreshPermissionAndDeviceInfo()
        }

        binding.settingsNewGameNotifRow.setOnClickListener {
            binding.switchNewGameNotifications.toggle()
        }

        binding.settingsNotifRow.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !DownloadNotificationHelper.hasNotificationPermission(this)
            ) {
                if (shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) ||
                    !ThemeManager.hasPromptedNotificationPermission(this)
                ) {
                    ThemeManager.setPromptedNotificationPermission(this, true)
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    openAndroidNotificationSettings()
                }
            } else {
                openAndroidNotificationSettings()
            }
        }

        binding.settingsOpenSystemNotifRow.setOnClickListener {
            openAndroidNotificationSettings()
        }
    }

    private fun openAndroidNotificationSettings() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
        }
        val launched = runCatching { startActivity(intent) }.isSuccess
        if (!launched) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", packageName, null)
                    }
                )
            }
        }
    }

    private fun setupDownloadControls() {
        binding.settingsDownloadLocationValue.text = downloadHelper.getDownloadDirectoryDisplayPath()

        var syncingSwitches = false
        fun refreshSwitches() {
            syncingSwitches = true
            binding.switchWifiOnly.isChecked = ThemeManager.isWifiOnlyDownloads(this)
            binding.switchMobileData.isChecked = ThemeManager.isMobileDataAllowed(this)
            binding.switchResumableEngine.isChecked = ThemeManager.isPreferResumableEngine(this)
            syncingSwitches = false
        }
        refreshSwitches()

        binding.switchWifiOnly.setOnCheckedChangeListener { _, isChecked ->
            if (syncingSwitches) return@setOnCheckedChangeListener
            ThemeManager.setWifiOnlyDownloads(this, isChecked)
            refreshSwitches()
        }

        binding.switchMobileData.setOnCheckedChangeListener { _, isChecked ->
            if (syncingSwitches) return@setOnCheckedChangeListener
            ThemeManager.setMobileDataAllowed(this, isChecked)
            refreshSwitches()
        }

        binding.switchResumableEngine.setOnCheckedChangeListener { _, isChecked ->
            if (syncingSwitches) return@setOnCheckedChangeListener
            ThemeManager.setPreferResumableEngine(this, isChecked)
        }

        binding.settingsWifiOnlyRow.setOnClickListener {
            binding.switchWifiOnly.toggle()
        }

        binding.settingsMobileDataRow.setOnClickListener {
            binding.switchMobileData.toggle()
        }

        binding.settingsResumableRow.setOnClickListener {
            binding.switchResumableEngine.toggle()
        }

        binding.settingsManageDownloadsRow.setOnClickListener {
            val intent = Intent(this, DownloadActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }
            startActivity(intent)
        }

        binding.settingsClearCacheRow.setOnClickListener {
            getSharedPreferences(MainActivity.PREFS_CACHE_SYNC, MODE_PRIVATE)
                .edit()
                .putBoolean(MainActivity.KEY_CLEAR_WEBVIEW_CACHE, true)
                .apply()
            Toast.makeText(this, R.string.settings_cache_cleared, Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupInstallationControls() {
        binding.settingsInstallPermRow.setOnClickListener {
            val launched = DeviceCompatibilityHelper.launchUnknownAppSourcesSettings(
                this,
                unknownSourcesLauncher,
                InstallHelper.createUnknownAppSourcesIntent(this)
            )
            if (!launched) {
                Toast.makeText(this, R.string.install_permission_message, Toast.LENGTH_LONG).show()
            }
        }

        binding.settingsObbPermRow.setOnClickListener {
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                legacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                val launched = DeviceCompatibilityHelper.launchSafFolderPicker(
                    obbSafLauncher,
                    ObbManager.createSafObbPickerIntent()
                )
                if (!launched) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.settings_obb_support_title)
                        .setMessage(R.string.install_saf_picker_unavailable)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    private fun setupApplicationRows() {
        binding.settingsVersionSummary.text =
            getString(R.string.settings_version_format, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        binding.settingsPackageNameText.text =
            getString(R.string.settings_package_format, BuildConfig.APPLICATION_ID)

        binding.settingsAboutRow.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_cosmo_logo)
                .setTitle(R.string.app_name)
                .setMessage(getString(R.string.settings_about_body))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }

        binding.settingsLicensesRow.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_licenses_title)
                .setMessage(getString(R.string.settings_licenses_body))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }

        binding.settingsPrivacyRow.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_privacy_title)
                .setMessage(getString(R.string.settings_privacy_body))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private fun refreshPermissionAndDeviceInfo() {
        val canInstall = InstallHelper.canRequestPackageInstalls(this)
        applyStatusPill(
            badge = binding.settingsInstallPermStatus,
            granted = canInstall,
            grantedLabelRes = R.string.settings_badge_allowed,
            deniedLabelRes = R.string.settings_badge_required
        )

        val notifGranted = DownloadNotificationHelper.areNotificationsAllowed(this)
        applyStatusPill(
            badge = binding.settingsNotifStatus,
            granted = notifGranted,
            grantedLabelRes = R.string.settings_badge_allowed,
            deniedLabelRes = R.string.settings_badge_denied
        )
        binding.settingsNewGamePushStatus.text = NewGamePushManager.getPushStatusSummary(this)

        binding.settingsObbPermStatus.text = ObbManager.getObbAccessSummary(this)

        binding.settingsDeviceAndroidText.text =
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        binding.settingsDeviceModelText.text =
            "${Build.MANUFACTURER} ${Build.MODEL}"
        binding.settingsDeviceAbiText.text =
            Build.SUPPORTED_ABIS.joinToString(", ")

        val availableBytes = runCatching {
            val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
            StatFs(dir.absolutePath).availableBytes
        }.getOrDefault(0L)
        binding.settingsDeviceStorageText.text =
            "${Formatter.formatShortFileSize(this, availableBytes)} free"
    }

    private fun applyStatusPill(
        badge: TextView,
        granted: Boolean,
        grantedLabelRes: Int,
        deniedLabelRes: Int
    ) {
        badge.text = getString(if (granted) grantedLabelRes else deniedLabelRes)
        badge.setTextColor(
            ContextCompat.getColor(
                this,
                if (granted) R.color.cosmo_success else R.color.cosmo_warning
            )
        )
        val bgColor = ContextCompat.getColor(
            this,
            if (granted) R.color.cosmo_success_container else R.color.cosmo_warning_container
        )
        ViewCompat.setBackgroundTintList(badge, ColorStateList.valueOf(bgColor))
    }

    private fun setupBottomNavigation() {
        binding.settingsBottomNavigation.selectedItemId = R.id.nav_settings
        binding.settingsBottomNavigation.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_store -> {
                    navigateToStore()
                    false
                }
                R.id.nav_downloads -> {
                    val intent = Intent(this, DownloadActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    }
                    startActivity(intent)
                    false
                }
                R.id.nav_images -> {
                    val intent = Intent(this, ImagesActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    }
                    startActivity(intent)
                    false
                }
                R.id.nav_settings -> true
                else -> false
            }
        }
    }

    private fun navigateToStore() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        startActivity(intent)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isTaskRoot) {
                        navigateToStore()
                    }
                    finish()
                }
            }
        )
    }

    private fun observeDownloadsBadge() {
        val videoDownloadManager = VideoDownloadManager.getInstance(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(downloadHelper.downloads, videoDownloadManager.downloads) { apps, videos ->
                    val activeApps = apps.count {
                        it.status == DownloadStatus.PENDING ||
                            it.status == DownloadStatus.RUNNING ||
                            it.status == DownloadStatus.PAUSED
                    }
                    val activeVideos = videos.count {
                        it.status == VideoDownloadStatus.PENDING ||
                            it.status == VideoDownloadStatus.RUNNING ||
                            it.status == VideoDownloadStatus.PAUSED
                    }
                    activeApps + activeVideos
                }.collect { activeCount ->
                    val badge = binding.settingsBottomNavigation.getOrCreateBadge(R.id.nav_downloads)
                    if (activeCount > 0) {
                        badge.isVisible = true
                        badge.number = activeCount
                    } else {
                        badge.isVisible = false
                    }
                }
            }
        }
    }
}
