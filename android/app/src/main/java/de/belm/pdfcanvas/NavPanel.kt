package de.belm.pdfcanvas

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Inhalt des Skripts: Inhaltsverzeichnis, Seitentext (Suche) und Zeichenpositionen (Text markieren).
 * Das PDF bleibt dafür auf einem eigenen Thread geöffnet; der Suchtext wird pro Dokument zwischengespeichert.
 */
private const val BOX_VERSION = 1

class DocIndex(private val ctx: Context, private val pdf: File, private val cacheFile: File) {
    class Entry(val title: String, val level: Int, val page: Int)

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var pd: PDDocument? = null
    /** Nach [close] nimmt der Thread nichts mehr an – Anfragen (z. B. „Text markieren“ beim Dokumentwechsel) liefern dann leer. */
    @Volatile private var closed = false

    /** Auf dem Index-Thread ausführen; ist er schon zu, false. */
    private fun onIndex(task: () -> Unit): Boolean =
        !closed && runCatching { exec.execute(task) }.isSuccess
    var outline: List<Entry>? = null
        private set
    var texts: Array<String>? = null
        private set
    /** Seitentexte, soweit schon gelesen (null = Seite fehlt noch) – die Suche läuft damit schon während des Lesens. */
    @Volatile var partial: Array<String?>? = null
        private set
    /** Aufgedruckte Seitennummern (Seiten-Labels der PDF) je Seite – null, wenn sie keine hat oder nur 1, 2, 3 … zählt. */
    @Volatile var labels: Array<String>? = null
        private set

    private fun readLabels(): Array<String>? {
        val cache = File(cacheFile.path.removeSuffix(".json") + ".labels")
        val list = runCatching { if (cache.exists()) JSONArray(cache.readText()).let { a -> Array(a.length()) { a.getString(it) } } else null }.getOrNull()
            ?: runCatching {
                val arr = load().use { it.documentCatalog.pageLabels?.labelsByPageIndices }?.map { it ?: "" }?.toTypedArray() ?: emptyArray()
                val own = if (arr.indices.any { arr[it].isNotBlank() && arr[it] != "${it + 1}" }) arr else emptyArray()
                runCatching { cache.writeText(JSONArray(own.toList()).toString()) }
                own
            }.getOrNull()
        return list?.takeIf { it.isNotEmpty() }
    }

    /** Der Text ließ sich gar nicht lesen (Datei kaputt, Speicher). */
    var textFailed = false
        private set
    private var textJob = false
    private val waiting = ArrayList<Pair<(Int, Int) -> Unit, (Array<String>) -> Unit>>()

    private fun load(): PDDocument {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        // entpackte Daten ab 16 MB auf die Platte statt in den Speicher – große Skripte sprengen ihn sonst
        return PDDocument.load(pdf, MemoryUsageSetting.setupMixed(16L shl 20))
    }

    /** Nur auf [exec] benutzen. */
    private fun doc(): PDDocument = pd ?: load().also { pd = it }

    /** Dokument-Eigenschaften der PDF (title, author, subject, keywords, creator, producer, pages) – leer bei Fehlern. */
    fun loadInfo(done: (Map<String, String>) -> Unit) {
        if (!onIndex {
            val m = LinkedHashMap<String, String>()
            runCatching {
                val d = doc()
                val i = d.documentInformation
                i.title?.let { m["title"] = it }; i.author?.let { m["author"] = it }; i.subject?.let { m["subject"] = it }
                i.keywords?.let { m["keywords"] = it }; i.creator?.let { m["creator"] = it }; i.producer?.let { m["producer"] = it }
                m["pages"] = d.numberOfPages.toString()
            }
            main.post { done(m) }
        }) done(emptyMap())
    }

