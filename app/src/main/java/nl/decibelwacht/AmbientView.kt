package nl.decibelwacht

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Bewegende achtergrond: kleurverloop dat meeloopt met het geluid, kringen rond het getal
 * en een golf onderin. Animeert alleen zolang [animating] aan staat (app zichtbaar).
 */
class AmbientView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    /** Huidig geluidsniveau in dB. */
    var level = 55f
    var threshold = 85
    /** true als er nu echt gemeten wordt (niet uit, gepauzeerd of buiten schema). */
    var active = false
    /** Kringen en een hoge golf alleen op het Nu-scherm. */
    var nowScreen = true
    /** Hoogte (px) van het midden van het getal, voor het middelpunt van de kringen. */
    var rippleY = -1f

    var animating = false
        set(v) { field = v; if (v) { lastNanos = 0L; postInvalidateOnAnimation() } }

    private val d = resources.displayMetrics.density
    private val reduced = try {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    } catch (_: Exception) { false }

    private var shown = 55f
    private var hue = 186f
    private var sat = 0.50f
    private var ringOn = 1f
    private var waveAmp = 1f
    private var time = 0.0
    private var lastNanos = 0L
    private var spawn = 0f

    private class Ring(var r: Float, var a: Float)
    private val rings = ArrayList<Ring>()

    private val bgPaint = Paint()
    private val glowPaint = Paint()
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val hsl = FloatArray(3)

    private fun hsla(h: Float, s: Float, l: Float, a: Float): Int {
        hsl[0] = h; hsl[1] = s.coerceIn(0f, 1f); hsl[2] = l
        return ColorUtils.setAlphaComponent(ColorUtils.HSLToColor(hsl), (a.coerceIn(0f, 1f) * 255).toInt())
    }

    private fun frac(v: Float) = ((v - 30f) / 80f).coerceIn(0f, 1f)
    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun targetHue(v: Float): Float = when {
        !active -> 200f
        v >= threshold -> 10f
        v < 60f -> 186f
        else -> lerp(186f, 32f, (v - 60f) / max(1f, threshold - 60f))
    }

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        var dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1e9f).coerceAtMost(0.05f)
        lastNanos = now
        if (reduced) dt *= 0.35f
        time += dt

        val w = width.toFloat()
        val h = height.toFloat()
        val k = min(1f, dt * 3f)
        shown += (level - shown) * k
        val f = if (active) frac(shown) else 0f
        val loud = active && shown >= threshold
        hue += (targetHue(shown) - hue) * min(1f, dt * 2.5f)
        sat += ((if (active) 0.50f else 0.14f) - sat) * min(1f, dt * 2.5f)
        val cy = if (rippleY > 0) rippleY else h * 0.26f

        // achtergrond
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            hsla(hue, sat - 0.04f, 0.17f, 1f), hsla(hue, sat + 0.05f, 0.06f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        glowPaint.shader = RadialGradient(
            w / 2, cy, w * 0.75f,
            hsla(hue, 0.9f, 0.6f, if (active) 0.16f + f * 0.24f else 0.06f), hsla(hue, 0.9f, 0.6f, 0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, glowPaint)

        // kringen
        ringOn += ((if (nowScreen && active) 1f else 0f) - ringOn) * min(1f, dt * 4f)
        spawn += dt
        if (nowScreen && active && spawn >= lerp(1.8f, 0.24f, f)) {
            spawn = 0f
            rings.add(Ring(70 * d, 0.85f))
        }
        val speed = (28 + f * 160) * d
        ringPaint.strokeWidth = 1.5f * d
        val it = rings.iterator()
        while (it.hasNext()) {
            val r = it.next()
            r.r += speed * dt
            r.a -= dt * (0.3f + f * 0.2f)
            if (r.a <= 0f) { it.remove(); continue }
            ringPaint.color = hsla(hue, 0.85f, 0.72f, r.a * ringOn)
            canvas.drawCircle(w / 2, cy, r.r, ringPaint)
        }

        // golf
        waveAmp += ((if (nowScreen) 1f else 0.35f) - waveAmp) * min(1f, dt * 3f)
        val mid = h * (if (nowScreen) 0.70f else 0.82f)
        val amp = (5 + f * f * 95) * d * waveAmp
        val step = 4 * d
        for (layer in 2 downTo 0) {
            path.reset()
            path.moveTo(0f, h)
            var x = 0f
            while (x <= w + step) {
                val e = 0.35f + 0.65f * sin(PI * x / w).toFloat().coerceAtLeast(0f).pow(1.2f)
                val y = mid + layer * 16 * d +
                    sin(x / w * (4 + layer * 2) + time * (1.4 + layer * 0.8) * (0.5 + f)).toFloat() * amp * e * (1 - layer * 0.2f) +
                    sin(x / w * 12 + time * 2.6).toFloat() * amp * 0.14f * e
                path.lineTo(x, y)
                x += step
            }
            path.lineTo(w, h)
            path.close()
            val light = when (layer) { 0 -> 0.58f; 1 -> 0.46f; else -> 0.36f }
            wavePaint.color = hsla(hue, if (loud) 0.85f else max(0.2f, sat + 0.2f), light, if (layer == 0) 0.5f else 0.3f)
            canvas.drawPath(path, wavePaint)
        }

        if (animating) postInvalidateOnAnimation()
    }
}
