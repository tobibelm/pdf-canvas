package de.belm.pdfcanvas.desktop

import android.content.Context
import com.sun.net.httpserver.HttpServer
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox
import org.apache.pdfbox.pdmodel.interactive.form.PDComboBox
import java.awt.Container
import java.awt.Window
import java.awt.image.BufferedImage
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Text aus einer PDF, vom Server oder aus Dateinamen bleibt Text. Swing deutet alles, was mit <html> beginnt, als HTML und ruft dabei
 * Bildadressen ab: Eine präparierte PDF könnte so ins Netz greifen, sobald man ihr Inhaltsverzeichnis oder Formular öffnet.
 */
class NoHtmlTest {
    private val hits = Collections.synchronizedSet(sortedSetOf<String>())
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { x -> hits.add(x.requestURI.path.drop(1)); x.sendResponseHeaders(404, -1); x.close() }; start()
    }
    private val tmp = Files.createTempDirectory("nohtml").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private fun bad(where: String) = "<html><img src=\"http://127.0.0.1:${server.address.port}/$where\">"
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
    @AfterTest fun end() = server.stop(0)

    /** [open] öffnet einen Dialog: malen lassen, dann schließen. */
    private fun dialog(open: () -> Unit) = ui {
        var calm = 0
        val t = Timer(60) { Window.getWindows().filterIsInstance<JDialog>().lastOrNull { it.isShowing && all(it.contentPane).any { c -> c is JButton } }?.let { d -> if (++calm > 3) { paint(d); d.dispose() } } }
        t.start(); try { open() } finally { t.stop() }
    }
    private val ask = OpenDoc::class.java.getDeclaredMethod("ask", String::class.java, Array<String>::class.java, Int::class.java, Int::class.java).apply { isAccessible = true }
    private fun paint(w: Window) = w.paint(BufferedImage(maxOf(1, w.width), maxOf(1, w.height), BufferedImage.TYPE_INT_RGB).createGraphics())
    private fun all(c: Container): List<JComponent> = c.components.flatMap { listOfNotNull(it as? JComponent) + if (it is Container) all(it) else emptyList() }

    @Test fun swingShowsTextAsText() {
        ui {
            setupLook(false)
            JLabel(bad("label")); JList(arrayOf(bad("list"))).preferredSize; JComboBox(arrayOf(bad("combo"))).preferredSize
            JLabel().createToolTip().apply { tipText = bad("tooltip") }.preferredSize
            JOptionPane("Fehler:\n" + bad("message")).createDialog(null, "x").dispose()
        }
        assertEquals("[]", hits.toString())
        ui { JButton(bad("control")) }
        assertEquals("[control]", hits.toString(), "der Test erkennt Zugriffe nicht mehr")
    }

    @Test fun preparedPdfCannotReachTheNet() {
        val f = File(tmp, "a.pdf")
        PDDocument().use { d ->
            val p = PDPage(); d.addPage(p)
            d.documentCatalog.documentOutline = PDDocumentOutline().apply { addLast(PDOutlineItem().apply { title = bad("outline"); setDestination(p) }) }
            val form = org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm(d); d.documentCatalog.acroForm = form
            val box = PDComboBox(form).apply { partialName = "a"; alternateFieldName = bad("field"); setOptions(listOf(bad("option"))) }
            val check = PDCheckBox(form).apply { partialName = "b"; alternateFieldName = bad("checkbox") }
            form.fields.addAll(listOf(box, check)); d.save(f)
        }
        javax.swing.JFrame.setDefaultLookAndFeelDecorated(true); JDialog.setDefaultLookAndFeelDecorated(true) // Titelzeile von FlatLaf auch unter Linux
        val store = Store(ctx); val w = ui { setupLook(false); MainWindow(ctx, store).apply { setSize(1000, 700); isVisible = true } }
        try {
            val s = DocSession.open(ctx, store, f)
            val d = ui { w.show(s, f, bad("name") + ".pdf")!!.also { paint(w) } }
            ui { w.stage.sideOpen = true; w.stage.side.showContents(true) }
            val list = ui { all(w.stage.side).filterIsInstance<javax.swing.JList<*>>().single() }
            val until = System.nanoTime() + 20_000_000_000; while (System.nanoTime() < until && ui { list.model.size } == 0) Thread.sleep(50)
            assertEquals(1, ui { list.model.size }); ui { paint(w); list.getToolTipText(java.awt.event.MouseEvent(list, 503, 0L, 0, 20, 10, 0, false))!!.let { t -> list.createToolTip().apply { tipText = t }.preferredSize } }
            dialog { w.pdfTools.start(PdfToolsPc.Tool.FORMS) }
            dialog { ask.invoke(d, bad("question"), arrayOf("OK"), 0, JOptionPane.QUESTION_MESSAGE) }
            ui { d.pdfDirty = true }; dialog { d.mayClose() } // PDF nicht gespeichert: der Name steht im Fenstertitel
            ui { s.doc.page(s.doc.layout[0].id).strokes.add(Stroke(Tool.PEN, 0xFF000000.toInt()).apply { add(100f, 100f, 5f); add(200f, 200f, 5f) }); s.edits++; s.savePdf(); d.pdfDirty = false }
            store.touchRecent("file:" + f.path, bad("name") + ".pdf", s.sha)
            ui { w.toLibrary(); paint(w); all(w).forEach { c -> c.toolTipText?.let { t -> c.createToolTip().apply { tipText = t }.preferredSize } } }
            ui { w.closeDoc(d) }; store.forget(s.sha); assertEquals(1, store.trashed().size)
            dialog { TrashDialog.show(w, ctx, store) {} }
        } finally { ui { w.docs.toList().forEach { it.close() }; w.docs.clear(); w.dispose() } }
        assertEquals("[]", hits.toString(), "Netzzugriff durch Text aus der PDF")
    }
}
