package com.isackdevs.jamask

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.abs

/**
 * Custom precision slider with a bottom-mounted draggable grip handle.
 *
 * The finger glides smoothly along the handle underneath the progress bar so the
 * active fill edge is never obscured, while moving sub-pixel smoothly with zero
 * step snapping during drag.
 */
class PrecisionSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onDragStart: (() -> Unit)? = null
    var onValueChanged: ((value: Float, fromUser: Boolean) -> Unit)? = null
    var onDragEnd: ((value: Float) -> Unit)? = null

    private var minValue: Float = 0f
    private var maxValue: Float = 100f
    private var currentFraction: Float = 0f

    val value: Float
        get() = minValue + currentFraction * (maxValue - minValue)

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    // Dimensions (px)
    private val trackHeight = dp(8f)
    private val trackCorner = trackHeight / 2f
    private val stemGap = dp(6f)
    private val handleWidth = dp(36f)
    private val handleHeight = dp(22f)
    private val handleCorner = handleHeight / 2f
    private val pointerHalfWidth = dp(4.5f)
    private val pointerHeight = dp(4.5f)
    private val stemWidth = dp(2f)
    private val edgePadding = handleWidth / 2f + dp(3f)
    private val topPadding = dp(5f)
    private val bottomPadding = dp(6f)
    private val desiredHeight = (topPadding + trackHeight + stemGap + handleHeight + bottomPadding).toInt()
    private val handleGrabRadius = handleWidth * 0.85f

    // Reusable drawing objects
    private val trackRect = RectF()
    private val fillRect = RectF()
    private val handleRect = RectF()
    private val shadowRect = RectF()
    private val pointerPath = Path()

    private val primaryColor = ContextCompat.getColor(context, R.color.primary)
    private val onPrimaryColor = ContextCompat.getColor(context, R.color.on_primary)
    private val trackBgColor = ContextCompat.getColor(context, R.color.input_bg)
    private val trackStrokeColor = ContextCompat.getColor(context, R.color.card_stroke)
    private val handleIdleBgColor = ContextCompat.getColor(context, R.color.card_bg)
    private val gripIdleColor = ContextCompat.getColor(context, R.color.text_muted)

    private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = trackBgColor
    }
    private val trackStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = trackStrokeColor
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = primaryColor
    }
    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = primaryColor
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(38, 0, 0, 0)
    }
    private val handleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = handleIdleBgColor
    }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.75f)
        color = primaryColor
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        strokeCap = Paint.Cap.ROUND
        color = gripIdleColor
    }

    // Touch & animation state
    private var isDragging = false
    private var startedOnHandle = false
    private var downX = 0f
    private var downY = 0f
    private var grabOffsetX = 0f
    private var pressAmount = 0f
    private var lastHitBoundary = 0 // -1 = min, 1 = max, 0 = middle

    private var pressAnimator: ValueAnimator? = null
    private var jumpAnimator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = true
    }

    fun setRange(min: Float, max: Float, initialValue: Float) {
        minValue = min
        maxValue = if (max > min) max else min + 1f
        val clamped = initialValue.coerceIn(minValue, maxValue)
        currentFraction = (clamped - minValue) / (maxValue - minValue)
        invalidate()
    }

    fun setValue(newValue: Float, notify: Boolean = false) {
        val span = maxValue - minValue
        if (span <= 0f) return
        val clamped = newValue.coerceIn(minValue, maxValue)
        val f = (clamped - minValue) / span
        setFraction(f, fromUser = false, notify = notify)
    }

    private fun setFraction(fraction: Float, fromUser: Boolean, notify: Boolean) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped == currentFraction && !notify) return

        if (fromUser) {
            val boundary = when {
                clamped <= 0f -> -1
                clamped >= 1f -> 1
                else -> 0
            }
            if (boundary != 0 && boundary != lastHitBoundary) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            lastHitBoundary = boundary
        }

        currentFraction = clamped
        invalidate()
        if (notify) {
            onValueChanged?.invoke(value, fromUser)
        }
    }

    private fun trackLeft(): Float = paddingLeft + edgePadding

    private fun trackRight(): Float = (width - paddingRight - edgePadding).coerceAtLeast(trackLeft() + 1f)

    private fun trackWidth(): Float = (trackRight() - trackLeft()).coerceAtLeast(1f)

    private fun handleCenterX(): Float = trackLeft() + currentFraction * trackWidth()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minW = suggestedMinimumWidth + paddingLeft + paddingRight
        val resolvedW = resolveSize(minW, widthMeasureSpec)
        val resolvedH = resolveSize(desiredHeight + paddingTop + paddingBottom, heightMeasureSpec)
        setMeasuredDimension(resolvedW, resolvedH)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val left = trackLeft()
        val right = trackRight()
        val trackTop = paddingTop + topPadding
        val trackBottom = trackTop + trackHeight
        val cx = handleCenterX()

        // 1. Inactive progress bar track
        trackRect.set(left, trackTop, right, trackBottom)
        canvas.drawRoundRect(trackRect, trackCorner, trackCorner, trackBgPaint)
        canvas.drawRoundRect(trackRect, trackCorner, trackCorner, trackStrokePaint)

        // 2. Active filled progress bar (pixel-exact to handleX)
        if (cx > left) {
            val activeRight = cx.coerceAtMost(right)
            fillRect.set(left, trackTop, activeRight, trackBottom)
            canvas.drawRoundRect(fillRect, trackCorner, trackCorner, fillPaint)
        }

        // 3. Precision pointer notch & stem linking the bottom handle to the exact bar edge
        val handleTop = trackBottom + stemGap
        val stemLeft = cx - stemWidth / 2f
        val stemRight = cx + stemWidth / 2f
        canvas.drawRect(stemLeft, trackBottom, stemRight, handleTop + dp(2f), indicatorPaint)

        pointerPath.reset()
        pointerPath.moveTo(cx, trackBottom - dp(0.5f))
        pointerPath.lineTo(cx - pointerHalfWidth, trackBottom + pointerHeight)
        pointerPath.lineTo(cx + pointerHalfWidth, trackBottom + pointerHeight)
        pointerPath.close()
        canvas.drawPath(pointerPath, indicatorPaint)

        // 4. Crisp vertical tick mark right on the bar edge so alignment is unmistakable
        val tickHalf = dp(1.25f)
        canvas.drawRoundRect(
            cx - tickHalf,
            trackTop - dp(1.5f),
            cx + tickHalf,
            trackBottom + dp(1f),
            tickHalf,
            tickHalf,
            indicatorPaint
        )

        // 5. Bottom draggable pill handle with press scale & color transition
        val scale = 1f + 0.08f * pressAmount
        val halfW = (handleWidth * scale) / 2f
        val scaledH = handleHeight * scale
        val cy = handleTop + handleHeight / 2f
        val hTop = cy - scaledH / 2f
        val hBottom = cy + scaledH / 2f
        val corner = scaledH / 2f

        // Soft shadow underneath handle
        shadowPaint.alpha = (34 + (28 * pressAmount)).toInt()
        shadowRect.set(cx - halfW, hTop + dp(1.8f), cx + halfW, hBottom + dp(2.2f))
        canvas.drawRoundRect(shadowRect, corner, corner, shadowPaint)

        // Handle body & stroke
        handleBgPaint.color = ColorUtils.blendARGB(handleIdleBgColor, primaryColor, pressAmount)
        handleRect.set(cx - halfW, hTop, cx + halfW, hBottom)
        canvas.drawRoundRect(handleRect, corner, corner, handleBgPaint)
        canvas.drawRoundRect(handleRect, corner, corner, handleStrokePaint)

        // Three precision grip lines inside handle
        gripPaint.color = ColorUtils.blendARGB(gripIdleColor, onPrimaryColor, pressAmount)
        val gripSpacing = dp(5.5f) * scale
        val gripHalfH = dp(4.8f) * scale
        for (i in -1..1) {
            val gx = cx + i * gripSpacing
            canvas.drawLine(gx, cy - gripHalfH, gx, cy + gripHalfH, gripPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                jumpAnimator?.cancel()
                downX = event.x
                downY = event.y

                val currentX = handleCenterX()
                val handleTop = paddingTop + topPadding + trackHeight + stemGap - dp(4f)
                startedOnHandle = abs(event.x - currentX) <= handleGrabRadius && event.y >= handleTop - dp(8f)
                lastHitBoundary = when {
                    currentFraction <= 0f -> -1
                    currentFraction >= 1f -> 1
                    else -> 0
                }

                if (startedOnHandle) {
                    // Instant zero-jump lock when grabbing the handle directly.
                    grabOffsetX = event.x - currentX
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    animatePress(true)
                    onDragStart?.invoke()
                } else {
                    grabOffsetX = 0f
                    isDragging = false
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    val targetX = event.x - grabOffsetX
                    val newFraction = (targetX - trackLeft()) / trackWidth()
                    setFraction(newFraction, fromUser = true, notify = true)
                    return true
                }

                val dx = abs(event.x - downX)
                val dy = abs(event.y - downY)
                if (dx > touchSlop && dx >= dy) {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    animatePress(true)
                    onDragStart?.invoke()
                    val newFraction = (event.x - trackLeft()) / trackWidth()
                    setFraction(newFraction, fromUser = true, notify = true)
                    return true
                } else if (dy > touchSlop && dy > dx) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return false
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (isDragging) {
                    isDragging = false
                    animatePress(false)
                    onDragEnd?.invoke(value)
                } else {
                    // Crisp tap-to-jump with smooth glide animation.
                    val targetFraction = ((event.x - trackLeft()) / trackWidth()).coerceIn(0f, 1f)
                    smoothJumpTo(targetFraction)
                }
                performClick()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (isDragging) {
                    isDragging = false
                    animatePress(false)
                    onDragEnd?.invoke(value)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun animatePress(pressed: Boolean) {
        pressAnimator?.cancel()
        val target = if (pressed) 1f else 0f
        pressAnimator = ValueAnimator.ofFloat(pressAmount, target).apply {
            duration = if (pressed) 110L else 170L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pressAmount = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun smoothJumpTo(targetFraction: Float) {
        jumpAnimator?.cancel()
        onDragStart?.invoke()
        val start = currentFraction
        if (abs(targetFraction - start) < 0.0005f) {
            setFraction(targetFraction, fromUser = true, notify = true)
            onDragEnd?.invoke(value)
            return
        }
        var cancelled = false
        jumpAnimator = ValueAnimator.ofFloat(start, targetFraction).apply {
            duration = 160L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                setFraction(it.animatedValue as Float, fromUser = true, notify = true)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        onDragEnd?.invoke(value)
                    }
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        pressAnimator?.cancel()
        jumpAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Float): Float = value * density
}
