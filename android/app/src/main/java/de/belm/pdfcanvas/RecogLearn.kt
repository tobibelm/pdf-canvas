package de.belm.pdfcanvas

import android.content.Context
import org.json.JSONObject
import kotlin.math.ln

/**
 * Lernen aus Korrekturen der Handschrift-Erkennung – vorsichtig, nicht „einmal geändert, immer ersetzt“:
 *  - je Wort: wie oft ML Kit es so erkannt hat ([seen]) und was daraus wurde ([fixes]); ersetzt wird erst, wenn dieselbe
 *    Korrektur mehrmals und in den meisten Fällen kam (einzelne Zeichen und Zahlen noch strenger),
 *  - eigener Wortschatz ([vocab]): unter den Vorschlägen von ML Kit gewinnt der, dessen Wörter man oft benutzt,
 *  - alles verblasst langsam (ältere Gewohnheiten zählen weniger), Größe begrenzt.
 * Nur auf dem Gerät gespeichert; in den Einstellungen löschbar.
 */
class RecogMemory {
    val seen = HashMap<String, Double>()
    val fixes = HashMap<String, HashMap<String, Double>>()
    val vocab = HashMap<String, Double>()

    companion object {
        private const val DECAY = 0.995
        private const val MAX_VOCAB = 3000
        private const val MAX_FIXES = 800

        fun tokens(s: String) = s.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }

