package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.max

/**
 * Schriften: Liberation Sans (liegt in PdfBox-Android bei, kann Griechisch + Mathe-Zeichen)
 * für Bildschirm UND PDF – dadurch stimmen Breiten und Zeilen exakt überein.
 * Code: Festbreite (im PDF Courier, auf dem Bildschirm Monospace – beide 0.6 em breit).
 */
object Fonts {
    const val SANS_ASSET = "com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf"
    var sans: Typeface = Typeface.SANS_SERIF
        private set
    val mono: Typeface = Typeface.MONOSPACE

    private var loaded = false

    /** Einmal pro Prozess laden (nicht bei jedem Öffnen des Editors). */
    fun init(ctx: Context) {
        FontLib.init(ctx)
        if (loaded) return
        sans = runCatching { Typeface.createFromAsset(ctx.assets, SANS_ASSET) }.getOrDefault(Typeface.SANS_SERIF)
        loaded = sans !== Typeface.SANS_SERIF
    }
}

/**
 * Setzt einen [TextBox]-Inhalt in Läufe (Text an Position) und Linien (Bruchstrich,
 * Wurzelstrich, Unterstreichung). Koordinaten relativ zur linken oberen Ecke, y nach unten.
 *
 * Formel-Syntax (an LaTeX angelehnt, aber nachsichtig):
 *   U_2   R_{ges}   I^2   e^{j\omega t}   \frac{U}{R}   \sqrt{2}   \ul{U}  (komplexe Größe)
 *   \alpha … \omega  \Omega  \phi  \varphi  \Delta  \pi  \mu  \infty  \approx  \le  \ge  \ne
 *   \pm  \cdot  \times  \angle  \int  \sum  \partial  \parallel  \deg
 *   ->  <=  >=  !=  +-  ~=   und  *  wird zu  ·
 */
object TextLayout {
    /** [color] 0 = Textfarbe der Box, sonst eigene Farbe (Syntax-Hervorhebung). [k]: so viel breiter als die Schrift (nur Felder aus früheren Fassungen). */
    class Run(val text: String, val x: Float, val y: Float, val size: Float, val mono: Boolean, val color: Int = 0,
              val bold: Boolean = false, val italic: Boolean = false, val k: Float = 1f)
    /** Gefülltes Rechteck x0..x1 × y ± t/2 (Linien, Ränder, Kästchen). */
    class Rule(val x0: Float, val x1: Float, val y: Float, val t: Float)
    /** [carets]: wo nötig (Tabelle) je Textstelle 0..n: x, Grundlinie. */
    /** Gefüllte Fläche (Tabellenzelle) in eigener Farbe, liegt unter dem Text. */
    class Fill(val l: Float, val t: Float, val r: Float, val b: Float, val color: Int)
    /** [carets]: wo nötig (Tabelle) je Textstelle 0..n: x, Grundlinie. [cols]: Tabelle – x der Spaltengrenzen. */
    class Laid(val runs: List<Run>, val rules: List<Rule>, val width: Float, val height: Float, val codeBox: Boolean,
               val carets: FloatArray? = null, val fills: List<Fill> = emptyList(), val cols: FloatArray? = null, val rows: FloatArray? = null)

    // Formatierung (Bits in [TextBox.spans])
    const val BOLD = 1
    const val ITALIC = 2
    const val UNDER = 4
    const val STRIKE = 8
    /** eigene Farbe: Bit gesetzt, RGB in den oberen 24 Bits */
    const val COLORED = 16
    fun colorOf(f: Int): Int = if (f and COLORED != 0) (0xFF000000.toInt() or (f ushr 8)) else 0
    fun withColor(f: Int, rgb: Int?): Int = if (rgb == null) f and 0xFF and COLORED.inv() else (f and 0xFF) or COLORED or ((rgb and 0xFFFFFF) shl 8)
    /** Zeilenanfang: Kästchen offen/abgehakt (wird als Kästchen gezeichnet, nicht als Zeichen) */
    const val BOX_OPEN = '\u2610'
    const val BOX_DONE = '\u2611'
    /** Schräglage kursiver Schrift (Bildschirm und PDF gleich) */
    const val SLANT = 0.21f

