package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.AnnotImport
import de.belm.pdfcanvas.AnnotSync
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.NoteMerge
import de.belm.pdfcanvas.Paper
import de.belm.pdfcanvas.PdfExporter
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.inkSavedIn
import org.apache.pdfbox.pdmodel.PDDocument
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/** Dasselbe Dokument ist schon in einem anderen PDF-Canvas-Fenster offen (zwei Fenster würden sich die Notizen überschreiben). */
class AlreadyOpenPc : Exception("Dieses Dokument ist schon in einem anderen PDF-Canvas-Fenster offen")

/** Ziel wurde seit dem letzten eigenen Speichern woanders geändert und enthält keine Notizen der App (fremdes Programm). */
class TargetChangedPc : Exception("Die PDF wurde inzwischen in einem anderen Programm geändert")

/**
 * Ein geöffnetes Dokument am PC – nach den Regeln der App (EditorOpen/EditorSave):
 *  - Kennung = SHA-256 des Originals; eine von der App gespeicherte PDF bringt Original und Notizen mit (readEmbedded).
 *  - Notizen in files/ink/<sha>.json, „saved“ streng steigend; vor dem Ersetzen eine Sicherung.
 *  - Notizen in der Datei neuer als unser letztes Speichern dorthin (exSaved_) = anderes Gerät → zusammenführen (Basis file-<sha>).
 *  - Speichern: Export in eine Zwischendatei, prüfen, dann atomar an die Stelle der Datei; Ende nachlesen (exTail_).
 *    Wurde die Datei seitdem fremd geändert, wird nicht ungefragt überschrieben.
 */
