package de.belm.pdfcanvas

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// DocumentView: PDF-Text mit dem Finger lange drücken -> Wort ausgewählt, an den Griffen erweitern (auch über
// mehrere Seiten, am Bildschirmrand scrollt es mit), darüber eine kleine Leiste (Markieren, Kopieren) – wie bei Xodo.

private const val TS_HANDLE_DP = 9f
private val tsFill = Paint()
private val tsHandle = Paint(Paint.ANTI_ALIAS_FLAG)

/** Langes Drücken: Wort unter dem Finger auswählen. false = dort ist kein (schon gelesener) Text. */
internal fun DocumentView.selectWordAt(sx: Float, sy: Float): Boolean {
    val p = pageAtScreen(sx, sy)
    if (p < 0) return false
    val (chars, groups) = pageChars(p, quiet = true) ?: return false
    val lx = localX(sx, p); val ly = localY(sy, p)
    val i = nearestChar(lx, ly, null, chars, groups)
    if (i < 0) return false
    val c = chars[i]
    val tol = 8f * density / scale
    if (lx < c.x0 - tol || lx > c.x1 + tol || ly < c.y0 - tol || ly > c.y1 + tol) return false
    fun word(k: Int) = chars[k].ch.isLetterOrDigit() || chars[k].ch == '-' || chars[k].ch == '\''
    fun joined(a: Int, b: Int): Boolean {
        val x = chars[a]; val y = chars[b]
        val h = max(x.y1 - x.y0, 1f)
        return groups.getOrElse(a) { -1 } == groups.getOrElse(b) { -1 } &&
            abs((x.y0 + x.y1) / 2 - (y.y0 + y.y1) / 2) < h * 0.5f && y.x0 >= x.x0 - 1f && y.x0 - x.x1 < h * 0.25f
    }
    // knapp neben dem Wort (auf dem Leerzeichen): das Wort daneben
    var w = i
    if (chars[i].ch.isWhitespace()) {
        w = listOf(i - 1, i + 1).filter { it in chars.indices && !chars[it].ch.isWhitespace() }
            .minByOrNull { k -> abs((chars[k].x0 + chars[k].x1) / 2 - lx) } ?: return false
    }
    var a = w; var b = w
    if (word(w)) {
        while (a > 0 && word(a - 1) && joined(a - 1, a)) a--
        while (b < chars.size - 1 && word(b + 1) && joined(b, b + 1)) b++
    }
    clearSelection()
    tsChars.clear()
    if (!refs[p].blank && charCache.containsKey(refs[p].src)) tsChars[p] = chars to groups
    tsPage = p; tsEnd = p; tsA = a; tsB = b
    tsBar = null; tsPending = null
    tsRecompute()
    return true
}

/**
 * Antippen einer Markierung (Textmarker, unter-/durchgestrichen): sie wird wie Text ausgewählt – an den Griffen
 * lässt sie sich verlängern oder kürzen, die Leiste bietet Löschen und eine andere Art. false = dort ist keine.
 */
/** [kinds]: nur diese Arten (Werkzeug „Unterstreichen“ trifft nur Unter-/Durchgestrichenes); null = alle. */
internal fun DocumentView.editHighlightAt(sx: Float, sy: Float, kinds: Set<Int>? = null): Boolean {
    // Lernmodus: eine verdeckte Markierung antippen deckt sie auf (statt sie zu bearbeiten), egal auf welchem Weg getippt wurde
    if (hideMarks && toggleMarkAt(sx, sy)) return true
    val d = doc ?: return false
    val p = pageAtScreen(sx, sy)
    if (p < 0) return false
    val pg = d.peek(pid(p)) ?: return false
    if (pg.highlights.isEmpty()) return false
    val lx = localX(sx, p); val ly = localY(sy, p)
    val tol = 8f * density / scale
    val hits = pg.highlights.filter { it.contains(lx, ly, tol) && (kinds == null || it.kind in kinds) }
    if (hits.isEmpty()) return false
    // mehrere übereinander (z. B. markiert und unterstrichen): nochmal tippen = die nächste
    val prev = tsEdit ?: tsLastEdit.takeIf { android.os.SystemClock.uptimeMillis() - tsLastEditT < 4000 }
    val pi = hits.indexOfFirst { it === prev }
    val h = if (pi >= 0) hits[(pi + 1) % hits.size] else hits.last()
    if (hits.size > 1 && pi < 0) listener?.onMessage(L.t("Hier liegen {0} Markierungen – nochmal antippen wechselt", hits.size))
    // PDF-Text noch nicht gelesen: erst lesen lassen (sonst stimmen die Zeichen nicht)
    if (!refs[p].blank && !charCache.containsKey(refs[p].src)) {
        pageChars(p, quiet = true)
        listener?.onMessage(L.t("Seitentext wird gelesen – gleich noch einmal antippen"))
        return true
    }
    val (chars, groups) = pageChars(p, quiet = true) ?: return false
    // Zeichen, deren Mitte in der Markierung liegt
    var lo = -1; var hi = -1
    for ((i, c) in chars.withIndex()) {
        if (c.ch.isWhitespace()) continue
        if (h.contains((c.x0 + c.x1) / 2, (c.y0 + c.y1) / 2, 0.5f)) { if (lo < 0) lo = i; hi = i }
    }
    if (lo < 0) return false
    tsEditTouched = false
    clearSelection()
    tsChars.clear()
    tsChars[p] = chars to groups
    tsPage = p; tsEnd = p; tsA = lo; tsB = hi
    tsEdit = h; tsEditPage = p
    tsBar = null; tsPending = null
    tsRecompute()
    return true
}

