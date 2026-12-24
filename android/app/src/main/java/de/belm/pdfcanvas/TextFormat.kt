package de.belm.pdfcanvas

import android.text.Editable
import android.text.Spanned

// Textfeld-Bearbeitung ohne Oberfläche: Formatierung (fett, kursiv, unter-/durchgestrichen) als Spans im Eingabefeld,
// Listen (Kästchen, Punkt, Pfeil, Nummer) als Zeilenanfang, Tabellen als Zellen mit Tab/Zeilenumbruch.

/** Formatierungs-Bit im Eingabefeld; wächst beim Weitertippen am Ende mit. */
class Fmt(val bit: Int)

/** Eigene Farbe eines Textstücks im Eingabefeld (RGB). */
class FmtColor(val rgb: Int)

object TextFormat {

    /** Bits je Zeichen aus den Bereichen von [TextBox.spans]. */
    fun flags(len: Int, spans: IntArray): IntArray {
        val f = IntArray(len)
        var k = 0
        while (k + 2 < spans.size) {
            for (i in spans[k].coerceAtLeast(0) until spans[k + 1].coerceAtMost(len)) f[i] = f[i] or spans[k + 2]
            k += 3
        }
        return f
    }

    /** Bits je Zeichen zu Bereichen (von, bis, Bits) zusammenfassen. */
    fun ranges(f: IntArray): IntArray {
        val out = ArrayList<Int>()
        var i = 0
        while (i < f.size) {
            if (f[i] == 0) { i++; continue }
            var j = i
            while (j < f.size && f[j] == f[i]) j++
            out.add(i); out.add(j); out.add(f[i])
            i = j
        }
        return out.toIntArray()
    }

    fun flagsOf(e: Spanned): IntArray {
        val f = IntArray(e.length)
        for (s in e.getSpans(0, e.length, Fmt::class.java)) {
            for (i in e.getSpanStart(s).coerceAtLeast(0) until e.getSpanEnd(s).coerceAtMost(e.length)) f[i] = f[i] or s.bit
        }
        for (s in e.getSpans(0, e.length, FmtColor::class.java)) {
            for (i in e.getSpanStart(s).coerceAtLeast(0) until e.getSpanEnd(s).coerceAtMost(e.length)) f[i] = TextLayout.withColor(f[i], s.rgb)
        }
        return f
    }

    fun spansOf(e: Spanned): IntArray = ranges(flagsOf(e))

