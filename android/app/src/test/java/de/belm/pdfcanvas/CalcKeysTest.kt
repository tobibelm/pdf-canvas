package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sqrt

/**
 * Rechner-Tasten: jede Eingabe so, wie das Tastenfeld sie einfügt (z. B. x² → "^(2)", ×10ˣ → "E", (−) → "−"),
 * gegen den richtigen Wert geprüft. Kein falsches Ergebnis darf durchgehen.
 */
class CalcKeysTest {
    private fun c(deg: Boolean = true) = EtCalc().apply { angleDeg = deg }

    /** wie CalcPanel.evaluate: offene Klammern schließen */
    private fun ev(calc: EtCalc, e: String): Cx {
        val open = e.count { it == '(' } - e.count { it == ')' }
        return calc.eval(e + ")".repeat(open.coerceAtLeast(0))).second
    }

    private fun r(e: String, want: Double, deg: Boolean = true, rel: Double = 1e-10) {
        val v = ev(c(deg), e)
        assertTrue("$e: komplex $v", v.isReal)
        val tol = rel * maxOf(1.0, kotlin.math.abs(want))
        assertEquals(e, want, v.re, tol)
    }

    private fun err(e: String, deg: Boolean = true) {
        try { val v = ev(c(deg), e); if (v.re.isFinite() && v.im.isFinite()) fail("$e sollte Fehler geben, gab $v") } catch (_: CalcError) {}
    }

    @Test fun grundrechenarten() {
        r("1+2", 3.0); r("7−10", -3.0); r("3×4÷2", 6.0); r("2+3×4", 14.0); r("(2+3)×4", 20.0)
        r("1/3+2", 7.0 / 3); r("−3+2", -1.0); r("−(−3)", 3.0); r("10÷4", 2.5); r("0,1+0,2", 0.3)
        r("2×(3+4", 14.0) // offene Klammer wird geschlossen
    }

    @Test fun implizitWieCasio() {
        r("1÷2π", 1 / (2 * PI)); r("1/2π", 1 / (2 * PI)); r("2π", 2 * PI); r("2(3+1)", 8.0)
        r("6÷2(1+2)", 1.0) // Casio: implizit zuerst
        r("6÷2×(1+2)", 9.0) // explizites × von links nach rechts
        r("2√(9)", 6.0); r("3sin(30)", 1.5)
    }

    @Test fun zehnerPotenz() {
        r("2E3", 2000.0); r("1÷2E3", 0.0005); r("4,7E−3", 0.0047); r("1,602E−19×2", 3.204e-19, rel = 1e-9)
        r("10^(3", 1000.0); r("2×10^(−3)", 0.002)
    }

    @Test fun hochzahlenUndWurzeln() {
        r("3^(2)", 9.0); r("2^(3)", 8.0); r("2^3^2", 512.0); r("2^(3)^(2)", 64.0); r("(2^(3))^(2)", 64.0) // getippt rechtsassoziativ, Tasten x³ dann x² von links nach rechts (wie am Casio)
        r("−2^(2)", -4.0); r("(−2)^(2)", 4.0); r("2^(−1)", 0.5); r("4^(1/2)", 2.0); r("27^(1/3)", 3.0)
        r("√(16)", 4.0); r("√(2)", sqrt(2.0)); r("∛(27)", 3.0); r("∛(−8)", -2.0)
        // ˣ√-Vorlage: (Index)ˣ√(Zahl)
        r("(3)ˣ√(8)", 2.0); r("(3)ˣ√(−8)", -2.0); r("(4)ˣ√(16)", 2.0); r("2(3)ˣ√(8)", 4.0); r("(2)ˣ√(9)+1", 4.0)
        err("(0)ˣ√(5)"); err("()ˣ√(8)")
        r("5!", 120.0); r("0!", 1.0); r("3!^(2)", 36.0)
        val z = ev(c(), "√(−4)"); assertEquals(0.0, z.re, 0.0); assertEquals(2.0, z.im, 1e-12)
    }

    @Test fun logarithmen() {
        r("log(1000)", 3.0); r("log(0,01)", -2.0); r("ln(e)", 1.0); r("log2(8)", 3.0); r("exp(1)", Math.E)
        r("10^(log(5))", 5.0); r("db(10)", 20.0); r("dbp(10)", 10.0)
        err("log(0)"); err("ln(0)")
        val z = ev(c(), "log(−10)"); assertEquals(1.0, z.re, 1e-12); assertEquals(PI / kotlin.math.ln(10.0), z.im, 1e-12)
    }