    fun loadOutline(done: (List<Entry>) -> Unit) {
        outline?.let { done(it); return }
        if (!onIndex {
            val list = ArrayList<Entry>()
            runCatching {
                val doc = doc()
                fun walk(node: PDOutlineNode, level: Int) {
                    var it: PDOutlineItem? = node.firstChild
                    while (it != null) {
                        val page = runCatching { it!!.findDestinationPage(doc)?.let { p -> doc.pages.indexOf(p) } }.getOrNull() ?: -1
                        list.add(Entry(it.title ?: "", level, page))
                        walk(it, level + 1)
                        it = it.nextSibling
                    }
                }
                doc.documentCatalog.documentOutline?.let { walk(it, 0) }
            }
            main.post { outline = list; done(list) }
        }) done(emptyList())
    }

    /** Seitentexte laden (Cache oder PDF). [progress] meldet (fertig, gesamt). */
    fun loadTexts(progress: (Int, Int) -> Unit, done: (Array<String>) -> Unit) {
        texts?.let { done(it); return }
        if (closed) { done(emptyArray()); return }
        waiting.add(progress to done)
        startTexts()
    }

    /**
     * Seitentexte im Hintergrund lesen (einmal pro Dokument, danach aus dem Cache). Läuft schon nach dem Öffnen an,
     * auf mehreren Threads mit je eigener PDF-Instanz – ein langes Skript brauchte auf einem Thread über eine Minute.
     */
    fun startTexts() {
        if (texts != null || textJob || closed) return
        textJob = true
        Thread({
            android.os.Process.setThreadPriority(4) // etwas hinter dem Zeichnen
            labels = readLabels()
            val cached = runCatching {
                if (cacheFile.exists()) JSONArray(cacheFile.readText()).let { a -> Array(a.length()) { clean(a.getString(it)) } } else null
            }.getOrNull()
            val arr = cached ?: readAll()
            main.post {
                textJob = false
                if (arr != null) texts = arr
                val out = arr ?: emptyArray()
                waiting.toList().also { waiting.clear() }.forEach { it.second(out) }
            }
        }, "pdf-text").start()
    }

    /** Einheitliche Zeichen (ä als ein Zeichen), ein Leerzeichen, Trennstriche am Zeilenende weg („elektri- sche“). */
    private fun clean(t: String) = searchFold(t).replace(WS, " ").replace(HYPHEN, "").trim()

