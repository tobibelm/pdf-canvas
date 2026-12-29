package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Shape
import de.belm.pdfcanvas.Shapes
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.Tool
import de.belm.pdfcanvas.ToolConfig
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.LayoutManager
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.RoundRectangle2D
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JLayeredPane
import javax.swing.JPanel
import javax.swing.JSlider
import javax.swing.JToggleButton

/** Ursprung auf ganze Bildpunkte: dazwischen (bei 125 % Anzeige fast immer) verwischte ein Seitenbild. */
fun Graphics2D.snap() = apply { val t = transform; transform = java.awt.geom.AffineTransform(t.scaleX, t.shearY, t.shearX, t.scaleY, Math.round(t.translateX).toDouble(), Math.round(t.translateY).toDouble()) }

/** Kantenglättung und die Schriftglättung des Systems (ClearType) – fest auf Graustufen wirkte Schrift unter Windows fett. */
fun Graphics2D.smooth() = apply {
    (java.awt.Toolkit.getDefaultToolkit().getDesktopProperty("awt.font.desktophints") as? Map<*, *>)?.let { addRenderingHints(it) }
        ?: setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
}

/** Schwebende, runde Fläche mit weichem Schatten (Einstellungen – wie die Panels der App). */
open class Floating(lm: LayoutManager, private val arc: Float = 22f, padV: Int = 2, padH: Int = 8) : JPanel(lm) {
    init {
        isOpaque = false
        border = BorderFactory.createEmptyBorder(S + padV, S + padH, S + padV, S + padH)
        cursor = Cursor.getDefaultCursor()
        // ohne eigenen Zuhörer gäbe Swing Klicks auf freie Stellen an die Seite darunter weiter (dort entstünde ein Strich)
        addMouseListener(object : MouseAdapter() {})
    }
    override fun paintComponent(g0: Graphics) {
        val g = (g0.create() as Graphics2D).smooth()
        val w = width - 2f * S; val h = height - 2f * S
        for (i in S downTo 1) { g.color = Color(0, 0, 0, if (Theme.dark) 14 else 5); g.fill(RoundRectangle2D.Float(S - i.toFloat(), S - i + 1.5f, w + 2 * i, h + 2 * i - 1.5f, arc + 2 * i, arc + 2 * i)) }
        val r = RoundRectangle2D.Float(S + 0.5f, S + 0.5f, w - 1f, h - 1f, arc, arc)
        g.color = Theme.PANEL; g.fill(r); g.color = Theme.LINE; g.draw(r)
        g.dispose()
    }
    companion object { /** Platz für den Schatten rundum. */ const val S = 6 }
}

/** Werkzeug-Knopf: gewählt = helle Fläche mit feinem Rand. */
class ToolButton(icon: javax.swing.Icon) : JToggleButton(icon) {
    init { isContentAreaFilled = false; isBorderPainted = false; isFocusPainted = false; isRolloverEnabled = true }
    override fun paintComponent(g0: Graphics) {
        val g = (g0.create() as Graphics2D).smooth()
        val r = RoundRectangle2D.Float(1.5f, 1.5f, width - 3f, height - 3f, 14f, 14f)
        if (isSelected) { g.color = Theme.RAISED; g.fill(r); g.color = Theme.LINE_STRONG; g.draw(r) }
        else if (model.isRollover) { g.color = Theme.TILE; g.fill(r) }
        g.dispose()
        super.paintComponent(g0)
    }
}

