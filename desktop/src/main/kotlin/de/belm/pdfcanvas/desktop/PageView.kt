package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.CharBox
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.History
import de.belm.pdfcanvas.ImageItem
import de.belm.pdfcanvas.PageInk
import de.belm.pdfcanvas.PageLink
import de.belm.pdfcanvas.PageRef
import de.belm.pdfcanvas.Paper
import de.belm.pdfcanvas.Shape
import de.belm.pdfcanvas.Shapes
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.TextBox
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.Tool
import de.belm.pdfcanvas.ToolStyle
import de.belm.pdfcanvas.charBoxes
import de.belm.pdfcanvas.highlightsIn
import de.belm.pdfcanvas.inside
import de.belm.pdfcanvas.insideFilled
import de.belm.pdfcanvas.markEnd
import de.belm.pdfcanvas.markRects
import de.belm.pdfcanvas.marksOn
import de.belm.pdfcanvas.stacked
import de.belm.pdfcanvas.swapText
import de.belm.pdfcanvas.textOf
import de.belm.pdfcanvas.trimWs
import de.belm.pdfcanvas.wordRange
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.io.File
import javax.swing.JComponent
import javax.swing.JScrollBar
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin

/** Werkzeuge am PC (kein Druck, die Breite ist fest). MOUSE zeichnet nichts: Text und Notizen wählen, verschieben, bearbeiten. */
enum class PcTool { MOUSE, HAND, PEN, MARKER, HILITE, SHAPE, ERASER, LASSO, TEXT, TAPE }

/** Ausgewählte Notizen einer Seite (Maus, Lasso). Die Elemente selbst sind unveränderlich; Ändern = ersetzen. */
class Selection(val pageId: Int, val strokes: List<Stroke>, val texts: List<TextBox>, val highlights: List<Highlight>, val images: List<ImageItem>) {
    val isEmpty get() = strokes.isEmpty() && texts.isEmpty() && highlights.isEmpty() && images.isEmpty()
    /** Gehört alles aus [o] dazu? */
    fun holds(o: Selection) = pageId == o.pageId && strokes.containsAll(o.strokes) && texts.containsAll(o.texts) && highlights.containsAll(o.highlights) && images.containsAll(o.images)
    fun bounds(): Rectangle2D.Float? {
        var r: Rectangle2D.Float? = null
        fun add(x0: Float, y0: Float, x1: Float, y1: Float) { val n = Rectangle2D.Float(x0, y0, x1 - x0, y1 - y0); r = r?.let { Rectangle2D.Float().also { o -> Rectangle2D.union(it, n, o) } } ?: n }
        strokes.forEach { add(it.minX, it.minY, it.maxX, it.maxY) }
        texts.forEach { val b = it.bounds(); add(b.left, b.top, b.right, b.bottom) }
        images.forEach { add(it.x, it.y, it.x + it.w, it.y + it.h) }
        highlights.forEach { h -> var k = 0; while (k + 3 < h.rects.size) { add(h.rects[k], h.rects[k + 1], h.rects[k + 2], h.rects[k + 3]); k += 4 } }
        return r
    }
}

/** Mit der Maus gewählter Text der PDF: die Zeichen [lo]..[hi] von [chars], ohne Leerzeichen am Rand. */
class Marked(val pageId: Int, chars: List<CharBox>, lo: Int, hi: Int) {
    private val ends = trimWs(chars, lo, hi)
    val text = textOf(chars, ends.first, ends.second)
    /** Je Zeile ein Rechteck x0, y0, x1, y1. */
    val rects = markRects(chars, ends.first, ends.second)
    fun hit(x: Float, y: Float) = (rects.indices step 4).any { k -> x >= rects[k] - 2f && x <= rects[k + 2] + 2f && y >= rects[k + 1] - 2f && y <= rects[k + 3] + 2f }
}

/**
 * Seiten untereinander wie in der App, im breiten Fenster zu zweit nebeneinander (10 pt Abstand, linke Ränder ragen nach links). Zeichnet
 * PDF + Notizen, nimmt Maus-Eingaben an. Jede Änderung läuft über [History] (Rückgängig) und meldet sich bei [changed].
 * [imgDir]: eingefügte Bilder (files/img, wie in der App). [tools]: Farben, Breiten, Arten – für alle offenen Dokumente dieselben.
 */
class PageView(val doc: DocState, val pdf: PdfPages, val imgDir: File? = null, val tools: Tools = Tools(), private val changed: () -> Unit) : JComponent() {
    var history = History(); private set

    /** Feld, in dem beim Ersetzen der Notizen gerade getippt wurde: es geht danach an derselben Stelle wieder auf. */
    private var reopen: TextEdit? = null

    /** Gleich werden die Notizen von außen ersetzt (Abgleich, Fassung): schon Getipptes und Radiertes gehört noch in den jetzigen Stand. */
    fun beforeReplace() {
        if (tool == PcTool.ERASER) endGesture()
        reopen = edit; commitText(); clearSelection()
    }

    /** Notizen wurden von außen ersetzt: alter Rückgängig-Verlauf passt nicht mehr – sonst holte Strg+Z den alten Stand zurück. */
    fun notesReplaced() {
        // was gerade gezogen wird (Strich, Form, Markierung), steht noch nicht in den Notizen und geht einfach weiter
        val drawing = if (livePage >= 0 && (live != null || hiStart >= 0)) pid(livePage) else -1
        if (drawing < 0) endGesture()
        val typing = reopen ?: edit
        reopen = null; edit = null; clearSelection(); history = History(); relayout()
        if (drawing >= 0) livePage = refs.indexOfFirst { it.id == drawing }
        typing?.let { e ->
            val old = e.box(); val ts = doc.peek(e.pageId)?.texts.orEmpty()
            val k = ts.indexOfFirst { it.text == old.text && it.kind == old.kind && abs(it.x - old.x) < 0.1f && abs(it.y - old.y) < 0.1f }
            if (refs.any { it.id == e.pageId } && (k >= 0 || e.blank)) {
                val t = ts.getOrNull(k) ?: old
                edit = TextEdit(e.pageId, k, t.x, t.y, ts.getOrNull(k), t.kind, t.size, t.color, if (k >= 0) t.wrapW else e.wrapW).also { it.caret = min(e.caret, it.sb.length) }
            }
        }
        onEditChanged?.invoke(edit)
    }
    var tool = PcTool.MOUSE
        set(v) {
            endGesture(); later = null
            if (v != PcTool.TEXT) commitText()
            field = v
            // Maus und Lasso wählen beide Notizen aus: beim Wechsel bleibt die Auswahl
            if (marked != null || v != PcTool.LASSO && v != PcTool.MOUSE) clearSelection()
            point(when (v) { PcTool.HAND -> Cursor.HAND_CURSOR; PcTool.TEXT -> Cursor.TEXT_CURSOR; PcTool.LASSO, PcTool.MOUSE -> Cursor.DEFAULT_CURSOR; else -> Cursor.CROSSHAIR_CURSOR })
            repaint()
        }
    private fun point(type: Int) { if (cursor.type != type || !isCursorSet) cursor = Cursor.getPredefinedCursor(type) }
    val pen get() = tools.pen
    val marker get() = tools.marker
    val hilite get() = tools.hilite
    val underline get() = tools.underline
    var hiliteKind by tools::hiliteKind
    val shape get() = tools.shape
    var shapeKind by tools::shapeKind
    var shapeFill by tools::shapeFill
    var shapeDash by tools::shapeDash
    val tape get() = tools.tape
    /** Graph angeklickt (Text-Werkzeug, Doppelklick mit der Maus): bearbeiten (Index, Feld). */
    var onGraph: ((Int, TextBox) -> Unit)? = null
    /** Textfelder: Farbe, Größe (pt) und Art (Text, Formel, Code) für neue Felder und das gerade getippte. */
    var textColor
        get() = tools.textColor
        set(v) { tools.textColor = v; edit?.takeIf { it.color != v }?.let { it.color = v; typed(it) } }
    var textSize
        get() = tools.textSize
        set(v) { tools.textSize = v; edit?.takeIf { it.size != v }?.let { it.size = v; typed(it) } }
    var textKind
        get() = tools.textKind
        set(v) { tools.textKind = v; edit?.takeIf { it.kind != v }?.let { it.kind = v; typed(it) } }
    /** Gerade getipptes Textfeld (null = keins). */
    var edit: TextEdit? = null
        private set(v) { field = v; v?.let { e -> refs.indexOfFirst { it.id == e.pageId }.takeIf { it >= 0 }?.let { e.page = ext(it) } } }
    /** Meldet, ob gerade getippt wird (die Leiste zeigt dann Art/Größe des Felds). */
    var onEditChanged: ((TextEdit?) -> Unit)? = null
    /** Ausgewählte Notizen oder (nie beides) gewählter Text der PDF; [onSelectionChanged] meldet beides an die Leiste. */
    var selection: Selection? = null; private set
    var marked: Marked? = null; private set
    var onSelectionChanged: ((Selection?) -> Unit)? = null
    /** Rechtsklick (Stelle im Fenster): was darunter liegt, ist schon ausgewählt. */
    var onMenu: ((Int, Int) -> Unit)? = null
    /** Nachtmodus: Seiten dunkel (Farben umgekehrt), Notizen bleiben lesbar. */
    var night = false
        set(v) { field = v; Ink2D.night = v; repaint() }
    /** Suchtreffer zum Hervorheben: Seite (Position) → je Treffer seine Rechtecke x0,y0,x1,y1 … (eins je Zeile); [searchFocus] = aktueller Treffer. */
    var searchRects: Map<Int, List<FloatArray>> = emptyMap()
        set(v) { field = v; repaint() }
    var searchFocus: Pair<Int, Int>? = null

    /** pt → Bildschirm-Pixel (logisch). */
    var scale = 1.4f
        private set(v) { if (v != field) { field = v; still = false; sharpen.restart() } }
    /** Ruht der Zoom? Dann kommen die Seiten genau in Bildschirm-Auflösung (scharf), sonst in Stufen ([quant]). */
    private var still = true
    private val sharpen = javax.swing.Timer(150) { still = true; repaint() }.apply { isRepeats = false }
    private val layers = InkLayers()
    /** Tab im Hintergrund: Speicher freigeben. */
    fun trim() { pdf.trim(); layers.clear() }
    internal var tx = 0f
    internal var ty = 0f
    internal lateinit var refs: List<PageRef>
    internal lateinit var sizes: List<Pair<Float, Float>>
    internal lateinit var lefts: FloatArray
    internal lateinit var tops: FloatArray
    /** Oberkante der Reihe, in der die Seite steht (samt Rändern). */
    private lateinit var heads: FloatArray
    /** Seiten nebeneinander: 1 oder 2. */
    var cols = 1; private set
    private var contentW = 0f
    private var contentH = 0f
    private var fitted = false
    private var lastW = 0; private var lastH = 0
    /** Zoom, der sich dem Fenster anpasst (wie beim Öffnen oder „An Breite anpassen“); null = selbst gezoomt, das bleibt. */
    private var fit: (() -> Float)? = ::startScale
    /** Aktuelle Seite: zuletzt angeklickt oder angesprungen, beim Rollen die in der Fenstermitte. */
    private var here = 0
    /** Zählt jede Änderung an Notizen und Seiten (die Seitenleiste zeichnet danach neu). */
    internal var changes = 0; private set

    /** Breite neben und Höhe über den Bildlaufleisten. */
    private val vw get() = width - BAR
    private val vh get() = height - if (contentW * scale > vw + 1) BAR else 0
    private var barSync = false
    private val down = bar(JScrollBar.VERTICAL) { scrollBy(0f, it + ty) }
    private val across = bar(JScrollBar.HORIZONTAL) { scrollBy(it + tx, 0f) }
    private fun bar(way: Int, move: (Float) -> Unit) = JScrollBar(way).also { b ->
        b.isVisible = false; b.unitIncrement = 40; b.cursor = Cursor.getPredefinedCursor(Cursor.DEFAULT_CURSOR)
        b.putClientProperty("FlatLaf.style", "track: \$Desk.background")
        b.addAdjustmentListener { if (!barSync) move(b.value.toFloat()) }
        add(b)
    }

