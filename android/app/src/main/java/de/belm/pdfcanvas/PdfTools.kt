package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.SizeF
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.File
import kotlin.math.max

/** PDF-Werkzeuge ohne Oberfläche: teilen und komprimieren. */
object PdfTools {

    fun pageCount(ctx: Context, f: File): Int {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        return PDDocument.load(f, MemoryUsageSetting.setupTempFileOnly()).use { it.numberOfPages }
    }

    /**
     * „1-3, 5, 7-9“ → je Bereich ein Teil (Seitenindizes ab 0). null bei Unsinn. Seiten dürfen in mehreren Teilen vorkommen.
     */
    fun parseRanges(text: String, pages: Int): List<List<Int>>? {
        val out = ArrayList<List<Int>>()
        // Trenner: Komma, Semikolon, Leerzeichen, Punkt, Schrägstrich (die Zahlentastatur hat kein Komma); „8-“ = bis zum Ende
        val norm = text.replace('–', '-').replace('—', '-').replace(Regex("\\s*-\\s*"), "-")
        for (raw in norm.split(Regex("[,;./\\s]+"))) {
            val t = raw.trim()
            if (t.isEmpty()) continue
            val m = Regex("^(\\d+)(?:-(\\d*))?$").matchEntire(t) ?: return null
            // zu lange Zahl (über Int): ungültig statt Absturz
            val a = m.groupValues[1].toIntOrNull() ?: return null
            val b = when { m.groups[2] == null -> a; m.groupValues[2].isEmpty() -> pages; else -> m.groupValues[2].toIntOrNull() ?: return null }
            if (a < 1 || b < a || b > pages) return null
            out.add((a - 1 until b).toList())
        }
        return out.ifEmpty { null }
    }

    /** „1-3, 5“ -> Seitenindizes; leer = alle (null). Ungültig: Ausnahme. */
    fun pageSet(text: String, pages: Int): Set<Int>? {
        if (text.isBlank()) return null
        val parts = parseRanges(text, pages) ?: throw IllegalArgumentException(L.t("Seitenbereich bitte wie „1-3, 5“ angeben (1 bis {0})", pages))
        return parts.flatten().toSet()
    }

    /** Alle [n] Seiten ein Teil: bei 10 Seiten und n = 4 → 1–4, 5–8, 9–10. */
    fun everyN(n: Int, pages: Int): List<List<Int>> =
        (0 until pages step n.coerceAtLeast(1)).map { s -> (s until minOf(pages, s + n.coerceAtLeast(1))).toList() }

    /** Jeden Teil als eigene PDF schreiben; [made] bekommt Teilnummer (ab 0) und die fertige Datei. */
    fun split(ctx: Context, src: File, parts: List<List<Int>>, made: (Int, File) -> Unit) {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        parts.forEachIndexed { idx, keep ->
            val want = keep.toSet()
            val out = File.createTempFile("part", ".pdf", ctx.cacheDir)
            try {
                PDDocument.load(src, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                    // von hinten löschen: Seitenreihenfolge der Auswahl bleibt wie im Original
                    for (i in doc.numberOfPages - 1 downTo 0) if (i !in want) doc.removePage(i)
                    doc.save(out)
                }
                made(idx, out)
            } finally { out.delete() }
        }
    }

    /** Stufen: längste Bildkante in Pixeln und JPEG-Güte. */
    enum class Level(val label: String, val hint: String, val maxPx: Int, val quality: Float) {
        LIGHT("Leicht", "Bilder bis 2400 px, kaum sichtbar", 2400, 0.85f),
        MEDIUM("Mittel", "Bilder bis 1600 px – gut für Bildschirm und Mail", 1600, 0.70f),
        STRONG("Stark", "Bilder bis 1000 px – kleinste Datei", 1000, 0.55f)
    }

    /**
     * Bilder verkleinern und neu als JPEG packen. Text, Vektoren und Notizen bleiben unverändert.
     * Bilder mit Transparenz/Maske bleiben, wie sie sind. Gibt die Anzahl neu gepackter Bilder zurück.
     */
    fun compress(ctx: Context, src: File, out: File, level: Level): Int {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        var changed = 0
        PDDocument.load(src, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val seen = HashSet<Any>()
            fun walk(res: PDResources?, depth: Int) {
                if (res == null || depth > 3) return
                for (name in res.xObjectNames.toList()) {
                    val x = runCatching { res.getXObject(name) }.getOrNull() ?: continue
                    if (!seen.add(x.cosObject)) continue
                    if (x is PDFormXObject) { walk(x.resources, depth + 1); continue }
                    if (x !is PDImageXObject) continue
                    val repl = runCatching { shrink(doc, x, level) }.getOrNull() ?: continue
                    res.put(name, repl)
                    changed++
                }
            }
            for (page in doc.pages) walk(page.resources, 0)
            doc.save(out)
        }
        return changed
    }

