package de.belm.pdfcanvas

import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Editor-Zustand. Das PDF ist Ausgabe, nicht Speicherformat (docs/01-KONZEPT.md §2).
 *
 * Koordinaten: PDF-Punkte (1/72"), bezogen auf die Seite **wie angezeigt**
 * (Rotation schon angewendet), Ursprung oben links, y nach unten.
 * Der Export rechnet das per `cm`-Matrix in den PDF-User-Space um.
 */

enum class Tool(val key: String) {
    NONE("none"), PEN("pen"), MARKER("marker"), HILITE("hilite"), UNDERLINE("underline"), ERASER("eraser"), LASSO("lasso"), SHAPE("shape"), TEXT("text"), TAPE("tape");

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: PEN
    }
}

enum class Shape(val key: String, val label: String, val circuit: Boolean = false) {
    LINE("line", "Linie"), ARROW("arrow", "Pfeil"), RECT("rect", "Rechteck"), ELLIPSE("ellipse", "Ellipse"),
    AXES("axes", "Achsen"), AXES4("axes4", "Kreuz"),
    WIRE("wire", "Leitung", true), RESISTOR("r", "Widerstand", true), CAPACITOR("c", "Kondensator", true),
    INDUCTOR("l", "Spule", true), DIODE("d", "Diode", true), VSOURCE("u", "U-Quelle", true),
    ISOURCE("i", "I-Quelle", true), GROUND("gnd", "Masse", true), NODE("node", "Knoten", true);

    /** Geschlossene Form: kann eine Füllfarbe haben. */
    val closed get() = this == RECT || this == ELLIPSE

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: LINE
    }
}

/** Strichglättung (Einstellungen → Schreiben): 0 aus, 1 leicht, 2 normal, 3 stark. */
object Smoothing {
    @Volatile var level = 2
    fun passes(): Pair<Int, Int> = when (level) { 0 -> 0 to 0; 1 -> 1 to 2; 3 -> 4 to 6; else -> 2 to 4 }
}

/**
 * Ein Strich. [pts] = x, y, Breite (pt) je Punkt — Druck steckt schon in der Breite.
 * Formen und Schaltzeichen sind auch Striche (Polylinien) mit konstanter Breite: dadurch
 * funktionieren Radierer, Lasso und Export ohne Sonderfälle.
 * Ein Punkt mit Breite 0 ist ein „Stift heben“ (Trenner zwischen Teilpfaden).
 */
/**
 * Neues Feld unter schon vorhandene ([others]) setzen, wenn es sie überdecken würde – sonst lägen zwei Rechner-Ergebnisse genau aufeinander.
 * Reicht der Platz bis [bottom] nicht: lieber überlappend an der alten Stelle als außerhalb der Seite.
 */
fun freeSpot(t0: TextBox, others: List<android.graphics.RectF>, bottom: Float): TextBox {
    var t = t0
    repeat(others.size + 1) {
        val b = t.bounds()
        val hit = others.firstOrNull { it.left < b.right && it.right > b.left && it.top < b.bottom && it.bottom > b.top } ?: return if (b.bottom <= bottom) t else t0
        t = t.translated(0f, hit.bottom - b.top + 4f)
    }
    return t0
}

/** Feld ganz auf die Fläche [e] holen; ist es größer, steht wenigstens sein Anfang darauf. */
fun TextBox.inside(e: RectF): TextBox {
    val b = bounds()
    return translated(min(0f, e.right - b.right).coerceAtLeast(e.left - b.left), min(0f, e.bottom - b.bottom).coerceAtLeast(e.top - b.top))
}

/** Markierungen, die ganz in einem der Textfelder [texts] liegen (die gehören zu deren Text). */
internal fun highlightsIn(pg: PageInk, texts: List<TextBox>): List<Highlight> {
    if (texts.isEmpty() || pg.highlights.isEmpty()) return emptyList()
    val boxes = texts.map { it.bounds().apply { inset(-2f, -2f) } }
    return pg.highlights.filter { h ->
        var i = 0; var inside = h.rects.size >= 4
        while (inside && i + 3 < h.rects.size) {
            val cx = (h.rects[i] + h.rects[i + 2]) / 2; val cy = (h.rects[i + 1] + h.rects[i + 3]) / 2
            inside = boxes.any { it.contains(cx, cy) }
            i += 4
        }
        inside
    }
}

/** Die Markierungen auf dem Feld [old], jede mit ihrer Lage auf [nu] (null = ihr Wort gibt es dort nicht mehr). */
internal fun PageInk.marksOn(old: TextBox, nu: TextBox?): List<Pair<Highlight, Highlight?>> =
    highlightsIn(this, listOf(old)).map { m -> m to nu?.let { m.onText(old, it) } }

/**
 * Textfeld [old] durch [nu] ersetzen (null = weg). Die Markierungen darauf bleiben an ihren Wörtern, auch wenn davor getippt
 * wurde, die Schrift größer ist oder die Zeilen anders umbrechen; mit dem Wort verschwindet auch seine Markierung.
 */
internal fun PageInk.swapText(old: TextBox, nu: TextBox?) {
    val k = texts.indexOfFirst { it === old }
    if (k < 0) return
    val marks = marksOn(old, nu)
    if (nu == null) texts.removeAt(k) else texts[k] = nu
    for ((m, n) in marks) { val i = highlights.indexOf(m); if (n == null) highlights.removeAt(i) else highlights[i] = n }
}

/** Diese Markierung auf dem Feld [old], an dieselben Wörter in [nu] gelegt; null = die gibt es dort nicht mehr. */
private fun Highlight.onText(old: TextBox, nu: TextBox): Highlight? {
    val a = old.layout().carets; val b = nu.layout().carets
    val moved = translated(nu.x - old.x, nu.y - old.y)
    // gleich gesetzt: nur verschoben. Formeln und Code kennen keine Stellen je Zeichen
    if (a == null || b == null || a.contentEquals(b)) return moved
    val on = old.text.indices.filter { !old.text[it].isWhitespace() && old.charRect(a, it).let { r -> contains(r.centerX(), r.centerY(), 0f) } }
    if (on.isEmpty()) return moved
    val (lo, hi) = movedRange(old.text, nu.text, on.first(), on.last() + 1) ?: return null
    val lines = ArrayList<RectF>(); var open = false
    for (i in lo until hi) {
        if (nu.text[i] == '\t') open = false   // nächste Tabellenzelle
        if (nu.text[i].isWhitespace()) continue
        val r = nu.charRect(b, i)
        if (open && lines.last().top == r.top) lines.last().union(r) else { lines.add(r); open = true }
    }
    if (lines.isEmpty()) return null
    val s = nu.text.substring(lo, hi)
    return Highlight(lines.flatMap { listOf(it.left, it.top, it.right, it.bottom) }.toFloatArray(), color,
        if (s == old.text.substring(on.first(), on.last() + 1)) text else s.trim(), kind)
}

/** Zeichen [i] auf der Seite, so hoch wie eine Markierung darüber. [c] = [TextLayout.Laid.carets] dieses Felds. */
private fun TextBox.charRect(c: FloatArray, i: Int): RectF {
    val x0 = c[2 * i]; val base = c[2 * i + 1]
    // letztes Zeichen vor einem Umbruch: die nächste Stelle steht schon in der Zeile darunter
    val x1 = if (c[2 * i + 3] == base) c[2 * i + 2] else x0 + TextLayout.withFont(this) { TextLayout.measure(text.substring(i, i + 1), size, false) }
    return RectF(x + x0, y + base - size * 0.92f, x + x1, y + base + size * 0.28f)
}

