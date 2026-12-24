package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import kotlin.math.max

/**
 * „Math“-Anzeige wie am Taschenrechner (CalcES, Casio): die getippte Rechnung als Formel –
 * Brüche übereinander, Wurzelstrich, Hochzahlen, ·, ‖, griechische Konstanten.
 * Wandelt die Rechner-Syntax in die Formel-Syntax der App um und setzt sie mit [TextLayout].
 * Halbe Eingaben (offene Klammer, Bruch ohne Nenner) werden so gut wie möglich gezeigt, nie ein Fehler.
 */
object MathPretty {
    private val names = mapOf(
        "pi" to "\\pi", "π" to "\\pi", "eps0" to "ε_0", "ε0" to "ε_0", "mu0" to "µ_0", "µ0" to "µ_0", "μ0" to "µ_0",
        "c0" to "c_0", "hbar" to "ħ", "kB" to "k_B", "NA" to "N_A", "me" to "m_e", "mp" to "m_p", "Z0" to "Z_0",
        "g0" to "g_0", "Phi0" to "Φ_0", "RK" to "R_K", "KJ" to "K_J", "VT" to "U_T", "muB" to "µ_B",
        "sigmaSB" to "σ", "rhoCu" to "ρ_{Cu}", "rhoAl" to "ρ_{Al}", "rhoAg" to "ρ_{Ag}", "rhoAu" to "ρ_{Au}",
        "alphaCu" to "α_{Cu}", "alphaAl" to "α_{Al}", "ans" to "Ans",
    )

    /** Rechner-Ausdruck → Formel-Syntax; bei Problemen der Ausdruck mit ein paar Ersetzungen. */
    fun toFormula(input: String): String = runCatching {
        val t = EtCalc.normalize(input).replace("×", "*").replace("÷", "/").replace("−", "-").replace("||", "‖")
        val p = P(t)
        val out = StringBuilder()
        while (!p.end()) { out.append(p.sum()); if (!p.end()) { out.append(p.s[p.i]); p.i++ } }
        out.toString()
    }.getOrDefault(input)

    private class P(val s: String) {
        var i = 0
        fun end() = i >= s.length
        fun ws() { while (!end() && s[i] == ' ') i++ }
        fun peek(): Char { ws(); return if (end()) '\u0000' else s[i] }

        fun sum(): String {
            val sb = StringBuilder(par())
            while (true) {
                when (peek()) {
                    '+' -> { i++; sb.append(" + ").append(par()) }
                    '-' -> { i++; sb.append(" − ").append(par()) }
                    '=' -> { i++; sb.append(" = ").append(par()) }
                    else -> return sb.toString()
                }
            }
        }

        /** ‖ bindet wie im Rechner: stärker als +, schwächer als mal und geteilt (100‖100/2 = 100‖50). */
        fun par(): String {
            var s = term()
            while (peek() == '‖') { i++; s += " \\parallel ${term()}" }
            return s
        }

        fun term(): String {
            var cur = unary()
            while (true) {
                when (val c = peek()) {
                    '*' -> { i++; cur = "$cur \\cdot ${unary()}" }
                    '/' -> {
                        i++
                        // Bruch: der rechte Faktor samt impliziter Multiplikation wird Nenner (1/2π: π unten, wie Casio)
                        var den = if (end()) "" else unary()
                        while (!end() && peek().let { it == '(' || it.isLetter() || it == '√' || it == '∛' || it == 'π' || it == '|' }) den += unary()
                        cur = "\\frac{${strip(cur)}}{${strip(den)}}"
                    }
                    // „|“ = Cursor der Anzeige: gehört zum Ausdruck, sonst bräche er Klammern auf („(8|)“)
                    else -> if (c == '(' || c.isLetter() || c == '√' || c == '∛' || c == 'π' || c == '|') cur += unary() else return cur
                }
            }
        }

        fun unary(): String { if (peek() == '-') { i++; return "−" + unary() }; if (peek() == '+') { i++; return unary() }; return power() }

