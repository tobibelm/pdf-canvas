package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.FormatExport
import de.belm.pdfcanvas.GraphFn
import de.belm.pdfcanvas.GraphSpec
import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.MM
import de.belm.pdfcanvas.Paper
import de.belm.pdfcanvas.Shape
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FeaturesTest {
    private val tmp: File = Files.createTempDirectory("pdfc-f").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }

    private fun session(pages: Int = 2): DocSession {
        val f = File(tmp, "f.pdf")
        PDDocument().use { d ->
            repeat(pages) {
                val p = PDPage(); d.addPage(p)
                PDPageContentStream(d, p).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(72f, 700f); cs.showText("Ohmsches Gesetz Seite ${it + 1}"); cs.endText() }
            }
            d.save(f)
        }
        return DocSession.open(ctx, Store(ctx), f)
    }

    private fun ui(b: () -> Unit) = SwingUtilities.invokeAndWait(b)
    private lateinit var v: PageView
    private fun view(s: DocSession): PageView { ui { v = PageView(s.doc, PdfPages(s.shownPdf), s.imgDir) { }; v.setSize(900, 1200); v.fitWidth() }; return v }
    /** Seiten-Punkt → Bildschirm (Seite 0). */
    private fun at(x: Float, y: Float) = v.sx(x, 0).toInt() to v.sy(y, 0).toInt()
    private fun mouse(id: Int, x: Float, y: Float, shift: Boolean = false, ctrl: Boolean = false) {
        val (sx, sy) = at(x, y)
        val mods = (if (shift) MouseEvent.SHIFT_DOWN_MASK else 0) or (if (ctrl) MouseEvent.CTRL_DOWN_MASK else 0)
        ui { v.dispatchEvent(MouseEvent(v, id, System.currentTimeMillis(), mods, sx, sy, 1, false, MouseEvent.BUTTON1)) }
    }
    /** Zwei Seiten zugleich im Bild: auch die zweite wird gezeichnet (der Ausschnitt wurde früher in falschen Koordinaten zurückgesetzt). */
    @Test fun secondVisiblePageIsPainted() {
        val s = session(3)
        val v = view(s)
        // vergrößert, Fenster niedrig, Seite 2 beginnt oben im Bild (wie beim Weiterlesen auf Seite 2)
        val img = BufferedImage(900, 500, BufferedImage.TYPE_INT_RGB)
        // erstes Zeichnen passt an die Breite an – danach erst vergrößern und blättern
        ui { v.setSize(900, 500); v.paint(img.createGraphics()); v.zoomAt(2f, 0f, 0f); v.scrollBy(0f, v.sy(0f, 1) - 60f); v.paint(img.createGraphics()) }
        // knapp unter dem Anfang der zweiten Seite: Papier (weiß), nicht Schreibtisch
        val y = v.sy(40f, 1).toInt()
        assertTrue(y in 0 until 500, "Seite 2 liegt im Bild")
        assertEquals(0xFFFFFF, img.getRGB(450, y) and 0xFFFFFF, "Seite 2 ist gezeichnet")
        // Vorschau der Bibliothek: erste Seite samt Notizen, weißes Blatt
        val th = Thumbs.render(s.shownPdf, s.imgDir) { n -> Store(ctx).loadInk(s.sha, n) }!!
        assertEquals(Thumbs.WIDTH, th.width)
        assertTrue(th.height > th.width)
        s.close()
    }

    private fun drag(x0: Float, y0: Float, x1: Float, y1: Float, shift: Boolean = false) {
        mouse(MouseEvent.MOUSE_PRESSED, x0, y0); for (k in 1..10) mouse(MouseEvent.MOUSE_DRAGGED, x0 + (x1 - x0) * k / 10, y0 + (y1 - y0) * k / 10, shift); mouse(MouseEvent.MOUSE_RELEASED, x1, y1)
    }

    @Test fun shapesLassoAndUndo() {
        val s = session(); view(s)
        ui { v.tool = PcTool.SHAPE; v.shapeKind = Shape.RECT; v.shapeFill = 0x400000FF }
        drag(100f, 100f, 200f, 160f)
        ui { v.shapeKind = Shape.ARROW }
        drag(100f, 300f, 250f, 320f, shift = true)          // eingerastet: waagerecht
        ui { v.shapeKind = Shape.RESISTOR }
        drag(300f, 400f, 400f, 400f)
        val st = s.doc.page(0).strokes
        assertEquals(listOf(Shape.RECT, Shape.ARROW, Shape.RESISTOR), st.map { it.shape })
        assertEquals(0x400000FF, st[0].fill)
        assertEquals(st[1].y(0), st[1].y(1), 0.01f)

        // Lasso um Rechteck und Pfeil: verschieben um 50/20
        ui { v.tool = PcTool.LASSO }
        mouse(MouseEvent.MOUSE_PRESSED, 80f, 80f)
        listOf(270f to 80f, 270f to 340f, 80f to 340f, 80f to 81f).forEach { (x, y) -> mouse(MouseEvent.MOUSE_DRAGGED, x, y) }
        mouse(MouseEvent.MOUSE_RELEASED, 80f, 81f)
        val sel = v.selection!!
        assertEquals(2, sel.strokes.size)
        val x0 = st[0].minX
        drag(150f, 130f, 200f, 150f)
        assertEquals(x0 + 50f, s.doc.page(0).strokes[0].minX, 0.6f)
        // Ecke ziehen = skalieren
        val b = v.selection!!.bounds()!!
        drag(b.x + b.width + 3f, b.y + b.height + 3f, b.x + b.width * 2 + 3f, b.y + b.height * 2 + 3f)
        assertTrue(s.doc.page(0).strokes[0].maxX - s.doc.page(0).strokes[0].minX > 150f, "doppelt so groß")
        // kopieren + einfügen, umfärben, löschen, rückgängig
        ui { v.copySelection(); v.paste() }
        assertEquals(5, s.doc.page(0).strokes.size)
        ui { v.recolorSelection(0xFFD32F2F.toInt()) }
        assertEquals(2, s.doc.page(0).strokes.count { (it.color and 0xFFFFFF) == 0xD32F2F })
        ui { v.deleteSelection() }
        assertEquals(3, s.doc.page(0).strokes.size)
        ui { v.undo(); v.undo() }
        assertEquals(5, s.doc.page(0).strokes.size)
    }

    @Test fun underlineAndTape() {
        val s = session(); view(s)
        ui { v.tool = PcTool.HILITE; v.hiliteKind = Highlight.HL_UNDER }
        mouse(MouseEvent.MOUSE_PRESSED, 75f, 87f); Thread.sleep(1500); mouse(MouseEvent.MOUSE_RELEASED, 75f, 87f)
        drag(75f, 87f, 160f, 87f)
        val h = s.doc.page(0).highlights.single()
        assertEquals(Highlight.HL_UNDER, h.kind); assertEquals(0xFFD32F2F.toInt(), h.color); assertTrue(h.text.startsWith("Ohm"), h.text)
        // Abdeckband darüber, Strg+Klick deckt auf (nur Anzeige)
        ui { v.tool = PcTool.TAPE }
        drag(70f, 85f, 200f, 85f)
        val t = s.doc.page(0).strokes.single()
        assertEquals(Tool.TAPE, t.tool); assertEquals(2, t.n)
        mouse(MouseEvent.MOUSE_PRESSED, 120f, 85f, ctrl = true); mouse(MouseEvent.MOUSE_RELEASED, 120f, 85f, ctrl = true)
        assertTrue(t in Ink2D.tapeOpen)
        assertEquals(1, s.doc.page(0).strokes.size, "Strg+Klick zeichnet nichts")
    }

    @Test fun marginsAndPages() {
        val s = session(3); view(s)
        ui { PageOps.cycleMargin(v) }
        assertEquals(90f * MM, s.doc.page(v.pid(0)).marginPt, 0.01f)
        // Notiz im Rand: Rand lässt sich nicht unter sie verkleinern
        ui { s.doc.page(v.pid(0)).strokes.add(de.belm.pdfcanvas.Stroke(Tool.PEN, -16777216).apply { add(650f, 100f, 1f); add(680f, 120f, 1f) }) }
        var msg = ""
        ui { msg = PageOps.setMargins(v, listOf(0), 0f, 0f, 0f, 0f, null) }
        assertTrue(msg.isNotEmpty()); assertTrue(s.doc.page(v.pid(0)).marginPt >= 680f - 612f)
        ui { PageOps.insertBlank(v, 0, Paper.DEFAULT.copy(pattern = de.belm.pdfcanvas.Pattern.LINES)) }
        assertEquals(4, s.doc.layout.size); assertTrue(s.doc.layout[1].blank)
        ui { PageOps.movePage(v, 1, 3) }
        assertTrue(s.doc.layout[3].blank)
        ui { PageOps.rotatePage(v, 1) }
        assertEquals(90, s.doc.layout[1].rot)
        ui { PageOps.deletePage(v, 3) }
        assertEquals(3, s.doc.layout.size)
        ui { repeat(3) { v.undo() } }
        assertEquals(4, s.doc.layout.size); assertTrue(s.doc.layout[1].blank)
        // speichern + wieder öffnen: alles bleibt (gleiches Format wie die App)
        val before = s.doc.snapshot().apply { seen.clear() }.toJsonText(1)
        s.savePdf()
        val c2 = Context(File(tmp, "other"))
        assertEquals(before, DocSession.open(c2, Store(c2), s.target).doc.snapshot().apply { seen.clear() }.toJsonText(1))
        // Bild auf einer gedrehten Seite zeichnen
        val img = BufferedImage(900, 1200, BufferedImage.TYPE_INT_RGB)
        ui { v.goToPage(0); v.paint(img.createGraphics()) }; Thread.sleep(1500); ui { v.paint(img.createGraphics()) }
        ImageIO.write(img, "png", File("build/pages-shot.png"))
    }

    @Test fun imageGraphExportVersions() {
        val s = session(); view(s)
        val png = File(tmp, "bild.png")
        ImageIO.write(BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB).apply { createGraphics().apply { color = java.awt.Color.RED; fillRect(0, 0, 40, 20) } }, "png", png)
        var ok = false
        ui { ok = v.insertImage(png) }
        assertTrue(ok)
        val im = s.doc.page(0).images.single()
        assertTrue(File(s.imgDir, im.file).exists())
        val g = GraphSpec(listOf(GraphFn("sin(x)", 0xFF0D33BF.toInt())), -5.0, 5.0, -2.0, 2.0, BooleanArray(4) { it != 2 }, false).toJson()
        ui { v.insertText(g, TextKind.GRAPH) }
        assertEquals(TextKind.GRAPH, s.doc.page(0).texts.single().kind)
        ui { s.doc.page(0).strokes.add(de.belm.pdfcanvas.Stroke(Tool.PEN, -16777216).apply { add(100f, 500f, 1f); add(200f, 520f, 1f) }) }
        s.saveNotes()
        // Export: jedes Format schreibt eine lesbare Datei
        val pdf = Features.exportTemp(ctx, s, Features.Variant.BURNED)
        PDDocument.load(pdf).use { assertEquals(2, it.numberOfPages) }
        val ed = Features.exportTemp(ctx, s, Features.Variant.EDITABLE)
        PDDocument.load(ed).use { d -> assertTrue(d.getPage(0).annotations.isNotEmpty(), "Anmerkungen") }
        val imgs = Features.renderPages(ctx, pdf, false, 72f)
        assertEquals(2, imgs.size)
        for ((name, write) in listOf<Pair<String, (java.io.OutputStream) -> Unit>>(
            "docx" to { FormatExport.writeDocx(it, "t", emptyList(), imgs) }, "odt" to { FormatExport.writeOdt(it, "t", emptyList(), imgs) },
            "html" to { FormatExport.writeHtml(it, "t", FormatExport.pageTexts(ctx, pdf), null) }, "txt" to { FormatExport.writeTxt(it, "t", FormatExport.pageTexts(ctx, pdf)) })) {
            val f = File(tmp, "out.$name"); f.outputStream().use(write)
            assertTrue(f.length() > 100, name)
        }
        assertTrue(File(tmp, "out.txt").readText().contains("Ohmsches Gesetz"))
        assertTrue(Features.markdown(s.doc, "t").contains("Graph: sin(x)"))
        // Fassung wiederherstellen bekommt einen neuen Stempel (sonst hielte der Abgleich sie für alt)
        s.store.backupInk(s.sha)
        ui { s.doc.page(0).texts.clear() }
        val stampBefore = s.saveNotes()
        val v0 = s.store.versions(s.sha).first().second
        val oldStamp = de.belm.pdfcanvas.inkSavedIn(v0.readText())
        assertTrue(oldStamp < stampBefore)
        val d = DocState.fromJson(org.json.JSONObject(v0.readText()), s.pageCount)
        s.store.backupInk(s.sha); s.store.saveInk(d.toJsonText(s.nextStamp()), s.sha); s.reload()
        assertEquals(1, s.doc.page(0).texts.size)
        assertTrue(s.store.inkSavedAt(s.sha) > stampBefore)
    }

    /** Schwebende Leisten (und Blättern, durchscheinender Stift): Anfang und Ende des Dokuments bleiben neben ihnen erreichbar, ein Klick auf die Leiste zeichnet nicht. */
    @Test fun floatingBarsLeaveContentReachable() {
        val s = session(3); val v = view(s)
        ui {
            v.setSize(900, 500); v.paint(BufferedImage(900, 500, BufferedImage.TYPE_INT_RGB).createGraphics())
            v.setInsets(80f, 44f)
            v.goToPage(0); assertTrue(v.sy(0f, 0) in 80f..100f, "Anfang unter der Leiste: ${v.sy(0f, 0)}")
            v.scrollBy(0f, 1e6f); val last = v.pageCount - 1
            assertTrue(v.sy(v.sizes[last].second, last) <= 500 - 44, "Ende verdeckt")
        }
        // frisch geöffnet auf Seite 1: Seitenanfang neben der Leiste, auch wenn sie danach höher wird; Blättern auch bei kleinen Seiten
        ui {
            val f = PageView(s.doc, PdfPages(s.shownPdf), s.imgDir) { }
            f.setInsets(80f, 44f); f.setSize(900, 500); f.paint(BufferedImage(900, 500, BufferedImage.TYPE_INT_RGB).createGraphics())
            assertTrue(f.sy(0f, 0) >= 80f, "Seite 1 beginnt unter der Leiste: ${f.sy(0f, 0)}")
            f.setInsets(120f, 44f); assertTrue(f.sy(0f, 0) >= 120f)
            f.setSize(900, 800); f.zoomAt(0.45f, 0f, 0f); f.goToPage(0)
            f.turnPage(1); assertTrue(f.sy(0f, 1) in 120f..150f, "Seite 2 oben: ${f.sy(0f, 1)}")
            f.turnPage(-1); assertTrue(f.sy(0f, 0) in 120f..150f, "zurück auf Seite 1: ${f.sy(0f, 0)}")
        }
        // durchscheinender Stift: überall gleich dunkel (keine Fugen), auch bei wechselnder Breite
        val im = BufferedImage(200, 60, BufferedImage.TYPE_INT_RGB); val ig = im.createGraphics(); ig.color = java.awt.Color.WHITE; ig.fillRect(0, 0, 200, 60)
        Ink2D.drawStroke(ig, de.belm.pdfcanvas.Stroke(Tool.PEN, 0x66000000).also { k -> for (i in 0..30) k.add(20f + i * 5f, 30f, 12f + i % 4) })
        val tones = (25..165).map { im.getRGB(it, 30) and 0xFF }.toSet()
        assertTrue(tones.max() - tones.min() <= 2, "Fugen: $tones"); assertTrue(tones.first() in 140..165)
        // Fenster schmaler: Zoom passt sich an, solange niemand selbst gezoomt hat
        ui {
            val f = PageView(s.doc, PdfPages(s.shownPdf), s.imgDir) { }
            f.setSize(1000, 500); f.paint(BufferedImage(1000, 500, BufferedImage.TYPE_INT_RGB).createGraphics()); val z = f.scale
            f.goToPage(1); f.setSize(500, 500); f.resized()
            assertTrue(f.scale < z * 0.6f); assertTrue(f.sy(0f, 1) in 0f..60f, "gleiche Stelle bleibt oben: ${f.sy(0f, 1)}")
            f.zoomAt(2f, 0f, 0f); val own = f.scale; f.setSize(900, 500); f.resized(); assertEquals(own, f.scale)
        }
        val bar = Floating(java.awt.FlowLayout())
        val stage = Stage(bar, Floating(java.awt.FlowLayout()), Floating(java.awt.FlowLayout()), javax.swing.JLabel(" "), Floating(java.awt.FlowLayout()))
        bar.add(javax.swing.Box.createRigidArea(java.awt.Dimension(300, 44)))
        ui { stage.show(listOf(v), 0); stage.setSize(900, 500); stage.doLayout() }
        assertTrue(bar.mouseListeners.isNotEmpty(), "Klicks auf freie Stellen der Leiste dürfen nicht zur Seite durchfallen")
        assertTrue(stage.getComponentAt(bar.x + 100, 30) === bar, "Leiste liegt über der Seite")
    }
}
