package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.CharBox
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.ImageItem
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Shape
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.TextBox
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.AbstractButton
import javax.swing.JMenuItem
import javax.swing.SwingUtilities
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Maus-Modus (Wunsch vom 25.12.2026): nichts zeichnen, sondern Text und Notizen mit der Maus markieren, wie in anderen Programmen. */
class MouseModeTest {
    private val tmp = Files.createTempDirectory("maus").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
    private val w = ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { pack(); setSize(1200, 900); validate() } }
    @AfterTest fun end() = ui { w.ownedWindows.forEach { it.dispose() }; w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() }

    /** Zeichen der ersten Seite. */
    private var cs: List<CharBox> = emptyList()
    private val lines = listOf("Ohmsches Gesetz gilt hier", "Zweite Zeile mit Text", "Schluss")
    private fun open(read: Boolean = true): OpenDoc {
        val f = File(tmp, "a.pdf")
        PDDocument().use { d ->
            repeat(2) {
                val p = PDPage(); d.addPage(p)
                PDPageContentStream(d, p).use { c -> lines.forEachIndexed { i, t -> c.beginText(); c.setFont(PDType1Font.HELVETICA, 14f); c.newLineAtOffset(72f, 700f - 20f * i); c.showText(t); c.endText() } }
            }
            d.save(f)
        }
        val d = ui { w.open(f); w.cur!!.also { ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().putString("pcTarget_" + it.session.sha, f.path).commit() } }
        paint()
        val l = CountDownLatch(1); ui { d.view.pageChars(0) { cs = it; l.countDown() } }; assertTrue(l.await(10, TimeUnit.SECONDS))
        if (read) { awaitText(d.view); ui { ev(d.view, MouseEvent.MOUSE_MOVED, 300f, 500f, button = 0) } }
        return d
    }
    private fun await(what: String, ok: () -> Boolean) { val end = System.nanoTime() + 10_000_000_000; while (!ui(ok)) { assertTrue(System.nanoTime() < end, "zu lange: $what"); Thread.sleep(20) } }
    /** Gelesen ist der Text der Seite, sobald der Mauszeiger darüber zum Textzeiger wird. */
    private fun awaitText(v: PageView) = at("Gesetz").let { (x, y) -> await("Text lesen") { ev(v, MouseEvent.MOUSE_MOVED, x, y, button = 0); v.cursor.type == Cursor.TEXT_CURSOR } }
    private fun paint() = ui { w.validate(); w.docs.forEach { it.view.resized() }; w.rootPane.paint(BufferedImage(1200, 900, BufferedImage.TYPE_INT_RGB).createGraphics()) }
    private fun OpenDoc.page(i: Int = 0) = session.doc.page(session.doc.layout[i].id)
    private fun ev(v: PageView, id: Int, x: Float, y: Float, button: Int = 1, clicks: Int = 1, dx: Int = 0, mods: Int = 0) =
        v.dispatchEvent(MouseEvent(v, id, System.currentTimeMillis(), mods, Math.round(v.sx(x, 0)) + dx, Math.round(v.sy(y, 0)), clicks, false, button))
    private fun drag(v: PageView, x0: Float, y0: Float, x1: Float, y1: Float, button: Int = 1) = ui {
        ev(v, MouseEvent.MOUSE_PRESSED, x0, y0, button)
        for (k in 1..8) ev(v, MouseEvent.MOUSE_DRAGGED, x0 + (x1 - x0) * k / 8, y0 + (y1 - y0) * k / 8, button)
        ev(v, MouseEvent.MOUSE_RELEASED, x1, y1, button)
    }
    private fun click(v: PageView, x: Float, y: Float, n: Int = 1, button: Int = 1) = ui { for (k in 1..n) { ev(v, MouseEvent.MOUSE_PRESSED, x, y, button, k); ev(v, MouseEvent.MOUSE_RELEASED, x, y, button, k) } }
    private fun at(s: String, end: Boolean = false): Pair<Float, Float> {
        val t = String(CharArray(cs.size) { cs[it].ch }); val k = t.indexOf(s).also { check(it >= 0) { "$s in „$t“" } }
        return cs[if (end) k + s.length - 1 else k].let { (if (end) it.x1 - 1f else it.x0 + 1f) to (it.y0 + it.y1) / 2 }
    }
    private fun markWords(v: PageView, a: String, b: String = a) { val (x0, y0) = at(a); val (x1, y1) = at(b, true); drag(v, x0, y0, x1, y1) }
    private fun key(v: PageView, code: Int) = ui { KeyEvent(v, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED).also { e -> v.keyListeners.forEach { it.keyPressed(e) } }.isConsumed }
    /** Taste am Fenster (wenn die Seite sie nicht selbst nimmt). */
    private fun press(k: String) = ui { w.rootPane.actionMap.get(k).actionPerformed(null) }
    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, tool: Tool = Tool.PEN, width: Float = 1.4f) = Stroke(tool, 0xFF0D33BF.toInt()).apply { add(x0, y0, width); add(x1, y1, width) }
    private fun all(c: Container): List<Component> = c.components.flatMap { listOf(it) + if (it is Container) all(it) else emptyList() }
    private fun options() = ui { all(w.stage.bar.options) }
    private fun pick(s: Component) = ui { s.dispatchEvent(MouseEvent(s, MouseEvent.MOUSE_PRESSED, 0, 0, 3, 3, 1, false, 1)) }

    @Test fun startsWithTheMouseAndAClickLeavesNoTrace() {
        val d = open(); val v = d.view
        assertEquals(PcTool.MOUSE, v.tool); assertTrue(w.toolButtons[PcTool.MOUSE]!!.isSelected)
        click(v, 300f, 500f); drag(v, 300f, 500f, 400f, 600f)
        assertFalse(d.page().hasContent); assertFalse(v.history.canUndo); assertFalse(d.dirty); assertTrue(options().isEmpty(), "nichts gewählt, nichts einzustellen")
    }

    @Test fun secondClickOnAToolLeadsBackToTheMouse() {
        val v = open().view; val mouse = w.toolButtons[PcTool.MOUSE]!!
        for (t in listOf(PcTool.PEN, PcTool.MARKER, PcTool.HILITE, PcTool.SHAPE, PcTool.ERASER, PcTool.LASSO, PcTool.TEXT, PcTool.HAND)) {
            val b = w.toolButtons[t]!!
            ui { b.doClick(0) }; assertEquals(t, v.tool); assertTrue(b.isSelected); assertFalse(w.stage.panelOpen)
            ui { b.doClick(0) }; assertEquals(PcTool.MOUSE, v.tool, "$t"); assertTrue(mouse.isSelected && !b.isSelected); assertFalse(w.stage.panelOpen)
        }
        // eine Taste wählt nur; Esc schließt erst die Einstellungen, dann geht es zur Maus
        press("P"); press("P"); assertEquals(PcTool.PEN, v.tool)
        ui { w.stage.panelOpen = true }; press("ESCAPE"); assertFalse(w.stage.panelOpen); assertEquals(PcTool.PEN, v.tool)
        press("ESCAPE"); assertEquals(PcTool.MOUSE, v.tool); press("E"); press("V"); assertEquals(PcTool.MOUSE, v.tool)
        // die Einstellungen öffnet ihr Knopf neben den Farben
        ui { w.setTool(PcTool.PEN) }; ui { (all(w.stage.bar.options).single { it is Chip } as Chip).doClick(0) }; assertTrue(w.stage.panelOpen)
    }

    @Test fun draggingOverTextSelectsExactlyTheseLetters() {
        val d = open(); val v = d.view
        markWords(v, "Gesetz"); assertEquals("Gesetz", v.marked?.text); assertNull(v.selection); assertFalse(d.dirty)
        ui { v.copySelection() }; assertEquals("Gesetz", Clip.text(Clip.get()!!)); assertFalse(Clip.isNotes(Clip.get()))
        // rückwärts, mitten im Wort, über Zeilen hinweg
        at("Gesetz").let { (x0, y0) -> at("Gesetz", true).let { (x1, y1) -> drag(v, x1, y1, x0, y0) } }; assertEquals("Gesetz", v.marked?.text)
        markWords(v, "msch"); assertEquals("msch", v.marked?.text)
        markWords(v, "gilt", "Zeile"); assertEquals("gilt hier Zweite Zeile", v.marked?.text); assertEquals(8, v.marked!!.rects.size, "je Zeile ein Rechteck")
        // am Zeilenrand angefangen und weit daneben losgelassen: die ganze Zeile, nicht mehr
        at("Zweite").let { (x, y) -> drag(v, x - 6f, y, 590f, y) }; assertEquals("Zweite Zeile mit Text", v.marked?.text)
        // Esc oder ein Klick daneben hebt es auf
        assertTrue(key(v, KeyEvent.VK_ESCAPE)); assertNull(v.marked); assertFalse(key(v, KeyEvent.VK_ESCAPE))
        markWords(v, "hier"); click(v, 300f, 500f); assertNull(v.marked)
        // anderes Werkzeug: die Markierung ist weg
        markWords(v, "hier"); ui { w.setTool(PcTool.PEN) }; assertNull(v.marked)
    }

    /** Gleich nach dem Öffnen doppelt geklickt, der Text der Seite wird noch gelesen: das Wort ist markiert, sobald er da ist. */
    @Test fun doubleClickBeforeTheTextIsRead() {
        val v = open(read = false).view; val (x, y) = at("weite")
        fun twice() { for (k in 1..2) { ev(v, MouseEvent.MOUSE_PRESSED, x, y, clicks = k); ev(v, MouseEvent.MOUSE_RELEASED, x, y, clicks = k) } }
        ui { twice(); assertNull(v.marked, "noch nicht gelesen") }; awaitText(v); assertEquals("Zweite", v.marked?.text)
    }
    @Test fun lateDoubleClickIsForgottenOnceSomethingElseHappens() {
        val v = open(read = false).view; val (x, y) = at("weite")
        ui { for (k in 1..2) { ev(v, MouseEvent.MOUSE_PRESSED, x, y, clicks = k); ev(v, MouseEvent.MOUSE_RELEASED, x, y, clicks = k) }; w.setTool(PcTool.PEN); w.setTool(PcTool.MOUSE) }
        awaitText(v); assertNull(v.marked)
    }

    @Test fun doubleClickTakesTheWordTripleClickTheLine() {
        val v = open().view; val (x, y) = at("weite")
        click(v, x, y, 2); assertEquals("Zweite", v.marked?.text); click(v, x, y, 3); assertEquals("Zweite Zeile mit Text", v.marked?.text)
        // auf der leeren Fläche nichts
        click(v, 300f, 500f, 2); assertNull(v.marked); assertNull(v.edit)
    }

    @Test fun selectedTextIsMarkedFromTheBar() {
        val d = open(); val v = d.view
        markWords(v, "Gesetz"); val c = options().filterIsInstance<Swatch>(); assertEquals(4, c.size)
        assertTrue(options().any { (it as? AbstractButton)?.toolTipText?.startsWith(L.t("Kopieren")) == true })
        pick(c[1]); val h = d.page().highlights.single(); assertEquals("Gesetz", h.text); assertEquals(v.hilite.color, h.color); assertEquals(Highlight.HL_MARK, h.kind)
        assertNull(v.marked); assertEquals(PcTool.MOUSE, v.tool); ui { v.undo() }; assertTrue(d.page().highlights.isEmpty())
        // erst Text wählen, dann auf „Text markieren“: gleich angewendet (wie in Acrobat), die Maus bleibt
        markWords(v, "Zeile"); ui { w.toolButtons[PcTool.HILITE]!!.doClick(0) }; assertEquals("Zeile", d.page().highlights.single().text)
        assertEquals(PcTool.MOUSE, v.tool); assertTrue(w.toolButtons[PcTool.MOUSE]!!.isSelected)
        // Art in den Einstellungen gewählt: gilt sofort für den gewählten Text
        markWords(v, "mit"); ui { w.stage.panelOpen = true; w.validate() }
        ui { all(w.panel).filterIsInstance<Segmented>().single() }.let { s -> ui { s.dispatchEvent(MouseEvent(s, MouseEvent.MOUSE_PRESSED, 0, 0, s.getFontMetrics(s.font).stringWidth(L.t("Markieren")) + 60, 10, 1, false, 1)) } }
        assertEquals("mit" to Highlight.HL_UNDER, d.page().highlights.last().let { it.text to it.kind })
    }

    @Test fun aClickPicksWhatLiesOnTop() {
        val d = open(); val v = d.view; val pg = d.page()
        ui {
            pg.images.add(ImageItem("x.png", 100f, 300f, 300f, 200f)); pg.strokes.add(line(150f, 400f, 250f, 400f))
            pg.strokes.add(line(100f, 560f, 200f, 640f).let { s -> Stroke(Tool.PEN, 0xFF0D33BF.toInt(), Shape.RECT, 0x400D33BF).also { r -> de.belm.pdfcanvas.Shapes.build(r, Shape.RECT, 100f, 560f, 200f, 640f, s.w(0)) } })
            pg.texts.add(TextBox(150f, 420f, 12f, 0xFF000000.toInt(), "Eigener Text", TextKind.TEXT))
        }
        click(v, 200f, 400f); assertEquals(1, v.selection!!.strokes.size); assertTrue(v.selection!!.images.isEmpty(), "der Strich liegt auf dem Bild")
        click(v, 170f, 428f); assertEquals(1, v.selection!!.texts.size)
        click(v, 350f, 350f); assertEquals(1, v.selection!!.images.size)
        click(v, 150f, 600f); assertEquals(1, v.selection!!.strokes.size, "gefüllte Form: auch ihre Fläche")
        assertTrue(options().any { (it as? AbstractButton)?.toolTipText?.startsWith(L.t("Löschen")) == true })
        click(v, 450f, 700f); assertNull(v.selection); assertFalse(d.dirty)
        // Entf löscht das Gewählte
        click(v, 200f, 400f); key(v, KeyEvent.VK_DELETE); assertEquals(1, pg.strokes.size); ui { v.undo() }; assertEquals(2, pg.strokes.size)
        // auch das Lasso trifft mit einem Klick das Oberste
        ui { w.setTool(PcTool.LASSO) }; click(v, 200f, 400f); assertEquals(1, v.selection!!.strokes.size)
    }

    @Test fun notesFollowTheMouseButNotAShakyClick() {
        val d = open(); val v = d.view; ui { d.page().strokes.add(line(100f, 400f, 200f, 400f)) }
        ui { ev(v, MouseEvent.MOUSE_PRESSED, 150f, 400f); ev(v, MouseEvent.MOUSE_DRAGGED, 150f, 400f, dx = 2); ev(v, MouseEvent.MOUSE_RELEASED, 150f, 400f, dx = 2) }
        assertEquals(100f, d.page().strokes.single().x(0)); assertFalse(v.history.canUndo); assertNotNull(v.selection)
        // drücken und ziehen in einem Zug, ohne vorher auszuwählen
        click(v, 450f, 700f); drag(v, 150f, 400f, 190f, 460f)
        d.page().strokes.single().let { assertEquals(140f, it.x(0), 1.5f); assertEquals(460f, it.y(0), 1.5f) }; assertNotNull(v.selection, "bleibt gewählt")
        ui { v.undo() }; assertEquals(100f, d.page().strokes.single().x(0))
        // an der Ecke ziehen macht größer
        click(v, 150f, 400f); val b = v.selection!!.bounds()!!; drag(v, b.x + b.width + 3f, b.y + b.height + 3f, b.x + b.width + 103f, b.y + b.height + 3f)
        assertTrue(d.page().strokes.single().let { it.maxX - it.minX } > 150f)
    }

    @Test fun aFrameTakesTheNotesInsideElseTheText() {
        val d = open(); val v = d.view
        ui { d.page().strokes.add(line(100f, 400f, 200f, 400f)); d.page().strokes.add(line(100f, 440f, 200f, 440f)); d.page().strokes.add(line(100f, 600f, 200f, 600f)) }
        drag(v, 60f, 360f, 260f, 480f); assertEquals(2, v.selection!!.strokes.size); assertNull(v.marked)
        // mitten hinein geklickt, neben die Striche: Auswahl aufgehoben
        click(v, 150f, 420f); assertNull(v.selection)
        // im Rahmen steht nur Text der PDF
        drag(v, 30f, 60f, 400f, 125f); assertNull(v.selection); assertEquals("Ohmsches Gesetz gilt hier Zweite Zeile mit Text", v.marked?.text)
    }

    @Test fun markerOverTextDoesNotGetInTheWay() {
        val d = open(); val v = d.view; val (x, y) = at("Gesetz"); val (x1, _) = at("Gesetz", true)
        ui { d.page().highlights.add(Highlight(floatArrayOf(x - 1f, y - 8f, x1 + 1f, y + 6f), 0xFFFFE14D.toInt(), "Gesetz")); d.page().strokes.add(line(x, y, x1, y, Tool.MARKER, 14f)); d.page().strokes.add(line(300f, 500f, 400f, 500f, Tool.MARKER, 14f)) }
        markWords(v, "Gesetz"); assertEquals("Gesetz", v.marked?.text); assertFalse(v.history.canUndo, "nichts verschoben")
        // ohne Text darunter wird der Textmarker-Strich verschoben wie jeder andere
        drag(v, 350f, 500f, 350f, 560f); assertEquals(560f, d.page().strokes.last().y(0), 1.5f)
        // ein Klick wählt die Markierung (zum Umfärben und Löschen), ziehen verschiebt sie nicht
        ui { d.page().strokes.clear() }; click(v, x + 5f, y); assertEquals(1, v.selection!!.highlights.size)
        markWords(v, "Gesetz"); assertEquals("Gesetz", v.marked?.text); assertEquals(x - 1f, d.page().highlights.single().rects[0])
    }

    @Test fun doubleClickEditsRightThere() {
        val d = open(); val v = d.view; val t = TextBox(100f, 400f, 12f, 0xFF000000.toInt(), "Eigener Text", TextKind.TEXT); ui { d.page().texts.add(t) }
        click(v, 110f, 408f, 2); assertNotNull(v.edit); assertEquals(PcTool.MOUSE, v.tool); assertNull(v.selection)
        assertTrue(options().any { it is Chip && "pt" in it.text }, "die Leiste zeigt Art und Größe des Felds")
        key(v, KeyEvent.VK_END); ui { "!".forEach { c -> v.keyListeners.forEach { it.keyTyped(KeyEvent(v, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, c)) } } }
        // ins Feld geklickt: nur die Schreibmarke; daneben: fertig, und es entsteht kein neues Feld
        click(v, 101f, 408f); assertNotNull(v.edit); assertTrue(v.edit!!.caret <= 1)
        click(v, 450f, 700f); assertNull(v.edit); assertEquals("Eigener Text!", d.page().texts.single().text); assertEquals(PcTool.MOUSE, v.tool); assertTrue(options().isEmpty())
        // Tabelle aus dem Menü: danach geht es mit der Maus weiter
        ui { v.beginTextWith(TextKind.TABLE, "a\tb") }; assertNotNull(v.edit); assertEquals(PcTool.MOUSE, v.tool); click(v, 450f, 700f); assertEquals(2, d.page().texts.size)
        // ein Graph öffnet seine Einstellungen
        var graph = -1; ui { v.onGraph = { k, _ -> graph = k }; d.page().texts.clear(); d.page().texts.add(TextBox(100f, 400f, 12f, 0xFF000000.toInt(), de.belm.pdfcanvas.GraphSpec(emptyList(), -5.0, 5.0, -5.0, 5.0, BooleanArray(4), false).toJson(), TextKind.GRAPH)) }
        click(v, 180f, 450f, 2); assertEquals(0, graph); assertNull(v.edit)
    }

    /** Beim Ziehen kommt der Zeigefinger zu Hilfe oder die Stifttaste mit: die zweite Taste darf weder die falsche Notiz greifen noch den Zug beenden. */
    @Test fun secondButtonDoesNotDisturbALeftDrag() {
        val d = open(); val v = d.view; val a = line(100f, 300f, 160f, 300f); val b = line(100f, 400f, 160f, 400f); ui { d.page().strokes.addAll(listOf(a, b)) }
        var menus = 0; ui { v.onMenu = { _, _ -> menus++ } }
        fun e(id: Int, x: Float, y: Float, button: Int, down: Int) = ui { v.dispatchEvent(MouseEvent(v, id, 0, down, v.sx(x, 0).toInt(), v.sy(y, 0).toInt(), 1, false, button)) }
        val l = MouseEvent.BUTTON1_DOWN_MASK; val r = MouseEvent.BUTTON3_DOWN_MASK
        // links die obere Linie auf die untere ziehen, dort rechts dazu, links zuerst los
        e(MouseEvent.MOUSE_PRESSED, 130f, 300f, 1, l); e(MouseEvent.MOUSE_DRAGGED, 130f, 350f, 0, l); e(MouseEvent.MOUSE_DRAGGED, 130f, 400f, 0, l)
        e(MouseEvent.MOUSE_PRESSED, 130f, 400f, 3, l or r); e(MouseEvent.MOUSE_RELEASED, 130f, 400f, 1, r); e(MouseEvent.MOUSE_RELEASED, 130f, 400f, 3, 0)
        assertTrue(d.page().strokes.any { it === b }, "die untere Linie wurde mitgerissen"); assertEquals(400f, d.page().strokes.first { it !== b }.y(0), 2f)
        // mit dem Stift: rechts kurz dazwischen, der Strich geht bis zum Ende weiter
        ui { w.setTool(PcTool.PEN) }
        e(MouseEvent.MOUSE_PRESSED, 200f, 500f, 1, l); e(MouseEvent.MOUSE_DRAGGED, 240f, 500f, 0, l); e(MouseEvent.MOUSE_PRESSED, 240f, 500f, 3, l or r); e(MouseEvent.MOUSE_DRAGGED, 280f, 500f, 0, l or r)
        e(MouseEvent.MOUSE_RELEASED, 280f, 500f, 3, l); e(MouseEvent.MOUSE_DRAGGED, 340f, 500f, 0, l); e(MouseEvent.MOUSE_RELEASED, 340f, 500f, 1, 0)
        d.page().strokes.last().let { assertEquals(200f, it.minX, 2f); assertEquals(340f, it.maxX, 2f) }; assertEquals(0, menus)
    }

    /** Weitergerollt, das Gewählte ist nicht mehr zu sehen: Entf und Pfeiltasten fassen es nicht an, sonst fehlte unbemerkt etwas auf einer anderen Seite. */
    @Test fun keysLeaveAloneWhatIsOutOfSight() {
        val d = open(); val v = d.view; ui { d.page().strokes.add(line(100f, 200f, 200f, 200f)) }
        click(v, 150f, 200f); assertNotNull(v.selection); ui { v.goToPage(1) }; val top = v.ty
        key(v, KeyEvent.VK_DELETE); key(v, KeyEvent.VK_BACK_SPACE); press("DELETE"); key(v, KeyEvent.VK_DOWN)
        assertEquals(listOf(200f), d.page().strokes.map { it.y(0) }); assertTrue(v.ty < top, "die Pfeiltaste rollt")
        ui { v.goToPage(0) }; key(v, KeyEvent.VK_DOWN); assertEquals(201f, d.page().strokes.single().y(0)); press("DELETE"); assertTrue(d.page().strokes.isEmpty())
    }

    /** Eine Markierung gehört zu ihren Wörtern: Pfeiltasten rollen, statt sie davon wegzuschieben. */
    @Test fun arrowKeysDoNotPushAHighlightOffItsWords() {
        val d = open(); val v = d.view; val (x, y) = at("Gesetz"); val (x1, _) = at("Gesetz", true)
        ui { d.page().highlights.add(Highlight(floatArrayOf(x - 1f, y - 8f, x1 + 1f, y + 6f), 0xFFFFE14D.toInt(), "Gesetz")) }
        click(v, x + 5f, y); assertEquals(1, v.selection!!.highlights.size); val top = v.ty
        key(v, KeyEvent.VK_DOWN); assertEquals(y - 8f, d.page().highlights.single().rects[1]); assertTrue(v.ty < top)
        key(v, KeyEvent.VK_DELETE); assertTrue(d.page().highlights.isEmpty())
    }

    /** Auf einer schweren Seite gezogen, bevor ihr Text gelesen ist: die Markierung wandert nicht mit. */
    @Test fun aHighlightStaysPutUntilTheTextIsRead() {
        val d = open(read = false); val v = d.view; val (x, y) = at("Gesetz"); val (x1, y1) = at("Gesetz", true)
        ui {
            d.page().highlights.add(Highlight(floatArrayOf(x - 1f, y - 8f, x1 + 1f, y + 6f), 0xFFFFE14D.toInt(), "Gesetz")); d.page().strokes.add(line(100f, 400f, 200f, 400f))
            ev(v, MouseEvent.MOUSE_PRESSED, x, y); ev(v, MouseEvent.MOUSE_DRAGGED, x1, y1); ev(v, MouseEvent.MOUSE_RELEASED, x1, y1)
            assertEquals(x - 1f, d.page().highlights.single().rects[0]); assertFalse(v.history.canUndo)
            // ein Strich lässt sich auch jetzt schon schieben
            ev(v, MouseEvent.MOUSE_PRESSED, 150f, 400f); ev(v, MouseEvent.MOUSE_DRAGGED, 150f, 450f); ev(v, MouseEvent.MOUSE_RELEASED, 150f, 450f)
            assertEquals(450f, d.page().strokes.single().y(0), 1.5f)
        }
    }

    /** Tabelle aus dem Menü, während die Maus gewählt ist: danach ist es wieder die Maus und nicht heimlich das Text-Werkzeug. */
    @Test fun aTableFromTheMenuKeepsTheMouse() {
        val d = open(); val v = d.view
        ui { Features.newTable(v, 2, 2) }; assertNotNull(v.edit); assertEquals(PcTool.MOUSE, v.tool)
        ui { v.typeText("a") }; click(v, 450f, 700f); click(v, 300f, 650f); assertNull(v.edit); assertEquals(1, d.page().texts.size)
        // mit dem Stift in der Hand: weiter mit Text, und die Leiste zeigt das auch
        ui { w.setTool(PcTool.PEN); Features.newTable(v, 2, 2) }; assertNotNull(v.edit); assertEquals(PcTool.TEXT, v.tool); assertTrue(w.toolButtons[PcTool.TEXT]!!.isSelected)
    }

    /** „Bearbeiten“ meint das Gewählte, auch wenn mitten darauf ein anderes Feld liegt. */
    @Test fun editOpensWhatIsSelected() {
        val d = open(); val v = d.view; var graph = -1; val black = 0xFF000000.toInt()
        ui {
            v.onMenu = { _, _ -> }; v.onGraph = { k, _ -> graph = k }
            val g = TextBox(100f, 300f, 12f, black, de.belm.pdfcanvas.GraphSpec(emptyList(), -5.0, 5.0, -5.0, 5.0, BooleanArray(4), false).toJson(), TextKind.GRAPH); val b = g.bounds()
            d.page().texts.addAll(listOf(g, TextBox(b.centerX() - 10f, b.centerY() - 8f, 14f, black, "Scheitel"), TextBox(100f, 650f, 12f, black, "Ein langes Feld mit viel Text"), TextBox(150f, 648f, 14f, black, "darauf")))
        }
        click(v, 104f, 304f, button = 3); assertEquals(TextKind.GRAPH, v.selection!!.texts.single().kind); ui { v.editSelected() }; assertEquals(0, graph); assertNull(v.edit)
        click(v, 104f, 656f, button = 3); ui { v.editSelected() }; assertEquals("Ein langes Feld mit viel Text", v.edit?.box()?.text)
    }

    /** Offenes Menü: Esc und der Klick daneben schließen es und tun sonst nichts. Rechts daneben geklickt kommt gleich das nächste. */
    @Test fun closingAMenuDoesNothingElse() {
        val d = open(); val v = d.view; val menus = javax.swing.MenuSelectionManager.defaultManager(); var shown = 0
        fun menu() = ui { menus.selectedPath = arrayOf(javax.swing.JPopupMenu().apply { invoker = v }) }
        fun real(button: Int) { for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) java.awt.Toolkit.getDefaultToolkit().systemEventQueue.postEvent(MouseEvent(v, id, 0, 0, v.sx(300f, 0).toInt(), v.sy(500f, 0).toInt(), 1, false, button)); ui { } }
        // ein unsichtbares Fenster kann Windows nicht festhalten und schlösse das Menü gleich selbst
        val q = object : java.awt.EventQueue() { override fun dispatchEvent(e: java.awt.AWTEvent) { if (e.javaClass.name != "sun.awt.UngrabEvent") super.dispatchEvent(e) }; fun end() = pop() }
        java.awt.Toolkit.getDefaultToolkit().systemEventQueue.push(q)
        try {
        ui { v.onMenu = { _, _ -> shown++ }; w.setTool(PcTool.PEN) }
        menu(); assertEquals(1, ui { menus.selectedPath.size }); press("ESCAPE"); assertEquals(0, ui { menus.selectedPath.size }); assertEquals(PcTool.PEN, v.tool)
        menu(); real(MouseEvent.BUTTON1); assertEquals(0, ui { menus.selectedPath.size }); assertEquals(0, d.page().strokes.size, "Punkt auf der Seite")
        real(MouseEvent.BUTTON1); assertEquals(1, d.page().strokes.size)
        menu(); real(MouseEvent.BUTTON3); assertEquals(1, shown)
        press("ESCAPE"); assertEquals(PcTool.MOUSE, v.tool)
        } finally { q.end() }
    }

    @Test fun rightClickOffersAMenuRightDragStillPans() {
        val d = open(); val v = d.view; ui { d.page().strokes.add(line(100f, 400f, 200f, 400f)) }
        var menus = 0; ui { v.onMenu = { _, _ -> menus++ } }
        fun items() = ui { w.pageMenu(d, java.awt.Point(10, 10)).components.filterIsInstance<JMenuItem>().map { it.text } }
        click(v, 150f, 400f, button = 3); assertEquals(1, menus); assertEquals(1, v.selection!!.strokes.size)
        assertTrue(listOf("Kopieren", "Ausschneiden", "Löschen").all { L.t(it) in items() }, "${items()}")
        markWords(v, "Gesetz"); val (x, y) = at("setz"); click(v, x, y, button = 3); assertEquals("Gesetz", v.marked?.text, "Rechtsklick darauf behält sie")
        assertTrue(listOf("Kopieren", "Markieren", "Unterstreichen", "Durchstreichen").all { L.t(it) in items() }, "${items()}")
        click(v, 450f, 700f, button = 3); assertNull(v.marked); assertTrue(L.t("Einfügen") in items() && L.t("Löschen") !in items(), "${items()}")
        val n = menus; val ty = v.ty; ui { v.zoomAt(2f, 0f, 0f) }; drag(v, 300f, 400f, 300f, 300f, button = 3); assertEquals(n, menus); assertTrue(v.ty < ty)
        // mit dem Stift in der Hand auf leerer Fläche: Menü, der Stift bleibt
        ui { w.setTool(PcTool.PEN) }; click(v, 450f, 500f, button = 3); assertEquals(n + 1, menus); assertEquals(PcTool.PEN, v.tool); assertEquals(1, d.page().strokes.size)
    }

    @Test fun pastedNotesLandUnderTheMouse() {
        val d = open(); val v = d.view; ui { d.page().strokes.add(line(100f, 400f, 200f, 400f)) }
        click(v, 150f, 400f); ui { v.copySelection(); w.setTool(PcTool.PEN); w.paste() }
        assertEquals(2, d.page().strokes.size); assertEquals(PcTool.MOUSE, v.tool); assertNotNull(v.selection); assertTrue(w.toolButtons[PcTool.MOUSE]!!.isSelected)
        // aus dem Menü: dort, wo geklickt wurde
        ui { w.paste(java.awt.Point(v.sx(300f, 0).toInt(), v.sy(600f, 0).toInt())) }
        d.page().strokes.last().let { assertEquals(300f, (it.minX + it.maxX) / 2, 2f); assertEquals(600f, it.y(0), 2f) }
        ui { Clip.putText("Von woanders"); w.paste(java.awt.Point(v.sx(200f, 0).toInt(), v.sy(650f, 0).toInt())) }
        d.page().texts.single().let { assertEquals("Von woanders", it.text); assertEquals(200f, it.x, 2f); assertEquals(650f, it.y, 2f) }
        // mit dem Lasso bleibt es beim Lasso
        ui { w.setTool(PcTool.LASSO); v.paste() }; assertEquals(PcTool.LASSO, v.tool)
    }

    @Test fun textIsSelectedEvenIfThePageIsReadMeanwhile() {
        val v = open(read = false).view; val (x0, y0) = at("Gesetz"); val (x1, y1) = at("Gesetz", true)
        ui { ev(v, MouseEvent.MOUSE_PRESSED, x0, y0); ev(v, MouseEvent.MOUSE_DRAGGED, x1 - 10f, y1) }
        awaitText(v)
        ui { ev(v, MouseEvent.MOUSE_DRAGGED, x1, y1); ev(v, MouseEvent.MOUSE_RELEASED, x1, y1) }; assertEquals("Gesetz", v.marked?.text)
    }

    @Test fun selectAllTakesNotesElseText() {
        val d = open(); val v = d.view
        ui { w.setTool(PcTool.PEN); v.selectAll() }; await("Text markiert") { v.marked != null }
        assertEquals(lines.joinToString(" "), v.marked?.text); assertTrue(w.toolButtons[PcTool.MOUSE]!!.isSelected)
        ui { d.page().strokes.add(line(100f, 400f, 200f, 400f)); v.selectAll() }; assertEquals(1, v.selection!!.strokes.size); assertNull(v.marked)
    }

    @Test fun pointerShowsWhatWillHappen() {
        val d = open(); val v = d.view; ui { d.page().strokes.add(line(100f, 400f, 200f, 400f)) }
        fun over(x: Float, y: Float) = ui { ev(v, MouseEvent.MOUSE_MOVED, x, y, 0); v.cursor.type }
        at("Gesetz").let { (x, y) -> assertEquals(Cursor.TEXT_CURSOR, over(x, y)) }
        assertEquals(Cursor.MOVE_CURSOR, over(150f, 400f)); assertEquals(Cursor.DEFAULT_CURSOR, over(300f, 500f))
        click(v, 150f, 400f); val b = v.selection!!.bounds()!!; assertEquals(Cursor.SE_RESIZE_CURSOR, over(b.x + b.width + 3f, b.y + b.height + 3f))
        ui { w.setTool(PcTool.PEN) }; assertEquals(Cursor.CROSSHAIR_CURSOR, over(150f, 400f))
    }
}
