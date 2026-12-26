package de.belm.pdfcanvas

import android.content.Context
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/**
 * Neue Versionen auf GitHub: das öffentliche Repo [REPO], jedes Release mit Tag „v0.27.9“ und den Dateien der Geräte, für die es
 * gedacht ist (.apk, .msi, .deb). Die App installiert selbst ([Updater]), der PC weist nur darauf hin.
 */
object Releases {
    const val REPO = "tobibelm/pdf-canvas"

    /** [url] und [size]: die gesuchte Datei; [page]: das Release im Browser. */
    class Release(val version: String, val notes: String, val url: String, val size: Long, val page: String)

    /** „0.27.10“ > „0.27.9“: Teile als Zahlen vergleichen. */
    fun newer(a: String, b: String): Boolean {
        val x = a.trimStart('v', 'V').split('.', '-').map { it.toIntOrNull() ?: 0 }
        val y = b.trimStart('v', 'V').split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (k in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(k) { 0 }; val q = y.getOrElse(k) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    /** Neueste Version mit einer Datei auf [ext] (Netz, nicht im UI-Thread); null = es gibt noch keine. */
    fun latest(ext: String): Release? {
        val c = URL("https://api.github.com/repos/$REPO/releases?per_page=20").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 12000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "pdf-canvas-app")
        try {
            if (c.responseCode == 404) return null
            if (c.responseCode !in 200..299) throw java.io.IOException(L.t("GitHub antwortet mit {0}", c.responseCode))
            return pick(c.inputStream.bufferedReader().readText(), ext)
        } finally { c.disconnect() }
    }

    /** Nicht einfach das oberste Release: eine Version nur fürs Tablet darf am PC die davor nicht verdecken (und umgekehrt). */
    internal fun pick(json: String, ext: String): Release? {
        var best: Release? = null
        val all = JSONArray(json)
        for (i in 0 until all.length()) {
            val r = all.getJSONObject(i)
            if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
            val files = r.optJSONArray("assets") ?: continue
            for (k in 0 until files.length()) {
                val f = files.getJSONObject(k); val name = f.optString("name")
                if (!name.endsWith(ext)) continue
                // Version aus dem Dateinamen („pdf-canvas-0.29.5-109.apk“): dann zählt der Tag-Name der Release nicht (z. B. „apk“)
                val v = Regex("(\\d+(?:\\.\\d+)+)").find(name)?.value ?: r.optString("tag_name").trimStart('v', 'V')
                if (best == null || newer(v, best.version)) best = Release(v, if (r.isNull("body")) "" else r.optString("body").trim(),
                    f.getString("browser_download_url"), f.optLong("size", -1),
                    r.optString("html_url").takeIf { it.startsWith("https://github.com/") } ?: "https://github.com/$REPO/releases")
            }
        }
        return best
    }

    /** Release-Text ohne Markdown-Zeichen; länger als [max], endet er nach einem ganzen Satz oder einer ganzen Zeile. */
    fun plain(md: String, max: Int = Int.MAX_VALUE): String {
        val t = md.replace("\r", "").replace(Regex("(?m)^#+ +"), "").replace(Regex("(?m)^[-*] +"), "• ")
            .replace(Regex("\\[([^\\]\n]*)\\]\\([^)\n]*\\)"), "$1").replace(Regex("\\*\\*|`"), "")
            .replace(Regex("(?<![\\w*])\\*(\\S|\\S[^*\n]*\\S)\\*(?![\\w*])"), "$1").replace(Regex("\n{3,}"), "\n\n").trim()
        if (t.length <= max) return t
        val s = t.take(max)
        // („z. B.“ ist kein Satzende)
        val end = maxOf(s.lastIndexOf('\n'), Regex("[^\\s.]{2}[.!?] ").findAll(s).lastOrNull()?.range?.last ?: 0)
        return (if (end > max / 3) s.take(end) else s.substringBeforeLast(' ')).trimEnd() + " …"
    }

    /** Automatisch höchstens einmal am Tag nachsehen (Einstellung „updAuto“, Standard an). */
    fun dueForCheck(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences("library", Context.MODE_PRIVATE)
        return p.getBoolean("updAuto", true) && System.currentTimeMillis() - p.getLong("updChecked", 0) !in 0 until 24 * 3600 * 1000L
    }

    /** Nach einem erfolgreichen Abruf: 24 h Ruhe (ein fehlgeschlagener Versuch, z. B. ohne Netz, zählt nicht). */
    fun markChecked(ctx: Context) {
        ctx.getSharedPreferences("library", Context.MODE_PRIVATE).edit().putLong("updChecked", System.currentTimeMillis()).apply()
    }
}
