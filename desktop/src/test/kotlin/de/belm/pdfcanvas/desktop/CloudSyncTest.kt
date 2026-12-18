package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.NcSecrets
import de.belm.pdfcanvas.Nextcloud
import de.belm.pdfcanvas.NoteMerge
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Zwei Geräte gegen einen echten WebDAV-Server (lokal, z. B. wsgidav): -PdavUrl=http://127.0.0.1:8098 -PdavRoot=<Ordner auf der Platte>.
 * Beide benutzen dieselben Sync-Funktionen wie die Android-App (Nextcloud.kt).
 */
class CloudSyncTest {
    private val url = System.getProperty("davUrl")
    private val root = System.getProperty("davRoot")?.let { File(it) }
    private val tmp: File = Files.createTempDirectory("pdfc-nc").toFile()

    private fun device(name: String): Pair<Context, Store> {
        val c = Context(File(tmp, name)).also { Fonts.init(it) }
        Nextcloud.save(c, Nextcloud.Config(url!!, "test", "test-pw", "/Uni"))
        return c to Store(c)
    }
    private fun line(x: Float) = Stroke(Tool.PEN, 0xFF0D33BF.toInt()).apply { add(x, 100f, 1.4f); add(x + 40f, 120f, 1.4f) }
    private fun xs(d: DocState) = d.page(0).strokes.map { it.x(0) }.toSet()
    /** Wie das Fenster: nach dem Öffnen im Hintergrund abgleichen. */
    private fun open(c: Context, st: Store, path: String) = CloudSync.open(c, st, "", path).also { CloudSync.syncNotes(it, false) }
    private fun edit(s: DocSession, f: DocState.() -> Unit) { s.doc.f(); s.edits++; s.saveNotes() }

    @Test fun twoDevicesNeverLoseNotes() {
        if (url == null || root == null) return
        NcSecrets.keyFile = File(tmp, "key.bin")
        val name = "t-${System.nanoTime()}.pdf"
        File(root, "Uni").mkdirs()
        PDDocument().use { d -> d.addPage(PDPage()); d.save(File(root, "Uni/$name")) }
        val path = "/Uni/$name"
        try {
            // A öffnet, schreibt, speichert ins Original
            val (ca, sa) = device("a")
            val a = open(ca, sa, path)
            Nextcloud.chooseMode(ca, a.sha, Nextcloud.Mode.ORIGINAL)
            edit(a) { page(0).strokes.add(line(10f)) }
            CloudSync.pushPdf(a)

            // B öffnet dieselbe Datei: sieht den Strich, schreibt dazu, lädt die Notizen hoch
            val (cb, sb) = device("b")
            val b = open(cb, sb, path)
            assertEquals(a.sha, b.sha)
            assertEquals(setOf(10f), xs(b.doc))
            edit(b) { page(0).strokes.add(line(200f)) }
            assertEquals(true, CloudSync.pushNotes(b))

            // A schreibt währenddessen weiter und speichert: zwei Fassungen → zusammenführen (gemeinsamer Stand bekannt)
            edit(a) { page(0).strokes.add(line(300f)) }
            val clash = assertFailsWith<Nextcloud.Clash> { CloudSync.pushPdf(a) }
            assertEquals(false, clash.pdfOnly)
            assertEquals(true, NoteMerge.hasBase(ca, a.sha))
            CloudSync.mergeRemote(a)
            CloudSync.pushPdf(a)
            assertEquals(setOf(10f, 200f, 300f), xs(a.doc))

            // B gleicht ab (selbst nichts Neues): übernimmt
            assertEquals(CloudSync.Sync.ADOPTED, CloudSync.syncNotes(b, b.dirty()))
            assertEquals(setOf(10f, 200f, 300f), xs(b.doc))

            // B löscht einen Strich, A gleicht ab
            edit(b) { page(0).strokes.removeAll { it.x(0) == 10f } }
            assertEquals(true, CloudSync.pushNotes(b))
            assertEquals(CloudSync.Sync.ADOPTED, CloudSync.syncNotes(a, a.dirty()))
            assertEquals(setOf(200f, 300f), xs(a.doc))

            // beide ändern gleichzeitig nur Notizen → Abgleich führt still zusammen, nichts geht verloren
            edit(a) { page(0).strokes.add(line(400f)) }
            edit(b) { page(0).strokes.add(line(500f)) }
            assertEquals(true, CloudSync.pushNotes(b))
            assertEquals(false, CloudSync.pushNotes(a))          // Server hat Bs Fassung → nicht überschrieben
            assertEquals(CloudSync.Sync.MERGED, CloudSync.syncNotes(a, a.dirty()))
            assertEquals(setOf(200f, 300f, 400f, 500f), xs(a.doc))
            assertEquals(CloudSync.Sync.ADOPTED, CloudSync.syncNotes(b, b.dirty()))
            assertEquals(setOf(200f, 300f, 400f, 500f), xs(b.doc))

            // ein drittes Gerät öffnet die gespeicherte PDF über den Server
            CloudSync.pushPdf(a)
            val (cc, sc) = device("c")
            assertEquals(setOf(200f, 300f, 400f, 500f), xs(open(cc, sc, path).doc))
        } finally {
            File(root, "Uni/$name").delete()
        }
    }
}
