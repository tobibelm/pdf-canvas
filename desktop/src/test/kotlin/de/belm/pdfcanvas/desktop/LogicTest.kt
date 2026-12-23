package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.swing.JFrame
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Bedienung 2026-12-22: Eingefügtes liegt sichtbar, auf der Seite und nicht aufeinander; Eingaben tun, was dasteht. */
class LogicTest {
    private val tmp: File = Files.createTempDirectory("pdfc-l").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private fun <T> ui(f: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(f) }; return r!!.getOrThrow() }

    private fun view(): Pair<DocState, PageView> {
        val f = File(tmp, "l.pdf"); PDDocument().use { d -> repeat(3) { d.addPage(PDPage()) }; d.save(f) }
        val s = DocSession.open(ctx, Store(ctx), f)
        return s.doc to ui {
            PageView(s.doc, PdfPages(s.shownPdf), s.imgDir) {}.apply { setSize(900, 700); paint(BufferedImage(900, 700, BufferedImage.TYPE_INT_RGB).createGraphics()) }
        }
    }

    @Test fun insertedResultsDoNotCoverEachOther() {
        val (d, v) = view()
        ui { repeat(4) { v.insertText("2 + 2 = 4", TextKind.TEXT) } }
        val b = d.page(v.pid(0)).texts.map { it.bounds() }
        assertEquals(4, b.size)
        for (i in b.indices) for (j in 0 until i) assertTrue(b[i].top >= b[j].bottom || b[j].top >= b[i].bottom, "$i über $j")
    }

    @Test fun wideInsertStaysOnThePage() {
        val (d, v) = view()
        ui { v.zoomAt(3f, 900f, 350f); v.insertText("Breit ".repeat(8).trim(), TextKind.TEXT) }
        val b = d.page(v.pid(v.currentPage())).texts.single().bounds()
        assertTrue(b.right <= v.pageW(0) + 0.5f && b.left >= -0.5f, "$b")
    }

    @Test fun pasteIsVisibleAndNotStacked() {
        val (d, v) = view()
        ui {
            d.page(v.pid(0)).strokes.add(Stroke(Tool.PEN, -16777216).apply { add(20f, 20f, 1f); add(60f, 40f, 1f) })
            v.goToPage(0); v.selectAll(); v.copySelection()
            v.goToPage(2); v.paste(); v.paste()
        }
        val st = d.page(v.pid(2)).strokes
        assertEquals(2, st.size)
        assertTrue(st[0].minX != st[1].minX, "zweimal genau aufeinander")
        for (s in st) assertTrue(v.sy(s.minY, 2) in 0f..700f && v.sx(s.minX, 2) in 0f..900f, "nicht im Bild")
        assertEquals(PcTool.LASSO, v.tool)
    }

    @Test fun eraserRemovesTextLikeTheApp() {
        val (d, v) = view()
        ui { v.insertText("weg", TextKind.TEXT) }
        val b = d.page(v.pid(0)).texts.single().bounds()
        ui {
            v.tool = PcTool.ERASER
            val x = v.sx(b.centerX(), 0).toInt(); val y = v.sy(b.centerY(), 0).toInt()
            for (t in listOf(java.awt.event.MouseEvent.MOUSE_PRESSED, java.awt.event.MouseEvent.MOUSE_RELEASED))
                v.dispatchEvent(java.awt.event.MouseEvent(v, t, 0, 0, x, y, 1, false, java.awt.event.MouseEvent.BUTTON1))
        }
        assertEquals(0, d.page(v.pid(0)).texts.size)
        ui { v.undo() }
        assertEquals(1, d.page(v.pid(0)).texts.size)
    }

    @Test fun pastedTextIsTyped() {
        val (d, v) = view()
        ui { v.beginTextWith(TextKind.TEXT, ""); v.typeText("eins\r\nzwei\u0007"); v.commitText() }
        assertEquals("eins\nzwei", d.page(v.pid(0)).texts.single().text)
    }

    /** „Auf Seite“ nimmt die Rechnung, die im Feld steht – nicht die vorige; ohne Dokument sagt es das. */
    @Test fun calcPutsWhatIsShown() {
        val got = ArrayList<String>(); var open = true
        val c = try { ui { CalcWindow(JFrame(), ctx, { if (open) got.add(it); open }) } } catch (_: java.awt.HeadlessException) { return }
        fun input() = generateSequence(listOf<java.awt.Component>(c.contentPane)) { l -> l.flatMap { (it as? java.awt.Container)?.components?.toList().orEmpty() }.ifEmpty { null } }.flatten().filterIsInstance<javax.swing.JTextField>().first()
        ui { c.calc("1+1"); input().text = "2+3"; c.toPage() }
        assertEquals(listOf("2+3 = 5"), got)
        open = false
        ui { c.toPage() }
        assertEquals(1, got.size)
    }
}
