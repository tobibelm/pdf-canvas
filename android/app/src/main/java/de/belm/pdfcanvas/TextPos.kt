package de.belm.pdfcanvas

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Rechteck (x0, y0, x1, y1) des Zeichens [t], wie die Seite angezeigt wird: Textrichtung und /Rotate der Seite eingerechnet.
 * Die DirAdj-Werte von PDFBox gelten nur in Leserichtung – bei quer stehendem Text lägen sie neben der Schrift.
 * [up]/[down]: Höhe über und unter der Grundlinie; [from]..[to]: Anteil der Breite (Ligaturen).
 */
internal fun displayRect(t: TextPosition, up: Float, down: Float, from: Float = 0f, to: Float = 1f): FloatArray? {
    val m = t.textMatrix
    val n = hypot(m.scaleX, m.shearY).takeIf { it > 0f } ?: return null
    val ux = m.scaleX / n; val uy = m.shearY / n   // Schreibrichtung; (-uy, ux) zeigt nach oben
    val r = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
    for (a in floatArrayOf(from * t.widthDirAdj, to * t.widthDirAdj)) for (b in floatArrayOf(-down, up)) {
        val x = m.translateX + ux * a - uy * b; val y = m.translateY + uy * a + ux * b
        val (dx, dy) = when (t.rotation.toInt()) { 90 -> y to x; 180 -> t.pageWidth - x to y; 270 -> t.pageHeight - y to t.pageWidth - x; else -> x to t.pageHeight - y }
        r[0] = min(r[0], dx); r[1] = min(r[1], dy); r[2] = max(r[2], dx); r[3] = max(r[3], dy)
    }
    return r
}

/** Ein Zeichen auf der Seite mit seinem Kasten (pt, wie angezeigt). */
class CharBox(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val ch: Char)

/** Der Text der Originalseite [src] (ab 0), Zeichen für Zeichen; zwischen zwei Wörtern steht ein Leerzeichen. */
internal fun pageText(doc: PDDocument, src: Int): List<CharBox> {
    val out = ArrayList<CharBox>()
    val strip = object : PDFTextStripper() {
        override fun writeString(text: String?, positions: MutableList<TextPosition>?) {
            positions ?: return
            // Wortgrenze als Leerzeichen-Kasten am Ende des vorigen Zeichens
            out.lastOrNull()?.let { l -> out.add(CharBox(l.x1, l.y0, l.x1 + 0.1f, l.y1, ' ')) }
            for (tp in positions) {
                val h = max(tp.heightDir, tp.fontSizeInPt * 0.7f)
                val s = tp.unicode ?: continue
                s.forEachIndexed { k, ch ->
                    val r = displayRect(tp, h * 1.05f, h * 0.28f, k / s.length.toFloat(), (k + 1) / s.length.toFloat()) ?: return@forEachIndexed
                    out.add(CharBox(r[0], r[1], r[2], r[3], ch))
                }
            }
        }
    }
    strip.sortByPosition = true
    strip.startPage = src + 1; strip.endPage = src + 1
    strip.getText(doc)
    return out
}

/**
 * Einheitliche Zeichen für die Suche (NFKC): µ (U+00B5) = μ (U+03BC), Ω (U+2126) = Ω (U+03A9), Ligaturen ﬁ/ﬂ aus LaTeX-PDFs,
 * geschütztes Leerzeichen, ä als ein Zeichen. Gilt für Seitentext und Suchbegriff.
 */
internal fun searchFold(t: String): String = java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFKC)

/** Trennstrich am Zeilenende („elektri- sche“), nicht bei „Vor- und Nachteile“. */
internal val HYPHEN = Regex("(?<=\\p{Ll})- (?!(und|oder|bzw)\\b)(?=\\p{Ll})")

/** Der Seitentext [c], wie gesucht wird: klein, einheitliche Zeichen, ein Leerzeichen, ohne Trennstriche am Zeilenende – wie im Textindex (DocIndex). */
internal class SearchText(c: List<CharBox>) {
    private val low = StringBuilder()
    /** Zu jedem Zeichen von [low] seine Stelle in der Seite. */
    private val at = ArrayList<Int>()

