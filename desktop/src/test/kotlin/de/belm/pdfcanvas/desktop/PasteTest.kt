package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.TextKind
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.awt.Color
import java.awt.Image
import java.awt.Point
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Strg+V und Hineinziehen: es zählt das zuletzt Kopierte, Bilder landen richtig herum und an der richtigen Stelle. */
class PasteTest {
    private val tmp = Files.createTempDirectory("paste").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
    private val w = ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { setSize(1200, 900); pack(); setSize(1200, 900); validate() } }
    private fun pdf(name: String) = File(tmp, name).also { f -> PDDocument().use { d -> repeat(2) { d.addPage(PDPage()) }; d.save(f) } }
    private fun open(name: String) = ui { w.open(pdf(name)); w.cur!! }.also { paint() }
    private fun paint() = ui { w.validate(); w.docs.forEach { it.view.resized() }; w.rootPane.paint(BufferedImage(1200, 900, BufferedImage.TYPE_INT_RGB).createGraphics()) }
    private fun page(d: OpenDoc) = d.session.doc.page(d.session.doc.layout[0].id)
    private fun clip(f: DataFlavor, v: Any) = Clip.board!!.setContents(object : Transferable {
        override fun getTransferDataFlavors() = arrayOf(f)
        override fun isDataFlavorSupported(x: DataFlavor) = x == f
        override fun getTransferData(x: DataFlavor) = v
    }, null)
    private fun img(w: Int, h: Int) = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { it.createGraphics().apply { color = Color.RED; fillRect(0, 0, w / 2, h) } }

    @AfterTest fun end() = ui { w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() }

    @Test fun theLastCopyWins() {
        val d = open("a.pdf"); val pg = page(d)
        ui { d.view.insertText("Notiz", TextKind.TEXT); d.view.selectAll(); d.view.copySelection(); w.paste() }
        assertEquals(listOf("Notiz", "Notiz"), pg.texts.map { it.text }, "eigene Notizen")
        assertEquals("Notiz", Clip.text(Clip.get()!!), "Text auch für andere Programme")
        // danach in einem anderen Programm kopiert: Text, dann ein Bildschirmfoto
        Clip.board!!.setContents(StringSelection("aus Word\r\nzweite Zeile"), null); ui { w.paste() }
        assertEquals("aus Word\nzweite Zeile", pg.texts.last().text); assertEquals(1, d.view.selection!!.texts.size)
        clip(DataFlavor.imageFlavor, img(300, 200)); ui { w.paste() }
        val im = pg.images.single(); assertEquals(225f, im.w, 1f, "Originalgröße bei 96 dpi"); assertEquals(150f, im.h, 1f)
        val f = File(d.session.imgDir, im.file); assertTrue(f.name.endsWith(".png")); assertEquals(300, ImageIO.read(f).width)
        // wieder eigene Notizen kopiert: jetzt gelten die (auch ohne Text darin)
        ui { d.view.clearSelection(); d.view.selectAll(); d.view.copySelection() }; val n = pg.images.size; ui { w.paste() }; assertEquals(2 * n, pg.images.size)
        // beim Tippen: an die Schreibmarke
        Clip.board!!.setContents(StringSelection("XY"), null); val texts = pg.texts.size
        ui { d.view.goToPage(1); w.setTool(PcTool.TEXT) }
        ui { d.view.dispatchEvent(java.awt.event.MouseEvent(d.view, java.awt.event.MouseEvent.MOUSE_PRESSED, 0L, 0, 600, 400, 1, false, 1)) }
        assertTrue(d.view.edit != null); ui { w.paste(); w.paste(); d.view.commitText() }; assertEquals(texts, pg.texts.size)
        assertEquals("XYXY", d.session.doc.page(d.session.doc.layout[1].id).texts.single().text)
    }

    @Test fun longTextWrapsInsideThePage() {
        val d = open("a.pdf"); Clip.board!!.setContents(StringSelection("Wort ".repeat(120)), null); ui { w.paste() }
        val b = page(d).texts.single().bounds(); assertTrue(b.left >= 0f && b.right <= 612f && b.height() > 40f, "$b")
    }

    @Test fun droppedFilesAndPictures() {
        val a = open("a.pdf"); val b = open("b.pdf"); ui { w.select(a); w.split() }; paint()
        // Foto rechts losgelassen: landet dort, wird bedient; die PDF daneben geht als Tab auf
        val photo = File(tmp, "foto.png").also { ImageIO.write(img(120, 90), "png", it) }
        val p = ui { SwingUtilities.convertPoint(b.view, Point(b.view.sx(300f, 0).toInt(), b.view.sy(200f, 0).toInt()), w.stage) }
        val c = pdf("c.pdf"); ui { w.dropAt(listOf(photo, c), null, p) }; ui { }
        val im = page(b).images.single(); assertEquals(300f, im.x + im.w / 2, 2f); assertEquals(200f, im.y + im.h / 2, 2f); assertEquals(0, page(a).images.size)
        assertEquals(3, w.docs.size); assertEquals("c.pdf", w.cur!!.name); assertTrue(photo.exists() && c.exists())
        // ein Bild direkt aus dem Browser
        ui { w.dropAt(emptyList(), img(80, 80), Point(200, 400)) }; assertEquals(1, page(a).images.size)
    }

    /** Stehendes Handyfoto: liegt in der Datei auf der Seite, EXIF sagt „90° drehen“. */
    @Test fun phonePhotosStandUpright() {
        val raw = Pics.jpeg(img(60, 40))   // links rot, rechts schwarz
        fun withExif(o: Int): ByteArray {
            val tiff = byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, o.toByte(), 0, 0, 0, 0, 0, 0)
            val seg = "Exif".toByteArray() + byteArrayOf(0, 0) + tiff
            return raw.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, (seg.size + 2).toByte()) + seg + raw.copyOfRange(2, raw.size)
        }
        val dir = File(tmp, "img").apply { mkdirs() }
        fun red(b: BufferedImage, x: Int, y: Int) = Color(b.getRGB(x, y)).let { it.red > 150 && it.green < 90 }
        // o → wo das Rote (links) danach liegt
        for ((o, spot) in listOf(1 to (5 to 20), 2 to (55 to 20), 3 to (55 to 20), 4 to (5 to 20), 5 to (20 to 5), 6 to (20 to 5), 7 to (20 to 55), 8 to (20 to 55))) {
            assertEquals(o, Pics.exif(withExif(o)))
            val f = File(tmp, "f$o.jpg").also { it.writeBytes(withExif(o)) }; val pic = Pics.add(f, dir)!!; val out = ImageIO.read(File(dir, pic.name))
            assertEquals(if (o >= 5) 40 to 60 else 60 to 40, out.width to out.height, "Lage $o"); assertEquals(pic.w, out.width)
            assertTrue(red(out, spot.first, spot.second), "Lage $o"); assertTrue(!red(out, out.width - 1 - spot.first, out.height - 1 - spot.second) || spot.first == 20 && out.width == 40 && !red(out, 20, out.height - 1 - spot.second), "Lage $o")
        }
        assertEquals(1, Pics.exif(raw)); assertEquals(1, Pics.exif(byteArrayOf(1, 2, 3)))
        // falsche Endung: zählt der Inhalt; großes Foto: höchstens 2400 px
        val fake = File(tmp, "bild.jpg").also { ImageIO.write(img(30, 30), "png", it) }; assertTrue(Pics.add(fake, dir)!!.name.endsWith(".png"))
        val big = File(tmp, "gross.jpg").also { it.writeBytes(Pics.jpeg(img(6000, 3000))) }; assertEquals(2400 to 1200, Pics.add(big, dir)!!.let { it.w to it.h })
        assertEquals(null, Pics.add(File(tmp, "kein.png").also { it.writeText("nix") }, dir))
        // „durchsichtiges“ Bild, das keins sein soll
        val clear = BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB).also { it.setRGB(1, 1, 0x00FF0000) }; assertEquals(0xFFFF0000.toInt(), Pics.plain(clear as Image).getRGB(1, 1))
    }
}
