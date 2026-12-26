package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.L
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.beans.PropertyChangeListener
import javax.swing.BorderFactory
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.Scrollable
import javax.swing.SwingUtilities
import javax.swing.border.EmptyBorder

/** Links neben dem Dokument (Vorbild Acrobat): seine Seiten als kleine Bilder samt Notizen, oder Inhaltsverzeichnis und Lesezeichen. */
class SideBar : JPanel(BorderLayout()) {
    private var view: PageView? = null
    internal val pages = PageStrip()
    private val contents = Contents()
    /** „Inhalt“ statt „Seiten“; bleibt beim Wechsel des Dokuments. */
    internal var showsContents = false; private set
    private val tabs = Segmented(listOf(L.t("Seiten"), L.t("Inhalt")), 0) { showContents(it == 1) }.apply { isFocusable = false }
    private val cards = JPanel(CardLayout()).apply {
        add(JScrollPane(pages, JScrollPane.VERTICAL_SCROLLBAR_ALWAYS, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER).apply { verticalScrollBar.unitIncrement = 40; quiet(this) }, "false")
        add(contents, "true")
    }
    private val pagesChanged = PropertyChangeListener { pages.rebuild(); contents.fill() }
    private var seen = 0
    private var stale = false

    init {
        // Trennlinie zum Dokument, auch nach einem Wechsel des Designs in der richtigen Farbe
        border = object : EmptyBorder(0, 0, 0, 1) { override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, w: Int, h: Int) { g.color = Theme.LINE; g.fillRect(x + w - 1, y, 1, h) } }
        add(JPanel(FlowLayout(FlowLayout.CENTER, 0, 8)).apply { add(tabs) }, BorderLayout.NORTH); add(cards, BorderLayout.CENTER)
    }

    /** Zu diesem Dokument gehören (null = keins). */
    fun show(v: PageView?) {
        if (v === view) return
        view?.removePropertyChangeListener("pages", pagesChanged)
        view = v; v?.addPropertyChangeListener("pages", pagesChanged)
        pages.show(v); contents.show(v); if (showsContents) contents.load()
    }

    fun showContents(on: Boolean) {
        showsContents = on; tabs.sel = if (on) 1 else 0
        (cards.layout as CardLayout).show(cards, "$on")
        if (on) contents.load()
    }

    /** Ein paar Mal in der Sekunde: zur aktuellen Seite rollen, geänderte Notizen zeigen – die erst, wenn seit dem letzten Mal nichts dazukam (sonst stockte das Schreiben). */
    fun tick() {
        val v = view ?: return
        if (!isVisible) { pages.current = -1; return }
        pages.sync(); contents.sync()
        if (v.changes != seen) { seen = v.changes; stale = true } else if (stale) { stale = false; pages.rebuild() }
    }

    companion object {
        const val W = 200
        /** Ohne Rahmen (null setzte das Design wieder ein) und ohne eigenen Streifen für die Bildlaufleiste. */
        internal fun quiet(p: JScrollPane) { p.border = BorderFactory.createEmptyBorder(); p.verticalScrollBar.putClientProperty("FlatLaf.style", "track: \$Panel.background") }
    }
}

/** Kleine Seitenbilder untereinander, Klick springt hin. Gerechnet und gezeichnet wird nur, was zu sehen ist. */
internal class PageStrip : JComponent(), Scrollable {
    private class Box(val y: Int, val w: Int, val h: Int)
    private var v: PageView? = null
    private var boxes = emptyList<Box>()
    /** Seite mit dem blauen Rahmen; -1 = beim nächsten Mal hinrollen. */
    var current = -1
    private var hover = -1
        set(n) { if (field != n) { field = n; repaint() } }
    /** Originalseiten, die gerade zu sehen sind (liest auch der Hintergrund: was schon wieder vorbei ist, wird nicht mehr gerechnet). */
    @Volatile private var seen = emptySet<Int>()
    private val layers = InkLayers()

    val count get() = boxes.size
    /** Fläche der Seite [i]: Bild und Nummer. */
    fun cell(i: Int) = boxes[i].let { Rectangle(0, it.y - 8, width, it.h + NO + 8) }
    private fun at(p: Point) = boxes.indices.firstOrNull { cell(it).contains(p) }

