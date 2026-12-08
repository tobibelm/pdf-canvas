package de.belm.pdfcanvas

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import de.belm.pdfcanvas.EditorActivity.Companion.NOTEBOOK_PAPER
import de.belm.pdfcanvas.EditorActivity.Companion.REQ_CAMERA
import de.belm.pdfcanvas.EditorActivity.Companion.REQ_IMAGE
import de.belm.pdfcanvas.EditorActivity.Companion.REQ_OPEN
import de.belm.pdfcanvas.EditorActivity.Companion.REQ_TEMPLATE
import de.belm.pdfcanvas.EditorActivity.Pane
import java.io.File
import kotlin.math.roundToInt

// EditorActivity: Menüs und Dialoge – Übersicht, Tabs, Dokument-Menü, Seiten, Einstellungen, Rand & Papier.

internal fun EditorActivity.showNav(tab: Int) {
    val s = active.s ?: return
    popup?.dismiss()
    val w = ((root.width / ui.d) * 0.9f).coerceAtMost(460f).toInt()
    val panel = NavPanel(this, active.view, s.renderer, s.index,
        onChanged = { inkChanged(s); updateLabel(active) }, close = { popup?.dismiss() }, toast = { toast(it) },
        initialQuery = searchQuery,
        onSearchHit = { q, hits, idx -> startSearchNav(q, hits, idx) })
    val v = panel.build(w, (root.height * 0.92f).toInt(), tab)
    popup = bar.showPopupBelow(menuPane().label, v, cover = true)
    // Suche: Tastatur schiebt die Trefferliste hoch statt sie zu verdecken
    popup?.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
}

internal fun EditorActivity.showTabs(anchor: View) {
    popup?.dismiss()
    val card = ui.card(400)
    ui.header(card, "Tabs")
    for (sha in tabs.toList()) {
        val inPane = panes.indexOfFirst { it.s?.sha == sha }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * ui.d).toInt(), (10 * ui.d).toInt(), 0, (10 * ui.d).toInt())
            background = if (inPane >= 0 && panes[inPane] === active) GradientDrawable().apply { setColor(Ui.RAISED); cornerRadius = 8 * ui.d }
            else getDrawable(R.drawable.bar_button)
            setOnClickListener { popup?.dismiss(); if (inPane >= 0) activate(panes[inPane]) else open(active, sha = sha) }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply { text = nameOf(sha).removeSuffix(".pdf"); textSize = 15f; setTextColor(Ui.TEXT); maxLines = 1 })
        val where = when {
            inPane < 0 -> null
            panes.size == 1 -> "geöffnet"
            else -> if (panesRow.orientation == LinearLayout.HORIZONTAL) (if (inPane == 0) "links" else "rechts") else (if (inPane == 0) "oben" else "unten")
        }
        val nc = Nextcloud.link(this, sha)?.let { l -> Nextcloud.accountName(this, l.acc).let { n -> if (where == null) n else " · $n" } } ?: ""
        if (where != null || nc.isNotEmpty()) texts.addView(TextView(this).apply { text = (where ?: "") + nc; textSize = 12f; setTextColor(Ui.MUTED) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_close); imageTintList = ColorStateList.valueOf(Ui.TEXT2)
            val p = (8 * ui.d).toInt(); setPadding(p, p, p, p)
            background = getDrawable(R.drawable.bar_button)
            setOnClickListener { closeTab(sha); popup?.dismiss(); showTabs(anchor) }
        }, LinearLayout.LayoutParams((40 * ui.d).toInt(), (40 * ui.d).toInt()))
        card.addView(row)
    }
    ui.divider(card)
    ui.tiles(card, listOf(
        Triple(R.drawable.ic_add, "PDF öffnen") { popup?.dismiss(); pendingPane = active; pendingRemoveOnCancel = false; startActivityForResult(openIntent(), REQ_OPEN) },
        Triple(R.drawable.ic_toc, "Bibliothek") { popup?.dismiss(); chooseDocFor(active) },
        if (panes.size == 1) Triple(R.drawable.ic_split, "Splitscreen") { popup?.dismiss(); openSplit() }
        else Triple(R.drawable.ic_close, "Splitscreen schließen") { popup?.dismiss(); closeSplit(active) },
    ))
    popup = bar.showPopupBelow(anchor, PanelHost(this).apply { show(card) }, cover = true)
}

/** Alle Werkzeuge für das geöffnete Dokument an einer Stelle. */
internal fun EditorActivity.showPdfTools(s: EditorActivity.Session) {
    popup?.dismiss()
    val v = active.view
    val card = ui.card(420)
    ui.header(card, "PDF-Werkzeuge", sub = s.name.removeSuffix(".pdf"))
    val runner = PdfToolsUi(this, ui, store, io, { toast(it) }, { }) { name, file -> saveFileAs(name, file) }
    ui.listRow(card, R.drawable.ic_note, "Eigenschaften", "Metadaten: Titel, Autor …") { popup?.dismiss(); showProperties(s) }
    fun fromDoc(t: PdfTool) {
        popup?.dismiss()
        val pane = panes.firstOrNull { it.s === s } ?: active
        val snap = s.doc.snapshot()
        pane.setLoading(true)
        io.execute {
            val r = runCatching { exportTemp(s.sha, snap) }
            main.post {
                pane.setLoading(false)
                if (isDestroyed) { r.getOrNull()?.delete(); return@post }
                r.onSuccess { f -> runner.run(t, f, s.name.removeSuffix(".pdf"), deleteSrc = true) }
                    .onFailure { toast("Fehlgeschlagen: ${it.deutsch()}", long = true) }
            }
        }
    }
    ui.toolSection(card, "Seiten gestalten", PAGE_TOOLS.map { t -> Triple(t.icon, t.short) { fromDoc(t) } })
    // Metadaten stehen hier schon unter „Eigenschaften“ (ändern direkt in dieser PDF)
    ui.toolSection(card, "Schutz und Datei", FILE_TOOLS.filter { it != PdfTool.META_CLEAR }.map { t -> Triple(t.icon, t.short) { fromDoc(t) } })
    ui.toolSection(card, "Inhalt", EDIT_TOOLS.map { t -> Triple(t.icon, t.short) { fromDoc(t) } })
    ui.hint(card, "Die Werkzeuge legen eine Kopie mit deinen Notizen an – das Original bleibt, wie es ist. Die geschützte Kopie speicherst du, wo du willst; alle anderen kommen in die Bibliothek. Zusammenfügen, Aufteilen und Komprimieren: in der Bibliothek über das Koffer-Symbol.")
    popup = bar.showPopupBelow(menuPane().label, PanelHost(this).apply { show(card) }, cover = true)
}

/** Dokument-Eigenschaften der PDF ansehen und ändern (wird beim nächsten Speichern/Export hineingeschrieben). */
internal fun EditorActivity.showProperties(s: EditorActivity.Session) {
    val pd = ui.busy("Lese Eigenschaften …")
    s.index.loadInfo { info ->
        pd.dismiss()
        val m = s.doc.meta
        fun cur(k: String) = m?.get(k) ?: info[k].orEmpty()
        ui.dialog("Eigenschaften", sub = s.name.removeSuffix(".pdf")) { c, close ->
            val title = ui.field(c, "Titel", cur("title"))
            val author = ui.field(c, "Autor", cur("author"))
            val subject = ui.field(c, "Thema", cur("subject"))
            val keywords = ui.field(c, "Stichwörter", cur("keywords"), "durch Komma trennen")
            val facts = listOfNotNull(
                info["pages"]?.let { "${s.doc.layout.size} Seiten" },
                info["creator"]?.takeIf { it.isNotBlank() }?.let { "Erstellt mit $it" },
                info["producer"]?.takeIf { it.isNotBlank() && it != info["creator"] }?.let { "PDF von $it" },
            )
            if (facts.isNotEmpty()) ui.hint(c, facts.joinToString("  ·  "))
            ui.button(c, "Alle leeren") { title.setText(""); author.setText(""); subject.setText(""); keywords.setText("") }
            ui.button(c, "Übernehmen", primary = true) {
                val now = mapOf("title" to title.text.toString().trim(), "author" to author.text.toString().trim(),
                    "subject" to subject.text.toString().trim(), "keywords" to keywords.text.toString().trim())
                val old = mapOf("title" to cur("title"), "author" to cur("author"), "subject" to cur("subject"), "keywords" to cur("keywords"))
                close()
                if (now != old || m != null) {
                    s.doc.meta = now
                    inkChanged(s); updateLabel(active)
                    toast("Eigenschaften gemerkt – sie stehen nach dem Speichern in der PDF", long = true)
                }
            }
        }
    }
}

