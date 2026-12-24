package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.CharBox
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.History
import de.belm.pdfcanvas.ImageItem
import de.belm.pdfcanvas.PageInk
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
import de.belm.pdfcanvas.markEnd
import de.belm.pdfcanvas.markRects
import de.belm.pdfcanvas.marksOn
import de.belm.pdfcanvas.swapText
import de.belm.pdfcanvas.textOf
import de.belm.pdfcanvas.trimWs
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
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin

/** Werkzeuge am PC (Maus: kein Druck, die Breite ist fest). */
enum class PcTool { PEN, MARKER, HILITE, SHAPE, ERASER, LASSO, TEXT, TAPE, HAND }

/** Ausgewählte Notizen einer Seite (Lasso). Die Elemente selbst sind unveränderlich; Ändern = ersetzen. */
class Selection(val pageId: Int, val strokes: List<Stroke>, val texts: List<TextBox>, val highlights: List<Highlight>, val images: List<ImageItem>) {
    val isEmpty get() = strokes.isEmpty() && texts.isEmpty() && highlights.isEmpty() && images.isEmpty()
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

/**
 * Seiten untereinander wie in der App (Spalte, 10 pt Abstand, linke Ränder ragen nach links). Zeichnet PDF + Notizen,
 * nimmt Maus-Eingaben an. Jede Änderung läuft über [History] (Rückgängig) und meldet sich bei [onChange].
 * [imgDir]: eingefügte Bilder (files/img, wie in der App). [tools]: Farben, Breiten, Arten – für alle offenen Dokumente dieselben.
 */
class PageView(val doc: DocState, val pdf: PdfPages, val imgDir: File? = null, val tools: Tools = Tools(), private val onChange: () -> Unit) : JComponent() {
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
    var tool = PcTool.PEN
        set(v) {
            endGesture()
            if (v != PcTool.TEXT) commitText()
            if (v != PcTool.LASSO) clearSelection()
            field = v
            cursor = Cursor.getPredefinedCursor(when (v) { PcTool.HAND -> Cursor.HAND_CURSOR; PcTool.TEXT -> Cursor.TEXT_CURSOR; PcTool.LASSO -> Cursor.DEFAULT_CURSOR; else -> Cursor.CROSSHAIR_CURSOR })
            repaint()
        }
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
    /** Graph angeklickt (Text-Werkzeug): bearbeiten (Index, Feld). */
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
    /** Lasso-Auswahl (null = keine) und Meldung an die Leiste. */
    var selection: Selection? = null; private set
    var onSelectionChanged: ((Selection?) -> Unit)? = null
    /** Nachtmodus: Seiten dunkel (Farben umgekehrt), Notizen bleiben lesbar. */
    var night = false
        set(v) { field = v; Ink2D.night = v; repaint() }
    /** Suchtreffer zum Hervorheben: Seite (Position) → je Treffer seine Rechtecke x0,y0,x1,y1 … (eins je Zeile); [searchFocus] = aktueller Treffer. */
    var searchRects: Map<Int, List<FloatArray>> = emptyMap()
        set(v) { field = v; repaint() }
    var searchFocus: Pair<Int, Int>? = null

    /** pt → Bildschirm-Pixel (logisch). */
    var scale = 1.4f; private set
    internal var tx = 0f
    internal var ty = 0f
    internal lateinit var refs: List<PageRef>
    internal lateinit var sizes: List<Pair<Float, Float>>
    internal lateinit var lefts: FloatArray
    internal lateinit var tops: FloatArray
    private var contentW = 0f
    private var contentH = 0f
    private var fitted = false
    /** Oben/unten von schwebenden Leisten verdeckt: Anfang und Ende des Dokuments bleiben daneben sichtbar (Seiten laufen darunter durch). */
    private var insetTop = 0f
    private var insetBottom = 0f
    fun setInsets(top: Float, bottom: Float) {
        if (top == insetTop && bottom == insetBottom) return
        // ganz oben im Dokument: mitgehen, wenn die Leiste höher wird (sonst verdeckte sie den Seitenanfang)
        if (fitted && ty >= insetTop - 1f) ty = top
        insetTop = top; insetBottom = bottom
        if (fitted) { clamp(); repaint() }
    }
    private var lastW = 0
    /** Zoom noch wie beim Öffnen: dann passt er sich dem Fenster an; wer selbst gezoomt hat, behält seinen Zoom. */
    private var autoFit = false
    internal fun resized() {
        if (!fitted) return
        if (lastW != width) {
            if (autoFit) { val top = (insetTop - ty) / scale; fitStart(); ty = insetTop - top * scale } else tx += (width - lastW) / 2f
        }
        lastW = width; clamp(); repaint()
    }
    /** Seite, die beim ersten Zeichnen gezeigt wird (weiterlesen, wo man aufgehört hat). */
    var startPage = 0
    /** Seite zum Merken: ein Tab, den noch niemand angesehen hat, behält seine alte Stelle. */
    val lastPage get() = if (fitted) currentPage() else startPage
    /** Mausdruck, noch bevor das Werkzeug wirkt: im Splitscreen wird diese Seite die aktive. */
    var onPress: (() -> Unit)? = null

