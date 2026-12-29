package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.NcSecrets
import de.belm.pdfcanvas.Nextcloud
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.awt.Container
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import javax.swing.JDialog
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Dateien ersetzen: nie ungefragt, nie halb, Notizen darin werden genannt – und was in PDF Canvas liegt, bleibt erreichbar. */
class ReplaceTest {
    private val tmp = Files.createTempDirectory("ersetzen").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }
    private fun pdf(name: String, pages: Int = 2) = File(tmp, name).also { f -> PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; d.save(f) } }
    private fun note(f: File, save: Boolean) = DocSession.open(ctx, Store(ctx), f).let { s ->
        s.doc.page(s.doc.layout[0].id).strokes.add(Stroke(Tool.PEN, -65536).apply { for (i in 0..30) add(100f + 8 * i, 300f, 5f) }); s.edits++
        ui { if (save) s.savePdf() else s.saveNotes() }; Store(ctx).touchRecent(s.uri, f.name, s.sha); s.close()
    }

    /** Ohne „in einem Schritt“ löscht Java unter Windows erst die alte Datei: hält ein Virenscanner die neue fest, wären beide weg. */
    @Test fun oldFileSurvivesAFailedReplacement() {
        val old = File(tmp, "alt.pdf").apply { writeText("alt") }; val new = File(tmp, "neu.part").apply { writeText("neu") }
        if (System.getProperty("os.name").startsWith("Windows")) RandomAccessFile(new, "r").use { assertFailsWith<java.io.IOException> { Features.swap(new, old) } }
        assertEquals("alt", old.readText())
        Features.swap(new, old); assertEquals("neu", old.readText()); assertFalse(new.exists())
    }

    @Test fun suggestedNameIsFree() {
        assertEquals("Skript.pdf", Features.free(tmp, "Skript", "pdf").name); pdf("Skript.pdf")
        assertEquals("Skript (2).pdf", Features.free(tmp, "Skript", "pdf").name); pdf("Skript (2).pdf"); assertEquals("Skript (3).pdf", Features.free(tmp, "Skript", "pdf").name)
    }

    /** Eine vorhandene Datei ersetzen: Vorgabe ist „nicht“, und es steht da, wenn Notizen darin stecken (oder hier dazu liegen). */
    @Test fun replacingAsksAndNamesTheNotes() {
        val plain = pdf("leer.pdf"); val saved = pdf("gespeichert.pdf", 3); note(saved, true); val kept = pdf("nur hier.pdf", 4); note(kept, false)
        fun ask(f: File, button: String): Triple<Boolean, String, String?> {
            var text = ""; var first: String? = null
            val done = answer(button) { java.awt.Window.getWindows().filterIsInstance<JDialog>().first { it.isShowing }.let { d -> first = d.rootPane.defaultButton?.text; text = labels(d) } }
            return Triple(ui { Features.mayReplace(javax.swing.JPanel(), ctx, Store(ctx), f) }, text, first).also { assertTrue(done(), "nicht gefragt") }
        }
        for ((f, notes) in listOf(plain to false, saved to true, kept to true)) {
            val (no, text, first) = ask(f, "Anderer Name"); assertFalse(no); assertEquals("Anderer Name", first); assertTrue(f.name in text, text)
            assertEquals(notes, "Notizen" in text, text)
        }
        assertTrue(ask(saved, "Ersetzen").first)
    }
    private fun labels(c: Container): String = c.components.joinToString(" ") { (if (it is javax.swing.JLabel) it.text.orEmpty() else "") + if (it is Container) labels(it) else "" }

    // ---------------------------------------------------------------- Datei weg, kaputt, ersetzt, Server nicht da

    private var win: MainWindow? = null
    private fun window() = ui { setupLook(false); MainWindow(ctx, Store(ctx)).apply { setSize(1200, 900); pack(); setSize(1200, 900); validate() } }.also { win = it }
    private fun dialogs() = java.awt.Window.getWindows().filterIsInstance<JDialog>().filter { it.isShowing }
    /** Bleibt eine Frage offen, die niemand erwartet, soll der Test scheitern statt hängen. */
    private val guard = Timer(15_000) { dialogs().forEach { it.dispose() } }.apply { start() }
    @AfterTest fun end() { guard.stop(); win?.let { w -> ui { w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() } } }

    /** Nächsten Dateidialog mit seinem Vorschlag bestätigen; liefert ihn. */
    private fun approve(): () -> File? {
        var f: File? = null
        fun all(c: Container): List<JFileChooser> = c.components.flatMap { if (it is JFileChooser) listOf(it) else if (it is Container) all(it) else emptyList() }
        val t = Timer(50) { e -> dialogs().flatMap { all(it) }.firstOrNull()?.let { f = it.selectedFile; (e.source as Timer).stop(); it.approveSelection() } }
        t.start(); return { t.stop(); f }
    }
    private fun pages(f: File) = PDDocument.load(f).use { it.numberOfPages }
    /** Striche auf Seite 1, wie ein anderes Gerät die Datei sieht. */
    private fun strokesIn(f: File) = Context(File(tmp, "tablet" + System.nanoTime())).let { c -> DocSession.open(c, Store(c), f).let { s -> s.doc.page(s.doc.layout[0].id).strokes.size.also { s.close() } } }

    /** Kachel angeklickt, aber die Datei ist gelöscht/verschoben, kaputt oder eine andere: PDF und Notizen liegen noch hier. */
    @Test fun notesStayReachableWithoutTheirFile() {
        val w = window()
        for ((name, spoil) in listOf<Pair<String, (File) -> Unit>>("weg.pdf" to { it.delete() }, "kaputt.pdf" to { it.writeText("kaputt") }, "neu.pdf" to { pdf(it.name, 9) })) {
            val f = pdf(name, 2 + name.length); note(f, false); val r = Store(ctx).recents().first { it.name == name }; val pages = pages(f); spoil(f)
            val now = if (f.exists()) f.readBytes() else null
            val no = answer("Abbrechen"); ui { w.openRecent(r) }; assertTrue(no(), "$name: nichts angeboten"); assertEquals(now != null, f.exists())
            val asked = answer("Kopie speichern …"); val to = approve(); ui { w.openRecent(r) }
            val out = to(); assertTrue(asked() && out != null, "$name: nichts angeboten")
            assertEquals(if (now == null) name else name.replace(".pdf", " (2).pdf"), out!!.name); if (now != null) assertTrue(now.contentEquals(f.readBytes()), "$name angefasst")
            assertEquals(r.sha, w.cur!!.session.sha); assertEquals(pages, pages(out)); assertEquals(1, strokesIn(out), name)
            assertEquals("file:" + out.path, Store(ctx).recent(r.sha)!!.uri, "Kachel zeigt auf die neue Datei")
        }
    }

    /** Neue Fassung eines Skripts unter demselben Namen: sagen, wo die Notizen sind, statt sie scheinbar verschwinden zu lassen. */
    @Test fun newVersionTellsWhereTheOldNotesAre() {
        val w = window(); val f = pdf("Skript.pdf"); note(f, false); pdf("Skript.pdf", 5)
        ui { w.open(f) }; assertTrue("Bibliothek" in w.cur!!.status, w.cur!!.status)
        ui { w.closeDoc(w.cur!!); w.open(f) }; assertFalse("Bibliothek" in w.cur!!.status, "nur beim ersten Mal: " + w.cur!!.status)
    }

    /** Im Hörsaal ohne Netz: ein Dokument vom Server öffnet sich mit der letzten Fassung von hier; der gemerkte Serverstand bleibt. */
    @Test fun serverDocumentOpensWithoutTheServer() {
        NcSecrets.keyFile = File(tmp, "key.bin")
        val f = pdf("Uni.pdf"); val store = Store(ctx)
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { x ->
                val b = f.readBytes().takeIf { x.requestMethod == "GET" && x.requestURI.path.endsWith("/Uni.pdf") }
                x.responseHeaders.add("ETag", "\"1\"")
                if (b == null) x.sendResponseHeaders(404, -1) else { x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b) }
                x.close()
            }
            start()
        }
        Nextcloud.save(ctx, Nextcloud.Config("http://127.0.0.1:${server.address.port}", "test", "test-pw", ""))
        val a = CloudSync.open(ctx, store, "", "/Uni.pdf"); store.touchRecent(a.uri, "Uni.pdf", a.sha)
        a.doc.page(a.doc.layout[0].id).strokes.add(Stroke(Tool.PEN, -65536).apply { for (i in 0..30) add(100f + 8 * i, 300f, 5f) }); a.edits++; ui { a.saveNotes() }; a.close()
        val known = Nextcloud.link(ctx, a.sha)!!.origEtag; assertEquals("1", known)
        server.stop(0)
        val b = CloudSync.open(ctx, store, "", "/Uni.pdf")
        try {
            assertEquals(a.sha, b.sha); assertEquals(1, b.doc.page(b.doc.layout[0].id).strokes.size); assertTrue(b.cloud); assertEquals(a.uri, b.uri)
            assertEquals(known, Nextcloud.link(ctx, b.sha)!!.origEtag)
        } finally { b.close() }
        assertFailsWith<Exception> { CloudSync.open(ctx, store, "", "/nie geöffnet.pdf") }
    }
}
