package de.belm.pdfcanvas

import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.shadows.ShadowToast
import java.io.File

/** Ein anderes Gerät oder ein anderes Programm hat die gespeicherte PDF geändert: übernommen, was geht; sonst wird einmal gefragt – und nichts still ersetzt. */
class ForeignChangesTest : EditorRig() {
    /** Beantwortet ist beantwortet – ändert danach wieder jemand die Datei, kommt die Frage wieder, auch beim automatischen Speichern. */
    @Test fun aNewChangeIsAskedAboutAgain() {
        val (_, f) = saved("a", 10); foreign(f, "Ink"); draw(20f); a.runExport(a.active.s!!, quiet = true); settle(); press("Übernehmen und speichern")
        until("gespeichert") { inFile(f) == setOf(10, 20, 300) }; settle(); foreign(f, "Ink", 400f); draw(30f)
        a.runExport(a.active.s!!, quiet = true); settle(); ask("Datei woanders geändert"); press("Übernehmen und speichern"); until("gespeichert") { inFile(f) == setOf(10, 20, 30, 300, 400) }
    }

    /** Dasselbe bei einer Datei: die zweite Frage sagt, warum sich nichts übernehmen lässt. */
    @Test fun aDifferentPdfInTheFileIsExplained() {
        val (_, f) = saved("a", 10); pdf(File(dir, "neu.pdf")).copyTo(f, overwrite = true); val theirs = f.readBytes(); draw(20f); save(); ask("Datei woanders geändert"); press("Übernehmen und speichern")
        ask("lässt sich nicht übernehmen"); settle(); assertTrue(theirs.contentEquals(f.readBytes())); press("Überschreiben"); until("gespeichert") { inFile(f) == setOf(10, 20) }
    }

    /** Dort liegt wieder das unbeschriftete Original: „Übernehmen und speichern“ speichert einfach, darin fehlt hier nichts. */
    @Test fun theBareOriginalNeedsNoSecondQuestion() {
        val (_, f) = saved("b", 10); File(dir, "b.pdf").copyTo(f, overwrite = true); draw(20f); save(); ask("Datei woanders geändert"); press("Übernehmen und speichern"); until("gespeichert") { inFile(f) == setOf(10, 20) }
        settle(); assertEquals(emptyList<String>(), texts()); close()
        val d = server(); val sha = cloud("a", 1000, 10); open(sha); settle(); save(); val g = File(d.root, "a.pdf"); until("oben") { inFile(g) == setOf(10) }
        store.pdfFile(sha).copyTo(g, overwrite = true); draw(20f); save(); ask("Die PDF wurde außerhalb der App geändert"); press("Übernehmen und speichern"); until("oben") { inFile(g) == setOf(10, 20) }
        settle(); assertEquals(emptyList<String>(), texts())
    }

    /** Nur das andere Programm hat etwas dazugeschrieben: gespeichert ist es schon, beim Verlassen gibt es nichts zu entscheiden. Nach eigenem Schreiben schon. */
    @Test fun onlyForeignStrokesAreNoReasonToAsk() {
        // zurück aus dem anderen Programm, das Skript war dabei offen
        val (_, f) = saved("b", 10); foreign(f, "Ink"); a.adoptTargetChanges(); until("übernommen") { xs() == setOf(10, 300) }; settle(); a.close(); assertEquals(emptyList<String>(), texts()); assertTrue(a.isFinishing); settle()
        assertEquals(setOf(10, 300), inFile(f))
        // vom Server, beim Öffnen
        val d = server(); val sha = cloud("a", 1000, 10); open(sha); settle(); save(); val g = File(d.root, "a.pdf"); until("oben") { inFile(g) == setOf(10) }; close()
        foreign(g, "Ink"); open(sha); until("übernommen") { xs() == setOf(10, 300) }; settle(); a.close(); assertEquals(emptyList<String>(), texts()); assertTrue(a.isFinishing); settle()
        foreign(g, "Ink", 200f); open(sha); until("übernommen") { xs() == setOf(10, 200, 300) }; draw(20f); a.close(); ask("Änderungen behalten?")
    }

