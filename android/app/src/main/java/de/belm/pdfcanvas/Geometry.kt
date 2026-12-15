package de.belm.pdfcanvas

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Formen erkennen, Teil-Radierer: reine Geometrie auf Strichen (Seiten-Koordinaten). */
object Geometry {

    /** Douglas-Peucker auf einer Punktliste (x,y-Paare). */
    private fun simplify(xs: FloatArray, ys: FloatArray, eps: Float): List<Int> {
        val keep = BooleanArray(xs.size)
        keep[0] = true; keep[xs.size - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.add(0 to xs.size - 1)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var best = -1; var bd = 0f
            for (i in a + 1 until b) {
                val d = Stroke.segDist(xs[i], ys[i], xs[a], ys[a], xs[b], ys[b])
                if (d > bd) { bd = d; best = i }
            }
            if (best >= 0 && bd > eps) { keep[best] = true; stack.add(a to best); stack.add(best to b) }
        }
        return keep.indices.filter { keep[it] }
    }

    /**
     * Freihand-Strich erkennen: geschlossen -> Dreieck / Viereck / Ellipse, offen -> Linie.
     * Liefert neue Punkte (x,y) als Polylinie oder null, wenn nichts Sinnvolles erkannt wurde.
     */
    fun recognize(s: Stroke): Pair<String, FloatArray>? {
        val pts = (0 until s.n).filter { s.w(it) > 0f }
        if (pts.size < 6) return null
        val xs = FloatArray(pts.size) { s.x(pts[it]) }
        val ys = FloatArray(pts.size) { s.y(pts[it]) }
        val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
        val diag = hypot(maxX - minX, maxY - minY)
        if (diag < 6f) return null
        var len = 0f
        for (i in 1 until xs.size) len += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        val gap = hypot(xs.last() - xs.first(), ys.last() - ys.first())
        val closed = gap < max(0.22f * diag, 0.12f * len)
        if (!closed) {
            // offen: fast gerade -> Linie (sonst nicht anfassen)
            val straight = hypot(xs.last() - xs[0], ys.last() - ys[0])
            return if (straight > 0.85f * len) "Linie" to floatArrayOf(xs[0], ys[0], xs.last(), ys.last()) else null
        }
        val corners = simplify(xs, ys, 0.09f * diag).toMutableList()
        // Endpunkt liegt beim Start -> doppelte Ecke weg
        if (corners.size > 2 && hypot(xs[corners.last()] - xs[corners[0]], ys[corners.last()] - ys[corners[0]]) < 0.2f * diag) corners.removeAt(corners.size - 1)
        when (corners.size) {
            3 -> {
                val o = FloatArray(8)
                for (k in 0..3) { val c = corners[k % 3]; o[2 * k] = xs[c]; o[2 * k + 1] = ys[c] }
                return "Dreieck" to o
            }
            4 -> {
                // fast achsparallel -> echtes Rechteck, sonst Viereck mit den erkannten Ecken
                val angles = (0..3).map { k ->
                    val a = corners[k]; val b = corners[(k + 1) % 4]
                    val ang = Math.toDegrees(atan2((ys[b] - ys[a]).toDouble(), (xs[b] - xs[a]).toDouble())).toFloat()
                    abs(((ang % 90f) + 90f) % 90f).let { min(it, 90f - it) }
                }
                if (angles.all { it < 12f }) return "Rechteck" to floatArrayOf(minX, minY, maxX, minY, maxX, maxY, minX, maxY, minX, minY)
                val o = FloatArray(10)
                for (k in 0..4) { val c = corners[k % 4]; o[2 * k] = xs[c]; o[2 * k + 1] = ys[c] }
                return "Viereck" to o
            }
        }
        // sonst: Ellipse durch die Ausmaße (Kreis, wenn fast rund)
        var rx = (maxX - minX) / 2; var ry = (maxY - minY) / 2
        val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
        if (abs(rx - ry) < 0.12f * max(rx, ry)) { val r = (rx + ry) / 2; rx = r; ry = r }
        val n = 72
        val o = FloatArray(2 * (n + 1))
        for (k in 0..n) { val t = (2 * PI * k / n).toFloat(); o[2 * k] = cx + rx * cos(t); o[2 * k + 1] = cy + ry * sin(t) }
        return (if (rx == ry) "Kreis" else "Ellipse") to o
    }

    /**
     * Fast gerader Strich? Sehne / Weglänge > [ratio] und keine Stelle weiter als [dev] × Sehne von der Sehne weg.
     * Für „am Ende halten = gerade Linie“, damit gehaltene Handschrift nicht platt gemacht wird.
     */
    fun nearlyStraight(s: Stroke, ratio: Float = 0.85f, dev: Float = 0.12f): Boolean {
        var first = -1; var last = -1
        for (i in 0 until s.n) if (s.w(i) > 0f) { if (first < 0) first = i; last = i }
        if (first < 0 || last <= first) return false
        val ax = s.x(first); val ay = s.y(first); val bx = s.x(last); val by = s.y(last)
        val chord = hypot(bx - ax, by - ay)
        if (chord <= 0f) return false
        var len = 0f; var maxD = 0f
        var px = ax; var py = ay
        for (i in first + 1..last) {
            if (s.w(i) <= 0f) continue
            len += hypot(s.x(i) - px, s.y(i) - py)
            px = s.x(i); py = s.y(i)
            maxD = max(maxD, Stroke.segDist(px, py, ax, ay, bx, by))
        }
        return chord > ratio * len && maxD < dev * chord
    }

