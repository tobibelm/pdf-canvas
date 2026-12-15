package de.belm.pdfcanvas

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Zusammenführen der Notizen zweier Geräte ([NoteMerge]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteMergeTest {
    private fun el(id: String) = JSONObject().put("id", id)

    private fun doc(vararg pages: Pair<String, List<String>>, margin: Double = 0.0) = JSONObject()
        .put("schema", 3).put("sha256", "x").put("pageCount", 3)
        .put("pages", JSONObject().apply {
            for ((p, ids) in pages) put(p, JSONObject().put("margin", margin)
                .put("strokes", JSONArray().apply { ids.forEach { put(el(it)) } }).put("texts", JSONArray()))
        })
        .put("bookmarks", JSONObject()).toString()

    private fun strokes(json: String, page: String): List<String> {
        val a = JSONObject(json).getJSONObject("pages").getJSONObject(page).getJSONArray("strokes")
        return (0 until a.length()).map { a.getJSONObject(it).getString("id") }
    }

    private fun layoutIds(json: String): List<Int> {
        val a = JSONObject(json).getJSONArray("layout")
        return (0 until a.length()).map { a.getJSONObject(it).getInt("id") }
    }

    private fun withLayout(json: String, vararg ids: Int) = JSONObject(json)
        .put("layout", JSONArray().apply { ids.forEach { put(JSONObject().put("id", it).put("src", it).put("rot", 0)) } }).toString()

    @Test fun geloeschteSeiteMitNeuenNotizenBleibt() {
        val base = withLayout(doc("0" to listOf("a"), "1" to listOf("b")), 0, 1, 2)
        // dieses Gerät schreibt auf Seite 1 weiter, das andere löscht Seite 1
        val local = withLayout(doc("0" to listOf("a"), "1" to listOf("b", "neu")), 0, 1, 2)
        val remote = withLayout(doc("0" to listOf("a")), 0, 2)
        val m = NoteMerge.merge(base, local, remote, 1)
        assertTrue(1 in layoutIds(m))
        assertEquals(listOf("b", "neu"), strokes(m, "1"))
        // umgekehrt: hier gelöscht, dort weitergeschrieben
        val m2 = NoteMerge.merge(base, remote, local, 2)
        assertTrue(1 in layoutIds(m2))
    }

    @Test fun unbearbeiteteGeloeschteSeiteFaelltWeg() {
        val base = withLayout(doc("0" to listOf("a"), "1" to listOf("b")), 0, 1, 2)
        val local = withLayout(doc("0" to listOf("a"), "1" to listOf("b")), 0, 1, 2)
        val remote = withLayout(doc("0" to listOf("a")), 0, 2)
        assertTrue(1 !in layoutIds(NoteMerge.merge(base, local, remote, 1)))
    }

    @Test fun beideFuegenHinzu() {
        val base = doc("0" to listOf("a"))
        val local = doc("0" to listOf("a", "l"))
        val remote = doc("0" to listOf("a", "r"), "1" to listOf("r2"))
        val m = NoteMerge.merge(base, local, remote, 42)
        assertEquals(listOf("a", "l", "r"), strokes(m, "0"))
        assertEquals(listOf("r2"), strokes(m, "1"))
        assertEquals(42L, JSONObject(m).getLong("saved"))
        assertTrue(m.trimEnd().endsWith("\"saved\":42}"))
    }

    @Test fun linksBeiderGeraete() {
        fun withLinks(json: String, vararg t: String) = JSONObject(json).apply {
            getJSONObject("pages").getJSONObject("0").put("links", JSONArray().apply {
                t.forEach { put(JSONObject().put("r", JSONArray().put(0).put(0).put(10).put(10)).put("t", it)) }
            })
        }.toString()
        val base = withLinks(doc("0" to listOf("a")), "page:1")
        val local = withLinks(doc("0" to listOf("a")), "page:1", "url:example.com")
        val remote = withLinks(doc("0" to listOf("a")), "pdf:abc#2")      // dort: page:1 entfernt, neuer Link
        val a = JSONObject(NoteMerge.merge(base, local, remote, 1)).getJSONObject("pages").getJSONObject("0").getJSONArray("links")
        assertEquals(listOf("url:example.com", "pdf:abc#2"), (0 until a.length()).map { a.getJSONObject(it).getString("t") })
    }

    @Test fun loeschenWirdUebernommen() {
        val base = doc("0" to listOf("a", "b"))
        val local = doc("0" to listOf("a", "b", "l"))   // hier: etwas dazu
        val remote = doc("0" to listOf("b"))            // dort: a gelöscht
        assertEquals(listOf("b", "l"), strokes(NoteMerge.merge(base, local, remote, 1), "0"))
    }

    @Test fun ohneBasisBleibtAlles() {
        val local = doc("0" to listOf("a", "l"))
        val remote = doc("0" to listOf("r"))
        assertEquals(listOf("a", "l", "r"), strokes(NoteMerge.merge(null, local, remote, 1), "0"))
    }

    @Test fun ohneBasisBleibtAuchDerRandDesAnderen() {
        // dieses Gerät hat zu Seite 1 nichts (kein Eintrag), das andere setzt dort einen Rand und schreibt
        val local = doc("0" to listOf("a"))
        val remote = doc("1" to listOf("r"), margin = 120.0)
        val m = NoteMerge.merge(null, local, remote, 1)
        assertEquals(120.0, JSONObject(m).getJSONObject("pages").getJSONObject("1").getDouble("margin"), 0.001)
        assertEquals(listOf("r"), strokes(m, "1"))
    }

    @Test fun randVomAnderenGeraet() {
        val base = doc("0" to listOf("a"))
        val local = doc("0" to listOf("a", "l"))
        val remote = doc("0" to listOf("a"), margin = 120.0)
        val m = JSONObject(NoteMerge.merge(base, local, remote, 1))
        assertEquals(120.0, m.getJSONObject("pages").getJSONObject("0").getDouble("margin"), 0.001)
    }

    // ---- Seiten ----

    /** Heft mit [count] Original-Seiten, Seitenfolge [layout] (id, src), Notizen je Seite. */
    private fun heft(count: Int, layout: List<Pair<Int, Int>>?, vararg pages: Pair<Int, List<String>>) = JSONObject()
        .put("schema", 3).put("sha256", "x").put("pageCount", count)
        .apply { if (layout != null) put("layout", JSONArray().apply { layout.forEach { (id, src) -> put(JSONObject().put("id", id).put("src", src).put("rot", 0)) } }) }
        .put("pages", JSONObject().apply {
            for ((p, ids) in pages) put(p.toString(), JSONObject().put("margin", 0)
                .put("strokes", JSONArray().apply { ids.forEach { put(el(it)) } }).put("texts", JSONArray()))
        })
        .put("bookmarks", JSONObject()).toString()

    private fun order(json: String): List<Int> = JSONObject(json).getJSONArray("layout").let { a -> (0 until a.length()).map { a.getJSONObject(it).getInt("id") } }

    @Test fun beideFuegenSeiteEin_beideBleiben() {
        val base = heft(2, null, 0 to listOf("a"))
        // beide hängen eine leere Seite an: unabhängig dieselbe Nummer 2
        val local = heft(2, listOf(0 to 0, 1 to 1, 2 to -1), 0 to listOf("a"), 2 to listOf("hier"))
        val remote = heft(2, listOf(0 to 0, 2 to -1, 1 to 1), 0 to listOf("a"), 2 to listOf("dort"))
        val m = NoteMerge.merge(base, local, remote, 5)
        val o = order(m)
        assertEquals(4, o.size)
        assertEquals(listOf(0, 1, 2), o.filter { it <= 2 }.let { listOf(o[0], o[o.indexOf(1)], 2) })
        assertEquals(listOf("hier"), strokes(m, "2"))
        val other = o.first { it > 2 }
        assertEquals(listOf("dort"), strokes(m, other.toString()))
        // die fremde neue Seite steht hinter Seite 0 – wie auf dem anderen Gerät
        assertEquals(1, o.indexOf(other))
    }

    @Test fun seiteDortGeloescht() {
        val base = heft(3, null)
        val local = heft(3, null, 0 to listOf("l"))
        val remote = heft(3, listOf(0 to 0, 2 to 2))   // Seite 1 gelöscht
        assertEquals(listOf(0, 2), order(NoteMerge.merge(base, local, remote, 1)))
    }

    @Test fun ohneBasisKeineSeiteVerloren() {
        val local = heft(2, listOf(0 to 0, 1 to 1, 2 to -1), 2 to listOf("hier"))
        val remote = heft(2, listOf(0 to 0, 1 to 1, 2 to -1), 2 to listOf("dort"))
        val m = NoteMerge.merge(null, local, remote, 1)
        // ohne gemeinsamen Stand: lieber doppelt als verloren
        assertEquals(4, order(m).size)
    }

    @Test fun ohneBasisGleicheSeiteNichtDoppelt() {
        // dieselbe eingefügte Seite auf beiden Seiten (z. B. eigene Datei, von älterer App-Version gespeichert)
        val local = heft(2, listOf(0 to 0, 1 to 1, 2 to -1), 2 to listOf("gleich"))
        val remote = heft(2, listOf(0 to 0, 1 to 1, 2 to -1), 2 to listOf("gleich"))
        assertEquals(listOf(0, 1, 2), order(NoteMerge.merge(null, local, remote, 1)))
    }
}
