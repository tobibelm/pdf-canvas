package de.belm.pdfcanvas

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Als PDF speichern, wieder einlesen, und der Rundweg über ein anderes Programm (Xodo & Co.). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportTest {
    private lateinit var ctx: Context
    private lateinit var dir: File
    private lateinit var src: File
    private lateinit var state: DocState

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(ctx)
        dir = File(ctx.cacheDir, "t").apply { deleteRecursively(); mkdirs() }
        src = File(dir, "src.pdf").also { Sample.pdf(it) }
        // wie in der App: Kennung = SHA-256 des Originals (daran wird das Original am Dateianfang erkannt)
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(src.readBytes()).joinToString("") { "%02x".format(it) }
        state = DocState.fromJson(JSONObject(Sample.notes(sha)), 3)
    }

    private fun export(annots: Boolean, textAnnots: Boolean = false): File {
        val out = File(dir, "out-$annots-$textAnnots.pdf")
        val r = PdfExporter.export(ctx, src, state, out, PdfExporter.Options(gridInMargin = false, annots = annots, textAnnots = textAnnots))
        // zwei Seiten tragen Notizen
        assertEquals(2, r.pages)
        return out
    }

    private fun names(f: File, page: Int) = PDDocument.load(f).use { d -> d.getPage(page).annotations.mapNotNull { it.annotationName } }

    @Test fun exportKeepsNotesAndOriginal() {
        for (annots in listOf(true, false)) {
            val out = export(annots)
            val emb = PdfExporter.readEmbedded(ctx, out, dir, null)
            assertNotNull(emb.notes)
            assertEquals(state.toJson().toString(), DocState.fromJson(JSONObject(emb.notes!!), 3).toJson().toString())
            // das saubere Original steckt mit drin und ist unverändert
            assertNotNull(emb.original)
            assertTrue(src.readBytes().contentEquals(emb.original!!.readBytes()))
            // nichts von außen geändert: leere Änderungen, und die Datei passt sicher zu den Notizen
            assertTrue(emb.changes!!.pages.isEmpty()); assertTrue(!emb.unsafe)
            // inkrementell: die Datei beginnt mit dem unveränderten Original, eine zweite Kopie steckt nicht drin
            val bytes = out.readBytes(); val orig = src.readBytes()
            assertTrue(bytes.size > orig.size && bytes.copyOf(orig.size).contentEquals(orig))
            PDDocument.load(out).use { d ->
                val att = d.documentCatalog.names?.embeddedFiles?.names?.keys.orEmpty()
                assertTrue(PdfExporter.ATT_NOTES in att && PdfExporter.ATT_ORIGINAL !in att)
                // getippter Text: die eigene Schrift steckt vollständig drin (inkrementell wird sie nicht von selbst eingebettet)
                val own = d.pages.flatMap { pg -> pg.resources?.let { r -> r.fontNames.mapNotNull { r.getFont(it) } }.orEmpty() }
                    .filter { it.name?.contains("LiberationSans") == true }
                assertTrue(own.isNotEmpty() && own.all { it.isEmbedded })
                // und der Text ist als Text lesbar
                assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(d).contains("Hallo Welt"))
                assertEquals(3, d.numberOfPages)
                // Rand: Seite 1 wird breiter (30 links + 100 rechts) und höher (20 oben)
                assertEquals(595f + 130f, d.getPage(0).cropBox.width, 0.5f)
                assertEquals(842f + 20f, d.getPage(0).cropBox.height, 0.5f)
                assertEquals(90, d.getPage(1).rotation)
            }
        }
    }

    @Test fun linksLandOnTheirAreaEvenWithMargins() {
        // Seite 1 hat Rand links (30) und oben (20): der Link muss trotzdem über seiner Fläche der Originalseite liegen
        state.page(state.layout[0].id).links.add(PageLink(100f, 100f, 200f, 150f, "page:${state.layout[2].id}"))
        state.page(state.layout[0].id).links.add(PageLink(100f, 300f, 200f, 320f, "url:example.com"))
        val out = export(true)
        PDDocument.load(out).use { d ->
            val links = d.getPage(0).annotations.filterIsInstance<com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink>()
            assertEquals(2, links.size)
            val r = links[0].rectangle
            assertEquals(100f, r.lowerLeftX, 0.5f); assertEquals(842f - 150f, r.lowerLeftY, 0.5f)
            assertEquals(100f, r.width, 0.5f); assertEquals(50f, r.height, 0.5f)
            val dest = (links[0].action as com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo).destination
                as com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
            assertEquals(2, d.pages.indexOf(dest.page))
            assertEquals("https://example.com", (links[1].action as com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI).uri)
        }
    }

    @Test fun flattenBurnsHighlightsIntoThePage() {
        // eingebrannt (Drucken, Seite als Bild): keine eigenen Markierungs-Anmerkungen mehr, dafür im Seiteninhalt
        val out = File(dir, "flat.pdf")
        PdfExporter.export(ctx, src, state, out, PdfExporter.Options(gridInMargin = false, embed = false, flatten = true))
        assertTrue(names(out, 0).none { it.startsWith(AnnotSync.PREFIX) && it.contains("-h") })
        val plain = File(dir, "plain.pdf")
        PdfExporter.export(ctx, src, state, plain, PdfExporter.Options(gridInMargin = false, embed = false))
        assertTrue(names(plain, 0).any { it.contains("-h") })
        // der Seiteninhalt ist entsprechend gewachsen (Rechtecke der Markierungen)
        val len = { f: File -> PDDocument.load(f).use { d -> d.getPage(0).contentStreams.asSequence().sumOf { it.toByteArray().size } } }
        assertTrue(len(out) > len(plain))
    }

    @Test fun bookmarksBecomePdfBookmarks() {
        state.bookmarks[state.layout[2].id] = "Zusammenfassung"
        val out = export(true)
        PDDocument.load(out).use { d ->
            val first = d.documentCatalog.documentOutline?.firstChild
            assertEquals("Zusammenfassung", first?.title)
            // springt auf die dritte Seite
            assertEquals(2, d.pages.indexOf(first!!.findDestinationPage(d)))
        }
    }

    @Test fun partialExportKeepsBookmarksAndPageCount() {
        // nur Seiten 2–3 schreiben: die Datei hat 2 Seiten, die gemeldete Seitenzahl stimmt,
        // und das Lesezeichen springt auf die neue Seitenposition
        state.bookmarks[state.layout[2].id] = "Merken"
        val out = File(dir, "part.pdf")
        val r = PdfExporter.export(ctx, src, state, out, PdfExporter.Options(gridInMargin = false, annots = false, onlyPages = setOf(1, 2)))
        assertEquals(2, r.pageCount)
        PDDocument.load(out).use { d ->
            assertEquals(2, d.numberOfPages)
            val first = d.documentCatalog.documentOutline?.firstChild
            assertEquals("Merken", first?.title)
            assertEquals(1, d.pages.indexOf(first!!.findDestinationPage(d)))
        }
        assertNotNull(PdfExporter.readEmbedded(ctx, out, dir, null).notes)
    }

    @Test fun existingTableOfContentsStays() {
        // Skript mit eigenem Inhaltsverzeichnis
        PDDocument.load(src).use { d ->
            val o = com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline()
            for ((i, n) in listOf("Kapitel 1", "Kapitel 2").withIndex()) o.addLast(com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem().apply {
                title = n; destination = com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination().apply { page = d.getPage(i) }
            })
            d.documentCatalog.documentOutline = o
            d.save(File(dir, "toc.pdf"))
        }
        File(dir, "toc.pdf").copyTo(src, overwrite = true)
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(src.readBytes()).joinToString("") { "%02x".format(it) }
        state = DocState.fromJson(JSONObject(Sample.notes(sha)), 3)
        state.bookmarks[state.layout[2].id] = "Merken"
        val out = export(true)
        PDDocument.load(out).use { d ->
            val titles = generateSequence(d.documentCatalog.documentOutline!!.firstChild) { it.nextSibling }.map { it.title }.toList()
            assertEquals(listOf("Kapitel 1", "Kapitel 2", "Lesezeichen"), titles)
            assertEquals("Merken", d.documentCatalog.documentOutline!!.lastChild.firstChild.title)
        }
        // weiterhin inkrementell: Original vorne
        assertTrue(out.readBytes().copyOf(src.length().toInt()).contentEquals(src.readBytes()))
    }

    @Test fun annotationsAreWrittenOnlyWhenWanted() {
        val own = names(export(true, textAnnots = true), 0).filter { it.startsWith(AnnotSync.PREFIX) }
        // 10 Striche (die drei ersten bilden ein Wort und damit eine Anmerkung), 4 Texte, 2 Markierungen
        assertEquals(8, own.count { it.contains("-s") })
        assertTrue("${AnnotSync.PREFIX}0-s0-2" in own)
        assertEquals(6, own.count { it.contains("-t") })
        assertEquals(4, own.count { it.contains("-h") })
        // Standard: getippter Text ist normaler Seitentext (durchsuchbar, in anderen Programmen markierbar), keine Textfelder
        val plain = export(true)
        assertTrue(names(plain, 0).none { it.contains("-t") })
        val pageText = PDDocument.load(plain).use { d -> com.tom_roush.pdfbox.text.PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(d) }
        assertTrue(pageText, pageText.contains("Dritter Text") && pageText.contains("Hallo Welt"))
        // fest eingezeichnet: Striche und Texte sind dann keine Anmerkungen
        assertTrue(names(export(false), 0).none { it.contains("-s") || it.contains("-t") })
    }

    @Test fun markerOpacityAppliedOnlyOnce() {
        // Viewer wenden /CA auf das ganze Aussehen an: steckt die Deckkraft auch im Aussehen, wirkt der Marker viel zu blass
        PDDocument.load(export(true)).use { d ->
            val mk = d.getPage(0).annotations.first { it.annotationName?.startsWith("${AnnotSync.PREFIX}0-s4") == true }
            assertEquals(DocumentView.MARKER_ALPHA / 255f, mk.cosObject.getFloat(COSName.CA, 1f), 0.01f)
            val res = mk.normalAppearanceStream.resources
            val alphas = res.extGStateNames.mapNotNull { res.getExtGState(it).strokingAlphaConstant }
            assertTrue(alphas.toString(), alphas.all { it > 0.99f })
        }
    }

    @Test fun editsFromAnotherAppComeBack() {
        val out = export(true)
        val edited = File(dir, "edited.pdf")
        PDDocument.load(out).use { d ->
            val page = d.getPage(0)
            val list = page.annotations
            // roter Strich: verschoben · Marker: gelöscht
            val red = list.first { it.annotationName?.startsWith("${AnnotSync.PREFIX}0-s3") == true }
            val pts = (red.cosObject.getDictionaryObject(COSName.getPDFName("InkList")) as COSArray).getObject(0) as COSArray
            for (i in 0 until pts.size()) pts.set(i, COSFloat((pts.getObject(i) as COSNumber).floatValue() + if (i % 2 == 0) 50f else -30f))
            val r = red.rectangle
            r.lowerLeftX += 50f; r.upperRightX += 50f; r.lowerLeftY -= 30f; r.upperRightY -= 30f
            red.rectangle = r
            red.cosObject.removeItem(COSName.AP)
            page.annotations = list.filter { it.annotationName?.startsWith("${AnnotSync.PREFIX}0-s4") != true }
            d.save(edited)
        }
        val emb = PdfExporter.readEmbedded(ctx, edited, dir, null)
        assertNotNull(emb.changes)
        val back = DocState.fromJson(JSONObject(emb.notes!!), 3)
        val before = back.page(0).strokes[3]
        assertTrue(AnnotSync.apply(back, emb.changes!!))
        val pg = back.page(0)
        assertEquals(9, pg.strokes.size)
        assertTrue(pg.strokes.none { it.tool == Tool.MARKER })
        val moved = pg.strokes.first { it.color == before.color }
        assertEquals(before.minX + 50f, moved.minX, 0.5f)
        assertEquals(before.minY + 30f, moved.minY, 0.5f)
        // alles andere unberührt
        assertEquals(6, pg.texts.size)
        assertEquals(4, pg.highlights.size)
        assertEquals(state.page(1).strokes.size, back.page(1).strokes.size)
    }

    @Test fun notizUndTextAufGedrehterSeiteWandernNichtBeimEinlesen() {
        // Seite 2 ist um 90° gedreht: Notiz und Textfeld dürfen beim Einlesen einer anderswo geänderten PDF nicht verrutschen
        val pid = state.layout[1].id
        state.page(pid).texts.add(TextBox(120f, 80f, 12f, 0xFF1A1A1A.toInt(), "Notiz", TextKind.NOTE))
        state.page(pid).texts.add(TextBox(60f, 200f, 12f, 0xFF1A1A1A.toInt(), "Feld"))
        val out = export(true, textAnnots = true)
        val edited = File(dir, "edited-rot.pdf")
        PDDocument.load(out).use { d ->
            // anderswo etwas geändert (Marker auf Seite 1 gelöscht), damit die App die Datei abgleicht
            val page = d.getPage(0)
            page.annotations = page.annotations.filter { it.annotationName?.startsWith("${AnnotSync.PREFIX}0-s4") != true }
            d.save(edited)
        }
        val emb = PdfExporter.readEmbedded(ctx, edited, dir, null)
        val back = DocState.fromJson(JSONObject(emb.notes!!), 3)
        emb.changes?.let { AnnotSync.apply(back, it) }
        val texts = back.page(pid).texts
        val note = texts.first { it.text == "Notiz" }; val box = texts.first { it.text == "Feld" }
        val all = "note ${note.x},${note.y} box ${box.x},${box.y}"
        assertEquals(all, 120f, note.x, 0.5f); assertEquals(all, 80f, note.y, 0.5f)
        assertEquals(all, 60f, box.x, 0.5f); assertEquals(all, 200f, box.y, 0.5f)
    }

    @Test fun welligUndGestricheltUeberstehenSpeichernUndExport() {
        // wellig unterstrichen: in der PDF eine echte Wellenlinie (Squiggly), in den Notizen bleibt die Art
        val pg = state.page(0)
        pg.highlights.add(Highlight(floatArrayOf(100f, 200f, 180f, 212f), 0xFFD32F2F.toInt(), "Welle", Highlight.HL_WAVY))
        val rect = Stroke(Tool.PEN, 0xFF1E88E5.toInt(), Shape.RECT, 0x591E88E5, true)
        for ((x, y) in listOf(300f to 300f, 400f to 300f, 400f to 360f, 300f to 360f, 300f to 300f)) rect.add(x, y, 1f)
        pg.strokes.add(rect)
        val back = DocState.fromJson(JSONObject(state.toJson().toString()), 3).page(0)
        assertEquals(Highlight.HL_WAVY, back.highlights.last().kind)
        assertTrue(back.strokes.last().dash && back.strokes.last().translated(5f, 5f).dash)
        val out = export(true)
        PDDocument.load(out).use { d ->
            val list = d.getPage(0).annotations
            assertEquals(1, list.count { it.subtype == "Squiggly" })
            // gestrichelte Form: Strichmuster im Aussehen
            val own = list.filter { it.annotationName?.startsWith(AnnotSync.PREFIX) == true && it.subtype == "Ink" }
            val ap = own.map { String(it.normalAppearanceStream.contentStream.toByteArray()) }
            assertTrue(ap.any { Regex("""\[[^\]]+\]\s*0(\.0)?\s+d""").containsMatchIn(it) })
        }
    }

    @Test fun notesAndTextMarkupAreRealAnnotations() {
        state.page(0).texts.add(TextBox(400f, 600f, 12f, 0xFFE0A100.toInt(), "Klausur!", TextKind.NOTE))
        // auch ohne „als Anmerkungen“: Notiz, Unter- und Durchstreichen sind echte Anmerkungen
        val out = export(false)
        val edited = File(dir, "note.pdf")
        PDDocument.load(out).use { d ->
            val list = d.getPage(0).annotations
            assertEquals(listOf("Underline", "StrikeOut"), list.filter { it.subtype == "Underline" || it.subtype == "StrikeOut" }.map { it.subtype })
            val note = list.single { it.subtype == "Text" }
            assertEquals("${AnnotSync.PREFIX}0-t6", note.annotationName)
            assertEquals("Klausur!", note.contents)
            // im anderen Programm geändert
            note.contents = "Klausur am Montag"
            d.save(edited)
        }
        val emb = PdfExporter.readEmbedded(ctx, edited, dir, null)
        val back = DocState.fromJson(JSONObject(emb.notes!!), 3)
        assertTrue(AnnotSync.apply(back, emb.changes!!))
        val n = back.page(0).texts.single { it.kind == TextKind.NOTE }
        assertEquals("Klausur am Montag", n.text)
        assertEquals(400f, n.x, 0.5f)
    }

    @Test fun fehlendesBildWirdGemeldet() {
        // Bild in den Notizen, Datei fehlt: der Export zählt es, damit die PDF nicht als vollständig gespeichert gilt
        state.page(0).images.add(ImageItem("gibt-es-nicht.jpg", 10f, 10f, 50f, 50f))
        val opt = PdfExporter.Options(gridInMargin = false, imgDir = File(dir, "imgs").apply { mkdirs() })
        PdfExporter.export(ctx, src, state, File(dir, "mit-bild.pdf"), opt)
        assertEquals(1, opt.failedImages.get())
    }

    @Test fun nichtUmwandelbareAnmerkungBleibtBeimSpeichern() {
        // Anmerkungen, die sich nicht in Notizen umwandeln ließen, dürfen das Speichern nicht verlieren
        PDDocument.load(src).use { d ->
            val page = d.getPage(0)
            fun ink(name: String, y: Float) = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup().apply {
                cosObject.setName(COSName.SUBTYPE, "Ink")
                rectangle = com.tom_roush.pdfbox.pdmodel.common.PDRectangle(50f, y, 100f, 30f)
                annotationName = name
                cosObject.setItem(COSName.getPDFName("InkList"), COSArray().apply { add(COSArray().apply { add(COSFloat(50f)); add(COSFloat(y)); add(COSFloat(100f)); add(COSFloat(y + 20f)) }) })
            }
            val keepMe = ink("bleibt", 600f); val gone = ink("geht", 500f)
            page.annotations = listOf(keepMe, gone)
            val key = AnnotImport.keepKey(0, keepMe)
            AnnotImport.strip(d, setOf(key))
            assertEquals(listOf("bleibt"), page.annotations.map { it.annotationName })
            AnnotImport.strip(d)   // ohne Merker geht alles, was umgewandelt wurde
            assertEquals(0, page.annotations.size)
        }
    }
}
