package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.FormatExport
import de.belm.pdfcanvas.GraphFn
import de.belm.pdfcanvas.GraphSpec
import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.MM
import de.belm.pdfcanvas.Paper
import de.belm.pdfcanvas.Shape
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FeaturesTest {
    private val tmp: File = Files.createTempDirectory("pdfc-f").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }

    private fun session(pages: Int = 2): DocSession {
        val f = File(tmp, "f.pdf")
        PDDocument().use { d ->
            repeat(pages) {
                val p = PDPage(); d.addPage(p)
                PDPageContentStream(d, p).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(72f, 700f); cs.showText("Ohmsches Gesetz Seite ${it + 1}"); cs.endText() }
            }
            d.save(f)
        }
        return DocSession.open(ctx, Store(ctx), f)
    }

    private fun ui(b: () -> Unit) = SwingUtilities.invokeAndWait(b)
    private lateinit var v: PageView
    private fun view(s: DocSession): PageView { ui { v = PageView(s.doc, PdfPages(s.shownPdf), s.imgDir) { }; v.setSize(900, 1200); v.fitWidth() }; return v }
    /** Seiten-Punkt → Bildschirm (Seite 0). */
    private fun at(x: Float, y: Float) = v.sx(x, 0).toInt() to v.sy(y, 0).toInt()
    private fun mouse(id: Int, x: Float, y: Float, shift: Boolean = false, ctrl: Boolean = false) {
        val (sx, sy) = at(x, y)
        val mods = (if (shift) MouseEvent.SHIFT_DOWN_MASK else 0) or (if (ctrl) MouseEvent.CTRL_DOWN_MASK else 0)
        ui { v.dispatchEvent(MouseEvent(v, id, System.currentTimeMillis(), mods, sx, sy, 1, false, MouseEvent.BUTTON1)) }
    }
    private fun drag(x0: Float, y0: Float, x1: Float, y1: Float, shift: Boolean = false) {
        mouse(MouseEvent.MOUSE_PRESSED, x0, y0); for (k in 1..10) mouse(MouseEvent.MOUSE_DRAGGED, x0 + (x1 - x0) * k / 10, y0 + (y1 - y0) * k / 10, shift); mouse(MouseEvent.MOUSE_RELEASED, x1, y1)
    }

    @Test fun shapesLassoAndUndo() {
        val s = session(); view(s)
        ui { v.tool = PcTool.SHAPE; v.shapeKind = Shape.RECT; v.shapeFill = 0x400000FF }
        drag(100f, 100f, 200f, 160f)
        ui { v.shapeKind = Shape.ARROW }
        drag(100f, 300f, 250f, 320f, shift = true)          // eingerastet: waagerecht
        ui { v.shapeKind = Shape.RESISTOR }
        drag(300f, 400f, 400f, 400f)
        val st = s.doc.page(0).strokes
        assertEquals(listOf(Shape.RECT, Shape.ARROW, Shape.RESISTOR), st.map { it.shape })
        assertEquals(0x400000FF, st[0].fill)
        assertEquals(st[1].y(0), st[1].y(1), 0.01f)

        // Lasso um Rechteck und Pfeil: verschieben um 50/20
        ui { v.tool = PcTool.LASSO }
        mouse(MouseEvent.MOUSE_PRESSED, 80f, 80f)
        listOf(270f to 80f, 270f to 340f, 80f to 340f, 80f to 81f).forEach { (x, y) -> mouse(MouseEvent.MOUSE_DRAGGED, x, y) }
        mouse(MouseEvent.MOUSE_RELEASED, 80f, 81f)
        val sel = v.selection!!
        assertEquals(2, sel.strokes.size)
        val x0 = st[0].minX
        drag(150f, 130f, 200f, 150f)
        assertEquals(x0 + 50f, s.doc.page(0).strokes[0].minX, 0.6f)
        // Ecke ziehen = skalieren
        val b = v.selection!!.bounds()!!
        drag(b.x + b.width + 3f, b.y + b.height + 3f, b.x + b.width * 2 + 3f, b.y + b.height * 2 + 3f)
        assertTrue(s.doc.page(0).strokes[0].maxX - s.doc.page(0).strokes[0].minX > 150f, "doppelt so groß")
        // kopieren + einfügen, umfärben, löschen, rückgängig
        ui { v.copySelection(); v.paste() }
        assertEquals(5, s.doc.page(0).strokes.size)
        ui { v.recolorSelection(0xFFD32F2F.toInt()) }
        assertEquals(2, s.doc.page(0).strokes.count { (it.color and 0xFFFFFF) == 0xD32F2F })
        ui { v.deleteSelection() }
        assertEquals(3, s.doc.page(0).strokes.size)
        ui { v.undo(); v.undo() }
        assertEquals(5, s.doc.page(0).strokes.size)
    }

    @Test fun underlineAndTape() {
        val s = session(); view(s)
        ui { v.tool = PcTool.HILITE; v.hiliteKind = Highlight.HL_UNDER }
        mouse(MouseEvent.MOUSE_PRESSED, 75f, 87f); Thread.sleep(1500); mouse(MouseEvent.MOUSE_RELEASED, 75f, 87f)
        drag(75f, 87f, 160f, 87f)
        val h = s.doc.page(0).highlights.single()
        assertEquals(Highlight.HL_UNDER, h.kind); assertEquals(0xFFD32F2F.toInt(), h.color); assertTrue(h.text.startsWith("Ohm"), h.text)
        // Abdeckband darüber, Strg+Klick deckt auf (nur Anzeige)
        ui { v.tool = PcTool.TAPE }
        drag(70f, 85f, 200f, 85f)
        val t = s.doc.page(0).strokes.single()
        assertEquals(Tool.TAPE, t.tool); assertEquals(2, t.n)
        mouse(MouseEvent.MOUSE_PRESSED, 120f, 85f, ctrl = true); mouse(MouseEvent.MOUSE_RELEASED, 120f, 85f, ctrl = true)
        assertTrue(t in Ink2D.tapeOpen)
        assertEquals(1, s.doc.page(0).strokes.size, "Strg+Klick zeichnet nichts")
    }

    @Test fun marginsAndPages() {
        val s = session(3); view(s)
        ui { PageOps.cycleMargin(v) }
        assertEquals(90f * MM, s.doc.page(v.pid(0)).marginPt, 0.01f)
        // Notiz im Rand: Rand lässt sich nicht unter sie verkleinern
        ui { s.doc.page(v.pid(0)).strokes.add(de.belm.pdfcanvas.Stroke(Tool.PEN, -16777216).apply { add(650f, 100f, 1f); add(680f, 120f, 1f) }) }
        var msg = ""
        ui { msg = PageOps.setMargins(v, listOf(0), 0f, 0f, 0f, 0f, null) }
        assertTrue(msg.isNotEmpty()); assertTrue(s.doc.page(v.pid(0)).marginPt >= 680f - 612f)
        ui { PageOps.insertBlank(v, 0, Paper.DEFAULT.copy(pattern = de.belm.pdfcanvas.Pattern.LINES)) }
        assertEquals(4, s.doc.layout.size); assertTrue(s.doc.layout[1].blank)
        ui { PageOps.movePage(v, 1, 3) }
        assertTrue(s.doc.layout[3].blank)
        ui { PageOps.rotatePage(v, 1) }
        assertEquals(90, s.doc.layout[1].rot)
        ui { PageOps.deletePage(v, 3) }
        assertEquals(3, s.doc.layout.size)
        ui { repeat(3) { v.undo() } }
        assertEquals(4, s.doc.layout.size); assertTrue(s.doc.layout[1].blank)
        // speichern + wieder öffnen: alles bleibt (gleiches Format wie die App)
        val before = s.doc.snapshot().toJsonText(1)
        s.savePdf()
        val c2 = Context(File(tmp, "other"))
        assertEquals(before, DocSession.open(c2, Store(c2), s.target).doc.snapshot().toJsonText(1))
        // Bild auf einer gedrehten Seite zeichnen
        val img = BufferedImage(900, 1200, BufferedImage.TYPE_INT_RGB)
        ui { v.goToPage(0); v.paint(img.createGraphics()) }; Thread.sleep(1500); ui { v.paint(img.createGraphics()) }
        ImageIO.write(img, "png", File("build/pages-shot.png"))
    }

    @Test fun imageGraphExportVersions() {
        val s = session(); view(s)
        val png = File(tmp, "bild.png")
        ImageIO.write(BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB).apply { createGraphics().apply { color = java.awt.Color.RED; fillRect(0, 0, 40, 20) } }, "png", png)
        var ok = false
        ui { ok = v.insertImage(png) }
        assertTrue(ok)
        val im = s.doc.page(0).images.single()
        assertTrue(File(s.imgDir, im.file).exists())
        val g = GraphSpec(listOf(GraphFn("sin(x)", 0xFF0D33BF.toInt())), -5.0, 5.0, -2.0, 2.0, BooleanArray(4) { it != 2 }, false).toJson()
        ui { v.insertText(g, TextKind.GRAPH) }
        assertEquals(TextKind.GRAPH, s.doc.page(0).texts.single().kind)
        ui { s.doc.page(0).strokes.add(de.belm.pdfcanvas.Stroke(Tool.PEN, -16777216).apply { add(100f, 500f, 1f); add(200f, 520f, 1f) }) }
        s.saveNotes()
        // Export: jedes Format schreibt eine lesbare Datei
        val pdf = Features.exportTemp(ctx, s, Features.Variant.BURNED)
        PDDocument.load(pdf).use { assertEquals(2, it.numberOfPages) }
        val ed = Features.exportTemp(ctx, s, Features.Variant.EDITABLE)
        PDDocument.load(ed).use { d -> assertTrue(d.getPage(0).annotations.isNotEmpty(), "Anmerkungen") }
        val imgs = Features.renderPages(ctx, pdf, false, 72f)
        assertEquals(2, imgs.size)
        for ((name, write) in listOf<Pair<String, (java.io.OutputStream) -> Unit>>(
            "docx" to { FormatExport.writeDocx(it, "t", emptyList(), imgs) }, "odt" to { FormatExport.writeOdt(it, "t", emptyList(), imgs) },
            "html" to { FormatExport.writeHtml(it, "t", FormatExport.pageTexts(ctx, pdf), null) }, "txt" to { FormatExport.writeTxt(it, "t", FormatExport.pageTexts(ctx, pdf)) })) {
            val f = File(tmp, "out.$name"); f.outputStream().use(write)
            assertTrue(f.length() > 100, name)
        }
        assertTrue(File(tmp, "out.txt").readText().contains("Ohmsches Gesetz"))
        assertTrue(Features.markdown(s.doc, "t").contains("Graph: sin(x)"))
        // Fassung wiederherstellen bekommt einen neuen Stempel (sonst hielte der Abgleich sie für alt)
        s.store.backupInk(s.sha)
        ui { s.doc.page(0).texts.clear() }
        val stampBefore = s.saveNotes()
        val v0 = s.store.versions(s.sha).first().second
        val oldStamp = de.belm.pdfcanvas.inkSavedIn(v0.readText())
        assertTrue(oldStamp < stampBefore)
        val d = DocState.fromJson(org.json.JSONObject(v0.readText()), s.pageCount)
        s.store.backupInk(s.sha); s.store.saveInk(d.toJsonText(s.nextStamp()), s.sha); s.reload()
        assertEquals(1, s.doc.page(0).texts.size)
        assertTrue(s.store.inkSavedAt(s.sha) > stampBefore)
    }
}
