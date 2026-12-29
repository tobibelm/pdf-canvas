package de.belm.pdfcanvas

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Xml
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Nextcloud über WebDAV (docs/07-SYNC-NEXTCLOUD.md, Stufe 1):
 *  - Ordner durchsuchen und Skripte öffnen (Download)
 *  - PDF mit Notizen zurückschreiben: Original überschreiben oder Kopie „… annotiert.pdf“ daneben (fragt einmal pro Skript)
 *  - Notizen als JSON in /.pdfcanvas/<sha>.json (ein Ordner oben im Konto), damit ein anderes Gerät weiterschreiben kann
 *  - überschriebene Originale: saubere Fassung einmalig in /.pdfcanvas/src/<sha>.pdf
 *  - ältere Verknüpfungen hatten den Ordner neben der Datei (<Ordner>/.pdfcanvas) – sie ziehen beim nächsten Abgleich um
 *  - zwei Fassungen kollidieren (anderes Gerät oder am PC geändert) → [Clash], die App fragt, welche bleibt
 * Zugang: Server-URL + Benutzer + App-Passwort (Nextcloud → Einstellungen → Sicherheit → „App-Passwort“).
 */
object Nextcloud {
    /** Ein Abgleich/Upload nach dem anderen: beide lesen und schreiben dieselbe Verknüpfung (ETags). */
    val ioLock = Any()

    /** [raw]: die Adresse ist selbst die WebDAV-Wurzel (beliebiger Server) – sonst Nextcloud mit /remote.php/dav/files/<Benutzer>. */
    /** Ein Ordner für alles, was die App selbst ablegt – oben im Konto, statt in jedem Ordner einer. */
    const val CENTRAL = "/.pdfcanvas"

    class Config(val url: String, val user: String, val pass: String, val folder: String, val raw: Boolean = false,
                 /** Konto: "" = das erste (alte Schlüssel), sonst eigene Kennung. */ val acc: String = "") {
        fun copy(url: String = this.url, user: String = this.user, pass: String = this.pass, folder: String = this.folder,
                 raw: Boolean = this.raw, acc: String = this.acc) = Config(url, user, pass, folder, raw, acc)
        val davRoot get() = if (raw) url.trimEnd('/') else url.trimEnd('/') + "/remote.php/dav/files/" + enc(user)
    }

    class Entry(val path: String, val name: String, val dir: Boolean, val etag: String?, val size: Long, val modified: String?)

    // ---- zuletzt geladene Ordnerlisten: ohne Netz wird der letzte Stand gezeigt ----

    private fun listFile(ctx: Context, acc: String, folder: String) =
        File(File(ctx.filesDir, "nclist").apply { mkdirs() }, "${sha256(acc + "|" + normFolder(folder)).take(32)}.json")

    private fun sha256(s: String) = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    fun saveListing(ctx: Context, acc: String, folder: String, entries: List<Entry>) {
        runCatching {
            val a = org.json.JSONArray()
            for (e in entries) a.put(org.json.JSONObject().put("p", e.path).put("n", e.name).put("d", e.dir)
                .put("e", e.etag ?: "").put("s", e.size).put("m", e.modified ?: ""))
            listFile(ctx, acc, folder).writeText(a.toString())
        }
    }

    fun cachedListing(ctx: Context, acc: String, folder: String): List<Entry>? = runCatching {
        val f = listFile(ctx, acc, folder)
        if (!f.exists()) return null
        val a = org.json.JSONArray(f.readText())
        (0 until a.length()).map { i -> a.getJSONObject(i).let { o ->
            Entry(o.getString("p"), o.getString("n"), o.getBoolean("d"), o.optString("e").ifEmpty { null }, o.optLong("s"), o.optString("m").ifEmpty { null })
        } }
    }.getOrNull()

    /** Fehler, der nur „kein Netz / Server nicht erreichbar“ bedeutet. */
    fun isOffline(e: Throwable): Boolean = generateSequence(e) { it.cause }.any {
        it is java.net.UnknownHostException || it is java.net.ConnectException || it is java.net.SocketTimeoutException ||
            it is java.net.NoRouteToHostException || it is java.io.InterruptedIOException
    }

    class Conflict : Exception(L.t("Die Datei wurde inzwischen woanders geändert"))
    /** Der Server nimmt uns nicht an: nicht von selbst weiter probieren – nach vielen Fehlversuchen sperrt er das Gerät aus. */
    class Refused(m: String) : IllegalStateException(m)

    /** Was mit der PDF passiert: Original überschreiben oder Kopie daneben. */
    enum class Mode { ORIGINAL, COPY }

    /**
     * Verknüpfung eines Skripts mit seiner Datei in der Nextcloud.
     * [pdfEtag]/[inkEtag]: Stand, den dieses Gerät zuletzt kannte · [syncedAt]: „saved“ der zuletzt abgeglichenen Notizen ·
     * [origEtag]: Stand des Originals beim Herunterladen.
     */
    class Link(val path: String, var mode: Mode? = null, var pdfEtag: String? = null, var inkEtag: String? = null, var syncedAt: Long = 0,
               var origEtag: String? = null, /** Konto, auf dem die Datei liegt ("" = erstes). */ val acc: String = "",
               /** Notizen im zentralen /.pdfcanvas (sonst noch im alten Ordner neben der Datei). */ var central: Boolean = true) {
        val dir get() = path.substringBeforeLast('/', "")
        val base get() = path.substringAfterLast('/').removeSuffix(".pdf").removeSuffix(".PDF")
        val annoPath get() = "$dir/$base annotiert.pdf"
        /** Wohin die PDF mit Notizen geschrieben wird (null = noch nicht gefragt). */
        val target get() = when (mode) { Mode.ORIGINAL -> path; Mode.COPY -> annoPath; null -> null }
        /** Ordner für Notizen, Originale und Bilder. */
        val meta get() = if (central) CENTRAL else oldMeta
        /** Früherer Ort: neben der Datei. */
        val oldMeta get() = "$dir/.pdfcanvas"
        fun inkPath(sha: String) = "$meta/$sha.json"
        fun srcPath(sha: String) = "$meta/src/$sha.pdf"
        fun imgPath(n: String) = "$meta/img/$n"
    }

    /**
     * Zwei Fassungen: in der Nextcloud liegt ein Stand, den dieses Gerät nicht kennt.
     * [remoteSaved]: Zeitpunkt der Notizen dort (0 = unbekannt, z. B. PDF am PC geändert).
     * [foreign]: Stand der PDF dort, wenn sich aus ihr nichts übernehmen lässt – ersetzt wäre sie weg. Das geht erst, wenn genau dieser Stand
     * mit [pdfKnown] freigegeben ist.
     */
    class Clash(val remoteSaved: Long, val pdfOnly: Boolean, val foreign: String? = null) : Exception(L.t("Zwei Fassungen"))

    /** Dieser Stand der PDF auf dem Server ist bekannt (übernommen, oder er darf ersetzt werden): das nächste Speichern fragt seinetwegen nicht. */
    fun pdfKnown(ctx: Context, sha: String, etag: String?) { link(ctx, sha)?.let { it.pdfEtag = etag; setLink(ctx, sha, it) } }

