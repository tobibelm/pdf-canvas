package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Graph mit Rechner-Variablen, Achsenbeschriftung, Suche (NFKC) und Zahl → Text im Umrechner. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CalcFixesApiTest {
    // 1: ∞/NaN im Umrechner (W → dBm bei 0 Hz/0 W …) darf BigDecimal nicht erreichen
    @Test fun umrechnerNimmtKeineUnendlichkeit() {
        assertNull(CasioFmt.plain12(Double.POSITIVE_INFINITY))
        assertNull(CasioFmt.plain12(Double.NaN))
        assertNull(CasioFmt.plain12(10 * Math.log10(0.0 / 1e-3)))
        assertEquals("0,5", CasioFmt.plain12(0.5))
        assertEquals("1230000", CasioFmt.plain12(1.23e6))
    }

    // 14: Ans/Variablen als genaue Zahl speichern
    @Test fun zahlAlsText() {
        val z = Cx(1.0 / 3, -2e-5)
        assertEquals(z, EtCalc.ansFromText(EtCalc.ansToText(z)))
        assertNull(EtCalc.ansFromText("5 × 10⁻³"))
    }

    private fun curveStrokes(g: GraphRender.Geo, color: Int) = g.strokes.filter { it.color == color && it.n > 1 }

    // 20: gespeicherter Graph behält die Rechner-Variablen (Seite und PDF-Export bauen ohne den Rechner)
    @Test fun graphBehaeltVariablen() {
        val color = 0xFF123456.toInt()
        val fns = listOf(GraphFn("U0*sin(w*x)", color))
        val vars = GraphSpec.usedVars(fns.map { it.text }, mapOf("U0" to Cx(2.0), "w" to Cx(1.0), "R" to Cx(5.0)))
        assertEquals(setOf("U0", "w"), vars.keys)   // nur die benutzten
        val spec = GraphSpec(fns, -10.0, 10.0, -3.0, 3.0, BooleanArray(4), false, 300f, 200f, vars)
        assertTrue(curveStrokes(GraphRender.build(spec), color).isNotEmpty())
        // ohne Variablen verschwindet die Kurve (so war es)
        assertTrue(curveStrokes(GraphRender.build(GraphSpec(fns, -10.0, 10.0, -3.0, 3.0, BooleanArray(4), false)), color).isEmpty())
        // über JSON (so wird es gespeichert) und alte Dateien ohne „vars“
        val back = GraphSpec.of(spec.toJson())!!
        assertEquals(2.0, back.vars["U0"]!!.re, 0.0)
        assertTrue(curveStrokes(GraphRender.build(back), color).isNotEmpty())
        val old = GraphSpec.of("{\"f\":[{\"t\":\"x\",\"c\":\"#FF123456\"}],\"v\":[-1,1,-1,1]}")
        assertNotNull(old); assertTrue(old!!.vars.isEmpty())
    }

    // 21: kleine Achsen (ns, fF) bleiben beschriftet, flache Kurve bekommt einen sinnvollen Bereich
    @Test fun kleineAchsen() {
        assertEquals("0", GraphMath.short(1e-20, 1e-8))
        assertEquals("5 × 10⁻⁹", GraphMath.short(5e-9, 1e-8))
        assertEquals("0", GraphMath.short(1e-12))                // normale Achse: wie bisher
        assertEquals(1.0, GraphMath.flatPad(5.0, 5.0)!!, 0.0)
        assertEquals(5e-9, GraphMath.flatPad(5e-9, 5e-9)!!, 0.0)
        assertNull(GraphMath.flatPad(-5e-9, 5e-9))                 // das ist keine flache Kurve, nur eine kleine
    }

    // 22: Suche: µ/μ, Ω/Ω, Ligaturen, geschütztes Leerzeichen, getrennte Umlaute
    @Test fun sucheFaltetZeichen() {
        assertEquals(searchFold("µF"), searchFold("μF"))   // µ (Mikro-Zeichen) = μ (Griechisch)
        assertEquals(searchFold("Ω"), searchFold("Ω"))     // Ohm-Zeichen = Omega
        assertEquals("fiel", searchFold("ﬁel"))                 // Ligatur fi
        assertEquals("a b", searchFold("a b"))                  // geschütztes Leerzeichen
        assertEquals("ä", searchFold("ä"))                // ä aus a + Trema
        assertTrue(searchFold("Kapazität µF").lowercase().contains(searchFold("μf").lowercase()))
    }
}
