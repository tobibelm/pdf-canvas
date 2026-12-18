package android.graphics

import java.awt.Font
import java.awt.font.FontRenderContext
import java.io.File
import java.io.InputStream

/** Schrift: dieselben TTF-Dateien wie auf Android, gemessen mit Java2D (Breiten stimmen damit überein). */
class Typeface private constructor(val font: Font) {
    companion object {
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

    fun measureText(s: String): Float {
        val f = (typeface ?: Typeface.SANS_SERIF).font.deriveFont(textSize)
        return f.getStringBounds(s, frc).width.toFloat()
    }

    companion object {
        const val ANTI_ALIAS_FLAG = 1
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
