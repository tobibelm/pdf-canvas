package de.belm.pdfcanvas

import org.json.JSONArray
import org.json.JSONObject

/**
 * Schneller JSON-Leser für die Notiz-Dateien. org.json braucht für volle Seiten (Hunderttausende Zahlen)
 * mehrere Sekunden; dieser liest direkt aus dem String und legt Punkt-Listen („p“) gleich als FloatArray ab
 * (siehe [Stroke.fromJson]). Ergebnis sonst wie bei org.json: JSONObject/JSONArray.
 */
class FastJson private constructor(private val s: String) {
    private var i = 0
    /** Nur der äußerste Leser verteilt die Seiten auf mehrere Kerne. */
    private var root = true

    companion object {
        fun parseObject(text: String): JSONObject {
            val p = FastJson(text)
            p.ws()
            val v = p.value(null)
            return v as? JSONObject ?: throw IllegalArgumentException(L.t("kein JSON-Objekt"))
        }
    }

    private fun ws() { while (i < s.length && s[i] <= ' ') i++ }

    private fun fail(): Nothing = throw IllegalArgumentException(L.t("JSON-Fehler bei {0}", i))

    private fun value(key: String?): Any? {
        ws()
        if (i >= s.length) fail()
        return when (val c = s[i]) {
            '{' -> obj()
            '[' -> if (key == "p") numbers() ?: arr() else arr()
            '"' -> str()
            't' -> { expect("true"); true }
            'f' -> { expect("false"); false }
            'n' -> { expect("null"); JSONObject.NULL }
            else -> if (c == '-' || c in '0'..'9') num() else fail()
        }
    }

    private fun expect(w: String) { if (!s.startsWith(w, i)) fail(); i += w.length }

    private fun obj(): JSONObject {
        val o = JSONObject()
        val outer = root
        root = false
        i++ // {
        ws()
        if (i < s.length && s[i] == '}') { i++; return o }
        while (true) {
            ws()
            if (i >= s.length || s[i] != '"') fail()
            val k = str()
            ws()
            if (i >= s.length || s[i] != ':') fail()
            i++
            ws()
            o.put(k, if (outer && k == "pages" && i < s.length && s[i] == '{') pages() else value(k))
            ws()
            if (i >= s.length) fail()
            when (s[i]) { ',' -> i++; '}' -> { i++; return o }; else -> fail() }
        }
    }

    /**
     * Die Seiten („pages“) machen fast die ganze Datei aus: erst nur die Grenzen jeder Seite suchen,
     * dann die Seiten auf mehreren Kernen gleichzeitig lesen.
     */
    private fun pages(): JSONObject {
        val o = JSONObject()
        i++ // {
        ws()
        if (i < s.length && s[i] == '}') { i++; return o }
        val keys = ArrayList<String>()
        val from = ArrayList<Int>()
        while (true) {
            ws()
            if (i >= s.length || s[i] != '"') fail()
            keys.add(str())
            ws()
            if (i >= s.length || s[i] != ':') fail()
            i++
            ws()
            from.add(i)
            skip()
            ws()
            if (i >= s.length) fail()
            if (s[i] == ',') i++ else if (s[i] == '}') { i++; break } else fail()
        }
        val n = keys.size
        val vals = arrayOfNulls<Any>(n)
        val next = java.util.concurrent.atomic.AtomicInteger()
        val error = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val work = Runnable {
            try {
                while (error.get() == null) {
                    val k = next.getAndIncrement()
                    if (k >= n) break
                    val p = FastJson(s)
                    p.root = false
                    p.i = from[k]
                    vals[k] = p.value(null)
                }
            } catch (t: Throwable) { error.compareAndSet(null, t) }
        }
        val extra = if (s.length < 200_000) 0 else (minOf(Runtime.getRuntime().availableProcessors(), 4, n) - 1).coerceAtLeast(0)
        val threads = List(extra) { Thread(work, "ink-parse-$it").apply { start() } }
        work.run()
        threads.forEach { it.join() }
        error.get()?.let { throw IllegalArgumentException(L.t("JSON-Fehler in einer Seite"), it) }
        for (k in 0 until n) o.put(keys[k], vals[k])
        return o
    }