    init {
        val text = StringBuilder(); val from = ArrayList<Int>()
        var i = 0
        while (i < c.size) {
            // ein Zeichen aus mehreren Teilen (a + Trema, Formelbuchstaben) bleibt beisammen
            var j = i + 1
            while (j < c.size && (c[j].ch.isLowSurrogate() || c[j].ch.category == CharCategory.NON_SPACING_MARK)) j++
            for (x in searchFold(String(CharArray(j - i) { c[i + it].ch }))) {
                if (x.isWhitespace() && (text.isEmpty() || text.last() == ' ')) continue
                text.append(if (x.isWhitespace()) ' ' else x); from.add(i)
            }
            i = j
        }
        for (m in HYPHEN.findAll(text).toList().asReversed()) { text.delete(m.range.first, m.range.last + 1); from.subList(m.range.first, m.range.last + 1).clear() }
        // klein je Zeichen: aus „İ“ werden zwei
        for (k in text.indices) for (x in text[k].lowercase()) { low.append(x); at.add(from[k]) }
    }

    /** Fundstellen von [q] (nicht leer; einheitliche Zeichen, klein) in der Seite. Steht die Wortfolge so nicht da: jedes Wort für sich, das längste zuerst. */
    fun find(q: String): List<List<IntRange>> {
        fun all(w: String) = generateSequence(low.indexOf(w)) { low.indexOf(w, it + w.length) }.takeWhile { it >= 0 }.map { at[it]..at[it + w.length - 1] }.toList()
        return all(q).let { if (it.isNotEmpty()) listOf(it) else q.split(' ').filter(String::isNotEmpty).sortedByDescending { w -> w.length }.map(::all) }
    }
}

/** Die Zeichen dieses getippten Felds, wo sie auf der Seite stehen. */
internal fun TextBox.charBoxes(): List<CharBox> = TextLayout.withFont(this) {
    val out = ArrayList<CharBox>(); val runs = layout().runs
    for ((n, r) in runs.withIndex()) {
        // Leerzeichen fallen nur am Rand der Zeile weg, nicht an jedem Wechsel der Formatierung
        val first = runs.getOrNull(n - 1)?.y != r.y; val last = runs.getOrNull(n + 1)?.y != r.y
        val base = y + r.y; val x = x + r.x
        // Breite je Zeichen aus den Teilstücken (berücksichtigt Abstände zwischen den Buchstaben)
        var before = 0f
        for (i in r.text.indices) {
            val upto = TextLayout.reach(r, i + 1); val c = r.text[i]
            if (!c.isWhitespace() || !(first && i == 0) && !(last && i == r.text.length - 1)) out.add(CharBox(x + before, base - r.size * 0.92f, x + upto, base + r.size * 0.28f, c))
            before = upto
        }
    }
    out
}

/** Stehen [p] und [q] in einer quer laufenden Zeile (gedrehte Seite) untereinander? Dort sind Zeichen breiter als hoch. */
internal fun stacked(p: CharBox, q: CharBox) = abs(q.y0 + q.y1 - p.y0 - p.y1) > abs(q.x0 + q.x1 - p.x0 - p.x1) &&
    p.x1 - p.x0 > p.y1 - p.y0 && q.x1 - q.x0 > q.y1 - q.y0

/** Läuft der Text lo..hi senkrecht über die Seite? */
private fun sideways(c: List<CharBox>, lo: Int, hi: Int): Boolean {
    var v = 0
    for (i in lo until hi) if (!c[i].ch.isWhitespace() && !c[i + 1].ch.isWhitespace()) v += if (stacked(c[i], c[i + 1])) 1 else -1
    return v > 0
}

/**
 * Ende einer Markierung beim Ziehen: [nearest] ist das nächste Zeichen zum Zeiger (x, y), [was] das bisherige Ende. Neben dem Text, aber
 * noch in der Höhe der bisherigen Zeile, bleibt es in ihr – sonst spränge es hinter einer kurzen Zeile in die längere darunter.
 * [group]: Bereich eines Zeichens (Text der PDF oder ein getipptes Feld).
 */
internal fun markEnd(c: List<CharBox>, was: Int, nearest: Int, x: Float, y: Float, group: (Int) -> Int = { 0 }): Int {
    val n = c.getOrNull(nearest) ?: return nearest
    val r = c.getOrNull(was) ?: return nearest
    if (x in n.x0..n.x1 && y in n.y0..n.y1 || y !in r.y0..r.y1) return nearest
    fun line(k: Int) = k in c.indices && group(k) == group(was) && abs(c[k].y0 + c[k].y1 - r.y0 - r.y1) < r.y1 - r.y0
    var a = was; while (line(a - 1)) a--
    var b = was; while (line(b + 1)) b++
    return (b downTo a).firstOrNull { c[it].x0 <= x } ?: a
}

