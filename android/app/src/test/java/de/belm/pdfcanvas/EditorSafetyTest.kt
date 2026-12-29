package de.belm.pdfcanvas

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import java.io.File
import java.util.concurrent.CountDownLatch

/** Der echte Editor öffnet, gleicht ab und speichert: nichts wird ungefragt überschrieben, und jede Antwort tut, was auf dem Knopf steht. */
class EditorSafetyTest : EditorRig() {
    /** Zwei Fassungen ohne gemeinsamen Stand: „Diese hier behalten“ speichert wirklich, und die vom Server bleibt hier als frühere Fassung. */
    @Test fun overruledServerNotesStayAsAnEarlierVersion() {
        server(); val sha = cloud("a", 1000, 10); onServer(sha).writeText(state(sha, 200).toJsonText(2000))
        open(sha); ask("Zwei Fassungen"); press("Diese hier behalten"); until("hochgeladen") { xs(onServer(sha).readText()) == setOf(10) }; settle()
        assertEquals(emptyList<String>(), texts()); assertEquals(setOf(10), xs()); assertTrue("Fassung vom Server ist weg", kept(sha, 200)); assertFalse(a.pdfDirty(sha))
        // das andere Gerät weiß damit: seine Fassung wurde bewusst ersetzt
        assertTrue(2000L in NoteMerge.seenIn(onServer(sha).readText())!!)
    }

    /** Server nicht mehr erreichbar, während die Frage steht: es passiert nichts, und beim nächsten Speichern kommt sie wieder. */
    @Test fun overrulingNeedsTheServer() {
        val d = server(); val sha = cloud("b", 1000, 10); onServer(sha).writeText(state(sha, 200).toJsonText(2000))
        open(sha); ask("Zwei Fassungen"); d.cut = { _, _ -> true }; press("Diese hier behalten"); settle()
        d.cut = { _, _ -> false }; assertEquals(setOf(200), xs(onServer(sha).readText())); assertTrue(a.pdfDirty(sha))
        save(); ask("Zwei Fassungen")
    }

    /** Ein Stand steckt im anderen, oder hier liegen nur die Anmerkungen aus der Vorlage: keine zwei Fassungen, keine Frage. */
    @Test fun knownStatesAreNotAClash() {
        server()
        // der Stand auf dem Server ist aus unserem entstanden
        var sha = cloud("a", 1000, 10); onServer(sha).writeText(state(sha, 10, 200).apply { seen.add(1000) }.toJsonText(2000))
        open(sha); until("übernommen") { a.active.s?.let { xs(it.doc) } == setOf(10, 200) || texts().isNotEmpty() }; assertEquals(emptyList<String>(), texts()); close()
        // unserer ist aus dem auf dem Server entstanden
        sha = cloud("b", 3000, 10); store.saveInk(state(sha, 10, 20).apply { seen.add(2000) }.toJsonText(3000), sha); onServer(sha).writeText(state(sha, 10).toJsonText(2000))
        open(sha); until("nachgereicht") { xs(onServer(sha).readText()) == setOf(10, 20) || texts().isNotEmpty() }; assertEquals(emptyList<String>(), texts()); close()
        // nur Anmerkungen aus der Vorlage
        sha = cloud("c", 1000, 50); prefs.edit().putLong("annotsIn_$sha", 1000).commit(); onServer(sha).writeText(state(sha, 50, 200).toJsonText(2000))
        open(sha); until("übernommen") { a.active.s?.let { xs(it.doc) } == setOf(50, 200) || texts().isNotEmpty() }; assertEquals(emptyList<String>(), texts())
    }

    /** Während der Abgleich zusammenführt, kommt noch etwas dazu (Foto aus der Kamera, Rückgängig über die Leiste): es bleibt. */
    @Test fun whatHappensDuringAMergeIsKept() {
        val d = server(); val sha = cloud("a", 1000, 10, 11); val base = store.inkJson(sha)!!; NoteMerge.saveBase(ctx, sha, base)
        Nextcloud.setLink(ctx, sha, Nextcloud.link(ctx, sha)!!.apply { syncedAt = 1000; inkEtag = "alt" })
        store.saveInk(state(sha, 10, 11, 20).apply { seen.add(1000) }.toJsonText(1500), sha); onServer(sha).writeText(state(sha, 10, 11, 200).apply { seen.add(1000) }.toJsonText(2000))
        val gate = CountDownLatch(1); var n = 0; d.cut = { m, p -> if (m == "GET" && p.endsWith("$sha.json") && ++n == 2) gate.await(); false }
        open(sha); until("Zusammenführen") { a.active.s?.superseded == true }; val old = a.active.s!!
        old.doc.page(0).strokes.removeIf { Math.round(it.x(0)) == 11 }; draw(30f); gate.countDown()
        until("neu geladen") { a.active.s.let { it != null && it !== old } }; assertEquals(setOf(10, 20, 30, 200), xs()); settle(); assertEquals(setOf(10, 20, 30, 200), xs(store.inkJson(sha)))
    }

