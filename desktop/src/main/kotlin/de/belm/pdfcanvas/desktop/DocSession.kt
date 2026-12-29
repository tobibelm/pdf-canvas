package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.AnnotImport
import de.belm.pdfcanvas.AnnotSync
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.NoteMerge
import de.belm.pdfcanvas.NoteMerge.sameNotes
import de.belm.pdfcanvas.Paper
import de.belm.pdfcanvas.PdfExporter
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.inkSavedIn
import org.apache.pdfbox.pdmodel.PDDocument
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.CRC32

/** Dasselbe Dokument ist schon in einem anderen PDF-Canvas-Fenster offen (zwei Fenster würden sich die Notizen überschreiben). */
class AlreadyOpenPc(val sha: String) : Exception(de.belm.pdfcanvas.L.t("Dieses Dokument ist schon in einem anderen PDF-Canvas-Fenster offen"))

/** Ziel wurde seit dem letzten eigenen Speichern woanders geändert und enthält keine Notizen der App (fremdes Programm). */
class TargetChangedPc : Exception(de.belm.pdfcanvas.L.t("Die PDF wurde inzwischen in einem anderen Programm geändert"))

/** Sperre auf ein offenes Dokument ([f] = files/ink/<sha>.lock), auch gegen andere PDF-Canvas-Prozesse. */
private class DocLock(private val f: File, private val ch: java.nio.channels.FileChannel) {
    fun release() { runCatching { ch.close() }; held -= f }

    companion object {
        /** In diesem Programm gehalten: ein zweiter Kanal auf dieselbe Datei gäbe die Sperre unter Linux beim Schließen frei. */
        private val held = java.util.concurrent.ConcurrentHashMap.newKeySet<File>()

        /** Sperre holen; ist das Dokument schon offen (Tab, anderes Fenster) → [AlreadyOpenPc]. */
        fun get(ctx: Context, sha: String): DocLock {
            val f = File(File(ctx.filesDir, "ink").apply { mkdirs() }, "$sha.lock").absoluteFile
            if (!held.add(f)) throw AlreadyOpenPc(sha)
            try {
                val ch = java.nio.channels.FileChannel.open(f.toPath(), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE)
                if (ch.tryLock() == null) { ch.close(); throw AlreadyOpenPc(sha) }
                return DocLock(f, ch)
            } catch (e: Throwable) { held -= f; throw e }
        }
    }
}

/**
 * Ein geöffnetes Dokument am PC – nach den Regeln der App (EditorOpen/EditorSave):
 *  - Kennung = SHA-256 des Originals; eine von der App gespeicherte PDF bringt Original und Notizen mit (readEmbedded).
 *  - Notizen in files/ink/<sha>.json, „saved“ streng steigend; vor dem Ersetzen eine Sicherung.
 *  - Notizen in der Datei, die hier noch nicht drin sind ([NoteMerge.known]) = anderes Gerät → zusammenführen (Basis [NoteMerge.fileBase]).
 *  - Speichern: Export in eine Zwischendatei, prüfen, dann atomar an die Stelle der Datei; Ende nachlesen (exTail_).
 *    Wurde die Datei seitdem fremd geändert, wird nicht ungefragt überschrieben.
 */
