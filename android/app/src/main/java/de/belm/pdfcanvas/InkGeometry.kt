package de.belm.pdfcanvas

import kotlin.math.max

/** Wellenlinie unter einem Zeilen-Rechteck (x0, x1, Unterkante y1, Zeilenhöhe h) – gleich in App und Export. */
internal inline fun wavyPoints(x0: Float, x1: Float, y1: Float, h: Float, pt: (Float, Float) -> Unit) {
    val amp = max(h * 0.06f, 0.6f)
    val y = y1 - amp
    // runde Welle (Sinus, 10 Punkte je Welle) statt Zickzack
    val period = amp * 5f
    val steps = max(10, kotlin.math.ceil((x1 - x0) / period * 10f).toInt())
    for (i in 0..steps) { val x = x0 + (x1 - x0) * i / steps; pt(x, y - amp * kotlin.math.sin((x - x0) / period * 2f * Math.PI.toFloat())) }
}

/** Strich- und Lückenlänge (Seiten-Punkte) für gestrichelte Formen – gleich in App und Export. */
internal fun dashIntervals(w: Float) = floatArrayOf(maxOf(4f * w, 3f), maxOf(3f * w, 2f))

/** Punkt im gefüllten Rechteck bzw. in der gefüllten Ellipse (Antippen der Fläche wählt die Form aus, nicht nur der Rand); [hollowToo]: auch ohne Füllung (Tippen im Formen-Werkzeug). */
internal fun insideFilled(st: Stroke, x: Float, y: Float, hollowToo: Boolean = false): Boolean {
    if (st.fill == 0 && !hollowToo) return false
    return when (st.shape) {
        Shape.RECT -> x >= st.minX && x <= st.maxX && y >= st.minY && y <= st.maxY
        Shape.ELLIPSE -> {
            val rx = (st.maxX - st.minX) / 2f; val ry = (st.maxY - st.minY) / 2f
            rx > 0f && ry > 0f && ((x - st.minX - rx) / rx).let { it * it } + ((y - st.minY - ry) / ry).let { it * it } <= 1f
        }
        else -> false
    }
}