        fun power(): String {
            var b = postfix()
            if (peek() == '^') {
                i++
                val e = if (end()) "" else unary()
                b = "$b^{${strip(e)}}"
            }
            return b
        }

        fun postfix(): String {
            var v = atom()
            while (true) {
                when (peek()) {
                    '!' -> { i++; v += "!" }
                    // n-te Wurzel: (3)ˣ√(8) → ³√8; leere Kästchen als □ (wie die Vorlage bei CalcES)
                    'ˣ' -> {
                        if (i + 1 >= s.length || s[i + 1] != '√') return v
                        i += 2
                        val arg = if (end()) "" else atom()
                        v = "\\sqrt[${box(strip(v))}]{${box(strip(arg))}}"
                    }
                    '∠' -> { i++; v += " \\angle " + (if (end()) "" else unary()) + "°" }
                    else -> return v
                }
            }
        }

        fun atom(): String {
            ws()
            if (end()) return ""
            val c = s[i]
            if (c == ')') return ""   // leere Klammer (Vorlage): die Klammer gehört dem Aufrufer
            if (c == '(') {
                i++
                val inner = sum()
                val closed = peek() == ')'
                if (closed) i++
                return "($inner" + (if (closed) ")" else "")
            }
            if (c == '√' || c == '∛') {
                i++
                val arg = if (peek() == '(') { i++; val x = sum(); if (peek() == ')') i++; x } else atom()
                return if (c == '√') "\\sqrt{$arg}" else "\\sqrt[3]{$arg}"
            }
            if (c.isDigit() || c == ',' || c == '.') {
                val st = i
                while (!end() && (s[i].isDigit() || s[i] == ',' || s[i] == '.')) i++
                if (!end() && (s[i] == 'e' || s[i] == 'E') && i + 1 < s.length && (s[i + 1].isDigit() || s[i + 1] == '-')) {
                    val mant = s.substring(st, i); i++
                    val es = i; if (!end() && s[i] == '-') i++
                    while (!end() && s[i].isDigit()) i++
                    return "$mant \\cdot 10^{${s.substring(es, i)}}"
                }
                return s.substring(st, i).replace('.', ',')
            }
            if (c.isLetter() || c == '_') {
                val st = i
                while (!end() && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                val name = s.substring(st, i)
                if (peek() == '(') {
                    i++
                    val arg = sum()
                    val closed = peek() == ')'
                    if (closed) i++
                    return when (name) {
                        "sqrt" -> "\\sqrt{$arg}"
                        "abs" -> "|$arg|"
                        "exp" -> "e^{$arg}"
                        "inv" -> "\\frac{1}{$arg}"
                        "log2" -> "log_2($arg" + (if (closed) ")" else "")
                        else -> "$name($arg" + (if (closed) ")" else "")
                    }
                }
                return names[name] ?: name
            }
            i++
            return c.toString()
        }

        private fun box(x: String) = if (x.isBlank() || x == "()" || x == "(") "□" else x
        private fun strip(x: String) = if (x.startsWith("(") && x.endsWith(")") && balanced(x.substring(1, x.length - 1))) x.substring(1, x.length - 1) else x
        private fun balanced(x: String): Boolean { var d = 0; for (ch in x) { if (ch == '(') d++; if (ch == ')') { d--; if (d < 0) return false } }; return d == 0 }
    }
}

/** Zeigt [formula] (Rechner-Syntax) schön gesetzt an. */
class MathView(ctx: Context) : View(ctx) {
    private companion object { const val MARK = '\u2038' }
    private val d = ctx.resources.displayMetrics.density
    private val paint = TextLayout.paint()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private var laid: TextLayout.Laid? = null
    var textColor = Ui.TEXT
    var sizeSp = 22f

    /** Wert für „Ans“: dann steht statt „Ans“ die Zahl im Kästchen (wie bei CalcES). Vor [expression] setzen. */
    var ansText: String? = null
    private fun formula(s: String) = MathPretty.toFormula(s).let { f -> ansText?.let { f.replace("Ans", "\\boxed{$it}") } ?: f }

