package de.belm.pdfcanvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.view.MotionEvent
import android.os.SystemClock
import android.view.View
import de.belm.pdfcanvas.DocumentView.Clip
import de.belm.pdfcanvas.DocumentView.Companion.HANDLE_DP
import de.belm.pdfcanvas.DocumentView.Companion.INK_REACH
import de.belm.pdfcanvas.DocumentView.Companion.LAYER_MAX
import de.belm.pdfcanvas.DocumentView.Mode
import de.belm.pdfcanvas.DocumentView.Selection
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// DocumentView: Text, Auswahl (Lasso, Ausschnitt, Griffe), Text markieren und Radierer.

fun DocumentView.addTextBox(page: Int, t: TextBox) {
    val d = doc ?: return
    // leere Tabelle bleibt (zum Reinschreiben mit dem Stift)
    if (if (t.kind == TextKind.TABLE) t.text.isEmpty() else t.text.isBlank()) return
    val id = pid(page)
    history.touch(d, id)
    d.page(id).texts.add(t)
    changed(listOf(id))
}

fun DocumentView.updateText(page: Int, old: TextBox, text: String, size: Float, color: Int, kind: TextKind = old.kind, lang: String = old.lang,
                            spans: IntArray = if (text == old.text) old.spans else TextBox.NO_SPANS, table: TableStyle? = old.table,
                            x: Float = old.x, y: Float = old.y, wrapW: Float = old.wrapW, font: String = old.font) {
    val d = doc ?: return
    val id = pid(page)
    val list = d.page(id).texts
    val idx = list.indexOf(old)
    // das bearbeitete Feld ist inzwischen weg (Seite geleert, radiert): Getipptes nicht verwerfen, als neues Feld setzen
    val isTable = kind == TextKind.TABLE
    val none = if (isTable) text.isEmpty() else text.isBlank()
    val s = if (isTable) text else text.trimEnd()
    if (idx < 0 && none) return
    history.touch(d, id)
    val pg = d.page(id)
    // Markierungen im Feld: beim Löschen mit weg, beim Verschieben mit
    val hs = if (idx >= 0) highlightsIn(pg, listOf(old)) else emptyList()
    if (idx < 0) list.add(old.with(s, size, color, kind, lang, spans, table, wrapW, font).at(x, y))
    else if (none) list.removeAt(idx) else list[idx] = old.with(s, size, color, kind, lang, spans, table, wrapW, font).at(x, y)
    if (hs.isNotEmpty()) {
        pg.highlights.removeAll(hs.toSet())
        if (!none) pg.highlights.addAll(hs.map { it.translated(x - old.x, y - old.y) })
    }
    changed(listOf(id))
}

/** Handschrift ([strokes]) durch getippten Text ersetzen – ein Schritt zum Rückgängigmachen. */
fun DocumentView.replaceSelectionWithText(page: Int, strokes: List<Stroke>, t: TextBox) {
    val d = doc ?: return
    val id = pid(page)
    clearSelection()
    history.touch(d, id)
    val pg = d.page(id)
    pg.strokes.removeAll(strokes.toSet())
    pg.texts.add(t)
    listener?.onSelectionChanged(0)
    changed(listOf(id))
}

/** Text in die Mitte der aktuellen Seite setzen (z. B. Ergebnis aus dem Rechner). */
fun DocumentView.addTextCentered(t: TextBox): Int {
    val p = currentPage()
    val b = t.bounds()
    val e = ext(p)
    val x = ((width / 2f - tx) / scale - lefts[p] - b.width() / 2).coerceIn(e.left + 4f, max(e.left + 4f, e.right - b.width() - 4f))
    val y = ((height / 2f - ty) / scale - tops[p] - b.height() / 2).coerceIn(e.top + 4f, max(e.top + 4f, e.bottom - b.height() - 4f))
    addTextBox(p, freeSpot(t.at(x, y), doc?.peek(pid(p))?.texts?.map { it.bounds() }.orEmpty(), e.bottom - 4f))
    return p
}

fun DocumentView.clearSelection() {
    cropping = false
    clearTextSel()
    val s = sel ?: return
    sel = null; selDx = 0f; selDy = 0f
    selNode?.node?.discardDisplayList(); selNode = null
    // die Elemente sind wieder Teil der Seiten-Tinte: nur dort neu aufbauen
    if (s.page in refs.indices) markInkDirty(pid(s.page), s.bounds)
    listener?.onSelectionChanged(0)
    invalidate()
}

fun DocumentView.deleteSelection(keepHighlights: Boolean = false) {
    val s = sel ?: return
    val d = doc ?: return
    val id = pid(s.page)
    history.touch(d, id)
    val pg = d.page(id)
    pg.highlights.removeAll(highlightsIn(pg, s.texts).toSet())
    if (!keepHighlights) pg.highlights.removeAll(s.highlights.toSet())
    pg.strokes.removeAll(s.strokes.toSet()); pg.texts.removeAll(s.texts.toSet()); pg.images.removeAll(s.images.toSet())
    // Links über dem Gelöschten (ganz in der Auswahl, wie beim Verschieben) gehören dazu – sonst bliebe eine tippbare leere Fläche
    // (nicht beim Ausschneiden: die Zwischenablage nimmt keine Links mit – dort bleiben sie lieber stehen)
    if (!keepHighlights) { val area = RectF(s.bounds).apply { inset(-4f, -4f) }; pg.links.removeAll { area.contains(it.rect) } }
    sel = null
    listener?.onSelectionChanged(0)
    changed(listOf(id))
}

/** Was liegt unter dem Finger? Oberstes zuerst: Text, Striche (nah genug an der Linie), Bilder. */
/** [open]: Notiz antippen öffnet sie; beim langen Drücken (false) wird sie ausgewählt (verschieben, löschen). */
internal fun DocumentView.tapSelect(sx: Float, sy: Float, open: Boolean = true, inside: Boolean = false): Boolean {
    val d = doc ?: return false
    val p = pageAtScreen(sx, sy)
    if (p < 0) { clearSelection(); return false }
    val pg = d.peek(pid(p))
    val x = localX(sx, p); val y = localY(sy, p)
    // Trefferfläche um die Linie: mit dem Stift muss man nicht aufs Pixel treffen (im Formen-Werkzeug noch großzügiger)
    val tol = (if (inside) 28f else 18f) * density / scale
    // das gerade bearbeitete Feld ist ausgeblendet (der Entwurf steht an seiner Stelle): nicht treffen – sonst doppelt
    pg?.texts?.lastOrNull { it !== draftHides && it.bounds().apply { inset(-tol / 2, -tol / 2) }.contains(x, y) }?.let { t ->
        // Notiz: Antippen öffnet sie (wie in Xodo); verschieben geht mit dem Lasso
        if (t.kind == TextKind.NOTE && open) { clearSelection(); listener?.onTextRequest(p, t.x, t.y, t); return true }
        // schon ausgewählt: nochmal antippen = bearbeiten (geht so auch mit dem Finger)
        val cur = sel
        if (cur != null && cur.page == p && cur.strokes.isEmpty() && cur.images.isEmpty() && cur.texts.singleOrNull() === t) {
            clearSelection(); listener?.onTextRequest(p, t.x, t.y, t); return true
        }
        select(p, emptyList(), listOf(t), emptyList(), t.bounds()); return true
    }
    pg?.strokes?.lastOrNull { st -> strokeNear(st, x, y, tol) || insideFilled(st, x, y, inside) }?.let { st ->
        select(p, listOf(st), emptyList(), emptyList(), RectF(st.minX, st.minY, st.maxX, st.maxY)); return true
    }
    pg?.images?.lastOrNull { it.bounds().contains(x, y) }?.let { im ->
        select(p, emptyList(), emptyList(), listOf(im), im.bounds()); return true
    }
    clearSelection()
    return false
}

internal fun DocumentView.select(p: Int, st: List<Stroke>, tx: List<TextBox>, im: List<ImageItem>, b: RectF) {
    cropping = false
    setSel(Selection(p, st, tx, b, im))
    listener?.onSelectionChanged(st.size + tx.size + im.size)
    invalidate()
}

/** Auswahl ersetzen: Bilder der alten und neuen Seite neu aufnehmen (darin fehlen jeweils die ausgewählten Elemente). */
internal fun DocumentView.setSel(s: Selection?) {
    sel?.let { o -> if (o.page in refs.indices) markInkDirty(pid(o.page), o.bounds) }
    sel = s
    selNode?.node?.discardDisplayList(); selNode = null
    s?.let { if (it.page in refs.indices) markInkDirty(pid(it.page), it.bounds) }
}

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

internal fun DocumentView.strokeNear(st: Stroke, x: Float, y: Float, tol: Float): Boolean {
    if (x < st.minX - tol || x > st.maxX + tol || y < st.minY - tol || y > st.maxY + tol) return false
    if (st.n == 1) return hypot(x - st.x(0), y - st.y(0)) < tol + st.w(0) / 2
    for (i in 0 until st.n - 1) {
        if (!st.seg(i)) continue
        val ax = st.x(i); val ay = st.y(i); val bx = st.x(i + 1); val by = st.y(i + 1)
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 == 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0f, 1f)
        if (hypot(x - (ax + t * dx), y - (ay + t * dy)) < tol + st.w(i) / 2) return true
    }
    return false
}

/** Auswahl kopieren (bleibt, wo sie ist). */
fun DocumentView.copySelection(): Clip? = sel?.takeIf { it.movable }?.let { s -> Clip(s.strokes, s.texts, s.images, RectF(s.bounds), textHighlights(s)) }

/** Markierungen in den ausgewählten Textfeldern. */
private fun DocumentView.textHighlights(s: Selection) = doc?.peek(pid(s.page))?.let { highlightsIn(it, s.texts) }.orEmpty()

/** Seite unter View-Punkt (für „Text hier“ / „Neue Seite danach“), -1 wenn daneben. */
fun DocumentView.pageAt(vx: Float, vy: Float) = pageAtScreen(vx, vy)

fun DocumentView.localPoint(vx: Float, vy: Float, p: Int) = floatArrayOf(localX(vx, p), localY(vy, p))

/** Auswahl ausschneiden (für das andere Fenster). */
fun DocumentView.cutSelection(): Clip? {
    val s = sel?.takeIf { it.movable } ?: return null
    val c = Clip(s.strokes, s.texts, s.images, RectF(s.bounds), textHighlights(s))
    deleteSelection(keepHighlights = true)
    return c
}

/** [c] mittig an die View-Position (vx, vy) auf die Seite darunter legen und auswählen. */
fun DocumentView.pasteClip(c: Clip, vx: Float, vy: Float) {
    val d = doc ?: return
    val p = pageAtScreen(vx, vy).takeIf { it >= 0 } ?: currentPage()
    val e = ext(p)
    val w = c.bounds.width(); val h = c.bounds.height()
    val left = (localX(vx, p) - w / 2).coerceIn(e.left, max(e.left, e.right - w))
    val top = (localY(vy, p) - h / 2).coerceIn(e.top, max(e.top, e.bottom - h))
    val dx = left - c.bounds.left; val dy = top - c.bounds.top
    val id = pid(p)
    history.touch(d, id)
    val pg = d.page(id)
    val ns = c.strokes.map { it.translated(dx, dy) }
    val nt = c.texts.map { it.translated(dx, dy) }
    val ni = c.images.map { it.translated(dx, dy) }
    pg.strokes.addAll(ns); pg.texts.addAll(nt); pg.images.addAll(ni)
    pg.highlights.addAll(c.highlights.map { it.translated(dx, dy) })
    cropping = false
    setSel(Selection(p, ns, nt, RectF(c.bounds).apply { offset(dx, dy) }, ni))
    listener?.onSelectionChanged(ns.size + nt.size + ni.size)
    changed(listOf(id))
}

fun DocumentView.duplicateSelection() {
    val s = sel?.takeIf { it.movable } ?: return
    val d = doc ?: return
    val id = pid(s.page)
    history.touch(d, id)
    val pg = d.page(id)
    val off = 12f
    val ns = s.strokes.map { it.translated(off, off) }
    val nt = s.texts.map { it.translated(off, off) }
    val ni = s.images.map { it.translated(off, off) }
    pg.highlights.addAll(highlightsIn(pg, s.texts).map { it.translated(off, off) })
    pg.strokes.addAll(ns); pg.texts.addAll(nt); pg.images.addAll(ni)
    sel = Selection(s.page, ns, nt, RectF(s.bounds).apply { offset(off, off) }, ni)
    listener?.onSelectionChanged(ns.size + nt.size + ni.size)
    changed(listOf(id))
}