internal fun EditorActivity.closeTab(sha: String) {
    val pane = panes.firstOrNull { it.s?.sha == sha }
    if (pane != null) {
        val other = tabs.firstOrNull { it != sha && panes.none { p -> p.s?.sha == it } }
        when {
            panes.size > 1 -> closeSplit(pane)
            other != null -> open(pane, sha = other)
            else -> { toast("Das letzte offene Dokument – zum Schließen „Zurück“", long = true); return }
        }
    }
    tabs.remove(sha); saveTabs()
    panes.forEach { updateLabel(it) }
}

internal fun EditorActivity.hideCalc() {
    calcWin?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
    calcWin = null
    updateToolUi()
}

internal fun EditorActivity.hideGraph() {
    graphWin?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
    graphWin = null
    updateToolUi()
}

/**
 * Schwebendes Fenster (Rechner, Graph): an der Titelleiste verschieben, an der Ecke unten rechts die Größe ändern,
 * Höhe folgt dem Inhalt. [header] füllt die Titelleiste, [content] baut den Inhalt für eine Breite in px.
 */
internal fun EditorActivity.floatingWindow(
    key: String, defW: Float, header: (LinearLayout) -> Unit, content: (Int) -> View, onClose: () -> Unit,
    shrink: () -> Boolean = { false }, grow: () -> Unit = {}, bg: Int = Ui.PANEL,
): View {
    val d = ui.d
    fun px(v: Float) = (v * d).toInt()
    val rw = root.width; val rh = root.height
    val minW = minOf(px(300f), rw - px(16f)); val minH = minOf(px(240f), rh - px(16f))
    val g = prefs.getString(key, null)?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 4 }
    var w = ((g?.get(2) ?: defW) * d).toInt().coerceIn(minW, rw - px(16f))
    var h = ((g?.get(3) ?: 600f) * d).toInt().coerceIn(minH, rh - px(16f))
    var x = (g?.get(0)?.times(d)?.toInt() ?: ((rw - w) / 2)).coerceIn(0, maxOf(0, rw - w))
    var y = (g?.get(1)?.times(d)?.toInt() ?: px(72f)).coerceIn(0, maxOf(0, rh - h))
    val win = FrameLayout(this).apply {
        background = GradientDrawable().apply { setColor(bg); cornerRadius = 16 * d; setStroke(px(1f), Ui.LINE) }
        clipToOutline = true; elevation = 12 * d
    }
    lateinit var lp: FrameLayout.LayoutParams
    // gemerkte Lage [x]/[y]/[h] bleibt; bei offener Tastatur (Fläche kleiner) nur angezeigt höher und notfalls kürzer
    fun apply() {
        val avail = root.height.takeIf { it > 0 } ?: rh
        val vy = y.coerceAtMost(maxOf(0, avail - h - px(8f)))
        lp.width = w; lp.height = minOf(h, avail - vy - px(8f)).coerceAtLeast(px(120f)); lp.leftMargin = x; lp.topMargin = vy
        win.layoutParams = lp
    }
    fun save() { prefs.edit().putString(key, "${x / d},${y / d},${w / d},${h / d}").apply() }
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    // Titelleiste = Griff zum Verschieben
    val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(14f), 0, px(6f), 0) }
    bar.addView(android.widget.ImageView(this).apply {
        setImageResource(R.drawable.ic_grip); imageTintList = android.content.res.ColorStateList.valueOf(Ui.MUTED)
    }, LinearLayout.LayoutParams(px(18f), px(18f)))
    val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(6f), 0, 0, 0) }
    header(head)
    bar.addView(head, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    bar.addView(android.widget.ImageView(this).apply {
        setImageResource(R.drawable.ic_close); imageTintList = android.content.res.ColorStateList.valueOf(Ui.TEXT)
        val p = px(10f); setPadding(p, p, p, p); background = getDrawable(R.drawable.bar_button)
        setOnClickListener { onClose() }
    }, LinearLayout.LayoutParams(px(44f), px(44f)))
    var gx = 0f; var gy = 0f
    bar.setOnTouchListener { _, e ->
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { gx = e.rawX - x; gy = e.rawY - y; true }
            android.view.MotionEvent.ACTION_MOVE -> {
                x = (e.rawX - gx).toInt().coerceIn(0, maxOf(0, root.width - w)); y = (e.rawY - gy).toInt().coerceIn(0, maxOf(0, root.height - h)); apply(); true
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { save(); true }
            else -> true
        }
    }
    col.addView(bar, LinearLayout.LayoutParams(-1, px(44f)))
    val body = content(w)
    // Höhe an den Inhalt anpassen: nie höher als nötig, höchstens der Bildschirm
    fun fit() {
        val inner = (body as? android.view.ViewGroup)?.getChildAt(0) ?: return
        inner.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val need = inner.measuredHeight + px(44f) + px(4f)
        if (need > rh - px(16f) && shrink()) { body.post { fit() }; return }
        h = need.coerceIn(minH, rh - px(16f))
        // an der vollen Fläche messen, nicht an der durch die Tastatur verkleinerten – sonst käme es danach nicht zurück
        y = y.coerceIn(0, maxOf(0, maxOf(rh, root.height) - h))
        apply()
    }
    val onLayout = object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
        var lastH = -1
        override fun onGlobalLayout() {
            val inner = (body as? android.view.ViewGroup)?.getChildAt(0) ?: return
            if (inner.height != lastH) { lastH = inner.height; body.post { fit() } }
        }
    }
    // erst am Fenster anmelden und beim Schließen wieder abmelden – sonst bleibt bei jedem Öffnen ein Zuhörer samt Fenster hängen
    body.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { v.viewTreeObserver.addOnGlobalLayoutListener(onLayout) }
        override fun onViewDetachedFromWindow(v: View) { v.viewTreeObserver.removeOnGlobalLayoutListener(onLayout) }
    })
    body.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
    col.addView(body)
    win.addView(col, FrameLayout.LayoutParams(-1, -1))
    // Ecke unten rechts: Größe ändern
    val grab = object : View(this) {
        private val pt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Ui.MUTED; strokeWidth = 2f * d; strokeCap = android.graphics.Paint.Cap.ROUND
        }
        override fun onDraw(c: android.graphics.Canvas) {
            val sz = width.toFloat(); val m = 7f * d
            for (k in 1..3) { val o = k * 5f * d; c.drawLine(sz - m, sz - m - o, sz - m - o, sz - m, pt) }
        }
    }
    var sx = 0f; var sy = 0f; var sw = 0; var sh = 0
    grab.setOnTouchListener { _, e ->
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; sw = w; sh = h; true }
            android.view.MotionEvent.ACTION_MOVE -> {
                w = (sw + (e.rawX - sx)).toInt().coerceIn(minW, maxOf(minW, root.width - x))
                h = (sh + (e.rawY - sy)).toInt().coerceIn(minH, maxOf(minH, root.height - y)); apply(); true
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { grow(); body.post { fit(); save() }; true }
            else -> true
        }
    }
    win.addView(grab, FrameLayout.LayoutParams(px(32f), px(32f), Gravity.BOTTOM or Gravity.END))
    lp = FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.START)
    apply()
    // Tastatur auf (Fläche wird kleiner): Fenster nach oben rücken und notfalls kürzen (Inhalt scrollt), statt dass der
    // untere Teil unter der Tastatur liegt; Tastatur zu: wieder an die gemerkte Stelle und Größe
    val keyboardFit = View.OnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
        if (b - t != ob - ot) win.post { if (win.parent != null) apply() }
    }
    win.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { root.addOnLayoutChangeListener(keyboardFit) }
        override fun onViewDetachedFromWindow(v: View) { root.removeOnLayoutChangeListener(keyboardFit) }
    })
    root.addView(win, lp)
    return win
}

/** Rechner öffnen und [expr] schon eintragen (erkannte Handschrift). */
internal fun EditorActivity.showCalcWith(expr: String) {
    if (calcWin != null) hideCalc()
    showCalc(root, expr)
}

/** Rechner als schwebendes Fenster. */
internal fun EditorActivity.showCalc(anchor: View, preset: String? = null) {
    popup?.dismiss()
    if (calcWin != null) { hideCalc(); return }
    val d = ui.d
    val panel = CalcPanel(this, calc, onInsert = { f ->
        val p = active.view.addTextCentered(TextBox(0f, 0f, cfg.textSizePt, cfg.text.color, f, TextKind.FORMULA))
        toast("Auf Seite ${p + 1} eingefügt – mit „Auswahl“ verschieben", long = true)
    }, close = { hideCalc() })
    if (preset != null) panel.preset(preset)
    panel.maxHeight = root.height - (64 * d).toInt()
    calcWin = floatingWindow("calcGeom", 460f,
        // Reiter (Rechnen · Konstanten · Umrechnen) direkt in der Titelleiste: spart eine Zeile
        header = { head -> panel.tabHost = head },
        content = { w -> panel.build(w, flexible = true) },
        onClose = { hideCalc() }, shrink = { panel.shrink() }, grow = { panel.grow() },
        // hell: leichtes Grau statt Weiß (die Tasten heben sich so besser ab)
        bg = if (Ui.dark) Ui.PANEL else 0xFFE9ECF2.toInt())
    updateToolUi()
}