    /** Fremder Stempel in der gespeicherten PDF: gefragt wird auch, wenn sie inzwischen anders heißt; ersetzt wird nur genau die Fassung, um die es in der Frage ging. */
    @Test fun foreignStampIsAskedAboutUnderAnyName() {
        val (sha, f) = saved("a", 10); close(); foreign(f, "Stamp"); open(sha); settle(); assertEquals(setOf(10), xs())
        val g = File(dir, "umbenannt.pdf"); assertTrue(f.renameTo(g)); store.moved(TestDocs.uri(f).toString(), TestDocs.uri(g).toString()); assertEquals(TestDocs.uri(g).toString(), store.recent(sha)!!.exportUri)
        val stamped = g.readBytes(); draw(20f); save(); ask("Fremde Kommentare in der PDF"); assertTrue(stamped.contentEquals(g.readBytes()))
        // während die Frage steht, kommt eine neue Fassung vom anderen Gerät an
        elsewhere(sha, g, 9_000_000_000_000) { page(0).strokes.add(line(200f)) }
        press("Trotzdem überschreiben"); settle(); ask("Datei woanders geändert"); assertTrue(200 in inFile(g))
        press("Übernehmen und speichern"); until("gespeichert") { inFile(g) == setOf(10, 20, 200) }
    }

    /** Dasselbe beim ersten Öffnen vom Server: der Stempel lag noch vor der Verknüpfung, das erste Speichern ersetzte ihn ungefragt. */
    @Test fun foreignStampOnTheServerIsAskedAbout() {
        server(); val orig = pdf(File(ctx.cacheDir, "o.pdf")); val sha = store.shaOf(orig); val f = File(dav!!.root, "a.pdf")
        orig.copyTo(File(dav!!.root, ".pdfcanvas/src/$sha.pdf"))
        PdfExporter.export(ctx, orig, state(sha, 10), f, PdfExporter.Options(true, annots = true, saved = 1000)); foreign(f, "Stamp"); val stamped = f.readBytes()
        val got = File(ctx.cacheDir, "nc-a.pdf"); val tag = Nextcloud.download(Nextcloud.config(ctx, "")!!, "/a.pdf", got)
        start { putExtra(EditorActivity.EXTRA_NC_FILE, got.path); putExtra(EditorActivity.EXTRA_NC_PATH, "/a.pdf"); putExtra(EditorActivity.EXTRA_NC_ETAG, tag) }
        settle(); assertEquals(setOf(10), xs())
        draw(20f); save(); assertNotEquals(emptyList<String>(), texts()); assertTrue(stamped.contentEquals(f.readBytes()))
        ask("Fremde Kommentare in der PDF"); press("Trotzdem überschreiben"); until("gespeichert") { inFile(f) == setOf(10, 20) }; settle(); assertEquals(emptyList<String>(), texts())
    }

    /** Am Tablet und am PC mit PDF Canvas im selben Skript geschrieben: zusammengeführt und gespeichert. Kein „anderes Programm“, keine Frage, auch beim nächsten Öffnen nicht. */
    @Test fun writingOnBothDevicesNeedsNoQuestion() {
        val (sha, f) = saved("a", 10); draw(20f); a.saveInk(a.active.s!!); settle(); close(); elsewhere(sha, f, System.currentTimeMillis() + 1000) { page(0).strokes.add(line(200f)) }
        for (round in 1..2) {
            ShadowToast.reset(); open(sha); settle(); assertEquals(setOf(10, 20, 200), xs())
            leave(); assertTrue("Runde $round: ${texts()}", a.isFinishing); assertEquals(emptyList<String>(), texts()); until("gespeichert") { inFile(f) == setOf(10, 20, 200) }; settle()
            assertEquals("Runde $round", emptyList<String>(), told().filter { "Programm" in it || "woanders" in it }); assertFalse(a.saveBlocked(sha)); assertFalse(a.pdfDirty(sha))
        }
    }

