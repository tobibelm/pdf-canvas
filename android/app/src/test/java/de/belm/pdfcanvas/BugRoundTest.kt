package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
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

    @Test fun uhrzeitSchieberLiestUhrzeit() {
        // „20:00“ sind 20 Uhr = 40 halbe Stunden; vorher las der Schieber die „20“ als 20 Halbstunden (= 10:00)
        assertEquals(40f, halfHours("20:00")!!, 0.001f)
        assertEquals(15f, halfHours("07:30")!!, 0.001f)
        assertEquals(40f, halfHours("20")!!, 0.001f)
        assertNull(halfHours("aus"))
        assertNull(halfHours("20:75"))
    }

    @Test fun platzhalterWerdenNichtDoppeltErsetzt() {
        val args = Array<Any?>(11) { "a$it" }
        assertEquals("a0-a1-a10", L.t("{0}-{1}-{10}", *args))
        assertEquals("A x{1} B y", L.t("A {0} B {1}", "x{1}", "y"))
    }

    @Test fun teilRadiererBehaeltStrichart() {
        // gestrichelte Linie in der Mitte teil-radieren: beide Stücke bleiben gestrichelt
        val s = Stroke(Tool.PEN, 0xFF000000.toInt(), Shape.LINE, 0, dash = true)
        Shapes.build(s, Shape.LINE, 0f, 50f, 200f, 50f, 2f)
        val parts = Geometry.eraseSegment(s, 100f, 50f, 10f)
        assertTrue(parts != null && parts.isNotEmpty())
        assertTrue(parts!!.all { it.dash })
    }

    @Test fun seiteDrehenLeerUndRueckwaerts() {
        // leere Seite: nur bei 90/270 tauschen (vorher wurde sie bei jedem Drehen getauscht)
        val b = PageRef(1, -1, 0, 200f, 300f)
        assertEquals(200f, b.rotated(0).w, 0.001f)
        assertEquals(300f, b.rotated(90).w, 0.001f)
        assertEquals(200f, b.rotated(180).w, 0.001f)
        // negative Drehung: 270° statt -90° (sonst falsche Vorschaugröße)
        assertEquals(270, PageRef(1, 0, 0).rotated(-90).rot)
        assertEquals(270, PageRef(1, 0, 180).rotated(90).rot)
    }
}
