package de.belm.pdfcanvas

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    private fun annot(sub: String, y: Float, more: COSDictionary.() -> Unit = {}) =
        PDAnnotation.createAnnotation(COSDictionary().apply { setName(COSName.SUBTYPE, sub); more() }).apply { rectangle = PDRectangle(72f, y, 200f, 12f) }
    private fun field(name: String, y: Float, value: COSDictionary.() -> Unit = {}) = annot("Widget", y) { setString(COSName.T, name); value() }

    /**
     * Was die App an der gespeicherten PDF nicht übernehmen könnte, nachdem [change] daran war. Im Skript stehen Links (Inhaltsverzeichnis) und, mit
     * [form], zwei Felder. [old]: gespeichert mit einer Fassung bis 0.46, die über beides nichts mitschrieb.
     */
    private fun kept(old: Boolean = false, form: Boolean = true, change: (MutableList<PDAnnotation>) -> Unit = {}): Int = PDDocument().use { d ->
        val page = PDPage(PDRectangle.A4); d.addPage(page)
        val list = mutableListOf(annot("Link", 700f), annot("Link", 680f) { setString(COSName.NM, "toc") }, annot("Popup", 600f), annot("Stamp", 500f))
        if (form) { list += field("Name", 300f); list += field("Haken", 280f) { setName(COSName.V, "Off") } }
        page.annotations = list
        val other = AnnotSync.prints(page).filter { !old || "Stamp" in it }
        val man = JSONObject(manifest()).apply { getJSONObject("pages").getJSONObject("0").put("other", JSONArray(other)); if (!old) put("form", AnnotSync.form(d)) }
        change(list); page.annotations = list
        val ch = AnnotSync.diff(d, DocState("a".repeat(64), 1).toJsonText(1), man.toString())!!
        assertTrue("kein Grund für neue Notizen", ch.pages.isEmpty()); ch.kept
    }

    /** Links im Skript hielt die App für fremde Kommentare, sobald ein anderes Gerät gespeichert hatte. */
    @Test fun linksAndFieldsOfTheScriptAreNothingNew() {
        assertEquals(0, kept()); assertEquals(0, kept(form = false)); assertEquals(0, kept(old = true))
        // eine ältere Fassung hat nicht mitgeschrieben, was in den Feldern stand: steht etwas drin, lieber fragen
        assertEquals(1, kept(old = true) { it[4].cosObject.setString(COSName.V, "2+2=") })
    }

    /**
     * Teilten sich zwei Seiten im Skript eine Liste, schrieb die App (bis 0.46) die Notizen beider auf beide: da hat niemand die Seiten umgebaut. Vertauscht
     * ein anderes Programm Seiten oder ersetzt eine durch eine Kopie, gilt das weiterhin als umgebaut.
     */
    @Test fun notesOnBothPagesAreNoRebuild() {
        val gold = 0xFFFFD54F.toInt()
        val notes = DocState("a".repeat(64), 2).apply { for (k in 0..1) page(k).highlights.add(Highlight(floatArrayOf(72f, 100f, 272f, 112f), gold, "Text", 0)) }.toJsonText(1)
        fun read(old: Boolean, vararg on: List<Int>) = PDDocument().use { d ->
            for (names in on) PDPage(PDRectangle.A4).let { p ->
                d.addPage(p)
                p.annotations = names.map { k -> annot("Highlight", 700f) { setString(COSName.NM, "pdfcanvas-$k-h0"); setItem(COSName.C, COSArray().apply { setFloatArray(floatArrayOf(1f, 213 / 255f, 79 / 255f)) }) } }
            }
            val pages = JSONObject().apply { for (k in 0..1) put("$k", JSONObject().put("own", JSONArray(listOf("pdfcanvas-$k-h0"))).put("other", JSONArray()).put("rot", 0)) }
            AnnotSync.diff(d, notes, JSONObject().put("v", 1).put("n", 2).put("pages", pages).apply { if (!old) put("form", AnnotSync.form(d)) }.toString())
        }
        for (ch in listOf(read(false, listOf(0), listOf(1)), read(true, listOf(0), listOf(1)), read(true, listOf(0, 1), listOf(0, 1)))) assertTrue(ch != null && ch.pages.isEmpty() && ch.kept == 0)
        assertNull("vertauscht", read(true, listOf(1), listOf(0))); assertNull("durch eine Kopie ersetzt", read(true, listOf(0), listOf(0)))
        assertNull("schreibt die App nicht mehr", read(false, listOf(0, 1), listOf(0, 1)))
    }

    @Test fun whatAnotherProgramAddedStillCounts() {
        assertEquals("Link", 1, kept { it += annot("Link", 400f) }); assertEquals("Stempel", 1, kept(old = true, form = false) { it += annot("Stamp", 400f) })
        // in einer Datei von früher könnte der Link auch aus dem Skript sein
        assertEquals(0, kept(old = true, form = false) { it += annot("Link", 400f) })
        fun fill(k: Int, value: COSDictionary.() -> Unit) = kept { it[k].cosObject.value() }
        assertEquals("ausgefüllt", 1, fill(4) { setString(COSName.V, "Anna") }); assertEquals("angekreuzt", 1, fill(5) { setName(COSName.V, "Ja") })
        assertEquals("leer bleibt leer", 0, fill(4) { setString(COSName.V, "") }); assertEquals(0, fill(5) { removeItem(COSName.V) })
        // die Anmerkung zum Kommentar zählt, das Fenster dazu nicht noch einmal
        assertEquals(1, kept { it += annot("Stamp", 400f); it += annot("Popup", 380f) })
    }
}
