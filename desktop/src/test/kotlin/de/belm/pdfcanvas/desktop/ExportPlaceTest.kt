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
}
