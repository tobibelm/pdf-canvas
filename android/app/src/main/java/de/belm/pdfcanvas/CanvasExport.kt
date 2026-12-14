package de.belm.pdfcanvas

import android.graphics.RectF
import android.widget.LinearLayout
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import java.io.File
import kotlin.math.ceil
import kotlin.math.max

/**
 * Unendliche Leinwand exportieren: ein Ausschnitt (Seiten-Koordinaten, pt) als eine große Seite oder auf A4 verteilt.
 * Die Leinwand wird wie jede Seite mit Rand exportiert, danach schneiden Media-/CropBox den Ausschnitt heraus.
 */
object CanvasExport {
    /** Rand um den Inhalt bei „Alles mit Inhalt“. */
    val PAD = 10 * MM
    /** Größte Seite, die PDF-Programme sicher anzeigen (200 Zoll). */
    const val MAX_PAGE = 14400f

    /** [r] in Kacheln [tw]×[th] zerlegen, zeilenweise von oben links; die letzte Zeile/Spalte ragt über [r] hinaus (volle Blätter). */
    fun tiles(r: RectF, tw: Float, th: Float): List<RectF> {
        val nx = max(1, ceil(r.width() / tw - 1e-3f).toInt()); val ny = max(1, ceil(r.height() / th - 1e-3f).toInt())
        // Blätter um den Ausschnitt mittig verteilen
        val x0 = r.centerX() - nx * tw / 2; val y0 = r.centerY() - ny * th / 2
        return (0 until ny).flatMap { j -> (0 until nx).map { i -> RectF(x0 + i * tw, y0 + j * th, x0 + (i + 1) * tw, y0 + (j + 1) * th) } }
    }

    /** Liegt auf [pg] etwas (Strich, Text, Bild, Markierung) im Bereich [r]? Leere A4-Blätter fallen so weg. */
    fun hasContent(pg: PageInk, r: RectF): Boolean =
        pg.strokes.any { r.intersects(it.minX, it.minY, it.maxX, it.maxY) } || pg.texts.any { RectF.intersects(r, it.bounds()) } ||
            pg.images.any { RectF.intersects(r, it.bounds()) } ||
            pg.highlights.any { h -> (0 until h.rects.size / 4).any { k -> r.intersects(h.rects[4 * k], h.rects[4 * k + 1], h.rects[4 * k + 2], h.rects[4 * k + 3]) } }

    /**
     * Snapshot so verändern, dass der Rand von Seite 0 genau bis [r] reicht (dort wird Papier gezeichnet), und alles
     * außerhalb weglassen – sonst stünde es unsichtbar (nur weggeschnitten) mit in der Datei.
     */
    fun fitMargins(snap: DocState, w: Float, h: Float, r: RectF) {
        val pg = snap.page(snap.layout[0].id)
        pg.strokes.retainAll { r.intersects(it.minX, it.minY, it.maxX, it.maxY) }
        pg.texts.retainAll { RectF.intersects(r, it.bounds()) }
        pg.images.retainAll { RectF.intersects(r, it.bounds()) }
        pg.highlights.retainAll { h -> (0 until h.rects.size / 4).any { k -> r.intersects(h.rects[4 * k], h.rects[4 * k + 1], h.rects[4 * k + 2], h.rects[4 * k + 3]) } }
        pg.links.clear()
        pg.marginL = max(0f, -r.left); pg.marginT = max(0f, -r.top)
        pg.marginPt = max(0f, r.right - w); pg.marginB = max(0f, r.bottom - h)
    }

    /**
     * Exportierte Leinwand [pdf] (eine Seite, Ränder wie in [snap]) auf die Blätter [parts] zuschneiden.
     * Alle Blätter teilen sich denselben Seiteninhalt, nur der sichtbare Kasten unterscheidet sich.
     */
    fun crop(pdf: File, out: File, snap: DocState, parts: List<RectF>) {
        val pg = snap.page(snap.layout[0].id)
        PDDocument.load(pdf, MemoryUsageSetting.setupMixed(48L shl 20)).use { doc ->
            val page = doc.getPage(0)
            // Ursprung der Originalseite aus der CropBox zurückrechnen (Exporter: Anzeige x→llx+x, y→ury−y)
            val cb = page.cropBox
            val llx = cb.lowerLeftX + pg.marginL; val ury = cb.upperRightY - pg.marginT
            fun box(r: RectF) = PDRectangle(llx + r.left, ury - r.bottom, r.width(), r.height())
            for ((k, r) in parts.withIndex()) {
                val p = if (k == 0) page else PDPage(COSDictionary(page.cosObject)).also { doc.addPage(it) }
                p.mediaBox = box(r); p.cropBox = box(r)
            }
            doc.save(out)
        }
    }
}

