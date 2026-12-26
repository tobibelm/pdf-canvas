package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.NoteMerge
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.TextBox
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DesktopRoundTripTest {
    private val tmp: File = Files.createTempDirectory("pdfc").toFile()
    /** Zwei „Geräte“ mit eigenem App-Ordner (eigene Notizen, eigene Merker), die dieselbe PDF-Datei bearbeiten. */
    private val pc = Context(File(tmp, "pc")).also { Fonts.init(it) }
    private val other = Context(File(tmp, "other"))

    private fun samplePdf(name: String = "s.pdf"): File = File(tmp, name).also { f ->
        PDDocument().use { d ->
            repeat(2) {
                val p = PDPage(); d.addPage(p)
                PDPageContentStream(d, p).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(72f, 700f); cs.showText("Hallo Welt, das ist Seite ${it + 1}"); cs.endText() }
            }
            d.save(f)
        }
    }

    private fun line(x: Float) = Stroke(Tool.PEN, 0xFF0D33BF.toInt()).apply { add(x, 100f, 1.4f); add(x + 40f, 120f, 1.4f) }
    private fun xs(d: DocState, page: Int = 0) = d.page(page).strokes.map { it.x(0) }.toSet()

    /** Notizen-Text der App: Laden und wieder Schreiben ändert kein Byte (gleiche Schlüssel-Reihenfolge, gleiche Zahlen). */
    @Test fun notesTextSurvivesLoadAndSave() {
        val d = DocState("a".repeat(64), 3)
        d.page(1).strokes.add(Stroke(Tool.PEN, 0xFF0D33BF.toInt()).apply { add(10f, 20f, 1.4f); add(30.25f, 40.5f, 1.6f); add(31f, 44f, 0f); add(50f, 60f, 1.2f) })
        d.page(1).texts.add(TextBox(100f, 100f, 12f, 0xFF1A1A1A.toInt(), "U = R·I\nzweite Zeile"))
        d.page(0).marginPt = 120f
        d.bookmarks[1] = "Kapitel"
        val json = d.toJsonText(saved = 1234567890123L)
        val store = Store(pc)
        store.saveInk(json, d.sha)
        val back = store.loadInk(d.sha, 3)
        // dazu kommt nur die Herkunft: der geladene Stand
        assertEquals(setOf(1234567890123L), back.seen); back.seen.clear()
        assertEquals(json, back.toJsonText(saved = 1234567890123L))
        assertEquals(1234567890123L, store.inkSavedAt(d.sha))
    }

    /** Zusammenführen wie zwischen Tablet und PC: beide neuen Striche bleiben, ein im PC gelöschter fällt weg. */
    @Test fun mergeKeepsBothSides() {
        val base = DocState("b".repeat(64), 1).apply { page(0).strokes.add(line(1f)) }
        val pcDoc = DocState("b".repeat(64), 1).apply { page(0).strokes.add(line(50f)) }
        val tab = DocState("b".repeat(64), 1).apply { page(0).strokes.add(line(1f)); page(0).strokes.add(line(90f)) }
        val out = NoteMerge.merge(base.toJsonText(1), pcDoc.toJsonText(2), tab.toJsonText(3), 4)
        val m = DocState.fromJson(org.json.JSONObject(out), 1)
        assertEquals(setOf(50f, 90f), xs(m))
        assertTrue(out.trimEnd().endsWith("\"saved\":4}"))
    }

    /** PC speichert in die PDF; ein anderes Gerät öffnet sie und sieht genau diese Notizen (gleiche Kennung = Original). */
    @Test fun savedPdfCarriesNotesToAnotherDevice() {
        val f = samplePdf()
        val origSha = Store(pc).shaOf(f)
        val a = DocSession.open(pc, Store(pc), f)
        a.doc.page(0).strokes.add(line(10f))
        a.doc.page(1).texts.add(TextBox(50f, 60f, 12f, 0xFF1A1A1A.toInt(), "Notiz am PC"))
        a.savePdf()
        assertTrue(Store(pc).shaOf(f) != origSha, "Datei wurde geschrieben")

        val b = DocSession.open(other, Store(other), f)
        assertEquals(origSha, b.sha, "Kennung bleibt die des Originals")
        assertEquals(setOf(10f), xs(b.doc))
        assertEquals("Notiz am PC", b.doc.page(1).texts.single().text)
        // die Originalseiten sind unverändert (Original steckt in der Datei)
        assertEquals(origSha, Store(other).shaOf(Store(other).pdfFile(b.sha)))
    }

    /** Beide Geräte ändern: das zweite speichert zuerst; der PC arbeitet dessen Fassung beim Speichern ein – nichts geht verloren. */
    @Test fun concurrentEditsAreMergedOnSave() {
        val f = samplePdf()
        val a = DocSession.open(pc, Store(pc), f)
        a.doc.page(0).strokes.add(line(10f))
        a.savePdf()

        val b = DocSession.open(other, Store(other), f)
        b.doc.page(0).strokes.add(line(200f))
        b.doc.page(0).strokes.removeAll { it.x(0) == 10f }      // auf dem anderen Gerät gelöscht
        b.savePdf()

        a.doc.page(0).strokes.add(line(300f))                   // währenddessen am PC
        a.savePdf()
        assertEquals(setOf(200f, 300f), xs(a.doc), "eigene neue + fremde neue bleiben, fremd gelöschte fällt weg")

        val c = DocSession.open(Context(File(tmp, "third")), Store(Context(File(tmp, "third"))), f)
        assertEquals(setOf(200f, 300f), xs(c.doc))
    }

    /**
     * PC speichert in „… annotiert.pdf“; das Tablet speichert dort weiter; der PC öffnet wieder das Original und speichert:
     * die Fassung des Tablets in der Kopie wird eingearbeitet, nicht überschrieben (Bugsuche Desktop #1).
     */
    @Test fun copyTargetChangedElsewhereIsMerged() {
        val f = samplePdf()
        val copy = File(tmp, "s annotiert.pdf")
        val prefs = pc.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val a = DocSession.open(pc, Store(pc), f)
        prefs.edit().putString("pcTarget_" + a.sha, copy.path).commit()
        a.target = copy; prefs.edit().remove("exTail_" + a.sha).commit()
        a.doc.page(0).strokes.add(line(10f)); a.savePdf(); a.close()
        // Tablet öffnet die Kopie, schreibt dazu, speichert in die Kopie
        val b = DocSession.open(other, Store(other), copy)
        b.doc.page(0).strokes.add(line(200f)); b.savePdf(); b.close()
        // PC öffnet wieder das Original (Merker der Kopie bleibt), wechselt wie das Fenster auf die Kopie und speichert
        val a2 = DocSession.open(pc, Store(pc), f)
        a2.doc.page(0).strokes.add(line(300f))
        a2.target = copy; prefs.edit().putString("exTail_" + a2.sha, "").commit()
        a2.savePdf()
        assertEquals(setOf(10f, 200f, 300f), xs(a2.doc))
        val c = Context(File(tmp, "third"))
        assertEquals(setOf(10f, 200f, 300f), xs(DocSession.open(c, Store(c), copy).doc))
    }

    /** Fremdes Programm ersetzt die Datei (keine Notizen der App drin): nicht ungefragt überschreiben. */
    @Test fun foreignChangeIsNotOverwritten() {
        val f = samplePdf()
        val a = DocSession.open(pc, Store(pc), f)
        a.doc.page(0).strokes.add(line(10f))
        a.savePdf()
        val foreign = samplePdf("foreign.pdf")
        foreign.copyTo(f, overwrite = true)
        val before = f.readBytes()
        a.doc.page(0).strokes.add(line(20f))
        assertFailsWith<TargetChangedPc> { a.savePdf() }
        assertTrue(before.contentEquals(f.readBytes()), "Datei unangetastet")
        // Notizen sind trotzdem gesichert
        assertEquals(setOf(10f, 20f), xs(Store(pc).loadInk(a.sha, 2)))
        a.savePdf(overwrite = true)
    }

    /** Mit der Maus zeichnen und markieren; Bild zum Ansehen nach build/test-shot.png. */
    @Test fun drawWithMouse() {
        val f = samplePdf()
        val s = DocSession.open(pc, Store(pc), f)
        val pdf = PdfPages(s.shownPdf)
        val doc = s.doc
        var changes = 0
        lateinit var v: PageView
        SwingUtilities.invokeAndWait {
            v = PageView(doc, pdf) { changes++ }
            v.setSize(900, 1200)
            v.fitWidth(); v.tool = PcTool.PEN
            fun ev(id: Int, x: Int, y: Int) = v.dispatchEvent(MouseEvent(v, id, System.currentTimeMillis(), 0, x, y, 1, false, MouseEvent.BUTTON1))
            ev(MouseEvent.MOUSE_PRESSED, 200, 300)
            for (k in 1..20) ev(MouseEvent.MOUSE_DRAGGED, 200 + k * 10, 300 + (k % 4) * 8)
            ev(MouseEvent.MOUSE_RELEASED, 400, 300)
        }
        assertEquals(1, changes)
        assertEquals(1, doc.page(0).strokes.size)
        SwingUtilities.invokeAndWait { v.tool = PcTool.HILITE }
        val sc = v.scale
        val yLine = (10f + (792f - 700f - 4f)) * sc
        val x0 = ((900 - (612f + 20f) * sc) / 2 + (10f + 75f) * sc).toInt()
        fun ev(id: Int, x: Int) = SwingUtilities.invokeAndWait { v.dispatchEvent(MouseEvent(v, id, System.currentTimeMillis(), 0, x, yLine.toInt(), 1, false, MouseEvent.BUTTON1)) }
        ev(MouseEvent.MOUSE_PRESSED, x0)
        Thread.sleep(1500)   // Zeichen werden im Hintergrund gelesen
        ev(MouseEvent.MOUSE_RELEASED, x0)
        ev(MouseEvent.MOUSE_PRESSED, x0)
        ev(MouseEvent.MOUSE_DRAGGED, x0 + (80 * sc).toInt())
        ev(MouseEvent.MOUSE_RELEASED, x0 + (80 * sc).toInt())
        assertEquals(1, doc.page(0).highlights.size, "Markierung angelegt")
        assertTrue(doc.page(0).highlights[0].text.startsWith("Hallo"), doc.page(0).highlights[0].text)

        val img = BufferedImage(900, 1200, BufferedImage.TYPE_INT_RGB)
        SwingUtilities.invokeAndWait { v.paint(img.createGraphics()) }
        Thread.sleep(2000)
        SwingUtilities.invokeAndWait { v.paint(img.createGraphics()) }
        ImageIO.write(img, "png", File("build/test-shot.png"))
        pdf.close()
    }
}

