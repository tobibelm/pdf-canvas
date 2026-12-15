package de.belm.pdfcanvas

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Seiten-Manager (Vollbild): alle Seiten als Raster mit Vorschau samt Notizen.
 * Antippen springt zur Seite; „Auswählen“ (oder lange drücken) wählt mehrere zum Drehen/Löschen;
 * lange drücken und ziehen sortiert um; der runde Knopf hängt Seiten an. Rückgängig/Wiederholen oben.
 */
internal class PageManager(
    private val act: EditorActivity,
    private val view: DocumentView,
    private val renderer: PageRenderer,
    private val onChanged: () -> Unit,
    private val onClosed: () -> Unit,
    /** true: steckt im Navigationsfenster (kleiner, ohne eigene Titelleiste); false: Vollbild. */
    private val embedded: Boolean = false,
) {
    private val ui = act.ui
    private val d = ui.d
    private fun px(v: Float) = (v * d).toInt()

    val root = FrameLayout(act)
    private val title = TextView(act)
    private val topBar = LinearLayout(act)
    private lateinit var grid: GridView
    private lateinit var adapter: BaseAdapter

    /** Gewählte Seiten nach Seiten-ID (bleibt beim Umsortieren richtig). */
    private val selected = LinkedHashSet<Int>()
    private var selecting = false
    private var dragFrom = -1
    private var dropTarget = -1
    private var n = view.pageCount
    private var closed = false

    // ---- Vorschaubilder (mit Notizen), nach Seiten-ID zwischengespeichert ----
    private val thumbW = px(if (embedded) 104f else 190f)
    private val tw = thumbW * 2
    private val composed = object : LruCache<Int, Bitmap>(24 shl 20) { override fun sizeOf(key: Int, value: Bitmap) = value.byteCount }
    private val pending = HashSet<Int>()
    private val work = Executors.newSingleThreadExecutor()
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun compose(p: Int, base: Bitmap?): Bitmap? = try {
        val ref = view.pageRef(p)
        val e = view.ext(p)
        val s = tw / e.width()
        val bmp = Bitmap.createBitmap(tw, max(1, (e.height() * s).toInt()), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val page = view.doc?.peek(ref.id)
        val sz = view.sizes[p]
        val pr = RectF(-e.left * s, -e.top * s, (-e.left + sz.width) * s, (-e.top + sz.height) * s)
        if (ref.blank) {
            fill.color = ref.paper.bgColor; c.drawRect(pr, fill)
            // Karo/Linien andeuten
            if (ref.pattern == Pattern.GRID || ref.pattern == Pattern.LINES) {
                fill.color = 0x33808080; fill.strokeWidth = max(1f, s * 0.4f)
                val step = 5f * MM * s * (if (ref.pattern == Pattern.GRID) 1f else 1.4f)
                var y = pr.top + step
                while (y < pr.bottom) { c.drawLine(pr.left, y, pr.right, y, fill); y += step }
                if (ref.pattern == Pattern.GRID) { var x = pr.left + step; while (x < pr.right) { c.drawLine(x, pr.top, x, pr.bottom, fill); x += step } }
            }
        } else if (base != null) {
            val sw = if (base.config == Bitmap.Config.HARDWARE) base.copy(Bitmap.Config.ARGB_8888, false) else base
            val b = if (ref.rot != 0) Bitmap.createBitmap(sw, 0, 0, sw.width, sw.height, Matrix().apply { postRotate(ref.rot.toFloat()) }, true) else sw
            c.drawBitmap(b, null, pr, null)
        }
        if (page != null) {
            c.save(); c.translate(-e.left * s, -e.top * s); c.scale(s, s)
            for (h in page.highlights) {
                fill.style = Paint.Style.FILL
                fill.color = (h.color and 0xFFFFFF) or 0x66000000
                var i = 0
                while (i + 3 < h.rects.size) { c.drawRect(h.rects[i], h.rects[i + 1], h.rects[i + 2], h.rects[i + 3], fill); i += 4 }
            }
            for (st in page.strokes) {
                ink.color = if (st.tool == Tool.MARKER) (st.color and 0xFFFFFF) or 0x66000000 else st.color or 0xFF000000.toInt()
                for (i in 0 until st.n - 1) {
                    if (!st.seg(i)) continue
                    ink.strokeWidth = max((st.w(i) + st.w(i + 1)) / 2, 0.8f / s)
                    c.drawLine(st.x(i), st.y(i), st.x(i + 1), st.y(i + 1), ink)
                }
            }
            c.restore()
        }
        bmp
    } catch (e: Throwable) { android.util.Log.e("PdfCanvas", "Seiten-Vorschau", e); null }

    private fun render(p: Int, id: Int, base: Bitmap?, final: Boolean) {
        runCatching { work.execute {
            val out = if (closed || p >= view.pageCount || view.pid(p) != id) null else compose(p, base)
            handler.post {
                if (final) pending.remove(id)
                if (out != null && !closed) { composed.put(id, out); adapter.notifyDataSetChanged() }
            }
        } }
    }

    private fun load(p: Int, img: ImageView) {
        val id = view.pid(p)
        // E-Ink Schwarz-Weiß: Vorschau in Graustufen wie die Seite selbst
        img.colorFilter = if (Ui.eink && !Ui.einkColor) android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) }) else null
        composed.get(id)?.let { img.setImageBitmap(it); return }
        img.setImageDrawable(null)
        if (!pending.add(id)) return
        val ref = view.pageRef(p)
        val th = if (ref.blank) null else renderer.thumb(ref.src)
        render(p, id, th, final = ref.blank || th != null)
        if (!ref.blank && th == null) renderer.requestThumb(ref.src, tw) { _, b ->
            val q = (0 until view.pageCount).firstOrNull { view.pid(it) == id }
            if (q != null) render(q, id, b, final = true)
        }
    }

    // ---- Oberfläche ----
    private fun icon(res: Int, tint: Int = Ui.TEXT, onClick: () -> Unit) = ImageView(act).apply {
        setImageResource(res); imageTintList = ColorStateList.valueOf(tint)
        val pd = px(11f); setPadding(pd, pd, pd, pd)
        background = act.getDrawable(R.drawable.bar_button)
        setOnClickListener { onClick() }
    }

    private fun selIndices() = (0 until n).filter { view.pid(it) in selected }

    private fun rebuildTopBar() {
        topBar.removeAllViews()
        val canUndo = view.history.canUndo; val canRedo = view.history.canRedo
        fun add(v: View, w: Int = 48) = topBar.addView(v, LinearLayout.LayoutParams(px(w.toFloat()), px(48f)))
        if (selecting) {
            add(icon(R.drawable.ic_close) { exitSelect() })
            title.text = if (selected.isEmpty()) L.t("Seiten wählen") else L.t("{0} gewählt", selected.size)
            topBar.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(8f) })
            topBar.addView(TextView(act).apply {
                text = if (selected.size == n) L.t("Keine") else L.t("Alle"); textSize = 14f; setTextColor(Ui.ACCENT); gravity = Gravity.CENTER
                setPadding(px(14f), 0, px(14f), 0); background = act.getDrawable(R.drawable.bar_button)
                setOnClickListener {
                    if (selected.size == n) selected.clear() else { selected.clear(); for (i in 0 until n) selected.add(view.pid(i)) }
                    refresh()
                }
            }, LinearLayout.LayoutParams(-2, px(48f)))
            val has = selected.isNotEmpty()
            // Drehen (eigenes Symbol – das Wiederholen-Pfeil-Symbol war verwechselbar), als neue PDF, löschen
            add(icon(R.drawable.ic_rotate, if (has) Ui.TEXT else Ui.MUTED) { if (has) rotateSelected() }.apply { contentDescription = L.t("Drehen"); tooltipText = L.t("Drehen") })
            add(icon(R.drawable.ic_export, if (has) Ui.TEXT else Ui.MUTED) { if (has) act.exportPagesDialog(selIndices().toSet()) }.apply { contentDescription = L.t("Als neue PDF"); tooltipText = L.t("Als neue PDF") })
            add(icon(R.drawable.ic_delete, if (has) Ui.NEGATIVE else Ui.MUTED) { if (has) deleteSelected() }.apply { contentDescription = L.t("Löschen"); tooltipText = L.t("Löschen") })
        } else {
            val selectChip = TextView(act).apply {
                text = L.t("Auswählen"); textSize = 14f; setTextColor(Ui.ACCENT); gravity = Gravity.CENTER
                setPadding(px(14f), 0, px(14f), 0); background = act.getDrawable(R.drawable.bar_button)
                setOnClickListener { selecting = true; selected.clear(); refresh() }
            }
            if (embedded) {
                topBar.addView(selectChip, LinearLayout.LayoutParams(-2, px(48f)))
                topBar.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
                add(icon(R.drawable.ic_undo, if (canUndo) Ui.TEXT else Ui.MUTED) { if (view.history.canUndo) { view.undo(); composed.evictAll(); afterEdit() } })
                add(icon(R.drawable.ic_redo, if (canRedo) Ui.TEXT else Ui.MUTED) { if (view.history.canRedo) { view.redo(); composed.evictAll(); afterEdit() } })
            } else {
                add(icon(R.drawable.ic_back) { close() })
                title.text = L.t("Seiten")
                topBar.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(8f) })
                // Vorschaubilder neu (Drehen/Notizen rückgängig gemacht)
                add(icon(R.drawable.ic_undo, if (canUndo) Ui.TEXT else Ui.MUTED) { if (view.history.canUndo) { view.undo(); composed.evictAll(); afterEdit() } })
                add(icon(R.drawable.ic_redo, if (canRedo) Ui.TEXT else Ui.MUTED) { if (view.history.canRedo) { view.redo(); composed.evictAll(); afterEdit() } })
                topBar.addView(selectChip, LinearLayout.LayoutParams(-2, px(48f)))
            }
        }
    }

    private fun refresh() {
        n = view.pageCount
        selected.retainAll((0 until n).map { view.pid(it) }.toSet())
        rebuildTopBar()
        adapter.notifyDataSetChanged()
    }

    private fun afterEdit() { onChanged(); refresh() }

    private fun exitSelect() { selecting = false; selected.clear(); refresh() }

    private fun rotateSelected() {
        // Ablehnungen (z. B. Notizen im Rand) melden statt still nichts zu tun
        val refused = selIndices().mapNotNull { p -> composed.remove(view.pid(p)); view.rotatePage(p).takeUnless { it.isEmpty() || it.endsWith("gedreht") } }
        afterEdit()
        refused.firstOrNull()?.let { act.toast(it, long = true) }
    }

    private fun deleteSelected() {
        val idx = selIndices()
        if (idx.isEmpty()) return
        if (idx.size >= n) { act.toast(L.t("Die letzte Seite kann nicht gelöscht werden")); return }
        ui.confirm(if (idx.size == 1) L.t("Seite {0} löschen?", idx[0] + 1) else L.t("{0} Seiten löschen?", idx.size),
            L.t("Die Seiten fehlen dann in der gespeicherten PDF. Rückgängig geht trotzdem; die Notizen bleiben außerdem unter „Frühere Fassungen“."), L.t("Löschen"), danger = true) {
            for (p in idx.sortedDescending()) view.deletePage(p)
            selected.clear(); selecting = false
            afterEdit()
        }
    }

    private fun addPages() {
        ui.dialog(L.t("Seite hinzufügen")) { c, close ->
            val after = selIndices().lastOrNull() ?: (n - 1)
            ui.label(c, L.t("Nach Seite {0}", after + 1))
            fun add(pattern: Pattern) { close(); view.insertBlank(after, view.basePaper.copy(pattern = pattern)); afterEdit() }
            ui.listRow(c, R.drawable.ic_grid, L.t("Karoseite")) { add(Pattern.GRID) }
            ui.listRow(c, R.drawable.ic_toc, L.t("Linienseite")) { add(Pattern.LINES) }
            ui.listRow(c, R.drawable.ic_file, L.t("Leere Seite")) { add(Pattern.PLAIN) }
        }
    }

    private fun toggle(p: Int) {
        val id = view.pid(p)
        if (!selected.add(id)) selected.remove(id)
        refresh()
    }

    fun build(): View {
        if (!embedded) { root.setBackgroundColor(Ui.BG); root.isClickable = true; root.elevation = 24 * d }
        // Hintergrund-Thread beenden, sobald die Ansicht weg ist (Reiterwechsel, Fenster zu)
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { if (embedded) { closed = true; work.shutdownNow() } }
        })
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        title.apply { textSize = 20f; setTextColor(Ui.TEXT); paint.isFakeBoldText = true }
        topBar.apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(8f), px(8f), px(8f), px(8f)) }
        topBar.setPadding(if (embedded) 0 else px(8f), px(if (embedded) 0f else 8f), px(if (embedded) 0f else 8f), px(if (embedded) 0f else 8f))
        col.addView(topBar, LinearLayout.LayoutParams(-1, px(if (embedded) 52f else 64f)))
        if (!embedded) col.addView(View(act).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams(-1, px(1f)))

        grid = GridView(act).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = thumbW + px(if (embedded) 14f else 24f)
            horizontalSpacing = px(8f)
            verticalSpacing = px(14f)
            stretchMode = GridView.STRETCH_SPACING
            clipToPadding = false
            if (embedded) setPadding(px(4f), px(6f), px(4f), px(84f)) else setPadding(px(16f), px(16f), px(16f), px(110f))
            selector = android.graphics.drawable.ColorDrawable(0)
            isVerticalScrollBarEnabled = false
        }
        val thumbH = (thumbW * 1.41f).toInt()
        adapter = object : BaseAdapter() {
            override fun getCount() = n
            override fun getItem(p: Int) = p
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
                val cell = (cv as? FrameLayout) ?: FrameLayout(act).apply {
                    val frame = FrameLayout(act)
                    frame.addView(ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_CENTER; id = R.id.pm_img },
                        FrameLayout.LayoutParams(-1, -1).apply { setMargins(px(2f), px(2f), px(2f), px(2f)) })
                    frame.addView(View(act).apply { id = R.id.pm_tint }, FrameLayout.LayoutParams(-1, -1))          // Auswahl-Tönung
                    frame.addView(ImageView(act).apply { id = R.id.pm_bookmark; setImageResource(R.drawable.ic_bookmark); imageTintList = ColorStateList.valueOf(Ui.ACCENT) },
                        FrameLayout.LayoutParams(px(20f), px(20f), Gravity.TOP or Gravity.END).apply { setMargins(0, px(6f), px(6f), 0) })
                    frame.addView(TextView(act).apply {                                                   // Nummer als Schild unten
                        id = R.id.pm_num; textSize = if (embedded) 12f else 13f; gravity = Gravity.CENTER; fontFeatureSettings = "tnum"; paint.isFakeBoldText = true
                        setPadding(px(if (embedded) 9f else 12f), px(3f), px(if (embedded) 9f else 12f), px(3f))
                    }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(8f) })
                    frame.addView(TextView(act).apply {                                                   // Kästchen oben links
                        id = R.id.pm_box; textSize = 14f; gravity = Gravity.CENTER; paint.isFakeBoldText = true
                    }, FrameLayout.LayoutParams(px(26f), px(26f), Gravity.TOP or Gravity.START).apply { setMargins(px(8f), px(8f), 0, 0) })
                    id = R.id.pm_frame
                    addView(frame, FrameLayout.LayoutParams(thumbW, thumbH, Gravity.CENTER_HORIZONTAL))
                    layoutParams = AbsListViewLP(thumbW + px(8f), thumbH + px(8f))
                }
                val frame = cell.getChildAt(0) as FrameLayout
                val img = frame.findViewById<ImageView>(R.id.pm_img)
                val tint = frame.findViewById<View>(R.id.pm_tint)
                val bm = frame.findViewById<View>(R.id.pm_bookmark)
                val num = frame.findViewById<TextView>(R.id.pm_num)
                val box = frame.findViewById<TextView>(R.id.pm_box)
                val ref = view.pageRef(p)
                val on = ref.id in selected
                // beim Auswählen nur die Auswahl in der Akzentfarbe – die aktuelle Seite sähe sonst gewählt aus
                val cur = p == view.currentPage() && !selecting
                load(p, img)
                frame.background = GradientDrawable().apply {
                    setColor(Color.WHITE); cornerRadius = 4 * d
                    setStroke(if (on || p == dropTarget) px(3f) else if (cur) px(2f) else px(1f), if (on || p == dropTarget || cur) Ui.ACCENT else Ui.LINE_STRONG)
                }
                frame.elevation = 3 * d
                tint.background = GradientDrawable().apply { setColor((Ui.ACCENT and 0xFFFFFF) or 0x40000000); cornerRadius = 4 * d }
                tint.visibility = if (on) View.VISIBLE else View.GONE
                bm.visibility = if (view.doc?.bookmarks?.containsKey(ref.id) == true) View.VISIBLE else View.GONE
                num.text = "${p + 1}"
                num.setTextColor(if (cur) Ui.onAccent() else Ui.TEXT)
                num.background = GradientDrawable().apply { setColor(if (cur) Ui.ACCENT else (Ui.PANEL and 0xFFFFFF) or 0xE6000000.toInt()); cornerRadius = 8 * d }
                box.visibility = if (selecting) View.VISIBLE else View.GONE
                box.text = if (on) "✓" else ""
                box.setTextColor(if (on) Ui.onAccent() else Ui.ACCENT_TEXT)
                box.background = GradientDrawable().apply {
                    cornerRadius = 6 * d
                    if (on) setColor(Ui.ACCENT) else { setColor(0xCCFFFFFF.toInt()); setStroke(px(2f), Ui.ACCENT) }
                }
                val draggingGroup = dragFrom in 0 until n && view.pid(dragFrom) in selected && selected.size > 1
                cell.alpha = if (p == dragFrom || (draggingGroup && on)) 0.35f else 1f
                return cell
            }
        }
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, p, _ ->
            if (selecting) toggle(p) else { view.goToPage(p); close() }
        }
        // Lange drücken: aufnehmen und ziehen (Reihenfolge); ohne Ziehen loslassen = Seite auswählen
        var scrollDir = 0
        val autoScroll = object : Runnable {
            override fun run() {
                if (dragFrom < 0 || scrollDir == 0) return
                grid.smoothScrollBy(scrollDir * px(30f), 30)
                grid.postDelayed(this, 30)
            }
        }
        grid.setOnItemLongClickListener { _, v, p, _ ->
            dragFrom = p; dropTarget = p
            adapter.notifyDataSetChanged()
            // mehrere gewählt: das gezogene Bild trägt die Anzahl
            val count = if (view.pid(p) in selected && selected.size > 1) selected.size else 1
            val shadow = if (count == 1) View.DragShadowBuilder(v) else object : View.DragShadowBuilder(v) {
                override fun onDrawShadow(c: android.graphics.Canvas) {
                    super.onDrawShadow(c)
                    val r = 18 * d
                    val cx = c.width - r - 4 * d; val cy = r + 4 * d
                    c.drawCircle(cx, cy, r, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ACCENT })
                    val tp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = Ui.PRIMARY_TEXT; textSize = 16 * d; isFakeBoldText = true; textAlign = android.graphics.Paint.Align.CENTER
                    }
                    c.drawText("$count", cx, cy - (tp.descent() + tp.ascent()) / 2, tp)
                }
            }
            v.startDragAndDrop(android.content.ClipData.newPlainText("page", "$p"), shadow, null, 0)
            true
        }
        grid.setOnDragListener { _, e ->
            when (e.action) {
                DragEvent.ACTION_DRAG_LOCATION -> {
                    val edge = px(90f)
                    val dir = if (e.y < edge) -1 else if (e.y > grid.height - edge) 1 else 0
                    if (dir != scrollDir) {
                        scrollDir = dir
                        grid.removeCallbacks(autoScroll)   // sonst laufen zwei Ketten und scrollen doppelt so schnell
                        if (dir != 0) grid.post(autoScroll)
                    }
                    val t = grid.pointToPosition(e.x.toInt(), e.y.toInt())
                    if (t in 0 until n && t != dropTarget) { dropTarget = t; adapter.notifyDataSetChanged() }
                    true
                }
                DragEvent.ACTION_DROP -> {
                    val from = dragFrom; val t = dropTarget
                    scrollDir = 0; grid.removeCallbacks(autoScroll); dragFrom = -1; dropTarget = -1
                    // mehrere gewählt und eine davon gezogen: alle gewählten gemeinsam verschieben
                    val group = if (from in 0 until n && view.pid(from) in selected && selected.size > 1) selIndices() else null
                    if (group != null && t in 0 until n && t !in group) { view.movePages(group, t); afterEdit() }
                    else if (group != null) adapter.notifyDataSetChanged()
                    else if (from in 0 until n && t in 0 until n && t != from) { view.movePage(from, t); afterEdit() }
                    else if (from in 0 until n) { selecting = true; selected.add(view.pid(from)); refresh() }
                    else adapter.notifyDataSetChanged()
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    scrollDir = 0; grid.removeCallbacks(autoScroll)
                    if (dragFrom >= 0) { dragFrom = -1; dropTarget = -1; adapter.notifyDataSetChanged() }
                    true
                }
                else -> true
            }
        }
        col.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        // runder Knopf unten rechts: Seite hinzufügen
        val fab = ImageView(act).apply {
            setImageResource(R.drawable.ic_add); imageTintList = ColorStateList.valueOf(Ui.PRIMARY_TEXT)
            val pd = px(if (embedded) 14f else 18f); setPadding(pd, pd, pd, pd)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.ACCENT) }
            elevation = 8 * d
            setOnClickListener { addPages() }
        }
        val fs = px(if (embedded) 52f else 64f)
        root.addView(fab, FrameLayout.LayoutParams(fs, fs, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(if (embedded) 12f else 24f), px(if (embedded) 12f else 24f)) })

        rebuildTopBar()
        val cur = view.currentPage()
        grid.post { grid.setSelection(cur) }
        return root
    }

    /** Zurück: erst die Auswahl beenden, dann schließen. true = verbraucht. */
    fun onBack(): Boolean {
        if (selecting) { exitSelect(); return true }
        close(); return true
    }

    fun close() {
        if (closed) return
        closed = true
        work.shutdownNow()
        if (!embedded) (root.parent as? ViewGroup)?.removeView(root)
        onClosed()
    }

    private class AbsListViewLP(w: Int, h: Int) : android.widget.AbsListView.LayoutParams(w, h)
}
