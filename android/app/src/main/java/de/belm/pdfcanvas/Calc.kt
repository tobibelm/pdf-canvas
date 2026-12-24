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
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/** Komplexe Zahl – reicht für alles, was in ET1/ET2 vorkommt. */
data class Cx(val re: Double, val im: Double = 0.0) {
    operator fun plus(o: Cx) = Cx(re + o.re, im + o.im)
    operator fun minus(o: Cx) = Cx(re - o.re, im - o.im)
    operator fun times(o: Cx) = Cx(re * o.re - im * o.im, re * o.im + im * o.re)
    operator fun div(o: Cx): Cx {
        // reell: ohne das Quadrat, das bei 100! überliefe; + 0.0 wie unten (√(1/(−4)) bliebe sonst −0,5j)
        if (o.im == 0.0 && o.re != 0.0) return Cx(re / o.re + 0.0, im / o.re + 0.0)
        val d = o.re * o.re + o.im * o.im
        if (d == 0.0) throw CalcError(L.t("Division durch 0"))
        return Cx((re * o.re + im * o.im) / d, (im * o.re - re * o.im) / d)
    }
    // + 0.0: keine „negative Null“ (sonst kippt arg(−4) auf −180° und √(−4) wird −2j)
    operator fun unaryMinus() = Cx(-re + 0.0, -im + 0.0)
    val abs get() = hypot(re, im)
    val arg get() = atan2(im, re)
    // relativ zur Größe: 500 fF = j·5e-13 ist nicht „reell“ (nur Rechenrauschen im Verhältnis zum Realteil zählt)
    val isReal get() = im == 0.0 || abs(im) < 1e-12 * maxOf(abs(re), abs(im))

    fun pow(o: Cx): Cx {
        if (o.isReal && isReal) {
            if (re >= 0 || o.re == floor(o.re)) {
                if (re == 0.0 && o.re < 0) throw CalcError(L.t("Division durch 0"))
                return Cx(re.pow(o.re))
            }
            realRoot(re, o.re)?.let { return Cx(it) }
        }
        if (abs == 0.0) return Cx(0.0)
        // ganze Hochzahl bei komplexer Basis: Potenzieren durch Quadrieren (exakt, kein exp/ln-Rauschen)
        if (!isReal && o.isReal && o.re == floor(o.re) && abs(o.re) <= 1024) {
            var r = Cx(1.0); var b = this; var e = abs(o.re).toInt()
            while (e > 0) { if ((e and 1) == 1) r *= b; b *= b; e = e shr 1 }
            return if (o.re < 0) Cx(1.0) / r else r
        }
        // z^w = exp(w * ln z)
        return expC(o * lnC(this))
    }

    companion object {
        val J = Cx(0.0, 1.0)

        /**
         * Reelle Wurzel einer negativen Basis wie am Casio: (−8)^(1/3) = −2, (−8)^(2/3) = 4. Nur bei Hochzahl p/q mit
         * ungeradem q (Nenner bis 99 gesucht); sonst null (bleibt komplex, z. B. (−4)^0,5).
         */
        fun realRoot(b: Double, e: Double): Double? {
            for (q in 1..99) {
                val p = e * q
                if (abs(p - Math.rint(p)) >= 1e-9 * maxOf(1.0, abs(p))) continue
                if (q % 2 == 0) return null
                val m = (-b).pow(e)
                return if (Math.rint(p).toLong() % 2 != 0L) -m else m
            }
            return null
        }

        fun polar(r: Double, phi: Double) = Cx(r * cos(phi), r * sin(phi))
        fun lnC(z: Cx) = Cx(ln(z.abs), z.arg)
        fun expC(z: Cx) = polar(exp(z.re), z.im)
    }
}

class CalcError(msg: String) : Exception(msg)

/**
 * Rechner mit ET-Syntax:
 *   4,7k + 2,2k        Präfixe p n u µ m k M G T, Einheiten (Ω V A F H Hz W s) werden ignoriert
 *   R1 = 4,7k          Variablen (bleiben für die Sitzung)
 *   R1 ‖ R2  oder  R1 || R2   Parallelschaltung
 *   1/(j*2*pi*50*100u)        komplexe Rechnung, j = imaginäre Einheit
 *   230∠30             Polarform (Winkel in Grad)
 *   abs() arg() re() im() conj() sqrt() ln() log() exp() sin() cos() tan() asin() acos() atan() db() deg() rad()
 */
class EtCalc {
    val vars = LinkedHashMap<String, Cx>()
    var ans: Cx? = null
    /** Winkel für sin/cos/tan und ihre Umkehrungen: Grad (wie am Taschenrechner „DEG“) oder Bogenmaß. */
    var angleDeg = true

    private val prefixes = mapOf('p' to 1e-12, 'n' to 1e-9, 'u' to 1e-6, 'µ' to 1e-6, 'μ' to 1e-6, 'm' to 1e-3,
        'k' to 1e3, 'K' to 1e3, 'M' to 1e6, 'G' to 1e9, 'T' to 1e12)
    private val units = setOf("Ω", "Ohm", "V", "A", "F", "H", "Hz", "W", "s", "VA", "var", "S")

    /** Ergebnis ausprobieren, ohne Variablen oder ans zu verändern (für die Live-Vorschau). */
    fun peek(input: String): Cx? {
        val savedVars = LinkedHashMap(vars); val savedAns = ans
        return try { eval(input).second } catch (_: Exception) { null } catch (_: StackOverflowError) { null }
            finally { vars.clear(); vars.putAll(savedVars); ans = savedAns }
    }

