package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.FontLib
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.TextBox
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.TextLayout
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import java.awt.Container
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.AbstractButton
import javax.swing.JDialog
import javax.swing.JList
import javax.swing.SwingUtilities
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fehlersuche vor der Fassung nach 0.43.0: jeder Test stellt einen gemeldeten Fehler der PC-Fassung nach. */
class BugHunt044PcTest {
    private val tmp = Files.createTempDirectory("b44").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
    private val w = ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { setSize(1200, 900); pack(); setSize(1200, 900); validate() } }
    @AfterTest fun end() = ui { w.ownedWindows.forEach { it.dispose() }; w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() }

    /** Seiten im Letter-Format, auf jeder „Ohmsches Gesetz“ bei x = 72, Grundlinie 92 pt von oben. */
    private fun open(pages: Int = 2): OpenDoc {
        val f = File(tmp, "a.pdf")
        PDDocument().use { d ->
            repeat(pages) {
                val p = PDPage(); d.addPage(p)
                PDPageContentStream(d, p).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(72f, 700f); cs.showText("Ohmsches Gesetz"); cs.endText() }
            }
            d.save(f)
        }
        // Speicherziel ist die Datei selbst, damit auf dem Weg in die Bibliothek keine Frage aufgeht
        return ui { w.open(f); w.cur!!.also { ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().putString("pcTarget_" + it.session.sha, f.path).commit() } }.also { paint() }
    }
    private fun paint() = ui { w.validate(); w.docs.forEach { it.view.resized() }; w.rootPane.paint(BufferedImage(1200, 900, BufferedImage.TYPE_INT_RGB).createGraphics()) }
    private fun OpenDoc.page(i: Int = 0) = session.doc.page(session.doc.layout[i].id)
    private fun ev(v: PageView, id: Int, x: Float, y: Float, p: Int = 0, button: Int = 1, clicks: Int = 1) =
        v.dispatchEvent(MouseEvent(v, id, System.currentTimeMillis(), 0, v.sx(x, p).toInt(), v.sy(y, p).toInt(), clicks, false, button))
    private fun drag(v: PageView, x0: Float, y0: Float, x1: Float, y1: Float, p: Int = 0, button: Int = 1, clicks: Int = 1) = ui {
        ev(v, MouseEvent.MOUSE_PRESSED, x0, y0, p, button, clicks)
        for (k in 1..8) ev(v, MouseEvent.MOUSE_DRAGGED, x0 + (x1 - x0) * k / 8, y0 + (y1 - y0) * k / 8, p, button)
        ev(v, MouseEvent.MOUSE_RELEASED, x1, y1, p, button)
    }
    private fun key(v: PageView, code: Int, mods: Int = 0) = ui { KeyEvent(v, KeyEvent.KEY_PRESSED, 0, mods, code, KeyEvent.CHAR_UNDEFINED).also { e -> v.keyListeners.forEach { it.keyPressed(e) } } }
    private fun type(v: PageView, t: String) = ui { for (c in t) v.keyListeners.forEach { it.keyTyped(KeyEvent(v, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, c)) } }
    private fun line(y: Float) = Stroke(Tool.PEN, 0xFF0D33BF.toInt()).apply { add(100f, y, 1.4f); add(300f, y, 1.4f) }
    /** Bis der Lese-Thread die Zeichen der Seite geliefert hat (neueste Aufträge zuerst: der von hier überholt den der Seite, darum so lange, bis dort nichts mehr fehlt). */
    private fun charsLoaded(v: PageView) {
        fun get(f: String) = PageView::class.java.getDeclaredField(f).apply { isAccessible = true }.get(v)
        do { val l = CountDownLatch(1); v.pdf.chars(0) { l.countDown() }; assertTrue(l.await(10, TimeUnit.SECONDS)) } while (ui { get("charsPage") != null && get("chars") == null })
    }
    private fun <T> all(c: Container, k: Class<T>): List<T> = c.components.flatMap { x -> (if (k.isInstance(x)) listOf(k.cast(x)) else emptyList()) + if (x is Container) all(x, k) else emptyList() }

    /** Strg+A beim Tippen wählte alle Notizen der Seite; die nächste Rücktaste löschte sie. */
    @Test fun selectAllWhileTypingLeavesTheNotes() {
        val d = open(); val v = d.view
        ui { d.page().strokes.add(line(300f)); w.setTool(PcTool.TEXT) }
        ui { ev(v, MouseEvent.MOUSE_PRESSED, 100f, 400f); ev(v, MouseEvent.MOUSE_RELEASED, 100f, 400f) }
        type(v, "abc")
        assertTrue(key(v, KeyEvent.VK_A, InputEvent.CTRL_DOWN_MASK).isConsumed, "Strg+A geht an das Menü")
        assertNotNull(v.edit); assertNull(v.selection)
        key(v, KeyEvent.VK_BACK_SPACE)
        assertEquals(1, d.page().strokes.size)
    }

    /** Eine neue Tabelle, in die noch nichts getippt wurde, verschwand beim ersten Klick daneben. */
    @Test fun emptyTableStays() {
        val d = open(); val v = d.view
        ui { v.beginTextWith(TextKind.TABLE, "\t\n\t"); v.commitText() }
        assertEquals(TextKind.TABLE, d.page().texts.single().kind)
    }

    /** Tab geht wie in der App zur nächsten Zelle (am Ende neue Zeile), Umschalt+Tab zurück; Eingabe bleibt in der Zelle. */
    @Test fun tabMovesThroughTheTable() {
        val d = open(); val v = d.view
        ui { v.beginTextWith(TextKind.TABLE, "\t\n\t") }
        for (c in "abcde") { type(v, c.toString()); key(v, KeyEvent.VK_TAB) }
        assertEquals("a\tb\nc\td\ne\t", v.edit!!.sb.toString())
        key(v, KeyEvent.VK_TAB, InputEvent.SHIFT_DOWN_MASK); type(v, "x")
        assertEquals("a\tb\nc\td\nex\t", v.edit!!.sb.toString())
        key(v, KeyEvent.VK_ENTER)
        assertEquals(3, v.edit!!.sb.count { it == '\n' } + 1, "Eingabe zerreißt die Zeile")
    }

    /** Die Schreibmarke steht in der Zelle, in die getippt wird – auch wenn eine spätere Zeile die Spalte breiter macht. */
    @Test fun caretStandsInItsCell() {
        val e = TextEdit(0, -1, 0f, 0f, null, TextKind.TABLE, 12f, 0xFF000000.toInt())
        e.insert("a\tb\nein langer Text in Spalte eins\tc")
        val cols = e.box().layout().cols!!
        assertTrue(e.caretAt(2).first in cols[1]..cols[2], "Marke bei ${e.caretAt(2).first}, Spalte ${cols[1]}..${cols[2]}")
        val i = e.indexAt(cols[1] + 6f, 8f)
        assertTrue(i in 2..3, "Klick in Spalte 2 setzt die Marke an Stelle $i")
    }

    /** Abgleich mitten im Strich: der Strich ging verloren. */
    @Test fun syncKeepsTheRunningStroke() {
        val d = open(); val v = d.view
        ui { w.setTool(PcTool.PEN); ev(v, MouseEvent.MOUSE_PRESSED, 100f, 200f); ev(v, MouseEvent.MOUSE_DRAGGED, 150f, 200f) }
        ui { d.session.replaceNotes { } }
        ui { ev(v, MouseEvent.MOUSE_DRAGGED, 200f, 200f); ev(v, MouseEvent.MOUSE_DRAGGED, 250f, 200f); ev(v, MouseEvent.MOUSE_RELEASED, 250f, 200f) }
        val s = d.page().strokes.single()
        assertEquals(100f, s.minX, 3f); assertEquals(250f, s.maxX, 3f)
    }

    /** Abgleich beim Radieren: das schon Radierte bleibt weg. */
    @Test fun syncKeepsWhatIsErased() {
        val d = open(); val v = d.view
        ui { d.page().strokes.add(line(200f)); d.page().strokes.add(line(400f)); d.changed(); d.saveNow(); w.setTool(PcTool.ERASER) }
        ui { ev(v, MouseEvent.MOUSE_PRESSED, 150f, 200f); d.session.replaceNotes { }; ev(v, MouseEvent.MOUSE_RELEASED, 150f, 200f) }
        assertEquals(listOf(400f), d.page().strokes.map { it.y(0) })
    }

    /** Abgleich beim Tippen: das Feld ging zu, die nächsten Buchstaben wechselten das Werkzeug. */
    @Test fun syncKeepsTheOpenTextField() {
        val d = open(); val v = d.view
        ui { w.setTool(PcTool.TEXT); ev(v, MouseEvent.MOUSE_PRESSED, 100f, 400f); ev(v, MouseEvent.MOUSE_RELEASED, 100f, 400f) }
        ui { d.session.replaceNotes { } }
        assertNotNull(v.edit, "leeres Feld")
        type(v, "abc"); key(v, KeyEvent.VK_LEFT)
        ui { d.session.replaceNotes { } }
        assertNotNull(v.edit, "Feld mit Text")
        type(v, "X"); ui { v.commitText() }
        assertEquals(listOf("abXc"), d.page().texts.map { it.text })
    }

    /** Neben der Seite entstanden Notizen, die man nie zu sehen bekam. */
    @Test fun nothingIsDrawnBesideThePage() {
        val d = open(); val v = d.view
        ui { w.setTool(PcTool.PEN) }; drag(v, 650f, 200f, 700f, 250f)
        ui { w.setTool(PcTool.TAPE) }; drag(v, 650f, 200f, 700f, 250f)
        assertEquals(0, d.page().strokes.size)
        ui { w.setTool(PcTool.TEXT); ev(v, MouseEvent.MOUSE_PRESSED, 650f, 200f); ev(v, MouseEvent.MOUSE_RELEASED, 650f, 200f) }
        assertNull(v.edit)
        // im angebauten Rand geht es
        ui { PageOps.setMargins(v, listOf(0), 0f, 0f, 200f, 0f, null); w.setTool(PcTool.PEN) }; paint(); drag(v, 650f, 200f, 700f, 250f)
        assertEquals(1, d.page().strokes.size)
    }

    /** Nach dem Drehen der Seite traf „Text markieren“ noch die alten Stellen. */
    @Test fun markingAfterTurningThePage() {
        val d = open(); val v = d.view
        ui { w.setTool(PcTool.HILITE); ev(v, MouseEvent.MOUSE_PRESSED, 74f, 88f) }; charsLoaded(v)
        ui { ev(v, MouseEvent.MOUSE_DRAGGED, 170f, 88f); ev(v, MouseEvent.MOUSE_RELEASED, 170f, 88f) }
        assertEquals(1, d.page().highlights.size)
        ui { PageOps.rotatePage(v, 0) }; paint()
        ui { ev(v, MouseEvent.MOUSE_PRESSED, 704f, 74f) }; charsLoaded(v)
        ui { ev(v, MouseEvent.MOUSE_DRAGGED, 704f, 170f); ev(v, MouseEvent.MOUSE_RELEASED, 704f, 170f) }
        assertEquals(2, d.page().highlights.size)
        assertTrue(d.page().highlights.last().text.startsWith("Ohmsches"), d.page().highlights.last().text)
    }

    /** Die erste Markierung nach dem Öffnen fing erst dort an, wo die Maus war, als die Zeichen da waren. */
    @Test fun firstMarkStartsWhereThePressWas() {
        val d = open(); val v = d.view
        ui { w.setTool(PcTool.HILITE); ev(v, MouseEvent.MOUSE_PRESSED, 74f, 88f); ev(v, MouseEvent.MOUSE_DRAGGED, 120f, 88f) }; charsLoaded(v)
        ui { ev(v, MouseEvent.MOUSE_DRAGGED, 170f, 88f); ev(v, MouseEvent.MOUSE_RELEASED, 170f, 88f) }
        assertTrue(d.page().highlights.single().text.startsWith("Ohmsches"), d.page().highlights.single().text)
    }

    /** Schnell gezogen und losgelassen, bevor der Text der Seite gelesen war: die Markierung fehlte ohne ein Wort. */
    @Test fun aQuickMarkFollowsWhenTheTextIsThere() {
        val d = open(); val v = d.view; ui { w.setTool(PcTool.HILITE) }
        ui { ev(v, MouseEvent.MOUSE_PRESSED, 74f, 88f); ev(v, MouseEvent.MOUSE_DRAGGED, 120f, 88f); ev(v, MouseEvent.MOUSE_DRAGGED, 400f, 88f); ev(v, MouseEvent.MOUSE_RELEASED, 400f, 88f) }
        charsLoaded(v); assertEquals("Ohmsches Gesetz", d.page().highlights.single().text)
        // ein Schritt für „Rückgängig“, und danach läuft das Werkzeug normal weiter
        ui { v.undo() }; assertEquals(0, d.page().highlights.size); drag(v, 74f, 88f, 120f, 88f); assertEquals("Ohmsch", d.page().highlights.single().text)
        // nur geklickt, oder inzwischen ein anderes Werkzeug: nichts nachholen
        ui { PageOps.rotatePage(v, 0) }; paint(); val n = d.page().highlights.size
        ui { ev(v, MouseEvent.MOUSE_PRESSED, 704f, 74f); ev(v, MouseEvent.MOUSE_RELEASED, 704f, 74f) }; charsLoaded(v); assertEquals(n, d.page().highlights.size)
        ui { PageOps.rotatePage(v, 0) }; paint()
        ui { ev(v, MouseEvent.MOUSE_PRESSED, 540f, 704f); ev(v, MouseEvent.MOUSE_DRAGGED, 400f, 704f); ev(v, MouseEvent.MOUSE_RELEASED, 400f, 704f); w.setTool(PcTool.PEN) }; charsLoaded(v)
        assertEquals(n, d.page().highlights.size)
    }

    /** „Text markieren“ ging am PC nur auf dem Text der PDF, nicht wie in der App auch auf getipptem. */
    @Test fun typedTextCanBeMarked() {
        val d = open(); val v = d.view; var hints = 0
        val t = TextBox(100f, 300f, 14f, 0xFF000000.toInt(), "Spule und\nKondensator speichern", font = FontLib.SANS)
        ui { d.page().texts.add(t); w.setTool(PcTool.HILITE); v.onHint = { hints++ } }; charsLoaded(v)
        val row = t.bounds().height() / 2; val y = t.bounds().top + row / 2
        fun x(word: String) = t.x + TextLayout.withFont(t) { TextLayout.measure(t.text.lines().first { word in it }.substringBefore(word), t.size, false) } + 1f
        // in einer Zeile, über das Ende hinaus
        drag(v, x("und"), y, 420f, y)
        d.page().highlights.single().let { h -> assertEquals("und", h.text); assertEquals(4, h.rects.size); assertEquals(x("und") - 1f, h.rects[0], 0.6f) }
        // von einer Zeile in die nächste, bis vor das letzte Wort: je Zeile ein Kasten, alles auf dem Feld
        drag(v, 101f, y, x("speichern") - 5f, y + row)
        val h = d.page().highlights.last(); val b = t.bounds()
        assertEquals("Spule und Kondensator", h.text); assertEquals(8, h.rects.size)
        assertTrue(h.rects.filterIndexed { i, _ -> i % 2 == 0 }.all { it in b.left - 1f..b.right + 1f } && h.rects.filterIndexed { i, _ -> i % 2 == 1 }.all { it in b.top - 1f..b.bottom + 1f }, h.rects.joinToString())
        // auf einer eingefügten Seite ohne PDF-Text: kein Hinweis „kein Text“
        ui { PageOps.insertBlank(v, 0, de.belm.pdfcanvas.Paper.DEFAULT) }; paint()
        ui { d.page(1).texts.add(t) }; drag(v, 101f, y, 160f, y, p = 1)
        assertEquals("Spule und", d.page(1).highlights.single().text); assertEquals(0, hints)
    }

    /** Beim Tippen lief der Cursor unten oder (vergrößert) rechts aus dem Fenster: man schrieb blind weiter. */
    @Test fun theCursorStaysInTheWindow() {
        val d = open(); val v = d.view; ui { w.setTool(PcTool.TEXT); v.zoomAt(3f, 0f, 0f) }
        fun seen(what: String) = v.edit!!.let { e ->
            val (cx, base, _) = e.caretAt(e.caret); val x = v.sx(e.x + cx, 0); val y = v.sy(e.y + base, 0)
            assertTrue(x in 0f..v.width.toFloat() && y in 0f..v.height.toFloat(), "$what: Cursor bei $x, $y im Fenster ${v.width} x ${v.height}")
        }
        val tx = v.tx; val ty = v.ty
        click(v, v.lx(v.width / 2f, 0), v.ly(v.height / 2f, 0)); type(v, "Hier"); assertEquals(tx, v.tx); assertEquals(ty, v.ty)
        type(v, " ist die Spannung am Widerstand proportional zum Strom"); seen("lange Zeile")
        key(v, KeyEvent.VK_HOME); seen("Pos1")
        repeat(20) { key(v, KeyEvent.VK_ENTER) }; type(v, "unten"); seen("zwanzig Zeilen weiter")
        repeat(25) { key(v, KeyEvent.VK_UP) }; seen("wieder oben")
    }

    /** Wer beim Markieren weit über das Ende einer Zeile hinauszog, bekam gar keine Markierung. */
    @Test fun markStaysWhenDraggedPastTheText() {
        val d = open(); val v = d.view
        ui { w.setTool(PcTool.HILITE); ev(v, MouseEvent.MOUSE_PRESSED, 74f, 88f); ev(v, MouseEvent.MOUSE_RELEASED, 74f, 88f) }; charsLoaded(v)
        drag(v, 74f, 88f, 400f, 88f)
        assertEquals("Ohmsches Gesetz", d.page().highlights.single().text)
        // wer weit weg vom Text anfängt, markiert weiterhin nichts
        drag(v, 300f, 500f, 400f, 500f)
        assertEquals(1, d.page().highlights.size)
    }

    /** „Inhalt und Lesezeichen“ nach dem Verschieben einer Seite: Seitenzahl stimmt, „Entfernen“ trifft das gewählte. */
    @Test fun contentsFollowThePages() {
        val d = open(4); val v = d.view; val doc = d.session.doc
        ui { doc.bookmarks[v.pid(2)] = "Drei"; doc.bookmarks[v.pid(3)] = "Vier"; w.stage.side.apply { show(null); show(v); showContents(true) } }
        val dlg = w.stage.side
        @Suppress("UNCHECKED_CAST") val list = all(dlg, JList::class.java).single() as JList<Pair<String, Int>>
        fun rows() = ui { (0 until list.model.size).map { list.model.getElementAt(it) } }
        assertEquals(listOf("★ Drei" to 2, "★ Vier" to 3), rows())
        ui { PageOps.movePage(v, 3, 0) }
        assertEquals(setOf("★ Drei" to 3, "★ Vier" to 0), rows().toSet())
        ui { list.selectedIndex = rows0(list).indexOfFirst { it.first == "★ Vier" }; all(dlg, AbstractButton::class.java).first { it.text == "Lesezeichen entfernen" }.doClick() }
        assertEquals(listOf("Drei"), doc.bookmarks.values.toList())
    }
    private fun rows0(l: JList<Pair<String, Int>>) = (0 until l.model.size).map { l.model.getElementAt(it) }

    /** Suche: am Zeilenende getrennte Wörter, µ in der anderen Schreibweise und mehrere Wörter in beliebiger Folge fand nur die App. */
    @Test fun theSearchFindsWhatTheAppFinds() {
        val f = File(tmp, "s.pdf")
        PDDocument().use { d ->
            val p = PDPage(); d.addPage(p)
            PDPageContentStream(d, p).use { cs ->
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.setLeading(18f); cs.newLineAtOffset(72f, 700f)
                for (l in listOf("Die elektri-", "sche Leistung", "C = 4,7 \u00B5F")) { cs.showText(l); cs.newLine() }; cs.endText()
            }
            d.save(f)
        }
        val v = ui { w.open(f); w.cur!!.page().texts.add(TextBox(72f, 300f, 12f, 0xFF000000.toInt(), "Strom ".repeat(30) + "Maschenregel nach\nKirchhoff", wrapW = 400f)); w.cur!!.view.also { Features.search(w, it) } }
        val dlg = w.ownedWindows.filterIsInstance<JDialog>().last { it.isDisplayable }
        val field = all(dlg, javax.swing.JTextField::class.java).single(); val list = all(dlg, JList::class.java).single()
        fun hits(q: String): List<String> {
            ui { field.text = q; all(dlg, AbstractButton::class.java).first { it.text == "Suchen" }.doClick() }
            val end = System.nanoTime() + 10_000_000_000L
            while (ui { all(dlg, javax.swing.JLabel::class.java).any { it.text == "Suche …" } } && System.nanoTime() < end) Thread.sleep(20)
            return ui { (0 until list.model.size).map { (list.model.getElementAt(it) as Features.Hit).text } }
        }
        fun marks() = ui { v.searchRects[0].orEmpty() }
        assertEquals(1, hits("elektrische").size); assertEquals(listOf(8), marks().map { it.size }, "in jeder Zeile ein Rechteck")
        assertTrue("4,7 \u00B5F" in hits("\u03BCf").single(), "Groß- und Kleinschreibung wie im Skript")
        assertEquals(1, hits("leistung die").size); assertEquals(2, marks().size, "beide Wörter markiert")
        assertTrue("Maschenregel nach Kirchhoff" in hits("kirchhoff maschen").single(), "Ausschnitt um die Stelle")
        ui { list.selectedIndex = 0 }; assertEquals(0 to 0, ui { v.searchFocus }, "auch die eigene Notiz wird hervorgehoben")
        assertEquals(emptyList(), hits("leistung kirchhoffs"))
    }

    /** Daumentasten der Maus (vor/zurück) zeichneten. */
    @Test fun thumbButtonsDoNotDraw() {
        val d = open(); ui { w.setTool(PcTool.PEN) }
        drag(d.view, 100f, 200f, 200f, 200f, button = 4)
        assertEquals(0, d.page().strokes.size)
    }

    /** Doppelklick auf die Kachel: der zweite Klick landete als Punkt auf der Seite. */
    @Test fun secondClickOfADoubleClickDoesNotDraw() {
        val d = open(); ui { w.setTool(PcTool.PEN) }
        drag(d.view, 100f, 200f, 200f, 200f, clicks = 2)
        assertEquals(0, d.page().strokes.size, "der erste Klick traf die Bibliothek")
        drag(d.view, 100f, 300f, 200f, 300f); drag(d.view, 100f, 310f, 200f, 310f, clicks = 2)
        assertEquals(2, d.page().strokes.size, "schnelles Zeichnen geht")
        ui { w.toLibrary(); w.select(d) }; drag(d.view, 100f, 400f, 200f, 400f, clicks = 2)
        assertEquals(2, d.page().strokes.size, "wieder aus der Bibliothek")
    }

    /** Tasten mit Strg/Alt gehören den Menüs: „Seite nach oben“ (Strg+Umschalt+↑) kam nie an. */
    @Test fun menuKeysReachTheMenu() {
        val d = open(); val v = d.view
        assertFalse(key(v, KeyEvent.VK_UP, InputEvent.CTRL_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK).isConsumed)
        assertTrue(key(v, KeyEvent.VK_DOWN).isConsumed)
        ui { d.page().strokes.add(line(300f)); v.selectAll() }
        assertFalse(key(v, KeyEvent.VK_DOWN, InputEvent.CTRL_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK).isConsumed)
        assertEquals(300f, d.page().strokes.single().y(0), "die Auswahl blieb liegen")
    }

    /** Kleiner Bildschirm: das Fenster ging unten über den Rand. */
    @Test fun windowFitsTheScreen() {
        assertEquals(java.awt.Dimension(1200, 720), MainWindow.startSize(java.awt.Rectangle(0, 0, 1366, 720)))
        assertEquals(java.awt.Dimension(1200, 900), MainWindow.startSize(java.awt.Rectangle(0, 0, 2560, 1400)))
    }

    /** Seite mit angebautem Rand (breiter als A4): der Druck zeigte nur die linke Hälfte, die Ränder fehlten. */
    @Test fun widePagesPrintWhole() {
        val a4 = java.awt.print.PageFormat().apply { paper = java.awt.print.Paper().apply { setSize(595.0, 842.0) } }
        PDDocument().use { d ->
            for ((w, h) in listOf(1190f to 842f, 595f to 842f, 850f to 1200f)) {
                val p = PDPage(PDRectangle(w, h)); d.addPage(p)
                PDPageContentStream(d, p).use { cs -> cs.setNonStrokingColor(java.awt.Color.RED); cs.addRect(w - 40, 20f, 30f, 30f); cs.addRect(10f, h - 50, 30f, 30f); cs.fill() }
            }
            val book = Features.sheets(d, a4)
            assertEquals(3, book.numberOfPages)
            for (i in 0 until 3) {
                val f = book.getPageFormat(i)
                assertEquals(i == 0, f.orientation == java.awt.print.PageFormat.LANDSCAPE, "Blatt $i")
                val img = BufferedImage(f.width.toInt(), f.height.toInt(), BufferedImage.TYPE_INT_RGB)
                val g = img.createGraphics().apply { color = java.awt.Color.WHITE; fillRect(0, 0, img.width, img.height) }
                assertEquals(java.awt.print.Printable.PAGE_EXISTS, book.getPrintable(i).print(g, f, i))
                fun red(x: IntRange, y: IntRange) = x.any { a -> y.any { b -> java.awt.Color(img.getRGB(a, b)).let { it.red > 200 && it.green < 80 } } }
                assertTrue(red(img.width / 2 until img.width, img.height / 2 until img.height), "Blatt $i: Ecke unten rechts fehlt")
                assertTrue(red(0 until img.width / 2, 0 until img.height / 2), "Blatt $i: Ecke oben links fehlt")
            }
        }
    }

    /** Falsches Passwort hieß „nicht erreichbar“, und ein Hinweis verschwand nach 1,5 s mit dem Sichern. */
    @Test fun statusSaysWhatHappened() {
        val d = open()
        ui { d.offline(IllegalStateException(L.t("Anmeldung abgelehnt – Benutzer oder Passwort falsch"))) }
        assertTrue("Anmeldung abgelehnt" in d.status, d.status)
        ui { d.offline(java.net.ConnectException("x")) }; assertTrue("Keine Verbindung" in d.status, d.status)
        ui { d.changed(); d.status = "Hinweis"; d.saveNow() }; assertEquals("Hinweis", d.status)
        ui { d.changed(); d.saveNow() }; assertTrue(d.status.startsWith("Notizen gesichert"), d.status)
    }

    /** Passwort geändert oder Speicher voll: beim Hochladen kam nur eine Nummer, und es hieß „später nochmal“. */
    @Test fun serverSaysWhatIsWrong() {
        var code = 401
        val http = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { it.requestBody.readBytes(); it.sendResponseHeaders(code, -1); it.close() }; http.start()
        try {
            val c = de.belm.pdfcanvas.Nextcloud.Config("http://127.0.0.1:${http.address.port}", "u", "p", "/", raw = true); val f = File(tmp, "x.pdf").apply { writeText("x") }
            val calls = mapOf<String, () -> Unit>("Hochladen" to { de.belm.pdfcanvas.Nextcloud.upload(c, "/x.pdf", f, null) }, "Nachsehen" to { de.belm.pdfcanvas.Nextcloud.stat(c, "/x.pdf") },
                "Ordner" to { de.belm.pdfcanvas.Nextcloud.list(c, "/") }, "Laden" to { de.belm.pdfcanvas.Nextcloud.download(c, "/x.pdf", File(tmp, "y.pdf")) },
                "Umbenennen" to { de.belm.pdfcanvas.Nextcloud.move(c, "/x.pdf", "/z.pdf") }, "Löschen" to { de.belm.pdfcanvas.Nextcloud.delete(c, "/x.pdf") })
            for ((k, say) in listOf(401 to "Anmeldung abgelehnt", 507 to "kein Platz")) { code = k
                for ((n, call) in calls) runCatching(call).exceptionOrNull().let { e -> assertTrue(say in e?.message.orEmpty(), "$n bei $k: ${e?.message}") } }
        } finally { http.stop(0) }
    }

    /** Baut sich die Bibliothek neu auf, während ein Vorschaubild noch entsteht, bekam die neue Kachel es nie. */
    @Test fun everyTileGetsItsPreview() {
        val go = CountDownLatch(1); val got = CountDownLatch(2)
        Thumbs.paused = false
        val make = { go.await(5, TimeUnit.SECONDS); BufferedImage(3, 4, BufferedImage.TYPE_INT_RGB) }
        repeat(2) { assertNull(Thumbs.get(File(tmp, "th"), "x_${tmp.name}_1_1", make) { got.countDown() }) }
        go.countDown()
        assertTrue(got.await(5, TimeUnit.SECONDS), "es fehlen noch ${got.count}")
    }

    /** Zurück zur Bibliothek: derselbe Ordner wie vorher, nicht der Anfang. */
    @Test fun libraryComesBackInTheSameFolder() {
        val dir = File(tmp, "Vorlesung").apply { mkdirs() }
        ctx.getSharedPreferences("library", Context.MODE_PRIVATE).edit().putString("pcFolders", org.json.JSONArray(listOf(dir.absolutePath)).toString()).commit()
        val d = open()
        ui { w.toLibrary() }
        fun lib() = all(w, Library::class.java).single()
        val tile = ui { all(lib(), Tile::class.java).first { it.title == "Vorlesung" } }
        ui { tile.onClick() }; assertFalse(ui { all(lib(), Tile::class.java) }.any { it.title == "Vorlesung" })
        ui { w.select(d); w.toLibrary() }
        assertFalse(ui { all(lib(), Tile::class.java) }.any { it.title == "Vorlesung" }, "wieder am Anfang")
    }

    private fun OpenDoc.text(s: String, x: Float = 100f, y: Float = 300f) { ui { page().texts.add(TextBox(x, y, 12f, 0xFF000000.toInt(), s)) } }
    /** Das Wort [w] im ersten Textfeld markieren. */
    private fun OpenDoc.mark(w: String) = page().texts[0].let { t ->
        val c = t.layout().carets!!; val i = t.text.indexOf(w); val e = i + w.length
        Highlight(floatArrayOf(t.x + c[2 * i], t.y + c[2 * i + 1] - t.size * 0.9f, t.x + c[2 * e], t.y + c[2 * i + 1] + t.size * 0.2f), 0xFFFFE14D.toInt(), w).also { ui { page().highlights.add(it) } }
    }
    /** Was die einzige Markierung gerade überdeckt. */
    private fun OpenDoc.marked(): String = page().highlights.single().let { h -> page().texts.joinToString("") { t ->
        val c = t.layout().carets!!; t.text.filterIndexed { i, _ -> h.contains(t.x + (c[2 * i] + c[2 * i + 2]) / 2, t.y + c[2 * i + 1] - t.size * 0.3f, 0f) } } }
    private fun click(v: PageView, x: Float, y: Float) = drag(v, x, y, x, y)
    private fun OpenDoc.onPage() { for (t in page().texts) t.bounds().let { assertTrue(it.left >= -0.5f && it.top >= -0.5f && it.right <= 612.5f && it.bottom <= 792.5f, "${t.text.take(20)}: $it") } }

    /** Markierung auf getipptem Text blieb stehen, wenn der Text geändert, verschoben, gelöscht oder radiert wurde. */
    @Test fun marksBelongToTheirText() {
        val d = open(); val v = d.view; d.text("Hallo Welt"); val yellow = d.mark("Welt").color; assertEquals("Welt", d.marked())
        ui { w.setTool(PcTool.TEXT) }; click(v, 101f, 306f); key(v, KeyEvent.VK_HOME); type(v, "Neu: "); ui { v.commitText() }
        assertEquals("Neu: Hallo Welt", d.page().texts.single().text); assertEquals("Welt", d.marked(), "davor getippt")
        drag(v, 110f, 306f, 210f, 406f); assertEquals(200f, d.page().texts.single().x, 1f); assertEquals("Welt", d.marked(), "verschoben")
        ui { w.setTool(PcTool.LASSO) }; click(v, 210f, 406f); ui { v.recolorSelection(0xFFD32F2F.toInt()) }
        assertEquals(0xFFD32F2F.toInt(), d.page().texts.single().color); assertEquals(yellow, d.page().highlights.single().color, "Markierung in Textfarbe")
        drag(v, 210f, 406f, 230f, 446f); assertEquals("Welt", d.marked(), "ausgewählt und verschoben")
        ui { v.deleteSelection() }; assertTrue(d.page().texts.isEmpty() && d.page().highlights.isEmpty(), "gelöscht"); ui { v.undo() }; assertEquals("Welt", d.marked())
        ui { w.setTool(PcTool.ERASER) }; click(v, 230f, 446f); assertTrue(d.page().texts.isEmpty() && d.page().highlights.isEmpty(), "radiert")
    }

    /** Eine lange Zeile lief beim Tippen über den Seitenrand hinaus, dort sah man sie nicht mehr. */
    @Test fun typedTextStaysOnThePage() {
        val d = open(); val v = d.view; d.text("Alt", 400f, 100f)
        ui { w.setTool(PcTool.TEXT) }
        for ((x, y) in listOf(402f to 106f, 300f to 300f, 600f to 500f, 300f to 785f)) {
            click(v, x, y); type(v, "Ein langer Satz ".repeat(12)); val e = v.edit!!
            // Pos1 und Ende: die Zeile, die man sieht
            key(v, KeyEvent.VK_HOME); assertTrue(e.caret in 1 until e.sb.length - 1, "Pos1: ${e.caret}")
            key(v, KeyEvent.VK_UP); val up = e.caret; key(v, KeyEvent.VK_END); assertTrue(e.caret in up + 1 until e.sb.length - 1, "Ende: ${e.caret}")
            ui { v.commitText() }; d.onPage()
        }
        assertEquals(4, d.page().texts.size)
        ui { v.insertText("Ein langer übersetzter Satz ".repeat(12).trim(), TextKind.TEXT) }; assertEquals(5, d.page().texts.size); d.onPage()
    }

    /** Notizen ließen sich neben die Seite schieben: dort sind sie nicht zu sehen und nicht mehr zu fassen. */
    @Test fun notesStayOnThePage() {
        val d = open(); val v = d.view; fun s() = d.page().strokes.single()
        ui { d.page().strokes.add(line(300f)); v.selectAll() }; val x0 = s().maxX
        drag(v, 200f, 300f, 900f, 300f); assertEquals(612f, s().maxX, 1f)
        repeat(3) { key(v, KeyEvent.VK_RIGHT, InputEvent.SHIFT_DOWN_MASK) }; assertEquals(612f, s().maxX, 1f)
        ui { v.undo() }; assertEquals(x0, s().maxX, 0.1f, "am Rand gedrückte Pfeiltasten sind keine Schritte")
        ui { v.selectAll() }; drag(v, 304f, 304f, 900f, 304f); assertEquals(612f, s().maxX, 6f)
        d.text("Hallo Welt", 100f, 500f); ui { w.setTool(PcTool.TEXT) }; drag(v, 110f, 506f, 900f, 900f); d.onPage(); assertTrue(d.page().texts.single().x > 400f)
    }

    /** Textfeld aus Versehen geöffnet und Strg+Z: dahinter verschwand zusätzlich der letzte Strich. */
    @Test fun undoWithAnOpenFieldTakesOneStep() {
        val d = open(); val v = d.view; fun texts() = d.page().texts.map { it.text }
        ui { v.insertText("eins", TextKind.TEXT); w.setTool(PcTool.TEXT) }; val t = d.page().texts.single()
        click(v, t.x + 2f, t.y + 6f); assertNotNull(v.edit); key(v, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK); ui { v.undo() }
        assertNull(v.edit); assertEquals(listOf("eins"), texts())
        click(v, t.x + 2f, t.y + 6f); type(v, "x"); ui { v.undo() }; assertEquals(listOf("eins"), texts())
        ui { v.undo() }; assertTrue(texts().isEmpty())
    }

    /** Am rechten unteren Rand kopiert und eingefügt: die Kopie lag halb neben der Seite. */
    @Test fun pastedCopyStaysOnThePage() {
        val d = open(); val v = d.view; d.text("Rand", 580f, 770f); ui { v.selectAll(); v.copySelection(); v.paste(); v.paste() }
        assertEquals(3, d.page().texts.map { it.x to it.y }.toSet().size); d.onPage()
    }

    /** Ein Lesezeichen auf einer Seite ohne Notizen fehlte in „Notizen als Markdown“. */
    @Test fun bookmarkWithoutNotesIsExported() {
        val d = open(); d.session.doc.let { it.bookmarks[it.layout[1].id] = "Prüfung" }
        assertTrue("Prüfung" in Features.markdown(d.session.doc, "t"))
    }

    /** Beim Tippen vor einem markierten Wort lag die Markierung bis zum Schließen des Felds auf dem falschen Wort. */
    @Test fun marksFollowWhileTyping() {
        val d = open(); val v = d.view; d.text("Hallo Welt"); d.mark("Welt")
        fun yellow(): Int = ui {
            val b = BufferedImage(v.width, v.height, BufferedImage.TYPE_INT_RGB); v.paint(b.createGraphics())
            (0 until b.width).first { x -> (0 until b.height).any { y -> b.getRGB(x, y).let { (it shr 16 and 255) > 230 && (it shr 8 and 255) > 200 && (it and 255) < 210 } } }
        }
        ui { w.setTool(PcTool.TEXT) }; click(v, 101f, 306f); key(v, KeyEvent.VK_HOME); val from = yellow(); type(v, "Neu: ")
        val shown = yellow(); ui { v.commitText() }; assertTrue(yellow() > from + 5); assertEquals(yellow(), shown, "beim Tippen")
    }

    /** „Hoch“ aus einer langen in eine viel kürzere Zeile bewegte den Cursor nicht; in einer Tabelle verließ Pos1 die Zelle. */
    @Test fun arrowKeysReachShortLines() {
        val d = open(); val v = d.view; d.text("kurz\neine deutlich längere Zeile\n\nEnde", 60f, 300f); val t = d.page().texts.single(); val s = t.text
        ui { w.setTool(PcTool.TEXT) }; click(v, t.x + 2f, t.y + 6f); val e = v.edit!!
        fun after(from: Int, code: Int): Int { e.caret = from; key(v, code); return e.caret }
        val end = s.indexOf("\n\n"); val empty = end + 1
        assertEquals(4, after(end, KeyEvent.VK_UP)); assertEquals(empty, after(end, KeyEvent.VK_DOWN)); assertEquals(s.length - 4, after(empty, KeyEvent.VK_DOWN))
        assertEquals(5, after(empty, KeyEvent.VK_UP)); assertEquals(5, after(end, KeyEvent.VK_HOME)); assertEquals(end, after(7, KeyEvent.VK_END))
        ui { v.commitText() }; d.page().texts.clear()
        d.page().texts.add(TextBox(60f, 300f, 12f, 0xFF000000.toInt(), "a\tb\nc\tdd", TextKind.TABLE)); click(v, 66f, 306f); val e2 = v.edit!!
        fun cell(from: Int, code: Int): Int { e2.caret = from; key(v, code); return e2.caret }
        assertEquals(6, cell(2, KeyEvent.VK_DOWN)); assertEquals(2, cell(6, KeyEvent.VK_UP)); assertEquals(6, cell(8, KeyEvent.VK_HOME)); assertEquals(1, cell(0, KeyEvent.VK_END))
    }

    /** Klick in den aufgeklappten Text einer Notiz schloss sie und fing daneben ein neues Textfeld an. Ihr Text lief in einer Zeile aus der Seite. */
    @Test fun clickIntoAnOpenNoteSetsTheCaret() {
        val d = open(); val v = d.view; val s = "Prüfungsrelevant: Kapitel 3 bis 5, ohne den Beweis auf Folie 12. Die Herleitung kommt sicher dran, vor allem der Schritt zum Strom."
        for (x in listOf(60f, 585f)) {
            ui { d.page().texts.clear(); d.page().texts.add(TextBox(x, 300f, 12f, 0xFF000000.toInt(), s, TextKind.NOTE)); w.setTool(PcTool.TEXT) }
            click(v, x + 5f, 306f); val e = v.edit!!; val b = e.shown().bounds(); assertEquals(s.length, e.caret, "Weiterschreiben am Ende, wie in der App")
            assertTrue(b.right <= 612f && b.left >= 0f && b.height() > 20f, "Text bei $x: $b")
            click(v, b.left + 40f, b.bottom - 6f)
            assertEquals(e, v.edit, "Notiz bei $x ist zu"); assertTrue(e.caret in s.length / 2 until s.length, "Cursor bei ${e.caret}")
            type(v, "!"); ui { v.commitText() }; assertEquals(s.length + 1, d.page().texts.single().text.length)
        }
    }

    /** Aus Excel oder einer Word-PDF eingefügt: Tabulatoren rücken ein (nur eine Tabelle hat Zellen), weiche Trennzeichen fallen weg. */
    @Test fun pastedTabsIndent() {
        val d = open(); val v = d.view; ui { w.setTool(PcTool.TEXT) }; click(v, 80f, 300f)
        ui { v.typeText("U\t5 V\r\nSpan\u00ADnung") }; assertEquals("U    5 V\nSpannung", v.edit!!.shown().text); ui { v.commitText() }
        ui { d.page().texts.clear(); d.page().texts.add(TextBox(60f, 300f, 12f, 0xFF000000.toInt(), "a\tb", TextKind.TABLE)) }; click(v, 66f, 306f)
        ui { v.edit!!.caret = 3; v.typeText("\tc"); v.commitText() }; assertEquals("a\tb\tc", d.page().texts.single().text)
        // ohne offenes Feld eingefügt: als eigenes Feld genauso
        ui { d.page().texts.clear(); w.setTool(PcTool.LASSO); v.pasteText("U\t5 V\r\n") }; assertEquals("U    5 V", d.page().texts.single().text)
    }

    /** Getippter Text brach am PC anders um als auf dem Tablet. Dieselben Zeilen verlangt dort BugHunt044InputTest. */
    @Test fun linesBreakLikeOnTheTablet() {
        val t = TextBox(60f, 100f, 12f, 0xFF000000.toInt(), "Die Spannung am Widerstand ist proportional zum Strom, der hindurchfließt; bei fester Spannung sinkt der Strom " +
            "mit wachsendem Widerstand. Teilt man die Spannung durch den Strom, erhält man den Widerstand in Ohm.", wrapW = 300f)
        assertEquals(listOf("Die Spannung am Widerstand ist proportional zum", "Strom, der hindurchfließt; bei fester Spannung sinkt der",
            "Strom mit wachsendem Widerstand. Teilt man die", "Spannung durch den Strom, erhält man den", "Widerstand in Ohm."), t.layout().runs.map { it.text.trim() })
    }
}
