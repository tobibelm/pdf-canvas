package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.*
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.common.PDRectangle
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Was auf dem Bildschirm steht, steht in der gespeicherten PDF an derselben Stelle – auch auf gedrehten/beschnittenen Seiten mit Rand. */
class ExportPlaceTest {
    private val tmp: File = Files.createTempDirectory("pdfc-ex").toFile()
    private val ctx = Context(File(tmp, "app")).also { L.init(it); Fonts.init(it) }

    @Test fun inkLandsWhereItWasDrawn() {
        val fails = ArrayList<String>()
        for (pdfRot in listOf(0, 90, 180, 270)) for (crop in listOf(false, true)) for (appRot in listOf(0, 90, 180, 270)) for (annots in listOf(false, true)) for (margin in listOf(false, true)) {
            val name = "rot$pdfRot-crop$crop-app$appRot-annots$annots-rand$margin"
            val f = File(tmp, "$name.pdf")
            PDDocument().use { d -> d.addPage(PDPage(PDRectangle.A4).apply { rotation = pdfRot; if (crop) cropBox = PDRectangle(50f, 100f, 400f, 500f) }); d.save(f) }
            val (w0, h0) = PdfPages(f).let { p -> p.sizes[0].also { p.close() } }
            val (w, h) = if (appRot % 180 != 0) h0 to w0 else w0 to h0
            val d = DocState("b".repeat(64), 1); d.layout[0] = PageRef(0, 0, appRot)
            val pg = d.page(0); val (l, t) = if (margin) 60f to 40f else 0f to 0f
            if (margin) { pg.marginL = l; pg.marginT = t; pg.marginPt = 80f; pg.marginB = 30f }
            val x = w * 0.25f; val y = h * 0.15f
            pg.strokes.add(Stroke(Tool.PEN, 0xFFFF0000.toInt()).apply { add(x, y, 8f); add(x + 20f, y, 8f) })
            pg.highlights.add(Highlight(floatArrayOf(w * 0.6f, h * 0.7f, w * 0.6f + 40f, h * 0.7f + 14f), 0xFF00FF00.toInt(), "", Highlight.HL_MARK))
            pg.texts.add(TextBox(w * 0.3f, h * 0.45f, 24f, 0xFF0000FF.toInt(), "MMMM", TextKind.TEXT))
            val out = File(tmp, "$name-out.pdf")
            try { PdfExporter.export(ctx, f, d, out, PdfExporter.Options(gridInMargin = false, defaultPaper = Paper.DEFAULT, imgDir = tmp, annots = annots, textAnnots = annots)) } catch (e: Throwable) { fails.add("$name: $e"); continue }
            val img = PDDocument.load(out).use { org.apache.pdfbox.rendering.PDFRenderer(it).renderImage(0, 3f) }
            val tw = w + l + (if (margin) 80f else 0f); val th = h + t + (if (margin) 30f else 0f)
            if (abs(img.width / 3f - tw) > 1 || abs(img.height / 3f - th) > 1) fails.add("$name: Seite ${img.width}x${img.height} statt ${tw}x$th")
            fun box(ok: (Int, Int, Int) -> Boolean): FloatArray? {
                var x0 = 9999; var y0 = 9999; var x1 = -1; var y1 = -1
                for (yy in 0 until img.height) for (xx in 0 until img.width) { val c = img.getRGB(xx, yy); if (ok(c shr 16 and 255, c shr 8 and 255, c and 255)) { x0 = minOf(x0, xx); y0 = minOf(y0, yy); x1 = maxOf(x1, xx); y1 = maxOf(y1, yy) } }
                return if (x1 < 0) null else floatArrayOf(x0 / 3f - l, y0 / 3f - t, (x1 + 1) / 3f - l, (y1 + 1) / 3f - t)
            }
            fun near(what: String, got: FloatArray?, want: FloatArray, tol: Float) { if (got == null) fails.add("$name: $what fehlt") else if ((0..3).any { abs(got[it] - want[it]) > tol }) fails.add("$name: $what bei ${got.toList()} statt ${want.toList()}") }
            near("Strich", box { r, g, b -> r > 200 && g < 90 && b < 90 }, floatArrayOf(x - 4f, y - 4f, x + 24f, y + 4f), 1f)
            near("Markierung", box { r, g, b -> g > 200 && r < 200 && b < 200 }, floatArrayOf(w * 0.6f, h * 0.7f, w * 0.6f + 40f, h * 0.7f + 14f), 4f)
            val tb = pg.texts[0].bounds()
            box { r, g, b -> b > 200 && r < 90 && g < 90 }.let { g -> if (g == null) fails.add("$name: Text fehlt") else if (g[0] < tb.left - 3 || g[1] < tb.top - 3 || g[2] > tb.right + 3 || g[3] > tb.bottom + 3 || g[2] - g[0] < g[3] - g[1]) fails.add("$name: Text bei ${g.toList()} statt $tb") }
        }
        assertTrue(fails.isEmpty(), "${fails.size} Fehler\n" + fails.take(12).joinToString("\n"))
    }

