package de.belm.pdfcanvas

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Picture
import android.graphics.RectF
import android.os.SystemClock
import de.belm.pdfcanvas.DocumentView.Companion.CELL_PAD_PX
import de.belm.pdfcanvas.DocumentView.Companion.CELL_PT
import de.belm.pdfcanvas.DocumentView.Companion.CODE_BG
import de.belm.pdfcanvas.DocumentView.Companion.INK_REACH
import de.belm.pdfcanvas.DocumentView.Companion.LAYER_MAX
import de.belm.pdfcanvas.DocumentView.Companion.MARKER_ALPHA
import de.belm.pdfcanvas.DocumentView.Companion.MAX_BASE_PX
import de.belm.pdfcanvas.DocumentView.Companion.MAX_TILE_SCALE
import de.belm.pdfcanvas.DocumentView.InkNode
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

// DocumentView: Zeichnen – Papier-Muster, Bilder, Lineal, Notizen-Ebenen und scharfe Kacheln.

internal fun DocumentView.drawRuler(c: Canvas) {
    if (ruler.kind == Ruler.Kind.NONE) return
    val e = ruler.edges()
    tmpPath.rewind()
    if (ruler.kind == Ruler.Kind.RULER) {
        tmpPath.moveTo(e[0][0], e[0][1]); tmpPath.lineTo(e[0][2], e[0][3]); tmpPath.lineTo(e[1][2], e[1][3]); tmpPath.lineTo(e[1][0], e[1][1]); tmpPath.close()
    } else {
        tmpPath.moveTo(e[0][0], e[0][1]); tmpPath.lineTo(e[0][2], e[0][3]); tmpPath.lineTo(e[1][2], e[1][3]); tmpPath.close()
    }
    val acc = if (night) Ui.ACCENT else Ui.ACCENT_ON_PAPER
    rulerFill.color = (acc and 0xFFFFFF) or (if (night) 0x33000000 else 0x2E000000)
    c.drawPath(tmpPath, rulerFill)
    rulerLine.color = (acc and 0xFFFFFF) or 0xCC000000.toInt(); rulerLine.strokeWidth = 1.2f / scale
    c.drawPath(tmpPath, rulerLine)
    // mm-Teilung: Lineal an beiden Kanten, Geodreieck an der Grundlinie und den beiden Schenkeln (0 an der Spitze)
    val ca = cos(ruler.ang); val sa = sin(ruler.ang)
    val cenX = if (ruler.kind == Ruler.Kind.RULER) ruler.cx else ruler.cx + ruler.len / 6f * sa
    val cenY = if (ruler.kind == Ruler.Kind.RULER) ruler.cy else ruler.cy - ruler.len / 6f * ca
    rulerLine.strokeWidth = 0.8f / scale
    rulerText.color = acc; rulerText.textSize = 11f * density / scale
    fun scaleOn(m: FloatArray, fromStart: Boolean) {
        val sx = if (fromStart) m[0] else m[2]; val sy = if (fromStart) m[1] else m[3]
        val ex = if (fromStart) m[2] else m[0]; val ey = if (fromStart) m[3] else m[1]
        val el = hypot(ex - sx, ey - sy)
        if (el < 1f) return
        val ux = (ex - sx) / el; val uy = (ey - sy) / el
        var nx = -uy; var ny = ux
        // Teilstriche zeigen ins Innere der Form
        if ((cenX - (sx + ex) / 2) * nx + (cenY - (sy + ey) / 2) * ny < 0) { nx = -nx; ny = -ny }
        val nMm = (el / MM).toInt()
        for (k in 0..nMm) {
            val t = k * MM
            if (k % 10 != 0 && scale * MM < 3f) continue
            val l = when { k % 10 == 0 -> 5f * MM; k % 5 == 0 -> 3.5f * MM; else -> 2f * MM }
            val x0 = sx + ux * t; val y0 = sy + uy * t
            c.drawLine(x0, y0, x0 + nx * l, y0 + ny * l, rulerLine)
            if (k % 10 == 0 && k > 0 && k + 5 < nMm) {
                val txt = (k / 10).toString()
                c.save(); c.translate(x0 + nx * 8.5f * MM, y0 + ny * 8.5f * MM); c.rotate(Math.toDegrees(ruler.ang.toDouble()).toFloat())
                c.drawText(txt, -rulerText.measureText(txt) / 2, rulerText.textSize / 3, rulerText); c.restore()
            }
        }
    }
    if (ruler.kind == Ruler.Kind.RULER) { scaleOn(e[0], true); scaleOn(e[1], true) }
    else { scaleOn(e[0], true); scaleOn(e[1], false); scaleOn(e[2], true) }
    val m = e[0]
    val dx = (m[2] - m[0]) / ruler.len; val dy = (m[3] - m[1]) / ruler.len
    val nx = -dy; val ny = dx
    // Winkelanzeige in der Mitte
    val label = "${ruler.degrees()}°"
    rulerText.textSize = 15f * density / scale
    val lx = ruler.cx - nx * (if (ruler.kind == Ruler.Kind.RULER) 0f else -18f * MM)
    val ly = ruler.cy - ny * (if (ruler.kind == Ruler.Kind.RULER) 0f else -18f * MM)
    c.drawText(label, lx - rulerText.measureText(label) / 2, ly + rulerText.textSize / 3, rulerText)
    drawRulerLength(c, acc)
}

