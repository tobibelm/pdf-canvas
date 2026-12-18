package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.ImageItem
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.MM
import de.belm.pdfcanvas.PageLink
import de.belm.pdfcanvas.PageRef
import de.belm.pdfcanvas.Paper
import de.belm.pdfcanvas.Stroke
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Seiten und Ränder – dieselben Regeln wie DocumentPages.kt der App (jede Aktion ein Rückgängig-Schritt):
 * Rand nie kleiner als die Notizen darin, neue Seiten in der Größe der Nachbarseite, Drehen nur ohne Notizen im Rand.
 */
object PageOps {
    /** Rand rechts: 0 → 90 mm → Seitenbreite → 0 (Knopf „Rand“ der App). Liefert die Meldung. */
    fun cycleMargin(v: PageView): String {
        val p = v.currentPage()
        val pg = v.doc.page(v.pid(p))
        val next = floatArrayOf(0f, 90f * MM, v.sizes[p].first).firstOrNull { it > pg.marginPt + 0.5f } ?: 0f
        val msg = setMargins(v, listOf(p), pg.marginL, pg.marginT, next, pg.marginB, null)
        return msg.ifEmpty { if (next == 0f) L.t("Seite {0}: Rand rechts eingefahren", p + 1) else L.t("Seite {0}: Rand rechts +{1} mm", p + 1, (next / MM).roundToInt()) }
    }

    /** Ränder (pt) setzen; wo Notizen stehen, wird nur so weit wie möglich verkleinert. */
    fun setMargins(v: PageView, pages: Collection<Int>, l: Float, t: Float, r: Float, b: Float, paper: Paper?): String {
        val d = v.doc
        var limited = 0
        for (p in pages) {
            if (p !in v.refs.indices) continue
            val id = v.pid(p); val pg = d.page(id)
            val w = v.sizes[p].first; val h = v.sizes[p].second
            var nl = l; var nt = t; var nr = r; var nb = b
            pg.contentBounds()?.let { cb ->
                val needL = max(0f, -cb.left); val needT = max(0f, -cb.top); val needR = max(0f, cb.right - w); val needB = max(0f, cb.bottom - h)
                if (nl < needL - 0.5f || nt < needT - 0.5f || nr < needR - 0.5f || nb < needB - 0.5f) limited++
                nl = max(nl, needL); nt = max(nt, needT); nr = max(nr, needR); nb = max(nb, needB)
            }
            v.history.touch(d, id)
            pg.marginL = nl; pg.marginT = nt; pg.marginPt = nr; pg.marginB = nb
            if (paper != null) pg.paper = paper
        }
        v.history.commit(d)
        v.layoutChanged()
        return if (limited > 0) L.t("Wo Notizen im Rand stehen, wurde der Rand nur so weit wie möglich verkleinert") else ""
    }

    /** Leere Seite(n) nach [after] einfügen, in der Größe der Seite dort. */
    fun insertBlank(v: PageView, after: Int, paper: Paper, count: Int = 1) {
        val d = v.doc
        val ref = after.coerceIn(0, max(0, v.sizes.size - 1))
        val (w, h) = v.sizes.getOrElse(ref) { 595f to 842f }
        v.history.touchLayout(d)
        val at = (after + 1).coerceIn(0, d.layout.size)
        for (k in 0 until count.coerceIn(1, 200)) d.layout.add(at + k, PageRef(d.nextId(), -1, 0, w, h, paper))
        v.history.commit(d)
        v.layoutChanged(); v.goToPage(at)
    }

    fun deletePage(v: PageView, p: Int): Boolean {
        val d = v.doc
        if (d.layout.size <= 1 || p !in d.layout.indices) return false
        v.history.touchLayout(d)
        d.removePage(p)
        v.history.commit(d)
        v.layoutChanged(); v.goToPage(p.coerceAtMost(d.layout.size - 1))
        return true
    }

    fun movePage(v: PageView, from: Int, to: Int) {
        val d = v.doc
        if (from !in d.layout.indices) return
        val t = to.coerceIn(0, d.layout.size - 1)
        if (t == from) return
        v.history.touchLayout(d)
        d.layout.add(t, d.layout.removeAt(from))
        v.history.commit(d)
        v.layoutChanged(); v.goToPage(t)
    }

