package com.isackdevs.jamask

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import com.isackdevs.jamask.databinding.ActivityMainBinding
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PrefsManager
    private lateinit var overlayManager: BannerOverlayManager
    private lateinit var adapter: AppListAdapter

    private val backgroundExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var allApps: List<AppInfo> = emptyList()
    private var currentQuery: String = ""
    private var pendingSoundPackage: String? = null
    private var pendingSoundAppName: String? = null
    private var overlayWarningShownInGesture = false

    private val pickSoundLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            val targetPkg = pendingSoundPackage ?: return@registerForActivityResult
            pendingSoundPackage = null
            pendingSoundAppName = null

            if (uri == null) return@registerForActivityResult

            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // Some providers may not grant persistable permissions; still try storing URI.
            }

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

        applyWindowInsets()
        setupPermissionsSection()
        setupPositionSliders()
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

        updatePermissionStatuses()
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
    }

    private fun isNotificationAccessGranted(): Boolean {
        val enabledPackages = NotificationManagerCompat.getEnabledListenerPackages(this)
        return enabledPackages.contains(packageName)
    }

    private fun setupPositionSliders() {
        val metrics = resources.displayMetrics
        val maxWidth = maxOf(0, metrics.widthPixels)
        val maxHeight = maxOf(0, metrics.heightPixels)

        binding.seekBarX.max = maxWidth
        binding.seekBarY.max = maxHeight

        val initialX = prefs.getBannerX(dp(16)).coerceIn(0, maxWidth)
        val initialY = prefs.getBannerY(dp(48)).coerceIn(0, maxHeight)

        binding.seekBarX.progress = initialX
        binding.seekBarY.progress = initialY
        updateCoordinateLabels(initialX, initialY)

        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val x = binding.seekBarX.progress
                val y = binding.seekBarY.progress
                updateCoordinateLabels(x, y)

                if (!fromUser) return

                if (overlayManager.canDrawOverlays()) {
                    overlayManager.updatePreviewPosition(x, y)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                seekBar?.parent?.requestDisallowInterceptTouchEvent(true)
                overlayWarningShownInGesture = false
                if (overlayManager.canDrawOverlays()) {
                    overlayManager.showPreviewBanner(
                        binding.seekBarX.progress,
                        binding.seekBarY.progress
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

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                seekBar?.parent?.requestDisallowInterceptTouchEvent(false)
                val x = binding.seekBarX.progress
                val y = binding.seekBarY.progress
                prefs.saveBannerPosition(x, y)
                if (overlayManager.canDrawOverlays()) {
                    overlayManager.scheduleHidePreview(PREVIEW_HIDE_DELAY_MS)
                }
            }
        }

        binding.seekBarX.setOnSeekBarChangeListener(listener)
        binding.seekBarY.setOnSeekBarChangeListener(listener)

        binding.btnTestBanner.setOnClickListener {
            if (!overlayManager.canDrawOverlays()) {
                Toast.makeText(this, R.string.toast_overlay_required, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val x = binding.seekBarX.progress
            val y = binding.seekBarY.progress
            overlayManager.showNotificationBanner(
                title = getString(R.string.app_name),
                message = "Sample banner at X=$x, Y=$y — swipe up to dismiss",
                icon = ContextCompat.getDrawable(this, R.mipmap.ic_launcher_round),
                x = x,
                y = y,
                sourcePackage = null,
                contentIntent = null
            )
        }
    }

    private fun updateCoordinateLabels(x: Int, y: Int) {
        binding.tvValueX.text = getString(R.string.coords_format, x)
        binding.tvValueY.text = getString(R.string.coords_format, y)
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
                        soundUri = prefs.getAppSoundUri(pkg),
                        soundName = prefs.getAppSoundName(pkg)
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