    /** Einen Wert überspringen, ohne ihn zu lesen. */
    private fun skip() {
        if (i >= s.length) fail()
        if (s[i] != '{' && s[i] != '[') { value(null); return }
        var depth = 0
        while (i < s.length) {
            when (s[i++]) {
                '{', '[' -> depth++
                '}', ']' -> if (--depth == 0) return
                '"' -> {
                    while (true) {
                        if (i >= s.length) fail()
                        val c = s[i++]
                        if (c == '"') break
                        if (c == '\\') i++
                    }
                }
            }
        }
        fail()
    }

    private fun arr(): JSONArray {
        val a = JSONArray()
        i++ // [
        ws()
        if (i < s.length && s[i] == ']') { i++; return a }
        while (true) {
            a.put(value(null))
            ws()
            if (i >= s.length) fail()
            when (s[i]) { ',' -> i++; ']' -> { i++; return a }; else -> fail() }
        }
    }

    /** Reine Zahlenliste direkt als FloatArray; null (und Position zurück), falls etwas anderes darin steht. */
    private fun numbers(): FloatArray? {
        val start = i
        i++ // [
        var out = FloatArray(96)
        var n = 0
        ws()
        if (i < s.length && s[i] == ']') { i++; return FloatArray(0) }
        while (true) {
            ws()
            if (i >= s.length) fail()
            val c = s[i]
            if (!(c == '-' || c in '0'..'9')) { i = start; return null }
            if (n == out.size) out = out.copyOf(n * 2)
            out[n++] = num().toFloat()
            ws()
            if (i >= s.length) fail()
            when (s[i]) { ',' -> i++; ']' -> { i++; return out.copyOf(n) }; else -> fail() }
        }
    }

    private fun num(): Double {
        val start = i
        var neg = false
        if (s[i] == '-') { neg = true; i++ }
        var mant = 0L
        var digits = 0
        var scaleDiv = 0
        while (i < s.length && s[i] in '0'..'9') { mant = mant * 10 + (s[i] - '0'); i++; digits++ }
        if (i < s.length && s[i] == '.') {
            i++
            while (i < s.length && s[i] in '0'..'9') { mant = mant * 10 + (s[i] - '0'); i++; digits++; scaleDiv++ }
        }
        if (i < s.length && (s[i] == 'e' || s[i] == 'E') || digits > 17) {
            // selten: Exponent oder sehr lange Zahl – genau über den Standard-Parser
            while (i < s.length && (s[i] in '0'..'9' || s[i] in ".eE+-")) i++
            return s.substring(start, i).toDouble()
        }
        if (digits == 0) fail()
        var v = mant.toDouble()
        if (scaleDiv > 0) v /= POW10[scaleDiv.coerceAtMost(POW10.size - 1)]
        return if (neg) -v else v
    }

    private fun str(): String {
        i++ // "
        // fast immer ohne Escape: direkt ausschneiden
        val start = i
        while (i < s.length) {
            val c = s[i]
            if (c == '"') return s.substring(start, i++)
            if (c == '\\') break
            i++
        }
        val sb = StringBuilder().append(s, start, i)
        while (true) {
            if (i >= s.length) fail()
            val c = s[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= s.length) fail()
                    when (val e = s[i++]) {
                        '"', '\\', '/' -> sb.append(e)
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t')
                        'u' -> { if (i + 4 > s.length) fail(); sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> fail()
                    }
                }
                else -> sb.append(c)
            }
        }
    }
}

private val POW10 = DoubleArray(19) { var p = 1.0; repeat(it) { p *= 10.0 }; p }
