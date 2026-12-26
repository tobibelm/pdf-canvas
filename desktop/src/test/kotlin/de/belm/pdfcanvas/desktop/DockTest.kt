package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.awt.Component
import java.awt.Container
import java.awt.Rectangle
import java.io.File
import java.nio.file.Files
import javax.swing.AbstractButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Leiste fest oben über die ganze Breite (Vorbild Acrobat): nichts abgeschnitten, nichts übereinander, die Werkzeuge stehen still. */
class DockTest {
    private val tmp = Files.createTempDirectory("dock").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
    private val w = ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { pack() } }
    @AfterTest fun end() = ui { w.ownedWindows.forEach { it.dispose() }; w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() }

    private fun open(name: String = "a.pdf", pages: Int = 3): PageView {
        val f = File(tmp, name); PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; d.save(f) }
        return ui { w.open(f); w.view!! }
    }
    private fun size(width: Int, height: Int = 900) = ui { w.setSize(width, height); lay() }
    private fun lay() = repeat(2) { w.rootPane.invalidate(); w.validate() }

    private val bar get() = generateSequence(w.toolButtons[PcTool.PEN]!! as Component) { it.parent }.first { it.parent === w.stage }
    private fun all(c: Container): List<Component> = c.components.flatMap { listOf(it) + if (it is Container) all(it) else emptyList() }
    /** Alles, was man in der Leiste sieht und anklickt. */
    private fun parts() = all(bar as Container).filter { it is AbstractButton || it is JLabel || it is Swatch }
    private fun at(c: Component) = SwingUtilities.convertRectangle(c.parent, c.bounds, w.stage)
    private fun tip(c: Component) = (c as? JComponent)?.toolTipText ?: (c as? AbstractButton)?.text ?: "?"
    private fun named(t: String) = parts().firstOrNull { tip(it).startsWith(t) }

    @Test fun barSitsAtTheTopOverTheWholeWidth() {
        val v = open()
        for (width in listOf(1920, 1366, 1000, 640)) for (t in listOf(PcTool.PEN, PcTool.LASSO, PcTool.SHAPE, PcTool.HAND)) {
            size(width); ui { w.setTool(t); lay() }
            ui {
                val b = bar.bounds
                assertEquals(Rectangle(0, 0, w.stage.width, b.height), b, "$width $t")
                assertTrue(v.y >= b.height, "$width: Seite beginnt unter der Leiste, ${v.y} < ${b.height}")
                val ps = parts(); assertTrue(ps.size > 15)
                for (p in ps) assertTrue(b.contains(at(p)) && p.width > 0, "$width $t: „${tip(p)}“ abgeschnitten: ${at(p)} in $b")
                for (i in ps.indices) for (k in 0 until i) assertFalse(at(ps[i]).intersects(at(ps[k])), "$width $t: „${tip(ps[i])}“ über „${tip(ps[k])}“")
                w.toolButtons.values.forEach { assertEquals(44 to 44, it.width to it.height) }
            }
        }
    }

    @Test fun oneRowOnCommonScreens() {
        open()
        // die kleinste: Laptop mit 1366 Pixeln, Fenster maximiert (dann ohne Rahmen)
        for (width in listOf(1920, 1536, 1440, 1366 + w.insets.left + w.insets.right)) { size(width); ui { assertTrue(bar.height < 60, "$width: eine Zeile, ist ${bar.height}") } }
        // Werkzeuge mitten im Fenster, wenn Platz ist
        size(1920); ui {
            val x = w.toolButtons.values.filter { it.parent != null }.map { at(it) }
            assertTrue(abs((x.minOf { it.x } + x.maxOf { it.x + it.width }) / 2 - w.stage.width / 2) < 60, "mittig: ${x.minOf { it.x }}…${x.maxOf { it.x + it.width }}")
        }
    }

    @Test fun toolsStayPutWhateverTheirSettings() {
        val v = open()
        for (width in listOf(1920, 1366, 1000, 640)) {
            size(width)
            fun places() = ui { lay(); w.toolButtons.mapValues { at(it.value) } to (bar.height to v.bounds) }
            val first = places()
            for (t in PcTool.entries) { ui { w.setTool(t) }; assertEquals(first, places(), "$width $t") }
            for (k in de.belm.pdfcanvas.Shape.entries) { ui { v.shapeKind = k; w.setTool(PcTool.SHAPE) }; assertEquals(first, places(), "$width $k") }
            for ((k, _) in MainWindow.MARKS) { ui { v.hiliteKind = k; w.setTool(PcTool.HILITE) }; assertEquals(first, places(), "$width Markierung $k") }
            ui { v.goToPage(2); w.refreshState() }; assertEquals(first, places(), "$width Seite 3")
        }
    }

    @Test fun pageAndZoomAreInTheBarAndTheCornerIsFree() {
        val v = open(); size(1920)
        for (t in listOf("Vorherige Seite", "Nächste Seite", "Verkleinern", "Vergrößern", "An Breite anpassen", "Suchen", "Speichern", "Rückgängig")) assertNotNull(ui { named(L.t(t)) }, t)
        ui {
            assertTrue(at(named(L.t("Nächste Seite"))!!).x > at(w.toolButtons[PcTool.TEXT]!!).x, "rechts von den Werkzeugen")
            assertTrue(at(named(L.t("Speichern"))!!).x < at(w.toolButtons[PcTool.PEN]!!).x, "links von den Werkzeugen")
            assertTrue(SwingUtilities.isDescendingFrom(w.stage.getComponentAt(w.stage.width - 60, w.stage.height - 20), v), "unten rechts liegt nichts über der Seite")
            (named(L.t("Nächste Seite")) as AbstractButton).doClick(0); assertEquals(1, v.currentPage())
        }
    }

    /** Der Status steht fest neben den Tabs, auf der Seite liegt nichts; lange Meldungen stehen ganz im Hinweis. */
    @Test fun statusIsDockedNextToTheTabs() {
        val v = open(); val d = w.cur!!
        fun label() = all(w.contentPane).filterIsInstance<JLabel>().single { it.text == d.status }
        for (width in listOf(1920, 1000, 640)) {
            size(width); ui {
                val l = label(); assertFalse(SwingUtilities.isDescendingFrom(l, w.stage), "nicht auf der Seite")
                assertTrue(l.width >= l.getFontMetrics(l.font).stringWidth(l.text), "$width: „${l.text}“ ist ganz zu lesen, ${l.width} px")
                assertTrue(SwingUtilities.isDescendingFrom(SwingUtilities.getDeepestComponentAt(w.stage, v.x + 20, w.stage.height - 20), v), "unten links liegt nichts über der Seite")
            }
        }
        ui { d.status = "Nicht hochgeladen (Server antwortet nicht) – Notizen sind hier gesichert"; lay(); assertEquals(d.status, label().toolTipText) }
        // in der Bibliothek gilt er für nichts
        ui { all(w.tabs.getClientProperty("JTabbedPane.leadingComponent") as Container).filterIsInstance<AbstractButton>().single().doClick(0); assertTrue(all(w.tabs).filterIsInstance<JLabel>().all { it.text.isNullOrBlank() }) }
    }

    @Test fun allMenusFitTheSmallestWindow() {
        open(); size(1); ui { lay() }
        // halber Bildschirm bei 1920×1080 mit 150 %, samt unsichtbarem Rand (unter Linux sind die Schriften breiter)
        if (System.getProperty("os.name").startsWith("Windows")) assertTrue(w.minimumSize.width <= 654, "${w.minimumSize.width}")
        ui { val b = w.jMenuBar; for (i in 0 until b.menuCount) b.getMenu(i).let { m -> assertTrue(m.width >= m.preferredSize.width && b.visibleRect.contains(m.bounds), "${w.width}: „${m.text}“ abgeschnitten, ${m.bounds} in ${b.visibleRect}, nötig ${b.preferredSize.width}") } }
    }

    @Test fun libraryIsInFrontOfTheTabs() {
        val v = open(); size(1200)
        ui {
            val home = w.tabs.getClientProperty("JTabbedPane.leadingComponent") as Container
            val b = (listOf<Component>(home) + all(home)).filterIsInstance<AbstractButton>().single()
            assertTrue(b.toolTipText.startsWith(L.t("Bibliothek"))); assertFalse(b.isSelected)
            b.doClick(0); assertNull(w.cur, "Bibliothek ist zu sehen"); assertTrue(b.isSelected)
            b.doClick(0); assertNull(w.cur); assertTrue(b.isSelected, "bleibt markiert")
            w.tabs.selectedIndex = 0; assertTrue(w.view === v); assertFalse(b.isSelected)
        }
    }

    @Test fun settingsDropFromTheBar() {
        open()
        for (width in listOf(1920, 1000, 640)) for (t in listOf(PcTool.PEN, PcTool.MARKER, PcTool.HILITE, PcTool.SHAPE, PcTool.TEXT)) {
            size(width); ui { w.setTool(t); w.stage.panelOpen = true; lay() }
            ui {
                val p = w.panel.bounds; val chip = at(parts().first { it is Chip })
                assertTrue(p.x >= 0 && p.x + p.width <= w.stage.width, "$width $t: im Fenster, $p")
                assertTrue(p.y in bar.height - 12..bar.height + 4, "$width $t: direkt unter der Leiste, $p")
                assertTrue(p.x < chip.x + chip.width && p.x + p.width > chip.x, "$width $t: unter seinem Knopf, $p, Knopf $chip")
                w.stage.panelOpen = false
            }
        }
    }
}
