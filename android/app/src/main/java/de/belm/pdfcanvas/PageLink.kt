package de.belm.pdfcanvas

import android.graphics.RectF
import org.json.JSONObject

/**
 * Link auf einer Seite: eine Fläche (Seiten-Koordinaten), die beim Antippen woandershin springt –
 * auf eine Seite dieser PDF, eine andere PDF der Bibliothek (samt Seite) oder eine Webseite.
 * Ziel als Text: „page:<Seiten-Id>“, „pdf:<sha>#<Seite 0-basiert>“, „url:<Adresse>“.
 */
class PageLink(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val target: String, val label: String = "") {
    val rect get() = RectF(x0, y0, x1, y1)
    fun contains(x: Float, y: Float, pad: Float) = x >= x0 - pad && x <= x1 + pad && y >= y0 - pad && y <= y1 + pad
    fun translated(dx: Float, dy: Float) = PageLink(x0 + dx, y0 + dy, x1 + dx, y1 + dy, target, label)
    fun with(target: String, label: String) = PageLink(x0, y0, x1, y1, target, label)

    val kind get() = target.substringBefore(':')
    val pageId get() = if (kind == "page") target.substringAfter(':').toIntOrNull() else null
    val pdfSha get() = if (kind == "pdf") target.substringAfter(':').substringBefore('#') else null
    val pdfPage get() = if (kind == "pdf") target.substringAfter('#', "0").toIntOrNull() ?: 0 else 0
    val url get() = if (kind == "url") target.substringAfter(':') else null
    /** Adresse zum Öffnen: ohne Angabe https, Mail und Telefon bleiben. */
    val href get() = url?.let { if (it.contains("://") || it.startsWith("mailto:", true) || it.startsWith("tel:", true)) it else "https://$it" }

    fun toJson(): JSONObject = JSONObject().put("r", org.json.JSONArray().put(r2(x0)).put(r2(y0)).put(r2(x1)).put(r2(y1)))
        .put("t", target).apply { if (label.isNotEmpty()) put("l", label) }

    companion object {
        private fun r2(v: Float) = Math.round(v * 100) / 100.0
        fun fromJson(o: JSONObject): PageLink {
            val a = o.getJSONArray("r")
            return PageLink(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat(), a.getDouble(3).toFloat(),
                o.getString("t"), o.optString("l"))
        }
    }
}
