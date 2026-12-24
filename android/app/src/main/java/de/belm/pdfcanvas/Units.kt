package de.belm.pdfcanvas

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Rechnen mit Einheiten (SI, Elektrotechnik): „5 kΩ · 2 mA“ → 10 V, „230 V / 10 Ω“ → 23 A, „R1 ‖ R2“,
 * dazu einfaches Auflösen von Formeln („U = R·I“ mit Werten für alle Größen bis auf eine).
 * Einheiten sind Vektoren aus den sieben Basiseinheiten; Vorsilben p n µ m k M G T (und u für µ) werden verstanden.
 */
internal object Units {
    /** Größe: Zahlenwert in SI-Basiseinheiten und Einheiten-Exponenten (m, kg, s, A, K, mol, cd). */
    class Q(val v: Double, val d: IntArray = IntArray(7)) {
        fun same(o: Q) = d.contentEquals(o.d)
        val plain get() = d.all { it == 0 }
    }
    class UnitError(m: String) : Exception(m)

    private fun dim(m: Int = 0, kg: Int = 0, s: Int = 0, a: Int = 0, k: Int = 0, mol: Int = 0, cd: Int = 0) = intArrayOf(m, kg, s, a, k, mol, cd)

    /** Benannte Einheiten (Ausgabe in dieser Reihenfolge, wenn die Einheiten-Vektoren passen). */
    private val NAMED = listOf(
        "V" to dim(2, 1, -3, -1), "A" to dim(a = 1), "Ω" to dim(2, 1, -3, -2), "S" to dim(-2, -1, 3, 2), "W" to dim(2, 1, -3),
        "F" to dim(-2, -1, 4, 2), "H" to dim(2, 1, -2, -2), "Hz" to dim(s = -1), "C" to dim(s = 1, a = 1), "J" to dim(2, 1, -2),
        "N" to dim(1, 1, -2), "Pa" to dim(-1, 1, -2), "T" to dim(kg = 1, s = -2, a = -1), "Wb" to dim(2, 1, -2, -1),
        "s" to dim(s = 1), "m" to dim(m = 1), "K" to dim(k = 1), "mol" to dim(mol = 1), "cd" to dim(cd = 1))
    /** Zusätzliche Eingabe-Schreibweisen: Name → (Faktor, Einheit). */
    private val EXTRA = mapOf(
        "g" to (1e-3 to dim(kg = 1)), "min" to (60.0 to dim(s = 1)), "h" to (3600.0 to dim(s = 1)),
        "Wh" to (3600.0 to dim(2, 1, -2)), "Ah" to (3600.0 to dim(s = 1, a = 1)),
        "VA" to (1.0 to dim(2, 1, -3)), "var" to (1.0 to dim(2, 1, -3)),
        "Ohm" to (1.0 to dim(2, 1, -3, -2)), "ohm" to (1.0 to dim(2, 1, -3, -2)), "Q" to (1.0 to dim(2, 1, -3, -2)))
    private val PREFIX = mapOf('p' to 1e-12, 'n' to 1e-9, 'µ' to 1e-6, 'μ' to 1e-6, 'u' to 1e-6, 'm' to 1e-3, 'c' to 1e-2, 'k' to 1e3, 'K' to 1e3, 'M' to 1e6, 'G' to 1e9, 'T' to 1e12)
    private val FUNCS = setOf("sqrt", "sin", "cos", "tan", "asin", "acos", "atan", "ln", "log", "exp", "abs", "arg", "re", "im")

    private fun exact(id: String): Q? =
        NAMED.firstOrNull { it.first == id }?.let { Q(1.0, it.second) } ?: EXTRA[id]?.let { Q(it.first, it.second) }

    /** „kΩ“, „mA“, „µF“, „Hz“ … → Einheit samt Vorsilbe; null, wenn es keine Einheit ist. */
    fun unit(id: String): Q? {
        exact(id)?.let { return it }
        val p = PREFIX[id.firstOrNull() ?: return null] ?: return null
        val u = exact(id.substring(1)) ?: return null
        return Q(u.v * p, u.d)
    }

