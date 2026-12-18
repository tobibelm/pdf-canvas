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
