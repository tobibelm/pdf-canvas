package de.belm.pdfcanvas

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.util.Base64
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.json.JSONObject
import java.io.File

/**
 * Überschreiben einer PDF über den Speicherzugriff (Original, Datei in einem Ordner) ist nicht atomar: bricht es mitten im
 * Schreiben ab (Akku, System beendet die App), bleibt dort eine halbe Datei. Darum:
 *  - die neue PDF wird geprüft und als fertige Kopie in der App abgelegt, bevor das Ziel angefasst wird,
 *  - ein Merker nennt das Ziel und dessen Stand vor dem Schreiben; erst nach dem Nachlesen verschwindet er,
 *  - findet die App beim Start noch einen Merker, schreibt sie die fertige Kopie noch einmal hin – aber nur, wenn das Ziel
 *    noch den alten Stand hat, halb geschrieben oder kaputt ist. Hat es inzwischen jemand anders gespeichert (PC), bleibt es unangetastet.
 */
object PendingWrites {

    private fun dir(ctx: Context) = File(ctx.filesDir, "pending").apply { mkdirs() }
    fun pdf(ctx: Context, sha: String) = File(dir(ctx), "$sha.pdf")
    private fun marker(ctx: Context, sha: String) = File(dir(ctx), "$sha.json")

    /** PDF lässt sich lesen und hat Seiten? */
    fun valid(f: File): Boolean = validOrNull(f) == true

    /** Wie [valid], aber null, wenn sich das gerade nicht sagen lässt (zu wenig Speicher) – dann nichts wegwerfen. */
    private fun validOrNull(f: File): Boolean? = try {
        PDDocument.load(f, MemoryUsageSetting.setupMixed(16L shl 20)).use { it.numberOfPages } > 0
    } catch (_: OutOfMemoryError) { null } catch (_: Throwable) { false }

    /** Fertig exportierte PDF prüfen – sonst nicht über das Ziel schreiben. */
    fun check(f: File) {
        if (!valid(f)) throw IllegalStateException(L.t("Erzeugte PDF ist fehlerhaft – Ziel nicht angefasst"))
    }

    /** Gerade in diesem Prozess beim Schreiben – die Wiederherstellung lässt sie in Ruhe. */
    private val active = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Vom letzten Mal steht noch ein unvollständiges Überschreiben aus. */
    fun unfinished(ctx: Context, sha: String) = marker(ctx, sha).exists()

    /**
     * Vor dem Schreiben: geprüfte PDF [checked] als fertige Kopie ablegen (erst vollständig, dann umbenennen) und den Merker
     * mit Ziel und dessen jetzigem Stand [before] setzen.
     */
    fun begin(ctx: Context, sha: String, target: Uri, checked: File, before: String?, saved: Long = 0L, pages: Int = 0) {
        val part = File(dir(ctx), "$sha.pdf.part")
        checked.copyTo(part, overwrite = true)
        // ein anderes Ziel ist noch halb geschrieben (dann „Speichern unter …“): dessen Kopie und Merker behalten, [recover] holt es nach
        val m0 = marker(ctx, sha)
        val open = runCatching { JSONObject(m0.readText()).getString("uri") }.getOrNull()
        if (open != null && open != target.toString() && pdf(ctx, sha).exists()) {
            val side = sha + "~" + Integer.toHexString(open.hashCode())
            if (pdf(ctx, sha).renameTo(pdf(ctx, side))) m0.renameTo(marker(ctx, side))
        }
        if (!part.renameTo(pdf(ctx, sha))) { pdf(ctx, sha).delete(); if (!part.renameTo(pdf(ctx, sha))) throw IllegalStateException(L.t("Kopie lässt sich nicht ablegen")) }
        // Merker erst ganz schreiben, dann umbenennen: ein abgebrochenes Schreiben darf keinen halben Merker hinterlassen
        val m = marker(ctx, sha); val mp = File(m.path + ".part")
        // [saved]/[pages]: Stand der Notizen in dieser PDF – nach einem Wiederholen beim Start gilt die Datei sonst als fremd
        val tail = read(ctx.contentResolver, target, ::tail)?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        mp.writeText(JSONObject().put("uri", target.toString()).put("before", before ?: "").put("tail", tail ?: "").put("saved", saved).put("pages", pages).toString())
        if (!mp.renameTo(m)) { m.delete(); if (!mp.renameTo(m)) throw IllegalStateException(L.t("Merker lässt sich nicht ablegen")) }
        active.add(sha)
    }

    fun done(ctx: Context, sha: String) { marker(ctx, sha).delete(); pdf(ctx, sha).delete(); active.remove(sha) }