    const val LINE = 1.25f
    /** Zum Messen und Zeichnen getippter Texte: genaue Buchstabenbreiten ohne Unterschneidung, wie in der PDF und am PC. */
    fun paint() = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { fontFeatureSettings = "'kern' 0" }
    private val exact = paint()
    /** So maßen Fassungen bis 0.43: jeder Buchstabe auf ganze Punkt gerundet. */
    private val rounded = Paint(Paint.ANTI_ALIAS_FLAG)

    fun measure(s: String, size: Float, mono: Boolean): Float = width(s, size, mono, face.get()?.old == true)

    /** Auch vom Export im Hintergrund gerufen: der gemeinsame Paint darf nicht gleichzeitig umgestellt werden. */
    @Synchronized
    private fun width(s: String, size: Float, mono: Boolean, old: Boolean): Float {
        val p = if (old) rounded else exact
        // groß messen: measureText rundet das Ergebnis auf ganze Einheiten auf
        val z = if (old) 1f else 64f
        p.typeface = if (mono) Fonts.mono else (face.get()?.type ?: Fonts.sans)
        p.textSize = size * z
        return p.measureText(s) / z
    }

    /** Wie weit die ersten [n] Zeichen von [r] reichen, so wie sie gezeichnet werden. */
    fun reach(r: Run, n: Int): Float = r.k * width(r.text.substring(0, n), r.size, r.mono, false)

    /** Schrift des gerade gesetzten Textfelds (je Thread). [old] = aus einer Fassung bis 0.43, siehe [FontLib]. */
    private class Face(val type: Typeface, val old: Boolean)
    private val face = ThreadLocal<Face?>()

    fun layout(t: TextBox): Laid = withFont(t) { layoutInner(t) }

    /** Solange [f] läuft, wird mit der Schrift des Textfelds [t] gemessen. */
    fun <R> withFont(t: TextBox, f: () -> R): R {
        val prev = face.get()
        face.set(Face(FontLib.typeface(t.font), t.font.isEmpty() && t.kind.hasFont))
        try { return f() } finally { face.set(prev) }
    }

    private fun layoutInner(t: TextBox): Laid = when (t.kind) {
        TextKind.TEXT -> rich(t)
        TextKind.TABLE -> table(t)
        TextKind.NOTE -> note(t.size)
        TextKind.GRAPH -> GraphRender.geo(t.text).bounds.let { b -> val k = t.size / 12f; Laid(emptyList(), emptyList(), b.width() * k, b.height() * k, false) }
        TextKind.CODE -> code(t.text, t.size, Syntax.Lang.of(t.lang))
        // beim Live-Tippen ist die Formel oft halb fertig (rac{…) – nie abstürzen
        TextKind.FORMULA -> runCatching { formula(t.text, t.size) }.getOrElse { plain(t.text, t.size) }
    }

    /** Zeichen-Bits aus [TextBox.spans]. */
    private fun flagsOf(t: TextBox): IntArray {
        val flags = IntArray(t.text.length)
        var k = 0
        while (k + 2 < t.spans.size) {
            for (i in t.spans[k].coerceAtLeast(0) until t.spans[k + 1].coerceAtMost(t.text.length)) flags[i] = flags[i] or t.spans[k + 2]
            k += 3
        }
        return flags
    }

    /** Wo der Text einer Zeile beginnt (hinter einem Kästchen) und wie breit sie ist. */
    private fun lead(line: String) = line.length - line.trimStart(' ').length
    private fun boxed(line: String) = line.getOrNull(lead(line)).let { it == BOX_OPEN || it == BOX_DONE }
    private fun lineWidth(line: String, size: Float): Float {
        if (!boxed(line)) return measure(line, size, false)
        val n = lead(line)
        return measure(line.substring(0, n), size, false) + size * 0.95f + measure(line.substring(if (line.length > n + 1 && line[n + 1] == ' ') n + 2 else n + 1), size, false)
    }

