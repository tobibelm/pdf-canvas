package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.test.Test

/** Bild des ganzen Fensters (ohne es zu zeigen) nach build/window-shot.png: -PwindowPdf=<pdf>. */
class WindowShotTest {
    @Test fun shot() {
        val pdf = System.getProperty("windowPdf") ?: return
        val tmp = Files.createTempDirectory("win").toFile()
        val ctx = Context(File(tmp, "app")); L.init(ctx); Fonts.init(ctx); SwingUtilities.invokeAndWait { setupLook() }
        val f = File(tmp, File(pdf).name).also { File(pdf).copyTo(it) }
        // Startseite mit zwei zuletzt geöffneten Dokumenten
        Store(ctx).touchRecent("file:" + f.absolutePath, f.name, "a".repeat(64))
        Store(ctx).touchRecent("nextcloud:/Uni/ET2/Skript.pdf", "Skript.pdf", "b".repeat(64))
        lateinit var w: MainWindow
        SwingUtilities.invokeAndWait { w = MainWindow(ctx, Store(ctx)); w.setSize(1280, 860); w.pack(); w.setSize(1280, 860); w.validate() }
        val st = BufferedImage(1280, 860, BufferedImage.TYPE_INT_RGB)
        SwingUtilities.invokeAndWait { w.rootPane.paint(st.createGraphics()) }
        ImageIO.write(st, "png", File("build/start-shot.png"))
        val s = DocSession.open(ctx, Store(ctx), f)
        SwingUtilities.invokeAndWait { w.javaClass.getDeclaredMethod("show", DocSession::class.java, File::class.java, String::class.java).apply { isAccessible = true }.invoke(w, s, f, f.name); w.validate() }
        val img = BufferedImage(1280, 860, BufferedImage.TYPE_INT_RGB)
        repeat(2) { SwingUtilities.invokeAndWait { w.rootPane.paint(img.createGraphics()) }; Thread.sleep(2500) }
        SwingUtilities.invokeAndWait { w.rootPane.paint(img.createGraphics()); w.dispose() }
        ImageIO.write(img, "png", File("build/window-shot.png"))
    }
}
