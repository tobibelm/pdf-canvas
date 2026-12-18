package de.belm.pdfcanvas

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Rückweg aus anderen PDF-Programmen: was sich an den Anmerkungen geändert hat ([AnnotSync.diff]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotSyncTest {
    /** Leeres Manifest für ein Dokument mit einer Seite ohne eigene Anmerkungen. */
    private fun manifest() = JSONObject().put("v", 1).put("n", 1)
        .put("pages", JSONObject().put("0", JSONObject().put("own", JSONArray()).put("other", JSONArray()).put("rot", 0))).toString()

    @Test fun eigeneLinkAnmerkungVerhindertDenAbgleichNicht() {
        // Ein PDF-Link heißt pdfcanvas-link-… und steht nicht im Manifest. Er darf den Abgleich nicht abbrechen;
        // eine fremde Notiz daneben muss trotzdem erkannt werden.
        val notes = DocState("a".repeat(64), 1).toJsonText(1)
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.A4); d.addPage(page)
            val link = PDAnnotationLink().apply {
                annotationName = "pdfcanvas-link-0-1"
                rectangle = PDRectangle(50f, 50f, 100f, 20f)
            }
            val note = PDAnnotationText().apply {
                contents = "Vom anderen Programm"
                rectangle = PDRectangle(200f, 600f, 20f, 20f)
            }
            page.annotations = listOf(link, note)
            val ch = AnnotSync.diff(d, notes, manifest())
            assertNotNull("Abgleich darf wegen einer Link-Anmerkung nicht abbrechen", ch)
            assertEquals(listOf("Vom anderen Programm"), ch!!.pages[0]?.added?.texts?.map { it.text })
        }
    }

    @Test fun ohneAenderungBleibtNull() {
        // nur der eigene Link da, nichts Fremdes: nichts zu tun
        val notes = DocState("a".repeat(64), 1).toJsonText(1)
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.A4); d.addPage(page)
            page.annotations = listOf(PDAnnotationLink().apply {
                annotationName = "pdfcanvas-link-0-1"
                rectangle = PDRectangle(50f, 50f, 100f, 20f)
            })
            // nichts geändert = leere Änderungen (null hieße „passt nicht mehr sicher“)
            val ch = AnnotSync.diff(d, notes, manifest())!!
            assertTrue(ch.pages.isEmpty() && ch.kept == 0)
        }
    }
}
