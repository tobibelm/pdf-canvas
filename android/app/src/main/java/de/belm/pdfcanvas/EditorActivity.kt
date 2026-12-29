package de.belm.pdfcanvas

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Editor mit Fenstern (Splitscreen: 1–2 [Pane]s) und Tabs (zuletzt offene Dokumente).
 * Jedes Fenster zeigt eine [Session] = ein geöffnetes PDF mit Notizen.
 * Werkzeuge gelten für alle Fenster; Speichern/Navigation/Menü für das aktive Fenster.
 */
class EditorActivity : Activity() {

    /** Ein geöffnetes Dokument. */
    class Session(val sha: String, val name: String, val renderer: PageRenderer, var doc: DocState, val index: DocIndex,
                  /** Notizen beim Öffnen bzw. beim letzten bewussten Speichern – „Verwerfen“ kehrt dorthin zurück. */ var startJson: String?,
                  /** Text unveränderter Seiten vom letzten Sichern (spart bei vollen Skripten das Neuschreiben). */
                  val textCache: PageTextCache = PageTextCache()) {
        var inkDirty = false
        /** Seit wann ungesicherte Striche warten (0 = nichts), für die Höchstwartezeit des Autosaves. */
        var dirtySince = 0L
        /** SHA-256 der zuletzt von dieser Sitzung gelesenen/geschriebenen Notiz-Datei (schneller Tab-Wechsel, siehe [Parked]). */
        @Volatile var lastSha: String? = null
        /** Wird gerade durch die Fassung vom Server ersetzt: nichts mehr von dieser Sitzung speichern oder hochladen. */
        @Volatile var superseded = false
        /** Nicht mehr im Fenster (Tab gewechselt, Editor geschlossen, neu geladen): ein noch laufender Abgleich fasst die Notizen nicht mehr an. */
        @Volatile var gone = false
        /** In dieser Sitzung etwas geändert? (nur dann fragt das Schließen) */
        var changed = false
        /** Zählt jede Änderung: PDF gilt nur als aktuell, wenn seit dem Export-Schnappschuss nichts dazukam. */
        var edits = 0L
        /** Zuletzt vergebener „saved“-Stempel (siehe nextStamp). */
        var stamp = 0L
        /** Zeitpunkt von [startJson] (Öffnen bzw. letztes bewusstes Speichern) – für „Verwerfen“. */
        var startAt = System.currentTimeMillis()
        /** [startAt] stammt vom bewussten Speichern (nicht vom Öffnen). */
        var startIsSave = false
        /** Selbst erstelltes Heft, dessen PDF nur aus dem Papier-Muster besteht (für „Heft-Papier“ bei älteren Heften). */
        var patternOnly = false
        /** Schon einmal gespeichert? Das erste Speichern sichert vorher den Stand beim Öffnen. */
        @Volatile var savedOnce = false
    }

    /**
     * Zuletzt geschlossenes Dokument, noch ausgewertet im Speicher: beim Zurückwechseln (Tabs) entfällt das Einlesen
     * der Notizen. Gilt nur, solange die Datei genau das enthält, was die Sitzung zuletzt geschrieben hat.
     */
    class Parked(val session: Session, val doc: DocState)
    @Volatile internal var parked: Parked? = null

    /** Ein Fenster: Zeichenfläche + Front-Buffer + Seitenanzeige. */
    inner class Pane : DocumentView.Listener {
        val frame = FrameLayout(this@EditorActivity)
        val view = DocumentView(this@EditorActivity, null)
        val overlay = InkOverlay(this@EditorActivity)
        /** Runder Menü-Knopf oben links (Zurück, Dokument, Speichern …); Punkt = Speicherstand. */
        val label = ToolButton(this@EditorActivity, R.drawable.ic_menu, L.t("Menü"))
        private val loading = ProgressBar(this@EditorActivity)
        /** Langes Öffnen (erster Import eines großen Skripts): was gerade läuft, wenn möglich mit Balken. */
        private val loadText = TextView(this@EditorActivity).apply { textSize = 13f; setTextColor(Ui.TEXT2); gravity = Gravity.CENTER; visibility = View.GONE }
        private val loadBar = ProgressBar(this@EditorActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; visibility = View.GONE
            progressTintList = ColorStateList.valueOf(Ui.ACCENT); progressBackgroundTintList = ColorStateList.valueOf(Ui.TEXT2)
        }
        private var loadStep: Pair<String, Float>? = null
        private var loadSince = 0L
        private val showStep = Runnable { applyStep() }
        private val activeBar = View(this@EditorActivity)
        var s: Session? = null
        /** Zählt die Öffnen-Vorgänge dieses Fensters: ein überholter darf sein Ergebnis nicht mehr einsetzen. */
        var loadGen = 0
        /** Seitenanzeige „3 / 12“: erscheint beim Blättern, Antippen springt zu einer Seite. */
        val pageInfo = TextView(this@EditorActivity).apply {
            textSize = 13f; setTextColor(Ui.TEXT)
            setPadding((14 * ui.d).toInt(), (8 * ui.d).toInt(), (14 * ui.d).toInt(), (8 * ui.d).toInt())
            background = GradientDrawable().apply { cornerRadius = 100 * ui.d; setColor(Ui.DEEP); setStroke(ui.d.toInt().coerceAtLeast(1), Ui.LINE_STRONG) }
            foreground = getDrawable(R.drawable.bar_button)
            elevation = 4 * ui.d
            visibility = View.GONE
            setOnClickListener { goToPageDialog(this@Pane) }
        }
        /**
         * Unendliche Leinwand: weit weg vom Geschriebenen → „Zurück zum Inhalt“; gibt es mehrere Stellen mit Inhalt,
         * springen ‹ › von Stelle zu Stelle. Unten links, sonst in einer Ecke ohne Werkzeugleiste.
         */
        private fun homePart(label: String, desc: String, f: () -> Unit) = TextView(this@EditorActivity).apply {
            text = label; textSize = if (label.length == 1) 20f else 14f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER
            minWidth = (44 * ui.d).toInt(); minHeight = (40 * ui.d).toInt()
            setPadding((12 * ui.d).toInt(), 0, (12 * ui.d).toInt(), 0)
            foreground = getDrawable(R.drawable.bar_button)
            contentDescription = desc
            setOnClickListener { f() }
        }
        val homeText = homePart(L.t("↩  Zurück zum Inhalt"), L.t("Zurück zum Inhalt")) { view.showCanvasContent() }
        val homePrev = homePart("‹", L.t("Vorige Stelle mit Inhalt")) { view.canvasStep(-1) }
        val homeNext = homePart("›", L.t("Nächste Stelle mit Inhalt")) { view.canvasStep(1) }
        val homeBar = LinearLayout(this@EditorActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = 100 * ui.d; setColor(Ui.DEEP); setStroke(ui.d.toInt().coerceAtLeast(1), Ui.LINE_STRONG) }
            elevation = 4 * ui.d
            clipToOutline = true
            visibility = View.GONE
            addView(homePrev); addView(homeText); addView(homeNext)
        }
        fun updateHome() {
            val canvas = s?.doc?.canvas == true
            val off = canvas && view.canvasContentOffscreen()
            val many = canvas && view.canvasGroups().size > 1
            homeText.visibility = if (off) View.VISIBLE else View.GONE
            homePrev.visibility = if (many) View.VISIBLE else View.GONE
            homeNext.visibility = homePrev.visibility
            homeBar.visibility = if (off || many) View.VISIBLE else View.GONE
            if (homeBar.visibility == View.VISIBLE) placeHome()
        }
        /** Erste freie Ecke: unten links, unten rechts, oben rechts (die Werkzeugleiste kann überall liegen). */
        private fun placeHome() {
            val lp = homeBar.layoutParams as? FrameLayout.LayoutParams ?: return
            val tb = if (!chromeHidden && barReady()) bar.screenBounds() else null
            val m = (16 * ui.d).toInt()
            val w = homeBar.width.takeIf { it > 0 } ?: (300 * ui.d).toInt(); val h = homeBar.height.takeIf { it > 0 } ?: (40 * ui.d).toInt()
            val a = IntArray(2); frame.getLocationOnScreen(a)
            val l = a[0] + m; val r = a[0] + frame.width - m; val t = a[1] + m; val b = a[1] + frame.height - m
            val corners = listOf(
                Gravity.BOTTOM or Gravity.START to android.graphics.Rect(l, b - h, l + w, b),
                Gravity.BOTTOM or Gravity.END to android.graphics.Rect(r - w, b - h, r, b),
                Gravity.TOP or Gravity.END to android.graphics.Rect(r - w, t, r, t + h))
            val g = corners.firstOrNull { tb == null || !android.graphics.Rect.intersects(it.second, tb) }?.first ?: corners[0].first
            if (lp.gravity != g) { lp.gravity = g; homeBar.layoutParams = lp }
        }
        private val hidePageInfo = Runnable { pageInfo.animate().alpha(0f).setDuration(200).withEndAction { pageInfo.visibility = View.GONE } }
        /** Läuft, sobald das nächste Dokument in diesem Fenster geladen ist (z. B. Foto nach Neustart der App). */
        val onLoaded = ArrayList<() -> Unit>()