/** Wo die Zeichen [lo] bis vor [hi] aus [s] in [n] stehen, wenn an einer Stelle getippt, ersetzt oder gelöscht wurde; null = weg. */
internal fun movedRange(s: String, n: String, lo: Int, hi: Int): Pair<Int, Int>? {
    val most = min(s.length, n.length); val d = n.length - s.length
    // [p] Zeichen am Anfang und [q] am Ende sind gleich geblieben
    fun at(p: Int, q: Int) = (if (lo < p) lo else if (lo >= s.length - q) lo + d else p) to (if (hi > s.length - q) hi + d else if (hi <= p) hi else n.length - q)
    val p = s.commonPrefixWith(n).length; val q = s.commonSuffixWith(n).length
    // „ab “ vor „aber“ getippt: das „ab“ kann zum Anfang oder zum Ende gehören – es zählt, womit das Markierte heil bleibt
    val c = listOf(at(p, min(q, most - p)), at(min(p, most - q), q))
    return (c.firstOrNull { (a, b) -> a < b && n.substring(a, b) == s.substring(lo, hi) } ?: c[0]).takeIf { it.first < it.second }
}

/** Füllung beim Umfärben der Form: folgt, wenn sie den Farbton des Rands hatte; eine eigens gewählte andere Farbe bleibt. */
fun refill(st: Stroke, color: Int): Int =
    if (st.fill != 0 && (st.fill xor st.color) and 0xFFFFFF == 0) (color and 0xFFFFFF) or (st.fill and 0xFF000000.toInt()) else st.fill

/** [fill]: Füllfarbe einer geschlossenen Form (Rechteck, Ellipse), 0 = keine. [dash]: Form gestrichelt. */
class Stroke(val tool: Tool, val color: Int, pts: FloatArray, n: Int, val shape: Shape? = null, val fill: Int = 0, val dash: Boolean = false) {
    var pts: FloatArray = pts
        private set
    var n: Int = n
        private set

    var minX = Float.MAX_VALUE; private set
    var minY = Float.MAX_VALUE; private set
    var maxX = -Float.MAX_VALUE; private set
    var maxY = -Float.MAX_VALUE; private set

    init {
        for (i in 0 until n) grow(i)
    }

    constructor(tool: Tool, color: Int, shape: Shape? = null, fill: Int = 0, dash: Boolean = false) : this(tool, color, FloatArray(3 * 64), 0, shape, fill, dash)

    fun add(x: Float, y: Float, w: Float) {
        if (3 * (n + 1) > pts.size) pts = pts.copyOf(pts.size * 2)
        pts[3 * n] = x; pts[3 * n + 1] = y; pts[3 * n + 2] = w
        grow(n)
        n++
    }

    /** Alle Punkte verwerfen (Gerade-ziehen, Formen beim Aufziehen). */
    fun clear() {
        n = 0
        minX = Float.MAX_VALUE; minY = Float.MAX_VALUE; maxX = -Float.MAX_VALUE; maxY = -Float.MAX_VALUE
    }

    /** Stift heben: nächster Punkt beginnt einen neuen Teilpfad. */
    fun lift() { if (n > 0 && w(n - 1) > 0f) add(x(n - 1), y(n - 1), 0f) }

    /**
     * Fertigen Handstrich glätten: Zittern des Digitizers und Druck-Sprünge machen sonst wellige Ränder.
     * Lage leicht (2×), Breite stärker (4×) mit [1 2 1]/4; Anfang und Ende bleiben, wo sie sind.
     */
    fun smoothed(): Stroke {
        val (posPasses, widthPasses) = Smoothing.passes()
        if (posPasses == 0 && widthPasses == 0) return this
        if (n < 4 || shape != null) return this
        for (i in 0 until n) if (w(i) <= 0f) return this
        val p = pts.copyOf(3 * n)
        val t = FloatArray(n)
        fun pass(k: Int) {
            for (i in 1 until n - 1) t[i] = (p[3 * (i - 1) + k] + 2 * p[3 * i + k] + p[3 * (i + 1) + k]) / 4
            for (i in 1 until n - 1) p[3 * i + k] = t[i]
        }
        repeat(posPasses) { pass(0); pass(1) }
        repeat(widthPasses) { pass(2) }
        return densified(p)
    }

    /**
     * Weit auseinanderliegende Messpunkte (langsamer Finger, niedrige Abtastrate) würden als Vieleck erscheinen:
     * Zwischen ihnen eine glatte Kurve (Hermite mit Sehnenlängen-Tangenten, ohne Überschwingen) einfügen.
     * Dichte Striche – normales Schreiben mit dem Stift – bleiben unverändert.
     */
    private fun densified(p: FloatArray): Stroke {
        val gap = 2.5f
        val parts = IntArray(n)
        var total = n
        for (i in 0 until n - 1) {
            val l = hypot(p[3 * i + 3] - p[3 * i], p[3 * i + 4] - p[3 * i + 1])
            val k = if (l > gap) kotlin.math.ceil(l / gap).toInt().coerceAtMost(10) else 1
            parts[i] = k; total += k - 1
        }
        if (total == n) return Stroke(tool, color, p, n, shape, fill, dash)
        val out = FloatArray(3 * total)
        var o = 0
        fun px(i: Int) = p[3 * i.coerceIn(0, n - 1)]
        fun py(i: Int) = p[3 * i.coerceIn(0, n - 1) + 1]
        fun pw(i: Int) = p[3 * i.coerceIn(0, n - 1) + 2]
        for (i in 0 until n - 1) {
            out[o++] = px(i); out[o++] = py(i); out[o++] = pw(i)
            val k = parts[i]
            if (k <= 1) continue
            val l01 = hypot(px(i) - px(i - 1), py(i) - py(i - 1))
            val l12 = hypot(px(i + 1) - px(i), py(i + 1) - py(i))
            val l23 = hypot(px(i + 2) - px(i + 1), py(i + 2) - py(i + 1))
            val a = if (l01 + l12 > 0f) l12 / (l01 + l12) else 0f
            val b = if (l12 + l23 > 0f) l12 / (l12 + l23) else 0f
            val t1x = (px(i + 1) - px(i - 1)) * a; val t1y = (py(i + 1) - py(i - 1)) * a
            val t2x = (px(i + 2) - px(i)) * b; val t2y = (py(i + 2) - py(i)) * b
            for (j in 1 until k) {
                val t = j / k.toFloat(); val t2 = t * t; val t3 = t2 * t
                val h00 = 2 * t3 - 3 * t2 + 1; val h10 = t3 - 2 * t2 + t; val h01 = -2 * t3 + 3 * t2; val h11 = t3 - t2
                out[o++] = h00 * px(i) + h10 * t1x + h01 * px(i + 1) + h11 * t2x
                out[o++] = h00 * py(i) + h10 * t1y + h01 * py(i + 1) + h11 * t2y
                out[o++] = pw(i) + (pw(i + 1) - pw(i)) * t
            }
        }
        out[o++] = px(n - 1); out[o++] = py(n - 1); out[o++] = pw(n - 1)
        return Stroke(tool, color, out, total, shape, fill, dash)
    }

    /** Gibt es ein Segment i -> i+1? (nicht über einen Trenner hinweg) */
    fun seg(i: Int) = w(i) > 0f && w(i + 1) > 0f

    private fun grow(i: Int) {
        if (pts[3 * i + 2] <= 0f) return
        val x = pts[3 * i]; val y = pts[3 * i + 1]; val r = pts[3 * i + 2] / 2
        minX = min(minX, x - r); maxX = max(maxX, x + r)
        minY = min(minY, y - r); maxY = max(maxY, y + r)
    }

    fun x(i: Int) = pts[3 * i]
    fun y(i: Int) = pts[3 * i + 1]
    fun w(i: Int) = pts[3 * i + 2]

    fun avgWidth(): Float {
        var s = 0f; var k = 0
        for (i in 0 until n) if (w(i) > 0f) { s += w(i); k++ }
        return if (k == 0) 0f else s / k
    }

