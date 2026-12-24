package android.graphics

import java.awt.Font
import java.awt.font.FontRenderContext
import java.io.File
import java.io.InputStream

/** Schrift: dieselben TTF-Dateien wie auf Android, gemessen mit Java2D (Breiten stimmen damit überein). */
class Typeface private constructor(val font: Font) {
    /**
     * [s] in Stücken, je mit der ersten Schrift, die es kann: dieser, sonst Liberation Sans, sonst den mitgelieferten Symbolen (wie im
     * PDF-Export, DocFonts.pieces) – Emojis und Ähnliches zeichnet eine Schrift des Systems. Java selbst zeigt nur Kästchen.
     */
    fun pieces(s: String): List<Pair<Font, String>> {
        if (font.canDisplayUpTo(s) < 0) return listOf(font to s)
        val out = ArrayList<Pair<Font, String>>(); var i = 0
        while (i < s.length) {
            val c = String(Character.toChars(s.codePointAt(i))); i += c.length
            val f = (listOf(font) + spare).firstOrNull { it.canDisplayUpTo(c) < 0 } ?: SANS_SERIF.font
            val last = out.lastOrNull()
            if (last != null && last.first === f) out[out.size - 1] = f to last.second + c else out.add(f to c)
        }
        return out
    }

    companion object {
        private val spare by lazy { listOf(de.belm.pdfcanvas.Fonts.SANS_ASSET, "fonts/Symbols.ttf").map { createFromAsset(android.content.res.AssetManager(), it).font } }
        @JvmField val SANS_SERIF = Typeface(Font(Font.SANS_SERIF, Font.PLAIN, 1))
        @JvmField val MONOSPACE = Typeface(Font(Font.MONOSPACED, Font.PLAIN, 1))
        @JvmField val DEFAULT = SANS_SERIF
        fun createFromAsset(assets: android.content.res.AssetManager, path: String) = assets.open(path).use { from(it) }
        fun createFromFile(f: File) = f.inputStream().use { from(it) }
        private fun from(s: InputStream) = Typeface(Font.createFont(Font.TRUETYPE_FONT, s))
    }
}

/** Nur Textmessung (TextLayout). Gezeichnet wird am PC mit Java2D direkt. */
class Paint(@Suppress("UNUSED_PARAMETER") flags: Int = 0) {
    var typeface: Typeface? = null
    var textSize = 12f
    /** Java2D misst schon ohne Unterschneidung. */
    var fontFeatureSettings: String? = null

    fun measureText(s: String): Float {
        return (typeface ?: Typeface.SANS_SERIF).pieces(s).sumOf { (f, p) -> f.deriveFont(textSize).getStringBounds(p, frc).width }.toFloat()
    }

    companion object {
        const val ANTI_ALIAS_FLAG = 1
        const val LINEAR_TEXT_FLAG = 64
        const val SUBPIXEL_TEXT_FLAG = 128
        private val frc = FontRenderContext(null, true, true)
    }
}

/** Farben als ARGB-Int wie auf Android. */
object Color {
    const val BLACK = 0xFF000000.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val TRANSPARENT = 0
    const val RED = 0xFFFF0000.toInt()
    const val GRAY = 0xFF888888.toInt()
    fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
    fun rgb(r: Int, g: Int, b: Int) = argb(255, r, g, b)
    fun alpha(c: Int) = c ushr 24
    fun red(c: Int) = (c shr 16) and 0xFF
    fun green(c: Int) = (c shr 8) and 0xFF
    fun blue(c: Int) = c and 0xFF
    fun parseColor(s: String): Int {
        val h = s.removePrefix("#")
        val v = java.lang.Long.parseLong(h, 16)
        return if (h.length == 6) (v or 0xFF000000L).toInt() else v.toInt()
    }
}
