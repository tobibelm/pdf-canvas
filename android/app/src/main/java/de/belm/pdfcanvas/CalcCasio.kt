package de.belm.pdfcanvas

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * Anzeige wie am Casio fx-991 (SETUP): Norm 1/2, Fix n (Nachkommastellen), Sci n (signifikante Stellen).
 * Rnd rundet den Wert wirklich auf das, was angezeigt wird.
 */
object CasioFmt {
    /** Zahltext vergleichbar machen: Minus und Leerzeichen (auch schmales geschütztes) vereinheitlichen. */
    fun plain(s: String) = s.replace('−', '-').filterNot { it.isWhitespace() || it == '\u202F' }

    /** 0 Norm 1, 1 Norm 2, 2 Fix, 3 Sci. */
    var mode = 0
    /** Stellen für Fix (0–9) bzw. Sci (1–10). */
    var n = 4

    val label get() = when (mode) { 1 -> "Norm2"; 2 -> "Fix$n"; 3 -> "Sci$n"; else -> "Norm1" }

    // Dezimalzeichen der Sprache (deutsch Komma, englisch Punkt); Tausender bleiben schmale Leerzeichen
    private fun g(s: String) = group(if (L.dec == ',') s.replace('.', ',') else s)

    /** Tausender mit schmalem Leerzeichen trennen (1 120 000), wie bei CalcES; Nachkommastellen bleiben. */
    fun group(s: String): String {
        val m = Regex("^([−-]?)(\\d+)(.*)$").find(s) ?: return s
        val (sign, int, rest) = m.destructured
        if (int.length < 4) return s
        return sign + int.reversed().chunked(3).joinToString(" ").reversed() + rest
    }
    private fun trim(s: String) = if (!s.contains(L.dec)) s else s.trimEnd('0').trimEnd(L.dec)

    /** Mantisse mit [sig] signifikanten Stellen × 10ᵉ. */
    fun sci(x: Double, sig: Int, trimZeros: Boolean): String {
        if (x == 0.0) return "0"
        var e = floor(log10(abs(x))).toInt()
        var m = x / 10.0.pow(e)
        var ms = g(String.format(Locale.ROOT, "%.${(sig - 1).coerceAtLeast(0)}f", m))
        if (ms.trimStart('-').startsWith("10")) { e += 1; m /= 10; ms = g(String.format(Locale.ROOT, "%.${(sig - 1).coerceAtLeast(0)}f", m)) }
        if (trimZeros) ms = trim(ms)
        return ms.replace("-", "−") + " × 10" + EtCalc.sup(e)
    }

    /** Zahl als Klartext mit 12 Stellen und Komma fürs Eingabefeld; null bei ∞/NaN (BigDecimal würde abstürzen). */
    fun plain12(x: Double): String? =
        if (!x.isFinite()) null else java.math.BigDecimal(x).round(java.math.MathContext(12)).stripTrailingZeros().toPlainString().replace('.', L.dec)

    /** Zehn signifikante Stellen, ohne überflüssige Nullen. */
    private fun plain(x: Double): String {
        val e = floor(log10(abs(x))).toInt()
        val dec = (9 - e).coerceIn(0, 15)
        return trim(g(String.format(Locale.ROOT, "%.${dec}f", x))).replace("-", "−")
    }

    fun show(x: Double): String {
        if (x.isNaN()) return "Math ERROR"
        if (x.isInfinite()) return if (x > 0) "∞" else "−∞"
        if (x == 0.0 && mode != 2 && mode != 3) return "0"
        val a = abs(x)
        return when (mode) {
            2 -> if (a >= 1e10) sci(x, 10, true) else g(String.format(Locale.ROOT, "%.${n}f", x).let { f -> if (f.startsWith("-") && f.all { it in "-0." }) f.substring(1) else f }).replace("-", "−")   // kein „−0,0000“
            3 -> sci(x, n, false)
            else -> {
                val lo = if (mode == 0) 1e-2 else 1e-9
                if (a < lo || a >= 1e10) sci(x, 10, true) else plain(x)
            }
        }
    }

    /** Rnd: auf die angezeigten Stellen runden. */
    fun round(x: Double): Double {
        if (!x.isFinite() || x == 0.0) return x
        return when (mode) {
            2 -> if (abs(x) >= 1e10) roundSig(x, 10) else { val f = 10.0.pow(n); EtCalc.rnd(x * f) / f }
            3 -> roundSig(x, n)
            else -> roundSig(x, 10)
        }
    }

    private fun roundSig(x: Double, sig: Int): Double {
        val e = floor(log10(abs(x))).toInt()
        val f = 10.0.pow(sig - 1 - e)
        return if (f.isFinite() && f > 0) EtCalc.rnd(x * f) / f else x
    }

    /** ENG: Exponent als Vielfaches von 3, um [shift] Dreierschritte verschoben (ENG = −1 … wie am Casio). */
    fun eng(x: Double, shift: Int): String {
        if (x == 0.0 || !x.isFinite()) return show(x)
        val base = floor(log10(abs(x)) / 3).toInt() * 3
        // nicht über die Zahl hinaus schieben: die Mantisse bliebe sonst unter 1 und würde zu 0 gerundet
        val maxShift = (floor(log10(abs(x))).toInt() - base) / 3
        val e = base + (if (shift > maxShift) maxShift else shift) * 3
        if (e < -308 || e > 308) return show(x)   // weiter gedreht, als eine Zahl tragen kann
        val m = x / 10.0.pow(e)
        return trim(g(String.format(Locale.ROOT, "%.9f", m))).replace("-", "−") + " × 10" + EtCalc.sup(e)
    }
}

/**
 * Rechner-Panel. Zwei Modi:
 *  - Tasten: wie ein Casio fx-991 / CalcES – nur Tastendrücke, Display mit der Rechnung als Formel und dem Ergebnis.
 *  - Tastatur: wie ein Online-Rechner – die ganze Formel tippen, Vorschläge für Konstanten und Funktionen.
 */
class CalcPanel(private val ctx: Context, private val calc: EtCalc, private val onInsert: (String) -> Unit, private val close: () -> Unit) {
    private val ui = PopupUi(ctx)
    private val d = ui.d
    private fun px(v: Float) = (v * d).toInt()
    /** Verlauf aller Rechnungen (bleibt über das Schließen des Rechners und App-Neustarts erhalten, höchstens 60). */
    private val history get() = calcHistory
    init {
        if (!calcHistoryLoaded) {
            calcHistoryLoaded = true
            runCatching {
                val a = org.json.JSONArray(ctx.getSharedPreferences("calc", Context.MODE_PRIVATE).getString("hist", "[]"))
                for (i in 0 until a.length()) a.getJSONArray(i).let { calcHistory.add(it.getString(0) to it.getString(1)) }
            }
        }
        // nach einem Neustart: „Ans“ (und die Variablen) aus dem Gespeicherten, genau und nicht aus dem Anzeigetext
        runCatching {
            val sp = ctx.getSharedPreferences("calc", Context.MODE_PRIVATE)
            calc.angleDeg = sp.getBoolean("angleDeg", calc.angleDeg)
            CasioFmt.mode = sp.getInt("fmtMode", CasioFmt.mode).coerceIn(0, 3)
            CasioFmt.n = sp.getInt("fmtN", CasioFmt.n).coerceIn(0, 10)
            if (calc.ans == null) sp.getString("ans", null)?.let { EtCalc.ansFromText(it) }?.let { calc.ans = it }
            if (calc.vars.isEmpty()) sp.getString("vars", null)?.let { org.json.JSONObject(it) }?.let { o ->
                for (k in o.keys()) EtCalc.ansFromText(o.getString(k))?.let { calc.vars[k] = it }
            }
        }
        // alte Daten: „Ans“ ist das letzte Ergebnis im Verlauf (sonst zeigt das Display ein Kästchen, das nicht rechnet)
        if (calc.ans == null) history.lastOrNull()?.second
            ?.replace(" ", "")?.replace(" ", "")?.replace(',', '.')?.replace('−', '-')?.toDoubleOrNull()
            ?.let { calc.ans = Cx(it) }
    }
    init {
        // nach „=“ geschlossen: neu anfangen (das Ergebnis steht im Verlauf); sonst die angefangene Eingabe weiter
        if (calcDone) { calcExpr = ""; calcCur = 0; calcDone = false }
    }
    private fun addHistory(p: Pair<String, String>) {
        if (calcHistory.lastOrNull() == p) return
        calcHistory.add(p)
        while (calcHistory.size > 60) calcHistory.removeAt(0)
        saveHistory()
    }
    /** Ans und Variablen genau (als Zahl, nicht als Anzeigetext) merken – überleben den Neustart. */
    private fun saveState() {
        val e = ctx.getSharedPreferences("calc", Context.MODE_PRIVATE).edit()
        e.putBoolean("angleDeg", calc.angleDeg)
        e.putInt("fmtMode", CasioFmt.mode); e.putInt("fmtN", CasioFmt.n)
        calc.ans?.let { e.putString("ans", EtCalc.ansToText(it)) } ?: e.remove("ans")
        e.putString("vars", org.json.JSONObject().apply { for ((k, v) in calc.vars) put(k, EtCalc.ansToText(v)) }.toString())
        e.apply()
    }
    private fun saveHistory() {
        val a = org.json.JSONArray()
        for ((e, r) in calcHistory) a.put(org.json.JSONArray().put(e).put(r))
        ctx.getSharedPreferences("calc", Context.MODE_PRIVATE).edit().putString("hist", a.toString()).apply()
    }