    /** Alle Notizen der Seite entfernen (Rückgängig möglich; vor dem nächsten Speichern wird gesichert). */
    fun clearPage(v: PageView, p: Int): Boolean {
        val d = v.doc; val id = v.pid(p); val pg = d.page(id)
        if (!pg.hasContent) return false
        v.history.touch(d, id)
        d.droppedInk = true
        pg.strokes.clear(); pg.texts.clear(); pg.highlights.clear(); pg.images.clear(); pg.links.clear()
        v.history.commit(d); v.layoutChanged()
        return true
    }

    /** Papier einer eingefügten Seite ändern (PDF-Seiten haben ihr Muster fest in der Datei). */
    fun setPagePaper(v: PageView, p: Int, paper: Paper): Boolean {
        val d = v.doc; val r = d.layout.getOrNull(p) ?: return false
        if (!r.blank) return false
        v.history.touchLayout(d)
        d.layout[p] = PageRef(r.id, r.src, r.rot, r.w, r.h, paper)
        v.history.commit(d); v.layoutChanged()
        return true
    }

    /** Seite um 90° im Uhrzeigersinn drehen – Notizen drehen mit (wie rotatePage der App). */
    fun rotatePage(v: PageView, p: Int): String {
        val d = v.doc
        val r = v.refs.getOrNull(p) ?: return ""
        val id = r.id; val pg = d.page(id)
        val w = v.sizes[p].first; val h = v.sizes[p].second
        val cb = pg.contentBounds()
        if (cb != null && (cb.left < -0.5f || cb.top < -0.5f || cb.right > w + 0.5f || cb.bottom > h + 0.5f))
            return L.t("Seite {0}: Im Rand stehen Notizen – zum Drehen erst in die Seite schieben", p + 1)
        v.history.touchLayout(d); v.history.touch(d, id)
        // Anzeige (x, y) -> gedreht (h - y, x)
        val ns = pg.strokes.map { s ->
            val pts = FloatArray(3 * s.n)
            for (k in 0 until s.n) { pts[3 * k] = h - s.y(k); pts[3 * k + 1] = s.x(k); pts[3 * k + 2] = s.w(k) }
            Stroke(s.tool, s.color, pts, s.n, s.shape, s.fill, s.dash)
        }
        val nt = pg.texts.map { t -> val b = t.bounds(); val cx = h - b.centerY(); val cy = b.centerX(); t.at(cx - b.width() / 2, cy - b.height() / 2) }
        val nh = pg.highlights.map { hl ->
            val q = FloatArray(hl.rects.size); var k = 0
            while (k + 3 < q.size) { val x0 = hl.rects[k]; val y0 = hl.rects[k + 1]; val x1 = hl.rects[k + 2]; val y1 = hl.rects[k + 3]; q[k] = h - y1; q[k + 1] = x0; q[k + 2] = h - y0; q[k + 3] = x1; k += 4 }
            Highlight(q, hl.color, hl.text, hl.kind)
        }
        val nl = pg.links.map { l -> PageLink(h - l.y1, l.x0, h - l.y0, l.x1, l.target, l.label) }
        val ni = pg.images.map { im ->
            val cx = h - (im.y + im.h / 2); val cy = im.x + im.w / 2
            val nx = (cx - im.w / 2).coerceIn(0f, max(0f, h - im.w)); val ny = (cy - im.h / 2).coerceIn(0f, max(0f, w - im.h))
            ImageItem(im.file, nx, ny, im.w, im.h, im.cl, im.ct, im.cr, im.cb)
        }
        pg.strokes.clear(); pg.strokes.addAll(ns); pg.texts.clear(); pg.texts.addAll(nt); pg.highlights.clear(); pg.highlights.addAll(nh)
        pg.links.clear(); pg.links.addAll(nl); pg.images.clear(); pg.images.addAll(ni)
        pg.marginPt = 0f; pg.marginL = 0f; pg.marginT = 0f; pg.marginB = 0f
        d.layout[p] = r.rotated(90)
        v.history.commit(d); v.layoutChanged()
        return ""
    }
}
