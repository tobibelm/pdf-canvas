package de.belm.pdfcanvas

import android.app.Activity
import android.content.Context
import android.content.Intent
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Merkt sich Abstürze in einer Datei, damit man sie beim nächsten Start sehen und weitergeben kann
 * (auf dem Tablet gibt es kein logcat). Nichts wird automatisch verschickt.
 */
object CrashLog {
    private var installed = false

    private fun file(ctx: Context) = File(ctx.filesDir, "crash.txt")

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                file(app).writeText("PDF Canvas ${info.versionName} · Android ${android.os.Build.VERSION.RELEASE} · " +
                    "${android.os.Build.MODEL}\n${java.util.Date()}\nThread: ${t.name}\n\n$sw")
            }
            previous?.uncaughtException(t, e)
        }
        watchdog(app)
    }

    /**
     * Hänger-Melder: reagiert der Haupt-Thread 6 s lang nicht, wird festgehalten, woran er gerade hängt.
     * Beim nächsten Start bietet die Bibliothek den Bericht zum Teilen an (wie bei einem Absturz).
     * Gemessen in uptimeMillis (steht im Tiefschlaf still); war der Wächter selbst angehalten, zählt die Runde nicht.
     * Kein Bericht mit Debugger oder wenn der Haupt-Thread nur in der Nachrichtenschleife wartet.
     */
    private fun watchdog(app: Context) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            var reported = false
            while (true) {
                val tick = java.util.concurrent.atomic.AtomicBoolean(false)
                val posted = android.os.SystemClock.uptimeMillis()
                main.post { tick.set(true) }
                Thread.sleep(6000)
                if (tick.get()) { reported = false; continue }
                val woke = android.os.SystemClock.uptimeMillis()
                // Wächter selbst war angehalten (eingefroren/geschlafen): Messung ungültig
                if (woke - posted < 6000 || woke - posted > 9000) continue
                if (reported || android.os.Debug.isDebuggerConnected()) continue
                // kurz nachfassen: frisch aufgetauter Haupt-Thread holt den Tick gleich nach
                Thread.sleep(1000)
                if (tick.get()) continue
                val trace = android.os.Looper.getMainLooper().thread.stackTrace
                // wartet nur auf Nachrichten (z. B. gerade aufgetaut) → kein Hänger
                if (trace.firstOrNull()?.let { it.className == "android.os.MessageQueue" && it.methodName == "nativePollOnce" } == true) continue
                reported = true
                runCatching {
                    val st = trace.joinToString("\n") { "\tat $it" }
                    val info = app.packageManager.getPackageInfo(app.packageName, 0)
                    file(app).writeText("PDF Canvas ${info.versionName} · Android ${android.os.Build.VERSION.RELEASE} · " +
                        "${android.os.Build.MODEL}\n${java.util.Date()}\nHänger: Haupt-Thread reagiert seit 6 s nicht\n\n$st")
                }
            }
        }.apply { isDaemon = true; name = "hang-watch" }.start()
    }

    /** Beim Start: gab es einen Absturz, fragen, ob der Bericht geteilt werden soll. */
    fun offer(act: Activity, ui: PopupUi) {
        val f = file(act)
        if (!f.exists()) return
        val text = runCatching { f.readText() }.getOrDefault("")
        val hang = text.contains("Hänger:")
        ui.dialog(if (hang) L.t("Die App hing") else L.t("Die App ist abgestürzt"), sub = L.t("Beim letzten Mal")) { c, close ->
            ui.button(c, L.t("Bericht teilen"), primary = true) {
                close(); f.delete()
                act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, if (hang) L.t("PDF Canvas Hänger") else L.t("PDF Canvas Absturz")).putExtra(Intent.EXTRA_TEXT, text), L.t("Bericht teilen")))
            }
            ui.button(c, L.t("Verwerfen")) { close(); f.delete() }
        }
    }
}