class DocSession private constructor(
    val ctx: Context, val store: Store, val sha: String, target: File, val doc: DocState, val pageCount: Int,
) {
    private val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
    /** Datei, in die gespeichert wird (die geöffnete oder „… annotiert.pdf“ daneben). */
    var target: File = target
    /** Die geöffnete Datei trägt unsere Notizen schon – auch umbenannt, verschoben oder kopiert: gespeichert wird genau in sie zurück. */
    var ours = false; private set
    /** Sie hat aber einen anderen Stand, als hier zu sehen ist (ältere Kopie, Original neu geladen): Strg+S schreibt ihn hinein, Ansehen allein nicht. */
    var behind = false; private set
    private var lastStamp = store.inkSavedAt(sha)
    private var backedUp = false
    /** Hält fest, dass dieses Dokument offen ist. */
    private var lock: DocLock? = null
    /** Eintrag in der Bibliothek: „file:<pfad>“ oder „nextcloud:…“. */
    var uri = ""; private set

    /** Dateien mit genau dem Inhalt, der hier schon eingelesen ist (geöffnete Datei, selbst gespeicherte PDF) → Ende der Datei. */
    private val seen = HashMap<File, String>()
    /** Steckt [f], wie es jetzt auf der Platte liegt, schon in diesem Dokument? Dann reicht es, den Tab zu zeigen. */
    fun holds(f: File) = seen[f.absoluteFile]?.let { t -> runCatching { tailStamp(f) }.getOrNull() == t } == true

    /** Geschlossen: Hintergrund-Abgleich darf nichts mehr in die Ablage schreiben (ein neu geöffnetes Fenster gilt). */
    @Volatile var closed = false; private set

    /** Dokument schließen: Sperre freigeben (Notizen sind da schon gesichert). */
    fun close() { closed = true; lock?.release(); lock = null }

    /** Vor dem Ersetzen der Notizen (Oberflächen-Thread): offenes Textfeld abschließen, Auswahl aufheben. */
    var beforeReplace: (() -> Unit)? = null
    /** Nach dem Ersetzen: Ansicht neu aufbauen, Rückgängig-Verlauf verwerfen (er gehört zum alten Stand). */
    var afterReplace: (() -> Unit)? = null

    /** Merker sicher schreiben – klappt es nicht, ist das ein Fehler (sonst entschiede die App später mit alten Werten). */
    private fun commit(e: android.content.SharedPreferences.Editor) = commitOrThrow(e)

    /** Mit WebDAV verknüpft (gespeichert wird dorthin statt in eine Datei). */
    var cloud = false
    /** Notizen wurden von außen ersetzt/zusammengeführt: die PDF enthält sie noch nicht. */
    @Volatile var pdfStale = false
    /** Der Inhalt der geöffneten Datei ließ sich nicht ganz übernehmen: nie als „unser Stand“ behandeln. */
    var unsure = false; private set
    /** Stand der geöffneten Datei, wenn ein anderes Programm ihre Seiten geändert hat (zu sehen ist die eigene Fassung) und danach noch nicht gefragt wurde. */
    var rebuilt: String? = null; private set
    /** Was beim Öffnen passiert ist (für die Statuszeile). */
    var openNote: String? = null; private set
    val shownPdf: File get() = store.shownPdf(sha)
    val imgDir: File get() = File(ctx.filesDir, "img").apply { mkdirs() }

    /** Änderungen seit dem letzten Sichern (zählt [edits] hoch, [saveNotes] merkt sich den Stand). */
    @Volatile var edits = 0
    private var savedEdits = 0
    fun dirty() = edits != savedEdits

    fun nextStamp(): Long = store.stampAfter(sha, lastStamp)

    /** Gerade getippter, noch offener Text: gehört in jeden gesicherten Stand (er steht erst nach dem Abschließen im Dokument). */
    var pending: ((DocState) -> Unit)? = null

    /** Jetziger Stand mit dem Text, der gerade getippt wird – für alles, was gesichert, exportiert oder gedruckt wird. */
    fun current(): DocState = onEdt { doc.snapshot().also { pending?.invoke(it) } }

    /** Notizen sichern (oft, wie die App alle 1,5 s nach der letzten Änderung). Nur auf dem Oberflächen-Thread (dort wird auch gezeichnet und geändert). [always]: auch unverändert mit neuem Stempel. */
    fun saveNotes(always: Boolean = false): Long {
        val e = edits
        val snap = current()
        val stamp = nextStamp()
        val text = snap.toJsonText(stamp)
        // nichts geändert: alter Stempel bleibt – sonst hielten andere Geräte denselben Stand immer wieder für neuer
        val had = store.inkSavedAt(sha)
        if (!always && had > 0 && store.inkJson(sha)?.let { sameNotes(it, text) } == true) { lastStamp = maxOf(lastStamp, had); savedEdits = e; return had }
        // wie die App: Stand beim Öffnen und alle 30 Minuten; Seite gelöscht/geleert → der Stand davor auf jeden Fall
        if (doc.droppedInk) { store.backupInk(sha); doc.droppedInk = false } else store.autoBackup(sha, first = !backedUp)
        backedUp = true
        store.saveInk(text, sha)
        lastStamp = stamp; savedEdits = e
        return stamp
    }

    /** Stände, die bewusst nicht übernommen wurden ([de.belm.pdfcanvas.Nextcloud.overrule]), gelten ab jetzt als bekannt. */
    fun overruled(stamps: Set<Long>) { doc.seen.addAll(stamps); saveNotes(always = true) }

    /**
     * PDF schreiben (Speichern, Schließen). [overwrite]: auch wenn die Datei inzwischen fremd geändert wurde (was darin an Notizen hier fehlt, liegt
     * danach unter „Frühere Fassungen“). [move]: danach gehört das
     * Dokument zu [to] („Speichern unter“) – klappt das Schreiben nicht, bleibt alles beim Alten.
     * Vorher wird eine inzwischen von einem anderen Gerät gespeicherte Fassung eingearbeitet ([mergeFromTarget]).
     */
    fun savePdf(overwrite: Boolean = false, to: File = target, move: Boolean = false) {
        // Notizen zuerst sichern: scheitert das Schreiben der PDF (oder wird gefragt), ist nichts verloren
        onEdt { saveNotes() }
        if (!overwrite && otherNotes != null && samePath(to, opened)) throw TargetChangedPc()
        val own = move || samePath(to, target)
        val before = if (to.exists()) tailStamp(to) else null
        // kein Merker, aber die Datei gibt es: unbekannter Stand, nicht „unserer“
        val known = prefs.getString("exTail_$sha", null) ?: ""
        if (own && !overwrite && before != null && before != known && !mergeFromTarget(known)) throw TargetChangedPc()
        if (overwrite && before != null && before != known) store.setAside(to, sha, imgDir)
        // genau dieser Stand geht in die Datei (Schnappschuss auf dem Oberflächen-Thread)
        val (saved, json, snap) = onEdt { val st = saveNotes(); doc.seen.add(st); Triple(st, store.inkJson(sha) ?: current().toJsonText(st), current()) }
        // Verknüpfung (Symlink): die Datei dahinter ersetzen – sonst träte die neue Fassung an die Stelle der Verknüpfung, und die Datei bliebe alt
        val real = to.toPath().let { p -> if (Files.isSymbolicLink(p)) runCatching { p.toRealPath() }.getOrDefault(p) else p }.toAbsolutePath()
        val tmp = File(real.parent.toFile(), "." + to.name + ".pdfcanvas-tmp")
        try {
            val opt = PdfExporter.Options(gridInMargin = true, defaultPaper = doc.paper?.copy(template = null) ?: Paper.DEFAULT, imgDir = imgDir,
                annots = prefs.getBoolean("pdfAnnots", true), saved = saved, textAnnots = prefs.getBoolean("textAnnots", false))
            opt.notesJson = json
            PdfExporter.export(ctx, store.pdfFile(sha), snap, tmp, opt)
            // prüfen, bevor die alte Datei ersetzt wird: lädt sie, hat sie Seiten?
            PDDocument.load(tmp).use { require(it.numberOfPages > 0) { "Gespeicherte PDF hat keine Seiten" } }
            FileOutputStream(tmp, true).use { it.fd.sync() }
            val want = tailStamp(tmp)
            val ownSha = store.shaOf(tmp)
            // das Erzeugen dauert bei großen Skripten Sekunden: hat inzwischen jemand anders gespeichert, von vorn
            if ((own || overwrite) && to.exists() && tailStamp(to) != before) return savePdf(overwrite, to, move)
            Features.swap(tmp, real.toFile())
            check(tailStamp(to) == want) { "PDF kam nicht vollständig an" }
            Features.warnImages(opt)
            if (own) {
                if (move) { target = to; opened = to; uri = "file:" + to.absolutePath; ours = true }
                seen[to.absoluteFile] = want; behind = false
                commit(prefs.edit().putString("exSha_$sha", ownSha).putString("ownSha_$sha", ownSha).putLong("exSaved_$sha", saved)
                    .putInt("exPages_$sha", snap.layout.size).putString("exTail_$sha", want))
                // gemeinsamer Ausgangsstand, falls ein anderes Gerät diese Datei weiterbearbeitet
                NoteMerge.saveBase(ctx, NoteMerge.fileKey(sha), json)
                if (samePath(to, opened)) { otherNotes = null; ownPlace(uri) }
            }
        } finally { tmp.delete() }
    }

    /**
     * Die Datei wurde seit unserem Speichern geändert. Hat die App sie woanders gespeichert (eigene Notizen drin), werden
     * diese eingearbeitet; Änderungen fremder Programme an unseren Anmerkungen werden übernommen. false = fremde Datei, nicht
     * lesbar oder mit Fremdem darin, das hier niemand übernehmen kann (Stempel …): fragen statt überschreiben.
     * [known] leer: der Stand der Datei ist unbekannt (Ziel gewechselt) – dann ohne gemeinsamen Stand, es wird nichts gelöscht.
     */
    private fun mergeFromTarget(known: String): Boolean {
        val tail = tailStamp(target)
        if (!mergeFrom(target, unknown = known.isEmpty())) return false
        // dieser Stand der Datei steckt jetzt in den Notizen: scheitert das Schreiben danach, nicht noch einmal einarbeiten
        commit(prefs.edit().putString("exTail_$sha", tail))
        return true
    }

    /** Dasselbe für eine beliebige Datei (die PDF vom Server). */
    fun mergeFrom(f: File, unknown: Boolean): Boolean {
        val emb = PdfExporter.readEmbedded(ctx, f, ctx.cacheDir, imgDir) { false }
        val notes = emb.notes?.takeIf { readable(it) }
        if (emb.source != sha || emb.unsafe || notes == null) return false
        val ours = prefs.getLong("exSaved_$sha", 0L)
        val base = NoteMerge.base(ctx, NoteMerge.fileKey(sha))
        val stamp = inkSavedIn(notes)
        val news = stamp !in doc.seen && (unknown || !NoteMerge.known(doc.seen, notes, ours)) && (base == null || !sameNotes(base, notes))
        if (news) {
            onEdt { mergeNotes(notes, if (unknown && NoteMerge.seenIn(notes) == null) null else NoteMerge.fileBase(ctx, store, sha, notes)) }
            openNote = "Fassung eines anderen Geräts eingearbeitet"
        }
        val ch = emb.changes ?: return news || stamp > ours
        onEdt {
            beforeReplace?.invoke()
            if (AnnotSync.apply(doc, ch)) { openNote = "Änderungen aus der PDF übernommen"; edits++; saveNotes(); afterReplace?.invoke() }
        }
        if (ch.kept > 0) return false
        if (news) NoteMerge.saveBase(ctx, NoteMerge.fileKey(sha), notes)
        commit(prefs.edit().putLong("exSaved_$sha", maxOf(ours, stamp)))
        return true
    }

    private fun readable(json: String) = runCatching { DocState.fromJson(store.parseInk(json), pageCount) }.isSuccess

    /** Notizen durch [json] ersetzen (vorher sichern) – nur, wenn sie sich lesen lassen; sonst bleibt alles, wie es ist. [replaced] wie bei [Store.backupInk]. */
    fun adopt(json: String, replaced: Boolean = false) {
        DocState.fromJson(store.parseInk(json), pageCount)
        store.backupInk(sha, replaced); backedUp = true
        store.saveInk(json, sha)
        reload()
    }

    /** Die geöffnete Datei enthält Notizen einer fremden Fassung (nicht unsere Datei): der Nutzer entscheidet, siehe [takeOther]. */
    var otherNotes: String? = null; private set
    /** Sie stecken schon in den eigenen (jetzt oder früher dazugenommen): nicht noch einmal fragen – die Datei bleibt trotzdem fremd. */
    var otherTaken = false; private set
    /** Sie sind aus unserem zuletzt gespeicherten Stand entstanden: eine neuere eigene Fassung, z. B. vom Tablet in einem anderen Ordner. */
    var newer = false; private set
    private var opened: File = target

    /**
     * Notizen der fremden Fassung zu den eigenen dazunehmen (gelöscht wird nichts); die fremde Datei bleibt, wie sie ist. Eine neuere eigene
     * ([newer]) gilt auch mit dem, was dort gelöscht wurde, und in diese Datei wird ab jetzt gespeichert.
     */
    fun takeOther() {
        val r = otherNotes ?: return
        mergeNotes(r, if (newer) NoteMerge.fileBase(ctx, store, sha, r) else null); edits++
        otherTaken = true
        if (!newer || !uri.startsWith("file:")) return
        ours = true; target = opened; otherNotes = null
        // was sonst an der Datei geändert wurde, prüft das nächste Speichern
        commit(prefs.edit().putString("exTail_$sha", ""))
    }

    /** Notizen zu dieser PDF, die in [f] stecken; null: eine andere PDF, oder ohne (lesbare) Notizen. */
    fun notesIn(f: File): String? = PdfExporter.readEmbedded(ctx, f, ctx.cacheDir, null) { false }.let { e -> e.notes?.takeIf { e.source == sha && readable(it) } }

    /** Sind [notes] ein Stand, der hier schon drinsteckt (und kein fremder)? */
    fun has(notes: String): Boolean {
        val local = store.inkJson(sha)
        return "@" + inkSavedIn(notes) !in others(prefs, sha) && (inkSavedIn(notes) in doc.seen || local != null && sameNotes(local, notes))
    }

    /** In diese Datei hat man bewusst gespeichert: ab jetzt ist es die eigene. */
    fun ownPlace(place: String) {
        val o = others(prefs, sha)
        if (place in o) commit(prefs.edit().putString("other_$sha", (o - place).joinToString("\n")))
    }

    /** Fremde Notizen [remote] mit den eigenen zusammenführen (ohne Basis wird nichts gelöscht) und in [doc] übernehmen. */
    private fun mergeNotes(remote: String, base: String?) {
        beforeReplace?.invoke()
        val local = doc.snapshot().toJsonText(lastStamp)
        val stamp = maxOf(nextStamp(), inkSavedIn(remote) + 1)
        val merged = NoteMerge.merge(base, local, remote, stamp, store.pdfFile(sha))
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
        doc.seen.addAll(d.seen)
        afterReplace?.invoke()
    }

    companion object {
        /** Dateien und Stände („@Stempel“) anderer Leute zu dieser PDF: sie gelten nie als eigene, auch wenn ihre Notizen hier dazugenommen sind. */
        private fun others(prefs: android.content.SharedPreferences, sha: String): Set<String> =
            prefs.getString("other_$sha", null).orEmpty().split('\n').filter { it.isNotEmpty() }.toSet()

        fun tailStamp(f: File): String = java.io.RandomAccessFile(f, "r").use { raf ->
            val size = raf.length(); val n = minOf(size, 65536L).toInt()
            val b = ByteArray(n); raf.seek(size - n); raf.readFully(b)
            "$size:${CRC32().apply { update(b, 0, n) }.value}"
        }

        /**
         * Datei öffnen (Lade-Thread). Wirft InkUnreadable, wenn die Notizen beschädigt sind – dann wird nichts angefasst. [asIs]: die PDF, wie sie ist, als
         * eigenes Dokument – auch wenn sie aus einem anderen entstanden ist.
         */
        fun open(ctx: Context, store: Store, f: File, ncPath: String? = null, ncAcc: String = "", asIs: Boolean = false): DocSession {
            val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
            val imported = store.importFile(f)
            var sha = imported
            var note: String? = null
            var emb: PdfExporter.Embedded? = null
            val here = if (ncPath == null) "file:" + f.absolutePath else de.belm.pdfcanvas.Nextcloud.recentUri(ncAcc, ncPath)
            /** Liegt die geöffnete Datei dort, wo unsere Fassung von [sha] hingehört (Kachel, gemerktes Ziel, Verknüpfung)? */
            fun atHome(sha: String): Boolean {
                val link = de.belm.pdfcanvas.Nextcloud.link(ctx, sha)?.takeIf { ncPath != null && it.acc == ncAcc }
                return link != null && (link.path == ncPath || link.target == ncPath) || store.recent(sha)?.let { it.uri == here || it.exportUri == here } == true ||
                    ncPath == null && prefs.getString("pcTarget_$sha", null)?.let { samePath(File(it), f) } == true
            }
            // eine von der App gespeicherte PDF: das Original ist eingebettet bzw. der Dateianfang, die Notizen liegen bei (als eigenes Dokument schon bekannt: das bleibt sie)
            if (!asIs && store.recent(imported) == null && PdfExporter.maybeOurs(f)) {
                val e = PdfExporter.readEmbedded(ctx, store.pdfFile(imported), ctx.cacheDir, File(ctx.filesDir, "img").apply { mkdirs() }) { src -> src != null && !store.pdfFile(src).exists() }
                // ohne beiliegende Notizen (eingebrannt oder ohne Notizen exportiert, neu gedruckt): ein eigenes Dokument – sonst öffnete sich das
                // Skript, es fehlte, was in der Datei zu sehen ist, und Strg+S schriebe in die Datei, die man weitergeben wollte
                // (eine Kopie, in der ein anderes Programm Seiten geändert hat: ebenso)
                val src = e.source?.takeIf { e.notes != null && !e.unsafe || atHome(it) }
                if (src == null) { e.original?.delete(); if (e.unsafe) note = "In dieser PDF wurden woanders Seiten geändert – als eigenes Dokument geöffnet" }
                // Original fehlt hier und ist nicht eingebettet: vom Server holen (/.pdfcanvas/src)
                if (src != null && src != imported && !store.pdfFile(src).exists() && e.original == null && ncPath != null) {
                    val t = File(ctx.cacheDir, "src-$src.pdf")
                    if (de.belm.pdfcanvas.Nextcloud.fetchSource(ctx, ncPath, src, t, ncAcc)) runCatching { store.importFile(t) }
                    t.delete()
                }
                if (src != null && src != imported && (store.pdfFile(src).exists() || e.original != null)) {
                    e.original?.let { o -> if (!store.pdfFile(src).exists()) store.importFile(o).also { got -> check(got == src) { "Eingebettetes Original passt nicht" } }; o.delete() }
                    sha = src
                    emb = e
                }
            }
            val lk = DocLock.get(ctx, sha)
            try {
            val count = try { PDDocument.load(store.pdfFile(sha)).use { it.numberOfPages } }
                catch (e: org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException) { throw e }
                catch (e: java.io.IOException) { throw java.io.IOException(de.belm.pdfcanvas.L.t("Das ist keine PDF, oder sie ist beschädigt"), e) }
            require(count > 0) { de.belm.pdfcanvas.L.t("Die PDF hat keine Seiten") }
            store.freshStart(sha)
            AnnotImport.prepare(ctx, store, sha, embed = false)
            val doc = store.loadInk(sha, count)
            // gespeichert wird ins gemerkte Ziel („… annotiert.pdf“), solange es da ist, sonst in die geöffnete Datei; exTail_ gehört immer zum Ziel
            val last = prefs.getString("pcTarget_$sha", null)?.let { File(it) }?.takeIf { ncPath == null && it.exists() }
            val s = DocSession(ctx, store, sha, last ?: f, doc, count)
            s.opened = f; s.lock = lk; s.uri = here
            // Stand der Datei ganz übernommen? Sonst passt der Merker nie, und das Speichern prüft bzw. fragt
            var taken = true
            // Stand genau der eingelesenen Bytes – die Datei selbst kann inzwischen schon wieder neuer sein
            val tail = tailStamp(store.pdfFile(imported))
            if (ncPath == null) s.seen[f.absoluteFile] = tail
            emb?.let { e ->
                // (nur die Anmerkungen, die das Original selbst mitbringt, sind keine eigenen Notizen)
                val local = store.ownInk(sha)
                val r = e.notes?.takeIf { s.readable(it) }
                taken = r != null && !e.unsafe && e.changes != null && e.changes.kept == 0
                val base = NoteMerge.base(ctx, NoteMerge.fileKey(sha))
                val stamp = r?.let { inkSavedIn(it) }
                val others = others(prefs, sha)
                val foreign = here in others || "@$stamp" in others
                // Ist das unsere Datei? Eine annotierte Kopie von jemand anderem (gleiche Vorlage) darf die eigenen Notizen weder
                // ersetzen noch beim Zusammenführen welche löschen – und wird auch nicht ungefragt überschrieben
                // (eine ältere eigene Fassung – Kopie, zurückgespielte Sicherung – steckt schon in den Notizen hier)
                val old = r != null && stamp in doc.seen && !foreign
                val mine = local == null || r == null || old || sameNotes(local, r) || base != null && sameNotes(base, r) ||
                    prefs.getString("ownSha_$sha", null) == imported || !foreign && atHome(sha)
                if (mine && ncPath == null) { s.ours = true; s.target = f }
                if (!mine) {
                    s.otherNotes = r; taken = false; s.otherTaken = stamp in doc.seen
                    val from = r?.let { NoteMerge.seenIn(it) }.orEmpty()
                    s.newer = store.inkSavedAt(sha) in from || prefs.getLong("exSaved_$sha", 0L).let { it > 0 && it in from } &&
                        prefs.getString("exSha_$sha", null) == prefs.getString("ownSha_$sha", null)
                    if (!s.newer) commitOrThrow(prefs.edit().putString("other_$sha", (others + here + "@$stamp").joinToString("\n")))
                } else if (r != null && prefs.getString("pcIn_$sha", null) != imported) {
                    val ours = prefs.getLong("exSaved_$sha", 0L)
                    when {
                        local == null -> { s.adopt(r); note = "Notizen aus der PDF übernommen" }
                        sameNotes(local, r) || NoteMerge.known(doc.seen, r, ours) -> Unit
                        // eigene Notizen seit dem letzten Speichern in diese Datei unverändert, und sie ist daraus entstanden → der neuere Stand
                        store.inkSavedAt(sha) <= ours && inkSavedIn(r) > store.inkSavedAt(sha) && NoteMerge.seenIn(r)?.contains(ours) != false -> { s.adopt(r); note = "Neuere Notizen aus der PDF übernommen" }
                        else -> { s.mergeNotes(r, NoteMerge.fileBase(ctx, store, sha, r)); note = "Notizen aus der PDF zusammengeführt" }
                    }
                    // was ein anderes Programm (Xodo …) danach an den Anmerkungen geändert hat
                    e.changes?.let { if (AnnotSync.apply(doc, it)) {
                        store.backupInk(sha); s.backedUp = true
                        store.saveInk(doc.toJsonText(s.nextStamp()), sha)
                        s.pdfStale = true; note = "Änderungen aus der PDF übernommen"
                    } }
                    if (!old) NoteMerge.saveBase(ctx, NoteMerge.fileKey(sha), r)
                    // erst merken, wenn alles abgelegt ist
                    commitOrThrow(prefs.edit().putString("pcIn_$sha", imported).putString("exSha_$sha", imported).putLong("exSaved_$sha", maxOf(ours, inkSavedIn(r))))
                }
                store.dropIfUnused(imported)
            }
            if (ncPath == null && samePath(s.target, f)) commitOrThrow(prefs.edit().putString("exTail_$sha", if (taken) tail else ""))
            s.unsure = !taken
            if (emb?.unsafe == true && s.otherNotes == null && tail != prefs.getString("rebuilt_$sha", null)) s.rebuilt = tail
            s.lastStamp = store.inkSavedAt(sha)
            val saved = prefs.getLong("exSaved_$sha", 0L)
            if (ncPath == null && saved > 0) {
                // letztes Mal ohne Speichern geschlossen: beim Schließen nachholen – aber nicht in einer zweiten Kopie, die man nur ansieht
                if (s.lastStamp > saved && (last == null || samePath(last, s.target))) s.pdfStale = true
                s.behind = samePath(s.target, f) && store.inkJson(sha).let { l -> l != null && emb?.notes.let { it == null || !sameNotes(l, it) } }
            }
            s.openNote = note
            return s
            } catch (e: Throwable) {
                // nicht lesbar (Passwort, kaputt): die gerade abgelegte Kopie nicht für immer behalten; die Sperre schützt sie bis hier vor anderen Fenstern
                runCatching { store.dropIfUnused(imported) }
                lk.release(); throw e
            }
        }

        private fun commitOrThrow(e: android.content.SharedPreferences.Editor) { if (!e.commit()) throw java.io.IOException(de.belm.pdfcanvas.L.t("Einstellungen ließen sich nicht schreiben")) }
        fun samePath(a: File, b: File) = a.absoluteFile == b.absoluteFile

        /** Gerade irgendwo offen (hier als Tab oder in einem anderen Fenster)? Dann dürfen seine Notizen nicht weggeräumt werden. */
        fun inUse(ctx: Context, sha: String) = try { DocLock.get(ctx, sha).release(); false } catch (_: AlreadyOpenPc) { true }
    }
}