/** Farbkreis; [spectrum] = Regenbogen-Ring für eine eigene Farbe (die sitzt dann als Punkt in der Mitte). */
class Swatch(private val argb: Int?, private val on: Boolean, private val d: Int, spectrum: Boolean = false, pick: () -> Unit) : JPanel(null) {
    private var hover = false
    private val ring = spectrum
    init {
        isOpaque = false
        preferredSize = Dimension(d + 8, d + 8)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        val name = if (spectrum) L.t("Eigene Farbe") else L.t("Farbe") + " #%06X".format((argb ?: 0) and 0xFFFFFF)
        toolTipText = name; getAccessibleContext().accessibleName = name
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) { hover = true; repaint() }
            override fun mouseExited(e: MouseEvent) { hover = false; repaint() }
            override fun mousePressed(e: MouseEvent) { if (isEnabled && e.button == MouseEvent.BUTTON1) pick() }
        })
    }
    override fun paintComponent(g0: Graphics) {
        val g = (g0.create() as Graphics2D).smooth()
        if (!isEnabled) g.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.35f)
        val cx = width / 2f; val cy = height / 2f; val r = d / 2f
        fun disc(rr: Float) = Ellipse2D.Float(cx - rr, cy - rr, 2 * rr, 2 * rr)
        if (ring) {
            val sw = d * 0.17f; val a = java.awt.geom.Arc2D.Float(cx - r + sw / 2, cy - r + sw / 2, d - sw, d - sw, 0f, 7f, java.awt.geom.Arc2D.OPEN)
            g.stroke = BasicStroke(sw, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND)
            for (k in 0 until 60) { g.color = Color.getHSBColor(k / 60f, 0.8f, 0.95f); a.start = k * 6f; g.draw(a) }
            argb?.let { g.color = Color(it); g.fill(disc(r - sw - 2f)) }
        } else {
            g.color = Color(argb ?: 0); g.fill(disc(r))
            g.color = if (Theme.lost(Color(argb ?: 0))) Theme.MUTED else Theme.LINE_STRONG; g.stroke = BasicStroke(1f); g.draw(disc(r - 0.5f))
        }
        // gewählt: Ring mit etwas Luft, damit man ihn bei jeder Farbe sieht
        if (on || hover) { g.color = if (on) Theme.TEXT else Theme.LINE_STRONG; g.stroke = BasicStroke(2f); g.draw(disc(r + 2.5f)) }
        g.dispose()
    }
}

/** Schalter wie in der App (Kugel auf Schiene). */
class Switch(private var on: Boolean, name: String, private val set: (Boolean) -> Unit) : JPanel(null) {
    init {
        isOpaque = false; preferredSize = Dimension(42, 26); cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        getAccessibleContext().accessibleName = name
        addMouseListener(object : MouseAdapter() { override fun mousePressed(e: MouseEvent) { if (e.button == MouseEvent.BUTTON1) { on = !on; repaint(); set(on) } } })
    }
    override fun paintComponent(g0: Graphics) {
        val g = (g0.create() as Graphics2D).smooth()
        g.color = if (on) blend(Theme.ACCENT, Theme.PANEL, 0.45f) else Theme.LINE_STRONG
        g.fill(RoundRectangle2D.Float(3f, 6f, 36f, 14f, 14f, 14f))
        g.color = if (on) Theme.TEXT else Theme.MUTED
        g.fill(Ellipse2D.Float(if (on) 20f else 2f, 3f, 20f, 20f))
        g.dispose()
    }
}

/** Feine senkrechte Linie zwischen Gruppen. */
class Divider(h: Int = 26) : JPanel(null) {
    init { isOpaque = false; preferredSize = Dimension(17, h); maximumSize = Dimension(17, Int.MAX_VALUE); alignmentY = 0f }
    override fun paintComponent(g: Graphics) { if ((parent?.x ?: 1) + x < 30) return /* Zeilenanfang nach Umbruch: nichts zu trennen */; g.color = Theme.LINE; g.fillRect(width / 2, 0, 1, height) }
}

/** Kleines Feld in der Leiste („0,50 mm“): zeigt die Einstellung und öffnet das Panel. */
class Chip(text: String, run: () -> Unit) : javax.swing.JButton(text) {
    private val sliders = LineIcon.sliders(16).apply { fg = { Theme.TEXT2 } }
    init {
        isContentAreaFilled = false; isBorderPainted = false; isFocusPainted = false; isFocusable = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addActionListener { run() }
    }
    override fun getPreferredSize() = Dimension((getFontMetrics(font).stringWidth(text) + 44).coerceAtMost(MAX_W), 32)
    override fun paintComponent(g0: Graphics) {
        val g = (g0.create() as Graphics2D).smooth()
        g.color = if (model.isRollover) Theme.RAISED else Theme.TILE
        g.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), 14f, 14f))
        g.font = font; val fm = g.fontMetrics
        g.color = Theme.TEXT; g.drawString(Tile.ellipsizeMiddle(text, fm, width - 42), 32, (height + fm.ascent - fm.descent) / 2)
        sliders.paintIcon(this, g, 10, (height - 16) / 2)
        g.dispose()
    }
    private companion object { /** Mit Trennlinie und vier Farben höchstens so breit wie [DockBar.OPT_W]. */ const val MAX_W = 178 }
}

