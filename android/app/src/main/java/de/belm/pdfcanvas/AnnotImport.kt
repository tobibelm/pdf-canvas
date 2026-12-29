package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Color
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Anmerkungen aus anderen Programmen (Xodo, Acrobat, …). Androids PdfRenderer zeichnet sie nicht –
 * ohne das hier wären sie in der App unsichtbar.
 *
 * - Was sich abbilden lässt (Freihand, Markierungen, Linien, Rahmen, einfacher Text), wird einmalig
 *   in eigene Notizen umgewandelt ([DocState.annots]) und ist danach normal bearbeitbar.
 *   Beim Speichern fliegen genau diese Anmerkungen aus der PDF ([strip]), sonst wären sie doppelt.
 * - Der Rest (Stempel, gefüllte Flächen, Notiz-Symbole, …) wird in eine Anzeige-Kopie
 *   ([Store.viewFile]) fest eingezeichnet. Das Original bleibt unangetastet.
 */
object AnnotImport {
    private const val SKIP = 0
    internal const val CONVERT = 1
    private const val FLATTEN = 2

    private fun n(s: String) = COSName.getPDFName(s)
    private val INK_LIST = n("InkList"); private val QUADS = n("QuadPoints"); private val L = n("L"); private val LE = n("LE")
    private val IC = n("IC"); private val BE = n("BE"); private val VERTICES = n("Vertices"); private val CL = n("CL")
    private val CAP = n("Cap"); private val RD = n("RD"); private val BS = n("BS"); private val ROTATION = n("Rotation")
    private val DS = n("DS"); private val IT = n("IT"); private val PRESSURE = n("PDFTron_Pressure_Thickness")

    /** Wolkenrand – nur der lässt sich nicht als Rahmen nachbilden (Xodo schreibt /BE auch bei glattem Rand). */
    private fun cloudy(d: COSDictionary) = (d.getDictionaryObject(BE) as? COSDictionary)?.getNameAsString(COSName.S) == "C"

    private val MARKUP = setOf("Highlight", "Underline", "StrikeOut", "Squiggly")

    internal fun arr(d: COSDictionary, k: COSName): COSArray? = d.getDictionaryObject(k) as? COSArray
    internal fun floats(a: COSArray?): FloatArray {
        if (a == null) return FloatArray(0)
        val out = FloatArray(a.size()); var k = 0
        for (i in 0 until a.size()) (a.getObject(i) as? COSNumber)?.let { out[k++] = it.floatValue() }
        return if (k == out.size) out else out.copyOf(k)
    }

    /** Rein nach dem Aufbau der Anmerkung – Einlesen und Speichern müssen gleich entscheiden. */
    internal fun mode(a: PDAnnotation, pageRot: Int): Int {
        if (a.isHidden || a.isNoView) return SKIP
        val d = a.cosObject
        val convert = when (a.subtype ?: return SKIP) {
            "Link", "Widget", "Popup" -> return SKIP
            "Ink" -> arr(d, INK_LIST) != null
            in MARKUP -> (arr(d, QUADS)?.size() ?: 0) >= 8
            "Line" -> arr(d, L)?.size() == 4 && !d.getBoolean(CAP, false)
            "Square", "Circle" -> a.rectangle != null && (arr(d, IC)?.size() ?: 0) == 0 && !cloudy(d)
            "PolyLine", "Polygon" -> (arr(d, VERTICES)?.size() ?: 0) >= 4 && (arr(d, IC)?.size() ?: 0) == 0 && !cloudy(d)
            // ohne eigenes Aussehen zeigt der System-Renderer nichts: dann immer als Text übernehmen, statt ihn zu verlieren
            // Notiz (Sprechblasen-Symbol mit Text)
            "Text" -> a.rectangle != null && !d.getString(COSName.CONTENTS).isNullOrBlank()
            "FreeText" -> pageRot == 0 && plainText(a) || d.getDictionaryObject(COSName.AP) == null && a.rectangle != null && !d.getString(COSName.CONTENTS).isNullOrBlank()
            else -> false
        }
        if (convert) return CONVERT
        return if (runCatching { a.normalAppearanceStream?.bBox }.getOrNull() != null) FLATTEN else SKIP
    }