/**
 * Länge der bearbeiteten Markierung übernehmen – schon beim Ziehen ([commit] = false, live), beim Loslassen
 * ([commit] = true) als ein Rückgängig-Schritt.
 */
private fun DocumentView.applyHighlightEdit(commit: Boolean = true) {
    val h = tsEdit ?: return
    val d = doc ?: return
    val p = tsEditPage
    val id = pid(p)
    val r = tsRects[p]
    val c = tsCharsOf(p)?.first
    if (r != null && r.isNotEmpty() && c != null && c.isNotEmpty() && !r.contentEquals(h.rects)) {
        val (lo, hi) = trimWs(c, min(tsA, tsB).coerceIn(0, c.size - 1), max(tsA, tsB).coerceIn(0, c.size - 1))
        val pg = d.page(id)
        val k = pg.highlights.indexOf(h)
        if (k < 0) { clearTextSel(); return }
        if (!tsEditTouched) { history.touch(d, id); tsEditTouched = true }
        val nh = Highlight(r.copyOf(), h.color, textOf(c, lo, hi), h.kind)
        pg.highlights[k] = nh
        tsEdit = nh
        // live: nur die Seite neu zeichnen, noch kein Rückgängig-Schritt
        pictures.remove(id); invalidate()
    }
    if (commit && tsEditTouched) { tsEditTouched = false; changed(listOf(id)) }
}

/** Leerzeichen am Anfang und Ende abschneiden – eine Markierung beginnt und endet nie mit einem Leerzeichen. */
internal fun trimWs(c: List<CharBox>, lo0: Int, hi0: Int): Pair<Int, Int> {
    var lo = lo0; var hi = hi0
    while (lo < hi && c[lo].ch.isWhitespace()) lo++
    while (hi > lo && c[hi].ch.isWhitespace()) hi--
    return lo to hi
}

/** Bearbeitete Markierung umfärben (Deckkraft bleibt, ein Rückgängig-Schritt). */
internal fun DocumentView.recolorEditedHighlight(color: Int) {
    val h = tsEdit ?: return
    val d = doc ?: return
    val id = pid(tsEditPage)
    val pg = d.page(id)
    val k = pg.highlights.indexOf(h)
    if (k < 0) return
    history.touch(d, id)
    val nh = Highlight(h.rects, (color and 0xFFFFFF) or (h.color and 0xFF000000.toInt()), h.text, h.kind)
    pg.highlights[k] = nh
    tsEdit = nh
    changed(listOf(id))
}

/** Bearbeitete Markierung löschen. */
internal fun DocumentView.deleteEditedHighlight() {
    val h = tsEdit ?: return
    val d = doc ?: return
    val id = pid(tsEditPage)
    val pg = d.page(id)
    if (pg.highlights.indexOf(h) >= 0) {
        history.touch(d, id)
        pg.highlights.remove(h)
        changed(listOf(id))
    }
    clearTextSel()
}

/** Markierungen auf genau derselben Stelle wie die bearbeitete (markiert + unterstrichen + durchgestrichen liegen übereinander). */
internal fun DocumentView.editedStack(): List<Highlight> {
    val h = tsEdit ?: return emptyList()
    val pg = doc?.peek(pid(tsEditPage)) ?: return emptyList()
    return pg.highlights.filter { it === h || it.rects.contentEquals(h.rects) }
}