    @Test fun winkelGrad() {
        r("sin(30)", 0.5); r("sin(90)", 1.0); r("sin(180)", 0.0); r("cos(60)", 0.5); r("cos(90)", 0.0)
        r("tan(45)", 1.0); r("tan(180)", 0.0); r("asin(0,5)", 30.0); r("acos(0)", 90.0); r("atan(1)", 45.0)
        r("sin(−30)", -0.5); r("sin(30)^(2)+cos(30)^(2)", 1.0)
        err("tan(90)"); err("tan(270)"); err("asin(2)")
    }

    @Test fun winkelBogenmass() {
        r("sin(π)", 0.0, deg = false); r("cos(π)", -1.0, deg = false); r("sin(π/2)", 1.0, deg = false)
        r("asin(1)", PI / 2, deg = false); err("tan(π/2)", deg = false)
    }

    @Test fun etPraefixeUndParallel() {
        r("4,7k", 4700.0); r("100n", 1e-7); r("2,2µ", 2.2e-6); r("3m", 0.003); r("1M", 1e6); r("1G", 1e9); r("2p", 2e-12)
        r("1k‖1k", 500.0); r("2×3‖6", 3.0); r("1/(2π×50×10µ)", 1 / (2 * PI * 50 * 10e-6), rel = 1e-9)
    }

    @Test fun komplex() {
        val z = ev(c(), "3+4j"); assertEquals(3.0, z.re, 1e-12); assertEquals(4.0, z.im, 1e-12)
        r("abs(3+4j)", 5.0); r("arg(1+j)", 45.0); r("re(2−3j)", 2.0); r("im(2−3j)", -3.0)
        val p = ev(c(), "10∠90"); assertEquals(0.0, p.re, 1e-9); assertEquals(10.0, p.im, 1e-9)
        val q = ev(c(), "conj(1+2j)"); assertEquals(-2.0, q.im, 1e-12)
        r("j×j", -1.0)
    }

    @Test fun variablenUndAns() {
        val k = c()
        k.vars["A"] = Cx(5.0)
        assertEquals(10.0, ev(k, "2A").re, 1e-12) // A ist hier die Variable, nicht Ampere
        assertEquals(15.0, ev(k, "A×3").re, 1e-12)
        ev(k, "7")
        assertEquals(14.0, ev(k, "ans×2").re, 1e-12)
        assertEquals(15.0, ev(k, "ans+1").re, 1e-12)
        assertEquals(4700.0, ev(k, "R1 = 4,7k").re, 1e-9)
        assertEquals(9400.0, ev(k, "2R1").re, 1e-9)
    }

    @Test fun konstanten() {
        r("q", 1.602176634e-19, rel = 1e-12); r("eps0", 8.8541878128e-12, rel = 1e-12); r("c0", 299792458.0)
        r("2q", 2 * 1.602176634e-19, rel = 1e-12); r("π", PI); r("e", Math.E)
    }

    @Test fun anzeigeUndRnd() {
        val m0 = CasioFmt.mode; val n0 = CasioFmt.n
        try {
            CasioFmt.mode = 0
            assertEquals("0,5", CasioFmt.show(ev(c(), "sin(30)").re))
            assertEquals("0", CasioFmt.show(ev(c(), "sin(180)").re))
            assertEquals("0,3", CasioFmt.show(ev(c(), "0,1+0,2").re))
            assertEquals("1 × 10¹⁰", CasioFmt.show(1e10))
            assertEquals("123 456 789", CasioFmt.show(123456789.0))
            assertEquals("−2,5", CasioFmt.show(-2.5))
            CasioFmt.mode = 2; CasioFmt.n = 3
            assertEquals("3,142", CasioFmt.show(PI)); assertEquals(3.142, CasioFmt.round(PI), 1e-15)
            assertEquals("2,000", CasioFmt.show(2.0))
            CasioFmt.mode = 3; CasioFmt.n = 4
            assertEquals("3,142 × 10⁰", CasioFmt.show(PI))
            assertEquals("−1,235 × 10⁻⁵", CasioFmt.show(-1.23456e-5))
        } finally { CasioFmt.mode = m0; CasioFmt.n = n0 }
        assertEquals("1/3", EtCalc.fraction(1.0 / 3))
        assertEquals("7/3 = 2 1/3", EtCalc.fraction(7.0 / 3))
    }

    @Test fun mathAnzeige() {
        assertEquals("\\frac{1}{2π}", MathPretty.toFormula("1/2π").replace("\\pi", "π"))
        assertEquals("2 \\cdot 10^{3}", MathPretty.toFormula("2E3"))
        assertEquals("3^{2}", MathPretty.toFormula("3^(2)"))
    }
}
