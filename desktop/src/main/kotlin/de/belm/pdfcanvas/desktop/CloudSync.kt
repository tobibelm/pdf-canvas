package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Nextcloud
import de.belm.pdfcanvas.NoteMerge
import de.belm.pdfcanvas.Paper
import de.belm.pdfcanvas.PdfExporter
import de.belm.pdfcanvas.Store
import java.io.File

/**
 * WebDAV/Nextcloud am PC – dieselben Funktionen und Regeln wie in der App (Nextcloud.kt wird mitbenutzt):
 * Notizen in /.pdfcanvas/<sha>.json, Hochladen nur mit If-Match, bei zwei Fassungen zusammenführen (Basis bekannt) oder fragen.
 * Notizen lesen → zusammenführen → ablegen → Ansicht neu laden laufen in einem Stück auf dem Oberflächen-Thread ([onEdt]):
 * dazwischen kann kein Strich dazukommen, der sonst beim Neuladen fehlte. Das Netz läuft davor/danach im Hintergrund,
 * immer unter Nextcloud.ioLock (ein Abgleich nach dem anderen, wie in der App).
 */
object CloudSync {
    /** Ergebnis des Abgleichs beim Öffnen bzw. nach dem Hochladen. */
    enum class Sync { NOTHING, PUSHED, ADOPTED, MERGED, CLASH }

    /** Datei vom Server öffnen: herunterladen, wie eine lokale öffnen, verknüpfen (wie EditorOpen, Zweig ncFile). [asIs]: siehe [DocSession.open]. */
    fun open(ctx: Context, store: Store, acc: String, path: String, asIs: Boolean = false): DocSession {
        val c = Nextcloud.config(ctx, acc) ?: throw IllegalStateException(de.belm.pdfcanvas.L.t("WebDAV ist nicht angemeldet"))
        val dl = File(ctx.cacheDir, "nc-" + System.nanoTime() + ".pdf")
        var offline = false
        val etag = try { Nextcloud.download(c, path, dl) ?: throw java.io.FileNotFoundException(path) } catch (e: Exception) {
            // kein Netz, Server streikt: die letzte Fassung von hier, abgeglichen wird später. Auf dem Server gelöscht: sagen
            val here = store.recents().firstOrNull { it.uri == Nextcloud.recentUri(acc, path) && store.pdfFile(it.sha).exists() }
            if (here == null || e is java.io.FileNotFoundException) throw e
            store.pdfFile(here.sha).copyTo(dl, true); offline = true; null
        }
        val imported = store.shaOf(dl)
        val s = try { DocSession.open(ctx, store, dl, ncPath = path, ncAcc = acc, asIs = asIs) } finally { dl.delete() }
        if (offline) { s.cloud = true; return s }   // über den Server nichts Neues merken
        // ab hier hält die Sitzung die Sperre des Dokuments: geht etwas schief, wieder freigeben
        try {
            val sha = s.sha
            val name = path.substringAfterLast('/')
            val linked = Nextcloud.link(ctx, sha)
            val old = linked?.takeIf { it.acc == acc }
            val ours = sha != imported
            val known = etag.takeIf { !s.unsure }
            if (linked == null || linked.acc == acc) when {
                // fremde Fassung: nicht zum Speicherziel machen, beim Speichern fragen
                s.otherNotes != null -> if (old == null) Nextcloud.setLink(ctx, sha, Nextcloud.Link(path, origEtag = null, acc = acc))
                // Stand dieser Datei ist übernommen → gilt als bekannt; sonst fragt das Speichern
                ours && old != null && (old.path == path || old.target == path) -> if (!s.unsure && old.target == path) { old.pdfEtag = etag; Nextcloud.setLink(ctx, sha, old) }
                ours && name.endsWith(" annotiert.pdf") -> if (old == null) Nextcloud.setLink(ctx, sha,
                    Nextcloud.Link(path.removeSuffix(" annotiert.pdf") + ".pdf", Nextcloud.Mode.COPY, known, acc = acc))
                ours -> Nextcloud.setLink(ctx, sha, Nextcloud.Link(path, Nextcloud.Mode.ORIGINAL, known, origEtag = known, acc = acc))
                old?.path == path -> { old.origEtag = etag; Nextcloud.setLink(ctx, sha, old) }
                else -> Nextcloud.setLink(ctx, sha, Nextcloud.Link(path, origEtag = etag, acc = acc))
            }
            s.cloud = true
            // erstes Öffnen ohne eigene Notizen: vom Server holen
            val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
            if (store.ownInk(sha) == null && !prefs.getBoolean("ncPulled_$sha", false)) {
                synchronized(Nextcloud.ioLock) {
                    Nextcloud.pullInk(ctx, sha, s.imgDir)?.let { r ->
                        s.adopt(r.json)
                        Nextcloud.markSynced(ctx, sha, r.etag, r.saved, json = r.json)
                    }
                }
                prefs.edit().putBoolean("ncPulled_$sha", true).commit()
            }
            return s
        } catch (e: Throwable) { s.close(); throw e }
    }

