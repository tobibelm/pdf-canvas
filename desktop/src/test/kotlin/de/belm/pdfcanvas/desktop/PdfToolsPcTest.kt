package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.MM
import de.belm.pdfcanvas.PdfTools
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.graphics.image.CCITTFactory
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import java.awt.Color
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** PDF-Werkzeuge am PC: Notizen kommen mit, das Ergebnis ist ein eigenes Dokument, nichts wird ersetzt. */
class PdfToolsPcTest {
    private val tmp = Files.createTempDirectory("pctools").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private val w = ui { setupLook(false); MainWindow(ctx, Store(ctx)) }
    private val tools = PdfToolsPc(w, ctx)
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }

    @AfterTest fun end() = ui { w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() }

    private fun pdf(name: String, pages: Int = 6) = File(tmp, name).also { f -> PDDocument().use { d ->
        repeat(pages) { i -> val p = PDPage(PDRectangle.A4); d.addPage(p); PDPageContentStream(d, p).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 20f); cs.newLineAtOffset(80f, 700f); cs.showText("Blatt ${i + 1}"); cs.endText() } }
        d.save(f)
    } }
    private fun red(i: BufferedImage): Int { var n = 0; for (y in 0 until i.height) for (x in 0 until i.width) { val c = Color(i.getRGB(x, y)); if (c.red > 180 && c.green < 90 && c.blue < 90) n++ }; return n }
    private fun shot(f: File, page: Int = 0) = PDDocument.load(f).use { PDFRenderer(it).renderImage(page) }
    private fun text(f: File) = PDDocument.load(f).use { PDFTextStripper().getText(it) }

    /** Vom PC gespeicherte PDF mit einem roten Strich auf Seite 1. */
    private fun annotated(): File {
        val f = pdf("skript.pdf"); val s = DocSession.open(ctx, Store(ctx), f)
        s.doc.page(s.doc.layout[0].id).strokes.add(Stroke(Tool.PEN, 0xFFFF0000.toInt()).apply { for (i in 0..30) add(100f + 8 * i, 300f, 5f) }); s.edits++
        ui { s.savePdf() }; s.close(); return f
    }

    @Test fun resultKeepsHandwritingAndOpensAsItsOwnDocument() {
        val f = annotated(); val old = DocSession.open(ctx, Store(ctx), f); val oldSha = old.sha; old.close()
        for ((name, run) in mapOf<String, (File) -> Unit>("Rand" to { PdfTools.crop(ctx, f, it, 5f, 5f, 5f, 5f) }, "Blatt" to { PdfTools.nUp(ctx, f, it, 2) },
            "A5" to { PdfTools.resize(ctx, f, it, PdfTools.sizeOf("A5", false), true) }, "Zahl" to { PdfTools.pageNumbers(ctx, f, it, "{n}", 1, false, 1) }, "Zusammen" to { PdfTools.merge(ctx, listOf(f, f), it) })) {
            val out = File(tmp, "$name.pdf"); run(out)
            assertTrue(red(shot(out)) > 100, "$name: Strich fehlt")
            val s = DocSession.open(ctx, Store(ctx), out)
            assertTrue(s.sha != oldSha, "$name öffnet das alte Dokument"); assertEquals(if (name == "Blatt") 3 else if (name == "Zusammen") 12 else 6, s.doc.layout.size, name)
            s.close()
        }
    }

    /** Vorschau der Werkzeuge in der App: Androids PDF-Zeichner lässt Anmerkungen weg, die eigene Handschrift fehlte (beim Beschneiden hätte man sie abgeschnitten). */
    @Test fun previewPageHasTheHandwritingBurnedIn() {
        val out = File(tmp, "seite1.pdf")
        assertTrue(PdfTools.firstPage(ctx, annotated(), out))
        PDDocument.load(out).use { d -> assertEquals(1, d.numberOfPages); assertTrue(d.getPage(0).annotations.isEmpty()) }
        assertTrue(red(shot(out)) > 100)
        assertFalse(PdfTools.firstPage(ctx, pdf("ohne.pdf"), out), "ohne Anmerkungen reicht das erste Bild")
    }

    /** Offenes Textfeld: was man gerade tippt, gehört in jede Kopie (Export, Druck, Werkzeuge). */
    @Test fun textBeingTypedIsInTheCopy() {
        val f = pdf("offen.pdf"); val d = ui { w.setSize(1200, 900); w.open(f); w.pack(); w.validate(); w.cur!! }
        ui { d.view.resized(); d.view.tool = PcTool.TEXT; val x = d.view.sx(100f, 0).toInt(); val y = d.view.sy(200f, 0).toInt()
            for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) d.view.dispatchEvent(MouseEvent(d.view, id, System.currentTimeMillis(), MouseEvent.BUTTON1_DOWN_MASK, x, y, 1, false, MouseEvent.BUTTON1))
            assertNotNull(d.view.edit); d.view.typeText("geradegetippt") }
        val out = Features.exportTemp(ctx, d.session, Features.Variant.BURNED)
        assertTrue("geradegetippt" in text(out).replace(Regex("\\s"), "")); assertNotNull(d.view.edit, "das Feld bleibt offen")
    }

    @Test fun splitNeverReplacesAFile() {
        val f = pdf("s.pdf"); val dir = File(tmp, "teile").apply { mkdirs() }; val parts = PdfTools.parseRanges("1-2, 4", 6)!!
        val a = tools.splitInto(f, "s", parts, dir); val b = tools.splitInto(f, "s", parts, dir)
        assertEquals(listOf("s (Seite 1-2).pdf", "s (Seite 4).pdf"), a.map { it.name }); assertEquals(listOf("s (Seite 1-2) (2).pdf", "s (Seite 4) (2).pdf"), b.map { it.name })
        assertEquals(4, dir.listFiles()!!.size); assertTrue("Blatt 4" in text(a[1]) && "Blatt 3" !in text(a[1]))
    }

    /** Fotos schrumpfen, feine Linien bleiben sichtbar; ein Fax-Scan, der als JPEG größer würde, bleibt, wie er ist. */
    @Test fun compress() {
        fun withImage(name: String, make: (PDDocument) -> PDImageXObject) = File(tmp, name).also { f -> PDDocument().use { d -> val p = PDPage(PDRectangle.A4); d.addPage(p); val x = make(d); PDPageContentStream(d, p).use { it.drawImage(x, 0f, 0f, 595f, 842f) }; d.save(f) } }
        val rnd = java.util.Random(1)
        // Linien von 1 Bildpunkt Breite in jeder Zeilenlage, dazu Rauschen wie auf einem Foto
        val photo = BufferedImage(3000, 4000, BufferedImage.TYPE_INT_RGB).also { i -> for (y in 0 until 4000) for (x in 0 until 3000) { val v = if (y % 101 == 0 && x > 200) 0 else 225 + rnd.nextInt(30); i.setRGB(x, y, v shl 16 or (v shl 8) or v) } }
        val f = withImage("foto.pdf") { JPEGFactory.createFromImage(it, photo, 0.95f) }; val out = File(tmp, "klein.pdf")
        val msg = tools.compress(f, out, PdfTools.Level.STRONG); assertTrue(out.length() < f.length() / 4, msg)
        val small = PDDocument.load(out).use { d -> val r = d.getPage(0).resources; (r.getXObject(r.xObjectNames.first()) as PDImageXObject).image }
        assertEquals(1000, small.height)
        val lines = (1 until 39).count { k -> val y = (k * 101 / 4); (y - 1..y + 1).any { yy -> (300 until 700 step 10).sumOf { x -> small.getRGB(x, yy) and 0xFF } / 40 < 215 } }
        assertTrue(lines >= 36, "von 38 dünnen Linien sind nur $lines noch zu sehen")
        val bw = BufferedImage(3000, 4000, BufferedImage.TYPE_BYTE_BINARY).also { i -> i.createGraphics().apply { color = Color.WHITE; fillRect(0, 0, 3000, 4000); color = Color.BLACK; font = font.deriveFont(60f); for (y in 1..40) drawString("Gescannte Zeile Nummer $y mit etwas Text", 200, y * 95); dispose() } }
        val scan = withImage("scan.pdf") { CCITTFactory.createFromImage(it, bw) }
        assertEquals(0, PdfTools.compress(ctx, scan, out, PdfTools.Level.LIGHT))
        assertFailsWith<IllegalArgumentException> { tools.compress(scan, out, PdfTools.Level.LIGHT) }
    }

    /** Dasselbe Bild auf jeder Folie: nur auf der ersten ersetzt, stand es danach doppelt in der Datei. */
    @Test fun sharedImageShrinksEverywhere() {
        val f = File(tmp, "logo.pdf"); val rnd = java.util.Random(1)
        PDDocument().use { d ->
            val noise = BufferedImage(1500, 1500, BufferedImage.TYPE_INT_RGB).also { i -> for (y in 0 until 1500) for (x in 0 until 1500) i.setRGB(x, y, rnd.nextInt(0x1000000)) }
            val x = org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(d, noise)
            repeat(3) { val p = PDPage(PDRectangle.A4); d.addPage(p); PDPageContentStream(d, p).use { it.drawImage(x, 50f, 50f, 400f, 400f) } }
            d.save(f)
        }
        val out = File(tmp, "klein.pdf")
        assertEquals(1, PdfTools.compress(ctx, f, out, PdfTools.Level.STRONG))
        assertTrue(out.length() < f.length() / 3, "${f.length()} -> ${out.length()}")
    }

    /** Vorlesungsfolien liegen quer: zu zweit nebeneinander blieb das halbe Blatt leer, zu viert auch. */
    @Test fun landscapeSlidesFillTheSheet() {
        fun red(name: String, w: Float, h: Float) = File(tmp, name).also { f -> PDDocument().use { d ->
            repeat(4) { val p = PDPage(PDRectangle(w, h)); d.addPage(p); PDPageContentStream(d, p).use { cs -> cs.setNonStrokingColor(Color.RED); cs.addRect(0f, 0f, w, h); cs.fill() } }
            d.save(f)
        } }
        for ((f, want) in listOf(red("folien.pdf", 960f, 540f) to 0.7, red("hoch.pdf", 595f, 842f) to 0.85)) for (n in listOf(2, 4)) {
            val out = File(tmp, "n$n.pdf"); PdfTools.nUp(ctx, f, out, n)
            val i = shot(out); val part = red(i).toDouble() / (i.width * i.height)
            assertTrue(part > want, "${f.name}, $n pro Blatt: nur ${(part * 100).toInt()} % des Blatts genutzt (${i.width} × ${i.height})")
        }
    }

    /** Auswahl im Formular wieder leeren: der alte Wert blieb stehen. */
    @Test fun choiceCanBeEmptied() {
        val f = File(tmp, "formular.pdf").also { FormPdf.write(it) }; val a = File(tmp, "a.pdf"); val b = File(tmp, "b.pdf")
        fun value(x: File) = PdfTools.formFields(ctx, x).associate { it.name to it.value }
        PdfTools.fillForm(ctx, f, a, mapOf("studiengang" to "Informatik", "name" to "Muster"), false)
        assertEquals("Informatik", value(a)["studiengang"])
        PdfTools.fillForm(ctx, a, b, value(a) + ("studiengang" to "") + ("name" to ""), false)
        assertEquals("", value(b)["studiengang"]); assertEquals("", value(b)["name"])
    }

    @Test fun imagesBecomeUprightPages() {
        val quer = File(tmp, "quer.png").also { ImageIO.write(BufferedImage(800, 400, BufferedImage.TYPE_INT_RGB).apply { createGraphics().apply { color = Color.WHITE; fillRect(0, 0, 800, 400); color = Color.RED; fillRect(100, 100, 100, 100) } }, "png", it) }
        // dunkles Foto eines Blatts: im Dokument-Modus wird der Hintergrund weiß
        val foto = File(tmp, "foto.jpg").also { ImageIO.write(BufferedImage(600, 900, BufferedImage.TYPE_INT_RGB).apply { createGraphics().apply { color = Color(150, 145, 130); fillRect(0, 0, 600, 900); color = Color(60, 60, 70); fillRect(100, 100, 300, 40) } }, "jpg", it) }
        val out = File(tmp, "bilder.pdf"); tools.fromImages(listOf(quer, foto), out, true, false)
        PDDocument.load(out).use { d -> assertEquals(listOf(842, 595), d.pages.map { Math.round(it.mediaBox.width) }) }
        assertTrue(red(shot(out)) > 1000)
        tools.fromImages(listOf(foto), out, false, true)
        val i = shot(out); assertEquals(288, i.width); assertTrue(i.getRGB(20, 20) and 0xFF > 245, "Hintergrund weiß"); assertTrue(i.getRGB(80, 57) and 0xFF < 40, "Schrift dunkel")
        assertFailsWith<IllegalArgumentException> { tools.fromImages(listOf(pdf("kein-bild.pdf")), out, true, false) }
        assertTrue(ctx.cacheDir.listFiles()!!.none { it.name.startsWith("bilder") }, "Zwischenbilder aufgeräumt")
    }

    /** Eine gesperrte PDF lässt sich nicht öffnen und hinterlässt auch keine Kopie in der Ablage; entsperrt schon. */
    @Test fun lockedPdf() {
        val f = File(tmp, "gesperrt.pdf"); PdfTools.protect(ctx, pdf("offen.pdf"), f, "5€ für Käse", print = false, copy = false)
        val before = File(ctx.filesDir, "pdf").listFiles().orEmpty().size
        assertFailsWith<org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException> { DocSession.open(ctx, Store(ctx), f) }
        assertEquals(before, File(ctx.filesDir, "pdf").listFiles().orEmpty().size, "Kopie der gesperrten PDF bleibt liegen")
        val out = File(tmp, "entsperrt.pdf")
        assertEquals("Falsches Passwort", PdfTools.problem(assertFailsWith<Exception> { PdfTools.unlock(ctx, f, out, "falsch") }, unlock = true))
        PdfTools.unlock(ctx, f, out, "5€ für Käse"); val s = DocSession.open(ctx, Store(ctx), out); assertEquals(6, s.doc.layout.size); s.close()
        PDDocument.load(out).use { assertFalse(it.isEncrypted) }
    }

    /** Die Vorschau zeigt das Ergebnis des echten Werkzeugs; der Rahmen beim Beschneiden lässt sich ziehen. */
    @Test fun preview() {
        val f = annotated(); val p = ui { ToolPreview(ctx, f).apply { setSize(330, 430); make { { a, o -> PdfTools.nUp(ctx, a, o, 2); 0 } } } }
        fun paint() = ui { BufferedImage(330, 430, BufferedImage.TYPE_INT_RGB).also { p.paint(it.createGraphics()) } }
        fun until(ok: (BufferedImage) -> Boolean): BufferedImage { val end = System.currentTimeMillis() + 15_000; while (true) { val i = paint(); if (ok(i)) return i; check(System.currentTimeMillis() < end) { "Vorschau kommt nicht" }; Thread.sleep(50) } }
        until { red(it) > 5 }
        ui { p.close() }
        val c = ui { ToolPreview(ctx, f).apply { setSize(330, 430); crop = floatArrayOf(10f, 10f, 10f, 10f); update() } }
        val end = System.currentTimeMillis() + 15_000
        while (ui { BufferedImage(330, 430, BufferedImage.TYPE_INT_RGB).also { c.paint(it.createGraphics()) } }.let(::red) == 0) { check(System.currentTimeMillis() < end); Thread.sleep(50) }
        var got: FloatArray? = null
        // A4 in 318 × 418: Maßstab 418/842; linke Kante des Rahmens bei 10 mm
        val s = 418f / 841.89f; val x0 = (330 - 595.28f * s) / 2; val x = x0 + 10 * MM * s
        ui { c.onCrop = { got = it }; fun ev(id: Int, xx: Float) = c.dispatchEvent(MouseEvent(c, id, System.currentTimeMillis(), MouseEvent.BUTTON1_DOWN_MASK, Math.round(xx), 215, 1, false, MouseEvent.BUTTON1))
            ev(MouseEvent.MOUSE_PRESSED, x); ev(MouseEvent.MOUSE_DRAGGED, x0 + 40 * MM * s); ev(MouseEvent.MOUSE_RELEASED, x0 + 40 * MM * s); c.close() }
        assertEquals(40f, got!![0], 1.5f); assertEquals(10f, got[2])
    }
}