/**
 * Graph-Werkzeug als schwebendes Fenster. [edit]: vorhandenes Graph-Objekt auf Seite [page] bearbeiten
 * („Übernehmen“ ersetzt es); sonst „Auf Seite“ setzt ein neues.
 */
internal fun EditorActivity.showGraph(edit: TextBox? = null, page: Int = -1, preset: GraphSpec? = null) {
    popup?.dismiss()
    if (graphWin != null) { hideGraph(); if (edit == null && preset == null) return }
    val pane = active
    val panel = GraphPanel(this, calc.vars, edit?.let { GraphSpec.of(it.text) } ?: preset, isEdit = edit != null) { spec ->
        val json = spec.toJson()
        if (edit != null && page >= 0) {
            pane.view.updateText(page, edit, json, edit.size, edit.color)
            hideGraph()
            toast("Graph geändert")
        } else {
            val p = pane.view.addTextCentered(TextBox(0f, 0f, 12f, 0xFF1A1A1A.toInt(), json, TextKind.GRAPH))
            toast("Graph auf Seite ${p + 1} – doppelt antippen zum Bearbeiten, mit der Auswahl verschieben oder größer ziehen", long = true)
        }
    }
    graphWin = floatingWindow("graphGeom", 520f,
        header = { head -> head.addView(TextView(this).apply { text = if (edit != null) "Graph bearbeiten" else "Graph"; textSize = 16f; setTextColor(Ui.TEXT) }) },
        content = { w -> panel.build(w) },
        onClose = { hideGraph() })
    updateToolUi()
}

/** Graph mit der Funktion [f] öffnen (erkannte Handschrift); „Auf Seite“ setzt ihn wie gewohnt ein. */
internal fun EditorActivity.showGraphWith(f: String) {
    showGraph(preset = GraphSpec(listOf(GraphFn(f, 0xFF1E88E5.toInt())), -10.0, 10.0, -6.0, 6.0, BooleanArray(4) { it != 2 }, calc.angleDeg))
}

/** Dokument-Menü hinter der Pille: Navigation, Fenster, Speichern & Export, Einstellungen. */
internal fun EditorActivity.showDocMenu() {
    val s = active.s ?: return
    // erst das Textfeld abschließen: sonst lag das Menü halb hinter der Tastatur und blieb abgeschnitten
    textEdit?.commit?.invoke()
    popup?.dismiss()
    val v = active.view
    val card = ui.card(380)
    val sub = "Seite ${v.currentPage() + 1} von ${v.pageCount}" + (saveStatus(s)?.let { " · ${it.first}" } ?: "")
    ui.header(card, s.name.removeSuffix(".pdf"), sub = sub, onSettings = { popup?.dismiss(); showSettings() })
    ui.listRow(card, R.drawable.ic_back, "Zurück zur Bibliothek") { popup?.dismiss(); toLibrary = true; close() }
    ui.divider(card)
    ui.tiles(card, listOf(
        Triple(R.drawable.ic_toc, "Inhalt") { showNav(0) },
        Triple(R.drawable.ic_search, "Suche") { showNav(1) },
        Triple(R.drawable.ic_pages, "Seiten") { showNav(2) },
        Triple(R.drawable.ic_bookmark, "Lesezeichen") { showNav(3) },
    ))
    ui.button(card, if (s.doc.canvas) "Leinwand exportieren …" else "Als PDF speichern", primary = true) { popup?.dismiss(); saveClicked(false) }
    ui.divider(card)
    ui.listRow(card, R.drawable.ic_speaker, if (speaking()) "Vorlesen stoppen" else "Seite vorlesen", "Seite ${v.currentPage() + 1}") {
        popup?.dismiss()
        if (speaking()) stopSpeaking() else {
            val first = v.currentPage()
            val t = v.pageReadText(first)
            if (t == null) toast("Der Text dieser Seite wird noch gelesen – gleich nochmal")
            else {
                var page = first
                // Seite für Seite weiter oder zurück (leere Seiten werden übersprungen, höchstens 5 in Folge)
                speak(t) { dir, cb ->
                    fun fetch(skipped: Int) {
                        val target = page + dir
                        if (target < 0 || target >= v.pageCount || skipped > 5) { cb(null); return }
                        page = target
                        v.goToPage(page)
                        var done = false
                        fun finish(txt: String?) {
                            if (done) return
                            done = true
                            if (txt.isNullOrBlank()) fetch(skipped + 1) else cb(txt)
                        }
                        val r = v.pageChars(page, quiet = true) { finish(v.pageReadText(page)) }
                        if (r != null) finish(v.pageReadText(page)) else main.postDelayed({ finish(null) }, 1500)
                    }
                    fetch(0)
                }
            }
        }
    }
    ui.listRow(card, R.drawable.ic_tabs, "Tabs", if (tabs.size > 1) "${tabs.size}" else null) { showTabs(menuPane().label) }
    ui.listRow(card, R.drawable.ic_split, if (panes.size > 1) "Splitscreen schließen" else "Splitscreen") {
        popup?.dismiss(); if (panes.size > 1) closeSplit(active) else openSplit()
    }
    ui.listRow(card, R.drawable.ic_export, "Exportieren …") { popup?.dismiss(); showExportMenu() }
    if (store.versions(s.sha).isNotEmpty()) ui.listRow(card, R.drawable.ic_undo, "Frühere Fassungen …", "${store.versions(s.sha).size} Sicherungen") { popup?.dismiss(); showVersions(s) }
    ui.listRow(card, R.drawable.ic_tools, "PDF-Werkzeuge …", "Schützen, Seitenzahlen …") { popup?.dismiss(); showPdfTools(s) }
    // nur anbieten, wenn es ein Konto gibt und die PDF nicht schon über die Nextcloud-App synchronisiert wird (sonst doppelt)
    val inNcApp = target(s.sha)?.authority?.contains("nextcloud", ignoreCase = true) == true
    if (Nextcloud.link(this, s.sha) == null && Nextcloud.anyConfig(this) && !inNcApp) ui.listRow(card, R.drawable.ic_cloud, "Per WebDAV hochladen") {
        popup?.dismiss(); uploadToNextcloud(s)
    }
    Nextcloud.link(this, s.sha)?.let { l ->
        val meta = when {
            Nextcloud.config(this, l.acc) == null -> "abgemeldet"
            l.mode == Nextcloud.Mode.ORIGINAL -> "Original überschreiben"
            l.mode == Nextcloud.Mode.COPY -> "Kopie daneben"
            else -> "noch nicht gespeichert"
        }
        ui.listRow(card, R.drawable.ic_cloud, Nextcloud.accountName(this, l.acc), meta) {
            popup?.dismiss()
            if (Nextcloud.config(this, l.acc) != null) askWhere(s) else toast("Erst in der Bibliothek unter „WebDAV“ anmelden", long = true)
        }
    }
    ui.divider(card)
    val notebook = v.isNotebook || s.patternOnly
    if (notebook || v.hasBlankPages) ui.listRow(card, R.drawable.ic_paper, if (notebook) "Papier dieser PDF" else "Papier leerer Seiten") {
        popup?.dismiss(); notebookPaperDialog()
    }
    // Seitenfarbe nur für diese PDF (im Splitscreen z. B. Skript hell, Mitschrift dunkel) – wird pro Datei gemerkt;
    // „Standard“ = wie unter Einstellungen → Ansicht für alle PDFs eingestellt
    val paperModes = listOf<String?>(null, "light", "dark")
    ui.label(card, "Seiten dieser PDF")
    ui.segmented(card, listOf("Wie Einstellung", "Hell", "Dunkel"), paperModes.indexOf(docPaper(s.sha)).coerceAtLeast(0)) { i ->
        setDocPaper(s.sha, paperModes[i])
    }
    popup = bar.showPopupBelow(menuPane().label, PanelHost(this).apply { show(card) }, cover = true)
}

