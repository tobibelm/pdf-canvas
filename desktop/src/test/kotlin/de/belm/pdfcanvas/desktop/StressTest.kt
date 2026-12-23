package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Paper
import de.belm.pdfcanvas.Shape
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.TextKind
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.swing.SwingUtilities
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Zufällige Bedienfolgen und schwierige PDFs. */
class StressTest {
    private val tmp: File = Files.createTempDirectory("pdfc-st").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private fun <T> ui(f: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun pdf(name: String, pages: Int, make: (PDPage) -> Unit = {}): File = File(tmp, name).also { f ->
        PDDocument().use { d -> repeat(pages) { val p = PDPage(PDRectangle.A4); make(p); d.addPage(p)
            PDPageContentStream(d, p).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(p.cropBox.lowerLeftX + 72f, p.cropBox.lowerLeftY + 200f); cs.showText("Hallo Seite ${it + 1}"); cs.endText() } }; d.save(f) }
    }
    private fun view(s: DocSession, change: () -> Unit = {}) = ui { PageView(s.doc, PdfPages(s.shownPdf), s.imgDir) { change() }.apply { setSize(900, 700); shot(this) } }
    private fun shot(v: PageView) = BufferedImage(900, 700, BufferedImage.TYPE_INT_RGB).also { v.paint(it.createGraphics()) }
    private fun mouse(v: PageView, id: Int, x: Int, y: Int, mod: Int = 0) = v.dispatchEvent(MouseEvent(v, id, 0, mod, x, y, 1, false, MouseEvent.BUTTON1))
    private fun norm(d: DocState) = d.snapshot().apply { seen.clear() }.toJsonText(1L)

    @Test fun randomUse() {
        for (seed in 1..40) {
            val f = pdf("r$seed.pdf", 3) { it.cropBox = PDRectangle(0f, 0f, 595f - seed, 842f) }
            val s = DocSession.open(ctx, Store(ctx), f); val v = view(s) { s.edits++ }
            val r = Random(seed); val log = ArrayList<String>()
            val start = norm(s.doc)
            try {
                repeat(120) {
                    ui {
                        val x = r.nextInt(100, 800); val y = r.nextInt(50, 650)
                        when (val op = r.nextInt(24)) {
                            in 0..9 -> {
                                val t = PcTool.entries[r.nextInt(PcTool.entries.size)]; v.tool = t; v.shapeKind = Shape.entries[r.nextInt(Shape.entries.size)]; log.add("$t")
                                mouse(v, MouseEvent.MOUSE_PRESSED, x, y)
                                repeat(r.nextInt(6)) { mouse(v, MouseEvent.MOUSE_DRAGGED, x + r.nextInt(-90, 90), y + r.nextInt(-90, 90)) }
                                // mitten im Ziehen Rückgängig, Seite löschen … (Taste gedrückt, während die Maus noch unten ist)
                                if (r.nextInt(8) == 0) { log.add("undo beim Ziehen"); v.undo() }
                                mouse(v, MouseEvent.MOUSE_RELEASED, x + r.nextInt(-90, 90), y + r.nextInt(-90, 90))
                                if (v.edit != null) v.typeText("abc".take(r.nextInt(4)))
                            }
                            10 -> { log.add("undo"); v.undo() }
                            11 -> { log.add("redo"); v.redo() }
                            12 -> { log.add("insert"); v.insertText("x = ${r.nextInt(99)}", TextKind.FORMULA) }
                            13 -> { log.add("rotate"); PageOps.rotatePage(v, v.currentPage()) }
                            14 -> { log.add("blank"); PageOps.insertBlank(v, v.currentPage(), Paper.DEFAULT) }
                            15 -> { log.add("delete"); PageOps.deletePage(v, v.currentPage()) }
                            16 -> { log.add("move"); PageOps.movePage(v, v.currentPage(), r.nextInt(4)) }
                            17 -> { log.add("clear"); PageOps.clearPage(v, v.currentPage()) }
                            18 -> { log.add("margin"); PageOps.cycleMargin(v) }
                            19 -> { log.add("all+copy"); v.selectAll(); v.copySelection(cut = r.nextBoolean()) }
                            20 -> { log.add("paste"); if (v.edit == null) v.paste() }
                            21 -> { log.add("color"); v.selectAll(); v.recolorSelection(-0xffff01) }
                            22 -> { log.add("scroll"); v.scrollBy(0f, r.nextInt(-900, 900).toFloat()); v.zoomAt(if (r.nextBoolean()) 1.2f else 0.8f, 300f, 300f) }
                            else -> { log.add("save $op"); s.pending = v::putPending; s.saveNotes(); s.pending = null }
                        }
                        shot(v)
                    }
                }
                ui {
                    v.settle(); while (v.history.redo(s.doc) != null) Unit; val end = norm(s.doc)
                    var n = 0; while (v.history.undo(s.doc) != null) n++
                    val back = norm(s.doc)
                    // (Verlauf ist begrenzt: nur prüfen, wenn alles hineinpasste)
                    if (n < 50) assertEquals(start, back, "alles rückgängig ergibt nicht den Anfang")
                    while (v.history.redo(s.doc) != null) Unit
                    assertEquals(end, norm(s.doc), "alles wiederholt ergibt nicht das Ende")
                    s.saveNotes()
                }
                val end = norm(s.doc); s.close()
                val t = DocSession.open(ctx, Store(ctx), f)
                assertEquals(end, norm(t.doc), "nach dem Öffnen anders"); t.close()
            } catch (e: Throwable) { throw AssertionError("Lauf $seed: ${e.message?.take(300)}\n${log.takeLast(12)}", e) }
        }
    }

