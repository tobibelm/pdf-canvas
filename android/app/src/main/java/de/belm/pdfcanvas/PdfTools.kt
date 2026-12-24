package de.belm.pdfcanvas

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDAction
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDVariableText
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** PDF-Werkzeuge ohne Oberfläche, für App und PC dieselben. */
object PdfTools {
    /** Seitenformate (Hochformat, pt). Quadrat hat kein Quer. */
    val BASES = linkedMapOf(
        "A3" to (841.89f to 1190.55f), "A4" to (595.28f to 841.89f), "A5" to (419.53f to 595.28f), "A6" to (297.64f to 419.53f),
        "B5" to (498.90f to 708.66f), "Letter" to (612f to 792f), "Legal" to (612f to 1008f), "Quadrat" to (595.28f to 595.28f),
    )

    fun sizeOf(name: String, landscape: Boolean): PDRectangle {
        val (w, h) = BASES[name] ?: BASES.getValue("A4")
        return if (landscape && w != h) PDRectangle(h, w) else PDRectangle(w, h)
    }

    /** Was schiefging, in Worten; [unlock]: beim Entsperren wurde schon nach dem Passwort gefragt. */
    fun problem(t: Throwable, unlock: Boolean = false): String {
        val m = t.message.orEmpty()
        return when {
            t is IllegalArgumentException && m.isNotBlank() -> m
            t is com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException || m.contains("password", true) || m.contains("Cannot decrypt", true) ->
                if (unlock) L.t("Falsches Passwort") else L.t("Die PDF ist mit einem Passwort geschützt – zuerst „Entsperren“ verwenden")
            else -> L.t("Fehlgeschlagen: {0}", m.ifBlank { t.javaClass.simpleName })
        }
    }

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
        parts.forEachIndexed { idx, keep ->
            val want = keep.toSet()
            val out = File.createTempFile("part", ".pdf", ctx.cacheDir)
            try {
                open(ctx, src).use { doc ->
                    PdfExporter.keepPages(doc, want)
                    doc.save(out)
                }
                made(idx, out)
            } finally { out.delete() }
        }
    }

    /** Mehrere PDFs hintereinander. */
    fun merge(ctx: Context, files: List<File>, out: File) {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { all ->
            val m = PDFMergerUtility()
            val parts = ArrayList<PDDocument>()
            try {
                for (f in files) m.appendDocument(all, open(ctx, f).also { parts.add(it); resolveNames(it) })
                all.save(out)
            } finally { parts.forEach { runCatching { it.close() } } }
        }
    }

    /** Sprungziele mit Namen in feste Seiten wandeln: LaTeX nennt sie in jedem Skript gleich („section.1“) – zusammengefügt spränge das eine Inhaltsverzeichnis ins andere Skript. */
    private fun resolveNames(doc: PDDocument) {
        val cat = doc.documentCatalog
        fun page(d: PDDestination?) = (d as? PDNamedDestination)?.let { cat.findNamedDestinationPage(it) }
        fun fix(a: PDAction?) { if (a is PDActionGoTo) page(a.destination)?.let { a.destination = it } }
        fun walk(n: PDOutlineNode) {
            for (i in n.children()) { runCatching { page(i.destination)?.let { i.destination = it }; fix(i.action) }; walk(i) }
        }
        cat.documentOutline?.let { walk(it) }
        for (p in doc.pages) for (a in p.annotations) if (a is PDAnnotationLink) runCatching { page(a.destination)?.let { a.destination = it }; fix(a.action) }
        cat.names?.cosObject?.removeItem(COSName.DESTS); cat.cosObject.removeItem(COSName.DESTS)
    }

    /** Stufen: längste Bildkante in Pixeln und JPEG-Güte. */
    enum class Level(val label: String, val hint: String, val maxPx: Int, val quality: Float) {
        LIGHT("Leicht", "Bilder bis 2400 px, kaum sichtbar", 2400, 0.85f),
        MEDIUM("Mittel", "Bilder bis 1600 px – gut für Bildschirm und Mail", 1600, 0.70f),
        STRONG("Stark", "Bilder bis 1000 px – kleinste Datei", 1000, 0.55f)
    }

    /**
     * Bilder verkleinern und neu als JPEG packen. Text, Vektoren und Notizen bleiben unverändert.
     * Bilder mit Transparenz/Maske bleiben, wie sie sind, ebenso solche, die als JPEG größer würden (Schwarz-Weiß-Scans).
     * Gibt die Anzahl neu gepackter Bilder zurück.
     */
    fun compress(ctx: Context, src: File, out: File, level: Level): Int {
        var changed = 0
        open(ctx, src).use { doc ->
            // schon gesehen → sein Ersatz (null = bleibt): dasselbe Bild auf jeder Folie muss auf jeder ersetzt werden, sonst liegt es doppelt in der Datei
            val done = HashMap<Any, PDImageXObject?>()
            fun walk(res: PDResources?, depth: Int) {
                if (res == null || depth > 3) return
                for (name in res.xObjectNames.toList()) {
                    val x = runCatching { res.getXObject(name) }.getOrNull() ?: continue
                    if (x.cosObject in done) { done[x.cosObject]?.let { res.put(name, it) }; continue }
                    done[x.cosObject] = null
                    if (x is PDFormXObject) { walk(x.resources, depth + 1); continue }
                    if (x !is PDImageXObject) continue
                    val repl = runCatching { shrink(doc, x, level) }.getOrNull()?.takeIf { it.cosObject.length < x.cosObject.length } ?: continue
                    done[x.cosObject] = repl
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
        // schon klein und schon JPEG: nichts zu gewinnen
        if (max(w, h) <= level.maxPx && x.suffix == "jpg") return null
        // beim Einlesen nur Bildpunkte auslassen, wenn sonst der Speicher nicht reicht: erst das Mitteln beim Verkleinern erhält feine Linien
        var sub = 1
        while ((w / sub).toLong() * (h / sub) > 16_000_000) sub *= 2
        return smallerJpeg(doc, x, sub, level.maxPx, level.quality)
    }

    /**
     * Zum Umwandeln öffnen. Skripte mit „Bearbeiten verboten“ (nur Besitzer-Passwort) dürfen wir als Kopie trotzdem beschreiben (wie
     * [PdfExporter]); das Ergebnis ist ein eigenes Dokument ([PdfExporter.forget]).
     */
    private fun open(ctx: Context, f: File, pw: String = ""): PDDocument {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        return PDDocument.load(f, pw, MemoryUsageSetting.setupTempFileOnly()).also {
            if (it.isEncrypted) it.isAllSecurityToBeRemoved = true
            PdfExporter.forget(it)
        }
    }

    /** Handschrift, Markierungen (Anmerkungen) und Formularinhalte in die Seiten zeichnen – beim Einsetzen als Form ([place]) kommt nur der Seiteninhalt mit. */
    private fun burn(doc: PDDocument) { burnForm(doc); AnnotImport.flatten(doc, all = true) }
    private fun burnForm(doc: PDDocument) = runCatching { doc.documentCatalog.acroForm?.let { f -> runCatching { f.refreshAppearances() }; f.flatten() } != null }.getOrDefault(false)

    /** Seite 1 allein mit allem, was [burn] einzeichnet, für die Vorschau: Androids PdfRenderer lässt es weg. false = nichts davon da, [out] bleibt leer. */
    fun firstPage(ctx: Context, src: File, out: File): Boolean = open(ctx, src).use { sd ->
        val form = burnForm(sd)
        PDDocument().use { od -> od.importPage(sd.getPage(0)); (AnnotImport.flatten(od, all = true) || form).also { if (it) od.save(out) } }
    }

    /** Seite mit einem Bild. [fitA4]: eingepasst in A4 (quer, wenn das Bild breiter ist; Rand 8 mm), sonst ist die Seite das Bild bei 150 dpi. */
    fun imagePage(doc: PDDocument, x: PDImageXObject, fitA4: Boolean) {
        val w = x.width.toFloat(); val h = x.height.toFloat()
        val box = if (fitA4) sizeOf("A4", w > h) else PDRectangle(w * 72f / 150f, h * 72f / 150f)
        val m = if (fitA4) 8f * MM else 0f
        val k = min((box.width - 2 * m) / w, (box.height - 2 * m) / h)
        val page = PDPage(box); doc.addPage(page)
        PDPageContentStream(doc, page).use { it.drawImage(x, (box.width - w * k) / 2, (box.height - h * k) / 2, w * k, h * k) }
    }

    /** Foto eines Blatts lesbar machen (Graustufen + Weißabgleich): Hintergrund wird weiß, Schrift dunkel. [px]: ARGB, wird ersetzt. */
    fun whiten(px: IntArray) {
        val hist = IntArray(256)
        for (i in px.indices) {
            val c = px[i]
            val l = ((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000
            px[i] = l; hist[l]++
        }
        // Weißpunkt = 90. Perzentil, Schwarzpunkt = 2. Perzentil
        fun pct(p: Float): Int { var acc = 0; val t = (px.size * p).toInt(); for (i in 0..255) { acc += hist[i]; if (acc >= t) return i }; return 255 }
        val lo = pct(0.02f); val hi = max(lo + 10, pct(0.90f))
        for (i in px.indices) {
            val v = (((px[i] - lo) * 255f) / (hi - lo)).toInt().coerceIn(0, 255)
            px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
    }

    /** Eine Zeile Text ([std] als Schrift, was sie nicht kann, aus denen der App; Emojis fallen weg) und ihre Breite. */
    private class Line(fonts: PdfExporter.DocFonts, std: PDType1Font, t: String, private val size: Float) {
        private val parts = fonts.pieces(std, t).filter { it.first != null }
        val width = parts.sumOf { (f, s) -> f!!.getStringWidth(s).toDouble() }.toFloat() / 1000f * size
        fun show(cs: PDPageContentStream) = parts.forEach { (f, s) -> cs.setFont(f, size); cs.showText(s) }
    }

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

    /** Passwort zum Öffnen setzen (AES). [print]/[copy]: ob Drucken bzw. Text kopieren erlaubt bleibt. */
    fun protect(ctx: Context, src: File, out: File, password: String, print: Boolean, copy: Boolean) {
        open(ctx, src).use { doc ->
            val ap = AccessPermission().apply { setCanPrint(print); setCanExtractContent(copy); setCanModify(false) }
            // die 128-Bit-Verschlüsselung kennt nur Latin-1: aus „€“ würde „?“, und kein anderes Programm nähme das Passwort an
            val bits = if (password.all { it.code < 256 }) 128 else 256
            val pol = StandardProtectionPolicy(password + "·owner", password, ap).apply { encryptionKeyLength = bits; isPreferAES = true }
            doc.protect(pol)
            doc.save(out)
        }
    }

    /** Passwortschutz und Sperren entfernen (das Öffnen-Passwort muss bekannt sein, falls es eins gibt). */
    fun unlock(ctx: Context, src: File, out: File, password: String) {
        open(ctx, src, password).use { doc -> doc.save(out) }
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
            val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = opacity; strokingAlphaConstant = opacity }
            val t = Line(PdfExporter.DocFonts(doc, ctx), PDType1Font.HELVETICA_BOLD, text, size); val tw = t.width
            for ((pi, page) in doc.pages.withIndex()) {
                if (only != null && pi !in only) continue
                val box = page.cropBox ?: page.mediaBox
                // auf gedrehten Seiten den Winkel mitdrehen, damit der Text so schräg steht wie eingestellt
                val a = Math.toRadians((angle + rotOf(page)).toDouble())
                val cx = box.lowerLeftX + box.width / 2; val cy = box.lowerLeftY + box.height / 2
                val x = (cx - Math.cos(a) * tw / 2 + Math.sin(a) * size * 0.35).toFloat()
                val y = (cy - Math.sin(a) * tw / 2 - Math.cos(a) * size * 0.35).toFloat()
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.setGraphicsStateParameters(gs)
                    cs.setNonStrokingColor(0.45f, 0.45f, 0.45f)
                    cs.beginText()
                    cs.setTextMatrix(Matrix.getRotateInstance(a, x, y))
                    t.show(cs); cs.endText()
                }
            }
            doc.save(out)
        }
    }

    /** Seitenzahlen. [align]: 0 links, 1 Mitte, 2 rechts; [top]: oben statt unten; [format] mit {n} und {N}. */
    fun pageNumbers(ctx: Context, src: File, out: File, format: String, align: Int, top: Boolean, start: Int, size: Float = 10f, only: Set<Int>? = null, skipFirst: Boolean = false) {
        open(ctx, src).use { doc ->
            val fonts = PdfExporter.DocFonts(doc, ctx)
            val total = doc.numberOfPages
            for ((i, page) in doc.pages.withIndex()) {
                if (only != null && i !in only) continue
                if (skipFirst && i == 0) continue
                val box = page.cropBox ?: page.mediaBox
                val rot = rotOf(page)
                val t = Line(fonts, PDType1Font.HELVETICA, format.replace("{n}", (start + i).toString()).replace("{N}", (start + total - 1).toString()), size); val tw = t.width
                val m = 28f
                // in Anzeige-Koordinaten rechnen (Breite/Höhe je nach Drehung getauscht) und dann in den User-Space abbilden
                val shownW = if (rot == 90 || rot == 270) box.height else box.width
                val shownH = if (rot == 90 || rot == 270) box.width else box.height
                val xd = when (align) { 0 -> m; 2 -> shownW - m - tw; else -> (shownW - tw) / 2 }
                val yd = if (top) m else shownH - m + size / 2
                val (x, y) = dispToUser(box, rot, xd, yd)
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.setNonStrokingColor(0.2f, 0.2f, 0.2f)
                    cs.beginText()
                    cs.setTextMatrix(Matrix.getRotateInstance(Math.toRadians(rot.toDouble()), x, y))
                    t.show(cs); cs.endText()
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

    /** Werte eintragen ([values]: Feldname → Wert, leer = Feld leeren; was fehlt, bleibt); [flat]: danach fest einbrennen. */
    fun fillForm(ctx: Context, src: File, out: File, values: Map<String, String>, flat: Boolean) {
        open(ctx, src).use { doc ->
            val form = doc.documentCatalog.acroForm ?: throw IllegalArgumentException(L.t("Keine Formularfelder"))
            form.needAppearances = false
            for ((name, v) in values) {
                val f = form.getField(name) ?: continue
                fun put() = when (f) {
                    is com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox -> if (v == "on") f.check() else f.unCheck()
                    is com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice -> {
                        // angezeigter Text → Exportwert
                        val i = f.optionsDisplayValues.indexOf(v)
                        if (v.isNotEmpty() || f.value.isNotEmpty()) f.setValue(if (i >= 0 && i < f.optionsExportValues.size) f.optionsExportValues[i] else v) else Unit
                    }
                    else -> if (v.isNotEmpty() || f.valueAsString.isNotEmpty()) f.setValue(v) else Unit
                }
                val before = f.valueAsString
                runCatching { put() }.recoverCatching { widerFont(ctx, doc, form, f); put() }.onFailure {
                    // nicht „fertig“ melden, wenn etwas Eingetragenes fehlt; Unverändertes (seltsames Feld) hält den Rest nicht auf
                    if (v != before) throw IllegalArgumentException(L.t("Feld „{0}“ ließ sich nicht ausfüllen – vielleicht ein Zeichen, das die Schrift nicht kennt", f.alternateFieldName?.takeIf { it.isNotBlank() } ?: name))
                }
            }
            if (flat) form.flatten()
            doc.save(out)
        }
    }

    /** Die Schrift des Formulars kennt ein Zeichen nicht („č“, „Ω“): das Feld bekommt die eingebettete der App, Größe und Farbe bleiben. */
    private fun widerFont(ctx: Context, doc: PDDocument, form: PDAcroForm, f: PDField) {
        val t = f as? PDVariableText ?: return
        val res = form.defaultResources ?: PDResources().also { form.defaultResources = it }
        val name = COSName.getPDFName("PdfcSans")
        if (res.getFont(name) == null) res.put(name, ctx.assets.open(Fonts.SANS_ASSET).use { PDType0Font.load(doc, it, false) })
        val da = t.defaultAppearance.orEmpty()
        val re = Regex("/\\S+(\\s+[\\d.]+\\s+Tf)")
        t.defaultAppearance = if (re.containsMatchIn(da)) re.replace(da, "/PdfcSans$1") else "/PdfcSans 0 Tf 0 g"
        // eigene Angabe am einzelnen Kästchen ginge sonst vor
        for (w in t.widgets) if (w.cosObject !== t.cosObject) w.cosObject.removeItem(COSName.DA)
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

    /** A4-Blatt für mehrere Seiten: Lage und Aufteilung. */
    class Sheet(val w: Float, val h: Float, val cols: Int, val rows: Int)

    /** Quer liegende Folien ([wide]) stehen zu zweit übereinander und zu viert auf einem Querblatt – sonst bliebe das halbe Blatt leer. */
    fun sheet(perSheet: Int, wide: Boolean): Sheet {
        val cols = if (perSheet == 2 && wide) 1 else 2
        return if (wide == (perSheet == 4)) Sheet(842f, 595f, cols, perSheet / cols) else Sheet(595f, 842f, cols, perSheet / cols)
    }

    /** Seiten auf Blättern anordnen: 2 oder 4 je A4-Blatt; das Blatt richtet sich nach der Mehrzahl der Seiten. */
    fun nUp(ctx: Context, src: File, out: File, perSheet: Int) {
        open(ctx, src).use { sd ->
            burn(sd)
            PDDocument().use { od ->
                val lu = LayerUtility(od)
                val wide = sd.pages.count { p -> (p.cropBox.width > p.cropBox.height) == (p.rotation % 180 == 0) } * 2 > sd.numberOfPages
                val sh = sheet(perSheet, wide); val cols = sh.cols; val rows = sh.rows
                val cw = sh.w / cols; val ch = sh.h / rows
                var i = 0
                while (i < sd.numberOfPages) {
                    val page = PDPage(PDRectangle(sh.w, sh.h)); od.addPage(page)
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
    fun resize(ctx: Context, src: File, out: File, target: PDRectangle, landscapeFollow: Boolean) {
        open(ctx, src).use { sd ->
            burn(sd)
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
