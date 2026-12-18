package android.graphics

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Am PC ist ein Bitmap ein BufferedImage – die PDFBox-Fabriken am PC nehmen genau das. */
class Bitmap(w: Int, h: Int) : BufferedImage(w, h, TYPE_INT_ARGB) {
    fun recycle() {}
}

object BitmapFactory {
    fun decodeFile(path: String): Bitmap? {
        val src = runCatching { ImageIO.read(File(path)) }.getOrNull() ?: return null
        return Bitmap(src.width, src.height).also { it.createGraphics().apply { drawImage(src, 0, 0, null); dispose() } }
    }
}
