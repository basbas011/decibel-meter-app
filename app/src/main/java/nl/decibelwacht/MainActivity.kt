package nl.decibelwacht

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import java.util.Calendar
import java.util.Locale

class MainActivity : AppCompatActivity(), LevelStore.Listener {

    private lateinit var gauge: GaugeView
    private lateinit var history: HistoryView
    private lateinit var status: TextView
    private lateinit var toggle: MaterialButton
    private lateinit var thresholdLabel: TextView
    private lateinit var calibrationLabel: TextView
    private lateinit var intervalLabel: TextView
    private lateinit var scheduleBox: View
    private lateinit var fromBtn: MaterialButton
    private lateinit var toBtn: MaterialButton

    // Chips staan in de volgorde ma t/m zo; dit zijn de bijbehorende Calendar.DAY_OF_WEEK-waarden.
    private val dayValues = intArrayOf(
        Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY,
        Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY
    )
    private val chipIds = intArrayOf(
        R.id.chip0, R.id.chip1, R.id.chip2, R.id.chip3, R.id.chip4, R.id.chip5, R.id.chip6
    )

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true || hasMic()) {
            MonitorService.start(this)
        } else {
            status.setText(R.string.need_mic)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        gauge = findViewById(R.id.gauge)
        history = findViewById(R.id.history)
        status = findViewById(R.id.status)
        toggle = findViewById(R.id.toggle)
        thresholdLabel = findViewById(R.id.thresholdLabel)
        calibrationLabel = findViewById(R.id.calibrationLabel)
        intervalLabel = findViewById(R.id.intervalLabel)
        scheduleBox = findViewById(R.id.scheduleBox)
        fromBtn = findViewById(R.id.fromBtn)
        toBtn = findViewById(R.id.toBtn)

        val thresholdSlider = findViewById<Slider>(R.id.thresholdSlider)
        thresholdSlider.value = Prefs.threshold(this).toFloat()
        thresholdSlider.addOnChangeListener { _, v, _ ->
            Prefs.setThreshold(this, v.toInt()); applyThreshold()
        }

        val calibrationSlider = findViewById<Slider>(R.id.calibrationSlider)
        calibrationSlider.value = Prefs.calibration(this).toFloat()
        calibrationSlider.addOnChangeListener { _, v, _ ->
            Prefs.setCalibration(this, v.toInt()); applyCalibration()
        }

        val intervalSlider = findViewById<Slider>(R.id.intervalSlider)
        intervalSlider.value = Prefs.intervalMinutes(this).toFloat()
        intervalSlider.addOnChangeListener { _, v, _ ->
            Prefs.setIntervalMinutes(this, v.toInt()); applyInterval()
        }

        val scheduleSwitch = findViewById<MaterialSwitch>(R.id.scheduleSwitch)
        scheduleSwitch.isChecked = Prefs.scheduleEnabled(this)
        scheduleSwitch.setOnCheckedChangeListener { _, on ->
            Prefs.setScheduleEnabled(this, on)
            scheduleBox.visibility = if (on) View.VISIBLE else View.GONE
        }
        scheduleBox.visibility = if (scheduleSwitch.isChecked) View.VISIBLE else View.GONE

        val days = Prefs.days(this)
        chipIds.forEachIndexed { i, id ->
            val chip = findViewById<Chip>(id)
            chip.isChecked = (days and (1 shl dayValues[i])) != 0
            chip.setOnCheckedChangeListener { _, _ -> saveDays() }
        }

        fromBtn.setOnClickListener {
            pickTime(Prefs.startMinutes(this)) { Prefs.setStartMinutes(this, it); applyTimes() }
        }
        toBtn.setOnClickListener {
            pickTime(Prefs.endMinutes(this)) { Prefs.setEndMinutes(this, it); applyTimes() }
        }

        toggle.setOnClickListener {
            if (LevelStore.running) MonitorService.stop(this) else startMonitoring()
        }
        applyThreshold()
        applyCalibration()
        applyInterval()
        applyTimes()
    }

    override fun onStart() {
        super.onStart()
        LevelStore.add(this)
        onLevel(LevelStore.current, LevelStore.running)
    }

    override fun onStop() {
        LevelStore.remove(this)
        super.onStop()
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(
        this, Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    private fun startMonitoring() {
        val needed = mutableListOf<String>()
        if (!hasMic()) needed += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) needed += Manifest.permission.POST_NOTIFICATIONS

        if (needed.isEmpty()) MonitorService.start(this) else permissions.launch(needed.toTypedArray())
    }

    private fun saveDays() {
        var mask = 0
        chipIds.forEachIndexed { i, id ->
            if (findViewById<Chip>(id).isChecked) mask = mask or (1 shl dayValues[i])
        }
        Prefs.setDays(this, mask)
    }

    private fun pickTime(currentMinutes: Int, onPicked: (Int) -> Unit) {
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(TimeFormat.CLOCK_24H)
            .setHour(currentMinutes / 60)
            .setMinute(currentMinutes % 60)
            .build()
        picker.addOnPositiveButtonClickListener { onPicked(picker.hour * 60 + picker.minute) }
        picker.show(supportFragmentManager, "time")
    }

    private fun fmt(minutes: Int) = String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60)

    private fun applyTimes() {
        fromBtn.text = getString(R.string.from_time, fmt(Prefs.startMinutes(this)))
        toBtn.text = getString(R.string.to_time, fmt(Prefs.endMinutes(this)))
    }

    private fun applyInterval() {
        val m = Prefs.intervalMinutes(this)
        intervalLabel.text =
            if (m == 0) getString(R.string.interval_continuous) else getString(R.string.interval_label, m)
    }

    private fun applyThreshold() {
        val t = Prefs.threshold(this)
        gauge.threshold = t
        history.threshold = t
        thresholdLabel.text = getString(R.string.threshold_label, t)
    }

    private fun applyCalibration() {
        calibrationLabel.text = getString(R.string.calibration_label, Prefs.calibration(this))
    }

    override fun onLevel(db: Float, running: Boolean) {
        val phase = LevelStore.phase
        gauge.active = running && phase != LevelStore.Phase.OUTSIDE
        gauge.value = db
        history.invalidate()
        toggle.setText(if (running) R.string.stop else R.string.start)
        status.text = when {
            !running -> getString(R.string.status_off)
            phase == LevelStore.Phase.OUTSIDE -> getString(R.string.status_outside)
            phase == LevelStore.Phase.WAITING ->
                getString(R.string.status_waiting, Prefs.intervalMinutes(this))
            db >= Prefs.threshold(this) -> getString(R.string.status_too_loud)
            else -> getString(R.string.status_ok)
        }
    }
}
