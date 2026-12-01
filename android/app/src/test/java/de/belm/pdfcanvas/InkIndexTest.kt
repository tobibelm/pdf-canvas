package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Handschrift in Zeilen gruppieren und Änderungen erkennen ([InkIndex]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InkIndexTest {
    private fun s(x0: Float, y0: Float, x1: Float, y1: Float) =
        Stroke(Tool.PEN, 0xFF000000.toInt(), floatArrayOf(x0, y0, 1f, x1, y1, 1f), 2)

    @Test fun zeilenUndLuecken() {
        // Zeile 1: zwei Wörter dicht beieinander, Zeile 2 darunter, dazu eine Randnotiz weit rechts in Zeile 1
        val a = s(100f, 100f, 110f, 115f); val b = s(114f, 102f, 130f, 116f)
        val c = s(100f, 140f, 140f, 155f)
        val far = s(400f, 101f, 420f, 114f)
        val got = InkIndex.lines(listOf(c, far, b, a))
        assertEquals(3, got.size)
        assertEquals(setOf(a, b), got[0].toSet())
        assertEquals(setOf(far), got[1].toSet())
        assertEquals(setOf(c), got[2].toSet())
    }

    @Test fun pruefsummeMerktAenderungen() {
        val a = s(100f, 100f, 110f, 115f); val b = s(114f, 102f, 130f, 116f)
        val h = InkIndex.hash(listOf(a, b))
        assertEquals(h, InkIndex.hash(listOf(a, b)))
        assertNotEquals(h, InkIndex.hash(listOf(a)))
        assertNotEquals(h, InkIndex.hash(listOf(a, s(114f, 122f, 130f, 136f))))
    }
}