class DocSession private constructor(
    val ctx: Context, val store: Store, val sha: String, target: File, val doc: DocState, val pageCount: Int,
) {
    private val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
    /** Datei, in die gespeichert wird (die geöffnete oder „… annotiert.pdf“ daneben). */
    var target: File = target
    private var lastStamp = store.inkSavedAt(sha)
    private var backedUp = false
    /** Sperre auf das Dokument (files/ink/<sha>.lock), solange es offen ist – auch gegen andere PDF-Canvas-Prozesse. */
    private var lock: Pair<java.nio.channels.FileChannel, java.nio.channels.FileLock>? = null

    /** Geschlossen: Hintergrund-Abgleich darf nichts mehr in die Ablage schreiben (ein neu geöffnetes Fenster gilt). */
    @Volatile var closed = false; private set

    /** Dokument schließen: Sperre freigeben (Notizen sind da schon gesichert). */
    fun close() { closed = true; lock?.let { (ch, l) -> runCatching { l.release() }; runCatching { ch.close() } }; lock = null }

    /** Vor dem Ersetzen der Notizen (Oberflächen-Thread): offenes Textfeld abschließen, Auswahl aufheben. */
    var beforeReplace: (() -> Unit)? = null
    /** Nach dem Ersetzen: Ansicht neu aufbauen, Rückgängig-Verlauf verwerfen (er gehört zum alten Stand). */
    var afterReplace: (() -> Unit)? = null

    /** Merker sicher schreiben – klappt es nicht, ist das ein Fehler (sonst entschiede die App später mit alten Werten). */
    private fun commit(e: android.content.SharedPreferences.Editor) { if (!e.commit()) throw java.io.IOException("Einstellungen ließen sich nicht schreiben") }

    /** Mit WebDAV verknüpft (gespeichert wird dorthin statt in eine Datei). */
    var cloud = false
    /** Notizen wurden von außen ersetzt/zusammengeführt: die PDF enthält sie noch nicht. */
    @Volatile var pdfStale = false
    /** Was beim Öffnen passiert ist (für die Statuszeile). */
    var openNote: String? = null; private set
    val shownPdf: File get() = store.shownPdf(sha)
    val imgDir: File get() = File(ctx.filesDir, "img").apply { mkdirs() }

    /** Änderungen seit dem letzten Sichern (zählt [edits] hoch, [saveNotes] merkt sich den Stand). */
    @Volatile var edits = 0
    private var savedEdits = 0
    fun dirty() = edits != savedEdits

    fun nextStamp(): Long = maxOf(System.currentTimeMillis(), lastStamp + 1, store.inkSavedAt(sha) + 1)

    /** Notizen sichern (oft, wie die App alle 1,5 s nach der letzten Änderung). Nur auf dem Oberflächen-Thread (dort wird auch gezeichnet und geändert). */
    fun saveNotes(): Long {
        if (!backedUp) { store.backupInk(sha); backedUp = true }
        val stamp = nextStamp()
        val e = edits
        store.saveInk(doc.snapshot().toJsonText(stamp), sha)
        lastStamp = stamp; savedEdits = e
        return stamp
    }

    /**
     * PDF schreiben (Speichern, Schließen). [overwrite]: auch wenn die Datei inzwischen fremd geändert wurde.
     * Vorher wird eine inzwischen von einem anderen Gerät gespeicherte Fassung eingearbeitet ([mergeFromTarget]).
     */
    fun savePdf(overwrite: Boolean = false, to: File = target) {
        // Notizen zuerst sichern: scheitert das Schreiben der PDF (oder wird gefragt), ist nichts verloren
        onEdt { saveNotes() }
        val known = prefs.getString("exTail_$sha", null)
        if (to == target && !overwrite && known != null && to.exists() && tailStamp(to) != known) {
            if (!mergeFromTarget()) throw TargetChangedPc()
        }
        // genau dieser Stand geht in die Datei (Schnappschuss auf dem Oberflächen-Thread)
        val (saved, json, snap) = onEdt { val st = saveNotes(); Triple(st, store.inkJson(sha) ?: doc.snapshot().toJsonText(st), doc.snapshot()) }
        val tmp = File(to.parentFile, "." + to.name + ".pdfcanvas-tmp")
        try {
            val opt = PdfExporter.Options(gridInMargin = true, defaultPaper = doc.paper?.copy(template = null) ?: Paper.DEFAULT, imgDir = imgDir,
                annots = prefs.getBoolean("pdfAnnots", true), saved = saved, textAnnots = prefs.getBoolean("textAnnots", false))
            opt.notesJson = json
            PdfExporter.export(ctx, store.pdfFile(sha), snap, tmp, opt)
            // prüfen, bevor die alte Datei ersetzt wird: lädt sie, hat sie Seiten?
            PDDocument.load(tmp).use { require(it.numberOfPages > 0) { "Gespeicherte PDF hat keine Seiten" } }
            FileOutputStream(tmp, true).use { it.fd.sync() }
            val want = tailStamp(tmp)
            val own = store.shaOf(tmp)
            try { Files.move(tmp.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(tmp.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            check(tailStamp(to) == want) { "PDF kam nicht vollständig an" }
            if (to == target) {
                commit(prefs.edit().putString("exSha_$sha", own).putString("ownSha_$sha", own).putLong("exSaved_$sha", saved)
                    .putInt("exPages_$sha", snap.layout.size).putString("exTail_$sha", want))
                // gemeinsamer Ausgangsstand, falls ein anderes Gerät diese Datei weiterbearbeitet
                NoteMerge.saveBase(ctx, NoteMerge.fileKey(sha), json)
            }
        } finally { tmp.delete() }
    }

    /**
     * Die Datei wurde seit unserem Speichern geändert. Hat die App sie woanders gespeichert (eigene Notizen drin), werden
     * diese eingearbeitet; Änderungen fremder Programme an unseren Anmerkungen werden übernommen. false = fremde Datei / nicht lesbar.
     */
    private fun mergeFromTarget(): Boolean {
        val emb = PdfExporter.readEmbedded(ctx, target, ctx.cacheDir, imgDir) { false }
        // fremde Datei oder passt nicht mehr sicher zu den Notizen (Seiten gedreht/umsortiert …): fragen statt überschreiben
        if (emb.source != sha || emb.unsafe) return false
        val ours = prefs.getLong("exSaved_$sha", 0L)
        val notes = emb.notes
        if (notes != null && inkSavedIn(notes) > ours) {
            onEdt { mergeNotes(notes, NoteMerge.base(ctx, NoteMerge.fileKey(sha))) }
            openNote = "Fassung eines anderen Geräts eingearbeitet"
            return true
        }
        emb.changes?.let { ch -> onEdt {
            beforeReplace?.invoke()
            if (AnnotSync.apply(doc, ch)) { openNote = "Änderungen aus der PDF übernommen"; afterReplace?.invoke() }
        } }
        return true
    }

    /** Fremde Notizen [remote] mit den eigenen zusammenführen (ohne Basis wird nichts gelöscht) und in [doc] übernehmen. */
    private fun mergeNotes(remote: String, base: String?) {
        beforeReplace?.invoke()
        val local = doc.snapshot().toJsonText(lastStamp)
        val stamp = maxOf(nextStamp(), inkSavedIn(remote) + 1)
        val merged = NoteMerge.merge(base, local, remote, stamp)
        store.backupInk(sha); backedUp = true
        store.saveInk(merged, sha)
        lastStamp = stamp
        replaceDoc(store.loadInk(sha, pageCount))
    }

    /** Notizen neu aus der Ablage lesen (nach Übernehmen/Zusammenführen); die Ansicht behält dieselbe Instanz. */
    fun reload() {
        replaceDoc(store.loadInk(sha, pageCount))
        lastStamp = store.inkSavedAt(sha)
    }

    /** Notizen gleich ersetzen (Oberflächen-Thread): erst Textfeld abschließen und sichern, dann [replace], dann Ansicht neu. */
    fun replaceNotes(replace: () -> Unit) {
        beforeReplace?.invoke()
        if (dirty()) saveNotes()
        replace()
        reload()
    }

    /** Inhalt von [d] in das offene [doc] übernehmen (die Ansicht hält dieselbe Instanz). */
    private fun replaceDoc(d: DocState) {
        for (id in doc.layout.map { it.id } + d.layout.map { it.id }) doc.page(id).restore(d.page(id).snap())
        doc.layout.clear(); doc.layout.addAll(d.layout)
        doc.bookmarks.clear(); doc.bookmarks.putAll(d.bookmarks)
        doc.paper = d.paper; doc.annots = d.annots; doc.canvas = d.canvas; doc.meta = d.meta
        afterReplace?.invoke()
    }

    companion object {
        fun tailStamp(f: File): String = java.io.RandomAccessFile(f, "r").use { raf ->
            val size = raf.length(); val n = minOf(size, 65536L).toInt()
            val b = ByteArray(n); raf.seek(size - n); raf.readFully(b)
            "$size:${CRC32().apply { update(b, 0, n) }.value}"
        }

        /** Datei öffnen (Lade-Thread). Wirft InkUnreadable, wenn die Notizen beschädigt sind – dann wird nichts angefasst. */
        fun open(ctx: Context, store: Store, f: File, ncPath: String? = null, ncAcc: String = ""): DocSession {
            val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
            val imported = store.importFile(f)
            var sha = imported
            var note: String? = null
            var remoteNotes: String? = null
            // eine von der App gespeicherte PDF: das Original ist eingebettet bzw. der Dateianfang, die Notizen liegen bei
            if (PdfExporter.maybeOurs(f)) {
                val emb = PdfExporter.readEmbedded(ctx, f, ctx.cacheDir, File(ctx.filesDir, "img").apply { mkdirs() }) { src -> src != null && !store.pdfFile(src).exists() }
                val src = emb.source
                // Original fehlt hier und ist nicht eingebettet: vom Server holen (/.pdfcanvas/src)
                if (src != null && src != imported && !store.pdfFile(src).exists() && emb.original == null && ncPath != null) {
                    val t = File(ctx.cacheDir, "src-$src.pdf")
                    if (de.belm.pdfcanvas.Nextcloud.fetchSource(ctx, ncPath, src, t, ncAcc)) runCatching { store.importFile(t) }
                    t.delete()
                }
                if (src != null && src != imported && (store.pdfFile(src).exists() || emb.original != null)) {
                    emb.original?.let { o -> if (!store.pdfFile(src).exists()) store.importFile(o).also { got -> check(got == src) { "Eingebettetes Original passt nicht" } }; o.delete() }
                    sha = src
                    remoteNotes = emb.notes
                    prefs.edit().putString("exSha_$src", imported).commit()
                }
            }
            val lk = lockFor(ctx, sha)
            try {
            val count = PDDocument.load(store.pdfFile(sha)).use { it.numberOfPages }
            AnnotImport.prepare(ctx, store, sha, embed = false)
            val doc = store.loadInk(sha, count)
            val s = DocSession(ctx, store, sha, f, doc, count)
            s.lock = lk
            remoteNotes?.let { r ->
                val local = store.inkJson(sha)
                when {
                    local == null -> { store.saveInk(r, sha); s.replaceDoc(store.loadInk(sha, count)); note = "Notizen aus der PDF übernommen" }
                    sameNotes(local, r) -> Unit
                    // eigene Notizen seit dem letzten Speichern in diese Datei unverändert → die aus der Datei sind der neuere Stand
                    store.inkSavedAt(sha) <= prefs.getLong("exSaved_$sha", 0L) && inkSavedIn(r) > store.inkSavedAt(sha) -> {
                        store.backupInk(sha); store.saveInk(r, sha); s.replaceDoc(store.loadInk(sha, count)); note = "Neuere Notizen aus der PDF übernommen"
                    }
                    inkSavedIn(r) > prefs.getLong("exSaved_$sha", 0L) -> { s.mergeNotes(r, NoteMerge.base(ctx, NoteMerge.fileKey(sha))); note = "Notizen aus der PDF zusammengeführt" }
                }
                // die Datei ist unser Stand: Fremdänderung erst ab jetzt erkennen – nur, wenn auch in sie gespeichert wird
                if (savesTo(prefs, sha, f)) prefs.edit().putString("exTail_$sha", tailStamp(f)).commit()
                if (prefs.getLong("exSaved_$sha", 0L) == 0L) prefs.edit().putLong("exSaved_$sha", inkSavedIn(r)).commit()
                NoteMerge.saveBase(ctx, NoteMerge.fileKey(sha), r)
            } ?: run {
                // fremde PDF: Stand merken, damit eine spätere Änderung in einem anderen Programm erkannt wird
                // (gespeichert wird in eine andere Datei, z. B. „… annotiert.pdf“: deren Merker nicht überschreiben)
                if (savesTo(prefs, sha, f)) prefs.edit().putString("exTail_$sha", tailStamp(f)).commit()
            }
            s.lastStamp = store.inkSavedAt(sha)
            s.openNote = note
            return s
            } catch (e: Throwable) { runCatching { lk.second.release(); lk.first.close() }; throw e }
        }

        /** Wird in [f] gespeichert (kein anderes Ziel „… annotiert.pdf“ gemerkt)? Nur dann gehört exTail_ zu [f]. */
        private fun savesTo(prefs: android.content.SharedPreferences, sha: String, f: File) =
            prefs.getString("pcTarget_$sha", null)?.let { File(it).absoluteFile == f.absoluteFile } ?: true

        /** Sperre holen; gehalten von einem anderen Fenster/Prozess → [AlreadyOpenPc]. */
        private fun lockFor(ctx: Context, sha: String): Pair<java.nio.channels.FileChannel, java.nio.channels.FileLock> {
            val f = File(File(ctx.filesDir, "ink").apply { mkdirs() }, "$sha.lock")
            val ch = java.nio.channels.FileChannel.open(f.toPath(), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE)
            val l = try { ch.tryLock() } catch (_: java.nio.channels.OverlappingFileLockException) { null }
            if (l == null) { ch.close(); throw AlreadyOpenPc() }
            return ch to l
        }

        fun sameNotes(a: String, b: String): Boolean {
            val saved = Regex("\"saved\"\\s*:\\s*-?\\d+,?")
            return a.replace(saved, "") == b.replace(saved, "")
        }
    }
}
