package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.MM
import de.belm.pdfcanvas.PageRef
import de.belm.pdfcanvas.PdfExporter
import de.belm.pdfcanvas.PdfTools
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSInteger
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSString
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.PDResources
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.graphics.image.CCITTFactory
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox
import org.apache.pdfbox.pdmodel.interactive.form.PDListBox
import org.apache.pdfbox.pdmodel.interactive.form.PDRadioButton
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import java.awt.Color
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.JLabel
import javax.swing.JPopupMenu
import javax.swing.MenuSelectionManager
import javax.swing.SwingUtilities
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** PDF-Werkzeuge am PC: Notizen kommen mit, das Ergebnis ist ein eigenes Dokument, nichts wird ersetzt. */
class PdfToolsPcTest {
    /** Mehrfachauswahl, zwei Kästchen eines Namens und Knöpfe: nur was man ändert, ändert sich – auch wenn der Dialog es nicht ganz zeigen kann. */
    @Test fun untouchedFormFieldsStayAsTheyAre() {
        val f = File(tmp, "wahl.pdf")
        PDDocument().use { d ->
            val page = PDPage(); d.addPage(page); val form = PDAcroForm(d); d.documentCatalog.acroForm = form
            form.defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }; form.defaultAppearance = "/Helv 12 Tf 0 g"
            var y = 700f
            fun place(w: PDAnnotationWidget, on: String? = null) {
                w.rectangle = PDRectangle(80f, y, 200f, 40f); y -= 60f; w.page = page; page.annotations.add(w)
                if (on != null) w.appearance = PDAppearanceDictionary().apply { cosObject.setItem(COSName.N, COSDictionary().apply { for (n in listOf(on, "Off")) setItem(COSName.getPDFName(n), PDAppearanceStream(d).apply { bBox = PDRectangle(20f, 20f) }) }) }
            }
            val list = PDListBox(form).apply { partialName = "faecher"; isMultiSelect = true; setOptions(listOf("Mathe", "Physik", "Chemie")) }
            val box = PDCheckBox(form).apply { partialName = "art"; widgets = listOf(PDAnnotationWidget(), PDAnnotationWidget()) }
            val radio = PDRadioButton(form).apply { partialName = "semester"; widgets = listOf(PDAnnotationWidget(), PDAnnotationWidget()) }
            val name = PDTextField(form).apply { partialName = "name" }
            form.fields.addAll(listOf(list, box, radio, name)); place(list.widgets[0]); place(name.widgets[0])
            box.widgets.forEachIndexed { i, w -> place(w, listOf("Bachelor", "Master")[i]) }; radio.widgets.forEachIndexed { i, w -> place(w, listOf("SS", "WS")[i]) }
            list.value = listOf("Mathe", "Chemie"); box.setValue("Master"); radio.setValue("WS")
            // der Betrachter soll die Felder selbst zeichnen: das Datum steht nur als Wert da
            name.cosObject.setString(COSName.V, "Vorgabe"); form.needAppearances = true
            d.save(f)
        }
        fun state(x: File) = PDDocument.load(x).use { d -> d.documentCatalog.acroForm.let { a -> listOf("faecher", "art", "semester", "name").map { a.getField(it).valueAsString } } }
        val before = state(f); val fields = PdfTools.formFields(ctx, f).associate { it.name to it.value }; val out = File(tmp, "aus.pdf")
        PdfTools.fillForm(ctx, f, out, fields, false); assertEquals(before, state(out))
        PDDocument.load(out).use { d -> val a = d.documentCatalog.acroForm; assertTrue(a.needAppearances || a.getField("name").widgets[0].appearance?.normalAppearance != null, "Vorgabe wäre unsichtbar") }
        // was man umstellt, gilt: anderes Kästchen, Knöpfe wieder ohne Auswahl
        PdfTools.fillForm(ctx, f, out, fields + ("art" to "Bachelor") + ("semester" to ""), false)
        assertEquals(listOf(before[0], "Bachelor", "Off", "Vorgabe"), state(out))
    }

    private val tmp = Files.createTempDirectory("pctools").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }
    private val w = ui { setupLook(false); MainWindow(ctx, Store(ctx)) }
    private val tools = PdfToolsPc(w, ctx)
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }

    @AfterTest fun end() = ui { w.docs.forEach { it.close() }; w.docs.clear(); w.dispose() }

    private fun pdf(name: String, pages: Int = 6) = File(tmp, name).also { f -> PDDocument().use { d ->
        repeat(pages) { i -> val p = PDPage(PDRectangle.A4); d.addPage(p); PDPageContentStream(d, p).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 20f); cs.newLineAtOffset(80f, 700f); cs.showText("Blatt ${i + 1}"); cs.endText() } }
        d.save(f)
    } }
    private fun red(i: BufferedImage): Int { var n = 0; for (y in 0 until i.height) for (x in 0 until i.width) { val c = Color(i.getRGB(x, y)); if (c.red > 180 && c.green < 90 && c.blue < 90) n++ }; return n }
    private fun shot(f: File, page: Int = 0) = PDDocument.load(f).use { PDFRenderer(it).renderImage(page) }
    private fun text(f: File) = PDDocument.load(f).use { PDFTextStripper().getText(it) }

    /** Vom PC gespeicherte PDF mit einem roten Strich auf Seite 1. */
    private fun annotated(): File {
        val f = pdf("skript.pdf"); val s = DocSession.open(ctx, Store(ctx), f)
        s.doc.page(s.doc.layout[0].id).strokes.add(Stroke(Tool.PEN, 0xFFFF0000.toInt()).apply { for (i in 0..30) add(100f + 8 * i, 300f, 5f) }); s.edits++
        ui { s.savePdf() }; s.close(); return f
    }

    @Test fun resultKeepsHandwritingAndOpensAsItsOwnDocument() {
        val f = annotated(); val old = DocSession.open(ctx, Store(ctx), f); val oldSha = old.sha; old.close()
        for ((name, run) in mapOf<String, (File) -> Unit>("Rand" to { PdfTools.crop(ctx, f, it, 5f, 5f, 5f, 5f) }, "Blatt" to { PdfTools.nUp(ctx, f, it, 2) },
            "A5" to { PdfTools.resize(ctx, f, it, PdfTools.sizeOf("A5", false), true) }, "Zahl" to { PdfTools.pageNumbers(ctx, f, it, "{n}", 1, false, 1) }, "Zusammen" to { PdfTools.merge(ctx, listOf(f, f), it) })) {
            val out = File(tmp, "$name.pdf"); run(out)
            assertTrue(red(shot(out)) > 100, "$name: Strich fehlt")
            val s = DocSession.open(ctx, Store(ctx), out)
            assertTrue(s.sha != oldSha, "$name öffnet das alte Dokument"); assertEquals(if (name == "Blatt") 3 else if (name == "Zusammen") 12 else 6, s.doc.layout.size, name)
            s.close()
        }
    }

    /** Notizen, die nur in PDF Canvas liegen, dürfen in der Kopie eines Werkzeugs nicht still fehlen. */
    @Test fun notesMissingInTheFileAreFound() {
        val store = Store(ctx); val f = pdf("skript.pdf"); val clean = f.readBytes()
        fun lines(d: de.belm.pdfcanvas.DocState?) = d?.let { it.page(it.layout[0].id).strokes.map { s -> Math.round(s.minY / 100) * 100 }.sorted() }
        /** [f] öffnen, bei [y] einen Strich ziehen, sichern – und nur auf Wunsch in die PDF schreiben. */
        fun draw(y: Float, save: Boolean, c: Context = ctx) { val s = DocSession.open(c, Store(c), f); Store(c).touchRecent(s.uri, f.name, s.sha)
            s.doc.page(s.doc.layout[0].id).strokes.add(Stroke(Tool.PEN, 0xFFFF0000.toInt()).apply { for (i in 0..30) add(100f + 8 * i, y, 5f) }); s.edits++
            ui { if (save) s.savePdf() else s.saveNotes() }; s.close() }
        fun missing(g: File = f) = lines(PdfTools.missingNotes(ctx, store, g)?.doc)
        val before = File(ctx.filesDir, "pdf").listFiles().orEmpty().size
        assertNull(missing(), "nie geöffnet"); assertEquals(before, File(ctx.filesDir, "pdf").listFiles().orEmpty().size, "nachsehen legt nichts ab")
        draw(300f, save = false); assertEquals(listOf(300), missing(), "nur in PDF Canvas")
        draw(500f, save = true); assertNull(missing(), "steht alles in der Datei")
        // das Original (andere Datei, dieselbe Vorlage) hat die Notizen nicht
        val orig = File(tmp, "original.pdf").apply { writeBytes(clean) }; assertEquals(listOf(300, 500), missing(orig))
        draw(600f, save = false); assertEquals(listOf(300, 500, 600), missing())
        // das Tablet hat inzwischen in dieselbe Datei gespeichert: beides zusammen
        val tablet = Context(File(tmp, "tablet")); draw(700f, save = true, c = tablet); assertEquals(listOf(300, 500, 600, 700), missing())
        // hier nichts Neues, die Datei ist weiter: sie hat alles
        draw(100f, save = true); draw(200f, save = true, c = tablet); assertNull(missing(), "die Datei ist weiter als wir")
        // eingebrannte Kopie: die Notizen stehen schon fest auf der Seite
        val s = DocSession.open(ctx, store, f); val burned = Features.exportTemp(ctx, s, Features.Variant.BURNED); s.close(); draw(800f, save = false); assertNull(missing(burned))
    }

    /** Fehlen in der gewählten Datei Notizen, wird gefragt; ist sie (oder ihre annotierte Kopie) offen, zählt der Tab. */
    @Test fun toolAsksBeforeLeavingNotesOut() {
        val f = pdf("skript.pdf"); val plain = pdf("ohne.pdf", 3); val s = DocSession.open(ctx, Store(ctx), f)
        fun line(d: de.belm.pdfcanvas.DocState, y: Float) = d.page(d.layout[0].id).strokes.add(Stroke(Tool.PEN, 0xFFFF0000.toInt()).apply { for (i in 0..30) add(100f + 8 * i, y, 5f) })
        line(s.doc, 300f); s.edits++; ui { s.saveNotes() }; s.close()
        val rest = ctx.cacheDir.list()!!.toSet()
        fun load(button: String, asks: Boolean = true) = answer(button).let { asked -> ui { tools.load(listOf(plain, f)) }.also { assertEquals(asks, asked(), button) } }
        val with = load("Mitnehmen")!!; assertTrue(red(shot(with[1].file)) > 100); assertTrue(with[1].copy); assertEquals("skript", with[1].name); assertEquals(6, with[1].pages); with[1].file.delete()
        assertEquals(listOf(plain, f), load("Nur die Datei")!!.map { it.file })
        assertNull(load("Abbrechen")); assertEquals(rest, ctx.cacheDir.list()!!.toSet(), "Zwischendateien bleiben liegen")
        // als Tab offen: ohne Frage der Stand dort, auch über die annotierte Kopie daneben
        val copy = File(tmp, "skript annotiert.pdf"); val beside = answer("Daneben speichern"); ui { w.open(f); line(w.cur!!.session.doc, 500f); w.cur!!.changed(); assertTrue(w.cur!!.savePdf()) }; assertTrue(beside()); assertTrue(copy.exists())
        ui { line(w.cur!!.session.doc, 700f) }
        val saved = red(shot(copy))
        for (g in listOf(f, copy)) ui { tools.load(listOf(g)) }!!.single().let { assertTrue(it.copy, g.name); assertTrue(red(shot(it.file)) > saved, g.name); it.file.delete() }
    }

    /** „Fehlen Notizen?“ ohne falschen Alarm (fremde Markierung, nur angesehen), mit Hinweis auf Fremdes in der Datei, auch beim Entsperren. */
    @Test fun missingNotesAreJudgedFairly() {
        val store = Store(ctx)
        fun visit(f: File, save: Boolean? = null) = DocSession.open(ctx, store, f).let { s ->
            if (save != null) { s.doc.page(s.doc.layout[0].id).strokes.add(Stroke(Tool.PEN, 0xFFFF0000.toInt()).apply { for (i in 0..30) add(100f + 8 * i, 300f + 40 * s.doc.page(s.doc.layout[0].id).strokes.size, 5f) }); s.edits++; ui { if (save) s.savePdf() else s.saveNotes() } }
            s.close() }
        fun annotate(f: File, a: org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation) = PDDocument.load(f).use { d -> a.rectangle = PDRectangle(100f, 400f, 80f, 20f); a.annotationName = "fremd"; d.getPage(0).annotations = d.getPage(0).annotations + a; d.save(f) }
        fun missing(f: File) = PdfTools.missingNotes(ctx, store, f)
        val foreign = pdf("fremd.pdf", 3); annotate(foreign, org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup("Highlight").apply { quadPoints = floatArrayOf(100f, 420f, 180f, 420f, 100f, 400f, 180f, 400f); color = org.apache.pdfbox.pdmodel.graphics.color.PDColor(floatArrayOf(1f, 1f, 0f), org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE) })
        visit(foreign); assertNotNull(store.inkJson(store.shaOf(foreign)), "Vorbereitung: Markierung wird zur Notiz"); assertNull(missing(foreign), "nur angesehen")
        visit(foreign, save = false); assertEquals(false, missing(foreign)!!.drops)
        // ein Stempel aus einem anderen Programm lässt sich nicht als Notiz mitnehmen: die Frage sagt es
        val ours = pdf("eigene.pdf", 4); visit(ours, save = true); annotate(ours, org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp()); assertNull(missing(ours), "hier nichts Neues")
        visit(ours, save = false); assertTrue(missing(ours)!!.drops)
        fun texts(c: java.awt.Container): String = c.components.joinToString(" ") { (if (it is JLabel) it.text.orEmpty() else "") + if (it is java.awt.Container) texts(it) else "" }
        for ((f, hint) in listOf(foreign to false, ours to true)) {
            var t = ""; val asked = answer("Nur die Datei") { t = java.awt.Window.getWindows().filterIsInstance<javax.swing.JDialog>().filter { it.isShowing }.joinToString { texts(it) } }
            assertEquals(listOf(f), ui { tools.load(listOf(f)) }!!.map { it.file }); assertTrue(asked()); assertEquals(hint, "anderes Programm" in t, t)
        }
        // „Entsperren“: nur Rechte gesperrt → lesbar, also auch hier fragen; mit Öffnen-Passwort bleibt die Datei ungelesen
        fun lock(f: File, user: String) = PDDocument.load(f).use { d -> d.protect(org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy("besitzer", user, org.apache.pdfbox.pdmodel.encryption.AccessPermission().apply { setCanModify(false) })); d.save(f) }
        val rights = pdf("rechte.pdf", 5); lock(rights, ""); visit(rights, save = false); val closed = pdf("zu.pdf", 7); lock(closed, "geheim")
        val asked = answer("Nur die Datei"); assertEquals(1, ui { tools.load(listOf(rights), check = false) }!!.size); assertTrue(asked(), "Entsperren ließe die Notizen still weg")
        assertEquals(listOf(closed), ui { tools.load(listOf(closed), check = false) }!!.map { it.file })
    }

    /** Eine unlesbare Datei unter mehreren: sie wird genannt, die übrige Auswahl bleibt. */
    @Test fun oneBrokenFileDoesNotDiscardTheSelection() {
        val a = pdf("a.pdf", 2); val broken = File(tmp, "kaputt.pdf").apply { writeText("kaputt") }; val b = pdf("b.pdf", 3)
        val told = answer("OK"); assertEquals(listOf(a, b), ui { tools.load(listOf(a, broken, b)) }?.map { it.file }); assertTrue(told())
    }

    /** Vorschau der Werkzeuge in der App: Androids PDF-Zeichner lässt Anmerkungen weg, die eigene Handschrift fehlte (beim Beschneiden hätte man sie abgeschnitten). */
    @Test fun previewPageHasTheHandwritingBurnedIn() {
        val out = File(tmp, "seite1.pdf")
        assertTrue(PdfTools.firstPage(ctx, annotated(), out))
        PDDocument.load(out).use { d -> assertEquals(1, d.numberOfPages); assertTrue(d.getPage(0).annotations.isEmpty()) }
        assertTrue(red(shot(out)) > 100)
        assertFalse(PdfTools.firstPage(ctx, pdf("ohne.pdf"), out), "ohne Anmerkungen reicht das erste Bild")
    }

    /** Offenes Textfeld: was man gerade tippt, gehört in jede Kopie (Export, Druck, Werkzeuge). */
    @Test fun textBeingTypedIsInTheCopy() {
        val f = pdf("offen.pdf"); val d = ui { w.setSize(1200, 900); w.open(f); w.pack(); w.validate(); w.cur!! }
        ui { d.view.resized(); d.view.tool = PcTool.TEXT; val x = d.view.sx(100f, 0).toInt(); val y = d.view.sy(200f, 0).toInt()
            for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) d.view.dispatchEvent(MouseEvent(d.view, id, System.currentTimeMillis(), MouseEvent.BUTTON1_DOWN_MASK, x, y, 1, false, MouseEvent.BUTTON1))
            assertNotNull(d.view.edit); d.view.typeText("geradegetippt") }
        val out = Features.exportTemp(ctx, d.session, Features.Variant.BURNED)
        assertTrue("geradegetippt" in text(out).replace(Regex("\\s"), "")); assertNotNull(d.view.edit, "das Feld bleibt offen")
    }

    /** Das Menü wie das Werkzeug-Fenster der App: jedes Werkzeug eine Kachel mit Symbol und Erklärung, nichts abgeschnitten, Pfeiltasten gehen über das Raster. */
    @Test fun menuShowsEveryToolAsATile() {
        for (lang in listOf("de", "en")) try {
            L.setMode(ctx, lang)
            val got = ArrayList<PdfToolsPc.Tool>()
            val p = ui { JPopupMenu().also { tools.fill(it) { t -> got += t }; tools.fill(it) { t -> got += t }; it.size = it.preferredSize; it.doLayout() } }
            val t = p.components.filterIsInstance<ToolTile>()
            assertEquals(PdfToolsPc.Tool.entries.map { L.t(it.label) }.sorted(), t.map { it.text }.sorted())
            for (a in t) {
                assertTrue(a.getFontMetrics(a.font).stringWidth(a.text) <= a.width - 12, "${a.text} abgeschnitten")
                assertTrue(!a.toolTipText.isNullOrBlank(), a.text); assertEquals(t[0].size, a.size)
                assertTrue(java.awt.Rectangle(p.size).contains(a.bounds) && p.components.none { it !== a && it.bounds.intersects(a.bounds) }, "${a.text} überdeckt")
                val im = BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB); a.icon.paintIcon(a, im.createGraphics(), 0, 0)
                val px = im.getRGB(0, 0, 32, 32, null, 0, 32); assertTrue(px.count { it ushr 24 > 200 } > 60 && px.filter { it ushr 24 == 255 }.toSet().size > 1, "${a.text} ohne Symbol")
            }
            for (l in p.components.filterIsInstance<JLabel>()) assertTrue(l.width >= l.preferredSize.width, "${l.text} abgeschnitten")
            ui { t.forEach { it.doClick(0) } }; assertEquals(PdfToolsPc.Tool.entries.toSet(), got.toSet()); assertEquals(15, got.size)
            // Pfeiltasten: nach rechts und nach unten im Raster, am Rand gilt die Taste des Menüs
            val m = MenuSelectionManager.defaultManager()
            fun key(k: Int): String? = ui {
                val e = KeyEvent(p, KeyEvent.KEY_PRESSED, 0L, 0, k, KeyEvent.CHAR_UNDEFINED)
                for (x in t) if (!e.isConsumed) x.processKeyEvent(e, arrayOf<javax.swing.MenuElement>(p, x), m)
                if (e.isConsumed) (m.selectedPath.last() as ToolTile).text else null
            }
            fun name(x: PdfToolsPc.Tool) = L.t(x.label)
            ui { m.selectedPath = arrayOf<javax.swing.MenuElement>(p, t.first { it.text == name(PdfToolsPc.Tool.MERGE) }) }
            assertEquals(null, key(KeyEvent.VK_LEFT)); assertEquals(null, key(KeyEvent.VK_UP))
            assertEquals(name(PdfToolsPc.Tool.SPLIT), key(KeyEvent.VK_RIGHT)); assertEquals(name(PdfToolsPc.Tool.RESIZE), key(KeyEvent.VK_DOWN))
            assertEquals(name(PdfToolsPc.Tool.PROTECT), key(KeyEvent.VK_DOWN)); assertEquals(name(PdfToolsPc.Tool.COMPRESS), key(KeyEvent.VK_LEFT)); assertEquals(null, key(KeyEvent.VK_DOWN))
            ui { m.clearSelectedPath() }
        } finally { L.setMode(ctx, "de") }
    }

    /** Manche Programme (wkhtmltopdf) schreiben in Lesezeichen und Links statt der Seite ihre Nummer: nach Zusammenfügen, Aufteilen und Einfügen träfe sie eine andere Seite. */
    @Test fun targetsGivenAsPageNumbersFollowTheirPage() {
        fun arr(vararg x: Any) = COSArray().apply { x.forEach { add(if (it is Int) COSInteger.get(it.toLong()) else COSName.getPDFName("$it")) } }
        fun dic(vararg x: Pair<String, COSBase>) = COSDictionary().apply { x.forEach { (k, v) -> setItem(COSName.getPDFName(k), v) } }
        val f = pdf("nummern.pdf").also { o -> PDDocument.load(o).use { d ->
            val cat = d.documentCatalog
            cat.cosObject.setItem(COSName.DESTS, dic("alt" to arr(3, "Fit")))
            cat.cosObject.setItem(COSName.NAMES, dic("Dests" to dic("Kids" to COSArray().apply { add(dic("Names" to COSArray().apply { add(COSString("neu")); add(dic("D" to arr(4, "Fit"))) })) })))
            val ol = PDDocumentOutline(); cat.documentOutline = ol
            for (x in listOf("Dest" to arr(2, "Fit"), "A" to dic("S" to COSName.getPDFName("GoTo"), "D" to arr(5, "Fit")), "Dest" to COSName.getPDFName("alt"), "Dest" to COSString("neu")))
                ol.addLast(PDOutlineItem().apply { title = "Punkt"; cosObject.setItem(COSName.getPDFName(x.first), x.second) })
            val a = COSArray(); d.getPage(1).cosObject.setItem(COSName.ANNOTS, a)
            for (x in listOf("Dest" to arr(3, "Fit"), "A" to dic("S" to COSName.getPDFName("GoToR"), "F" to COSString("fremd.pdf"), "D" to arr(3, "Fit"))))
                a.add(dic("Type" to COSName.ANNOT, "Subtype" to COSName.getPDFName("Link"), "Rect" to arr(0, 0, 9, 9), x.first to x.second))
            d.save(File(tmp, "n2.pdf"))
        }; File(tmp, "n2.pdf").copyTo(o, true) }
        /** Lesezeichen und erster Link: Blatt-Nummer, auf die sie führen; das Ziel in der fremden Datei bleibt ihre Seite 3. */
        fun check(name: String, o: File, linkPage: Int, vararg want: Int?) = PDDocument.load(o).use { d ->
            fun sheet(p: PDPageDestination?) = p?.retrievePageNumber()?.takeIf { it in 0 until d.numberOfPages }?.let { n -> Regex("Blatt (\\d)").find(PDFTextStripper().apply { startPage = n + 1; endPage = n + 1 }.getText(d))?.groupValues?.get(1)?.toInt() }
            fun go(x: PDDestination?) = sheet(if (x is PDNamedDestination) d.documentCatalog.findNamedDestinationPage(x) else x as? PDPageDestination)
            assertEquals(want.toList(), d.documentCatalog.documentOutline.children().map { go(it.destination ?: (it.action as? PDActionGoTo)?.destination) }, name)
            if (linkPage < 0) return@use
            val l = d.getPage(linkPage).annotations.filterIsInstance<PDAnnotationLink>().filter { it.rectangle.width == 9f }
            assertEquals(4, go(l[0].destination), "$name: Link"); assertEquals(3, ((l[1].cosObject.getDictionaryObject(COSName.A) as COSDictionary).getDictionaryObject(COSName.D) as COSArray).getInt(0), "$name: fremde Datei")
        }
        check("vorher", f, 1, 3, 6, 4, 5)
        val o = File(tmp, "ziel.pdf"); PdfTools.merge(ctx, listOf(pdf("davor.pdf", 2), f), o); check("zusammengefügt", o, 3, 3, 6, 4, 5)
        PdfTools.split(ctx, f, listOf(listOf(1, 2, 3))) { _, p -> check("aufgeteilt", p, 0, 3, 4) }
        val st = DocState("a".repeat(64), 6).apply { layout.add(0, PageRef(6, -1, 0, 400f, 600f)); layout.add(layout.removeAt(2)) }
        for (embed in listOf(true, false)) { PdfExporter.export(ctx, f, st, o, PdfExporter.Options(false, embed = embed)); check("Seite eingefügt, eine ans Ende ($embed)", o, 6, 3, 6, 4, 5) }
    }

    /** Menüs unter den Knöpfen oben rechts bleiben im Fenster. */
    @Test fun menuStaysInsideTheWindow() = ui {
        w.setSize(1280, 860); w.pack(); w.setSize(1280, 860); w.validate()
        fun all(c: java.awt.Container): List<java.awt.Component> = c.components.flatMap { listOf(it) + if (it is java.awt.Container) all(it) else emptyList() }
        val b = all(w).filterIsInstance<javax.swing.JButton>().first { it.toolTipText == L.t("PDF-Werkzeuge") }
        val at = SwingUtilities.convertPoint(b, 0, 0, w.rootPane).x; val x = menuX(b, 660)
        assertTrue(x < 0 && at + x > 0 && at + x + 660 < w.rootPane.width, "$at $x"); assertEquals(0, menuX(b, 40), "passt es, beginnt das Menü am Knopf")
    }

    @Test fun splitNeverReplacesAFile() {
        val f = pdf("s.pdf"); val dir = File(tmp, "teile").apply { mkdirs() }; val parts = PdfTools.parseRanges("1-2, 4", 6)!!
        val a = tools.splitInto(f, "s", parts, dir); val b = tools.splitInto(f, "s", parts, dir)
        assertEquals(listOf("s (Seite 1-2).pdf", "s (Seite 4).pdf"), a.map { it.name }); assertEquals(listOf("s (Seite 1-2) (2).pdf", "s (Seite 4) (2).pdf"), b.map { it.name })
        assertEquals(4, dir.listFiles()!!.size); assertTrue("Blatt 4" in text(a[1]) && "Blatt 3" !in text(a[1]))
    }

    /** Fotos schrumpfen, feine Linien bleiben sichtbar; ein Fax-Scan, der als JPEG größer würde, bleibt, wie er ist. */
    @Test fun compress() {
        fun withImage(name: String, make: (PDDocument) -> PDImageXObject) = File(tmp, name).also { f -> PDDocument().use { d -> val p = PDPage(PDRectangle.A4); d.addPage(p); val x = make(d); PDPageContentStream(d, p).use { it.drawImage(x, 0f, 0f, 595f, 842f) }; d.save(f) } }
        val rnd = java.util.Random(1)
        // Linien von 1 Bildpunkt Breite in jeder Zeilenlage, dazu Rauschen wie auf einem Foto
        val photo = BufferedImage(3000, 4000, BufferedImage.TYPE_INT_RGB).also { i -> for (y in 0 until 4000) for (x in 0 until 3000) { val v = if (y % 101 == 0 && x > 200) 0 else 225 + rnd.nextInt(30); i.setRGB(x, y, v shl 16 or (v shl 8) or v) } }
        val f = withImage("foto.pdf") { JPEGFactory.createFromImage(it, photo, 0.95f) }; val out = File(tmp, "klein.pdf")
        val msg = tools.compress(f, out, PdfTools.Level.STRONG); assertTrue(out.length() < f.length() / 4, msg)
        val small = PDDocument.load(out).use { d -> val r = d.getPage(0).resources; (r.getXObject(r.xObjectNames.first()) as PDImageXObject).image }
        assertEquals(1000, small.height)
        val lines = (1 until 39).count { k -> val y = (k * 101 / 4); (y - 1..y + 1).any { yy -> (300 until 700 step 10).sumOf { x -> small.getRGB(x, yy) and 0xFF } / 40 < 215 } }
        assertTrue(lines >= 36, "von 38 dünnen Linien sind nur $lines noch zu sehen")
        val bw = BufferedImage(3000, 4000, BufferedImage.TYPE_BYTE_BINARY).also { i -> i.createGraphics().apply { color = Color.WHITE; fillRect(0, 0, 3000, 4000); color = Color.BLACK; font = font.deriveFont(60f); for (y in 1..40) drawString("Gescannte Zeile Nummer $y mit etwas Text", 200, y * 95); dispose() } }
        val scan = withImage("scan.pdf") { CCITTFactory.createFromImage(it, bw) }
        assertEquals(0, PdfTools.compress(ctx, scan, out, PdfTools.Level.LIGHT))
        assertFailsWith<IllegalArgumentException> { tools.compress(scan, out, PdfTools.Level.LIGHT) }
    }

    /** Dasselbe Bild auf jeder Folie: nur auf der ersten ersetzt, stand es danach doppelt in der Datei. */
    @Test fun sharedImageShrinksEverywhere() {
        val f = File(tmp, "logo.pdf"); val rnd = java.util.Random(1)
        PDDocument().use { d ->
            val noise = BufferedImage(1500, 1500, BufferedImage.TYPE_INT_RGB).also { i -> for (y in 0 until 1500) for (x in 0 until 1500) i.setRGB(x, y, rnd.nextInt(0x1000000)) }
            val x = org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(d, noise)
            repeat(3) { val p = PDPage(PDRectangle.A4); d.addPage(p); PDPageContentStream(d, p).use { it.drawImage(x, 50f, 50f, 400f, 400f) } }
            d.save(f)
        }
        val out = File(tmp, "klein.pdf")
        assertEquals(1, PdfTools.compress(ctx, f, out, PdfTools.Level.STRONG))
        assertTrue(out.length() < f.length() / 3, "${f.length()} -> ${out.length()}")
    }

    /** Vorlesungsfolien liegen quer: zu zweit nebeneinander blieb das halbe Blatt leer, zu viert auch. */
    @Test fun landscapeSlidesFillTheSheet() {
        fun red(name: String, w: Float, h: Float) = File(tmp, name).also { f -> PDDocument().use { d ->
            repeat(4) { val p = PDPage(PDRectangle(w, h)); d.addPage(p); PDPageContentStream(d, p).use { cs -> cs.setNonStrokingColor(Color.RED); cs.addRect(0f, 0f, w, h); cs.fill() } }
            d.save(f)
        } }
        for ((f, want) in listOf(red("folien.pdf", 960f, 540f) to 0.7, red("hoch.pdf", 595f, 842f) to 0.85)) for (n in listOf(2, 4)) {
            val out = File(tmp, "n$n.pdf"); PdfTools.nUp(ctx, f, out, n)
            val i = shot(out); val part = red(i).toDouble() / (i.width * i.height)
            assertTrue(part > want, "${f.name}, $n pro Blatt: nur ${(part * 100).toInt()} % des Blatts genutzt (${i.width} × ${i.height})")
        }
    }

    /** Auswahl im Formular wieder leeren: der alte Wert blieb stehen. */
    @Test fun choiceCanBeEmptied() {
        val f = File(tmp, "formular.pdf").also { FormPdf.write(it) }; val a = File(tmp, "a.pdf"); val b = File(tmp, "b.pdf")
        fun value(x: File) = PdfTools.formFields(ctx, x).associate { it.name to it.value }
        PdfTools.fillForm(ctx, f, a, mapOf("studiengang" to "Informatik", "name" to "Muster"), false)
        assertEquals("Informatik", value(a)["studiengang"])
        PdfTools.fillForm(ctx, a, b, value(a) + ("studiengang" to "") + ("name" to ""), false)
        assertEquals("", value(b)["studiengang"]); assertEquals("", value(b)["name"])
    }

    @Test fun imagesBecomeUprightPages() {
        val quer = File(tmp, "quer.png").also { ImageIO.write(BufferedImage(800, 400, BufferedImage.TYPE_INT_RGB).apply { createGraphics().apply { color = Color.WHITE; fillRect(0, 0, 800, 400); color = Color.RED; fillRect(100, 100, 100, 100) } }, "png", it) }
        // dunkles Foto eines Blatts: im Dokument-Modus wird der Hintergrund weiß
        val foto = File(tmp, "foto.jpg").also { ImageIO.write(BufferedImage(600, 900, BufferedImage.TYPE_INT_RGB).apply { createGraphics().apply { color = Color(150, 145, 130); fillRect(0, 0, 600, 900); color = Color(60, 60, 70); fillRect(100, 100, 300, 40) } }, "jpg", it) }
        val out = File(tmp, "bilder.pdf"); tools.fromImages(listOf(quer, foto), out, true, false)
        PDDocument.load(out).use { d -> assertEquals(listOf(842, 595), d.pages.map { Math.round(it.mediaBox.width) }) }
        assertTrue(red(shot(out)) > 1000)
        tools.fromImages(listOf(foto), out, false, true)
        val i = shot(out); assertEquals(288, i.width); assertTrue(i.getRGB(20, 20) and 0xFF > 245, "Hintergrund weiß"); assertTrue(i.getRGB(80, 57) and 0xFF < 40, "Schrift dunkel")
        assertFailsWith<IllegalArgumentException> { tools.fromImages(listOf(pdf("kein-bild.pdf")), out, true, false) }
        assertTrue(ctx.cacheDir.listFiles()!!.none { it.name.startsWith("bilder") }, "Zwischenbilder aufgeräumt")
    }

    /** Durchsichtiges Bild im Dokument-Modus: weißes Blatt statt schwarz; ein mehrseitiges TIFF vom Scanner kommt ganz hinein. */
    @Test fun transparentAndMultiPageImages() {
        val glass = File(tmp, "glas.png").also { ImageIO.write(BufferedImage(600, 800, BufferedImage.TYPE_INT_ARGB).apply { createGraphics().apply { color = Color.BLACK; fillRect(100, 100, 200, 50); dispose() } }, "png", it) }
        val scan = File(tmp, "scan.tif").also { f ->
            val w = ImageIO.getImageWritersByFormatName("tiff").next()
            ImageIO.createImageOutputStream(f).use { o -> w.output = o; w.prepareWriteSequence(null)
                repeat(3) { i -> w.writeToSequence(javax.imageio.IIOImage(BufferedImage(300, 400 + 10 * i, BufferedImage.TYPE_BYTE_BINARY).apply { createGraphics().apply { color = Color.WHITE; fillRect(0, 0, width, height); dispose() } }, null, null), null) }
                w.endWriteSequence() }
            w.dispose()
        }
        val out = File(tmp, "bilder.pdf"); tools.fromImages(listOf(glass, scan), out, false, true)
        PDDocument.load(out).use { d -> assertEquals(4, d.numberOfPages); assertEquals(listOf(1.33f, 1.33f, 1.37f, 1.4f), d.pages.map { Math.round(it.mediaBox.height / it.mediaBox.width * 100) / 100f }) }
        val i = shot(out); assertTrue(i.getRGB(i.width - 10, i.height - 10) and 0xFF > 245, "durchsichtig = weiß"); assertTrue(i.getRGB(i.width / 3, i.height * 125 / 800) and 0xFF < 40, "Schrift schwarz")
    }

    /** Auszug mit eingezeichneten Notizen: eigenes Dokument (nicht wieder das ganze Skript), eigene Lesezeichen dabei, Seitennamen passen; „Ohne Notizen“ ohne sie. */
    @Test fun excerptIsItsOwnDocument() {
        val f = pdf("ganz.pdf", 6); PDDocument.load(f).use { d ->
            d.documentCatalog.pageLabels = org.apache.pdfbox.pdmodel.common.PDPageLabels(d).apply { setLabelItem(0, org.apache.pdfbox.pdmodel.common.PDPageLabelRange().apply { style = org.apache.pdfbox.pdmodel.common.PDPageLabelRange.STYLE_ROMAN_LOWER }); setLabelItem(4, org.apache.pdfbox.pdmodel.common.PDPageLabelRange().apply { style = org.apache.pdfbox.pdmodel.common.PDPageLabelRange.STYLE_DECIMAL }) }
            d.save(f) }
        val store = Store(ctx); val s = DocSession.open(ctx, store, f)
        s.doc.page(s.doc.layout[3].id).strokes.add(Stroke(Tool.PEN, 0xFFFF0000.toInt()).apply { for (i in 0..30) add(100f + 8 * i, 300f, 5f) }); s.doc.bookmarks[s.doc.layout[3].id] = "Wichtig"; s.edits++; ui { s.saveNotes() }
        val part = File(tmp, "teil.pdf")
        PdfExporter.export(ctx, store.pdfFile(s.sha), s.current(), part, PdfExporter.Options(true, embed = false, flatten = true, onlyPages = setOf(2, 3, 4)))
        fun marks(x: File) = PDDocument.load(x).use { d -> d.documentCatalog.documentOutline?.children()?.map { it.title }.orEmpty() }
        assertEquals(listOf("Wichtig"), marks(part)); PDDocument.load(part).use { assertNull(it.documentCatalog.pageLabels, "Seitennamen der alten Datei") }
        val p = DocSession.open(ctx, store, part); assertEquals(3, p.doc.layout.size); p.close()
        for ((v, n) in listOf(Features.Variant.BURNED to 1, Features.Variant.EDITABLE to 1, Features.Variant.NONE to 0)) Features.exportTemp(ctx, s, v).let { assertEquals(n, marks(it).size, "$v"); it.delete() }
        s.close()
    }

    /** Bricht das Aufteilen mittendrin ab, sagt die Meldung, wie weit es kam. */
    @Test fun abortedSplitTellsHowFarItGot() {
        val dir = File(tmp, "teile").apply { mkdirs() }; File(dir, ".s (Seite 3-4).pdf.part/x").mkdirs()
        val e = assertFailsWith<IllegalArgumentException> { tools.splitInto(pdf("lang.pdf", 6), "s", listOf(listOf(0, 1), listOf(2, 3), listOf(4, 5)), dir) }
        assertTrue(e.message!!.startsWith("Nach 1 von 3 Teilen abgebrochen: "), e.message)
    }

    /** Ausgefülltes Formular abbrechen: erst fragen; „Zurück“ bringt das Ausgefüllte wieder. */
    @Test fun filledFormIsNotDroppedSilently() {
        val f = File(tmp, "formular.pdf").also { FormPdf.write(it) }
        fun fields(c: java.awt.Container): List<javax.swing.JTextField> = c.components.flatMap { (if (it is javax.swing.JTextField) listOf(it) else emptyList()) + if (it is java.awt.Container) fields(it) else emptyList() }
        fun form() = fields(java.awt.Window.getWindows().filterIsInstance<javax.swing.JDialog>().first { it.isShowing })
        var seen = ""; lateinit var back: () -> Boolean; lateinit var drop: () -> Boolean; lateinit var again: () -> Boolean
        val first = answer("Abbrechen") { form().first().text = "Muster"; back = answer("Zurück") { again = answer("Abbrechen") { seen = form().first().text; drop = answer("Verwerfen") } } }
        ui { w.open(f); tools.start(PdfToolsPc.Tool.FORMS) }
        assertTrue(first() && back() && again() && drop()); assertEquals("Muster", seen)
        // nichts eingetragen: ohne Rückfrage zu
        val cancel = answer("Abbrechen"); val asked = answer("Verwerfen"); ui { tools.start(PdfToolsPc.Tool.FORMS) }; assertTrue(cancel()); assertFalse(asked())
    }

    /** Was nach einem Absturz im Zwischenspeicher liegen blieb, verschwindet nach einem Tag; Frisches und die Vorschaubilder bleiben. */
    @Test fun oldTempFilesAreRemoved() {
        val old = System.currentTimeMillis() - 2 * 86_400_000L
        fun put(n: String, t: Long? = null) = File(ctx.cacheDir, n).apply { parentFile.mkdirs(); writeText("x"); t?.let { setLastModified(it) } }
        val gone = listOf("tool-src1.pdf", "nc-7.pdf", "ink-down-3.json").map { put(it, old) }; val stay = listOf(put("tool2.pdf"), put("thumbs/a.png", old))
        Store(ctx).cleanTemp()
        assertTrue(gone.none { it.exists() }); assertTrue(stay.all { it.exists() })
    }

    /** Eine gesperrte PDF lässt sich nicht öffnen und hinterlässt auch keine Kopie in der Ablage; entsperrt schon. */
    @Test fun lockedPdf() {
        val f = File(tmp, "gesperrt.pdf"); PdfTools.protect(ctx, pdf("offen.pdf"), f, "5€ für Käse", print = false, copy = false)
        val before = File(ctx.filesDir, "pdf").listFiles().orEmpty().size
        assertFailsWith<org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException> { DocSession.open(ctx, Store(ctx), f) }
        assertEquals(before, File(ctx.filesDir, "pdf").listFiles().orEmpty().size, "Kopie der gesperrten PDF bleibt liegen")
        val out = File(tmp, "entsperrt.pdf")
        assertEquals("Falsches Passwort", PdfTools.problem(assertFailsWith<Exception> { PdfTools.unlock(ctx, f, out, "falsch") }, unlock = true))
        PdfTools.unlock(ctx, f, out, "5€ für Käse"); val s = DocSession.open(ctx, Store(ctx), out); assertEquals(6, s.doc.layout.size); s.close()
        PDDocument.load(out).use { assertFalse(it.isEncrypted) }
    }

    /** Kaputte Dateien: sagen, welche es ist und was damit ist – statt der englischen Meldung des Lesers. */
    @Test fun damagedFilesAreNamed() {
        val good = pdf("gut.pdf"); val half = File(tmp, "halb.pdf").apply { writeBytes(good.readBytes().copyOf(40)) }
        val out = File(tmp, "zusammen.pdf")
        for (bad in listOf(half, File(tmp, "leer.pdf").apply { writeBytes(ByteArray(0)) }, File(tmp, "text.pdf").apply { writeText("Hallo") })) {
            assertEquals("Das ist keine PDF, oder sie ist beschädigt", PdfTools.problem(assertFailsWith<Exception> { PdfTools.pageCount(ctx, bad) }))
            assertEquals("„${bad.name}“: Das ist keine PDF, oder sie ist beschädigt", PdfTools.problem(assertFailsWith<Exception> { PdfTools.merge(ctx, listOf(good, bad), out) }))
            assertFalse(out.exists())
        }
        val locked = File(tmp, "gesperrt.pdf"); PdfTools.protect(ctx, good, locked, "geheim", print = true, copy = true)
        assertEquals("„Vertrag.pdf“: Die PDF ist mit einem Passwort geschützt – zuerst „Entsperren“ verwenden",
            PdfTools.problem(assertFailsWith<Exception> { PdfTools.merge(ctx, listOf(good, locked), out, listOf("gut.pdf", "Vertrag.pdf")) }))
        // Fehler der Platte bleiben solche: weg, noch in einem anderen Programm offen
        assertEquals("Fehlgeschlagen: Datei nicht gefunden oder kein Zugriff", PdfTools.problem(assertFailsWith<Exception> { PdfTools.pageCount(ctx, File(tmp, "weg.pdf")) }))
        assertEquals("Fehlgeschlagen: Kein Zugriff – ist die Datei noch in einem anderen Programm offen?", PdfTools.problem(java.nio.file.AccessDeniedException("C:\\x.pdf")))
    }

    /** Beschädigt (oder so gebaut): Sprungziele, Anhänge, Formularfelder, Lesezeichen und Seiten zeigen im Kreis auf sich selbst. Lesen, Umbauen und Speichern werden trotzdem fertig. */
    @Test fun circularTreesDoNotHang() {
        val f = File(tmp, "kreis.pdf"); val kids = COSName.KIDS
        fun loop() = COSDictionary().also { d -> d.setItem(kids, COSArray().apply { repeat(9) { add(d) } }) }
        PDDocument().use { d ->
            repeat(3) { d.addPage(PDPage()) }; val cat = d.documentCatalog.cosObject
            cat.setItem(COSName.NAMES, COSDictionary().apply { setItem(COSName.DESTS, loop()); setItem(COSName.getPDFName("EmbeddedFiles"), loop()) })
            cat.setItem(COSName.ACRO_FORM, COSDictionary().apply { setItem(COSName.FIELDS, COSArray().apply { add(loop()) }) })
            val pages = d.pages.cosObject; (pages.getDictionaryObject(kids) as COSArray).apply { repeat(9) { add(pages) } }
            val a = PDOutlineItem().apply { title = "A"; setDestination(d.getPage(1)) }; val b = PDOutlineItem().apply { title = "B"; setDestination(d.getPage(2)) }
            d.documentCatalog.documentOutline = PDDocumentOutline().apply { addLast(a); addLast(b) }; for (k in listOf(COSName.FIRST, COSName.NEXT)) b.cosObject.setItem(k, b.cosObject)
            d.save(f)
        }
        val sha = Store(ctx).importFile(f); val part = File(tmp, "teil.pdf"); val out = File(tmp, "gespeichert.pdf")
        val steps = linkedMapOf<String, () -> Unit>(
            "aufteilen" to { PdfTools.split(ctx, f, listOf(listOf(0, 1))) { _, p -> p.copyTo(part) }; assertEquals(2, PdfTools.pageCount(ctx, part)) },
            "speichern" to { PdfExporter.export(ctx, f, DocState(sha, 3), out, PdfExporter.Options(true, annots = true, saved = 1000)); assertEquals(sha, PdfExporter.readEmbedded(ctx, out, tmp, null).source) },
            "Lesezeichen" to { PdfPages(f).use { assertEquals(listOf("A" to 1, "B" to 2), it.outline().map { (t, p) -> t to p }) } })
        for ((name, step) in steps) {
            var r: Result<Unit>? = null; val t = kotlin.concurrent.thread(isDaemon = true) { r = runCatching(step) }; t.join(20_000)
            assertNotNull(r, "$name hängt: " + t.stackTrace.take(6).joinToString()).getOrThrow()
        }
    }

    /** Die Vorschau zeigt das Ergebnis des echten Werkzeugs; der Rahmen beim Beschneiden lässt sich ziehen. */
    @Test fun preview() {
        val f = annotated(); val p = ui { ToolPreview(ctx, f).apply { setSize(330, 430); make { { a, o -> PdfTools.nUp(ctx, a, o, 2); 0 } } } }
        fun paint() = ui { BufferedImage(330, 430, BufferedImage.TYPE_INT_RGB).also { p.paint(it.createGraphics()) } }
        fun until(ok: (BufferedImage) -> Boolean): BufferedImage { val end = System.currentTimeMillis() + 15_000; while (true) { val i = paint(); if (ok(i)) return i; check(System.currentTimeMillis() < end) { "Vorschau kommt nicht" }; Thread.sleep(50) } }
        until { red(it) > 5 }
        ui { p.close() }
        val c = ui { ToolPreview(ctx, f).apply { setSize(330, 430); crop = floatArrayOf(10f, 10f, 10f, 10f); update() } }
        val end = System.currentTimeMillis() + 15_000
        while (ui { BufferedImage(330, 430, BufferedImage.TYPE_INT_RGB).also { c.paint(it.createGraphics()) } }.let(::red) == 0) { check(System.currentTimeMillis() < end); Thread.sleep(50) }
        var got: FloatArray? = null
        // A4 in 318 × 418: Maßstab 418/842; linke Kante des Rahmens bei 10 mm
        val s = 418f / 841.89f; val x0 = (330 - 595.28f * s) / 2; val x = x0 + 10 * MM * s
        ui { c.onCrop = { got = it }; fun ev(id: Int, xx: Float) = c.dispatchEvent(MouseEvent(c, id, System.currentTimeMillis(), MouseEvent.BUTTON1_DOWN_MASK, Math.round(xx), 215, 1, false, MouseEvent.BUTTON1))
            ev(MouseEvent.MOUSE_PRESSED, x); ev(MouseEvent.MOUSE_DRAGGED, x0 + 40 * MM * s); ev(MouseEvent.MOUSE_RELEASED, x0 + 40 * MM * s); c.close() }
        assertEquals(40f, got!![0], 1.5f); assertEquals(10f, got[2])
    }
}
