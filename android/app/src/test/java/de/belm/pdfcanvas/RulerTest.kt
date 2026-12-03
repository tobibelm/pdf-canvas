package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Test

/** Lineal: Stift auf dem Lineal oder knapp daneben rastet an der nächsten Kante ein. */
class RulerTest {
    private val r = Ruler().apply { kind = Ruler.Kind.RULER; cx = 500f; cy = 500f }

    @Test fun aufDemLinealNaechsteKante() {
        // 32 mm breit, Kanten bei y = 500 ± 16 mm; 3 mm innerhalb der unteren Kante
        assertEquals(1, r.snapEdge(500f, 500f + 13 * MM, 1f))
        assertEquals(0, r.snapEdge(500f, 500f - 13 * MM, 1f))
    }

    @Test fun ausserhalbNurInReichweite() {
        assertEquals(1, r.snapEdge(500f, 500f + 18 * MM, 3 * MM))
        assertEquals(-1, r.snapEdge(500f, 500f + 30 * MM, 3 * MM))
    }
}