    /** Hat der Strich mehrere getrennte Teile (Trenner w = 0)? */
    val multiPart get() = (0 until n).any { w(it) <= 0f }

    /**
     * In zusammenhängende Teile zerlegen – jeder wird ein eigener Strich, damit das Lasso
     * nach dem Teil-Radieren auch nur ein Stück greifen kann.
     */
    fun split(): List<Stroke> {
        val out = ArrayList<Stroke>()
        var i = 0
        while (i < n) {
            while (i < n && w(i) <= 0f) i++
            val start = i
            while (i < n && w(i) > 0f) i++
            // Teilstück einer Form/eines Schaltzeichens ist keine Form mehr: ohne Zeichenart und ohne Füllung
            if (i > start) out.add(Stroke(tool, color, pts.copyOfRange(3 * start, 3 * i), i - start, null, if (shape == null) fill else 0, dash))
        }
        return out
    }

    fun translated(dx: Float, dy: Float): Stroke {
        val p = pts.copyOf(3 * n)
        for (i in 0 until n) { p[3 * i] += dx; p[3 * i + 1] += dy }
        return Stroke(tool, color, p, n, shape, fill, dash)
    }

    /** Trifft ein Kreis (cx, cy, r) den Strich? Für den Strich-Radierer. */
    fun hit(cx: Float, cy: Float, r: Float): Boolean {
        if (cx + r < minX || cx - r > maxX || cy + r < minY || cy - r > maxY) return false
        if (n == 1) return hypot(x(0) - cx, y(0) - cy) <= r + w(0) / 2
        for (i in 0 until n - 1) {
            if (!seg(i)) {
                if (w(i) > 0f && (i == 0 || !seg(i - 1)) && hypot(x(i) - cx, y(i) - cy) <= r + w(i) / 2) return true
                continue
            }
            if (segDist(cx, cy, x(i), y(i), x(i + 1), y(i + 1)) <= r + max(w(i), w(i + 1)) / 2) return true
        }
        return false
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("t", tool.key)
        put("c", String.format("#%08X", color))
        shape?.let { put("shape", it.key) }
        if (fill != 0) put("fill", String.format("#%08X", fill))
        if (dash) put("dash", 1)
        val sink = fastPts.get()
        if (sink != null) {
            // schneller Weg (DocState.toJsonText): nur Platzhalter, die Zahlen schreibt toJsonText direkt
            put("p", sink.token + sink.list.size); sink.list.add(this@Stroke)
        } else {
            val a = JSONArray()
            for (i in 0 until 3 * n) a.put(Math.round(pts[i] * 100) / 100.0)
            put("p", a)
        }
    }

    /** Punkte als JSON-Zahlenliste (2 Nachkommastellen, wie oben), ohne Zwischenobjekte. */
    fun writePts(sb: StringBuilder) {
        sb.append('[')
        for (i in 0 until 3 * n) {
            if (i > 0) sb.append(',')
            var r = Math.round(pts[i] * 100.0)
            if (r < 0) { sb.append('-'); r = -r }
            sb.append(r / 100)
            val f = (r % 100).toInt()
            if (f != 0) { sb.append('.'); sb.append(f / 10); if (f % 10 != 0) sb.append(f % 10) }
        }
        sb.append(']')
    }

    companion object {
        fun fromJson(o: JSONObject): Stroke {
            // FastJson legt Punkt-Listen schon als FloatArray ab
            val pts = (o.opt("p") as? FloatArray) ?: o.getJSONArray("p").let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
            val shape = if (o.has("shape")) Shape.of(o.getString("shape")) else null
            val fill = if (o.has("fill")) parseColor(o.getString("fill")) else 0
            return Stroke(Tool.of(o.getString("t")), parseColor(o.getString("c")), pts, pts.size / 3, shape, fill, o.optInt("dash", 0) == 1)
        }

        fun segDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            var t = if (len2 == 0f) 0f else ((px - ax) * dx + (py - ay) * dy) / len2
            t = t.coerceIn(0f, 1f)
            return hypot(px - (ax + t * dx), py - (ay + t * dy))
        }
    }
}

fun parseColor(s: String): Int = java.lang.Long.parseLong(s.removePrefix("#"), 16).toInt()

enum class TextKind(val key: String, val label: String) {
    TEXT("text", "Text"), FORMULA("formula", "Formel"), CODE("code", "Code"), TABLE("table", "Tabelle"), NOTE("note", "Notiz"),
    /** Graph: [TextBox.text] ist die Beschreibung ([GraphSpec] als JSON), die Schriftgröße skaliert ihn (12 = 100 %). */
    GRAPH("graph", "Graph");

    /** Schrift wählbar; Formeln, Code und Graphen haben ihre feste. */
    val hasFont get() = this == TEXT || this == TABLE

    companion object {
        fun of(k: String?) = entries.firstOrNull { it.key == k } ?: TEXT
    }
}

/**
 * Getippter Text an einer Stelle. (x, y) = linke obere Ecke, [size] = Schriftgröße in pt.
 * Formeln werden mit Hoch-/Tiefstellung gesetzt, Code in Festbreitenschrift mit Kasten
 * (Layout: [TextLayout], identisch für Bildschirm und PDF).
 */
class TextBox(
    val x: Float, val y: Float, val size: Float, val color: Int, val text: String,
    val kind: TextKind = TextKind.TEXT,
    /** Sprache für Syntax-Hervorhebung bei Codeblöcken (siehe [Syntax.Lang]). */
    val lang: String = "",
    /** Formatierung (nur Text): je drei Zahlen von, bis (exklusiv), [TextLayout.BOLD] … als Bits. */
    val spans: IntArray = NO_SPANS,
    /** Nur Tabelle: Spaltenbreiten, Füllfarben (null = alles automatisch). */
    val table: TableStyle? = null,
    /** Feste Breite in pt: Text bricht dort um (0 = Zeile läuft, bis man umbricht). Nur normaler Text. */
    val wrapW: Float = 0f,
    /** Schrift, nur wenn [TextKind.hasFont] (siehe [FontLib]). */
    val font: String = FontLib.SANS,
) {
    private var laid: TextLayout.Laid? = null
    fun layout(): TextLayout.Laid = laid ?: TextLayout.layout(this).also { laid = it }

    /** Ausmaße mit derselben Schrift-Metrik wie beim Zeichnen. */
    fun bounds(out: RectF = RectF()): RectF {
        val l = layout()
        out.set(x, y, x + l.width, y + l.height)
        return out
    }

    fun translated(dx: Float, dy: Float) = TextBox(x + dx, y + dy, size, color, text, kind, lang, spans, table, wrapW, font)
    fun with(text: String = this.text, size: Float = this.size, color: Int = this.color, kind: TextKind = this.kind, lang: String = this.lang,
             spans: IntArray = if (text == this.text) this.spans else NO_SPANS, table: TableStyle? = this.table,
             wrapW: Float = this.wrapW, font: String = this.font) =
        TextBox(x, y, size, color, text, kind, lang, spans, table, wrapW, font)
    /** Gleicher Text mit anderer fester Breite (0 = Zeile läuft weiter). */
    fun withWrap(w: Float) = TextBox(x, y, size, color, text, kind, lang, spans, table, w, font)
    /** Gleich in allem, was gespeichert wird. */
    fun same(o: TextBox) = toJson().toString() == o.toJson().toString()
    /**
     * Notiz: der Text, wie er beim Bearbeiten und eingebrannt neben dem Symbol steht. Er bleibt auf der Seite ([page], samt Rand): Lange Zeilen
     * brechen um; ist neben dem Symbol kaum Platz (rechter Rand), steht er darunter, ganz unten darüber.
     */
    fun noteBody(page: RectF): TextBox {
        val gap = size * 0.4f; val e = RectF(page.left + gap, page.top, page.right - gap, page.bottom - gap)
        val left = x + NOTE_ICON_PT + gap; val beside = e.right - left >= 10 * size
        val w = if (beside) e.right - left else min(16 * size, e.width())
        val t = TextBox(if (beside) left else min(x, e.right - 6 * size), if (beside) y else y + NOTE_ICON_PT + gap, size, color, text)
            .let { if (it.bounds().width() > w) it.withWrap(w) else it }
        val low = t.bounds().bottom
        return (if (beside || low <= e.bottom) t else t.translated(0f, y - gap - low)).inside(e)
    }
    /** Gleiche Stelle, neuer Ursprung (verschoben/skaliert): Inhalt und Formatierung bleiben. */
    fun at(x: Float, y: Float, size: Float = this.size) =
        TextBox(x, y, size, color, text, kind, lang, spans, if (size != this.size) table?.scaled(size / this.size) else table,
            if (size != this.size) wrapW * size / this.size else wrapW, font)

    fun toJson(): JSONObject = JSONObject()
        .put("x", Math.round(x * 100) / 100.0).put("y", Math.round(y * 100) / 100.0)
        .put("size", size.toDouble()).put("c", String.format("#%08X", color)).put("s", text)
        .put("kind", kind.key).apply { if (lang.isNotEmpty()) put("lang", lang) }
        .apply { if (spans.isNotEmpty()) put("st", JSONArray().apply { spans.forEach { put(it) } }) }
        .apply { table?.takeUnless { it.isEmpty }?.let { put("tb", it.toJson()) } }
        .apply { if (wrapW > 0f) put("w", Math.round(wrapW * 100) / 100.0) }
        .apply { if (font.isNotEmpty() && kind.hasFont) put("fn", font) }

    companion object {
        val NO_SPANS = IntArray(0)
        /** Notiz-Symbol: Kantenlänge in Schriftgrößen */
        const val NOTE_ICON = 1.5f
        /** Notizsymbol: immer gleich groß (pt), unabhängig von der Schriftgröße des Notiztexts. */
        const val NOTE_ICON_PT = 18f
        fun fromJson(o: JSONObject) = TextBox(
            o.getDouble("x").toFloat(), o.getDouble("y").toFloat(), o.getDouble("size").toFloat(),
            parseColor(o.getString("c")), o.getString("s"), TextKind.of(o.optString("kind")), o.optString("lang"),
            o.optJSONArray("st")?.let { a -> IntArray(a.length()) { a.getInt(it) } } ?: NO_SPANS,
            TableStyle.fromJson(o.optJSONObject("tb")),
            o.optDouble("w", 0.0).toFloat(), o.optString("fn", if (TextKind.of(o.optString("kind")).hasFont) "" else FontLib.SANS),
        )
    }
}