/** Farbe des ersten ausgewählten Elements (Vorbelegung für „Farbe ändern“). */
fun DocumentView.selectionColor(): Int? = sel?.let { s -> s.strokes.firstOrNull()?.color ?: s.texts.firstOrNull()?.color ?: s.highlights.firstOrNull()?.color }

/** Welche Arten stecken in der Auswahl (pen, shape, marker, text) – mit der jeweils ersten Farbe. */
fun DocumentView.selectionKinds(): List<Pair<String, Int>> {
    val s = sel ?: return emptyList()
    val out = LinkedHashMap<String, Int>()
    for (st in s.strokes) out.getOrPut(kindOf(st)) { st.color }
    s.texts.firstOrNull()?.let { out["text"] = it.color }
    s.highlights.firstOrNull()?.let { out["hilite"] = it.color }
    return out.toList()
}

internal fun DocumentView.kindOf(st: Stroke) = when { st.tool == Tool.TAPE -> "tape"; st.tool == Tool.MARKER -> "marker"; st.shape != null -> "shape"; else -> "pen" }

/** Nur eine Art umfärben ([kind] wie in [selectionKinds]), null = alles. */
fun DocumentView.recolorSelection(color: Int, kind: String?) {
    val s = sel ?: return
    val d = doc ?: return
    val id = pid(s.page)
    history.touch(d, id)
    val pg = d.page(id)
    val ns = s.strokes.map { st ->
        if (kind != null && kindOf(st) != kind) st
        else Stroke(st.tool, (color and 0xFFFFFF) or (st.color and 0xFF000000.toInt()), st.pts.copyOf(3 * st.n), st.n, st.shape, refill(st, color), st.dash)
            .also { pg.strokes.indexOf(st).let { k -> if (k >= 0) pg.strokes[k] = it } }
    }
    val nt = s.texts.map { t -> if (kind != null && kind != "text") t else t.recolored(color).also { pg.texts.indexOf(t).let { k -> if (k >= 0) pg.texts[k] = it } } }
    val nh = recolorHighlights(pg, s.highlights, color, kind == null || kind == "hilite")
    sel = Selection(s.page, ns, nt, s.bounds, s.images, nh)
    changed(listOf(id))
}

/** Ganzes Textfeld in [color]: eigene Farben einzelner Stücke fallen weg (fett, kursiv … bleiben). */
private fun TextBox.recolored(color: Int) =
    with(color = color, spans = TextFormat.ranges(TextFormat.flags(text.length, spans).map { it and 0xFF and TextLayout.COLORED.inv() }.toIntArray()))

/** Markierungen umfärben (Deckkraft bleibt); [on] = false lässt sie, wie sie sind. */
private fun recolorHighlights(pg: PageInk, list: List<Highlight>, color: Int, on: Boolean): List<Highlight> =
    if (!on) list else list.map { h ->
        Highlight(h.rects, (color and 0xFFFFFF) or (h.color and 0xFF000000.toInt()), h.text, h.kind)
            .also { pg.highlights.indexOf(h).let { k -> if (k >= 0) pg.highlights[k] = it } }
    }

fun DocumentView.recolorSelection(color: Int) {
    val s = sel ?: return
    val d = doc ?: return
    val id = pid(s.page)
    history.touch(d, id)
    val pg = d.page(id)
    val ns = s.strokes.map { st ->
        // Deckkraft bleibt (Marker bleibt durchscheinend), nur der Farbton wechselt
        val c = (color and 0xFFFFFF) or (st.color and 0xFF000000.toInt())
        Stroke(st.tool, c, st.pts.copyOf(3 * st.n), st.n, st.shape, refill(st, color), st.dash).also { pg.strokes.indexOf(st).let { k -> if (k >= 0) pg.strokes[k] = it } }
    }
    val nt = s.texts.map { t -> t.recolored(color).also { pg.texts.indexOf(t).let { k -> if (k >= 0) pg.texts[k] = it } } }
    val nh = recolorHighlights(pg, s.highlights, color, true)
    sel = Selection(s.page, ns, nt, s.bounds, s.images, nh)
    changed(listOf(id))
}

/** Formen der Auswahl gestrichelt bzw. durchgezogen ([on]); Handschrift bleibt, wie sie ist. */
fun DocumentView.dashSelection(on: Boolean) {
    val s = sel ?: return
    val d = doc ?: return
    if (s.strokes.none { it.shape != null && it.dash != on }) return
    val id = pid(s.page)
    history.touch(d, id)
    val pg = d.page(id)
    val ns = s.strokes.map { st ->
        if (st.shape == null || st.dash == on) st
        else Stroke(st.tool, st.color, st.pts.copyOf(3 * st.n), st.n, st.shape, st.fill, on).also { pg.strokes.indexOf(st).let { k -> if (k >= 0) pg.strokes[k] = it } }
    }
    sel = Selection(s.page, ns, s.texts, s.bounds, s.images, s.highlights)
    changed(listOf(id))
}

/** Auswahl um ihre Mitte vergrößern/verkleinern (Striche, Texte, Bilder). */
fun DocumentView.scaleSelection(k: Float) { val s = sel ?: return; scaleSelectionAt(s.bounds.centerX(), s.bounds.centerY(), k) }

/** Auswahl um den Punkt (cx, cy) skalieren (Ziehpunkt an der Ecke: Gegenecke bleibt stehen). */
internal fun DocumentView.scaleSelectionAt(cx: Float, cy: Float, kIn: Float) {
    val s = sel?.takeIf { it.movable } ?: return
    val d = doc ?: return
    val (kLo, kHi) = kRange(s)
    val k = kIn.coerceIn(kLo, kHi)
    if (abs(k - 1f) < 0.001f) return
    val id = pid(s.page)
    val pg = d.page(id)
    history.touch(d, id)
    // Breiten skalieren mit (wie die Vorschau mit canvas.scale)
    val ns = s.strokes.map { st ->
        val pts = st.pts.copyOf(3 * st.n)
        for (i in 0 until st.n) { pts[3 * i] = cx + (pts[3 * i] - cx) * k; pts[3 * i + 1] = cy + (pts[3 * i + 1] - cy) * k; pts[3 * i + 2] *= k }
        Stroke(st.tool, st.color, pts, st.n, st.shape, st.fill, st.dash).also { pg.strokes.indexOf(st).let { k -> if (k >= 0) pg.strokes[k] = it } }
    }
    val nt = s.texts.map { t ->
        t.at(cx + (t.x - cx) * k, cy + (t.y - cy) * k, (t.size * k).coerceIn(4f, 200f))
            .also { pg.texts.indexOf(t).let { k -> if (k >= 0) pg.texts[k] = it } }
    }
    val ni = s.images.map { im -> im.scaled(cx, cy, k).also { pg.images.indexOf(im).let { k -> if (k >= 0) pg.images[k] = it } } }
    // Markierungen in den Textfeldern skalieren mit
    for (h in highlightsIn(pg, s.texts)) {
        val r = FloatArray(h.rects.size) { i -> (if (i % 2 == 0) cx else cy).let { c -> c + (h.rects[i] - c) * k } }
        pg.highlights[pg.highlights.indexOf(h)] = Highlight(r, h.color, h.text, h.kind)
    }
    val b = RectF(cx + (s.bounds.left - cx) * k, cy + (s.bounds.top - cy) * k, cx + (s.bounds.right - cx) * k, cy + (s.bounds.bottom - cy) * k)
    sel = Selection(s.page, ns, nt, b, ni, s.highlights)
    changed(listOf(id))
}

/**
 * Auswahl nur in eine Richtung strecken ([axis] 1 = Breite, 2 = Höhe) um den Anker (cx, cy). Striche und Bilder werden
 * gestreckt, Markierungen mit; Textfelder wandern nur mit (Schrift lässt sich nicht verzerren).
 */
internal fun DocumentView.stretchSelection(cx: Float, cy: Float, k: Float, axis: Int) {
    val s = sel?.takeIf { it.movable } ?: return
    val d = doc ?: return
    if (abs(k - 1f) < 0.001f) return
    if (s.strokes.isEmpty() && s.images.isEmpty() && s.texts.isNotEmpty() && s.texts.none { it.kind == TextKind.TABLE }) {
        // Seitengriff an normalem Text: Breite ändern, der Text bricht neu um (Schrift bleibt)
        if (axis == 1 && s.texts.all { it.kind == TextKind.TEXT }) {
            val id = pid(s.page); val pg = d.page(id)
            history.touch(d, id)
            val nt = s.texts.map { t ->
                val w = (t.layout().width * k).coerceAtLeast(t.size * 2f)
                // um den Anker wie in der Vorschau: Griff links → rechte Kante bleibt stehen
                val nb = t.at(cx + (t.x - cx) * k, t.y).withWrap(w)
                val idx = pg.texts.indexOf(t)
                if (idx >= 0) pg.texts[idx] = nb
                nb
            }
            // Auswahl auf die neuen Felder umstellen (sonst zeichnet sie weiter die alten und der Text steht doppelt)
            val b = RectF()
            nt.forEach { b.union(it.bounds()) }
            sel = Selection(s.page, s.strokes, nt, b, s.images, s.highlights)
            changed(listOf(id))
            return
        }
        scaleSelectionAt(cx, cy, k)
        return
    }
    val kx = if (axis == 1) k else 1f; val ky = if (axis == 2) k else 1f
    fun nx(x: Float) = cx + (x - cx) * kx
    fun ny(y: Float) = cy + (y - cy) * ky
    val id = pid(s.page)
    val pg = d.page(id)
    history.touch(d, id)
    val ns = s.strokes.map { st ->
        val pts = st.pts.copyOf(3 * st.n)
        for (i in 0 until st.n) {
            // Dicke senkrecht zur Strichrichtung wie bei der Vorschau (nicht-gleichmäßig gestreckt): kx·ky / |S·u|
            if (st.shape == null && pts[3 * i + 2] > 0f) {
                val a = if (i > 0 && st.w(i - 1) > 0f) i - 1 else i
                val b = if (i < st.n - 1 && st.w(i + 1) > 0f) i + 1 else i
                var ux = st.x(b) - st.x(a); var uy = st.y(b) - st.y(a)
                val l = hypot(ux, uy)
                if (l > 1e-4f) { ux /= l; uy /= l } else { ux = 1f; uy = 0f }
                val sl = hypot(kx * ux, ky * uy)
                if (sl > 1e-4f) pts[3 * i + 2] = (pts[3 * i + 2] * (kx * ky / sl)).coerceIn(0.05f, 400f)
            }
            pts[3 * i] = nx(pts[3 * i]); pts[3 * i + 1] = ny(pts[3 * i + 1])
        }
        Stroke(st.tool, st.color, pts, st.n, st.shape, st.fill, st.dash).also { pg.strokes.indexOf(st).let { idx -> if (idx >= 0) pg.strokes[idx] = it } }
    }
    val nt = s.texts.map { t ->
        val next = if (t.kind == TextKind.TABLE) {
            val l = t.layout()
            val cur = t.table ?: TableStyle.EMPTY
            val newStyle = if (axis == 1 && l.cols != null && l.cols.size >= 2) {
                val ws = FloatArray(l.cols.size - 1) { j -> ((l.cols[j + 1] - l.cols[j]) * kx).coerceAtLeast(t.size * 1.5f) }
                cur.withWidths(ws)
            } else if (axis == 2 && l.rows != null && l.rows.size >= 2) {
                val hs = FloatArray(l.rows.size - 1) { r -> ((l.rows[r + 1] - l.rows[r]) * ky).coerceAtLeast(t.size * 1.2f) }
                TableStyle(cur.widths, cur.fills, hs, cur.lineWidth)
            } else cur
            TextBox(nx(t.x), ny(t.y), t.size, t.color, t.text, t.kind, t.lang, t.spans, newStyle.takeUnless { it.isEmpty }, t.wrapW, t.font)
        } else {
            t.at(nx(t.x), ny(t.y))
        }
        next.also { pg.texts.indexOf(t).let { idx -> if (idx >= 0) pg.texts[idx] = it } }
    }
    val ni = s.images.map { im ->
        val x0 = nx(im.x); val y0 = ny(im.y); val x1 = nx(im.x + im.w); val y1 = ny(im.y + im.h)
        ImageItem(im.file, min(x0, x1), min(y0, y1), abs(x1 - x0), abs(y1 - y0), im.cl, im.ct, im.cr, im.cb)
            .also { pg.images.indexOf(im).let { idx -> if (idx >= 0) pg.images[idx] = it } }
    }
    for (h in highlightsIn(pg, s.texts)) {
        val r = FloatArray(h.rects.size) { i -> if (i % 2 == 0) nx(h.rects[i]) else ny(h.rects[i]) }
        pg.highlights[pg.highlights.indexOf(h)] = Highlight(r, h.color, h.text, h.kind)
    }
    val b = RectF(min(nx(s.bounds.left), nx(s.bounds.right)), min(ny(s.bounds.top), ny(s.bounds.bottom)),
        max(nx(s.bounds.left), nx(s.bounds.right)), max(ny(s.bounds.top), ny(s.bounds.bottom)))
    if (s.strokes.isEmpty() && s.images.isEmpty() && nt.isNotEmpty()) {
        b.setEmpty()
        nt.forEach { b.union(it.bounds()) }
    } else {
        // Striche haben nach dem Strecken eine andere Dicke: Hülle aus den neuen Strichen (samt Breite) nehmen
        if (ns.isNotEmpty()) { b.setEmpty(); ns.forEach { b.union(it.minX, it.minY, it.maxX, it.maxY) }; ni.forEach { b.union(it.bounds()) } }
        nt.forEach { b.union(it.bounds()) }
    }
    sel = Selection(s.page, ns, nt, b, ni, s.highlights)
    changed(listOf(id))
}

