package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.Shape
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.ToolStyle

/** Farben, Breiten und Arten der Werkzeuge: eine Instanz für alle offenen Dokumente, gemerkt unter „pctools“. */
class Tools {
    val pen = ToolStyle(0xFF0D33BF.toInt(), 0.5f)
    val marker = ToolStyle(0xFFFFE14D.toInt(), 5f)
    val hilite = ToolStyle(0xFFFFE14D.toInt(), 5f)
    /** Unterstreichen/Durchstreichen/Wellenlinie: eigene Farbe (wie die Presets der App: rot). */
    val underline = ToolStyle(0xFFD32F2F.toInt(), 1f)
    /** Art von „Text markieren“: [Highlight.HL_MARK], HL_UNDER, HL_STRIKE, HL_WAVY. */
    var hiliteKind = Highlight.HL_MARK
    /** Formen: Art, Stil, Füllung, gestrichelt. */
    val shape = ToolStyle(0xFF0D33BF.toInt(), 0.5f)
    var shapeKind = Shape.LINE
    var shapeFill = 0
    var shapeDash = false
    /** Abdeckband (Lernen): Farbe und Höhe wie in der App. */
    val tape = ToolStyle(0xFF8AB4E8.toInt(), 6f)
    /** Neue Textfelder: Farbe, Größe (pt) und Art (Text, Formel, Code). */
    var textColor = 0xFF1A1A1A.toInt()
    var textSize = 12f
    var textKind = TextKind.TEXT
    /** Zwei Seiten nebeneinander, für Hochformat und Querformat (Folien) je für sich gewählt; null = von selbst ([PageView]). */
    var twoTall: Boolean? = null
    var twoWide: Boolean? = null

    fun load(ctx: Context) {
        val p = prefs(ctx)
        pen.color = p.getInt("pen", pen.color); pen.widthMm = p.getFloat("penW", pen.widthMm); pen.opacity = p.getFloat("penO", pen.opacity)
        marker.color = p.getInt("marker", marker.color); marker.widthMm = p.getFloat("markerW", marker.widthMm)
        hilite.color = p.getInt("hilite", hilite.color); underline.color = p.getInt("under", underline.color); hiliteKind = p.getInt("markKind", hiliteKind)
        shape.color = p.getInt("shape", shape.color); shape.widthMm = p.getFloat("shapeW", shape.widthMm)
        shapeKind = Shape.entries.firstOrNull { it.name == p.getString("shapeKind", null) } ?: shapeKind
        shapeDash = p.getBoolean("shapeDash", false); if (p.getBoolean("shapeFill", false)) shapeFill = fillOf(shape.color)
        tape.color = p.getInt("tape", tape.color); tape.widthMm = p.getFloat("tapeW", tape.widthMm)
        textColor = p.getInt("text", textColor); textSize = p.getFloat("textSize", textSize)
        fun choice(k: String) = if (p.contains(k)) p.getBoolean(k, false) else null
        twoTall = choice("twoTall"); twoWide = choice("twoWide")
    }

    fun save(ctx: Context) = prefs(ctx).edit().putInt("pen", pen.color).putFloat("penW", pen.widthMm).putFloat("penO", pen.opacity)
        .putInt("marker", marker.color).putFloat("markerW", marker.widthMm)
        .putInt("hilite", hilite.color).putInt("under", underline.color).putInt("markKind", hiliteKind)
        .putInt("shape", shape.color).putFloat("shapeW", shape.widthMm).putString("shapeKind", shapeKind.name)
        .putBoolean("shapeDash", shapeDash).putBoolean("shapeFill", shapeFill != 0)
        .putInt("tape", tape.color).putFloat("tapeW", tape.widthMm).putInt("text", textColor).putFloat("textSize", textSize)
        .apply { twoTall?.let { putBoolean("twoTall", it) }; twoWide?.let { putBoolean("twoWide", it) } }.apply()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE)

    companion object { fun fillOf(c: Int) = (c and 0xFFFFFF) or 0x40000000 }
}
