package de.belm.pdfcanvas

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.MotionEvent
import android.view.View
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Vorschau für die PDF-Werkzeuge: zeigt die erste Seite und darüber, was das Werkzeug tun wird –
 * Zuschnitt-Rahmen (ziehbar), Wasserzeichen, Seitenzahl, Seiten pro Blatt, neues Seitenformat.
 * Alle Maße wie im Werkzeug: Punkt (1/72 Zoll) bzw. Millimeter.
 */
@SuppressLint("ViewConstructor")
class ToolPreview(ctx: Context, src: File) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private var bmp: Bitmap? = null
    /** Seitengröße in pt (aus der PDF, bis sie gelesen ist A4). */
    var pageW = 595f; private set
    var pageH = 842f; private set
    var pageCount = 1; private set
    private var failed = false

    // ---- Werkzeug-Einstellungen, die gezeichnet werden ----
    /** Zuschnitt: links, oben, rechts, unten in mm (null = kein Zuschnitt-Rahmen). */
    var crop: FloatArray? = null
        set(v) { field = v; invalidate() }
    var onCropChange: ((FloatArray) -> Unit)? = null
    var watermark: String? = null; var wmSize = 64f; var wmOpacity = 0.25f; var wmAngle = 45f
    /** Seitenzahl-Text für Seite 1 (null = keine), Größe in pt, 0/1/2 links/Mitte/rechts, oben? */
    var number: String? = null; var numSize = 10f; var numAlign = 1; var numTop = false
    /** Seiten pro Blatt (0 = aus). */
    var nUp = 0
    /** Die meisten Seiten liegen quer (wie in [PdfTools.nUp]; bis alle gelesen sind, zählt die erste). */
    private var wide: Boolean? = null
    /** Neues Seitenformat in pt (null = aus): Inhalt eingepasst und zentriert. */
    var target: android.util.SizeF? = null

    private val main = Handler(Looper.getMainLooper())
    private val paper = Paint().apply { color = Color.WHITE }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x66000000; strokeWidth = d }
    private val dim = Paint().apply { color = 0x99000000.toInt() }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        Thread({
            runCatching {
                show(src) { r ->
                    val n = r.pageCount
                    main.post { pageCount = n; invalidate() }
                    val most = (0 until n).count { i -> r.openPage(i).use { it.width > it.height } } * 2 > n
                    main.post { wide = most; invalidate() }
                }
            }.onFailure { main.post { failed = true; invalidate() } }
            // danach mit der eigenen Handschrift, Kommentaren und Formularinhalten (dauert bei großen Skripten)
            val tmp = File(ctx.cacheDir, "preview-${System.nanoTime()}.pdf")
            runCatching { if (PdfTools.firstPage(ctx, src, tmp)) show(tmp) }
            tmp.delete()
        }, "tool-preview").start()
    }

    /** Seite 1 von [f] zeichnen und zeigen, danach [more]. Blockiert. */
    private fun show(f: File, more: (PdfRenderer) -> Unit = {}) = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { r ->
            r.openPage(0).use { p ->
                val w = p.width.toFloat(); val h = p.height.toFloat()
                val s = 700f / max(w, h)
                val b = Bitmap.createBitmap((w * s).toInt().coerceAtLeast(1), (h * s).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                b.eraseColor(Color.WHITE)
                p.render(b, null, android.graphics.Matrix().apply { setScale(s, s) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                main.post { pageW = w; pageH = h; bmp = b; requestLayout(); invalidate() }
            }
            more(r)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val maxH = (320 * d).toInt()
        setMeasuredDimension(w, resolveSize(min(maxH, (w * 1.3f).toInt()), heightMeasureSpec))
    }

    /** Fläche, in der eine Seite (Seitenverhältnis [aw]:[ah]) mittig eingepasst wird. */
    private fun fit(aw: Float, ah: Float): RectF {
        val pad = 8 * d
        val w = width - 2 * pad; val h = height - 2 * pad
        val s = min(w / aw, h / ah)
        val rw = aw * s; val rh = ah * s
        return RectF((width - rw) / 2, (height - rh) / 2, (width + rw) / 2, (height + rh) / 2)
    }

    private var pageRect = RectF()
    private val mm2pt = 72f / 25.4f

    override fun onDraw(c: Canvas) {
        val b = bmp
        if (b == null) {
            text.color = Ui.MUTED; text.textSize = 13 * d; text.textAlign = Paint.Align.CENTER; text.typeface = Typeface.DEFAULT
            c.drawText(if (failed) L.t("Keine Vorschau möglich") else L.t("Vorschau lädt …"), width / 2f, height / 2f, text)
            return
        }
        val tgt = target
        when {
            nUp > 0 -> drawNUp(c, b)
            tgt != null -> {
                // neues Blatt, Inhalt eingepasst und zentriert (Querformat-Seiten bleiben quer)
                val land = pageW > pageH
                val tw = if (land) max(tgt.width, tgt.height) else min(tgt.width, tgt.height)
                val th = if (land) min(tgt.width, tgt.height) else max(tgt.width, tgt.height)
                val sheet = fit(tw, th)
                c.drawRect(sheet, paper); c.drawRect(sheet, frame)
                val s = min(sheet.width() / pageW, sheet.height() / pageH)
                val iw = pageW * s; val ih = pageH * s
                val r = RectF(sheet.centerX() - iw / 2, sheet.centerY() - ih / 2, sheet.centerX() + iw / 2, sheet.centerY() + ih / 2)
                c.drawBitmap(b, null, r, bmpPaint)
                text.color = Ui.MUTED; text.textSize = 11 * d; text.textAlign = Paint.Align.CENTER; text.typeface = Typeface.DEFAULT
                c.drawText("%.0f × %.0f mm".format(tw / mm2pt, th / mm2pt), sheet.centerX(), sheet.bottom - 4 * d, text)
            }
            else -> {
                pageRect = fit(pageW, pageH)
                c.drawRect(pageRect, paper)
                c.drawBitmap(b, null, pageRect, bmpPaint)
                c.drawRect(pageRect, frame)
                val s = pageRect.width() / pageW
                watermark?.takeIf { it.isNotBlank() }?.let { drawWatermark(c, it, s) }
                number?.let { drawNumber(c, it, s) }
                crop?.let { drawCrop(c, it, s) }
            }
        }
    }

    private fun drawWatermark(c: Canvas, t: String, s: Float) {
        text.typeface = Typeface.DEFAULT_BOLD; text.textSize = wmSize * s; text.textAlign = Paint.Align.CENTER
        text.color = Color.argb((wmOpacity * 255).toInt(), 115, 115, 115)
        c.save()
        c.rotate(-wmAngle, pageRect.centerX(), pageRect.centerY())
        c.drawText(t, pageRect.centerX(), pageRect.centerY() + wmSize * s * 0.35f, text)
        c.restore()
    }

    private fun drawNumber(c: Canvas, t: String, s: Float) {
        text.typeface = Typeface.DEFAULT; text.textSize = numSize * s; text.color = 0xFF333333.toInt()
        val m = 28f * s
        text.textAlign = when (numAlign) { 0 -> Paint.Align.LEFT; 2 -> Paint.Align.RIGHT; else -> Paint.Align.CENTER }
        val x = when (numAlign) { 0 -> pageRect.left + m; 2 -> pageRect.right - m; else -> pageRect.centerX() }
        val y = if (numTop) pageRect.top + m else pageRect.bottom - m + numSize * s / 2
        c.drawText(t, x, y, text)
    }

    private fun cropRect(v: FloatArray, s: Float) = RectF(
        pageRect.left + v[0] * mm2pt * s, pageRect.top + v[1] * mm2pt * s,
        pageRect.right - v[2] * mm2pt * s, pageRect.bottom - v[3] * mm2pt * s)

    private fun drawCrop(c: Canvas, v: FloatArray, s: Float) {
        val r = cropRect(v, s)
        // außerhalb abgedunkelt: das fällt weg
        c.drawRect(pageRect.left, pageRect.top, pageRect.right, r.top, dim)
        c.drawRect(pageRect.left, r.bottom, pageRect.right, pageRect.bottom, dim)
        c.drawRect(pageRect.left, r.top, r.left, r.bottom, dim)
        c.drawRect(r.right, r.top, pageRect.right, r.bottom, dim)
        edge.color = Ui.ACCENT; c.drawRect(r, edge)
        handle.color = Ui.ACCENT
        val hs = 5 * d
        for (x in listOf(r.left, r.centerX(), r.right)) for (y in listOf(r.top, r.centerY(), r.bottom)) {
            if (x == r.centerX() && y == r.centerY()) continue
            c.drawCircle(x, y, hs, handle)
        }
    }

    private fun drawNUp(c: Canvas, b: Bitmap) {
        val sh = PdfTools.sheet(nUp, wide ?: (pageW > pageH)); val cols = sh.cols
        val sheet = fit(sh.w, sh.h)
        c.drawRect(sheet, paper); c.drawRect(sheet, frame)
        val cw = sheet.width() / cols; val ch = sheet.height() / sh.rows
        text.typeface = Typeface.DEFAULT_BOLD; text.textSize = 12 * d; text.textAlign = Paint.Align.CENTER; text.color = Ui.ACCENT
        for (i in 0 until nUp) {
            val cx = sheet.left + (i % cols) * cw; val cy = sheet.top + (i / cols) * ch
            val s = min((cw - 8 * d) / pageW, (ch - 8 * d) / pageH)
            val iw = pageW * s; val ih = pageH * s
            val r = RectF(cx + (cw - iw) / 2, cy + (ch - ih) / 2, cx + (cw + iw) / 2, cy + (ch + ih) / 2)
            c.drawBitmap(b, null, r, bmpPaint); c.drawRect(r, frame)
            c.drawText("${i + 1}", r.centerX(), r.bottom - 6 * d, text)
        }
    }

    // ---- Zuschnitt-Rahmen ziehen: Kanten, Ecken; Werte in mm ----
    private var dragMask = 0 // 1 links, 2 oben, 4 rechts, 8 unten
    private var lastX = 0f; private var lastY = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val v = crop ?: return false
        val s = pageRect.width() / pageW
        if (s <= 0f) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val r = cropRect(v, s); val tol = 22 * d
                dragMask = 0
                if (e.y in r.top - tol..r.bottom + tol) {
                    if (abs(e.x - r.left) < tol) dragMask = dragMask or 1
                    if (abs(e.x - r.right) < tol) dragMask = dragMask or 4
                }
                if (e.x in r.left - tol..r.right + tol) {
                    if (abs(e.y - r.top) < tol) dragMask = dragMask or 2
                    if (abs(e.y - r.bottom) < tol) dragMask = dragMask or 8
                }
                lastX = e.x; lastY = e.y
                if (dragMask != 0) parent?.requestDisallowInterceptTouchEvent(true)
                return dragMask != 0
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragMask == 0) return false
                val dx = (e.x - lastX) / s / mm2pt; val dy = (e.y - lastY) / s / mm2pt
                lastX = e.x; lastY = e.y
                val n = v.copyOf()
                val wMm = pageW / mm2pt; val hMm = pageH / mm2pt; val minMm = 20f
                // obere Grenze kann bei zu groß eingetippten Rändern negativ werden – nicht in coerceIn werfen
                if (dragMask and 1 != 0) n[0] = (n[0] + dx).coerceIn(0f, (wMm - n[2] - minMm).coerceAtLeast(0f))
                if (dragMask and 4 != 0) n[2] = (n[2] - dx).coerceIn(0f, (wMm - n[0] - minMm).coerceAtLeast(0f))
                if (dragMask and 2 != 0) n[1] = (n[1] + dy).coerceIn(0f, (hMm - n[3] - minMm).coerceAtLeast(0f))
                if (dragMask and 8 != 0) n[3] = (n[3] - dy).coerceIn(0f, (hMm - n[1] - minMm).coerceAtLeast(0f))
                crop = n
                onCropChange?.invoke(n)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragMask = 0; return true }
        }
        return false
    }
}
