package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Geometrie aller Formen und Schaltzeichen (DIN EN 60617-Stil, wie in deutschen ET-Skripten).
 * Alles wird als Polylinie in einen [Stroke] geschrieben (Teilpfade über [Stroke.lift]).
 *
 * Schaltzeichen werden von Anschluss A nach Anschluss B aufgezogen: das Bauteil sitzt
 * mittig, die Zuleitungen gehen bis zu den Anschlüssen. Größe des Bauteils skaliert mit
 * der Strichbreite, nicht mit der Länge – so passen sie zueinander.
 */
object Shapes {
    /** Abstand der Teilstriche auf Achsen in mm; 0 = keine. */
    @Volatile var tickMm = 5f


    fun build(c: Stroke, kind: Shape, x0: Float, y0: Float, x1: Float, y1: Float, w: Float) {
        c.clear()
        when (kind) {
            Shape.LINE, Shape.WIRE -> { c.add(x0, y0, w); c.add(x1, y1, w) }
            Shape.ARROW -> { c.add(x0, y0, w); c.add(x1, y1, w); arrowHead(c, x0, y0, x1, y1, w) }
            Shape.RECT -> { c.add(x0, y0, w); c.add(x1, y0, w); c.add(x1, y1, w); c.add(x0, y1, w); c.add(x0, y0, w) }
            Shape.ELLIPSE -> ellipse(c, (x0 + x1) / 2, (y0 + y1) / 2, abs(x1 - x0) / 2, abs(y1 - y0) / 2, w)
            Shape.AXES -> axes(c, x0, y0, x1, y1, w, cross = false)
            Shape.AXES4 -> axes(c, x0, y0, x1, y1, w, cross = true)
            else -> circuit(c, kind, x0, y0, x1, y1, w)
        }
    }

    private fun arrowHead(c: Stroke, x0: Float, y0: Float, x1: Float, y1: Float, w: Float) {
        if (hypot(x1 - x0, y1 - y0) < 2f) return
        val a = atan2(y1 - y0, x1 - x0)
        val hl = max(7f, w * 5f)
        val spread = 0.45f
        c.lift()
        c.add(x1 - hl * cos(a - spread), y1 - hl * sin(a - spread), w)
        c.add(x1, y1, w)
        c.add(x1 - hl * cos(a + spread), y1 - hl * sin(a + spread), w)
    }

    private fun ellipse(c: Stroke, cx: Float, cy: Float, rx: Float, ry: Float, w: Float, n: Int = 72) {
        for (k in 0..n) {
            val t = (2 * PI * k / n).toFloat()
            c.add(cx + rx * cos(t), cy + ry * sin(t), w)
        }
    }

    /**
     * Achsen: Aufziehen von links oben nach rechts unten.
     * [cross] = false: Ursprung unten links (1. Quadrant, Kennlinien, Bode).
     * [cross] = true: Ursprung in der Mitte (Zeigerdiagramm).
     * Teilstriche alle 5 mm.
     */
    private fun axes(c: Stroke, ax: Float, ay: Float, bx: Float, by: Float, w: Float, cross: Boolean) {
        val l = min(ax, bx); val r = max(ax, bx); val t = min(ay, by); val b = max(ay, by)
        if (r - l < 2f || b - t < 2f) { c.add(ax, ay, w); c.add(bx, by, w); return }
        val ox = if (cross) (l + r) / 2 else l
        val oy = if (cross) (t + b) / 2 else b
        axesAt(c, ox, oy, l, r, t, b, w)
    }

    /** Achsen um den Ursprung (ox, oy), x von [l] bis [r], y von [t] bis [b] – jedes Ende einzeln verschiebbar. */
    fun axesAt(c: Stroke, ox: Float, oy: Float, l: Float, r: Float, t: Float, b: Float, w: Float) {
        c.clear()
        // x-Achse
        c.add(l, oy, w); c.add(r, oy, w); arrowHead(c, l, oy, r, oy, w)
        c.lift()
        // y-Achse
        c.add(ox, b, w); c.add(ox, t, w); arrowHead(c, ox, b, ox, t, w)
        if (tickMm <= 0f) return
        val tick = tickMm * MM
        val tl = max(2.5f, w * 2.5f)
        val tw = w * 0.7f
        var x = ox + tick
        while (x < r - tick * 0.8f) { c.lift(); c.add(x, oy - tl, tw); c.add(x, oy + tl, tw); x += tick }
        x = ox - tick
        while (x > l + 1f) { c.lift(); c.add(x, oy - tl, tw); c.add(x, oy + tl, tw); x -= tick }
        var y = oy - tick
        while (y > t + tick * 0.8f) { c.lift(); c.add(ox - tl, y, tw); c.add(ox + tl, y, tw); y -= tick }
        y = oy + tick
        while (y < b - 1f) { c.lift(); c.add(ox - tl, y, tw); c.add(ox + tl, y, tw); y += tick }
    }

