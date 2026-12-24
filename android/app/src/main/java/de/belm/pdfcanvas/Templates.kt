package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Eigene Seitenvorlagen: beliebige PDFs, deren erste Seite als Hintergrund einer eingefügten Seite dient
 * (z. B. Tabellenvorlage, Schaltplan-Raster). Liegen in files/templates/<id>.pdf; beim Export als Vektor eingebettet.
 */
object Templates {
    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(32 shl 20) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    private val pending = HashSet<String>()

    fun dir(ctx: Context) = File(ctx.filesDir, "templates").apply { mkdirs() }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("templates", Context.MODE_PRIVATE)

    /** (id, Name) in der Reihenfolge des Hinzufügens. */
    fun list(ctx: Context): List<Pair<String, String>> = runCatching {
        val a = JSONArray(prefs(ctx).getString("list", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getString("id") to o.getString("name") } }
            .filter { File(dir(ctx), "${it.first}.pdf").exists() }
    }.getOrDefault(emptyList())

    /** PDF kopieren und als Vorlage merken. Blockiert – im Hintergrund aufrufen. */
    fun add(ctx: Context, uri: Uri, name: String): String {
        val id = "t" + System.currentTimeMillis()
        val f = File(dir(ctx), "$id.pdf")
        try {
            ctx.contentResolver.openInputStream(uri).use { input -> requireNotNull(input) { L.t("Datei lässt sich nicht öffnen") }; f.outputStream().use { input.copyTo(it) } }
            // prüfen, dass es eine lesbare PDF ist
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { PdfRenderer(it).use { r -> require(r.pageCount > 0) { L.tc("Leere PDF", "error") } } }
            // in der App gezeichnete Vorlage: Handschrift steht dort als Anmerkung, die weder PdfRenderer noch der Export als Hintergrund zeichnet
            val burned = File(f.path + ".tmp")
            runCatching { if (PdfTools.firstPage(ctx, f, burned)) burned.copyTo(f, overwrite = true) }
            burned.delete()
        } catch (e: Throwable) {
            f.delete(); throw e
        }
        synchronized(this) {
            val a = JSONArray(prefs(ctx).getString("list", "[]")).put(JSONObject().put("id", id).put("name", name))
            prefs(ctx).edit().putString("list", a.toString()).apply()
        }
        return id
    }

    /** Vorlage entfernen (Datei und Eintrag). */
    fun delete(ctx: Context, id: String) {
        synchronized(this) {
            val a = runCatching { JSONArray(prefs(ctx).getString("list", "[]")) }.getOrDefault(JSONArray())
            val out = JSONArray()
            for (i in 0 until a.length()) a.optJSONObject(i)?.takeIf { it.optString("id") != id }?.let { out.put(it) }
            prefs(ctx).edit().putString("list", out.toString()).apply()
        }
        File(dir(ctx), "$id.pdf").delete()
        cache.remove(id)
    }

    /** Vorlage umbenennen. */
    fun rename(ctx: Context, id: String, name: String) {
        val n = name.trim().ifEmpty { return }
        synchronized(this) {
            val a = runCatching { JSONArray(prefs(ctx).getString("list", "[]")) }.getOrDefault(JSONArray())
            for (i in 0 until a.length()) a.optJSONObject(i)?.takeIf { it.optString("id") == id }?.put("name", n)
            prefs(ctx).edit().putString("list", a.toString()).apply()
        }
    }

    /** Hintergrundbild der Vorlage; beim ersten Mal null, dann wird im Hintergrund gerendert und [ready] gerufen. */
    fun bitmap(ctx: Context, id: String, ready: () -> Unit): Bitmap? {
        cache.get(id)?.let { return it }
        if (!pending.add(id)) return null
        val f = File(dir(ctx), "$id.pdf")
        exec.execute {
            val b = runCatching {
                ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { r ->
                        r.openPage(0).use { p ->
                            val w = 1400; val s = w / p.width.toFloat()
                            Bitmap.createBitmap(w, (p.height * s).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { bmp ->
                                bmp.eraseColor(Color.WHITE)
                                p.render(bmp, null, Matrix().apply { setScale(s, s) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            }
                        }
                    }
                }
            }.getOrNull()
            main.post {
                pending.remove(id)
                if (b != null) { cache.put(id, b); ready() }
            }
        }
        return null
    }
}