    internal fun onChange() { changes++; changed() }

    internal fun resized() {
        if (!fitted) return
        val c = wantCols()
        // zeigt das kleinere Fenster die aktuelle Seite nicht mehr, zählt ab jetzt seine Mitte
        if (c != cols || fit != null && (lastW != width || lastH != height)) { if (!visible(here)) follow(); keep { arrange(c) } }
        else { tx += (width - lastW) / 2f; clamp(); if (!visible(here)) follow() }
        lastW = width; lastH = height; repaint()
    }

    /** [change] an Zoom oder Anordnung: die Stelle, die gerade oben links ist, bleibt dort – gemessen an der aktuellen Seite, und die ist danach immer zu sehen. */
    private fun keep(change: () -> Unit) {
        val x = -tx / scale - lefts[here]; val y = -ty / scale - heads[here]
        change()
        tx = -(lefts[here] + x) * scale; ty = -(heads[here] + y) * scale
        clamp(); if (!visible(here)) goToPage(here); repaint()
    }
    private fun arrange(c: Int) { cols = c; arrangePages(); if (fitted) fit?.let { scale = it() } }

    private val upright get() = sizes.count { it.first < it.second } * 2 > sizes.size
    /** Haben gerade zwei Seiten nebeneinander Platz? */
    internal val canTwo get() = refs.size > 1 && vw >= TWO_W
    private var wish
        get() = if (upright) tools.twoTall else tools.twoWide
        set(v) { if (upright) tools.twoTall = v else tools.twoWide = v }
    /** Wie gewählt, sonst zwei nur im Hochformat und ab [AUTO_W]. Wer selbst gezoomt hat, bekommt sie nur, wenn sie so ganz hineinpassen. */
    private fun wantCols() = if (canTwo && (wish ?: (upright && vw >= AUTO_W)) && (fit != null || cols == 2 || 2 * contentW * scale <= vw)) 2 else 1
    internal fun toggleTwo() { wish = cols != 2; fit = fit ?: ::startScale; resized() }

    /** Seite, die beim ersten Zeichnen gezeigt wird (weiterlesen, wo man aufgehört hat). */
    var startPage = 0
    /** Seite zum Merken: ein Tab, den noch niemand angesehen hat, behält seine alte Stelle. */
    val lastPage get() = if (fitted) currentPage() else startPage
    /** Mausdruck, noch bevor das Werkzeug wirkt: im Splitscreen wird diese Seite die aktive. */
    var onPress: (() -> Unit)? = null

    init {
        isOpaque = true
        tool = PcTool.MOUSE
        relayout()
        val m = Mouse(); addMouseListener(m); addMouseMotionListener(m); addMouseWheelListener(m)
        isFocusable = true
        focusTraversalKeysEnabled = false
        addKeyListener(Keys())
        // Fenster größer/kleiner: Mitte bleibt Mitte (sonst klebte die Seite links, bis man scrollte)
        addComponentListener(object : java.awt.event.ComponentAdapter() {
            override fun componentResized(e: java.awt.event.ComponentEvent) = resized()
        })
    }

    fun pid(i: Int) = refs[i].id
    private fun displaySize(r: PageRef): Pair<Float, Float> {
        if (r.blank) return r.w to r.h
        val s = pdf.sizes.getOrElse(r.src) { 595f to 842f }
        return if (r.rot % 180 != 0) s.second to s.first else s
    }
    internal fun mL(i: Int) = doc.peek(pid(i))?.marginL ?: 0f
    internal fun mT(i: Int) = doc.peek(pid(i))?.marginT ?: 0f
    internal fun mB(i: Int) = doc.peek(pid(i))?.marginB ?: 0f
    internal fun pageW(i: Int) = sizes[i].first + (doc.peek(pid(i))?.marginPt ?: 0f)
    /** Seite samt Rändern (Seiten-Koordinaten). */
    private fun ext(i: Int) = android.graphics.RectF(-mL(i), -mT(i), pageW(i), sizes[i].second + mB(i))

    /** Seiten aus dem Dokument neu lesen und anordnen (wie DocumentView.relayout). Die aktuelle bleibt es und bleibt im Bild, auch wenn davor welche dazukamen oder fehlen. */
    fun relayout() {
        val before = if (::refs.isInitialized) refs else emptyList()
        val read = {
            val id = before.getOrNull(here)?.id
            refs = ArrayList(doc.layout); sizes = refs.map { displaySize(it) }; changes++
            here = refs.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: here.coerceIn(0, max(0, refs.size - 1))
            arrange(if (fitted) wantCols() else cols)
        }
        if (fitted) keep(read) else { read(); repaint() }
        // offene Fenster (Inhalt, Suche) zeigen Seitenzahlen: nur, wenn sich die Seiten wirklich geändert haben
        firePropertyChange("pages", before, refs)
    }

    /**
     * Lage der Seiten in [cols] Spalten: jede Spalte mittig untereinander (linke Ränder ragen nach links), nebeneinander auf gleicher Höhe,
     * dazwischen [GAP].
     */
    private fun arrangePages() {
        lefts = FloatArray(refs.size); tops = FloatArray(refs.size); heads = FloatArray(refs.size)
        var x = GAP
        for (c in 0 until cols) {
            val col = c until refs.size step cols
            val w = col.maxOfOrNull { sizes[it].first } ?: 1f; val l = col.maxOfOrNull { mL(it) } ?: 0f
            for (i in col) lefts[i] = x + l + (w - sizes[i].first) / 2
            x = (col.maxOfOrNull { lefts[it] + pageW(it) } ?: x) + GAP
        }
        var y = GAP
        for (r in refs.indices step cols) {
            val row = r until min(r + cols, refs.size); val t = row.maxOf { mT(it) }
            for (i in row) { heads[i] = y; tops[i] = y + t }
            y += t + row.maxOf { sizes[it].second + mB(it) } + GAP
        }
        contentW = x; contentH = y
    }

    internal fun sx(lx: Float, p: Int) = (lx + lefts[p]) * scale + tx
    internal fun sy(ly: Float, p: Int) = (ly + tops[p]) * scale + ty
    internal fun lx(x: Float, p: Int) = (x - tx) / scale - lefts[p]
    internal fun ly(y: Float, p: Int) = (y - ty) / scale - tops[p]

    /** Erste Seite der Reihe auf der Höhe [y] im Fenster. */
    private fun rowAt(y: Float): Int {
        val cy = (y - ty) / scale
        var best = 0
        for (i in refs.indices step cols) if (heads[i] <= cy) best = i
        return best
    }

    /** Seite unter dem Punkt (samt Rändern), sonst die nächste. */
    internal fun pageAt(x: Float, y: Float): Int {
        val r = rowAt(y); val cx = (x - tx) / scale
        return (r until min(r + cols, refs.size)).lastOrNull { lefts[it] - mL(it) - GAP / 2 <= cx } ?: r
    }
    private fun pageAt(e: java.awt.Point) = pageAt(e.x.toFloat(), e.y.toFloat())

    private fun fitW() = (vw / contentW).coerceIn(0.2f, 8f)
    /** An Breite anpassen: alle Spalten samt Rändern. */
    fun fitWidth() {
        if (width == 0) return
        fit = ::fitW
        keep { scale = fitW() }
    }

    /**
     * Erster Blick: so breit es geht, eine Seite höchstens [START_W] Pixel – sonst sähe man nur ein Drittel davon. Niedrige Seiten (Folien)
     * so groß, dass gerade eine ganze zu sehen ist.
     */
    private fun startScale(): Float {
        val wide = sizes.maxOfOrNull { it.first } ?: 1f; val tall = refs.indices.maxOfOrNull { sizes[it].second + mT(it) + mB(it) } ?: 1f
        return min(fitW(), max(START_W / (wide + 2 * GAP), height / (tall + 2 * GAP))).coerceIn(0.2f, 8f)
    }
    val zoomPercent get() = Math.round(scale / 1.3333f * 100)

    fun zoomAt(f: Float, x: Float, y: Float) {
        val ns = (scale * f).coerceIn(0.2f, 8f)
        tx = x - (x - tx) * ns / scale; ty = y - (y - ty) * ns / scale
        fit = null
        scale = ns; clamp(); follow(); repaint()
    }

    fun scrollBy(dx: Float, dy: Float) { val x = tx; val y = ty; tx -= dx; ty -= dy; clamp(); if (tx != x || ty != y) follow(); repaint() }

    private fun clampY(y: Float): Float { val ch = contentH * scale; return if (ch <= vh) (vh - ch) / 2 else y.coerceIn(vh - ch, 0f) }
    private fun clamp() {
        val cw = contentW * scale; val ch = contentH * scale
        tx = if (cw <= vw) (vw - cw) / 2 else tx.coerceIn(vw - cw, 0f)
        ty = clampY(ty)
        barSync = true
        down.isVisible = ch > vh + 1; down.setBounds(width - BAR, 0, BAR, vh); down.blockIncrement = (height * 0.9f).toInt()
        down.setValues(Math.round(-ty), vh, 0, Math.round(ch))
        across.isVisible = cw > vw + 1; across.setBounds(0, height - BAR, vw, BAR); across.blockIncrement = (vw * 0.9f).toInt()
        across.setValues(Math.round(-tx), vw, 0, Math.round(cw))
        barSync = false
    }

    /** Gerollt oder gezoomt: aktuell ist die Reihe in der Fenstermitte – darin bleibt es die Seite, die man zuletzt benutzt hat. Ist sie seitlich abgeschnitten, zählt auch da die Mitte. */
    private fun follow() {
        if (width == 0) return
        val r = rowAt(height / 2f); if (here / cols != r / cols) here = r
        if (sx(-mL(here), here) < 0f || sx(pageW(here), here) > vw) here = pageAt(vw / 2f, height / 2f)
    }
    /** Ist von Seite [p] etwas zu sehen (oder der Spalt daneben)? */
    private fun visible(p: Int): Boolean {
        val g = GAP * scale
        return sy(-mT(p), p) < vh + g && sy(sizes[p].second + mB(p), p) > -g && sx(-mL(p), p) < vw + g && sx(pageW(p), p) > -g
    }

    fun currentPage(): Int = here
    val pageCount get() = refs.size
    private fun topOf(p: Int) = clampY(-(heads[p] - GAP) * scale)
    fun goToPage(i: Int) {
        val p = i.coerceIn(0, refs.size - 1); here = p
        ty = topOf(p)
        // stark vergrößert ist nur eine Spalte zu sehen: auch waagerecht hin
        if (cols > 1 && pageAt(vw / 2f, 0f) % cols != p % cols) tx = (GAP - lefts[p] + mL(p)) * scale
        clamp(); repaint()
    }

    /** Das Gewählte, solange etwas davon zu sehen ist: nur dann gelten ihm Entf und Pfeiltasten, sonst fehlte unbemerkt etwas auf einer anderen Seite. */
    internal val inSight get() = selection?.takeIf { s ->
        val p = refs.indexOfFirst { it.id == s.pageId }; val b = s.bounds()
        p >= 0 && b != null && sx(b.x, p) < vw && sx(b.x + b.width, p) > 0f && sy(b.y, p) < vh && sy(b.y + b.height, p) > 0f
    }

    /** Zeigt Seite [i], auch wenn noch nichts gezeichnet ist (gerade erst geöffnet). */
    fun startAt(i: Int) { startPage = i; if (fitted) goToPage(i) }

    /** Vor Sprüngen über Links: Seite und ihre Stelle oben links im Fenster, zuletzt verlassene am Ende. */
    private val trail = ArrayList<Triple<Int, Float, Float>>()
    /** Sprung über einen Link auf Seite [i], Höhe [y] darauf (null = Anfang); [jumpBack] führt zurück. */
    internal fun jump(i: Int, y: Float? = null) {
        trail.add(Triple(pid(here), lx(0f, here), ly(0f, here)))
        goToPage(i)
        if (y != null && refs[here].rot == 0) { ty = 24f - (tops[here] + y.coerceIn(0f, sizes[here].second)) * scale; clamp(); repaint() }
    }
    /** false = es gab keinen Sprung (mehr). Inzwischen entfernte Seiten überspringen. */
    internal fun jumpBack(): Boolean {
        while (trail.isNotEmpty()) {
            val (id, x, y) = trail.removeAt(trail.lastIndex)
            here = refs.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: continue
            tx = -(lefts[here] + x) * scale; ty = -(tops[here] + y) * scale; clamp(); repaint(); return true
        }
        return false
    }

