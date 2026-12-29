package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.NoteMerge
import de.belm.pdfcanvas.PdfExporter
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSFloat
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Datenverlust und unnötiges Überschreiben (Bugsuche 2026-12-22): jeder Test stellt einen Ablauf nach, bei dem vorher etwas verloren ging. */
class SafetyTest {
    private val tmp: File = Files.createTempDirectory("safe").toFile()
    private fun device(n: String) = Context(File(tmp, n)).also { Fonts.init(it) }
    private val pc = device("pc")
    private val tab = device("tab")
    private fun pdf(name: String = "s.pdf") = File(tmp, name).also { f -> PDDocument().use { d -> repeat(2) { d.addPage(PDPage()) }; d.save(f) } }
    private fun line(x: Float) = Stroke(Tool.PEN, 0xFF0D33BF.toInt()).apply { add(x, 100f, 1.4f); add(x + 40f, 120f, 1.4f) }
    private fun xs(d: DocState) = d.page(0).strokes.map { Math.round(it.x(0)) }.toSet()
    private fun open(c: Context, f: File) = DocSession.open(c, Store(c), f)
    private fun seen(f: File, n: String = "neu" + System.nanoTime()): Set<Int> = open(device(n), f).let { s -> s.close(); xs(s.doc) }

    /** Wie Xodo: Datei öffnen, Anmerkungen ändern, speichern. */
    private fun foreignEdit(f: File, edit: (PDDocument) -> Unit) {
        val out = File(tmp, "foreign.pdf")
        PDDocument.load(f).use { edit(it); it.save(out) }
        out.copyTo(f, overwrite = true)
    }
    private fun addInk(d: PDDocument, x: Float) {
        val a = PDAnnotationMarkup().apply { cosObject.setName(COSName.SUBTYPE, "Ink"); rectangle = PDRectangle(x - 2, 600f, 60f, 40f); annotationName = "xodo-$x" }
        val pts = COSArray().apply { listOf(x, 610f, x + 30, 620f, x + 50, 630f).forEach { add(COSFloat(it)) } }
        a.cosObject.setItem(COSName.getPDFName("InkList"), COSArray().apply { add(pts) })
        d.getPage(0).annotations = d.getPage(0).annotations + a
    }
    private fun addStamp(d: PDDocument) {
        val a = PDAnnotationRubberStamp().apply { rectangle = PDRectangle(100f, 100f, 50f, 50f); annotationName = "stempel" }
        a.appearance = PDAppearanceDictionary().apply { setNormalAppearance(PDAppearanceStream(d).apply { bBox = PDRectangle(50f, 50f) }) }
        d.getPage(0).annotations = d.getPage(0).annotations + a
    }
    private fun saved(x: Float): File { val f = pdf(); open(pc, f).apply { doc.page(0).strokes.add(line(x)); savePdf(); close() }; return f }

    @Test fun foreignEditWhileClosedIsTakenOver() {
        val f = saved(10f)
        foreignEdit(f) { addInk(it, 300f) }
        val s = open(pc, f)
        assertEquals(setOf(10, 300), xs(s.doc))
        s.doc.page(0).strokes.add(line(50f)); s.savePdf(); s.close()
        assertEquals(setOf(10, 50, 300), seen(f))
    }

    /** Bewusst überschrieben, was inzwischen das Tablet und ein anderes Programm in die Datei geschrieben haben: beides bleibt hier als frühere Fassung. */
    @Test fun overwrittenFileIsKeptAsAnEarlierVersion() {
        val f = saved(10f); val a = open(pc, f)
        open(tab, f).apply { doc.page(0).strokes.add(line(200f)); savePdf(); close() }; foreignEdit(f) { addInk(it, 300f) }
        a.doc.page(0).strokes.add(line(50f)); a.savePdf(overwrite = true)
        assertEquals(setOf(10, 50), seen(f)); assertEquals(listOf(setOf(10, 200, 300)), a.store.versions(a.sha).map { (_, v) -> xs(DocState.fromJson(org.json.JSONObject(v.readText()), 2)) }.filter { 200 in it })
        // noch einmal gespeichert: nichts Fremdes mehr da, also auch keine weitere Fassung
        val n = a.store.versions(a.sha).size; a.savePdf(overwrite = true); assertEquals(n, a.store.versions(a.sha).size); a.close()
    }

