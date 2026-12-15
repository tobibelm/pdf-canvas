package de.belm.pdfcanvas

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Formel-Aufbau aus der Lage der Striche: Googles Erkenner liefert nur Text in einer Zeile, Brüche und Wurzeln sieht er nicht.
 * Hier werden sie vorher an der Geometrie gefunden (Bruchstrich mit Strichen darüber und darunter, Wurzelzeichen mit
 * Strichen unter dem Dach); jeder Teil wird einzeln erkannt und zu „(a)/(b)“ bzw. „√(a)“ (und als Formel „\frac{a}{b}“) zusammengesetzt.
 */
internal object MathLayout {
    sealed class Node
    class Leaf(val strokes: List<Stroke>) : Node()
    class Frac(val num: List<Node>, val den: List<Node>) : Node()
    /** [index]: kleine Zahl links oben am Wurzelzeichen (³√8); leer = Quadratwurzel. */
    class Root(val inner: List<Node>, val index: List<Node> = emptyList()) : Node()
    /** Hoch- ([sup]) bzw. Tiefgestelltes direkt hinter dem davor stehenden Zeichen (x², U₁, R_ges). */
    class Script(val sup: Boolean, val inner: List<Node>) : Node()
    /** Malpunkt, an der Lage erkannt (die Erkennung verschluckt ihn gern oder liest ihn als Dezimalpunkt). */
    object Dot : Node()

    class Out(val calc: String, val tex: String)

    private fun cx(s: Stroke) = (s.minX + s.maxX) / 2
    private fun cy(s: Stroke) = (s.minY + s.maxY) / 2
    private fun w(s: Stroke) = s.maxX - s.minX
    private fun h(s: Stroke) = s.maxY - s.minY
    private fun flat(s: Stroke) = w(s) >= 2.5f * max(1f, h(s))

    private class Found(val width: Float, val left: List<Stroke>, val right: List<Stroke>, val build: () -> Node)

    /** Striche in Aufbau zerlegen; ohne Bruch/Wurzel nur ein einziges [Leaf]. */
    fun parse(strokes: List<Stroke>): List<Node> {
        if (strokes.isEmpty()) return emptyList()
        val f = listOfNotNull(root(strokes), fraction(strokes)).maxByOrNull { it.width }
        if (f != null) return parse(f.left) + f.build() + parse(f.right)
        val dot = mulDot(strokes) ?: return scripts(strokes)
        val rest = strokes.filter { it !== dot }
        // „<=“: ein Strich genau über dem Punkt zählt links – vorher fiel er aus beiden Hälften und war weg
        return parse(rest.filter { cx(it) <= cx(dot) }) + Dot + parse(rest.filter { cx(it) > cx(dot) })
    }

    /**
     * Malpunkt: winziger Strich etwa auf halber Zeichenhöhe, mit Zeichen links und rechts. Ein Dezimalpunkt sitzt unten,
     * ein i-Punkt bzw. die Punkte von „÷“ über/unter einem anderen Strich – die zählen nicht.
     */
    private fun mulDot(all: List<Stroke>): Stroke? {
        val big = all.filter { max(w(it), h(it)) > 4f }
        if (big.size < 2) return null
        val hs = big.map { h(it) }.filter { it > 4f }.sorted()
        if (hs.isEmpty()) return null
        val lineH = hs[hs.size / 2]
        for (s in all) {
            if (max(w(s), h(s)) > 0.45f * lineH) continue
            val x = cx(s); val y = cy(s)
            // Doppelpunkt / „÷“: ein zweiter Punkt direkt darüber oder darunter
            if (all.any { it !== s && max(w(it), h(it)) <= 0.45f * lineH && abs(cx(it) - x) < 0.3f * lineH && abs(cy(it) - y) in (0.25f * lineH)..(1.5f * lineH) }) continue
            if (all.any { it !== s && max(w(it), h(it)) > 0.3f * lineH && x > it.minX - 0.12f * lineH && x < it.maxX + 0.12f * lineH }) continue   // i-/j-Punkt, Punkte von ÷
            val near = all.filter { it !== s && max(w(it), h(it)) > 0.3f * lineH && !flat(it) && abs(cx(it) - x) < 3f * lineH }
            val left = near.filter { it.maxX <= x }; val right = near.filter { it.minX >= x }
            if (left.isEmpty() || right.isEmpty()) continue
            val top = near.minOf { it.minY }; val bot = near.maxOf { it.maxY }; val bh = bot - top
            if (bh <= 0f || y < top + 0.25f * bh || y > bot - 0.25f * bh) continue
            return s
        }
        return null
    }

