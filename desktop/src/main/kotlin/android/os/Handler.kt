package android.os

import javax.swing.SwingUtilities
import javax.swing.Timer

/** Handler auf dem Swing-Thread (dort läuft am PC die Oberfläche, wie auf Android der Haupt-Thread). */
class Handler(@Suppress("UNUSED_PARAMETER") looper: Looper? = null) {
    private val timers = HashMap<Runnable, MutableList<Timer>>()

    fun post(r: Runnable): Boolean { SwingUtilities.invokeLater(r); return true }

    @Synchronized fun postDelayed(r: Runnable, ms: Long): Boolean {
        lateinit var t: Timer
        t = Timer(ms.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()) { synchronized(this) { timers[r]?.remove(t) }; r.run() }
        t.isRepeats = false
        timers.getOrPut(r) { ArrayList() }.add(t)
        t.start()
        return true
    }

    @Synchronized fun removeCallbacks(r: Runnable) { timers.remove(r)?.forEach { it.stop() } }
}

class Looper private constructor() {
    companion object {
        private val main = Looper()
        fun getMainLooper() = main
    }
}