    /**
     * Eine Zeile setzen: Kästchen am Anfang, Stücke gleicher Formatierung, Unter-/Durchstreichen als Linien.
     * [at] = Stelle der Zeile im ganzen Text (für Formatierung und Cursor-Lagen).
     */
    private fun layLine(line: String, at: Int, flags: IntArray, size: Float, x: Float, base: Float,
                        runs: MutableList<Run>, rules: MutableList<Rule>, carets: FloatArray) {
        val lw = max(size * 0.06f, 0.4f)
        var x0 = x; var from = 0
        if (boxed(line)) {
            // Einrückung davor: Leerzeichen wie Text, dann das Kästchen
            val n = lead(line)
            val ix = x + measure(line.substring(0, n), size, false)
            for (k in 0..n) { carets[2 * (at + k)] = x + measure(line.substring(0, k), size, false); carets[2 * (at + k) + 1] = base }
            val bs = size * 0.62f; val bx = ix + size * 0.06f; val top = base - size * 0.64f
            rules.add(Rule(bx, bx + bs, top + lw / 2, lw)); rules.add(Rule(bx, bx + bs, top + bs - lw / 2, lw))
            rules.add(Rule(bx, bx + lw, top + bs / 2, bs)); rules.add(Rule(bx + bs - lw, bx + bs, top + bs / 2, bs))
            if (line[n] == BOX_DONE) { val ins = bs * 0.24f; rules.add(Rule(bx + ins, bx + bs - ins, top + bs / 2, bs - 2 * ins)) }
            x0 = ix + size * 0.95f; from = if (line.length > n + 1 && line[n + 1] == ' ') n + 2 else n + 1
            for (k in n + 1 until from) { carets[2 * (at + k)] = x0; carets[2 * (at + k) + 1] = base }
            // Leerzeichen der Einrückung als eigenes (leeres) Stück, damit die Zeile vollständig ist
            runs.add(Run(line.substring(0, n), x, base, size, false))
        }
        for (k in from..line.length) {
            carets[2 * (at + k)] = x0 + measure(line.substring(from, k), size, false)
            carets[2 * (at + k) + 1] = base
        }
        var i = from
        while (true) {
            val f = if (i < line.length) flags.getOrElse(at + i) { 0 } else 0
            var j = i
            while (j < line.length && flags.getOrElse(at + j) { 0 } == f) j++
            val sx = carets[2 * (at + i)]; val ex = carets[2 * (at + j)]
            fun put(a: Int, b: Int, k: Float) = runs.add(Run(line.substring(a, b), carets[2 * (at + a)], base, size, false, colorOf(f), f and BOLD != 0, f and ITALIC != 0, k))
            if (face.get()?.old != true || i == j) put(i, j, 1f)
            else {
                // früheres Feld: jedes Wort bleibt, wo es war, nur seine Buchstaben stehen gleichmäßig darin
                var a = i
                while (a < j) {
                    var b = a; while (b < j && line[b] != ' ') b++
                    var n = b; while (n < j && line[n] == ' ') n++
                    val x1 = carets[2 * (at + a)]; val w = width(line.substring(a, b), size, false, false)
                    val k = if (w > 0f) ((carets[2 * (at + b)] - x1) / w).coerceIn(0.5f, 2f) else 1f
                    for (c in a + 1 until b) carets[2 * (at + c)] = x1 + k * width(line.substring(a, c), size, false, false)
                    put(a, n, k); a = n
                }
            }
            if (f and UNDER != 0 && j > i) rules.add(Rule(sx, ex, base + size * 0.13f, lw))
            if (f and STRIKE != 0 && j > i) rules.add(Rule(sx, ex, base - size * 0.3f, lw))
            if (j >= line.length) break
            i = j
        }
    }