    private fun circuit(c: Stroke, kind: Shape, x0: Float, y0: Float, x1: Float, y1: Float, w: Float) {
        val len = hypot(x1 - x0, y1 - y0)
        if (kind == Shape.NODE) { c.add(x0, y0, max(w * 4f, 3f)); return }
        if (len < 1f) { c.add(x0, y0, w); return }
        // lokales Koordinatensystem: u entlang A->B, v senkrecht
        val ux = (x1 - x0) / len; val uy = (y1 - y0) / len
        val vx = -uy; val vy = ux
        fun P(a: Float, b: Float) = floatArrayOf(x0 + ux * a + vx * b, y0 + uy * a + vy * b)
        fun add(a: Float, b: Float) { val p = P(a, b); c.add(p[0], p[1], w) }
        fun line(a0: Float, b0: Float, a1: Float, b1: Float) { c.lift(); add(a0, b0); add(a1, b1) }

        // Bauteilgröße: an der Strichbreite orientiert, aber nie länger als die Strecke
        val body = min(max(w * 22f, 24f), len * 0.8f)
        val m = len / 2
        val s = m - body / 2; val e = m + body / 2

        when (kind) {
            Shape.GROUND -> {
                // Stiel von A Richtung B, dann drei kürzer werdende Querstriche
                val stem = min(len, max(w * 8f, 10f))
                add(0f, 0f); add(stem, 0f)
                val h = body * 0.45f
                line(stem, -h, stem, h)
                line(stem + h * 0.35f, -h * 0.65f, stem + h * 0.35f, h * 0.65f)
                line(stem + h * 0.7f, -h * 0.3f, stem + h * 0.7f, h * 0.3f)
            }
            Shape.RESISTOR -> {
                val h = body * 0.18f
                add(0f, 0f); add(s, 0f)
                c.lift(); add(s, -h); add(e, -h); add(e, h); add(s, h); add(s, -h)
                line(e, 0f, len, 0f)
            }
            Shape.INDUCTOR -> {
                // DIN: gefülltes Rechteck (Umriss + dicke Füllung)
                val h = body * 0.18f
                add(0f, 0f); add(s, 0f)
                c.lift(); add(s, -h); add(e, -h); add(e, h); add(s, h); add(s, -h)
                val fill = 2 * h
                c.lift()
                val p0 = P(s + h, 0f); val p1 = P(e - h, 0f)
                c.add(p0[0], p0[1], fill); c.add(p1[0], p1[1], fill)
                line(e, 0f, len, 0f)
            }
            Shape.CAPACITOR -> {
                val g = body * 0.16f; val h = body * 0.38f
                add(0f, 0f); add(m - g / 2, 0f)
                line(m - g / 2, -h, m - g / 2, h)
                line(m + g / 2, -h, m + g / 2, h)
                line(m + g / 2, 0f, len, 0f)
            }
            Shape.DIODE -> {
                val h = body * 0.3f
                val ds = m - h; val de = m + h
                add(0f, 0f); add(ds, 0f)
                // Dreieck zeigt in Durchlassrichtung A -> B
                c.lift(); add(ds, -h); add(de, 0f); add(ds, h); add(ds, -h)
                line(de, -h, de, h)
                line(de, 0f, len, 0f)
            }
            Shape.VSOURCE, Shape.ISOURCE -> {
                val r = body * 0.3f
                add(0f, 0f); add(m - r, 0f)
                c.lift()
                for (k in 0..48) {
                    val t = (2 * PI * k / 48).toFloat()
                    add(m + r * cos(t), r * sin(t))
                }
                // DIN: Spannungsquelle = Strich durch den Kreis in Leitungsrichtung,
                //      Stromquelle = Strich quer zur Leitung
                if (kind == Shape.VSOURCE) line(m - r, 0f, m + r, 0f) else line(m, -r, m, r)
                line(m + r, 0f, len, 0f)
            }
            else -> { add(0f, 0f); add(len, 0f) }
        }
    }

    /** Darf eine Form einrasten (0°/45°/90°)? */
    fun snaps(k: Shape) = k == Shape.LINE || k == Shape.ARROW || k.circuit
}

