package de.belm.pdfcanvas.desktop

import android.graphics.RectF
import de.belm.pdfcanvas.TextBox
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.TextLayout

/**
 * Ein Textfeld, das gerade am PC getippt wird. Der Text wird erst beim Abschließen als (unveränderliches) [TextBox]
 * in die Seite gesetzt – wie in der App. Formatierung (fett, Farbe …) wandert beim Tippen mit: Bits je Zeichen.
 * [index]: Stelle in PageInk.texts (-1 = neues Feld). [wrapW]: Breite, ab der Text umbricht (0 = Zeile läuft weiter).
 */
class TextEdit(val pageId: Int, val index: Int, var x: Float, var y: Float, val base: TextBox?, var kind: TextKind, var size: Float, var color: Int, var wrapW: Float = base?.wrapW ?: 0f) {
    val sb = StringBuilder(base?.text ?: "")
    /** Formatierungs-Bits je Zeichen (wie TextFormat.flags). */
    private var bits = IntArray(sb.length).also { f ->
        val sp = base?.spans ?: return@also
        var k = 0
        while (k + 2 < sp.size) { for (i in sp[k].coerceAtLeast(0) until sp[k + 1].coerceAtMost(f.size)) f[i] = f[i] or sp[k + 2]; k += 3 }
    }
    var caret = sb.length
    /** Seite samt Rand: der aufgeklappte Text einer Notiz bleibt darauf. */
    var page = RectF(0f, 0f, 1e5f, 1e5f)

    fun insert(s: String) {
        // (Tabelle: am Anfang einer Zelle gilt nicht die Formatierung der Zelle davor)
        val inherit = if (caret > 0 && caret - 1 < bits.size && !(kind == TextKind.TABLE && sb[caret - 1] in SEP)) bits[caret - 1] else 0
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
    /** Pos1/Ende und hoch/runter ([dir] = -1/1), siehe TextLayout. */
    fun lineEdge(dir: Int): Int = TextLayout.lineEdge(shown(), caret, dir, places())
    fun lineStep(dir: Int): Int = TextLayout.lineStep(shown(), caret, dir, places())
    /** Stelle im Text, die einem Klick bei (px, py) relativ zum Feld am nächsten liegt. */
    fun indexAt(px: Float, py: Float): Int = TextLayout.indexAt(shown(), px, py, places())
    private fun places(): (Int) -> Pair<Float, Float> { val all = carets(); return { i -> caretAt(i, all).let { it.first to it.second } } }

    /** Nichts, was eine Notiz wäre. Eine leere Tabelle ist schon eine: ihre Zellen zeichnet man oft erst voll. */
    val blank get() = if (kind == TextKind.TABLE) sb.isEmpty() else sb.isBlank()

    /** Tabelle: ans Ende der nächsten ([dir] = 1) oder vorigen Zelle, nach der letzten in eine neue Zeile (wie TextFormat.nextCell der App). */
    fun cell(dir: Int) {
        val ends = sb.indices.filter { sb[it] in SEP } + sb.length
        val k = ends.indexOfFirst { it >= caret } + dir
        if (k in ends.indices) { caret = ends[k]; return }
        if (k < 0) return
        val at = sb.length
        caret = at; insert("\n" + "\t".repeat(sb.split('\n').maxOf { r -> r.count { it == '\t' } })); caret = at + 1
    }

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

    /** Aktueller Stand als Textfeld (beim Zeichnen und beim Abschließen). Tabellen-Stil und Schrift bleiben. */
    fun box(text: String = sb.toString()): TextBox {
        val b = base
        return TextBox(x, y, size, color, text, kind, b?.lang ?: "", if (text == sb.toString()) spans() else TextBox.NO_SPANS,
            b?.table, if (kind == TextKind.TEXT) wrapW else 0f, b?.font ?: de.belm.pdfcanvas.FontLib.SANS)
    }

    /** Lage der Schreibmarke an Stelle [i]: (x, Grundlinie, Schriftgröße) relativ zum Feld – über das Layout der App selbst. */
    fun caretAt(i: Int): Triple<Float, Float, Float> = caretAt(i, carets())

    /** Stellen aller Zeichen im ganzen Feld: ein Stück davon hätte andere Spaltenbreiten und Umbrüche. Null = Art ohne solche Angaben. */
    private fun carets() = shown().let { b -> b.layout().carets?.let { b to it } }

    private fun caretAt(i: Int, all: Pair<TextBox, FloatArray>?): Triple<Float, Float, Float> {
        all?.let { (b, c) -> return Triple(b.x - x + c[2 * i], b.y - y + c[2 * i + 1], b.size) }
        val probe = box(sb.substring(0, i) + ZW)
        val r = probe.layout().runs.lastOrNull() ?: return Triple(probe.x - x, size, size)
        return Triple(probe.x - x + r.x + TextLayout.measure(r.text.removeSuffix(ZW), r.size, r.mono), r.y, r.size)
    }

    /** So wie es beim Tippen gezeigt wird (Notiz: Text neben dem Symbol). */
    fun shown(): TextBox = box().let { if (kind == TextKind.NOTE) it.noteBody(page) else it }

    /** Fläche des offenen Felds (Notiz: Symbol und Text). */
    fun frame(): RectF = shown().let { s ->
        val l = s.layout()
        RectF(s.x, s.y, s.x + maxOf(l.width, size), s.y + maxOf(l.height, size * 1.25f)).also { if (kind == TextKind.NOTE) it.union(box().bounds()) }
    }

    private companion object { const val ZW = "​"; const val SEP = "\t\n" }
}
