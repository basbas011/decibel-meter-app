package nl.decibelwacht

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider

class MainActivity : AppCompatActivity(), LevelStore.Listener {

    private lateinit var gauge: GaugeView
    private lateinit var history: HistoryView
    private lateinit var status: TextView
    private lateinit var toggle: MaterialButton
    private lateinit var thresholdLabel: TextView
    private lateinit var calibrationLabel: TextView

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

        toggle.setOnClickListener {
            if (LevelStore.running) MonitorService.stop(this) else startMonitoring()
        }
        applyThreshold()
        applyCalibration()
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
        gauge.active = running
        gauge.value = db
        history.invalidate()
        toggle.setText(if (running) R.string.stop else R.string.start)
        status.text = when {
            !running -> getString(R.string.status_off)
            db >= Prefs.threshold(this) -> getString(R.string.status_too_loud)
            else -> getString(R.string.status_ok)
        }
    }
}
