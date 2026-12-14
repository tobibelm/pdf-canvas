package de.belm.pdfcanvas

import android.content.Intent
import de.belm.pdfcanvas.EditorActivity.Pane
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.text.InputType
import android.widget.LinearLayout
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

private val linkLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
private val linkFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
private const val LINK_BLUE = 0xFF2F7BE6.toInt()

/** Link-Flächen: zart blau hinterlegt, gestrichelter Rahmen und ein kleines ↗-Zeichen oben rechts. */
internal fun DocumentView.drawLinks(c: Canvas, pg: PageInk) {
    if (pg.links.isEmpty()) return
    val mono = Ui.eink && !Ui.einkColor   // E-Ink Schwarz-Weiß: grau statt blau
    val blue = if (mono) 0xFF555555.toInt() else LINK_BLUE
    for (l in pg.links) {
        val r = RectF(l.x0, l.y0, l.x1, l.y1)
        val rad = 3f
        linkFill.color = if (mono) 0x14000000 else 0x142F7BE6
        c.drawRoundRect(r, rad, rad, linkFill)
        linkLine.color = (blue and 0xFFFFFF) or 0x99000000.toInt()
        linkLine.strokeWidth = 0.8f
        linkLine.pathEffect = DashPathEffect(floatArrayOf(3f, 2f), 0f)
        c.drawRoundRect(r, rad, rad, linkLine)
        linkLine.pathEffect = null
        // Abzeichen: Kreis mit Pfeil nach rechts oben
        val br = 4.2f
        val cx = r.right; val cy = r.top
        linkFill.color = blue
        c.drawCircle(cx, cy, br, linkFill)
        linkLine.color = 0xFFFFFFFF.toInt(); linkLine.strokeWidth = 0.9f; linkLine.strokeCap = Paint.Cap.ROUND
        c.drawLine(cx - 1.6f, cy + 1.6f, cx + 1.6f, cy - 1.6f, linkLine)
        c.drawLine(cx - 0.4f, cy - 1.6f, cx + 1.6f, cy - 1.6f, linkLine)
        c.drawLine(cx + 1.6f, cy - 1.6f, cx + 1.6f, cy + 0.4f, linkLine)
        linkLine.strokeCap = Paint.Cap.BUTT
    }
}

/** Link unter dem Bildschirmpunkt (Seite, Link) oder null. */
internal fun DocumentView.linkAt(sx: Float, sy: Float): Pair<Int, PageLink>? {
    val d = doc ?: return null
    val p = pageAtScreen(sx, sy)
    if (p < 0) return null
    val pg = d.peek(pid(p)) ?: return null
    if (pg.links.isEmpty()) return null
    val x = localX(sx, p); val y = localY(sy, p)
    val tol = 4 * density / scale
    return pg.links.lastOrNull { it.contains(x, y, tol) }?.let { p to it }
}

/** Antippen: Link folgen. */
internal fun DocumentView.linkTapAt(sx: Float, sy: Float): Boolean {
    val (p, l) = linkAt(sx, sy) ?: return false
    listener?.onLink(p, l)
    return true
}

/** Link anlegen, ersetzen ([old]) oder entfernen ([nu] = null); rückgängig machbar. */
internal fun DocumentView.putLink(page: Int, old: PageLink?, nu: PageLink?) {
    val d = doc ?: return
    val id = pid(page)
    history.touch(d, id)
    val pg = d.page(id)
    val i = if (old != null) pg.links.indexOf(old) else -1
    if (i >= 0) { if (nu != null) pg.links[i] = nu else pg.links.removeAt(i) } else if (nu != null) pg.links.add(nu)
    changed(listOf(id))
}

// ---------------- Activity: anlegen, bearbeiten, folgen ----------------

/** Kurzbeschreibung des Ziels („Seite 4“, „Skript.pdf · S. 2“, „example.com“). */
internal fun EditorActivity.linkTitle(pane: Pane, l: PageLink): String = when (l.kind) {
    "page" -> pane.view.doc?.indexOf(l.pageId ?: -1)?.takeIf { it >= 0 }?.let { L.t("Seite {0}", it + 1) } ?: L.t("Seite (gelöscht)")
    "pdf" -> (store.recent(l.pdfSha ?: "")?.name?.removeSuffix(".pdf") ?: L.t("PDF (nicht mehr in der Bibliothek)")) + L.t(" · S. {0}", l.pdfPage + 1)
    else -> l.url?.removePrefix("https://")?.removePrefix("http://")?.trimEnd('/') ?: "?"
}

internal fun EditorActivity.followLink(pane: Pane, l: PageLink) {
    when (l.kind) {
        "page" -> {
            val idx = pane.view.doc?.indexOf(l.pageId ?: -1) ?: -1
            if (idx < 0) { toast(L.t("Die verlinkte Seite gibt es nicht mehr")); return }
            pane.view.goToPage(idx)
        }
        "pdf" -> {
            val sha = l.pdfSha ?: return
            if (store.recent(sha) == null) { toast(L.t("Diese PDF ist nicht mehr in der Bibliothek")); return }
            if (pane.s?.sha == sha) { pane.view.goToPage(l.pdfPage); return }
            // beim Öffnen springt die Ansicht auf die gemerkte Seite
            prefs.edit().putInt("page_$sha", l.pdfPage).apply()
            open(pane, sha = sha)
        }
        else -> {
            val u = l.url ?: return
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(if (u.contains("://")) u else "https://$u"))) }
                .onFailure { toast(L.t("Kein Browser gefunden")) }
        }
    }
}