    /** Getippte/erkannte Schreibweisen vereinheitlichen (Leerzeichen, Mal/Geteilt/Minus, Dezimalkomma, Hochzahlen). */
    fun norm(t: String): String {
        var s = Regex("(?<=\\S)\\s+[xX]\\s+(?=\\S)").replace(EtCalc.normalize(t), " × ").replace(" ", "")   // „5 kΩ x 2 mA“
        s = s.replace('\u2126', 'Ω').replace('⋅', '·').replace('∙', '·').replace('•', '·')
        s = Regex("(?<=[0-9)])[xX](?=[0-9(])").replace(s, "×")   // „5x2“
        s = s.replace("||", "‖").replace('·', '×').replace('*', '×').replace(':', '÷').replace('/', '÷').replace('−', '-').replace('–', '-')
        // Komma ist das Dezimalzeichen; ein Punkt zwischen Ziffern bleibt Dezimalpunkt (2.5 V), nur neben Klammern ist er Malpunkt
        s = Regex("(?<=[0-9)])\\.(?=[(])|(?<![(])\\)\\.(?=[0-9])").replace(s, "×")
        return Regex("(?<=[0-9]),(?=[0-9])").replace(s, ".")
    }

    private fun mul(a: Q, b: Q) = Q(a.v * b.v, IntArray(7) { a.d[it] + b.d[it] })
    private fun div(a: Q, b: Q): Q { if (b.v == 0.0) throw UnitError("Division durch 0"); return Q(a.v / b.v, IntArray(7) { a.d[it] - b.d[it] }) }
    private fun pow(a: Q, e: Double): Q {
        val d = IntArray(7) { i -> val x = a.d[i] * e; if (abs(x - x.roundToInt()) > 1e-9) throw UnitError("Einheit passt nicht zur Potenz"); x.roundToInt() }
        return Q(a.v.pow(e), d)
    }

    private class Parser(val s: String, val vars: Map<String, Q>?) {
        var i = 0
        var usedUnit = false
        fun peek() = if (i < s.length) s[i] else '\u0000'

        fun sum(): Q {
            var a = term()
            while (peek() == '+' || peek() == '-') {
                val op = s[i++]; val b = term()
                if (!a.same(b)) throw UnitError("Einheiten passen nicht zusammen")
                a = Q(if (op == '+') a.v + b.v else a.v - b.v, a.d)
            }
            return a
        }

        private fun startsAtom() = peek().let { it.isLetterOrDigit() || it == '(' || it == '√' || it == '.' || it == 'π' }

        fun term(): Q {
            var a = implicit()
            while (true) {
                when (peek()) {
                    '×' -> { i++; a = mul(a, implicit()) }
                    '÷' -> { i++; a = div(a, implicit()) }
                    '‖' -> { i++; val b = implicit(); if (!a.same(b)) throw UnitError("Einheiten passen nicht zusammen"); a = Q(a.v * b.v / (a.v + b.v), a.d) }
                    else -> return a
                }
            }
        }

        /** Implizite Multiplikation (2πRC) bindet stärker als ÷ – wie im Rechner: 1/2πRC = 1/(2πRC). */
        private fun implicit(): Q {
            var a = power()
            while (startsAtom()) a = mul(a, power())
            return a
        }

        fun power(): Q {
            if (peek() == '-') { i++; val x = power(); return Q(-x.v, x.d) }
            if (peek() == '+') { i++; return power() }
            val base = atom()
            if (peek() != '^') return base
            i++
            return pow(base, exponent())
        }

        private fun exponent(): Double {
            val e = if (peek() == '(') { i++; val x = sum(); expect(')'); x }
                else if (peek() == '-') { i++; val x = atom(); Q(-x.v, x.d) } else atom()
            if (!e.plain) throw UnitError("Hochzahl ohne Einheit")
            return e.v
        }

        private fun expect(c: Char) { if (peek() != c) throw UnitError("„$c“ fehlt"); i++ }

        private fun number(): Double {
            val st = i
            while (peek().isDigit() || peek() == '.') i++
            return s.substring(st, i).toDoubleOrNull() ?: throw UnitError("Zahl?")
        }

        /** Namen lesen: Buchstaben, dann (bei Variablen) „_tief“ oder angehängte Ziffern. */
        private fun ident(): String {
            val st = i
            while (peek().isLetter() && (peek() != 'π' || i == st)) i++
            val letters = s.substring(st, i)
            if (vars != null) {
                if (peek() == '_') { i++; while (peek().isLetterOrDigit()) i++ }
                else { var j = i; while (j < s.length && s[j].isDigit()) j++; if (j > i && letters + s.substring(i, j) in vars) i = j }
            }
            return s.substring(st, i)
        }

        private fun variable(name: String): Q? {
            val v = vars ?: return null
            v[name]?.let { return it }
            if (name.length > 1 && name.all { it.isLetter() } && name.all { it.toString() in v }) return name.map { v[it.toString()]!! }.reduce(::mul)
            return null
        }