    /**
     * Blättern: eine Reihe weiter; so stark vergrößert, dass keine ganze hineinpasst, eine Seite. Es zählt ab der Seite, zu der man zuletzt
     * gesprungen ist (am Ende des Dokuments steht sie nicht oben), nach dem Rollen ab der am oberen Rand – die in der Mitte ist oft schon die nächste.
     */
    fun turnPage(d: Int) {
        val from = if (ty == topOf(here)) here else pageAt(vw / 2f, 10f * scale + 2f)
        goToPage(if (contentW * scale > vw + 1) from + d else (from / cols + d) * cols)
    }

    /** Stelle (Seiten-Koordinaten) ins Bild holen, z. B. einen Suchtreffer; waagerecht nur, wenn sie sonst nicht zu sehen wäre. */
    fun showSpot(p: Int, y: Float, x: Float = 0f) {
        here = p
        ty = height / 3f - (tops[p] + y) * scale
        if (sx(x, p) !in 0f..vw - 40f) tx = vw / 3f - (lefts[p] + x) * scale
        clamp(); repaint()
    }

    /** Stelle für Eingefügtes ohne Ort (Seiten-Koordinaten): [part] der Breite, die von Seite [p] zu sehen ist. */
    private fun seenX(p: Int, part: Float): Float {
        val l = max(0f, sx(0f, p)); val r = min(vw.toFloat(), sx(sizes[p].first, p))
        return lx(l + max(0f, r - l) * part, p)
    }

    // ---------- Zeichnen ----------

    override fun paintComponent(g0: Graphics) {
        if (!fitted && width > 0) { fitted = true; fit = ::startScale; lastW = width; lastH = height; cols = wantCols(); arrangePages(); scale = startScale(); still = true; goToPage(startPage) }
        val g = g0 as Graphics2D
        g.color = Theme.DESK; g.fillRect(0, 0, width, height)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        // HiDPI: Seitenbilder in echten Bildschirm-Pixeln rendern
        val dev = g.transform.scaleX.toFloat()
        for (i in refs.indices) {
            val top = sy(-mT(i), i); val bot = sy(sizes[i].second + mB(i), i)
            if (bot < 0 || top > height || sx(pageW(i), i) < 0 || sx(-mL(i), i) > width) continue
            paintPage(g, i, dev)
        }
        // Ecke zwischen den Bildlaufleisten
        if (across.isVisible) { g.color = Theme.DESK; g.fillRect(vw, vh, BAR, BAR) }
        // Schlinge und Rahmen dürfen neben der Seite anfangen: über allen Seiten
        lassoPath?.takeIf { livePage in refs.indices }?.let { lp ->
            g.translate(sx(0f, livePage).toDouble(), sy(0f, livePage).toDouble()); g.scale(scale.toDouble(), scale.toDouble())
            if (tool == PcTool.MOUSE) { g.color = Color(0x1F7096F2, true); g.fill(lp) }
            g.color = Theme.ACCENT; g.stroke = BasicStroke(1.2f / scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f, floatArrayOf(4f / scale, 3f / scale), 0f)
            g.draw(lp)
        }
    }

    private fun paintPage(g: Graphics2D, i: Int, dev: Float) {
        val r = refs[i]; val h = sizes[i].second
        val pg = doc.peek(r.id)
        val old = g.transform; val oldClip = g.clip
        g.translate(sx(0f, i).toDouble(), sy(0f, i).toDouble()); g.snap(); g.scale(scale.toDouble(), scale.toDouble())
        val ext = Rectangle2D.Float(-mL(i), -mT(i), pageW(i) + mL(i), h + mT(i) + mB(i))
        // weicher Schatten: das Blatt hebt sich vom Tisch ab
        g.color = Color(0, 0, 0, if (Theme.dark) 40 else 12)
        for (k in 1..4) { val d = k / scale; g.fill(Rectangle2D.Float(ext.x - d, ext.y - d / 2, ext.width + 2 * d, ext.height + 2 * d)) }
        drawSheet(g, i, if (r.blank) null else pdf.image(r.src, if (still) scale * dev else quant(scale * dev)) { repaint() } ?: pdf.anyImage(r.src))
        g.clip(ext)
        val e = edit?.takeIf { it.pageId == r.id }
        val sel = selection?.takeIf { it.pageId == r.id }
        pg?.let { p -> Ink2D.drawPage(g, p, skipText = if (e != null && e.index >= 0) e.index else -1, imgDir = imgDir, hide = if (sel != null && moving != null) sel else null, layers = layers) }
        pg?.links?.forEach { Ink2D.drawLink(g, it) }
        e?.let { drawEdit(g, it) }
        if (i == livePage) {
            live?.let { Ink2D.drawStroke(g, it) }; liveHi?.let { Ink2D.drawHighlight(g, it) }
            val d = dragText; val mv = moveTo
            if (d != null && mv != null) pg?.texts?.getOrNull(d.first)?.let { t ->
                g.color = Color(0x802F7BE6.toInt(), true); g.stroke = BasicStroke(1f / scale)
                val b = t.bounds(); g.draw(Rectangle2D.Float(b.left + mv.first, b.top + mv.second, b.width(), b.height()))
            }
        }
        sel?.let { drawSelection(g, it) }
        marked?.takeIf { it.pageId == r.id }?.rects?.let { q ->
            g.color = Color(0x553B82F6, true)
            for (k in q.indices step 4) g.fill(Rectangle2D.Float(q[k], q[k + 1], q[k + 2] - q[k], q[k + 3] - q[k + 1]))
        }
        searchRects[i]?.forEach { q ->
            val focus = searchFocus?.let { it.first == i && searchRects[i]?.getOrNull(it.second) === q } == true
            g.color = if (focus) Color(0x80FF9800.toInt(), true) else Color(0x45FFE14D, true)
            for (k in q.indices step 4) g.fill(Rectangle2D.Float(q[k] - 1.5f, q[k + 1] - 1.5f, q[k + 2] - q[k] + 3f, q[k + 3] - q[k + 1] + 3f))
        }
        if (tool == PcTool.ERASER && i == hoverPage) {
            g.color = Color(0x80808080.toInt(), true); g.stroke = BasicStroke(1f / scale)
            val rr = eraserR()
            g.draw(Ellipse2D.Float(hoverX - rr, hoverY - rr, 2 * rr, 2 * rr))
        }
        // erst die Lage, dann den Ausschnitt zurück: oldClip gilt in den alten Koordinaten (sonst blieb die nächste Seite leer)
        g.transform = old
        g.clip = oldClip
    }

    /** Papier der Seite [i] in Seiten-Koordinaten: Ränder, dazu die leere Seite oder [image], das Bild der Originalseite (null = noch keins). */
    internal fun drawSheet(g: Graphics2D, i: Int, image: java.awt.image.BufferedImage?) {
        val r = refs[i]; val (w, h) = sizes[i]
        doc.peek(r.id)?.takeIf { it.hasMargin }?.let { drawMargins(g, i, it) }
        if (r.blank) { drawPaper(g, Rectangle2D.Float(0f, 0f, w, h), r.paper); return }
        g.color = if (night) Color.BLACK else Color.WHITE; g.fill(Rectangle2D.Float(0f, 0f, w, h))
        val img = image?.let { if (night) Ink2D.inverted(it) else it } ?: return
        // eigene Drehung der App (PageRef.rot) im Uhrzeigersinn: Bild der Originalseite gedreht einsetzen
        val turned = r.rot % 180 != 0; val o = g.transform
        var sw = (if (turned) h else w).toDouble(); var sh = (if (turned) w else h).toDouble()
        // genau in dieser Größe gerechnet: Punkt auf Punkt; auf den Bruchteil eines Bildpunkts gestreckt, verwischte die Schrift
        val k = o.scaleX
        if (abs(img.width - sw * k) < 1.01 && abs(img.height - sh * k) < 1.01) { sw = img.width / k; sh = img.height / k }
        when (r.rot) { 90 -> { g.translate(sh, 0.0); g.rotate(Math.PI / 2) }; 180 -> { g.translate(sw, sh); g.rotate(Math.PI) }; 270 -> { g.translate(0.0, sw); g.rotate(-Math.PI / 2) } }
        g.drawImage(img, java.awt.geom.AffineTransform.getScaleInstance(sw / img.width, sh / img.height), null)
        g.transform = o
    }

    /** Ränder: jede Randseite mit ihrem Papier (wie die App: links, oben, rechts, unten). */
    private fun drawMargins(g: Graphics2D, i: Int, pg: PageInk) {
        val (w, h) = sizes[i]
        val def = doc.paper?.copy(template = null) ?: Paper.DEFAULT
        val l = pg.marginL; val t = pg.marginT; val r = pg.marginPt; val b = pg.marginB
        if (l > 0) drawPaper(g, Rectangle2D.Float(-l, -t, l, h + t + b), pg.sidePaper(0, def))
        if (r > 0) drawPaper(g, Rectangle2D.Float(w, -t, r, h + t + b), pg.sidePaper(2, def))
        if (t > 0) drawPaper(g, Rectangle2D.Float(0f, -t, w, t), pg.sidePaper(1, def))
        if (b > 0) drawPaper(g, Rectangle2D.Float(0f, h, w, b), pg.sidePaper(3, def))
    }

    private fun drawSelection(g: Graphics2D, s: Selection) {
        val b0 = s.bounds() ?: return
        val mv = moving
        val b = if (mv != null) transformRect(b0, mv) else b0
        g.color = Theme.ACCENT; g.stroke = BasicStroke(1.2f / scale, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(5f / scale, 3f / scale), 0f)
        g.draw(Rectangle2D.Float(b.x - 3f, b.y - 3f, b.width + 6f, b.height + 6f))
        if (mv != null) {
            // Vorschau der verschobenen/skalierten Auswahl
            val moved = applyMove(s, mv)
            moved.images.forEach { Ink2D.drawImage(g, it, imgDir) }
            moved.highlights.forEach { Ink2D.drawHighlight(g, it) }
            moved.strokes.forEach { Ink2D.drawStroke(g, it) }
            moved.texts.forEach { Ink2D.drawText(g, it) }
        }
        val hs = 7f / scale
        g.color = Color.WHITE; g.fill(Rectangle2D.Float(b.x + b.width + 3f - hs / 2, b.y + b.height + 3f - hs / 2, hs, hs))
        g.color = Theme.ACCENT; g.stroke = BasicStroke(1.2f / scale); g.draw(Rectangle2D.Float(b.x + b.width + 3f - hs / 2, b.y + b.height + 3f - hs / 2, hs, hs))
    }

    private fun drawEdit(g: Graphics2D, e: TextEdit) {
        val b = e.box()
        // Markierungen darauf wandern schon beim Tippen mit ihren Wörtern
        e.base?.let { old -> doc.peek(e.pageId)?.marksOn(old, b)?.forEach { (_, n) -> if (n != null) Ink2D.drawHighlight(g, n) } }
        if (e.kind == TextKind.NOTE) Ink2D.drawText(g, b)
        if (e.sb.isNotEmpty()) Ink2D.drawText(g, e.shown())
        val f = e.frame()
        // Rahmen um das Feld und Schreibmarke
        g.color = Color(0x802F7BE6.toInt(), true); g.stroke = BasicStroke(1f / scale)
        g.draw(Rectangle2D.Float(f.left - 2f, f.top - 2f, f.width() + 4f, f.height() + 4f))
        val (cx, cy, cs) = e.caretAt(e.caret)
        g.color = Color(0x2F7BE6); g.stroke = BasicStroke(maxOf(1.2f / scale, cs * 0.06f))
        g.draw(Line2D.Float(e.x + cx, e.y + cy - cs * 0.85f, e.x + cx, e.y + cy + cs * 0.2f))
    }