    /** Was bewusst ersetzt wurde, steht noch unter „Frühere Fassungen“, wenn man am selben Tag oft weiterschreibt – und auch, wenn es zuvor schon automatisch gesichert war. */
    @Test fun replacedVersionsOutliveAutomaticOnes() {
        val f = saved(10f); val s = open(pc, f); val st = s.store
        fun write(x: Int) = st.saveInk(DocState(s.sha, 2).apply { page(0).strokes.add(line(x.toFloat())) }.toJsonText(st.stampAfter(s.sha)), s.sha)
        fun kept() = st.versions(s.sha).map { (_, v) -> xs(DocState.fromJson(org.json.JSONObject(v.readText()), 2)) }.flatten().toSet()
        st.backupText(s.sha, DocState(s.sha, 2).apply { page(0).strokes.add(line(200f)) }.toJsonText(1000))
        write(300); st.autoBackup(s.sha, first = true); st.backupInk(s.sha, replaced = true)
        for (i in 1..20) { write(400 + i); st.autoBackup(s.sha, first = true) }
        assertTrue(kept().containsAll(setOf(200, 300)), "${kept()}"); assertTrue(st.versions(s.sha).size < 12); s.close()
    }

    /** Zwei Sicherungen in derselben Millisekunde: keine ersetzt die andere. */
    @Test fun backupsNeverReplaceEachOther() {
        val s = open(pc, saved(10f)); val n = s.store.versions(s.sha).size
        for (i in 1..40) s.store.backupText(s.sha, "{\"saved\":$i}")
        assertEquals(n + 40, s.store.versions(s.sha).size); s.close()
    }

    @Test fun foreignEditAfterTabletSaveIsTakenOver() {
        val f = saved(10f)
        val a = open(pc, f)
        open(tab, f).apply { doc.page(0).strokes.add(line(200f)); savePdf(); close() }
        foreignEdit(f) { addInk(it, 300f) }
        a.doc.page(0).strokes.add(line(50f)); a.savePdf()
        assertEquals(setOf(10, 50, 200, 300), xs(a.doc))
    }

    /** Stempel kann PDF Canvas nicht übernehmen: weder nach dem Öffnen noch im offenen Dokument ungefragt überschreiben. */
    @Test fun foreignStampIsNotOverwritten() {
        val f = saved(10f)
        val a = open(pc, f)
        foreignEdit(f) { addStamp(it) }
        val before = f.readBytes()
        a.doc.page(0).strokes.add(line(20f))
        assertFailsWith<TargetChangedPc> { a.savePdf() }
        a.close()
        val b = open(pc, f)
        b.doc.page(0).strokes.add(line(30f))
        assertFailsWith<TargetChangedPc> { b.savePdf() }
        assertTrue(before.contentEquals(f.readBytes()))
        b.savePdf(overwrite = true)
        b.doc.page(0).strokes.add(line(40f)); b.savePdf()   // danach ist es wieder unsere Datei
    }

    /** Seiten in einem anderen Programm gedreht: Zuordnung unsicher → fragen. In einer Kopie anderswo (eigenes Dokument) überstehen Drehung und Notizen das Speichern. */
    @Test fun foreignRotationIsNotOverwritten() {
        val f = saved(10f); open(pc, f).run { store.touchRecent(uri, f.name, sha); close() }
        foreignEdit(f) { it.getPage(0).rotation = 90 }; val copy = File(tmp, "Kopie.pdf").also { f.copyTo(it) }; val before = f.readBytes()
        val s = open(pc, f)
        s.doc.page(0).strokes.add(line(20f))
        assertFailsWith<TargetChangedPc> { s.savePdf() }; s.close(); assertTrue(before.contentEquals(f.readBytes()))
        open(pc, copy).run { assertEquals(1, doc.page(0).strokes.size); doc.page(0).strokes.add(line(20f)); savePdf(); close() }
        PDDocument.load(copy).use { assertEquals(90, it.getPage(0).rotation) }; assertEquals(2, seen(copy).size)
    }

