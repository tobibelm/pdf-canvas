package de.belm.pdfcanvas

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * App-Update über GitHub ([Releases] findet die neueste Version): lädt die APK und startet die Android-Installation
 * (Daten bleiben, weil jede APK mit demselben Schlüssel signiert ist).
 */
object Updater {
    fun installed(ctx: Context): String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "0"

    /** APK nach cache/update laden; [progress] 0–1 (-1 = unbekannt). */
    fun download(ctx: Context, r: Releases.Release, progress: (Float) -> Unit): File {
        val dir = File(ctx.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "pdf-canvas-${r.version}.apk")
        val part = File(dir, out.name + ".part")
        var url = URL(r.url)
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
}