    /** Ältere Fassungen hielten die Links im Skript für fremde Kommentare und merkten sich das: vor der Frage nachsehen, was wirklich in der Datei steht. */
    @Test fun aWrongMemoryOfForeignCommentsHeals() {
        for ((name, mark) in listOf<Pair<String, (String, File) -> String>>("a" to { _, f -> a.targetStamp(TestDocs.uri(f))!! }, "b" to { sha, _ -> a.targetId(sha) })) {
            val (sha, f) = saved(name, 10); prefs.edit().putString("foreignKept_$sha", mark(sha, f)).commit()
            draw(20f); a.close(); settle(); press("Speichern"); until("gespeichert") { inFile(f) == setOf(10, 20) }; settle(); assertEquals(emptyList<String>(), texts()); assertEquals(emptyList<String>(), a.foreignKept(sha)); close()
        }
        // steht wirklich etwas Fremdes drin, wird weiter gefragt
        val (sha, f) = saved("c", 10); close(); foreign(f, "Stamp"); open(sha); settle(); val stamped = f.readBytes(); draw(20f); save(); ask("Fremde Kommentare in der PDF"); assertTrue(stamped.contentEquals(f.readBytes()))
    }

    /** In einem anderen Programm Seiten geändert: gefragt wird gleich beim Öffnen, und zwar einmal. Weggewischt kommt die Frage erst wieder, wenn es etwas zu speichern gibt. */
    @Test fun aRebuiltFileIsAskedAboutOnceWhenOpening() {
        for ((name, change) in listOf<Pair<String, (PDDocument) -> Unit>>("a" to { d -> d.pages.insertAfter(PDPage(), d.getPage(0)) }, "b" to { d -> d.removePage(1) }, "c" to { d -> d.getPage(0).rotation = 90 })) {
            val (sha, f) = saved(name, 10); close(); rebuilt(f, change); val theirs = f.readBytes()
            open(sha); ask("Seiten in anderem Programm geändert"); shown().last().dismiss(); a.close(); settle(); assertTrue(a.isFinishing); close()
            for (again in 1..2) { ShadowToast.reset(); open(sha); settle(); assertEquals("$name, noch einmal geöffnet", emptyList<String>(), texts()); assertEquals(emptyList<String>(), told()); close() }
            assertTrue(theirs.contentEquals(f.readBytes()))
            open(sha); draw(20f); save(); ask("Seiten in anderem Programm geändert"); assertTrue(theirs.contentEquals(f.readBytes()))
            press("Trotzdem überschreiben"); until("gespeichert") { inFile(f) == setOf(10, 20) }; settle(); close()
            open(sha); settle(); assertEquals(emptyList<String>(), texts()); close()
        }
    }

    /** Dasselbe Skript direkt aus dem Ordner geöffnet (Original überschrieben): dieselbe eine Frage. */
    @Test fun aRebuiltOriginalIsAskedAboutOnceWhenOpening() {
        val (sha, f) = saved("a", 10); store.touchRecent(TestDocs.uri(f).toString(), "a.pdf", sha, TestDocs.uri(f).toString()); close(); rebuilt(f)
        open(f); ask("Seiten in anderem Programm geändert"); assertEquals(sha, a.active.s!!.sha); shown().last().dismiss(); close()
        for (again in 1..2) { ShadowToast.reset(); open(f); settle(); assertEquals(sha, a.active.s!!.sha); assertEquals(emptyList<String>(), texts()); assertEquals(emptyList<String>(), told()); close() }
    }