    /** Fetter Text war ungleichmäßig: Je nach Lage auf dem Bildschirm wurde ein Buchstabe dick, der nächste blieb dünn. */
    @Test fun boldLettersAreAllEquallyBold() {
        fun ink(style: Int): List<Pair<Int, Int>> {
            val b = java.awt.image.BufferedImage(900, 60, java.awt.image.BufferedImage.TYPE_INT_RGB); val g = b.createGraphics()
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(java.awt.RenderingHints.KEY_FRACTIONALMETRICS, java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON)
            g.scale(1.34, 1.34); Ink2D.drawText(g, TextBox(4f, 10f, 12f, 0xFFFFFFFF.toInt(), "l ".repeat(40), spans = intArrayOf(0, 80, style)))
            // Helligkeit je Spalte; zusammenhängende Spalten = ein Buchstabe (Anfang, Summe)
            val out = ArrayList<Pair<Int, Int>>(); var sum = 0; var from = 0
            for (x in 0 until b.width) {
                val c = (0 until b.height).sumOf { b.getRGB(x, it) and 255 }
                if (c > 0) { if (sum == 0) from = x; sum += c } else if (sum > 0) { out.add(from to sum); sum = 0 }
            }
            return out
        }
        val bold = ink(TextLayout.BOLD); val plain = ink(0); val b = bold.map { it.second }
        assertEquals(40, bold.size); assertTrue(b.max() < b.min() * 1.1f, b.toString()); assertTrue(b.min() > plain.maxOf { it.second } * 1.2f, "$b $plain")
        bold.forEachIndexed { i, (x, _) -> assertTrue(x - plain[i].first in -1..1, "Buchstabe $i: $x statt ${plain[i].first}") }
    }

    /** Ein Blatt mit [t] exportiert: Zeichen mit ihrer Lage und die Seite als Bild (4-fach). */
    private fun exported(t: TextBox): Pair<List<org.apache.pdfbox.text.TextPosition>, java.awt.image.BufferedImage> {
        val f = File(tmp, "z.pdf"); PDDocument().use { d -> d.addPage(PDPage(PDRectangle.A4)); d.save(f) }
        val d = DocState("e".repeat(64), 1); d.page(0).texts.add(t)
        val out = File(tmp, "z-out.pdf"); PdfExporter.export(ctx, f, d, out, PdfExporter.Options(gridInMargin = false, defaultPaper = Paper.DEFAULT, imgDir = tmp))
        val at = ArrayList<org.apache.pdfbox.text.TextPosition>()
        return PDDocument.load(out).use { p ->
            object : org.apache.pdfbox.text.PDFTextStripper() { override fun processTextPosition(c: org.apache.pdfbox.text.TextPosition) { at.add(c) } }.getText(p)
            at to org.apache.pdfbox.rendering.PDFRenderer(p).renderImage(0, 4f)
        }
    }
    private fun screen(t: TextBox, like: java.awt.image.BufferedImage) = java.awt.image.BufferedImage(like.width, like.height, java.awt.image.BufferedImage.TYPE_INT_RGB).also { b ->
        b.createGraphics().run { color = java.awt.Color.WHITE; fillRect(0, 0, b.width, b.height); scale(4.0, 4.0); setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            setRenderingHint(java.awt.RenderingHints.KEY_FRACTIONALMETRICS, java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON); Ink2D.drawText(this, t) }
    }
    private fun java.awt.image.BufferedImage.dark(x: Int, y: Int) = getRGB(x, y) and 255 < 110

