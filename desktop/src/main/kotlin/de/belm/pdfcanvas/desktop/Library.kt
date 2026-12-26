package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Nextcloud
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.deutsch
import de.belm.pdfcanvas.relTime
import de.belm.pdfcanvas.searchFold
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.File
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.JViewport
import javax.swing.Scrollable
import javax.swing.SwingWorker
import kotlin.math.min

/**
 * Startseite wie die Bibliothek der App (LibraryActivity/LibraryGrid): Kopfleiste mit Suche und „Neu / Öffnen ▾“,
 * darunter Angeheftet, Zuletzt geöffnet (Kacheln mit Vorschau samt Notizen, „S. 12/40“) und Ordner –
 * am PC verknüpfte Ordner der Festplatte und die WebDAV-Konten. Ordner anklicken = hineingehen, Pfad oben zum Zurückspringen.
 * Angeheftet und Sortierung stehen unter denselben Schlüsseln wie in der App („library“: pins, sort).
 */
class Library internal constructor(private val ctx: Context, private val store: Store, private val act: Actions, start: Loc = Loc.Home) : JPanel(BorderLayout()) {
    class Actions(
        val openRecent: (Store.Recent) -> Unit,
        val openFile: (File) -> Unit,
        val openCloud: (acc: String, path: String) -> Unit,
        val chooseFile: () -> Unit,
        val newNotebook: () -> Unit,
        /** Datei auf dem Server wählen (meldet bei Bedarf erst an). */
        val pickCloud: () -> Unit,
        /** WebDAV anmelden; null = abgebrochen. */
        val login: () -> String?,
        /** PDF-Werkzeuge (Menü unter dem Knopf). */
        val tools: (Component) -> Unit,
        val settings: (Component) -> Unit,
    )

    internal sealed class Loc {
        object Home : Loc()
        class Dir(val dir: File, val root: File) : Loc()
        class Cloud(val acc: String, val folder: String) : Loc()
    }

