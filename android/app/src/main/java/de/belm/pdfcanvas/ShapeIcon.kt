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