/** Beim Zeichnen am Lineal entlang: Länge der Linie bis jetzt („87 mm“ / „12,4 cm“) am Ende des Strichs. */
private fun DocumentView.drawRulerLength(c: Canvas, acc: Int) {
    val st = cur ?: return
    if (rulerEdge < 0 || st.n < 2 || inkPage !in lefts.indices) return
    val x0 = lefts[inkPage] + st.x(0); val y0 = tops[inkPage] + st.y(0)
    val x1 = lefts[inkPage] + st.x(st.n - 1); val y1 = tops[inkPage] + st.y(st.n - 1)
    val mm = hypot(x1 - x0, y1 - y0) / MM
    if (mm < 1f) return
    val txt = if (mm >= 100f) String.format(L.locale, "%.1f cm", mm / 10f) else String.format(L.locale, "%.0f mm", mm)
    rulerText.textSize = 14f * density / scale
    val tw = rulerText.measureText(txt); val pad = 6f * density / scale
    // neben das Strichende, weg von der Hand
    val ox = x1 + (if (x1 >= x0) 14f else -14f - tw - 2 * pad) * density / scale
    val oy = y1 - 22f * density / scale
    rulerFill.color = if (night) 0xE61E1F22.toInt() else 0xE6FFFFFF.toInt()
    c.drawRoundRect(ox, oy - rulerText.textSize, ox + tw + 2 * pad, oy + pad, pad, pad, rulerFill)
    rulerText.color = acc
    c.drawText(txt, ox + pad, oy, rulerText)
}

internal fun DocumentView.dashes() {
    if (dashScale == scale) return
    dashScale = scale
    sepDash = DashPathEffect(floatArrayOf(5f / scale, 4f / scale), 0f)
    selDash = DashPathEffect(floatArrayOf(6f / scale, 4f / scale), 0f)
    draftDash = DashPathEffect(floatArrayOf(5f / scale, 3f / scale), 0f)
}

/** Muster des Papiers im Rechteck [r] (Seiten-Koordinaten). Raster am Original-Ursprung ausgerichtet. */
internal fun DocumentView.drawPattern(c: Canvas, paper: Paper, r: RectF) {
    val sp = paper.spacingPt
    if (paper.pattern == Pattern.PLAIN || sp <= 0f) return
    // zu fein zum Sehen -> weglassen (sonst nur graues Rauschen)
    if (scale * sp < 4f && paper.pattern != Pattern.MM) return
    gridPaint.color = if (night) 0x33FFFFFF else paper.lineColor
    gridPaint.strokeWidth = 0f
    fun first(a: Float, step: Float) = (kotlin.math.floor(a / step) + 1) * step
    when (paper.pattern) {
        Pattern.GRID -> {
            var x = first(r.left, sp); while (x < r.right) { c.drawLine(x, r.top, x, r.bottom, gridPaint); x += sp }
            var y = first(r.top, sp); while (y < r.bottom) { c.drawLine(r.left, y, r.right, y, gridPaint); y += sp }
        }
        Pattern.LINES -> {
            var y = first(r.top, sp); while (y < r.bottom) { c.drawLine(r.left, y, r.right, y, gridPaint); y += sp }
        }
        Pattern.DOTS -> {
            dotPaint.color = gridPaint.color
            val rad = max(0.45f, 0.7f / scale)
            var y = first(r.top, sp)
            while (y < r.bottom) { var x = first(r.left, sp); while (x < r.right) { c.drawCircle(x, y, rad, dotPaint); x += sp }; y += sp }
        }
        Pattern.MM -> {
            // Millimeterpapier: 1 mm fein, 5 mm mittel, 10 mm kräftig
            val base = gridPaint.color
            for ((step, alpha) in listOf(MM to 0.35f, 5 * MM to 0.65f, 10 * MM to 1f)) {
                if (scale * step < 3f) continue
                gridPaint.color = (base and 0xFFFFFF) or (((base ushr 24) * alpha).toInt() shl 24)
                var x = first(r.left, step); while (x < r.right) { c.drawLine(x, r.top, x, r.bottom, gridPaint); x += step }
                var y = first(r.top, step); while (y < r.bottom) { c.drawLine(r.left, y, r.right, y, gridPaint); y += step }
            }
        }
        Pattern.PLAIN -> Unit
    }
}

/** Rand der Seite [i] füllen, jede Randseite mit ihrem Papier (links/rechts volle Höhe, wie im PDF-Export). */
internal fun DocumentView.drawMargins(c: Canvas, i: Int, e: RectF, ow: Float, h: Float, cached: Boolean) {
    val rs = arrayOf(RectF(e.left, e.top, 0f, e.bottom), RectF(0f, e.top, ow, 0f), RectF(ow, e.top, e.right, e.bottom), RectF(0f, h, ow, e.bottom))
    for (s in 0..3) {
        val r = rs[s]
        if (r.width() <= 0f || r.height() <= 0f) continue
        val mp = marginPaper(i, s)
        paperPaint.color = if (night) 0xFF1E1F22.toInt() else mp.bgColor
        c.drawRect(r, paperPaint)
        if (cached) drawPatternCached(c, mp, r) else drawPattern(c, mp, r)
    }
}

/**
 * Muster als fertige Display-Liste: Punktpapier hat Tausende Punkte je Seite – die nicht in jedem Bild neu aufnehmen
 * (beim Schieben/Schreiben). Neu nur bei anderem Papier, Ausschnitt, Zoom oder Nachtmodus.
 */
