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
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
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
        // Durchsichtiges auf Weiß: JPEG kennt keine Deckkraft und machte es schwarz
        if (bmp.hasAlpha()) {
            val old = bmp
            bmp = Bitmap.createBitmap(old.width, old.height, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(bmp).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(old, 0f, 0f, null) }
            bmp.setHasAlpha(false); old.recycle()
        }
        return bmp
    }
}

/** Neue PDFs bauen: leeres Heft, aus Fotos, zusammenfügen. Alles mit PdfBox, Ergebnis als Datei. */
object PdfMaker {
    val BASES = PdfTools.BASES
    fun sizeOf(name: String, landscape: Boolean) = PdfTools.sizeOf(name, landscape)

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
                PdfTools.imagePage(doc, x, fitA4)
                img.delete()
            }
            doc.save(out)
        }
    }

    private fun enhanceDoc(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        PdfTools.whiten(px)
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Mehrere PDFs hintereinander (in der gewählten Reihenfolge). */
    fun merge(ctx: Context, out: File, sources: List<Uri>) {
        val tmps = ArrayList<File>()
        try {
            sources.forEachIndexed { i, u ->
                val f = File(ctx.cacheDir, "merge$i.pdf").also { tmps.add(it) }
                ctx.contentResolver.openInputStream(u).use { inp -> f.outputStream().use { o -> requireNotNull(inp) { L.t("Datei nicht lesbar") }.copyTo(o) } }
            }
            PdfTools.merge(ctx, tmps, out)
        } finally {
            tmps.forEach { it.delete() }
        }
    }
}

/** [s] als Bild, so wie der Bildschirm es zeichnet (Emojis im PDF-Export): Schriftgröße [px], die Grundlinie liegt [px] unter dem oberen Rand. Am PC: DesktopStubs. */
internal fun glyphPicture(s: String, px: Float, color: Int): Bitmap {
    val p = TextLayout.paint().apply { textSize = px; this.color = color }
    return Bitmap.createBitmap(kotlin.math.ceil(p.measureText(s)).toInt().coerceAtLeast(1), (px * 1.4f).toInt(), Bitmap.Config.ARGB_8888).also { Canvas(it).drawText(s, 0f, px, p) }
}

/** Bild [x] aus einer PDF höchstens [maxPx] groß als neues JPEG; [sub]: beim Einlesen nur jeden so vielten Bildpunkt (Speicher). Am PC: DesktopStubs. */
internal fun smallerJpeg(doc: PDDocument, x: PDImageXObject, sub: Int, maxPx: Int, quality: Float): PDImageXObject? {
    val full: Bitmap = (if (sub > 1) x.getImage(android.graphics.Rect(0, 0, x.width, x.height), sub) else x.image) ?: return null
    var bmp = full
    if (max(bmp.width, bmp.height) > maxPx) {
        val k = maxPx.toFloat() / max(bmp.width, bmp.height)
        bmp = Bitmap.createScaledBitmap(full, max(1, (bmp.width * k).toInt()), max(1, (bmp.height * k).toInt()), true)
        if (bmp !== full) full.recycle()
    }
    return JPEGFactory.createFromImage(doc, bmp, quality).also { bmp.recycle() }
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
