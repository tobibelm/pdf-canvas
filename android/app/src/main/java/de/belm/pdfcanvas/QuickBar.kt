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
    class Hit(val title: String, val sub: String, val page: String? = null, val copy: String? = null, val konst: String? = null, val complete: String? = null,
              /** [fx]: Ergebnis mit EZB-Kurs, [calc]: Rechen-Ergebnis – Flags statt Anzeigetext vergleichen (der ist übersetzt). */
              val fx: Boolean = false, val calc: Boolean = false,
              /** [graph]: Funktion von x – „Graph einfügen“; [fill]: ersetzt das ganze Feld (Einheit ergänzt, man tippt weiter). */
              val graph: String? = null, val fill: String? = null)
    class Result(val hits: List<Hit>, val needRates: Boolean = false, val note: String? = null)

    private val PLOT = Regex("""^(?:plot|plotte|graph|zeichne|draw|f\(x\)\s*=|y\s*=)\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val HAS_X = Regex("""(?<!\p{L})x(?!\p{L})""")
    private val UNIT_TAIL = Regex("""\d[^\p{L}]*(?:\p{L}+[^\p{L}]+)*?(\p{L}[\p{L}°²³]*)$""")

    /**
     * Funktion von x zum Zeichnen: „plot sin(x)“, „f(x) = x^2“, „y = 2x+1“ oder ein Ausdruck mit x; null, wenn es keine
     * gültige Funktion ist. [force]: Befehl „Graph“ gewählt (dann reicht jeder gültige Ausdruck).
     */
    fun graphFn(q: String, calc: EtCalc, force: Boolean = false): String? {
        val t = q.trim()
        val f = (PLOT.matchEntire(t)?.groupValues?.get(1) ?: t.takeIf { force || HAS_X.containsMatchIn(it) } ?: return null).trim()
        if (f.isEmpty() || (!force && !HAS_X.containsMatchIn(f))) return null
        return f.takeIf { GraphMath(calc.vars, calc.angleDeg).valid(it) == null }
    }

    fun graphHit(f: String) = Hit(L.t("Graph einfügen: f(x) = {0}", f), L.t("Antippen oder Enter · auf der Seite doppelt antippen zum Bearbeiten"), graph = f)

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
                hits.add(Hit(r, a.text + if (fx) L.t("  ·  EZB-Kurs vom {0}", fxDate) else "", page = a.text, copy = r, fx = fx))
            }
            QuickConvert.Answer.NeedRates -> need = true
            is QuickConvert.Answer.Fail -> note = a.msg
            null -> {
                // reine Zahl oder genau ein Konstanten-Kürzel: das zeigt schon die Konstante
                val plain = q.replace(',', '.').toDoubleOrNull() != null || konsts.any { it.name == q || EtCalc.constant(q) === it }
                if (!plain) calc.peek(q)?.let { v ->
                    val lhs = q.replace("*", "·").replace(Regex("\\bpi\\b"), "π")
                    val copy = if (v.isReal) CasioFmt.show(v.re) else EtCalc.show(v).lineSequence().first()
                    hits.add(Hit("= " + EtCalc.show(v).replace("\n", "  "), q, page = "$lhs = ${EtCalc.formula(v)}", copy = copy, calc = true))
                }
            }
        }
        graphFn(q, calc)?.let { f -> if (PLOT.matches(q)) hits.add(0, graphHit(f)) else hits.add(graphHit(f)) }
        // Einheit halb getippt („5 km in mei“): Vorschläge ergänzen das Wort
        UNIT_TAIL.find(q)?.groupValues?.get(1)?.let { w ->
            if (QuickConvert.unitName(w) == null && QuickConvert.currency(w) == null)
                for (u in QuickConvert.suggest(w, 4)) if (u != w) hits.add(Hit(q.dropLast(w.length) + u, L.t("Einheit ergänzen – antippen und weitertippen"), fill = q.dropLast(w.length) + u))
        }
        for (k in konsts) {
            val value = "${EtCalc.fmt(k.value)} ${k.unit}".trim()
            hits.add(Hit("${L.t(k.label)}  ·  ${k.name}", value, page = "${k.name} = $value", copy = EtCalc.fmt(k.value), konst = k.name))
        }
        // Funktionen nur für ein einzelnes Wort (man tippt danach in der Klammer weiter)
        if (WORDS.matches(q) && !q.contains(' ')) {
            val low = q.lowercase()
            for ((f, dsc) in EtCalc.FUNCTIONS) if (f.startsWith(low) || (low.length >= 3 && (dsc.lowercase().contains(low) || L.t(dsc).lowercase().contains(low))))
                hits.add(Hit("$f( )  ·  ${L.t(dsc)}", L.t("Funktion – antippen und weitertippen"), complete = "$f("))
        }
        return Result(hits.take(12), need, note)
    }

    /** Konstanten, deren Kürzel (auch Griechisch/ausgeschrieben) mit dem Wort beginnt oder deren Name alle Wörter enthält. */
    internal fun constants(q: String): List<Konst> {
        val words = q.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        fun short(k: Konst) = listOf(k.name) + EtCalc.ALIASES.filterValues { it == k.name }.keys
        val scored = CONSTANTS.mapNotNull { k ->
            val names = short(k).map { it.lowercase() }
            // deutsch und (im englischen Modus) englisch suchbar
            val hay = (names + k.label.lowercase() + k.group.lowercase() + L.t(k.label).lowercase() + L.t(k.group).lowercase()).joinToString(" ")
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
               private val onKonst: ((String) -> Unit)? = null, private val maxHits: Int = 8,
               private val onGraph: ((String) -> Unit)? = null,
               /** Übersetzung/Text einsetzen (eigener Text statt Formel); null = wie [onPage]. */
               private val onText: ((String) -> Unit)? = null) {
    private val ui = PopupUi(ctx)
    private val d = ui.d
    private fun px(v: Float) = (v * d).toInt()
    lateinit var input: EditText

    /** Gewählter Befehl (wie bei Raycast): null = alles, sonst nur Übersetzen / Umrechnen / Rechnen / Konstanten. */
    private var mode: String? = null
    private val trPrefs = ctx.getSharedPreferences("tr", Context.MODE_PRIVATE)
    private var trTo: String
        get() = trPrefs.getString("to", null) ?: if (L.en) "de" else "en"
        set(v) { trPrefs.edit().putString("to", v).apply() }
    /** Ergebnis der Übersetzung bzw. „übersetzen“-Vorschlag (für Enter). */
    private var trHit: String? = null
    private var fallback: (() -> Unit)? = null
    /** Erster passender Befehl beim Tippen (Enter wählt ihn). */
    private var cmdHit: (() -> Unit)? = null

    fun build(parent: LinearLayout, startMode: String? = null) {
        mode = startMode
        input = EditText(ctx).apply {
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
        // Befehls-Chip vor dem Feld („Übersetzen → Englisch ▾“, ✕ beendet)
        val chipRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val note = TextView(ctx).apply { textSize = 13f; setTextColor(Ui.TEXT2); setPadding(px(8f), px(4f), px(8f), 0); visibility = View.GONE }
        parent.addView(chipRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6f) })
        parent.addView(input, LinearLayout.LayoutParams(-1, -2))
        parent.addView(note)
        parent.addView(list, LinearLayout.LayoutParams(-1, -2))
        var hits: List<QuickSearch.Hit> = emptyList()
        var loading = false
        lateinit var refresh: () -> Unit
        lateinit var setMode: (String?) -> Unit
        fun pick(h: QuickSearch.Hit) {
            when {
                h.complete != null -> {
                    val t = input.text; var a = input.selectionStart.coerceIn(0, t.length)
                    while (a > 0 && (t[a - 1].isLetterOrDigit() || t[a - 1] == '_')) a--
                    t.replace(a, input.selectionStart.coerceIn(a, t.length), h.complete)
                }
                h.fill != null -> { input.setText(h.fill); input.setSelection(input.text.length) }
                h.graph != null && onGraph != null -> onGraph.invoke(h.graph)
                h.konst != null && onKonst != null -> onKonst.invoke(h.konst)
                h.page != null -> onPage(h.page)
            }
        }
        fun chips() {
            chipRow.removeAllViews()
            val m = mode ?: run { chipRow.visibility = View.GONE; return }
            chipRow.visibility = View.VISIBLE
            if (m == "tr") chipRow.addView(ui.dropdown(L.t("Übersetzen → {0}", Tr.name(trTo)), Tr.ALL.map { Tr.name(it) }, 14f, selected = Tr.ALL.indexOf(trTo)) { i -> trTo = Tr.ALL[i]; chips(); refresh() })
            else chipRow.addView(TextView(ctx).apply {
                text = L.t(COMMANDS.first { it.key == m }.title); textSize = 14f; setTextColor(Ui.TEXT)
                background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 10 * d; setStroke(px(1f), Ui.LINE_STRONG) }
                setPadding(px(12f), px(7f), px(12f), px(7f))
            })
            chipRow.addView(TextView(ctx).apply {
                text = "✕"; textSize = 15f; setTextColor(Ui.TEXT2); gravity = Gravity.CENTER
                contentDescription = L.t("Befehl beenden")
                foreground = ctx.getDrawable(R.drawable.bar_button)
                setPadding(px(12f), px(6f), px(12f), px(6f))
                setOnClickListener { setMode(null) }
            })
        }
        setMode = { m ->
            mode = m
            input.hint = COMMANDS.firstOrNull { it.key == m }?.hint?.let { L.t(it) } ?: L.t("Tippen oder Befehl wählen …  z. B. 12 \$ in € · Hand in Englisch")
            chips(); refresh()
        }
        /** Befehl zum Auswählen: Symbol, Name, Beispiel (leeres Feld: alle; beim Tippen: die passenden zuerst). */
        fun commandRow(c: Command, first: Boolean = false) {
            list.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(px(10f), px(8f), px(10f), px(8f))
                // beim Tippen: der erste passende Befehl ist, was Enter nimmt (hervorgehoben wie der oberste Treffer)
                if (first) background = GradientDrawable().apply { setColor(Ui.RAISED); cornerRadius = 8 * d }
                foreground = ctx.getDrawable(R.drawable.bar_button)
                addView(ImageView(ctx).apply { setImageResource(c.icon); imageTintList = ColorStateList.valueOf(Ui.TEXT) }, LinearLayout.LayoutParams(px(22f), px(22f)).apply { marginEnd = px(12f) })
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(ctx).apply { text = L.t(c.title); textSize = 15f; setTextColor(Ui.TEXT) })
                    addView(TextView(ctx).apply { text = L.t(c.example); textSize = 12f; setTextColor(Ui.TEXT2) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { input.text.clear(); setMode(c.key) }
            })
        }
        fun commandRows() = COMMANDS.filter { it.key != "graph" || onGraph != null }.forEach { commandRow(it) }
        refresh = refresh@{
            val q = input.text.toString()
            list.removeAllViews()
            note.visibility = View.GONE
            trHit = null; fallback = null; cmdHit = null
            if (q.isBlank()) { hits = emptyList(); if (mode == null) commandRows(); return@refresh }
            // Übersetzen gewählt: alles Getippte wird übersetzt
            if (mode == "tr") { hits = emptyList(); translateRow(list, q.trim(), trTo, first = true); return@refresh }
            if (mode == "graph") {
                hits = listOfNotNull(QuickSearch.graphFn(q, calc, force = true)?.let { QuickSearch.graphHit(it) })
                for ((i, h) in hits.withIndex()) list.addView(row(h, i == 0) { pick(h) })
                if (hits.isEmpty()) { note.text = L.t("Keine Funktion von x erkannt – z. B. sin(x) oder x^2 - 1"); note.visibility = View.VISIBLE }
                return@refresh
            }
            // Vervollständigung der Befehle: „umr“ → Umrechnen (Enter wählt ihn)
            if (mode == null) {
                val ql = q.trim().lowercase()
                val cmds = if (ql.length < 2) emptyList() else COMMANDS.filter { c ->
                    (c.key != "graph" || onGraph != null) && (listOf(L.t(c.title), c.title) + c.alias).any { it.lowercase().startsWith(ql) } }
                cmds.forEachIndexed { i, c -> commandRow(c, first = i == 0) }
                cmds.firstOrNull()?.let { c -> cmdHit = { input.text.clear(); setMode(c.key) } }
            }
            val r = QuickSearch.search(q, calc, Fx.rates(ctx), Fx.date(ctx))
            hits = r.hits.filter { h ->
                when (mode) {
                    "conv" -> h.konst == null && h.complete == null && !h.calc && h.graph == null
                    "calc" -> h.calc || h.complete != null
                    "konst" -> h.konst != null
                    else -> true
                }
            }.take(maxHits)
            if (r.needRates && mode != "calc" && mode != "konst") {
                note.text = L.t("Wechselkurse werden geladen …"); note.visibility = View.VISIBLE
                if (!loading) { loading = true; Fx.load(ctx) { ok -> loading = false
                    if (!input.isAttachedToWindow) return@load
                    if (ok) refresh() else { note.text = L.t("Wechselkurse nicht ladbar (kein Internet?)"); note.visibility = View.VISIBLE }
                } }
            } else if (r.note != null) { note.text = r.note; note.visibility = View.VISIBLE }
            // Kurse älter als ein halber Tag: still im Hintergrund auffrischen
            if (hits.any { it.fx } && Fx.stale(ctx) && !loading) {
                loading = true
                Fx.load(ctx) { ok -> loading = false; if (ok && input.isAttachedToWindow) refresh() }
            }
            val tq = if (mode == null) Tr.parseQuick(q) else null
            for ((i, h) in hits.withIndex()) list.addView(row(h, i == 0 && cmdHit == null) { pick(h) })
            if (tq != null) translateRow(list, tq.first, tq.second, first = hits.isEmpty())
            else if (mode == null && hits.isEmpty() && cmdHit == null && q.any { it.isLetter() }) {
                // nichts passt, aber es sind Wörter: Übersetzen anbieten (wie Spotlight die Websuche)
                fallback = { setMode("tr") }
                list.addView(row(QuickSearch.Hit(L.t("„{0}“ übersetzen", q.trim()), L.t("→ {0} · antippen oder Enter", Tr.name(trTo)), page = null), true) { setMode("tr") })
            } else if (hits.isEmpty() && cmdHit == null && note.visibility == View.GONE) { note.text = L.t("Nichts gefunden"); note.visibility = View.VISIBLE }
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) = refresh()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        // Löschen im leeren Feld beendet den Befehl (wie bei Raycast)
        input.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_DEL && ev.action == KeyEvent.ACTION_DOWN && input.text.isEmpty() && mode != null) { setMode(null); true } else false
        }
        input.setOnEditorActionListener { _, a, ev ->
            if (a == EditorInfo.IME_ACTION_GO || ev?.keyCode == KeyEvent.KEYCODE_ENTER) {
                trHit?.let { t -> (onText ?: onPage)(t) } ?: cmdHit?.invoke() ?: hits.firstOrNull()?.let { pick(it) } ?: fallback?.invoke()
                true
            } else false
        }
        setMode(startMode)
    }

    /** [alias]: weitere Wörter, mit denen man den Befehl beim Tippen findet (beide Sprachen). */
    private class Command(val key: String, val icon: Int, val title: String, val example: String, val hint: String, vararg val alias: String)
    private val COMMANDS = listOf(
        Command("tr", R.drawable.ic_translate, "Übersetzen", "Text tippen – wird gleich übersetzt", "Text zum Übersetzen …", "translate"),
        Command("conv", R.drawable.ic_quick, "Umrechnen", "5 km in mi · 12 \$ in € · 100 °F in °C", "z. B. 5 km in mi · 12 \$ in €", "convert", "einheiten", "units"),
        Command("calc", R.drawable.ic_calc, "Rechnen", "2·(3+4) · 10:4 · sin(30)", "Rechnung tippen …", "rechner", "calculate", "calculator"),
        Command("graph", R.drawable.ic_graph, "Graph", "sin(x) · x^2 - 1 · plot 1/x", "Funktion von x …", "plot", "funktion", "function"),
        Command("konst", R.drawable.ic_search, "Konstante suchen", "Licht · Planck · eps0", "Name oder Kürzel …", "constant", "konstanten"),
    )

    /** Übersetzung als Treffer: erst „übersetzt …“, dann das Ergebnis (oder „Sprachpaket laden“). */
    private fun translateRow(list: LinearLayout, text: String, to: String, first: Boolean) {
        val holder = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        list.addView(holder, if (first) 0 else list.childCount)
        fun show(title: String, sub: String, page: String?, onClick: (() -> Unit)? = null) {
            holder.removeAllViews()
            val h = QuickSearch.Hit(title, sub, page = page, copy = page)
            holder.addView(row(h, first) { if (onClick != null) onClick() else page?.let { (onText ?: onPage)(it) } })
        }
        show(L.t("übersetzt …"), "$text → ${Tr.name(to)}", null)
        val token = input.text.toString()
        fun go(): Unit = Tr.translate(text, Tr.AUTO, to) { r ->
            if (!holder.isAttachedToWindow || input.text.toString() != token) return@translate
            when (r) {
                is Tr.Result.Ok -> { trHit = r.text; show(r.text, "${Tr.name(r.from)} → ${Tr.name(to)}  ·  $text", r.text) }
                is Tr.Result.Missing -> show(L.t("Sprachpaket {0} laden", Tr.name(r.code)), L.t("einmal ca. 30 MB, danach offline – antippen"), null) {
                    show(L.t("{0} wird geladen …", Tr.name(r.code)), "", null)
                    Tr.download(r.code) { ok -> if (holder.isAttachedToWindow) { if (ok) go() else show(L.t("{0} nicht ladbar", Tr.name(r.code)), L.t("kein Internet?"), null) } }
                }
                is Tr.Result.Fail -> show(L.t("Nicht übersetzt"), r.msg, null)
            }
        }
        // erst übersetzen, wenn kurz nicht getippt wird (nicht bei jedem Buchstaben)
        holder.postDelayed({ if (holder.isAttachedToWindow && input.text.toString() == token) go() }, 300)
    }

    private fun row(h: QuickSearch.Hit, first: Boolean, onClick: () -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(px(10f), px(7f), px(6f), px(7f))
        // oberster Treffer = was Enter nimmt
        background = GradientDrawable().apply { setColor(if (first) Ui.RAISED else 0); cornerRadius = 8 * d }
        foreground = ctx.getDrawable(R.drawable.bar_button)
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply { text = h.title; textSize = if (h.konst == null && h.complete == null && h.fill == null) 19f else 15f; setTextColor(Ui.TEXT); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            addView(TextView(ctx).apply { text = h.sub; textSize = 12f; setTextColor(Ui.TEXT2); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        h.copy?.let { c -> addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_copy); imageTintList = ColorStateList.valueOf(Ui.TEXT2)
            contentDescription = L.t("Kopieren"); setPadding(px(8f), px(8f), px(8f), px(8f))
            background = ctx.getDrawable(R.drawable.bar_button)
            setOnClickListener {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Ergebnis", c))
                android.widget.Toast.makeText(ctx, L.t("Kopiert: {0}", c), android.widget.Toast.LENGTH_SHORT).show()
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
    fun insertQuick(f: String, kind: TextKind) {
        // Tastatur zu, solange das Popup noch den Fokus hat – danach bliebe sie stehen
        (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(bar.input.windowToken, 0)
        pw.dismiss()
        val p = active.view.addTextCentered(TextBox(0f, 0f, cfg.textSizePt, cfg.text.color, f, kind))
        toast(L.t("Auf Seite {0} eingefügt – mit „Auswahl“ verschieben", p + 1), long = true)
    }
    bar = QuickBar(this, calc, onPage = { f -> insertQuick(f, TextKind.FORMULA) },
        onText = { f -> insertQuick(f, TextKind.TEXT) }, onGraph = { f ->
        (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(bar.input.windowToken, 0)
        pw.dismiss()
        val p = active.view.addTextCentered(TextBox(0f, 0f, 12f, 0xFF1A1A1A.toInt(), graphSpecOf(f).toJson(), TextKind.GRAPH))
        toast(L.t("Graph auf Seite {0} – doppelt antippen zum Bearbeiten, mit der Auswahl verschieben oder größer ziehen", p + 1), long = true)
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