    // ---------- Textfelder ----------

    /** Textfeld unter dem Punkt (Seiten-Koordinaten), sonst -1. Graphen werden nicht als Text bearbeitet. */
    internal fun textAt(p: Int, x: Float, y: Float, graphs: Boolean = false): Int {
        val pg = doc.peek(pid(p)) ?: return -1
        val pad = 4f / scale
        for (k in pg.texts.indices.reversed()) {
            val t = pg.texts[k]
            if (t.kind == TextKind.GRAPH && !graphs) continue
            val b = t.bounds()
            if (x >= b.left - pad && x <= b.right + pad && y >= b.top - pad && y <= b.bottom + pad) return k
        }
        return -1
    }

    /** Das Feld [field] öffnen, sonst das oberste an der Stelle; steht dort keins, ein neues. */
    private fun beginText(p: Int, x: Float, y: Float, field: TextBox? = null) {
        commitText()
        val id = pid(p)
        val k = if (field == null) textAt(p, x, y) else doc.page(id).texts.indexOfFirst { it === field }
        val e = if (k >= 0) {
            val t = doc.page(id).texts[k]
            // (auf dem Symbol einer Notiz ist keine Stelle im Text gemeint: am Ende weiter)
            TextEdit(id, k, t.x, t.y, t, t.kind, t.size, t.color).also { if (t.kind != TextKind.NOTE) it.caret = it.indexAt(x - t.x, y - t.y) }
        } else TextEdit(id, -1, x, y - textSize * 0.9f, null, textKind, textSize, textColor, max(pageW(p) - x - 8f, 120f))   // bricht am Seitenrand um, wie in der App
        edit = e
        onEditChanged?.invoke(e)
        requestFocusInWindow(); repaint()
    }

    /** Neues Feld mit vorgegebenem Inhalt an der Stelle beginnen (z. B. Tabelle) – gleich zum Weitertippen offen. */
    fun beginTextWith(kind: TextKind, text: String) {
        commitText()
        val p = currentPage()
        val x = seenX(p, 0.3f).coerceIn(0f, max(0f, sizes[p].first - 40f))
        val y = ly(height * 0.4f, p).coerceIn(0f, max(0f, sizes[p].second - 40f))
        val e = TextEdit(pid(p), -1, x, y, null, kind, textSize, textColor)
        e.insert(text); e.caret = 0
        edit = e; onEditChanged?.invoke(e); requestFocusInWindow(); typed(e)
    }

    /** Das offene Feld hat sich geändert: es bleibt ganz auf der Seite (am Rand rückt es nach links bzw. oben, zu breiter Text bricht um). */
    private fun typed(e: TextEdit) {
        val p = refs.indexOfFirst { it.id == e.pageId }
        if (p >= 0 && e.base?.same(e.box()) != true) {
            if (e.kind == TextKind.TEXT && e.wrapW == 0f && e.box().bounds().width() > pageW(p) - 8f) e.wrapW = pageW(p) - 16f
            e.box().inside(ext(p)).let { e.x = it.x; e.y = it.y }
        }
        if (p >= 0 && fitted) followCaret(e, p)
        onTyping?.invoke(); repaint()
    }

    /** Der Cursor bleibt beim Tippen im Fenster: die Seite rückt nur nach, wenn er sonst hinausliefe. Aktuell ist die Seite, auf der getippt wird. */
    private fun followCaret(e: TextEdit, p: Int) {
        val (cx, base, size) = e.caretAt(e.caret); val m = 16f
        val x = sx(e.x + cx, p); val top = sy(e.y + base - size, p) - m; val low = sy(e.y + base + size * 0.3f, p) + m
        scrollBy(min(0f, x - m) + max(0f, x + m - vw), if (top < 0f) top else max(0f, low - vh)); here = p
    }

    /** Getipptes Feld in die Seite setzen (leer = Feld entfernen). Eine Aktion für „Rückgängig“. */
    fun commitText() {
        val e = edit ?: return
        edit = null
        onEditChanged?.invoke(null)
        val pg = doc.page(e.pageId)
        history.touch(doc, e.pageId)
        put(pg, e)
        if (history.commit(doc)) onChange()
        repaint()
    }

    private fun put(pg: de.belm.pdfcanvas.PageInk, e: TextEdit) {
        val nu = if (e.blank) null else e.box()
        val old = e.base
        if (old != null && pg.texts.getOrNull(e.index) === old) { if (nu?.same(old) != true) pg.swapText(old, nu) }
        else nu?.let { pg.texts.add(it) }
    }

    /** Das gerade offene Textfeld in die Kopie [d] eintragen (Sichern während des Tippens); das Feld selbst bleibt offen. */
    fun putPending(d: DocState) { edit?.let { put(d.page(it.pageId), it) } }
    /** Es wurde getippt (Feld noch offen). */
    var onTyping: (() -> Unit)? = null
    /** Hinweis für die Statuszeile. */
    var onHint: ((String) -> Unit)? = null

    /** Text an der Schreibmarke einfügen (z. B. Ergebnis aus dem Rechner); ohne offenes Feld ein neues mitten im Bild. */
    fun insertText(s: String, kind: TextKind = textKind) {
        val e = edit
        // (ein Graph ist ein eigenes Objekt, kein Text zum Weitertippen)
        if (e != null && kind == TextKind.GRAPH) commitText()
        else if (e != null) { e.insert(s); typed(e); return }
        addText(s, kind)
        repaint()
    }

    /**
     * Neues Feld bei [at] oder mitten im Bild, ganz auf der Seite (samt Rand): Text, der dort nicht in eine Zeile passt, bricht um. Schon
     * vorhandene Felder an der Stelle bleiben frei – sonst lägen zwei Ergebnisse aufeinander.
     */
    private fun addText(s: String, kind: TextKind, at: java.awt.Point? = null): TextBox {
        val p = at?.let(::pageAt) ?: currentPage(); val id = pid(p); val pw = sizes[p].first; val e = ext(p)
        val ax = at?.let { lx(it.x.toFloat(), p) } ?: seenX(p, 0.3f); val ay = at?.y?.toFloat() ?: (height * 0.4f)
        var t = TextBox(ax.coerceIn(0f, max(0f, pw - 20f)), ly(ay, p).coerceIn(0f, max(0f, sizes[p].second - 20f)), textSize, textColor, s, kind)
        if (kind == TextKind.TEXT && t.bounds().right > pw) t = t.at(pw * 0.1f, t.y).withWrap(pw * 0.8f)
        t = de.belm.pdfcanvas.freeSpot(t.inside(e), doc.peek(id)?.texts?.map { it.bounds() }.orEmpty(), e.bottom)
        history.touch(doc, id)
        doc.page(id).texts.add(t)
        if (history.commit(doc)) onChange()
        return t
    }

    /** Bild aus einer Datei auf die aktuelle Seite; [at] = Stelle im Fenster (hineingezogen), [off] = so viele Pixel daneben (mehrere auf einmal). false = kein lesbares Bild. */
    fun insertImage(src: File, at: java.awt.Point? = null, off: Int = 0): Boolean {
        place(Pics.add(src, imgDir ?: return false) ?: return false, at, off)
        return true
    }

    /** Bild aus der Zwischenablage oder einem anderen Programm. */
    fun insertImage(img: java.awt.image.BufferedImage, at: java.awt.Point? = null) { place(Pics.add(img, imgDir ?: return), at) }

    /** In Originalgröße (96 dpi), höchstens 60 % der Seitenbreite und halbe Höhe; dann gleich ausgewählt zum Verschieben. */
    private fun place(pic: Pics.Pic, at: java.awt.Point?, off: Int = 0) {
        val p = at?.let(::pageAt) ?: currentPage()
        val (pw, ph) = sizes[p]
        val k = minOf(0.75f, pw * 0.6f / pic.w, ph * 0.5f / pic.h)
        val w = pic.w * k; val h = pic.h * k
        val cx = (if (at == null) pw / 2 else lx(at.x.toFloat(), p)) + off / scale
        val cy = ly(at?.y?.toFloat() ?: (height / 2f), p) + off / scale   // ohne Stelle: Bildmitte in die Fenstermitte
        val im = ImageItem(pic.name, (cx - w / 2).coerceAtMost(pageW(p) - w).coerceAtLeast(-mL(p)), (cy - h / 2).coerceAtMost(ph + mB(p) - h).coerceAtLeast(-mT(p)), w, h)
        val id = pid(p)
        history.touch(doc, id)
        doc.page(id).images.add(im)
        if (history.commit(doc)) onChange()
        choose(Selection(id, emptyList(), emptyList(), emptyList(), listOf(im)))
    }

    /** Text aus einem anderen Programm als neues Feld ([at] = Stelle im Fenster), gleich ausgewählt zum Verschieben. */
    fun pasteText(s: String, at: java.awt.Point? = null) {
        val kind = if (tool == PcTool.TEXT) textKind else TextKind.TEXT; val t = addText(clean(s, kind).trim('\n'), kind, at)
        choose(Selection(pid(at?.let(::pageAt) ?: currentPage()), emptyList(), listOf(t), emptyList(), emptyList()))
    }

    /** Zeilenenden von Windows vereinheitlicht, Steuerzeichen weg; Tabulatoren rücken ein wie die Tab-Taste, nur eine Tabelle hat Zellen. */
    private fun clean(s: String, kind: TextKind) = s.replace("\r\n", "\n").replace('\r', '\n').filter { it >= ' ' && it != '\u00AD' || it == '\n' || it == '\t' }
        .let { if (kind == TextKind.TABLE) it else it.replace("\t", de.belm.pdfcanvas.TextLayout.INDENT) }

    /** Eingefügten Text an die Schreibmarke tippen. */
    fun typeText(s: String) {
        val e = edit ?: return
        e.insert(clean(s, e.kind)); typed(e)
    }

    private inner class Keys : KeyAdapter() {
        override fun keyPressed(ev: KeyEvent) {
            val e = edit
            if (e == null) {
                // mit Strg/Alt gehören die Tasten den Menüs (Strg+Umschalt+↑ schiebt die Seite im Dokument nach oben)
                if (ev.isControlDown || ev.isAltDown || ev.isMetaDown) return
                // Auswahl: Entf löscht, Esc hebt auf, Pfeile schieben; ohne (sichtbare) Auswahl rollen die Pfeile
                val s = inSight
                when (ev.keyCode) {
                    KeyEvent.VK_ESCAPE -> if (selection != null || marked != null) clearSelection() else return
                    KeyEvent.VK_DELETE, KeyEvent.VK_BACK_SPACE -> if (s != null) deleteSelection() else return
                    KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN -> {
                        val dx = when (ev.keyCode) { KeyEvent.VK_LEFT -> -1f; KeyEvent.VK_RIGHT -> 1f; else -> 0f }
                        val dy = when (ev.keyCode) { KeyEvent.VK_UP -> -1f; KeyEvent.VK_DOWN -> 1f; else -> 0f }
                        // Markierungen sitzen auf ihren Wörtern: allein schiebt man sie nicht davon weg
                        if (s == null || s.strokes.isEmpty() && s.texts.isEmpty() && s.images.isEmpty()) scrollBy(dx * 60f, dy * 60f)
                        else { val st = if (ev.isShiftDown) 10f else 1f; s.bounds()?.let { b -> commitMove(s, shift(refs.indexOfFirst { it.id == s.pageId }, b, dx * st, dy * st)) } }
                    }
                    else -> return
                }
                ev.consume(); return
            }
            // Strg/Alt-Kürzel (Speichern, Rückgängig …) gehen an das Fenster – außer den Textkürzeln hier
            if (ev.isControlDown || ev.isAltDown || ev.isMetaDown) {
                // (Strg+Alt ist AltGr: das tippt ein Zeichen)
                if (!(ev.isControlDown && ev.isAltDown)) when (ev.keyCode) {
                    KeyEvent.VK_ENTER -> { commitText(); ev.consume() }
                    // „Alles auswählen“ des Menüs meint die Notizen der Seite – die nächste Rücktaste löschte sie alle
                    KeyEvent.VK_A -> ev.consume()
                    KeyEvent.VK_S, KeyEvent.VK_O -> commitText()
                }
                return
            }
            when (ev.keyCode) {
                KeyEvent.VK_ESCAPE -> commitText()
                KeyEvent.VK_BACK_SPACE -> e.backspace()
                KeyEvent.VK_DELETE -> e.del()
                KeyEvent.VK_LEFT -> e.caret = e.left()
                KeyEvent.VK_RIGHT -> e.caret = e.right()
                KeyEvent.VK_HOME -> e.caret = e.lineEdge(-1)
                KeyEvent.VK_END -> e.caret = e.lineEdge(1)
                KeyEvent.VK_UP -> e.caret = e.lineStep(-1)
                KeyEvent.VK_DOWN -> e.caret = e.lineStep(1)
                // Tabelle wie in der App: Eingabe = neue Zeile in der Zelle, Tab = nächste Zelle (mit Umschalt die vorige)
                KeyEvent.VK_ENTER -> e.insert(if (e.kind == TextKind.TABLE) de.belm.pdfcanvas.TextLayout.CELL_BREAK.toString() else "\n")
                KeyEvent.VK_TAB -> if (e.kind == TextKind.TABLE) e.cell(if (ev.isShiftDown) -1 else 1) else e.insert(de.belm.pdfcanvas.TextLayout.INDENT)
            }
            // Buchstaben-Kürzel der Leiste (P, M, E …) dürfen beim Tippen nicht greifen
            ev.consume()
            typed(e)
        }

        override fun keyTyped(ev: KeyEvent) {
            val e = edit ?: return
            val c = ev.keyChar
            if (ev.isControlDown && !ev.isAltDown) return
            if (c == KeyEvent.CHAR_UNDEFINED || c < ' ' || c == '\u007F') return
            e.insert(c.toString()); ev.consume(); typed(e)
        }
    }

