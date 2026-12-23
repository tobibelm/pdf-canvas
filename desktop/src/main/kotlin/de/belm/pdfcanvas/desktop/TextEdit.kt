package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.TextBox
import de.belm.pdfcanvas.TextKind

/**
 * Ein Textfeld, das gerade am PC getippt wird. Der Text wird erst beim Abschließen als (unveränderliches) [TextBox]
 * in die Seite gesetzt – wie in der App. Formatierung (fett, Farbe …) wandert beim Tippen mit: Bits je Zeichen.
 * [index]: Stelle in PageInk.texts (-1 = neues Feld).
 */
class TextEdit(val pageId: Int, val index: Int, var x: Float, var y: Float, val base: TextBox?, var kind: TextKind, var size: Float, var color: Int) {
    val sb = StringBuilder(base?.text ?: "")
    /** Formatierungs-Bits je Zeichen (wie TextFormat.flags). */
    private var bits = IntArray(sb.length).also { f ->
        val sp = base?.spans ?: return@also
        var k = 0
        while (k + 2 < sp.size) { for (i in sp[k].coerceAtLeast(0) until sp[k + 1].coerceAtMost(f.size)) f[i] = f[i] or sp[k + 2]; k += 3 }
    }
    var caret = sb.length

    fun insert(s: String) {
        val inherit = if (caret > 0 && caret - 1 < bits.size) bits[caret - 1] else 0
        sb.insert(caret, s)
        bits = bits.copyOfRange(0, caret) + IntArray(s.length) { inherit } + bits.copyOfRange(caret, bits.size)
        caret += s.length
    }

    fun delete(from: Int, to: Int) {
        val a = from.coerceIn(0, sb.length); val b = to.coerceIn(a, sb.length)
        if (a == b) return
        sb.delete(a, b)
        bits = bits.copyOfRange(0, a) + bits.copyOfRange(b, bits.size)
        caret = a
    }

    /** Stelle ein Zeichen weiter links/rechts; Emoji bestehen aus zwei Hälften und bleiben zusammen. */
    fun left(): Int = if (caret == 0) 0 else Character.offsetByCodePoints(sb, caret, -1)
    fun right(): Int = if (caret == sb.length) caret else Character.offsetByCodePoints(sb, caret, 1)
    fun backspace() = delete(left(), caret)
    fun del() = delete(caret, right())
    fun lineStart(): Int { var i = caret; while (i > 0 && sb[i - 1] != '\n') i--; return i }
    fun lineEnd(): Int { var i = caret; while (i < sb.length && sb[i] != '\n') i++; return i }

    /** Bits zu Bereichen (von, bis, Bits) wie TextFormat.ranges. */
    private fun spans(): IntArray {
        val out = ArrayList<Int>()
        var i = 0
        while (i < bits.size) {
            if (bits[i] == 0) { i++; continue }
            var j = i
            while (j < bits.size && bits[j] == bits[i]) j++
            out.add(i); out.add(j); out.add(bits[i]); i = j
        }
        return out.toIntArray()
    }

    /** Aktueller Stand als Textfeld (beim Zeichnen und beim Abschließen). Tabellen-Stil, Breite, Schrift bleiben. */
    fun box(text: String = sb.toString()): TextBox {
        val b = base
        return TextBox(x, y, size, color, text, kind, b?.lang ?: "", if (text == sb.toString()) spans() else TextBox.NO_SPANS,
            b?.table, b?.wrapW ?: 0f, b?.font ?: "")
    }

    /** Lage der Schreibmarke an Stelle [i]: (x, Grundlinie, Schriftgröße) relativ zum Feld – über das Layout der App selbst. */
    fun caretAt(i: Int): Triple<Float, Float, Float> {
        val p0 = box(sb.substring(0, i) + ZW)
        // Notiz: getippt wird der Text neben dem Symbol
        val probe = if (kind == TextKind.NOTE) p0.noteBody() else p0
        val r = probe.layout().runs.lastOrNull() ?: return Triple(probe.x - x, size, size)
        return Triple(probe.x - x + r.x + de.belm.pdfcanvas.TextLayout.measure(r.text.removeSuffix(ZW), r.size, r.mono), r.y, r.size)
    }

    /** So wie es beim Tippen gezeigt wird (Notiz: Text neben dem Symbol). */
    fun shown(): TextBox = box().let { if (kind == TextKind.NOTE) it.noteBody() else it }

    private companion object { const val ZW = "​" }

    /** Stelle im Text, die einem Klick bei (px, py) relativ zum Feld am nächsten liegt. */
    fun indexAt(px: Float, py: Float): Int {
        var best = sb.length; var bd = Float.MAX_VALUE
        for (i in 0..sb.length) {
            val (cx, cy, cs) = caretAt(i)
            val dy = if (py < cy - cs * 0.9f) cy - cs * 0.9f - py else if (py > cy + cs * 0.3f) py - cy - cs * 0.3f else 0f
            val d = dy * dy * 16 + (cx - px) * (cx - px)
            if (d < bd) { bd = d; best = i }
        }
        return best
    }
}
