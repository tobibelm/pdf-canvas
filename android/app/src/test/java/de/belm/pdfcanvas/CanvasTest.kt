package de.belm.pdfcanvas

import android.graphics.RectF
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Unendliche Leinwand: Flag wird gespeichert, Export-Ausschnitt und A4-Aufteilung stimmen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CanvasTest {
    @Test fun flagUeberlebtSpeichern() {
        val d = DocState("a".repeat(64), 1).apply { canvas = true }
        assertTrue(DocState.fromJson(JSONObject(d.toJsonText()), 1).canvas)
        assertTrue(!DocState.fromJson(JSONObject(DocState("a".repeat(64), 1).toJsonText()), 1).canvas)
    }

    @Test fun a4BlaetterDeckenAusschnittAb() {
        val r = RectF(-1000f, 200f, 300f, 900f)          // 1300 × 700 pt, weit links der Seite
        val t = CanvasExport.tiles(r, 842f, 595f)
        assertEquals(4, t.size)                           // 2 × 2 Blätter A4 quer
        val all = RectF(t[0]).apply { t.forEach { union(it) } }
        assertTrue(all.contains(r))
        assertEquals(r.centerX(), all.centerX(), 0.01f)
        assertEquals(1, CanvasExport.tiles(RectF(0f, 0f, 842f, 595f), 842f, 595f).size)
    }

    @Test fun leereBlaetterErkannt() {
        val pg = PageInk().apply { strokes.add(Stroke(Tool.PEN, 0, floatArrayOf(10f, 10f, 1f, 20f, 20f, 1f), 2)) }
        assertTrue(CanvasExport.hasContent(pg, RectF(0f, 0f, 100f, 100f)))
        assertTrue(!CanvasExport.hasContent(pg, RectF(500f, 500f, 900f, 900f)))
    }

    @Test fun raenderReichenGenauBisZumAusschnitt() {
        val d = DocState("a".repeat(64), 1)
        CanvasExport.fitMargins(d, 842f, 595f, RectF(-100f, 50f, 1000f, 700f))
        val pg = d.page(0)
        assertEquals(100f, pg.marginL, 0f); assertEquals(0f, pg.marginT, 0f)
        assertEquals(158f, pg.marginPt, 0.01f); assertEquals(105f, pg.marginB, 0.01f)
    }
}
