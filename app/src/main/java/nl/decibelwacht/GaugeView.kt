package nl.decibelwacht

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/** Halfronde meter met het huidige dB-niveau en een streepje voor de drempel. */
class GaugeView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var value = 0f
        set(v) { field = v; invalidate() }
    var threshold = 85
        set(v) { field = v; invalidate() }
    var active = false
        set(v) { field = v; invalidate() }

    private val minDb = 20f
    private val maxDb = 120f
    private val startAngle = 135f
    private val sweep = 270f

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = Color.parseColor("#26FFFFFF")
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = Color.WHITE
    }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B3FFFFFF"); textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    fun colorFor(db: Float): Int = when {
        db >= threshold -> Color.parseColor("#FF4D4F")
        db >= threshold - 10 -> Color.parseColor("#FFA940")
        db >= 60 -> Color.parseColor("#FADB14")
        else -> Color.parseColor("#52C41A")
    }

    private fun fraction(db: Float) = ((db - minDb) / (maxDb - minDb)).coerceIn(0f, 1f)

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        val stroke = size * 0.07f
        val pad = stroke
        rect.set(
            (width - size) / 2f + pad, (height - size) / 2f + pad,
            (width + size) / 2f - pad, (height + size) / 2f - pad
        )
        track.strokeWidth = stroke
        arc.strokeWidth = stroke
        canvas.drawArc(rect, startAngle, sweep, false, track)

        if (active) {
            arc.color = colorFor(value)
            canvas.drawArc(rect, startAngle, sweep * fraction(value), false, arc)
        }

        // drempelstreepje
        val cx = rect.centerX()
        val cy = rect.centerY()
        val r = rect.width() / 2f
        val ang = Math.toRadians((startAngle + sweep * fraction(threshold.toFloat())).toDouble())
        tick.strokeWidth = stroke * 0.25f
        val inner = r - stroke * 0.9f
        val outer = r + stroke * 0.9f
        canvas.drawLine(
            cx + inner * Math.cos(ang).toFloat(), cy + inner * Math.sin(ang).toFloat(),
            cx + outer * Math.cos(ang).toFloat(), cy + outer * Math.sin(ang).toFloat(), tick
        )

        big.textSize = size * 0.30f
        small.textSize = size * 0.08f
        val text = if (active) value.toInt().toString() else "--"
        canvas.drawText(text, cx, cy + big.textSize * 0.2f, big)
        canvas.drawText("dB", cx, cy + big.textSize * 0.2f + small.textSize * 1.6f, small)
    }
}
