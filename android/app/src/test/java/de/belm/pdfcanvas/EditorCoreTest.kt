package de.belm.pdfcanvas

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Rückgängig/Wiederholen und Teil-Radierer – die Stellen, an denen ein Fehler Handschrift kostet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditorCoreTest {
    private fun line(x0: Float, x1: Float, y: Float, n: Int): Stroke {
        val pts = FloatArray(3 * n)
        for (i in 0 until n) { pts[3 * i] = x0 + (x1 - x0) * i / (n - 1); pts[3 * i + 1] = y; pts[3 * i + 2] = 1f }
        return Stroke(Tool.PEN, 0xFF000000.toInt(), pts, n)
    }

    @Test fun mitteRadierenGibtZweiStuecke() {
        val s = line(0f, 100f, 0f, 41)
        val parts = Geometry.eraseSegment(s, 50f, 0f, 5f)!!
        assertEquals(2, parts.size)
        assertTrue(parts[0].maxX < 50f && parts[1].minX > 50f)
        // daneben: nicht getroffen
        assertNull(Geometry.eraseSegment(s, 50f, 40f, 5f))
    }

    @Test fun ganzenStrichRadieren() {
        val s = line(0f, 4f, 0f, 5)
        assertEquals(0, Geometry.eraseSegment(s, 2f, 0f, 20f)!!.size)
    }

    @Test fun rueckgaengigUndWiederholen() {
        val doc = DocState.fromJson(JSONObject(Sample.notes("a".repeat(64))), 3)
        val h = History()
        val n0 = doc.page(0).strokes.size
        h.touch(doc, 0); doc.page(0).strokes.add(line(0f, 10f, 5f, 5))
        assertTrue(h.commit(doc))
        assertNotNull(h.undo(doc))
        assertEquals(n0, doc.page(0).strokes.size)
        assertNotNull(h.redo(doc))
        assertEquals(n0 + 1, doc.page(0).strokes.size)
        // nichts geändert: kein Verlaufseintrag
        h.touch(doc, 0)
        assertFalse(h.commit(doc))
        // nach Rückgängig und neuer Aktion ist Wiederholen weg
        h.undo(doc)
        h.touch(doc, 0); doc.page(0).strokes.add(line(0f, 20f, 9f, 5)); h.commit(doc)
        assertNull(h.redo(doc))
    }

    @Test fun formFuellungBleibtErhalten() {
        val r = Stroke(Tool.PEN, 0xFF000000.toInt(), Shape.RECT, 0x591E88E5)
        r.add(10f, 10f, 1f); r.add(50f, 10f, 1f); r.add(50f, 40f, 1f); r.add(10f, 40f, 1f); r.add(10f, 10f, 1f)
        val back = Stroke.fromJson(r.toJson())
        assertEquals(Shape.RECT, back.shape)
        assertEquals(0x591E88E5, back.fill)
        // ohne Füllung: kein Eintrag, beim Laden 0
        val l = Stroke(Tool.PEN, 0xFF000000.toInt(), Shape.LINE); l.add(0f, 0f, 1f); l.add(5f, 5f, 1f)
        assertEquals(false, l.toJson().has("fill"))
        assertEquals(0, Stroke.fromJson(l.toJson()).fill)
    }
}