internal fun DocumentView.drawPatternCached(c: Canvas, paper: Paper, r: RectF) {
    if (!c.isHardwareAccelerated || paper.pattern == Pattern.PLAIN) { drawPattern(c, paper, r); return }
    // Zoom in groben Stufen im Schlüssel: beim Pinch-Zoom sonst jedes Bild ein Cache-Fehlgriff (Muster neu aufnehmen)
    val qs = Math.exp(Math.round(Math.log(scale.toDouble()) * 8) / 8.0).toFloat()
    val key = DocumentView.PatternKey(paper, r.left, r.top, r.right, r.bottom, qs, night)
    var n = patternNodes[key]
    // eine Weile nicht gezeichnete Display-Listen gibt das Grafiksystem frei – dann leer zurück: neu aufnehmen
    if (n == null || !n.hasDisplayList()) {
        // beim Zoomen entsteht je Bild ein neuer Schlüssel: Liste nicht endlos wachsen lassen
        // nur vergessen, nicht verwerfen: in diesem Bild schon gezeichnete Muster würden sonst leer bis zum nächsten Neuzeichnen
        if (patternNodes.size > 48) patternNodes.clear()
        val l = kotlin.math.floor(r.left).toInt(); val t = kotlin.math.floor(r.top).toInt()
        n = android.graphics.RenderNode("pattern").apply {
            setPosition(l, t, ceil(r.right).toInt() + 1, ceil(r.bottom).toInt() + 1)
            val rc = beginRecording()
            rc.translate(-l.toFloat(), -t.toFloat())
            drawPattern(rc, paper, r)
            endRecording()
        }
        patternNodes[key] = n
    }
    c.drawRenderNode(n)
}

internal fun DocumentView.drawImage(c: Canvas, im: ImageItem) {
    // Bilder laden im Hintergrund (nicht mitten im Bild von der Platte); nur der Ausschnitt braucht sie sofort
    val b = imageLoader?.invoke(im.file, syncImages)
    val r = im.bounds(tmpRect)
    // Platzhalter, solange das Bild lädt/fehlt: eigener Maler – selFill gehört der Auswahl und behält seine Deckkraft
    if (b == null) { hiPaint.color = (paperAccent and 0xFFFFFF) or 0x3C000000; hiPaint.blendMode = null; c.drawRect(r, hiPaint); return }
    imgPaint.colorFilter = if (night) invertFilter else if (Ui.eink) einkFilterNow() else null
    if (!im.cropped) { c.drawBitmap(b, null, r, imgPaint); return }
    imgSrc.set((im.cl * b.width).toInt(), (im.ct * b.height).toInt(), (im.cr * b.width).toInt(), (im.cb * b.height).toInt())
    c.drawBitmap(b, imgSrc, r, imgPaint)
}

internal fun DocumentView.drawLasso(c: Canvas) {
    tmpPath.rewind()
    tmpPath.moveTo(lasso[0], lasso[1])
    for (k in 1 until lassoN) tmpPath.lineTo(lasso[2 * k], lasso[2 * k + 1])
    lassoPaint.strokeWidth = 1.5f / scale
    lassoPaint.pathEffect = selDash
    c.drawPath(tmpPath, lassoPaint)
}

/** Art einer neuen Markierung mit dem aktiven Werkzeug: Fläche, gerade oder wellig unterstrichen. */
internal fun DocumentView.hiliteKind() = when {
    tool != Tool.UNDERLINE -> Highlight.HL_MARK
    cfg.underline.wavy -> Highlight.HL_WAVY
    else -> Highlight.HL_UNDER
}

/** Wellenlinie unter einem Zeilen-Rechteck (x0, x1, Unterkante y1, Zeilenhöhe h) – gleich in App und Export. */
internal inline fun wavyPoints(x0: Float, x1: Float, y1: Float, h: Float, pt: (Float, Float) -> Unit) {
    val amp = max(h * 0.06f, 0.6f)
    val y = y1 - amp
    // runde Welle (Sinus, 10 Punkte je Welle) statt Zickzack
    val period = amp * 5f
    val steps = max(10, kotlin.math.ceil((x1 - x0) / period * 10f).toInt())
    for (i in 0..steps) { val x = x0 + (x1 - x0) * i / steps; pt(x, y - amp * kotlin.math.sin((x - x0) / period * 2f * Math.PI.toFloat())) }
}

internal fun DocumentView.drawHiRects(c: Canvas, r: FloatArray, color: Int, kind: Int = Highlight.HL_MARK) {
    if (kind == Highlight.HL_WAVY) {
        hiPaint.color = if (Ui.eink) shownColor(color) else color; hiPaint.blendMode = null
        var k = 0
        while (k + 3 < r.size) {
            val h = r[k + 3] - r[k + 1]
            tmpPath.rewind()
            var first = true
            wavyPoints(r[k], r[k + 2], r[k + 3], h) { x, y -> if (first) { tmpPath.moveTo(x, y); first = false } else tmpPath.lineTo(x, y) }
            hiPaint.style = android.graphics.Paint.Style.STROKE; hiPaint.strokeWidth = max(h * 0.06f, 0.5f); hiPaint.strokeJoin = android.graphics.Paint.Join.ROUND; hiPaint.strokeCap = android.graphics.Paint.Cap.ROUND
            c.drawPath(tmpPath, hiPaint)
            hiPaint.style = android.graphics.Paint.Style.FILL
            k += 4
        }
        return
    }
    if (kind != Highlight.HL_MARK) {
        // Strich unter bzw. durch die Zeile, deckend
        hiPaint.color = if (Ui.eink) shownColor(color) else color; hiPaint.blendMode = null
        var k = 0
        while (k + 3 < r.size) {
            val h = r[k + 3] - r[k + 1]; val t = max(h * 0.07f, 0.5f)
            val y = if (kind == Highlight.HL_UNDER) r[k + 3] - t * 0.6f else r[k + 1] + h * 0.55f
            c.drawRect(r[k], y - t / 2, r[k + 2], y + t / 2, hiPaint); k += 4
        }
        return
    }
    hiPaint.color = if (Ui.eink) Ui.einkInk(color, light = true) else color
    hiPaint.alpha = MARKER_ALPHA
    hiPaint.blendMode = if (night) null else BlendMode.MULTIPLY
    var k = 0
    while (k + 3 < r.size) { c.drawRect(r[k], r[k + 1], r[k + 2], r[k + 3], hiPaint); k += 4 }
}

