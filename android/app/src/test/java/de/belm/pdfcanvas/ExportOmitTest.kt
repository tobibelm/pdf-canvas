package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Export: einzeln abgewählte Arten fehlen in der Kopie, das Dokument selbst bleibt vollständig. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportOmitTest {
    @Test fun nurAbgewaehltesFaelltWeg() {
        val d = DocState("a".repeat(64), 1)
        val pg = d.page(0)
        pg.strokes.add(Stroke(Tool.PEN, 0xFF000000.toInt(), floatArrayOf(1f, 1f, 1f, 5f, 5f, 1f), 2))
        pg.strokes.add(Stroke(Tool.MARKER, 0xFFFFE14D.toInt(), floatArrayOf(1f, 1f, 1f, 5f, 5f, 1f), 2))
        pg.strokes.add(Stroke(Tool.PEN, 0xFF000000.toInt(), floatArrayOf(1f, 1f, 1f, 5f, 5f, 1f), 2, Shape.RECT))
        pg.highlights.add(Highlight(floatArrayOf(0f, 0f, 10f, 10f), 0xFFFFE14D.toInt(), "x", Highlight.HL_MARK))
        pg.texts.add(TextBox(10f, 10f, 12f, 0xFF000000.toInt(), "Text"))
        val snap = d.snapshot()
        omitKinds(snap, setOf("marker", "hilite"))
        val sp = snap.page(0)
        assertEquals(2, sp.strokes.size)          // Handschrift + Form bleiben
        assertEquals(0, sp.highlights.size)
        assertEquals(1, sp.texts.size)
        // das Dokument selbst ist unberührt
        assertEquals(3, pg.strokes.size); assertEquals(1, pg.highlights.size)
    }
}
