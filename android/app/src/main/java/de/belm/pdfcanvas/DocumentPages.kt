package de.belm.pdfcanvas

import android.util.SizeF
import de.belm.pdfcanvas.DocumentView.Companion.GAP_PT
import de.belm.pdfcanvas.DocumentView.Companion.MM90
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// DocumentView: Seiten und Ränder bearbeiten (einfügen, löschen, verschieben, drehen, Papier).

internal fun DocumentView.changed(ids: Collection<Int>) {
    val d = doc ?: return
    ids.forEach { pictures.remove(it) }
    selNode?.node?.discardDisplayList(); selNode = null
    if (history.commit(d)) {
        listener?.onHistoryChanged(); listener?.onInkChanged()
    }
    invalidate()
}

/** Nach Änderungen an der Seitenfolge: neu aufbauen, Position halten. */
internal fun DocumentView.layoutChangedKeep(goTo: Int? = null) {
    val (ap, off) = anchorAt(height / 2f)
    clearSelection()
    pictures.clear(); tiles.clear()
    relayout()
    if (goTo != null) goToPage(goTo) else restoreAnchor(ap.coerceAtMost(sizes.size - 1), off, height / 2f)
    lastReportedPage = -1; reportPage()
    scheduleSettle(); invalidate()
}

/** Ränder der Seite [p] in pt: links, oben, rechts, unten. */
fun DocumentView.margins(p: Int): FloatArray = doc?.peek(pid(p))?.let { floatArrayOf(it.marginL, it.marginT, it.marginPt, it.marginB) } ?: FloatArray(4)

fun DocumentView.marginPaperOf(p: Int): Paper = marginPaper(p)

/** Angezeigte Seitengröße in pt (nach Drehung) – Grundlage für Ränder, die sich auf die Anzeige beziehen. */
fun DocumentView.originalSize(p: Int): SizeF = sizes[p]

/**
 * Ränder setzen (pt). Inhalt darf nicht außerhalb landen – dann wird auf das Nötige begrenzt.
 * Liefert eine Meldung oder "" bei Erfolg.
 */
/** [keepWidths]: nur das Papier ändern, jede Seite behält ihre eigenen Randbreiten. */
fun DocumentView.setMargins(pages: Collection<Int>, l: Float, t: Float, r: Float, b: Float, paper: Paper?, keepWidths: Boolean = false): String {
    val d = doc ?: return ""
    endGesture()
    val (ap, off) = anchorAt(height / 2f)
    var limited = 0
    for (p in pages) {
        if (p !in refs.indices) continue
        val id = pid(p)
        val pg = d.page(id)
        val w = sizes[p].width; val h = sizes[p].height
        val cb = pg.contentBounds()
        var nl = l; var nt = t; var nr = r; var nb = b
        if (keepWidths) { nl = pg.marginL; nt = pg.marginT; nr = pg.marginPt; nb = pg.marginB }
        if (cb != null) {
            // nie Inhalt abschneiden
            val needL = max(0f, -cb.left); val needT = max(0f, -cb.top)
            val needR = max(0f, cb.right - w); val needB = max(0f, cb.bottom - h)
            if (nl < needL - 0.5f || nt < needT - 0.5f || nr < needR - 0.5f || nb < needB - 0.5f) limited++
            nl = max(nl, needL); nt = max(nt, needT); nr = max(nr, needR); nb = max(nb, needB)
        }
        history.touch(d, id)
        pg.marginL = nl; pg.marginT = nt; pg.marginPt = nr; pg.marginB = nb
        if (paper != null) pg.paper = paper
        pictures.remove(id)
    }
    relayout(); restoreAnchor(ap, off, height / 2f)
    changed(pages.filter { it in refs.indices }.map { pid(it) })
    if (pages.size == 1) showPageWidth(pages.first())
    return if (limited > 0) L.t("Wo Notizen im Rand stehen, wurde der Rand nur so weit wie möglich verkleinert") else ""
}

/** Papier im Rand setzen: [side] 0 links, 1 oben, 2 rechts, 3 unten; -1 = ganzer Rand (eigene Randseiten fallen weg). */
fun DocumentView.setMarginPaper(pages: Collection<Int>, side: Int, paper: Paper) {
    val d = doc ?: return
    val ids = pages.filter { it in refs.indices }.map { pid(it) }
    for (id in ids) {
        val pg = d.page(id)
        history.touch(d, id)
        if (side < 0) { pg.paper = paper; pg.sides = PageInk.NO_SIDES }
        else pg.sides = pg.sides.toMutableList().also { it[side] = paper }
        pictures.remove(id)
    }
    changed(ids)
    invalidate()
}