    /** Bits je Zeichen ins Eingabefeld übernehmen (alte Formatierung ersetzt). */
    fun apply(e: Editable, f: IntArray) {
        for (s in e.getSpans(0, e.length, Fmt::class.java)) e.removeSpan(s)
        for (s in e.getSpans(0, e.length, FmtColor::class.java)) e.removeSpan(s)
        var k = 0
        while (k < f.size) {
            if (f[k] and TextLayout.COLORED == 0) { k++; continue }
            var j = k
            while (j < f.size && f[j] ushr 8 == f[k] ushr 8 && f[j] and TextLayout.COLORED != 0) j++
            e.setSpan(FmtColor(f[k] ushr 8), k, j, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
            k = j
        }
        for (bit in intArrayOf(TextLayout.BOLD, TextLayout.ITALIC, TextLayout.UNDER, TextLayout.STRIKE)) {
            var i = 0
            while (i < f.size) {
                if (f[i] and bit == 0) { i++; continue }
                var j = i
                while (j < f.size && f[j] and bit != 0) j++
                e.setSpan(Fmt(bit), i, j, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
                i = j
            }
        }
    }

    // ---------------------------------------------------------------- Listen

    /** Einrückung (je Stufe vier Leerzeichen) und Listen-Anfang einer Zeile. */
    private val PREFIX = Regex("^( *)(☐ |☑ |• |→ |(\\d+)\\. )")
    const val INDENT = "    "

    /** Art des Listen-Anfangs einer Zeile: "box", "dot", "arrow", "num" oder null. */
    fun listKind(line: String): String? {
        val m = PREFIX.find(line) ?: return null
        return when (m.groupValues[2][0]) {
            '☐', '☑' -> "box"
            '•' -> "dot"
            '→' -> "arrow"
            else -> "num"
        }
    }

    /** Länge von Einrückung + Listen-Anfang. */
    fun prefixLen(line: String) = PREFIX.find(line)?.value?.length ?: 0

    private fun indentOf(line: String) = line.length - line.trimStart(' ').length

    /** Zeilengrenzen: Zeilenumbruch, in Tabellen auch Zellgrenze und Umbruch in der Zelle. */
    private fun edge(c: Char) = c == '\n' || c == '\t' || c == TextLayout.CELL_BREAK

    fun lineStart(s: CharSequence, pos: Int): Int {
        var i = pos.coerceIn(0, s.length)
        while (i > 0 && !edge(s[i - 1])) i--
        return i
    }

    fun lineEnd(s: CharSequence, pos: Int): Int {
        var i = pos.coerceIn(0, s.length)
        while (i < s.length && !edge(s[i])) i++
        return i
    }

    private fun prefixFor(kind: String, prevLine: String?): String = when (kind) {
        "box" -> "☐ "
        "dot" -> "• "
        "arrow" -> "→ "
        else -> "${(prevLine?.let { PREFIX.find(it)?.groupValues?.get(3)?.toIntOrNull() } ?: 0) + 1}. "
    }

    /**
     * Listen-Wahl: Zeile mit dem Cursor bekommt den Anfang [kind]; hat sie ihn schon, fällt er weg; ein anderer wird
     * ersetzt. Die Einrückung bleibt. Gibt die neue Cursorstelle zurück.
     */
    fun toggleList(e: Editable, cursor: Int, kind: String): Int {
        val ls = lineStart(e, cursor)
        val line = e.substring(ls, lineEnd(e, cursor))
        val ind = indentOf(line)
        val old = prefixLen(line).coerceAtLeast(ind)
        val prev = if (ls > 0 && e[ls - 1] != '\t') e.substring(lineStart(e, ls - 1), ls - 1) else null
        val new = " ".repeat(ind) + if (listKind(line) == kind) "" else prefixFor(kind, prev?.takeIf { indentOf(it) == ind })
        e.replace(ls, ls + old, new)
        return (cursor - old + new.length).coerceIn(ls + new.length, e.length)
    }

    /** Zeile mit dem Cursor eine Stufe ein- ([by] = 1) bzw. ausrücken (-1). Gibt die neue Cursorstelle zurück. */
    fun indent(e: Editable, cursor: Int, by: Int): Int {
        val ls = lineStart(e, cursor)
        val line = e.substring(ls, lineEnd(e, cursor))
        if (by > 0) { e.insert(ls, INDENT); return cursor + INDENT.length }
        val n = indentOf(line).coerceAtMost(INDENT.length)
        if (n == 0) return cursor
        e.delete(ls, ls + n)
        return (cursor - n).coerceAtLeast(ls)
    }

    /**
     * Gerade wurde an [at] ein Zeilenumbruch getippt: Liste fortsetzen (nächstes Kästchen, nächste Nummer, gleiche
     * Einrückung) oder – war der Punkt leer – eine Stufe ausrücken bzw. die Liste beenden. Gibt die neue Cursorstelle
     * zurück, null = nichts zu tun.
     */
    fun continueList(e: Editable, at: Int): Int? {
        if (at !in 0 until e.length || (e[at] != '\n' && e[at] != TextLayout.CELL_BREAK)) return null
        val ls = lineStart(e, at)
        val line = e.substring(ls, at)
        val kind = listKind(line) ?: return null
        val ind = indentOf(line)
        // (steht hinter dem Cursor noch etwas, war der Punkt nicht leer: dann kommt nur einer darüber)
        if (line.length == prefixLen(line) && lineEnd(e, at + 1) == at + 1) {
            // leerer Punkt: eingerückt -> eine Stufe zurück, sonst endet die Liste (Zeile bleibt leer)
            e.delete(at, at + 1)
            if (ind > 0) { e.delete(ls, ls + ind.coerceAtMost(INDENT.length)); return lineEnd(e, ls) }
            e.delete(ls, at)
            return ls
        }
        val p = " ".repeat(ind) + prefixFor(kind, line)
        e.insert(at + 1, p)
        return at + 1 + p.length
    }

    /** Kästchen an Stelle [i] (Zeilenanfang) umschalten; null = dort ist keins. */
    fun toggleBox(text: String, i: Int): String? {
        // davor nur Einrückung bis zum Zeilenanfang
        var k = i
        while (k > 0 && text[k - 1] == ' ') k--
        if (k > 0 && !edge(text[k - 1])) return null
        return when (text.getOrNull(i)) {
            TextLayout.BOX_OPEN -> text.substring(0, i) + TextLayout.BOX_DONE + text.substring(i + 1)
            TextLayout.BOX_DONE -> text.substring(0, i) + TextLayout.BOX_OPEN + text.substring(i + 1)
            else -> null
        }
    }

    // ---------------------------------------------------------------- Tabellen

    /** Zelle als Bereich im Text (ohne Trennzeichen). */
    class Cell(val start: Int, val end: Int)

    /** Zeilen und Zellen mit ihren Stellen im Text. */
    fun grid(s: CharSequence): List<List<Cell>> {
        val rows = ArrayList<List<Cell>>()
        var row = ArrayList<Cell>(); var start = 0
        for (i in 0..s.length) {
            val c = if (i < s.length) s[i] else '\n'
            if (c == '\t' || c == '\n') {
                row.add(Cell(start, i)); start = i + 1
                if (c == '\n') { rows.add(row); row = ArrayList() }
            }
        }
        return rows
    }

    /** Zeile und Spalte der Textstelle [pos]. */
    fun cellAt(text: CharSequence, pos: Int): Pair<Int, Int> {
        var r = 0; var c = 0
        for (i in 0 until pos.coerceIn(0, text.length)) when (text[i]) {
            '\n' -> { r++; c = 0 }
            '\t' -> c++
        }
        return r to c
    }

    private fun cols(g: List<List<Cell>>) = g.maxOf { it.size }

    /** Alle Zeilen gleich viele Zellen (fehlende hinten anhängen). */
    private fun square(e: Editable): List<List<Cell>> {
        val g = grid(e)
        val n = cols(g)
        for (r in g.indices.reversed()) if (g[r].size < n) e.insert(g[r].last().end, "\t".repeat(n - g[r].size))
        return grid(e)
    }

    /** Zell- und Zeilengrenzen ohne Formatierung (sonst wüchse z. B. Fett beim Weitertippen in die nächste Zelle). */
    private fun clean(e: Editable) {
        val f = flagsOf(e)
        var dirty = false
        for (i in f.indices) if (f[i] != 0 && (e[i] == '\t' || e[i] == '\n')) { f[i] = 0; dirty = true }
        if (dirty) apply(e, f)
    }

    private fun endOf(e: Editable, r: Int, c: Int): Int {
        clean(e)
        val g = grid(e)
        val row = g[r.coerceIn(0, g.size - 1)]
        return row[c.coerceIn(0, row.size - 1)].end
    }

    private fun newRow(n: Int) = "\t".repeat(n - 1)

    /** Neue Tabelle (Zellen leer); der Cursor gehört in die erste Zelle. */
    fun newTable(cols: Int = 3, rows: Int = 2) = List(rows) { newRow(cols) }.joinToString("\n")

    // Änderungen laufen direkt im Eingabefeld, damit die Formatierung mitwandert. Rückgabe: neue Cursorstelle.

    /** Zur nächsten Zelle (am Ende eine neue Zeile). */
    fun nextCell(e: Editable, pos: Int): Int {
        val g = square(e)
        var (r, c) = cellAt(e, pos)
        c++
        if (c >= g[r].size) { c = 0; r++ }
        if (r >= g.size) e.append("\n" + newRow(cols(g)))
        return endOf(e, r, c)
    }

    /** Leere Zeile unter ([above] = false) bzw. über der Zeile mit dem Cursor. */
    fun addRow(e: Editable, pos: Int, above: Boolean = false): Int {
        val g = square(e)
        val (r, c) = cellAt(e, pos)
        if (above) e.insert(g[r].first().start, newRow(cols(g)) + "\n") else e.insert(g[r].last().end, "\n" + newRow(cols(g)))
        return endOf(e, if (above) r else r + 1, c)
    }

    /** Text neu zusammensetzen: Stücke (von, bis) des alten Texts und neue Zeichen ohne Formatierung, Formatierung bleibt. */
    private fun rebuild(e: Editable, parts: List<Any>) {
        val f = flagsOf(e)
        val sb = StringBuilder(); val nf = ArrayList<Int>()
        for (pt in parts) when (pt) {
            is IntRange -> { sb.append(e, pt.first, pt.last + 1); for (i in pt) nf.add(f[i]) }
            is String -> { sb.append(pt); repeat(pt.length) { nf.add(0) } }
        }
        e.replace(0, e.length, sb.toString())
        apply(e, nf.toIntArray())
    }

    /** Zeile mit dem Cursor eins nach oben ([dir] = -1) bzw. unten (1) – samt Formatierung. */
    fun moveRow(e: Editable, pos: Int, dir: Int): Int {
        val g = square(e)
        val (r, c) = cellAt(e, pos)
        val o = r + dir
        if (o !in g.indices) return pos
        val top = minOf(r, o); val bot = maxOf(r, o)
        val s1 = g[top].first().start; val e1 = g[top].last().end
        val s2 = g[bot].first().start; val e2 = g[bot].last().end
        rebuild(e, listOf(0 until s1, s2 until e2, "\n", s1 until e1, e2 until e.length))
        return endOf(e, o, c)
    }

    /** Spalte mit dem Cursor eins nach links ([dir] = -1) bzw. rechts (1) – samt Formatierung. */
    fun moveColumn(e: Editable, pos: Int, dir: Int): Int {
        val g = square(e)
        val (r, c) = cellAt(e, pos)
        val o = c + dir
        if (o !in 0 until cols(g)) return pos
        val lo = minOf(c, o); val hi = maxOf(c, o)
        val parts = ArrayList<Any>()
        var at = 0
        for (row in g) {
            val a = row[lo]; val b = row[hi]
            parts.add(at until a.start); parts.add(b.start until b.end); parts.add("\t"); parts.add(a.start until a.end)
            at = b.end
        }
        parts.add(at until e.length)
        rebuild(e, parts)
        return endOf(e, r, o)
    }

    fun removeRow(e: Editable, pos: Int): Int {
        val g = square(e)
        if (g.size <= 1) return pos
        val (r, c) = cellAt(e, pos)
        if (r < g.size - 1) e.delete(g[r].first().start, g[r + 1].first().start)
        else e.delete(g[r - 1].last().end, g[r].last().end)
        return endOf(e, r.coerceAtMost(g.size - 2), c)
    }

    /** Leere Spalte rechts ([left] = false) bzw. links der Spalte mit dem Cursor. */
    fun addColumn(e: Editable, pos: Int, left: Boolean = false): Int {
        val g = square(e)
        val (r, c) = cellAt(e, pos)
        for (row in g.reversed()) if (left) e.insert(row[c].start, "\t") else e.insert(row[c].end, "\t")
        return endOf(e, r, if (left) c else c + 1)
    }

    fun removeColumn(e: Editable, pos: Int): Int {
        val g = square(e)
        if (cols(g) <= 1) return pos
        val (r, c) = cellAt(e, pos)
        for (row in g.reversed()) {
            val cell = row[c]
            if (c < row.size - 1) e.delete(cell.start, cell.end + 1) else e.delete(cell.start - 1, cell.end)
        }
        return endOf(e, r, c.coerceAtMost(cols(g) - 1))
    }
}
