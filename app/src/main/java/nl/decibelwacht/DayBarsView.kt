package nl.decibelwacht

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.res.ResourcesCompat

/** 24 balkjes: minuten te hard per uur, met een tijdas eronder. */
class DayBarsView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private var data = FloatArray(24)
    private var currentHour = 0
    private val density = resources.displayMetrics.density

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8CEEFCFB")
        textSize = 10f * resources.displayMetrics.scaledDensity
        typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
    }
    private val rect = RectF()

    fun setData(minutesPerHour: FloatArray, hour: Int) {
        data = minutesPerHour
        currentHour = hour
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val axisH = axisPaint.textSize + 6 * density
        val chartH = height - axisH
        val gap = 3 * density
        val bw = (width - gap * 23) / 24f
        val scale = maxOf(5f, data.maxOrNull() ?: 0f)
        val minH = 3 * density
        val radius = 2 * density

        for (i in 0 until 24) {
            val v = data[i]
            val h = if (i <= currentHour) maxOf(minH, v / scale * chartH) else minH
            barPaint.color = when {
                i == currentHour -> Color.WHITE
                v >= 1f -> Color.parseColor("#FF8A63")
                else -> Color.parseColor("#47FFFFFF")
            }
            val x = i * (bw + gap)
            rect.set(x, chartH - h, x + bw, chartH)
            canvas.drawRoundRect(rect, radius, radius, barPaint)
        }

        val labels = arrayOf("00", "06", "12", "18", "24")
        val y = height - 2 * density
        labels.forEachIndexed { i, s ->
            axisPaint.textAlign = when (i) {
                0 -> Paint.Align.LEFT
                labels.lastIndex -> Paint.Align.RIGHT
                else -> Paint.Align.CENTER
            }
            canvas.drawText(s, width * i / 4f, y, axisPaint)
        }
    }
}
