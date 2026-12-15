package de.belm.pdfcanvas

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** „=“ erkennen und die Rechnung links davon einsammeln ([MathAssist]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MathAssistTest {
    private fun line(vararg xy: Float): Stroke {
        val pts = FloatArray(xy.size / 2 * 3)
        for (i in 0 until xy.size / 2) { pts[3 * i] = xy[2 * i]; pts[3 * i + 1] = xy[2 * i + 1]; pts[3 * i + 2] = 1f }
        return Stroke(Tool.PEN, 0xFF000000.toInt(), pts, xy.size / 2)
    }

    // „7+1=“ in etwa 20 pt hoher Schrift ab x=100, Grundlinie y≈120
    private val seven = line(100f, 100f, 112f, 100f, 104f, 120f)
    private val plusH = line(118f, 110f, 130f, 110f)
    private val plusV = line(124f, 104f, 124f, 116f)
    private val one = line(138f, 100f, 138f, 120f)
    private val eq1 = line(146f, 107f, 158f, 107f)
    private val eq2 = line(146f, 113f, 158f, 113f)
    private val far = line(400f, 100f, 400f, 120f)        // anderes Wort weiter rechts
    private val below = line(100f, 200f, 120f, 200f)      // nächste Zeile

    @Test fun gleichheitszeichen() {
        assertTrue(MathAssist.isEquals(eq1, eq2))
        assertFalse(MathAssist.isEquals(plusH, plusV))       // Plus: einer senkrecht
        assertFalse(MathAssist.isEquals(eq1, line(146f, 160f, 158f, 160f)))  // zu weit auseinander
        assertFalse(MathAssist.isEquals(eq1, line(146f, 113f, 190f, 113f)))  // ganz verschieden lang
    }

    @Test fun kubikwurzelWirdAlsEchteWurzelGesetzt() {
        // Rechner-Syntax → Formel-Syntax: Kubikwurzel als Wurzel mit Index 3 (nicht als Zeichen „∛(…)“)
        assertEquals("\\sqrt[3]{x}", MathPretty.toFormula("∛(x)"))
        assertEquals("\\sqrt{x}", MathPretty.toFormula("√(x)"))
        assertEquals("\\sqrt[3]{a + b}", MathPretty.toFormula("∛(a+b)"))
    }

    @Test fun zeileLinksVomGleich() {
        val all = listOf(below, seven, plusH, plusV, one, far, eq1, eq2)
        val eq = RectF(146f, 107f, 158f, 113f)
        val got = MathAssist.lineBefore(all, eq).toSet()
        assertEquals(setOf(seven, plusH, plusV, one, eq1, eq2), got)
    }
}