    /** Schreiben ging schief, Merker bleibt für den nächsten Start. */
    fun failed(sha: String) { active.remove(sha) }

    /**
     * Ist der jetzige Zustand des Ziels unser eigener, abgebrochener Schreibversuch (alter Stand, ganz oder halb die neue PDF oder
     * kaputt)? Dann darf es überschrieben werden. Eine andere, gültige PDF hat jemand anders gespeichert.
     */
    fun ownLeftover(ctx: Context, sha: String, target: Uri): Boolean {
        val m = runCatching { JSONObject(marker(ctx, sha).readText()) }.getOrNull() ?: return false
        if (m.optString("uri") != target.toString()) return false
        val now = stamp(ctx.contentResolver, target) ?: return false
        val f = pdf(ctx, sha)
        if (now == m.optString("before") || f.exists() && (now == tailStamp(f) || halfWritten(ctx, target, f, m))) return true
        return !targetValid(ctx, target)
    }

    /**
     * Mitten im Schreiben abgebrochen? Dann steht im Ziel vorn die neue PDF [f] und dahinter, was von der alten noch nicht überschrieben war
     * (ihr Ende steht im Merker). Byte für Byte verglichen: so eine Mischung lässt sich oft noch öffnen und gälte sonst als fremd.
     */
    private fun halfWritten(ctx: Context, target: Uri, f: File, m: JSONObject): Boolean = runCatching {
        val size = m.optString("before").substringBefore(':').toLongOrNull() ?: 0L
        val old = Base64.decode(m.optString("tail"), Base64.DEFAULT)
        var at = 0L; var rest = false
        ctx.contentResolver.openInputStream(target)!!.buffered().use { t -> f.inputStream().buffered().use { n ->
            while (true) {
                val b = t.read(); if (b < 0) break
                if (!rest && b != n.read()) rest = true
                if (rest && old.getOrNull((at - size + old.size).toInt()) != b.toByte()) return@runCatching false
                at++
            }
        } }
        !rest || at == size
    }.getOrDefault(false)

    /** Ziel als PDF lesbar? (dazu eine Kopie in die App holen) */
    private fun targetValid(ctx: Context, target: Uri): Boolean {
        val tmp = File(ctx.cacheDir, "pending-check.pdf")
        return try {
            ctx.contentResolver.openInputStream(target)?.use { i -> tmp.outputStream().use { i.copyTo(it) } } ?: return true
            valid(tmp)
        } catch (e: Exception) { true } finally { tmp.delete() }
    }

    /** Abgebrochenes Überschreiben vom letzten Mal zu Ende bringen. Läuft in der Warteschlange der Exporte. */
    fun recover(ctx: Context) {
        val cr = ctx.contentResolver
        for (m in dir(ctx).listFiles { f -> f.name.endsWith(".json") }.orEmpty()) {
            // „<sha>~…“: beiseitegelegtes früheres Ziel (siehe [begin])
            val key = m.name.removeSuffix(".json")
            val sha = key.substringBefore('~')
            if (sha in active) continue
            val f = pdf(ctx, key)
            runCatching {
                // die fertige Kopie ist evtl. die einzige heile PDF: nur wegwerfen, wenn sie sicher kaputt ist
                val ok = if (f.exists()) validOrNull(f) else false
                if (ok == null) return@runCatching
                if (!ok) { done(ctx, key); return@runCatching }
                val mj = JSONObject(m.readText())
                val uri = Uri.parse(mj.getString("uri"))
                val want = tailStamp(f)
                val now = stamp(cr, uri)
                when {
                    // schon vollständig angekommen (Abbruch erst danach): nur aufräumen
                    now == want -> {}
                    // alter Stand oder halb geschrieben: zu Ende schreiben
                    ownLeftover(ctx, key, uri) -> {
                        write(cr, uri, f)
                        if (stamp(cr, uri).let { it != null && it != want }) write(cr, uri, f, truncateOnOpen = true)
                        // erst wenn das Ziel wirklich den neuen Stand hat, gilt es als gespeichert –
                        // sonst bleiben Merker und fertige Kopie für den nächsten Versuch liegen
                        if (stamp(cr, uri).let { it != null && it != want }) throw IllegalStateException(L.t("PDF kam nicht vollständig an"))
                        android.util.Log.i("PdfCanvas", "Abgebrochenes Speichern wiederholt: $sha")
                    }
                    // Ziel gerade nicht lesbar (Anbieter offline, Karte nicht eingelegt): die fertige Kopie behalten und beim nächsten Start
                    // noch einmal versuchen – sie kann die einzige vollständige sein. Nach 30 Tagen aufgeben.
                    now == null -> {
                        if (System.currentTimeMillis() - m.lastModified() > 30L * 24 * 3600 * 1000) done(ctx, key)
                        return@runCatching
                    }
                    // inzwischen woanders gespeichert: nicht anfassen; das nächste Speichern fragt dann wie gewohnt
                    else -> { done(ctx, key); return@runCatching }
                }
                if (key != sha) { done(ctx, key); return@runCatching }   // nicht mehr das Speicherziel: nur die Datei war zu reparieren
                val store = Store(ctx)
                val e = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit()
                // die Datei ist jetzt unsere eigene Fassung (wie nach einem normalen Speichern)
                if (mj.optLong("saved") > 0) {
                    val own = store.shaOf(f)
                    e.putString("exSha_$sha", own).putString("ownSha_$sha", own).putLong("exSaved_$sha", mj.optLong("saved"))
                    if (mj.optInt("pages") > 0) e.putInt("exPages_$sha", mj.optInt("pages"))
                    if (store.inkSavedAt(sha) <= mj.optLong("saved")) e.putBoolean("pdfDirty_$sha", false)
                }
                // nur für das jetzige Speicherziel (inzwischen anderes Ziel gewählt: dessen Stand nicht verfälschen)
                if (store.recent(sha)?.exportUri == uri.toString()) e.putString("exTail_$sha", want)
                e.commit()
                done(ctx, key)
            }.onFailure {
                // Ziel weg oder kein Zugriff mehr: die Notizen sind in der App, die PDF entsteht beim nächsten Speichern neu
                if (it is TargetLost) done(ctx, key)
            }
        }
        // Reste ohne Merker
        for (f in dir(ctx).listFiles { f -> f.name.endsWith(".pdf") || f.name.endsWith(".part") }.orEmpty())
            if (!marker(ctx, f.name.substringBefore('.')).exists()) f.delete()
    }

