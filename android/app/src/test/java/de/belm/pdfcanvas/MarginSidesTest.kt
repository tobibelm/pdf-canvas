package de.belm.pdfcanvas

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Rand-Papier je Randseite: gespeichert, geladen, rückgängig machbar; ohne eigene Seiten bleibt die Datei wie früher. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MarginSidesTest {
    private val dots = Paper.DEFAULT.copy(pattern = Pattern.DOTS)
    private val lines = Paper.DEFAULT.copy(pattern = Pattern.LINES)

    @Test fun seitenUeberlebenSpeichern() {
        val d = DocState("a".repeat(64), 1)
        val pg = d.page(0)
        pg.marginPt = 90 * MM; pg.paper = dots
        pg.sides = listOf(null, null, lines, null)
        val back = DocState.fromJson(JSONObject(d.toJsonText()), 1).page(0)
        assertEquals(lines, back.sidePaper(2, Paper.DEFAULT))
        assertEquals(dots, back.sidePaper(0, Paper.DEFAULT))
    }

    @Test fun seitenAenderungTrotzCacheGespeichert() {
        val d = DocState("a".repeat(64), 1)
        d.page(0).marginPt = 90 * MM
        val cache = PageTextCache()
        d.toJsonText(cache = cache)
        // nur das Papier rechts ändert sich: der Zwischenspeicher darf nicht den alten Stand liefern
        d.page(0).sides = listOf(null, null, lines, null)
        val back = DocState.fromJson(JSONObject(d.toJsonText(cache = cache)), 1).page(0)
        assertEquals(lines, back.sidePaper(2, Paper.DEFAULT))
    }

    @Test fun ohneSeitenKeinFeld() {
        val d = DocState("a".repeat(64), 1)
        d.page(0).marginPt = 90 * MM
        assertFalse(d.pageJson(0).has("sides"))
    }

    @Test fun snapshotVergleichtSeiten() {
        val pg = PageInk()
        val a = pg.snap()
        pg.sides = listOf(lines, null, null, null)
        assert(a.marginsDiffer(pg.snap()))
        pg.restore(a)
        assertEquals(PageInk.NO_SIDES, pg.sides)
    }
}
