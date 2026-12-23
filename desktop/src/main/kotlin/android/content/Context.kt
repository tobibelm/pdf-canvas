package android.content

import java.io.File
import java.util.Properties

/**
 * Nachbau des Android-Context für die mitbenutzten App-Dateien: Ordner und Einstellungen im Benutzerordner
 * (Windows: %APPDATA%\PDF Canvas, Linux: ~/.local/share/pdf-canvas).
 */
open class Context(val baseDir: File = defaultDir()) {
    val filesDir: File get() = File(baseDir, "files").apply { mkdirs() }
    val cacheDir: File get() = File(baseDir, "cache").apply { mkdirs() }
    val applicationContext: Context get() = this
    val assets = android.content.res.AssetManager()
    val contentResolver = ContentResolver()

    fun getSharedPreferences(name: String, @Suppress("UNUSED_PARAMETER") mode: Int): SharedPreferences =
        synchronized(prefs) { prefs.getOrPut(name) { SharedPreferences(File(File(baseDir, "shared_prefs").apply { mkdirs() }, "$name.properties")) } }

    private val prefs = HashMap<String, SharedPreferences>()

    companion object {
        const val MODE_PRIVATE = 0
        fun defaultDir(): File {
            val win = System.getenv("APPDATA")
            return if (win != null) File(win, "PDF Canvas")
            else File(System.getenv("XDG_DATA_HOME") ?: (System.getProperty("user.home") + "/.local/share"), "pdf-canvas")
        }
    }
}

class ContentResolver {
    fun openInputStream(u: android.net.Uri): java.io.InputStream? = u.file.inputStream()
    fun query(@Suppress("UNUSED_PARAMETER") u: android.net.Uri, @Suppress("UNUSED_PARAMETER") cols: Array<String>?, @Suppress("UNUSED_PARAMETER") sel: String?,
              @Suppress("UNUSED_PARAMETER") args: Array<String>?, @Suppress("UNUSED_PARAMETER") order: String?): android.database.Cursor? = null
}

/** Einstellungen als Properties-Datei; geschrieben wird sicher über eine Zwischendatei. */
class SharedPreferences(private val file: File) {
    // Mehrere PDF-Canvas-Fenster (Prozesse) teilen die Datei: Lesen holt fremde Änderungen nach, Schreiben liest vorher neu
    private var p = Properties()
    private var seen = -1L to -1L
    private fun fresh(): Properties {
        val st = file.lastModified() to file.length()
        // gerade nicht lesbar (Virenscanner, anderer Prozess): der letzte gelesene Stand gilt weiter
        if (st != seen) runCatching { read() }.onSuccess { p = it; seen = st }
        return p
    }
    /** Wirft, wenn die Datei da, aber nicht lesbar ist – sonst ersetzte das nächste Schreiben sie durch eine fast leere. */
    private fun read() = Properties().apply {
        if (file.exists()) try { file.inputStream().use { load(it) } } catch (_: IllegalArgumentException) {
            // Inhalt beschädigt: aufheben, mit dem Lesbaren weitermachen
            val bad = File(file.path + ".bad-" + file.lastModified())
            if (!bad.exists()) file.copyTo(bad)
        }
    }

    @Synchronized fun getString(k: String, d: String?): String? = fresh().getProperty("s.$k") ?: d
    @Synchronized fun getInt(k: String, d: Int) = fresh().getProperty("i.$k")?.toIntOrNull() ?: d
    @Synchronized fun getLong(k: String, d: Long) = fresh().getProperty("l.$k")?.toLongOrNull() ?: d
    @Synchronized fun getFloat(k: String, d: Float) = fresh().getProperty("f.$k")?.toFloatOrNull() ?: d
    @Synchronized fun getBoolean(k: String, d: Boolean) = fresh().getProperty("b.$k")?.toBooleanStrictOrNull() ?: d
    /** Alle Einträge (Schlüssel ohne Typ-Vorsilbe), wie SharedPreferences.getAll. */
    val all: Map<String, Any?> @Synchronized get() = fresh().let { q -> q.stringPropertyNames().associate { n ->
        val v = q.getProperty(n)
        n.substring(2) to when (n[0]) { 'i' -> v.toIntOrNull(); 'l' -> v.toLongOrNull(); 'f' -> v.toFloatOrNull(); 'b' -> v.toBoolean(); else -> v }
    } }
    @Synchronized fun contains(k: String) = fresh().let { q -> listOf("s", "i", "l", "f", "b").any { q.containsKey("$it.$k") } }
    fun edit() = Editor()

    inner class Editor {
        private val ops = ArrayList<(Properties) -> Unit>()
        private fun put(t: String, k: String, v: Any?) = apply { ops.add { p -> clear(p, k); if (v != null) p.setProperty("$t.$k", v.toString()) } }
        private fun clear(p: Properties, k: String) = listOf("s", "i", "l", "f", "b").forEach { p.remove("$it.$k") }
        fun putString(k: String, v: String?) = put("s", k, v)
        fun putInt(k: String, v: Int) = put("i", k, v)
        fun putLong(k: String, v: Long) = put("l", k, v)
        fun putFloat(k: String, v: Float) = put("f", k, v)
        fun putBoolean(k: String, v: Boolean) = put("b", k, v)
        fun remove(k: String) = apply { ops.add { p -> clear(p, k) } }
        fun apply() { commit() }
        /**
         * Unter einer Dateisperre: frisch von der Platte lesen (Änderungen anderer Fenster bleiben), Änderungen anwenden,
         * sicher schreiben. Erst wenn das klappt, gilt der neue Stand auch im Speicher; sonst false und nichts geändert.
         */
        fun commit(): Boolean = synchronized(this@SharedPreferences) {
            runCatching {
                java.nio.channels.FileChannel.open(File(file.path + ".lock").toPath(), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE).use { ch ->
                    ch.lock().use {
                        val q = read()
                        ops.forEach { it(q) }
                        val tmp = File(file.path + ".tmp")
                        tmp.outputStream().use { q.store(it, null); it.fd.sync() }
                        java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                        p = q; seen = file.lastModified() to file.length()
                    }
                }
            }.isSuccess
        }
    }
}