    private fun shrink(doc: PDDocument, x: PDImageXObject, level: Level): PDImageXObject? {
        if (x.isStencil || x.mask != null || x.softMask != null) return null
        val w = x.width; val h = x.height
        if (w <= 0 || h <= 0) return null
        val longSide = max(w, h)
        // schon klein und schon JPEG: nichts zu gewinnen
        if (longSide <= level.maxPx && x.suffix == "jpg") return null
        var sub = 1
        while (longSide / (sub * 2) >= level.maxPx) sub *= 2
        val full: Bitmap = (if (sub > 1) x.getImage(Rect(0, 0, w, h), sub) else x.image) ?: return null
        var bmp = full
        if (max(bmp.width, bmp.height) > level.maxPx) {
            val k = level.maxPx.toFloat() / max(bmp.width, bmp.height)
            bmp = Bitmap.createScaledBitmap(full, max(1, (bmp.width * k).toInt()), max(1, (bmp.height * k).toInt()), true)
            if (bmp !== full) full.recycle()
        }
        val result = JPEGFactory.createFromImage(doc, bmp, level.quality)
        bmp.recycle()
        return result
    }

    private fun open(ctx: Context, f: File, pw: String = ""): PDDocument {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        return PDDocument.load(f, pw, MemoryUsageSetting.setupTempFileOnly())
    }

    /** Nur Zeichen, die [font] darstellen kann – alles andere wird „?“ (sonst bricht das Schreiben ab). */
    private fun safe(font: com.tom_roush.pdfbox.pdmodel.font.PDFont, t: String) =
        t.map { ch -> if (ch.code >= 32 && runCatching { font.encode(ch.toString()) }.isSuccess) ch else '?' }.joinToString("")

    /**
     * Seite [idx] als Form einbinden, so wie sie angezeigt wird (mit /Rotate gedreht, ohne Verzerrung).
     * Liefert Form, angezeigte Breite/Höhe und die Matrix, die die Form auf (0,0)–(w,h) legt.
     * (LayerUtility dreht selbst, streckt dabei aber auf die ungedrehte Seitenform – das wäre verzerrt.)
     */
    private class Placed(val form: com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject, val w: Float, val h: Float, val m: Matrix)

    private fun place(lu: LayerUtility, sd: PDDocument, idx: Int): Placed {
        val form = lu.importPageAsForm(sd, idx)
        form.cosObject.removeItem(com.tom_roush.pdfbox.cos.COSName.MATRIX)
        val b = form.bBox
        val x0 = b.lowerLeftX; val y0 = b.lowerLeftY; val bw = b.width; val bh = b.height
        return when (((sd.getPage(idx).rotation % 360) + 360) % 360) {
            90 -> Placed(form, bh, bw, Matrix(0f, -1f, 1f, 0f, -y0, bw + x0))
            180 -> Placed(form, bw, bh, Matrix(-1f, 0f, 0f, -1f, bw + x0, bh + y0))
            270 -> Placed(form, bh, bw, Matrix(0f, 1f, -1f, 0f, bh + y0, -x0))
            else -> Placed(form, bw, bh, Matrix(1f, 0f, 0f, 1f, -x0, -y0))
        }
    }

    /** Passwort zum Öffnen setzen (AES-128). [print]/[copy]: ob Drucken bzw. Text kopieren erlaubt bleibt. */
    fun protect(ctx: Context, src: File, out: File, password: String, print: Boolean, copy: Boolean) {
        open(ctx, src).use { doc ->
            val ap = AccessPermission().apply { setCanPrint(print); setCanExtractContent(copy); setCanModify(false) }
            val pol = StandardProtectionPolicy(password + "·owner", password, ap).apply { encryptionKeyLength = 128; isPreferAES = true }
            doc.protect(pol)
            doc.save(out)
        }
    }

    /** Passwortschutz und Sperren entfernen (das Öffnen-Passwort muss bekannt sein, falls es eins gibt). */
    fun unlock(ctx: Context, src: File, out: File, password: String) {
        open(ctx, src, password).use { doc ->
            doc.isAllSecurityToBeRemoved = true
            doc.save(out)
        }
    }

