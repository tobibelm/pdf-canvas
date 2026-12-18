package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.History
import de.belm.pdfcanvas.ImageItem
import de.belm.pdfcanvas.PageInk
import de.belm.pdfcanvas.PageRef
import de.belm.pdfcanvas.Paper
import de.belm.pdfcanvas.Pattern
import de.belm.pdfcanvas.Shape
import de.belm.pdfcanvas.Shapes
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.TextBox
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.Tool
import de.belm.pdfcanvas.ToolStyle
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
 * [imgDir]: eingefügte Bilder (files/img, wie in der App).
 */
class PageView(val doc: DocState, val pdf: PdfPages, val imgDir: File? = null, private val onChange: () -> Unit) : JComponent() {
    var history = History(); private set

    /** Notizen wurden von außen ersetzt (Abgleich, Fassung): alter Rückgängig-Verlauf passt nicht mehr – sonst holte Strg+Z den alten Stand zurück. */
    fun notesReplaced() { edit = null; onEditChanged?.invoke(null); clearSelection(); history = History(); relayout() }
    var tool = PcTool.PEN
        set(v) {
            if (v != PcTool.TEXT) commitText()
            if (v != PcTool.LASSO) clearSelection()
            field = v
            cursor = Cursor.getPredefinedCursor(when (v) { PcTool.HAND -> Cursor.HAND_CURSOR; PcTool.TEXT -> Cursor.TEXT_CURSOR; PcTool.LASSO -> Cursor.DEFAULT_CURSOR; else -> Cursor.CROSSHAIR_CURSOR })
            repaint()
        }
    var pen = ToolStyle(0xFF0D33BF.toInt(), 0.5f)
    var marker = ToolStyle(0xFFFFE14D.toInt(), 5f)
    var hilite = ToolStyle(0xFFFFE14D.toInt(), 5f)
    /** Unterstreichen/Durchstreichen/Wellenlinie: eigene Farbe (wie die Presets der App: rot). */
    var underline = ToolStyle(0xFFD32F2F.toInt(), 1f)
    /** Art von „Text markieren“: [Highlight.HL_MARK], HL_UNDER, HL_STRIKE, HL_WAVY. */
    var hiliteKind = Highlight.HL_MARK
    /** Formen: Art, Stil, Füllung, gestrichelt. */
    var shape = ToolStyle(0xFF0D33BF.toInt(), 0.5f)
    var shapeKind = Shape.LINE
    var shapeFill = 0
    var shapeDash = false
    /** Abdeckband (Lernen): Farbe und Höhe wie in der App. */
    var tape = ToolStyle(0xFF8AB4E8.toInt(), 6f)
    /** Graph angeklickt (Text-Werkzeug): bearbeiten (Index, Feld). */
    var onGraph: ((Int, TextBox) -> Unit)? = null
    /** Textfelder: Farbe, Größe (pt) und Art (Text, Formel, Code) für neue Felder und das gerade getippte. */
    var textColor = 0xFF1A1A1A.toInt()
        set(v) { field = v; edit?.let { it.color = v; repaint() } }
    var textSize = 12f
        set(v) { field = v; edit?.let { it.size = v; repaint() } }
    var textKind = TextKind.TEXT
        set(v) { field = v; edit?.let { it.kind = v; repaint() } }
    /** Gerade getipptes Textfeld (null = keins). */
    var edit: TextEdit? = null; private set
    /** Meldet, ob gerade getippt wird (die Leiste zeigt dann Art/Größe des Felds). */
    var onEditChanged: ((TextEdit?) -> Unit)? = null
    /** Lasso-Auswahl (null = keine) und Meldung an die Leiste. */
    var selection: Selection? = null; private set
    var onSelectionChanged: ((Selection?) -> Unit)? = null
    /** Nachtmodus: Seiten dunkel (Farben umgekehrt), Notizen bleiben lesbar. */
    var night = false
        set(v) { field = v; Ink2D.night = v; repaint() }
    /** Suchtreffer zum Hervorheben: Seite (Position) → Rechtecke x0,y0,x1,y1 …; [searchFocus] = aktueller Treffer. */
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

