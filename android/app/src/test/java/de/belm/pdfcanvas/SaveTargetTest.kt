package de.belm.pdfcanvas

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/** Speicherziel und „gespeichert“-Zustand: wann der gemerkte Stand der Zieldatei gilt und wann die PDF neu geschrieben werden muss. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SaveTargetTest {
    private val sha = "d".repeat(64)
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val prefs get() = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)

    @Test fun neuesZielVergisstAltenStand() {
        val store = Store(ctx)
        store.touchRecent("content://x/A.pdf", "A.pdf", sha, "content://x/A annotiert.pdf")
        prefs.edit().putString("exTail_$sha", "123:abc").commit()
        // gleiches Ziel (nur geöffnet): Stand bleibt
        store.touchRecent("content://x/A.pdf", "A.pdf", sha)
        assertEquals("123:abc", prefs.getString("exTail_$sha", null))
        // anderes Ziel: Stand weg
        store.touchRecent("content://x/A.pdf", "A.pdf", sha, "content://y/neu.pdf")
        assertNull(prefs.getString("exTail_$sha", null))
    }

    @Test fun neuerEintragBehaeltStand() {
        // z. B. aus dem Papierkorb zurückgeholt: es gibt keinen alten Eintrag – der gemerkte Stand bleibt
        prefs.edit().putString("exTail_$sha", "9:x").commit()
        Store(ctx).touchRecent("content://x/B.pdf", "B.pdf", sha, "content://x/B annotiert.pdf")
        assertEquals("9:x", prefs.getString("exTail_$sha", null))
    }

    @Test fun wiederhergestelltIstNeuZuSchreiben() {
        val store = Store(ctx)
        File(ctx.filesDir, "ink/$sha.json").apply { parentFile!!.mkdirs(); writeText("{\"pages\":{\"0\":{\"strokes\":[]}},\"x\":\"" + "n".repeat(700) + "\"}") }
        store.pdfFile(sha).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(1000) { 7 }) }
        store.touchRecent("content://x/C.pdf", "C.pdf", sha, "content://x/C annotiert.pdf")
        store.forget(sha)
        assertTrue(!prefs.getBoolean("pdfDirty_$sha", false))
        assertTrue(store.restore(store.trashed().first { it.sha == sha }))
        assertTrue(prefs.getBoolean("pdfDirty_$sha", false))
    }

    @Test fun ordnerUmbenanntNimmtEintraegeMit() {
        val store = Store(ctx)
        store.touchRecent("nextcloud:a:/Uni/Mathe/x.pdf", "x.pdf", sha, "nextcloud:a:/Uni/Mathe/x annotiert.pdf")
        store.movedFolder("nextcloud:a:/Uni/Mathe", "nextcloud:a:/Uni/Mathe1")
        val r = store.recent(sha)!!
        assertEquals("nextcloud:a:/Uni/Mathe1/x.pdf", r.uri)
        assertEquals("nextcloud:a:/Uni/Mathe1/x annotiert.pdf", r.exportUri)
        // ähnlich benannter Nachbarordner bleibt
        store.touchRecent("nextcloud:a:/Uni/Mathe2/y.pdf", "y.pdf", "e".repeat(64))
        store.movedFolder("nextcloud:a:/Uni/Mathe", "nextcloud:a:/Uni/X")
        assertEquals("nextcloud:a:/Uni/Mathe2/y.pdf", store.recent("e".repeat(64))!!.uri)
    }

    @Test fun textExportMitEchtenSeitennummern() {
        val txt = ByteArrayOutputStream().also { FormatExport.writeTxt(it, "T", listOf(listOf("a"), listOf("b")), listOf(4, 6)) }.toString("UTF-8")
        assertTrue(txt.contains("Seite 5") && txt.contains("Seite 7") && !txt.contains("Seite 1 "))
        val html = ByteArrayOutputStream().also { FormatExport.writeHtml(it, "T", listOf(listOf("a"), listOf("b")), null, listOf(4, 6)) }.toString("UTF-8")
        assertTrue(html.contains("<h2>Seite 5</h2>") && html.contains("<h2>Seite 7</h2>"))
    }
}