    /** „✓“, „⇒“, „10⁻³“ standen im PDF als „?“, „∠“ als „<“ – in der Handschrift-Schrift auch „Ω“ als „Ohm“ und „→“ als „->“. Der PC zeigte Kästchen. */
    @Test fun everyTypedCharacterReachesThePdf() {
        val s = "230 V ∠ 30° ✓ ⇒ Ω→π 10⁻³ x∈ℝ √2 Ende"; val fails = ArrayList<String>()
        for (font in listOf(FontLib.SANS, "", "bld:Caveat-Regular.ttf", "bld:FiraMono-Regular.ttf")) for (kind in listOf(TextKind.TEXT, TextKind.TABLE, TextKind.CODE)) {
            val t = TextBox(60f, 300f, 14f, 0xFF000000.toInt(), s, kind, font = font); val (at, pdf) = exported(t); val name = "$kind „$font“"
            val got = at.joinToString("") { it.unicode }.filter { it != ' ' }
            if (got != s.filter { it != ' ' }) { fails.add("$name: $got"); continue }
            // jedes Zeichen steht, wo der Bildschirm es zeigt
            if (kind == TextKind.TEXT) { val l = t.layout(); at.filter { it.unicode != " " }.zip(s.indices.filter { s[it] != ' ' }).forEach { (c, i) ->
                val x = t.x + l.carets!![2 * i]; if (abs(c.xDirAdj - x) > 0.6f) fails.add("$name: „${c.unicode}“ bei ${c.xDirAdj} statt $x") } }
            if (kind == TextKind.CODE) continue   // im PDF Courier, am Bildschirm die Festbreitenschrift des Systems
            val scr = screen(t, pdf); val area = (290 * 4 until 325 * 4).flatMap { y -> (56 * 4 until 420 * 4).map { x -> x to y } }
            val ink = area.count { (x, y) -> pdf.dark(x, y) }
            // versetzte Ränder zählen nicht: nur Punkte ohne dunklen Nachbarn im anderen Bild
            fun lone(a: java.awt.image.BufferedImage, b: java.awt.image.BufferedImage) = area.count { (x, y) -> a.dark(x, y) && (-2..2).none { dx -> (-2..2).any { dy -> b.dark(x + dx, y + dy) } } }
            val other = lone(pdf, scr) + lone(scr, pdf)
            if (other > ink / 50) fails.add("$name: Bildschirm und PDF weichen in $other von $ink Punkten ab")
        }
        assertTrue(fails.isEmpty(), "${fails.size} Fehler\n" + fails.take(14).joinToString("\n"))
    }

    /** Emojis standen im PDF als „??“. Sie kommen als Bild hinein, der Text danach bleibt an seinem Platz. */
    @Test fun emojisReachThePdfAsPictures() {
        val s = "gut 👍 so 👨‍💻 ja"; val t = TextBox(60f, 300f, 14f, 0xFF000000.toInt(), s, TextKind.TEXT, font = FontLib.SANS); val (at, pdf) = exported(t); val l = t.layout()
        assertEquals("gutsoja", at.joinToString("") { it.unicode }.filter { it != ' ' })
        for (w in listOf("so", "ja")) assertEquals(t.x + l.carets!![2 * s.indexOf(w)], at.first { it.unicode == w.take(1) && it.xDirAdj > 90f || it.unicode == "j" && w == "ja" }.xDirAdj, 0.6f, w)
        for (e in listOf("👍", "👨‍💻")) {
            val i = s.indexOf(e); val x0 = ((t.x + l.carets!![2 * i]) * 4).toInt(); val x1 = ((t.x + l.carets!![2 * (i + e.length)]) * 4).toInt()
            assertTrue(x1 - x0 > 20 && (x0..x1).any { x -> (300 * 4 until 320 * 4).any { y -> pdf.dark(x, y) } }, "$e fehlt ($x0..$x1)")
        }
    }

    /** Ein Tabulatorzeichen (Tab-Taste der Bildschirmtastatur, aus Excel eingefügt) stand im PDF als „?“. */
    @Test fun tabsAreGapsInThePdf() {
        val s = "a\tb \u00ADc"; val t = TextBox(60f, 300f, 14f, 0xFF000000.toInt(), s, TextKind.TEXT, font = FontLib.SANS); val (at, _) = exported(t)
        assertEquals("abc", at.joinToString("") { it.unicode }.filter { it != ' ' })
        assertEquals(t.x + t.layout().carets!![4], at.first { it.unicode == "b" }.xDirAdj, 0.3f); assertTrue(at.first { it.unicode == "b" }.xDirAdj > 60f + 9f)
    }

