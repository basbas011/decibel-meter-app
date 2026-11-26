package nl.decibelwacht

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), LevelStore.Listener {

    private val nl = Locale("nl", "NL")
    private val handler = Handler(Looper.getMainLooper())
    private var tab = 0

    private lateinit var ambient: AmbientView
    private lateinit var pages: Array<View>
    private lateinit var tabViews: Array<TextView>
    private lateinit var num: TextView
    private lateinit var word: TextView
    private lateinit var mode: TextView
    private lateinit var pause: TextView
    private lateinit var startBtn: TextView
    private lateinit var date: TextView
    private lateinit var minsNow: TextView
    private lateinit var barsNow: DayBarsView
    private lateinit var barsDay: DayBarsView
    private lateinit var daySub: TextView
    private lateinit var statMins: TextView
    private lateinit var statMax: TextView
    private lateinit var statAvg: TextView
    private lateinit var alertList: LinearLayout
    private lateinit var weekList: LinearLayout
    private lateinit var stopBtn: TextView
    private lateinit var batteryV: TextView
    private lateinit var fromBtn: TextView
    private lateinit var toBtn: TextView

    // Dagknoppen staan in de volgorde ma t/m zo; dit zijn de bijbehorende Calendar.DAY_OF_WEEK-waarden.
    private val dayValues = intArrayOf(
        Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY,
        Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY
    )
    private val dayIds = intArrayOf(R.id.d0, R.id.d1, R.id.d2, R.id.d3, R.id.d4, R.id.d5, R.id.d6)

    private val refresher = object : Runnable {
        override fun run() {
            refreshStats()
            refreshMode()
            handler.postDelayed(this, 2000)
        }
    }

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true || hasMic()) {
            MonitorService.start(this)
        } else {
            word.setText(R.string.need_mic)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        setContentView(R.layout.activity_main)
        StatsStore.init(this)

        val content = findViewById<View>(R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        ambient = findViewById(R.id.ambient)
        pages = arrayOf(findViewById(R.id.pageNow), findViewById(R.id.pageDay), findViewById(R.id.pageSet))
        tabViews = arrayOf(findViewById(R.id.tabNow), findViewById(R.id.tabDay), findViewById(R.id.tabSet))
        num = findViewById(R.id.num)
        word = findViewById(R.id.word)
        mode = findViewById(R.id.mode)
        pause = findViewById(R.id.pause)
        startBtn = findViewById(R.id.startBtn)
        date = findViewById(R.id.date)
        minsNow = findViewById(R.id.minsNow)
        barsNow = findViewById(R.id.barsNow)
        barsDay = findViewById(R.id.barsDay)
        daySub = findViewById(R.id.daySub)
        statMins = findViewById(R.id.statMins)
        statMax = findViewById(R.id.statMax)
        statAvg = findViewById(R.id.statAvg)
        alertList = findViewById(R.id.alertList)
        weekList = findViewById(R.id.weekList)
        stopBtn = findViewById(R.id.stopBtn)
        batteryV = findViewById(R.id.batteryV)
        fromBtn = findViewById(R.id.fromBtn)
        toBtn = findViewById(R.id.toBtn)

        tabViews.forEachIndexed { i, t -> t.setOnClickListener { showTab(i) } }
        showTab(savedInstanceState?.getInt("tab") ?: 0, animate = false)

        // middelpunt van de kringen = midden van het getal
        num.viewTreeObserver.addOnGlobalLayoutListener {
            val a = IntArray(2); val n = IntArray(2)
            ambient.getLocationInWindow(a); num.getLocationInWindow(n)
            ambient.rippleY = (n[1] - a[1]) + num.height / 2f
        }

        pause.setOnClickListener {
            Prefs.setPausedUntil(this, if (Prefs.isPaused(this)) 0L else System.currentTimeMillis() + MonitorService.PAUSE_MS)
            refreshMode()
        }
        startBtn.setOnClickListener { startMonitoring() }
        stopBtn.setOnClickListener { if (LevelStore.running) MonitorService.stop(this) else startMonitoring() }

        setupSettings()
        findViewById<TextView>(R.id.version).text = "DecibelWacht ${packageManager.getPackageInfo(packageName, 0).versionName}"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    override fun onStart() {
        super.onStart()
        LevelStore.add(this)
        ambient.animating = true
        handler.post(refresher)
        refreshBattery()
        onLevel(LevelStore.current, LevelStore.running)
    }

    override fun onStop() {
        LevelStore.remove(this)
        ambient.animating = false
        handler.removeCallbacks(refresher)
        super.onStop()
    }

    // ------------------------------------------------------------ tabbladen

    private fun showTab(i: Int, animate: Boolean = true) {
        tab = i
        pages.forEachIndexed { k, p ->
            if (k == i) {
                p.visibility = View.VISIBLE
                if (animate) {
                    p.alpha = 0f; p.translationY = 24f
                    p.animate().alpha(1f).translationY(0f).setDuration(260).start()
                }
            } else {
                p.visibility = View.GONE
            }
        }
        tabViews.forEachIndexed { k, t ->
            val c = ContextCompat.getColor(this, if (k == i) R.color.white else R.color.ink_faint)
            t.setTextColor(c)
            t.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(c)
        }
        ambient.nowScreen = i == 0
        if (i != 0) refreshStats()
    }

    // ------------------------------------------------------------ bewaking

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

    private fun fmt(minutes: Int) = String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60)
    private fun clock(ms: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))

    /** Wat er nu gebeurt, afgeleid uit de instellingen zodat een wijziging direct zichtbaar is. */
    private enum class State { OFF, PAUSED, OUTSIDE, ON }

    private fun state(): State = when {
        !LevelStore.running -> State.OFF
        Prefs.isPaused(this) -> State.PAUSED
        !Prefs.inSchedule(this) -> State.OUTSIDE
        else -> State.ON
    }

    private fun refreshMode() {
        val s = state()
        val interval = Prefs.intervalMinutes(this)
        mode.text = when (s) {
            State.OFF -> "Bewaking staat uit"
            State.PAUSED -> "Gepauzeerd tot ${clock(Prefs.pausedUntil(this))}"
            State.OUTSIDE -> "Buiten schema · ${fmt(Prefs.startMinutes(this))}–${fmt(Prefs.endMinutes(this))}"
            State.ON -> if (interval == 0) "Luistert continu" else "Luistert elke $interval min"
        }
        pause.visibility = if (s == State.ON || s == State.PAUSED) View.VISIBLE else View.GONE
        pause.text = if (s == State.PAUSED) "Hervat" else getString(R.string.pause_hour)
        startBtn.visibility = if (s == State.OFF) View.VISIBLE else View.GONE
        stopBtn.text = if (LevelStore.running) "Bewaking stoppen" else "Bewaking starten"
        date.text = SimpleDateFormat("EEEE d MMMM", nl).format(Date()).replaceFirstChar { it.uppercase() }
        ambient.active = s == State.ON
        ambient.threshold = Prefs.threshold(this)
        if (s != State.ON) {
            num.text = "--"
            word.setTextColor(ContextCompat.getColor(this, R.color.ink))
            word.text = when (s) {
                State.OFF -> "Bewaking staat uit"
                State.PAUSED -> "Even pauze"
                else -> "Nu niet aan het meten"
            }
        }
    }

    override fun onLevel(db: Float, running: Boolean) {
        refreshMode()
        if (state() != State.ON) return
        ambient.level = db
        num.text = db.toInt().toString()
        val th = Prefs.threshold(this)
        val loud = db >= th
        word.text = when {
            loud -> "Te hard voor je oren"
            db >= th - 10 -> "Wordt aan de luide kant"
            db < 45 -> "Lekker stil"
            else -> "Prima voor je oren"
        }
        word.setTextColor(if (loud) 0xFFFFB199.toInt() else ContextCompat.getColor(this, R.color.ink))
    }

    // ------------------------------------------------------------ vandaag

    private fun refreshStats() {
        val d = StatsStore.today()
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val perHour = d.loudMinutesPerHour()
        barsNow.setData(perHour, hour)
        barsDay.setData(perHour, hour)
        minsNow.text = "${d.loudMinutesTotal} min"
        statMins.text = d.loudMinutesTotal.toString()
        statMax.text = if (d.count == 0L) "--" else d.max.toInt().toString()
        statAvg.text = if (d.count == 0L) "--" else d.average.toString()
        val today = SimpleDateFormat("EEEE d MMMM", nl).format(Date()).replaceFirstChar { it.uppercase() }
        daySub.text = if (d.first == 0L) "$today · nog niet gemeten" else "$today · sinds ${clock(d.first)}"

        if (tab != 1) return
        alertList.removeAllViews()
        if (d.alerts.isEmpty()) {
            alertList.addView(row("Vandaag nog geen meldingen", null, dot = false))
        } else {
            d.alerts.take(30).forEach {
                val mins = maxOf(1, Math.round(it.seconds / 60f))
                alertList.addView(row("${clock(it.time)} · $mins min", "${it.db} dB", dot = true))
            }
        }
        weekList.removeAllViews()
        StatsStore.lastDays().forEach { (name, mins) ->
            weekList.addView(row(name, if (mins == null) "geen gegevens" else "$mins min", dot = false, dimValue = true))
        }
    }

    private fun row(label: String, value: String?, dot: Boolean, dimValue: Boolean = false): View {
        val dp = resources.displayMetrics.density
        val bold = ResourcesCompat.getFont(this, R.font.manrope_bold)
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (11 * dp).toInt(), 0, (11 * dp).toInt())
            if (dot) addView(View(this@MainActivity).apply {
                setBackgroundResource(R.drawable.dot_alert)
                layoutParams = LinearLayout.LayoutParams((8 * dp).toInt(), (8 * dp).toInt()).apply { marginEnd = (10 * dp).toInt() }
            })
            addView(TextView(this@MainActivity).apply {
                text = label
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (value != null) addView(TextView(this@MainActivity).apply {
                text = value
                textSize = if (dimValue) 13f else 14f
                typeface = if (dimValue) null else bold
                setTextColor(ContextCompat.getColor(this@MainActivity, if (dimValue) R.color.ink_dim else R.color.ink))
            })
        }
    }

    // ------------------------------------------------------------ instellingen

    private fun setupSettings() {
        val thV = findViewById<TextView>(R.id.thV)
        findViewById<Slider>(R.id.thSlider).apply {
            value = Prefs.threshold(this@MainActivity).toFloat()
            thV.text = "${value.toInt()} dB"
            addOnChangeListener { _, v, _ -> Prefs.setThreshold(this@MainActivity, v.toInt()); thV.text = "${v.toInt()} dB" }
        }
        findViewById<MaterialSwitch>(R.id.vibSwitch).apply {
            isChecked = Prefs.vibrate(this@MainActivity)
            setOnCheckedChangeListener { _, on -> Prefs.setVibrate(this@MainActivity, on) }
        }
        findViewById<MaterialSwitch>(R.id.watchSwitch).apply {
            isChecked = Prefs.watch(this@MainActivity)
            setOnCheckedChangeListener { _, on -> Prefs.setWatch(this@MainActivity, on) }
        }

        val intV = findViewById<TextView>(R.id.intV)
        fun intText(m: Int) = if (m == 0) "Continu" else "Elke $m min"
        findViewById<Slider>(R.id.intSlider).apply {
            value = Prefs.intervalMinutes(this@MainActivity).toFloat()
            intV.text = intText(value.toInt())
            addOnChangeListener { _, v, _ ->
                Prefs.setIntervalMinutes(this@MainActivity, v.toInt()); intV.text = intText(v.toInt()); refreshMode()
            }
        }
        val calV = findViewById<TextView>(R.id.calV)
        findViewById<Slider>(R.id.calSlider).apply {
            value = Prefs.calibration(this@MainActivity).toFloat()
            calV.text = "+${value.toInt()} dB"
            addOnChangeListener { _, v, _ -> Prefs.setCalibration(this@MainActivity, v.toInt()); calV.text = "+${v.toInt()} dB" }
        }

        val schBox = findViewById<View>(R.id.schBox)
        findViewById<MaterialSwitch>(R.id.schSwitch).apply {
            isChecked = Prefs.scheduleEnabled(this@MainActivity)
            schBox.visibility = if (isChecked) View.VISIBLE else View.GONE
            setOnCheckedChangeListener { _, on ->
                Prefs.setScheduleEnabled(this@MainActivity, on)
                schBox.visibility = if (on) View.VISIBLE else View.GONE
                refreshMode()
            }
        }
        val days = Prefs.days(this)
        dayIds.forEachIndexed { i, id ->
            findViewById<CheckBox>(id).apply {
                isChecked = (days and (1 shl dayValues[i])) != 0
                setOnCheckedChangeListener { _, _ -> saveDays(); refreshMode() }
            }
        }
        fromBtn.setOnClickListener {
            pickTime(Prefs.startMinutes(this)) { Prefs.setStartMinutes(this, it); applyTimes(); refreshMode() }
        }
        toBtn.setOnClickListener {
            pickTime(Prefs.endMinutes(this)) { Prefs.setEndMinutes(this, it); applyTimes(); refreshMode() }
        }
        applyTimes()

        findViewById<View>(R.id.batteryRow).setOnClickListener { openBatterySettings() }
    }

    private fun saveDays() {
        var mask = 0
        dayIds.forEachIndexed { i, id ->
            if (findViewById<CheckBox>(id).isChecked) mask = mask or (1 shl dayValues[i])
        }
        Prefs.setDays(this, mask)
    }

    private fun applyTimes() {
        fromBtn.text = "Van  ${fmt(Prefs.startMinutes(this))}"
        toBtn.text = "Tot  ${fmt(Prefs.endMinutes(this))}"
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

    private fun batteryUnrestricted(): Boolean =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun refreshBattery() {
        batteryV.text = if (batteryUnrestricted()) "Niet beperkt" else "Beperkt"
        batteryV.setTextColor(if (batteryUnrestricted()) 0xFF7FE3CF.toInt() else 0xFFFFB199.toInt())
    }

    @SuppressLint("BatteryLife")
    private fun openBatterySettings() {
        val intent = if (!batteryUnrestricted()) {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        }
        try { startActivity(intent) } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }
}