    /**
     * Teil-Radierer: Punkte im Kreis (cx, cy, r) entfernen, Strich dort auftrennen.
     * Lange Segmente werden vorher fein unterteilt, damit auch Formen sauber getrennt werden.
     * Liefert null, wenn nichts berührt wurde; ein Strich mit n == 0 heißt „ganz weg“.
     */
    /** Teil-Radierer: null = nicht getroffen, sonst die übrigen Stücke als eigene Striche (leer = ganz weg). */
    fun eraseSegment(s: Stroke, cx: Float, cy: Float, r: Float): List<Stroke>? {
        if (!s.hit(cx, cy, r)) return null
        val step = max(r / 3f, 0.4f)
        // Zeichenart mitgeben, damit split() die Reste als Formbruchstücke behandelt (ohne Füllung)
        val out = Stroke(s.tool, s.color, FloatArray(3 * (s.n * 2 + 16)), 0, s.shape, s.fill, s.dash)
        var removed = false
        var lastKept = false
        fun keepPoint(x: Float, y: Float, w: Float) {
            val inside = hypot(x - cx, y - cy) <= r + w / 2
            if (inside) {
                removed = true
                if (lastKept) { out.add(out.x(out.n - 1), out.y(out.n - 1), 0f); lastKept = false }
            } else { out.add(x, y, w); lastKept = true }
        }
        for (i in 0 until s.n) {
            val w = s.w(i)
            if (w <= 0f) { if (lastKept) { out.add(out.x(out.n - 1), out.y(out.n - 1), 0f); lastKept = false }; continue }
            if (i > 0 && s.w(i - 1) > 0f) {
                val x0 = s.x(i - 1); val y0 = s.y(i - 1)
                val dl = hypot(s.x(i) - x0, s.y(i) - y0)
                val k = (dl / step).toInt()
                for (j in 1 until k) {
                    val t = j / k.toFloat()
                    keepPoint(x0 + (s.x(i) - x0) * t, y0 + (s.y(i) - y0) * t, s.w(i - 1) + (w - s.w(i - 1)) * t)
                }
            }
            keepPoint(s.x(i), s.y(i), w)
        }
        if (!removed) return null
        return out.split()
    }
}

/**
 * Lineal / Geodreieck: liegt in Welt-Koordinaten über den Seiten, mit Fingern verschieb- und drehbar.
 * Stift-Striche, die an einer Kante beginnen, laufen exakt an der Kante entlang.
 */
class Ruler {
    enum class Kind { NONE, RULER, SET_SQUARE }

    var kind = Kind.NONE
    var cx = 0f
    var cy = 0f
    /** Drehung in Radiant. */
    var ang = 0f
    /** Länge in pt: das Lineal ist länger als das Geodreieck. */
    val len: Float get() = (if (kind == Kind.RULER) 250f else 160f) * MM
    private val wid = 32f * MM

    /** Kanten als (x0,y0,x1,y1) in Welt-Koordinaten. */
    fun edges(): List<FloatArray> {
        val c = cos(ang); val s = sin(ang)
        fun p(x: Float, y: Float) = floatArrayOf(cx + x * c - y * s, cy + x * s + y * c)
        val h = len / 2
        return when (kind) {
            Kind.RULER -> listOf(p(-h, -wid / 2) + p(h, -wid / 2), p(-h, wid / 2) + p(h, wid / 2))
            Kind.SET_SQUARE -> listOf(p(-h, 0f) + p(h, 0f), p(-h, 0f) + p(0f, -h), p(0f, -h) + p(h, 0f))
            Kind.NONE -> emptyList()
        }
    }

    /** Liegt der Weltpunkt im Lineal? */
    fun contains(x: Float, y: Float): Boolean {
        val c = cos(-ang); val s = sin(-ang)
        val lx = (x - cx) * c - (y - cy) * s
        val ly = (x - cx) * s + (y - cy) * c
        val h = len / 2
        return when (kind) {
            Kind.RULER -> abs(lx) <= h && abs(ly) <= wid / 2
            Kind.SET_SQUARE -> ly <= 0f && ly >= -h && abs(lx) <= h + ly
            Kind.NONE -> false
        }
    }

    /** Nächste Kante zum Punkt innerhalb [maxDist], als Index, sonst -1. */
    fun nearestEdge(x: Float, y: Float, maxDist: Float): Int {
        var best = -1; var bd = maxDist
        edges().forEachIndexed { i, e ->
            val d = Stroke.segDist(x, y, e[0], e[1], e[2], e[3])
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    /** Kante für einen Strich, der bei (x,y) beginnt: liegt der Stift auf dem Lineal (gegen die Kante gedrückt), immer die nächste. */
    fun snapEdge(x: Float, y: Float, maxDist: Float): Int =
        if (contains(x, y)) nearestEdge(x, y, Float.MAX_VALUE) else nearestEdge(x, y, maxDist)

    /** Punkt auf die Kante [i] projizieren (unbegrenzte Gerade, damit man über das Ende hinaus zeichnen kann). */
    fun project(i: Int, x: Float, y: Float): Pair<Float, Float> {
        val e = edges().getOrNull(i) ?: return x to y
        val dx = e[2] - e[0]; val dy = e[3] - e[1]
        val l2 = dx * dx + dy * dy
        if (l2 == 0f) return x to y
        val t = ((x - e[0]) * dx + (y - e[1]) * dy) / l2
        return (e[0] + t * dx) to (e[1] + t * dy)
    }

    /** Winkel in Grad (0–180), wie man ihn abliest. */
    fun degrees(): Int = ((Math.toDegrees(ang.toDouble()) % 180 + 180) % 180).toInt()

    /** Auf 0/15/30/45/…° einrasten, wenn man nah dran ist. */
    fun snapAngle() {
        val d = Math.toDegrees(ang.toDouble())
        val sn = Math.round(d / 15.0) * 15.0
        if (abs(d - sn) < 2.0) ang = Math.toRadians(sn).toFloat()
    }
}