    /** Unter den Notizen liegt auf dem Server etwas anderes (abgebrochenes Hochladen, Fehlerseite). */
    class Unreadable(val text: String, val etag: String?) : java.io.IOException(L.t("Notizen vom Server unlesbar"))

    /** Notizen aus der Nextcloud mit ihrem Stand. */
    class Remote(val json: String, val etag: String?) {
        val saved get() = inkSavedIn(json)
    }

    // ---------------------------------------------------------------- Zugangsdaten

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("nextcloud", Context.MODE_PRIVATE)

    /** Zuletzt entschlüsselter Zugang – der Schlüsselspeicher ist zu langsam, um ihn nach jedem Strich zu fragen. */
    private val known = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Config>>()

    /** Schlüssel eines Kontos: das erste behält die alten Namen (bestehende Anmeldung bleibt gültig). */
    private fun k(acc: String, name: String) = if (acc.isEmpty()) name else "acc.$acc.$name"

    class Account(val id: String, val name: String)

    private fun extraIds(ctx: Context): List<String> =
        runCatching { JSONArray(prefs(ctx).getString("accounts", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())

    /** Alle eingerichteten Konten (auch mit verlorener Anmeldung), das erste zuerst. */
    fun accounts(ctx: Context): List<Account> {
        val p = prefs(ctx)
        return (listOf("") + extraIds(ctx)).filter { p.getString(k(it, "url"), null) != null }.map { Account(it, accountName(ctx, it)) }
    }

    /** Anzeigename eines Kontos: selbst vergeben, sonst der Server. */
    fun accountName(ctx: Context, acc: String): String {
        val p = prefs(ctx)
        p.getString(k(acc, "name"), null)?.takeIf { it.isNotBlank() }?.let { return it }
        val url = p.getString(k(acc, "url"), null) ?: return "WebDAV"
        return runCatching { android.net.Uri.parse(url).host }.getOrNull()?.removePrefix("www.")?.takeIf { it.isNotEmpty() } ?: "WebDAV"
    }

    fun setAccountName(ctx: Context, acc: String, name: String) = prefs(ctx).edit().putString(k(acc, "name"), name.trim()).apply()

    /** Kennung für ein neues Konto ("" solange das erste frei ist). */
    fun newAccountId(ctx: Context): String =
        if (prefs(ctx).getString("url", null) == null && linkedShas(ctx).none { link(ctx, it)?.acc == "" }) ""
        else java.lang.Long.toString(System.currentTimeMillis(), 36)

    fun config(ctx: Context, acc: String = ""): Config? {
        val p = prefs(ctx)
        val url = p.getString(k(acc, "url"), null) ?: return null
        val enc = p.getString(k(acc, "pass"), "")!!
        val user = p.getString(k(acc, "user"), "")!!; val folder = p.getString(k(acc, "folder"), "/")!!; val raw = p.getBoolean(k(acc, "raw"), false)
        val sig = listOf(url, user, enc, folder, raw.toString()).joinToString("|")
        known[acc]?.takeIf { it.first == sig }?.let { return it.second }
        val pass = runCatching { NcSecrets.decrypt(enc) }.getOrNull() ?: return null
        return Config(url, user, pass, folder, raw, acc).also { known[acc] = sig to it }
    }

    /** Zugang des Kontos, auf dem dieses Dokument liegt (null: nicht verknüpft oder abgemeldet). */
    fun configFor(ctx: Context, sha: String): Config? = link(ctx, sha)?.let { config(ctx, it.acc) }

    /** Irgendein Konto angemeldet? */
    fun anyConfig(ctx: Context): Boolean = accounts(ctx).any { config(ctx, it.id) != null }

    fun save(ctx: Context, c: Config) {
        val e = prefs(ctx).edit().putString(k(c.acc, "url"), c.url.trim().trimEnd('/')).putString(k(c.acc, "user"), c.user.trim())
            .putString(k(c.acc, "pass"), NcSecrets.encrypt(c.pass)).putString(k(c.acc, "folder"), normFolder(c.folder)).putBoolean(k(c.acc, "raw"), c.raw)
        val ids = extraIds(ctx)
        if (c.acc.isNotEmpty() && c.acc !in ids) e.putString("accounts", JSONArray(ids + c.acc).toString())
        // früher abgemeldetes Konto mit demselben Server und Benutzer: dessen Dokumente sind wieder verknüpft
        val me = c.url.trim().trimEnd('/') + "|" + c.user.trim()
        val p = prefs(ctx)
        for ((key, v) in p.all) if (key.startsWith("orphan_") && v == me) {
            val old = key.removePrefix("orphan_")
            if (old != c.acc) for (sha in linkedShas(ctx)) p.getString("link_$sha", null)?.let { j ->
                runCatching { JSONObject(j) }.getOrNull()?.takeIf { it.optString("acc") == old }?.let { o -> e.putString("link_$sha", o.put("acc", c.acc).toString()) }
            }
            e.remove(key)
        }
        e.apply()
    }

    /** Startordner ohne Entschlüsseln (für Pfadleiste/Zurück auf dem Haupt-Thread). */
    fun folder(ctx: Context, acc: String = ""): String = normFolder(prefs(ctx).getString(k(acc, "folder"), "/") ?: "/")

    /** Gespeicherter Server/Benutzer ohne Passwort – zum Vorausfüllen, wenn die Anmeldung verloren ging. */
    fun lastLogin(ctx: Context, acc: String = ""): Config? {
        val p = prefs(ctx)
        val url = p.getString(k(acc, "url"), null) ?: return null
        return Config(url, p.getString(k(acc, "user"), "") ?: "", "", p.getString(k(acc, "folder"), "/") ?: "/", p.getBoolean(k(acc, "raw"), false), acc)
    }

    /** Zugang gespeichert, aber nicht mehr lesbar (Schlüssel im Keystore weg, z. B. nach Sperrbildschirm-Änderung). */
    fun loginLost(ctx: Context, acc: String = ""): Boolean = prefs(ctx).getString(k(acc, "url"), null) != null && config(ctx, acc) == null

    /**
     * Abmelden: nur die Zugangsdaten – Verknüpfungen (link_/src_/img_) bleiben für die nächste Anmeldung.
     * Ein weiteres Konto verschwindet dabei aus der Liste (seine Dokumente bleiben in der App).
     */
    fun forget(ctx: Context, acc: String = "") {
        // Server/Benutzer merken: meldet man sich dort wieder an (neue Kennung), gehören die Verknüpfungen wieder dazu (siehe save)
        val p0 = prefs(ctx)
        p0.getString(k(acc, "url"), null)?.let { u -> p0.edit().putString("orphan_$acc", u + "|" + (p0.getString(k(acc, "user"), "") ?: "")).apply() }
        val e = prefs(ctx).edit().remove(k(acc, "url")).remove(k(acc, "user")).remove(k(acc, "pass")).remove(k(acc, "folder"))
        if (acc.isNotEmpty()) e.remove(k(acc, "raw")).putString("accounts", JSONArray(extraIds(ctx) - acc).toString())
        e.apply()
    }

    /** Alles, was zu einem Dokument gehört, entfernen (Dokument aus der Bibliothek entfernt). */
    fun dropLink(ctx: Context, sha: String) = prefs(ctx).edit().remove("link_$sha").remove("src_$sha").remove("up_$sha").apply()

    /** Verknüpfung als Text (für den Papierkorb) und zurück. */
    fun linkJson(ctx: Context, sha: String): String? = prefs(ctx).getString("link_$sha", null)
    fun putLinkJson(ctx: Context, sha: String, j: String) = prefs(ctx).edit().putString("link_$sha", j).apply()

    /** Eintrag in der Liste zuletzt geöffneter Dokumente für eine Server-Datei. */
    fun recentUri(acc: String, path: String) = if (acc.isEmpty()) "nextcloud:$path" else "nextcloud:$acc:$path"

    fun normFolder(f: String) = "/" + f.trim().trim('/').let { if (it.isEmpty()) "" else it }

    // ---------------------------------------------------------------- Verknüpfungen pro Dokument

    fun link(ctx: Context, sha: String): Link? {
        val j = prefs(ctx).getString("link_$sha", null) ?: return null
        return runCatching {
            JSONObject(j).let {
                // ältere Fassung: nur „annoEtag“ = Kopie-Modus
                val old = it.optString("annoEtag").ifEmpty { null }
                val mode = it.optString("mode").ifEmpty { null }?.let(Mode::valueOf) ?: if (old != null) Mode.COPY else null
                Link(it.getString("path"), mode, it.optString("pdfEtag").ifEmpty { old },
                    it.optString("inkEtag").ifEmpty { null }, it.optLong("syncedAt", 0), it.optString("origEtag").ifEmpty { null }, it.optString("acc"),
                    // gespeicherte Verknüpfung ohne Angabe: stammt von vor dem zentralen Ordner – außer die Datei liegt
                    // ganz oben, dann war der alte Ordner schon derselbe
                    it.optBoolean("central", it.getString("path").substringBeforeLast('/', "").isEmpty()))
            }
        }.getOrNull()
    }

    /** Welches Dokument der App gehört zu dieser Nextcloud-Datei (Original oder gespeicherte Kopie)? */
    fun shaFor(ctx: Context, path: String, acc: String = ""): String? = prefs(ctx).all.keys.asSequence()
        .filter { it.startsWith("link_") }.map { it.removePrefix("link_") }
        .firstOrNull { sha -> link(ctx, sha)?.let { it.acc == acc && (it.path == path || it.target == path) } == true }

    /** Wie [Store.shared], für die Datei auf dem Server ([l]: Verknüpfung von [sha]). */
    fun shared(ctx: Context, sha: String, l: Link) =
        Store(ctx).recents().any { o -> o.sha != sha && link(ctx, o.sha)?.let { it.acc == l.acc && (it.path == l.path || it.target == l.path) } == true }

    /** Nextcloud-Pfad (Original und Speicherziel) → Dokument, alle auf einmal (für Ordnerlisten). */
    fun shaMap(ctx: Context, acc: String = ""): Map<String, String> {
        val out = HashMap<String, String>()
        for (sha in linkedShas(ctx)) link(ctx, sha)?.takeIf { it.acc == acc }?.let { l -> out.putIfAbsent(l.path, sha); l.target?.let { out.putIfAbsent(it, sha) } }
        return out
    }

    /** Alle Dokumente mit Nextcloud-Verknüpfung. */
    fun linkedShas(ctx: Context): Set<String> =
        prefs(ctx).all.keys.filter { it.startsWith("link_") }.map { it.removePrefix("link_") }.toSet()

    fun setLink(ctx: Context, sha: String, l: Link) {
        prefs(ctx).edit().putString("link_$sha", JSONObject().put("path", l.path).put("mode", l.mode?.name ?: "")
            .put("pdfEtag", l.pdfEtag ?: "").put("inkEtag", l.inkEtag ?: "").put("syncedAt", l.syncedAt).put("origEtag", l.origEtag ?: "").put("acc", l.acc).put("central", l.central).toString()).apply()
    }

    // ---------------------------------------------------------------- WebDAV

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS).build()
    }
    /** Für den Abgleich beim Öffnen: ohne Netz oder mit wackligem WLAN nach wenigen Sekunden aufgeben statt das Öffnen aufzuhalten. */
    private val quick by lazy {
        http.newBuilder().connectTimeout(2500, TimeUnit.MILLISECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).build()
    }

