package de.belm.pdfcanvas

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.format.DateUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.widget.ImageView
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/** Bibliothek: zuletzt geöffnete Skripte + „PDF öffnen“ + Nextcloud. */
class LibraryActivity : Activity() {

    private lateinit var store: Store
    private lateinit var list: ListView
    private lateinit var empty: View
    private lateinit var ui: PopupUi
    private lateinit var section: TextView
    private var emptyLink: Button? = null
    private var compactBar = false
    /** Abschnitt „Ordner“ unter der Liste (verknüpfte Ordner: Gerät oder Nextcloud-App). */
    private lateinit var folderBox: LinearLayout
    private var items: List<Store.Recent> = emptyList()
    /** Alle Dokumente; [items] ist der Teil, der zur Suche passt. */
    private var allItems: List<Store.Recent> = emptyList()
    private var folderRows: List<FolderRow> = emptyList()
    /** Konto, dessen Anmeldung verloren ging (null = keins). */
    private var cloudLost: String? = null
    /** Suche nach Namen (leer = alles). */
    private var query = ""
    private lateinit var searchBox: android.widget.EditText
    private lateinit var searchBtn: ImageView
    /** Kachel-Ansicht (optional, Umschalter oben). */
    private lateinit var grid: LibraryGrid
    private lateinit var viewToggle: ImageView
    private lateinit var themeBtn: ImageView
    private lateinit var toolsBtn: ImageView
    private val gridMode get() = getSharedPreferences("library", MODE_PRIVATE).getBoolean("grid", false)
    private val net = Executors.newSingleThreadExecutor()
    /** Liste auffrischen, Aufräumen – getrennt von Downloads, damit nichts aufeinander wartet. */
    private val bg = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    /** Im Hintergrund berechnet (Statuszeile je Eintrag, Ordner samt Namen). */
    private var metas: Map<String, CharSequence> = emptyMap()
    private class FolderRow(val uri: Uri, val name: String, val source: String, val lost: Boolean)
    private var refreshGen = 0
    /** Ordner, dessen Zugriff verloren ging und der gerade neu verknüpft wird. */
    private var relink: Uri? = null

    /** Activity weg → keine Dialoge/Views mehr anfassen (nach Hintergrundarbeit). */
    private fun dead() = isDestroyed || isFinishing

