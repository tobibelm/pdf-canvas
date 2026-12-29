package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Dav
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.NcSecrets
import de.belm.pdfcanvas.Nextcloud
import de.belm.pdfcanvas.NoteMerge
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
import java.awt.Container
import java.io.File
import java.nio.file.Files
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Speichern im Fenster, bei dem man gefragt werden muss: nichts wird ungefragt überschrieben, und jede Antwort tut, was auf dem Knopf steht. */
class StorageTest {
    private val tmp = Files.createTempDirectory("ablage").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private val store = Store(ctx)
    private val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
    private val w = ui { setupLook(false); MainWindow(ctx, store).apply { setSize(1200, 900); pack(); setSize(1200, 900); validate() } }
    private var dav: Dav? = null

    // ---------------------------------------------------------------- Helfer

    /** Der Reihe nach zu drückende Knöpfe („Datei“ bestätigt den Vorschlag im Dateidialog); [asked]: die Texte der Fragen dazu, samt Vorgabe in [Klammern]. */
    private val todo = ArrayDeque<String>()
    private val asked = ArrayList<String>()
    private inline fun <reified C> all(c: Container): List<C> = tree(c).filterIsInstance<C>()
    private fun tree(c: Container): List<java.awt.Component> = c.components.flatMap { listOf(it) + if (it is Container) tree(it) else emptyList() }
    private var waiting = 0
    /** Vor dem Knopf noch etwas im Fenster auswählen. */
    private var choose: (JDialog) -> Unit = {}
    private val clicker = Timer(40) {
        val d = java.awt.Window.getWindows().filterIsInstance<JDialog>().lastOrNull { it.isShowing }
        if (d == null) { waiting = 0; return@Timer }
        val next = todo.firstOrNull(); val fc = all<JFileChooser>(d).firstOrNull()
        val b = all<JButton>(d).firstOrNull { it.text == next && it.isEnabled }
        when {
            next == "Datei" && fc != null -> { todo.removeFirst(); asked += "Datei: " + fc.selectedFile.name; waiting = 0; fc.approveSelection() }
            fc == null && b != null -> { choose(d); todo.removeFirst(); asked += all<JLabel>(d).joinToString(" ") { it.text.orEmpty() }.trim() + " [" + d.rootPane.defaultButton?.text + "]"; waiting = 0; b.doClick() }
            // eine Frage, mit der niemand rechnet: schließen und festhalten, statt zu hängen („Verbinde …“ ohne Knöpfe ist keine)
            all<JButton>(d).any { !it.text.isNullOrEmpty() } && ++waiting > 150 -> { asked += "UNERWARTET: " + all<JLabel>(d).joinToString(" ") { it.text.orEmpty() } + all<JButton>(d).map { it.text }; d.dispose(); waiting = 0 }
        }
    }.apply { isCoalesce = false; start() }   // (auch, während ein Klick gerade die nächste Frage geöffnet hat)
    /** [g] ausführen und die Fragen dabei beantworten; genau diese Fragen, keine andere. Liefert ihre Texte. */
    private fun answering(vararg buttons: String, g: () -> Unit): List<String> {
        ui { asked.clear(); todo.clear(); todo.addAll(buttons) }
        ui(g); flush()
        return ui { assertEquals(emptyList(), todo.toList(), "nicht gefragt; gefragt wurde: $asked"); assertEquals(buttons.size, asked.size, "$asked"); asked.toList() }
    }
    /** Hintergrund-Abgleich und danach eingereihte Fragen abwarten. */
    private fun flush() = repeat(3) {
        w.cloudIo.submit { }.get(); ui { }
        while (ui { java.awt.Window.getWindows().any { it is JDialog && it.isShowing } }) Thread.sleep(20)
    }

    @AfterTest fun end() { ui { todo.clear(); w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() }; clicker.stop(); dav?.stop() }