    /** Tab gewechselt und zurück, während noch zusammengeführt wird: der wieder geöffnete Stand überschreibt das Ergebnis nicht. */
    @Test fun switchingTabsDuringAMergeLosesNothing() {
        val d = server(); val other = cloud("b", 1000, 50); val sha = cloud("a", 1000, 10); NoteMerge.saveBase(ctx, sha, store.inkJson(sha)!!)
        Nextcloud.setLink(ctx, sha, Nextcloud.link(ctx, sha)!!.apply { syncedAt = 1000; inkEtag = "alt" })
        store.saveInk(state(sha, 10, 20).apply { seen.add(1000) }.toJsonText(1500), sha); onServer(sha).writeText(state(sha, 10, 200).apply { seen.add(1000) }.toJsonText(2000))
        val gate = CountDownLatch(1); var n = 0; d.cut = { m, p -> if (m == "GET" && p.endsWith("$sha.json") && ++n == 2) gate.await(); false }
        open(sha); until("Zusammenführen") { a.active.s?.superseded == true }
        a.open(a.active, sha = other); until("anderes Skript") { a.active.s?.sha == other }; a.open(a.active, sha = sha); until("wieder da") { a.active.s?.sha == sha }
        gate.countDown(); settle(); draw(30f); save(); until("hochgeladen") { 30 in xs(onServer(sha).readText()) }; settle()
        until("alles da") { xs(onServer(sha).readText()) == setOf(10, 20, 30, 200) }; assertEquals(setOf(10, 20, 30, 200), xs(store.inkJson(sha)))
    }

    /** Editor geschlossen und dasselbe Skript gleich wieder geöffnet, während noch zusammengeführt wird: der alte Editor schreibt dem neuen nichts mehr unter. */
    @Test fun closingDuringAMergeLosesNothing() {
        val d = server(); val sha = cloud("a", 1000, 10); NoteMerge.saveBase(ctx, sha, store.inkJson(sha)!!)
        Nextcloud.setLink(ctx, sha, Nextcloud.link(ctx, sha)!!.apply { syncedAt = 1000; inkEtag = "alt" })
        store.saveInk(state(sha, 10, 20).apply { seen.add(1000) }.toJsonText(1500), sha); onServer(sha).writeText(state(sha, 10, 200).apply { seen.add(1000) }.toJsonText(2000))
        val old = CountDownLatch(1); val new = CountDownLatch(1); var n = 0
        d.cut = { m, p -> if (m == "GET" && p.endsWith("$sha.json")) when (++n) { 2 -> old.await(); 3 -> new.await() }; false }
        // (ein Foto kommt noch aus der Kamera, dann zu)
        open(sha); until("Zusammenführen") { a.active.s?.superseded == true }; draw(40f); a.finish()
        open(sha); old.countDown(); a.io.submit {}.get(); idle(); new.countDown(); settle(); assertTrue(kept(sha, 40))
        until("abgeglichen") { a.active.s?.superseded == false && !d.busy }; draw(30f); save(); until("hochgeladen") { 30 in xs(onServer(sha).readText()) }; settle()
        until("alles da") { xs(onServer(sha).readText()) == setOf(10, 20, 30, 200) }; assertEquals(setOf(10, 20, 30, 200), xs(store.inkJson(sha)))
    }