    /** Annotierte Kopie von jemand anderem (gleiche Vorlage): eigene Notizen bleiben, deren Datei auch. */
    @Test fun someoneElsesCopyNeitherReplacesNorIsReplaced() {
        val f = pdf()
        val theirs = File(tmp, "Max.pdf").also { f.copyTo(it) }
        open(pc, f).apply { doc.page(0).strokes.add(line(10f)); savePdf(); close() }
        open(tab, theirs).apply { doc.page(0).strokes.add(line(200f)); savePdf(); close() }
        val before = theirs.readBytes()
        val s = open(pc, theirs)
        assertEquals(setOf(10), xs(s.doc), "eigene Notizen unverändert")
        assertNotNull(s.otherNotes)
        s.doc.page(0).strokes.add(line(20f))
        assertFailsWith<TargetChangedPc> { s.savePdf(to = theirs) }
        assertTrue(before.contentEquals(theirs.readBytes()))
        onEdt { s.takeOther() }
        assertEquals(setOf(10, 20, 200), xs(s.doc), "einarbeiten löscht nichts")
    }

    /** Zwei fremde Kopien nacheinander: auch die erste bleibt fremd, obwohl ihre Notizen hier schon dazugenommen sind. */
    @Test fun othersCopiesStayTheirs() {
        val f = pdf(); val anna = File(tmp, "Anna.pdf").also { f.copyTo(it) }; val ben = File(tmp, "Ben.pdf").also { f.copyTo(it) }
        open(pc, f).apply { doc.page(0).strokes.add(line(10f)); savePdf(); store.touchRecent(uri, f.name, sha); close() }
        for ((who, x) in listOf(anna to 200f, ben to 300f)) open(device("von " + who.nameWithoutExtension), who).apply { doc.page(0).strokes.add(line(x)); savePdf(); close() }
        open(pc, anna).apply { assertNotNull(otherNotes); onEdt { takeOther(); saveNotes() }; close() }
        open(pc, ben).apply { assertNotNull(otherNotes); close() }
        val moved = File(tmp, "von Anna.pdf").also { anna.copyTo(it) }; val hers = anna.readBytes()
        for (g in listOf(anna, moved)) {
            val s = open(pc, g); assertEquals(setOf(10, 200), xs(s.doc), "sie stecken schon drin")
            s.doc.page(0).strokes.add(line(20f)); assertFailsWith<TargetChangedPc>(g.name) { s.savePdf(to = g) }
            s.doc.page(0).strokes.removeIf { it.x(0) == 20f }; s.edits++; onEdt { s.saveNotes() }; s.close()
            assertTrue(hers.contentEquals(g.readBytes()), "${g.name} ungefragt überschrieben")
        }
    }

    /** Eigene Datei an einem anderen Ort, am Tablet weitergeschrieben: der neuere Stand der eigenen Notizen, samt dem, was dort gelöscht wurde. */
    @Test fun newerCopyOfMyNotesIsMine() {
        val f = saved(10f); open(pc, f).apply { doc.page(0).strokes.add(line(11f)); savePdf(); store.touchRecent(uri, f.name, sha); close() }; Thread.sleep(5)
        val g = File(tmp, "sync").apply { mkdirs() }.resolve("s neu.pdf").also { f.copyTo(it) }
        open(tab, g).apply { doc.page(0).strokes.removeIf { it.x(0) == 11f }; doc.page(0).strokes.add(line(200f)); savePdf(); close() }
        val s = open(pc, g); assertNotNull(s.otherNotes, "erst fragen")
        onEdt { s.takeOther() }; assertEquals(setOf(10, 200), xs(s.doc)); s.savePdf(); s.close()
        assertEquals(setOf(10, 200), seen(g))
    }

