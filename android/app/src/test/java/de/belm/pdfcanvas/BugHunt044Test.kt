package de.belm.pdfcanvas

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDestinationNameTreeNode
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.PI
import kotlin.math.abs

/** Funde der Bugsuche nach 0.43.0 – jeder Test schlägt ohne seinen Fix fehl. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BugHunt044Test {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private lateinit var dir: File

    @Before fun setUp() {
        PDFBoxResourceLoader.init(ctx)
        dir = File(ctx.cacheDir, "hunt044").apply { deleteRecursively(); mkdirs() }
    }

    private fun file(n: String) = File(dir, n)
    private fun near(exp: Double, act: Double) = assertEquals(exp, act, abs(exp) * 1e-9 + 1e-12)
    private fun v(s: String) = EtCalc().eval(s).second

    // ---- PDF-Werkzeuge ----

    /** Zwei Seiten; auf Seite 2 liegen 300 kB Rauschen, das Inhaltsverzeichnis und ein Link zeigen dorthin. */
    private fun secretOnPageTwo() = file("geheim.pdf").also { f ->
        PDDocument().use { d ->
            val a = PDPage(PDRectangle.A4); val b = PDPage(PDRectangle.A4); d.addPage(a); d.addPage(b)
            b.cosObject.setItem(COSName.getPDFName("Geheim"), PDStream(d, ByteArray(300_000).also { java.util.Random(1).nextBytes(it) }.inputStream()))
            val toB = PDPageFitDestination().apply { setPage(b) }
            d.documentCatalog.documentOutline = PDDocumentOutline().apply { addLast(PDOutlineItem().apply { title = "Zwei"; destination = toB }) }
            a.annotations = listOf(PDAnnotationLink().apply { rectangle = PDRectangle(10f, 10f, 50f, 50f); destination = toB })
            d.save(f)
        }
    }

    /** Entfernte Seiten sind wirklich weg – auch wenn das Inhaltsverzeichnis noch auf sie zeigt. */
    @Test fun removedPagesLeaveTheFile() {
        val src = secretOnPageTwo()
        assertTrue(src.length() > 250_000)
        PdfTools.split(ctx, src, listOf(listOf(0))) { _, f -> assertTrue("Teil: ${f.length()} Byte", f.length() < 50_000) }
        val opt = { only: Set<Int>? -> PdfExporter.Options(gridInMargin = false, embed = false, onlyPages = only) }
        val part = file("teil.pdf")
        PdfExporter.export(ctx, src, DocState("a".repeat(64), 2), part, opt(setOf(0)))
        assertTrue("nur Seite 1: ${part.length()} Byte", part.length() < 50_000)
        val cut = file("gekuerzt.pdf")
        PdfExporter.export(ctx, src, DocState("a".repeat(64), 2).apply { removePage(1) }, cut, opt(null))
        assertTrue("Seite 2 gelöscht: ${cut.length()} Byte", cut.length() < 50_000)
        PDDocument.load(cut).use { assertEquals(1, it.numberOfPages) }
    }

    /** Was in Formularfeldern entfernter Seiten stand und ihre Überschriften im Inhaltsverzeichnis steckten weiter in der Datei. */
    @Test fun removedPagesTakeTitlesAndFormValuesAlong() {
        val src = file("formular3.pdf")
        PDDocument().use { d ->
            repeat(3) { d.addPage(PDPage(PDRectangle.A4)) }
            val form = PDAcroForm(d).apply { defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }; defaultAppearance = "/Helv 12 Tf 0 g" }
            d.documentCatalog.acroForm = form
            fun field(name: String, page: Int, value: String) = PDTextField(form).apply {
                partialName = name; val p = d.getPage(page)
                widgets[0].apply { rectangle = PDRectangle(50f, 700f, 200f, 20f); this.page = p }; p.annotations = p.annotations + widgets[0]; setValue(value)
            }
            val group = com.tom_roush.pdfbox.pdmodel.interactive.form.PDNonTerminalField(form).apply { partialName = "gruppe" }
            group.children = listOf(field("a", 0, "offen a").apply { cosObject.setItem(COSName.PARENT, group) }, field("b", 1, "geheim b").apply { cosObject.setItem(COSName.PARENT, group) })
            form.fields = listOf(field("name", 0, "offen"), field("matrikel", 1, "geheim 1234567"), group)
            fun item(t: String, page: Int?, vararg under: PDOutlineItem) = PDOutlineItem().apply { title = t; page?.let { setDestination(d.getPage(it)) }; under.forEach { addLast(it) }; if (under.isNotEmpty()) openNode() }
            d.documentCatalog.documentOutline = PDDocumentOutline().apply {
                addLast(item("Kapitel 1", 0, item("1.1 geheim", 1), item("1.2", 2))); addLast(item("Kapitel 2 geheim", 1)); addLast(item("Anhang geheim", null, item("A geheim", 1)))
                addLast(item("Kapitel 3", 1, item("3.1", 2))); addLast(item("Ohne Ziel", null)); openNode()
            }
            // Angaben für Vorleseprogramme, wie Word sie schreibt: zu jedem Bild und jeder Formel eine Beschreibung
            fun list(vararg e: COSBase) = COSArray().apply { e.forEach { add(it) } }
            fun tag(type: String, page: Int?, alt: String?, kids: COSBase?) = COSDictionary().apply {
                setItem(COSName.S, COSName.getPDFName(type)); page?.let { setItem(COSName.PG, d.getPage(it)) }; alt?.let { setString(COSName.getPDFName("Alt"), it) }; kids?.let { setItem(COSName.K, it) }
            }
            val secret = tag("Figure", 1, "geheim Bild", COSInteger.ZERO)
            d.documentCatalog.cosObject.setItem(COSName.STRUCT_TREE_ROOT, COSDictionary().apply {
                setItem(COSName.TYPE, COSName.STRUCT_TREE_ROOT)
                setItem(COSName.K, tag("Document", null, null, list(tag("Figure", 0, "offen Bild", COSInteger.ZERO), secret, tag("Sect", null, "geheim Abschnitt", list(tag("Formula", 1, "geheim x", null))))))
                setItem(COSName.getPDFName("ParentTree"), COSDictionary().apply { setItem(COSName.getPDFName("Nums"), list(COSInteger.ONE, list(secret))) })
            })
            d.save(src)
        }
        fun titles(n: PDOutlineNode): List<String> = n.children().flatMap { listOf(it.title) + titles(it) }
        PdfTools.split(ctx, src, listOf(listOf(0, 2))) { _, f ->
            val raw = f.readText(Charsets.ISO_8859_1)
            assertEquals("noch in der Datei", emptyList<String>(), Regex("geheim[^)]*").findAll(raw).map { it.value }.toList()); assertTrue("offen Bild" in raw)
            PDDocument.load(f).use { d ->
                assertEquals(listOf("Kapitel 1", "1.2", "Kapitel 3", "3.1", "Ohne Ziel"), titles(d.documentCatalog.documentOutline)); assertEquals(5, d.documentCatalog.documentOutline.openCount)
                assertEquals(listOf("name" to "offen", "gruppe" to "", "gruppe.a" to "offen a"), d.documentCatalog.acroForm.fieldTree.map { it.fullyQualifiedName to (if (it is PDTextField) it.value else "") })
            }
        }
        PdfTools.split(ctx, src, listOf(listOf(0, 1, 2))) { _, f -> PDDocument.load(f).use { d -> assertEquals(9, titles(d.documentCatalog.documentOutline).size); assertEquals(5, d.documentCatalog.acroForm.fieldTree.count()) } }
    }

    /** Skript mit [n] Seiten, Kapitel auf der letzten – angesprungen über den Namen „section.1“, wie LaTeX es schreibt. */
    private fun latex(name: String, n: Int) = file(name).also { f ->
        PDDocument().use { d ->
            repeat(n) { d.addPage(PDPage(PDRectangle.A4)) }
            val last = PDPageFitDestination().apply { setPage(d.getPage(n - 1)) }
            d.documentCatalog.names = PDDocumentNameDictionary(d.documentCatalog).apply { dests = PDDestinationNameTreeNode().apply { names = mapOf("section.1" to last) } }
            fun named() = PDNamedDestination("section.1")
            d.documentCatalog.documentOutline = PDDocumentOutline().apply {
                addLast(PDOutlineItem().apply { title = name; destination = named() })
                addLast(PDOutlineItem().apply { title = "$name Aktion"; action = PDActionGoTo().apply { destination = named() } })
            }
            d.getPage(0).annotations = listOf(PDAnnotationLink().apply { rectangle = PDRectangle(10f, 10f, 50f, 50f); action = PDActionGoTo().apply { destination = named() } })
            d.save(f)
        }
    }

    /** Zwei LaTeX-Skripte zusammengefügt: „section.1“ des zweiten springt in das zweite, nicht in das erste. */
    @Test fun mergedScriptsKeepTheirJumps() {
        val out = file("beide.pdf")
        PdfTools.merge(ctx, listOf(latex("A", 2), latex("B", 3)), out)
        PDDocument.load(out).use { d ->
            fun page(x: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination?) = when (x) {
                is PDNamedDestination -> d.documentCatalog.findNamedDestinationPage(x).retrievePageNumber()
                is com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination -> x.retrievePageNumber()
                else -> -1
            }
            val at = d.documentCatalog.documentOutline.children().map { it.title to page(it.destination ?: (it.action as PDActionGoTo).destination) }
            assertEquals(listOf("A" to 1, "A Aktion" to 1, "B" to 4, "B Aktion" to 4), at)
            val link = d.getPage(2).annotations.first() as PDAnnotationLink
            assertEquals(4, page((link.action as PDActionGoTo).destination))
        }
    }

    private fun form(name: String) = file(name).also { f ->
        PDDocument().use { d ->
            val p = PDPage(PDRectangle.A4); d.addPage(p)
            val form = PDAcroForm(d); d.documentCatalog.acroForm = form
            form.defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
            form.defaultAppearance = "/Helv 12 Tf 0 g"
            val t = PDTextField(form).apply { partialName = "name" }
            form.fields.add(t)
            t.widgets[0].apply { rectangle = PDRectangle(50f, 700f, 300f, 20f); page = p }
            p.annotations = listOf(t.widgets[0])
            d.save(f)
        }
    }

    /** Zeichen, die die Schrift des Formulars nicht hat („č“, „Ω“), stehen trotzdem im Feld – ausgefüllt und eingebrannt. */
    @Test fun formTakesLettersItsFontLacks() {
        for (flat in listOf(false, true)) {
            val out = file("f$flat.pdf")
            PdfTools.fillForm(ctx, form("form.pdf"), out, mapOf("name" to "Kovač 10 kΩ"), flat)
            PDDocument.load(out).use { d ->
                if (!flat) {
                    val t = d.documentCatalog.acroForm.getField("name") as PDTextField
                    assertEquals("Kovač 10 kΩ", t.value)
                    // was man sieht, ist die Darstellung des Feldes: einbrennen und lesen
                    d.documentCatalog.acroForm.flatten()
                }
                assertTrue(PDFTextStripper().getText(d).contains("Kovač 10 kΩ"))
            }
        }
    }

    /** Ein Zeichen, das keine Schrift kann: Meldung mit dem Feld statt „fertig“ mit leerem Feld. */
    @Test fun formSaysWhichFieldFailed() {
        try {
            PdfTools.fillForm(ctx, form("form.pdf"), file("x.pdf"), mapOf("name" to "漢字"), true)
            fail("hätte sich melden müssen")
        } catch (e: IllegalArgumentException) { assertTrue(e.message!!, e.message!!.contains("name")) }
    }

    /** Mail-Links bleiben Mail-Links (nicht „https://mailto:…“). */
    @Test fun mailLinksStayMailLinks() {
        fun href(t: String) = PageLink(0f, 0f, 1f, 1f, "url:$t").href
        assertEquals("mailto:a@b.de", href("mailto:a@b.de"))
        assertEquals("https://b.de/x", href("b.de/x"))
        assertEquals("http://b.de", href("http://b.de"))
        assertEquals("https://b.de:8080", href("b.de:8080"))
    }

    // ---- Rechnen ----

    /** „0.125 kg“ ist eine Kommazahl, kein Tausender. */
    @Test fun leadingZeroIsNeverAThousand() {
        near(0.125, QuickConvert.num("0.125")!!); near(-0.125, QuickConvert.num("-0.125")!!)
        near(1500.0, QuickConvert.num("1.500")!!); near(1234567.0, QuickConvert.num("1.234.567")!!)
    }

    @Test fun horsepowerIsNotPs() {
        fun done(s: String) = (QuickConvert.answer(s, null) as QuickConvert.Answer.Done).text
        assertEquals("100 hp = 74,57 kW", done("100 hp in kW"))
        assertEquals("100 PS = 73,5499 kW", done("100 PS in kW"))
    }

    private fun solve(f: String, vals: Map<String, String>, x: String) =
        Units.solve(Units.parseEq(f)!!, vals.mapValues { Units.value(it.value)!! }, x)?.let { Units.show(it.q) }

    /** Vorzeichenwechsel an einer Polstelle ist keine Lösung. */
    @Test fun solverSkipsPoles() {
        assertEquals("300 Ω", solve("R2=R·R1/(R1−R)", mapOf("R2" to "200Ω", "R" to "120Ω"), "R1"))
        assertEquals("300 mm", solve("b=f·g/(g−f)", mapOf("b" to "20cm", "f" to "12cm"), "g"))
        assertTrue(solve("tan(φ)=X/R", mapOf("X" to "200Ω", "R" to "100Ω"), "φ")!!.startsWith("63,4"))
    }

    /** Sehr große und sehr kleine Zahlen teilen, ohne dass das Quadrat überläuft; √(1/(−4)) bleibt +0,5j. */
    @Test fun divisionOfHugeNumbers() {
        near(9900.0, v("100!/98!").re); near(4950.0, v("100!/(98!·2!)").re)
        val f = v("100!").re
        assertEquals(1 / f, v("1/100!").re, 1e-170)
        assertEquals(1e200, v("1/10^(−200)").re, 1e190)
        near(0.5, v("√(1/(−4))").im)
        try { v("1/0"); fail("Division durch 0") } catch (_: CalcError) {}
    }

    /** Rnd rundet auf genau das, was dasteht. */
    @Test fun rndMatchesTheDisplay() {
        CasioFmt.mode = 2; CasioFmt.n = 2
        try {
            for (x in listOf(1.005, 2.675, -1.005, 1.0049)) assertEquals(CasioFmt.show(x), CasioFmt.show(CasioFmt.round(x)))
            assertEquals(1.01, CasioFmt.round(1.005), 1e-12)
            CasioFmt.mode = 3; CasioFmt.n = 3
            assertEquals(1010.0, CasioFmt.round(1005.0), 1e-9)
        } finally { CasioFmt.mode = 0; CasioFmt.n = 4 }
    }

    /** So gerechnet, wie es dasteht: ‖ bindet schwächer als mal und geteilt. */
    @Test fun parallelIsDrawnAsCalculated() {
        near(100.0 * 50 / 150, v("100‖100/2").re)
        assertEquals("100 \\parallel \\frac{100}{2}", MathPretty.toFormula("100‖100/2"))
        assertEquals("\\frac{100}{2} \\parallel 100", MathPretty.toFormula("100/2‖100"))
        assertEquals("1 + 2 \\parallel 3", MathPretty.toFormula("1+2‖3"))
    }

    // ---- Graph ----

    private fun roots(f: String, a: Double, b: Double) = GraphMath(emptyMap(), deg = false)
        .points(listOf(GraphFn(f, 0)), a, b, 12.0, roots = true, extrema = false, infl = false, cross = false).map { it.x }

    /** Nullstellen, die die Achse nur berühren. */
    @Test fun touchingRoots() {
        val r = roots("1+cos(x)", -5.0, 5.0)
        assertEquals(2, r.size); assertEquals(-PI, r[0], 1e-5); assertEquals(PI, r[1], 1e-5)
        assertEquals(0.0, roots("x^2", -9.7, 10.1).single(), 1e-5)
        assertTrue(roots("x^2+0,001", -9.7, 10.1).isEmpty())
        assertTrue(roots("0", -5.0, 5.0).isEmpty())   // überall 0: keine 600 Punkte
    }

    @Test fun tableReachesTheEnd() {
        val gv = GraphView(ctx).apply { math = GraphMath(emptyMap(), false); fns = listOf(GraphFn("x", 0)); x0 = 0.0; x1 = 28.0 }
        val xs = gv.table(21).map { it.first }
        assertEquals(0.0, xs.first(), 0.0); assertEquals(28.0, xs.last(), 1e-9)
    }

    /** Steile Gerade: im Bild steht auch die Kurve, nicht nur ihr Name. */
    @Test fun steepCurveIsDrawn() {
        fun curve(f: String): List<Stroke> = GraphRender.build(GraphSpec(listOf(GraphFn(f, 0xFF123456.toInt())), -10.0, 10.0, -6.0, 6.0,
            BooleanArray(4), false, 300f, 200f, emptyMap())).strokes.filter { it.color == 0xFF123456.toInt() }
        for (f in listOf("100x", "1000x")) {
            val s = curve(f).single()
            assertTrue("$f: ${s.minY} … ${s.maxY}", s.minY < 5f && s.maxY > 195f)
        }
        // Polstellen bleiben offen: tan(x) hat keine senkrechten Striche
        for (s in curve("tan(x)")) for (i in 1 until s.n) if (s.w(i - 1) > 0f && s.w(i) > 0f) assertTrue(abs(s.y(i) - s.y(i - 1)) < 200f)
    }

    /** Eine Konstante 1000: Die Achse zeigt 999,5 – 1000 – 1000,5 und nicht dreimal fast dasselbe. */
    @Test fun axisLabelsDiffer() {
        assertEquals(listOf("999,5", "1000", "1000,5"), listOf(999.5, 1000.0, 1000.5).map { GraphMath.short(it, 2.0) })
        assertEquals("1235", GraphMath.short(1234.567, 5000.0)); assertEquals("0", GraphMath.short(1e-15, 2.0))
    }

    // ---- Rechner-Fenster ----

    private fun all(x: View): List<View> = listOf(x) + if (x is ViewGroup) (0 until x.childCount).flatMap { all(x.getChildAt(it)) } else emptyList()
    private fun View.tap(label: String) = all(this).filterIsInstance<TextView>().first { it.text.toString() == label }.performClick()
    private fun press(p: CalcPanel, k: String) { CalcPanel::class.java.getDeclaredMethod("press", String::class.java).apply { isAccessible = true }.invoke(p, k) }
    private fun clip() = (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString()

    /** Tastatur-Modus: „Kopieren“ rechnet erst, was dasteht – sonst landete das vorige Ergebnis in der Zwischenablage. */
    @Test fun copyTakesWhatIsTyped() {
        val p = CalcPanel(ctx, EtCalc(), {}, {})
        val kb = Class.forName("de.belm.pdfcanvas.CalcCasioKt").getDeclaredField("calcKb").apply { isAccessible = true }
        kb.setBoolean(null, true)
        try {
            val v = p.build(400)
            val input = all(v).filterIsInstance<EditText>().first()
            input.setText("6*7"); v.tap("Kopieren"); assertEquals("42", clip())
            input.setText("2+3"); v.tap("Kopieren"); assertEquals("5", clip())
            input.setText("5 km in m"); v.tap("Kopieren"); assertEquals("5.000 m", clip())
            input.setText("3*"); v.tap("Kopieren"); assertEquals("5.000 m", clip())   // unfertig: nichts kopieren
        } finally { kb.setBoolean(null, false) }
    }

    /** STO und Rnd nehmen die getippte Rechnung, nicht das vorige Ergebnis. */
    @Test fun storeTakesWhatIsTyped() {
        val calc = EtCalc()
        val p = CalcPanel(ctx, calc, {}, {}); p.build(400)
        p.preset("7"); press(p, "#=")
        p.preset("8×2"); press(p, "#STO"); press(p, "A")
        assertEquals(16.0, calc.vars["A"]!!.re, 0.0)
        CasioFmt.mode = 2; CasioFmt.n = 2
        try { p.preset("1/3"); press(p, "#RND"); assertEquals(0.33, calc.ans!!.re, 1e-12) } finally { CasioFmt.mode = 0; CasioFmt.n = 4 }
        p.preset("3×"); press(p, "#STO"); press(p, "B")   // unfertig: nichts speichern
        assertEquals(null, calc.vars["B"])
    }
}