    /** Textfeld ohne Rahmen, Füllung, Pfeil und Drehung – nur das wird zu einem eigenen Text. */
    private fun plainText(a: PDAnnotation): Boolean {
        val d = a.cosObject
        if (a.rectangle == null || d.getString(COSName.CONTENTS).isNullOrBlank()) return false
        if (d.getDictionaryObject(CL) != null || d.getInt(ROTATION, 0) != 0) return false
        if ((arr(d, COSName.C)?.size() ?: 0) > 0) return false
        val hasAp = d.getDictionaryObject(COSName.AP) != null
        return borderWidth(d, 0f) <= 0f || !hasAp
    }

    internal fun borderWidth(d: COSDictionary, def: Float): Float {
        (d.getDictionaryObject(BS) as? COSDictionary)?.let { bs -> (bs.getDictionaryObject(COSName.W) as? COSNumber)?.let { return it.floatValue() } }
        floats(arr(d, COSName.BORDER)).takeIf { it.size >= 3 }?.let { return it[2] }
        return def
    }

    internal fun color(d: COSDictionary, def: Int): Int {
        val c = floats(arr(d, COSName.C))
        fun b(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return when (c.size) {
            1 -> Color.rgb(b(c[0]), b(c[0]), b(c[0]))
            3 -> Color.rgb(b(c[0]), b(c[1]), b(c[2]))
            4 -> Color.rgb(b((1 - c[0]) * (1 - c[3])), b((1 - c[1]) * (1 - c[3])), b((1 - c[2]) * (1 - c[3])))
            else -> def
        }
    }

    /** PDF-User-Space -> Anzeige (Gegenstück zu toUser im [PdfExporter]). */
    internal class Frame(page: PDPage, extraRot: Int) {
        private val crop = page.cropBox
        val rot = (((page.rotation + extraRot) % 360) + 360) % 360
        fun x(ux: Float, uy: Float) = when (rot) {
            90 -> uy - crop.lowerLeftY
            180 -> crop.upperRightX - ux
            270 -> crop.upperRightY - uy
            else -> ux - crop.lowerLeftX
        }
        fun y(ux: Float, uy: Float) = when (rot) {
            90 -> ux - crop.lowerLeftX
            180 -> uy - crop.lowerLeftY
            270 -> crop.upperRightX - ux
            else -> crop.upperRightY - uy
        }
    }

    /** Was aus einer Seite wird. */
    class Found {
        val strokes = ArrayList<Stroke>()
        val texts = ArrayList<TextBox>()
        val highlights = ArrayList<Highlight>()
        val isEmpty get() = strokes.isEmpty() && texts.isEmpty() && highlights.isEmpty()
        val size get() = strokes.size + texts.size + highlights.size
    }

    /** Kennung einer Anmerkung (Seite, Art, Lage, Name) – für die, die sich nicht umwandeln ließen und in der PDF bleiben müssen. */
    internal fun keepKey(page: Int, a: PDAnnotation): String {
        val r = a.rectangle
        return "$page|${a.subtype}|" + (if (r == null) "" else "%.1f,%.1f,%.1f,%.1f".format(java.util.Locale.US, r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.upperRightY)) + "|${a.annotationName.orEmpty()}"
    }
    private fun keepFile(ctx: Context, sha: String) = File(File(ctx.filesDir, "text").apply { mkdirs() }, "$sha.keep")
    /** Anmerkungen, die beim Einlesen nicht in Notizen übergingen: beim Speichern nicht aus der PDF entfernen. */
    fun keepKeys(ctx: Context, sha: String): Set<String> = runCatching { keepFile(ctx, sha).readLines().filter { it.isNotEmpty() }.toSet() }.getOrDefault(emptySet())

    internal fun convert(a: PDAnnotation, f: Frame, out: Found) {
        val d = a.cosObject
        val w = max(0.3f, borderWidth(d, 1f))
        when (val sub = a.subtype ?: return) {
            "Ink" -> {
                val list = arr(d, INK_LIST) ?: return
                val marker = d.getNameAsString(IT) == "InkHighlight" || d.getFloat(COSName.CA, 1f) < 0.95f || multiplies(a)
                // Xodo: Druck je Punkt (0..1), 0,5 = eingestellte Breite
                val press = arr(d, PRESSURE)
                val col = color(d, Color.BLACK)
                for (i in 0 until list.size()) {
                    val p = floats(list.getObject(i) as? COSArray)
                    val m = p.size / 2
                    if (m == 0) continue
                    val xs = FloatArray(m) { f.x(p[2 * it], p[2 * it + 1]) }
                    val ys = FloatArray(m) { f.y(p[2 * it], p[2 * it + 1]) }
                    val s = Stroke(if (marker) Tool.MARKER else Tool.PEN, col)
                    val pr = floats(press?.getObject(i) as? COSArray).takeIf { !marker && it.size == m }
                    smooth(xs, ys, FloatArray(m) { k -> if (pr == null) w else max(0.2f, w * 2f * pr[k].coerceIn(0.1f, 1f)) }, s)
                    out.strokes.add(s)
                }
            }
            in MARKUP -> {
                val q = floats(arr(d, QUADS))
                val rects = FloatArray(q.size / 8 * 4)
                for (k in 0 until q.size / 8) {
                    var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
                    for (j in 0 until 4) {
                        val x = f.x(q[8 * k + 2 * j], q[8 * k + 2 * j + 1]); val y = f.y(q[8 * k + 2 * j], q[8 * k + 2 * j + 1])
                        l = min(l, x); r = max(r, x); t = min(t, y); b = max(b, y)
                    }
                    rects[4 * k] = l; rects[4 * k + 1] = t; rects[4 * k + 2] = r; rects[4 * k + 3] = b
                }
                if (sub == "Highlight") {
                    out.highlights.add(Highlight(rects, color(d, 0xFFFFE14D.toInt()), d.getString(COSName.CONTENTS) ?: ""))
                    return
                }
                // Unter-/Durchstreichen auf aufrechten Seiten: als solches übernehmen (bleibt beim Speichern Unter-/Durchstreichen)
                if (f.rot == 0 && (sub == "Underline" || sub == "StrikeOut" || sub == "Squiggly")) {
                    out.highlights.add(Highlight(rects, color(d, Color.RED), d.getString(COSName.CONTENTS) ?: "",
                        when (sub) { "Underline" -> Highlight.HL_UNDER; "Squiggly" -> Highlight.HL_WAVY; else -> Highlight.HL_STRIKE }))
                    return
                }
                val col = color(d, Color.RED)
                for (k in 0 until rects.size / 4) {
                    val l = rects[4 * k]; val t = rects[4 * k + 1]; val r = rects[4 * k + 2]; val b = rects[4 * k + 3]
                    // auf gedrehten Seiten läuft die Zeile senkrecht: längs (u) und quer (v) getrennt rechnen
                    val upright = f.rot == 0 || f.rot == 180
                    val len = if (upright) r - l else b - t
                    val h = if (upright) b - t else r - l
                    // v = 0: Unterkante der Schrift, v = h: Oberkante
                    fun pt(s: Stroke, u: Float, v: Float, lw: Float) = when (f.rot) {
                        90 -> s.add(l + v, t + u, lw)
                        180 -> s.add(l + u, t + v, lw)
                        270 -> s.add(r - v, t + u, lw)
                        else -> s.add(l + u, b - v, lw)
                    }
                    val lw = max(0.5f, h * 0.06f)
                    val s = Stroke(Tool.PEN, col)
                    when (sub) {
                        "StrikeOut" -> { pt(s, 0f, h / 2, lw); pt(s, len, h / 2, lw) }
                        "Squiggly" -> {
                            val amp = max(0.6f, h * 0.06f)
                            val steps = max(2, ceil(len / (amp * 2)).toInt())
                            for (i in 0..steps) pt(s, len * i / steps, h * 0.06f + if (i % 2 == 0) amp else -amp, lw)
                        }
                        else -> { pt(s, 0f, h * 0.08f, lw); pt(s, len, h * 0.08f, lw) }
                    }
                    out.strokes.add(s)
                }
            }
            "Line" -> {
                val p = floats(arr(d, L)); if (p.size != 4) return
                val x0 = f.x(p[0], p[1]); val y0 = f.y(p[0], p[1]); val x1 = f.x(p[2], p[3]); val y1 = f.y(p[2], p[3])
                val ends = arr(d, LE)
                fun arrow(i: Int) = ends?.getName(i)?.contains("Arrow") == true
                val col = color(d, Color.BLACK)
                val a0 = arrow(0); val a1 = arrow(1)
                if (!a0 || a1) out.strokes.add(Stroke(Tool.PEN, col, if (a1) Shape.ARROW else Shape.LINE).also { Shapes.build(it, it.shape!!, x0, y0, x1, y1, w) })
                if (a0) out.strokes.add(Stroke(Tool.PEN, col, Shape.ARROW).also { Shapes.build(it, Shape.ARROW, x1, y1, x0, y0, w) })
            }
            "Square", "Circle" -> {
                val r = a.rectangle ?: return
                val rd = floats(arr(d, RD)).takeIf { it.size == 4 } ?: FloatArray(4) { w / 2 }
                val ux0 = r.lowerLeftX + rd[0]; val uy0 = r.lowerLeftY + rd[1]
                val ux1 = r.upperRightX - rd[2]; val uy1 = r.upperRightY - rd[3]
                val xa = f.x(ux0, uy0); val ya = f.y(ux0, uy0); val xb = f.x(ux1, uy1); val yb = f.y(ux1, uy1)
                val kind = if (sub == "Square") Shape.RECT else Shape.ELLIPSE
                out.strokes.add(Stroke(Tool.PEN, color(d, Color.BLACK), kind).also {
                    Shapes.build(it, kind, min(xa, xb), min(ya, yb), max(xa, xb), max(ya, yb), w)
                })
            }
            "PolyLine", "Polygon" -> {
                val p = floats(arr(d, VERTICES))
                val s = Stroke(Tool.PEN, color(d, Color.BLACK))
                for (k in 0 until p.size / 2) s.add(f.x(p[2 * k], p[2 * k + 1]), f.y(p[2 * k], p[2 * k + 1]), w)
                if (sub == "Polygon" && p.size >= 2) s.add(f.x(p[0], p[1]), f.y(p[0], p[1]), w)
                if (s.n >= 2) out.strokes.add(s)
            }
            "Text" -> {
                val r = a.rectangle ?: return
                val raw = (d.getString(COSName.CONTENTS) ?: return).replace("\r\n", "\n").replace('\r', '\n').trimEnd()
                val x = min(f.x(r.lowerLeftX, r.lowerLeftY), f.x(r.upperRightX, r.upperRightY))
                val y = min(f.y(r.lowerLeftX, r.lowerLeftY), f.y(r.upperRightX, r.upperRightY))
                out.texts.add(TextBox(x, y, 12f, color(d, 0xFFE0A100.toInt()), raw, TextKind.NOTE))
            }
            "FreeText" -> {
                val r = a.rectangle ?: return
                val raw = (d.getString(COSName.CONTENTS) ?: return).replace("\r\n", "\n").replace('\r', '\n').trimEnd()
                val (size, col) = textStyle(d)
                val pad = 2f
                // auf gedrehten Seiten: Rahmen so, wie er angezeigt wird
                val xa = f.x(r.lowerLeftX, r.lowerLeftY); val xb = f.x(r.upperRightX, r.upperRightY)
                val ya = f.y(r.lowerLeftX, r.lowerLeftY); val yb = f.y(r.upperRightX, r.upperRightY)
                val text = wrap(raw, size, abs(xb - xa) - 2 * pad)
                out.texts.add(TextBox(min(xa, xb) + pad, min(ya, yb) + pad, size, col, text))
            }
        }
    }

    /** Schriftgröße und Farbe eines Textfelds (aus /DA und /DS). */
    internal fun textStyle(d: COSDictionary): Pair<Float, Int> {
        val da = d.getString(COSName.DA) ?: ""; val ds = (d.getDictionaryObject(DS) as? COSString)?.string ?: ""
        val size = (DA_SIZE.find(da)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0f }
            ?: DS_SIZE.find(ds)?.groupValues?.get(1)?.toFloatOrNull() ?: 12f).coerceIn(4f, 144f)
        // /DS zuerst: Xodo schreibt die echte Farbe dorthin und Weiß in /DA
        val col = DS_COLOR.find(ds)?.let { m -> runCatching { Color.parseColor(m.groupValues[1]) }.getOrNull() }
            ?: DA_RGB.find(da)?.let { m -> Color.rgb(c255(m.groupValues[1]), c255(m.groupValues[2]), c255(m.groupValues[3])) }
            ?: DA_GRAY.find(da)?.let { m -> c255(m.groupValues[1]).let { g -> Color.rgb(g, g, g) } }
            ?: Color.BLACK
        return size to col
    }