    /** Aus der Liste entfernt und dieselbe Datei wieder geöffnet: ihre Notizen sind da (vorher leer, und das nächste Speichern leerte die Datei). */
    @Test fun removedDocumentStartsFromItsFile() {
        val f = saved(10f); val sha = open(pc, f).run { store.touchRecent(uri, f.name, sha); close(); sha }
        Store(pc).forget(sha)
        open(pc, f).apply { assertEquals(setOf(10), xs(doc)); doc.page(0).strokes.add(line(20f)); savePdf(); close() }
        assertEquals(setOf(10, 20), seen(f))
    }

    /** Entfernt, das Original neu begonnen und wieder in dieselbe Kopie gespeichert: was dort stand, gilt nicht als „hier gelöscht“. */
    @Test fun startingOverDoesNotEmptyTheOldCopy() {
        val f = pdf(); val copy = File(tmp, "s annotiert.pdf").also { f.copyTo(it) }
        val sha = open(pc, f).run {
            doc.page(0).strokes.add(line(10f)); target = copy; savePdf(); doc.page(0).strokes.add(line(11f)); savePdf()
            pc.getSharedPreferences("editor", 0).edit().putString("pcTarget_$sha", copy.path).commit(); store.touchRecent(uri, f.name, sha); close(); sha
        }
        assertTrue(NoteMerge.hasBase(pc, NoteMerge.fileKey(sha))); NoteMerge.saveBase(pc, sha, Store(pc).inkJson(sha)!!)
        Store(pc).forget(sha)
        assertFalse(NoteMerge.hasBase(pc, sha), "sonst löschte der nächste Abgleich die alten Notizen auf allen Geräten")
        val s = open(pc, f); assertEquals(emptySet(), xs(s.doc)); assertFalse(DocSession.samePath(s.target, copy), "ungefragt wieder in die alte Kopie")
        s.doc.page(0).strokes.add(line(20f)); s.target = copy; pc.getSharedPreferences("editor", 0).edit().putString("exTail_$sha", "").commit(); s.savePdf(); s.close()
        assertEquals(setOf(10, 11, 20), seen(copy))
    }

    /** Aus dem Papierkorb zurück: mit Speicherziel und Merkern. Gibt es inzwischen neue Notizen, kommen die alten nur auf Wunsch dazu – verloren geht nichts. */
    @Test fun restoringFromTheTrashLosesNothing() {
        val f = pdf(); val store = Store(pc); val prefs = pc.getSharedPreferences("editor", 0)
        val sha = open(pc, f).run { doc.page(0).strokes.add(line(10f)); target = File(tmp, "s annotiert.pdf"); savePdf(); prefs.edit().putString("pcTarget_$sha", target.path).commit(); store.touchRecent(uri, f.name, sha); close(); sha }
        val before = prefs.all.filterKeys { it.endsWith(sha) }; assertTrue(before.size > 4)
        store.forget(sha); assertEquals(setOf("ownSha_$sha"), prefs.all.keys.filter { it.endsWith(sha) }.toSet())
        assertTrue(store.restore(store.trashed().single())); assertEquals(before, prefs.all.filterKeys { it.endsWith(sha) && !it.startsWith("pdfDirty") })
        store.forget(sha)
        open(pc, f).apply { assertEquals(emptySet(), xs(doc)); doc.page(0).strokes.add(line(20f)); onEdt { saveNotes() }; store.touchRecent(uri, f.name, sha); close() }
        val t = store.trashed().single()
        assertTrue(store.startedOver(t)); assertFalse(store.restore(t)); assertEquals(1, store.trashed().size); assertFalse("\"p\":[10" in store.inkJson(sha)!!)
        assertTrue(store.restore(t, merge = true)); assertEquals(0, store.trashed().size)
        open(pc, f).apply { assertEquals(setOf(10, 20), xs(doc)); close() }
        assertEquals(2, store.versions(sha).map { it.second.readText() }.count { ("\"p\":[10" in it) != ("\"p\":[20" in it) }, "beide Stände unter „Frühere Fassungen“")
    }

