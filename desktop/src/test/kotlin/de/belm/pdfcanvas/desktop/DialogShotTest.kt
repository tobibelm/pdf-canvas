package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import java.awt.Color
import java.awt.Window
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.JDialog
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.test.Test

/** Bilder aller Dialoge nach build/dialogs[-dark|-en].png, die der PDF-Werkzeuge nach build/tools….png. Öffnet sie kurz wirklich, darum nur mit Umgebungsvariable DIALOG_SHOTS=1 und -PwindowPdf. */
class DialogShotTest {
    @Test fun shots() {
        val pdf = System.getProperty("windowPdf") ?: return
        if (System.getenv("DIALOG_SHOTS") == null) return
        for ((sfx, dark, lang) in listOf(Triple("", false, "de"), Triple("-dark", true, "de"), Triple("-en", false, "en"))) {
            val tmp = Files.createTempDirectory("dlg").toFile()
            val ctx = Context(File(tmp, "app")); L.setMode(ctx, lang); Fonts.init(ctx)
            val f = File(tmp, File(pdf).name).also { File(pdf).copyTo(it) }
            SwingUtilities.invokeAndWait { setupLook(dark) }
            lateinit var w: MainWindow
            SwingUtilities.invokeAndWait { w = MainWindow(ctx, Store(ctx)); w.setSize(1280, 860); w.pack(); w.setSize(1280, 860); w.validate() }
            val s = DocSession.open(ctx, Store(ctx), f)
            SwingUtilities.invokeAndWait { w.show(s, f, f.name); w.validate() }
            val v = w.view!!
            val shots = ArrayList<BufferedImage>()
            /** Aufnehmen, sobald der Dialog steht und seine Vorschau fertig ist (zwei Takte Ruhe), dann schließen. */
            fun shot(open: () -> Unit) {
                val done = java.util.concurrent.CountDownLatch(1)
                SwingUtilities.invokeAndWait {
                    var calm = 0
                    Timer(80, null).apply {
                        addActionListener {
                            val d = Window.getWindows().filterIsInstance<JDialog>().lastOrNull { it.isShowing } ?: return@addActionListener
                            if (!ready(d) || ++calm < 3) return@addActionListener
                            stop(); shots.add(BufferedImage(d.width, d.height, BufferedImage.TYPE_INT_RGB).also { d.paint(it.createGraphics()) }); d.dispose(); done.countDown()
                        }
                        start()
                    }
                    open()
                }
                check(done.await(10, java.util.concurrent.TimeUnit.SECONDS)) { "kein Dialog" }
            }
            shot { Features.goTo(w, v) }; shot { Features.search(w, v) }; shot { Features.outline(w, v) {} }
            shot { Features.graph(w, v) }; shot { Features.table(w, v) }; shot { Features.pickPaper(w) }
            shot { Features.export(w, ctx, s, "Beispiel") {} }; shot { Features.versions(w, s) {} }
            shot { CloudDialogs.login(w, ctx) }; shot { TrashDialog.show(w, Store(ctx)) {} }
            shot { w.newNotebook() }; shot { w.marginsDialog(v) }
            shot { w.calcWindow().apply { calc("3*4+1/3"); isVisible = true } }
            sheet("dialogs$sfx", shots); shots.clear()
            val form = File(tmp, "Formular.pdf").also { FormPdf.write(it) }
            for (t in PdfToolsPc.Tool.entries - PdfToolsPc.Tool.IMAGES - PdfToolsPc.Tool.FORMS) shot { w.pdfTools.start(t) }
            shot { w.pdfTools.images(listOf(File("build/window-shot.png"), File("build/start-shot.png"))) }
            shot { w.pdfTools.unlock(f) }
            val s2 = DocSession.open(ctx, Store(ctx), form)
            SwingUtilities.invokeAndWait { w.show(s2, form, form.name); w.validate() }
            shot { w.pdfTools.start(PdfToolsPc.Tool.FORMS) }
            val up = NewVersion(ctx, "0.42.0") { de.belm.pdfcanvas.Releases.Release("0.43.0", (1..30).joinToString("\n") { "- Neuerung $it: ein Satz, der erklärt, was sich geändert hat und warum" }, "", 0, "") }
            shot { up.ask(w) }; shot { up.about(w) }
            sheet("tools$sfx", shots)
            SwingUtilities.invokeAndWait { w.dispose() }; s.close(); s2.close()
        }
        L.setMode(Context(Files.createTempDirectory("l").toFile()), "de")
    }

    private val img = ToolPreview::class.java.getDeclaredField("img").apply { isAccessible = true }
    private fun ready(c: java.awt.Container): Boolean = c.components.all { (it !is ToolPreview || img.get(it) != null) && (it !is java.awt.Container || ready(it)) }

    /** Untereinander in Spalten zu höchstens 1500 px. */
    private fun sheet(name: String, shots: List<BufferedImage>) {
        val at = ArrayList<java.awt.Point>(); var x = 10; var y = 10; var col = 0
        for (i in shots) { if (y + i.height > 1490) { x += col + 10; y = 10; col = 0 }; at.add(java.awt.Point(x, y)); y += i.height + 10; col = maxOf(col, i.width) }
        val out = BufferedImage(x + col + 10, 1500, BufferedImage.TYPE_INT_RGB); val g = out.createGraphics(); g.color = Color(0x88, 0x99, 0xAA); g.fillRect(0, 0, out.width, 1500)
        shots.forEachIndexed { k, i -> g.drawImage(i, at[k].x, at[k].y, null) }
        ImageIO.write(out, "png", File("build/$name.png"))
        println("$name ${shots.size} Dialoge")
    }
}
