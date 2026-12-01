package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Papierkorb: Entfernen legt Notizen, PDF-Kopie und Eintrag ab; Wiederherstellen bringt alles zurück, überschreibt aber nie. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrashTest {
    private val sha = "c".repeat(64)
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun setup(store: Store) {
        File(ctx.filesDir, "ink/$sha.json").apply { parentFile!!.mkdirs(); writeText("{\"pages\":{\"0\":{\"strokes\":[]}},\"x\":\"" + "n".repeat(700) + "\"}") }
        store.pdfFile(sha).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(1000) { 7 }) }
        store.touchRecent("content://x/Skript.pdf", "Skript.pdf", sha, null)
    }

    @Test fun entfernenUndWiederherstellen() {
        val store = Store(ctx)
        setup(store)
        val notes = File(ctx.filesDir, "ink/$sha.json").readText()
        store.forget(sha)
        assertFalse(File(ctx.filesDir, "ink/$sha.json").exists())
        assertFalse(store.pdfFile(sha).exists())
        val t = store.trashed().single { it.sha == sha }
        assertEquals("Skript.pdf", t.name)
        assertNotNull(t.pdf)
        assertTrue(store.restore(t))
        assertEquals(notes, File(ctx.filesDir, "ink/$sha.json").readText())
        assertEquals(1000L, store.pdfFile(sha).length())
        assertEquals("Skript.pdf", store.recent(sha)?.name)
        assertTrue(store.trashed().none { it.sha == sha })
    }

    @Test fun nextcloudVerknuepfungKommtZurueck() {
        val store = Store(ctx)
        setup(store)
        Nextcloud.setLink(ctx, sha, Nextcloud.Link("/Uni/Skript.pdf", Nextcloud.Mode.COPY, "p1", "i1", 5, "o1"))
        val before = Nextcloud.linkJson(ctx, sha)
        store.forget(sha)
        assertEquals(null, Nextcloud.link(ctx, sha))
        assertTrue(store.restore(store.trashed().single { it.sha == sha }))
        assertEquals(before, Nextcloud.linkJson(ctx, sha))
    }

    @Test fun verschobeneVerknuepfung() {
        // Notizen noch neben der Datei: in anderen Ordner verschoben → ab jetzt zentral, Stand unbekannt
        val old = Nextcloud.Link("/A/S.pdf", Nextcloud.Mode.COPY, "p", "i", 1, null, "", central = false)
        val n = Nextcloud.moved(old, "/B/S.pdf", sameDir = false)
        assertTrue(n.central); assertEquals(null, n.inkEtag); assertEquals("/B/S annotiert.pdf", n.annoPath)
        // nur umbenannt (gleicher Ordner) oder ganzer Ordner verschoben: Notizordner bleibt gültig
        assertFalse(Nextcloud.moved(old, "/A/T.pdf", sameDir = false).central)
        Nextcloud.moved(old, "/C/S.pdf", sameDir = true).let { assertFalse(it.central); assertEquals("i", it.inkEtag) }
    }

    @Test fun nieUeberschreiben() {
        val store = Store(ctx)
        setup(store)
        store.forget(sha)
        // inzwischen wieder geöffnet und neu beschrieben
        File(ctx.filesDir, "ink/$sha.json").writeText("neu")
        val t = store.trashed().single { it.sha == sha }
        assertFalse(store.restore(t))
        assertEquals("neu", File(ctx.filesDir, "ink/$sha.json").readText())
        assertTrue(t.notes.exists())
    }

    @Test fun eigenePdfOhneNotizenGehtInDenPapierkorb() {
        // Foto-PDF / Zusammenfügen / Teilen: die Kopie in der App ist die einzige, es gibt (noch) keine Notizen
        val store = Store(ctx)
        store.pdfFile(sha).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(1000) { 9 }) }
        store.touchRecent("local:Foto.pdf", "Foto.pdf", sha, null)
        val r = store.recent(sha)!!
        assertTrue(store.notesOnlyHere(r))   // Dialog warnt
        store.forget(sha)
        assertFalse(store.pdfFile(sha).exists())
        val t = store.trashed().single { it.sha == sha }
        assertEquals("Foto.pdf", t.name)
        assertNotNull(t.pdf)
        assertTrue(store.restore(t))
        assertEquals(1000L, store.pdfFile(sha).length())
        assertEquals("Foto.pdf", store.recent(sha)?.name)
        assertFalse(File(ctx.filesDir, "ink/$sha.json").exists())   // keine leere Notizdatei zurückgebracht
        assertTrue(store.trashed().none { it.sha == sha })
    }

    @Test fun pdfAusFremdemOrtOhneNotizenBleibtWieBisher() {
        // PDF liegt anderswo (content://): Entfernen löscht nur die Kopie, die sich neu laden lässt
        val store = Store(ctx)
        store.pdfFile(sha).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10) { 1 }) }
        store.touchRecent("content://x/A.pdf", "A.pdf", sha, null)
        assertFalse(store.notesOnlyHere(store.recent(sha)!!))
        store.forget(sha)
        assertTrue(store.trashed().none { it.sha == sha })
    }

    @Test fun sicherungenNieDoppelt() {
        // mehrere Auto-Merges mit gleichem Inhalt dürfen die letzte gute Sicherung nicht verdrängen
        val store = Store(ctx)
        setup(store)
        store.backupInk(sha); Thread.sleep(5)
        store.backupInk(sha); Thread.sleep(5)
        assertEquals(1, store.versions(sha).size)
        File(ctx.filesDir, "ink/$sha.json").writeText("{\"pages\":{},\"neu\":1}")
        Thread.sleep(5); store.backupInk(sha)
        assertEquals(2, store.versions(sha).size)
    }
}