/** Export-Dialog der Leinwand: Bereich (alles mit Inhalt / sichtbar), eine Seite oder A4-Blätter, PDF oder Bild. */
internal fun EditorActivity.canvasExportDialog() {
    val s = active.s ?: return
    val v = active.view
    val ref = s.doc.layout.firstOrNull() ?: return
    var area = prefs.getInt("cvArea", 0)    // 0 alles mit Inhalt, 1 sichtbarer Bereich
    var split = prefs.getInt("cvSplit", 0)  // 0 eine Seite, 1 A4-Blätter
    var fmt = prefs.getInt("cvFmt", 0)      // 0 PDF, 1 PNG
    ui.dialog(L.t("Leinwand exportieren"), sub = L.t("Die Leinwand selbst bleibt in der App")) { card, close ->
        ui.label(card, L.t("Bereich"))
        ui.segmented(card, listOf(L.t("Alles mit Inhalt"), L.t("Sichtbarer Bereich")), area) { area = it; prefs.edit().putInt("cvArea", it).apply() }
        ui.hint(card, L.t("Sichtbarer Bereich: vorher so hin- und herschieben und zoomen, dass genau der gewünschte Ausschnitt zu sehen ist."))
        ui.label(card, L.t("Format"))
        ui.segmented(card, listOf("PDF", L.t("Bild (PNG)")), fmt) { fmt = it; prefs.edit().putInt("cvFmt", it).apply() }
        ui.label(card, L.t("Aufteilung (PDF)"))
        ui.segmented(card, listOf(L.t("Eine große Seite"), L.t("A4-Blätter")), split) { split = it; prefs.edit().putInt("cvSplit", it).apply() }
        shareOrSave(card) { share ->
            val r = if (area == 1) v.visiblePageRect(0) else s.doc.peek(ref.id)?.contentBounds()?.apply { inset(-CanvasExport.PAD, -CanvasExport.PAD) }
            if (r == null || r.isEmpty) { toast(L.t("Noch nichts auf der Leinwand")); return@shareOrSave }
            val png = fmt == 1
            // zu groß für eine Seite: dann auf A4 verteilen (PDF-Programme zeigen größere Seiten nicht an)
            val tiled = !png && (split == 1 || r.width() > CanvasExport.MAX_PAGE || r.height() > CanvasExport.MAX_PAGE)
            if (png && (r.width() > CanvasExport.MAX_PAGE || r.height() > CanvasExport.MAX_PAGE)) { toast(L.t("Zu groß für ein Bild – nimm PDF mit A4-Blättern"), long = true); return@shareOrSave }
            close()
            val base = s.name.removeSuffix(".pdf")
            buildThenSave(s, if (png) "$base.png" else "$base.pdf", if (png) "image/png" else "application/pdf", L.t("Leinwand exportiert"), share) { snap, outFile ->
                // A4 hoch oder quer – je nachdem, was zum Ausschnitt passt
                val parts = if (tiled) {
                    val a4 = PdfMaker.sizeOf("A4", r.width() > r.height())
                    val pg = snap.page(ref.id)
                    CanvasExport.tiles(r, a4.width, a4.height).let { all -> all.filter { CanvasExport.hasContent(pg, it) }.ifEmpty { all.take(1) } }
                } else listOf(r)
                val all = RectF(parts[0]).apply { parts.forEach { union(it) } }
                CanvasExport.fitMargins(snap, ref.w, ref.h, all)
                val tmp = exportTemp(s.sha, snap)
                val cut = File(cacheDir, "canvas-cut-${System.nanoTime()}.pdf")
                try {
                    CanvasExport.crop(tmp, if (png) cut else outFile, snap, parts)
                    if (png) {
                        val img = FormatExport.renderPages(this, cut, android.graphics.Bitmap.CompressFormat.PNG, 100, 200f, 6000).first()
                        try { img.file.inputStream().use { i -> outFile.outputStream().use { i.copyTo(it) } } } finally { img.file.delete() }
                    }
                } finally { tmp.delete(); cut.delete() }
                if (tiled && parts.size > 1) L.t("Leinwand exportiert ({0} A4-Blätter)", parts.size) else null
            }
        }
    }
}
