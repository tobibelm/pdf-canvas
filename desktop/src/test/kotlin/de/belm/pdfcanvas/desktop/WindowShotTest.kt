package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.Tool
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.test.Test

/** Bilder des ganzen Fensters (ohne es zu zeigen) nach build/…-shot.png, hell und dunkel: -PwindowPdf=<pdf>. */
class WindowShotTest {
    @Test fun shot() {
        val pdf = System.getProperty("windowPdf") ?: return
        val tmp = Files.createTempDirectory("win").toFile()
        val ctx = Context(File(tmp, "app")); L.init(ctx); Fonts.init(ctx)
        val f = File(tmp, File(pdf).name).also { File(pdf).copyTo(it) }
        // zweites, anderes Dokument (eigene Prüfsumme): leere Seiten
        val g = File(tmp, "Übungsblatt 3 – Wechselstrom.pdf").also { o ->
            org.apache.pdfbox.pdmodel.PDDocument().use { d -> repeat(3) { d.addPage(org.apache.pdfbox.pdmodel.PDPage()) }; d.save(o) }
        }
        // zwei echte Dokumente (Vorschau mit Notizen), eins angeheftet, ein WebDAV-Eintrag ohne Datei, ein verknüpfter Ordner
        for ((file, ink) in listOf(f to true, g to false)) {
            val s = DocSession.open(ctx, Store(ctx), file)
            if (ink) { s.doc.page(s.doc.layout[0].id).strokes.add(Stroke(Tool.PEN, 0xFF1E5BD8.toInt()).apply { for (i in 0..40) add(120f + i * 6f, 470f + (i % 7) * 3f, 1.6f) }); s.edits++; s.saveNotes() }
            Store(ctx).touchRecent("file:" + file.absolutePath, file.name, s.sha)
            ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().putInt("pages_${s.sha}", 3).putInt("page_${s.sha}", if (ink) 0 else 1).apply()
            if (!ink) ctx.getSharedPreferences("library", Context.MODE_PRIVATE).edit().putString("pins", "[\"${s.sha}\"]").apply()
            s.close()
        }
        Store(ctx).touchRecent("nextcloud:/Uni/ET2/Skript.pdf", "Skript.pdf", "b".repeat(64))
        ctx.getSharedPreferences("library", Context.MODE_PRIVATE).edit().putString("pcFolders", "[\"${tmp.absolutePath.replace("\\", "\\\\")}\"]").apply()
        // ganz neuer Start (nichts geöffnet, kein Ordner, kein Konto)
        run {
            val c2 = Context(File(tmp, "leer")); SwingUtilities.invokeAndWait { setupLook(false) }
            lateinit var w: MainWindow
            val im = BufferedImage(1280, 860, BufferedImage.TYPE_INT_RGB)
            SwingUtilities.invokeAndWait { w = MainWindow(c2, Store(c2)); w.setSize(1280, 860); w.pack(); w.setSize(1280, 860); w.validate(); w.rootPane.paint(im.createGraphics()); w.dispose() }
            ImageIO.write(im, "png", File("build/start-shot-empty.png"))
        }
        for (dark in listOf(false, true)) {
            SwingUtilities.invokeAndWait { setupLook(dark) }
            val sfx = if (dark) "-dark" else ""
            lateinit var w: MainWindow
            SwingUtilities.invokeAndWait { w = MainWindow(ctx, Store(ctx)); w.setSize(1280, 860); w.pack(); w.setSize(1280, 860); w.validate() }
            // Startseite hoch genug, dass auch die Ordner zu sehen sind; Vorschaubilder entstehen im Hintergrund
            SwingUtilities.invokeAndWait { w.setSize(1280, 1240); w.validate() }
            val st = BufferedImage(1280, 1240, BufferedImage.TYPE_INT_RGB)
            repeat(3) { SwingUtilities.invokeAndWait { w.validate(); w.rootPane.paint(st.createGraphics()) }; Thread.sleep(700) }
            SwingUtilities.invokeAndWait { w.validate(); w.rootPane.paint(st.createGraphics()); w.setSize(1280, 860); w.validate() }
            ImageIO.write(st, "png", File("build/start-shot$sfx.png"))
            // Menü der PDF-Werkzeuge, deutsch und englisch
            for (lang in listOf("en", "de")) SwingUtilities.invokeAndWait {
                L.setMode(ctx, lang)
                val p = javax.swing.JPopupMenu().also { w.pdfTools.fill(it); it.size = it.preferredSize; it.doLayout() }
                val m = BufferedImage(p.width * 5 / 4, p.height * 5 / 4, BufferedImage.TYPE_INT_RGB); p.paint(m.createGraphics().apply { scale(1.25, 1.25) })
                ImageIO.write(m, "png", File("build/menu-shot$sfx${if (lang == "en") "-en" else ""}.png"))
            }
            val s = DocSession.open(ctx, Store(ctx), f)
            SwingUtilities.invokeAndWait { w.show(s, f, f.name); w.validate() }
            val img = BufferedImage(1280, 860, BufferedImage.TYPE_INT_RGB)
            repeat(2) { SwingUtilities.invokeAndWait { w.rootPane.paint(img.createGraphics()) }; Thread.sleep(900) }
            SwingUtilities.invokeAndWait { w.rootPane.paint(img.createGraphics()) }
            ImageIO.write(img, "png", File("build/window-shot$sfx.png"))
            // Bedienung: der Knopf neben den Farben öffnet die Einstellungen, Farbe wählen wirkt, auf der Seite weiterarbeiten schließt sie
            SwingUtilities.invokeAndWait {
                val stage = w.stage; val v = w.view!!
                fun press(c: java.awt.Component, id: Int = java.awt.event.MouseEvent.MOUSE_PRESSED) = c.dispatchEvent(java.awt.event.MouseEvent(c, id, 0L, 0, c.width / 2, c.height / 2, 1, false, 1))
                fun all(c: java.awt.Container): List<java.awt.Component> = c.components.flatMap { listOf(it) + if (it is java.awt.Container) all(it) else emptyList() }
                w.toolButtons[PcTool.PEN]!!.doClick(0)
                all(stage.bar.options).filterIsInstance<Chip>().single().doClick(0)
                check(stage.panelOpen) { "Panel offen" }
                w.validate()
                val before = v.pen.color
                press(all(w.panel).filterIsInstance<Swatch>().first()); check(v.pen.color == 0xFF1A1A1A.toInt()) { "Farbe gewählt" }
                check(stage.panelOpen) { "Panel bleibt beim Farbwählen offen" }
                val strokes = s.doc.page(v.pid(v.currentPage())).strokes.size
                press(v); press(v, java.awt.event.MouseEvent.MOUSE_RELEASED); check(!stage.panelOpen) { "Panel zu" }
                check(s.doc.page(v.pid(v.currentPage())).strokes.size == strokes + 1) { "Klick auf die Seite zeichnet" }
                check(w.undoBtn.isEnabled); v.undo(); v.pen.color = before
            }
            // Werkzeug-Panels: je Werkzeug der obere Teil des Fensters, untereinander
            val tools = listOf(PcTool.PEN, PcTool.MARKER, PcTool.HILITE, PcTool.SHAPE, PcTool.TEXT, PcTool.TAPE, PcTool.LASSO, PcTool.ERASER)
            val sheet = BufferedImage(1280, 340 * tools.size, BufferedImage.TYPE_INT_RGB)
            tools.forEachIndexed { i, t ->
                SwingUtilities.invokeAndWait {
                    w.setTool(t)
                    w.stage.panelOpen = t !in setOf(PcTool.LASSO, PcTool.ERASER); w.validate()
                    val one = BufferedImage(1280, 860, BufferedImage.TYPE_INT_RGB); w.rootPane.paint(one.createGraphics())
                    sheet.createGraphics().drawImage(one.getSubimage(0, 0, 1280, 336), 0, i * 340, null)
                }
            }
            ImageIO.write(sheet, "png", File("build/panels-shot$sfx.png"))
            // halber Laptop-Bildschirm: Leiste und Formen-Panel brechen um, nichts ist abgeschnitten
            SwingUtilities.invokeAndWait {
                w.setSize(700, 760); w.setTool(PcTool.SHAPE)
                w.stage.panelOpen = true; repeat(2) { w.rootPane.invalidate(); w.validate() }; w.view!!.resized()
                val one = BufferedImage(700, 760, BufferedImage.TYPE_INT_RGB); w.rootPane.paint(one.createGraphics()); ImageIO.write(one, "png", File("build/narrow-shot$sfx.png"))
            }
            // Splitscreen: Skript links, Übungsblatt rechts (bedient), dahinter ein drittes Dokument mit gleichem Namen
            val h = File(tmp, "Vorlesung").apply { mkdirs() }.let { File(it, f.name) }
            org.apache.pdfbox.pdmodel.PDDocument().use { d -> d.addPage(org.apache.pdfbox.pdmodel.PDPage()); d.save(h) }
            SwingUtilities.invokeAndWait {
                w.setSize(1280, 860); w.setTool(PcTool.PEN); w.open(h); w.select(w.docs[0]); w.open(g); w.select(w.docs[0]); w.split(); w.select(w.docs[2]); w.validate()
                w.docs.forEach { it.view.resized() }
            }
            repeat(2) { SwingUtilities.invokeAndWait { w.rootPane.paint(img.createGraphics()) }; Thread.sleep(900) }
            SwingUtilities.invokeAndWait { w.validate(); w.docs.forEach { it.view.resized() }; w.rootPane.paint(img.createGraphics()) }
            ImageIO.write(img, "png", File("build/split-shot$sfx.png"))
            // Bibliothek, solange Tabs offen sind
            SwingUtilities.invokeAndWait { w.docs.forEach { it.pdfDirty = false }; w.toLibrary(); w.validate(); w.rootPane.paint(img.createGraphics()) }
            ImageIO.write(img, "png", File("build/tabs-shot$sfx.png"))
            // nicht über closeAll: das fragte beim ersten Speichern nach dem Ziel
            SwingUtilities.invokeAndWait { w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() }
        }
    }
}

/** Ohne Gradle starten (z. B. unter WSLg, wenn Windows gerade keine Fenster erlaubt): Pfad der PDF als Argument. */
fun main(args: Array<String>) { System.setProperty("windowPdf", args[0]); WindowShotTest().shot(); kotlin.system.exitProcess(0) }
