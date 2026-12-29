package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Color
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import org.json.JSONObject
import java.util.Locale
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary
import com.tom_roush.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDNameTreeNode
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import org.json.JSONArray
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import java.io.File
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Export = der Trick aus poc/seitenrand.py, nur in Kotlin:
 *  1. Crop-/MediaBox der Seite wächst um den Rand nach rechts (wie angezeigt — Rotation beachtet)
 *  2. Ein neuer Content-Stream wird **angehängt** (Original bleibt unangetastet, in q/Q gekapselt)
 *  3. Rand weiß füllen (optional Karo), Marker (multiply), Tinte, Text — alles Vektor
 *  4. Notizen (JSON) und sauberes Original als Anhang – so kann jedes Gerät weiterbearbeiten (siehe embed)
 *
 * Text: Liberation Sans eingebettet (Teilmenge) — Griechisch und Formelzeichen bleiben echter,
 * durchsuchbarer Text. Code in Courier.
 */
object PdfExporter {

    class Result(val pages: Int, val widened: Int, val items: Int, /** Seiten der geschriebenen PDF. */ val pageCount: Int = -1)

    /** Info-Feld mit der SHA-256 des sauberen Originals. */
    const val SOURCE_KEY = "PdfCanvasSource"
    /**
     * Info-Feld: Länge des sauberen Originals am Dateianfang. Gespeichert wird inkrementell – die Datei beginnt mit den
     * unveränderten Bytes des Originals, dahinter steht genau ein angehängter Teil mit den Notizen. So steckt das Original
     * ohne zweite Kopie in der Datei (halb so groß), und auch ein Abbruch beim Schreiben lässt den vorderen Teil gültig.
     */
    const val BASE_KEY = "PdfCanvasBaseLength"

    /**
     * Schneller Vorab-Test: ohne den Schlüssel im Dateitext ist es keine von uns gespeicherte PDF.
     * Spart bei normalen Skripten das komplette Laden mit PDFBox beim Öffnen.
     */
    /** Ohne „/Annots“ im Dateitext (und ohne gepackte Objekte, in denen es stecken könnte) hat die PDF keine Anmerkungen. */
    fun mayHaveAnnots(f: File): Boolean = runCatching { contains(f, "/Annots".toByteArray()) || contains(f, "/ObjStm".toByteArray()) }.getOrDefault(true)

    fun maybeOurs(f: File): Boolean = runCatching { contains(f, SOURCE_KEY.toByteArray()) }.getOrDefault(false)
    /** Kommt [needle] irgendwo in der Datei vor? (blockweise, mit Überlappung an den Blockgrenzen) */
    private fun contains(f: File, needle: ByteArray): Boolean {
        val buf = ByteArray((1 shl 20) + needle.size)
        var keep = 0
        f.inputStream().use { input ->
            while (true) {
                val r = input.read(buf, keep, buf.size - keep)
                if (r < 0) return false
                val len = keep + r
                outer@ for (i in 0..len - needle.size) {
                    if (buf[i] != needle[0]) continue
                    for (j in 1 until needle.size) if (buf[i + j] != needle[j]) continue@outer
                    return true
                }
                keep = minOf(needle.size - 1, len)
                System.arraycopy(buf, len - keep, buf, 0, keep)
            }
        }
    }

    /** [gridInMargin]: Muster im Rand mit ins PDF; [defaultPaper]: Papier für Ränder ohne eigenes; [imgDir]: eingefügte Bilder. */
    /** [embed]: sauberes Original + Notizen (+ eingefügte Bilder) als Anhang in die PDF – damit jedes Gerät weiterbearbeiten kann. */
    class Options(val gridInMargin: Boolean, val defaultPaper: Paper = Paper.DEFAULT, val imgDir: File? = null, val embed: Boolean = true,
                  /** Fremde Anmerkungen fest einzeichnen (Drucken, Seite als Bild) – sonst bleiben sie Anmerkungen. */ val flatten: Boolean = false,
                  /** Ordner der eigenen Seitenvorlagen (files/templates). */ val templateDir: File? = null,
                  /** Striche und Texte als echte Anmerkungen (in Xodo & Co. bearbeitbar) statt fest im Seiteninhalt. */ val annots: Boolean = false,
                  /** „saved“-Stempel der mitgegebenen Notizen: ein anderes Gerät erkennt so, ob sie neuer sind. */ val saved: Long? = null,
                  /** Getippte Texte als Textfeld-Anmerkung (in Xodo/Firefox verschiebbar) statt als normaler, durchsuchbarer Seitentext. */ val textAnnots: Boolean = false,
                  /** Die Notizen schon als Text (spart bei vollen Skripten viele MB, sie nicht noch einmal zu bauen). */ var notesJson: String? = null,
                  /** Nur diese Seiten (Positionen nach der Seitenfolge) schreiben; alle anderen fehlen in der Datei. Für „Seite als Bild/PDF“. */ val onlyPages: Set<Int>? = null,
                  /** Zählt Bilder, die sich nicht einbetten ließen (fehlende/unlesbare Datei, zu wenig Speicher): die PDF gilt dann nicht als vollständig gespeichert. */
                  val failedImages: java.util.concurrent.atomic.AtomicInteger = java.util.concurrent.atomic.AtomicInteger(),
                  /** Unendliche Leinwand: Papier über Seite und Rand in einem Stück. */ val canvas: Boolean = false)

    /** Kennung aus einer fremden Datei: nur genau eine SHA-256 (sie wird zum Dateinamen). */
    private val SHA_RE = Regex("[0-9a-f]{64}")

    const val ATT_ORIGINAL = "PDF Canvas - Original.pdf"
    const val ATT_NOTES = "PDF Canvas - Notizen.json"
    private const val ATT_IMG = "PDF Canvas - Bild "
    /** Welche Anmerkung zu welcher Notiz gehört ([AnnotSync]). */
    private const val ATT_ANNOTS = "PDF Canvas - Anmerkungen.json"
    private val INK_LIST = COSName.getPDFName("InkList")

    /** Was eine von PDF Canvas gespeicherte PDF mitbringt. [source]: SHA des Originals, aus dem sie entstand (null bei fremden PDFs). */
    /** [changes]: was ein anderes Programm seit dem Speichern an den Anmerkungen geändert hat. */
    /** [unsafe]: Notizen und Zuordnung liegen bei, passen aber nicht mehr sicher zur Datei (anderes Programm hat Seiten gedreht,
     *  umsortiert, Anmerkungen eingebrannt …) – nichts übernehmen und die Datei nicht ungefragt überschreiben. */
    class Embedded(val original: File?, val notes: String?, val source: String? = null, val changes: AnnotSync.Changes? = null,
                   val unsafe: Boolean = false)

    /**
     * Herkunft und Anhänge in einem Durchgang lesen (die Datei nur einmal mit PDFBox laden – bei großen Skripten Sekunden):
     * Original nach [tmpDir] – nur wenn [wantOriginal] es für diese Herkunft braucht –, Bilder (falls fehlend) nach [imgDir].
     */
    fun readEmbedded(ctx: Context, f: File, tmpDir: File, imgDir: File?, wantOriginal: (String?) -> Boolean = { true }): Embedded = runCatching {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        PDDocument.load(f, MemoryUsageSetting.setupMixed(32L shl 20)).use { doc ->
            val source = doc.documentInformation.getCustomMetadataValue(SOURCE_KEY)?.takeIf { SHA_RE.matches(it) }
            val tree = doc.documentCatalog.names?.embeddedFiles ?: return@use Embedded(null, null, source)
            val all = attachments(tree)
            var orig: File? = null; var notes: String? = null; var manifest: String? = null
            for ((name, fs) in all) {
                val ef = fs.embeddedFileUnicode ?: fs.embeddedFile ?: continue
                when {
                    name == ATT_ORIGINAL && !wantOriginal(source) -> Unit
                    // als Strom auf die Platte – ein großes Skript passt sonst nicht in den Speicher
                    name == ATT_ORIGINAL -> orig = File(tmpDir, "embedded-original.pdf").also { o ->
                        ef.createInputStream().use { i -> o.outputStream().use { i.copyTo(it, 1 shl 16) } }
                    }
                    name == ATT_NOTES -> notes = String(ef.toByteArray())
                    name == ATT_ANNOTS -> manifest = String(ef.toByteArray())
                    name.startsWith(ATT_IMG) && imgDir != null -> {
                        // Name kommt aus einer fremden Datei: nur der Dateiname, kein Pfad
                        val n = name.removePrefix(ATT_IMG).substringAfterLast('/').substringAfterLast('\\')
                        val out = File(imgDir, n)
                        if (n.isNotBlank() && !n.startsWith(".") && !out.exists()) {
                            val tmp = File(imgDir, "$n.part")
                            tmp.writeBytes(ef.toByteArray())
                            if (!tmp.renameTo(out)) tmp.delete()
                        }
                    }
                }
            }
            // neuere Fassung: keine Kopie, das Original sind die ersten Bytes der Datei (geprüft über die SHA-256)
            if (orig == null && source != null && wantOriginal(source) && !all.containsKey(ATT_ORIGINAL))
                orig = baseOf(f, doc.documentInformation.getCustomMetadataValue(BASE_KEY)?.toLongOrNull(), source, File(tmpDir, "embedded-original.pdf"))
            val n = notes; val man = manifest
            val changes = if (n == null || man == null) null else runCatching {
                Fonts.init(ctx.applicationContext)
                AnnotSync.diff(doc, n, man)
            }.getOrNull()
            Embedded(orig, notes, source, changes, unsafe = n != null && man != null && changes == null)
        }
    }.getOrElse { Embedded(null, null) }