    /** Fließtext mit Formatierung und Kästchen-Zeilen. Breiten: wie ohne Formatierung (fett/kursiv nur gezeichnet). */
    private fun rich(t: TextBox): Laid {
        // ein Tabulator (eingefügt) ist hier eine Lücke; keine Schrift hat dafür ein Zeichen
        val size = t.size; val text = t.text.replace('\t', ' ')
        val flags = flagsOf(t)
        val runs = ArrayList<Run>(); val rules = ArrayList<Rule>()
        val carets = FloatArray(2 * (text.length + 1))
        var w = 0f; var at = 0
        val lines = text.split('\n')
        var row = 0
        for (line in lines) {
            // feste Breite: lange Zeilen brechen an Leerzeichen um (zu lange Wörter mittendrin)
            val parts = if (t.wrapW > 0f) wrap(line, size, t.wrapW) else listOf(0 until line.length)
            for (pr in parts) {
                val piece = line.substring(pr.first, pr.last + 1)
                layLine(piece, at + pr.first, flags, size, 0f, row * size * LINE + size * 0.92f, runs, rules, carets)
                w = max(w, lineWidth(piece.trimEnd(' '), size))
                row++
            }
            at += line.length + 1
        }
        return Laid(runs, rules, max(w, size * 0.5f), max(row, 1) * size * LINE, false, carets)
    }

    /** Stelle, an der der Cursor stehen kann (nicht zwischen den Hälften eines Emojis), mit Zeile und Spalte der Tabelle (sonst 0). */
    private class Stop(val i: Int, val row: Int, val col: Int)
    private fun stops(t: TextBox): List<Stop> {
        var r = 0; var c = 0
        return (0..t.text.length).mapNotNull { i ->
            if (i > 0 && t.kind == TextKind.TABLE) when (t.text[i - 1]) { '\n' -> { r++; c = 0 }; '\t' -> c++ }
            if (i < t.text.length && t.text[i].isLowSurrogate()) null else Stop(i, r, c)
        }
    }

    /**
     * Textstelle, die einem Tipp bei ([x], [y]) im Feld am nächsten liegt: erst die Zelle, dann die Zeile, dann der Buchstabe –
     * rechts neben einer kurzen Zeile also ihr Ende und nicht die längere darüber. [at]: x und Grundlinie einer Stelle.
     */
    fun indexAt(t: TextBox, x: Float, y: Float, at: (Int) -> Pair<Float, Float>): Int {
        val l = t.layout()
        fun slot(edges: FloatArray?, v: Float) = edges?.drop(1)?.dropLast(1)?.count { v >= it } ?: 0
        val row = slot(l.rows, y).let { r -> stops(t).filter { it.row == r } }
        val col = minOf(slot(l.cols, x), row.maxOf { it.col })
        // Formel: Brüche und Indizes sind keine Zeilen, dort zählt nur die Nähe
        val w = if (t.kind == TextKind.FORMULA) 3f else 1000f
        return row.filter { it.col == col }.minBy { s -> at(s.i).let { (cx, base) -> abs(base - t.size * 0.35f - y) * w + abs(cx - x) } }.i
    }

    /** Taste hoch/runter ([dir] = -1/1): in die nächste Zeile, wie man sie sieht; in der Tabelle in derselben Spalte. */
    fun lineStep(t: TextBox, from: Int, dir: Int, at: (Int) -> Pair<Float, Float>): Int {
        val (x, y) = at(from); val all = stops(t); val col = all.last { it.i <= from }.col
        return all.filter { it.col == col }.map { it.i to at(it.i) }.filter { (_, p) -> (p.second - y) * dir > 0.01f }
            .minWithOrNull(compareBy({ (_, p) -> (p.second - y) * dir }, { (_, p) -> abs(p.first - x) }))?.first ?: from
    }

    /** Taste Pos1/Ende ([dir] = -1/1): Rand der Zeile, wie man sie sieht – auch wo der Text von selbst umbricht; in der Tabelle der der Zelle. */
    fun lineEdge(t: TextBox, from: Int, dir: Int, at: (Int) -> Pair<Float, Float>): Int {
        val y = at(from).second; var i = from
        while (true) {
            val c = t.text.getOrNull(if (dir < 0) i - 1 else i) ?: return i
            if (c == '\n' || c == '\t' && t.kind == TextKind.TABLE || t.kind != TextKind.FORMULA && at(i + dir).second != y) return i
            i += dir
        }
    }

