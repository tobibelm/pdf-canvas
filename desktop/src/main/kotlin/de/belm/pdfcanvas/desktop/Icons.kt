package de.belm.pdfcanvas.desktop

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.GeneralPath
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon

/** Farben der App (Popups.kt, dunkles Graphit). */
object Theme {
    val BG = Color(0x141415)
    val PANEL = Color(0x19191B)
    val DESK = Color(0x1E1E21)
    val TEXT = Color(0xEDEDED)
    val MUTED = Color(0x85858B)
    val ACCENT = Color(0x7096F2)
    val LINE = Color(0x2A2A2E)
}

/**
 * Strich-Symbole wie in der App (lucide-artig, 24er Raster, 1,8 Linienbreite), mit Java2D gezeichnet – keine Bilddateien.
 * [tint]: Farbe des Werkzeugs (Stift/Marker behalten ihren Farbstrich).
 */
class LineIcon(private val size: Int = 22, var tint: (() -> Color?)? = null, private val draw: Graphics2D.() -> Unit) : Icon {
    override fun getIconWidth() = size
    override fun getIconHeight() = size
    override fun paintIcon(c: Component?, g0: Graphics, x: Int, y: Int) {
        val g = g0.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g.translate(x, y); g.scale(size / 24.0, size / 24.0)
        g.color = if (c?.isEnabled == false) Theme.MUTED else Theme.TEXT
        g.stroke = BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw()
        tint?.invoke()?.let { col ->
            // Farbstrich unter dem Symbol
            g.color = col; g.stroke = BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(Line2D.Float(5f, 22.5f, 19f, 22.5f))
        }
        g.dispose()
    }

    companion object {
        private fun p(vararg xy: Float) = Path2D.Float().apply { moveTo(xy[0].toDouble(), xy[1].toDouble()); var i = 2; while (i < xy.size) { lineTo(xy[i].toDouble(), xy[i + 1].toDouble()); i += 2 } }
        private fun Graphics2D.line(x0: Float, y0: Float, x1: Float, y1: Float) = draw(Line2D.Float(x0, y0, x1, y1))

        fun open() = LineIcon { draw(p(3f, 6f, 9f, 6f, 11f, 8f, 21f, 8f, 21f, 19f, 3f, 19f, 3f, 6f)) }
        fun cloud() = LineIcon { draw(GeneralPath().apply { moveTo(7f, 18f); curveTo(3f, 18f, 2f, 13f, 6f, 12f); curveTo(6f, 7f, 13f, 5f, 15f, 10f); curveTo(19f, 9f, 22f, 13f, 19f, 16f); curveTo(18.5f, 17.5f, 18f, 18f, 17f, 18f); closePath() }) }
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
        fun calc() = LineIcon {
            draw(RoundRectangle2D.Float(5f, 2.5f, 14f, 19f, 3f, 3f)); draw(RoundRectangle2D.Float(8f, 5.5f, 8f, 4f, 1f, 1f))
            for ((cx, cy) in listOf(9f to 13f, 12f to 13f, 15f to 13f, 9f to 17f, 12f to 17f, 15f to 17f)) fill(Ellipse2D.Float(cx - 0.9f, cy - 0.9f, 1.8f, 1.8f))
        }
    }
}
