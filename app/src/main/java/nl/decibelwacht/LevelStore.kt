package nl.decibelwacht

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/** Deelt de laatste metingen tussen de service en het scherm. Alleen de main-thread leest de historie. */
object LevelStore {
    interface Listener {
        fun onLevel(db: Float, running: Boolean)
    }

    private const val MAX_POINTS = 240 // ~1 minuut bij 4 metingen per seconde
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()

    val history = ArrayDeque<Float>()
    var running = false
        private set
    var current = 0f
        private set

    fun add(l: Listener) { listeners.add(l) }
    fun remove(l: Listener) { listeners.remove(l) }

    fun publish(db: Float) {
        main.post {
            current = db
            history.addLast(db)
            while (history.size > MAX_POINTS) history.removeFirst()
            listeners.forEach { it.onLevel(db, running) }
        }
    }

    fun setRunning(value: Boolean) {
        main.post {
            running = value
            if (!value) current = 0f
            listeners.forEach { it.onLevel(current, running) }
        }
    }
}
