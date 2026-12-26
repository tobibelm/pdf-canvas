package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.awt.image.BufferedImage
import java.io.File
import java.lang.ref.WeakReference
import java.nio.file.Files
import javax.swing.JDialog
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertTrue

/** Geschlossene Dokumente dürfen nicht im Speicher bleiben: jedes hält seine Seitenbilder (viele Megabyte). */
class LeakTest {
    private val tmp = Files.createTempDirectory("leck").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
    private fun pdf(n: String) = File(tmp, n).also { f -> PDDocument().use { d -> repeat(3) { d.addPage(PDPage()) }; d.save(f) } }
    private fun window() = ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { pack(); setSize(1500, 900); validate() } }
    private fun MainWindow.shot() { ui { validate(); docs.forEach { it.view.resized() }; rootPane.paint(BufferedImage(1500, 900, BufferedImage.TYPE_INT_RGB).createGraphics()) }; Thread.sleep(250); ui { rootPane.paint(BufferedImage(1500, 900, BufferedImage.TYPE_INT_RGB).createGraphics()) } }
    private fun gone(name: String, r: WeakReference<*>) {
        val end = System.nanoTime() + 8_000_000_000
        while (r.get() != null && System.nanoTime() < end) { System.gc(); ui { }; Thread.sleep(50) }
        assertTrue(r.get() == null, "$name: noch im Speicher")
    }

    @Test fun closedDocumentsAreFreed() {
        val w = window()
        try {
            ui { w.open(pdf("a.pdf")) }; w.shot(); var r = WeakReference(ui { w.cur!!.view }); ui { w.closeDoc() }; gone("letztes Dokument geschlossen", r)
            ui { w.open(pdf("b.pdf")) }; w.shot(); r = WeakReference(ui { w.cur!!.view }); ui { w.open(pdf("c.pdf")) }; w.shot(); ui { w.closeDoc(w.docs[0]) }; gone("Tab im Hintergrund geschlossen", r)
            ui { w.open(pdf("d.pdf")) }; w.shot(); r = WeakReference(ui { w.cur!!.view }); ui { w.closeDoc() }; w.shot(); gone("vorderer Tab geschlossen", r)
        } finally { ui { w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() } }
    }

    /** Stellt man das Design um, fasst das geschlossene Fenster nicht wieder an: Swing hielte sie danach für immer fest (über ihre Tastenkürzel). */
    @Test fun closedWindowsStayClosed() {
        // (das Fenster nie in einer Variablen des Tests, sonst hält der es selbst fest)
        val d = ui { WeakReference(JDialog().apply { jMenuBar = JMenuBar().apply { add(JMenu("Datei")) }; pack(); dispose() }) }
        val m = ui { setupLook(false); WeakReference(MainWindow(ctx, Store(ctx)).apply { pack(); dispose() }) }
        ui { setupLook(false) }; gone("geschlossener Dialog", d); gone("geschlossenes Hauptfenster", m)
    }

    /** Die großen Bilder gehen sofort, auch wenn noch jemand auf das Dokument zeigt; ein letztes Neuzeichnen danach ist kein Fehler. */
    @Test fun closingFreesThePictures() {
        val w = window(); ui { w.open(pdf("a.pdf")) }; w.shot(); val v = ui { w.cur!!.view }
        val big = WeakReference(v.pdf.anyImage(0)); assertTrue(big.get() != null)
        ui { w.docs.forEach { it.close() } }; gone("Seitenbild", big)
        w.shot(); ui { w.docs.clear(); w.dispose() }
    }
}
