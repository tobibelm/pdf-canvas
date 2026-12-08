package de.belm.pdfcanvas

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Schutzstellen aus der großen Fehlersuche: keine Endlosschleife, kein Absturz, kein still falsches Ergebnis. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BugRoundTest {
    @Test(timeout = 5000) fun graphMitRiesigenWertenHaengtNicht() {
        // 1e17 + x: Abstand benachbarter Zahlen dort 16 – der Rasterschritt 5 änderte nichts mehr (Endlosschleife)
        val spec = GraphSpec(listOf(GraphFn("1e17+x", GRAPH_COLORS[0])), -10.0, 10.0, 1e17 - 16, 1e17 + 16, BooleanArray(4), false)
        GraphRender.build(spec)
    }

    @Test fun zuLangeSeitenzahlIstUngueltig() {
        assertNull(PdfTools.parseRanges("12345678901", 10))
        assertNull(PdfTools.parseRanges("1-99999999999", 10))
    }

    @Test fun rundungsImaginaerteilZaehltAlsReell() {
        // Imaginärteil im Bereich 1e-16 aus Rundung: darf nicht als „komplex“ abgelehnt werden
        // exp(jπ) + 1 ist 0 bis auf ~1e-16 j
        val c = EtCalc().apply { angleDeg = false }
        val v = c.eval("sin(exp(j*pi)+1)").second
        assertTrue(kotlin.math.abs(v.re) < 1e-9)
    }

    @Test fun reelleFunktionMitKomplexemArgumentMeldetFehler() {
        val r = runCatching { EtCalc().eval("sin(1+2j)") }
        assertTrue(r.isFailure || r.getOrNull()?.first?.contains("ERROR") == true)
    }
}