    /**
     * Eigene Lesezeichen als echte PDF-Lesezeichen (Xodo, Firefox zeigen sie). Hat das Skript schon ein Inhaltsverzeichnis,
     * kommen sie als Ordner „Lesezeichen“ dahinter – das Verzeichnis selbst bleibt, wie es ist.
     */
    private fun bookmarks(doc: PDDocument, state: DocState, only: Set<Int>? = null) {
        if (state.bookmarks.isEmpty()) return
        // bei einem Teil-Export fehlen die anderen Seiten schon: Position auf die neue Nummer umrechnen
        val marks = state.layout.withIndex().mapNotNull { (pos, ref) -> state.bookmarks[ref.id]?.let { pos to it } }
            .filter { it.first < state.layout.size && (only == null || it.first in only) }
            .map { (pos, name) -> (if (only == null) pos else only.count { it < pos }) to name }
            .filter { it.first < doc.numberOfPages }
        if (marks.isEmpty()) return
        val outline = doc.documentCatalog.documentOutline
            ?: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline().also { doc.documentCatalog.documentOutline = it }
        val parent: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode =
            if (outline.hasChildren()) com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem().also {
                it.title = "Lesezeichen"; outline.addLast(it)
            } else outline
        for ((pos, name) in marks) {
            val item = com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem()
            item.title = name
            item.destination = com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination().apply {
                page = doc.getPage(pos); top = page.mediaBox.upperRightY.toInt()
            }
            parent.addLast(item)
        }
        (parent as? com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem)?.openNode()
    }

    /** Die ersten [len] Bytes von [f] nach [out], wenn sie genau das Original mit [sha] sind – sonst null. */
    private fun baseOf(f: File, len: Long?, sha: String, out: File): File? {
        if (len == null || len <= 0 || len >= f.length()) return null
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val ok = runCatching {
            f.inputStream().use { input -> out.outputStream().use { o ->
                val buf = ByteArray(1 shl 16); var left = len
                while (left > 0) {
                    val r = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (r < 0) return@runCatching false
                    md.update(buf, 0, r); o.write(buf, 0, r); left -= r
                }
            } }
            md.digest().joinToString("") { "%02x".format(it) } == sha
        }.getOrDefault(false)
        if (!ok) out.delete()
        return out.takeIf { ok }
    }

    /**
     * Was beim inkrementellen Speichern geschrieben werden muss: Katalog, Info, Seitenbaum, alle Seiten mit ihren
     * Ressourcen, Namensbaum. Neue Objekte (Anmerkungen, Bilder, Schriften, Anhänge) kommen über ihre Verweise mit.
     * Lieber etwas mehr als nötig – ein vergessenes geändertes Objekt wäre in der Datei falsch.
     */
    private fun changedObjects(doc: PDDocument): Set<COSDictionary> {
        val out = HashSet<COSDictionary>()
        fun add(b: com.tom_roush.pdfbox.cos.COSBase?) { (b as? COSDictionary)?.let { it.isNeedToBeUpdated = true; out.add(it) } }
        fun deref(b: com.tom_roush.pdfbox.cos.COSBase?) = if (b is com.tom_roush.pdfbox.cos.COSObject) b.getObject() else b
        val cat = doc.documentCatalog.cosObject
        add(cat); add(doc.documentInformation.cosObject)
        add(deref(cat.getItem(COSName.NAMES)))
        // Lesezeichen: Wurzel und alle Einträge (beim Anhängen ändern sich Verweise am bisher letzten)
        add(deref(cat.getItem(COSName.OUTLINES))); titles(doc).keys.forEach(::add)
        // Seitenbaum
        val seen = HashSet<COSDictionary>()
        fun tree(node: COSDictionary, depth: Int) {
            add(node)
            if (depth > 64 || !seen.add(node)) return
            node.getItem(COSName.KIDS).let { k -> if (k is com.tom_roush.pdfbox.cos.COSObject && k.getObject() is COSArray) node.setItem(COSName.KIDS, k.getObject()) }
            (deref(node.getItem(COSName.KIDS)) as? COSArray)?.let { kids -> for (k in kids) (deref(k) as? COSDictionary)?.let { tree(it, depth + 1) } }
        }
        (deref(cat.getItem(COSName.PAGES)) as? COSDictionary)?.let { tree(it, 0) }
        for (page in doc.pages) {
            val p = page.cosObject
            add(p)
            // Felder, die geändert sein können, direkt in die (neu geschriebene) Seite legen – dann zählt ihr neuer Inhalt
            for (key in listOf(COSName.ANNOTS, COSName.CONTENTS)) {
                val v = p.getItem(key)
                if (v is com.tom_roush.pdfbox.cos.COSObject && v.getObject() is COSArray) p.setItem(key, v.getObject())
            }
            val res = deref(p.getItem(COSName.RESOURCES)) as? COSDictionary
            add(res)
            res?.let { r -> for (k in r.keySet()) add(deref(r.getItem(k))) }
        }
        return out
    }