/** Erlaubter Faktor, damit jede Schriftgröße in 4..200 pt bleibt (1 ist immer erlaubt). */
internal fun DocumentView.kRange(s: Selection): Pair<Float, Float> {
    var lo = 0.01f; var hi = 100f
    for (t in s.texts) if (t.size > 0f) { lo = max(lo, 4f / t.size); hi = min(hi, 200f / t.size) }
    return min(lo, 1f) to max(hi, 1f)
}

/** Bild auf die aktuelle Seite setzen (mittig, max. 70 % der Seitenbreite) und gleich auswählen. */
fun DocumentView.addImage(file: String, pxW: Int, pxH: Int): Int {
    val d = doc ?: return -1
    val at = imageAt; imageAt = null
    val p = at?.let { pageAtScreen(it.x, it.y).takeIf { q -> q >= 0 } } ?: currentPage()
    val id = pid(p)
    val pw = sizes[p].width
    var w = pw * (if (at != null) 0.45f else 0.7f)
    var h = w * pxH / pxW.coerceAtLeast(1)
    if (h > sizes[p].height * 0.7f) { h = sizes[p].height * 0.7f; w = h * pxW / pxH.coerceAtLeast(1) }
    val cy = (if (at != null) localY(at.y, p) else (height / 2f - ty) / scale - tops[p]).coerceIn(h / 2, max(h / 2, sizes[p].height - h / 2))
    val cx = if (at != null) localX(at.x, p).coerceIn(w / 2, max(w / 2, pw - w / 2)) else pw / 2
    val im = ImageItem(file, cx - w / 2, cy - h / 2, w, h)
    history.touch(d, id)
    d.page(id).images.add(im)
    changed(listOf(id))
    cropping = false
    setSel(Selection(p, emptyList(), emptyList(), im.bounds(), listOf(im)))
    listener?.onSelectionChanged(1)
    invalidate()
    return p
}