/** Von der Android-App gespeicherte PDFs (Pfade in -DappPdfs=a.pdf;b.pdf): öffnen, Notizen lesen, wieder speichern, ein drittes Gerät sieht dasselbe. */
class AppPdfTest {
    @Test fun appPdfsOpenAndRoundTrip() {
        val list = System.getProperty("appPdfs")?.split(';')?.filter { it.isNotBlank() } ?: return
        for (p in list) {
            val tmp = Files.createTempDirectory("apppdf").toFile()
            val f = File(tmp, File(p).name).also { File(p).copyTo(it) }
            val a = Context(File(tmp, "pc")).also { Fonts.init(it) }
            val s = DocSession.open(a, Store(a), f)
            val before = s.doc.snapshot().apply { seen.clear() }.toJsonText(1)
            val n = s.doc.touched().sumOf { s.doc.page(it).strokes.size + s.doc.page(it).texts.size + s.doc.page(it).highlights.size }
            println("APP-PDF ${File(p).name}: sha=${s.sha.take(8)} Seiten=${s.pageCount} Elemente=$n note=${s.openNote}")
            s.savePdf()
            val b = Context(File(tmp, "b"))
            val s2 = DocSession.open(b, Store(b), f)
            assertEquals(s.sha, s2.sha, File(p).name)
            assertEquals(before, s2.doc.snapshot().apply { seen.clear() }.toJsonText(1), File(p).name)
        }
    }
}

class LockTest {
    /** Dasselbe Dokument zweimal öffnen (zweites Fenster): abgelehnt, nach dem Schließen wieder frei. */
    @Test fun secondWindowIsRefused() {
        val tmp = Files.createTempDirectory("lock").toFile()
        val ctx = Context(File(tmp, "app")).also { Fonts.init(it) }
        val f = File(tmp, "a.pdf"); PDDocument().use { d -> d.addPage(PDPage()); d.save(f) }
        val a = DocSession.open(ctx, Store(ctx), f)
        kotlin.test.assertFailsWith<AlreadyOpenPc> { DocSession.open(ctx, Store(ctx), f) }
        a.close()
        DocSession.open(ctx, Store(ctx), f).close()
    }
}
