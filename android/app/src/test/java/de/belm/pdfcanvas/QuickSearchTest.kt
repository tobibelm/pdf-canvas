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

    @Test fun graphErkennen() {
        val c = EtCalc()
        assertEquals("sin(x)", QuickSearch.graphFn("plot sin(x)", c))
        assertEquals("x^2", QuickSearch.graphFn("f(x) = x^2", c))
        assertEquals("2x+1", QuickSearch.graphFn("2x+1", c))
        // „plot …“ steht vorn, auch wenn es mehr Treffer gibt
        assertEquals("x^2", hits("plot x^2").first().graph)
        // keine Funktion: Text, Rechnung ohne x, Unsinn
        assertEquals(null, QuickSearch.graphFn("Hand in Englisch", c))
        assertEquals(null, QuickSearch.graphFn("3+4", c))
        assertEquals(null, QuickSearch.graphFn("max marks", c))
        // Befehl „Graph“ gewählt: jeder gültige Ausdruck
        assertEquals("5", QuickSearch.graphFn("5", c, force = true))
    }

    @Test fun einheitErgaenzen() {
        val fills = hits("5 km in mei").mapNotNull { it.fill }
        assertTrue(fills.toString(), fills.any { it.startsWith("5 km in ") && it != "5 km in mei" })
        // fertige Einheit: kein Vorschlag
        assertTrue(hits("5 km in mi").none { it.fill != null })
        // Text ohne Zahl: keine Einheiten
        assertTrue(hits("Hand").none { it.fill != null })
    }

    @Test fun inhaltsGruppen() {
        val r = groupRects(listOf(android.graphics.RectF(0f, 0f, 50f, 20f), android.graphics.RectF(60f, 0f, 90f, 20f),
            android.graphics.RectF(2000f, 2000f, 2050f, 2020f)), 200f)
        assertEquals(2, r.size)
        assertEquals(90f, r[0].right)
        assertEquals(2000f, r[1].left)
    }
}