/** Auswahl als Bild in Bildschirmgröße (für die Vorschau beim Ziehen ins andere Fenster) + Lage im View. */
fun DocumentView.selectionPreview(out: RectF, render: Boolean = true): android.graphics.Bitmap? {
    val s = sel ?: return null
    if (s.page !in refs.indices) return null
    val pad = 4f
    out.set(screenX(s.bounds.left + selDx, s.page) - pad, screenY(s.bounds.top + selDy, s.page) - pad,
        screenX(s.bounds.right + selDx, s.page) + pad, screenY(s.bounds.bottom + selDy, s.page) + pad)
    if (!render) return null
    val w = out.width().toInt().coerceIn(1, 2048); val h = out.height().toInt().coerceIn(1, 2048)
    val bmp = runCatching { android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
    val c = Canvas(bmp)
    c.translate(-out.left, -out.top)
    c.translate(tx, ty); c.scale(scale, scale); c.translate(lefts[s.page] + selDx, tops[s.page] + selDy)
    syncImages = true
    try { s.images.forEach { drawImage(c, it) } } finally { syncImages = false }
    s.strokes.forEach { if (it.tool == Tool.MARKER) drawStroke(c, it) }
    s.strokes.forEach { if (it.tool != Tool.MARKER) drawStroke(c, it) }
    s.texts.forEach { drawText(c, it) }
    return bmp
}

internal fun DocumentView.drawSelectionItems(c: Canvas, s: Selection) {
    s.images.forEach { drawImage(c, it) }
    s.strokes.forEach { if (it.tool == Tool.MARKER) drawStroke(c, it) }
    s.strokes.forEach { if (it.tool != Tool.MARKER) drawStroke(c, it) }
    s.texts.forEach { drawText(c, it) }
}

internal fun DocumentView.drawSelection(c: Canvas, s: Selection) {
    c.save()
    c.translate(selDx, selDy)
    if (mode == Mode.RESIZE_SEL) {
        val pureText = s.strokes.isEmpty() && s.images.isEmpty() && s.texts.isNotEmpty() && s.texts.none { it.kind == TextKind.TABLE }
        c.translate(selAx, selAy)
        val wrapOnly = pureText && selAxis == 1 && s.texts.all { it.kind == TextKind.TEXT }
        c.scale(if (!pureText && selAxis == 2) 1f else selK, if ((!pureText || wrapOnly) && selAxis == 1) 1f else selK)
        c.translate(-selAx, -selAy)
    }
    val endEdit = mode == Mode.END_SEL && s.strokes.size == 1
    val crop = cropPreview
    if ((mode == Mode.MOVE_SEL || mode == Mode.RESIZE_SEL) && c.isHardwareAccelerated) {
        // beim Ziehen nur die fertige Ebene versetzen (sonst jeder Strich der Auswahl in jedem Bild neu)
        var n = selNode
        if (n == null || n.src !== s) {
            n?.node?.discardDisplayList()
            val area = RectF(s.bounds).apply { inset(-INK_REACH, -INK_REACH) }
            val px = kotlin.math.min(inkLevel(), LAYER_MAX / kotlin.math.max(area.width(), area.height()).coerceAtLeast(1f))
            n = DocumentView.InkNode(s, layerNode(px, area) { rc -> drawSelectionItems(rc, s) }, px, area)
            selNode = n
        }
        drawLayer(c, n)
    } else {
        s.images.forEach { if (mode == Mode.CROP_SEL && crop != null) drawImage(c, crop) else drawImage(c, it) }
        s.strokes.forEach { if (it.tool == Tool.MARKER) drawStroke(c, it) }
        if (endEdit) drawStroke(c, endPreview) else s.strokes.forEach { if (it.tool != Tool.MARKER) drawStroke(c, it) }
        s.texts.forEach { drawText(c, it) }
    }
    val pad = 6f / scale
    // eine einzelne Form (Linie, Pfeil, Achsen, Schaltzeichen …): nur Ziehpunkte, kein Kasten drumherum
    val bare = s.strokes.size == 1 && s.texts.isEmpty() && s.images.isEmpty() && s.strokes[0].shape != null
    if (!bare) {
        if (endEdit) tmpRect.set(endPreview.minX, endPreview.minY, endPreview.maxX, endPreview.maxY) else tmpRect.set(s.bounds)
        tmpRect.inset(-pad, -pad)
        c.drawRect(tmpRect, selFill)
        lassoPaint.strokeWidth = 1.5f / scale
        lassoPaint.pathEffect = selDash
        c.drawRect(tmpRect, lassoPaint)
    }
    c.restore()
    // Ziehpunkte (nicht während des Ziehens, und nicht bei nur Markierungen: die lassen sich nicht ziehen)
    if (!s.movable) return
    if (mode == Mode.MOVE_SEL || mode == Mode.RESIZE_SEL || mode == Mode.END_SEL || mode == Mode.CROP_SEL) return
    val r = 5f * density / scale
    handleFill.color = paperAccent
    handleRing.color = 0xE6FFFFFF.toInt()
    handleRing.strokeWidth = 1f * density / scale
    handlePoints(s).forEachIndexed { i, (hx, hy) ->
        // Ecken = Punkte, Seitenmitten = kleine Balken längs der Seite (nur in eine Richtung ziehen)
        if (i >= 4) {
            val along = r * 1.8f; val across = r * 0.7f
            val horiz = i == 4 || i == 6
            val rr = RectF(hx - (if (horiz) along else across), hy - (if (horiz) across else along), hx + (if (horiz) along else across), hy + (if (horiz) across else along))
            c.drawRoundRect(rr, across, across, handleFill); c.drawRoundRect(rr, across, across, handleRing)
            return@forEachIndexed
        }
        c.drawCircle(hx, hy, r, handleFill)
        c.drawCircle(hx, hy, r, handleRing)
    }
    // Bild: Balken in der Kantenmitte = zuschneiden
    if (cropEditable(s)) cropPoints(s).forEachIndexed { i, (hx, hy) ->
        val a = 8f * density / scale; val b = 3f * density / scale
        val rr = if (i % 2 == 0) cropRect.apply { set(hx - b, hy - a, hx + b, hy + a) } else cropRect.apply { set(hx - a, hy - b, hx + a, hy + b) }
        c.drawRoundRect(rr, b, b, handleFill); c.drawRoundRect(rr, b, b, handleRing)
    }
}

/** Einzelnes Bild ausgewählt (dann gibt es „Zuschneiden“ in der Auswahl-Leiste). */
fun DocumentView.singleImageSelected() = sel?.let { it.images.size == 1 && it.strokes.isEmpty() && it.texts.isEmpty() } == true

internal fun DocumentView.cropEditable(s: Selection) = cropping && s.images.size == 1 && s.strokes.isEmpty() && s.texts.isEmpty()

/** Kantenmitten des Bilds: links, oben, rechts, unten. */
internal fun DocumentView.cropPoints(s: Selection): List<Pair<Float, Float>> {
    val b = s.images[0].bounds()
    return listOf(b.left to b.centerY(), b.centerX() to b.top, b.right to b.centerY(), b.centerX() to b.bottom)
}

/** Achsen auslesen: (ox, oy, l, r, t, b) aus den ersten Teilstrichen, sonst null. */
internal fun DocumentView.axesGeom(st: Stroke): FloatArray? {
    if (st.shape != Shape.AXES && st.shape != Shape.AXES4 || st.n < 4) return null
    val oy = st.y(0); val l = st.x(0); val r = st.x(1)
    for (i in 2 until st.n - 1) {
        if (st.w(i) > 0f && st.w(i + 1) > 0f && abs(st.x(i) - st.x(i + 1)) < 0.01f && abs(st.y(i) - st.y(i + 1)) > 2f)
            return floatArrayOf(st.x(i), oy, l, r, st.y(i + 1), st.y(i))
    }
    return null
}

/** Welche Achsen-Enden ziehbar sind: Kreuz alle vier (-x, +x, +y, -y), sonst +x und +y. */
internal fun DocumentView.axisEnds(st: Stroke) = if (st.shape == Shape.AXES4) listOf(0, 1, 2, 3) else listOf(1, 2)

internal fun DocumentView.axisPoint(g: FloatArray, k: Int) = when (k) { 0 -> g[2] to g[1]; 1 -> g[3] to g[1]; 2 -> g[0] to g[4]; else -> g[0] to g[5] }

/** Linie/Leitung/Pfeil als einzige Auswahl: Enden einzeln ziehbar. */
internal fun DocumentView.endEditable(s: Selection) = s.strokes.size == 1 && s.texts.isEmpty() && s.images.isEmpty() && s.strokes[0].n >= 2 &&
    (s.strokes[0].shape.let { it == Shape.LINE || it == Shape.WIRE || it == Shape.ARROW } || axesGeom(s.strokes[0]) != null ||
        // gerade gezogener Stift-/Textmarkerstrich (am Ende gehalten): Enden ebenso ziehbar
        s.strokes[0].shape == null && s.strokes[0].n == 2)

/** Ziehpunkte in Seiten-Koordinaten: die zwei Enden (Linie/Pfeil), sonst die vier Ecken. */
internal fun DocumentView.handlePoints(s: Selection): List<Pair<Float, Float>> {
    if (cropEditable(s)) return emptyList()
    if (endEditable(s)) {
        val st = s.strokes[0]
        axesGeom(st)?.let { g -> return axisEnds(st).map { axisPoint(g, it) } }
        return listOf(st.x(0) to st.y(0), st.x(1) to st.y(1))
    }
    val pad = 6f / scale
    val b = s.bounds
    // Ecken 0–3 (gleichmäßig), Seitenmitten 4–7 (oben, rechts, unten, links: nur in eine Richtung strecken)
    return listOf(b.left - pad to b.top - pad, b.right + pad to b.top - pad, b.right + pad to b.bottom + pad, b.left - pad to b.bottom + pad,
        b.centerX() to b.top - pad, b.right + pad to b.centerY(), b.centerX() to b.bottom + pad, b.left - pad to b.centerY())
}

/** Welcher Ziehpunkt liegt unter (sx, sy)? Ecken 0–3, Enden 10/11, sonst -1. */
internal fun DocumentView.selHandle(sx: Float, sy: Float): Int {
    val s = sel ?: return -1
    val lx = localX(sx, s.page); val ly = localY(sy, s.page)
    val hit = HANDLE_DP * density / scale
    // nächster Ziehpunkt im Umkreis gewinnt (nicht der erste)
    var best = -1; var bd = hit
    val ends = endEditable(s)
    val hp = handlePoints(s)
    hp.forEachIndexed { i, (hx, hy) -> val dd = hypot(lx - hx, ly - hy); if (dd < bd) { bd = dd; best = if (ends) 10 + i else i } }
    if (cropEditable(s)) cropPoints(s).forEachIndexed { i, (hx, hy) -> val dd = hypot(lx - hx, ly - hy); if (dd < bd) { bd = dd; best = 20 + i } }
    // Touch in der Auswahl: Ziehpunkt nur im äußeren Viertel (zur jeweiligen Seite hin), sonst verschieben.
    // Bei flachen Auswahlen (eine Formelzeile) lag die Mitte sonst im Fangkreis von „oben“/„unten“.
    val b = s.bounds
    if (best in 0..7 && b.contains(lx, ly) && b.width() > 0f && b.height() > 0f) {
        val fx = (lx - b.left) / b.width(); val fy = (ly - b.top) / b.height()
        val nearX = fx < 0.25f || fx > 0.75f; val nearY = fy < 0.25f || fy > 0.75f
        val ok = when (best) { in 0..3 -> nearX && nearY; 4, 6 -> nearY; else -> nearX }
        if (!ok) return -1
    }
    return best
}

/** Vorschau der Linie mit verschobenem Ende. */
internal fun DocumentView.rebuildEndPreview(s: Selection) {
    val st = s.strokes[0]
    if (axesGeom(st) != null) {
        // Achsen: nur das gezogene Ende wandert, und nur entlang seiner Achse; der Ursprung bleibt
        val g = axG.copyOf()
        val k = axisEnds(st)[endIdx]
        val min = 6f
        when (k) {
            0 -> g[2] = min(endX, g[0] - min)
            1 -> g[3] = max(endX, g[0] + min)
            2 -> g[4] = min(endY, g[1] - min)
            else -> g[5] = max(endY, g[1] + min)
        }
        Shapes.axesAt(endPreview, g[0], g[1], g[2], g[3], g[4], g[5], st.w(0))
        return
    }
    val x0 = if (endIdx == 0) endX else st.x(0); val y0 = if (endIdx == 0) endY else st.y(0)
    val x1 = if (endIdx == 1) endX else st.x(1); val y1 = if (endIdx == 1) endY else st.y(1)
    endPreview.clear()
    val shape = st.shape
    if (shape == null) { endPreview.add(x0, y0, st.w(0)); endPreview.add(x1, y1, st.w(1)); return }
    Shapes.build(endPreview, shape, x0, y0, x1, y1, st.w(0))
}

/** Zuschnitt übernehmen. */
internal fun DocumentView.finishCrop() {
    val s = sel ?: return
    val d = doc ?: return
    val old = s.images.firstOrNull() ?: return
    val ni = cropPreview ?: return
    cropPreview = null
    val id = pid(s.page)
    val pg = d.page(id)
    val i = pg.images.indexOf(old)
    if (i < 0) return
    history.touch(d, id)
    pg.images[i] = ni
    sel = Selection(s.page, emptyList(), emptyList(), ni.bounds(), listOf(ni))
    changed(listOf(id))
}

/** Ende loslassen: Linie neu aufbauen und ersetzen. */
internal fun DocumentView.finishEnd() {
    val s = sel ?: return
    val d = doc ?: return
    val old = s.strokes.firstOrNull() ?: return
    val id = pid(s.page)
    val pg = d.page(id)
    val i = pg.strokes.indexOf(old)
    if (i < 0) return
    // Ende nicht bewegt (nur angetippt): nichts neu bauen, kein Rückgängig-Schritt
    if (abs(endX - endX0) < 0.01f && abs(endY - endY0) < 0.01f) { invalidate(); return }
    history.touch(d, id)
    val ns = Stroke(old.tool, old.color, endPreview.pts.copyOf(3 * endPreview.n), endPreview.n, old.shape, old.fill, old.dash)
    pg.strokes[i] = ns
    sel = Selection(s.page, listOf(ns), emptyList(), RectF(ns.minX, ns.minY, ns.maxX, ns.maxY))
    changed(listOf(id))
}

internal fun DocumentView.edgeScroll(sy: Float) {
    val edge = 64f * density
    val v = when {
        sy < edge -> (edge - sy) * 0.3f
        sy > height - edge -> -(sy - (height - edge)) * 0.3f
        else -> 0f
    }
    val was = edgeV
    edgeV = v
    if (v != 0f && was == 0f) mainHandler.post(edgeTick)
}

internal fun DocumentView.stopEdgeScroll() { edgeV = 0f; mainHandler.removeCallbacks(edgeTick) }

/** Entscheidet, ob markiert werden kann; lädt sonst den Seitentext nach. */
/** Liegt (sx, sy) auf einem Zeichen von Seite [p]? Dann sind [hiChars]/[hiGroup] für das Markieren gesetzt. */
internal fun DocumentView.markerOnText(p: Int, sx: Float, sy: Float): Boolean {
    val (chars, groups) = pageChars(p, quiet = true) ?: return false
    val x = localX(sx, p); val y = localY(sy, p)
    // wie beim Erkennen am Strichende: etwas Spielraum über/unter der Zeile
    if (chars.none { b -> val m = (b.y1 - b.y0) * 0.3f; x >= b.x0 - 1f && x <= b.x1 + 1f && y >= b.y0 - m && y <= b.y1 + m }) return false
    hiChars = chars; hiGroup = groups
    return true
}

internal fun DocumentView.startHilite(p: Int): Mode {
    val c = pageChars(p) ?: return Mode.NONE
    hiChars = c.first; hiGroup = c.second
    return Mode.HILITE
}

/**
 * Zeichen der Seite [p] zum Markieren: PDF-Text (Anzeige-Koordinaten) + getippte Textfelder, dazu je Zeichen die Gruppe
 * (-1 = PDF, sonst Textfeld). null = nichts da; fehlt der PDF-Text noch, wird er gelesen und danach [then] gerufen.
 */
internal fun DocumentView.pageChars(p: Int, quiet: Boolean = false, then: (() -> Unit)? = null): Pair<List<CharBox>, IntArray>? {
    val ref = refs[p]
    // getippte Textfelder lassen sich wie PDF-Text markieren – auch auf eingefügten Seiten
    val typed = typedChars(p)
    if (ref.blank) {
        if (typed.first.isEmpty()) { if (!quiet) listener?.onMessage(L.t("Auf eingefügten Seiten gibt es keinen PDF-Text – nimm den Textmarker")); return null }
        return typed
    }
    var boxes = charCache[ref.src]
    if (boxes == null && charLoading.add(ref.src)) {
        val gen = docGen
        // Antwort fürs vorige Dokument verwerfen; schon gelesener Text kommt sofort zurück
        textSource?.invoke(ref.src) { b ->
            if (gen != docGen) return@invoke
            charLoading.remove(ref.src)
            // nicht lesbar (z. B. Speicher knapp): nicht merken, beim nächsten Markieren neu versuchen
            if (b != null) {
                charCache[ref.src] = b; then?.invoke()
                // wer auf dieselbe Seite gewartet hat (anderes Fenster, Vorlesen), bekommt jetzt auch Bescheid
                charWaiters.remove(ref.src)?.toList()?.forEach { it() }
            } else {
                charWaiters.remove(ref.src)
                if (!quiet) listener?.onMessage(L.t("Seitentext ließ sich nicht lesen – bitte noch einmal"))
            }
        }
        boxes = charCache[ref.src]
        if (boxes == null && !quiet) listener?.onMessage(L.t("Seitentext wird gelesen …"))
    } else if (boxes == null && then != null) {
        // Seite ist schon im Lesen: anstellen statt ins Leere warten
        charWaiters.getOrPut(ref.src) { ArrayList() }.add(then)
    }
    // getippte Textfelder gehen schon, während der PDF-Text noch gelesen wird
    if (boxes == null) return typed.takeIf { it.first.isNotEmpty() }
    if (boxes.isEmpty() && typed.first.isEmpty()) { if (!quiet) listener?.onMessage(L.t("Kein Text auf dieser Seite (eingescannt?) – nimm den Textmarker")); return null }
    // in Anzeige-Koordinaten (zusätzliche Drehung) umrechnen
    val pdf = if (ref.rot == 0) boxes else boxes.map { b ->
        val (ax, ay) = toDisp(ref, b.x0, b.y0); val (bx, by) = toDisp(ref, b.x1, b.y1)
        CharBox(min(ax, bx), min(ay, by), max(ax, bx), max(ay, by), b.ch)
    }
    return (pdf + typed.first) to (IntArray(pdf.size) { -1 } + typed.second)
}

/** Zeichen der getippten Textfelder einer Seite (Lage wie gezeichnet) und zu welchem Feld sie gehören. */
internal fun DocumentView.typedChars(p: Int): Pair<List<CharBox>, IntArray> {
    val pg = doc?.peek(pid(p)) ?: return emptyList<CharBox>() to IntArray(0)
    val out = ArrayList<CharBox>(); val groups = ArrayList<Int>()
    pg.texts.forEachIndexed { k, t ->
        val l = t.layout()
        for (r in l.runs) {
            val base = t.y + r.y
            var x = t.x + r.x
            // Breite je Zeichen aus den Teilstücken (berücksichtigt Abstände zwischen den Buchstaben)
            var before = 0f
            for (i in r.text.indices) {
                val upto = TextLayout.measure(r.text.substring(0, i + 1), r.size, r.mono)
                val c = r.text[i]
                if (!c.isWhitespace() || i in 1 until r.text.length - 1) {
                    out.add(CharBox(x + before, base - r.size * 0.92f, x + upto, base + r.size * 0.28f, c)); groups.add(k)
                }
                before = upto
            }
        }
    }
    return out to groups.toIntArray()
}

/** Nächstes Zeichen; mit [group] nur in diesem Bereich (PDF-Text oder ein bestimmtes Textfeld). */
internal fun DocumentView.nearestChar(x: Float, y: Float, group: Int? = null, chars: List<CharBox> = hiChars, groups: IntArray = hiGroup): Int {
    var best = -1; var bd = Float.MAX_VALUE
    for ((i, b) in chars.withIndex()) {
        if (group != null && groups.getOrElse(i) { -1 } != group) continue
        val dx = if (x < b.x0) b.x0 - x else if (x > b.x1) x - b.x1 else 0f
        val dy = if (y < b.y0) b.y0 - y else if (y > b.y1) y - b.y1 else 0f
        val dist = dx + dy * 3f
        if (dist < bd) { bd = dist; best = i }
    }
    return best
}

/**
 * Smarter Textmarker: liegt der Strich [st] (Seite [p]) zu mindestens 60 % auf Zeichen einer einzigen Zeile, wird daraus
 * eine Text-Markierung dieser Zeichen (true). Sonst bleibt es ein normaler Strich (false) – auch, solange der Seitentext
 * noch nicht gelesen ist.
 */
internal fun DocumentView.smartHilite(st: Stroke, p: Int): Boolean {
    val d = doc ?: return false
    if (st.n < 2) return false
    val (chars, groups) = pageChars(p, quiet = true) ?: return false
    // nur Zeichen in der Nähe des Strichs prüfen
    val near = chars.indices.filter { i -> val b = chars[i]; b.x1 >= st.minX - 2f && b.x0 <= st.maxX + 2f && b.y1 >= st.minY - 4f && b.y0 <= st.maxY + 4f }
    if (near.isEmpty()) return false
    var lo = Int.MAX_VALUE; var hi = -1; var on = 0
    for (k in 0 until st.n) {
        val x = st.x(k); val y = st.y(k)
        val hit = near.firstOrNull { i -> val b = chars[i]; val m = (b.y1 - b.y0) * 0.3f; x >= b.x0 - 1f && x <= b.x1 + 1f && y >= b.y0 - m && y <= b.y1 + m }
        if (hit != null) { on++; lo = min(lo, hit); hi = max(hi, hit) }
    }
    if (hi < 0 || on < st.n * 0.6f) return false
    // eine Zeile, ein Bereich (PDF-Text oder ein Textfeld): mehrzeiliges Malen bleibt Malen
    val lineH = chars[lo].y1 - chars[lo].y0
    // Höhe aus den Punkten (minY/maxY enthalten die Markerbreite)
    var py0 = Float.MAX_VALUE; var py1 = -Float.MAX_VALUE
    for (k in 0 until st.n) { py0 = min(py0, st.y(k)); py1 = max(py1, st.y(k)) }
    if (py1 - py0 > lineH * 1.2f || groups[lo] != groups[hi]) return false
    val (a, b) = trimWs(chars, lo, hi)
    if (a > b) return false
    val rects = hiliteRects(a, b, chars)
    if (rects.isEmpty()) return false
    val text = buildString { for (i in a..b) append(chars[i].ch) }.trim()
    d.page(pid(p)).highlights.add(Highlight(rects, cfg.marker.color, text, Highlight.HL_MARK))
    return true
}

/** Zeichen von a bis b zu Rechtecken pro Zeile zusammenfassen. */
/** Farbe einer neuen Markierung: Unterstreichen, Textmarker (auf Text aufgesetzt) oder „Text markieren“. */
internal fun DocumentView.hiliteColor() = when {
    tool == Tool.UNDERLINE -> cfg.underline.color
    markerHilite -> cfg.marker.color
    else -> cfg.hilite.color
}

internal fun DocumentView.hiliteRects(a: Int, b: Int, chars: List<CharBox> = hiChars): FloatArray {
    if (a < 0 || b < 0) return FloatArray(0)
    val lo = min(a, b); val hi = max(a, b)
    val out = ArrayList<Float>()
    // quer stehender Text (gedrehte Seite): die Zeile läuft senkrecht
    var v = 0
    for (i in lo until hi) {
        val p = chars[i]; val q = chars[i + 1]
        if (!p.ch.isWhitespace() && !q.ch.isWhitespace()) v += if (abs(q.y0 + q.y1 - p.y0 - p.y1) > abs(q.x0 + q.x1 - p.x0 - p.x1)) 1 else -1
    }
    val vert = v > 0
    var x0 = 0f; var y0 = 0f; var x1 = 0f; var y1 = 0f; var open = false
    for (i in lo..hi) {
        val c = chars[i]
        // gleiche Zeile und kein großer Sprung (sonst z. B. Beschriftung in einer Grafik daneben: eigenes Rechteck)
        val same = if (vert) abs((c.x0 + c.x1) / 2 - (x0 + x1) / 2) < (x1 - x0) * 0.5f && max(c.y0 - y1, y0 - c.y1) < (x1 - x0) * 1.5f
            else abs((c.y0 + c.y1) / 2 - (y0 + y1) / 2) < (y1 - y0) * 0.5f && c.x0 >= x0 - 2f && c.x0 - x1 < (y1 - y0) * 1.5f
        if (open && same) {
            x0 = min(x0, c.x0); x1 = max(x1, c.x1); y0 = min(y0, c.y0); y1 = max(y1, c.y1)
        } else {
            if (open) { out.add(x0); out.add(y0); out.add(x1); out.add(y1) }
            open = false
            // Einrückung am Zeilenanfang gehört nicht zur Markierung
            if (c.ch.isWhitespace()) continue
            x0 = c.x0; y0 = c.y0; x1 = c.x1; y1 = c.y1; open = true
        }
    }
    if (open) { out.add(x0); out.add(y0); out.add(x1); out.add(y1) }
    return out.toFloatArray()
}

internal fun DocumentView.finishHilite() {
    val d = doc ?: return
    if (hiRects.isEmpty() || hiStart < 0) return
    var lo = min(hiStart, hiEnd); var hi = max(hiStart, hiEnd)
    // Werkzeug bestimmt, welche Markierungen ein Tipp trifft: Unterstreichen → Unter-/Durchgestrichenes, Markieren → Flächen
    val kinds = if (tool == Tool.UNDERLINE) setOf(Highlight.HL_UNDER, Highlight.HL_STRIKE, Highlight.HL_WAVY) else setOf(Highlight.HL_MARK)
    // nur kurz angetippt (Stift oder Finger): vorhandene Markierung bearbeiten, sonst das ganze Wort markieren
    if (hypot(lastSx - downX, lastSy - downY) < 12 * density) {
        val p = inkPage; val tx = downX; val ty = downY
        val pg0 = d.peek(pid(p))
        val lx = localX(tx, p); val ly = localY(ty, p)
        if (pg0?.highlights?.any { it.kind in kinds && it.contains(lx, ly, 6 * density / scale) } == true) {
            mainHandler.post { editHighlightAt(tx, ty, kinds) }
            return
        }
        val r = wordRange(hiChars, hiGroup, hiStart)
        lo = r.first; hi = r.last
        // nur markieren – Länge ändern/löschen erst, wenn man die Markierung danach antippt
        hiRects = hiliteRects(lo, hi)
    } else {
        // gezogen: Leerzeichen an den Enden gehören nicht dazu
        val t = trimWs(hiChars, lo, hi); lo = t.first; hi = t.second
        if (hiChars[lo].ch.isWhitespace()) return
        hiRects = hiliteRects(lo, hi)
    }
    // Tipp auf ein Leerzeichen (z. B. zwischen zwei Wörtern) ergibt keine Rechtecke: keine unsichtbare Markierung anlegen
    if (hiRects.isEmpty()) return
    val text = buildString { for (i in lo..hi) append(hiChars[i].ch) }.trim()
    val id = pid(inkPage)
    history.touch(d, id)
    d.page(id).highlights.add(Highlight(hiRects, hiliteColor(), text, hiliteKind()))
    changed(listOf(id))
}

/**
 * Suchtreffer [occIdx] auf Seite [page] suchen, dorthin scrollen und temporär markieren
 * (bleibt sichtbar, bis die Seite bewegt oder anderweitig interagiert wird).
 */
fun DocumentView.showSearchHitAt(page: Int, needle: String, words: List<String>, occIdx: Int) {
    if (page !in refs.indices) return
    val gen = ++searchGen
    val dGen = docGen
    fun apply(chars: List<CharBox>) {
        if (gen != searchGen || dGen != docGen || page !in refs.indices) return
        val sb = StringBuilder(chars.size)
        val map = IntArray(chars.size * 2 + 4)
        var n = 0
        for (idx in chars.indices) {
            val ch = chars[idx].ch
            val norm = searchFold(ch.toString()).lowercase()
            for (c in norm) {
                val out = if (c.isWhitespace()) ' ' else c
                if (out == ' ' && (n == 0 || sb[n - 1] == ' ')) continue
                sb.append(out)
                if (n >= map.size) break
                map[n++] = idx
            }
        }
        val text = sb.toString()
        val key = if (text.contains(needle)) needle else words.maxByOrNull { it.length } ?: needle
        val marks = if (text.contains(needle)) listOf(needle) else words
        val focusRanges = ArrayList<IntRange>()
        var at = text.indexOf(key)
        while (at >= 0) {
            val end = (at + key.length - 1).coerceAtMost(n - 1)
            if (at < n && end >= at) focusRanges.add(map[at]..map[end])
            at = text.indexOf(key, at + key.length.coerceAtLeast(1))
        }
        val allRanges = ArrayList<IntRange>()
        for (m in marks) {
            if (m.isEmpty()) continue
            var p = text.indexOf(m)
            while (p >= 0) {
                val end = (p + m.length - 1).coerceAtMost(n - 1)
                if (p < n && end >= p) allRanges.add(map[p]..map[end])
                p = text.indexOf(m, p + m.length)
            }
        }
        val allOut = ArrayList<Float>()
        for (rg in allRanges) {
            val r = hiliteRects(rg.first, rg.last, chars)
            for (v in r) allOut.add(v)
        }
        val focus = if (focusRanges.isNotEmpty()) {
            val rg = focusRanges[occIdx.coerceIn(0, focusRanges.size - 1)]
            hiliteRects(rg.first, rg.last, chars)
        } else FloatArray(0)
        showSearchRects(page, allOut.toFloatArray(), focus, scrollToMatch = true)
    }
    val ready = pageChars(page, quiet = true) {
        if (gen == searchGen && dGen == docGen) {
            pageChars(page, quiet = true)?.first?.let { apply(it) }
        }
    }
    if (ready != null) apply(ready.first)
}

internal fun DocumentView.eraseAt(sx: Float, sy: Float) {
    eraserX = sx; eraserY = sy
    val d = doc ?: return
    val p = pageNear(sx, sy)
    if (p < 0) return
    val id = pid(p)
    val pg = d.peek(id) ?: return
    val r = cfg.eraserDp * density / scale
    val lx = localX(sx, p); val ly = localY(sy, p)
    history.touch(d, id)
    var changed = false
    // geänderte Fläche: nur dort wird die Tinte neu aufgebaut
    val dirty = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
    fun hit(s: Stroke) = dirty.union(s.minX, s.minY, s.maxX, s.maxY)
    val what = cfg.eraseWhat
    fun erasable(s: Stroke) = when {
        s.tool == Tool.TAPE -> "tape" in what
        s.shape != null -> "shape" in what
        s.tool == Tool.MARKER -> "marker" in what
        else -> "pen" in what
    }
    var i = pg.strokes.size - 1
    while (i >= 0) {
        if (!erasable(pg.strokes[i])) { i--; continue }
        if (cfg.eraserPartial) {
            Geometry.eraseSegment(pg.strokes[i], lx, ly, r)?.let { parts ->
                hit(pg.strokes[i])
                pg.strokes.removeAt(i)
                pg.strokes.addAll(i, parts)
                changed = true
            }
        } else if (pg.strokes[i].hit(lx, ly, r)) { hit(pg.strokes[i]); pg.strokes.removeAt(i); changed = true }
        i--
    }
    // Texte und Bilder gehen auch beim Teil-Radierer ganz weg (Chips entscheiden)
    val it = pg.texts.iterator()
    if ("text" in what) while (it.hasNext()) {
        val b = it.next().bounds(tmpRect)
        b.inset(-r, -r)
        if (b.contains(lx, ly)) { dirty.union(b); it.remove(); changed = true }
    }
    if ("hilite" in what && pg.highlights.removeAll { h ->
            h.contains(lx, ly, r * 0.5f).also { yes -> if (yes) { var k = 0; while (k + 3 < h.rects.size) { dirty.union(h.rects[k], h.rects[k + 1], h.rects[k + 2], h.rects[k + 3]); k += 4 } } }
        }) changed = true
    if ("image" in what && pg.images.removeAll { im -> im.bounds().apply { inset(-r, -r) }.contains(lx, ly).also { yes -> if (yes) dirty.union(im.bounds()) } }) changed = true
    if (changed) { markInkDirty(id, dirty); invalidate() }
}

internal fun DocumentView.addLasso(x: Float, y: Float) {
    if (lassoN > 0 && hypot(x - lasso[2 * lassoN - 2], y - lasso[2 * lassoN - 1]) < 2f / scale) return
    if (2 * lassoN + 2 > lasso.size) lasso = lasso.copyOf(lasso.size * 2)
    lasso[2 * lassoN] = x; lasso[2 * lassoN + 1] = y
    lassoN++
}

/** Rechteck-Auswahl: vom Startpunkt bis (x, y), als geschlossener Umriss im Lasso-Puffer. */
internal fun DocumentView.rectLasso(x: Float, y: Float) {
    val x0 = lasso[0]; val y0 = lasso[1]
    if (hypot(x - x0, y - y0) < 2f / scale) return
    if (lasso.size < 10) lasso = lasso.copyOf(16)
    val r = floatArrayOf(x0, y0, x, y0, x, y, x0, y, x0, y0)
    r.copyInto(lasso)
    lassoN = 5
}

internal fun DocumentView.inLasso(x: Float, y: Float): Boolean {
    var inside = false
    var j = lassoN - 1
    for (i in 0 until lassoN) {
        val xi = lasso[2 * i]; val yi = lasso[2 * i + 1]
        val xj = lasso[2 * j]; val yj = lasso[2 * j + 1]
        if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
        j = i
    }
    return inside
}

internal fun DocumentView.finishLasso() {
    val d = doc ?: return
    val p = inkPage
    if (snip && lassoN >= 3) { finishSnip(p); return }
    val pg = d.peek(pid(p)) ?: return
    if (lassoN < 3) {
        // nur getippt: wie mit dem Finger – Text, Strich oder Bild darunter auswählen; auf einer Markierung: bearbeiten
        if (!tapSelect(downX, downY)) editHighlightAt(downX, downY)
        return
    }
    // ältere Notizen: früher teil-radierte Striche blieben ein Objekt mit Lücken → jetzt in Stücke zerlegen
    // (ohne eigenen Rückgängig-Schritt: am Bild ändert sich nichts)
    if (pg.strokes.any { it.shape == null && it.multiPart }) {
        val all = pg.strokes.flatMap { if (it.shape == null && it.multiPart) it.split() else listOf(it) }
        pg.strokes.clear(); pg.strokes.addAll(all)
    }
    // erst grob: was den Rahmen des Lassos nicht berührt, muss nicht Punkt für Punkt geprüft werden
    var lx0 = Float.MAX_VALUE; var ly0 = Float.MAX_VALUE; var lx1 = -Float.MAX_VALUE; var ly1 = -Float.MAX_VALUE
    for (k in 0 until lassoN) {
        val x = lasso[2 * k]; val y = lasso[2 * k + 1]
        if (x < lx0) lx0 = x; if (x > lx1) lx1 = x; if (y < ly0) ly0 = y; if (y > ly1) ly1 = y
    }
    // Fläche des Lassos einmal als Region (0,25 pt genau) – sonst jeder Testpunkt gegen alle Lasso-Punkte
    val q = 4f
    val reg = android.graphics.Region().apply {
        val path = Path().apply {
            moveTo(lasso[0] * q, lasso[1] * q)
            for (k in 1 until lassoN) lineTo(lasso[2 * k] * q, lasso[2 * k + 1] * q)
            close()
        }
        setPath(path, android.graphics.Region(floor(lx0 * q).toInt() - 1, floor(ly0 * q).toInt() - 1, ceil(lx1 * q).toInt() + 1, ceil(ly1 * q).toInt() + 1))
    }
    fun inLasso(x: Float, y: Float) = reg.contains((x * q).toInt(), (y * q).toInt())
    // was das Lasso überhaupt auswählen darf (Panel „Wählt aus“)
    val what = cfg.lassoWhat
    fun kindOf(s: Stroke) = when { s.tool == Tool.TAPE -> "tape"; s.shape != null -> "shape"; s.tool == Tool.MARKER -> "marker"; else -> "pen" }
    val strokes = pg.strokes.filter { s ->
        if (kindOf(s) !in what) return@filter false
        if (s.maxX < lx0 || s.minX > lx1 || s.maxY < ly0 || s.minY > ly1) return@filter false
        val step = max(1, s.n / 24)
        var inside = 0; var total = 0
        var i = 0
        while (i < s.n) { if (s.w(i) > 0f) { total++; if (inLasso(s.x(i), s.y(i))) inside++ }; i += step }
        total > 0 && inside * 2 >= total
    }
    val texts = if ("text" !in what) emptyList() else pg.texts.filter { t -> t !== draftHides && t.bounds().let { b -> inLasso(b.centerX(), b.centerY()) } }
    val images = if ("image" !in what) emptyList() else pg.images.filter { im -> val b = im.bounds(); inLasso(b.centerX(), b.centerY()) }
    // Markierungen auf PDF-Text (die in ausgewählten Textfeldern gehören zum Feld und wandern mit)
    val ownHl = highlightsIn(pg, texts).toHashSet()
    val hls = pg.highlights.filter { h ->
        if ("hilite" !in what || h in ownHl || h.rects.size < 4) return@filter false
        var tot = 0; var inside = 0; var k = 0
        while (k + 3 < h.rects.size) { tot++; if (inLasso((h.rects[k] + h.rects[k + 2]) / 2, (h.rects[k + 1] + h.rects[k + 3]) / 2)) inside++; k += 4 }
        tot > 0 && inside * 2 >= tot
    }
    if (strokes.isEmpty() && texts.isEmpty() && images.isEmpty() && hls.isEmpty()) return
    // genau eine Markierung umfahren: wie Antippen – mit Griffen, um die Länge zu ändern
    if (strokes.isEmpty() && texts.isEmpty() && images.isEmpty() && hls.size == 1) {
        val r = hls[0].rects
        val cx = screenX((r[0] + r[2]) / 2, p); val cy = screenY((r[1] + r[3]) / 2, p)
        mainHandler.post { editHighlightAt(cx, cy) }
        return
    }
    val b = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
    strokes.forEach { b.union(it.minX, it.minY, it.maxX, it.maxY) }
    texts.forEach { b.union(it.bounds()) }
    images.forEach { b.union(it.bounds()) }
    for (h in hls) { var k = 0; while (k + 3 < h.rects.size) { b.union(h.rects[k], h.rects[k + 1], h.rects[k + 2], h.rects[k + 3]); k += 4 } }
    cropping = false
    setSel(Selection(p, strokes, texts, b, images, hls))
    selDx = 0f; selDy = 0f
    listener?.onSelectionChanged(strokes.size + texts.size + images.size + hls.size)
}

/** Ausschnitt: Seite samt Notizen im Umriss als Bild aufnehmen (Freihand: außerhalb bleibt es durchsichtig). */
internal fun DocumentView.finishSnip(p: Int) {
    val d = doc ?: return
    val r = renderer ?: return
    val b = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
    for (k in 0 until lassoN) b.union(lasso[2 * k], lasso[2 * k + 1])
    if (!b.intersect(ext(p)) || b.width() < 6f || b.height() < 6f) return
    val free = !cfg.snipRect
    if (free) {
        // nur ein Strich ohne Fläche (hin und zurück, gerade Linie): das gäbe ein unsichtbares Bild.
        // Fläche wie beim Freistellen (gerade/ungerade) zählen – eine Acht hebt sich so nicht auf
        val q = 4f
        val path = Path().apply {
            moveTo(lasso[0] * q, lasso[1] * q)
            for (k in 1 until lassoN) lineTo(lasso[2 * k] * q, lasso[2 * k + 1] * q)
            close(); fillType = Path.FillType.EVEN_ODD
        }
        val reg = android.graphics.Region()
        reg.setPath(path, android.graphics.Region((b.left * q).toInt() - 1, (b.top * q).toInt() - 1, (b.right * q).toInt() + 1, (b.bottom * q).toInt() + 1))
        var a = 0L
        val it = android.graphics.RegionIterator(reg); val rr = android.graphics.Rect()
        while (it.next(rr)) a += rr.width().toLong() * rr.height()
        if (a < 36 * q * q) return
    }
    clearSelection()
    // so scharf wie auf dem Bildschirm, mindestens 2 px/pt
    val px = max(scale, 2f).coerceAtMost(2400f / max(b.width(), b.height()))
    val bmp = runCatching { Bitmap.createBitmap(ceil(b.width() * px).toInt(), ceil(b.height() * px).toInt(), Bitmap.Config.ARGB_8888) }.getOrNull() ?: return
    val c = Canvas(bmp)
    if (!free) c.drawColor(Color.WHITE)
    c.scale(px, px)
    c.translate(-b.left, -b.top)
    // immer wie auf Papier, auch im Nachtmodus
    val wasNight = night
    if (wasNight) night = false
    try {
        val ref = refs[p]
        val ow = sizes[p].width; val h = sizes[p].height
        // nur der Ausschnitt: auf der metergroßen Leinwand sonst Millionen Musterlinien
        val e = ext(p).apply { intersect(b) }
        bmpPaint.colorFilter = null
        val endless = doc?.canvas == true
        if (endless) {
            // Leinwand: Papier in einem Stück, wie auf dem Bildschirm (getrennt gäbe es Nähte an der Seitenkante)
            paperPaint.color = ref.paper.bgColor
            c.drawRect(e, paperPaint)
            drawPattern(c, ref.paper, e)
        } else {
        if (e.left < 0f || e.top < 0f || e.right > ow || e.bottom > h) drawMargins(c, p, e, ow, h, cached = false)
        paperPaint.color = if (ref.blank) ref.paper.bgColor else Color.WHITE
        c.drawRect(0f, 0f, ow, h, paperPaint)
        }
        if (endless) Unit else if (ref.blank) {
            val full = RectF(0f, 0f, ow, h)
            ref.paper.template?.let { t -> templateLoader?.invoke(t)?.let { tb -> c.drawBitmap(tb, null, full, bmpPaint) } }
            drawPattern(c, ref.paper, full)
        } else {
            c.save()
            applyRot(c, ref)
            val ss = srcSize(ref.src)
            val base = r.base(ref.src)
            // die Seitenbilder liegen im Grafikspeicher – ein normales Bitmap kann sie nur als Kopie zeichnen
            fun soft(b: Bitmap) = if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
            if (base != null) c.drawBitmap(soft(base.bmp), null, RectF(0f, 0f, ss.width, ss.height), bmpPaint)
            tiles[p]?.let { t -> if (t.page == ref.src && (base == null || t.pxPerPt > base.pxPerPt * 1.05f)) c.drawBitmap(soft(t.bmp), null, t.rect, bmpPaint) }
            c.restore()
        }
        c.clipRect(e)
        syncImages = true
        try { d.peek(ref.id)?.let { pg -> if (pg.hasContent) recordInk(c, p, pg) } } finally { syncImages = false }
    } finally {
        if (wasNight) night = true
    }
    if (free) {
        // außerhalb des Umrisses wegnehmen – mit weicher Kante
        val path = Path()
        path.moveTo(lasso[0], lasso[1])
        for (k in 1 until lassoN) path.lineTo(lasso[2 * k], lasso[2 * k + 1])
        path.close()
        path.fillType = Path.FillType.INVERSE_EVEN_ODD
        val cut = Canvas(bmp)
        cut.scale(px, px)
        cut.translate(-b.left, -b.top)
        cut.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) })
    } else bmp.setHasAlpha(false)
    listener?.onSnip(pid(p), bmp, b)
    invalidate()
}

