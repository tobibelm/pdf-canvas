package de.belm.pdfcanvas

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File

/** Dokument aus der Bibliothek in einen verknüpften Ordner kopieren oder verschieben – immer mit den Notizen. Blockiert. */
object EntryFiles {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
    private fun isCanvas(ctx: Context, r: Store.Recent) = prefs(ctx).getBoolean("canvas_${r.sha}", false)

    /** Die Datei hinter dem Eintrag, die sich verschieben lässt: das geöffnete Original, bei eigenen Heften die gespeicherte PDF. */
    private fun file(ctx: Context, r: Store.Recent): Uri? = when {
        isCanvas(ctx, r) -> null
        r.uri.startsWith("local:") -> r.exportUri?.let(Uri::parse)?.takeIf { Folders.writable(ctx, it) }
        else -> Uri.parse(r.uri).takeIf { Folders.covers(ctx, it) }
    }?.takeUnless { Store(ctx).shared(r, it.toString()) }

    /** „Verschieben“ anbieten? Auch für eigene, noch nirgends gespeicherte Hefte (Leinwände bleiben in der App). */
    fun canMove(ctx: Context, r: Store.Recent) = file(ctx, r) != null || r.uri.startsWith("local:") && !isCanvas(ctx, r)

    /** Liefert eine Warnung (Bilder fehlen in der Kopie) oder null. */
    fun toFolder(ctx: Context, store: Store, r: Store.Recent, tree: Uri, docId: String, move: Boolean): String? {
        val name = if (r.name.endsWith(".pdf", true)) r.name else "${r.name}.pdf"
        val src = if (move) file(ctx, r) else null
        if (src != null) {
            // Ziel ist der Ordner, in dem die Datei schon liegt: sonst entstünde eine Kopie mit dem alten Namen
            val id = runCatching { DocumentsContract.getDocumentId(src) }.getOrNull()
            if (id != null && Folders.children(ctx, tree, docId).any { it.docId == id }) throw IllegalStateException(L.t("Die Datei liegt schon in diesem Ordner"))
            // genau diese Datei bewegen (nicht die App-Kopie) und erst danach die Quelle löschen
            val dst = Folders.moveBetweenTrees(ctx, src, name, tree, docId)
            if (src != dst) Folders.release(ctx, src)
            store.moved(src.toString(), dst.toString(), name, name)
            return null
        }
        val tmp = File.createTempFile("kopie", ".pdf", ctx.cacheDir)
        val warn: String?
        val dst = try { warn = missing(withNotes(ctx, store, r, tmp)); Folders.copyFileInto(ctx, tmp, tree, docId, name) } finally { tmp.delete() }
        when {
            move -> store.touchRecent(dst.toString(), name, r.sha, dst.toString())
            // noch nirgends gespeichert: ab jetzt dort
            r.exportUri == null && Nextcloud.link(ctx, r.sha) == null && !isCanvas(ctx, r) -> store.touchRecent(r.uri, r.name, r.sha, dst.toString())
            else -> return warn
        }
        // beim nächsten Öffnen einmal richtig dorthin speichern: erst das führt Buch über den Stand der Datei
        if (store.hasInk(r.sha)) prefs(ctx).edit().putBoolean("pdfDirty_${r.sha}", true).apply()
        return warn
    }

    /**
     * Neuester Stand als PDF nach [out]: die gespeicherte Fassung, wenn sie aktuell ist, sonst Original und Notizen aus der App.
     * Liefert die Anzahl der Bilder, die nicht hineinkamen.
     */
    private fun withNotes(ctx: Context, store: Store, r: Store.Recent, out: File): Int {
        val p = prefs(ctx); val sha = r.sha
        val saved = r.exportUri?.takeIf { !p.getBoolean("pdfDirty_$sha", false) }?.let(Uri::parse)
        if (saved != null && runCatching { ctx.contentResolver.openInputStream(saved)!!.use { i -> out.outputStream().use { i.copyTo(it) } } }.isSuccess && out.length() > 0) return 0
        val pdf = store.pdfFile(sha)
        val json = store.inkJson(sha)
        if (json == null) { pdf.copyTo(out, overwrite = true); return 0 }
        Fonts.init(ctx)
        val doc = store.loadInk(sha, PdfTools.pageCount(ctx, pdf))
        val opt = PdfExporter.Options(p.getBoolean("gridInPdf2", true), paper(ctx, doc), File(ctx.filesDir, "img"), embed = !doc.canvas, flatten = doc.canvas,
            templateDir = Templates.dir(ctx), annots = !doc.canvas && p.getBoolean("pdfAnnots", true), saved = store.inkSavedAt(sha),
            textAnnots = p.getBoolean("textAnnots", false), notesJson = json, canvas = doc.canvas)
        PdfExporter.export(ctx, pdf, doc, out, opt)
        return opt.failedImages.get()
    }

    /** Notizen, die einer gewählten PDF fehlen, fest auf ihre Seiten gezeichnet (wie ein Werkzeug auf dem offenen Dokument); liefert, wie viele Bilder fehlen. */
    fun burn(ctx: Context, store: Store, n: PdfTools.Notes, out: File): Int {
        Fonts.init(ctx)
        val opt = PdfExporter.Options(prefs(ctx).getBoolean("gridInPdf2", true), paper(ctx, n.doc), File(ctx.filesDir, "img"), embed = false, flatten = true,
            templateDir = Templates.dir(ctx), canvas = n.doc.canvas)
        PdfExporter.export(ctx, store.pdfFile(n.sha), n.doc, out, opt)
        return opt.failedImages.get()
    }

    private fun paper(ctx: Context, doc: DocState) = doc.paper?.copy(template = null)
        ?: Paper.fromJson(prefs(ctx).getString("paper", null)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }) ?: Paper.DEFAULT

    /** Warnung, wenn [n] Bilder nicht in die PDF kamen. */
    fun missing(n: Int) = if (n == 0) null else L.t("Achtung: {0} in der PDF (Datei nicht lesbar oder zu wenig Speicher). Die Notizen in der App sind vollständig.",
        if (n == 1) L.t("1 Bild fehlt") else L.t("{0} Bilder fehlen", n))
}
