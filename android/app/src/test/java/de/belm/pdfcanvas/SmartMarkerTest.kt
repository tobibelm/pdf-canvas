package de.belm.pdfcanvas

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Smarter Textmarker: auf einer Textzeile → Text-Markierung, sonst normaler Strich. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)   // echte Schriftbreiten
class SmartMarkerTest {
    private fun view(): Pair<DocumentView, DocState> {
        val ctx = RuntimeEnvironment.getApplication()
        val v = DocumentView(ctx, null)
        v.cfg = ToolConfig(ctx.getSharedPreferences("sm", Context.MODE_PRIVATE))
        val d = DocState("b".repeat(64), 1)
        // eingefügte Seite mit getipptem Text (wie PDF-Text markierbar)
        d.page(0).texts.add(TextBox(100f, 100f, 12f, 0xFF000000.toInt(), "Hallo Welt"))
        v.doc = d
        v.refs = listOf(PageRef(0, -1, 0, 595f, 842f))
        return v to d
    }

    private fun stroke(vararg xy: Float) = Stroke(Tool.MARKER, 0xFFFFE14D.toInt()).apply {
        var i = 0
        while (i < xy.size) { add(xy[i], xy[i + 1], 14f); i += 2 }
    }

    @Test fun aufDerZeileWirdMarkiert() {
        val (v, d) = view()
        // Zeichenlage wie gezeichnet (Testumgebung misst Schrift anders als das Gerät)
        val cs = v.typedChars(0).first
        val y = (cs[0].y0 + cs[0].y1) / 2; val x0 = cs[0].x0 + 0.2f; val x1 = cs[4].x1 - 0.2f
        // waagrecht über „Hallo“ (Markerbreite 14 pt darf die Erkennung nicht stören)
        val s = stroke(x0, y, (x0 + x1) / 2, y + 0.5f, x1, y)
        assertTrue(v.smartHilite(s, 0))
        val h = d.page(0).highlights.single()
        assertEquals(Highlight.HL_MARK, h.kind)
        assertTrue(h.text.startsWith("Hal"))
    }

    @Test fun danebenBleibtStrich() {
        val (v, d) = view()
        assertFalse(v.smartHilite(stroke(300f, 400f, 340f, 420f, 380f, 410f), 0))
        // senkrecht durch den Text: mehrere Zeilenhöhen → Malen
        assertFalse(v.smartHilite(stroke(105f, 60f, 105f, 100f, 105f, 140f, 105f, 180f), 0))
        assertTrue(d.page(0).highlights.isEmpty())
    }
}