    fun isPlain(nodes: List<Node>) = nodes.size == 1 && nodes[0] is Leaf
    /** Nur Hoch-/Tiefgestelltes gefunden (kein Bruch, keine Wurzel, kein Mal): kann auch wackelnder Text sein. */
    fun onlyScripts(nodes: List<Node>) = nodes.all { it is Leaf || it is Script }

    /** Bruchstrich: lang, flach, mit Strichen darüber und darunter (kein Minus, kein „=“, kein „÷“). */
    private fun fraction(all: List<Stroke>): Found? {
        var best: Found? = null
        for (bar in all) {
            if (!flat(bar) || w(bar) < 7f) continue
            val t = 0.1f * w(bar) + 3f
            val reach = max(0.8f * w(bar), 30f)
            fun under(s: Stroke) = cx(s) in (bar.minX - t)..(bar.maxX + t)
            fun crosses(s: Stroke) = s.minY < bar.minY && s.maxY > bar.maxY && h(s) > 3f * max(1f, h(bar))   // „+“: der senkrechte Strich geht durch den Waagrechten
            val num = all.filter { it !== bar && under(it) && cy(it) < cy(bar) && it.maxY >= bar.minY - reach && !crosses(it) }
            val den = all.filter { it !== bar && under(it) && cy(it) > cy(bar) && it.minY <= bar.maxY + reach && !crosses(it) }
            fun real(g: List<Stroke>): Boolean {
                if (g.isEmpty()) return false
                val b = bounds(g); val size = max(b[2] - b[0], b[3] - b[1])
                return size >= max(6f, 0.2f * w(bar))   // zwei Punkte eines „÷“ zählen nicht
            }
            if (!real(num) || !real(den)) continue
            // darüber/darunter muss ein richtiges Zeichen stehen, nicht nur ein weiterer flacher Strich (so ist „=“ kein Bruch)
            if (num.all { flat(it) } || den.all { flat(it) }) continue
            // Bruchstrich liegt mittig zwischen Zähler und Nenner; eine Unterstreichung klebt an ihrem Text und hat die nächste Zeile weit darunter
            // ein einzelner, am Strich hängender Schaft (Querbalken eines „T“ mit Zeichen in der Zeile darüber) ist kein Nenner
            if (den.size == 1 && den[0].minY - bar.maxY < 1f && h(den[0]) > 2f * w(den[0])) continue
            val gapUp = max(0f, bar.minY - num.maxOf { it.maxY }); val gapDown = max(0f, den.minOf { it.minY } - bar.maxY)
            if (max(gapUp, gapDown) > 6f * max(4f, min(gapUp, gapDown))) continue
            val rest = all.filter { it !== bar && it !in num && it !in den }
            val found = Found(w(bar), rest.filter { cx(it) < cx(bar) }, rest.filter { cx(it) >= cx(bar) }) { Frac(parse(num), parse(den)) }
            if (best == null || found.width > best.width) best = found
        }
        return best
    }

    private fun bounds(g: List<Stroke>) = floatArrayOf(g.minOf { it.minX }, g.minOf { it.minY }, g.maxOf { it.maxX }, g.maxOf { it.maxY })