/** Aufgenommenen Ausschnitt als Bild an seine Stelle legen und auswählen – ziehen verschiebt ihn. */
fun DocumentView.addSnip(file: String, pageId: Int, area: RectF) {
    val d = doc ?: return
    val p = refs.indexOfFirst { it.id == pageId }
    if (p < 0) return
    val im = ImageItem(file, area.left, area.top, area.width(), area.height())
    history.touch(d, pageId)
    d.page(pageId).images.add(im)
    changed(listOf(pageId))
    cropping = false
    setSel(Selection(p, emptyList(), emptyList(), im.bounds(), listOf(im)))
    selDx = 0f; selDy = 0f
    listener?.onSelectionChanged(1)
    invalidate()
}

/** Liegt (sx, sy) auf der Auswahl? [loose] = mit 14 dp Rand (Finger, Lasso), sonst genau im Kasten. */
/** Stift mit Schreibwerkzeug setzt direkt auf einem ausgewählten Strich oder Textfeld an (dann wird verschoben, nicht geschrieben). */
internal fun DocumentView.penOnSelectedInk(sx: Float, sy: Float): Boolean {
    val s = sel ?: return false
    val lx = localX(sx, s.page); val ly = localY(sy, s.page)
    val tol = 10 * density / scale
    // Formen-Werkzeug: eine ausgewählte Fläche (Rechteck, Ellipse) lässt sich auch von innen anfassen und verschieben, wie ein Text
    if (tool == Tool.SHAPE && s.strokes.any { it.shape?.closed == true && insideFilled(it, lx, ly, true) }) return true
    return s.strokes.any { strokeNear(it, lx, ly, tol) } ||
        s.texts.any { it.bounds().apply { inset(-tol / 2, -tol / 2) }.contains(lx, ly) }
}

