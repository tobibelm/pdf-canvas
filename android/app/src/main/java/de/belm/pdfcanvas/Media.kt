package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.view.View
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import java.io.File
import java.util.UUID
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Bilder einlesen (EXIF-Drehung, Verkleinern) und als JPEG ablegen. */
object ImageIn {
    /** Liefert (Dateiname, Breite, Höhe). */
    fun importAsJpeg(ctx: Context, uri: Uri, dir: File, maxPx: Int): Triple<String, Int, Int> {
        val bmp = decode(ctx, uri, maxPx)
        val name = UUID.randomUUID().toString().take(12) + ".jpg"
        // erst unter „.part“ ganz schreiben, dann umbenennen: bei vollem Speicher bleibt keine halbe JPEG unter dem Endnamen
        val part = File(dir, "$name.part")
        part.outputStream().use { if (!bmp.compress(Bitmap.CompressFormat.JPEG, 88, it)) throw java.io.IOException(L.t("Bild ließ sich nicht schreiben")) }
        if (!part.renameTo(File(dir, name))) { part.delete(); throw java.io.IOException(L.t("Bild ließ sich nicht ablegen")) }
        return Triple(name, bmp.width, bmp.height)
    }

    /** Bild laden, auf max. [maxPx] verkleinern und laut EXIF aufrichten. */
    fun decode(ctx: Context, uri: Uri, maxPx: Int): Bitmap {
        val cr = ctx.contentResolver
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0) throw IllegalArgumentException(L.t("Kein Bild"))
        var sample = 1
        while (max(o.outWidth, o.outHeight) / sample > maxPx * 2) sample *= 2
        var bmp = cr.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?: throw IllegalArgumentException(L.t("Bild lässt sich nicht lesen"))
        val rot = runCatching {
            cr.openInputStream(uri).use { ExifInterface(it!!).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        // alle 8 EXIF-Lagen: Drehung und Spiegelung (Frontkamera-Selfies sind gespiegelt)
        val m = Matrix()
        when (rot) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(90f); m.postScale(1f, -1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
        }
        val k = min(1f, maxPx.toFloat() / max(bmp.width, bmp.height))
        if (k < 1f) m.postScale(k, k)
        if (!m.isIdentity) {
            val old = bmp
            bmp = Bitmap.createBitmap(old, 0, 0, old.width, old.height, m, true)
            if (bmp !== old) old.recycle()
        }
        return bmp
    }
}

/** Neue PDFs bauen: leeres Heft, aus Fotos, zusammenfügen. Alles mit PdfBox, Ergebnis als Datei. */
object PdfMaker {
    /** Seitenformate (Hochformat, pt). Quadrat hat kein Quer. */
    val BASES = linkedMapOf(
        "A3" to (841.89f to 1190.55f), "A4" to (595.28f to 841.89f), "A5" to (419.53f to 595.28f), "A6" to (297.64f to 419.53f),
        "B5" to (498.90f to 708.66f), "Letter" to (612f to 792f), "Legal" to (612f to 1008f), "Quadrat" to (595.28f to 595.28f),
    )

    fun sizeOf(name: String, landscape: Boolean): PDRectangle {
        val (w, h) = BASES[name] ?: BASES.getValue("A4")
        return if (landscape && w != h) PDRectangle(h, w) else PDRectangle(w, h)
    }

    fun blankNotebook(ctx: Context, out: File, pages: Int, size: PDRectangle, paper: Paper) {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        // eigene Vorlage: bleibt bis nach dem Speichern offen
        val templates = HashMap<String, PDDocument>()
        val forms = HashMap<String, com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject>()
        try {
            PDDocument().use { doc ->
                repeat(pages.coerceIn(1, 500)) {
                    val p = PDPage(PDRectangle(size.width, size.height))
                    doc.addPage(p)
                    PdfExporter.blankPattern(doc, p, paper, Templates.dir(ctx), templates, forms)
                }
                doc.save(out)
            }
        } finally {
            templates.values.forEach { runCatching { it.close() } }
        }
    }

    /**
     * Nur Striche, keine Schrift und keine Bilder: so sieht ein Heft aus „Leeres Heft“ aus
     * (auch ein älteres, das sein Papier noch nicht kennt).
     */
    fun isPatternOnly(ctx: Context, pdf: File): Boolean {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        return PDDocument.load(pdf, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            doc.pages.all { p ->
                val res = p.resources ?: return@all true
                !res.fontNames.iterator().hasNext() && res.xObjectNames.none { res.isImageXObject(it) }
            }
        }
    }

