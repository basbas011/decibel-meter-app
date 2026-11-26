package nl.decibelwacht

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/** Lijngrafiek van de laatste minuut met de drempel als stippellijn. */
class HistoryView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var threshold = 85
        set(v) { field = v; invalidate() }

    private val minDb = 20f
    private val maxDb = 120f
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.parseColor("#40A9FF")
        strokeJoin = Paint.Join.ROUND
    }
    private val limit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.parseColor("#FF4D4F")
        pathEffect = DashPathEffect(floatArrayOf(16f, 12f), 0f)
    }
    private val path = Path()

    private fun y(db: Float) = height - (db - minDb) / (maxDb - minDb) * height

    override fun onDraw(canvas: Canvas) {
        val ty = y(threshold.toFloat().coerceIn(minDb, maxDb))
        canvas.drawLine(0f, ty, width.toFloat(), ty, limit)

        val data = LevelStore.history
        if (data.size < 2) return
        path.reset()
        val step = width / 239f
        val offset = (240 - data.size) * step
        data.forEachIndexed { i, v ->
            val x = offset + i * step
            val yy = y(v.coerceIn(minDb, maxDb))
            if (i == 0) path.moveTo(x, yy) else path.lineTo(x, yy)
        }
        canvas.drawPath(path, line)
    }
}
