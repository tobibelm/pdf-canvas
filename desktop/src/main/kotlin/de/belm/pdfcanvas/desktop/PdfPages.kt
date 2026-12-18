package de.belm.pdfcanvas.desktop

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/**
 * Original-PDF zum Anzeigen: Seitengrößen (pt, wie gedreht angezeigt), Seitenbilder im Hintergrund (ein Thread – PDFBox ist
 * nicht threadsicher) und Zeichen-Positionen für „Text markieren“.
 */
class PdfPages(file: File) : AutoCloseable {
    private val doc: PDDocument = PDDocument.load(file)
    private val renderer = PDFRenderer(doc)
    val count = doc.numberOfPages

    /** Größe je Originalseite in pt, wie angezeigt (Seiten-/Rotate eingerechnet) – wie Androids PdfRenderer. */
    val sizes: List<Pair<Float, Float>> = (0 until count).map { i ->
        val p = doc.getPage(i); val b = p.cropBox
        if (p.rotation % 180 != 0) b.height to b.width else b.width to b.height
    }

    private class Job(val prio: Long, val run: Runnable) : Runnable, Comparable<Job> {
        override fun run() = run.run()
        override fun compareTo(other: Job) = prio.compareTo(other.prio)
    }
    // neueste Anfrage zuerst (beim Scrollen zählt, was gerade im Bild ist)
    private val exec = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, PriorityBlockingQueue<Runnable>())
    private var seq = Long.MAX_VALUE
    private val cache = object : LinkedHashMap<String, BufferedImage>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, BufferedImage>?) = size > 24
    }
    private val pending = HashSet<String>()

    /** Bild der Seite [src] mit [pxPerPt] Pixeln je pt; null = wird gerade gerendert ([done] kommt auf dem UI-Thread). */
    fun image(src: Int, pxPerPt: Float, done: () -> Unit): BufferedImage? {
        val key = "$src@$pxPerPt"
        synchronized(cache) { cache[key]?.let { return it }; if (!pending.add(key)) return null }
        exec.execute(Job(seq--, Runnable {
            // nicht renderbare Seite: weißes Ersatzbild merken (sonst würde sie bei jedem Neuzeichnen wieder versucht)
            val img = runCatching { renderer.renderImage(src, pxPerPt, ImageType.RGB) }.getOrNull()
                ?: BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, 0xFFFFFF) }
            synchronized(cache) { pending.remove(key); cache[key] = img }
            SwingUtilities.invokeLater(done)
        }))
        return null
    }

    /** Irgendein schon fertiges Bild der Seite (beim Zoomen gestreckt zeigen, bis das scharfe da ist). */
    fun anyImage(src: Int): BufferedImage? = synchronized(cache) { cache.entries.lastOrNull { it.key.startsWith("$src@") }?.value }

    /** Zeichen der Originalseite mit Rechteck in pt (oben links = 0,0, wie angezeigt). Läuft im Render-Thread. */
    fun chars(src: Int, done: (List<Pair<Char, Rectangle2D.Float>>) -> Unit) {
        exec.execute(Job(seq--, Runnable {
            val out = ArrayList<Pair<Char, Rectangle2D.Float>>()
            runCatching {
                val st = object : PDFTextStripper() {
                    override fun writeString(text: String?, positions: MutableList<TextPosition>) {
                        for (t in positions) {
                            val s = t.unicode ?: continue
                            // DirAdj: in Leserichtung der gedrehten Seite, y = Grundlinie
                            val h = maxOf(t.heightDir * 1.25f, t.fontSizeInPt * 0.9f)
                            val r = Rectangle2D.Float(t.xDirAdj, t.yDirAdj - h * 0.85f, t.widthDirAdj, h)
                            s.forEach { c -> out.add(c to r) }
                        }
                        out.add(' ' to Rectangle2D.Float(-1f, -1f, 0f, 0f))
                    }
                }
                st.sortByPosition = true
                st.startPage = src + 1; st.endPage = src + 1
                st.getText(doc)
            }
            SwingUtilities.invokeLater { done(out) }
        }))
    }

    /** Inhaltsverzeichnis der PDF: (Titel, Originalseite 0-basiert, Tiefe). Einmal gelesen, im Render-Thread. */
    fun outline(): List<Triple<String, Int, Int>> {
        outlineCache?.let { return it }
        return runCatching {
            // die Warteschlange nimmt nur Job (Priorität) – kein submit(); das Ergebnis kommt erst fertig zurück
            val fut = java.util.concurrent.CompletableFuture<List<Triple<String, Int, Int>>>()
            exec.execute(Job(seq--, Runnable { try {
                val out = ArrayList<Triple<String, Int, Int>>()
                fun walk(node: org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode, depth: Int) {
                    var it = node.firstChild
                    var guard = 0
                    while (it != null && guard++ < 5000) {
                        val page = runCatching { it.findDestinationPage(doc)?.let { pg -> doc.pages.indexOf(pg) } }.getOrNull() ?: -1
                        if (page >= 0) out.add(Triple(it.title ?: "", page, depth))
                        if (depth < 6) walk(it, depth + 1)
                        it = it.nextSibling
                    }
                }
                doc.documentCatalog.documentOutline?.let { walk(it, 0) }
                fut.complete(out)
            } catch (e: Throwable) { fut.completeExceptionally(e) } }))
            fut.get(20, TimeUnit.SECONDS).also { outlineCache = it }
        }.getOrDefault(emptyList())
    }
    private var outlineCache: List<Triple<String, Int, Int>>? = null

    override fun close() { exec.shutdownNow(); runCatching { exec.awaitTermination(2, TimeUnit.SECONDS) }; doc.close() }
}