        init {
            view.isFocusable = true; view.defaultFocusHighlightEnabled = false   // für echte Tastaturen, siehe keysGoToPage
            frame.addView(view, FrameLayout.LayoutParams(-1, -1))
            frame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
            frame.addView(activeBar, FrameLayout.LayoutParams(-1, (3 * ui.d).toInt(), Gravity.TOP).also { activeBar.setBackgroundColor(Ui.ACCENT) })
            label.apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.DEEP); setStroke(ui.d.toInt().coerceAtLeast(1), Ui.LINE_STRONG) }
                foreground = getDrawable(R.drawable.bar_button)
                elevation = 4 * ui.d
                visibility = View.GONE
                // ein Knopf für beide Fenster: das Menü gilt dem aktiven Fenster
                setOnClickListener { if (panes.size == 1) activate(this@Pane); showDocMenu() }
            }
            val sz = (44 * ui.d).toInt()
            frame.addView(label, FrameLayout.LayoutParams(sz, sz, Gravity.TOP or Gravity.START).apply { setMargins((12 * ui.d).toInt(), (12 * ui.d).toInt(), (12 * ui.d).toInt(), (12 * ui.d).toInt()) })
            frame.addView(pageInfo, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins((16 * ui.d).toInt(), (16 * ui.d).toInt(), (16 * ui.d).toInt(), (16 * ui.d).toInt()) })
            frame.addView(homeBar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { val m = (16 * ui.d).toInt(); setMargins(m, m, m, m) })
            loading.visibility = View.GONE
            frame.addView(loading, FrameLayout.LayoutParams((48 * ui.d).toInt(), (48 * ui.d).toInt(), Gravity.CENTER))
            frame.addView(loadText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply { topMargin = (96 * ui.d).toInt() })
            frame.addView(loadBar, FrameLayout.LayoutParams((200 * ui.d).toInt(), -2, Gravity.CENTER).apply { topMargin = (150 * ui.d).toInt() })
            view.cfg = cfg
            view.listener = this
            view.overlay = overlay
            view.fingerDraws = prefs.getBoolean("fingerDraws", true)
            // Stift schon einmal erkannt: eine bewusst gewählte Einstellung „Finger schreibt“ nicht wieder abschalten
            view.stylusSeen = prefs.getBoolean("stylusSeen", false)
            view.setPageLayout(prefs.getInt("pageCols", 1), prefs.getBoolean("pageCover", false))
            view.setPageTurn(prefs.getInt("pageTurn", TURN_SCROLL))
            view.night = paperNightNow()
            view.lowLatency = prefs.getBoolean("lowLatency2", false)
            view.predict = prefs.getBoolean("predict2", false)
            view.tool = currentTool
            view.snip = snip
            view.tap3 = tapCmd(3) != "none"
            view.tap4 = tapCmd(4) != "none"
            view.penButtons = arrayOf(penButton(0), penButton(1))
            view.defaultPaper = cfg.paper
            view.imageLoader = { name, now -> loadImage(name, now) }
            view.templateLoader = { id -> Templates.bitmap(this@EditorActivity, id) { panes.forEach { p -> p.view.invalidate() } } }
            activeBar.visibility = View.GONE
        }

        fun setLoading(b: Boolean) {
            loading.visibility = if (b) View.VISIBLE else View.GONE
            frame.removeCallbacks(showStep)
            loadText.visibility = View.GONE; loadBar.visibility = View.GONE
            loadStep = null
            if (b) { loadSince = android.os.SystemClock.uptimeMillis(); frame.postDelayed(showStep, LOAD_HINT_MS) }
        }

        /** Schritt des Öffnens ([frac] 0–1, -1 = ohne Balken). Erscheint erst nach einem Moment: schnelles Öffnen bleibt ruhig. */
        fun setProgress(text: String, frac: Float) {
            if (loading.visibility != View.VISIBLE) return
            loadStep = text to frac
            if (android.os.SystemClock.uptimeMillis() - loadSince >= LOAD_HINT_MS) applyStep()
        }

        private fun applyStep() {
            val (t, f) = loadStep ?: return
            if (loading.visibility != View.VISIBLE) return
            if (loadText.text.toString() != t) loadText.text = t
            loadText.visibility = View.VISIBLE
            loadBar.visibility = if (f >= 0f) View.VISIBLE else View.INVISIBLE
            if (f >= 0f) loadBar.progress = (f * 1000).toInt()
        }

        fun showPageInfo() {
            val n = view.pageCount
            pageInfo.removeCallbacks(hidePageInfo)
            pageInfo.animate().cancel()
            if (s == null || n < 2) { pageInfo.visibility = View.GONE; return }
            val cur = view.currentPage()
            // aufgedruckte Nummer (Seiten-Labels der PDF), wenn sie von der laufenden abweicht
            // – oder die von Hand gesetzte Zählung („Seite 1 steht auf PDF-Seite …“)
            val src = view.pageRef(cur).src
            val labels = s?.index?.labels
            val off = if (src >= 0) s?.let { pageOff(it.sha) } ?: 1 else 1
            val lab = (if (off > 1) (src + 2 - off).takeIf { it >= 1 }?.toString() else labels?.getOrNull(src))
                ?.takeIf { it.isNotBlank() && it != "${cur + 1}" }
            val t = if (lab != null) "$lab  ·  ${cur + 1} / $n" else "${cur + 1} / $n"
            if (pageInfo.text.toString() != t) pageInfo.text = t
            pageInfo.alpha = 1f; pageInfo.visibility = View.VISIBLE
            pageInfo.postDelayed(hidePageInfo, 1800)
        }
        fun refreshAccent() { activeBar.setBackgroundColor(Ui.ACCENT); loadBar.progressTintList = ColorStateList.valueOf(Ui.ACCENT) }
        fun refreshTheme() {
            label.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.DEEP); setStroke(ui.d.toInt().coerceAtLeast(1), Ui.LINE_STRONG) }
            label.invalidate()
            pageInfo.setTextColor(Ui.TEXT)
            pageInfo.background = GradientDrawable().apply { cornerRadius = 100 * ui.d; setColor(Ui.DEEP); setStroke(ui.d.toInt().coerceAtLeast(1), Ui.LINE_STRONG) }
            loadText.setTextColor(Ui.TEXT2)
            refreshAccent()
        }
        fun showActive(b: Boolean) { activeBar.visibility = if (b && panes.size > 1) View.VISIBLE else View.GONE }

        // ---- DocumentView.Listener ----
        override fun onInkChanged() { s?.let { inkChanged(it) }; updateHome(); if (selBar.visibility == View.VISIBLE) selBar.post { placeSelBar() } }
        override fun onHistoryChanged() { if (this === active) updateUndo() }
        override fun onPageChanged(page: Int, count: Int) { updateLabel(this); showPageInfo() }
        override fun onScrolled() { showPageInfo(); updateHome(); if (selBar.visibility == View.VISIBLE) placeSelBar(); MathAssist.chip?.let { it.dismiss(); MathAssist.chip = null } }
        override fun onStrokeAdded(page: Int) { mathOnStroke(this, page) }
        override fun onFingerTap(count: Int) { activate(this); runTap(tapCmd(count)) }
        override fun onBlankTap() { activate(this); hideChrome(!chromeHidden) }
        override fun onLink(page: Int, link: PageLink) { activate(this); followLink(this@Pane, link) }
        override fun onLinkMenu(page: Int, link: PageLink) { activate(this); linkMenu(this@Pane, page, link) }
        override fun endless() = s?.patternOnly == true
        override fun onSnip(pageId: Int, bmp: android.graphics.Bitmap, area: RectF) {
            // Freihand-Ausschnitt: außen durchsichtig, das kann nur PNG
            val png = bmp.hasAlpha()
            val name = java.util.UUID.randomUUID().toString().take(12) + if (png) ".png" else ".jpg"
            imgCache.put(name, bmp)
            view.addSnip(name, pageId, area)
            // erst fertig geschrieben unter dem echten Namen: Upload/Export sehen sonst eine halbe Datei.
            // Sofort schreiben (Notizen-Warteschlange, nicht hinter einem langen Export – sonst verwiesen die schon
            // gesicherten Notizen bei einem Abbruch auf ein fehlendes Bild); spätere Uploads/Exporte warten darauf
            val write = inkIo.submit { runCatching {
                val tmp = File(imgDir, "$name.part")
                tmp.outputStream().use {
                    if (png) bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) else bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it)
                }
                if (!tmp.renameTo(File(imgDir, name))) { tmp.delete(); throw java.io.IOException("Umbenennen fehlgeschlagen") }
            }.onFailure { main.post { toast(L.t("Ausschnitt ließ sich nicht ablegen (Speicher voll?) – er fehlt nach dem Schließen"), long = true) } } }
            io.execute { runCatching { write.get() } }
            // auch in die Zwischenablage des Geräts (in andere Apps einfügen) – eigener Faden, nicht in der
            // Notizen-Warteschlange (auf die wartet onStop; eine langsame Zwischenablage würde den UI-Thread bremsen)
            Thread({ runCatching { write.get(); copyImageToSystem(File(imgDir, name)) } }, "snip-clip").start()
        }
        override fun onStylusDetected() {
            prefs.edit().putBoolean("stylusSeen", true).apply()
            panes.forEach { it.view.fingerDraws = false; it.view.stylusSeen = true }
            updateToolUi()
            toast(L.t("Stift erkannt. Finger schiebt und zoomt jetzt"), long = true)
        }
        override fun onSelectionChanged(count: Int) {
            if (count > 0 && searchBar.visibility == View.VISIBLE) closeSearchNav()
            selBar.visibility = if (count > 0) View.VISIBLE else View.GONE
            // nur Bilder: nichts zum Umfärben
            recolorBtn.visibility = if (view.selectionKinds().isNotEmpty()) View.VISIBLE else View.GONE
            // Zuschneiden nur bei einem einzelnen Bild
            cropBtn.visibility = if (view.singleImageSelected()) View.VISIBLE else View.GONE
            cropBtn.isSelected = view.cropping
            selCount.text = if (count == 1) L.t("1 Element") else L.t("{0} Elemente", count)
            selBar.post { placeSelBar() }
        }
        override fun onTextRequest(page: Int, x: Float, y: Float, existing: TextBox?) {
            // Tabellen-Knopf: neben der gerade bearbeiteten Tabelle tippen beendet sie nur (kein neues Auswahlfenster)
            if (tableTool && existing == null) { if (textEdit != null) textEdit?.commit?.invoke() else tablePicker(this, page, x, y) }
            else if (noteTool && existing == null) { if (textEdit != null) textEdit?.commit?.invoke() else textEditor(this, page, x, y, null, TextKind.NOTE) }
            else textEditor(this, page, x, y, existing)
        }
        override fun onTextBox(page: Int, x: Float, y: Float, wrapW: Float) {
            // Tabelle und Notiz haben keinen Rahmen zum Aufziehen: wie angetippt
            if (tableTool || noteTool) { onTextRequest(page, x, y, null); return }
            textEditor(this, page, x, y - cfg.textSizePt * 0.1f, null, TextKind.TEXT, startWrap = wrapW)
        }
        override fun onDraftCursor(index: Int) { textCursor?.invoke(index) }
        override fun onDraftSelect(from: Int, to: Int) { textSelect?.invoke(from, to) }
        override fun onDraftCellMenu(index: Int, vx: Float, vy: Float) { textCellMenu?.invoke(index, vx, vy) }
        override fun onTableColWidth(col: Int, width: Float) { textColWidth?.invoke(col, width) }
        override fun onTableRowHeight(row: Int, height: Float) { textRowHeight?.invoke(row, height) }
        override fun onTableHandle(what: Int, vx: Float, vy: Float) { textTableHandle?.invoke(what, vx, vy) }
        override fun onDraftMove(dx: Float, dy: Float) { textMove?.invoke(dx, dy) }
        override fun onDraftWidth(w: Float) { textWidth?.invoke(w) }
        override fun onDraftCells(index: Int, phase: Int, vx: Float, vy: Float) { textCells?.invoke(index, phase, vx, vy) }
        override fun onActivated() = activate(this)
        override fun onMessage(msg: String) = toast(msg, long = msg.length > 30)
        override fun onMarginRequest(page: Int) { activate(this); showMarginPanel(page, null) }

        override fun onLongPress(vx: Float, vy: Float, page: Int, onObject: Boolean) { activate(this); contextMenu(this, vx, vy, page, onObject) }
        override fun onTextSelection(r: android.graphics.RectF?) { textSelBar(this, r) }

        /** Splitscreen: Auswahl ins andere Fenster ziehen – dort ablegen, hier entfernen. */
        override fun onSelectionDrag(rawX: Float, rawY: Float, done: Boolean): Boolean {
            val target = panes.firstOrNull { it !== this && it.s != null && it.contains(rawX, rawY) }
            panes.forEach { it.showDropTarget(!done && it === target) }
            // über dem anderen Fenster: Auswahl schwebend mitzeigen (das eigene Fenster schneidet sie ab)
            dragPreview(if (!done && target != null) this else null)
            if (!done || target == null) return false
            val clip = view.cutSelection() ?: return false
            val loc = IntArray(2); target.view.getLocationOnScreen(loc)
            activate(target)
            target.view.pasteClip(clip, rawX - loc[0], rawY - loc[1])
            return true
        }

        fun contains(rawX: Float, rawY: Float): Boolean {
            val loc = IntArray(2); frame.getLocationOnScreen(loc)
            return rawX >= loc[0] && rawX < loc[0] + frame.width && rawY >= loc[1] && rawY < loc[1] + frame.height
        }

        private var dropShown = false
        fun showDropTarget(b: Boolean) {
            if (b == dropShown) return
            dropShown = b
            frame.foreground = if (!b) null else GradientDrawable().apply {
                setStroke((3 * ui.d).toInt(), Ui.ACCENT); setColor((Ui.ACCENT and 0xFFFFFF) or 0x14000000)
            }
        }
    }

    internal lateinit var store: Store
    internal lateinit var root: FrameLayout
    internal lateinit var panesRow: LinearLayout
    internal lateinit var selBar: android.widget.HorizontalScrollView
    internal lateinit var selItems: LinearLayout
    internal lateinit var selCount: TextView
    internal lateinit var searchBar: LinearLayout
    internal lateinit var searchCountTv: TextView
    internal var searchHits: List<NavPanel.SearchHit> = emptyList()
    internal var searchIdx = 0
    internal var searchQuery = ""
    /** Werkzeugleiste per Tipp aufs leere Blatt ausgeblendet (nur PDF sichtbar). */
    internal var chromeHidden = false
    internal fun hideChrome(hide: Boolean) {
        if (hide == chromeHidden) return
        chromeHidden = hide
        popup?.dismiss()
        if (hide && !prefs.getBoolean("chromeHintShown", false)) {
            prefs.edit().putBoolean("chromeHintShown", true).apply()
            toast(L.t("Werkzeuge ausgeblendet – zum Einblenden aufs Blatt tippen"), long = true)
        }
        // auch das Menü oben links (Dropdown): unsichtbar und nicht antippbar
        panes.forEach { it.label.alpha = if (hide) 0f else 1f; it.label.isClickable = !hide }
        bar.setVisible(!hide)
        if (!hide) updateOverlayExclusions()
    }
    internal lateinit var ttsBar: LinearLayout
    internal val hasTtsBar get() = ::ttsBar.isInitialized
    internal lateinit var ttsLabel: TextView
    internal var ttsSpeaking = false
    internal var ttsPaused = false
    internal var ttsGen = 0
    internal var ttsStartedGen = -1
    /** Holt den Text der nächsten (+1) bzw. vorigen (−1) Seite; null = es gibt keine. Nur bei „Seite vorlesen“. */
    internal var ttsPager: ((Int, (String?) -> Unit) -> Unit)? = null
    internal var ttsChunks: List<String> = emptyList()
    internal var ttsIdx = 0
    internal lateinit var ttsPlayBtn: android.widget.ImageView
    internal lateinit var ttsRateTv: TextView
    internal lateinit var ttsPrevBtn: android.widget.ImageView
    internal lateinit var ttsNextBtn: android.widget.ImageView
    internal lateinit var ttsModeTv: TextView
    internal val ttsIcons = ArrayList<android.widget.ImageView>()
    internal lateinit var cfg: ToolConfig
    internal lateinit var bar: FloatingToolbar
    internal fun barReady() = ::bar.isInitialized
    internal lateinit var ui: PopupUi

    /** Marker-Knopf steht für freien Marker oder „Text markieren“ – je nachdem, was zuletzt gewählt war. */
    internal var hiliteMode = false

    // für die ganze App: ein neuer Editor (gleich nach dem Schließen wieder geöffnet) wartet so auf die Schreibvorgänge des alten
    internal val io get() = sharedIo                           // Export / Upload
    /** Nur Notizen sichern: darf nie hinter einem langen Export warten (EMUI beendet die App im Hintergrund). */
    internal val inkIo get() = sharedInkIo
    internal val loader = Executors.newSingleThreadExecutor()  // Öffnen
    internal val main = Handler(Looper.getMainLooper())
    internal val prefs by lazy { getSharedPreferences("editor", MODE_PRIVATE) }

    internal val panes = ArrayList<Pane>()
    internal lateinit var active: Pane
    internal val hasActive get() = ::active.isInitialized
    internal val histories = HashMap<String, History>()
    /**
     * Zu welchem Stand der Notiz-Datei ein Verlauf gehört (zuletzt von der Sitzung gelesen/geschrieben). Wurde die Datei
     * inzwischen woanders geändert (PC-Änderungen übernommen, Fassung vom Server), gilt der alte Verlauf nicht mehr –
     * sein Rückgängig würde die übernommenen Änderungen wieder entfernen.
     */
    internal val histStamp = java.util.concurrent.ConcurrentHashMap<String, Long>()
    internal fun textSha(s: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    internal fun jsonStamp(s: String?): Long = if (s == null) 0L else (s.length.toLong() shl 32) or (s.hashCode().toLong() and 0xffffffffL)
    internal val tabs = ArrayList<String>()
    internal val calc = EtCalc()
    /** Schwebendes Rechner-Fenster (verschieb- und skalierbar), solange es offen ist. */
    internal var calcWin: View? = null
    internal var quickPop: PopupWindow? = null
    /** Übersetzer (schwebendes Fenster), null = zu. */
    internal var trWin: View? = null
    /** Vorschau einer früheren Fassung läuft: beendet sie (wie „Zurück“). */
    internal var previewExit: (() -> Unit)? = null
    /** Graph-Werkzeug (schwebendes Fenster), null = zu. */
    internal var graphWin: View? = null
    internal var currentTool = Tool.PEN
    internal var popup: PopupWindow? = null
    /** Auswahl im gerade getippten Text setzen (von, bis) */
    internal var textSelect: ((Int, Int) -> Unit)? = null
    /** Tabelle im Entwurf: Zellen-Menü (Textstelle, x, y in der Seitenansicht) */
    internal var textCellMenu: ((Int, Float, Float) -> Unit)? = null
    /** Tabelle im Entwurf: Spalte auf feste Breite (pt) gezogen */
    internal var textColWidth: ((Int, Float) -> Unit)? = null
    /** Tabelle im Entwurf: Zeile auf Mindesthöhe (pt) gezogen */
    internal var textRowHeight: ((Int, Float) -> Unit)? = null
    /** Tabelle im Entwurf: Griff (Zeile, Spalte, anhängen) angetippt */
    internal var textTableHandle: ((Int, Float, Float) -> Unit)? = null
    /** Entwurf verschieben (dx, dy in Seiten-Einheiten) */
    internal var textMove: ((Float, Float) -> Unit)? = null
    internal var textWidth: ((Float) -> Unit)? = null
    /** Tabelle: Zellen aufziehen (Textstelle, Phase 0/1/2, x, y) */
    internal var textCells: ((Int, Int, Float, Float) -> Unit)? = null
    /** Tabellen-Knopf gewählt: das Text-Werkzeug legt beim Antippen Tabellen an */
    internal var tableTool = false
    /** Notiz-Knopf: Tippen setzt eine Notiz (Zettel mit Symbol) statt eines Textfelds. */
    internal var noteTool = false
    /** Smart-Marker (Werkzeug MARKER, markiert auf Text den Text) statt des freien Textmarkers. */
    internal var smartTool = false
    /** Leiste über ausgewähltem PDF-Text */
    internal var textBar: PopupWindow? = null
    /** Sprachausgabe (Vorlesen), erst beim ersten Gebrauch angelegt */
    internal var tts: android.speech.tts.TextToSpeech? = null
    internal var ttsReady = false

    // ---- PDF automatisch speichern ----
    internal var autoPdf = true
    internal var gridInPdf = false
    /** Leiste: ein Knopf für alle Stifte (und einer für alle Textmarker) statt jeder Stift einzeln. */
    internal var penGroup = false
    /** Auswahl-Werkzeug läuft als „Ausschnitt“ (eigener Knopf in der Leiste). */
    internal var snip = false
        set(v) { field = v; panes.forEach { it.view.snip = v } }
    internal val exporting = HashSet<String>()
    /** Während des Exports wieder geändert: danach nochmal – mit der Sitzung, auch wenn ihr Tab inzwischen zu ist. */
    internal val exportAgain = HashMap<String, Session>()
    /** Schließen wurde verlangt, während noch ein Export lief: nach dem letzten Export beenden. */
    internal var finishAfterExport = false
    /** Während eines Exports mit anschließendem Beenden kam ein neues Dokument: offen bleiben. */
    internal var finishCancelled = false
    /** Notizen, deren Upload in die Nextcloud noch geplant ist. */
    internal val notesUpPending = HashSet<String>()
    /** Beim laufenden Öffnen schon in anderen Fenstern offene Dokumente (vom Lade-Thread gelesen). */
    @Volatile internal var openElsewhere: Set<String> = emptySet()
    /** Schon gefragt, ob die woanders geänderte Zieldatei überschrieben werden soll (automatisches Speichern fragt nur einmal). */
    internal val targetChangedTold = HashSet<String>()
    /** Eigene Auswahl (Bild, Kamera, Speichern unter …) offen: onPause speichert dann nur die Notizen. */
    internal var awaitingResult = false
    internal fun pdfDirty(sha: String) = prefs.getBoolean("pdfDirty_$sha", false)
    internal fun setPdfDirty(sha: String, v: Boolean) { if (v) bumpEdits(sha); prefs.edit().putBoolean("pdfDirty_$sha", v).also { if (v) it.commit() else it.apply() }; updateSaveBadge() }
    internal fun target(sha: String): Uri? = store.recent(sha)?.exportUri?.let(Uri::parse)?.takeIf { canWrite(it) }
    internal fun ncLinked(sha: String) = Nextcloud.configFor(this, sha) != null
    /** Nextcloud-Skript, bei dem schon feststeht, ob Original oder Kopie. */
    internal fun ncReady(sha: String) = ncLinked(sha) && Nextcloud.link(this, sha)?.mode != null
    internal fun hasTarget(sha: String) = target(sha) != null || ncReady(sha)
    /** Kennung des jetzigen Speicherziels (Datei und/oder WebDAV-Datei); so merkte sich die App bis 0.45 fremde Kommentare, siehe [foreignKept]. */
    internal fun targetId(sha: String) = (store.recent(sha)?.exportUri ?: "") + "|" + (Nextcloud.link(this, sha)?.let { it.acc + ":" + (it.target ?: "") } ?: "")
    /** Notizen aus der Datei, die gerade geöffnet wird, wenn es andere sind als hier: gefragt wird, sobald das Dokument da ist (nur im Lade-Thread). */
    internal var otherNotes: String? = null
    /** Stand der Datei, die gerade geöffnet wird, wenn ein anderes Programm sie umgebaut hat und noch nicht danach gefragt wurde ([askRebuilt]; nur im Lade-Thread). */
    internal var rebuilt: String? = null
    /** Kollision gemeldet, Antwort steht aus: so lange nicht automatisch speichern. */
    internal val clashPending = HashSet<String>()
    internal val sessions get() = panes.mapNotNull { it.s }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Sprache vor allen Texten festlegen
        L.init(this)
        super.onCreate(savedInstanceState)
        applyOrientation(this)
        noFullscreenIme(this)
        CrashLog.install(this)
        imeWanted(false)
        applyAxisTicks()
        // 0.18.0/0.18.1 betteten beim Speichern die Schrift für getippten Text nicht ein: diese PDFs beim nächsten
        // Speichern (automatisch beim Öffnen/Verlassen) neu schreiben
        if (!prefs.getBoolean("fix0182", false)) {
            val e = prefs.edit()
            for ((k, v) in prefs.all) if (k.startsWith("exSaved_") && ((v as? Long) ?: 0L) > 1_794_949_000_000L)
                e.putBoolean("pdfDirty_" + k.removePrefix("exSaved_"), true)
            e.putBoolean("fix0182", true).apply()
        }
        // ein beim letzten Mal abgebrochenes Überschreiben einer PDF zu Ende bringen
        val appCtx = applicationContext
        sharedIo.execute { runCatching { PendingWrites.recover(appCtx) } }
        registerBack()
        Fonts.init(this)
        Ui.load(this)
        setContentView(R.layout.activity_editor)
        fitSystemBars()
        // nur Debug-App: Zoomen per adb (der Emulator kann kein Zwei-Finger-Zoomen einspeisen)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            dbgZoom = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context, i: Intent) { active.view.zoomBy(i.getFloatExtra("f", 1.25f)) }
            }
            val f = android.content.IntentFilter("de.belm.pdfcanvas.DBG_ZOOM")
            // ab Android 13 Pflicht anzugeben (sonst Absturz ab 14); exportiert, damit adb ihn erreicht
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(dbgZoom, f, RECEIVER_EXPORTED) else registerReceiver(dbgZoom, f)
        }
        // jedes Eingabefeld im Editor (Graph, Rechner, Umrechner …) bekommt die Tastatur – die Sperre gilt nur fürs Schreiben auf der Seite
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, now ->
            // nur nach Antippen: rutscht der Fokus von selbst weiter (Textfeld geschlossen), keine Tastatur aufmachen
            // (Fokus kommt erst beim Loslassen – also ab dem letzten Hoch gemessen, auch bei langem Drücken)
            if (now is android.widget.EditText && android.os.SystemClock.uptimeMillis() - lastTouchUp < 600 && touchedOn(now)) {
                imeWanted(true)
                askIme(now)
            // Weiter zum nächsten Feld (Tastatur „Weiter“/Tab) behält die Tastatur
            } else if (old is android.widget.EditText && now !is android.widget.EditText && textEdit == null) imeWanted(false)
        }
        store = Store(this)
        ui = PopupUi(this)
        root = findViewById(R.id.editorRoot)
        keysGoToPage()
        // Leisten weichen der Werkzeugleiste aus – bei jedem Layout (Drehen, Dock wechseln, Leiste ein-/ausblenden)
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> avoidToolbar() }
        panesRow = findViewById(R.id.panes)
        selBar = findViewById(R.id.selBar)
        // passt sie nicht ganz neben die Werkzeugleiste, sieht man am ausgeblendeten Rand, dass sie seitlich weitergeht
        selBar.isHorizontalFadingEdgeEnabled = true; selBar.setFadingEdgeLength((28 * resources.displayMetrics.density).toInt())
        selItems = findViewById(R.id.selItems)
        selCount = findViewById<TextView>(R.id.selCount).apply { setTextColor(Ui.TEXT2); fontFeatureSettings = "tnum" }
        selBar.background = GradientDrawable().apply { setColor(Ui.DEEP); cornerRadius = 16 * ui.d; setStroke(ui.d.toInt().coerceAtLeast(1), Ui.LINE_STRONG) }
        searchBar = findViewById(R.id.searchBar)
        buildSearchBar()
        buildTtsBar()
        cfg = ToolConfig(prefs).apply { load() }
        shapeCircuit = cfg.shapeKind.circuit
        currentTool = Tool.of(prefs.getString("tool", "pen")!!).let { if (it == Tool.ERASER || it == Tool.LASSO) Tool.PEN else it }
        autoPdf = prefs.getBoolean("autoPdf", true)
        gridInPdf = prefs.getBoolean("gridInPdf2", true)
        penGroup = prefs.getBoolean("penGroup", false)
        keepScreen(prefs.getBoolean("keepOn", true))
        // neues Werkzeug einmalig auch in eine schon eingerichtete Leiste
        if (!prefs.getBoolean("snipAdded", false)) {
            if (prefs.getString("barItems", null) != null) loadSlots().toMutableList().let { k ->
                if ("snip" !in k) { k.add(if ("lasso" in k) k.indexOf("lasso") + 1 else k.size, "snip"); saveSlots(k) }
            }
            prefs.edit().putBoolean("snipAdded", true).apply()
        }
        if (!prefs.getBoolean("tableAdded", false)) {
            if (prefs.getString("barItems", null) != null) loadSlots().toMutableList().let { k ->
                if ("table" !in k) { k.add(if ("text" in k) k.indexOf("text") + 1 else k.size, "table"); saveSlots(k) }
            }
            prefs.edit().putBoolean("tableAdded", true).apply()
        }
        if (!prefs.getBoolean("underlineAdded", false)) {
            if (prefs.getString("barItems", null) != null) loadSlots().toMutableList().let { k ->
                if ("underline" !in k && k.none { it.startsWith("underline:") }) {
                    val idx = k.indexOfFirst { it == "hilite" || it.startsWith("hilite:") }
                    k.add(if (idx >= 0) idx + 1 else k.size, "underline:0")
                    saveSlots(k)
                }
            }
            prefs.edit().putBoolean("underlineAdded", true).apply()
        }
        hiliteMode = currentTool == Tool.HILITE || (currentTool != Tool.MARKER && prefs.getBoolean("hiliteMode", false))
        cfg.hiliting = currentTool == Tool.HILITE
        smartTool = currentTool == Tool.MARKER && prefs.getBoolean("smartTool", false)
        cfg.smarting = smartTool
        runCatching { JSONArray(prefs.getString("tabs", "[]")).let { a -> for (i in 0 until a.length()) tabs.add(a.getString(i)) } }
        tabs.retainAll { store.pdfFile(it).exists() }

        splitRatio = prefs.getFloat("splitRatio", 0.5f).coerceIn(0.2f, 0.8f)
        active = addPane()
        buildToolbar()
        buildSelectionBar()
        root.viewTreeObserver.addOnGlobalLayoutListener { updateOverlayExclusions() }
        // Drehen: Leiste anpassen, Splitscreen nebeneinander (quer) oder untereinander (hoch).
        // Nur bei geänderter Breite – die Tastatur (adjustResize) ändert nur die Höhe.
        root.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) root.post { bar.build(); orientPanes() }
        }
        updateToolUi()
        refreshUiTheme(nightActiveNow())

        // nach Neustart durch das System (z. B. während der Kamera beendet): Fenster und offene Auswahl wiederherstellen
        val st = savedInstanceState
        val restored = st?.getStringArray("paneShas")?.map { if (it.isNotEmpty() && store.pdfFile(it).exists()) it else "" }.orEmpty().take(2)
        if (st != null && restored.any { it.isNotEmpty() }) {
            restored.forEachIndexed { i, sh -> val p = if (i == 0) active else addPane(); if (sh.isNotEmpty()) open(p, sha = sh) }
            pendingPane = panes.getOrNull(st.getInt("pendingPane", -1))
            pendingRemoveOnCancel = st.getBoolean("pendingRemoveOnCancel", false)
            // leeres Fenster ohne offene Auswahl dafür: wieder zu
            panes.toList().forEachIndexed { i, p -> if (restored[i].isEmpty() && p !== pendingPane && panes.size > 1) closeSplit(p) }
            activate(panes.getOrNull(st.getInt("activePane", 0)) ?: panes[0])
            photoFile = st.getString("photoFile")?.let(::File)
            pendingTargetSha = st.getString("pendingTargetSha")
            pendingNewPageAfter = st.getInt("newPageAfter", -1).takeIf { it >= 0 || it == NOTEBOOK_PAPER }
            closing = st.getBoolean("closing", false)
            return
        }

        if (!openFrom(intent)) { toast(L.t("Keine Datei übergeben"), long = true); finish() }
    }

    /** Das im Aufruf genannte Dokument im aktiven Fenster öffnen; false, wenn keins genannt ist. */
    private fun openFrom(intent: Intent): Boolean {
        val extraSha = intent.getStringExtra(EXTRA_SHA)?.takeIf { store.pdfFile(it).exists() }
        val uri: Uri? = intent.data ?: intent.getStringExtra(EXTRA_URI)?.takeIf { !it.startsWith("nextcloud:") }?.let(Uri::parse)
        val ncFile = intent.getStringExtra(EXTRA_NC_FILE)?.let(::File)
        if (ncFile == null && extraSha == null && uri == null) return false
        uploadAfterOpen = intent.getBooleanExtra(EXTRA_UPLOAD, false)
        when {
            ncFile != null -> open(active, ncFile = ncFile, ncPath = intent.getStringExtra(EXTRA_NC_PATH), ncEtag = intent.getStringExtra(EXTRA_NC_ETAG),
                ncAcc = intent.getStringExtra(EXTRA_NC_ACC) ?: "")
            extraSha != null -> open(active, sha = extraSha)
            else -> {
                // dieselbe Datei ist schon offen und unverändert: nur dorthin wechseln statt neu zu laden
                val known = store.recents().firstOrNull { it.uri == uri.toString() }?.sha
                val there = panes.firstOrNull { known != null && it.s?.sha == known }
                if (there != null) activate(there)
                if (there == null) open(active, uri = uri)
                // ob sich die Datei geändert hat, im Hintergrund fragen: offline hängt der Anbieter sonst die Oberfläche auf
                else io.execute {
                    val st = fileStamp(uri!!)
                    main.post {
                        if (!isDestroyed && there in panes && there.s?.sha == known && st != null && st != prefs.getString("inStamp_$known", null)) open(there, uri = uri)
                    }
                }
            }
        }
        return true
    }

    /** Der Editor läuft schon („Öffnen mit“ aus einer anderen App, Bibliothek): kein zweiter – das Dokument kommt als Tab dazu. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (isFinishing) return
        if (popup?.isShowing == true) popup?.dismiss()
        textEdit?.commit?.invoke()
        if (openFrom(intent)) {
            setIntent(intent)
            if (finishAfterExport || exporting.isNotEmpty()) { finishAfterExport = false; finishCancelled = true }
        }
    }

    // =====================================================================
    // Fenster & Tabs
    // =====================================================================

    internal fun addPane(): Pane {
        val p = Pane()
        if (panes.isNotEmpty()) panesRow.addView(splitHandle())
        panes.add(p)
        panesRow.addView(p.frame, LinearLayout.LayoutParams(0, -1, 1f))
        orientPanes()
        // Menü-Knopf je nach Leisten-Seite ausrichten (wie bei den übrigen Fenstern)
        if (::bar.isInitialized) placeOverlays()
        return p
    }

    /** Anteil des ersten Fensters im Splitscreen (Trenner in der Mitte ziehen). */
    internal var splitRatio = 0.5f

    /** Trenner zwischen den Fenstern: Linie mit Griff, ziehen verschiebt die Aufteilung, tippen öffnet das Menü. */
    internal fun splitHandle(): View = object : View(this) {
        val line = android.graphics.Paint().apply { color = Ui.LINE_STRONG }
        val grip = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        var dragging = false
        var downX = 0f; var downY = 0f; var moved = false
        val slop = android.view.ViewConfiguration.get(this@EditorActivity).scaledTouchSlop
        override fun onDraw(c: android.graphics.Canvas) {
            line.color = Ui.LINE_STRONG
            val vertical = panesRow.orientation == LinearLayout.VERTICAL
            val cx = width / 2f; val cy = height / 2f
            if (vertical) c.drawRect(0f, cy - ui.d / 2, width.toFloat(), cy + ui.d / 2, line)
            else c.drawRect(cx - ui.d / 2, 0f, cx + ui.d / 2, height.toFloat(), line)
            grip.color = if (dragging) Ui.ACCENT else Ui.MUTED
            val l = 22 * ui.d; val t = 2 * ui.d
            if (vertical) c.drawRoundRect(cx - l, cy - t, cx + l, cy + t, t, t, grip)
            else c.drawRoundRect(cx - t, cy - l, cx + t, cy + l, t, t, grip)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val vertical = panesRow.orientation == LinearLayout.VERTICAL
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dragging = true; moved = false; downX = e.rawX; downY = e.rawY; invalidate() }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && kotlin.math.hypot(e.rawX - downX, e.rawY - downY) < slop) return true
                    moved = true
                    val loc = IntArray(2); panesRow.getLocationOnScreen(loc)
                    val pos = if (vertical) e.rawY - loc[1] else e.rawX - loc[0]
                    val total = (if (vertical) panesRow.height else panesRow.width).toFloat()
                    splitRatio = (pos / total).coerceIn(0.2f, 0.8f)
                    orientPanes()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false; invalidate()
                    if (moved) prefs.edit().putFloat("splitRatio", splitRatio).apply()
                    else if (e.actionMasked == MotionEvent.ACTION_UP) splitMenu(this, e.rawX, e.rawY)
                }
            }
            return true
        }
    }.apply { setBackgroundColor(Ui.DEEP) }

    internal fun orientPanes() {
        // nach der Geräte-Ausrichtung, nicht nach root (das schrumpft bei offener Tastatur)
        val vertical = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT && panes.size > 1
        panesRow.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val hw = (14 * ui.d).toInt()
        var k = 0
        for (i in 0 until panesRow.childCount) {
            val v = panesRow.getChildAt(i)
            val isPane = panes.any { it.frame === v }
            v.layoutParams = if (isPane) {
                val w = if (panes.size < 2) 1f else if (k++ == 0) splitRatio else 1f - splitRatio
                if (vertical) LinearLayout.LayoutParams(-1, 0, w) else LinearLayout.LayoutParams(0, -1, w)
            } else {
                if (vertical) LinearLayout.LayoutParams(-1, hw) else LinearLayout.LayoutParams(hw, -1)
            }
            if (!isPane) v.invalidate()
        }
        if (::bar.isInitialized) { placeOverlays(); panes.forEach { updateLabel(it) } }
    }

    /** Fenster mit dem einen Menü-Knopf: oben links; bei Leiste links das rechte Fenster (Knopf rechts oben). */
    internal fun menuPane(): Pane =
        if (panesRow.orientation == LinearLayout.HORIZONTAL && ::bar.isInitialized && bar.dock == Dock.LEFT) panes.last() else panes.first()

    internal fun activate(p: Pane) {
        if (!::active.isInitialized || active === p) { if (::active.isInitialized) panes.forEach { it.showActive(it === active) }; return }
        active.view.clearSelection()
        // Vorlesen gehört zum Fenster: beim Wechsel aufhören (sonst liefe es auf dem alten View weiter bzw. ein
        // Schließen des anderen Fensters würde es abbrechen)
        stopSpeaking()
        // Suchtreffer gehören zum Dokument des vorigen Fensters – sonst sprängen Weiter/Zurück im anderen
        if (searchBar.visibility == View.VISIBLE) closeSearchNav()
        active = p
        panes.forEach { it.showActive(it === active); updateLabel(it) }
        updateUndo(); updateSaveBadge()
        // Lineal-Knopf zeigt den Stand des jetzt aktiven Fensters
        if (::bar.isInitialized) updateToolUi()
    }

    internal fun updateOverlayExclusions() {
        val r = RectF()
        for (p in panes) {
            bar.bounds(r)
            val loc = IntArray(2); p.frame.getLocationInWindow(loc)
            val rl = IntArray(2); root.getLocationInWindow(rl)
            r.offset(-(loc[0] - rl[0]).toFloat(), -(loc[1] - rl[1]).toFloat())
            p.overlay.exclude.set(r)
        }
    }

    internal fun saveTabs() = prefs.edit().putString("tabs", JSONArray(tabs).toString()).apply()

    internal fun nameOf(sha: String) = store.recent(sha)?.name ?: "Dokument.pdf"

    private var dbgZoom: android.content.BroadcastReceiver? = null
    internal var pendingPane: Pane? = null
    internal var pendingRemoveOnCancel = false

    // ---- Leiste: frei zusammenstellbare Favoriten (wie bei Xodo) ----
    // Einträge: "pen:<i>" / "marker:<i>" (je ein eigener Stil, mehrfach möglich), sonst ein Werkzeug oder eine Aktion.

    internal class Slot(val key: String, val btn: ToolButton)
    internal val slots = ArrayList<Slot>()
    internal var shapeCircuit = false

    internal var undoBtn: ToolButton? = null
    internal var redoBtn: ToolButton? = null

    /** Womit gerade geschrieben wird – für „Letztes Werkzeug“ und den Radierer auf Fingertipp. */
    internal data class ToolState(val tool: Tool, val snip: Boolean, val idx: Int, val shape: Shape?, val smart: Boolean = false)
    internal var toolNow: ToolState? = null
    internal var toolPrev: ToolState? = null

    // ---- Seitenzählung von Hand: auf welcher PDF-Seite die aufgedruckte Seite 1 steht (1 = keine eigene Zählung) ----
    internal val pageOffs = HashMap<String, Int>()
    // ---- Leiste bearbeiten: oben die Leiste (ziehen = sortieren, ✕ oder nach unten ziehen = entfernen),
    //      unten alle Werkzeuge (antippen oder hochziehen = hinzufügen; Stift und Marker beliebig oft) ----

    internal class DragTag(val fromBar: Boolean, val index: Int, val key: String)

    // =====================================================================
    // Navigation, Tabs, Rechner, Menü
    // =====================================================================

    /** Offene Papier-Auswahl von „Neue Seite“ oder „Heft-Papier“. */
    internal var paperPicker: PaperPicker? = null

    /** „Neue Seite“ bei einer bestimmten Stelle: gilt über die Vorlagen-Auswahl hinweg. */
    internal var pendingNewPageAfter: Int? = null

    // ---- Foto direkt auf die Seite ----

    internal var photoFile: File? = null

    /** Zuletzt offene Rubrik der Einstellungen. */
    internal var settingsPage = 0

    // =====================================================================
    // Bilder
    // =====================================================================

    internal val imgDir by lazy { File(filesDir, "img").apply { mkdirs() } }

    /** Bilder, die gerade im Hintergrund geladen werden. */
    internal val imgLoading = HashSet<String>()
    /** Wann ein Bild zuletzt im Hintergrund fertig wurde. */
    internal val imgArrived = HashMap<String, Long>()
    internal val imgExec = Executors.newSingleThreadExecutor()
    internal val imgCache = object : android.util.LruCache<String, android.graphics.Bitmap>(48 shl 20) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }

    // =====================================================================
    // Seiten exportieren
    // =====================================================================

    internal var pendingPagesJob: ((Uri) -> Unit)? = null

    // ---- Auswahl-Leiste ----

    internal lateinit var cropBtn: ToolButton
    internal lateinit var recolorBtn: ToolButton

    internal var dragImg: android.widget.ImageView? = null
    internal val dragRect = android.graphics.RectF()

    /** App-eigene Zwischenablage (Striche, Texte, Bilder) – gilt für alle Dokumente und beide Fenster. */
    internal var clipboard: DocumentView.Clip? = null

    // ---- Text / Formel / Code: live auf dem Papier tippen ----

    /** Laufende Texteingabe (null = keine). [commit] übernimmt, [cancel] verwirft, [resume] tippt nach einem Fenster darüber weiter, [put] trägt den jetzigen Text in eine Kopie der Notizen ein; [view]: wo getippt wird. */
    internal class TextEdit(val commit: () -> Unit, val cancel: () -> Unit, val view: DocumentView? = null, val put: (DocState) -> Unit = {}, val resume: () -> Unit = {})
    internal var textEdit: TextEdit? = null
    /** Während des Tippens auf dem Papier: Cursor an eine Stelle setzen. */
    internal var textCursor: ((Int) -> Unit)? = null

    // =====================================================================
    // Speichern: Notizen (immer) + PDF (automatisch oder per Knopf)
    // =====================================================================

    /** Dokumente mit geplanter PDF-Sicherung (der Termin wird durch weiteres Schreiben nicht verschoben). */
    internal val pdfPending = HashSet<String>()

    internal var pendingTargetSha: String? = null

    internal var uploadAfterOpen = false

    @Deprecated("Activity-API ohne AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        awaitingResult = false
        when (requestCode) {
            REQ_FONT -> {
                if (resultCode == RESULT_OK) data?.data?.let { u ->
                    runCatching { FontLib.import(this, u, store.displayName(u)) }
                        .onSuccess { key -> prefs.edit().putString("textFont", key).apply(); toast(L.t("Schrift hinzugefügt – beim nächsten Text ist sie gewählt"), long = true) }
                        .onFailure { toast(it.message ?: L.t("Schrift lässt sich nicht lesen"), long = true) }
                }
            }
            REQ_TEMPLATE -> {
                val after = pendingNewPageAfter; pendingNewPageAfter = null
                if (resultCode == RESULT_OK) data?.data?.let { u ->
                    val name = store.displayName(u).removeSuffix(".pdf")
                    Thread {
                        val r = runCatching { Templates.add(this, u, name) }
                        main.post {
                            if (isDestroyed) return@post
                            // Dialog noch offen: dort auswählen; sonst (App wurde neu aufgebaut) wieder öffnen
                            r.onSuccess { id ->
                                paperPicker?.templateAdded(id) ?: run {
                                    if (active.s != null) { if (after == NOTEBOOK_PAPER) notebookPaperDialog(id) else newPageDialog(after, id) }
                                }
                            }
                                .onFailure { toast(L.t("Vorlage lässt sich nicht lesen: {0}", it.deutsch()), long = true) }
                        }
                    }.start()
                }
            }
            REQ_EXPORT -> {
                val sha = pendingTargetSha
                pendingTargetSha = null
                if (resultCode == RESULT_OK && sha != null) {
                    val uri = data?.data ?: run {
                        sessions.firstOrNull { it.sha == sha }?.let { cancelClosing(it) }
                        closing = false; return
                    }
                    store.takePermission(uri, write = true)
                    store.recent(sha)?.let { store.touchRecent(it.uri, it.name, sha, uri.toString()) }
                    // die neue Datei ist noch leer: bis sie geschrieben ist, als ungespeichert führen
                    setPdfDirty(sha, true)
                    val live = sessions.firstOrNull { it.sha == sha }
                    if (live != null) runExport(live, quiet = false, thenFinish = closing)
                    // App war während der Dateiauswahl beendet: das Dokument lädt erst noch – danach schreiben
                    else panes.firstOrNull { it.s == null || it.s?.sha == sha }?.onLoaded?.add {
                        sessions.firstOrNull { it.sha == sha }?.let { runExport(it, quiet = false, thenFinish = closing) }
                    }
                } else if (sha != null) {
                    // Android-Dateiauswahl abgebrochen: beim Schließen wieder als ungespeichert führen
                    sessions.firstOrNull { it.sha == sha }?.let { cancelClosing(it) }
                }
                closing = false
            }
            REQ_IMAGE -> {
                val p = pendingPane; pendingPane = null
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null && p != null) insertImage(p, uri)
                else p?.view?.imageAt = null // „Bild hier“ abgebrochen: Stelle vergessen
            }
            REQ_CAMERA -> {
                val p = pendingPane; pendingPane = null
                val f = photoFile; photoFile = null
                if (resultCode == RESULT_OK && f != null && f.length() > 0 && p != null) insertImage(p, Uri.fromFile(f), f)
                else { f?.delete(); p?.view?.imageAt = null }
            }
            REQ_PAGES -> {
                val uri = data?.data
                val job = pendingPagesJob; pendingPagesJob = null
                if (resultCode == RESULT_OK && uri != null && job != null) job(uri)
                else finishPendingSave(if (resultCode == RESULT_OK) uri else null)
            }
            REQ_OPEN -> {
                val p = pendingPane ?: return
                pendingPane = null
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null && p in panes) open(p, uri = uri)
                else if (pendingRemoveOnCancel && p.s == null) closeSplit(p)
            }
        }
    }

    // ---- Schließen ----

    internal var closing = false

    /** WebDAV-Upload im Hintergrund ging nicht: nur einmal melden, bis es wieder klappt. */
    internal var ncFailTold = false
    /** Dokumente, bei denen schon gesagt wurde, dass die Notizen nicht hochgingen (kein Netzproblem) – einmal je Sitzung. */
    internal val ncInkFailTold = HashSet<String>()
    /** Dokumente, deren Anmeldung der Server abgelehnt hat: bis zur Rückkehr in den Editor (Zugang geändert?) nicht von selbst wieder probieren. */
    internal val ncRefused = HashSet<String>()

    /** „Zurück zur Bibliothek“ gewählt: auch bei einer von außen geöffneten PDF in die Bibliothek, nicht zur vorigen App. */
    internal var toLibrary = false

    override fun finish() {
        // die Bibliothek hat den Editor geholt, liegt aber nicht (mehr) darunter: dorthin zurück statt aus der App
        if (isTaskRoot && (intent.action != Intent.ACTION_VIEW || toLibrary)) runCatching { startActivity(Intent(this, LibraryActivity::class.java)) }
        awaitingResult = false   // (setzt auch das startActivity eben) – hier geht es wirklich hinaus: onPause speichert, was noch aussteht
        // gleich wieder geöffnet, liest ein neuer Editor den Stand von jetzt
        panes.forEach { it.s?.gone = true }
        super.finish()
    }

    private var backCb: Any? = null

    private fun registerBack() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val cb = android.window.OnBackInvokedCallback { handleBack() }
            backCb = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
    }

    private fun handleBack() {
        // Fassungs-Vorschau zuerst beenden – auch über die Zurück-Geste (API 33+), nicht nur über onBackPressed
        previewExit?.let { it(); return }
        if (popup?.isShowing == true) { popup?.dismiss(); return }
        if (searchBar.visibility == View.VISIBLE) { closeSearchNav(); return }
        textEdit?.let { it.commit(); return }
        // erst die Auswahl aufheben, nicht gleich das Dokument verlassen
        if (active.view.sel != null) { active.view.clearSelection(); return }
        close()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Activity-API ohne AndroidX")
    override fun onBackPressed() {
        handleBack()
    }

    internal fun buildTtsBar() {
        val d = ui.d
        fun px(v: Float) = (v * d).toInt()
        ttsIcons.clear()
        // zwei Zeilen: oben der aktuelle Satz + Springen-Art + Schließen, unten die Bedienung (passt auch auf schmale Handys)
        ttsBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            elevation = 8 * d
            setPadding(px(12f), px(8f), px(8f), px(8f))
            visibility = View.GONE
        }
        fun icon(res: Int, size: Float, onClick: () -> Unit) = android.widget.ImageView(this).apply {
            setImageResource(res)
            val p = px(if (size >= 44f) 11f else 8f); setPadding(p, p, p, p)
            background = getDrawable(R.drawable.bar_button)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(px(size), px(size))
            ttsIcons.add(this)
        }
        // Zeile 1
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        ttsLabel = TextView(this).apply {
            textSize = 13f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        top.addView(ttsLabel, LinearLayout.LayoutParams(0, -2, 1f))
        ttsModeTv = TextView(this).apply {
            textSize = 12f; gravity = Gravity.CENTER; paint.isFakeBoldText = true
            setPadding(px(10f), px(5f), px(10f), px(5f))
            setOnClickListener {
                prefs.edit().putString("ttsSkip", if (skipByPage()) "satz" else "seite").apply()
                updateSpeechButtons()
            }
        }
        top.addView(ttsModeTv, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8f); marginEnd = px(4f) })
        top.addView(icon(R.drawable.ic_close, 32f) { stopSpeaking() })
        ttsBar.addView(top, LinearLayout.LayoutParams(-1, -2))
        // Zeile 2
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        ttsPrevBtn = icon(R.drawable.ic_prev, 40f) { speechSkip(-1) }
        ttsPlayBtn = icon(R.drawable.ic_pause, 44f) { speechPauseToggle() }
        ttsNextBtn = icon(R.drawable.ic_next, 40f) { speechSkip(1) }
        row.addView(ttsPrevBtn); row.addView(ttsPlayBtn); row.addView(ttsNextBtn)
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(icon(R.drawable.ic_minus, 36f) { speechRate(-0.25f) })
        ttsRateTv = TextView(this).apply { textSize = 13f; gravity = Gravity.CENTER; fontFeatureSettings = "tnum"; setOnClickListener { speechRateReset() } }
        row.addView(ttsRateTv, LinearLayout.LayoutParams(px(48f), px(36f)))
        row.addView(icon(R.drawable.ic_add, 36f) { speechRate(0.25f) })
        ttsBar.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f) })
        // an der Leiste (nicht an den Knöpfen) ziehen verschiebt sie
        var grabX = 0f; var grabY = 0f
        ttsBar.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { grabX = e.rawX - v.translationX; grabY = e.rawY - v.translationY; true }
                android.view.MotionEvent.ACTION_MOVE -> { v.translationX = e.rawX - grabX; v.translationY = e.rawY - grabY; clampTts(); true }
                else -> true
            }
        }
        root.addView(ttsBar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(px(12f), px(16f), px(12f), px(12f)) })
        styleTtsBar()
    }

    /** Farben der Vorlese-Leiste (nach dem Bauen und bei jedem Themenwechsel). */
    internal fun styleTtsBar() {
        val d = ui.d
        ttsBar.background = GradientDrawable().apply { setColor(Ui.DEEP); cornerRadius = 18 * d; setStroke(d.toInt().coerceAtLeast(1), Ui.LINE_STRONG) }
        ttsLabel.setTextColor(Ui.TEXT2)
        getDrawable(R.drawable.ic_grip)?.mutate()?.let { g ->
            val s = (18 * d).toInt(); g.setBounds(0, 0, s, s); g.setTint(Ui.MUTED)
            ttsLabel.setCompoundDrawablesRelative(g, null, null, null); ttsLabel.compoundDrawablePadding = (6 * d).toInt()
        }
        ttsRateTv.setTextColor(Ui.TEXT)
        ttsModeTv.setTextColor(Ui.ACCENT)
        ttsModeTv.background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 12 * d; setStroke(d.toInt().coerceAtLeast(1), Ui.LINE) }
        for (iv in ttsIcons) iv.imageTintList = android.content.res.ColorStateList.valueOf(Ui.TEXT)
        // Abspielen/Pause: gefüllter Akzent-Kreis
        ttsPlayBtn.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.ACCENT) }
        ttsPlayBtn.imageTintList = android.content.res.ColorStateList.valueOf(Ui.PRIMARY_TEXT)
        updateSpeechButtons()
    }

    internal fun buildSearchBar() {
        searchBar.background = GradientDrawable().apply { setColor(Ui.DEEP); cornerRadius = 16 * ui.d; setStroke(ui.d.toInt().coerceAtLeast(1), Ui.LINE_STRONG) }
        fun iconBtn(icon: Int, desc: String, f: () -> Unit) = ToolButton(this, icon, desc).apply {
            val s = (40 * ui.d).toInt()
            layoutParams = LinearLayout.LayoutParams(s, s)
            setOnClickListener { f() }
            searchBar.addView(this)
        }
        iconBtn(R.drawable.ic_prev, L.t("Vorheriger Treffer")) { stepSearchNav(-1) }
        searchCountTv = TextView(this).apply {
            textSize = 13f; setTextColor(Ui.TEXT); fontFeatureSettings = "tnum"
            setPadding((10 * ui.d).toInt(), (8 * ui.d).toInt(), (10 * ui.d).toInt(), (8 * ui.d).toInt())
            background = getDrawable(R.drawable.bar_button)
            setOnClickListener { showNav(1) }
        }
        searchBar.addView(searchCountTv)
        iconBtn(R.drawable.ic_next, L.t("Nächster Treffer")) { stepSearchNav(1) }
        iconBtn(R.drawable.ic_close, L.t("Suche schließen")) { closeSearchNav() }
    }

    internal fun startSearchNav(query: String, hits: List<NavPanel.SearchHit>, index: Int) {
        searchQuery = query
        searchHits = hits
        if (hits.isEmpty()) { closeSearchNav(); return }
        searchBar.visibility = View.VISIBLE
        goToSearchHit(index.coerceIn(0, hits.size - 1))
    }

    internal fun stepSearchNav(delta: Int) {
        if (searchHits.isEmpty()) return
        val next = ((searchIdx + delta) % searchHits.size + searchHits.size) % searchHits.size
        goToSearchHit(next)
    }

    private fun goToSearchHit(idx: Int) {
        searchIdx = idx
        val h = searchHits[idx]
        searchCountTv.text = L.t("{0} / {1} · S. {2}", idx + 1, searchHits.size, h.disp + 1)
        active.view.goToPage(h.disp)
        val ink = h.inkRect
        if (ink != null) {
            // Handschrift: die erkannte Zeile markieren
            val r = floatArrayOf(ink.left - 2f, ink.top - 2f, ink.right + 2f, ink.bottom + 2f)
            active.view.showSearchRects(h.disp, r, r)
        } else active.view.showSearchHitAt(h.disp, h.needle, h.occIdx)
    }

    internal fun closeSearchNav() {
        searchBar.visibility = View.GONE
        searchHits = emptyList()
        panes.forEach { it.view.clearSearchHighlight() }
    }

    override fun onPause() {
        super.onPause()
        if (::cfg.isInitialized) cfg.flush()
        OfflineSync.unwatch(this, netWatch); netWatch = null
        main.removeCallbacks(nightTick)
        textEdit?.commit?.invoke()
        panes.forEach { it.view.clearTextSel() }
        // eigene Auswahl (Bild, Kamera, Speichern unter …) oder Neuaufbau: nur Notizen sichern, keine PDF + „Gespeichert“
        val leaving = !awaitingResult && !isChangingConfigurations
        for (p in panes) {
            val s = p.s ?: continue
            saveInk(s)
            prefs.edit().putInt("page_${s.sha}", p.view.currentPage()).apply()
            // beim Verlassen/Schließen: PDF sofort aktualisieren
            if (leaving && autoPdf && pdfDirty(s.sha) && hasTarget(s.sha)) runExport(s, quiet = true)
            if (isFinishing) flushNotes(s)
        }
    }

    override fun onStop() {
        super.onStop()
        // onPause hat das Sichern nur angestoßen: kurz warten, bis es auf der Platte ist – wird die App gleich danach
        // weggewischt (Prozess beendet), wären die letzten Striche sonst weg
        runCatching { inkIo.submit(Runnable {}).get(2, java.util.concurrent.TimeUnit.SECONDS) }
    }

    /** Zuletzt automatisch angewandter Nachtmodus (null: noch keiner / von Hand). */
    internal var lastAutoNight: Boolean? = null
    private val nightTick = object : Runnable {
        override fun run() { applyNight(); main.postDelayed(this, 60_000) }
    }

    internal fun refreshUiTheme(nightOn: Boolean = nightActiveNow()) {
        Ui.load(this, nightOverride = nightOn)
        root.setBackgroundColor(Ui.DESK)
        window.statusBarColor = Ui.DEEP
        systemBarColor(Ui.DEEP)
        window.navigationBarColor = Ui.DEEP
        applyStatusBar()
        selBar.background = GradientDrawable().apply { setColor(Ui.DEEP); cornerRadius = 16 * ui.d; setStroke(ui.d.toInt().coerceAtLeast(1), Ui.LINE_STRONG) }
        selCount.setTextColor(Ui.TEXT2)
        for (i in 0 until selItems.childCount) selItems.getChildAt(i).invalidate()
        searchBar.background = GradientDrawable().apply { setColor(Ui.DEEP); cornerRadius = 16 * ui.d; setStroke(ui.d.toInt().coerceAtLeast(1), Ui.LINE_STRONG) }
        searchCountTv.setTextColor(Ui.TEXT)
        for (i in 0 until searchBar.childCount) searchBar.getChildAt(i).invalidate()
        styleTtsBar()
        panes.forEach { it.refreshTheme() }
        for (i in 0 until panesRow.childCount) {
            val v = panesRow.getChildAt(i)
            if (panes.none { it.frame === v }) { v.setBackgroundColor(Ui.DEEP); v.invalidate() }
        }
        if (::bar.isInitialized) {
            bar.build()
            if (chromeHidden) bar.setVisible(false)
            updateToolUi()
            updateUndo()
        }
    }

    override fun onResume() {
        super.onResume()
        // Ausrichtung kann in der Bibliothek geändert worden sein
        applyOrientation(this)
        awaitingResult = false; ncRefused.clear()
        Smoothing.level = prefs.getInt("smooth", 2)
        // einmalig erklären, was das Pünktchen und die Zahl am Menü-Knopf bedeuten
        if (!prefs.getBoolean("pillHintShown", false)) {
            prefs.edit().putBoolean("pillHintShown", true).apply()
            main.postDelayed({
                if (!isDestroyed) toast(L.t("Menü-Knopf oben links: Zahl = offene Tabs, Punkt = noch nicht gespeichert"), long = true)
            }, 3000)
        }
        refreshUiTheme()
        main.removeCallbacks(nightTick); nightTick.run()
        // in einem anderen Programm (Xodo …) geändert, während die App im Hintergrund war: gleich übernehmen
        adoptTargetChanges()
        // wieder Netz: offline geschriebene Notizen der WebDAV-Skripte hochladen (offene Dokumente über ihre eigene Warteschlange)
        netWatch = OfflineSync.watch(this) {
            main.post {
                if (isDestroyed) return@post
                // offene Dokumente: mit dem Server abgleichen (holt Änderungen anderer Geräte, lädt eigene hoch, führt zusammen)
                for (p in panes) { val ps = p.s ?: continue; if (ncLinked(ps.sha) && ps.sha !in clashPending && !ps.superseded) syncNotes(p, ps) }
                val skip = sessions.map { it.sha }.toSet()
                // eigener Faden: hängt der Server, wartet das Speichern der PDF (io) nicht dahinter
                Thread({ OfflineSync.pushPending(this, skip) }, "offline-push").start()
            }
        }
    }

    /** Anmeldung für „wieder Netz“ (siehe [OfflineSync]) */
    private var netWatch: Any? = null

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        applyStatusBar()
        // nach einem Fenster (Tabelle einfügen, Rückfrage, eigene Größe …) weitertippen: die Tastatur geht erst auf, wenn es zu ist
        textEdit?.resume?.invoke()
    }

    /** Merken, dass wir selbst etwas geöffnet haben (alle startActivityForResult-Varianten laufen hier durch). */
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        awaitingResult = true
        try { super.startActivityForResult(intent, requestCode, options) } catch (e: RuntimeException) { awaitingResult = false; throw e }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        // falls das System die App im Hintergrund beendet (EMUI, Kamera): Fenster und offene Auswahl merken
        out.putStringArray("paneShas", panes.map { it.s?.sha ?: "" }.toTypedArray())
        out.putInt("activePane", panes.indexOf(active).coerceAtLeast(0))
        out.putInt("pendingPane", pendingPane?.let { panes.indexOf(it) } ?: -1)
        out.putBoolean("pendingRemoveOnCancel", pendingRemoveOnCancel)
        photoFile?.let { out.putString("photoFile", it.path) }
        pendingTargetSha?.let { out.putString("pendingTargetSha", it) }
        pendingNewPageAfter?.let { out.putInt("newPageAfter", it) }
        if (closing) out.putBoolean("closing", true)
        // offene Tabs stehen ohnehin in den Einstellungen („tabs“)
    }

    /**
     * Fenster nur dann mit der Tastatur verbinden, wenn wirklich getippt wird. Sonst reicht Android Eingaben auch an die
     * Tastatur durch – auf Huawei-Tablets schaltet das System beim Ab-/Anmelden des Stifts die Tastatur um und spielt
     * eigene Stift-Ereignisse ein; deren Antwort ging dabei verloren, alle Stift-Eingaben stauten sich dahinter
     * („App reagiert nicht“, beim Werkzeugwechsel mit dem Stift).
     */
    internal fun imeWanted(on: Boolean) {
        val f = android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        if (on) window.clearFlags(f) else window.addFlags(f)
    }

    /** Zeit des letzten Fingers/Stifts auf dem Bildschirm (Tastatur nur nach echtem Antippen eines Felds). */
    private var lastTouchUp = 0L
    private var lastDownX = 0f; private var lastDownY = 0f
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { lastDownX = ev.rawX; lastDownY = ev.rawY }
            android.view.MotionEvent.ACTION_UP -> lastTouchUp = ev.eventTime
        }
        return super.dispatchTouchEvent(ev)
    }
    /** Lag der letzte Finger auf genau diesem Feld (nicht z. B. auf „Abbrechen“, wonach der Fokus weiterrutscht)? */
    private fun touchedOn(v: View): Boolean {
        val loc = IntArray(2); v.getLocationOnScreen(loc)
        return lastDownX >= loc[0] && lastDownX <= loc[0] + v.width && lastDownY >= loc[1] && lastDownY <= loc[1] + v.height
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        handleKey(keyCode, event) || super.onKeyDown(keyCode, event)

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Speicher knapp: das zurückbehaltene Dokument wird beim nächsten Mal eben neu eingelesen
        if (level >= TRIM_MEMORY_RUNNING_LOW) parked = null
        // noch sichtbar, aber das System steht kurz vor dem Beenden: Seitenbilder und Ebenen abgeben (werden beim nächsten Zeichnen neu aufgebaut)
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL) panes.forEach { it.view.dropCaches() }
        // im Hintergrund (EMUI beendet Apps schnell): Seitenbilder und Ebenen abgeben, sie werden beim Zurückkehren neu aufgebaut
        if (level >= TRIM_MEMORY_UI_HIDDEN) panes.forEach { it.view.dropCaches() }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyNight(force = true)
        refreshUiTheme()
    }

    override fun onDestroy() {
        super.onDestroy()
        dbgZoom?.let { unregisterReceiver(it) }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            (backCb as? android.window.OnBackInvokedCallback)?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        stopSpeaking()
        tts?.shutdown(); tts = null
        popup?.dismiss()
        MathAssist.chip?.dismiss(); MathAssist.chip = null; MathAssist.pending = null
        // geplante Notizen-Uploads, PDF-Termine usw. verwerfen: io nimmt danach nichts mehr an
        main.removeCallbacksAndMessages(null)
        for (p in panes) p.s?.let { saveInk(it); it.gone = true; it.renderer.close(); it.index.close() }
        loader.shutdown()
        imgExec.shutdownNow()
        // io und inkIo laufen weiter (gehören der App): Export/Upload und Notizen in der Warteschlange werden fertig
    }

    /** Kurze Bestätigungen kurz, Fehler und Hinweise ([long]) länger. */
    internal fun toast(msg: String, long: Boolean = false) {
        if (msg.isNotEmpty()) Toast.makeText(this, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    companion object {
        /**
         * Änderungen je Dokument über alle Sitzungen und Editor-Fenster: ein Export darf „gespeichert“ nur setzen, wenn seit
         * seinem Schnappschuss nichts dazukam – auch nicht in einer inzwischen neu geöffneten Sitzung desselben Dokuments.
         */
        /** Sitzungen, deren Notizen sich zuletzt nicht sichern ließen (Speicher voll …): beim Wiederöffnen deren Stand nehmen, nicht die ältere Datei – auch in einem neuen Editor. */
        internal val unsaved = java.util.concurrent.ConcurrentHashMap<String, Session>()
        internal val docEdits = java.util.concurrent.ConcurrentHashMap<String, Int>()
        internal fun bumpEdits(sha: String) { docEdits.merge(sha, 1, Int::plus) }
        internal val sharedIo: java.util.concurrent.ExecutorService = Executors.newSingleThreadExecutor()
        internal val sharedInkIo: java.util.concurrent.ExecutorService = Executors.newSingleThreadExecutor()
        /** Ladeanzeige: Schritt und Balken erst nach dieser Zeit (ms) zeigen. */
        internal const val LOAD_HINT_MS = 600L
        /** Alle Werkzeuge und Aktionen, die in die Leiste können: Schlüssel, Icon, Name. */
        internal val CATALOG = listOf(
            Triple("pen", R.drawable.ic_pen, "Stift"), Triple("marker", R.drawable.ic_marker, "Textmarker"),
            Triple("hilite", R.drawable.ic_hilite, "Text markieren"), Triple("smart", R.drawable.ic_smartmarker, "Smart-Marker"),
            Triple("underline", R.drawable.ic_underline, "Unterstreichen"),
            Triple("text", R.drawable.ic_text, "Text"), Triple("table", R.drawable.ic_table, "Tabelle"), Triple("note", R.drawable.ic_note, "Notiz"),
            Triple("eraser", R.drawable.ic_eraser, "Radierer"), Triple("lasso", R.drawable.ic_lasso, "Auswahl"), Triple("snip", R.drawable.ic_snip, "Ausschnitt"),
            Triple("tape", R.drawable.ic_tape, "Abdeckband"),
            Triple("shape", R.drawable.ic_shape, "Formen"),
            Triple("ruler", R.drawable.ic_ruler, "Lineal / Geodreieck"),
            Triple("insert", R.drawable.ic_add, "Einfügen"), Triple("image", R.drawable.ic_image, "Bild"),
            Triple("camera", R.drawable.ic_camera, "Foto"), Triple("page", R.drawable.ic_grid, "Neue Seite"),
            Triple("calc", R.drawable.ic_calc, "Rechner"), Triple("quick", R.drawable.ic_quick, "Schnelleingabe"), Triple("translate", R.drawable.ic_translate, "Übersetzer"), Triple("graph", R.drawable.ic_graph, "Graph"), Triple("margin", R.drawable.ic_margin, "Rand & Papier"),
        )
        internal val CATALOG_GROUPS = listOf(
            "Schreiben" to listOf("pen", "marker", "hilite", "smart", "underline", "text", "table", "note", "eraser", "lasso", "snip", "tape"),
            "Werkzeuge" to listOf("shape", "ruler", "calc", "quick", "translate", "graph"),
            "Einfügen" to listOf("insert", "image", "camera", "page", "margin"),
        )

        const val EXTRA_SHA = "sha"
        const val EXTRA_NAME = "name"
        const val EXTRA_URI = "uri"
        const val EXTRA_NC_FILE = "ncFile"
        const val EXTRA_NC_PATH = "ncPath"
        const val EXTRA_NC_ETAG = "ncEtag"
        const val EXTRA_NC_ACC = "ncAcc"
        const val EXTRA_UPLOAD = "upload"
        internal const val REQ_EXPORT = 7
        internal const val REQ_OPEN = 8
        internal const val REQ_IMAGE = 9
        internal const val REQ_PAGES = 10
        internal const val REQ_CAMERA = 11
        internal const val REQ_TEMPLATE = 12
        internal const val REQ_FONT = 13
        /** [pendingNewPageAfter]: die Vorlage wird für „Heft-Papier“ gewählt. */
        internal const val NOTEBOOK_PAPER = -2
        /** PDF nach der letzten Änderung so lange später automatisch aktualisieren. */
        internal const val AUTO_PDF_MS = 10 * 60_000L
        internal const val NOTES_UP_MS = 15_000L
        internal const val NC_TOKEN = "nc:"
        internal const val INK_TOKEN = "ink:"
        internal const val PDF_TOKEN = "pdf:"
    }
}

internal class TargetLost : Exception(L.t("Zieldatei nicht mehr vorhanden"))
/** [state]: der Stand der Datei, um den es geht – „Überschreiben“ gilt nur für genau den. */
internal class TargetChanged(val state: String) : Exception(L.t("Zieldatei woanders geändert"))
internal class ForeignKept(val state: String) : Exception(L.t("Zieldatei enthält fremde Kommentare/Stempel"))

/** Live-Vorschau für Text/Formel/Code im Einfüge-Dialog (gleiches Layout wie auf der Seite). */
class TextPreview(context: android.content.Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = TextLayout.paint()
    private val paper = android.graphics.Paint().apply { color = Ui.PAPER }
    private val r = android.graphics.RectF()
    var box: TextBox? = null
        set(v) { field = v; invalidate() }

    override fun onDraw(c: android.graphics.Canvas) {
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRoundRect(r, 12 * d, 12 * d, paper)
        val t = box ?: return
        val l = t.layout()
        val k = (resources.displayMetrics.xdpi / 72f).coerceAtMost((height - 16 * d) / l.height.coerceAtLeast(1f))
        c.save()
        c.translate(12 * d, (height - l.height * k) / 2)
        c.scale(k, k)
        if (l.codeBox) {
            paint.style = android.graphics.Paint.Style.FILL; paint.color = DocumentView.CODE_BG
            c.drawRect(0f, 0f, l.width, l.height, paint)
            paint.style = android.graphics.Paint.Style.STROKE; paint.color = DocumentView.CODE_BORDER; paint.strokeWidth = 0.6f
            c.drawRect(0f, 0f, l.width, l.height, paint)
        }
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = t.color or 0xFF000000.toInt()
        for (run in l.runs) {
            paint.typeface = if (run.mono) Fonts.mono else Fonts.sans
            paint.textSize = run.size
            c.drawText(run.text, run.x, run.y, paint)
        }
        for (ru in l.rules) c.drawRect(ru.x0, ru.y - ru.t / 2, ru.x1, ru.y + ru.t / 2, paint)
        c.restore()
    }
}
