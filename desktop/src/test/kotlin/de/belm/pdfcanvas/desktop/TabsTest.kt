package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Mehrere Dokumente im Fenster: jedes sichert für sich, Splitscreen, erneutes Öffnen, Schließen, zweiter Programmstart. */
class TabsTest {
    private val tmp = Files.createTempDirectory("tabs").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
    private val w = ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { setSize(1200, 900); pack(); setSize(1200, 900); validate(); setTool(PcTool.PEN) } }

    @AfterTest fun end() = ui { w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() }

    private fun pdf(name: String, pages: Int = 2) = File(tmp, name).also { f -> f.parentFile.mkdirs(); PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; d.save(f) } }
    /** Öffnen; Speicherziel ist die Datei selbst, damit keine Frage aufgeht. */
    private fun open(f: File) = ui { w.open(f); w.cur!!.also { prefs.edit().putString("pcTarget_" + it.session.sha, f.path).commit() } }.also { paint() }
    private fun paint() = ui { w.validate(); w.docs.forEach { it.view.resized() }; w.rootPane.paint(BufferedImage(1200, 900, BufferedImage.TYPE_INT_RGB).createGraphics()) }
    private fun draw(d: OpenDoc, y: Float) = ui {
        val v = d.view
        fun ev(id: Int, x: Float) = v.dispatchEvent(MouseEvent(v, id, System.currentTimeMillis(), MouseEvent.BUTTON1_DOWN_MASK, v.sx(x, 0).toInt(), v.sy(y, 0).toInt(), 1, false, MouseEvent.BUTTON1))
        ev(MouseEvent.MOUSE_PRESSED, 100f); ev(MouseEvent.MOUSE_DRAGGED, 150f); ev(MouseEvent.MOUSE_DRAGGED, 200f); ev(MouseEvent.MOUSE_RELEASED, 200f)
    }
    private fun strokes(d: OpenDoc) = d.session.doc.page(d.session.doc.layout[0].id).strokes.map { it.minY }

    @Test fun everyTabKeepsAndSavesItsOwnNotes() {
        val a = open(pdf("a.pdf")); val b = open(pdf("b.pdf"))
        assertEquals(2, w.tabs.tabCount); assertEquals(1, w.tabs.selectedIndex); assertSame(b, w.cur)
        draw(b, 300f); ui { w.select(a) }; paint(); draw(a, 100f)
        assertEquals(1, strokes(a).size); assertEquals(1, strokes(b).size); assertTrue(a.dirty && b.dirty)
        // im Hintergrund weiter gesichert, ohne dass man hinsieht
        assertTrue(ui { b.saveNow() }); assertFalse(b.dirty); assertTrue(a.dirty)
        ui { w.refreshState() }; assertTrue(w.tabs.getIconAt(0) != null && w.tabs.getIconAt(1) != null, "Punkt: PDF noch nicht gespeichert")
        val files = listOf(a, b).map { it.file!! }
        assertTrue(ui { w.closeAll() }); assertEquals(0, w.docs.size); assertFalse(w.tabs.isVisible)
        // beide PDFs tragen ihre Notizen: auf einem anderen Gerät geöffnet
        for ((f, y) in files.zip(listOf(100f, 300f))) {
            val c = Context(File(tmp, "tablet")); val s = DocSession.open(c, Store(c), f)
            assertEquals(y, s.doc.page(s.doc.layout[0].id).strokes.single().minY, 3f); s.close()
        }
    }

    @Test fun splitScreen() {
        val a = open(pdf("a.pdf")); val b = open(pdf("b.pdf")); val c = open(pdf("c.pdf"))
        ui { w.select(a); w.split() }; paint()
        assertEquals(listOf(a, c), w.panes, "daneben kommt das zuletzt benutzte"); assertSame(a, w.cur)
        assertTrue(a.view.width > 300 && c.view.width > 300 && a.view.x + a.view.width <= c.view.x, "nebeneinander")
        // der erste Druck auf die andere Seite bedient sie und zeichnet schon
        draw(c, 200f); assertSame(c, w.cur); assertEquals(1, strokes(c).size); assertEquals(0, strokes(a).size); assertEquals(2, w.tabs.selectedIndex)
        ui { w.view!!.insertText("rechts", TextKind.TEXT) }; assertEquals(1, c.session.doc.page(c.session.doc.layout[0].id).texts.size)
        // anderer Tab: ersetzt die bediente Seite; Werkzeug gilt überall
        ui { w.setTool(PcTool.ERASER); w.select(b) }; assertEquals(listOf(a, b), w.panes); assertEquals(PcTool.ERASER, b.view.tool)
        // über die Bibliothek und zurück: derselbe Splitscreen
        ui { w.toLibrary() }; assertEquals(null, w.cur); assertEquals(-1, w.tabs.selectedIndex)
        ui { w.select(a) }; assertEquals(listOf(a, b), w.panes)
        assertTrue(ui { w.closeDoc() }); assertEquals(listOf(b), w.panes); assertSame(b, w.cur); paint(); assertTrue(b.view.width > 1000)
        assertTrue(ui { w.closeDoc() }); assertSame(c, w.cur)
    }

    @Test fun splitWithOneDocumentPicksTheNext() {
        val a = open(pdf("a.pdf")); ui { w.split() }; assertEquals(null, w.cur)
        val b = open(pdf("b.pdf")); assertEquals(listOf(a, b), w.panes); assertSame(b, w.cur)
        ui { w.split() }; assertEquals(listOf(b), w.panes)
        // abgebrochen (zurück zum ersten): das nächste geöffnete kommt nicht mehr daneben
        assertTrue(ui { w.closeDoc() }); ui { w.split(); w.select(a) }; assertEquals(listOf(a), w.panes)
        val c = open(pdf("c.pdf")); assertEquals(listOf(c), w.panes)
    }

    @Test fun openingAgainShowsTheTabOrReadsTheNewerFile() {
        val f = pdf("a.pdf"); val a = open(f); val b = open(pdf("b.pdf"))
        ui { w.open(f) }; assertSame(a, w.cur); assertEquals(2, w.docs.size)
        draw(a, 100f); assertTrue(ui { a.savePdf() })
        ui { w.select(b); w.open(f) }; assertSame(a, w.cur, "selbst gespeichert: kein neues Einlesen")
        // das Tablet speichert in dieselbe Datei, hier kam inzwischen auch etwas dazu
        val c = Context(File(tmp, "tablet")); val s = DocSession.open(c, Store(c), f)
        s.doc.page(s.doc.layout[0].id).strokes.add(Stroke(Tool.PEN, 0xFF000000.toInt()).apply { add(100f, 500f, 1f); add(200f, 500f, 1f) }); s.edits++; Thread.sleep(5); s.savePdf(); s.close()
        draw(a, 300f); ui { w.open(f) }
        val n = w.cur!!; assertNotSame(a, n); assertEquals(2, w.docs.size)
        assertEquals(listOf(100, 300, 500), strokes(n).map { Math.round(it / 100) * 100 }.sorted(), "beide Fassungen zusammengeführt")
    }

    @Test fun annotatedCopyIsTheSameDocument() {
        val f = pdf("a.pdf"); val a = reopen(f); val copy = File(tmp, "a annotiert.pdf"); answer("Daneben speichern")
        draw(a, 100f); assertTrue(ui { a.savePdf() }); assertTrue(copy.exists())
        ui { w.open(copy) }; assertSame(a, w.cur); assertEquals(1, w.docs.size)
        assertTrue(DocSession.inUse(ctx, a.session.sha)); ui { w.closeDoc() }; assertFalse(DocSession.inUse(ctx, a.session.sha))
    }

    /** Was in der PDF selbst steht (auf einem Gerät geöffnet, das sie noch nie gesehen hat). */
    private fun inFile(f: File): List<Int> { val c = Context(Files.createTempDirectory(tmp.toPath(), "neu").toFile()); val s = DocSession.open(c, Store(c), f); return s.doc.page(s.doc.layout[0].id).strokes.map { Math.round(it.minY / 100) * 100 }.also { s.close() } }
    private fun reopen(f: File) = ui { w.open(f); w.cur!! }.also { paint() }
    /** Nächste Frage mit dem Knopf [button] beantworten; liefert danach, ob gefragt wurde. */
    private fun answer(button: String, before: () -> Unit = {}): () -> Boolean {
        var asked = false
        fun buttons(c: java.awt.Container): List<javax.swing.JButton> = c.components.flatMap { (if (it is javax.swing.JButton) listOf(it) else emptyList()) + if (it is java.awt.Container) buttons(it) else emptyList() }
        val t = javax.swing.Timer(50) { e -> java.awt.Window.getWindows().filterIsInstance<javax.swing.JDialog>().filter { it.isShowing }.flatMap { buttons(it) }.firstOrNull { it.text == button }?.let { asked = true; (e.source as javax.swing.Timer).stop(); before(); it.doClick(0) } }
        t.start(); return { t.stop(); asked }
    }

    /** Umbenannt, verschoben oder kopiert: gespeichert wird in die Datei, die man geöffnet hat, und die alte entsteht nicht neu. */
    @Test fun movedFileIsSavedWhereItIsNow() {
        val f = pdf("a.pdf"); val a = open(f); draw(a, 100f); assertTrue(ui { a.savePdf() }); ui { w.closeDoc() }
        val g = File(tmp, "neu/b.pdf").apply { parentFile.mkdirs() }; assertTrue(f.renameTo(g))
        val b = reopen(g); draw(b, 300f); assertTrue(ui { b.savePdf() }); ui { w.closeDoc() }
        assertEquals(listOf(100, 300), inFile(g), "die geöffnete Datei hat nicht den neuen Stand"); assertFalse(f.exists(), "die alte Datei ist wieder da")
        // Kopie auf dem Stick weiterbearbeitet: die Datei zu Hause bleibt, wie sie ist
        val stick = File(tmp, "stick/b.pdf").also { g.copyTo(it) }; val home = g.readBytes()
        val c = reopen(stick); draw(c, 500f); assertTrue(ui { c.savePdf() }); ui { w.closeDoc() }
        assertEquals(listOf(100, 300, 500), inFile(stick)); assertTrue(home.contentEquals(g.readBytes()))
        // die ältere Datei zu Hause: ansehen und schließen ändert sie nicht, Strg+S bringt sie auf den neuen Stand
        val d = reopen(g); assertEquals(3, strokes(d).size); assertTrue("noch nicht gespeichert" in d.status, d.status); ui { w.closeDoc() }
        assertTrue(home.contentEquals(g.readBytes()))
        val e = reopen(g); assertTrue(ui { e.savePdf() }); assertEquals(listOf(100, 300, 500), inFile(g)); assertEquals("Gespeichert: b.pdf", e.status)
    }

    /** Über eine Verknüpfung (Symlink) geöffnet: gespeichert wird in die Datei dahinter, und die Verknüpfung bleibt eine. */
    @Test fun symlinkStaysALink() {
        val f = pdf("echt/a.pdf"); val link = File(tmp, "a.pdf").toPath()
        try { Files.createSymbolicLink(link, f.toPath()) } catch (_: Exception) { return } // Windows: nur mit besonderen Rechten
        val a = open(link.toFile()); draw(a, 100f); assertTrue(ui { a.savePdf() }); ui { w.closeDoc() }
        assertTrue(Files.isSymbolicLink(link), "die Verknüpfung wurde ersetzt"); assertEquals(listOf(100), inFile(f))
        assertEquals(listOf("a.pdf"), f.parentFile.list()!!.toList(), "nichts bleibt daneben liegen")
    }

    /** Die annotierte Kopie ist weg: das Original wird nicht ungefragt überschrieben, sondern wieder gefragt. */
    @Test fun originalIsNotOverwrittenWhenItsCopyIsGone() {
        val f = pdf("a.pdf"); val plain = f.readBytes(); val copy = File(tmp, "a annotiert.pdf")
        val first = answer("Daneben speichern"); val a = reopen(f); draw(a, 100f); assertTrue(ui { a.savePdf() }); assertTrue(first()); assertTrue(copy.exists()); ui { w.closeDoc() }
        // Original wieder geöffnet: ohne Frage in die Kopie
        val no = answer("Daneben speichern"); val b = reopen(f); draw(b, 300f); assertTrue(ui { b.savePdf() }); assertFalse(no()); assertEquals(listOf(100, 300), inFile(copy)); ui { w.closeDoc() }
        val away = File(tmp, "woanders").apply { mkdirs() }; assertTrue(copy.renameTo(File(away, copy.name)))
        val again = answer("Daneben speichern"); val c = reopen(f); draw(c, 500f); assertTrue(ui { c.savePdf() }); assertTrue(again(), "nicht gefragt")
        assertTrue(plain.contentEquals(f.readBytes()), "Original verändert"); assertEquals(listOf(100, 300, 500), inFile(copy))
    }

    /** Die PDF ist noch in einem anderen Programm offen (Windows sperrt sie): sagen, warum es nicht ging; „Nochmal versuchen“ speichert. */
    @Test fun lockedFileIsReportedAndSavedOnRetry() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val f = pdf("a.pdf"); val a = open(f); draw(a, 100f); val lock = java.io.RandomAccessFile(f, "r")
        val asked = answer("Nochmal versuchen") { lock.close() }
        val saved = ui { a.savePdf() }; lock.close()
        assertTrue(asked(), "nicht gemeldet, nur in der Statuszeile: ${a.status}"); assertTrue(saved); assertEquals(listOf(100), inFile(f))
    }

    @Test fun secondStartHandsItsFilesOver() {
        val dir = File(tmp, "open"); val first = Handover(dir); val second = Handover(dir); val f = File(tmp, "Übung 1.pdf")
        assertTrue(first.claim()); assertFalse(second.claim())
        assertEquals(emptyList(), first.take())
        var taken: Boolean? = null; val t = thread { taken = second.send(listOf(f)) }
        val end = System.currentTimeMillis() + 4000; var got = emptyList<File>()
        while (got.isEmpty() && System.currentTimeMillis() < end) { got = first.take(); Thread.sleep(20) }
        t.join(); assertEquals(listOf(f), got); assertEquals(true, taken)
        // niemand antwortet: selbst öffnen, der Auftrag bleibt nicht liegen
        assertFalse(second.send(listOf(f), waitMs = 200)); assertEquals(emptyList(), first.take())
    }
}
