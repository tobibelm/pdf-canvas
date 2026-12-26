package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.FontLib
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.GraphRender
import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.ImageItem
import de.belm.pdfcanvas.PageInk
import de.belm.pdfcanvas.PageLink
import de.belm.pdfcanvas.Paper
import de.belm.pdfcanvas.Pattern
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.TextBox
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.TextLayout
import de.belm.pdfcanvas.Tool
import de.belm.pdfcanvas.highlightsIn
import de.belm.pdfcanvas.wavyPoints
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Notizen einer Seite mit Java2D zeichnen – nachgebaut nach DocumentDraw.kt der App (gleiche Reihenfolge und Farben):
 * Markierungen → Bilder → Textmarker → Stift → Text → Abdeckband. Koordinaten: Seiten-Punkte, der Aufrufer setzt die Transformation.
 */
object Ink2D {
    /** Deckkraft von Textmarker und Text-Markierung wie in der App (DocumentView.MARKER_ALPHA). */
    private const val MARKER_ALPHA = 110 / 255f
    /** Nachtmodus: dunkle Tinte aufhellen (wie DocumentView.shownColor). Nur auf dem Bildschirm – Vorschaubilder (eigener Thread) behalten die echten Farben. */
    @Volatile var night = false
        get() = field && javax.swing.SwingUtilities.isEventDispatchThread()
    /** Abdeckband: aufgedeckte Bänder (Lernmodus) – nur noch als Umriss. */
    val tapeOpen: MutableSet<Stroke> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())

    fun color(argb: Int) = Color(shown(argb), true)

    fun shown(c: Int): Int {
        if (!night) return c
        val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
        val lum = 0.299 * r + 0.587 * g + 0.114 * b
        if (lum < 60) return (c and 0xFF000000.toInt()) or 0xE8EAED
        if (lum >= 120) return c
        val t = (((120.0 - lum) / 60.0).coerceIn(0.0, 1.0) * 0.8).toFloat()
        fun up(v: Int) = (v + (232 - v) * t).toInt().coerceIn(0, 255)
        return (c and 0xFF000000.toInt()) or (up(r) shl 16) or (up(g) shl 8) or up(b)
    }

    /** Papier (leere Seite, Rand) mit Muster; [night]: dunkel, Linien gedämpft. */
    fun drawPaper(g: Graphics2D, r: Rectangle2D.Float, p0: Paper, night: Boolean) {
        // Nachtmodus: Papier dunkel, Linien gedämpft
        val p = if (night) p0.copy(bgColor = 0xFF202124.toInt(), lineColor = 0xFF3C4048.toInt()) else p0
        g.color = Ink2D.color(p.bgColor); g.fill(r)
        val sp = p.spacingPt; if (sp <= 0.5f || p.pattern == Pattern.PLAIN) return
        g.color = Ink2D.color(p.lineColor); g.stroke = BasicStroke(0.4f)
        val x0 = r.x; val y0 = r.y; val x1 = r.x + r.width; val y1 = r.y + r.height
        when (p.pattern) {
            Pattern.DOTS -> { var y = y0 + sp; while (y < y1) { var x = x0 + sp; while (x < x1) { g.fill(Ellipse2D.Float(x - 0.5f, y - 0.5f, 1f, 1f)); x += sp }; y += sp } }
            Pattern.MM -> {
                // Millimeterpapier: 1 mm fein, 5 mm mittel, 10 mm kräftig (wie die App)
                val mm = de.belm.pdfcanvas.MM
                for ((step, a) in listOf(mm to 0.35f, 5 * mm to 0.65f, 10 * mm to 1f)) {
                    val base = p.lineColor
                    g.color = Ink2D.color((base and 0xFFFFFF) or (((base ushr 24) * a).toInt() shl 24))
                    var y = y0 + step; while (y < y1) { g.draw(Line2D.Float(x0, y, x1, y)); y += step }
                    var x = x0 + step; while (x < x1) { g.draw(Line2D.Float(x, y0, x, y1)); x += step }
                }
            }
            else -> {
                var y = y0 + sp; while (y < y1) { g.draw(Line2D.Float(x0, y, x1, y)); y += sp }
                if (p.pattern != Pattern.LINES) { var x = x0 + sp; while (x < x1) { g.draw(Line2D.Float(x, y0, x, y1)); x += sp } }
            }
        }
    }

    /** [skipText]: dieses Textfeld samt seinen Markierungen auslassen (wird gerade getippt); [hide]: Auswahl, die gerade gezogen wird (eigens gezeichnet). */
    fun drawPage(g: Graphics2D, pg: PageInk, skipText: Int = -1, imgDir: File? = null, hide: Selection? = null, layers: InkLayers? = null) {
        // was außerhalb des neu zu malenden Ausschnitts liegt, kostet sonst beim Schreiben jede Mausbewegung mit
        val c = g.clipBounds
        fun seen(s: Stroke) = c == null || s.maxX >= c.x && s.minX <= c.x + c.width && s.maxY >= c.y && s.minY <= c.y + c.height
        fun shownS(s: Stroke) = hide == null || hide.strokes.none { it === s }
        val own = highlightsIn(pg, listOfNotNull(pg.texts.getOrNull(skipText)))
        pg.highlights.forEach { h -> if (h !in own && (hide == null || hide.highlights.none { it === h })) drawHighlight(g, h) }
        pg.images.forEach { im -> if (hide == null || hide.images.none { it === im }) drawImage(g, im, imgDir) }
        val ink = pg.strokes.filter { it.tool != Tool.TAPE && shownS(it) }
        if (layers?.draw(g, pg, ink) != true) drawInk(g, ink.filter(::seen))
        pg.texts.forEachIndexed { k, t -> if (k != skipText && (hide == null || hide.texts.none { it === t })) drawText(g, t) }
        // Lernen: verdeckte Markierungen und Abdeckband liegen über allem (sie sollen ja verdecken)
        pg.highlights.forEach { h -> if (Learn.hides(h) && h !in Learn.open && h !in own) drawHider(g, h) }
        pg.strokes.forEach { if (it.tool == Tool.TAPE && shownS(it) && seen(it)) drawTape(g, it) }
    }

    /** Am Tablet angelegter Link, wie dort: zart blaue Fläche, gestrichelter Rahmen, oben rechts ein kleines ↗. */
    fun drawLink(g: Graphics2D, l: PageLink) {
        val r = java.awt.geom.RoundRectangle2D.Float(l.x0, l.y0, l.x1 - l.x0, l.y1 - l.y0, 6f, 6f); val x = l.x1; val y = l.y0
        g.color = Color(0x142F7BE6, true); g.fill(r)
        g.color = Color(0x992F7BE6.toInt(), true); g.stroke = BasicStroke(0.8f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(3f, 2f), 0f); g.draw(r)
        g.color = Color(0x2F7BE6); g.fill(Ellipse2D.Float(x - 4.2f, y - 4.2f, 8.4f, 8.4f))
        g.color = Color.WHITE; g.stroke = BasicStroke(0.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(Line2D.Float(x - 1.6f, y + 1.6f, x + 1.6f, y - 1.6f)); g.draw(Line2D.Float(x - 0.4f, y - 1.6f, x + 1.6f, y - 1.6f)); g.draw(Line2D.Float(x + 1.6f, y - 1.6f, x + 1.6f, y + 0.4f))
    }

    /** Handschrift: Textmarker unter dem Stift. */
    fun drawInk(g: Graphics2D, l: List<Stroke>) {
        l.forEach { if (it.tool == Tool.MARKER) drawStroke(g, it) }
        l.forEach { if (it.tool != Tool.MARKER) drawStroke(g, it) }
    }

    /** Verdeckt die markierte Stelle samt Text darunter: dunkle Variante der Markierfarbe, abgerundet (wie Learn.drawHider der App). */
    fun drawHider(g: Graphics2D, h: Highlight) {
        val hsb = Color.RGBtoHSB((h.color shr 16) and 0xFF, (h.color shr 8) and 0xFF, h.color and 0xFF, null)
        g.color = Color.getHSBColor(hsb[0], (hsb[1] * 0.9f).coerceAtMost(1f), (hsb[2] * 0.62f).coerceIn(0.35f, 0.7f))
        var k = 0
        while (k + 3 < h.rects.size) {
            val pad = (h.rects[k + 3] - h.rects[k + 1]) * 0.08f
            g.fill(java.awt.geom.RoundRectangle2D.Float(h.rects[k] - pad, h.rects[k + 1] - pad, h.rects[k + 2] - h.rects[k] + 2 * pad, h.rects[k + 3] - h.rects[k + 1] + 2 * pad, pad * 4, pad * 4))
            k += 4
        }
    }

    // ---------- Bilder ----------

    private val images = object : LinkedHashMap<String, BufferedImage?>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, BufferedImage?>?) = size > 40
    }
    private val inv = java.util.WeakHashMap<BufferedImage, BufferedImage>()

    /** Seitenbild für den Nachtmodus: Farben umgekehrt (weißes Papier wird dunkel, schwarze Schrift hell). */
    fun inverted(img: BufferedImage): BufferedImage = synchronized(inv) {
        inv.getOrPut(img) {
            val out = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
            val row = IntArray(img.width)
            for (y in 0 until img.height) {
                img.getRGB(0, y, img.width, 1, row, 0, img.width)
                for (x in row.indices) { val c = row[x]; row[x] = 0xFF000000.toInt() or (0xFFFFFF - (c and 0xFFFFFF)) }
                out.setRGB(0, y, img.width, 1, row, 0, img.width)
            }
            out
        }
    }

    fun drawImage(g: Graphics2D, im: ImageItem, dir: File?) {
        val img = dir?.let { d ->
            synchronized(images) {
                // fehlendes Bild nicht dauerhaft merken (kommt evtl. gleich vom Server)
                images[im.file] ?: runCatching { javax.imageio.ImageIO.read(File(d, im.file)) }.getOrNull()?.also { images[im.file] = it }
            }
        }
        if (img == null) {
            g.color = Color(0x30808080, true); g.fill(Rectangle2D.Float(im.x, im.y, im.w, im.h))
            return
        }
        val oc = g.clip
        if (im.cropped) g.clip(Rectangle2D.Float(im.x, im.y, im.w, im.h))
        val f = im.fullRect()
        val at = AffineTransform(f.width().toDouble() / img.width, 0.0, 0.0, f.height().toDouble() / img.height, f.left.toDouble(), f.top.toDouble())
        g.drawImage(img, at, null)
        g.clip = oc
    }

    // ---------- Markierungen ----------

    fun drawHighlight(g: Graphics2D, h: Highlight) {
        val r = h.rects
        val old = g.composite
        if (h.kind == Highlight.HL_WAVY) {
            g.color = color(h.color)
            var k = 0
            while (k + 3 < r.size) {
                val hh = r[k + 3] - r[k + 1]
                val p = Path2D.Float(); var first = true
                wavyPoints(r[k], r[k + 2], r[k + 3], hh) { x, y -> if (first) { p.moveTo(x, y); first = false } else p.lineTo(x, y) }
                g.stroke = BasicStroke(maxOf(hh * 0.07f, 0.5f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(p)
                k += 4
            }
            return
        }
        if (h.kind != Highlight.HL_MARK) {
            g.color = color(h.color)
            var k = 0
            while (k + 3 < r.size) {
                val hh = r[k + 3] - r[k + 1]; val t = maxOf(hh * 0.07f, 0.5f)
                val y = if (h.kind == Highlight.HL_UNDER) r[k + 3] - t * 0.6f else r[k + 1] + hh * 0.55f
                g.fill(Rectangle2D.Float(r[k], y - t / 2, r[k + 2] - r[k], t)); k += 4
            }
            return
        }
        // shortcut: Java2D kann kein MULTIPLY wie die App – halbdurchsichtig darüber sieht auf weißem Papier fast gleich aus
        g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, MARKER_ALPHA)
        g.color = Color(h.color or 0xFF000000.toInt())
        var k = 0
        while (k + 3 < r.size) { g.fill(Rectangle2D.Float(r[k], r[k + 1], r[k + 2] - r[k], r[k + 3] - r[k + 1])); k += 4 }
        g.composite = old
    }

    // ---------- Striche ----------

    private fun path(s: Stroke, close: Boolean = false): Path2D.Float {
        val p = Path2D.Float()
        var open = false
        for (i in 0 until s.n) {
            if (s.w(i) <= 0f) { open = false; continue }
            if (!open) { p.moveTo(s.x(i), s.y(i)); open = true } else p.lineTo(s.x(i), s.y(i))
        }
        if (close) p.closePath()
        return p
    }

    fun drawStroke(g: Graphics2D, s: Stroke) {
        if (s.n == 0) return
        if (s.tool == Tool.TAPE) { drawTape(g, s); return }
        val old = g.composite
        if (s.tool == Tool.MARKER) {
            g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, MARKER_ALPHA)
            g.color = Color(s.color or 0xFF000000.toInt())
            g.stroke = BasicStroke(s.w(0), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            if (s.n == 1) g.draw(Line2D.Float(s.x(0), s.y(0), s.x(0) + 0.01f, s.y(0))) else g.draw(path(s))
            g.composite = old
            return
        }
        if (s.fill != 0 && s.shape?.closed == true && s.n > 2) {
            val p = Path2D.Float(); p.moveTo(s.x(0), s.y(0)); for (k in 1 until s.n) p.lineTo(s.x(k), s.y(k)); p.closePath()
            g.color = Color(s.fill, true); g.fill(p)
        }
        val col = shown(s.color)
        val a = (col ushr 24) / 255f
        if (a < 1f) g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, a)
        g.color = Color(col or 0xFF000000.toInt())
        when {
            s.dash && s.n > 1 -> {
                val w = s.avgWidth()
                g.stroke = BasicStroke(w, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10f, de.belm.pdfcanvas.dashIntervals(w), 0f)
                g.draw(path(s, s.shape?.closed == true))
            }
            s.n == 1 -> g.fill(Ellipse2D.Float(s.x(0) - s.w(0) / 2, s.y(0) - s.w(0) / 2, s.w(0), s.w(0)))
            else -> {
                // durchscheinend: alle Stücke als eine Fläche füllen, sonst würden die Fugen dunkler
                val whole = if (a < 1f) Path2D.Float(Path2D.WIND_NON_ZERO) else null
                // Der Druck steckt in der Breite. Stücke, deren Breite sich um weniger als ein drittel Bildpunkt unterscheidet, sind ein Zug
                // (jedes einzeln dauerte bei vollen Seiten zu lange); runde Enden verbinden die Züge.
                val tol = 0.3f / kotlin.math.sqrt(abs(g.transform.determinant)).toFloat()
                var run: Path2D.Float? = null; var bw = 0f
                fun end() { run?.let { whole?.append(g.stroke.createStrokedShape(it), false) ?: g.draw(it) }; run = null }
                for (i in 0 until s.n - 1) {
                    if (!s.seg(i)) {
                        end()
                        if (s.w(i) > 0f && (i == 0 || !s.seg(i - 1))) Ellipse2D.Float(s.x(i) - s.w(i) / 2, s.y(i) - s.w(i) / 2, s.w(i), s.w(i)).let { whole?.append(it, false) ?: g.fill(it) }
                        continue
                    }
                    val w = (s.w(i) + s.w(i + 1)) / 2
                    if (run == null || abs(w - bw) > tol) {
                        end(); bw = w; g.stroke = BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                        run = Path2D.Float().apply { moveTo(s.x(i), s.y(i)) }
                    }
                    run!!.lineTo(s.x(i + 1), s.y(i + 1))
                }
                end(); whole?.let { g.fill(it) }
            }
        }
        g.composite = old
    }

    /** Abdeckband (Lernen): deckendes Band von Anfang bis Ende mit Zackenschnitt; aufgedeckt nur gestrichelter Umriss. */
    fun drawTape(g: Graphics2D, s: Stroke) {
        val w = s.w(0).coerceAtLeast(1f)
        val x0 = s.x(0); val y0 = s.y(0)
        val x1 = if (s.n > 1) s.x(s.n - 1) else x0 + 0.01f; val y1 = if (s.n > 1) s.y(s.n - 1) else y0
        val len = hypot(x1 - x0, y1 - y0); val h = w / 2; val pad = h * 0.35f
        val o = g.transform
        g.translate(x0.toDouble(), y0.toDouble()); g.rotate(atan2((y1 - y0).toDouble(), (x1 - x0).toDouble()))
        val p = Path2D.Float()
        val l = -pad; val r = len + pad; val teeth = 6; val tz = h * 0.16f
        p.moveTo(l, -h); p.lineTo(r, -h)
        for (k in 1..teeth) p.lineTo(r + if (k % 2 == 1) tz else 0f, -h + 2 * h * k / teeth)
        p.lineTo(l, h)
        for (k in 1..teeth) p.lineTo(l + if (k % 2 == 1) -tz else 0f, h - 2 * h * k / teeth)
        p.closePath()
        g.color = Color(s.color or 0xFF000000.toInt())
        if (s in tapeOpen) { g.stroke = BasicStroke(0.8f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10f, floatArrayOf(3f, 2f), 0f); g.draw(p) }
        else g.fill(p)
        g.transform = o
    }

    // ---------- Text ----------

    fun drawText(g: Graphics2D, t: TextBox) {
        if (t.kind == TextKind.GRAPH) {
            val geo = GraphRender.geo(t.text); val k = t.size / 12f
            val old = g.transform
            g.translate((t.x - geo.bounds.left * k).toDouble(), (t.y - geo.bounds.top * k).toDouble()); g.scale(k.toDouble(), k.toDouble())
            geo.strokes.forEach { drawStroke(g, it) }; geo.texts.forEach { drawText(g, it) }
            g.transform = old; return
        }
        val l = t.layout()
        if (l.codeBox) {
            val r = Rectangle2D.Float(t.x, t.y, l.width, l.height)
            g.color = if (night) Color(0x2B2E33) else Color(0xF5F5F2); g.fill(r)
            g.color = Color(0xD3D1C7); g.stroke = BasicStroke(maxOf(0.5f, t.size * 0.05f)); g.draw(r)
        }
        for (f in l.fills) { g.color = color(f.color); g.fill(Rectangle2D.Float(t.x + f.l, t.y + f.t, f.r - f.l, f.b - f.t)) }
        for (r in l.runs) {
            g.color = color(if (r.color != 0) r.color else t.color)
            var n = 0
            for ((face, s) in (if (r.mono) Fonts.mono else FontLib.typeface(t.font)).pieces(r.text)) {
                val x = t.x + r.x + if (n == 0) 0f else TextLayout.withFont(t) { TextLayout.reach(r, n) }
                n += s.length
                var font = face.deriveFont(r.size)
                if (r.italic) font = font.deriveFont(AffineTransform.getShearInstance(-TextLayout.SLANT.toDouble(), 0.0))
                g.font = font
                if (!r.bold) { g.drawString(s, x, t.y + r.y); continue }
                // fett: Java verdickt die Schrift, macht sie dabei aber breiter – die Buchstaben bleiben, wo sie sonst stehen.
                // (Zweimal versetzt gedruckt blieb mancher dünn: Java setzt jeden auf ganze Bildpunkte)
                val at = font.createGlyphVector(g.fontRenderContext, s); val bold = font.deriveFont(java.awt.Font.BOLD).createGlyphVector(g.fontRenderContext, s)
                for (i in 0 until bold.numGlyphs) bold.setGlyphPosition(i, at.getGlyphPosition(i))
                g.drawGlyphVector(bold, x, t.y + r.y)
            }
        }
        g.color = color(t.color)
        for (r in l.rules) g.fill(Rectangle2D.Float(t.x + r.x0, t.y + r.y - r.t / 2, r.x1 - r.x0, r.t))
    }
}

