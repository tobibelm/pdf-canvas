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

    /** [touch]: auch Stellen, an denen g die Null nur berührt (1 + cos x bei π). */
    private fun roots(g: (Double) -> Double?, x0: Double, x1: Double, yScale: Double, n: Int = 600, touch: Boolean = true): List<Double> {
        val out = ArrayList<Double>()
        val h = (x1 - x0) / n
        fun x(i: Int) = x0 + i * h
        val ys = (0..n).map { g(x(it)) }
        for (i in 0..n) {
            val y = ys[i] ?: continue
            val a = ys.getOrNull(i - 1); val b = ys.getOrNull(i + 1)
            // einzelne 0; über ein ganzes Stück 0 (f = 0, zwei gleiche Funktionen) gibt es keine einzelne Nullstelle
            if (y == 0.0) { if (a != 0.0 && b != 0.0) out.add(x(i)) }
            else if (b != null && b != 0.0 && (y < 0) != (b < 0)) {
                val r = bisect(g, x(i), x(i + 1))
                // Polstelle (Vorzeichenwechsel über ∞) ist keine Nullstelle
                if (r != null) { val gr = g(r); if (gr != null && abs(gr) < 1e-6 * max(1.0, yScale)) out.add(r) }
            } else if (touch && a != null && b != null && (a < 0) == (y < 0) && (b < 0) == (y < 0) && abs(y) <= abs(a) && abs(y) < abs(b)) {
                val r = golden({ t -> g(t)?.let { abs(it) } }, x(i - 1), x(i + 1))
                if (r != null && (g(r) ?: 1.0).let { abs(it) < 1e-9 * yScale }) out.add(r)
            }
        }
        return out
    }

    /** Zwei benachbarte Punkte verbinden? Über mehr als [limit] nur, wenn die Kurve dazwischen durchläuft (steile Gerade), nicht über eine Polstelle. */
    fun joined(fn: String, xa: Double, ya: Double, xb: Double, yb: Double, limit: Double) =
        abs(yb - ya) <= limit || f(fn, (xa + xb) / 2).let { it != null && it > min(ya, yb) && it < max(ya, yb) }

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
                    for (r in roots(g2, x0, x1, 1e9, n, touch = false)) g(r)?.let { y ->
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
        fun short(v: Double, span: Double? = null): String {
            if (!v.isFinite()) return "?"
            // Null: nur Rechenrauschen im Verhältnis zur Achsenlänge (0…5 ns darf nicht überall „0“ zeigen)
            if (abs(v) < 1e-9 * (span ?: 1.0)) return "0"
            val e = floor(log10(abs(v))).toInt()
            // so viele Nachkommastellen, dass sich benachbarte Achsenwerte unterscheiden (999,5 – 1000 – 1000,5)
            val need = if (span == null || span <= 0) -99 else ceil(-log10(span)).toInt() + 1
            if (e >= 6 || e < -4) return CasioFmt.sci(v, max(3, e + need + 1).coerceAtMost(10), true)
            val dec = max(3 - e, need).coerceIn(0, 8)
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

    /** Kleines Feld um einen Punkt, für [place]. */
    fun around(x: Float, y: Float, r: Float) = RectF(x - r, y - r, x + r, y + r)

    /**
     * Beschriftung ([w] × [h]) neben einen Punkt: von acht Stellen (rechts oben zuerst) die, die am wenigsten verdeckt ([taken]: Achsen und ihre Zahlen,
     * Punkte, Kurven, frühere Beschriftungen) und im Bild [maxW] × [maxH] bleibt. Bei x² sind Nullstelle und Minimum derselbe Punkt.
     */
    fun place(x: Float, y: Float, w: Float, h: Float, gap: Float, maxW: Float, maxH: Float, taken: MutableList<RectF>): RectF {
        fun shared(a: RectF, b: RectF) = max(0f, min(a.right, b.right) - max(a.left, b.left)) * max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val frame = RectF(0f, 0f, maxW, maxH)
        return (0 until 8).map { i ->
            val l = if (i % 2 == 0) x + gap else x - gap - w
            val off = if (i < 4) gap else gap + h
            val t = if (i % 4 < 2) y - off - h else y + off
            RectF(l, t, l + w, t + h) to (if (i < 4) 0f else w * h / 8)
        }.minByOrNull { (r, far) -> far + 9 * (w * h - shared(r, frame)) + taken.sumOf { shared(r, it).toDouble() }.toFloat() }!!.first.also { taken.add(it) }
    }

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
        // die letzte Zahl nicht auf das „x“ bzw. „y“ an der Pfeilspitze: sie rückt davor bzw. unter ihre Linie
        while (gx <= x1) {
            if (abs(gx) > sxStep / 2) GraphMath.short(gx, x1 - x0).let { n ->
                texts.add(TextBox(min(px(gx) - 6f, wPt + 3f - TextBox(0f, 0f, 7f, 0, n).bounds().width()), (ax + 2f).coerceAtMost(hPt - 9f), 7f, gray, n))
            }
            gx = (gx + sxStep).takeIf { it != gx } ?: break
        }
        gy = ceil(y0 / syStep) * syStep
        while (gy <= y1) { if (abs(gy) > syStep / 2) texts.add(TextBox((ay + 2f).coerceAtMost(wPt - 20f), py(gy) - if (py(gy) < 7f) 0f else 9f, 7f, gray, GraphMath.short(gy, y1 - y0))); gy = (gy + syStep).takeIf { it != gy } ?: break }
        texts.add(TextBox(wPt + 4f, if (ax < 10f) ax + 1f else ax - 10f, 8f, gray, "x")); texts.add(TextBox(ay + 4f, -12f, 8f, gray, "y"))
        val taken = texts.mapTo(arrayListOf(RectF(0f, ax - 0.5f, wPt, ax + 0.5f), RectF(ay - 0.5f, 0f, ay + 0.5f, hPt))) { it.bounds() }
        var legendY = 2f
        spec.fns.forEachIndexed { idx, fn ->
            if (fn.text.isBlank()) return@forEachIndexed
            val s = Stroke(Tool.PEN, fn.color)
            // jedes Stück auf das Bild zuschneiden: eine steile Kurve hat sonst kaum einen Punkt darin und fehlte ganz
            val lo = y0 - (y1 - y0) * 0.02; val hi = y1 + (y1 - y0) * 0.02
            var open = false; var xa = 0.0; var ya: Double? = null
            val n = 300
            for (i in 0..n) {
                val x = x0 + i * (x1 - x0) / n
                val y = m.f(fn.text, x); val a = ya
                var on = false
                if (y != null && a != null && m.joined(fn.text, xa, a, x, y, y1 - y0)) {
                    val u = (lo - a) / (y - a); val v = (hi - a) / (y - a)
                    val t0 = if (y == a) 0.0 else max(0.0, min(u, v))
                    val t1 = if (y == a) (if (y in lo..hi) 1.0 else 0.0) else min(1.0, max(u, v))
                    fun put(t: Double) = s.add(px(xa + t * (x - xa)), py(a + t * (y - a)), 1.4f)
                    if (t0 < t1) { if (!open) { s.lift(); put(t0) }; put(t1); on = t1 == 1.0 }
                }
                open = on; xa = x; ya = y
            }
            if (s.n > 1) strokes.add(s)
            for (i in 0 until s.n) taken.add(around(s.pts[3 * i], s.pts[3 * i + 1], 0.5f))
            val name = if (fn.text.contains('=')) fn.text else "${NAMES[idx % NAMES.length]}(x) = ${fn.text}"
            texts.add(TextBox(wPt + 14f, legendY, 8f, fn.color, name))
            legendY += 13f
        }
        val pts = m.points(spec.fns, x0, x1, y1 - y0, spec.show[0], spec.show[1], spec.show[2], spec.show[3])
            .filter { px(it.x) in 0f..wPt && py(it.y) in 0f..hPt }
        for (p in pts) taken.add(around(px(p.x), py(p.y), 2f))
        for (p in pts) {
            val x = px(p.x); val y = py(p.y)
            strokes.add(Stroke(Tool.PEN, p.color).apply { add(x, y, 3.6f) })
            if (pts.size > 8) continue
            val label = "${L.t(p.label)} (${GraphMath.short(p.x, x1 - x0)} | ${GraphMath.short(p.y, y1 - y0)})"
            val size = TextBox(0f, 0f, 6.5f, 0, label).bounds()
            val r = place(x, y, size.width(), size.height(), 3f, wPt, hPt, taken)
            texts.add(TextBox(r.left, r.top, 6.5f, 0xFF2C2C2A.toInt(), label))
        }
        val b = RectF(0f, -14f, wPt, hPt)
        texts.forEach { b.union(it.bounds()) }
        strokes.forEach { if (it.n > 0) b.union(it.minX, it.minY, it.maxX, it.maxY) }
        return Geo(strokes, texts, b)
    }
}