/**
 * Leiste fest oben über die ganze Breite (Vorbild Acrobat): links Datei und Suche, in der Mitte die Werkzeuge mit ihren Einstellungen,
 * rechts Seite und Zoom. Wird es schmaler, stehen die Werkzeuge in einer zweiten Zeile, zuletzt ihre Einstellungen in einer dritten.
 * Freigehalten ist immer der Platz für die breitesten Einstellungen ([OPT_W]) – sonst sprängen die Werkzeuge unter der Maus weg.
 */
class DockBar(private val left: JComponent, private val tools: JComponent, internal val options: JComponent, private val right: JComponent) : JPanel(null) {
    init { listOf(left, tools, options, right).forEach { it.isOpaque = false; add(it) } }
    /** Anordnung für die Breite [w]; gibt die Höhe zurück. */
    private fun place(w: Int, set: Boolean): Int {
        val (l, t, r) = listOf(left, tools, right).map { it.preferredSize.width }
        val one = l + t + OPT_W + r + 2 * PAD <= w
        val third = t + OPT_W + 2 * PAD > w
        val tx = if (one) minOf((w - t) / 2, w - PAD - r - OPT_W - t) else PAD
        val ty = if (one) PAD else PAD + ROW
        val oy = if (third) ty + ROW else ty
        if (set) {
            fun put(c: JComponent, x: Int, y: Int) { val d = c.preferredSize; c.setBounds(x, y + (ROW - d.height) / 2, d.width, d.height) }
            put(left, PAD, PAD); put(right, w - PAD - r, PAD); put(tools, tx, ty); put(options, if (third) PAD else tx + t, oy)
        }
        return oy + ROW + PAD + 1
    }
    override fun getPreferredSize() = (parent?.width ?: width).let { Dimension(it, place(it, false)) }
    override fun doLayout() { place(width, true) }
    override fun paintComponent(g: Graphics) {
        g.color = Theme.PANEL; g.fillRect(0, 0, width, height); g.color = Theme.LINE; g.fillRect(0, height - 1, width, 1)
    }
    companion object { private const val PAD = 4; private const val ROW = 44; const val OPT_W = 322 }
}