    private val DA_SIZE = Regex("""([\d.]+)\s+Tf""")
    private val DA_RGB = Regex("""([\d.]+)\s+([\d.]+)\s+([\d.]+)\s+rg""")
    private val DA_GRAY = Regex("""([\d.]+)\s+g\b""")
    private val DS_SIZE = Regex("""([\d.]+)\s*pt""")
    private val DS_COLOR = Regex("""(?<![-\w])color\s*:\s*(#[0-9a-fA-F]{6})""")
    private fun c255(s: String) = ((s.toFloatOrNull() ?: 0f).coerceIn(0f, 1f) * 255f + 0.5f).toInt()

    /** Textmarker aus Xodo & Co.: Freihand mit Multiplizieren im Erscheinungsbild. */
    private fun multiplies(a: PDAnnotation): Boolean = runCatching {
        val res = a.normalAppearanceStream?.resources ?: return@runCatching false
        res.extGStateNames.any { res.getExtGState(it)?.blendMode == BlendMode.MULTIPLY }
    }.getOrDefault(false)

    /** Stützpunkte übernehmen; weit auseinanderliegende mit einer Kurve (Catmull-Rom) verbinden statt eckig. */
    private fun smooth(xs: FloatArray, ys: FloatArray, ws: FloatArray, s: Stroke) {
        val m = xs.size
        if (m == 1) { s.add(xs[0], ys[0], ws[0]); s.add(xs[0] + 0.01f, ys[0], ws[0]); return }
        s.add(xs[0], ys[0], ws[0])
        for (i in 0 until m - 1) {
            val d = hypot(xs[i + 1] - xs[i], ys[i + 1] - ys[i])
            val parts = if (d > 3f && m > 2) min(24, ceil(d / 2f).toInt()) else 1
            val a = max(i - 1, 0); val c = min(i + 2, m - 1)
            for (k in 1..parts) {
                val t = k / parts.toFloat()
                val w = ws[i] + (ws[i + 1] - ws[i]) * t
                if (k == parts) { s.add(xs[i + 1], ys[i + 1], w); break }
                val t2 = t * t; val t3 = t2 * t
                fun cr(p0: Float, p1: Float, p2: Float, p3: Float) =
                    0.5f * (2 * p1 + (p2 - p0) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (3 * p1 - p0 - 3 * p2 + p3) * t3)
                s.add(cr(xs[a], xs[i], xs[i + 1], xs[c]), cr(ys[a], ys[i], ys[i + 1], ys[c]), w)
            }
        }
    }