    fun eval(input: String): Pair<String?, Cx> {
        var src = normalize(input.trim()).replace("·", "*").replace("×", "*").replace("÷", "/").replace(":", "/").replace("−", "-").replace("‖", "||")
        var assign: String? = null
        Regex("^([\\p{L}_][\\p{L}0-9_]*)\\s*=(?!=)(.*)$").find(src)?.let { m ->
            assign = m.groupValues[1]; src = m.groupValues[2]
        }
        // i, j, e, π, ans haben feste Bedeutung – eine Zuweisung würde gespeichert, aber nie benutzt (stilles Falschergebnis)
        assign?.let { if (it in RESERVED) throw CalcError(L.t("„{0}“ ist reserviert – bitte einen anderen Namen wählen", it)) }
        if (src.isBlank()) throw CalcError(L.t("Leerer Ausdruck"))
        val p = P(src)
        val v = fin(clean(p.sum()))
        p.ws()
        if (!p.end()) throw CalcError(L.t("Unerwartet: „{0}“", src.substring(p.i)))
        assign?.let { vars[it] = v }
        ans = v
        return assign to v
    }

    private val RESERVED = setOf("i", "j", "e", "pi", "π", "ans")

    /** Ausdruck einmal vorbereiten (für viele Auswertungen, z. B. Graph): Schreibweisen vereinheitlichen. */
    fun prepare(input: String): String =
        normalize(input.trim()).replace("·", "*").replace("×", "*").replace("÷", "/").replace(":", "/").replace("−", "-").replace("‖", "||")

    /** Vorbereiteten Ausdruck auswerten – ohne Zuweisung, ohne ans zu ändern. */
    fun evalPrepared(src: String): Cx {
        if (src.isBlank()) throw CalcError(L.t("Leerer Ausdruck"))
        val p = P(src)
        val v = fin(clean(p.sum()))
        p.ws()
        if (!p.end()) throw CalcError(L.t("Unerwartet: „{0}“", src.substring(p.i)))
        return v
    }

    private fun toRad(x: Double) = if (angleDeg) x * PI / 180 else x

    /** Überlauf / nicht definiert (∞, NaN) ist ein Rechenfehler wie 1/0 – so landet es nicht in Ans oder in Variablen. */
    private fun fin(z: Cx): Cx {
        if (!z.re.isFinite() || !z.im.isFinite()) throw CalcError("Math ERROR")
        return z
    }

    /** Rundungsrauschen der Winkelfunktionen weg: sin(180°) = 0, nicht 1,2·10⁻¹⁶. */
    private fun snap(x: Double): Double {
        if (abs(x) < 1e-13) return 0.0
        val r = Math.rint(x * 1e12) / 1e12
        return if (abs(r - x) < 1e-14) r else x
    }

    /** Winzige Real-/Imaginärteile (Rechenrauschen) entfernen: √(−2) = j·1,414…, nicht 6·10⁻¹⁷ + j·1,414…. */
    private fun clean(z: Cx): Cx {
        val m = maxOf(abs(z.re), abs(z.im))
        if (m == 0.0 || !m.isFinite()) return z
        return Cx(if (abs(z.re) < 1e-13 * m) 0.0 else z.re, if (abs(z.im) < 1e-13 * m) 0.0 else z.im)
    }
    private fun fromRad(x: Double) = if (angleDeg) x * 180 / PI else x

    /** Ähnlichster bekannter Name (Variable, Konstante, Funktion) für „meintest du …?“. */
    fun suggest(name: String): String? {
        val all = vars.keys + CONSTANTS.map { it.name } + FUNCTIONS.map { it.first }
        val low = name.lowercase()
        return all.firstOrNull { it.lowercase().startsWith(low) || low.startsWith(it.lowercase()) && it.length >= 2 }
            ?: all.minByOrNull { lev(it.lowercase(), low) }?.takeIf { lev(it.lowercase(), low) <= 2 }
    }