    /** „Fassung aus dem anderen Programm öffnen“: sie ist ab dann ein eigenes Dokument. Die Notizen hier bleiben in der App, und dieses Dokument schreibt nicht mehr in die Datei. */
    @Test fun theOtherVersionBecomesItsOwnDocument() {
        val (sha, f) = saved("a", 10); store.touchRecent(TestDocs.uri(f).toString(), "a.pdf", sha, TestDocs.uri(f).toString()); close(); rebuilt(f); val theirs = f.readBytes()
        open(sha); ask("Seiten in anderem Programm geändert"); press("Fassung aus dem anderen Programm öffnen"); until("andere offen") { a.active.s?.sha == store.shaOf(f) }; settle()
        assertEquals(3, a.active.s!!.renderer.pageCount); assertEquals(emptyList<String>(), texts()); close()
        open(sha); settle(); assertEquals(emptyList<String>(), texts()); assertEquals(setOf(10), xs()); assertFalse(a.hasTarget(sha)); assertFalse(a.saveBlocked(sha)); assertFalse(a.pdfDirty(sha)); close()
        // die Datei selbst führt zu ihrer Fassung, auch wenn das alte Dokument zuletzt offen war
        open(f); settle(); assertEquals(store.shaOf(f), a.active.s!!.sha); assertEquals(emptyList<String>(), texts()); assertTrue(theirs.contentEquals(f.readBytes()))
    }

    /** Der alte Eintrag hat danach mit der Datei nichts mehr zu tun: weder Speichern noch Löschen trifft sie. Und auch die andere Fassung fragt, wenn noch jemand dazwischenkommt. */
    @Test fun theOldEntryKeepsOffTheOtherVersionsFile() {
        val (sha, f) = saved("a", 10); store.touchRecent(TestDocs.uri(f).toString(), f.name, sha, TestDocs.uri(f).toString()); close(); rebuilt(f); val theirs = f.readBytes()
        open(sha); ask("Seiten in anderem Programm geändert"); press("Fassung aus dem anderen Programm öffnen"); until("andere offen") { a.active.s?.sha == store.shaOf(f) }; settle(); val other = a.active.s!!.sha; close()
        assertFalse("Datei löschen" in deleting(sha)); assertTrue("Datei löschen" in deleting(other))
        open(sha); settle(); draw(20f); a.close(); ask("Änderungen behalten?"); press("Als PDF speichern"); ask("Wohin"); assertFalse("Original überschreiben" in texts()); shown().last().dismiss(); close()
        assertTrue(theirs.contentEquals(f.readBytes())); assertEquals("a annotiert (meine Fassung).pdf", store.recent(sha)!!.name)
        open(other); settle(); foreign(f, "Stamp"); val now = f.readBytes(); draw(30f); a.close(); ask("Änderungen behalten?"); press("Als PDF speichern"); ask("Wohin"); press("Original überschreiben"); settle()
        assertTrue("${texts()}", "Original inzwischen geändert" in texts()); assertTrue(now.contentEquals(f.readBytes()))
    }

    /** Gespeichert wurde in die Kopie, und nur die hat das andere Programm umgebaut: das Original bleibt das eigene, unter seinem Namen. Umbenannt wird nur, was sonst gleich hieße. */
    @Test fun onlyTheCopyIsGivenAway() {
        fun theirs(sha: String, f: File, question: String, answer: String) { rebuilt(f); open(sha); ask(question); press(answer); until("andere offen") { a.active.s?.sha == store.shaOf(f) }; settle(); close() }
        val (sha, f) = saved("a", 10); close(); theirs(sha, f, "Seiten in anderem Programm geändert", "Fassung aus dem anderen Programm öffnen"); val copy = f.readBytes()
        assertEquals("a.pdf", store.recent(sha)!!.name); assertEquals("a annotiert.pdf", store.recent(store.shaOf(f))!!.name)
        val orig = File(dir, "a.pdf"); open(sha); settle(); draw(20f); a.close(); ask("Änderungen behalten?"); press("Als PDF speichern"); ask("Wohin"); press("Original überschreiben"); until("gespeichert") { inFile(orig) == setOf(10, 20) }; settle()
        assertEquals(emptyList<String>(), texts()); assertTrue(copy.contentEquals(f.readBytes()))
        // in der App angelegt und unter demselben Namen gespeichert
        val (own, g) = saved("b", 10); store.touchRecent("local:b annotiert.pdf", "b annotiert.pdf", own, TestDocs.uri(g).toString()); close()
        theirs(own, g, "Seiten in anderem Programm geändert", "Fassung aus dem anderen Programm öffnen"); assertEquals("b annotiert (meine Fassung).pdf", store.recent(own)!!.name)
        // auf dem Server
        val d = server(); val c = cloud("c", 1000, 10); open(c); settle(); a.chooseNc(a.active.s!!, Nextcloud.Mode.COPY); val h = File(d.root, "c annotiert.pdf"); until("oben") { inFile(h) == setOf(10) }; settle(); close()
        theirs(c, h, "Seiten geändert", "Die vom Server öffnen"); assertEquals("c.pdf", store.recent(c)!!.name)
    }

