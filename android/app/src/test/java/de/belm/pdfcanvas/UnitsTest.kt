package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rechnen mit Einheiten und Formeln ([Units]). */
class UnitsTest {
    @Test fun ohmschesGesetz() {
        assertEquals("10 V", Units.evalText("5 kΩ · 2 mA"))
        assertEquals("23 A", Units.evalText("230V / 10Ω"))
        assertEquals("10 V", Units.evalText("5kQ*2mA ="))
        assertEquals("2,35 kΩ", Units.evalText("4,7kΩ ‖ 4,7kΩ"))
        assertEquals("2,35 kΩ", Units.evalText("4,7kΩ || 4,7kΩ"))
    }

    @Test fun leistungUndEnergie() {
        assertEquals("1,058 kW", Units.evalText("230V·4,6A"))
        assertEquals("529 W", Units.evalText("(230V)^2/100Ω"))
        assertEquals("529 W", Units.evalText("(230V)²/100Ω"))
        assertEquals("3,6 MJ", Units.evalText("1kWh"))
    }

    @Test fun blindwiderstand() {
        // Xc = 1/(2π f C)
        assertEquals("318,31 Ω", Units.evalText("1/(2π·50Hz·10µF)"))
        assertEquals("1 ms", Units.evalText("1/1kHz"))
        assertEquals("1 kΩ", Units.evalText("1/(1mS)"))
    }

    @Test fun ohneEinheitenIstKeinFall() {
        assertNull(Units.evalText("5+5"))
        assertNull(Units.evalText("Hallo"))
        // Einheiten passen nicht: kein Ergebnis
        assertNull(Units.evalText("5V+2A"))
        assertEquals("7 V", Units.evalText("5V+2000mV"))
    }

    @Test fun werteEingabe() {
        assertEquals(4700.0, Units.value("4,7k")!!.v, 1e-9)
        assertEquals(4700.0, Units.value("4,7 kΩ")!!.v, 1e-9)
        assertEquals(2e-3, Units.value("2 mA")!!.v, 1e-12)
        assertNull(Units.value("abc"))
    }

    private fun solve(f: String, vals: Map<String, String>, gesucht: String): String? {
        val eq = Units.parseEq(f)!!
        val known = vals.mapValues { Units.value(it.value)!! }
        return Units.solve(eq, known, gesucht)?.let { Units.show(it.q) }
    }

    @Test fun formelnAufloesen() {
        assertEquals(listOf("U", "R", "I"), Units.parseEq("U = R·I")!!.vars)
        assertEquals("10 V", solve("U=R·I", mapOf("R" to "5kΩ", "I" to "2mA"), "U"))
        assertEquals("5 kΩ", solve("U=R·I", mapOf("U" to "10V", "I" to "2mA"), "R"))
        assertEquals("2 mA", solve("U=R·I", mapOf("U" to "10V", "R" to "5kΩ"), "I"))
        // Leistung, Spannung quadratisch
        assertEquals("529 W", solve("P=U²/R", mapOf("U" to "230V", "R" to "100Ω"), "P"))
        assertEquals("230 V", solve("P=U²/R", mapOf("P" to "529W", "R" to "100Ω"), "U"))
        // Parallelschaltung
        assertEquals("2,35 kΩ", solve("R_ges=R1‖R2", mapOf("R1" to "4,7kΩ", "R2" to "4,7kΩ"), "R_ges"))
        // Schwingkreis f = 1/(2π√(LC))
        assertEquals(true, solve("f=1/(2π√(L·C))", mapOf("L" to "10mH", "C" to "100nF"), "f")!!.startsWith("5,03"))
        // gesucht ist die Induktivität: Einheit H wird aus der Formel erkannt
        assertEquals(true, solve("f=1/(2π√(L·C))", mapOf("f" to "5,0329kHz", "C" to "100nF"), "L")!!.endsWith("mH"))
    }

    @Test fun keineGleichung() {
        assertNull(Units.parseEq("5+5"))
        assertNull(Units.parseEq("5V=5V"))
    }

    @Test fun schreibweisen() {
        assertEquals("10 V", Units.evalText("5kΩ x 2mA"))
        assertEquals("10 V", Units.evalText("5kΩ⋅2mA"))
        assertEquals("100 mm", Units.evalText("5cm+5cm"))
        // nur ein Wert, nichts zu rechnen
        assertNull(Units.evalText("4,7kΩ"))
        assertNull(Units.evalText("5 m ="))
        assertEquals(listOf("U", "R", "I"), Units.parseEq("U=R·I =")!!.vars)
    }

    @Test fun loesungIstNull() {
        // U = 0 V: die Vorzeichenprobe fand die Null nie (0 wurde nicht abgetastet) → fälschlich „geht nicht auf“
        assertEquals("0 A", solve("U=R\u00B7I", mapOf("U" to "0V", "R" to "5k\u03A9"), "I"))
        assertEquals("0 V", solve("P=U\u00B2/R", mapOf("P" to "0W", "R" to "100\u03A9"), "U"))
        // 0 ist hier auch eine L\u00F6sung, gesucht ist aber die echte (Wurfzeit \u2248 2,04 s)
        val t = solve("s=v\u00B7t+a\u00B7t\u00B2/2", mapOf("s" to "0m", "v" to "10m/s", "a" to "-9.81m/s\u00B2"), "t")
        assertTrue(t, t!!.startsWith("2"))
    }
}