    private fun lev(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length)
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        return d[a.length][b.length]
    }

    private inner class P(val s: String) {
        var i = 0
        fun end() = i >= s.length
        fun ws() { while (!end() && s[i].isWhitespace()) i++ }
        fun peek(): Char { ws(); return if (end()) '\u0000' else s[i] }
        fun eat(c: String): Boolean { ws(); if (s.startsWith(c, i)) { i += c.length; return true }; return false }

        fun sum(): Cx {
            var v = par()
            while (true) {
                v = when {
                    eat("+") -> v + par()
                    peek() == '-' -> { i++; v - par() }
                    else -> return v
                }
            }
        }

        fun par(): Cx {
            var v = term()
            while (eat("||")) { val w = term(); v = (v * w) / (v + w) }
            return v
        }

        fun term(): Cx {
            var v = implicit()
            while (true) {
                v = when {
                    eat("*") -> v * implicit()
                    peek() == '/' -> { i++; v / implicit() }
                    else -> return v
                }
            }
        }

        /**
         * Implizite Multiplikation (2π, 3(…), 2 R1, 2√3) – bindet wie am Casio stärker als × und ÷:
         * 1÷2π = 1÷(2π), 1/2(3) = 1/6.
         */
        fun implicit(): Cx {
            var v = unary()
            while (startsAtom()) v = v * power()
            return v
        }

        private fun startsAtom(): Boolean {
            val c = peek()
            return c == '(' || c.isLetter() || c == '√' || c == '∛' || c == 'π'
        }

        private var depth = 0
        /** Schutz vor StackOverflowError bei absurd langen Klammer-/Minusketten. */
        private inline fun <T> nested(f: () -> T): T {
            if (++depth > 400) throw CalcError(L.t("Ausdruck zu verschachtelt"))
            try { return f() } finally { depth-- }
        }

        fun unary(): Cx = nested {
            when {
                eat("-") -> -unary()
                eat("+") -> unary()
                else -> power()
            }
        }

        fun power(): Cx {
            var v = postfix()
            while (eat("^")) {
                // Tasten x², x³, x⁻¹ hängen „^(…)“ hintereinander an und rechnen wie am Casio von links nach rechts;
                // getippt bleibt 2^3^2 rechtsassoziativ (= 512)
                if (peek() == '(' && groupFollowedByCaret()) v = fin(v.pow(atom()))
                else return fin(v.pow(unary()))
            }
            return v
        }

        /** Steht hinter der Klammergruppe an der Stelle [i] gleich wieder ein „^“? */
        private fun groupFollowedByCaret(): Boolean {
            var d = 0; var k = i
            while (k < s.length) {
                if (s[k] == '(') d++ else if (s[k] == ')' && --d == 0) break
                k++
            }
            k++
            while (k < s.length && s[k].isWhitespace()) k++
            return k < s.length && s[k] == '^'
        }

        fun postfix(): Cx {
            var v = atom()
            // Fakultät: 5!
            while (eat("!")) v = fn("fact", v)
            // n-te Wurzel wie am Casio: (3)ˣ√(8) = 2 – der Index steht vorne
            while (eat("ˣ√")) v = nthRoot(v, atom())
            if (eat("∠")) {
                val deg = unary()
                val ph = deg.re * PI / 180   // Rundungsrauschen weg: 230∠90 = j·230 exakt
                v = Cx(v.re * snap(cos(ph)), v.re * snap(sin(ph)))
            }
            return v
        }

        fun atom(): Cx = nested { atom0() }

        private fun atom0(): Cx {
            ws()
            if (end()) throw CalcError(L.t("Ausdruck unvollständig"))
            val c = s[i]
            if (c == '(') { i++; val v = sum(); if (!eat(")")) throw CalcError(L.t("„)“ fehlt")); return v }
            if (c == '√') { i++; return fn("sqrt", atom()) }
            if (c == '∛') { i++; return fn("cbrt", atom()) }
            if (c.isDigit() || c == '.' || c == ',') return number()
            // π zählt einzeln, Ziffern direkt dahinter malnehmen (2π50 = 2·π·50); sonst wäre „π50“ ein Variablenname
            if (c == 'π') { i++; return if (!end() && s[i].isDigit()) Cx(PI) * number() else Cx(PI) }
            if (c.isLetter() || c == '_') {
                val st = i
                while (!end() && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                val name = s.substring(st, i)
                // Variable/Konstante vor „(“ ist Mal (R1(2+3) = 50), nur echte Funktionsnamen rufen eine Funktion auf
                if (peek() == '(' && (name in FN_NAMES || !(vars.containsKey(name) || name in setOf("j", "i", "pi", "π", "e", "ans") || constant(name) != null))) {
                    i++
                    val arg = sum()
                    if (!eat(")")) throw CalcError(L.t("„)“ fehlt"))
                    return fn(name, arg)
                }
                return when (name) {
                    "j", "i" -> Cx.J
                    "pi", "π" -> Cx(PI)
                    "e" -> Cx(Math.E)
                    "ans" -> ans ?: throw CalcError(L.t("Noch kein Ergebnis"))
                    else -> vars[name] ?: constant(name)?.let { Cx(it.value) }
                        ?: throw CalcError(L.t("Unbekannt: „{0}“", name) + (suggest(name)?.let { L.t(" – meintest du „{0}“?", it) } ?: ""))
                }
            }
            if (c == 'π') { i++; return Cx(PI) }
            throw CalcError(L.t("Unerwartet: „{0}“", c))
        }

        fun number(): Cx {
            val st = i
            while (!end() && (s[i].isDigit() || s[i] == '.' || s[i] == ',')) i++
            if (!end() && (s[i] == 'e' || s[i] == 'E') && i + 1 < s.length && (s[i + 1].isDigit() || s[i + 1] == '-' || s[i + 1] == '+')) {
                i++
                if (s[i] == '-' || s[i] == '+') i++
                while (!end() && s[i].isDigit()) i++
            }
            var v = s.substring(st, i).replace(',', '.').toDoubleOrNull() ?: throw CalcError(L.t("Zahl?"))
            // Präfix + Einheit direkt dahinter: 4,7kΩ  100nF  2mA  50Hz – auch mit einem Leerzeichen („5 V“, „4,7 k“)
            val sp0 = i
            if (!end() && s[i] == ' ') i++
            val ls = i
            while (!end() && (s[i].isLetter() || s[i] == 'Ω' || s[i] == 'µ' || s[i] == 'μ')) i++
            val word = s.substring(ls, i)
            // mit Leerzeichen nur, wenn es eindeutig eine Einheit/ein Präfix ist (nicht Variable, Konstante, j)
            val isUnit = word in units || word.isNotEmpty() && word[0] in prefixes && (word.length == 1 || word.substring(1) in units)
            if (ls != sp0 && !(isUnit && !vars.containsKey(word) && constant(word) == null && word != "j" && word != "i")) { i = sp0; return Cx(v) }
            if (word.isNotEmpty()) {
                when {
                    vars.containsKey(word) -> i = ls
                    word in units -> Unit
                    word[0] in prefixes && (word.length == 1 || word.substring(1) in units) -> v *= prefixes.getValue(word[0])
                    word == "j" || word == "i" -> return Cx(0.0, v)
                    else -> i = ls // war ein Bezeichner (z. B. 2pi, 3R1): implizite Multiplikation
                }
            }
            return Cx(v)
        }

        /** [n]-te Wurzel aus [x]; ungerade ganze [n] mit negativem [x] reell (∛(−8) = −2 wie am Casio). */
        fun nthRoot(n: Cx, x: Cx): Cx {
            if (!n.isReal) throw CalcError(L.t("Math ERROR: Wurzel-Index komplex"))
            if (n.re == 0.0) throw CalcError(L.t("Math ERROR: 0-te Wurzel"))
            val k = n.re
            val odd = k == Math.rint(k) && Math.rint(k).toLong() % 2 != 0L
            if (x.isReal && x.re < 0 && odd) return Cx(-Math.pow(-x.re, 1 / k))
            if (x.isReal && x.re >= 0) return Cx(Math.pow(x.re, 1 / k))
            return x.pow(Cx(1 / k))
        }

        fun fn(name: String, a: Cx): Cx {
            // diese rechnen nur mit dem Realteil: bei komplexem Argument still falsch (sin(j) = 0) – lieber melden
            // (winziger Imaginärteil aus Rundung, z. B. e^(jπ)+1, zählt als reell)
            if (name in REAL_ONLY && !a.isReal && abs(a.im) >= 1e-12 * maxOf(1.0, abs(a.re))) throw CalcError(L.t("Math ERROR: {0} nur für reelle Zahlen", name))
            return fin(fn0(name, a))
        }
        private val REAL_ONLY = setOf("sin", "cos", "tan", "asin", "acos", "atan", "sinh", "cosh", "tanh",
            "asinh", "acosh", "atanh", "cbrt", "floor", "ceil")

        private fun fn0(name: String, a: Cx): Cx = when (name) {
            "sqrt" -> if (a.im == 0.0 && a.re < 0) Cx(0.0, kotlin.math.sqrt(-a.re)) else a.pow(Cx(0.5))
            "abs", "betrag" -> Cx(a.abs)
            "arg", "phase" -> clean(a).let { Cx(snap(it.arg * 180 / PI)) }
            "re" -> Cx(clean(a).re)
            "im" -> Cx(clean(a).im)
            "conj" -> Cx(a.re, -a.im)
            "ln" -> { if (a.abs == 0.0) throw CalcError("Math ERROR: ln(0)"); Cx.lnC(a) }
            "log", "lg" -> when {
                a.abs == 0.0 -> throw CalcError("Math ERROR: log(0)")
                a.isReal && a.re > 0 -> Cx(log10(a.re))
                else -> Cx.lnC(a).let { Cx(it.re / ln(10.0), it.im / ln(10.0)) }
            }
            "exp" -> Cx.expC(a)
            "sin" -> Cx(snap(sin(toRad(a.re)))); "cos" -> Cx(snap(cos(toRad(a.re))))
            "tan" -> {
                // tan(90°), tan(270°) … gibt es nicht (Casio: Math ERROR)
                val q = if (angleDeg) a.re / 90 else a.re / (PI / 2)
                if (abs(q - Math.rint(q)) < 1e-12 && Math.rint(q).toLong() % 2 != 0L) throw CalcError(L.t("Math ERROR: tan nicht definiert"))
                Cx(snap(kotlin.math.tan(toRad(a.re))))
            }
            "asin" -> Cx(fromRad(kotlin.math.asin(a.re))); "acos" -> Cx(fromRad(kotlin.math.acos(a.re))); "atan" -> Cx(fromRad(kotlin.math.atan(a.re)))
            "sinh" -> Cx(kotlin.math.sinh(a.re)); "cosh" -> Cx(kotlin.math.cosh(a.re)); "tanh" -> Cx(kotlin.math.tanh(a.re))
            "asinh" -> Cx(kotlin.math.asinh(a.re)); "acosh" -> Cx(kotlin.math.acosh(a.re)); "atanh" -> Cx(kotlin.math.atanh(a.re))
            "cbrt" -> Cx(kotlin.math.cbrt(a.re))
            "log2" -> when {
                a.abs == 0.0 -> throw CalcError("Math ERROR: log₂(0)")
                a.isReal && a.re > 0 -> Cx(kotlin.math.log2(a.re))
                else -> Cx.lnC(a).let { Cx(it.re / ln(2.0), it.im / ln(2.0)) }
            }
            "round" -> Cx(rnd(a.re), rnd(a.im))
            "floor" -> Cx(floor(a.re)); "ceil" -> Cx(kotlin.math.ceil(a.re))
            "inv" -> Cx(1.0) / a
            "fact" -> {
                val n = a.re
                if (!a.isReal || n < 0 || n != floor(n)) throw CalcError(L.t("Fakultät nur für ganze Zahlen ≥ 0"))
                if (n > 170) throw CalcError(L.t("Fakultät zu groß"))
                var f = 1.0; for (k in 2..n.toInt()) f *= k; Cx(f)
            }
            // in Grad, egal was eingestellt ist: dieselbe Rundung und derselbe tan-Fehler wie sin/cos/tan
            "sind", "cosd", "tand" -> { val old = angleDeg; angleDeg = true; try { fn(name.dropLast(1), a) } finally { angleDeg = old } }
            "db" -> Cx(20 * log10(a.abs))
            "dbp" -> Cx(10 * log10(a.abs))
            "deg" -> Cx(a.re * 180 / PI)
            "rad" -> Cx(a.re * PI / 180)
            else -> throw CalcError(L.t("Funktion „{0}“ gibt es nicht", name) + (suggest(name)?.let { L.t(" – meintest du „{0}“?", it) } ?: ""))
        }
    }

    companion object {
        /** Ingenieur-Schreibweise mit Präfix, deutsches Komma: 2,35 k  ·  470 µ */
        fun eng(x: Double): String {
            if (x == 0.0 || !x.isFinite()) return fmt(x)
            val a = abs(x)
            var exp3 = (floor(log10(a) / 3) * 3).toInt().coerceIn(-12, 12)
            if (exp3 == 0) return fmt(x)
            var m = x / 10.0.pow(exp3)
            // Rundung kann die Mantisse auf 1000 hochziehen (999,9999 → 1000): dann eine Präfixstufe weiter
            if (fmt(m).replace("-", "").startsWith("1000")) {
                exp3 += 3
                if (exp3 > 12 || exp3 < -12) return fmt(x)
                m = x / 10.0.pow(exp3)
            }
            val p = mapOf(-12 to "p", -9 to "n", -6 to "µ", -3 to "m", 0 to "", 3 to "k", 6 to "M", 9 to "G", 12 to "T")[exp3] ?: return fmt(x)
            if (exp3 == 0) return fmt(x)
            return fmt(m) + " " + p
        }

        private val SUB = mapOf('₀' to '0', '₁' to '1', '₂' to '2', '₃' to '3', '₄' to '4', '₅' to '5', '₆' to '6', '₇' to '7', '₈' to '8', '₉' to '9')
        private val SUPIN = mapOf('⁰' to '0', '¹' to '1', '²' to '2', '³' to '3', '⁴' to '4', '⁵' to '5', '⁶' to '6',
            '⁷' to '7', '⁸' to '8', '⁹' to '9', '⁻' to '-', '⁺' to '+')

        /**
         * Getippte Schreibweisen vereinheitlichen: Tiefstellungen (ε₀ → ε0), Hochstellungen (10⁻³ → 10^(-3), x² → x^2),
         * „x10^“ wie „×10^“.
         */
        fun normalize(t: String): String {
            var r = t.map { SUB[it] ?: it }.joinToString("")
            r = Regex("[⁻⁺]?[⁰¹²³⁴⁵⁶⁷⁸⁹]+").replace(r) { m -> "^(" + m.value.map { SUPIN[it] ?: it }.joinToString("") + ")" }
            r = Regex("(?<=[0-9)])\\s*[xX]\\s*10\\s*\\^").replace(r, "*10^")
            return r
        }

        /** Alle Funktionsnamen (auch ohne Erklärung): davor „(“ ruft sie auf, bei anderen Namen heißt es Mal. */
        val FN_NAMES: Set<String> by lazy { FUNCTIONS.map { it.first }.toSet() + setOf("betrag", "phase", "lg") }

        /** Zahl (auch komplex) als Text zum Speichern: „re;im“, ohne Rundung. */
        fun ansToText(z: Cx) = "${z.re};${z.im}"
        fun ansFromText(t: String): Cx? = t.split(';').let { p -> if (p.size != 2) null else Cx(p[0].toDoubleOrNull() ?: return null, p[1].toDoubleOrNull() ?: return null) }

        /** Rundung wie am Casio: .5 weg von Null (kotlin.math.round rundet 2,5 auf 2, Math.round −2,5 auf −2). */
        fun rnd(x: Double): Double = if (!x.isFinite()) x else (Math.signum(x) * floor(abs(x) + 0.5)) + 0.0

        /** Funktionen mit kurzer Erklärung (Vorschläge beim Tippen). */
        val FUNCTIONS = listOf(
            "sqrt" to "Quadratwurzel", "cbrt" to "Kubikwurzel", "abs" to "Betrag", "arg" to "Winkel (Grad) einer komplexen Zahl",
            "re" to "Realteil", "im" to "Imaginärteil", "conj" to "konjugiert komplex",
            "sin" to "Sinus", "cos" to "Kosinus", "tan" to "Tangens", "asin" to "Arkussinus", "acos" to "Arkuskosinus", "atan" to "Arkustangens",
            "sind" to "Sinus in Grad", "cosd" to "Kosinus in Grad", "tand" to "Tangens in Grad",
            "sinh" to "Sinus hyperbolicus", "cosh" to "Kosinus hyperbolicus", "tanh" to "Tangens hyperbolicus",
            "asinh" to "Areasinus hyp.", "acosh" to "Areakosinus hyp.", "atanh" to "Areatangens hyp.",
            "ln" to "natürlicher Logarithmus", "log" to "Zehnerlogarithmus", "log2" to "Zweierlogarithmus", "exp" to "e hoch x",
            "db" to "20·log10 (Spannung → dB)", "dbp" to "10·log10 (Leistung → dB)", "deg" to "Bogenmaß → Grad", "rad" to "Grad → Bogenmaß",
            "round" to "runden", "floor" to "abrunden", "ceil" to "aufrunden", "inv" to "Kehrwert 1/x", "fact" to "Fakultät n!",
        )

        /** Andere Schreibweisen für Konstanten (Griechisch, ausgeschrieben). Eigene Variablen gleichen Namens gehen vor. */
        val ALIASES = mapOf(
            "ε0" to "eps0", "epsilon0" to "eps0", "e0" to "eps0",
            "µ0" to "mu0", "μ0" to "mu0",
            "c" to "c0", "ħ" to "hbar", "kb" to "kB", "k_B" to "kB", "Na" to "NA", "NA" to "NA",
            "F" to "Faraday", "R" to "Rgas", "σ" to "sigmaSB", "g" to "g0", "G" to "Gconst", "Φ0" to "Phi0",
        )

        fun constant(name: String): Konst? = CONSTANTS.firstOrNull { it.name == name }
            ?: ALIASES[name]?.let { a -> CONSTANTS.firstOrNull { it.name == a } }

        /** Als Bruch, wenn das Ergebnis (fast genau) einer mit Nenner ≤ 10000 ist – sonst null. */
        fun fraction(x: Double): String? {
            if (!x.isFinite() || x == floor(x) || abs(x) < 1e-12) return null
            var h0 = 0L; var h1 = 1L; var k0 = 1L; var k1 = 0L
            var r = abs(x)
            repeat(30) {
                val a = floor(r).toLong()
                val h2 = a * h1 + h0; val k2 = a * k1 + k0
                h0 = h1; h1 = h2; k0 = k1; k1 = k2
                if (k1 > 10000) return null
                if (abs(h1.toDouble() / k1 - abs(x)) < 1e-12 * abs(x)) {
                    val sign = if (x < 0) "−" else ""
                    val whole = h1 / k1
                    return if (whole > 0) "$sign$h1/$k1 = $sign$whole ${h1 % k1}/$k1" else "$sign$h1/$k1"
                }
                val f = r - a
                if (f < 1e-15) return null
                r = 1 / f
            }
            return null
        }

        /** Immer als Mantisse × 10ⁿ. */
        fun sci(x: Double): String {
            if (x == 0.0 || !x.isFinite()) return fmt(x)
            var e = floor(log10(abs(x))).toInt()
            var m = x / 10.0.pow(e)
            // Rundung kann die Mantisse auf 10 hochziehen (9,9999 → 10): dann eine Zehnerpotenz weiter
            if (String.format(L.locale, "%.${digits - 1}f", m).replace("-", "").startsWith("10")) { m /= 10; e += 1 }
            return trimZeros(String.format(L.locale, "%.${digits - 1}f", m)) + " × 10" + sup(e)
        }

        /** Grad-Minuten-Sekunden: 81°24'29,69". */
        fun dms(x: Double): String {
            if (!x.isFinite()) return fmt(x)
            // erst auf Hundertstel-Sekunden runden, dann zerlegen: 1,99999999 = 2°0'0,00", nicht 1°59'60,00"
            val t = rnd(abs(x) * 360000).toLong()
            val cs = t % 100; val sec = t / 100 % 60; val m = t / 6000 % 60; val dg = t / 360000
            return (if (x < 0 && t > 0) "−" else "") + "$dg°$m'" + String.format(L.locale, "%d${L.dec}%02d", sec, cs) + "\""
        }

        /** Signifikante Stellen der Anzeige (Knopf „Runden“ im Rechner). */
        var digits = 6

        private val SUP = mapOf('0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴', '5' to '⁵', '6' to '⁶',
            '7' to '⁷', '8' to '⁸', '9' to '⁹', '-' to '⁻')

        /** Hochgestellte Zahl, z. B. für 10⁻³⁵. */
        fun sup(n: Int) = n.toString().map { SUP[it] ?: it }.joinToString("")

        /** Das Gegenteil von [sup]: hochgestellte Zeichen zurück in normale („⁻⁹“ → „-9“). */
        fun unsup(t: String) = t.map { c -> SUP.entries.firstOrNull { it.value == c }?.key ?: c }.joinToString("")

        private fun trimZeros(s: String) = if (!s.contains(L.dec)) s else s.trimEnd('0').trimEnd(L.dec).ifEmpty { "0" }

        /**
         * Zahl wie auf einem Taschenrechner: [digits] signifikante Stellen, deutsches Komma;
         * sehr groß/klein als „1,23457 × 10³⁵“ (statt 1,23e35).
         */
        fun fmt(x: Double): String {
            if (x.isNaN()) return L.t("nicht definiert")
            if (x.isInfinite()) return if (x > 0) "∞" else "−∞"
            if (x == 0.0) return "0"
            val a = abs(x)
            val e = floor(log10(a)).toInt()
            if (e >= 10 || e < -4) {
                var m = x / 10.0.pow(e)
                var ex = e
                // Rundung kann 9,99… zu 10 machen
                val ms = String.format(L.locale, "%.${digits - 1}f", m)
                if (ms.replace("-", "").startsWith("10")) { m /= 10; ex += 1 }
                val mant = trimZeros(String.format(L.locale, "%.${digits - 1}f", m))
                return "$mant × 10${sup(ex)}"
            }
            val dec = (digits - 1 - e).coerceIn(0, 15)
            val s = String.format(L.locale, "%.${dec}f", x)
            return trimZeros(s)
        }

        fun show(z: Cx): String {
            if (z.isReal) {
                val e = eng(z.re); val f = fmt(z.re)
                return if (e.replace(" ", "") == f) f else "$f  =  $e"
            }
            val sign = if (z.im < 0) "−" else "+"
            val cart = "${fmt(z.re)} $sign j·${fmt(abs(z.im))}"
            val pol = "${eng(z.abs)} ∠ ${fmt(z.arg * 180 / PI)}°"
            return "$cart\n$pol"
        }

        /** Kurzform fürs Einfügen als Formel auf der Seite (× 10ⁿ als Formel-Hochstellung). */
        private fun formel(t: String) = t.replace(Regex("× 10([⁻⁰¹²³⁴⁵⁶⁷⁸⁹]+)")) { m ->
            "\\cdot 10^{" + m.groupValues[1].map { c -> SUP.entries.first { it.value == c }.key }.joinToString("") + "}"
        }

        fun formula(z: Cx): String = formel(formulaRaw(z))

        private fun formulaRaw(z: Cx): String =
            if (z.isReal) eng(z.re).replace(" ", "")
            else "${fmt(z.re)} ${if (z.im < 0) "-" else "+"} j${fmt(abs(z.im))} = ${eng(z.abs).replace(" ", "")} \\angle ${fmt(z.arg * 180 / PI)}°"
    }
}