/** Auswahl der Form mit derselben Geometrie wie auf der Seite. */
class ShapeButton(private val kind: Shape, private val on: Boolean, private val argb: () -> Int, pick: () -> Unit) : JPanel(null) {
    private var hover = false
    init {
        isOpaque = false; preferredSize = Dimension(44, 40); cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        toolTipText = L.t(kind.label); getAccessibleContext().accessibleName = L.t(kind.label)
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) { hover = true; repaint() }
            override fun mouseExited(e: MouseEvent) { hover = false; repaint() }
            override fun mousePressed(e: MouseEvent) { if (e.button == MouseEvent.BUTTON1) pick() }
        })
    }
    override fun paintComponent(g0: Graphics) {
        val g = (g0.create() as Graphics2D).smooth()
        val r = RoundRectangle2D.Float(1.5f, 1.5f, width - 3f, height - 3f, 12f, 12f)
        if (on) { g.color = Theme.RAISED; g.fill(r); g.color = Theme.LINE_STRONG; g.draw(r) } else if (hover) { g.color = Theme.TILE; g.fill(r) }
        val w = width.toFloat(); val h = height.toFloat(); val lw = 1.7f
        g.color = Color(argb()).takeIf { on && !Theme.lost(it) } ?: Theme.TEXT; g.stroke = BasicStroke(lw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        if (kind == Shape.AXES || kind == Shape.AXES4) {
            // Achsen ohne Teilstriche (die echten wären hier ein Klumpen), wie ShapeIcon der App
            val p = 11f; val a = 4f; val mid = kind == Shape.AXES4
            val ox = if (mid) w / 2 else p + 2; val oy = if (mid) h / 2 else h - p
            g.draw(Line2D.Float(if (mid) p else ox, oy, w - p, oy)); g.draw(Line2D.Float(ox, if (mid) h - p + 2 else oy, ox, p - 2))
            g.draw(Line2D.Float(w - p - a, oy - a * .7f, w - p, oy)); g.draw(Line2D.Float(w - p - a, oy + a * .7f, w - p, oy))
            g.draw(Line2D.Float(ox - a * .7f, p - 2 + a, ox, p - 2)); g.draw(Line2D.Float(ox + a * .7f, p - 2 + a, ox, p - 2))
        } else {
            val s = Stroke(Tool.PEN, 0); val px = 11f; val py = 10f
            when {
                kind == Shape.NODE -> Shapes.build(s, kind, w / 2, h / 2, w / 2, h / 2, lw * 1.2f)
                kind == Shape.GROUND -> Shapes.build(s, kind, w / 2, py - 3, w / 2, h - py + 3, lw)
                kind.circuit -> Shapes.build(s, kind, 5f, h / 2, w - 5f, h / 2, lw * 0.85f)
                kind == Shape.LINE || kind == Shape.ARROW -> Shapes.build(s, kind, px, h - py, w - px, py, lw)
                else -> Shapes.build(s, kind, px - 1, py, w - px + 1, h - py, lw)
            }
            for (i in 0 until s.n) {
                if (i < s.n - 1 && s.seg(i)) { g.stroke = BasicStroke((s.w(i) + s.w(i + 1)) / 2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(Line2D.Float(s.x(i), s.y(i), s.x(i + 1), s.y(i + 1))) }
                else if (s.n == 1) g.fill(Ellipse2D.Float(s.x(i) - s.w(i) / 2, s.y(i) - s.w(i) / 2, s.w(i), s.w(i)))
            }
        }
        g.dispose()
    }
}

/** Probestrich auf weißem Papier: so dick und in der Farbe, wie das Werkzeug gerade schreibt. */
class StrokePreview(private val stroke: () -> Stroke) : JPanel(null) {
    init { isOpaque = false; preferredSize = Dimension(150, 72) }
    override fun paintComponent(g0: Graphics) {
        val g = (g0.create() as Graphics2D).smooth()
        val r = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, 14f, 14f)
        g.color = if (Ink2D.night) Color(0x1A1A1A) else Color.WHITE; g.fill(r); g.color = Theme.LINE; g.draw(r); g.clip(r)
        // etwa die Größe auf der Seite bei 140 %
        g.scale(1.4, 1.4)
        Ink2D.drawStroke(g, stroke())
        g.dispose()
    }
    companion object {
        fun wave(tool: Tool, argb: Int, w: Float) = Stroke(tool, argb).also { s ->
            for (i in 0..40) { val t = i / 40f; s.add(16f + t * 75f, 26f + (if (tool == Tool.PEN) 9f else 3f) * kotlin.math.sin(t * 9.4f), w) }
        }
    }
}

/** Bauteile der Werkzeug-Panels: Spalten mit Überschrift, Farbreihe, Regler – wie „AUSSEHEN“ in der App. */
class PanelColumn(title: String) : JPanel() {
    init {
        layout = StackLayout(); isOpaque = false; alignmentY = 0f
        border = BorderFactory.createEmptyBorder(4, 12, 6, 12)
        put(JLabel(title.uppercase(L.locale)).apply { foreground = Theme.MUTED; font = font.deriveFont(11f) })
        add(javax.swing.Box.createVerticalStrut(6))
    }
    fun put(c: JComponent) = apply { add(c) }

    fun colors(list: IntArray, cur: Int, enabled: Boolean = true, custom: () -> Unit, pick: (Int) -> Unit) = put(JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply {
        isOpaque = false; border = BorderFactory.createEmptyBorder(0, 0, 4, 0)
        val known = list.any { it and 0xFFFFFF == cur and 0xFFFFFF }
        list.forEach { c -> add(Swatch(c, c and 0xFFFFFF == cur and 0xFFFFFF, 26) { pick(c) }.apply { isEnabled = enabled }) }
        add(javax.swing.Box.createHorizontalStrut(4))
        add(Swatch(if (known) null else cur, !known, 26, spectrum = true) { custom() }.apply { isEnabled = enabled })
    })