internal fun DocumentView.drawSearchRects(c: Canvas, r: FloatArray, focus: Boolean) {
    // E-Ink Schwarz-Weiß: Grau statt Gelb/Orange
    val mono = Ui.eink && !Ui.einkColor
    searchPaint.color = if (mono) (if (focus) 0x66000000 else 0x33000000) else if (focus) 0x80FF9800.toInt() else 0x45FFE14D
    searchBorderPaint.color = if (mono) 0xFF000000.toInt() else 0xFFE65100.toInt()
    searchBorderPaint.strokeWidth = 1.5f / scale
    val pad = 1.5f / scale
    var k = 0
    while (k + 3 < r.size) {
        c.drawRect(r[k] - pad, r[k + 1] - pad, r[k + 2] + pad, r[k + 3] + pad, searchPaint)
        if (focus) c.drawRect(r[k] - pad, r[k + 1] - pad, r[k + 2] + pad, r[k + 3] + pad, searchBorderPaint)
        k += 4
    }
}

internal fun DocumentView.basePxPerPt(): Float {
    val fit = fitScale().coerceAtLeast(0.5f)
    return min(fit, MAX_BASE_PX / maxOrigW)
}

/** Zoomstufe der Tinten-Ebenen: Faktor ~1,4 je Stufe, damit beim Zoomen nicht jedes Bild neu gerastert wird. */
internal fun DocumentView.inkLevel(): Float = 2f.pow(ceil(ln(scale.coerceAtLeast(0.05f)) / ln(2f) * 2f) / 2f)

/**
 * Tinte einer Seite (Canvas in Seiten-Koordinaten). Liegt als Kacheln vor ([DocumentView.InkCells]):
 * neu aufgebaut wird nur, was sich geändert hat ([DocumentView.inkDirty]) oder neu ins Bild kommt.
 */
