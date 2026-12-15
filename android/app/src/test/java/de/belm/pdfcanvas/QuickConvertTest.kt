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

    @Test fun schreibweisen() {
        // Fläche: qm, m2, m^2, sq m, square meter, quadratmeter …
        for (s in listOf("qm", "m2", "m^2", "M²", "sq m", "sq. m", "sqm", "square meter", "square metres", "quadratmeter", "Quadrat-Meter", "meter squared"))
            assertEquals(s, "m²", QuickConvert.unitName(s))
        // Volumen: cbm, m3, cubic meter, kubikmeter, ccm …
        for (s in listOf("cbm", "m3", "m^3", "cubic meter", "cubic metres", "kubikmeter", "Kubikmetern", "cu m"))
            assertEquals(s, "m³", QuickConvert.unitName(s))
        assertEquals("cm³", QuickConvert.unitName("ccm"))
        assertEquals("km²", QuickConvert.unitName("qkm"))
        assertEquals("km/h", QuickConvert.unitName("Kilometer pro Stunde"))
        assertEquals("km/h", QuickConvert.unitName("km / h"))
        assertEquals("mph", QuickConvert.unitName("miles per hour"))
        assertEquals("kg", QuickConvert.unitName("Kilos"))
        assertEquals("h", QuickConvert.unitName("Stunden"))
        assertEquals("Fuß", QuickConvert.unitName("feet"))
        assertEquals("°C", QuickConvert.unitName("Grad Celsius"))
        assertEquals("1.000 m² = 0,1 ha", done("1000 qm in ha"))
        assertEquals("1 m³ = 1.000 l", done("1 cubic meter to liters"))
        assertEquals("2 Woche = 14 d", done("2 wochen in tagen"))
        assertEquals("1 gal = 3,78541 l", done("1 gallon in liter"))
    }

    @Test fun vorsaetze() {
        // jeder SI-Vorsatz, auch ausgeschrieben, auch hoch 2/3
        assertEquals("1 m = 10¹² pm", done("1m in pm"))
        assertEquals("1 m = 1.000.000.000 nm", done("1 m in nanometer"))
        assertEquals("1 Gm = 1.000.000 km", done("1 Gm in km"))
        assertEquals("1 MW = 1.000 kW", done("1 megawatt in kW"))
        assertEquals("1 ns = 0,001 µs", done("1 nanosekunde in µs"))
        assertEquals("1 m² = 1.000.000 mm²", done("1 m2 in mm^2"))
        assertEquals("1 TB = 1.000 GB", done("1 TB in GB"))
        assertEquals("1 GiB = 1.024 MiB", done("1 GiB in MiB"))
        assertEquals("1 sm = 1,852 km", done("1 seemeile in km"))
        // Klein/groß zählt: Mm (Megameter) ist nicht mm
        assertEquals("1 Mm = 1.000 km", done("1 Mm in km"))
        assertEquals("1 mm = 0,1 cm", done("1 mm in cm"))
    }

    @Test fun saetzeDeutschEnglisch() {
        assertEquals("5 km = 3,10686 Meile", done("rechne 5 km in meilen um"))
        assertEquals("5 km = 3,10686 Meile", done("Wie viele Meilen sind 5 km?"))
        assertEquals("5 km = 3,10686 Meile", done("convert 5 km to miles"))
        assertEquals("5 km = 3,10686 Meile", done("how many miles is 5 km"))
        assertEquals("2 h = 120 min", done("was sind 2 Stunden in Minuten"))
        assertEquals("1 kg = 2,20462 lb", done("1 kilo in pounds"))
        // keine Umrechnung (z. B. Übersetzen in der Schnelleingabe): null
        assertNull(QuickConvert.answer("Hand in Englisch", null))
    }

    @Test fun betragAlsRechnung() {
        // „:“ heißt geteilt, auch im Betrag
        assertEquals("2,5 m = 250 cm", done("10:4 m in cm"))
        assertEquals("6 km = 6.000 m", done("2*3 km in m"))
        assertEquals(2.5, EtCalc().peek("10:4")!!.re, 1e-12)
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

    @Test fun einheitenPassenNicht() {
        // statt „nichts gefunden“ steht da, warum es nicht geht
        val a = QuickConvert.answer("5 km in kg", null)
        assertTrue(a is QuickConvert.Answer.Fail)
        assertEquals("Länge und Masse lassen sich nicht umrechnen", (a as QuickConvert.Answer.Fail).msg)
        val b = QuickConvert.answer("12 \u20AC in km", null)
        assertTrue(b is QuickConvert.Answer.Fail)
        assertEquals("Währung und Länge lassen sich nicht umrechnen", (b as QuickConvert.Answer.Fail).msg)
        // unbekannte Einheit bleibt „keine Umrechnung“ (der Rechner darf es normal probieren)
        assertNull(QuickConvert.answer("5 km in quatsch", null))
    }

    @Test fun zehnerpotenzenWerdenNormalisiert() {
        assertEquals("1,2345 \u00D7 10\u207B\u2079", QuickConvert.fmt(1.2345e-9))
        // 9,999999e-9: das Runden auf sechs Stellen darf nicht „10 \u00D7 10\u207B\u2079“ ergeben
        assertEquals("10\u207B\u2078", QuickConvert.fmt(9.999999e-9))
        assertEquals("1 km = 10\u00B9\u00B2 nm", done("1 km in nanometer"))
        assertEquals(1e-8, QuickConvert.num("0,00000001")!!, 0.0)
    }

    @Test fun eingabeTextFuerDenUmrechner() {
        // letztes Rechner-Ergebnis: Zehnerpotenzen wurden vorher weggeworfen (im Feld stand wieder „1“)
        assertEquals("1,2345e-9", QuickConvert.plainText(1.2345e-9))
        assertEquals("4700", QuickConvert.plainText(4700.0))
        assertEquals("1,5", QuickConvert.plainText(1.5))
    }
}