    /** Server weg, während zusammengeführt werden soll: es geht mit dem eigenen Stand weiter, und was man dann schreibt, wird gesichert. */
    @Test fun afterAFailedMergeWritingGoesOn() {
        val d = server(); val sha = cloud("a", 1000, 10); onServer(sha).writeText(state(sha, 200).toJsonText(2000))
        open(sha); ask("Zwei Fassungen"); d.cut = { _, _ -> true }; press("Zusammenführen"); until("aufgegeben") { a.active.s!!.let { !it.superseded && !a.active.view.inputLocked } && shown().isEmpty() && !d.busy }
        draw(20f); a.saveInk(a.active.s!!); settle(); assertEquals(setOf(10, 20), xs(store.inkJson(sha)))
    }

    /** Während eine Frage offen steht, lädt der Abgleich das Dokument neu: die Antwort gilt trotzdem. */
    @Test fun answersApplyToTheReloadedDocument() {
        val (sha, f) = saved("a", 10); elsewhere(sha, f, 9_000_000_000_000) { page(0).strokes.add(line(200f)) }
        draw(20f); save(); ask("Datei woanders geändert"); a.saveInk(a.active.s!!); settle(); a.reload(a.active); until("neu geladen") { a.active.s != null }
        press("Übernehmen und speichern"); until("gespeichert") { inFile(f) == setOf(10, 20, 200) }; close()
        val (sha2, g) = saved("b", 10); elsewhere(sha2, g, 9_000_000_000_000) { page(0).strokes.add(line(200f)) }
        draw(20f); save(); ask("Datei woanders geändert"); a.saveInk(a.active.s!!); settle(); a.active.s!!.superseded = true; a.reload(a.active); until("neu geladen") { a.active.s != null }
        // (beim Neuladen kamen die Striche aus der Datei schon dazu)
        press("Überschreiben"); until("gespeichert") { inFile(g) == setOf(10, 20, 200) }; settle(); assertFalse(a.pdfDirty(sha2))
    }

    /** Beim Verlassen auf „Speichern“ getippt, die Datei hat aber jemand anders geändert: erst die Frage. Weggewischt hält sie niemanden fest. */
    @Test fun leavingAsksAboutAFileChangedElsewhere() {
        val (sha, f) = saved("a", 10); foreign(f, "Ink"); val theirs = f.readBytes(); draw(20f)
        a.close(); settle(); press("Speichern"); settle(); assertFalse("ohne Frage geschlossen", a.isFinishing); ask("Datei woanders geändert")
        shown().last().dismiss(); a.close(); settle(); press("Speichern"); settle(); assertTrue(a.isFinishing); onlyTold()
        assertTrue(theirs.contentEquals(f.readBytes())); assertTrue(a.pdfDirty(sha))
    }

    /** Antwort gegeben: gespeichert, und beim nächsten Verlassen wird nicht noch einmal gefragt. */
    @Test fun leavingAfterTheAnswerIsQuiet() {
        val (_, f) = saved("a", 10); foreign(f, "Ink"); draw(20f); a.close(); settle(); press("Speichern"); settle(); press("Übernehmen und speichern")
        until("gespeichert") { inFile(f) == setOf(10, 20, 300) }; settle(); a.close(); settle(); assertEquals(emptyList<String>(), texts()); assertTrue(a.isFinishing)
    }

    /** Kommt „woanders geändert“ erst, wenn der Editor schon zugeht: ein Hinweis statt einer Frage im sterbenden Fenster – die kommt beim nächsten Öffnen von selbst. */
    @Test fun aLateQuestionComesWithTheNextOpening() {
        val (sha, f) = saved("a", 10); foreign(f, "Stamp"); draw(20f)
        a.runExport(a.active.s!!, quiet = true); close(); onlyTold(); assertTrue(a.saveBlocked(sha))
        open(sha); ask("Fremde Kommentare in der PDF")
        // der Punkt am Menü sagt „wartet“, nicht mehr „speichert …“
        assertEquals(Ui.WARN, a.menuPane().label.badge)
    }

    /** Tab gewechselt, bevor die Antwort da ist: dasselbe – gefragt wird, wenn der Tab wieder offen ist. */
    @Test fun aClosedTabAsksWhenItIsBack() {
        val b = store.importFile(pdf(File(dir, "b.pdf"))); val (sha, f) = saved("a", 10); foreign(f, "Stamp"); draw(20f)
        a.open(a.active, sha = b); until("anderes Skript") { a.active.s?.sha == b }; settle(); onlyTold()
        a.open(a.active, sha = sha); ask("Fremde Kommentare in der PDF")
    }