    /** Regler, logarithmisch wie in der App (feine Stufen bei dünnen Stiften); Mausrad ändert um [step]. */
    fun slider(label: String, value: Float, min: Float, max: Float, step: Float, fmt: (Float) -> String, set: (Float) -> Unit) = put(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
        isOpaque = false
        add(JLabel(L.t(label)).apply { preferredSize = Dimension(82, 32); foreground = Theme.TEXT })
        val shown = JLabel(fmt(value), JLabel.RIGHT).apply { preferredSize = Dimension(72, 32); foreground = Theme.TEXT2 }
        var v = value; var own = false
        val sl = JSlider(0, 1000, ToolConfig.toSlider(value.coerceIn(min, max), min, max)).apply {
            isOpaque = false; isFocusable = false; preferredSize = Dimension(290, 32)
            getAccessibleContext().accessibleName = L.t(label)
        }
        fun change(n: Float) { v = (Math.round(n / step) * step).coerceIn(min, max); shown.text = fmt(v); set(v) }
        sl.addChangeListener { if (!own) change(ToolConfig.fromSlider(sl.value, min, max)) }
        sl.addMouseWheelListener { e -> if (e.wheelRotation != 0) { change(v - Integer.signum(e.wheelRotation) * step); own = true; sl.value = ToolConfig.toSlider(v, min, max); own = false } }
        add(sl); add(shown)
    })

    fun switch(label: String, on: Boolean, set: (Boolean) -> Unit) = put(JPanel(FlowLayout(FlowLayout.LEFT, 0, 2)).apply {
        isOpaque = false
        add(JLabel(L.t(label)).apply { preferredSize = Dimension(104, 28) }); add(Switch(on, L.t(label), set))
    })

    fun shapes(kinds: List<Shape>, cur: Shape, cols: Int, argb: () -> Int, pick: (Shape) -> Unit) = put(JPanel(GridLayout(0, cols, 2, 2)).apply {
        isOpaque = false; kinds.forEach { k -> add(ShapeButton(k, k == cur, argb) { pick(k) }) }
    })
}

/**
 * Untereinander, jedes so groß, wie es im Fenster gerade sein will. Eine vorher gemerkte Größe reicht nicht: bei 125 % oder 150 %
 * Bildschirmskalierung wird Schrift erst im Fenster richtig gemessen, sonst fehlt das Wortende.
 */
class StackLayout : LayoutManager {
    override fun addLayoutComponent(name: String?, c: java.awt.Component?) {}
    override fun removeLayoutComponent(c: java.awt.Component?) {}
    override fun minimumLayoutSize(p: java.awt.Container) = preferredLayoutSize(p)
    override fun preferredLayoutSize(p: java.awt.Container): Dimension {
        val d = p.components.map { it.preferredSize }; val i = p.insets
        return Dimension((d.maxOfOrNull { it.width } ?: 0) + 2 + i.left + i.right, d.sumOf { it.height } + i.top + i.bottom)
    }
    override fun layoutContainer(p: java.awt.Container) {
        var y = p.insets.top
        for (c in p.components) { val d = c.preferredSize; c.setBounds(p.insets.left, y, d.width + 2, d.height); y += d.height }
    }
}

/** Panel-Spalten nebeneinander, oben bündig; im schmalen Fenster umgebrochen (Trennlinien nur zwischen Nachbarn). */
class ColumnsLayout : LayoutManager {
    override fun addLayoutComponent(name: String?, c: java.awt.Component?) {}
    override fun removeLayoutComponent(c: java.awt.Component?) {}
    override fun minimumLayoutSize(p: java.awt.Container) = arrange(p, false)
    override fun preferredLayoutSize(p: java.awt.Container) = arrange(p, false)
    override fun layoutContainer(p: java.awt.Container) { arrange(p, true) }
    private fun arrange(p: java.awt.Container, apply: Boolean): Dimension {
        val ins = p.insets
        val avail = (p.parent?.width?.takeIf { it > 0 } ?: Int.MAX_VALUE) - ins.left - ins.right
        var y = 0; var w = 0
        var row = ArrayList<java.awt.Component>()
        fun flush() {
            if (row.lastOrNull() is Divider) row.removeAt(row.size - 1).also { if (apply) it.setBounds(0, 0, 0, 0) }
            val h = row.maxOfOrNull { it.preferredSize.height } ?: return
            var x = 0
            for (c in row) { val d = c.preferredSize; if (apply) c.setBounds(ins.left + x, ins.top + y, d.width, if (c is Divider) h else d.height); x += d.width }
            w = maxOf(w, x); y += h; row = ArrayList()
        }
        for (c in p.components) {
            if (row.isNotEmpty() && c !is Divider && row.sumOf { it.preferredSize.width } + c.preferredSize.width > avail) flush()
            row.add(c)
        }
        flush()
        return Dimension(w + ins.left + ins.right, y + ins.top + ins.bottom)
    }
}

