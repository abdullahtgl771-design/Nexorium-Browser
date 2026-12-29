package com.nexorium.browser

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.BlurMaskFilter
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.ClipDrawable
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.*
import android.graphics.drawable.GradientDrawable
import java.util.Locale

private class ThemedRoundedProgressDrawable(
    trackColor: Int,
    progressColor: Int,
    private val radius: Float,
    ambientColor: Int,
    private val horizontalGlowInset: Float = 0f
) : Drawable() {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = trackColor
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dpPx(5f)
    }
    private val progressBaseColor: Int = progressColor
    private var ambientGlowColor: Int = ambientColor
    // Broad, soft bloom behind the played segment, matching the supplied HTML blur.
    private val middleGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dpPx(8f)
        maskFilter = BlurMaskFilter(dpPx(14f), BlurMaskFilter.Blur.NORMAL)
    }
    private val innerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dpPx(5f)
        color = 0x70FFFFFF
        maskFilter = BlurMaskFilter(dpPx(2.5f), BlurMaskFilter.Blur.NORMAL)
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dpPx(5f)
    }
    private val endpointHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isDither = true
    }

    fun setAmbientColor(color: Int) {
        ambientGlowColor = color
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val left = b.left.toFloat() + horizontalGlowInset
        val right = b.right.toFloat() - horizontalGlowInset
        val centerY = b.exactCenterY()
        val width = (right - left).coerceAtLeast(0f)
        val trackInset = dpPx(3f)
        val trackLeft = left + trackInset
        val trackRight = right - trackInset
        canvas.drawLine(trackLeft, centerY, trackRight, centerY, trackPaint)

        val fraction = level.coerceIn(0, 10000) / 10000f
        val playedRight = left + width * fraction
        if (playedRight > left) {
            val startX = left + dpPx(2.5f)
            val endX = playedRight.coerceAtLeast(startX)
            if (endX > startX) {
                val ambientRgb = ambientGlowColor and 0x00FFFFFF
                val glowColor = ambientRgb or 0x8C000000.toInt()
                middleGlowPaint.shader = android.graphics.LinearGradient(
                    startX, centerY, endX, centerY,
                    intArrayOf(Color.TRANSPARENT, glowColor, 0xFFE4DDFF.toInt()),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawLine(startX, centerY, endX, centerY, middleGlowPaint)
                middleGlowPaint.shader = null

                // Elliptical halo follows the moving endpoint, like the HTML knob bloom.
                endpointHaloPaint.shader = android.graphics.RadialGradient(
                    endX, centerY, dpPx(22f),
                    intArrayOf(
                        ambientRgb or 0x66000000.toInt(),
                        ambientRgb or 0x2A000000,
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.save()
                canvas.scale(1f, 0.65f, endX, centerY)
                canvas.drawCircle(endX, centerY, dpPx(22f), endpointHaloPaint)
                canvas.restore()
                endpointHaloPaint.shader = null

                canvas.drawLine(startX, centerY, endX, centerY, innerGlowPaint)
                progressPaint.shader = android.graphics.LinearGradient(
                    startX, centerY, endX, centerY,
                    intArrayOf(0xFF9590AE.toInt(), 0xFFD9D4F5.toInt(), progressBaseColor),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawLine(startX, centerY, endX, centerY, progressPaint)
                progressPaint.shader = null
            }
        }
    }

    private fun dpPx(value: Float): Float = value * (radius / 8f)

    // Give BlurMaskFilter a tall drawable buffer instead of the thin default
    // progress-track bounds, preventing the glow from being cut into a box.
    override fun getIntrinsicHeight(): Int = dpPx(80f).toInt()

    override fun onLevelChange(level: Int): Boolean {
        invalidateSelf()
        return true
    }

    override fun setAlpha(alpha: Int) {
        trackPaint.alpha = alpha
        middleGlowPaint.alpha = alpha
        innerGlowPaint.alpha = alpha
        progressPaint.alpha = alpha
        endpointHaloPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Android")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

private class MusicBackIconView(context: android.content.Context) : View(context) {
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dp(2.2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val unit = dp(1f)
        val path = android.graphics.Path().apply {
            // A balanced, compact return-arrow mark with a short horizontal tail.
            moveTo(cx + 5.5f * unit, cy)
            lineTo(cx - 5.0f * unit, cy)
            moveTo(cx - 0.5f * unit, cy - 5.0f * unit)
            lineTo(cx - 5.5f * unit, cy)
            lineTo(cx - 0.5f * unit, cy + 5.0f * unit)
        }
        canvas.drawPath(path, iconPaint)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}

private class AudioControlIconView(
    context: android.content.Context,
    private val icon: String,
    private val iconColor: Int,
    private val iconSize: Float
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = iconColor
        style = Paint.Style.FILL
        strokeWidth = iconSize * 0.095f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    var playing = true
        set(value) { field = value; invalidate() }
    var repeatOne = false
        set(value) { field = value; invalidate() }
    var favorite = false
        set(value) { field = value; invalidate() }
    var activeColor: Int = iconColor

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val u = iconSize / 2f
        when (icon) {
            "repeat" -> {
                paint.style = Paint.Style.STROKE
                val p = Paint(paint)
                p.strokeWidth = iconSize * 0.085f
                val top = android.graphics.Path().apply {
                    moveTo(cx - u * .78f, cy - u * .05f)
                    cubicTo(cx - u * .88f, cy - u * .72f, cx - u * .30f, cy - u * .88f, cx + u * .45f, cy - u * .72f)
                }
                canvas.drawPath(top, p)
                val bottom = android.graphics.Path().apply {
                    moveTo(cx + u * .78f, cy + u * .05f)
                    cubicTo(cx + u * .88f, cy + u * .72f, cx + u * .30f, cy + u * .88f, cx - u * .45f, cy + u * .72f)
                }
                canvas.drawPath(bottom, p)
                paint.style = Paint.Style.FILL
                canvas.drawPath(android.graphics.Path().apply {
                    moveTo(cx + u * .34f, cy - u * .98f); lineTo(cx + u * .75f, cy - u * .62f); lineTo(cx + u * .23f, cy - u * .55f); close()
                }, paint)
                canvas.drawPath(android.graphics.Path().apply {
                    moveTo(cx - u * .34f, cy + u * .98f); lineTo(cx - u * .75f, cy + u * .62f); lineTo(cx - u * .23f, cy + u * .55f); close()
                }, paint)
                if (repeatOne) {
                    val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = iconColor
                        textAlign = Paint.Align.CENTER
                        textSize = iconSize * 0.58f
                        typeface = Typeface.create("sans-serif-bold", Typeface.BOLD)
                    }
                    canvas.drawText("1", cx, cy + numberPaint.textSize * 0.34f, numberPaint)
                }
            }
            "previous", "next" -> {
                val left = icon == "previous"
                val barX = if (left) cx - u * .88f else cx + u * .88f
                canvas.drawRoundRect(barX - u * .075f, cy - u * .78f, barX + u * .075f, cy + u * .78f, u * .07f, u * .07f, paint)
                val path = android.graphics.Path().apply {
                    if (left) {
                        moveTo(cx + u * .70f, cy - u * .98f)
                        lineTo(cx - u * .66f, cy)
                        lineTo(cx + u * .70f, cy + u * .98f)
                    } else {
                        moveTo(cx - u * .70f, cy - u * .98f)
                        lineTo(cx + u * .66f, cy)
                        lineTo(cx - u * .70f, cy + u * .98f)
                    }
                    close()
                }
                canvas.drawPath(path, paint)
            }
            "play" -> {
                if (playing) {
                    val w = u * .48f
                    canvas.drawRoundRect(cx - u * .78f, cy - u, cx - u * .78f + w, cy + u, u * .13f, u * .13f, paint)
                    canvas.drawRoundRect(cx + u * .30f, cy - u, cx + u * .30f + w, cy + u, u * .13f, u * .13f, paint)
                } else {
                    canvas.drawPath(android.graphics.Path().apply {
                        moveTo(cx - u * .58f, cy - u)
                        lineTo(cx + u * .88f, cy)
                        lineTo(cx - u * .58f, cy + u)
                        close()
                    }, paint)
                }
            }
            "favorite" -> {
                paint.color = if (favorite) activeColor else iconColor
                paint.style = if (favorite) Paint.Style.FILL else Paint.Style.STROKE
                paint.strokeWidth = iconSize * 0.105f
                val heart = android.graphics.Path().apply {
                    moveTo(cx, cy + u * .82f)
                    cubicTo(cx - u * .20f, cy + u * .62f, cx - u * 1.02f, cy - u * .02f, cx - u * .82f, cy - u * .60f)
                    cubicTo(cx - u * .62f, cy - u * 1.04f, cx - u * .14f, cy - u * 1.02f, cx, cy - u * .55f)
                    cubicTo(cx + u * .14f, cy - u * 1.02f, cx + u * .62f, cy - u * 1.04f, cx + u * .82f, cy - u * .60f)
                    cubicTo(cx + u * 1.02f, cy - u * .02f, cx + u * .20f, cy + u * .62f, cx, cy + u * .82f)
                    close()
                }
                canvas.drawPath(heart, paint)
                paint.style = Paint.Style.FILL
                paint.color = iconColor
            }
            "more" -> {
                val radius = u * .13f
                for (offset in listOf(-u * .58f, 0f, u * .58f)) canvas.drawCircle(cx, cy + offset, radius, paint)
            }
        }
    }
}

private class PlayingEqualizerView(context: android.content.Context, private val barColor: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = barColor; style = Paint.Style.FILL }
    var running: Boolean = false
        set(value) { field = value; invalidate() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val barWidth = width / 7f
        val gap = barWidth * 0.65f
        val total = barWidth * 4f + gap * 3f
        val startX = (width - total) / 2f
        val now = SystemClock.uptimeMillis() / 150.0
        for (i in 0 until 4) {
            val wave = if (running) (kotlin.math.sin(now + i * 1.15) + 1.0) / 2.0 else 0.22
            val barHeight = (height * (0.28 + wave * 0.68)).toFloat().coerceAtMost(height.toFloat())
            val left = startX + i * (barWidth + gap)
            canvas.drawRoundRect(left, (height - barHeight) / 2f, left + barWidth,
                (height + barHeight) / 2f, barWidth / 2f, barWidth / 2f, paint)
        }
        if (running) postInvalidateDelayed(80)
    }
}


private class MiniPlayerAmbientView(
    context: android.content.Context,
    initialColor: Int,
    private val collapseWhenPaused: Boolean = false
) : View(context) {
    private var ambientColor: Int = initialColor
    private val smokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isDither = true
    }
    private var colorAnimator: android.animation.ValueAnimator? = null
    private var pauseFillAnimator: android.animation.ValueAnimator? = null
    private var pauseFill = 0f
    private val hsv = FloatArray(3)

    var running: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            pauseFillAnimator?.cancel()
            // Pausing gently blooms the smoke across the whole bar; resuming
            // returns it to the lower flowing-smoke shape.
            pauseFillAnimator = android.animation.ValueAnimator.ofFloat(
                pauseFill, if (value) 0f else 1f
            ).apply {
                duration = 720L
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener {
                    pauseFill = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            invalidate()
        }

    init {
        isClickable = false
        isFocusable = false
        // The parent mini-player clips this view to its rounded outline.
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }

    fun setAmbientColor(color: Int) {
        if (ambientColor == color) return
        colorAnimator?.cancel()
        colorAnimator = android.animation.ValueAnimator.ofArgb(ambientColor, color).apply {
            duration = 720L
            addUpdateListener { animator ->
                ambientColor = animator.animatedValue as Int
                invalidate()
            }
            start()
        }
    }

    private fun colorWithAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun drawSmokeLobe(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        radius: Float,
        color: Int,
        verticalScale: Float,
        strength: Float = 1f
    ) {
        if (radius <= 0f || strength <= 0f) return
        val coreAlpha = (255f * strength).toInt().coerceIn(0, 255)
        val midAlpha = (218f * strength).toInt().coerceIn(0, 255)
        smokePaint.shader = android.graphics.RadialGradient(
            0f, 0f, radius,
            intArrayOf(
                colorWithAlpha(color, coreAlpha),
                colorWithAlpha(color, midAlpha),
                colorWithAlpha(color, 0)
            ),
            floatArrayOf(0f, 0.46f, 1f),
            android.graphics.Shader.TileMode.CLAMP
        )
        canvas.save()
        canvas.translate(centerX, centerY)
        canvas.scale(1f, verticalScale)
        canvas.drawCircle(0f, 0f, radius, smokePaint)
        canvas.restore()
        smokePaint.shader = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val time = SystemClock.uptimeMillis() / 1000.0
        val phase = if (running) time else 0.0
        Color.colorToHSV(ambientColor, hsv)
        hsv[1] = (hsv[1] * 0.92f).coerceIn(0.35f, 1f)
        hsv[2] = (hsv[2] * 1.08f).coerceIn(0.55f, 1f)
        val mainColor = Color.HSVToColor(hsv)
        val secondaryHsv = hsv.copyOf()
        secondaryHsv[0] = (secondaryHsv[0] + 18f) % 360f
        secondaryHsv[1] = (secondaryHsv[1] * 0.72f).coerceIn(0.28f, 0.85f)
        val secondary = Color.HSVToColor(secondaryHsv)

        // The lower edge is built from overlapping smoke clouds, never a
        // rectangular strip/line. Dense soft cores keep the whole bottom
        // filled while the irregular upper edges still read as smoke.
        val breathe = (0.5 + 0.5 * kotlin.math.sin(phase * 0.48)).toFloat()
        val smokeStrength = if (collapseWhenPaused) 1f - pauseFill else 1f - pauseFill
        val radius = w * 0.205f
        val driftA = kotlin.math.sin(phase * 0.72).toFloat()
        // The full-player variant retreats downward and fades out on pause.
        // Default mini-player rendering keeps its existing bloom animation.
        canvas.save()
        if (collapseWhenPaused) canvas.translate(0f, h * 0.72f * pauseFill)
        val driftB = kotlin.math.sin(phase * 0.53 + 1.7).toFloat()
        val driftC = kotlin.math.sin(phase * 0.91 + 3.1).toFloat()
        val driftD = kotlin.math.sin(phase * 0.61 + 4.4).toFloat()
        drawSmokeLobe(canvas, w * 0.02f, h * (0.91f - breathe * 0.025f), radius * 1.12f, mainColor, 0.70f, smokeStrength)
        drawSmokeLobe(canvas, w * 0.19f, h * (0.90f - driftA * 0.018f), radius * 1.18f, mainColor, 0.72f, smokeStrength)
        drawSmokeLobe(canvas, w * 0.37f, h * (0.92f - driftB * 0.018f), radius * 1.16f, mainColor, 0.70f, smokeStrength)
        drawSmokeLobe(canvas, w * 0.56f, h * (0.90f - driftC * 0.018f), radius * 1.20f, mainColor, 0.72f, smokeStrength)
        drawSmokeLobe(canvas, w * 0.75f, h * (0.91f - driftD * 0.018f), radius * 1.17f, mainColor, 0.70f, smokeStrength)
        drawSmokeLobe(canvas, w * 0.94f, h * (0.90f - driftA * 0.018f), radius * 1.14f, mainColor, 0.70f, smokeStrength)

        // Separate wisps drift sideways above the continuous cloud layer.
        drawSmokeLobe(canvas, w * (0.08f + driftA * 0.025f), h * (0.78f - (driftA + 1f) * 0.075f), radius * 1.10f, mainColor, 0.58f, smokeStrength)
        drawSmokeLobe(canvas, w * (0.30f + driftB * 0.035f), h * (0.75f - (driftB + 1f) * 0.08f), radius * 1.02f, mainColor, 0.62f, smokeStrength)
        drawSmokeLobe(canvas, w * (0.53f + driftC * 0.03f), h * (0.77f - (driftC + 1f) * 0.075f), radius * 1.08f, mainColor, 0.60f, smokeStrength)
        drawSmokeLobe(canvas, w * (0.77f + driftD * 0.035f), h * (0.75f - (driftD + 1f) * 0.08f), radius * 1.00f, mainColor, 0.62f, smokeStrength)
        drawSmokeLobe(canvas, w * (0.96f - driftB * 0.025f), h * (0.79f - (driftA + 1f) * 0.07f), radius * 0.92f, secondary, 0.56f, smokeStrength * 0.82f)

        // On pause, broad overlapping clouds bloom upward to fill the bar
        // with smoke texture (not a flat color wash), then hold still.
        if (pauseFill > 0f && !collapseWhenPaused) {
            val bloom = pauseFill
            drawSmokeLobe(canvas, w * 0.08f, h * 0.54f, w * 0.34f, mainColor, 0.95f, bloom * 0.78f)
            drawSmokeLobe(canvas, w * 0.34f, h * 0.49f, w * 0.36f, mainColor, 0.92f, bloom * 0.82f)
            drawSmokeLobe(canvas, w * 0.62f, h * 0.52f, w * 0.37f, mainColor, 0.94f, bloom * 0.82f)
            drawSmokeLobe(canvas, w * 0.91f, h * 0.55f, w * 0.34f, secondary, 0.92f, bloom * 0.76f)
        }
        canvas.restore()

        if (isShown && (running || pauseFillAnimator?.isRunning == true)) {
            postInvalidateDelayed(45L)
        }
    }

    override fun onDetachedFromWindow() {
        colorAnimator?.cancel()
        colorAnimator = null
        pauseFillAnimator?.cancel()
        pauseFillAnimator = null
        super.onDetachedFromWindow()
    }
}
private class ScalableVideoView(context: android.content.Context) : VideoView(context) {
    enum class ScaleMode { FIT, CROP, STRETCH }
    var scaleMode = ScaleMode.FIT
        set(value) { field = value; requestLayout() }
    private var sourceWidth = 0
    private var sourceHeight = 0
    fun setSourceSize(width: Int, height: Int) {
        sourceWidth = width
        sourceHeight = height
        requestLayout()
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val parentWidth = MeasureSpec.getSize(widthMeasureSpec)
        val parentHeight = MeasureSpec.getSize(heightMeasureSpec)
        if (parentWidth <= 0 || parentHeight <= 0 || sourceWidth <= 0 || sourceHeight <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val ratio = when (scaleMode) {
            ScaleMode.STRETCH -> 0f
            ScaleMode.FIT -> minOf(parentWidth.toFloat() / sourceWidth, parentHeight.toFloat() / sourceHeight)
            ScaleMode.CROP -> maxOf(parentWidth.toFloat() / sourceWidth, parentHeight.toFloat() / sourceHeight)
        }
        val measuredWidth = if (scaleMode == ScaleMode.STRETCH || scaleMode == ScaleMode.CROP) parentWidth else (sourceWidth * ratio).toInt().coerceAtLeast(1)
        val measuredHeight = if (scaleMode == ScaleMode.STRETCH || scaleMode == ScaleMode.CROP) parentHeight else (sourceHeight * ratio).toInt().coerceAtLeast(1)
        super.onMeasure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY))
    }
}

private class VideoProgressView(context: android.content.Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66808080; style = Paint.Style.FILL }
    private val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
    var progressDrawable: ThemedRoundedProgressDrawable? = null
        set(value) { field = value; invalidate() }
    var durationMs: Int = 1
    var progressMs: Int = 0
        set(value) { field = value.coerceIn(0, durationMs.coerceAtLeast(1)); invalidate() }
    var onSeek: ((Int) -> Unit)? = null
    private var dragging = false
    val isScrubbing: Boolean get() = dragging
    var onScrub: ((Int) -> Unit)? = null
    var onScrubEnd: (() -> Unit)? = null
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val drawable = progressDrawable
        if (drawable != null) {
            drawable.setBounds(0, 0, width, height)
            drawable.level = ((progressMs.toFloat() / durationMs.coerceAtLeast(1)) * 10000f).toInt()
            drawable.draw(canvas)
            return
        }
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val cy = height / 2f
        val h = 4f * density
        canvas.drawRoundRect(left, cy-h/2, right, cy+h/2, h/2, h/2, trackPaint)
        val fraction = progressMs.toFloat() / durationMs.coerceAtLeast(1)
        val fillRight = left + (right-left) * fraction.coerceIn(0f,1f)
        if (fillRight > left) canvas.drawRoundRect(left,cy-h/2,fillRight,cy+h/2,h/2,h/2,playedPaint)
    }
    private fun updateFromTouch(x: Float) {
        val left = paddingLeft.toFloat()
        val right = (width-paddingRight).toFloat()
        val fraction = ((x-left)/(right-left).coerceAtLeast(1f)).coerceIn(0f,1f)
        progressMs = (fraction*durationMs.coerceAtLeast(1)).toInt()
    }
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        when(event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { dragging=true; parent?.requestDisallowInterceptTouchEvent(true); updateFromTouch(event.x); onScrub?.invoke(progressMs); return true }
            android.view.MotionEvent.ACTION_MOVE -> { if(dragging) { updateFromTouch(event.x); onScrub?.invoke(progressMs) }; return true }
            android.view.MotionEvent.ACTION_UP -> { if(dragging) { updateFromTouch(event.x); onScrub?.invoke(progressMs); onSeek?.invoke(progressMs) }; dragging=false; parent?.requestDisallowInterceptTouchEvent(false); onScrubEnd?.invoke(); performClick(); return true }
            android.view.MotionEvent.ACTION_CANCEL -> { dragging=false; parent?.requestDisallowInterceptTouchEvent(false); onScrubEnd?.invoke(); return true }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}

private data class LocalTrack(
    val uri: Uri,
    val title: String,
    val artist: String,
    val duration: Long,
    val isVideo: Boolean
)

class MediaCenterActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("vortex", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private var tracks = mutableListOf<LocalTrack>()
    private var currentIndex = -1
    private var player: MediaPlayer? = null
    private var localMediaSessionStarted = false
    private var localMediaReceiverRegistered = false
    private val localMediaControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.getStringExtra(MediaPlaybackService.EXTRA_CONTROL) ?: return
            when (action) {
                "play" -> setLocalPlayback(true)
                "pause" -> setLocalPlayback(false)
                "previous" -> playPrevious()
                "next" -> playNext()
            }
        }
    }
    private var miniVideoPlayer: MediaPlayer? = null
    private var miniVideoPosition = 0
    private var miniVideoDuration = 0
    private var miniVideoPlaying = false
    private var videoPlayingAsMusic = false
    private var pendingAudioPosition = 0
    private var miniProgress: android.widget.ProgressBar? = null
    private var miniAmbientView: MiniPlayerAmbientView? = null
    private var musicAmbientView: MiniPlayerAmbientView? = null
    private var miniPlayButton: TextView? = null
    private var miniProgressTask: Runnable? = null
    private var activeMode = "videos"
    private var searchQuery = ""
    private var liveSearchTask: Runnable? = null
    private var sortMode = "name_asc"
    private var progressAnchorPosition = 0
    private var progressAnchorTime = 0L
    private var playbackSpeed = 1f
    private var sleepTimer: Runnable? = null
    private var videoProgressTask: Runnable? = null
    private var repeatOne = false
    private var shuffle = false
    private var favorite = false
    private var currentArt: Bitmap? = null
    private var seekByUser = false
    private var showingPlayer = false
    private var videoControlsLocked = false
    private var pendingVideoPosition = 0
    private var pendingVideoWasPlaying = true
    private var videoScaleMode = ScalableVideoView.ScaleMode.FIT
    private var videoPlaybackSpeed = 1f
    private var activeVideoPlayer: MediaPlayer? = null
    private var videoCurrentlyPlaying = false
    private var libraryScrollY = 0
    private var videoThumbScrollX = 0
    private var savedScreenBrightness: Float? = null
    private lateinit var root: FrameLayout
    private val themeMode get() = prefs.getString("theme", "oled") ?: "oled"
    private val light get() = themeMode == "light"
    // Keep the bottom mini-player's artwork-driven ambient themeAccent unchanged.
    private val accent get() = prefs.getInt("custom_accent_color", 0).takeIf { it != 0 }
        ?: when (themeMode) { "light" -> Color.rgb(65, 63, 72); "oled" -> Color.rgb(190, 190, 205); else -> Color.rgb(154, 134, 255) }
    private val themeAccent get() = when (themeMode) {
        "light" -> Color.rgb(76, 91, 108)
        "oled" -> Color.rgb(205, 208, 214)
        else -> prefs.getInt("custom_accent_color", 0).takeIf { it != 0 } ?: Color.rgb(154, 134, 255)
    }
    private val textColor get() = if (light) Color.rgb(22, 22, 22) else Color.WHITE
    private val mutedColor get() = if (light) Color.rgb(90, 90, 90) else Color.rgb(190, 190, 200)
    private val surfaceColor get() = when (themeMode) { "light" -> Color.WHITE; "oled" -> Color.BLACK; else -> Color.rgb(35,29,52) }
    private val pageColor get() = when (themeMode) { "light" -> Color.WHITE; "oled" -> Color.BLACK; else -> Color.rgb(27,22,41) }
    private val progressColor get() = when (themeMode) { "light" -> Color.BLACK; "oled" -> Color.WHITE; else -> themeAccent }
    private val progressTask = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && p.isPlaying && !seekByUser) {
                val bar = findViewWithTag<SeekBar>("nex_audio_seek")
                val elapsed = findViewWithTag<TextView>("nex_audio_elapsed")
                val estimated = (progressAnchorPosition + (SystemClock.elapsedRealtime() - progressAnchorTime).coerceAtLeast(0L) * playbackSpeed).toInt().coerceAtMost(p.duration)
                if (bar != null) bar.progress = estimated
                if (elapsed != null) elapsed.text = time(estimated.toLong())
            }
            handler.postDelayed(this, 16)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = if (light) Color.rgb(238, 238, 240) else if (themeMode == "purple") Color.rgb(24, 17, 39) else Color.rgb(8, 8, 10)
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        root = FrameLayout(this)
        setContentView(root)
        registerLocalMediaReceiver()
        val incoming = intent?.data
        if (incoming != null && (intent.type?.startsWith("audio/") == true || intent.type?.startsWith("video/") == true)) {
            val video = intent.type?.startsWith("video/") == true
            activeMode = if (video) "videos" else "music"
            // The URI grant from the sending app is enough for this one selected file.
            openIncoming(incoming, video)
        } else if (hasMediaPermission()) {
            loadLibrary()
            showLibrary()
        } else {
            requestMediaPermission()
        }
    }

    @Suppress("DEPRECATION")
    private fun registerLocalMediaReceiver() {
        if (localMediaReceiverRegistered) return
        val filter = IntentFilter(MediaPlaybackService.ACTION_LOCAL_MEDIA_CONTROL)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(localMediaControlReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(localMediaControlReceiver, filter)
        localMediaReceiverRegistered = true
    }

    private fun setLocalPlayback(shouldPlay: Boolean) {
        val item = tracks.getOrNull(currentIndex) ?: return
        val isPlaying = try {
            if (item.isVideo) {
                val mini = miniVideoPlayer
                if (mini != null) {
                    if (shouldPlay && !mini.isPlaying) mini.start()
                    else if (!shouldPlay && mini.isPlaying) {
                        miniVideoPosition = mini.currentPosition.coerceAtLeast(0)
                        mini.pause()
                    }
                    miniVideoPosition = mini.currentPosition.coerceAtLeast(0)
                    miniVideoPlaying = mini.isPlaying
                    mini.isPlaying
                } else {
                    val video = findViewWithTag<ScalableVideoView>("nex_video_view") ?: return
                    if (shouldPlay && !video.isPlaying) video.start()
                    else if (!shouldPlay && video.isPlaying) video.pause()
                    videoCurrentlyPlaying = video.isPlaying
                    findViewWithTag<ImageView>("nex_video_play_pause")?.apply {
                        setImageResource(if (video.isPlaying) R.drawable.ic_video_pause else R.drawable.ic_video_play)
                        contentDescription = if (video.isPlaying) "Pause" else "Play"
                    }
                    findViewWithTag<ImageView>("nex_video_play_shadow")?.setImageResource(
                        if (video.isPlaying) R.drawable.ic_video_pause else R.drawable.ic_video_play
                    )
                    video.isPlaying
                }
            } else {
                val mp = player ?: return
                if (shouldPlay && !mp.isPlaying) {
                    mp.start()
                    progressAnchorTime = SystemClock.elapsedRealtime()
                } else if (!shouldPlay && mp.isPlaying) {
                    mp.pause()
                    progressAnchorPosition = mp.currentPosition.coerceAtLeast(0)
                }
                findViewWithTag<AudioControlIconView>("nex_audio_play")?.playing = mp.isPlaying
                mp.isPlaying
            }
        } catch (_: Exception) { return }
        updateMiniPlayButton()
        musicAmbientView?.running = isPlaying && !item.isVideo
        publishLocalMediaSession(isPlaying)
    }

    private fun publishLocalMediaSession(isPlaying: Boolean) {
        val item = tracks.getOrNull(currentIndex) ?: return
        val videoView = if (item.isVideo) findViewWithTag<ScalableVideoView>("nex_video_view") else null
        val mini = if (item.isVideo) miniVideoPlayer else null
        val position = try {
            when {
                mini != null -> mini.currentPosition.toLong()
                videoView != null -> videoView.currentPosition.toLong()
                item.isVideo -> miniVideoPosition.toLong()
                else -> progressAnchorPosition.toLong()
            }.coerceAtLeast(0L)
        } catch (_: Exception) { 0L }
        val duration = try {
            when {
                mini != null -> mini.duration.toLong()
                videoView != null -> videoView.duration.toLong()
                item.isVideo -> miniVideoDuration.toLong().takeIf { it > 0L } ?: item.duration
                else -> player?.duration?.toLong() ?: item.duration
            }.coerceAtLeast(0L)
        } catch (_: Exception) { item.duration }
        val isNewSession = !localMediaSessionStarted
        val intent = Intent(this, LocalMediaPlaybackService::class.java).apply {
            action = if (isNewSession) MediaPlaybackService.ACTION_START else MediaPlaybackService.ACTION_UPDATE
            putExtra(MediaPlaybackService.EXTRA_TITLE, item.title)
            putExtra(MediaPlaybackService.EXTRA_ARTIST, if (item.isVideo) "Video" else item.artist.ifBlank { "Unknown artist" })
            putExtra(MediaPlaybackService.EXTRA_PLAYING, isPlaying)
            putExtra(MediaPlaybackService.EXTRA_LOCAL_PLAYBACK, true)
            if (isNewSession) putExtra(MediaPlaybackService.EXTRA_ARTWORK_URI, item.uri.toString())
            putExtra(MediaPlaybackService.EXTRA_DURATION, duration)
            putExtra(MediaPlaybackService.EXTRA_POSITION, position)
        }
        try {
            if (isNewSession && Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            localMediaSessionStarted = true
        } catch (error: Exception) {
            android.util.Log.w("NexoriumMedia", "Unable to publish local media session", error)
        }
    }

    private fun stopLocalMediaSession() {
        if (!localMediaSessionStarted) return
        try { stopService(Intent(this, LocalMediaPlaybackService::class.java).setAction(MediaPlaybackService.ACTION_STOP)) } catch (_: Exception) {}
        localMediaSessionStarted = false
    }

    private fun hasMediaPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestMediaPermission() {
        val permissions = if (Build.VERSION.SDK_INT >= 33) arrayOf(
            Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO
        ) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        requestPermissions(permissions, 7301)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7301) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                loadLibrary()
                showLibrary()
            } else {
                showPermissionMessage()
            }
        }
    }

    private fun loadLibrary() {
        tracks.clear()
        val audioUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val audioProjection = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION
        )
        try {
            contentResolver.query(audioUri, audioProjection, "${MediaStore.Audio.Media.IS_MUSIC}!=0", null,
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    tracks.add(LocalTrack(
                        ContentUris.withAppendedId(audioUri, id),
                        c.getString(1)?.takeIf { it.isNotBlank() } ?: "Unknown title",
                        c.getString(2)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "<unknown>",
                        c.getLong(3), false
                    ))
                }
            }
        } catch (_: Exception) { }
        val videoUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val videoProjection = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.TITLE, MediaStore.Video.Media.DURATION)
        try {
            contentResolver.query(videoUri, videoProjection, null, null,
                "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    tracks.add(LocalTrack(
                        ContentUris.withAppendedId(videoUri, id),
                        c.getString(1)?.takeIf { it.isNotBlank() } ?: "Video",
                        "Video", c.getLong(2), true
                    ))
                }
            }
        } catch (_: Exception) { }
    }

    private fun openIncoming(uri: Uri, video: Boolean) {
        val name = queryName(uri) ?: if (video) "Video" else "Unknown title"
        val item = LocalTrack(uri, name, "<unknown>", 0L, video)
        tracks.removeAll { it.uri == uri }
        tracks.add(0, item)
        currentIndex = 0
        if (video) showVideo(item) else showAudio(0)
    }

    private fun queryName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0)?.substringBeforeLast('.') else null
            }
        } catch (_: Exception) { null }
    }

    private fun showPermissionMessage() {
        root.removeAllViews()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(24), dp(28), dp(24))
        }
        col.addView(label("Allow media access to show music and videos stored on your phone.", 16, textColor), lp(-1, -2))
        val retry = pillButton("Grant permission")
        retry.setOnClickListener { requestMediaPermission() }
        col.addView(retry, lp(-1, dp(48)).apply { topMargin = dp(20) })
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    private fun showLibrary() {
        if (showingPlayer) {
            val videoView = findViewWithTag<ScalableVideoView>("nex_video_view")
            val item = tracks.getOrNull(currentIndex)
            if (videoView != null && item?.isVideo == true) {
                try { videoView.stopPlayback() } catch (_: Exception) {}
                activeVideoPlayer = null
                releaseMiniVideoPlayer()
            }
        }
        showingPlayer = false
        videoControlsLocked = false
        setVideoImmersive(false)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(true)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = if (light) Color.rgb(238, 238, 240) else if (themeMode == "purple") Color.rgb(24, 17, 39) else Color.rgb(8, 8, 10)
        savedScreenBrightness?.let { previous ->
            window.attributes = window.attributes.apply { screenBrightness = previous }
        }
        savedScreenBrightness = null
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        videoProgressTask?.let { handler.removeCallbacks(it) }
        videoProgressTask = null
        releaseVideoOnly()
        root.removeAllViews()
        root.setBackgroundColor(pageColor)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val back = label("‹", 34, textColor).apply { gravity = Gravity.CENTER; setOnClickListener { finish() } }
        header.addView(back, lp(dp(44), dp(48)))
        header.addView(label("Nexorium Player", 21, textColor, true), lp(0, -2, 1f))
        header.addView(label("↻", 25, mutedColor).apply {
            gravity = Gravity.CENTER
            setOnClickListener { loadLibrary(); showLibrary() }
        }, lp(dp(42), dp(44)))
        page.addView(header, lp(-1, dp(52)))

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(
                when (themeMode) {
                    "light" -> Color.rgb(229, 234, 240)
                    "oled" -> Color.rgb(31, 31, 34)
                    else -> Color.rgb(43, 36, 60)
                }, 28
            )
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val videoTab = pillButton("▶   Video").apply {
            text = android.text.SpannableString("▶   Video").apply {
                setSpan(android.text.style.RelativeSizeSpan(1.5f), 0, 1,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val musicTab = pillButton("♫   Music").apply {
            text = android.text.SpannableString("♫   Music").apply {
                setSpan(android.text.style.RelativeSizeSpan(1.5f), 0, 1,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        fun styleTab(v: TextView, selected: Boolean) {
            v.background = rounded(if (selected) themeAccent else Color.TRANSPARENT, 24)
            v.setTextColor(if (selected && Color.luminance(themeAccent) > .55f) Color.BLACK else if (selected) Color.WHITE else mutedColor)
        }
        styleTab(videoTab, activeMode == "videos")
        styleTab(musicTab, activeMode == "music")
        videoTab.setOnClickListener { activeMode = "videos"; showLibrary() }
        musicTab.setOnClickListener { activeMode = "music"; showLibrary() }
        tabs.addView(videoTab, lp(0, dp(42), 1f))
        tabs.addView(musicTab, lp(0, dp(42), 1f))
        page.addView(tabs, lp(-1, dp(50)).apply { topMargin = dp(12) })

        val searchSort = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, dp(4))
        }
        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(10), 0)
            background = rounded(
                when (themeMode) {
                    "light" -> Color.rgb(245, 247, 250)
                    "oled" -> Color.rgb(18, 18, 20)
                    else -> Color.rgb(34, 29, 48)
                }, 16
            )
        }
        searchBox.addView(label("⌕", 27, mutedColor).apply { gravity = Gravity.CENTER }, lp(dp(34), dp(46)))
        val search = EditText(this).apply {
            hint = if (activeMode == "music") "Search music..." else "Search videos..."
            setSingleLine(true); textSize = 14f; setTextColor(textColor); setHintTextColor(mutedColor)
            setPadding(dp(5), 0, dp(8), 0); background = null; setText(searchQuery)
            tag = "nex_media_search"
            setOnEditorActionListener { _, _, _ -> liveSearchTask?.let { handler.removeCallbacks(it) }; showLibrary(); true }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString().orEmpty()
                    liveSearchTask?.let { handler.removeCallbacks(it) }
                    val task = Runnable {
                        if (isFinishing || showingPlayer) return@Runnable
                        val libraryList = root.findViewWithTag<LinearLayout>("nex_media_library_list") ?: return@Runnable
                        var visibleCount = 0
                        for (index in 0 until libraryList.childCount) {
                            val row = libraryList.getChildAt(index)
                            val track = row.tag as? LocalTrack ?: continue
                            val matches = track.title.contains(searchQuery, true) || track.artist.contains(searchQuery, true)
                            row.visibility = if (matches) View.VISIBLE else View.GONE
                            if (matches) visibleCount++
                        }
                        root.findViewWithTag<TextView>("nex_media_result_count")?.text =
                            "Total: $visibleCount " + if (activeMode == "music") "tracks" else "videos"
                        root.findViewWithTag<TextView>("nex_media_empty_state")?.apply {
                            visibility = if (visibleCount == 0) View.VISIBLE else View.GONE
                            text = if (searchQuery.isBlank()) {
                                if (activeMode == "music") "No music files found" else "No video files found"
                            } else "No matching files found"
                        }
                    }
                    liveSearchTask = task
                    handler.post(task)
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        searchBox.addView(search, lp(0, dp(46), 1f))
        searchSort.addView(searchBox, lp(0, dp(50), 1f))
        searchSort.addView(pillButton("Sort ⇅").apply {
            background = rounded(
                when (themeMode) {
                    "light" -> Color.rgb(245, 247, 250)
                    "oled" -> Color.rgb(18, 18, 20)
                    else -> Color.rgb(34, 29, 48)
                }, 16
            )
            setOnClickListener { showSortOptions() }
        }, lp(dp(88), dp(50)).apply { leftMargin = dp(10) })
        page.addView(searchSort, lp(-1, dp(58)))
        val modeTracks = tracks.filter { item -> if (activeMode == "music") !item.isVideo else item.isVideo }
            .let { items -> when (sortMode) {
                "name_desc" -> items.sortedByDescending { it.title.lowercase(Locale.ROOT) }
                "duration_asc" -> items.sortedBy { it.duration }
                "duration_desc" -> items.sortedByDescending { it.duration }
                "newest" -> items.reversed()
                else -> items.sortedBy { it.title.lowercase(Locale.ROOT) }
            } }
        val filtered = modeTracks.filter { item -> item.title.contains(searchQuery, true) || item.artist.contains(searchQuery, true) }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = "nex_media_library_list" }
        val scroll = ScrollView(this).apply {
            tag = "nex_media_library_scroll"
            isFillViewport = true
            addView(list)
            post { scrollTo(0, libraryScrollY) }
        }
        val sectionHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(12), dp(2), dp(10))
        }
        sectionHeader.addView(View(this).apply {
            background = rounded(themeAccent, 3)
        }, lp(dp(4), dp(30)))
        sectionHeader.addView(label(if (activeMode == "music") "Your music" else "Your videos", 18, textColor, true),
            lp(0, dp(34), 1f).apply { leftMargin = dp(12) })
        sectionHeader.addView(label(
            "Total: ${filtered.size} " + if (activeMode == "music") "tracks" else "videos",
            11, mutedColor
        ).apply { gravity = Gravity.CENTER_VERTICAL; tag = "nex_media_result_count" })
        page.addView(sectionHeader, lp(-1, dp(46)))
        modeTracks.forEach { item ->
            val row = LinearLayout(this).apply {
                tag = item
                visibility = if (item in filtered) View.VISIBLE else View.GONE
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    when (themeMode) {
                        "light" -> intArrayOf(Color.rgb(244, 247, 250), Color.rgb(232, 237, 243))
                        "oled" -> intArrayOf(Color.rgb(20, 20, 22), Color.rgb(15, 15, 17))
                        else -> intArrayOf(Color.rgb(48, 41, 65), Color.rgb(37, 31, 52))
                    }
                ).apply {
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(1), if (light) 0x223F5368 else 0x18FFFFFF)
                }
                setOnClickListener {
                    libraryScrollY = scroll.scrollY
                    val index = tracks.indexOf(item)
                    if (item.isVideo) showVideo(item) else showAudio(index)
                }
            }
            val thumbFrame = FrameLayout(this).apply {
                background = rounded(if (light) Color.rgb(230,230,235) else if (themeMode == "oled") Color.rgb(25,25,25) else Color.rgb(48,40,67), 8)
                clipToOutline = true
            }
            val thumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            thumbFrame.addView(thumb, FrameLayout.LayoutParams(-1, -1))
            val fallback = TextView(this).apply { text = if (item.isVideo) "▶" else "♫"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(themeAccent) }
            thumbFrame.addView(fallback, FrameLayout.LayoutParams(-1, -1))
            if (item.isVideo) {
                val durationOverlay = TextView(this).apply {
                    text = time(item.duration)
                    textSize = 10f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setPadding(dp(2), 0, dp(2), 0)
                    setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
                }
                thumbFrame.addView(durationOverlay, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(16), Gravity.BOTTOM or Gravity.START
                ).apply {
                    leftMargin = dp(4)
                    bottomMargin = dp(3)
                })
            }
            thumb.tag = item.uri
            Thread {
                val art = if (item.isVideo) loadVideoThumbnail(item.uri) else loadArtwork(item.uri)
                runOnUiThread {
                    if (thumb.tag == item.uri && art != null) {
                        thumb.setImageBitmap(art)
                        fallback.visibility = View.GONE
                    }
                }
            }.start()
            row.addView(thumbFrame, lp(dp(72), dp(72)))
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
            info.addView(label(item.title, 15, textColor, true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (!item.isVideo) {
                info.addView(label(item.artist, 12, mutedColor).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, lp(-1, dp(22)))
            }
            val isCurrentPlaying = currentIndex == tracks.indexOf(item) &&
                (if (item.isVideo) videoCurrentlyPlaying else player?.isPlaying == true)
            if (isCurrentPlaying) {
                row.background = rounded(if (light) Color.rgb(232, 237, 243) else
                    if (themeMode == "oled") Color.rgb(30, 30, 33) else Color.rgb(54, 44, 75), 10)
                info.addView(label("NOW PLAYING", 10, themeAccent, true), lp(-1, dp(16)))
                info.getChildAt(0)?.let { (it as? TextView)?.setTextColor(themeAccent) }
            }
            row.addView(info, lp(0, -2, 1f).apply { leftMargin = dp(12) })
            if (isCurrentPlaying) {
                row.addView(PlayingEqualizerView(this, themeAccent).apply { running = true },
                    lp(dp(26), dp(24)).apply { rightMargin = dp(5) })
            }
            val menuAnchor = label("⋮", 23, mutedColor).apply {
                gravity = Gravity.CENTER
                contentDescription = if (item.isVideo) "Video options" else "Audio options"
                isClickable = true
                isFocusable = true
                setOnClickListener { showLibraryItemOptions(item, tracks.indexOf(item), this) }
            }
            row.addView(menuAnchor, lp(dp(42), dp(48)))
            list.addView(row, lp(-1, dp(90)).apply { bottomMargin = dp(9) })
        }
        list.addView(label(
            if (searchQuery.isBlank()) { if (activeMode == "music") "No music files found" else "No video files found" }
            else "No matching files found", 15, mutedColor
        ).apply {
            tag = "nex_media_empty_state"; gravity = Gravity.CENTER
            setPadding(0, dp(60), 0, dp(60))
            visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        }, lp(-1, -2))
        list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, dp(86))
        list.clipToPadding = false
        val listArea = FrameLayout(this)
        listArea.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        buildMiniPlayerBar()?.let { miniBar ->
            listArea.addView(
                miniBar,
                FrameLayout.LayoutParams(-1, dp(76), Gravity.BOTTOM).apply {
                    bottomMargin = dp(12)
                }
            )
        }
        page.addView(listArea, lp(-1, 0, 1f).apply {
            topMargin = dp(4)
            bottomMargin = -dp(12)
        })
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        startMiniProgressUpdates()
    }

    private fun showAudio(index: Int) {
        if (index !in tracks.indices) return
        releaseMiniVideoPlayer()
        showingPlayer = true
        videoControlsLocked = false
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        setVideoImmersive(true)
        // Transparent status-bar area lets the blurred artwork fill the very top edge.
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        videoProgressTask?.let { handler.removeCallbacks(it) }
        videoProgressTask = null
        currentIndex = index
        val item = tracks[index]
        stopPlayer()
        videoPlayingAsMusic = item.isVideo
        root.removeAllViews()
        val backdrop = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(if (light) Color.rgb(180,190,200) else if (themeMode == "purple") Color.rgb(46,35,72) else Color.rgb(18,18,22))
        }
        root.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        val shade = View(this).apply {
            val tint = Color.argb(if (light) 42 else 58, Color.red(themeAccent), Color.green(themeAccent), Color.blue(themeAccent))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                if (light) intArrayOf(tint, 0x66000000, 0xDD111820.toInt())
                else intArrayOf(tint, 0x88000000.toInt(), 0xEE080A10.toInt()))
        }
        root.addView(shade, FrameLayout.LayoutParams(-1, -1))
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(18))
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(MusicBackIconView(this).apply {
            contentDescription = "Back to library"
            background = liveBlurMusicControlBackground()
            elevation = 0f
            // The icon is drawn from the view center, independent of font metrics.
            setOnClickListener { showLibrary() }
        }, lp(dp(44), dp(44)))
        top.addView(label("NOW PLAYING", 12, themeAccent, true).apply { gravity = Gravity.CENTER }, lp(0, dp(48), 1f))
        page.addView(top, lp(-1, dp(50)))

        val coverFrame = FrameLayout(this).apply {
            background = rounded(0x22FFFFFF, 24).apply {
                setStroke(dp(1), Color.argb(150, Color.red(themeAccent), Color.green(themeAccent), Color.blue(themeAccent)))
            }
            clipToOutline = true
            elevation = dp(8).toFloat()
        }
        val cover = ImageView(this).apply {
            tag = "nex_audio_cover"
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageDrawable(null)
        }
        coverFrame.addView(cover, FrameLayout.LayoutParams(-1, -1))
        val fallback = TextView(this).apply {
            tag = "nex_audio_fallback"
            text = "♫"
            textSize = 88f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(themeAccent, if (light) 0xFF778899.toInt() else if (themeMode == "purple") 0xFF28213D.toInt() else 0xFF17171D.toInt()))
        }
        coverFrame.addView(fallback, FrameLayout.LayoutParams(-1, -1))
        val coverWrap = FrameLayout(this).apply { addView(coverFrame, FrameLayout.LayoutParams(-1, -1)) }
        val coverLp = LinearLayout.LayoutParams(dp(280), dp(280)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(18)
            bottomMargin = dp(20)
        }
        page.addView(coverWrap, coverLp)

        val titleRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        names.addView(label(item.title, 25, Color.WHITE, true).apply {
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }, lp(-1, -2))
        names.addView(label(item.artist.ifBlank { "<unknown>" }, 14, 0xBFFFFFFF.toInt()).apply {
            setPadding(0, dp(4), 0, 0)
        }, lp(-1, -2))
        titleRow.addView(names, lp(0, -2, 1f))
        val heart = AudioControlIconView(this, "favorite", Color.WHITE, dp(23).toFloat()).apply {
            favorite = prefs.getBoolean("media_fav_${item.uri}", false)
            activeColor = themeAccent
            background = liveBlurMusicControlBackground()
            elevation = 0f
            contentDescription = "Favorite"
            setOnClickListener {
                favorite = !prefs.getBoolean("media_fav_${item.uri}", false)
                prefs.edit().putBoolean("media_fav_${item.uri}", favorite).apply()
                this.favorite = favorite
                animate().cancel()
                scaleX = 0.88f
                scaleY = 0.88f
                animate().scaleX(1.08f).scaleY(1.08f).setDuration(150)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.5f))
                    .withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(90).start() }.start()
            }
        }
        titleRow.addView(heart, lp(dp(48), dp(48)))
        val musicSmoke = MiniPlayerAmbientView(this, themeAccent, collapseWhenPaused = true).apply {
            running = false
        }
        musicAmbientView = musicSmoke
        page.addView(View(this), lp(-1, 0, 1f))
        page.addView(titleRow, lp(-1, -2))

        val trackColor = if (light) 0x33000000 else 0x66FFFFFF
        val musicProgressDrawable = ThemedRoundedProgressDrawable(
            trackColor = trackColor,
            progressColor = Color.WHITE,
            radius = dp(8).toFloat(),
            ambientColor = themeAccent
        )
        val seek = SeekBar(this).apply {
            tag = "nex_audio_seek"
            max = item.duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
            progressDrawable = musicProgressDrawable
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            // The custom drawable paints the track and played segment itself.
            // Clear SeekBar tint lists so Android's widget theme cannot replace
            // the theme-aware colors or make the rounded progress cap square.
            progressTintList = null
            progressBackgroundTintList = null
            thumb = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setSize(0, 0)
            }
            thumbOffset = 0
            splitTrack = false
            minimumHeight = dp(80)
            maxHeight = dp(80)
            setPadding(0, 0, 0, 0)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) { if (fromUser) findViewWithTag<TextView>("nex_audio_elapsed")?.text = time(p.toLong()) }
                override fun onStartTrackingTouch(sb: SeekBar?) { seekByUser = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val target = sb?.progress ?: 0
                    player?.seekTo(target)
                    progressAnchorPosition = target
                    progressAnchorTime = SystemClock.elapsedRealtime()
                    seekByUser = false
                }
            })
        }

        val timeRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        timeRow.addView(label("00:00", 12, 0xCCFFFFFF.toInt()).apply { tag = "nex_audio_elapsed" }, lp(0, -2, 1f))
        timeRow.addView(label(time(item.duration), 12, 0xCCFFFFFF.toInt()).apply { gravity = Gravity.END }, lp(-2, -2))
        page.addView(seek, lp(-1, dp(80)).apply { topMargin = dp(8) })
        page.addView(timeRow, lp(-1, dp(22)))

        val controlArea = FrameLayout(this)
        val controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        }
        val repeat = audioControl("repeat", dp(25), mutedColor) {
            repeatOne = !repeatOne
            (it as AudioControlIconView).repeatOne = repeatOne
            toast(if (repeatOne) "Repeat one" else "Repeat off")
        }.apply {
            repeatOne = this@MediaCenterActivity.repeatOne
            background = liveBlurMusicControlBackground()
        }
        val prev = audioControl("previous", dp(27), Color.WHITE) { playPrevious() }.apply { background = liveBlurMusicControlBackground() }
        val play = audioControl("play", dp(36), Color.WHITE, prominent = true) {
            val p = player
            val icon = it as AudioControlIconView
            if (p?.isPlaying == true) {
                p.pause()
                progressAnchorPosition = p.currentPosition.coerceAtLeast(0)
                icon.playing = false
            } else {
                p?.start()
                progressAnchorTime = SystemClock.elapsedRealtime()
                icon.playing = true
            }
            musicAmbientView?.running = p?.isPlaying == true
            p?.let { publishLocalMediaSession(it.isPlaying) }
        }.apply { background = liveBlurMusicControlBackground() }
        play.tag = "nex_audio_play"
        val next = audioControl("next", dp(27), Color.WHITE) { playNext() }.apply { background = liveBlurMusicControlBackground() }
        val more = audioControl("more", dp(25), mutedColor) { showAudioOptions(it) }.apply { background = liveBlurMusicControlBackground() }
        fun glassControlParams(widthDp: Int, heightDp: Int): LinearLayout.LayoutParams =
            lp(dp(widthDp), dp(heightDp)).apply {
                leftMargin = dp(5)
                rightMargin = dp(5)
            }
        // Keep the three primary transport controls grouped in the center.
        controls.addView(prev, glassControlParams(52, 52))
        controls.addView(play, glassControlParams(62, 62))
        controls.addView(next, glassControlParams(52, 52))
        controlArea.addView(controls, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(88), Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ))
        // Place secondary actions at the far left and right edges.
        controlArea.addView(repeat, FrameLayout.LayoutParams(
            dp(52), dp(52), Gravity.TOP or Gravity.START
        ).apply { leftMargin = dp(8); topMargin = dp(18) })
        controlArea.addView(more, FrameLayout.LayoutParams(
            dp(52), dp(52), Gravity.TOP or Gravity.END
        ).apply { rightMargin = dp(8); topMargin = dp(18) })
        page.addView(controlArea, lp(-1, dp(106)).apply {
            bottomMargin = -dp(18)
        })
        // Draw the ambient smoke as a root-level bottom overlay, outside the
        // padded music page, so it reaches both screen edges and the true bottom.
        root.addView(musicSmoke, FrameLayout.LayoutParams(-1, dp(106), Gravity.BOTTOM))
        root.addView(page, FrameLayout.LayoutParams(-1, -1))

        val art = loadArtwork(item.uri)
        currentArt = art
        if (art != null) {
            cover.setImageBitmap(art)
            fallback.visibility = View.GONE
            val artworkAmbient = extractAmbientColor(art)
            musicSmoke.setAmbientColor(artworkAmbient)
            musicProgressDrawable.setAmbientColor(artworkAmbient)
            backdrop.setImageBitmap(art)
            if (Build.VERSION.SDK_INT >= 31) backdrop.setRenderEffect(RenderEffect.createBlurEffect(38f, 38f, Shader.TileMode.CLAMP))
        } else {
            fallback.visibility = View.VISIBLE
            backdrop.setImageDrawable(null)
            backdrop.setBackground(GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(themeAccent, if (light) 0xFF7D8998.toInt() else 0xFF171722.toInt(), Color.rgb(12, 28, 38))))
        }
        startAudio(item, seek, pendingAudioPosition)
        pendingAudioPosition = 0
        handler.removeCallbacks(progressTask)
        handler.post(progressTask)
    }

    private fun releaseMiniVideoPlayer() {
        try { miniVideoPlayer?.stop() } catch (_: Exception) {}
        try { miniVideoPlayer?.release() } catch (_: Exception) {}
        miniVideoPlayer = null
        miniVideoPlaying = false
    }

    private fun startMiniVideoAudio(item: LocalTrack, position: Int, wasPlaying: Boolean) {
        releaseMiniVideoPlayer()
        val mp = MediaPlayer()
        miniVideoPlayer = mp
        miniVideoPlaying = wasPlaying
        try {
            mp.setDataSource(this, item.uri)
            mp.setOnPreparedListener { prepared ->
                miniVideoDuration = prepared.duration.coerceAtLeast(0)
                val target = position.coerceIn(0, prepared.duration.coerceAtLeast(0))
                if (target > 0) prepared.seekTo(target)
                if (wasPlaying) prepared.start()
                updateMiniPlayButton()
                publishLocalMediaSession(prepared.isPlaying)
            }
            mp.setOnCompletionListener {
                miniVideoPlaying = false
                miniVideoPosition = 0
                updateMiniPlayButton()
            }
            mp.setOnErrorListener { _, _, _ ->
                miniVideoPlaying = false
                updateMiniPlayButton()
                true
            }
            mp.prepareAsync()
        } catch (_: Exception) {
            try { mp.release() } catch (_: Exception) {}
            miniVideoPlayer = null
            miniVideoPlaying = false
        }
    }

    private fun updateMiniPlayButton() {
        val playing = currentMediaIsPlaying()
        miniPlayButton?.text = if (playing) "Ⅱ" else "▶"
        miniPlayButton?.contentDescription = if (playing) "Pause" else "Play"
        miniAmbientView?.running = playing
    }

    private fun currentMediaIsPlaying(): Boolean {
        val item = tracks.getOrNull(currentIndex) ?: return false
        return if (item.isVideo && !videoPlayingAsMusic) {
            try { miniVideoPlayer?.isPlaying == true } catch (_: Exception) { false }
        } else {
            try { player?.isPlaying == true } catch (_: Exception) { false }
        }
    }

    private fun buildMiniPlayerBar(): View? {
        val item = tracks.getOrNull(currentIndex) ?: return null
        val hasPlayer = if (item.isVideo && !videoPlayingAsMusic) miniVideoPlayer != null else player != null
        if (!hasPlayer) return null

        val bar = FrameLayout(this).apply {
            background = rounded(
                if (light) Color.rgb(239, 239, 244) else if (themeMode == "oled") Color.rgb(13, 13, 16) else Color.rgb(34, 29, 49),
                16
            ).apply { setStroke(dp(1), Color.argb(112, 255, 255, 255)) }
            clipToOutline = true
            isClickable = true
            isFocusable = true
            setOnClickListener { openMiniPlayer() }
        }
        val ambient = MiniPlayerAmbientView(this, accent).apply {
            running = currentMediaIsPlaying()
        }
        miniAmbientView = ambient
        bar.addView(ambient, FrameLayout.LayoutParams(-1, -1))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(8), dp(9))
        }
        val artFrame = FrameLayout(this).apply {
            background = rounded(if (light) 0xFFE0E0E6.toInt() else 0xFF303036.toInt(), 9)
            clipToOutline = true
        }
        val art = ImageView(this).apply {
            tag = "nex_mini_art"
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        artFrame.addView(art, FrameLayout.LayoutParams(-1, -1))
        val fallback = label(if (item.isVideo) "▶" else "♫", 22, accent, true).apply {
            gravity = Gravity.CENTER
            tag = "nex_mini_fallback"
        }
        artFrame.addView(fallback, FrameLayout.LayoutParams(-1, -1))
        row.addView(artFrame, lp(dp(52), dp(52)))
        val names = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(6), 0)
        }
        names.addView(label(item.title, 14, textColor, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, lp(-1, -2))
        names.addView(label(if (item.isVideo) "Music" else item.artist, 11, mutedColor).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, lp(-1, -2))
        row.addView(names, lp(0, -1, 1f))
        miniPlayButton = label(if (currentMediaIsPlaying()) "Ⅱ" else "▶", 20, textColor, true).apply {
            gravity = Gravity.CENTER
            contentDescription = if (currentMediaIsPlaying()) "Pause" else "Play"
            setOnClickListener {
                if (item.isVideo && !videoPlayingAsMusic) {
                    val mp = miniVideoPlayer
                    if (mp != null) {
                        try {
                            if (mp.isPlaying) { miniVideoPosition = mp.currentPosition; mp.pause(); miniVideoPlaying = false }
                            else { mp.start(); miniVideoPlaying = true }
                        } catch (_: Exception) {}
                    }
                } else {
                    val mp = player
                    if (mp != null) {
                        try {
                            if (mp.isPlaying) { mp.pause(); progressAnchorPosition = mp.currentPosition; miniPlayButton?.text = "▶" }
                            else { mp.start(); progressAnchorTime = SystemClock.elapsedRealtime() }
                        } catch (_: Exception) {}
                    }
                }
                updateMiniPlayButton()
                publishLocalMediaSession(currentMediaIsPlaying())
            }
        }
        row.addView(miniPlayButton, lp(dp(42), dp(48)))
        val queue = label("☷", 23, mutedColor, true).apply {
            gravity = Gravity.CENTER
            contentDescription = "Playlist / Queue"
            setOnClickListener { showQueue() }
        }
        row.addView(queue, lp(dp(38), dp(48)))
        bar.addView(row, FrameLayout.LayoutParams(-1, -1))
        miniProgress = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x66888888)
            minimumHeight = dp(2)
            maxHeight = dp(2)
        }
        bar.addView(miniProgress, FrameLayout.LayoutParams(-1, dp(2), Gravity.BOTTOM))
        Thread {
            val bitmap = if (item.isVideo) loadVideoThumbnail(item.uri) else loadArtwork(item.uri)
            runOnUiThread {
                if (!isFinishing && art.isAttachedToWindow) {
                    if (bitmap != null) {
                        art.setImageBitmap(bitmap)
                        ambient.setAmbientColor(extractAmbientColor(bitmap))
                        fallback.visibility = View.GONE
                    }
                }
            }
        }.start()
        return bar
    }

    private fun openMiniPlayer() {
        val item = tracks.getOrNull(currentIndex) ?: return
        if (item.isVideo && !videoPlayingAsMusic) {
            val mp = miniVideoPlayer
            if (mp != null) {
                try {
                    miniVideoPosition = mp.currentPosition
                    miniVideoPlaying = mp.isPlaying
                } catch (_: Exception) {}
            }
            pendingVideoPosition = miniVideoPosition
            pendingVideoWasPlaying = miniVideoPlaying
            releaseMiniVideoPlayer()
            showVideo(item)
        } else {
            pendingAudioPosition = try { player?.currentPosition ?: 0 } catch (_: Exception) { 0 }
            showAudio(currentIndex)
        }
    }

    private fun startMiniProgressUpdates() {
        miniProgressTask?.let { handler.removeCallbacks(it) }
        val task = object : Runnable {
            override fun run() {
                if (isFinishing || showingPlayer || miniProgress == null) return
                val item = tracks.getOrNull(currentIndex)
                if (item != null) {
                    val position: Int
                    val duration: Int
                    if (item.isVideo && !videoPlayingAsMusic) {
                        val mp = miniVideoPlayer
                        position = try { mp?.currentPosition ?: miniVideoPosition } catch (_: Exception) { miniVideoPosition }
                        duration = try { mp?.duration ?: miniVideoDuration } catch (_: Exception) { miniVideoDuration }
                        miniVideoPosition = position
                    } else {
                        val mp = player
                        position = try { mp?.currentPosition ?: 0 } catch (_: Exception) { 0 }
                        duration = try { mp?.duration ?: 0 } catch (_: Exception) { 0 }
                    }
                    miniProgress?.progress = if (duration > 0) ((position.toLong() * 1000L) / duration).toInt().coerceIn(0, 1000) else 0
                    updateMiniPlayButton()
                }
                handler.postDelayed(this, 180L)
            }
        }
        miniProgressTask = task
        handler.post(task)
    }

    private fun extractAmbientColor(bitmap: Bitmap): Int {
        val sample = try { Bitmap.createScaledBitmap(bitmap, 18, 18, true) } catch (_: Exception) { bitmap }
        val hueWeights = FloatArray(24)
        val redSums = IntArray(24)
        val greenSums = IntArray(24)
        val blueSums = IntArray(24)
        val counts = IntArray(24)
        val hsv = FloatArray(3)
        for (y in 0 until sample.height) {
            for (x in 0 until sample.width) {
                val pixel = sample.getPixel(x, y)
                if (Color.alpha(pixel) < 80) continue
                Color.colorToHSV(pixel, hsv)
                if (hsv[2] < 0.12f || hsv[1] < 0.16f) continue
                val bucket = ((hsv[0] / 360f) * 24f).toInt().coerceIn(0, 23)
                val weight = hsv[1] * (0.35f + hsv[2] * 0.65f)
                hueWeights[bucket] += weight
                redSums[bucket] += Color.red(pixel)
                greenSums[bucket] += Color.green(pixel)
                blueSums[bucket] += Color.blue(pixel)
                counts[bucket]++
            }
        }
        val best = hueWeights.indices.maxByOrNull { hueWeights[it] }
        val result = if (best != null && counts[best] > 0) {
            Color.rgb(redSums[best] / counts[best], greenSums[best] / counts[best], blueSums[best] / counts[best])
        } else themeAccent
        if (sample !== bitmap && !sample.isRecycled) sample.recycle()
        return result
    }

    private fun loadArtwork(uri: Uri): Bitmap? {
        return try {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(this, uri)
            val bytes = retriever.embeddedPicture
            retriever.release()
            bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        } catch (_: Exception) { null }
    }

    private fun startAudio(item: LocalTrack, seek: SeekBar, startPosition: Int = 0) {
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setDataSource(this, item.uri)
            mp.setOnPreparedListener {
                seek.max = it.duration
                progressAnchorPosition = startPosition.coerceIn(0, it.duration)
                progressAnchorTime = SystemClock.elapsedRealtime()
                if (progressAnchorPosition > 0) it.seekTo(progressAnchorPosition)
                it.start()
                findViewWithTag<AudioControlIconView>("nex_audio_play")?.playing = true
                musicAmbientView?.running = true
                publishLocalMediaSession(true)
            }
            mp.setOnCompletionListener {
                if (repeatOne) { it.seekTo(0); it.start() } else playNext()
            }
            mp.setOnErrorListener { _, _, _ -> toast("Can't play this audio file"); true }
            mp.prepareAsync()
        } catch (_: Exception) {
            toast("Unable to open this audio file")
            mp.release()
            player = null
        }
    }

    private fun seekVideoPrecisely(video: VideoView, targetMs: Int) {
        val target = targetMs.coerceIn(0, video.duration.coerceAtLeast(0))
        val mediaPlayer = activeVideoPlayer
        if (Build.VERSION.SDK_INT >= 26 && mediaPlayer != null) {
            try {
                mediaPlayer.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST)
            } catch (_: Exception) {
                video.seekTo(target)
            }
        } else {
            video.seekTo(target)
        }
    }

    private fun showVideo(item: LocalTrack) {
        releaseMiniVideoPlayer()
        showingPlayer = true
        videoPlayingAsMusic = false
        currentIndex = tracks.indexOf(item).takeIf { it >= 0 } ?: currentIndex
        stopPlayer()
        videoProgressTask?.let { handler.removeCallbacks(it) }
        videoProgressTask = null
        root.removeAllViews()
        root.setBackgroundColor(Color.BLACK)
        setVideoImmersive(true)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val portrait = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        val page = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        if (savedScreenBrightness == null) savedScreenBrightness = window.attributes.screenBrightness
        val video = ScalableVideoView(this).apply {
            tag = "nex_video_view"
            scaleMode = videoScaleMode
            setBackgroundColor(Color.TRANSPARENT)
            holder.setKeepScreenOn(true)
        }
        page.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
         

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(10), 0)
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xB8000000.toInt(), 0x00000000)
            )
        }
        fun toolbarIcon(resourceId: Int, holderWidth: Int, holderHeight: Int, iconSize: Int): FrameLayout {
            val holder = FrameLayout(this)
            val icon = ImageView(this).apply {
                setImageResource(resourceId)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = null
            }
            holder.addView(icon, FrameLayout.LayoutParams(dp(iconSize), dp(iconSize), Gravity.CENTER))
            return holder
        }
        val back = toolbarIcon(R.drawable.ic_video_chevron_down, 42, 52, 24)
        top.addView(back, lp(dp(42), dp(52)))
        back.setOnClickListener { showLibrary() }
        top.addView(label(item.title, 16, Color.WHITE, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, lp(0, dp(52), 1f))
        val more = TextView(this).apply {
            text = "⋮"
            textSize = 28f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            contentDescription = "More video options"
        }
        more.tag = "nex_video_menu_anchor"
        top.addView(more, lp(dp(42), dp(48)))
        more.setOnClickListener { showVideoOptions(video, more) }
        page.addView(top, FrameLayout.LayoutParams(-1, dp(54), Gravity.TOP))

        val center = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.HORIZONTAL
        }
        fun centerControl(iconResource: Int, action: () -> Unit, width: Int, forward: Boolean) {
            val holder = FrameLayout(this)
            val ten = TextView(this).apply {
                text = if (forward) "+10" else "−10"
                textSize = 12f
                setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                background = liveBlurMusicControlBackground()
                contentDescription = if (forward) "Forward 10 seconds" else "Rewind 10 seconds"
            }
            holder.addView(ten, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER))
            center.addView(holder, lp(dp(width), dp(66)))
            holder.setOnClickListener { action() }
        }
        centerControl(R.drawable.ic_video_rewind, { seekVideoPrecisely(video, (video.currentPosition - 10_000).coerceAtLeast(0)) }, 62, false)
        val playHolder = FrameLayout(this).apply { background = liveBlurMusicControlBackground() }
        val playShadow = ImageView(this).apply {
            tag = "nex_video_play_shadow"
            setImageResource(R.drawable.ic_video_pause)
            setColorFilter(Color.BLACK, android.graphics.PorterDuff.Mode.SRC_IN)
            alpha = 0.42f
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        playHolder.addView(playShadow, FrameLayout.LayoutParams(dp(27), dp(27), Gravity.CENTER).apply {
            topMargin = dp(1)
        })
        val playPause = ImageView(this).apply {
            tag = "nex_video_play_pause"
            setImageResource(R.drawable.ic_video_pause)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Pause"
        }
        playHolder.addView(playPause, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        center.addView(playHolder, lp(dp(56), dp(56)))
        playHolder.setOnClickListener {
            if (video.isPlaying) {
                video.pause()
                playPause.setImageResource(R.drawable.ic_video_play)
                playShadow.setImageResource(R.drawable.ic_video_play)
                playPause.contentDescription = "Play"
                videoCurrentlyPlaying = false
            } else {
                video.start()
                playPause.setImageResource(R.drawable.ic_video_pause)
                playShadow.setImageResource(R.drawable.ic_video_pause)
                playPause.contentDescription = "Pause"
                videoCurrentlyPlaying = true
            }
            publishLocalMediaSession(video.isPlaying)
        }
        centerControl(R.drawable.ic_video_forward, { seekVideoPrecisely(video, (video.currentPosition + 10_000).coerceAtMost(video.duration)) }, 62, true)
        page.addView(center, FrameLayout.LayoutParams(-2, dp(74), Gravity.CENTER))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(7), dp(14), dp(8))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xD9000000.toInt(), 0x00000000)
            )
        }
        val toolbar = LinearLayout(this).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        var videoMuted = false
        var lockIconActive = false
        fun canvasControllerIcon(kind: String): View = object : View(this) {
            private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = android.graphics.Paint.Style.FILL
            }
            private val line = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = 3.2f
                strokeCap = android.graphics.Paint.Cap.ROUND
                strokeJoin = android.graphics.Paint.Join.ROUND
            }
            override fun onDraw(canvas: android.graphics.Canvas) {
                super.onDraw(canvas)
                val save = canvas.save()
                canvas.scale(width / 48f, height / 48f)
                when (kind) {
                    "lock" -> {
                        val shackle = android.graphics.RectF(14f, if (lockIconActive) 8f else 5f, 34f, 29f)
                        canvas.drawRoundRect(shackle, 10f, 10f, line)
                        canvas.drawRoundRect(8f, 22f, 40f, 43f, 5f, 5f, fill)
                        canvas.drawCircle(24f, 31f, 2.5f, android.graphics.Paint(fill).apply { color = 0xFF222222.toInt() })
                        if (lockIconActive) canvas.drawRect(29f, 5f, 39f, 12f, android.graphics.Paint().apply { color = Color.BLACK; style = android.graphics.Paint.Style.FILL })
                    }
                    "rotate" -> {
                        canvas.save()
                        canvas.rotate(-14f, 23f, 25f)
                        canvas.drawRoundRect(11f, 14f, 35f, 36f, 4f, 4f, line)
                        canvas.drawRoundRect(14f, 17f, 32f, 33f, 2f, 2f, fill)
                        canvas.restore()
                        val arrow = android.graphics.Path().apply {
                            moveTo(33f, 5f); lineTo(43f, 7f); lineTo(37f, 14f); close()
                        }
                        canvas.drawArc(28f, 3f, 45f, 22f, 205f, 105f, false, line)
                        canvas.drawPath(arrow, fill)
                    }
                    "fit" -> {
                        val p = android.graphics.Path().apply {
                            moveTo(7f, 19f); lineTo(7f, 10f); quadTo(7f, 7f, 10f, 7f); lineTo(19f, 7f)
                            moveTo(29f, 7f); lineTo(38f, 7f); quadTo(41f, 7f, 41f, 10f); lineTo(41f, 19f)
                            moveTo(41f, 29f); lineTo(41f, 38f); quadTo(41f, 41f, 38f, 41f); lineTo(29f, 41f)
                            moveTo(19f, 41f); lineTo(10f, 41f); quadTo(7f, 41f, 7f, 38f); lineTo(7f, 29f)
                        }
                        canvas.drawPath(p, line)
                        canvas.drawCircle(24f, 24f, 5f, fill)
                    }
                    "timer" -> {
                        canvas.drawRoundRect(18f, 4f, 30f, 10f, 3f, 3f, fill)
                        canvas.drawCircle(24f, 27f, 17f, line)
                        canvas.drawCircle(24f, 27f, 12f, android.graphics.Paint(fill).apply { color = 0x22FFFFFF })
                        canvas.drawLine(24f, 27f, 24f, 17f, line)
                        canvas.drawLine(24f, 27f, 33f, 32f, line)
                        canvas.drawCircle(24f, 27f, 2.5f, fill)
                    }
                    "headphones" -> {
                        val band = android.graphics.Paint(line).apply { strokeWidth = 4f }
                        canvas.drawArc(9f, 7f, 39f, 39f, 180f, 180f, false, band)
                        canvas.drawRoundRect(6f, 23f, 15f, 40f, 4f, 4f, fill)
                        canvas.drawRoundRect(33f, 23f, 42f, 40f, 4f, 4f, fill)
                        canvas.drawRoundRect(8f, 26f, 13f, 36f, 2f, 2f, android.graphics.Paint().apply { color = 0xFF777777.toInt(); style = android.graphics.Paint.Style.FILL })
                        canvas.drawRoundRect(35f, 26f, 40f, 36f, 2f, 2f, android.graphics.Paint().apply { color = 0xFF777777.toInt(); style = android.graphics.Paint.Style.FILL })
                    }
                    "speaker" -> {
                        val body = android.graphics.Path().apply {
                            moveTo(5f, 19f); lineTo(14f, 19f); lineTo(25f, 11f)
                            quadTo(28f, 9f, 28f, 13f); lineTo(28f, 35f)
                            quadTo(28f, 39f, 25f, 37f); lineTo(14f, 29f); lineTo(5f, 29f); close()
                        }
                        canvas.drawPath(body, fill)
                        if (videoMuted) {
                            canvas.drawLine(34f, 16f, 44f, 32f, line)
                            canvas.drawLine(44f, 16f, 34f, 32f, line)
                        } else {
                            val wavePaint = android.graphics.Paint(line).apply { strokeWidth = 3f }
                            val innerWave = android.graphics.Path().apply {
                                moveTo(33f, 18f); quadTo(40f, 24f, 33f, 30f)
                            }
                            val outerWave = android.graphics.Path().apply {
                                moveTo(37f, 12f); quadTo(48f, 24f, 37f, 36f)
                            }
                            canvas.drawPath(innerWave, wavePaint)
                            canvas.drawPath(outerWave, wavePaint)
                        }
                    }
                }
                canvas.restoreToCount(save)
            }
        }
        fun tool(iconKind: String, description: String, action: () -> Unit) {
            val holder = FrameLayout(this).apply { background = liveBlurMusicControlBackground() }
            holder.addView(canvasControllerIcon(iconKind), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            toolbar.addView(holder, LinearLayout.LayoutParams(dp(48), dp(48)))
            holder.contentDescription = description
            holder.setOnClickListener { action() }
        }
        val lockTool = FrameLayout(this).apply { background = liveBlurMusicControlBackground() }
        val lockIcon = canvasControllerIcon("lock")
        lockTool.addView(lockIcon, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        toolbar.addView(lockTool, LinearLayout.LayoutParams(dp(48), dp(48)))
        lockTool.contentDescription = "Lock video controls"
        fun setLocked(value: Boolean) {
            videoControlsLocked = value
            top.visibility = if (value) View.GONE else View.VISIBLE
            center.visibility = if (value) View.GONE else View.VISIBLE
            bottom.visibility = View.VISIBLE
            for (index in 0 until toolbar.childCount) {
                val child = toolbar.getChildAt(index)
                if (child !== lockTool) child.visibility = if (value) View.INVISIBLE else View.VISIBLE
            }
            for (index in 1 until bottom.childCount) {
                bottom.getChildAt(index).visibility = if (value) View.GONE else View.VISIBLE
            }
            lockIconActive = value
            lockIcon.invalidate()
            lockTool.contentDescription = if (value) "Unlock video controls" else "Lock video controls"
            if (value) toast("Video locked · tap the lock icon to unlock")
        }
        setLocked(videoControlsLocked)
        tool("rotate", "Rotate screen") {
            val current = resources.configuration.orientation
            requestedOrientation = if (current == android.content.res.Configuration.ORIENTATION_PORTRAIT)
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        tool("fit", "Video size") { showVideoScaleOptions(video) }
        tool("timer", "Sleep timer") { showVideoSleepTimer(video) }
        tool("headphones", "Play as music") {
            pendingVideoPosition = video.currentPosition
            video.pause()
            val index = tracks.indexOfFirst { it.uri == item.uri }
            if (index >= 0) showAudio(index)
        }
        val muteTool = FrameLayout(this).apply { background = liveBlurMusicControlBackground() }
        val muteIcon = canvasControllerIcon("speaker")
        muteTool.addView(muteIcon, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        muteTool.contentDescription = "Mute video"
        muteTool.isClickable = true
        muteTool.setOnClickListener {
            videoMuted = !videoMuted
            activeVideoPlayer?.setVolume(if (videoMuted) 0f else 1f, if (videoMuted) 0f else 1f)
            muteTool.contentDescription = if (videoMuted) "Unmute video" else "Mute video"
            muteIcon.invalidate()
        }
        toolbar.addView(muteTool, LinearLayout.LayoutParams(dp(48), dp(48)))

        val videoProgressDrawable = ThemedRoundedProgressDrawable(
            trackColor = if (light) 0x33000000 else 0x66FFFFFF,
            progressColor = Color.WHITE,
            radius = dp(8).toFloat(),
            ambientColor = themeAccent,
            horizontalGlowInset = dp(22).toFloat()
        )
        val seek = VideoProgressView(this).apply {
            contentDescription = "Video progress"
            progressDrawable = videoProgressDrawable
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            setPadding(0, 0, 0, 0)
        }
        // Timestamp-indexed, predecoded thumbnails keep scrubbing responsive.
        // RGB_565 keeps the bounded high-density cache relatively small.
        val previewFrames = java.util.TreeMap<Long, Bitmap>()
        val previewFrame = FrameLayout(this).apply {
            background = rounded(0xF0181818.toInt(), 10)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            elevation = dp(12).toFloat()
            visibility = View.GONE
        }
        val previewImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(0xFF181818.toInt(), 7)
            clipToOutline = true
        }
        previewFrame.addView(previewImage, FrameLayout.LayoutParams(-1, dp(62)))
        val previewTime = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(0xE6000000.toInt(), 6)
        }
        previewFrame.addView(previewTime, FrameLayout.LayoutParams(-1, dp(20), Gravity.BOTTOM))
        var displayedPreviewBitmap: Bitmap? = null
        seek.onScrub = { target ->
            val duration = seek.durationMs.coerceAtLeast(1)
            val fraction = (target.toFloat() / duration).coerceIn(0f, 1f)
            val targetMs = target.toLong().coerceIn(0L, duration.toLong())
            val nearestFrame = synchronized(previewFrames) {
                val before = previewFrames.floorEntry(targetMs)
                val after = previewFrames.ceilingEntry(targetMs)
                when {
                    before == null -> after?.value
                    after == null -> before.value
                    targetMs - before.key <= after.key - targetMs -> before.value
                    else -> after.value
                }
            }
            if (nearestFrame != null) {
                if (displayedPreviewBitmap !== nearestFrame) {
                    previewImage.setImageBitmap(nearestFrame)
                    displayedPreviewBitmap = nearestFrame
                }
                previewFrame.visibility = View.VISIBLE
            }
            previewTime.text = time(target.toLong())
            val centerX = seek.x + seek.width * fraction
            previewFrame.x = (bottom.x + centerX - previewFrame.width / 2f)
                .coerceIn(0f, (page.width - previewFrame.width).toFloat().coerceAtLeast(0f))
            previewFrame.y = (bottom.y + seek.y - previewFrame.height - dp(8)).coerceAtLeast(dp(8).toFloat())
        }
        seek.onScrubEnd = { previewFrame.visibility = View.GONE }
        val timeRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val elapsed = label("00:00", 11, 0xE6FFFFFF.toInt())
        val total = label("00:00", 11, 0xE6FFFFFF.toInt()).apply { gravity = Gravity.END }
        timeRow.addView(elapsed, lp(0, dp(18), 1f))
        timeRow.addView(total, lp(-2, dp(18)))

        val strip = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, dp(5), 0, 0)
        }
        val thumbs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tracks.filter { it.isVideo }.forEach { track ->
            val selected = track.uri == item.uri
            val frame = FrameLayout(this).apply {
                background = rounded(if (selected) Color.WHITE else Color.TRANSPARENT, 8)
                setPadding(if (selected) dp(3) else 0, if (selected) dp(3) else 0,
                    if (selected) dp(3) else 0, if (selected) dp(3) else 0)
                clipToOutline = true
            }
            val image = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(0xFF242424.toInt(), 8)
                clipToOutline = true
            }
            frame.addView(image, FrameLayout.LayoutParams(dp(92), dp(52)))
            thumbs.addView(frame, LinearLayout.LayoutParams(dp(98), dp(58)).apply {
                rightMargin = dp(7)
            })
            frame.setOnClickListener {
                videoThumbScrollX = strip.scrollX
                showVideo(track)
            }
            Thread {
                val bitmap = loadVideoThumbnail(track.uri)
                runOnUiThread {
                    if (!isFinishing && bitmap != null && image.parent != null) image.setImageBitmap(bitmap)
                }
            }.start()
        }
        strip.addView(thumbs)
        strip.setOnScrollChangeListener { _, scrollX, _, _, _ -> videoThumbScrollX = scrollX }
        strip.post { strip.scrollTo(videoThumbScrollX, 0) }
        if (portrait) {
            // Preserve the earlier portrait arrangement: controls and video list
            // stay on separate rows so neither gets squeezed.
            bottom.addView(toolbar, lp(-1, dp(48)))
            bottom.addView(seek, lp(-1, dp(56)).apply { topMargin = dp(4) })
            bottom.addView(timeRow, lp(-1, dp(18)))
            bottom.addView(strip, lp(-1, dp(64)))
        } else {
            // Landscape: keep a clear gap between the controller cluster and
            // the independently scrollable video thumbnails.
            bottom.addView(seek, lp(-1, dp(56)))
            bottom.addView(timeRow, lp(-1, dp(18)))
            val controllerPickerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            controllerPickerRow.addView(toolbar, LinearLayout.LayoutParams(-2, dp(48)))
            controllerPickerRow.addView(View(this), LinearLayout.LayoutParams(dp(24), 1))
            controllerPickerRow.addView(strip, LinearLayout.LayoutParams(0, dp(64), 1f))
            bottom.addView(controllerPickerRow, lp(-1, dp(64)))
        }
        page.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        page.addView(previewFrame, FrameLayout.LayoutParams(dp(122), dp(88), Gravity.TOP or Gravity.START))
        root.addView(page, FrameLayout.LayoutParams(-1, -1))

        val gestureHud = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(12))
            background = liveBlurHudBackground(22)
            visibility = View.GONE
            elevation = dp(8).toFloat()
        }
        val gestureHudTitle = label("", 15, Color.WHITE, true).apply { gravity = Gravity.CENTER }
        val gestureHudTrack = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x66888888)
            minimumHeight = dp(6)
            maxHeight = dp(6)
        }
        gestureHud.addView(gestureHudTitle, lp(dp(176), dp(30)))
        gestureHud.addView(gestureHudTrack, lp(dp(176), dp(6)).apply { topMargin = dp(8) })
        page.addView(gestureHud, FrameLayout.LayoutParams(dp(220), dp(78), Gravity.CENTER))
        var controlsVisible = true
        var longPressActive = false
        var gestureSide = 0
        var preparedPlayer: MediaPlayer? = null
        val audioManager = getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        val maxVolume = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        var brightness = window.attributes.screenBrightness.takeIf { it >= 0f } ?: 0.5f
        val hideHud = Runnable { gestureHud.visibility = View.GONE }
        fun showHud(message: String) {
            gestureHudTitle.text = message
            gestureHudTitle.visibility = View.VISIBLE
            gestureHudTrack.visibility = View.GONE
            gestureHud.visibility = View.VISIBLE
            gestureHud.layoutParams = (gestureHud.layoutParams as FrameLayout.LayoutParams).apply { gravity = Gravity.CENTER }
            handler.removeCallbacks(hideHud)
            handler.postDelayed(hideHud, 850)
        }
        fun showLevelHud(value: Float, leftSide: Boolean) {
            gestureHudTitle.text = (if (leftSide) "Brightness " else "Volume ") + (value.coerceIn(0f, 1f) * 100).toInt() + "%"
            gestureHudTitle.visibility = View.VISIBLE
            gestureHudTrack.visibility = View.VISIBLE
            val target = (value.coerceIn(0f, 1f) * 1000).toInt()
            gestureHudTrack.progress = target
            gestureHud.visibility = View.VISIBLE
            gestureHud.layoutParams = (gestureHud.layoutParams as FrameLayout.LayoutParams).apply {
                gravity = Gravity.CENTER
                leftMargin = 0
                rightMargin = 0
                topMargin = 0
                bottomMargin = 0
            }
            handler.removeCallbacks(hideHud)
            handler.postDelayed(hideHud, 850)
        }
        val hideControls = Runnable {
            if (!videoControlsLocked) {
                controlsVisible = false
                top.visibility = View.GONE
                bottom.visibility = View.GONE
                center.visibility = View.GONE
            }
        }
        fun scheduleControlsAutoHide() {
            handler.removeCallbacks(hideControls)
            if (controlsVisible && !videoControlsLocked) handler.postDelayed(hideControls, 5_000)
        }
        fun setControlsVisible(visible: Boolean) {
            controlsVisible = visible
            top.visibility = if (visible) View.VISIBLE else View.GONE
            bottom.visibility = if (visible) View.VISIBLE else View.GONE
            center.visibility = if (visible) View.VISIBLE else View.GONE
            handler.removeCallbacks(hideControls)
            if (visible && !videoControlsLocked) scheduleControlsAutoHide()
        }
        lockTool.setOnClickListener {
            setLocked(!videoControlsLocked)
            if (!videoControlsLocked) scheduleControlsAutoHide()
            else handler.removeCallbacks(hideControls)
        }
        fun attachAutoHideTouchReset(view: View) {
            view.setOnTouchListener { _, event ->
                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) scheduleControlsAutoHide()
                false
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) attachAutoHideTouchReset(view.getChildAt(index))
            }
        }
        attachAutoHideTouchReset(top)
        attachAutoHideTouchReset(center)
        attachAutoHideTouchReset(bottom)
        val detector = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: android.view.MotionEvent): Boolean {
                scheduleControlsAutoHide()
                return true
            }
            override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                if (!videoControlsLocked) setControlsVisible(!controlsVisible)
                return true
            }
            override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                if (videoControlsLocked) return true
                if (e.x < page.width / 2f) {
                    video.seekTo((video.currentPosition - 10_000).coerceAtLeast(0))
                    showHud("−10 seconds")
                } else {
                    video.seekTo((video.currentPosition + 10_000).coerceAtMost(video.duration))
                    showHud("+10 seconds")
                }
                return true
            }
            override fun onLongPress(e: android.view.MotionEvent) {
                if (videoControlsLocked) return
                if (android.os.Build.VERSION.SDK_INT >= 23) {
                    try {
                        preparedPlayer?.let { player -> player.setPlaybackParams(player.playbackParams.setSpeed(2.0f)) }
                        longPressActive = true
                        showHud("2.0×")
                    } catch (_: Exception) { showHud("2× unavailable") }
                } else showHud("2× unavailable")
            }
            private var volumeRemainder = 0f
            override fun onScroll(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (videoControlsLocked) return true
                if (e1 == null || kotlin.math.abs(distanceY) < kotlin.math.abs(distanceX)) return false
                if (gestureSide == 0) gestureSide = if (e1.x < page.width / 2f) 1 else 2
                if (gestureSide == 1) {
                    // Left side: swipe up brightens, swipe down dims.
                    val delta = distanceY / page.height.toFloat() * 1.6f
                    brightness = (brightness + delta).coerceIn(0.02f, 1f)
                    window.attributes = window.attributes.apply { screenBrightness = brightness }
                    showLevelHud(brightness, true)
                } else {
                    // Right side: retain fractional movement so short swipes are not rounded to zero.
                    volumeRemainder += distanceY / page.height.toFloat() * maxVolume * 2.2f
                    val steps = volumeRemainder.toInt()
                    if (steps != 0) {
                        volumeRemainder -= steps
                        val current = audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                        val volume = (current + steps).coerceIn(0, maxVolume)
                        audioManager.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, volume, 0)
                        showLevelHud(volume.toFloat() / maxVolume, false)
                    }
                }
                return true
            }
        })
        fun handleVideoTouch(event: android.view.MotionEvent): Boolean {
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                gestureSide = 0
                detector.onTouchEvent(event)
                return true
            }
            detector.onTouchEvent(event)
            if (event.actionMasked == android.view.MotionEvent.ACTION_UP || event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                if (longPressActive && android.os.Build.VERSION.SDK_INT >= 23) {
                    try { preparedPlayer?.let { player -> player.setPlaybackParams(player.playbackParams.setSpeed(1.0f)) } } catch (_: Exception) {}
                    longPressActive = false
                    showHud("1.0×")
                }
                gestureSide = 0
                scheduleControlsAutoHide()
            }
            return true
        }
        video.setOnTouchListener { _, event -> handleVideoTouch(event) }
        page.setOnTouchListener { _, event -> handleVideoTouch(event) }

        video.setOnPreparedListener { mp ->
            preparedPlayer = mp
            mp.setVolume(if (videoMuted) 0f else 1f, if (videoMuted) 0f else 1f)
            activeVideoPlayer = mp
            video.setSourceSize(mp.videoWidth, mp.videoHeight)
            if (Build.VERSION.SDK_INT >= 19) {
                mp.setVideoScalingMode(
                    if (video.scaleMode == ScalableVideoView.ScaleMode.CROP)
                        MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                    else MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT
                )
            }
            seek.durationMs = mp.duration.coerceAtLeast(1)
            total.text = time(mp.duration.toLong())
            Thread {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this@MediaCenterActivity, item.uri)
                    val durationMs = mp.duration.toLong().coerceAtLeast(1L)
                    // Aim for a frame every 250 ms, with a hard cache cap to
                    // prevent long videos from consuming unbounded memory.
                    val sampleCount = kotlin.math.ceil(durationMs / 200.0)
                        .toInt().coerceIn(24, 720)
                    val previewWidth = dp(108)
                    val previewHeight = dp(61)
                    val destination = RectF(0f, 0f, previewWidth.toFloat(), previewHeight.toFloat())
                    val scalePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    for (frameIndex in 0 until sampleCount) {
                        val timeMs = if (sampleCount <= 1) 0L
                            else durationMs * frameIndex / (sampleCount - 1)
                        val frame = if (Build.VERSION.SDK_INT >= 27) {
                            retriever.getScaledFrameAtTime(
                                timeMs * 1000L,
                                MediaMetadataRetriever.OPTION_CLOSEST,
                                previewWidth,
                                previewHeight
                            )
                        } else {
                            retriever.getFrameAtTime(
                                timeMs * 1000L,
                                MediaMetadataRetriever.OPTION_CLOSEST
                            )
                        }
                        if (frame != null) {
                            val scaled = Bitmap.createBitmap(
                                previewWidth, previewHeight, Bitmap.Config.RGB_565
                            )
                            Canvas(scaled).drawBitmap(frame, null, destination, scalePaint)
                            if (!frame.isRecycled) frame.recycle()
                            synchronized(previewFrames) {
                                previewFrames[timeMs] = scaled
                            }
                        }
                    }
                } catch (error: Exception) {
                    android.util.Log.w("NexoriumVideo", "Seek preview frames unavailable", error)
                } finally {
                    try { retriever.release() } catch (_: Exception) {}
                }
            }.start()
            if (pendingVideoPosition > 0) {
                video.seekTo(pendingVideoPosition.coerceAtMost(mp.duration))
                pendingVideoPosition = 0
            }
            if (Build.VERSION.SDK_INT >= 23) {
                try { mp.playbackParams = mp.playbackParams.setSpeed(videoPlaybackSpeed) } catch (_: Exception) {}
            }
            if (pendingVideoWasPlaying) {
                video.start()
                playPause.setImageResource(R.drawable.ic_video_pause)
                playShadow.setImageResource(R.drawable.ic_video_pause)
                videoCurrentlyPlaying = true
            } else {
                video.pause()
                playPause.setImageResource(R.drawable.ic_video_play)
                playShadow.setImageResource(R.drawable.ic_video_play)
                videoCurrentlyPlaying = false
            }
            val task = object : Runnable {
                override fun run() {
                    if (video.isPlaying && !seek.isScrubbing) {
                        seek.progressMs = video.currentPosition
                        elapsed.text = time(video.currentPosition.toLong())
                    }
                    handler.postDelayed(this, if (video.isPlaying) 16 else 250)
                }
            }
            videoProgressTask = task
            handler.post(task)
            publishLocalMediaSession(video.isPlaying)
        }
        seek.onSeek = { target ->
            seekVideoPrecisely(video, target)
            publishLocalMediaSession(video.isPlaying)
        }
        video.setOnCompletionListener {
            videoCurrentlyPlaying = false
            playPause.setImageResource(R.drawable.ic_video_play)
            playShadow.setImageResource(R.drawable.ic_video_play)
            publishLocalMediaSession(false)
        }
        video.setOnErrorListener { _, what, extra ->
            android.util.Log.e("NexoriumVideo", "Video playback error what=" + what + " extra=" + extra + " uri=" + item.uri)
            toast("Can not play this video")
            true
        }
        video.setVideoURI(item.uri)
        scheduleControlsAutoHide()
    }

    private fun showVideoOptions(video: ScalableVideoView, anchor: View) {
        val panel = createMediaMenuPanel("Video options", "Playback and display")
        var closeMenu: ((() -> Unit) -> Unit) = { action -> action() }
        fun option(title: String, subtitle: String, action: () -> Unit) {
            panel.addView(mediaMenuOption(title, subtitle) { closeMenu(action) }, lp(-1, dp(54)).apply { topMargin = dp(6) })
        }
        val speedRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        speedsForVideo().forEach { speed ->
            val selected = speed == videoPlaybackSpeed
            val chip = TextView(this).apply {
                text = speed.toString() + "×"
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(if (selected) Color.WHITE else textColor)
                gravity = Gravity.CENTER
                background = rounded(if (selected) themeAccent else mediaMenuRowColor(), 10)
                setOnClickListener {
                    closeMenu {
                        videoPlaybackSpeed = speed
                        if (Build.VERSION.SDK_INT >= 23) {
                            try { activeVideoPlayer?.playbackParams = (activeVideoPlayer?.playbackParams ?: android.media.PlaybackParams()).setSpeed(speed) } catch (_: Exception) {}
                        }
                    }
                }
            }
            speedRow.addView(chip, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(5) })
        }
        panel.addView(label("PLAYBACK SPEED", 10, mutedColor, true), lp(-1, dp(22)).apply { topMargin = dp(8) })
        panel.addView(speedRow, lp(-1, dp(40)))
        option("Sleep timer", "Set a playback stop time") { showVideoSleepTimer(video) }
        option("Screen fit", "Fit, crop or stretch video") { showVideoScaleOptions(video) }
        closeMenu = showAnimatedMediaMenu(anchor, panel, 264, false)
    }

    private fun showVideoSpeedOptions(anchor: View) {
        val choices = listOf(1f, 1.5f, 2f, 2.5f, 3f)
        showFlatChoiceDialog("Playback speed", choices.map { speed ->
            (if (speed == videoPlaybackSpeed) "✓  " else "") + speed.toString() + "×" to {
                videoPlaybackSpeed = speed
                if (Build.VERSION.SDK_INT >= 23) {
                    try { activeVideoPlayer?.playbackParams = (activeVideoPlayer?.playbackParams ?: android.media.PlaybackParams()).setSpeed(videoPlaybackSpeed) } catch (_: Exception) {}
                }
                (anchor as? TextView)?.text = speed.toString() + "×"
            }
        })
    }

    private fun showVideoSleepTimer(video: VideoView) {
        val dialog = Dialog(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            background = rounded(surfaceColor, 18)
        }
        panel.addView(label("Sleep timer", 19, textColor, true), lp(-1, dp(42)))
        panel.addView(label("Stop playback automatically", 12, mutedColor), lp(-1, dp(24)))
        val presets = listOf(15, 30, 45, 60)
        presets.forEach { minutes ->
            val option = TextView(this).apply {
                text = "$minutes minutes"
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(textColor)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), 0, dp(14), 0)
                background = rounded(if (themeMode == "light") 0xFFF0F0F4.toInt() else if (themeMode == "oled") 0xFF171717.toInt() else 0xFF302842.toInt(), 10)
                setOnClickListener { dialog.dismiss(); setVideoSleepTimer(video, minutes) }
            }
            panel.addView(option, lp(-1, dp(46)).apply { topMargin = dp(6) })
        }
        val customRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        val customMinutes = EditText(this).apply {
            hint = "Custom minutes"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            textSize = 14f
            setTextColor(textColor)
            setHintTextColor(mutedColor)
            background = rounded(if (themeMode == "light") 0xFFF0F0F4.toInt() else if (themeMode == "oled") 0xFF171717.toInt() else 0xFF302842.toInt(), 10)
            setPadding(dp(12), 0, dp(12), 0)
        }
        val setCustom = TextView(this).apply {
            text = "Set"
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(themeAccent)
            gravity = Gravity.CENTER
            setOnClickListener {
                val minutes = customMinutes.text.toString().toIntOrNull()
                if (minutes == null || minutes !in 1..1440) {
                    customMinutes.error = "Enter 1–1440 minutes"
                } else {
                    dialog.dismiss()
                    setVideoSleepTimer(video, minutes)
                }
            }
        }
        customRow.addView(customMinutes, lp(0, dp(46), 1f))
        customRow.addView(setCustom, lp(dp(58), dp(46)))
        panel.addView(customRow, lp(-1, dp(46)).apply { topMargin = dp(8) })
        val actions = LinearLayout(this).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        val cancelTimer = TextView(this).apply {
            text = "Cancel timer"
            textSize = 13f
            setTextColor(themeAccent)
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener {
                sleepTimer?.let { handler.removeCallbacks(it) }
                sleepTimer = null
                dialog.dismiss()
                toast("Sleep timer cancelled")
            }
        }
        val close = TextView(this).apply {
            text = "Close"
            textSize = 13f
            setTextColor(mutedColor)
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { dialog.dismiss() }
        }
        actions.addView(cancelTimer, lp(-2, dp(42)))
        actions.addView(close, lp(-2, dp(42)))
        panel.addView(actions, lp(-1, dp(42)).apply { topMargin = dp(4) })
        dialog.setContentView(panel)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(minOf(resources.displayMetrics.widthPixels - dp(48), dp(360)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showVideoScaleOptions(video: ScalableVideoView) {
        val choices = listOf(
            "Fit to screen" to ScalableVideoView.ScaleMode.FIT,
            "Crop" to ScalableVideoView.ScaleMode.CROP,
            "Stretch" to ScalableVideoView.ScaleMode.STRETCH
        )
        showFlatChoiceDialog("Video size", choices.map { (name, mode) ->
            (if (video.scaleMode == mode) "✓  $name" else name) to {
                videoScaleMode = mode
                video.scaleMode = mode
                if (Build.VERSION.SDK_INT >= 19) {
                    activeVideoPlayer?.setVideoScalingMode(
                        if (mode == ScalableVideoView.ScaleMode.CROP)
                            MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                        else MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT
                    )
                }
            }
        })
    }

    private fun setVideoSleepTimer(video: VideoView, minutes: Int) {
        sleepTimer?.let { handler.removeCallbacks(it) }
        val task = Runnable { video.pause(); toast("Sleep timer finished") }
        sleepTimer = task; handler.postDelayed(task, minutes * 60_000L)
        toast("Sleep timer set for " + minutes + " minutes")
    }

    private fun setVideoImmersive(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            val controller = window.insetsController
            if (enabled) {
                controller?.hide(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars())
                controller?.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller?.show(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (enabled) (
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            ) else View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    private fun ColorDrawableCompat(color: Int) = android.graphics.drawable.ColorDrawable(color)
    private fun showAudioOptions(anchor: View) {
        val panel = createMediaMenuPanel("Music options", "Playback and track")
        var closeMenu: ((() -> Unit) -> Unit) = { action -> action() }
        fun option(title: String, subtitle: String, action: () -> Unit) {
            panel.addView(mediaMenuOption(title, subtitle) { closeMenu(action) }, lp(-1, dp(54)).apply { topMargin = dp(6) })
        }
        option("Audio channel", "Stereo and individual channels") { showAudioChannelOptions() }
        option("Sleep timer", "Stop playback automatically") { showSleepTimerOptions() }
        option("Playback speed", "Adjust music speed") { showSpeedOptions() }
        option("Share track", "Share this audio file") { shareCurrentTrack() }
        option("Track information", "View file details") { showTrackInfo() }
        option("Delete track", "Remove this audio file") { confirmDeleteCurrentTrack() }
        closeMenu = showAnimatedMediaMenu(anchor, panel, 252, true)
    }

    private fun showLibraryItemOptions(item: LocalTrack, index: Int, anchor: View) {
        if (index !in tracks.indices) return
        val panel = createMediaMenuPanel(
            if (item.isVideo) "Video options" else "Audio options",
            if (item.isVideo) "Play and manage this video" else "Play and manage this track"
        )
        var closeMenu: ((() -> Unit) -> Unit) = { action -> action() }
        fun option(title: String, subtitle: String, action: () -> Unit) {
            panel.addView(mediaMenuOption(title, subtitle) { closeMenu(action) },
                lp(-1, dp(50)).apply { topMargin = dp(6) })
        }
        option(if (item.isVideo) "Play video" else "Play music", "Open in Nexorium Player") {
            libraryScrollY = root.findViewWithTag<ScrollView>("nex_media_library_scroll")?.scrollY ?: libraryScrollY
            if (item.isVideo) showVideo(item) else showAudio(index)
        }
        if (item.isVideo) {
            option("Play as music", "Listen to the video's audio") {
                pendingVideoPosition = 0
                showAudio(index)
            }
        }
        option(if (item.isVideo) "Share video" else "Share track", "Send this media file") { shareLocalTrack(item) }
        option("Media information", "View file details") { showTrackInfo(item) }
        option(if (item.isVideo) "Delete video" else "Delete track", "Remove this file from device") { confirmDeleteTrack(item) }
        val anchorPos = IntArray(2)
        val rootPos = IntArray(2)
        anchor.getLocationOnScreen(anchorPos)
        root.getLocationOnScreen(rootPos)
        val placeAbove = anchorPos[1] - rootPos[1] > root.height / 2
        closeMenu = showAnimatedMediaMenu(anchor, panel, 252, placeAbove)
    }

    private fun shareLocalTrack(item: LocalTrack) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = if (item.isVideo) "video/*" else "audio/*"
            putExtra(Intent.EXTRA_STREAM, item.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Share media"))
    }

    private fun showTrackInfo(item: LocalTrack) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
            background = rounded(surfaceColor, 12)
        }
        panel.addView(label("Media information", 18, textColor, true), lp(-1, dp(42)))
        listOf(
            "Title" to item.title,
            "Artist" to item.artist,
            "Duration" to time(item.duration),
            "Type" to if (item.isVideo) "Video" else "Audio",
            "Location" to (item.uri.lastPathSegment ?: "Unknown")
        ).forEach { (name, value) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = rounded(if (light) Color.rgb(240, 244, 248) else if (themeMode == "oled") Color.rgb(20, 20, 20) else Color.rgb(47, 39, 65), 8)
            }
            row.addView(label(name, 11, mutedColor, true))
            row.addView(label(value, 14, textColor))
            panel.addView(row, lp(-1, -2).apply { topMargin = dp(6) })
        }
        val dialog = Dialog(this)
        panel.addView(label("Close", 14, themeAccent, true).apply {
            gravity = Gravity.CENTER
            setOnClickListener { dialog.dismiss() }
        }, lp(-1, dp(42)))
        dialog.setContentView(panel)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(minOf(resources.displayMetrics.widthPixels - dp(48), dp(360)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun confirmDeleteTrack(item: LocalTrack) {
        showFlatChoiceDialog("Delete this file?", listOf("Delete permanently" to { deleteCurrentTrack(item) }))
    }

    private var mediaMenuDismiss: ((() -> Unit) -> Unit)? = null

    private fun mediaMenuRowColor(): Int = when (themeMode) {
        "light" -> Color.rgb(232, 237, 243)
        "oled" -> Color.rgb(29, 29, 32)
        else -> Color.rgb(48, 40, 66)
    }

    private fun createMediaMenuPanel(title: String, subtitle: String): LinearLayout {
        val base = when (themeMode) {
            "light" -> intArrayOf(Color.rgb(250, 252, 255), Color.rgb(232, 237, 243))
            "oled" -> intArrayOf(Color.rgb(25, 25, 27), Color.rgb(8, 8, 9))
            else -> intArrayOf(Color.rgb(48, 41, 66), Color.rgb(25, 22, 36))
        }
        val bg = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, base).apply {
            cornerRadius = dp(22).toFloat()
            setStroke(dp(1), if (themeMode == "light") 0x553B3548 else 0x44FFFFFF)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = bg
            elevation = dp(18).toFloat()
            addView(LinearLayout(this@MediaCenterActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(title, 17, textColor, true), lp(-1, dp(25)))
                addView(label(subtitle, 11, mutedColor), lp(-1, dp(20)))
            }, lp(-1, dp(46)))
            addView(View(this@MediaCenterActivity).apply {
                background = rounded(themeAccent, 2)
            }, lp(dp(34), dp(3)).apply { topMargin = dp(4); bottomMargin = dp(3) })
        }
    }

    private fun mediaMenuOption(title: String, subtitle: String, action: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(10), 0)
            background = rounded(mediaMenuRowColor(), 12)
            isClickable = true
            isFocusable = true
        }
        row.addView(View(this).apply { background = rounded(themeAccent, 3) }, lp(dp(3), dp(28)))
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
            addView(label(title, 13, textColor, true), lp(-1, dp(20)))
            addView(label(subtitle, 10, mutedColor), lp(-1, dp(16)))
        }
        row.addView(labels, lp(0, -2, 1f))
        row.addView(label("›", 22, themeAccent, true).apply { gravity = Gravity.CENTER }, lp(dp(20), dp(36)))
        row.setOnClickListener { action() }
        return row
    }

    private fun showAnimatedMediaMenu(anchor: View, panel: View, widthDp: Int, placeAbove: Boolean): ((() -> Unit) -> Unit) {
        mediaMenuDismiss?.invoke({})
        val overlay = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT); isClickable = true }
        overlay.setOnClickListener { mediaMenuDismiss?.invoke({}) }
        val measuredWidth = dp(widthDp)
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(measuredWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val measuredHeight = panel.measuredHeight
        val anchorPos = IntArray(2)
        val rootPos = IntArray(2)
        anchor.getLocationOnScreen(anchorPos)
        root.getLocationOnScreen(rootPos)
        val x = (anchorPos[0] - rootPos[0] + anchor.width - measuredWidth).coerceIn(dp(8), (root.width - measuredWidth - dp(8)).coerceAtLeast(dp(8)))
        val y = if (placeAbove) {
            (anchorPos[1] - rootPos[1] - measuredHeight - dp(8)).coerceAtLeast(dp(8))
        } else {
            (anchorPos[1] - rootPos[1] + anchor.height + dp(6)).coerceAtMost((root.height - measuredHeight - dp(8)).coerceAtLeast(dp(8)))
        }
        overlay.addView(panel, FrameLayout.LayoutParams(measuredWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = x
            topMargin = y
        })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        panel.pivotX = (anchorPos[0] - rootPos[0] + anchor.width / 2f - x).coerceIn(0f, measuredWidth.toFloat())
        panel.pivotY = (anchorPos[1] - rootPos[1] + anchor.height / 2f - y).coerceIn(0f, measuredHeight.toFloat())
        panel.alpha = 0.22f
        panel.scaleX = 0.82f
        panel.scaleY = 0.82f
        panel.translationX = 0f
        panel.translationY = dp(7).toFloat()
        lateinit var dismiss: ((() -> Unit) -> Unit)
        dismiss = { after ->
            panel.animate().cancel()
            panel.animate()
                .scaleX(0.82f).scaleY(0.82f).alpha(0f)
                .translationX(0f).translationY(dp(7).toFloat())
                .setDuration(170L)
                .setInterpolator(android.view.animation.AccelerateInterpolator(1.45f))
                .withEndAction {
                    if (mediaMenuDismiss === dismiss) mediaMenuDismiss = null
                    root.removeView(overlay)
                    after()
                }.start()
        }
        mediaMenuDismiss = dismiss
        panel.animate()
            .scaleX(1f).scaleY(1f).alpha(1f)
            .translationX(0f).translationY(0f)
            .setDuration(280L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.7f))
            .start()
        return { after -> dismiss(after) }
    }

    private fun speedsForVideo() = listOf(1f, 1.5f, 2f, 2.5f, 3f)

    private fun showFlatChoiceDialog(title: String, choices: List<Pair<String, () -> Unit>>) {
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(16), dp(18), dp(12)); background = rounded(surfaceColor, 12) }
        panel.addView(label(title, 18, textColor, true), lp(-1, dp(42)))
        val dialog = Dialog(this)
        choices.forEach { (name, action) ->
            panel.addView(TextView(this).apply {
                text = name; textSize = 14f; setTextColor(textColor); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(12), 0)
                background = rounded(if (light) Color.rgb(240,240,244) else if (themeMode == "oled") Color.rgb(22,22,22) else Color.rgb(48,40,66), 8)
                setOnClickListener { dialog.dismiss(); action() }
            }, lp(-1, dp(46)).apply { topMargin = dp(5) })
        }
        panel.addView(TextView(this).apply { text = "Cancel"; textSize = 14f; gravity = Gravity.CENTER; setTextColor(themeAccent); setOnClickListener { dialog.dismiss() } }, lp(-1, dp(42)))
        dialog.setContentView(panel); dialog.window?.setBackgroundDrawableResource(android.R.color.transparent); dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(minOf(resources.displayMetrics.widthPixels - dp(48), dp(360)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showAudioChannelOptions() {
        showFlatChoiceDialog("Audio Channel", listOf(
            "Stereo" to { player?.setVolume(1f, 1f); toast("Stereo audio") },
            "Left only" to { player?.setVolume(1f, 0f); toast("Left channel") },
            "Right only" to { player?.setVolume(0f, 1f); toast("Right channel") }
        ))
    }

    private fun showSpeedOptions() {
        val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        showFlatChoiceDialog("Playback speed", speeds.map { speed ->
            (if (speed == 1f) "Normal (1.0×)" else speed.toString() + "×") to {
                playbackSpeed = speed
                try { player?.playbackParams = (player?.playbackParams ?: android.media.PlaybackParams()).setSpeed(speed) } catch (_: Exception) {}
                progressAnchorPosition = player?.currentPosition ?: 0
                progressAnchorTime = SystemClock.elapsedRealtime()
            }
        })
    }

    private fun showSleepTimerOptions() {
        showFlatChoiceDialog("Sleep timer", listOf(
            "15 minutes" to { setSleepTimer(15) },
            "30 minutes" to { setSleepTimer(30) },
            "45 minutes" to { setSleepTimer(45) },
            "60 minutes" to { setSleepTimer(60) },
            "Cancel timer" to { sleepTimer?.let { handler.removeCallbacks(it) }; sleepTimer = null; toast("Sleep timer cancelled") }
        ))
    }

    private fun setSleepTimer(minutes: Int) {
        sleepTimer?.let { handler.removeCallbacks(it) }
        val task = Runnable { player?.pause(); findViewWithTag<AudioControlIconView>("nex_audio_play")?.playing = false; toast("Sleep timer finished") }
        sleepTimer = task
        handler.postDelayed(task, minutes * 60_000L)
        toast("Sleep timer set for " + minutes + " minutes")
    }

    private fun shareCurrentTrack() {
        val item = tracks.getOrNull(currentIndex) ?: return
        val send = Intent(Intent.ACTION_SEND).apply { type = if (item.isVideo) "video/*" else "audio/*"; putExtra(Intent.EXTRA_STREAM, item.uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        startActivity(Intent.createChooser(send, "Share media"))
    }

    private fun showTrackInfo() {
        val item = tracks.getOrNull(currentIndex) ?: return
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(16), dp(18), dp(12)); background = rounded(surfaceColor, 12) }
        panel.addView(label("Media information", 18, textColor, true), lp(-1, dp(42)))
        listOf("Title" to item.title, "Artist" to item.artist, "Duration" to time(item.duration), "Type" to if (item.isVideo) "Video" else "Audio", "Location" to (item.uri.lastPathSegment ?: "Unknown")).forEach { (name, value) ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)); background = rounded(if (light) Color.rgb(242,242,245) else if (themeMode == "oled") Color.rgb(20,20,20) else Color.rgb(47,39,65), 8) }
            row.addView(label(name, 11, mutedColor, true))
            row.addView(label(value, 14, textColor))
            panel.addView(row, lp(-1, -2).apply { topMargin = dp(6) })
        }
        val dialog = Dialog(this)
        panel.addView(label("Close", 14, themeAccent, true).apply { gravity = Gravity.CENTER; setOnClickListener { dialog.dismiss() } }, lp(-1, dp(42)))
        dialog.setContentView(panel); dialog.window?.setBackgroundDrawableResource(android.R.color.transparent); dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(minOf(resources.displayMetrics.widthPixels - dp(48), dp(360)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    private fun confirmDeleteCurrentTrack() {
        val item = tracks.getOrNull(currentIndex) ?: return
        showFlatChoiceDialog("Delete this file?", listOf("Delete permanently" to { deleteCurrentTrack(item) }))
    }

    private fun deleteCurrentTrack(item: LocalTrack) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val request = MediaStore.createDeleteRequest(contentResolver, listOf(item.uri))
                startIntentSenderForResult(request.intentSender, 7302, null, 0, 0, 0)
            } else {
                val deleted = contentResolver.delete(item.uri, null, null) > 0
                if (deleted) { tracks.remove(item); showLibrary(); toast("Media deleted") } else toast("Unable to delete media")
            }
        } catch (_: Exception) { toast("Delete permission required") }
    }

    private fun showSortOptions() {
        showFlatChoiceDialog("Sort by", listOf(
            "Name: A to Z" to { sortMode = "name_asc"; showLibrary() },
            "Name: Z to A" to { sortMode = "name_desc"; showLibrary() },
            "Duration: shortest first" to { sortMode = "duration_asc"; showLibrary() },
            "Duration: longest first" to { sortMode = "duration_desc"; showLibrary() },
            "Newest first" to { sortMode = "newest"; showLibrary() }
        ))
    }

    private fun loadVideoThumbnail(uri: Uri): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= 29) contentResolver.loadThumbnail(uri, android.util.Size(dp(58), dp(58)), null)
            else {
                val id = ContentUris.parseId(uri)
                MediaStore.Video.Thumbnails.getThumbnail(contentResolver, id, MediaStore.Video.Thumbnails.MICRO_KIND, null)
            }
        } catch (_: Exception) { null }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7302 && resultCode == RESULT_OK) {
            currentIndex = -1
            loadLibrary()
            showLibrary()
            toast("Media deleted")
        }
    }

    private fun showQueue() {
        val current = tracks.getOrNull(currentIndex)
        val videoQueue = current?.isVideo == true
        val items = tracks.filter { it.isVideo == videoQueue }
        if (items.isEmpty()) { toast(if (videoQueue) "No videos in library" else "No music in library"); return }
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(12)); background = rounded(surfaceColor, 12) }
        val dialog = Dialog(this)
        panel.addView(label(if (videoQueue) "Video queue" else "Music queue", 18, textColor, true), lp(-1, dp(42)))
        val scroll = ScrollView(this)
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        items.forEach { track ->
            rows.addView(label(track.title, 14, textColor).apply { setPadding(dp(12), 0, dp(8), 0); background = rounded(if (light) Color.rgb(240,240,244) else if (themeMode == "oled") Color.rgb(22,22,22) else Color.rgb(48,40,66), 8); setOnClickListener { dialog.dismiss(); if (track.isVideo) showVideo(track) else showAudio(tracks.indexOf(track)) } }, lp(-1, dp(44)).apply { topMargin = dp(5) })
        }
        scroll.addView(rows); panel.addView(scroll, lp(-1, dp(280)))
        panel.addView(label("Close", 14, themeAccent, true).apply { gravity = Gravity.CENTER; setOnClickListener { dialog.dismiss() } }, lp(-1, dp(42)))
        dialog.setContentView(panel); dialog.window?.setBackgroundDrawableResource(android.R.color.transparent); dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(minOf(resources.displayMetrics.widthPixels - dp(48), dp(360)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    private fun playPrevious() {
        val list = tracks.indices.filter { !tracks[it].isVideo }
        if (list.isEmpty()) return
        val pos = list.indexOf(currentIndex)
        showAudio(list[if (pos <= 0) list.lastIndex else pos - 1])
    }

    private fun playNext() {
        val list = tracks.indices.filter { !tracks[it].isVideo }
        if (list.isEmpty()) return
        val pos = list.indexOf(currentIndex)
        val next = if (shuffle && list.size > 1) list.filter { it != currentIndex }.random()
            else list[(pos + 1).mod(list.size)]
        showAudio(next)
    }

    private fun stopPlayer() {
        handler.removeCallbacks(progressTask)
        try { player?.stop() } catch (_: Exception) { }
        try { player?.release() } catch (_: Exception) { }
        player = null
        stopLocalMediaSession()
    }

    private fun releaseVideoOnly() { /* VideoView releases its own playback when its view is removed. */ }

    private fun <T : View> findViewWithTag(tag: String): T? = root.findViewWithTag(tag) as? T

    private fun audioControl(
        icon: String,
        size: Int,
        color: Int,
        prominent: Boolean = false,
        click: (View) -> Unit
    ): AudioControlIconView = AudioControlIconView(this, icon, color, size.toFloat()).apply {
        contentDescription = when (icon) {
            "repeat" -> "Repeat"
            "previous" -> "Previous"
            "play" -> "Play or pause"
            "next" -> "Next"
            else -> "More options"
        }
        background = glassAudioControlBackground()
        elevation = 0f
        setOnClickListener {
            animate().cancel()
            scaleX = 0.88f
            scaleY = 0.88f
            animate().scaleX(1.08f).scaleY(1.08f).setDuration(150)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.5f))
                .withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(90).start() }.start()
            click(this)
        }
    }

    private fun control(text: String, size: Int, prominent: Boolean = false, click: (View) -> Unit): TextView =
        label(text, size, if (prominent) themeAccent else textColor, true).apply {
            gravity = Gravity.CENTER
            background = null
            elevation = 0f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (prominent) setShadowLayer(dp(7).toFloat(), 0f, 0f, themeAccent)
            setOnClickListener {
                animate().cancel()
                scaleX = 0.82f
                scaleY = 0.82f
                alpha = 0.72f
                rotation = if (prominent) -5f else -3f
                animate().scaleX(1.08f).scaleY(1.08f).alpha(1f).rotation(0f)
                    .setDuration(190)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.7f))
                    .withEndAction {
                        animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                    }.start()
                click(this)
            }
        }

    private fun pillButton(text: String) = TextView(this).apply {
        this.text = text
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(12), 0, dp(12), 0)
        setTextColor(textColor)
        background = rounded(surfaceColor, 24)
    }

    private fun label(text: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun glassAudioControlBackground() = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(0x2CFFFFFF, 0x16FFFFFF, 0x24FFFFFF)
    ).apply {
        shape = GradientDrawable.OVAL
        setStroke(dp(1), 0x48FFFFFF)
    }

    // Music controls let the continuously blurred artwork backdrop show through;
    // this is a restrained overlay, not a frosted-glass gradient.
    private fun liveBlurMusicControlBackground() = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(0x18000000)
        setStroke(dp(1), 0x55FFFFFF)
    }

    private fun liveBlurHudBackground(radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(0x18000000)
        setStroke(dp(1), 0x55FFFFFF)
    }

    // Rounded translucent glass surface for in-player volume, brightness and speed HUDs.
    private fun glassHudBackground(radius: Int) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(0x50FFFFFF, 0x2AFFFFFF, 0x42FFFFFF)
    ).apply {
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), 0x88000000.toInt())
    }

    private fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun time(ms: Long): String {
        val seconds = (ms.coerceAtLeast(0) / 1000).toInt()
        return String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60)
    }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onBackPressed() {
        if (showingPlayer && videoControlsLocked) {
            toast("Video is locked · tap unlock to exit")
            return
        }
        if (showingPlayer) { showLibrary() } else super.onBackPressed()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && showingPlayer) setVideoImmersive(true)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (showingPlayer) {
            val video = findViewWithTag<ScalableVideoView>("nex_video_view")
            val item = tracks.getOrNull(currentIndex)
            if (video != null && item?.isVideo == true) {
                pendingVideoPosition = video.currentPosition
                pendingVideoWasPlaying = video.isPlaying
                showVideo(item)
            }
        }
    }

    override fun onDestroy() {
        miniProgressTask?.let { handler.removeCallbacks(it) }
        liveSearchTask?.let { handler.removeCallbacks(it) }
        liveSearchTask = null
        if (localMediaReceiverRegistered) {
            try { unregisterReceiver(localMediaControlReceiver) } catch (_: Exception) {}
            localMediaReceiverRegistered = false
        }
        miniAmbientView = null
        musicAmbientView = null
        releaseMiniVideoPlayer()
        savedScreenBrightness?.let { previous ->
            window.attributes = window.attributes.apply { screenBrightness = previous }
        }
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        stopPlayer()
        currentArt?.let { if (!it.isRecycled) it.recycle() }
        super.onDestroy()
    }
}
