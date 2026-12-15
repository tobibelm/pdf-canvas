package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RectF
import android.view.SurfaceView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer

/**
 * Front-Buffer-Ebene für den Strich, der gerade gezeichnet wird (docs/05-STIFT-LATENZ.md §3.1).
 *
 * Die Segmente werden direkt in den sichtbaren Puffer gemalt, ohne auf den nächsten
 * Compositor-Durchlauf zu warten (spart ~1 Frame). Der fertige Strich landet danach ganz
 * normal im DocumentView, dann wird diese Ebene geleert.
 *
 * Dazu kommt die Vorhersage: ein kurzes Stück voraus, das beim nächsten echten Punkt
 * wieder weggewischt wird (nur dieses kleine Rechteck, damit nichts flackert).
 */
class InkOverlay(context: Context) : SurfaceView(context) {

    /** Ein Auftrag an den Front-Buffer. Koordinaten in Bildschirm-Pixeln dieses Views. */
    class Op(
        val segs: FloatArray, val segCount: Int,       // x0 y0 x1 y1 w
        val redraw: FloatArray?, val redrawCount: Int,  // Segmente, die im Lösch-Rechteck neu gemalt werden
        val pred: FloatArray?,                           // x0 y0 x1 y1 w (Vorhersage) oder null
        val clear: RectF?,                               // Rechteck der letzten Vorhersage
        val clip: RectF,
        val color: Int,
        /** Ganzer laufender Strich: Ebene vorher leeren (geht auch, wenn das Gerät keinen echten Front-Buffer hat). */
        val full: Boolean = false,
    )

    private var renderer: CanvasFrontBufferedRenderer<Op>? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    /** Bereich, in den nie gezeichnet wird (Werkzeugleiste). */
    val exclude = RectF()
    var available = false
        private set

    init {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        isClickable = false
        isFocusable = false
    }

    // Fertige Striche wandern per commit() in die Mehrfach-Puffer-Ebene und bleiben dort sichtbar,
    // bis der DocumentView sie nachweislich selbst gezeigt hat (Frame-Commit) – erst dann verschwinden sie hier.
    // So blitzt nichts weg, auch wenn das Neuzeichnen der Seite länger dauert oder schnell weitergeschrieben wird.
    private val strokeOps = ArrayList<Op>()
    private val waiting = ArrayList<List<Op>>()
    @Volatile private var multiSnapshot: List<Op> = emptyList()

    private val callback = object : CanvasFrontBufferedRenderer.Callback<Op> {
        override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: Op) {
            canvas.save()
            canvas.clipRect(param.clip)
            if (!exclude.isEmpty) canvas.clipOutRect(exclude)
            paint.color = param.color
            if (param.full) canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            else param.clear?.let { c ->
                canvas.save()
                canvas.clipRect(c)
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                param.redraw?.let { draw(canvas, it, param.redrawCount) }
                canvas.restore()
            }
            draw(canvas, param.segs, param.segCount)
            param.pred?.let { draw(canvas, it, 1) }
            canvas.restore()
        }