/** Alles zum Herausgeben des Dokuments an einer Stelle – aufgebaut wie die PDF-Werkzeuge (Kacheln in Abschnitten). */
internal fun EditorActivity.showExportMenu() {
    val s = active.s ?: return
    popup?.dismiss()
    if (s.doc.canvas) { canvasExportDialog(); return }
    val card = ui.card(420)
    ui.header(card, "Exportieren", sub = s.name.removeSuffix(".pdf"))
    fun go(f: () -> Unit): () -> Unit = { popup?.dismiss(); f() }
    ui.toolSection(card, "PDF", listOf(
        Triple(R.drawable.ic_c_saveas, "Speichern unter", go { saveClicked(true) }),
        Triple(R.drawable.ic_c_share, "PDF teilen / exportieren", go { exportPagesDialog() }),
        Triple(R.drawable.ic_c_print, "Drucken", go { printPdf() }),
    ))
    ui.toolSection(card, "Bilder", listOf(
        Triple(R.drawable.ic_c_image, "Diese Seite (PNG)", go {
            ui.dialog("Diese Seite als Bild", sub = "Seite ${active.view.currentPage() + 1}, PNG", width = 340) { c, close ->
                shareOrSave(c) { share -> close(); exportPng(share) }
            }
        }),
        Triple(R.drawable.ic_c_images, "Seiten als Bilder", go { exportAsDialog(kind = 0) }),
    ))
    ui.toolSection(card, "Dokument", listOf(
        Triple(R.drawable.ic_c_word, "Word", go { exportAsDialog(kind = 1, doc = 0) }),
        Triple(R.drawable.ic_c_odt, "OpenDocument", go { exportAsDialog(kind = 1, doc = 1) }),
        Triple(R.drawable.ic_c_web, "Webseite", go { exportAsDialog(kind = 1, doc = 2) }),
        Triple(R.drawable.ic_c_txt, "Nur Text", go { exportAsDialog(kind = 1, doc = 3) }),
        Triple(R.drawable.ic_c_txt, "Notizen (Markdown)", go { exportMarkdown() }),
    ))
    popup = bar.showPopupBelow(menuPane().label, PanelHost(this).apply { show(card) }, cover = true)
}

/**
 * Neue Seite nach der aktuellen: Format (wie diese Seite, A4/A5) und Papier (Muster oder eigene Vorlage).
 * [pick]: gerade hinzugefügte Vorlage gleich auswählen.
 */
internal fun EditorActivity.newPageDialog(after: Int? = null, pick: String? = null) {
    val v = active.view
    lateinit var format: () -> Pair<String?, Boolean>
    // Heft mit eigenem Papier: das nehmen; sonst das Standard-Papier (auch wenn es leer ist) und die zuletzt gewählte Vorlage
    val own = active.s?.doc?.paper
    val start = own ?: v.defaultPaper.copy(template = prefs.getString("newPageTpl", null))
    lateinit var picker: PaperPicker
    ui.dialog("Neue Seite") { c, close ->
        ui.label(c, "Format")
        format = ui.sizePicker(c, prefs.getString("newPageFmt", null), prefs.getBoolean("newPageLandscape", false), withSame = true)
        ui.label(c, "Papier")
        // der Dialog bleibt offen, während man die Vorlage wählt
        picker = PaperPicker(this, ui, c, start) { pendingNewPageAfter = after; startActivityForResult(openIntent(), REQ_TEMPLATE) }
        pick?.let { picker.templateAdded(it) }
        // Anzahl und Stelle (wie bei Xodo): mehrere Seiten auf einmal, auch davor oder ans Ende
        var count = 1
        ui.slider(c, "Anzahl", 1f, 50f, 1f, log = false, fmt = { it.toInt().toString() }) { count = it.toInt().coerceIn(1, 50) }
        val cur0 = after ?: v.currentPage()
        var where = prefs.getInt("newPageWhere", 0).coerceIn(0, 2)
        ui.label(c, "Wohin")
        ui.segmented(c, listOf("Nach Seite ${cur0 + 1}", "Davor", "Ans Ende"), where) { where = it; prefs.edit().putInt("newPageWhere", it).apply() }
        fun insert(remember: Boolean) {
            close()
            if (remember) rememberPaper(picker.plain, picker.template)
            val cur = cur0
            val (fmtName, land) = format()
            val size = fmtName?.let { PdfMaker.sizeOf(it, land) }?.let { android.util.SizeF(it.width, it.height) }
                ?: v.sizes.getOrNull(cur)
            prefs.edit().putString("newPageFmt", fmtName).putBoolean("newPageLandscape", land).apply { if (own == null) putString("newPageTpl", picker.template) }.apply()
            val pos = when (where) { 1 -> cur - 1; 2 -> v.pageCount - 1; else -> cur }
            v.insertBlank(pos, picker.result, size, count)
            toast(if (count == 1) "Seite eingefügt" else "$count Seiten eingefügt")
        }
        ui.button(c, "Einfügen", primary = true) { insert(false) }
        ui.button(c, "Einfügen und Papier als Standard merken") { insert(true) }
    }.setOnDismissListener { if (paperPicker === picker) paperPicker = null }
    paperPicker = picker
}

/**
 * Papier aller leeren Seiten auf einmal umstellen: im Heft jede Seite, sonst die eingefügten.
 * [pick]: gerade hinzugefügte Vorlage gleich auswählen.
 */
internal fun EditorActivity.notebookPaperDialog(pick: String? = null) {
    val s = active.s ?: return
    val v = active.view
    val notebook = v.isNotebook || s.patternOnly
    if (!notebook && !v.hasBlankPages) return
    lateinit var picker: PaperPicker
    ui.dialog(if (notebook) "Papier dieser PDF" else "Papier leerer Seiten") { c, close ->
        picker = PaperPicker(this, ui, c, v.notebookPaper ?: v.defaultPaper) { pendingNewPageAfter = NOTEBOOK_PAPER; startActivityForResult(openIntent(), REQ_TEMPLATE) }
        pick?.let { picker.templateAdded(it) }
        ui.button(c, "Ändern", primary = true) {
            close()
            v.setNotebookPaper(picker.state, notebook)
            toast("Papier geändert")
        }
    }.setOnDismissListener { if (paperPicker === picker) paperPicker = null }
    paperPicker = picker
}

/**
 * Seitenzahl angetippt: Zahl tippen und „Los“ – fertig. Erste/Letzte als Direktsprung.
 * Seitenzählung (aufgedruckte Nummern, Deckblatt) ist eingeklappt, bis man sie braucht.
 */