internal fun DocumentView.selectionHit(sx: Float, sy: Float, loose: Boolean = true): Boolean {
    val s = sel ?: return false
    val p = s.page
    val pad = if (loose) 14 * density / scale else 0f
    val lx = localX(sx, p); val ly = localY(sy, p)
    return lx in (s.bounds.left - pad)..(s.bounds.right + pad) && ly in (s.bounds.top - pad)..(s.bounds.bottom + pad)
}

internal fun DocumentView.finishMove() {
    val s = sel ?: return
    val d = doc ?: return
    // nur angetippt (Zittern des Stifts): nicht verschieben – sonst ein Rückgängig-Schritt und „PDF ungespeichert“ für nichts
    if (hypot(selDx, selDy) * scale < 4 * density) { selDx = 0f; selDy = 0f; return }
    // Zielseite: die unter dem Finger (sonst bleibt sie auf ihrer Seite)
    val t = pageAtScreen(lastSx, lastSy).takeIf { it >= 0 } ?: s.page
    // Versatz in Koordinaten der Zielseite, dann ganz auf die Seite einpassen
    var dx = selDx + lefts[s.page] - lefts[t]
    var dy = selDy + tops[s.page] - tops[t]
    val e = ext(t)
    val b = s.bounds
    dx = dx.coerceIn(e.left - b.left, max(e.left - b.left, e.right - b.right))
    dy = dy.coerceIn(e.top - b.top, max(e.top - b.top, e.bottom - b.bottom))
    val from = pid(s.page); val to = pid(t)
    history.touch(d, from)
    if (to != from) history.touch(d, to)
    val src = d.page(from); val dst = d.page(to)
    // Markierungen in den verschobenen Textfeldern wandern mit
    val hl = highlightsIn(src, s.texts)
    src.highlights.removeAll(hl.toSet()); dst.highlights.addAll(hl.map { it.translated(dx, dy) })
    // Links liegen als Fläche über dem, woraus sie angelegt wurden: ganz innerhalb der Auswahl → wandern mit
    val area = RectF(b).apply { inset(-4f, -4f) }
    val lk = src.links.filter { area.contains(it.rect) }
    src.links.removeAll(lk.toSet()); dst.links.addAll(lk.map { it.translated(dx, dy) })
    src.strokes.removeAll(s.strokes.toSet()); src.texts.removeAll(s.texts.toSet()); src.images.removeAll(s.images.toSet())
    val ns = s.strokes.map { it.translated(dx, dy) }
    val nt = s.texts.map { it.translated(dx, dy) }
    val ni = s.images.map { it.translated(dx, dy) }
    dst.strokes.addAll(ns); dst.texts.addAll(nt); dst.images.addAll(ni)
    // Markierungen kleben am PDF-Text und bleiben, wo sie sind: Rahmen nur um das Bewegte, Markierungen weiter ausgewählt (gleiche Seite)
    val nb = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
    ns.forEach { nb.union(it.minX, it.minY, it.maxX, it.maxY) }; nt.forEach { nb.union(it.bounds()) }; ni.forEach { nb.union(it.bounds()) }
    sel = if (s.highlights.isEmpty()) Selection(t, ns, nt, RectF(b).apply { offset(dx, dy) }, ni)
        else Selection(t, ns, nt, nb, ni, if (t == s.page) s.highlights else emptyList())
    selDx = 0f; selDy = 0f
    changed(listOf(from, to).distinct())
}

