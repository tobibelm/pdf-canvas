package de.belm.pdfcanvas

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

/**
 * Schnelleingabe wie Raycast: ein Feld, die Treffer erscheinen live beim Tippen – Rechnung, Umrechnung (auch Währung),
 * Konstanten und Funktionen. Im Editor als Leiste oben (Knopf „Schnelleingabe“, Strg+Leertaste), im Rechner ganz oben.
 */
object QuickSearch {
    /**
     * [page]: was „Auf Seite“ einsetzt, [copy]: was das Kopier-Symbol nimmt, [konst]: Kürzel einer Konstante (im Rechner
     * kommt es in die Rechnung), [complete]: ersetzt das Wort im Feld (Funktionen – man tippt weiter).
     */
    class Hit(val title: String, val sub: String, val page: String? = null, val copy: String? = null, val konst: String? = null, val complete: String? = null)
    class Result(val hits: List<Hit>, val needRates: Boolean = false, val note: String? = null)

    private val WORDS = Regex("""^[\p{L}\p{N}_₀ħ\s-]+$""")

    fun search(q0: String, calc: EtCalc, rates: Map<String, Double>?, fxDate: String?): Result {
        val q = q0.trim()
        if (q.isEmpty()) return Result(emptyList())
        val hits = ArrayList<Hit>()
        var need = false
        var note: String? = null
        val konsts = if (WORDS.matches(q) && q.any { it.isLetter() }) constants(q) else emptyList()
        when (val a = QuickConvert.answer(q, rates)) {
            is QuickConvert.Answer.Done -> {
                val r = a.text.substringAfter(" = ")
                val fx = QuickConvert.currency(r.substringAfterLast(' ')) != null && fxDate != null
                hits.add(Hit(r, a.text + if (fx) "  ·  EZB-Kurs vom $fxDate" else "", page = a.text, copy = r))
            }
            QuickConvert.Answer.NeedRates -> need = true
            is QuickConvert.Answer.Fail -> note = a.msg
            null -> {
                // reine Zahl oder genau ein Konstanten-Kürzel: das zeigt schon die Konstante
                val plain = q.replace(',', '.').toDoubleOrNull() != null || konsts.any { it.name == q || EtCalc.constant(q) === it }
                if (!plain) calc.peek(q)?.let { v ->
                    val lhs = q.replace("*", "·").replace(Regex("\\bpi\\b"), "π")
                    val copy = if (v.isReal) CasioFmt.show(v.re) else EtCalc.show(v).lineSequence().first()
                    hits.add(Hit("= " + EtCalc.show(v).replace("\n", "  "), q, page = "$lhs = ${EtCalc.formula(v)}", copy = copy))
                }
            }
        }
        for (k in konsts) {
            val value = "${EtCalc.fmt(k.value)} ${k.unit}".trim()
            hits.add(Hit("${k.label}  ·  ${k.name}", value, page = "${k.name} = $value", copy = EtCalc.fmt(k.value), konst = k.name))
        }
        // Funktionen nur für ein einzelnes Wort (man tippt danach in der Klammer weiter)
        if (WORDS.matches(q) && !q.contains(' ')) {
            val low = q.lowercase()
            for ((f, dsc) in EtCalc.FUNCTIONS) if (f.startsWith(low) || (low.length >= 3 && dsc.lowercase().contains(low)))
                hits.add(Hit("$f( )  ·  $dsc", "Funktion – antippen und weitertippen", complete = "$f("))
        }
        return Result(hits.take(12), need, note)
    }

    /** Konstanten, deren Kürzel (auch Griechisch/ausgeschrieben) mit dem Wort beginnt oder deren Name alle Wörter enthält. */
    internal fun constants(q: String): List<Konst> {
        val words = q.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        fun short(k: Konst) = listOf(k.name) + EtCalc.ALIASES.filterValues { it == k.name }.keys
        val scored = CONSTANTS.mapNotNull { k ->
            val names = short(k).map { it.lowercase() }
            val hay = (names + k.label.lowercase() + k.group.lowercase()).joinToString(" ")
            val score = when {
                words.size == 1 && words[0] in names -> 0
                words.size == 1 && names.any { it.startsWith(words[0]) } -> 1
                // kurze Wörter („c“, „h“) nur als Kürzel – sonst passte fast alles
                words.all { it.length >= 3 && hay.contains(it) } -> 2
                else -> return@mapNotNull null
            }
            score to k
        }
        return scored.sortedBy { it.first }.map { it.second }
    }
}

