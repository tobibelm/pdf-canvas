package de.belm.pdfcanvas

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.robolectric.RuntimeEnvironment
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Notiz-Datei: lesen, schreiben, Speicher-Stempel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotesTest {
    private val sha = "a".repeat(64)

    @Test fun fastJsonReadsLikeOrgJson() {
        val text = Sample.notes(sha)
        // Striche liest der schnelle Leser gleich als Zahlenfeld – verglichen wird deshalb das fertige Dokument
        assertEquals(DocState.fromJson(JSONObject(text), 3).toJson().toString(), DocState.fromJson(FastJson.parseObject(text), 3).toJson().toString())
        val odd = " { \"a\" : [ 1, -2.5e3, true, null, \"x\\\"y\\\\z\\u00e4\\n\" ], \"b\": { }, \"c\": [ ] , \"saved\": 12 } "
        assertEquals(JSONObject(odd).toString(), FastJson.parseObject(odd).toString())
    }

    @Test fun notesSurviveSaveAndLoad() {
        val a = DocState.fromJson(FastJson.parseObject(Sample.notes(sha)), 3)
        val written = a.toJsonText(4711)
        val b = DocState.fromJson(JSONObject(written), 3)
        assertTrue(b.seen.remove(4711L))   // Herkunft: der gelesene Stand
        assertEquals(a.toJson().toString(), b.toJson().toString())
        assertEquals(10, b.page(0).strokes.size)
        assertEquals(6, b.page(0).texts.size)
        assertEquals(4, b.page(0).highlights.size)
        assertEquals(90, b.layout[1].rot)
        // zweimal schreiben ändert nichts mehr
        assertEquals(written, b.toJsonText(4711))
    }

    @Test fun savedStampIsFoundAtTheEnd() {
        val written = DocState.fromJson(JSONObject(Sample.notes(sha)), 3).toJsonText(1234567890123)
        assertEquals(1234567890123, inkSavedIn(written))
        // Store.inkSavedAt liest nur die letzten 256 Bytes
        assertTrue(written.takeLast(256).contains("\"saved\""))
        assertEquals(0, inkSavedIn("{}"))
    }

    @Test fun unreadableNotesAreNeverReplacedByEmpty() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = Store(ctx)
        val f = File(File(ctx.filesDir, "ink"), "$sha.json")
        val broken = Sample.notes(sha).dropLast(40)
        f.writeText(broken)
        try { store.loadInk(sha, 3); fail("leere Notizen statt Fehler") } catch (e: InkUnreadable) { }
        // Datei unverändert, Kopie liegt außerhalb der Sicherungs-Runde
        assertEquals(broken, f.readText())
        assertTrue(f.parentFile!!.list()!!.any { it.startsWith("$sha.json.bad-") })
        // lesbare Notizen gehen normal
        store.saveInk(Sample.notes(sha), sha)
        assertEquals(10, store.loadInk(sha, 3).page(0).strokes.size)
    }

    @Test fun reusedPageTextIsExactlyTheSame() {
        val a = DocState.fromJson(JSONObject(Sample.notes(sha)), 3)
        val cache = PageTextCache()
        // erster Durchlauf füllt den Zwischenspeicher, zweiter nimmt ihn – beides wie ohne
        assertEquals(a.toJsonText(7), a.toJsonText(7, cache))
        assertEquals(a.toJsonText(7), a.toJsonText(7, cache))
        // Seite 0 ändern (Strich weg, neuer Strich), Seite 1 ändern (Rand), dann wieder vergleichen
        val p0 = a.page(0)
        p0.strokes.removeAt(3)
        p0.strokes.add(Stroke(Tool.PEN, 0xFF000000.toInt(), floatArrayOf(10f, 10f, 1f, 20f, 20f, 1f), 2))
        a.page(1).marginPt = 40f
        assertEquals(a.toJsonText(8), a.toJsonText(8, cache))
        // eine Seite ganz leer: fällt heraus
        a.page(1).strokes.clear(); a.page(1).texts.clear(); a.page(1).marginPt = 0f
        assertEquals(a.toJsonText(9), a.toJsonText(9, cache))
        // Schnappschuss (andere Listen, gleiche Elemente) trifft den Zwischenspeicher und stimmt trotzdem
        assertEquals(a.toJsonText(10), a.snapshot().toJsonText(10, cache))
        // und lässt sich lesen
        assertEquals(10, DocState.fromJson(JSONObject(a.toJsonText(11, cache)), 3).page(0).strokes.size)
    }
}