    /** Drehung der Seite wie angezeigt (0, 90, 180, 270). */
    private fun rotOf(page: PDPage) = (((page.rotation % 360) + 360) % 360)

    /** Anzeige (x rechts, y runter, Ursprung oben links) → PDF-User-Space, wie beim Anzeigen gedreht. */
    private fun dispToUser(box: PDRectangle, rot: Int, x: Float, y: Float): Pair<Float, Float> = when (rot) {
        90 -> (box.lowerLeftX + y) to (box.lowerLeftY + x)
        180 -> (box.upperRightX - x) to (box.lowerLeftY + y)
        270 -> (box.upperRightX - y) to (box.upperRightY - x)
        else -> (box.lowerLeftX + x) to (box.upperRightY - y)
    }

    /** Ränder abschneiden (mm, von der angezeigten Seite aus gesehen). Der Inhalt bleibt, nur der sichtbare Ausschnitt wird kleiner. */
    fun crop(ctx: Context, src: File, out: File, left: Float, top: Float, right: Float, bottom: Float, only: Set<Int>? = null) {
        open(ctx, src).use { doc ->
            for ((pi, page) in doc.pages.withIndex()) {
                if (only != null && pi !in only) continue
                val box = page.cropBox ?: page.mediaBox
                var l = left; var t = top; var r = right; var b = bottom
                // Anzeige-Ränder auf die Originalseite umrechnen (bei /Rotate 90/270 stehen sie um 90° verdreht)
                when (rotOf(page)) {
                    90 -> { l = top; t = right; r = bottom; b = left }
                    180 -> { l = right; r = left; t = bottom; b = top }
                    270 -> { l = bottom; b = right; r = top; t = left }
                }
                val x0 = box.lowerLeftX + l * MM; val y0 = box.lowerLeftY + b * MM
                val w = box.width - (l + r) * MM; val h = box.height - (t + b) * MM
                require(w > 20f && h > 20f) { L.t("Die Ränder sind zu groß für die Seite") }
                val nb = PDRectangle(x0, y0, w, h)
                page.cropBox = nb; page.mediaBox = nb
            }
            doc.save(out)
        }
    }