/** Art an der bearbeiteten Stelle umschalten: fehlt sie, kommt sie dazu; ist sie schon da, verschwindet sie. */
private fun DocumentView.setEditedHighlightKind(kind: Int) {
    val h = tsEdit ?: return
    val d = doc ?: return
    val id = pid(tsEditPage)
    val pg = d.page(id)
    if (pg.highlights.indexOf(h) < 0) { clearTextSel(); return }
    val same = editedStack().filter { it.kind == kind }
    history.touch(d, id)
    if (same.isNotEmpty()) pg.highlights.removeAll { x -> same.any { it === x } }
    else pg.highlights.add(Highlight(h.rects.copyOf(), kindColor(kind), h.text, kind))
    changed(listOf(id))
    clearTextSel()
}

private fun DocumentView.kindColor(kind: Int) = when (kind) {
    Highlight.HL_UNDER, Highlight.HL_WAVY -> cfg.underline.color
    Highlight.HL_STRIKE -> 0xFFE53935.toInt()
    else -> cfg.hilite.color
}

internal fun DocumentView.clearTextSel() {
    if (tsEdit != null) { tsLastEdit = tsEdit; tsLastEditT = android.os.SystemClock.uptimeMillis() }
    if (tsEditTouched) { tsEditTouched = false; doc?.let { if (tsEditPage in refs.indices) changed(listOf(pid(tsEditPage))) } }
    tsEdit = null; tsEditPage = -1
    if (tsPage < 0) return
    tsPage = -1; tsEnd = -1; tsRects.clear(); tsDrag = 0; tsChars.clear()
    tsEdgeV = 0f; mainHandler.removeCallbacks(tsEdgeTick)
    mainHandler.removeCallbacks(tsShow)
    if (tsBar != null) { tsBar = null; listener?.onTextSelection(null) }
    tsPending = null
    invalidate()
}

/** Zeichen einer Seite für die Auswahl; erst gemerkt, wenn der PDF-Text da ist (sonst kommt er später dazu). */
private fun DocumentView.tsCharsOf(p: Int): Pair<List<CharBox>, IntArray>? {
    tsChars[p]?.let { return it }
    if (p !in refs.indices) return null
    val c = pageChars(p, quiet = true) { if (tsPage >= 0) tsRecompute() } ?: return null
    if (refs[p].blank || charCache.containsKey(refs[p].src)) tsChars[p] = c
    return c
}

/** Anfang vor Ende sortieren (nach dem Ziehen kann der Ende-Griff vor dem Anfang liegen). */
private fun DocumentView.tsNormalize() {
    if (tsEnd < tsPage || tsEnd == tsPage && tsB < tsA) {
        val p = tsPage; tsPage = tsEnd; tsEnd = p
        val a = tsA; tsA = tsB; tsB = a
    }
}

/** Je Seite: von welchem bis zu welchem Zeichen (in Lesereihenfolge). */
private inline fun DocumentView.tsEachPage(f: (p: Int, chars: List<CharBox>, lo: Int, hi: Int) -> Unit) {
    if (tsPage < 0) return
    val rev = tsEnd < tsPage || tsEnd == tsPage && tsB < tsA
    val p0 = if (rev) tsEnd else tsPage; val a = if (rev) tsB else tsA
    val p1 = if (rev) tsPage else tsEnd; val b = if (rev) tsA else tsB
    for (p in p0..p1) {
        val c = tsCharsOf(p)?.first ?: continue
        if (c.isEmpty()) continue
        val lo0 = if (p == p0) a.coerceIn(0, c.size - 1) else 0
        val hi0 = if (p == p1) b.coerceIn(0, c.size - 1) else c.size - 1
        if (lo0 > hi0) continue
        val (lo, hi) = trimWs(c, lo0, hi0)
        if (!c[lo].ch.isWhitespace()) f(p, c, lo, hi)
    }
}

internal fun DocumentView.tsRecompute() {
    if (tsPage < 0) return
    tsRects.clear()
    tsEachPage { p, c, lo, hi -> tsRects[p] = hiliteRects(lo, hi, c) }
    invalidate()
}

private fun textOf(c: List<CharBox>, lo: Int, hi: Int): String {
    val sb = StringBuilder()
    for (k in lo..hi) {
        val ch = c[k]
        // Zeilenwechsel ohne Leerzeichen dazwischen: eines einfügen
        if (k > lo) {
            val prev = c[k - 1]
            if (abs((ch.y0 + ch.y1) / 2 - (prev.y0 + prev.y1) / 2) > (prev.y1 - prev.y0) * 0.5f && !prev.ch.isWhitespace() && !ch.ch.isWhitespace()) sb.append(' ')
        }
        sb.append(ch.ch)
    }
    return sb.toString().trim()
}

