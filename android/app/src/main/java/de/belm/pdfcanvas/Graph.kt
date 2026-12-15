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

/** Eine Funktion im Graph: Text wie getippt, Farbe. */
class GraphFn(var text: String, val color: Int)

/** Besonderer Punkt einer Kurve (Nullstelle, Extremum, Wendepunkt, Schnittpunkt). */
class GraphPoint(val x: Double, val y: Double, val kind: Int, val color: Int) {
    companion object { const val ROOT = 0; const val MAX = 1; const val MIN = 2; const val INFL = 3; const val CROSS = 4 }
    val label get() = when (kind) { ROOT -> "Nullst."; MAX -> "Max"; MIN -> "Min"; INFL -> "Wendep."; else -> "Schnitt" }
}

/**
 * Rechnet Funktionen von x aus (mit dem Rechenkern des Rechners) und findet besondere Punkte numerisch:
 * Vorzeichenwechsel → Bisektion, Steigungswechsel → Goldener Schnitt. Polstellen (tan bei 90°, 1/x bei 0) werden
 * nicht als Nullstelle gemeldet.
 */
class GraphMath(val baseVars: Map<String, Cx>, val deg: Boolean) {
    private val calc = EtCalc().apply { angleDeg = deg; vars.putAll(baseVars) }
    private val prepared = HashMap<String, String>()

    /** „y = 2x+1“ → „2x+1“; ein leeres „x=“ bleibt als Eingabe stehen (gleiche Aufbereitung für f() und valid()). */
    private fun source(fn: String) = fn.substringAfter('=', fn).ifBlank { fn }

    /** f(x) oder null (nicht definiert, komplex, Fehler). */
    fun f(fn: String, x: Double): Double? {
        val src = prepared.getOrPut(fn) { calc.prepare(source(fn)) }
        calc.vars["x"] = Cx(x)
        return runCatching { calc.evalPrepared(src) }.getOrNull()?.takeIf { it.isReal && it.re.isFinite() }?.re
    }

    fun valid(fn: String): String? = runCatching { calc.vars["x"] = Cx(1.0); calc.evalPrepared(calc.prepare(source(fn))); null }
        .getOrElse { e -> if (e is CalcError && e.message?.startsWith("Math ERROR") != true) e.message else if (e is CalcError) null else L.t("Fehler") }   // Math ERROR bei x = 1 (z. B. asin(x+1)) heißt nur: dort nicht definiert

    private fun bisect(g: (Double) -> Double?, a0: Double, b0: Double): Double? {
        var a = a0; var b = b0
        var ga = g(a) ?: return null
        repeat(60) {
            val m = (a + b) / 2
            val gm = g(m) ?: return null
            if (gm == 0.0) return m
            if ((gm < 0) == (ga < 0)) { a = m; ga = gm } else b = m
        }
        return (a + b) / 2
    }

    /** Minimum von g auf [a, b] (Goldener Schnitt). */
    private fun golden(g: (Double) -> Double?, a0: Double, b0: Double): Double? {
        val r = (kotlin.math.sqrt(5.0) - 1) / 2
        var a = a0; var b = b0
        var c = b - r * (b - a); var d = a + r * (b - a)
        repeat(70) {
            val gc = g(c) ?: return null; val gd = g(d) ?: return null
            if (gc < gd) { b = d } else { a = c }
            c = b - r * (b - a); d = a + r * (b - a)
        }
        return (a + b) / 2
    }

    private fun roots(g: (Double) -> Double?, x0: Double, x1: Double, yScale: Double, n: Int = 600): List<Double> {
        val out = ArrayList<Double>()
        val h = (x1 - x0) / n
        var px = x0; var py = g(x0)
        for (i in 1..n) {
            val x = x0 + i * h; val y = g(x)
            if (py != null && y != null) {
                if (py == 0.0) out.add(px)
                else if ((py < 0) != (y < 0) && y != 0.0) {
                    val r = bisect(g, px, x)
                    // Polstelle (Vorzeichenwechsel über ∞) ist keine Nullstelle
                    if (r != null) { val gr = g(r); if (gr != null && abs(gr) < 1e-6 * max(1.0, yScale)) out.add(r) }
                }
            }
            px = x; py = y
        }
        if (py == 0.0) out.add(px)
        return out
    }

