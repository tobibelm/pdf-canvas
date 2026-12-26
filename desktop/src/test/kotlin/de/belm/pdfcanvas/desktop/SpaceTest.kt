package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import java.awt.Component
import java.awt.Container
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.swing.AbstractButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JScrollBar
import javax.swing.SwingUtilities
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Den Bildschirm nutzen (Wunsch vom 25.12.2026): Seiten nebeneinander, Seitenleiste, Bildlaufleisten, Bibliothek über die volle Breite, Fenster wie zuletzt. */
class SpaceTest {
    private val tmp = Files.createTempDirectory("platz").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
    private val wins = ArrayList<MainWindow>()
    private fun window() = ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { pack(); setSize(1920, 1032); validate() } }.also { wins += it }
    private var w = window()
    @AfterTest fun end() = ui { wins.forEach { w -> w.ownedWindows.forEach { it.dispose() }; w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() } }

    private fun pdf(name: String, n: Int = 5, size: PDRectangle = PDRectangle.LETTER, contents: Boolean = false) = File(tmp, name).also { f ->
        PDDocument().use { d ->
            val ps = List(n) { i -> PDPage(size).also { p -> d.addPage(p); PDPageContentStream(d, p).use { c -> c.beginText(); c.setFont(PDType1Font.HELVETICA_BOLD, 40f); c.newLineAtOffset(60f, size.height - 100f); c.showText("Seite ${i + 1}"); c.endText() } } }
            if (contents) d.documentCatalog.documentOutline = PDDocumentOutline().apply {
                fun item(t: String, p: Int) = PDOutlineItem().apply { title = t; setDestination(ps[p]) }
                addLast(item("Grundlagen", 0).apply { addLast(item("Ohmsches Gesetz", 1)) }); addLast(item("Wechselstrom", 3))
            }
            d.save(f)
        }
    }
    private val slide = PDRectangle(960f, 540f)
    private fun open(f: File): OpenDoc = ui { w.open(f); w.cur!!.also { ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().putString("pcTarget_" + it.session.sha, f.path).commit() } }.also { paint() }
    private fun paint(): BufferedImage { val im = BufferedImage(w.width, w.height, BufferedImage.TYPE_INT_RGB); ui { repeat(2) { w.rootPane.invalidate(); w.validate() }; w.panes.forEach { it.view.resized() }; w.rootPane.paint(im.createGraphics()); w.refreshState() }; return im }
    private fun size(x: Int, y: Int) { ui { w.setSize(x, y) }; paint() }
    private fun all(c: Container): List<Component> = c.components.flatMap { listOf(it) + if (it is Container) all(it) else emptyList() }
    private fun button(tip: String) = all(w.stage.bar).filterIsInstance<AbstractButton>().single { it.toolTipText?.startsWith(L.t(tip)) == true }
    private fun PageView.box(i: Int) = Rectangle(Math.round(sx(-mL(i), i)), Math.round(sy(-mT(i), i)), Math.round((pageW(i) + mL(i)) * scale), Math.round((sizes[i].second + mT(i) + mB(i)) * scale))
    /** Menüpunkt mit dem Kürzel [k]. */
    private fun menu(k: String) = ui { (0 until w.jMenuBar.menuCount).flatMap { m -> w.jMenuBar.getMenu(m).menuComponents.toList() }.filterIsInstance<javax.swing.JMenuItem>().single { it.accelerator == javax.swing.KeyStroke.getKeyStroke(k) }.doClick(0) }
    private fun OpenDoc.ink(i: Int) = session.doc.page(session.doc.layout[i].id)

    @Test fun portraitPagesStandSideBySideInAWideWindow() {
        val d = open(pdf("skript.pdf")); val v = d.view
        assertEquals(2, v.cols); assertEquals(v.sy(0f, 0), v.sy(0f, 1)); assertEquals(v.sx(0f, 0), v.sx(0f, 2)); assertTrue(v.sy(0f, 2) > v.sy(792f, 1))
        assertTrue(v.sx(612f, 1) - v.sx(0f, 0) > v.width * 0.9f, "beide zusammen füllen die Breite: ${v.box(0)} ${v.box(1)} von ${v.width}")
        // rechts gezeichnet landet auf der rechten Seite, und die ist dann die aktuelle
        ui {
            w.setTool(PcTool.PEN); fun ev(id: Int, x: Float) = v.dispatchEvent(MouseEvent(v, id, 0L, 0, v.sx(x, 1).toInt(), v.sy(300f, 1).toInt(), 1, false, 1))
            ev(MouseEvent.MOUSE_PRESSED, 100f); ev(MouseEvent.MOUSE_DRAGGED, 200f); ev(MouseEvent.MOUSE_RELEASED, 200f)
        }
        assertEquals(1, d.ink(1).strokes.size); assertEquals(0, d.ink(0).strokes.size); assertEquals(100f, d.ink(1).strokes.single().x(0), 1f)
        paint(); assertTrue(all(w.stage.bar).any { it is JLabel && it.text == "2 / 5" })
        // blättern: immer eine Reihe weiter; auch die einzelne letzte Seite ist zu erreichen
        ui { v.goToPage(0); v.turnPage(1) }; assertTrue(v.sy(0f, 2) in 0f..30f); assertEquals(2, v.currentPage())
        ui { v.turnPage(-1) }; assertEquals(0, v.currentPage()); ui { v.goToPage(4) }; assertEquals(4, v.currentPage()); ui { v.goToPage(3) }; assertEquals(3, v.currentPage())
        // schmaleres Fenster: eine Spalte, dieselbe Seite bleibt im Bild – und zurück
        ui { v.goToPage(2) }; size(1200, 900); assertEquals(1, v.cols); assertEquals(2, v.currentPage()); assertTrue(v.sy(0f, 2) in -5f..40f, "${v.sy(0f, 2)}")
        size(1920, 1032); assertEquals(2, v.cols); assertEquals(2, v.currentPage())
        // eine einzige Seite steht allein in der Mitte
        val one = open(pdf("blatt.pdf", 1)).view; assertEquals(1, one.cols); assertEquals(one.width / 2f, one.sx(306f, 0), 12f)
    }

    @Test fun slidesFillTheWindowOneByOne() {
        val v = open(pdf("folien.pdf", 4, slide)).view
        assertEquals(1, v.cols); val b = v.box(0)
        assertTrue(b.y >= 0 && b.y + b.height <= v.height, "ganze Folie zu sehen: $b in ${v.width}×${v.height}")
        assertTrue(b.width > v.width * 0.9 || b.height > v.height * 0.85, "und so groß es geht: $b in ${v.width}×${v.height}")
        // vom Ende zurück: eine nach der anderen, auch wenn die letzte nicht ganz oben stehen kann
        ui { v.goToPage(3); v.turnPage(-1) }; assertEquals(2, v.currentPage()); ui { v.turnPage(1); v.turnPage(1) }; assertEquals(3, v.currentPage())
        ui { v.zoomAt(0.3f, 0f, 0f); v.goToPage(0); repeat(3) { v.turnPage(1) } }; assertEquals(3, v.currentPage(), "verkleinert sind alle zu sehen")
    }

    @Test fun pagesWithMarginsNeverOverlap() {
        val d = open(pdf("rand.pdf", 6)); val v = d.view
        ui { d.ink(0).apply { marginPt = 200f; marginB = 80f }; d.ink(1).apply { marginL = 90f; marginT = 60f }; d.ink(4).marginT = 40f; v.relayout(); v.fitWidth(); v.goToPage(0) }
        for (i in 0 until 6) for (j in 0 until i) assertFalse(v.box(i).intersects(v.box(j)), "Seite ${i + 1} über Seite ${j + 1}: ${v.box(i)} ${v.box(j)}")
        // Seiten einer Reihe stehen auf gleicher Höhe, und jeder Punkt gehört zu seiner Seite
        assertEquals(v.sy(0f, 0), v.sy(0f, 1)); assertEquals(v.sy(0f, 4), v.sy(0f, 5))
        for (i in 0 until 6) v.box(i).let { b -> for ((x, y) in listOf(b.x + 3 to b.y + 3, b.x + b.width - 3 to b.y + b.height - 3)) assertEquals(i, v.pageAt(x.toFloat(), y.toFloat()), "$x $y in $b") }
    }

    @Test fun theChoiceOfOneOrTwoPagesIsRemembered() {
        val v = open(pdf("skript.pdf")).view; val tip = "Zwei Seiten nebeneinander"; assertTrue(button(tip).isSelected)
        ui { v.goToPage(3); button(tip).doClick(0) }; paint(); assertEquals(1, v.cols); assertFalse(button(tip).isSelected); assertEquals(3, v.currentPage())
        // an die Breite angepasst: dieselbe Seite bleibt im Bild
        val before = v.scale; ui { v.fitWidth() }; assertTrue(v.scale > before); assertEquals(3, v.currentPage()); assertTrue(v.sy(0f, 3) in 0f..60f, "${v.sy(0f, 3)}")
        assertEquals(1, open(pdf("zweites.pdf", 7)).view.cols)
        // Folien haben ihre eigene Einstellung
        val s = open(pdf("folien.pdf", 4, slide)).view; ui { button(tip).doClick(0) }; paint(); assertEquals(2, s.cols); assertTrue(button(tip).isSelected)
        w = window(); assertEquals(1, open(pdf("drittes.pdf", 8)).view.cols); assertEquals(2, open(pdf("folien2.pdf", 3, slide)).view.cols)
        // zu schmal für zwei
        size(900, 800); assertEquals(1, w.view!!.cols); assertFalse(button(tip).isEnabled)
    }

    @Test fun insertedThingsLandOnTheCurrentPage() {
        val d = open(pdf("skript.pdf")); val v = d.view; assertEquals(2, v.cols)
        ui { v.goToPage(1); v.insertText("Ergebnis", de.belm.pdfcanvas.TextKind.TEXT) }
        d.ink(1).texts.single().let { assertTrue(it.x in 30f..400f && it.y in 0f..700f, "${it.x} ${it.y}") }
        ui { v.beginTextWith(de.belm.pdfcanvas.TextKind.TABLE, "a\tb"); v.commitText() }; assertTrue(d.ink(1).texts.last().x in 30f..400f); assertEquals(0, d.ink(0).texts.size)
        // stark vergrößert springt es auch waagerecht hin, und Blättern überspringt die rechte Seite nicht
        ui { v.zoomAt(3f, 0f, 0f); v.goToPage(0); v.turnPage(1) }; assertEquals(1, v.currentPage()); assertTrue(v.sx(0f, 1) in 0f..200f, "${v.sx(0f, 1)}")
        ui { v.goToPage(0); v.showSpot(1, 400f, 300f) }; assertTrue(v.sx(300f, 1) in 0f..v.width.toFloat() && v.sy(400f, 1) in 0f..v.height.toFloat())
    }

    /** Rand, Rückgängig, Tippen, Speichern: gemeint ist die Seite, die man benutzt, auch wenn in der Fenstermitte schon die nächste Reihe steht. */
    @Test fun pageActionsStayOnThePageInUse() {
        val d = open(pdf("skript.pdf", 8)); val v = d.view
        fun use(i: Int) = ui { v.scrollBy(0f, v.sy(0f, 2) - 300f); for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) v.dispatchEvent(MouseEvent(v, id, 0, 0, v.sx(300f, i).toInt(), 100, 1, false, 1)) }
        use(1); assertEquals(1, v.currentPage()); val y = v.sy(700f, 1)
        ui { PageOps.cycleMargin(v); v.relayout(); PageOps.cycleMargin(v) }
        assertEquals(612f, d.ink(1).marginPt, 1f); assertEquals(0f, d.ink(2).marginPt); assertEquals(1, v.currentPage())
        ui { v.undo(); v.undo() }; assertEquals(1, v.currentPage()); assertEquals(0f, d.ink(1).marginPt); assertEquals(y, v.sy(700f, 1), 3f)
        // tippen: der Cursor ist im Bild, es rollt nichts – die Seite bleibt die aktuelle
        ui { w.setTool(PcTool.TEXT) }; use(1); ui { v.typeText("abc") }; assertEquals(1, v.currentPage()); ui { v.commitText(); w.setTool(PcTool.MOUSE) }
        // gerollt: jetzt gilt die Mitte
        ui { v.scrollBy(0f, 1f) }; assertEquals(2, v.currentPage())
    }

    /** Vom Tablet kommt weiter vorn eine Seite dazu: hier bleibt dieselbe Seite an derselben Stelle – auch für eine Frage, die gerade offen ist. */
    @Test fun samePageAfterAMergeAddsOneBefore() {
        val d = open(pdf("skript.pdf", 8)); val v = d.view; val doc = d.session.doc
        fun merge(at: Int) { doc.layout.add(at, de.belm.pdfcanvas.PageRef(doc.nextId(), -1, 0, 612f, 792f, de.belm.pdfcanvas.Paper.DEFAULT)); v.relayout() }
        ui { v.goToPage(4); v.scrollBy(0f, 150f) }; val id = v.pid(4); val y = v.sy(0f, 4)
        ui { merge(0) }; assertEquals(id, v.pid(v.currentPage())); assertEquals(y, v.sy(0f, 5), 1.5f)
        var meant = -1; ui { w.askPage(v, { merge(1); true }) { p, _ -> meant = v.pid(p) } }; assertEquals(id, meant)
        // die Seite selbst ist inzwischen weg: dann lieber nichts
        meant = -1; ui { w.askPage(v, { doc.layout.removeAll { it.id == id }; v.relayout(); true }) { p, _ -> meant = v.pid(p) } }; assertEquals(-1, meant)
        // eine gelöschte Seite steht nach „Rückgängig“ wieder vor einem
        ui { v.goToPage(2); PageOps.deletePage(v, 2); v.undo() }; assertEquals(2, v.currentPage()); assertTrue(v.sy(0f, 2) in -5f..60f, "${v.sy(0f, 2)}")
    }

    @Test fun severalPicturesLandOnOnePage() {
        val d = open(pdf("skript.pdf")); val v = d.view
        val pics = (1..3).map { i -> File(tmp, "bild$i.png").also { javax.imageio.ImageIO.write(BufferedImage(120, 90, BufferedImage.TYPE_INT_RGB), "png", it) } }
        ui { v.goToPage(0); w.insertFiles(pics, d, null) }; assertEquals(3, d.ink(0).images.size); assertEquals(0, d.ink(1).images.size)
        assertEquals(3, d.ink(0).images.map { it.x to it.y }.distinct().size, "nicht genau übereinander")
        // dicht am rechten Rand losgelassen: auch der Rest bleibt auf dieser Seite
        ui { w.insertFiles(pics, d, java.awt.Point(v.sx(605f, 0).toInt(), v.sy(300f, 0).toInt())) }; assertEquals(6, d.ink(0).images.size)
    }

    /** Nur die Höhe geändert: Folien passen sich gleich an – und nicht erst beim nächsten Rückgängig oder Speichern. */
    @Test fun slidesFollowTheHeightOfTheWindow() {
        val v = open(pdf("folien.pdf", 4, slide)).view; size(1920, 760); val s = v.scale
        assertTrue(v.box(0).let { it.y >= 0 && it.y + it.height <= v.height }, "ganze Folie: ${v.box(0)} in ${v.height}"); ui { v.relayout() }; assertEquals(s, v.scale)
        ui { v.zoomAt(1.5f, 0f, 0f) }; val own = v.scale; size(1920, 1032); assertEquals(own, v.scale, "selbst gezoomt bleibt")
    }

    @Test fun bookmarksFromTheTabletAppear() {
        val d = open(pdf("skript.pdf")); val side = w.stage.side; menu("ctrl B"); val list = all(side).filterIsInstance<JList<*>>().single()
        ui { side.tick(); d.session.doc.bookmarks[d.view.pid(2)] = "Vom Tablet"; d.view.relayout(); side.tick() }; assertEquals(1, ui { list.model.size })
        ui { d.session.doc.bookmarks[d.view.pid(2)] = "Umbenannt"; side.tick() }; assertTrue("Umbenannt" in ui { "${list.model.getElementAt(0)}" })
        ui { d.session.doc.bookmarks.clear(); side.tick() }; assertEquals(0, ui { list.model.size })
    }

    /** Nachtmodus und Design gelten auch für das, was gerade nicht vorn ist. */
    @Test fun newColoursReachEverything() {
        val d = open(pdf("skript.pdf")); val old = javax.swing.RepaintManager.currentManager(w); val dirty = HashSet<Component>()
        val night = ui { (0 until w.jMenuBar.menuCount).flatMap { m -> w.jMenuBar.getMenu(m).menuComponents.toList() }.filterIsInstance<javax.swing.JMenuItem>().single { it.accelerator == javax.swing.KeyStroke.getKeyStroke("ctrl D") } }
        ui {
            javax.swing.RepaintManager.setCurrentManager(object : javax.swing.RepaintManager() { override fun addDirtyRegion(c: javax.swing.JComponent, x: Int, y: Int, w: Int, h: Int) { dirty += c } })
            try { night.doClick(0) } finally { javax.swing.RepaintManager.setCurrentManager(old) }
        }
        val seen = generateSequence<Component>(w.stage.side.pages) { it.parent }.toSet(); assertTrue(dirty.any { it in seen }, "Seitenbilder in den alten Farben: ${dirty.map { it.javaClass.simpleName }}")
        ui { night.doClick(0) }
        ui { w.toLibrary() }
        try {
            ui { setupLook(true); w.restyle() }; val bar = d.view.components.filterIsInstance<JScrollBar>().first(); val im = BufferedImage(bar.width, bar.height, BufferedImage.TYPE_INT_RGB)
            // oben im Dokument sitzt der Griff oben, unten ist die Schiene zu sehen
            ui { assertEquals(0, bar.value); bar.doLayout(); bar.paint(im.createGraphics()) }; assertEquals(Theme.DESK.rgb, im.getRGB(1, bar.height - 5), "Bildlaufleiste der Seite")
        } finally { ui { setupLook(false); w.restyle() } }
    }

    @Test fun scrollBarsFollowAndMoveThePage() {
        val v = open(pdf("skript.pdf")).view; val bars = v.components.filterIsInstance<JScrollBar>()
        val down = bars.single { it.orientation == JScrollBar.VERTICAL }; val side = bars.single { it.orientation == JScrollBar.HORIZONTAL }
        assertTrue(down.isVisible && !side.isVisible); assertEquals(v.width, down.x + down.width); assertTrue(v.box(1).let { it.x + it.width } <= down.x, "die Leiste verdeckt nichts")
        val top = down.value; ui { v.scrollBy(0f, 300f) }; assertEquals(top + 300, down.value)
        ui { down.value = down.maximum }; assertTrue(v.box(4).let { it.y + it.height } in 0..v.height, "Ende des Dokuments"); ui { down.value = 0 }; assertTrue(v.box(0).y in 0..20)
        ui { v.zoomAt(3f, 0f, 0f) }; paint(); assertTrue(side.isVisible); val x = v.sx(0f, 0); ui { side.value += 200 }; assertEquals(x - 200, v.sx(0f, 0), 1.5f)
        // passt alles ins Bild, gibt es nichts zu rollen
        val one = open(pdf("folie.pdf", 1, slide)).view; assertTrue(one.components.filterIsInstance<JScrollBar>().none { it.isVisible })
    }

    @Test fun thumbnailsNextToTheDocument() {
        val d = open(pdf("skript.pdf", 12)); val v = d.view; val side = w.stage.side
        assertTrue(side.isVisible && side.x == 0 && side.y == w.stage.bar.height && side.width in 150..260); assertEquals(side.width, v.x); assertEquals(w.stage.width, v.x + v.width)
        val list = side.pages; assertEquals(12, list.count)
        ui { list.cell(6).let { c -> list.dispatchEvent(MouseEvent(list, MouseEvent.MOUSE_PRESSED, 0L, 0, c.centerX.toInt(), c.centerY.toInt(), 1, false, 1)) } }; assertEquals(6, v.currentPage())
        // die aktuelle Seite rollt in der Leiste mit
        ui { v.goToPage(11) }; paint(); assertTrue(list.visibleRect.intersects(list.cell(11)) && !list.visibleRect.intersects(list.cell(0)))
        // neue Seite: erscheint auch hier
        ui { PageOps.insertBlank(v, 0, de.belm.pdfcanvas.Paper.DEFAULT) }; paint(); assertEquals(13, list.count)
        // schmal oder geteilt: von selbst zu; F4 oder der Knopf öffnet sie, das wird gemerkt
        open(pdf("b.pdf")); ui { w.split() }; paint(); assertFalse(side.isVisible); ui { w.split() }; paint(); assertTrue(side.isVisible)
        size(1200, 900); assertFalse(side.isVisible); assertEquals(0, w.view!!.x); assertFalse(button("Seitenleiste").isSelected)
        menu("F4"); paint(); assertTrue(side.isVisible); assertTrue(button("Seitenleiste").isSelected)
        w = window(); size(1200, 900); open(pdf("c.pdf")); assertTrue(w.stage.side.isVisible); ui { button("Seitenleiste").doClick(0) }; paint(); assertFalse(w.stage.side.isVisible)
        size(1920, 1032); assertFalse(w.stage.side.isVisible, "zugemacht bleibt zu")
    }

    @Test fun thumbnailsShowPageAndNotes() {
        val d = open(pdf("skript.pdf")); val list = w.stage.side.pages
        ui { d.ink(0).strokes.add(Stroke(Tool.PEN, 0xFFD32F2F.toInt()).apply { add(100f, 500f, 20f); add(500f, 500f, 20f) }) }
        fun shot() = BufferedImage(list.width, list.height, BufferedImage.TYPE_INT_RGB).also { im -> ui { list.paint(im.createGraphics()) } }
        shot(); val until = System.nanoTime() + 20_000_000_000; var dark = 0; var red = 0
        while (System.nanoTime() < until && dark < 5) { Thread.sleep(100); val im = shot(); val c = list.cell(0); dark = 0; red = 0
            for (y in c.y until c.y + c.height / 2) for (x in c.x + 8 until c.x + c.width - 8) Color(im.getRGB(x, y)).let { if (it.red < 90 && it.green < 90 && it.blue < 90) dark++ }
            for (y in c.y until c.y + c.height) for (x in c.x until c.x + c.width) Color(im.getRGB(x, y)).let { if (it.red > 180 && it.green < 90 && it.blue < 90) red++ } }
        assertTrue(dark >= 5, "Überschrift der Seite"); assertTrue(red > 20, "der rote Strich: $red")
    }

    @Test fun contentsAndBookmarksInTheSideBar() {
        val d = open(pdf("skript.pdf", contents = true)); val v = d.view; val side = w.stage.side
        ui { d.session.doc.bookmarks[v.pid(4)] = "Prüfung" }; menu("ctrl B")
        @Suppress("UNCHECKED_CAST") val list = all(side).filterIsInstance<JList<*>>().single() as JList<Any>
        val until = System.nanoTime() + 20_000_000_000; while (System.nanoTime() < until && ui { list.model.size } < 4) Thread.sleep(50)
        fun rows() = ui { List(list.model.size) { (list.cellRenderer.getListCellRendererComponent(list, list.model.getElementAt(it), it, false, false) as JLabel).text } }
        assertEquals(4, rows().size, "${rows()}"); assertTrue("Prüfung" in rows()[0] && "Ohmsches Gesetz" in rows()[2] && rows()[2].startsWith("  "), "${rows()}")
        assertTrue(side.isVisible); assertTrue(ui { side.showsContents }, "Inhalt statt Seiten")
        ui { list.selectedIndex = 3 }; assertEquals(3, v.currentPage()); ui { list.selectedIndex = 0 }; assertEquals(4, v.currentPage())
        // Seite davor gelöscht: die Einträge zeigen weiter auf ihre Seiten
        ui { PageOps.deletePage(v, 0); list.selectedIndex = 0 }; assertEquals(3, v.currentPage())
        // anderes Dokument: sein Inhalt
        open(pdf("leer.pdf")); ui { }; assertTrue(rows().none { "Ohmsches" in it }, "${rows()}")
    }

    @Test fun libraryUsesTheWholeWidth() {
        fun tiles() = ui { all(w.contentPane).filterIsInstance<Tile>().map { SwingUtilities.convertRectangle(it.parent, it.bounds, w.contentPane) } }
        for (i in 1..20) DocSession.open(ctx, Store(ctx), pdf("Heft $i.pdf", i)).let { Store(ctx).touchRecent("file:" + File(tmp, "Heft $i.pdf").path, "Heft $i.pdf", it.sha); it.close() }
        w = window(); paint(); val room = w.contentPane.width; val title = ui { all(w.contentPane).filterIsInstance<JLabel>().single { it.text == "PDF Canvas" }.let { SwingUtilities.convertPoint(it, 0, 0, w.contentPane).x } }
        val row = tiles().groupBy { it.y }.values.first(); assertTrue(row.size >= 8, "${row.size} nebeneinander")
        assertEquals(title, row.minOf { it.x }, "bündig mit der Kopfzeile"); assertTrue(room - row.maxOf { it.x + it.width } in 20..48, "rechts bleiben ${room - row.maxOf { it.x + it.width }} px")
        val gaps = row.sortedBy { it.x }.zipWithNext { a, b -> b.x - a.x - a.width }; assertTrue(gaps.max() - gaps.min() <= 1 && gaps.min() >= 12, "$gaps")
        // letzte, nicht volle Reihe: genau unter den anderen
        assertTrue(tiles().all { t -> row.any { it.x == t.x && it.width == t.width } })
        // Fenster gezogen: schon beim ersten Aufbau passt jede Reihe ganz hinein
        ui { w.setSize(700, 800); w.validate(); all(w.contentPane).filterIsInstance<Tile>().forEach { assertTrue(it.y + it.height <= it.parent.height && it.parent.y + it.parent.height <= it.parent.parent.height, "${it.bounds} in ${it.parent.bounds} in ${it.parent.parent.bounds}") } }
        for (x in listOf(640, 900, 1366)) { size(x, 800); val v = w.contentPane.width; assertTrue(tiles().all { it.x >= 0 && it.x + it.width <= v - 8 }, "$x: ${tiles().maxOf { it.x + it.width }} von $v") }
    }

    @Test fun fitToWidthStaysWhenTheWindowChanges() {
        val v = open(pdf("skript.pdf")).view; ui { v.fitWidth() }
        fun fits(what: String) { val s = v.scale; ui { v.fitWidth() }; assertEquals(v.scale, s, 1e-4f, what) }
        for (x in listOf(1700, 1000, 1920)) { size(x, 900); fits("$x") }
        ui { w.stage.sideOpen = false }; paint(); fits("ohne Seitenleiste")
        // selbst gezoomt: bleibt
        ui { v.zoomAt(0.5f, 0f, 0f) }; val own = v.scale; size(1500, 900); assertEquals(own, v.scale)
    }

    @Test fun smallScreensStartWithOnePage() {
        val tip = "Zwei Seiten nebeneinander"
        fun small() { size(1440, 900); ui { w.stage.sideOpen = false } }
        small(); val v = open(pdf("skript.pdf")).view; assertEquals(1, v.cols); assertTrue(button(tip).isEnabled)
        // gewählt ist gewählt, auch beim nächsten Mal
        ui { button(tip).doClick(0) }; paint(); assertEquals(2, v.cols)
        w = window(); small(); assertEquals(2, open(pdf("zweites.pdf", 7)).view.cols)
    }

    @Test fun libraryHeaderFitsEveryWindow() {
        for (x in listOf(620, 700, 1000, 1920)) {
            size(x, 600); val all = ui { all(w.contentPane) }; fun at(c: Component) = SwingUtilities.convertRectangle(c.parent, c.bounds, w.contentPane)
            val title = at(all.filterIsInstance<JLabel>().single { it.text == "PDF Canvas" }); val field = at(all.filterIsInstance<javax.swing.JTextField>().single())
            assertFalse(title.intersects(field), "$x: $title, $field"); assertTrue(field.width >= 80, "$x: ${field.width}")
            val buttons = all.filterIsInstance<AbstractButton>().map(::at).filter { it.y < field.y + field.height && it.y + it.height > field.y }; assertTrue(buttons.size >= 4)
            assertTrue(buttons.all { !it.intersects(field) && it.x + it.width <= w.contentPane.width }, "$x: $buttons")
        }
    }

    @Test fun noLabelIsCutOff() {
        open(pdf("skript.pdf")); w = window(); paint()
        val cut = ui { all(w.contentPane).filterIsInstance<javax.swing.JLabel>().filter { it.width > 0 && !it.text.isNullOrBlank() } }.also { assertTrue(it.size > 2, "${it.size} Schilder") }.mapNotNull { l ->
            val im = BufferedImage(l.width + 60, l.height, BufferedImage.TYPE_INT_RGB); val bg = 0x123456
            ui { im.createGraphics().apply { color = java.awt.Color(bg); fillRect(0, 0, im.width, im.height) }.let { l.paint(it) } }
            val right = (im.width - 1 downTo 0).firstOrNull { x -> (0 until im.height).any { y -> im.getRGB(x, y) and 0xFFFFFF != bg } } ?: -1
            if (right >= l.width) "${l.text}: ${l.width} breit, Schrift bis $right, bevorzugt ${l.preferredSize.width}, ${l.font}" else null
        }
        assertEquals(emptyList(), cut)
    }

    @Test fun windowComesBackAsItWas() {
        val one = listOf(Rectangle(0, 0, 1920, 1032)); val two = one + Rectangle(1920, 0, 2560, 1400)
        // erster Start: der ganze Bildschirm
        assertEquals(null to true, MainWindow.placeOf(null, one)); assertEquals(null to true, MainWindow.placeOf("Unsinn", one))
        assertEquals(Rectangle(100, 50, 1300, 800) to false, MainWindow.placeOf("100 50 1300 800 false", one)); assertEquals(Rectangle(100, 50, 1300, 800) to true, MainWindow.placeOf("100 50 1300 800 true", one))
        // der zweite Bildschirm ist nicht mehr da: nicht im Unsichtbaren öffnen
        assertEquals(Rectangle(2500, 100, 1300, 800) to false, MainWindow.placeOf("2500 100 1300 800 false", two)); assertEquals(null to true, MainWindow.placeOf("2500 100 1300 800 false", one))
        assertEquals(Rectangle(-7, 0, 960, 1040) to false, MainWindow.placeOf("-7 0 960 1040 false", one), "an den Rand gelegt")
        assertEquals(null to true, MainWindow.placeOf("0 0 2500 1300 false", one), "war auf einem größeren Bildschirm")
        assertEquals(null to true, MainWindow.placeOf("100 -400 1300 800 false", one), "Titelleiste über dem Rand: nicht zu fassen")
    }
}
private typealias Color = java.awt.Color