    override fun onCreate(savedInstanceState: Bundle?) {
        // Sprache vor allen Texten festlegen
        L.init(this)
        super.onCreate(savedInstanceState)
        applyOrientation(this)
        noFullscreenIme(this)
        CrashLog.install(this)
        Ui.load(this)
        savedInstanceState?.let { b ->
            @Suppress("DEPRECATION") val saved = b.getParcelableArrayList<Uri>("photos")
            saved?.let { photos.clear(); photos.addAll(it) }
            photoFile = b.getString("photoFile")?.let(::File)
            relink = b.getString("relink")?.let(Uri::parse)
            // Dateiauswahl war offen, als die Activity neu gebaut wurde: Auftrag wieder aufnehmen
            pendingTool = b.getString("pendingTool")?.let { n -> runCatching { PdfTool.valueOf(n) }.getOrNull() }
            pendingSave = b.getString("pendingSave")?.let(::File)
            b.getString("newLabel")?.let { l ->
                newTarget = NewHere(b.getString("newTree")?.let(Uri::parse), b.getString("newDocId"),
                    b.getString("newAcc"), b.getString("newFolder"), l)
            }
        }
        setContentView(R.layout.activity_library)
        L.tree(findViewById(android.R.id.content))
        fitSystemBars()
        store = Store(this)
        ui = PopupUi(this)
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        // erst zeigen, wenn die Hintergrund-Ladung wirklich nichts findet (kein Aufblitzen beim Start)
        empty.visibility = View.GONE
        for (id in intArrayOf(R.id.btnOpen, R.id.btnCloud, R.id.btnNew)) findViewById<Button>(id).let { b ->
            // Icons im Knopf auf 18 dp, wie überall
            val s = (18 * ui.d).toInt()
            b.compoundDrawablesRelative[0]?.let { it.setBounds(0, 0, s, s); b.setCompoundDrawablesRelative(it, null, null, null) }
        }
        // Kopfleiste aufgeräumt: ein Knopf „Öffnen ▾“ für Öffnen, Neu, WebDAV und PDF-Werkzeuge
        findViewById<Button>(R.id.btnOpen).setOnClickListener { v -> openMenu(v) }
        findViewById<Button>(R.id.emptyOpen).setOnClickListener { openPdf() }
        findViewById<Button>(R.id.btnCloud).setOnClickListener { nextcloud() }
        findViewById<Button>(R.id.btnNew).setOnClickListener { newMenu() }
        findViewById<Button>(R.id.emptyNew).setOnClickListener { notebookDialog() }
        section = TextView(this).apply {
            textSize = 13f; setTextColor(Ui.MUTED)
            setPadding((8 * ui.d).toInt(), (24 * ui.d).toInt(), 0, (8 * ui.d).toInt())
        }
        list.addHeaderView(section, null, false)
        folderBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addFooterView(folderBox, null, false)
        list.adapter = adapter
        // leerer Start: auch hier einen Ordner verknüpfen können
        (findViewById<Button>(R.id.emptyOpen).parent as LinearLayout).let { row ->
            emptyLink = Button(this, null, 0, R.style.LibButton).apply {
                text = L.t("Ordner verknüpfen"); setOnClickListener { addFolder() }
            }
            (row.parent as LinearLayout).addView(emptyLink, LinearLayout.LayoutParams(-2, (40 * ui.d).toInt()).apply { topMargin = (12 * ui.d).toInt() })
            // ohne Seitenleiste (leerer Start) auch hier WebDAV anbieten
            (row.parent as LinearLayout).addView(Button(this, null, 0, R.style.LibButton).apply {
                text = L.t("WebDAV verbinden"); setOnClickListener { setup(null, Nextcloud.newAccountId(this@LibraryActivity)) }
            }, LinearLayout.LayoutParams(-2, (40 * ui.d).toInt()).apply { topMargin = (8 * ui.d).toInt() })
        }
        // Inhalt auf großen Bildschirmen mittig und nicht breiter als 880 dp
        list.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) {
                val side = maxOf((16 * ui.d).toInt(), ((r - l) - (880 * ui.d).toInt()) / 2)
                v.setPadding(side, 0, side, (24 * ui.d).toInt())
            }
        }
        list.setOnItemClickListener { _, _, pos, _ ->
            val r = items.getOrNull(pos - list.headerViewsCount) ?: return@setOnItemClickListener
            openRecent(r)
        }
        grid = LibraryGrid(this, ui, store,
            openRecent = { openRecent(it) }, recentMenu = { rowMenu(it) },
            openFolderPdf = { u ->
                grid.pause()
                startActivity(Intent(this, EditorActivity::class.java).setData(u)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            },
            openCloudPdf = { c, e -> download(c, e) }, addFolder = { addFolder() },
            removeFolder = { f -> askRemoveFolder(f, Folders.name(this, f)) },
            relinkFolder = { f -> addFolder(f) },
            cloudSetup = { acc -> setup(Nextcloud.config(this, acc), acc) },
            safFileMenu = { u, name, tree, parentId, path, docId, done -> safFileMenu(u, name, tree, parentId, path, docId, done) },
            cloudFileMenu = { c, e, folder, done -> cloudFileMenu(c, e, folder, done) },
            recentMeta = { meta(it) }, recentStatus = { tileStatus(it) },
            newPdfHere = { here, kind ->
                newTarget = here
                when (kind) { 1 -> notebookDialog(); 2 -> pickImages(); else -> { photos.clear(); takePhoto() } }
            })
        grid.onRemoveMany = { askRemoveMany(it) }
        (list.parent as LinearLayout).addView(grid.panel, LinearLayout.LayoutParams(-1, -1))
        // Umschalter Liste / Kacheln oben rechts neben „Nextcloud“
        viewToggle = ImageView(this).apply {
            imageTintList = ColorStateList.valueOf(Ui.TEXT2)
            setPadding((10 * ui.d).toInt(), (10 * ui.d).toInt(), (10 * ui.d).toInt(), (10 * ui.d).toInt())
            background = getDrawable(R.drawable.bar_button)
            setOnClickListener {
                val next = !gridMode
                getSharedPreferences("library", MODE_PRIVATE).edit().putBoolean("grid", next).apply()
                viewToggle.setImageResource(if (next) R.drawable.ic_menu else R.drawable.ic_pages)
                viewToggle.contentDescription = if (next) L.t("Als Liste") else L.t("Als Kacheln")
                grid.listMode = !next
            }
        }
        findViewById<LinearLayout>(R.id.header).addView(viewToggle, 1,
            LinearLayout.LayoutParams((40 * ui.d).toInt(), (40 * ui.d).toInt()).apply { marginEnd = (8 * ui.d).toInt() })
        themeBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_settings); contentDescription = L.t("Einstellungen"); tooltipText = L.t("Einstellungen")
            imageTintList = ColorStateList.valueOf(Ui.TEXT2)
            setPadding((10 * ui.d).toInt(), (10 * ui.d).toInt(), (10 * ui.d).toInt(), (10 * ui.d).toInt())
            background = getDrawable(R.drawable.bar_button)
            setOnClickListener { showLibrarySettings(0) }
        }
        findViewById<LinearLayout>(R.id.header).addView(themeBtn, 2,
            LinearLayout.LayoutParams((40 * ui.d).toInt(), (40 * ui.d).toInt()).apply { marginEnd = (6 * ui.d).toInt() })
        // Suche: Lupe öffnet ein Feld anstelle des Titels
        val header = findViewById<LinearLayout>(R.id.header)
        searchBox = android.widget.EditText(this).apply {
            hint = L.t("Suchen"); isSingleLine = true; textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            ui.styleInput(this)
            setPadding((12 * ui.d).toInt(), 0, (12 * ui.d).toInt(), 0)
            visibility = View.GONE
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    query = s.toString().trim().replace(Regex("\\s+"), " ")
                    grid.filter = query
                }
            })
        }
        header.addView(searchBox, 1, LinearLayout.LayoutParams(0, (40 * ui.d).toInt(), 1f).apply { marginEnd = (8 * ui.d).toInt() })
        searchBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_search); contentDescription = L.t("Suchen"); tooltipText = L.t("Suchen")
            imageTintList = ColorStateList.valueOf(Ui.TEXT2)
            setPadding((10 * ui.d).toInt(), (10 * ui.d).toInt(), (10 * ui.d).toInt(), (10 * ui.d).toInt())
            background = getDrawable(R.drawable.bar_button)
            setOnClickListener { showSearch(searchBox.visibility != View.VISIBLE) }
        }
        header.addView(searchBtn, 3, LinearLayout.LayoutParams((40 * ui.d).toInt(), (40 * ui.d).toInt()).apply { marginEnd = (8 * ui.d).toInt() })
        // PDF-Werkzeuge: alles zum Bearbeiten ganzer PDFs an einer Stelle
        toolsBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_tools); contentDescription = L.t("PDF-Werkzeuge"); tooltipText = L.t("PDF-Werkzeuge")
            imageTintList = ColorStateList.valueOf(Ui.TEXT2)
            setPadding((10 * ui.d).toInt(), (10 * ui.d).toInt(), (10 * ui.d).toInt(), (10 * ui.d).toInt())
            background = getDrawable(R.drawable.bar_button)
            setOnClickListener { toolsMenu() }
        }
        header.addView(toolsBtn, 4, LinearLayout.LayoutParams((40 * ui.d).toInt(), (40 * ui.d).toInt()).apply { marginEnd = (8 * ui.d).toInt() })
        // PDF-Werkzeuge und WebDAV als eigene Symbole (WebDAV ohne Text); „Neu“ steckt im Menü „Öffnen ▾“
        findViewById<View>(R.id.btnNew).visibility = View.GONE
        compactHeader()
        applyTheme()
        list.setOnItemLongClickListener { _, _, pos, _ ->
            items.getOrNull(pos - list.headerViewsCount)?.let { rowMenu(it) }
            true
        }
        // verwaiste Dateien höchstens einmal am Tag aufräumen
        bg.execute { runCatching { store.cleanup() } }
        // ein abgebrochenes Überschreiben einer PDF zu Ende bringen (in der Warteschlange der Exporte)
        EditorActivity.sharedIo.execute { runCatching { PendingWrites.recover(applicationContext) } }
        registerBack()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelableArrayList("photos", ArrayList(photos))
        photoFile?.let { outState.putString("photoFile", it.path) }
        relink?.let { outState.putString("relink", it.toString()) }
        pendingTool?.let { outState.putString("pendingTool", it.name) }
        pendingSave?.let { outState.putString("pendingSave", it.path) }
        // „+“ in einem Ordner: die neue PDF soll auch nach einem Neustart (Kamera!) dorthin
        newTarget?.let { t ->
            outState.putString("newTree", t.tree?.toString())
            outState.putString("newDocId", t.docId)
            outState.putString("newAcc", t.acc)
            outState.putString("newFolder", t.folder)
            outState.putString("newLabel", t.label)
        }
    }

    private fun openRecent(r: Store.Recent) {
        grid.pause()
        startActivity(Intent(this, EditorActivity::class.java)
            .putExtra(EditorActivity.EXTRA_SHA, r.sha)
            .putExtra(EditorActivity.EXTRA_NAME, r.name)
            .putExtra(EditorActivity.EXTRA_URI, r.uri))
    }

    private var backCb: Any? = null

    private fun registerBack() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val cb = android.window.OnBackInvokedCallback {
                if (searchBox.visibility == View.VISIBLE) showSearch(false)
                else if (!grid.back()) finish()
            }
            backCb = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Activity-API ohne AndroidX")
    override fun onBackPressed() {
        if (searchBox.visibility == View.VISIBLE) { showSearch(false); return }
        if (grid.back()) return
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun openPdf() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/pdf")
            // Schreibrecht mit anfragen, damit „Original überschreiben“ später geht
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        startActivityForResult(i, REQ_OPEN)
    }

    /** „···“ an einem Eintrag. */
    private fun rowMenu(r: Store.Recent) {
        val linked = Nextcloud.link(this, r.sha) != null
        ui.dialog(r.name.removeSuffix(".pdf")) { c, close ->
            val pinned = grid.isPinned(r.sha)
            ui.listRow(c, R.drawable.ic_pin, if (pinned) L.t("Nicht mehr anheften") else L.t("Anheften"), if (pinned) null else L.t("bleibt oben in der Bibliothek")) {
                close(); grid.togglePin(r.sha)
            }
            val inNcApp = (r.exportUri ?: r.uri).contains("nextcloud", ignoreCase = true) && !(r.exportUri ?: r.uri).startsWith("nextcloud:")
            if (!linked && Nextcloud.anyConfig(this) && !inNcApp) ui.listRow(c, R.drawable.ic_cloud, L.t("Per WebDAV hochladen")) {
                close()
                if (!Nextcloud.anyConfig(this)) { toast(L.t("Erst unter „WebDAV“ anmelden")); return@listRow }
                grid.pause()
                startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_SHA, r.sha)
                    .putExtra(EditorActivity.EXTRA_NAME, r.name).putExtra(EditorActivity.EXTRA_URI, r.uri)
                    .putExtra(EditorActivity.EXTRA_UPLOAD, true))
            }
            ui.listRow(c, R.drawable.ic_folder, L.t("In Ordner verschieben / kopieren")) {
                close()
                pickSafFolder(L.t("Zielordner wählen"), null, null, emptyList(), null, null) { dstTree, dstDocId, dstName ->
                    val srcUri = r.uri.takeIf { it.startsWith("content:") }?.let(Uri::parse)?.takeIf { Folders.covers(this, it) }
                    val isLocal = r.uri.startsWith("local:")
                    fun exec(move: Boolean) {
                        work(if (move) L.t("Verschiebe …") else L.t("Kopiere …"), {
                            // Ziel ist der Ordner, in dem die Datei schon liegt: sonst entstünde eine Kopie mit dem alten Namen
                            if (move && srcUri != null) {
                                val srcDoc = runCatching { android.provider.DocumentsContract.getDocumentId(srcUri) }.getOrNull()
                                if (srcDoc != null && Folders.children(this, dstTree, dstDocId).any { it.docId == srcDoc })
                                    throw IllegalStateException(L.t("Die Datei liegt schon in diesem Ordner"))
                            }
                            // die echte PDF (nicht die Anzeige-Kopie mit eingebrannten fremden Anmerkungen) – gleiche Bytes wie das Dokument
                            val src = store.pdfFile(r.sha)
                            val name = if (r.name.endsWith(".pdf", true)) r.name else "${r.name}.pdf"
                            // Kopie mit Notizen: die aktuell gespeicherte Fassung (exportUri) nehmen, wenn es keine offenen Änderungen gibt
                            val exp = if (!move && !getSharedPreferences("editor", MODE_PRIVATE).getBoolean("pdfDirty_${r.sha}", false))
                                r.exportUri?.takeIf { it.startsWith("content:") }?.let(Uri::parse)?.takeIf { Folders.covers(this, it) } else null
                            // Verschieben einer echten Datei: genau diese Datei bewegen (nicht die saubere App-Kopie) und erst danach die Quelle löschen
                            val dst = if (move && srcUri != null) Folders.moveBetweenTrees(this, srcUri, name, dstTree, dstDocId)
                                else if (exp != null) runCatching { Folders.copyFromUriInto(this, exp, dstTree, dstDocId, name) }
                                    .getOrElse { Folders.copyFileInto(this, src, dstTree, dstDocId, name) }
                                else Folders.copyFileInto(this, src, dstTree, dstDocId, name)
                            if (move) {
                                if (srcUri != null) {
                                    if (srcUri.toString() != dst.toString()) Folders.release(this, srcUri)
                                    store.moved(srcUri.toString(), dst.toString(), name, name)
                                } else if (isLocal) {
                                    store.touchRecent(dst.toString(), name, r.sha, dst.toString())
                                    if (store.hasInk(r.sha)) getSharedPreferences("editor", MODE_PRIVATE).edit().putBoolean("pdfDirty_${r.sha}", true).apply()
                                }
                            } else if (r.exportUri == null) {
                                store.touchRecent(r.uri, r.name, r.sha, dst.toString())
                                // die Kopie hat noch keine Notizen: als ungespeichert führen, bis die PDF geschrieben ist
                                if (store.hasInk(r.sha)) getSharedPreferences("editor", MODE_PRIVATE).edit().putBoolean("pdfDirty_${r.sha}", true).apply()
                            }
                        }) { toast(if (move) L.t("Nach „{0}“ verschoben", dstName) else L.t("Nach „{0}“ kopiert", dstName)); refresh() }
                    }
                    ui.dialog(r.name.removeSuffix(".pdf"), sub = L.t("Nach „{0}“", dstName), width = 360) { card, c2 ->
                        if (srcUri != null || isLocal) {
                            ui.button(card, L.t("Verschieben"), primary = true) { c2(); exec(true) }
                            ui.button(card, L.t("Kopieren")) { c2(); exec(false) }
                        } else {
                            ui.hint(card, L.t("Die Originaldatei liegt nicht in einem verknüpften Ordner – es wird eine Kopie erstellt."))
                            ui.button(card, L.t("Kopieren"), primary = true) { c2(); exec(false) }
                        }
                    }
                }
            }
            val file = realFile(r)
            ui.listRow(c, R.drawable.ic_text, L.t("Umbenennen"), if (file == null) L.t("nur in der Bibliothek") else null) {
                close()
                askName(L.t("Umbenennen"), r.name) { n ->
                    var fileOk = true
                    work(L.t("Benenne um …"), {
                        // die Datei selbst mit (Ordner, Nextcloud-App, WebDAV); geht das nicht, bleibt es beim Bibliotheksnamen
                        if (file != null) fileOk = runCatching { file.rename(n) }.isSuccess
                        store.renameRecent(r.sha, n)
                    }) { if (!fileOk) toast(L.t("Nur in der Bibliothek umbenannt – die Datei selbst ließ sich nicht umbenennen")); refresh() }
                }
            }
            ui.listRow(c, R.drawable.ic_check, L.t("Mehrere auswählen"), L.t("zum Aufräumen")) { close(); grid.startPicking(r.sha) }
            ui.divider(c)
            ui.listRow(c, R.drawable.ic_delete, L.t("Löschen …")) {
                close()
                if (file == null) { askRemove(r); return@listRow }
                ui.dialog(L.t("„{0}“ löschen", r.name.removeSuffix(".pdf")), width = 400) { c2, close2 ->
                    ui.listRow(c2, R.drawable.ic_delete, L.t("Nur aus der Bibliothek entfernen"), L.t("Datei bleibt, wo sie ist")) { close2(); askRemove(r) }
                    ui.listRow(c2, R.drawable.ic_delete, L.t("Datei löschen"), file.where) {
                        close2()
                        ui.confirm(L.t("Datei löschen?"), L.t("„{0}“ wird {1} gelöscht und verschwindet aus der Bibliothek (Notizen 30 Tage im App-Papierkorb). Die Datei selbst lässt sich nicht wiederherstellen.",
                            r.name, file.where), L.t("Löschen"), danger = true) {
                            work(L.t("Lösche …"), { file.delete(); store.forget(r.sha) }) { refresh() }
                        }
                    }
                }
            }
        }
    }

    /** Mehrere Dokumente auf einmal aus der Bibliothek entfernen (Notizen 30 Tage im App-Papierkorb). */
    private fun askRemoveMany(shas: List<String>) {
        val rs = shas.mapNotNull { store.recent(it) }
        if (rs.isEmpty()) return
        val only = rs.filter { store.notesOnlyHere(it) }
        val msg = (if (only.isEmpty()) "" else L.t("Bei {0} davon gibt es das Dokument bzw. die Notizen NUR in dieser App ({1}). ", only.size,
            only.take(3).joinToString(", ") { "„" + it.name.removeSuffix(".pdf") + "“" } + (if (only.size > 3) " …" else ""))) +
            L.t("Notizen (und PDF-Kopien eigener Dokumente) kommen 30 Tage in den App-Papierkorb. Original-PDFs und gespeicherte annotierte PDFs bleiben unangetastet.")
        ui.confirm(if (rs.size == 1) L.t("1 Dokument entfernen?") else L.t("{0} Dokumente entfernen?", rs.size), msg, L.t("Entfernen"), danger = true) {
            work(L.t("Entferne …"), { rs.forEach { store.forget(it.sha) } }) { grid.stopPicking(); refresh() }
        }
    }

    /** Die echte Datei hinter einem Bibliothekseintrag – umbenennbar und löschbar – oder null (nur Kopie in der App). */
    private class RealFile(val where: String, val rename: (String) -> Unit, val delete: () -> Unit)

    private fun realFile(r: Store.Recent): RealFile? {
        // WebDAV: die Datei auf dem Server
        Nextcloud.link(this, r.sha)?.let { l ->
            val c = Nextcloud.config(this, l.acc) ?: return null
            val path = l.path
            return RealFile(L.t("auf dem WebDAV-Server"), rename = { n ->
                val to = path.substringBeforeLast('/', "") + "/" + n
                Nextcloud.moveLinked(this, c, path, to)
                store.moved(Nextcloud.recentUri(c.acc, path), Nextcloud.recentUri(c.acc, to), r.name, n)
            }, delete = { Nextcloud.delete(c, path); Nextcloud.deleted(this, path, c.acc) })
        }
        // Gerät / Nextcloud-App: gespeicherte Fassung, sonst die geöffnete Datei – nur mit Schreibrecht
        val u = (r.exportUri ?: r.uri).takeIf { it.startsWith("content:") }?.let(Uri::parse) ?: return null
        val writable = contentResolver.persistedUriPermissions.any { it.uri == u && it.isWritePermission } || Folders.covers(this, u)
        if (!writable) return null
        val app = when (u.authority) {
            "com.android.externalstorage.documents", "com.android.providers.downloads.documents", "com.android.providers.media.documents" -> L.t("auf dem Gerät")
            else -> runCatching { packageManager.resolveContentProvider(u.authority!!, 0)?.loadLabel(packageManager)?.toString() }
                .getOrNull()?.let { L.t("in der App „{0}“", it) } ?: L.t("auf dem Gerät")
        }
        return RealFile(app, rename = { n -> val nu = Folders.rename(this, u, n); store.moved(u.toString(), nu.toString(), r.name, n) },
            delete = { Folders.delete(this, u) })
    }

    private fun askRemove(r: Store.Recent) {
        val title = r.name.removeSuffix(".pdf")
        // Notizen nur hier (kein gespeichertes PDF, keine Nextcloud): deutlich warnen
        val only = store.notesOnlyHere(r)
        val msg = if (only) L.t("„{0}“ gibt es NUR in dieser App – nirgends als PDF gespeichert und nicht auf dem WebDAV-Server. Es kommt in den App-Papierkorb und wird nach 30 Tagen endgültig gelöscht. Vorher besser „Speichern unter …“.", title)
        else L.t("Die Notizen zu „{0}“ in der App werden entfernt (30 Tage im App-Papierkorb). Original-PDF und gespeicherte annotierte PDFs bleiben unangetastet.", title)
        ui.confirm(L.t("Aus der Liste entfernen?"), msg, if (only) L.t("Trotzdem entfernen") else L.t("Entfernen"), danger = true) {
            work(L.t("Entferne …"), { store.forget(r.sha) }) { refresh() }
        }
    }

    /** Einstellungen von der Bibliothek aus: Ansicht (Design) und Vorlesen. */
    private fun showLibrarySettings(page: Int) {
        val ep = getSharedPreferences("editor", MODE_PRIVATE)
        var dlg: android.app.AlertDialog? = null
        fun reopen(p: Int) { dlg?.dismiss(); showLibrarySettings(p) }
        dlg = ui.paged(L.t("Einstellungen"), listOf(
            PopupUi.Page(R.drawable.ic_moon, L.t("Ansicht")) { card, _ ->
                buildLibraryViewSettings(this, ui, card, ep, changed = {
                    Ui.load(this); compactHeader(); applyTheme(); refresh()
                }, reopen = { reopen(0) })
            },
            PopupUi.Page(R.drawable.ic_speaker, L.t("Vorlesen")) { card, _ ->
                buildSpeechSettings(this, ui, card, ep) { reopen(1) }
            },
            PopupUi.Page(R.drawable.ic_delete, L.t("Papierkorb")) { card, _ -> buildTrash(card) { reopen(2) } },
            PopupUi.Page(R.drawable.ic_cloud, L.t("Update")) { card, _ ->
                ui.label(card, L.t("Installiert: {0}", Updater.installed(this)))
                ui.button(card, L.t("Nach Update suchen"), primary = true) { checkUpdate(quiet = false) }
                val lp = getSharedPreferences("library", MODE_PRIVATE)
                ui.switchRow(card, L.t("Automatisch nachsehen"), L.t("einmal am Tag beim Start"), lp.getBoolean("updAuto", true)) { lp.edit().putBoolean("updAuto", it).apply() }
            },
            PopupUi.Page(R.drawable.ic_pen, L.t("Labor")) { card, _ ->
                ui.listRow(card, R.drawable.ic_pen, L.t("Handschrift-Test"), L.t("Erkennung auf dem Gerät ausprobieren")) { HandwritingTest.show(this, ui) }
            },
            PopupUi.Page(R.drawable.ic_info, L.t("Über")) { card, _ -> buildAboutPage(this, ui, card) },
        ), page)
    }

    /** Neues Release auf GitHub? [quiet]: nur melden, wenn es eins gibt (automatische Prüfung beim Start). */
    private fun checkUpdate(quiet: Boolean) {
        val pd = if (quiet) null else ui.busy(L.t("Suche Update …"))
        net.execute {
            val r = runCatching { Updater.latest() }
            main.post {
                if (dead()) return@post
                pd?.dismiss()
                val rel = r.getOrNull()
                if (r.isSuccess) Updater.markChecked(this)
                when {
                    r.isFailure -> if (!quiet) toast(L.t("Keine Verbindung zu GitHub: {0}", r.exceptionOrNull()?.deutsch()))
                    rel == null || !Updater.newer(rel.version, Updater.installed(this)) -> if (!quiet) toast(L.t("Du hast die neueste Version"))
                    quiet && getSharedPreferences("library", MODE_PRIVATE).getString("updSkip", null) == rel.version -> Unit
                    else -> offerUpdate(rel)
                }
            }
        }
    }

    private fun offerUpdate(rel: Updater.Release) {
        ui.dialog(L.t("Update auf {0}", rel.version), sub = L.t("installiert: {0}", Updater.installed(this))) { c, close ->
            if (rel.notes.isNotBlank()) ui.hint(c, rel.notes.take(1200))
            fun install() {
                close()
                if (!Updater.canInstall(this)) {
                    toast(L.t("Einmal erlauben: PDF Canvas darf Apps installieren – dann nochmal „Installieren“"))
                    Updater.askInstallPermission(this); return
                }
                val pd = ui.busy(L.t("Lade {0} …", rel.version))
                net.execute {
                    val f = runCatching { Updater.download(this, rel) { } }
                    main.post {
                        if (dead()) return@post
                        pd.dismiss()
                        f.onSuccess { Updater.install(this, it) }.onFailure { toast(L.t("Download fehlgeschlagen: {0}", it.deutsch())) }
                    }
                }
            }
            // zwei Knöpfe nebeneinander: links Installieren (hervorgehoben), rechts Überspringen
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            val gap = (8 * ui.d).toInt()
            val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val r = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            row.addView(l, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
            row.addView(r, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            ui.button(l, L.t("Installieren") + if (rel.size > 0) " (%.0f MB)".format(rel.size / 1_000_000.0) else "", primary = true) { install() }
            ui.button(r, L.t("Überspringen")) {
                getSharedPreferences("library", MODE_PRIVATE).edit().putString("updSkip", rel.version).apply(); close()
            }
            c.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
        }
    }

    /** Aus der Bibliothek entfernte Dokumente (30 Tage): antippen = wiederherstellen oder endgültig löschen. */
    private fun buildTrash(card: LinearLayout, reload: () -> Unit) {
        val items = runCatching { store.trashed() }.getOrDefault(emptyList())
        if (items.isEmpty()) { ui.hint(card, L.t("Der Papierkorb ist leer.")); return }
        for (t in items) {
            val mb = t.bytes / 1_000_000.0
            val size = if (mb >= 0.1) String.format(L.locale, " · %.1f MB", mb) else ""
            // ältere Einträge (vor 0.27.9) haben keinen Namen gespeichert
            val title = t.name?.removeSuffix(".pdf") ?: L.t("Notizen vom {0}", relTime(t.at))
            ui.listRow(card, R.drawable.ic_file, title, if (t.pdf == null) L.t("nur Notizen") else "${relTime(t.at)}$size") {
                ui.dialog(title, width = 400) { c, close ->
                    ui.listRow(c, R.drawable.ic_undo, L.t("Wiederherstellen"), if (t.pdf == null) L.t("Notizen erscheinen, sobald du die PDF wieder öffnest") else L.t("zurück in die Bibliothek")) {
                        close()
                        var ok: Boolean? = null   // null = Ausnahme, Meldung kam schon von work()
                        work(L.t("Stelle wieder her …"), { ok = store.restore(t) }) {
                            when (ok) {
                                true -> toast(L.t("Wiederhergestellt"))
                                false -> toast(L.t("Das Dokument ist schon wieder in der Bibliothek – nichts überschrieben"))
                                null -> {}
                            }
                            refresh(); reload()
                        }
                    }
                    ui.divider(c)
                    ui.listRow(c, R.drawable.ic_delete, L.t("Endgültig löschen")) {
                        close()
                        ui.confirm(L.t("Endgültig löschen?"), L.t("Die Notizen lassen sich danach nicht mehr zurückholen."), L.t("Löschen"), danger = true) {
                            work(L.t("Lösche …"), { store.purge(t) }) { reload() }
                        }
                    }
                }
            }
        }
        ui.divider(card)
        ui.listRow(card, R.drawable.ic_delete, L.t("Papierkorb leeren"),
            if (items.size == 1) L.t("1 Eintrag endgültig löschen") else L.t("{0} Einträge endgültig löschen", items.size)) {
            ui.confirm(L.t("Papierkorb leeren?"),
                if (items.size == 1) L.t("Der Eintrag wird endgültig gelöscht und lässt sich nicht mehr zurückholen.")
                else L.t("Alle {0} Einträge werden endgültig gelöscht und lassen sich nicht mehr zurückholen.", items.size), L.t("Leeren"), danger = true) {
                work(L.t("Leere Papierkorb …"), { items.forEach { store.purge(it) } }) { toast(L.t("Papierkorb geleert")); reload() }
            }
        }
    }

    /** Anmeldung für „wieder Netz“ (siehe [OfflineSync]) */
    private var netWatch: Any? = null
    // Speicherstand („PDF folgt“ → „gespeichert“) live nachziehen: der Editor schreibt die PDF oft erst im Hintergrund fertig,
    // wenn die Bibliothek schon wieder zu sehen ist
    private val statusRefresh = Runnable { if (!isFinishing) grid.refresh() }
    private val statusListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && (key.startsWith("pdfDirty_") || key.startsWith("exSaved_") || key.startsWith("keepInApp_") || key.startsWith("saveBlocked_"))) {
            main.removeCallbacks(statusRefresh); main.postDelayed(statusRefresh, 250)
        }
    }

    override fun onStart() {
        super.onStart()
        getSharedPreferences("editor", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(statusListener)
    }


    override fun onResume() {
        super.onResume()
        // Ausrichtung kann im Dokument geändert worden sein
        applyOrientation(this)
        // wieder Netz: offline geschriebene Notizen der WebDAV-Skripte hochladen
        OfflineSync.unwatch(this, netWatch)
        netWatch = OfflineSync.watch(this) { Thread({ OfflineSync.pushPending(this) }, "nc-offline").start() }
        Ui.load(this)
        compactHeader()
        applyTheme()
        refresh()
        // einmal am Tag still nach einem App-Update sehen (nur die Release-App; Debug hat eine andere Paket-ID)
        val debug = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debug && Updater.dueForCheck(this)) checkUpdate(quiet = true)
        CrashLog.offer(this, ui)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        Ui.load(this)
        compactHeader()
        applyTheme()
        refresh()
    }

    @Suppress("DEPRECATION")
    private fun applyTheme() {
        val d = ui.d
        fun px(v: Float) = (v * d).toInt()
        window.statusBarColor = android.graphics.Color.TRANSPARENT   // Vollbild (siehe applyStatusBar im Editor)
        systemBarColor(Ui.DEEP)
        window.navigationBarColor = Ui.DEEP
        // Startmenü ohne Systemleiste (Wischen vom Rand zeigt sie kurz)
        window.decorView.systemUiVisibility = (if (!Ui.dark)
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        else 0) or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        val root = list.parent as LinearLayout
        root.setBackgroundColor(Ui.BG)
        val header = findViewById<LinearLayout>(R.id.header)
        header.setBackgroundColor(Ui.DEEP)
        (header.getChildAt(0) as? TextView)?.setTextColor(Ui.TEXT)
        root.getChildAt(1)?.setBackgroundColor(Ui.LINE)
        viewToggle.imageTintList = ColorStateList.valueOf(Ui.TEXT2)
        themeBtn.imageTintList = ColorStateList.valueOf(Ui.TEXT2)
        searchBtn.imageTintList = ColorStateList.valueOf(Ui.TEXT2)
        toolsBtn.imageTintList = ColorStateList.valueOf(Ui.TEXT2)
        ui.styleInput(searchBox)
        searchBox.setPadding(px(12f), 0, px(12f), 0)
        fun styleSec(b: Button?) {
            b ?: return
            b.background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 10 * d; setStroke(px(1f), Ui.LINE) }
            b.setTextColor(Ui.TEXT)
            b.compoundDrawableTintList = ColorStateList.valueOf(Ui.TEXT2)
        }
        fun stylePri(b: Button?) {
            b ?: return
            b.background = GradientDrawable().apply { setColor(Ui.TEXT); cornerRadius = 10 * d }
            b.setTextColor(Ui.PRIMARY_TEXT)
            b.compoundDrawableTintList = ColorStateList.valueOf(Ui.PRIMARY_TEXT)
        }
        // WebDAV als reines Symbol wie Suchen/Werkzeuge/Einstellungen (ohne Knopf-Kasten)
        findViewById<Button>(R.id.btnCloud).apply {
            background = getDrawable(R.drawable.bar_button)
            compoundDrawableTintList = ColorStateList.valueOf(Ui.TEXT2)
        }
        styleSec(findViewById(R.id.btnNew))
        stylePri(findViewById(R.id.btnOpen))
        styleSec(findViewById(R.id.emptyNew))
        stylePri(findViewById(R.id.emptyOpen))
        styleSec(emptyLink)
        val emptyBox = empty as LinearLayout
        (emptyBox.getChildAt(0) as? ImageView)?.let {
            it.background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 10 * d; setStroke(px(1f), Ui.LINE) }
            it.imageTintList = ColorStateList.valueOf(Ui.TEXT2)
        }
        (emptyBox.getChildAt(1) as? TextView)?.setTextColor(Ui.TEXT)
        section.setTextColor(Ui.MUTED)
        adapter.notifyDataSetChanged()
    }

    private fun compactHeader() {
        val d = ui.d
        fun px(v: Float) = (v * d).toInt()
        compactBar = resources.configuration.screenWidthDp < 560
        val header = findViewById<LinearLayout>(R.id.header)
        val pad = if (compactBar) px(12f) else px(24f)
        header.setPadding(pad, 0, pad, 0)
        val cloud = findViewById<Button>(R.id.btnCloud)
        val bNew = findViewById<Button>(R.id.btnNew)
        val bOpen = findViewById<Button>(R.id.btnOpen)
        val sz = if (compactBar) px(34f) else px(40f)
        val ip = if (compactBar) px(7f) else px(10f)
        val mg = if (compactBar) px(3f) else px(8f)
        for (iv in listOf(viewToggle, themeBtn, searchBtn)) {
            iv.setPadding(ip, ip, ip, ip)
            (iv.layoutParams as LinearLayout.LayoutParams).apply { width = sz; height = sz; marginEnd = mg }
        }
        // WebDAV nur als Symbol (wie Suchen und Werkzeuge)
        cloud.text = ""; cloud.contentDescription = "WebDAV"; cloud.tooltipText = "WebDAV"; cloud.compoundDrawablePadding = 0
        cloud.setPadding(ip, 0, ip, 0); cloud.minWidth = sz; cloud.minimumWidth = sz
        if (compactBar) {
            cloud.setPadding(px(8f), 0, px(8f), 0); cloud.minWidth = px(34f)
            (cloud.layoutParams as LinearLayout.LayoutParams).apply { height = sz; marginEnd = px(3f) }
            bNew.text = ""; bNew.contentDescription = L.t("Neu"); bNew.compoundDrawablePadding = 0
            bNew.setPadding(px(8f), 0, px(8f), 0); bNew.minWidth = px(34f)
            (bNew.layoutParams as LinearLayout.LayoutParams).apply { height = sz; marginEnd = px(3f) }
            bOpen.text = L.t("Neu / Öffnen ▾"); bOpen.setPadding(px(10f), 0, px(10f), 0)
            (bOpen.layoutParams as LinearLayout.LayoutParams).height = sz
        } else {
            (cloud.layoutParams as LinearLayout.LayoutParams).apply { height = sz; width = sz; marginEnd = px(8f) }
            bNew.text = L.t("Neu"); bNew.compoundDrawablePadding = px(8f)
            bNew.setPadding(px(14f), 0, px(14f), 0)
            (bNew.layoutParams as LinearLayout.LayoutParams).apply { height = sz; marginEnd = px(8f) }
            bOpen.text = L.t("Neu / Öffnen ▾"); bOpen.setPadding(px(14f), 0, px(14f), 0)
            (bOpen.layoutParams as LinearLayout.LayoutParams).height = sz
        }
        val title = header.getChildAt(0) as? TextView
        title?.textSize = if (compactBar) 15f else 18f
        // Handy hochkant: kein Platz für den App-Namen (er bräche um); „Bibliothek“ steht ja darunter
        title?.visibility = if (resources.configuration.screenWidthDp < 440) View.INVISIBLE else View.VISIBLE
        title?.maxLines = 1
    }

    override fun onStop() {
        super.onStop()
        getSharedPreferences("editor", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(statusListener)
        main.removeCallbacks(statusRefresh)
        OfflineSync.unwatch(this, netWatch); netWatch = null
        grid.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            (backCb as? android.window.OnBackInvokedCallback)?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        net.shutdown()
        bg.shutdown()
        grid.shutdown()
    }

    private fun showSearch(on: Boolean) {
        findViewById<LinearLayout>(R.id.header).getChildAt(0).visibility = if (on) View.GONE else View.VISIBLE
        searchBox.visibility = if (on) View.VISIBLE else View.GONE
        val hideExtras = on && compactBar
        viewToggle.visibility = if (hideExtras) View.GONE else View.VISIBLE
        themeBtn.visibility = if (hideExtras) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnOpen).visibility = if (hideExtras) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnCloud).visibility = if (hideExtras) View.GONE else View.VISIBLE
        searchBtn.setImageResource(if (on) R.drawable.ic_close else R.drawable.ic_search)
        searchBtn.contentDescription = if (on) L.t("Suche schließen") else L.t("Suchen")
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        if (on) { searchBox.requestFocus(); imm.showSoftInput(searchBox, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
        else { imm.hideSoftInputFromWindow(searchBox.windowToken, 0); searchBox.setText("") }
    }

    private fun matches(name: String) = query.split(' ').all { name.contains(it, ignoreCase = true) }

    /** Liste und Ordner zum Suchwort zeigen. */
    private fun showItems() {
        // wie bei den Kacheln: ohne „.pdf“
        items = if (query.isEmpty()) allItems else allItems.filter { matches(it.name.removeSuffix(".pdf")) }
        val folders = folderRows.filter { matches(it.name) }
        section.text = if (query.isNotEmpty() && items.isEmpty() && folders.isEmpty()) L.t("Keine Treffer") else L.t("Zuletzt geöffnet")
        section.visibility = if (items.isEmpty() && section.text.toString() != L.t("Keine Treffer")) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
        buildFolders(folders, cloudLost)
    }

    /** Alles Teure (Dateien, Freigaben, Statuszeilen) im Hintergrund; bis dahin bleibt der alte Stand stehen. */
    private fun refresh() {
        val g = gridMode
        viewToggle.setImageResource(if (g) R.drawable.ic_menu else R.drawable.ic_pages)
        viewToggle.contentDescription = if (g) L.t("Als Liste") else L.t("Als Kacheln")
        list.visibility = View.GONE
        grid.listMode = !g
        if (empty.visibility != View.VISIBLE) grid.panel.visibility = View.VISIBLE
        grid.refresh()
        val gen = ++refreshGen
        bg.execute {
            val recents = store.recents()
            val folders = Folders.list(this).map { FolderRow(it, Folders.name(this, it), Folders.source(this, it), Folders.lost(this, it)) }
            val nc = Nextcloud.anyConfig(this)
            val ncLost = Nextcloud.accounts(this).firstOrNull { Nextcloud.loginLost(this, it.id) }?.id
            main.post {
                if (dead() || gen != refreshGen) return@post
                allItems = recents; metas = emptyMap(); folderRows = folders; cloudLost = ncLost
                val nothing = allItems.isEmpty() && folders.isEmpty() && !nc && ncLost == null
                empty.visibility = if (nothing) View.VISIBLE else View.GONE
                list.visibility = View.GONE
                grid.panel.visibility = if (!nothing) View.VISIBLE else View.GONE
                // ganz neu eingerichtet (nichts geöffnet, kein Ordner, kein Konto): einmal kurz durch die Einrichtung
                val lp = getSharedPreferences("library", MODE_PRIVATE)
                if (nothing && !lp.getBoolean("welcomed", false)) { lp.edit().putBoolean("welcomed", true).apply(); welcome() }
            }
        }
    }

    // ---- Verknüpfte Ordner ----

    private fun buildFolders(folders: List<FolderRow>, ncLost: String?) {
        folderBox.removeAllViews()
        // Suche: nur passende Ordner, nichts zum Verknüpfen
        if (query.isNotEmpty() && folders.isEmpty()) return
        folderBox.addView(TextView(this).apply {
            text = L.t("Ordner"); textSize = 13f; setTextColor(Ui.MUTED)
            setPadding((8 * ui.d).toInt(), (24 * ui.d).toInt(), 0, (8 * ui.d).toInt())
        })
        for (f in folders) folderBox.addView(row(R.drawable.ic_folder, f.name, if (f.lost) L.t("Zugriff verloren – neu verknüpfen") else f.source,
            onClick = { if (f.lost) addFolder(f.uri) else browseFolder(f.uri, Folders.rootId(f.uri), emptyList()) },
            onMore = { askRemoveFolder(f.uri, f.name) }))
        if (query.isNotEmpty()) return
        if (ncLost != null) folderBox.addView(row(R.drawable.ic_cloud, L.t("{0}: Anmeldung verloren", Nextcloud.accountName(this, ncLost)), L.t("neu anmelden"),
            onClick = { setup(null, ncLost) }, onMore = null))
        folderBox.addView(row(R.drawable.ic_add, L.t("Ordner verknüpfen"), L.t("Gerät oder Cloud-App"), onClick = { addFolder() }, onMore = null))
    }

    private fun askRemoveFolder(f: Uri, name: String) {
        ui.confirm(L.t("Ordner entfernen?"), L.t("„{0}“ verschwindet aus der Bibliothek. Die Dateien bleiben, wo sie sind.", name), L.t("Entfernen")) {
            Folders.remove(this, f); refresh()
        }
    }

    /** Hintergrundarbeit mit Warte-Hinweis; Fehler als Meldung, danach [done] (nur wenn die Activity noch lebt). */
    private fun work(msg: String, job: () -> Unit, done: () -> Unit) {
        val pd = ui.busy(msg)
        net.execute {
            val r = runCatching(job)
            main.post {
                if (dead()) return@post
                pd.dismiss()
                r.onFailure { toast(L.t("Fehlgeschlagen: {0}", it.deutsch())) }
                done()
            }
        }
    }

    /** Neuen Namen erfragen; Endung „.pdf“ bleibt erhalten, unerlaubte Zeichen werden ersetzt. */
    private fun askName(title: String, old: String, ok: (String) -> Unit) {
        val pdf = old.endsWith(".pdf", true)
        ui.dialog(title) { c, close ->
            val f = ui.field(c, L.t("Name"), if (pdf) old.dropLast(4) else old)
            ui.button(c, L.t("Umbenennen"), primary = true) {
                val n = f.text.toString().trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
                if (n.isEmpty()) return@button
                close(); ok(if (pdf && !n.endsWith(".pdf", true)) "$n.pdf" else n)
            }
        }
    }

    /** „⋮“ an einer Datei außerhalb der App: Umbenennen, Verschieben oder Löschen. */
    private fun fileMenu(name: String, deleteNote: String, onMove: (() -> Unit)?, rename: (String) -> Unit, delete: () -> Unit, done: () -> Unit) {
        ui.dialog(name.removeSuffix(".pdf")) { c, close ->
            if (onMove != null) ui.listRow(c, R.drawable.ic_folder, L.t("Verschieben")) { close(); onMove() }
            ui.listRow(c, R.drawable.ic_text, L.t("Umbenennen")) {
                close(); askName(L.t("Umbenennen"), name) { n -> if (n != name) work(L.t("Benenne um …"), { rename(n) }, done) }
            }
            ui.listRow(c, R.drawable.ic_delete, L.t("Löschen")) {
                close()
                ui.confirm(L.t("Datei löschen?"), L.t("„{0}“ wird gelöscht. {1}", name, deleteNote), L.t("Löschen"), danger = true) { work(L.t("Lösche …"), delete, done) }
            }
        }
    }

    private fun safFileMenu(
        u: Uri, name: String,
        tree: Uri? = null, parentDocId: String? = null, path: List<Pair<String, String>> = emptyList(), docId: String? = null,
        done: () -> Unit,
    ) = fileMenu(name, L.t("Das lässt sich nicht rückgängig machen."),
        onMove = if (tree != null && docId != null) ({
            pickSafFolder(L.t("Verschieben nach"), tree, parentDocId ?: Folders.rootId(tree), path, tree, parentDocId ?: Folders.rootId(tree)) { dstTree, dstDocId, dstName ->
                work(L.t("Verschiebe …"), {
                    val nu = if (dstTree == tree) Folders.move(this, tree, docId, parentDocId ?: Folders.rootId(tree), dstDocId, name)
                    else Folders.moveBetweenTrees(this, u, name, dstTree, dstDocId)
                    store.moved(u.toString(), nu.toString(), name, name)
                }) { toast(L.t("Nach „{0}“ verschoben", dstName)); done() }
            }
        }) else null,
        rename = { n -> val nu = Folders.rename(this, u, n); store.moved(u.toString(), nu.toString(), name, n) },
        delete = { Folders.delete(this, u); store.moved(u.toString(), null) }, done = done)

    private fun cloudFileMenu(c: Nextcloud.Config, e: Nextcloud.Entry, folder: String, done: () -> Unit) = fileMenu(e.name, L.t("Sie wird auf dem Server gelöscht."),
        onMove = {
            pickCloudFolder(c, L.t("Verschieben nach"), folder, folder) { dstFolder ->
                work(L.t("Verschiebe …"), {
                    val to = dstFolder.trimEnd('/') + "/" + e.name
                    Nextcloud.moveLinked(this, c, e.path, to)
                    store.moved(Nextcloud.recentUri(c.acc, e.path), Nextcloud.recentUri(c.acc, to), e.name, e.name)
                }) { toast(L.t("Verschoben")); done() }
            }
        },
        rename = { n ->
            val to = e.path.substringBeforeLast('/', "") + "/" + n
            Nextcloud.moveLinked(this, c, e.path, to)
            store.moved(Nextcloud.recentUri(c.acc, e.path), Nextcloud.recentUri(c.acc, to), e.name, n)
        },
        delete = { Nextcloud.delete(c, e.path); Nextcloud.deleted(this, e.path, c.acc) }, done = done)

    private fun pickSafFolder(
        title: String, tree: Uri?, docId: String?, path: List<Pair<String, String>>,
        excludeTree: Uri?, excludeDocId: String?, onPick: (Uri, String, String) -> Unit,
    ) {
        if (tree == null || docId == null) {
            val all = Folders.usable(this)
            if (all.isEmpty()) { toast(L.t("Erst einen Ordner verknüpfen")); return }
            if (all.size == 1) { pickSafFolder(title, all[0], Folders.rootId(all[0]), emptyList(), excludeTree, excludeDocId, onPick); return }
            ui.dialog(title, width = 400) { box, close ->
                for (f in all) ui.listRow(box, R.drawable.ic_folder, Folders.name(this, f), Folders.source(this, f)) {
                    close(); pickSafFolder(title, f, Folders.rootId(f), emptyList(), excludeTree, excludeDocId, onPick)
                }
            }
            return
        }
        val pd = ui.busy(L.t("Lade …"))
        net.execute {
            val r = runCatching { Folders.children(this, tree, docId).filter { it.dir } }
            val name = Folders.name(this, tree, docId)
            val usableCount = Folders.usable(this).size
            main.post {
                if (dead()) return@post
                pd.dismiss()
                r.onFailure { toast(L.t("Ordner lässt sich nicht lesen: {0}", it.deutsch())) }
                r.onSuccess { dirs ->
                    val sub = if (path.isNotEmpty()) (path.map { it.second } + name).joinToString(" / ") else Folders.source(this, tree)
                    ui.dialog(title, sub = sub, width = 400) { box, close ->
                        if (path.isNotEmpty()) ui.listRow(box, R.drawable.ic_back, L.t("Übergeordneter Ordner")) {
                            close(); pickSafFolder(title, tree, path.last().first, path.dropLast(1), excludeTree, excludeDocId, onPick)
                        } else if (usableCount > 1) ui.listRow(box, R.drawable.ic_back, L.t("Alle Ordner")) {
                            close(); pickSafFolder(title, null, null, emptyList(), excludeTree, excludeDocId, onPick)
                        }
                        if (dirs.isEmpty()) ui.hint(box, L.t("Keine Unterordner"))
                        for (d in dirs) ui.listRow(box, R.drawable.ic_folder, d.name) {
                            close(); pickSafFolder(title, tree, d.docId, path + (docId to name), excludeTree, excludeDocId, onPick)
                        }
                        ui.listRow(box, R.drawable.ic_add, L.t("Neuer Ordner")) {
                            close()
                            ui.dialog(L.t("Neuer Ordner"), sub = name) { b2, c2 ->
                                val nf = ui.field(b2, L.t("Name"), "")
                                ui.button(b2, L.t("Anlegen"), primary = true) {
                                    val raw = nf.text.toString().trim()
                                    if (raw.isEmpty()) return@button
                                    c2()
                                    work(L.t("Erstelle Ordner …"), { Folders.createFolder(this, tree, docId, raw) }) {
                                        pickSafFolder(title, tree, docId, path, excludeTree, excludeDocId, onPick)
                                    }
                                }
                            }
                        }
                        val sameHere = tree == excludeTree && docId == excludeDocId
                        if (!sameHere) ui.button(box, L.t("Hierher ({0})", name), primary = true) { close(); onPick(tree, docId, name) }
                    }
                }
            }
        }
    }

    private fun pickCloudFolder(
        c: Nextcloud.Config, title: String, folder: String, excludeFolder: String?, onPick: (String) -> Unit,
    ) {
        val pd = ui.busy(L.t("Lade {0} …", folder))
        net.execute {
            val r = runCatching { Nextcloud.list(c, folder).filter { it.dir && !it.name.startsWith(".") } }
            main.post {
                if (dead()) return@post
                pd.dismiss()
                r.onFailure { toast(L.t("Ordner lässt sich nicht lesen: {0}", it.deutsch())) }
                r.onSuccess { dirs ->
                    ui.dialog(title, sub = folder, width = 400) { box, close ->
                        if (folder != "/") ui.listRow(box, R.drawable.ic_back, L.t("Übergeordneter Ordner")) {
                            close(); pickCloudFolder(c, title, folder.substringBeforeLast('/').ifEmpty { "/" }, excludeFolder, onPick)
                        }
                        if (dirs.isEmpty()) ui.hint(box, L.t("Keine Unterordner"))
                        for (d in dirs) ui.listRow(box, R.drawable.ic_folder, d.name) {
                            close(); pickCloudFolder(c, title, d.path, excludeFolder, onPick)
                        }
                        ui.listRow(box, R.drawable.ic_add, L.t("Neuer Ordner")) {
                            close()
                            ui.dialog(L.t("Neuer Ordner"), sub = folder) { b2, c2 ->
                                val nf = ui.field(b2, L.t("Name"), "")
                                ui.button(b2, L.t("Anlegen"), primary = true) {
                                    val raw = nf.text.toString().trim().replace("/", "_")
                                    if (raw.isEmpty()) return@button
                                    c2()
                                    work(L.t("Erstelle Ordner …"), { Nextcloud.makeFolder(c, folder.trimEnd('/') + "/" + raw) }) {
                                        pickCloudFolder(c, title, folder, excludeFolder, onPick)
                                    }
                                }
                            }
                        }
                        val sameHere = excludeFolder != null && Nextcloud.normFolder(folder) == Nextcloud.normFolder(excludeFolder)
                        if (!sameHere) ui.button(box, L.t("Hierher"), primary = true) { close(); onPick(folder) }
                    }
                }
            }
        }
    }

    /** Zeile im Stil der Liste (Symbol-Kachel, Titel, Meta, optional „···“). */
    private fun row(icon: Int, title: String, meta: String, onClick: () -> Unit, onMore: (() -> Unit)?): View {
        val d = ui.d
        fun px(v: Float) = (v * d).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(64f)
            setPadding(px(8f), px(10f), px(4f), px(10f))
            background = getDrawable(R.drawable.bar_button)
            setOnClickListener { onClick() }
            addView(ImageView(context).apply {
                setImageResource(icon); imageTintList = ColorStateList.valueOf(Ui.TEXT2)
                setPadding(px(10f), px(10f), px(10f), px(10f))
                background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE) }
            }, LinearLayout.LayoutParams(px(40f), px(40f)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(px(16f), 0, px(8f), 0)
                addView(TextView(context).apply { text = title; textSize = 15f; setTextColor(Ui.TEXT); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
                addView(TextView(context).apply { text = meta; textSize = 13f; setTextColor(Ui.MUTED); maxLines = 1; setPadding(0, px(2f), 0, 0) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (onMore != null) addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_more); imageTintList = ColorStateList.valueOf(Ui.MUTED)
                setPadding(px(12f), px(12f), px(12f), px(12f))
                background = getDrawable(R.drawable.bar_button); contentDescription = L.t("Mehr")
                setOnClickListener { onMore() }
            }, LinearLayout.LayoutParams(px(44f), px(44f)))
        }
    }

    /** Ordner verknüpfen; mit [again] einen Ordner neu verknüpfen, dessen Zugriff verloren ging. */
    private fun addFolder(again: Uri? = null) {
        relink = again
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        if (again != null) runCatching { i.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, Folders.docUri(again, Folders.rootId(again))) }
        runCatching { startActivityForResult(i, REQ_TREE) }.onFailure { toast(L.t("Keine Datei-App gefunden")) }
        toast(if (again != null) L.t("Den Ordner „{0}“ noch einmal wählen und erlauben", Folders.name(this, again))
            else L.t("Ordner wählen. Für eine Cloud-App (z. B. Nextcloud) links im Menü die App antippen"))
    }

    /** Ordner ansehen: Unterordner und PDFs. [path] = Namen der übergeordneten Ordner (für „zurück“ und den Untertitel). */
    private fun browseFolder(tree: Uri, docId: String, path: List<Pair<String, String>>) {
        val busy = ui.busy(L.t("Lade …"))
        net.execute {
            val r = runCatching { Folders.children(this, tree, docId) }
            val title = Folders.name(this, tree, docId)
            val source = Folders.source(this, tree)
            main.post {
                if (dead()) return@post
                busy.dismiss()
                r.onFailure { toast(L.t("Ordner lässt sich nicht lesen: {0}", it.deutsch())) }
                r.onSuccess { entries ->
                    ui.dialog(title, sub = source + (if (path.isNotEmpty()) " · " + (path.map { it.second } + title).joinToString(" / ") else ""), width = 440) { box, close ->
                        if (path.isNotEmpty()) ui.listRow(box, R.drawable.ic_back, L.t("Übergeordneter Ordner")) {
                            close(); browseFolder(tree, path.last().first, path.dropLast(1))
                        }
                        if (entries.isEmpty()) ui.hint(box, L.t("Keine PDFs in diesem Ordner"))
                        for (e in entries) {
                            if (e.dir) ui.listRow(box, R.drawable.ic_folder, e.name) { close(); browseFolder(tree, e.docId, path + (docId to title)) }
                            else ui.listRow(box, R.drawable.ic_file, e.name, "${e.size / 1024} kB") {
                                close(); grid.pause()
                                startActivity(Intent(this, EditorActivity::class.java).setData(Folders.docUri(tree, e.docId))
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
                            }.setOnLongClickListener {
                                // lange drücken: Umbenennen/Löschen, danach Ordner neu zeigen
                                close(); safFileMenu(Folders.docUri(tree, e.docId), e.name, tree, docId, path, e.docId) { browseFolder(tree, docId, path) }; true
                            }
                        }
                    }
                }
            }
        }
    }

    @Deprecated("Activity-API ohne AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_TREE -> {
                val old = relink; relink = null
                if (resultCode == RESULT_OK) data?.data?.let { t ->
                    runCatching {
                        Folders.add(this, t)
                        // anderen Ordner gewählt: der verlorene Eintrag wird ersetzt
                        if (old != null && old != t) Folders.remove(this, old)
                    }.onFailure { toast(L.t("Ordner lässt sich nicht verknüpfen: {0}", it.deutsch())) }
                    refresh()
                }
            }
            REQ_IMAGES -> if (resultCode == RESULT_OK) photosDialog(urisOf(data)) else newTarget = null
            REQ_MERGE -> if (resultCode == RESULT_OK) mergeDialog(urisOf(data))
            REQ_SPLIT -> if (resultCode == RESULT_OK) data?.data?.let { withPickedPdf(it) { f, n, name -> splitDialog(f, n, name) } }
            REQ_SAVE -> {
                val f = pendingSave; pendingSave = null
                val u = data?.data
                if (resultCode == RESULT_OK && u != null && f != null) net.execute {
                    val r = runCatching { contentResolver.openOutputStream(u, "wt").use { os -> requireNotNull(os); f.inputStream().use { it.copyTo(os) } } }
                    // nur nach Erfolg löschen (wie im Editor): sonst wäre das fertige Ergebnis bei vollem Ziel weg
                    if (r.isSuccess) f.delete()
                    main.post { if (!dead()) r.onSuccess { toast(L.t("Gespeichert")) }.onFailure { toast(L.t("Fehlgeschlagen: {0}", it.deutsch())) } }
                } else f?.delete()
            }
            REQ_TOOL -> if (resultCode == RESULT_OK) data?.data?.let { u ->
                val tool = pendingTool ?: return@let
                withPickedPdf(u, count = false) { f, _, name -> pdfTools.run(tool, f, name, deleteSrc = true) }
            }
            REQ_COMPRESS -> if (resultCode == RESULT_OK) data?.data?.let { withPickedPdf(it) { f, n, name -> compressDialog(f, n, name) } }
            REQ_CAMERA -> onPhotoTaken(resultCode == RESULT_OK)
            REQ_TEMPLATE -> if (resultCode == RESULT_OK) data?.data?.let { u ->
                val name = store.displayName(u).removeSuffix(".pdf")
                net.execute {
                    val r = runCatching { Templates.add(this, u, name) }
                    main.post {
                        if (dead()) return@post
                        // Dialog noch offen: dort auswählen; sonst (App wurde neu aufgebaut) wieder öffnen
                        r.onSuccess { id -> paperPicker?.templateAdded(id) ?: notebookDialog(id) }
                            .onFailure { toast(L.t("Vorlage lässt sich nicht lesen: {0}", it.deutsch())) }
                    }
                }
            }
        }
        if (requestCode == REQ_OPEN && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            store.takePermission(uri, write = true); store.takePermission(uri)
            grid.pause()
            startActivity(Intent(this, EditorActivity::class.java).setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        }
    }

    // =====================================================================
    // Neue PDF: leeres Heft, aus Fotos, zusammenfügen
    // =====================================================================

    /** Ausklappmenü unter „Neu / Öffnen ▾“: alles, was ein Dokument in die Bibliothek bringt, plus die PDF-Werkzeuge. */
    private fun openMenu(anchor: View) {
        newTarget = null
        val card = ui.card(320)
        lateinit var pop: android.widget.PopupWindow
        fun row(icon: Int, label: String, meta: String?, f: () -> Unit) = ui.listRow(card, icon, label, meta) { pop.dismiss(); f() }
        row(R.drawable.ic_file_add, L.t("Heft / Notizbuch"), L.t("Karo, Linien …")) { notebookDialog() }
        row(R.drawable.ic_grid, L.t("Unendliche Leinwand"), L.t("in alle Richtungen, nur in der App")) { canvasDialog() }
        // „PDF aus“ mit zwei beschrifteten Knöpfen – so sieht man gleich, dass es Bild UND Kamera gibt
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (52 * ui.d).toInt()
            addView(ImageView(this@LibraryActivity).apply { setImageResource(R.drawable.ic_image); imageTintList = ColorStateList.valueOf(Ui.TEXT2) },
                LinearLayout.LayoutParams((18 * ui.d).toInt(), (18 * ui.d).toInt()))
            addView(TextView(this@LibraryActivity).apply {
                text = L.t("PDF aus"); textSize = 15f; setTextColor(Ui.TEXT); setPadding((12 * ui.d).toInt(), 0, (12 * ui.d).toInt(), 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            fun pill(icon: Int, label: String, f: () -> Unit) = addView(TextView(this@LibraryActivity).apply {
                text = label; textSize = 14f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER_VERTICAL
                val ic = getDrawable(icon)?.mutate()?.apply { setTint(Ui.TEXT2); val sz = (16 * ui.d).toInt(); setBounds(0, 0, sz, sz) }
                setCompoundDrawablesRelative(ic, null, null, null); compoundDrawablePadding = (6 * ui.d).toInt()
                setPadding((12 * ui.d).toInt(), (8 * ui.d).toInt(), (14 * ui.d).toInt(), (8 * ui.d).toInt())
                background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 18 * ui.d; setStroke((1 * ui.d).toInt(), Ui.LINE) }
                foreground = getDrawable(R.drawable.bar_button)
                setOnClickListener { pop.dismiss(); f() }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = (8 * ui.d).toInt() })
            pill(R.drawable.ic_image, L.t("Bild")) { pickImages() }
            pill(R.drawable.ic_camera, L.t("Kamera")) { photos.clear(); takePhoto() }
        })
        ui.divider(card)
        row(R.drawable.ic_folder_open, L.t("PDF öffnen"), L.t("Gerät oder Cloud")) { openPdf() }
        card.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        // Vollbild-Flags der Bibliothek ans Popup-Fenster geben – sonst kam beim Aufklappen die Statusleiste herunter
        @Suppress("DEPRECATION") val flags = window.decorView.systemUiVisibility
        // Anmerkung an einer Zuweisung war nur geduldet (und wird in neuerem Kotlin ein Fehler) – darum über eine Funktion
        @Suppress("DEPRECATION")
        fun applyFullscreen(v: View) { v.systemUiVisibility = flags }
        applyFullscreen(card)
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            @Suppress("DEPRECATION") override fun onViewAttachedToWindow(a: View) { a.rootView.systemUiVisibility = flags }
            override fun onViewDetachedFromWindow(a: View) {}
        })
        pop = android.widget.PopupWindow(card, card.measuredWidth, -2, false).apply {
            elevation = 10 * ui.d; isOutsideTouchable = true
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            // rechtsbündig unter dem Knopf, wächst aus ihm heraus (oben rechts)
            animationStyle = R.style.PopupAnimOut
            showAsDropDown(anchor, anchor.width - card.measuredWidth, (6 * ui.d).toInt())
            // Fokus (Zurück-Taste schließt) erst nach dem ersten Zeichnen: der Fokuswechsel holte sonst die Statusleiste
            card.post { if (isShowing) { isFocusable = true; update() } }
        }
        card.growFrom(card.measuredWidth - anchor.width / 2f, 0f)
    }

    private fun pickImages() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        .setType("image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_IMAGES)

    private fun newMenu() {
        ui.dialog(L.t("Neue PDF")) { c, close ->
            ui.listRow(c, R.drawable.ic_file_add, L.t("Heft / Notizbuch"), L.t("Karo, Linien …")) { close(); notebookDialog() }
            ui.listRow(c, R.drawable.ic_image, L.t("PDF aus Bild"), L.t("Galerie")) { close(); pickImages() }
            ui.listRow(c, R.drawable.ic_camera, L.t("PDF aus Foto"), L.t("Kamera")) { close(); photos.clear(); takePhoto() }
        }
    }

    /** PDF-Werkzeuge: Zusammenfügen, Teilen, Komprimieren, in PDF umwandeln – alles gesammelt. */
    private var pendingTool: PdfTool? = null
    private var pendingSave: File? = null
    private val pdfTools by lazy {
        PdfToolsUi(this, ui, store, net, { toast(it) }, { refresh() }) { name, file ->
            pendingSave?.delete(); pendingSave = file
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf").putExtra(Intent.EXTRA_TITLE, name), REQ_SAVE)
        }
    }

    private fun toolsMenu() {
        ui.dialog(L.t("PDF-Werkzeuge"), sub = L.t("Wähle zuerst die PDF, dann die Einstellungen"), width = 420) { c, close ->
            fun pick(req: Int, multi: Boolean = false, tool: PdfTool? = null) {
                close(); pendingTool = tool
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf")
                    .apply { if (multi) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }, req)
            }
            ui.toolSection(c, L.t("Zusammenfügen und Aufteilen"), listOf(
                Triple(R.drawable.ic_c_merge, L.t("Zusammenfügen")) { pick(REQ_MERGE, multi = true) },
                Triple(R.drawable.ic_c_split, L.t("Aufteilen")) { pick(REQ_SPLIT) },
            ))
            ui.toolSection(c, L.t("Inhalt"), EDIT_TOOLS.map { t -> Triple(t.icon, L.t(t.short)) { pick(REQ_TOOL, tool = t) } })
            ui.toolSection(c, L.t("Seiten gestalten"), PAGE_TOOLS.map { t -> Triple(t.icon, L.t(t.short)) { pick(REQ_TOOL, tool = t) } })
            ui.toolSection(c, L.t("Schutz und Datei"), listOf(Triple(R.drawable.ic_c_compress, L.t("Komprimieren")) { pick(REQ_COMPRESS) }) +
                FILE_TOOLS.map { t -> Triple(t.icon, L.t(t.short)) { pick(REQ_TOOL, tool = t) } })
            ui.toolSection(c, L.t("In PDF umwandeln"), listOf(
                Triple(R.drawable.ic_c_image, L.t("Bild")) {
                    close()
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_IMAGES)
                },
                Triple(R.drawable.ic_c_camera, L.t("Kamera")) { close(); photos.clear(); takePhoto() },
            ))
        }
    }

    private fun stamp() = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.GERMANY).format(java.util.Date())

    /** Offene Papier-Auswahl von „Leeres Heft“ (der Dialog bleibt offen, während man eine Vorlage wählt). */
    private var paperPicker: PaperPicker? = null

    /** Leeres Heft: Name, Seiten, Format und Papier wie bei „Neue Seite“. [pick]: gerade hinzugefügte Vorlage gleich auswählen. */
    /** Unendliche Leinwand: eine leere Seite (A4 quer) mit Papier, die beim Schieben in jede Richtung mitwächst. */
    private fun canvasDialog() {
        val editor = getSharedPreferences("editor", MODE_PRIVATE)
        var paper = (Paper.fromJson(editor.getString("paper", null)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }) ?: Paper.DEFAULT)
            .copy(template = null)
        ui.dialog(L.t("Unendliche Leinwand"), sub = L.t("Bleibt in der App · Export als PDF oder Bild")) { c, close ->
            val name = ui.field(c, L.t("Name"), L.t("Leinwand {0}", stamp()))
            ui.label(c, L.t("Papier"))
            val preview = PaperPreview(this, paper)
            c.addView(preview, LinearLayout.LayoutParams(-1, (64 * ui.d).toInt()).apply { bottomMargin = (6 * ui.d).toInt() })
            ui.segmented(c, Pattern.entries.map { L.t(it.label) }, paper.pattern.ordinal) { paper = paper.copy(pattern = Pattern.entries[it]); preview.paper = paper }
            ui.button(c, L.t("Erstellen"), primary = true) {
                close()
                val size = PdfMaker.sizeOf("A4", true)
                build(name.text.toString(), ink = { sha ->
                    // für die Bibliothek: Leinwand ist kein „nur in der App“-Alarm
                    editor.edit().putBoolean("canvas_$sha", true).apply()
                    DocState(sha, 1).apply {
                        this.paper = paper; canvas = true
                        // als eingefügte Seite: Papier wie im Rand gezeichnet, also nahtlos
                        layout[0] = PageRef(0, -1, 0, size.width, size.height, paper)
                    }
                }) { out -> PdfMaker.blankNotebook(this, out, 1, size, paper) }
            }
        }
    }

    private fun notebookDialog(pick: String? = null) {
        val editor = getSharedPreferences("editor", MODE_PRIVATE)
        val lib = getSharedPreferences("library", MODE_PRIVATE)
        val std = (Paper.fromJson(editor.getString("paper", null)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }) ?: Paper.DEFAULT)
            .let { p -> lib.getString("nbTpl", null)?.let { p.copy(template = it) } ?: p }
        lateinit var format: () -> Pair<String?, Boolean>
        lateinit var picker: PaperPicker
        ui.dialog(L.t("Neue PDF")) { c, close ->
            val name = ui.field(c, L.t("Name"), L.t("Mitschrift {0}", stamp()))
            val count = ui.field(c, L.t("Seiten"), lib.getInt("nbPages", 10).toString(), type = InputType.TYPE_CLASS_NUMBER)
            ui.label(c, L.t("Format"))
            format = ui.sizePicker(c, lib.getString("nbFormat", "A4"), lib.getBoolean("nbLandscape", false), withSame = false)
            ui.label(c, L.t("Papier"))
            picker = PaperPicker(this, ui, c, std) {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf"), REQ_TEMPLATE)
            }
            pick?.let { picker.templateAdded(it) }
            fun create(remember: Boolean) {
                close()
                val n = count.text.toString().toIntOrNull()?.coerceIn(1, 500) ?: 10
                val (fmtName, land) = format()
                val size = PdfMaker.sizeOf(fmtName ?: "A4", land)
                val paper = picker.result
                val own = picker.state
                lib.edit().putString("nbFormat", fmtName ?: "A4").putBoolean("nbLandscape", land).putInt("nbPages", n).putString("nbTpl", picker.template).apply()
                if (remember) editor.edit().putString("paper", picker.plain.toJson().toString()).apply()
                // das Heft merkt sich sein Papier: neue Seiten und Ränder passen dann dazu
                build(name.text.toString(), ink = { sha -> DocState(sha, n).apply { this.paper = own } }) { out ->
                    PdfMaker.blankNotebook(this, out, n, size, paper)
                }
            }
            ui.button(c, L.t("Erstellen"), primary = true) { create(false) }
            ui.button(c, L.t("Erstellen und Papier als Standard merken")) { create(true) }
        }.setOnDismissListener {
            if (paperPicker === picker) paperPicker = null
            // abgebrochen: das nächste Erstellen landet nicht mehr im Ordner (beim Erstellen ist es schon verbraucht)
            newTarget = null
        }
        paperPicker = picker
    }

    private fun photosDialog(images: List<Uri>) {
        if (images.isEmpty()) return
        var fit = true
        var enhance = true
        ui.dialog(L.t("PDF aus Bild"), sub = if (images.size == 1) L.t("1 Bild") else L.t("{0} Bilder, Reihenfolge wie ausgewählt", images.size)) { c, close ->
            val name = ui.field(c, L.t("Name"), L.t("Bild {0}", stamp()))
            ui.switchRow(c, L.t("Auf A4 einpassen"), null, fit) { fit = it }
            ui.switchRow(c, L.t("Dokument-Modus"), null, enhance) { enhance = it }
            ui.button(c, L.t("Erstellen"), primary = true) {
                close()
                // Kamera-Fotos (eigene Dateien im Cache) nach dem Erstellen löschen
                val camDir = File(cacheDir, "camera").canonicalPath
                val own = images.filter { it.scheme == "file" }.mapNotNull { it.path?.let(::File) }
                    .filter { runCatching { it.canonicalPath.startsWith(camDir + File.separator) }.getOrDefault(false) }
                build(name.text.toString(), after = { own.forEach { it.delete() } }) { out -> PdfMaker.fromImages(this, out, images, fit, enhance) }
            }
        }.setOnDismissListener { newTarget = null }
    }

    private fun mergeDialog(pdfs: List<Uri>) {
        if (pdfs.size < 2) { toast(L.t("Bitte mindestens zwei PDFs auswählen")); return }
        val order = pdfs.toMutableList()
        ui.dialog(L.t("PDFs zusammenfügen"), sub = L.t("{0} Dateien", pdfs.size)) { c, close ->
            val name = ui.field(c, L.t("Name"), L.t("Zusammengefügt {0}", stamp()))
            ui.label(c, L.t("Reihenfolge"))
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            fun render() {
                list.removeAllViews()
                order.forEachIndexed { i, u ->
                    val row = ui.listRow(list, R.drawable.ic_file, "${i + 1}. ${store.displayName(u)}", if (i > 0) L.t("nach oben") else null) {
                        if (i > 0) { order.add(i - 1, order.removeAt(i)); render() }
                    }
                    row.isEnabled = i > 0
                }
            }
            render()
            c.addView(list)
            ui.button(c, L.t("Zusammenfügen"), primary = true) {
                close()
                build(name.text.toString()) { out -> PdfMaker.merge(this, out, order) }
            }
        }
    }

    // ---- PDF teilen / komprimieren (Datei aus der Dateiauswahl; Ergebnis kommt als neue Dokumente in die Bibliothek) ----

    /** Gewählte PDF in den Zwischenspeicher kopieren und zählen, dann [then] mit Datei, Seitenzahl und Namen. */
    private fun withPickedPdf(uri: Uri, count: Boolean = true, then: (File, Int, String) -> Unit) {
        val name = store.displayName(uri).removeSuffix(".pdf")
        val pd = ui.busy(L.t("Lese {0} …", name))
        net.execute {
            val tmp = File.createTempFile("pick", ".pdf", cacheDir)
            val r = runCatching {
                contentResolver.openInputStream(uri).use { inp -> tmp.outputStream().use { o -> requireNotNull(inp) { L.t("Datei nicht lesbar") }.copyTo(o) } }
                if (count) PdfTools.pageCount(this, tmp) else -1
            }
            main.post {
                if (dead()) { tmp.delete(); return@post }
                pd.dismiss()
                r.onSuccess { n -> then(tmp, n, name) }.onFailure { tmp.delete(); toast(L.t("PDF lässt sich nicht lesen: {0}", it.deutsch())) }
            }
        }
    }

    /** Fertige Datei als eigenes Dokument in die Bibliothek aufnehmen (ohne es zu öffnen). Gibt den Namen zurück. */
    private fun addResult(base: String, file: File): String {
        val clean = base.trim().replace(Regex("[\\/:*?\"<>|]"), "_").removeSuffix(".pdf")
        val sha = store.importFile(file)
        val taken = store.recents().filter { it.sha != sha }.map { it.name.lowercase() }.toSet()
        var name = "$clean.pdf"
        var i = 2
        while (name.lowercase() in taken) name = "$clean (${i++}).pdf"
        store.touchRecent("local:$name", name, sha)
        return name
    }

    private fun sizeText(b: Long) = if (b >= 1_000_000) String.format(L.locale, "%.1f MB", b / 1e6) else "${(b / 1000).coerceAtLeast(1)} KB"

    private fun splitDialog(src: File, pages: Int, base: String) {
        var mode = 0
        var started = false
        ui.dialog(L.t("PDF aufteilen"), sub = L.t("{0} · {1} Seiten", base, pages)) { c, close ->
            val gA = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val gB = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
            val list = ui.field(gA, L.t("Bereiche"), "", L.t("z. B. 1-3, 4-7, 8"), type = android.text.InputType.TYPE_CLASS_PHONE)
            val every = ui.field(gB, L.t("Jede … Seiten"), "10", type = InputType.TYPE_CLASS_NUMBER)
            ui.label(c, L.t("Aufteilen nach"))
            ui.segmented(c, listOf(L.t("Bereichen"), L.t("Je n Seiten")), 0) { i ->
                mode = i
                gA.visibility = if (i == 0) View.VISIBLE else View.GONE
                gB.visibility = if (i == 1) View.VISIBLE else View.GONE
            }
            c.addView(gA); c.addView(gB)
            ui.button(c, L.t("Aufteilen"), primary = true) {
                val parts = if (mode == 0) PdfTools.parseRanges(list.text.toString(), pages)
                    else every.text.toString().toIntOrNull()?.takeIf { it in 1..pages }?.let { PdfTools.everyN(it, pages) }
                if (parts == null) {
                    toast(if (mode == 0) L.t("Bitte Bereiche wie „1-3, 4-7“ eingeben (1 bis {0})", pages)
                        else L.t("Bitte eine Zahl von 1 bis {0} eingeben", pages))
                    return@button
                }
                close(); started = true
                val pd = ui.busy(L.t("Teile …"))
                net.execute {
                    val names = ArrayList<String>()
                    val r = runCatching {
                        PdfTools.split(this, src, parts) { idx, f ->
                            val p = parts[idx]
                            val label = if (p.size == 1) L.t("Seite {0}", p[0] + 1) else L.t("Seite {0}-{1}", p.first() + 1, p.last() + 1)
                            names.add(addResult("$base ($label)", f))
                        }
                    }
                    src.delete()
                    main.post {
                        if (dead()) return@post
                        pd.dismiss(); refresh()
                        r.onSuccess { toast(if (names.size == 1) L.t("1 neue PDF in der Bibliothek") else L.t("{0} neue PDFs in der Bibliothek", names.size)) }
                            .onFailure { toast(L.t("Teilen fehlgeschlagen: {0}", it.deutsch())) }
                    }
                }
            }
        }.setOnDismissListener { if (!started) src.delete() }
    }

    private fun compressDialog(src: File, pages: Int, base: String) {
        var level = 1
        var started = false
        val levels = PdfTools.Level.values()
        ui.dialog(L.t("PDF komprimieren"), sub = "$base · ${sizeText(src.length())}") { c, close ->
            ui.label(c, L.t("Stärke"))
            val hintBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            ui.hint(hintBox, L.t(levels[level].hint))
            ui.segmented(c, levels.map { L.t(it.label) }, level) { i -> level = i; hintBox.removeAllViews(); ui.hint(hintBox, L.t(levels[i].hint)) }
            c.addView(hintBox)
            ui.label(c, L.t("Nur Bilder werden kleiner gerechnet; Text und Notizen bleiben unverändert."))
            ui.button(c, L.t("Komprimieren"), primary = true) {
                close(); started = true
                val pd = ui.busy(L.t("Komprimiere …"))
                net.execute {
                    val out = File.createTempFile("small", ".pdf", cacheDir)
                    var shown: String? = null
                    val r = runCatching {
                        val n = PdfTools.compress(this, src, out, levels[level])
                        val before = src.length(); val after = out.length()
                        if (after >= before * 0.97) L.t("Kein Gewinn: {0} → {1} (die Datei enthält kaum Bilder). Nichts gespeichert.", sizeText(before), sizeText(after))
                        else {
                            addResult(L.t("{0} (klein)", base), out)
                            L.t("{0} Bilder neu gepackt: {1} → {2}", n, sizeText(before), sizeText(after))
                        }
                    }
                    out.delete(); src.delete()
                    main.post {
                        if (dead()) return@post
                        pd.dismiss(); refresh()
                        r.onSuccess { toast(it) }.onFailure { toast(L.t("Komprimieren fehlgeschlagen: {0}", it.deutsch())) }
                    }
                }
            }
        }.setOnDismissListener { if (!started) src.delete() }
    }

    /** Neue PDF erzeugen, in die Bibliothek aufnehmen und öffnen. Speicherort wird beim ersten Speichern gefragt. */
    /** Neue PDF soll in diesem Ordner landen (gesetzt vom „+“ im Ordner, beim Erstellen verbraucht). */
    private var newTarget: NewHere? = null

    private fun build(rawName: String, after: (() -> Unit)? = null, ink: ((String) -> DocState)? = null, make: (File) -> Unit) {
        val target = newTarget; newTarget = null
        val base = rawName.trim().ifEmpty { L.t("Neu {0}", stamp()) }.replace(Regex("[\\\\/:*?\"<>|]"), "_").removeSuffix(".pdf")
        val pd = ui.busy(L.t("Erstelle {0} …", "$base.pdf"))
        net.execute {
            var folderErr: String? = null
            val r = runCatching {
                val out = File.createTempFile("new", ".pdf", cacheDir)
                make(out)
                val sha = store.importFile(out)
                out.delete()
                if (ink != null && store.inkJson(sha) == null) store.saveInk(ink(sha).toJson().toString(), sha)
                // gleicher Name wie ein anderes Dokument: „(2)“ anhängen, sonst liegen zwei gleiche Kacheln nebeneinander
                val taken = store.recents().filter { it.sha != sha }.map { it.name.lowercase() }.toSet()
                var name = "$base.pdf"
                var i = 2
                while (name.lowercase() in taken) name = "$base (${i++}).pdf"
                store.touchRecent("local:$name", name, sha)
                // aus einem Ordner heraus angelegt: gleich dort speichern und damit verbinden
                // klappt das nicht (gleicher Name schon im Ordner, offline …), ist das Dokument trotzdem angelegt: öffnen und sagen,
                // statt „fehlgeschlagen“ zu melden und es still in der Bibliothek liegen zu lassen
                runCatching {
                    if (target?.tree != null && target.docId != null) {
                        val dst = Folders.copyFileInto(this, store.pdfFile(sha), target.tree, target.docId, name)
                        store.touchRecent(dst.toString(), name, sha, dst.toString())
                    } else if (target?.acc != null && target.folder != null) {
                        Nextcloud.uploadNew(this, sha, store.pdfFile(sha), target.folder, name, target.acc)
                    }
                }.onFailure { folderErr = it.deutsch() }
                sha to name
            }
            if (r.isSuccess) runCatching { after?.invoke() }
            main.post {
                if (dead()) return@post
                pd.dismiss()
                r.onSuccess { (sha, name) ->
                    folderErr?.let { toast(L.t("Angelegt, aber nicht im Ordner gespeichert: {0} – beim Speichern Ort wählen", it)) }
                    grid.pause()
                    startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_SHA, sha).putExtra(EditorActivity.EXTRA_NAME, name))
                }.onFailure { toast(L.t("Erstellen fehlgeschlagen: {0}", it.deutsch())) }
            }
        }
    }

    // ---- Kamera: Fotos nacheinander aufnehmen ----

    private val photos = ArrayList<Uri>()
    private var photoFile: File? = null

    private fun takePhoto() {
        val f = File(File(cacheDir, "camera").apply { mkdirs() }, "p${System.currentTimeMillis()}.jpg")
        photoFile = f
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
        val i = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivityForResult(i, REQ_CAMERA) }.onFailure { toast(L.t("Keine Kamera-App gefunden")) }
    }

    private fun onPhotoTaken(ok: Boolean) {
        val f = photoFile
        photoFile = null
        if (ok && f != null && f.length() > 0) Uri.fromFile(f).let { if (it !in photos) photos.add(it) }
        else f?.delete()
        if (photos.isEmpty()) return
        var decided = false
        val dlg = ui.dialog(if (photos.size == 1) L.t("1 Foto") else L.t("{0} Fotos", photos.size), sub = L.t("Noch eins aufnehmen oder die PDF erstellen")) { c, close ->
            ui.button(c, L.t("PDF erstellen"), primary = true) { decided = true; close(); photosDialog(photos.toList()) }
            ui.button(c, L.t("Weiteres Foto")) { decided = true; close(); takePhoto() }
        }
        // verworfen: Fotos gleich löschen
        dlg.setOnDismissListener { if (!decided) { photos.forEach { u -> u.path?.let { File(it).delete() } }; photos.clear() } }
    }

    private fun urisOf(data: Intent?): List<Uri> {
        val out = ArrayList<Uri>()
        data?.clipData?.let { c -> for (i in 0 until c.itemCount) out.add(c.getItemAt(i).uri) }
        if (out.isEmpty()) data?.data?.let { out.add(it) }
        return out
    }

    // =====================================================================
    // WebDAV-Konten (Nextcloud, ownCloud, pCloud, NAS … – beliebig viele)
    // =====================================================================

    /** Wolke: immer die Kontoliste, damit man jederzeit ein weiteres Konto anlegen kann. */
    private fun nextcloud() {
        val accs = Nextcloud.accounts(this)
        when {
            accs.isEmpty() -> setup(null, Nextcloud.newAccountId(this))
            else -> ui.dialog(L.t("WebDAV-Konten")) { box, close ->
                for (a in accs) ui.listRow(box, R.drawable.ic_cloud, a.name, if (Nextcloud.config(this, a.id) == null) L.t("neu anmelden") else null) {
                    close(); openAccount(a.id)
                }
                ui.divider(box)
                ui.listRow(box, R.drawable.ic_add, L.t("Weiteres WebDAV-Konto")) { close(); setup(null, Nextcloud.newAccountId(this)) }
            }
        }
    }

    private fun openAccount(acc: String) {
        val c = Nextcloud.config(this, acc)
        if (c == null) setup(null, acc) else grid.openCloud(acc)
    }

    /** Zugang eines Kontos ([acc]) einrichten oder ändern. */
    private fun setup(old: Nextcloud.Config?, acc: String) {
        // Anmeldung verloren (Schlüssel weg): Server und Benutzer trotzdem vorausfüllen
        val lost = if (old == null) Nextcloud.lastLogin(this, acc) else null
        val pre = old ?: lost
        ui.dialog(if (pre != null) Nextcloud.accountName(this, acc) else L.t("WebDAV verbinden"),
            sub = if (lost != null) L.t("Anmeldung verloren – bitte Passwort neu eingeben") else null) { box, close ->
            val label = ui.field(box, L.t("Name"), if (pre != null) Nextcloud.accountName(this, acc) else "", L.t("z. B. Uni-Cloud"))
            val url = ui.field(box, L.t("Server"), pre?.url ?: "", "https://…", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
            if (pre == null) ui.hint(box, L.t("Nextcloud/ownCloud: Adresse der Cloud genügt. Andere Anbieter (pCloud, Koofr, NAS …): deren WebDAV-Adresse."))
            val user = ui.field(box, L.t("Benutzername"), pre?.user ?: "")
            val pass = ui.field(box, L.t("Passwort"), "", if (old != null) L.t("leer = unverändert") else "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            pass.transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
            val folder = ui.field(box, L.t("Startordner"), pre?.folder ?: "/", "/", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
            ui.button(box, L.t("Verbinden"), primary = true) {
                val c = Nextcloud.Config(url.text.toString().trim(), user.text.toString().trim(),
                    pass.text.toString().ifEmpty { old?.pass ?: "" }, folder.text.toString(), acc = acc)
                // http nur für Test-Server: Emulator-Host, in der Debug-App auch localhost (über USB weitergeleitet)
                val debug = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                val testHost = c.url.startsWith("http://10.0.2.2") || debug && (c.url.startsWith("http://localhost") || c.url.startsWith("http://127.0.0.1"))
                if (!c.url.startsWith("https://") && !testHost) { toast(L.t("Bitte die https://-Adresse eingeben")); return@button }
                val pd = ui.busy(L.t("Verbinde …"))
                net.execute {
                    val r = runCatching { Nextcloud.probe(c.copy(url = c.url.trimEnd('/'), folder = Nextcloud.normFolder(c.folder))) }
                    main.post {
                        if (dead()) return@post
                        pd.dismiss()
                        r.onSuccess { (found, info) ->
                            Nextcloud.save(this, found)
                            Nextcloud.setAccountName(this, acc, label.text.toString())
                            close(); toast(L.t("Verbunden: {0}", info)); refresh()
                            Nextcloud.config(this, acc)?.let { browse(it, it.folder) }
                        }.onFailure { toast(L.t("Verbindung fehlgeschlagen: {0}", it.deutsch())) }
                    }
                }
            }
            if (pre != null) ui.button(box, L.t("Abmelden")) {
                close()
                val accName = Nextcloud.accountName(this, acc)
                ui.confirm(L.t("Abmelden?"), L.t("„{0}“ wird auf diesem Gerät abgemeldet. Die Dateien auf dem Server bleiben, wie sie sind.", accName),
                    L.t("Abmelden"), danger = true) {
                    Nextcloud.forget(this, acc); toast(L.t("{0} abgemeldet", accName)); refresh()
                }
            }
            ui.divider(box)
            if (pre != null) ui.listRow(box, R.drawable.ic_add, L.t("Weiteres WebDAV-Konto")) { close(); setup(null, Nextcloud.newAccountId(this)) }
            ui.listRow(box, R.drawable.ic_folder, L.t("Lieber über eine Cloud-App"), L.t("Ordner verknüpfen (z. B. Nextcloud-App)")) { close(); addFolder() }
        }
    }

    private fun browse(c: Nextcloud.Config, folder: String) {
        val pd = ui.busy(L.t("Lade {0} …", folder))
        net.execute {
            val r = runCatching { Nextcloud.list(c, folder) }
            main.post {
                if (dead()) return@post
                pd.dismiss()
                r.onFailure { e ->
                    ui.confirm(Nextcloud.accountName(this, c.acc), e.message ?: e.javaClass.simpleName, L.t("Zugang ändern"), no = L.t("Schließen")) { setup(c, c.acc) }
                }.onSuccess { entries ->
                    val shown = entries.filter { it.dir && !it.name.startsWith(".") || it.name.endsWith(".pdf", true) }
                    ui.dialog(Nextcloud.accountName(this, c.acc), sub = folder, width = 440) { box, close ->
                        if (folder != "/") ui.listRow(box, R.drawable.ic_back, L.t("Übergeordneter Ordner")) {
                            close(); browse(c, folder.substringBeforeLast('/').ifEmpty { "/" })
                        }
                        if (shown.isEmpty()) ui.hint(box, L.t("Keine PDFs in diesem Ordner"))
                        for (e in shown) {
                            if (e.dir) ui.listRow(box, R.drawable.ic_folder, e.name) { close(); browse(c, e.path) }
                            else ui.listRow(box, R.drawable.ic_file, e.name, "${e.size / 1024} kB") { close(); download(c, e) }
                                .setOnLongClickListener { close(); cloudFileMenu(c, e, folder) { browse(c, folder) }; true }
                        }
                        ui.divider(box)
                        ui.listRow(box, R.drawable.ic_settings, L.t("Zugang ändern")) { close(); setup(c, c.acc) }
                    }
                }
            }
        }
    }

    /**
     * Nextcloud-Datei öffnen. Eigene Kopie vorhanden und auf dem Server unverändert (ETag wie beim Herunterladen
     * bzw. letzten Hochladen) → direkt die Kopie öffnen. Ohne Netz → ebenfalls die Kopie, mit Hinweis.
     */
    private fun download(c: Nextcloud.Config, e: Nextcloud.Entry) {
        val pd = ui.busy(L.t("Lade {0} …", e.name))
        net.execute {
            val sha = Nextcloud.shaFor(this, e.path, c.acc)?.takeIf { store.pdfFile(it).exists() }
            val l = sha?.let { Nextcloud.link(this, it) }
            val same = l != null && e.etag != null && (e.etag == l.origEtag || e.etag == l.pdfEtag)
            val recent = sha?.let { store.recent(it) }
            if (sha != null && same) {
                main.post { if (dead()) return@post; pd.dismiss(); openLocal(sha, recent, e.name) }
                return@execute
            }
            // Server-Anzeigenamen bereinigen: Pfadtrenner/„..“ dürfen nicht aus dem Cache-Ordner führen
            val fName = e.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").let { if (it.isEmpty() || it == "." || it == "..") "datei.pdf" else it }
            val f = File(File(cacheDir, "nc").apply { mkdirs() }, fName)
            val r = runCatching { Nextcloud.download(c, e.path, f) to f }
            main.post {
                if (dead()) return@post
                pd.dismiss()
                r.onSuccess { (etag, file) ->
                    if (!file.exists()) { toast(L.t("Datei nicht mehr auf dem Server")); return@onSuccess }
                    grid.pause()
                    startActivity(Intent(this, EditorActivity::class.java)
                        .putExtra(EditorActivity.EXTRA_NC_FILE, file.absolutePath)
                        .putExtra(EditorActivity.EXTRA_NC_PATH, e.path)
                        .putExtra(EditorActivity.EXTRA_NC_ETAG, etag)
                        .putExtra(EditorActivity.EXTRA_NC_ACC, c.acc))
                }.onFailure { x ->
                    if (sha != null && x is java.io.IOException) { toast(L.t("Offline – lokale Kopie")); openLocal(sha, recent, e.name) }
                    else toast(L.t("Download fehlgeschlagen: {0}", x.message))
                }
            }
        }
    }

    /** Eigene Kopie eines Dokuments öffnen (aus der Bibliothek oder per SHA). */
    private fun openLocal(sha: String, r: Store.Recent?, name: String) {
        if (r != null) openRecent(r)
        else { grid.pause(); startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_SHA, sha).putExtra(EditorActivity.EXTRA_NAME, name)) }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val d = ui.d
            fun px(v: Float) = (v * d).toInt()
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@LibraryActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = px(64f)
                setPadding(px(8f), px(10f), px(4f), px(10f))
                background = getDrawable(R.drawable.bar_button)
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_file); imageTintList = ColorStateList.valueOf(Ui.TEXT2)
                    setPadding(px(10f), px(10f), px(10f), px(10f))
                    background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE) }
                }, LinearLayout.LayoutParams(px(40f), px(40f)))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(px(16f), 0, px(8f), 0)
                    addView(TextView(context).apply { textSize = 15f; setTextColor(Ui.TEXT); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
                    addView(TextView(context).apply { textSize = 13f; setTextColor(Ui.MUTED); maxLines = 1; setPadding(0, px(2f), 0, 0) })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_more); imageTintList = ColorStateList.valueOf(Ui.MUTED)
                    setPadding(px(12f), px(12f), px(12f), px(12f))
                    background = getDrawable(R.drawable.bar_button)
                    contentDescription = L.t("Mehr")
                }, LinearLayout.LayoutParams(px(44f), px(44f)))
            }
            val r = items[position]
            (row.getChildAt(0) as ImageView).apply {
                imageTintList = ColorStateList.valueOf(Ui.TEXT2)
                background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE) }
            }
            val texts = row.getChildAt(1) as LinearLayout
            (texts.getChildAt(0) as TextView).apply { text = r.name.removeSuffix(".pdf"); setTextColor(Ui.TEXT) }
            // Statuszeile kommt aus dem Hintergrund (refresh); bis dahin nur die Zeit
            (texts.getChildAt(1) as TextView).apply { text = metas[r.sha] ?: relTime(r.opened); setTextColor(Ui.MUTED) }
            (row.getChildAt(2) as ImageView).imageTintList = ColorStateList.valueOf(Ui.MUTED)
            row.getChildAt(2).setOnClickListener { rowMenu(r) }
            return row
        }
    }

    /** Kachel: wo die PDF liegt, bis wohin gelesen, Warnpunkt bei „nur in der App“ / „nicht gespeichert“. Läuft im Hintergrund. */
    private fun tileStatus(r: Store.Recent): TileStatus {
        val ep = getSharedPreferences("editor", MODE_PRIVATE)
        val link = Nextcloud.link(this, r.sha)
        val saf = (r.exportUri ?: r.uri).takeIf { it.startsWith("content:") }?.let(Uri::parse)
        val (icon, name) = when {
            link != null -> R.drawable.ic_cloud to Nextcloud.accountName(this, link.acc)
            saf != null && saf.authority?.let { it == "com.android.externalstorage.documents" || it.startsWith("com.android.providers.") } == false ->
                R.drawable.ic_folder to (Folders.containing(this, saf)?.let { Folders.name(this, it) } ?: L.t("Cloud-App"))
            r.exportUri != null || r.uri.startsWith("content:") -> R.drawable.ic_device to L.t("Gerät")
            else -> null to null
        }
        val pages = ep.getInt("pages_${r.sha}", 0)
        val page = if (pages > 1) L.t("S. {0}/{1}", ep.getInt("page_${r.sha}", 0) + 1, pages) else null
        val st = saveState(r, link != null)?.takeIf { it.second != Ui.MUTED }   // „PDF folgt“ ist kein Alarm: kein grauer Punkt auf der Kachel
        return TileStatus(icon, name, page, st?.second, st?.first)
    }

    /** Speicherstand wie die Pille im Editor: „gespeichert“ (grün), „PDF folgt“ (grau), Warnung (orange); null = keine Notizen. */
    private fun saveState(r: Store.Recent, nc: Boolean): Pair<String, Int>? {
        if (!store.hasInk(r.sha)) return null
        val ep = getSharedPreferences("editor", MODE_PRIVATE)
        return when {
            r.exportUri == null && !nc -> if (ep.getBoolean("canvas_${r.sha}", false)) L.t("Leinwand") to Ui.MUTED
                else if (ep.getBoolean("keepInApp_${r.sha}", false)) L.t("nur in der App") to Ui.MUTED else L.t("nur in der App") to Ui.WARN
            ep.getBoolean("pdfDirty_${r.sha}", false) && ep.getBoolean("saveBlocked_${r.sha}", false) -> L.t("PDF wartet auf dich") to Ui.WARN
            // mit automatischem Speichern ist das kein Alarm
            ep.getBoolean("pdfDirty_${r.sha}", false) -> if (ep.getBoolean("autoPdf", true)) L.t("PDF folgt") to Ui.MUTED else L.t("nicht gespeichert") to Ui.WARN
            else -> L.t("gespeichert") to Ui.POSITIVE
        }
    }

    /** Ersteinrichtung (nur bei einer ganz frischen App): Stift?, Design, wo liegen die PDFs. */
    private fun welcome() {
        val ep = getSharedPreferences("editor", MODE_PRIVATE)
        fun places() = ui.dialog(L.t("Wo liegen deine PDFs?"), sub = L.t("3 / 3 – geht auch später über „Neu / Öffnen“")) { c, close ->
            ui.listRow(c, R.drawable.ic_folder, L.t("Ordner verknüpfen"), L.t("Auf dem Gerät oder in einer Cloud-App (z. B. Nextcloud, Google Drive)")) { close(); addFolder() }
            ui.listRow(c, R.drawable.ic_cloud, L.t("WebDAV verbinden"), L.t("Nextcloud, ownCloud, pCloud, NAS …")) { close(); setup(null, Nextcloud.newAccountId(this)) }
            ui.listRow(c, R.drawable.ic_folder_open, L.t("Einfach eine PDF öffnen"), null) { close(); openPdf() }
            ui.listRow(c, R.drawable.ic_file_add, L.t("Neue PDF"), L.t("Karo, Linien …")) { close(); notebookDialog() }
            ui.button(c, L.t("Später")) { close() }
        }
        fun design() = ui.dialog(L.t("Hell oder dunkel?"), sub = "2 / 3") { c, close ->
            fun pick(mode: String) {
                ep.edit().putString("nightMode", mode).apply()
                Ui.load(this); compactHeader(); applyTheme(); refresh()
                close(); places()
            }
            ui.listRow(c, R.drawable.ic_theme_auto, L.t("Wie Android"), L.t("folgt der Einstellung des Geräts")) { pick("system") }
            ui.listRow(c, R.drawable.ic_sun, L.t("Hell"), null) { pick("off") }
            ui.listRow(c, R.drawable.ic_moon, L.t("Dunkel"), L.t("auch die Seiten – einzelne PDFs lassen sich später hell stellen")) { pick("on") }
        }
        ui.dialog(L.t("Willkommen bei PDF Canvas"), sub = "1 / 3") { c, close ->
            ui.hint(c, L.t("Schreibst du mit einem Stift?"))
            ui.listRow(c, R.drawable.ic_pen, L.t("Ja, mit Stift"), L.t("Finger schieben und zoomen nur, schreiben tut der Stift")) {
                ep.edit().putBoolean("fingerDraws", false).putBoolean("stylusSeen", true).apply(); close(); design()
            }
            ui.listRow(c, R.drawable.ic_touch, L.t("Nein, mit dem Finger"), L.t("Ein Finger schreibt, zwei schieben und zoomen")) {
                ep.edit().putBoolean("fingerDraws", true).apply(); close(); design()
            }
        }
    }

    /** „vor 16 Min. · ● gespeichert · Nextcloud“ – gleicher Speicherstand wie die Pille im Editor. Läuft im Hintergrund. */
    private fun meta(r: Store.Recent): CharSequence {
        val t = SpannableStringBuilder(relTime(r.opened).toString())
        val nc = Nextcloud.link(this, r.sha) != null
        val status = saveState(r, nc)
        if (status != null) {
            t.append("  ·  ")
            val a = t.length; t.append("● ")
            t.setSpan(ForegroundColorSpan(status.second), a, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            t.append(status.first)
        }
        val l = if (nc) Nextcloud.link(this, r.sha) else null
        if (l != null) t.append("  ·  ").append(Nextcloud.accountName(this, l.acc))
        // gespeichert in einem verknüpften Ordner: dessen Namen zeigen
        else r.exportUri?.let(Uri::parse)?.let { Folders.containing(this, it) }?.let { t.append("  ·  ${Folders.name(this, it)}") }
        return t
    }

    companion object {
        private const val REQ_OPEN = 3
        private const val REQ_IMAGES = 4
        private const val REQ_MERGE = 5
        private const val REQ_CAMERA = 6
        private const val REQ_TREE = 7
        private const val REQ_TEMPLATE = 8
        private const val REQ_SPLIT = 9
        private const val REQ_COMPRESS = 10
        private const val REQ_TOOL = 11
        private const val REQ_SAVE = 12
    }
}