    init {
        val m = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) { if (e.button == MouseEvent.BUTTON1) at(e.point)?.let { v?.goToPage(it); sync() } }
            override fun mouseMoved(e: MouseEvent) { hover = at(e.point) ?: -1; cursor = Cursor.getPredefinedCursor(if (hover >= 0) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR) }
            override fun mouseExited(e: MouseEvent) { hover = -1 }
        }
        addMouseListener(m); addMouseMotionListener(m)
    }

    fun show(p: PageView?) { v = p; current = -1; layers.clear(); rebuild() }

    /** Größen neu (Seite oder Rand dazu, gedreht) und zeichnen. */
    fun rebuild() {
        var y = 10
        boxes = v?.let { p -> p.refs.indices.map { i ->
            val w = p.mL(i) + p.pageW(i); val h = p.mT(i) + p.sizes[i].second + p.mB(i); val k = minOf(MAX_W / w, MAX_H / h)
            Box(y, Math.round(w * k).coerceAtLeast(6), Math.round(h * k).coerceAtLeast(6)).also { y += it.h + NO + 14 }
        } }.orEmpty()
        preferredSize = Dimension(1, y); revalidate(); repaint()
    }

    /** Zur aktuellen Seite rollen, wenn sie gewechselt hat; ihre Nachbarn schauen noch herein. */
    fun sync() {
        val c = v?.currentPage() ?: return
        if (c == current || c !in boxes.indices || parent.height == 0) return
        current = c; scrollRectToVisible(cell(c).apply { grow(0, 40) }); repaint()
    }

    override fun paintComponent(g0: Graphics) {
        val g = (g0.create() as Graphics2D).smooth()
        g.color = Theme.PANEL; g.fillRect(0, 0, width, height)
        val p = v ?: return; val dev = g.transform.scaleX.toFloat(); val clip = g.clipBounds; val vis = visibleRect
        seen = boxes.indices.filter { cell(it).intersects(vis) }.mapTo(HashSet()) { p.refs[it].src }
        for ((i, b) in boxes.withIndex()) {
            if (clip != null && !cell(i).intersects(clip)) continue
            val r = p.refs[i]; val now = i == current; val x = (width - b.w) / 2
            if (i == hover && !now) { g.color = Theme.TILE; g.fill(RoundRectangle2D.Float(x - 10f, b.y - 7f, b.w + 20f, b.h + NO + 6f, 12f, 12f)) }
            val q = (g.create(x, b.y, b.w, b.h) as Graphics2D).snap(); val k = b.w / (p.mL(i) + p.pageW(i))
            q.scale(k.toDouble(), k.toDouble()); q.translate(p.mL(i).toDouble(), p.mT(i).toDouble())
            p.drawSheet(q, i, if (r.blank) null else p.pdf.thumb(r.src, k * dev, { r.src in seen }) { repaint() })
            p.doc.peek(r.id)?.let { Ink2D.drawPage(q, it, imgDir = p.imgDir, layers = layers) }
            q.dispose()
            val d = if (now) 3f else 0.5f; val arc = if (now) 8f else 0f
            g.color = if (now) Theme.ACCENT else Theme.LINE_STRONG; g.stroke = BasicStroke(if (now) 2.5f else 1f)
            g.draw(RoundRectangle2D.Float(x - d, b.y - d, b.w + 2 * d, b.h + 2 * d, arc, arc))
            g.font = font.deriveFont(if (now) Font.BOLD else Font.PLAIN, 12f); g.color = if (now) Theme.TEXT else Theme.TEXT2
            "${i + 1}".let { g.drawString(it, (width - g.fontMetrics.stringWidth(it)) / 2, b.y + b.h + 19) }
        }
        g.dispose()
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(r: Rectangle, o: Int, d: Int) = 40
    override fun getScrollableBlockIncrement(r: Rectangle, o: Int, d: Int) = (r.height - 60).coerceAtLeast(40)
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = parent.height > preferredSize.height

    private companion object {
        const val MAX_W = 136f
        const val MAX_H = 192f
        /** Platz für die Seitenzahl. */
        const val NO = 26
    }
}

/** Inhaltsverzeichnis der PDF und eigene Lesezeichen; Klick springt hin. Lesezeichen anlegen, umbenennen, entfernen. */
internal class Contents : JPanel(BorderLayout()) {
    private var v: PageView? = null
    private var outline = emptyList<Triple<String, Int, Int>>()
    /** 0 = noch nicht gelesen, 1 = wird gelesen, 2 = da. */
    private var state = 0
    private val model = DefaultListModel<Pair<String, Int>>()
    private val none = hintText(L.t("Kein Inhaltsverzeichnis und keine Lesezeichen"), SideBar.W - 36)
    private val list = object : JList<Pair<String, Int>>(model) {
        // lange Überschriften sind abgeschnitten: ganz im Hinweis
        override fun getToolTipText(e: MouseEvent) = locationToIndex(e.point).takeIf { it >= 0 && getCellBounds(it, it).contains(e.point) }?.let { model.getElementAt(it).first.trim() }
    }