internal fun DocumentView.drawInk(canvas: Canvas, i: Int, pg: PageInk) {
    val id = pid(i)
    var fr = fresh[id]
    val e = ext(i)
    if (!canvas.isHardwareAccelerated) {
        canvas.save(); canvas.translate(e.left, e.top); canvas.drawPicture(picture(i, pg)); canvas.restore()
        // picture() kann die Seite neu aufgenommen haben – dann stecken die frischen Striche schon drin (sonst doppelt)
        fresh[id]?.forEach { drawStroke(canvas, it) }
        return
    }
    val pic = picture(i, pg, record = false)
    var ic = inkCells[id]
    // Seite war im letzten Bild nicht zu sehen: Kacheln freigeben
    if (ic != null && frameNo - ic.seen > 1) { ic.discard(); ic = null }
    if (ic == null || ic.src !== pic) {
        // ganz geändert (Rückgängig, Seite bearbeitet …): Kacheln behalten, aber alle neu aufnehmen – in dieselben Ebenen
        val old = ic
        ic = DocumentView.InkCells(pic); inkCells[id] = ic
        old?.let { o -> ic.cells.putAll(o.cells); ic.cells.values.forEach { it.dirty = true } }
        // die neuen Kacheln enthalten die frischen Striche schon – sonst lägen sie doppelt (Marker doppelt deckend)
        fresh.remove(id); fr = null; freshNodes.remove(id)?.discard()
    }
    ic.seen = frameNo
    val want = inkLevel()
    val pxMax = LAYER_MAX / (CELL_PT + 2f * CELL_PAD_PX)
    // geänderter Bereich: diese Kacheln verwerfen; frische Striche kommen dabei mit hinein
    inkDirty.remove(id)?.let { d ->
        if (!fr.isNullOrEmpty()) {
            fr.forEach { d.union(it.minX, it.minY, it.maxX, it.maxY) }
            fresh.remove(id); fr = null; freshNodes.remove(id)?.discard()
        }
        // Strichbreite (Marker bis ~15 pt) mitnehmen
        d.inset(-INK_REACH, -INK_REACH)
        for (n in ic.cells.values) if (RectF.intersects(n.area, d)) n.dirty = true
    }
    // sichtbarer Teil der Seite (Seiten-Koordinaten)
    val vis = visArea.apply {
        set((0 - tx) / scale - lefts[i], (0 - ty) / scale - tops[i], (width - tx) / scale - lefts[i], (height - ty) / scale - tops[i])
        if (!intersect(e)) setEmpty()
    }
    val zooming = android.os.SystemClock.uptimeMillis() - zoomT < 250
    if (!vis.isEmpty) {
        val x0 = kotlin.math.floor(vis.left / CELL_PT).toInt(); val x1 = kotlin.math.floor((vis.right - 0.01f) / CELL_PT).toInt()
        val y0 = kotlin.math.floor(vis.top / CELL_PT).toInt(); val y1 = kotlin.math.floor((vis.bottom - 0.01f) / CELL_PT).toInt()
        val px = min(want, pxMax)
        for (cy in y0..y1) for (cx in x0..x1) {
            val cell = cellRect.apply { set(cx * CELL_PT, cy * CELL_PT, (cx + 1) * CELL_PT, (cy + 1) * CELL_PT) }
            if (!cell.intersect(e)) continue
            // Leinwand: Kacheln weit im Minus und Plus (je ±4096 Kacheln) ohne Überschneidung
            val key = (cy + 4096) * 8192 + (cx + 4096)
            var n = ic.cells[key]
            // auch: vom Grafiksystem freigegeben (eine Weile nicht gezeichnet) – sonst bliebe die Kachel leer
            val stale = n != null && (n.dirty || !n.node.hasDisplayList())
            val blurry = n != null && n.px != px
            if (n == null || stale || blurry && !zooming && cellBudget > 0) {
                if (n != null && !stale) cellBudget--
                // veraltete Kachel in alter Schärfe, solange gezoomt wird (gleiche Größe: Ebene bleibt)
                val cpx = if (stale && blurry && zooming) n!!.px else px
                // etwas Rand rundum: beim Strecken greift die Filterung so auf echte Nachbarpixel statt auf eine Kante
                val pad = CELL_PAD_PX / cpx
                val area = RectF(cell.left - pad, cell.top - pad, cell.right + pad, cell.bottom + pad)
                val old = n
                val split = !night && hasBack(pg, area)
                n = InkNode(pic, layerNode(cpx, area, old?.node) { c -> recordInk(c, i, pg, area, if (split) INK_FRONT else INK_ALL) }, cpx, area)
                n.back = if (split) multiplied(layerNode(cpx, area, old?.back) { c -> recordInk(c, i, pg, area, INK_BACK) })
                    else { old?.back?.discardDisplayList(); null }
                ic.cells[key] = n
            } else if (blurry) rebuildLater = true
            n.seen = frameNo
            canvas.save()
            canvas.clipRect(cell)
            drawLayer(canvas, n)
            canvas.restore()
        }
        // weggescrollte Kacheln (weit hineingezoomt) freigeben
        if (ic.cells.size > (x1 - x0 + 1) * (y1 - y0 + 1)) {
            val it = ic.cells.values.iterator()
            while (it.hasNext()) { val n = it.next(); if (frameNo - n.seen > 1) { n.discard(); it.remove() } }
        }
    }
    // frische Striche: eigene kleine Ebene, nur neu, wenn ein Strich dazukam
    if (!fr.isNullOrEmpty()) {
        var f = freshNodes[id]
        if (f == null || f.count != fr.size || f.src !== ic || frameNo - f.seen > 1 || !f.node.hasDisplayList()) {
            // nur so groß wie die frischen Striche (nicht die ganze Seite: Grafikspeicher)
            val fa = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
            fr.forEach { fa.union(it.minX - INK_REACH, it.minY - INK_REACH, it.maxX + INK_REACH, it.maxY + INK_REACH) }
            if (!fa.intersect(e)) fa.set(e.left, e.top, e.left + 1f, e.top + 1f)
            val px = min(want, LAYER_MAX / max(fa.width(), fa.height()).coerceAtLeast(1f))
            val list = fr
            val old = f
            val split = !night && list.any { it.tool == Tool.MARKER }
            f = InkNode(ic, layerNode(px, fa, old?.node) { c -> list.forEach { if (!split || it.tool != Tool.MARKER) drawStroke(c, it) } }, px, fa, fr.size)
            f.back = if (split) multiplied(layerNode(px, fa, old?.back) { c -> list.forEach { if (it.tool == Tool.MARKER) drawStroke(c, it) } })
                else { old?.back?.discardDisplayList(); null }
            freshNodes[id] = f
        }
        f.seen = frameNo
        drawLayer(canvas, f)
    }
    // veraltete Seiten (neu aufgebaut / weggescrollt) freigeben – weggescrollte gleich, nicht erst beim Wiederkommen (dann würden sie
    // ohnehin neu aufgenommen) und halten bis dahin Grafikspeicher
    val crowded = inkCells.size > pictures.size + 2
    val it = inkCells.entries.iterator()
    while (it.hasNext()) {
        val en = it.next()
        if (frameNo - en.value.seen > 1 || crowded && pictures[en.key] !== en.value.src) { en.value.discard(); freshNodes.remove(en.key)?.discard(); it.remove() }
    }
}

private val multiplyPaint = android.graphics.Paint().apply { blendMode = BlendMode.MULTIPLY }

/** Ebene abdunkelnd auf das Darunterliegende legen (Markierungen hinter der Schrift). */
internal fun multiplied(rn: android.graphics.RenderNode): android.graphics.RenderNode { rn.setUseCompositingLayer(true, multiplyPaint); return rn }

/** Liegt in [area] etwas, das abdunkelnd hinter die Schrift gehört (Markierungen, Textmarker)? */
internal fun hasBack(pg: PageInk, area: RectF): Boolean {
    val r = RectF(area).apply { inset(-INK_REACH, -INK_REACH) }
    if (pg.highlights.any { h -> if (h.kind != Highlight.HL_MARK) return@any false; var k = 0; var hit = false; while (!hit && k + 3 < h.rects.size) { hit = r.intersects(h.rects[k], h.rects[k + 1], h.rects[k + 2], h.rects[k + 3]); k += 4 }; hit }) return true
    return pg.strokes.any { it.tool == Tool.MARKER && !(it.maxX < r.left || it.minX > r.right || it.maxY < r.top || it.minY > r.bottom) }
}

internal const val INK_ALL = 0
internal const val INK_BACK = 1
internal const val INK_FRONT = 2