    private val prefs = ctx.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val ep = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
    private val thumbDir = File(ctx.cacheDir, "thumbs")
    internal var loc = start; private set
    private var query = ""
    private var sort = prefs.getInt("sort", 0)
    private var sortRev = prefs.getBoolean("sortRev", false)
    /** Hintergrund-Listen (Ordner, Server) gehören nur zur Ansicht, für die sie gestartet wurden. */
    private var gen = 0
    private val column = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false }
    private val page = Page()
    private val search = JTextField()

    init {
        add(header(), BorderLayout.NORTH)
        add(JScrollPane(page).apply {
            border = BorderFactory.createEmptyBorder(); viewport.background = Theme.BG
            verticalScrollBar.unitIncrement = 24
        }, BorderLayout.CENTER)
        rebuild()
    }

    // ---------------------------------------------------------------- Kopfleiste

    private fun header(): JComponent {
        val h = JPanel(BorderLayout()).apply {
            background = Theme.DEEP
            border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.LINE), BorderFactory.createEmptyBorder(12, PAD, 12, PAD))
        }
        h.add(JLabel("PDF Canvas").apply { font = font.deriveFont(Font.BOLD, 19f); foreground = Theme.TEXT }, BorderLayout.WEST)
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply { isOpaque = false }
        search.apply {
            putClientProperty("JTextField.placeholderText", L.t("Suchen"))
            putClientProperty("JTextField.leadingIcon", LineIcon.search().apply { fg = { Theme.MUTED } })
            putClientProperty("JTextField.showClearButton", true)
            putClientProperty("JComponent.roundRect", true)
            toolTipText = L.t("Suchen") + "  (" + L.t("Strg") + "+F)"
            document.addDocumentListener(object : javax.swing.event.DocumentListener {
                fun ch() { query = text.trim().replace(Regex("\\s+"), " "); rebuild() }
                override fun insertUpdate(e: javax.swing.event.DocumentEvent?) = ch()
                override fun removeUpdate(e: javax.swing.event.DocumentEvent?) = ch()
                override fun changedUpdate(e: javax.swing.event.DocumentEvent?) = ch()
            })
        }
        right.add(iconButton(LineIcon.cloud().apply { fg = { Theme.TEXT2 } }, "WebDAV – " + L.t("Datei auf dem Server öffnen")) { act.pickCloud() })
        right.add(iconButton(LineIcon.toolbox().apply { fg = { Theme.TEXT2 } }, L.t("PDF-Werkzeuge")) { act.tools(it) })
        right.add(iconButton(LineIcon.sliders().apply { fg = { Theme.TEXT2 } }, L.t("Einstellungen")) { act.settings(it) })
        right.add(PrimaryButton(L.t("Neu / Öffnen ▾"), LineIcon.file(18)) { b -> newMenu().show(b, 0, b.height + 4) })
        h.add(right, BorderLayout.EAST)
        // das Suchfeld nimmt, was zwischen Name und Knöpfen frei ist
        h.add(object : JPanel(null) {
            init { isOpaque = false; add(search) }
            override fun doLayout() { val w = min(width - 20, 260); search.setBounds(width - w, (height - 38) / 2, w, 38) }
        }, BorderLayout.CENTER)
        return h
    }

    fun focusSearch() { search.requestFocusInWindow(); search.selectAll() }

    private fun newMenu() = JPopupMenu().apply {
        fun item(t: String, icon: javax.swing.Icon?, key: String? = null, run: () -> Unit) = add(JMenuItem(t, icon).apply {
            key?.let { accelerator = javax.swing.KeyStroke.getKeyStroke(it) }; addActionListener { run() }
        })
        item(L.t("PDF öffnen …"), LineIcon.open(), "ctrl O") { act.chooseFile() }
        item(L.t("Leeres Heft …"), LineIcon.file()) { act.newNotebook() }
        item(L.t("Datei auf dem Server öffnen …"), LineIcon.cloud(), "ctrl shift O") { act.pickCloud() }
        addSeparator()
        item(L.t("Ordner verknüpfen …"), LineIcon.add()) { addFolder() }
    }

    private fun iconButton(icon: javax.swing.Icon, tip: String, run: (Component) -> Unit) = JButton(icon).apply {
        putClientProperty("JButton.buttonType", "toolBarButton")
        toolTipText = tip; getAccessibleContext().accessibleName = tip
        preferredSize = Dimension(40, 38)
        addActionListener { run(this) }
    }

    // ---------------------------------------------------------------- Aufbau

    fun rebuild() {
        gen++
        column.removeAll()
        topRow()
        when (val l = loc) {
            is Loc.Home -> home()
            is Loc.Dir -> dir(l)
            is Loc.Cloud -> cloud(l)
        }
        column.revalidate(); page.revalidate(); page.repaint()
    }

    private fun go(l: Loc) {
        loc = l
        // die Suche galt der alten Ansicht: sonst zeigte der Ordner „Mathe“ nach der Suche „Mathe“ nichts an (das Leeren baut neu auf)
        if (search.text.isNotEmpty()) search.text = "" else rebuild()
        (page.parent as? JViewport)?.viewPosition = java.awt.Point(0, 0)
    }

    private fun matches(name: String) = query.isEmpty() || searchFold(query).split(' ').all { searchFold(name).contains(it, ignoreCase = true) }

    private fun recents() = store.recents().filter { it.uri.startsWith("file:") || it.uri.startsWith("nextcloud:") }

    private fun pins(): List<String> = runCatching {
        org.json.JSONArray(prefs.getString("pins", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } }
    }.getOrDefault(emptyList())

    private fun togglePin(sha: String) {
        val p = pins().toMutableList()
        if (!p.remove(sha)) p.add(0, sha)
        prefs.edit().putString("pins", org.json.JSONArray(p).toString()).apply()
        rebuild()
    }

    /** Verknüpfte Ordner am PC: einfach Pfade. */
    private fun folders(): List<File> = runCatching {
        org.json.JSONArray(prefs.getString("pcFolders", "[]")).let { a -> (0 until a.length()).map { File(a.getString(it)) } }
    }.getOrDefault(emptyList())

    private fun saveFolders(l: List<File>) { prefs.edit().putString("pcFolders", org.json.JSONArray(l.map { it.absolutePath }).toString()).apply() }

    private fun addFolder() {
        val fc = JFileChooser().apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; dialogTitle = L.t("Ordner verknüpfen") }
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return
        val d = fc.selectedFile.absoluteFile
        if (folders().none { it == d }) saveFolders(folders() + d)
        go(Loc.Home)
    }

    private fun topRow() {
        val row = JPanel(BorderLayout()).apply { isOpaque = false; alignmentX = 0f; border = BorderFactory.createEmptyBorder(0, 0, 4, 0) }
        val crumbs = JPanel(FlowLayout(FlowLayout.LEFT, 0, 8)).apply { isOpaque = false }
        fun crumb(t: String, current: Boolean, go: (() -> Unit)?) {
            if (crumbs.componentCount > 0) crumbs.add(JLabel("  ›  ").apply { foreground = Theme.MUTED; font = font.deriveFont(15f) })
            crumbs.add(JLabel(t).apply {
                font = font.deriveFont(if (current) Font.BOLD else Font.PLAIN, 16f)
                foreground = if (current) Theme.TEXT else Theme.TEXT2
                if (go != null) {
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    addMouseListener(object : MouseAdapter() { override fun mouseClicked(e: MouseEvent) { go() } })
                }
            })
        }
        when (val l = loc) {
            is Loc.Home -> crumb(L.t("Bibliothek"), true, null)
            is Loc.Dir -> {
                crumb(L.t("Bibliothek"), false) { go(Loc.Home) }
                val chain = generateSequence(l.dir) { if (it == l.root) null else it.parentFile }.toList().reversed()
                chain.forEachIndexed { i, f -> crumb(f.name.ifEmpty { f.path }, i == chain.size - 1, if (i == chain.size - 1) null else { { go(Loc.Dir(f, l.root)) } }) }
            }
            is Loc.Cloud -> {
                crumb(L.t("Bibliothek"), false) { go(Loc.Home) }
                val root = Nextcloud.folder(ctx, l.acc)
                crumb(Nextcloud.accountName(ctx, l.acc), l.folder == root, if (l.folder == root) null else { { go(Loc.Cloud(l.acc, root)) } })
                val rel = l.folder.removePrefix(root).trim('/').split('/').filter { it.isNotEmpty() }
                rel.forEachIndexed { i, n ->
                    val p = root.trimEnd('/') + "/" + rel.take(i + 1).joinToString("/")
                    crumb(n, i == rel.size - 1, if (i == rel.size - 1) null else { { go(Loc.Cloud(l.acc, p)) } })
                }
            }
        }
        row.add(crumbs, BorderLayout.WEST)
        row.maximumSize = Dimension(Int.MAX_VALUE, 38)
        column.add(row)
        // ganz leer: nichts zu sortieren
        if (loc is Loc.Home && isEmpty()) return
        // Pfeil zeigt die Richtung; dieselbe Wahl nochmal anklicken dreht sie um (wie die App)
        val labels = listOf(L.t("Geöffnet"), L.t("Geändert"), L.t("Name")).mapIndexed { i, t -> if (i != sort) t else t + if ((i == 2) != sortRev) " ↑" else " ↓" }
        row.add(Segmented(labels, sort) { i ->
            if (i == sort) sortRev = !sortRev else { sort = i; sortRev = false }
            prefs.edit().putInt("sort", sort).putBoolean("sortRev", sortRev).apply()
            rebuild()
        }, BorderLayout.EAST)
    }

    private fun isEmpty() = recents().isEmpty() && folders().isEmpty() && Nextcloud.accounts(ctx).none { Nextcloud.config(ctx, it.id) != null }

    private fun section(t: String) = column.add(JLabel(t).apply {
        foreground = Theme.MUTED; font = font.deriveFont(13f); alignmentX = 0f
        // rechts Luft: auf einem Bildschirm mit anderer Skalierung läuft dieselbe Schrift ein paar Pixel breiter als gemessen
        border = BorderFactory.createEmptyBorder(22, 0, 2, 16)
    })

    private fun note(t: String) = column.add(JLabel(t).apply {
        foreground = Theme.TEXT2; alignmentX = 0f; border = BorderFactory.createEmptyBorder(18, 0, 8, 16)
    })

    private fun tiles(list: List<Tile>) {
        if (list.isEmpty()) return
        column.add(TileGrid(list))
    }

    private fun modified(r: Store.Recent) = maxOf(store.inkSavedAt(r.sha), store.pdfFile(r.sha).lastModified())

    private fun <T> sorted(items: List<T>, name: (T) -> String, opened: (T) -> Long, changed: (T) -> Long): List<T> {
        val cmp: Comparator<T> = when (sort) {
            0 -> compareByDescending(opened)
            1 -> compareByDescending(changed)
            else -> compareBy { name(it).lowercase() }
        }
        return items.sortedWith(if (sortRev) cmp.reversed() else cmp)
    }

    private fun home() {
        if (isEmpty()) { emptyState(); return }
        val all = recents()
        val accounts = Nextcloud.accounts(ctx).filter { Nextcloud.config(ctx, it.id) != null }
        val dirs = folders()
        val shown = all.filter { matches(it.name.removeSuffix(".pdf")) }
        val pinned = pins()
        val pinItems = pinned.mapNotNull { sha -> shown.firstOrNull { it.sha == sha } }
        val rest = sorted(shown.filter { it.sha !in pinned }, { it.name }, { it.opened }, { modified(it) })
        if (pinItems.isNotEmpty()) { section(L.t("Angeheftet")); tiles(pinItems.map(::recentTile)) }
        if (rest.isNotEmpty()) { section(L.t("Zuletzt geöffnet")); tiles(rest.map(::recentTile)) }
        val folderTiles = dirs.filter { matches(it.name) }.map(::folderTile) +
            accounts.filter { matches(Nextcloud.accountName(ctx, it.id)) }.map(::accountTile)
        if (query.isNotEmpty() && shown.isEmpty() && folderTiles.isEmpty()) { note(L.t("Keine Treffer")); return }
        if (folderTiles.isEmpty() && query.isNotEmpty()) return
        section(L.t("Ordner"))
        tiles(folderTiles + if (query.isEmpty()) listOf(Tile(L.t("Ordner verknüpfen"), Tile.Kind.ADD).apply { onClick = { addFolder() } }) else emptyList())
    }

    /** Ganz neu: wie der leere Start der App – Öffnen, leeres Heft, Ordner verknüpfen, WebDAV. */
    private fun emptyState() {
        val box = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false; alignmentX = 0f; border = BorderFactory.createEmptyBorder(80, 16, 40, 16) }
        fun center(c: JComponent) = c.apply { alignmentX = 0.5f }
        box.add(center(object : JComponent() {
            init { preferredSize = Dimension(76, 76); maximumSize = preferredSize }
            override fun paintComponent(g0: Graphics) {
                val g = g0 as Graphics2D; g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.color = Theme.TILE; g.fill(RoundRectangle2D.Float(0f, 0f, 76f, 76f, 20f, 20f))
                LineIcon.file(36).apply { fg = { Theme.TEXT2 } }.paintIcon(this, g, 20, 20)
            }
        }))
        box.add(javax.swing.Box.createVerticalStrut(18))
        box.add(center(JLabel(L.t("Öffne eine PDF oder lege ein leeres Heft an")).apply { font = font.deriveFont(Font.BOLD, 16f); foreground = Theme.TEXT }))
        box.add(javax.swing.Box.createVerticalStrut(6))
        box.add(center(JLabel(L.t("Deine Notizen bleiben in PDF Canvas und kommen beim Speichern in die PDF.")).apply { foreground = Theme.TEXT2 }))
        box.add(javax.swing.Box.createVerticalStrut(22))
        val row = JPanel(FlowLayout(FlowLayout.CENTER, 10, 0)).apply { isOpaque = false }
        row.add(PrimaryButton(L.t("PDF öffnen")) { act.chooseFile() })
        row.add(JButton(L.t("Leeres Heft")).apply { preferredSize = Dimension(preferredSize.width + 16, 38); addActionListener { act.newNotebook() } })
        box.add(center(row))
        box.add(javax.swing.Box.createVerticalStrut(10))
        val row2 = JPanel(FlowLayout(FlowLayout.CENTER, 10, 0)).apply { isOpaque = false }
        row2.add(JButton(L.t("Ordner verknüpfen")).apply { preferredSize = Dimension(preferredSize.width + 16, 38); addActionListener { addFolder() } })
        row2.add(JButton(L.t("WebDAV verbinden")).apply { preferredSize = Dimension(preferredSize.width + 16, 38); addActionListener { if (act.login() != null) rebuild() } })
        box.add(center(row2))
        column.add(box)
    }

    // ---------------------------------------------------------------- Kacheln

    private fun pageBadge(sha: String): String? {
        val pages = ep.getInt("pages_$sha", 0)
        return if (pages > 1) L.t("S. {0}/{1}", ep.getInt("page_$sha", 0) + 1, pages) else null
    }

    private fun recentTile(r: Store.Recent): Tile {
        val t = Tile(r.name.removeSuffix(".pdf"), Tile.Kind.PDF)
        t.sub = relTime(r.opened)
        t.badge = pageBadge(r.sha)
        t.cloud = r.uri.startsWith("nextcloud:")
        t.pinned = r.sha in pins()
        t.toolTipText = r.name + "\n" + where(r)
        thumbOf(t, r.sha)
        t.onClick = { act.openRecent(r) }
        t.onMenu = { c, x, y -> recentMenu(r).show(c, x, y) }
        return t
    }

    private fun where(r: Store.Recent) = if (r.uri.startsWith("nextcloud:")) "WebDAV · " + r.uri.substringAfterLast(':').substringBeforeLast('/')
        else File(r.uri.removePrefix("file:")).parent ?: ""

    /** Vorschau eines Dokuments der Bibliothek: erste Seite samt Notizen; neuer Schlüssel, sobald sich Notizen oder PDF ändern. */
    private fun thumbOf(t: Tile, sha: String) {
        val pdf = store.shownPdf(sha)
        val key = "r_${sha}_${store.inkSavedAt(sha)}_${pdf.lastModified()}"
        t.image = Thumbs.get(thumbDir, key, { Thumbs.render(pdf, File(ctx.filesDir, "img")) { n -> store.loadInk(sha, n) } }) { t.image = it; t.repaint() }
    }

    private fun recentMenu(r: Store.Recent) = JPopupMenu().apply {
        val pinned = r.sha in pins()
        add(JMenuItem(if (pinned) L.t("Nicht mehr anheften") else L.t("Anheften")).apply { addActionListener { togglePin(r.sha) } })
        add(JMenuItem(L.t("Umbenennen …")).apply {
            toolTipText = L.t("nur in der Bibliothek")
            addActionListener {
                val n = JOptionPane.showInputDialog(this@Library, L.t("Name"), r.name.removeSuffix(".pdf"))?.trim()
                if (!n.isNullOrEmpty()) { store.renameRecent(r.sha, if (r.name.endsWith(".pdf", true) && !n.endsWith(".pdf", true)) "$n.pdf" else n); rebuild() }
            }
        })
        if (r.uri.startsWith("file:")) add(JMenuItem(L.t("Im Ordner zeigen")).apply { addActionListener { reveal(File(r.uri.removePrefix("file:"))) } })
        addSeparator()
        add(JMenuItem(L.t("Aus der Liste entfernen …")).apply {
            addActionListener {
                if (DocSession.inUse(ctx, r.sha)) { JOptionPane.showMessageDialog(this@Library, L.t("Das Dokument ist gerade offen. Schließ zuerst seinen Tab.")); return@addActionListener }
                // am PC räumt niemand den Papierkorb nach 30 Tagen auf: die Notizen bleiben dort, bis man sie selbst löscht
                val msg = L.t("Die Notizen zu „{0}“ kommen in den Papierkorb (Einstellungen oben rechts › Papierkorb) und lassen sich dort zurückholen. Original-PDF und gespeicherte annotierte PDFs bleiben unangetastet.", r.name.removeSuffix(".pdf"))
                if (JOptionPane.showConfirmDialog(this@Library, msg, L.t("Aus der Liste entfernen?"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION) {
                    CloudDialogs.busy(this@Library, L.t("Entferne …")) { store.forget(r.sha) }.onFailure {
                        JOptionPane.showMessageDialog(this@Library, L.t("Fehlgeschlagen: {0}", it.deutsch()))
                    }
                    rebuild()
                }
            }
        })
    }

    private fun reveal(f: File) {
        runCatching {
            if (System.getProperty("os.name", "").startsWith("Windows")) ProcessBuilder("explorer.exe", "/select,", f.absolutePath).start()
            else java.awt.Desktop.getDesktop().open(if (f.isDirectory) f else f.parentFile)
        }
    }

    private fun folderTile(d: File): Tile {
        val t = Tile(d.name.ifEmpty { d.path }, Tile.Kind.FOLDER)
        fun show(there: Boolean) { t.sub = if (there) (d.parentFile?.path ?: "") else L.t("nicht gefunden"); t.warn = !there; t.dim = !there; t.repaint() }
        show(present[d] != false)
        // im Hintergrund nachsehen: ein abgeschaltetes Netzlaufwerk antwortet viele Sekunden nicht, so lange stand das Fenster
        if (asking.add(d)) kotlin.concurrent.thread(isDaemon = true, name = "ordner") {
            present[d] = d.isDirectory; asking -= d
            javax.swing.SwingUtilities.invokeLater { show(present[d] != false) }
        }
        t.toolTipText = d.path
        t.onClick = { go(Loc.Dir(d, d)) }
        t.onMenu = { c, x, y ->
            JPopupMenu().apply {
                if (present[d] != false) add(JMenuItem(L.t("Im Explorer öffnen")).apply { addActionListener { reveal(d) } })
                add(JMenuItem(L.t("Aus der Bibliothek entfernen …")).apply {
                    addActionListener {
                        if (JOptionPane.showConfirmDialog(this@Library, L.t("„{0}“ verschwindet aus der Bibliothek. Die Dateien bleiben, wo sie sind.", t.title),
                                L.t("Ordner entfernen?"), JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) { saveFolders(folders().filter { it != d }); rebuild() }
                    }
                })
            }.show(c, x, y)
        }
        return t
    }

    private fun accountTile(a: Nextcloud.Account): Tile {
        val t = Tile(Nextcloud.accountName(ctx, a.id), Tile.Kind.FOLDER)
        t.cloud = true
        t.sub = "WebDAV"
        t.onClick = { go(Loc.Cloud(a.id, Nextcloud.folder(ctx, a.id))) }
        t.onMenu = { c, x, y ->
            JPopupMenu().apply {
                add(JMenuItem(L.t("Abmelden …")).apply {
                    addActionListener {
                        if (JOptionPane.showConfirmDialog(this@Library, L.t("Von „{0}“ abmelden? Deine Dateien und Notizen bleiben.", t.title), "WebDAV",
                                JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) { Nextcloud.forget(ctx, a.id); rebuild() }
                    }
                })
            }.show(c, x, y)
        }
        return t
    }

    /** Verknüpfter Ordner: Unterordner und PDFs (Liste im Hintergrund, Netzlaufwerke können dauern). */
    private fun dir(l: Loc.Dir) {
        val my = gen
        note(L.t("Lade …"))
        object : SwingWorker<List<Found>, Unit>() {
            override fun doInBackground() = (l.dir.listFiles()?.toList() ?: throw java.io.IOException(L.t("Ordner nicht lesbar")))
                .filter { !it.isHidden && !it.name.startsWith(".") }.map(::Found).filter { it.dir || it.name.endsWith(".pdf", true) }
            override fun done() {
                if (my != gen) return
                column.remove(column.componentCount - 1)
                runCatching { get() }.onSuccess { files ->
                    val byPath = recents().associateBy { it.uri }
                    val (ds, fs) = files.filter { matches(it.name.removeSuffix(".pdf")) }.partition { it.dir }
                    val opened = { f: Found -> byPath["file:" + f.file.absolutePath]?.opened ?: 0L }
                    val tiles = sorted(ds, { it.name }, { it.changed }, { it.changed }).map { d ->
                        Tile(d.name, Tile.Kind.FOLDER).apply { sub = relTime(d.changed); onClick = { go(Loc.Dir(d.file, l.root)) } }
                    } + sorted(fs, { it.name }, opened, { it.changed }).map { f -> fileTile(f, byPath["file:" + f.file.absolutePath]) }
                    if (tiles.isEmpty()) note(if (query.isEmpty()) L.t("Keine PDFs in diesem Ordner") else L.t("Keine Treffer")) else tiles(tiles)
                }.onFailure { note(L.t("Ordner nicht lesbar") + ": " + (it.cause ?: it).deutsch()) }
                column.revalidate(); page.revalidate(); page.repaint()
            }
        }.execute()
    }

    private fun pathKey(f: File) = java.security.MessageDigest.getInstance("SHA-1").digest(f.absolutePath.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Eintrag eines Ordners mit allem, was die Kachel braucht – im Hintergrund gelesen (im Netz dauert jede Frage). */
    private class Found(val file: File) { val name: String = file.name; val dir = file.isDirectory; val changed = file.lastModified(); val size = file.length() }

    private fun fileTile(e: Found, r: Store.Recent?): Tile {
        val f = e.file
        val t = Tile(f.name.removeSuffix(".pdf").removeSuffix(".PDF"), Tile.Kind.PDF)
        t.sub = relTime(e.changed)
        t.toolTipText = f.path
        if (r != null) { thumbOf(t, r.sha); t.badge = pageBadge(r.sha); t.pinned = r.sha in pins() }
        // Pfad als Prüfsumme: eindeutig (Leerzeichen, \ und _ fielen sonst zusammen) und kurz (Windows-Pfadlänge)
        else t.image = Thumbs.get(thumbDir, "f_${pathKey(f)}_${e.changed}_${e.size}", { Thumbs.render(f, null, null) }) { t.image = it; t.repaint() }
        t.onClick = { act.openFile(f) }
        t.onMenu = { c, x, y -> JPopupMenu().apply { add(JMenuItem(L.t("Im Ordner zeigen")).apply { addActionListener { reveal(f) } }) }.show(c, x, y) }
        return t
    }

    /** WebDAV-Ordner: Liste vom Server, ohne Verbindung die zuletzt gesehene. */
    private fun cloud(l: Loc.Cloud) {
        val my = gen
        val c = Nextcloud.config(ctx, l.acc)
        if (c == null) { note(L.t("Nicht angemeldet")); return }
        note(L.t("Lade …"))
        object : SwingWorker<Pair<List<Nextcloud.Entry>, Throwable?>, Unit>() {
            override fun doInBackground() = CloudDialogs.listing(ctx, c, l.folder)
            override fun done() {
                if (my != gen) return
                column.remove(column.componentCount - 1)
                runCatching { get() }.onSuccess { (entries, why) ->
                    why?.let { note(it.deutsch() + " – " + L.t("zuletzt gesehener Stand")) }
                    val byUri = recents().associateBy { it.uri }
                    val (ds, fs) = entries.filter { !it.name.startsWith(".") && (it.dir || it.name.endsWith(".pdf", true)) && matches(it.name.removeSuffix(".pdf")) }.partition { it.dir }
                    val tiles = sorted(ds, { it.name }, { 0L }, { 0L }).map { e ->
                        Tile(e.name, Tile.Kind.FOLDER).apply { cloud = true; onClick = { go(Loc.Cloud(l.acc, e.path)) } }
                    } + sorted(fs, { it.name }, { byUri[Nextcloud.recentUri(l.acc, it.path)]?.opened ?: 0L }, { byUri[Nextcloud.recentUri(l.acc, it.path)]?.let(::modified) ?: 0L }).map { e ->
                        val r = byUri[Nextcloud.recentUri(l.acc, e.path)]
                        Tile(e.name.removeSuffix(".pdf"), Tile.Kind.PDF).apply {
                            cloud = true; toolTipText = e.path
                            if (r != null) { thumbOf(this, r.sha); badge = pageBadge(r.sha); sub = relTime(r.opened) }
                            onClick = { act.openCloud(l.acc, e.path) }
                        }
                    }
                    if (tiles.isEmpty()) note(if (query.isEmpty()) L.t("Keine PDFs in diesem Ordner") else L.t("Keine Treffer")) else tiles(tiles)
                }.onFailure { note(L.t("Nicht erreichbar") + ": " + (it.cause ?: it).deutsch()) }
                column.revalidate(); page.revalidate(); page.repaint()
            }
        }.execute()
    }

    // ---------------------------------------------------------------- Seite (volle Breite)

    private inner class Page : JPanel(null), Scrollable {
        init { isOpaque = true; background = Theme.BG; add(column) }
        /** So breit wie die Kopfzeile; die Bildlaufleiste liegt im rechten Rand, ob sie da ist oder nicht. */
        private fun colW() = ((parent?.parent ?: this).width - 2 * PAD).coerceAtLeast(140)
        override fun doLayout() {
            val w = colW(); column.setSize(w, column.height)
            column.setBounds(PAD, TOP, w, column.preferredSize.height)
        }
        override fun getPreferredSize(): Dimension {
            column.setSize(colW(), column.height)
            return Dimension(colW() + PAD, column.preferredSize.height + TOP + 40)
        }
        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
        override fun getScrollableUnitIncrement(r: Rectangle, o: Int, d: Int) = 24
        override fun getScrollableBlockIncrement(r: Rectangle, o: Int, d: Int) = (r.height - 48).coerceAtLeast(24)
        override fun getScrollableTracksViewportWidth() = true
        override fun getScrollableTracksViewportHeight() = (parent as? JViewport)?.let { it.height > preferredSize.height } ?: false
    }

    companion object {
        /** Verknüpfte Ordner: zuletzt da oder nicht, und nach welchen gerade gefragt wird. */
        private val present = java.util.concurrent.ConcurrentHashMap<File, Boolean>()
        private val asking = java.util.concurrent.ConcurrentHashMap.newKeySet<File>()
        private const val PAD = 28
        private const val TOP = 26
    }
}

/** Schwarzer (im Dunkeln heller) Hauptknopf wie „Neu / Öffnen ▾“ in der App. */
class PrimaryButton(text: String, ic: LineIcon? = null, private val run: (JButton) -> Unit) : JButton(text) {
    init {
        isContentAreaFilled = false; isBorderPainted = false; isFocusPainted = false
        font = font.deriveFont(Font.BOLD, 14f)
        icon = ic?.apply { fg = { Theme.PRIMARY_TEXT } }; iconTextGap = 9
        preferredSize = Dimension(getFontMetrics(font).stringWidth(text) + 40 + (if (ic != null) 27 else 0), 38)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addActionListener { run(this) }
    }
    override fun paintComponent(g0: Graphics) {
        val g = g0.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = if (model.isRollover) blend(Theme.TEXT, Theme.BG, 0.15f) else Theme.TEXT
        g.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), 20f, 20f))
        if (isFocusOwner) { g.color = Theme.ACCENT; g.stroke = BasicStroke(2f); g.draw(RoundRectangle2D.Float(1f, 1f, width - 2f, height - 2f, 18f, 18f)) }
        g.dispose()
        foreground = Theme.PRIMARY_TEXT
        super.paintComponent(g0)
    }
}

fun blend(a: Color, b: Color, t: Float) = Color((a.red * (1 - t) + b.red * t).toInt(), (a.green * (1 - t) + b.green * t).toInt(), (a.blue * (1 - t) + b.blue * t).toInt())

/** Umschalter aus mehreren Teilen (wie ui.segmented der App); Pfeiltasten wechseln. */
class Segmented(private val items: List<String>, sel: Int, private val pick: (Int) -> Unit) : JPanel(null) {
    var sel = sel
        set(v) { field = v; repaint() }
    private val pad = 4
    private val widths get() = items.map { getFontMetrics(font).stringWidth(it) + 34 }
    init {
        isOpaque = false
        font = javax.swing.UIManager.getFont("Label.font").deriveFont(14f)
        preferredSize = Dimension(widths.sum() + 2 * pad, 38)
        isFocusable = true
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        getAccessibleContext().accessibleName = items.joinToString(" / ")
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                var x = pad
                widths.forEachIndexed { i, w -> if (e.x in x until x + w) { pick(i); return }; x += w }
            }
        })
        addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                when (e.keyCode) {
                    KeyEvent.VK_LEFT -> if (sel > 0) pick(sel - 1)
                    KeyEvent.VK_RIGHT -> if (sel < items.size - 1) pick(sel + 1)
                    KeyEvent.VK_SPACE, KeyEvent.VK_ENTER -> pick(sel)
                }
            }
        })
        addFocusListener(object : FocusAdapter() { override fun focusGained(e: FocusEvent) = repaint(); override fun focusLost(e: FocusEvent) = repaint() })
    }
    override fun getMaximumSize(): Dimension = preferredSize
    override fun paintComponent(g0: Graphics) {
        val g = g0 as Graphics2D
        g.smooth()
        g.color = Theme.TILE; g.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), 14f, 14f))
        if (isFocusOwner) { g.color = Theme.ACCENT; g.draw(RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, 14f, 14f)) }
        var x = pad
        val fm = g.getFontMetrics(font); g.font = font
        items.forEachIndexed { i, t ->
            val w = widths[i]
            if (i == sel) {
                g.color = Theme.RAISED; g.fill(RoundRectangle2D.Float(x.toFloat(), pad.toFloat(), w.toFloat(), (height - 2 * pad).toFloat(), 10f, 10f))
                g.color = Theme.LINE_STRONG; g.draw(RoundRectangle2D.Float(x + 0.5f, pad + 0.5f, w - 1f, height - 2 * pad - 1f, 10f, 10f))
            }
            g.color = if (i == sel) Theme.TEXT else Theme.TEXT2
            g.drawString(t, x + (w - fm.stringWidth(t)) / 2, (height + fm.ascent - fm.descent) / 2)
            x += w
        }
    }
}