    init {
        isOpaque = true
        tool = PcTool.PEN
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

    /** Wie DocumentView.relayout mit einer Spalte. */
    fun relayout() {
        val before = if (::refs.isInitialized) refs else emptyList()
        refs = ArrayList(doc.layout)
        sizes = refs.map { displaySize(it) }
        val gap = 10f
        val maxOrigW = sizes.maxOfOrNull { it.first } ?: 1f
        val maxL = refs.indices.maxOfOrNull { mL(it) } ?: 0f
        var slotW = 1f
        for (i in refs.indices) slotW = max(slotW, (maxOrigW - sizes[i].first) / 2 + pageW(i))
        slotW += maxL
        lefts = FloatArray(refs.size); tops = FloatArray(refs.size)
        var y = gap
        for (i in refs.indices) {
            tops[i] = y + mT(i)
            lefts[i] = gap + maxL + (maxOrigW - sizes[i].first) / 2
            y += mT(i) + sizes[i].second + mB(i) + gap
        }
        contentW = 2 * gap + slotW; contentH = y
        if (width > 0) clamp()
        repaint()
        // offene Fenster (Inhalt, Suche) zeigen Seitenzahlen: nur, wenn sich die Seiten wirklich geändert haben
        firePropertyChange("pages", before, refs)
    }

    internal fun sx(lx: Float, p: Int) = (lx + lefts[p]) * scale + tx
    internal fun sy(ly: Float, p: Int) = (ly + tops[p]) * scale + ty
    internal fun lx(x: Float, p: Int) = (x - tx) / scale - lefts[p]
    internal fun ly(y: Float, p: Int) = (y - ty) / scale - tops[p]

    /** Seite unter dem Punkt (inkl. Ränder), sonst die nächste. */
    internal fun pageAt(y: Float): Int {
        val cy = (y - ty) / scale
        var best = 0
        for (i in refs.indices) if (tops[i] - mT(i) <= cy) best = i
        return best
    }

    fun fitWidth() {
        if (width == 0) return
        autoFit = false
        scale = (width / contentW).coerceIn(0.2f, 8f)
        tx = (width - contentW * scale) / 2
        clamp(); repaint()
    }

    /** Erster Blick: Seitenbreite, auf großen Bildschirmen höchstens [START_W] Pixel – sonst sähe man nur ein Drittel der Seite. */
    private fun fitStart() {
        fitWidth()
        if (width > START_W) { scale = min(scale, START_W / contentW); tx = (width - contentW * scale) / 2; clamp() }
        autoFit = true
    }
    val zoomPercent get() = Math.round(scale / 1.3333f * 100)

    fun zoomAt(f: Float, x: Float, y: Float) {
        val ns = (scale * f).coerceIn(0.2f, 8f)
        tx = x - (x - tx) * ns / scale; ty = y - (y - ty) * ns / scale
        autoFit = false
        scale = ns; clamp(); repaint()
    }

    fun scrollBy(dx: Float, dy: Float) { tx -= dx; ty -= dy; clamp(); repaint() }

    private fun clamp() {
        val cw = contentW * scale; val ch = contentH * scale
        tx = if (cw <= width) (width - cw) / 2 else tx.coerceIn(width - cw, 0f)
        val vh = height - insetTop - insetBottom
        ty = if (ch <= vh) insetTop + (vh - ch) / 2 else ty.coerceIn(height - insetBottom - ch, insetTop)
    }

    fun currentPage(): Int = pageAt(height / 2f)
    val pageCount get() = refs.size
    fun goToPage(i: Int) { ty = insetTop - (tops[i.coerceIn(0, refs.size - 1)] - mT(i.coerceIn(0, refs.size - 1)) - 10f) * scale; clamp(); repaint() }

    /** Blättern: von der Seite aus, die oben am Rand liegt – bei kleinen Seiten liegt in der Fenstermitte schon die nächste. */
    fun turnPage(d: Int) = goToPage(pageAt(insetTop + 10f * scale + 2f) + d)

    /** Stelle (Seiten-Koordinaten) ins Bild holen, z. B. einen Suchtreffer. */
    fun showSpot(p: Int, y: Float) { ty = height / 3f - (tops[p] + y) * scale; clamp(); repaint() }

    // ---------- Zeichnen ----------

    override fun paintComponent(g0: Graphics) {
        if (!fitted && width > 0) { fitted = true; lastW = width; fitStart(); goToPage(startPage) }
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
            if (bot < 0 || top > height) continue
            paintPage(g, i, dev)
        }
    }

