package de.belm.pdfcanvas

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * App-Update über GitHub Releases: ein öffentliches Repo ([REPO]) nur mit den APKs, jedes Release mit Tag „v0.27.9“
 * und der APK als Anhang. Die App fragt „neuestes Release“ ab, vergleicht mit der eigenen Version, lädt die APK und
 * startet die Android-Installation (Daten bleiben, weil jede APK mit demselben Schlüssel signiert ist).
 */
object Updater {
    const val REPO = "tobibelm/pdf-canvas"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"

    class Release(val version: String, val notes: String, val apkUrl: String, val size: Long)

    fun installed(ctx: Context): String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "0"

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

    /** Neuestes Release (Netz, nicht im UI-Thread); null = es gibt noch keins mit APK. */
    fun latest(): Release? {
        val c = URL(API).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 12000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "pdf-canvas-app")
        try {
            if (c.responseCode == 404) return null
            if (c.responseCode !in 200..299) throw java.io.IOException(L.t("GitHub antwortet mit {0}", c.responseCode))
            val j = JSONObject(c.inputStream.bufferedReader().readText())
            val assets = j.optJSONArray("assets") ?: return null
            for (k in 0 until assets.length()) {
                val a = assets.getJSONObject(k)
                val name = a.optString("name")
                if (name.endsWith(".apk")) {
                    // Version aus dem Dateinamen („pdf-canvas-0.29.5-109.apk“): dann zählt der Tag-Name der Release nicht (z. B. „apk“)
                    val fromName = Regex("(\\d+(?:\\.\\d+)+)").find(name)?.value
                    return Release(fromName ?: j.optString("tag_name").trimStart('v', 'V'),
                        j.optString("body").trim(), a.getString("browser_download_url"), a.optLong("size", -1))
                }
            }
            return null
        } finally { c.disconnect() }
    }

    /** APK nach cache/update laden; [progress] 0–1 (-1 = unbekannt). */
    fun download(ctx: Context, r: Release, progress: (Float) -> Unit): File {
        val dir = File(ctx.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "pdf-canvas-${r.version}.apk")
        val part = File(dir, out.name + ".part")
        var url = URL(r.apkUrl)
        // GitHub leitet auf einen anderen Host weiter: Weiterleitungen selbst folgen (HttpURLConnection tut es nicht über Hosts hinweg)
        repeat(5) {
            val c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10000; c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "pdf-canvas-app")
            try {
                if (c.responseCode in 300..399) { url = URL(url, c.getHeaderField("Location")); return@repeat }
                if (c.responseCode !in 200..299) throw java.io.IOException("Download: ${c.responseCode}")
                val total = c.contentLengthLong.takeIf { it > 0 } ?: r.size
                var done = 0L
                c.inputStream.use { inp -> part.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        progress(if (total > 0) done.toFloat() / total else -1f)
                    }
                } }
                if (total > 0 && done != total) throw java.io.IOException(L.t("Download unvollständig"))
                if (!part.renameTo(out)) throw java.io.IOException(L.t("Datei nicht gespeichert"))
                return out
            } finally { c.disconnect() }
        }
        throw java.io.IOException(L.t("Zu viele Weiterleitungen"))
    }

    /** Darf die App installieren? Sonst einmal zur Android-Einstellung „Unbekannte Apps installieren“. */
    fun canInstall(a: Activity) = Build.VERSION.SDK_INT < 26 || a.packageManager.canRequestPackageInstalls()

    fun askInstallPermission(a: Activity) {
        a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
    }

    fun install(a: Activity, apk: File) {
        val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", apk)
        a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Automatisch höchstens einmal am Tag nachsehen (Einstellung „updAuto“, Standard an). */
    fun dueForCheck(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences("library", Context.MODE_PRIVATE)
        if (!p.getBoolean("updAuto", true)) return false
        val now = System.currentTimeMillis()
        return now - p.getLong("updChecked", 0) >= 24 * 3600 * 1000L
    }

    /** Nach einem erfolgreichen Abruf: 24 h Ruhe (ein fehlgeschlagener Versuch, z. B. ohne Netz, zählt nicht). */
    fun markChecked(ctx: Context) {
        ctx.getSharedPreferences("library", Context.MODE_PRIVATE).edit().putLong("updChecked", System.currentTimeMillis()).apply()
    }
}
