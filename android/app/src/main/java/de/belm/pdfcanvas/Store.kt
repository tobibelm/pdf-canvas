package de.belm.pdfcanvas

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Dateiablage im App-Ordner:
 *   pdf/<sha>.pdf     unveränderte Kopie des Originals (PdfRenderer braucht eine seekbare Datei)
 *   ink/<sha>.json    Notizen (Autosave) — das ist die editierbare Wahrheit
 *   recents.json      Bibliothek: zuletzt geöffnete Skripte
 */
class Store(private val ctx: Context) {
    private val pdfDir = File(ctx.filesDir, "pdf").apply { mkdirs() }
    private val inkDir = File(ctx.filesDir, "ink").apply { mkdirs() }
    private val recentsFile = File(ctx.filesDir, "recents.json")

    class Recent(val uri: String, val name: String, val sha: String, val opened: Long, val exportUri: String?) {
        fun toJson() = JSONObject().put("uri", uri).put("name", name).put("sha", sha)
            .put("opened", opened).put("export", exportUri ?: "")
    }

    fun pdfFile(sha: String) = File(pdfDir, "$sha.pdf")

    /** Anzeige-Kopie mit fest eingezeichneten fremden Anmerkungen ([AnnotImport]) – nur wenn es welche gibt. */
    fun viewFile(sha: String) = File(pdfDir, "$sha.view.pdf")

    /** Was angezeigt wird: die Anzeige-Kopie, sonst das Original. */
    fun shownPdf(sha: String) = viewFile(sha).takeIf { it.exists() } ?: pdfFile(sha)

    private fun dropPdf(sha: String) {
        pdfFile(sha).delete(); viewFile(sha).delete()
        File(File(ctx.filesDir, "text"), "$sha.annots").delete(); File(File(ctx.filesDir, "text"), "$sha.labels").delete()
        // Textindex und Vorschau-Caches (können mehrere MB sein) – sonst blieben sie bei verwaisten Dokumenten liegen
        File(File(ctx.filesDir, "text"), "$sha.json").delete()
        File(File(ctx.filesDir, "text"), "$sha.ink.json").delete()
        File(File(ctx.filesDir, "text"), "$sha.sizes").delete()
        File(ctx.cacheDir, "boxes/$sha").deleteRecursively()
        File(ctx.cacheDir, "thumbs").listFiles { _, n -> n.startsWith("r_${sha}_") }?.forEach { it.delete() }
    }

    /** Kopiert die PDF in den App-Ordner; liefert den SHA-256. */
    /** [onProgress]: Anteil 0–1 des Kopierens (-1, wenn die Größe [total] unbekannt ist). */
    fun import(uri: Uri, total: Long = -1, onProgress: ((Float) -> Unit)? = null): String =
        importStream(ctx.contentResolver.openInputStream(uri), total, onProgress)

    fun importFile(f: File, onProgress: ((Float) -> Unit)? = null): String = importStream(f.inputStream(), f.length(), onProgress)