internal fun EditorActivity.goToPageDialog(p: Pane) {
    val n = p.view.pageCount
    if (p.s == null || n < 1) return
    val d = ui.d
    fun px(v: Float) = (v * d).toInt()
    val dlg = ui.dialog("Gehe zu Seite", width = 340) { c, close ->
        val labels = p.s?.index?.labels?.takeIf { it.isNotEmpty() }
        val sha = p.s?.sha ?: ""
        val srcs = IntArray(n) { p.view.pageRef(it).src }
        val cur = p.view.currentPage()
        val canOff = srcs.any { it >= 0 }
        var off = if (canOff) pageOff(sha) else 1
        var printedMode = off > 1

        fun chip(parent: LinearLayout, text: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
            this.text = text; textSize = 14f; setTextColor(color); gravity = Gravity.CENTER
            setPadding(px(10f), px(10f), px(10f), px(10f))
            background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 10 * d; setStroke(px(1f), Ui.LINE) }
            foreground = getDrawable(R.drawable.bar_button)
            setOnClickListener { onClick() }
            parent.addView(this, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(6f) })
        }

        val segWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(segWrap)
        val f = ui.field(c, if (printedMode) "Aufgedruckte Seite" else "Seite (1–$n)", "", hint = "${cur + 1}", type = InputType.TYPE_CLASS_NUMBER)
        val previewTv = TextView(this).apply { textSize = 13f; setTextColor(Ui.MUTED); setPadding(0, px(6f), 0, px(10f)) }
        c.addView(previewTv)

        fun offDispPage(): Int = (0 until n).firstOrNull { srcs[it] == off - 1 }?.plus(1) ?: off.coerceIn(1, n)
        fun resolveDispPage(q: String): Int? = when {
            q.isEmpty() -> null
            !printedMode -> q.toIntOrNull()?.coerceIn(1, n)?.minus(1)
            off > 1 -> q.toIntOrNull()?.let { it + off - 2 }?.let { src ->
                srcs.indexOf(src).takeIf { it >= 0 } ?: srcs.indices.filter { srcs[it] >= src }.minByOrNull { srcs[it] } ?: (n - 1)
            }
            labels != null -> labels.indexOfFirst { it.equals(q, ignoreCase = true) }.takeIf { it >= 0 }?.let { srcs.indexOf(it) }?.takeIf { it >= 0 }
                ?: q.toIntOrNull()?.coerceIn(1, n)?.minus(1)
            else -> q.toIntOrNull()?.coerceIn(1, n)?.minus(1)
        }
        fun printedFor(dispIdx: Int): String? {
            val s = srcs.getOrElse(dispIdx) { -1 }
            if (s < 0) return null
            return if (off > 1) (s + 2 - off).takeIf { it >= 1 }?.toString()
            else labels?.getOrNull(s)?.takeIf { it.isNotBlank() }
        }
        fun updateHintAndPreview() {
            f.hint = if (printedMode) printedFor(cur) ?: "${cur + 1}" else "${cur + 1}"
            f.inputType = if (printedMode && off <= 1 && labels != null) InputType.TYPE_CLASS_TEXT else InputType.TYPE_CLASS_NUMBER
            val q = f.text.toString().trim()
            val target = resolveDispPage(q)
            previewTv.text = when {
                q.isEmpty() -> "Du bist auf Seite ${cur + 1} von $n"
                target == null -> "Bitte eine gültige Seite eingeben"
                else -> {
                    val pr = printedFor(target)
                    if (pr != null && pr != "${target + 1}") "→ PDF-Seite ${target + 1} (aufgedruckt: $pr)"
                    else "→ Seite ${target + 1} von $n"
                }
            }
        }
        fun renderModeBar() {
            segWrap.removeAllViews()
            if (labels != null || off > 1) {
                ui.segmented(segWrap, listOf("PDF-Seite", "Aufgedruckt"), if (printedMode) 1 else 0) { i ->
                    printedMode = i == 1
                    updateHintAndPreview()
                }
            }
        }
        renderModeBar()

        fun go() {
            val q = f.text.toString().trim()
            if (q.isEmpty()) { close(); return }
            val k = resolveDispPage(q) ?: return
            close()
            p.view.goToPage(k)
        }
        f.imeOptions = f.imeOptions or android.view.inputmethod.EditorInfo.IME_ACTION_GO
        f.setOnEditorActionListener { _, id, _ -> if (id == android.view.inputmethod.EditorInfo.IME_ACTION_GO) { go(); true } else false }
        f.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { updateHintAndPreview() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
        })
        updateHintAndPreview()

        ui.button(c, "Los", primary = true) { go() }
        val quick = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        chip(quick, "Erste Seite", Ui.TEXT2) { close(); p.view.goToPage(0) }
        chip(quick, "Letzte Seite", Ui.TEXT2) { close(); p.view.goToPage(n - 1) }
        c.addView(quick, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })

        if (canOff) {
            // Seitenzählung (z. B. nach Deckblatt): eingeklappt
            val adv = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = if (off > 1) View.VISIBLE else View.GONE }
            val toggle = TextView(this).apply {
                textSize = 13f; setTextColor(Ui.ACCENT); setPadding(0, px(16f), 0, px(8f))
                fun upd() { text = if (adv.visibility == View.VISIBLE) "Seitenzählung ▾" else "Seitenzählung anpassen (z. B. nach Deckblatt) ▸" }
                upd()
                setOnClickListener { adv.visibility = if (adv.visibility == View.VISIBLE) View.GONE else View.VISIBLE; upd() }
            }
            c.addView(toggle)
            c.addView(adv)
            val offRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val offText = TextView(this).apply { textSize = 14f; setTextColor(Ui.TEXT); fontFeatureSettings = "tnum" }
            fun applyOffset(newDispOneBased: Int) {
                val clamped = newDispOneBased.coerceIn(1, n)
                val src = (clamped - 1 until n).firstOrNull { srcs[it] >= 0 }?.let { srcs[it] + 1 } ?: 1
                off = src
                setPageOff(sha, off)
                panes.forEach { if (it.s?.sha == sha) it.showPageInfo() }
                offText.text = "Seite 1 = PDF-Seite ${offDispPage()}"
                if (off > 1 && !printedMode) printedMode = true
                renderModeBar(); updateHintAndPreview()
            }
            fun stepBtn(lbl: String, delta: Int) = TextView(this).apply {
                text = lbl; textSize = 16f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER
                background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE) }
                foreground = getDrawable(R.drawable.bar_button)
                setOnClickListener { applyOffset(offDispPage() + delta) }
            }
            offText.text = "Seite 1 = PDF-Seite ${offDispPage()}"
            offRow.addView(offText, LinearLayout.LayoutParams(0, -2, 1f))
            offRow.addView(stepBtn("−", -1), LinearLayout.LayoutParams(px(38f), px(36f)).apply { marginEnd = px(6f) })
            offRow.addView(stepBtn("+", 1), LinearLayout.LayoutParams(px(38f), px(36f)))
            adv.addView(offRow)
            val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            chip(quickRow, "Diese Seite (${cur + 1}) = Seite 1", Ui.ACCENT) { applyOffset(cur + 1) }
            chip(quickRow, "Zurücksetzen", Ui.TEXT2) {
                off = 1; setPageOff(sha, 1)
                panes.forEach { if (it.s?.sha == sha) it.showPageInfo() }
                offText.text = "Seite 1 = PDF-Seite 1"
                printedMode = false; renderModeBar(); updateHintAndPreview()
            }
            adv.addView(quickRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
        }

        // Tastatur nicht von selbst öffnen: sie verdeckte den halben Dialog (Erste/Letzte, Seitenzählung).
        // Antippen des Felds öffnet sie; der Dialog rückt dann nach oben und scrollt.
    }
}

/** Annotierte PDF an eine andere App geben (Mail, Messenger, Nextcloud-App …). */
/** Drucken über den Android-Druckdialog (auch „Als PDF speichern“); Notizen eingebrannt, wie sie zu sehen sind. */
internal fun EditorActivity.printPdf() {
    val s = active.s ?: return
    val pane = panes.firstOrNull { it.s === s } ?: active
    val snap = s.doc.snapshot()
    val name = s.name.removeSuffix(".pdf")
    pane.setLoading(true)
    io.execute {
        val r = runCatching { File(cacheDir, "print-${System.nanoTime()}.pdf").also { out -> exportTemp(s.sha, snap).let { it.copyTo(out, overwrite = true); it.delete() } } }
        main.post {
            pane.setLoading(false)
            if (isDestroyed) { r.getOrNull()?.delete(); return@post }
            r.onFailure { toast("Fehlgeschlagen: ${it.deutsch()}", long = true); return@post }
            val f = r.getOrThrow()
            val pm = getSystemService(android.content.Context.PRINT_SERVICE) as? android.print.PrintManager ?: run { toast("Drucken geht auf diesem Gerät nicht"); f.delete(); return@post }
            runCatching {
                pm.print(name, object : android.print.PrintDocumentAdapter() {
                    override fun onLayout(old: android.print.PrintAttributes?, new: android.print.PrintAttributes, cancel: android.os.CancellationSignal?,
                                          cb: LayoutResultCallback, extras: android.os.Bundle?) {
                        if (cancel?.isCanceled == true) { cb.onLayoutCancelled(); return }
                        cb.onLayoutFinished(android.print.PrintDocumentInfo.Builder("$name.pdf")
                            .setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), old != new)
                    }
                    override fun onWrite(pages: Array<out android.print.PageRange>, dest: android.os.ParcelFileDescriptor, cancel: android.os.CancellationSignal?,
                                         cb: WriteResultCallback) {
                        runCatching {
                            f.inputStream().use { inp -> java.io.FileOutputStream(dest.fileDescriptor).use { inp.copyTo(it) } }
                        }.onSuccess { cb.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES)) }
                            .onFailure { cb.onWriteFailed(it.message) }
                    }
                    override fun onFinish() { f.delete() }
                }, null)
            }.onFailure { f.delete(); toast("Drucken geht auf diesem Gerät nicht: ${it.message}") }
        }
    }
}

/**
 * Standard-Papier merken. Ein Heft mit eigenem Papier bekommt es auch (sonst bliebe es dort beim alten);
 * [template]: Vorlage für dessen neue Seiten.
 */
internal fun EditorActivity.rememberPaper(p: Paper, template: String? = active.s?.doc?.paper?.template) {
    val plain = p.copy(template = null)
    cfg.paper = plain; cfg.save()
    active.s?.let { s ->
        if (s.doc.paper != null) { s.doc.paper = plain.copy(template = template); s.inkDirty = true; saveInk(s) }
    }
    panes.forEach { it.view.defaultPaper = plain }
}

/** „+“ in der Leiste: alles, was man auf die Seite bringt. */
internal fun EditorActivity.showInsertMenu(anchor: View) {
    popup?.dismiss()
    val v = active.view
    val card = ui.card(340)
    ui.header(card, "Einfügen")
    ui.tiles(card, listOf(
        Triple(R.drawable.ic_image, "Bild") {
            popup?.dismiss(); pendingPane = active
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), REQ_IMAGE)
        },
        Triple(R.drawable.ic_camera, "Foto") { popup?.dismiss(); takePhoto() },
        Triple(R.drawable.ic_grid, "Neue Seite") { popup?.dismiss(); newPageDialog() },
    ))
    card.addView(View(this), LinearLayout.LayoutParams(1, (8 * ui.d).toInt()))
    ui.tiles(card, listOf(
        Triple(R.drawable.ic_margin, "Rand & Papier") { showMarginPanel(v.currentPage(), anchor) },
        Triple(R.drawable.ic_elements, "Elemente") { showElements() },
        Triple(0, "") {},
    ))
    popup = bar.showPopup(anchor, PanelHost(this).apply { show(card) })
}