/**
 * Handschrift der zuletzt gezeigten Seiten als fertige Bilder: sie bei jedem Rollen neu zu zeichnen, ruckelt bei vollgeschriebenen Seiten.
 * Verglichen wird bei jedem Zeichnen (dieselben Striche, Größe, Nachtmodus) – veralten kann ein Bild also nicht.
 */
class InkLayers {
    private class Layer(var ink: List<Stroke>, val k: Double, val area: Rectangle, val night: Boolean, val img: BufferedImage) { val px get() = img.width.toLong() * img.height }
    private val map = LinkedHashMap<PageInk, Layer>(16, 0.75f, true)
    fun clear() = map.clear()

    /** Zeichnet [ink] der Seite [pg], die in [g] auf ganzen Bildpunkten liegen muss. false = nicht gezeichnet: lohnt nicht, zu groß, krumme Lage. */
    fun draw(g: Graphics2D, pg: PageInk, ink: List<Stroke>): Boolean {
        val t = g.transform; val k = t.scaleX
        if (ink.sumOf { it.n } < 3000 || k != t.scaleY || t.shearX != 0.0 || t.shearY != 0.0 || t.translateX != Math.rint(t.translateX) || t.translateY != Math.rint(t.translateY)) return false
        // Bildpunkte ab der Seitenecke; was über die Seite hinausragt, gehört dazu (Ränder)
        val x = floor(ink.minOf { it.minX } * k).toInt() - 1; val y = floor(ink.minOf { it.minY } * k).toInt() - 1
        val area = Rectangle(x, y, ceil(ink.maxOf { it.maxX } * k).toInt() + 1 - x, ceil(ink.maxOf { it.maxY } * k).toInt() + 1 - y)
        val old = map[pg]?.takeIf { it.k == k && it.night == Ink2D.night && it.area.contains(area) && it.ink.size <= ink.size && it.ink.indices.all { i -> it.ink[i] === ink[i] } }
        // meistens kam nur ein Strich dazu: den obendrauf (Textmarker liegen unter dem Stift, dann alles neu)
        val more = old?.let { ink.subList(it.ink.size, ink.size) }?.takeIf { m -> m.none { it.tool == Tool.MARKER } }
        val l = if (old != null && more != null) old else {
            // etwas größer: wer weiterschreibt, soll nicht mit jedem Strich ein neues Bild brauchen
            area.grow(area.width / 8, area.height / 8)
            // stark gezoomt ist nur ein Teil der Seite zu sehen: den direkt zu zeichnen, ist billiger als ein so großes Bild
            if (area.width.toLong() * area.height > MAX_PX / 4) return false
            val img = try { BufferedImage(area.width, area.height, BufferedImage.TYPE_INT_ARGB_PRE) } catch (_: OutOfMemoryError) { clear(); return false }
            Layer(ink, k, area, Ink2D.night, img).also { n ->
                map[pg] = n
                val it = map.values.iterator(); var sum = map.values.sumOf { l -> l.px }
                while (sum > MAX_PX && it.hasNext()) { val l = it.next(); if (l !== n) { sum -= l.px; it.remove() } }
            }
        }
        val add = more ?: ink
        if (add.isNotEmpty()) {
            val q = l.img.createGraphics(); q.setRenderingHints(g.renderingHints)
            q.translate(-l.area.x, -l.area.y); q.scale(k, k); Ink2D.drawInk(q, add); q.dispose(); l.ink = ink
        }
        g.transform = AffineTransform.getTranslateInstance(t.translateX, t.translateY)
        g.drawImage(l.img, l.area.x, l.area.y, null); g.transform = t
        return true
    }

    private companion object {
        /** Zusammen höchstens so viele Bildpunkte (je 4 Byte): 160 MB, auf kleinen Rechnern ein Zehntel des Speichers. */
        val MAX_PX = minOf(40_000_000L, Runtime.getRuntime().maxMemory() / 40)
    }
}