/** Erklärender Text in Grau, umbrochen auf die Breite [w]; leer = Platz für zwei Zeilen, die noch kommen. */
internal fun hintText(t: String, w: Int = 380) = javax.swing.JTextArea(t).also { a ->
    a.lineWrap = true; a.wrapStyleWord = true; a.isEditable = false; a.isFocusable = false; a.isOpaque = false; a.foreground = Theme.MUTED
    a.font = javax.swing.UIManager.getFont("Label.font"); a.border = BorderFactory.createEmptyBorder(4, 0, 4, 0)
    a.setSize(w, 9999)
    a.preferredSize = Dimension(w, if (t.isEmpty()) 2 * a.getFontMetrics(a.font).height + 8 else a.preferredSize.height)
}

/**
 * Beschriftungen, Tooltips und Fenstertitel zeigen nie HTML. Swing deutet jeden Text, der mit <html> beginnt, von sich aus so und ruft dabei Bildadressen
 * ab – auch aus Dateinamen, Inhaltsverzeichnissen und Formularen fremder PDFs. Die Sperre muss stehen, bevor Swing den Text ansieht, darum
 * hier ([setupLook]) und nicht an den einzelnen Stellen. Gilt auch für Listen, Auswahlfelder und Meldungsfenster (alles JLabel).
 */
object PlainUI {
    @JvmStatic fun createUI(c: JComponent): javax.swing.plaf.ComponentUI {
        // den Fenstertitel zeichnet FlatLaf mit einem eigenen JLabel, das nicht nach "LabelUI" fragt
        if (c is javax.swing.JRootPane) return object : com.formdev.flatlaf.ui.FlatRootPaneUI() {
            override fun createTitlePane() = object : com.formdev.flatlaf.ui.FlatTitlePane(rootPane) { init { titleLabel.putClientProperty("html.disable", true) } }
        }
        c.putClientProperty("html.disable", true)
        return if (c is javax.swing.JToolTip) com.formdev.flatlaf.ui.FlatToolTipUI.createUI(c) else com.formdev.flatlaf.ui.FlatLabelUI.createUI(c)
    }
}

/** Menü unter seinem Knopf öffnen. */
internal fun javax.swing.JPopupMenu.under(c: java.awt.Component) = show(c, menuX(c, preferredSize.width), c.height + 4)
/** Wo es beginnt: am Knopf, sonst so weit links davon, dass es [w] breit nicht über den Fensterrand ragt. */
internal fun menuX(c: java.awt.Component, w: Int): Int { val r = javax.swing.SwingUtilities.getRootPane(c); return minOf(0, r.width - 24 - w - javax.swing.SwingUtilities.convertPoint(c, 0, 0, r).x) }

/** Fremder Text für alles, was nicht unter [PlainUI] fällt: Tabs, Häkchen. */
internal fun plain(t: String) = if (javax.swing.plaf.basic.BasicHTML.isHTMLString(t)) " $t" else t

/** Hinweiszeile unter den Tabs: Text, ein Knopf, dahinter auf Wunsch ein × ([close]). */
class Banner(text: String, action: String, run: () -> Unit, close: (() -> Unit)? = null) : JPanel(FlowLayout(FlowLayout.CENTER, 10, 6)) {
    init {
        background = Theme.RAISED
        add(JLabel(text))
        add(JButton(action).apply { isFocusable = false; addActionListener { run() } })
        close?.let { c -> add(JButton(LineIcon.close()).apply { isFocusable = false; putClientProperty("JButton.buttonType", "toolBarButton"); toolTipText = L.t("Ausblenden"); addActionListener { c() } }) }
    }
}

/**
 * Editor-Fläche: oben die Leiste, darunter links die Seitenleiste und das Dokument; die Einstellungen klappen darüber auf.
 * Im Splitscreen stehen zwei Dokumente nebeneinander; Leiste und Status gehören zum aktiven (blauer Rahmen).
 */