/** Rand-Knopf: rechts 0 -> 90 mm -> eine Seitenbreite -> 0 (Schnellweg). */
fun DocumentView.cycleMargin(): String {
    val p = currentPage()
    val m = margins(p)
    val w = sizes[p].width
    val next = floatArrayOf(0f, MM90, w).firstOrNull { it > m[2] + 0.5f } ?: 0f
    val msg = setMargins(listOf(p), m[0], m[1], next, m[3], null)
    return msg.ifEmpty { if (next == 0f) L.t("Seite {0}: Rand rechts eingefahren", p + 1) else L.t("Seite {0}: Rand rechts +{1} mm", p + 1, (next / MM).roundToInt()) }
}

internal fun DocumentView.showPageWidth(p: Int) {
    val e = ext(p)
    val target = width / (e.width() + 2 * GAP_PT)
    val left = tx + (lefts[p] + e.left) * scale
    if (left >= 0f && left + e.width() * scale <= width) return
    val (ap, off) = anchorAt(height / 2f)
    scale = target.coerceIn(minScale, maxScale)
    tx = -(lefts[p] + e.left - GAP_PT) * scale
    restoreAnchor(ap, off, height / 2f)
    tiles.clear(); scheduleSettle(); invalidate()
}

fun DocumentView.clearCurrentPage(): Int {
    val d = doc ?: return -1
    val p = currentPage()
    val id = pid(p)
    val pg = d.page(id)
    if (!pg.hasContent) return -1
    clearSelection()
    history.touch(d, id)
    d.droppedInk = true
    pg.strokes.clear(); pg.texts.clear(); pg.highlights.clear(); pg.images.clear(); pg.links.clear()
    changed(listOf(id))
    return p
}

/**
 * [count] leere Seiten (Karo/Linien/leer) in Größe der Seite [after] dahinter einfügen – ein Rückgängig-Schritt.
 * [after] = -1: ganz vorne.
 */
fun DocumentView.insertBlank(after: Int, paper: Paper, size: SizeF? = null, count: Int = 1) {
    val d = doc ?: return
    endGesture()
    val ref = after.coerceIn(0, maxOf(0, sizes.size - 1))
    val s = size ?: if (ref in sizes.indices) sizes[ref] else SizeF(595f, 842f)
    history.touchLayout(d)
    val at = (after + 1).coerceIn(0, d.layout.size)
    for (k in 0 until count.coerceIn(1, 200)) {
        val id = d.nextId()
        d.layout.add(at + k, PageRef(id, -1, 0, s.width, s.height, paper))
    }
    changed(emptyList())
    layoutChangedKeep(goTo = at)
}

/**
 * Papier aller leeren Seiten umstellen (mit Rückgängig): die eingefügten und – mit [all] (Heft) – auch die der PDF.
 * Deren Muster steckt fest in der Datei, darum werden sie zu eingefügten Seiten (Notizen bleiben, wo sie sind).
 * [own]: Auswahl samt Vorlage; das Heft merkt sie sich für neue Seiten und Ränder.
 */
fun DocumentView.setNotebookPaper(own: Paper, all: Boolean) {
    val d = doc ?: return
    val page = if (own.template != null) own.copy(pattern = Pattern.PLAIN) else own
    history.touchLayout(d)
    for (i in d.layout.indices) {
        val r = d.layout[i]
        if (r.blank) d.layout[i] = PageRef(r.id, -1, 0, r.w, r.h, page)
        else if (all) displaySize(r).let { s -> d.layout[i] = PageRef(r.id, -1, 0, s.width, s.height, page) }
    }
    // Ränder mit eigenem Papier ziehen mit
    val edge = own.copy(template = null)
    d.layout.forEach { r ->
        if (r.blank) d.peek(r.id)?.takeIf { it.paper != null && it.paper != edge }?.let { history.touch(d, r.id); it.paper = edge }
    }
    if (all || d.paper != null) d.paper = own
    changed(emptyList())
    layoutChangedKeep()
}

/** Leinwand wächst in Schritten von mindestens so viel (pt) … */
internal const val CANVAS_GROW_PT = 300 * MM
/** … bis höchstens so weit je Richtung (≈ 7 m; PDF-Seiten dürfen nicht beliebig groß werden). */
internal const val CANVAS_MAX_PT = 20000f
/** Leinwand-Muster wird in Blöcken dieser Größe (pt) um den sichtbaren Teil aufgenommen. */
internal const val CANVAS_PATTERN_CELL = 1024f