    /**
     * Notizen mit dem Server abgleichen (EditorOpen.syncNotes): Server unverändert → eigene nachreichen; hier unverändert →
     * Server-Stand übernehmen (Sicherung vorher); beide geändert → mit gemeinsamem Stand zusammenführen, sonst CLASH (fragen).
     * Ein inzwischen geschlossenes Dokument fasst der Abgleich nicht mehr an.
     */
    fun syncNotes(s: DocSession, editedSinceSave: Boolean): Sync = synchronized(Nextcloud.ioLock) {
        if (s.closed) return Sync.NOTHING
        val ctx = s.ctx; val store = s.store; val sha = s.sha
        val l = Nextcloud.link(ctx, sha) ?: return Sync.NOTHING
        val remote = Nextcloud.pullInk(ctx, sha, s.imgDir) ?: return Sync.NOTHING
        if (remote.etag != null && remote.etag == l.inkEtag) {
            if (store.inkSavedAt(sha) > l.syncedAt) store.inkJson(sha)?.let { if (Nextcloud.pushInk(ctx, sha, it, s.imgDir)) return Sync.PUSHED }
            return Sync.NOTHING
        }
        val r = onEdt {
            if (s.closed) return@onEdt null
            if (s.dirty()) s.saveNotes()
            val local = store.ownInk(sha); val at = store.inkSavedAt(sha)
            when {
                local != null && NoteMerge.sameNotes(local, remote.json) -> Sync.NOTHING
                // der Stand dort steckt schon in unserem (z. B. über die PDF gekommen): nur unseren nachreichen
                local != null && remote.saved in store.seen(sha) -> Sync.PUSHED
                // hier seit dem letzten Abgleich nichts Neues, oder der Stand dort ist aus unserem entstanden
                (local == null || at <= l.syncedAt || NoteMerge.seenIn(remote.json)?.contains(at) == true) && !editedSinceSave && !s.dirty() -> {
                    s.replaceNotes { s.adopt(remote.json) }
                    s.pdfStale = true
                    Sync.ADOPTED
                }
                !NoteMerge.hasBase(ctx, sha) -> Sync.CLASH
                else -> { mergeLocked(s, remote); Sync.MERGED }
            }
        } ?: return Sync.NOTHING
        if (r != Sync.CLASH) Nextcloud.markSynced(ctx, sha, remote.etag, remote.saved, json = remote.json)
        if (r == Sync.MERGED || r == Sync.PUSHED) store.inkJson(sha)?.let { Nextcloud.pushInk(ctx, sha, it, s.imgDir) }
        return r
    }

    /** Auf dem Oberflächen-Thread: aktuelle Notizen sichern, mit [remote] zusammenführen, ablegen, neu laden. */
    private fun mergeLocked(s: DocSession, remote: Nextcloud.Remote) {
        s.replaceNotes {
            val local = s.store.inkJson(s.sha) ?: remote.json
            val stamp = maxOf(System.currentTimeMillis(), remote.saved + 1, s.store.inkSavedAt(s.sha) + 1)
            val merged = NoteMerge.merge(NoteMerge.base(s.ctx, s.sha), local, remote.json, stamp, s.store.pdfFile(s.sha))
            s.store.backupInk(s.sha)
            s.store.saveInk(merged, s.sha)
        }
        s.pdfStale = true
    }

    /** Server-Fassung mit der eigenen zusammenführen (EditorSave.mergeRemote); das Ergebnis geht gleich wieder hoch. */
    fun mergeRemote(s: DocSession): Unit = synchronized(Nextcloud.ioLock) {
        if (s.closed) return
        val remote = Nextcloud.pullInk(s.ctx, s.sha, s.imgDir) ?: throw IllegalStateException(de.belm.pdfcanvas.L.t("Keine Notizen auf dem Server"))
        onEdt { mergeLocked(s, remote) }
        Nextcloud.markSynced(s.ctx, s.sha, remote.etag, remote.saved, json = remote.json)
        s.store.inkJson(s.sha)?.let { Nextcloud.pushInk(s.ctx, s.sha, it, s.imgDir) }
        Unit
    }

    /** „Die vom Server“: eigene Fassung sichern und durch die des Servers ersetzen. */
    fun takeRemote(s: DocSession): Unit = synchronized(Nextcloud.ioLock) {
        if (s.closed) return
        val remote = Nextcloud.pullInk(s.ctx, s.sha, s.imgDir) ?: throw IllegalStateException(de.belm.pdfcanvas.L.t("Keine Notizen auf dem Server"))
        onEdt { s.replaceNotes { s.adopt(remote.json, replaced = true) }; s.pdfStale = true }
        Nextcloud.markSynced(s.ctx, s.sha, remote.etag, remote.saved, json = remote.json)
        Unit
    }

