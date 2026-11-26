package nl.decibelwacht

import android.content.Context

/** Eenvoudige opslag van de instellingen. */
object Prefs {
    const val DEFAULT_THRESHOLD = 85
    const val DEFAULT_CALIBRATION = 90

    private fun sp(c: Context) = c.getSharedPreferences("decibelwacht", Context.MODE_PRIVATE)

    fun threshold(c: Context): Int = sp(c).getInt("threshold", DEFAULT_THRESHOLD)
    fun setThreshold(c: Context, v: Int) = sp(c).edit().putInt("threshold", v).apply()

    /** Offset (dB) die bij de dBFS-meting wordt opgeteld om bij een geschatte dB SPL uit te komen. */
    fun calibration(c: Context): Int = sp(c).getInt("calibration", DEFAULT_CALIBRATION)
    fun setCalibration(c: Context, v: Int) = sp(c).edit().putInt("calibration", v).apply()
}