    private fun paintPage(g: Graphics2D, i: Int, dev: Float) {
        val r = refs[i]; val (w, h) = sizes[i]
        val pg = doc.peek(r.id)
        val old = g.transform; val oldClip = g.clip
        g.translate(sx(0f, i).toDouble(), sy(0f, i).toDouble()); g.scale(scale.toDouble(), scale.toDouble())
        // Ränder (Papier) und Seite
        val ext = Rectangle2D.Float(-mL(i), -mT(i), pageW(i) + mL(i), h + mT(i) + mB(i))
        if (pg?.hasMargin == true) drawMargins(g, i, pg, ext)
        if (r.blank) drawPaper(g, Rectangle2D.Float(0f, 0f, w, h), r.paper)
        else {
            val px = quant(scale * dev)
            val img = (pdf.image(r.src, px) { repaint() } ?: pdf.anyImage(r.src))?.let { if (night) Ink2D.inverted(it) else it }
            if (img == null) { g.color = Color.WHITE; g.fill(Rectangle2D.Float(0f, 0f, w, h)) }
            else {
                // eigene Drehung der App (PageRef.rot) im Uhrzeigersinn: Bild der Originalseite gedreht einsetzen
                val sw = if (r.rot % 180 != 0) h else w; val sh = if (r.rot % 180 != 0) w else h
                val o = g.transform
                when (r.rot) { 90 -> { g.translate(w.toDouble(), 0.0); g.rotate(Math.PI / 2) }; 180 -> { g.translate(w.toDouble(), h.toDouble()); g.rotate(Math.PI) }; 270 -> { g.translate(0.0, h.toDouble()); g.rotate(-Math.PI / 2) } }
                g.drawImage(img, java.awt.geom.AffineTransform.getScaleInstance(sw / img.width.toDouble(), sh / img.height.toDouble()), null)
                g.transform = o
            }
        }
        g.clip(ext)
        val e = edit?.takeIf { it.pageId == r.id }
        val sel = selection?.takeIf { it.pageId == r.id }
        pg?.let { p -> Ink2D.drawPage(g, p, skipText = if (e != null && e.index >= 0) e.index else -1, imgDir = imgDir, hide = if (sel != null && moving != null) sel else null) }
        e?.let { drawEdit(g, it) }
        if (i == livePage) {
            live?.let { Ink2D.drawStroke(g, it) }; liveHi?.let { Ink2D.drawHighlight(g, it) }
            val d = dragText; val mv = moveTo
            if (d != null && mv != null) pg?.texts?.getOrNull(d.first)?.let { t ->
                g.color = Color(0x802F7BE6.toInt(), true); g.stroke = BasicStroke(1f / scale)
                val b = t.bounds(); g.draw(Rectangle2D.Float(b.left + mv.first, b.top + mv.second, b.width(), b.height()))
            }
            lassoPath?.let { lp ->
                g.color = Theme.ACCENT; g.stroke = BasicStroke(1.2f / scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f, floatArrayOf(4f / scale, 3f / scale), 0f)
                g.draw(lp)
            }
        }
        sel?.let { drawSelection(g, it) }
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

    /** Ränder: jede Randseite mit ihrem Papier (wie die App: links, oben, rechts, unten). */
    private fun drawMargins(g: Graphics2D, i: Int, pg: PageInk, ext: Rectangle2D.Float) {
        val (w, h) = sizes[i]
        val def = doc.paper?.copy(template = null) ?: Paper.DEFAULT
        val l = pg.marginL; val t = pg.marginT; val r = pg.marginPt; val b = pg.marginB
        if (l > 0) drawPaper(g, Rectangle2D.Float(-l, -t, l, h + t + b), pg.sidePaper(0, def))
        if (r > 0) drawPaper(g, Rectangle2D.Float(w, -t, r, h + t + b), pg.sidePaper(2, def))
        if (t > 0) drawPaper(g, Rectangle2D.Float(0f, -t, w, t), pg.sidePaper(1, def))
        if (b > 0) drawPaper(g, Rectangle2D.Float(0f, h, w, b), pg.sidePaper(3, def))
        ext.hashCode()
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

    private fun beginText(p: Int, x: Float, y: Float) {
        commitText()
        val id = pid(p)
        val k = textAt(p, x, y)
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
        val x = lx(width * 0.3f, p).coerceIn(0f, max(0f, sizes[p].first - 40f))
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

    /** Der Cursor bleibt beim Tippen im Fenster: die Seite rückt nur nach, wenn er sonst hinausliefe. */
    private fun followCaret(e: TextEdit, p: Int) {
        val (cx, base, size) = e.caretAt(e.caret); val m = 16f
        val x = sx(e.x + cx, p); val top = sy(e.y + base - size, p) - m; val low = sy(e.y + base + size * 0.3f, p) + m
        scrollBy(min(0f, x - m) + max(0f, x + m - width), if (top < insetTop) top - insetTop else max(0f, low - (height - insetBottom)))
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
     * Neues Feld mitten im Bild, ganz auf der Seite (samt Rand): Text, der dort nicht in eine Zeile passt, bricht um. Schon vorhandene
     * Felder an der Stelle bleiben frei – sonst lägen zwei Ergebnisse aufeinander.
     */
    private fun addText(s: String, kind: TextKind): TextBox {
        val p = currentPage(); val id = pid(p); val pw = sizes[p].first; val e = ext(p)
        var t = TextBox(lx(width * 0.3f, p).coerceIn(0f, max(0f, pw - 20f)), ly(height * 0.4f, p).coerceIn(0f, max(0f, sizes[p].second - 20f)), textSize, textColor, s, kind)
        if (kind == TextKind.TEXT && t.bounds().right > pw) t = t.at(pw * 0.1f, t.y).withWrap(pw * 0.8f)
        t = de.belm.pdfcanvas.freeSpot(t.inside(e), doc.peek(id)?.texts?.map { it.bounds() }.orEmpty(), e.bottom)
        history.touch(doc, id)
        doc.page(id).texts.add(t)
        if (history.commit(doc)) onChange()
        return t
    }

    /** Bild aus einer Datei auf die aktuelle Seite; [at] = Stelle im Fenster (hineingezogen). false = kein lesbares Bild. */
    fun insertImage(src: File, at: java.awt.Point? = null): Boolean {
        place(Pics.add(src, imgDir ?: return false) ?: return false, at)
        return true
    }

    /** Bild aus der Zwischenablage oder einem anderen Programm. */
    fun insertImage(img: java.awt.image.BufferedImage, at: java.awt.Point? = null) { place(Pics.add(img, imgDir ?: return), at) }

    /** In Originalgröße (96 dpi), höchstens 60 % der Seitenbreite und halbe Höhe; dann gleich ausgewählt zum Verschieben. */
    private fun place(pic: Pics.Pic, at: java.awt.Point?) {
        val p = if (at == null) currentPage() else pageAt(at.y.toFloat())
        val (pw, ph) = sizes[p]
        val k = minOf(0.75f, pw * 0.6f / pic.w, ph * 0.5f / pic.h)
        val w = pic.w * k; val h = pic.h * k
        val cx = if (at == null) pw / 2 else lx(at.x.toFloat(), p)
        val cy = ly(at?.y?.toFloat() ?: (height / 2f), p)   // ohne Stelle: Bildmitte in die Fenstermitte
        val im = ImageItem(pic.name, (cx - w / 2).coerceAtMost(pageW(p) - w).coerceAtLeast(-mL(p)), (cy - h / 2).coerceAtMost(ph + mB(p) - h).coerceAtLeast(-mT(p)), w, h)
        val id = pid(p)
        history.touch(doc, id)
        doc.page(id).images.add(im)
        if (history.commit(doc)) onChange()
        tool = PcTool.LASSO
        setSelection(Selection(id, emptyList(), emptyList(), emptyList(), listOf(im)))
    }

    /** Text aus einem anderen Programm als neues Feld, gleich ausgewählt zum Verschieben. */
    fun pasteText(s: String) {
        val kind = if (tool == PcTool.TEXT) textKind else TextKind.TEXT; val t = addText(clean(s, kind).trim('\n'), kind)
        tool = PcTool.LASSO
        setSelection(Selection(pid(currentPage()), emptyList(), listOf(t), emptyList(), emptyList()))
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
                // Auswahl: Entf löscht, Esc hebt auf, Pfeile schieben
                val s = selection
                if (s == null) {
                    // nichts gewählt: Pfeiltasten schieben die Seite
                    when (ev.keyCode) { KeyEvent.VK_UP -> scrollBy(0f, -60f); KeyEvent.VK_DOWN -> scrollBy(0f, 60f); KeyEvent.VK_LEFT -> scrollBy(-60f, 0f); KeyEvent.VK_RIGHT -> scrollBy(60f, 0f); else -> return }
                    ev.consume(); return
                }
                when (ev.keyCode) {
                    KeyEvent.VK_DELETE, KeyEvent.VK_BACK_SPACE -> { deleteSelection(); ev.consume() }
                    KeyEvent.VK_ESCAPE -> { clearSelection(); ev.consume() }
                    KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN -> {
                        val st = (if (ev.isShiftDown) 10f else 1f)
                        val dx = when (ev.keyCode) { KeyEvent.VK_LEFT -> -st; KeyEvent.VK_RIGHT -> st; else -> 0f }
                        val dy = when (ev.keyCode) { KeyEvent.VK_UP -> -st; KeyEvent.VK_DOWN -> st; else -> 0f }
                        s.bounds()?.let { b -> commitMove(s, shift(refs.indexOfFirst { it.id == s.pageId }, b, dx, dy)) }; ev.consume()
                    }
                }
                return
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

    // ---------- Lasso ----------

    /** Verschieben/Skalieren der Auswahl: erst verschieben um (dx, dy), dann um (ax, ay) mit Faktor [k] skalieren. */
    data class Move(val dx: Float, val dy: Float, val k: Float, val ax: Float, val ay: Float)
    private var moving: Move? = null
    private var lassoPath: Path2D.Float? = null
    /** Zwischenablage der App (Kopieren/Ausschneiden/Einfügen von Notizen). */
    private var clip: Selection? by Companion::shared

    private fun setSelection(s: Selection?) { selection = s?.takeIf { !it.isEmpty }; onSelectionChanged?.invoke(selection); repaint() }
    fun clearSelection() { if (selection != null || lassoPath != null) { lassoPath = null; moving = null; setSelection(null) } }

    /** Um (dx, dy) verschieben, soweit [b] dabei auf Seite [p] (samt Rand) bleibt – daneben wäre es nicht zu sehen und nicht mehr zu fassen. */
    private fun shift(p: Int, b: Rectangle2D.Float, dx: Float, dy: Float): Move {
        fun most(d: Float, start: Float, end: Float) = d.coerceIn(min(start, end), max(start, end))
        val e = ext(p)
        return Move(most(dx, e.left - b.x, e.right - b.x - b.width), most(dy, e.top - b.y, e.bottom - b.y - b.height), 1f, 0f, 0f)
    }

    /** Ausgewählte Markierungen, die auf einem ausgewählten Textfeld liegen: sie gehören zu dessen Text. */
    private fun own(s: Selection): Set<Highlight> = doc.peek(s.pageId)?.let { highlightsIn(it, s.texts).toSet() }.orEmpty()

    private fun transformRect(b: Rectangle2D.Float, m: Move): Rectangle2D.Float {
        val x0 = m.ax + (b.x + m.dx - m.ax) * m.k; val y0 = m.ay + (b.y + m.dy - m.ay) * m.k
        return Rectangle2D.Float(x0, y0, b.width * m.k, b.height * m.k)
    }

    /** Auswahl verschoben/skaliert als neue Elemente (Striche samt Breite, Texte samt Größe, Bilder; Markierungen nur verschoben). */
    private fun applyMove(s: Selection, m: Move): Selection {
        fun fx(x: Float) = m.ax + (x + m.dx - m.ax) * m.k
        fun fy(y: Float) = m.ay + (y + m.dy - m.ay) * m.k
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

    /** Auswahl in der Seite durch [nu] ersetzen (eine Aktion). Elemente werden über ihre Identität gefunden. */
    private fun replaceSelection(s: Selection, nu: Selection?) {
        val pg = doc.page(s.pageId)
        history.touch(doc, s.pageId)
        fun <T> swap(list: MutableList<T>, old: List<T>, new: List<T>?) {
            val ids = old.map { o -> list.indexOfFirst { it === o } }
            if (new == null) { ids.filter { it >= 0 }.sortedDescending().forEach { list.removeAt(it) }; return }
            ids.forEachIndexed { k, i -> if (i >= 0) list[i] = new[k] }
        }
        swap(pg.strokes, s.strokes, nu?.strokes); swap(pg.texts, s.texts, nu?.texts)
        swap(pg.highlights, s.highlights, nu?.highlights); swap(pg.images, s.images, nu?.images)
        if (history.commit(doc)) onChange()
        setSelection(nu)
    }

    private fun commitMove(s: Selection, m: Move) { if (m.dx != 0f || m.dy != 0f || m.k != 1f) replaceSelection(s, applyMove(s, m)) }

    fun deleteSelection() { selection?.let { replaceSelection(it, null) } }

    fun copySelection(cut: Boolean = false) {
        if (edit != null) return
        val s = selection ?: return
        clip = s
        // Texte und markierter PDF-Text auch für andere Programme
        Clip.putNotes((s.texts.filter { it.kind != TextKind.GRAPH }.map { it.y to it.text } + (s.highlights - own(s)).map { it.rects.getOrElse(1) { 0f } to it.text })
            .filter { it.second.isNotBlank() }.sortedBy { it.first }.joinToString("\n") { it.second })
        if (cut) deleteSelection()
    }

    /** Kopierte Notizen einfügen: sie landen auf der aktuellen Seite, leicht versetzt (oder dort, wo es herkam, wenn es eine andere Seite ist) – ist die Stelle nicht zu sehen, mitten im Bild. */
    fun paste() {
        val c = clip ?: return
        val b = c.bounds() ?: return
        val p = currentPage(); val id = pid(p); val e = ext(p)
        val off = if (c.pageId == id) 12f else 0f
        // am rechten oder unteren Rand nach links bzw. oben versetzt: sonst läge die Kopie genau auf dem Original
        var dx = if (b.x + b.width + off > e.right) -off else off; var dy = if (b.y + b.height + off > e.bottom) -off else off
        val x = sx(b.centerX.toFloat() + dx, p); val y = sy(b.centerY.toFloat() + dy, p)
        if (x < 0 || x > width || y < insetTop || y > height || b.centerX + dx > e.right || b.centerY + dy > e.bottom) {
            dx = lx(width / 2f, p) - b.centerX.toFloat(); dy = ly(height / 2f, p) - b.centerY.toFloat()
        }
        val moved = applyMove(c, shift(p, b, dx, dy))
        val pg = doc.page(id)
        history.touch(doc, id)
        pg.strokes.addAll(moved.strokes); pg.texts.addAll(moved.texts); pg.highlights.addAll(moved.highlights); pg.images.addAll(moved.images)
        if (history.commit(doc)) onChange()
        val sel = Selection(id, moved.strokes, moved.texts, moved.highlights, moved.images)
        clip = sel   // samt Seite: nochmal einfügen versetzt auch dort
        tool = PcTool.LASSO
        setSelection(sel)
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

    /** Alles auf der aktuellen Seite auswählen (Strg+A). */
    fun selectAll() {
        val p = currentPage(); val pg = doc.peek(pid(p)) ?: return
        commitText(); tool = PcTool.LASSO
        setSelection(Selection(pid(p), pg.strokes.toList(), pg.texts.toList(), pg.highlights.toList(), pg.images.toList()))
    }

    private fun finishLasso(p: Int, path: Path2D.Float) {
        val pg = doc.peek(pid(p)) ?: return setSelection(null)
        val b = path.bounds2D
        // kleiner Klick statt Schlinge: das oberste Element unter dem Punkt
        val tap = b.width * scale < 4 && b.height * scale < 4
        val px = b.centerX.toFloat(); val py = b.centerY.toFloat()
        fun inside(x: Float, y: Float) = path.contains(x.toDouble(), y.toDouble())
        if (tap) {
            val pad = 5f / scale
            pg.images.lastOrNull { px >= it.x && px <= it.x + it.w && py >= it.y && py <= it.y + it.h }?.let { return setSelection(Selection(pid(p), emptyList(), emptyList(), emptyList(), listOf(it))) }
            val k = textAt(p, px, py, graphs = true)
            if (k >= 0) return listOf(pg.texts[k]).let { setSelection(Selection(pid(p), emptyList(), it, highlightsIn(pg, it), emptyList())) }
            pg.strokes.lastOrNull { s -> (0 until s.n - 1).any { k2 -> s.seg(k2) && Line2D.ptSegDist(s.x(k2).toDouble(), s.y(k2).toDouble(), s.x(k2 + 1).toDouble(), s.y(k2 + 1).toDouble(), px.toDouble(), py.toDouble()) <= pad + s.w(k2) / 2 } }
                ?.let { return setSelection(Selection(pid(p), listOf(it), emptyList(), emptyList(), emptyList())) }
            pg.highlights.lastOrNull { it.contains(px, py, pad) }?.let { return setSelection(Selection(pid(p), emptyList(), emptyList(), listOf(it), emptyList())) }
            return setSelection(null)
        }
        // Strich gewählt, wenn mindestens die Hälfte seiner Punkte in der Schlinge liegt; sonst zählt die Mitte
        val st = pg.strokes.filter { s -> s.n > 0 && (0 until s.n).count { k -> inside(s.x(k), s.y(k)) } * 2 >= s.n }
        val tx = pg.texts.filter { val r = it.bounds(); inside(r.centerX(), r.centerY()) }
        val im = pg.images.filter { inside(it.x + it.w / 2, it.y + it.h / 2) }
        val hl = pg.highlights.filter { h -> h.rects.size >= 4 && inside((h.rects[0] + h.rects[2]) / 2, (h.rects[1] + h.rects[3]) / 2) }
        setSelection(Selection(pid(p), st, tx, (hl + highlightsIn(pg, tx)).distinct(), im))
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
    /** Lasso: 0 = neue Schlinge, 1 = verschieben, 2 = Ecke ziehen (skalieren). */
    private var lassoMode = 0
    private var lassoStart = 0f to 0f
    private fun hitsEdit(e: TextEdit, x: Float, y: Float): Boolean {
        val f = e.frame(); val pad = maxOf(4f, 4f / scale)
        return x >= f.left - pad && x <= f.right + pad && y >= f.top - pad && y <= f.bottom + pad
    }
    private fun eraserR() = 8f / scale

    /** Zeichen der Seite (für Text markieren), auch auf gedrehten Seiten (Rechtecke mitgedreht). */
    private fun loadChars(p: Int) {
        val r = refs[p]
        if (charsPage == r) return
        charsPage = r; chars = if (r.src < 0) emptyList() else null
        if (r.src >= 0) pdf.chars(r.src) { list -> if (charsPage == r) chars = rotateChars(r, list) }
    }
    /** Der erste Klick eines Doppelklicks traf diese Seite (nicht noch die Kachel der Bibliothek). */
    private var clicked = false

    private inner class Mouse : MouseAdapter() {
        private var lastX = 0; private var lastY = 0
        private var panning = false

        override fun mousePressed(e: MouseEvent) {
            onPress?.invoke()
            requestFocusInWindow()
            lastX = e.x; lastY = e.y
            panning = tool == PcTool.HAND || e.button != MouseEvent.BUTTON1
            if (panning || e.clickCount > 1 && !clicked) return
            clicked = true
            val p = pageAt(e.y.toFloat())
            val x = lx(e.x.toFloat(), p); val y = ly(e.y.toFloat(), p)
            // neben der Seite fängt nur das Lasso an: Notizen dort wären nie zu sehen
            if (tool != PcTool.LASSO && (x < -mL(p) || x > pageW(p) || y < -mT(p) || y > sizes[p].second + mB(p))) { commitText(); return }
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
                PcTool.LASSO -> {
                    val s = selection?.takeIf { it.pageId == pid(p) }
                    val b = s?.bounds()
                    val hs = 9f / scale
                    lassoStart = x to y
                    lassoMode = when {
                        b != null && abs(x - (b.x + b.width + 3f)) <= hs && abs(y - (b.y + b.height + 3f)) <= hs -> 2
                        b != null && x >= b.x - 4f && x <= b.x + b.width + 4f && y >= b.y - 4f && y <= b.y + b.height + 4f -> 1
                        else -> { setSelection(null); lassoPath = Path2D.Float().apply { moveTo(x.toDouble(), y.toDouble()) }; 0 }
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
            if (panning) { scrollBy((lastX - e.x).toFloat(), (lastY - e.y).toFloat()); lastX = e.x; lastY = e.y; return }
            val p = livePage; if (p < 0) return
            val x = lx(e.x.toFloat(), p); val y = ly(e.y.toFloat(), p)
            hoverPage = p; hoverX = x; hoverY = y
            when (tool) {
                PcTool.PEN -> live?.let { s -> if (hypot(x - s.x(s.n - 1), y - s.y(s.n - 1)) * scale >= 1.2f) s.add(x, y, pen.widthPt) }
                PcTool.MARKER -> live?.let { s -> if (hypot(x - s.x(s.n - 1), y - s.y(s.n - 1)) * scale >= 1.2f) s.add(x, y, marker.widthPt) }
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
                    // die Zeichen kamen erst nach dem Drücken: trotzdem dort anfangen, wo gedrückt wurde
                    if (hiStart < 0) { hiStart = shapeStart?.let { (a, b) -> startMark(p, a, b) }?.takeIf { it >= 0 } ?: startMark(p, x, y); hiEnd = hiStart }
                    if (hiStart >= 0) {
                        // das Ende darf weit neben dem Text liegen (über die Zeile hinausgezogen)
                        hiEnd = markEnd(typed ?: chars.orEmpty(), hiEnd, nearestChar(x, y, Float.MAX_VALUE), x, y)
                        liveHi = highlightOf(min(hiStart, hiEnd), max(hiStart, hiEnd))
                    }
                }
                PcTool.LASSO -> {
                    val (x0, y0) = lassoStart
                    when (lassoMode) {
                        0 -> lassoPath?.lineTo(x.toDouble(), y.toDouble())
                        1 -> moving = selection?.bounds()?.let { shift(p, it, x - x0, y - y0) }
                        2 -> selection?.bounds()?.let { b ->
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
            if (panning) { panning = false; return }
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
                PcTool.LASSO -> {
                    val lp = lassoPath; val mv = moving; val s = selection
                    lassoPath = null; moving = null; livePage = -1
                    if (lassoMode == 0 && lp != null && p >= 0) { lp.closePath(); finishLasso(p, lp) }
                    else if (s != null && mv != null) commitMove(s, mv)
                    repaint(); return
                }
                else -> {}
            }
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
            if (tool == PcTool.HILITE) loadChars(pageAt(e.y.toFloat()))
            if (tool != PcTool.ERASER) return
            val p = pageAt(e.y.toFloat()); hoverPage = p
            hoverX = lx(e.x.toFloat(), p); hoverY = ly(e.y.toFloat(), p); repaint()
        }

        override fun mouseWheelMoved(e: MouseWheelEvent) {
            val r = e.preciseWheelRotation.toFloat()
            when {
                e.isControlDown -> zoomAt(Math.pow(1.12, -r.toDouble()).toFloat(), e.x.toFloat(), e.y.toFloat())
                e.isShiftDown -> scrollBy(r * 60f, 0f)
                // so weit, wie im System eingestellt (üblich: 3 Zeilen je Raste, oder ganze Bildschirme)
                e.scrollType == MouseWheelEvent.WHEEL_BLOCK_SCROLL -> scrollBy(0f, r * (height - insetTop - insetBottom) * 0.9f)
                else -> scrollBy(0f, r * e.scrollAmount * 20f)
            }
        }
    }

    /** Ganze Striche, Markierungen und Textfelder (samt Markierungen darauf) unter dem Radierer entfernen (wie der Radierer der App ab Werk; Bilder bleiben). */
    private fun eraseAt(p: Int, x: Float, y: Float) {
        val pg = doc.peek(pid(p)) ?: return
        val r = eraserR()
        val hit = pg.strokes.filter { s ->
            if (s.maxX < x - r - s.avgWidth() || s.minX > x + r + s.avgWidth() || s.maxY < y - r - s.avgWidth() || s.minY > y + r + s.avgWidth()) return@filter false
            (0 until s.n).any { k -> s.w(k) > 0f && hypot(s.x(k) - x, s.y(k) - y) <= r + s.w(k) / 2 } ||
                (0 until s.n - 1).any { k -> s.seg(k) && Line2D.ptSegDist(s.x(k).toDouble(), s.y(k).toDouble(), s.x(k + 1).toDouble(), s.y(k + 1).toDouble(), x.toDouble(), y.toDouble()) <= r + s.w(k) / 2 }
        }
        val hl = pg.highlights.filter { it.contains(x, y, r) }
        if (hit.isNotEmpty()) pg.strokes.removeAll(hit.toSet())
        if (hl.isNotEmpty()) pg.highlights.removeAll(hl.toSet())
        pg.texts.filter { val b = it.bounds(); x >= b.left - r && x <= b.right + r && y >= b.top - r && y <= b.bottom + r }.forEach { pg.swapText(it, null) }
    }

    /** Anfang einer Markierung bei (x, y): im getippten Feld dort, sonst im Text der PDF nahe daran; -1 = kein Text. */
    private fun startMark(p: Int, x: Float, y: Float): Int {
        typed = doc.peek(pid(p))?.texts?.lastOrNull { it.bounds().apply { inset(-4f, -4f) }.contains(x, y) }?.charBoxes()?.ifEmpty { null }
        return nearestChar(x, y)
    }

    private fun nearestChar(x: Float, y: Float, reach: Float = 20f): Int {
        val cs = typed ?: chars ?: return -1
        var best = -1; var bd = Float.MAX_VALUE
        for ((k, c) in cs.withIndex()) {
            val dx = max(0f, max(c.x0 - x, x - c.x1)); val dy = max(0f, max(c.y0 - y, y - c.y1))
            val d = dx * dx + dy * dy * 4
            if (d < bd) { bd = d; best = k }
        }
        return if (bd <= reach * reach) best else -1
    }

    /** Zeichen a..b als Markierung: je Zeile ein Rechteck (wie die App); Art und Farbe nach [hiliteKind]. */
    private fun highlightOf(a: Int, b: Int): Highlight? {
        val cs = typed ?: chars ?: return null
        val (lo, hi) = trimWs(cs, a, b)
        val rects = markRects(cs, lo, hi)
        if (rects.isEmpty()) return null
        return Highlight(rects, if (hiliteKind == Highlight.HL_MARK) hilite.color else underline.color, textOf(cs, lo, hi), hiliteKind)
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
        val (sw, sh) = pdf.sizes.getOrElse(r.src) { 595f to 842f }
        return list.map { c ->
            when (r.rot) {
                90 -> CharBox(sh - c.y1, c.x0, sh - c.y0, c.x1, c.ch)
                180 -> CharBox(sw - c.x1, sh - c.y1, sw - c.x0, sh - c.y0, c.ch)
                else -> CharBox(c.y0, sw - c.x1, c.y1, sw - c.x0, c.ch)
            }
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
        if (history.undo(doc) != null) { relayout(); onChange() }
    }
    fun redo() { settle(); clearSelection(); if (history.redo(doc) != null) { relayout(); onChange() } }

    /** Nach einer Seiten-/Rand-Änderung durch [PageOps]: neu aufbauen, melden. */
    internal fun layoutChanged() { clearSelection(); relayout(); onChange() }

    private companion object {
        const val START_W = 1100f
        /** Für alle Dokumente gemeinsam: aus einem Skript kopieren, ins andere einfügen (Bilder liegen ohnehin im selben Ordner). */
        var shared: Selection? = null
    }
}