/** Ausgewählter Text (in Lesereihenfolge der PDF), Seiten durch Zeilenumbruch getrennt. */
internal fun DocumentView.textSelText(): String {
    val parts = ArrayList<String>()
    tsEachPage { _, c, lo, hi -> textOf(c, lo, hi).takeIf { it.isNotEmpty() }?.let { parts.add(it) } }
    return parts.joinToString(System.lineSeparator())
}

/** Auswahl als Markierung (bzw. unter-/durchgestrichen, [kind]) auf die Seite(n) legen – je Seite eine. */
internal fun DocumentView.hiliteTextSel(kind: Int = Highlight.HL_MARK) {
    // bestehende Markierung in Bearbeitung: diese Art an derselben Stelle dazu oder (schon da) weg
    if (tsEdit != null) { setEditedHighlightKind(kind); return }
    val color = kindColor(kind)
    val d = doc ?: return
    val ids = ArrayList<Int>()
    tsEachPage { p, c, lo, hi ->
        val r = tsRects[p] ?: return@tsEachPage
        if (r.isEmpty()) return@tsEachPage
        val id = pid(p)
        history.touch(d, id)
        d.page(id).highlights.add(Highlight(r.copyOf(), color, textOf(c, lo, hi), kind))
        ids.add(id)
    }
    if (ids.isNotEmpty()) changed(ids)
    clearTextSel()
}

/** Griffe in Bildschirm-Koordinaten: Anfang unten links am ersten, Ende unten rechts am letzten Rechteck (x, oben, unten). */
private fun DocumentView.tsEnds(): FloatArray? {
    if (tsRects.isEmpty()) return null
    val p0 = tsRects.firstKey(); val p1 = tsRects.lastKey()
    val r0 = tsRects.getValue(p0); val r1 = tsRects.getValue(p1); val n = r1.size
    if (r0.size < 4 || n < 4) return null
    return floatArrayOf(screenX(r0[0], p0), screenY(r0[1], p0), screenY(r0[3], p0),
        screenX(r1[n - 2], p1), screenY(r1[n - 3], p1), screenY(r1[n - 1], p1))
}

/** 1 = Anfangs-, 2 = End-Griff unter dem Finger, sonst 0. Beim Anfassen wird sortiert, damit 1 wirklich vorne ist. */
internal fun DocumentView.tsHandleAt(sx: Float, sy: Float): Int {
    tsNormalize()
    val e = tsEnds() ?: return 0
    val r = TS_HANDLE_DP * density; val reach = 26 * density
    val d1 = hypot(sx - e[0], sy - (e[2] + r))
    val d2 = hypot(sx - e[3], sy - (e[5] + r))
    return when {
        d1 > reach && d2 > reach -> 0
        d1 <= d2 -> 1
        else -> 2
    }
}

/** Griff an die Bildschirmstelle (sx, sy) ziehen – auch auf eine andere Seite. */
internal fun DocumentView.tsDragTo(sx: Float, sy: Float) {
    // Finger hält den Griff unterhalb der Zeile: gemeint ist die Zeile darüber
    val gy = sy - 2.2f * TS_HANDLE_DP * density
    // eine Markierung gehört zu genau einer Seite: beim Bearbeiten auf ihr bleiben
    val p = if (tsEdit != null) tsEditPage else pageNear(sx, gy).coerceIn(0, refs.size - 1)
    val (chars, groups) = tsCharsOf(p) ?: return
    val n = nearestChar(localX(sx, p), localY(gy, p), null, chars, groups)
    if (n < 0) return
    if (tsDrag == 1) { tsPage = p; tsA = n } else { tsEnd = p; tsB = n }
    tsRecompute()
    if (tsEdit != null) applyHighlightEdit(commit = false)
}

/** Griff ziehen; true = Ereignis verbraucht. */
internal fun DocumentView.tsTouch(e: MotionEvent): Boolean {
    when (e.actionMasked) {
        MotionEvent.ACTION_MOVE -> {
            tsLastX = e.x; tsLastY = e.y
            tsDragTo(e.x, e.y)
            // am oberen/unteren Rand: mitscrollen (wie beim Verschieben einer Auswahl)
            val edge = 64f * density
            val v = when {
                e.y < edge -> (edge - e.y) * 0.3f
                e.y > height - edge -> -(e.y - (height - edge)) * 0.3f
                else -> 0f
            }
            val was = tsEdgeV
            tsEdgeV = v
            if (v != 0f && was == 0f) mainHandler.post(tsEdgeTick)
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
            tsEdgeV = 0f; mainHandler.removeCallbacks(tsEdgeTick)
            tsNormalize()
            tsDrag = 0
            // auch bei abgebrochener Geste abschließen: sonst bleibt die Live-Änderung am offenen Rückgängig-Schritt hängen
            if (tsEdit != null) applyHighlightEdit()
            invalidate()
        }
    }
    return true
}

