package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Lernen aus Korrekturen: erst mit genug Belegen, nicht nach einer einzelnen Änderung überall. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecogLearnTest {
    @Test fun einmalReichtNicht() {
        val m = RecogMemory()
        m.learn("Spannug ist hoch", "Spannung ist hoch")
        assertNull(m.improve(listOf("Spannug messen")).first)
        // zweimal (und nie anders) korrigiert: jetzt wird ersetzt
        m.learn("die Spannug", "die Spannung")
        assertEquals("Spannung messen", m.improve(listOf("Spannug messen")).first)
    }

    @Test fun meistensRichtigNichtErsetzen() {
        val m = RecogMemory()
        // „Bank“ zweimal zu „Band“ korrigiert, aber viermal richtig gewesen: bleibt
        repeat(2) { m.learn("Bank", "Band") }
        repeat(4) { m.learn("Bank", "Bank") }
        assertNull(m.improve(listOf("Bank")).first)
    }

    @Test fun zahlenStreng() {
        val m = RecogMemory()
        // einzelne Ziffer: zwei Korrekturen reichen nicht (sonst würde jede 1 zur 7)
        repeat(2) { m.learn("1 + 2", "7 + 2") }
        assertNull(m.improve(listOf("1 + 3")).first)
    }

    @Test fun mlVorschlagMitWortschatz() {
        val m = RecogMemory()
        // eigener Wortschatz: unter ML-Vorschlägen gewinnt der gewohnte, wenn er sonst knapp dahinter liegt
        repeat(6) { m.learn("Kondensator", "Kondensator") }
        assertEquals("Kondensator", m.improve(listOf("Kondensatar", "Kondensator")).first)
    }

    @Test fun ganzAndererTextIstKeineKorrektur() {
        val m = RecogMemory()
        repeat(3) { m.learn("Haus", "Fahrrad") }
        assertNull(m.improve(listOf("Haus")).first)
    }

    @Test fun speichernUndLaden() {
        val m = RecogMemory()
        repeat(2) { m.learn("Spannug", "Spannung") }
        val back = RecogMemory.fromJson(m.toJson())
        assertEquals("Spannung", back.improve(listOf("Spannug")).first)
    }
}