/** Zuletzt gewähltes Lineal (Lineal oder Geodreieck) – das schaltet das Antippen des Leisten-Knopfs ein. */
internal fun EditorActivity.chosenRulerKind() =
    if (prefs.getString("rulerKind", "ruler") == "setsquare") Ruler.Kind.SET_SQUARE else Ruler.Kind.RULER

/** Gedrückthalten auf dem Lineal-Knopf: Lineal oder Geodreieck wählen (und gleich einblenden). */
internal fun EditorActivity.showRulerChooser(anchor: View) {
    popup?.dismiss()
    val cur = active.view.ruler.kind
    val card = ui.card(300)
    ui.header(card, "Lineal / Geodreieck")
    ui.tiles(card, listOf(
        Triple(R.drawable.ic_ruler, "Lineal") { popup?.dismiss(); chooseRuler(Ruler.Kind.RULER) },
        Triple(R.drawable.ic_setsquare, "Geodreieck") { popup?.dismiss(); chooseRuler(Ruler.Kind.SET_SQUARE) },
    ))
    if (cur != Ruler.Kind.NONE) ui.listRow(card, R.drawable.ic_close, "Ausblenden") { popup?.dismiss(); toggleRuler(cur); updateToolUi() }
    popup = bar.showPopup(anchor, PanelHost(this).apply { show(card) })
}

private fun EditorActivity.chooseRuler(k: Ruler.Kind) {
    prefs.edit().putString("rulerKind", if (k == Ruler.Kind.SET_SQUARE) "setsquare" else "ruler").apply()
    if (active.view.ruler.kind != k) toggleRuler(k)   // gewählte Art einblenden (ersetzt die andere)
    updateToolUi()
}

internal fun EditorActivity.toggleRuler(k: Ruler.Kind) {
    val next = if (active.view.ruler.kind == k) Ruler.Kind.NONE else k
    if (next != Ruler.Kind.NONE) prefs.edit().putString("rulerKind", if (next == Ruler.Kind.SET_SQUARE) "setsquare" else "ruler").apply()
    // nur im aktiven Fenster (bei geteilter Ansicht hat jedes sein eigenes Lineal)
    active.view.setRuler(next)
    if (next == Ruler.Kind.RULER && !prefs.getBoolean("rulerHint", false)) {
        prefs.edit().putBoolean("rulerHint", true).apply()
        toast("Ein Finger schiebt, zwei drehen. Am Rand entlang zeichnen = gerade", long = true)
    }
}

internal fun EditorActivity.takePhoto() {
    val f = File(File(cacheDir, "camera").apply { mkdirs() }, "e${System.currentTimeMillis()}.jpg")
    photoFile = f
    pendingPane = active
    val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
    val i = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { startActivityForResult(i, REQ_CAMERA) }.onFailure { photoFile = null; pendingPane = null; toast("Keine Kamera-App gefunden", long = true) }
}