    /** Wurzelzeichen: erst kurz nach unten, dann hoch zum Dach (das Dach im selben Strich oder als eigener Strich). */
    private fun root(all: List<Stroke>): Found? {
        var best: Found? = null
        for (sign in all) {
            val n = sign.n
            val hh = h(sign)
            if (n < 5 || hh < 8f) continue
            var k = 0
            for (i in 0 until n) if (sign.y(i) > sign.y(k)) k = i
            if (k < 2 || k > n - 3) continue
            if (sign.y(0) > sign.y(k) - 0.15f * hh || sign.x(0) > sign.x(k)) continue
            var top = k
            for (i in k until n) if (sign.y(i) < sign.y(top)) top = i
            if (sign.y(top) > sign.minY + 0.25f * hh || sign.x(top) <= sign.x(k)) continue
            var xr = sign.x(top)
            for (i in top until n) xr = max(xr, sign.x(i))
            // Dach beginnt, wo der Aufstrich oben ankommt – nicht erst am höchsten Punkt (das Dach steigt oft leicht an)
            var up = k
            while (up < top && sign.y(up) > sign.minY + 0.3f * hh) up++
            val xl = sign.x(up)
            var barY = sign.y(top)
            var barStroke: Stroke? = null
            if (xr - xl < 0.5f * hh) {
                // Dach als eigener Strich direkt neben der Spitze
                barStroke = all.firstOrNull { it !== sign && flat(it) && abs(it.minX - xl) < 0.5f * hh + 4f && abs(cy(it) - sign.minY) < 0.4f * hh + 3f } ?: continue
                xr = barStroke.maxX; barY = cy(barStroke)
            }
            val inner = all.filter { it !== sign && it !== barStroke && cx(it) in (xl - 2f)..(xr + 2f) && cy(it) > barY + 1f && cy(it) <= sign.maxY + 0.3f * hh }
            if (inner.isEmpty()) continue
            // Index (³√8): kleines Zeichen links oben am Wurzelzeichen
            val index = all.filter { it !== sign && it !== barStroke && it !in inner && max(w(it), h(it)) < 0.55f * hh &&
                cx(it) in (sign.minX - 0.9f * hh)..(sign.minX + 0.45f * hh) && cy(it) <= sign.minY + 0.6f * hh }
            val rest = all.filter { it !== sign && it !== barStroke && it !in inner && it !in index }
            val found = Found(xr - sign.minX, rest.filter { cx(it) < cx(sign) }, rest.filter { cx(it) >= cx(sign) }) { Root(parse(inner), if (index.isEmpty()) emptyList() else parse(index)) }
            if (best == null || found.width > best.width) best = found
        }
        return best
    }

    /**
     * Hoch-/Tiefgestelltes: Striche zu Zeichen (nebeneinander) zusammenfassen; ein Zeichen, das deutlich kleiner ist und
     * über (unter) dem davor stehenden sitzt, ist ein Exponent (Index). Normale Zeilen bleiben ein einziges [Leaf].
     */
    private fun scripts(strokes: List<Stroke>): List<Node> {
        val groups = ArrayList<ArrayList<Stroke>>()
        val gb = ArrayList<FloatArray>()
        for (s in strokes.sortedBy { it.minX }) {
            val i = gb.lastIndex
            if (i >= 0) {
                val b = gb[i]
                val ov = min(b[2], s.maxX) - max(b[0], s.minX)
                val bh = b[3] - b[1]
                // kleines Zeichen, das über dem Kopf des Zeichens davor hängt (² über dem Rand eines x), gehört nicht dazu,
                // obwohl es sich darüber waagerecht überlappt; Punkte (i, ä), Querstriche (t) und flache Striche bleiben
                val hangsAbove = bh >= 6f && b[2] - b[0] <= 2.5f * bh && h(s) >= 0.25f * bh && h(s) <= 0.9f * bh &&
                    s.minY < b[1] - 0.05f * bh && s.maxY <= b[1] + 0.5f * bh
                if (!hangsAbove && ov > 0.5f * min(b[2] - b[0], max(1f, w(s)))) {
                    groups[i].add(s); b[0] = min(b[0], s.minX); b[1] = min(b[1], s.minY); b[2] = max(b[2], s.maxX); b[3] = max(b[3], s.maxY)
                    continue
                }
            }
            groups.add(arrayListOf(s)); gb.add(floatArrayOf(s.minX, s.minY, s.maxX, s.maxY))
        }
        if (groups.size < 2) return listOf(Leaf(strokes))
        // Bezugsbox je Zeichen ohne winzige Zusatzstriche: der Punkt über „j“ und „i“ gehört nicht zur Höhe
        val rb = groups.map { g -> val big = g.maxOf { max(w(it), h(it)) }; bounds(g.filter { max(w(it), h(it)) >= 0.3f * big }) }
        val medH = rb.map { it[3] - it[1] }.sorted()[rb.size / 2]   // übliche Zeichenhöhe der Zeile
        // 0 = normal, 1 = hoch, -1 = tief
        val kind = IntArray(groups.size)
        var base = -1
        for (i in groups.indices) {
            val b = rb[i]; val bh = b[3] - b[1]; val bw = b[2] - b[0]
            if (bw > 2.5f * max(1f, bh)) {   // „−“ o. ä. ist nie Basis oder Index – außer als Vorzeichen eines Exponenten (10⁻²)
                if (base >= 0 && i + 1 < groups.size) {
                    val r = rb[base]; val rh = r[3] - r[1]
                    if (rh >= 6f && bw <= 1.2f * rh && (b[1] + b[3]) / 2 < (r[1] + r[3]) / 2 - 0.3f * rh) kind[i] = 1
                }
                continue
            }
            if (base >= 0) {
                val r = rb[base]; val rh = r[3] - r[1]
                val cyB = (b[1] + b[3]) / 2; val cyR = (r[1] + r[3]) / 2
                if (rh >= 6f && bh <= 0.85f * rh && bh >= 0.25f * rh) {
                    if (cyB < cyR - 0.3f * rh && b[1] < r[1] - 0.1f * rh) { kind[i] = 1; continue }
                    // klein und erst an der Grundlinie beginnend: Komma (Dezimalzeichen), kein Index. Ein schräges, höheres Komma
                    // zählt auch, wenn gleich danach ein normal hohes Zeichen kommt (Index steht dagegen meist ohne Nachbar).
                    val refH = max(rh, medH)
                    val next = rb.getOrNull(i + 1)
                    val comma = (bh < 0.45f * rh && b[1] > r[3] - 0.25f * rh) ||
                        (b[1] > r[3] - 0.4f * refH && bh <= 0.75f * refH && bw <= 0.4f * refH &&
                            next != null && next[3] - next[1] >= 0.6f * refH && next[0] - b[2] < refH)
                    if (!comma && cyB > cyR + 0.3f * rh && b[3] > r[3] + 0.1f * rh) { kind[i] = -1; continue }
                }
            }
            base = i
        }
        if (kind.all { it == 0 }) return listOf(Leaf(strokes))
        // mehrzeiliger Text: übereinanderliegende Buchstaben verschiedener Zeilen sind keine Exponenten
        if (gb.maxOf { it[3] } - gb.minOf { it[1] } > 1.9f * gb.maxOf { it[3] - it[1] }) return listOf(Leaf(strokes))
        val out = ArrayList<Node>()
        var i = 0
        while (i < groups.size) {
            var j = i
            while (j < groups.size && kind[j] == kind[i]) j++
            val part = strokes.filter { s -> (i until j).any { s in groups[it] } }
            out.add(if (kind[i] == 0) Leaf(part) else Script(kind[i] > 0, listOf(Leaf(part))))
            i = j
        }
        return out
    }