/** „gerade eben“, „vor 20 Min.“, „vor 3 Std.“, „gestern, 14:03“, „Mo., 23.11.“ – in der Sprache der App (L). */
internal fun relTime(t: Long, now: Long = System.currentTimeMillis()): String {
    val min = (now - t) / 60_000
    val cal = java.util.Calendar.getInstance().apply { timeInMillis = now }
    val then = java.util.Calendar.getInstance().apply { timeInMillis = t }
    fun sameDay(a: java.util.Calendar, b: java.util.Calendar) = a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) &&
        a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR)
    val de = L.locale
    return when {
        min < 1 -> L.t("gerade eben")
        min < 60 -> L.t("vor {0} Min.", min)
        sameDay(cal, then) -> L.t("vor {0} Std.", min / 60)
        sameDay(java.util.Calendar.getInstance().apply { timeInMillis = now; add(java.util.Calendar.DAY_OF_YEAR, -1) }, then) ->
            L.t("gestern, {0}", java.text.SimpleDateFormat(if (L.en) "h:mm a" else "HH:mm", de).format(java.util.Date(t)))
        min < 7 * 24 * 60 -> java.text.SimpleDateFormat(if (L.en) "EEE M/d" else "EE d.M.", de).format(java.util.Date(t))
        cal.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR) -> java.text.SimpleDateFormat(if (L.en) "MMM d" else "d. MMM", de).format(java.util.Date(t))
        else -> java.text.SimpleDateFormat(if (L.en) "M/d/yyyy" else "d.M.yyyy", de).format(java.util.Date(t))
    }
}