    fun points(fns: List<GraphFn>, x0: Double, x1: Double, yScale: Double, roots: Boolean, extrema: Boolean, infl: Boolean, cross: Boolean): List<GraphPoint> {
        val out = ArrayList<GraphPoint>()
        val n = 400
        val h = (x1 - x0) / n
        for (fn in fns) {
            if (fn.text.isBlank()) continue
            val g = { x: Double -> f(fn.text, x) }
            if (roots) for (r in roots(g, x0, x1, yScale)) out.add(GraphPoint(r, 0.0, GraphPoint.ROOT, fn.color))
            if (extrema || infl) {
                val ys = DoubleArray(n + 1) { g(x0 + it * h) ?: Double.NaN }
                if (extrema) for (i in 1 until n) {
                    val a = ys[i - 1]; val b = ys[i]; val c = ys[i + 1]
                    if (a.isNaN() || b.isNaN() || c.isNaN()) continue
                    val big = 0.25 * max(1.0, yScale)
                    if (abs(b - a) > big || abs(c - b) > big) continue // Sprung / Polstelle
                    if (b > a && b >= c && !(b == a && b == c)) golden({ x -> g(x)?.let { -it } }, x0 + (i - 1) * h, x0 + (i + 1) * h)?.let { x -> g(x)?.let { out.add(GraphPoint(x, it, GraphPoint.MAX, fn.color)) } }
                    if (b < a && b <= c && !(b == a && b == c)) golden(g, x0 + (i - 1) * h, x0 + (i + 1) * h)?.let { x -> g(x)?.let { out.add(GraphPoint(x, it, GraphPoint.MIN, fn.color)) } }
                }
                if (infl) {
                    val e = h / 4
                    val g2 = { x: Double -> val a = g(x - e); val b = g(x); val c = g(x + e); if (a == null || b == null || c == null) null else (a - 2 * b + c) / (e * e) }
                    for (r in roots(g2, x0, x1, 1e9, n)) g(r)?.let { y ->
                        // echter Wendepunkt: zweite Ableitung wechselt das Vorzeichen deutlich
                        val l = g2(r - 4 * h); val rr = g2(r + 4 * h)
                        if (l != null && rr != null && (l < 0) != (rr < 0) && abs(l) > 1e-9 && abs(rr) > 1e-9) out.add(GraphPoint(r, y, GraphPoint.INFL, fn.color))
                    }
                }
            }
        }
        if (cross) for (i in fns.indices) for (j in i + 1 until fns.size) {
            val a = fns[i]; val b = fns[j]
            if (a.text.isBlank() || b.text.isBlank()) continue
            val g = { x: Double -> val p = f(a.text, x); val q = f(b.text, x); if (p == null || q == null) null else p - q }
            for (r in roots(g, x0, x1, yScale)) f(a.text, r)?.let { out.add(GraphPoint(r, it, GraphPoint.CROSS, a.color)) }
        }
        // doppelte (aus benachbarten Intervallen) zusammenfassen
        val tol = (x1 - x0) * 1e-6
        return out.sortedBy { it.x }.fold(ArrayList()) { acc, p -> if (acc.none { it.kind == p.kind && abs(it.x - p.x) < tol && it.color == p.color }) acc.add(p); acc }
    }

