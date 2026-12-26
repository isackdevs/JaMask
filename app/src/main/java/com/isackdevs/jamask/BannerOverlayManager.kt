package com.isackdevs.jamask

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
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
        x: Int,
        y: Int,
        sourcePackage: String?,
        contentIntent: PendingIntent?
    ) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post

            mainHandler.removeCallbacks(autoDismissRunnable)
            isPreviewVisible = false
            isDismissing = false
            currentPackageName = sourcePackage
            currentContentIntent = contentIntent

            val existing = binding
            if (existing != null && existing.root.isAttachedToWindow) {
                existing.root.animate().setListener(null).cancel()
                existing.root.alpha = 1f
                existing.root.translationY = 0f
                bindContent(existing, title, message, icon)
                applyClampedPosition(existing.root, x, y)
                mainHandler.postDelayed(autoDismissRunnable, AUTO_DISMISS_MS)
                return@post
            }

            removeViewImmediately()
            attachNewBanner(title, message, icon, x, y, animateIn = true)
            mainHandler.postDelayed(autoDismissRunnable, AUTO_DISMISS_MS)
        }
    }

    fun showPreviewBanner(x: Int, y: Int) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post

            mainHandler.removeCallbacks(autoDismissRunnable)
            isDismissing = false
            currentPackageName = null
            currentContentIntent = null

            val existing = binding
            if (existing != null && isPreviewVisible && existing.root.isAttachedToWindow) {
                existing.root.animate().setListener(null).cancel()
                existing.root.alpha = 1f
                existing.root.translationY = 0f
                applyClampedPosition(existing.root, x, y)
                return@post
            }

            val icon = ContextCompat.getDrawable(appContext, R.mipmap.ic_launcher_round)
            val title = appContext.getString(R.string.preview_title)
            val message = appContext.getString(R.string.preview_message)

            if (existing != null && existing.root.isAttachedToWindow) {
                isPreviewVisible = true
                existing.root.animate().setListener(null).cancel()
                existing.root.alpha = 1f
                existing.root.translationY = 0f
                bindContent(existing, title, message, icon)
                applyClampedPosition(existing.root, x, y)
                return@post
            }

            removeViewImmediately()
            isPreviewVisible = true
            attachNewBanner(title, message, icon, x, y, animateIn = true)
        }
    }

    fun updatePreviewPosition(x: Int, y: Int) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post

            val existing = binding
            if (existing == null || !existing.root.isAttachedToWindow || !isPreviewVisible) {
                showPreviewBanner(x, y)
                return@post
            }

            mainHandler.removeCallbacks(autoDismissRunnable)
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

            view.animate().cancel()
            view.animate()
                .alpha(0f)
                .translationY(-dp(24).toFloat())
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
        icon: Drawable?,
        x: Int,
        y: Int,
        animateIn: Boolean
    ) {
        val themedContext = ContextThemeWrapper(appContext, R.style.Theme_JaMask)
        val inflater = LayoutInflater.from(themedContext)
        val overlayBinding = BannerOverlayBinding.inflate(inflater)
        bindContent(overlayBinding, title, message, icon)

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

        setupTouchHandling(root)

        if (animateIn) {
            root.alpha = 0f
            root.translationY = -dp(36).toFloat()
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
                    .setInterpolator(DecelerateInterpolator())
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

    private fun bindContent(
        overlayBinding: BannerOverlayBinding,
        title: String,
        message: String,
        icon: Drawable?
    ) {
        val maxTextWidth = calculateMaxTextWidth()
        overlayBinding.tvBannerTitle.maxWidth = maxTextWidth
        overlayBinding.tvBannerMessage.maxWidth = maxTextWidth
        overlayBinding.tvBannerTitle.text = title
        overlayBinding.tvBannerMessage.text = message
        if (icon != null) {
            overlayBinding.ivBannerIcon.setImageDrawable(icon)
        } else {
            overlayBinding.ivBannerIcon.setImageResource(R.mipmap.ic_launcher_round)
        }
    }

    private fun calculateMaxTextWidth(): Int {
        val screenWidth = appContext.resources.displayMetrics.widthPixels
        val pillMaxWidth = minOf(screenWidth - dp(28), dp(360))
        // Subtract icon (36dp) + horizontal paddings/margins (~88dp)
        return maxOf(dp(120), pillMaxWidth - dp(96))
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
        if (view.width > 0 && view.height > 0) {
            return Pair(view.width, view.height)
        }
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(spec, spec)
        return Pair(view.measuredWidth, view.measuredHeight)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchHandling(root: View) {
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
                    v.animate().cancel()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val deltaY = event.rawY - downRawY
                    if (deltaY < -touchSlop) {
                        isDraggingUp = true
                        v.translationY = deltaY
                        val progress = (abs(deltaY) / dp(96).toFloat()).coerceIn(0f, 1f)
                        v.alpha = 1f - progress * 0.65f
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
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
                                .setDuration(150L)
                                .setListener(null)
                                .start()
                        }
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .translationY(0f)
                        .alpha(1f)
                        .setDuration(150L)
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
            if (pendingIntent != null) {
                try {
                    pendingIntent.send()
                    opened = true
                } catch (e: PendingIntent.CanceledException) {
                    Log.w(TAG, "PendingIntent canceled; falling back to launch intent", e)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to invoke PendingIntent", e)
                }
            }
            if (!opened && !pkg.isNullOrBlank()) {
                try {
                    val launchIntent = appContext.packageManager.getLaunchIntentForPackage(pkg)
                    if (launchIntent != null) {
                        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
            view.animate().cancel()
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

    companion object {
        private const val TAG = "BannerOverlayManager"
        private const val AUTO_DISMISS_MS = 3500L
        private const val PREVIEW_HIDE_DELAY_MS = 1500L
        private const val SLIDE_IN_MS = 240L
        private const val FADE_OUT_MS = 220L

        @Volatile
        private var instance: BannerOverlayManager? = null

        fun getInstance(context: Context): BannerOverlayManager =
            instance ?: synchronized(this) {
                instance ?: BannerOverlayManager(context).also { instance = it }
            }
    }
}