/** Ausschnitt [area] als fertiges Bild (px Pixel je Punkt) auf der Grafikkarte; [into]: vorhandene Ebene neu bespielen. */
internal inline fun DocumentView.layerNode(px: Float, area: RectF, into: android.graphics.RenderNode? = null, rec: (Canvas) -> Unit): android.graphics.RenderNode {
    val rn = into ?: android.graphics.RenderNode("ink")
    rn.setPosition(0, 0, ceil(area.width() * px).toInt().coerceAtLeast(1), ceil(area.height() * px).toInt().coerceAtLeast(1))
    val rc = rn.beginRecording()
    rc.scale(px, px)
    rc.translate(-area.left, -area.top)
    rec(rc)
    rn.endRecording()
    rn.setUseCompositingLayer(true, null)
    return rn
}

internal fun DocumentView.drawLayer(canvas: Canvas, n: InkNode) {
    canvas.save()
    canvas.translate(n.area.left, n.area.top)
    canvas.scale(1f / n.px, 1f / n.px)
    n.back?.let { canvas.drawRenderNode(it) }
    canvas.drawRenderNode(n.node)
    canvas.restore()
}

/**
 * Stand der Seiten-Tinte. Auf dem GPU-Weg nur ein Merker (die Tinte wird direkt in die RenderNode aufgenommen,
 * sonst würde sie zweimal aufbereitet); aufgezeichnet nur, wenn ohne Hardware gezeichnet wird.
 */
internal fun DocumentView.picture(i: Int, pg: PageInk, record: Boolean = true): Picture {
    val id = pid(i)
    pictures[id]?.let { if (!record || id !in unrecorded) return it }
    // neu aufgebaut: enthält auch alle bisher „frischen“ Striche
    fresh.remove(id)
    val p = Picture()
    if (record) {
        val e = ext(i)
        val pc = p.beginRecording(ceil(e.width()).toInt() + 1, ceil(e.height()).toInt() + 1)
        pc.translate(-e.left, -e.top)
        recordInk(pc, i, pg)
        p.endRecording()
        unrecorded.remove(id)
    } else unrecorded.add(id)
    pictures[id] = p
    return p
}

/** [part]: alles, nur Markierungen/Textmarker (hinten) oder nur den Rest (vorne). */
internal fun DocumentView.recordInk(c: Canvas, i: Int, pg: PageInk, clip: RectF? = null, part: Int = INK_ALL) {
    val s = sel?.takeIf { it.page == i }
    // nur Ausschnitt: was außerhalb liegt (samt Strichbreite), gar nicht erst aufnehmen
    val cl = clip?.let { RectF(it).apply { inset(-INK_REACH, -INK_REACH) } }
    fun off(st: Stroke) = cl != null && (st.maxX < cl.left || st.minX > cl.right || st.maxY < cl.top || st.minY > cl.bottom)
    fun off(r: RectF) = cl != null && !RectF.intersects(cl, r)
    // Markierungen und Marker immer hinter der Tinte; ausgewählte Elemente zeichnet drawSelection
    val back = part != INK_FRONT; val front = part != INK_BACK
    val skip = s?.strokeSet
    if (back) pg.highlights.forEach { if (it.kind == Highlight.HL_MARK) drawHiRects(c, it.rects, it.color) }
    // getrennt: Bilder vorne (sonst schiene die Schrift durch ein eingefügtes Bild)
    if (back && !front) { pg.strokes.forEach { if (it.tool == Tool.MARKER && !off(it) && (skip == null || it !in skip)) drawStroke(c, it) }; return }
    // Lernmodus: zugedeckte Markierungen (vorne, damit sie auch den PDF-Text darunter verdecken)
    if (front && hideMarks) pg.highlights.forEach { if (hides(it) && it !in marksOpen) drawHider(c, it) }
    if (front) pg.images.forEach { if ((s == null || it !in s.images) && !off(it.bounds(tmpRect))) drawImage(c, it) }
    if (back) pg.strokes.forEach { if (it.tool == Tool.MARKER && !off(it) && (skip == null || it !in skip)) drawStroke(c, it) }
    pg.strokes.forEach { if (it.tool != Tool.MARKER && !off(it) && (skip == null || it !in skip)) drawStroke(c, it) }
    // Unter-/Durchstreichen liegt über der Schrift
    pg.highlights.forEach { if (it.kind != Highlight.HL_MARK) drawHiRects(c, it.rects, it.color, it.kind) }
    pg.texts.forEach { if ((s == null || it !in s.texts) && it !== draftHides && !off(it.bounds())) drawText(c, it) }
    if (front) drawLinks(c, pg)
}

/** Akzentfarbe für Auswahl, Griffe, Lasso, Cursor auf dem Papier: nachts hell (dunkles Papier), sonst dunkel gemischt. */
internal val DocumentView.paperAccent: Int get() = if (night) Ui.ACCENT else Ui.ACCENT_ON_PAPER

/** Symbol (Kreuz, „+“) auf einem Griff in [paperAccent]: hell auf dunklem Griff, dunkel auf hellem (Nachtmodus). */
internal val DocumentView.onPaperAccent: Int
    get() = if (android.graphics.Color.luminance(paperAccent or 0xFF000000.toInt()) < 0.18f) 0xFFFFFFFF.toInt() else 0xFF141415.toInt()