    /** Rendergröße in Stufen (sonst bei jedem Zoom-Schritt neu rendern). */
    private fun quant(px: Float): Float { var s = 0.5f; while (s < px) s *= 1.25f; return s }

    private fun drawPaper(g: Graphics2D, r: Rectangle2D.Float, p0: Paper) = Ink2D.drawPaper(g, r, p0, night)

    // ---------- Auswahl (Maus und Lasso) ----------

    /** Verschieben/Skalieren der Auswahl: erst verschieben um (dx, dy), dann um (ax, ay) mit Faktor [k] skalieren. */
    data class Move(val dx: Float, val dy: Float, val k: Float, val ax: Float, val ay: Float) {
        fun x(x: Float) = ax + (x + dx - ax) * k
        fun y(y: Float) = ay + (y + dy - ay) * k
    }
    private var moving: Move? = null
    private var lassoPath: Path2D.Float? = null
    /** Zwischenablage der App (Kopieren/Ausschneiden/Einfügen von Notizen). */
    private var clip: Selection? by Companion::shared

    private fun setSelection(s: Selection?) { marked = null; selection = s?.takeIf { !it.isEmpty }; onSelectionChanged?.invoke(selection); repaint() }
    fun clearSelection() { if (selection != null || marked != null || lassoPath != null) { lassoPath = null; moving = null; setSelection(null) } }
    /** Eben Eingefügtes auswählen: weiter geht es mit der Maus (oder dem Lasso, wenn das schon gewählt ist). */
    private fun choose(s: Selection?) { if (tool != PcTool.LASSO) tool = PcTool.MOUSE; setSelection(s) }
    /** Text der PDF wählen: Zeichen lo..hi von [c] (hi < lo: nichts). */
    private fun mark(p: Int, c: List<CharBox>, lo: Int, hi: Int) { selection = null; marked = if (lo > hi) null else Marked(pid(p), c, lo, hi).takeIf { it.rects.isNotEmpty() }; repaint() }
    /** Gewählten Text dauerhaft markieren (Farbe, Unterstreichen …). false = kein Text gewählt. */
    fun markText(kind: Int = hiliteKind): Boolean {
        val m = marked ?: return false
        history.touch(doc, m.pageId); doc.page(m.pageId).highlights.add(highlight(m.rects, m.text, kind))
        if (history.commit(doc)) onChange()
        clearSelection(); return true
    }

    /** Um (dx, dy) verschieben, soweit [b] dabei auf Seite [p] (samt Rand) bleibt – daneben wäre es nicht zu sehen und nicht mehr zu fassen. */
    private fun shift(p: Int, b: Rectangle2D.Float, dx: Float, dy: Float): Move {
        fun most(d: Float, start: Float, end: Float) = d.coerceIn(min(start, end), max(start, end))
        val e = ext(p)
        return Move(most(dx, e.left - b.x, e.right - b.x - b.width), most(dy, e.top - b.y, e.bottom - b.y - b.height), 1f, 0f, 0f)
    }

    /** Ausgewählte Markierungen, die auf einem ausgewählten Textfeld liegen: sie gehören zu dessen Text. */
    private fun own(s: Selection): Set<Highlight> = doc.peek(s.pageId)?.let { highlightsIn(it, s.texts).toSet() }.orEmpty()

    private fun transformRect(b: Rectangle2D.Float, m: Move): Rectangle2D.Float {
        return Rectangle2D.Float(m.x(b.x), m.y(b.y), b.width * m.k, b.height * m.k)
    }

    /** Auswahl verschoben/skaliert als neue Elemente (Striche samt Breite, Texte samt Größe, Bilder; Markierungen nur verschoben). */
    private fun applyMove(s: Selection, m: Move): Selection {
        val fx = m::x; val fy = m::y
        val st = s.strokes.map { o ->
            val pts = FloatArray(3 * o.n)
            for (k in 0 until o.n) { pts[3 * k] = fx(o.x(k)); pts[3 * k + 1] = fy(o.y(k)); pts[3 * k + 2] = o.w(k) * (if (o.w(k) > 0f) m.k else 1f) }
            Stroke(o.tool, o.color, pts, o.n, o.shape, o.fill, o.dash)
        }
        val tx = s.texts.map { t -> if (m.k == 1f) t.translated(m.dx, m.dy) else t.at(fx(t.x), fy(t.y), t.size * m.k) }
        val im = s.images.map { i -> ImageItem(i.file, fx(i.x), fy(i.y), i.w * m.k, i.h * m.k, i.cl, i.ct, i.cr, i.cb) }
        val hl = s.highlights.map { h -> Highlight(FloatArray(h.rects.size) { k -> if (k % 2 == 0) fx(h.rects[k]) else fy(h.rects[k]) }, h.color, h.text, h.kind) }
        return Selection(s.pageId, st, tx, hl, im)
    }

    /** Auswahl in der Seite durch [nu] ersetzen (eine Aktion). Elemente werden über ihre Identität gefunden. [m]: so wurde sie verschoben. */
    private fun replaceSelection(s: Selection, nu: Selection?, m: Move? = null, links: Boolean = m != null) {
        val pg = doc.page(s.pageId)
        history.touch(doc, s.pageId)
        fun <T> swap(list: MutableList<T>, old: List<T>, new: List<T>?) {
            val ids = old.map { o -> list.indexOfFirst { it === o } }
            if (new == null) { ids.filter { it >= 0 }.sortedDescending().forEach { list.removeAt(it) }; return }
            ids.forEachIndexed { k, i -> if (i >= 0) list[i] = new[k] }
        }
        swap(pg.strokes, s.strokes, nu?.strokes); swap(pg.texts, s.texts, nu?.texts)
        swap(pg.highlights, s.highlights, nu?.highlights); swap(pg.images, s.images, nu?.images)
        // Links, die ganz über dem Verschobenen oder Gelöschten liegen, gehören dazu (wie in der App)
        if (links) s.bounds()?.let { b ->
            val over = pg.links.filter { it.x0 >= b.x - 4f && it.y0 >= b.y - 4f && it.x1 <= b.x + b.width + 4f && it.y1 <= b.y + b.height + 4f }
            pg.links.removeAll(over.toSet())
            if (m != null) over.mapTo(pg.links) { PageLink(m.x(it.x0), m.y(it.y0), m.x(it.x1), m.y(it.y1), it.target, it.label) }
        }
        if (history.commit(doc)) onChange()
        setSelection(nu)
    }

    private fun commitMove(s: Selection, m: Move) { if (m.dx != 0f || m.dy != 0f || m.k != 1f) replaceSelection(s, applyMove(s, m), m) }

    /** [links]: Links darüber mit löschen – nicht beim Ausschneiden, die Zwischenablage nimmt sie nicht mit. */
    fun deleteSelection(links: Boolean = true) { selection?.let { replaceSelection(it, null, links = links) } }

    fun copySelection(cut: Boolean = false) {
        if (edit != null) return
        marked?.let { Clip.putText(it.text); return }
        val s = selection ?: return
        clip = s
        // Texte und markierter PDF-Text auch für andere Programme
        Clip.putNotes((s.texts.filter { it.kind != TextKind.GRAPH }.map { it.y to it.text } + (s.highlights - own(s)).map { it.rects.getOrElse(1) { 0f } to it.text })
            .filter { it.second.isNotBlank() }.sortedBy { it.first }.joinToString("\n") { it.second })
        if (cut) deleteSelection(links = false)
    }

    /**
     * Kopierte Notizen einfügen: um die Stelle [at] im Fenster, sonst auf der aktuellen Seite leicht versetzt (oder dort, wo es herkam, wenn es
     * eine andere Seite ist) – ist die Stelle nicht zu sehen, mitten im Bild.
     */
    fun paste(at: java.awt.Point? = null) {
        val c = clip ?: return
        val b = c.bounds() ?: return
        val p = at?.let(::pageAt) ?: currentPage(); val id = pid(p); val e = ext(p)
        val off = if (c.pageId == id) 12f else 0f
        // am rechten oder unteren Rand nach links bzw. oben versetzt: sonst läge die Kopie genau auf dem Original
        var dx = if (b.x + b.width + off > e.right) -off else off; var dy = if (b.y + b.height + off > e.bottom) -off else off
        val x = sx(b.centerX.toFloat() + dx, p); val y = sy(b.centerY.toFloat() + dy, p)
        if (at != null || x < 0 || x > width || y < 0 || y > height || b.centerX + dx > e.right || b.centerY + dy > e.bottom) {
            dx = (at?.let { lx(it.x.toFloat(), p) } ?: seenX(p, 0.5f)) - b.centerX.toFloat(); dy = ly(at?.y?.toFloat() ?: (height / 2f), p) - b.centerY.toFloat()
        }
        val moved = applyMove(c, shift(p, b, dx, dy))
        val pg = doc.page(id)
        history.touch(doc, id)
        pg.strokes.addAll(moved.strokes); pg.texts.addAll(moved.texts); pg.highlights.addAll(moved.highlights); pg.images.addAll(moved.images)
        if (history.commit(doc)) onChange()
        val sel = Selection(id, moved.strokes, moved.texts, moved.highlights, moved.images)
        clip = sel   // samt Seite: nochmal einfügen versetzt auch dort
        choose(sel)
    }

    /** Auswahl umfärben: Striche (Marker behalten ihre Deckkraft), Texte, Markierungen – die auf ausgewähltem Text nicht: er wäre nicht mehr zu lesen. */
    fun recolorSelection(argb: Int) {
        val s = selection ?: return
        val own = own(s)
        val nu = Selection(s.pageId,
            s.strokes.map { o -> Stroke(o.tool, if (o.tool == Tool.MARKER) argb else (argb and 0xFFFFFF) or (o.color and 0xFF000000.toInt()), o.pts.copyOf(3 * o.n), o.n, o.shape, de.belm.pdfcanvas.refill(o, argb), o.dash) },
            s.texts.map { it.with(color = argb) }, s.highlights.map { if (it in own) it else Highlight(it.rects, argb, it.text, it.kind) }, s.images)
        replaceSelection(s, nu)
    }

