package com.mazen.linky

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.mazen.linky.util.Motion
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

class WavyProgress @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var ready = false

    private fun dpToPx(dp: Float): Float = dp * context.resources.displayMetrics.density

    // Specs الرسمية لـ Material 3
    private val strokeWidthPx = dpToPx(8f)
    private val gapSizePx = dpToPx(4f)
    private val stopSizePx = dpToPx(6f) // نقطة نهاية صغيرة

    private val amplitude = dpToPx(4f)
    private val wavelength = dpToPx(36f)

    // لون الـ Wave النشط (Primary - النبيتي الغامق لـ Linky)
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.primary)
    }

    // لون الـ Track الخلفي (surfaceContainerHighest)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.surfaceContainerHighest)
    }

    // لون نقطة النهاية (surfaceContainerHighest)
    private val stopIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.surfaceContainerHighest)
    }

    private val path = Path()
    private var progress = 0f

    private enum class Mode { DETERMINATE, INDETERMINATE }

    private var mode = Mode.DETERMINATE
    val isIndeterminate: Boolean
        get() = mode == Mode.INDETERMINATE

    private var phase = 0f
    private var ampFraction = 1f // 1 = موجة كاملة، 0 = خط مستقيم
    private var ampTarget = 1f
    private var ampSpring: SpringAnimation? = null

    private var sweepT = 0f
    private val sweepEase = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val seg1 = FloatArray(2)
    private val seg2 = FloatArray(2)

    private val phaseAnimator = ValueAnimator.ofFloat(0f, (2 * PI).toFloat()).apply {
        duration = 1000 // سرعة الاهتزاز الملحوظة
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    private val sweepAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1800
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            sweepT = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        ready = true
    }

    /** الحالة 1: تتبع التقدم بالموجة، وعند 100% تتحول إلى خط مستقيم. */
    fun setProgress(value: Float) {
        progress = value.coerceIn(0f, 1f)
        mode = Mode.DETERMINATE
        ViewCompat.setStateDescription(this, "${(progress * 100).toInt()}%")
        animateAmplitudeTo(if (progress >= 1f) 0f else 1f)
        syncAnimators()
        invalidate()
    }

    /** الحالة 2: معالجة غير محددة المدة؛ تعود الموجة وتتحرك مقاطع متتابعة على المسار. */
    fun setIndeterminate() {
        if (mode == Mode.INDETERMINATE) return
        mode = Mode.INDETERMINATE
        animateAmplitudeTo(1f)
        syncAnimators()
        invalidate()
    }

    private fun animateAmplitudeTo(target: Float) {
        if (target == ampTarget && ampFraction == target) return
        ampTarget = target
        ampSpring?.cancel()
        ampSpring = SpringAnimation(FloatValueHolder(ampFraction)).apply {
            spring = SpringForce(target)
                .setStiffness(Motion.EffectsSlow.stiffness)
                .setDampingRatio(Motion.EffectsSlow.damping)
            setMinimumVisibleChange(1f / 500f)
            addUpdateListener { _, v, _ ->
                ampFraction = v.coerceIn(0f, 1f)
                invalidate()
            }
            addEndListener { _, _, _, _ -> syncAnimators() }
            start()
        }
    }

    private fun syncAnimators() {
        if (!ready) return
        val live = isAttachedToWindow && isShown
        val needWave = ampTarget > 0f || ampFraction > 0.001f
        if (live && needWave) {
            if (!phaseAnimator.isStarted) phaseAnimator.start()
        } else {
            phaseAnimator.cancel()
        }

        if (live && mode == Mode.INDETERMINATE) {
            if (!sweepAnimator.isStarted) sweepAnimator.start()
        } else {
            sweepAnimator.cancel()
        }
    }

    private fun waveY(x: Float, cy: Float, amp: Float): Float =
        cy + amp * sin((x / wavelength * 2f * PI.toFloat()) + phase)

    private fun drawWave(canvas: Canvas, x0: Float, x1: Float, cy: Float, amp: Float) {
        if (x1 <= x0) return
        if (amp < 0.01f) {
            canvas.drawLine(x0, cy, x1, cy, wavePaint)
            return
        }
        if (x1 - x0 < 1f) {
            canvas.drawPoint(x0, cy, wavePaint)
            return
        }
        path.reset()
        path.moveTo(x0, waveY(x0, cy, amp))
        var x = x0
        while (x < x1) {
            x = min(x + 2f, x1)
            path.lineTo(x, waveY(x, cy, amp))
        }
        canvas.drawPath(path, wavePaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val cap = strokeWidthPx / 2f
        val left = cap
        val right = width - cap
        if (right <= left) return

        val cy = height / 2f
        val amp = amplitude * ampFraction

        if (mode == Mode.INDETERMINATE) {
            drawIndeterminate(canvas, left, right, cy, amp)
        } else {
            drawDeterminate(canvas, left, right, cy, amp)
        }
    }

    private fun drawDeterminate(canvas: Canvas, left: Float, right: Float, cy: Float, amp: Float) {
        val waveEnd = left + (right - left) * progress
        if (progress < 1f) {
            val stopX = right - stopSizePx / 2f - dpToPx(4f)
            val trackStart = waveEnd + gapSizePx + strokeWidthPx
            val trackEnd = stopX - stopSizePx / 2f - gapSizePx
            if (trackStart < trackEnd) {
                canvas.drawLine(trackStart, cy, trackEnd, cy, trackPaint)
            }
            canvas.drawCircle(stopX, cy, stopSizePx / 2f, stopIndicatorPaint)
        }
        drawWave(canvas, left, waveEnd, cy, amp)
    }

    private fun sweep(out: FloatArray, hs: Float, he: Float, ts: Float, te: Float) {
        out[0] = sweepEase.getInterpolation(((sweepT - ts) / (te - ts)).coerceIn(0f, 1f))
        out[1] = sweepEase.getInterpolation(((sweepT - hs) / (he - hs)).coerceIn(0f, 1f))
    }

    private fun drawIndeterminate(canvas: Canvas, left: Float, right: Float, cy: Float, amp: Float) {
        val len = right - left
        val g = gapSizePx + strokeWidthPx
        sweep(seg1, 0f, 0.417f, 0.185f, 0.600f)
        sweep(seg2, 0.556f, 0.870f, 0.704f, 1f)

        var cursor = left
        for (s in arrayOf(seg1, seg2)) {
            val a = left + len * s[0]
            val b = left + len * s[1]
            if (b - a < 1f) continue
            if (a - g > cursor) {
                canvas.drawLine(cursor, cy, a - g, cy, trackPaint)
            }
            drawWave(canvas, a, b, cy, amp)
            cursor = maxOf(cursor, b + g)
        }
        if (right > cursor) {
            canvas.drawLine(cursor, cy, right, cy, trackPaint)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimators()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnimators()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncAnimators()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        phaseAnimator.cancel()
        sweepAnimator.cancel()
        ampSpring?.cancel()
    }
}