internal fun DocumentView.shownColor(c: Int): Int {
    // E-Ink: Stifte schwarz, Textmarker als deutliches Grau – Farben sieht man dort nicht
    if (Ui.eink) return Ui.einkInk(c)
    if (!night) return c
    val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
    val lum = 0.299 * r + 0.587 * g + 0.114 * b
    if (lum < 60) return (c and 0xFF000000.toInt()) or 0xE8EAED
    if (lum >= 120) return c
    // dunkle Farbtöne (dunkelblau, dunkelgrün …) auf dem dunklen Papier aufhellen – der Farbton bleibt erkennbar
    val t = (((120.0 - lum) / 60.0).coerceIn(0.0, 1.0) * 0.8).toFloat()
    fun up(v: Int) = (v + (232 - v) * t).toInt().coerceIn(0, 255)
    return (c and 0xFF000000.toInt()) or (up(r) shl 16) or (up(g) shl 8) or up(b)
}

internal fun DocumentView.drawText(c: Canvas, t: TextBox) {
    if (t.kind == TextKind.GRAPH) {
        // Graph-Objekt: aus seiner Beschreibung gezeichnet (Striche + Beschriftung), mit der Schriftgröße skaliert
        val g = GraphRender.geo(t.text); val k = t.size / 12f
        c.save(); c.translate(t.x - g.bounds.left * k, t.y - g.bounds.top * k); c.scale(k, k)
        g.strokes.forEach { drawStroke(c, it) }; g.texts.forEach { drawText(c, it) }
        c.restore(); return
    }
    val l = t.layout()
    val col = shownColor(t.color)
    if (l.codeBox) {
        tmpRect.set(t.x, t.y, t.x + l.width, t.y + l.height)
        codeBg.color = if (night) 0xFF2B2E33.toInt() else CODE_BG
        c.drawRect(tmpRect, codeBg)
        codeBorder.strokeWidth = max(0.5f, t.size * 0.05f)
        c.drawRect(tmpRect, codeBorder)
    }
    for (f in l.fills) {
        dotPaint.color = shownColor(f.color)
        c.drawRect(t.x + f.l, t.y + f.t, t.x + f.r, t.y + f.b, dotPaint)
    }
    for (r in l.runs) {
        textPaint.color = if (r.color != 0) shownColor(r.color) else col
        textPaint.typeface = if (r.mono) Fonts.mono else FontLib.typeface(t.font)
        textPaint.textSize = r.size
        textPaint.isFakeBoldText = r.bold
        textPaint.textSkewX = if (r.italic) -TextLayout.SLANT else 0f
        c.drawText(r.text, t.x + r.x, t.y + r.y, textPaint)
    }
    textPaint.isFakeBoldText = false; textPaint.textSkewX = 0f
    dotPaint.color = col
    for (r in l.rules) c.drawRect(t.x + r.x0, t.y + r.y - r.t / 2, t.x + r.x1, t.y + r.y + r.t / 2, dotPaint)
}

private val dashPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    style = android.graphics.Paint.Style.STROKE; strokeCap = android.graphics.Paint.Cap.BUTT; strokeJoin = android.graphics.Paint.Join.ROUND
}
/** Strich- und Lückenlänge (Seiten-Punkte) für gestrichelte Formen – gleich in App und Export. */
internal fun dashIntervals(w: Float) = floatArrayOf(maxOf(4f * w, 3f), maxOf(3f * w, 2f))
private val shapeFillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.FILL }

internal fun DocumentView.drawStroke(c: Canvas, s: Stroke) {
    if (s.n == 0) return
    if (s.tool == Tool.TAPE) { drawTape(c, s, s in tapeOpen); return }
    if (s.tool == Tool.MARKER) {
        markerPaint.color = if (Ui.eink) Ui.einkInk(s.color, light = true) else s.color
        markerPaint.alpha = MARKER_ALPHA
        markerPaint.blendMode = if (night) null else BlendMode.MULTIPLY
        markerPaint.strokeWidth = s.w(0)
        tmpPath.rewind()
        tmpPath.moveTo(s.x(0), s.y(0))
        if (s.n == 1) tmpPath.lineTo(s.x(0) + 0.01f, s.y(0))
        var open = s.w(0) > 0f
        for (i in 1 until s.n) {
            if (s.w(i) <= 0f) { open = false; continue }
            if (!open) { tmpPath.moveTo(s.x(i), s.y(i)); open = true } else tmpPath.lineTo(s.x(i), s.y(i))
        }
        c.drawPath(tmpPath, markerPaint)
        return
    }
    if (s.fill != 0 && s.shape?.closed == true && s.n > 2) {
        // Füllung der Form (halbdurchsichtig, unter dem Rand); E-Ink Schwarz-Weiß: hellgrau
        tmpPath.rewind(); tmpPath.moveTo(s.x(0), s.y(0))
        for (k in 1 until s.n) tmpPath.lineTo(s.x(k), s.y(k))
        tmpPath.close()
        shapeFillPaint.color = if (Ui.eink) Ui.einkInk(s.fill, light = true) else s.fill
        c.drawPath(tmpPath, shapeFillPaint)
    }
    val col = shownColor(s.color)
    if (s.dash && s.n > 1) {
        // gestrichelte Form: ein Pfad (sonst beginnt jedes Segment mit einem neuen Strich), Breite einheitlich
        val w = s.avgWidth()
        dashPaint.color = col; dashPaint.strokeWidth = w
        dashPaint.pathEffect = android.graphics.DashPathEffect(dashIntervals(w), 0f)
        tmpPath.rewind()
        var open = false
        for (i in 0 until s.n) {
            if (s.w(i) <= 0f) { open = false; continue }
            if (!open) { tmpPath.moveTo(s.x(i), s.y(i)); open = true } else tmpPath.lineTo(s.x(i), s.y(i))
        }
        if (s.shape?.closed == true) tmpPath.close()
        c.drawPath(tmpPath, dashPaint)
        return
    }
    if (s.n == 1) {
        dotPaint.color = col
        c.drawCircle(s.x(0), s.y(0), s.w(0) / 2, dotPaint)
        return
    }
    // Deckkraft < 100 %: als Ganzes in eine Ebene, sonst werden die Segment-Fugen dunkler
    val alpha = Color.alpha(col)
    if (alpha < 255) c.saveLayerAlpha(s.minX, s.minY, s.maxX, s.maxY, alpha)
    inkPaint.color = col or 0xFF000000.toInt()
    dotPaint.color = col or 0xFF000000.toInt()
    // Segmente gleicher Breite (auf 1/40 pt gerundet – nicht sichtbar) gesammelt mit drawLines: viel weniger Zeichenbefehle
    var buf = segBuf
    var k = 0
    var bw = -1f
    fun flush() { if (k > 0) { inkPaint.strokeWidth = bw; c.drawLines(buf, 0, k, inkPaint); k = 0 } }
    for (i in 0 until s.n - 1) {
        if (!s.seg(i)) {
            // einzelner Punkt zwischen Trennern (z. B. Knoten)
            if (s.w(i) > 0f && (i == 0 || !s.seg(i - 1))) c.drawCircle(s.x(i), s.y(i), s.w(i) / 2, dotPaint)
            continue
        }
        val w = Math.round((s.w(i) + s.w(i + 1)) * 20f) / 40f
        if (w != bw) { flush(); bw = w }
        if (k + 4 > buf.size) { buf = buf.copyOf(buf.size * 2); segBuf = buf }
        buf[k] = s.x(i); buf[k + 1] = s.y(i); buf[k + 2] = s.x(i + 1); buf[k + 3] = s.y(i + 1); k += 4
    }
    flush()
    if (alpha < 255) c.restore()
}