    /** Text als Wasserzeichen quer über jede Seite ([angle] in Grad, [opacity] 0–1). */
    fun watermark(ctx: Context, src: File, out: File, text: String, size: Float, opacity: Float, angle: Float, only: Set<Int>? = null) {
        open(ctx, src).use { doc ->
            val font = PDType1Font.HELVETICA_BOLD
            val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = opacity; strokingAlphaConstant = opacity }
            val t = safe(font, text)
            for ((pi, page) in doc.pages.withIndex()) {
                if (only != null && pi !in only) continue
                val box = page.cropBox ?: page.mediaBox
                val tw = font.getStringWidth(t) / 1000f * size
                // auf gedrehten Seiten den Winkel mitdrehen, damit der Text so schräg steht wie eingestellt
                val a = Math.toRadians((angle + rotOf(page)).toDouble())
                val cx = box.lowerLeftX + box.width / 2; val cy = box.lowerLeftY + box.height / 2
                val x = (cx - Math.cos(a) * tw / 2 + Math.sin(a) * size * 0.35).toFloat()
                val y = (cy - Math.sin(a) * tw / 2 - Math.cos(a) * size * 0.35).toFloat()
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.setGraphicsStateParameters(gs)
                    cs.setNonStrokingColor(0.45f, 0.45f, 0.45f)
                    cs.beginText(); cs.setFont(font, size)
                    cs.setTextMatrix(Matrix.getRotateInstance(a, x, y))
                    cs.showText(t); cs.endText()
                }
            }
            doc.save(out)
        }
    }

    /** Seitenzahlen. [align]: 0 links, 1 Mitte, 2 rechts; [top]: oben statt unten; [format] mit {n} und {N}. */
    fun pageNumbers(ctx: Context, src: File, out: File, format: String, align: Int, top: Boolean, start: Int, size: Float = 10f, only: Set<Int>? = null, skipFirst: Boolean = false) {
        open(ctx, src).use { doc ->
            val font = PDType1Font.HELVETICA
            val total = doc.numberOfPages
            for ((i, page) in doc.pages.withIndex()) {
                if (only != null && i !in only) continue
                if (skipFirst && i == 0) continue
                val box = page.cropBox ?: page.mediaBox
                val rot = rotOf(page)
                val t = safe(font, format.replace("{n}", (start + i).toString()).replace("{N}", (start + total - 1).toString()))
                val tw = font.getStringWidth(t) / 1000f * size
                val m = 28f
                // in Anzeige-Koordinaten rechnen (Breite/Höhe je nach Drehung getauscht) und dann in den User-Space abbilden
                val shownW = if (rot == 90 || rot == 270) box.height else box.width
                val shownH = if (rot == 90 || rot == 270) box.width else box.height
                val xd = when (align) { 0 -> m; 2 -> shownW - m - tw; else -> (shownW - tw) / 2 }
                val yd = if (top) m else shownH - m + size / 2
                val (x, y) = dispToUser(box, rot, xd, yd)
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.setNonStrokingColor(0.2f, 0.2f, 0.2f)
                    cs.beginText(); cs.setFont(font, size)
                    cs.setTextMatrix(Matrix.getRotateInstance(Math.toRadians(rot.toDouble()), x, y))
                    cs.showText(t); cs.endText()
                }
            }
            doc.save(out)
        }
    }

    /** Titel, Autor, Thema, Stichwörter, Programm lesen (leere Werte fehlen). */
    fun readMetadata(ctx: Context, src: File): Map<String, String> = open(ctx, src).use { doc ->
        val i = doc.documentInformation
        listOf("title" to i.title, "author" to i.author, "subject" to i.subject, "keywords" to i.keywords,
            "creator" to i.creator, "producer" to i.producer).mapNotNull { (k, v) -> v?.takeIf { it.isNotBlank() }?.let { k to it } }.toMap()
    }

    /** Titel, Autor, Thema, Stichwörter setzen (leer = entfernen); alte XMP-Angaben fallen weg, damit nichts widerspricht. */
    fun setMetadata(ctx: Context, src: File, out: File, m: Map<String, String>) {
        open(ctx, src).use { doc ->
            val i = doc.documentInformation
            i.title = m["title"]?.ifBlank { null }; i.author = m["author"]?.ifBlank { null }
            i.subject = m["subject"]?.ifBlank { null }; i.keywords = m["keywords"]?.ifBlank { null }
            doc.documentInformation = i
            doc.documentCatalog.metadata = null
            doc.save(out)
        }
    }

    /** Alle Angaben zu Titel, Autor usw. (auch XMP) entfernen. */
    fun clearMetadata(ctx: Context, src: File, out: File) {
        open(ctx, src).use { doc ->
            doc.documentInformation = PDDocumentInformation()
            doc.documentCatalog.metadata = null
            doc.save(out)
        }
    }

    /** Formularfeld zum Ausfüllen: [check] Kontrollkästchen ("on"/"off"), [options] Auswahl- bzw. Optionsfeld. */
    class FormField(val name: String, val label: String, val value: String, val check: Boolean, val options: List<String>, val multi: Boolean)

    /** Ausfüllbare Felder (Text, Kontrollkästchen, Auswahl, Optionsfelder); Schaltflächen und Signaturen nicht. */
    fun formFields(ctx: Context, src: File): List<FormField> = open(ctx, src).use { doc ->
        val form = doc.documentCatalog.acroForm ?: return@use emptyList()
        val out = ArrayList<FormField>()
        for (f in form.fieldTree) {
            val name = f.fullyQualifiedName ?: continue
            val label = f.alternateFieldName?.takeIf { it.isNotBlank() } ?: f.partialName ?: name
            when (f) {
                is com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField ->
                    out.add(FormField(name, label, f.value ?: "", false, emptyList(), f.isMultiline))
                is com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox ->
                    out.add(FormField(name, label, if (f.isChecked) "on" else "off", true, emptyList(), false))
                is com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton ->
                    out.add(FormField(name, label, f.value ?: "", false, f.onValues.toList().sorted(), false))
                is com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice -> {
                    // gespeichert ist der Exportwert – angezeigt und ausgewählt wird der Anzeigetext
                    val display = f.optionsDisplayValues.ifEmpty { f.options }
                    val v = f.value.firstOrNull() ?: ""
                    val i = f.optionsExportValues.indexOf(v)
                    out.add(FormField(name, label, if (i in display.indices) display[i] else v, false, display, false))
                }
                else -> Unit
            }
        }
        out
    }

    /** Werte eintragen ([values]: Feldname → Wert, leer = unverändert); [flat]: danach fest einbrennen. */
    fun fillForm(ctx: Context, src: File, out: File, values: Map<String, String>, flat: Boolean) {
        open(ctx, src).use { doc ->
            val form = doc.documentCatalog.acroForm ?: throw IllegalArgumentException(L.t("Keine Formularfelder"))
            form.needAppearances = false
            for ((name, v) in values) {
                val f = form.getField(name) ?: continue
                runCatching {
                    when (f) {
                        is com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox -> if (v == "on") f.check() else f.unCheck()
                        is com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice -> {
                            // angezeigter Text → Exportwert
                            val i = f.optionsDisplayValues.indexOf(v)
                            if (v.isNotEmpty()) f.setValue(if (i >= 0 && i < f.optionsExportValues.size) f.optionsExportValues[i] else v)
                        }
                        else -> if (v.isNotEmpty() || f.valueAsString.isNotEmpty()) f.setValue(v)
                    }
                }
            }
            if (flat) form.flatten()
            doc.save(out)
        }
    }

    /** Formulare und/oder Anmerkungen fest in die Seiten einbrennen. */
    fun flatten(ctx: Context, src: File, out: File, forms: Boolean, annots: Boolean) {
        if (!forms && !annots) throw IllegalArgumentException(L.t("Nichts ausgewählt"))
        open(ctx, src).use { doc ->
            if (forms) doc.documentCatalog.acroForm?.let { f -> runCatching { f.refreshAppearances() }; f.flatten() }
            if (annots) AnnotImport.flatten(doc, all = true)
            doc.save(out)
        }
    }

    /** Neu schreiben: baut beschädigte Verweistabellen neu auf. */
    fun repair(ctx: Context, src: File, out: File) {
        open(ctx, src).use { doc -> doc.save(out) }
    }

    /** Seiten auf Blättern anordnen: 2 (quer) oder 4 je A4-Blatt. */
    fun nUp(ctx: Context, src: File, out: File, perSheet: Int) {
        open(ctx, src).use { sd ->
            PDDocument().use { od ->
                val lu = LayerUtility(od)
                val land = perSheet == 2
                val sheet = if (land) PDRectangle(842f, 595f) else PDRectangle(595f, 842f)
                val cols = 2; val rows = if (land) 1 else 2
                val cw = sheet.width / cols; val ch = sheet.height / rows
                var i = 0
                while (i < sd.numberOfPages) {
                    val page = PDPage(sheet); od.addPage(page)
                    PDPageContentStream(od, page).use { cs ->
                        for (k in 0 until perSheet) {
                            val idx = i + k
                            if (idx >= sd.numberOfPages) break
                            val p = place(lu, sd, idx)
                            val s = minOf((cw - 16f) / p.w, (ch - 16f) / p.h)
                            val col = k % cols; val row = rows - 1 - k / cols
                            val tx = col * cw + (cw - p.w * s) / 2
                            val ty = row * ch + (ch - p.h * s) / 2
                            cs.saveGraphicsState(); cs.transform(Matrix(s, 0f, 0f, s, tx, ty)); cs.transform(p.m); cs.drawForm(p.form); cs.restoreGraphicsState()
                        }
                    }
                    i += perSheet
                }
                od.save(out)
            }
        }
    }

    /** Jede Seite auf ein Zielformat bringen (Inhalt wird eingepasst und zentriert). */
    fun resize(ctx: Context, src: File, out: File, target: SizeF, landscapeFollow: Boolean) {
        open(ctx, src).use { sd ->
            PDDocument().use { od ->
                val lu = LayerUtility(od)
                for (idx in 0 until sd.numberOfPages) {
                    val p = place(lu, sd, idx)
                    val flip = landscapeFollow && p.w > p.h
                    val sw = if (flip) target.height else target.width; val sh = if (flip) target.width else target.height
                    val page = PDPage(PDRectangle(sw, sh)); od.addPage(page)
                    val s = minOf(sw / p.w, sh / p.h)
                    val tx = (sw - p.w * s) / 2
                    val ty = (sh - p.h * s) / 2
                    PDPageContentStream(od, page).use { cs ->
                        cs.saveGraphicsState(); cs.transform(Matrix(s, 0f, 0f, s, tx, ty)); cs.transform(p.m); cs.drawForm(p.form); cs.restoreGraphicsState()
                    }
                }
                od.save(out)
            }
        }
    }
}
