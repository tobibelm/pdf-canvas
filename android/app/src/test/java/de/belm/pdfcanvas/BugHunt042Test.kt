package de.belm.pdfcanvas

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Funde der großen Bugsuche vor 0.42.0 – jeder Test schlägt ohne seinen Fix fehl. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BugHunt042Test {
    /** Wiederhergestellte Fassung bekommt einen neuen Stempel (sonst ersetzte der Abgleich sie durch die vom Server). */
    @Test fun restoredVersionIsRestamped() {
        val store = Store(RuntimeEnvironment.getApplication())
        val sha = "c".repeat(64)
        val d = DocState(sha, 1).apply { page(0).strokes.add(Stroke(Tool.PEN, -16777216).apply { add(1f, 2f, 1f); add(3f, 4f, 1f) }) }
        val old = d.toJsonText(1000L)
        store.saveInk(d.toJsonText(5_000_000_000_000L), sha)
        val r = store.restamped(old, sha)
        assertTrue(inkSavedIn(r) > 5_000_000_000_000L)
        // sonst unverändert: dieselben Notizen, „saved“ bleibt der letzte Schlüssel; der ersetzte Stand zählt als bekannt
        assertTrue(NoteMerge.sameNotes(old, r)); assertTrue(NoteMerge.seenIn(r)!!.containsAll(listOf(1000L, 5_000_000_000_000L)))
        assertTrue(r.trimEnd().endsWith("}") && Regex("\"saved\":\\d+}$").containsMatchIn(r))
        try { store.restamped("{\"schema\":3,\"pages\":{", sha); fail("kaputte Notizen dürfen nicht durchgehen") } catch (_: Exception) {}
    }

    /** Lesezeichen auf dem anderen Gerät umbenannt, hier unverändert → der neue Name bleibt beim Zusammenführen. */
    @Test fun bookmarkRenamedElsewhereSurvivesMerge() {
        fun doc(name: String) = DocState("d".repeat(64), 2).apply { bookmarks[1] = name }.toJsonText(1)
        val out = JSONObject(NoteMerge.merge(doc("Kapitel"), doc("Kapitel"), doc("Kapitel 2 – Netze"), 5))
        assertEquals("Kapitel 2 – Netze", out.getJSONObject("bookmarks").getString("1"))
        // beide geändert: dieses Gerät gewinnt (wie bisher)
        val both = JSONObject(NoteMerge.merge(doc("Kapitel"), doc("Hier"), doc("Dort"), 5))
        assertEquals("Hier", both.getJSONObject("bookmarks").getString("1"))
    }

    /** i, j, e, π, ans sind fest – eine Zuweisung würde still ignoriert (i = Strom → falsches Ergebnis). */
    @Test fun reservedNamesCannotBeAssigned() {
        val c = EtCalc()
        for (n in listOf("i", "j", "e", "pi", "ans")) {
            try { c.eval("$n = 2"); fail("„$n“ hätte abgelehnt werden müssen") } catch (_: CalcError) {}
        }
        c.eval("I1 = 2")   // andere Namen gehen wie bisher
        assertEquals(4.0, c.eval("I1·2").second.re, 1e-12)
    }

    /** Bildnamen aus fremden Notizen: kein Pfad (auch nicht mit \ wie unter Windows), kein „..“. */
    @Test fun imageNamesFromForeignNotesAreSafe() {
        fun name(n: String) = ImageItem.fromJson(JSONObject().put("f", n).put("x", 0).put("y", 0).put("w", 1).put("h", 1)).file
        assertEquals("id_rsa", name("..\\..\\.ssh\\id_rsa"))
        assertEquals("_..", name(".."))
        assertEquals("_.hidden", name("a/.hidden"))
        assertEquals("a1b2c3d4-e5f.jpg", name("a1b2c3d4-e5f.jpg"))
    }
}