/** Markierung auf PDF-Text (wird im Export eine echte /Highlight-Annotation). Rechtecke: x0 y0 x1 y1 … */
/** Markierter Text: [kind] [HL_MARK] (Fläche), [HL_UNDER] (unterstrichen), [HL_STRIKE] (durchgestrichen) oder [HL_WAVY] (wellig unterstrichen). */
class Highlight(val rects: FloatArray, val color: Int, val text: String, val kind: Int = HL_MARK) {
    fun translated(dx: Float, dy: Float) = Highlight(FloatArray(rects.size) { rects[it] + if (it % 2 == 0) dx else dy }, color, text, kind)

    fun contains(x: Float, y: Float, pad: Float): Boolean {
        var i = 0
        while (i + 3 < rects.size) {
            if (x >= rects[i] - pad && x <= rects[i + 2] + pad && y >= rects[i + 1] - pad && y <= rects[i + 3] + pad) return true
            i += 4
        }
        return false
    }

    fun right(): Float { var r = 0f; var i = 2; while (i < rects.size) { r = max(r, rects[i]); i += 4 }; return r }

    fun toJson(): JSONObject = JSONObject().put("c", String.format("#%08X", color)).put("s", text)
        .put("r", JSONArray().apply { rects.forEach { put(Math.round(it * 100) / 100.0) } })
        .apply { if (kind != HL_MARK) put("k", kind) }

    companion object {
        fun fromJson(o: JSONObject): Highlight {
            val a = o.getJSONArray("r")
            return Highlight(FloatArray(a.length()) { a.getDouble(it).toFloat() }, parseColor(o.getString("c")), o.optString("s"), o.optInt("k", HL_MARK))
        }
        const val HL_MARK = 0
        const val HL_UNDER = 1
        const val HL_STRIKE = 2
        const val HL_WAVY = 3
    }
}

/** Eingefügtes Bild (Datei im App-Ordner img/), Rechteck in Seiten-Koordinaten. */
/**
 * Eingefügtes Bild. [x]/[y]/[w]/[h] = sichtbarer Ausschnitt auf der Seite; [cl]/[ct]/[cr]/[cb] = welcher Teil
 * des Originalbilds das ist (Anteile 0..1, Zuschnitt). Ohne Zuschnitt 0, 0, 1, 1.
 */
class ImageItem(val file: String, val x: Float, val y: Float, val w: Float, val h: Float,
                val cl: Float = 0f, val ct: Float = 0f, val cr: Float = 1f, val cb: Float = 1f) {
    fun translated(dx: Float, dy: Float) = ImageItem(file, x + dx, y + dy, w, h, cl, ct, cr, cb)
    fun scaled(cx: Float, cy: Float, k: Float) = ImageItem(file, cx + (x - cx) * k, cy + (y - cy) * k, w * k, h * k, cl, ct, cr, cb)
    fun bounds(out: RectF = RectF()) = out.apply { set(x, y, x + w, y + h) }
    val cropped get() = cl > 0f || ct > 0f || cr < 1f || cb < 1f

    /** Ganzes (ungeschnittenes) Bild auf der Seite – fürs Zeichnen mit Clip. */
    fun fullRect(out: RectF = RectF()): RectF {
        val fw = w / (cr - cl); val fh = h / (cb - ct)
        return out.apply { set(x - cl * fw, y - ct * fh, x - cl * fw + fw, y - ct * fh + fh) }
    }

    fun toJson(): JSONObject = JSONObject().put("f", file).put("x", r2(x)).put("y", r2(y)).put("w", r2(w)).put("h", r2(h)).apply {
        if (cropped) { put("cl", cl.toDouble()); put("ct", ct.toDouble()); put("cr", cr.toDouble()); put("cb", cb.toDouble()) }
    }

    companion object {
        /** Bildname aus fremden Notizen (PDF, Server): nur ein schlichter Dateiname – kein Pfad (auch nicht mit \ wie unter Windows), kein „..“. */
        fun safeName(n: String) = n.substringAfterLast('/').substringAfterLast('\\').let { if (it.startsWith(".") || it.isEmpty()) "_$it" else it }

        fun fromJson(o: JSONObject) = ImageItem(safeName(o.getString("f")), o.getDouble("x").toFloat(), o.getDouble("y").toFloat(),
            o.getDouble("w").toFloat(), o.getDouble("h").toFloat(),
            o.optDouble("cl", 0.0).toFloat(), o.optDouble("ct", 0.0).toFloat(), o.optDouble("cr", 1.0).toFloat(), o.optDouble("cb", 1.0).toFloat())
    }
}

internal fun r2(v: Float) = Math.round(v * 100) / 100.0

enum class Pattern(val key: String, val label: String) {
    GRID("grid", "Karo"), LINES("lines", "Linien"), DOTS("dots", "Punkte"), MM("mm", "Millimeter"), PLAIN("plain", "Leer");

    companion object {
        fun of(k: String?) = entries.firstOrNull { it.key == k } ?: GRID
    }
}