    /** Notiz: nur ein Symbol (Blatt mit Zeilen); der Text öffnet sich beim Antippen. */
    private fun note(size: Float): Laid {
        // feste Größe – die Schriftgröße betrifft nur den Notiztext, nicht das Symbol
        val s = TextBox.NOTE_ICON_PT
        val lw = max(s / TextBox.NOTE_ICON * 0.08f, 0.5f)
        val rules = arrayListOf(
            Rule(0f, s, lw / 2, lw), Rule(0f, s, s - lw / 2, lw),
            Rule(0f, lw, s / 2, s), Rule(s - lw, s, s / 2, s),
        )
        for (k in 1..3) rules.add(Rule(s * 0.22f, s * (if (k == 3) 0.58f else 0.78f), s * (0.08f + 0.21f * k), lw))
        return Laid(emptyList(), rules, s, s, false)
    }

    /** Tab außerhalb einer Tabelle */
    const val INDENT = "    "
    /** Zeilenumbruch innerhalb einer Tabellenzelle (Enter in der Zelle) */
    const val CELL_BREAK = ' '

    /**
     * Tabelle: Zeilen durch Zeilenumbruch, Zellen durch Tab getrennt, in einer Zelle mehrere Zeilen ([CELL_BREAK]);
     * Zellen können alles, was Text kann (Formatierung, Kästchen, Listen). Spalten so breit wie ihr längster Inhalt.
     */
    /**
     * Zeile einer Zelle auf [w] umbrechen: Stücke (von, bis) – an Leerzeichen, ein zu langes Wort zur Not mittendrin.
     * [w] <= 0: kein Umbruch.
     */
    private fun wrap(line: String, size: Float, w: Float): List<IntRange> {
        if (w <= 0f || lineWidth(line, size) <= w) return listOf(0 until line.length)
        val out = ArrayList<IntRange>()
        var s = 0
        while (s < line.length) {
            var e = s; var lastBreak = -1
            while (e < line.length) {
                val part = line.substring(s, e + 1)
                if ((if (s == 0) lineWidth(part, size) else measure(part, size, false)) > w && e > s) break
                if (line[e] == ' ') lastBreak = e + 1
                e++
            }
            if (e < line.length && lastBreak > s) e = lastBreak
            // ein Emoji besteht aus zwei Hälften und bleibt ganz
            else if (e < line.length && line[e].isLowSurrogate()) { if (e - 1 > s) e-- else e++ }
            out.add(s until e)
            s = e
        }
        return out
    }

    /**
     * Tabelle: Zeilen durch Zeilenumbruch, Zellen durch Tab getrennt, in einer Zelle mehrere Zeilen ([CELL_BREAK]);
     * Zellen können alles, was Text kann (Formatierung, Kästchen, Listen). Spalten so breit wie ihr längster Inhalt –
     * oder fest ([TableStyle.widths]), dann bricht der Text in der Zelle um. Füllfarben je Zelle.
     */
    private fun table(t: TextBox): Laid {
        val size = t.size; val text = t.text
        val st = t.table
        val flags = flagsOf(t)
        val rows = text.split('\n').map { it.split('\t') }
        val cols = rows.maxOf { it.size }
        val pad = size * 0.4f
        val lh = size * LINE
        val colW = FloatArray(cols) { j ->
            val fixed = st?.width(j) ?: 0f
            if (fixed > 0f) max(fixed, size * 1.5f)
            else max(size * 2.5f, rows.maxOf { r -> r.getOrNull(j)?.split(CELL_BREAK)?.maxOf { lineWidth(it, size) } ?: 0f }) + 2 * pad
        }
        val xs = FloatArray(cols + 1); for (j in 0 until cols) xs[j + 1] = xs[j] + colW[j]
        // je Zelle: Zeilen der Zelle, jede umgebrochen
        val pieces = rows.map { r -> r.mapIndexed { j, cell ->
            val inner = if ((st?.width(j) ?: 0f) > 0f) colW[j] - 2 * pad else 0f
            cell.split(CELL_BREAK).map { line -> line to wrap(line, size, inner) }
        } }
        val rowH = pieces.mapIndexed { ri, r -> max(r.maxOf { cell -> cell.sumOf { it.second.size } } * lh + pad, st?.height(ri) ?: 0f) }
        val runs = ArrayList<Run>(); val rules = ArrayList<Rule>(); val fills = ArrayList<Fill>()
        val carets = FloatArray(2 * (text.length + 1))
        var at = 0; var top = 0f
        pieces.forEachIndexed { ri, r ->
            for (j in 0 until cols) st?.fill(ri, j)?.let { fills.add(Fill(xs[j], top, xs[j + 1], top + rowH[ri], it)) }
            r.forEachIndexed { j, cell ->
                var li = 0
                for ((line, segs) in cell) {
                    for (sg in segs) {
                        layLine(line.substring(sg.first, sg.last + 1), at + sg.first, flags, size, xs[j] + pad,
                            top + pad / 2 + li * lh + size * 0.92f, runs, rules, carets)
                        li++
                    }
                    at += line.length + 1
                }
            }
            top += rowH[ri]
        }
        val wTot = xs[cols]; val hTot = top
        val lw = if (st != null && st.lineWidth > 0f) st.lineWidth else max(size * 0.05f, 0.4f)
        var y = 0f
        rules.add(Rule(0f, wTot, 0f, lw))
        for (h in rowH) { y += h; rules.add(Rule(0f, wTot, y, lw)) }
        for (j in 0..cols) rules.add(Rule(xs[j] - lw / 2, xs[j] + lw / 2, hTot / 2, hTot + lw))
        val ys = FloatArray(rowH.size + 1); for (k in rowH.indices) ys[k + 1] = ys[k] + rowH[k]
        return Laid(runs, rules, wTot, hTot, false, carets, fills, xs, ys)
    }