    /** Offenes Textfeld beim Drehen/Leeren/Löschen der Seite: der Text wird weder verdoppelt noch kommt er auf die geleerte Seite zurück. */
    @Test fun openTextAndPageActions() {
        val s = DocSession.open(ctx, Store(ctx), pdf("t.pdf", 2)); val v = view(s)
        val pg = s.doc.page(v.pid(0))
        fun edit() = ui { v.goToPage(0); v.tool = PcTool.TEXT; val b = pg.texts.single().bounds(); val x = v.sx(b.centerX(), 0).toInt(); val y = v.sy(b.centerY(), 0).toInt(); mouse(v, MouseEvent.MOUSE_PRESSED, x, y); mouse(v, MouseEvent.MOUSE_RELEASED, x, y); assertTrue(v.edit != null); v.typeText("!") }
        ui { v.insertText("Merke", TextKind.TEXT) }
        edit(); ui { PageOps.rotatePage(v, 0); v.commitText() }
        assertEquals(1, pg.texts.size, "verdoppelt: ${pg.texts.map { it.text }}"); assertTrue("!" in pg.texts[0].text)
        edit(); ui { PageOps.clearPage(v, 0); v.commitText() }
        assertEquals(0, pg.texts.size, "geleerte Seite")
    }

    /** Klick in den Rand der Drehung, versetzter Ausschnitt: das Zeichen liegt dort, wo es gezeichnet wird. */
    @Test fun charsMatchThePicture() {
        for ((n, make) in listOf<Pair<String, (PDPage) -> Unit>>("plain" to {}, "rot90" to { it.rotation = 90 }, "rot180" to { it.rotation = 180 }, "rot270" to { it.rotation = 270 },
            "crop" to { it.cropBox = PDRectangle(50f, 100f, 400f, 500f) }, "crop90" to { it.cropBox = PDRectangle(50f, 100f, 400f, 500f); it.rotation = 90 })) {
            val p = PdfPages(pdf("c-$n.pdf", 1, make)); val lock = java.util.concurrent.CountDownLatch(1); var cs = emptyList<Pair<Char, java.awt.geom.Rectangle2D.Float>>()
            p.chars(0) { cs = it; lock.countDown() }; lock.await()
            var img: BufferedImage? = null; while (img == null) { img = p.image(0, 2f) {}; Thread.sleep(20) }
            val r = cs.first { it.first == 'H' }.second
            var dark = 0
            for (y in (r.y * 2).toInt()..((r.y + r.height) * 2).toInt()) for (x in (r.x * 2).toInt()..((r.x + r.width) * 2).toInt())
                if (x in 0 until img.width && y in 0 until img.height && img.getRGB(x, y) and 0xFF < 120) dark++
            assertTrue(dark > 20, "$n: H bei $r, dort nur $dark dunkle Punkte (Seite ${p.sizes[0]})")
            p.close()
        }
    }