    /** Auf dem Server genauso: das alte Dokument doch noch dorthin speichern – gefragt, nicht ersetzt. */
    @Test fun theOldEntryAsksBeforeReplacingTheServersVersion() {
        val d = server(); val sha = cloud("a", 1000, 10); open(sha); settle(); save(); val f = File(d.root, "a.pdf"); until("oben") { inFile(f) == setOf(10) }; close(); rebuilt(f); val theirs = f.readBytes()
        open(sha); ask("Seiten geändert"); press("Die vom Server öffnen"); until("andere offen") { a.active.s?.sha == store.shaOf(f) }; settle(); close()
        open(sha); settle(); draw(20f); a.close(); ask("Änderungen behalten?"); press("Als PDF speichern"); ask("Wohin"); press("Original überschreiben"); settle()
        assertNotEquals(emptyList<String>(), texts()); assertTrue(theirs.contentEquals(f.readBytes()))
    }

    /** Neue Fassung eines Skripts unter dem alten Namen: den alten Eintrag aufräumen löscht nicht die neue Datei – auf dem Gerät und auf dem Server. */
    @Test fun clearingAnOldEntryLeavesTheNewFileAlone() {
        val f = pdf(File(dir, "a.pdf")); open(f); settle(); val old = a.active.s!!.sha; draw(10f); close(); assertTrue("Datei löschen" in deleting(old))
        rebuilt(f); open(f); settle(); assertNotEquals(old, a.active.s!!.sha); close(); assertFalse("Datei löschen" in deleting(old))
        // (der eine über die Dateiauswahl geöffnet, der andere über den verknüpften Ordner)
        assertTrue(store.shared(store.recent(old)!!, "content://test.docs/document/r%3Aa.pdf")); assertFalse(store.shared(store.recent(old)!!, "content://test.docs/document/r%3Ab.pdf"))
        val d = server(); val sha = cloud("b", 1000, 10); assertTrue("Datei löschen" in deleting(sha))
        rebuilt(File(d.root, "b.pdf")); openFromServer("b.pdf"); settle(); assertNotEquals(sha, a.active.s!!.sha); close(); assertFalse("Datei löschen" in deleting(sha))
    }

    /** Vom Server nur die annotierte Kopie geöffnet, das Original dort nie gesehen: „Original überschreiben“ geht ohne Frage nur, solange es wirklich noch das Original ist. */
    @Test fun anUnseenOriginalIsNotReplacedUnasked() {
        val d = server(); val orig = pdf(File(d.root, "a.pdf")); val sha = store.importFile(orig); val copy = File(d.root, "a annotiert.pdf")
        PdfExporter.export(ctx, store.pdfFile(sha), state(sha, 10), copy, PdfExporter.Options(true, annots = true, saved = 1000))
        openFromServer("a annotiert.pdf"); settle(); assertEquals(sha, a.active.s!!.sha); assertEquals(setOf(10), xs())
        foreign(orig, "Stamp"); val theirs = orig.readBytes(); draw(20f); a.chooseNc(a.active.s!!, Nextcloud.Mode.ORIGINAL); settle()
        assertNotEquals(emptyList<String>(), texts()); assertTrue(theirs.contentEquals(orig.readBytes())); shown().last().dismiss()
        store.pdfFile(sha).copyTo(orig, overwrite = true); a.chooseNc(a.active.s!!, Nextcloud.Mode.ORIGINAL); settle(); assertEquals(emptyList<String>(), texts()); assertEquals(setOf(10, 20), inFile(orig))
    }