/** Kacheln über die ganze Breite: so viele nebeneinander, wie bei etwa [Tile.W] Pixeln hineinpassen; alle Reihen stehen genau untereinander. */
private class TileGrid(private val tiles: List<Tile>) : JPanel(null) {
    init { isOpaque = false; alignmentX = 0f; tiles.forEach { add(it) } }
    private fun place(w: Int, set: Boolean): Int {
        val n = Math.round((w + GAP) / (Tile.W + GAP).toFloat()).coerceAtLeast(1); val tw = (w - (n - 1) * GAP) / n
        val tall = tiles.any { it.twoLines(tw) }; val h = tiles.maxOf { it.heightFor(tw, tall) }
        if (set) tiles.forEachIndexed { i, t -> t.setBounds(if (n > 1) i % n * (w - tw) / (n - 1) else 0, 10 + i / n * (h + 10), tw, t.heightFor(tw, tall)) }
        return (tiles.size + n - 1) / n * (h + 10) + 10
    }
    override fun doLayout() { place(width, true) }
    // immer frisch: die Breite steht schon in der Spalte darüber, wenn hier noch die alte gilt
    override fun getPreferredSize() = parent.width.let { Dimension(it, place(it, false)) }
    private companion object { const val GAP = 20 }
}

/**
 * Kachel der Bibliothek (wie LibraryGrid.tile): Vorschau (Seite, Ordner oder „+“), darunter Name mit „⋮“ und Datum.
 * Klick öffnet, Rechtsklick/„⋮“/Kontextmenü-Taste zeigt das Menü; Eingabe öffnet auch per Tastatur.
 */