    /** Alles auf der aktuellen Seite auswählen (Strg+A): die Notizen; gibt es keine, den Text. */
    fun selectAll() {
        val p = currentPage(); val id = pid(p); val pg = doc.peek(id)
        commitText()
        if (pg?.hasContent != true) tool = PcTool.MOUSE
        choose(pg?.let { Selection(id, it.strokes.toList(), it.texts.toList(), it.highlights.toList(), it.images.toList()) })
        if (selection == null) pageChars(p) { c -> if (tool == PcTool.MOUSE && selection == null && edit == null && refs.getOrNull(p)?.id == id) { mark(p, c, 0, c.lastIndex); onSelectionChanged?.invoke(null) } }
    }

    /** Liegt (x, y) auf dem Strich (bis [r] daneben)? */
    private fun near(s: Stroke, x: Float, y: Float, r: Float): Boolean {
        val far = r + s.avgWidth()
        if (s.maxX < x - far || s.minX > x + far || s.maxY < y - far || s.minY > y + far) return false
        return (0 until s.n).any { k -> s.w(k) > 0f && hypot(s.x(k) - x, s.y(k) - y) <= r + s.w(k) / 2 } ||
            (0 until s.n - 1).any { k -> s.seg(k) && Line2D.ptSegDist(s.x(k).toDouble(), s.y(k).toDouble(), s.x(k + 1).toDouble(), s.y(k + 1).toDouble(), x.toDouble(), y.toDouble()) <= r + s.w(k) / 2 }
    }

    /** Das oberste Element unter (x, y), in der Reihenfolge, in der gezeichnet wird: Abdeckband, Text, Striche, Textmarker, Bilder, Markierungen. */
    private fun pick(p: Int, x: Float, y: Float): Selection? {
        val pg = doc.peek(pid(p)) ?: return null
        fun sel(st: Stroke? = null, tx: TextBox? = null, hl: List<Highlight> = emptyList(), im: ImageItem? = null) = Selection(pid(p), listOfNotNull(st), listOfNotNull(tx), hl, listOfNotNull(im))
        fun stroke(which: (Tool) -> Boolean) = pg.strokes.lastOrNull { which(it.tool) && (near(it, x, y, 5f / scale) || insideFilled(it, x, y)) }?.let { sel(st = it) }
        return stroke { it == Tool.TAPE }
            ?: pg.texts.getOrNull(textAt(p, x, y, graphs = true))?.let { sel(tx = it, hl = highlightsIn(pg, listOf(it))) }
            ?: stroke { it != Tool.TAPE && it != Tool.MARKER }
            ?: stroke { it == Tool.MARKER }
            ?: pg.images.lastOrNull { x >= it.x && x <= it.x + it.w && y >= it.y && y <= it.y + it.h }?.let { sel(im = it) }
            ?: pg.highlights.lastOrNull { it.contains(x, y, 5f / scale) }?.let { sel(hl = listOf(it)) }
    }

    /** Was in der Schlinge oder im Rahmen liegt: Notizen, mit der Maus sonst der Text der PDF. */
    private fun finishLasso(p: Int, path: Path2D.Float) {
        val pg = doc.peek(pid(p)) ?: PageInk()
        fun inside(x: Float, y: Float) = path.contains(x.toDouble(), y.toDouble())
        // Strich gewählt, wenn mindestens die Hälfte seiner Punkte in der Schlinge liegt; sonst zählt die Mitte
        val st = pg.strokes.filter { s -> s.n > 0 && (0 until s.n).count { k -> inside(s.x(k), s.y(k)) } * 2 >= s.n }
        val tx = pg.texts.filter { val r = it.bounds(); inside(r.centerX(), r.centerY()) }
        val im = pg.images.filter { inside(it.x + it.w / 2, it.y + it.h / 2) }
        val hl = pg.highlights.filter { h -> h.rects.size >= 4 && inside((h.rects[0] + h.rects[2]) / 2, (h.rects[1] + h.rects[3]) / 2) }
        setSelection(Selection(pid(p), st, tx, (hl + highlightsIn(pg, tx)).distinct(), im))
        if (selection == null && tool == PcTool.MOUSE) charsOf(p).filter { inside((it.x0 + it.x1) / 2, (it.y0 + it.y1) / 2) }.let { mark(p, it, 0, it.lastIndex); onSelectionChanged?.invoke(null) }
    }

    // ---------- Eingabe ----------

    private var live: Stroke? = null
    private var liveHi: Highlight? = null
    internal var livePage = -1
    private var hoverPage = -1
    private var hoverX = 0f
    private var hoverY = 0f
    private var chars: List<CharBox>? = null
    private var charsPage: PageRef? = null
    /** Fing die Markierung auf einem getippten Feld an: dessen Zeichen, sonst null (dann gilt der Text der PDF, [chars]). */
    private var typed: List<CharBox>? = null
    private var hiStart = -1; private var hiEnd = -1
    /** Text-Werkzeug: gedrücktes Feld (Index, Startpunkt) und bisherige Verschiebung. */
    private var dragText: Triple<Int, Float, Float>? = null
    private var moveTo: Pair<Float, Float>? = null
    private var shapeStart: Pair<Float, Float>? = null
    /** Maus und Lasso: Schlinge oder Rahmen ziehen, Auswahl verschieben, an der Ecke skalieren, Text wählen. */
    private enum class Drag { FRAME, MOVE, SCALE, TEXT }
    private var drag = Drag.FRAME
    private var dragStart = 0f to 0f
    /** Schon weiter gezogen, als eine Hand beim Klicken zittert? */
    private var dragging = false
    /** Gedrückt, bevor der Text der Seite gelesen war: entscheiden, sobald er da ist. */
    private var undecided = false
    /** Text wählen: Schreibmarke am Anfang, zuletzt getroffenes Zeichen. */
    private var markFrom = 0; private var markAt = 0
    private fun hitsEdit(e: TextEdit, x: Float, y: Float): Boolean {
        val f = e.frame(); val pad = maxOf(4f, 4f / scale)
        return x >= f.left - pad && x <= f.right + pad && y >= f.top - pad && y <= f.bottom + pad
    }
    private fun eraserR() = 8f / scale

    /** Zeichen der Seite (für Text markieren), auch auf gedrehten Seiten (Rechtecke mitgedreht). */
    private fun loadChars(p: Int) {
        val r = refs[p]
        if (charsPage == r) return
        charsPage = r; chars = if (r.src < 0) emptyList() else null; pdfLinks = emptyList()
        if (r.src >= 0) pdf.links(r.src) { list -> if (charsPage == r) pdfLinks = list.map { l -> turned(r, l.x0, l.y0, l.x1, l.y1) { a, b, c, d -> PageLink(a, b, c, d, l.target) } } }
        if (r.src >= 0) pdf.chars(r.src) { list -> if (charsPage == r) { chars = rotateChars(r, list); later?.let { later = null; it() } } }
    }
    /** Doppelklick, bevor der Text der Seite gelesen war: kommt nach, sobald er da ist – außer es passiert vorher etwas anderes. */
    private var later: (() -> Unit)? = null
    private fun charsOf(p: Int) = chars.takeIf { charsPage == refs[p] }.orEmpty()

    /** Links der PDF auf dieser Seite; die am Tablet angelegten stehen in den Notizen. */
    private var pdfLinks = emptyList<PageLink>()
    /** Link angeklickt; Kurzinfo zu einem Link. */
    var onLink: ((PageLink) -> Unit)? = null
    var linkTitle: ((PageLink) -> String)? = null
    /**
     * Link, dem ein Klick bei (x, y) folgt. Einer vom Tablet liegt über seinen Notizen und gilt auch dort; auf einem der PDF geht eine Notiz vor.
     * Solange getippt wird oder etwas ausgewählt ist, beendet der Klick nur das.
     */
    internal fun linkAt(p: Int, x: Float, y: Float): PageLink? {
        if (tool != PcTool.MOUSE || edit != null || selection != null) return null
        fun on(l: List<PageLink>) = l.lastOrNull { it.contains(x, y, 0f) }
        return doc.peek(pid(p))?.links?.let(::on) ?: on(pdfLinks.takeIf { charsPage == refs[p] }.orEmpty())?.takeIf { pick(p, x, y) == null }
    }

    /** Auswahl, in deren Rahmen (x, y) liegt. */
    private fun framed(p: Int, x: Float, y: Float) = selection?.takeIf { s ->
        val b = s.bounds()
        s.pageId == pid(p) && b != null && x >= b.x - 4f && x <= b.x + b.width + 4f && y >= b.y - 4f && y <= b.y + b.height + 4f
    }

    /** Was ein Druck bei (x, y) anfasst und was dann ausgewählt ist (danach richtet sich auch der Mauszeiger). */
    private fun grab(p: Int, x: Float, y: Float): Pair<Drag, Selection?> {
        val s = selection?.takeIf { it.pageId == pid(p) }; val hs = 9f / scale
        s?.bounds()?.let { b -> if (abs(x - (b.x + b.width + 3f)) <= hs && abs(y - (b.y + b.height + 3f)) <= hs) return Drag.SCALE to s }
        val frame = framed(p, x, y)
        if (tool == PcTool.LASSO) return if (frame != null) Drag.MOVE to frame else Drag.FRAME to null
        val hit = pick(p, x, y)?.let { if (s?.holds(it) == true) s else it }
        listOf(hit, frame).firstOrNull { it != null && !soft(it, x, y) }?.let { return Drag.MOVE to it }
        if (nearestChar(charsOf(p), x, y, 10f) >= 0) return Drag.TEXT to null
        return (hit ?: frame)?.let { Drag.MOVE to it } ?: (Drag.FRAME to null)
    }

    /** Eine einzelne Markierung, ein Textmarker-Strich, die Fläche einer Form: Text darunter lässt sich trotzdem wählen. */
    private fun soft(o: Selection, x: Float, y: Float) = o.texts.isEmpty() && o.images.isEmpty() && o.strokes.size + o.highlights.size == 1 && o.strokes.none { it.tool != Tool.MARKER && near(it, x, y, 5f / scale) }

    private fun startDrag(p: Int, x: Float, y: Float) {
        val (d, s) = grab(p, x, y)
        drag = d; dragStart = x to y; moving = null; undecided = tool == PcTool.MOUSE && chars == null && (s == null || d == Drag.MOVE && soft(s, x, y))
        lassoPath = if (d == Drag.FRAME) Path2D.Float().apply { moveTo(x.toDouble(), y.toDouble()) } else null
        if (s !== selection || marked != null) setSelection(s)
        if (d == Drag.TEXT) { markAt = nearestChar(charsOf(p), x, y); markFrom = caretAt(charsOf(p), markAt, x, y) }
    }

    /** Schreibmarke am Zeichen [k]: davor oder (ab seiner Mitte) dahinter, auch in quer laufenden Zeilen. */
    private fun caretAt(c: List<CharBox>, k: Int, x: Float, y: Float): Int {
        val n = c[k]; val next = c.getOrNull(k + 1)?.takeIf { stacked(n, it) }; val prev = c.getOrNull(k - 1)?.takeIf { stacked(it, n) }
        val after = if (next == null && prev == null) x > (n.x0 + n.x1) / 2 else (y > (n.y0 + n.y1) / 2) == if (next != null) next.y0 > n.y0 else prev!!.y0 < n.y0
        return if (after) k + 1 else k
    }

    /** Das eine ausgewählte Textfeld bearbeiten (Graph: einstellen). */
    fun editSelected() {
        val s = selection ?: return; val t = s.texts.singleOrNull() ?: return
        openField(refs.indexOfFirst { it.id == s.pageId }, t, t.bounds().centerX(), t.bounds().centerY())
    }
    /** Schreibmarke an die Stelle (x, y) im Feld [t]; ein Graph hat seinen eigenen Dialog. */
    private fun openField(p: Int, t: TextBox, x: Float, y: Float) {
        clearSelection()
        if (t.kind == TextKind.GRAPH) onGraph?.invoke(doc.page(pid(p)).texts.indexOfFirst { it === t }, t) else beginText(p, x, y, t)
    }