    /** Notizen holen: schnell aufgeben ohne Netz, aber ein langsamer Download mehrerer MB läuft weiter, solange Daten kommen. */
    private val pull by lazy { http.newBuilder().connectTimeout(2500, TimeUnit.MILLISECONDS).readTimeout(10, TimeUnit.SECONDS).build() }

    fun enc(seg: String) = URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
    private fun encPath(path: String) = path.split('/').joinToString("/") { if (it.isEmpty()) it else enc(it) }
    private fun url(c: Config, path: String) = c.davRoot + encPath(if (path.startsWith("/")) path else "/$path")
    private fun req(c: Config, path: String) = Request.Builder().url(url(c, path)).header("Authorization", Credentials.basic(c.user, c.pass, Charsets.UTF_8))

    private val propfindBody = """<?xml version="1.0"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:getetag/><d:getlastmodified/><d:getcontentlength/><d:resourcetype/></d:prop></d:propfind>"""

    /** Antworten, an denen ein neuer Versuch nichts ändert, mit dem Grund melden statt mit einer Nummer. */
    private fun refused(code: Int) {
        if (code == 401) throw Refused(L.t("Anmeldung abgelehnt – Benutzer oder Passwort falsch"))
        if (code == 429) throw Refused(L.t("Zu viele Anfragen – der Server sperrt gerade. In ein paar Minuten noch einmal"))
        if (code == 507) throw IllegalStateException(L.t("Auf dem Server ist kein Platz mehr"))
    }

    /** Inhalt eines Ordners (ohne den Ordner selbst), Ordner zuerst, dann alphabetisch. */
    fun list(c: Config, folder: String): List<Entry> {
        val r = req(c, folder.trimEnd('/') + "/").header("Depth", "1")
            .method("PROPFIND", propfindBody.toRequestBody("application/xml; charset=utf-8".toMediaType())).build()
        http.newCall(r).execute().use { resp ->
            refused(resp.code)
            if (resp.code == 404) throw IllegalStateException(L.t("Ordner nicht gefunden: {0}", folder))
            if (resp.code != 207) throw IllegalStateException(L.t("Server antwortet mit {0}", resp.code))
            val all = parse(resp.body!!.string(), c)
            val self = normFolder(folder)
            return all.filter { normFolder(it.path) != self }.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
        }
    }

    /** Vorschaubild vom Server (Nextcloud-Vorschau-Dienst), null wenn der Server für PDFs keins erzeugt. */
    fun preview(c: Config, path: String, w: Int, h: Int): ByteArray? {
        if (c.raw) return null
        val u = c.url.trimEnd('/') + "/index.php/core/preview.png?file=" + URLEncoder.encode(path, "UTF-8") + "&x=$w&y=$h&a=1"
        val r = Request.Builder().url(u).header("Authorization", Credentials.basic(c.user, c.pass, Charsets.UTF_8)).build()
        http.newCall(r).execute().use { resp ->
            if (!resp.isSuccessful || resp.header("Content-Type")?.startsWith("image") != true) return null
            return resp.body?.bytes()
        }
    }