    private fun isAtom(s: String) = s.isNotEmpty() && s.all { it.isLetterOrDigit() || it == '.' || it == ',' }

    /** Teile einzeln erkennen ([leaf] liefert den besten Text oder null) und zusammensetzen. */
    fun eval(nodes: List<Node>, leaf: (List<Stroke>, (String?) -> Unit) -> Unit, done: (Out) -> Unit) {
        val calc = StringBuilder(); val tex = StringBuilder()
        fun step(i: Int) {
            if (i >= nodes.size) { done(Out(calc.toString(), tex.toString())); return }
            when (val n = nodes[i]) {
                is Leaf -> leaf(n.strokes) { t -> val s = t.orEmpty(); calc.append(s); tex.append(s); step(i + 1) }
                Dot -> { calc.append('×'); tex.append(" \\cdot "); step(i + 1) }
                is Frac -> eval(n.num, leaf) { a -> eval(n.den, leaf) { b ->
                    // mit Nachbarn in Klammern: der Rechner bindet „2C“ (implizites Mal) stärker als „/“, 1/2 vor C wäre sonst 1/(2C)
                    val f = paren(a.calc) + "/" + paren(b.calc)
                    calc.append(if (nodes.size > 1) "($f)" else f)
                    tex.append("\\frac{").append(a.tex).append("}{").append(b.tex).append('}')
                    step(i + 1)
                } }
                is Script -> eval(n.inner, leaf) { a ->
                    val t = a.calc.replace(" ", "")
                    if (n.sup) calc.append("^(").append(t).append(')') else calc.append('_').append(t)
                    tex.append(if (n.sup) "^{" else "_{").append(a.tex).append('}')
                    step(i + 1)
                }
                is Root -> eval(n.inner, leaf) { a ->
                    if (n.index.isEmpty()) { calc.append("√(").append(a.calc).append(')'); tex.append("\\sqrt{").append(a.tex).append('}'); step(i + 1) }
                    else eval(n.index, leaf) { x ->
                        val k = x.calc.replace(" ", "")
                        if (k == "2") calc.append("√(").append(a.calc).append(')')
                        else if (k == "3") calc.append("∛(").append(a.calc).append(')')
                        else calc.append('(').append(a.calc).append(")^(1/").append(paren(k)).append(')')
                        tex.append("\\sqrt[").append(x.tex).append("]{").append(a.tex).append('}')
                        step(i + 1)
                    }
                }
            }
        }
        step(0)
    }

    private fun paren(s: String) = if (isAtom(s.replace(" ", ""))) s.replace(" ", "") else "(${s.replace(" ", "")})"
}
