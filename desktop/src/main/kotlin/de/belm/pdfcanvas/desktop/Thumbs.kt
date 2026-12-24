package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.Paper
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import javax.swing.SwingUtilities

/**
 * Vorschaubilder für die Bibliothek (wie NotesThumb der App): erste Seite samt Notizen, [WIDTH] Pixel breit.
 * Gerechnet im Hintergrund (eigene Threads – nicht die Warteschlange des offenen Dokuments), auf der Platte gemerkt
 * unter einem Schlüssel, der sich mit den Notizen ändert; im Speicher die zuletzt gezeigten.
 */
object Thumbs {
    const val WIDTH = 300
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "thumbs").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    /** Solange ein Dokument offen ist: keine neuen Bilder (Rechenzeit). */
    @Volatile var paused = false
    private val mem = object : LinkedHashMap<String, BufferedImage>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, BufferedImage>?) = size > 120
    }
    /** Wer auf welches Bild wartet: alle bekommen es – die Bibliothek baut sich oft neu auf, während noch gerechnet wird. */
    private val pending = HashMap<String, ArrayList<(BufferedImage) -> Unit>>()

    /** Bild zu [key] sofort (falls bekannt), sonst null und später [done] auf dem Oberflächen-Thread. Kein Bild möglich: nie [done]. */
    fun get(dir: File, key: String, make: () -> BufferedImage?, done: (BufferedImage) -> Unit): BufferedImage? {
        synchronized(mem) { mem[key]?.let { return it }; pending[key]?.let { it.add(done); return null }; pending[key] = arrayListOf(done) }
        exec.execute {
            if (paused) { synchronized(mem) { pending.remove(key) }; return@execute }
            val f = File(dir, safe(key) + ".png")
            val img = runCatching { if (f.exists()) ImageIO.read(f) else null }.getOrNull()
                ?: runCatching { make() }.getOrNull()?.also { b ->
                    // erst ganz schreiben, dann umbenennen: ein halbes Bild darf nie gelesen werden
                    runCatching { dir.mkdirs(); val part = File(dir, f.name + ".part"); ImageIO.write(b, "png", part); part.renameTo(f) || run { part.delete(); false } }
                    // ältere Stände desselben Dokuments weg (Schlüssel: <art>_<dokument>_<stand>_<stand>), sonst wüchse der Ordner mit jeder Änderung
                    val same = safe(key.substringBeforeLast('_').substringBeforeLast('_')) + "_"
                    dir.listFiles { _, n -> n.startsWith(same) && n != f.name && n.endsWith(".png") }?.forEach { it.delete() }
                }
            val wait = synchronized(mem) { if (img != null) mem[key] = img; pending.remove(key).orEmpty() }
            if (img != null) SwingUtilities.invokeLater { wait.forEach { it(img) } }
        }
        return null
    }

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9_.-]"), "_")

    /**
     * Seite 0 der Ansicht: [file] mit den Notizen aus [docFor] (bekommt die Seitenzahl der PDF; null = ohne Notizen).
     * Gedrehte Seiten, Ränder und eingefügte leere Seiten wie im Editor. Kaputte PDF: null.
     */
    fun render(file: File, imgDir: File?, docFor: ((Int) -> DocState?)?): BufferedImage? {
        if (!file.exists()) return null
        return PDDocument.load(file).use { d ->
            if (d.numberOfPages == 0) return null
            val doc = docFor?.invoke(d.numberOfPages)
            val ref = doc?.layout?.getOrNull(0)
            val src = ref?.src ?: 0
            val pg = ref?.let { doc.peek(it.id) }
            val box = if (src >= 0) d.getPage(src).cropBox.let { b -> if (d.getPage(src).rotation % 180 != 0) b.height to b.width else b.width to b.height } else ref!!.w to ref.h
            val rot = ref?.rot ?: 0
            val turned = src >= 0 && rot % 180 != 0
            val pw = if (turned) box.second else box.first; val ph = if (turned) box.first else box.second
            val ml = pg?.marginL ?: 0f; val mt = pg?.marginT ?: 0f
            val tw = pw + ml + (pg?.marginPt ?: 0f); val th = ph + mt + (pg?.marginB ?: 0f)
            val s = WIDTH / tw
            val img = BufferedImage(WIDTH, maxOf(1, (th * s).toInt()), BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                g.color = Color.WHITE; g.fillRect(0, 0, img.width, img.height)
                g.scale(s.toDouble(), s.toDouble()); g.translate(ml.toDouble(), mt.toDouble())
                if (pg?.hasMargin == true) {
                    val def = doc.paper?.copy(template = null) ?: Paper.DEFAULT
                    val r = pg.marginPt; val b = pg.marginB
                    if (ml > 0) Ink2D.drawPaper(g, Rectangle2D.Float(-ml, -mt, ml, ph + mt + b), pg.sidePaper(0, def), false)
                    if (r > 0) Ink2D.drawPaper(g, Rectangle2D.Float(pw, -mt, r, ph + mt + b), pg.sidePaper(2, def), false)
                    if (mt > 0) Ink2D.drawPaper(g, Rectangle2D.Float(0f, -mt, pw, mt), pg.sidePaper(1, def), false)
                    if (b > 0) Ink2D.drawPaper(g, Rectangle2D.Float(0f, ph, pw, b), pg.sidePaper(3, def), false)
                }
                if (src < 0) Ink2D.drawPaper(g, Rectangle2D.Float(0f, 0f, pw, ph), ref!!.paper, false)
                else {
                    val page = PDFRenderer(d).renderImage(src, (WIDTH / tw) * 1.5f, ImageType.RGB)
                    val o = g.transform
                    when (rot) { 90 -> { g.translate(pw.toDouble(), 0.0); g.rotate(Math.PI / 2) }; 180 -> { g.translate(pw.toDouble(), ph.toDouble()); g.rotate(Math.PI) }; 270 -> { g.translate(0.0, ph.toDouble()); g.rotate(-Math.PI / 2) } }
                    g.drawImage(page, 0, 0, box.first.toInt(), box.second.toInt(), null)
                    g.transform = o
                }
                if (pg != null) Ink2D.drawPage(g, pg, imgDir = imgDir)
            } finally { g.dispose() }
            img
        }
    }
}