    /** Umbruch auf die Breite des Textfelds – unsere Texte brechen nicht von selbst um. */
    private fun wrap(text: String, size: Float, width: Float): String {
        fun w(s: String) = TextLayout.measure(s, size, false)
        val limit = max(width, size * 2) * 1.02f
        val out = StringBuilder()
        for ((li, line) in text.split('\n').withIndex()) {
            if (li > 0) out.append('\n')
            if (w(line) <= limit) { out.append(line); continue }
            val cur = StringBuilder()
            for (word in line.split(' ')) {
                val tryLine = if (cur.isEmpty()) word else "$cur $word"
                if (cur.isNotEmpty() && w(tryLine) > limit) { out.append(cur).append('\n'); cur.setLength(0); cur.append(word) }
                else { cur.setLength(0); cur.append(tryLine) }
            }
            out.append(cur)
        }
        return out.toString()
    }

    internal fun annots(page: PDPage): List<PDAnnotation> = runCatching { page.annotations }.getOrNull() ?: emptyList()

    /** Umgewandelte Anmerkungen aus der PDF nehmen (beim Speichern – sie stehen jetzt als Notizen drin). */
    fun strip(doc: PDDocument, keep: Set<String> = emptySet()) {
        for ((i, page) in doc.pages.withIndex()) remove(page, annots(page).filter { mode(it, page.rotation) == CONVERT && keepKey(i, it) !in keep })
    }

