package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Übersetzen in der Schnelleingabe erkennen; Sprachnamen deutsch und englisch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranslateTest {
    @Test fun schnelleingabe() {
        assertEquals("Hand" to "en", Tr.parseQuick("Hand in Englisch"))
        assertEquals("Hand" to "en", Tr.parseQuick("Hand auf Englisch"))
        assertEquals("Guten Morgen" to "fr", Tr.parseQuick("übersetze Guten Morgen nach Französisch"))
        assertEquals("house" to "de", Tr.parseQuick("translate house to german"))
        assertEquals("Haus" to "es", Tr.parseQuick("Haus ins Spanische"))
        assertEquals("ciao" to "de", Tr.parseQuick("ciao in deutsch"))
        // Umrechnen und anderes bleibt unberührt
        assertNull(Tr.parseQuick("5 m in cm"))
        assertNull(Tr.parseQuick("12 $ in €"))
        assertNull(Tr.parseQuick("Hand"))
    }

    @Test fun sprachen() {
        assertEquals("it", Tr.langOf("Italienisch"))
        assertEquals("it", Tr.langOf("italian"))
        assertEquals("Deutsch", Tr.name("de"))
        assertTrue(Tr.ALL.take(5) == listOf("de", "en", "fr", "es", "it"))
        assertTrue(Tr.ALL.size > 40)
    }
}
