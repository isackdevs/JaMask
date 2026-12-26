package com.isackdevs.jamask

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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
import androidx.core.content.ContextCompat
import com.isackdevs.jamask.databinding.BannerOverlayBinding
import kotlin.math.abs

class BannerOverlayManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val windowManager =
        appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop

    private var binding: BannerOverlayBinding? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isPreviewVisible = false
    private var isDismissing = false
    private var currentScalePercent = PrefsManager.DEFAULT_BANNER_SCALE

    private var currentPackageName: String? = null
    private var currentContentIntent: PendingIntent? = null

    private val autoDismissRunnable = Runnable {
        dismissBanner(animate = true)
    }

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(appContext)

    fun showNotificationBanner(
        title: String,
        message: String,
        icon: Drawable?,
        appBadgeIcon: Drawable? = null,
        timeLabel: String = appContext.getString(R.string.preview_time),
        x: Int,
        y: Int,
        scalePercent: Int = PrefsManager.DEFAULT_BANNER_SCALE,
        sourcePackage: String?,
        contentIntent: PendingIntent?
    ) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post

            mainHandler.removeCallbacks(autoDismissRunnable)
            isPreviewVisible = false
            isDismissing = false
            currentScalePercent = scalePercent.coerceIn(
                PrefsManager.MIN_BANNER_SCALE,
                PrefsManager.MAX_BANNER_SCALE
            )
            currentPackageName = sourcePackage
            currentContentIntent = contentIntent

            val existing = binding
            if (existing != null && existing.root.isAttachedToWindow) {
                existing.root.animate().setListener(null).cancel()
                existing.root.alpha = 1f
                existing.root.translationY = 0f
                bindContent(existing, title, message, timeLabel, icon, appBadgeIcon)
                applyScale(existing, currentScalePercent)
                applyClampedPosition(existing.root, x, y)
                mainHandler.postDelayed(autoDismissRunnable, AUTO_DISMISS_MS)
                return@post
            }

            removeViewImmediately()
            attachNewBanner(
                title = title,
                message = message,
                timeLabel = timeLabel,
                icon = icon,
                appBadgeIcon = appBadgeIcon,
                x = x,
                y = y,
                scalePercent = currentScalePercent,
                animateIn = true
            )
            mainHandler.postDelayed(autoDismissRunnable, AUTO_DISMISS_MS)
        }
    }

    fun showPreviewBanner(
        x: Int,
        y: Int,
        scalePercent: Int = currentScalePercent
    ) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post

            mainHandler.removeCallbacks(autoDismissRunnable)
            isDismissing = false
            currentScalePercent = scalePercent.coerceIn(
                PrefsManager.MIN_BANNER_SCALE,
                PrefsManager.MAX_BANNER_SCALE
            )
            currentPackageName = null
            currentContentIntent = null

            val existing = binding
            if (existing != null && isPreviewVisible && existing.root.isAttachedToWindow) {
                existing.root.animate().setListener(null).cancel()
                existing.root.alpha = 1f
                existing.root.translationY = 0f
                applyScale(existing, currentScalePercent)
                applyClampedPosition(existing.root, x, y)
                return@post
            }

            val avatar = ContextCompat.getDrawable(appContext, R.drawable.ic_preview_avatar)
            val badge = ContextCompat.getDrawable(appContext, R.mipmap.ic_launcher_round)
            val title = appContext.getString(R.string.preview_title)
            val message = appContext.getString(R.string.preview_message)
            val timeLabel = appContext.getString(R.string.preview_time)

            if (existing != null && existing.root.isAttachedToWindow) {
                isPreviewVisible = true
                existing.root.animate().setListener(null).cancel()
                existing.root.alpha = 1f
                existing.root.translationY = 0f
                bindContent(existing, title, message, timeLabel, avatar, badge)
                applyScale(existing, currentScalePercent)
                applyClampedPosition(existing.root, x, y)
                return@post
            }

            removeViewImmediately()
            isPreviewVisible = true
            attachNewBanner(
                title = title,
                message = message,
                timeLabel = timeLabel,
                icon = avatar,
                appBadgeIcon = badge,
                x = x,
                y = y,
                scalePercent = currentScalePercent,
                animateIn = true
            )
        }
    }

    fun updatePreviewPosition(x: Int, y: Int) {
        updatePreview(x, y, currentScalePercent)
    }

    fun updatePreview(x: Int, y: Int, scalePercent: Int) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post

            currentScalePercent = scalePercent.coerceIn(
                PrefsManager.MIN_BANNER_SCALE,
                PrefsManager.MAX_BANNER_SCALE
            )

            val existing = binding
            if (existing == null || !existing.root.isAttachedToWindow || !isPreviewVisible) {
                showPreviewBanner(x, y, currentScalePercent)
                return@post
            }

            mainHandler.removeCallbacks(autoDismissRunnable)
            applyScale(existing, currentScalePercent)
            applyClampedPosition(existing.root, x, y)
        }
    }

    fun scheduleHidePreview(delayMs: Long = PREVIEW_HIDE_DELAY_MS) {
        mainHandler.post {
            mainHandler.removeCallbacks(autoDismissRunnable)
            if (isPreviewVisible && binding != null) {
                mainHandler.postDelayed(autoDismissRunnable, delayMs)
            }
        }
    }

    fun dismissIfPreview() {
        mainHandler.post {
            if (isPreviewVisible) {
                dismissBanner(animate = false)
            }
        }
    }

    fun dismissBanner(animate: Boolean = true) {
        mainHandler.post {
            mainHandler.removeCallbacks(autoDismissRunnable)
            val view = binding?.root ?: run {
                isPreviewVisible = false
                isDismissing = false
                return@post
            }

            if (!animate) {
                removeViewImmediately()
                return@post
            }

            if (isDismissing) return@post
            isDismissing = true

            view.animate().setListener(null).cancel()
            view.animate()
                .alpha(0f)
                .translationY(-dp(28).toFloat())
                .setDuration(FADE_OUT_MS)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (isDismissing) {
                            removeViewImmediately()
                        }
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        isDismissing = false
                    }
                })
                .start()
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
        animateIn: Boolean
    ) {
        val themedContext = ContextThemeWrapper(appContext, R.style.Theme_JaMask)
        val inflater = LayoutInflater.from(themedContext)
        val overlayBinding = BannerOverlayBinding.inflate(inflater)

        setupOutlineClipping(overlayBinding)
        bindContent(overlayBinding, title, message, timeLabel, icon, appBadgeIcon)
        applyScale(overlayBinding, scalePercent)

        val root = overlayBinding.root
        val (clampedX, clampedY) = clampCoordinates(root, x, y)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = clampedX
            this.y = clampedY
        }

        setupTouchHandling(root, overlayBinding.bannerContainer)

        if (animateIn) {
            root.alpha = 0f
            root.translationY = -dp(42).toFloat()
        }

        try {
            windowManager.addView(root, params)
            binding = overlayBinding
            layoutParams = params

            if (animateIn) {
                root.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(SLIDE_IN_MS)
                    .setInterpolator(DecelerateInterpolator(1.6f))
                    .setListener(null)
                    .start()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to attach overlay banner", e)
            binding = null
            layoutParams = null
            isPreviewVisible = false
            isDismissing = false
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
        appBadgeIcon: Drawable?
    ) {
        overlayBinding.tvBannerTitle.text = title
        overlayBinding.tvBannerTime.text = timeLabel
        overlayBinding.tvBannerMessage.text = message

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

    private fun applyScale(overlayBinding: BannerOverlayBinding, scalePercent: Int) {
        val scale = scalePercent.coerceIn(
            PrefsManager.MIN_BANNER_SCALE,
            PrefsManager.MAX_BANNER_SCALE
        ) / 100f

        val metrics = appContext.resources.displayMetrics
        val outerShadowPadding = dp(6) * 2
        val baseCardWidth = minOf(metrics.widthPixels - dp(20), dp(420))
        val maxAllowedCardWidth = maxOf(dp(180), metrics.widthPixels - outerShadowPadding - dp(4))
        val targetCardWidth = (baseCardWidth * scale).toInt().coerceIn(dp(180), maxAllowedCardWidth)

        // Card container dimensions & paddings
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

        // Crisp dynamic corner radius matching iOS glass card
        val bg = overlayBinding.bannerContainer.background?.mutate()
        if (bg is GradientDrawable) {
            bg.cornerRadius = dpF(22f * scale)
            overlayBinding.bannerContainer.background = bg
        }

        // Circular avatar & overlapping app badge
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

        // Text spacing & crisp font scaling
        val textLp = overlayBinding.textContainer.layoutParams as ViewGroup.MarginLayoutParams
        textLp.marginStart = dp(11 * scale)
        overlayBinding.textContainer.layoutParams = textLp

        overlayBinding.tvBannerTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f * scale)
        overlayBinding.tvBannerTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * scale)
        overlayBinding.tvBannerMessage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f * scale)

        val msgLp = overlayBinding.tvBannerMessage.layoutParams as ViewGroup.MarginLayoutParams
        msgLp.topMargin = dp(2 * scale)
        overlayBinding.tvBannerMessage.layoutParams = msgLp

        overlayBinding.ivBannerIcon.invalidateOutline()
        overlayBinding.ivAppBadge.invalidateOutline()
        overlayBinding.root.requestLayout()
    }

    private fun applyClampedPosition(view: View, x: Int, y: Int) {
        val params = layoutParams ?: return
        val (clampedX, clampedY) = clampCoordinates(view, x, y)
        params.x = clampedX
        params.y = clampedY
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Overlay view no longer attached during position update", e)
            removeViewImmediately()
        }
    }

    private fun clampCoordinates(view: View, x: Int, y: Int): Pair<Int, Int> {
        val metrics = appContext.resources.displayMetrics
        val (bannerW, bannerH) = measureBannerSize(view)
        val maxX = maxOf(0, metrics.widthPixels - bannerW)
        val maxY = maxOf(0, metrics.heightPixels - bannerH)
        return Pair(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
    }

    private fun measureBannerSize(view: View): Pair<Int, Int> {
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(spec, spec)
        return Pair(view.measuredWidth, view.measuredHeight)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchHandling(root: View, pressTarget: View) {
        var downRawY = 0f
        var downRawX = 0f
        var isDraggingUp = false
        val dismissThreshold = dp(32).toFloat()

        root.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    isDraggingUp = false
                    v.animate().setListener(null).cancel()
                    pressTarget.animate().scaleX(0.985f).scaleY(0.985f).setDuration(90L).start()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val deltaY = event.rawY - downRawY
                    if (deltaY < -touchSlop) {
                        isDraggingUp = true
                        v.translationY = deltaY
                        val progress = (abs(deltaY) / dp(100).toFloat()).coerceIn(0f, 1f)
                        v.alpha = 1f - progress * 0.65f
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    pressTarget.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                    val deltaX = event.rawX - downRawX
                    val deltaY = event.rawY - downRawY

                    when {
                        isDraggingUp && deltaY <= -dismissThreshold -> {
                            dismissBanner(animate = true)
                        }

                        !isDraggingUp && abs(deltaX) < touchSlop && abs(deltaY) < touchSlop -> {
                            v.performClick()
                            handleBannerTap()
                        }

                        else -> {
                            v.animate()
                                .translationY(0f)
                                .alpha(1f)
                                .setDuration(160L)
                                .setListener(null)
                                .start()
                        }
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    pressTarget.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                    v.animate()
                        .translationY(0f)
                        .alpha(1f)
                        .setDuration(160L)
                        .setListener(null)
                        .start()
                    true
                }

                else -> false
            }
        }
    }

    private fun handleBannerTap() {
        val pendingIntent = currentContentIntent
        val pkg = currentPackageName

        if (!isPreviewVisible) {
            var opened = false

            // 1. Primary: invoke notification's exact PendingIntent destination.
            // On Android 14+ (API 34+), explicitly allow background activity start from overlay.
            if (pendingIntent != null) {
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
                    opened = true
                } catch (e: PendingIntent.CanceledException) {
                    Log.w(TAG, "PendingIntent canceled; falling back to app launch", e)
                } catch (e: Exception) {
                    Log.w(TAG, "PendingIntent send with options failed; retrying direct send", e)
                    try {
                        pendingIntent.send()
                        opened = true
                    } catch (retryError: Exception) {
                        Log.w(TAG, "Direct PendingIntent send failed", retryError)
                    }
                }
            }

            // 2. Fallback: launch the source app cleanly if PendingIntent was null or canceled.
            if (!opened && !pkg.isNullOrBlank()) {
                try {
                    val launchIntent = appContext.packageManager.getLaunchIntentForPackage(pkg)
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

        dismissBanner(animate = true)
    }

    private fun removeViewImmediately() {
        val view = binding?.root
        binding = null
        layoutParams = null
        isPreviewVisible = false
        isDismissing = false
        currentPackageName = null
        currentContentIntent = null

        if (view != null) {
            view.animate().setListener(null).cancel()
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: IllegalArgumentException) {
                // Already detached
            } catch (e: Exception) {
                Log.w(TAG, "Failed to remove overlay view", e)
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * appContext.resources.displayMetrics.density).toInt()

    private fun dp(value: Float): Int =
        (value * appContext.resources.displayMetrics.density).toInt()

    private fun dpF(value: Float): Float =
        value * appContext.resources.displayMetrics.density

    companion object {
        private const val TAG = "BannerOverlayManager"
        private const val AUTO_DISMISS_MS = 3500L
        private const val PREVIEW_HIDE_DELAY_MS = 1500L
        private const val SLIDE_IN_MS = 260L
        private const val FADE_OUT_MS = 220L

        @Volatile
        private var instance: BannerOverlayManager? = null

        fun getInstance(context: Context): BannerOverlayManager =
            instance ?: synchronized(this) {
                instance ?: BannerOverlayManager(context).also { instance = it }
            }
    }
}
