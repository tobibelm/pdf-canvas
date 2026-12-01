package de.belm.pdfcanvas

import org.junit.Test

/** Alles, was man handschriftlich rechnen könnte: erkannter Text → Rechnung → Ergebnis. */
class RecognizeTable {
    private val T = listOf(
        // Grundrechenarten, Zeichenvarianten, Gleichheitszeichen
        "2+2=" to 4.0, "2 + 2 =" to 4.0, "7−3" to 4.0, "7–3" to 4.0, "7-3=" to 4.0, "6×7" to 42.0, "6x7" to 42.0, "6X7" to 42.0, "6*7" to 42.0,
        "6·7" to 42.0, "42÷6" to 7.0, "42:6" to 7.0, "42/6" to 7.0, "1+2·3" to 7.0, "(1+2)·3" to 9.0, "10-2-3" to 5.0,
        "2+3x4" to 14.0, "100:4:5" to 5.0, "8:2·7:8" to 3.5, "((8:2)·7):8" to 3.5, "((8:2)×7):8=" to 3.5, "8÷2×4" to 16.0,
        // Dezimalzahlen (Komma), Tausender
        "1,5+2,5" to 4.0, "0,1+0,2" to 0.3, "3,14·2" to 6.28, "4,8·7,2:8,8" to 3.9272727272727272, "4,8×7,2:8,8×(2,4²)" to 22.62109090909091,
        "1 000+1" to 1001.0, "1000+1" to 1001.0,
        // Klammern, implizites Mal
        "2(3+4)" to 14.0, "(1+2)(3+4)" to 21.0, "2π" to 6.283185307179586, "2·π" to 6.283185307179586, "π·2²" to 12.566370614359172,
        // Potenzen
        "2^3" to 8.0, "2³" to 8.0, "2²+3²" to 13.0, "2^10" to 1024.0, "10^3" to 1000.0, "10³" to 1000.0, "10^-2" to 0.01, "10⁻²" to 0.01, "2^(1+2)" to 8.0, "(1+1)^3" to 8.0, "3²" to 9.0,
        "1,5·10^3" to 1500.0, "1,5·10³" to 1500.0, "2,5E3" to 2500.0, "4·10⁻³" to 0.004, "5^2" to 25.0, "(−2)²" to 4.0, "−2²" to -4.0,
        // Wurzeln
        "√9" to 3.0, "√(9+16)" to 5.0, "√16+1" to 5.0, "2√9" to 6.0, "√2·√2" to 2.0, "√9·2" to 6.0, "∛8" to 2.0, "∛(27)" to 3.0, "√(3²+4²)" to 5.0, "sqrt(16)" to 4.0, "(8)^(1/3)" to 2.0, "√0,25" to 0.5,
        // Brüche in Textform
        "1/2+1/3" to 0.8333333333333333, "(1+2)/(3+4)" to 0.42857142857142855, "3/4" to 0.75, "1/2·4" to 2.0, "(7+8−4)/(8+2×7)" to 0.5, "(7+8−4)/(8+2·7)" to 0.5, "4/8+1−8:7" to 0.35714285714285715,
        // Winkelfunktionen (Grad) & Co.
        "sin(30)" to 0.5, "sin30" to 0.5, "cos 60" to 0.5, "cos(60)" to 0.5, "tan(45)" to 1.0, "sin(2)" to 0.03489949670250097, "sin(30)+cos(60)" to 1.0, "2sin(30)" to 1.0, "2·sin(30)" to 1.0,
        "arcsin(0,5)" to 30.0, "asin(1)" to 90.0,
        // Logarithmen, e, Fakultät, Betrag
        "log(100)" to 2.0, "log100" to 2.0, "lg(1000)" to 3.0, "ln(1)" to 0.0, "ln(e)" to 1.0, "e^2" to 7.38905609893065, "e²" to 7.38905609893065, "ln 10" to 2.302585092994046, "5!" to 120.0, "|−3|" to 3.0, "abs(−3)" to 3.0,
        // Prozent
        "50·20%" to 10.0,
        // komplexe Zahlen
        "(1+j)(1−j)" to 2.0, "j²" to -1.0, "1+j²" to 0.0, "(2+j)/(1−j)" to 0.5,

        // Leerzeichen und Rauschen
        " 5 + 5 " to 10.0, "5+5 =" to 10.0, "5 · 5" to 25.0, "5 : 2" to 2.5,
        // Verwechsler der Erkennung
        "l+l" to 2.0, "1O+5" to 15.0, "2 x 3" to 6.0, "V9" to 3.0, "2+V9" to 5.0,
    )

    @Test fun table() {
        val bad = T.filter { (inp, exp) ->
            val calc = InkRecog.calcExpr(inp) ?: return@filter true
            runCatching { Math.abs(EtCalc().eval(calc).second.re - exp) > 1e-9 }.getOrDefault(true)
        }
        org.junit.Assert.assertEquals("falsch erkannt: " + bad.map { it.first }, 0, bad.size)
    }
    @Test fun nichtsDazuErfinden() {
        for (s in listOf("Hallo", "das hier ist ein Test", "wie ich schreibe", "x+1", "42")) org.junit.Assert.assertNull(s, InkRecog.calcExpr(s))
    }
}
