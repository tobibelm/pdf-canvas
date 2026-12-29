package de.belm.pdfcanvas.desktop

import java.awt.Color
import java.awt.Image
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/**
 * Bilder ins Dokument übernehmen: abgelegt unter files/img als PNG oder JPEG (die App kennt nur diese). Fotos wie dort: aufrecht laut
 * EXIF und höchstens 2400 px – sonst machte jedes Handyfoto die PDF um viele MB größer.
 */
object Pics {
    /** Dateiname in files/img, Größe in Pixeln. */
    class Pic(val name: String, val w: Int, val h: Int)
    /** Was die Dateiauswahl anbietet und sich hineinziehen lässt. */
    val EXT = arrayOf("png", "jpg", "jpeg", "gif", "bmp", "tif", "tiff")
    private const val MAX_PX = 2400
    private const val MAX_PNG = 2_000_000

    /** Bild aus einer Datei; null = kein lesbares Bild. */
    fun add(src: File, dir: File): Pic? {
        val img = runCatching { ImageIO.read(src) }.getOrNull() ?: return null
        // nach dem Inhalt, nicht nach der Endung: ein PNG namens „bild.jpg“ käme sonst nie in die PDF
        val head = src.inputStream().use { it.readNBytes(1 shl 16) }
        val png = head.size > 4 && head[0] == 0x89.toByte() && head[1] == 'P'.code.toByte(); val jpg = head.size > 2 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte()
        val turn = if (jpg) exif(head) else 1
        return when {
            png && src.length() <= MAX_PNG -> put(dir, ".png", img) { src.copyTo(it, overwrite = true) }
            jpg && turn == 1 && maxOf(img.width, img.height) <= MAX_PX -> put(dir, ".jpg", img) { src.copyTo(it, overwrite = true) }
            else -> photo(upright(img, turn), dir)
        }
    }

    /** Wie [add]; ein mehrseitiges TIFF (Scanner, Fax) mit allen Seiten, jede als eigenes Bild. */
    fun all(src: File, dir: File): List<Pic> {
        if (src.extension.lowercase().startsWith("tif")) ImageIO.createImageInputStream(src).use { s ->
            val r = ImageIO.getImageReaders(s).asSequence().firstOrNull() ?: return emptyList()
            try { r.input = s; val n = r.getNumImages(true); if (n > 1) return (0 until n).map { add(r.read(it), dir) } } finally { r.dispose() }
        }
        return listOfNotNull(add(src, dir))
    }

    /** Bild aus der Zwischenablage oder einem anderen Programm (Bildschirmfoto): PNG, solange es klein bleibt. */
    fun add(img: BufferedImage, dir: File): Pic {
        val png = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
        return if (png.size <= MAX_PNG) put(dir, ".png", img) { it.writeBytes(png) } else photo(img, dir)
    }

    private fun photo(img: BufferedImage, dir: File): Pic {
        val b = fit(img, MAX_PX)
        return put(dir, ".jpg", b) { it.writeBytes(jpeg(b)) }
    }

    /** Höchstens [maxPx] groß, ohne Transparenz. */
    fun fit(img: BufferedImage, maxPx: Int): BufferedImage {
        var b = if (img.type == BufferedImage.TYPE_INT_RGB) img else rgb(img, img.width, img.height)
        // in Schritten halbieren: in einem Zug verkleinert fransen feine Linien aus
        while (true) {
            val k = maxOf(0.5, maxPx.toDouble() / maxOf(b.width, b.height)); if (k >= 1) return b
            b = rgb(b, maxOf(1, Math.round(b.width * k).toInt()), maxOf(1, Math.round(b.height * k).toInt()))
        }
    }

