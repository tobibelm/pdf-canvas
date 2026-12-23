package de.belm.pdfcanvas

import de.belm.pdfcanvas.desktop.Pics
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject

/** Konstanten der Android-Zeichenfläche, die der mitbenutzte Export braucht (Werte wie DocumentView.Companion). */
class DocumentView private constructor() {
    companion object {
        const val MARKER_ALPHA = 110
    }
}

/** Bild [x] aus einer PDF höchstens [maxPx] groß als neues JPEG; [sub]: beim Einlesen nur jeden so vielten Bildpunkt (Speicher). In der App: Media.kt. */
internal fun smallerJpeg(doc: PDDocument, x: PDImageXObject, sub: Int, maxPx: Int, quality: Float): PDImageXObject? {
    val img = (if (sub > 1) x.getImage(java.awt.Rectangle(0, 0, x.width, x.height), sub) else x.image) ?: return null
    return JPEGFactory.createFromImage(doc, Pics.fit(img, maxPx), quality)
}
