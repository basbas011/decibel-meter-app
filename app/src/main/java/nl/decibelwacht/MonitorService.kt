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
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Foreground-service die op de achtergrond de microfoon afluistert, het geluidsniveau
 * in dB schat en een melding geeft als het te lang te hard is.
 */
class MonitorService : Service() {

    @Volatile private var running = false
    private var worker: Thread? = null
    private var lastAlertAt = 0L
    private var lastStatusUpdateAt = 0L
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_STICKY

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return START_NOT_STICKY
        }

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
        try { wakeLock?.takeIf { it.isHeld }?.release() } catch (_: Exception) {}
        LevelStore.setRunning(false)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- meten

    /** Beslist steeds: meten, wachten tot de volgende meting, of wachten tot het schema weer aan is. */
    private fun mainLoop() {
        while (running) {
            if (!Prefs.inSchedule(this)) {
                LevelStore.setPhase(LevelStore.Phase.OUTSIDE)
                updateStatus(getString(R.string.status_outside))
                waitWhile(30_000L) { !Prefs.inSchedule(this) }
                continue
            }
            val interval = Prefs.intervalMinutes(this)
            if (interval == 0) {
                if (!listen(null)) return
            } else {
                if (!listen(MEASURE_MS)) return
                if (!running || !Prefs.inSchedule(this)) continue
                LevelStore.setPhase(LevelStore.Phase.WAITING)
                updateStatus(getString(R.string.status_waiting, interval))
                waitWhile(interval * 60_000L) {
                    Prefs.inSchedule(this) && Prefs.intervalMinutes(this) == interval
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
        val sampleRate = 16000 // genoeg voor een geluidsniveau en zuiniger dan 44,1 kHz
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) { stopSelf(); return false }
        val recorder = createRecorder(sampleRate, max(minBuf, 4096))
        if (recorder == null) { stopSelf(); return false }

        LevelStore.setPhase(LevelStore.Phase.LISTENING)
        val chunk = ShortArray(1024)            // ~64 ms
        val chunksPerWindow = 4                 // ~256 ms per meetvenster
        var windowEnergy = 0.0
        var windowSamples = 0
        var windowChunks = 0
        var loudWindows = 0                     // opeenvolgende vensters boven de drempel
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
                if (windowChunks < chunksPerWindow) continue

                val rms = sqrt(windowEnergy / windowSamples)
                windowEnergy = 0.0; windowSamples = 0; windowChunks = 0

                val dbfs = 20.0 * log10(max(rms, 1.0) / 32768.0)
                val db = (dbfs + Prefs.calibration(this)).toFloat().coerceIn(0f, 130f)
                LevelStore.publish(db)

                val threshold = Prefs.threshold(this)
                loudWindows = if (db >= threshold) loudWindows + 1 else 0
                val now = System.currentTimeMillis()

                // Pas melden als het ~1 seconde aanhoudt (voorkomt meldingen bij één klap)
                // en maximaal één melding per 30 seconden.
                if (loudWindows >= ALERT_AFTER_WINDOWS && now - lastAlertAt > ALERT_COOLDOWN_MS) {
                    lastAlertAt = now
                    sendAlert(db.toInt(), threshold)
                }
                if (now - lastStatusUpdateAt > 2000) {
                    lastStatusUpdateAt = now
                    updateStatus("${db.toInt()} dB")
                }

                if (!Prefs.inSchedule(this)) break
                if (durationMs == null && Prefs.intervalMinutes(this) != 0) break
                if (durationMs != null && SystemClock.elapsedRealtime() - startedAt >= durationMs) break
            }
        } catch (_: Exception) {
            // service wordt afgesloten
        } finally {
            try { recorder.stop() } catch (_: Exception) {}
            recorder.release()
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

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_STATUS, getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW)
        )
        val alert = NotificationChannel(CH_ALERT, getString(R.string.channel_alert), NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
            vibrationPattern = VIBRATION
        }
        nm.createNotificationChannel(alert)
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun statusNotification(text: String): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MonitorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CH_STATUS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setLocalOnly(true) // niet doorsturen naar het horloge, alleen de waarschuwing
            .addAction(0, getString(R.string.stop), stop)
            .build()
    }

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
            .setVibrate(VIBRATION)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(ID_ALERT, n)
        vibrate()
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
        private const val CH_STATUS = "status"
        private const val CH_ALERT = "alert"
        private const val ID_STATUS = 1
        private const val ID_ALERT = 2
        private const val ALERT_AFTER_WINDOWS = 4          // ~1 seconde
        private const val ALERT_COOLDOWN_MS = 30_000L
        private const val MEASURE_MS = 10_000L             // meetduur per keer bij een interval
        private val VIBRATION = longArrayOf(0, 500, 200, 500, 200, 900)

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MonitorService::class.java))
        }
    }
}
