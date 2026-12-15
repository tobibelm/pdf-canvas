package de.belm.pdfcanvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import kotlin.math.max

/** Vorschaubild einer Seite samt Notizen (Striche, Markierungen, Texte) – für Bibliothek und „Frühere Fassungen“. */
object NotesThumb {
    /** Seite [idx] aus [file] mit den Notizen aus [docFor] (bekommt die Seitenzahl der PDF), [width] Pixel breit. */
    fun render(file: File, width: Float, idx: Int = 0, docFor: (Int) -> DocState?): Bitmap? {
        // Breite 0 oder kaputte/verschlüsselte PDF: lieber keine Vorschau als ein Absturz
        if (!file.exists() || width < 1f) return null
        return runCatching { renderFile(file, width, idx, docFor) }.getOrNull()
    }

    private fun renderFile(file: File, width: Float, idx: Int, docFor: (Int) -> DocState?): Bitmap? {
        if (!file.exists()) return null
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                val doc = docFor(r.pageCount) ?: return null
                val ref = doc.layout.getOrNull(idx) ?: return null
                val pg = doc.peek(ref.id)
                val (sw, sh) = if (ref.src >= 0) r.openPage(ref.src).use { it.width.toFloat() to it.height.toFloat() } else ref.w to ref.h
                // gedrehte Seite: so breit/hoch wie angezeigt (die Striche liegen schon in gedrehten Koordinaten)
                val turned = ref.src >= 0 && (ref.rot == 90 || ref.rot == 270)
                val pw = if (turned) sh else sw; val ph = if (turned) sw else sh
                val ml = pg?.marginL ?: 0f; val mt = pg?.marginT ?: 0f
                val tw = pw + ml + (pg?.marginPt ?: 0f); val th = ph + mt + (pg?.marginB ?: 0f)
                val s = width / tw
                val bmp = Bitmap.createBitmap(width.toInt(), max(1, (th * s).toInt()), Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                if (ref.src >= 0) r.openPage(ref.src).use { p ->
                    p.render(bmp, null, Matrix().apply {
                        setScale(sw * s / p.width, sh * s / p.height)
                        when (ref.rot) {
                            90 -> { postRotate(90f); postTranslate(sh * s, 0f) }
                            180 -> { postRotate(180f); postTranslate(sw * s, sh * s) }
                            270 -> { postRotate(270f); postTranslate(0f, sw * s) }
                        }
                        postTranslate(ml * s, mt * s)
                    }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                } else drawPaper(Canvas(bmp), ref.paper, RectF(ml * s, mt * s, (ml + pw) * s, (mt + ph) * s), s)
                if (pg != null) {
                    val c = Canvas(bmp)
                    c.translate(ml * s, mt * s); c.scale(s, s)
                    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
                    for (h in pg.highlights) {
                        var k = 0
                        while (k + 3 < h.rects.size) {
                            val x0 = h.rects[k]; val y0 = h.rects[k + 1]; val x1 = h.rects[k + 2]; val y1 = h.rects[k + 3]
                            if (h.kind == Highlight.HL_MARK) { fill.color = (h.color and 0xFFFFFF) or 0x66000000; c.drawRect(x0, y0, x1, y1, fill) }
                            else { fill.color = h.color or 0xFF000000.toInt(); val y = if (h.kind == Highlight.HL_STRIKE) (y0 + y1) / 2 else y1; c.drawRect(x0, y - 0.6f, x1, y + 0.6f, fill) }
                            k += 4
                        }
                    }
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
                    for (st in pg.strokes) {
                        paint.color = if (st.tool == Tool.MARKER) (st.color and 0xFFFFFF) or 0x66000000 else st.color or 0xFF000000.toInt()
                        for (i in 0 until st.n - 1) {
                            if (!st.seg(i)) continue
                            paint.strokeWidth = max((st.w(i) + st.w(i + 1)) / 2, 0.6f / s)
                            c.drawLine(st.x(i), st.y(i), st.x(i + 1), st.y(i + 1), paint)
                        }
                    }
                    // Texte schlicht (erste Zeilen) – für die Vorschau reicht, dass man sie erkennt
                    val tp = Paint(Paint.ANTI_ALIAS_FLAG)
                    for (t in pg.texts) {
                        if (t.kind == TextKind.GRAPH) continue
                        tp.color = t.color or 0xFF000000.toInt(); tp.textSize = t.size
                        t.text.lines().take(8).forEachIndexed { i, line -> c.drawText(line.take(80), t.x, t.y + t.size * (i + 1) * 1.2f, tp) }
                    }
                }
                return bmp
            }
        }
    }