    // im hellen Modus kräftigere Töne (das helle Orange/Lila war auf hellem Grund kaum zu lesen)
    private val orange get() = if (Ui.eink && !Ui.einkColor) Ui.TEXT else if (Ui.dark) 0xFFE5A04D.toInt() else 0xFFB4540A.toInt()
    private val violet get() = if (Ui.eink && !Ui.einkColor) Ui.TEXT else if (Ui.dark) 0xFFB08CF0.toInt() else 0xFF6532C9.toInt()

    // ---- Zustand Tasten-Modus ----
    private var expr: String get() = calcExpr; set(v) { calcExpr = v }
    private var cur: Int get() = calcCur; set(v) { calcCur = v }
    /** Ergebnis steht (nach „=“): nächste Ziffer beginnt neu, ein Operator rechnet mit Ans weiter. */
    private var done: Boolean get() = calcDone; set(v) { calcDone = v }
    private var last: Cx? = null
    private var lastExpr = ""
    private var shiftOn = false
    private var alphaOn = false
    private var storePending = false
    /** Ziele für STO (wie beim Casio); jede andere Taste bricht das Speichern ab. */
    private val STO_VARS = setOf("A", "B", "C", "D", "X", "Y")
    /** Ergebnis als Bruch (S⇔D) bzw. ENG-Verschiebung; null = normal. */
    private var asFraction = false
    private var engShift: Int? = null
    private var histPos = -1
    private var error = ""
    /** [error] ist ein Hinweis (gedämpft), keine Fehlermeldung (rot) – Flag statt Textvergleich, der Text ist übersetzt. */
    private var errorInfo = false

    private lateinit var root: LinearLayout
    private var flexible = false
    private var width = 0
    /** Faktor für die Tastenhöhe: wird kleiner, bis das ganze Rechner-Fenster auf den Bildschirm passt. */
    private var keyScale = 1f
    /** Höchste Höhe des Inhalts in px (0 = egal). */
    var maxHeight = 0
    /** Platz für die Reiter in der Titelleiste des Fensters (spart eine Zeile); null = über dem Inhalt. */
    var tabHost: LinearLayout? = null

    /** Mit einer Rechnung starten (z. B. aus erkannter Handschrift): Tasten-Modus, Cursor am Ende, noch nicht gerechnet. */
    fun preset(e: String) { expr = e; cur = e.length; done = false; error = ""; calcKb = false; tab = 0 }

    /** Tasten etwas flacher machen (Fenster zu hoch für den Bildschirm). false = geht nicht weiter. */
    fun shrink(): Boolean {
        if (keyScale <= 0.4f || tab != 0 || calcKb) return false
        keyScale = (keyScale * 0.9f).coerceAtLeast(0.4f)
        root.forEachDeep { it.requestLayout() }
        return true
    }

    /** Größer gezogen: Tasten dürfen wieder wachsen. */
    fun grow() { if (keyScale < 1f) { keyScale = 1f; root.forEachDeep { it.requestLayout() } } }

