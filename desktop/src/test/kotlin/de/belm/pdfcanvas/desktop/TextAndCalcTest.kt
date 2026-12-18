package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.TextBox
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.TextLayout
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.JFrame
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TextAndCalcTest {
    private val tmp: File = Files.createTempDirectory("pdfc-t").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }

    private fun session(): DocSession {
        val f = File(tmp, "t.pdf"); PDDocument().use { d -> d.addPage(PDPage()); d.save(f) }
        return DocSession.open(ctx, Store(ctx), f)
    }

    private fun ui(b: () -> Unit) = SwingUtilities.invokeAndWait(b)

    @Test fun typeEditMoveText() {
        val s = session()
        val pdf = PdfPages(s.shownPdf)
        var changes = 0
        lateinit var v: PageView
        ui { v = PageView(s.doc, pdf) { changes++ }; v.setSize(900, 1200); v.fitWidth(); v.tool = PcTool.TEXT }
        fun mouse(id: Int, x: Int, y: Int) = ui { v.dispatchEvent(MouseEvent(v, id, System.currentTimeMillis(), 0, x, y, 1, false, MouseEvent.BUTTON1)) }
        fun click(x: Int, y: Int) { mouse(MouseEvent.MOUSE_PRESSED, x, y); mouse(MouseEvent.MOUSE_RELEASED, x, y) }
        // ohne sichtbares Fenster gibt es keinen Tastatur-Fokus: Tasten direkt an die Ansicht
        fun type(t: String) = ui { for (c in t) v.keyListeners.forEach { it.keyTyped(KeyEvent(v, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, c)) } }
        fun key(code: Int, mods: Int = 0) = ui { v.keyListeners.forEach { it.keyPressed(KeyEvent(v, KeyEvent.KEY_PRESSED, 0, mods, code, KeyEvent.CHAR_UNDEFINED)) } }

        click(200, 300)
        type("U = R·I"); key(KeyEvent.VK_ENTER); type("Pmax")
        key(KeyEvent.VK_ESCAPE)
        val texts = s.doc.page(0).texts
        assertEquals(1, texts.size); assertEquals("U = R·I\nPmax", texts[0].text); assertEquals(1, changes)

        // erneut anklicken: Schreibmarke ans Ende der zweiten Zeile, löschen + weitertippen
        val t = texts[0]; val sc = v.scale
        val b = t.bounds()
        fun sx(x: Float) = ((x + 10f) * sc + (900 - (612f + 20f) * sc) / 2).toInt()
        // Seite steht senkrecht mittig, wenn sie ganz ins Bild passt
        fun sy(y: Float) = ((y + 10f) * sc + maxOf(0f, (1200 - 812f * sc) / 2)).toInt()
        click(sx(b.right - 1f), sy(b.bottom - t.size * 0.5f))
        key(KeyEvent.VK_END); key(KeyEvent.VK_BACK_SPACE); key(KeyEvent.VK_BACK_SPACE); type("in")
        key(KeyEvent.VK_ENTER, KeyEvent.CTRL_DOWN_MASK)
        assertEquals("U = R·I\nPmin", s.doc.page(0).texts[0].text)

        // ziehen verschiebt das Feld (eine Aktion)
        val before = s.doc.page(0).texts[0]
        mouse(MouseEvent.MOUSE_PRESSED, sx(before.x + 5f), sy(before.y + 5f))
        mouse(MouseEvent.MOUSE_DRAGGED, sx(before.x + 5f) + 100, sy(before.y + 5f) + 50)
        mouse(MouseEvent.MOUSE_RELEASED, sx(before.x + 5f) + 100, sy(before.y + 5f) + 50)
        val after = s.doc.page(0).texts[0]
        assertEquals(before.text, after.text)
        assertTrue(after.x > before.x + 50f / sc && after.y > before.y + 20f / sc, "verschoben")
        ui { v.undo() }
        assertEquals(before.x, s.doc.page(0).texts[0].x)

        // Formel tippen
        ui { v.textKind = TextKind.FORMULA }
        click(200, 700); type("\\frac{U}{R} = I_2"); key(KeyEvent.VK_ESCAPE)
        val fm = s.doc.page(0).texts.last()
        assertEquals(TextKind.FORMULA, fm.kind)
        assertTrue(fm.layout().rules.isNotEmpty(), "Bruchstrich gesetzt")

        // fett formatierter Text aus der App: Formatierung wandert beim Tippen mit
        val bold = TextBox(300f, 500f, 12f, 0xFF000000.toInt(), "Hallo Welt", spans = intArrayOf(0, 5, TextLayout.BOLD))
        ui { s.doc.page(0).texts.add(bold); v.textKind = TextKind.TEXT }
        click(sx(300f + 1f), sy(500f + 6f))
        key(KeyEvent.VK_HOME); type(">> "); key(KeyEvent.VK_ESCAPE)
        val nb = s.doc.page(0).texts.first { it.text.endsWith("Welt") }
        assertEquals(">> Hallo Welt", nb.text)
        assertEquals(listOf(3, 8, TextLayout.BOLD), nb.spans.toList())

        // Tastatur-Kürzel der Leiste greifen beim Tippen nicht: „P“ landet im Text
        click(200, 900); type("Pp"); key(KeyEvent.VK_ESCAPE)
        assertEquals("Pp", s.doc.page(0).texts.last().text)

        val img = BufferedImage(900, 1200, BufferedImage.TYPE_INT_RGB)
        ui { v.paint(img.createGraphics()) }; Thread.sleep(1500); ui { v.paint(img.createGraphics()) }
        ImageIO.write(img, "png", File("build/text-shot.png"))
        pdf.close()
    }

    @Test fun calculatorLikeTheApp() {
        val inserted = ArrayList<String>()
        lateinit var c: CalcWindow
        val plotted = ArrayList<String>()
        // ohne Zugriff auf den Bildschirm (z. B. gesperrt) lässt sich kein Fenster anlegen: dann überspringen statt fehlschlagen
        var noScreen = false
        ui { try { c = CalcWindow(JFrame(), ctx, { inserted.add(it) }) { plotted.add(it) } } catch (_: java.awt.HeadlessException) { noScreen = true } }
        org.junit.jupiter.api.Assumptions.assumeFalse(noScreen, "kein Bildschirm-Zugriff")
        var r: String? = null
        ui { r = c.calc("2,5 + 1") }; assertEquals("2,5 + 1 = 3,5", r)
        ui { r = c.calc("2·3") }; assertTrue(r!!.endsWith("= 6"), r)
        ui { r = c.calc("20 % von 80") }; assertTrue(r!!.endsWith("= 16"), r)
        ui { r = c.calc("5 km in m") }; assertTrue(r!!.contains("5000") || r!!.contains("5.000"), r)
        ui { r = c.calc("sqrt(-4)") }; assertTrue(r!!.contains("j"), r)
        ui { c.calc("plot sin(x)") }; assertEquals(listOf("sin(x)"), plotted)
        ui { c.dispose() }
    }
}
