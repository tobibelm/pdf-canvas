package de.belm.pdfcanvas

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Graph-Werkzeug: Funktionen von x eintippen (bis 5), interaktiv verschieben/zoomen, besondere Punkte einblenden,
 * Wertetabelle. „Auf Seite“ setzt ein Graph-Objekt, das sich später mit Doppeltippen wieder hier bearbeiten lässt.
 * [edit]: Beschreibung des zu bearbeitenden Graph-Objekts (dann heißt der Knopf „Übernehmen“).
 */
class GraphPanel(
    private val ctx: Context, private val vars: Map<String, Cx>, private val edit: GraphSpec?,
    /** false: [edit] ist nur ein Startwert (z. B. erkannte Handschrift), es gibt noch kein Graph-Objekt auf der Seite. */
    private val isEdit: Boolean = edit != null,
    private val onPlace: (GraphSpec) -> Unit,
) {
    private val ui = PopupUi(ctx)
    private val d = ui.d
    private fun px(v: Float) = (v * d).toInt()

    // Bearbeiten: eigene Kopie (das neue Fenster soll nicht die Sitzungs-Funktionen überschreiben)
    private val fns: MutableList<GraphFn> = (edit?.fns ?: sessionFns).map { GraphFn(it.text, it.color) }.toMutableList()
    private var deg = edit?.deg ?: sessionDeg

    fun build(width: Int): View {
        val root = ui.card(width).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            setPadding(px(10f), px(4f), px(10f), px(10f))
        }
        val gv = GraphView(ctx)
        fun mathNow() = GraphMath(vars, deg)
        gv.math = mathNow(); gv.fns = fns
        val view = edit?.let { doubleArrayOf(it.x0, it.x1, it.y0, it.y1) } ?: sessionView
        gv.x0 = view[0]; gv.x1 = view[1]; gv.y0 = view[2]; gv.y1 = view[3]
        val show = edit?.show ?: sessionShow
        gv.showRoots = show[0]; gv.showExtrema = show[1]; gv.showInfl = show[2]; gv.showCross = show[3]
        gv.onChanged = { if (edit == null) { sessionView[0] = gv.x0; sessionView[1] = gv.x1; sessionView[2] = gv.y0; sessionView[3] = gv.y1 } }
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        val redraw = Runnable { gv.math = mathNow(); gv.recompute() }
        lateinit var rows: () -> Unit
        rows = {
            list.removeAllViews()
            fns.forEachIndexed { i, fn ->
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                row.addView(View(ctx).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (Ui.eink) Ui.einkInk(fn.color) else fn.color) } },
                    LinearLayout.LayoutParams(px(12f), px(12f)).apply { marginEnd = px(8f) })
                row.addView(TextView(ctx).apply { text = "${NAMES[i % NAMES.length]}(x) ="; textSize = 14f; setTextColor(Ui.TEXT2); typeface = Fonts.mono })
                val e = EditText(ctx).apply {
                    setText(fn.text); textSize = 16f; setTextColor(Ui.TEXT); typeface = Fonts.sans
                    hint = L.t("z. B. sin(x), x^2 − 4, 1/x"); setHintTextColor(Ui.MUTED)
                    background = null; setPadding(px(8f), px(4f), px(8f), px(4f)); isSingleLine = true
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                }
                val err = TextView(ctx).apply { textSize = 11f; setTextColor(Ui.NEGATIVE); maxLines = 1 }
                fun check() { err.text = if (fn.text.isBlank()) "" else mathNow().valid(fn.text) ?: ""; err.visibility = if (err.text.isEmpty()) View.GONE else View.VISIBLE }
                e.addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable?) {
                        fn.text = s?.toString().orEmpty(); check()
                        gv.removeCallbacks(redraw); gv.postDelayed(redraw, 250)
                    }
                    override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d2: Int) {}
                    override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d2: Int) {}
                })
                row.addView(e, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(TextView(ctx).apply {
                    text = "✕"; textSize = 14f; setTextColor(Ui.TEXT2); gravity = Gravity.CENTER
                    setPadding(px(10f), px(4f), px(10f), px(4f)); foreground = ctx.getDrawable(R.drawable.bar_button)
                    contentDescription = L.t("Funktion entfernen")
                    setOnClickListener { fns.removeAt(i); rows(); gv.recompute() }
                })
                list.addView(row, LinearLayout.LayoutParams(-1, -2))
                list.addView(err, LinearLayout.LayoutParams(-1, -2).apply { marginStart = px(20f) })
                check()
            }
            if (fns.size < 5) list.addView(TextView(ctx).apply {
                text = L.t("+ Funktion"); textSize = 14f; setTextColor(Ui.ACCENT)
                setPadding(px(20f), px(4f), px(8f), px(4f)); foreground = ctx.getDrawable(R.drawable.bar_button)
                // erste freie Farbe: die Tabelle unterscheidet die Funktionen an der Farbe
                setOnClickListener { fns.add(GraphFn("", GRAPH_COLORS.firstOrNull { c -> fns.none { it.color == c } } ?: GRAPH_COLORS[fns.size % GRAPH_COLORS.size])); rows() }
            })
        }
        rows()
        root.addView(gv, LinearLayout.LayoutParams(-1, px(280f)).apply { topMargin = px(4f) })
        // Punkte und Winkel: eine kompakte Zeile (seitlich schiebbar statt umbrechen)
        val chips = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(6f), 0, 0) }
        fun chip(t: String, on: Boolean, f: (TextView, Boolean) -> Unit): TextView = TextView(ctx).apply {
            var st = on
            text = L.t(t); textSize = 12f; maxLines = 1
            fun style() {
                setTextColor(if (st) Ui.TEXT else Ui.TEXT2)
                background = GradientDrawable().apply {
                    setColor(if (st) (Ui.ACCENT and 0xFFFFFF) or 0x2E000000 else Ui.TILE); cornerRadius = 12 * d
                    setStroke(px(if (st) 1.5f else 1f), if (st) Ui.ACCENT else Ui.LINE)
                }
            }
            style()
            setPadding(px(10f), px(4f), px(10f), px(4f))
            setOnClickListener { st = !st; style(); f(this, st) }
        }
        fun lp() = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = px(6f) }
        fun keep() { if (edit == null) { sessionShow[0] = gv.showRoots; sessionShow[1] = gv.showExtrema; sessionShow[2] = gv.showInfl; sessionShow[3] = gv.showCross } }
        chips.addView(chip("Nullstellen", gv.showRoots) { _, on -> gv.showRoots = on; keep(); gv.recompute() }, lp())
        chips.addView(chip("Extrema", gv.showExtrema) { _, on -> gv.showExtrema = on; keep(); gv.recompute() }, lp())
        chips.addView(chip("Wendepunkte", gv.showInfl) { _, on -> gv.showInfl = on; keep(); gv.recompute() }, lp())
        chips.addView(chip("Schnittpunkte", gv.showCross) { _, on -> gv.showCross = on; keep(); gv.recompute() }, lp())
        chips.addView(chip(if (deg) "Grad" else "Bogenmaß", false) { v, _ ->
            deg = !deg; if (edit == null) sessionDeg = deg
            v.text = L.t(if (deg) "Grad" else "Bogenmaß"); gv.math = mathNow(); gv.recompute()
        }, lp())
        root.addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        val acts = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun act(label: String, primary: Boolean, f: () -> Unit) = acts.addView(TextView(ctx).apply {
            text = L.t(label); textSize = 13f; gravity = Gravity.CENTER; maxLines = 1
            setTextColor(if (primary) Ui.PRIMARY_TEXT else Ui.TEXT)
            background = GradientDrawable().apply { setColor(if (primary) Ui.TEXT else Ui.TILE); cornerRadius = 10 * d; if (!primary) setStroke(px(1f), Ui.LINE) }
            foreground = ctx.getDrawable(R.drawable.bar_button)
            setPadding(px(8f), px(6f), px(8f), px(6f))
            setOnClickListener { f() }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(px(3f), px(8f), px(3f), 0) })
        act("Wertetabelle", false) { showTable(gv) }
        act("Einpassen", false) { gv.fit() }
        act(if (isEdit) "Übernehmen" else "Auf Seite", true) {
            // ohne Funktion oder mit Fehler in einer nichts einsetzen (sonst stünde ein leerer Graph auf der Seite) – und sagen, warum
            val used = fns.map { it.text }.filter { it.isNotBlank() }
            val why = if (used.isEmpty()) L.t("Bitte eine Funktion eingeben, z. B. sin(x)") else used.firstNotNullOfOrNull { t -> mathNow().valid(t)?.let { "$t: $it" } }
            if (why != null) { android.widget.Toast.makeText(ctx, why, android.widget.Toast.LENGTH_SHORT).show(); return@act }
            // neue Funktionen gelten erst, wenn der Graph eingesetzt ist (Schließen ohne „Auf Seite“ lässt die Sitzung, wie sie war)
            if (edit == null) { sessionFns.clear(); sessionFns.addAll(fns.map { GraphFn(it.text, it.color) }) }
            onPlace(gv.spec())
        }
        root.addView(acts)
        // beim ersten Öffnen passend einpassen, danach die zuletzt gewählte Ansicht
        gv.post { if (edit == null && !sessionFitted) { sessionFitted = true; gv.fit() } else gv.recompute() }
        return ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(root) }
    }

    /** Wertetabelle und besondere Punkte (Nullstellen, Extrema, Wendepunkte, Schnittpunkte) als Tabs, alles im sichtbaren Bereich. */
    private fun showTable(gv: GraphView) {
        val used = fns.withIndex().filter { it.value.text.isNotBlank() }
        if (used.isEmpty()) { android.widget.Toast.makeText(ctx, L.t("Bitte eine Funktion eingeben, z. B. sin(x)"), android.widget.Toast.LENGTH_SHORT).show(); return }
        fun name(i: Int) = "${NAMES[i % NAMES.length]}(x)"
        fun col(c: Int) = if (Ui.eink) Ui.einkInk(c) else c
        val nameOf = used.associate { it.value.color to name(it.index) }
        val values = gv.table(21)
        val pts = gv.allPoints()
        val m = gv.math
        ui.dialog(L.t("Wertetabelle"), sub = L.t("Sichtbarer Bereich: x von {0} bis {1}", GraphMath.short(gv.x0), GraphMath.short(gv.x1)), width = 540) { c, _ ->
            val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            // eine Tabellenzeile: Zellen gleich breit, Zahlen rechtsbündig, jede zweite Zeile leicht hinterlegt
            fun row(cells: List<Pair<String, Int>>, head: Boolean, odd: Boolean) = body.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                if (head) background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d }
                else if (odd) background = GradientDrawable().apply { setColor(Ui.TILE); alpha = 110; cornerRadius = 6 * d }
                setPadding(px(6f), px(if (head) 7f else 5f), px(6f), px(if (head) 7f else 5f))
                cells.forEachIndexed { k, (t, color) ->
                    addView(TextView(ctx).apply {
                        text = t; textSize = 14f; setTextColor(color); isSingleLine = true
                        // Zahlen in fester Breite (Kommas untereinander), Wörter normal
                        typeface = if (head || k == 0 || t.any { it.isLetter() }) Fonts.sans else Fonts.mono
                        gravity = if (k == 0) Gravity.START else Gravity.END
                        if (head) paint.isFakeBoldText = true
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
            })
            fun empty(t: String) = body.addView(TextView(ctx).apply { text = L.t(t); textSize = 14f; setTextColor(Ui.MUTED); setPadding(px(6f), px(14f), px(6f), px(14f)) })
            fun num(v: Double?) = v?.let { GraphMath.short(it) } ?: "—"
            fun pointTab(kinds: Set<Int>, none: String) {
                val l = pts.filter { it.kind in kinds }
                if (l.isEmpty()) { empty(none); return }
                val withKind = kinds.size > 1
                row(listOfNotNull(L.t("Funktion") to Ui.TEXT2, if (withKind) L.t("Art") to Ui.TEXT2 else null, "x" to Ui.TEXT2, "y" to Ui.TEXT2), true, false)
                l.forEachIndexed { i, p ->
                    val who = if (p.kind == GraphPoint.CROSS) {
                        // Partner: die andere Kurve, die an dieser Stelle denselben Wert hat
                        val other = used.firstOrNull { o -> o.value.color != p.color && m?.f(o.value.text, p.x)?.let { y -> kotlin.math.abs(y - p.y) < 1e-6 * maxOf(1.0, kotlin.math.abs(p.y)) } == true }
                        "${nameOf[p.color] ?: "?"} = ${other?.let { name(it.index) } ?: "?"}"
                    } else nameOf[p.color] ?: "?"
                    val kind = L.t(if (p.kind == GraphPoint.MAX) "Hochpunkt" else if (p.kind == GraphPoint.MIN) "Tiefpunkt" else p.label)
                    row(listOfNotNull(who to col(p.color), if (withKind) kind to Ui.TEXT else null, num(p.x) to Ui.TEXT, num(p.y) to Ui.TEXT), false, i % 2 == 1)
                }
            }
            fun show(t: Int) {
                body.removeAllViews()
                when (t) {
                    0 -> {
                        row(listOf("x" to Ui.TEXT2) + used.map { name(it.index) to col(it.value.color) }, true, false)
                        values.forEachIndexed { i, (x, ys) -> row(listOf(num(x) to Ui.TEXT2) + ys.map { num(it) to Ui.TEXT }, false, i % 2 == 1) }
                    }
                    1 -> pointTab(setOf(GraphPoint.ROOT), "Keine Nullstellen im sichtbaren Bereich")
                    2 -> pointTab(setOf(GraphPoint.MAX, GraphPoint.MIN), "Keine Hoch- oder Tiefpunkte im sichtbaren Bereich")
                    3 -> pointTab(setOf(GraphPoint.INFL), "Keine Wendepunkte im sichtbaren Bereich")
                    else -> if (used.size < 2) empty("Für Schnittpunkte mindestens zwei Funktionen eintippen")
                        else pointTab(setOf(GraphPoint.CROSS), "Keine Schnittpunkte im sichtbaren Bereich")
                }
            }
            ui.segmented(c, listOf("Werte", "Nullstellen", "Extrema", "Wendepunkte", "Schnittpunkte").map { L.t(it) }, 0) { show(it) }
            c.addView(body)
            show(0)
            // Höhe der Wertetabelle behalten: kürzere Tabs sollen den Dialog nicht springen lassen
            body.post { body.minimumHeight = body.height }
        }
    }

    companion object {
        private const val NAMES = "fghkp"
    }
}

/** Funktionen und Ansicht des Graph-Werkzeugs (bleiben, solange die App läuft). */
internal val GRAPH_COLORS = intArrayOf(0xFF378ADD.toInt(), 0xFFD85A30.toInt(), 0xFF1D9E75.toInt(), 0xFF7F77DD.toInt(), 0xFFD4537E.toInt())
private val sessionFns = mutableListOf(GraphFn("sin(x)", GRAPH_COLORS[0]))
private val sessionView = doubleArrayOf(-10.0, 10.0, -6.0, 6.0)
private val sessionShow = booleanArrayOf(true, true, false, true)
private var sessionDeg = false
private var sessionFitted = false
