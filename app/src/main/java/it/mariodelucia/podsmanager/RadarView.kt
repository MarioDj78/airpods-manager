package it.mariodelucia.podsmanager

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.graphics.ColorUtils

/** Radar con onde che partono dal centro; il punto si avvicina al centro quando le cuffie sono vicine. */
class RadarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val d = resources.displayMetrics.density
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * d
        color = Color.argb(40, 255, 255, 255)
    }
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * d
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)

    private var phase = 0f
    private var anim: ValueAnimator? = null

    /** 0 = lontanissimo, 1 = attaccato; null = nessun segnale. */
    var proximity: Float? = null
        set(v) {
            field = v
            invalidate()
        }
    var color: Int = Color.parseColor("#34D399")

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2200
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        anim?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy) - 4 * d
        for (i in 1..3) canvas.drawCircle(cx, cy, r * i / 3f, ring)

        // Onde: più veloci e luminose quando sei vicino
        val p = proximity
        for (k in 0..1) {
            val t = (phase + k * 0.5f) % 1f
            wave.color = ColorUtils.setAlphaComponent(if (p == null) Color.WHITE else color, ((1 - t) * 110).toInt())
            canvas.drawCircle(cx, cy, r * t, wave)
        }

        // Centro: il telefono
        dot.color = Color.WHITE
        canvas.drawCircle(cx, cy, 5 * d, dot)

        if (p != null) {
            val dist = r * (1f - p.coerceIn(0f, 1f)) * 0.92f
            val px = cx
            val py = cy - dist
            halo.color = ColorUtils.setAlphaComponent(color, 70)
            canvas.drawCircle(px, py, 18 * d, halo)
            dot.color = color
            canvas.drawCircle(px, py, 9 * d, dot)
        }
    }
}
