package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Erkannte Handschrift → Rechnung bzw. Funktion zum Plotten ([InkRecog]). */
class RecognizeTest {
    private fun ev(s: String) = EtCalc().eval(InkRecog.calcExpr(s)!!).second.re

    @Test fun wortOderFormel() {
        // wackelnde Buchstaben mit „Hochzahl“ bleiben Text; Formeln und Funktionsnamen nicht
        assertTrue(InkRecog.wordy("Hallo das hier"))
        assertTrue(!InkRecog.wordy("5 7 ="))
        assertTrue(!InkRecog.wordy("sin(2)"))
        assertTrue(!InkRecog.wordy("1 + j 2 ="))
        assertEquals(2.0, ev("∛(8)"), 1e-12)
    }

    @Test fun rechnungen() {
        assertEquals(10.0, ev("5+5"), 1e-12)
        assertEquals(10.0, ev("5 + 5 ="), 1e-12)
        assertEquals(15.0, ev("5x3"), 1e-12)
        assertEquals(15.0, ev("5·3"), 1e-12)
        assertEquals(2.5, ev("5:2"), 1e-12)
        assertEquals(2.5, ev("5/2"), 1e-12)
        assertEquals(-1.0, ev("2-3"), 1e-12)
        assertEquals(0.3, ev("0,1+0,2"), 1e-12)
        assertEquals(8.0, ev("2^3"), 1e-12)
        // kein Rechenzeichen / keine Zahl: keine Rechnung
        assertNull(InkRecog.calcExpr("Hallo"))
        assertNull(InkRecog.calcExpr("42"))
        assertNull(InkRecog.calcExpr("x+y"))
        assertNull(InkRecog.calcExpr("x+1"))
        assertNull(InkRecog.calcExpr("2x+1"))
    }

    @Test fun matheSchreibweisen() {
        // Wurzel: Zeichen, „V“ als Verwechsler, Wort
        assertEquals(3.0, ev("√9"), 1e-12)
        assertEquals(4.0, ev("√9+1"), 1e-12)
        assertEquals(3.0, ev("V9"), 1e-12)
        assertEquals(5.0, ev("2+V9"), 1e-12)
        assertEquals(4.0, ev("sqrt(16)"), 1e-12)
        assertEquals(4.0, ev("Wurzel 16"), 1e-12)
        // Winkelfunktionen (Grad), groß/klein, mit und ohne Klammer
        assertEquals(0.5, ev("sin30"), 1e-12)
        assertEquals(0.5, ev("Sin(30)"), 1e-12)
        assertEquals(0.5, ev("cos 60"), 1e-12)
        assertEquals(1.5, ev("sin(30)+1"), 1e-12)
        assertEquals(30.0, ev("arcsin(0,5)"), 1e-9)
        // Logarithmen, Hochzahlen, π
        assertEquals(2.0, ev("log100"), 1e-12)
        assertEquals(0.0, ev("ln(1)"), 1e-12)
        assertEquals(4.0, ev("2²"), 1e-12)
        assertEquals(27.0, ev("3³"), 1e-12)
        assertEquals(10.0, ev("2²+6"), 1e-12)
        assertEquals(2 * Math.PI, ev("2π"), 1e-12)
        assertEquals(2 * Math.PI, ev("2pi"), 1e-12)
        // Verwechsler mitten in Zahlen
        assertEquals(110.0, ev("1O0+10"), 1e-12)
        assertEquals(12.0, ev("l1+1"), 1e-12)
        // reiner Text bleibt Text
        assertNull(InkRecog.calcExpr("Sinus"))
        assertNull(InkRecog.calcExpr("Kosten 30"))
    }

    @Test fun funktionen() {
        assertEquals("x+1", InkRecog.plotExpr("x+1"))
        assertEquals("2x+1", InkRecog.plotExpr("y = 2x+1"))
        assertEquals("x^2", InkRecog.plotExpr("f(x)=x^2"))
        assertNull(InkRecog.plotExpr("5+5"))
        assertNull(InkRecog.plotExpr("x=3"))
        assertEquals("sin(x)", InkRecog.plotExpr("y = sin x"))
        assertEquals("x^(2)+1", InkRecog.plotExpr("x²+1"))
        assertEquals("√(x)", InkRecog.plotExpr("f(x)=Vx"))
    }

    @Test fun malpunktUndKomma() {
        assertEquals(12.0, ev("3.4="), 1e-9)
        assertEquals(5.0, ev("2,5.2"), 1e-9)
        assertEquals(5.0, ev("2,5·2"), 1e-9)
        assertEquals(2.5, ev("5:2"), 1e-9)
    }

    @Test fun ziffernUnterWurzel() {
        assertEquals("9", InkRecog.pickLeaf(listOf("o", "9", "0")))
        assertEquals("0", InkRecog.pickLeaf(listOf("o", "0")))
        assertEquals("R", InkRecog.pickLeaf(listOf("R", "2")))
        assertEquals("ab", InkRecog.pickLeaf(listOf("ab", "12")))
    }
}
