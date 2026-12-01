package de.belm.pdfcanvas

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

// Abdeckband zum Lernen (wie bei GoodNotes/Notability): ein deckendes Band über der Antwort,
// antippen deckt auf und wieder zu. Gespeichert als Strich mit zwei Punkten (Anfang, Ende) und der
// Bandhöhe als Breite – Radierer, Auswahl, Verschieben und Export funktionieren dadurch ohne Sonderfälle.

private val tapeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
private val tapeLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
private val tapePath = android.graphics.Path()

/** Band von (x0, y0) nach (x1, y1); waagerecht/senkrecht/45° rastet ein. */
internal fun DocumentView.buildTape(c: Stroke, x0: Float, y0: Float, x1in: Float, y1in: Float) {
    var x1 = x1in; var y1 = y1in
    val len = hypot(x1 - x0, y1 - y0)
    if (len > 0f) {
        val a = atan2(y1 - y0, x1 - x0)
        val step = (PI / 4).toFloat()
        val snapped = (a / step).roundToInt() * step
        if (abs(a - snapped) < 0.12f) { x1 = x0 + len * cos(snapped); y1 = y0 + len * sin(snapped) }
    }
    c.clear()
    val w = cfg.tape.widthPt
    c.add(x0, y0, w); c.add(x1, y1, w)
}

/**
 * Band zeichnen. Abgedeckt je nach Stil: Washi-Klebeband (matt, feine Schrägstreifen, Zickzack-Schnitt) oder
 * Haftnotiz (Pastell, Eselsohr oben rechts); beide mit weichem Schatten. Aufgedeckt nur ein zarter, gestrichelter Umriss.
 */
internal fun DocumentView.drawTape(c: Canvas, s: Stroke, open: Boolean) {
    val w = s.w(0).coerceAtLeast(1f)
    val x0 = s.x(0); val y0 = s.y(0)
    val x1 = if (s.n > 1) s.x(s.n - 1) else x0 + 0.01f
    val y1 = if (s.n > 1) s.y(s.n - 1) else y0
    val len = hypot(x1 - x0, y1 - y0)
    val ang = Math.toDegrees(atan2(y1 - y0, x1 - x0).toDouble()).toFloat()
    val h = w / 2
    // etwas über die Enden hinaus, damit der erste und letzte Buchstabe sicher verdeckt sind
    val pad = h * 0.35f
    val sticky = cfg.tapeStyle == 1
    var col = s.color or 0xFF000000.toInt()
    if (sticky) col = blend(col, 0xFFFFFFFF.toInt(), 0.35f)      // Haftnotiz: pastellig
    if (Ui.eink) col = if (Ui.einkColor) Ui.einkInk(col) else 0xFF8C8C8C.toInt()
    c.save()
    c.translate(x0, y0)
    c.rotate(ang)
    tapePath.rewind()
    val l = -pad; val r = len + pad
    if (sticky) {
        tapePath.addRect(l, -h, r, h, android.graphics.Path.Direction.CW)
    } else {
        // Zickzack-Schnitt an beiden Enden (wie mit der Zackenschere)
        val teeth = 6; val tz = h * 0.16f
        tapePath.moveTo(l, -h); tapePath.lineTo(r, -h)
        for (k in 1..teeth) tapePath.lineTo(r + if (k % 2 == 1) tz else 0f, -h + 2 * h * k / teeth)
        tapePath.lineTo(l, h)
        for (k in teeth - 1 downTo 0) tapePath.lineTo(l - if (k % 2 == 1) tz else 0f, -h + 2 * h * k / teeth)
        tapePath.close()
    }
    if (open) {
        tapeFill.color = (col and 0xFFFFFF) or 0x22000000
        c.drawPath(tapePath, tapeFill)
        tapeLine.color = (col and 0xFFFFFF) or 0x99000000.toInt()
        tapeLine.strokeWidth = (w * 0.05f).coerceIn(0.4f, 1.2f)
        tapeLine.pathEffect = DashPathEffect(floatArrayOf(w * 0.18f, w * 0.12f), 0f)
        c.drawPath(tapePath, tapeLine)
        tapeLine.pathEffect = null
        c.restore(); return
    }
    // weicher Schatten: zwei leicht versetzte, sehr blasse Lagen
    val off = (w * 0.06f).coerceIn(0.4f, 2.5f)
    tapeFill.color = 0x14000000
    c.save(); c.translate(off * 0.6f, off * 1.6f); c.drawPath(tapePath, tapeFill); c.restore()
    c.save(); c.translate(off * 0.3f, off * 0.8f); c.drawPath(tapePath, tapeFill); c.restore()
    tapeFill.color = col
    c.drawPath(tapePath, tapeFill)
    if (sticky) {
        // Eselsohr: Ecke oben rechts umgeklappt
        val f = h * 0.7f
        tapePath.rewind(); tapePath.moveTo(r - f, -h); tapePath.lineTo(r, -h + f); tapePath.lineTo(r - f, -h + f); tapePath.close()
        tapeFill.color = blend(col, 0xFF000000.toInt(), 0.12f)
        c.drawPath(tapePath, tapeFill)
        tapePath.rewind(); tapePath.moveTo(r - f, -h); tapePath.lineTo(r, -h); tapePath.lineTo(r, -h + f); tapePath.close()
        tapeFill.color = 0xFFFFFFFF.toInt()
        c.drawPath(tapePath, tapeFill)
    } else {
        // feine helle Schrägstreifen, nur innerhalb des Bands
        c.save(); c.clipPath(tapePath)
        tapeLine.color = blend(col, 0xFFFFFFFF.toInt(), 0.16f)
        tapeLine.strokeWidth = w * 0.11f
        val step = w * 0.3f
        var x = l - 2 * h
        while (x < r + 2 * h) { c.drawLine(x, h, x + 2 * h, -h, tapeLine); x += step }
        c.restore()
    }
    c.restore()
}

private fun blend(a: Int, b: Int, t: Float): Int {
    fun ch(sh: Int) = (((a shr sh) and 0xFF) * (1 - t) + ((b shr sh) and 0xFF) * t).toInt() shl sh
    return 0xFF000000.toInt() or ch(16) or ch(8) or ch(0)
}

/** Abdeckband unter dem Bildschirmpunkt auf- bzw. zudecken. false = keins getroffen. */
internal fun DocumentView.toggleTapeAt(sx: Float, sy: Float): Boolean {
    val d = doc ?: return false
    val p = pageAtScreen(sx, sy)
    if (p < 0) return false
    val pg = d.peek(pid(p)) ?: return false
    val x = localX(sx, p); val y = localY(sy, p)
    val tol = 4 * density / scale
    val hit = pg.strokes.lastOrNull { it.tool == Tool.TAPE && it.hit(x, y, tol) } ?: return false
    if (!tapeOpen.remove(hit)) tapeOpen.add(hit)
    pictures.remove(pid(p))
    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    invalidate()
    return true
}

/** Alle Bänder dieser PDF auf- oder zudecken; Anzahl der Bänder. */
internal fun DocumentView.setAllTapes(open: Boolean): Int {
    val d = doc ?: return 0
    var n = 0
    for (i in 0 until pageCount) {
        val pg = d.peek(pid(i)) ?: continue
        var any = false
        for (st in pg.strokes) if (st.tool == Tool.TAPE) { n++; any = true; if (open) tapeOpen.add(st) else tapeOpen.remove(st) }
        if (any) pictures.remove(pid(i))
    }
    invalidate()
    return n
}