/** Naturkonstante bzw. Materialwert: Kürzel (im Rechner tippbar), Name, Wert, Einheit. */
class Konst(val name: String, val label: String, val value: Double, val unit: String, val group: String)

/** CODATA 2018 (exakt bzw. empfohlen) und typische Materialwerte bei 20 °C. Eigene Variablen gleichen Namens gehen vor. */
val CONSTANTS = listOf(
    Konst("c0", "Lichtgeschwindigkeit", 299792458.0, "m/s", "Grundkonstanten"),
    Konst("q", "Elementarladung", 1.602176634e-19, "C", "Grundkonstanten"),
    Konst("eps0", "Elektrische Feldkonstante ε₀", 8.8541878128e-12, "F/m", "Grundkonstanten"),
    Konst("mu0", "Magnetische Feldkonstante µ₀", 1.25663706212e-6, "H/m", "Grundkonstanten"),
    Konst("Z0", "Wellenwiderstand des Vakuums", 376.730313668, "Ω", "Grundkonstanten"),
    Konst("h", "Planck-Konstante", 6.62607015e-34, "J·s", "Grundkonstanten"),
    Konst("hbar", "Reduzierte Planck-Konstante ħ", 1.054571817e-34, "J·s", "Grundkonstanten"),
    Konst("kB", "Boltzmann-Konstante", 1.380649e-23, "J/K", "Grundkonstanten"),
    Konst("NA", "Avogadro-Konstante", 6.02214076e23, "1/mol", "Grundkonstanten"),
    Konst("me", "Elektronenmasse", 9.1093837015e-31, "kg", "Teilchen"),
    Konst("mp", "Protonenmasse", 1.67262192369e-27, "kg", "Teilchen"),
    Konst("eV", "Elektronenvolt", 1.602176634e-19, "J", "Teilchen"),
    Konst("muB", "Bohrsches Magneton", 9.2740100783e-24, "J/T", "Teilchen"),
    Konst("Faraday", "Faraday-Konstante", 96485.33212, "C/mol", "Chemie & Wärme"),
    Konst("Rgas", "Gaskonstante", 8.314462618, "J/(mol·K)", "Chemie & Wärme"),
    Konst("sigmaSB", "Stefan-Boltzmann-Konstante", 5.670374419e-8, "W/(m²·K⁴)", "Chemie & Wärme"),
    Konst("VT", "Temperaturspannung kT/q bei 300 K", 1.380649e-23 * 300 / 1.602176634e-19, "V", "Halbleiter"),
    Konst("Phi0", "Magnetisches Flussquantum", 2.067833848e-15, "Wb", "Halbleiter"),
    Konst("RK", "Von-Klitzing-Konstante", 25812.80745, "Ω", "Halbleiter"),
    Konst("KJ", "Josephson-Konstante", 483597.8484e9, "Hz/V", "Halbleiter"),
    Konst("g0", "Normfallbeschleunigung", 9.80665, "m/s²", "Mechanik"),
    Konst("Gconst", "Gravitationskonstante", 6.67430e-11, "m³/(kg·s²)", "Mechanik"),
    Konst("rhoCu", "Spez. Widerstand Kupfer", 1.68e-8, "Ω·m", "Material (20 °C)"),
    Konst("rhoAl", "Spez. Widerstand Aluminium", 2.65e-8, "Ω·m", "Material (20 °C)"),
    Konst("rhoAg", "Spez. Widerstand Silber", 1.59e-8, "Ω·m", "Material (20 °C)"),
    Konst("rhoAu", "Spez. Widerstand Gold", 2.44e-8, "Ω·m", "Material (20 °C)"),
    Konst("alphaCu", "Temperaturbeiwert Kupfer", 3.93e-3, "1/K", "Material (20 °C)"),
    Konst("alphaAl", "Temperaturbeiwert Aluminium", 4.03e-3, "1/K", "Material (20 °C)"),
)

