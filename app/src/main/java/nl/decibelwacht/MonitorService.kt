package nl.decibelwacht

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Foreground-service die op de achtergrond de microfoon afluistert, het geluidsniveau
 * in dB schat, de dag bijhoudt en een melding geeft als het te lang te hard is.
 */
class MonitorService : Service() {

    @Volatile private var running = false
    private var worker: Thread? = null
    private var lastAlertAt = 0L
    private var lastStatusUpdateAt = 0L
    private var lastSaveAt = 0L
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                Prefs.setPausedUntil(this, System.currentTimeMillis() + PAUSE_MS)
                getSystemService(NotificationManager::class.java).cancel(ID_ALERT)
                if (!running) { stopSelf(); return START_NOT_STICKY }
                return START_STICKY
            }
        }
        if (running) return START_STICKY

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return START_NOT_STICKY
        }

        StatsStore.init(this)
        createChannels()
        try {
            val notification = statusNotification(getString(R.string.status_listening))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(ID_STATUS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(ID_STATUS, notification)
            }
        } catch (e: Exception) {
            // Bijvoorbeeld als Android het starten vanuit de achtergrond blokkeert.
            stopSelf()
            return START_NOT_STICKY
        }

        running = true
        LevelStore.setRunning(true)
        // Houdt de processor wakker zodat metingen op het ingestelde interval ook bij uitgeschakeld scherm doorgaan.
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "decibelwacht:monitor")
            .apply { setReferenceCounted(false); acquire() }
        worker = Thread(::mainLoop, "decibel-listener").also { it.start() }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        worker?.interrupt()
        StatsStore.endAlert()
        StatsStore.save()
        try { wakeLock?.takeIf { it.isHeld }?.release() } catch (_: Exception) {}
        LevelStore.setRunning(false)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- meten

    private fun canListen() = Prefs.inSchedule(this) && !Prefs.isPaused(this)

    /** Beslist steeds: meten, wachten tot de volgende meting, gepauzeerd, of buiten het schema. */
    private fun mainLoop() {
        while (running) {
            if (Prefs.isPaused(this)) {
                LevelStore.setPhase(LevelStore.Phase.PAUSED)
                updateStatus(getString(R.string.status_paused, clock(Prefs.pausedUntil(this))))
                waitWhile(60 * 60_000L) { Prefs.isPaused(this) }
                continue
            }
            if (!Prefs.inSchedule(this)) {
                LevelStore.setPhase(LevelStore.Phase.OUTSIDE)
                updateStatus(getString(R.string.status_outside))
                waitWhile(30_000L) { !Prefs.inSchedule(this) && !Prefs.isPaused(this) }
                continue
            }
            val interval = Prefs.intervalMinutes(this)
            if (interval == 0) {
                if (!listen(null)) return
            } else {
                if (!listen(MEASURE_MS)) return
                if (!running || !canListen()) continue
                LevelStore.setPhase(LevelStore.Phase.WAITING)
                updateStatus(getString(R.string.status_waiting, interval))
                waitWhile(interval * 60_000L) {
                    canListen() && Prefs.intervalMinutes(this) == interval
                }
            }
        }
    }

    private fun waitWhile(ms: Long, keepWaiting: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (running && SystemClock.elapsedRealtime() < end && keepWaiting()) {
            try { Thread.sleep(1000) } catch (_: InterruptedException) { return }
        }
    }

    /**
     * Luistert [durationMs] lang, of doorlopend als die null is.
     * Geeft false terug als de microfoon niet te gebruiken is (dan stopt de service).
     */
    private fun listen(durationMs: Long?): Boolean {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) { stopSelf(); return false }
        val recorder = createRecorder(SAMPLE_RATE, max(minBuf, 4096))
        if (recorder == null) { stopSelf(); return false }

        LevelStore.setPhase(LevelStore.Phase.LISTENING)
        val chunk = ShortArray(CHUNK)
        var windowEnergy = 0.0
        var windowSamples = 0
        var windowChunks = 0
        var loudWindows = 0                     // opeenvolgende vensters boven de drempel
        var inEpisode = false                   // loopt er een melding?
        val startedAt = SystemClock.elapsedRealtime()

        try {
            recorder.startRecording()
            while (running) {
                val n = recorder.read(chunk, 0, chunk.size)
                if (n <= 0) continue
                for (i in 0 until n) {
                    val v = chunk[i].toDouble()
                    windowEnergy += v * v
                }
                windowSamples += n
                windowChunks++
                if (windowChunks < CHUNKS_PER_WINDOW) continue

                val rms = sqrt(windowEnergy / windowSamples)
                windowEnergy = 0.0; windowSamples = 0; windowChunks = 0

                val dbfs = 20.0 * log10(max(rms, 1.0) / 32768.0)
                val db = (dbfs + Prefs.calibration(this)).toFloat().coerceIn(0f, 130f)
                LevelStore.publish(db)

                val threshold = Prefs.threshold(this)
                val loud = db >= threshold
                StatsStore.addSample(db, WINDOW_SEC, loud)
                loudWindows = if (loud) loudWindows + 1 else 0
                if (loudWindows == 0 && inEpisode) { inEpisode = false; StatsStore.endAlert() }
                if (inEpisode) StatsStore.extendAlert(db, WINDOW_SEC)

                val now = System.currentTimeMillis()
                // Pas melden als het ~1 seconde aanhoudt (voorkomt meldingen bij één klap)
                // en maximaal één melding per 30 seconden.
                if (loudWindows >= ALERT_AFTER_WINDOWS && now - lastAlertAt > ALERT_COOLDOWN_MS) {
                    lastAlertAt = now
                    if (!inEpisode) {
                        inEpisode = true
                        StatsStore.startAlert(db)
                        StatsStore.extendAlert(db, WINDOW_SEC * ALERT_AFTER_WINDOWS)
                    }
                    sendAlert(db.toInt(), threshold)
                }
                if (now - lastStatusUpdateAt > 2000) {
                    lastStatusUpdateAt = now
                    updateStatus("${db.toInt()} dB")
                }
                if (now - lastSaveAt > 30_000) {
                    lastSaveAt = now
                    StatsStore.save()
                }

                if (!canListen()) break
                if (durationMs == null && Prefs.intervalMinutes(this) != 0) break
                if (durationMs != null && SystemClock.elapsedRealtime() - startedAt >= durationMs) break
            }
        } catch (_: Exception) {
            // service wordt afgesloten
        } finally {
            try { recorder.stop() } catch (_: Exception) {}
            recorder.release()
            if (inEpisode) StatsStore.endAlert()
            StatsStore.save()
        }
        return true
    }

    private fun createRecorder(sampleRate: Int, bufSize: Int): AudioRecord? {
        // UNPROCESSED geeft de meest eerlijke meting; niet elk toestel ondersteunt het.
        val sources = intArrayOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.MIC)
        for (src in sources) {
            try {
                @Suppress("MissingPermission")
                val r = AudioRecord(
                    src, sampleRate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, bufSize
                )
                if (r.state == AudioRecord.STATE_INITIALIZED) return r
                r.release()
            } catch (_: Exception) {
            }
        }
        return null
    }

    // ------------------------------------------------------------ meldingen

    private fun clock(ms: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_STATUS, getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW)
        )
        // Trillen doet de app zelf, zodat het met de instelling aan en uit kan.
        val alert = NotificationChannel(CH_ALERT, getString(R.string.channel_alert), NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(false)
        }
        nm.createNotificationChannel(alert)
        nm.deleteNotificationChannel("alert") // kanaal van de eerste versie
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun serviceIntent(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, MonitorService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE
    )

    private fun statusNotification(text: String): Notification =
        NotificationCompat.Builder(this, CH_STATUS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setLocalOnly(true) // niet doorsturen naar het horloge, alleen de waarschuwing
            .addAction(0, getString(R.string.pause_hour), serviceIntent(ACTION_PAUSE, 2))
            .addAction(0, getString(R.string.stop), serviceIntent(ACTION_STOP, 1))
            .build()

    private fun updateStatus(text: String) {
        getSystemService(NotificationManager::class.java).notify(ID_STATUS, statusNotification(text))
    }

    private fun sendAlert(db: Int, threshold: Int) {
        val n = NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.alert_title))
            .setContentText(getString(R.string.alert_text, db, threshold))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setLocalOnly(!Prefs.watch(this))
            .addAction(0, getString(R.string.pause_hour), serviceIntent(ACTION_PAUSE, 3))
            .build()
        getSystemService(NotificationManager::class.java).notify(ID_ALERT, n)
        if (Prefs.vibrate(this)) vibrate()
    }

    private fun vibrate() {
        try {
            val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(VibrationEffect.createWaveform(VIBRATION, -1))
        } catch (_: Exception) {
        }
    }

    companion object {
        const val ACTION_STOP = "nl.decibelwacht.STOP"
        const val ACTION_PAUSE = "nl.decibelwacht.PAUSE"
        const val PAUSE_MS = 60 * 60_000L
        private const val CH_STATUS = "status"
        private const val CH_ALERT = "alert_v2"
        private const val ID_STATUS = 1
        private const val ID_ALERT = 2
        private const val SAMPLE_RATE = 16000                 // genoeg voor een geluidsniveau, zuiniger dan 44,1 kHz
        private const val CHUNK = 1024                        // ~64 ms
        private const val CHUNKS_PER_WINDOW = 4               // ~256 ms per meetvenster
        private const val WINDOW_SEC = 0.256f                 // CHUNK * CHUNKS_PER_WINDOW / SAMPLE_RATE
        private const val ALERT_AFTER_WINDOWS = 4             // ~1 seconde
        private const val ALERT_COOLDOWN_MS = 30_000L
        private const val MEASURE_MS = 10_000L                // meetduur per keer bij een interval
        private val VIBRATION = longArrayOf(0, 500, 200, 500, 200, 900)

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MonitorService::class.java))
        }
    }
}