    /** Auf dem Server liegt wieder die nackte Vorlage: „Die vom Server öffnen“ zeigt dasselbe Dokument, und das heißt nicht auf einmal „meine Fassung“. */
    @Test fun theBareOriginalIsNoOtherDocument() {
        val d = server(); val sha = cloud("a", 1000, 10); open(sha); settle(); save(); val f = File(d.root, "a.pdf"); until("oben") { inFile(f) == setOf(10) }
        store.pdfFile(sha).copyTo(f, overwrite = true); draw(20f); save(); press("Die vom Server öffnen"); settle(); until("offen") { a.active.s != null }; settle()
        assertEquals(sha, a.active.s!!.sha); assertEquals(setOf(10, 20), xs()); assertEquals("a.pdf", store.recent(sha)!!.name)
    }

    /** Eine PDF mit Notizen aus einem anderen Programm nur angesehen: alles steht in der Datei, kein „nur in der App“. Erst wenn man etwas dazuschreibt. */
    @Test fun notesFromTheFileAloneAreNoAlarm() {
        val f = pdf(File(dir, "a.pdf")); foreign(f, "Ink"); open(f); settle(); val sha = a.active.s!!.sha; assertEquals(setOf(300), xs())
        assertEquals(null, a.saveStatus(a.active.s!!)); close(); assertFalse(row(sha), "nur in der App" in row(sha))
        open(sha); settle(); draw(20f); assertEquals("nur in der App", a.saveStatus(a.active.s!!)!!.first); close(); assertTrue(row(sha), "nur in der App" in row(sha))
    }

    /** Umgebaute Kopie, in die dieses Dokument gar nicht speichert: man sieht, was man angetippt hat, und das eigene Dokument geht das nichts an. */
    @Test fun aRebuiltCopyOpensAsItself() {
        val (sha, f) = saved("a", 10); close(); val copy = File(dir, "a zurück.pdf"); f.copyTo(copy); rebuilt(copy); val theirs = copy.readBytes()
        for (again in 1..2) { open(copy); settle(); assertEquals(store.shaOf(copy), a.active.s!!.sha); assertEquals(3, a.active.s!!.renderer.pageCount); assertEquals(emptyList<String>(), texts()); close() }
        assertTrue(theirs.contentEquals(copy.readBytes())); assertEquals(TestDocs.uri(f).toString(), store.recent(sha)!!.exportUri)
        // in der eigenen Datei am PC weitergeschrieben: wie immer übernommen, keine Frage nach Seiten
        elsewhere(sha, f, System.currentTimeMillis() + 1000) { page(0).strokes.add(line(200f)) }; open(sha); settle(); assertEquals(setOf(10, 200), xs()); draw(20f); save(); assertEquals(emptyList<String>(), texts()); assertEquals(setOf(10, 20, 200), inFile(f))
    }

    /** Auf dem Server umgebaut: auch dort einmal beim Öffnen gefragt – aus der Bibliothek und aus dem Server-Ordner. */
    @Test fun aRebuiltPdfOnTheServerIsAskedAboutOnceWhenOpening() {
        val d = server(); val sha = cloud("a", 1000, 10); open(sha); settle(); save(); val f = File(d.root, "a.pdf"); until("oben") { inFile(f) == setOf(10) }; close()
        val fromFolder = { openFromServer("a.pdf") }
        for (first in listOf({ open(sha) }, fromFolder)) {
            rebuilt(f); val theirs = f.readBytes(); first(); ask("Seiten geändert"); assertEquals(sha, a.active.s!!.sha); assertEquals(listOf("Als Kopie daneben", "Die vom Server öffnen", "Überschreiben"), texts().takeLast(3)); shown().last().dismiss(); close()
            for (again in listOf({ open(sha) }, fromFolder)) { ShadowToast.reset(); again(); settle(); until("ruhig") { !d.busy }; Thread.sleep(60); settle(); assertEquals(emptyList<String>(), texts()); assertEquals(emptyList<String>(), told()); close() }
            assertTrue(theirs.contentEquals(f.readBytes()))
            open(sha); draw(20f); save(); assertNotEquals(emptyList<String>(), texts()); assertTrue(theirs.contentEquals(f.readBytes())); press("Diese hier behalten"); ask("Seiten geändert"); press("Überschreiben"); until("oben") { inFile(f) == setOf(10, 20) }; settle(); close()
        }
    }