    private fun plain(text: String, size: Float): Laid {
        val runs = ArrayList<Run>()
        var w = 0f
        val lines = text.split('\n')
        lines.forEachIndexed { k, l ->
            runs.add(Run(l, 0f, k * size * LINE + size * 0.92f, size, false))
            w = max(w, measure(l, size, false))
        }
        return Laid(runs, emptyList(), max(w, size * 0.5f), lines.size * size * LINE, false)
    }

    private fun code(text: String, size: Float, lang: Syntax.Lang): Laid {
        val pad = size * 0.55f
        val lh = size * 1.3f
        val lines = text.replace("\t", INDENT).split('\n')
        val runs = ArrayList<Run>()
        var w = 0f
        val inBlock = BooleanArray(1)
        lines.forEachIndexed { k, l ->
            // Festbreite: jedes Zeichen 0.6 em -> Stücke einfach hintereinander setzen
            var col = 0
            for ((t, c) in Syntax.tokens(l, lang, inBlock)) {
                runs.add(Run(t, pad + col * size * 0.6f, pad + k * lh + size * 0.85f, size, true, c))
                col += t.length
            }
            w = max(w, size * 0.6f * l.length)
        }
        return Laid(runs, emptyList(), w + 2 * pad, lines.size * lh + 2 * pad - (lh - size * 1.1f), true)
    }

    // ---------------------------------------------------------------- Formeln

