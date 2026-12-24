package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/** „1,2,3,5,8,9“ -> „1-3, 5, 8-9“ (Seiten 1-basiert). */
internal fun rangeText(pages: Collection<Int>): String {
    val s = pages.sorted()
    val out = ArrayList<String>()
    var i = 0
    while (i < s.size) {
        var j = i
        while (j + 1 < s.size && s[j + 1] == s[j] + 1) j++
        out.add(if (j > i) "${s[i] + 1}-${s[j] + 1}" else "${s[i] + 1}")
        i = j + 1
    }
    return out.joinToString(", ")
}

/**
 * Seitenauswahl für den Export: Vorschaubilder (mit den Notizen) antippen oder eine Liste tippen
 * („1-3, 5, 8-“) – alles hält sich gegenseitig aktuell. Dazu „Alle“, „Keine“, „Aktuelle“. Liefert die gewählten Seiten
 * (0-basiert, aufsteigend). [beforeGrid]: Stelle für Knöpfe über den Vorschaubildern (bleiben immer sichtbar).
 */
internal fun buildPagePicker(
    ctx: Context, ui: PopupUi, parent: LinearLayout, view: DocumentView, renderer: PageRenderer,
    initial: Set<Int>, parse: (String) -> List<Int>, onChange: (Int) -> Unit, beforeGrid: () -> Unit = {},
): () -> List<Int> {
    val n = view.pageCount
    val d = ui.d
    fun px(v: Float) = (v * d).toInt()
    val chosen = BooleanArray(n)
    for (p in initial) if (p in 0 until n) chosen[p] = true
    val cur = view.currentPage()

    val count = TextView(ctx).apply { textSize = 13f; setTextColor(Ui.MUTED); setPadding(0, px(4f), 0, px(8f)) }
    var syncing = false
    lateinit var range: EditText
    lateinit var grid: GridView
    fun selected() = (0 until n).filter { chosen[it] }
    fun refresh(fromText: Boolean) {
        val sel = selected()
        count.text = if (sel.size == 1) L.t("1 von {0} Seiten gewählt", n) else L.t("{0} von {1} Seiten gewählt", sel.size, n)
        if (!fromText) { syncing = true; range.setText(rangeText(sel)); range.setSelection(range.text.length); syncing = false }
        (grid.adapter as BaseAdapter).notifyDataSetChanged()
        onChange(sel.size)
    }
    // Liste für mehrere Stücke
    ui.label(parent, L.t("Seiten (z. B. 1-3, 5, 8-12)"))
    range = EditText(ctx).apply {
        // Zahlentastatur mit „-“ und „,“ (Seitenzahlen, keine Buchstaben)
        inputType = InputType.TYPE_CLASS_PHONE
        setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED); ui.styleInput(this)
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                if (syncing) return
                val pages = parse(s.toString())
                chosen.fill(false); pages.forEach { if (it in 0 until n) chosen[it] = true }
                refresh(fromText = true)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }
    parent.addView(range)

    // Schnellwahl
    val quick = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
    fun chip(label: String, f: () -> Unit) = quick.addView(TextView(ctx).apply {
        text = label; textSize = 13f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER
        background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 10 * d; setStroke(px(1f), Ui.LINE) }
        foreground = ctx.getDrawable(R.drawable.bar_button)
        setPadding(px(8f), px(9f), px(8f), px(9f))
        setOnClickListener { f() }
    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(px(2f), px(8f), px(2f), 0) })
    chip(L.t("Alle")) { chosen.fill(true); refresh(false) }
    chip(L.t("Keine")) { chosen.fill(false); refresh(false) }
    chip(L.t("Aktuelle ({0})", cur + 1)) { chosen.fill(false); chosen[cur] = true; refresh(false) }
    parent.addView(quick)
    parent.addView(count)
    beforeGrid()
    // Dialog oben öffnen: sonst springt er zu den Vorschaubildern und das Feld für die Seitenzahlen ist nicht zu sehen
    fun toTop() { var p: android.view.ViewParent? = parent.parent; while (p != null && p !is android.widget.ScrollView) p = p.parent; (p as? android.widget.ScrollView)?.scrollTo(0, 0) }
    parent.post { toTop() }; parent.postDelayed({ toTop() }, 250)

    // Vorschaubilder MIT Notizen, damit man die Seiten erkennt
    val thumbW = px(88f)
    val thumbH = (thumbW * 1.41f).toInt()
    val tw = thumbW * 2
    val composed = object : LruCache<Int, Bitmap>(14 shl 20) { override fun sizeOf(key: Int, value: Bitmap) = value.byteCount }
    val pending = HashSet<Int>()
    val work = Executors.newSingleThreadExecutor()
    val handler = android.os.Handler(android.os.Looper.getMainLooper())
    fun render(p: Int, base: Bitmap?, final: Boolean) {
        runCatching { work.execute {
            val out = NotesThumb.page(view, p, base, tw)
            handler.post {
                if (final) pending.remove(p)
                if (out != null) { composed.put(p, out); (grid.adapter as BaseAdapter).notifyDataSetChanged() }
            }
        } }.onFailure { android.util.Log.e("PdfCanvas", "Vorschau-Thread", it) }
    }

    fun load(p: Int, img: ImageView) {
        composed.get(p)?.let { img.setImageBitmap(it); return }
        img.setImageDrawable(null)
        if (!pending.add(p)) return
        val ref = view.pageRef(p)
        // sofort mit dem, was da ist (Notizen); das PDF-Bild kommt nach und ersetzt es
        val th = if (ref.blank) ref.paper.template?.let { view.templateLoader?.invoke(it) } else renderer.thumb(ref.src)
        render(p, th, final = ref.blank || th != null)
        if (!ref.blank && th == null) renderer.requestThumb(ref.src, tw) { _, b -> render(p, b, final = true) }
    }

    grid = GridView(ctx).apply {
        numColumns = GridView.AUTO_FIT
        columnWidth = thumbW + px(10f)
        verticalSpacing = px(8f)
        stretchMode = GridView.STRETCH_SPACING
        selector = ctx.getDrawable(R.drawable.bar_button)
        setOnTouchListener { v, _ -> v.parent.requestDisallowInterceptTouchEvent(true); false }
    }
    // Hintergrund-Thread erst beenden, wenn der ganze Dialog weg ist (die Vorschau-Liste wird beim Layout mehrfach ab- und angehängt)
    parent.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {}
        override fun onViewDetachedFromWindow(v: View) { if (!v.isAttachedToWindow) work.shutdownNow() }
    })
    grid.adapter = object : BaseAdapter() {
        override fun getCount() = n
        override fun getItem(p: Int) = p
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
            val cell = (cv as? LinearLayout) ?: LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                addView(FrameLayout(ctx).apply {
                    addView(ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }, FrameLayout.LayoutParams(thumbW, thumbH, Gravity.CENTER))
                    addView(TextView(ctx).apply {
                        text = "✓"; textSize = 13f; gravity = Gravity.CENTER; setTextColor(Ui.PRIMARY_TEXT); paint.isFakeBoldText = true
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.ACCENT) }
                    }, FrameLayout.LayoutParams(px(22f), px(22f), Gravity.TOP or Gravity.END).apply { setMargins(0, px(4f), px(4f), 0) })
                }, LinearLayout.LayoutParams(thumbW, thumbH))
                addView(TextView(ctx).apply { textSize = 13f; gravity = Gravity.CENTER; fontFeatureSettings = "tnum" },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(3f) })
            }
            val frame = cell.getChildAt(0) as FrameLayout
            val img = frame.getChildAt(0) as ImageView
            val badge = frame.getChildAt(1)
            val lbl = cell.getChildAt(1) as TextView
            img.tag = p
            load(p, img)
            val on = chosen[p]
            badge.visibility = if (on) View.VISIBLE else View.GONE
            frame.setBackgroundColor(Ui.PAPER)
            // Rahmen über dem Bild: darunter verdeckte es ihn, und leere Seiten waren gar nicht zu sehen
            frame.foreground = GradientDrawable().apply {
                setStroke(if (on) px(3f) else px(1f), if (on) Ui.ACCENT else Ui.LINE_STRONG)
            }
            lbl.text = "${p + 1}"
            lbl.setTextColor(if (on) Ui.TEXT else Ui.TEXT2)
            return cell
        }
    }
    grid.setOnItemClickListener { _, _, p, _ -> chosen[p] = !chosen[p]; refresh(false) }
    // Tastatur: Pfeile bewegen, Leertaste/Enter wählen (Leertaste würde sonst seitenweise rollen), aus dem Textfeld mit Pfeil nach unten in die Liste
    grid.isFocusable = true
    grid.isFocusableInTouchMode = true
    // gleich per Tastatur bedienbar: Fokus auf die Seitenliste, die aktuelle Seite ist markiert
    grid.post { grid.requestFocus(); grid.setSelection(cur) }
    grid.setOnKeyListener { _, code, ev ->
        if (ev.action == android.view.KeyEvent.ACTION_DOWN && (code == android.view.KeyEvent.KEYCODE_SPACE || code == android.view.KeyEvent.KEYCODE_ENTER ||
                code == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            val p = grid.selectedItemPosition
            if (p in 0 until n) { chosen[p] = !chosen[p]; refresh(false) }
            true
        } else false
    }
    range.setOnKeyListener { _, code, ev ->
        if (ev.action == android.view.KeyEvent.ACTION_DOWN && code == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
            grid.requestFocus()
            grid.setSelection(selected().firstOrNull() ?: cur)
            true
        } else false
    }
    parent.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(330f)).apply { topMargin = px(6f) })
    grid.setSelection((cur - 4).coerceAtLeast(0))
    refresh(false)
    return { selected() }
}
