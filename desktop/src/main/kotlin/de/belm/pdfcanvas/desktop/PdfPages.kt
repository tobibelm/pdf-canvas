package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.CharBox
import de.belm.pdfcanvas.PageLink
import de.belm.pdfcanvas.PdfExporter
import de.belm.pdfcanvas.pageText
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities
import kotlin.math.max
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
    private val exec = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, PriorityBlockingQueue<Runnable>(), ThreadPoolExecutor.DiscardPolicy())   // schon geschlossen: nichts mehr rechnen
    private var seq = 0L
    private var late = Long.MAX_VALUE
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

    /** Kleine Bilder der Seitenleiste: für sich gemerkt (sonst drängten sie die großen hinaus). */
    private val small = object : LinkedHashMap<Int, BufferedImage>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, BufferedImage>?) = size > 150
    }

    /** Kleines Bild der Seite [src]: kommt erst dran, wenn keine große Seite wartet, und nur, wenn es dann noch [wanted] ist. null = noch nicht da. */
    fun thumb(src: Int, pxPerPt: Float, wanted: () -> Boolean, done: () -> Unit): BufferedImage? {
        synchronized(cache) { small[src]?.let { return it }; if (!pending.add("$src")) return null }
        exec.execute(Job(late--, Runnable {
            val img = if (!wanted()) null else runCatching { renderer.renderImage(src, pxPerPt, ImageType.RGB) }.getOrNull()
                ?: BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, 0xFFFFFF) }
            synchronized(cache) { pending.remove("$src"); if (img != null) small[src] = img }
            SwingUtilities.invokeLater(done)
        }))
        return null
    }

    /** Irgendein schon fertiges Bild der Seite (beim Zoomen gestreckt zeigen, bis das scharfe da ist). */
    fun anyImage(src: Int): BufferedImage? = synchronized(cache) { cache.entries.lastOrNull { it.key.startsWith("$src@") }?.value }

    /** Zeichen der Originalseite (pt, oben links = 0,0, wie angezeigt). Läuft im Render-Thread. */
    fun chars(src: Int, done: (List<CharBox>) -> Unit) {
        exec.execute(Job(seq--, Runnable {
            val out = runCatching { pageText(doc, src) }.getOrDefault(emptyList())
            SwingUtilities.invokeLater { done(out) }
        }))
    }

    /**
     * Links der Originalseite [src], Lage wie angezeigt. Ziel: „url:<Adresse>“ oder „src:<Originalseite>#<Höhe darauf>“.
     * Aus der App exportierte fehlen: deren Stand steht in den Notizen.
     */
    fun links(src: Int, done: (List<PageLink>) -> Unit) {
        exec.execute(Job(seq--, Runnable {
            val out = runCatching {
                val p = doc.getPage(src)
                p.annotations.filterIsInstance<PDAnnotationLink>().mapNotNull { a -> runCatching { link(p, a) }.getOrNull() }
            }.getOrDefault(emptyList())
            SwingUtilities.invokeLater { done(out) }
        }))
    }
    private fun link(p: PDPage, a: PDAnnotationLink): PageLink? {
        if (a.annotationName?.startsWith(PdfExporter.LINK_PREFIX) == true) return null
        val act = a.action; val r = a.rectangle ?: return null
        val to = if (act is PDActionURI) "url:" + (act.uri ?: return null) else target((act as? PDActionGoTo)?.destination ?: a.destination) ?: return null
        val (x0, y0) = shown(p, r.lowerLeftX, r.lowerLeftY); val (x1, y1) = shown(p, r.upperRightX, r.upperRightY)
        return PageLink(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1), to)
    }
    private fun target(d: PDDestination?): String? {
        val t = (if (d is PDNamedDestination) doc.documentCatalog.findNamedDestinationPage(d) else d) as? PDPageDestination ?: return null
        val n = t.retrievePageNumber(); if (n !in 0 until count) return null
        val top = when (t) { is PDPageXYZDestination -> t.top; is PDPageFitWidthDestination -> t.top; else -> -1 }
        return "src:$n" + if (top < 0) "" else "#" + shown(doc.getPage(n), max(0, (t as? PDPageXYZDestination)?.left ?: 0).toFloat(), top.toFloat()).second
    }
    /** Punkt der PDF-Seite, wie er angezeigt wird (umgekehrt wie beim Export). */
    private fun shown(p: PDPage, x: Float, y: Float): Pair<Float, Float> {
        val b = p.cropBox
        return when (((p.rotation % 360) + 360) % 360) {
            90 -> y - b.lowerLeftY to x - b.lowerLeftX
            180 -> b.upperRightX - x to y - b.lowerLeftY
            270 -> b.upperRightY - y to b.upperRightX - x
            else -> x - b.lowerLeftX to b.upperRightY - y
        }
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

    override fun close() { exec.shutdownNow(); runCatching { exec.awaitTermination(2, TimeUnit.SECONDS) }; doc.close(); synchronized(cache) { cache.clear(); small.clear() } }
}
