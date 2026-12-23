package de.belm.pdfcanvas

import com.tom_roush.pdfbox.text.TextPosition
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Rechteck (x0, y0, x1, y1) des Zeichens [t], wie die Seite angezeigt wird: Textrichtung und /Rotate der Seite eingerechnet.
 * Die DirAdj-Werte von PDFBox gelten nur in Leserichtung – bei quer stehendem Text lägen sie neben der Schrift.
 * [up]/[down]: Höhe über und unter der Grundlinie; [from]..[to]: Anteil der Breite (Ligaturen).
 */
internal fun displayRect(t: TextPosition, up: Float, down: Float, from: Float = 0f, to: Float = 1f): FloatArray? {
    val m = t.textMatrix
    val n = hypot(m.scaleX, m.shearY).takeIf { it > 0f } ?: return null
    val ux = m.scaleX / n; val uy = m.shearY / n   // Schreibrichtung; (-uy, ux) zeigt nach oben
    val r = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
    for (a in floatArrayOf(from * t.widthDirAdj, to * t.widthDirAdj)) for (b in floatArrayOf(-down, up)) {
        val x = m.translateX + ux * a - uy * b; val y = m.translateY + uy * a + ux * b
        val (dx, dy) = when (t.rotation.toInt()) { 90 -> y to x; 180 -> t.pageWidth - x to y; 270 -> t.pageHeight - y to t.pageWidth - x; else -> x to t.pageHeight - y }
        r[0] = min(r[0], dx); r[1] = min(r[1], dy); r[2] = max(r[2], dx); r[3] = max(r[3], dy)
    }
    return r
}
