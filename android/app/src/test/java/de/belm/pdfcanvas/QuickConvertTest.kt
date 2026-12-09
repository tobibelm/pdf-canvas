package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Umrechnen wie Raycast: Einheiten, Währungen, Prozent, deutsche und englische Schreibweisen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuickConvertTest {
    private fun done(s: String, rates: Map<String, Double>? = null) = (QuickConvert.answer(s, rates) as QuickConvert.Answer.Done).text

    @Test fun einheiten() {
        assertEquals("5 km = 3,10686 Meile", done("5 km in mi"))
        assertEquals("100 °F = 37,7778 °C", done("100 °F in °C"))
        assertEquals("3 h = 180 min", done("3 stunden nach minuten"))
        assertEquals("1.000.000 mm² = 1 m²", done("1000000 mm2 to m2"))
        assertEquals("12,5 kg = 12.500 g", done("12,5 kilo in gramm"))
    }

    @Test fun waehrungMitKursen() {
        val r = mapOf("USD" to 1.10, "GBP" to 0.85)
        assertEquals("12,00 USD = 10,91 EUR", done("12 $ in €", r))
        assertEquals("12,00 USD = 10,91 EUR", done("$12 to euro", r))
        assertEquals("100,00 EUR = 85,00 GBP", done("100 euro in pfund", r))
        // ohne Kurse: erst laden
        assertTrue(QuickConvert.answer("12 dollar to euro", null) is QuickConvert.Answer.NeedRates)
    }

    @Test fun prozentUndZahlen() {
        assertEquals("20 % von 80 = 16", done("20 % von 80"))
        assertEquals(1500.0, QuickConvert.num("1.500")!!, 0.0)
        assertEquals(1.5, QuickConvert.num("1.5")!!, 0.0)
        assertEquals(1234.5, QuickConvert.num("1.234,5")!!, 0.0)
        assertEquals(1234.5, QuickConvert.num("1,234.5")!!, 0.0)
    }

    @Test fun normaleRechnungBleibtFuerDenRechner() {
        assertNull(QuickConvert.answer("2+3*4", null))
        assertNull(QuickConvert.answer("sin(30)", null))
    }

    @Test fun ezbXmlLesen() {
        val xml = "<Cube time='2026-12-07'><Cube currency='USD' rate='1.0812'/><Cube currency='JPY' rate='162.5'/></Cube>"
        assertEquals(mapOf("USD" to 1.0812, "JPY" to 162.5), Fx.parse(xml))
        // Ersatzquelle (frankfurter.dev, gleiche EZB-Kurse als JSON)
        assertEquals(mapOf("USD" to 1.0846, "GBP" to 0.8349), Fx.parseJson("{\"amount\":1.0,\"base\":\"EUR\",\"date\":\"2026-12-08\",\"rates\":{\"USD\":1.0846,\"GBP\":0.8349}}"))
    }

    @Test fun vorschlaege() {
        // Kürzel zuerst, Namen und Währungen auch
        assertEquals("km", QuickConvert.suggest("km").first())
        assertTrue("km/h" in QuickConvert.suggest("km"))
        assertTrue("Meile" in QuickConvert.suggest("mei"))
        assertTrue("EUR" in QuickConvert.suggest("eu"))
        assertTrue("USD" in QuickConvert.suggest("dol"))
        // Zahlen schlagen nichts vor
        assertTrue(QuickConvert.suggest("12").isEmpty())
    }
}
