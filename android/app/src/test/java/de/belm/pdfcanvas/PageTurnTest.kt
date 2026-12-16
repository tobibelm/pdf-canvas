package de.belm.pdfcanvas

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Seitenweise blättern: immer nur eine Seite im Bild, auch gezoomt; rausgezoomt wieder die ganze Seite. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PageTurnTest {
    private fun view(): DocumentView {
        val ctx = RuntimeEnvironment.getApplication()
        val v = DocumentView(ctx, null)
        v.cfg = ToolConfig(ctx.getSharedPreferences("pt", Context.MODE_PRIVATE))
        v.doc = DocState("c".repeat(64), 3)
        v.refs = (0..2).map { PageRef(it, -1, 0, 595f, 842f) }
        v.relayout()
        v.pageTurn = TURN_HORIZONTAL
        // hoher Handy-Bildschirm: die Seite passt in der Breite, darunter wäre Platz für die nächste
        v.layout(0, 0, 1080, 2200)
        return v
    }

    @Test fun nurEineSeiteAuchGezoomt() {
        val v = view()
        assertEquals(0..0, v.visibleRange())
        v.goToPage(1)
        assertEquals(1, v.currentPage())
        assertEquals(1..1, v.visibleRange())
        // ohne Zoom verschoben (zum Schreiben): bleibt verschoben, nicht zurück in die Mitte
        val ty0 = v.ty
        v.ty -= 300f; v.clamp(); v.snapWhole()
        assertEquals(ty0 - 300f, v.ty, 0.5f)
        // hineingezoomt weit nach unten geschoben: bleibt auf Seite 2, die halbe Bildschirmhöhe davon bleibt im Bild
        v.zoomBy(3f)
        v.ty -= 100_000f; v.clamp()
        assertEquals(1, v.currentPage())
        assertTrue(v.screenY(842f, 1) >= v.height / 2f - 1f)
        // rausgezoomt: wieder die ganze Seite
        v.zoomBy(0.1f); v.snapWhole()
        assertEquals(v.wholeScale(1), v.scale, 1e-4f)
        assertTrue(v.screenY(0f, 1) >= 0f && v.screenY(842f, 1) <= v.height)
        assertEquals((v.height - 842f * v.scale) / 2f, v.screenY(0f, 1), 30f * v.scale)
    }
}