    var expression: String = ""
        set(v) {
            field = v
            laid = if (v.isBlank()) null else runCatching {
                TextLayout.layout(TextBox(0f, 0f, sizeSp * d, textColor, formula(v), TextKind.FORMULA))
            }.getOrNull()
            requestLayout(); invalidate()
        }

    /**
     * Cursor-Stelle in [expr] für einen Tipp bei ([tx], [ty]) in View-Koordinaten: für jede mögliche Stelle wird ein
     * Merkzeichen eingesetzt und gesetzt; die Stelle, deren Merkzeichen dem Tipp am nächsten liegt, gewinnt – so trifft
     * man auch Zähler, Nenner, Hochzahl und Wurzel-Index.
     */
    fun caretAt(expr: String, tx: Float, ty: Float): Int {
        val l = laid ?: return expr.length
        val s = scaleOf(l)
        val fx = (tx - 6 * d) / s; val fy = (ty - 4 * d) / s
        var best = expr.length; var bd = Float.MAX_VALUE
        for (k in 0..expr.length) {
            // mitten in einem Namen (sin, ans …) gibt es keine sinnvolle Cursor-Stelle
            if (k in 1 until expr.length && expr[k - 1].isLetter() && expr[k].isLetter()) continue
            val probe = runCatching {
                TextLayout.layout(TextBox(0f, 0f, sizeSp * d, textColor, formula(expr.substring(0, k) + MARK + expr.substring(k)), TextKind.FORMULA))
            }.getOrNull() ?: continue
            val r = probe.runs.firstOrNull { MARK in it.text } ?: continue
            val mx = r.x + TextLayout.measure(r.text.substringBefore(MARK), r.size, r.mono)
            val my = r.y - r.size * 0.35f
            // waagerecht zählt stärker: in einer Zeile entscheidet die Lage, senkrecht nur Zähler/Nenner/Hochzahl
            val dd = (mx - fx) * (mx - fx) + 2.5f * (my - fy) * (my - fy)
            if (dd < bd) { bd = dd; best = k }
        }
        return best
    }

    /** Breite der gezeichneten Formel in px (nach dem Verkleinern), für das Antippen an eine Stelle. */
    fun formulaWidth(): Float {
        val l = laid ?: return 0f
        return l.width * scaleOf(l)
    }

    /** Verkleinerung, damit die Formel in die Breite und – bei fester Höhe – in die Höhe passt. */
    private fun scaleOf(l: TextLayout.Laid): Float {
        val sw = if (l.width > 0 && l.width > width - 12 * d) (width - 12 * d) / l.width else 1f
        val sh = if (l.height > 0 && height > 0 && l.height + 8 * d > height) (height - 8 * d) / l.height else 1f
        return minOf(sw, sh)
    }

    override fun onMeasure(w: Int, h: Int) {
        val l = laid
        val hh = if (l == null) 0 else (l.height + 8 * d).toInt()
        setMeasuredDimension(MeasureSpec.getSize(w), if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else max(hh, 0))
    }

    override fun onDraw(c: Canvas) {
        val l = laid ?: return
        // zu breit: verkleinern, damit die ganze Formel sichtbar bleibt
        val s = scaleOf(l)
        c.save()
        c.translate(6 * d, 4 * d)
        c.scale(s, s)
        for (r in l.runs) {
            paint.color = if (r.color != 0) r.color else textColor
            paint.typeface = if (r.mono) Fonts.mono else Fonts.sans
            paint.textSize = r.size
            paint.textSkewX = if (r.italic) -TextLayout.SLANT else 0f
            c.drawText(r.text, r.x, r.y, paint)
        }
        line.color = textColor
        for (r in l.rules) c.drawRect(r.x0, r.y - r.t / 2, r.x1, r.y + r.t / 2, line)
        c.restore()
    }
}