    /** Doppelklick: Textfeld bearbeiten, Graph einstellen, sonst das Wort wählen; dreimal: die Zeile. */
    private fun doubleClick(p: Int, x: Float, y: Float, line: Boolean) {
        val k = textAt(p, x, y, graphs = true)
        if (k >= 0) { openField(p, doc.page(pid(p)).texts[k], x, y); return }
        if (chars == null) { val r = refs[p]; later = { if (refs.getOrNull(p) == r) doubleClick(p, x, y, line) }; return }
        if (grab(p, x, y).first != Drag.TEXT) return
        val c = charsOf(p); val at = nearestChar(c, x, y); var r = wordRange(c, IntArray(0), at)
        // die Zeile endet an einer großen Lücke: daneben steht eine andere Spalte
        if (line) { while (r.first > 0 && markRects(c, r.first - 1, r.last).size <= 4) r = r.first - 1..r.last; while (r.last < c.lastIndex && markRects(c, r.first, r.last + 1).size <= 4) r = r.first..r.last + 1 }
        mark(p, c, r.first, r.last); onSelectionChanged?.invoke(null)
    }

    /** Rechtsklick wählt aus, was darunter liegt; trifft er die Auswahl, bleibt sie. */
    private fun menuAt(e: MouseEvent) {
        val p = pageAt(e.point); here = p; val x = lx(e.x.toFloat(), p); val y = ly(e.y.toFloat(), p)
        if (edit?.let { it.pageId == pid(p) && hitsEdit(it, x, y) } != true) {
            commitText()
            if (marked?.let { it.pageId == pid(p) && it.hit(x, y) } != true) {
                val hit = pick(p, x, y)?.let { if (selection?.holds(it) == true) selection else it } ?: framed(p, x, y)
                if (hit != null) choose(hit) else clearSelection()
            }
        }
        onMenu?.invoke(e.x, e.y)
    }
    /** Der erste Klick eines Doppelklicks traf diese Seite (nicht noch die Kachel der Bibliothek). */
    private var clicked = false

    private inner class Mouse : MouseAdapter() {
        private var lastX = 0; private var lastY = 0
        private var panning = false
        /** Rechts gedrückt und (noch) nicht gezogen: beim Loslassen kommt das Menü. */
        private var menu: java.awt.Point? = null
        /** Link, auf den gedrückt wurde: Loslassen ohne Ziehen folgt ihm. */
        private var link: PageLink? = null
        /** Eine zweite Taste, solange die linke noch unten ist, gehört zu nichts: der Zug mit links geht weiter. */
        private fun extra(e: MouseEvent) = e.button != MouseEvent.BUTTON1 && e.modifiersEx and MouseEvent.BUTTON1_DOWN_MASK != 0

        override fun mousePressed(e: MouseEvent) {
            if (extra(e)) return
            onPress?.invoke()
            requestFocusInWindow(); later = null
            lastX = e.x; lastY = e.y
            menu = e.point.takeIf { e.button == MouseEvent.BUTTON3 }
            panning = tool == PcTool.HAND || e.button != MouseEvent.BUTTON1
            if (panning || e.clickCount > 1 && !clicked) return
            clicked = true
            val p = pageAt(e.point); here = p
            val x = lx(e.x.toFloat(), p); val y = ly(e.y.toFloat(), p)
            // neben der Seite fängt nur eine Auswahl an: Notizen dort wären nie zu sehen
            if (tool != PcTool.LASSO && tool != PcTool.MOUSE && (x < -mL(p) || x > pageW(p) || y < -mT(p) || y > sizes[p].second + mB(p))) { commitText(); return }
            livePage = p
            // Lernen: Strg+Klick deckt ein Abdeckband oder eine verdeckte Markierung auf bzw. zu
            if (e.isControlDown && toggleLearnAt(p, x, y)) { livePage = -1; return }
            when (tool) {
                PcTool.TAPE -> { shapeStart = x to y; live = Stroke(Tool.TAPE, tape.color).also { it.add(x, y, tape.widthPt) } }
                PcTool.PEN -> live = Stroke(Tool.PEN, pen.inkColor).also { it.add(x, y, pen.widthPt) }
                PcTool.MARKER -> live = Stroke(Tool.MARKER, marker.color).also { it.add(x, y, marker.widthPt) }
                PcTool.SHAPE -> { shapeStart = x to y; live = Stroke(Tool.PEN, shape.inkColor, shapeKind, if (shapeKind.closed) shapeFill else 0, shapeDash) }
                PcTool.ERASER -> { history.touch(doc, pid(p)); eraseAt(p, x, y) }
                PcTool.HILITE -> { loadChars(p); shapeStart = x to y; hiStart = startMark(p, x, y); hiEnd = hiStart }
                PcTool.LASSO -> { dragging = false; startDrag(p, x, y) }
                PcTool.MOUSE -> {
                    val ed = edit; link = linkAt(p, x, y)
                    // ins getippte Feld geklickt: nur die Schreibmarke setzen; daneben: fertig getippt
                    if (ed != null && ed.pageId == pid(p) && hitsEdit(ed, x, y)) { ed.caret = ed.indexAt(x - ed.x, y - ed.y); livePage = -1 }
                    else {
                        commitText(); loadChars(p); dragging = false
                        if (e.clickCount > 1) { livePage = -1; doubleClick(p, x, y, e.clickCount > 2) } else startDrag(p, x, y)
                    }
                }
                PcTool.TEXT -> {
                    // Graph angeklickt: eigener Dialog statt Text tippen
                    val gk = textAt(p, x, y, graphs = true)
                    val gt = doc.peek(pid(p))?.texts?.getOrNull(gk)
                    if (edit == null && gt != null && gt.kind == TextKind.GRAPH) { livePage = -1; onGraph?.invoke(gk, gt); return }
                    val k = textAt(p, x, y)
                    val ed = edit
                    // ins getippte Feld geklickt (so groß, wie es jetzt ist): nur die Schreibmarke setzen
                    if (ed != null && ed.pageId == pid(p) && hitsEdit(ed, x, y)) { ed.caret = ed.indexAt(x - ed.x, y - ed.y); dragText = null }
                    else if (k >= 0 && ed == null) { dragText = Triple(k, x, y) }
                    else beginText(p, x, y)
                }
                PcTool.HAND -> {}
            }
            repaint()
        }

        override fun mouseDragged(e: MouseEvent) {
            // eine zittrige Hand beim Rechtsklick verschiebt noch nichts
            menu?.let { if (it.distance(e.point) < 4) return else menu = null }
            if (panning) { scrollBy((lastX - e.x).toFloat(), (lastY - e.y).toFloat()); lastX = e.x; lastY = e.y; return }
            val p = livePage; if (p < 0) return
            val x = lx(e.x.toFloat(), p); val y = ly(e.y.toFloat(), p)
            hoverPage = p; hoverX = x; hoverY = y
            when (tool) {
                PcTool.PEN, PcTool.MARKER -> {
                    val s = live ?: return; val x0 = s.x(s.n - 1); val y0 = s.y(s.n - 1); val b = s.w(s.n - 1)
                    if (hypot(x - x0, y - y0) * scale < 1.2f) return
                    s.add(x, y, b)
                    // nur das neue Stück malen: bei vollen Seiten hinkte der Strich sonst der Maus hinterher
                    repaint(Rectangle2D.Float(sx(min(x0, x), p), sy(min(y0, y), p), abs(x - x0) * scale, abs(y - y0) * scale).bounds.apply { grow(Math.round(b * scale / 2) + 3, Math.round(b * scale / 2) + 3) })
                    return
                }
                PcTool.TAPE -> live?.let { s ->
                    // Band = gerade Strecke vom Anfang bis hierher (Umschalt: waagerecht)
                    val (x0, y0) = shapeStart ?: return
                    s.clear(); s.add(x0, y0, tape.widthPt); s.add(x, if (e.isShiftDown) y0 else y, tape.widthPt)
                }
                PcTool.SHAPE -> {
                    val (x0, y0) = shapeStart ?: return
                    var x1 = x; var y1 = y
                    // Umschalt: Linien, Pfeile, Schaltzeichen auf 0/45/90° einrasten; Rechteck/Ellipse quadratisch/rund
                    if (e.isShiftDown) {
                        if (Shapes.snaps(shapeKind)) {
                            val a = round(atan2(y - y0, x - x0) / (Math.PI / 4).toFloat()) * (Math.PI / 4).toFloat(); val l = hypot(x - x0, y - y0)
                            x1 = x0 + l * cos(a); y1 = y0 + l * sin(a)
                        } else { val d = max(abs(x - x0), abs(y - y0)); x1 = x0 + d * Math.signum(x - x0); y1 = y0 + d * Math.signum(y - y0) }
                    }
                    live?.let { s -> s.clear(); Shapes.build(s, shapeKind, x0, y0, x1, y1, shape.widthPt) }
                }
                PcTool.ERASER -> eraseAt(p, x, y)
                PcTool.HILITE -> {
                    markTo(p, x, y)
                    // der Text der Seite ist noch nicht gelesen: kommt nach, auch wenn bis dahin schon losgelassen ist
                    if (chars == null && typed == null) {
                        val from = shapeStart; val r = refs[p]
                        later = { if (charsPage == r && refs.getOrNull(p) == r) { val held = livePage == p; shapeStart = from; markTo(p, x, y); if (held) repaint() else finish(p) } }
                    }
                }
                PcTool.LASSO, PcTool.MOUSE -> {
                    val (x0, y0) = dragStart
                    if (undecided && chars != null) startDrag(p, x0, y0)
                    if (!dragging && hypot(x - x0, y - y0) * scale < 4f) return
                    dragging = true
                    when (drag) {
                        Drag.FRAME -> if (tool == PcTool.LASSO) lassoPath?.lineTo(x.toDouble(), y.toDouble())
                            else lassoPath = Path2D.Float(Rectangle2D.Float(min(x0, x), min(y0, y), abs(x - x0), abs(y - y0)))
                        // (vielleicht steht Text darunter, dann ist der gemeint)
                        Drag.MOVE -> if (!undecided) moving = selection?.bounds()?.let { shift(p, it, x - x0, y - y0) }
                        Drag.TEXT -> charsOf(p).let { c ->
                            markAt = markEnd(c, markAt, nearestChar(c, x, y, Float.MAX_VALUE), x, y)
                            val to = caretAt(c, markAt, x, y); mark(p, c, min(markFrom, to), max(markFrom, to) - 1)
                        }
                        Drag.SCALE -> selection?.bounds()?.let { b ->
                            // höchstens bis zum Seitenrand
                            val most = max(1f, min((pageW(p) - b.x) / max(1f, b.width), (sizes[p].second + mB(p) - b.y) / max(1f, b.height)))
                            val k = max((x - b.x) / max(1f, b.width + 3f), (y - b.y) / max(1f, b.height + 3f)).coerceIn(0.1f, most)
                            moving = Move(0f, 0f, k, b.x, b.y)
                        }
                    }
                }
                PcTool.TEXT -> dragText?.let { (k, x0, y0) -> doc.peek(pid(p))?.texts?.getOrNull(k)?.let { t ->
                    val n = t.translated(x - x0, y - y0).inside(ext(p)); moveTo = n.x - t.x to n.y - t.y
                } }
                PcTool.HAND -> {}
            }
            repaint()
        }

        override fun mouseReleased(e: MouseEvent) {
            if (extra(e)) return
            if (panning) { panning = false; if (menu != null) { menu = null; menuAt(e) }; return }
            val p = livePage
            when (tool) {
                PcTool.TEXT -> {
                    val d = dragText; val mv = moveTo
                    dragText = null; moveTo = null; livePage = -1
                    if (d != null && p >= 0) {
                        val (k, x0, y0) = d
                        if (mv != null && (abs(mv.first) + abs(mv.second)) * scale > 3f) {
                            val id = pid(p); val pg = doc.page(id); val t = pg.texts[k]
                            history.touch(doc, id); pg.swapText(t, t.translated(mv.first, mv.second))
                            if (history.commit(doc)) onChange()
                        } else beginText(p, x0, y0)
                    }
                    repaint(); return
                }
                PcTool.LASSO, PcTool.MOUSE -> {
                    if (p < 0) return
                    if (undecided && dragging) mouseDragged(e)
                    val lp = lassoPath; val mv = moving; val s = selection; val (x, y) = dragStart
                    lassoPath = null; moving = null; livePage = -1
                    // (der zweite Klick eines Doppelklicks träfe schon die andere Seite)
                    if (!dragging && tool == PcTool.MOUSE) link?.let { clicked = false; setSelection(null); onLink?.invoke(it); return }
                    // nur geklickt: das oberste Element unter der Maus (das Lasso behält seine Auswahl, wenn man hineinklickt)
                    if (!dragging) { if (drag == Drag.FRAME || drag != Drag.SCALE && tool == PcTool.MOUSE) setSelection(pick(p, x, y)) }
                    else if (lp != null) { lp.closePath(); finishLasso(p, lp) }
                    else if (drag == Drag.TEXT) onSelectionChanged?.invoke(null)
                    else if (s != null && mv != null) commitMove(s, mv)
                    repaint(); return
                }
                else -> {}
            }
            finish(p)
        }

        /** Markieren bis (x, y). */
        private fun markTo(p: Int, x: Float, y: Float) {
            // die Zeichen kamen erst nach dem Drücken: trotzdem dort anfangen, wo gedrückt wurde
            if (hiStart < 0) { hiStart = shapeStart?.let { (a, b) -> startMark(p, a, b) }?.takeIf { it >= 0 } ?: startMark(p, x, y); hiEnd = hiStart }
            if (hiStart < 0) return
            // das Ende darf weit neben dem Text liegen (über die Zeile hinausgezogen)
            hiEnd = (typed ?: chars.orEmpty()).let { c -> markEnd(c, hiEnd, nearestChar(c, x, y, Float.MAX_VALUE), x, y) }
            liveHi = highlightOf(min(hiStart, hiEnd), max(hiStart, hiEnd))
        }

        /** Gezeichnetes oder Markiertes auf Seite [p] eintragen. */
        private fun finish(p: Int) {
            if (p >= 0) {
                val id = pid(p)
                live?.let { s ->
                    // Formen: nur mit Ausdehnung (ein Klick macht keine Form)
                    if ((tool != PcTool.SHAPE && tool != PcTool.TAPE) || (s.n > 1 && (s.maxX - s.minX + s.maxY - s.minY) * scale > 4f)) {
                        history.touch(doc, id); doc.page(id).strokes.add(if (tool == PcTool.SHAPE || tool == PcTool.TAPE) s else s.smoothed())
                    }
                }
                liveHi?.let { h -> history.touch(doc, id); doc.page(id).highlights.add(h) }
                if (tool == PcTool.HILITE && typed == null && chars?.isEmpty() == true) onHint?.invoke(de.belm.pdfcanvas.L.t("Kein Text auf dieser Seite (eingescannt?) – nimm den Textmarker"))
                if (history.commit(doc)) onChange()
            }
            live = null; liveHi = null; livePage = -1; hiStart = -1; shapeStart = null
            repaint()
        }

        override fun mouseMoved(e: MouseEvent) {
            val p = pageAt(e.point); val x = lx(e.x.toFloat(), p); val y = ly(e.y.toFloat(), p)
            if (tool == PcTool.HILITE || tool == PcTool.MOUSE) loadChars(p)
            val l = linkAt(p, x, y); toolTipText = l?.let { linkTitle?.invoke(it) }
            if (tool == PcTool.LASSO || tool == PcTool.MOUSE) point(
                if (l != null) Cursor.HAND_CURSOR else if (edit?.let { it.pageId == pid(p) && hitsEdit(it, x, y) } == true) Cursor.TEXT_CURSOR
                else when (grab(p, x, y).first) { Drag.MOVE -> Cursor.MOVE_CURSOR; Drag.SCALE -> Cursor.SE_RESIZE_CURSOR; Drag.TEXT -> Cursor.TEXT_CURSOR; Drag.FRAME -> Cursor.DEFAULT_CURSOR })
            if (tool != PcTool.ERASER) return
            hoverPage = p; hoverX = x; hoverY = y; repaint()
        }

        override fun mouseWheelMoved(e: MouseWheelEvent) {
            val r = e.preciseWheelRotation.toFloat()
            when {
                e.isControlDown -> zoomAt(Math.pow(1.12, -r.toDouble()).toFloat(), e.x.toFloat(), e.y.toFloat())
                e.isShiftDown -> scrollBy(r * 60f, 0f)
                // so weit, wie im System eingestellt (üblich: 3 Zeilen je Raste, oder ganze Bildschirme)
                e.scrollType == MouseWheelEvent.WHEEL_BLOCK_SCROLL -> scrollBy(0f, r * vh * 0.9f)
                else -> scrollBy(0f, r * e.scrollAmount * 20f)
            }
        }
    }