        override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<Op>) {
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            // alle fertigen, vom DocumentView noch nicht gezeigten Striche (ohne Vorhersage)
            for (op in multiSnapshot) {
                canvas.save()
                canvas.clipRect(op.clip)
                if (!exclude.isEmpty) canvas.clipOutRect(exclude)
                paint.color = op.color
                draw(canvas, op.segs, op.segCount)
                canvas.restore()
            }
        }
    }

    // nur vom Render-Thread des Front-Buffers benutzt
    private var lineBuf = FloatArray(256)

    /** Segmente zeichnen; gleiche Breite (auf 1/8 px gerundet – nicht sichtbar) mit einem drawLines statt vieler drawLine. */
    private fun draw(c: Canvas, s: FloatArray, n: Int) {
        var buf = lineBuf
        var k = 0
        var bw = -1f
        for (i in 0 until n) {
            val o = i * 5
            val w = Math.round(s[o + 4] * 8f) / 8f
            if (w != bw) {
                if (k > 0) { paint.strokeWidth = bw; c.drawLines(buf, 0, k, paint); k = 0 }
                bw = w
            }
            if (k + 4 > buf.size) { buf = buf.copyOf(buf.size * 2); lineBuf = buf }
            buf[k] = s[o]; buf[k + 1] = s[o + 1]; buf[k + 2] = s[o + 2]; buf[k + 3] = s[o + 3]; k += 4
        }
        if (k > 0) { paint.strokeWidth = bw; c.drawLines(buf, 0, k, paint) }
    }

    /** Front-Buffer nur anlegen, wenn er gebraucht wird (Stift „Direkt“); bei „Normal“ bleibt diese Ebene leer. */
    var wanted = false
        set(v) {
            if (field == v) return
            field = v
            if (!isAttachedToWindow) return
            if (v) create() else { renderer?.release(true); renderer = null; available = false; strokeOps.clear(); waiting.clear(); multiSnapshot = emptyList() }
        }

    private fun create() {
        if (renderer == null) available = runCatching { renderer = CanvasFrontBufferedRenderer(this, callback) }.isSuccess
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (wanted) create()
    }

    override fun onDetachedFromWindow() {
        renderer?.release(true)
        renderer = null
        available = false
        strokeOps.clear(); waiting.clear(); multiSnapshot = emptyList()
        super.onDetachedFromWindow()
    }

    fun render(op: Op) {
        // ganzer Strich: nur der letzte Stand zählt (ohne Vorhersage) – sonst würde er beim Übernehmen mehrfach gemalt
        if (op.full) { strokeOps.clear(); strokeOps.add(Op(op.segs, op.segCount, null, 0, null, null, op.clip, op.color, true)) }
        else strokeOps.add(op)
        renderer?.renderFrontBufferedLayer(op)
    }

    /** Neuer Strich beginnt. */
    fun beginStroke() { strokeOps.clear() }

    /** Strich fertig: aus dem Front-Buffer in die bleibende Ebene übernehmen. */
    fun endStroke() {
        if (strokeOps.isEmpty()) return
        // kein Front-Buffer: nichts hängt im Grafiksystem, das der DocumentView übernehmen müsste
        if (renderer == null || !available) { strokeOps.clear(); waiting.clear(); multiSnapshot = emptyList(); return }
        waiting.add(ArrayList(strokeOps)); strokeOps.clear()
        multiSnapshot = waiting.flatten()
        runCatching { renderer?.commit() }
    }

    /** Laufenden Strich verwerfen (gerade ziehen, Form erkannt, abgebrochen) – fertige bleiben. */
    fun cancelStroke() {
        strokeOps.clear()
        runCatching { renderer?.cancel() }
    }

    /** Fertige Striche, die der DocumentView noch zeigen muss (Momentaufnahme). */
    fun waitingNow(): List<List<Op>> = if (waiting.isEmpty()) emptyList() else ArrayList(waiting)

    /** Der DocumentView hat diese Striche selbst auf dem Schirm – hier wegnehmen. */
    fun markShown(shown: List<List<Op>>) {
        if (shown.isEmpty() || waiting.isEmpty()) return
        val before = waiting.size
        waiting.removeAll { w -> shown.any { it === w } }
        if (waiting.size == before) return
        multiSnapshot = waiting.flatten()
        runCatching { renderer?.renderMultiBufferedLayer(listOf(EMPTY)) }
    }

    /** Alles leeren (Seite gewechselt, gezoomt …). */
    fun clearNow() {
        strokeOps.clear(); waiting.clear(); multiSnapshot = emptyList()
        runCatching { renderer?.clear() }
    }

    private companion object {
        val EMPTY = Op(FloatArray(0), 0, null, 0, null, null, RectF(), 0)
    }
}
