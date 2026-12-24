package de.belm.pdfcanvas

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/** PDF-Werkzeuge (Teilen, Schützen, Beschneiden, …) und die Ausgabeformate (Word, ODT, Web, Text). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolsTest {
    private lateinit var ctx: Context
    private lateinit var dir: File
    private lateinit var src: File

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(ctx)
        dir = File(ctx.cacheDir, "tools").apply { deleteRecursively(); mkdirs() }
        src = File(dir, "src.pdf").also { Sample.pdf(it) }
    }

    private fun out(name: String) = File(dir, name)
    private fun pages(f: File, pw: String = "") = PDDocument.load(f, pw).use { it.numberOfPages }

    @Test fun rangesAndSplit() {
        val n = PdfTools.pageCount(ctx, src)
        assertEquals(listOf(listOf(0), listOf(1, 2)), PdfTools.parseRanges("1, 2-3", n))
        assertNull(PdfTools.parseRanges("2-1", n))
        // ohne Komma (Zahlentastatur), mit Leerzeichen um den Strich, offenes Ende
        assertEquals(listOf(listOf(0), listOf(1, 2)), PdfTools.parseRanges("1 2-3", n))
        assertEquals(listOf(listOf(0), listOf(1, 2)), PdfTools.parseRanges("1.2 - 3", n))
        assertEquals(listOf(listOf(1, 2)), PdfTools.parseRanges("2-", n))
        assertNull(PdfTools.parseRanges("0", n))
        assertNull(PdfTools.parseRanges("1-${n + 1}", n))
        assertEquals(listOf(listOf(0, 1), listOf(2)), PdfTools.everyN(2, 3))
        assertEquals(setOf(0, 2), PdfTools.pageSet("1, 3", n))
        assertNull(PdfTools.pageSet("  ", n))
        val made = ArrayList<Int>()
        PdfTools.split(ctx, src, listOf(listOf(0), listOf(1, 2))) { _, f -> made.add(pages(f)) }
        assertEquals(listOf(1, 2), made)
    }

    @Test fun protectAndUnlock() {
        val p = out("p.pdf"); PdfTools.protect(ctx, src, p, "geheim", print = true, copy = false)
        var refused = false
        try { PDDocument.load(p).close() } catch (_: InvalidPasswordException) { refused = true }
        assertTrue("ohne Passwort muss das Öffnen scheitern", refused)
        assertEquals(3, pages(p, "geheim"))
        val u = out("u.pdf"); PdfTools.unlock(ctx, p, u, "geheim")
        PDDocument.load(u).use { assertFalse(it.isEncrypted); assertEquals(3, it.numberOfPages) }
        var wrong = false
        try { PdfTools.unlock(ctx, p, out("x.pdf"), "falsch") } catch (_: InvalidPasswordException) { wrong = true }
        assertTrue(wrong)
    }

    /** Gedrehte Seite (/Rotate 90): die Ränder gelten für die Anzeige – links ist im Original unten. */
    @Test fun cropAndNumbersOnRotatedPage() {
        val rot = File(dir, "rot.pdf")
        PDDocument().use { d ->
            d.addPage(PDPage(PDRectangle(0f, 0f, 200f, 400f)).apply { rotation = 90 })
            d.save(rot)
        }
        val before = PDDocument.load(rot).use { it.getPage(0).cropBox }
        val c = out("rotc.pdf"); PdfTools.crop(ctx, rot, c, 10f, 0f, 0f, 0f, setOf(0))
        PDDocument.load(c).use { d ->
            val b = d.getPage(0).cropBox
            assertEquals("links (Anzeige) = unten (Original)", before.lowerLeftY + 10 * MM, b.lowerLeftY, 0.5f)
            assertEquals(before.lowerLeftX, b.lowerLeftX, 0.5f)
            assertEquals(before.upperRightX, b.upperRightX, 0.5f)
            assertEquals(before.height - 10 * MM, b.height, 0.5f)
        }
        // Seitenzahl auf der gedrehten Seite: kommt an und ist waagerecht gesetzt
        val n = out("rotn.pdf"); PdfTools.pageNumbers(ctx, rot, n, "{n}", 2, false, 1)
        PDDocument.load(n).use { d ->
            assertTrue(PDFTextStripper().getText(d).contains("1"))
        }
    }

    /** Formular: Auswahlfeld mit Anzeigetext ≠ Exportwert – angezeigt wird der Anzeigetext, geschrieben der Exportwert. */
    @Test fun formChoiceShowsDisplayValueAndWritesExportValue() {
        val f = File(dir, "form.pdf")
        PDDocument().use { d ->
            d.addPage(PDPage(PDRectangle.A4))
            val form = com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(d)
            d.documentCatalog.acroForm = form
            // Aussehen wie in einem echten Formular: Standardschrift + /DA (sonst kann PDFBox keine Darstellung bauen)
            form.defaultResources = com.tom_roush.pdfbox.pdmodel.PDResources().apply {
                put(com.tom_roush.pdfbox.cos.COSName.getPDFName("Helv"), com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA)
            }
            form.defaultAppearance = "/Helv 12 Tf 0 g"
            val fld = com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox(form)
            fld.partialName = "land"
            // Opt-Paare als [Exportwert, Anzeigetext] (so schreibt es der PDF-Standard vor)
            fun pair(export: String, display: String) = com.tom_roush.pdfbox.cos.COSArray().apply {
                add(com.tom_roush.pdfbox.cos.COSString(export)); add(com.tom_roush.pdfbox.cos.COSString(display))
            }
            fld.cosObject.setItem(com.tom_roush.pdfbox.cos.COSName.OPT, com.tom_roush.pdfbox.cos.COSArray().apply {
                add(pair("de", "Deutschland")); add(pair("fr", "Frankreich"))
            })
            fld.setValue("fr")
            form.fields.add(fld)
            d.save(f)
        }
        val land = PdfTools.formFields(ctx, f).first { it.name == "land" }
        assertEquals(listOf("Deutschland", "Frankreich"), land.options)
        assertEquals("Frankreich", land.value)                          // Anzeigetext, nicht "fr"
        assertTrue("Auswahl muss in der Liste stehen", land.options.indexOf(land.value) >= 0)
        val out = out("form-out.pdf")
        PdfTools.fillForm(ctx, f, out, mapOf("land" to "Deutschland"), false)
        PDDocument.load(out).use { d ->
            val ch = d.documentCatalog.acroForm.getField("land") as com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
            assertEquals(listOf("de"), ch.value)
        }
    }

    @Test fun cropWatermarkNumbersMeta() {
        val before = PDDocument.load(src).use { it.getPage(0).cropBox }
        val c = out("c.pdf"); PdfTools.crop(ctx, src, c, 10f, 10f, 10f, 10f, setOf(0))
        PDDocument.load(c).use { d ->
            val b = d.getPage(0).cropBox
            assertEquals(before.width - 20 * MM, b.width, 0.5f)
            assertEquals(before.height - 20 * MM, b.height, 0.5f)
            assertEquals(before.width, d.getPage(1).cropBox.width, 0.5f) // Seite 2 nicht betroffen
        }
        val w = out("w.pdf"); PdfTools.watermark(ctx, src, w, "Kovač ✓ Größe", 50f, 0.3f, 0f)
        PDDocument.load(w).use { val t = PDFTextStripper().getText(it); assertTrue(t, t.contains("Kovač ✓ Größe")) }
        val nk = out("nk.pdf"); PdfTools.pageNumbers(ctx, src, nk, "Kovač – {n} ⇒ {N}", 2, false, 1, 14f)
        PDDocument.load(nk).use { d ->
            val at = ArrayList<com.tom_roush.pdfbox.text.TextPosition>()
            val s = object : PDFTextStripper() { override fun processTextPosition(p: com.tom_roush.pdfbox.text.TextPosition) { at.add(p); super.processTextPosition(p) } }.apply { startPage = 2; endPage = 2 }.getText(d)
            assertTrue(s, s.contains("Kovač – 2 ⇒ 3"))
            // rechtsbündig: das letzte Zeichen endet 28 pt vor dem Rand
            assertEquals(d.getPage(1).cropBox.width - 28f, at.maxOf { it.xDirAdj + it.widthDirAdj }, 0.5f)
        }
        PdfTools.watermark(ctx, src, out("w45.pdf"), "ENTWURF", 50f, 0.3f, 45f); assertEquals(3, pages(out("w45.pdf")))
        val n = out("n.pdf"); PdfTools.pageNumbers(ctx, src, n, "{n} / {N}", 1, false, 1, 14f, skipFirst = true)
        PDDocument.load(n).use { d ->
            val t = PDFTextStripper().apply { startPage = 2; endPage = 2 }.getText(d)
            assertTrue(t, t.contains("2 / 3"))
            val first = PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(d)
            assertFalse("erste Seite übersprungen", first.contains("1 / 3"))
        }
        // nur auf ausgewählten Seiten (wie „Seiten: 2-3“ im Dialog)
        val nr = out("nr.pdf"); PdfTools.pageNumbers(ctx, src, nr, "{n} / {N}", 1, false, 1, 14f, only = setOf(1, 2))
        PDDocument.load(nr).use { d ->
            fun pageText(p: Int) = PDFTextStripper().apply { startPage = p; endPage = p }.getText(d)
            assertFalse("Seite 1 ohne Nummer", pageText(1).contains("1 / 3"))
            assertTrue(pageText(2).contains("2 / 3")); assertTrue(pageText(3).contains("3 / 3"))
        }
        val m = out("m.pdf"); PdfTools.clearMetadata(ctx, n, m)
        PDDocument.load(m).use { assertNull(it.documentInformation.title); assertNull(it.documentCatalog.metadata) }
        PdfTools.repair(ctx, src, out("r.pdf")); assertEquals(3, pages(out("r.pdf")))
    }

    @Test fun nUpAndResizeRespectRotation() {
        // Hochformat-Seite, im PDF um 90° gedreht -> sieht quer aus
        val rot = out("rot.pdf")
        PDDocument().use { d -> d.addPage(PDPage(PDRectangle.A4).apply { rotation = 90 }); d.addPage(PDPage(PDRectangle.A4)); d.save(rot) }
        val up = out("up.pdf"); PdfTools.nUp(ctx, rot, up, 2)
        PDDocument.load(up).use { assertEquals(1, it.numberOfPages); assertTrue(it.getPage(0).mediaBox.width > it.getPage(0).mediaBox.height) }
        val rs = out("rs.pdf"); PdfTools.resize(ctx, rot, rs, PDRectangle.A5, true)
        PDDocument.load(rs).use { d ->
            // gedrehte (quer wirkende) Seite bekommt ein Querformat-Blatt, die normale ein Hochformat-Blatt
            assertTrue(d.getPage(0).mediaBox.width > d.getPage(0).mediaBox.height)
            assertTrue(d.getPage(1).mediaBox.width < d.getPage(1).mediaBox.height)
        }
    }

    /** Zwei getrennte Textblöcke auf einer Seite werden zwei Absätze (nicht ein langer). */
    @Test fun separateBlocksAreParagraphs() {
        val f = out("blocks.pdf")
        PDDocument().use { d ->
            val p = PDPage(PDRectangle.A4); d.addPage(p)
            com.tom_roush.pdfbox.pdmodel.PDPageContentStream(d, p).use { cs ->
                cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 12f)
                cs.beginText(); cs.newLineAtOffset(72f, 760f); cs.showText("Erster Block Zeile eins"); cs.newLineAtOffset(0f, -14f); cs.showText("und Zeile zwei"); cs.endText()
                cs.beginText(); cs.newLineAtOffset(72f, 500f); cs.showText("Zweiter Block weit unten"); cs.endText()
            }
            d.save(f)
        }
        val ps = FormatExport.pageTexts(ctx, f)[0]
        assertEquals(ps.toString(), 2, ps.size)
        assertEquals("Erster Block Zeile eins und Zeile zwei", ps[0])
    }

    @Test fun compressKeepsPages() {
        val o = out("k.pdf")
        PdfTools.compress(ctx, src, o, PdfTools.Level.STRONG)
        assertEquals(3, pages(o))
    }

    @Test fun formats() {
        val texts = FormatExport.pageTexts(ctx, src)
        assertEquals(3, texts.size)
        assertTrue(texts.flatten().joinToString(" ").isNotBlank())
        assertEquals(listOf("Ein Absatz über zwei Zeilen", "Neuer Absatz"), FormatExport.paragraphs("Ein Absatz über\nzwei Zeilen\n\nNeuer Absatz"))
        assertEquals(listOf("Silbentrennung"), FormatExport.paragraphs("Silben-\ntrennung"))

        val docx = ByteArrayOutputStream().also { FormatExport.writeDocx(it, "Titel & <Test>", texts, null) }.toByteArray()
        val dEntries = unzip(docx)
        assertTrue(dEntries.keys.containsAll(listOf("[Content_Types].xml", "_rels/.rels", "word/document.xml", "word/styles.xml", "word/_rels/document.xml.rels")))
        wellFormed(dEntries.getValue("word/document.xml"))
        assertTrue(String(dEntries.getValue("word/document.xml")).contains("Titel &amp; &lt;Test&gt;"))

        val odt = ByteArrayOutputStream().also { FormatExport.writeOdt(it, "Titel", texts, null) }.toByteArray()
        // ODF: „mimetype“ zuerst und unkomprimiert
        assertEquals("mimetype", String(odt, 30, 8))
        val oEntries = unzip(odt)
        assertEquals("application/vnd.oasis.opendocument.text", String(oEntries.getValue("mimetype")))
        wellFormed(oEntries.getValue("content.xml")); wellFormed(oEntries.getValue("META-INF/manifest.xml"))

        val html = ByteArrayOutputStream().also { FormatExport.writeHtml(it, "T", texts, null) }.toString("UTF-8")
        assertTrue(html.startsWith("<!DOCTYPE html>")); assertTrue(html.contains("<p>"))
        val txt = ByteArrayOutputStream().also { FormatExport.writeTxt(it, "T", texts) }.toString("UTF-8")
        assertTrue(txt.contains("Seite 2"))
    }

    @Test fun formatsWithPageImages() {
        // PdfRenderer gibt es im Test nicht: Seitenbilder als Platzhalter-Dateien (die Schreiber kopieren nur die Bytes)
        val imgs = (1..3).map { i -> FormatExport.RenderedPage(File(dir, "p$i.jpg").apply { writeBytes(ByteArray(5000) { (it * i).toByte() }) }, 800, 1131, 595, 842) }
        val html = ByteArrayOutputStream().also { FormatExport.writeHtml(it, "T", emptyList(), imgs) }.toString("UTF-8")
        assertEquals(3, Regex("data:image/jpeg;base64,").findAll(html).count())
        // Base64 vollständig: 5000 Bytes -> 6668 Zeichen je Bild
        Regex("base64,([A-Za-z0-9+/=]+)\"").findAll(html).forEach { assertEquals(5000, java.util.Base64.getDecoder().decode(it.groupValues[1]).size) }
        assertTrue(html.trimEnd().endsWith("</html>"))
        val docx = unzip(ByteArrayOutputStream().also { FormatExport.writeDocx(it, "T", emptyList(), imgs) }.toByteArray())
        assertTrue(docx.containsKey("word/media/img3.jpg")); wellFormed(docx.getValue("word/document.xml"))
        val odt = unzip(ByteArrayOutputStream().also { FormatExport.writeOdt(it, "T", emptyList(), imgs) }.toByteArray())
        assertTrue(odt.containsKey("Pictures/img3.jpg")); wellFormed(odt.getValue("content.xml"))
        val zip = unzip(ByteArrayOutputStream().also { FormatExport.zipImages(it, "Doc", "jpg", imgs, listOf(2, 4, 6)) }.toByteArray())
        // echte Seitennummern der gewählten Seiten, nicht 1, 2, 3
        assertEquals(setOf("Doc S3.jpg", "Doc S5.jpg", "Doc S7.jpg"), zip.keys)
    }

    /** Nur mit Umgebungsvariable PDFC_TOOLS_IN: echte gedrehte Seiten durch nUp/resize schicken (zum Anschauen). */
    @Test fun rotatedVisual() {
        val dirIn = System.getenv("PDFC_TOOLS_IN") ?: return
        val inp = File(dirIn, "rot-src.pdf")
        PdfTools.nUp(ctx, inp, File(dirIn, "nup2.pdf"), 2)
        PdfTools.nUp(ctx, inp, File(dirIn, "nup4.pdf"), 4)
        PdfTools.resize(ctx, inp, File(dirIn, "a5.pdf"), PDRectangle.A5, true)
    }

    private fun unzip(b: ByteArray): Map<String, ByteArray> {
        val m = LinkedHashMap<String, ByteArray>()
        ZipInputStream(b.inputStream()).use { z -> while (true) { val e = z.nextEntry ?: break; m[e.name] = z.readBytes() } }
        return m
    }

    private fun wellFormed(xml: ByteArray) {
        javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(xml.inputStream())
    }
}