/** Einstellungen: links die Rubriken, rechts ihr Inhalt. */
internal fun EditorActivity.showSettings(start: Int = settingsPage) {
    val v = active.view
    val taps = listOf("none" to "Nichts", "undo" to "Rückgängig", "redo" to "Wiederholen", "eraser" to "Radierer",
        "marker" to "Textmarker", "smart" to "Smart-Marker", "hilite" to "Text markieren", "underline" to "Unterstreichen", "lasso" to "Auswahl",
        "snip" to "Ausschnitt", "text" to "Text", "shape" to "Formen", "tape" to "Abdeckband",
        "last" to "Letztes Werkzeug", "night" to "Seite hell/dunkel (diese PDF)", "nightAll" to "Design hell/dunkel (alle)", "fit" to "Seite einpassen")
    fun tapChoice(card: LinearLayout, fingers: Int) {
        ui.choice(card, taps.map { it.second }, taps.indexOfFirst { it.first == tapCmd(fingers) }.coerceAtLeast(0)) { i ->
            val cmd = taps[i].first
            prefs.edit().putString("fingerTap$fingers", cmd).apply()
            panes.forEach { if (fingers == 3) it.view.tap3 = cmd != "none" else it.view.tap4 = cmd != "none" }
        }
    }
    ui.paged("Einstellungen", listOf(
        PopupUi.Page(R.drawable.ic_pen, "Schreiben") { card, close ->
            ui.switchRow(card, "Finger schreibt", null, v.fingerDraws) { b -> panes.forEach { it.view.fingerDraws = b }; updateToolUi() }
            ui.switchRow(card, "Formen erkennen", null, cfg.autoShape) { cfg.autoShape = it; cfg.save() }
            ui.switchRow(card, "Gerade Linie beim Halten", null, cfg.autoLine) { cfg.autoLine = it; cfg.save() }
            ui.switchRow(card, "Rechnen mit „=“", "Rechnung schreiben, „=“ dahinter: das Ergebnis erscheint daneben, Antippen schreibt es hin",
                prefs.getBoolean("mathAssist", false)) { prefs.edit().putBoolean("mathAssist", it).apply() }
            ui.switchRow(card, "Handschrift durchsuchbar", "erkennt Geschriebenes im Hintergrund, damit die Suche es findet",
                prefs.getBoolean("inkSearch", true)) { prefs.edit().putBoolean("inkSearch", it).apply(); if (it) active.s?.let { s -> scheduleInkIndex(s, 500) } }
            ui.label(card, "Strichglättung")
            ui.segmented(card, listOf("Aus", "Leicht", "Normal", "Stark"), prefs.getInt("smooth", 2).coerceIn(0, 3)) { i ->
                prefs.edit().putInt("smooth", i).apply(); Smoothing.level = i
            }
            ui.hint(card, "Glättet Zittern beim Schreiben – live und im fertigen Strich gleich. Stark wirkt ruhiger, aber etwas weicher.")
            ui.label(card, "Stift")
            val penMode = if (!v.lowLatency) 0 else if (!v.predict) 1 else 2
            val modeHint = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val modeText = listOf(
                "Normal: der Strich erscheint, wie die App ihn zeichnet – am zuverlässigsten, minimal später als der Stift.",
                "Direkt: eine schnelle Zeichenebene zeigt den Strich fast ohne Verzögerung. Wenn Striche flackern, auf Normal zurück.",
                "Mit Vorhersage: wie Direkt, zeichnet zusätzlich ein Stück vor der Stiftspitze voraus – fühlt sich am flüssigsten an, kann bei schnellen Wendungen kurz überschießen.")
            fun showMode(i: Int) { modeHint.removeAllViews(); ui.hint(modeHint, modeText[i]) }
            ui.segmented(card, listOf("Normal", "Direkt", "Mit Vorhersage"), penMode) { i ->
                panes.forEach { it.view.lowLatency = i > 0; it.view.predict = i == 2 }; updateToolUi(); showMode(i)
            }
            card.addView(modeHint); showMode(penMode)
            ui.divider(card)
            ui.listRow(card, R.drawable.ic_calib, "Stiftdruck kalibrieren") { close(); Calibration.show(this, cfg) { updateToolUi() } }
        },
        PopupUi.Page(R.drawable.ic_touch, "Gesten") { card, _ ->
            ui.label(card, "Tippen mit drei Fingern")
            tapChoice(card, 3)
            ui.label(card, "Tippen mit vier Fingern")
            tapChoice(card, 4)
            ui.hint(card, "Zwei Finger bleiben fürs Zoomen und Schieben – so löst nichts aus Versehen aus.")
            ui.divider(card)
            val names = listOf("Radierer", "Textmarker", "Text markieren", "Auswahl", "Normal schreiben")
            for (k in 0..1) {
                ui.label(card, "Stifttaste ${k + 1} gedrückt halten")
                val cur = PEN_BUTTON_TOOLS.indexOfFirst { it.first == prefs.getString("penButton$k", "eraser") }.coerceAtLeast(0)
                ui.choice(card, names, cur) { i ->
                    prefs.edit().putString("penButton$k", PEN_BUTTON_TOOLS[i].first).apply()
                    panes.forEach { it.view.penButtons[k] = PEN_BUTTON_TOOLS[i].second }
                }
            }
            ui.hint(card, "Für Stifte mit Tasten: Taste halten und aufsetzen, nach dem Abheben ist wieder das vorige Werkzeug dran. Die Rückseite (Radierende) radiert immer.")
        },
        PopupUi.Page(R.drawable.ic_moon, "Ansicht") { card, close ->
            ui.label(card, "Design")
            val modes = listOf("off", "on", "system", "time")
            lateinit var times: LinearLayout
            ui.segmented(card, listOf("Hell", "Dunkel", "System", "Uhrzeit"), modes.indexOf(nightMode()).coerceAtLeast(0)) { i ->
                prefs.edit().putString("nightMode", modes[i]).putString("uiTheme", "auto").apply()
                when (modes[i]) {
                    "off", "on" -> applyNightState(modes[i] == "on")
                    else -> applyNight(force = true)
                }
                close(); showSettings(2)
            }
            times = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = if (nightMode() == "time") View.VISIBLE else View.GONE }
            card.addView(times)
            // halbe Stunden: 0–24 h
            ui.slider(times, "Dunkel ab", 0f, 47.5f, prefs.getInt("nightFrom", 20 * 60) / 30f, false, { hhmm((it.roundToInt()) * 30) }) {
                prefs.edit().putInt("nightFrom", it.roundToInt() * 30).apply(); applyNight(force = true)
            }
            ui.slider(times, "Hell ab", 0f, 47.5f, prefs.getInt("nightTo", 7 * 60) / 30f, false, { hhmm((it.roundToInt()) * 30) }) {
                prefs.edit().putInt("nightTo", it.roundToInt() * 30).apply(); applyNight(force = true)
            }
            orientationSetting(this, ui, card)
            ui.label(card, "Seiten nebeneinander")
            val coverBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            ui.segmented(card, listOf("Eine", "Zwei", "Drei"), prefs.getInt("pageCols", 1) - 1) { i ->
                prefs.edit().putInt("pageCols", i + 1).apply()
                panes.forEach { it.view.setPageLayout(i + 1, prefs.getBoolean("pageCover", false)) }
                coverBox.visibility = if (i > 0) View.VISIBLE else View.GONE
            }
            ui.switchRow(coverBox, "Erste Seite allein", "Wie in einem Buch: das Deckblatt steht rechts", prefs.getBoolean("pageCover", false)) { b ->
                prefs.edit().putBoolean("pageCover", b).apply()
                panes.forEach { it.view.setPageLayout(prefs.getInt("pageCols", 1), b) }
            }
            coverBox.visibility = if (prefs.getInt("pageCols", 1) > 1) View.VISIBLE else View.GONE
            card.addView(coverBox)
            ui.label(card, "Seiten aller PDFs (Standard)")
            val papers = listOf("follow", "light", "dark")
            ui.segmented(card, listOf("Wie Design", "Immer hell", "Immer dunkel"), papers.indexOf(paperMode()).coerceAtLeast(0)) { i ->
                prefs.edit().putString("paperMode", papers[i]).apply()
                applyPaper()
            }
            val own = prefs.all.keys.count { it.startsWith("docPaper_") }
            ui.hint(card, "Gilt für alle PDFs, außer denen, die du im Dokument-Menü unter „Seiten dieser PDF“ selbst umgestellt hast." +
                if (own > 0) " Gerade ${if (own == 1) "eine PDF" else "$own PDFs"} mit eigener Einstellung." else "")
            if (own > 0) ui.button(card, "Alle PDFs wieder auf Standard") {
                prefs.edit().apply { prefs.all.keys.filter { it.startsWith("docPaper_") }.forEach { remove(it) } }.apply()
                applyPaper(); close(); showSettings(2)
            }
            ui.switchRow(card, "Statusleiste ausblenden", null, prefs.getBoolean("hideStatus", true)) { b ->
                prefs.edit().putBoolean("hideStatus", b).apply(); applyStatusBar()
            }
            ui.switchRow(card, "Bildschirm anlassen", null, prefs.getBoolean("keepOn", true)) { b ->
                prefs.edit().putBoolean("keepOn", b).apply(); keepScreen(b)
            }
            accentSetting(this, ui, card, changed = { panes.forEach { it.refreshAccent() } }) { close(); showSettings(2) }
            ui.label(card, "E-Ink")
            val emodes = listOf("off", "mono", "color")
            ui.segmented(card, listOf("Aus", "Schwarz-Weiß", "Farbe"), emodes.indexOf(Ui.einkModeOf(prefs)).coerceAtLeast(0)) { i ->
                prefs.edit().putString("einkMode", emodes[i]).apply()
                applyNight(force = true); refreshUiTheme(); panes.forEach { it.view.refreshInk() }; updateToolUi()
                close(); showSettings(2)
            }
            ui.hint(card, "Für E-Ink-Tablets: hoher Kontrast; Schwarz-Weiß zeichnet Tinte schwarz, Farbe macht Farben satter.")
        },
        PopupUi.Page(R.drawable.ic_tune, "Leiste") { card, close ->
            ui.label(card, "Position")
            val docks = listOf(Dock.TOP, Dock.BOTTOM, Dock.LEFT, Dock.RIGHT)
            ui.segmented(card, listOf("Oben", "Unten", "Links", "Rechts"), docks.indexOf(bar.dock)) { bar.setDock(docks[it]) }
            ui.label(card, "Stifte")
            ui.segmented(card, listOf("Jeder einzeln", "Ein Knopf"), if (penGroup) 1 else 0) { i ->
                penGroup = i == 1; prefs.edit().putBoolean("penGroup", penGroup).apply()
                fillBar(); bar.build(); updateToolUi(); updateUndo()
            }
            ui.divider(card)
            ui.listRow(card, R.drawable.ic_tune, "Leiste bearbeiten") { close(); showBarEditor() }
        },
        PopupUi.Page(R.drawable.ic_save, "Speichern") { card, close ->
            ui.switchRow(card, "PDF automatisch speichern", null, autoPdf) {
                autoPdf = it; updateToolUi(); updateSaveBadge()
                val s = active.s
                if (it && s != null && !hasTarget(s.sha) && s.doc.hasChanges()) { close(); askWhere(s) }
            }
            ui.switchRow(card, "Papier-Muster im Rand mitspeichern", null, gridInPdf) {
                gridInPdf = it; updateToolUi()
                // die gespeicherten PDFs sehen jetzt anders aus → beim nächsten Speichern neu schreiben
                for (s in sessions) if (s.doc.hasChanges() && !pdfDirty(s.sha)) setPdfDirty(s.sha, true)
            }
            ui.label(card, "Notizen in der PDF")
            ui.segmented(card, listOf("Bearbeitbar", "Fest"), if (prefs.getBoolean("pdfAnnots", true)) 0 else 1) { i ->
                prefs.edit().putBoolean("pdfAnnots", i == 0).apply()
                for (s in sessions) if (s.doc.hasChanges() && !pdfDirty(s.sha)) setPdfDirty(s.sha, true)
            }
            ui.hint(card, "Bearbeitbar: andere PDF-Apps (Xodo, Acrobat) können deine Striche verschieben und löschen. Fest: fest in die Seite gedruckt.")
            ui.label(card, "Getippter Text in der PDF")
            ui.segmented(card, listOf("PDF-Text", "Textfeld"), if (prefs.getBoolean("textAnnots", false)) 1 else 0) { i ->
                prefs.edit().putBoolean("textAnnots", i == 1).apply()
                for (s in sessions) if (s.doc.hasChanges() && !pdfDirty(s.sha)) setPdfDirty(s.sha, true)
            }
            ui.hint(card, "PDF-Text: wie gedruckter Text, durchsuchbar. Textfeld: in anderen PDF-Apps als Textfeld änderbar.")
            ui.label(card, "Notizen aus anderen Apps")
            ui.segmented(card, listOf("Umwandeln", "Einbetten"), if (prefs.getBoolean("annotEmbed", false)) 1 else 0) { i ->
                prefs.edit().putBoolean("annotEmbed", i == 1).apply()
            }
            ui.hint(card, "Markierungen und Striche, die eine andere App in die PDF geschrieben hat: Umwandeln macht sie hier bearbeitbar, Einbetten lässt sie, wie sie sind (gilt beim ersten Öffnen einer PDF).")
        },
        PopupUi.Page(R.drawable.ic_speaker, "Vorlesen") { card, close ->
            buildSpeechSettings(this, ui, card, prefs) { close(); showSettings() }
        },
        PopupUi.Page(R.drawable.ic_paper, "Papier") { card, close ->
            ui.label(card, "Standard-Papier")
            card.addView(PaperPreview(this, active.view.defaultPaper), LinearLayout.LayoutParams(-1, (96 * ui.d).toInt()))
            ui.button(card, "Ändern") { close(); showDefaultPaper() }
        },
        PopupUi.Page(R.drawable.ic_info, "Über") { card, _ -> buildAboutPage(this, ui, card) },
    ), start) { settingsPage = it }
}

internal fun EditorActivity.showDefaultPaper() {
    val host = PanelHost(this)
    paperEditor(host, active.view.defaultPaper, "Standard-Papier", onBack = { popup?.dismiss(); showSettings() }) { p ->
        rememberPaper(p)
        popup?.dismiss(); toast("Neue Ränder und Seiten nutzen dieses Papier")
    }
    popup = bar.showPopupBelow(menuPane().label, host, cover = true)
}

