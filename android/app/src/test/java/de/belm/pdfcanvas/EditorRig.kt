package de.belm.pdfcanvas

import android.content.Context
import android.content.Intent
import android.graphics.pdf.PdfRenderer
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.FileInputStream

/** PdfRenderer gibt es in Robolectric nicht: Seitenzahl aus PDFBox, Seiten in Letter-Größe, gezeichnet wird nichts. */
@Implements(PdfRenderer::class)
class PagesStandIn {
    private var n = 0
    @Suppress("TestFunctionName") @Implementation fun __constructor__(fd: ParcelFileDescriptor) { n = PDDocument.load(FileInputStream(fd.fileDescriptor)).use { it.numberOfPages } }
    @Implementation fun getPageCount() = n
    @Implementation fun openPage(i: Int): PdfRenderer.Page = Shadow.newInstanceOf(PdfRenderer.Page::class.java)
    @Implementation fun close() {}
}
@Implements(PdfRenderer.Page::class)
class PageStandIn {
    @Implementation fun getWidth() = 612
    @Implementation fun getHeight() = 792
    @Implementation fun close() {}
}

/** Der echte Editor zum Testen: öffnen, schreiben, Fragen beantworten, schließen – mit Dateien und einem WebDAV-Server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [PagesStandIn::class, PageStandIn::class])
abstract class EditorRig {
    protected val ctx get() = RuntimeEnvironment.getApplication()
    protected val prefs get() = ctx.getSharedPreferences("editor", 0)
    protected lateinit var store: Store
    protected lateinit var a: EditorActivity
    private lateinit var shownBy: ActivityController<EditorActivity>
    protected lateinit var dir: File
    protected var dav: Dav? = null

    @Before fun setUp() {
        PDFBoxResourceLoader.init(ctx); Fonts.init(ctx); store = Store(ctx)
        dir = File(ctx.cacheDir, "docs").apply { deleteRecursively(); mkdirs() }; TestDocs.install(ctx, dir); Folders.add(ctx, TestDocs.tree)
    }
    @After fun end() { dav?.stop() }

    protected fun idle() = shadowOf(Looper.getMainLooper()).idle()
    protected fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        // (eine Datei, die gerade geschrieben wird, lässt sich nicht lesen: noch nicht so weit)
        while (!runCatching(ok).getOrDefault(false)) { idle(); check(System.currentTimeMillis() < end) { "zu lange gewartet: $what; Fragen: ${texts()}" }; Thread.sleep(5) }
        idle()
    }
    /** Alles im Hintergrund Angestoßene fertig werden lassen. */
    protected fun settle() = repeat(4) { for (e in listOf(a.io, a.inkIo)) if (!e.isShutdown) e.submit {}.get(); Thread.sleep(20); idle() }
    protected fun shown() = ShadowDialog.getShownDialogs().distinct().filter { it.isShowing }
    protected fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    protected fun texts() = shown().lastOrNull()?.let { all(it.window!!.decorView) }.orEmpty().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }
    protected fun press(text: String) {
        val b = shown().lastOrNull()?.let { all(it.window!!.decorView) }.orEmpty().firstOrNull { it is TextView && it.text.toString() == text } ?: error("kein „$text“ in ${texts()}")
        generateSequence(b) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick(); idle()
    }
    protected fun ask(part: String) = until("Frage „$part“") { texts().any { part in it } }
    /** Statt einer Frage, die keiner mehr sieht, sagt ein Hinweis, dass nichts überschrieben wurde. */
    protected fun onlyTold() { assertEquals(emptyList<String>(), texts()); assertTrue("Hinweis: ${ShadowToast.getTextOfLatestToast()}", "wurde woanders geändert und nicht überschrieben" in ShadowToast.getTextOfLatestToast().orEmpty()) }

    /** Alle Hinweise seit [ShadowToast.reset]. */
    protected fun told() = shadowOf(ctx).shownToasts.map { ShadowToast::class.java.getDeclaredField("text").apply { isAccessible = true }.get(shadowOf(it))?.toString().orEmpty() }

    /** Skript mit zwei Seiten und Links darauf, wie fast jedes echte (Inhaltsverzeichnis); der Name steht als Titel drin, damit es nicht zweimal dasselbe Dokument ist. */
    protected fun pdf(f: File) = f.also { PDDocument().use { d ->
        repeat(2) { k -> d.addPage(PDPage().apply { annotations = listOf(PDAnnotationLink().apply { rectangle = PDRectangle(72f, 700f - 20 * k, 200f, 12f) }) }) }
        d.documentInformation.title = f.path; d.save(f)
    } }
    protected fun line(x: Float) = Stroke(Tool.PEN, -16777216).apply { add(x, 100f, 1.4f); add(x + 40, 120f, 1.4f) }
    protected fun state(sha: String, vararg x: Int) = DocState(sha, 2).apply { x.forEach { page(0).strokes.add(line(it.toFloat())) } }
    protected fun read(json: String) = DocState.fromJson(JSONObject(json), 2)
    protected fun xs(d: DocState) = d.page(0).strokes.map { Math.round(it.x(0)) }.toSet()
    protected fun xs(json: String?) = json?.let { xs(read(it)) }.orEmpty()
    protected fun xs() = xs(a.active.s!!.doc)
    protected fun inFile(f: File) = PdfExporter.readEmbedded(ctx, f, ctx.cacheDir, null) { false }.let { e -> read(e.notes!!).also { d -> e.changes?.let { AnnotSync.apply(d, it) } } }.let(::xs)
    protected fun kept(sha: String, x: Int) = store.versions(sha).any { x in xs(it.second.readText()) }
    /** (Solange nach dem Zusammenführen neu geladen wird, ist kein Dokument da und auch in der App nichts zu zeichnen.) */
    protected fun draw(x: Float) { until("Dokument da") { a.active.s != null }; val s = a.active.s!!; s.doc.page(0).strokes.add(line(x)); a.inkChanged(s) }
    protected fun save() { a.runExport(a.active.s!!, quiet = false); settle() }

    protected fun start(put: Intent.() -> Unit) {
        shownBy = Robolectric.buildActivity(EditorActivity::class.java, Intent(ctx, EditorActivity::class.java).apply(put)).setup(); a = shownBy.get()
        until("öffnen") { a.active.s != null || shown().isNotEmpty() }
    }
    protected fun open(sha: String) = start { putExtra(EditorActivity.EXTRA_SHA, sha) }
    protected fun open(f: File) = start { data = TestDocs.uri(f) }
    /** Im Server-Ordner angetippt: die App lädt die Datei und öffnet sie. */
    protected fun openFromServer(name: String) {
        val got = File(ctx.cacheDir, "nc-$name"); val tag = Nextcloud.download(Nextcloud.config(ctx, "")!!, "/$name", got)
        start { putExtra(EditorActivity.EXTRA_NC_FILE, got.path); putExtra(EditorActivity.EXTRA_NC_PATH, "/$name"); putExtra(EditorActivity.EXTRA_NC_ETAG, tag) }
    }
    /** Zeile unter dem Namen in der Bibliothek („gerade eben · ● gespeichert“). */
    protected fun row(sha: String) = Robolectric.buildActivity(LibraryActivity::class.java).setup().get().let { lib ->
        LibraryActivity::class.java.getDeclaredMethod("meta", Store.Recent::class.java).apply { isAccessible = true }.invoke(lib, store.recent(sha)!!).toString().also { lib.finish(); idle() }
    }
    /** Was die Bibliothek anbietet, wenn man diesen Eintrag löschen will. */
    protected fun deleting(sha: String): List<String> {
        val lib = Robolectric.buildActivity(LibraryActivity::class.java).setup().get()
        LibraryActivity::class.java.getDeclaredMethod("rowMenu", Store.Recent::class.java).apply { isAccessible = true }.invoke(lib, store.recent(sha)!!); idle()
        press("Löschen\u00A0…"); return texts().also { shown().forEach { it.dismiss() }; lib.finish(); idle() }
    }

    /** Dokument mit Notizen [x], von hier in „[name] annotiert.pdf“ gespeichert. */
    protected fun saved(name: String, vararg x: Int): Pair<String, File> {
        val orig = pdf(File(dir, "$name.pdf")); val sha = store.importFile(orig); val f = File(dir, "$name annotiert.pdf").apply { createNewFile() }
        store.saveInk(state(sha, *x).toJsonText(1000), sha); store.touchRecent(TestDocs.uri(orig).toString(), "$name.pdf", sha)
        open(sha); store.touchRecent(TestDocs.uri(orig).toString(), "$name.pdf", sha, TestDocs.uri(f).toString()); save(); assertEquals(emptyList<String>(), texts()); assertEquals(x.toSet(), inFile(f))
        return sha to f
    }
    protected fun close() { a.finish(); a.panes.forEach { it.s?.let(a::saveInk) }; settle() }
    /** Zurück zur Bibliothek, wie auf dem Gerät: mit der „Pause“ von Android speichert der Editor, was noch aussteht. */
    protected fun leave() { a.close(); settle(); if (a.isFinishing) shownBy.pause(); settle() }
    /** Von einem anderen Gerät aus dem Stand in [f] weitergeschrieben und dorthin gespeichert. */
    protected fun elsewhere(sha: String, f: File, at: Long, change: DocState.() -> Unit) {
        val d = read(PdfExporter.readEmbedded(ctx, f, ctx.cacheDir, null) { false }.notes!!).apply(change); val t = File(ctx.cacheDir, "geraet.pdf")
        PdfExporter.export(ctx, store.pdfFile(sha), d, t, PdfExporter.Options(true, annots = true, saved = at)); t.copyTo(f, overwrite = true)
    }
    /** Strich („Ink“) oder Stempel („Stamp“), den ein anderes Programm in die gespeicherte PDF schreibt. */
    protected fun foreign(f: File, sub: String, x: Float = 300f) {
        val t = File(ctx.cacheDir, "fremd.pdf")
        PDDocument.load(f).use { d ->
            val m = PDAnnotationMarkup().apply { cosObject.setName(COSName.SUBTYPE, sub); rectangle = PDRectangle(x - 2, 600f, 60f, 40f); annotationName = "xodo-$x" }
            val pts = COSArray().apply { listOf(x, 610f, x + 30, 620f, x + 50, 630f).forEach { add(COSFloat(it)) } }
            if (sub == "Ink") m.cosObject.setItem(COSName.getPDFName("InkList"), COSArray().apply { add(pts) })
            d.getPage(0).annotations = d.getPage(0).annotations + m; d.save(t)
        }
        t.copyTo(f, overwrite = true)
    }

    /** Ein anderes Programm baut die gespeicherte PDF um: Seite eingefügt oder gedreht. Die Notizen von hier passen danach nicht mehr dazu. */
    protected fun rebuilt(f: File, change: (PDDocument) -> Unit = { it.pages.insertAfter(PDPage(), it.getPage(0)) }) {
        val t = File(ctx.cacheDir, "umbau.pdf"); PDDocument.load(f).use { d -> change(d); d.save(t) }; t.copyTo(f, overwrite = true)
    }

    protected fun server(): Dav {
        val d = Dav(File(ctx.cacheDir, "server").apply { deleteRecursively(); mkdirs() }); dav = d; val c = Nextcloud.Config(d.url, "u", "p", "/", raw = true)
        // angemeldet (den Schlüsselspeicher gibt es hier nicht, darum der schon entschlüsselte Zugang)
        ctx.getSharedPreferences("nextcloud", Context.MODE_PRIVATE).edit().putString("url", d.url).putString("user", "u").putString("pass", "x").putString("folder", "/").putBoolean("raw", true).commit()
        @Suppress("UNCHECKED_CAST") (Nextcloud::class.java.getDeclaredField("known").apply { isAccessible = true }.get(Nextcloud) as MutableMap<String, Pair<String, Nextcloud.Config>>)[""] = "${d.url}|u|x|/|true" to c
        return d
    }
    protected fun onServer(sha: String) = File(dav!!.root, ".pdfcanvas/$sha.json").apply { parentFile!!.mkdirs() }
    /** Skript vom Server mit den Notizen [x] hier; Speicherort steht schon fest (Original). */
    protected fun cloud(name: String, at: Long, vararg x: Int): String {
        val sha = store.importFile(pdf(File(dav!!.root, "$name.pdf"))); store.saveInk(state(sha, *x).toJsonText(at), sha)
        store.touchRecent("nextcloud:/$name.pdf", "$name.pdf", sha); prefs.edit().putBoolean("ncPulled_$sha", true).putBoolean("pdfDirty_$sha", true).commit()
        val tag = Nextcloud.stat(Nextcloud.config(ctx, "")!!, "/$name.pdf")!!
        Nextcloud.setLink(ctx, sha, Nextcloud.Link("/$name.pdf", Nextcloud.Mode.ORIGINAL, tag, origEtag = tag)); return sha
    }
}
