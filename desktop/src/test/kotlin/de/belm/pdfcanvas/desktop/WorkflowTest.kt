package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Shape
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.TextKind
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Ein ganzer Arbeitsgang im echten Fenster mit Mausereignissen: zeichnen, Form, Text, verschieben, radieren, rückgängig, sichern, neu öffnen. */
class WorkflowTest {
    @Test fun drawMoveEraseSaveReopen() {
        val tmp = Files.createTempDirectory("wf").toFile()
        val ctx = Context(File(tmp, "app")); L.init(ctx); Fonts.init(ctx)
        val f = File(tmp, "w.pdf"); PDDocument().use { d -> repeat(2) { d.addPage(PDPage()) }; d.save(f) }
        fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
        val w = try { ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { setSize(1100, 900); pack(); setSize(1100, 900); validate() } } } catch (_: java.awt.HeadlessException) { return }
        val s = DocSession.open(ctx, Store(ctx), f)
        ui { w.show(s, f, f.name); w.validate(); w.rootPane.paint(BufferedImage(1100, 900, BufferedImage.TYPE_INT_RGB).createGraphics()) }
        val v = ui { w.view!! }
        fun tool(t: PcTool) = ui { w.setTool(t) }
        /** Ziehen in Seitenkoordinaten (Punkt). */
        fun drag(vararg xy: Float) = ui {
            fun ev(id: Int, i: Int) = v.dispatchEvent(MouseEvent(v, id, System.currentTimeMillis(), MouseEvent.BUTTON1_DOWN_MASK, v.sx(xy[i], 0).toInt(), v.sy(xy[i + 1], 0).toInt(), 1, false, MouseEvent.BUTTON1))
            ev(MouseEvent.MOUSE_PRESSED, 0); for (i in 2 until xy.size step 2) ev(MouseEvent.MOUSE_DRAGGED, i); ev(MouseEvent.MOUSE_RELEASED, xy.size - 2)
        }
        val pg = s.doc.page(v.pid(0))
        tool(PcTool.PEN); drag(100f, 100f, 150f, 120f, 200f, 100f)
        assertEquals(1, pg.strokes.size)
        assertEquals(100f, pg.strokes[0].minX, 3f)
        tool(PcTool.SHAPE); ui { v.shapeKind = Shape.RECT }; drag(100f, 200f, 150f, 230f, 200f, 260f)
        assertEquals(Shape.RECT, pg.strokes[1].shape)
        ui { v.insertText("Notiz", TextKind.TEXT) }
        assertEquals(1, pg.texts.size)
        // Lasso um den ersten Strich, dann am Strich 50 pt nach rechts ziehen
        tool(PcTool.LASSO); drag(80f, 80f, 220f, 80f, 220f, 140f, 80f, 140f, 80f, 80f)
        assertEquals(1, ui { v.selection!!.strokes.size })
        drag(150f, 110f, 175f, 110f, 200f, 110f)
        assertEquals(1, pg.strokes.count { it.shape == null && it.minX in 145f..155f }, "Strich verschoben")
        // Rechteck wegradieren und zurückholen
        tool(PcTool.ERASER); drag(150f, 195f, 150f, 200f, 150f, 205f)
        assertTrue(pg.strokes.none { it.shape == Shape.RECT }); ui { v.undo() }; assertEquals(2, s.doc.page(v.pid(0)).strokes.size)
        assertTrue(ui { w.cur!!.saveNow() })
        ui { w.dispose() }; s.close()
        val t = DocSession.open(ctx, Store(ctx), f)
        val q = t.doc.page(t.doc.layout[0].id)
        assertEquals(2, q.strokes.size); assertEquals("Notiz", q.texts.single().text)
        assertEquals(1, q.strokes.count { it.shape == null && it.minX in 145f..155f })
        t.close()
    }
}