/** Papier: Muster, Abstand, Linien- und Papierfarbe. Für Ränder und eingefügte Seiten. */
data class Paper(val pattern: Pattern, val spacingMm: Float, val lineColor: Int, val bgColor: Int,
                 /** Eigene Vorlage (PDF in files/templates/<id>.pdf, erste Seite) als Hintergrund, sonst null. */
                 val template: String? = null) {
    val spacingPt get() = spacingMm * MM

    fun toJson(): JSONObject = JSONObject().put("pattern", pattern.key).put("sp", spacingMm.toDouble())
        .put("line", String.format("#%08X", lineColor)).put("bg", String.format("#%08X", bgColor))
        .apply { template?.let { put("tpl", it) } }

    companion object {
        val DEFAULT = Paper(Pattern.GRID, 5f, 0xFFC9D6EA.toInt(), 0xFFFFFFFF.toInt())

        fun fromJson(o: JSONObject?): Paper? = o?.let {
            Paper(Pattern.of(it.optString("pattern")), it.optDouble("sp", 5.0).toFloat(),
                runCatching { parseColor(it.getString("line")) }.getOrDefault(DEFAULT.lineColor),
                runCatching { parseColor(it.getString("bg")) }.getOrDefault(DEFAULT.bgColor),
                it.optString("tpl").ifEmpty { null })
        }

        val LINE_COLORS = intArrayOf(
            0xFFC9D6EA.toInt(), 0xFFD0D0D0.toInt(), 0xFFB0B0B0.toInt(), 0xFF8A8A8A.toInt(),
            0xFFF2C4C4.toInt(), 0xFFC4E3C4.toInt(), 0xFFF5DFA6.toInt(), 0xFF9FB8E8.toInt(),
        )
        val BG_COLORS = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFFFBF7EC.toInt(), 0xFFF2F2F2.toInt(), 0xFFE8EEF6.toInt(),
            0xFFEFF6EC.toInt(), 0xFF2B2D31.toInt(),
        )
    }
}

class PageInk {
    /** Zusätzlicher Platz in pt: rechts ([marginPt]), links, oben, unten (0 = Originalseite). */
    var marginPt = 0f
    var marginL = 0f
    var marginT = 0f
    var marginB = 0f
    /** Papier im Rand (null = Standard). */
    var paper: Paper? = null
    /** Eigenes Papier je Randseite (links, oben, rechts, unten), null = [paper]. */
    var sides: List<Paper?> = NO_SIDES
    val strokes = ArrayList<Stroke>()
    val texts = ArrayList<TextBox>()
    val highlights = ArrayList<Highlight>()
    val images = ArrayList<ImageItem>()
    /** Links (Fläche → Seite, andere PDF, Webseite). */
    val links = ArrayList<PageLink>()

    val hasMargin get() = marginPt > 0f || marginL > 0f || marginT > 0f || marginB > 0f
    val isEmpty get() = !hasMargin && !hasContent
    val hasContent get() = strokes.isNotEmpty() || texts.isNotEmpty() || highlights.isNotEmpty() || images.isNotEmpty() || links.isNotEmpty()

    /** Ausmaße allen Inhalts (Seiten-Koordinaten), null wenn leer. Ränder dürfen nicht darunter schrumpfen. */
    fun contentBounds(): RectF? {
        if (!hasContent) return null
        val r = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        strokes.forEach { if (it.n > 0) r.union(it.minX, it.minY, it.maxX, it.maxY) }
        texts.forEach { r.union(it.bounds()) }
        images.forEach { r.union(it.bounds()) }
        highlights.forEach { h -> var i = 0; while (i + 3 < h.rects.size) { r.union(h.rects[i], h.rects[i + 1], h.rects[i + 2], h.rects[i + 3]); i += 4 } }
        return if (r.left > r.right) null else r
    }

    /** Inhalt in räumlich getrennten Gruppen (Leinwand: Pfeile springen von Gruppe zu Gruppe). */
    fun contentGroups(gap: Float = 200f): List<RectF> {
        val rs = ArrayList<RectF>()
        strokes.forEach { if (it.n > 0) rs.add(RectF(it.minX, it.minY, it.maxX, it.maxY)) }
        texts.forEach { rs.add(it.bounds()) }
        images.forEach { rs.add(it.bounds()) }
        highlights.forEach { h -> var i = 0; while (i + 3 < h.rects.size) { rs.add(RectF(h.rects[i], h.rects[i + 1], h.rects[i + 2], h.rects[i + 3])); i += 4 } }
        return groupRects(rs, gap)
    }

    /** Rechteste Stelle mit Inhalt — der Rand darf nicht darunter schrumpfen. */
    fun inkRight(): Float = contentBounds()?.right ?: 0f

    fun snap() = PageSnap(floatArrayOf(marginPt, marginL, marginT, marginB), paper, ArrayList(strokes), ArrayList(texts), ArrayList(highlights), ArrayList(images), ArrayList(links), sides)

    /** Papier der Randseite [side] (0 links, 1 oben, 2 rechts, 3 unten). */
    fun sidePaper(side: Int, def: Paper): Paper = sides[side] ?: paper ?: def

    companion object { val NO_SIDES: List<Paper?> = listOf(null, null, null, null) }

    fun restore(s: PageSnap) {
        marginPt = s.m[0]; marginL = s.m[1]; marginT = s.m[2]; marginB = s.m[3]
        paper = s.paper; sides = s.sides
        strokes.clear(); strokes.addAll(s.strokes)
        texts.clear(); texts.addAll(s.texts)
        highlights.clear(); highlights.addAll(s.highlights)
        images.clear(); images.addAll(s.images)
        links.clear(); links.addAll(s.links)
    }
}

/** Unveränderlicher Stand einer Seite. Striche/Texte selbst werden nie verändert, nur ersetzt. */
class PageSnap(
    val m: FloatArray, val paper: Paper?, val strokes: List<Stroke>, val texts: List<TextBox>,
    val highlights: List<Highlight>, val images: List<ImageItem>, val links: List<PageLink> = emptyList(),
    val sides: List<Paper?> = PageInk.NO_SIDES,
) {
    val margin get() = m[0]
    fun sameAs(o: PageSnap) = m.contentEquals(o.m) && paper == o.paper && sides == o.sides && strokes == o.strokes && texts == o.texts &&
        highlights == o.highlights && images == o.images && links == o.links
    fun marginsDiffer(o: PageSnap) = !m.contentEquals(o.m) || paper != o.paper || sides != o.sides
}

/**
 * Notizen einer Seite ([w] × [h], wie angezeigt) um 90° im Uhrzeigersinn mitdrehen: (x, y) -> (h - y, x). Texte und Bilder bleiben
 * aufrecht, Markierungen auf getipptem Text also auch.
 */
internal fun PageInk.turn(w: Float, h: Float) {
    val ns = strokes.map { s ->
        val pts = FloatArray(3 * s.n)
        for (k in 0 until s.n) { pts[3 * k] = h - s.y(k); pts[3 * k + 1] = s.x(k); pts[3 * k + 2] = s.w(k) }
        Stroke(s.tool, s.color, pts, s.n, s.shape, s.fill, s.dash)
    }
    val own = HashMap<Highlight, Pair<Float, Float>>()
    val nt = texts.map { t ->
        val b = t.bounds()
        val n = t.at(h - b.centerY() - b.width() / 2, b.centerX() - b.height() / 2)
        // ein breites Feld ragte sonst über die neue Seite (h × w) hinaus; was im Rand stand, bleibt im Rand
        val nu = if (RectF(-0.5f, -0.5f, w + 0.5f, h + 0.5f).contains(b)) n.inside(RectF(0f, 0f, h, w)) else n
        highlightsIn(this, listOf(t)).forEach { own.getOrPut(it) { nu.x - t.x to nu.y - t.y } }
        nu
    }
    val nh = highlights.map { hl ->
        own[hl]?.let { (dx, dy) -> return@map hl.translated(dx, dy) }
        val q = FloatArray(hl.rects.size)
        for (k in 0..q.size - 4 step 4) { q[k] = h - hl.rects[k + 3]; q[k + 1] = hl.rects[k]; q[k + 2] = h - hl.rects[k + 1]; q[k + 3] = hl.rects[k + 2] }
        Highlight(q, hl.color, hl.text, hl.kind)
    }
    val nl = links.map { l -> PageLink(h - l.y1, l.x0, h - l.y0, l.x1, l.target, l.label) }
    // nur die Mitte dreht mit, Größe und Zuschnitt bleiben; die neue Seite ist h × w
    val ni = images.map { im ->
        val cx = h - (im.y + im.h / 2); val cy = im.x + im.w / 2
        ImageItem(im.file, (cx - im.w / 2).coerceIn(0f, max(0f, h - im.w)), (cy - im.h / 2).coerceIn(0f, max(0f, w - im.h)), im.w, im.h, im.cl, im.ct, im.cr, im.cb)
    }
    strokes.clear(); strokes.addAll(ns); texts.clear(); texts.addAll(nt); highlights.clear(); highlights.addAll(nh)
    links.clear(); links.addAll(nl); images.clear(); images.addAll(ni)
}