    init {
        list.fixedCellHeight = 30; list.cellRenderer = Row(); javax.swing.ToolTipManager.sharedInstance().registerComponent(list)
        list.addListSelectionListener { jump() }
        // nochmal auf denselben Eintrag: wieder hin; danach gilt die Tastatur wieder der Seite
        list.addMouseListener(object : MouseAdapter() { override fun mouseReleased(e: MouseEvent) { jump(); v?.requestFocusInWindow() } })
        val add = JButton(L.t("Lesezeichen hier")).apply { isFocusable = false; addActionListener { add() } }
        val del = JButton(L.t("Lesezeichen entfernen")).apply {
            isFocusable = false; isEnabled = false
            list.addListSelectionListener { isEnabled = list.selectedValue?.first?.startsWith("★") == true }
            addActionListener { val e = list.selectedValue; if (e != null && e.first.startsWith("★")) v?.let { it.doc.bookmarks.remove(it.pid(e.second)); it.onChange(); fill() } }
        }
        add(JPanel(FlowLayout(FlowLayout.CENTER, 0, 8)).apply { add(none) }, BorderLayout.NORTH)
        add(JScrollPane(list).apply { horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER; SideBar.quiet(this) }, BorderLayout.CENTER)
        add(JPanel(GridLayout(0, 1, 0, 6)).apply { border = BorderFactory.createEmptyBorder(8, 12, 12, 12); add(add); add(del) }, BorderLayout.SOUTH)
    }

    fun show(p: PageView?) { v = p; outline = emptyList(); state = 0; fill() }

    /** Das Inhaltsverzeichnis lesen, nebenher und erst, wenn es jemand sehen will: in großen PDFs dauert es. */
    fun load() {
        val p = v ?: return; if (state != 0) return
        state = 1
        Thread({ val o = p.pdf.outline(); SwingUtilities.invokeLater { if (v === p) { outline = o; state = 2; fill() } } }, "outline").apply { isDaemon = true }.start()
    }

    /** So stehen sie gerade da. */
    private var shown = emptyMap<Int, String>()
    /** Lesezeichen vom Tablet dazugekommen, umbenannt oder weg. */
    fun sync() { if (v?.doc?.bookmarks.orEmpty() != shown) fill() }

    fun fill() {
        shown = v?.doc?.bookmarks.orEmpty().toMap(); model.clear()
        v?.let { p ->
            for ((id, name) in p.doc.bookmarks) p.doc.indexOf(id).takeIf { it >= 0 }?.let { model.addElement("★ $name" to it) }
            outline.forEach { (title, src, depth) -> p.doc.displayOfSrc(src).takeIf { it >= 0 }?.let { model.addElement("  ".repeat(depth) + title to it) } }
        }
        none.parent.isVisible = model.isEmpty && state == 2
    }

    private fun jump() { list.selectedValue?.let { v?.goToPage(it.second) } }

    private fun add() {
        val p = v ?: return; val i = p.currentPage(); val id = p.pid(i)
        val name = JOptionPane.showInputDialog(this, L.t("Name"), p.doc.bookmarks[id] ?: L.t("Seite {0}", i + 1)) ?: return
        if (name.isBlank()) p.doc.bookmarks.remove(id) else p.doc.bookmarks[id] = name.trim()
        p.onChange(); fill()
    }

    /** Titel links, Seitenzahl immer ganz zu sehen rechts. */
    private class Row : DefaultListCellRenderer() {
        private var no = ""
        override fun getListCellRendererComponent(l: JList<*>?, value: Any?, i: Int, sel: Boolean, foc: Boolean): Component {
            val (title, page) = value as Pair<*, *>
            super.getListCellRendererComponent(l, title, i, sel, foc)
            no = "${page as Int + 1}"; border = BorderFactory.createEmptyBorder(0, 12, 0, getFontMetrics(font).stringWidth(no) + 20)
            return this
        }
        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            val fm = g.getFontMetrics(font); g.font = font; g.color = Theme.MUTED; (g as Graphics2D).smooth()
            g.drawString(no, width - 12 - fm.stringWidth(no), (height + fm.ascent - fm.descent) / 2)
        }
    }
}