    private fun remove(page: PDPage, gone: List<PDAnnotation>) {
        if (gone.isEmpty()) return
        val cos = gone.map { it.cosObject as COSBase }.toSet()
        // Popups der entfernten Anmerkungen gleich mit
        page.annotations = annots(page).filter { a -> a !in gone && !(a.subtype == "Popup" && a.cosObject.getDictionaryObject(COSName.PARENT) in cos) }
    }

    /**
     * Anmerkungen fest in die Seiten zeichnen; true, wenn es welche gab. Sonst nur die, die sich nicht umwandeln lassen –
     * bei [all] („Einbetten“) jede, die ein Aussehen mitbringt.
     */
    fun flatten(doc: PDDocument, all: Boolean = false): Boolean {
        var any = false
        for (page in doc.pages) {
            val list = annots(page).filter { val m = mode(it, page.rotation); m == FLATTEN || all && m == CONVERT }
            if (list.isEmpty()) continue
            val drawn = ArrayList<PDAnnotation>()
            runCatching {
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    for (a in list) runCatching {
                        val ap = a.normalAppearanceStream ?: return@runCatching
                        val bb = ap.bBox ?: return@runCatching
                        val rect = a.rectangle ?: return@runCatching
                        val m = ap.matrix ?: Matrix()
                        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
                        for ((bx, by) in listOf(bb.lowerLeftX to bb.lowerLeftY, bb.upperRightX to bb.lowerLeftY, bb.lowerLeftX to bb.upperRightY, bb.upperRightX to bb.upperRightY)) {
                            val p = m.transformPoint(bx, by)
                            x0 = min(x0, p.x); x1 = max(x1, p.x); y0 = min(y0, p.y); y1 = max(y1, p.y)
                        }
                        if (abs(x1 - x0) < 1e-4f || abs(y1 - y0) < 1e-4f) return@runCatching
                        val sx = rect.width / (x1 - x0); val sy = rect.height / (y1 - y0)
                        cs.saveGraphicsState()
                        cs.transform(Matrix(sx, 0f, 0f, sy, rect.lowerLeftX - x0 * sx, rect.lowerLeftY - y0 * sy))
                        cs.drawForm(ap)
                        cs.restoreGraphicsState()
                        drawn.add(a)
                        any = true
                    }
                }
            }
            remove(page, drawn)
        }
        return any
    }

    private fun marker(ctx: Context, sha: String) = File(File(ctx.filesDir, "text").apply { mkdirs() }, "$sha.annots")
    private const val FLAG = "\"annots\":1"

    /**
     * Einmal je Dokument, vor dem Anzeigen (Lade-Thread): Anmerkungen umwandeln und, wenn nötig, die Anzeige-Kopie bauen.
     * Merker text/<sha>.annots: „0“ = nichts umzuwandeln, „1“ = es gibt Umwandelbares (dann zählt [DocState.annots] in den Notizen –
     * kommen die ohne das Kennzeichen von einem anderen Gerät, wird hier nachgeholt), „2“ = alles eingebettet.
     * [embed] (Einstellung, gilt beim ersten Öffnen): nichts umwandeln, alle Anmerkungen so einzeichnen, wie sie sind.
     * [ink]: die Notizen (schon gelesen); [onLoad] läuft, bevor die PDF wirklich eingelesen wird (dauert bei großen Skripten).
     * Liefert true, wenn die Notizen dabei neu geschrieben wurden.
     */
    fun prepare(ctx: Context, store: Store, sha: String, embed: Boolean, ink: String? = store.inkJson(sha), onLoad: (() -> Unit)? = null): Boolean {
        val mark = marker(ctx, sha)
        val src = store.pdfFile(sha)
        val seen = runCatching { mark.readText() }.getOrNull()
        if (seen == "0" || seen == "2") return false
        val flagged = ink?.contains(FLAG) == true
        val embedAll = embed && seen == null && !flagged
        var embedded = false
        if (seen == "1" && flagged) return false
        if (seen == null && !PdfExporter.mayHaveAnnots(src)) { runCatching { mark.writeText("0") }; return false }
        val t0 = android.os.SystemClock.elapsedRealtime()
        var convertible = false
        var wrote = false
        val ok = runCatching {
            onLoad?.invoke()
            PDFBoxResourceLoader.init(ctx.applicationContext)
            Fonts.init(ctx.applicationContext)
            PDDocument.load(src, MemoryUsageSetting.setupMixed(32L shl 20)).use { doc ->
                val n = doc.numberOfPages
                val pages = HashMap<Int, List<PDAnnotation>>()
                if (!embedAll) for (i in 0 until n) {
                    val page = doc.getPage(i)
                    annots(page).filter { mode(it, page.rotation) == CONVERT }.takeIf { it.isNotEmpty() }?.let { pages[i] = it }
                }
                convertible = pages.isNotEmpty()
                if (convertible && !flagged) {
                    val state = store.loadInk(sha, n)
                    val keep = ArrayList<String>()
                    for ((i, list) in pages) {
                        // Seite kann in der App gedreht, verschoben oder gelöscht sein
                        val ref = state.layout.firstOrNull { it.src == i } ?: continue
                        val f = Frame(doc.getPage(i), ref.rot)
                        val found = Found()
                        for (a in list) {
                            val before = found.size
                            // was sich nicht umwandeln lässt, bleibt beim Speichern als Anmerkung in der PDF (statt still zu verschwinden)
                            if (runCatching { convert(a, f, found) }.isFailure || found.size == before) keep.add(keepKey(i, a))
                        }
                        if (found.isEmpty) continue
                        val pg = state.page(ref.id)
                        // unter die eigenen Notizen: sie waren zuerst da
                        pg.strokes.addAll(0, found.strokes); pg.texts.addAll(0, found.texts); pg.highlights.addAll(0, found.highlights)
                    }
                    state.annots = true
                    if (keep.isNotEmpty()) runCatching { keepFile(ctx, sha).writeText(keep.joinToString("\n")) }
                    else runCatching { keepFile(ctx, sha).delete() }   // sonst blieben alte Einträge stehen (Notiz + Anmerkung doppelt in der PDF)
                    store.backupInk(sha)
                    val stamp = store.stampAfter(sha)
                    store.saveInk(state.toJsonText(stamp), sha)
                    // vorher keine Notizen: dieser Stand ist nur, was ohnehin in der Datei steht ([PdfTools.missingNotes])
                    if (ink == null) ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().putLong("annotsIn_$sha", stamp).apply()
                    wrote = true
                }
                if (seen == null) {
                    val view = store.viewFile(sha)
                    if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                    if (flatten(doc, embedAll)) {
                        val tmp = File(view.path + ".tmp")
                        doc.save(tmp)
                        if (!tmp.renameTo(view)) { view.delete(); tmp.renameTo(view) }
                        embedded = embedAll
                    }
                }
            }
        }.onFailure { android.util.Log.w("PdfCanvas", "Anmerkungen nicht gelesen", it) }.isSuccess
        // nur nach Erfolg merken – sonst würden fremde Anmerkungen nach einem Fehlschlag (Speicher, Abbruch) nie wieder gelesen
        if (ok) runCatching { mark.writeText(if (embedded) "2" else if (convertible) "1" else "0") }
        android.util.Log.i("PdfCanvas", "open: Anmerkungen ${android.os.SystemClock.elapsedRealtime() - t0} ms")
        return wrote
    }
}
