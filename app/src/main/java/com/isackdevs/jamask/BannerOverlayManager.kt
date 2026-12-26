package com.isackdevs.jamask

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.content.ContextCompat
import com.isackdevs.jamask.databinding.BannerOverlayBinding
import kotlin.math.abs

class BannerOverlayManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val windowManager =
        appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop

    // Ordered oldest (index 0) to newest/top (lastIndex)
    private val activeBanners = ArrayList<BannerEntry>()

    private var currentScalePercent = PrefsManager.DEFAULT_BANNER_SCALE
    private var currentThemeMode = PrefsManager.THEME_AUTO

    private class BannerEntry(
        val binding: BannerOverlayBinding,
        val layoutParams: WindowManager.LayoutParams,
        val isPreview: Boolean,
        val isCall: Boolean,
        val isAlarm: Boolean,
        var notificationKey: String?,
        var sourcePackage: String?,
        var contentIntent: PendingIntent?,
        var acceptIntent: PendingIntent? = null,
        var declineIntent: PendingIntent? = null,
        var snoozeIntent: PendingIntent? = null,
        var stopIntent: PendingIntent? = null,
        var acceptFallback: (() -> Unit)? = null,
        var declineFallback: (() -> Unit)? = null,
        var autoDismissDelayMs: Long = PrefsManager.DEFAULT_DURATION_MS,
        var appliedScalePercent: Int = PrefsManager.DEFAULT_BANNER_SCALE,
        var appliedThemeMode: Int = PrefsManager.THEME_AUTO,
        var isUserTouching: Boolean = false,
        var isDismissing: Boolean = false
    ) {
        var autoDismissRunnable: Runnable? = null
    }

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(appContext)

    fun hasActiveCallBanner(): Boolean = activeBanners.any { it.isCall && !it.isDismissing }

    fun showNotificationBanner(
        title: String,
        message: String,
        icon: Drawable?,
        appBadgeIcon: Drawable? = null,
        timeLabel: String = appContext.getString(R.string.preview_time),
        x: Int,
        y: Int,
        scalePercent: Int = PrefsManager.DEFAULT_BANNER_SCALE,
        themeMode: Int = PrefsManager.THEME_AUTO,
        durationMs: Long = PrefsManager.DEFAULT_DURATION_MS,
        sourcePackage: String?,
        contentIntent: PendingIntent?
    ) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post

            // Clear any preview banners before stacking a real notification.
            activeBanners.filter { it.isPreview }.toList().forEach {
                removeEntryImmediately(it)
            }

            // Cap stack size (prefer evicting oldest non-call/non-alarm banner first).
            while (activeBanners.size >= MAX_STACKED_BANNERS) {
                val oldestToEvict = activeBanners.firstOrNull { !it.isCall && !it.isAlarm } ?: activeBanners.first()
                removeEntryImmediately(oldestToEvict)
            }

            val clampedScale = scalePercent.coerceIn(
                PrefsManager.MIN_BANNER_SCALE,
                PrefsManager.MAX_BANNER_SCALE
            )
            currentScalePercent = clampedScale
            currentThemeMode = themeMode

            val clampedDuration =
                durationMs.coerceIn(PrefsManager.MIN_DURATION_MS, PrefsManager.MAX_DURATION_MS)
            val entry = attachNewBanner(
                title = title,
                message = message,
                timeLabel = timeLabel,
                icon = icon,
                appBadgeIcon = appBadgeIcon,
                x = x,
                y = y,
                scalePercent = clampedScale,
                themeMode = themeMode,
                isPreview = false,
                isCall = false,
                isAlarm = false,
                notificationKey = null,
                sourcePackage = sourcePackage,
                contentIntent = contentIntent,
                acceptIntent = null,
                declineIntent = null,
                snoozeIntent = null,
                stopIntent = null,
                acceptFallback = null,
                declineFallback = null,
                autoDismissDelayMs = clampedDuration
            ) ?: return@post

            // Gently recede any existing banners underneath the new pop-down banner.
            updateStackTransforms(excludeEntry = entry)

            // Schedule auto-dismiss using the user's configured duration.
            scheduleAutoDismiss(entry, clampedDuration)
        }
    }

    fun showIncomingCallBanner(
        notificationKey: String?,
        title: String,
        message: String,
        icon: Drawable?,
        appBadgeIcon: Drawable? = null,
        x: Int,
        y: Int,
        scalePercent: Int = PrefsManager.DEFAULT_BANNER_SCALE,
        themeMode: Int = PrefsManager.THEME_AUTO,
        sourcePackage: String?,
        contentIntent: PendingIntent?,
        acceptIntent: PendingIntent?,
        declineIntent: PendingIntent?,
        acceptFallback: (() -> Unit)? = null,
        declineFallback: (() -> Unit)? = null
    ) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post

            val clampedScale = scalePercent.coerceIn(
                PrefsManager.MIN_BANNER_SCALE,
                PrefsManager.MAX_BANNER_SCALE
            )
            currentScalePercent = clampedScale
            currentThemeMode = themeMode

            // Avoid stacking duplicate banners when:
            // 1. The same ringing call notification updates, OR
            // 2. A Phone notification enriches an already-visible SIM fallback call banner.
            val existingCall = activeBanners.lastOrNull {
                it.isCall && !it.isDismissing && (
                    (!notificationKey.isNullOrBlank() && it.notificationKey == notificationKey) ||
                        it.notificationKey == CallStateMonitor.SIM_CALL_KEY
                    )
            }
            if (existingCall != null && existingCall.binding.root.isAttachedToWindow) {
                if (!notificationKey.isNullOrBlank()) {
                    existingCall.notificationKey = notificationKey
                }
                if (!sourcePackage.isNullOrBlank()) {
                    existingCall.sourcePackage = sourcePackage
                }
                if (contentIntent != null) {
                    existingCall.contentIntent = contentIntent
                }
                if (acceptIntent != null) {
                    existingCall.acceptIntent = acceptIntent
                }
                if (declineIntent != null) {
                    existingCall.declineIntent = declineIntent
                }
                if (acceptFallback != null) {
                    existingCall.acceptFallback = acceptFallback
                }
                if (declineFallback != null) {
                    existingCall.declineFallback = declineFallback
                }
                bindContent(
                    existingCall.binding,
                    title = title,
                    message = message,
                    timeLabel = "",
                    icon = icon,
                    appBadgeIcon = appBadgeIcon,
                    showCallActions = true
                )
                applyThemeIfChanged(existingCall, themeMode)
                val scaleChanged = applyScaleIfChanged(existingCall, clampedScale)
                applyClampedPosition(existingCall, x, y, remeasure = scaleChanged)
                return@post
            }

            // Clear previews before presenting incoming call banner.
            activeBanners.filter { it.isPreview }.toList().forEach {
                removeEntryImmediately(it)
            }

            while (activeBanners.size >= MAX_STACKED_BANNERS) {
                val oldestToEvict = activeBanners.firstOrNull { !it.isCall && !it.isAlarm } ?: activeBanners.first()
                removeEntryImmediately(oldestToEvict)
            }

            val entry = attachNewBanner(
                title = title,
                message = message,
                timeLabel = "",
                icon = icon,
                appBadgeIcon = appBadgeIcon,
                x = x,
                y = y,
                scalePercent = clampedScale,
                themeMode = themeMode,
                isPreview = false,
                isCall = true,
                isAlarm = false,
                notificationKey = notificationKey,
                sourcePackage = sourcePackage,
                contentIntent = contentIntent,
                acceptIntent = acceptIntent,
                declineIntent = declineIntent,
                snoozeIntent = null,
                stopIntent = null,
                acceptFallback = acceptFallback,
                declineFallback = declineFallback,
                autoDismissDelayMs = CALL_MAX_DURATION_MS
            ) ?: return@post

            updateStackTransforms(excludeEntry = entry)

            // Safety timeout so ringing banner never gets stuck indefinitely if a removal callback is missed.
            scheduleAutoDismiss(entry, CALL_MAX_DURATION_MS)
        }
    }

    fun showAlarmBanner(
        notificationKey: String?,
        title: String,
        message: String,
        icon: Drawable?,
        appBadgeIcon: Drawable? = null,
        x: Int,
        y: Int,
        scalePercent: Int = PrefsManager.DEFAULT_BANNER_SCALE,
        themeMode: Int = PrefsManager.THEME_AUTO,
        sourcePackage: String?,
        contentIntent: PendingIntent?,
        snoozeIntent: PendingIntent?,
        stopIntent: PendingIntent?
    ) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post

            val clampedScale = scalePercent.coerceIn(
                PrefsManager.MIN_BANNER_SCALE,
                PrefsManager.MAX_BANNER_SCALE
            )
            currentScalePercent = clampedScale
            currentThemeMode = themeMode

            // Avoid stacking duplicate banners when the same ringing alarm notification updates.
            if (!notificationKey.isNullOrBlank()) {
                val existingAlarm = activeBanners.lastOrNull {
                    it.isAlarm && !it.isDismissing && it.notificationKey == notificationKey
                }
                if (existingAlarm != null && existingAlarm.binding.root.isAttachedToWindow) {
                    existingAlarm.contentIntent = contentIntent ?: existingAlarm.contentIntent
                    existingAlarm.snoozeIntent = snoozeIntent ?: existingAlarm.snoozeIntent
                    existingAlarm.stopIntent = stopIntent ?: existingAlarm.stopIntent
                    bindContent(
                        existingAlarm.binding,
                        title = title,
                        message = message,
                        timeLabel = "",
                        icon = icon,
                        appBadgeIcon = appBadgeIcon,
                        showCallActions = false,
                        showAlarmActions = true,
                        hasSnoozeAction = existingAlarm.snoozeIntent != null,
                        hasStopAction = existingAlarm.stopIntent != null
                    )
                    applyThemeIfChanged(existingAlarm, themeMode)
                    val scaleChanged = applyScaleIfChanged(existingAlarm, clampedScale)
                    applyClampedPosition(existingAlarm, x, y, remeasure = scaleChanged)
                    return@post
                }
            }

            activeBanners.filter { it.isPreview }.toList().forEach {
                removeEntryImmediately(it)
            }

            while (activeBanners.size >= MAX_STACKED_BANNERS) {
                val oldestToEvict = activeBanners.firstOrNull { !it.isCall && !it.isAlarm } ?: activeBanners.first()
                removeEntryImmediately(oldestToEvict)
            }

            val entry = attachNewBanner(
                title = title,
                message = message,
                timeLabel = "",
                icon = icon,
                appBadgeIcon = appBadgeIcon,
                x = x,
                y = y,
                scalePercent = clampedScale,
                themeMode = themeMode,
                isPreview = false,
                isCall = false,
                isAlarm = true,
                notificationKey = notificationKey,
                sourcePackage = sourcePackage,
                contentIntent = contentIntent,
                acceptIntent = null,
                declineIntent = null,
                snoozeIntent = snoozeIntent,
                stopIntent = stopIntent,
                acceptFallback = null,
                declineFallback = null,
                autoDismissDelayMs = ALARM_MAX_DURATION_MS
            ) ?: return@post

            updateStackTransforms(excludeEntry = entry)

            scheduleAutoDismiss(entry, ALARM_MAX_DURATION_MS)
        }
    }

    fun dismissCallByNotificationKey(notificationKey: String?) {
        if (notificationKey.isNullOrBlank()) return
        mainHandler.post {
            activeBanners
                .filter { (it.isCall || it.isAlarm) && it.notificationKey == notificationKey }
                .toList()
                .forEach { dismissEntry(it, animate = true) }
        }
    }

    fun dismissCallsFromPackage(packageName: String?) {
        if (packageName.isNullOrBlank()) return
        mainHandler.post {
            activeBanners
                .filter { it.isCall && it.sourcePackage == packageName }
                .toList()
                .forEach { dismissEntry(it, animate = true) }
        }
    }

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }

    fun showPreviewBanner(
        x: Int,
        y: Int,
        scalePercent: Int = currentScalePercent,
        themeMode: Int = currentThemeMode
    ) {
        runOnMain {
            if (!canDrawOverlays()) return@runOnMain

            val clampedScale = scalePercent.coerceIn(
                PrefsManager.MIN_BANNER_SCALE,
                PrefsManager.MAX_BANNER_SCALE
            )
            currentScalePercent = clampedScale
            currentThemeMode = themeMode

            // Reuse an existing preview (even if mid-fade-out) to avoid flicker/invisible frames.
            val existingPreview = activeBanners.lastOrNull { it.isPreview }
            if (existingPreview != null && existingPreview.binding.root.isAttachedToWindow) {
                existingPreview.isDismissing = false
                cancelAutoDismiss(existingPreview)
                existingPreview.binding.bannerContainer.animate().setListener(null).cancel()
                existingPreview.binding.bannerContainer.alpha = 1f
                existingPreview.binding.bannerContainer.translationY = 0f
                existingPreview.binding.bannerContainer.scaleX = 1f
                existingPreview.binding.bannerContainer.scaleY = 1f
                applyThemeIfChanged(existingPreview, themeMode)
                val scaleChanged = applyScaleIfChanged(existingPreview, clampedScale)
                applyClampedPosition(existingPreview, x, y, remeasure = scaleChanged)
                return@runOnMain
            }

            // Replace everything with a single clean preview banner.
            dismissAllImmediately()

            val avatar = ContextCompat.getDrawable(appContext, R.drawable.ic_preview_avatar)
            val badge = ContextCompat.getDrawable(appContext, R.mipmap.ic_launcher_round)
            attachNewBanner(
                title = appContext.getString(R.string.preview_title),
                message = appContext.getString(R.string.preview_message),
                timeLabel = appContext.getString(R.string.preview_time),
                icon = avatar,
                appBadgeIcon = badge,
                x = x,
                y = y,
                scalePercent = clampedScale,
                themeMode = themeMode,
                isPreview = true,
                isCall = false,
                isAlarm = false,
                notificationKey = null,
                sourcePackage = null,
                contentIntent = null,
                acceptIntent = null,
                declineIntent = null,
                snoozeIntent = null,
                stopIntent = null,
                acceptFallback = null,
                declineFallback = null,
                autoDismissDelayMs = PREVIEW_HIDE_DELAY_MS
            )
        }
    }

    fun updatePreview(x: Int, y: Int, scalePercent: Int, themeMode: Int = currentThemeMode) {
        runOnMain {
            if (!canDrawOverlays()) return@runOnMain

            val clampedScale = scalePercent.coerceIn(
                PrefsManager.MIN_BANNER_SCALE,
                PrefsManager.MAX_BANNER_SCALE
            )
            currentScalePercent = clampedScale
            currentThemeMode = themeMode

            val existingPreview = activeBanners.lastOrNull { it.isPreview }
            if (existingPreview == null || !existingPreview.binding.root.isAttachedToWindow) {
                showPreviewBanner(x, y, clampedScale, themeMode)
                return@runOnMain
            }

            existingPreview.isDismissing = false
            cancelAutoDismiss(existingPreview)
            existingPreview.binding.bannerContainer.animate().setListener(null).cancel()
            existingPreview.binding.bannerContainer.alpha = 1f
            existingPreview.binding.bannerContainer.translationY = 0f
            existingPreview.binding.bannerContainer.scaleX = 1f
            existingPreview.binding.bannerContainer.scaleY = 1f
            applyThemeIfChanged(existingPreview, themeMode)
            val scaleChanged = applyScaleIfChanged(existingPreview, clampedScale)
            applyClampedPosition(existingPreview, x, y, remeasure = scaleChanged)
        }
    }

    fun scheduleHidePreview(delayMs: Long = PREVIEW_HIDE_DELAY_MS) {
        runOnMain {
            activeBanners.filter { it.isPreview }.forEach { entry ->
                entry.autoDismissDelayMs = delayMs
                scheduleAutoDismiss(entry, delayMs)
            }
        }
    }

    fun dismissIfPreview() {
        mainHandler.post {
            activeBanners.filter { it.isPreview }.toList().forEach {
                removeEntryImmediately(it)
            }
        }
    }

    fun dismissAllImmediately() {
        mainHandler.post {
            activeBanners.toList().forEach { removeEntryImmediately(it) }
        }
    }

    private fun attachNewBanner(
        title: String,
        message: String,
        timeLabel: String,
        icon: Drawable?,
        appBadgeIcon: Drawable?,
        x: Int,
        y: Int,
        scalePercent: Int,
        themeMode: Int,
        isPreview: Boolean,
        isCall: Boolean,
        isAlarm: Boolean,
        notificationKey: String?,
        sourcePackage: String?,
        contentIntent: PendingIntent?,
        acceptIntent: PendingIntent?,
        declineIntent: PendingIntent?,
        snoozeIntent: PendingIntent?,
        stopIntent: PendingIntent?,
        acceptFallback: (() -> Unit)?,
        declineFallback: (() -> Unit)?,
        autoDismissDelayMs: Long
    ): BannerEntry? {
        val themedContext = ContextThemeWrapper(appContext, R.style.Theme_JaMask)
        val inflater = LayoutInflater.from(themedContext)
        val overlayBinding = BannerOverlayBinding.inflate(inflater)

        setupOutlineClipping(overlayBinding)
        bindContent(
            overlayBinding = overlayBinding,
            title = title,
            message = message,
            timeLabel = timeLabel,
            icon = icon,
            appBadgeIcon = appBadgeIcon,
            showCallActions = isCall,
            showAlarmActions = isAlarm,
            hasSnoozeAction = snoozeIntent != null,
            hasStopAction = stopIntent != null
        )
        applyTheme(overlayBinding, themeMode)
        applyScale(overlayBinding, scalePercent)

        val root = overlayBinding.root
        val container = overlayBinding.bannerContainer
        val (clampedX, clampedY) = clampCoordinates(root, x, y)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = clampedX
            this.y = clampedY
        }

        val entry = BannerEntry(
            binding = overlayBinding,
            layoutParams = params,
            isPreview = isPreview,
            isCall = isCall,
            isAlarm = isAlarm,
            notificationKey = notificationKey,
            sourcePackage = sourcePackage,
            contentIntent = contentIntent,
            acceptIntent = acceptIntent,
            declineIntent = declineIntent,
            snoozeIntent = snoozeIntent,
            stopIntent = stopIntent,
            acceptFallback = acceptFallback,
            declineFallback = declineFallback,
            autoDismissDelayMs = autoDismissDelayMs,
            appliedScalePercent = scalePercent,
            appliedThemeMode = themeMode
        )

        setupTouchHandling(entry)
        setupCallActionButtons(entry)
        setupAlarmActionButtons(entry)

        if (isPreview) {
            // Render live slider previews immediately at full opacity with zero entrance delay
            // so the banner tracks X, Y, and Size on the very first touch frame.
            container.alpha = 1f
            container.translationY = 0f
            container.scaleX = 1f
            container.scaleY = 1f
            return try {
                windowManager.addView(root, params)
                activeBanners.add(entry)
                entry
            } catch (e: Exception) {
                Log.w(TAG, "Failed to attach preview overlay banner", e)
                null
            }
        }

        // Start above its resting position for a crisp iOS-style pop-down entrance.
        container.alpha = 0f
        container.translationY = -dp(92).toFloat()
        container.scaleX = 0.94f
        container.scaleY = 0.94f

        return try {
            windowManager.addView(root, params)
            activeBanners.add(entry)

            // Post animation to next frame so Choreographer always renders every frame
            // immediately after WindowManager attaches the overlay surface.
            container.post {
                if (entry.isDismissing || !root.isAttachedToWindow) return@post
                container.animate().setListener(null).cancel()
                container.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(POP_DOWN_MS)
                    .setInterpolator(OvershootInterpolator(0.95f))
                    .setListener(null)
                    .start()
            }
            entry
        } catch (e: Exception) {
            Log.w(TAG, "Failed to attach overlay banner", e)
            null
        }
    }

    private fun updateStackTransforms(excludeEntry: BannerEntry? = null) {
        val lastIdx = activeBanners.lastIndex
        for (i in activeBanners.indices) {
            val item = activeBanners[i]
            if (item === excludeEntry || item.isDismissing || item.isUserTouching) continue
            val depth = lastIdx - i
            val targetTranslationY = dp(8 * depth).toFloat()
            val targetScale = (1f - 0.045f * depth).coerceAtLeast(0.86f)
            val targetAlpha = (1f - 0.16f * depth).coerceAtLeast(0.55f)

            item.binding.bannerContainer.animate().setListener(null).cancel()
            item.binding.bannerContainer.animate()
                .translationY(targetTranslationY)
                .scaleX(targetScale)
                .scaleY(targetScale)
                .alpha(targetAlpha)
                .setDuration(240L)
                .setInterpolator(DecelerateInterpolator())
                .setListener(null)
                .start()
        }
    }

    private fun cancelAutoDismiss(entry: BannerEntry) {
        entry.autoDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        entry.autoDismissRunnable = null
    }

    private fun scheduleAutoDismiss(entry: BannerEntry, delayMs: Long) {
        cancelAutoDismiss(entry)
        if (!activeBanners.contains(entry) || entry.isDismissing) return
        val runnable = Runnable { dismissEntry(entry, animate = true) }
        entry.autoDismissRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
    }

    private fun applyThemeIfChanged(entry: BannerEntry, themeMode: Int) {
        if (entry.appliedThemeMode == themeMode) return
        entry.appliedThemeMode = themeMode
        applyTheme(entry.binding, themeMode)
    }

    private fun applyScaleIfChanged(entry: BannerEntry, scalePercent: Int): Boolean {
        if (entry.appliedScalePercent == scalePercent) return false
        entry.appliedScalePercent = scalePercent
        applyScale(entry.binding, scalePercent)
        return true
    }

    private fun dismissEntry(entry: BannerEntry, animate: Boolean) {
        entry.autoDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        entry.autoDismissRunnable = null

        if (!activeBanners.contains(entry)) return

        if (!animate) {
            removeEntryImmediately(entry)
            return
        }

        if (entry.isDismissing) return
        entry.isDismissing = true

        val container = entry.binding.bannerContainer
        container.animate().setListener(null).cancel()
        container.animate()
            .alpha(0f)
            .translationY(-dp(64).toFloat())
            .scaleX(0.95f)
            .scaleY(0.95f)
            .setDuration(FADE_OUT_MS)
            .setInterpolator(DecelerateInterpolator())
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    removeEntryImmediately(entry)
                }

                override fun onAnimationCancel(animation: Animator) {
                    entry.isDismissing = false
                }
            })
            .start()
    }

    private fun removeEntryImmediately(entry: BannerEntry) {
        entry.autoDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        entry.autoDismissRunnable = null
        activeBanners.remove(entry)

        val root = entry.binding.root
        entry.binding.bannerContainer.animate().setListener(null).cancel()
        try {
            windowManager.removeViewImmediate(root)
        } catch (_: IllegalArgumentException) {
            // Already detached
        } catch (e: Exception) {
            Log.w(TAG, "Failed to remove overlay view", e)
        }

        // Bring any remaining stacked banner(s) cleanly back into focus.
        updateStackTransforms()
    }

    private fun resolveUseDarkGlass(themeMode: Int): Boolean {
        return when (themeMode) {
            PrefsManager.THEME_LIGHT -> false
            PrefsManager.THEME_DARK -> true
            else -> {
                val nightMode =
                    appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                nightMode == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    private fun applyTheme(overlayBinding: BannerOverlayBinding, themeMode: Int) {
        val useDark = resolveUseDarkGlass(themeMode)

        val bgRes = if (useDark) R.drawable.bg_banner_glass_dark else R.drawable.bg_banner_glass_light
        val ringRes = if (useDark) R.drawable.bg_badge_ring_dark else R.drawable.bg_badge_ring
        overlayBinding.bannerContainer.setBackgroundResource(bgRes)
        overlayBinding.badgeFrame.setBackgroundResource(ringRes)

        if (useDark) {
            overlayBinding.tvBannerTitle.setTextColor(Color.WHITE)
            overlayBinding.tvBannerTime.setTextColor(Color.parseColor("#B0B9CC"))
            overlayBinding.tvBannerMessage.setTextColor(Color.parseColor("#E4E8F2"))
        } else {
            overlayBinding.tvBannerTitle.setTextColor(Color.parseColor("#0F1418"))
            overlayBinding.tvBannerTime.setTextColor(Color.parseColor("#4E5860"))
            overlayBinding.tvBannerMessage.setTextColor(Color.parseColor("#1B2228"))
        }
    }

    private fun setupOutlineClipping(overlayBinding: BannerOverlayBinding) {
        overlayBinding.ivBannerIcon.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        overlayBinding.ivBannerIcon.clipToOutline = true

        overlayBinding.ivAppBadge.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val radius = minOf(view.width, view.height) * 0.24f
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        overlayBinding.ivAppBadge.clipToOutline = true
    }

    private fun bindContent(
        overlayBinding: BannerOverlayBinding,
        title: String,
        message: String,
        timeLabel: String,
        icon: Drawable?,
        appBadgeIcon: Drawable?,
        showCallActions: Boolean = false,
        showAlarmActions: Boolean = false,
        hasSnoozeAction: Boolean = false,
        hasStopAction: Boolean = false
    ) {
        overlayBinding.tvBannerTitle.text = title
        overlayBinding.tvBannerMessage.text = message

        when {
            showCallActions -> {
                overlayBinding.tvBannerTime.visibility = View.GONE
                overlayBinding.callActionsContainer.visibility = View.VISIBLE
                overlayBinding.alarmActionsContainer.visibility = View.GONE
            }
            showAlarmActions && (hasSnoozeAction || hasStopAction) -> {
                overlayBinding.tvBannerTime.visibility = View.GONE
                overlayBinding.callActionsContainer.visibility = View.GONE
                overlayBinding.alarmActionsContainer.visibility = View.VISIBLE
                overlayBinding.btnAlarmSnooze.visibility = if (hasSnoozeAction) View.VISIBLE else View.GONE
                overlayBinding.btnAlarmStop.visibility = if (hasStopAction) View.VISIBLE else View.GONE
            }
            else -> {
                overlayBinding.tvBannerTime.text = timeLabel.ifEmpty { appContext.getString(R.string.preview_time) }
                overlayBinding.tvBannerTime.visibility = View.VISIBLE
                overlayBinding.callActionsContainer.visibility = View.GONE
                overlayBinding.alarmActionsContainer.visibility = View.GONE
            }
        }

        if (icon != null) {
            overlayBinding.ivBannerIcon.setImageDrawable(icon)
        } else {
            overlayBinding.ivBannerIcon.setImageResource(R.mipmap.ic_launcher_round)
        }

        if (appBadgeIcon != null) {
            overlayBinding.ivAppBadge.setImageDrawable(appBadgeIcon)
            overlayBinding.badgeFrame.visibility = View.VISIBLE
        } else {
            overlayBinding.badgeFrame.visibility = View.GONE
        }
    }

    private fun setupAlarmActionButtons(entry: BannerEntry) {
        entry.binding.btnAlarmSnooze.setOnClickListener {
            entry.snoozeIntent?.let { sendPendingIntentWithBal(it, null) }
            dismissEntry(entry, animate = true)
        }

        entry.binding.btnAlarmStop.setOnClickListener {
            entry.stopIntent?.let { sendPendingIntentWithBal(it, null) }
            dismissEntry(entry, animate = true)
        }
    }

    private fun setupCallActionButtons(entry: BannerEntry) {
        entry.binding.btnCallAccept.setOnClickListener {
            val intent = entry.acceptIntent
            val fallback = entry.acceptFallback
            val contentIntent = entry.contentIntent
            val pkg = entry.sourcePackage
            when {
                intent != null -> sendPendingIntentWithBal(intent, pkg)
                fallback != null -> fallback.invoke()
                contentIntent != null -> sendPendingIntentWithBal(contentIntent, pkg)
                !pkg.isNullOrBlank() -> {
                    val launch = appContext.packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP
                        )
                        try {
                            appContext.startActivity(launch)
                        } catch (_: Exception) {
                            // Ignored
                        }
                    }
                }
            }
            dismissEntry(entry, animate = true)
        }

        entry.binding.btnCallDecline.setOnClickListener {
            val intent = entry.declineIntent
            val fallback = entry.declineFallback
            when {
                intent != null -> sendPendingIntentWithBal(intent, null)
                fallback != null -> fallback.invoke()
            }
            dismissEntry(entry, animate = true)
        }
    }

    private fun sendPendingIntentWithBal(pendingIntent: PendingIntent, fallbackPackage: String?): Boolean {
        var sent = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val options = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                pendingIntent.send(appContext, 0, null, null, null, null, options.toBundle())
            } else {
                pendingIntent.send()
            }
            sent = true
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "PendingIntent canceled", e)
        } catch (e: Exception) {
            Log.w(TAG, "PendingIntent send with options failed; retrying direct send", e)
            try {
                pendingIntent.send()
                sent = true
            } catch (retryError: Exception) {
                Log.w(TAG, "Direct PendingIntent send failed", retryError)
            }
        }

        if (!sent && !fallbackPackage.isNullOrBlank()) {
            try {
                val launchIntent = appContext.packageManager.getLaunchIntentForPackage(fallbackPackage)
                if (launchIntent != null) {
                    launchIntent.addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                    appContext.startActivity(launchIntent)
                    sent = true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to launch fallback package: $fallbackPackage", e)
            }
        }
        return sent
    }

    private fun applyScale(overlayBinding: BannerOverlayBinding, scalePercent: Int) {
        val scale = scalePercent.coerceIn(
            PrefsManager.MIN_BANNER_SCALE,
            PrefsManager.MAX_BANNER_SCALE
        ) / 100f

        val metrics = appContext.resources.displayMetrics
        val outerPadding = dp(6) * 2
        val baseCardWidth = minOf(metrics.widthPixels - dp(20), dp(420))
        val maxAllowedCardWidth = maxOf(dp(180), metrics.widthPixels - outerPadding - dp(4))
        val targetCardWidth = (baseCardWidth * scale).toInt().coerceIn(dp(180), maxAllowedCardWidth)

        overlayBinding.bannerContainer.layoutParams =
            overlayBinding.bannerContainer.layoutParams.apply {
                width = targetCardWidth
            }
        overlayBinding.bannerContainer.setPadding(
            dp(12 * scale),
            dp(11 * scale),
            dp(14 * scale),
            dp(11 * scale)
        )

        val bg = overlayBinding.bannerContainer.background?.mutate()
        if (bg is GradientDrawable) {
            bg.cornerRadius = dpF(22f * scale)
            overlayBinding.bannerContainer.background = bg
        }

        val avatarContainerSize = dp(44 * scale)
        val avatarSize = dp(40 * scale)
        val badgeSize = dp(18 * scale)
        val badgeRingPad = maxOf(1, dp(1.5f * scale))

        overlayBinding.avatarContainer.layoutParams =
            overlayBinding.avatarContainer.layoutParams.apply {
                width = avatarContainerSize
                height = avatarContainerSize
            }
        overlayBinding.ivBannerIcon.layoutParams =
            overlayBinding.ivBannerIcon.layoutParams.apply {
                width = avatarSize
                height = avatarSize
            }
        overlayBinding.badgeFrame.layoutParams =
            overlayBinding.badgeFrame.layoutParams.apply {
                width = badgeSize
                height = badgeSize
            }
        overlayBinding.badgeFrame.setPadding(badgeRingPad, badgeRingPad, badgeRingPad, badgeRingPad)
        val badgeBg = overlayBinding.badgeFrame.background?.mutate()
        if (badgeBg is GradientDrawable) {
            badgeBg.cornerRadius = dpF(5f * scale)
            overlayBinding.badgeFrame.background = badgeBg
        }

        val textLp = overlayBinding.textContainer.layoutParams as ViewGroup.MarginLayoutParams
        textLp.marginStart = dp(11 * scale)
        overlayBinding.textContainer.layoutParams = textLp

        overlayBinding.tvBannerTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f * scale)
        overlayBinding.tvBannerTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * scale)
        overlayBinding.tvBannerMessage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f * scale)

        val msgLp = overlayBinding.tvBannerMessage.layoutParams as ViewGroup.MarginLayoutParams
        msgLp.topMargin = dp(2 * scale)
        overlayBinding.tvBannerMessage.layoutParams = msgLp

        // Scale call Accept / Decline buttons cleanly
        val callBtnSize = dp(36 * scale)
        val callBtnPad = dp(8 * scale)
        val callGroupLp = overlayBinding.callActionsContainer.layoutParams as ViewGroup.MarginLayoutParams
        callGroupLp.marginStart = dp(10 * scale)
        overlayBinding.callActionsContainer.layoutParams = callGroupLp

        overlayBinding.btnCallDecline.layoutParams =
            overlayBinding.btnCallDecline.layoutParams.apply {
                width = callBtnSize
                height = callBtnSize
            }
        overlayBinding.btnCallDecline.setPadding(callBtnPad, callBtnPad, callBtnPad, callBtnPad)

        overlayBinding.btnCallAccept.layoutParams =
            (overlayBinding.btnCallAccept.layoutParams as ViewGroup.MarginLayoutParams).apply {
                width = callBtnSize
                height = callBtnSize
                marginStart = dp(8 * scale)
            }
        overlayBinding.btnCallAccept.setPadding(callBtnPad, callBtnPad, callBtnPad, callBtnPad)

        // Scale alarm Snooze / Stop buttons cleanly
        val alarmGroupLp = overlayBinding.alarmActionsContainer.layoutParams as ViewGroup.MarginLayoutParams
        alarmGroupLp.marginStart = dp(10 * scale)
        overlayBinding.alarmActionsContainer.layoutParams = alarmGroupLp

        overlayBinding.btnAlarmSnooze.layoutParams =
            overlayBinding.btnAlarmSnooze.layoutParams.apply {
                width = callBtnSize
                height = callBtnSize
            }
        overlayBinding.btnAlarmSnooze.setPadding(callBtnPad, callBtnPad, callBtnPad, callBtnPad)

        overlayBinding.btnAlarmStop.layoutParams =
            (overlayBinding.btnAlarmStop.layoutParams as ViewGroup.MarginLayoutParams).apply {
                width = callBtnSize
                height = callBtnSize
                marginStart = dp(8 * scale)
            }
        val stopPad = dp(9 * scale)
        overlayBinding.btnAlarmStop.setPadding(stopPad, stopPad, stopPad, stopPad)

        overlayBinding.ivBannerIcon.invalidateOutline()
        overlayBinding.ivAppBadge.invalidateOutline()
        overlayBinding.root.requestLayout()
    }

    private fun applyClampedPosition(entry: BannerEntry, x: Int, y: Int, remeasure: Boolean = true) {
        val (clampedX, clampedY) = clampCoordinates(entry.binding.root, x, y, remeasure)
        if (entry.layoutParams.x == clampedX && entry.layoutParams.y == clampedY && !remeasure) {
            return
        }
        entry.layoutParams.x = clampedX
        entry.layoutParams.y = clampedY
        try {
            windowManager.updateViewLayout(entry.binding.root, entry.layoutParams)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Overlay view no longer attached during position update", e)
            removeEntryImmediately(entry)
        }
    }

    private fun clampCoordinates(view: View, x: Int, y: Int, remeasure: Boolean = true): Pair<Int, Int> {
        val metrics = appContext.resources.displayMetrics
        val viewWidth: Int
        val viewHeight: Int
        if (remeasure || view.measuredWidth <= 0 || view.measuredHeight <= 0) {
            val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            view.measure(spec, spec)
            viewWidth = view.measuredWidth
            viewHeight = view.measuredHeight
        } else {
            viewWidth = view.measuredWidth
            viewHeight = view.measuredHeight
        }
        // Allow smooth horizontal placement across the full screen width even at 100% scale,
        // while keeping at least 80dp of the banner visible so it can never be lost off-screen.
        val minVisibleWidth = minOf(viewWidth, dp(80))
        val maxX = maxOf(0, metrics.widthPixels - minVisibleWidth)
        val maxY = maxOf(0, metrics.heightPixels - viewHeight)
        return Pair(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchHandling(entry: BannerEntry) {
        val container = entry.binding.bannerContainer
        var downRawY = 0f
        var downRawX = 0f
        var isDraggingUp = false
        var hasMoved = false
        val dismissThreshold = dp(32).toFloat()
        val maxPullDown = dp(28).toFloat()

        fun springBackAndResumeDismiss() {
            entry.isUserTouching = false
            container.animate().setListener(null).cancel()
            container.animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(180L)
                .setInterpolator(DecelerateInterpolator())
                .setListener(null)
                .start()
            // Always guarantee auto-dismiss runs after any non-dismissing interaction
            // (including pulling down or catching a fading banner) so it never gets stuck.
            if (activeBanners.contains(entry) && !entry.isDismissing) {
                scheduleAutoDismiss(entry, entry.autoDismissDelayMs)
            }
        }

        entry.binding.root.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    isDraggingUp = false
                    hasMoved = false
                    entry.isUserTouching = true
                    // If the user grabbed a banner that was mid-fade-out, cancel dismissal cleanly
                    // instead of leaving it permanently stuck with isDismissing = true and no timer.
                    entry.isDismissing = false
                    cancelAutoDismiss(entry)
                    container.animate().setListener(null).cancel()
                    container.animate()
                        .alpha(1f)
                        .scaleX(0.985f)
                        .scaleY(0.985f)
                        .setDuration(90L)
                        .start()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val deltaX = event.rawX - downRawX
                    val deltaY = event.rawY - downRawY
                    if (abs(deltaX) > touchSlop || abs(deltaY) > touchSlop) {
                        hasMoved = true
                    }
                    when {
                        deltaY < -touchSlop -> {
                            isDraggingUp = true
                            container.translationY = deltaY
                            val progress = (abs(deltaY) / dp(100).toFloat()).coerceIn(0f, 1f)
                            container.alpha = 1f - progress * 0.65f
                        }
                        deltaY > touchSlop -> {
                            isDraggingUp = false
                            // Subtle rubber-band pull down so moving slightly downward feels natural.
                            container.translationY = (deltaY * 0.28f).coerceAtMost(maxPullDown)
                            container.alpha = 1f
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val deltaX = event.rawX - downRawX
                    val deltaY = event.rawY - downRawY

                    when {
                        isDraggingUp && deltaY <= -dismissThreshold -> {
                            entry.isUserTouching = false
                            dismissEntry(entry, animate = true)
                        }

                        !hasMoved && abs(deltaX) < touchSlop && abs(deltaY) < touchSlop -> {
                            entry.isUserTouching = false
                            v.performClick()
                            handleBannerTap(entry)
                        }

                        else -> springBackAndResumeDismiss()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    springBackAndResumeDismiss()
                    true
                }

                else -> false
            }
        }
    }

    private fun handleBannerTap(entry: BannerEntry) {
        if (!entry.isPreview) {
            val pendingIntent = entry.contentIntent
            val pkg = entry.sourcePackage
            if (pendingIntent != null) {
                sendPendingIntentWithBal(pendingIntent, pkg)
            } else if (!pkg.isNullOrBlank()) {
                try {
                    val launchIntent =
                        appContext.packageManager.getLaunchIntentForPackage(pkg)
                    if (launchIntent != null) {
                        launchIntent.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP
                        )
                        appContext.startActivity(launchIntent)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to launch source app: $pkg", e)
                }
            }
        }

        dismissEntry(entry, animate = true)
    }

    private fun dp(value: Int): Int =
        (value * appContext.resources.displayMetrics.density).toInt()

    private fun dp(value: Float): Int =
        (value * appContext.resources.displayMetrics.density).toInt()

    private fun dpF(value: Float): Float =
        value * appContext.resources.displayMetrics.density

    companion object {
        private const val TAG = "BannerOverlayManager"
        private const val MAX_STACKED_BANNERS = 3
        private const val PREVIEW_HIDE_DELAY_MS = 1500L
        private const val CALL_MAX_DURATION_MS = 35000L
        private const val ALARM_MAX_DURATION_MS = 60000L
        private const val POP_DOWN_MS = 360L
        private const val FADE_OUT_MS = 220L

        @Volatile
        private var instance: BannerOverlayManager? = null

        fun getInstance(context: Context): BannerOverlayManager =
            instance ?: synchronized(this) {
                instance ?: BannerOverlayManager(context).also { instance = it }
            }
    }
}
