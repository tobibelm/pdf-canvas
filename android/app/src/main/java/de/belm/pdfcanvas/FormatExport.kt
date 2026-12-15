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

/** Ausgabeformate für „Exportieren als …". */
internal enum class OutFormat(val label: String, val ext: String, val mime: String, val images: Boolean = false) {
    PNG("PNG", "png", "image/png", true),
    JPG("JPG", "jpg", "image/jpeg", true),
    WEBP("WebP", "webp", "image/webp", true),
    TXT("Text (.txt)", "txt", "text/plain"),
    HTML("Webseite (.html)", "html", "text/html"),
    DOCX("Word (.docx)", "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    ODT("OpenDocument (.odt)", "odt", "application/vnd.oasis.opendocument.text"),
}

/**
 * Wandelt eine (schon fertig mit Notizen exportierte) PDF in andere Formate um. Text kommt aus dem Textinhalt der PDF
 * (Handschrift ist kein Text und fehlt dort); „Seitenbild“ legt stattdessen jede Seite so, wie sie aussieht, ins Dokument.
 */
internal object FormatExport {

    /** Seite für Seite als Bild rendern (längste Kante höchstens [maxPx]) und als Datei im Cache ablegen. */
    fun renderPages(ctx: Context, pdf: File, format: Bitmap.CompressFormat, quality: Int, dpi: Float, maxPx: Int): List<RenderedPage> {
        val out = ArrayList<RenderedPage>()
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
                        out.add(RenderedPage(f, w, h, pg.width, pg.height))
                    } finally { bmp.recycle() }
                }
            }
        }
        return out
    }

    class RenderedPage(val file: File, val w: Int, val h: Int, val ptW: Int, val ptH: Int)

    /** Text je Seite aus der PDF; Silbentrennung am Zeilenende wird zusammengefügt, Zeilen eines Absatzes zu einer Zeile. */
    fun pageTexts(ctx: Context, pdf: File): List<List<String>> {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val res = ArrayList<List<String>>()
        PDDocument.load(pdf, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            for (p in 1..doc.numberOfPages) {
                val st = PDFTextStripper().apply { sortByPosition = false; startPage = p; endPage = p; paragraphStart = ""; paragraphEnd = "\n\n" }
                val raw = st.getText(doc).replace("\r\n", "\n")
                res.add(paragraphs(raw))
            }
        }
        return res
    }

    /** Zeilen zu Absätzen: Leerzeile trennt; sonst Zeilen mit Leerzeichen verbinden („Trennung-“ am Ende wird zusammengezogen). */
    internal fun paragraphs(raw: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        fun flush() { if (cur.isNotBlank()) out.add(cur.toString().trim()); cur.setLength(0) }
        for (line in raw.lines()) {
            val t = line.trim()
            if (t.isEmpty()) { flush(); continue }
            if (cur.isNotEmpty()) {
                if (cur.endsWith("-") && t.firstOrNull()?.isLowerCase() == true && cur.length > 1 && cur[cur.length - 2].isLetter()) cur.setLength(cur.length - 1)
                else cur.append(' ')
            }
            cur.append(t)
        }
        flush()
        return out
    }

    private fun esc(s: String) = buildString(s.length + 8) {
        for (c in s) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;")
            else -> if (c.code >= 32 || c == '\t' || c == '\n') append(c)
        }
    }

    /** [nums]: echte Seitennummern (0-basiert) bei einer Auswahl, sonst 0, 1, 2 … */
    fun writeTxt(os: OutputStream, title: String, pages: List<List<String>>, nums: List<Int> = pages.indices.toList()) {
        val sb = StringBuilder()
        sb.append(title).append("\n\n")
        pages.forEachIndexed { i, ps ->
            if (pages.size > 1) sb.append(L.t("— Seite {0} —", (nums.getOrNull(i) ?: i) + 1)).append("\n\n")
            for (p in ps) sb.append(p).append("\n\n")
        }
        os.write(sb.toString().toByteArray(Charsets.UTF_8))
    }

    fun writeHtml(os: OutputStream, title: String, pages: List<List<String>>, images: List<RenderedPage>?, nums: List<Int>? = null) {
        fun no(i: Int) = (nums?.getOrNull(i) ?: i) + 1
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html>\n<html lang=\"de\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
            .append("<title>").append(esc(title)).append("</title>")
            .append("<style>body{font-family:system-ui,sans-serif;max-width:46rem;margin:2rem auto;padding:0 1rem;line-height:1.55}")
            .append("h2{margin-top:2.2rem;font-size:1rem;color:#666;border-top:1px solid #ddd;padding-top:1rem}img{max-width:100%;height:auto}</style></head><body>\n")
            .append("<h1>").append(esc(title)).append("</h1>\n")
        if (images != null) {
            // Bilder als eingebettete Daten, damit die Datei allein funktioniert
            os.write(sb.toString().toByteArray(Charsets.UTF_8)); sb.setLength(0)
            images.forEachIndexed { i, im ->
                val pg = L.t("Seite {0}", no(i))
                os.write("<h2>$pg</h2>\n<p><img alt=\"$pg\" src=\"data:image/jpeg;base64,".toByteArray())
                val b64 = java.util.Base64.getEncoder().wrap(object : OutputStream() {
                    override fun write(b: Int) = os.write(b)
                    override fun write(b: ByteArray, o: Int, l: Int) = os.write(b, o, l)
                })
                im.file.inputStream().use { it.copyTo(b64) }; b64.close() // close schreibt den Rest (der Unterstrom bleibt offen)
                os.write("\"></p>\n".toByteArray())
            }
        } else {
            pages.forEachIndexed { i, ps ->
                if (pages.size > 1) sb.append("<h2>").append(L.t("Seite {0}", no(i))).append("</h2>\n")
                for (p in ps) sb.append("<p>").append(esc(p)).append("</p>\n")
            }
            os.write(sb.toString().toByteArray(Charsets.UTF_8))
            return
        }
        os.write("</body></html>\n".toByteArray())
    }

    /** Bilder und/oder Text in eine ZIP-Datei (mehrere Seiten als Bilder). */
    /** [pages]: echte Seitennummern (0-basiert) der Bilder – die Export-PDF enthält nur die gewählten Seiten. */
    fun zipImages(os: OutputStream, base: String, ext: String, images: List<RenderedPage>, pages: List<Int>) {
        ZipOutputStream(os).use { z ->
            images.forEachIndexed { i, im ->
                z.putNextEntry(ZipEntry("$base S${(pages.getOrNull(i) ?: i) + 1}.$ext"))
                im.file.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }

    private fun put(z: ZipOutputStream, name: String, text: String) {
        z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray(Charsets.UTF_8)); z.closeEntry()
    }

    // ------------------------------------------------------------------ Word (.docx)

    fun writeDocx(os: OutputStream, title: String, pages: List<List<String>>, images: List<RenderedPage>?) {
        val n = images?.size ?: pages.size
        val body = StringBuilder()
        body.append("<w:p><w:pPr><w:pStyle w:val=\"Title\"/></w:pPr><w:r><w:t>").append(esc(title)).append("</w:t></w:r></w:p>")
        for (i in 0 until n) {
            if (i > 0) body.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
            if (images != null) {
                val im = images[i]
                // Breite 16 cm, Höhe nach Seitenverhältnis, höchstens 24 cm
                var wCm = 16.0; var hCm = wCm * im.h / im.w
                if (hCm > 24.0) { hCm = 24.0; wCm = hCm * im.w / im.h }
                val cx = (wCm * 360000).toLong(); val cy = (hCm * 360000).toLong()
                val id = i + 1
                body.append("<w:p><w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"$cx\" cy=\"$cy\"/>")
                    .append("<wp:docPr id=\"$id\" name=\"${L.t("Seite {0}", id)}\"/><a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\">")
                    .append("<a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
                    .append("<pic:nvPicPr><pic:cNvPr id=\"$id\" name=\"img$id.jpg\"/><pic:cNvPicPr/></pic:nvPicPr>")
                    .append("<pic:blipFill><a:blip r:embed=\"rId${id + 10}\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>")
                    .append("<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr>")
                    .append("</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>")
            } else {
                for (p in pages[i]) body.append("<w:p><w:r><w:t xml:space=\"preserve\">").append(esc(p)).append("</w:t></w:r></w:p>")
            }
        }
        val doc = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" " +
            "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
            "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\"><w:body>" + body +
            "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"709\" w:footer=\"709\" w:gutter=\"0\"/></w:sectPr>" +
            "</w:body></w:document>"
        val styles = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:styles xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            "<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Calibri\"/><w:sz w:val=\"22\"/><w:lang w:val=\"de-DE\"/></w:rPr></w:rPrDefault>" +
            "<w:pPrDefault><w:pPr><w:spacing w:after=\"140\" w:line=\"276\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
            "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Title\"><w:name w:val=\"Title\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:spacing w:after=\"240\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"36\"/></w:rPr></w:style></w:styles>"
        val rels = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        rels.append("<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>")
        images?.forEachIndexed { i, _ ->
            rels.append("<Relationship Id=\"rId${i + 11}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/img${i + 1}.jpg\"/>")
        }
        rels.append("</Relationships>")
        ZipOutputStream(os).use { z ->
            put(z, "[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                "<Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>" +
                "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
                "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/></Types>")
            put(z, "_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>")
            put(z, "word/document.xml", doc)
            put(z, "word/styles.xml", styles)
            put(z, "word/_rels/document.xml.rels", rels.toString())
            images?.forEachIndexed { i, im ->
                z.putNextEntry(ZipEntry("word/media/img${i + 1}.jpg")); im.file.inputStream().use { it.copyTo(z) }; z.closeEntry()
            }
        }
    }

    // ------------------------------------------------------------------ OpenDocument (.odt)

    fun writeOdt(os: OutputStream, title: String, pages: List<List<String>>, images: List<RenderedPage>?) {
        val n = images?.size ?: pages.size
        val body = StringBuilder()
        body.append("<text:p text:style-name=\"Title\">").append(esc(title)).append("</text:p>")
        for (i in 0 until n) {
            val first = i == 0
            if (images != null) {
                val im = images[i]
                var wCm = 16.0; var hCm = wCm * im.h / im.w
                if (hCm > 24.0) { hCm = 24.0; wCm = hCm * im.w / im.h }
                body.append("<text:p text:style-name=\"").append(if (first) "P" else "Pbreak").append("\"><draw:frame draw:style-name=\"fr1\" draw:name=\"${L.t("Seite {0}", i + 1)}\" text:anchor-type=\"as-char\" ")
                    .append("svg:width=\"${"%.2f".format(java.util.Locale.ROOT, wCm)}cm\" svg:height=\"${"%.2f".format(java.util.Locale.ROOT, hCm)}cm\">")
                    .append("<draw:image xlink:href=\"Pictures/img${i + 1}.jpg\" xlink:type=\"simple\" xlink:show=\"embed\" xlink:actuate=\"onLoad\"/></draw:frame></text:p>")
            } else {
                pages[i].forEachIndexed { k, p ->
                    val style = if (k == 0 && i > 0) "Pbreak" else "P"
                    body.append("<text:p text:style-name=\"$style\">").append(esc(p)).append("</text:p>")
                }
                if (pages[i].isEmpty() && i > 0) body.append("<text:p text:style-name=\"Pbreak\"/>")
            }
        }
        val content = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><office:document-content " +
            "xmlns:office=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\" xmlns:text=\"urn:oasis:names:tc:opendocument:xmlns:text:1.0\" " +
            "xmlns:style=\"urn:oasis:names:tc:opendocument:xmlns:style:1.0\" xmlns:fo=\"urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0\" " +
            "xmlns:draw=\"urn:oasis:names:tc:opendocument:xmlns:drawing:1.0\" xmlns:svg=\"urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0\" " +
            "xmlns:xlink=\"http://www.w3.org/1999/xlink\" office:version=\"1.2\"><office:automatic-styles>" +
            "<style:style style:name=\"P\" style:family=\"paragraph\"><style:paragraph-properties fo:margin-bottom=\"0.25cm\"/></style:style>" +
            "<style:style style:name=\"Pbreak\" style:family=\"paragraph\"><style:paragraph-properties fo:break-before=\"page\" fo:margin-bottom=\"0.25cm\"/></style:style>" +
            "<style:style style:name=\"Title\" style:family=\"paragraph\"><style:paragraph-properties fo:margin-bottom=\"0.5cm\"/><style:text-properties fo:font-size=\"18pt\" fo:font-weight=\"bold\"/></style:style>" +
            "<style:style style:name=\"fr1\" style:family=\"graphic\"><style:graphic-properties style:wrap=\"none\" style:vertical-pos=\"top\" style:horizontal-pos=\"left\" style:horizontal-rel=\"paragraph\"/></style:style>" +
            "</office:automatic-styles><office:body><office:text>" + body + "</office:text></office:body></office:document-content>"
        ZipOutputStream(os).use { z ->
            // mimetype muss die erste Datei sein und unkomprimiert
            val mime = "application/vnd.oasis.opendocument.text".toByteArray()
            val e = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED; size = mime.size.toLong(); compressedSize = mime.size.toLong()
                crc = CRC32().also { it.update(mime) }.value
            }
            z.putNextEntry(e); z.write(mime); z.closeEntry()
            put(z, "content.xml", content)
            put(z, "META-INF/manifest.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><manifest:manifest xmlns:manifest=\"urn:oasis:names:tc:opendocument:xmlns:manifest:1.0\" manifest:version=\"1.2\">" +
                "<manifest:file-entry manifest:full-path=\"/\" manifest:version=\"1.2\" manifest:media-type=\"application/vnd.oasis.opendocument.text\"/>" +
                "<manifest:file-entry manifest:full-path=\"content.xml\" manifest:media-type=\"text/xml\"/>" +
                (images?.indices?.joinToString("") { "<manifest:file-entry manifest:full-path=\"Pictures/img${it + 1}.jpg\" manifest:media-type=\"image/jpeg\"/>" } ?: "") +
                "</manifest:manifest>")
            images?.forEachIndexed { i, im ->
                z.putNextEntry(ZipEntry("Pictures/img${i + 1}.jpg")); im.file.inputStream().use { it.copyTo(z) }; z.closeEntry()
            }
        }
    }
}