/**
 * Unendliche Leinwand: kommt die Ansicht einem Rand näher als eine Bildschirmbreite/-höhe, wächst er in diese Richtung
 * (ohne Rückgängig-Schritt; die Ansicht bleibt stehen). Gespeichert wird mit den Notizen.
 */
internal fun DocumentView.growCanvas() {
    val d = doc ?: return
    // während eines Flings nicht: computeScroll überschriebe die Ausgleichs-Verschiebung (Inhalt spränge); danach kommt settle
    if (!d.canvas || sizes.isEmpty() || width == 0 || !initialized || !scroller.isFinished) return
    val pg = d.page(pid(0))
    val e = ext(0)
    val vl = -tx / scale - lefts[0]; val vr = (width - tx) / scale - lefts[0]
    val vt = -ty / scale - tops[0]; val vb = (height - ty) / scale - tops[0]
    val rx = vr - vl; val ry = vb - vt
    val gx = max(2 * rx, CANVAS_GROW_PT); val gy = max(2 * ry, CANVAS_GROW_PT)
    var grown = false
    if (vl - rx < e.left && pg.marginL < CANVAS_MAX_PT) { pg.marginL = min(pg.marginL + gx, CANVAS_MAX_PT); grown = true }
    if (vr + rx > e.right && pg.marginPt < CANVAS_MAX_PT) { pg.marginPt = min(pg.marginPt + gx, CANVAS_MAX_PT); grown = true }
    if (vt - ry < e.top && pg.marginT < CANVAS_MAX_PT) { pg.marginT = min(pg.marginT + gy, CANVAS_MAX_PT); grown = true }
    if (vb + ry > e.bottom && pg.marginB < CANVAS_MAX_PT) { pg.marginB = min(pg.marginB + gy, CANVAS_MAX_PT); grown = true }
    canvasMax[0] = max(canvasMax[0], pg.marginL); canvasMax[1] = max(canvasMax[1], pg.marginT)
    canvasMax[2] = max(canvasMax[2], pg.marginPt); canvasMax[3] = max(canvasMax[3], pg.marginB)
    if (!grown) return
    // neuer Rand oben schiebt die Seite nach unten: Ansicht mitnehmen (links macht relayout() das selbst)
    val top0 = tops[0]
    relayout()
    ty -= (tops[0] - top0) * scale
    ruler.cy += tops[0] - top0
    pictures.remove(pid(0))
    listener?.onInkChanged()
    invalidate()
}

/** Heft oder eingefügte letzte Seite: dahinter geht es mit einer weiteren Seite desselben Papiers weiter. */
internal fun DocumentView.canAppend(): Boolean {
    if (doc?.canvas == true) return false
    val last = refs.lastOrNull() ?: return false
    return doc?.paper != null || last.blank || listener?.endless() == true
}

internal fun DocumentView.appendPage() {
    val d = doc ?: return
    val last = refs.lastOrNull() ?: return
    val paper = d.paper?.let { if (it.template != null) it.copy(pattern = Pattern.PLAIN) else it } ?: if (last.blank) last.paper else basePaper
    insertBlank(refs.size - 1, paper)
}

/** Papier einer eingefügten Seite ändern (mit Rückgängig). */
fun DocumentView.setPagePaper(p: Int, paper: Paper) {
    val d = doc ?: return
    val r = refs.getOrNull(p) ?: return
    if (!r.blank) return
    history.touchLayout(d)
    d.layout[d.indexOf(r.id)] = PageRef(r.id, r.src, r.rot, r.w, r.h, paper)
    changed(emptyList())
    layoutChangedKeep()
}

fun DocumentView.deletePage(p: Int): Boolean {
    val d = doc ?: return false
    if (d.layout.size <= 1 || p !in d.layout.indices) return false
    endGesture()
    history.touchLayout(d)
    d.removePage(p)
    changed(emptyList())
    layoutChangedKeep(goTo = p.coerceAtMost(d.layout.size - 1))
    return true
}

/**
 * Mehrere Seiten ([from], beliebig verstreut) gemeinsam an die Stelle von Seite [to] ziehen – ihre Reihenfolge bleibt.
 * Nach oben gezogen landen sie vor [to], nach unten dahinter (wie beim Ziehen einer einzelnen Seite). Ein Rückgängig-Schritt.
 */
fun DocumentView.movePages(from: List<Int>, to: Int) {
    val d = doc ?: return
    endGesture()
    history.touchLayout(d)
    val first = moveGroup(d.layout, from, to)
    changed(emptyList())
    if (first != null) layoutChangedKeep(goTo = first)
}