    private fun importStream(stream: java.io.InputStream?, total: Long, onProgress: ((Float) -> Unit)?): String {
        // eigene Zwischendatei je Import: zwei gleichzeitige Importe schrieben sonst in dieselbe Datei
        val tmp = File.createTempFile("import", ".tmp", pdfDir)
        val md = MessageDigest.getInstance("SHA-256")
        try { stream.use { input ->
            requireNotNull(input) { L.t("Datei lässt sich nicht öffnen") }
            tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                var done = 0L
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    md.update(buf, 0, r)
                    out.write(buf, 0, r)
                    done += r
                    onProgress?.invoke(if (total > 0) (done.toFloat() / total).coerceAtMost(1f) else -1f)
                }
            }
        } } catch (e: Throwable) { tmp.delete(); throw e }
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        val dst = pdfFile(sha)
        if (dst.exists()) tmp.delete() else if (!tmp.renameTo(dst)) { tmp.delete(); throw java.io.IOException(L.t("Datei lässt sich nicht speichern")) }
        return sha
    }

    fun shaOf(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val r = input.read(buf); if (r < 0) break; md.update(buf, 0, r) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun displayName(uri: Uri): String {
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { return it }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Dokument.pdf"
    }

    /** Dauerhafte Freigabe – über [Folders.persistIfNeeded] (überspringt Dateien in verknüpften Ordnern, räumt alte ab). */
    fun takePermission(uri: Uri, write: Boolean = false) {
        runCatching { Folders.persistIfNeeded(ctx, uri, write) }
    }

    // ---- Notizen ----

    /** [parsed]: liefert die schon (nebenher) gelesene Datei – sonst wird sie hier gelesen. */
    fun loadInk(sha: String, pageCount: Int, parsed: (() -> JSONObject)? = null): DocState {
        val f = File(inkDir, "$sha.json")
        if (f.exists()) try {
            val o = parsed?.invoke() ?: parseInk(f.readText())
            return DocState.fromJson(o, pageCount).also { d ->
                // auch der zuletzt in die PDF gespeicherte Stand steckt hier drin; von einer älteren App-Version: dazu der gemeinsame Ausgangsstand
                d.seen.add(lastInFile(sha))
                if (!o.has("seen")) NoteMerge.base(ctx, NoteMerge.fileKey(sha))?.let { d.seen.add(inkSavedIn(it)) }
                d.seen.remove(0L)
            }
        } catch (e: Throwable) {
            // Speicher knapp ist kein Schaden an den Notizen: nicht als „unlesbar“ melden (dort böte die App sonst an, eine
            // ältere Fassung darüberzuschreiben) – auch nicht, wenn es im Lese-Thread passierte (dann als Ursache verpackt)
            if (e is OutOfMemoryError || e.cause is OutOfMemoryError)
                throw java.io.IOException(L.t("Zu wenig Arbeitsspeicher für diese Notizen – andere Apps schließen und noch einmal öffnen"), e)
            // unlesbare Notizen: NICHT leer weitermachen – der nächste Strich (und der Abgleich) würde sie überschreiben.
            // Kopie, die keine Sicherungs-Runde je löscht; die Datei selbst bleibt unangetastet
            if (f.length() > 0) runCatching {
                val bad = File(inkDir, "$sha.json.bad-${f.lastModified()}")
                if (!bad.exists()) f.copyTo(bad)
            }
            throw InkUnreadable(e, sha)
        }
        return DocState(sha, pageCount)
    }

    private fun lastInFile(sha: String) = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).getLong("exSaved_$sha", 0L)

    /** Herkunft der Notizen, wie sie jetzt in der Ablage liegen ([DocState.seen]). */
    fun seen(sha: String): Set<Long> = inkJson(sha)?.let { NoteMerge.seenIn(it).orEmpty() + inkSavedIn(it) }.orEmpty() + lastInFile(sha) - 0L

    /** Zeitpunkt der letzten Notiz-Speicherung (für den Abgleich mit anderen Geräten). Gemerkt pro Dateistand. */
    fun inkSavedAt(sha: String): Long {
        val f = File(inkDir, "$sha.json")
        val stamp = f.lastModified() xor (f.length() shl 20)
        savedCache[sha]?.let { (s, v) -> if (s == stamp) return v }
        // „saved“ steht am Ende der Datei: nur das Ende lesen statt die ganze (evtl. mehrere MB große) JSON zu parsen
        val v = runCatching {
            java.io.RandomAccessFile(f, "r").use { raf ->
                val n = minOf(raf.length(), 256L).toInt()
                raf.seek(raf.length() - n)
                val b = ByteArray(n); raf.readFully(b)
                SAVED_RE.find(String(b))?.groupValues?.get(1)?.toLong()
            } ?: 0L // die App schreibt „saved“ immer zuletzt; fehlt es am Ende, gibt es keins
        }.getOrDefault(0)
        savedCache[sha] = stamp to v
        return v
    }

    /** Schneller Leser; bei unerwartetem Inhalt sicherheitshalber der Standard-Parser. */
    fun parseInk(text: String): JSONObject = runCatching { FastJson.parseObject(text) }.getOrElse { JSONObject(text) }

    fun inkJson(sha: String): String? = File(inkDir, "$sha.json").takeIf { it.exists() }?.readText()

    fun saveInk(json: String, sha: String) = synchronized(inkLock) {
        // eine Schreibstelle für alle Threads (Speichern, Öffnen/Abgleich): sonst teilen sich zwei die .tmp-Datei
        val f = File(inkDir, "$sha.json")
        val tmp = File(inkDir, "$sha.json.tmp")
        writeSynced(tmp, json)
        // atomar ersetzen (auch wenn die Datei schon da ist – File.renameTo kann das unter Windows nicht); klappt es nicht,
        // die alte Datei behalten und den Fehler melden (dann bleibt „ungesichert“ stehen)
        if (!replaceFile(tmp, f)) throw java.io.IOException(L.t("Notizen ließen sich nicht ablegen"))
    }

    /** [from] atomar an die Stelle von [to] setzen; false, wenn es nicht geht. */
    private fun replaceFile(from: File, to: File): Boolean {
        try {
            java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            return true
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
        } catch (_: Exception) { }
        return try {
            java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING); true
        } catch (_: Exception) { from.renameTo(to) }
    }

    /** Schreiben und auf den Speicher zwingen – sonst kann nach einem harten Ausschalten eine leere Datei den Platz der alten einnehmen. */
    private fun writeSynced(f: File, text: String) {
        java.io.FileOutputStream(f).use { os ->
            os.write(text.toByteArray())
            os.flush()
            runCatching { os.fd.sync() }
        }
    }

    // ---- Bibliothek ----

    fun recents(): List<Recent> = synchronized(lock) {
        // gemerkt bis zum nächsten Schreiben: der Editor fragt bei jedem Seitenwechsel danach
        cache?.takeIf { cacheFor == recentsKey() }?.let { return it }
        if (!recentsFile.exists()) return emptyList()
        val key = recentsKey()
        fun parse(): List<Recent> {
            val a = JSONArray(recentsFile.readText())
            // ein kaputter Eintrag darf nicht die ganze Bibliothek leeren
            return (0 until a.length()).mapNotNull { i ->
                runCatching {
                    a.getJSONObject(i).let {
                        Recent(it.getString("uri"), it.getString("name"), it.getString("sha"),
                            it.optLong("opened"), it.optString("export").ifEmpty { null })
                    }
                }.getOrNull()
            }.sortedByDescending { it.opened }
        }
        // ein einmaliger Lesefehler (Speicherdruck, kurzer E/A-Fehler) ist kein kaputtes Format: noch einmal lesen
        runCatching { parse() }.recoverCatching { Thread.sleep(80); parse() }.onSuccess { cache = it; cacheFor = key; recentsFailed = false }.getOrElse {
            // wirklich unlesbare Liste aufheben, bevor das nächste Öffnen sie überschreibt – und ältere Sicherungen nicht verdrängen
            if (recentsFile.length() > 0) runCatching {
                val bad = File(recentsFile.parentFile, "recents.json.bad")
                if (bad.exists()) bad.renameTo(File(recentsFile.parentFile, "recents.json.bad-${bad.lastModified()}"))
                recentsFile.copyTo(bad, overwrite = true)
                recentsFile.parentFile?.listFiles { _, n -> n.startsWith("recents.json.bad-") }?.sortedByDescending { it.name }?.drop(3)?.forEach { it.delete() }
            }
            recentsFailed = true
            emptyList()
        }
    }

    /** Auch Größe und Zeit: am PC kann ein zweites Fenster (eigener Prozess) die Liste geändert haben. */
    private fun recentsKey() = "${recentsFile.path}|${recentsFile.lastModified()}|${recentsFile.length()}"

    fun recent(sha: String) = recents().firstOrNull { it.sha == sha }

    fun touchRecent(uri: String, name: String, sha: String, exportUri: String? = recent(sha)?.exportUri) {
        synchronized(lock) {
            val all = recents()
            // neues Speicherziel: der gemerkte Stand der alten Zieldatei gilt dort nicht (sonst „woanders geändert“ bei jeder neuen Datei)
            // (nur bei echtem Wechsel: ein aus dem Papierkorb zurückgeholter Eintrag behält den gemerkten Stand)
            val old = all.firstOrNull { it.sha == sha }
            if (old != null && old.exportUri != exportUri)
                ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().remove("exTail_$sha").remove("saveBlocked_$sha").remove("saveLost_$sha").apply()
            val list = all.filter { it.sha != sha }.toMutableList()
            list.add(0, Recent(uri, name, sha, System.currentTimeMillis(), exportUri))
            writeRecents(list)
        }
    }

    /** Angezeigten Namen eines Eintrags ändern (Datei bleibt, wie sie ist). */
    fun renameRecent(sha: String, name: String) {
        synchronized(lock) { writeRecents(recents().map { if (it.sha == sha) Recent(it.uri, name, it.sha, it.opened, it.exportUri) else it }) }
    }

    /**
     * Datei außerhalb der App umbenannt ([new]) oder gelöscht (null): Einträge nachziehen. Ein gelöschtes Original gibt es nur
     * noch als Kopie in der App: der Eintrag zählt dann als eigenes Dokument („local:“). Trug der Eintrag den alten
     * Dateinamen ([oldName]), heißt er jetzt wie die Datei ([newName]) – eigene Namen in der Bibliothek bleiben.
     */
    fun moved(old: String, new: String?, oldName: String? = null, newName: String? = null) {
        synchronized(lock) {
            val all = recents()
            if (all.none { it.uri == old || it.exportUri == old }) return
            fun base(n: String) = n.removeSuffix(".pdf").removeSuffix(".PDF")
            writeRecents(all.map { r ->
                val name = if (r.uri == old && new != null && oldName != null && newName != null && base(r.name) == base(oldName))
                    (if (newName.endsWith(".pdf", true)) newName else "$newName.pdf") else r.name
                Recent(if (r.uri == old) new ?: "local:$name" else r.uri, name, r.sha, r.opened, if (r.exportUri == old) new else r.exportUri)
            })
        }
    }

    /**
     * Ganzer Ordner umbenannt/verschoben: alle Einträge darunter ([oldPrefix] + [sep] + …; Android trennt mit „%2F“) nachziehen.
     * [newPrefix] null = gelöscht: die Dokumente bleiben, ihr Speicherort dort ist weg (wie bei [moved]).
     */
    fun movedFolder(oldPrefix: String, newPrefix: String?, sep: String = "/") {
        synchronized(lock) {
            fun map(u: String?) = if (u != null && u.startsWith(oldPrefix + sep)) newPrefix?.plus(u.removePrefix(oldPrefix)) else u
            val all = recents()
            if (all.none { map(it.uri) != it.uri || map(it.exportUri) != it.exportUri }) return
            writeRecents(all.map { r -> Recent(map(r.uri) ?: "local:${r.name}", r.name, r.sha, r.opened, map(r.exportUri)) })
        }
    }

    /** Gerade importierte Datei wieder weg, wenn sie zu keinem Eintrag gehört (z. B. war es nur eine annotierte Fassung). */
    fun dropIfUnused(sha: String) {
        synchronized(lock) { if (recents().none { it.sha == sha } && !File(inkDir, "$sha.json").exists()) dropPdf(sha) }
    }

    /**
     * Automatische Sicherung vor dem Überschreiben: beim ersten Speichern einer Sitzung ([first], = Stand beim Öffnen)
     * und danach höchstens alle 30 Minuten. Scheitert sie (Speicher knapp), läuft das eigentliche Speichern trotzdem.
     */
    fun autoBackup(sha: String, first: Boolean) = runCatching {
        if (ctx.filesDir.usableSpace < 200L shl 20) return@runCatching
        val newest = versions(sha).firstOrNull()?.first ?: 0L
        if (first || System.currentTimeMillis() - newest >= AUTO_EVERY) backupInk(sha)
    }

    /**
     * Nächster „saved“-Stempel ohne laufende Sitzung: nie älter als der Stand hier, der zuletzt abgeglichene ([Nextcloud.Link.syncedAt])
     * und [more] (z. B. der einer fremden Fassung) – auch wenn die Uhr eines anderen Geräts vorgeht.
     */
    fun stampAfter(sha: String, vararg more: Long): Long =
        maxOf(System.currentTimeMillis(), inkSavedAt(sha) + 1, (Nextcloud.link(ctx, sha)?.syncedAt ?: 0L) + 1, (more.maxOrNull() ?: 0L) + 1)

    /** Fremde Fassung [json] als Sicherung ablegen (erscheint unter „Frühere Fassungen“); atomar wie [backupInk]. */
    fun backupText(sha: String, json: String) {
        val bak = File(inkDir, "$sha.json.bak-${System.currentTimeMillis()}")
        val part = File(bak.path + ".part")
        try { part.writeText(json); if (!part.renameTo(bak)) throw java.io.IOException("Sicherung nicht ablegbar") } finally { part.delete() }
    }

    /** Notizen-Text mit neuem Stempel (geprüft: wirft, wenn er sich nicht lesen lässt). */
    fun restamped(json: String, sha: String): String {
        parseInk(json)   // nur prüfen: lässt sich nicht lesen → Ausnahme, nichts wird ersetzt
        // im Text ersetzen statt neu schreiben (gleiche Bytes wie vorher, nur „saved“ am Ende neu – wo [inkSavedAt] ihn sucht)
        val st = stampAfter(sha)
        val t = json.trimEnd()
        val m = Regex(""",?\s*"saved"\s*:\s*-?\d+\s*}$""").find(t)
        val body = if (m != null) t.substring(0, m.range.first) else t.removeSuffix("}").trimEnd()
        // sie ersetzt bewusst, was hier jetzt steht: auch das zählt als bekannt – sonst nähme das andere Gerät es wieder dazu
        return NoteMerge.withSeen(body, NoteMerge.seenIn(json).orEmpty() + inkSavedIn(json) + seen(sha) - 0L) + ",\"saved\":" + st + "}"
    }

    /** Notizen sichern, bevor sie durch eine andere Fassung ersetzt werden; welche bleiben, regelt [backupsToDrop]. */
    fun backupInk(sha: String) {
        val f = File(inkDir, "$sha.json")
        // gleiche Fassung wie die letzte Sicherung: nichts Neues (sonst verdrängen Auto-Merges die letzte gute)
        val last = versions(sha).firstOrNull()?.second
        if (f.exists() && !(last != null && sameBytes(last, f))) {
            // erst ganz kopieren, dann umbenennen: eine halbe Sicherung (Speicher voll) darf nie als neueste Fassung erscheinen
            val bak = File(inkDir, "$sha.json.bak-${System.currentTimeMillis()}")
            val part = File(bak.path + ".part")
            try { f.copyTo(part, overwrite = true); if (!part.renameTo(bak)) throw java.io.IOException("Sicherung nicht ablegbar") }
            finally { part.delete() }
        }
        val list = versions(sha)
        val drop = backupsToDrop(list.map { it.first to it.second.length() }, System.currentTimeMillis())
        list.filter { it.first in drop }.forEach { it.second.delete() }
    }

    private fun sameBytes(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        return runCatching {
            a.inputStream().buffered().use { x -> b.inputStream().buffered().use { y ->
                var same = true
                while (same) { val i = x.read(); if (i != y.read()) same = false else if (i < 0) break }
                same
            } }
        }.getOrDefault(false)
    }

    /** Frühere Fassungen der Notizen (Sicherungen), neueste zuerst: Zeitpunkt und Datei. */
    fun versions(sha: String): List<Pair<Long, File>> =
        backups(sha).mapNotNull { f -> f.name.substringAfterLast("-").toLongOrNull()?.let { it to f } }.sortedByDescending { it.first }

    private fun backups(sha: String) = inkDir.listFiles { _, n -> n.startsWith("$sha.json.bak-") }?.toList() ?: emptyList()

    /**
     * Aus der Bibliothek entfernen. Notizen werden nicht gelöscht, sondern nach files/trash verschoben (30 Tage),
     * PDF-Kopie, Sicherungen, Vorschaubilder, Suchindex und Verknüpfungen fallen weg.
     */
    fun forget(sha: String) {
        // Notizen samt PDF-Kopie und Bibliothekseintrag in den Papierkorb (gleicher Zeitstempel = ein Eintrag zum Wiederherstellen)
        val ts = System.currentTimeMillis()
        val notes = File(inkDir, "$sha.json").takeIf { it.exists() }
        // Klappt schon das Verschieben der Notizen nicht (Speicher voll), bleibt alles, wie es ist: sonst lägen PDF und
        // Eintrag im Papierkorb, ohne dass der Papierkorb sie anzeigt (er listet nur Einträge mit Notiz-Datei).
        if (notes != null && !toTrash(notes, ts)) return
        val gone = try {
            synchronized(lock) {
                val all = recents()
                writeRecents(all.filter { it.sha != sha })
                all.filter { it.sha == sha }
            }
        } catch (e: Exception) {
            // Eintrag bleibt in der Bibliothek: dann auch seine Notizen
            if (notes != null) File(trashDir, "$ts-${notes.name}").renameTo(notes)
            throw e
        }
        // eigene Dokumente ohne Kopie anderswo: die PDF in der App ist die einzige – auch ohne Notizen in den Papierkorb
        val onlyPdf = gone.firstOrNull()?.let { pdfOnlyHere(it) } == true && pdfFile(sha).exists()
        var pdfKept = true
        var trashed = false
        // eigener Papierkorb-Eintrag (Notiz-Platzhalter): scheitert schon der, bleibt alles, wie es ist – sonst wäre die
        // einzige PDF weg und im Papierkorb (der nur Einträge mit Notiz-Datei listet) stünde nichts
        if (notes == null && onlyPdf && !runCatching { File(trashDir, "$ts-$sha.json").writeText(NO_NOTES) }.isSuccess) {
            synchronized(lock) { writeRecents((recents() + gone).sortedByDescending { it.opened }) }
            return
        }
        if (notes != null || onlyPdf) {
            if (notes == null) runCatching { File(trashDir, "$ts-$sha.json").writeText(NO_NOTES) }
            if (notes != null || File(trashDir, "$ts-$sha.json").exists()) {
                pdfFile(sha).takeIf { it.exists() }?.let { pdfKept = toTrash(it, ts) }
                // mit Nextcloud-Verknüpfung, damit ein wiederhergestelltes Dokument weiter abgleicht
                gone.firstOrNull()?.let { r -> trashed = runCatching { File(trashDir, "$ts-$sha.recent")
                    .writeText(r.toJson().apply { Nextcloud.linkJson(ctx, sha)?.let { put("ncLink", it) } }.toString()) }.isSuccess }
            }
        }
        // einzige Kopie nicht in den Papierkorb gekommen (Speicher voll): lieber liegen lassen als löschen
        if (pdfKept || !onlyPdf) dropPdf(sha)
        // die Sicherungen (.bak) bleiben: das Aufräumen entfernt sie nach 30 Tagen
        File(File(ctx.filesDir, "text"), "$sha.json").delete()
        File(File(ctx.filesDir, "text"), "$sha.ink.json").delete()
        File(File(ctx.filesDir, "text"), "$sha.sizes").delete()
        File(ctx.cacheDir, "boxes/$sha").deleteRecursively()
        File(ctx.cacheDir, "thumbs").listFiles { _, n -> n.startsWith("r_${sha}_") }?.forEach { it.delete() }
        ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().remove("pdfDirty_$sha").remove("keepInApp_$sha").remove("ncPulled_$sha").remove("saveBlocked_$sha").remove("saveLost_$sha").apply()
        Nextcloud.dropLink(ctx, sha)
        savedCache.remove(sha)
        // Freigaben der Datei abgeben – für den Eintrag im Papierkorb erst beim endgültigen Löschen (sonst ginge sie
        // nach dem Wiederherstellen nicht mehr auf)
        releaseUnused((if (trashed) gone.drop(1) else gone).flatMap { listOfNotNull(it.uri, it.exportUri) })
    }

    /** Freigaben abgeben, wenn kein Bibliothekseintrag sie mehr braucht. */
    private fun releaseUnused(uris: List<String>) {
        val still = recents().flatMap { listOfNotNull(it.uri, it.exportUri) }.toHashSet()
        for (u in uris) if (u !in still && u.startsWith("content:")) Folders.release(ctx, Uri.parse(u))
    }

    /** Freigaben eines Papierkorb-Eintrags (.recent) abgeben, bevor er endgültig gelöscht wird. */
    private fun releaseTrashed(recent: File?) {
        val j = recent?.let { f -> runCatching { JSONObject(f.readText()) }.getOrNull() } ?: return
        releaseUnused(listOf(j.optString("uri"), j.optString("export")))
    }

    /** Notizen haben nur diese App als Kopie (kein gespeichertes PDF, keine Nextcloud)? */
    fun notesOnlyHere(r: Recent) = (hasInk(r.sha) || pdfOnlyHere(r)) && r.exportUri == null && Nextcloud.link(ctx, r.sha) == null

    /** Stehen die letzten Änderungen an den Notizen nur in dieser App (gespeicherte PDF bzw. Server sind auf einem älteren Stand)? */
    fun newerHere(r: Recent) = hasInk(r.sha) && (Nextcloud.link(ctx, r.sha)?.let { inkSavedAt(r.sha) > it.syncedAt }
        ?: (r.exportUri != null && ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).getBoolean("pdfDirty_${r.sha}", false)))

    /** Eigenes Dokument (Foto, Zusammenfügen, Teilen …): die PDF-Kopie in der App ist die einzige, solange nichts gespeichert wurde. */
    fun pdfOnlyHere(r: Recent) = r.uri.startsWith("local:") && r.exportUri == null && Nextcloud.link(ctx, r.sha) == null && pdfFile(r.sha).exists()

    private val trashDir get() = File(ctx.filesDir, "trash").apply { mkdirs() }
    /** Platzhalter im Papierkorb, wenn nur eine PDF ohne Notizen entfernt wurde (der Eintrag braucht eine „.json“-Datei). */
    private val NO_NOTES = "{}"

    /** false: weder verschoben noch kopiert – [f] liegt noch an seinem Platz. */
    private fun toTrash(f: File, ts: Long = System.currentTimeMillis()): Boolean {
        val dst = File(trashDir, "$ts-${f.name}")
        val ok = f.renameTo(dst) || runCatching { f.copyTo(dst, overwrite = true); f.delete() }.isSuccess
        if (ok) dst.setLastModified(System.currentTimeMillis())
        return ok
    }

    private fun writeRecents(list: List<Recent>) {
        synchronized(lock) {
            cache = null
            val tmp = File(recentsFile.parentFile, "recents.json.tmp")
            writeSynced(tmp, JSONArray().apply { list.forEach { put(it.toJson()) } }.toString())
            // nie erst löschen: bricht es dazwischen ab, wäre die Bibliothek leer
            if (!replaceFile(tmp, recentsFile)) throw java.io.IOException(L.t("Datei lässt sich nicht speichern"))
        }
    }

    // ---- Papierkorb ----

    /** Ein entferntes Dokument im Papierkorb: Notizen, ggf. PDF-Kopie und alter Bibliothekseintrag. */
    class Trashed(val sha: String, val at: Long, val name: String?, val notes: File, val pdf: File?, val recent: File?) {
        val bytes get() = notes.length() + (pdf?.length() ?: 0)
    }

    /** Inhalt des Papierkorbs, neueste zuerst. Dateinamen: „<zeit>-<sha>.json|.pdf|.recent“. */
    fun trashed(): List<Trashed> {
        val re = Regex("""(\d+)-([0-9a-f]{64})\.(json|pdf|recent)""")
        val files = trashDir.listFiles()?.mapNotNull { f -> re.matchEntire(f.name)?.let { m -> Triple(m.groupValues[1].toLong(), m.groupValues[2], m.groupValues[3]) to f } }.orEmpty()
        return files.filter { it.first.third == "json" }.map { (k, notes) ->
            val (ts, sha, _) = k
            fun part(ext: String) = files.firstOrNull { it.first.first == ts && it.first.second == sha && it.first.third == ext }?.second
            val rec = part("recent")
            val name = rec?.let { runCatching { JSONObject(it.readText()).getString("name") }.getOrNull() }
            Trashed(sha, ts, name, notes, part("pdf"), rec)
        }.sortedByDescending { it.at }
    }

    /**
     * Zurückholen. Ist das Dokument schon wieder in der Bibliothek (eigene Notizen), bleibt alles, wie es ist (false).
     * Ohne PDF-Kopie kommen nur die Notizen zurück: sie erscheinen, sobald die gleiche PDF wieder geöffnet wird.
     */
    fun restore(t: Trashed): Boolean {
        val ink = File(inkDir, "${t.sha}.json")
        val pdf = pdfFile(t.sha)
        val noNotes = t.notes.length() <= NO_NOTES.length.toLong()   // nur die PDF lag im Papierkorb
        if (if (noNotes) pdf.exists() else ink.exists()) return false
        val r = t.recent?.let { f -> runCatching { JSONObject(f.readText()) }.getOrNull() }
        // Eintrag zuerst: geht das nicht (Speicher voll), liegt noch alles im Papierkorb – sonst stünde es in keiner der beiden Listen
        if (pdf.exists() || t.pdf != null) touchRecent(r?.optString("uri")?.ifEmpty { null } ?: pdf.toURI().toString(),
            r?.optString("name")?.ifEmpty { null } ?: "Wiederhergestellt.pdf", t.sha, r?.optString("export")?.ifEmpty { null })
        r?.optString("ncLink")?.ifEmpty { null }?.let { if (Nextcloud.link(ctx, t.sha) == null) Nextcloud.putLinkJson(ctx, t.sha, it) }
        t.pdf?.let { if (!pdf.exists() && !it.renameTo(pdf)) { it.copyTo(pdf, overwrite = true); it.delete() } else if (pdf.exists()) it.delete() }
        if (noNotes) t.notes.delete()
        else {
            if (!t.notes.renameTo(ink)) { t.notes.copyTo(ink); t.notes.delete() }
            ink.setLastModified(System.currentTimeMillis())   // die 30 Tage bis zum Aufräumen zählen neu
        }
        t.recent?.delete()
        // ob die gespeicherte PDF den Stand der Notizen hat, ist nicht mehr bekannt (beim Entfernen vergessen): neu schreiben lassen
        if (!noNotes) ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().putBoolean("pdfDirty_${t.sha}", true).apply()
        return true
    }

    /** Endgültig löschen. */
    fun purge(t: Trashed) { releaseTrashed(t.recent); t.notes.delete(); t.pdf?.delete(); t.recent?.delete() }

    /** Gibt es Notizen? Eine Datei ohne Seiten, Lesezeichen und Seitenfolge (nur das Papier des Hefts) zählt nicht. */
    fun hasInk(sha: String): Boolean {
        val f = File(inkDir, "$sha.json")
        if (!f.exists() || f.length() <= 80) return false
        if (f.length() > 600) return true
        val t = runCatching { f.readText() }.getOrNull() ?: return true
        return !(t.contains("\"pages\":{}") && t.contains("\"bookmarks\":{}") && !t.contains("\"layout\""))
    }

    /**
     * Aufräumen (höchstens einmal am Tag, im Hintergrund aufrufen): verwaiste Dateien ohne Bibliothekseintrag
     * und ohne Nextcloud-Verknüpfung, älter als 30 Tage. Notizen (und die PDF dazu) gehen in den Papierkorb,
     * nur eine PDF ohne Notizen wird gelöscht. Papierkorb-Inhalt älter als 30 Tage wird gelöscht.
     */
    fun cleanup() {
        val p = ctx.getSharedPreferences("library", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong("cleanup", 0) < DAY) return
        // Bibliothek war unlesbar (Liste dann fast leer): sonst hielte das Aufräumen alles für verwaist
        // (gilt, solange eine aufgehobene unlesbare Liste da ist – nach Ablauf einer Frist würden sonst alle damals nicht
        // wieder geöffneten Notizen als verwaist in den Papierkorb und 30 Tage später endgültig gelöscht)
        val listBroken = recentsFailed || recentsFile.parentFile?.listFiles { _, n -> n.startsWith("recents.json.bad") }?.isNotEmpty() == true
        p.edit().putLong("cleanup", now).apply()
        val old = now - 30 * DAY
        val shaRe = Regex("[0-9a-f]{64}")
        val keep = HashSet<String>()
        synchronized(lock) { recents().forEach { keep.add(it.sha) } }
        keep.addAll(Nextcloud.linkedShas(ctx))
        // offene Tabs im Editor ebenfalls behalten
        ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).getString("tabs", null)?.let { t -> shaRe.findAll(t).forEach { keep.add(it.value) } }
        fun orphan(sha: String) = sha.matches(shaRe) && sha !in keep
        if (!listBroken) inkDir.listFiles()?.forEach { f ->
            val n = f.name
            when {
                n.endsWith(".json") && orphan(n.removeSuffix(".json")) && f.lastModified() < old -> {
                    val sha = n.removeSuffix(".json")
                    toTrash(f, now)
                    pdfFile(sha).takeIf { it.exists() }?.let { toTrash(it, now) }
                    dropPdf(sha)
                }
                n.contains(".json.bak-") && orphan(n.substringBefore(".json")) && f.lastModified() < old -> f.delete()
                n.endsWith(".json.tmp") && f.lastModified() < old -> f.delete()
            }
        }
        if (!listBroken) pdfDir.listFiles()?.forEach { f ->
            val sha = f.name.removeSuffix(".pdf").removeSuffix(".view")
            if (f.name.endsWith(".pdf") && orphan(sha) && f.lastModified() < old && !File(inkDir, "$sha.json").exists()) f.delete()
        }
        // Papierkorb leeren gibt Ordner-Rechte frei, die laut Bibliothek niemand mehr braucht – bei kaputter Liste nicht (sonst auch benutzte)
        if (!listBroken) trashDir.listFiles()?.forEach { if (it.lastModified() < old) { if (it.name.endsWith(".recent")) releaseTrashed(it); it.delete() } }
        // Kamera-Reste (Fotos, aus denen nie eine PDF wurde)
        File(ctx.cacheDir, "camera").listFiles()?.forEach { if (it.lastModified() < now - DAY) it.delete() }
        // Zwischendateien eines abgebrochenen Exports (PDFBox, App beendet) – teils viele MB
        ctx.cacheDir.listFiles { _, n -> n.startsWith("PDFBox") && n.endsWith(".tmp") || n.startsWith("export-") && n.endsWith(".pdf") || n.startsWith("pages-") }
            ?.forEach { if (it.lastModified() < now - DAY) it.delete() }
        // Reste abgebrochener Importe bzw. neu erzeugter Dokumente
        ctx.cacheDir.listFiles { _, n -> n.startsWith("new") && n.endsWith(".pdf") }?.forEach { if (it.lastModified() < now - DAY) it.delete() }
        pdfDir.listFiles { _, n -> n.startsWith("import") && n.endsWith(".tmp") }?.forEach { if (it.lastModified() < now - DAY) it.delete() }
        runCatching { cleanupImages(p, now) }
    }

    /**
     * Bilder (eingefügt, Ausschnitte), die in keinen Notizen mehr vorkommen – auch nicht in Sicherungen und im Papierkorb.
     * Gelöscht wird erst, wenn ein Bild eine Woche lang verwaist war: ein offener Editor kann es per „Rückgängig“ noch zurückholen.
     */
    private fun cleanupImages(p: android.content.SharedPreferences, now: Long) {
        val seen = runCatching { JSONObject(p.getString("imgOrphans", "{}")!!) }.getOrDefault(JSONObject())
        val left = HashSet<String>()
        File(ctx.filesDir, "img").listFiles()?.forEach { if (it.isFile && it.lastModified() < now - DAY) left.add(it.name) }
        // auch gespeicherte Elemente (Elements.kt) können Bilder enthalten
        val notes = (inkDir.listFiles()?.toList().orEmpty() + trashDir.listFiles()?.toList().orEmpty() +
            File(ctx.filesDir, "elements").listFiles()?.toList().orEmpty()).filter { it.name.contains(".json") }
        // die Notiz-Dateien stückweise nach den Namen durchsuchen (volle Skripte haben viele MB)
        val buf = CharArray(1 shl 16)
        val keepTail = 64
        for (f in notes) {
            if (left.isEmpty()) break
            f.bufferedReader().use { r ->
                var tail = ""
                while (left.isNotEmpty()) {
                    val n = r.read(buf)
                    if (n <= 0) break
                    val chunk = tail + String(buf, 0, n)
                    if (chunk.contains("\"f\"")) left.removeAll { chunk.contains(it) }
                    tail = chunk.takeLast(keepTail)
                }
            }
        }
        val next = JSONObject()
        for (n in left) {
            val since = seen.optLong(n, now)
            if (now - since >= 7 * DAY) File(File(ctx.filesDir, "img"), n).delete() else next.put(n, since)
        }
        p.edit().putString("imgOrphans", next.toString()).apply()
    }

    companion object {
        private val lock = Any()
        private val inkLock = Any()
        @Volatile private var recentsFailed = false
        private var cache: List<Recent>? = null
        private var cacheFor: String? = null
        private const val AUTO_EVERY = 30 * 60 * 1000L
        private const val KEEP_NEWEST = 5
        private const val MAX_BACKUP_BYTES = 40L shl 20

        /**
         * Welche Sicherungen ([list]: Zeitpunkt, Größe) weg können: die neuesten [KEEP_NEWEST] bleiben immer, dazu die
         * letzte jedes Tages (14 Tage) und jeder Woche (8 Wochen). Zusammen höchstens [MAX_BACKUP_BYTES] je Dokument –
         * darüber fallen die ältesten weg, die neuesten 3 aber nie.
         */
        internal fun backupsToDrop(list: List<Pair<Long, Long>>, now: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Set<Long> {
            val sorted = list.sortedByDescending { it.first }
            val keep = LinkedHashSet<Long>()
            sorted.take(KEEP_NEWEST).forEach { keep.add(it.first) }
            fun day(t: Long) = Math.floorDiv(t + zone.getOffset(t), DAY)
            val days = HashSet<Long>(); val weeks = HashSet<Long>()
            for ((t, _) in sorted) {
                val d = day(t); val age = day(now) - d
                if (age < 14 && days.add(d)) keep.add(t)
                else if (age < 56 && weeks.add(Math.floorDiv(d + 3, 7L))) keep.add(t)   // +3: Wochen beginnen montags
            }
            // Platz: von alt nach neu wegnehmen, bis es passt
            var bytes = sorted.filter { it.first in keep }.sumOf { it.second }
            for ((t, b) in sorted.drop(3).reversed()) {
                if (bytes <= MAX_BACKUP_BYTES) break
                if (keep.remove(t)) bytes -= b
            }
            return sorted.map { it.first }.filter { it !in keep }.toSet()
        }
        private const val DAY = 24 * 3600 * 1000L
        private val savedCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>()
    }
}

private val SAVED_RE = Regex(""""saved"\s*:\s*(\d+)""")

/** Speicher-Zeitpunkt einer Notiz-JSON, ohne sie ganz zu parsen (bei vollen Seiten mehrere MB); 0 = keiner. */
fun inkSavedIn(json: String): Long = SAVED_RE.findAll(json).lastOrNull()?.groupValues?.get(1)?.toLongOrNull() ?: 0

/** Notiz-Datei lässt sich nicht lesen: das Dokument wird nicht geöffnet, damit nichts überschrieben wird. */
class InkUnreadable(cause: Throwable, val sha: String) : Exception(L.t("Die Notizen lassen sich nicht lesen ({0}). Sie bleiben unverändert erhalten", cause.javaClass.simpleName), cause)