/**
 * Eine Seite in der Reihenfolge, wie sie angezeigt und exportiert wird.
 * [id] ist stabil (Notizen hängen daran), [src] = Seite im Original-PDF oder -1 für eine eingefügte Seite.
 * [rot] = zusätzliche Drehung (0/90/180/270) auf die Originalseite. Eingefügte Seiten haben eigene Größe [w]×[h] und [paper].
 */
class PageRef(val id: Int, val src: Int, val rot: Int = 0, val w: Float = 0f, val h: Float = 0f, val paper: Paper = Paper.DEFAULT) {
    val blank get() = src < 0
    val pattern get() = paper.pattern

    fun rotated(by: Int) = if (blank) PageRef(id, src, 0, if (by % 180 == 0) w else h, if (by % 180 == 0) h else w, paper)
        else PageRef(id, src, (((rot + by) % 360) + 360) % 360, w, h, paper)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("src", src).put("rot", rot).apply {
        if (blank) { put("w", w.toDouble()); put("h", h.toDouble()); put("paper", paper.toJson()) }
    }

    override fun equals(other: Any?) = other is PageRef && other.id == id && other.src == src && other.rot == rot &&
        other.w == w && other.h == h && other.paper == paper

    override fun hashCode() = id * 31 + rot

    companion object {
        fun fromJson(o: JSONObject): PageRef {
            // älteres Format: nur "pattern"
            val paper = Paper.fromJson(o.optJSONObject("paper"))
                ?: Paper.DEFAULT.copy(pattern = Pattern.of(o.optString("pattern")))
            return PageRef(o.getInt("id"), o.getInt("src"), o.optInt("rot", 0),
                o.optDouble("w", 0.0).toFloat(), o.optDouble("h", 0.0).toFloat(), paper)
        }
    }
}

/**
 * Alles, was zu einem PDF gehört. Schlüssel ist der SHA-256 des Originals.
 * Notizen hängen an der Seiten-ID, nicht an der Position: Verschieben/Löschen/Einfügen ändert nur [layout].
 */
class DocState(val sha: String, val pageCount: Int) {
    private val pages = HashMap<Int, PageInk>()
    /** Seite mit Notizen gelöscht oder geleert: Rückgängig gibt es nur in dieser Sitzung, darum erst eine Sicherung, dann speichern. */
    @Volatile var droppedInk = false
    /** Seite aus der Folge nehmen; hatte sie Notizen, wird vor dem nächsten Speichern eine Sicherung angelegt. */
    fun removePage(p: Int) {
        if (peek(layout[p].id)?.isEmpty == false) droppedInk = true
        layout.removeAt(p)
    }
    /** Seitenfolge (Standard: Original 1:1, id = Originalseite). */
    val layout = ArrayList<PageRef>().apply { for (i in 0 until pageCount) add(PageRef(i, i)) }
    /** Eigene Lesezeichen: Seiten-ID -> Name. */
    val bookmarks = java.util.TreeMap<Int, String>()
    /**
     * Papier des Hefts (aus „Leeres Heft“): neue Seiten und Ränder passen dazu statt zum Standard-Papier.
     * Muster/Farben wie gewählt, dazu ggf. die eigene Vorlage für neue Seiten. null = Standard-Papier.
     */
    var paper: Paper? = null

    /** Anmerkungen aus anderen Programmen sind schon als Notizen übernommen ([AnnotImport]). */
    var annots = false

    /** Unendliche Leinwand: eine Seite, deren Rand beim Schieben in jede Richtung mitwächst; bleibt in der App (Export: Ausschnitt). */
    var canvas = false

    /** Geänderte Dokument-Eigenschaften (title, author, subject, keywords); null = unverändert. Leer = Eintrag entfernen. */
    var meta: Map<String, String>? = null

    /**
     * Stempel („saved“) der Stände, aus denen dieser entstanden ist: was in eine PDF gespeichert oder aus einer übernommen wurde.
     * Daran erkennt ein anderes Gerät, ob eine Fassung seine Notizen schon kannte ([NoteMerge.known]).
     */
    val seen = java.util.TreeSet<Long>()

    fun page(id: Int): PageInk = pages.getOrPut(id) { PageInk() }
    fun peek(id: Int): PageInk? = pages[id]
    /** Alle Seiten mit Notizen, auch solche, die im Layout gerade nicht vorkommen (toJson schreibt nur die im Layout, siehe [touched]). */
    fun allPages(): Collection<PageInk> = pages.values
    /** IDs mit Inhalt, die im Layout noch vorkommen. */
    fun touched(): List<Int> { val ids = layout.map { it.id }.toSet(); return pages.filter { it.key in ids && !it.value.isEmpty }.keys.sorted() }
    /** Höchste je vergebene Nummer: eine gelöschte eingefügte Seite gibt ihre nicht her – ihr Lesezeichen und was ein anderes Gerät noch auf sie schreibt, hinge sonst an der nächsten neuen Seite. */
    private var lastId = 0
    fun nextId() = maxOf(maxOf(pageCount, lastId + 1), (layout.maxOfOrNull { it.id } ?: 0) + 1, (pages.keys.maxOrNull() ?: 0) + 1).also { lastId = it }
    fun layoutChanged() = layout.size != pageCount || layout.withIndex().any { (i, r) -> r.id != i || r.src != i || r.rot != 0 }
    fun indexOf(id: Int) = layout.indexOfFirst { it.id == id }
    /** Seite im Original -> erste Anzeige-Position (für Suche/Inhaltsverzeichnis). */
    fun displayOfSrc(src: Int) = layout.indexOfFirst { it.src == src }

    /** Gibt es überhaupt etwas zu exportieren? */
    fun hasChanges() = touched().isNotEmpty() || layoutChanged() || bookmarks.isNotEmpty() || meta != null

    /**
     * Flache Kopie (Listen neu, Elemente geteilt – Striche, Texte, Bilder werden nie an Ort und Stelle geändert).
     * Billig auf dem Haupt-Thread; [toJson] davon läuft dann im Hintergrund, ohne das Schreiben zu bremsen.
     */
    fun snapshot(): DocState = DocState(sha, pageCount).also { c ->
        c.layout.clear(); c.layout.addAll(layout)
        c.bookmarks.putAll(bookmarks)
        c.paper = paper
        c.annots = annots
        c.canvas = canvas
        c.meta = meta
        c.lastId = lastId
        c.seen.addAll(seen)
        for ((id, pg) in pages) c.pages[id] = PageInk().apply {
            marginPt = pg.marginPt; marginL = pg.marginL; marginT = pg.marginT; marginB = pg.marginB; paper = pg.paper; sides = pg.sides
            strokes.addAll(pg.strokes); texts.addAll(pg.texts); highlights.addAll(pg.highlights); images.addAll(pg.images)
            links.addAll(pg.links)
        }
    }

