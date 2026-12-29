package de.belm.pdfcanvas

import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Bugsuche Datenverlust 2026-12-22 – Abläufe, bei denen vorher etwas still verschwand oder überschrieben wurde. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SafetyRoundTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val prefs get() = ctx.getSharedPreferences("editor", 0)

    private fun pdf(name: String, pages: Int): File {
        PDFBoxResourceLoader.init(ctx)
        return File(ctx.cacheDir, name).also { f -> PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; d.save(f) } }
    }
    private fun notes(sha: String, x: Float) = DocState(sha, 2).apply { page(0).strokes.add(Stroke(Tool.PEN, -16777216).apply { add(x, 100f, 1.4f); add(x + 40, 120f, 1.4f) }) }
    /** Von einem anderen Gerät gespeicherte Fassung von [src]. */
    private fun savedElsewhere(src: File, sha: String, saved: Long, name: String): File = File(ctx.cacheDir, name).also {
        PdfExporter.export(ctx, src, notes(sha, 200f), it, PdfExporter.Options(true, annots = true, saved = saved))
    }

    /** Andere Notizen in der Datei, hier nicht übernommen: die Datei darf danach nicht als „bekannt“ gelten. */
    @Test fun untakenNotesAreNotMarkedKnown() {
        val a = Robolectric.buildActivity(EditorActivity::class.java).get().also { it.store = Store(ctx) }
        val store = Store(ctx)
        val orig = pdf("o.pdf", 2); val sha = store.importFile(orig)
        store.saveInk(notes(sha, 10f).toJsonText(1000), sha)
        val imp = store.importFile(savedElsewhere(orig, sha, 5000, "x.pdf"))
        assertEquals(sha, a.originalOf(imp, null, guess = null))
        assertFalse(a.takenOver(sha, imp))
        // als eigene Datei geöffnet: jetzt werden sie übernommen
        val imp2 = store.importFile(File(ctx.cacheDir, "x.pdf"))
        assertEquals(sha, a.originalOf(imp2, null, guess = sha))
        assertTrue(a.takenOver(sha, imp2))
        assertTrue(store.inkJson(sha)!!.contains("200"))
    }

    private fun line(x: Float) = Stroke(Tool.PEN, -16777216).apply { add(x, 100f, 1.4f); add(x + 40, 120f, 1.4f) }
    private fun xs(json: String) = DocState.fromJson(org.json.JSONObject(json), 2).page(0).strokes.map { Math.round(it.x(0)) }.toSet()
    /**
     * Zwei Geräte haben vom gemeinsamen Stand (10, 11) aus gleichzeitig geschrieben: hier kam 20 dazu ([ours] = zuletzt gespeichert), dort 200 dazu
     * und 11 weg; das Sync-Programm lässt nur deren Fassung in der Datei. Liefert (Dokument, deren Datei).
     */
    private fun conflict(store: Store, ours: Long, theirs: Long): Pair<String, File> {
        val orig = pdf("k$theirs-$ours.pdf", 2); val sha = store.importFile(orig)
        val both = notes(sha, 10f).apply { page(0).strokes.add(line(11f)) }.toJsonText(1000)
        fun from(json: String) = DocState.fromJson(org.json.JSONObject(json), 2)
        store.saveInk(both, sha); Thread.sleep(3); store.backupInk(sha)
        val mine = from(both).apply { page(0).strokes.add(line(20f)) }.toJsonText(2000)
        store.saveInk(mine, sha)
        if (ours > 0) { prefs.edit().putLong("exSaved_$sha", ours).commit(); NoteMerge.saveBase(ctx, NoteMerge.fileKey(sha), mine) }
        val other = from(both).apply { page(0).strokes.removeIf { it.x(0) == 11f }; page(0).strokes.add(line(200f)) }
        return sha to File(ctx.cacheDir, "t$theirs-$ours.pdf").also { PdfExporter.export(ctx, orig, other, it, PdfExporter.Options(true, annots = true, saved = theirs)) }
    }

    /** Die Fassung kennt unseren letzten Stand nicht: unsere Striche sind dort nicht gelöscht, deren sind neu – auch wenn die Uhr dort nachgeht. */
    @Test fun versionThatNeverSawOursIsMerged() {
        for (theirs in listOf(1500L, 3000L)) {
            val store = Store(ctx); val a = Robolectric.buildActivity(EditorActivity::class.java).get().also { it.store = store }
            val (sha, f) = conflict(store, 2000, theirs)
            val imp = store.importFile(f)
            assertEquals(sha, a.originalOf(imp, null, guess = sha))
            assertTrue(a.takenOver(sha, imp))
            assertEquals("Stempel $theirs", setOf(10, 20, 200), xs(store.inkJson(sha)!!))
            assertTrue("in der Datei fehlt unser Strich noch: nicht „gespeichert“ melden", prefs.getBoolean("pdfDirty_$sha", false))
        }
    }

    /** Dasselbe bei offenem Dokument: diese Fassung gilt nicht als übernommen – sonst überschriebe das nächste Speichern sie ungefragt. */
    @Test fun openDocumentNoticesVersionItDoesNotKnow() {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        @Suppress("UNCHECKED_CAST") fun <T> blank(c: Class<T>) = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, c) as T
        for ((ours, theirs) in listOf(2000L to 1500L, 2000L to 3000L, 0L to 3000L)) {
            val store = Store(ctx); val a = Robolectric.buildActivity(EditorActivity::class.java).get()
            Ui.load(a); a.store = store; a.ui = PopupUi(a); a.cfg = ToolConfig(prefs)
            val (sha, f) = conflict(store, ours, theirs)
            val s = EditorActivity.Session(sha, "x", blank(PageRenderer::class.java), store.loadInk(sha, 2), blank(DocIndex::class.java), null)
            a.panes.add(a.Pane().also { it.s = s })
            assertEquals("unser Stand $ours, deren $theirs", Merge.NEWER_NOTES, a.applyExternal(s, PdfExporter.readEmbedded(ctx, f, ctx.cacheDir, null) { false }, ""))
        }
    }

    /** Seiten anderswo gedreht: Speichern muss fragen. */
    @Test fun rotatedElsewhereAsksBeforeSaving() {
        val a = Robolectric.buildActivity(EditorActivity::class.java).get().also { it.store = Store(ctx) }
        val store = Store(ctx)
        val orig = pdf("r.pdf", 2); val sha = store.importFile(orig)
        store.saveInk(notes(sha, 200f).toJsonText(5000), sha)
        val f = savedElsewhere(orig, sha, 5000, "y.pdf"); val rot = File(ctx.cacheDir, "z.pdf")
        PDDocument.load(f).use { it.getPage(0).rotation = 90; it.save(rot) }
        val imp = store.importFile(rot)
        assertEquals(sha, a.originalOf(imp, null, guess = sha))
        assertFalse(a.takenOver(sha, imp))
        assertEquals("danach wird gefragt", tailStamp(rot), a.rebuilt)
    }

    /** Erstes Ziel halb geschrieben, dann woanders gespeichert: das erste wird beim nächsten Start trotzdem repariert. */
    @Test fun halfWrittenFirstTargetIsStillRepaired() {
        val sha = "a".repeat(64)
        val u1 = pdf("eins.pdf", 1); val u2 = pdf("zwei.pdf", 1); val neu = pdf("neu.pdf", 3); val neu2 = pdf("neu2.pdf", 4)
        PendingWrites.begin(ctx, sha, Uri.fromFile(u1), neu, PendingWrites.stamp(ctx.contentResolver, Uri.fromFile(u1)))
        PendingWrites.failed(sha); u1.writeBytes(neu.readBytes().copyOf(150))
        PendingWrites.begin(ctx, sha, Uri.fromFile(u2), neu2, PendingWrites.stamp(ctx.contentResolver, Uri.fromFile(u2)))
        neu2.copyTo(u2, overwrite = true); PendingWrites.done(ctx, sha)
        PendingWrites.recover(ctx)
        assertArrayEquals(neu.readBytes(), u1.readBytes())
        assertArrayEquals(neu2.readBytes(), u2.readBytes())
        assertTrue(File(ctx.filesDir, "pending").listFiles()!!.isEmpty())
    }

    /** Wiederherstellen scheitert am Bibliothekseintrag (Speicher voll): alles liegt noch im Papierkorb. */
    @Test fun failedRestoreLeavesTrashIntact() {
        val sha = "f".repeat(64); val store = Store(ctx)
        store.saveInk(notes(sha, 1f).toJsonText(1), sha)
        store.pdfFile(sha).writeBytes(ByteArray(1000) { 7 })
        store.touchRecent("content://x/a.pdf", "a.pdf", sha)
        store.forget(sha)
        val block = File(ctx.filesDir, "recents.json.tmp").apply { mkdirs() }   // Schreiben der Liste geht nicht
        try { store.restore(store.trashed().single { it.sha == sha }); org.junit.Assert.fail() } catch (_: java.io.IOException) {}
        block.delete()
        val t = store.trashed().single { it.sha == sha }
        assertTrue(t.pdf != null && t.recent != null)
        assertTrue(store.restore(t))
        assertEquals("a.pdf", store.recent(sha)?.name)
    }

    @Test fun existingFileNamesAreAvoided() {
        assertEquals("S annotiert.pdf", Folders.freeName("S annotiert.pdf", setOf("s.pdf")))
        assertEquals("S annotiert (3).pdf", Folders.freeName("S annotiert.pdf", setOf("s annotiert.pdf", "s annotiert (2).pdf")))
    }
}
