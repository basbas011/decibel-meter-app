package nl.decibelwacht

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Houdt per dag bij hoe lang het te hard was, de hoogste en gemiddelde waarde en de meldingen.
 * Wordt in het geheugen bijgewerkt door de service en af en toe opgeslagen.
 */
object StatsStore {

    class Alert(val time: Long, var db: Int, var seconds: Float)

    class Day(val key: String) {
        val loudSeconds = FloatArray(24)
        var max = 0f
        var sum = 0.0
        var count = 0L
        var first = 0L
        val alerts = mutableListOf<Alert>()

        val loudMinutesTotal: Int get() = Math.round(loudSeconds.sum() / 60f)
        val average: Int get() = if (count == 0L) 0 else Math.round(sum / count).toInt()
        fun loudMinutesPerHour() = FloatArray(24) { loudSeconds[it] / 60f }

        fun copy(): Day = Day(key).also { d ->
            loudSeconds.copyInto(d.loudSeconds)
            d.max = max; d.sum = sum; d.count = count; d.first = first
            alerts.forEach { d.alerts.add(Alert(it.time, it.db, it.seconds)) }
        }
    }

    private const val KEEP_DAYS = 8
    private var appContext: Context? = null
    private val days = HashMap<String, Day>()
    private var openAlert: Alert? = null
    private val keyFormat = SimpleDateFormat("yyyyMMdd", Locale.US)

    fun init(c: Context) {
        if (appContext == null) appContext = c.applicationContext
    }

    private fun prefs() = appContext?.getSharedPreferences("decibelwacht_stats", Context.MODE_PRIVATE)

    private fun keyFor(time: Long): String = synchronized(keyFormat) { keyFormat.format(Date(time)) }

    private fun day(key: String): Day = days.getOrPut(key) { load(key) }

    // ------------------------------------------------------------ bijwerken (service)

    @Synchronized
    fun addSample(db: Float, seconds: Float, loud: Boolean) {
        val now = System.currentTimeMillis()
        val d = day(keyFor(now))
        if (d.first == 0L) d.first = now
        d.max = maxOf(d.max, db)
        d.sum += db
        d.count++
        if (loud) {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            d.loudSeconds[hour] += seconds
        }
    }

    /** Begint een nieuwe melding (een periode van te hard geluid). */
    @Synchronized
    fun startAlert(db: Float) {
        val now = System.currentTimeMillis()
        val a = Alert(now, db.toInt(), 0f)
        day(keyFor(now)).alerts.add(0, a)
        openAlert = a
    }

    /** Verlengt de lopende melding zolang het te hard blijft. */
    @Synchronized
    fun extendAlert(db: Float, seconds: Float) {
        openAlert?.let {
            it.seconds += seconds
            it.db = maxOf(it.db, db.toInt())
        }
    }

    @Synchronized
    fun endAlert() { openAlert = null }

    // ------------------------------------------------------------ lezen (scherm)

    @Synchronized
    fun today(): Day = day(keyFor(System.currentTimeMillis())).copy()

    /** De afgelopen dagen (zonder vandaag), nieuwste eerst: naam van de dag en minuten te hard. */
    @Synchronized
    fun lastDays(n: Int = 6): List<Pair<String, Int?>> {
        val nameFormat = SimpleDateFormat("EEEE", Locale("nl", "NL"))
        val cal = Calendar.getInstance()
        val out = mutableListOf<Pair<String, Int?>>()
        repeat(n) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
            val d = day(keyFor(cal.timeInMillis))
            val name = nameFormat.format(cal.time).replaceFirstChar { it.uppercase() }
            out.add(name to (if (d.count == 0L) null else d.loudMinutesTotal))
        }
        return out
    }

    // ------------------------------------------------------------ opslaan

    @Synchronized
    fun save() {
        val p = prefs() ?: return
        val e = p.edit()
        for ((key, d) in days) {
            if (d.count == 0L && d.alerts.isEmpty()) continue
            e.putString("d_$key", toJson(d).toString())
        }
        // oude dagen opruimen
        val cutoff = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -KEEP_DAYS) }
        val cutoffKey = keyFor(cutoff.timeInMillis)
        p.all.keys.filter { it.startsWith("d_") && it.removePrefix("d_") < cutoffKey }.forEach { e.remove(it) }
        days.keys.filter { it < cutoffKey }.forEach { days.remove(it) }
        e.apply()
    }

    private fun toJson(d: Day) = JSONObject().apply {
        put("loud", JSONArray().apply { d.loudSeconds.forEach { put(it.toDouble()) } })
        put("max", d.max.toDouble())
        put("sum", d.sum)
        put("count", d.count)
        put("first", d.first)
        put("alerts", JSONArray().apply {
            d.alerts.take(50).forEach {
                put(JSONObject().put("t", it.time).put("db", it.db).put("s", it.seconds.toDouble()))
            }
        })
    }

    private fun load(key: String): Day {
        val d = Day(key)
        val raw = prefs()?.getString("d_$key", null) ?: return d
        try {
            val o = JSONObject(raw)
            val loud = o.getJSONArray("loud")
            for (i in 0 until minOf(24, loud.length())) d.loudSeconds[i] = loud.getDouble(i).toFloat()
            d.max = o.optDouble("max", 0.0).toFloat()
            d.sum = o.optDouble("sum", 0.0)
            d.count = o.optLong("count", 0L)
            d.first = o.optLong("first", 0L)
            val al = o.optJSONArray("alerts") ?: JSONArray()
            for (i in 0 until al.length()) {
                val a = al.getJSONObject(i)
                d.alerts.add(Alert(a.getLong("t"), a.getInt("db"), a.optDouble("s", 0.0).toFloat()))
            }
        } catch (_: Exception) {
        }
        return d
    }
}