    /**
     * Wie toJson().toString(), aber die Punkt-Listen werden direkt geschrieben statt über Hunderttausende
     * org.json-Zahlobjekte (volle Seiten: viel schneller, kaum Speichermüll -> kein Ruckeln beim Sichern).
     */
    fun toJsonText(saved: Long? = null, cache: PageTextCache? = null): String {
        // die Seiten einzeln (unveränderte aus [cache]), der Rest drumherum wie toJson()
        val token = "\u0002" + java.lang.Long.toHexString(System.nanoTime())
        val head = toJson(pagesAs = token).apply { if (saved != null) put("saved", saved) }.toString()
        val mark = "\"" + token.replace("\u0002", "\\u0002") + "\""
        val ids = touched()
        val texts = ids.map { pageText(it, cache) }
        cache?.retain(ids)
        val sb = StringBuilder(head.length + texts.sumOf { it.length + 12 })
        val k = head.indexOf(mark)
        sb.append(head, 0, k).append('{')
        ids.forEachIndexed { n, id -> if (n > 0) sb.append(','); sb.append('"').append(id).append("\":").append(texts[n]) }
        sb.append('}').append(head, k + mark.length, head.length)
        return sb.toString()
    }

    /** JSON-Text einer Seite; Punkt-Listen direkt geschrieben statt über Hunderttausende org.json-Zahlobjekte. */
    private fun pageText(id: Int, cache: PageTextCache?): String {
        val pg = page(id)
        val key = pg.cacheKey()
        cache?.get(id, key)?.let { return it }
        val sink = PtsSink("\u0001" + java.lang.Long.toHexString(System.nanoTime()) + ":")
        fastPts.set(sink)
        val text = try { pageJson(id).toString() } finally { fastPts.remove() }
        // Platzhalter stehen in JSON-Schreibweise da: "\\u0001<nonce>:<nr>"
        val mark = "\"" + sink.token.replace("\u0001", "\\u0001")
        val sb = StringBuilder(text.length + sink.list.sumOf { it.n } * 3 * 7)
        var at = 0
        while (true) {
            val k = text.indexOf(mark, at)
            if (k < 0) break
            val e = text.indexOf('"', k + mark.length)
            sb.append(text, at, k)
            sink.list[text.substring(k + mark.length, e).toInt()].writePts(sb)
            at = e + 1
        }
        sb.append(text, at, text.length)
        return sb.toString().also { cache?.put(id, key, it) }
    }

    fun toJson(): JSONObject = toJson(null)

    /** [pagesAs]: statt der Seiten nur dieser Platzhalter (toJsonText setzt sie einzeln ein). */
    private fun toJson(pagesAs: String?): JSONObject = JSONObject().apply {
        put("schema", 3)
        put("sha256", sha)
        put("pageCount", pageCount)
        put("seen", NoteMerge.seenJson(seen))
        if (annots) put("annots", 1)
        if (canvas) put("canvas", 1)
        meta?.let { m -> put("meta", JSONObject().apply { m.forEach { (k, v) -> put(k, v) } }) }
        if (pagesAs != null) put("pages", pagesAs)
        else {
            val p = JSONObject()
            for (i in touched()) p.put(i.toString(), pageJson(i))
            put("pages", p)
        }
        put("bookmarks", JSONObject().apply { bookmarks.forEach { (k, v) -> put(k.toString(), v) } })
        if (layoutChanged()) put("layout", JSONArray().apply { layout.forEach { put(it.toJson()) } })
        if (lastId >= pageCount && layout.none { it.id >= lastId }) put("lastId", lastId)
        paper?.let { put("paper", it.toJson()) }
    }

    fun pageJson(id: Int): JSONObject {
        val pg = page(id)
        return JSONObject().apply {
            put("margin", r2(pg.marginPt))
            if (pg.marginL > 0f) put("ml", r2(pg.marginL))
            if (pg.marginT > 0f) put("mt", r2(pg.marginT))
            if (pg.marginB > 0f) put("mb", r2(pg.marginB))
            pg.paper?.let { put("paper", it.toJson()) }
            if (pg.sides.any { it != null }) put("sides", JSONArray().apply { pg.sides.forEach { put(it?.toJson() ?: JSONObject.NULL) } })
            if (pg.images.isNotEmpty()) put("images", JSONArray().apply { pg.images.forEach { put(it.toJson()) } })
            put("strokes", JSONArray().apply { pg.strokes.forEach { put(it.toJson()) } })
            put("texts", JSONArray().apply { pg.texts.forEach { put(it.toJson()) } })
            if (pg.highlights.isNotEmpty()) put("highlights", JSONArray().apply { pg.highlights.forEach { put(it.toJson()) } })
            if (pg.links.isNotEmpty()) put("links", JSONArray().apply { pg.links.forEach { put(it.toJson()) } })
        }
    }

    companion object {
        fun fromJson(o: JSONObject, pageCount: Int): DocState {
            val d = DocState(o.getString("sha256"), pageCount)
            d.seen.addAll(NoteMerge.seen(o))
            o.optJSONArray("layout")?.let { a ->
                val all = (0 until a.length()).map { PageRef.fromJson(a.getJSONObject(it)) }
                val l = all.filter { it.src < pageCount }
                if (l.isNotEmpty()) { d.layout.clear(); d.layout.addAll(l) }
                // Seiten passten nicht mehr zur PDF: ihre Notizen fallen beim nächsten Sichern weg → Sicherung anlegen
                if (l.size < all.size) d.droppedInk = true
            }
            o.optJSONObject("bookmarks")?.let { b ->
                for (k in b.keys()) k.toIntOrNull()?.let { d.bookmarks[it] = b.getString(k) }
            }
            d.lastId = maxOf(o.optInt("lastId"), d.layout.maxOf { it.id }, if (d.bookmarks.isEmpty()) 0 else d.bookmarks.lastKey())
            d.paper = Paper.fromJson(o.optJSONObject("paper"))
            d.annots = o.optInt("annots", 0) == 1
            d.canvas = o.optInt("canvas", 0) == 1
            o.optJSONObject("meta")?.let { m -> d.meta = m.keys().asSequence().associateWith { k -> m.optString(k, "") } }
            val p = o.optJSONObject("pages") ?: return d
            for (k in p.keys()) {
                val i = k.toIntOrNull() ?: continue
                val po = p.getJSONObject(k)
                val pg = d.page(i)
                pg.marginPt = po.optDouble("margin", 0.0).toFloat()
                pg.marginL = po.optDouble("ml", 0.0).toFloat()
                pg.marginT = po.optDouble("mt", 0.0).toFloat()
                pg.marginB = po.optDouble("mb", 0.0).toFloat()
                pg.paper = Paper.fromJson(po.optJSONObject("paper"))
                po.optJSONArray("sides")?.let { a -> pg.sides = List(4) { Paper.fromJson(a.optJSONObject(it)) } }
                po.optJSONArray("images")?.let { ia ->
                    for (j in 0 until ia.length()) pg.images.add(ImageItem.fromJson(ia.getJSONObject(j)))
                }
                po.optJSONArray("strokes")?.let { sa ->
                    for (j in 0 until sa.length()) pg.strokes.add(Stroke.fromJson(sa.getJSONObject(j)))
                }
                po.optJSONArray("texts")?.let { ta ->
                    for (j in 0 until ta.length()) pg.texts.add(TextBox.fromJson(ta.getJSONObject(j)))
                }
                po.optJSONArray("highlights")?.let { ha ->
                    for (j in 0 until ha.length()) pg.highlights.add(Highlight.fromJson(ha.getJSONObject(j)))
                }
                po.optJSONArray("links")?.let { la ->
                    for (j in 0 until la.length()) runCatching { pg.links.add(PageLink.fromJson(la.getJSONObject(j))) }
                }
            }
            return d
        }
    }
}

