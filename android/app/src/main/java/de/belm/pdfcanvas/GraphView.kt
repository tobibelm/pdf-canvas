package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Interaktiver Graph: ein Finger verschiebt, zwei zoomen, antippen zeigt den Punkt auf der nächsten Kurve, doppelt = einpassen. */
class GraphView(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    var fns: List<GraphFn> = emptyList()
    var math: GraphMath? = null
    var x0 = -10.0; var x1 = 10.0; var y0 = -6.0; var y1 = 6.0
    var showRoots = true; var showExtrema = true; var showInfl = false; var showCross = true
    private var points: List<GraphPoint> = emptyList()
    private var trace: GraphPoint? = null
    var onChanged: (() -> Unit)? = null

    private val grid = Paint().apply { strokeWidth = 1f }
    private val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.4f * d }
    private val curve = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f * d; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * d }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private fun sx(x: Double) = ((x - x0) / (x1 - x0) * width).toFloat()
    private fun sy(y: Double) = ((y1 - y) / (y1 - y0) * height).toFloat()
    private fun wx(px: Float) = x0 + px / width * (x1 - x0)
    private fun wy(py: Float) = y1 - py / height * (y1 - y0)

    fun recompute() {
        points = math?.points(fns, x0, x1, y1 - y0, showRoots, showExtrema, showInfl, showCross) ?: emptyList()
        invalidate()
    }

    /** Bereich so wählen, dass die Kurven gut zu sehen sind (y aus den Werten, Ausreißer/Polstellen abgeschnitten). */
    fun fit() {
        val m = math ?: return
        val ys = ArrayList<Double>()
        for (fn in fns) if (fn.text.isNotBlank()) for (i in 0..200) m.f(fn.text, x0 + i * (x1 - x0) / 200)?.let { ys.add(it) }
        if (ys.isEmpty()) { y0 = -6.0; y1 = 6.0 } else {
            ys.sort()
            var lo = ys[(ys.size * 0.03).toInt()]; var hi = ys[(ys.size * 0.97).toInt().coerceAtMost(ys.size - 1)]
            GraphMath.flatPad(lo, hi)?.let { lo -= it; hi += it }
            val pad = (hi - lo) * 0.15
            y0 = min(lo - pad, 0.0.takeIf { lo > 0 && lo < (hi - lo) } ?: lo - pad)
            y1 = max(hi + pad, 0.0.takeIf { hi < 0 && -hi < (hi - lo) } ?: hi + pad)
        }
        trace = null
        recompute(); onChanged?.invoke()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        c.drawColor(Ui.RAISED)
        grid.color = Ui.LINE
        val sxStep = GraphMath.niceStep(x1 - x0, 8); val syStep = GraphMath.niceStep(y1 - y0, 6)
        // (Schleifen brechen ab, wenn ein Schritt bei riesigen Werten nichts mehr ändert – z. B. 1e17 + x)
        var gx = ceil(x0 / sxStep) * sxStep
        while (gx <= x1) { val p = sx(gx); c.drawLine(p, 0f, p, h, grid); gx = (gx + sxStep).takeIf { it != gx } ?: break }
        var gy = ceil(y0 / syStep) * syStep
        while (gy <= y1) { val p = sy(gy); c.drawLine(0f, p, w, p, grid); gy = (gy + syStep).takeIf { it != gy } ?: break }
        // Achsen (am Rand, wenn 0 nicht sichtbar) mit Beschriftung
        axis.color = Ui.TEXT2
        val ax = sy(0.0).coerceIn(0f, h - 1); val ay = sx(0.0).coerceIn(0f, w - 1)
        c.drawLine(0f, ax, w, ax, axis); c.drawLine(ay, 0f, ay, h, axis)
        // belegte Stellen, um die sich die Beschriftung der Punkte herumlegt
        val taken = arrayListOf(RectF(0f, ax - d / 2, w, ax + d / 2), RectF(ay - d / 2, 0f, ay + d / 2, h))
        fun number(s: String, x: Float, y: Float, mid: Boolean) {
            // am Rand ganz im Bild lassen: ohne sein Minus wurde aus −10 eine 10
            val tw = text.measureText(s); val l = (if (mid) x - tw / 2 else x).coerceIn(0f, max(0f, w - tw))
            c.drawText(s, l, y, text)
            taken.add(RectF(l, y - 10 * d, l + tw, y + 2 * d))
        }
        text.color = Ui.MUTED
        gx = ceil(x0 / sxStep) * sxStep
        while (gx <= x1) { if (abs(gx) > sxStep / 2) number(GraphMath.short(gx, x1 - x0), sx(gx), (ax + 13 * d).coerceAtMost(h - 3 * d), true); gx = (gx + sxStep).takeIf { it != gx } ?: break }
        gy = ceil(y0 / syStep) * syStep
        while (gy <= y1) { if (abs(gy) > syStep / 2) number(GraphMath.short(gy, y1 - y0), (ay + 4 * d).coerceAtMost(w - 30 * d), sy(gy) - 3 * d, false); gy = (gy + syStep).takeIf { it != gy } ?: break }
        // Kurven
        val m = math
        if (m != null) for ((fi, fn) in fns.withIndex()) {
            if (fn.text.isBlank()) continue
            curve.color = if (Ui.eink) Ui.einkInk(fn.color) else fn.color
            // E-Ink Schwarz-Weiß: alle Kurven schwarz – unterscheidbar an der Strichart (durchgezogen, gestrichelt, gepunktet …)
            curve.pathEffect = if (Ui.eink && !Ui.einkColor && fi % 3 != 0)
                android.graphics.DashPathEffect(if (fi % 3 == 1) floatArrayOf(10 * d, 6 * d) else floatArrayOf(2 * d, 5 * d), 0f) else null
            path.rewind()
            var open = false; var lx = 0.0; var ly = 0.0
            val n = (w / 2).toInt().coerceAtLeast(50)
            for (i in 0..n) {
                val px = w * i / n
                val x = wx(px); val y = m.f(fn.text, x)
                if (y == null) { open = false; continue }
                val py = sy(y).coerceIn(-4 * h, 5 * h)
                // Sprung über eine Polstelle nicht verbinden
                if (open && !m.joined(fn.text, lx, ly, x, y, 2.5 * (y1 - y0))) open = false
                if (!open) { path.moveTo(px, py); open = true } else path.lineTo(px, py)
                lx = x; ly = y
                taken.add(GraphRender.around(px, py, d / 2))
            }
            c.drawPath(path, curve)
        }
        // besondere Punkte: bei vielen nur die Punkte (Beschriftung beim Antippen), sonst mit Beschriftung
        text.textSize = 10.5f * d
        val visible = points.filter { sx(it.x) in 0f..w && sy(it.y) in 0f..h }
        for (p in visible) taken.add(GraphRender.around(sx(p.x), sy(p.y), 5 * d))
        for (p in visible) drawPoint(c, p, false, taken.takeIf { visible.size <= 6 })
        trace?.let { drawPoint(c, it, true, taken) }
    }

    /** [taken]: belegte Stellen für die Beschriftung; null = ohne. */
    private fun drawPoint(c: Canvas, p: GraphPoint, big: Boolean, taken: MutableList<RectF>?) {
        val px = sx(p.x); val py = sy(p.y)
        if (px < -10 || px > width + 10 || py < -10 || py > height + 10) return
        dot.color = Ui.RAISED; c.drawCircle(px, py, (if (big) 7f else 5f) * d, dot)
        dot.color = if (Ui.eink) Ui.einkInk(p.color) else p.color; c.drawCircle(px, py, (if (big) 5f else 3.6f) * d, dot)
        if (taken == null) return
        val label = (if (p.kind == TRACE) "" else L.t(p.label) + " ") + "(${GraphMath.short(p.x, x1 - x0)} | ${GraphMath.short(p.y, y1 - y0)})"
        text.color = Ui.TEXT
        val r = GraphRender.place(px, py, text.measureText(label) + 4 * d, 14 * d, 6 * d, width.toFloat(), height.toFloat(), taken)
        dot.color = (Ui.RAISED and 0xFFFFFF) or 0xD0000000.toInt()
        c.drawRect(r, dot)
        c.drawText(label, r.left + 2 * d, r.top + 11 * d, text)
    }

    // ---- Gesten ----
    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(det: ScaleGestureDetector): Boolean {
            val f = det.scaleFactor.toDouble().coerceIn(0.5, 2.0)
            val fx = wx(det.focusX); val fy = wy(det.focusY)
            x0 = fx - (fx - x0) / f; x1 = fx + (x1 - fx) / f
            y0 = fy - (fy - y0) / f; y1 = fy + (y1 - fy) / f
            invalidate(); return true
        }
        override fun onScaleEnd(det: ScaleGestureDetector) { recompute(); onChanged?.invoke() }
    })
    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (e2.pointerCount > 1) return false
            val ddx = dx / width * (x1 - x0); val ddy = dy / height * (y1 - y0)
            x0 += ddx; x1 += ddx; y0 -= ddy; y1 -= ddy
            invalidate(); return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            // nahe an einem besonderen Punkt: dessen Beschriftung; sonst Spur auf der nächsten Kurve
            val m = math ?: return true
            points.minByOrNull { kotlin.math.hypot(sx(it.x) - e.x, sy(it.y) - e.y) }
                ?.takeIf { kotlin.math.hypot(sx(it.x) - e.x, sy(it.y) - e.y) < 24 * d }
                ?.let { trace = it; invalidate(); return true }
            val x = wx(e.x)
            var best: GraphPoint? = null; var bd = Float.MAX_VALUE
            for (fn in fns) if (fn.text.isNotBlank()) m.f(fn.text, x)?.let { y ->
                val dd = abs(sy(y) - e.y)
                if (dd < bd) { bd = dd; best = GraphPoint(x, y, TRACE, fn.color) }
            }
            trace = if (bd < 60 * d) best else null
            invalidate(); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean { fit(); return true }
    })
    private var dragging = false
    private val TRACE = 99

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        scaler.onTouchEvent(e)
        gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_MOVE) dragging = true
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (dragging) { recompute(); onChanged?.invoke() }
            dragging = false
        }
        return true
    }

    /** Aktueller Stand als Beschreibung (für das Graph-Objekt auf der Seite). */
    fun spec(w: Float = 300f, h: Float = 200f) = GraphSpec(fns.map { GraphFn(it.text, it.color) }.filter { it.text.isNotBlank() },
        x0, x1, y0, y1, booleanArrayOf(showRoots, showExtrema, showInfl, showCross), math?.deg ?: false, w, h,
        GraphSpec.usedVars(fns.map { it.text }, math?.baseVars.orEmpty()))

    /** Alle besonderen Punkte im sichtbaren Bereich, unabhängig von den eingeblendeten (für die Tabelle). */
    fun allPoints(): List<GraphPoint> = math?.points(fns, x0, x1, y1 - y0, true, true, true, true) ?: emptyList()

    /** Wertetabelle: etwa [n] gleichmäßige x-Werte im sichtbaren Bereich. */
    fun table(n: Int = 11): List<Pair<Double, List<Double?>>> {
        val m = math ?: return emptyList()
        val step = GraphMath.niceStep(x1 - x0, n - 1)
        val start = ceil(x0 / step) * step
        // bis zum Ende des Bereichs (die Schrittweite ist oft kleiner als Bereich/n); + 1e-9: der letzte Wert liegt durch Rundung knapp daneben
        return (0..((x1 - start) / step + 1e-9).toInt()).map { i -> val x = start + i * step; x to fns.filter { it.text.isNotBlank() }.map { m.f(it.text, x) } }
    }
}