    /** Die Vorlage bringt selbst Anmerkungen mit (Xodo): das sind nicht „deine Notizen“, die gegen die vom Tablet stehen. */
    @Test fun templateAnnotationsAreNotOwnNotes() {
        for (seenBefore in listOf(false, true)) {
            val f = pdf("v$seenBefore.pdf"); foreignEdit(f) { addInk(it, 50f) }
            val g = File(tmp, "vom Tablet $seenBefore.pdf").also { f.copyTo(it) }
            open(tab, g).apply { doc.page(0).strokes.add(line(200f)); savePdf(); close() }
            if (seenBefore) open(pc, f).apply { assertEquals(1, xs(doc).size); store.touchRecent(uri, f.name, sha); close() }
            open(pc, g).apply { assertEquals(null, otherNotes, "schon geöffnet: $seenBefore"); assertEquals(2, xs(doc).size); assertTrue(200 in xs(doc)); close() }
        }
    }

    /** „Eingebrannt“ und „ohne Notizen“ exportiert: ein eigenes Dokument – sonst schriebe Strg+S in die Datei, die man abgeben wollte. */
    @Test fun exportsAreTheirOwnDocument() {
        val f = saved(10f); val s = open(pc, f); s.store.touchRecent(s.uri, f.name, s.sha)
        for (v in Features.Variant.entries) {
            val out = File(tmp, "$v.pdf"); Features.exportTemp(pc, s, v).copyTo(out)
            open(pc, out).apply { assertFalse(sha == s.sha, "$v öffnet das Skript"); assertEquals(if (v == Features.Variant.EDITABLE) 1 else 0, xs(doc).size, "$v"); close() }
        }
        s.close(); assertEquals("file:" + f.absolutePath, s.store.recent(s.sha)!!.uri)
    }

    /** Ziel gewechselt auf eine Kopie, deren Notizen älter sind als unser letztes Speichern: trotzdem einarbeiten. */
    @Test fun olderCopyWithOtherNotesIsMerged() {
        val f = pdf()
        val copy = File(tmp, "s annotiert.pdf").also { f.copyTo(it) }
        open(tab, copy).apply { doc.page(0).strokes.add(line(200f)); savePdf(); close() }
        val a = open(pc, f)
        a.doc.page(0).strokes.add(line(10f)); a.savePdf()
        a.target = copy; pc.getSharedPreferences("editor", 0).edit().putString("exTail_" + a.sha, "").commit()
        a.savePdf()
        assertEquals(setOf(10, 200), xs(a.doc))
    }