    /**
     * Fotos -> PDF. [fit]: Seite in A4 (Bild eingepasst, Rand 8 mm) oder Seite = Bildformat.
     * [enhance]: Graustufen + Kontrast (für Tafelbilder / Übungsblätter).
     */
    fun fromImages(ctx: Context, out: File, images: List<Uri>, fitA4: Boolean, enhance: Boolean) {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        PDDocument().use { doc ->
            for (u in images) {
                var bmp = ImageIn.decode(ctx, u, 2400)
                if (enhance) bmp = enhanceDoc(bmp)
                val img = File(ctx.cacheDir, "photo.jpg").also { f -> f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
                val x = img.inputStream().use { JPEGFactory.createFromStream(doc, it) }
                val page: PDPage
                val r: RectF
                if (fitA4) {
                    val land = bmp.width > bmp.height
                    val box = if (land) PDRectangle(841.89f, 595.28f) else PDRectangle(595.28f, 841.89f)
                    page = PDPage(box)
                    val m = 8f * MM
                    val k = min((box.width - 2 * m) / bmp.width, (box.height - 2 * m) / bmp.height)
                    val w = bmp.width * k; val h = bmp.height * k
                    r = RectF((box.width - w) / 2, (box.height - h) / 2, (box.width + w) / 2, (box.height + h) / 2)
                } else {
                    // 150 dpi -> natürliche Größe
                    val w = bmp.width * 72f / 150f; val h = bmp.height * 72f / 150f
                    page = PDPage(PDRectangle(w, h))
                    r = RectF(0f, 0f, w, h)
                }
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs -> cs.drawImage(x, r.left, r.top, r.width(), r.height()) }
                img.delete()
            }
            doc.save(out)
        }
    }

    /** Graustufen + Weißabgleich: Hintergrund wird weiß, Schrift dunkel. */
    private fun enhanceDoc(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val hist = IntArray(256)
        for (i in px.indices) {
            val c = px[i]
            val l = ((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000
            px[i] = l; hist[l]++
        }
        // Weißpunkt = 90. Perzentil, Schwarzpunkt = 2. Perzentil
        fun pct(p: Float): Int { var acc = 0; val t = (px.size * p).toInt(); for (i in 0..255) { acc += hist[i]; if (acc >= t) return i }; return 255 }
        val lo = pct(0.02f); val hi = max(lo + 10, pct(0.90f))
        for (i in px.indices) {
            val v = (((px[i] - lo) * 255f) / (hi - lo)).toInt().coerceIn(0, 255)
            px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Mehrere PDFs hintereinander (in der gewählten Reihenfolge). */
    fun merge(ctx: Context, out: File, sources: List<Uri>) {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val m = PDFMergerUtility()
        val tmps = ArrayList<File>()
        try {
            sources.forEachIndexed { i, u ->
                val f = File(ctx.cacheDir, "merge$i.pdf").also { tmps.add(it) }
                ctx.contentResolver.openInputStream(u).use { inp -> f.outputStream().use { o -> requireNotNull(inp) { L.t("Datei nicht lesbar") }.copyTo(o) } }
            }
            tmps.forEach { m.addSource(it) }
            m.destinationFileName = out.path
            m.mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
        } finally {
            tmps.forEach { it.delete() }
        }
    }
}

/** Kleine Vorschau eines Papiers (Muster, Farben) für die Einstellungen. */
class PaperPreview(context: Context, paper: Paper) : View(context) {
    var paper: Paper = paper
        set(v) { field = v; invalidate() }
    /** Eigene Vorlage (erste Seite als Bild): statt des Musters zeigen, oberer Ausschnitt in voller Breite. */
    var template: android.graphics.Bitmap? = null
        set(v) { field = v; invalidate() }
    private val tplPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val d = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    init { clipToOutline = true; background = GradientDrawable().apply { cornerRadius = 12 * d; setColor(0) } }

    override fun onDraw(c: Canvas) {
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        bg.color = paper.bgColor
        c.drawRoundRect(r, 12 * d, 12 * d, bg)
        // Bildschirm-Maßstab ≈ echte Größe
        val k = resources.displayMetrics.xdpi / 72f
        val sp = paper.spacingPt * k
        line.color = paper.lineColor; line.strokeWidth = max(1f, 0.4f * d)
        c.save(); c.clipRect(r)
        template?.takeIf { !it.isRecycled && it.width > 0 }?.let { b ->
            val k = width / b.width.toFloat()
            c.scale(k, k); c.drawBitmap(b, 0f, 0f, tplPaint)
            c.restore(); return
        }
        // halber Abstand zum Rand: auch bei 15 mm liegt noch eine Linie im Ausschnitt
        fun grid(step: Float, vert: Boolean, horiz: Boolean, off: Float = step / 2) {
            if (step < 2f) return
            if (vert) { var x = off; while (x < width) { c.drawLine(x, 0f, x, height.toFloat(), line); x += step } }
            if (horiz) { var y = off; while (y < height) { c.drawLine(0f, y, width.toFloat(), y, line); y += step } }
        }
        when (paper.pattern) {
            Pattern.GRID -> grid(sp, true, true)
            Pattern.LINES -> grid(sp, false, true)
            Pattern.DOTS -> { line.style = Paint.Style.FILL; var y = sp / 2; while (y < height) { var x = sp / 2; while (x < width) { c.drawCircle(x, y, 1.3f * d, line); x += sp }; y += sp }; line.style = Paint.Style.STROKE }
            Pattern.MM -> {
                val a = paper.lineColor ushr 24
                for ((st, f) in listOf(MM to 0.35f, 5 * MM to 0.65f, 10 * MM to 1f)) {
                    line.color = (paper.lineColor and 0xFFFFFF) or ((a * f).toInt() shl 24); grid(st * k, true, true, st * k)
                }
            }
            Pattern.PLAIN -> Unit
        }
        c.restore()
    }
}

@Suppress("unused")
private fun roundDown(v: Float, step: Float) = floor(v / step) * step