/**
 * Feld + Trefferliste. Antippen: [onKonst] (Konstante in die Rechnung, nur im Rechner) bzw. [onPage]; das Kopier-Symbol
 * kopiert, Enter nimmt den obersten Treffer.
 */
class QuickBar(private val ctx: Context, private val calc: EtCalc, private val onPage: (String) -> Unit,
               private val onKonst: ((String) -> Unit)? = null, private val maxHits: Int = 8) {
    private val ui = PopupUi(ctx)
    private val d = ui.d
    private fun px(v: Float) = (v * d).toInt()
    lateinit var input: EditText

    fun build(parent: LinearLayout) {
        input = EditText(ctx).apply {
            hint = "Rechnen, umrechnen, Konstante suchen …  z. B. 12 \$ in €"
            textSize = 17f; typeface = Fonts.sans
            ui.styleInput(this)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = imeOptions or EditorInfo.IME_ACTION_GO
            isSingleLine = true
            setCompoundDrawablesRelativeWithIntrinsicBounds(ctx.getDrawable(R.drawable.ic_quick)?.mutate()?.apply {
                setTint(Ui.MUTED); setBounds(0, 0, px(18f), px(18f))
            }, null, null, null)
            compoundDrawablePadding = px(8f)
        }
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val note = TextView(ctx).apply { textSize = 13f; setTextColor(Ui.TEXT2); setPadding(px(8f), px(4f), px(8f), 0); visibility = View.GONE }
        parent.addView(input, LinearLayout.LayoutParams(-1, -2))
        parent.addView(note)
        parent.addView(list, LinearLayout.LayoutParams(-1, -2))
        var hits: List<QuickSearch.Hit> = emptyList()
        var loading = false
        fun pick(h: QuickSearch.Hit) {
            when {
                h.complete != null -> {
                    val t = input.text; var a = input.selectionStart.coerceIn(0, t.length)
                    while (a > 0 && (t[a - 1].isLetterOrDigit() || t[a - 1] == '_')) a--
                    t.replace(a, input.selectionStart.coerceIn(a, t.length), h.complete)
                }
                h.konst != null && onKonst != null -> onKonst.invoke(h.konst)
                h.page != null -> onPage(h.page)
            }
        }
        lateinit var refresh: () -> Unit
        refresh = refresh@{
            val r = QuickSearch.search(input.text.toString(), calc, Fx.rates(ctx), Fx.date(ctx))
            hits = r.hits.take(maxHits)
            list.removeAllViews()
            note.visibility = View.GONE
            if (r.needRates) {
                note.text = "Wechselkurse werden geladen …"; note.visibility = View.VISIBLE
                if (!loading) { loading = true; Fx.load(ctx) { ok -> loading = false
                    if (!input.isAttachedToWindow) return@load
                    if (ok) refresh() else { note.text = "Wechselkurse nicht ladbar (kein Internet?)"; note.visibility = View.VISIBLE }
                } }
            } else if (r.note != null) { note.text = r.note; note.visibility = View.VISIBLE }
            // Kurse älter als ein halber Tag: still im Hintergrund auffrischen
            if (hits.any { it.sub.contains("EZB") } && Fx.stale(ctx) && !loading) { loading = true; Fx.load(ctx) { loading = false } }
            if (input.text.isNotBlank() && hits.isEmpty() && note.visibility == View.GONE) { note.text = "Nichts gefunden"; note.visibility = View.VISIBLE }
            for ((i, h) in hits.withIndex()) list.addView(row(h, i == 0) { pick(h) })
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) = refresh()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        input.setOnEditorActionListener { _, a, ev ->
            if (a == EditorInfo.IME_ACTION_GO || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { hits.firstOrNull()?.let { pick(it) }; true } else false
        }
    }

    private fun row(h: QuickSearch.Hit, first: Boolean, onClick: () -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(px(10f), px(7f), px(6f), px(7f))
        // oberster Treffer = was Enter nimmt
        background = GradientDrawable().apply { setColor(if (first) Ui.RAISED else 0); cornerRadius = 8 * d }
        foreground = ctx.getDrawable(R.drawable.bar_button)
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply { text = h.title; textSize = if (h.konst == null && h.complete == null) 19f else 15f; setTextColor(Ui.TEXT); maxLines = 2 })
            addView(TextView(ctx).apply { text = h.sub; textSize = 12f; setTextColor(Ui.TEXT2); maxLines = 2 })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        h.copy?.let { c -> addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_copy); imageTintList = ColorStateList.valueOf(Ui.TEXT2)
            contentDescription = "Kopieren"; setPadding(px(8f), px(8f), px(8f), px(8f))
            background = ctx.getDrawable(R.drawable.bar_button)
            setOnClickListener {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Ergebnis", c))
                android.widget.Toast.makeText(ctx, "Kopiert: $c", android.widget.Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(px(38f), px(38f))) }
        setOnClickListener { onClick() }
    }
}