internal fun DocumentView.scheduleSettle() {
    mainHandler.removeCallbacks(settle)
    mainHandler.postDelayed(settle, 180)
}

internal fun DocumentView.requestTiles() {
    val r = renderer ?: return
    if (!initialized || sizes.isEmpty()) return
    val gen = ++tileGen
    val wy0 = (0 - ty) / scale
    val wy1 = (height - ty) / scale
    val wx0 = (0 - tx) / scale
    val wx1 = (width - tx) / scale
    val first = pageAtY(wy0).coerceAtLeast(0)
    var last = first
    while (last + 1 < sizes.size && starts[last + 1] < wy1) last++
    r.dropBases(refs.subList(max(0, first - 6), min(refs.size, last + 7)).map { it.src }.toSet())
    tiles.keys.retainAll { it in first..last }
    // Display-Listen nur für sichtbare Seiten ± 2 behalten (Speicher)
    val keepLo = max(0, first - 2); val keepHi = min(refs.size - 1, last + 2)
    if (pictures.size > keepHi - keepLo + 1) pictures.keys.retainAll { id -> (keepLo..keepHi).any { refs[it].id == id } }

    val base = basePxPerPt()
    if (scale <= base * 1.1f) { tiles.clear(); invalidate(); return }
    val px = min(scale, MAX_TILE_SCALE)
    for (i in first..last) {
        val ref = refs[i]
        if (ref.blank) continue
        val top = tops[i]
        val left = lefts[i]
        val dx0 = max(0f, wx0 - left); val dy0 = max(0f, wy0 - top)
        val dx1 = min(sizes[i].width, wx1 - left); val dy1 = min(sizes[i].height, wy1 - top)
        if (dx1 - dx0 <= 1f || dy1 - dy0 <= 1f) { tiles.remove(i); continue }
        // sichtbaren Ausschnitt in Quell-Koordinaten der (evtl. gedrehten) Originalseite
        val (ax, ay) = toSrc(ref, dx0, dy0)
        val (bx, by) = toSrc(ref, dx1, dy1)
        val rect = RectF(min(ax, bx), min(ay, by), max(ax, bx), max(ay, by))
        val have = tiles[i]
        if (have != null && have.page == ref.src && have.rect.contains(rect) && abs(have.pxPerPt - px) < px * 0.05f) continue
        r.requestTile(ref.src, rect, px, gen, { it == tileGen }) { t ->
            if (t.gen == tileGen && i in refs.indices && refs[i].src == t.page) { tiles[i] = t; invalidate() }
        }
    }
}

/** Beim Aufziehen eines Textfelds (Text-Werkzeug ziehen): gestrichelter Rahmen in Bildschirm-Koordinaten. */
internal fun DocumentView.drawTextRubber(c: Canvas) {
    if (mode != DocumentView.Mode.TEXT_TAP || inkPointer == -1) return
    val dx = lastSx - downX; val dy = lastSy - downY
    if (abs(dx) < 40 * density) return
    val r = RectF(min(downX, lastSx), min(downY, lastSy), max(downX, lastSx), max(downY, lastSy).coerceAtLeast(min(downY, lastSy) + cfg.textSizePt * 1.6f * scale))
    lassoPaint.strokeWidth = 1.5f * density
    lassoPaint.pathEffect = null
    c.drawRect(r, lassoPaint)
}

/** Zwischenspeicher (Seitenbilder, Ebenen, Papiermuster) abgeben, z. B. wenn die App in den Hintergrund geht. */
internal fun DocumentView.dropCaches() {
    renderer?.dropBases(emptySet())
    inkCells.values.forEach { it.discard() }; inkCells.clear()
    freshNodes.values.forEach { it.discard() }; freshNodes.clear()
    pictures.clear()
    patternNodes.values.forEach { it.discardDisplayList() }; patternNodes.clear()
    tiles.clear()
    postInvalidate()
}