    /** Alle Seiten lesen; null, wenn abgebrochen (Dokument geschlossen) oder nichts lesbar. */
    private fun readAll(): Array<String>? {
        val n = runCatching { load().use { it.numberOfPages } }.getOrElse { textFailed = true; return null }
        val part = arrayOfNulls<String>(n)
        partial = part
        val next = java.util.concurrent.atomic.AtomicInteger(0)
        val count = java.util.concurrent.atomic.AtomicInteger(0)
        // große Skripte (> 12 MB) nur mit einem Worker lesen, sonst konkurrieren mehrere volle PDFBox-Instanzen um RAM & CPU
        val maxWorkers = if (pdf.length() > (12L shl 20)) 1 else 2
        val workers = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, maxWorkers).coerceAtMost(max(1, n / 8))
        val threads = List(workers) {
            Thread({
                // Hintergrund: Seiten zeichnen und Schreiben haben Vorrang
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                runCatching {
                    load().use { doc ->
                        val strip = PDFTextStripper()
                        while (!closed) {
                            val i = next.getAndIncrement()
                            if (i >= n) break
                            strip.startPage = i + 1; strip.endPage = i + 1
                            part[i] = clean(runCatching { strip.getText(doc) }.getOrDefault(""))
                            val c = count.incrementAndGet()
                            if (c % 4 == 0 || c == n) main.post { waiting.toList().forEach { it.first(c, n) } }
                        }
                    }
                }
            }, "pdf-text-$it").also { t -> t.start() }
        }
        threads.forEach { it.join() }
        if (closed) return null
        // ein Thread ausgefallen (Speicher): den Rest auf diesem nachholen
        if (count.get() < n) runCatching {
            load().use { doc ->
                val strip = PDFTextStripper()
                for (i in 0 until n) {
                    if (closed) return null
                    if (part[i] != null) continue
                    strip.startPage = i + 1; strip.endPage = i + 1
                    part[i] = clean(runCatching { strip.getText(doc) }.getOrDefault(""))
                    val c = count.incrementAndGet()
                    main.post { waiting.toList().forEach { it.first(c, n) } }
                }
            }
        }
        if (part.any { it == null }) { textFailed = true; if (part.all { it == null }) return null }
        val arr = Array(n) { part[it] ?: "" }
        if (!textFailed) runCatching { cacheFile.writeText(JSONArray(arr.toList()).toString()) }
        return arr
    }

    /** Schon gelesene Zeichenkästen je Originalseite (auch aus dem Platten-Cache). */
    private val boxes = java.util.concurrent.ConcurrentHashMap<Int, List<CharBox>>()
    /** Seiten, die gerade gebraucht werden (sichtbar und Nachbarn) – Vorab-Lesen anderer Seiten fällt weg. */
    @Volatile private var wanted: Set<Int> = emptySet()
    private val queued = java.util.Collections.synchronizedSet(HashSet<Int>())
    /** Platten-Cache der Zeichenkästen: einmal gelesen, beim nächsten Öffnen sofort da. */
    private val boxDir = File(ctx.cacheDir, "boxes/" + cacheFile.name.removeSuffix(".json"))
    /** Stand der PDF: ein Cache von einer anderen Fassung (z. B. nach Abgleich mit dem PC) zählt nicht. */
    private val pdfStamp = pdf.length() xor (pdf.lastModified() shl 20)

    /** Zeichenkästen einer Originalseite (Lesereihenfolge, Leerzeichen zwischen Wörtern). */
    fun charBoxes(src: Int, done: (List<CharBox>?) -> Unit) {
        boxes[src]?.let { b -> done(b); return }
        if (!onIndex { val b = boxesNow(src); main.post { done(b) } }) main.post { done(null) }
    }

    /** Schon fertig (Speicher), sonst null – ohne zu warten. */
    fun cachedBoxes(src: Int): List<CharBox>? = boxes[src]

    /**
     * Zeichenkästen dieser Seiten schon vorab lesen, damit „Text markieren“ sofort geht. Neue Wünsche ersetzen alte:
     * beim schnellen Blättern wird nichts für längst verlassene Seiten gelesen.
     */
    fun prefetchBoxes(srcs: Set<Int>, done: (Int, List<CharBox>) -> Unit) {
        wanted = srcs
        for (src in srcs) {
            boxes[src]?.let { b -> done(src, b); continue }
            if (!queued.add(src)) continue
            if (!onIndex {
                try {
                    if (src in wanted && !closed) {
                        // misslungen: nichts melden – beim Markieren wird neu versucht
                        val b = boxesNow(src)
                        if (b != null) main.post { done(src, b) }
                    }
                } finally { queued.remove(src) }
            }) queued.remove(src)
        }
    }

    /** Nur auf [exec]: aus dem Speicher, dem Platten-Cache oder der PDF; null = ließ sich nicht lesen. */
    private fun boxesNow(src: Int): List<CharBox>? {
        boxes[src]?.let { return it }
        readBoxes(src)?.let { boxes[src] = it; return it }
        // misslungen (z. B. Speicher): nichts merken, beim nächsten Mal neu versuchen
        val b = extract(src) ?: return null
        boxes[src] = b
        if (!closed) writeBoxes(src, b)
        return b
    }

    private fun boxFile(src: Int) = File(boxDir, "$src.bin")

    private fun readBoxes(src: Int): List<CharBox>? = runCatching {
        val f = boxFile(src)
        if (!f.exists()) return null
        java.io.DataInputStream(java.util.zip.GZIPInputStream(f.inputStream().buffered())).use { inp ->
            if (inp.readInt() != BOX_VERSION || inp.readLong() != pdfStamp) return null
            val n = inp.readInt()
            List(n) { CharBox(inp.readFloat(), inp.readFloat(), inp.readFloat(), inp.readFloat(), inp.readChar()) }
        }
    }.getOrNull()

    private fun writeBoxes(src: Int, list: List<CharBox>) {
        runCatching {
            boxDir.mkdirs()
            val tmp = File(boxDir, "$src.tmp")
            java.io.DataOutputStream(java.util.zip.GZIPOutputStream(tmp.outputStream().buffered())).use { out ->
                out.writeInt(BOX_VERSION); out.writeLong(pdfStamp); out.writeInt(list.size)
                for (c in list) { out.writeFloat(c.x0); out.writeFloat(c.y0); out.writeFloat(c.x1); out.writeFloat(c.y1); out.writeChar(c.ch.code) }
            }
            if (!tmp.renameTo(boxFile(src))) tmp.delete()
        }
    }

    private fun extract(src: Int): List<CharBox>? {
        val out = ArrayList<CharBox>()
        val ok = runCatching {
            val doc = doc()
            val strip = object : PDFTextStripper() {
                override fun writeString(text: String?, positions: MutableList<TextPosition>?) {
                    positions ?: return
                    if (out.isNotEmpty()) {
                        // Wortgrenze als Leerzeichen-Kasten am Ende des vorigen Zeichens
                        val l = out.last()
                        out.add(CharBox(l.x1, l.y0, l.x1 + 0.1f, l.y1, ' '))
                    }
                    for (tp in positions) {
                        val h = max(tp.heightDir, tp.fontSizeInPt * 0.7f)
                        val top = tp.yDirAdj - h * 1.05f
                        val bottom = tp.yDirAdj + h * 0.28f
                        val s = tp.unicode ?: continue
                        s.forEachIndexed { k, ch ->
                            val w = tp.widthDirAdj / s.length
                            val x = tp.xDirAdj + k * w
                            out.add(CharBox(x, top, x + w, bottom, ch))
                        }
                    }
                }
            }
            strip.sortByPosition = true
            strip.startPage = src + 1; strip.endPage = src + 1
            strip.getText(doc)
        }.isSuccess
        return if (ok) out else null
    }

    fun close() {
        if (closed) return
        closed = true
        waiting.clear()
        runCatching { exec.execute { runCatching { pd?.close() }; pd = null } }
        exec.shutdown()
    }
}