    /** „getlastmodified“ (HTTP-Datum) in Millisekunden, 0 wenn unlesbar. */
    fun modifiedMillis(e: Entry): Long = runCatching {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US).parse(e.modified!!)!!.time
    }.getOrDefault(0)

    private fun parse(xml: String, c: Config): List<Entry> {
        val out = ArrayList<Entry>()
        val p = Xml.newPullParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true); setInput(xml.reader()) }
        var href = ""; var etag: String? = null; var size = 0L; var mod: String? = null; var dir = false
        var tag = ""
        val prefix = java.net.URI(c.davRoot).rawPath
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    tag = p.name
                    if (tag == "response") { href = ""; etag = null; size = 0; mod = null; dir = false }
                    if (tag == "collection") dir = true
                }
                XmlPullParser.TEXT -> when (tag) {
                    "href" -> href += p.text
                    "getetag" -> etag = p.text.trim().removePrefix("W/").trim('"').removeSuffix("-gzip")
                    "getcontentlength" -> size = p.text.trim().toLongOrNull() ?: 0
                    "getlastmodified" -> mod = p.text.trim()
                }
                XmlPullParser.END_TAG -> {
                    if (p.name == "response") {
                        // href darf auch eine volle Adresse sein (https://host/dav/…): nur den Pfad nehmen
                        val rawHref = href.trim().let { h -> if (h.startsWith("http")) runCatching { java.net.URI(h).rawPath }.getOrNull() ?: h else h }
                        var path = URLDecoder.decode(rawHref.replace("+", "%2B"), "UTF-8")
                        val pre = URLDecoder.decode(prefix, "UTF-8")
                        if (path.startsWith(pre)) path = path.substring(pre.length)
                        path = "/" + path.trim('/')
                        val name = path.substringAfterLast('/')
                        out.add(Entry(path, name, dir, etag, size, mod))
                    }
                    tag = ""
                }
            }
        }
        return out
    }

    fun test(c: Config): String {
        val l = list(c, c.folder)
        return L.t("{0} Ordner, {1} PDFs in {2}", l.count { it.dir }, l.count { !it.dir && it.name.endsWith(".pdf", true) }, c.folder)
    }

    /** Zugang prüfen und dabei herausfinden, ob es eine Nextcloud ist oder die Adresse direkt auf WebDAV zeigt. */
    fun probe(c: Config): Pair<Config, String> {
        val nc = c.copy(raw = false)
        val first = runCatching { nc to test(nc) }
        if (first.isSuccess) return first.getOrThrow()
        val direct = c.copy(raw = true)
        val second = runCatching { direct to test(direct) }
        if (second.isSuccess) return second.getOrThrow()
        val e1 = first.exceptionOrNull()!!; val e2 = second.exceptionOrNull()!!
        val denied = L.t("Anmeldung abgelehnt – Benutzer oder Passwort falsch")  // gleicher (übersetzter) Text wie beim Werfen
        throw if (e2.message == denied && e1.message != denied) e2 else e1
    }

    /** Lädt herunter; liefert ETag (oder null). null-Rückgabe von [into] bei 404. */
    fun download(c: Config, path: String, into: File, client: OkHttpClient = http): String? {
        client.newCall(req(c, path).get().build()).execute().use { resp ->
            if (resp.code == 404) { into.delete(); return null }
            refused(resp.code)
            if (!resp.isSuccessful) throw IllegalStateException(L.t("Download fehlgeschlagen ({0})", resp.code))
            // erst in .part, dann umbenennen: ein abgebrochener Download hinterlässt nie eine halbe Datei
            val part = File(into.parentFile, into.name + ".part")
            try {
                part.outputStream().use { o -> resp.body!!.byteStream().copyTo(o) }
                if (!part.renameTo(into)) { into.delete(); if (!part.renameTo(into)) throw IllegalStateException(L.t("Datei lässt sich nicht speichern")) }
            } catch (e: Throwable) {
                part.delete(); throw e
            }
            return etagOf(resp)
        }
    }

    /** Stand der Datei, wie ihn auch die Ordnerliste nennt (ohne „schwach“-Kennung und Kompressions-Anhang). */
    private fun etagOf(resp: okhttp3.Response) =
        (resp.header("OC-ETag") ?: resp.header("ETag"))?.trim()?.removePrefix("W/")?.trim('"')?.removeSuffix("-gzip")

    /** Datei/Ordner umbenennen oder verschieben (WebDAV MOVE). Ziel darf nicht existieren. */
    fun move(c: Config, from: String, to: String) {
        val r = req(c, from).method("MOVE", null).header("Destination", url(c, to)).header("Overwrite", "F").build()
        http.newCall(r).execute().use { resp ->
            refused(resp.code)
            when {
                resp.code == 404 -> throw IllegalStateException(L.t("Datei nicht gefunden"))
                resp.code == 412 -> throw IllegalStateException(L.t("Den Namen gibt es schon"))
                resp.code == 409 -> throw IllegalStateException(L.t("Zielordner fehlt"))
                resp.code == 423 -> throw IllegalStateException(L.t("Datei ist gesperrt"))
                !resp.isSuccessful -> throw IllegalStateException(L.t("Umbenennen fehlgeschlagen ({0})", resp.code))
            }
        }
    }

    /** Datei/Ordner löschen (landet in der Nextcloud im Papierkorb). */
    fun delete(c: Config, path: String) {
        http.newCall(req(c, path).delete().build()).execute().use { resp ->
            refused(resp.code)
            when {
                resp.code == 404 -> return // schon weg
                resp.code == 423 -> throw IllegalStateException(L.t("Datei ist gesperrt"))
                !resp.isSuccessful -> throw IllegalStateException(L.t("Löschen fehlgeschlagen ({0})", resp.code))
            }
        }
    }

    /** Nur löschen, wenn die Datei noch diesen Stand hat (412 = inzwischen geändert: liegen lassen). */
    private fun deleteIf(c: Config, path: String, etag: String) {
        http.newCall(req(c, path).delete().header("If-Match", "\"$etag\"").build()).execute().close()
    }

    /** Original in der Nextcloud gelöscht: Verknüpfungen darauf lösen (Dokument und Notizen bleiben in der App). */
    fun deleted(ctx: Context, path: String, acc: String): Unit = synchronized(ioLock) {
        // (auch alles in einem gelöschten Ordner)
        for (sha in linkedShas(ctx)) if (link(ctx, sha)?.let { (it.path == path || it.path.startsWith("$path/")) && it.acc == acc } == true) dropLink(ctx, sha)
        Store(ctx).run { moved(recentUri(acc, path), null); movedFolder(recentUri(acc, path), null) }
    }

    /** Datei oder Ordner in der Nextcloud umbenennen/verschieben und die Verknüpfungen darauf mitnehmen. */
    fun moveLinked(ctx: Context, c: Config, from: String, to: String): Unit = synchronized(ioLock) {
        // (Sperre: ein gleichzeitiger Upload merkte sich sonst danach wieder den alten Ort)
        move(c, from, to)
        for (sha in linkedShas(ctx)) {
            val l = link(ctx, sha)?.takeIf { it.acc == c.acc } ?: continue
            when {
                l.path == from -> {
                    val n = moved(l, to, sameDir = false)
                    // alte Notizen lagen neben der Datei (<alter Ordner>/.pdfcanvas): in den zentralen Ordner mitnehmen,
                    // sonst wären sie am neuen Ort nicht mehr auffindbar
                    if (!l.central && n.central) runCatching { moveMetaToCentral(c, l.oldMeta, sha) }
                    // die „annotiert“-Kopie mitnehmen; ihren Stand nur behalten, wenn sie noch unsere war (ETag nach MOVE neu lesen)
                    if (l.mode == Mode.COPY && n.annoPath != l.annoPath) {
                        val pre = runCatching { stat(c, l.annoPath) }.getOrNull()
                        n.pdfEtag = if (pre != null && runCatching { move(c, l.annoPath, n.annoPath) }.isSuccess && pre == l.pdfEtag)
                            runCatching { stat(c, n.annoPath) }.getOrNull() else null
                    }
                    if (n.central != l.central) prefs(ctx).edit().remove("src_$sha").apply()
                    setLink(ctx, sha, n)
                }
                // ganzer Ordner: Kopie und alter Notizordner liegen darin und wandern mit
                l.path.startsWith("$from/") -> setLink(ctx, sha, moved(l, to + l.path.removePrefix(from), sameDir = true))
                // die Kopie selbst umbenannt: beim nächsten Speichern neu fragen, wohin
                l.mode == Mode.COPY && l.annoPath == from -> { l.mode = null; l.pdfEtag = null; setLink(ctx, sha, l) }
            }
        }
    }

    /**
     * Verknüpfung nach dem Verschieben auf [to]. Lagen die Notizen noch im alten Ordner neben der Datei und wandert der
     * nicht mit ([sameDir] false, anderer Ordner): ab jetzt zentral, Stand dort unbekannt (Abgleich klärt es wie gewohnt).
     */
    internal fun moved(l: Link, to: String, sameDir: Boolean) = Link(to, l.mode, l.pdfEtag, l.inkEtag, l.syncedAt, l.origEtag, l.acc, l.central).also {
        if (!l.central && !sameDir && it.oldMeta != l.oldMeta) { it.central = true; it.inkEtag = null }
    }

    /** Notizen (samt Original und Bildern) aus einer alten Ablage `<Ordner>/.pdfcanvas` an den zentralen Ort mitnehmen. */
    private fun moveMetaToCentral(c: Config, oldMeta: String, sha: String) {
        if (oldMeta == CENTRAL) return
        mkcol(c, CENTRAL)
        if (stat(c, "$oldMeta/$sha.json") != null && stat(c, "$CENTRAL/$sha.json") == null) move(c, "$oldMeta/$sha.json", "$CENTRAL/$sha.json")
        if (stat(c, "$oldMeta/src/$sha.pdf") != null) {
            mkcol(c, "$CENTRAL/src")
            if (stat(c, "$CENTRAL/src/$sha.pdf") == null) move(c, "$oldMeta/src/$sha.pdf", "$CENTRAL/src/$sha.pdf")
        }
        val imgs = runCatching { list(c, "$oldMeta/img").map { it.name } }.getOrDefault(emptyList())
        if (imgs.isNotEmpty()) {
            mkcol(c, "$CENTRAL/img")
            for (n in imgs) runCatching { if (stat(c, "$CENTRAL/img/$n") == null) move(c, "$oldMeta/img/$n", "$CENTRAL/img/$n") }
        }
    }

    /**
     * Hochladen. Mit [ifMatch]: nur wenn die Datei noch diesen Stand hat (sonst [Conflict]).
     * Liefert den neuen ETag.
     */
    fun upload(c: Config, path: String, file: File, ifMatch: String?, mustBeNew: Boolean = false): String? {
        val b = req(c, path).put(file.asRequestBody("application/octet-stream".toMediaType()))
        if (ifMatch != null) b.header("If-Match", "\"$ifMatch\"")
        // erste Sicherung: nie eine fremde, schon vorhandene Datei überschreiben
        else if (mustBeNew) b.header("If-None-Match", "*")
        http.newCall(b.build()).execute().use { resp ->
            if (resp.code == 412) throw Conflict()
            refused(resp.code)
            if (resp.code == 409) throw IllegalStateException(L.t("Zielordner fehlt auf dem Server"))
            if (!resp.isSuccessful) throw IllegalStateException(L.t("Upload fehlgeschlagen ({0})", resp.code))
            return etagOf(resp)
        }
    }

    fun mkcol(c: Config, path: String) {
        http.newCall(req(c, path).method("MKCOL", null).build()).execute().close() // 405 = gibt es schon, egal
    }

    /** ETag einer Datei, null wenn es sie nicht gibt. */
    fun stat(c: Config, path: String): String? {
        val r = req(c, path).header("Depth", "0")
            .method("PROPFIND", propfindBody.toRequestBody("application/xml; charset=utf-8".toMediaType())).build()
        http.newCall(r).execute().use { resp ->
            refused(resp.code)
            if (resp.code == 404) return null
            if (resp.code != 207) throw IllegalStateException(L.t("Server antwortet mit {0}", resp.code))
            return parse(resp.body!!.string(), c).firstOrNull()?.etag
        }
    }

    /**
     * PDF + Notizen hochladen. Vorher wird geprüft, ob in der Nextcloud noch der Stand liegt, den dieses Gerät kennt;
     * sonst [Clash] (nichts wird hochgeladen). [force] = „diese hier behalten“ für die PDF: ersetzt wird die, die jetzt dort liegt; Notizen darin,
     * die hier fehlen, bleiben unter „Frühere Fassungen“. Eine, von der nichts bliebe, ersetzt auch das nicht ([Clash.foreign]).
     * Andere Notizen dort ersetzt das nie – dafür gibt es [overrule].
     * Liefert eine kurze Meldung.
     */
    fun push(ctx: Context, sha: String, pdf: File, inkJson: String, original: File, imgDir: File? = null, force: Boolean = false): String {
        val l = link(ctx, sha) ?: throw IllegalStateException(L.t("Diese PDF kommt nicht vom WebDAV-Server"))
        val c = config(ctx, l.acc) ?: throw IllegalStateException(L.t("WebDAV ist nicht eingerichtet"))
        val target = l.target ?: throw IllegalStateException(L.t("Noch nicht festgelegt, wohin die PDF soll"))
        followMove(ctx, c, l, sha)
        val inkNow = stat(c, l.inkPath(sha))
        val pdfNow = stat(c, target)
        if (force && pdfNow != null) l.pdfEtag = setAside(ctx, c, target, sha, imgDir, agreed = l.pdfEtag)
        // auf dem Server gelöscht: neu anlegen statt mit altem ETag (gäbe 412 – Notizen kämen nie wieder hoch)
        if (inkNow == null) l.inkEtag = null
        if (pdfNow == null) l.pdfEtag = null
        val inkClash = inkNow != null && inkNow != l.inkEtag
        // Original: ETag vom Öffnen · Kopie: erst prüfen, wenn es sie schon gibt und wir sie nicht kennen
        val pdfClash = pdfNow != null && pdfNow != l.pdfEtag && !ownUpload(ctx, c, l, target, sha)
        if (inkClash || pdfClash) {
            val remote = if (inkClash) runCatching { pullInk(ctx, sha, null)?.saved }.getOrNull() ?: 0 else 0
            throw Clash(remote, pdfOnly = !inkClash)
        }
        // Original wird überschrieben: saubere Fassung einmal sichern, damit andere Geräte sie finden
        if (l.mode == Mode.ORIGINAL && !prefs(ctx).getBoolean("src_$sha", false)) {
            mkcol(c, l.meta); mkcol(c, "${l.meta}/src")
            if (stat(c, l.srcPath(sha)) == null) upload(c, l.srcPath(sha), original, null)
            prefs(ctx).edit().putBoolean("src_$sha", true).apply()
        }
        // vor dem Hochladen gemerkt: bricht die Verbindung vor der Antwort ab, erkennt [ownUpload] die PDF wieder
        prefs(ctx).edit().putString("up_$sha", Store(ctx).shaOf(pdf)).apply()
        try {
            l.pdfEtag = upload(c, target, pdf, l.pdfEtag, mustBeNew = l.pdfEtag == null)
                ?: stat(c, target)
            if (l.mode == Mode.ORIGINAL) l.origEtag = l.pdfEtag   // sonst führt ein späteres „Original wählen“ zum Konflikt mit der eigenen Datei
        } catch (e: Conflict) {
            throw Clash(0, pdfOnly = true)
        }
        // gleich merken: scheitert danach das Hochladen der Notizen, gilt die eben geschriebene PDF sonst später als fremde Fassung
        setLink(ctx, sha, l)
        mkcol(c, l.meta)
        // Merker, welche PDF von einem Gerät stammt: andere übernehmen nur genau diesen Stand (siehe markSynced)
        l.pdfEtag?.let { e ->
            val m = File(ctx.cacheDir, "pdfmark-$sha").apply { writeText(e) }
            try { runCatching { upload(c, markPath(l, sha), m, null) } } finally { m.delete() }
        }
        val tmp = File(ctx.cacheDir, "ink-up.json").apply { writeText(inkJson) }
        try {
            l.inkEtag = upload(c, l.inkPath(sha), tmp, l.inkEtag, mustBeNew = l.inkEtag == null)
                ?: stat(c, l.inkPath(sha))
        } catch (e: Conflict) {
            // Antwort auf das letzte Hochladen ging verloren: liegt dort genau unser Stand, nur den neuen ETag übernehmen
            val got = File(ctx.cacheDir, "ink-chk-$sha.json")
            val same = runCatching {
                val et = download(c, l.inkPath(sha), got, quick)
                if (got.exists() && got.readText() == inkJson) { l.inkEtag = et ?: stat(c, l.inkPath(sha)); true } else false
            }.getOrDefault(false)
            got.delete()
            setLink(ctx, sha, l)
            if (!same) throw Clash(0, pdfOnly = false)
        } finally { tmp.delete() }
        l.syncedAt = inkSavedIn(inkJson)
        setLink(ctx, sha, l)
        NoteMerge.saveBase(ctx, sha, inkJson)
        uploadImages(ctx, c, l, inkJson, imgDir)
        if (!l.central) runCatching { moveToCentral(ctx, c, l, sha, inkJson, imgDir) }
        return "WebDAV: ${target.substringAfterLast('/')}"
    }

    /** Die PDF dort wird gleich bewusst ersetzt ([Store.setAside]). Liefert den Stand, der gelesen wurde – nur der darf weg; bliebe nichts von ihm, nur der freigegebene ([agreed]). */
    private fun setAside(ctx: Context, c: Config, target: String, sha: String, imgDir: File?, agreed: String?): String? {
        val f = File(ctx.cacheDir, "pdf-over-$sha.pdf")
        return try {
            download(c, target, f).also { if (!Store(ctx).setAside(f, sha, imgDir) && it.orEmpty() != agreed.orEmpty()) throw Clash(0, pdfOnly = true, foreign = it.orEmpty()) }
        } finally { f.delete() }
    }

    /** Liegt dort genau die PDF, die wir zuletzt hochgeladen haben (die Antwort kam nie an, der Server zählt neu)? Dann gilt ihr Stand als bekannt. */
    private fun ownUpload(ctx: Context, c: Config, l: Link, target: String, sha: String): Boolean {
        val own = prefs(ctx).getString("up_$sha", null) ?: return false
        val f = File(ctx.cacheDir, "pdf-chk-$sha.pdf")
        return try {
            val etag = download(c, target, f)
            (etag != null && Store(ctx).shaOf(f) == own).also { if (it) l.pdfEtag = etag }
        } finally { f.delete() }
    }

    /**
     * „Diese hier behalten“: die Notizen auf dem Server bewusst überstimmen. Sie liegen danach unter „Frühere Fassungen“, und das nächste
     * Hochladen ersetzt genau diesen Stand – was inzwischen noch dazukam, meldet sich wieder als zweite Fassung. Liefert die überstimmten
     * Stände: sie gelten hier ab jetzt als bekannt, sonst nähme ein anderes Gerät ihre Striche später wieder dazu.
     */
    fun overrule(ctx: Context, store: Store, sha: String): Set<Long> = synchronized(ioLock) {
        val (text, etag) = try { pullInk(ctx, sha)?.let { it.json to it.etag } } catch (e: Unreadable) { e.text to e.etag } ?: return emptySet()
        store.backupText(sha, text)
        markSynced(ctx, sha, etag, inkSavedIn(text), refreshPdf = false)
        return NoteMerge.seenIn(text).orEmpty() + inkSavedIn(text) - 0L
    }

    /**
     * Nur die Notizen hochladen (wenige KB, nach Schreibpausen) – die große PDF kommt seltener.
     * Liegt in der Nextcloud inzwischen eine andere Fassung, passiert nichts (false); das klärt der nächste PDF-Upload per Nachfrage.
     */
    // nie gleichzeitig mit dem PDF-Upload oder dem Abgleich: sonst gilt der eigene, eben geschriebene Stand als fremd
    fun pushInk(ctx: Context, sha: String, inkJson: String, imgDir: File? = null): Boolean = synchronized(ioLock) {
        val l = link(ctx, sha) ?: return false
        val c = config(ctx, l.acc) ?: return false
        // vor dem Warten auf die Sperre gelesen, inzwischen hat ein Abgleich Neueres hochgeladen: nicht mit dem alten Stand ersetzen
        if (inkSavedIn(inkJson) < l.syncedAt) return true
        followMove(ctx, c, l, sha)
        mkcol(c, l.meta)
        val tmp = File(ctx.cacheDir, "ink-up-$sha.json").apply { writeText(inkJson) }
        try {
            l.inkEtag = upload(c, l.inkPath(sha), tmp, l.inkEtag, mustBeNew = l.inkEtag == null) ?: stat(c, l.inkPath(sha))
        } catch (e: Conflict) {
            // Antwort auf das letzte Hochladen ging verloren: liegt dort genau unser Stand, nur den neuen ETag übernehmen
            val got = File(ctx.cacheDir, "ink-chk-$sha.json")
            val same = runCatching {
                val et = download(c, l.inkPath(sha), got, quick)
                if (got.exists() && got.readText() == inkJson) { l.inkEtag = et ?: stat(c, l.inkPath(sha)); true } else false
            }.getOrDefault(false)
            got.delete()
            // dort gar nicht (mehr) vorhanden: neu anlegen
            val gone = !same && runCatching { stat(c, l.inkPath(sha)) == null }.getOrDefault(false)
            if (gone) l.inkEtag = upload(c, l.inkPath(sha), tmp, null, mustBeNew = true) ?: stat(c, l.inkPath(sha))
            else if (!same) return false
        } finally { tmp.delete() }
        l.syncedAt = inkSavedIn(inkJson)
        setLink(ctx, sha, l)
        NoteMerge.saveBase(ctx, sha, inkJson)
        uploadImages(ctx, c, l, inkJson, imgDir)
        if (!l.central) runCatching { moveToCentral(ctx, c, l, sha, inkJson, imgDir) }
        return true
    }

    /**
     * Ein anderes Gerät hat die Notizen schon in den zentralen Ordner gebracht: ab jetzt dort lesen und schreiben
     * (der bekannte Stand gilt dann nicht mehr – ein Unterschied zeigt sich wie gewohnt als „zwei Fassungen“).
     */
    private fun followMove(ctx: Context, c: Config, l: Link, sha: String) {
        if (l.central) return
        val central = Link(l.path, acc = l.acc, central = true)
        if (stat(c, central.inkPath(sha)) != null) { l.central = true; setLink(ctx, sha, l) }
    }

    /**
     * Notizen (eben erfolgreich am alten Ort gesichert, also aktuell) in den zentralen Ordner bringen, dann den alten Ort
     * aufräumen. Geht etwas schief, bleibt alles am alten Ort und wird beim nächsten Abgleich wieder versucht.
     */
    private fun moveToCentral(ctx: Context, c: Config, l: Link, sha: String, inkJson: String, imgDir: File?) {
        val old = l.oldMeta
        // Datei ganz oben: der alte Ort ist schon der zentrale – nichts verschieben, vor allem nichts löschen
        if (old == CENTRAL) { l.central = true; setLink(ctx, sha, l); return }
        val oldEtag = l.inkEtag
        mkcol(c, CENTRAL)
        val tmp = File(ctx.cacheDir, "ink-move-$sha.json").apply { writeText(inkJson) }
        val etag = try {
            upload(c, "$CENTRAL/$sha.json", tmp, null, mustBeNew = true) ?: stat(c, "$CENTRAL/$sha.json")
        } catch (e: Conflict) {
            // liegt dort schon etwas: nur übernehmen, wenn es genau unser Stand ist
            val got = File(ctx.cacheDir, "ink-chk-$sha.json")
            try {
                val et = download(c, "$CENTRAL/$sha.json", got, quick)
                if (got.exists() && got.readText() == inkJson) et ?: stat(c, "$CENTRAL/$sha.json") else return
            } finally { got.delete() }
        } finally { tmp.delete() }
        // ab sofort gilt der zentrale Ort – bricht danach etwas ab, stimmt der bekannte Stand trotzdem
        l.central = true; l.inkEtag = etag
        setLink(ctx, sha, l)
        // der Merker „welche PDF stammt von einem Gerät“ lag am alten Ort – mitnehmen, sonst bliebe der alte Ordner stehen
        runCatching {
            if (stat(c, "$old/$sha.pdfetag") != null && stat(c, "$CENTRAL/$sha.pdfetag") == null) move(c, "$old/$sha.pdfetag", "$CENTRAL/$sha.pdfetag")
        }
        // sauberes Original und Bilder mitnehmen (bevor der alte Ort aufgeräumt wird); was nicht klappt, bleibt einfach liegen
        runCatching {
            if (stat(c, "$old/src/$sha.pdf") != null) {
                mkcol(c, "$CENTRAL/src")
                if (stat(c, "$CENTRAL/src/$sha.pdf") == null) move(c, "$old/src/$sha.pdf", "$CENTRAL/src/$sha.pdf")
            }
        }
        val names = imageNames(inkJson)
        if (names.isNotEmpty()) {
            runCatching { mkcol(c, "$CENTRAL/img") }
            for (n in names) runCatching {
                if (stat(c, "$old/img/$n") != null && stat(c, "$CENTRAL/img/$n") == null) move(c, "$old/img/$n", "$CENTRAL/img/$n")
            }
        }
        // fehlende Bilder (z. B. nie hochgeladen) landen beim nächsten Mal zentral
        runCatching { uploadImages(ctx, c, l, inkJson, imgDir) }
        // alte Notiz-Datei nur löschen, wenn sie noch genau unser Stand ist (sonst hat dort inzwischen jemand weitergeschrieben)
        if (oldEtag != null) runCatching { deleteIf(c, "$old/$sha.json", oldEtag) }
        tidy(c, old)
    }

    /** Alten Ordner neben der Datei entfernen – nur wenn wirklich nichts mehr darin liegt (auch nicht in src/ und img/). */
    private fun tidy(c: Config, old: String) {
        runCatching {
            val top = list(c, old)
            for (e in top) {
                if (!e.dir || e.name !in setOf("src", "img")) return
                if (list(c, e.path).isNotEmpty()) return
            }
            for (e in top) delete(c, e.path)
            if (list(c, old).isEmpty()) delete(c, old)
        }
    }

    /** Eingefügte Bilder einmalig mit hochladen, damit ein anderes Gerät sie anzeigen kann. */
    private fun uploadImages(ctx: Context, c: Config, l: Link, inkJson: String, imgDir: File?) {
        if (imgDir != null) runCatching {
            val names = imageNames(inkJson)
            if (names.isNotEmpty()) {
                mkcol(c, l.meta); mkcol(c, "${l.meta}/img")
                val p = prefs(ctx)
                for (n in names) {
                    val f = File(imgDir, n)
                    // Merker je Ort: nach dem Umzug in den zentralen Ordner fehlende Bilder dort neu hochladen
                    val key = (if (l.central) "imgc_" else "img_") + (if (c.acc.isEmpty()) "" else "${c.acc}_") + n
                    if (!f.exists() || p.getBoolean(key, false)) continue
                    if (l.central && stat(c, l.imgPath(n)) != null) { p.edit().putBoolean(key, true).apply(); continue }
                    upload(c, l.imgPath(n), f, null)
                    p.edit().putBoolean(key, true).apply()
                }
            }
        }
    }

    /** Notizen eines anderen Geräts holen (mit ETag), null wenn keine da. Fehlende Bilder werden mitgeladen. */
    fun pullInk(ctx: Context, sha: String, imgDir: File? = null): Remote? {
        val l = link(ctx, sha) ?: return null
        val c = config(ctx, l.acc) ?: return null
        followMove(ctx, c, l, sha)
        // eigener Name je Abruf: zwei gleichzeitige Abrufe löschten sich sonst gegenseitig die Datei (→ „keine Notizen“)
        val tmp = File.createTempFile("ink-down-", ".json", ctx.cacheDir).apply { delete() }
        var etag = download(c, l.inkPath(sha), tmp, pull)
        // neu verknüpft, Notizen aber noch am alten Ort (von einer älteren App-Fassung): dort lesen.
        // Sie gelten dann als noch nicht abgeglichen – das nächste Sichern legt sie zentral ab.
        val fromOld = !tmp.exists() && l.central
        if (fromOld) etag = download(c, "${l.oldMeta}/$sha.json", tmp, pull)
        if (!tmp.exists()) return null
        val text = tmp.readText()
        tmp.delete()
        // keine Fehlerseite/abgeschnittene Datei als Notizen übernehmen
        // (nur die Form prüfen: ein ganzer org.json-Baum bräuchte bei vollen Skripten Hunderte MB – gelesen wird später sparsam)
        text.trim().let { t -> if (!t.startsWith("{") || !t.endsWith("}")) throw Unreadable(text, if (fromOld) null else etag) }
        val r = Remote(text, if (fromOld) null else etag ?: stat(c, l.inkPath(sha)))
        if (imgDir != null) for (n in imageNames(r.json)) {
            val f = File(imgDir, n)
            if (!f.exists()) runCatching { download(c, l.imgPath(n), f) }
            if (!f.exists() || f.length() == 0L) runCatching { download(c, "${l.oldMeta}/img/$n", f) }
        }
        return r
    }

    /** Diese Notizen gelten jetzt als abgeglichen (Stand der Nextcloud übernommen oder bewusst überstimmt). */
    /** [json]: der Stand, der jetzt auf dem Server liegt – Basis fürs spätere Zusammenführen ([NoteMerge]). */
    fun markSynced(ctx: Context, sha: String, inkEtag: String?, saved: Long, refreshPdf: Boolean = true, json: String? = null) {
        val l = link(ctx, sha) ?: return
        val c = config(ctx, l.acc) ?: return
        json?.let { NoteMerge.saveBase(ctx, sha, it) }
        l.inkEtag = inkEtag; l.syncedAt = saved
        if (refreshPdf) l.target?.let { t -> runCatching {
            val now = stat(c, t)
            // nur die PDF übernehmen, die ein Gerät selbst hochgeladen hat – eine danach (z. B. am PC) geänderte bleibt fremd
            // und wird beim nächsten Speichern abgefragt bzw. zusammengeführt
            if (now == null || now == l.pdfEtag || now == readMark(ctx, c, l, sha)) l.pdfEtag = now
        } }
        setLink(ctx, sha, l)
    }

    private fun markPath(l: Link, sha: String) = "${l.meta}/$sha.pdfetag"

    private fun readMark(ctx: Context, c: Config, l: Link, sha: String): String? {
        val f = File(ctx.cacheDir, "pdfmark-in-$sha")
        return try { download(c, markPath(l, sha), f, quick); f.takeIf { it.exists() }?.readText()?.trim() } finally { f.delete() }
    }

    /** Liegt unter [path] noch genau die Vorlage [sha]? */
    private fun isSource(ctx: Context, c: Config, path: String, sha: String): Boolean {
        val f = File(ctx.cacheDir, "orig-$sha.pdf")
        return try { download(c, path, f); f.exists() && Store(ctx).shaOf(f) == sha } finally { f.delete() }
    }

    /**
     * Festlegen, wohin die PDF soll. Ab dann gilt der jetzige Stand der Zieldatei als bekannt
     * (Original: der beim Herunterladen, damit eine inzwischen neue Fassung nicht still überschrieben wird).
     */
    fun chooseMode(ctx: Context, sha: String, mode: Mode) {
        val l = link(ctx, sha) ?: return
        val c = config(ctx, l.acc) ?: return
        l.mode = mode
        // Kopie: eine schon vorhandene „… annotiert.pdf“ gilt nur als bekannt, wenn eines der eigenen Geräte sie geschrieben hat –
        // sonst fragt das Speichern (Konflikt) statt sie still zu überschreiben
        // Ein Original, das hier nie geöffnet wurde (nur die Kopie), gilt als bekannt, solange es wirklich noch die Vorlage ist
        l.pdfEtag = if (mode == Mode.ORIGINAL) l.origEtag ?: stat(c, l.path)?.takeIf { isSource(ctx, c, l.path, sha) }
            else stat(c, l.annoPath)?.takeIf { it == readMark(ctx, c, l, sha) }
        setLink(ctx, sha, l)
    }

    /** Ordner anlegen (für die Ordner-Auswahl). */
    fun makeFolder(c: Config, path: String) {
        http.newCall(req(c, path).method("MKCOL", null).build()).execute().use { resp ->
            if (resp.code == 405) throw IllegalStateException(L.t("Den Ordner gibt es schon"))
            refused(resp.code)
            if (!resp.isSuccessful) throw IllegalStateException(L.t("Ordner anlegen fehlgeschlagen ({0})", resp.code))
        }
    }

    /**
     * Lokales Dokument hochladen (das saubere Original) und verknüpfen. Gibt es den Namen im Ordner schon,
     * wird „Name (2).pdf“ usw. genommen – nie eine fremde Datei überschrieben. Liefert den Pfad.
     */
    fun uploadNew(ctx: Context, sha: String, file: File, folder: String, name: String, acc: String = ""): String {
        val c = config(ctx, acc) ?: throw IllegalStateException(L.t("WebDAV ist nicht eingerichtet"))
        val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
        val dir = normFolder(folder).trimEnd('/')
        for (k in 1..50) {
            val path = "$dir/" + (if (k == 1) base else "$base ($k)") + ".pdf"
            try {
                val etag = upload(c, path, file, null, mustBeNew = true) ?: stat(c, path)
                setLink(ctx, sha, Link(path, origEtag = etag, acc = acc))
                return path
            } catch (e: Conflict) { /* Name vergeben, nächster */ }
        }
        throw IllegalStateException(L.t("Kein freier Dateiname gefunden"))
    }

    /** Sauberes Original eines überschriebenen Skripts holen (null, wenn es keins gibt). */
    fun fetchSource(ctx: Context, ncPath: String, sha: String, into: File, acc: String = ""): Boolean {
        val c = config(ctx, acc) ?: return false
        val l = Link(ncPath)
        if (runCatching { download(c, l.srcPath(sha), into) != null || into.exists() }.getOrDefault(false) && into.length() > 0) return true
        // ältere Ablage neben der Datei
        val old = Link(ncPath, central = false)
        return runCatching { download(c, old.srcPath(sha), into) != null || into.exists() }.getOrDefault(false) && into.length() > 0
    }

    /** Alle in den Notizen verwendeten Bilddateien. */
    private fun imageNames(inkJson: String): Set<String> =
        // nur das Feld „f“ der Bilder heraussuchen – den ganzen Baum zu bauen kostet bei vollen Skripten Hunderte MB
        // Namen kommen vom Server: nur schlichte Dateinamen (kein Pfad, kein \ wie unter Windows, kein „..“)
        IMG_FIELD.findAll(inkJson).map { it.groupValues[1].substringAfterLast('/') }.filter { SAFE_NAME.matches(it) }.toSet()
    private val SAFE_NAME = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]*")
    private val IMG_FIELD = Regex("""(?<!\\)"f"\s*:\s*"((?:[^"\\]|\\.)*)"""")
}