    /** Zurück aus dem anderen Programm, das Skript war dabei offen: gefragt wird sofort, nicht erst irgendwann beim Speichern. */
    @Test fun rebuiltWhileOpenIsAskedAboutOnReturn() {
        val (_, f) = saved("a", 10); rebuilt(f); a.adoptTargetChanges(); ask("Seiten in anderem Programm geändert"); shown().last().dismiss()
        a.adoptTargetChanges(); settle(); assertEquals(emptyList<String>(), texts())
    }

    /** Stempel aus einem anderen Programm: der Hinweis kommt einmal je Fassung, nicht bei jedem Öffnen. */
    @Test fun foreignCommentsAreToldOnce() {
        val (sha, f) = saved("a", 10); close(); foreign(f, "Stamp"); ShadowToast.reset(); open(sha); settle(); assertEquals(1, told().count { "anderen Programm" in it }); close()
        ShadowToast.reset(); open(sha); settle(); assertEquals(emptyList<String>(), told()); assertEquals(emptyList<String>(), texts()); close()
        // aus dem Ordner des Servers und aus der Bibliothek
        val d = server(); val s = cloud("s", 1000, 10); open(s); settle(); save(); val g = File(d.root, "s.pdf"); until("oben") { inFile(g) == setOf(10) }; close(); foreign(g, "Stamp")
        for (n in listOf(1, 0)) { ShadowToast.reset(); val got = File(ctx.cacheDir, "nc-s.pdf"); val tag = Nextcloud.download(Nextcloud.config(ctx, "")!!, "/s.pdf", got)
            start { putExtra(EditorActivity.EXTRA_NC_FILE, got.path); putExtra(EditorActivity.EXTRA_NC_PATH, "/s.pdf"); putExtra(EditorActivity.EXTRA_NC_ETAG, tag) }
            settle(); until("ruhig") { !d.busy }; Thread.sleep(60); settle(); assertEquals("Hinweise", n, told().count { "anderen Programm" in it }); close() }
    }

    /** Am PC mit PDF Canvas eine Seite eingefügt: das ist kein fremdes Programm, die Seite kommt an, und gespeichert wird ohne Umweg. */
    @Test fun pageInsertedElsewhereIsOurs() {
        val (sha, f) = saved("a", 10); close()
        elsewhere(sha, f, System.currentTimeMillis() + 1000) { layout.add(1, PageRef(nextId(), -1, 0, 595f, 842f)); page(0).strokes.add(line(200f)) }
        open(sha); settle(); assertEquals(emptyList<String>(), texts()); assertEquals(setOf(10, 200), xs()); val n = a.active.s!!.doc.layout.size
        draw(20f); save(); assertEquals(emptyList<String>(), texts()); assertEquals(setOf(10, 20, 200), inFile(f)); assertEquals(n, PDDocument.load(f).use { it.numberOfPages })
    }

    /** „Überschreiben“ einer Fassung vom anderen Gerät: deren Notizen liegen danach unter „Frühere Fassungen“. */
    @Test fun overwrittenVersionIsKeptHere() {
        val (sha, f) = saved("a", 10); elsewhere(sha, f, 9_000_000_000_000) { page(0).strokes.add(line(200f)) }
        draw(20f); save(); ask("Datei woanders geändert"); press("Überschreiben"); until("gespeichert") { inFile(f) == setOf(10, 20) }
        assertTrue("die andere Fassung ist weg", kept(sha, 200))
    }

