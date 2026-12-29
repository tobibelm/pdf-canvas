package de.belm.pdfcanvas.desktop

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.GeneralPath
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon

/** Farben der App (Ui in Popups.kt): Hell oder Dunkel; Linien deckend statt durchscheinend (Swing-Ränder). */
object Theme {
    var dark = false; private set
    var DEEP = Color(0); private set      // Kopfleiste
    var PANEL = Color(0); private set     // Karten, Leisten
    var TILE = Color(0); private set      // erhöht: Eingaben, Kacheln
    var RAISED = Color(0); private set    // aktiv: gewähltes Werkzeug / Segment
    var LINE = Color(0); private set
    var LINE_STRONG = Color(0); private set
    var TEXT = Color(0); private set
    var TEXT2 = Color(0); private set
    var MUTED = Color(0); private set
    var DESK = Color(0); private set
    var BG = Color(0); private set
    var PRIMARY_TEXT = Color(0); private set
    val ACCENT = Color(0x7096F2)
    val WARN = Color(0xE5A04D)
    val DANGER get() = Color(if (dark) 0xF07178 else 0xC62828)

    init { apply(false) }

    fun apply(isDark: Boolean) {
        dark = isDark
        fun set(vararg c: Int) {
            DEEP = Color(c[0]); PANEL = Color(c[1]); TILE = Color(c[2]); RAISED = Color(c[3]); LINE = Color(c[4]); LINE_STRONG = Color(c[5])
            TEXT = Color(c[6]); TEXT2 = Color(c[7]); MUTED = Color(c[8]); DESK = Color(c[9]); BG = Color(c[10]); PRIMARY_TEXT = Color(c[11])
        }
        if (isDark) set(0x0F0F10, 0x19191B, 0x232325, 0x2E2E31, 0x2A2A2E, 0x3A3A3F, 0xEDEDED, 0xA1A1A6, 0x85858B, 0x1E1E21, 0x141415, 0x141415)
        else set(0xF7F8FA, 0xFFFFFF, 0xEEF0F4, 0xDFE3EC, 0xDCDEE3, 0xC4C7CE, 0x141415, 0x525660, 0x767A85, 0xE3E6EC, 0xF3F4F7, 0xFDFDFC)
    }

    /** Werkzeugfarbe, die auf dunklen Leisten untergeht (Schwarz, dunkles Grau). */
    fun lost(c: Color) = dark && 0.3f * c.red + 0.59f * c.green + 0.11f * c.blue < 45

    /** Design wie in der App: „light“, „dark“ oder „system“ (Windows: Einstellung „App-Modus“; sonst hell). */
    fun wantsDark(mode: String?): Boolean = when (mode) {
        "dark" -> true
        "light" -> false
        else -> systemDark
    }

    private val systemDark: Boolean by lazy {
        if (!System.getProperty("os.name", "").startsWith("Windows")) false
        else runCatching {
            val p = ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "/v", "AppsUseLightTheme")
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText(); p.waitFor()
            Regex("AppsUseLightTheme\\s+REG_DWORD\\s+0x0+\\b").containsMatchIn(out)
        }.getOrDefault(false)
    }
}

