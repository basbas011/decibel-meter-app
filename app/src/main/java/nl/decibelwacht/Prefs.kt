package nl.decibelwacht

import android.content.Context
import java.util.Calendar

/** Eenvoudige opslag van de instellingen. */
object Prefs {
    const val DEFAULT_THRESHOLD = 85
    const val DEFAULT_CALIBRATION = 90
    const val ALL_DAYS = 0xFE // bit n = Calendar.DAY_OF_WEEK n (1 = zondag ... 7 = zaterdag)

    private fun sp(c: Context) = c.getSharedPreferences("decibelwacht", Context.MODE_PRIVATE)

    fun threshold(c: Context): Int = sp(c).getInt("threshold", DEFAULT_THRESHOLD)
    fun setThreshold(c: Context, v: Int) = sp(c).edit().putInt("threshold", v).apply()

    /** Offset (dB) die bij de dBFS-meting wordt opgeteld om bij een geschatte dB SPL uit te komen. */
    fun calibration(c: Context): Int = sp(c).getInt("calibration", DEFAULT_CALIBRATION)
    fun setCalibration(c: Context, v: Int) = sp(c).edit().putInt("calibration", v).apply()

    /** Om de hoeveel minuten er gemeten wordt. 0 = continu luisteren. */
    fun intervalMinutes(c: Context): Int = sp(c).getInt("interval", 0)
    fun setIntervalMinutes(c: Context, v: Int) = sp(c).edit().putInt("interval", v).apply()

    fun scheduleEnabled(c: Context): Boolean = sp(c).getBoolean("sch_on", false)
    fun setScheduleEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("sch_on", v).apply()

    fun days(c: Context): Int = sp(c).getInt("sch_days", ALL_DAYS)
    fun setDays(c: Context, v: Int) = sp(c).edit().putInt("sch_days", v).apply()

    fun startMinutes(c: Context): Int = sp(c).getInt("sch_start", 9 * 60)
    fun setStartMinutes(c: Context, v: Int) = sp(c).edit().putInt("sch_start", v).apply()

    fun endMinutes(c: Context): Int = sp(c).getInt("sch_end", 22 * 60)
    fun setEndMinutes(c: Context, v: Int) = sp(c).edit().putInt("sch_end", v).apply()

    fun vibrate(c: Context): Boolean = sp(c).getBoolean("vibrate", true)
    fun setVibrate(c: Context, v: Boolean) = sp(c).edit().putBoolean("vibrate", v).apply()

    fun watch(c: Context): Boolean = sp(c).getBoolean("watch", true)
    fun setWatch(c: Context, v: Boolean) = sp(c).edit().putBoolean("watch", v).apply()

    /** Tijdstip (ms) tot wanneer de bewaking gepauzeerd is. 0 = niet gepauzeerd. */
    fun pausedUntil(c: Context): Long = sp(c).getLong("paused_until", 0L)
    fun setPausedUntil(c: Context, v: Long) = sp(c).edit().putLong("paused_until", v).apply()
    fun isPaused(c: Context): Boolean = pausedUntil(c) > System.currentTimeMillis()

    /** Is het nu een moment waarop de app volgens het schema mag meten? */
    fun inSchedule(c: Context): Boolean {
        if (!scheduleEnabled(c)) return true
        val cal = Calendar.getInstance()
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val start = startMinutes(c)
        val end = endMinutes(c)
        val days = days(c)
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        val prev = if (dow == 1) 7 else dow - 1
        fun dayOn(d: Int) = (days and (1 shl d)) != 0
        return when {
            start == end -> dayOn(dow)                       // hele dag
            start < end -> dayOn(dow) && now in start until end
            else -> (now >= start && dayOn(dow)) ||          // over middernacht heen
                (now < end && dayOn(prev))
        }
    }
}