class Stage(internal val bar: DockBar, private val panel: Floating) : JLayeredPane() {
    /** Sichtbare Seiten, links nach rechts. */
    var views = emptyList<PageView>(); private set
    private var active = 0
    internal val side = SideBar()
    /** Seitenleiste auf oder zu; null = von selbst: offen, wenn Platz ist und nur ein Dokument im Bild. */
    var sideOpen: Boolean? = null
        set(v) { field = v; revalidate(); repaint() }
    private val left get() = if (side.isVisible) SideBar.W else 0
    /** Anteil der linken Seite. */
    private var ratio = 0.5f
    /** Griff zwischen den Seiten: ziehen verschiebt die Grenze, Doppelklick stellt sie in die Mitte. */
    val divider = object : JPanel(null) {
        init {
            isOpaque = false; isVisible = false; cursor = Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)
            val m = object : MouseAdapter() {
                override fun mouseDragged(e: MouseEvent) { set((x + e.x - left).toFloat() / (this@Stage.width - left).coerceAtLeast(1)) }
                override fun mouseClicked(e: MouseEvent) { if (e.clickCount == 2 && e.button == MouseEvent.BUTTON1) set(0.5f) }
                private fun set(r: Float) { ratio = r.coerceIn(0.15f, 0.85f); this@Stage.revalidate(); this@Stage.repaint() }
            }
            addMouseListener(m); addMouseMotionListener(m)
        }
        override fun paintComponent(g0: Graphics) {
            val g = (g0.create() as Graphics2D).smooth()
            g.color = Theme.DEEP; g.fillRect(0, 0, width, height)
            g.color = Theme.LINE_STRONG; g.fill(RoundRectangle2D.Float(width / 2f - 2f, height / 2f - 22f, 4f, 44f, 4f, 4f))
            g.dispose()
        }
    }
    var panelOpen = false
        set(v) { if (field != v) { field = v; revalidate(); repaint() } }
    init {
        isOpaque = false
        add(bar, PALETTE_LAYER as Any); add(panel, MODAL_LAYER as Any); add(divider, DEFAULT_LAYER as Any); add(side, DEFAULT_LAYER as Any)
    }
    /** [v] zeigen, das [act]-te bedienen. Was schon da ist, bleibt im Fenster hängen: mitten im Mausdruck ausgetauscht, käme der Strich nicht an. */
    fun show(v: List<PageView>, act: Int) {
        views.filter { it !in v }.forEach { remove(it) }
        v.filter { it !in views }.forEach { add(it, DEFAULT_LAYER as Any) }
        views = v; active = act
        divider.isVisible = v.size > 1
        side.show(v.getOrNull(act))
        revalidate(); repaint()
    }
    override fun doLayout() {
        bar.setBounds(0, 0, width, bar.preferredSize.height); bar.doLayout()
        (sideOpen ?: (width >= SIDE_FROM && views.size < 2)).let { if (side.isVisible != it) side.isVisible = it }
        side.setBounds(0, bar.height, SideBar.W, height - bar.height)
        // die Einstellungen klappen unter ihrem Knopf auf
        val p = panel.preferredSize; val y = bar.height - Floating.S + 2
        if (panelOpen) panel.setBounds((bar.options.x - Floating.S).coerceAtMost(width - p.width).coerceAtLeast(0), y, minOf(p.width, width), minOf(p.height, height - y)) else panel.setBounds(0, 0, 0, 0)
        divider.setBounds(left + ((width - left) * ratio).toInt() - GRIP / 2, bar.height, GRIP, height - bar.height)
        views.forEachIndexed { i, v -> v.bounds = pane(i) }
    }
    /** Platz der [i]-ten Seite; im Splitscreen mit Rahmen. */
    private fun pane(i: Int): java.awt.Rectangle {
        val top = bar.height; val h = height - top
        if (views.size < 2) return java.awt.Rectangle(left, top, (width - left).coerceAtLeast(0), h.coerceAtLeast(0))
        val cut = left + ((width - left) * ratio).toInt(); val x0 = if (i == 0) left else cut + GRIP / 2; val x1 = if (i == 0) cut - GRIP / 2 else width
        return java.awt.Rectangle(x0 + FRAME, top + FRAME, (x1 - x0 - 2 * FRAME).coerceAtLeast(0), (h - 2 * FRAME).coerceAtLeast(0))
    }
    override fun paintComponent(g: Graphics) {
        if (views.size > 1) views.indices.forEach { i -> val r = pane(i).apply { grow(FRAME, FRAME) }; g.color = if (i == active) Theme.ACCENT else Theme.LINE; g.fillRect(r.x, r.y, r.width, r.height) }
    }
    companion object {
        /** Ab dieser Breite steht die Seitenleiste von selbst neben dem Dokument. */
        private const val SIDE_FROM = 1400
        private const val GRIP = 10
        private const val FRAME = 2
    }
}