    private fun pdf(name: String, pages: Int = 2, note: Boolean = false) = File(tmp, name).also { f ->
        f.parentFile.mkdirs(); PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; if (note) foreignInk(d, 50f); d.save(f) }
    }
    /** Ein Strich, wie ihn Xodo in die PDF schreibt. */
    private fun foreignInk(d: PDDocument, x: Float) {
        val a = PDAnnotationMarkup().apply { cosObject.setName(COSName.SUBTYPE, "Ink"); rectangle = PDRectangle(x - 2, 600f, 60f, 40f); annotationName = "xodo-$x" }
        val pts = COSArray().apply { listOf(x, 610f, x + 30, 620f, x + 50, 630f).forEach { add(COSFloat(it)) } }
        a.cosObject.setItem(COSName.getPDFName("InkList"), COSArray().apply { add(pts) }); d.getPage(0).annotations = d.getPage(0).annotations + a
    }
    private fun foreignEdit(f: File, x: Float) { val t = File(tmp, "fremd.tmp"); PDDocument.load(f).use { foreignInk(it, x); it.save(t) }; t.copyTo(f, overwrite = true); t.delete() }
    private fun line(x: Float) = Stroke(Tool.PEN, 0xFF0D33BF.toInt()).apply { add(x, 100f, 1.4f); add(x + 40f, 120f, 1.4f) }
    private fun xs(s: DocSession) = s.doc.page(s.doc.layout[0].id).strokes.map { Math.round(it.x(0)) }.toSet()
    private fun xs() = xs(w.cur!!.session)
    private fun draw(x: Float) = ui { val d = w.cur!!; d.session.doc.page(d.session.doc.layout[0].id).strokes.add(line(x)); d.changed() }
    private fun save(): Boolean = w.cur!!.savePdf()
    /** Auf einem anderen Gerät öffnen, [f] ändern, in dieselbe Datei speichern. */
    private fun other(who: String, f: File, x: Float) { val c = Context(File(tmp, who)); DocSession.open(c, Store(c), f).apply { doc.page(doc.layout[0].id).strokes.add(line(x)); savePdf(); store.touchRecent(uri, f.name, sha); close() }; Thread.sleep(5) }
    /** Was in der Datei steht (ein Gerät, das sie noch nie gesehen hat). */
    private fun inFile(f: File) = Context(File(tmp, "neu" + System.nanoTime())).let { c -> DocSession.open(c, Store(c), f).let { s -> xs(s).also { s.close() } } }
    /** Eigenes Dokument: geöffnet, beschrieben, in die Datei selbst gespeichert. */
    private fun mine(name: String, x: Float = 10f): File { val f = pdf(name); ui { w.open(f) }; draw(x); answering("Original überschreiben") { save() }; return f }

    // ---------------------------------------------------------------- Dateien

    /** „Daneben speichern“, aber „… annotiert.pdf“ gibt es schon: eine andere PDF bleibt unberührt, Notizen vom Tablet darin kommen nur auf Wunsch dazu. */
    @Test fun savingBesideNeverMixesOrReplacesUnasked() {
        val f = pdf("a.pdf"); val stranger = pdf("a annotiert.pdf", 5).readBytes()
        ui { w.open(f) }; draw(10f)
        assertTrue("a annotiert (2).pdf" in answering("Daneben speichern") { save() }.single(), "$asked")
        assertTrue(stranger.contentEquals(File(tmp, "a annotiert.pdf").readBytes())); assertEquals(setOf(10), inFile(File(tmp, "a annotiert (2).pdf")))

        for ((name, button, expect) in listOf(Triple("b", "Zusammenführen", setOf(10, 200)), Triple("c", "Anderer Name", setOf(200)))) {
            val g = pdf("$name.pdf", 3 + name[0].code % 7); val copy = File(tmp, "$name annotiert.pdf").also { g.copyTo(it) }; other("tablet", copy, 200f)
            ui { w.open(g) }; draw(10f)
            val texts = answering("Daneben speichern", button) { save() }
            assertTrue("$name annotiert.pdf" in texts[1] && texts[1].endsWith("[Zusammenführen]"), "$texts")
            assertEquals(expect, inFile(copy)); if (button == "Anderer Name") assertEquals(setOf(10), inFile(File(tmp, "$name annotiert (2).pdf")))
            // ab dann ohne Frage
            draw(20f); answering { save() }
        }
    }

    /** PDF mit fremden Notizen, „Meine behalten“: vor dem Ersetzen steht da, dass sie dort verschwinden – und sie bleiben unter „Frühere Fassungen“. */
    @Test fun replacingOthersNotesIsSaidAndKeptHere() {
        val f = pdf("a.pdf"); val anna = File(tmp, "Anna.pdf").also { f.copyTo(it) }; other("anna", anna, 200f)
        ui { w.open(f) }; draw(10f); answering("Daneben speichern") { save() }; ui { w.closeDoc() }; prefs.edit().remove("pcTarget_" + store.recents().first().sha).commit()
        answering("Meine behalten") { w.open(anna) }; assertEquals(setOf(10), xs())
        val text = answering("Andere Notizen ersetzen") { save() }.single()
        assertTrue("Anna.pdf" in text && text.endsWith("[Daneben speichern]"), text)
        assertEquals(setOf(10), inFile(anna)); assertTrue(store.versions(w.cur!!.session.sha).any { "\"p\":[200" in it.second.readText() })
        // jetzt ist es die eigene Datei: kein zweites Mal fragen
        ui { w.closeDoc() }; answering { w.open(anna) }; draw(20f); answering { save() }; assertEquals(setOf(10, 20), inFile(anna))
    }

    /** Ein anderes Programm fügt in die gespeicherte PDF eine Seite ein; die Notizen von hier passen danach nicht mehr dazu. */
    private fun addPage(f: File): ByteArray { val t = File(tmp, "umbau.tmp"); PDDocument.load(f).use { it.pages.insertAfter(PDPage(), it.getPage(0)); it.save(t) }; t.copyTo(f, overwrite = true); t.delete(); return f.readBytes() }

    /** Woanders umgebaut: beim Öffnen einmal gefragt, welche Fassung man will – in der eigenen fehlt die neue Seite, und das sah man bisher nirgends. */
    @Test fun aRebuiltFileIsAskedAboutOnceWhenOpening() {
        val f = mine("a.pdf"); ui { w.closeDoc() }; val theirs = addPage(f)
        assertTrue("Seiten geändert" in answering("Meine behalten") { w.open(f) }.single(), "$asked"); assertEquals(setOf(10), xs()); assertEquals(2, w.cur!!.view.pageCount)
        ui { w.closeDoc() }; answering { w.open(f) }; assertEquals(setOf(10), xs())
        draw(20f); assertTrue(answering("Abbrechen") { assertFalse(save()) }.single().endsWith("[Als Kopie speichern]"), "$asked"); assertTrue(theirs.contentEquals(f.readBytes()))
        answering("Überschreiben") { assertTrue(save()) }; assertEquals(setOf(10, 20), inFile(f)); ui { w.closeDoc() }; answering { w.open(f) }
    }

    /** „Fassung aus dem anderen Programm öffnen“: ab dann ein eigenes Dokument mit dessen Seiten; das Skript mit den Notizen bleibt in der Bibliothek. */
    @Test fun theRebuiltVersionBecomesItsOwnDocument() {
        val f = mine("a.pdf"); val sha = w.cur!!.session.sha; ui { w.closeDoc() }; val theirs = addPage(f)
        answering("Fassung aus dem anderen Programm öffnen") { w.open(f) }; assertEquals(1, w.docs.size); assertEquals(3, w.cur!!.view.pageCount); assertFalse(sha == w.cur!!.session.sha)
        assertTrue("Notizen liegt noch in der Bibliothek" in w.cur!!.status, w.cur!!.status); assertTrue(theirs.contentEquals(f.readBytes())); assertEquals("a (meine Fassung).pdf", store.recent(sha)!!.name)
        ui { w.closeDoc() }; answering { w.open(f) }; assertEquals(3, w.cur!!.view.pageCount); draw(30f); answering("Original überschreiben") { assertTrue(save()) }; assertEquals(3, PDDocument.load(f).use { it.numberOfPages })
        ui { w.closeDoc() }; answering { w.open(f) }; assertEquals(3, w.cur!!.view.pageCount); ui { w.closeDoc() }
        // die alte Kachel führt weiter zu den Notizen
        assertTrue("andere PDF als bisher" in answering("Abbrechen") { w.openRecent(store.recent(sha)!!) }.single(), "$asked"); assertEquals(setOf(10), store.loadInk(sha, 2).page(0).strokes.map { Math.round(it.x(0)) }.toSet())
    }

    /** Auf dem Server umgebaut: dieselbe eine Frage, und beide Antworten tun, was sie sagen. */
    @Test fun aRebuiltPdfOnTheServerIsAskedAbout() {
        server(); val f = pdf("server/a.pdf"); answering { openCloud("a.pdf") }; val sha = w.cur!!.session.sha; draw(10f); answering("Original überschreiben") { assertTrue(save()) }; ui { w.closeDoc() }; val theirs = addPage(f)
        answering("Meine behalten") { openCloud("a.pdf") }; assertEquals(setOf(10), xs()); ui { w.closeDoc() }; answering { openCloud("a.pdf") }; ui { w.closeDoc() }
        assertTrue(theirs.contentEquals(f.readBytes())); addPage(f)
        answering("Fassung aus dem anderen Programm öffnen") { openCloud("a.pdf") }; assertEquals(4, w.cur!!.view.pageCount); assertFalse(sha == w.cur!!.session.sha)
        draw(30f); answering("Original überschreiben") { assertTrue(save()) }; ui { w.closeDoc() }; answering { openCloud("a.pdf") }; assertEquals(4, w.cur!!.view.pageCount)
    }

    /** Umgebaute Kopie an einem anderen Ort: man sieht, was man geöffnet hat, und das eigene Skript geht das nichts an. */
    @Test fun aRebuiltCopyOpensAsItself() {
        val f = mine("a.pdf"); val sha = w.cur!!.session.sha; ui { w.closeDoc() }; val copy = File(tmp, "zurück/a.pdf").also { it.parentFile.mkdirs(); f.copyTo(it) }; val theirs = addPage(copy)
        for (again in 1..2) { answering { w.open(copy) }; assertEquals(3, w.cur!!.view.pageCount); assertFalse(sha == w.cur!!.session.sha); ui { w.closeDoc() } }
        assertTrue(theirs.contentEquals(copy.readBytes())); assertEquals("file:" + f.path, store.recent(sha)!!.uri); answering { w.open(f) }; assertEquals(setOf(10), xs())
    }

    /** Vom Tablet in einem anderen Ordner weitergeschrieben: „Übernehmen“ ist die Vorgabe, danach ist diese Datei die eigene. */
    @Test fun newerVersionOfMyNotesIsTakenOver() {
        val f = mine("a.pdf"); draw(11f); answering { save() }; ui { w.closeDoc() }
        val g = File(tmp, "sync/a.pdf").also { it.parentFile.mkdirs(); f.copyTo(it) }; val c = Context(File(tmp, "tablet"))
        DocSession.open(c, Store(c), g).apply { doc.page(0).strokes.removeIf { it.x(0) == 11f }; doc.page(0).strokes.add(line(200f)); savePdf(); close() }
        val old = f.readBytes()
        assertTrue(answering("Übernehmen") { w.open(g) }.single().endsWith("[Übernehmen]"), "$asked")
        assertEquals(setOf(10, 200), xs()); assertEquals("file:" + g.path, store.recents().first().uri)
        draw(20f); answering { save() }; assertEquals(setOf(10, 20, 200), inFile(g)); assertTrue(old.contentEquals(f.readBytes()))
    }

    /** Die Datei ist während der Arbeit verschwunden (umbenannt, Stick weg): fragen statt sie am alten Ort neu anzulegen. */
    @Test fun vanishedFileIsAskedAbout() {
        val f = mine("a.pdf"); val moved = File(tmp, "umbenannt.pdf"); assertTrue(f.renameTo(moved), "umbenennen"); draw(20f)
        assertTrue("a.pdf" in answering("Abbrechen") { assertFalse(save(), "gespeichert") }.single(), "$asked"); assertFalse(f.exists())
        answering("Hier neu anlegen") { assertTrue(save(), "nicht neu angelegt: " + w.cur!!.status) }; assertEquals(setOf(10, 20), inFile(f)); assertEquals(setOf(10), inFile(moved))
        assertTrue(f.delete()); draw(30f)
        assertEquals("Datei: a.pdf", answering("Speichern unter …", "Datei") { assertTrue(save(), "nicht woanders gespeichert: " + w.cur!!.status) }[1]); assertEquals(setOf(10, 20, 30), inFile(f))
    }

    /** Die Datei wurde durch etwas Fremdes ersetzt, „Als Kopie speichern“: ab dann gehört das Dokument zur Kopie, und es wird nicht jedes Mal wieder gefragt. */
    @Test fun savedCopyIsTheFileFromThenOn() {
        val f = mine("a.pdf"); pdf("a.pdf", 7); val foreign = f.readBytes(); draw(20f)
        val texts = answering("Als Kopie speichern", "Datei") { assertTrue(save()) }; val copy = File(tmp, texts[1].removePrefix("Datei: "))
        assertEquals("a (Kopie).pdf", copy.name); assertEquals(setOf(10, 20), inFile(copy))
        assertEquals(copy, w.cur!!.file); assertEquals(copy.name, w.cur!!.name); assertEquals("file:" + copy.path, store.recents().first().uri)
        draw(30f); answering { assertTrue(save()) }; answering { assertTrue(w.closeDoc()) }
        assertEquals(setOf(10, 20, 30), inFile(copy)); assertTrue(foreign.contentEquals(f.readBytes()))
        answering { w.openRecent(store.recents().first()) }; assertEquals(setOf(10, 20, 30), xs())
    }

    /** Notizen lassen sich nicht sichern (Platte voll): Enter lässt das Dokument offen, statt sie zu verlieren. */
    @Test fun enterNeverThrowsNotesAway() {
        val f = pdf("a.pdf"); ui { w.open(f) }; draw(10f)
        val ink = File(ctx.filesDir, "ink/${w.cur!!.session.sha}.json"); File(ink, "x/y").mkdirs()
        val text = answering("Offen lassen") { assertFalse(w.closeDoc()) }.single(); assertTrue(text.endsWith("[Offen lassen]") && "verloren" in text, text)
        assertEquals(1, w.docs.size); ink.deleteRecursively()
        // gesichert, nur die PDF fehlt noch: Schließen ist ungefährlich
        assertTrue(answering("Abbrechen", "Trotzdem schließen") { assertTrue(w.closeDoc()) }[1].endsWith("[Trotzdem schließen]"))
    }

    // ---------------------------------------------------------------- Bibliothek und Papierkorb

    /** Umbenannte Kachel behält ihren Namen; ohne eigenen Namen heißt sie wie die Datei. */
    @Test fun ownTileNameStays() {
        val f = mine("a.pdf"); val sha = w.cur!!.session.sha; ui { w.closeDoc() }
        store.renameRecent(sha, "Analysis 1.pdf"); answering { w.openRecent(store.recent(sha)!!) }; ui { w.closeDoc() }; assertEquals("Analysis 1.pdf", store.recent(sha)!!.name)
        store.renameRecent(sha, "a.pdf"); val g = File(tmp, "b.pdf"); assertTrue(f.renameTo(g)); answering { w.open(g) }; assertEquals("b.pdf", store.recent(sha)!!.name)
    }

    /** Das Original ist weg, die Datei mit den Notizen („… annotiert.pdf“) ist da: die öffnet sich, statt nur eine Kopie anzubieten. */
    @Test fun tileOpensTheAnnotatedCopyWhenTheOriginalIsGone() {
        val f = pdf("a.pdf"); ui { w.open(f) }; draw(10f); answering("Daneben speichern") { save() }; ui { w.closeDoc() }; assertTrue(f.delete())
        answering { w.openRecent(store.recents().first()) }; assertEquals("a annotiert.pdf", w.cur!!.name); assertTrue("a.pdf" in w.cur!!.status, w.cur!!.status)
        draw(20f); answering { save() }; assertFalse(f.exists()); assertEquals(setOf(10, 20), inFile(File(tmp, "a annotiert.pdf")))
    }

    /** Papierkorb: nicht unter einem offenen Dokument weg wiederherstellen; sind inzwischen neue Notizen da, kommen die alten nur auf Wunsch dazu. */
    @Test fun restoringAsksWhenThereAreNewNotes() {
        val f = pdf("a.pdf"); ui { w.open(f) }; draw(10f); ui { w.cur!!.saveNow() }; val sha = w.cur!!.session.sha; answering("Abbrechen", "Trotzdem schließen") { w.closeDoc() }
        store.forget(sha); ui { w.open(f) }; assertEquals(emptySet(), xs()); draw(20f); ui { w.cur!!.saveNow() }
        fun restore(vararg then: String): List<String> {
            // im Papierkorb den ersten Eintrag wählen, dann „Wiederherstellen“
            val pick = Timer(20) { java.awt.Window.getWindows().filterIsInstance<JDialog>().filter { it.isShowing }.flatMap { all<JList<*>>(it) }.forEach { if (it.selectedIndex < 0 && it.model.size > 0) it.selectedIndex = 0 } }.apply { start() }
            // (der Papierkorb selbst hat keinen Schließen-Knopf: am Ende zumachen)
            val done = Timer(60) { if (todo.isEmpty()) java.awt.Window.getWindows().filterIsInstance<JDialog>().filter { it.isShowing }.takeIf { it.size == 1 }?.single()?.dispose() }.apply { start() }
            return try { answering("Wiederherstellen", *then) { TrashDialog.show(w, ctx, store) {} } } finally { pick.stop(); done.stop() }
        }
        assertTrue("offen" in restore("OK")[1]); assertEquals(1, store.trashed().size)
        answering("Abbrechen", "Trotzdem schließen") { w.closeDoc() }
        restore("Abbrechen"); assertEquals(1, store.trashed().size)
        assertTrue("neue Notizen" in restore("Dazunehmen", "OK")[1]); assertEquals(0, store.trashed().size)
        ui { w.open(f) }; assertEquals(setOf(10, 20), xs())
    }

    /** Zwei frühere Fassungen aus derselben Minute mit gleich vielen Elementen: geladen wird die gewählte. */
    @Test fun theChosenVersionIsRestored() {
        mine("a.pdf"); val s = w.cur!!.session
        for (x in listOf(100f, 200f)) store.backupText(s.sha, DocState(s.sha, 2).apply { page(0).strokes.add(line(x)) }.toJsonText(1000))
        choose = { d -> all<javax.swing.JComboBox<*>>(d).first().selectedIndex = 1 }
        answering("OK") { Features.versions(w, s) {} }
        assertEquals(setOf(100), xs())
    }

    /** Notizen beschädigt: eine frühere Fassung lässt sich gleich laden, die unlesbare Datei bleibt als Kopie. */
    @Test fun unreadableNotesOfferAnEarlierVersion() {
        mine("a.pdf"); draw(20f); answering { save() }; val r = store.recents().first(); ui { w.closeDoc() }
        val ink = File(ctx.filesDir, "ink/${r.sha}.json"); ink.writeText("{kaputt")
        assertTrue(store.versions(r.sha).isNotEmpty())
        answering("OK") { w.openRecent(r) }
        assertTrue(w.cur!!.session.sha == r.sha && xs().isNotEmpty()); assertTrue(File(ctx.filesDir, "ink").list()!!.any { ".bad-" in it })
    }

    // ---------------------------------------------------------------- Server

    private fun server(): Dav { NcSecrets.keyFile = File(tmp, "key.bin"); return Dav(File(tmp, "server").apply { mkdirs() }).also { dav = it; login(ctx) } }
    private fun login(c: Context) = Nextcloud.save(c, Nextcloud.Config(dav!!.url, "test", "test-pw", ""))
    private fun openCloud(name: String) = w.openRecent(Store.Recent("nextcloud:/$name", name, "0".repeat(64), 0, null))
    private fun device(who: String) = Context(File(tmp, who)).also { Fonts.init(it); login(it) }

    /** Ein anderes Programm hat die PDF auf dem Server beschriftet: übernehmen und speichern, und dann ist auch gespeichert (Schließen fragt nicht mehr). */
    @Test fun foreignEditOnTheServerIsTakenOver() {
        server(); val f = pdf("server/a.pdf"); answering { openCloud("a.pdf") }; draw(10f); answering("Original überschreiben") { assertTrue(save()) }
        foreignEdit(f, 300f); draw(20f)
        assertTrue(answering("Übernehmen und speichern") { assertTrue(save()) }.single().endsWith("[Übernehmen und speichern]"))
        assertEquals(setOf(10, 20, 300), xs()); assertEquals(setOf(10, 20, 300), inFile(f)); answering { assertTrue(w.closeDoc()) }
        // etwas ganz anderes unter dem Namen: nicht zusammenzuführen – ersetzt wird nur auf Wunsch, Vorgabe ist Abbrechen
        answering { w.openRecent(store.recents().first()) }; pdf("server/a.pdf", 6); val foreign = f.readBytes(); draw(30f)
        // („Diese hier behalten“ klingt harmlos, von der anderen PDF bliebe aber nichts: auch danach steht erst da, was los ist)
        for (first in listOf("Übernehmen und speichern", "Diese hier behalten")) {
            assertTrue(answering(first, "Abbrechen") { assertFalse(save()) }[1].let { "lässt sich nicht übernehmen" in it && it.endsWith("[Daneben speichern]") }, first); assertTrue(foreign.contentEquals(f.readBytes()), first)
        }
        answering("Diese hier behalten", "Überschreiben") { assertTrue(save()) }; assertEquals(setOf(10, 20, 30, 300), inFile(f))
        // … oder daneben: beide bleiben
        pdf("server/a.pdf", 7); val newer = f.readBytes(); draw(40f); answering("Übernehmen und speichern", "Daneben speichern") { assertTrue(save()) }
        assertTrue(newer.contentEquals(f.readBytes())); assertEquals(setOf(10, 20, 30, 40, 300), inFile(File(tmp, "server/a annotiert.pdf"))); answering { assertTrue(w.closeDoc()) }
    }

    /** Dort liegt wieder das unbeschriftete Original: „Übernehmen und speichern“ speichert einfach, darin fehlt hier nichts. */
    @Test fun theBareOriginalNeedsNoSecondQuestion() {
        server(); val f = pdf("server/a.pdf"); val bare = f.readBytes(); answering { openCloud("a.pdf") }; draw(10f); answering("Original überschreiben") { assertTrue(save()) }
        f.writeBytes(bare); draw(20f); answering("Übernehmen und speichern") { assertTrue(save()) }; assertEquals(setOf(10, 20), inFile(f))
    }

    /** Die Verbindung brach ab, nachdem die PDF schon oben war: das ist die eigene Datei, keine Frage. */
    @Test fun ownUploadIsRecognisedAfterALostAnswer() {
        val d = server(); pdf("server/a.pdf"); answering { openCloud("a.pdf") }; draw(10f)
        d.cut = { m, p -> m == "PUT" && p == "/a.pdf" }; answering("Original überschreiben") { assertFalse(save()) }
        d.cut = { _, _ -> false }; draw(20f); answering { assertTrue(save()) }; assertEquals(setOf(10, 20), inFile(File(tmp, "server/a.pdf")))
    }

    /** Zwei Fassungen ohne gemeinsamen Stand: nach „Zusammenführen“ bzw. „Diese hier behalten“ ist gespeichert, und die andere Fassung bleibt hier als frühere. */
    @Test fun twoVersionsOnTheServer() {
        server()
        for ((name, button, expect) in listOf(Triple("a", "Zusammenführen", setOf(10, 200)), Triple("b", "Diese hier behalten", setOf(10)), Triple("c", "Die vom Server", setOf(200)))) {
            val f = pdf("server/$name.pdf", 2 + name[0].code % 5); answering { openCloud("$name.pdf") }; val sha = w.cur!!.session.sha; draw(10f); ui { w.cur!!.saveNow() }
            val c = device("tablet"); CloudSync.open(c, Store(c), "", "/$name.pdf").apply { doc.page(0).strokes.add(line(200f)); saveNotes(); CloudSync.pushNotes(this); close() }
            Nextcloud.chooseMode(ctx, sha, Nextcloud.Mode.ORIGINAL)
            answering(button) { assertTrue(save(), "$button: nicht gespeichert") }
            assertEquals(expect, xs(), button); assertEquals(expect, inFile(f), button); assertEquals(false, w.cur!!.pdfDirty)
            assertTrue(button == "Zusammenführen" || store.versions(sha).any { ("\"p\":[" + if (expect == setOf(10)) "200" else "10") in it.second.readText() }, "$button: die andere Fassung ist weg")
            // das Tablet zieht nach – auch über die PDF kommt Überstimmtes nicht zurück
            CloudSync.open(c, Store(c), "", "/$name.pdf").let { s -> CloudSync.syncNotes(s, false); assertEquals(expect, xs(s), "$button am Tablet"); s.close() }
            answering { assertTrue(w.closeDoc()) }
        }
    }

    /** Fremde Notizen in einer PDF vom Server: dieselbe Warnung wie bei Dateien, und sie werden nicht still dazugemischt. */
    @Test fun othersNotesOnTheServerAreNotMixedIn() {
        server(); val f = pdf("server/a.pdf"); val anna = File(tmp, "server/Anna.pdf").also { f.copyTo(it) }; other("anna", anna, 200f); val hers = anna.readBytes()
        answering { openCloud("a.pdf") }; draw(10f); ui { w.cur!!.saveNow(); w.cloudIo.submit { CloudSync.pushNotes(w.cur!!.session) }.get() }; val sha = w.cur!!.session.sha
        answering("Abbrechen", "Trotzdem schließen") { w.closeDoc() }; Nextcloud.dropLink(ctx, sha)
        answering("Meine behalten") { openCloud("Anna.pdf") }; assertEquals("nextcloud:/a.pdf", store.recent(sha)!!.uri, "Kachel zeigt weiter auf die eigene"); draw(20f)
        assertTrue("Anna.pdf" in answering("Abbrechen") { assertFalse(save()) }.single()); assertTrue(hers.contentEquals(anna.readBytes()))
        answering("Andere Notizen ersetzen") { assertTrue(save()) }; assertEquals(setOf(10, 20), xs()); assertEquals(setOf(10, 20), inFile(anna))
        assertTrue(store.versions(sha).any { "\"p\":[200" in it.second.readText() })
    }

    /** Was auf dem Server liegt, ist aus unserem Stand entstanden (oder umgekehrt): das ist keine zweite Fassung, auch ohne gemerkten Abgleich. */
    @Test fun knownStatesAreNotAClash() {
        server(); pdf("server/a.pdf", note = true); val c = device("tablet"); val st = Store(c)
        CloudSync.open(c, st, "", "/a.pdf").apply { doc.page(0).strokes.add(line(10f)); saveNotes(); assertTrue(CloudSync.pushNotes(this)); close() }
        // hier zum ersten Mal geöffnet: die Anmerkungen aus der Vorlage sind keine eigene Fassung
        answering { openCloud("a.pdf") }; assertEquals(setOf(50, 10), xs()); val sha = w.cur!!.session.sha; answering { w.closeDoc() }
        CloudSync.open(c, st, "", "/a.pdf").apply { doc.page(0).strokes.add(line(200f)); saveNotes(); assertTrue(CloudSync.pushNotes(this)); close() }
        fun forgetSync() { Nextcloud.dropLink(ctx, sha); NoteMerge.dropBases(ctx, sha) }
        forgetSync(); answering { openCloud("a.pdf") }; assertEquals(setOf(50, 10, 200), xs(), "neuer Stand nicht übernommen")
        draw(20f); ui { w.cur!!.saveNow() }; forgetSync(); Nextcloud.setLink(ctx, sha, Nextcloud.Link("/a.pdf", acc = ""))
        assertEquals(CloudSync.Sync.PUSHED, w.cloudIo.submit<CloudSync.Sync> { CloudSync.syncNotes(w.cur!!.session, false) }.get())
        CloudSync.open(c, st, "", "/a.pdf").let { s -> CloudSync.syncNotes(s, false); assertEquals(setOf(50, 10, 200, 20), xs(s)); s.close() }
    }
}