    /**
     * Sprungziele, die eine Seitennummer nennen (schreibt z. B. wkhtmltopdf), auf die Seite selbst zeigen lassen: Sobald Seiten verschoben,
     * eingefügt oder entfernt werden oder ein Dokument davor kommt, träfe die Nummer eine andere. Liefert die geänderten Objekte ([changedObjects]).
     */
    internal fun pinTargets(doc: PDDocument): Set<COSDictionary> {
        val out = HashSet<COSDictionary>(); val pages = doc.pages.map { it.cosObject }; val cat = doc.documentCatalog.cosObject
        /** [x]: [Seite, /Art, …], dasselbe unter /D oder eine Aktion (GoToR springt in eine fremde Datei: bleibt). */
        fun pin(x: COSBase?): Boolean {
            val d = x as? COSDictionary; if (d != null && d.containsKey(COSName.S) && d.getNameAsString(COSName.S) != "GoTo") return false
            val a = (if (d != null) d.getDictionaryObject(COSName.D) else x) as? COSArray ?: return false
            val page = (if (a.size() > 1) a.getObject(0) as? COSNumber else null)?.let { pages.getOrNull(it.intValue()) } ?: return false
            a.set(0, page); d?.let { it.setItem(COSName.D, a); out.add(it) }; return true
        }
        fun entry(d: COSDictionary, k: COSName) { val v = d.getDictionaryObject(k); if (pin(v)) { d.setItem(k, v); out.add(d) } }
        val seen = HashSet<COSDictionary>()
        fun names(n: COSDictionary, depth: Int) {
            if (!seen.add(n)) return
            (n.getDictionaryObject(COSName.NAMES) as? COSArray)?.let { a -> for (i in 1 until a.size() step 2) { val v = a.getObject(i); if (pin(v)) { a.set(i, v); n.setItem(COSName.NAMES, a); out.add(n) } } }
            if (depth < 32) (n.getDictionaryObject(COSName.KIDS) as? COSArray)?.let { a -> for (i in 0 until a.size()) (a.getObject(i) as? COSDictionary)?.let { names(it, depth + 1) } }
        }
        for (t in titles(doc).keys) { entry(t, COSName.DEST); entry(t, COSName.A) }
        for (p in pages) (p.getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { a -> for (i in 0 until a.size()) (a.getObject(i) as? COSDictionary)?.let { entry(it, COSName.DEST); entry(it, COSName.A) } }
        (cat.getDictionaryObject(COSName.DESTS) as? COSDictionary)?.let { d -> d.keySet().toList().forEach { entry(d, it) } }
        ((cat.getDictionaryObject(COSName.NAMES) as? COSDictionary)?.getDictionaryObject(COSName.DESTS) as? COSDictionary)?.let { names(it, 0) }
        entry(cat, COSName.OPEN_ACTION)
        return out
    }

    /** Alle Einträge des Inhaltsverzeichnisses der Reihe nach mit ihrer Tiefe, auch aus beschädigten (im Kreis verketteten). */
    internal fun titles(doc: PDDocument): Map<COSDictionary, Int> {
        val out = LinkedHashMap<COSDictionary, Int>()
        fun walk(first: COSDictionary?, depth: Int) {
            var n = first
            while (n != null && n !in out) { out[n] = depth; if (depth < 64) walk(n.getDictionaryObject(COSName.FIRST) as? COSDictionary, depth + 1); n = n.getDictionaryObject(COSName.NEXT) as? COSDictionary }
        }
        walk((doc.documentCatalog.cosObject.getDictionaryObject(COSName.OUTLINES) as? COSDictionary)?.getDictionaryObject(COSName.FIRST) as? COSDictionary, 0)
        return out
    }

    /** Nur die Seiten [want] behalten. */
    internal fun keepPages(doc: PDDocument, want: Set<Int>) {
        pinTargets(doc)
        val all = (0 until doc.numberOfPages).map { doc.getPage(it) }
        for (i in all.indices.reversed()) if (i !in want) doc.removePage(i)
        // Seitennamen („iv“, „12“) sind durchgezählt: sie gehörten jetzt zu anderen Seiten
        if (want.size < all.size) doc.documentCatalog.cosObject.removeItem(COSName.PAGE_LABELS)
        emptyRemoved(doc, all)
    }

    /**
     * Entfernte Seiten leeren: Inhaltsverzeichnis und Links zeigen noch auf sie und hielten ihren Inhalt sonst in der Datei (groß – und auslesbar).
     * Ihre Überschriften, was in ihren Formularfeldern steht und die Beschreibungen ihrer Bilder gehen mit.
     */
    private fun emptyRemoved(doc: PDDocument, before: List<PDPage>) {
        val kept = doc.pages.mapTo(HashSet()) { it.cosObject }
        val gone = before.map { it.cosObject }.filterTo(HashSet()) { it !in kept }
        if (gone.isEmpty()) return
        val cat = doc.documentCatalog.cosObject
        (cat.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary)?.let { form ->
            fun boxes(pages: Set<COSDictionary>) = pages.flatMapTo(HashSet()) { p -> (p.getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { a -> (0 until a.size()).mapNotNull { a.getObject(it) } }.orEmpty() }
            val lost = boxes(gone); lost.removeAll(boxes(kept))
            /** Felder ohne übrig gebliebenes Kästchen herausnehmen. */
            val seen = HashSet<COSDictionary>()
            fun prune(a: COSArray, depth: Int) {
                for (i in a.size() - 1 downTo 0) {
                    val f = a.getObject(i) as? COSDictionary ?: continue
                    val kids = f.getDictionaryObject(COSName.KIDS) as? COSArray
                    if (kids != null && depth < 32 && seen.add(f)) prune(kids, depth + 1)
                    if (if (kids != null) kids.size() == 0 else f in lost) { a.remove(i); lost.add(f) }
                }
            }
            (form.getDictionaryObject(COSName.FIELDS) as? COSArray)?.let { prune(it, 0) }
            // Rechenreihenfolge und XFA (dieselben Werte noch einmal als XML)
            (form.getDictionaryObject(COSName.getPDFName("CO")) as? COSArray)?.let { prune(it, 0) }
            form.removeItem(COSName.getPDFName("XFA"))
        }
        (cat.getDictionaryObject(COSName.OUTLINES) as? COSDictionary)?.let { dropTitles(doc, it, gone, HashSet(), 0) }
        (cat.getDictionaryObject(COSName.STRUCT_TREE_ROOT) as? COSDictionary)?.let { if (dropTags(it, null, gone, HashSet(), 0)) cat.removeItem(COSName.STRUCT_TREE_ROOT) }
        gone.forEach { it.clear() }
    }

    /**
     * Angaben für Vorleseprogramme zu entfernten Seiten [gone] leeren (Word beschreibt dort jedes Bild und jede Formel).
     * [page]: Seite des Elements darüber. Wahr: von [node] ist nichts übrig.
     */
    private fun dropTags(node: COSDictionary, page: COSDictionary?, gone: Set<COSDictionary>, seen: HashSet<COSDictionary>, depth: Int): Boolean {
        if (depth > 200 || !seen.add(node)) return false
        val own = node.getDictionaryObject(COSName.PG) as? COSDictionary ?: page
        val k = node.getDictionaryObject(COSName.K)
        val kids = k as? COSArray ?: COSArray().also { a -> k?.let { a.add(it) } }
        val had = kids.size()
        for (i in had - 1 downTo 0) {
            val kid = kids.getObject(i)
            if (if (kid is COSDictionary) dropTags(kid, own, gone, seen, depth + 1) else own in gone) kids.remove(i)
        }
        // leeren statt nur aushängen: andere Listen der Datei zeigen auch darauf
        return (if (had > 0) kids.size() == 0 else own in gone).also { if (it) node.clear() }
    }

    /** Einträge des Inhaltsverzeichnisses unter [node], die nur auf entfernte Seiten [gone] führen, herausnehmen. Liefert, wie viele jetzt zu sehen sind. */
    private fun dropTitles(doc: PDDocument, node: COSDictionary, gone: Set<COSDictionary>, seen: HashSet<COSDictionary>, depth: Int): Int {
        val left = ArrayList<COSDictionary>(); var shown = 0
        var n = node.getDictionaryObject(COSName.FIRST) as? COSDictionary
        while (n != null && depth < 64 && seen.add(n)) {
            val had = n.containsKey(COSName.FIRST); val under = if (had) dropTitles(doc, n, gone, seen, depth + 1) else 0
            val to = runCatching { com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem(n).findDestinationPage(doc)?.cosObject }.getOrNull()
            // bleibt: mit übrigen Unterpunkten, auf eine übrige Seite, oder ohne Seite als Ziel (z. B. Webadresse)
            if (n.containsKey(COSName.FIRST) || to !in gone && !(had && to == null)) {
                if (to in gone) { n.removeItem(COSName.DEST); n.removeItem(COSName.A) }
                left.add(n); shown += 1 + if (n.getInt(COSName.COUNT, 0) > 0) under else 0
            }
            n = n.getDictionaryObject(COSName.NEXT) as? COSDictionary
        }
        fun link(d: COSDictionary, k: COSName, v: COSDictionary?) = if (v != null) d.setItem(k, v) else d.removeItem(k)
        left.forEachIndexed { i, d -> link(d, COSName.PREV, left.getOrNull(i - 1)); link(d, COSName.NEXT, left.getOrNull(i + 1)) }
        link(node, COSName.FIRST, left.firstOrNull()); link(node, COSName.LAST, left.lastOrNull())
        if (shown == 0) node.removeItem(COSName.COUNT) else node.setInt(COSName.COUNT, if (depth == 0 || node.getInt(COSName.COUNT, 0) > 0) shown else -shown)
        return shown
    }

    /**
     * Herkunft und mitgereiste Notizen entfernen: Was ein PDF-Werkzeug daraus macht, ist ein eigenes Dokument – mit den Angaben
     * öffnete sich beim nächsten Mal wieder das alte statt des Ergebnisses. Striche und Texte in den Seiten bleiben.
     */
    fun forget(doc: PDDocument) {
        for (k in listOf(SOURCE_KEY, BASE_KEY)) doc.documentInformation.cosObject.removeItem(COSName.getPDFName(k))
        val names = doc.documentCatalog.names ?: return
        val all = names.embeddedFiles?.let { attachments(it) } ?: return
        val keep = all.filterKeys { !it.startsWith("PDF Canvas - ") }
        if (keep.size < all.size) names.embeddedFiles = if (keep.isEmpty()) null else PDEmbeddedFilesNameTreeNode().also { it.names = keep }
    }

    /** Alle Anhänge eines Namensbaums, auch aus Unterknoten (kids) beliebiger Tiefe. */
    private fun attachments(node: PDNameTreeNode<PDComplexFileSpecification>, depth: Int = 0, seen: HashSet<COSDictionary> = HashSet()): HashMap<String, PDComplexFileSpecification> {
        val out = HashMap<String, PDComplexFileSpecification>()
        if (!seen.add(node.cosObject)) return out
        runCatching { node.names?.let { out.putAll(it) } }
        if (depth < 16) runCatching { node.kids?.forEach { k -> out.putAll(attachments(k, depth + 1, seen)) } }
        return out
    }

    private fun embed(doc: PDDocument, src: File, state: DocState, imgDir: File?, now: Calendar, manifest: String, saved: Long?, notesJson: String?,
                      withOriginal: Boolean) {
        val files = HashMap<String, PDComplexFileSpecification>()
        // vorhandene fremde Anhänge des Skripts behalten
        doc.documentCatalog.names?.embeddedFiles?.let { attachments(it) }?.forEach { (k, v) -> if (!k.startsWith("PDF Canvas - ")) files[k] = v }
        fun add(name: String, bytes: ByteArray, mime: String) {
            // JSON gepackt (volle Mitschriften: viele MB Text); Bilder sind schon komprimiert
            val ef = if (mime == "application/json") PDEmbeddedFile(doc, java.io.ByteArrayInputStream(bytes), COSName.FLATE_DECODE)
                else PDEmbeddedFile(doc, java.io.ByteArrayInputStream(bytes))
            ef.subtype = mime; ef.size = bytes.size; ef.creationDate = now
            val fs = PDComplexFileSpecification()
            fs.file = name; fs.fileUnicode = name
            fs.embeddedFile = ef; fs.embeddedFileUnicode = ef
            fs.fileDescription = "Von PDF Canvas zum Weiterbearbeiten"
            files[name] = fs
        }
        // das Original als Strom – ein großes Skript zusätzlich im Speicher zu halten, kann ihn sprengen
        if (withOriginal) src.inputStream().use { input ->
            val ef = PDEmbeddedFile(doc, input)
            ef.subtype = "application/pdf"; ef.size = src.length().toInt(); ef.creationDate = now
            val fs = PDComplexFileSpecification()
            fs.file = ATT_ORIGINAL; fs.fileUnicode = ATT_ORIGINAL
            fs.embeddedFile = ef; fs.embeddedFileUnicode = ef
            fs.fileDescription = "Von PDF Canvas zum Weiterbearbeiten"
            files[ATT_ORIGINAL] = fs
        }
        add(ATT_NOTES, (notesJson ?: state.toJsonText(saved)).toByteArray(), "application/json")
        add(ATT_ANNOTS, manifest.toByteArray(), "application/json")
        // eingefügte Bilder direkt aus den Notizen (nicht die ganze, bei vollen Skripten viele MB große JSON neu einlesen)
        if (imgDir != null) runCatching {
            state.allPages().flatMap { it.images }.map { it.file.substringAfterLast('/') }.distinct().forEach { n ->
                File(imgDir, n).takeIf { it.exists() }?.let { add(ATT_IMG + n, it.readBytes(), if (n.endsWith(".png")) "image/png" else "image/jpeg") }
            }
        }
        val tree = PDEmbeddedFilesNameTreeNode()
        tree.names = files
        val names = doc.documentCatalog.names ?: PDDocumentNameDictionary(doc.documentCatalog)
        names.embeddedFiles = tree
        doc.documentCatalog.names = names
    }

    /** Schreibt das annotierte PDF nach [tmp]. */
    fun export(ctx: Context, src: File, state: DocState, tmp: File, opt: Options): Result {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        // erst inkrementell versuchen; die fertige Datei wird geprüft, wenn das Arbeitsdokument wieder zu ist (Speicher).
        // Klappt etwas nicht, wie bisher komplett schreiben (mit eingebetteter Kopie des Originals)
        if (opt.embed && !opt.flatten) {
            val r = runCatching { build(ctx, src, state, tmp, opt, incremental = true) }
                .onFailure { android.util.Log.w("PdfCanvas", "inkrementelles Speichern ging nicht, speichere komplett", it) }.getOrNull()
            if (r != null && runCatching {
                    PDDocument.load(tmp, MemoryUsageSetting.setupTempFileOnly()).use { d ->
                        d.numberOfPages > 0 && (r.pageCount < 0 || d.numberOfPages == r.pageCount) &&
                            d.documentCatalog.names?.embeddedFiles?.let { attachments(it).containsKey(ATT_NOTES) } == true &&
                            ownFontsEmbedded(d)
                    }
                }.onFailure { android.util.Log.w("PdfCanvas", "inkrementelle Fassung nicht lesbar, speichere komplett", it) }.getOrDefault(false)) return r
        }
        return build(ctx, src, state, tmp, opt, incremental = false)!!
    }

    /** Die eigene Schrift (getippter Text) steckt vollständig in der Datei – fehlt sie, wäre der Text kaputt. */
    private fun ownFontsEmbedded(d: PDDocument): Boolean {
        for (page in d.pages) {
            val res = page.resources ?: continue
            for (name in res.fontNames) {
                val f = runCatching { res.getFont(name) }.getOrNull() ?: continue
                if (f.name?.contains("LiberationSans") == true && !f.isEmbedded) return false
            }
        }
        return true
    }

    /** Manche PDF nennt dieselbe Seite mehrmals. Jede Nennung wird eine eigene Seite – sonst stünden die Notizen der einen auf allen. */
    private fun untwin(node: COSDictionary, seen: HashSet<COSDictionary> = HashSet()) {
        val kids = node.getDictionaryObject(COSName.KIDS) as? COSArray ?: return
        for (i in 0 until kids.size()) {
            val k = kids.getObject(i) as? COSDictionary ?: continue
            if (seen.add(k)) untwin(k, seen) else if (!k.containsKey(COSName.KIDS)) kids.set(i, COSDictionary(k).also { it.setItem(COSName.PARENT, node) })
        }
    }

    /** Eine Fassung schreiben; inkrementell null, wenn es dafür nicht geht (verschlüsseltes Skript). */
    private fun build(ctx: Context, src: File, state: DocState, tmp: File, opt: Options, incremental: Boolean): Result? {
        var widened = 0
        var items = 0
        var pageCount = -1
        // große Skripte nicht ganz im Speicher halten (Export läuft alle 10 min, während geschrieben wird)
        // eigene Vorlagen (als Vektor-Form eingebettet), bis zum Speichern offen halten – und auch bei Fehlern wieder schließen
        val templates = HashMap<String, PDDocument>()
        try { PDDocument.load(src, MemoryUsageSetting.setupMixed(48L shl 20)).use { doc ->
            // inkrementell (Original vorne unverändert) geht nicht bei verschlüsselten Skripten (die Sperre wird entfernt,
            // also ändert sich alles)
            if (incremental && doc.isEncrypted) return null
            // Skripte mit "Bearbeiten verboten"-Flag (nur Owner-Passwort) dürfen wir als Kopie trotzdem beschreiben
            if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
            untwin(doc.pages.cosObject)
            // umgewandelte fremde Anmerkungen stehen als Notizen im Dokument – in der PDF wären sie sonst doppelt
            if (state.annots) AnnotImport.strip(doc, AnnotImport.keepKeys(ctx, state.sha))
            if (opt.flatten) AnnotImport.flatten(doc, all = true)
            // geerbte Angaben (Größe, Drehung, Ressourcen vom Elternknoten) fest an jede Seite: beim Umbau der Seitenfolge
            // gingen sie sonst verloren, und Ergänzungen (Schrift, Bilder) landeten in einem geteilten Elternobjekt
            for (page in doc.pages) {
                val c = page.cosObject
                if (c.getItem(COSName.MEDIA_BOX) == null) page.mediaBox = page.mediaBox
                if (c.getItem(COSName.CROP_BOX) == null) page.cropBox = page.cropBox
                if (c.getItem(COSName.ROTATE) == null && page.rotation != 0) page.rotation = page.rotation
                if (c.getItem(COSName.RESOURCES) == null) page.resources?.let { c.setItem(COSName.RESOURCES, it.cosObject) }
                // eigene Listen: teilen sich zwei Seiten eine, stünde Geschriebenes sonst auf beiden. (Was unter den Anmerkungen keine ist, ließe das Speichern scheitern)
                for (k in listOf(COSName.ANNOTS, COSName.CONTENTS)) (c.getDictionaryObject(k) as? COSArray)?.let { l ->
                    c.setItem(k, COSArray().apply { for (i in 0 until l.size()) if (k == COSName.CONTENTS || l.getObject(i) is COSDictionary) add(l.get(i)) })
                }
            }
            val fonts = DocFonts(doc, ctx)
            val now = Calendar.getInstance()
            // Seitenfolge anwenden: gelöschte fehlen, eingefügte sind neu, gedrehte bekommen /Rotate
            val forms = HashMap<String, PDFormXObject>()
            var pinned = emptySet<COSDictionary>()
            if (state.layoutChanged()) {
                pinned = pinTargets(doc)
                val originals = (0 until doc.numberOfPages).map { doc.getPage(it) }
                originals.forEach { doc.removePage(it) }
                for (ref in state.layout) {
                    val page = if (ref.blank) PDPage(PDRectangle(ref.w, ref.h)) else originals[ref.src]
                    if (!ref.blank && ref.rot != 0) page.rotation = ((page.rotation + ref.rot) % 360 + 360) % 360
                    doc.addPage(page)
                    if (ref.blank) blankPattern(doc, page, ref.paper, opt.templateDir, templates, forms)
                }
                if (!incremental) emptyRemoved(doc, originals)
            }
            val marks = JSONObject()
            // Zahlen der Anmerkungs-Punkte teilen: jedes COSFloat kostet über 100 Byte – volle Skripte hätten
            // sonst über eine Million davon (Speicher voll beim Export). Gerundet auf 0,01 pt gibt es nur wenige verschiedene.
            val floats = HashMap<Int, COSFloat>()
            // Seitengröße vor dem Verbreitern: Links liegen (wie die Notizen) relativ zur Originalseite
            val crops = HashMap<Int, PDRectangle>()
            for ((pos, ref) in state.layout.withIndex()) {
                if (pos >= doc.numberOfPages) break
                if (opt.onlyPages != null && pos !in opt.onlyPages) continue
                val page = doc.getPage(pos)
                page.cropBox.let { c -> crops[pos] = PDRectangle(c.lowerLeftX, c.lowerLeftY, c.width, c.height) }
                // was schon an Anmerkungen da ist, gilt beim Wiederöffnen nicht als „neu dazugekommen“
                val other = if (opt.embed) AnnotSync.prints(page) else emptyList()
                var own: List<String> = emptyList()
                val pg = state.peek(ref.id)
                if (pg != null && !pg.isEmpty) {
                    if (pg.hasMargin) widened++
                    items += pg.strokes.size + pg.texts.size + pg.highlights.size + pg.images.size
                    own = writePage(doc, page, pg, ref.id, fonts, opt, now, floats)
                }
                if (own.isNotEmpty() || other.isNotEmpty()) marks.put(ref.id.toString(), JSONObject().put("own", JSONArray(own)).put("other", JSONArray(other)).put("rot", page.rotation))
            }
            // Links als echte PDF-Links (Seite dieser PDF, Webseite) – funktionieren dann in jedem PDF-Programm
            runCatching { exportLinks(doc, state, opt, crops) }
            // Teil-Export: alle anderen Seiten weg (spart Schreiben, Speichern und Weiterverarbeiten)
            opt.onlyPages?.let { keepPages(doc, it) }
            // Herkunft merken: überschreibt man damit das Original, findet die App beim nächsten Öffnen
            // das saubere Original (statt die Notizen doppelt – einmal fest, einmal bearbeitbar – zu zeigen).
            // Einzelne Seiten sind ein eigenes Dokument: sonst öffnete sich statt des Auszugs das ganze Skript
            if (opt.onlyPages == null) doc.documentInformation.setCustomMetadataValue(SOURCE_KEY, state.sha) else forget(doc)
            state.meta?.let { m ->
                val info = doc.documentInformation
                m["title"]?.let { info.title = it.ifBlank { null } }
                m["author"]?.let { info.author = it.ifBlank { null } }
                m["subject"]?.let { info.subject = it.ifBlank { null } }
                m["keywords"]?.let { info.keywords = it.ifBlank { null } }
            }
            bookmarks(doc, state, opt.onlyPages)
            pageCount = doc.numberOfPages
            val manifest = JSONObject().put("v", 1).put("n", doc.numberOfPages).put("pages", marks).put("form", AnnotSync.form(doc)).toString()
            if (incremental) {
                doc.documentInformation.setCustomMetadataValue(BASE_KEY, src.length().toString())
                embed(doc, src, state, opt.imgDir, now, manifest, opt.saved, opt.notesJson, withOriginal = false)
                // das normale Speichern bettet die Schrift (nur benutzte Zeichen) beim Schreiben ein – inkrementell nicht
                fonts.subsetAll()
                tmp.outputStream().buffered().use { doc.saveIncremental(it, changedObjects(doc) + pinned.onEach { d -> d.isNeedToBeUpdated = true }) }
            } else {
                if (opt.embed) embed(doc, src, state, opt.imgDir, now, manifest, opt.saved, opt.notesJson, withOriginal = true)
                doc.save(tmp)
            }
        } } finally { templates.values.forEach { runCatching { it.close() } } }
        // Seiten der geschriebenen Datei (bei einem Teil-Export sind die anderen entfernt)
        return Result(state.touched().size, widened, items, if (pageCount >= 0) pageCount else state.layout.size)
    }

    /**
     * Eingefügte Seite: Papierfarbe + Muster wie auf dem Bildschirm. [forms]: schon eingebettete Vorlagen
     * dieses Dokuments – viele Seiten mit derselben Vorlage teilen sich eine Kopie.
     */
    fun blankPattern(doc: PDDocument, page: PDPage, paper: Paper, templateDir: File? = null, templates: HashMap<String, PDDocument>? = null,
                     forms: HashMap<String, PDFormXObject>? = null) {
        PDPageContentStream(doc, page).use { cs ->
            val box = page.mediaBox
            // eigene Vorlage: erste Seite der Vorlagen-PDF auf die Seitengröße gezogen
            val tpl = paper.template
            var drawn = false
            if (tpl != null && templateDir != null && templates != null) runCatching {
                fun import(): PDFormXObject {
                    val tdoc = templates.getOrPut(tpl) { PDDocument.load(File(templateDir, "$tpl.pdf")) }
                    return com.tom_roush.pdfbox.multipdf.LayerUtility(doc).importPageAsForm(tdoc, 0)
                }
                val form = forms?.getOrPut(tpl) { import() } ?: import()
                val fb = form.bBox
                cs.saveGraphicsState()
                cs.transform(Matrix(box.width / fb.width, 0f, 0f, box.height / fb.height, -fb.lowerLeftX * box.width / fb.width, -fb.lowerLeftY * box.height / fb.height))
                cs.drawForm(form)
                cs.restoreGraphicsState()
                drawn = true
            }
            cs.transform(Matrix(1f, 0f, 0f, -1f, 0f, box.height))
            // wie auf dem Bildschirm: die Vorlage liegt auf weißem Grund, die Papierfarbe deckt sie nicht zu
            paperRect(cs, paper, 0f, 0f, box.width, box.height, fill = !drawn && (paper.bgColor and 0xFFFFFF) != 0xFFFFFF)
        }
    }

    /** Papier im Rechteck (Anzeige-Koordinaten, y nach unten), Raster am Seiten-Ursprung ausgerichtet. */
    fun paperRect(cs: PDPageContentStream, paper: Paper, x0: Float, y0: Float, x1: Float, y1: Float, fill: Boolean, pattern: Boolean = true) {
        if (x1 <= x0 || y1 <= y0) return
        cs.saveGraphicsState()
        if (fill) {
            val b = paper.bgColor
            cs.setNonStrokingColor(Color.red(b) / 255f, Color.green(b) / 255f, Color.blue(b) / 255f)
            cs.addRect(x0, y0, x1 - x0, y1 - y0); cs.fill()
        }
        val sp = paper.spacingPt
        if (pattern && paper.pattern != Pattern.PLAIN && sp > 0f) {
            val c = paper.lineColor
            val a = Color.alpha(c) / 255f
            if (a < 0.999f) cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { strokingAlphaConstant = a; nonStrokingAlphaConstant = a })
            cs.setStrokingColor(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)
            cs.setNonStrokingColor(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)
            fun first(v: Float, st: Float) = (kotlin.math.floor(v / st) + 1) * st
            fun lines(st: Float, vert: Boolean, horiz: Boolean, w: Float) {
                cs.setLineWidth(w)
                if (vert) { var x = first(x0, st); while (x < x1) { cs.moveTo(x, y0); cs.lineTo(x, y1); x += st } }
                if (horiz) { var y = first(y0, st); while (y < y1) { cs.moveTo(x0, y); cs.lineTo(x1, y); y += st } }
                cs.stroke()
            }
            when (paper.pattern) {
                Pattern.GRID -> lines(sp, true, true, 0.3f)
                Pattern.LINES -> lines(sp, false, true, 0.35f)
                Pattern.DOTS -> {
                    cs.setLineCapStyle(1); cs.setLineWidth(0.9f)
                    var y = first(y0, sp)
                    while (y < y1) { var x = first(x0, sp); while (x < x1) { cs.moveTo(x, y); cs.lineTo(x, y); x += sp }; y += sp }
                    cs.stroke()
                }
                Pattern.MM -> { lines(MM, true, true, 0.12f); lines(5 * MM, true, true, 0.22f); lines(10 * MM, true, true, 0.35f) }
                Pattern.PLAIN -> Unit
            }
        }
        cs.restoreGraphicsState()
    }

    /** Schriften werden pro Dokument nur bei Bedarf geladen. */
    internal class DocFonts(private val doc: PDDocument, private val ctx: Context) {
        init { FontLib.init(ctx) }
        private val sansLazy = lazy {
            runCatching { ctx.assets.open(de.belm.pdfcanvas.Fonts.SANS_ASSET).use { PDType0Font.load(doc, it, true) } }
                .getOrDefault(PDType1Font.HELVETICA)
        }
        val sans: PDFont by sansLazy
        private val custom = HashMap<String, PDFont>()
        /** Eigene oder System-Schrift einbetten (Teilmenge); fehlt sie, bleibt es bei Liberation Sans. */
        fun get(key: String): PDFont {
            if (key.isEmpty()) return sans
            return custom.getOrPut(key) {
                val st = de.belm.pdfcanvas.FontLib.stream(key)
                if (st == null) sans else runCatching { st.use { PDType0Font.load(doc, it, true) } }.getOrDefault(sans)
            }
        }

        /** Benutzte Zeichen der geladenen Schrift einbetten (macht sonst erst das komplette Speichern). */
        fun subsetAll() {
            if (sansLazy.isInitialized()) (sans as? PDType0Font)?.takeIf { it.willBeSubset() }?.subset()
            for (f in custom.values) if (f !== sans) (f as? PDType0Font)?.takeIf { it.willBeSubset() }?.subset()
        }
        val mono: PDFont by lazy { PDType1Font.COURIER }
        private val ok = HashMap<Pair<PDFont, String>, Boolean>()
        /** (Das weiche Trennzeichen zeigt der Bildschirm nicht, die Schriften haben dafür einen Strich.) */
        private fun can(f: PDFont, c: String) = ok.getOrPut(f to c) { c != "\u00AD" && runCatching { f.encode(c) }.isSuccess }

        /**
         * [s] in Stücken, je mit der ersten Schrift, die es kann: [first], sonst Liberation Sans, sonst die mitgelieferten Symbole.
         * null = keine davon: Emojis und andere Schriftzeichen, siehe [picture]. Der PC misst und zeichnet in derselben Reihenfolge (Typeface.pieces).
         */
        fun pieces(first: PDFont, s: String): List<Pair<PDFont?, String>> {
            val out = ArrayList<Pair<PDFont?, String>>(); var i = 0
            while (i < s.length) {
                val c = String(Character.toChars(s.codePointAt(i))); i += c.length
                // U+FE0F macht aus dem Zeichen davor ein Emoji, U+200D verbindet mehrere zu einem
                val f = if (c == "\u200D" || s.startsWith("\uFE0F", i)) null else if (can(first, c)) first
                    else ((if (first === mono) listOf(get("bld:FiraMono-Regular.ttf")) else emptyList()) + sans + get("bld:Symbols.ttf")).firstOrNull { can(it, c) }
                val last = out.lastOrNull()
                if (last != null && last.first === f) out[out.size - 1] = f to last.second + c else out.add(f to c)
            }
            return out
        }

        private val pics = HashMap<Pair<String, Int>, PDImageXObject>()
        /** [s] als Bild, so wie der Bildschirm es zeigt; Schriftgröße und Grundlinie bei [PIC] Bildpunkten. */
        fun picture(s: String, color: Int) = pics.getOrPut(s to color) { glyphPicture(s, PIC, color).let { b -> LosslessFactory.createFromImage(doc, b).also { b.recycle() } } }
    }
    private const val PIC = 96f

    /** Striche als Pfade für /InkList (Anzeige-Koordinaten x, y, …): an Trennern geteilt, ein einzelner Punkt steht doppelt da. */
    internal fun inkPaths(s: Stroke): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        var i = 0
        while (i < s.n) {
            while (i < s.n && s.w(i) <= 0f) i++
            val a = i
            while (i < s.n && s.w(i) > 0f) i++
            val m = i - a
            if (m == 1) out.add(floatArrayOf(s.x(a), s.y(a), s.x(a), s.y(a)))
            else if (m > 1) out.add(FloatArray(2 * m) { if (it % 2 == 0) s.x(a + it / 2) else s.y(a + it / 2) })
        }
        return out
    }

