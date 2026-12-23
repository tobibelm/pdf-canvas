package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.displayRect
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
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Original-PDF zum Anzeigen: Seitengrößen (pt, wie gedreht angezeigt), Seitenbilder im Hintergrund (ein Thread – PDFBox ist
 * nicht threadsicher) und Zeichen-Positionen für „Text markieren“.
 */
class PdfPages(file: File) : AutoCloseable {
    // große Skripte zum Teil in Zwischendateien: mehrere offene Dokumente passen sonst nicht in den Speicher
    private val doc: PDDocument = PDDocument.load(file, org.apache.pdfbox.io.MemoryUsageSetting.setupMixed(48L shl 20))
    private val renderer = PDFRenderer(doc)
    val count = doc.numberOfPages

    /** Größe je Originalseite in pt, wie angezeigt (Seiten-/Rotate eingerechnet) – wie Androids PdfRenderer. */
    val sizes: List<Pair<Float, Float>> = (0 until count).map { i ->
        val p = doc.getPage(i); val b = p.cropBox
        val w = b.width.coerceAtLeast(1f); val h = b.height.coerceAtLeast(1f)
        if (p.rotation % 180 != 0) h to w else w to h
    }

    private class Job(val prio: Long, val run: Runnable) : Runnable, Comparable<Job> {
        override fun run() = run.run()
        override fun compareTo(other: Job) = prio.compareTo(other.prio)
    }
    // neueste Anfrage zuerst (beim Scrollen zählt, was gerade im Bild ist)
    private val exec = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, PriorityBlockingQueue<Runnable>())
    private var seq = Long.MAX_VALUE
    private val cache = object : LinkedHashMap<String, BufferedImage>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, BufferedImage>?): Boolean {
            shrink(CACHE_PX / visible, 24)
            return false
        }
    }
    /** Nach Speicher begrenzt, nicht nur nach Anzahl: stark gezoomt ist ein Bild so groß wie sonst zwanzig. */
    private fun shrink(px: Long, n: Int) {
        var sum = cache.values.sumOf { it.width.toLong() * it.height }
        val it = cache.entries.iterator()
        while (it.hasNext() && cache.size > 1 && (sum > px || cache.size > n)) { val v = it.next().value; sum -= v.width.toLong() * v.height; it.remove() }
    }
    /** Tab im Hintergrund: nur die letzten Seitenbilder behalten – zehn offene Skripte sollen den Speicher nicht füllen. */
    fun trim() = synchronized(cache) { shrink(CACHE_PX / 16, 4) }
    private val pending = HashSet<String>()

    /** Bild der Seite [src] mit [wanted] Pixeln je pt; null = wird gerade gerendert ([done] kommt auf dem UI-Thread). */
    fun image(src: Int, wanted: Float, done: () -> Unit): BufferedImage? {
        // sehr stark gezoomt: lieber etwas weicher als kein Speicher mehr (die Seite blieb sonst weiß)
        val pxPerPt = min(wanted, sqrt(PAGE_PX / (sizes[src].first * sizes[src].second)))
        val key = "$src@$pxPerPt"
        synchronized(cache) { cache[key]?.let { return it }; if (!pending.add(key)) return null }
        exec.execute(Job(seq--, Runnable {
            // nicht renderbare Seite: weißes Ersatzbild merken (sonst würde sie bei jedem Neuzeichnen wieder versucht)
            val img = runCatching {
                try { renderer.renderImage(src, pxPerPt, ImageType.RGB) }
                // Speicher voll: gemerkte Bilder weg und gröber
                catch (_: OutOfMemoryError) { synchronized(cache) { cache.clear() }; renderer.renderImage(src, pxPerPt / 2, ImageType.RGB) }
            }.getOrNull()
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
                            val h = maxOf(t.heightDir * 1.25f, t.fontSizeInPt * 0.9f)
                            val r = displayRect(t, h * 0.85f, h * 0.15f)?.let { (x0, y0, x1, y1) -> Rectangle2D.Float(x0, y0, x1 - x0, y1 - y0) } ?: continue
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

    companion object {
        /** Höchstens so viele Pixel je Seitenbild bzw. für alle gemerkten Bilder (4 Byte je Pixel). */
        private const val PAGE_PX = 24_000_000f
        private val CACHE_PX = Runtime.getRuntime().maxMemory() / 20
        /** Dokumente, die gerade zu sehen sind (Splitscreen: 2) – sie teilen sich den Platz für Seitenbilder. */
        @Volatile var visible = 1
    }

    override fun close() { exec.shutdownNow(); runCatching { exec.awaitTermination(2, TimeUnit.SECONDS) }; doc.close() }
}
