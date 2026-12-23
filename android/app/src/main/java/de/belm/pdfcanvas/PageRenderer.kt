package de.belm.pdfcanvas

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.util.SizeF
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Seiten rendern mit dem System-PdfRenderer (pdfium im Framework).
 * Unsere Tinte zeichnen wir selbst darüber, deshalb stört es nicht, dass
 * PdfRenderer keine Annotationen rendert.
 *
 * PdfRenderer darf nur eine Seite gleichzeitig offen haben -> ein einziger Render-Thread.
 *
 * Fertige Bilder sind Grafik-Bitmaps (HARDWARE): sie liegen schon im Grafikspeicher, das Hochladen beim Zeichnen
 * entfällt (vorher bis zu 13 MB je Seite mitten im Bild). Gerendert wird in einen wiederverwendeten Puffer.
 * Aufträge: zuletzt angefordert zuerst (das ist das, was gerade zu sehen ist), Vorschaubilder zuletzt.
 */
class PageRenderer private constructor(
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    /** Seitengröße in pt, wie angezeigt (Rotation angewendet). */
    val sizes: Array<SizeF>,
) : Closeable {

    class Base(val bmp: Bitmap, val pxPerPt: Float)
    class Tile(val page: Int, val rect: RectF, val bmp: Bitmap, val pxPerPt: Float, val gen: Int)

    /** Auftrag mit Vorrang: kleinere [prio] zuerst, bei gleicher der neueste. */
    private class Job(val prio: Int, val seq: Long, val task: Runnable) : Runnable, Comparable<Job> {
        override fun run() = task.run()
        override fun compareTo(other: Job) = if (prio != other.prio) prio.compareTo(other.prio) else other.seq.compareTo(seq)
    }
    private var seq = 0L
    private val exec = java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.PriorityBlockingQueue<Runnable>()) { r -> Thread(r, "pdf-render").apply { priority = Thread.NORM_PRIORITY + 1 } }

    // nur auf dem Render-Thread: zuletzt geöffnete Seite (Ausschnitte derselben Seite lesen sie nicht jedes Mal neu ein)
    // und der Puffer, in den gerendert wird
    private var openNr = -1
    private var openPage: PdfRenderer.Page? = null
    private val scratch = ArrayList<Bitmap>(2)

    private fun page(i: Int): PdfRenderer.Page {
        openPage?.let { if (openNr == i) return it; it.close() }
        openPage = null; openNr = -1
        return renderer.openPage(i).also { openPage = it; openNr = i }
    }

    /** Puffer passender Größe; die zwei zuletzt gebrauchten Größen bleiben (Seitenbilder und Vorschaubilder wechseln sich ab). */
    private fun buffer(w: Int, h: Int): Bitmap {
        scratch.firstOrNull { it.width == w && it.height == h }?.let { scratch.remove(it); scratch.add(it); return it }
        if (scratch.size >= 2) scratch.removeAt(0).recycle()
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { scratch.add(it) }
    }

    /** Fertiges Bild für die Anzeige: Kopie in den Grafikspeicher (geht das nicht, eine normale Kopie). */
    private fun finish(b: Bitmap): Bitmap = b.copy(Bitmap.Config.HARDWARE, false) ?: b.copy(Bitmap.Config.ARGB_8888, false)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false

    private val cache = object : LruCache<Int, Base>(
        (Runtime.getRuntime().maxMemory() / 4).coerceAtMost(320L shl 20).toInt()
    ) {
        override fun sizeOf(key: Int, value: Base) = value.bmp.byteCount
    }
    private val pendingBase = HashSet<Int>()

    val pageCount get() = sizes.size

    // ---- kleine Vorschaubilder für die Seitenübersicht ----
    private val thumbs = object : LruCache<Int, Bitmap>(24 shl 20) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private val pendingThumb = HashSet<Int>()

    private val thumbPx = HashMap<Int, Int>()

    fun thumb(i: Int): Bitmap? = thumbs.get(i)

    /** Auftrag an den Render-Thread; nach [close] (Dokument zu, View zeichnet noch einmal) still verwerfen. */
    private fun run(prio: Int = PRIO_BASE, task: () -> Unit): Boolean {
        if (closed) return false
        return try { exec.execute(Job(prio, ++seq, Runnable(task))); true } catch (_: java.util.concurrent.RejectedExecutionException) { false }
    }

    fun requestThumb(i: Int, widthPx: Int, done: (Int, Bitmap) -> Unit) {
        // vorhandenes Bild nur nehmen, wenn es mindestens so breit ist (sonst unscharf hochskaliert)
        thumbs.get(i)?.takeIf { (thumbPx[i] ?: 0) >= (widthPx * 0.95f).toInt() }?.let { done(i, it); return }
        if (closed || !pendingThumb.add(i)) return
        if (!run(PRIO_THUMB) {
            val b = runCatching { renderBase(i, widthPx / sizes[i].width)?.bmp }.getOrNull()
            main.post {
                pendingThumb.remove(i)
                if (b != null && !closed) { thumbs.put(i, b); thumbPx[i] = widthPx; done(i, b) }
            }
        }) pendingThumb.remove(i)
    }

    fun base(i: Int): Base? = cache.get(i)

    /** Ganze Seite in niedriger Auflösung (Übersicht beim Scrollen). Nur vom UI-Thread. */
    fun requestBase(i: Int, pxPerPt: Float, wanted: (Int) -> Boolean = { true }, done: () -> Unit) {
        val have = cache.get(i)
        if (have != null && have.pxPerPt >= pxPerPt * 0.95f) return
        if (closed || !pendingBase.add(i)) return
        if (!run {
            // beim schnellen Scrollen längst weggescrollt: nicht mehr rendern
            val b = if (wanted(i)) runCatching { renderBase(i, pxPerPt) }.getOrNull() else null
            main.post {
                pendingBase.remove(i)
                if (b != null && !closed) { cache.put(i, b); done() }
            }
        }) pendingBase.remove(i)
    }

    /** Scharfer Ausschnitt [rect] (pt) einer Seite bei aktuellem Zoom. */
    fun requestTile(i: Int, rect: RectF, pxPerPt: Float, gen: Int, isCurrent: (Int) -> Boolean, done: (Tile) -> Unit) {
        run(PRIO_TILE) {
            if (!isCurrent(gen) || closed) return@run
            val t = runCatching { renderTile(i, rect, pxPerPt, gen) }.getOrNull() ?: return@run
            main.post { if (!closed) done(t) }
        }
    }

    fun dropBases(keep: Set<Int>) {
        cache.snapshot().keys.filter { it !in keep }.forEach { cache.remove(it) }
    }

    private fun renderBase(i: Int, pxPerPt: Float): Base? {
        if (closed) return null
        val s = sizes[i]
        val w = (s.width * pxPerPt).roundToInt().coerceAtLeast(1)
        val h = (s.height * pxPerPt).roundToInt().coerceAtLeast(1)
        val bmp = buffer(w, h)
        bmp.eraseColor(Color.WHITE)
        val p = page(i)
        val m = Matrix().apply { setScale(w / p.width.toFloat(), h / p.height.toFloat()) }
        p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return Base(finish(bmp), w / s.width)
    }

    private fun renderTile(i: Int, rect: RectF, pxPerPt: Float, gen: Int): Tile? {
        if (closed) return null
        // Größe auf 256 px aufrunden (etwas mehr Fläche): der Puffer passt so meist wieder, und kurzes Schieben braucht keinen neuen Ausschnitt
        val s = sizes[i]
        val q = 256
        val w = (((rect.width() * pxPerPt).roundToInt() + q - 1) / q * q).coerceAtMost(max(1, (s.width * pxPerPt).roundToInt()))
        val h = (((rect.height() * pxPerPt).roundToInt() + q - 1) / q * q).coerceAtMost(max(1, (s.height * pxPerPt).roundToInt()))
        if (w < 1 || h < 1) return null
        val r = RectF(rect.left, rect.top, rect.left + w / pxPerPt, rect.top + h / pxPerPt)
        // nicht über die Seite hinaus: dann nach links/oben verschieben
        if (r.right > s.width) r.offset(max(-r.left, s.width - r.right), 0f)
        if (r.bottom > s.height) r.offset(0f, max(-r.top, s.height - r.bottom))
        val bmp = buffer(w, h)
        bmp.eraseColor(Color.WHITE)
        val p = page(i)
        val m = Matrix().apply {
            setTranslate(-r.left, -r.top)
            postScale(pxPerPt, pxPerPt)
        }
        p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return Tile(i, RectF(r), finish(bmp), pxPerPt, gen)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching {
            exec.execute(Job(PRIO_CLOSE, Long.MAX_VALUE, Runnable {
                runCatching { openPage?.close() }; openPage = null
                scratch.forEach { it.recycle() }; scratch.clear()
                runCatching { renderer.close() }
                runCatching { pfd.close() }
            }))
        }
        exec.shutdown()
        cache.evictAll()
        thumbs.evictAll()
    }

    companion object {
        private const val PRIO_TILE = 0
        private const val PRIO_BASE = 1
        private const val PRIO_THUMB = 2
        /** Schließen erst, wenn nichts mehr wartet (die Aufträge prüfen selbst, ob noch geschlossen ist). */
        private const val PRIO_CLOSE = 9

        /** Blockiert (Seitengrößen lesen) — im Hintergrund aufrufen. */
        /** [sizeCache]: Seitengrößen merken – sie einzeln abzufragen kostet bei langen Skripten bei jedem Öffnen Sekunden. */
        /** [onPage]: Fortschritt (Seite, Anzahl), solange die Größen einzeln gelesen werden. */
        fun open(file: File, sizeCache: File? = null, onPage: ((Int, Int) -> Unit)? = null): PageRenderer {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val r = try {
                PdfRenderer(pfd)
            } catch (e: Exception) {
                pfd.close()
                // so meldet Android eine PDF mit Passwort – mit der Datei-Freigabe hat das nichts zu tun
                throw if (e is SecurityException) java.io.IOException(L.t("Die PDF ist mit einem Passwort geschützt – zuerst „Entsperren“ verwenden")) else e
            }
            if (r.pageCount == 0) { r.close(); throw java.io.IOException(L.t("Die PDF hat keine Seiten")) }
            val n = r.pageCount
            val known = runCatching {
                sizeCache?.takeIf { it.length() == n * 8L }?.readBytes()?.let { java.nio.ByteBuffer.wrap(it) }
                    ?.let { b -> Array(n) { SizeF(b.getFloat(), b.getFloat()) } }?.takeIf { a -> a.all { it.width >= 1f && it.height >= 1f } }
            }.getOrNull()
            val sizes = known ?: try {
                Array(n) { i -> if (i and 7 == 0) onPage?.invoke(i, n); r.openPage(i).use { SizeF(max(it.width, 1).toFloat(), max(it.height, 1).toFloat()) } }
            } catch (e: Exception) {
                runCatching { r.close() }; runCatching { pfd.close() }; throw e
            }.also { a ->
                runCatching {
                    val b = java.nio.ByteBuffer.allocate(n * 8)
                    for (s in a) { b.putFloat(s.width); b.putFloat(s.height) }
                    sizeCache?.writeBytes(b.array())
                }
            }
            return PageRenderer(pfd, r, sizes)
        }
    }
}
