package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.AnnotImport
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.PageLink
import de.belm.pdfcanvas.PageRef
import de.belm.pdfcanvas.PdfExporter
import de.belm.pdfcanvas.Shape
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.TextBox
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.Tool
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSInteger
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSNull
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/** Die eigene, seit dem Speichern unveränderte PDF gilt beim Öffnen nie als „woanders geändert“ – egal, wie das Skript aufgebaut ist. */
class OwnFileTest {
    private val tmp = Files.createTempDirectory("own").toFile()
    private val ctx = Context(File(tmp, "pc")).also { Fonts.init(it) }
    private val store = Store(ctx)
    private val img = File(ctx.filesDir, "img").apply { mkdirs() }

    private fun pdf(name: String, build: (PDDocument) -> Unit) = File(tmp, "$name.pdf").also { f -> PDDocument().use { d -> build(d); d.save(f) } }
    private fun page(d: PDDocument, box: PDRectangle = PDRectangle.A4, rot: Int = 0, text: String = "Seite") = PDPage(box).also { p ->
        d.addPage(p); if (rot != 0) p.cosObject.setInt(COSName.ROTATE, rot)
        PDPageContentStream(d, p).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(box.lowerLeftX + 72f, box.lowerLeftY + 300f); cs.showText(text); cs.endText() }
    }
    private fun nums(vararg v: Float) = COSArray().apply { setFloatArray(v) }
    private fun annot(sub: String, name: String? = null, more: COSDictionary.() -> Unit = {}) = PDAnnotation.createAnnotation(COSDictionary().apply {
        setItem(COSName.TYPE, COSName.ANNOT); setName(COSName.SUBTYPE, sub); setItem(COSName.RECT, nums(100f, 100f, 200f, 160f)); setItem(COSName.C, nums(1f, 0f, 0f))
        name?.let { setString(COSName.NM, it) }; more()
    })
    private fun foreign(rot: Int) = listOf(
        annot("Ink", "x1") { setItem(COSName.getPDFName("InkList"), COSArray().apply { add(nums(110f, 110f, 150f, 150f, 180f, 120f)) }) },
        annot("Highlight") { setItem(COSName.getPDFName("QuadPoints"), nums(100f, 160f, 200f, 160f, 100f, 100f, 200f, 100f)) },
        annot("FreeText", "t$rot") { setString(COSName.CONTENTS, "fremder Text"); setString(COSName.DA, "0 0 0 rg /Helv 12 Tf"); removeItem(COSName.C) },
        annot("Text", "n") { setString(COSName.CONTENTS, "Notiz") }, annot("Text"), annot("Stamp", "st"), annot("Square"), annot("Popup"),
        annot("Line") { setItem(COSName.getPDFName("L"), nums(100f, 100f, 200f, 160f)) }, annot("Ink", "leer") { setItem(COSName.getPDFName("InkList"), COSArray()) },
        annot("Link", "l"), annot("Highlight", "krumm") { setItem(COSName.getPDFName("QuadPoints"), nums(1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f)) })

    private fun sources(): List<File> = listOf(
        pdf("einfach") { d -> repeat(3) { page(d, text = "Seite $it") } },
        pdf("gedreht") { d -> for (r in listOf(0, 90, 180, 270, -90, 450, 45)) page(d, rot = r) },
        pdf("Kasten") { d -> for (r in listOf(0, 90, 180, 270)) page(d, PDRectangle(-50f, -20f, 700f, 900f), r).cropBox = PDRectangle(10f, 30f, 400f, 500f) },
        pdf("fremd") { d -> for (r in listOf(0, 90, 180, 270)) page(d, rot = r).annotations = foreign(r) },
        // zwei Seiten mit derselben Liste für Inhalt und Anmerkungen – von Hand, PDFBox schriebe sie einzeln
        File(tmp, "gemeinsam.pdf").also { f ->
            val page = "<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Contents 5 0 R/Annots 6 0 R>>"; val b = StringBuilder("%PDF-1.4\n")
            val at = listOf("<</Type/Catalog/Pages 2 0 R>>", "<</Type/Pages/Kids[3 0 R 4 0 R]/Count 2>>", page, page, "[7 0 R]", "[8 0 R]", "<</Length 14>>\nstream\n72 72 99 9 re f\nendstream",
                "<</Type/Annot/Subtype/Stamp/Rect[100 100 200 160]/NM(s)>>").mapIndexed { i, o -> b.length.also { b.append("${i + 1} 0 obj\n$o\nendobj\n") } }
            val x = b.length; b.append("xref\n0 ${at.size + 1}\n0000000000 65535 f \n"); at.forEach { b.append("%010d 00000 n \n".format(it)) }
            f.writeText("${b}trailer\n<</Root 1 0 R/Size ${at.size + 1}>>\nstartxref\n$x\n%%EOF\n")
        },
        pdf("Annots-leer") { d -> repeat(2) { page(d).cosObject.setItem(COSName.ANNOTS, COSArray()) }; page(d).cosObject.setItem(COSName.ANNOTS, COSNull.NULL) },
        pdf("Annots-null") { d -> repeat(2) { page(d).cosObject.setItem(COSName.ANNOTS, COSArray().apply { add(COSNull.NULL); add(annot("Stamp", "s")) }) } },
        pdf("Annots-Muell") { d -> repeat(2) { page(d).cosObject.setItem(COSName.ANNOTS, COSArray().apply { add(annot("Stamp", "s")); add(COSInteger.ONE) }) } },
        pdf("Annots-ohne-Art") { d -> repeat(2) { page(d).annotations = listOf(annot("Stamp", "s"), annot("x").also { it.cosObject.removeItem(COSName.SUBTYPE) }) } },
        pdf("verschachtelt") { d ->
            repeat(4) { page(d) }
            val root = d.pages.cosObject; val kids = root.getDictionaryObject(COSName.KIDS) as COSArray
            val all = (0 until kids.size()).map { kids.getObject(it) as COSDictionary }; val top = COSArray()
            for ((k, two) in all.chunked(2).withIndex()) top.add(COSDictionary().apply {
                setItem(COSName.TYPE, COSName.PAGES); setItem(COSName.PARENT, root); setInt(COSName.COUNT, two.size); setInt(COSName.ROTATE, 90 * k)
                setItem(COSName.MEDIA_BOX, nums(0f, 0f, 500f, 700f)); setItem(COSName.KIDS, COSArray().also { a -> two.forEach { p -> a.add(p) } })
                two.forEach { p -> p.setItem(COSName.PARENT, this); p.removeItem(COSName.MEDIA_BOX); p.removeItem(COSName.CROP_BOX) }
            })
            root.setItem(COSName.KIDS, top)
        },
        pdf("Seite-doppelt") { d -> val p = page(d); page(d); (d.pages.cosObject.getDictionaryObject(COSName.KIDS) as COSArray).add(p.cosObject); d.pages.cosObject.setInt(COSName.COUNT, 3) },
        // Vorlage ist selbst schon einmal mit PDF Canvas gespeichert (zum Weitergeben, ohne Notizen): die Anmerkungen heißen wie eigene
        File(tmp, "weitergegeben.pdf").also { f ->
            val src = pdf("vorher") { d -> for (r in listOf(0, 90, 0)) page(d, rot = r).also { if (r == 0) it.annotations = foreign(0) } }
            val s = store.importFile(src); val st = DocState(s, 3); fill(st, Random(5), false)
            PdfExporter.export(ctx, store.pdfFile(s), st, f, PdfExporter.Options(true, imgDir = img, embed = false, annots = true, textAnnots = true))
        },
    )

    private fun stroke(r: Random) = when (r.nextInt(8)) {
        0 -> Stroke(Tool.PEN, 0xFF102030.toInt()).apply { val x = r.nextFloat() * 400; val y = r.nextFloat() * 600; add(x, y, 1f); add(x + 60, y, 1f); add(x + 60, y + 40, 1f); add(x, y + 40, 1f); add(x, y, 1f) }
            .let { Stroke(it.tool, it.color, it.pts, it.n, Shape.RECT, if (r.nextBoolean()) 0x33102030 else 0, r.nextBoolean()) }
        1 -> Stroke(Tool.PEN, 0xFF0D33BF.toInt()).apply { add(r.nextFloat() * 500, r.nextFloat() * 700, 2f) }          // ein Punkt
        2 -> Stroke(Tool.PEN, 0xFF0D33BF.toInt()).apply { add(5f, 5f, 0f); add(9f, 9f, 0f) }                           // nur Trenner, unsichtbar
        else -> Stroke(if (r.nextInt(4) == 0) Tool.MARKER else if (r.nextInt(6) == 0) Tool.TAPE else Tool.PEN, if (r.nextBoolean()) 0xFF0D33BF.toInt() else 0x80C01020.toInt()).apply {
            var x = r.nextFloat() * 520 - 20; var y = r.nextFloat() * 720 - 20
            repeat(2 + r.nextInt(25)) { if (r.nextInt(12) == 0) add(x, y, 0f); add(x, y, 0.6f + r.nextFloat() * 3); x += r.nextFloat() * 14 - 5; y += r.nextFloat() * 14 - 6 }
        }
    }

    private fun fill(s: DocState, r: Random, turn: Boolean) {
        if (turn && r.nextInt(3) == 0) for (k in 0..r.nextInt(3)) {
            val p = r.nextInt(s.layout.size)
            when (r.nextInt(4)) {
                0 -> s.layout[p] = s.layout[p].rotated(90 * (1 + r.nextInt(3)))
                1 -> if (s.layout.size > 1) s.layout.removeAt(p)
                2 -> s.layout.add(p, PageRef(s.nextId(), -1, 0, 595f, 842f))
                3 -> s.layout.add(r.nextInt(s.layout.size), s.layout.removeAt(p))
            }
        }
        for (ref in s.layout) {
            if (r.nextInt(4) == 0) continue
            val pg = s.page(ref.id)
            repeat(r.nextInt(12)) { pg.strokes.add(stroke(r)) }
            if (r.nextInt(3) == 0) { pg.marginPt = 100f; if (r.nextBoolean()) { pg.marginL = 40f; pg.marginT = 30f } }
            for (k in TextKind.entries) if (r.nextInt(4) == 0) pg.texts.add(TextBox(r.nextFloat() * 400, r.nextFloat() * 600, 6f + r.nextInt(30), 0xFF1A1A1A.toInt(), when (k) {
                TextKind.GRAPH -> "{\"f\":[\"x^2\"]}"; TextKind.TABLE -> "a\tb\nc\td"; TextKind.FORMULA -> "a/b^2"; else -> listOf("Hallo\nWelt ", "  ", "ä€ß 😀 → Ω", "Zeile\r\nzwei")[r.nextInt(4)] }, k,
                wrapW = if (k == TextKind.TEXT && r.nextBoolean()) 90f else 0f))
            repeat(r.nextInt(3)) { val x = r.nextFloat() * 400; val y = r.nextFloat() * 600
                pg.highlights.add(Highlight(if (r.nextInt(9) == 0) floatArrayOf() else floatArrayOf(x, y, x + 80, y + 12, x, y + 14, x + 50, y + 26), 0xFFFFD54F.toInt(), "Text", r.nextInt(4))) }
            if (r.nextInt(3) == 0) pg.links.add(PageLink(10f, 10f, 90f, 40f, if (r.nextBoolean()) "page:${s.layout[r.nextInt(s.layout.size)].id}" else "url:example.org"))
        }
    }

    /** Zwei Seiten teilen sich eine Liste (Anmerkungen, Inhalt) oder sind dieselbe Seite: was man auf die eine schreibt, steht in der PDF nur auf ihr. */
    @Test fun notesStayOnTheirPage() {
        val wrong = ArrayList<String>()
        for (f in sources().filter { it.nameWithoutExtension in listOf("gemeinsam", "Seite-doppelt") }) for (annots in listOf(true, false)) {
            val sha = store.importFile(f); val n = PDDocument.load(f).use { it.numberOfPages }
            val st = DocState(sha, n).apply { page(0).strokes.add(Stroke(Tool.PEN, 0xFF0D33BF.toInt()).apply { add(100f, 100f, 2f); add(200f, 120f, 2f) }) }
            val out = File(tmp, "eine.pdf"); PdfExporter.export(ctx, f, st, out, PdfExporter.Options(true, imgDir = img, annots = annots, saved = 1000L))
            fun look(x: File) = PDDocument.load(x).use { d -> d.pages.map { p -> p.annotations.count { it.annotationName?.startsWith("pdfcanvas-") == true } to p.contents.use { it.readBytes().size } } }
            val was = look(f); val now = look(out)
            for (k in 1 until n) if (now[k].first != 0 || now[k].second > was[k].second + 8) wrong += "${f.name} annots=$annots Seite ${k + 1}: ${now[k]} statt ${was[k]}"
            if (if (annots) now[0].first != 1 else now[0].second <= was[0].second + 8) wrong += "${f.name} annots=$annots: auf Seite 1 fehlt der Strich"
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    @Test fun ownFileIsNeverSeenAsChanged() {
        val fails = LinkedHashMap<String, Int>(); var runs = 0
        for (f in sources()) for (embed in listOf(false, true)) {
            val ctx = Context(File(tmp, "g-${f.name}-$embed")); val store = Store(ctx); val sha = store.importFile(f)
            AnnotImport.prepare(ctx, store, sha, embed)
            val base = store.inkJson(sha); val n = PDDocument.load(store.pdfFile(sha)).use { it.numberOfPages }
            for (seed in 1..12) {
                val r = Random(seed * 31 + f.name.hashCode()); val st = if (base != null) DocState.fromJson(store.parseInk(base), n) else DocState(sha, n)
                fill(st, r, turn = true)
                val out = File(tmp, "out.pdf"); val json = st.toJsonText(1000L + seed); val annots = r.nextInt(5) > 0; val tx = r.nextBoolean()
                val opt = PdfExporter.Options(true, imgDir = img, annots = annots, saved = 1000L + seed, textAnnots = tx, notesJson = json)
                val why = runCatching {
                    PdfExporter.export(ctx, store.pdfFile(sha), st, out, opt)
                    val e = PdfExporter.readEmbedded(ctx, out, ctx.cacheDir, img) { false }
                    val ch = e.changes
                    when {
                        e.source != sha || e.notes == null -> "Notizen fehlen"
                        e.unsafe || ch == null -> "Seiten geändert"
                        ch.kept > 0 -> "fremde Kommentare (${ch.kept})"
                        ch.pages.values.any { !it.isEmpty } -> "Änderungen: " + ch.pages.values.filter { !it.isEmpty }.joinToString { p -> "Striche ${p.strokes.size} Texte ${p.texts.map { it.old[0].kind }} Mark ${p.highlights.size} neu ${p.added.size}" }.take(90)
                        else -> null
                    }
                }.getOrElse { "Fehler $it" }
                runs++
                if (why != null) fails.merge("${f.name} eingebettet=$embed: $why", 1, Int::plus)
            }
        }
        assertTrue(fails.isEmpty(), "$runs Läufe, Fehlalarme:\n" + fails.entries.sortedByDescending { it.value }.take(60).joinToString("\n") { "${it.value}× ${it.key}" })
    }
}