/** Ränder der Seite [page] einstellen (alle vier Seiten) + Papier im Rand / Papier einer eingefügten Seite. */
internal fun EditorActivity.showMarginPanel(page: Int, anchor: View?) {
    val v = active.view
    if (page !in 0 until v.pageCount) return
    popup?.dismiss()
    val host = PanelHost(this)
    val m = v.margins(page).map { it / MM }.toFloatArray() // l, t, r, b in mm
    var allPages = false
    var paper = v.marginPaperOf(page)
    var side = -1 // Papier für: -1 ganzer Rand, 0 links, 1 oben, 2 rechts, 3 unten
    val ref = v.pageRef(page)
    lateinit var main: () -> Unit

    fun apply(l: Float, t: Float, r: Float, b: Float) {
        val pages = if (allPages) (0 until v.pageCount).toList() else listOf(page)
        val msg = v.setMargins(pages, l * MM, t * MM, r * MM, b * MM, paper)
        if (msg.isNotEmpty()) toast(msg, long = true)
    }

    main = {
        val card = ui.card(380)
        ui.header(card, "Rand & Papier · Seite ${page + 1}")
        ui.label(card, "Schnell")
        val w = v.originalSize(page).width / MM
        ui.tiles(card, listOf(
            Triple(R.drawable.ic_close, "Kein Rand") { m.fill(0f); apply(0f, 0f, 0f, 0f); main() },
            Triple(R.drawable.ic_margin, "Rechts 90 mm") { m[0] = 0f; m[1] = 0f; m[2] = 90f; m[3] = 0f; apply(0f, 0f, 90f, 0f); main() },
            Triple(R.drawable.ic_margin, "Rechts ${w.roundToInt()} mm") { m[0] = 0f; m[1] = 0f; m[2] = w; m[3] = 0f; apply(0f, 0f, w, 0f); main() },
            Triple(R.drawable.ic_paper, "Rundum 30 mm") { m.fill(30f); apply(30f, 30f, 30f, 30f); main() },
        ))
        ui.label(card, "Genau (mm)")
        val names = listOf("Links", "Oben", "Rechts", "Unten")
        for (k in 0..3) ui.slider(card, names[k], 0f, 300f, m[k], false, { "${it.roundToInt()} mm" }) { m[k] = (it / 5f).roundToInt() * 5f }
        ui.switchRow(card, "Für alle Seiten", null, allPages) { allPages = it }
        ui.button(card, "Ränder übernehmen", primary = true) { apply(m[0], m[1], m[2], m[3]); popup?.dismiss() }
        ui.divider(card)
        ui.label(card, "Papier im Rand")
        ui.segmented(card, listOf("Ganz", "Links", "Oben", "Rechts", "Unten"), side + 1) { side = it - 1; main() }
        val shown = if (side < 0) paper else v.marginPaper(page, side)
        card.addView(PaperPreview(this, shown), LinearLayout.LayoutParams(-1, (64 * ui.d).toInt()).apply { bottomMargin = (6 * ui.d).toInt() })
        val what = listOf("Papier im Rand", "Papier links", "Papier oben", "Papier rechts", "Papier unten")[side + 1]
        ui.button(card, "$what ändern …") {
            paperEditor(host, shown, what, onBack = { main() }) { np ->
                if (side < 0) paper = np
                // nur das Papier: alle Seiten behalten ihre eigenen Randbreiten
                v.setMarginPaper(if (allPages) (0 until v.pageCount).toList() else listOf(page), side, np)
                main()
            }
        }
        if (ref.blank) ui.button(card, "Papier dieser eingefügten Seite …") {
            paperEditor(host, ref.paper, "Papier der Seite", onBack = { main() }) { np -> v.setPagePaper(page, np); main() }
        }
        host.show(card)
    }
    main()
    popup = if (anchor != null) bar.showPopup(anchor, host) else bar.showPopupBelow(menuPane().label, host, cover = true)
}

/** Papier bearbeiten: Muster, Abstand, Linienfarbe (+Deckkraft), Papierfarbe. [onDone] mit dem neuen Papier. */
internal fun EditorActivity.paperEditor(host: PanelHost, start: Paper, title: String, onBack: () -> Unit, onDone: (Paper) -> Unit) {
    var p = start
    lateinit var show: () -> Unit
    show = {
        val card = ui.card(380)
        ui.header(card, title, onBack = onBack)
        val preview = PaperPreview(this, p)
        card.addView(preview, LinearLayout.LayoutParams(-1, (90 * ui.d).toInt()).apply { bottomMargin = (8 * ui.d).toInt() })
        fun upd(np: Paper) { p = np; preview.paper = np }
        ui.segmented(card, Pattern.entries.map { it.label }, p.pattern.ordinal) { upd(p.copy(pattern = Pattern.entries[it])) }
        ui.slider(card, "Abstand", 2f, 15f, p.spacingMm, false, { "%.1f mm".format((it * 2).roundToInt() / 2f) }) { upd(p.copy(spacingMm = (it * 2).roundToInt() / 2f)) }
        // wie bei Stiften und Formen: Zeile „Linienfarbe ●“, dahinter der Farbwähler (Hex, Ring, Vorgaben)
        ui.colorRow(card, p.lineColor, "Linienfarbe") {
            val c2 = ui.card(380)
            ui.header(c2, "Linienfarbe", onBack = { show() })
            ui.colorPicker(c2, p.lineColor, Paper.LINE_COLORS) { c -> p = p.copy(lineColor = (c and 0xFFFFFF) or (p.lineColor and 0xFF000000.toInt())) }
            host.show(c2)
        }
        ui.slider(card, "Deckkraft", 0.1f, 1f, (p.lineColor ushr 24) / 255f, false, { "${(it * 100).toInt()} %" }) {
            upd(p.copy(lineColor = (p.lineColor and 0xFFFFFF) or ((it * 255).toInt() shl 24)))
        }
        ui.colorRow(card, p.bgColor, "Papierfarbe") {
            val c2 = ui.card(380)
            ui.header(c2, "Papierfarbe", onBack = { show() })
            ui.colorPicker(c2, p.bgColor, Paper.BG_COLORS) { c -> p = p.copy(bgColor = c or 0xFF000000.toInt()) }
            host.show(c2)
        }
        ui.button(card, "Übernehmen", primary = true) { onDone(p) }
        ui.button(card, "Übernehmen und als Standard merken") {
            rememberPaper(p)
            toast("Neue Ränder und Seiten nutzen dieses Papier")
            onDone(p)
        }
        host.show(card)
    }
    show()
}

/**
 * „Frühere Fassungen“: die Sicherungen der Notizen (entstehen, bevor eine andere Fassung vom Server oder aus der PDF die
 * eigene ersetzt). Wiederherstellen sichert zuerst den jetzigen Stand – man kann also auch wieder zurück.
 */
internal fun EditorActivity.showVersions(s: EditorActivity.Session) {
    val list = store.versions(s.sha)
    val fmt = java.text.SimpleDateFormat("d. MMM yyyy, HH:mm", java.util.Locale.GERMANY)
    ui.dialog("Frühere Fassungen", sub = s.name.removeSuffix(".pdf"), width = 400) { card, close ->
        if (list.isEmpty()) { ui.hint(card, "Keine Sicherungen vorhanden."); return@dialog }
        ui.hint(card, "Die App sichert den Stand beim Öffnen, beim Bearbeiten alle 30 Minuten und bevor eine andere Fassung (Server, PDF aus anderem Programm) deine Notizen ersetzt. Es bleiben die neuesten 5, je Tag eine (2 Wochen) und je Woche eine (8 Wochen). Wähle eine zum Wiederherstellen.")
        for ((ts, f) in list) ui.listRow(card, R.drawable.ic_undo, fmt.format(java.util.Date(ts)), "${f.length() / 1024} KB") {
            close()
            ui.confirm("Diese Fassung wiederherstellen?", "Die Notizen werden durch den Stand vom ${fmt.format(java.util.Date(ts))} ersetzt. Der jetzige Stand wird vorher gesichert.", "Wiederherstellen") {
                val pane = panes.firstOrNull { it.s === s } ?: return@confirm
                val json = runCatching { f.readText() }.getOrNull()
                if (json == null) { toast("Sicherung nicht lesbar"); return@confirm }
                saveInk(s)
                pane.view.inputLocked = true
                pane.setLoading(true)
                s.superseded = true
                Thread({
                    val ok = runCatching {
                        inkIo.submit(Runnable { store.backupInk(s.sha); store.saveInk(json, s.sha) }).get()
                    }.isSuccess
                    main.post {
                        if (!ok) s.superseded = false
                        if (isDestroyed) return@post
                        pane.setLoading(false); pane.view.inputLocked = false
                        if (!ok) { toast("Wiederherstellen fehlgeschlagen", long = true); return@post }
                        setPdfDirty(s.sha, true)
                        reload(pane)
                        toast("Fassung wiederhergestellt")
                    }
                }, "restore-version").start()
            }
        }
    }
}