    companion object {
        /** Kurze Zahl für Achsen und Punkte: bis zu 4 signifikante Stellen (große Werte 10⁴…10⁶ ganzzahlig), deutsches Komma, Rauschen weg. */
        fun short(v: Double, span: Double = 1.0): String {
            if (!v.isFinite()) return "?"
            // Null: nur Rechenrauschen im Verhältnis zur Achsenlänge (0…5 ns darf nicht überall „0“ zeigen)
            if (abs(v) < 1e-9 * span) return "0"
            val e = floor(log10(abs(v))).toInt()
            if (e >= 6 || e < -4) return CasioFmt.sci(v, 3, true)
            val dec = (3 - e).coerceIn(0, 8)
            var s = String.format(Locale.ROOT, "%.${dec}f", v)
            if (s.contains('.')) s = s.trimEnd('0').trimEnd('.')
            return s.replace('.', L.dec).replace("-", "−")
        }

        /** Wertebereich [lo, hi] fast flach (eine Konstante)? Dann ±Betrag bzw. ±1 darum herum, sonst null. */
        fun flatPad(lo: Double, hi: Double): Double? {
            val mag = max(abs(lo), abs(hi))
            return if (hi - lo <= 1e-9 * min(mag, 1.0)) (if (mag in 1e-300..1.0) mag else 1.0) else null
        }

        /** Schöne Schrittweite fürs Gitter (1, 2, 5 × 10ⁿ). */
        fun niceStep(range: Double, target: Int): Double {
            val raw = range / target
            val p = 10.0.pow(floor(log10(raw)))
            val m = raw / p
            return p * when { m < 1.5 -> 1.0; m < 3.5 -> 2.0; m < 7.5 -> 5.0; else -> 10.0 }
        }
    }
}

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
        text.color = Ui.MUTED; text.textAlign = Paint.Align.CENTER
        gx = ceil(x0 / sxStep) * sxStep
        while (gx <= x1) { if (abs(gx) > sxStep / 2) c.drawText(GraphMath.short(gx, x1 - x0), sx(gx), (ax + 13 * d).coerceAtMost(h - 3 * d), text); gx = (gx + sxStep).takeIf { it != gx } ?: break }
        text.textAlign = Paint.Align.LEFT
        gy = ceil(y0 / syStep) * syStep
        while (gy <= y1) { if (abs(gy) > syStep / 2) c.drawText(GraphMath.short(gy, y1 - y0), (ay + 4 * d).coerceAtMost(w - 30 * d), sy(gy) - 3 * d, text); gy = (gy + syStep).takeIf { it != gy } ?: break }
        // Kurven
        val m = math
        if (m != null) for ((fi, fn) in fns.withIndex()) {
            if (fn.text.isBlank()) continue
            curve.color = if (Ui.eink) Ui.einkInk(fn.color) else fn.color
            // E-Ink Schwarz-Weiß: alle Kurven schwarz – unterscheidbar an der Strichart (durchgezogen, gestrichelt, gepunktet …)
            curve.pathEffect = if (Ui.eink && !Ui.einkColor && fi % 3 != 0)
                android.graphics.DashPathEffect(if (fi % 3 == 1) floatArrayOf(10 * d, 6 * d) else floatArrayOf(2 * d, 5 * d), 0f) else null
            path.rewind()
            var open = false; var lastY = 0f
            val n = (w / 2).toInt().coerceAtLeast(50)
            for (i in 0..n) {
                val px = w * i / n
                val y = m.f(fn.text, wx(px))
                if (y == null) { open = false; continue }
                val py = sy(y).coerceIn(-4 * h, 5 * h)
                // Sprung über eine Polstelle nicht verbinden
                if (open && abs(py - lastY) > 2.5f * h) open = false
                if (!open) { path.moveTo(px, py); open = true } else path.lineTo(px, py)
                lastY = py
            }
            c.drawPath(path, curve)
        }
        // besondere Punkte: bei vielen nur die Punkte (Beschriftung beim Antippen), sonst mit Beschriftung
        text.textSize = 10.5f * d
        val visible = points.filter { sx(it.x) in 0f..w && sy(it.y) in 0f..h }
        val labels = visible.size <= 6
        for (p in visible) drawPoint(c, p, false, labels)
        trace?.let { drawPoint(c, it, true, true) }
    }

    private fun drawPoint(c: Canvas, p: GraphPoint, big: Boolean, withLabel: Boolean) {
        val px = sx(p.x); val py = sy(p.y)
        if (px < -10 || px > width + 10 || py < -10 || py > height + 10) return
        dot.color = Ui.RAISED; c.drawCircle(px, py, (if (big) 7f else 5f) * d, dot)
        dot.color = if (Ui.eink) Ui.einkInk(p.color) else p.color; c.drawCircle(px, py, (if (big) 5f else 3.6f) * d, dot)
        if (!withLabel) return
        val label = (if (p.kind == TRACE) "" else L.t(p.label) + " ") + "(${GraphMath.short(p.x, x1 - x0)} | ${GraphMath.short(p.y, y1 - y0)})"
        text.color = Ui.TEXT
        val tw = text.measureText(label)
        val lx = if (px + 8 * d + tw > width) px - 8 * d - tw else px + 8 * d
        val ly = if (py - 8 * d < 12 * d) py + 16 * d else py - 8 * d
        dot.color = (Ui.RAISED and 0xFFFFFF) or 0xD0000000.toInt()
        c.drawRect(lx - 2 * d, ly - 11 * d, lx + tw + 2 * d, ly + 3 * d, dot)
        c.drawText(label, lx, ly, text)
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

    /** Wertetabelle: [n] gleichmäßige x-Werte im sichtbaren Bereich. */
    fun table(n: Int = 11): List<Pair<Double, List<Double?>>> {
        val m = math ?: return emptyList()
        val step = GraphMath.niceStep(x1 - x0, n - 1)
        val start = ceil(x0 / step) * step
        return (0 until n).map { i -> val x = start + i * step; x to fns.filter { it.text.isNotBlank() }.map { m.f(it.text, x) } }.filter { it.first <= x1 + 1e-12 }
    }
}