    fun jpeg(img: BufferedImage): ByteArray {
        val out = ByteArrayOutputStream(); val w = ImageIO.getImageWritersByFormatName("jpg").next()
        try {
            ImageIO.createImageOutputStream(out).use { ios ->
                w.output = ios
                w.write(null, IIOImage(rgb(img, img.width, img.height), null, null), w.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = 0.88f })
            }
        } finally { w.dispose() }
        return out.toByteArray()
    }

    /** Deckend auf Weiß, in der Größe [w] × [h]. */
    private fun rgb(img: BufferedImage, w: Int, h: Int) = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also {
        it.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(img, 0, 0, w, h, Color.WHITE, null); dispose()
        }
    }

    /** Erst unter „.part“ ganz schreiben, dann umbenennen: bei voller Platte bleibt kein halbes Bild unter dem Endnamen. */
    private fun put(dir: File, ext: String, img: BufferedImage, write: (File) -> Unit): Pic {
        val name = UUID.randomUUID().toString().take(12) + ext; val part = File(dir, "$name.part")
        try { write(part); if (!part.renameTo(File(dir, name))) throw java.io.IOException(name) } finally { part.delete() }
        return Pic(name, img.width, img.height)
    }

    /** Als normales Bild. Manche Programme liefern Bilder, bei denen die Deckkraft überall 0 ist – gemeint ist deckend. */
    fun plain(img: Image): BufferedImage {
        val b = img as? BufferedImage ?: BufferedImage(img.getWidth(null), img.getHeight(null), BufferedImage.TYPE_INT_ARGB).also { it.createGraphics().apply { drawImage(img, 0, 0, null); dispose() } }
        if (!b.colorModel.hasAlpha()) return b
        val px = b.getRGB(0, 0, b.width, b.height, null, 0, b.width)
        if (px.any { it ushr 24 != 0 }) return b
        return BufferedImage(b.width, b.height, BufferedImage.TYPE_INT_RGB).also { it.setRGB(0, 0, b.width, b.height, px, 0, b.width) }
    }

    /** Lage eines JPEG laut EXIF (1 = aufrecht … 8), gelesen aus dem Dateianfang [b]. Handyfotos liegen in der Datei meist auf der Seite. */
    fun exif(b: ByteArray): Int = try {
        fun u8(i: Int) = b[i].toInt() and 0xFF
        var i = 2; var found = 1
        while (u8(i) == 0xFF && u8(i + 1) != 0xDA) {
            if (u8(i + 1) == 0xE1 && String(b, i + 4, 4, Charsets.ISO_8859_1) == "Exif") {
                val t = i + 10; val le = u8(t) == 'I'.code
                fun u16(at: Int) = if (le) u8(at) or (u8(at + 1) shl 8) else (u8(at) shl 8) or u8(at + 1)
                fun u32(at: Int) = if (le) u16(at) or (u16(at + 2) shl 16) else (u16(at) shl 16) or u16(at + 2)
                val ifd = t + u32(t + 4)
                for (k in 0 until u16(ifd)) { val e = ifd + 2 + 12 * k; if (u16(e) == 0x112) found = u16(e + 8) }
                break
            }
            i += 2 + ((u8(i + 2) shl 8) or u8(i + 3))
        }
        found.takeIf { it in 1..8 } ?: 1
    } catch (_: IndexOutOfBoundsException) { 1 }

    /** Bild nach seiner EXIF-Lage [o] aufrichten (Drehung und Spiegelung). */
    fun upright(img: BufferedImage, o: Int): BufferedImage {
        if (o == 1) return img
        val w = img.width.toDouble(); val h = img.height.toDouble()
        val m = when (o) {
            2 -> AffineTransform(-1.0, 0.0, 0.0, 1.0, w, 0.0)
            3 -> AffineTransform(-1.0, 0.0, 0.0, -1.0, w, h)
            4 -> AffineTransform(1.0, 0.0, 0.0, -1.0, 0.0, h)
            5 -> AffineTransform(0.0, 1.0, 1.0, 0.0, 0.0, 0.0)
            6 -> AffineTransform(0.0, 1.0, -1.0, 0.0, h, 0.0)
            7 -> AffineTransform(0.0, -1.0, -1.0, 0.0, h, w)
            else -> AffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, w)
        }
        val side = o >= 5
        return BufferedImage(if (side) img.height else img.width, if (side) img.width else img.height, BufferedImage.TYPE_INT_RGB).also { it.createGraphics().apply { drawImage(img, m, null); dispose() } }
    }
}
