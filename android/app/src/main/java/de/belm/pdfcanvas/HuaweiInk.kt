package de.belm.pdfcanvas

import android.view.MotionEvent
import com.huawei.stylus.penengine.estimate.HwMotionEventInfo
import com.huawei.stylus.penengine.estimate.HwMotionEventQueue
import com.huawei.stylus.penengine.estimate.HwStrokeEstimate

/**
 * Huaweis Strich-Vorhersage („Pencil Engine“, com.huawei.stylus:penengine). Die eigentliche Rechnung steckt in
 * einer Systembibliothek (com.huawei.penkit.impl), die es nur auf Huawei-Tablets ab EMUI 11 / HarmonyOS 2 gibt.
 * Fehlt sie, ist [available] false und es bleibt bei der androidx-Vorhersage.
 */
object HuaweiInk {
    /** Erst true, wenn [warmUp] im Hintergrund fertig ist – das Laden der Systembibliothek darf nie den Bildschirm blockieren. */
    @Volatile var available = false
        private set
    private var started = false
    private var rate = 0f

    private var queue: HwMotionEventQueue? = null
    private val batch = ArrayList<HwMotionEventInfo>()
    private val out = ArrayList<HwMotionEventInfo>()

    /** Nur aufrufen, wenn die Vorhersage gebraucht wird (Stift „Mit Vorhersage“). */
    fun warmUp() {
        if (started) return
        started = true
        Thread {
            val ok = runCatching { HwStrokeEstimate.isFeatureEnable() }.getOrDefault(false)
            if (ok && rate > 0f) runCatching { HwStrokeEstimate.setRefreshRate(rate) }
            available = ok
        }.apply { isDaemon = true; name = "huawei-ink" }.start()
    }

    fun setRefreshRate(hz: Float) {
        rate = hz
        if (available) runCatching { HwStrokeEstimate.setRefreshRate(hz) }
    }

    /** Neuer Strich: alte Punkte vergessen. */
    fun reset() {
        if (!available) return
        runCatching { (queue ?: HwMotionEventQueue().also { queue = it }).clear() }
    }

    /** Echte Punkte des Stifts (inkl. Zwischen-Samples) übernehmen. */
    fun record(e: MotionEvent, pointer: Int) {
        if (!available) return
        val i = e.findPointerIndex(pointer).takeIf { it >= 0 } ?: return
        runCatching {
            val q = queue ?: HwMotionEventQueue().also { queue = it }
            batch.clear()
            for (h in 0 until e.historySize) batch.add(HwMotionEventInfo(e.getHistoricalX(i, h), e.getHistoricalY(i, h),
                e.getHistoricalPressure(i, h), e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, i, h), e.getHistoricalEventTime(h)))
            batch.add(HwMotionEventInfo(e.getX(i), e.getY(i), e.getPressure(i), e.getAxisValue(MotionEvent.AXIS_TILT, i), e.eventTime))
            lastTime = e.eventTime
            q.fill(batch)
        }
    }

    private var lastTime = 0L

    /**
     * Vorhergesagter Punkt in View-Koordinaten oder null. Huawei liefert mehrere Punkte bis weit voraus;
     * genommen wird der letzte höchstens [aheadMs] nach dem echten – weiter voraus liegt die Vorhersage oft daneben.
     */
    fun predict(aheadMs: Long = 17): FloatArray? {
        if (!available) return null
        val q = queue ?: return null
        return runCatching {
            out.clear()
            if (HwStrokeEstimate.getEstimateEvent(q.queue, out) != 0 || out.isEmpty()) return@runCatching null
            val p = out.lastOrNull { it.eventTime <= lastTime + aheadMs } ?: out.first()
            floatArrayOf(p.x, p.y)
        }.getOrNull()
    }
}
