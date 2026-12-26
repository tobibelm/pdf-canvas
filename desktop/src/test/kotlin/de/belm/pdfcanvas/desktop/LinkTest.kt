package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.CharBox
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.PageLink
import de.belm.pdfcanvas.PageRef
import de.belm.pdfcanvas.PdfExporter
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary
import org.apache.pdfbox.pdmodel.PDDestinationNameTreeNode
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.interactive.action.PDAction
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import java.awt.Cursor
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Links mit der Maus: die der PDF (Inhaltsverzeichnis, Webseiten) und die am Tablet angelegten. */
class LinkTest {
    private val tmp = Files.createTempDirectory("links").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.setMode(it, "de"); Fonts.init(it) }
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
    private val web = ArrayList<String>()
    private val w = ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { openWeb = { web.add(it) }; pack(); setSize(1200, 900); validate() } }
    @AfterTest fun end() = ui { w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() }

    /** Drei Seiten: Links auf Seite 3 (Mitte), ins Web, auf ein Programm und ein aus der App exportierter; Seite 2 steht um [turn] Grad gedreht. */
    private fun pdf(name: String, turn: Int = 90) = File(tmp, name).also { f ->
        PDDocument().use { d ->
            repeat(3) { d.addPage(PDPage()) }
            fun text(p: Int, y: Float, t: String) = PDPageContentStream(d, d.getPage(p), PDPageContentStream.AppendMode.APPEND, false).use { c -> c.beginText(); c.setFont(PDType1Font.HELVETICA, 14f); c.newLineAtOffset(72f, y); c.showText(t); c.endText() }
            fun link(p: Int, y: Float, t: String, act: PDAction, nm: String? = null) { text(p, y, t)
                d.getPage(p).annotations.add(PDAnnotationLink().apply { rectangle = PDRectangle(70f, y - 4f, 200f, 18f); action = act; annotationName = nm }) }
            d.documentCatalog.names = PDDocumentNameDictionary(d.documentCatalog).apply { dests = PDDestinationNameTreeNode().apply {
                names = mapOf("kap2" to PDPageXYZDestination().apply { page = d.getPage(2); left = 72; top = 400 }) } }
            link(0, 700f, "Kapitel zwei", PDActionGoTo().apply { destination = PDNamedDestination("kap2") })
            link(0, 600f, "Webseite", PDActionURI().apply { uri = "https://example.org/a b" })
            link(0, 500f, "Programm", PDActionURI().apply { uri = "file:///C:/Windows/notepad.exe" })
            link(0, 400f, "Exportiert", PDActionURI().apply { uri = "https://example.org/alt" }, PdfExporter.LINK_PREFIX + "0-0")
            for (y in 60..740 step 16) text(2, y.toFloat(), "Wort an Wort steht hier auf der dritten Seite, damit jeder Klick darauf Text trifft")
            link(1, 300f, "Quer", PDActionGoTo().apply { destination = PDPageXYZDestination().apply { page = d.getPage(0); left = 0; top = 792 } })
            d.getPage(1).rotation = turn
            d.save(f)
        }
    }
    private fun open(f: File = pdf("a.pdf")): OpenDoc = ui { w.open(f); w.cur!! }.also { paint() }
    private fun paint(im: BufferedImage = BufferedImage(1200, 900, BufferedImage.TYPE_INT_RGB)) = im.also { ui { w.validate(); w.docs.forEach { it.view.resized() }; w.rootPane.paint(it.createGraphics()) } }
    private fun OpenDoc.page(i: Int = 0) = session.doc.page(session.doc.layout[i].id)
    private fun chars(v: PageView, p: Int): List<CharBox> { var cs = emptyList<CharBox>(); val l = CountDownLatch(1); ui { v.pageChars(p) { cs = it; l.countDown() } }; assertTrue(l.await(10, TimeUnit.SECONDS)); return cs }
    /** Mitte des ersten Zeichens von [s] auf Seite [p]. */
    private fun at(v: PageView, s: String, p: Int = 0): Pair<Float, Float> { val cs = chars(v, p); return cs[String(CharArray(cs.size) { cs[it].ch }).indexOf(s)].let { (it.x0 + it.x1) / 2 to (it.y0 + it.y1) / 2 } }
    private fun ev(v: PageView, id: Int, x: Float, y: Float, p: Int = 0, clicks: Int = 1) =
        v.dispatchEvent(MouseEvent(v, id, System.currentTimeMillis(), 0, Math.round(v.sx(x, p)), Math.round(v.sy(y, p)), clicks, false, if (id == MouseEvent.MOUSE_MOVED) 0 else 1))
    private fun click(v: PageView, at: Pair<Float, Float>, p: Int = 0, n: Int = 1) = ui { for (k in 1..n) { ev(v, MouseEvent.MOUSE_PRESSED, at.first, at.second, p, k); ev(v, MouseEvent.MOUSE_RELEASED, at.first, at.second, p, k) } }
    private fun drag(v: PageView, x0: Float, y0: Float, x1: Float, y1: Float) = ui { ev(v, MouseEvent.MOUSE_PRESSED, x0, y0); for (k in 1..8) ev(v, MouseEvent.MOUSE_DRAGGED, x0 + (x1 - x0) * k / 8, y0 + (y1 - y0) * k / 8); ev(v, MouseEvent.MOUSE_RELEASED, x1, y1) }
    /** Maus dorthin bewegen, bis die Links der Seite gelesen sind. */
    private fun hover(v: PageView, at: Pair<Float, Float>, p: Int = 0) {
        val end = System.nanoTime() + 10_000_000_000
        while (!ui { ev(v, MouseEvent.MOUSE_MOVED, at.first, at.second, p); v.cursor.type == Cursor.HAND_CURSOR }) { assertTrue(System.nanoTime() < end, "kein Link bei $at"); Thread.sleep(20) }
    }
    private fun pen(x0: Float, y0: Float, x1: Float, y1: Float) = Stroke(Tool.PEN, 0xFF0D33BF.toInt()).apply { add(x0, y0, 1.4f); add(x1, y1, 1.4f) }

    @Test fun clickJumpsAndAltLeftReturns() {
        val v = open().view; ui { v.scrollBy(0f, 30f) }; val was = ui { v.ly(0f, 0) }; val k = at(v, "Kapitel")
        hover(v, k); assertEquals("Seite 3", ui { v.toolTipText })
        click(v, k, n = 2)
        // die Stelle auf der Seite, nicht nur die Seite; der zweite Klick des Doppelklicks trifft dort nichts mehr
        assertEquals(2, ui { v.currentPage() }); assertTrue(ui { v.sy(392f, 2) } in 0f..200f, "${ui { v.sy(392f, 2) }}"); assertNull(ui { v.marked })
        val left = KeyEvent(v, KeyEvent.KEY_PRESSED, 0, InputEvent.ALT_DOWN_MASK, KeyEvent.VK_LEFT, KeyEvent.CHAR_UNDEFINED); val y = ui { v.ly(0f, 2) }
        ui { v.keyListeners.forEach { it.keyPressed(left) } }; assertFalse(left.isConsumed, "gehört dem Menü"); assertEquals(y, ui { v.ly(0f, 2) })
        assertTrue(ui { v.jumpBack() }); assertEquals(0, ui { v.currentPage() }); assertEquals(was, ui { v.ly(0f, 0) }, 0.5f)
        assertFalse(ui { v.jumpBack() })
        // ziehen wählt weiter Text
        hover(v, k); drag(v, k.first - 4f, k.second, k.first + 45f, k.second)
        assertEquals("Kapitel", ui { v.marked?.text }); assertEquals(0, ui { v.currentPage() })
    }

    @Test fun clickThatEndsSomethingElseDoesNotJump() {
        val d = open(); val v = d.view; val k = at(v, "Kapitel"); hover(v, k)
        ui { w.setTool(PcTool.TEXT) }; click(v, 100f to 500f); ui { v.typeText("Notiz"); w.setTool(PcTool.MOUSE) }
        val t = ui { d.page().texts.single().bounds() }; click(v, t.centerX() to t.centerY(), n = 2); assertNotNull(ui { v.edit })
        click(v, k); assertEquals(0, ui { v.currentPage() }, "fertig getippt"); assertNull(ui { v.edit })
        click(v, t.centerX() to t.centerY()); assertNotNull(ui { v.selection })
        click(v, k); assertEquals(0, ui { v.currentPage() }, "abgewählt"); assertNull(ui { v.selection })
        // eine Notiz auf dem Link geht vor
        ui { d.page().strokes.add(pen(60f, k.second, 300f, k.second)) }; click(v, k); assertEquals(0, ui { v.currentPage() }); assertEquals(1, ui { v.selection!!.strokes.size })
        ui { v.deleteSelection() }; hover(v, k); click(v, k); assertEquals(2, ui { v.currentPage() })
    }

    @Test fun linksSitOnTheirTextOnTurnedPages() {
        for (turn in listOf(0, 90, 180, 270)) for (own in listOf(0, 90, 180, 270)) {
            val d = open(pdf("t$turn-$own.pdf", turn)); val v = d.view
            ui { val r = d.session.doc.layout[1]; d.session.doc.layout[1] = PageRef(r.id, r.src, own, r.w, r.h); v.relayout(); v.goToPage(1) }; paint()
            val q = at(v, "Quer", 1); hover(v, q, 1)
            val l = ui { v.linkAt(1, q.first, q.second)!! }; assertEquals("Seite 1", ui { v.toolTipText }, "$turn/$own")
            assertEquals(if ((turn + own) % 180 == 0) 200f else 18f, l.x1 - l.x0, 0.5f, "$turn/$own")
            ui { w.closeDoc(d) }
        }
    }

    @Test fun onlyWebAddressesLeaveTheProgram() {
        val d = open(); val v = d.view; val s = at(v, "Webseite"); hover(v, s); assertEquals("https://example.org/a b", ui { v.toolTipText })
        click(v, s); assertEquals(listOf("https://example.org/a%20b"), web); assertEquals(0, ui { v.currentPage() })
        // eine PDF darf kein Programm starten; ein alter Link der App gilt nicht, der Stand steht in den Notizen
        click(v, at(v, "Programm")); click(v, at(v, "Exportiert")); assertEquals(1, web.size); assertTrue("notepad" in d.status, d.status)
        for ((t, want) in listOf("example.org/x" to "https://example.org/x", "MAILTO:a@example.org" to "MAILTO:a@example.org", "HTTP://example.org" to "HTTP://example.org", "ftp://example.org/x" to null,
            "javascript:alert(1)" to "https://javascript:alert(1)" /* startet nichts, höchstens eine kaputte Webadresse */)) {
            web.clear(); ui { w.follow(d, PageLink(0f, 0f, 1f, 1f, "url:$t")) }; assertEquals(listOfNotNull(want), web, t) }
    }

    @Test fun linksFromTheTabletBelongToTheirNotes() {
        val d = open(); val v = d.view; val third = d.session.doc.layout[2].id; val s = pen(300f, 300f, 360f, 320f)
        ui { d.page().strokes.add(s); d.page().links.add(PageLink(297f, 297f, 363f, 323f, "page:$third")); v.repaint() }
        val im = paint(); val o = ui { SwingUtilities.convertPoint(v, Math.round(v.sx(360f, 0)), Math.round(v.sy(294f, 0)), w.rootPane) }
        assertTrue(java.awt.Color(im.getRGB(o.x, o.y)).let { it.blue > it.red + 60 }, "Abzeichen fehlt")
        hover(v, 330f to 320f); click(v, 330f to 320f); assertEquals(2, ui { v.currentPage() }); ui { v.jumpBack() }
        // verschieben nimmt den Link mit, ausschneiden lässt ihn stehen, löschen nimmt ihn weg; alles rückgängig machbar
        drag(v, 330f, 310f, 370f, 410f); val m = d.page().links.single(); assertEquals(337f, m.x0, 1.5f); assertEquals(397f, m.y0, 1.5f); assertEquals(66f, m.x1 - m.x0, 0.1f)
        ui { v.undo() }; assertEquals(297f, d.page().links.single().x0, 0.01f)
        ui { v.selectAll(); v.copySelection(cut = true) }; assertEquals(1, d.page().links.size); assertTrue(d.page().strokes.isEmpty()); ui { v.undo() }
        ui { v.selectAll(); v.deleteSelection() }; assertTrue(d.page().links.isEmpty()); ui { v.undo() }; assertEquals(1, d.page().links.size)
        // die Zielseite wandert oder verschwindet
        ui { PageOps.movePage(v, 2, 1) }; assertEquals("Seite 2", ui { w.linkTitle(d, d.page().links.single()) })
        ui { PageOps.deletePage(v, 1); w.follow(d, d.page().links.single()) }; assertEquals("Die verlinkte Seite gibt es nicht mehr", d.status)
    }

    @Test fun linkToAnotherPdfOpensItOnThatPage() {
        val b = open(pdf("b.pdf", 180)); val sha = b.session.sha; val a = open(); val l = PageLink(0f, 0f, 1f, 1f, "pdf:$sha#2")
        assertEquals("b · S. 3", ui { w.linkTitle(a, l) })
        ui { w.follow(a, l) }; assertEquals(b, ui { w.cur }); paint(); assertEquals(2, ui { b.view.currentPage() })
        ui { w.closeDoc(b); w.select(a); w.follow(a, l) }; paint(); assertEquals(sha, ui { w.cur!!.session.sha }); assertEquals(2, ui { w.cur!!.view.currentPage() })
        ui { w.follow(a, PageLink(0f, 0f, 1f, 1f, "pdf:${"0".repeat(64)}#0")) }; assertEquals("Diese PDF ist nicht mehr in der Bibliothek", a.status)
    }
}