    /** „Diese hier behalten“: die Notizen auf dem Server überstimmen; ersetzt werden sie beim nächsten Hochladen (siehe [Nextcloud.overrule]). */
    fun keepMine(s: DocSession) {
        if (s.closed) return
        val known = Nextcloud.overrule(s.ctx, s.store, s.sha)
        onEdt { s.overruled(known) }
    }

    /** Die PDF auf dem Server wurde woanders geändert: das Neue daraus übernehmen, wie bei einer Datei. null = übernommen; sonst der Stand der PDF dort, aus der sich nichts übernehmen lässt (andere PDF, Stempel …): fragen. */
    fun mergePdf(s: DocSession): String? = synchronized(Nextcloud.ioLock) {
        val l = Nextcloud.link(s.ctx, s.sha) ?: return ""
        val c = Nextcloud.config(s.ctx, l.acc) ?: return ""
        val f = File(s.ctx.cacheDir, "nc-" + System.nanoTime() + ".pdf")
        try {
            val etag = Nextcloud.download(c, l.target ?: return "", f) ?: return ""
            if (!s.store.isOriginal(f, s.sha) && !s.mergeFrom(f, unknown = l.pdfEtag == null)) return etag
            Nextcloud.pdfKnown(s.ctx, s.sha, etag)
            return null
        } finally { f.delete() }
    }

    /** Nur die Notizen hochladen (etwa 15 s nach der letzten Änderung, wie die App). false = Server hat eine andere Fassung. */
    fun pushNotes(s: DocSession): Boolean = synchronized(Nextcloud.ioLock) {
        // erst unter der Sperre lesen: ein Abgleich dazwischen hätte sonst schon Neueres hochgeladen
        if (s.closed) return true
        val json = s.store.inkJson(s.sha) ?: return true
        return Nextcloud.pushInk(s.ctx, s.sha, json, s.imgDir)
    }

    /**
     * PDF + Notizen hochladen (EditorSave.runExport, Zweig WebDAV). Wirft Nextcloud.Clash bei zwei Fassungen:
     * nur Notizen und gemeinsamer Stand bekannt → der Aufrufer führt zusammen und speichert erneut, sonst fragen.
     * [force]: die PDF dort ersetzen, auch wenn sie woanders geändert wurde (andere Notizen nie, siehe [keepMine]).
     * Ganz unter ioLock: ein Abgleich dazwischen könnte sonst gerade eingearbeitete Notizen mit diesem älteren Stand überschreiben.
     */
    fun pushPdf(s: DocSession, force: Boolean = false): Unit = synchronized(Nextcloud.ioLock) {
        val ctx = s.ctx; val sha = s.sha
        // Schnappschuss auf dem Oberflächen-Thread: genau dieser Stand geht hoch
        val (saved, json, snap) = onEdt { val st = s.saveNotes(); s.doc.seen.add(st); Triple(st, s.store.inkJson(sha)!!, s.doc.snapshot()) }
        val tmp = File(ctx.cacheDir, "export-$sha.pdf")
        try {
            val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
            val opt = PdfExporter.Options(gridInMargin = true, defaultPaper = snap.paper?.copy(template = null) ?: Paper.DEFAULT, imgDir = s.imgDir,
                annots = prefs.getBoolean("pdfAnnots", true), saved = saved, textAnnots = prefs.getBoolean("textAnnots", false))
            opt.notesJson = json
            PdfExporter.export(ctx, s.store.pdfFile(sha), snap, tmp, opt)
            Nextcloud.push(ctx, sha, tmp, json, s.store.pdfFile(sha), s.imgDir, force)
            val own = s.store.shaOf(tmp)
            if (!prefs.edit().putString("exSha_$sha", own).putString("ownSha_$sha", own).putLong("exSaved_$sha", saved).putInt("exPages_$sha", snap.layout.size).commit())
                throw java.io.IOException(de.belm.pdfcanvas.L.t("Einstellungen ließen sich nicht schreiben"))
            NoteMerge.saveBase(ctx, NoteMerge.fileKey(sha), json)
            Features.warnImages(opt)
            s.pdfStale = false
            Nextcloud.link(ctx, sha)?.let { l -> l.target?.let { s.ownPlace(Nextcloud.recentUri(l.acc, it)) } }
        } finally { tmp.delete() }
    }

    fun needsMode(ctx: Context, sha: String) = Nextcloud.link(ctx, sha)?.mode == null
}