    /**
     * PC und Tablet schreiben gleichzeitig (eins ohne Netz), das Sync-Programm lässt nur die Fassung vom Tablet in der Datei stehen.
     * Die kennt die Striche vom PC nicht – sie sind dort nicht gelöscht worden und müssen bleiben. [pcLast]: Der PC hat später gespeichert.
     */
    private fun conflict(pcLast: Boolean, pcOpen: Boolean) {
        val f = saved(10f); File(tmp, "tab").mkdirs(); val g = File(tmp, "tab/s.pdf")
        open(pc, f).apply { doc.page(0).strokes.add(line(11f)); savePdf(); store.touchRecent(uri, f.name, sha); close() }
        f.copyTo(g, overwrite = true); open(tab, g).apply { store.touchRecent(uri, g.name, sha); close() }
        val a = open(pc, f)
        fun onPc() { a.doc.page(0).strokes.add(line(20f)); a.savePdf(); if (!pcOpen) a.close(); Thread.sleep(5) }
        if (!pcLast) onPc()
        open(tab, g).apply { doc.page(0).strokes.removeIf { it.x(0) == 11f }; doc.page(0).strokes.add(line(200f)); savePdf(); close() }; Thread.sleep(5)
        if (pcLast) onPc()
        g.copyTo(f, overwrite = true)
        val b = if (pcOpen) a else open(pc, f).also { assertTrue(it.pdfStale, "in der Datei fehlt unser Strich noch") }
        b.doc.page(0).strokes.add(line(30f)); b.savePdf(); b.close()
        assertEquals(setOf(10, 20, 30, 200), seen(f), "pcLast=$pcLast pcOpen=$pcOpen")
        // das Tablet kennt jetzt alles: was es danach löscht, ist wirklich gelöscht
        f.copyTo(g, overwrite = true); Thread.sleep(5); open(tab, g).apply { assertEquals(setOf(10, 20, 30, 200), xs(doc)); doc.page(0).strokes.removeIf { it.x(0) == 20f }; savePdf(); close() }
        g.copyTo(f, overwrite = true); assertEquals(setOf(10, 30, 200), xs(open(pc, f).also { it.close() }.doc))
    }
    @Test fun conflictTabletLastPcClosed() = conflict(pcLast = false, pcOpen = false)
    @Test fun conflictTabletLastPcOpen() = conflict(pcLast = false, pcOpen = true)
    @Test fun conflictPcLastPcClosed() = conflict(pcLast = true, pcOpen = false)
    @Test fun conflictPcLastPcOpen() = conflict(pcLast = true, pcOpen = true)

    /** Beide haben mit derselben leeren PDF angefangen, ohne voneinander zu wissen: beides bleibt. */
    @Test fun bothStartedFromThePlainPdf() {
        for (pcLast in listOf(true, false)) {
            val f = pdf("leer$pcLast.pdf"); File(tmp, "tab").mkdirs(); val g = File(tmp, "tab/leer$pcLast.pdf"); f.copyTo(g)
            fun write(c: Context, on: File, x: Float) { open(c, on).apply { doc.page(0).strokes.add(line(x)); savePdf(); store.touchRecent(uri, on.name, sha); close() }; Thread.sleep(5) }
            if (pcLast) { write(tab, g, 200f); write(pc, f, 10f) } else { write(pc, f, 10f); write(tab, g, 200f) }
            g.copyTo(f, overwrite = true)
            open(pc, f).apply { assertEquals(setOf(10, 200), xs(doc), "pcLast=$pcLast"); close() }
        }
    }

    /** Frühere Fassung geladen: sie gilt auch auf dem anderen Gerät, dort kommt das Entfernte nicht durchs Zusammenführen zurück. */
    @Test fun restoredVersionWinsOnTheOtherDeviceToo() {
        val f = saved(10f); File(tmp, "tab").mkdirs(); val g = File(tmp, "tab/s.pdf")
        open(pc, f).apply { store.touchRecent(uri, f.name, sha); close() }
        f.copyTo(g); open(tab, g).apply { store.touchRecent(uri, g.name, sha); doc.page(0).strokes.add(line(20f)); savePdf(); close() }; Thread.sleep(5)
        g.copyTo(f, overwrite = true)
        val s = open(pc, f); assertEquals(setOf(10, 20), xs(s.doc))
        val old = s.store.versions(s.sha).map { it.second.readText() }.first { "\"p\":[20" !in it }
        onEdt { s.replaceNotes { s.store.backupInk(s.sha); s.store.saveInk(s.store.restamped(old, s.sha), s.sha) } }
        assertEquals(setOf(10), xs(s.doc)); s.savePdf(); s.close(); Thread.sleep(5)
        f.copyTo(g, overwrite = true); open(tab, g).apply { assertEquals(setOf(10), xs(doc)); close() }
        // zweimal hintereinander geladen bleibt der Text lesbar
        val twice = s.store.restamped(s.store.restamped(old, s.sha), s.sha); org.json.JSONObject(twice); assertTrue(NoteMerge.sameNotes(old, twice))
    }