/**
 * Beschreibung eines Graphen auf der Seite (gespeichert als Text der Art [TextKind.GRAPH]): Funktionen mit Farbe,
 * sichtbarer Bereich, eingeblendete Punkte, Winkelmodus, Größe in pt bei Schriftgröße 12 (größer gezogen = größerer Graph).
 */
class GraphSpec(val fns: List<GraphFn>, val x0: Double, val x1: Double, val y0: Double, val y1: Double,
                val show: BooleanArray, val deg: Boolean, val w: Float = 300f, val h: Float = 200f,
                /** Werte der Rechner-Variablen, die in den Funktionen vorkommen (U0·sin(ω·x)); ohne sie verschwände die Kurve auf Seite und im PDF. */
                val vars: Map<String, Cx> = emptyMap()) {
    fun toJson(): String = org.json.JSONObject().apply {
        put("f", org.json.JSONArray().apply { fns.forEach { put(org.json.JSONObject().put("t", it.text).put("c", String.format("#%08X", it.color))) } })
        put("v", org.json.JSONArray().put(x0).put(x1).put(y0).put(y1))
        put("p", org.json.JSONArray().apply { show.forEach { put(it) } })
        if (deg) put("deg", true)
        put("w", w.toDouble()); put("h", h.toDouble())
        if (vars.isNotEmpty()) put("vars", org.json.JSONObject().apply { vars.forEach { (k, v) -> put(k, EtCalc.ansToText(v)) } })
    }.toString()

    companion object {
        fun of(json: String): GraphSpec? = runCatching {
            val o = org.json.JSONObject(json)
            val f = o.getJSONArray("f"); val v = o.getJSONArray("v"); val p = o.optJSONArray("p")
            GraphSpec((0 until f.length()).map { val e = f.getJSONObject(it); GraphFn(e.getString("t"), parseColor(e.getString("c"))) },
                v.getDouble(0), v.getDouble(1), v.getDouble(2), v.getDouble(3),
                BooleanArray(4) { p?.optBoolean(it, it != 2) ?: (it != 2) }, o.optBoolean("deg", false),
                o.optDouble("w", 300.0).toFloat(), o.optDouble("h", 200.0).toFloat(),
                o.optJSONObject("vars")?.let { vo -> vo.keys().asSequence().mapNotNull { k -> EtCalc.ansFromText(vo.getString(k))?.let { k to it } }.toMap() }.orEmpty())
        }.getOrNull()

        /** Aus [all] nur die Variablen, deren Name als Bezeichner in einer der Funktionen [texts] steht (x ausgenommen). */
        fun usedVars(texts: List<String>, all: Map<String, Cx>): Map<String, Cx> {
            if (all.isEmpty()) return emptyMap()
            val ids = texts.flatMap { t -> Regex("[\\p{L}_][\\p{L}0-9_]*").findAll(t).map { it.value }.toList() }.toSet()
            return all.filterKeys { it != "x" && it in ids }
        }
    }
}

/**
 * Zeichnet einen Graphen als Striche und Texte (Koordinaten in pt, Ursprung oben links der Zeichenfläche):
 * dieselben Teile für Bildschirm, Seite und PDF-Export. Ergebnisse werden zwischengespeichert (Punkte suchen kostet).
 */
object GraphRender {
    class Geo(val strokes: List<Stroke>, val texts: List<TextBox>, val bounds: RectF)

