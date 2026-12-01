package de.belm.pdfcanvas

import org.json.JSONArray
import org.json.JSONObject

/**
 * Aussehen einer Tabelle über den Text hinaus: feste Spaltenbreiten ([widths], pt, 0 = so breit wie der Inhalt;
 * fest = Zeilenumbruch in der Zelle) und Füllfarben je Zelle ([fills], Schlüssel [key]). Zeilen/Spalten einfügen,
 * verschieben, löschen verschieben Breiten und Farben mit.
 */
class TableStyle(val widths: FloatArray = FloatArray(0), val fills: Map<Int, Int> = emptyMap(),
                 /** Mindesthöhe je Zeile (pt), 0 = nach Inhalt */
                 val heights: FloatArray = FloatArray(0),
                 /** Strichstärke der Linien (pt), 0 = automatisch */
                 val lineWidth: Float = 0f) {
    val isEmpty get() = widths.all { it <= 0f } && fills.isEmpty() && heights.all { it <= 0f } && lineWidth <= 0f

    fun height(r: Int) = heights.getOrElse(r) { 0f }

    fun withHeight(r: Int, h: Float): TableStyle {
        val n = maxOf(heights.size, r + 1)
        return TableStyle(widths, fills, FloatArray(n) { if (it == r) h else height(it) }, lineWidth)
    }


    fun width(c: Int) = widths.getOrElse(c) { 0f }
    fun fill(r: Int, c: Int) = fills[key(r, c)]

    fun withWidth(c: Int, w: Float): TableStyle {
        val n = maxOf(widths.size, c + 1)
        return TableStyle(FloatArray(n) { if (it == c) w else width(it) }, fills, heights, lineWidth)
    }

    fun withWidths(ws: FloatArray) = TableStyle(ws.copyOf(), fills, heights, lineWidth)

    fun withLineWidth(lw: Float) = TableStyle(widths, fills, heights, lw.coerceAtLeast(0f))

    /** [color] null = keine Füllung. */
    fun withFill(cells: List<Pair<Int, Int>>, color: Int?): TableStyle {
        val m = HashMap(fills)
        for ((r, c) in cells) if (color == null) m.remove(key(r, c)) else m[key(r, c)] = color
        return TableStyle(widths, m, heights, lineWidth)
    }

    /** Größe mitskalieren (Auswahl größer/kleiner gezogen). */
    fun scaled(k: Float) = TableStyle(FloatArray(widths.size) { widths[it] * k }, fills, FloatArray(heights.size) { heights[it] * k }, if (lineWidth > 0f) lineWidth * k else 0f)

    private fun mapCells(f: (Int, Int) -> Pair<Int, Int>?): Map<Int, Int> {
        val m = HashMap<Int, Int>()
        for ((k, v) in fills) f(k / COLS, k % COLS)?.let { (r, c) -> m[key(r, c)] = v }
        return m
    }

    fun insertRow(at: Int): TableStyle {
        val h = ArrayList(heights.toList()); if (at <= h.size) h.add(at, 0f)
        return TableStyle(widths, mapCells { r, c -> (if (r >= at) r + 1 else r) to c }, h.toFloatArray(), lineWidth)
    }
    fun removeRow(at: Int): TableStyle {
        val h = ArrayList(heights.toList()); if (at < h.size) h.removeAt(at)
        return TableStyle(widths, mapCells { r, c -> if (r == at) null else (if (r > at) r - 1 else r) to c }, h.toFloatArray(), lineWidth)
    }
    fun swapRows(a: Int, b: Int): TableStyle {
        val n = maxOf(heights.size, a + 1, b + 1)
        val h = FloatArray(n) { height(it) }; val x = h[a]; h[a] = h[b]; h[b] = x
        return TableStyle(widths, mapCells { r, c -> (if (r == a) b else if (r == b) a else r) to c }, h, lineWidth)
    }

    fun insertCol(at: Int): TableStyle {
        val w = ArrayList(widths.toList()); if (at <= w.size) w.add(at, 0f)
        return TableStyle(w.toFloatArray(), mapCells { r, c -> r to (if (c >= at) c + 1 else c) }, heights, lineWidth)
    }

    fun removeCol(at: Int): TableStyle {
        val w = ArrayList(widths.toList()); if (at < w.size) w.removeAt(at)
        return TableStyle(w.toFloatArray(), mapCells { r, c -> if (c == at) null else r to (if (c > at) c - 1 else c) }, heights, lineWidth)
    }

    fun swapCols(a: Int, b: Int): TableStyle {
        val n = maxOf(widths.size, a + 1, b + 1)
        val w = FloatArray(n) { width(it) }
        val t = w[a]; w[a] = w[b]; w[b] = t
        return TableStyle(w, mapCells { r, c -> r to (if (c == a) b else if (c == b) a else c) }, heights, lineWidth)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        if (widths.any { it > 0f }) put("w", JSONArray().apply { widths.forEach { put(Math.round(it * 100) / 100.0) } })
        if (heights.any { it > 0f }) put("h", JSONArray().apply { heights.forEach { put(Math.round(it * 100) / 100.0) } })
        if (fills.isNotEmpty()) put("f", JSONObject().apply { for ((k, v) in fills) put(k.toString(), String.format("#%08X", v)) })
        if (lineWidth > 0f) put("lw", Math.round(lineWidth * 100) / 100.0)
    }

    companion object {
        /** Schlüssel einer Zelle: Zeile × [COLS] + Spalte */
        const val COLS = 1024
        fun key(r: Int, c: Int) = r * COLS + c
        val EMPTY = TableStyle()

        fun fromJson(o: JSONObject?): TableStyle? {
            o ?: return null
            val w = o.optJSONArray("w")?.let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } } ?: FloatArray(0)
            val f = HashMap<Int, Int>()
            o.optJSONObject("f")?.let { fo -> for (k in fo.keys()) k.toIntOrNull()?.let { f[it] = parseColor(fo.getString(k)) } }
            val h = o.optJSONArray("h")?.let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } } ?: FloatArray(0)
            val lw = o.optDouble("lw", 0.0).toFloat()
            return TableStyle(w, f, h, lw).takeUnless { it.isEmpty }
        }
    }
}
