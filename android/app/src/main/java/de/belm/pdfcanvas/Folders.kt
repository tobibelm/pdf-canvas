package de.belm.pdfcanvas

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import org.json.JSONArray

/**
 * Verknüpfte Ordner (Android-Dateischnittstelle): ein Ordner auf dem Gerät oder einer aus der Nextcloud-App.
 * Die App liest und schreibt direkt in die Dateien; synchronisiert wird von der jeweiligen App.
 */
object Folders {
    class Entry(val docId: String, val name: String, val dir: Boolean, val size: Long, val modified: Long = 0)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)

    /** Alle verknüpften Ordner – auch solche, deren Zugriff verloren ging ([lost]; dann „neu verknüpfen“). */
    fun list(ctx: Context): List<Uri> = runCatching {
        JSONArray(prefs(ctx).getString("folders", "[]")).let { a -> (0 until a.length()).map { Uri.parse(a.getString(it)) } }
    }.getOrDefault(emptyList())

    /** Nur Ordner, auf die die App noch zugreifen darf (z. B. zum Speichern). */
    fun usable(ctx: Context): List<Uri> {
        val granted = granted(ctx)
        return list(ctx).filter { it in granted }
    }

    /** Zugriff auf den Ordner verloren (Android hat die Freigabe verworfen) → muss neu verknüpft werden. */
    fun lost(ctx: Context, tree: Uri): Boolean = tree !in granted(ctx)

    private fun granted(ctx: Context): Set<Uri> =
        runCatching { ctx.contentResolver.persistedUriPermissions.map { it.uri }.toHashSet() }.getOrDefault(hashSetOf())

    private fun save(ctx: Context, all: List<Uri>) =
        prefs(ctx).edit().putString("folders", JSONArray(all.distinct().map { it.toString() }).toString()).apply()

    fun add(ctx: Context, tree: Uri) {
        ctx.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        save(ctx, list(ctx) + tree)
        prune(ctx)
    }

    fun remove(ctx: Context, tree: Uri) {
        release(ctx, tree)
        save(ctx, list(ctx).filter { it != tree })
    }

    // ---- Dauerhafte Freigaben (Android 10 behält höchstens 128 und wirft still die ältesten weg) ----

    private const val KEEP = 100

    /**
     * Statt takePersistableUriPermission: nur wenn [uri] nicht schon über einen verknüpften Ordner erreichbar ist.
     * Danach werden bei zu vielen Freigaben die ältesten einzelnen Dateien wieder freigegeben – nie Ordner.
     */
    fun persistIfNeeded(ctx: Context, uri: Uri, write: Boolean = true) {
        if (uri.scheme != "content") return
        val cr = ctx.contentResolver
        val perms = runCatching { cr.persistedUriPermissions }.getOrDefault(emptyList())
        if (perms.any { p -> DocumentsContract.isTreeUri(p.uri) && (!write || p.isWritePermission) && under(uri, p.uri) }) return
        val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val ok = write && runCatching { cr.takePersistableUriPermission(uri, rw) }.isSuccess
        if (!ok) runCatching { cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        prune(ctx, keep = uri)
    }

    /** Freigabe einer Datei wieder abgeben (nicht, wenn es ein verknüpfter Ordner ist). */
    fun release(ctx: Context, uri: Uri) {
        if (uri.scheme != "content") return
        val cr = ctx.contentResolver
        runCatching {
            cr.persistedUriPermissions.filter { it.uri == uri }.forEach { p ->
                val flags = (if (p.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                    (if (p.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                if (flags != 0) cr.releasePersistableUriPermission(uri, flags)
            }
        }
    }

    /** Zu viele Freigaben: älteste Einzeldateien abgeben – zuerst solche, die in keinem Bibliothekseintrag stehen. */
    private fun prune(ctx: Context, keep: Uri? = null) = runCatching {
        val perms = ctx.contentResolver.persistedUriPermissions
        var over = perms.size - KEEP
        if (over <= 0) return@runCatching
        val folders = list(ctx).toHashSet()
        val used = Store(ctx).recents().flatMap { listOfNotNull(it.uri, it.exportUri) }.toHashSet()
        val candidates = perms.filter { p -> !DocumentsContract.isTreeUri(p.uri) && p.uri !in folders && p.uri != keep }
            .sortedWith(compareBy({ it.uri.toString() in used }, { it.persistedTime }))
        for (p in candidates) {
            if (over <= 0) break
            release(ctx, p.uri); over--
        }
    }

    /** Liegt [u] in [tree]? Präfix nur an einer Pfadgrenze („…/document/…“, „%2F…“ oder Ende). */
    fun under(u: Uri, tree: Uri): Boolean {
        if (u.authority != tree.authority) return false
        val s = u.toString(); val t = tree.toString()
        if (!s.startsWith(t)) return false
        val rest = s.substring(t.length)
        return rest.isEmpty() || rest.startsWith("/document/") || rest.startsWith("%2F", ignoreCase = true)
    }

    fun rootId(tree: Uri): String = DocumentsContract.getTreeDocumentId(tree)

    /** Name des Ordners (wie in der Datei-App). */
    fun name(ctx: Context, tree: Uri, docId: String = rootId(tree)): String = runCatching {
        ctx.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, docId), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: docId.substringAfterLast(':').substringAfterLast('/').ifEmpty { L.t("Ordner") }

    /** Woher der Ordner kommt: „Nextcloud-App“, „Gerät“ oder der Name der App. */
    fun source(ctx: Context, tree: Uri): String = when (tree.authority) {
        "org.nextcloud.documents", "com.nextcloud.client.documents" -> L.t("Nextcloud-App")
        "com.android.externalstorage.documents" -> L.t("Gerät")
        "com.android.providers.downloads.documents" -> "Downloads"
        else -> runCatching {
            val pm = ctx.packageManager
            pm.resolveContentProvider(tree.authority!!, 0)?.loadLabel(pm)?.toString()
        }.getOrNull() ?: L.t("Ordner")
    }

    /** Unterordner und PDFs, Ordner zuerst. Kann bei Cloud-Apps etwas dauern → nicht auf dem Haupt-Thread. */
    fun children(ctx: Context, tree: Uri, docId: String): List<Entry> {
        val out = ArrayList<Entry>()
        ctx.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId),
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED),
            null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (name.startsWith(".")) continue
                val dir = c.getString(2) == Document.MIME_TYPE_DIR
                if (!dir && !name.endsWith(".pdf", true)) continue
                out.add(Entry(c.getString(0), name, dir, if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4)))
            }
        }
        return out.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    }

    fun docUri(tree: Uri, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)

    /** Neue PDF im Ordner anlegen (Name wird bei Bedarf von der Datei-App angepasst). */
    fun createPdf(ctx: Context, tree: Uri, name: String): Uri? =
        createPdfIn(ctx, tree, rootId(tree), name)

    fun createPdfIn(ctx: Context, tree: Uri, parentDocId: String, name: String): Uri? =
        DocumentsContract.createDocument(ctx.contentResolver, docUri(tree, parentDocId), "application/pdf", name)

    /** Unterordner im verknüpften Ordner anlegen; bricht ab, wenn der Name dort schon existiert. */
    fun createFolder(ctx: Context, tree: Uri, parentDocId: String, name: String): Uri {
        val clean = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (clean.isEmpty()) throw IllegalArgumentException(L.t("Name darf nicht leer sein"))
        if (children(ctx, tree, parentDocId).any { it.dir && it.name.equals(clean, ignoreCase = true) })
            throw IllegalStateException(L.t("Den Ordner „{0}“ gibt es schon", clean))
        return DocumentsContract.createDocument(ctx.contentResolver, docUri(tree, parentDocId), Document.MIME_TYPE_DIR, clean)
            ?: throw IllegalStateException(L.t("Datei-App hat das Anlegen abgelehnt"))
    }

    /** Datei in einen (Unter-)Ordner kopieren; bricht ab, wenn der Name dort schon existiert. */
    fun copyFileInto(ctx: Context, src: java.io.File, tree: Uri, parentDocId: String, name: String): Uri {
        if (children(ctx, tree, parentDocId).any { !it.dir && it.name.equals(name, ignoreCase = true) })
            throw IllegalStateException(L.t("„{0}“ gibt es dort schon", name))
        val dst = createPdfIn(ctx, tree, parentDocId, name)
            ?: throw IllegalStateException(L.t("Datei-App hat das Anlegen abgelehnt"))
        try {
            ctx.contentResolver.openOutputStream(dst, "w")?.use { out ->
                src.inputStream().use { inp -> inp.copyTo(out) }
            } ?: throw IllegalStateException(L.t("Ziel lässt sich nicht schreiben"))
            return dst
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, dst) }
            throw t
        }
    }

    /** Wie [copyFileInto], aber die Quelle ist eine Content-URI (z. B. die zuletzt gespeicherte Fassung mit Notizen). */
    fun copyFromUriInto(ctx: Context, srcUri: Uri, tree: Uri, parentDocId: String, name: String): Uri {
        if (children(ctx, tree, parentDocId).any { !it.dir && it.name.equals(name, ignoreCase = true) })
            throw IllegalStateException(L.t("„{0}“ gibt es dort schon", name))
        val cr = ctx.contentResolver
        val inp = cr.openInputStream(srcUri) ?: throw IllegalStateException(L.t("Quelle lässt sich nicht lesen"))
        val dst = createPdfIn(ctx, tree, parentDocId, name)
            ?: throw IllegalStateException(L.t("Datei-App hat das Anlegen abgelehnt"))
        try {
            cr.openOutputStream(dst, "w")?.use { out -> inp.use { it.copyTo(out) } }
                ?: throw IllegalStateException(L.t("Ziel lässt sich nicht schreiben"))
            return dst
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(cr, dst) }
            throw t
        }
    }

    /** Datei innerhalb eines verknüpften Ordners (oder zwischen seinen Unterordnern) verschieben. */
    fun move(ctx: Context, tree: Uri, docId: String, srcParentDocId: String, dstParentDocId: String, name: String): Uri {
        val srcUri = docUri(tree, docId)
        if (srcParentDocId == dstParentDocId) return srcUri
        if (children(ctx, tree, dstParentDocId).any { !it.dir && it.name.equals(name, ignoreCase = true) })
            throw IllegalStateException(L.t("„{0}“ gibt es dort schon", name))
        val cr = ctx.contentResolver
        val moved = runCatching {
            DocumentsContract.moveDocument(cr, srcUri, docUri(tree, srcParentDocId), docUri(tree, dstParentDocId))
        }.getOrNull()
        if (moved != null) return moved
        // Antwort verloren, aber doch verschoben? Dann nicht noch einmal gleichnamig anlegen (das könnte die Datei leeren)
        children(ctx, tree, dstParentDocId).firstOrNull { !it.dir && it.name.equals(name, ignoreCase = true) }?.let {
            if (runCatching { cr.openInputStream(srcUri)?.use { i -> i.read() } }.getOrNull() == null) return docUri(tree, it.docId)
            throw IllegalStateException(L.t("„{0}“ gibt es dort schon", name))
        }
        // Fallback für Provider ohne moveDocument (z. B. manche Cloud-Provider): kopieren, dann altes löschen
        val dst = createPdfIn(ctx, tree, dstParentDocId, name)
            ?: throw IllegalStateException(L.t("Datei-App hat das Verschieben abgelehnt"))
        try {
            cr.openInputStream(srcUri)?.use { inp ->
                cr.openOutputStream(dst, "w")?.use { out -> inp.copyTo(out) }
                    ?: throw IllegalStateException(L.t("Ziel lässt sich nicht schreiben"))
            } ?: throw IllegalStateException(L.t("Quelle lässt sich nicht lesen"))
            // erst wenn das Ziel nachweislich dasselbe enthält, die Quelle löschen (sonst bleibt sie, das Ziel fliegt raus)
            if (!sameContent(cr, srcUri, dst)) throw IllegalStateException(L.t("Kopie unvollständig – die Datei bleibt am alten Ort"))
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(cr, dst) }
            throw t
        }
        // die Kopie steht (Größe geprüft): lässt sich die Quelle nicht löschen, bleibt sie liegen statt „fehlgeschlagen“
        runCatching { delete(ctx, srcUri) }
        return dst
    }

    /** Datei zwischen zwei unterschiedlichen verknüpften Ordnern verschieben. */
    fun moveBetweenTrees(ctx: Context, srcUri: Uri, name: String, dstTree: Uri, dstParentDocId: String): Uri {
        if (children(ctx, dstTree, dstParentDocId).any { !it.dir && it.name.equals(name, ignoreCase = true) })
            throw IllegalStateException(L.t("„{0}“ gibt es dort schon", name))
        val cr = ctx.contentResolver
        val dst = createPdfIn(ctx, dstTree, dstParentDocId, name)
            ?: throw IllegalStateException(L.t("Datei-App hat das Verschieben abgelehnt"))
        try {
            cr.openInputStream(srcUri)?.use { inp ->
                cr.openOutputStream(dst, "w")?.use { out -> inp.copyTo(out) }
                    ?: throw IllegalStateException(L.t("Ziel lässt sich nicht schreiben"))
            } ?: throw IllegalStateException(L.t("Quelle lässt sich nicht lesen"))
            // erst wenn das Ziel nachweislich dasselbe enthält, die Quelle löschen (sonst bleibt sie, das Ziel fliegt raus)
            if (!sameContent(cr, srcUri, dst)) throw IllegalStateException(L.t("Kopie unvollständig – die Datei bleibt am alten Ort"))
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(cr, dst) }
            throw t
        }
        // die Kopie steht (Größe geprüft): lässt sich die Quelle nicht löschen, bleibt sie liegen statt „fehlgeschlagen“
        runCatching { delete(ctx, srcUri) }
        return dst
    }

    /** Gleicher Inhalt? Verschiedene Größen: nein, sonst Byte für Byte (nach dem Verschieben wird die Quelle gelöscht). */
    private fun sameContent(cr: android.content.ContentResolver, a: Uri, b: Uri): Boolean {
        val x = sizeOf(cr, a); val y = sizeOf(cr, b)
        if (x >= 0 && y >= 0 && x != y) return false
        fun sum(u: Uri) = cr.openInputStream(u)?.use { i ->
            val md = java.security.MessageDigest.getInstance("SHA-256"); val buf = ByteArray(1 shl 16)
            while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            md.digest()
        }
        return sum(a)?.contentEquals(sum(b) ?: return false) ?: false
    }

    /** [name] oder „Name (2).pdf“ …: manche Anbieter ersetzen beim Anlegen eine gleichnamige Datei, statt selbst auszuweichen. */
    fun freeName(ctx: Context, tree: Uri, parentDocId: String, name: String): String =
        freeName(name, children(ctx, tree, parentDocId).map { it.name.lowercase() }.toSet())

    internal fun freeName(name: String, taken: Set<String>): String {
        val base = name.substringBeforeLast('.'); val ext = name.substringAfterLast('.', "")
        return generateSequence(1) { it + 1 }.map { if (it == 1) name else "$base ($it)" + (if (ext.isEmpty()) "" else ".$ext") }.first { it.lowercase() !in taken }
    }

    /** Größe einer Datei in Bytes; -1, wenn der Anbieter sie nicht nennt. */
    private fun sizeOf(cr: android.content.ContentResolver, u: Uri): Long = runCatching { cr.openFileDescriptor(u, "r")?.use { it.statSize } ?: -1L }.getOrDefault(-1L)

    /** Datei umbenennen; liefert die neue Uri (kann sich ändern). Blockiert. */
    fun rename(ctx: Context, doc: Uri, name: String): Uri =
        DocumentsContract.renameDocument(ctx.contentResolver, doc, name)
            ?: throw IllegalStateException(L.t("Datei-App hat das Umbenennen abgelehnt"))

    /** Datei löschen. Blockiert. */
    fun delete(ctx: Context, doc: Uri) {
        if (!DocumentsContract.deleteDocument(ctx.contentResolver, doc)) throw IllegalStateException(L.t("Datei-App hat das Löschen abgelehnt"))
    }

    /** Vorschaubild der Datei-App (z. B. Nextcloud-App), falls sie eins liefert. Blockiert. */
    fun thumbnail(ctx: Context, doc: Uri, w: Int, h: Int): android.graphics.Bitmap? = runCatching {
        DocumentsContract.getDocumentThumbnail(ctx.contentResolver, doc, android.graphics.Point(w, h), null)
    }.getOrNull()

    /** Verknüpfter Ordner, in dem [u] liegt (oder null). */
    fun containing(ctx: Context, u: Uri): Uri? = list(ctx).firstOrNull { under(u, it) }

    /** Darf in [u] geschrieben werden, weil es in einem verknüpften Ordner liegt? */
    fun covers(ctx: Context, u: Uri): Boolean = runCatching {
        DocumentsContract.isDocumentUri(ctx, u) && ctx.contentResolver.persistedUriPermissions.any { p ->
            p.isWritePermission && DocumentsContract.isTreeUri(p.uri) && under(u, p.uri)
        }
    }.getOrDefault(false)
}