        fun atom(): Q {
            val c = peek()
            when {
                c == '(' -> { i++; val x = sum(); expect(')'); return x }
                c == '√' -> { i++; return pow(atom(), 0.5) }
                c == 'π' -> { i++; return Q(Math.PI) }
                c.isDigit() || c == '.' -> {
                    var q = Q(number())
                    if (peek().isLetter() && peek() != 'π') {
                        val save = i
                        val id = ident()
                        val u = if (variable(id) != null) null else unit(id)
                        when {
                            u != null -> { usedUnit = true; q = mul(q, if (peek() == '^') { i++; pow(u, exponent()) } else u) }
                            id.length == 1 && PREFIX.containsKey(id[0]) && vars == null -> q = Q(q.v * PREFIX[id[0]]!!)   // „4,7k“
                            vars != null -> i = save      // Variable: Malpunkt weggelassen
                            else -> throw UnitError("Unbekannte Einheit „$id“")
                        }
                    }
                    return q
                }
                c.isLetter() -> {
                    val id = ident()
                    if (id in FUNCS) {
                        expect('('); val x = sum(); expect(')')
                        return when (id) {
                            "sqrt" -> pow(x, 0.5)
                            "abs" -> Q(abs(x.v), x.d)
                            else -> { if (!x.plain) throw UnitError("Funktion braucht eine reine Zahl"); Q(fn(id, x.v)) }
                        }
                    }
                    variable(id)?.let { return it }
                    if (vars != null) {
                        // unbekannte Größe in einer Formel: nur als Einheit erlaubt, wenn es eine ist
                        unit(id)?.let { usedUnit = true; return it }
                        throw UnitError("Größe „$id“ fehlt")
                    }
                    val u = unit(id) ?: throw UnitError("Unbekannte Einheit „$id“")
                    usedUnit = true
                    if (peek() == '^') { i++; return pow(u, exponent()) }
                    return u
                }
            }
            throw UnitError("Unerwartet")
        }

        private fun fn(n: String, x: Double) = when (n) {
            "sin" -> Math.sin(Math.toRadians(x)); "cos" -> Math.cos(Math.toRadians(x)); "tan" -> Math.tan(Math.toRadians(x))
            "asin" -> Math.toDegrees(Math.asin(x)); "acos" -> Math.toDegrees(Math.acos(x)); "atan" -> Math.toDegrees(Math.atan(x))
            "ln" -> Math.log(x); "log" -> log10(x); "exp" -> Math.exp(x); else -> throw UnitError("Funktion")
        }
    }

    private class Res(val q: Q, val usedUnit: Boolean)

    private fun run(text: String, vars: Map<String, Q>? = null): Res? = try {
        val p = Parser(norm(text).trimEnd('='), vars)
        val q = p.sum()
        if (p.i != p.s.length || !q.v.isFinite()) null else Res(q, p.usedUnit)
    } catch (_: UnitError) { null } catch (_: IllegalArgumentException) { null }

    /** Ergebnis als Text („10 V“), aber nur, wenn tatsächlich Einheiten im Spiel sind; sonst null (normaler Rechner). */
    fun evalText(text: String): String? = run(text)?.takeIf { it.usedUnit }?.let { show(it.q) }
        // nur „4,7 kΩ“ (nichts zu rechnen): kein Ergebnis, sonst würde die Vorschau das Geschriebene wiederholen
        ?.takeIf { it.replace(" ", "") != norm(text).trimEnd('=').replace('.', L.dec) }

    /** Eingabe eines Wertes („4,7 kΩ“, „2 mA“, „4,7k“, „230“); null, wenn nicht verständlich. */
    fun value(text: String): Q? = run(text)?.q

    private val PREFIXES = mapOf(-12 to "p", -9 to "n", -6 to "µ", -3 to "m", 0 to "", 3 to "k", 6 to "M", 9 to "G", 12 to "T")

