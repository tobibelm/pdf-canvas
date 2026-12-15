package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rechner: getippte Formeln mit Konstanten, Hochzahlen, Funktionen und Anzeige wie am Taschenrechner. */
class CalcTest {
    private fun v(s: String, c: EtCalc = EtCalc()) = c.eval(s).second.re
    private fun near(exp: Double, act: Double) = assertEquals(exp, act, kotlin.math.abs(exp) * 1e-9 + 1e-15)

    @Test fun constantsByNameAndGreek() {
        near(8.8541878128e-12, v("eps0"))
        near(8.8541878128e-12, v("ε₀"))
        near(8.8541878128e-12, v("ε0"))
        near(1.25663706212e-6, v("µ0"))
        near(2 * 8.8541878128e-12, v("2eps0"))
        near(299792458.0, v("c"))
    }

    @Test fun ownVariableBeatsConstant() {
        val c = EtCalc()
        c.eval("c = 5")
        near(5.0, v("c", c))
    }

    @Test fun powersOfTen() {
        near(1e-3, v("10⁻³"))
        near(2000.0, v("2×10^3"))
        near(2000.0, v("2 x 10^3"))
        near(4.7e-9, v("4,7·10^-9"))
        near(9.0, v("3²"))
    }

    @Test fun functionsAndFactorial() {
        near(120.0, v("5!"))
        near(3.0, v("∛27"))
        near(3.0, v("log2(8)"))
        near(kotlin.math.sinh(1.0), v("sinh(1)"))
    }

    @Test fun angleMode() {
        val c = EtCalc()
        near(0.5, v("sin(30)", c))
        c.angleDeg = false
        near(0.5, v("sin(pi/6)", c))
    }

    @Test fun etStillWorks() {
        near(2350.0, v("4,7k ‖ 4,7k"))
        near(1e-3, v("1e-3"))
    }

    @Test fun calculatorDisplay() {
        EtCalc.digits = 6
        assertEquals("1,23 × 10³⁵", EtCalc.fmt(1.23e35))
        assertEquals("1,6022 × 10⁻¹⁹", EtCalc.fmt(1.6022e-19))
        assertEquals("0,5", EtCalc.fmt(0.5))
    }

    @Test fun typoSuggestion() {
        val e = runCatching { EtCalc().eval("esp0") }.exceptionOrNull()
        assertTrue(e?.message.orEmpty(), e?.message?.contains("eps0") == true)
    }

    @Test fun prettyFormula() {
        assertEquals("\\frac{1}{2}", MathPretty.toFormula("1/2"))
        assertEquals("\\frac{a + b}{c}", MathPretty.toFormula("(a+b)/c"))
        assertEquals("\\sqrt{2}", MathPretty.toFormula("√(2)"))
        assertEquals("10^{−3}", MathPretty.toFormula("10⁻³"))
        assertEquals("2 \\cdot ε_0", MathPretty.toFormula("2*eps0"))
        // halbe Eingabe: kein Absturz
        assertTrue(MathPretty.toFormula("(1+").isNotEmpty())
    }

    @Test fun casioDisplay() {
        val m0 = CasioFmt.mode; val n0 = CasioFmt.n
        try {
            CasioFmt.mode = 0
            assertEquals("0,3333333333", CasioFmt.show(1.0 / 3))
            assertEquals("5 × 10⁻³", CasioFmt.show(0.005))
            CasioFmt.mode = 1
            assertEquals("0,005", CasioFmt.show(0.005))
            CasioFmt.mode = 2; CasioFmt.n = 2
            assertEquals("0,33", CasioFmt.show(1.0 / 3))
            assertEquals(0.33, CasioFmt.round(1.0 / 3), 1e-15)
            CasioFmt.mode = 3; CasioFmt.n = 3
            assertEquals("1,23 × 10³", CasioFmt.show(1234.0))
            assertEquals(1230.0, CasioFmt.round(1234.0), 1e-9)
            assertEquals("3,183098862 × 10³", CasioFmt.eng(3183.098862, 0))
            assertEquals("3 183,098862 × 10⁰", CasioFmt.eng(3183.098862, -1))
        } finally { CasioFmt.mode = m0; CasioFmt.n = n0 }
    }

    @Test fun wissenschaftUndPraefixRundenWeiter() {
        // 999 999,9: die Mantisse rundet auf 10 bzw. 1000 – muss eine Stufe weiterrutschen, nicht „10 × 10⁵“ / „1000 k“
        val s = EtCalc.sci(999999.9)
        assertTrue(s, s.startsWith("1"))
        assertTrue(s, s.endsWith("10⁶"))
        val e = EtCalc.eng(999999.9)
        assertTrue(e, e.endsWith(" M"))
    }
}