/** Farbiges Symbol der App (res/drawable/ic_c_[name].xml), mit Java2D gezeichnet – so gibt es jedes nur einmal. */
class AppIcon(name: String, private val size: Int = 32) : Icon {
    private class Part(val path: Path2D, val fill: Color?, val line: Color?, val width: Float)
    private val parts = Regex("<path[^>]*>").findAll(AppIcon::class.java.getResource("/ic_c_$name.xml")!!.readText()).map { m ->
        fun a(k: String) = Regex("android:$k=\"([^\"]*)\"").find(m.value)?.groupValues?.get(1)
        fun c(k: String) = a(k)?.let { Color(it.drop(1).toLong(16).toInt(), true) }?.takeIf { it.alpha > 0 }
        Part(path(a("pathData")!!), c("fillColor"), c("strokeColor"), a("strokeWidth")?.toFloat() ?: 0f)
    }.toList()
    override fun getIconWidth() = size
    override fun getIconHeight() = size
    override fun paintIcon(c: Component?, g0: Graphics, x: Int, y: Int) {
        val g = (g0.create() as Graphics2D).smooth()
        g.translate(x, y); g.scale(size / 40.0, size / 40.0)
        for (p in parts) {
            p.fill?.let { g.color = it; g.fill(p.path) }
            p.line?.let { g.color = it; g.stroke = BasicStroke(p.width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(p.path) }
        }
        g.dispose()
    }

    private companion object {
        /** Pfad einer Android-Vektorgrafik; shortcut: nur die Befehle, die in den Symbolen vorkommen (M L H V C A Z, Bögen nur als Kreis). */
        fun path(d: String) = Path2D.Float().apply {
            val t = Regex("[a-zA-Z]|-?\\d*\\.?\\d+").findAll(d).map { it.value }.toList(); var i = 0; var cmd = 'M'
            fun n() = t[i++].toFloat()
            while (i < t.size) {
                if (t[i][0].isLetter()) cmd = t[i++][0]
                val px = currentPoint?.x?.toFloat() ?: 0f; val py = currentPoint?.y?.toFloat() ?: 0f
                val rel = cmd.isLowerCase(); val x = if (rel) px else 0f; val y = if (rel) py else 0f
                when (cmd.uppercaseChar()) {
                    'M' -> { moveTo(x + n(), y + n()); cmd = if (rel) 'l' else 'L' }
                    'L' -> lineTo(x + n(), y + n())
                    'H' -> lineTo(x + n(), py)
                    'V' -> lineTo(px, y + n())
                    'C' -> curveTo(x + n(), y + n(), x + n(), y + n(), x + n(), y + n())
                    'A' -> { val r = n(); n(); n(); val large = n() == 1f; val sweep = n() == 1f; arc(r.toDouble(), large, sweep, px.toDouble(), py.toDouble(), (x + n()).toDouble(), (y + n()).toDouble()) }
                    'Z' -> closePath()
                    else -> error("$cmd in $d")
                }
            }
        }
        /** Kreisbogen vom Punkt 0 zum Punkt 1 (Bedeutung von [large] und [sweep] wie in SVG). */
        fun Path2D.arc(r0: Double, large: Boolean, sweep: Boolean, x0: Double, y0: Double, x1: Double, y1: Double) {
            val c = Math.hypot(x1 - x0, y1 - y0); val r = maxOf(r0, c / 2)
            val h = Math.sqrt(r * r - c * c / 4) / c * (if (large == sweep) 1 else -1)
            val mx = (x0 + x1) / 2 + h * (y1 - y0); val my = (y0 + y1) / 2 - h * (x1 - x0)
            val a = Math.toDegrees(Math.atan2(y0 - my, x0 - mx)); var e = Math.toDegrees(Math.atan2(y1 - my, x1 - mx)) - a
            if (sweep && e < 0) e += 360; if (!sweep && e > 0) e -= 360
            append(Arc2D.Double(mx - r, my - r, 2 * r, 2 * r, -a, -e, Arc2D.OPEN), true)
        }
    }
}

/**
 * Strich-Symbole wie in der App (lucide-artig, 24er Raster, 1,8 Linienbreite), mit Java2D gezeichnet – keine Bilddateien.
 * [tint]: Farbe des Werkzeugs (Stift/Marker behalten ihren Farbstrich).
 */
class LineIcon(private val size: Int = 22, var tint: (() -> Color?)? = null, private val draw: Graphics2D.() -> Unit) : Icon {
    /** Strichfarbe (sonst Theme.TEXT), z. B. Theme.TEXT2 für Symbole in der Kopfleiste. */
    var fg: (() -> Color)? = null
    override fun getIconWidth() = size
    override fun getIconHeight() = size
    override fun paintIcon(c: Component?, g0: Graphics, x: Int, y: Int) {
        val g = g0.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g.translate(x, y); g.scale(size / 24.0, size / 24.0)
        g.color = if (c?.isEnabled == false) Theme.MUTED else fg?.invoke() ?: Theme.TEXT
        g.stroke = BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw()
        tint?.invoke()?.let { col ->
            // Farbstrich unter dem Symbol; dunkle Farbe auf dunkler Leiste bekommt einen hellen Rand
            if (Theme.lost(col)) { g.color = Theme.MUTED; g.stroke = BasicStroke(4.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(Line2D.Float(5f, 21.6f, 19f, 21.6f)) }
            g.color = col; g.stroke = BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            (if (Theme.lost(col)) 21.6f else 22.5f).let { g.draw(Line2D.Float(5f, it, 19f, it)) }
        }
        g.dispose()
    }

    companion object {
        private fun p(vararg xy: Float) = Path2D.Float().apply { moveTo(xy[0].toDouble(), xy[1].toDouble()); var i = 2; while (i < xy.size) { lineTo(xy[i].toDouble(), xy[i + 1].toDouble()); i += 2 } }
        private fun Graphics2D.line(x0: Float, y0: Float, x1: Float, y1: Float) = draw(Line2D.Float(x0, y0, x1, y1))

        fun open() = LineIcon { draw(p(3f, 6f, 9f, 6f, 11f, 8f, 21f, 8f, 21f, 19f, 3f, 19f, 3f, 6f)) }
        fun cloudPath(g: Graphics2D) = g.draw(GeneralPath().apply { moveTo(7f, 18f); curveTo(3f, 18f, 2f, 13f, 6f, 12f); curveTo(6f, 7f, 13f, 5f, 15f, 10f); curveTo(19f, 9f, 22f, 13f, 19f, 16f); curveTo(18.5f, 17.5f, 18f, 18f, 17f, 18f); closePath() })
        fun cloud() = LineIcon { cloudPath(this) }
        fun save() = LineIcon {
            draw(RoundRectangle2D.Float(4f, 4f, 16f, 16f, 3f, 3f)); draw(p(8f, 4f, 8f, 9f, 15f, 9f, 15f, 4f)); draw(RoundRectangle2D.Float(8f, 13f, 8f, 7f, 1f, 1f))
        }
        fun undo() = LineIcon { draw(p(9f, 14f, 4f, 9f, 9f, 4f)); draw(GeneralPath().apply { moveTo(4f, 9f); lineTo(15f, 9f); curveTo(22f, 9f, 22f, 20f, 15f, 20f); lineTo(11f, 20f) }) }
        fun redo() = LineIcon { draw(p(15f, 14f, 20f, 9f, 15f, 4f)); draw(GeneralPath().apply { moveTo(20f, 9f); lineTo(9f, 9f); curveTo(2f, 9f, 2f, 20f, 9f, 20f); lineTo(13f, 20f) }) }
        fun pen(tint: () -> Color?) = LineIcon(tint = tint) { draw(p(15f, 3f, 20f, 8f, 8f, 20f, 3f, 21f, 4f, 16f, 15f, 3f)); line(13f, 5f, 18f, 10f) }
        fun marker(tint: () -> Color?) = LineIcon(tint = tint) { draw(p(14f, 3f, 20f, 9f, 12f, 17f, 7f, 17f, 7f, 12f, 14f, 3f)); draw(p(7f, 17f, 4f, 20f, 8f, 20f)) }
        fun hilite(tint: () -> Color?) = LineIcon(tint = tint) { line(4f, 5f, 16f, 5f); line(10f, 5f, 10f, 16f); line(13f, 12f, 21f, 12f); line(13f, 16f, 19f, 16f) }
        fun shape(tint: () -> Color?) = LineIcon(tint = tint) { draw(RoundRectangle2D.Float(3f, 3f, 11f, 11f, 2f, 2f)); draw(Ellipse2D.Float(10f, 9f, 11f, 11f)) }
        fun lasso() = LineIcon {
            draw(GeneralPath().apply { moveTo(7f, 18f); curveTo(2f, 16f, 2f, 8f, 8f, 5f); curveTo(14f, 2f, 22f, 5f, 21f, 11f); curveTo(20f, 16f, 13f, 17f, 9f, 16f) })
            draw(Ellipse2D.Float(6f, 15f, 4f, 4f)); line(8f, 19f, 7f, 22f)
        }
        fun eraser() = LineIcon { draw(p(8f, 20f, 3f, 15f, 13f, 5f, 20f, 12f, 12f, 20f, 8f, 20f)); line(8.5f, 9.5f, 15.5f, 16.5f); line(12f, 20f, 21f, 20f) }
        fun text() = LineIcon { line(5f, 5f, 19f, 5f); line(12f, 5f, 12f, 20f); line(9f, 20f, 15f, 20f) }
        /** Mauszeiger (Maus-Modus). */
        fun mouse() = LineIcon { draw(p(4f, 4f, 10.5f, 20f, 13f, 13f, 20f, 10.5f, 4f, 4f)); line(13.8f, 13.8f, 19.5f, 19.5f) }
        fun hand() = LineIcon {
            draw(GeneralPath().apply {
                moveTo(7f, 13f); lineTo(7f, 6f); curveTo(7f, 4.5f, 9.5f, 4.5f, 9.5f, 6f); lineTo(9.5f, 11f); lineTo(9.5f, 4.5f); curveTo(9.5f, 3f, 12f, 3f, 12f, 4.5f)
                lineTo(12f, 11f); lineTo(12f, 5.5f); curveTo(12f, 4f, 14.5f, 4f, 14.5f, 5.5f); lineTo(14.5f, 11f); lineTo(14.5f, 7.5f); curveTo(14.5f, 6f, 17f, 6f, 17f, 7.5f)
                lineTo(17f, 15f); curveTo(17f, 19f, 14f, 21f, 11f, 21f); curveTo(8f, 21f, 6f, 19f, 4.5f, 16f); lineTo(3.5f, 14f); curveTo(3f, 12.5f, 5f, 11.5f, 6f, 13f); lineTo(7f, 14.5f)
            })
        }
        fun color(current: () -> Color) = LineIcon {
            color = current(); fill(Ellipse2D.Float(5f, 5f, 14f, 14f))
            color = Theme.TEXT; draw(Ellipse2D.Float(5f, 5f, 14f, 14f))
        }
        fun minus() = LineIcon { draw(Ellipse2D.Float(3f, 3f, 14f, 14f)); line(15f, 15f, 21f, 21f); line(7f, 10f, 13f, 10f) }
        fun plus() = LineIcon { draw(Ellipse2D.Float(3f, 3f, 14f, 14f)); line(15f, 15f, 21f, 21f); line(7f, 10f, 13f, 10f); line(10f, 7f, 10f, 13f) }
        fun fit() = LineIcon { draw(p(3f, 9f, 3f, 3f, 9f, 3f)); draw(p(15f, 3f, 21f, 3f, 21f, 9f)); draw(p(21f, 15f, 21f, 21f, 15f, 21f)); draw(p(9f, 21f, 3f, 21f, 3f, 15f)) }
        fun search(size: Int = 18) = LineIcon(size) { draw(Ellipse2D.Float(4f, 4f, 13f, 13f)); line(15f, 15f, 20f, 20f) }
        /** Regler wie ic_tune der App: durchbrochene Linien mit Querstrichen. */
        fun sliders(size: Int = 22) = LineIcon(size) {
            line(3f, 5f, 11f, 5f); line(15f, 5f, 21f, 5f); line(15f, 3f, 15f, 7f)
            line(3f, 12f, 7f, 12f); line(11f, 12f, 21f, 12f); line(7f, 10f, 7f, 14f)
            line(3f, 19f, 13f, 19f); line(17f, 19f, 21f, 19f); line(17f, 17f, 17f, 21f)
        }
        fun more() = LineIcon(18) { for (y in listOf(5f, 12f, 19f)) fill(Ellipse2D.Float(10.6f, y - 1.4f, 2.8f, 2.8f)) }
        fun file(size: Int = 22) = LineIcon(size) { draw(p(6f, 3f, 14f, 3f, 19f, 8f, 19f, 21f, 6f, 21f, 6f, 3f)); draw(p(14f, 3f, 14f, 8f, 19f, 8f)) }
        fun library(size: Int = 22) = LineIcon(size) { for ((x, y) in listOf(4f to 4f, 13f to 4f, 4f to 13f, 13f to 13f)) draw(RoundRectangle2D.Float(x, y, 7f, 7f, 2.5f, 2.5f)) }
        /** Stecknadel (angeheftet): Kopf, Teller, Nadel. */
        fun pin(size: Int = 22) = LineIcon(size) { draw(p(9f, 3f, 15f, 3f, 14f, 9f, 17.5f, 13f, 6.5f, 13f, 10f, 9f, 9f, 3f)); line(12f, 13f, 12f, 21f) }
        fun add(size: Int = 22) = LineIcon(size) { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
        /** Seitenleiste: Fenster mit schmaler Spalte links. */
        fun side() = LineIcon { draw(RoundRectangle2D.Float(3f, 4f, 18f, 16f, 4f, 4f)); line(9.5f, 4f, 9.5f, 20f); line(5.7f, 8.5f, 6.8f, 8.5f); line(5.7f, 12f, 6.8f, 12f) }
        /** Zwei Blätter nebeneinander. */
        fun two() = LineIcon(18) { for (x in listOf(2.5f, 13f)) draw(RoundRectangle2D.Float(x, 4.5f, 8.5f, 15f, 2f, 2f)) }
        /** Splitscreen: zwei Dokumente nebeneinander. */
        fun split() = LineIcon(20) { draw(RoundRectangle2D.Float(3f, 4f, 18f, 16f, 4f, 4f)); line(12f, 4f, 12f, 20f) }
        fun close() = LineIcon(16) { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
        /** Punkt am Tab: PDF noch nicht gespeichert. */
        fun dot() = LineIcon(10) { fill(Ellipse2D.Float(4f, 4f, 16f, 16f)) }
        /** Koffer wie „PDF-Werkzeuge“ in der App. */
        fun toolbox() = LineIcon { draw(RoundRectangle2D.Float(3f, 7.5f, 18f, 12.5f, 3f, 3f)); draw(p(8.5f, 7.5f, 8.5f, 4f, 15.5f, 4f, 15.5f, 7.5f)); line(3f, 13f, 21f, 13f); line(12f, 11.5f, 12f, 14.5f) }
        fun copy() = LineIcon(20) { draw(RoundRectangle2D.Float(9f, 9f, 11f, 11f, 3f, 3f)); draw(p(5f, 15f, 4f, 15f, 4f, 4f, 15f, 4f, 15f, 5f)) }
        fun cut() = LineIcon(20) { draw(Ellipse2D.Float(3f, 3.5f, 5f, 5f)); draw(Ellipse2D.Float(3f, 15.5f, 5f, 5f)); line(7.5f, 7.5f, 20f, 19f); line(7.5f, 16.5f, 20f, 5f) }
        fun paste() = LineIcon(20) { draw(RoundRectangle2D.Float(5f, 4.5f, 14f, 16.5f, 3f, 3f)); draw(RoundRectangle2D.Float(9f, 2.5f, 6f, 4f, 1.5f, 1.5f)) }
        fun trash() = LineIcon(20) { line(4f, 6.5f, 20f, 6.5f); draw(p(9f, 6f, 9f, 3.5f, 15f, 3.5f, 15f, 6f)); draw(p(6f, 7f, 7f, 20.5f, 17f, 20.5f, 18f, 7f)); line(10f, 11f, 10f, 16.5f); line(14f, 11f, 14f, 16.5f) }
        fun prev() = LineIcon(18) { draw(p(14.5f, 6f, 8.5f, 12f, 14.5f, 18f)) }
        fun next() = LineIcon(18) { draw(p(9.5f, 6f, 15.5f, 12f, 9.5f, 18f)) }
        fun zoomOut() = LineIcon(18) { line(6f, 12f, 18f, 12f) }
        fun zoomIn() = LineIcon(18) { line(6f, 12f, 18f, 12f); line(12f, 6f, 12f, 18f) }
        fun fitW() = LineIcon(18) { line(3f, 5f, 3f, 19f); line(21f, 5f, 21f, 19f); line(7f, 12f, 17f, 12f); draw(p(9.5f, 9f, 6.5f, 12f, 9.5f, 15f)); draw(p(14.5f, 9f, 17.5f, 12f, 14.5f, 15f)) }
        fun calc() = LineIcon {
            draw(RoundRectangle2D.Float(5f, 2.5f, 14f, 19f, 3f, 3f)); draw(RoundRectangle2D.Float(8f, 5.5f, 8f, 4f, 1f, 1f))
            for ((cx, cy) in listOf(9f to 13f, 12f to 13f, 15f to 13f, 9f to 17f, 12f to 17f, 15f to 17f)) fill(Ellipse2D.Float(cx - 0.9f, cy - 0.9f, 1.8f, 1.8f))
        }
    }
}
