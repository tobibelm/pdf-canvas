package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.PageInk
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.awt.geom.Line2D
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.swing.JComponent
import javax.swing.RepaintManager
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Volle Handschrift-Seiten, zwei nebeneinander: Zeichnen bleibt flott – und sieht aus wie Stück für Stück gezeichnet. */
class InkPaintTest {
    private fun line(color: Int = 0xFF1E5BD8.toInt(), w: (Int) -> Float) = Stroke(Tool.PEN, color).apply { for (k in 0 until 200) add(20f + k * 0.7f, 40f + sin(k * 0.15f) * 15f, w(k)) }
    private val even = line { 1.4f }
    /** Stift mit Druck: dünn – dick – dünn. */
    private val pressed = line { 1.4f + 0.6f * sin(it * 0.05f) }
    private val lifted = line { if (it in 90..110) 0f else 1.4f }

    private fun picture(draw: (Graphics2D) -> Unit) = BufferedImage(420, 160, BufferedImage.TYPE_INT_RGB).also {
        val g = it.createGraphics().smooth(); g.color = Color.WHITE; g.fillRect(0, 0, 420, 160); g.scale(2.2, 2.2); draw(g)
    }
    /** Jedes Stück für sich, genau so breit, wie es ist. */
    private fun piecewise(g: Graphics2D, s: Stroke) {
        g.color = Color(s.color)
        for (i in 0 until s.n - 1) if (s.seg(i)) { g.stroke = BasicStroke((s.w(i) + s.w(i + 1)) / 2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(Line2D.Float(s.x(i), s.y(i), s.x(i + 1), s.y(i + 1))) }
    }

    @Test fun strokesLookLikeTheirPieces() {
        for ((name, s) in listOf("gleichmäßig" to even, "mit Druck" to pressed, "abgesetzt" to lifted)) {
            val a = picture { Ink2D.drawStroke(it, s) }; val b = picture { piecewise(it, s) }
            var ink = 0; var off = 0
            for (y in 0 until a.height) for (x in 0 until a.width) {
                val p = Color(a.getRGB(x, y)); val q = Color(b.getRGB(x, y))
                if (q.red < 200) ink++; if (abs(p.red - q.red) > 60) off++
            }
            assertTrue(ink > 500 && off <= ink / 50, "$name: $off von $ink Bildpunkten sehen anders aus")
        }
    }

    private fun full(seed: Long = 1) = PageInk().apply {
        val r = java.util.Random(seed)
        repeat(400) { val x0 = r.nextFloat() * 170f; val y0 = r.nextFloat() * 65f; strokes.add(Stroke(if (it % 40 == 0) Tool.MARKER else Tool.PEN, if (it % 3 == 0) 0x90C62828.toInt() else 0xFF1E2A5A.toInt()).apply { for (k in 0 until 25) add(x0 + k * 0.6f, y0 + sin(k * 0.5f) * 4f, 1.2f) }) }
    }
    private fun differs(a: BufferedImage, b: BufferedImage) = (0 until a.height).sumOf { y -> (0 until a.width).count { x -> val p = Color(a.getRGB(x, y)); val q = Color(b.getRGB(x, y)); abs(p.red - q.red) + abs(p.green - q.green) + abs(p.blue - q.blue) > 12 } }

    @Test fun fullPagesAreNotDrawnAnewEveryTime() {
        val pg = full(); val l = InkLayers()
        fun time() = (1..5).map { var t = 0L; picture { g -> t = System.nanoTime(); Ink2D.drawPage(g, pg, layers = l); t = System.nanoTime() - t }; t }
        val t = time()
        assertTrue(t.drop(1).min() * 5 < t[0], "beim zweiten Mal noch so langsam: ${t.map { it / 1000 }} µs")
    }

    /** Gemerkte Tinte darf nie veralten: nach jeder Änderung sieht die Seite aus wie frisch gezeichnet. */
    @Test fun rememberedInkIsNeverOld() {
        val pg = full(); val l = InkLayers(); var k = 2.2; var hide: Selection? = null
        fun shot(layers: InkLayers?) = BufferedImage(420, 160, BufferedImage.TYPE_INT_RGB).also { val g = it.createGraphics().smooth(); g.color = Color.WHITE; g.fillRect(0, 0, 420, 160); g.scale(k, k); Ink2D.drawPage(g, pg, hide = hide, layers = layers) }
        var last = shot(null); shot(l)
        fun step(name: String, visible: Boolean = true, change: () -> Unit) {
            change(); val fresh = shot(null)
            assertEquals(0, differs(shot(l), fresh), name); assertEquals(0, differs(shot(l), fresh), "$name, nochmal")
            if (visible) assertTrue(differs(last, fresh) > 0, "$name: der Test ändert nichts Sichtbares"); last = fresh
        }
        val more = line { 2f }; val wide = line { 3f }; val mark = Stroke(Tool.MARKER, 0xFFFFD54F.toInt()).apply { add(10f, 20f, 9f); add(150f, 50f, 9f) }
        step("Strich dazu") { pg.strokes.add(more) }
        step("Textmarker dazu (liegt unter dem Stift)") { pg.strokes.add(mark) }
        step("Rückgängig") { pg.strokes.remove(mark) }
        step("Strich ersetzt, gleiche Anzahl") { pg.strokes[5] = wide }
        step("Reihenfolge", visible = false) { pg.strokes.reverse() }
        step("Auswahl wird gezogen") { hide = Selection(0, listOf(wide), emptyList(), emptyList(), emptyList()) }
        step("losgelassen") { hide = null }
        step("größer") { k = 2.75 }
        step("alles radiert") { pg.strokes.clear() }
        SwingUtilities.invokeAndWait { try { pg.strokes.addAll(full(2).strokes); shot(l); step("Nachtmodus") { Ink2D.night = true } } finally { Ink2D.night = false } }
    }

    /** Scharf wie frisch gerechnet: das Seitenbild liegt Punkt auf Punkt, auch bei 125 % Anzeige und an jeder Rollstelle. */
    @Test fun pdfTextIsSharp() {
        val f = File("../docs/screenshots/Beispiel-Skript.pdf"); val tmp = Files.createTempDirectory("scharf").toFile(); val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
        fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
        val w = ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { pack(); setSize(1100, 900); validate(); open(f.copyTo(File(tmp, "a.pdf"))); validate() } }
        try {
            val v = w.cur!!.view
            fun shot() = ui { BufferedImage(v.width * 5 / 4 + 1, v.height * 5 / 4 + 1, BufferedImage.TYPE_INT_RGB).also { v.paint(it.createGraphics().apply { scale(1.25, 1.25) }) } }
            ui { v.resized() }; shot()   // beim ersten Zeichnen kommt der Zoom
            for ((name, move) in listOf<Pair<String, () -> Unit>>("Start" to {}, "gerollt" to { v.scrollBy(0f, 33.3f) }, "gezoomt" to { v.zoomAt(1.13f, 300f, 300f) })) {
                ui(move); val k = ui { v.scale } * 1.25f
                val page = PDDocument.load(f).use { org.apache.pdfbox.rendering.PDFRenderer(it).renderImage(0, k, org.apache.pdfbox.rendering.ImageType.RGB) }
                val x0 = Math.round(ui { v.sx(0f, 0) } * 1.25f); val y0 = Math.round(ui { v.sy(0f, 0) } * 1.25f)
                fun off(): Int { val s = shot(); var n = 0; for (y in 100 until s.height - 40) for (x in 60 until s.width - 60) { val px = x - x0; val py = y - y0; if (px in 3 until page.width - 3 && py in 3 until page.height - 3 && s.getRGB(x, y) != page.getRGB(px, py)) n++ }; return n }
                var n = off(); val until = System.nanoTime() + 5_000_000_000; while (n > 0 && System.nanoTime() < until) { Thread.sleep(60); n = off() }
                assertEquals(0, n, "$name: so viele Bildpunkte sind anders als frisch gerechnet")
            }
        } finally { ui { w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() } }
    }

