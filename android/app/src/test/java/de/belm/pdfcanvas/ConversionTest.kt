package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Test

/** Umrechner: Alltagsgrößen (Fläche, Volumen …) rechnen über die Basis richtig hin und zurück. */
class ConversionTest {
    private fun conv(cat: String, v: Double, from: String, to: String): Double {
        val u = CONVERSIONS.first { it.label == cat }.units
        val base = u.first { it.first == from }.second(v)
        return u.first { it.first == to }.third(base)
    }

    @Test fun flaeche() {
        assertEquals(1.0, conv("Fläche", 1e6, "mm²", "m²"), 1e-12)
        assertEquals(1e4, conv("Fläche", 1.0, "ha", "m²"), 1e-9)
    }

    @Test fun volumenUndRest() {
        assertEquals(1000.0, conv("Volumen", 1.0, "m³", "l"), 1e-9)
        assertEquals(1.0, conv("Volumen", 1.0, "cm³", "ml"), 1e-12)
        assertEquals(100.0, conv("Geschwindigkeit", 100.0 / 3.6, "m/s", "km/h"), 1e-9)
        assertEquals(1.0, conv("Druck", 1e5, "Pa", "bar"), 1e-12)
        assertEquals(1.0, conv("Länge", 25.4, "mm", "Zoll"), 1e-12)
    }
}