    private val cache = object : LinkedHashMap<String, Geo>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Geo>?) = size > 24
    }

    fun geo(json: String): Geo = synchronized(cache) { cache[json] } ?: build(GraphSpec.of(json)).also { g -> synchronized(cache) { cache[json] = g } }

    private const val NAMES = "fghkp"

    fun build(spec: GraphSpec?): Geo {
        if (spec == null) return Geo(emptyList(), listOf(TextBox(0f, 0f, 9f, 0xFFA32D2D.toInt(), L.t("Graph nicht lesbar"))), RectF(0f, 0f, 120f, 14f))
        val wPt = spec.w; val hPt = spec.h
        val x0 = spec.x0; val x1 = spec.x1; val y0 = spec.y0; val y1 = spec.y1
        val m = GraphMath(spec.vars, spec.deg)
        fun px(x: Double) = ((x - x0) / (x1 - x0) * wPt).toFloat()
        fun py(y: Double) = ((y1 - y) / (y1 - y0) * hPt).toFloat()
        val strokes = ArrayList<Stroke>(); val texts = ArrayList<TextBox>()
        val gridS = Stroke(Tool.PEN, 0xFFD3D1C7.toInt())
        val sxStep = GraphMath.niceStep(x1 - x0, 8); val syStep = GraphMath.niceStep(y1 - y0, 6)
        var gx = ceil(x0 / sxStep) * sxStep
        while (gx <= x1) { val p = px(gx); gridS.add(p, 0f, 0.35f); gridS.add(p, hPt, 0.35f); gridS.lift(); gx = (gx + sxStep).takeIf { it != gx } ?: break }
        var gy = ceil(y0 / syStep) * syStep
        while (gy <= y1) { val p = py(gy); gridS.add(0f, p, 0.35f); gridS.add(wPt, p, 0.35f); gridS.lift(); gy = (gy + syStep).takeIf { it != gy } ?: break }
        strokes.add(gridS)
        val ax = py(0.0).coerceIn(0f, hPt); val ay = px(0.0).coerceIn(0f, wPt)
        val axisX = Stroke(Tool.PEN, 0xFF444441.toInt(), Shape.ARROW)
        Shapes.build(axisX, Shape.ARROW, 0f, ax, wPt + 6f, ax, 0.9f); strokes.add(axisX)
        val axisY = Stroke(Tool.PEN, 0xFF444441.toInt(), Shape.ARROW)
        Shapes.build(axisY, Shape.ARROW, ay, hPt, ay, -6f, 0.9f); strokes.add(axisY)
        val gray = 0xFF5F5E5A.toInt()
        gx = ceil(x0 / sxStep) * sxStep
        while (gx <= x1) { if (abs(gx) > sxStep / 2) texts.add(TextBox(px(gx) - 6f, (ax + 2f).coerceAtMost(hPt - 9f), 7f, gray, GraphMath.short(gx, x1 - x0))); gx = (gx + sxStep).takeIf { it != gx } ?: break }
        gy = ceil(y0 / syStep) * syStep
        while (gy <= y1) { if (abs(gy) > syStep / 2) texts.add(TextBox((ay + 2f).coerceAtMost(wPt - 20f), py(gy) - 9f, 7f, gray, GraphMath.short(gy, y1 - y0))); gy = (gy + syStep).takeIf { it != gy } ?: break }
        texts.add(TextBox(wPt + 4f, ax - 10f, 8f, gray, "x")); texts.add(TextBox(ay + 4f, -12f, 8f, gray, "y"))
        var legendY = 2f
        spec.fns.forEachIndexed { idx, fn ->
            if (fn.text.isBlank()) return@forEachIndexed
            val s = Stroke(Tool.PEN, fn.color)
            var open = false; var lastY = 0f
            val n = 300
            for (i in 0..n) {
                val x = x0 + i * (x1 - x0) / n
                val y = m.f(fn.text, x)
                if (y == null || y < y0 - (y1 - y0) * 0.02 || y > y1 + (y1 - y0) * 0.02) { if (open) s.lift(); open = false; continue }
                val p = py(y)
                if (open && abs(p - lastY) > hPt) s.lift()
                s.add(px(x), p, 1.4f); open = true; lastY = p
            }
            if (s.n > 1) strokes.add(s)
            val name = if (fn.text.contains('=')) fn.text else "${NAMES[idx % NAMES.length]}(x) = ${fn.text}"
            texts.add(TextBox(wPt + 14f, legendY, 8f, fn.color, name))
            legendY += 13f
        }
        val pts = m.points(spec.fns, x0, x1, y1 - y0, spec.show[0], spec.show[1], spec.show[2], spec.show[3])
            .filter { px(it.x) in 0f..wPt && py(it.y) in 0f..hPt }
        for (p in pts) {
            val x = px(p.x); val y = py(p.y)
            strokes.add(Stroke(Tool.PEN, p.color).apply { add(x, y, 3.6f) })
            if (pts.size <= 8) texts.add(TextBox(x + 3f, y - 11f, 6.5f, 0xFF2C2C2A.toInt(), "${L.t(p.label)} (${GraphMath.short(p.x, x1 - x0)} | ${GraphMath.short(p.y, y1 - y0)})"))
        }
        val b = RectF(0f, -14f, wPt, hPt)
        texts.forEach { b.union(it.bounds()) }
        strokes.forEach { if (it.n > 0) b.union(it.minX, it.minY, it.maxX, it.maxY) }
        return Geo(strokes, texts, b)
    }
}