    /** Xodo hat etwas dazugeschrieben, die App hat es übernommen: „Verwerfen“ nimmt nur zurück, was man hier geschrieben hat. */
    @Test fun discardingKeepsWhatCameFromOutside() {
        val (_, f) = saved("a", 10); foreign(f, "Ink", 300f); a.adoptTargetChanges(); until("übernommen") { xs() == setOf(10, 300) }
        draw(20f); a.close(); ask("Änderungen behalten?"); press("Verwerfen"); ask("verwerfen?"); press("Verwerfen"); settle()
        assertEquals(setOf(10, 300), inFile(f))
    }

    /** Kopie von jemand anderem mit dessen Notizen: gefragt statt nur erwähnt; „Dazunehmen“ löscht nichts, und dessen Datei bleibt, wie sie ist. */
    @Test fun othersNotesAreOffered() {
        for ((name, button, expect) in listOf(Triple("a", "Dazunehmen", setOf(10, 200)), Triple("b", "Meine behalten", setOf(10)))) {
            val (sha, _) = saved(name, 10); close(); val copy = File(dir, "$name von Anna.pdf")
            PdfExporter.export(ctx, store.pdfFile(sha), state(sha, 200), copy, PdfExporter.Options(true, annots = true, saved = 5000)); val hers = copy.readBytes()
            open(copy); ask("andere Notizen"); press(button); until(button) { a.active.s?.let { it.sha == sha && !it.superseded && xs(it.doc) == expect } == true }; settle()
            assertEquals(emptyList<String>(), texts()); assertEquals(expect, xs(store.inkJson(sha))); assertTrue(hers.contentEquals(copy.readBytes())); close()
        }
    }

    /** Kopie, in der das andere Gerät aus dem Stand hier weitergeschrieben hat: eine neuere eigene Fassung – mit dem, was dort gelöscht wurde. */
    @Test fun newerCopyOfMyNotesIsTakenOver() {
        val (sha, f) = saved("a", 10, 11); close(); val copy = File(dir, "vom Tablet.pdf"); f.copyTo(copy)
        elsewhere(sha, copy, 9_000_000_000_000) { page(0).strokes.removeIf { Math.round(it.x(0)) == 11 }; page(0).strokes.add(line(200f)) }
        open(copy); ask("neuere Fassung"); press("Übernehmen"); until("übernommen") { a.active.s?.let { !it.superseded && xs(it.doc) == setOf(10, 200) } == true }; settle()
        assertTrue(a.pdfDirty(sha)); assertTrue(kept(sha, 11)); close()
        // schon übernommen: nicht noch einmal fragen
        open(copy); settle(); assertEquals(emptyList<String>(), texts()); assertEquals(setOf(10, 200), xs())
    }

    /** Ohne Notizen exportierte oder neu gedruckte Fassung: ein eigenes Dokument – nicht das Skript, dessen Notizen dann in diese Datei kämen. */
    @Test fun copyWithoutNotesIsItsOwnDocument() {
        val (sha, f) = saved("a", 10); close(); val flat = File(dir, "zum Weitergeben.pdf")
        PDDocument.load(f).use { d -> d.documentCatalog.cosObject.removeItem(COSName.NAMES); d.save(flat) }
        open(flat); settle(); assertNotEquals(sha, a.active.s!!.sha); assertEquals(TestDocs.uri(File(dir, "a annotiert.pdf")).toString(), store.recent(sha)!!.exportUri)
    }

    /** Am PC mehrmals gespeichert, hier nur geöffnet: jedes Mal übernehmen, nicht „zusammenführen“ und die Datei neu schreiben. */
    @Test fun justReadingDoesNotRewriteTheFile() {
        val (sha, f) = saved("a", 10); close()
        for (k in 1..2) {
            elsewhere(sha, f, System.currentTimeMillis() + 1000 * k) { page(0).strokes.clear(); page(0).strokes.add(line(200f + k)) }
            open(sha); settle(); assertEquals(setOf(200 + k), xs()); assertFalse("Runde $k", a.pdfDirty(sha)); close()
        }
    }
}