    /** Eine längere Notiz lief beim Tippen rechts aus dem Bild, und „PDF – Eingebrannt“ schnitt sie am Seitenrand ab; am rechten Rand blieb fast nichts übrig. */
    @Test fun longNotesStayOnThePage() {
        val s = "Prüfungsrelevant: Kapitel 3 bis 5, ohne den Beweis auf Folie 12. Die Herleitung kommt sicher dran, vor allem der Schritt von der Spannung zum Strom."
        val f = File(tmp, "l.pdf"); PDDocument().use { d -> d.addPage(PDPage(PDRectangle.A4)); d.save(f) }
        for (margin in listOf(0f, 80f)) for ((x, y) in listOf(60f to 100f, 480f to 100f, 570f to 300f, 570f to 820f, 5f to 815f)) {
            val d = DocState("d".repeat(64), 1); d.page(0).marginPt = margin
            d.page(0).texts.add(TextBox(x, y, 12f, 0xFF1A1A1A.toInt(), s, TextKind.NOTE))
            val out = File(tmp, "l-out.pdf"); PdfExporter.export(ctx, f, d, out, PdfExporter.Options(gridInMargin = false, defaultPaper = Paper.DEFAULT, imgDir = tmp, embed = false, flatten = true))
            val at = ArrayList<org.apache.pdfbox.text.TextPosition>()
            PDDocument.load(out).use { p -> object : org.apache.pdfbox.text.PDFTextStripper() { override fun processTextPosition(t: org.apache.pdfbox.text.TextPosition) { at.add(t) } }.getText(p) }
            val where = "Notiz bei $x, $y, Rand $margin"
            assertEquals(s.filter { it != ' ' }, at.joinToString("") { it.unicode }.filter { it != ' ' }, where)
            for (c in at) {
                assertTrue(c.xDirAdj >= 0f && c.xDirAdj + c.widthDirAdj <= 595.3f + margin && c.yDirAdj in 8f..842f, "$where: „${c.unicode}“ neben der Seite (${c.xDirAdj}, ${c.yDirAdj})")
                assertTrue(c.xDirAdj > x + 18f || c.xDirAdj + c.widthDirAdj < x || c.yDirAdj < y || c.yDirAdj - 8f > y + 18f, "$where: „${c.unicode}“ auf dem Symbol (${c.xDirAdj}, ${c.yDirAdj})")
            }
        }
    }

    /** Notiz-Symbol: In der PDF war es bei dunkler Farbe ein schwarzes Quadrat, am PC ein gelbes Kästchen in anderer Größe – in der App ein Blatt mit Zeilen. */
    @Test fun noteLooksTheSameOnScreenAndInThePdf() {
        for (rot in listOf(0, 90, 180, 270)) {
            val f = File(tmp, "n$rot.pdf"); PDDocument().use { d -> d.addPage(PDPage(PDRectangle.A4).apply { rotation = rot }); d.save(f) }
            val note = TextBox(100f, 100f, 12f, 0xFF1A1A1A.toInt(), "Merken", TextKind.NOTE)
            val d = DocState("c".repeat(64), 1); d.page(0).texts.add(note)
            val out = File(tmp, "n$rot-out.pdf")
            PdfExporter.export(ctx, f, d, out, PdfExporter.Options(gridInMargin = false, defaultPaper = Paper.DEFAULT, imgDir = tmp))
            val pdf = PDDocument.load(out).use { org.apache.pdfbox.rendering.PDFRenderer(it).renderImage(0, 4f) }
            val screen = java.awt.image.BufferedImage(pdf.width, pdf.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
            screen.createGraphics().run { color = java.awt.Color.WHITE; fillRect(0, 0, pdf.width, pdf.height); scale(4.0, 4.0); Ink2D.drawText(this, note) }
            fun gray(rgb: Int) = (rgb shr 16 and 255) + (rgb shr 8 and 255) + (rgb and 255)
            val area = (380 until 500).flatMap { y -> (380 until 500).map { x -> x to y } }
            assertTrue(area.count { (x, y) -> gray(pdf.getRGB(x, y)) < 300 } > 300, "Drehung $rot: Symbol fehlt in der PDF")
            val other = area.count { (x, y) -> abs(gray(pdf.getRGB(x, y)) - gray(screen.getRGB(x, y))) > 300 }
            assertTrue(other < 60, "Drehung $rot: $other Bildpunkte anders")
        }
    }
}