    init {
        isOpaque = true
        tool = PcTool.PEN
        relayout()
        val m = Mouse(); addMouseListener(m); addMouseMotionListener(m); addMouseWheelListener(m)
        isFocusable = true
        focusTraversalKeysEnabled = false
        addKeyListener(Keys())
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

    /** Wie DocumentView.relayout mit einer Spalte. */
    fun relayout() {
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
        scale = (width / contentW).coerceIn(0.2f, 8f)
        tx = (width - contentW * scale) / 2
        clamp(); repaint()
    }

    fun zoomAt(f: Float, x: Float, y: Float) {
        val ns = (scale * f).coerceIn(0.2f, 8f)
        tx = x - (x - tx) * ns / scale; ty = y - (y - ty) * ns / scale
        scale = ns; clamp(); repaint()
    }

    fun scrollBy(dx: Float, dy: Float) { tx -= dx; ty -= dy; clamp(); repaint() }

    private fun clamp() {
        val cw = contentW * scale; val ch = contentH * scale
        tx = if (cw <= width) (width - cw) / 2 else tx.coerceIn(width - cw, 0f)
        ty = if (ch <= height) (height - ch) / 2 else ty.coerceIn(height - ch, 0f)
    }

    fun currentPage(): Int = pageAt(height / 2f)
    val pageCount get() = refs.size
    fun goToPage(i: Int) { ty = -(tops[i.coerceIn(0, refs.size - 1)] - mT(i.coerceIn(0, refs.size - 1)) - 10f) * scale; clamp(); repaint() }

    /** Stelle (Seiten-Koordinaten) ins Bild holen, z. B. einen Suchtreffer. */
    fun showSpot(p: Int, y: Float) { ty = height / 3f - (tops[p] + y) * scale; clamp(); repaint() }

    // ---------- Zeichnen ----------

    override fun paintComponent(g0: Graphics) {
        if (!fitted && width > 0) { fitted = true; fitWidth() }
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
                g.drawImage(img, 0, 0, sw.toInt().coerceAtLeast(1), sh.toInt().coerceAtLeast(1), 0, 0, img.width, img.height, null)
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
            g.fill(Rectangle2D.Float(q[0] - 1.5f, q[1] - 1.5f, q[2] - q[0] + 3f, q[3] - q[1] + 3f))
        }
        g.clip = oldClip
        if (tool == PcTool.ERASER && i == hoverPage) {
            g.color = Color(0x80808080.toInt(), true); g.stroke = BasicStroke(1f / scale)
            val rr = eraserR()
            g.draw(Ellipse2D.Float(hoverX - rr, hoverY - rr, 2 * rr, 2 * rr))
        }
        g.transform = old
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
        if (e.kind == TextKind.NOTE) Ink2D.drawText(g, b)
        val sh = e.shown()
        if (e.sb.isNotEmpty()) Ink2D.drawText(g, sh)
        val l = sh.layout().let { if (e.kind == TextKind.NOTE) de.belm.pdfcanvas.TextLayout.Laid(emptyList(), emptyList(), it.width + (sh.x - e.x), it.height, false) else it }
        // Rahmen um das Feld und Schreibmarke
        g.color = Color(0x802F7BE6.toInt(), true); g.stroke = BasicStroke(1f / scale)
        g.draw(Rectangle2D.Float(e.x - 2f, e.y - 2f, maxOf(l.width, e.size) + 4f, maxOf(l.height, e.size * 1.25f) + 4f))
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
            TextEdit(id, k, t.x, t.y, t, t.kind, t.size, t.color).also { it.caret = it.indexAt(x - t.x, y - t.y) }
        } else TextEdit(id, -1, x, y - textSize * 0.9f, null, textKind, textSize, textColor)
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
        edit = e; onEditChanged?.invoke(e); requestFocusInWindow(); repaint()
    }

    /** Getipptes Feld in die Seite setzen (leer = Feld entfernen). Eine Aktion für „Rückgängig“. */
    fun commitText() {
        val e = edit ?: return
        edit = null
        onEditChanged?.invoke(null)
        val pg = doc.page(e.pageId)
        val text = e.sb.toString()
        val nu = e.box()
        val old = e.base
        if (old != null && e.index in pg.texts.indices && pg.texts[e.index] === old) {
            if (text.isBlank()) { history.touch(doc, e.pageId); pg.texts.removeAt(e.index) }
            else if (!sameBox(old, nu)) { history.touch(doc, e.pageId); pg.texts[e.index] = nu }
        } else if (text.isNotBlank()) { history.touch(doc, e.pageId); pg.texts.add(nu) }
        if (history.commit(doc)) onChange()
        repaint()
    }

    private fun sameBox(a: TextBox, b: TextBox) = a.text == b.text && a.x == b.x && a.y == b.y && a.size == b.size && a.color == b.color &&
        a.kind == b.kind && a.spans.contentEquals(b.spans)

    /** Text an der Schreibmarke einfügen (z. B. Ergebnis aus dem Rechner); ohne offenes Feld ein neues mitten im Bild. */
    fun insertText(s: String, kind: TextKind = textKind) {
        val e = edit
        if (e != null) { e.insert(s); repaint(); return }
        val p = currentPage()
        val x = lx(width * 0.3f, p).coerceIn(0f, max(0f, sizes[p].first - 20f))
        val y = ly(height * 0.5f, p).coerceIn(0f, max(0f, sizes[p].second - 20f))
        val id = pid(p)
        history.touch(doc, id)
        doc.page(id).texts.add(TextBox(x, y, textSize, textColor, s, kind))
        if (history.commit(doc)) onChange()
        repaint()
    }

    /** Bild aus einer Datei einfügen: in den Bilder-Ordner kopieren (Name wie in der App), mitten auf die sichtbare Seite. */
    fun insertImage(src: File): Boolean {
        val dir = imgDir ?: return false
        val img = javax.imageio.ImageIO.read(src) ?: return false
        val png = src.extension.lowercase() == "png"
        val name = java.util.UUID.randomUUID().toString().take(12) + if (png) ".png" else ".jpg"
        val out = File(dir, "$name.part")
        if (png || src.extension.lowercase() in setOf("jpg", "jpeg")) src.copyTo(out, overwrite = true)
        else {
            // anderes Format (bmp, gif …): als JPEG ablegen (die App kennt nur PNG/JPEG)
            val rgb = java.awt.image.BufferedImage(img.width, img.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
            rgb.createGraphics().apply { color = Color.WHITE; fillRect(0, 0, img.width, img.height); drawImage(img, 0, 0, null); dispose() }
            javax.imageio.ImageIO.write(rgb, "jpg", out)
        }
        if (!out.renameTo(File(dir, name))) { out.delete(); return false }
        val p = currentPage()
        val pw = sizes[p].first; val ph = sizes[p].second
        val k = min(pw * 0.6f / img.width, ph * 0.5f / img.height)
        val w = img.width * k; val h = img.height * k
        val cy = ly(height / 2f, p).coerceIn(0f, max(0f, ph - h))
        val id = pid(p)
        history.touch(doc, id)
        val im = ImageItem(name, (pw - w) / 2, cy.coerceAtMost(ph - h).coerceAtLeast(0f), w, h)
        doc.page(id).images.add(im)
        if (history.commit(doc)) onChange()
        tool = PcTool.LASSO
        setSelection(Selection(id, emptyList(), emptyList(), emptyList(), listOf(im)))
        return true
    }

    private inner class Keys : KeyAdapter() {
        override fun keyPressed(ev: KeyEvent) {
            val e = edit
            if (e == null) {
                // Auswahl: Entf löscht, Esc hebt auf, Pfeile schieben
                val s = selection ?: return
                when (ev.keyCode) {
                    KeyEvent.VK_DELETE, KeyEvent.VK_BACK_SPACE -> { deleteSelection(); ev.consume() }
                    KeyEvent.VK_ESCAPE -> { clearSelection(); ev.consume() }
                    KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN -> {
                        val st = (if (ev.isShiftDown) 10f else 1f)
                        val dx = when (ev.keyCode) { KeyEvent.VK_LEFT -> -st; KeyEvent.VK_RIGHT -> st; else -> 0f }
                        val dy = when (ev.keyCode) { KeyEvent.VK_UP -> -st; KeyEvent.VK_DOWN -> st; else -> 0f }
                        commitMove(s, Move(dx, dy, 1f, 0f, 0f)); ev.consume()
                    }
                }
                return
            }
            // Strg/Alt-Kürzel (Speichern, Rückgängig …) gehen an das Fenster – außer den Textkürzeln hier
            if (ev.isControlDown || ev.isAltDown || ev.isMetaDown) {
                when (ev.keyCode) {
                    KeyEvent.VK_ENTER -> { commitText(); ev.consume() }
                    KeyEvent.VK_Z, KeyEvent.VK_Y, KeyEvent.VK_S, KeyEvent.VK_O -> commitText()
                }
                return
            }
            when (ev.keyCode) {
                KeyEvent.VK_ESCAPE -> commitText()
                KeyEvent.VK_BACK_SPACE -> e.backspace()
                KeyEvent.VK_DELETE -> e.del()
                KeyEvent.VK_LEFT -> e.caret = (e.caret - 1).coerceAtLeast(0)
                KeyEvent.VK_RIGHT -> e.caret = (e.caret + 1).coerceAtMost(e.sb.length)
                KeyEvent.VK_HOME -> e.caret = e.lineStart()
                KeyEvent.VK_END -> e.caret = e.lineEnd()
                KeyEvent.VK_UP, KeyEvent.VK_DOWN -> {
                    val (cx, cy, cs) = e.caretAt(e.caret)
                    e.caret = e.indexAt(cx, cy - cs * 0.35f + (if (ev.keyCode == KeyEvent.VK_UP) -1 else 1) * cs * 1.25f)
                }
                KeyEvent.VK_ENTER -> e.insert("\n")
                KeyEvent.VK_TAB -> e.insert(if (e.kind == TextKind.TABLE) "\t" else "    ")
            }
            // Buchstaben-Kürzel der Leiste (P, M, E …) dürfen beim Tippen nicht greifen
            ev.consume()
            repaint()
        }

        override fun keyTyped(ev: KeyEvent) {
            val e = edit ?: return
            val c = ev.keyChar
            if (ev.isControlDown && !ev.isAltDown) return
            if (c == KeyEvent.CHAR_UNDEFINED || c < ' ' || c == '\u007F') return
            e.insert(c.toString()); ev.consume(); repaint()
        }
    }

    /** Rendergröße in Stufen (sonst bei jedem Zoom-Schritt neu rendern). */
    private fun quant(px: Float): Float { var s = 0.5f; while (s < px) s *= 1.25f; return s }

    private fun drawPaper(g: Graphics2D, r: Rectangle2D.Float, p0: Paper) {
        // Nachtmodus: Papier dunkel, Linien gedämpft
        val p = if (night) p0.copy(bgColor = 0xFF202124.toInt(), lineColor = 0xFF3C4048.toInt()) else p0
        g.color = Ink2D.color(p.bgColor); g.fill(r)
        val sp = p.spacingPt; if (sp <= 0.5f || p.pattern == Pattern.PLAIN) return
        g.color = Ink2D.color(p.lineColor); g.stroke = BasicStroke(0.4f)
        val x0 = r.x; val y0 = r.y; val x1 = r.x + r.width; val y1 = r.y + r.height
        when (p.pattern) {
            Pattern.DOTS -> { var y = y0 + sp; while (y < y1) { var x = x0 + sp; while (x < x1) { g.fill(Ellipse2D.Float(x - 0.5f, y - 0.5f, 1f, 1f)); x += sp }; y += sp } }
            Pattern.MM -> {
                // Millimeterpapier: 1 mm fein, 5 mm mittel, 10 mm kräftig (wie die App)
                val mm = de.belm.pdfcanvas.MM
                for ((step, a) in listOf(mm to 0.35f, 5 * mm to 0.65f, 10 * mm to 1f)) {
                    val base = p.lineColor
                    g.color = Ink2D.color((base and 0xFFFFFF) or (((base ushr 24) * a).toInt() shl 24))
                    var y = y0 + step; while (y < y1) { g.draw(Line2D.Float(x0, y, x1, y)); y += step }
                    var x = x0 + step; while (x < x1) { g.draw(Line2D.Float(x, y0, x, y1)); x += step }
                }
            }
            else -> {
                var y = y0 + sp; while (y < y1) { g.draw(Line2D.Float(x0, y, x1, y)); y += sp }
                if (p.pattern != Pattern.LINES) { var x = x0 + sp; while (x < x1) { g.draw(Line2D.Float(x, y0, x, y1)); x += sp } }
            }
        }
    }

    // ---------- Lasso ----------

    /** Verschieben/Skalieren der Auswahl: erst verschieben um (dx, dy), dann um (ax, ay) mit Faktor [k] skalieren. */
    data class Move(val dx: Float, val dy: Float, val k: Float, val ax: Float, val ay: Float)
    private var moving: Move? = null
    private var lassoPath: Path2D.Float? = null
    /** Zwischenablage der App (Kopieren/Ausschneiden/Einfügen von Notizen). */
    private var clip: Selection? = null

    private fun setSelection(s: Selection?) { selection = s?.takeIf { !it.isEmpty }; onSelectionChanged?.invoke(selection); repaint() }
    fun clearSelection() { if (selection != null || lassoPath != null) { lassoPath = null; moving = null; setSelection(null) } }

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
        val s = selection ?: return
        clip = s
        if (cut) deleteSelection()
    }

    /** Eingefügtes landet auf der aktuellen Seite, leicht versetzt (oder dort, wo es herkam, wenn es eine andere Seite ist). */
    fun paste() {
        val c = clip ?: return
        val p = currentPage(); val id = pid(p)
        val off = if (c.pageId == id) 12f else 0f
        val moved = applyMove(c, Move(off, off, 1f, 0f, 0f))
        val pg = doc.page(id)
        history.touch(doc, id)
        pg.strokes.addAll(moved.strokes); pg.texts.addAll(moved.texts); pg.highlights.addAll(moved.highlights); pg.images.addAll(moved.images)
        if (history.commit(doc)) onChange()
        clip = moved
        tool = PcTool.LASSO
        setSelection(Selection(id, moved.strokes, moved.texts, moved.highlights, moved.images))
    }

    /** Auswahl umfärben: Striche (Marker behalten ihre Deckkraft), Texte, Markierungen. */
    fun recolorSelection(argb: Int) {
        val s = selection ?: return
        val nu = Selection(s.pageId,
            s.strokes.map { o -> Stroke(o.tool, if (o.tool == Tool.MARKER) argb else (argb and 0xFFFFFF) or (o.color and 0xFF000000.toInt()), o.pts.copyOf(3 * o.n), o.n, o.shape, o.fill, o.dash) },
            s.texts.map { it.with(color = argb) }, s.highlights.map { Highlight(it.rects, argb, it.text, it.kind) }, s.images)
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
            if (k >= 0) return setSelection(Selection(pid(p), emptyList(), listOf(pg.texts[k]), emptyList(), emptyList()))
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
        setSelection(Selection(pid(p), st, tx, hl, im))
    }

    // ---------- Eingabe ----------

    private var live: Stroke? = null
    private var liveHi: Highlight? = null
    internal var livePage = -1
    private var hoverPage = -1
    private var hoverX = 0f
    private var hoverY = 0f
    private var chars: List<Pair<Char, Rectangle2D.Float>>? = null
    private var charsPage = -1
    private var hiStart = -1
    /** Text-Werkzeug: gedrücktes Feld (Index, Startpunkt) und bisherige Verschiebung. */
    private var dragText: Triple<Int, Float, Float>? = null
    private var moveTo: Pair<Float, Float>? = null
    private var shapeStart: Pair<Float, Float>? = null
    /** Lasso: 0 = neue Schlinge, 1 = verschieben, 2 = Ecke ziehen (skalieren). */
    private var lassoMode = 0
    private var lassoStart = 0f to 0f
    private fun hitsEdit(e: TextEdit, x: Float, y: Float): Boolean {
        val l = e.box().layout()
        return x >= e.x - 4f && x <= e.x + maxOf(l.width, e.size) + 4f && y >= e.y - 4f && y <= e.y + maxOf(l.height, e.size * 1.25f) + 4f
    }
    private fun eraserR() = 8f / scale

    /** Zeichen der Seite (für Text markieren), auch auf gedrehten Seiten (Rechtecke mitgedreht). */
    private fun loadChars(p: Int) {
        if (charsPage == p && chars != null) return
        chars = null; charsPage = p
        val r = refs[p]
        if (r.src < 0) return
        pdf.chars(r.src) { list -> if (charsPage == p) chars = rotateChars(r, list) }
    }

    private inner class Mouse : MouseAdapter() {
        private var lastX = 0; private var lastY = 0
        private var panning = false

        override fun mousePressed(e: MouseEvent) {
            requestFocusInWindow()
            lastX = e.x; lastY = e.y
            panning = tool == PcTool.HAND || e.button == MouseEvent.BUTTON2 || e.button == MouseEvent.BUTTON3
            if (panning) return
            val p = pageAt(e.y.toFloat()); livePage = p
            val x = lx(e.x.toFloat(), p); val y = ly(e.y.toFloat(), p)
            // Lernen: Strg+Klick deckt ein Abdeckband oder eine verdeckte Markierung auf bzw. zu
            if (e.isControlDown && toggleLearnAt(p, x, y)) { livePage = -1; return }
            when (tool) {
                PcTool.TAPE -> { shapeStart = x to y; live = Stroke(Tool.TAPE, tape.color).also { it.add(x, y, tape.widthPt) } }
                PcTool.PEN -> live = Stroke(Tool.PEN, pen.inkColor).also { it.add(x, y, pen.widthPt) }
                PcTool.MARKER -> live = Stroke(Tool.MARKER, marker.color).also { it.add(x, y, marker.widthPt) }
                PcTool.SHAPE -> { shapeStart = x to y; live = Stroke(Tool.PEN, shape.inkColor, shapeKind, if (shapeKind.closed) shapeFill else 0, shapeDash) }
                PcTool.ERASER -> { history.touch(doc, pid(p)); eraseAt(p, x, y) }
                PcTool.HILITE -> { loadChars(p); hiStart = nearestChar(x, y) }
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
                    // ins getippte Feld geklickt: nur die Schreibmarke setzen
                    if (ed != null && ed.pageId == pid(p) && (k == ed.index && k >= 0 || ed.index < 0 && hitsEdit(ed, x, y))) { ed.caret = ed.indexAt(x - ed.x, y - ed.y); dragText = null }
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
                    if (hiStart < 0) hiStart = nearestChar(x, y)
                    val end = nearestChar(x, y)
                    liveHi = if (hiStart >= 0 && end >= 0) highlightOf(min(hiStart, end), max(hiStart, end)) else null
                }
                PcTool.LASSO -> {
                    val (x0, y0) = lassoStart
                    when (lassoMode) {
                        0 -> lassoPath?.lineTo(x.toDouble(), y.toDouble())
                        1 -> moving = Move(x - x0, y - y0, 1f, 0f, 0f)
                        2 -> selection?.bounds()?.let { b ->
                            val k = max(0.1f, max((x - b.x) / max(1f, b.width + 3f), (y - b.y) / max(1f, b.height + 3f)))
                            moving = Move(0f, 0f, k, b.x, b.y)
                        }
                    }
                }
                PcTool.TEXT -> dragText?.let { (_, x0, y0) -> moveTo = x - x0 to y - y0 }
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
                            val id = pid(p); val pg = doc.page(id)
                            history.touch(doc, id); pg.texts[k] = pg.texts[k].translated(mv.first, mv.second)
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
                if (history.commit(doc)) onChange()
            }
            live = null; liveHi = null; livePage = -1; hiStart = -1; shapeStart = null
            repaint()
        }

        override fun mouseMoved(e: MouseEvent) {
            if (tool != PcTool.ERASER) return
            val p = pageAt(e.y.toFloat()); hoverPage = p
            hoverX = lx(e.x.toFloat(), p); hoverY = ly(e.y.toFloat(), p); repaint()
        }

        override fun mouseWheelMoved(e: MouseWheelEvent) {
            val r = e.preciseWheelRotation.toFloat()
            when {
                e.isControlDown -> zoomAt(Math.pow(1.12, -r.toDouble()).toFloat(), e.x.toFloat(), e.y.toFloat())
                e.isShiftDown -> scrollBy(r * 60f, 0f)
                else -> scrollBy(0f, r * 60f)
            }
        }
    }

    /** Ganze Striche, Markierungen, Texte und Bilder unter dem Radierer entfernen (Radierer der App, Modus „ganze Striche“). */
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
    }

    private fun nearestChar(x: Float, y: Float): Int {
        val cs = chars ?: return -1
        var best = -1; var bd = Float.MAX_VALUE
        for ((k, c) in cs.withIndex()) {
            val r = c.second; if (r.width <= 0f) continue
            val dx = max(0f, max(r.x - x, x - (r.x + r.width))); val dy = max(0f, max(r.y - y, y - (r.y + r.height)))
            val d = dx * dx + dy * dy * 4
            if (d < bd) { bd = d; best = k }
        }
        return if (bd <= 400f) best else -1
    }

    /** Zeichen a..b als Markierung: je Zeile ein Rechteck (wie die App); Art und Farbe nach [hiliteKind]. */
    private fun highlightOf(a: Int, b: Int): Highlight? {
        val cs = chars ?: return null
        val rects = ArrayList<Float>(); val sb = StringBuilder()
        var cur: Rectangle2D.Float? = null
        for (k in a..b) {
            val (c, r) = cs[k]
            if (r.width <= 0f) { sb.append(' '); continue }
            sb.append(c)
            val cr = cur
            if (cr != null && abs((r.y + r.height / 2) - (cr.y + cr.height / 2)) < cr.height * 0.5f && r.x >= cr.x - 1f) {
                cur = Rectangle2D.Float().also { Rectangle2D.union(cr, r, it) }
            } else {
                cr?.let { rects.addAll(listOf(it.x, it.y, it.x + it.width, it.y + it.height)) }
                cur = Rectangle2D.Float(r.x, r.y, r.width, r.height)
            }
        }
        cur?.let { rects.addAll(listOf(it.x, it.y, it.x + it.width, it.y + it.height)) }
        if (rects.isEmpty()) return null
        val color = if (hiliteKind == Highlight.HL_MARK) hilite.color else underline.color
        return Highlight(rects.toFloatArray(), color, sb.toString().replace(Regex("\\s+"), " ").trim(), hiliteKind)
    }

    /** Volltext einer Seite (für die Suche), Zeichen mit Rechtecken in Anzeige-Lage. */
    fun pageChars(p: Int, done: (List<Pair<Char, Rectangle2D.Float>>) -> Unit) {
        val r = refs.getOrNull(p) ?: return done(emptyList())
        if (r.src < 0) return done(emptyList())
        pdf.chars(r.src) { list -> done(rotateChars(r, list)) }
    }

    /** Zeichen-Rechtecke der Originalseite in die Lage einer in der App gedrehten Seite bringen (PageRef.rot). */
    private fun rotateChars(r: PageRef, list: List<Pair<Char, Rectangle2D.Float>>): List<Pair<Char, Rectangle2D.Float>> {
        if (r.rot == 0) return list
        val (sw, sh) = pdf.sizes.getOrElse(r.src) { 595f to 842f }
        return list.map { (c, q) ->
            if (q.width <= 0f) c to q else c to when (r.rot) {
                90 -> Rectangle2D.Float(sh - (q.y + q.height), q.x, q.height, q.width)
                180 -> Rectangle2D.Float(sw - (q.x + q.width), sh - (q.y + q.height), q.width, q.height)
                else -> Rectangle2D.Float(q.y, sw - (q.x + q.width), q.height, q.width)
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

    fun undo() { commitText(); clearSelection(); if (history.undo(doc) != null) { relayout(); onChange() } }
    fun redo() { commitText(); clearSelection(); if (history.redo(doc) != null) { relayout(); onChange() } }

    /** Nach einer Seiten-/Rand-Änderung durch [PageOps]: neu aufbauen, melden. */
    internal fun layoutChanged() { clearSelection(); relayout(); onChange() }
}
