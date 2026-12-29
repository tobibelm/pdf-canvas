package de.belm.pdfcanvas

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** Ort für eine neue PDF „hier in diesem Ordner“: verknüpfter Ordner ([tree]/[docId]) oder WebDAV ([acc]/[folder]). */
class NewHere(val tree: Uri?, val docId: String?, val acc: String?, val folder: String?, val label: String)

/** Kleine Angaben auf einer Kachel: wo die PDF liegt ([place] = Symbol), bis wohin gelesen ([page]), Speicherstand als Punkt ([dot], [dotName]). */
class TileStatus(val place: Int?, val placeName: String?, val page: String?, val dot: Int?, val dotName: String? = null) {
    override fun toString() = "$place|$page|$dot"
}

/**
 * Kachel-Ansicht der Bibliothek: „Zuletzt geöffnet“ als Reihe mit Vorschau, darunter die Ordner
 * (verknüpft oder Nextcloud direkt) als Kacheln. Ordner antippen = hineingehen, Pfad oben zum Zurückspringen.
 * Vorschaubilder: erste Seite samt Notizen, auf der Platte zwischengespeichert.
 * Jede Ansicht wird im Hintergrund geladen; die letzte Liste pro Ort wird sofort gezeigt und dann aufgefrischt.
 */
class LibraryGrid(
    private val act: Activity,
    private val ui: PopupUi,
    private val store: Store,
    private val openRecent: (Store.Recent) -> Unit,
    private val recentMenu: (Store.Recent) -> Unit,
    private val openFolderPdf: (Uri) -> Unit,
    private val openCloudPdf: (Nextcloud.Config, Nextcloud.Entry) -> Unit,
    private val addFolder: () -> Unit,
    private val removeFolder: (Uri) -> Unit,
    /** Ordner, dessen Zugriff verloren ging, neu verknüpfen. */
    private val relinkFolder: (Uri) -> Unit,
    /** Zugang eines Kontos ändern bzw. neu anmelden. */
    private val cloudSetup: (String) -> Unit,
    /** „⋮“ an einer Datei im verknüpften Ordner (Umbenennen/Verschieben/Löschen); danach [done]. */
    private val safFileMenu: (Uri, String, Uri, String, List<Pair<String, String>>, String, () -> Unit) -> Unit,
    /** „⋮“ an einer Nextcloud-Datei (Umbenennen/Verschieben/Löschen); danach [done]. */
    private val cloudFileMenu: (Nextcloud.Config, Nextcloud.Entry, String, () -> Unit) -> Unit,
    /** Statuszeile für „Zuletzt geöffnet“ in der Listenansicht. */
    private val recentMeta: (Store.Recent) -> CharSequence = { "" },
    /** Ort/Seite/Warnung für die Kachel (läuft im Hintergrund). */
    private val recentStatus: (Store.Recent) -> TileStatus? = { null },
    /** „+“ im Ordner: neue PDF genau hier anlegen ([kind] 1 = leer, 2 = aus Bild, 3 = Kamera). */
    private val newPdfHere: (NewHere, Int) -> Unit = { _, _ -> },
) {
    private sealed class Loc {
        object Home : Loc()
        class Folder(val tree: Uri, val docId: String, val name: String, val path: List<Pair<String, String>>) : Loc()
        class Cloud(val acc: String, val folder: String) : Loc()
    }

    private sealed class DragPdf {
        class RecentPdf(val r: Store.Recent) : DragPdf()
        class FolderPdf(val tree: Uri, val srcParentId: String, val docId: String, val name: String, val uri: Uri) : DragPdf()
        class CloudPdf(val config: Nextcloud.Config, val entry: Nextcloud.Entry, val srcFolder: String) : DragPdf()
    }

    private sealed class DropTarget {
        class SafTarget(val tree: Uri, val docId: String, val label: String) : DropTarget()
        class CloudTarget(val acc: String, val folder: String, val label: String) : DropTarget()
    }

    private class DragState(val pdf: DragPdf, val srcView: View, val onHoldMenu: (() -> Unit)?, var moved: Boolean = false)

    /** Eine Kachel, egal woher. [time] = Datum fürs Sortieren und die Zeile unter dem Namen; [sub] ersetzt das Datum. */
    private class Item(val name: String, val dir: Boolean, val time: Long, val colorKey: String?,
                       val thumbKey: String?, val thumb: (() -> Bitmap?)?, val onClick: () -> Unit, val onMore: (() -> Unit)?,
                       val sub: String? = null, val dim: Boolean = false,
                       val drag: DragPdf? = null, val drop: DropTarget? = null, val listMeta: CharSequence? = null,
                       val status: TileStatus? = null, val sha: String? = null, val recent: Store.Recent? = null,
                       /** Änderungsdatum (Notizen oder Datei); ohne Angabe wie [time]. */
                       val modified: Long = time)

    /** Geladener Inhalt eines Ortes; [sig] zum Erkennen, ob sich etwas geändert hat. */
    /** [offline]: Server nicht erreichbar – das ist der zuletzt geladene Stand. */
    private class Listing(val recents: List<Item>, val items: List<Item>, val offline: Boolean = false) {
        val sig = (recents + items).joinToString("\n") { "${it.name}|${it.time}|${it.thumbKey}|${it.sub}|${it.dir}|${it.colorKey}|${it.status}" } + if (offline) "|offline" else ""
    }

    private val d = ui.d
    private fun px(v: Float) = (v * d).toInt()
    private val main = Handler(Looper.getMainLooper())
    private val net = Executors.newSingleThreadExecutor()
    private val thumbExec = Executors.newSingleThreadExecutor()
    private val prefs = act.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val thumbDir = File(act.cacheDir, "thumbs").apply { mkdirs() }
    private val mem = object : LruCache<String, Bitmap>(24 shl 20) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }

    private var loc: Loc = Loc.Home
    /** Zählt jeden Aufbau; ältere Ladevorgänge und Vorschau-Aufträge verfallen. */
    @Volatile private var gen = 0
    @Volatile private var paused = false
    private val listings = HashMap<String, Listing>()
    private val scrolls = HashMap<String, Int>()
    private var shownKey: String? = null
    private var lastError: Throwable? = null
    /** 0 = Datum (zuletzt geöffnet bzw. Datei-Datum), 1 = Geändert (Notizen/Datei), 2 = Name. */
    private var sort: Int
        get() = prefs.getInt("sort", 0)
        set(v) { prefs.edit().putInt("sort", v).apply() }
    /** Nochmal auf dieselbe Sortierung getippt: andersherum. */
    private var sortRev: Boolean
        get() = prefs.getBoolean("sortRev", false)
        set(v) { prefs.edit().putBoolean("sortRev", v).apply() }

    /** Listen- statt Kachelansicht (ebenfalls mit direkter Ordner-Navigation und Drag & Drop). */
    var listMode: Boolean = false
        set(v) { if (field != v) { field = v; pad(width); rerender() } }

    /** Suche: nur Kacheln zeigen, deren Name alle Wörter enthält (leer = alles). */
    var filter: String = ""
        set(v) { if (field != v) { field = v; rerender() } }
    private fun matchName(name: String) = searchFold(filter).split(' ').all { w -> searchFold(name).contains(w, ignoreCase = true) }

    private fun match(it: Item) = matchName(it.name)

    private val content = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    val view: ScrollView = ScrollView(act).apply {
        isFillViewport = true
        addView(content, FrameLayout.LayoutParams(-1, -2))
        addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol && r > l) { pad(r - l); build() } }
    }
    private var width = 0

    /** Inhalt der Bibliothek; das kommt in die Activity. */
    val panel: LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(view, LinearLayout.LayoutParams(0, -1, 1f))
    }

    // ---- Angeheftete PDFs (oben auf der Startseite, unabhängig vom Datum) ----
    private fun pins(): List<String> = runCatching {
        org.json.JSONArray(prefs.getString("pins", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } }
    }.getOrDefault(emptyList())
    fun isPinned(sha: String) = sha in pins()
    fun togglePin(sha: String) {
        val p = pins().toMutableList()
        if (!p.remove(sha)) p.add(0, sha)
        prefs.edit().putString("pins", org.json.JSONArray(p).toString()).apply()
        rerender()
    }

    // ---- Suche: Dateinamen und Inhalt getrennt ----
    /** 0 = alles (Dateinamen, dann Inhalt), 1 = nur Dateinamen, 2 = nur Inhalt (Text der PDFs, Notizen, Handschrift). */
    private var searchIn = 0
    /** Dokumente mit Treffern der letzten Inhaltssuche (für „Alle“ in der Mehrfachauswahl). */
    private var contentHits: Set<String> = emptySet()
    private val textCache = java.util.concurrent.ConcurrentHashMap<String, Array<String>>()
    @Volatile private var searchGen = 0

    private class Hit(val r: Store.Recent, val page: Int, val snippet: String, val inNotes: Boolean, val ink: Boolean = false)

    /** Erkannte Handschrift je Seite (Position in der Seitenfolge), siehe [InkIndex]. */
    private fun inkTexts(sha: String): List<Pair<Int, String>> = runCatching {
        val idx = InkIndex.load(act, sha)
        if (idx.isEmpty()) return emptyList()
        // Seiten-Id → Position: aus der Seitenfolge der Notizen (fehlt sie, ist die Id die Position)
        val order = store.inkJson(sha)?.let { j -> org.json.JSONObject(j).optJSONArray("layout") }
            ?.let { a -> (0 until a.length()).associate { a.getJSONObject(it).getInt("id") to it } }
        idx.mapNotNull { (id, lines) -> val pos = order?.get(id) ?: id.takeIf { order == null } ?: return@mapNotNull null
            pos to lines.joinToString(" ") { it.text } }.filter { it.second.isNotBlank() }
    }.getOrDefault(emptyList())

    /**
     * Originalseite (Index im Textindex) → Anzeigeposition laut Seitenfolge der Notizen; fehlt die Folge, null (dann gleich).
     * Die Textsuche arbeitet über die Originalseiten – nach Umordnen/Löschen/Einfügen weicht die Anzeigeposition ab.
     */
    private fun srcOrder(sha: String): IntArray? = runCatching {
        val root = org.json.JSONObject(store.inkJson(sha) ?: return null)
        val a = root.optJSONArray("layout") ?: return null
        var maxSrc = -1
        for (k in 0 until a.length()) maxSrc = maxOf(maxSrc, a.getJSONObject(k).optInt("src", -1))
        if (maxSrc < 0) return null
        val m = IntArray(maxSrc + 1) { -1 }
        for (k in 0 until a.length()) {
            val sr = a.getJSONObject(k).optInt("src", -1)
            if (sr in m.indices && m[sr] < 0) m[sr] = k
        }
        m
    }.getOrNull()

    private fun pageTexts(sha: String): Array<String>? = textCache[sha] ?: runCatching {
        val f = File(File(act.filesDir, "text"), "$sha.json")
        if (!f.exists()) null else org.json.JSONArray(f.readText()).let { a -> Array(a.length()) { a.getString(it) } }
    }.getOrNull()?.also { textCache[sha] = it }

    /**
     * Getippte Texte der Notizen je Seite (Position im Dokument).
     * „pages“ ist ein Objekt: Seiten-Id → Seite; der Text steht in „s“ (Textfelder, Markierungen).
     * (Früher als Array gelesen – die Suche in Notizen fand deshalb nie etwas.)
     */
    private fun noteTexts(sha: String): List<Pair<Int, String>> = runCatching {
        val j = store.inkJson(sha) ?: return emptyList()
        val root = org.json.JSONObject(j)
        val pages = root.optJSONObject("pages") ?: return emptyList()
        // Seiten-Id → Anzeige-Position, wie in inkTexts (fehlt die Seitenfolge, ist die Id die Position)
        val order = root.optJSONArray("layout")?.let { a -> (0 until a.length()).associate { a.getJSONObject(it).getInt("id") to it } }
        val out = ArrayList<Pair<Int, String>>()
        for (key in pages.keys()) {
            val id = key.toIntOrNull() ?: continue
            val pg = pages.optJSONObject(key) ?: continue
            val pos = order?.get(id) ?: id.takeIf { order == null } ?: continue
            val sb = StringBuilder()
            fun walk(v: Any?) {
                when (v) {
                    is org.json.JSONObject -> v.keys().forEach { k ->
                        val x = v.opt(k)
                        if ((k == "s" || k == "text") && x is String) sb.append(x).append(' ') else walk(x)
                    }
                    is org.json.JSONArray -> for (k in 0 until v.length()) walk(v.opt(k))
                }
            }
            walk(pg)
            if (sb.isNotBlank()) out.add(pos to sb.toString())
        }
        out.sortedBy { it.first }
    }.getOrDefault(emptyList())

    private fun snippet(text: String, word: String): String {
        val flat = text.replace(Regex("\\s+"), " ")
        val i = flat.indexOf(word, ignoreCase = true).coerceAtLeast(0)
        val a = (i - 40).coerceAtLeast(0); val b = (i + word.length + 60).coerceAtMost(flat.length)
        return (if (a > 0) "…" else "") + flat.substring(a, b).trim() + (if (b < flat.length) "…" else "")
    }

    private fun contentSearch() {
        val words = searchFold(filter).split(' ').filter { it.isNotBlank() }
        val g = ++searchGen
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        content.addView(box)
        contentHits = emptySet()
        if (words.isEmpty()) return
        box.addView(TextView(act).apply { text = L.t("Suche im Text …"); textSize = 14f; setTextColor(Ui.MUTED); setPadding(px(4f), px(16f), 0, 0) })
        net.execute {
            val hits = ArrayList<Hit>()
            var unread = 0
            for (r in store.recents()) {
                if (g != searchGen) return@execute
                val texts = pageTexts(r.sha)
                if (texts == null) unread++
                val disp = srcOrder(r.sha)
                texts?.forEachIndexed { i, t -> if (words.all { w -> t.contains(w, ignoreCase = true) })
                    hits.add(Hit(r, disp?.getOrNull(i)?.takeIf { it >= 0 } ?: i, snippet(t, words[0]), false)) }
                for ((i, t) in noteTexts(r.sha)) if (words.all { w -> searchFold(t).contains(w, ignoreCase = true) }) hits.add(Hit(r, i, snippet(t, words[0]), true))
                for ((i, t) in inkTexts(r.sha)) if (words.all { w -> searchFold(t).contains(w, ignoreCase = true) }) hits.add(Hit(r, i, "✎ " + snippet(t, words[0]), true, ink = true))
            }
            main.post {
                if (dead() || g != searchGen) return@post
                contentHits = hits.map { it.r.sha }.toSet()
                box.removeAllViews()
                if (hits.isEmpty()) box.addView(TextView(act).apply { text = L.t("Kein Treffer im Text"); textSize = 14f; setTextColor(Ui.MUTED); setPadding(px(4f), px(16f), 0, 0) })
                for (list in hits.groupBy { it.r.sha }.values) {
                    val r = list[0].r
                    box.addView(TextView(act).apply {
                        text = r.name.removeSuffix(".pdf") + "  ·  " + (if (list.size == 1) L.t("1 Treffer") else L.t("{0} Treffer", list.size))
                        textSize = 14f; setTextColor(Ui.TEXT); setPadding(px(4f), px(18f), 0, px(4f)); typeface = android.graphics.Typeface.DEFAULT_BOLD
                    })
                    for (h in list.take(8)) box.addView(LinearLayout(act).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(px(12f), px(8f), px(8f), px(8f))
                        background = act.getDrawable(R.drawable.bar_button)
                        addView(TextView(act).apply {
                            text = L.t("Seite {0}", h.page + 1) + if (h.ink) L.t(" · in deiner Handschrift") else if (h.inNotes) L.t(" · in deinen Notizen") else ""
                            textSize = 12f; setTextColor(Ui.ACCENT)
                        })
                        addView(TextView(act).apply { text = h.snippet; textSize = 14f; setTextColor(Ui.TEXT2); maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                        setOnClickListener {
                            // auf der Trefferseite öffnen
                            act.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().putInt("page_${h.r.sha}", h.page).apply()
                            openRecent(h.r)
                        }
                    })
                    if (list.size > 8) box.addView(TextView(act).apply { text = L.t("… und {0} weitere", list.size - 8); textSize = 13f; setTextColor(Ui.MUTED); setPadding(px(12f), px(4f), 0, 0) })
                }
                if (unread > 0) box.addView(TextView(act).apply {
                    text = if (unread == 1) L.t("1 PDF wurde noch nie geöffnet – ihr Text ist noch nicht durchsuchbar.")
                        else L.t("{0} PDFs wurden noch nie geöffnet – ihr Text ist noch nicht durchsuchbar.", unread)
                    textSize = 12f; setTextColor(Ui.MUTED); setPadding(px(4f), px(20f), 0, 0)
                })
            }
        }
    }

    private fun pad(w: Int) {
        width = w
        if (w <= 0) return
        val side = max(px(16f), (w - px(if (listMode) 880f else 1100f)) / 2)
        content.setPadding(side, px(8f), side, px(32f))
    }

    private fun dead() = act.isDestroyed || act.isFinishing

    fun shutdown() { net.shutdownNow(); thumbExec.shutdownNow() }

    /** Bibliothek verdeckt (Editor offen): wartende Vorschaubilder verwerfen – PdfRenderer ist prozessweit gesperrt. */
    fun pause() { paused = true; gen++; rowX.clear() }

    /** System-Zurück: einen Ordner hoch; true = verbraucht. */
    fun back(): Boolean {
        if (picking != null) { stopPicking(); return true }
        when (val l = loc) {
            is Loc.Home -> return false
            is Loc.Folder -> loc = if (l.path.isEmpty()) Loc.Home else l.path.last().let { (id, name) -> Loc.Folder(l.tree, id, name, l.path.dropLast(1)) }
            is Loc.Cloud -> {
                val root = Nextcloud.folder(act, l.acc)
                loc = if (Nextcloud.normFolder(l.folder) == root || l.folder == "/") Loc.Home
                    else Loc.Cloud(l.acc, l.folder.substringBeforeLast('/').ifEmpty { "/" })
            }
        }
        build(); return true
    }

    fun refresh() = build()

    fun openCloud(acc: String) { go(Loc.Cloud(acc, Nextcloud.folder(act, acc))) }

    /** Ordner geöffnet: die Suche galt der alten Ansicht und muss zu (sonst wäre der gefundene Ordner „Mathe“ innen leer). */
    var onGo: () -> Unit = {}
    private fun go(l: Loc) { onGo(); loc = l; build() }

    private fun key(l: Loc) = when (l) {
        is Loc.Home -> "home"
        is Loc.Folder -> "t:${l.tree}#${l.docId}"
        is Loc.Cloud -> ncKey(l.acc) + l.folder
    }

    // =====================================================================
    // Aufbau
    // =====================================================================

    /** Letzte Liste sofort zeigen (samt Scrollstand), im Hintergrund neu laden. */
    private fun build() {
        if (width == 0) return
        paused = false
        shownKey?.let { scrolls[it] = view.scrollY }
        val k = key(loc)
        val g = ++gen
        val cached = listings[k]
        lastError = null
        render(cached)
        shownKey = k
        scrollAfterLayout(scrolls[k] ?: 0)
        val at = loc
        net.execute {
            if (g != gen) return@execute
            val r = runCatching { fetch(at) }
            main.post {
                if (dead() || g != gen) return@post
                r.onSuccess { l ->
                    listings[k] = l
                    if (cached == null || cached.sig != l.sig) keepScroll { render(l) }
                }.onFailure { e ->
                    lastError = e
                    keepScroll { render(cached) }
                }
            }
        }
    }

    private fun keepScroll(f: () -> Unit) {
        val y = view.scrollY
        f()
        scrollAfterLayout(y)
    }

    /** Scrollstand setzen, sobald der neue Inhalt gemessen ist (vorher würde ScrollView ihn kappen). */
    private fun scrollAfterLayout(y: Int) {
        val g = gen
        view.scrollTo(0, y)
        view.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                view.viewTreeObserver.removeOnPreDrawListener(this)
                if (g == gen && view.scrollY != y) view.scrollTo(0, y)
                return true
            }
        })
    }

    /** Nur neu zeichnen (Sortierung, Farbe), ohne neu zu laden. */
    private fun rerender() = keepScroll { render(listings[key(loc)]) }

    /** Läuft im Hintergrund: Ordner lesen, Namen, Notiz-Stände – nichts davon auf dem Haupt-Thread. */
    private fun fetch(at: Loc): Listing = when (at) {
        is Loc.Home -> fetchHome()
        is Loc.Folder -> Listing(emptyList(), Folders.children(act, at.tree, at.docId).map { e -> folderItem(at, e) })
        is Loc.Cloud -> {
            val c = Nextcloud.config(act, at.acc) ?: throw IllegalStateException(L.t("WebDAV-Anmeldung verloren – neu anmelden"))
            val shas = Nextcloud.shaMap(act, at.acc)
            // ohne Netz: zuletzt geladene Liste zeigen; schon geöffnete Skripte lassen sich daraus öffnen
            var offline = false
            val entries = try {
                Nextcloud.list(c, at.folder).also { Nextcloud.saveListing(act, at.acc, at.folder, it) }
            } catch (e: Exception) {
                if (!Nextcloud.isOffline(e)) throw e
                offline = true
                Nextcloud.cachedListing(act, at.acc, at.folder)
                    ?: throw java.io.IOException(L.t("Offline – dieser Ordner war noch nie geöffnet. Schon geöffnete PDFs findest du in der Bibliothek."))
            }
            Listing(emptyList(), entries.filter { it.dir && !it.name.startsWith(".") || it.name.endsWith(".pdf", true) }
                .map { e -> cloudItem(c, e, shas[e.path], offline) }, offline)
        }
    }

    private fun fetchHome(): Listing {
        val recents = store.recents().map { r -> recentItem(r) }
        val folders = ArrayList<Item>()
        for (f in Folders.list(act)) {
            val name = Folders.name(act, f)
            val more = { folderMenu(name, "t:$f", remove = { removeFolder(f) }) }
            folders.add(if (Folders.lost(act, f)) Item(name, true, 0, "t:$f", null, null,
                onClick = { relinkFolder(f) }, onMore = more, sub = L.t("Zugriff verloren – neu verknüpfen"), dim = true, listMeta = L.t("Zugriff verloren – neu verknüpfen"))
            else Item(name, true, 0, "t:$f", null, null,
                onClick = { go(Loc.Folder(f, Folders.rootId(f), name, emptyList())) }, onMore = more,
                drop = DropTarget.SafTarget(f, Folders.rootId(f), name), listMeta = Folders.source(act, f)))
        }
        // je WebDAV-Konto ein Ordner mit seinem Namen
        for (a in Nextcloud.accounts(act)) {
            val key = ncKey(a.id)
            if (Nextcloud.config(act, a.id) != null) folders.add(Item(a.name, true, 0, key, null, null,
                onClick = { go(Loc.Cloud(a.id, Nextcloud.folder(act, a.id))) },
                onMore = { folderMenu(a.name, key, remove = { cloudSetup(a.id) }) },
                drop = DropTarget.CloudTarget(a.id, Nextcloud.folder(act, a.id), a.name), listMeta = "WebDAV"))
            else folders.add(Item(a.name, true, 0, key, null, null,
                onClick = { cloudSetup(a.id) }, onMore = null, sub = L.t("Anmeldung verloren – neu anmelden"), dim = true, listMeta = L.t("Anmeldung verloren – neu anmelden")))
        }
        return Listing(recents, folders)
    }

    private fun render(l: Listing?) {
        content.removeAllViews()
        topBar()
        if (loc is Loc.Home && picking != null) pickBar()
        lastError?.let { errorRow(it, cached = l != null) }
        if (l != null && l.offline && lastError == null) content.addView(TextView(act).apply {
            text = L.t("Offline – zuletzt geladener Stand. Hell = schon in der App, lässt sich öffnen; Notizen gehen hoch, sobald wieder Netz da ist.")
            textSize = 14f; setTextColor(Ui.MUTED); setPadding(px(4f), px(16f), 0, 0)
        })
        if (l == null) {
            if (lastError == null) content.addView(android.widget.ProgressBar(act),
                LinearLayout.LayoutParams(px(40f), px(40f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(48f) })
            return
        }
        fun note(t: String) = content.addView(TextView(act).apply {
            text = t; textSize = 14f; setTextColor(Ui.MUTED); setPadding(px(4f), px(24f), 0, 0)
        })
        val items = l.items.filter(::match)
        when {
            loc is Loc.Home -> if (filter.isEmpty()) home(l) else {
                // Dateinamen und Inhalt getrennt – nicht zu einer Liste vermischt
                content.addView(View(act), LinearLayout.LayoutParams(1, px(12f)))
                val segBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                ui.segmented(segBox, listOf(L.t("Alles"), L.t("Dateinamen"), L.t("Inhalt")), searchIn) { i -> searchIn = i; rerender() }
                content.addView(segBox, LinearLayout.LayoutParams(px(360f), -2))
                if (searchIn != 2) {
                    val recents = l.recents.filter(::match)
                    if (searchIn == 1 && recents.isEmpty() && items.isEmpty()) note(L.t("Kein Dateiname passt – vielleicht unter „Alles“ oder „Inhalt“?"))
                    if (recents.isNotEmpty()) { section("PDFs"); showItems(sorted(recents)) }
                    if (items.isNotEmpty()) { section(L.t("Ordner")); showItems(sorted(items)) }
                }
                if (searchIn != 1) contentSearch()
            }
            l.items.isEmpty() -> {
                if (filter.isEmpty()) {
                    note(L.t("Keine PDFs in diesem Ordner"))
                    showNewFolderOption()
                } else note(L.t("Keine Treffer"))
            }
            items.isEmpty() -> note(L.t("Keine Treffer"))
            else -> {
                content.addView(View(act), LinearLayout.LayoutParams(1, px(12f)))
                val all = sorted(items)
                if (listMode) {
                    showItems(all)
                    if (filter.isEmpty()) showNewFolderOption()
                } else {
                    val plus = if (filter.isEmpty()) listOf(Item(L.t("Neuer Ordner"), false, 0, null, null, null, onClick = { newFolderDialog() }, onMore = null)) else emptyList()
                    grid(all + plus, addTile = filter.isEmpty())
                }
            }
        }
    }

    /** Fehler beim Laden; bei abgelehnter Anmeldung mit „Zugang ändern“. */
    private fun errorRow(e: Throwable, cached: Boolean) {
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(px(4f), px(16f), 0, 0) }
        box.addView(TextView(act).apply {
            text = when {
                (e.message ?: "").startsWith("Offline") -> e.message
                Nextcloud.isOffline(e) -> L.t("Offline – Server nicht erreichbar") + if (cached) L.t(" (zuletzt geladener Stand)") else ""
                else -> (if (cached) L.t("Nicht aktuell – ") else L.t("Lässt sich nicht lesen: ")) + e.deutsch()
            }
            textSize = 14f; setTextColor(Ui.NEGATIVE)
        })
        val at = loc
        // Meldung kann übersetzt sein: auch mit den übersetzten Texten vergleichen
        val m = e.message ?: ""
        if (at is Loc.Cloud && (m.contains("Anmeld") || m.contains(L.t("Anmeldung abgelehnt – Benutzer oder Passwort falsch")) || m == L.t("WebDAV-Anmeldung verloren – neu anmelden"))) {
            ui.button(box, L.t("Zugang ändern")) { cloudSetup(at.acc) }
        }
        content.addView(box)
    }

    /** Pfad (bzw. „Bibliothek“) links, Sortierung rechts. */
    private fun topBar() {
        val narrow = width < px(520f)
        val row = LinearLayout(act).apply {
            orientation = if (narrow) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (narrow) Gravity.START else Gravity.CENTER_VERTICAL
            isBaselineAligned = false
        }
        val crumbs = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun crumb(label: String, bold: Boolean, drop: DropTarget? = null, go: (() -> Unit)?) {
            if (crumbs.childCount > 0) crumbs.addView(TextView(act).apply { text = "›"; textSize = 15f; setTextColor(Ui.MUTED); setPadding(px(6f), 0, px(6f), 0) })
            val tv = TextView(act).apply {
                text = label; textSize = 15f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setTextColor(if (bold) Ui.TEXT else Ui.TEXT2)
                if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(px(6f), px(10f), px(6f), px(10f))
                if (go != null) { background = act.getDrawable(R.drawable.bar_button); setOnClickListener { go() } }
            }
            if (drop != null) attachDropTarget(tv, drop, restBg = act.getDrawable(R.drawable.bar_button)?.mutate(), cornerDp = 8f)
            crumbs.addView(tv)
        }
        when (val l = loc) {
            is Loc.Home -> crumb(L.t("Bibliothek"), true, null, null)
            is Loc.Folder -> {
                crumb(L.t("Bibliothek"), false, null) { go(Loc.Home) }
                l.path.forEachIndexed { i, (id, name) ->
                    crumb(name, false, DropTarget.SafTarget(l.tree, id, name)) { go(Loc.Folder(l.tree, id, name, l.path.take(i))) }
                }
                crumb(l.name, true, null, null)
            }
            is Loc.Cloud -> {
                crumb(L.t("Bibliothek"), false, null) { go(Loc.Home) }
                val root = Nextcloud.folder(act, l.acc)
                val accName = Nextcloud.accountName(act, l.acc)
                crumb(accName, l.folder == root, if (l.folder != root) DropTarget.CloudTarget(l.acc, root, accName) else null) { go(Loc.Cloud(l.acc, root)) }
                val rel = l.folder.removePrefix(root).trim('/').split('/').filter { it.isNotEmpty() }
                rel.forEachIndexed { i, n ->
                    val p = root.trimEnd('/') + "/" + rel.take(i + 1).joinToString("/")
                    val isLast = i == rel.size - 1
                    crumb(n, isLast, if (!isLast) DropTarget.CloudTarget(l.acc, p, n) else null) { go(Loc.Cloud(l.acc, p)) }
                }
            }
        }
        row.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(crumbs) },
            if (narrow) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -2, 1f))
        val rightBox = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (loc is Loc.Folder || loc is Loc.Cloud) {
            // ein „+“: neuer Ordner oder neue PDF – beides genau hier
            val newBtn = ImageView(act).apply {
                setImageResource(R.drawable.ic_add); imageTintList = ColorStateList.valueOf(Ui.ACCENT)
                setPadding(px(10f), px(10f), px(10f), px(10f)); contentDescription = L.t("Neu hier"); tooltipText = L.t("Neu hier")
                background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 10 * d; setStroke(px(1f), Ui.LINE) }
                foreground = act.getDrawable(R.drawable.bar_button)
                setOnClickListener { newHereMenu() }
            }
            rightBox.addView(newBtn, LinearLayout.LayoutParams(px(44f), px(44f)).apply { marginEnd = px(8f) })
        }
        val sortBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        // Pfeil zeigt die Richtung; dieselbe Wahl nochmal antippen dreht sie um
        val arrows = listOf(L.t("Geöffnet"), L.t("Geändert"), L.t("Name")).mapIndexed { i, l ->
            if (i != sort) l else l + if ((i == 2) != sortRev) " ↑" else " ↓"
        }
        ui.segmented(sortBox, arrows, sort) { i -> if (i == sort) sortRev = !sortRev else { sort = i; sortRev = false }; rerender() }
        rightBox.addView(sortBox, LinearLayout.LayoutParams(if (narrow) 0 else px(290f), -2, if (narrow) 1f else 0f))
        row.addView(rightBox, if (narrow) LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f) } else LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(12f) })
        content.addView(row)
    }

    private fun section(t: String) = content.addView(TextView(act).apply {
        text = t; textSize = 13f; setTextColor(Ui.MUTED); setPadding(px(4f), px(20f), 0, px(8f))
    })

    private fun showItems(items: List<Item>) {
        if (listMode) {
            for (it in items) content.addView(listRowView(it))
        } else {
            grid(items)
        }
    }

    private fun showNewFolderOption() {
        val it = Item(L.t("Neuer Ordner"), false, 0, null, null, null, onClick = { newFolderDialog() }, onMore = null)
        if (listMode) {
            content.addView(listRowView(it, isPlus = true))
        } else {
            grid(listOf(it), addTile = true)
        }
    }

    /** Im Editor offene Tabs als schmale Chip-Zeile ganz oben – nur, wenn es welche gibt (kein weiterer Knopf in der Kopfleiste). */
    private fun openTabsRow() {
        val shas = runCatching {
            org.json.JSONArray(act.getSharedPreferences("editor", android.content.Context.MODE_PRIVATE).getString("tabs", "[]"))
                .let { a -> (0 until a.length()).map { a.getString(it) } }
        }.getOrDefault(emptyList())
        val tabs = shas.mapNotNull { store.recent(it) }
        if (tabs.isEmpty()) return
        section(if (tabs.size == 1) L.t("Offener Tab") else L.t("Offene Tabs ({0})", tabs.size))
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(2f), 0, px(6f)) }
        for (r in tabs) row.addView(TextView(act).apply {
            text = r.name.removeSuffix(".pdf"); textSize = 14f; setTextColor(Ui.TEXT); maxLines = 1
            ellipsize = TextUtils.TruncateAt.END; maxWidth = px(260f)
            background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 18 * d; setStroke(px(1f), Ui.LINE) }
            setPadding(px(14f), px(8f), px(14f), px(8f))
            setOnClickListener { openRecent(r) }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8f) })
        content.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(row) })
    }

    private fun home(l: Listing) {
        if (filter.isEmpty()) openTabsRow()
        if (listMode) {
            val pinned = pins()
            val pinItems = pinned.mapNotNull { sha -> l.recents.firstOrNull { it.sha == sha } }
            if (pinItems.isNotEmpty()) { section(L.t("Angeheftet")); for (it in pinItems) content.addView(listRowView(it)) }
            val rest = l.recents.filter { it.sha == null || it.sha !in pinned }
            if (rest.isNotEmpty()) {
                section(L.t("Zuletzt geöffnet"))
                for (it in sorted(rest)) content.addView(listRowView(it))
            }
            section(L.t("Ordner"))
            for (it in sorted(l.items)) content.addView(listRowView(it))
            content.addView(listRowView(Item(L.t("Ordner verknüpfen"), false, 0, null, null, null, onClick = addFolder, onMore = null, listMeta = L.t("Gerät oder Cloud-App")), isPlus = true))
            return
        }
        fun tileRow(title: String, list: List<Item>) {
            section(title)
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            val w = tileWidth()
            for (it in list) row.addView(tile(it, w, compact = false), LinearLayout.LayoutParams(w, -2).apply { marginEnd = px(12f) })
            content.addView(HorizontalScrollView(act).apply {
                isHorizontalScrollBarEnabled = false; addView(row)
                // neu aufgebaut (Mehrfachauswahl, Speicherstand): an derselben Stelle weiter, erst nach dem Messen setzbar
                val at = rowX[title] ?: 0
                addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                        removeOnLayoutChangeListener(this); scrollTo(at, 0)
                        setOnScrollChangeListener { _, x, _, _, _ -> rowX[title] = x }
                    }
                })
            })
        }
        val pinned = pins()
        val pinItems = pinned.mapNotNull { sha -> l.recents.firstOrNull { it.sha == sha } }
        val rest = l.recents.filter { it.sha == null || it.sha !in pinned }
        if (pinItems.isNotEmpty()) tileRow(L.t("Angeheftet"), pinItems)
        if (rest.isNotEmpty()) tileRow(L.t("Zuletzt geöffnet"), sorted(rest))
        section(L.t("Ordner"))
        grid(sorted(l.items) + Item(L.t("Ordner verknüpfen"), false, 0, null, null, null, onClick = addFolder, onMore = null), addTile = true)
    }

    // Ordner immer zuerst; Geöffnet (zuletzt geöffnet) / Geändert (Notizen oder Datei) neueste zuerst, Name A–Z – „umgedreht“ jeweils andersherum
    private fun sorted(items: List<Item>): List<Item> {
        val cmp: Comparator<Item> = when (sort) {
            0 -> compareByDescending { it.time }
            1 -> compareByDescending { it.modified }
            else -> compareBy { it.name.lowercase() }
        }
        return items.sortedWith(compareBy<Item> { !it.dir }.then(if (sortRev) cmp.reversed() else cmp))
    }

    private fun columns() = max(2, (width - content.paddingLeft - content.paddingRight + px(12f)) / px(184f))
    private fun tileWidth(): Int { val n = columns(); return (width - content.paddingLeft - content.paddingRight - px(12f) * (n - 1)) / n }

    private fun grid(items: List<Item>, addTile: Boolean = false) {
        val n = columns(); val w = tileWidth()
        fun isPlus(it: Item) = addTile && it.colorKey == null && it.onMore == null && !it.dir && it.thumb == null
        items.chunked(n).forEach { chunk ->
            // Reihe nur aus Ordnern: flache Kacheln, Namen gleich darunter
            val compact = chunk.all { it.dir || isPlus(it) }
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            chunk.forEachIndexed { i, it ->
                row.addView(if (isPlus(it)) addTileView(it, w, compact) else tile(it, w, compact),
                    LinearLayout.LayoutParams(w, -2).apply { if (i < n - 1) marginEnd = px(12f) })
            }
            content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(if (compact) 8f else 16f) })
        }
    }

    // =====================================================================
    // Kacheln
    // =====================================================================

    private fun tileHeight(w: Int, compact: Boolean) = (w * 1.3f * (if (compact) 0.6f else 1f)).toInt()

    private fun listRowView(it: Item, isPlus: Boolean = false): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(64f)
            setPadding(px(8f), px(10f), px(4f), px(10f))
            background = act.getDrawable(R.drawable.bar_button)
            setOnClickListener { _ -> it.onClick() }
        }
        attachTileDrag(row, it)
        if (it.drop != null) attachDropTarget(row, it.drop, restBg = act.getDrawable(R.drawable.bar_button)?.mutate(), cornerDp = 10f)
        val iconView = ImageView(act).apply {
            val res = when {
                isPlus -> R.drawable.ic_add
                it.dir -> R.drawable.ic_folder
                else -> R.drawable.ic_file
            }
            setImageResource(res)
            imageTintList = ColorStateList.valueOf(if (it.dir && it.colorKey != null) folderColor(it.colorKey) else Ui.TEXT2)
            if (it.dim) alpha = 0.45f
            setPadding(px(10f), px(10f), px(10f), px(10f))
            background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE) }
        }
        row.addView(iconView, LinearLayout.LayoutParams(px(40f), px(40f)))
        val metaText: CharSequence? = it.sub ?: it.listMeta ?: if (it.time > 0) relTime(it.time) else null
        row.addView(LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(16f), 0, px(8f), 0)
            addView(TextView(act).apply {
                text = it.name; textSize = 15f; setTextColor(Ui.TEXT); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
            })
            if (!metaText.isNullOrEmpty()) addView(TextView(act).apply {
                text = metaText; textSize = 13f; setTextColor(if (it.sub != null) Ui.WARN else Ui.MUTED); maxLines = 1; setPadding(0, px(2f), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (it.onMore != null) row.addView(ImageView(act).apply {
            setImageResource(R.drawable.ic_more); imageTintList = ColorStateList.valueOf(Ui.MUTED)
            setPadding(px(12f), px(12f), px(12f), px(12f))
            background = act.getDrawable(R.drawable.bar_button); contentDescription = L.t("Mehr")
            setOnClickListener { _ -> it.onMore.invoke() }
        }, LinearLayout.LayoutParams(px(44f), px(44f)))
        return row
    }

    private fun attachTileDrag(v: View, it: Item) {
        if (it.drag != null) {
            v.setOnLongClickListener { view ->
                val st = DragState(it.drag, view, it.onMore)
                view.startDragAndDrop(android.content.ClipData.newPlainText("pdf", it.name), View.DragShadowBuilder(view), st, 0)
                view.alpha = 0.35f
                true
            }
            v.setOnDragListener { view, ev ->
                val st = ev.localState as? DragState ?: return@setOnDragListener false
                if (st.srcView === view) {
                    when (ev.action) {
                        android.view.DragEvent.ACTION_DRAG_EXITED -> st.moved = true
                        android.view.DragEvent.ACTION_DROP -> return@setOnDragListener false
                        android.view.DragEvent.ACTION_DRAG_ENDED -> {
                            view.alpha = 1f
                            if (!ev.result && !st.moved) st.onHoldMenu?.invoke()
                        }
                    }
                    true
                } else false
            }
        } else if (it.onMore != null) {
            v.setOnLongClickListener { _ -> it.onMore.invoke(); true }
        }
    }

    /** „+“ im Ordner: was soll hier neu entstehen? */
    private fun newHereMenu() {
        val here = when (val l = loc) {
            is Loc.Folder -> NewHere(l.tree, l.docId, null, null, l.name)
            is Loc.Cloud -> NewHere(null, null, l.acc, l.folder, l.folder.substringAfterLast('/').ifEmpty { Nextcloud.accountName(act, l.acc) })
            else -> return
        }
        ui.dialog(L.t("Neu in „{0}“", here.label)) { c, close ->
            ui.listRow(c, R.drawable.ic_folder, L.t("Ordner")) { close(); newFolderDialog() }
            ui.listRow(c, R.drawable.ic_file_add, L.t("Neue PDF"), L.t("Karo, Linien …")) { close(); newPdfHere(here, 1) }
            ui.listRow(c, R.drawable.ic_image, L.t("PDF aus Bild"), L.t("Galerie")) { close(); newPdfHere(here, 2) }
            ui.listRow(c, R.drawable.ic_camera, L.t("PDF aus Foto"), L.t("Kamera")) { close(); newPdfHere(here, 3) }
            ui.hint(c, L.t("Die neue PDF wird gleich hier gespeichert und bleibt mit diesem Ordner verbunden."))
        }
    }

    private fun newFolderDialog() {
        val cur = loc
        val sub = when (cur) {
            is Loc.Folder -> cur.name
            is Loc.Cloud -> cur.folder
            else -> return
        }
        ui.dialog(L.t("Neuer Ordner"), sub = sub) { c, close ->
            val f = ui.field(c, L.t("Name"), "")
            ui.okOnEnter(f, ui.button(c, L.t("Anlegen"), primary = true) {
                val raw = f.text.toString().trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
                if (raw.isEmpty()) return@button
                close()
                val pd = ui.busy(L.t("Erstelle Ordner …"))
                net.execute {
                    val r = runCatching {
                        when (cur) {
                            is Loc.Folder -> Folders.createFolder(act, cur.tree, cur.docId, raw)
                            is Loc.Cloud -> {
                                val cfg = Nextcloud.config(act, cur.acc) ?: error(L.t("WebDAV nicht angemeldet"))
                                Nextcloud.makeFolder(cfg, cur.folder.trimEnd('/') + "/" + raw)
                            }
                            else -> Unit
                        }
                    }
                    main.post {
                        if (dead()) return@post
                        pd.dismiss()
                        r.onSuccess {
                            listings.remove(key(cur))
                            build()
                        }.onFailure { x ->
                            android.widget.Toast.makeText(act, x.deutsch(), android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
            })
        }
    }

    /** Kachel samt Beschriftung: Auch ein Tipp auf den Namen öffnet (die Tab-Taste hält weiter nur an der Vorschau). */
    private fun tileBox(it: Item) = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL; setOnClickListener { _ -> it.onClick() }; isFocusable = false
    }

    private fun tile(it: Item, w: Int, compact: Boolean): View {
        val h = tileHeight(w, compact)
        val box = tileBox(it)
        val preview = FrameLayout(act).apply {
            background = act.getDrawable(R.drawable.bar_button)
            setOnClickListener { _ -> it.onClick() }
        }
        attachTileDrag(preview, it)
        if (it.drop != null) attachDropTarget(preview, it.drop, restBg = act.getDrawable(R.drawable.bar_button)?.mutate(), cornerDp = 12f)
        if (it.dir) {
            val fh = min((w * 0.66f).toInt(), (h * 0.86f).toInt())
            preview.addView(FolderView(act, folderColor(it.colorKey), cloud = it.colorKey.let { k -> k == "nc:" || k != null && k.startsWith("nc@") && k.endsWith(":") }).apply { if (it.dim) alpha = 0.45f },
                FrameLayout.LayoutParams((w * 0.86f).toInt(), fh, Gravity.CENTER))
        } else {
            val iv = ImageView(act).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageResource(R.drawable.ic_file); imageTintList = ColorStateList.valueOf(Ui.MUTED)
                setPadding(w / 3, h / 3, w / 3, h / 3)
            }
            preview.addView(iv, FrameLayout.LayoutParams(-1, -1).apply { setMargins(px(6f), px(6f), px(6f), px(6f)) })
            if (it.thumbKey != null && it.thumb != null) loadThumb(it.thumbKey, it.thumb, iv)
            statusOverlay(preview, it)
        }
        box.addView(preview, LinearLayout.LayoutParams(-1, h))
        // feste Zeilenhöhe: Namen stehen gleich hoch, ob mit „⋮“ oder ohne
        val titleRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(40f) }
        titleRow.addView(TextView(act).apply {
            text = it.name; textSize = 14f; setTextColor(Ui.TEXT); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
            gravity = Gravity.CENTER; setPadding(px(if (it.onMore != null) 28f else 4f), 0, px(4f), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (it.onMore != null) titleRow.addView(ImageView(act).apply {
            setImageResource(R.drawable.ic_more); imageTintList = ColorStateList.valueOf(Ui.MUTED)
            rotation = 90f; setPadding(px(6f), px(6f), px(6f), px(6f))
            background = act.getDrawable(R.drawable.bar_button); contentDescription = L.t("Mehr")
            setOnClickListener { _ -> it.onMore.invoke() }
        }, LinearLayout.LayoutParams(px(28f), px(32f)))
        box.addView(titleRow)
        if (it.sub != null) box.addView(TextView(act).apply {
            text = it.sub; textSize = 12f; setTextColor(Ui.WARN); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2))
        else if (it.time > 0) box.addView(TextView(act).apply {
            text = relTime(it.time); textSize = 12f; setTextColor(Ui.MUTED); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2))
        return box
    }

    /** Unten auf der Vorschau: Speicherstand-Punkt, Ort-Symbol und „S. 12/40“; oben links die Stecknadel. */
    private fun statusOverlay(preview: FrameLayout, it: Item) {
        val st = it.status
        val glass = (Ui.BG and 0x00FFFFFF) or (0xE0 shl 24)
        if (st != null && (st.place != null || st.page != null || st.dot != null)) preview.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(7f), px(3f), px(8f), px(3f))
            background = GradientDrawable().apply { setColor(glass); cornerRadius = 10 * d }
            // gleicher Punkt wie „● gespeichert“ in der Listenansicht
            if (st.dot != null) addView(View(act).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(st.dot) }
                contentDescription = st.dotName
            }, LinearLayout.LayoutParams(px(8f), px(8f)).apply { marginEnd = px(if (st.place != null || st.page != null) 6f else 0f) })
            if (st.place != null) addView(ImageView(act).apply {
                setImageResource(st.place); imageTintList = ColorStateList.valueOf(Ui.TEXT2); contentDescription = st.placeName
            }, LinearLayout.LayoutParams(px(14f), px(14f)))
            if (st.page != null) addView(TextView(act).apply {
                text = st.page; textSize = 11f; setTextColor(Ui.TEXT2); setPadding(px(if (st.place != null) 5f else 0f), 0, 0, 0)
            })
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(px(10f), 0, 0, px(10f)) })
        if (it.sha != null && isPinned(it.sha)) preview.addView(ImageView(act).apply {
            setImageResource(R.drawable.ic_pin); imageTintList = ColorStateList.valueOf(Ui.ACCENT)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(glass) }
            setPadding(px(4f), px(4f), px(4f), px(4f))
        }, FrameLayout.LayoutParams(px(24f), px(24f), Gravity.TOP or Gravity.START).apply { setMargins(px(8f), px(8f), 0, 0) })
    }

    /** „Ordner verknüpfen“ als gestrichelte Kachel mit Plus. */
    private fun addTileView(it: Item, w: Int, compact: Boolean): View {
        val h = tileHeight(w, compact)
        val box = tileBox(it)
        // gestrichelter Umriss in Ordnergröße, mittig wie die Ordnersymbole
        val preview = FrameLayout(act).apply {
            addView(FrameLayout(act).apply {
                background = GradientDrawable().apply { cornerRadius = 12 * d; setStroke(px(1.5f), Ui.LINE_STRONG, 8 * d, 6 * d) }
                foreground = act.getDrawable(R.drawable.bar_button)
                setOnClickListener { _ -> it.onClick() }
                addView(ImageView(act).apply { setImageResource(R.drawable.ic_add); imageTintList = ColorStateList.valueOf(Ui.TEXT2) },
                    FrameLayout.LayoutParams(px(32f), px(32f), Gravity.CENTER))
            }, FrameLayout.LayoutParams((w * 0.86f).toInt(), min((w * 0.66f).toInt(), (h * 0.86f).toInt()), Gravity.CENTER))
        }
        box.addView(preview, LinearLayout.LayoutParams(-1, h))
        box.addView(TextView(act).apply { text = it.name; textSize = 14f; setTextColor(Ui.TEXT2); gravity = Gravity.CENTER; minHeight = px(40f) })
        return box
    }

    /** Läuft im Hintergrund (liest den Notiz-Stand). */
    private fun recentItem(r: Store.Recent): Item {
        val pick = picking
        val on = pick?.contains(r.sha) == true
        return Item(r.name.removeSuffix(".pdf"), false, r.opened, null,
            ownKey(r.sha), { renderRecent(r.sha) },
            onClick = { if (picking != null) togglePick(r.sha) else openRecent(r) }, onMore = { recentMenu(r) },
            drag = if (pick != null) null else DragPdf.RecentPdf(r), listMeta = recentMeta(r),
            sub = if (on) L.t("✓ ausgewählt") else null, dim = pick != null && !on,
            status = runCatching { recentStatus(r) }.getOrNull(), sha = r.sha, recent = r,
            modified = maxOf(store.inkSavedAt(r.sha), store.pdfFile(r.sha).lastModified()))
    }

    // ---- Mehrfachauswahl (Bibliothek aufräumen) ----

    /** Ausgewählte Dokumente (SHA); null = keine Auswahl aktiv. */
    private var picking: LinkedHashSet<String>? = null
    /** Rollstand der waagerechten Kachelreihen (nach dem Öffnen eines Dokuments wieder am Anfang). */
    private val rowX = HashMap<String, Int>()
    /** Vom Aufrufer gesetzt: ausgewählte Dokumente aus der Liste entfernen (fragt selbst nach). */
    var onRemoveMany: ((List<String>) -> Unit)? = null

    fun startPicking(first: String) { picking = linkedSetOf(first); build() }
    fun stopPicking() { if (picking != null) { picking = null; build() } }

    private fun togglePick(sha: String) {
        val p = picking ?: return
        if (!p.remove(sha)) p.add(sha)
        build()
    }

    private fun pickBar() {
        val p = picking ?: return
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(4f), px(8f), 0, px(4f)) }
        row.addView(TextView(act).apply {
            text = if (p.size == 1) L.t("1 ausgewählt") else L.t("{0} ausgewählt", p.size); textSize = 15f; setTextColor(Ui.TEXT)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        fun act(label: String, color: Int, f: () -> Unit) = row.addView(TextView(act).apply {
            text = label; textSize = 14f; setTextColor(color); paint.isFakeBoldText = true
            setPadding(px(12f), px(8f), px(12f), px(8f)); setOnClickListener { f() }
        })
        act(L.t("Alle"), Ui.ACCENT) {
            // nur was gerade zu sehen ist: bei Suchfilter zählen verdeckte Dokumente nicht mit
            // (Dateinamen-Treffer bzw. Text-Treffer je nach Suchbereich, bei „Alles“ beides)
            val all = if (filter.isEmpty()) store.recents() else store.recents().filter { r ->
                (searchIn != 2 && matchName(r.name.removeSuffix(".pdf"))) || (searchIn != 1 && r.sha in contentHits)
            }
            picking = LinkedHashSet(all.map { it.sha }); build()
        }
        act(L.t("Abbrechen"), Ui.TEXT2) { stopPicking() }
        // Entfernen zuletzt (ganz außen) und rot
        act(L.t("Aus der Liste entfernen"), Ui.NEGATIVE) { if (p.isNotEmpty()) onRemoveMany?.invoke(p.toList()) }
        content.addView(row)
    }

    private fun folderItem(l: Loc.Folder, e: Folders.Entry): Item {
        return if (e.dir) Item(e.name, true, e.modified, "t:${l.tree}#${e.docId}", null, null,
            onClick = { go(Loc.Folder(l.tree, e.docId, e.name, l.path + (l.docId to l.name))) },
            onMore = {
                val du = Folders.docUri(l.tree, e.docId)
                // Einträge der Dokumente darin mitnehmen (Android trennt Ordner in der Adresse mit „%2F“)
                folderMenu(e.name, "t:${l.tree}#${e.docId}", null,
                    rename = { n ->
                        val nu = Folders.rename(act, du, n)
                        store.movedFolder(du.toString(), nu.toString(), "%2F")
                        moveColor("t:${l.tree}#${e.docId}", "t:${l.tree}#${android.provider.DocumentsContract.getDocumentId(nu)}")
                    },
                    delete = { Folders.delete(act, du); store.movedFolder(du.toString(), null, "%2F") },
                    inside = store.recents().count { it.exportUri?.startsWith("$du%2F") == true })
            },
            drop = DropTarget.SafTarget(l.tree, e.docId, e.name), listMeta = L.t("Ordner"))
        else {
            val u = Folders.docUri(l.tree, e.docId)
            // Datei-App liefert evtl. selbst ein Vorschaubild (Nextcloud-App: ohne die ganze PDF zu laden)
            Item(e.name.removeSuffix(".pdf"), false, e.modified, null, "f2_${u.toString().hashCode()}_${e.modified}_${e.size}",
                {
                    // schon in der App: eigenes Bild samt Notizen; sonst das der Datei-App – außer es ist quadratisch
                    // beschnitten (Nextcloud liefert quadratische Ausschnitte, die Seite wäre abgeschnitten)
                    val known = store.recents().firstOrNull { r -> r.uri == u.toString() || r.exportUri == u.toString() }
                    known?.let { renderRecent(it.sha) }
                        ?: Folders.thumbnail(act, u, THUMB_W.toInt(), (THUMB_W * 1.4f).toInt())?.takeIf { b -> b.width.toFloat() / b.height !in 0.9f..1.1f }
                        ?: renderUri(u)
                },
                onClick = { openFolderPdf(u) }, onMore = { safFileMenu(u, e.name, l.tree, l.docId, l.path, e.docId) { build() } },
                drag = DragPdf.FolderPdf(l.tree, l.docId, e.docId, e.name, u),
                listMeta = if (e.size > 0) "${e.size / 1024} kB" else null)
        }
    }

    /** Läuft im Hintergrund; [sha] = eigene Kopie dieser Datei, falls schon einmal geöffnet. */
    private fun cloudItem(c: Nextcloud.Config, e: Nextcloud.Entry, sha: String?, offline: Boolean = false): Item {
        val t = Nextcloud.modifiedMillis(e)
        val curLoc = loc as? Loc.Cloud
        val curFolder = curLoc?.folder ?: Nextcloud.folder(act, c.acc)
        return if (e.dir) Item(e.name, true, t, ncKey(c.acc) + e.path, null, null,
            onClick = { go(Loc.Cloud(c.acc, e.path)) }, onMore = {
                folderMenu(e.name, ncKey(c.acc) + e.path, null,
                    // Verknüpfungen und Einträge der Dokumente darin mitnehmen (sonst schlüge ihr nächstes Speichern fehl)
                    rename = { n ->
                        val to = e.path.substringBeforeLast('/', "") + "/" + n
                        Nextcloud.moveLinked(act, c, e.path, to)
                        store.movedFolder(Nextcloud.recentUri(c.acc, e.path), Nextcloud.recentUri(c.acc, to))
                        moveColor(ncKey(c.acc) + e.path, ncKey(c.acc) + to)
                    },
                    delete = { Nextcloud.delete(c, e.path); Nextcloud.deleted(act, e.path, c.acc) },
                    inside = Nextcloud.linkedShas(act).count { s -> Nextcloud.link(act, s)?.let { it.acc == c.acc && it.path.startsWith(e.path.trimEnd('/') + "/") } == true })
            },
            drop = DropTarget.CloudTarget(c.acc, e.path, e.name), listMeta = L.t("Ordner"))
        else {
            val more = { cloudFileMenu(c, e, curFolder) { build() } }
            val drag = DragPdf.CloudPdf(c, e, curFolder)
            val lm = if (e.size > 0) "${e.size / 1024} kB" else null
            // schon einmal geöffnet: Vorschau aus der eigenen Kopie (mit Notizen), sonst vom Server
            // offline zusätzlich über den Namen: z. B. über die Nextcloud-App geöffnet, also nicht mit diesem Pfad verknüpft
            val own = sha?.takeIf { store.pdfFile(it).exists() } ?: if (!offline) null else
                store.recents().filter { r ->
                    // offline über den Namen suchen (z. B. über die Nextcloud-App geöffnet, also anderer Pfad) – aber nur,
                    // wenn nichts dagegen spricht: keine Verknüpfung zu einer anderen Datei und nur ein Dokument dieses Namens.
                    // Sonst öffnete ein Tipp auf die Cloud-Kachel womöglich ein anderes Dokument gleichen Namens.
                    r.name.removeSuffix(".pdf") == e.name.removeSuffix(".pdf") && store.pdfFile(r.sha).exists() &&
                        Nextcloud.link(act, r.sha)?.let { l -> l.acc == c.acc && Nextcloud.normFolder(l.dir) == Nextcloud.normFolder(e.path.substringBeforeLast('/', "")) } != false
                }.singleOrNull()?.sha
            // ohne Netz: die eigene Kopie öffnen (Notizen gleichen sich später ab)
            fun openOwn(o: String) { if (!offline && OfflineSync.online(act)) openCloudPdf(c, e) else store.recent(o)?.let(openRecent) ?: openCloudPdf(c, e) }
            if (own != null) Item(e.name.removeSuffix(".pdf"), false, t, null, ownKey(own),
                { renderRecent(own) }, onClick = { openOwn(own) }, onMore = more, drag = drag, listMeta = lm)
            else Item(e.name.removeSuffix(".pdf"), false, t, null, "n_${e.path.hashCode()}_${e.etag}",
                { if (offline) null else Nextcloud.preview(c, e.path, 300, 400)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } },
                onClick = {
                    if (offline && !OfflineSync.online(act)) android.widget.Toast.makeText(act, L.t("Offline – diese PDF ist noch nicht in der App"), android.widget.Toast.LENGTH_LONG).show()
                    else openCloudPdf(c, e)
                }, onMore = more, drag = drag, listMeta = lm, dim = offline, sub = if (offline) L.t("noch nicht in der App") else null)
        }
    }

    private fun canDrop(pdf: DragPdf, target: DropTarget): Boolean = when (pdf) {
        is DragPdf.RecentPdf -> when (target) {
            is DropTarget.SafTarget -> true
            is DropTarget.CloudTarget -> Nextcloud.link(act, pdf.r.sha) == null
        }
        is DragPdf.FolderPdf -> target is DropTarget.SafTarget && !(pdf.tree == target.tree && pdf.srcParentId == target.docId)
        is DragPdf.CloudPdf -> target is DropTarget.CloudTarget && pdf.config.acc == target.acc &&
            Nextcloud.normFolder(pdf.srcFolder) != Nextcloud.normFolder(target.folder)
    }

    private fun attachDropTarget(v: View, target: DropTarget, restBg: android.graphics.drawable.Drawable?, cornerDp: Float) {
        v.setOnDragListener { view, ev ->
            val st = ev.localState as? DragState ?: return@setOnDragListener false
            if (!canDrop(st.pdf, target)) return@setOnDragListener false
            when (ev.action) {
                android.view.DragEvent.ACTION_DRAG_STARTED -> {
                    view.background = GradientDrawable().apply {
                        cornerRadius = cornerDp * d; setColor(0)
                        setStroke(px(1.5f), Ui.LINE_STRONG, 6 * d, 4 * d)
                    }
                    true
                }
                android.view.DragEvent.ACTION_DRAG_ENTERED -> {
                    st.moved = true
                    view.background = GradientDrawable().apply {
                        cornerRadius = cornerDp * d
                        setColor((Ui.ACCENT and 0xFFFFFF) or 0x1F000000)
                        setStroke(px(2f), Ui.ACCENT)
                    }
                    true
                }
                android.view.DragEvent.ACTION_DRAG_EXITED -> {
                    view.background = GradientDrawable().apply {
                        cornerRadius = cornerDp * d; setColor(0)
                        setStroke(px(1.5f), Ui.LINE_STRONG, 6 * d, 4 * d)
                    }
                    true
                }
                android.view.DragEvent.ACTION_DROP -> {
                    st.moved = true
                    view.background = restBg
                    performDrop(st.pdf, target)
                    true
                }
                android.view.DragEvent.ACTION_DRAG_ENDED -> {
                    view.background = restBg
                    if (st.srcView.alpha < 1f) st.srcView.alpha = 1f
                    true
                }
                else -> true
            }
        }
    }

    private fun performDrop(pdf: DragPdf, target: DropTarget) {
        if (pdf is DragPdf.RecentPdf) {
            askRecentToFolder(pdf.r, target)
            return
        }
        val pd = ui.busy(L.t("Verschiebe …"))
        net.execute {
            val r = runCatching {
                when (pdf) {
                    is DragPdf.FolderPdf -> {
                        val t = target as DropTarget.SafTarget
                        val nu = if (pdf.tree == t.tree) Folders.move(act, pdf.tree, pdf.docId, pdf.srcParentId, t.docId, pdf.name)
                        else Folders.moveBetweenTrees(act, pdf.uri, pdf.name, t.tree, t.docId)
                        store.moved(pdf.uri.toString(), nu.toString(), pdf.name, pdf.name)
                        listings.remove("t:${t.tree}#${t.docId}")
                        L.t("Nach „{0}“ verschoben", t.label)
                    }
                    is DragPdf.CloudPdf -> {
                        val t = target as DropTarget.CloudTarget
                        val to = t.folder.trimEnd('/') + "/" + pdf.entry.name
                        Nextcloud.moveLinked(act, pdf.config, pdf.entry.path, to)
                        store.moved(Nextcloud.recentUri(pdf.config.acc, pdf.entry.path),
                            Nextcloud.recentUri(pdf.config.acc, to), pdf.entry.name, pdf.entry.name)
                        listings.remove(ncKey(t.acc) + t.folder)
                        L.t("Nach „{0}“ verschoben", t.label)
                    }
                    is DragPdf.RecentPdf -> ""
                }
            }
            main.post {
                if (dead()) return@post
                pd.dismiss()
                r.onSuccess { msg ->
                    android.widget.Toast.makeText(act, msg, android.widget.Toast.LENGTH_SHORT).show()
                    build()
                }.onFailure { x ->
                    android.widget.Toast.makeText(act, L.t("Fehlgeschlagen: {0}", x.deutsch()), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun askRecentToFolder(r: Store.Recent, target: DropTarget) {
        val label = when (target) {
            is DropTarget.SafTarget -> target.label
            is DropTarget.CloudTarget -> target.label
        }
        val nc = Nextcloud.link(act, r.sha)
        val canMove = when (target) {
            is DropTarget.SafTarget -> EntryFiles.canMove(act, r)
            is DropTarget.CloudTarget -> nc != null && nc.acc == target.acc && !Nextcloud.shared(act, r.sha, nc)
        }
        fun exec(move: Boolean) {
            val pd = ui.busy(if (move) L.t("Verschiebe …") else L.t("Kopiere …"))
            net.execute {
                val res = runCatching {
                    when (target) {
                        is DropTarget.SafTarget -> {
                            val warn = EntryFiles.toFolder(act, store, r, target.tree, target.docId, move)
                            listings.remove("t:${target.tree}#${target.docId}")
                            warn ?: if (move) L.t("Nach „{0}“ verschoben", target.label) else L.t("Nach „{0}“ kopiert", target.label)
                        }
                        is DropTarget.CloudTarget -> {
                            if (move && nc != null && nc.acc == target.acc) {
                                val cfg = Nextcloud.config(act, target.acc) ?: error(L.t("WebDAV nicht angemeldet"))
                                val curDir = nc.path.substringBeforeLast('/').ifEmpty { "/" }
                                if (Nextcloud.normFolder(curDir) == Nextcloud.normFolder(target.folder)) error(L.t("Liegt schon in „{0}“", target.label))
                                val to = target.folder.trimEnd('/') + "/" + nc.path.substringAfterLast('/')
                                Nextcloud.moveLinked(act, cfg, nc.path, to)
                                store.moved(Nextcloud.recentUri(target.acc, nc.path), Nextcloud.recentUri(target.acc, to), r.name, r.name)
                                listings.remove(ncKey(target.acc) + target.folder)
                                L.t("Nach „{0}“ verschoben", target.label)
                            } else {
                                Nextcloud.uploadNew(act, r.sha, store.pdfFile(r.sha), target.folder, if (r.name.endsWith(".pdf", true)) r.name else "${r.name}.pdf", target.acc)
                                listings.remove(ncKey(target.acc) + target.folder)
                                L.t("Nach „{0}“ kopiert", target.label)
                            }
                        }
                    }
                }
                main.post {
                    if (dead()) return@post
                    pd.dismiss()
                    res.onSuccess { msg ->
                        android.widget.Toast.makeText(act, msg, android.widget.Toast.LENGTH_SHORT).show()
                        build()
                    }.onFailure { x ->
                        android.widget.Toast.makeText(act, L.t("Fehlgeschlagen: {0}", x.deutsch()), android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        ui.dialog(r.name.removeSuffix(".pdf"), sub = L.t("Nach „{0}“", label), width = 360) { card, close ->
            if (canMove) {
                ui.button(card, L.t("Verschieben"), primary = true) { close(); exec(true) }
                ui.button(card, L.t("Kopieren")) { close(); exec(false) }
            } else {
                ui.hint(card, L.t("Die Originaldatei liegt nicht in einem verknüpften Ordner – es wird eine Kopie erstellt."))
                ui.button(card, L.t("Kopieren"), primary = true) { close(); exec(false) }
            }
        }
    }

    /** Schlüssel (Farbe, Ort) eines WebDAV-Kontos; das erste behält „nc:“ (bisherige Ordnerfarben bleiben). */
    private fun ncKey(acc: String) = if (acc.isEmpty()) "nc:" else "nc@$acc:"

    // ---- Ordnerfarben ----

    private fun folderColor(key: String?): Int =
        if (Ui.eink && !Ui.einkColor) 0xFF8C8C8C.toInt()   // E-Ink Schwarz-Weiß: Ordner grau
        else key?.let { prefs.getInt("color_$it", 0) }?.takeIf { it != 0 } ?: FOLDER_DEFAULT

    /** Umbenannter Ordner behält seine Farbe. */
    private fun moveColor(old: String, new: String) {
        val c = prefs.getInt("color_$old", 0)
        if (c != 0 && new != old) prefs.edit().remove("color_$old").putInt("color_$new", c).apply()
    }

    /**
     * „⋮“ an einem Ordner: Farbe; Unterordner auch umbenennen/löschen ([rename]/[delete] laufen im Hintergrund);
     * verknüpfte Ordner/Konten: aus der Bibliothek entfernen bzw. Zugang ändern ([remove]). [inside]: so viele Dokumente speichern dort.
     */
    private fun folderMenu(name: String, key: String, remove: (() -> Unit)?,
                           rename: ((String) -> Unit)? = null, delete: (() -> Unit)? = null, inside: Int = 0) {
        ui.dialog(name) { c, close ->
            val mono = Ui.eink && !Ui.einkColor   // ohne Farbe gibt es nichts zu wählen
            if (!mono) {
                // wie bei Stiften und Formen: Zeile „Farbe ●“, dahinter der Farbwähler (Hex, Ring, Vorgaben)
                ui.colorRow(c, folderColor(key), L.t("Farbe")) {
                    close()
                    var picked = folderColor(key)
                    ui.dialog(L.t("Ordnerfarbe"), sub = name) { cc, close2 ->
                        ui.colorPicker(cc, picked, FOLDER_COLORS) { picked = it or 0xFF000000.toInt() }
                        ui.button(cc, L.t("Übernehmen"), primary = true) { close2(); prefs.edit().putInt("color_$key", picked).apply(); rerender() }
                    }
                }
            }
            if (!mono && (rename != null || delete != null)) ui.divider(c)
            if (rename != null) ui.listRow(c, R.drawable.ic_text, L.t("Umbenennen")) {
                close()
                ui.dialog(L.t("Ordner umbenennen"), sub = name) { b, close2 ->
                    val f = ui.field(b, L.t("Name"), name)
                    ui.okOnEnter(f, ui.button(b, L.t("Umbenennen"), primary = true) {
                        val n = f.text.toString().trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
                        if (n.isEmpty() || n == name) { close2(); return@button }
                        close2(); folderWork(L.t("Benenne um …")) { rename(n) }
                    })
                }
            }
            if (delete != null) ui.listRow(c, R.drawable.ic_delete, L.t("Ordner löschen")) {
                close()
                ui.confirm(L.t("„{0}“ löschen?", name), L.t("Der Ordner wird samt Inhalt gelöscht. Das lässt sich nicht rückgängig machen.") + when (inside) {
                    0 -> ""
                    1 -> " " + L.t("1 Dokument deiner Bibliothek ist dort gespeichert.")
                    else -> " " + L.t("{0} Dokumente deiner Bibliothek sind dort gespeichert.", inside)
                }, L.t("Löschen"), danger = true) {
                    folderWork(L.t("Lösche …")) { delete() }
                }
            }
            if (remove != null) {
                ui.divider(c)
                if (key.startsWith("nc") && key.endsWith(":")) ui.listRow(c, R.drawable.ic_settings, L.t("Zugang ändern")) { close(); remove() }
                else ui.listRow(c, R.drawable.ic_delete, L.t("Aus der Bibliothek entfernen")) { close(); remove() }
            }
        }
    }

    /** Ordner-Aktion im Hintergrund, danach neu laden; Fehler als Meldung. */
    private fun folderWork(label: String, f: () -> Unit) {
        val pd = ui.busy(label)
        net.execute {
            val r = runCatching(f)
            main.post {
                if (dead()) return@post
                pd.dismiss()
                r.onFailure { android.widget.Toast.makeText(act, L.t("Fehlgeschlagen: {0}", it.deutsch()), android.widget.Toast.LENGTH_LONG).show() }
                listings.remove(key(loc)); build()
            }
        }
    }

    // =====================================================================
    // Vorschaubilder
    // =====================================================================

    private fun safeName(s: String) = s.replace(Regex("[^A-Za-z0-9_.-]"), "_")

    private fun loadThumb(key: String, make: () -> Bitmap?, into: ImageView) {
        into.tag = key
        fun show(b: Bitmap) {
            if (into.tag != key) return
            into.imageTintList = null; into.setPadding(0, 0, 0, 0); into.setImageBitmap(b)
            // E-Ink Schwarz-Weiß: Vorschau in Graustufen
            into.colorFilter = if (Ui.eink && !Ui.einkColor) android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) }) else null
            into.background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 4 * d }
        }
        mem.get(key)?.let { show(it); return }
        val g = gen
        thumbExec.execute {
            // Ansicht inzwischen gewechselt: Auftrag verwerfen
            if (g != gen) return@execute
            val f = File(thumbDir, safeName(key) + ".jpg")
            val b = (if (f.exists()) runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() ?: run { f.delete(); null } else null)
                ?: runCatching { make()?.also { bmp -> writeThumb(f, key, bmp) } }.getOrNull()
                ?: return@execute
            mem.put(key, b)
            main.post { if (!dead()) show(b) }
        }
    }

    /** Erst in .tmp, dann umbenennen; ältere Vorschauen derselben Datei (anderer Stand) löschen. */
    private fun writeThumb(f: File, key: String, bmp: Bitmap) {
        val tmp = File(thumbDir, f.name + ".tmp")
        runCatching {
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }.onFailure { tmp.delete() }
        val stem = safeName(key.split('_').take(2).joinToString("_") + "_")
        thumbDir.listFiles { _, n -> n.startsWith(stem) && n != f.name }?.forEach { it.delete() }
    }

    /** Schlüssel des Vorschaubilds eines eigenen Dokuments: neu bei jedem Notiz-Stand (und wenn sich ändert, wie es gezeichnet wird: die 2). */
    private fun ownKey(sha: String) = "r_${sha}_${store.inkSavedAt(sha)}_2"

    /** Erste Seite eines Dokuments aus der App, mit Rändern und Notizen. */
    private fun renderRecent(sha: String): Bitmap? {
        if (paused) return null
        return NotesThumb.render(store.shownPdf(sha), THUMB_W, File(act.filesDir, "img")) { pc -> store.loadInk(sha, pc) }
    }

    /** Erste Seite einer Datei im verknüpften Ordner. shortcut: ohne Anmerkungen (PdfRenderer lässt sie weg); Dokumente der Bibliothek zeigen dort ihr eigenes Bild mit Notizen. */
    private fun renderUri(u: Uri): Bitmap? {
        if (paused) return null
        val pfd = act.contentResolver.openFileDescriptor(u, "r") ?: return null
        pfd.use {
            PdfRenderer(it).use { r ->
                if (r.pageCount == 0) return null
                r.openPage(0).use { p ->
                    val s = THUMB_W / p.width
                    val bmp = Bitmap.createBitmap(THUMB_W.toInt(), max(1, (p.height * s).toInt()), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    p.render(bmp, null, Matrix().apply { setScale(s, s) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bmp
                }
            }
        }
    }

    /** Ordnersymbol: Reiter hinten, Körper vorne, frei einfärbbar; [cloud] = kleines Wolken-Zeichen. */
    private class FolderView(ctx: Context, color: Int, private val cloud: Boolean) : View(ctx) {
        private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = mix(color, Color.WHITE, 0.35f) }
        private val front = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        private val icon = ctx.getDrawable(R.drawable.ic_cloud)?.mutate()?.apply { setTint(mix(color, Color.BLACK, 0.45f)) }
        private val path = Path()
        private val rect = RectF()
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val r = h * 0.08f
            path.rewind()
            rect.set(0f, 0f, w * 0.42f, h * 0.3f)
            path.addRoundRect(rect, r, r, Path.Direction.CW)
            rect.set(0f, h * 0.1f, w, h * 0.9f)
            path.addRoundRect(rect, r, r, Path.Direction.CW)
            c.drawPath(path, back)
            rect.set(0f, h * 0.22f, w, h)
            c.drawRoundRect(rect, r, r, front)
            if (cloud) icon?.let { val s = (h * 0.36f).toInt(); it.setBounds(((w - s) / 2).toInt(), (h * 0.44f).toInt(), ((w + s) / 2).toInt(), (h * 0.44f).toInt() + s); it.draw(c) }
        }
        companion object {
            fun mix(a: Int, b: Int, t: Float) = Color.rgb(
                (Color.red(a) * (1 - t) + Color.red(b) * t).toInt(), (Color.green(a) * (1 - t) + Color.green(b) * t).toInt(),
                (Color.blue(a) * (1 - t) + Color.blue(b) * t).toInt())
        }
    }

    companion object {
        private const val THUMB_W = 300f
        private val dateFmt = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", L.locale)
        private val FOLDER_DEFAULT = 0xFF8AB4F8.toInt()
        private val FOLDER_COLORS = intArrayOf(0xFF8AB4F8.toInt(), 0xFF6F4A7E.toInt(), 0xFFF6C6E6.toInt(), 0xFF81C995.toInt(),
            0xFFFDD663.toInt(), 0xFFF28B82.toInt(), 0xFF9AA0A6.toInt())
    }
}
