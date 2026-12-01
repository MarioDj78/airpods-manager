package it.mariodelucia.podsmanager

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.graphics.ColorUtils

/**
 * Anello batteria con sfumatura e alone leggero.
 * Disegnato in accelerazione hardware (niente blur software) per consumare poco;
 * l'animazione gira solo durante il riempimento e, in carica, per pochi impulsi.
 */
class BatteryRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val d = resources.displayMetrics.density
    private val strokeW = 6f * d

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeW
        color = Color.argb(26, 255, 255, 255)
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeW
        strokeCap = Paint.Cap.ROUND
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeW * 2.6f
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()

    private var progress = 0f
    private var color = Color.parseColor("#34D399")
    private var pulse = 0f
    private var progressAnim: ValueAnimator? = null
    private var pulseAnim: ValueAnimator? = null

    fun setLevel(level: Int?, ringColor: Int, charging: Boolean, delay: Long = 0L) {
        color = ringColor
        updateShader()
        progressAnim?.cancel()
        progressAnim = ValueAnimator.ofFloat(progress, (level ?: 0).toFloat()).apply {
            duration = 1000
            startDelay = delay
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        pulseAnim?.cancel()
        pulse = 0f
        if (charging) {
            // Tre impulsi e poi si ferma: niente animazioni infinite
            pulseAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 900
                startDelay = delay + 1000
                repeatMode = ValueAnimator.REVERSE
                repeatCount = 5
                addUpdateListener {
                    pulse = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    fun stop() {
        progressAnim?.cancel()
        pulseAnim?.cancel()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val inset = strokeW * 1.6f
        rect.set(inset, inset, w - inset, h - inset)
        updateShader()
    }

    private fun updateShader() {
        if (width == 0) return
        val cx = width / 2f
        val cy = height / 2f
        val tail = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(color, Color.parseColor("#22D3EE"), 0.45f), 170)
        val head = ColorUtils.blendARGB(color, Color.WHITE, 0.2f)
        val shader = SweepGradient(cx, cy, intArrayOf(tail, color, head), floatArrayOf(0f, 0.75f, 1f))
        val m = Matrix()
        m.preRotate(-90f, cx, cy)
        shader.setLocalMatrix(m)
        arcPaint.shader = shader
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawArc(rect, 0f, 360f, false, trackPaint)
        if (progress <= 0.5f) return
        val sweep = 360f * progress / 100f
        haloPaint.color = ColorUtils.setAlphaComponent(color, (28 + 50 * pulse).toInt())
        canvas.drawArc(rect, -90f, sweep, false, haloPaint)
        canvas.drawArc(rect, -90f, sweep, false, arcPaint)
    }
}