/** Eine Änderung = Vorher/Nachher-Stand der betroffenen Seiten (+ ggf. der Seitenfolge). Deckt jede Aktion ab. */
class Edit(val changes: Map<Int, Pair<PageSnap, PageSnap>>, val layout: Pair<List<PageRef>, List<PageRef>>? = null,
           /** Heft-Papier vorher/nachher (null = unverändert). */
           val paper: Pair<Paper?, Paper?>? = null) {
    val pages: Set<Int> get() = changes.keys
    val marginChanged get() = layout != null || paper != null || changes.values.any { (a, b) -> a.marginsDiffer(b) }
}

class History(private val limit: Int = 200) {
    private val undo = ArrayDeque<Edit>()
    private val redo = ArrayDeque<Edit>()
    private var open: HashMap<Int, PageSnap>? = null
    private var openLayout: List<PageRef>? = null
    private var openPaper: Paper? = null

    /** Der letzte Schritt (nur zum Vergleichen: kam seither einer dazu?). */
    val last: Any? get() = undo.lastOrNull()
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    /** Vor einer Änderung aufrufen: merkt sich den Stand der Seite (mehrfach pro Aktion erlaubt). */
    fun touch(doc: DocState, page: Int) {
        val o = open ?: HashMap<Int, PageSnap>().also { open = it }
        if (page !in o) o[page] = doc.page(page).snap()
    }

    /** Vor einer Änderung der Seitenfolge aufrufen. */
    fun touchLayout(doc: DocState) {
        if (openLayout == null) { openLayout = ArrayList(doc.layout); openPaper = doc.paper }
        if (open == null) open = HashMap()
    }

    /** Aktion abschließen. Liefert false, wenn sich nichts geändert hat. */
    fun commit(doc: DocState): Boolean {
        val o = open ?: return false
        open = null
        val ch = o.mapValues { (p, before) -> before to doc.page(p).snap() }.filterValues { (a, b) -> !a.sameAs(b) }
        val lay = openLayout?.let { before -> (before to ArrayList(doc.layout) as List<PageRef>).takeIf { it.first != it.second } }
        val pap = if (openLayout != null && openPaper != doc.paper) openPaper to doc.paper else null
        openLayout = null; openPaper = null
        if (ch.isEmpty() && lay == null && pap == null) return false
        undo.addLast(Edit(ch, lay, pap)); redo.clear()
        if (undo.size > limit) undo.removeFirst()
        return true
    }

    fun undo(doc: DocState): Edit? {
        // ein offener (nie abgeschlossener) Stand würde sich mit dem wiederhergestellten Stand vermischen
        open = null; openLayout = null; openPaper = null
        val e = undo.removeLastOrNull() ?: return null
        e.changes.forEach { (p, ab) -> doc.page(p).restore(ab.first) }
        e.layout?.let { doc.layout.clear(); doc.layout.addAll(it.first) }
        e.paper?.let { doc.paper = it.first }
        redo.addLast(e)
        return e
    }

    fun redo(doc: DocState): Edit? {
        open = null; openLayout = null; openPaper = null
        val e = redo.removeLastOrNull() ?: return null
        e.changes.forEach { (p, ab) -> doc.page(p).restore(ab.second) }
        e.layout?.let { doc.layout.clear(); doc.layout.addAll(it.second) }
        e.paper?.let { doc.paper = it.second }
        undo.addLast(e)
        return e
    }
}

/** Sammelt Striche für [DocState.toJsonText] (nur während dessen toJson auf diesem Thread gesetzt). */
internal class PtsSink(val token: String) { val list = ArrayList<Stroke>() }

/**
 * Fertiger JSON-Text je Seite vom letzten Sichern: unveränderte Seiten werden nicht neu geschrieben
 * (volle Skripte: viele MB bei jedem Sichern). Erkannt wird „unverändert“ an genau denselben Objekten –
 * Striche, Texte, Markierungen und Bilder werden nie an Ort und Stelle geändert, sondern ersetzt
 * (bei Strichen zur Sicherheit auch Punkt-Liste und -Zahl). Von mehreren Threads benutzt.
 */
class PageTextCache {
    private class Entry(val key: Array<Any?>, val text: String)
    private val map = HashMap<Int, Entry>()

    @Synchronized fun get(id: Int, key: Array<Any?>): String? = map[id]?.takeIf { same(it.key, key) }?.text
    @Synchronized fun put(id: Int, key: Array<Any?>, text: String) { map[id] = Entry(key, text) }
    @Synchronized fun retain(ids: Collection<Int>) { map.keys.retainAll(ids.toSet()) }

    private fun same(a: Array<Any?>, b: Array<Any?>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) {
            val x = a[i]; val y = b[i]
            if (x === y) continue
            if ((x is Number || x is String || x is Paper || x is List<*>) && x == y) continue
            return false
        }
        return true
    }
}

/** Merkmale einer Seite für [PageTextCache]: Ränder, Papier und die Elemente selbst (Identität). */
internal fun PageInk.cacheKey(): Array<Any?> {
    val a = arrayOfNulls<Any?>(10 + 3 * strokes.size + texts.size + highlights.size + images.size + links.size)
    a[0] = marginPt; a[1] = marginL; a[2] = marginT; a[3] = marginB; a[4] = paper
    a[5] = strokes.size; a[6] = texts.size; a[7] = highlights.size; a[8] = images.size
    // Papier je Randseite (sonst schriebe das Sichern nach einer Änderung nur daran den alten Stand)
    a[9] = sides
    var k = 10
    for (s in strokes) { a[k++] = s; a[k++] = s.pts; a[k++] = s.n }
    for (x in texts) a[k++] = x
    for (x in highlights) a[k++] = x
    for (x in images) a[k++] = x
    for (x in links) a[k++] = x
    return a
}
internal val fastPts = ThreadLocal<PtsSink?>()

/**
 * Rechtecke zu Gruppen zusammenfassen: alles, was näher als etwa [gap] beieinander liegt, gehört zusammen.
 * Über ein Raster (Zellen der Kantenlänge [gap], Nachbarzellen auch schräg) – linear statt jeder mit jedem.
 * Reihenfolge: von oben nach unten, dann von links nach rechts.
 */
internal fun groupRects(rs: List<RectF>, gap: Float): List<RectF> {
    fun key(x: Int, y: Int) = (x.toLong() shl 32) or (y.toLong() and 0xFFFFFFFFL)
    fun cell(v: Float) = kotlin.math.floor(v / gap).toInt()
    val cells = HashMap<Long, RectF>()
    for (r in rs) {
        // sehr große Objekte: höchstens 64 Zellen je Richtung (Ränder reichen, um Nachbarn zu verbinden)
        val x0 = cell(r.left); val x1 = min(cell(r.right), x0 + 63); val y0 = cell(r.top); val y1 = min(cell(r.bottom), y0 + 63)
        for (x in x0..x1) for (y in y0..y1) cells.getOrPut(key(x, y)) { RectF(r) }.union(r)
    }
    val seen = HashSet<Long>()
    val out = ArrayList<RectF>()
    for (k in cells.keys) {
        if (!seen.add(k)) continue
        val g = RectF(cells[k]!!)
        val q = ArrayDeque<Long>().apply { add(k) }
        while (q.isNotEmpty()) {
            val c = q.removeFirst(); val cx = (c shr 32).toInt(); val cy = c.toInt()
            for (dx in -1..1) for (dy in -1..1) {
                val n = key(cx + dx, cy + dy)
                if (n in cells && seen.add(n)) { g.union(cells[n]!!); q.add(n) }
            }
        }
        out.add(g)
    }
    return out.sortedWith(compareBy({ it.top }, { it.left }))
}