/** Leerzeichen am Anfang und Ende abschneiden – eine Markierung beginnt und endet nie mit einem Leerzeichen. */
internal fun trimWs(c: List<CharBox>, lo0: Int, hi0: Int): Pair<Int, Int> {
    var lo = lo0; var hi = hi0
    while (lo < hi && c[lo].ch.isWhitespace()) lo++
    while (hi > lo && c[hi].ch.isWhitespace()) hi--
    return lo to hi
}

/** Zeichen lo..hi zu Rechtecken pro Zeile zusammenfassen. */
internal fun markRects(chars: List<CharBox>, lo: Int, hi: Int): FloatArray {
    val out = ArrayList<Float>()
    val vert = sideways(chars, lo, hi)
    var x0 = 0f; var y0 = 0f; var x1 = 0f; var y1 = 0f; var open = false
    for (i in lo..hi) {
        val c = chars[i]
        // gleiche Zeile und kein großer Sprung (sonst z. B. Beschriftung in einer Grafik daneben: eigenes Rechteck)
        val same = if (vert) abs((c.x0 + c.x1) / 2 - (x0 + x1) / 2) < (x1 - x0) * 0.5f && max(c.y0 - y1, y0 - c.y1) < (x1 - x0) * 1.5f
            else abs((c.y0 + c.y1) / 2 - (y0 + y1) / 2) < (y1 - y0) * 0.5f && c.x0 >= x0 - 2f && c.x0 - x1 < (y1 - y0) * 1.5f
        if (open && same) {
            x0 = min(x0, c.x0); x1 = max(x1, c.x1); y0 = min(y0, c.y0); y1 = max(y1, c.y1)
        } else {
            if (open) { out.add(x0); out.add(y0); out.add(x1); out.add(y1) }
            open = false
            // Einrückung am Zeilenanfang gehört nicht zur Markierung
            if (c.ch.isWhitespace()) continue
            x0 = c.x0; y0 = c.y0; x1 = c.x1; y1 = c.y1; open = true
        }
    }
    if (open) { out.add(x0); out.add(y0); out.add(x1); out.add(y1) }
    return out.toFloatArray()
}

/** Text der Zeichen lo..hi; zwischen zwei Zeilen oder Tabellenzellen steht ein Leerzeichen. */
internal fun textOf(c: List<CharBox>, lo: Int, hi: Int): String {
    val vert = sideways(c, lo, hi)
    val sb = StringBuilder()
    for (k in lo..hi) {
        val ch = c[k]
        if (k > lo) {
            val prev = c[k - 1]
            // h = Zeilenhöhe; Abstand quer dazu (andere Zeile) und in der Zeile (nächste Zelle)
            val h = if (vert) prev.x1 - prev.x0 else prev.y1 - prev.y0
            val across = abs(if (vert) ch.x0 + ch.x1 - prev.x0 - prev.x1 else ch.y0 + ch.y1 - prev.y0 - prev.y1) / 2
            val along = if (vert) max(ch.y0 - prev.y1, prev.y0 - ch.y1) else ch.x0 - prev.x1
            if ((across > h * 0.5f || along > h * 0.4f) && !prev.ch.isWhitespace() && !ch.ch.isWhitespace()) sb.append(' ')
        }
        sb.append(ch.ch)
    }
    return sb.toString().trim()
}

/** Wort um Zeichen [i]: Buchstaben, Ziffern, „-“ und „'“ in derselben Zeile und demselben Bereich (PDF-Text bzw. Textfeld). */
internal fun wordRange(chars: List<CharBox>, groups: IntArray, i: Int): IntRange {
    if (i !in chars.indices) return i..i
    fun word(k: Int) = chars[k].ch.isLetterOrDigit() || chars[k].ch == '-' || chars[k].ch == '\''
    fun joined(a: Int, b: Int): Boolean {
        val x = chars[a]; val y = chars[b]
        if (groups.getOrElse(a) { -1 } != groups.getOrElse(b) { -1 }) return false
        if (stacked(x, y)) return abs(x.x0 + x.x1 - y.x0 - y.x1) < x.x1 - x.x0 && max(y.y0 - x.y1, x.y0 - y.y1) < (x.x1 - x.x0) * 0.25f
        val h = max(x.y1 - x.y0, 1f)
        return abs((x.y0 + x.y1) / 2 - (y.y0 + y.y1) / 2) < h * 0.5f && y.x0 >= x.x0 - 1f && y.x0 - x.x1 < h * 0.25f
    }
    if (!word(i)) return i..i
    var a = i; var b = i
    while (a > 0 && word(a - 1) && joined(a - 1, a)) a--
    while (b < chars.size - 1 && word(b + 1) && joined(b, b + 1)) b++
    return a..b
}