    /**
     * Ins Ziel schreiben: über die bestehende Datei, dann auf die neue Länge kürzen (das Kürzen beim Öffnen mit „w“ ist
     * seit Android 10 nicht verlässlich). Anbieter ohne „rw“ (Datenströme) bzw. [truncateOnOpen]: „wt“.
     */
    fun write(cr: ContentResolver, saf: Uri, tmp: File, truncateOnOpen: Boolean = false) {
        val done = !truncateOnOpen && runCatching {
            cr.openFileDescriptor(saf, "rw")!!.use { pfd ->
                java.io.FileOutputStream(pfd.fileDescriptor).use { os ->
                    tmp.inputStream().use { it.copyTo(os) }
                    os.flush()
                    os.channel.truncate(tmp.length())
                    runCatching { os.fd.sync() }
                }
            }
        }.isSuccess
        if (done) return
        try {
            cr.openOutputStream(saf, "wt").use { os ->
                requireNotNull(os) { L.t("Zieldatei lässt sich nicht schreiben") }
                tmp.inputStream().use { it.copyTo(os) }
            }
        } catch (x: Exception) { throw if (x.missing() || x is SecurityException) TargetLost() else x }
    }

    /** Stempel der Zieldatei (null: Anbieter liefert keine echte Datei – dann lässt sich nicht nachlesen). */
    fun stamp(cr: ContentResolver, u: Uri): String? = read(cr, u, ::tailStamp)

    private fun <T> read(cr: ContentResolver, u: Uri, get: (java.nio.channels.FileChannel, Long) -> T): T? = runCatching {
        cr.openFileDescriptor(u, "r")?.use { pfd ->
            val size = pfd.statSize
            if (size < 0) null else java.io.FileInputStream(pfd.fileDescriptor).use { get(it.channel, size) }
        }
    }.getOrNull()

    /** Die letzten 64 KB. */
    private fun tail(ch: java.nio.channels.FileChannel, size: Long): ByteArray {
        val buf = java.nio.ByteBuffer.allocate(minOf(size, 65536L).toInt())
        ch.position(size - buf.capacity())
        while (buf.hasRemaining() && ch.read(buf) >= 0) Unit
        return buf.array().copyOf(buf.position())
    }

    /** Größe + Prüfsumme der letzten 64 KB: ändert sich bei jedem Speichern der PDF (auch angehängte Änderungen), ist billig zu lesen. */
    private fun tailStamp(ch: java.nio.channels.FileChannel, size: Long) = "$size:${java.util.zip.CRC32().apply { update(tail(ch, size)) }.value}"

    fun tailStamp(f: File): String = java.io.FileInputStream(f).use { tailStamp(it.channel, f.length()) }
}
