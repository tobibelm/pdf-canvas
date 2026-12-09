package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Schnelleingabe: Rechnung, Umrechnung, Konstanten-Suche, Funktionen – alles aus einem Feld. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuickSearchTest {
    private fun hits(q: String, rates: Map<String, Double>? = null) = QuickSearch.search(q, EtCalc(), rates, "08.12.2026").hits

    @Test fun konstantenNachNameUndKuerzel() {
        assertEquals("c0", QuickSearch.constants("licht").first().name)
        assertEquals("c0", QuickSearch.constants("c").first().name)
        assertEquals("h", QuickSearch.constants("planck").first().name)
        assertEquals("eps0", QuickSearch.constants("ε0").first().name)
        assertTrue(QuickSearch.constants("reduzierte planck").all { it.name == "hbar" })
        // kurzes Wort sucht nicht in den Namen (sonst passte fast alles)
        assertTrue(QuickSearch.constants("xq").isEmpty())
    }

    @Test fun konstanteAlsTreffer() {
        val h = hits("Lichtgeschwindigkeit").first()
        assertEquals("c0", h.konst)
        assertTrue(h.page!!.startsWith("c0 = "))
    }

    @Test fun rechnung() {
        val h = hits("2*3+1").first()
        assertEquals("= 7", h.title)
        assertEquals("7", h.copy)
        // reine Zahl: kein Treffer „= 12“
        assertTrue(hits("12").isEmpty())
    }

    @Test fun umrechnungUndWaehrung() {
        assertEquals("3,10686 Meile", hits("5 km in mi").first().title)
        assertTrue(QuickSearch.search("12 $ in €", EtCalc(), null, null).needRates)
        val h = hits("12 $ in €", mapOf("USD" to 1.2)).first()
        assertEquals("10,00 EUR", h.title)
        assertTrue(h.sub.contains("EZB-Kurs vom 08.12.2026"))
    }

    @Test fun funktionVervollstaendigen() {
        assertTrue(hits("sin").any { it.complete == "sin(" })
        assertTrue(hits("wurzel").any { it.complete == "sqrt(" })
    }
}