/** Lange gedrückt: Link öffnen, ändern oder entfernen. */
internal fun EditorActivity.linkMenu(pane: Pane, page: Int, l: PageLink) {
    ui.dialog(L.t("Link"), sub = linkTitle(pane, l)) { c, close ->
        ui.listRow(c, R.drawable.ic_link, L.t("Öffnen")) { close(); followLink(pane, l) }
        ui.listRow(c, R.drawable.ic_pen, L.t("Ziel ändern")) { close(); linkDialog(pane, page, l.rect, l) }
        ui.listRow(c, R.drawable.ic_delete, L.t("Link entfernen")) { close(); pane.view.putLink(page, l, null); toast(L.t("Link entfernt")) }
    }
}

/** Ziel wählen für die Fläche [area] auf Seite [page]; [old]: bestehenden Link ändern. */
internal fun EditorActivity.linkDialog(pane: Pane, page: Int, area: RectF, old: PageLink? = null) {
    val v = pane.view
    val d = v.doc ?: return
    // Fläche etwas größer als der Inhalt, damit sie sich gut treffen lässt
    val pad = 3f
    val r = RectF(area.left - pad, area.top - pad, area.right + pad, area.bottom + pad)
    fun save(target: String, label: String) {
        v.putLink(page, old, (old?.with(target, label)) ?: PageLink(r.left, r.top, r.right, r.bottom, target, label))
        v.clearSelection()
        toast(if (old == null) L.t("Link angelegt – antippen springt, lange drücken ändert") else L.t("Link geändert"))
    }
    ui.dialog(if (old == null) L.t("Link anlegen") else L.t("Link ändern"), sub = L.t("Wohin soll das Antippen führen?")) { c, close ->
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var mode = when (old?.kind) { "pdf" -> 1; "url" -> 2; else -> 0 }
        fun build() {
            box.removeAllViews()
            when (mode) {
                0 -> {
                    val n = v.pageCount
                    val cur = old?.pageId?.let { d.indexOf(it) }?.takeIf { it >= 0 } ?: (page + 1).coerceAtMost(n - 1)
                    val f = ui.field(box, L.t("Seite (1–{0})", n), (cur + 1).toString(), type = InputType.TYPE_CLASS_NUMBER)
                    ui.hint(box, L.t("Der Link folgt der Seite, auch wenn du Seiten verschiebst."))
                    ui.button(box, L.t("Verlinken"), primary = true) {
                        val p = (f.text.toString().toIntOrNull() ?: return@button) - 1
                        if (p !in 0 until n) { toast(L.t("Seite 1 bis {0}", n)); return@button }
                        close(); save("page:${d.layout[p].id}", "")
                    }
                }
                1 -> {
                    val others = store.recents().filter { it.sha != pane.s?.sha }.take(40)
                    if (others.isEmpty()) { ui.hint(box, L.t("In der Bibliothek ist noch keine andere PDF.")); return }
                    var pick = others.indexOfFirst { it.sha == old?.pdfSha }.coerceAtLeast(0)
                    val pf = ui.field(box, L.t("Seite"), ((old?.pdfPage ?: 0) + 1).toString(), type = InputType.TYPE_CLASS_NUMBER)
                    ui.label(box, "PDF")
                    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    fun rows() {
                        list.removeAllViews()
                        others.forEachIndexed { i, rr ->
                            ui.listRow(list, if (i == pick) R.drawable.ic_check else R.drawable.ic_file, rr.name.removeSuffix(".pdf")) { pick = i; rows() }
                        }
                    }
                    rows()
                    box.addView(list)
                    ui.button(box, L.t("Verlinken"), primary = true) {
                        val p = ((pf.text.toString().toIntOrNull() ?: 1) - 1).coerceAtLeast(0)
                        close(); save("pdf:${others[pick].sha}#$p", others[pick].name)
                    }
                }
                else -> {
                    val f = ui.field(box, L.t("Adresse"), old?.url ?: "", L.t("z. B. wikipedia.org/wiki/Ohmsches_Gesetz"), type = InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_CLASS_TEXT)
                    ui.button(box, L.t("Verlinken"), primary = true) {
                        val u = f.text.toString().trim()
                        if (u.isEmpty() || u.contains(' ')) { toast(L.t("Bitte eine Adresse eingeben")); return@button }
                        close(); save("url:$u", "")
                    }
                }
            }
        }
        ui.segmented(c, listOf(L.t("Seite"), L.t("Andere PDF"), L.t("Webseite")), mode) { mode = it; build() }
        c.addView(box)
        build()
    }
}
