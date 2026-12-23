package de.belm.pdfcanvas

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Eingefügtes überdeckt nichts, und eine gefüllte Form wird als Ganzes umgefärbt. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlacementTest {
    private fun view(): Pair<DocumentView, DocState> {
        val ctx = RuntimeEnvironment.getApplication()
        val v = DocumentView(ctx, null)
        v.cfg = ToolConfig(ctx.getSharedPreferences("pl", Context.MODE_PRIVATE))
        val d = DocState("c".repeat(64), 1)
        v.doc = d
        v.refs = listOf(PageRef(0, -1, 0, 595f, 842f))
        v.relayout(); v.layout(0, 0, 1080, 2200)
        return v to d
    }

    @Test fun ergebnisseLiegenUntereinander() {
        val (v, d) = view()
        repeat(3) { v.addTextCentered(TextBox(0f, 0f, 12f, 0xFF000000.toInt(), "2 + 2 = 4")) }
        val b = d.page(0).texts.map { it.bounds() }
        assertEquals(3, b.size)
        for (i in b.indices) for (j in 0 until i) assertTrue("$i über $j", b[i].top >= b[j].bottom || b[j].top >= b[i].bottom)
    }

    @Test fun volleSeiteBleibtAufDerSeite() {
        val t = TextBox(10f, 10f, 12f, 0xFF000000.toInt(), "x")
        val r = freeSpot(t, listOf(android.graphics.RectF(0f, 0f, 500f, 840f)), 842f)
        assertEquals(10f, r.y, 0f)
    }

    @Test fun fuellungFolgtNurDemGleichenFarbton() {
        fun s(fill: Int) = Stroke(Tool.PEN, 0xFF112233.toInt(), Shape.RECT, fill)
        assertEquals(0x40AABBCC, refill(s(0x40112233), 0xFFAABBCC.toInt()))
        assertEquals(0x40FF0000, refill(s(0x40FF0000), 0xFFAABBCC.toInt()))
        assertEquals(0, refill(s(0), 0xFFAABBCC.toInt()))
    }
}
