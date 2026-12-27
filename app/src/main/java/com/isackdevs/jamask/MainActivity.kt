package com.isackdevs.jamask

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import com.isackdevs.jamask.databinding.ActivityMainBinding
import com.isackdevs.jamask.databinding.DialogFlashAppsBinding
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PrefsManager
    private lateinit var overlayManager: BannerOverlayManager
    private lateinit var callStateMonitor: CallStateMonitor
    private lateinit var flashAlertManager: FlashAlertManager
    private lateinit var adapter: AppListAdapter

    private val backgroundExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var allApps: List<AppInfo> = emptyList()
    private var currentQuery: String = ""
    private var pendingSoundPackage: String? = null
    private var pendingSoundAppName: String? = null
    private var overlayWarningShownInGesture = false
    private var testBurstCount = 0

    private val phonePermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            updatePermissionStatuses()
            callStateMonitor.startIfPermitted()
        }

    private val pickSoundLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            val targetPkg = pendingSoundPackage ?: return@registerForActivityResult
            pendingSoundPackage = null
            pendingSoundAppName = null

            if (uri == null) return@registerForActivityResult

            persistReadPermission(uri)

            val displayName = resolveDisplayName(uri)
            if (displayName.isNullOrBlank()) {
                Toast.makeText(this, R.string.sound_pick_error, Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }

            prefs.setAppSound(targetPkg, uri.toString(), displayName)
            updateAppInList(targetPkg) { info ->
                info.copy(soundUri = uri.toString(), soundName = displayName)
            }
            Toast.makeText(
                this,
                getString(R.string.sound_saved, displayName),
                Toast.LENGTH_SHORT
            ).show()
        }

    private val pickGlobalSoundLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult

            persistReadPermission(uri)

            val displayName = resolveDisplayName(uri)
            if (displayName.isNullOrBlank()) {
                Toast.makeText(this, R.string.sound_pick_error, Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }

            val packages = allApps.map { it.packageName }
            prefs.applyGlobalToAll(packages, uri.toString(), displayName)
            allApps = allApps.map { info ->
                info.copy(
                    isEnabled = true,
                    soundUri = uri.toString(),
                    soundName = displayName
                )
            }
            updateGlobalSoundUI()
            applyFilter()
            Toast.makeText(
                this,
                getString(R.string.global_sound_saved, displayName),
                Toast.LENGTH_SHORT
            ).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (savedInstanceState != null) {
            pendingSoundPackage = savedInstanceState.getString(STATE_PENDING_PKG)
            pendingSoundAppName = savedInstanceState.getString(STATE_PENDING_APP_NAME)
        }

        prefs = PrefsManager(this)
        overlayManager = BannerOverlayManager.getInstance(this)
        callStateMonitor = CallStateMonitor.getInstance(this)
        flashAlertManager = FlashAlertManager.getInstance(this)
        callStateMonitor.startIfPermitted()

        applyWindowInsets()
        setupPermissionsSection()
        setupBannerControls()
        setupGlobalApplyCard()
        setupFlashAlertsCard()
        setupAppList()
        loadInstalledApps()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PENDING_PKG, pendingSoundPackage)
        outState.putString(STATE_PENDING_APP_NAME, pendingSoundAppName)
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStatuses()
        // Only request rebind when actually disconnected so we don't drop live call notifications.
        if (isNotificationAccessGranted() && !BannerNotificationListener.isConnected) {
            try {
                NotificationListenerService.requestRebind(
                    ComponentName(this, BannerNotificationListener::class.java)
                )
            } catch (_: Exception) {
                // Ignore if system refuses immediate rebind
            }
        }
    }

    override fun onDestroy() {
        overlayManager.dismissIfPreview()
        backgroundExecutor.shutdown()
        super.onDestroy()
    }

    private fun applyWindowInsets() {
        val baseListBottom = binding.rvApps.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.updatePadding(
                left = systemBars.left,
                top = systemBars.top,
                right = systemBars.right
            )
            binding.rvApps.updatePadding(
                bottom = baseListBottom + maxOf(systemBars.bottom, ime.bottom)
            )
            insets
        }
    }

    private fun setupPermissionsSection() {
        binding.btnNotificationAccess.setOnClickListener {
            openSettingsSafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        binding.btnOverlayPermission.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            openSettingsSafely(intent)
        }

        binding.btnPhonePermission.setOnClickListener {
            phonePermissionsLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_PHONE_STATE,
                    Manifest.permission.ANSWER_PHONE_CALLS
                )
            )
        }

        binding.btnBatteryOptimization.setOnClickListener {
            if (isIgnoringBatteryOptimizations()) {
                openSettingsSafely(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                return@setOnClickListener
            }
            val directIntent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")
            )
            try {
                startActivity(directIntent)
            } catch (_: Exception) {
                openSettingsSafely(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        binding.btnDebugLog.setOnClickListener {
            showDebugLogDialog()
        }

        updatePermissionStatuses()
    }

    private fun showDebugLogDialog() {
        val logText = NotifDebugLog.getFormattedLog()
        val tv = TextView(this).apply {
            text = logText
            textSize = 11.5f
            setTextIsSelectable(true)
            setPadding(dp(20), dp(14), dp(20), dp(14))
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
        }
        val scroll = ScrollView(this).apply {
            addView(tv)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.debug_log_title)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.debug_log_copy) { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("JaMask Debug Log", logText))
                Toast.makeText(this, R.string.debug_log_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.debug_log_clear) { _, _ ->
                NotifDebugLog.clear()
            }
            .show()
    }

    private fun updatePermissionStatuses() {
        val notificationGranted = isNotificationAccessGranted()
        binding.tvNotificationStatus.text = getString(
            if (notificationGranted) R.string.status_granted else R.string.status_missing
        )
        binding.tvNotificationStatus.setBackgroundResource(
            if (notificationGranted) R.drawable.bg_badge_granted else R.drawable.bg_badge_missing
        )
        binding.tvNotificationStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (notificationGranted) R.color.granted_text else R.color.missing_text
            )
        )

        val overlayGranted = Settings.canDrawOverlays(this)
        binding.tvOverlayStatus.text = getString(
            if (overlayGranted) R.string.status_granted else R.string.status_missing
        )
        binding.tvOverlayStatus.setBackgroundResource(
            if (overlayGranted) R.drawable.bg_badge_granted else R.drawable.bg_badge_missing
        )
        binding.tvOverlayStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (overlayGranted) R.color.granted_text else R.color.missing_text
            )
        )

        val phoneGranted = callStateMonitor.hasReadPhoneState() && callStateMonitor.hasAnswerPhoneCalls()
        binding.tvPhoneStatus.text = getString(
            if (phoneGranted) R.string.status_granted else R.string.status_missing
        )
        binding.tvPhoneStatus.setBackgroundResource(
            if (phoneGranted) R.drawable.bg_badge_granted else R.drawable.bg_badge_missing
        )
        binding.tvPhoneStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (phoneGranted) R.color.granted_text else R.color.missing_text
            )
        )

        val batteryGranted = isIgnoringBatteryOptimizations()
        binding.tvBatteryStatus.text = getString(
            if (batteryGranted) R.string.status_granted else R.string.status_missing
        )
        binding.tvBatteryStatus.setBackgroundResource(
            if (batteryGranted) R.drawable.bg_badge_granted else R.drawable.bg_badge_missing
        )
        binding.tvBatteryStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (batteryGranted) R.color.granted_text else R.color.missing_text
            )
        )
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun isNotificationAccessGranted(): Boolean {
        val enabledPackages = NotificationManagerCompat.getEnabledListenerPackages(this)
        return enabledPackages.contains(packageName)
    }

    private fun currentX(): Int = binding.seekBarX.value.roundToInt()

    private fun currentY(): Int = binding.seekBarY.value.roundToInt()

    private fun currentScalePercent(): Int =
        binding.seekBarSize.value.roundToInt()
            .coerceIn(PrefsManager.MIN_BANNER_SCALE, PrefsManager.MAX_BANNER_SCALE)

    private fun currentDurationMs(): Long =
        binding.seekBarDuration.value.roundToLong()
            .coerceIn(PrefsManager.MIN_DURATION_MS, PrefsManager.MAX_DURATION_MS)

    private fun currentThemeMode(): Int = when (binding.toggleBannerTheme.checkedButtonId) {
        R.id.btnThemeLight -> PrefsManager.THEME_LIGHT
        R.id.btnThemeDark -> PrefsManager.THEME_DARK
        else -> PrefsManager.THEME_AUTO
    }

    private fun setupBannerControls() {
        val metrics = resources.displayMetrics
        val maxWidth = maxOf(dp(120), metrics.widthPixels - dp(80))
        val maxHeight = maxOf(dp(200), metrics.heightPixels - dp(80))

        val initialX = prefs.getBannerX(dp(10)).coerceIn(0, maxWidth)
        val initialY = prefs.getBannerY(dp(48)).coerceIn(0, maxHeight)
        val initialScale = prefs.getBannerScale()
        val initialDuration = prefs.getBannerDurationMs()
        val initialTheme = prefs.getBannerThemeMode()

        binding.seekBarX.setRange(0f, maxWidth.toFloat(), initialX.toFloat())
        binding.seekBarY.setRange(0f, maxHeight.toFloat(), initialY.toFloat())
        binding.seekBarSize.setRange(
            PrefsManager.MIN_BANNER_SCALE.toFloat(),
            PrefsManager.MAX_BANNER_SCALE.toFloat(),
            initialScale.toFloat()
        )
        binding.seekBarDuration.setRange(
            PrefsManager.MIN_DURATION_MS.toFloat(),
            PrefsManager.MAX_DURATION_MS.toFloat(),
            initialDuration.toFloat()
        )

        updateSliderLabels(initialX, initialY, initialScale, initialDuration)

        val initialThemeButton = when (initialTheme) {
            PrefsManager.THEME_LIGHT -> R.id.btnThemeLight
            PrefsManager.THEME_DARK -> R.id.btnThemeDark
            else -> R.id.btnThemeAuto
        }
        binding.toggleBannerTheme.check(initialThemeButton)

        binding.toggleBannerTheme.addOnButtonCheckedListener { _, _, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = currentThemeMode()
            prefs.saveBannerThemeMode(mode)
            if (overlayManager.canDrawOverlays()) {
                overlayManager.showPreviewBanner(
                    currentX(),
                    currentY(),
                    currentScalePercent(),
                    mode
                )
                overlayManager.scheduleHidePreview(PREVIEW_HIDE_DELAY_MS)
            }
        }

        val handleDragStart: () -> Unit = {
            overlayWarningShownInGesture = false
            if (overlayManager.canDrawOverlays()) {
                overlayManager.showPreviewBanner(
                    currentX(),
                    currentY(),
                    currentScalePercent(),
                    currentThemeMode()
                )
            } else if (!overlayWarningShownInGesture) {
                overlayWarningShownInGesture = true
                Toast.makeText(
                    this@MainActivity,
                    R.string.toast_overlay_required,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        val handleLivePreviewMove: () -> Unit = {
            if (overlayManager.canDrawOverlays()) {
                overlayManager.updatePreview(
                    currentX(),
                    currentY(),
                    currentScalePercent(),
                    currentThemeMode()
                )
            }
        }

        val handlePositionDragEnd: () -> Unit = {
            prefs.saveBannerPosition(currentX(), currentY())
            prefs.saveBannerScale(currentScalePercent())
            if (overlayManager.canDrawOverlays()) {
                overlayManager.scheduleHidePreview(PREVIEW_HIDE_DELAY_MS)
            }
        }

        // Precision sliders drive the live preview smoothly as you glide the bottom handle.
        binding.seekBarX.onDragStart = handleDragStart
        binding.seekBarX.onValueChanged = { value, fromUser ->
            binding.tvValueX.text = getString(R.string.coords_format, value.roundToInt())
            if (fromUser) handleLivePreviewMove()
        }
        binding.seekBarX.onDragEnd = { handlePositionDragEnd() }

        binding.seekBarY.onDragStart = handleDragStart
        binding.seekBarY.onValueChanged = { value, fromUser ->
            binding.tvValueY.text = getString(R.string.coords_format, value.roundToInt())
            if (fromUser) handleLivePreviewMove()
        }
        binding.seekBarY.onDragEnd = { handlePositionDragEnd() }

        binding.seekBarSize.onDragStart = handleDragStart
        binding.seekBarSize.onValueChanged = { value, fromUser ->
            binding.tvValueSize.text = getString(
                R.string.scale_format,
                value.roundToInt().coerceIn(PrefsManager.MIN_BANNER_SCALE, PrefsManager.MAX_BANNER_SCALE)
            )
            if (fromUser) handleLivePreviewMove()
        }
        binding.seekBarSize.onDragEnd = { handlePositionDragEnd() }

        binding.seekBarDuration.onValueChanged = { value, _ ->
            updateDurationLabel(
                value.roundToLong().coerceIn(PrefsManager.MIN_DURATION_MS, PrefsManager.MAX_DURATION_MS)
            )
        }
        binding.seekBarDuration.onDragEnd = {
            prefs.saveBannerDurationMs(currentDurationMs())
        }

        binding.btnTestCall.setOnClickListener {
            if (!overlayManager.canDrawOverlays()) {
                Toast.makeText(this, R.string.toast_overlay_required, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            overlayManager.showIncomingCallBanner(
                notificationKey = "jamask_demo_call",
                title = getString(R.string.test_title),
                message = getString(R.string.test_call_message),
                icon = ContextCompat.getDrawable(this, R.drawable.ic_preview_avatar),
                appBadgeIcon = ContextCompat.getDrawable(this, R.mipmap.ic_launcher_round),
                x = currentX(),
                y = currentY(),
                scalePercent = currentScalePercent(),
                themeMode = currentThemeMode(),
                sourcePackage = null,
                contentIntent = null,
                acceptIntent = null,
                declineIntent = null,
                acceptFallback = {
                    Toast.makeText(this, R.string.toast_call_accepted, Toast.LENGTH_SHORT).show()
                },
                declineFallback = {
                    Toast.makeText(this, R.string.toast_call_declined, Toast.LENGTH_SHORT).show()
                }
            )
        }

        // Tapping Test repeatedly demonstrates the stacked pop-down animation too!
        binding.btnTestBanner.setOnClickListener {
            if (!overlayManager.canDrawOverlays()) {
                Toast.makeText(this, R.string.toast_overlay_required, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            testBurstCount += 1
            val message = if (testBurstCount % 2 == 1) {
                getString(R.string.test_message)
            } else {
                "Stacked notification #$testBurstCount — swipe up or wait to dismiss"
            }
            overlayManager.showNotificationBanner(
                title = getString(R.string.test_title),
                message = message,
                icon = ContextCompat.getDrawable(this, R.drawable.ic_preview_avatar),
                appBadgeIcon = ContextCompat.getDrawable(this, R.mipmap.ic_launcher_round),
                timeLabel = getString(R.string.preview_time),
                x = currentX(),
                y = currentY(),
                scalePercent = currentScalePercent(),
                themeMode = currentThemeMode(),
                durationMs = currentDurationMs(),
                sourcePackage = null,
                contentIntent = null
            )
        }
    }

    private fun updateSliderLabels(x: Int, y: Int, scalePercent: Int, durationMs: Long) {
        binding.tvValueX.text = getString(R.string.coords_format, x)
        binding.tvValueY.text = getString(R.string.coords_format, y)
        binding.tvValueSize.text = getString(R.string.scale_format, scalePercent)
        updateDurationLabel(durationMs)
    }

    private fun updateDurationLabel(durationMs: Long) {
        val seconds = durationMs / 1000.0
        binding.tvValueDuration.text = String.format(Locale.US, "%.1fs", seconds)
    }

    private fun setupGlobalApplyCard() {
        updateGlobalSoundUI()

        binding.btnPickGlobalSound.setOnClickListener {
            try {
                pickGlobalSoundLauncher.launch(arrayOf("audio/*", "application/ogg"))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, R.string.sound_pick_error, Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnClearGlobalSound.setOnClickListener {
            prefs.clearGlobalSound()
            updateGlobalSoundUI()
            Toast.makeText(this, R.string.global_sound_cleared, Toast.LENGTH_SHORT).show()
        }

        binding.btnApplyAll.setOnClickListener {
            val globalUri = prefs.getGlobalSoundUri()
            val globalName = prefs.getGlobalSoundName()
            val packages = allApps.map { it.packageName }

            prefs.applyGlobalToAll(packages, globalUri, globalName)
            allApps = allApps.map { info ->
                info.copy(
                    isEnabled = true,
                    soundUri = globalUri ?: info.soundUri,
                    soundName = globalName ?: info.soundName
                )
            }
            applyFilter()

            val msg = if (!globalName.isNullOrBlank()) {
                getString(R.string.global_applied_with_sound, globalName, packages.size)
            } else {
                getString(R.string.global_applied_no_sound, packages.size)
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        binding.btnDisableAll.setOnClickListener {
            val packages = allApps.map { it.packageName }
            prefs.disableAllApps(packages)
            allApps = allApps.map { info -> info.copy(isEnabled = false) }
            applyFilter()
            Toast.makeText(this, R.string.global_disabled_all, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateGlobalSoundUI() {
        val name = prefs.getGlobalSoundName()
        if (!name.isNullOrBlank()) {
            binding.tvGlobalSoundName.text = name
            binding.btnClearGlobalSound.visibility = View.VISIBLE
        } else {
            binding.tvGlobalSoundName.text = getString(R.string.global_no_sound)
            binding.btnClearGlobalSound.visibility = View.GONE
        }
    }

    private fun setupFlashAlertsCard() {
        binding.cbFlashAlerts.isChecked = prefs.isFlashEnabled()
        updateFlashSummary()

        binding.cbFlashAlerts.setOnCheckedChangeListener { _, isChecked ->
            prefs.setFlashEnabled(isChecked)
            if (!isChecked) {
                flashAlertManager.stop()
            }
            updateFlashSummary()
        }

        binding.btnFlashMenu.setOnClickListener {
            if (allApps.isEmpty()) {
                Toast.makeText(this, R.string.flash_loading_apps, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showFlashAppsDialog()
        }
    }

    private fun updateFlashSummary() {
        if (!prefs.isFlashEnabled()) {
            binding.tvFlashSummary.text = getString(R.string.flash_alerts_off)
            return
        }
        binding.tvFlashSummary.text = if (prefs.isFlashAllApps()) {
            getString(R.string.flash_alerts_all)
        } else {
            val count = prefs.getFlashSelectedApps().size
            if (count == 0) {
                getString(R.string.flash_alerts_none)
            } else {
                getString(R.string.flash_alerts_count, count)
            }
        }
    }

    private fun showFlashAppsDialog() {
        val dialogBinding = DialogFlashAppsBinding.inflate(layoutInflater)
        var currentAllAppsMode = prefs.isFlashAllApps()
        var currentSelected = prefs.getFlashSelectedApps().toMutableSet()
        var searchQuery = ""

        val flashAdapter = FlashAppAdapter { pkg, checked ->
            if (checked) {
                currentSelected.add(pkg)
            } else {
                currentSelected.remove(pkg)
            }
            prefs.setFlashAppSelected(pkg, checked)
            updateFlashSummary()
        }

        fun refreshDialogList() {
            val filtered = if (searchQuery.isEmpty()) {
                allApps
            } else {
                allApps.filter {
                    it.appName.contains(searchQuery, ignoreCase = true) ||
                        it.packageName.contains(searchQuery, ignoreCase = true)
                }
            }
            flashAdapter.submit(filtered, currentSelected, currentAllAppsMode)
        }

        dialogBinding.rvFlashApps.layoutManager = LinearLayoutManager(this)
        dialogBinding.rvFlashApps.adapter = flashAdapter
        dialogBinding.rvFlashApps.itemAnimator = null

        dialogBinding.cbFlashEveryApp.isChecked = currentAllAppsMode
        dialogBinding.cbFlashEveryApp.setOnCheckedChangeListener { _, isChecked ->
            currentAllAppsMode = isChecked
            prefs.setFlashAllApps(isChecked)
            refreshDialogList()
            updateFlashSummary()
        }
        dialogBinding.rowFlashEveryApp.setOnClickListener {
            dialogBinding.cbFlashEveryApp.isChecked = !dialogBinding.cbFlashEveryApp.isChecked
        }

        dialogBinding.etFlashSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                refreshDialogList()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        refreshDialogList()

        AlertDialog.Builder(this)
            .setTitle(R.string.flash_dialog_title)
            .setView(dialogBinding.root)
            .setNeutralButton(R.string.flash_test_btn, null)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { updateFlashSummary() }
            .create()
            .also { dialog ->
                dialog.setOnShowListener {
                    // Override Test button so tapping it tests the blink pattern without closing the popup.
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                        flashAlertManager.testFlash()
                    }
                }
                dialog.show()
            }
    }

    private fun setupAppList() {
        adapter = AppListAdapter(
            onToggleChanged = { app, isEnabled ->
                prefs.setAppEnabled(app.packageName, isEnabled)
                updateAppInList(app.packageName) { info ->
                    info.copy(isEnabled = isEnabled)
                }
            },
            onPickSoundClicked = { app ->
                pendingSoundPackage = app.packageName
                pendingSoundAppName = app.appName
                try {
                    pickSoundLauncher.launch(arrayOf("audio/*", "application/ogg"))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this, R.string.sound_pick_error, Toast.LENGTH_SHORT).show()
                }
            },
            onClearSoundClicked = { app ->
                prefs.clearAppSound(app.packageName)
                updateAppInList(app.packageName) { info ->
                    info.copy(soundUri = null, soundName = null)
                }
                Toast.makeText(
                    this,
                    getString(R.string.sound_cleared, app.appName),
                    Toast.LENGTH_SHORT
                ).show()
            }
        )

        binding.rvApps.layoutManager = LinearLayoutManager(this)
        binding.rvApps.adapter = adapter
        binding.rvApps.itemAnimator = null

        binding.etSearchApps.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) =
                Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentQuery = s?.toString()?.trim().orEmpty()
                applyFilter()
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun loadInstalledApps() {
        binding.progressApps.visibility = View.VISIBLE
        binding.tvEmptyApps.visibility = View.GONE

        backgroundExecutor.execute {
            val pm = packageManager
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(launcherIntent, 0)

            val seenPackages = HashSet<String>()
            val loadedApps = ArrayList<AppInfo>(resolved.size)

            for (resolveInfo in resolved) {
                val pkg = resolveInfo.activityInfo?.packageName ?: continue
                if (pkg == packageName || !seenPackages.add(pkg)) continue

                val label = resolveInfo.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
                val icon = try {
                    resolveInfo.loadIcon(pm)
                } catch (_: Exception) {
                    null
                }

                loadedApps.add(
                    AppInfo(
                        packageName = pkg,
                        appName = label,
                        icon = icon,
                        isEnabled = prefs.isAppEnabled(pkg),
                        soundUri = prefs.getEffectiveSoundUri(pkg),
                        soundName = prefs.getEffectiveSoundName(pkg)
                    )
                )
            }

            loadedApps.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.appName })

            mainHandler.post {
                if (isDestroyed || isFinishing) return@post
                allApps = loadedApps
                binding.progressApps.visibility = View.GONE
                applyFilter()
            }
        }
    }

    private fun updateAppInList(packageName: String, transform: (AppInfo) -> AppInfo) {
        allApps = allApps.map { info ->
            if (info.packageName == packageName) transform(info) else info
        }
        applyFilter()
    }

    private fun applyFilter() {
        val filtered = if (currentQuery.isEmpty()) {
            allApps
        } else {
            allApps.filter {
                it.appName.contains(currentQuery, ignoreCase = true) ||
                    it.packageName.contains(currentQuery, ignoreCase = true)
            }
        }
        adapter.submitList(filtered)
        binding.tvAppsCount.text = getString(R.string.apps_count, filtered.size)
        binding.tvEmptyApps.visibility =
            if (binding.progressApps.visibility == View.GONE && filtered.isEmpty()) {
                View.VISIBLE
            } else {
                View.GONE
            }
    }

    private fun persistReadPermission(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Some providers may not grant persistable permissions; still try storing URI.
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (cursor.moveToFirst() && index >= 0) {
                        cursor.getString(index)
                    } else {
                        null
                    }
                } ?: uri.lastPathSegment?.substringAfterLast('/')
        } catch (_: Exception) {
            uri.lastPathSegment?.substringAfterLast('/')
        }
    }

    private fun openSettingsSafely(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "Unable to open system settings.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val PREVIEW_HIDE_DELAY_MS = 1500L
        private const val STATE_PENDING_PKG = "pending_sound_pkg"
        private const val STATE_PENDING_APP_NAME = "pending_sound_app_name"
    }
}