    @Test fun writingRepaintsOnlyTheNewPiece() {
        val tmp = Files.createTempDirectory("tinte").toFile(); val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
        fun <T> ui(f: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(f) }; return r!!.getOrThrow() }
        val f = File(tmp, "a.pdf"); PDDocument().use { d -> repeat(2) { d.addPage(PDPage()) }; d.save(f) }
        val old = ui { RepaintManager.currentManager(null) }
        val w = ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { pack(); setSize(1500, 900); validate(); open(f); validate() } }
        try {
            val v = w.cur!!.view
            fun paint(to: BufferedImage, part: Rectangle? = null) = v.paint(to.createGraphics().apply { scale(1.25, 1.25); part?.let { clip(it) } })
            fun blank() = BufferedImage(v.width * 5 / 4 + 1, v.height * 5 / 4 + 1, BufferedImage.TYPE_INT_RGB)
            ui { v.resized(); paint(blank()) }; v.pdf.chars(0) {}; Thread.sleep(300); ui { paint(blank()) }
            var dirty: Rectangle? = null
            ui { RepaintManager.setCurrentManager(object : RepaintManager() {
                override fun addDirtyRegion(c: JComponent, x: Int, y: Int, w: Int, h: Int) { if (c === v) dirty = Rectangle(x, y, w, h).let { dirty?.union(it) ?: it } }
            }) }
            for (t in listOf(PcTool.PEN, PcTool.MARKER)) ui {
                w.setTool(t); val screen = blank(); paint(screen)
                fun mouse(id: Int, k: Int) = v.dispatchEvent(MouseEvent(v, id, System.currentTimeMillis(), 0, Math.round(v.sx(100f + k * 9, 0)), Math.round(v.sy(100f + 40 * sin(k * 0.6f), 0)), 1, false, 1))
                mouse(MouseEvent.MOUSE_PRESSED, 0); paint(screen); dirty = null
                for (k in 1..25) {
                    mouse(MouseEvent.MOUSE_DRAGGED, k); val d = dirty!!; dirty = null
                    assertTrue(d.width * d.height * 25 < v.width * v.height, "$t: neu gemalt wird $d von ${v.size}")
                    paint(screen, d)
                }
                val full = blank(); paint(full)
                assertEquals(0, (0 until full.height).sumOf { y -> (0 until full.width).count { x -> full.getRGB(x, y) != screen.getRGB(x, y) } }, "$t: Reste im Bild")
                mouse(MouseEvent.MOUSE_RELEASED, 25)
            }
        } finally { ui { RepaintManager.setCurrentManager(old); w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() } }
    }
}