    /** Datei nur nicht erreichbar (Hörsaal ohne Netz): nicht bei jedem Öffnen wieder fragen – bewusst gespeichert schon. */
    @Test fun anUnreachableFileIsNotAskedAboutAtEveryOpening() {
        val (sha, _) = saved("a", 10); draw(20f); a.saveInk(a.active.s!!); settle(); close()
        a.setPdfDirty(sha, true); a.setSaveBlocked(sha, true, lost = true); open(sha); var asked = false; a.exporting.let { asked = sha in it }; settle(); assertFalse("gleich beim Öffnen versucht", asked)
        assertEquals(emptyList<String>(), texts()); assertTrue(a.saveBlocked(sha)); save(); assertFalse(a.saveBlocked(sha))
    }

    /** Beim Server kommt „zwei Fassungen“ erst, wenn der Editor schon zugeht: Hinweis, und beim nächsten Öffnen die Frage. */
    @Test fun aLateClashOnTheServerIsTold() {
        val d = server(); val sha = cloud("s", 1000, 10); open(sha); settle(); onServer(sha).writeText(state(sha, 200).toJsonText(2000))
        a.runExport(a.active.s!!, quiet = true); close(); onlyTold(); assertEquals(setOf(200), xs(onServer(sha).readText())); assertTrue(a.pdfDirty(sha))
        // bis dahin sagt die Bibliothek „wartet auf dich“, nicht „PDF folgt“; beantwortet ist es wieder normal
        // (Abgleich und Nachholen finden beide denselben Konflikt: eine Frage, nicht zwei übereinander)
        assertTrue(a.saveBlocked(sha)); open(sha); ask("Zwei Fassungen"); repeat(3) { until("ruhig") { !d.busy }; Thread.sleep(60); settle() }; assertEquals(1, shown().size)
        press("Zusammenführen"); until("zusammengeführt") { xs() == setOf(10, 200) }; assertFalse(a.saveBlocked(sha))
    }

    /** Ein anderes Programm hat die PDF auf dem Server ganz ersetzt (nichts zum Übernehmen): auch wer immer nur „Zurück“ tippt, wird beim nächsten Öffnen gefragt. */
    @Test fun aReplacedServerPdfIsAskedAboutWithTheNextOpening() {
        val d = server(); val sha = cloud("a", 1000, 10); open(sha); settle(); save(); val f = File(d.root, "a.pdf"); until("oben") { inFile(f) == setOf(10) }
        pdf(f); val theirs = f.readBytes(); draw(20f); a.runExport(a.active.s!!, quiet = true); close(); onlyTold(); assertTrue(theirs.contentEquals(f.readBytes()))
        open(sha); ask("Die PDF wurde außerhalb der App geändert"); assertTrue(theirs.contentEquals(f.readBytes()))
        press("Diese hier behalten"); ask("lässt sich nicht übernehmen"); assertTrue(theirs.contentEquals(f.readBytes()))
        press("Überschreiben"); until("oben") { inFile(f) == setOf(10, 20) }; settle(); assertFalse(a.saveBlocked(sha)); assertFalse(a.pdfDirty(sha))
        // dasselbe mit gewechseltem Tab: der Hinweis, und zurück im Tab die Frage
        val b = store.importFile(pdf(File(dir, "b.pdf"))); pdf(f); draw(30f); a.open(a.active, sha = b); until("anderes Skript") { a.active.s?.sha == b }; settle(); onlyTold()
        a.open(a.active, sha = sha); ask("Die PDF wurde außerhalb der App geändert")
    }