    /** Ganze Striche, Markierungen und Textfelder (samt Markierungen darauf) unter dem Radierer entfernen (wie der Radierer der App ab Werk; Bilder bleiben). */
    private fun eraseAt(p: Int, x: Float, y: Float) {
        val pg = doc.peek(pid(p)) ?: return
        val r = eraserR()
        val hit = pg.strokes.filter { near(it, x, y, r) }
        val hl = pg.highlights.filter { it.contains(x, y, r) }
        if (hit.isNotEmpty()) pg.strokes.removeAll(hit.toSet())
        if (hl.isNotEmpty()) pg.highlights.removeAll(hl.toSet())
        pg.texts.filter { val b = it.bounds(); x >= b.left - r && x <= b.right + r && y >= b.top - r && y <= b.bottom + r }.forEach { pg.swapText(it, null) }
    }

    /** Anfang einer Markierung bei (x, y): im getippten Feld dort, sonst im Text der PDF nahe daran; -1 = kein Text. */
    private fun startMark(p: Int, x: Float, y: Float): Int {
        typed = doc.peek(pid(p))?.texts?.lastOrNull { it.bounds().apply { inset(-4f, -4f) }.contains(x, y) }?.charBoxes()?.ifEmpty { null }
        return nearestChar(typed ?: chars.orEmpty(), x, y)
    }

    private fun nearestChar(cs: List<CharBox>, x: Float, y: Float, reach: Float = 20f): Int {
        var best = -1; var bd = Float.MAX_VALUE
        for ((k, c) in cs.withIndex()) {
            val dx = max(0f, max(c.x0 - x, x - c.x1)); val dy = max(0f, max(c.y0 - y, y - c.y1))
            val d = dx * dx + dy * dy * 4
            if (d < bd) { bd = d; best = k }
        }
        return if (bd <= reach * reach) best else -1
    }

    private fun highlight(rects: FloatArray, text: String, kind: Int) = Highlight(rects, if (kind == Highlight.HL_MARK) hilite.color else underline.color, text, kind)

    /** Zeichen a..b als Markierung: je Zeile ein Rechteck (wie die App); Art und Farbe nach [hiliteKind]. */
    private fun highlightOf(a: Int, b: Int): Highlight? {
        val cs = typed ?: chars ?: return null
        val (lo, hi) = trimWs(cs, a, b)
        val rects = markRects(cs, lo, hi)
        if (rects.isEmpty()) return null
        return highlight(rects, textOf(cs, lo, hi), hiliteKind)
    }

    /** Volltext einer Seite (für die Suche), Zeichen in Anzeige-Lage. */
    fun pageChars(p: Int, done: (List<CharBox>) -> Unit) {
        val r = refs.getOrNull(p) ?: return done(emptyList())
        if (r.src < 0) return done(emptyList())
        pdf.chars(r.src) { list -> done(rotateChars(r, list)) }
    }

    /** Zeichen-Rechtecke der Originalseite in die Lage einer in der App gedrehten Seite bringen (PageRef.rot). */
    private fun rotateChars(r: PageRef, list: List<CharBox>): List<CharBox> {
        if (r.rot == 0) return list
        return list.map { c -> turned(r, c.x0, c.y0, c.x1, c.y1) { a, b, d, e -> CharBox(a, b, d, e, c.ch) } }
    }
    private fun <T> turned(r: PageRef, x0: Float, y0: Float, x1: Float, y1: Float, make: (Float, Float, Float, Float) -> T): T {
        val (sw, sh) = pdf.sizes.getOrElse(r.src) { 595f to 842f }
        return when (r.rot) {
            90 -> make(sh - y1, x0, sh - y0, x1)
            180 -> make(sw - x1, sh - y1, sw - x0, sh - y0)
            270 -> make(y0, sw - x1, y1, sw - x0)
            else -> make(x0, y0, x1, y1)
        }
    }

    /** Textfeld [old] an Stelle [k] der aktuellen Seite durch [nu] ersetzen (z. B. bearbeiteter Graph). */
    fun replaceText(k: Int, old: TextBox, nu: TextBox) {
        for (p in refs.indices) {
            val pg = doc.peek(pid(p)) ?: continue
            if (pg.texts.getOrNull(k) === old) {
                history.touch(doc, pid(p)); pg.texts[k] = nu
                if (history.commit(doc)) onChange()
                repaint(); return
            }
        }
    }

    /** Abdeckband oder verdeckte Markierung unter dem Punkt auf-/zudecken (nur Anzeige, keine Änderung der Notizen). */
    private fun toggleLearnAt(p: Int, x: Float, y: Float): Boolean {
        val pg = doc.peek(pid(p)) ?: return false
        val pad = 4f / scale
        pg.strokes.lastOrNull { s -> s.tool == Tool.TAPE && s.n > 1 && Line2D.ptSegDist(s.x(0).toDouble(), s.y(0).toDouble(), s.x(s.n - 1).toDouble(), s.y(s.n - 1).toDouble(), x.toDouble(), y.toDouble()) <= s.w(0) / 2 + pad }
            ?.let { s -> if (!Ink2D.tapeOpen.remove(s)) Ink2D.tapeOpen.add(s); repaint(); return true }
        pg.highlights.lastOrNull { Learn.hides(it) && it.contains(x, y, pad) }?.let { h -> if (!Learn.open.remove(h)) Learn.open.add(h); repaint(); return true }
        return false
    }

    /** Was gerade mit gedrückter Maustaste läuft, hier beenden (Rückgängig, Werkzeugwechsel, Seite gelöscht): sonst träfe das Loslassen eine andere Seite. */
    private fun endGesture() {
        if (livePage < 0) return
        // schon Radiertes ist ein eigener Schritt
        if (history.commit(doc)) onChange()
        live = null; liveHi = null; livePage = -1; hiStart = -1; shapeStart = null; dragText = null; moveTo = null; moving = null; lassoPath = null
    }

    /** Vor einer Seiten-Aktion: Zug beenden und offenes Textfeld in die Seite setzen (es käme sonst danach doppelt oder auf der falschen Seite an). */
    fun settle() { endGesture(); commitText() }

    /** Ein anderes Dokument wird bedient (Tab gewechselt, andere Seite im Splitscreen angeklickt). */
    fun leave() { settle(); clearSelection(); clicked = false }

    fun undo() {
        // offenes Textfeld: zurück geht das Getippte; war nichts getippt, geht nur das Feld zu – sonst verschwände dahinter noch ein Strich
        val typing = edit != null; val last = history.last
        settle(); clearSelection()
        if (typing && history.last === last) return
        if (history.undo(doc) != null) replayed()
    }
    fun redo() { settle(); clearSelection(); if (history.redo(doc) != null) replayed() }
    /** Kam dabei eine Seite (wieder) dazu, steht sie jetzt vor einem. */
    private fun replayed() {
        val old = refs.mapTo(HashSet()) { it.id }
        relayout(); refs.indexOfFirst { it.id !in old }.takeIf { it >= 0 }?.let(::goToPage); onChange()
    }

    /** Nach einer Seiten-/Rand-Änderung durch [PageOps]: neu aufbauen, melden. */
    internal fun layoutChanged() { clearSelection(); relayout(); onChange() }

    internal companion object {
        const val START_W = 1100f
        /** Ab dieser Breite gehen zwei Seiten nebeneinander (A4 bei gut 80 %); von selbst erst ab [AUTO_W], da ist die Schrift gut zu lesen. */
        const val TWO_W = 1300
        const val AUTO_W = 1500
        const val GAP = 10f
        const val BAR = 12
        /** Für alle Dokumente gemeinsam: aus einem Skript kopieren, ins andere einfügen (Bilder liegen ohnehin im selben Ordner). */
        var shared: Selection? = null
    }
}