/** Auf der Seite (mit Seiten-Clip): Fläche in der Akzentfarbe. */
internal fun DocumentView.drawTextSel(c: Canvas, r: FloatArray) {
    tsFill.color = (paperAccent and 0xFFFFFF) or 0x50000000
    var k = 0
    while (k + 3 < r.size) { c.drawRect(r[k], r[k + 1], r[k + 2], r[k + 3], tsFill); k += 4 }
}

/** Griffe in Bildschirm-Koordinaten, dazu die Leiste mitführen (erst wenn alles ruht). */
internal fun DocumentView.drawTextSelHandles(c: Canvas) {
    if (tsPage >= refs.size || tsEnd >= refs.size) { clearTextSel(); return }
    val e = tsEnds() ?: return
    val r = TS_HANDLE_DP * density
    tsHandle.color = paperAccent
    tsHandle.strokeWidth = 2 * density
    for (j in 0..1) {
        val x = e[3 * j]; val bot = e[3 * j + 2]
        c.drawLine(x, e[3 * j + 1], x, bot, tsHandle)
        c.drawCircle(x, bot + r, r, tsHandle)
    }
    // Leiste: beim Schieben/Zoomen/Ziehen weg, kurz nach dem Stillstand wieder da – über dem sichtbaren Teil der Auswahl
    val s = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
    for ((p, rr) in tsRects) {
        var k = 0
        while (k + 3 < rr.size) { s.union(screenX(rr[k], p), screenY(rr[k + 1], p), screenX(rr[k + 2], p), screenY(rr[k + 3], p)); k += 4 }
    }
    s.bottom += 2 * r
    if (!s.intersect(0f, 0f, width.toFloat(), height.toFloat())) s.set(width / 2f, height / 2f, width / 2f, height / 2f)
    if (tsDrag != 0) {
        if (tsBar != null) { tsBar = null; listener?.onTextSelection(null) }
        tsPending = null; mainHandler.removeCallbacks(tsShow)
        return
    }
    if (s == tsBar || s == tsPending) return
    if (tsBar != null) { tsBar = null; listener?.onTextSelection(null) }
    tsPending = s
    mainHandler.removeCallbacks(tsShow); mainHandler.postDelayed(tsShow, 220)
}

/** Text der Seite [p] zum Vorlesen; null = der PDF-Text wird noch gelesen. */
internal fun DocumentView.pageReadText(p: Int): String? {
    val chars = pageChars(p, quiet = true)?.first ?: return null
    return if (chars.isEmpty()) "" else textOf(chars, 0, chars.size - 1)
}

/**
 * Text unter einer Markierung auf Seite [p] (z. B. aus Xodo übernommen, dort ohne gespeicherten Text).
 * null = der Seitentext wird erst gelesen; dann kommt [then], sobald er da ist.
 */
internal fun DocumentView.textUnder(p: Int, h: Highlight, then: () -> Unit): String? {
    val chars = pageChars(p, quiet = true, then = then)?.first ?: return null
    var lo = -1; var hi = -1
    for ((i, c) in chars.withIndex()) {
        if (h.contains((c.x0 + c.x1) / 2, (c.y0 + c.y1) / 2, 0.5f)) { if (lo < 0) lo = i; hi = i }
    }
    return if (lo < 0) "" else textOf(chars, lo, hi)
}

/** Wort um Zeichen [i]: Buchstaben, Ziffern, „-“ und „'“ in derselben Zeile und demselben Bereich (PDF-Text bzw. Textfeld). */
internal fun wordRange(chars: List<CharBox>, groups: IntArray, i: Int): IntRange {
    if (i !in chars.indices) return i..i
    fun word(k: Int) = chars[k].ch.isLetterOrDigit() || chars[k].ch == '-' || chars[k].ch == '\''
    fun joined(a: Int, b: Int): Boolean {
        val x = chars[a]; val y = chars[b]
        val h = max(x.y1 - x.y0, 1f)
        return groups.getOrElse(a) { -1 } == groups.getOrElse(b) { -1 } &&
            abs((x.y0 + x.y1) / 2 - (y.y0 + y.y1) / 2) < h * 0.5f && y.x0 >= x.x0 - 1f && y.x0 - x.x1 < h * 0.25f
    }
    if (!word(i)) return i..i
    var a = i; var b = i
    while (a > 0 && word(a - 1) && joined(a - 1, a)) a--
    while (b < chars.size - 1 && word(b + 1) && joined(b, b + 1)) b++
    return a..b
}