    /** Auf dem Server liegt inzwischen eine ganz andere PDF (z. B. eine neue Fassung des Skripts): keine Antwort ersetzt sie nebenbei. Erst steht da, was los ist, und Vorschlag ist die Kopie daneben. */
    @Test fun aDifferentPdfOnTheServerIsNeverReplacedInPassing() {
        val d = server(); val sha = cloud("a", 1000, 10); open(sha); settle(); save(); val f = File(d.root, "a.pdf"); until("oben") { inFile(f) == setOf(10) }
        pdf(File(dir, "neu.pdf")).copyTo(f, overwrite = true); val theirs = f.readBytes(); draw(20f)
        for (answer in listOf("Übernehmen und speichern", "Diese hier behalten")) {
            save(); ask("Die PDF wurde außerhalb der App geändert"); press(answer); ask("lässt sich nicht übernehmen"); settle()
            assertTrue(answer, theirs.contentEquals(f.readBytes())); assertEquals(answer, listOf("Als Kopie daneben", "Die vom Server öffnen", "Überschreiben"), texts().takeLast(3)); shown().last().dismiss()
        }
        save(); press("Diese hier behalten"); ask("lässt sich nicht übernehmen"); press("Als Kopie daneben"); until("Kopie") { inFile(File(d.root, "a annotiert.pdf")) == setOf(10, 20) }; settle()
        assertTrue(theirs.contentEquals(f.readBytes())); assertEquals(emptyList<String>(), texts()); assertFalse(a.saveBlocked(sha)); assertFalse(a.pdfDirty(sha))
        // auch unter dem Namen der Kopie liegt etwas anderes: einen dritten Namen gibt es nicht, Vorschlag ist dann das Öffnen
        pdf(File(dir, "neu2.pdf")).copyTo(File(d.root, "a annotiert.pdf"), overwrite = true); draw(30f); save(); press("Diese hier behalten"); ask("lässt sich nicht übernehmen")
        assertEquals(listOf("Die vom Server öffnen", "Überschreiben"), texts().takeLast(2))
    }

    /** „Die vom Server öffnen“: meine Notizen bleiben in der App, in keiner PDF. Die Bibliothek sagt dann dasselbe wie der Editor, nicht „gespeichert“. */
    @Test fun openingTheServersPdfLeavesMineInTheApp() {
        val d = server(); val sha = cloud("a", 1000, 10); open(sha); settle(); save(); val f = File(d.root, "a.pdf"); until("oben") { inFile(f) == setOf(10) }
        val lib = Robolectric.buildActivity(LibraryActivity::class.java).setup().get()
        fun row() = LibraryActivity::class.java.getDeclaredMethod("meta", Store.Recent::class.java).apply { isAccessible = true }.invoke(lib, store.recent(sha)!!).toString()
        assertTrue(row(), "● gespeichert" in row())
        pdf(File(dir, "neu.pdf")).copyTo(f, overwrite = true); draw(20f); save(); press("Übernehmen und speichern"); ask("lässt sich nicht übernehmen"); press("Die vom Server öffnen")
        until("andere offen") { a.active.s?.sha == store.shaOf(f) }; settle(); assertEquals(setOf(10, 20), xs(store.inkJson(sha)!!)); assertTrue(row(), "● nur in der App" in row())
    }

    /** „Überschreiben“ gilt genau der PDF, um die es in der Frage ging. */
    @Test fun overwritingOnTheServerIsAgreedForThatPdfOnly() {
        val d = server(); val sha = cloud("a", 1000, 10); open(sha); settle(); save(); val f = File(d.root, "a.pdf"); until("oben") { inFile(f) == setOf(10) }
        pdf(File(dir, "neu.pdf")).copyTo(f, overwrite = true); draw(20f); save(); press("Übernehmen und speichern"); ask("lässt sich nicht übernehmen")
        pdf(File(dir, "neu2.pdf")).copyTo(f, overwrite = true); val theirs = f.readBytes(); press("Überschreiben"); settle(); ask("lässt sich nicht übernehmen"); assertTrue(theirs.contentEquals(f.readBytes()))
        press("Überschreiben"); until("gespeichert") { inFile(f) == setOf(10, 20) }; settle(); assertEquals(emptyList<String>(), texts()); assertFalse(a.saveBlocked(sha))
    }

    /** Editor geht zu, während fremde Striche eingelesen werden, und das Skript ist gleich wieder offen: „übernommen“ gilt nur, was der neue Editor auch hat. */
    @Test fun closingWhileForeignStrokesComeInLosesNothing() {
        val (sha, f) = saved("a", 10); foreign(f, "Ink"); a.adoptTargetChanges(); a.finish(); settle()
        open(sha); settle(); assertEquals(setOf(10, 300), xs()); draw(20f); save(); assertEquals(setOf(10, 20, 300), inFile(f))
    }
    @Test fun closingWhileForeignStrokesComeFromTheServerLosesNothing() {
        val d = server(); val sha = cloud("a", 1000, 10); open(sha); settle(); save(); val f = File(d.root, "a.pdf"); until("oben") { inFile(f) == setOf(10) }; close()
        foreign(f, "Ink"); val gate = CountDownLatch(1); d.cut = { m, p -> if (m == "GET" && p.endsWith("a.pdf")) gate.await(); false }
        open(sha); a.finish(); gate.countDown(); settle()
        open(sha); settle(); until("übernommen") { xs() == setOf(10, 300) }; draw(20f); save(); until("oben") { inFile(f) == setOf(10, 20, 300) }
    }