    /** Nichts geändert → kein neuer Stempel (sonst hielten andere Geräte denselben Stand immer wieder für neuer). */
    @Test fun unchangedNotesKeepTheirStamp() {
        val s = open(pc, saved(10f))
        val t = s.saveNotes(); Thread.sleep(5)
        assertEquals(t, s.saveNotes())
        s.doc.page(0).strokes.add(line(20f))
        assertTrue(s.saveNotes() > t)
    }

    /** Seite mit Notizen gelöscht: der Stand davor bleibt unter „Frühere Fassungen“, auch mitten in der Sitzung. */
    @Test fun deletedPageLeavesABackup() {
        val s = open(pc, pdf())
        s.doc.page(1).strokes.add(line(5f)); s.saveNotes()
        s.doc.page(1).strokes.add(line(77f)); s.saveNotes()
        s.doc.removePage(1); s.saveNotes()
        assertTrue(s.store.versions(s.sha).any { it.second.readText().contains("77") })
    }

    /** Unlesbare Notizen vom Server ersetzen nie die eigenen. */
    @Test fun damagedNotesAreNotAdopted() {
        val s = open(pc, saved(10f))
        assertFailsWith<Exception> { s.adopt("""{"pages":{"0":{"strokes":[{"p":[1,2}}""") }
        assertEquals(setOf(10), xs(s.store.loadInk(s.sha, 2)))
    }

    /** Offenes Textfeld steckt schon im gesicherten Stand. */
    @Test fun pendingTextIsSaved() {
        val s = open(pc, pdf())
        s.pending = { d -> d.page(0).strokes.add(line(33f)) }
        s.saveNotes()
        assertEquals(setOf(33), xs(s.store.loadInk(s.sha, 2)))
        assertTrue(s.doc.page(0).strokes.isEmpty())
    }

    /** Einstellungsdatei gerade nicht lesbar (Virenscanner, anderer Prozess): nicht mit fast leerem Inhalt ersetzen. */
    @Test fun unreadableSettingsAreNotReplaced() {
        val p = pc.getSharedPreferences("x", 0)
        assertTrue(p.edit().putString("a", "1").commit())
        val f = File(tmp, "pc/shared_prefs/x.properties")
        val good = f.readBytes()
        if (File.separatorChar == '\\') // nur unter Windows macht eine Sperre die Datei unlesbar
            java.io.RandomAccessFile(f, "rw").use { raf -> raf.channel.lock().use { assertFalse(p.edit().putString("b", "2").commit()) } }
        assertTrue(good.contentEquals(f.readBytes()))
        assertEquals("1", p.getString("a", null))
        f.writeText("s.a=\\uZZZZ")
        assertTrue(p.edit().putString("c", "3").commit())
        assertTrue(f.parentFile.listFiles()!!.any { it.name.startsWith("x.properties.bad") }, "beschädigte Datei aufgehoben")
    }

    /** Zweites Fenster (anderer Prozess) hat die Bibliothek geändert: dessen Eintrag bleibt. */
    @Test fun libraryKeepsEntriesOfOtherWindow() {
        val st = Store(pc)
        st.touchRecent("file:a", "a.pdf", "a".repeat(64))
        val f = File(pc.filesDir, "recents.json").takeIf { it.exists() } ?: tmp.walk().first { it.name == "recents.json" }
        val arr = org.json.JSONArray(f.readText())
        arr.put(org.json.JSONObject(arr.getJSONObject(0).toString()).put("sha", "b".repeat(64)).put("name", "b.pdf"))
        assertEquals(1, st.recents().size)   // Liste ist jetzt gemerkt
        f.writeText(arr.toString())
        st.touchRecent("file:c", "c.pdf", "c".repeat(64))
        assertEquals(setOf("a.pdf", "b.pdf", "c.pdf"), st.recents().map { it.name }.toSet())
    }
}
