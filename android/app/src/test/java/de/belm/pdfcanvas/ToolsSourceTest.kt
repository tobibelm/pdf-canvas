package de.belm.pdfcanvas

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** PDF-Werkzeuge auf Dateien, wie sie wirklich vorkommen: gesperrte Skripte, von der App gespeicherte PDFs mit Notizen, Schwarz-Weiß-Scans. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolsSourceTest {
    private lateinit var ctx: Context
    private lateinit var dir: File
    private lateinit var src: File

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(ctx); Fonts.init(ctx)
        dir = File(ctx.cacheDir, "toolsrc").apply { deleteRecursively(); mkdirs() }
        src = File(dir, "src.pdf").also { Sample.pdf(it) }
    }

    /** Alle Werkzeuge, die eine PDF in eine neue umwandeln. */
    private fun tools(f: File): Map<String, (File) -> Unit> = mapOf(
        "crop" to { o -> PdfTools.crop(ctx, f, o, 5f, 5f, 5f, 5f) },
        "watermark" to { o -> PdfTools.watermark(ctx, f, o, "X", 40f, 0.3f, 45f) },
        "numbers" to { o -> PdfTools.pageNumbers(ctx, f, o, "{n}", 1, false, 1) },
        "nup" to { o -> PdfTools.nUp(ctx, f, o, 2) },
        "resize" to { o -> PdfTools.resize(ctx, f, o, PDRectangle.A5, true) },
        "meta" to { o -> PdfTools.setMetadata(ctx, f, o, mapOf("title" to "Neu")) },
        "clear" to { o -> PdfTools.clearMetadata(ctx, f, o) },
        "repair" to { o -> PdfTools.repair(ctx, f, o) },
        "flatten" to { o -> PdfTools.flatten(ctx, f, o, true, true) },
        "unlock" to { o -> PdfTools.unlock(ctx, f, o, "") },
        "compress" to { o -> PdfTools.compress(ctx, f, o, PdfTools.Level.STRONG); Unit },
        "split" to { o -> PdfTools.split(ctx, f, listOf(listOf(0, 1))) { _, p -> p.copyTo(o, true) } },
        "merge" to { o -> PdfTools.merge(ctx, listOf(f, src), o) },
    )

    private fun failures(f: File, check: (String, File) -> String?): List<String> = tools(f).mapNotNull { (name, run) ->
        val o = File(dir, "$name.pdf")
        runCatching { run(o); check(name, o) }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }?.let { "$name → $it" }
    }

    /** „Bearbeiten verboten“ (nur Besitzer-Passwort) ist bei Skripten üblich; zum Öffnen braucht es kein Passwort. */
    @Test fun toolsWorkOnRestrictedPdf() {
        val f = File(dir, "gesperrt.pdf")
        PDDocument.load(src).use { d ->
            d.protect(StandardProtectionPolicy("besitzer", "", AccessPermission().apply { setCanModify(false); setCanPrint(false) }).apply { encryptionKeyLength = 128 })
            d.save(f)
        }
        val bad = failures(f) { _, o -> PDDocument.load(o).use { if (it.isEncrypted) "noch gesperrt" else if (it.numberOfPages == 0) "leer" else null } }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** Von der App gespeicherte PDF: das Ergebnis ist ein eigenes Dokument, sonst öffnete sich stattdessen wieder das alte. */
    @Test fun resultOfOwnPdfStandsAlone() {
        val f = annotated()
        assertTrue("Ausgangsdatei stammt von der App", PdfExporter.maybeOurs(f))
        val bad = failures(f) { _, o ->
            val e = PdfExporter.readEmbedded(ctx, o, dir, null)
            if (PdfExporter.maybeOurs(o) || e.source != null || e.notes != null) "gilt noch als das alte Dokument" else null
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** Handschrift steckt in der gespeicherten PDF als Anmerkung; beim Anordnen und Ändern des Formats muss sie mit. */
    @Test fun nUpAndResizeKeepHandwriting() {
        val f = annotated()
        for (name in listOf("nup", "resize")) {
            val o = File(dir, "$name.pdf"); tools(f).getValue(name)(o)
            assertTrue("$name: Strich fehlt", red(o) > 0)
        }
    }

    /** Ein als Fax-Bild gespeicherter Scan würde als JPEG größer und unschärfer: so lassen, wie er ist. */
    @Test fun compressLeavesSmallerImagesAlone() {
        val f = File(dir, "scan.pdf")
        PDDocument().use { d ->
            val p = PDPage(PDRectangle.A4); d.addPage(p)
            val b = android.graphics.Bitmap.createBitmap(3000, 4000, android.graphics.Bitmap.Config.ARGB_8888).apply {
                eraseColor(0xFFFFFFFF.toInt()); for (x in 100 until 2900) for (y in 500 until 510) setPixel(x, y, 0xFF000000.toInt())
            }
            val x = com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(d, b)
            PDPageContentStream(d, p).use { it.drawImage(x, 0f, 0f, 595f, 842f) }
            d.save(f)
        }
        val o = File(dir, "klein.pdf")
        assertEquals("Bilder ersetzt", 0, PdfTools.compress(ctx, f, o, PdfTools.Level.LIGHT))
        assertTrue("${f.length()} → ${o.length()}", o.length() <= f.length() + 2000)
    }

    /** „€“ gibt es in der alten Verschlüsselung nicht: andere Programme nähmen das Passwort sonst nie an. */
    @Test fun passwordWithEuroSign() {
        val p = File(dir, "p.pdf"); PdfTools.protect(ctx, src, p, "5€ für Käse", print = true, copy = true)
        PDDocument.load(p, "5€ für Käse").use { assertEquals(3, it.numberOfPages) }
        assertFalse("auch mit „?“ statt „€“ offen", runCatching { PDDocument.load(p, "5? für Käse").close() }.isSuccess)
    }

    private fun annotated(): File {
        val store = Store(ctx); val sha = store.importFile(src)
        val doc = DocState(sha, 3)
        doc.page(doc.layout[0].id).strokes.add(Stroke(Tool.PEN, 0xFFFF0000.toInt()).apply { for (i in 0..20) add(100f + 10 * i, 300f, 4f) })
        return File(dir, "annotiert.pdf").also { PdfExporter.export(ctx, store.pdfFile(sha), doc, it, PdfExporter.Options(true, Paper.DEFAULT, null, annots = true)) }
    }

    /** Wie oft Rot im Seiteninhalt vorkommt (Farbbefehle der Seite und ihrer Formulare). */
    private fun red(f: File): Int = PDDocument.load(f).use { d ->
        fun text(s: java.io.InputStream) = s.use { String(it.readBytes(), Charsets.ISO_8859_1) }
        var n = 0
        fun walk(res: com.tom_roush.pdfbox.pdmodel.PDResources?, depth: Int) {
            if (res == null || depth > 4) return
            for (k in res.xObjectNames) (res.getXObject(k) as? com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject)?.let { x ->
                if (Regex("""(?m)^1 0 0 (RG|rg)|1 0 0 (SC|sc)""").containsMatchIn(text(x.contents))) n++
                walk(x.resources, depth + 1)
            }
        }
        for (p in d.pages) walk(p.resources, 0)
        n
    }
}
