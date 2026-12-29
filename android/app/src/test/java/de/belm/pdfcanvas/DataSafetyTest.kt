package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Nichts darf beim Bearbeiten, Verschieben, Entfernen oder Speichern still verloren gehen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataSafetyTest {
    @Test fun gefuellteFormBehaeltFuellungBeimVerschieben() {
        val fill = 0x59D32F2F
        val pts = floatArrayOf(10f, 10f, 1f, 50f, 10f, 1f, 50f, 40f, 1f, 10f, 40f, 1f, 10f, 10f, 1f)
        val s = Stroke(Tool.PEN, 0xFF000000.toInt(), pts, 5, Shape.RECT, fill)
        assertEquals(fill, s.translated(5f, 7f).fill)
        assertEquals(fill, s.translated(0f, 0f).smoothed().fill)
    }

    @Test fun sicherungenBleibenGestaffelt() {
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val h = 3600_000L; val day = 24 * h
        val now = 1000 * day + 12 * h
        // heute 10 Sicherungen (halbstündlich), dazu je eine an den 20 Tagen davor, und eine vor 100 Tagen
        val list = (0 until 10).map { now - it * h / 2 to 1000L } + (1..20).map { now - it * day to 1000L } + listOf(now - 100 * day to 1000L)
        val drop = Store.backupsToDrop(list, now, utc)
        val kept = list.map { it.first }.filter { it !in drop }
        // die neuesten 5 von heute bleiben, ein Stoß am selben Tag verdrängt die Vortage nicht
        assertEquals(true, (0 until 5).all { now - it * h / 2 in kept })
        assertEquals(true, (1..13).all { now - it * day in kept })
        // ab 2 Wochen nur noch eine je Woche, nach 8 Wochen keine
        assertEquals(true, (14..20).count { now - it * day in kept } in 1..2)
        assertEquals(false, now - 100 * day in kept)
        // zu groß: die ältesten fallen weg, die neuesten 3 aber nie
        val big = (0 until 6).map { now - it * day to (15L shl 20) }
        val keptBig = big.map { it.first }.filter { it !in Store.backupsToDrop(big, now, utc) }
        assertEquals(listOf(now, now - day), keptBig.take(2))
        assertEquals(3, keptBig.size)
        // bewusst ersetzte Fassungen: 30 Tage, und bei Platzmangel gehen die automatischen zuerst
        val asked = setOf(now - 9 * h / 2, now - 20 * day, now - 100 * day)
        assertEquals(setOf(now - 9 * h / 2, now - 20 * day), asked - Store.backupsToDrop(list, now, utc, asked))
        val own = big.last().first
        assertEquals(listOf(now, now - day, now - 2 * day, own).sorted(), big.map { it.first }.filter { it !in Store.backupsToDrop(big.map { (t, b) -> t to b * 2 / 3 }, now, utc, setOf(own)) }.sorted())
    }

    private fun docWithInk(): DocState {
        val d = DocState("a".repeat(64), 3)
        val pts = floatArrayOf(10f, 10f, 1f, 50f, 50f, 1f)
        d.page(1).strokes.add(Stroke(Tool.PEN, 0xFF000000.toInt(), pts, 2))
        return d
    }

    @Test fun seiteLoeschenMerktSichDieSicherung() {
        val d = docWithInk()
        assertEquals(false, d.droppedInk)
        d.removePage(0)   // leere Seite: nichts zu sichern
        assertEquals(false, d.droppedInk)
        d.removePage(0)   // Seite mit Notizen
        assertEquals(true, d.droppedInk)
        assertEquals(1, d.layout.size)
    }

    @Test fun antippenDerFlaecheWaehltGefuellteFormAus() {
        val pts = floatArrayOf(10f, 10f, 1f, 90f, 10f, 1f, 90f, 50f, 1f, 10f, 50f, 1f, 10f, 10f, 1f)
        val rect = Stroke(Tool.PEN, 0xFF000000.toInt(), pts, 5, Shape.RECT, 0x59D32F2F)
        org.junit.Assert.assertTrue(insideFilled(rect, 50f, 30f))        // mitten in der Fläche
        org.junit.Assert.assertFalse(insideFilled(rect, 120f, 30f))      // daneben
        org.junit.Assert.assertFalse(insideFilled(Stroke(Tool.PEN, 0xFF000000.toInt(), pts, 5, Shape.RECT, 0), 50f, 30f))   // ohne Füllung nur der Rand
        org.junit.Assert.assertTrue(insideFilled(Stroke(Tool.PEN, 0xFF000000.toInt(), pts, 5, Shape.RECT, 0), 50f, 30f, hollowToo = true))   // im Formen-Werkzeug auch innen
        val el = Stroke(Tool.PEN, 0xFF000000.toInt(), pts, 5, Shape.ELLIPSE, 0x59D32F2F)
        org.junit.Assert.assertTrue(insideFilled(el, 50f, 30f))
        org.junit.Assert.assertFalse(insideFilled(el, 12f, 12f))         // Ecke der Box liegt außerhalb der Ellipse
    }

    @Test fun verdeckenNachFarbe() {
        val v = DocumentView(org.robolectric.RuntimeEnvironment.getApplication(), null)
        val d = DocState("a".repeat(64), 1)
        val green = Highlight(floatArrayOf(0f, 0f, 10f, 10f), 0xFF00C853.toInt(), "x")
        val red = Highlight(floatArrayOf(0f, 20f, 10f, 30f), 0xFFE53935.toInt(), "y")
        d.page(0).highlights.add(green); d.page(0).highlights.add(red)
        v.doc = d
        assertEquals(2, v.markColors().size)
        v.hideMarks = true
        org.junit.Assert.assertTrue(v.hides(green) && v.hides(red))      // alle
        v.hideMarkColor = 0xFF00C853.toInt()
        org.junit.Assert.assertTrue(v.hides(green)); org.junit.Assert.assertFalse(v.hides(red))   // nur Grün
        v.hideMarks = false
        org.junit.Assert.assertFalse(v.hides(green))
    }
}