    /** Mittlere Strichbreite – die eine Breite, die eine Freihand-Anmerkung kennt. */
    internal fun inkWidth(list: List<Stroke>): Float {
        var sum = 0f; var k = 0
        for (s in list) for (i in 0 until s.n) if (s.w(i) > 0f) { sum += s.w(i); k++ }
        return if (k == 0) 0f else sum / k
    }

    /**
     * Striche zu Anmerkungen bündeln (von–bis in der Liste): nacheinander Geschriebenes mit gleichem Werkzeug, gleicher Farbe
     * und ähnlicher Breite, das beieinanderliegt – ein Wort lässt sich in Xodo dann als Ganzes greifen. Formen bleiben einzeln.
     */
    internal fun inkGroups(strokes: List<Stroke>): List<IntArray> {
        val out = ArrayList<IntArray>()
        var a = -1; var w0 = 0f
        var l = 0f; var t = 0f; var r = 0f; var b = 0f
        for ((i, s) in strokes.withIndex()) {
            // nichts Sichtbares (nur Trenner): keine Anmerkung
            if (s.minX > s.maxX) { a = -1; continue }
            val w = s.avgWidth()
            val f = if (a >= 0) strokes[a] else null
            val join = f != null && f.shape == null && s.shape == null && s.tool == f.tool && s.color == f.color && i - a < INK_GROUP &&
                w <= w0 * 1.5f && w0 <= w * 1.5f && max(max(s.minX - r, l - s.maxX), max(s.minY - b, t - s.maxY)) <= INK_GAP
            if (join) {
                out.last()[1] = i
                l = min(l, s.minX); t = min(t, s.minY); r = max(r, s.maxX); b = max(b, s.maxY)
            } else {
                a = i; w0 = w
                out.add(intArrayOf(i, i))
                l = s.minX; t = s.minY; r = s.maxX; b = s.maxY
            }
        }
        return out
    }