/**
 * Einheitliche Zeichen für die Suche (NFKC): µ (U+00B5) = μ (U+03BC), Ω (U+2126) = Ω (U+03A9), Ligaturen ﬁ/ﬂ aus LaTeX-PDFs,
 * geschütztes Leerzeichen, ä als ein Zeichen. Gilt für Seitentext und Suchbegriff; der Seitentext wird nur einmal je Seite so gelesen.
 */
internal fun searchFold(t: String): String = java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFKC)

private val WS = Regex("\\s+")
private val HYPHEN = Regex("(?<=\\p{Ll})- (?!(und|oder|bzw)\\b)(?=\\p{Ll})")

/** Das Navigations-Panel: Inhalt | Suche | Seiten | Lesezeichen | Notizen. */
class NavPanel(
    private val ctx: Context,
    private val view: DocumentView,
    private val renderer: PageRenderer,
    private val index: DocIndex,
    private val onChanged: () -> Unit,
    private val close: () -> Unit,
    private val toast: (String) -> Unit,
    initialQuery: String = "",
    private val onSearchHit: ((String, List<SearchHit>, Int) -> Unit)? = null,
) {
    class SearchHit(val disp: Int, val src: Int, val occIdx: Int, val needle: String, val words: List<String>, val snippet: CharSequence,
                    /** Treffer in der Handschrift: die erkannte Zeile (Seiten-Koordinaten) statt einer Stelle im PDF-Text. */
                    val inkRect: android.graphics.RectF? = null)

    private val ui = PopupUi(ctx)
    private val d = ui.d
    private fun px(v: Float) = (v * d).toInt()
    private val body = FrameLayout(ctx)
    private var lastQuery = initialQuery

    fun build(width: Int, height: Int, tab: Int): View {
        val card = ui.card(width)
        card.layoutParams = LinearLayout.LayoutParams(px(width.toFloat()), height)
        ui.header(card, L.t("Navigation"), onClose = close)
        ui.segmented(card, listOf(L.t("Inhalt"), L.t("Suche"), L.t("Seiten"), L.t("Lesezeichen"), L.t("Notizen")), tab) { show(it) }
        card.addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        show(tab)
        return card
    }

    /** Gerade gezeigter Reiter (Notizen = 4: nach dem Lesen des Seitentexts neu aufbauen). */
    private var curTab = -1

    private fun show(tab: Int) {
        curTab = tab
        if (tab != 1) {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(body.windowToken, 0)
            (ctx as? EditorActivity)?.let { if (it.textEdit == null) it.imeWanted(false) }
        }
        body.removeAllViews()
        when (tab) {
            0 -> toc()
            1 -> search()
            2 -> pages()
            3 -> bookmarks()
            4 -> notes()
        }
    }

    private fun msg(s: String) = TextView(ctx).apply {
        text = s; setTextColor(Ui.MUTED); textSize = 13f; gravity = Gravity.CENTER
        setPadding(px(12f), px(30f), px(12f), px(30f))
    }

    private fun list(items: List<Pair<CharSequence, CharSequence?>>, indent: (Int) -> Int = { 0 }, click: (Int) -> Unit): ListView {
        val lv = ListView(ctx)
        lv.divider = null
        lv.selector = ctx.getDrawable(R.drawable.bar_button)
        lv.adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(p: Int) = items[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
                val row = (cv as? LinearLayout) ?: LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(TextView(ctx).apply { textSize = 15f; setTextColor(Ui.TEXT) },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(TextView(ctx).apply { textSize = 13f; setTextColor(Ui.TEXT2); setPadding(px(10f), 0, 0, 0) })
                }
                row.setPadding(px(8f) + indent(p) * px(16f), px(10f), px(8f), px(10f))
                (row.getChildAt(0) as TextView).text = items[p].first
                (row.getChildAt(1) as TextView).text = items[p].second ?: ""
                return row
            }
        }
        lv.setOnItemClickListener { _, _, p, _ -> click(p) }
        return lv
    }

    // ---- Inhaltsverzeichnis ----

    private fun toc() {
        body.addView(ProgressBar(ctx), FrameLayout.LayoutParams(px(40f), px(40f), Gravity.CENTER))
        val doc = view.doc ?: return
        index.loadOutline { entries ->
            // inzwischen anderer Reiter: dessen Inhalt nicht ersetzen
            if (curTab != 0) return@loadOutline
            body.removeAllViews()
            if (entries.isEmpty()) { body.addView(msg(L.t("Kein Inhaltsverzeichnis"))); return@loadOutline }
            val items = entries.map { e ->
                val disp = if (e.page >= 0) doc.displayOfSrc(e.page) else -1
                e.title to (if (disp >= 0) L.t("S. {0}", disp + 1) else "")
            }
            body.addView(list(items, { entries[it].level.coerceAtMost(4) }) { p ->
                val disp = entries[p].page.takeIf { it >= 0 }?.let { doc.displayOfSrc(it) } ?: -1
                if (disp >= 0) { view.goToPage(disp); close() }
            })
        }
    }

    // ---- Suche ----

    private fun search() {
        val doc = view.doc ?: return
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val input = EditText(ctx).apply {
            hint = L.t("Begriff, z. B. Kapazität")
            setText(lastQuery)
            setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED); textSize = 15f
            ui.styleInput(this)
            isSingleLine = true
        }
        val status = TextView(ctx).apply { textSize = 13f; setTextColor(Ui.TEXT2); setPadding(px(4f), px(6f), 0, px(6f)) }
        val results = FrameLayout(ctx)
        box.addView(input)
        box.addView(status)
        box.addView(results, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        body.addView(box)

        var readDone = 0
        var shown = -1
        fun run(q: String, fresh: Boolean = true) {
            lastQuery = q
            if (fresh) results.removeAllViews()
            val texts: Array<out String?> = index.texts ?: index.partial ?: return
            val reading = if (index.texts == null) L.t(" · lese noch {0} / {1}", readDone, texts.size) else ""
            if (q.trim().length < 2) {
                shown = -1
                status.text = if (index.texts == null) L.t("Text wird gelesen … {0} / {1}", readDone, texts.size) else if (texts.size == 1) L.t("1 Seite durchsuchbar") else L.t("{0} Seiten durchsuchbar", texts.size)
                return
            }
            val needle = searchFold(q.trim()).lowercase()
            val words = needle.split(' ').filter { it.isNotEmpty() }
            val hits = ArrayList<SearchHit>()
            var total = 0
            for ((src, t) in texts.withIndex()) {
                t ?: continue
                val disp = doc.displayOfSrc(src)
                if (disp < 0) continue // Seite gelöscht
                // Treffer-Stellen gelten für beide Fassungen – bei seltenen Zeichen, die klein geschrieben länger werden, lieber genau vergleichen
                val low = t.lowercase().let { if (it.length == t.length) it else t }
                // mehrere Wörter: alle müssen auf der Seite stehen, nicht zwingend nebeneinander
                if (!words.all { low.contains(it) }) continue
                val marks = if (low.contains(needle)) listOf(needle) else words
                val key = marks.maxByOrNull { it.length }!!
                var at = low.indexOf(key)
                var perPage = 0
                // alle Vorkommen zählen, Ausschnitte bis 50 je Seite (für Vor/Zurück-Navigation)
                run { var c = low.indexOf(key); var extra = 0
                    while (c >= 0) { extra++; c = low.indexOf(key, c + key.length) }
                    total += (extra - 50).coerceAtLeast(0) }
                while (at >= 0 && perPage < 50) {
                    val a = (at - 40).coerceAtLeast(0); val b = (at + key.length + 60).coerceAtMost(t.length)
                    val lead = if (a > 0) 1 else 0
                    val snip = SpannableString((if (a > 0) "…" else "") + t.substring(a, b) + (if (b < t.length) "…" else ""))
                    for (w in marks) {
                        var m = low.indexOf(w, a)
                        while (m >= 0 && m + w.length <= b) {
                            snip.setSpan(BackgroundColorSpan(0x66FFE14D), m - a + lead, m - a + lead + w.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            snip.setSpan(ForegroundColorSpan(Ui.TEXT), m - a + lead, m - a + lead + w.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            m = low.indexOf(w, m + w.length)
                        }
                    }
                    hits.add(SearchHit(disp, src, perPage, needle, words, snip))
                    perPage++; total++
                    at = low.indexOf(key, at + key.length)
                }
            }
            // dazu Treffer in der Handschrift (im Hintergrund erkannt, siehe InkIndex)
            val act = ctx as? EditorActivity
            val sess = act?.panes?.firstOrNull { it.view === view }?.s
            if (act != null && sess != null) for ((disp, l) in act.inkHits(sess, words)) {
                // gleiche Länge wie der angezeigte Text, sonst passen die Treffer-Stellen nicht (z. B. „İ“ wird klein zwei Zeichen)
                val low = searchFold(l.text).lowercase().takeIf { it.length == l.text.length }
                    ?: l.text.lowercase().takeIf { it.length == l.text.length } ?: l.text
                val snip = SpannableString("✎ " + l.text)
                for (w in words) {
                    var m = low.indexOf(w)
                    while (m >= 0) {
                        snip.setSpan(BackgroundColorSpan(0x66FFE14D), m + 2, m + 2 + w.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        m = low.indexOf(w, m + w.length)
                    }
                }
                hits.add(SearchHit(disp, -1, 10_000 + hits.size, needle, words, snip, android.graphics.RectF(l.r)))
                total++
            }
            hits.sortWith(compareBy({ it.disp }, { it.occIdx }))
            status.text = (if (hits.isEmpty()) (if (reading.isEmpty()) L.t("Nichts gefunden") else L.t("Noch nichts gefunden"))
                else hits.map { it.disp }.distinct().size.let { if (it == 1) L.t("1 Seite") else L.t("{0} Seiten", it) }.let { pg -> if (total == 1) L.t("1 Treffer auf {0}", pg) else L.t("{0} Treffer auf {1}", total, pg) }) + reading
            // während des Lesens die Liste nur neu aufbauen, wenn Treffer dazugekommen sind (sonst springt sie beim Blättern)
            if (!fresh && total == shown) return
            shown = total
            results.removeAllViews()
            results.addView(list(hits.map { it.snippet to L.t("S. {0}", it.disp + 1) }) { p ->
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                input.clearFocus()
                imm.hideSoftInputFromWindow(input.windowToken, 0)
                (ctx as? EditorActivity)?.let { if (it.textEdit == null) it.imeWanted(false) }
                close()
                if (onSearchHit != null) onSearchHit.invoke(lastQuery, hits, p) else view.goToPage(hits[p].disp)
            })
        }

        if (index.texts == null) {
            status.text = L.t("Text wird gelesen …")
            index.loadTexts({ done, _ -> readDone = done; run(input.text.toString(), fresh = false) }) {
                if (index.textFailed && it.isEmpty()) status.text = L.t("Der Text dieser PDF lässt sich nicht lesen")
                else if (it.all { t -> t.isBlank() }) status.text = L.t("Kein Text gefunden – vermutlich eine eingescannte PDF (Bild ohne Text).")
                else run(input.text.toString(), fresh = false)
            }
            run(lastQuery)
        } else run(lastQuery)
        val debounce = Runnable { run(input.text.toString()) }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                // kurz warten: sonst durchsucht jedes Zeichen sofort alle Seiten (Tastatur ruckelt bei großen Skripten)
                input.removeCallbacks(debounce); input.postDelayed(debounce, 180)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        (ctx as? EditorActivity)?.imeWanted(true)
        input.requestFocus()
        input.post {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
        input.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                v.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) }
                (ctx as? EditorActivity)?.let { if (it.textEdit == null) it.imeWanted(false) }
            }
        })
    }

    // ---- Seitenübersicht: Raster mit Notizen, Auswählen, Ziehen, Drehen/Löschen, Plus (siehe PageManager) ----

    private fun pages() {
        val act = ctx as? EditorActivity ?: return
        val pm = PageManager(act, view, renderer, onChanged = onChanged, onClosed = { close() }, embedded = true)
        body.addView(pm.build())
    }

    // ---- Lesezeichen ----

    private fun bookmarks() {
        val doc = view.doc ?: return
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val cur = view.currentPage()
        val curId = view.pid(cur)
        val has = doc.bookmarks.containsKey(curId)
        ui.button(box, if (has) L.t("Lesezeichen auf Seite {0} entfernen", cur + 1) else L.t("Lesezeichen für Seite {0} setzen", cur + 1), primary = !has) {
            if (has) { doc.bookmarks.remove(curId); onChanged(); show(3) }
            else ui.dialog(L.t("Lesezeichen"), sub = L.t("Seite {0}", cur + 1)) { c, close ->
                val input = ui.field(c, L.t("Name"), L.t("Seite {0}", cur + 1), L.t("z. B. Klausurrelevant"))
                ui.button(c, L.t("Setzen"), primary = true) {
                    doc.bookmarks[curId] = input.text.toString().ifBlank { "Seite ${cur + 1}" }
                    close(); onChanged(); show(3)
                }
            }
        }
        // nach Anzeige-Position sortiert; Lesezeichen gelöschter Seiten ausblenden
        val entries = doc.bookmarks.entries.map { it.key to it.value }
            .mapNotNull { (id, name) -> doc.indexOf(id).takeIf { it >= 0 }?.let { Triple(it, id, name) } }
            .sortedBy { it.first }
        if (entries.isEmpty()) {
            box.addView(msg(L.t("Noch keine Lesezeichen")))
        } else {
            // vorgeschlagener Name („Seite 5“) folgt der Seite, wenn Seiten davor dazukommen oder wegfallen
            fun label(e: Triple<Int, Int, String>) = if (e.third.isBlank() || e.third.matches(Regex("(Seite|Page) \\d+"))) L.t("Seite {0}", e.first + 1) else e.third
            val lv = list(entries.map { label(it) to L.t("S. {0}", it.first + 1) }) { p -> view.goToPage(entries[p].first); close() }
            lv.setOnItemLongClickListener { _, _, p, _ ->
                ui.confirm(L.t("Lesezeichen löschen?"), label(entries[p]), L.t("Löschen"), danger = true) {
                    doc.bookmarks.remove(entries[p].second); onChanged(); show(3)
                }
                true
            }
            box.addView(lv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = px(8f) })
        }
        body.addView(box)
    }

    // ---- Übersicht: Markierungen, Unter-/Durchgestrichenes, Textfelder, Notizen ----

    private fun notes() {
        val doc = view.doc ?: return
        class Item(val page: Int, val y: Float, val label: CharSequence)
        val items = ArrayList<Item>()
        fun short(s: String) = s.replace(WS, " ").trim().let { if (it.length > 140) it.take(140) + " …" else it }
        for ((p, ref) in doc.layout.withIndex()) {
            val pg = doc.peek(ref.id) ?: continue
            for (h in pg.highlights) {
                // aus anderen Programmen übernommen: Text steht nicht dabei – unter der Markierung nachlesen
                val raw = h.text.ifBlank { view.textUnder(p, h) { body.post { if (curTab == 4) show(4) } } ?: "" }
                val text = short(raw).ifEmpty { L.t("(ohne Text)") }
                val s = android.text.SpannableString(text)
                val span: Any = when (h.kind) {
                    Highlight.HL_UNDER, Highlight.HL_WAVY -> android.text.style.UnderlineSpan()
                    Highlight.HL_STRIKE -> android.text.style.StrikethroughSpan()
                    else -> android.text.style.BackgroundColorSpan((h.color and 0xFFFFFF) or 0x66000000)
                }
                s.setSpan(span, 0, s.length, 0)
                items.add(Item(p, h.rects.getOrElse(1) { 0f }, s))
            }
            for (t in pg.texts) if (t.text.isNotBlank()) items.add(Item(p, t.y,
                if (t.kind == TextKind.GRAPH) "Graph: " + (GraphSpec.of(t.text)?.fns?.joinToString(", ") { it.text } ?: "")
                else if (t.kind == TextKind.NOTE) L.t("Notiz: „{0}“", short(t.text)) else L.t("„{0}“", short(t.text))))
        }
        items.sortWith(compareBy({ it.page }, { it.y }))
        if (items.isEmpty()) { body.addView(msg(L.t("Noch keine Markierungen oder Notizen"))); return }
        // Lernzettel: alle markierten Stellen und Notizen als Text, nach Seiten (zum Teilen oder Einfügen woanders)
        val sheet = buildString {
            var last = -1
            for (e in items) {
                if (e.page != last) { if (last >= 0) append('\n'); append(L.t("Seite {0}", e.page + 1)).append('\n'); last = e.page }
                append("– ").append(e.label.toString()).append('\n')
            }
        }.trim()
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun act(label: String, f: () -> Unit) = row.addView(TextView(ctx).apply {
            text = label; textSize = 14f; setTextColor(Ui.ACCENT); paint.isFakeBoldText = true
            setPadding(px(4f), px(8f), px(16f), px(8f)); setOnClickListener { f() }
        })
        act(L.t("Als Lernzettel teilen")) {
            val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                .putExtra(android.content.Intent.EXTRA_SUBJECT, L.t("Lernzettel"))
                .putExtra(android.content.Intent.EXTRA_TEXT, sheet)
            runCatching { ctx.startActivity(android.content.Intent.createChooser(i, L.t("Lernzettel teilen"))) }
        }
        act(L.t("Kopieren")) {
            val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Lernzettel", sheet))
            toast(if (items.size == 1) L.t("Lernzettel kopiert (1 Eintrag)") else L.t("Lernzettel kopiert ({0} Einträge)", items.size))
        }
        body.addView(row)
        body.addView(list(items.map { it.label to L.t("S. {0}", it.page + 1) }) { k -> view.goToPage(items[k].page); close() })
    }
}
