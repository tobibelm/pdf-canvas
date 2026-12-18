package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Seite für Seite als Bild rendern (längste Kante höchstens [maxPx]) und als Datei im Cache ablegen. */
internal fun FormatExport.renderPages(ctx: Context, pdf: File, format: Bitmap.CompressFormat, quality: Int, dpi: Float, maxPx: Int): List<FormatExport.RenderedPage> {
    val out = ArrayList<FormatExport.RenderedPage>()
    ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        PdfRenderer(pfd).use { pr ->
            for (i in 0 until pr.pageCount) pr.openPage(i).use { pg ->
                val k = minOf(dpi / 72f, maxPx.toFloat() / maxOf(pg.width, pg.height))
                val w = (pg.width * k).toInt().coerceAtLeast(1); val h = (pg.height * k).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    bmp.eraseColor(Color.WHITE)
                    // ohne Matrix zeichnet PdfRenderer mit 72 dpi oben links in die größere Bitmap – Rest bliebe weiß
                    pg.render(bmp, null, android.graphics.Matrix().apply { setScale(k, k) }, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    val f = File.createTempFile("page", ".img", ctx.cacheDir)
                    f.outputStream().use { bmp.compress(format, quality, it) }
                    out.add(FormatExport.RenderedPage(f, w, h, pg.width, pg.height))
                } finally { bmp.recycle() }
            }
        }
    }
    return out
}