/**
 * Einträge an [from] gemeinsam an die Stelle von [to] verschieben (Reihenfolge bleibt). Liefert die neue Position des
 * ersten, null wenn nichts zu tun ist ([to] gehört selbst dazu).
 */
internal fun <T> moveGroup(list: MutableList<T>, from: List<Int>, to: Int): Int? {
    val idx = from.filter { it in list.indices }.distinct().sorted()
    if (idx.isEmpty() || to !in list.indices || to in idx) return null
    val target = list[to]
    val down = to > idx.first()
    val moving = idx.map { list[it] }
    for (i in idx.asReversed()) list.removeAt(i)
    val ti = list.indexOfFirst { it === target }
    val at = if (down) ti + 1 else ti
    list.addAll(at, moving)
    return at
}

fun DocumentView.movePage(from: Int, to: Int) {
    val d = doc ?: return
    if (from !in d.layout.indices) return
    val t = to.coerceIn(0, d.layout.size - 1)
    if (t == from) return
    endGesture()
    history.touchLayout(d)
    d.layout.add(t, d.layout.removeAt(from))
    changed(emptyList())
    layoutChangedKeep(goTo = t)
}

/** Seite um 90° im Uhrzeigersinn drehen – Notizen drehen mit. */
fun DocumentView.rotatePage(p: Int): String {
    val d = doc ?: return ""
    val r = refs.getOrNull(p) ?: return ""
    endGesture()
    val id = r.id
    val pg = d.page(id)
    val w = sizes[p].width; val h = sizes[p].height
    val cb = pg.contentBounds()
    if (cb != null && (cb.left < -0.5f || cb.top < -0.5f || cb.right > w + 0.5f || cb.bottom > h + 0.5f))
        return L.t("Seite {0}: Im Rand stehen Notizen – zum Drehen erst in die Seite schieben", p + 1)
    history.touchLayout(d)
    history.touch(d, id)
    // Anzeige (x, y) -> gedreht (h - y, x)
    val ns = pg.strokes.map { s ->
        val pts = FloatArray(3 * s.n)
        for (k in 0 until s.n) { pts[3 * k] = h - s.y(k); pts[3 * k + 1] = s.x(k); pts[3 * k + 2] = s.w(k) }
        Stroke(s.tool, s.color, pts, s.n, s.shape, s.fill, s.dash)
    }
    val nt = pg.texts.map { t ->
        val b = t.bounds()
        val cx = h - b.centerY(); val cy = b.centerX()
        t.at(cx - b.width() / 2, cy - b.height() / 2)
    }
    val nh = pg.highlights.map { hl ->
        val q = FloatArray(hl.rects.size)
        var k = 0
        while (k + 3 < q.size) {
            val x0 = hl.rects[k]; val y0 = hl.rects[k + 1]; val x1 = hl.rects[k + 2]; val y1 = hl.rects[k + 3]
            q[k] = h - y1; q[k + 1] = x0; q[k + 2] = h - y0; q[k + 3] = x1
            k += 4
        }
        Highlight(q, hl.color, hl.text, hl.kind)
    }
    pg.strokes.clear(); pg.strokes.addAll(ns)
    pg.texts.clear(); pg.texts.addAll(nt)
    pg.highlights.clear(); pg.highlights.addAll(nh)
    // Links: Fläche mitdrehen
    val nl = pg.links.map { l -> PageLink(h - l.y1, l.x0, h - l.y0, l.x1, l.target, l.label) }
    pg.links.clear(); pg.links.addAll(nl)
    // Bilder bleiben aufrecht (wie Texte): nur die Mitte dreht mit, Größe und Zuschnitt bleiben; neue Seite ist h × w
    val ni = pg.images.map { im ->
        val cx = h - (im.y + im.h / 2); val cy = im.x + im.w / 2
        val nx = (cx - im.w / 2).coerceIn(0f, max(0f, h - im.w)); val ny = (cy - im.h / 2).coerceIn(0f, max(0f, w - im.h))
        ImageItem(im.file, nx, ny, im.w, im.h, im.cl, im.ct, im.cr, im.cb)
    }
    pg.images.clear(); pg.images.addAll(ni)
    pg.marginPt = 0f; pg.marginL = 0f; pg.marginT = 0f; pg.marginB = 0f
    d.layout[d.indexOf(id)] = r.rotated(90)
    changed(listOf(id))
    layoutChangedKeep()
    // nicht übersetzt: PageManager erkennt Erfolg an endsWith("gedreht") und zeigt den Text nicht
    return "Seite ${p + 1} gedreht"
}