    /** Der übliche Fall (Text steht aufrecht da) bekommt genau die Lage, die PDFBox selbst angibt – auch auf gedrehten Seiten. */
    @Test fun uprightTextKeepsItsPlace() {
        for (rot in listOf(0, 90, 180, 270)) {
            val f = File(tmp, "u$rot.pdf")
            PDDocument().use { d -> val p = PDPage(PDRectangle.A4).apply { rotation = rot; cropBox = PDRectangle(20f, 30f, 500f, 700f) }; d.addPage(p)
                PDPageContentStream(d, p).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.setTextMatrix(org.apache.pdfbox.util.Matrix.getRotateInstance(Math.toRadians(rot.toDouble()), 250f, 350f)); cs.showText("Hallo"); cs.endText() }; d.save(f) }
            var n = 0
            PDDocument.load(f).use { d -> object : org.apache.pdfbox.text.PDFTextStripper() {
                override fun writeString(text: String?, pos: MutableList<org.apache.pdfbox.text.TextPosition>) { for (t in pos) { n++
                    val r = de.belm.pdfcanvas.displayRect(t, 10f, 3f)!!
                    val want = floatArrayOf(t.xDirAdj, t.yDirAdj - 10f, t.xDirAdj + t.widthDirAdj, t.yDirAdj + 3f)
                    for (k in 0..3) assertEquals(want[k], r[k], 0.05f, "Drehung $rot, ${t.unicode}") } }
            }.getText(d) }
            assertEquals(5, n)
        }
    }

    @Test fun strongZoomStaysSharpAndSmall() {
        val p = PdfPages(pdf("z.pdf", 30)); val before = System.nanoTime()
        for (i in 0 until 6) { var img: BufferedImage? = null; while (img == null) { img = p.image(i, 16f) {}; Thread.sleep(10) }; assertTrue(img.width > 1000, "Seite $i leer"); assertTrue(img.width.toLong() * img.height < 40_000_000, "${img.width}x${img.height}") }
        println("Zoom ${(System.nanoTime() - before) / 1_000_000} ms"); p.close()
    }

    @Test fun badFiles() {
        val out = StringBuilder()
        fun tryOpen(f: File) = runCatching { DocSession.open(ctx, Store(ctx), f).also { view(it) }.close() }.exceptionOrNull().also { out.append("${f.name}: ${it?.javaClass?.simpleName} ${it?.message}\n") }
        tryOpen(File(tmp, "leer.pdf").apply { writeText("") }); tryOpen(File(tmp, "text.pdf").apply { writeText("kein PDF") })
        val ok = pdf("ok.pdf", 5); tryOpen(File(tmp, "halb.pdf").apply { writeBytes(ok.readBytes().let { it.copyOf(it.size / 2) }) })
        for ((n, user) in listOf("nur-rechte.pdf" to "", "passwort.pdf" to "geheim")) PDDocument.load(ok).use { d ->
            d.protect(org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy("owner", user, org.apache.pdfbox.pdmodel.encryption.AccessPermission()).apply { encryptionKeyLength = 128 }); d.save(File(tmp, n)) }
        val rights = tryOpen(File(tmp, "nur-rechte.pdf")); tryOpen(File(tmp, "passwort.pdf"))
        PDDocument().use { it.save(File(tmp, "keine-seiten.pdf")) }; tryOpen(File(tmp, "keine-seiten.pdf"))
        println(out); assertEquals(null, rights, "PDF nur mit Rechte-Schutz")
    }

    @Test fun bigDocument() {
        val f = pdf("gross.pdf", 600); val t0 = System.nanoTime()
        val s = DocSession.open(ctx, Store(ctx), f); val v = view(s); val t1 = System.nanoTime()
        ui { repeat(300) { v.scrollBy(0f, 1500f); shot(v) } }; val t2 = System.nanoTime()
        println("600 Seiten: öffnen ${(t1 - t0) / 1_000_000} ms, 300x blättern ${(t2 - t1) / 1_000_000} ms"); s.close()
    }
}