    private val commands = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε", "varepsilon" to "ε",
        "zeta" to "ζ", "eta" to "η", "theta" to "θ", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν",
        "xi" to "ξ", "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "phi" to "φ", "varphi" to "φ",
        "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π",
        "Sigma" to "Σ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        "infty" to "∞", "approx" to "≈", "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "ne" to "≠", "neq" to "≠",
        "pm" to "±", "cdot" to "·", "times" to "×", "angle" to "∠", "int" to "∫", "sum" to "∑", "prod" to "∏",
        "partial" to "∂", "nabla" to "∇", "parallel" to "‖", "deg" to "°", "to" to "→", "Rightarrow" to "⇒",
        "sim" to "~", "equiv" to "≡", "propto" to "∝", "in" to "∈", "hbar" to "ħ",
    )

    private val shortcuts = listOf("->" to "→", "<=" to "≤", ">=" to "≥", "!=" to "≠", "+-" to "±", "~=" to "≈", "=>" to "⇒")

    /** Kasten: Breite, Höhe über/unter Grundlinie, Inhalt relativ zur Grundlinie. */
    private class Box(var w: Float = 0f, var asc: Float = 0f, var desc: Float = 0f) {
        val runs = ArrayList<Run>()
        val rules = ArrayList<Rule>()

        fun place(b: Box, dx: Float, dy: Float) {
            b.runs.forEach { runs.add(Run(it.text, it.x + dx, it.y + dy, it.size, false)) }
            b.rules.forEach { rules.add(Rule(it.x0 + dx, it.x1 + dx, it.y + dy, it.t)) }
            asc = max(asc, b.asc - dy); desc = max(desc, b.desc + dy)
        }
    }

    private class Parser(val s: String) {
        var i = 0
        fun peek() = if (i < s.length) s[i] else '\u0000'
        fun end() = i >= s.length
    }

    fun formula(text: String, size: Float): Laid {
        val runs = ArrayList<Run>()
        val rules = ArrayList<Rule>()
        var y = 0f
        var w = 0f
        for (line in text.split('\n')) {
            var src = line
            shortcuts.forEach { (a, b) -> src = src.replace(a, b) }
            src = src.replace('*', '·')
            // etwas Luft um Relationszeichen, wie im Formelsatz üblich
            for (op in listOf("=", "≈", "≤", "≥", "≠", "→", "⇒")) src = src.replace(op, " $op ")
            src = src.replace(Regex(" {2,}"), " ").trim()
            val b = expr(Parser(src), size, stopAtBrace = false)
            val asc = max(b.asc, size * 0.8f); val desc = max(b.desc, size * 0.25f)
            val base = y + asc
            b.runs.forEach { runs.add(Run(it.text, it.x, it.y + base, it.size, false)) }
            b.rules.forEach { rules.add(Rule(it.x0, it.x1, it.y + base, it.t)) }
            w = max(w, b.w)
            y = base + desc + size * 0.25f
        }
        return Laid(runs, rules, max(w, size * 0.5f), y, false)
    }

    /** ∠ fehlt in Liberation Sans: als Winkel aus Strichen setzen (Bildschirm und PDF gleich). */
    private fun angle(size: Float): Box {
        val w = size * 0.62f
        val b = Box(w + size * 0.14f, size * 0.7f, size * 0.05f)
        val t = max(size * 0.06f, 0.45f)
        b.rules.add(Rule(size * 0.06f, size * 0.06f + w, 0f, t))
        // schräger Schenkel als feine Treppe (Regeln sind waagrechte Striche)
        val steps = 14
        for (k in 0 until steps) {
            val f = k / steps.toFloat()
            val x0 = size * 0.06f + f * w * 0.55f
            b.rules.add(Rule(x0, x0 + w * 0.06f, -f * size * 0.62f, t))
        }
        return b
    }

    private fun text(s: String, size: Float): Box {
        val b = Box(measure(s, size, false), size * 0.78f, size * 0.22f)
        b.runs.add(Run(s, 0f, 0f, size, false))
        return b
    }

    private fun expr(p: Parser, size: Float, stopAtBrace: Boolean): Box {
        val out = Box(0f, size * 0.7f, size * 0.2f)
        val buf = StringBuilder()
        fun flush() {
            if (buf.isEmpty()) return
            val t = text(buf.toString(), size)
            out.place(t, out.w, 0f); out.w += t.w
            buf.clear()
        }
        while (!p.end()) {
            val c = p.peek()
            if (c == '}' && stopAtBrace) { p.i++; break }
            if (c == '_' || c == '^') {
                // Hoch/Tief an das letzte Zeichen hängen
                p.i++
                flush()
                val small = max(size * 0.7f, 5f)
                val g = group(p, small)
                val dy = if (c == '_') size * 0.28f else -size * 0.42f
                out.place(g, out.w, dy); out.w += g.w
                continue
            }
            val atom = atom(p, size)
            if (atom == "∠") { flush(); val b = angle(size); out.place(b, out.w, 0f); out.w += b.w; continue }
            if (atom is String) buf.append(atom)
            else { flush(); val b = atom as Box; out.place(b, out.w, 0f); out.w += b.w }
        }
        flush()
        return out
    }

    /** Ein Zeichen, ein \befehl (-> String) oder eine Konstruktion (-> Box). */
    private fun atom(p: Parser, size: Float): Any {
        val c = p.peek()
        if (c == '{') { p.i++; return expr(p, size, stopAtBrace = true) }
        if (c != '\\') { p.i++; return c.toString() }
        p.i++
        val start = p.i
        while (!p.end() && p.peek().isLetter()) p.i++
        val name = p.s.substring(start, p.i)
        if (name.isEmpty()) { if (!p.end()) p.i++; return p.s[p.i - 1].toString() }
        return when (name) {
            "frac" -> frac(group(p, size * 0.85f), group(p, size * 0.85f), size)
            "sqrt" -> {
                // \sqrt[n]{x}: Index klein links oben am Wurzelzeichen
                val idx = if (p.peek() == '[') {
                    val close = p.s.indexOf(']', p.i)
                    if (close < 0) null else p.s.substring(p.i + 1, close).also { p.i = close + 1 }
                } else null
                val inner = sqrt(group(p, size), size)
                if (idx.isNullOrEmpty()) inner else rootIndex(expr(Parser(idx), size * 0.55f, stopAtBrace = false), inner, size)
            }
            "ul", "underline", "underl" -> underline(group(p, size), size)
            "boxed" -> framed(group(p, size), size)
            else -> commands[name] ?: "\\$name"
        }
    }

    private fun group(p: Parser, size: Float): Box {
        if (p.peek() == '{') { p.i++; return expr(p, size, stopAtBrace = true) }
        if (p.end()) return Box()
        val a = atom(p, size)
        return if (a is String) text(a, size) else a as Box
    }

    private fun frac(num: Box, den: Box, size: Float): Box {
        val pad = size * 0.12f
        val w = max(num.w, den.w) + 2 * pad
        val axis = size * 0.28f
        val gap = size * 0.12f
        val b = Box(w)
        b.place(num, (w - num.w) / 2, -axis - gap - num.desc)
        b.place(den, (w - den.w) / 2, -axis + gap + den.asc)
        b.rules.add(Rule(0f, w, -axis, max(size * 0.05f, 0.4f)))
        b.w = w + size * 0.08f
        return b
    }

    private fun sqrt(inner: Box, size: Float): Box {
        val sign = text("√", size)
        val b = Box()
        b.place(sign, 0f, 0f)
        val x0 = sign.w
        b.place(inner, x0 + size * 0.05f, 0f)
        val top = -max(inner.asc, size * 0.72f) - size * 0.08f
        b.rules.add(Rule(x0 - size * 0.02f, x0 + inner.w + size * 0.1f, top, max(size * 0.05f, 0.4f)))
        b.asc = max(b.asc, -top + size * 0.05f)
        b.w = x0 + inner.w + size * 0.15f
        return b
    }

    /** Wurzel mit Index: Index klein oben links, die Wurzel rückt so weit nach rechts, dass er Platz hat. */
    private fun rootIndex(idx: Box, root: Box, size: Float): Box {
        val shift = max(0f, idx.w - size * 0.3f)
        val b = Box()
        b.place(idx, 0f, -size * 0.42f)
        b.place(root, shift, 0f)
        b.w = shift + root.w
        return b
    }

    /** Rahmen um [inner] (Rechner: voriges Ergebnis als Kästchen, wie bei CalcES). */
    private fun framed(inner: Box, size: Float): Box {
        val pad = size * 0.14f
        val t = max(size * 0.05f, 0.4f)
        val b = Box()
        b.place(inner, pad, 0f)
        val top = -max(inner.asc, size * 0.72f) - pad * 0.6f
        val bot = max(inner.desc, size * 0.2f) + pad * 0.6f
        val w = inner.w + 2 * pad
        val mid = (top + bot) / 2; val h = bot - top
        b.rules.add(Rule(0f, w, top, t)); b.rules.add(Rule(0f, w, bot, t))
        b.rules.add(Rule(0f, t, mid, h)); b.rules.add(Rule(w - t, w, mid, h))
        b.asc = max(b.asc, -top + t); b.desc = max(b.desc, bot + t)
        b.w = w + size * 0.12f
        return b
    }

    private fun underline(inner: Box, size: Float): Box {
        val b = Box()
        b.place(inner, 0f, 0f)
        val y = max(inner.desc, size * 0.12f) + size * 0.04f
        b.rules.add(Rule(0f, inner.w, y, max(size * 0.05f, 0.4f)))
        b.desc = max(b.desc, y + size * 0.05f)
        b.w = inner.w
        return b
    }
}