class Tile(val title: String, private val kind: Kind) : JPanel(null) {
    enum class Kind { PDF, FOLDER, ADD }
    var image: BufferedImage? = null
    var sub: String? = null
    var badge: String? = null
    var cloud = false
    var pinned = false
    var warn = false
    var dim = false
    var onClick: () -> Unit = {}
    var onMenu: ((Component, Int, Int) -> Unit)? = null
    private var hover = false
    /** Das Bild wächst mit der Breite der Kachel. */
    private fun pictureH(w: Int) = Math.round(w * PH / W * if (kind == Kind.PDF) 1f else 0.62f)
    private val previewH get() = pictureH(width)

    init {
        isOpaque = false
        isFocusable = true
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        getAccessibleContext().accessibleName = title
        val m = object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) { hover = true; repaint() }
            override fun mouseExited(e: MouseEvent) { hover = false; repaint() }
            override fun mousePressed(e: MouseEvent) { if (e.isPopupTrigger) menu(e.x, e.y) }
            override fun mouseReleased(e: MouseEvent) {
                if (e.isPopupTrigger) { menu(e.x, e.y); return }
                if (e.button != MouseEvent.BUTTON1 || !contains(e.point)) return
                if (onMenu != null && e.y > previewH && e.x > width - 30) menu(width - 24, previewH + 30) else onClick()
            }
        }
        addMouseListener(m)
        addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                when {
                    e.keyCode == KeyEvent.VK_ENTER || e.keyCode == KeyEvent.VK_SPACE -> onClick()
                    e.keyCode == KeyEvent.VK_CONTEXT_MENU || (e.keyCode == KeyEvent.VK_F10 && e.isShiftDown) -> menu(width / 2, previewH)
                }
            }
        })
        addFocusListener(object : FocusAdapter() { override fun focusGained(e: FocusEvent) = repaint(); override fun focusLost(e: FocusEvent) = repaint() })
    }

    /** Name in höchstens zwei Zeilen (Umbruch an Leerzeichen, - oder _), der Rest in der Mitte gekürzt. */
    private fun titleLines(fm: java.awt.FontMetrics, w: Int): List<String> {
        if (fm.stringWidth(title) <= w) return listOf(title)
        val cut = title.indices.lastOrNull { it > 0 && title[it - 1] in " -_" && fm.stringWidth(title.take(it).trimEnd()) <= w } ?: return listOf(ellipsizeMiddle(title, fm, w))
        return listOf(title.take(cut).trimEnd(), ellipsizeMiddle(title.drop(cut), fm, w))
    }

    /** Höhe bei der Breite [w]; [tall] = in der Reihe gibt es zweizeilige Namen (alle gleich hoch, damit die Bilder auf einer Linie stehen). */
    fun heightFor(w: Int, tall: Boolean) = pictureH(w) + 58 + if (tall) LINE_H else 0
    fun twoLines(w: Int) = titleLines(getFontMetrics(font.deriveFont(14f)), w - 4 - 2 * (if (onMenu != null && kind != Kind.ADD) 26 else 0)).size > 1

    private fun menu(x: Int, y: Int) { onMenu?.invoke(this, x, y) }

    override fun paintComponent(g0: Graphics) {
        val g = g0.create() as Graphics2D
        g.smooth()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        val w = width.toFloat(); val ph = previewH.toFloat()
        if (kind != Kind.PDF && (hover || isFocusOwner)) { g.color = Theme.TILE; g.fill(RoundRectangle2D.Float(0f, 0f, w, ph, 16f, 16f)) }
        if (isFocusOwner) { g.color = Theme.ACCENT; g.stroke = BasicStroke(2f); g.draw(RoundRectangle2D.Float(1f, 1f, w - 2f, ph - 2f, 16f, 16f)) }
        if (dim) g.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.5f)
        when (kind) {
            Kind.PDF -> paintPage(g, w, ph)
            Kind.FOLDER -> paintFolder(g, w, ph)
            Kind.ADD -> {
                val fw = w * 0.86f; val fh = ph * 0.86f
                g.color = Theme.LINE_STRONG
                g.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f, floatArrayOf(8f, 6f), 0f)
                g.draw(RoundRectangle2D.Float((w - fw) / 2, (ph - fh) / 2, fw, fh, 16f, 16f))
                LineIcon.add().apply { fg = { Theme.TEXT2 } }.paintIcon(this, g, (w / 2 - 11).toInt(), (ph / 2 - 11).toInt())
            }
        }
        g.composite = java.awt.AlphaComposite.SrcOver
        // Name (Mitte gekürzt) mit „⋮“, darunter Datum
        g.font = font.deriveFont(14f)
        val fm = g.fontMetrics
        val menuW = if (onMenu != null && kind != Kind.ADD) 26 else 0
        val avail = width - 4 - 2 * menuW
        val shown = titleLines(fm, avail)
        g.color = if (kind == Kind.ADD) Theme.TEXT2 else Theme.TEXT
        val ty = previewH + 24
        shown.forEachIndexed { i, s -> g.drawString(s, (width - fm.stringWidth(s)) / 2, ty + i * LINE_H) }
        if (menuW > 0) LineIcon.more().apply { fg = { Theme.MUTED } }.paintIcon(this, g, width - 22, ty - 14)
        sub?.let { s ->
            g.font = font.deriveFont(12f); val f2 = g.fontMetrics
            val t = ellipsizeMiddle(s, f2, width - 8)
            g.color = if (warn) Theme.WARN else Theme.MUTED
            g.drawString(t, (width - f2.stringWidth(t)) / 2, ty + 20 + (shown.size - 1) * LINE_H)
        }
        g.dispose()
    }

    private fun paintPage(g: Graphics2D, w: Float, ph: Float) {
        // die Seite füllt die Kachel (nur Platz für den Schatten) und hebt sich unter der Maus an
        val m = 5f; val lift = if (hover) 2f else 0f
        val img = image
        if (img == null) {
            // noch keine (oder keine mögliche) Vorschau: Blatt mit Datei-Symbol
            val bw = min(w - 2 * m, (ph - 2 * m) / 1.414f); val bh = bw * 1.414f
            val x = (w - bw) / 2; val y = ph - m - bh - lift
            g.color = Theme.PANEL; g.fill(RoundRectangle2D.Float(x, y, bw, bh, 8f, 8f))
            g.color = if (hover) Theme.LINE_STRONG else Theme.LINE; g.draw(RoundRectangle2D.Float(x, y, bw, bh, 8f, 8f))
            LineIcon.file(30).apply { fg = { Theme.MUTED } }.paintIcon(this, g, (w / 2 - 15).toInt(), (ph / 2 - 15).toInt())
        } else {
            val s = min((w - 2 * m) / img.width, (ph - 2 * m) / img.height)
            val iw = img.width * s; val ih = img.height * s
            val x = (w - iw) / 2; val y = ph - m - ih - lift
            // weicher Schatten unter dem Blatt
            for (i in 1..(if (hover) 6 else 4)) { g.color = Color(0, 0, 0, if (Theme.dark) 30 else if (hover) 12 else 9); g.fill(RoundRectangle2D.Float(x - i / 2f, y + i / 2f + 1, iw + i, ih + i / 2f, 6f + i, 6f + i)) }
            val clip = g.clip
            g.clip(RoundRectangle2D.Float(x, y, iw, ih, 6f, 6f))
            g.drawImage(img, x.toInt(), y.toInt(), iw.toInt(), ih.toInt(), null)
            g.clip = clip
            g.color = if (hover) Theme.LINE_STRONG else Theme.LINE; g.draw(RoundRectangle2D.Float(x, y, iw, ih, 6f, 6f))
            // unten: Ort und „S. 12/40“ auf mattem Glas, oben links die Stecknadel
            val glass = Color(Theme.BG.red, Theme.BG.green, Theme.BG.blue, 224)
            if (badge != null || cloud) {
                g.font = font.deriveFont(11f); val fm = g.fontMetrics
                val tw = (badge?.let { fm.stringWidth(it) } ?: 0) + (if (cloud) 16 else 0) + (if (cloud && badge != null) 4 else 0)
                val bx = x + 8; val by = y + ih - 26
                g.color = glass; g.fill(RoundRectangle2D.Float(bx, by, tw + 14f, 20f, 10f, 10f))
                var cx = bx + 7
                if (cloud) { LineIcon(14) { LineIcon.cloudPath(this) }.apply { fg = { Theme.TEXT2 } }.paintIcon(this, g, cx.toInt(), (by + 3).toInt()); cx += 20 }
                badge?.let { g.color = Theme.TEXT2; g.drawString(it, cx, by + 14) }
            }
            if (pinned) {
                g.color = glass; g.fill(java.awt.geom.Ellipse2D.Float(x + 6, y + 6, 22f, 22f))
                LineIcon.pin(14).apply { fg = { Theme.ACCENT } }.paintIcon(this, g, (x + 10).toInt(), (y + 10).toInt())
            }
        }
    }

    private fun paintFolder(g: Graphics2D, w: Float, ph: Float) {
        // wie FolderView der App: Reiter hinten (heller), Körper vorne
        val fw = w * 0.78f; val fh = min(ph * 0.82f, fw * 0.72f)
        val x = (w - fw) / 2; val y = (ph - fh) / 2
        val base = Color(0x8AB4F8)
        val r = fh * 0.16f
        g.color = blend(base, Color.WHITE, 0.35f)
        val back = Path2D.Float().apply {
            append(RoundRectangle2D.Float(x, y, fw * 0.42f, fh * 0.3f, r, r), false)
            append(RoundRectangle2D.Float(x, y + fh * 0.1f, fw, fh * 0.8f, r, r), false)
        }
        g.fill(back)
        g.color = base; g.fill(RoundRectangle2D.Float(x, y + fh * 0.22f, fw, fh * 0.78f, r, r))
        if (cloud) {
            val s = (fh * 0.36f).toInt()
            LineIcon(s) { LineIcon.cloudPath(this) }.apply { fg = { blend(base, Color.BLACK, 0.45f) } }.paintIcon(this, g, (x + (fw - s) / 2).toInt(), (y + fh * 0.44f).toInt())
        }
    }

    companion object {
        /** Übliche Breite; das Raster macht die Kacheln etwas schmaler oder breiter, damit eine Reihe genau aufgeht. */
        const val W = 182
        const val PH = 254f
        const val LINE_H = 18

        fun ellipsizeMiddle(s: String, fm: java.awt.FontMetrics, w: Int): String {
            if (fm.stringWidth(s) <= w) return s
            var a = s.length / 2; var b = s.length - a
            while (a > 1 && fm.stringWidth(s.take(a) + "…" + s.takeLast(b)) > w) { if (a >= b) a-- else b-- }
            return s.take(a) + "…" + s.takeLast(b)
        }
    }
}