    /** Größe schön ausgeben: „4,7 kΩ“, „318,31 Ω“, „10 mA“; ohne benannte Einheit zusammengesetzt („A²·s“). */
    fun show(q: Q): String {
        val v = q.v
        if (q.plain) return EtCalc.fmt(v)
        val sym = NAMED.firstOrNull { it.second.contentEquals(q.d) }?.first
        if (sym != null) {
            if (v == 0.0) return "0 $sym"
            val e3 = (floor(log10(abs(v)) / 3) * 3).toInt().coerceIn(-12, 12)
            return EtCalc.fmt(v / 10.0.pow(e3)) + " " + PREFIXES[e3] + sym
        }
        val names = listOf("m", "kg", "s", "A", "K", "mol", "cd")
        val parts = names.indices.filter { q.d[it] != 0 }.joinToString("·") { names[it] + if (q.d[it] == 1) "" else EtCalc.sup(q.d[it]) }
        return EtCalc.fmt(v) + " " + parts
    }

    // ---- Formeln mit Variablen ----

    class Eq(val lhs: String, val rhs: String, val vars: List<String>)

    /** „U = R·I“ → Gleichung mit ihren Größen (U, R, I); null, wenn es keine Gleichung mit Größen ist. */
    fun parseEq(text: String): Eq? {
        val t = norm(text).trimEnd('=')
        val parts = t.split('=')
        if (parts.size != 2 || parts[0].isEmpty() || parts[1].isEmpty() || t.contains('∠') || Regex("(?<![a-zA-Z])j").containsMatchIn(t)) return null
        val vars = LinkedHashSet<String>()
        for (m in Regex("(?<![\\p{L}_])[\\p{L}&&[^π]]+(?:_[\\p{L}0-9]+|[0-9]+)?").findAll(t)) {
            val id = m.value
            val prev = if (m.range.first > 0) t[m.range.first - 1] else ' '
            if (id in FUNCS || id == "π") continue
            if ((prev.isDigit() || prev == '.') && unit(id) != null) continue   // „5kΩ“: Einheit
            if (id.length > 1 && id.all { it.isLetter() }) id.forEach { vars.add(it.toString()) } else vars.add(id)
        }
        return if (vars.isEmpty()) null else Eq(parts[0], parts[1], vars.toList())
    }

    class Sol(val q: Q, val unitKnown: Boolean)

    private val CANDIDATES = listOf<IntArray>(IntArray(7)) + NAMED.map { it.second }

    /** Gesuchte Größe [unknown] aus den bekannten Werten; null, wenn es nicht aufgeht. */
    fun solve(eq: Eq, known: Map<String, Q>, unknown: String): Sol? {
        fun ev(side: String, x: Q?): Q? = run(side, if (x == null) known else known + (unknown to x))?.q
        if (eq.lhs == unknown) return ev(eq.rhs, null)?.let { Sol(it, true) }
        if (eq.rhs == unknown) return ev(eq.lhs, null)?.let { Sol(it, true) }
        // Einheit der gesuchten Größe: die, bei der beide Seiten dieselbe Einheit ergeben
        val dim = CANDIDATES.firstOrNull { d ->
            val a = ev(eq.lhs, Q(1.0, d)); val b = ev(eq.rhs, Q(1.0, d)); a != null && b != null && a.same(b)
        }
        val d = dim ?: IntArray(7)
        fun g(x: Double): Double { val a = ev(eq.lhs, Q(x, d)); val b = ev(eq.rhs, Q(x, d)); return if (a == null || b == null) Double.NaN else a.v - b.v }
        for (sign in doubleArrayOf(1.0, -1.0)) {
            var px = Double.NaN; var py = Double.NaN
            for (k in -192..192) {
                val x = sign * 10.0.pow(k / 16.0); val y = g(x)
                if (y.isNaN()) { px = Double.NaN; continue }
                if (y == 0.0) return Sol(Q(x, d), dim != null)
                if (!px.isNaN() && py * y < 0) {
                    var lo = px; var hi = x; var ylo = py
                    repeat(200) { val mid = (lo + hi) / 2; val ym = g(mid); if (ym * ylo > 0) { lo = mid; ylo = ym } else hi = mid }
                    // Vorzeichenwechsel an einer Polstelle (g springt von +∞ nach −∞) ist keine Lösung: weitersuchen
                    val r = (lo + hi) / 2
                    if (abs(g(r)) <= 1e-6 * maxOf(abs(py), abs(y))) return Sol(Q(r, d), dim != null)
                }
                px = x; py = y
            }
        }
        // Lösung 0 (z. B. „U = R·I“ mit U = 0 V): die Vorzeichenprobe sieht sie nicht, weil 0 nie abgetastet wird –
        // nur als Rückfall, sonst verdrängte sie echte Lösungen (s = v·t + a·t²/2 mit s = 0)
        if (g(0.0) == 0.0) return Sol(Q(0.0, d), dim != null)
        return null
    }
}