/** Umrechnung: Einheiten einer Größe, jeweils hin zur Basis und zurück (nicht immer linear: dB, °C). */
class Umrechnung(val label: String, val units: List<Triple<String, (Double) -> Double, (Double) -> Double>>)

private fun lin(name: String, f: Double) = Triple<String, (Double) -> Double, (Double) -> Double>(name, { it * f }, { it / f })

val CONVERSIONS = listOf(
    // Alltag zuerst (Basis jeweils in Klammern im Faktor: mm, mm², mm³/ml, g, s, m/s, Pa)
    Umrechnung("Länge", listOf(lin("mm", 1.0), lin("cm", 10.0), lin("dm", 100.0), lin("m", 1000.0), lin("km", 1e6),
        lin("µm", 1e-3), lin("nm", 1e-6), lin("Zoll", 25.4), lin("Fuß", 304.8), lin("Meile", 1_609_344.0), lin("mil", 0.0254), lin("yd", 914.4), lin("pm", 1e-9), lin("Å", 1e-7), lin("sm", 1_852_000.0),
        lin("Lj", 9.4607304725808e18), lin("AE", 1.495978707e14))),
    Umrechnung("Fläche", listOf(lin("mm²", 1.0), lin("cm²", 100.0), lin("dm²", 1e4), lin("m²", 1e6), lin("a", 1e8),
        lin("ha", 1e10), lin("km²", 1e12), lin("µm²", 1e-6), lin("Zoll²", 645.16), lin("Fuß²", 92_903.04), lin("acre", 4.0468564224e9))),
    Umrechnung("Volumen", listOf(lin("ml", 1.0), lin("cl", 10.0), lin("dl", 100.0), lin("l", 1000.0), lin("cm³", 1.0),
        lin("mm³", 1e-3), lin("dm³", 1000.0), lin("m³", 1e6), lin("hl", 1e5), lin("gal", 3785.411784), lin("fl oz", 29.5735295625),
        lin("Fuß³", 28_316.846592))),
    Umrechnung("Masse", listOf(lin("g", 1.0), lin("mg", 1e-3), lin("µg", 1e-6), lin("kg", 1e3), lin("t", 1e6), lin("lb", 453.59237), lin("oz", 28.349523125))),
    Umrechnung("Zeit", listOf(lin("s", 1.0), lin("ms", 1e-3), lin("µs", 1e-6), lin("ns", 1e-9), lin("min", 60.0), lin("h", 3600.0),
        lin("d", 86400.0), lin("Woche", 604_800.0), lin("Monat", 2_629_800.0), lin("Jahr", 31_557_600.0))),
    Umrechnung("Geschwindigkeit", listOf(lin("m/s", 1.0), lin("km/h", 1 / 3.6), lin("mm/s", 1e-3), lin("mph", 0.44704), lin("Knoten", 1852.0 / 3600))),
    Umrechnung("Druck", listOf(lin("Pa", 1.0), lin("hPa", 100.0), lin("kPa", 1e3), lin("MPa", 1e6), lin("bar", 1e5), lin("mbar", 100.0),
        lin("N/mm²", 1e6), lin("psi", 6894.757), lin("atm", 101325.0))),
    Umrechnung("Leistung", listOf(lin("W", 1.0), lin("mW", 1e-3), lin("kW", 1e3),
        Triple("dBm", { v -> 1e-3 * 10.0.pow(v / 10) }, { w -> 10 * log10(w / 1e-3) }),
        Triple("dBW", { v -> 10.0.pow(v / 10) }, { w -> 10 * log10(w) }),
        lin("PS", 735.49875), lin("hp", 745.69987158227))),
    Umrechnung("Pegel (Spannung)", listOf(lin("Faktor", 1.0),
        Triple("dB", { v -> 10.0.pow(v / 20) }, { f -> 20 * log10(f) }),
        Triple("Neper", { v -> kotlin.math.exp(v) }, { f -> ln(f) }))),
    Umrechnung("Pegel (Leistung)", listOf(lin("Faktor", 1.0),
        Triple("dB", { v -> 10.0.pow(v / 10) }, { f -> 10 * log10(f) }))),
    Umrechnung("Temperatur", listOf(lin("K", 1.0),
        Triple("°C", { v -> v + 273.15 }, { k -> k - 273.15 }),
        Triple("°F", { v -> (v - 32) * 5 / 9 + 273.15 }, { k -> (k - 273.15) * 9 / 5 + 32 }))),
    Umrechnung("Winkel", listOf(lin("Grad", 1.0), lin("rad", 180 / PI), lin("gon", 0.9))),
    Umrechnung("Frequenz", listOf(lin("Hz", 1.0), lin("kHz", 1e3), lin("MHz", 1e6), lin("ω (rad/s)", 1 / (2 * PI)),
        Triple("Periode (s)", { t -> 1 / t }, { f -> 1 / f }))),
    Umrechnung("Fläche (Leiter)", listOf(lin("mm²", 1.0),
        Triple("AWG", { n -> PI / 4 * (0.127 * 92.0.pow((36 - n) / 39)).pow(2) }, { a -> 36 - 39 * ln(kotlin.math.sqrt(4 * a / PI) / 0.127) / ln(92.0) }),
        Triple("Durchmesser (mm)", { dd -> PI / 4 * dd * dd }, { a -> kotlin.math.sqrt(4 * a / PI) }))),
    Umrechnung("Daten", listOf(lin("B", 8.0), lin("bit", 1.0), lin("kB", 8e3), lin("MB", 8e6), lin("GB", 8e9), lin("TB", 8e12),
        lin("KiB", 8.0 * 1024), lin("MiB", 8.0 * 1024 * 1024), lin("GiB", 8.0 * 1024 * 1024 * 1024), lin("TiB", 8.0 * 1024 * 1024 * 1024 * 1024),
        lin("kbit", 1e3), lin("Mbit", 1e6), lin("Gbit", 1e9))),
    Umrechnung("Kraft", listOf(lin("N", 1.0), lin("kN", 1e3), lin("kp", 9.80665), lin("lbf", 4.4482216152605))),
    Umrechnung("Energie", listOf(lin("J", 1.0), lin("Wh", 3600.0), lin("kWh", 3.6e6), lin("eV", 1.602176634e-19), lin("cal", 4.184), lin("kcal", 4184.0))),
)