    /** Papier einer eingefügten Seite (Farbe und Muster); [s] = Pixel je Punkt. */
    fun drawPaper(c: Canvas, paper: Paper, r: RectF, s: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = paper.bgColor }
        c.drawRect(r, p)
        // Millimeterpapier: in der Größe bleiben nur die 5-mm-Linien übrig
        val sp = (if (paper.pattern == Pattern.MM) 5 * MM else paper.spacingPt) * s
        if (paper.pattern == Pattern.PLAIN || sp < 3f) return
        p.color = paper.lineColor
        val dots = paper.pattern == Pattern.DOTS
        var y = r.top + sp
        while (y < r.bottom) {
            if (dots) { var x = r.left + sp; while (x < r.right) { c.drawCircle(x, y, 0.8f, p); x += sp } }
            else c.drawLine(r.left, y, r.right, y, p)
            y += sp
        }
        if (paper.pattern == Pattern.GRID || paper.pattern == Pattern.MM) {
            var x = r.left + sp; while (x < r.right) { c.drawLine(x, r.top, x, r.bottom, p); x += sp }
        }
    }
}

/** Was eine frühere Fassung gegenüber jetzt anders hat – je Seite in Worten. */
object VersionDiff {
    class Change(val oldIndex: Int, val text: String)

    private fun sig(p: PageInk?) = if (p == null) "" else buildString {
        // Inhalt vollständig (Lage, Farbe, Form, Rechtecke, Text) – sonst gälten verschobene oder umgefärbte Striche als „gleich“
        for (s in p.strokes) {
            append('s').append(s.tool).append(',').append(s.color).append(',').append(s.shape).append(',').append(s.fill)
                .append(',').append(s.dash).append(',').append(s.n)
            for (i in 0 until 3 * s.n) append(',').append((s.pts[i] * 100).toInt())
            append(';')
        }
        for (t in p.texts) append('t').append(t.kind).append(',').append((t.x * 100).toInt()).append(',').append((t.y * 100).toInt())
            .append(',').append((t.size * 100).toInt()).append(',').append(t.color).append(',').append(t.text.length).append(':').append(t.text).append(';')
        for (h in p.highlights) append('h').append(h.kind).append(',').append(h.color).append(',')
            .append(h.rects.joinToString(",") { (it * 100).toInt().toString() }).append(',').append(h.text.length).append(':').append(h.text).append(';')
        for (im in p.images) append('i').append(im.file).append(',').append((im.x * 100).toInt()).append(',').append((im.y * 100).toInt())
            .append(',').append((im.w * 100).toInt()).append(',').append((im.h * 100).toInt()).append(';')
        for (l in p.links) append('l').append((l.x0 * 100).toInt()).append(',').append((l.y0 * 100).toInt()).append(',')
            .append((l.x1 * 100).toInt()).append(',').append((l.y1 * 100).toInt()).append(',').append(l.target.length).append(':').append(l.target).append(';')
    }

    // one/many: Schlüssel für L.t („1 Strich“ / „{0} Striche“)
    private fun count(n: Int, one: String, many: String) = if (n == 1) L.t(one) else L.t(many, n)

    /** Unterschiede: [old] = frühere Fassung, [cur] = jetzt. Seitennummern wie in der früheren Fassung. */
    fun of(old: DocState, cur: DocState): List<Change> {
        val out = ArrayList<Change>()
        val curIds = cur.layout.map { it.id }.toSet()
        for ((i, ref) in old.layout.withIndex()) {
            val o = old.peek(ref.id); val c = cur.peek(ref.id)
            if (ref.id !in curIds) { out.add(Change(i, L.t("Seite {0}: gibt es jetzt nicht mehr", i + 1))); continue }
            if (sig(o) == sig(c)) continue
            val parts = ArrayList<String>()
            fun diff(a: Int, b: Int, one: String, many: String) {
                if (a > b) parts.add(L.t("{0} mehr", count(a - b, one, many)))
                else if (b > a) parts.add(L.t("{0} weniger", count(b - a, one, many)))
            }
            diff(o?.strokes?.size ?: 0, c?.strokes?.size ?: 0, "1 Strich", "{0} Striche")
            diff(o?.texts?.size ?: 0, c?.texts?.size ?: 0, "1 Text", "{0} Texte")
            diff(o?.highlights?.size ?: 0, c?.highlights?.size ?: 0, "1 Markierung", "{0} Markierungen")
            diff(o?.images?.size ?: 0, c?.images?.size ?: 0, "1 Bild", "{0} Bilder")
            if (parts.isEmpty()) parts.add(L.t("anders"))
            out.add(Change(i, L.t("Seite {0}: {1}", i + 1, parts.joinToString(", "))))
        }
        val added = cur.layout.count { r -> old.layout.none { it.id == r.id } }
        if (added > 0) out.add(Change(-1, if (added == 1) L.t("1 Seite kam später dazu (wäre danach weg)") else L.t("{0} Seiten kamen später dazu (wären danach weg)", added)))
        return out
    }
}

