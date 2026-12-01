package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

/** Fehlerbehebungen am Rechner (je ein Test pro Fund): jeder schlug vor der Korrektur fehl. */
class CalcFixesTest {
    private fun ev(s: String, c: EtCalc = EtCalc()) = c.eval(s).second
    private fun near(want: Double, got: Double, rel: Double = 1e-10) = assertEquals(want, got, rel * maxOf(1.0, abs(want)))
    private fun fails(s: String, c: EtCalc = EtCalc(), msg: String? = null) {
        try { ev(s, c); fail("$s sollte einen Fehler geben") } catch (e: CalcError) { if (msg != null) assertTrue(e.message, e.message!!.contains(msg)) }
    }

    // 3: Vorschau darf Ans und Variablen nicht verändern
    @Test fun peekLaesstAnsUndVariablenUnberuehrt() {
        val c = EtCalc()
        ev("5", c)
        assertEquals(6.0, c.peek("2*3")!!.re, 0.0)
        assertEquals(1.0, c.peek("a = 1")!!.re, 0.0)
        assertEquals(5.0, c.ans!!.re, 0.0)
        assertFalse(c.vars.containsKey("a"))
    }

    // 4: Variable/Konstante vor „(“ ist Mal
    @Test fun variableVorKlammerIstMal() {
        val c = EtCalc()
        ev("R1 = 10", c); ev("R2 = 4", c); ev("U = 2", c)
        near(50.0, ev("R1(2+3)", c).re)
        near(28.0, ev("U (R1+R2)", c).re)
        near(2 * PI, ev("π(2)", c).re); near(2 * PI, ev("pi(2)", c).re)
        near(3 * Math.E, ev("e(3)", c).re)
        assertEquals(2.0, ev("j(2)", c).im, 0.0)
        ev("7", c); near(14.0, ev("ans(2)", c).re)
        near(0.5, ev("sin(30)", c).re)                 // echte Funktionen bleiben Funktionen
        fails("foo(2)", c, "gibt es nicht")
    }

    // 5: Griechische Namen als Zuweisung
    @Test fun griechischeVariablen() {
        val c = EtCalc()
        near(100 * PI, ev("ω = 2π50", c).re)
        near(100 * PI, ev("ω", c).re)
        near(30.0, ev("φ = 30", c).re)
        ev("R = 2", c); ev("C = 3", c)
        near(6.0, ev("τ = R*C", c).re)
    }

    // 6: „Mit Werten rechnen“ / Einheiten-Rechnung: implizites Mal bindet stärker als „/“ (wie im Rechner)
    @Test fun einheitenImplizitStaerkerAlsGeteilt() {
        near(1 / (2 * PI * 50), Units.value("1/2π 50Hz")!!.v)
        val eq = Units.parseEq("f = 1/2πRC")!!
        val known = mapOf("R" to Units.value("1kΩ")!!, "C" to Units.value("1µF")!!)
        near(1 / (2 * PI * 1e3 * 1e-6), Units.solve(eq, known, "f")!!.q.v)
    }

    // 7: Tasten x² dann x⁻¹ / x³ von links nach rechts, getippt bleibt rechtsassoziativ
    @Test fun nachgestellteHochtastenLinksNachRechts() {
        near(0.04, ev("5^(2)^(−1)").re)
        near(15625.0, ev("5^(2)^(3)").re)
        near(64.0, ev("2^(3)^(2)").re)
        near(512.0, ev("2^3^2").re)
        near(-4.0, ev("-2^2").re)
    }

    // 8: Runden wie am Casio (.5 weg von Null), keine negative Null
    @Test fun rundenWieCasio() {
        near(3.0, ev("round(2,5)").re); near(1.0, ev("round(0,5)").re); near(-3.0, ev("round(−2,5)").re)
        val m0 = CasioFmt.mode; val n0 = CasioFmt.n
        try {
            CasioFmt.mode = 2; CasioFmt.n = 0
            near(-3.0, CasioFmt.round(-2.5)); near(3.0, CasioFmt.round(2.5))
            CasioFmt.n = 4
            assertEquals("0,0000", CasioFmt.show(-0.00001))
            assertEquals("−0,0001", CasioFmt.show(-0.00006))
            CasioFmt.mode = 3; CasioFmt.n = 3
            near(-1.24, CasioFmt.round(-1.235), 1e-9)
        } finally { CasioFmt.mode = m0; CasioFmt.n = n0 }
    }

