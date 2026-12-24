package de.belm.pdfcanvas

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import de.belm.pdfcanvas.desktop.Pics
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.awt.Color
import java.awt.RenderingHints
import kotlin.math.ceil

/** Konstanten der Android-Zeichenfläche, die der mitbenutzte Export braucht (Werte wie DocumentView.Companion). */
class DocumentView private constructor() {
    companion object {
        const val MARKER_ALPHA = 110
    }
}

/** [s] als Bild, so wie der Bildschirm es zeichnet (Emojis im PDF-Export): Schriftgröße [px], die Grundlinie liegt [px] unter dem oberen Rand. In der App: Media.kt. */
internal fun glyphPicture(s: String, px: Float, color: Int): Bitmap {
    val f = Typeface.SANS_SERIF.font.deriveFont(px)
    return Bitmap(ceil(Paint().apply { textSize = px }.measureText(s)).toInt().coerceAtLeast(1), (px * 1.4f).toInt()).also {
        it.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            font = f; this.color = Color(color); drawString(s, 0f, px); dispose()
        }
    }
}

/** Bild [x] aus einer PDF höchstens [maxPx] groß als neues JPEG; [sub]: beim Einlesen nur jeden so vielten Bildpunkt (Speicher). In der App: Media.kt. */
internal fun smallerJpeg(doc: PDDocument, x: PDImageXObject, sub: Int, maxPx: Int, quality: Float): PDImageXObject? {
    val img = (if (sub > 1) x.getImage(java.awt.Rectangle(0, 0, x.width, x.height), sub) else x.image) ?: return null
    return JPEGFactory.createFromImage(doc, Pics.fit(img, maxPx), quality)
}