    /** „Übernehmen und speichern“ getippt und hinaus, bevor die Datei gelesen ist: nichts gilt als übernommen, beim nächsten Öffnen geht es weiter. */
    @Test fun leavingDuringTakeOverLosesNothing() {
        val (sha, f) = saved("a", 10); elsewhere(sha, f, 9_000_000_000_000) { page(0).strokes.add(line(200f)) }; draw(20f); save(); ask("Datei woanders geändert"); a.saveInk(a.active.s!!); settle()
        press("Übernehmen und speichern"); a.finish(); settle(); assertEquals(emptyList<String>(), texts())
        open(sha); until("alles da") { xs() == setOf(10, 20, 200) }; settle(); save(); until("gespeichert") { inFile(f) == setOf(10, 20, 200) }
    }

    /** Der Abgleich vom Öffnen meldet „zwei Fassungen“ erst, wenn der Editor schon zugeht: keine Frage, die gleich wieder verschwindet. */
    @Test fun aLateSyncAsksWithTheNextOpening() {
        val d = server(); val sha = cloud("s", 1000, 10); onServer(sha).writeText(state(sha, 200).toJsonText(2000)); prefs.edit().remove("pdfDirty_$sha").commit()
        val gate = CountDownLatch(1); d.cut = { m, p -> if (m == "GET" && p.endsWith("$sha.json")) gate.await(); false }
        open(sha); a.finish(); gate.countDown(); until("abgeglichen") { !d.busy }; Thread.sleep(200); settle(); assertEquals(emptyList<String>(), texts())
        open(sha); ask("Zwei Fassungen")
    }

    /** Was wartete, hat sich beim Öffnen erledigt (Änderung übernommen): ohne Frage nachgeholt. */
    @Test fun whatWaitedIsSavedOnOpening() {
        val (sha, f) = saved("a", 10); foreign(f, "Ink"); draw(20f); a.runExport(a.active.s!!, quiet = true); close(); assertTrue(a.saveBlocked(sha))
        open(sha); until("nachgeholt") { inFile(f) == setOf(10, 20, 300) }; settle(); assertEquals(emptyList<String>(), texts()); assertFalse(a.saveBlocked(sha)); assertFalse(a.pdfDirty(sha))
    }

    /** Entferntes Dokument wieder geöffnet und beschrieben: die alten Notizen kommen auf Wunsch dazu, statt im Papierkorb zu verfallen. */
    @Test fun trashOffersToAddTheOldNotes() {
        val sha = store.importFile(pdf(File(dir, "a.pdf"))); store.saveInk(state(sha, 10).toJsonText(1000), sha); store.touchRecent("content://x/a.pdf", "a.pdf", sha); store.forget(sha)
        store.importFile(File(dir, "a.pdf")); store.saveInk(state(sha, 20).toJsonText(2000), sha); store.touchRecent("content://x/a.pdf", "a.pdf", sha)
        val lib = Robolectric.buildActivity(LibraryActivity::class.java).setup().get(); val card = LinearLayout(lib)
        fun row() { card.removeAllViews(); LibraryActivity::class.java.getDeclaredMethod("buildTrash", LinearLayout::class.java, Function0::class.java).apply { isAccessible = true }.invoke(lib, card, {})
            all(card).first { it is TextView && it.text.toString() == "a" }.let { b -> generateSequence(b) { it.parent as? View }.first { it.hasOnClickListeners() } }.performClick(); idle() }
        row(); press("Wiederherstellen"); ask("neue Notizen"); press("Abbrechen"); assertEquals(setOf(20), xs(store.inkJson(sha))); assertEquals(1, store.trashed().size)
        row(); press("Wiederherstellen"); press("Dazunehmen"); until("wiederhergestellt") { store.trashed().isEmpty() }; assertEquals(setOf(10, 20), xs(store.inkJson(sha)))
    }
}