/** Mini-Vorschau einer Form für das Formen-Panel – benutzt dieselbe Geometrie wie die Seite. */
class ShapeIcon(context: Context, var kind: Shape) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    var color = Ui.TEXT
        set(v) { field = v; invalidate() }
    /** Füllfarbe (mit Durchsichtigkeit) geschlossener Formen; 0 = keine. */
    var fill = 0
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Gestrichelt zeichnen (wie die gewählte Einstellung). */
    var dash = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private val dashPath = android.graphics.Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fillPath = android.graphics.Path()
    private val s = Stroke(Tool.PEN, 0)

    override fun onDraw(cv: Canvas) = drawInto(cv, width.toFloat(), height.toFloat())

    /** Form in ein w×h großes Feld zeichnen; [lw] = Strichbreite (Standard: wie im Formen-Panel). */
    fun drawInto(cv: Canvas, w: Float, h: Float, lw: Float = 1.6f * resources.displayMetrics.density * (w / (44f * resources.displayMetrics.density))) {
        val pad = w * 0.16f
        if (kind == Shape.AXES || kind == Shape.AXES4) {
            // Achsen als Symbol selbst zeichnen: kleiner und dünner, ohne Teilstriche (die echten wären hier ein dicker Klumpen)
            paint.color = color; paint.strokeWidth = lw * 0.7f
            paint.pathEffect = if (dash) android.graphics.DashPathEffect(floatArrayOf(lw * 2f, lw * 1.6f), 0f) else null
            val p = w * 0.24f; val a = w * 0.09f
            val ox = if (kind == Shape.AXES4) w / 2 else p; val oy = if (kind == Shape.AXES4) h / 2 else h - p
            cv.drawLine(if (kind == Shape.AXES4) p else ox, oy, w - p, oy, paint)
            cv.drawLine(ox, if (kind == Shape.AXES4) h - p else oy, ox, p, paint)
            cv.drawLine(w - p - a, oy - a * 0.7f, w - p, oy, paint); cv.drawLine(w - p - a, oy + a * 0.7f, w - p, oy, paint)
            cv.drawLine(ox - a * 0.7f, p + a, ox, p, paint); cv.drawLine(ox + a * 0.7f, p + a, ox, p, paint)
            paint.pathEffect = null
            return
        }
        // Schaltzeichen in „Seitengröße“ bauen und dann einpassen
        when {
            kind == Shape.NODE -> Shapes.build(s, kind, w / 2, h / 2, w / 2, h / 2, lw * 1.2f)
            kind == Shape.GROUND -> Shapes.build(s, kind, w / 2, pad, w / 2, h - pad, lw)
            kind.circuit -> Shapes.build(s, kind, pad * 0.5f, h / 2, w - pad * 0.5f, h / 2, lw * 0.75f)
            kind == Shape.LINE || kind == Shape.ARROW -> Shapes.build(s, kind, pad, h - pad, w - pad, pad, lw)
            else -> Shapes.build(s, kind, pad, pad, w - pad, h - pad, lw * 0.8f)
        }
        if (fill != 0 && kind.closed && s.n > 2) {
            fillPath.rewind(); fillPath.moveTo(s.x(0), s.y(0))
            for (k in 1 until s.n) fillPath.lineTo(s.x(k), s.y(k))
            fillPath.close()
            fillPaint.color = fill
            cv.drawPath(fillPath, fillPaint)
        }
        paint.color = color
        if (dash && s.n > 1) {
            // ein Pfad, damit die Striche über die Teilstücke durchlaufen
            dashPath.rewind(); dashPath.moveTo(s.x(0), s.y(0))
            for (i in 0 until s.n - 1) if (s.seg(i)) dashPath.lineTo(s.x(i + 1), s.y(i + 1)) else dashPath.moveTo(s.x(i + 1), s.y(i + 1))
            paint.strokeWidth = s.w(0)
            paint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(maxOf(3f * s.w(0), 3f), maxOf(2.5f * s.w(0), 2.5f)), 0f)
            cv.drawPath(dashPath, paint)
            paint.pathEffect = null
            return
        }
        for (i in 0 until s.n) {
            if (i < s.n - 1 && s.seg(i)) {
                paint.strokeWidth = (s.w(i) + s.w(i + 1)) / 2
                cv.drawLine(s.x(i), s.y(i), s.x(i + 1), s.y(i + 1), paint)
            } else if (s.n == 1) {
                paint.style = Paint.Style.FILL
                cv.drawCircle(s.x(0), s.y(0), s.w(0) / 2, paint)
                paint.style = Paint.Style.STROKE
            }
        }
    }
}