    // 9: reelle Wurzel einer negativen Basis nur bei Hochzahl p/q mit ungeradem q
    @Test fun reelleWurzelNegativerBasis() {
        near(-2.0, ev("(−8)^(1/3)").re); assertTrue(ev("(−8)^(1/3)").isReal)
        near(4.0, ev("(−8)^(2/3)").re); assertTrue(ev("(−8)^(2/3)").isReal)
        near(-2.0, ev("(−32)^(1/5)").re)
        // gerader Nenner und komplexe Operanden bleiben komplex
        val z = ev("(−4)^0,5"); assertEquals(0.0, z.re, 1e-9); assertEquals(2.0, z.im, 1e-9)
        val w = ev("(−8+j)^(1/3)"); assertFalse(w.isReal)
        assertFalse(ev("(−8)^(1/3+j)").isReal)
    }

    // 10: kein Rechenrauschen bei Potenzen, re/im/arg und ∠
    @Test fun keinRauschenBeiKomplexenPotenzen() {
        assertEquals(0.0, ev("im(j^2)").re, 0.0)
        assertEquals(0.0, ev("re((1+j)^2)").re, 0.0)
        assertEquals(0.0, ev("re(√(−4))").re, 0.0)
        assertEquals(0.0, ev("re(230∠90)").re, 0.0)
        near(180.0, ev("arg(−4)").re)
        fails("1/((1+j)^2-2j)", msg = "Division durch 0")
        val z = ev("(1+j)^(−2)"); assertEquals(-0.5, z.im, 1e-15); assertEquals(0.0, z.re, 0.0)
    }

    // 11: Überlauf / nicht definiert ist ein Fehler und verschmutzt Ans nicht
    @Test fun ueberlaufIstMathError() {
        for (e in listOf("exp(1000)", "10^400", "asin(2)", "0^(−1)", "acosh(0)", "1e300*1e300")) fails(e)
        fails("0^(−1)", msg = "Division durch 0")
        val c = EtCalc()
        ev("5", c)
        fails("asin(2)", c, "Math ERROR")
        assertEquals(5.0, c.ans!!.re, 0.0)
        fails("x = asin(2)", c)
        assertFalse(c.vars.containsKey("x"))
    }

    // 12: relative Schranke für „reell“
    @Test fun reellRelativ() {
        assertFalse(Cx(0.0, 5e-13).isReal)
        assertFalse(ev("j*0,5p").isReal)
        assertTrue(Cx(1.0, 1e-13).isReal)
        assertTrue(Cx(0.0, 0.0).isReal)
        assertTrue(Cx(5.0).isReal)
    }

    // 15: winzige Werte sind kein Bruch „0/1“
    @Test fun bruchRelativ() {
        assertNull(EtCalc.fraction(2e-15))
        assertNull(EtCalc.fraction(-3e-13))
        assertEquals("1/2", EtCalc.fraction(0.5))
        assertEquals("3/8", EtCalc.fraction(3.0 / 8))
    }

    // 16: sind/cosd/tand wie sin/cos/tan
    @Test fun gradFunktionenGerundet() {
        assertEquals(0.0, ev("sind(180)").re, 0.0)
        assertEquals(0.0, ev("cosd(90)").re, 0.0)
        near(1.0, ev("tand(45)").re)
        fails("tand(90)", msg = "tan")
        val rad = EtCalc().apply { angleDeg = false }
        assertEquals(0.0, ev("sind(180)", rad).re, 0.0)
    }

    // 17: Grad-Minuten-Sekunden ohne „60,00“
    @Test fun dmsRundetZuerst() {
        assertEquals("2°0'0,00\"", EtCalc.dms(1.99999999))
        assertEquals("0°30'0,00\"", EtCalc.dms(0.5))
        assertEquals("81°24'29,69\"", EtCalc.dms(81.0 + 24 / 60.0 + 29.69 / 3600))
        assertEquals("−1°30'0,00\"", EtCalc.dms(-1.5))
    }

    // 18: ein Leerzeichen zwischen Zahl und Einheit
    @Test fun einheitMitLeerzeichen() {
        near(5.0, ev("5 V").re); near(4700.0, ev("4,7 k").re); near(4700.0, ev("4,7 kΩ").re)
        near(0.002, ev("2 mA").re); near(1000.0, ev("1 kHz").re)
        val c = EtCalc()
        ev("R = 2", c)
        near(10.0, ev("5 R", c).re)       // Variable: weiter implizites Mal
        near(2 * EtCalc.constant("Gconst")!!.value, ev("2 G").re)   // Konstante geht vor Präfix
        near(5.0, ev("2 + 3 V").re)
    }

    // 19: absurde Verschachtelung ist ein Rechenfehler, kein StackOverflowError
    @Test fun tiefeVerschachtelung() {
        fails("(".repeat(5000) + "1" + ")".repeat(5000), msg = "verschachtelt")
        fails("-".repeat(100000) + "1", msg = "verschachtelt")
        fails("√".repeat(5000) + "1", msg = "verschachtelt")
        assertNull(EtCalc().peek("(".repeat(5000) + "1" + ")".repeat(5000)))
        near(1.0, ev("(".repeat(100) + "1" + ")".repeat(100)).re)
    }
}