/**
 * Vorschau einer früheren Fassung: das Dokument zeigt sie im Fenster (nur ansehen – schieben, zoomen, blättern), oben eine
 * Leiste mit Zurück und Wiederherstellen. Der jetzige Stand bleibt unberührt (gesichert wird weiter nur er).
 */
internal fun EditorActivity.versionPreview(s: EditorActivity.Session, ts: Long, f: File, label: String, back: () -> Unit, restore: () -> Unit) {
    val pane = panes.firstOrNull { it.s === s } ?: return
    val json = runCatching { f.readText() }.getOrNull()
    val old = json?.let { runCatching { DocState.fromJson(store.parseInk(it), s.renderer.pageCount) }.getOrNull() }
    if (old == null) { toast(L.t("Sicherung nicht lesbar")); return }
    textEdit?.commit?.invoke()
    saveInk(s)
    val v = pane.view
    val page = v.currentPage()
    val changes = VersionDiff.of(old, s.doc)
    val wasHidden = chromeHidden
    hideChrome(true)
    v.clearSelection()
    v.previewOnly = true
    v.setDocument(s.renderer, old, page)
    val d = ui.d
    fun px(x: Float) = (x * d).toInt()
    val banner = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(px(14f), px(8f), px(8f), px(8f))
        background = GradientDrawable().apply { setColor(Ui.PANEL); cornerRadius = 14 * d; setStroke(px(1f), Ui.ACCENT) }
        elevation = 8 * d
    }
    banner.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply { text = L.t("Vorschau: Fassung vom {0}", label); textSize = 15f; setTextColor(Ui.TEXT) })
        addView(TextView(context).apply {
            text = if (changes.isEmpty()) L.t("gleich wie jetzt · nur ansehen") else changes.take(3).joinToString(" · ") { it.text } + (if (changes.size > 3) " · …" else "") + L.t(" · nur ansehen")
            textSize = 12f; setTextColor(Ui.TEXT2); maxLines = 2
        })
    }, LinearLayout.LayoutParams(0, -2, 1f))
    var done = false
    fun end(then: () -> Unit) {
        if (done) return
        done = true
        previewExit = null
        (banner.parent as? android.view.ViewGroup)?.removeView(banner)
        v.previewOnly = false
        // wieder der jetzige Stand (falls das Fenster inzwischen nicht neu geladen wurde)
        if (pane.s === s && v.doc === old) v.setDocument(s.renderer, s.doc, v.currentPage())
        hideChrome(wasHidden)
        then()
    }
    fun btn(t: String, primary: Boolean, f: () -> Unit) = banner.addView(TextView(this).apply {
        text = t; textSize = 14f; gravity = android.view.Gravity.CENTER
        setTextColor(if (primary) Ui.PRIMARY_TEXT else Ui.TEXT)
        background = GradientDrawable().apply { setColor(if (primary) Ui.TEXT else Ui.TILE); cornerRadius = 10 * d; if (!primary) setStroke(px(1f), Ui.LINE) }
        foreground = getDrawable(R.drawable.bar_button)
        setPadding(px(14f), px(9f), px(14f), px(9f))
        setOnClickListener { f() }
    }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8f) })
    btn(L.t("Zurück"), false) { end(back) }
    previewExit = { end(back) }
    btn(L.t("Wiederherstellen"), true) { end(restore) }
    pane.frame.addView(banner, android.widget.FrameLayout.LayoutParams(minOf(px(620f), pane.frame.width - px(24f)), -2,
        android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL).apply { topMargin = px(12f) })
}