        /** Wörter zweier Fassungen einander zuordnen (längste gemeinsame Folge, dazwischen Paar für Paar). */
        fun align(a: List<String>, b: List<String>): List<Pair<String?, String?>> {
            val n = a.size; val m = b.size
            val l = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) l[i][j] = if (a[i] == b[j]) l[i + 1][j + 1] + 1 else maxOf(l[i + 1][j], l[i][j + 1])
            val out = ArrayList<Pair<String?, String?>>()
            var i = 0; var j = 0
            val ga = ArrayList<String>(); val gb = ArrayList<String>()
            fun flush() {
                // gleich viele geänderte Wörter: paarweise; sonst nichts lernen (zu unklar)
                if (ga.size == gb.size) for (k in ga.indices) out.add(ga[k] to gb[k])
                ga.clear(); gb.clear()
            }
            while (i < n && j < m) {
                if (a[i] == b[j]) { flush(); out.add(a[i] to b[j]); i++; j++ }
                else if (l[i + 1][j] >= l[i][j + 1]) { ga.add(a[i]); i++ } else { gb.add(b[j]); j++ }
            }
            while (i < n) ga.add(a[i++]); while (j < m) gb.add(b[j++])
            flush()
            return out
        }

        /** Ähnlichkeit zweier Wörter (0 … 1) über die Editierdistanz. */
        fun similar(a: String, b: String): Double {
            if (a == b) return 1.0
            val d = Array(a.length + 1) { IntArray(b.length + 1) }
            for (i in 0..a.length) d[i][0] = i; for (j in 0..b.length) d[0][j] = j
            for (i in 1..a.length) for (j in 1..b.length)
                d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1].equals(b[j - 1], true)) 0 else 1)
            return 1.0 - d[a.length][b.length].toDouble() / maxOf(a.length, b.length)
        }

        fun fromJson(s: String?): RecogMemory = RecogMemory().apply {
            if (s.isNullOrBlank()) return@apply
            runCatching {
                val o = JSONObject(s)
                o.optJSONObject("seen")?.let { j -> j.keys().forEach { k -> runCatching { seen[k] = j.getDouble(k) } } }
                o.optJSONObject("vocab")?.let { j -> j.keys().forEach { k -> runCatching { vocab[k] = j.getDouble(k) } } }
                o.optJSONObject("fixes")?.let { j -> j.keys().forEach { k -> runCatching {
                    val m = HashMap<String, Double>(); val jj = j.getJSONObject(k); jj.keys().forEach { t -> runCatching { m[t] = jj.getDouble(t) } }
                    if (m.isNotEmpty()) fixes[k] = m
                } } }
            }
        }
    }

    fun toJson(): String = JSONObject().apply {
        put("seen", JSONObject(seen as Map<*, *>)); put("vocab", JSONObject(vocab as Map<*, *>))
        put("fixes", JSONObject().apply { for ((k, m) in fixes) put(k, JSONObject(m as Map<*, *>)) })
    }.toString()

    /**
     * Ergebnis verwendet: [recognized] = was ML Kit vorgeschlagen hat, [final] = was man benutzt hat (evtl. korrigiert).
     * Ganz anderer Text (nicht korrigiert, sondern neu geschrieben) wird nicht als Korrektur gelernt.
     */
    fun learn(recognized: String, final: String) {
        val a = tokens(recognized); val b = tokens(final)
        if (a.isEmpty() || b.isEmpty()) return
        // altes verblasst
        for (map in listOf(seen, vocab)) { val it = map.entries.iterator(); while (it.hasNext()) { val e = it.next(); e.setValue(e.value * DECAY); if (e.value < 0.05) it.remove() } }
        for (m in fixes.values) { val it = m.entries.iterator(); while (it.hasNext()) { val e = it.next(); e.setValue(e.value * DECAY); if (e.value < 0.05) it.remove() } }
        fixes.entries.removeAll { it.value.isEmpty() }
        for (w in b) vocab[w] = (vocab[w] ?: 0.0) + 1
        for ((o, f) in align(a, b)) {
            if (o == null || f == null) continue
            seen[o] = (seen[o] ?: 0.0) + 1
            // nur echte Korrekturen desselben Worts (ähnlich genug), keine ganz anderen Wörter
            if (o != f && (similar(o, f) >= 0.34 || o.length <= 2)) {
                val m = fixes.getOrPut(o) { HashMap() }
                m[f] = (m[f] ?: 0.0) + 1
            }
        }
        if (vocab.size > MAX_VOCAB) vocab.entries.sortedBy { it.value }.take(vocab.size - MAX_VOCAB).forEach { vocab.remove(it.key) }
        if (fixes.size > MAX_FIXES) fixes.keys.sortedBy { seen[it] ?: 0.0 }.take(fixes.size - MAX_FIXES).forEach { fixes.remove(it) }
    }

    /** Korrektur für ein Wort – nur mit genug Belegen; [alts] = Wörter aus den anderen Vorschlägen von ML Kit. */
    fun fix(word: String, alts: Set<String>): String? {
        val m = fixes[word] ?: return null
        val (best, n) = m.maxByOrNull { it.value }?.toPair() ?: return null
        val p = n / ((seen[word] ?: 0.0) + 1.0)
        val strict = word.length <= 1 || word.any { it.isDigit() }
        val ok = when {
            // (Zählungen verblassen leicht: „2-mal“ ist knapp unter 2)
            // ML Kit hat die Korrektur selbst als Möglichkeit genannt: schon mit wenig Beleg
            best in alts -> n >= 1.4 && p >= 0.5
            strict -> n >= 2.85 && p >= 0.75
            else -> n >= 1.9 && p >= 0.6
        }
        return best.takeIf { ok }
    }

    /**
     * Vorschläge verbessern: nach eigenem Wortschatz neu ordnen (ML-Reihenfolge zählt weiter am meisten), dann im ersten
     * Vorschlag gelernte Korrekturen anwenden. Ergebnis: neue erste Zeile (null = unverändert) und die Liste.
     */
    fun improve(cands: List<String>): Pair<String?, List<String>> {
        if (cands.isEmpty()) return null to cands
        fun score(i: Int, c: String) = -0.6 * i + tokens(c).sumOf { ln(1 + (vocab[it] ?: 0.0)) } * 0.4
        val ranked = cands.withIndex().sortedByDescending { (i, c) -> score(i, c) }.map { it.value }
        val alts = cands.drop(1).flatMap { tokens(it) }.toSet()
        val top = ranked[0]
        val fixed = tokens(top).joinToString(" ") { w -> fix(w, alts) ?: w }
        val first = if (fixed != top) fixed else top
        val list = (listOf(first) + cands).distinct()
        return (if (first != cands[0]) first else null) to list
    }
}

/** Gelerntes auf dem Gerät (Einstellungen → „Gelerntes löschen“). */
object RecogLearn {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("recogLearn", Context.MODE_PRIVATE)
    fun load(ctx: Context) = RecogMemory.fromJson(prefs(ctx).getString("mem", null))
    fun learn(ctx: Context, recognized: String, final: String) {
        if (!prefs(ctx).getBoolean("on", true)) return
        val m = load(ctx); m.learn(recognized, final)
        prefs(ctx).edit().putString("mem", m.toJson()).apply()
    }
    fun improve(ctx: Context, cands: List<String>): Pair<String?, List<String>> =
        if (!prefs(ctx).getBoolean("on", true)) null to cands else load(ctx).improve(cands)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("on", true)
    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("on", on).apply()
    fun clear(ctx: Context) = prefs(ctx).edit().remove("mem").apply()
    /** Wie viele Wörter/Korrekturen gemerkt sind (für die Einstellungen). */
    fun size(ctx: Context) = load(ctx).let { it.vocab.size to it.fixes.values.sumOf { m -> m.size } }
}