    private const val INK_GROUP = 50
    private const val INK_GAP = 20f

    private fun r2f(v: Float) = Math.round(v * 100) / 100f

    /** [ca]: Deckkraft, die die Anmerkung selbst schon trägt (/CA) – Viewer wenden sie auf das ganze Aussehen an, also hier herausrechnen. */
    private fun markerState(ca: Float = 1f) = PDExtendedGraphicsState().apply {
        strokingAlphaConstant = (DocumentView.MARKER_ALPHA / 255f / ca).coerceAtMost(1f)
        blendMode = BlendMode.MULTIPLY
    }

    private fun drawMarker(cs: PDPageContentStream, s: Stroke) {
        rgb(cs, s.color)
        cs.setLineWidth(s.w(0))
        cs.moveTo(s.x(0), s.y(0))
        if (s.n == 1) cs.lineTo(s.x(0), s.y(0))
        var open = s.w(0) > 0f
        for (k in 1 until s.n) {
            if (s.w(k) <= 0f) { open = false; continue }
            if (!open) { cs.moveTo(s.x(k), s.y(k)); open = true } else cs.lineTo(s.x(k), s.y(k))
        }
        cs.stroke()
    }

    private fun drawPen(cs: PDPageContentStream, s: Stroke, ca: Float = 1f) {
        if (s.fill != 0 && s.shape?.closed == true && s.n > 2) {
            cs.saveGraphicsState()
            val f = s.fill
            val fa = (Color.alpha(f) / 255f / ca).coerceAtMost(1f)
            if (fa < 1f) cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = fa })
            cs.setNonStrokingColor(Color.red(f) / 255f, Color.green(f) / 255f, Color.blue(f) / 255f)
            cs.moveTo(s.x(0), s.y(0))
            for (k in 1 until s.n) cs.lineTo(s.x(k), s.y(k))
            cs.closePath(); cs.fill()
            cs.restoreGraphicsState()
        }
        rgb(cs, s.color)
        if ((Color.alpha(s.color) < 255 || s.dash) && s.n > 1) {
            // Halbtransparenter Stift bzw. gestrichelte Form: ein einziger Pfad, sonst addiert sich die Deckkraft an den Fugen
            // bzw. beginnt jedes Segment mit einem neuen Strich
            cs.saveGraphicsState()
            val sa = (Color.alpha(s.color) / 255f / ca).coerceAtMost(1f)
            if (sa < 1f) cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { strokingAlphaConstant = sa })
            val w = s.avgWidth()
            cs.setLineWidth(w)
            if (s.dash) { cs.setLineCapStyle(0); cs.setLineDashPattern(dashIntervals(w), 0f) }
            var open = false
            for (k in 0 until s.n) {
                if (s.w(k) <= 0f) { open = false; continue }
                if (!open) { cs.moveTo(s.x(k), s.y(k)); open = true } else cs.lineTo(s.x(k), s.y(k))
            }
            if (s.dash && s.shape?.closed == true) cs.closePath()
            cs.stroke()
            cs.restoreGraphicsState()
            return
        }
        // Einzelpunkte (auch Knoten zwischen Trennern): Null-Länge-Linie mit runder Kappe = Kreis
        for (k in 0 until s.n) {
            val isolated = s.w(k) > 0f && (k == 0 || !s.seg(k - 1)) && (k == s.n - 1 || !s.seg(k))
            if (isolated) {
                cs.setLineWidth(s.w(k))
                cs.moveTo(s.x(k), s.y(k)); cs.lineTo(s.x(k), s.y(k)); cs.stroke()
            }
        }
        // Druck -> Breite: Segmente gleicher (gerundeter) Breite zu einer Polylinie bündeln
        var k = 0
        while (k < s.n - 1) {
            if (!s.seg(k)) { k++; continue }
            val q = quant((s.w(k) + s.w(k + 1)) / 2)
            cs.setLineWidth(q)
            cs.moveTo(s.x(k), s.y(k))
            var j = k
            while (j < s.n - 1 && s.seg(j) && quant((s.w(j) + s.w(j + 1)) / 2) == q) {
                cs.lineTo(s.x(j + 1), s.y(j + 1))
                j++
            }
            cs.stroke()
            k = j
        }
    }

    /** Anmerkung mit eigenem Erscheinungsbild: [draw] zeichnet in Anzeige-Koordinaten ([m] bildet sie auf die Seite ab). */
    private fun markup(doc: PDDocument, sub: String, rect: PDRectangle, m: Matrix, name: String, now: Calendar,
                       draw: (PDPageContentStream) -> Unit): PDAnnotationMarkup {
        val a = PDAnnotationMarkup()
        a.cosObject.setName(COSName.SUBTYPE, sub)
        a.rectangle = rect
        a.annotationName = name
        a.titlePopup = "PDF Canvas"
        a.creationDate = now
        a.setModifiedDate(now)
        a.isPrinted = true
        val ap = PDAppearanceStream(doc)
        ap.bBox = rect
        ap.resources = PDResources()
        PDPageContentStream(doc, ap, ap.stream.createOutputStream(COSName.FLATE_DECODE)).use { cs ->
            cs.transform(m)
            cs.setLineCapStyle(1)
            cs.setLineJoinStyle(1)
            draw(cs)
        }
        a.appearance = PDAppearanceDictionary().apply { setNormalAppearance(ap) }
        return a
    }

    internal const val LINK_PREFIX = "pdfcanvas-link-"

    private fun exportLinks(doc: PDDocument, state: DocState, opt: Options, crops: Map<Int, PDRectangle> = emptyMap()) {
        val n = doc.numberOfPages
        for ((pos, ref) in state.layout.withIndex()) {
            if (pos >= n) break
            if (opt.onlyPages != null && pos !in opt.onlyPages) continue
            val page = doc.getPage(pos)
            // frühere eigene Links (inkrementell gespeichert) nicht doppeln
            val old = page.annotations.filter { it.annotationName?.startsWith(LINK_PREFIX) == true }
            if (old.isNotEmpty()) page.annotations = page.annotations.filter { it !in old }
            val pg = state.peek(ref.id) ?: continue
            if (pg.links.isEmpty()) continue
            // nicht die schon verbreiterte CropBox: sonst wären Links bei Rand links/oben um den Rand verschoben
            val crop = crops[pos] ?: page.cropBox
            val llx = crop.lowerLeftX; val lly = crop.lowerLeftY; val urx = crop.upperRightX; val ury = crop.upperRightY
            val rot = ((page.rotation % 360) + 360) % 360
            fun toUser(x: Float, y: Float): Pair<Float, Float> = when (rot) {
                90 -> (llx + y) to (lly + x)
                180 -> (urx - x) to (lly + y)
                270 -> (urx - y) to (ury - x)
                else -> (llx + x) to (ury - y)
            }
            for ((i, l) in pg.links.withIndex()) {
                val action = when (l.kind) {
                    "page" -> {
                        val idx = state.indexOf(l.pageId ?: -1)
                        if (idx !in 0 until n || (opt.onlyPages != null && idx !in opt.onlyPages)) continue
                        com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo().apply {
                            destination = com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination().apply { setPage(doc.getPage(idx)) }
                        }
                    }
                    "url" -> com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI().apply {
                        uri = l.href
                    }
                    else -> continue // andere PDF der Bibliothek: gibt es außerhalb der App nicht
                }
                val (ax, ay) = toUser(l.x0, l.y0); val (bx, by) = toUser(l.x1, l.y1)
                val a = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink()
                a.rectangle = PDRectangle(min(ax, bx), min(ay, by), abs(bx - ax), abs(by - ay))
                a.borderStyle = PDBorderStyleDictionary().apply { width = 0f }
                a.annotationName = "$LINK_PREFIX${ref.id}-$i"
                a.action = action
                page.annotations.add(a)
            }
        }
    }

    /** Schreibt die Notizen einer Seite; liefert die Namen (/NM) der eigenen Anmerkungen darauf. */
    private fun writePage(doc: PDDocument, page: PDPage, pg: PageInk, id: Int, fonts: DocFonts, opt: Options, now: Calendar,
                          floats: HashMap<Int, COSFloat> = HashMap()): List<String> {
        fun num(v: Float): COSFloat { val k = Math.round(v * 100); return floats.getOrPut(k) { COSFloat(k / 100f) } }
        val asAnnots = opt.annots && !opt.flatten
        val own = ArrayList<String>()
        val crop = page.cropBox
        val llx = crop.lowerLeftX; val lly = crop.lowerLeftY
        val urx = crop.upperRightX; val ury = crop.upperRightY
        val rot = ((page.rotation % 360) + 360) % 360

        // Anzeige (x rechts, y runter, Ursprung oben links) -> PDF-User-Space
        val m = when (rot) {
            90 -> Matrix(0f, 1f, 1f, 0f, llx, lly)
            180 -> Matrix(-1f, 0f, 0f, 1f, urx, lly)
            270 -> Matrix(0f, -1f, -1f, 0f, urx, ury)
            else -> Matrix(1f, 0f, 0f, -1f, llx, ury)
        }
        // gleiche Abbildung wie die Matrix, für Annotationen (die liegen im User-Space)
        fun toUser(x: Float, y: Float): Pair<Float, Float> = when (rot) {
            90 -> (llx + y) to (lly + x)
            180 -> (urx - x) to (lly + y)
            270 -> (urx - y) to (ury - x)
            else -> (llx + x) to (ury - y)
        }
        val shownW = if (rot == 90 || rot == 270) crop.height else crop.width
        val shownH = if (rot == 90 || rot == 270) crop.width else crop.height

        if (pg.hasMargin) {
            // Ränder wie angezeigt -> Ecken in den User-Space abbilden (Rotation egal)
            val pts = listOf(toUser(-pg.marginL, -pg.marginT), toUser(shownW + pg.marginPt, -pg.marginT),
                toUser(-pg.marginL, shownH + pg.marginB), toUser(shownW + pg.marginPt, shownH + pg.marginB))
            val ux0 = pts.minOf { it.first }; val ux1 = pts.maxOf { it.first }
            val uy0 = pts.minOf { it.second }; val uy1 = pts.maxOf { it.second }
            val nc = PDRectangle(ux0, uy0, ux1 - ux0, uy1 - uy0)
            val mb = page.mediaBox
            val nx0 = min(mb.lowerLeftX, nc.lowerLeftX); val ny0 = min(mb.lowerLeftY, nc.lowerLeftY)
            val nx1 = max(mb.upperRightX, nc.upperRightX); val ny1 = max(mb.upperRightY, nc.upperRightY)
            page.mediaBox = PDRectangle(nx0, ny0, nx1 - nx0, ny1 - ny0)
            page.cropBox = nc
            // Trim/Bleed/Art würden den Rand beim Drucken wieder abschneiden
            page.cosObject.removeItem(COSName.TRIM_BOX)
            page.cosObject.removeItem(COSName.BLEED_BOX)
            page.cosObject.removeItem(COSName.ART_BOX)
        }

        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.saveGraphicsState()
            cs.transform(m)

            if (pg.hasMargin) {
                // Ränder: Papier füllen (verdeckt auch Inhalt, den die alte CropBox abgeschnitten hatte)
                val l = -pg.marginL; val t = -pg.marginT; val r = shownW + pg.marginPt; val b = shownH + pg.marginB
                // Leinwand: Seite und Rand ein Papier in einem Stück (getrennt fehlten an den Seitenkanten Linien)
                if (opt.canvas) paperRect(cs, opt.defaultPaper, l, t, r, b, fill = true, pattern = true)
                // Randseiten: 0 links, 1 oben, 2 rechts, 3 unten – jede mit ihrem Papier
                else for ((side, q) in listOf(
                    0 to floatArrayOf(l, t, 0f, b), 2 to floatArrayOf(shownW, t, r, b),
                    1 to floatArrayOf(0f, t, shownW, 0f), 3 to floatArrayOf(0f, shownH, shownW, b),
                )) paperRect(cs, pg.sidePaper(side, opt.defaultPaper), q[0], q[1], q[2], q[3], fill = true, pattern = opt.gridInMargin)
            }
            // eingefügte Bilder (unter der Tinte)
            for (im in pg.images) {
                val f = opt.imgDir?.let { File(it, im.file) } ?: continue
                if (!f.exists()) { opt.failedImages.incrementAndGet(); continue }
                runCatching {
                    val x = if (im.file.endsWith(".png")) {
                        val bm = android.graphics.BitmapFactory.decodeFile(f.path) ?: throw java.io.IOException(L.t("Bild unlesbar: {0}", im.file))
                        LosslessFactory.createFromImage(doc, bm).also { bm.recycle() }
                    } else f.inputStream().use { JPEGFactory.createFromStream(doc, it) }
                    // y-Achse ist gespiegelt -> Bild mit negativer Höhe zeichnen; zugeschnitten: ganzes Bild mit Clip
                    if (!im.cropped) cs.drawImage(x, Matrix(im.w, 0f, 0f, -im.h, im.x, im.y + im.h))
                    else {
                        val f = im.fullRect()
                        cs.saveGraphicsState()
                        cs.addRect(im.x, im.y, im.w, im.h); cs.clip()
                        cs.drawImage(x, Matrix(f.width(), 0f, 0f, -f.height(), f.left, f.top + f.height()))
                        cs.restoreGraphicsState()
                    }
                }.onFailure { opt.failedImages.incrementAndGet() }
            }
            cs.setLineCapStyle(1)
            cs.setLineJoinStyle(1)

            // Markierungen als Fallback zusätzlich in den Inhalt? Nein: echte /Highlight-Annotation (unten),
            // die jeder Viewer anzeigt und die man am PC weiter bearbeiten/löschen kann.
            // als Anmerkungen (unten) stehen Striche und Texte nicht zusätzlich im Seiteninhalt
            val markers = if (asAnnots) emptyList() else pg.strokes.filter { it.tool == Tool.MARKER }
            if (markers.isNotEmpty()) {
                cs.saveGraphicsState()
                cs.setGraphicsStateParameters(markerState())
                for (s in markers) drawMarker(cs, s)
                cs.restoreGraphicsState()
            }
            if (!asAnnots) for (s in pg.strokes) if (s.tool != Tool.MARKER) drawPen(cs, s)

            // auf gedrehten Seiten bleibt Text im Seiteninhalt (ein Textfeld stünde in anderen Programmen quer)
            if (!asAnnots || rot != 0 || !opt.textAnnots) for (t in pg.texts) if (t.kind != TextKind.NOTE || opt.flatten) text(cs, t, fonts)
            // Graph-Objekte stehen immer im Seiteninhalt (eine Text-Anmerkung kann keine Kurven)
            else for (t in pg.texts) if (t.kind == TextKind.GRAPH) text(cs, t, fonts)
            // eingebrannt: zusätzlich der Notiztext (Symbol + Text wie in der App) – Seitenbild und Druck zeigen sonst nur das Symbol
            if (opt.flatten) for (t in pg.texts) if (t.kind == TextKind.NOTE && t.text.isNotBlank()) text(cs, t.noteBody(android.graphics.RectF(-pg.marginL, -pg.marginT, shownW + pg.marginPt, shownH + pg.marginB)), fonts)
            cs.restoreGraphicsState()
        }

        // eingebrannt (Drucken, Seite als Bild, Abgabe-PDF): Markierungen in den Seiteninhalt – als Anmerkung zeigten sie
        // Druck-Vorschau und Seitenbilder nicht (PdfRenderer zeichnet keine Anmerkungen)
        if (opt.flatten && pg.highlights.isNotEmpty()) {
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                cs.saveGraphicsState()
                cs.transform(m)
                for (hl in pg.highlights) {
                    val c = hl.color
                    cs.saveGraphicsState()
                    if (hl.kind == Highlight.HL_MARK) cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply {
                        nonStrokingAlphaConstant = DocumentView.MARKER_ALPHA / 255f; blendMode = BlendMode.MULTIPLY
                    })
                    cs.setNonStrokingColor(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)
                    cs.setStrokingColor(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)
                    var k = 0
                    while (k + 3 < hl.rects.size) {
                        val x0 = min(hl.rects[k], hl.rects[k + 2]); val x1 = max(hl.rects[k], hl.rects[k + 2])
                        val y0 = min(hl.rects[k + 1], hl.rects[k + 3]); val y1 = max(hl.rects[k + 1], hl.rects[k + 3])
                        val t = max(0.6f, (y1 - y0) * 0.07f)
                        when (hl.kind) {
                            Highlight.HL_UNDER -> cs.addRect(x0, y1 - t, x1 - x0, t)
                            Highlight.HL_STRIKE -> cs.addRect(x0, (y0 + y1) / 2 - t / 2, x1 - x0, t)
                            Highlight.HL_WAVY -> {
                                var first = true
                                wavyPoints(x0, x1, y1, y1 - y0) { x, y -> if (first) { cs.moveTo(x, y); first = false } else cs.lineTo(x, y) }
                                cs.setLineWidth(max(0.5f, (y1 - y0) * 0.06f)); cs.stroke()
                            }
                            else -> cs.addRect(x0, y0, x1 - x0, y1 - y0)
                        }
                        k += 4
                    }
                    if (hl.kind != Highlight.HL_WAVY) cs.fill()
                    cs.restoreGraphicsState()
                }
                cs.restoreGraphicsState()
            }
        }
        for ((hi, hl) in pg.highlights.withIndex()) {
            if (opt.flatten) break
            val q = FloatArray(hl.rects.size * 2)
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            var k = 0
            while (k + 3 < hl.rects.size) {
                val x0 = hl.rects[k]; val y0 = hl.rects[k + 1]; val x1 = hl.rects[k + 2]; val y1 = hl.rects[k + 3]
                // Reihenfolge wie Acrobat: oben links, oben rechts, unten links, unten rechts (wie angezeigt)
                val pts = listOf(toUser(x0, y0), toUser(x1, y0), toUser(x0, y1), toUser(x1, y1))
                pts.forEachIndexed { j, (ux, uy) ->
                    q[2 * k + 2 * j] = ux; q[2 * k + 2 * j + 1] = uy
                    minX = min(minX, ux); maxX = max(maxX, ux); minY = min(minY, uy); maxY = max(maxY, uy)
                }
                k += 4
            }
            if (minX > maxX) continue
            val a = PDAnnotationTextMarkup(when (hl.kind) {
                Highlight.HL_UNDER -> PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE
                Highlight.HL_STRIKE -> PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT
                Highlight.HL_WAVY -> PDAnnotationTextMarkup.SUB_TYPE_SQUIGGLY
                else -> PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT
            })
            a.quadPoints = q
            a.rectangle = PDRectangle(minX, minY, maxX - minX, maxY - minY)
            val c = hl.color
            a.color = PDColor(floatArrayOf(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f), PDDeviceRGB.INSTANCE)
            a.titlePopup = "PDF Canvas"
            // kein Text („Contents“): Firefox & Co. zeigten sonst beim Darüberfahren ein Feld mit der markierten Stelle und dem Datum
            // ohne Datum zeigen PC-Programme „1. Januar 1970“
            a.creationDate = now; a.setModifiedDate(now)
            a.isPrinted = true
            a.annotationName = "${AnnotSync.PREFIX}$id-h$hi"
            runCatching { a.constructAppearances(doc) }
            page.annotations.add(a)
            own.add(a.annotationName)
        }
        // Notizen: immer als echte Notiz-Anmerkung (Symbol, Text im Aufklapp-Fenster) – wie in Xodo/Acrobat
        for ((ti, t) in pg.texts.withIndex()) {
            // eingebrannt steht die Notiz schon im Seiteninhalt – keine Anmerkung dazu
            if (t.kind != TextKind.NOTE || t.text.isBlank() || opt.flatten) continue
            val s = TextBox.NOTE_ICON_PT
            val (ax, ay) = toUser(t.x, t.y); val (bx, by) = toUser(t.x + s, t.y + s)
            // Symbol wie in der App gezeichnet: das der PDF-Bibliothek war mit der Farbe gefüllt, bei Schwarz also ein schwarzes Quadrat
            val a = markup(doc, "Text", PDRectangle(min(ax, bx), min(ay, by), abs(bx - ax), abs(by - ay)), m, "${AnnotSync.PREFIX}$id-t$ti", now) { cs -> text(cs, t, fonts) }
            a.contents = t.text
            a.cosObject.setName(COSName.NAME, "Note")
            val c = t.color
            a.color = PDColor(floatArrayOf(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f), PDDeviceRGB.INSTANCE)
            page.annotations.add(a)
            own.add(a.annotationName)
        }
        if (!asAnnots) return own

        // Freihand: Marker zuerst (liegen unter der Tinte), dann Stifte
        val groups = inkGroups(pg.strokes)
        for (marker in booleanArrayOf(true, false)) for (g in groups) {
            val list = pg.strokes.subList(g[0], g[1] + 1)
            val first = list[0]
            if ((first.tool == Tool.MARKER) != marker) continue
            val (ax, ay) = toUser(list.minOf { it.minX }, list.minOf { it.minY })
            val (bx, by) = toUser(list.maxOf { it.maxX }, list.maxOf { it.maxY })
            val rect = PDRectangle(min(ax, bx) - 1f, min(ay, by) - 1f, abs(bx - ax) + 2f, abs(by - ay) + 2f)
            // Deckkraft nur einmal: als /CA an der Anmerkung (das ändern andere Programme), das Aussehen selbst deckend
            val ca = if (marker) DocumentView.MARKER_ALPHA / 255f else Color.alpha(first.color) / 255f
            val a = markup(doc, "Ink", rect, m, "${AnnotSync.PREFIX}$id-s${g[0]}-${g[1]}", now) { cs ->
                if (marker) { cs.setGraphicsStateParameters(markerState(ca)); list.forEach { drawMarker(cs, it) } }
                else list.forEach { drawPen(cs, it, ca) }
            }
            val ink = COSArray()
            for (s in list) for (p in inkPaths(s)) ink.add(COSArray().also { o ->
                for (k in 0 until p.size / 2) toUser(p[2 * k], p[2 * k + 1]).let { (ux, uy) -> o.add(num(ux)); o.add(num(uy)) }
            })
            a.cosObject.setItem(INK_LIST, ink)
            val c = first.color
            a.color = PDColor(floatArrayOf(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f), PDDeviceRGB.INSTANCE)
            a.borderStyle = PDBorderStyleDictionary().apply { width = r2f(inkWidth(list)) }
            if (ca < 1f) a.constantOpacity = ca
            page.annotations.add(a)
            own.add(a.annotationName)
        }

        if (rot == 0 && opt.textAnnots) for ((ti, t) in pg.texts.withIndex()) {
            if (t.text.isBlank() && t.kind != TextKind.TABLE || t.kind == TextKind.NOTE || t.kind == TextKind.GRAPH) continue
            val b = t.bounds()
            val pad = AnnotSync.TEXT_PAD
            val (ax, ay) = toUser(b.left - pad, b.top - pad)
            val (bx, by) = toUser(b.right + pad, b.bottom + pad)
            val rect = PDRectangle(min(ax, bx), min(ay, by), abs(bx - ax), abs(by - ay))
            val a = markup(doc, "FreeText", rect, m, "${AnnotSync.PREFIX}$id-t$ti", now) { cs -> text(cs, t, fonts) }
            a.contents = t.text
            val c = t.color
            a.setDefaultAppearance(String.format(Locale.US, "%.3f %.3f %.3f rg /Helv %.3f Tf", Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f, t.size))
            a.borderStyle = PDBorderStyleDictionary().apply { width = 0f }
            page.annotations.add(a)
            own.add(a.annotationName)
        }
        return own
    }

    /**
     * Text nach [TextLayout] — gleiche Positionen wie auf dem Bildschirm.
     * Die y-Spiegelung der cm-Matrix wird über die Textmatrix aufgehoben, sonst stünde der Text auf dem Kopf.
     */
    private fun text(cs: PDPageContentStream, t: TextBox, fonts: DocFonts) {
        if (t.kind == TextKind.GRAPH) {
            // Graph-Objekt: als Vektorzeichnung (in anderen Programmen nicht mehr veränderbar, aber gestochen scharf)
            val g = GraphRender.geo(t.text); val k = t.size / 12f
            cs.saveGraphicsState()
            cs.transform(Matrix(k, 0f, 0f, k, t.x - g.bounds.left * k, t.y - g.bounds.top * k))
            cs.setLineCapStyle(1); cs.setLineJoinStyle(1)
            g.strokes.forEach { drawPen(cs, it) }
            g.texts.forEach { text(cs, it, fonts) }
            cs.restoreGraphicsState()
            return
        }
        val l = t.layout()
        val c = t.color
        if (l.codeBox) {
            cs.saveGraphicsState()
            cs.setNonStrokingColor(0xF1 / 255f, 0xF3 / 255f, 0xF4 / 255f)
            cs.setStrokingColor(0xC4 / 255f, 0xC7 / 255f, 0xCC / 255f)
            cs.setLineWidth(max(0.5f, t.size * 0.05f))
            cs.addRect(t.x, t.y, l.width, l.height)
            cs.fillAndStroke()
            cs.restoreGraphicsState()
        }
        for (f in l.fills) {
            cs.saveGraphicsState()
            cs.setNonStrokingColor(Color.red(f.color) / 255f, Color.green(f.color) / 255f, Color.blue(f.color) / 255f)
            if (Color.alpha(f.color) < 255) cs.setGraphicsStateParameters(com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = Color.alpha(f.color) / 255f })
            cs.addRect(t.x + f.l, t.y + f.t, f.r - f.l, f.b - f.t)
            cs.fill()
            cs.restoreGraphicsState()
        }
        TextLayout.withFont(t) { for (r in l.runs) run(cs, t, r, fonts) }
        cs.setNonStrokingColor(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)
        for (r in l.rules) {
            cs.addRect(t.x + r.x0, t.y + r.y - r.t / 2, r.x1 - r.x0, r.t)
            cs.fill()
        }
    }

    /** Ein Stück Text gleicher Formatierung. */
    private fun run(cs: PDPageContentStream, t: TextBox, r: TextLayout.Run, fonts: DocFonts) {
        val c = if (r.color != 0) r.color else t.color
        val red = Color.red(c) / 255f; val green = Color.green(c) / 255f; val blue = Color.blue(c) / 255f
        val first = if (r.mono) fonts.mono else fonts.get(t.font); var at = 0
        cs.setNonStrokingColor(red, green, blue)
        for ((f, s) in fonts.pieces(first, r.text)) {
            // was hinter einem Zeichen aus einer anderen Schrift steht, beginnt, wo der Bildschirm es zeigt
            val x0 = if (at == 0) 0f else TextLayout.reach(r, at); at += s.length
            val x = t.x + r.x + x0; val y = t.y + r.y
            if (f == null) {
                if (s.all { it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT }) continue
                val b = fonts.picture(s, c); val u = r.size / PIC
                cs.drawImage(b, Matrix(b.width * u, 0f, 0f, -b.height * u, x, y - r.size + b.height * u))
                continue
            }
            val k = if (f === first) r.k else min(r.k, (TextLayout.reach(r, at) - x0) / (f.getStringWidth(s) / 1000f * r.size).coerceAtLeast(0.01f))
            cs.beginText()
            cs.setFont(f, r.size)
            // fett: Umriss mitzeichnen, kursiv: schräg stellen (wie auf dem Bildschirm)
            if (r.bold) {
                cs.setRenderingMode(com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode.FILL_STROKE)
                cs.setStrokingColor(red, green, blue)
                cs.setLineWidth(r.size * 0.035f)
            }
            cs.setTextMatrix(Matrix(k, 0f, if (r.italic) TextLayout.SLANT else 0f, -1f, x, y))
            cs.showText(s)
            if (r.bold) cs.setRenderingMode(com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode.FILL)
            cs.endText()
        }
    }

    private fun quant(w: Float) = (w * 8f).roundToInt() / 8f

    private fun rgb(cs: PDPageContentStream, c: Int) {
        cs.setStrokingColor(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)
    }
}