    fun build(width: Int, flexible: Boolean = false): View {
        this.width = width; this.flexible = flexible
        root = ui.card(width)
        if (flexible) root.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        root.setPadding(px(10f), px(4f), px(10f), px(10f))
        // im schwebenden Fenster zeichnet das Fenster den Hintergrund (sonst läge hier ein eigenes Weiß darüber)
        if (flexible) root.background = null
        render()
        return ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(root); layoutParams = LinearLayout.LayoutParams(px(width.toFloat()), LinearLayout.LayoutParams.WRAP_CONTENT) }
    }

    private var tab = lastCalcTab.coerceAtMost(3)

    private fun render() {
        root.removeAllViews()
        if (!flexible) ui.header(root, L.t("Rechner"), onClose = close)
        val th = tabHost
        if (th != null) { th.removeAllViews(); th.addView(tabs()) }
        else root.addView(tabs(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8f) })
        when (tab) {
            1 -> konstPage()
            2 -> convPage()
            3 -> historyPage()
            else -> if (calcKb) keyboardMode() else keysMode()
        }
    }

    private fun setTab(i: Int) { tab = i; lastCalcTab = i; render() }

    /** Reiter: Rechnen · Konstanten · Umrechnen (schmal, wie Chips). */
    private fun tabs(): View {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, l) in listOf("Rechnen", "Konstanten", "Umrechnen", "Verlauf").withIndex()) row.addView(TextView(ctx).apply {
            text = L.t(l); textSize = 13f; gravity = Gravity.CENTER; maxLines = 1
            val on = i == tab
            setTextColor(if (on) Ui.TEXT else Ui.TEXT2)
            if (on) paint.isFakeBoldText = true
            background = GradientDrawable().apply {
                setColor(if (on) Ui.RAISED else 0); cornerRadius = 16 * d
                if (on) setStroke(px(1f), Ui.LINE_STRONG)
            }
            foreground = ctx.getDrawable(R.drawable.bar_button)
            setPadding(px(8f), px(4f), px(8f), px(4f))
            setOnClickListener { if (!on) setTab(i) }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(2f) })
        // schmales Fenster: Reiter seitlich schieben statt umbrechen
        return android.widget.HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    /** Ausgewähltes (Konstante, umgerechneter Wert) in die Rechnung übernehmen und zurück zum Rechnen. */
    private fun takeOver(t: String) {
        setTab(0)
        if (calcKb) kbInsert?.invoke(t) else { insert(t); refresh() }
    }

    /** Kleiner Umschalter „Tasten | Tastatur“ (oben rechts im Display bzw. über dem Eingabefeld). */
    private fun modeToggle(kb: Boolean = calcKb, set: (Boolean) -> Unit = { calcKb = it; render() }): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE) }
        }
        for ((i, l) in listOf("Tasten", "Tastatur").withIndex()) box.addView(TextView(ctx).apply {
            text = L.t(l); textSize = 12f; gravity = Gravity.CENTER
            val on = (i == 1) == kb
            setTextColor(if (on) Ui.TEXT else Ui.TEXT2)
            if (on) background = GradientDrawable().apply { setColor(Ui.RAISED); cornerRadius = 7 * d; setStroke(px(1f), Ui.LINE_STRONG) }
            setPadding(px(10f), px(2f), px(10f), px(2f))
            setOnClickListener { if (!on) set(i == 1) }
        })
        return box
    }

    // =====================================================================================
    // Tasten-Modus
    // =====================================================================================
    private lateinit var status: TextView
    private lateinit var math: MathView
    /** Frühere Rechnungen direkt im Display über der aktuellen (wie bei CalcES); antippen holt sie zurück. */
    private lateinit var histBox: LinearLayout
    private lateinit var resLine: TextView
    private lateinit var subLine: TextView
    private lateinit var pad: LinearLayout

    private fun keysMode() {
        // Display
        val lcd = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12f), px(5f), px(12f), px(6f))
            background = GradientDrawable().apply { setColor(Ui.RAISED); cornerRadius = 10 * d; setStroke(px(1f), Ui.LINE) }
        }
        status = TextView(ctx).apply { textSize = 11f; setTextColor(Ui.MUTED); typeface = Fonts.mono; maxLines = 1 }
        val statusRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        statusRow.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        statusRow.addView(modeToggle())
        math = MathView(ctx).apply { textColor = Ui.TEXT; sizeSp = 18f; minimumHeight = px(24f) }
        // feste Höhe für zwei Zeilen: das Display wächst beim Rechnen nicht, die Tasten springen nicht
        histBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM }
        resLine = TextView(ctx).apply { textSize = 22f; setTextColor(Ui.TEXT); gravity = Gravity.END; typeface = Fonts.sans; maxLines = 1; includeFontPadding = false; setAutoSizeTextTypeUniformWithConfiguration(11, 22, 1, android.util.TypedValue.COMPLEX_UNIT_SP) }
        subLine = TextView(ctx).apply { textSize = 13f; setTextColor(Ui.TEXT2); gravity = Gravity.END; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; includeFontPadding = false }
        math.setOnTouchListener { v, e ->
            if (e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                // Rechnung antippen: Cursor genau dorthin, auch in Zähler/Nenner (wie bei CalcES) – auch nach „=“ wieder bearbeiten
                val f = (e.x / v.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                done = false; error = ""
                cur = math.caretAt(expr, e.x, e.y).coerceIn(0, expr.length)
                if (f > 0.98f) cur = expr.length
                refresh()
            }
            true
        }
        resLine.setOnClickListener { showFormats() }
        subLine.setOnClickListener { showFormats() }
        lcd.addView(statusRow); lcd.addView(histBox, LinearLayout.LayoutParams(-1, px(64f))); // alle Zeilen feste Höhe: wächst eine mit dem Inhalt (Bruch, langes Ergebnis, Meldung), rutschen sonst die Tasten
        lcd.addView(math, LinearLayout.LayoutParams(-1, px(36f))); lcd.addView(resLine, LinearLayout.LayoutParams(-1, px(28f))); lcd.addView(subLine, LinearLayout.LayoutParams(-1, px(18f)))
        root.addView(lcd, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(4f) })
        pad = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(pad)
        buildPad()
        // Aktionen
        val acts = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun act(label: String, primary: Boolean, f: () -> Unit) = acts.addView(TextView(ctx).apply {
            text = L.t(label); textSize = 13f; gravity = Gravity.CENTER
            setTextColor(if (primary) Ui.PRIMARY_TEXT else Ui.TEXT)
            background = GradientDrawable().apply { setColor(if (primary) Ui.TEXT else Ui.TILE); cornerRadius = 10 * d; if (!primary) setStroke(px(1f), Ui.LINE) }
            foreground = ctx.getDrawable(R.drawable.bar_button)
            setPadding(px(8f), px(6f), px(8f), px(6f))
            setOnClickListener { f() }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(px(3f), px(8f), px(3f), 0) })
        act("Kopieren", false) { copy() }
        act("Auf Seite", true) { toPage() }
        root.addView(acts)
        refresh()
    }

    /** Taste: Haupt-, SHIFT- (orange) und ALPHA-Belegung (lila). Aktionen beginnen mit #. */
    private class B(val label: String, val ins: String = label)
    private class Key(val main: B, val shift: B? = null, val alpha: B? = null, val kind: Int = 1)

    private fun buildPad() {
        pad.removeAllViews()
        // Kopfzeile: SHIFT ALPHA  [◀ ▲ ▼ ▶]  MODE  AC
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        fun cellLp(w: Float) = LinearLayout.LayoutParams(0, -2, w).apply { setMargins(px(3f), px(1f), px(3f), px(1f)) }
        head.addView(modKey("SHIFT", shiftOn, orange) { shiftOn = !shiftOn; alphaOn = false; buildPad() }, cellLp(1f))
        head.addView(modKey("ALPHA", alphaOn, violet) { alphaOn = !alphaOn; shiftOn = false; buildPad() }, cellLp(1f))
        val dpad = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(Ui.RAISED); cornerRadius = 22 * d; setStroke(px(1f), Ui.LINE) }
            fun arrow(t: String, x: String, hint: String) = addView(KeyFace(ctx, 0.54f, ::keyScale).apply {
                text = t; textSize = 14f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER; contentDescription = L.t(hint)
                foreground = ctx.getDrawable(R.drawable.bar_button)
                setOnClickListener { press(x) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            arrow("◀", "#L", "Cursor links"); arrow("▲", "#UP", "Vorige Rechnung"); arrow("▼", "#DOWN", "Nächste Rechnung"); arrow("▶", "#R", "Cursor rechts")
        }
        head.addView(dpad, cellLp(2f))
        head.addView(labeled(Key(B("MODE", "#SETUP"), B("SETUP", "#SETUP"))), cellLp(1f))
        head.addView(labeled(Key(B(if (calc.angleDeg) "DEG" else "RAD", "#DRG"))), cellLp(1f))
        pad.addView(head)
        fun row(keys: List<Key>) = pad.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            for (k in keys) addView(labeled(k), cellLp(1f))
        })
        // obere Funktionstasten (6 je Reihe) – Anordnung wie fx-991ES PLUS
        row(listOf(
            Key(B("□/□", "#FRAC"), B("∛", "∛(")),
            Key(B("√□", "√("), B("ˣ√□", "#ROOT")),
            Key(B("x²", "^(2)"), B("x³", "^(3)")),
            Key(B("x^□", "^("), B("log₂", "log2(")),
            Key(B("log", "log("), B("10ˣ", "10^("), B("dB", "db(")),
            Key(B("ln", "ln("), B("eˣ", "exp("), B("dBp", "dbp(")),
        ))
        row(listOf(
            Key(B("(−)", "−"), B("∠", "∠"), B("A", "A")),
            Key(B("x⁻¹", "^(−1)"), B("|x|", "abs("), B("B", "B")),
            Key(B("‖", "‖"), B("x!", "!"), B("C", "C")),
            Key(B("sin", "sin("), B("sin⁻¹", "asin("), B("D", "D")),
            Key(B("cos", "cos("), B("cos⁻¹", "acos("), B("X", "X")),
            Key(B("tan", "tan("), B("tan⁻¹", "atan("), B("Y", "Y")),
        ))
        row(listOf(
            Key(B("RCL", "#RCL"), B("STO", "#STO")),
            Key(B("ENG", "#ENG"), B("←", "#ENGL")),
            Key(B("(", "("), B("Re", "re(")),
            Key(B(")", ")"), B("Im", "im(")),
            Key(B("S⇔D", "#SD"), B("arg", "arg(")),
            Key(B("j", "j"), B("conj", "conj(")),
        ))
        // Ziffernblock (5 je Reihe); ALPHA = ET-Präfixe
        row(listOf(Key(B("7"), B("CONST", "#CONST"), B("G", "G"), kind = 0), Key(B("8"), B("CONV", "#CONV"), B("Ω", "Ω"), kind = 0),
            Key(B("9"), alpha = B("T", "T"), kind = 0), Key(B("DEL", "#DEL"), kind = 3), Key(B("AC", "#AC"), kind = 3)))
        row(listOf(Key(B("4"), alpha = B("m", "m"), kind = 0), Key(B("5"), alpha = B("k", "k"), kind = 0), Key(B("6"), alpha = B("M", "M"), kind = 0),
            Key(B("×", "×")), Key(B("÷", "÷"))))
        row(listOf(Key(B("1"), alpha = B("p", "p"), kind = 0), Key(B("2"), alpha = B("n", "n"), kind = 0), Key(B("3"), alpha = B("µ", "µ"), kind = 0),
            Key(B("+", "+")), Key(B("−", "−"))))
        row(listOf(Key(B("0"), B("Rnd", "#RND"), kind = 0), Key(B(",", ","), kind = 0), Key(B("×10ˣ", "E"), B("π", "π"), B("e", "e"), kind = 0),
            Key(B("Ans", "ans")), Key(B("=", "#="), B("History", "#HIST"), kind = 2)))
    }

    private fun modKey(label: String, on: Boolean, color: Int, f: () -> Unit): View {
        val cell = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        cell.addView(View(ctx), LinearLayout.LayoutParams(-1, px(12f)))
        cell.addView(KeyFace(ctx, 0.54f, ::keyScale).apply {
            text = label; textSize = 12f; gravity = Gravity.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(if (on) Ui.PRIMARY_TEXT else color)
            background = GradientDrawable().apply { setColor(if (on) color else Ui.TILE); cornerRadius = 9 * d; setStroke(px(1f), color) }
            foreground = ctx.getDrawable(R.drawable.bar_button)
            setOnClickListener { f() }
        }, LinearLayout.LayoutParams(-1, -2))
        return cell
    }

    /** Taste mit den Zweitbelegungen darüber: SHIFT links (orange), ALPHA rechts (lila) – wie am Casio. */
    private fun labeled(k: Key): View {
        val cell = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        top.addView(TextView(ctx).apply {
            text = k.shift?.label ?: ""; textSize = if ((k.shift?.label?.length ?: 0) > 4) 9f else 10f; setTextColor(orange); maxLines = 1
            alpha = if (alphaOn) 0.4f else 1f
            if (shiftOn && k.shift != null) paint.isFakeBoldText = true
        }, LinearLayout.LayoutParams(0, -2, if (k.alpha == null) 3f else 1f))
        top.addView(TextView(ctx).apply {
            text = k.alpha?.label ?: ""; textSize = 10f; setTextColor(violet); maxLines = 1; gravity = Gravity.END
            alpha = if (shiftOn) 0.4f else 1f
            if (alphaOn && k.alpha != null) paint.isFakeBoldText = true
        }, LinearLayout.LayoutParams(0, -2, 1f))
        cell.addView(top, LinearLayout.LayoutParams(-1, px(12f)).apply { setMargins(px(3f), 0, px(3f), 0) })
        cell.addView(KeyFace(ctx, if (k.kind == 0 || k.kind >= 2) 0.62f else 0.54f, ::keyScale).apply {
            text = k.main.label
            textSize = when { k.kind == 0 -> 19f; k.main.label.length > 3 -> 13f; else -> 16f }
            gravity = Gravity.CENTER; typeface = Fonts.sans; maxLines = 1
            // orange Taste: dunkle Schrift, wenn das Orange hell ist (dunkles Design), sonst weiß
            setTextColor(when (k.kind) {
                2 -> Ui.PRIMARY_TEXT
                3 -> if (android.graphics.Color.luminance(orange or 0xFF000000.toInt()) < 0.18f) 0xFFFFFFFF.toInt() else 0xFF141415.toInt()
                else -> Ui.TEXT
            })
            background = GradientDrawable().apply {
                setColor(when (k.kind) { 0 -> Ui.RAISED; 2 -> Ui.TEXT; 3 -> orange; else -> Ui.TILE }); cornerRadius = 9 * d
                if (k.kind < 2) setStroke(px(1f), Ui.LINE)
            }
            foreground = ctx.getDrawable(R.drawable.bar_button)
            contentDescription = listOfNotNull(k.main.label, k.shift?.let { "SHIFT ${it.label}" }, k.alpha?.let { "ALPHA ${it.label}" }).joinToString(", ")
            setOnClickListener {
                val used = when { shiftOn && k.shift != null -> k.shift; alphaOn && k.alpha != null -> k.alpha; else -> k.main }
                val wasMod = shiftOn || alphaOn
                shiftOn = false; alphaOn = false
                press(used.ins)
                if (wasMod) buildPad()
            }
            // DEL halten leert die Eingabe – zählt nicht als erstes AC (sonst löschte ein AC danach den ganzen Verlauf)
            if (k.main.ins == "#DEL") setOnLongClickListener { press("#AC"); lastWasAc = false; true }
        }, LinearLayout.LayoutParams(-1, -2))
        return cell
    }

    // ---- Eingabe ----
    private val opStart = setOf("+", "−", "×", "÷", "^(2)", "^(3)", "^(−1)", "!", "^(", "‖")

    private val ROOT_GAP = ")ˣ√("

    private fun insert(s: String) {
        if (done) {
            // nach „=“: Operator rechnet mit dem Ergebnis weiter, alles andere beginnt eine neue Rechnung
            expr = if (s in opStart) "ans" else ""
            cur = expr.length; done = false
        }
        expr = expr.substring(0, cur) + s + expr.substring(cur)
        cur += s.length
        asFraction = false; engShift = null; error = ""
    }

    /** Länge des Bausteins vor dem Cursor (Funktion samt Klammer, ×10^( … wird am Stück gelöscht). */
    private fun tokenBefore(): Int {
        val pre = expr.substring(0, cur)
        Regex("(\\)ˣ√\\(|×10\\^\\(|[A-Za-z][A-Za-z0-9]*\\(|√\\(|∛\\(|\\^\\(|⁻¹|ans)$").find(pre)?.let { return it.value.length }
        return 1
    }

    /** Die Taste davor war „AC“: ein zweites AC leert das ganze Display (Verlauf und Ans), nicht nur die Eingabe. */
    private var lastWasAc = false
    private var lastAcAt = 0L

    private fun press(x: String) {
        val now = android.os.SystemClock.uptimeMillis()
        val doubleAc = x == "#AC" && lastWasAc && now - lastAcAt < 1500
        lastWasAc = x == "#AC"; if (lastWasAc) lastAcAt = now
        if (storePending && x !in STO_VARS) storePending = false   // andere Taste: Speichern abgebrochen
        if (storePending) {
            // STO → Variable: letztes Ergebnis speichern
            storePending = false
            last?.let { calc.vars[x] = it; error = L.t("→ {0} gespeichert", x); errorInfo = true; saveState() }
            refresh(); return
        }
        when (x) {
            "#=" -> evaluate()
            "#HIST" -> { shiftOn = false; setTab(3); return }
            "#AC" -> {
                expr = ""; cur = 0; done = false; error = ""; asFraction = false; engShift = null; histPos = -1; storePending = false
                if (doubleAc) {
                    // zweimal AC: alles auf dem Display weg – Verlauf, Ans-Kästchen, letztes Ergebnis (Variablen bleiben)
                    calcHistory.clear(); saveHistory()
                    calc.ans = null; last = null; lastExpr = ""; saveState()
                }
            }
            "#DEL" -> { error = ""; if (done) { done = false; cur = expr.length } else if (cur > 0) { val n = tokenBefore(); expr = expr.removeRange(cur - n, cur); cur -= n } }
            // ▶/◀ springen über „)ˣ√(“ am Stück: vom Index direkt unter die Wurzel (wie die Kästchen bei CalcES)
            "#L" -> { error = ""; if (done) { done = false; cur = expr.length } else cur = (cur - if (cur >= 4 && expr.startsWith(ROOT_GAP, cur - 4)) 4 else 1).coerceAtLeast(0) }
            "#R" -> { error = ""; if (done) { done = false; cur = 0 } else cur = (cur + if (expr.startsWith(ROOT_GAP, cur)) 4 else 1).coerceAtMost(expr.length) }
            "#ROOT" -> {
                // Vorlage „(Index)ˣ√(Zahl)“, Cursor im Index – erst Index tippen, ▶, dann die Zahl
                insert("()ˣ√()"); cur -= 5
            }
            "#UP", "#DOWN" -> if (history.isNotEmpty()) {
                histPos = if (histPos < 0) history.size - 1 else (histPos + if (x == "#UP") -1 else 1)
                histPos = histPos.coerceIn(0, history.size - 1)
                expr = history[histPos].first; cur = expr.length; done = false; error = ""
            }
            "#FRAC" -> {
                // Bruch: Zähler ist, was vor dem Cursor steht; am Anfang bzw. nach einem Operator „1/“
                val p = if (done) "" else expr.substring(0, cur)
                insert(if (p.isEmpty() || p.last() in "+−×÷(^‖,") "1/" else "/")
            }
            // MODE öffnet SETUP (wie am Casio), die DEG/RAD-Taste schaltet um
            "#DRG" -> { calc.angleDeg = !calc.angleDeg; if (last != null && done) evaluate(again = true); saveState(); buildPad() }
            "#SETUP" -> setup()
            "#RCL" -> recall()
            "#STO" -> { storePending = last != null; errorInfo = last != null; error = if (last == null) L.t("Erst etwas ausrechnen") else L.t("STO → Variable (ALPHA A, B, C, D, X, Y)") }
            "#CONST" -> { setTab(1); return }
            "#CONV" -> { setTab(2); return }
            "#RND" -> last?.let { v ->
                // wie am Casio: Ergebnis auf die angezeigten Stellen runden (Rnd(Ans))
                val r = Cx(CasioFmt.round(v.re), CasioFmt.round(v.im))
                calc.ans = r; ansBefore = r; last = r; expr = "Rnd(ans)"; lastExpr = expr; cur = expr.length; done = true; asFraction = false; engShift = null
                addHistory(expr to CasioFmt.show(r.re)); saveState()
            }
            "#SD" -> if (done && last?.isReal == true) { asFraction = !asFraction; engShift = null }
            "#ENG" -> if (done && last?.isReal == true) { engShift = ((engShift ?: 0) - 1).coerceAtLeast(-8); asFraction = false; done = true; error = "" }
            "#ENGL" -> if (done && last?.isReal == true) { engShift = ((engShift ?: -1) + 1).coerceAtMost(8); asFraction = false; done = true; error = "" }
            else -> insert(x)
        }
        refresh()
    }

    /** Ans vor der letzten Rechnung: DEG/RAD rechnet „ans×2“ noch einmal mit diesem, nicht mit dem schon fertigen Ergebnis. */
    private var ansBefore: Cx? = null

    private fun evaluate(again: Boolean = false) {
        if (expr.isBlank()) return
        if (again) calc.ans = ansBefore else ansBefore = calc.ans
        try {
            val e0 = expr.replace("Rnd(ans)", "ans")
            val open = e0.count { it == '(' } - e0.count { it == ')' }
            val (name, v) = calc.eval(e0 + ")".repeat(open.coerceAtLeast(0)))
            last = v; lastExpr = expr; done = true; error = ""
            asFraction = false; engShift = null; histPos = -1
            if (!again) addHistory(expr to (if (name != null) "$name = " else "") + resultText(v))
            saveState()
        } catch (e: Exception) {
            done = false; error = e.message ?: "Syntax ERROR"; errorInfo = false
        } catch (e: StackOverflowError) {
            done = false; error = L.t("Ausdruck zu verschachtelt"); errorInfo = false
        }
    }

    private fun resultText(v: Cx): String {
        if (!v.isReal) {
            val sign = if (v.im < 0) "−" else "+"
            return "${CasioFmt.show(v.re)} $sign j·${CasioFmt.show(abs(v.im))}"
        }
        engShift?.let { return CasioFmt.eng(v.re, it + 1) }
        if (asFraction) EtCalc.fraction(v.re)?.let { return it.substringBefore(" = ") }
        return CasioFmt.show(v.re)
    }

    private fun refresh() {
        if (!::status.isInitialized) return
        status.text = listOfNotNull(
            if (shiftOn) "S" else null, if (alphaOn) "A" else null, if (storePending) "STO" else null,
            if (calc.angleDeg) "DEG" else "RAD", CasioFmt.label, "Math",
        ).joinToString("  ")
        // „Ans“ als Kästchen mit dem Wert, den es meint (vor „=“ das letzte Ergebnis, danach das davor)
        math.ansText = history.getOrNull(history.size - if (done) 2 else 1)?.second
        fillHistBox()
        // Cursor als Strich in der Formel (nicht nach „=“)
        math.expression = if (done) expr else expr.substring(0, cur) + "|" + expr.substring(cur)
        val v = last
        if (done && v != null) {
            resLine.setTextColor(Ui.TEXT)
            resLine.text = resultText(v)
            subLine.text = when {
                !v.isReal -> if (calc.angleDeg) "${EtCalc.eng(v.abs)} ∠ ${EtCalc.fmt(v.arg * 180 / PI)}°" else "${EtCalc.eng(v.abs)} ∠ ${EtCalc.fmt(v.arg)} rad"
                // ET-Schreibweise mit Präfix dazu, wenn sie anders aussieht
                else -> EtCalc.eng(v.re).let { e -> if (CasioFmt.plain(e) == CasioFmt.plain(CasioFmt.show(v.re))) "" else "= $e" }
            }
        } else {
            resLine.setTextColor(Ui.TEXT2)
            resLine.text = ""
            subLine.text = ""
        }
        if (error.isNotEmpty()) { subLine.setTextColor(if (errorInfo) Ui.TEXT2 else Ui.NEGATIVE); subLine.text = error }
        else subLine.setTextColor(Ui.TEXT2)
        // leere Zeile behält ihren Platz: sonst springen die Tasten, sobald eine Meldung kommt
        subLine.visibility = if (subLine.text.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE
    }

    /** Die letzte Rechnung über der aktuellen (ältere im Reiter „Verlauf“): Ausdruck links, Ergebnis rechts, gedämpft. */
    private fun fillHistBox() {
        histBox.removeAllViews()
        val end = history.size - if (done) 1 else 0
        for (i in (end - 1).coerceAtLeast(0) until end) {
            val (e, r) = history[i]
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                foreground = ctx.getDrawable(R.drawable.bar_button)
                setOnClickListener { expr = e; cur = e.length; done = false; error = ""; histPos = i; lastWasAc = false; refresh() }
            }
            row.addView(MathView(ctx).apply {
                textColor = if (histPos == i) Ui.TEXT else Ui.TEXT2; sizeSp = 14f
                ansText = history.getOrNull(i - 1)?.second
                expression = e
            }, LinearLayout.LayoutParams(-1, -2))
            row.addView(TextView(ctx).apply {
                text = r; textSize = 15f; setTextColor(if (histPos == i) Ui.TEXT else Ui.TEXT2); gravity = Gravity.END; maxLines = 1; includeFontPadding = false
            }, LinearLayout.LayoutParams(-1, -2))
            row.addView(View(ctx).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams(-1, px(1f)).apply { topMargin = px(3f); bottomMargin = px(3f) })
            histBox.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun setup() {
        ui.dialog("SETUP", sub = L.t("Anzeige wie am Casio")) { c, close ->
            ui.label(c, L.t("Zahlen"))
            val modes = listOf("Norm 1", "Norm 2", "Fix", "Sci")
            val nBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            fun nRow() {
                nBox.removeAllViews()
                if (CasioFmt.mode < 2) { ui.hint(nBox, L.t(if (CasioFmt.mode == 0) "Norm 1: ab 0,01 abwärts und ab 10¹⁰ mit × 10ⁿ" else "Norm 2: erst unter 10⁻⁹ mit × 10ⁿ")); return }
                val fix = CasioFmt.mode == 2
                ui.label(nBox, L.t(if (fix) "Nachkommastellen" else "Signifikante Stellen"))
                val opts = if (fix) (0..9).toList() else (1..10).toList()
                CasioFmt.n = CasioFmt.n.coerceIn(opts.first(), opts.last())
                ui.choice(nBox, opts.map { it.toString() }, opts.indexOf(CasioFmt.n), perRow = 5) { i -> CasioFmt.n = opts[i]; saveState(); refresh() }
            }
            ui.segmented(c, modes, CasioFmt.mode) { i -> CasioFmt.mode = i; saveState(); nRow(); refresh() }
            c.addView(nBox); nRow()
            ui.label(c, L.t("Winkel"))
            ui.segmented(c, listOf("Grad (DEG)", "Bogenmaß (RAD)").map { L.t(it) }, if (calc.angleDeg) 0 else 1) { i ->
                calc.angleDeg = i == 0; if (done && last != null) evaluate(again = true); saveState(); refresh()
            }
            ui.hint(c, L.t("Rnd (SHIFT 0) rundet das Ergebnis auf genau die angezeigten Stellen. S⇔D: Bruch ↔ Dezimal. ENG: Exponent in Dreierschritten."))
            ui.button(c, L.t("Fertig"), primary = true) { close() }
        }
    }

    private fun recall() {
        if (calc.vars.isEmpty()) { error = L.t("Noch keine Variablen – SHIFT RCL = STO"); errorInfo = false; refresh(); return }
        ui.dialog(L.t("Variablen"), sub = L.t("Antippen setzt ein")) { c, close ->
            for ((k, v) in calc.vars) ui.listRow(c, R.drawable.ic_text, k, EtCalc.show(v).lineSequence().first()) { close(); insert(k); refresh() }
        }
    }

    /** Verlauf (wie „History“ bei CalcES): alle Rechnungen mit Ergebnis, antippen holt die Rechnung zurück. */
    private fun historyPage() {
        if (history.isEmpty()) { ui.hint(root, L.t("Noch keine Rechnungen. Jede Rechnung mit „=“ landet hier.")); return }
        ui.hint(root, L.t("Antippen holt die Rechnung zurück (zum Weiterrechnen oder Ändern)."))
        for ((e, r) in history.asReversed()) root.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(8f), px(8f), px(8f), px(8f)); background = ctx.getDrawable(R.drawable.bar_button)
            addView(TextView(ctx).apply { text = e.replace("*", "·").replace("||", "‖"); textSize = 14f; setTextColor(Ui.TEXT2); typeface = Fonts.mono; maxLines = 2 })
            addView(TextView(ctx).apply {
                text = r.replace('\n', ' '); textSize = 18f; setTextColor(Ui.TEXT); gravity = Gravity.END; maxLines = 2
                setPadding(0, px(2f), 0, 0)
            }, LinearLayout.LayoutParams(-1, -2))
            setOnClickListener { preset(e); render() }
        }, LinearLayout.LayoutParams(-1, -2))
        ui.button(root, L.t("Verlauf löschen")) { calcHistory.clear(); saveHistory(); render() }
    }

    /** Konstanten: nach Gruppen, Kürzel tippbar; antippen setzt das Kürzel in die Rechnung. */
    private fun konstPage() {
        val search = EditText(ctx).apply {
            hint = L.t("Konstante suchen – Name oder Kürzel, z. B. Licht, Planck, eps0")
            textSize = 16f; ui.styleInput(this); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(konstQuery)
        }
        root.addView(search, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(4f) })
        ui.hint(root, L.t("Antippen setzt das Kürzel in die Rechnung. Im Tastatur-Modus lassen sie sich auch direkt tippen (z. B. eps0, ε0, q, c)."))
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        fun fill() {
            list.removeAllViews()
            val q = search.text.toString().trim()
            val shown = if (q.isEmpty()) CONSTANTS else QuickSearch.constants(q)
            if (shown.isEmpty()) list.addView(TextView(ctx).apply { text = L.t("Keine Konstante gefunden"); textSize = 14f; setTextColor(Ui.TEXT2); setPadding(px(6f), px(12f), 0, 0) })
            konstRows(list, shown, grouped = q.isEmpty())
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { konstQuery = s?.toString().orEmpty(); fill() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        fill()
    }

    private fun konstRows(root: LinearLayout, items: List<Konst>, grouped: Boolean) {
        var group = ""
        for (k in items) {
            if (grouped && k.group != group) { group = k.group; root.addView(TextView(ctx).apply {
                text = L.t(group); textSize = 12f; setTextColor(Ui.MUTED); setPadding(px(6f), px(12f), 0, px(2f)) }) }
            root.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(px(6f), px(7f), px(6f), px(7f)); background = ctx.getDrawable(R.drawable.bar_button)
                addView(TextView(ctx).apply { text = k.name; textSize = 15f; setTextColor(Ui.ACCENT); typeface = Fonts.mono; minWidth = px(72f) })
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(px(8f), 0, 0, 0)
                    addView(TextView(ctx).apply { text = L.t(k.label); textSize = 14f; setTextColor(Ui.TEXT) })
                    addView(TextView(ctx).apply { text = "${EtCalc.fmt(k.value)} ${k.unit}"; textSize = 13f; setTextColor(Ui.TEXT2) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { takeOver(k.name) }
            })
        }
    }

    /**
     * Umrechner, umschaltbar wie der Rechner: „Tasten“ = Größe und Einheiten auswählen (kompakt: Auswahlfelder statt
     * Chip-Wänden, alle Einheiten nur auf Wunsch), „Tastatur“ = frei tippen wie bei Raycast („12 $ in €“, „5 km in mi“).
     */
    private fun convPage() {
        root.addView(modeToggle(convKb) { convKb = it; render() }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; bottomMargin = px(6f) })
        if (convKb) convKeyboard() else convKeys()
    }

    private fun actRow(): Pair<LinearLayout, (String, Boolean, () -> Unit) -> Unit> {
        val acts = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        return acts to { label, primary, f ->
            acts.addView(TextView(ctx).apply {
                text = L.t(label); textSize = 13f; gravity = Gravity.CENTER
                setTextColor(if (primary) Ui.PRIMARY_TEXT else Ui.TEXT)
                background = GradientDrawable().apply { setColor(if (primary) Ui.TEXT else Ui.TILE); cornerRadius = 10 * d; if (!primary) setStroke(px(1f), Ui.LINE) }
                foreground = ctx.getDrawable(R.drawable.bar_button)
                setPadding(px(8f), px(8f), px(8f), px(8f))
                setOnClickListener { f() }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(px(3f), px(10f), px(3f), 0) })
        }
    }

    /** Umrechnen mit Tasten: Größe ▾, darunter „von“ (Wert + Einheit ▾), ⇅, „nach“ (Ergebnis + Einheit ▾). */
    private fun convKeys() {
        val curIdx = CONVERSIONS.size   // letzte Größe: Währung (EZB-Kurse)
        val labels = CONVERSIONS.map { L.t(it.label) } + L.t("Währung")
        var cat = lastConv.coerceIn(0, curIdx)
        var from = convFrom; var to = convTo
        var valueText = last?.takeIf { it.isReal }?.re?.let { QuickConvert.plainText(it) } ?: "1"
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(box)
        var render = 0
        lateinit var show: () -> Unit
        show = show@{
            val my = ++render
            box.removeAllViews()
            // Einheiten der Größe: Namen und Umrechnung a → b
            val rates = if (cat == curIdx) Fx.rates(ctx) else null
            val names: List<String> = if (cat == curIdx) {
                val first = listOf("EUR", "USD", "GBP", "CHF", "JPY")
                first + (rates?.keys.orEmpty() + "EUR").filter { it !in first }.sorted()
            } else CONVERSIONS[cat].units.map { it.first }
            fun convert(v: Double, a: Int, b: Int): Double? = if (cat == curIdx) {
                val r = rates ?: return null
                val ra = if (names[a] == "EUR") 1.0 else r[names[a]] ?: return null
                val rb = if (names[b] == "EUR") 1.0 else r[names[b]] ?: return null
                v / ra * rb
            } else runCatching { CONVERSIONS[cat].units[b].third(CONVERSIONS[cat].units[a].second(v)) }.getOrNull()?.takeIf { it.isFinite() }
            from = from.coerceIn(0, names.size - 1); to = to.coerceIn(0, names.size - 1)
            fun pickCat(i: Int) { cat = i; lastConv = i; from = 0; to = 1; convFrom = 0; convTo = 1; show() }
            // Größe
            val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(TextView(ctx).apply { text = L.tc("Größe", "conv"); textSize = 13f; setTextColor(Ui.TEXT2); setPadding(px(2f), 0, px(10f), 0) })
            head.addView(ui.dropdown(labels[cat], labels) { pickCat(it) }, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(head, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8f) })
            if (cat == curIdx && rates == null) {
                ui.hint(box, L.t("Wechselkurse werden geladen …"))
                Fx.load(ctx) { ok ->
                    // inzwischen andere Größe gewählt oder neu gezeichnet: dieser Aufruf ist überholt
                    if (my != render || !root.isAttachedToWindow || tab != 2 || convKb) return@load
                    // bei Fehler bleibt die Größen-Auswahl stehen (vorher war der ganze Umrechner weg)
                    if (ok) show() else ui.hint(box, L.t("Wechselkurse nicht ladbar (kein Internet?)"))
                }
                return@show
            }
            fun parse(t: String) = t.replace(',', '.').replace("−", "-").replace(Regex("[\\s\\u00A0\\u202F]"), "").toDoubleOrNull()
            fun card() = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(px(12f), px(6f), px(8f), px(6f))
                background = GradientDrawable().apply { setColor(Ui.RAISED); cornerRadius = 12 * d; setStroke(px(1f), Ui.LINE) }
            }
            // „von“: Wert tippen, Einheit wählen
            val fromCard = card()
            val value = EditText(ctx).apply {
                setText(valueText); textSize = 24f; setTextColor(Ui.TEXT); typeface = Fonts.sans
                background = null; setPadding(0, px(4f), 0, px(4f)); isSingleLine = true
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
                ui.bindIme(this)
            }
            fromCard.addView(value, LinearLayout.LayoutParams(0, -2, 1f))
            fromCard.addView(ui.dropdown(names[from], names) { from = it; convFrom = it; valueText = value.text.toString(); show() })
            box.addView(fromCard, LinearLayout.LayoutParams(-1, -2))
            // ⇅ tauschen
            box.addView(TextView(ctx).apply {
                text = "⇅"; textSize = 18f; gravity = Gravity.CENTER; setTextColor(Ui.TEXT)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.TILE); setStroke(px(1f), Ui.LINE) }
                foreground = ctx.getDrawable(R.drawable.bar_button)
                contentDescription = L.t("Einheiten tauschen")
                setOnClickListener { val t = from; from = to; to = t; convFrom = from; convTo = to; valueText = value.text.toString(); show() }
            }, LinearLayout.LayoutParams(px(36f), px(36f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(4f); bottomMargin = px(4f) })
            // „nach“: Ergebnis, Einheit wählen
            val toCard = card()
            val out = TextView(ctx).apply { textSize = 24f; setTextColor(Ui.TEXT); setPadding(0, px(4f), 0, px(4f)); setTextIsSelectable(true); maxLines = 1 }
            toCard.addView(out, LinearLayout.LayoutParams(0, -2, 1f))
            toCard.addView(ui.dropdown(names[to], names) { to = it; convTo = it; valueText = value.text.toString(); show() })
            box.addView(toCard, LinearLayout.LayoutParams(-1, -2))
            if (cat == curIdx) ui.hint(box, L.t("EZB-Kurs vom {0}", Fx.date(ctx) ?: "?"))
            // alle Einheiten nur auf Wunsch
            val allToggle = TextView(ctx).apply {
                textSize = 13f; setTextColor(Ui.TEXT2); setPadding(px(4f), px(10f), px(4f), px(4f))
                foreground = ctx.getDrawable(R.drawable.bar_button)
            }
            val all = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(4f), 0, px(4f), 0) }
            box.addView(allToggle); box.addView(all)
            var res: Double? = null
            fun fill() {
                valueText = value.text.toString()
                val v = parse(valueText)
                res = v?.let { convert(it, from, to) }
                out.text = res?.let { CasioFmt.show(it) } ?: "—"
                allToggle.text = L.t(if (convAllOpen) "▾ Alle Einheiten" else "▸ Alle Einheiten anzeigen")
                all.removeAllViews()
                if (!convAllOpen || v == null) return
                for ((i, u) in names.withIndex()) if (i != from) {
                    val r = convert(v, from, i) ?: continue
                    all.addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL; setPadding(px(6f), px(5f), px(6f), px(5f)); background = ctx.getDrawable(R.drawable.bar_button)
                        addView(TextView(ctx).apply { text = u; textSize = 13f; setTextColor(Ui.TEXT2) }, LinearLayout.LayoutParams(0, -2, 1f))
                        addView(TextView(ctx).apply { text = CasioFmt.show(r); textSize = 14f; setTextColor(if (i == to) Ui.TEXT else Ui.TEXT2) })
                        setOnClickListener { to = i; convTo = i; show() }
                    })
                }
            }
            allToggle.setOnClickListener { convAllOpen = !convAllOpen; fill() }
            value.addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) = fill()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
            })
            fill()
            val (acts, act) = actRow()
            act("Ans", false) {
                val a = last?.takeIf { it.isReal }?.re?.let { CasioFmt.plain12(it) } ?: return@act   // ∞/NaN: nichts übernehmen
                value.setText(a)
            }
            act("Kopieren", false) { res?.let { clip("${CasioFmt.show(it)} ${names[to]}") } }
            act("In Rechnung", false) { res?.let { CasioFmt.plain12(it) }?.let { takeOver(it) } }
            act("Auf Seite", true) {
                val r = res ?: return@act
                val v = parse(value.text.toString()) ?: return@act
                onInsert("${CasioFmt.show(v)} ${names[from]} = ${CasioFmt.show(r)} ${names[to]}")
            }
            box.addView(acts)
        }
        show()
    }

    /** Umrechnen mit Tastatur: frei tippen, Ergebnis beim Tippen, Vorschläge für Einheiten, letzte Umrechnungen. */
    private fun convKeyboard() {
        val input = EditText(ctx).apply {
            hint = L.t("z. B.  12 $ in €   ·   5 km in mi   ·   100 °F in °C")
            setTextColor(Ui.TEXT); setHintTextColor(Ui.TEXT2); textSize = 20f; typeface = Fonts.sans
            ui.styleInput(this)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = imeOptions or EditorInfo.IME_ACTION_DONE
            isSingleLine = true
        }
        val sugg = FlowLayout(ctx, px(4f)).apply { setPadding(0, px(4f), 0, 0) }
        val result = TextView(ctx).apply { textSize = 24f; setTextColor(Ui.TEXT); gravity = Gravity.END; setPadding(px(6f), px(10f), px(6f), 0); setTextIsSelectable(true) }
        val sub = TextView(ctx).apply { textSize = 12f; setTextColor(Ui.TEXT2); gravity = Gravity.END; setPadding(px(6f), 0, px(6f), px(4f)) }
        val hist = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(8f), 0, 0) }
        root.addView(input); root.addView(sugg); root.addView(result); root.addView(sub)
        var done: QuickConvert.Answer.Done? = null
        var loading = false
        fun renderHist() {
            hist.removeAllViews()
            for ((e, r) in convHistory.asReversed().take(6)) hist.addView(TextView(ctx).apply {
                text = "$e  →  $r"; textSize = 13f; setTextColor(Ui.TEXT2); maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(px(6f), px(6f), px(6f), px(6f)); background = ctx.getDrawable(R.drawable.bar_button)
                setOnClickListener { input.setText(e); input.setSelection(e.length) }
            })
        }
        lateinit var refresh: () -> Unit
        refresh = refresh@{
            val t = input.text.toString()
            done = null; result.text = ""; sub.text = ""
            if (t.isBlank()) return@refresh
            when (val a = QuickConvert.answer(t, Fx.rates(ctx))) {
                is QuickConvert.Answer.Done -> {
                    done = a
                    val r = a.text.substringAfter(" = ")
                    result.text = "= $r"
                    if (QuickConvert.currency(r.substringAfterLast(' ')) != null) {
                        sub.text = L.t("EZB-Kurs vom {0}", Fx.date(ctx) ?: "?")
                        if (Fx.stale(ctx) && !loading) { loading = true; Fx.load(ctx) { ok -> loading = false; if (ok && input.isAttachedToWindow) refresh() } }
                    }
                }
                QuickConvert.Answer.NeedRates -> {
                    sub.text = L.t("Wechselkurse werden geladen …")
                    if (!loading) { loading = true; Fx.load(ctx) { ok -> loading = false
                        if (!input.isAttachedToWindow) return@load
                        if (ok) refresh() else sub.text = L.t("Wechselkurse nicht ladbar (kein Internet?)")
                    } }
                }
                is QuickConvert.Answer.Fail -> sub.text = a.msg
                null -> sub.text = L.t("Form: Zahl Einheit in Einheit")
            }
        }
        fun wordAtCursor(): Pair<Int, String> {
            val t = input.text; var a = input.selectionStart.coerceIn(0, t.length); val end = a
            while (a > 0 && !t[a - 1].isWhitespace() && !t[a - 1].isDigit()) a--
            return a to t.substring(a, end)
        }
        fun refreshSugg() {
            sugg.removeAllViews()
            val (_, w) = wordAtCursor()
            for (s in QuickConvert.suggest(w)) if (s != w) sugg.addView(TextView(ctx).apply {
                text = s; textSize = 13f; setTextColor(Ui.TEXT); maxLines = 1
                setPadding(px(10f), px(6f), px(10f), px(6f))
                background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 14 * d; setStroke(px(1f), Ui.LINE) }
                foreground = ctx.getDrawable(R.drawable.bar_button)
                setOnClickListener {
                    val (st, w2) = wordAtCursor()
                    input.text.replace(st, st + w2.length, s)
                    input.setSelection(st + s.length)
                }
            }, android.view.ViewGroup.MarginLayoutParams(-2, -2).apply { rightMargin = px(6f) })
        }
        fun remember() {
            val a = done ?: return
            val p = input.text.toString().trim() to a.text.substringAfter(" = ")
            if (convHistory.lastOrNull() == p) return
            convHistory.add(p); while (convHistory.size > 30) convHistory.removeAt(0)
            val arr = org.json.JSONArray(); for ((e, r) in convHistory) arr.put(org.json.JSONArray().put(e).put(r))
            ctx.getSharedPreferences("calc", Context.MODE_PRIVATE).edit().putString("convHist", arr.toString()).apply()
            renderHist()
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { refresh(); refreshSugg() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        input.setOnEditorActionListener { _, a, ev -> if (a == EditorInfo.IME_ACTION_DONE || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { remember(); true } else false }
        val (acts, act) = actRow()
        act("Kopieren", false) { done?.let { remember(); clip(it.text.substringAfter(" = ")) } }
        act("Auf Seite", true) { done?.let { remember(); onInsert(it.text) } }
        root.addView(acts)
        root.addView(hist)
        if (!convHistoryLoaded) {
            convHistoryLoaded = true
            runCatching {
                val a = org.json.JSONArray(ctx.getSharedPreferences("calc", Context.MODE_PRIVATE).getString("convHist", "[]"))
                for (i in 0 until a.length()) a.getJSONArray(i).let { convHistory.add(it.getString(0) to it.getString(1)) }
            }
        }
        renderHist()
        // Tastatur-Modus heißt: Bildschirmtastatur gleich da
        input.requestFocus()
        input.post {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            (ctx as? EditorActivity)?.imeWanted(true)
            imm.showSoftInput(input, 0)
        }
    }

    private fun showFormats() {
        if (!done) return
        val v = last ?: return
        val rows = ArrayList<Pair<String, String>>()
        if (v.isReal) {
            rows.add(L.t("Anzeige ({0})", CasioFmt.label) to CasioFmt.show(v.re))
            rows.add(L.t("Technisch (Präfix)") to EtCalc.eng(v.re))
            EtCalc.fraction(v.re)?.let { rows.add(L.t("Bruch") to it) }
            rows.add(L.t("Wissenschaftlich") to EtCalc.sci(v.re))
            if (abs(v.re) < 1e6) rows.add(L.t("Grad-Minuten-Sekunden") to EtCalc.dms(v.re))
        } else {
            rows.add(L.t("Kartesisch") to "${EtCalc.fmt(v.re)} ${if (v.im < 0) "−" else "+"} j·${EtCalc.fmt(abs(v.im))}")
            rows.add("Polar" to "${EtCalc.eng(v.abs)} ∠ ${EtCalc.fmt(v.arg * 180 / PI)}°")
            rows.add(L.t("Polar (Bogenmaß)") to "${EtCalc.eng(v.abs)} ∠ ${EtCalc.fmt(v.arg)} rad")
        }
        ui.dialog(L.t("Ergebnis-Format"), sub = L.t("Antippen kopiert")) { c, close ->
            for ((k, t) in rows) ui.listRow(c, R.drawable.ic_copy, t, k) { clip(t); close() }
        }
    }

    private fun clip(t: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Ergebnis", t))
        android.widget.Toast.makeText(ctx, L.t("Kopiert: {0}", t), android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun copy() { if (!done) return; val v = last ?: return; clip(if (v.isReal) resultText(v) else EtCalc.show(v).lineSequence().first()) }

    private fun toPage() {
        // ließ sich die Eingabe nicht rechnen: nichts einsetzen (sonst käme das vorige Ergebnis auf die Seite)
        if (!done && expr.isNotBlank()) { evaluate(); refresh(); if (!done) return }
        val v = last ?: return
        val lhs = lastExpr.replace("||", "‖").replace("*", "·").replace("ans", "Ans").replace(Regex("\\bpi\\b"), "π")
        val res = EtCalc.formula(v)
        val rhs = lhs.substringAfter('=', "").trim()
        onInsert(if (lhs.contains('=') && rhs == res) lhs.trim() else "$lhs = $res")
    }

    // =====================================================================================
    // Tastatur-Modus: ganze Formel tippen, wie in einem Online-Rechner
    // =====================================================================================
    private var kbInsert: ((String) -> Unit)? = null

    private fun keyboardMode() {
        val input = EditText(ctx).apply {
            hint = L.t("z. B.  R1 = 4,7k   ·   1/(2π·50·10µ)")
            setTextColor(Ui.TEXT); setHintTextColor(Ui.TEXT2); textSize = 20f; typeface = Fonts.sans
            ui.styleInput(this)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = imeOptions or EditorInfo.IME_ACTION_DONE
            isSingleLine = false; maxLines = 4; setHorizontallyScrolling(false)
        }
        val mathK = MathView(ctx).apply { textColor = Ui.TEXT; sizeSp = 20f }
        val result = TextView(ctx).apply { textSize = 22f; setTextColor(Ui.TEXT2); gravity = Gravity.END; setPadding(px(6f), px(8f), px(6f), px(4f)); setTextIsSelectable(true) }
        val err = TextView(ctx).apply { textSize = 13f; setTextColor(Ui.NEGATIVE); setPadding(px(6f), 0, 0, 0) }
        val hist = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val sugg = FlowLayout(ctx, px(4f)).apply { setPadding(0, px(4f), 0, 0) }
        root.addView(modeToggle(), LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; bottomMargin = px(6f) })
        root.addView(mathK, LinearLayout.LayoutParams(-1, -2))
        root.addView(input)
        root.addView(sugg)
        root.addView(result, LinearLayout.LayoutParams(-1, -2))
        root.addView(err)
        kbInsert = { s ->
            val a = input.selectionStart.coerceAtLeast(0); val b = input.selectionEnd.coerceAtLeast(0)
            input.text.replace(minOf(a, b), maxOf(a, b), s)
        }
        fun renderHistory() {
            hist.removeAllViews()
            for ((e, r) in history.asReversed().take(4)) hist.addView(TextView(ctx).apply {
                text = "$e  →  ${r.replace('\n', ' ')}"; textSize = 13f; setTextColor(Ui.TEXT2); maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(px(6f), px(6f), px(6f), px(6f)); background = ctx.getDrawable(R.drawable.bar_button)
                setOnClickListener { input.setText(e); input.setSelection(e.length) }
            })
        }
        lateinit var runRef: () -> Boolean
        /** Letzte Umrechnung („12 $ = 11,05 €“) – „Auf Seite“ setzt dann sie ein. */
        var convText: String? = null
        fun run(): Boolean {
            convText = null
            val e = input.text.toString().ifBlank { return false }
            // „12 $ in €“, „5 km in mi“, „20 % von 80“ … (wie Raycast) – sonst normal rechnen
            when (val q = QuickConvert.answer(e, Fx.rates(ctx))) {
                is QuickConvert.Answer.Done -> {
                    val cur = QuickConvert.currency(e.substringAfterLast(' ')) != null && Fx.date(ctx) != null
                    val shown = q.text.substringAfter(" = ") + if (cur) L.t("  (EZB-Kurs vom {0})", Fx.date(ctx)) else ""
                    saveState()
                    result.setTextColor(Ui.TEXT); result.text = shown; err.text = ""; renderHistory()
                    // Kurse älter als ein halber Tag: still im Hintergrund auffrischen
                    if (cur && Fx.stale(ctx)) Fx.load(ctx) { }
                    convText = q.text
                    return true
                }
                is QuickConvert.Answer.NeedRates -> {
                    err.text = L.t("Wechselkurse werden geladen …")
                    Fx.load(ctx) { ok -> if (ok) { err.text = ""; runRef() } else err.text = L.t("Wechselkurse nicht ladbar (kein Internet?)") }
                    return false
                }
                is QuickConvert.Answer.Fail -> { err.text = q.msg; return false }
                null -> Unit
            }
            try {
                val (name, v) = calc.eval(e)
                last = v; lastExpr = e; done = true
                val shown = EtCalc.show(v)
                addHistory(e to shown); saveState()
                result.setTextColor(Ui.TEXT)
                result.text = (if (name != null) "$name = " else "") + shown
                err.text = ""; renderHistory()
                return true
            } catch (x: Exception) { err.text = x.message ?: L.t("Fehler") } catch (x: StackOverflowError) { err.text = L.t("Ausdruck zu verschachtelt") }
            return false
        }
        runRef = ::run
        input.setOnEditorActionListener { _, a, ev -> if (a == EditorInfo.IME_ACTION_DONE || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { run(); true } else false }
        fun wordAtCursor(): Pair<Int, String> {
            val t = input.text; var a = input.selectionStart.coerceIn(0, t.length); val end = a
            while (a > 0 && (t[a - 1].isLetterOrDigit() || t[a - 1] == '_')) a--
            return a to t.substring(a, end)
        }
        fun refreshSuggestions() {
            sugg.removeAllViews()
            val (_, w) = wordAtCursor()
            if (w.isEmpty() || w.all { it.isDigit() }) return
            val low = w.lowercase()
            data class S(val ins: String, val label: String, val fn: Boolean)
            val out = ArrayList<S>()
            for (k in calc.vars.keys) if (k.lowercase().startsWith(low) && k != w) out.add(S(k, L.t("{0} (eigene)", k), false))
            for (c in CONSTANTS) {
                val aliases = EtCalc.ALIASES.filterValues { it == c.name }.keys
                if (c.name.lowercase().startsWith(low) || aliases.any { it.lowercase().startsWith(low) } || (low.length >= 3 && (c.label.lowercase().contains(low) || L.t(c.label).lowercase().contains(low))))
                    out.add(S(c.name, "${c.name} · ${L.t(c.label)}", false))
            }
            for ((f, dsc) in EtCalc.FUNCTIONS) if (f.startsWith(low) || (low.length >= 3 && (dsc.lowercase().contains(low) || L.t(dsc).lowercase().contains(low)))) out.add(S("$f()", "$f( ) · ${L.t(dsc)}", true))
            for (x in out.distinctBy { it.ins }.take(8)) sugg.addView(TextView(ctx).apply {
                text = x.label; textSize = 13f; setTextColor(Ui.TEXT); maxLines = 1
                setPadding(px(10f), px(6f), px(10f), px(6f))
                background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 14 * d; setStroke(px(1f), Ui.LINE) }
                foreground = ctx.getDrawable(R.drawable.bar_button)
                setOnClickListener {
                    val (st, w2) = wordAtCursor()
                    input.text.replace(st, st + w2.length, x.ins)
                    input.setSelection(st + x.ins.length - if (x.fn) 1 else 0)
                }
            }, android.view.ViewGroup.MarginLayoutParams(-2, -2).apply { rightMargin = px(6f) })
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                val t = s?.toString().orEmpty()
                mathK.expression = t
                refreshSuggestions()
                if (t.isBlank()) { result.text = ""; return }
                result.setTextColor(Ui.TEXT2)
                // Umrechnung („12 $ in €“) schon beim Tippen zeigen, wie Raycast
                val conv = (QuickConvert.answer(t, Fx.rates(ctx)) as? QuickConvert.Answer.Done)?.text?.substringAfter(" = ")
                if (conv != null) { result.text = "= $conv"; err.text = ""; return }
                result.text = calc.peek(t)?.let { "= " + EtCalc.show(it).replace("\n", "  ") } ?: ""
                err.text = ""
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        input.setOnClickListener { refreshSuggestions() }
        result.setOnClickListener { showFormats() }
        // Konstanten, Umrechnen, Rechnen
        val acts = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun act(label: String, primary: Boolean, f: () -> Unit) = acts.addView(TextView(ctx).apply {
            text = L.t(label); textSize = 13f; gravity = Gravity.CENTER
            setTextColor(if (primary) Ui.PRIMARY_TEXT else Ui.TEXT)
            background = GradientDrawable().apply { setColor(if (primary) Ui.TEXT else Ui.TILE); cornerRadius = 10 * d; if (!primary) setStroke(px(1f), Ui.LINE) }
            foreground = ctx.getDrawable(R.drawable.bar_button)
            setPadding(px(8f), px(6f), px(8f), px(6f))
            setOnClickListener { f() }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(px(3f), px(8f), px(3f), 0) })
        act("Kopieren", false) { copy() }
        // ließ sich die Eingabe nicht rechnen: nichts einsetzen
        act("Auf Seite", true) {
            if (input.text.isNotBlank() && !run()) return@act
            convText?.let { onInsert(it); return@act }
            toPage()
        }
        root.addView(acts)
        root.addView(hist)
        renderHistory()
        // Tastatur-Modus heißt: Bildschirmtastatur gleich da
        input.requestFocus()
        input.post {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            // im Editor ist die Tastatur sonst gesperrt (Stift); hier ist sie ausdrücklich gewollt
            (ctx as? EditorActivity)?.imeWanted(true)
            imm.showSoftInput(input, 0)
        }
    }
}

/**
 * Tastenfläche, deren Höhe der Breite folgt (Seitenverhältnis [ratio], zwischen 34 und 58 dp):
 * im schmalen Fenster kleiner, im breiten größer – nichts wird abgeschnitten oder riesig.
 */
class KeyFace(ctx: Context, private val ratio: Float, private val scale: () -> Float = { 1f }) : TextView(ctx) {
    private val dd = ctx.resources.displayMetrics.density
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val w = measuredWidth
        val h = (w * ratio * scale()).toInt().coerceIn((22 * dd).toInt(), (50 * dd).toInt())
        setMeasuredDimension(w, h)
    }
}

/** Rechner-Modus: Tastatur statt Tasten (bleibt, solange die App läuft). */
private var calcKb = false

private val calcHistory = ArrayList<Pair<String, String>>()
/** Angefangene Eingabe des Tasten-Rechners: überlebt das Schließen (nicht das fertige Ergebnis – das steht im Verlauf). */
private var calcExpr = ""
private var calcCur = 0
private var calcDone = false
private var calcHistoryLoaded = false
/** Suchtext im Konstanten-Reiter (bleibt beim Reiterwechsel). */
private var konstQuery = ""
/** Umrechner: Tastatur statt Tasten, gewählte Einheiten, „alle Einheiten“ offen, letzte Umrechnungen (bleiben, solange die App läuft). */
private var convKb = false
private var convFrom = 0
private var convTo = 1
private var convAllOpen = false
private val convHistory = ArrayList<Pair<String, String>>()
private var convHistoryLoaded = false
/** Zuletzt gewählte Größe im Umrechner. */
private var lastConv = 0
/** Zuletzt gewählter Reiter im Rechner (0 Rechnen, 1 Konstanten, 2 Umrechnen). */
private var lastCalcTab = 0

private fun android.view.View.forEachDeep(f: (android.view.View) -> Unit) {
    f(this)
    if (this is android.view.ViewGroup) for (i in 0 until childCount) getChildAt(i).forEachDeep(f)
}