fun DocumentView.setDraft(page: Int, t: TextBox, hides: TextBox?, cursor: Int = -1, selFrom: Int = -1) {
    draftCursor = cursor
    draftSelFrom = if (selFrom == cursor) -1 else selFrom
    if (draft == null) { mainHandler.removeCallbacks(blink); mainHandler.postDelayed(blink, 530) }
    if (hides !== draftHides || page != draftPage) {
        if (draftPage in refs.indices) pictures.remove(pid(draftPage))
        if (page in refs.indices) pictures.remove(pid(page))
    }
    draftPage = page; draft = t; draftHides = hides; caretOn = true
    invalidate()
}

fun DocumentView.clearDraft() {
    val p = draftPage
    draft = null; draftHides = null; draftPage = -1; extraBottom = 0f
    mainHandler.removeCallbacks(blink)
    if (p in refs.indices) pictures.remove(pid(p))
    clamp(); invalidate()
}

internal fun DocumentView.drawDraft(c: Canvas, t: TextBox) {
    val empty = t.text.isBlank()
    if (t.kind == TextKind.NOTE) {
        // Symbol + aufgeklappter Text daneben (wie eine Sprechblase)
        drawText(c, t)
        val body = t.noteBody()
        val bb = body.bounds(RectF()).apply { inset(-t.size * 0.3f, -t.size * 0.2f); if (empty) right = left + t.size * 6f }
        dotPaint.color = if (night) 0xFF3A3524.toInt() else 0xFFFFF6C8.toInt()
        c.drawRect(bb, dotPaint)
        if (!empty) drawText(c, body)
        t.bounds(tmpRect).union(bb)
    } else {
        // eine leere Tabelle besteht nur aus Trennzeichen – ihr Gitter trotzdem zeigen
        if (!empty || t.kind == TextKind.TABLE) drawText(c, t)
        if (t.kind == TextKind.TABLE) drawColHandles(c, t)
        drawMoveHandle(c, t)
        if (t.kind == TextKind.TEXT) drawWidthHandle(c, t)
        t.bounds(tmpRect)
        // beim Schreiben zeigt der Rahmen, wo umgebrochen wird
        if (t.kind == TextKind.TEXT && t.wrapW > 0f) tmpRect.right = max(tmpRect.right, t.x + t.wrapW)
    }
    val b = tmpRect
    val pad = 3f / scale
    b.inset(-pad, -pad)
    lassoPaint.strokeWidth = 1.2f / scale
    lassoPaint.pathEffect = draftDash
    c.drawRect(b, lassoPaint)
    // Auswahl: Fläche je Zeichen (gleiche Zeile)
    if (draftSelFrom >= 0 && draftCursor >= 0) {
        dotPaint.color = (paperAccent and 0xFFFFFF) or 0x50000000
        val src = if (t.kind == TextKind.NOTE) t.noteBody() else t
        for (i in min(draftSelFrom, draftCursor) until max(draftSelFrom, draftCursor).coerceAtMost(src.text.length)) {
            val (x0, y0) = caretAt(src, i); val (x1, y1) = caretAt(src, i + 1)
            if (abs(y1 - y0) > 0.01f || x1 <= x0) continue
            c.drawRect(x0, y0 - src.size * 0.88f, x1, y0 + src.size * 0.26f, dotPaint)
        }
    }
    if (caretOn) {
        val (cx, base) = caretAt(t, draftCursor)
        dotPaint.color = paperAccent
        val w = max(1f / scale, t.size * 0.06f)
        c.drawRect(cx + w, base - t.size * 0.85f, cx + 2.5f * w, base + t.size * 0.2f, dotPaint)
    }
}

/**
 * Lage des Cursors vor Zeichen [index] (-1 = am Ende): Ende des bis dahin gesetzten Texts. Ein unsichtbares Zeichen
 * dahinter sorgt dafür, dass auch eine gerade begonnene leere Zeile (nach Enter) eine Lage hat.
 */
internal fun caretAt(t: TextBox, index: Int): Pair<Float, Float> {
    if (t.kind == TextKind.NOTE) return caretAt(t.noteBody(), index)
    val n = t.text.length
    val k = if (index < 0 || index > n || t.kind == TextKind.FORMULA) n else index
    t.layout().carets?.let { c -> return t.x + c[2 * k] to t.y + c[2 * k + 1] }
    val l = TextBox(t.x, t.y, t.size, t.color, t.text.substring(0, k) + "\u200B", t.kind, t.lang).layout()
    val last = l.runs.lastOrNull() ?: return t.x to t.y + t.size * 0.92f
    return t.x + last.x + TextLayout.measure(last.text, last.size, last.mono) to t.y + last.y
}

/** Liegt der Bildschirmpunkt im gerade getippten Text? */
internal fun DocumentView.draftHit(sx: Float, sy: Float): Boolean {
    val t = draft ?: return false
    if (draftPage !in refs.indices) return false
    val tol = max(4f, 10f * density / scale)
    val b = (if (t.kind == TextKind.NOTE) t.noteBody() else t).bounds(RectF()).apply { inset(-tol, -tol) }
    return b.contains(localX(sx, draftPage), localY(sy, draftPage))
}

internal fun DocumentView.draftIndexAtScreen(sx: Float, sy: Float): Int {
    val t = draft ?: return 0
    return draftIndexAt(t, localX(sx, draftPage), localY(sy, draftPage))
}

