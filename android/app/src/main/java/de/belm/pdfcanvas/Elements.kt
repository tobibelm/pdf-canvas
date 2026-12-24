package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Elemente (wie die „Elements“/Sticker in GoodNotes): eine Lasso-Auswahl mit Namen speichern und später in jedes
 * Dokument einfügen – z. B. eigene Schaltungs-Bausteine oder oft gebrauchte Skizzen.
 * Ablage: files/elements/<id>.json ({ name, strokes, texts, images, b }) und <id>.png (Vorschau).
 * Bilder darin verweisen auf files/img (das Aufräumen in [Store] lässt sie deshalb stehen).
 */
object Elements {
    class Item(val id: String, val name: String, val json: File, val thumb: File)

    fun dir(ctx: Context) = File(ctx.filesDir, "elements").apply { mkdirs() }

    fun list(ctx: Context): List<Item> = dir(ctx).listFiles { f -> f.name.endsWith(".json") }.orEmpty()
        .sortedByDescending { it.lastModified() }
        .mapNotNull { f ->
            val id = f.name.removeSuffix(".json")
            val name = runCatching { JSONObject(f.readText()).optString("name") }.getOrNull() ?: return@mapNotNull null
            Item(id, name, f, File(dir(ctx), "$id.png"))
        }

    fun save(ctx: Context, name: String, c: DocumentView.Clip): Item {
        // Zufallsanteil: zwei Speicherungen in derselben Millisekunde dürfen sich nicht überschreiben
        val id = System.currentTimeMillis().toString(36) + "_" + (System.nanoTime() and 0xFFF).toString(36)
        val o = JSONObject().put("name", name)
            .put("strokes", JSONArray().apply { c.strokes.forEach { put(it.toJson()) } })
            .put("texts", JSONArray().apply { c.texts.forEach { put(it.toJson()) } })
            .put("images", JSONArray().apply { c.images.forEach { put(it.toJson()) } })
            .put("hl", JSONArray().apply { c.highlights.forEach { put(it.toJson()) } })
            .put("b", JSONArray().put(c.bounds.left.toDouble()).put(c.bounds.top.toDouble()).put(c.bounds.right.toDouble()).put(c.bounds.bottom.toDouble()))
        val json = File(dir(ctx), "$id.json"); val tmp = File(json.path + ".tmp")
        tmp.writeText(o.toString()); if (!tmp.renameTo(json)) { json.delete(); tmp.renameTo(json) }
        val thumb = File(dir(ctx), "$id.png")
        runCatching { thumb.outputStream().use { render(c, 240).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        return Item(id, name, json, thumb)
    }

    fun load(it: Item): DocumentView.Clip? = runCatching {
        val o = JSONObject(it.json.readText())
        fun <T> arr(k: String, f: (JSONObject) -> T) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { f(a.getJSONObject(it)) } }.orEmpty()
        val b = o.getJSONArray("b")
        DocumentView.Clip(arr("strokes") { Stroke.fromJson(it) }, arr("texts") { TextBox.fromJson(it) }, arr("images") { ImageItem.fromJson(it) },
            RectF(b.getDouble(0).toFloat(), b.getDouble(1).toFloat(), b.getDouble(2).toFloat(), b.getDouble(3).toFloat()),
            arr("hl") { Highlight.fromJson(it) })
    }.getOrNull()

    fun rename(it: Item, name: String) {
        runCatching {
            val o = JSONObject(it.json.readText()).put("name", name)
            val tmp = File(it.json.path + ".tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(it.json)) { it.json.delete(); tmp.renameTo(it.json) }
        }
    }

    fun delete(it: Item) { it.json.delete(); it.thumb.delete() }

    /** Vorschau: Striche und Texte auf weißem Grund, eingepasst in [size]×[size] px. */
    fun render(c: DocumentView.Clip, size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(0xFFFFFFFF.toInt())
        val b = c.bounds
        val pad = size * 0.08f
        val k = min((size - 2 * pad) / max(1f, b.width()), (size - 2 * pad) / max(1f, b.height()))
        cv.translate(pad + ((size - 2 * pad) - b.width() * k) / 2, pad + ((size - 2 * pad) - b.height() * k) / 2)
        cv.scale(k, k); cv.translate(-b.left, -b.top)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        for (s in c.strokes) {
            p.color = if (s.tool == Tool.MARKER) (s.color and 0xFFFFFF) or 0x66000000 else s.color or 0xFF000000.toInt()
            for (i in 1 until s.n) {
                // nur echte Teilstriche: hinter einem Trenner (w = 0) beginnt ein neuer Teilpfad, keine Verbindungslinie
                if (!s.seg(i - 1)) continue
                p.strokeWidth = max(s.w(i), 1.2f / k)
                cv.drawLine(s.x(i - 1), s.y(i - 1), s.x(i), s.y(i), p)
            }
            if (s.n == 1) { p.strokeWidth = max(s.w(0), 1.2f / k); cv.drawPoint(s.x(0), s.y(0), p) }
        }
        val fill = TextLayout.paint()
        // Markierungen in den ausgewählten Textfeldern mit zeigen
        for (h in c.highlights) {
            fill.color = (h.color and 0xFFFFFF) or 0x66000000
            var i = 0
            while (i + 3 < h.rects.size) {
                if (h.kind == Highlight.HL_UNDER || h.kind == Highlight.HL_STRIKE) {
                    val y = if (h.kind == Highlight.HL_UNDER) h.rects[i + 3] - (h.rects[i + 3] - h.rects[i + 1]) * 0.12f else (h.rects[i + 1] + h.rects[i + 3]) / 2
                    cv.drawRect(h.rects[i], y - (h.rects[i + 3] - h.rects[i + 1]) * 0.05f, h.rects[i + 2], y + (h.rects[i + 3] - h.rects[i + 1]) * 0.05f, fill)
                } else cv.drawRect(h.rects[i], h.rects[i + 1], h.rects[i + 2], h.rects[i + 3], fill)
                i += 4
            }
        }
        for (t in c.texts) runCatching {
            val l = TextLayout.layout(t)
            cv.save(); cv.translate(t.x, t.y)
            for (r in l.runs) { fill.color = if (r.color != 0) r.color else t.color; fill.textSize = r.size; fill.typeface = if (r.mono) Fonts.mono else FontLib.typeface(t.font); fill.textScaleX = r.k; cv.drawText(r.text, r.x, r.y, fill) }
            for (r in l.rules) cv.drawRect(r.x0, r.y - r.t / 2, r.x1, r.y + r.t / 2, fill)
            cv.restore()
        }
        fill.color = 0xFFDDE3EA.toInt()
        for (im in c.images) cv.drawRect(im.x, im.y, im.x + im.w, im.y + im.h, fill)
        return bmp
    }
}

/** Auswahl-Leiste → „Als Element speichern“. */
internal fun EditorActivity.saveSelectionAsElement() {
    val c = active.view.copySelection() ?: run { toast(L.t("Nichts zum Speichern ausgewählt")); return }
    ui.dialog(L.t("Als Element speichern"), sub = L.t("später über „+“ → Elemente einfügen"), width = 380) { card, close ->
        val f = ui.field(card, L.t("Name"), L.t("Element {0}", Elements.list(this).size + 1))
        ui.button(card, L.t("Speichern"), primary = true) {
            val name = f.text.toString().trim().ifEmpty { L.t("Element") }
            close()
            io.execute {
                val r = runCatching { Elements.save(this, name, c) }
                main.post { r.onSuccess { toast(L.t("„{0}“ gespeichert", name)) }.onFailure { toast(L.t("Fehlgeschlagen: {0}", it.deutsch())) } }
            }
        }
    }
}

/** „+“ → Elemente: Kacheln mit Vorschau; antippen fügt in die Mitte des Bildschirms ein, lange drücken = umbenennen/löschen. */
internal fun EditorActivity.showElements() {
    popup?.dismiss()
    val items = Elements.list(this)
    ui.dialog(L.t("Elemente"), sub = if (items.isEmpty()) null else L.t("antippen zum Einfügen, lange drücken zum Ändern"), width = 460) { card, close ->
        if (items.isEmpty()) { ui.hint(card, L.t("Noch keine Elemente. Etwas mit dem Lasso auswählen und in der Auswahl-Leiste „Als Element speichern“ tippen.")); return@dialog }
        val per = 3
        for (row in items.chunked(per)) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            card.addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (8 * ui.d).toInt() })
            for (k in 0 until per) {
                val it = row.getOrNull(k)
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                    setPadding((6 * ui.d).toInt(), (6 * ui.d).toInt(), (6 * ui.d).toInt(), (6 * ui.d).toInt())
                    if (it != null) background = getDrawable(R.drawable.bar_button)
                }
                line.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
                if (it == null) continue
                cell.addView(ImageView(this).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    runCatching { setImageBitmap(android.graphics.BitmapFactory.decodeFile(it.thumb.path)) }
                    background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = 8 * ui.d; setStroke((1 * ui.d).toInt(), Ui.LINE) }
                    clipToOutline = true
                }, LinearLayout.LayoutParams(-1, (96 * ui.d).toInt()))
                cell.addView(TextView(this).apply { text = it.name; textSize = 12f; setTextColor(Ui.TEXT2); gravity = Gravity.CENTER; maxLines = 1; setPadding(0, (4 * ui.d).toInt(), 0, 0) })
                cell.setOnClickListener { _ ->
                    val c = Elements.load(it) ?: run { toast(L.t("Element unlesbar")); return@setOnClickListener }
                    close()
                    val v = active.view
                    v.pasteClip(c, v.width / 2f, v.height / 2f)
                }
                cell.setOnLongClickListener { _ ->
                    close()
                    ui.dialog(it.name, width = 360) { c2, close2 ->
                        val f = ui.field(c2, L.t("Name"), it.name)
                        ui.button(c2, L.t("Umbenennen"), primary = true) { Elements.rename(it, f.text.toString().trim().ifEmpty { it.name }); close2(); showElements() }
                        ui.divider(c2)
                        ui.listRow(c2, R.drawable.ic_delete, L.t("Element löschen")) {
                            close2()
                            ui.confirm(L.t("Element löschen?"), L.t("„{0}“ wird entfernt. Was schon in Dokumenten steht, bleibt.", it.name), L.t("Löschen"), danger = true) { Elements.delete(it); showElements() }
                        }
                    }
                    true
                }
            }
        }
    }
}