/** Schnelleingabe im Editor: Leiste oben in der Mitte, Tastatur gleich offen. Nochmal antippen schließt sie. */
internal fun EditorActivity.showQuickBar() {
    quickPop?.let { it.dismiss(); return }
    popup?.dismiss()
    val card = ui.card(560)
    card.setPadding((10 * ui.d).toInt(), (10 * ui.d).toInt(), (10 * ui.d).toInt(), (10 * ui.d).toInt())
    lateinit var pw: PopupWindow
    lateinit var bar: QuickBar
    bar = QuickBar(this, calc, onPage = { f ->
        // Tastatur zu, solange das Popup noch den Fokus hat – danach bliebe sie stehen
        (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(bar.input.windowToken, 0)
        pw.dismiss()
        val p = active.view.addTextCentered(TextBox(0f, 0f, cfg.textSizePt, cfg.text.color, f, TextKind.FORMULA))
        toast("Auf Seite ${p + 1} eingefügt – mit „Auswahl“ verschieben", long = true)
    })
    bar.build(card)
    val w = minOf((560 * ui.d).toInt(), root.width - (24 * ui.d).toInt())
    keepImmersive(card)
    // Tastatur schließen, solange das Popup-Fenster noch da ist (danach hat sie kein Fenster mehr und bliebe offen)
    card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {}
        override fun onViewDetachedFromWindow(v: View) {
            val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            bar.input.clearFocus()
            v.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) }
            window.decorView.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) }
        }
    })
    pw = PopupWindow(card, w, -2, true).apply {
        elevation = 12 * ui.d; isOutsideTouchable = true
        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        // über der Tastatur bleiben: das Fenster schrumpft statt verdeckt zu werden
        softInputMode = android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        // daneben getippt: Tastatur zu, solange das Popup noch den Fokus hat (danach bliebe sie stehen)
        // daneben getippt (auch im leeren Teil des Popup-Fensters unter der Karte): Tastatur zu, solange das Popup noch
        // den Fokus hat – danach bliebe sie stehen
        setTouchInterceptor { _, e ->
            val outside = e.action == android.view.MotionEvent.ACTION_OUTSIDE ||
                (e.action == android.view.MotionEvent.ACTION_DOWN && (e.y > card.height || e.x < 0 || e.x > card.width))
            if (outside) {
                (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(bar.input.windowToken, 0)
                dismiss()
            }
            outside
        }
        setOnDismissListener {
            quickPop = null
            if (textEdit == null) imeWanted(false)
            updateToolUi()
        }
        val r = IntArray(2); root.getLocationOnScreen(r)
        showSoft(root, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, r[1] + (64 * ui.d).toInt())
    }
    quickPop = pw
    // Fokus erst, wenn das Popup fokussierbar ist (showSoft schaltet das nach dem ersten Zeichnen um)
    card.post { card.post { if (pw.isShowing) bar.input.requestFocus() } }
    updateToolUi()
}