/** Auswahl im Entwurf ziehen. */
internal fun DocumentView.draftTouch(e: MotionEvent): Boolean {
    when (e.actionMasked) {
        MotionEvent.ACTION_MOVE -> draft?.let { t ->
            val i = draftIndexAtScreen(e.x, e.y)
            // in einer Tabelle über die Zelle hinaus: ab hier werden Zellen markiert
            if (t.kind == TextKind.TABLE && TextFormat.cellAt(t.text, i) != TextFormat.cellAt(t.text, draftDrag)) {
                listener?.onDraftCells(draftDrag, 0, e.x, e.y); listener?.onDraftCells(i, 1, e.x, e.y)
                draftDrag = -1; cellDrag = true
            } else listener?.onDraftSelect(draftDrag, i)
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> draftDrag = -1
    }
    return true
}

/** Antippen im Entwurf: Cursor dorthin; zweimal kurz hintereinander = Wort auswählen. false = nicht im Entwurf. */
internal fun DocumentView.draftTap(sx: Float, sy: Float): Boolean {
    val t = draft ?: return false
    if (!draftHit(sx, sy)) return false
    val i = draftIndexAtScreen(sx, sy)
    val now = SystemClock.uptimeMillis()
    val src = if (t.kind == TextKind.NOTE) t.noteBody() else t
    if (now - draftTapT < 400 && abs(i - draftTapIdx) <= 1) {
        val s = src.text
        fun w(k: Int) = k in s.indices && s[k].isLetterOrDigit()
        var a = i.coerceIn(0, s.length); var b = a
        if (!w(a) && w(a - 1)) a--
        b = a
        while (a > 0 && w(a - 1)) a--
        while (w(b)) b++
        listener?.onDraftSelect(a, b)
        draftTapT = 0L
    } else {
        listener?.onDraftCursor(i)
        draftTapT = now; draftTapIdx = i
    }
    return true
}

/** Nächste Cursor-Stelle im Entwurf zu einem Punkt auf der Seite. */
internal fun DocumentView.draftIndexAt(t: TextBox, x: Float, y: Float): Int {
    // Formel: der Cursor steht immer am Ende (siehe caretAt) – ein Tipp darf ihn nicht unsichtbar an den Anfang setzen
    if (t.kind == TextKind.FORMULA) return t.text.length
    var best = t.text.length; var bd = Float.MAX_VALUE
    for (k in 0..t.text.length) {
        val (cx, base) = caretAt(t, k)
        val d = abs(cx - x) + abs(base - t.size * 0.35f - y) * 3f
        if (d < bd) { bd = d; best = k }
    }
    return best
}

/** Entwurf über [visibleBottom] (Pixel im View) halten, z. B. über der Tastatur. */
fun DocumentView.revealDraft(visibleBottom: Int) {
    val t = draft ?: return
    val p = draftPage
    if (p !in refs.indices) return
    extraBottom = max(0f, (height - visibleBottom).toFloat())
    // ein großes Feld (Tabelle, langer Text) passt oft nicht ganz darüber: dann nur die Zeile mit dem Cursor
    val b = t.bounds()
    if ((b.height() * scale) > visibleBottom - 96 * density) {
        val (_, base) = caretAt(t, draftCursor)
        b.set(b.left, base - t.size * 1.2f, b.right, base + t.size * 0.6f)
    }
    val top = screenY(b.top, p); val bot = screenY(b.bottom, p)
    val m = 48 * density
    if (bot > visibleBottom - m) ty -= bot - (visibleBottom - m)
    else if (top < m) ty += m - top
    clamp(); reportPage(); scheduleSettle(); invalidate()
}

/** Markierungen, die ganz in einem der Textfelder [texts] liegen (die gehören zu deren Text). */
internal fun highlightsIn(pg: PageInk, texts: List<TextBox>): List<Highlight> {
    if (texts.isEmpty() || pg.highlights.isEmpty()) return emptyList()
    val boxes = texts.map { it.bounds().apply { inset(-2f, -2f) } }
    return pg.highlights.filter { h ->
        var i = 0; var inside = h.rects.size >= 4
        while (inside && i + 3 < h.rects.size) {
            val cx = (h.rects[i] + h.rects[i + 2]) / 2; val cy = (h.rects[i + 1] + h.rects[i + 3]) / 2
            inside = boxes.any { it.contains(cx, cy) }
            i += 4
        }
        inside
    }
}

/** Finger tippt auf ein Kästchen am Zeilenanfang (Text oder Tabellenzelle): abhaken bzw. wieder öffnen. */
internal fun DocumentView.toggleBoxAt(sx: Float, sy: Float): Boolean {
    val d = doc ?: return false
    val p = pageAtScreen(sx, sy)
    if (p < 0) return false
    val pg = d.peek(pid(p)) ?: return false
    val x = localX(sx, p); val y = localY(sy, p)
    val tol = 6 * density / scale
    for (t in pg.texts.asReversed()) {
        if (t === draftHides || t.kind != TextKind.TEXT && t.kind != TextKind.TABLE) continue
        if (!t.bounds().apply { inset(-tol, -tol) }.contains(x, y)) continue
        val c = t.layout().carets ?: continue
        for (i in t.text.indices) {
            val ch = t.text[i]
            if (ch != TextLayout.BOX_OPEN && ch != TextLayout.BOX_DONE) continue
            val cx = t.x + c[2 * i]; val base = t.y + c[2 * i + 1]
            if (x < cx - tol || x > cx + t.size * 0.8f + tol || y < base - t.size * 0.8f - tol || y > base + t.size * 0.2f + tol) continue
            val nt = TextFormat.toggleBox(t.text, i) ?: continue
            val id = pid(p)
            history.touch(d, id)
            pg.texts[pg.texts.indexOf(t)] = t.with(text = nt, spans = t.spans)
            changed(listOf(id))
            return true
        }
    }
    return false
}

/** Spaltengrenze der Tabelle im Entwurf unter dem Bildschirmpunkt: Spalte links davon, sonst -1. */
internal fun DocumentView.colBorderAt(sx: Float, sy: Float): Int {
    val t = draft ?: return -1
    if (t.kind != TextKind.TABLE || draftPage !in refs.indices) return -1
    val xs = t.layout().cols ?: return -1
    val tol = 12 * density
    val top = screenY(t.y, draftPage); val bot = screenY(t.y + t.layout().height, draftPage)
    if (sy < top - 34 * density || sy > bot) return -1
    for (j in xs.size - 1 downTo 1) if (abs(sx - screenX(t.x + xs[j], draftPage)) < tol) return j - 1
    return -1
}

/** Spaltenbreite ziehen (am Rand des Fingers bzw. Stifts). */
internal fun DocumentView.colDragTouch(e: MotionEvent): Boolean {
    val t = draft
    when (e.actionMasked) {
        MotionEvent.ACTION_MOVE -> if (t != null) {
            val xs = t.layout().cols
            if (xs != null && colDrag + 1 < xs.size) {
                val w = localX(e.x, draftPage) - (t.x + xs[colDrag])
                listener?.onTableColWidth(colDrag, w.coerceAtLeast(t.size * 1.5f))
            }
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { colDrag = -1; invalidate() }
    }
    return true
}

/** Breitengriff: rechts in der Mitte des getippten Textfelds (Seiten-Koordinaten). */
internal fun DocumentView.draftWidthRect(t: TextBox): RectF {
    val b = t.bounds()
    val right = if (t.wrapW > 0f) max(b.right, t.x + t.wrapW) else b.right
    val u = density / scale
    return RectF(right + 2f * u, b.centerY() - 14f * u, right + 9f * u, b.centerY() + 14f * u)
}

internal fun DocumentView.drawWidthHandle(c: Canvas, t: TextBox) {
    val r = draftWidthRect(t)
    dotPaint.color = paperAccent
    val rad = (r.width() / 2f)
    c.drawRoundRect(r, rad, rad, dotPaint)
}

internal fun DocumentView.draftWidthHit(sx: Float, sy: Float): Boolean {
    val t = draft ?: return false
    if (t.kind != TextKind.TEXT || draftPage !in refs.indices) return false
    val r = draftWidthRect(t); val tol = 14f * density / scale
    val x = localX(sx, draftPage); val y = localY(sy, draftPage)
    return x >= r.left - tol && x <= r.right + tol && y >= r.top - tol && y <= r.bottom + tol
}

internal fun DocumentView.draftWidthTouch(e: MotionEvent): Boolean {
    val t = draft
    when (e.actionMasked) {
        MotionEvent.ACTION_MOVE -> if (t != null) {
            val room = ext(draftPage).right - t.x
            listener?.onDraftWidth((localX(e.x, draftPage) - t.x).coerceIn(t.size * 3f, max(room, t.size * 3f)))
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> draftWidth = false
    }
    return true
}

/** Griff zum Verschieben: oben links am Entwurf (Seiten-Koordinaten). */
internal fun DocumentView.draftMoveRect(t: TextBox): RectF {
    val u = 6f * density / scale
    val b = t.bounds()
    return RectF(b.left - 5.2f * u, b.top - 5.2f * u, b.left - 1.2f * u, b.top - 1.2f * u)
}

internal fun DocumentView.draftMoveHit(sx: Float, sy: Float): Boolean {
    val t = draft ?: return false
    if (draftPage !in refs.indices) return false
    val r = draftMoveRect(t); val tol = 10f * density / scale
    val x = localX(sx, draftPage); val y = localY(sy, draftPage)
    return x >= r.left - tol && x <= r.right + tol && y >= r.top - tol && y <= r.bottom + tol
}

internal fun DocumentView.draftMoveTouch(e: MotionEvent): Boolean {
    when (e.actionMasked) {
        MotionEvent.ACTION_MOVE -> {
            val x = localX(e.x, draftPage); val y = localY(e.y, draftPage)
            listener?.onDraftMove(x - dmX, y - dmY); dmX = x; dmY = y
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> draftMove = false
    }
    return true
}

internal fun DocumentView.cellDragTouch(e: MotionEvent): Boolean {
    val i = draftIndexAtScreen(e.x, e.y)
    when (e.actionMasked) {
        MotionEvent.ACTION_MOVE -> listener?.onDraftCells(i, 1, e.x, e.y)
        MotionEvent.ACTION_UP -> { cellDrag = false; listener?.onDraftCells(i, 2, e.x, e.y) }
        MotionEvent.ACTION_CANCEL -> cellDrag = false
    }
    return true
}

/** Griff zum Verschieben zeichnen: Kreis mit Kreuz (vier Richtungen). */
internal fun DocumentView.drawMoveHandle(c: Canvas, t: TextBox) {
    val r = draftMoveRect(t)
    dotPaint.color = paperAccent
    c.drawCircle(r.centerX(), r.centerY(), r.width() / 2, dotPaint)
    dotPaint.color = onPaperAccent
    val cx = r.centerX(); val cy = r.centerY()
    val k = r.width() * 0.34f; val w = r.width() * 0.05f; val a = r.width() * 0.12f
    c.drawRect(cx - k + a, cy - w, cx + k - a, cy + w, dotPaint)
    c.drawRect(cx - w, cy - k + a, cx + w, cy + k - a, dotPaint)
    // Pfeilspitzen in alle vier Richtungen
    tmpPath.rewind()
    tmpPath.moveTo(cx, cy - k); tmpPath.lineTo(cx - a, cy - k + a * 1.2f); tmpPath.lineTo(cx + a, cy - k + a * 1.2f); tmpPath.close()
    tmpPath.moveTo(cx, cy + k); tmpPath.lineTo(cx - a, cy + k - a * 1.2f); tmpPath.lineTo(cx + a, cy + k - a * 1.2f); tmpPath.close()
    tmpPath.moveTo(cx - k, cy); tmpPath.lineTo(cx - k + a * 1.2f, cy - a); tmpPath.lineTo(cx - k + a * 1.2f, cy + a); tmpPath.close()
    tmpPath.moveTo(cx + k, cy); tmpPath.lineTo(cx + k - a * 1.2f, cy - a); tmpPath.lineTo(cx + k - a * 1.2f, cy + a); tmpPath.close()
    c.drawPath(tmpPath, dotPaint)
}

/** Griffe der Tabelle im Entwurf (Seiten-Koordinaten): Zeile links, Spalte oben, „+“ rechts und unten. */
private fun DocumentView.tableHandles(t: TextBox): List<Pair<Int, RectF>> {
    val l = t.layout(); val xs = l.cols ?: return emptyList(); val ys = l.rows ?: return emptyList()
    val (r, c) = TextFormat.cellAt(t.text, if (draftCursor < 0) t.text.length else draftCursor)
    val u = 6f * density / scale
    val out = ArrayList<Pair<Int, RectF>>()
    if (r + 1 < ys.size) { val h = ys[r + 1] - ys[r]; out.add(0 to RectF(t.x - 5.4f * u, t.y + ys[r] + h * 0.25f, t.x - 3.6f * u, t.y + ys[r + 1] - h * 0.25f)) }
    if (c + 1 < xs.size) { val m = (xs[c] + xs[c + 1]) / 2; out.add(1 to RectF(t.x + m - 3f * u, t.y - 3.2f * u, t.x + m + 3f * u, t.y - 1.4f * u)) }
    out.add(2 to RectF(t.x + l.width / 2 - 2f * u, t.y + l.height + 1.2f * u, t.x + l.width / 2 + 2f * u, t.y + l.height + 5.2f * u))
    out.add(3 to RectF(t.x + l.width + 1.2f * u, t.y + l.height / 2 - 2f * u, t.x + l.width + 5.2f * u, t.y + l.height / 2 + 2f * u))
    return out
}

/** Griff unter dem Bildschirmpunkt (0 Zeile, 1 Spalte, 2/3 anhängen), sonst -1. */
internal fun DocumentView.tableHandleAt(sx: Float, sy: Float): Int {
    val t = draft ?: return -1
    if (t.kind != TextKind.TABLE || draftPage !in refs.indices) return -1
    val x = localX(sx, draftPage); val y = localY(sy, draftPage)
    val tol = 10f * density / scale
    return tableHandles(t).firstOrNull { (_, r) -> x >= r.left - tol && x <= r.right + tol && y >= r.top - tol && y <= r.bottom + tol }?.first ?: -1
}

/** Griffe über den Spaltengrenzen der Tabelle im Entwurf (zum Ziehen der Breite) und die Zeilen-/Spalten-/Plus-Griffe. */
internal fun DocumentView.drawColHandles(c: Canvas, t: TextBox) {
    val xs = t.layout().cols ?: return
    val r = 6f * density / scale
    val acc = paperAccent
    // markierte Zellen
    val ys = t.layout().rows
    cellSel?.let { s ->
        if (ys != null && s[2] + 1 < ys.size && s[3] + 1 < xs.size) {
            dotPaint.color = (acc and 0xFFFFFF) or 0x40000000
            c.drawRect(t.x + xs[s[1]], t.y + ys[s[0]], t.x + xs[s[3] + 1], t.y + ys[s[2] + 1], dotPaint)
        }
    }
    t.layout().rows?.let { yb ->
        for (j in 1 until yb.size) {
            dotPaint.color = if (rowDrag == j - 1) acc else (acc and 0xFFFFFF) or 0x99000000.toInt()
            c.drawCircle(t.x - r * 2.3f, t.y + yb[j], r * 0.8f, dotPaint)
            c.drawRect(t.x - r * 1.5f, t.y + yb[j] - r * 0.25f, t.x, t.y + yb[j] + r * 0.25f, dotPaint)
        }
    }
    for ((what, h) in tableHandles(t)) {
        dotPaint.color = acc
        if (what <= 1) c.drawRoundRect(h, r, r, dotPaint)
        else {
            c.drawCircle(h.centerX(), h.centerY(), h.width() / 2, dotPaint)
            dotPaint.color = onPaperAccent
            val k = h.width() * 0.28f; val w = h.width() * 0.07f
            c.drawRect(h.centerX() - k, h.centerY() - w, h.centerX() + k, h.centerY() + w, dotPaint)
            c.drawRect(h.centerX() - w, h.centerY() - k, h.centerX() + w, h.centerY() + k, dotPaint)
        }
    }
    for (j in 1 until xs.size) {
        dotPaint.color = if (colDrag == j - 1) paperAccent else (paperAccent and 0xFFFFFF) or 0x99000000.toInt()
        c.drawCircle(t.x + xs[j], t.y - r * 2.2f, r, dotPaint)
        c.drawRect(t.x + xs[j] - r * 0.25f, t.y - r * 1.4f, t.x + xs[j] + r * 0.25f, t.y, dotPaint)
    }
}

/** Zeilengrenze der Tabelle im Entwurf unter dem Bildschirmpunkt (Knopf links oder die Linie selbst): Zeile darüber, sonst -1. */
internal fun DocumentView.rowBorderAt(sx: Float, sy: Float): Int {
    val t = draft ?: return -1
    if (t.kind != TextKind.TABLE || draftPage !in refs.indices) return -1
    val l = t.layout(); val ys = l.rows ?: return -1
    val tol = 14 * density
    val left = screenX(t.x, draftPage); val right = screenX(t.x + l.width, draftPage)
    if (sx < left - 36 * density || sx > right) return -1
    for (j in ys.size - 1 downTo 1) if (abs(sy - screenY(t.y + ys[j], draftPage)) < tol) return j - 1
    return -1
}

internal fun DocumentView.rowDragTouch(e: MotionEvent): Boolean {
    val t = draft
    when (e.actionMasked) {
        MotionEvent.ACTION_MOVE -> if (t != null) {
            val ys = t.layout().rows
            if (ys != null && rowDrag + 1 < ys.size) listener?.onTableRowHeight(rowDrag, (localY(e.y, draftPage) - (t.y + ys[rowDrag])).coerceAtLeast(0f))
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { rowDrag = -1; invalidate() }
    }
    return true
}
