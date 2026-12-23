package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.*
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/** Beliebige Eingaben: der Rechner antwortet oder meldet einen Fehler, stürzt nie ab und bleibt nie hängen. */
class CalcFuzzTest {
    private val parts = listOf("1", "2,5", "0", "1e9", "9", "99999", "10^3", "x", "a", "π", "e", "i", "j", "ans", "+", "-", "·", "*", "/", ":", "^", "²", "³", "!", "%", "‖", "||", "(", ")", "[", "]", "√", "³√", "sin", "cos(", "tan(", "asin(", "ln(", "log(", "lg", "exp(", "abs(", "=", "k", "µ", "Ω", "kΩ", "V", "m", "km/h", " in ", " zu ", "€", "$", "°", "'", ",", ".", ";", " ", "∠", "MOD", "nCr", "plot ", "y=", "\"", "\\", "😀", "İ")

    @Test fun neverCrashes() {
        val fails = LinkedHashMap<String, String>(); var slow = 0L to ""
        val calc = EtCalc()
        fun run(name: String, s: String, f: () -> Unit) {
            val t = System.nanoTime()
            try { f() } catch (_: CalcError) {} catch (e: Throwable) { val at = e.stackTrace.firstOrNull { "pdfcanvas" in it.className }; fails.putIfAbsent("$name ${e.javaClass.simpleName} ${at?.fileName}:${at?.lineNumber}", "„$s“ ${e.message}") }
            val d = (System.nanoTime() - t) / 1_000_000; if (d > slow.first) slow = d to "$name „$s“"
        }
        val r = Random(7); val end = System.nanoTime() + 8_000_000_000L; var n = 0
        while (System.nanoTime() < end && n < 300_000) {
            n++
            val s = (0..r.nextInt(9)).joinToString("") { parts[r.nextInt(parts.size)] }
            run("eval", s) { calc.eval(s) }
            run("convert", s) { QuickConvert.answer(s, mapOf("USD" to 1.1, "GBP" to 0.86)) }
            run("graph", s) { val g = GraphMath(emptyMap(), true); g.f(s, 1.0); g.f(s, 0.0) }
            if (n % 20 == 0) run("suggest", s) { QuickConvert.suggest(s) }
        }
        println("$n Eingaben, langsamste: $slow")
        assertTrue(fails.isEmpty(), fails.entries.joinToString("\n") { "${it.key}: ${it.value}" }); assertTrue(slow.first < 2000, "$slow")
    }
}
