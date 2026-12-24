package de.belm.pdfcanvas

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ohne Netz geschriebene Notizen von WebDAV-Skripten: bleiben in der App und gehen hoch, sobald wieder Netz da ist –
 * nicht erst beim nächsten Öffnen des Dokuments. (Die große PDF lädt wie gewohnt das nächste Speichern hoch.)
 */
object OfflineSync {
    private val running = AtomicBoolean(false)

    /** Gibt es gerade eine Verbindung ins Internet? */
    fun online(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    /**
     * Notizen, die neuer sind als der zuletzt abgeglichene Stand, hochladen (im Hintergrund aufrufen).
     * [skip]: gerade im Editor offen – die lädt dessen eigene Warteschlange hoch. Liefert die Anzahl hochgeladener.
     */
    fun pushPending(ctx: Context, skip: Set<String> = emptySet()): Int {
        val app = ctx.applicationContext
        if (!running.compareAndSet(false, true)) return 0
        try {
            val shas = Nextcloud.linkedShas(app) - skip
            if (shas.isEmpty()) return 0
            val store = Store(app)
            val img = File(app.filesDir, "img")
            var n = 0
            // Anmeldung abgelehnt: die übrigen dieses Kontos nicht auch noch (der Server sperrt nach vielen Fehlversuchen)
            val refused = HashSet<String>()
            for (sha in shas) {
                val l = Nextcloud.link(app, sha)?.takeIf { it.acc !in refused } ?: continue
                if (store.inkSavedAt(sha) <= l.syncedAt) continue
                val json = store.inkJson(sha) ?: continue
                val r = runCatching { Nextcloud.pushInk(app, sha, json, img) }
                if (r.getOrDefault(false)) n++
                if (r.exceptionOrNull() is Nextcloud.Refused) refused.add(l.acc)
                // Server nicht erreichbar: die übrigen nicht auch noch einzeln durchprobieren (je bis zu 15 s)
                if (r.exceptionOrNull()?.let { Nextcloud.isOffline(it) } == true) break
            }
            return n
        } finally { running.set(false) }
    }

    /** Bei jeder neuen Verbindung [onOnline] rufen (Hintergrund-Thread des Systems). Abmelden mit [unwatch]. */
    fun watch(ctx: Context, onOnline: () -> Unit): Any? = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { onOnline() }
        }
        cm.registerDefaultNetworkCallback(cb)
        cb
    }.getOrNull()

    fun unwatch(ctx: Context, token: Any?) {
        val cb = token as? ConnectivityManager.NetworkCallback ?: return
        runCatching { ctx.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) }
    }
}
