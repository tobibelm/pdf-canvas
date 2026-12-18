package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.InkUnreadable
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Nextcloud
import de.belm.pdfcanvas.NoteMerge
import de.belm.pdfcanvas.Store
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import javax.swing.AbstractButton
import javax.swing.BorderFactory
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JColorChooser
import javax.swing.JComponent
import javax.swing.JFileChooser
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JToggleButton
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.UIManager
import javax.swing.filechooser.FileNameExtensionFilter

fun main(args: Array<String>) {
    System.setProperty("sun.java2d.uiScale.enabled", "true")
    setupLook()
    val ctx = Context()
    L.init(ctx)
    Fonts.init(ctx)
    SwingUtilities.invokeLater { MainWindow(ctx, Store(ctx)).apply { isVisible = true; args.firstOrNull()?.let { open(File(it)) } } }
}

/** Dunkles Graphit mit Akzent-Blau wie die App (FlatLaf). */
fun setupLook() {
    com.formdev.flatlaf.FlatDarkLaf.setup()
    fun c(x: Color) = javax.swing.plaf.ColorUIResource(x)
    mapOf(
        "Panel.background" to c(Theme.PANEL), "RootPane.background" to c(Theme.PANEL), "Component.accentColor" to c(Theme.ACCENT),
        "Component.focusColor" to c(Theme.ACCENT), "Button.background" to c(Theme.PANEL), "Button.borderColor" to c(Theme.PANEL),
        "ToggleButton.background" to c(Theme.PANEL), "ToggleButton.selectedBackground" to c(Color(0x2A3550)),
        "ToggleButton.selectedForeground" to c(Theme.TEXT), "Label.foreground" to c(Theme.TEXT), "TextField.background" to c(Theme.BG),
        "List.background" to c(Theme.BG), "List.selectionBackground" to c(Color(0x2A3550)), "OptionPane.background" to c(Theme.PANEL),
        "ToolTip.background" to c(Theme.DESK), "ComboBox.background" to c(Theme.BG), "Spinner.background" to c(Theme.BG),
    ).forEach { (k, v) -> UIManager.put(k, v) }
    UIManager.put("Button.arc", 10); UIManager.put("ToggleButton.arc", 10); UIManager.put("Component.arc", 8)
    UIManager.put("Button.toolbar.hoverBackground", Color(0x26262A))
    com.formdev.flatlaf.FlatLaf.updateUI()
}

/**
 * Ein Fenster, ein Dokument. Notizen werden 1,5 s nach der letzten Änderung gesichert (wie in der App) und beim Schließen;
 * die PDF beim Speichern (Strg+S) und beim Schließen. WebDAV-Dokumente laden die Notizen ~15 s nach der letzten Änderung hoch.
 */
class MainWindow(private val ctx: Context, private val store: Store) : JFrame("PDF Canvas") {
    private var view: PageView? = null
    private var pdf: PdfPages? = null
    private var session: DocSession? = null
    private var file: File? = null
    /** Notizen ungesichert / PDF ungespeichert. */
    private var dirty = false
    private var pdfDirty = false
    private val status = JLabel(" ")
    private val pageLabel = JLabel(" ")
    private val saveTimer = Timer(1500) { saveNow() }.apply { isRepeats = false }
    /** WebDAV: Notizen ~15 s nach der letzten Änderung hochladen (wie die App). */
    private val cloudTimer = Timer(15000) { pushNotesLater() }.apply { isRepeats = false }
    /** Ein Netz-Auftrag nach dem anderen (wie Nextcloud.ioLock in der App). */
    private val cloudIo = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "cloud").apply { isDaemon = true } }
    private val bar = JPanel(WrapLayout(FlowLayout.LEFT, 4, 4))
    private val toolGroup = ButtonGroup()
    private val kindBox = javax.swing.JComboBox(KINDS.map { L.t(it.second) }.toTypedArray())
    private val sizeBox = javax.swing.JSpinner(javax.swing.SpinnerNumberModel(12.0, 4.0, 96.0, 1.0))
    private var calc: CalcWindow? = null
    /** Nachtmodus (gemerkt); vor init deklariert, weil das Menü ihn beim Aufbau setzt. */
    private var night = false
    private val toolButtons = HashMap<PcTool, JToggleButton>()
    /** Einstellungen des gewählten Werkzeugs in der Leiste. */
    private val options = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))
    /** Startseite (zuletzt geöffnet), solange kein Dokument offen ist. */
    private val start = JPanel(BorderLayout())

    private fun calcWindow() = calc ?: CalcWindow(this, ctx, { s -> view?.insertText(s) }) { f ->
        // „plot …“: Graph der Funktion mitten auf die Seite (wie die Schnelleingabe der App)
        view?.insertText(de.belm.pdfcanvas.GraphSpec(listOf(de.belm.pdfcanvas.GraphFn(f, 0xFF0D33BF.toInt())), -5.0, 5.0, -5.0, 5.0, BooleanArray(4) { it != 2 }, false).toJson(), de.belm.pdfcanvas.TextKind.GRAPH)
    }.also { calc = it }

    init {
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        javaClass.getResource("/pdf-canvas.png")?.let { iconImage = javax.imageio.ImageIO.read(it) }
        size = Dimension(1200, 900)
        setLocationRelativeTo(null)
        bar.background = Theme.PANEL
        bar.border = BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.LINE)
        add(bar, BorderLayout.NORTH)
        val south = JPanel(BorderLayout()).apply { background = Theme.PANEL; border = BorderFactory.createEmptyBorder(4, 10, 4, 10) }
        listOf(status, pageLabel).forEach { it.foreground = Theme.MUTED }
        south.add(status, BorderLayout.WEST); south.add(pageLabel, BorderLayout.EAST)
        add(south, BorderLayout.SOUTH)

        // Symbole statt Text (Namen und Kürzel im Hinweis beim Darüberfahren); Knöpfe fest 44 px wie in der App
        button(LineIcon.open(), "ctrl O", L.t("Öffnen") + "  (Strg+O)") { chooseAndOpen() }
        button(LineIcon.cloud(), "ctrl shift O", L.t("Datei auf dem Server öffnen") + "  (Strg+Umschalt+O)") { openCloud() }
        button(LineIcon.save(), "ctrl S", L.t("Speichern") + "  (Strg+S)") { savePdf() }
        gap()
        button(LineIcon.undo(), "ctrl Z", L.t("Rückgängig") + "  (Strg+Z)") { view?.undo() }
        button(LineIcon.redo(), "ctrl Y", L.t("Wiederholen") + "  (Strg+Y)") { view?.redo() }
        gap()
        toolButton(LineIcon.pen { view?.let { Color(it.pen.color) } }, L.t("Stift") + "  (P)", PcTool.PEN, "P", selected = true)
        toolButton(LineIcon.marker { view?.let { Color(it.marker.color) } }, L.t("Textmarker") + "  (M)", PcTool.MARKER, "M")
        toolButton(LineIcon.hilite { view?.let { Color(if (it.hiliteKind == de.belm.pdfcanvas.Highlight.HL_MARK) it.hilite.color else it.underline.color) } }, L.t("Text markieren") + "  (H)", PcTool.HILITE, "H")
        toolButton(LineIcon.shape { view?.let { Color(it.shape.color) } }, L.t("Formen") + "  (F)", PcTool.SHAPE, "F")
        toolButton(LineIcon.eraser(), L.t("Radierer") + "  (E)", PcTool.ERASER, "E")
        toolButton(LineIcon.lasso(), "Lasso  (L)", PcTool.LASSO, "L")
        toolButton(LineIcon.text(), "Text  (T)", PcTool.TEXT, "T")
        toolButton(LineIcon.hand(), L.t("Verschieben") + "  (" + L.t("Leertaste") + ")", PcTool.HAND, "SPACE")
        button(LineIcon.color { view?.let { v -> Color(currentColor(v)) } ?: Theme.TEXT }, null, L.t("Farbe")) { pickColor(); bar.repaint() }
        // Art und Größe neuer Textfelder (bzw. des gerade getippten)
        kindBox.addActionListener { view?.textKind = KINDS[kindBox.selectedIndex].first }
        sizeBox.addChangeListener { view?.textSize = (sizeBox.value as Number).toFloat() }
        listOf(kindBox, sizeBox).forEach { it.isFocusable = false }
        (sizeBox.editor as? javax.swing.JSpinner.DefaultEditor)?.textField?.isFocusable = false
        // Einstellungen des gewählten Werkzeugs (Breite, Art, Größe …) – wechselt mit dem Werkzeug
        options.isOpaque = false
        bar.add(options)
        gap()
        button(LineIcon.calc(), "ctrl R", L.t("Rechner") + "  (Strg+R)") { calcWindow().isVisible = true }
        gap()
        button(LineIcon.minus(), "ctrl MINUS", L.t("Verkleinern") + "  (Strg+−)") { view?.let { it.zoomAt(1 / 1.25f, it.width / 2f, it.height / 2f) } }
        button(LineIcon.plus(), "ctrl PLUS", L.t("Vergrößern") + "  (Strg++)") { view?.let { it.zoomAt(1.25f, it.width / 2f, it.height / 2f) } }
        button(LineIcon.fit(), "ctrl 0", L.t("An Breite anpassen") + "  (Strg+0)") { view?.fitWidth() }
        key("ctrl EQUALS") { view?.let { it.zoomAt(1.25f, it.width / 2f, it.height / 2f) } }
        key("DELETE") { view?.deleteSelection() }
        key("PAGE_DOWN") { view?.let { it.goToPage(it.currentPage() + 1) } }
        key("PAGE_UP") { view?.let { it.goToPage(it.currentPage() - 1) } }

        jMenuBar = menus()
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) { if (closeDoc()) { dispose(); System.exit(0) } }
            // zurück im Fenster: am Server könnte inzwischen das Tablet gespeichert haben
            override fun windowActivated(e: WindowEvent) {
                if (session?.cloud == true && System.currentTimeMillis() - lastSync > 30_000) syncLater()
            }
        })
        Timer(400) { view?.let { pageLabel.text = L.t("Seite {0} von {1}", it.currentPage() + 1, it.pageCount) } }.start()
        showStart()
    }


    /** Meldung nach einer Seiten-Aktion in der Statuszeile. */
    private fun say(msg: String) { if (msg.isNotEmpty()) status.text = msg }

    /** Menüs wie das Haupt-/Seitenmenü der App; Kürzel stehen dabei. Aktionen ohne offenes Dokument tun nichts. */
    private fun menus(): javax.swing.JMenuBar {
        val mb = javax.swing.JMenuBar()
        fun menu(t: String, build: javax.swing.JMenu.() -> Unit) = mb.add(javax.swing.JMenu(L.t(t)).apply(build))
        fun javax.swing.JMenu.item(t: String, ks: String? = null, run: () -> Unit) = add(javax.swing.JMenuItem(L.t(t)).apply {
            ks?.let { accelerator = KeyStroke.getKeyStroke(it) }; addActionListener { run() }
        })
        fun withView(run: (PageView) -> Unit) = { view?.let(run); Unit }
        fun withSession(run: (DocSession) -> Unit) = { session?.let(run); Unit }
        menu("Datei") {
            item("Öffnen …", "ctrl O") { chooseAndOpen() }
            item("Datei auf dem Server öffnen …", "ctrl shift O") { openCloud() }
            item("Leeres Heft …", null) { newNotebook() }
            item("Speichern", "ctrl S") { savePdf() }
            addSeparator()
            item("Exportieren …", "ctrl E", withSession { s -> Features.export(this@MainWindow, ctx, s, title.substringBefore(" – ").removeSuffix(" (Nextcloud)")) { say(it) } })
            item("Drucken …", "ctrl P", withSession { s -> Features.print(this@MainWindow, ctx, s) { say(it) } })
            addSeparator()
            item("Frühere Fassungen …", null, withSession { s -> Features.versions(this@MainWindow, s) { view?.layoutChanged(); pdfDirty = true; say(L.t("Fassung wiederhergestellt")) } })
            item("Schließen", "ctrl W") { closeDoc() }
            addSeparator()
            item("Nextcloud abmelden", null) {
                Nextcloud.accounts(ctx).forEach { Nextcloud.forget(ctx, it.id) }
                say(L.t("Abgemeldet"))
            }
            item("Beenden", "ctrl Q") { if (closeDoc()) { dispose(); System.exit(0) } }
        }
        menu("Bearbeiten") {
            item("Rückgängig", "ctrl Z", withView { it.undo() })
            item("Wiederholen", "ctrl Y", withView { it.redo() })
            addSeparator()
            item("Ausschneiden", "ctrl X", withView { it.copySelection(cut = true) })
            item("Kopieren", "ctrl C", withView { it.copySelection() })
            item("Einfügen", "ctrl V", withView { it.paste() })
            item("Alles auf der Seite auswählen", "ctrl A", withView { it.selectAll(); setTool(PcTool.LASSO) })
            item("Auswahl löschen", null, withView { it.deleteSelection() })
            addSeparator()
            item("Bild einfügen …", "ctrl I", withView { v ->
                val fc = JFileChooser().apply { fileFilter = FileNameExtensionFilter(L.t("Bilder"), "png", "jpg", "jpeg", "gif", "bmp") }
                if (fc.showOpenDialog(this@MainWindow) == JFileChooser.APPROVE_OPTION) { if (v.insertImage(fc.selectedFile)) setTool(PcTool.LASSO) else say(L.t("Bild unlesbar: {0}", fc.selectedFile.name)) }
            })
            item("Tabelle …", null, withView { Features.table(this@MainWindow, it) })
            item("Graph …", "ctrl G", withView { Features.graph(this@MainWindow, it) })
        }
        menu("Seite") {
            item("Rand rechts anbauen / einfahren", "ctrl M", withView { say(PageOps.cycleMargin(it)) })
            item("Ränder einstellen …", null, withView { marginsDialog(it) })
            addSeparator()
            item("Neue Seite danach …", "ctrl N", withView { v -> Features.pickPaper(this@MainWindow, v.doc.paper ?: de.belm.pdfcanvas.Paper.DEFAULT)?.let { PageOps.insertBlank(v, v.currentPage(), it) } })
            item("Papier dieser Seite …", null, withView { v ->
                val p = v.currentPage(); val r = v.doc.layout[p]
                if (!r.blank) say(L.t("Nur eingefügte Seiten haben ein eigenes Papier")) else Features.pickPaper(this@MainWindow, r.paper)?.let { PageOps.setPagePaper(v, p, it) }
            })
            item("Seite drehen", "ctrl shift R", withView { say(PageOps.rotatePage(it, it.currentPage())) })
            item("Seite nach oben", "ctrl shift UP", withView { PageOps.movePage(it, it.currentPage(), it.currentPage() - 1) })
            item("Seite nach unten", "ctrl shift DOWN", withView { PageOps.movePage(it, it.currentPage(), it.currentPage() + 1) })
            addSeparator()
            item("Notizen dieser Seite löschen", null, withView { v ->
                if (JOptionPane.showConfirmDialog(this@MainWindow, L.t("Alle Notizen auf Seite {0} löschen? (Rückgängig möglich)", v.currentPage() + 1), "PDF Canvas", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) PageOps.clearPage(v, v.currentPage())
            })
            item("Seite entfernen", null, withView { v ->
                if (JOptionPane.showConfirmDialog(this@MainWindow, L.t("Seite {0} aus dem Dokument nehmen? (Rückgängig möglich)", v.currentPage() + 1), "PDF Canvas", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION)
                    if (!PageOps.deletePage(v, v.currentPage())) say(L.t("Die letzte Seite bleibt"))
            })
        }
        menu("Ansicht") {
            item("Suchen …", "ctrl F", withView { Features.search(this@MainWindow, it) })
            item("Inhalt und Lesezeichen …", "ctrl B", withView { Features.outline(this@MainWindow, it) { changed() } })
            item("Gehe zu Seite …", "ctrl J", withView { Features.goTo(this@MainWindow, it) })
            addSeparator()
            item("Vergrößern", "ctrl PLUS", withView { it.zoomAt(1.25f, it.width / 2f, it.height / 2f) })
            item("Verkleinern", "ctrl MINUS", withView { it.zoomAt(1 / 1.25f, it.width / 2f, it.height / 2f) })
            item("An Breite anpassen", "ctrl 0", withView { it.fitWidth() })
            add(javax.swing.JCheckBoxMenuItem(L.t("Nachtmodus")).apply {
                accelerator = KeyStroke.getKeyStroke("ctrl D")
                addActionListener { night = isSelected; view?.night = night; ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE).edit().putBoolean("night", night).apply() }
                night = ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE).getBoolean("night", false); isSelected = night
            })
        }
        menu("Werkzeuge") {
            item("Rechner", "ctrl R") { calcWindow().isVisible = true }
            item("Schnelleingabe (Rechnen, Umrechnen, plot …)", "ctrl SPACE") { calcWindow().isVisible = true }
            item("Graph …", null, withView { Features.graph(this@MainWindow, it) })
            item("Tabelle …", null, withView { Features.table(this@MainWindow, it) })
        }
        menu("Lernen") {
            item("Abdeckband", "ctrl shift T") { setTool(PcTool.TAPE) }
            add(javax.swing.JCheckBoxMenuItem(L.t("Textmarkierungen verdecken")).apply {
                addActionListener { Learn.hideMarks = isSelected; Learn.open.clear(); view?.repaint() }
            })
            item("Alles wieder zudecken", null) { Learn.open.clear(); Ink2D.tapeOpen.clear(); view?.repaint() }
            addSeparator()
            add(javax.swing.JMenuItem(L.t("Strg+Klick deckt ein Band oder eine Markierung auf")).apply { isEnabled = false })
        }
        return mb
    }

    /**
     * Leeres Heft wie in der App: PDF mit leeren A4-Seiten anlegen; die Seiten bekommen das gewählte Papier (als eingefügte
     * Seiten, das Heft merkt sich sein Papier für neue Seiten und Ränder).
     */
    private fun newNotebook() {
        val paper = Features.pickPaper(this) ?: return
        val n = JOptionPane.showInputDialog(this, L.t("Seiten"), "10")?.trim()?.toIntOrNull()?.coerceIn(1, 500) ?: return
        val fc = JFileChooser().apply { selectedFile = File(L.t("Heft") + ".pdf"); fileFilter = FileNameExtensionFilter("PDF", "pdf") }
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return
        val f = fc.selectedFile.let { if (it.extension.equals("pdf", true)) it else File(it.path + ".pdf") }
        if (f.exists()) { JOptionPane.showMessageDialog(this, L.t("„{0}“ gibt es schon", f.name)); return }
        if (!closeDoc()) return
        val r = CloudDialogs.busy(this, L.t("Lege Heft an …")) {
            org.apache.pdfbox.pdmodel.PDDocument().use { d -> repeat(n) { d.addPage(org.apache.pdfbox.pdmodel.PDPage(org.apache.pdfbox.pdmodel.common.PDRectangle.A4)) }; d.save(f) }
            val s = DocSession.open(ctx, store, f)
            for (i in s.doc.layout.indices) { val ref = s.doc.layout[i]; s.doc.layout[i] = de.belm.pdfcanvas.PageRef(ref.id, -1, 0, 595.27563f, 841.8898f, paper) }
            s.doc.paper = paper
            s.edits++; s.saveNotes(); s
        }
        r.onSuccess { s -> store.touchRecent("file:" + f.absolutePath, f.name, s.sha); show(s, f, f.name); pdfDirty = true; savePdf() }.onFailure { openFailed(it) }
    }

    /** Ränder in mm für die aktuelle Seite (oder alle). */
    private fun marginsDialog(v: PageView) {
        val p = v.currentPage(); val pg = v.doc.page(v.pid(p))
        val mm = de.belm.pdfcanvas.MM
        val f = listOf(pg.marginL, pg.marginT, pg.marginPt, pg.marginB).map { javax.swing.JSpinner(javax.swing.SpinnerNumberModel((it / mm).toDouble().let { d -> Math.round(d * 10) / 10.0 }, 0.0, 600.0, 5.0)) }
        val all = javax.swing.JCheckBox(L.t("Für alle Seiten"))
        val panel = JPanel(java.awt.GridLayout(0, 2, 6, 4)).apply {
            listOf("Links", "Oben", "Rechts", "Unten").forEachIndexed { i, n -> add(JLabel(L.t(n) + " (mm)")); add(f[i]) }
            add(all)
        }
        if (JOptionPane.showConfirmDialog(this, panel, L.t("Ränder"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return
        val m = f.map { (it.value as Number).toFloat() * mm }
        say(PageOps.setMargins(v, if (all.isSelected) (0 until v.pageCount).toList() else listOf(p), m[0], m[1], m[2], m[3], null))
    }

    /** Leeres Fenster: zuletzt geöffnete Dokumente (lokal und Nextcloud), Doppelklick öffnet. */
    private fun showStart() {
        val model = javax.swing.DefaultListModel<Store.Recent>()
        store.recents().filter { it.uri.startsWith("file:") || it.uri.startsWith("nextcloud:") }.take(30).forEach { model.addElement(it) }
        val list = javax.swing.JList(model).apply {
            background = Theme.BG; fixedCellHeight = 44
            cellRenderer = object : javax.swing.DefaultListCellRenderer() {
                override fun getListCellRendererComponent(l: javax.swing.JList<*>?, v: Any?, i: Int, sel: Boolean, foc: Boolean): java.awt.Component {
                    val r = v as Store.Recent
                    val where = if (r.uri.startsWith("nextcloud:")) "Nextcloud · " + r.uri.substringAfterLast(':').substringBeforeLast('/')
                        else File(r.uri.removePrefix("file:")).parent ?: ""
                    return super.getListCellRendererComponent(l, "<html>${esc(r.name)}<br><span style='color:#85858B'>${esc(where)}</span></html>", i, sel, foc)
                        .also { border = BorderFactory.createEmptyBorder(4, 14, 4, 14) }
                }
            }
            addMouseListener(object : java.awt.event.MouseAdapter() {
                override fun mouseClicked(e: java.awt.event.MouseEvent) { if (e.clickCount == 2) selectedValue?.let { openRecent(it) } }
            })
        }
        start.removeAll()
        start.background = Theme.DESK
        start.add(JLabel(if (model.isEmpty) L.t("PDF öffnen: Ordner-Symbol oben links (Strg+O) oder Nextcloud") else L.t("Zuletzt geöffnet")).apply {
            foreground = Theme.MUTED; border = BorderFactory.createEmptyBorder(16, 16, 8, 16)
        }, BorderLayout.NORTH)
        if (!model.isEmpty) start.add(javax.swing.JScrollPane(list).apply { border = BorderFactory.createEmptyBorder(0, 16, 16, 16); viewport.background = Theme.BG }, BorderLayout.CENTER)
        contentPane.add(start, BorderLayout.CENTER)
        revalidate(); repaint()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;")

    private fun openRecent(r: Store.Recent) {
        if (r.uri.startsWith("file:")) {
            val f = File(r.uri.removePrefix("file:"))
            if (!f.exists()) { JOptionPane.showMessageDialog(this, L.t("Datei nicht gefunden") + ":\n" + f.path, "PDF Canvas", JOptionPane.WARNING_MESSAGE); return }
            open(f); return
        }
        // nextcloud:<pfad> oder nextcloud:<konto>:<pfad>
        val rest = r.uri.removePrefix("nextcloud:")
        val (acc, path) = if (rest.startsWith("/")) "" to rest else rest.substringBefore(':') to rest.substringAfter(':')
        if (Nextcloud.config(ctx, acc) == null && CloudDialogs.login(this, ctx) == null) return
        if (!closeDoc()) return
        CloudDialogs.busy(this, L.t("Lade vom Server …")) { CloudSync.open(ctx, store, acc, path) }
            .onSuccess { s -> show(s, null, path.substringAfterLast('/')); syncLater() }
            .onFailure { openFailed(it) }
    }

    private fun gap() = bar.add(javax.swing.Box.createHorizontalStrut(12))

    private fun style(b: AbstractButton, tip: String?) {
        b.isFocusable = false
        b.toolTipText = tip
        b.putClientProperty("JButton.buttonType", "toolBarButton")
        val d = Dimension(44, 44)
        b.preferredSize = d; b.minimumSize = d; b.maximumSize = d
    }

    private fun button(icon: javax.swing.Icon, keyStroke: String?, tip: String?, run: () -> Unit) {
        val b = JButton(icon); style(b, tip)
        b.addActionListener { run() }
        bar.add(b)
        keyStroke?.let { key(it, run) }
    }

    private fun toolButton(icon: javax.swing.Icon, tip: String, t: PcTool, keyStroke: String?, selected: Boolean = false) {
        val b = JToggleButton(icon, selected); style(b, tip)
        b.addActionListener { setTool(t) }
        toolGroup.add(b); bar.add(b); toolButtons[t] = b
        keyStroke?.let { key(it) { setTool(t) } }
    }

    /** Werkzeug wählen: Knopf markieren, Einstellungen dazu zeigen. */
    private fun setTool(t: PcTool) {
        toolButtons[t]?.isSelected = true
        if (t == PcTool.TAPE) toolGroup.clearSelection()
        view?.tool = t
        showOptions()
    }


    private fun currentColor(v: PageView) = when (v.tool) {
        PcTool.MARKER -> v.marker.color
        PcTool.HILITE -> if (v.hiliteKind == de.belm.pdfcanvas.Highlight.HL_MARK) v.hilite.color else v.underline.color
        PcTool.TEXT -> v.textColor; PcTool.SHAPE -> v.shape.color; PcTool.TAPE -> v.tape.color
        else -> v.pen.color
    }

    /** Leisten-Teil mit den Einstellungen des Werkzeugs (wie die Werkzeug-Panels der App, nur flach). */
    private fun showOptions() {
        options.removeAll()
        val v = view
        fun label(t: String) = JLabel(t).apply { foreground = Theme.MUTED }
        fun spinner(value: Double, min: Double, max: Double, step: Double, set: (Float) -> Unit) = javax.swing.JSpinner(javax.swing.SpinnerNumberModel(value, min, max, step)).apply {
            isFocusable = false; (editor as? javax.swing.JSpinner.DefaultEditor)?.textField?.apply { isFocusable = false; columns = 3 }
            addChangeListener { set((value as Number).toFloat()); saveTools() }
        }
        fun <T> combo(items: List<Pair<T, String>>, cur: T, set: (T) -> Unit) = javax.swing.JComboBox(items.map { L.t(it.second) }.toTypedArray()).apply {
            isFocusable = false; selectedIndex = items.indexOfFirst { it.first == cur }.coerceAtLeast(0)
            addActionListener { set(items[selectedIndex].first); bar.repaint() }
        }
        if (v != null) when (v.tool) {
            PcTool.PEN -> { options.add(label(L.t("Breite"))); options.add(spinner(v.pen.widthMm.toDouble(), 0.1, 5.0, 0.05) { v.pen.widthMm = it }); options.add(label("mm")) }
            PcTool.MARKER -> { options.add(label(L.t("Breite"))); options.add(spinner(v.marker.widthMm.toDouble(), 1.0, 20.0, 0.5) { v.marker.widthMm = it }); options.add(label("mm")) }
            PcTool.HILITE -> options.add(combo(listOf(de.belm.pdfcanvas.Highlight.HL_MARK to "Markieren", de.belm.pdfcanvas.Highlight.HL_UNDER to "Unterstreichen",
                de.belm.pdfcanvas.Highlight.HL_STRIKE to "Durchstreichen", de.belm.pdfcanvas.Highlight.HL_WAVY to "Wellenlinie"), v.hiliteKind) { v.hiliteKind = it })
            PcTool.SHAPE -> {
                options.add(combo(de.belm.pdfcanvas.Shape.entries.map { it to it.label }, v.shapeKind) { v.shapeKind = it })
                options.add(label(L.t("Breite"))); options.add(spinner(v.shape.widthMm.toDouble(), 0.1, 5.0, 0.05) { v.shape.widthMm = it })
                options.add(javax.swing.JCheckBox(L.t("Gefüllt"), v.shapeFill != 0).apply { isFocusable = false; isOpaque = false
                    addActionListener { v.shapeFill = if (isSelected) ((v.shape.color and 0xFFFFFF) or 0x40000000) else 0 } })
                options.add(javax.swing.JCheckBox(L.t("Gestrichelt"), v.shapeDash).apply { isFocusable = false; isOpaque = false; addActionListener { v.shapeDash = isSelected } })
            }
            PcTool.TEXT -> {
                options.add(kindBox); options.add(sizeBox)
                options.add(JButton(L.t("Tabelle")).apply { isFocusable = false; addActionListener { view?.let { Features.table(this@MainWindow, it) } } })
            }
            PcTool.LASSO -> {
                fun act(t: String, run: () -> Unit) = JButton(t).apply { isFocusable = false; addActionListener { run() } }
                options.add(act(L.t("Kopieren")) { v.copySelection() }); options.add(act(L.t("Ausschneiden")) { v.copySelection(cut = true) })
                options.add(act(L.t("Einfügen")) { v.paste() }); options.add(act(L.t("Löschen")) { v.deleteSelection() })
            }
            PcTool.TAPE -> { options.add(label(L.t("Abdeckband") + " · " + L.t("Höhe"))); options.add(spinner(v.tape.widthMm.toDouble(), 2.0, 20.0, 0.5) { v.tape.widthMm = it }); options.add(label("mm")) }
            else -> {}
        }
        bar.revalidate(); bar.repaint()
    }

    private fun key(stroke: String, run: () -> Unit) {
        val root = rootPane
        root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(stroke), stroke)
        root.actionMap.put(stroke, object : javax.swing.AbstractAction() { override fun actionPerformed(e: java.awt.event.ActionEvent?) = run() })
    }

    private fun saveTools() {
        val v = view ?: return
        ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE).edit().putInt("pen", v.pen.color).putInt("marker", v.marker.color)
            .putInt("hilite", v.hilite.color).putInt("text", v.textColor).putFloat("penW", v.pen.widthMm).putFloat("markerW", v.marker.widthMm)
            .putInt("under", v.underline.color).putInt("shape", v.shape.color).putFloat("shapeW", v.shape.widthMm).putInt("tape", v.tape.color).putFloat("tapeW", v.tape.widthMm).apply()
    }

    private fun pickColor() {
        val v = view ?: return
        if (v.tool == PcTool.LASSO && v.selection != null) {
            val c = JColorChooser.showDialog(this, L.t("Farbe"), Color(v.pen.color)) ?: return
            v.recolorSelection(c.rgb or 0xFF000000.toInt()); return
        }
        if (v.tool in setOf(PcTool.SHAPE, PcTool.TAPE) || (v.tool == PcTool.HILITE && v.hiliteKind != de.belm.pdfcanvas.Highlight.HL_MARK)) {
            val st = when (v.tool) { PcTool.SHAPE -> v.shape; PcTool.TAPE -> v.tape; else -> v.underline }
            val c = JColorChooser.showDialog(this, L.t("Farbe"), Color(st.color)) ?: return
            st.color = c.rgb or 0xFF000000.toInt(); saveTools(); return
        }
        if (v.tool == PcTool.TEXT) {
            val c = JColorChooser.showDialog(this, L.t("Farbe"), Color(v.textColor)) ?: return
            v.textColor = c.rgb or 0xFF000000.toInt(); saveTools(); return
        }
        val style = when (v.tool) { PcTool.MARKER -> v.marker; PcTool.HILITE -> v.hilite; else -> v.pen }
        val c = JColorChooser.showDialog(this, L.t("Farbe"), Color(style.color)) ?: return
        style.color = c.rgb or 0xFF000000.toInt()
        saveTools()
    }

    companion object {
        /** Arten von Textfeldern, die man am PC tippen kann (Formel: an LaTeX angelehnt wie in der App, z. B. \frac{U}{R}). */
        val KINDS = listOf(de.belm.pdfcanvas.TextKind.TEXT to "Text", de.belm.pdfcanvas.TextKind.FORMULA to "Formel", de.belm.pdfcanvas.TextKind.CODE to "Code",
            de.belm.pdfcanvas.TextKind.NOTE to "Notiz")
    }

    // ---------------------------------------------------------------- Öffnen

    private fun chooseAndOpen() {
        val fc = JFileChooser(file?.parentFile).apply { fileFilter = FileNameExtensionFilter("PDF", "pdf") }
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) open(fc.selectedFile)
    }

    fun open(f: File) {
        if (!closeDoc()) return
        CloudDialogs.busy(this, L.t("Öffne …")) { DocSession.open(ctx, store, f) }
            .onSuccess { store.touchRecent("file:" + f.absolutePath, f.name, it.sha); show(it, f, f.name) }.onFailure { openFailed(it) }
    }

    private fun openCloud() {
        val acc = Nextcloud.accounts(ctx).firstOrNull { Nextcloud.config(ctx, it.id) != null }?.id ?: CloudDialogs.login(this, ctx) ?: return
        val (a, path) = CloudDialogs.pick(this, ctx, acc) ?: return
        if (!closeDoc()) return
        CloudDialogs.busy(this, L.t("Lade vom Server …")) { CloudSync.open(ctx, store, a, path) }
            .onSuccess { s -> store.touchRecent(Nextcloud.recentUri(a, path), path.substringAfterLast('/'), s.sha); show(s, null, path.substringAfterLast('/')); syncLater() }
            .onFailure { openFailed(it) }
    }

    private fun openFailed(e: Throwable) {
        val msg = if (e is InkUnreadable || e is AlreadyOpenPc) e.message else L.t("Datei nicht lesbar") + ": " + (e.message ?: e.javaClass.simpleName)
        JOptionPane.showMessageDialog(this, msg, "PDF Canvas", JOptionPane.ERROR_MESSAGE)
    }

    private fun show(sess: DocSession, f: File?, name: String) {
        try {
            val p = PdfPages(sess.shownPdf)
            pdf = p; session = sess; file = f
            dirty = false; pdfDirty = sess.pdfStale
            val v = PageView(sess.doc, p, sess.imgDir) { changed() }
            v.textKind = KINDS[kindBox.selectedIndex].first; v.textSize = (sizeBox.value as Number).toFloat()
            // Farben und Breiten der Werkzeuge gelten für alle Dokumente und bleiben nach dem Beenden
            val tp = ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE)
            v.pen.color = tp.getInt("pen", v.pen.color); v.marker.color = tp.getInt("marker", v.marker.color)
            v.hilite.color = tp.getInt("hilite", v.hilite.color); v.textColor = tp.getInt("text", v.textColor)
            v.pen.widthMm = tp.getFloat("penW", v.pen.widthMm); v.marker.widthMm = tp.getFloat("markerW", v.marker.widthMm)
            v.underline.color = tp.getInt("under", v.underline.color); v.shape.color = tp.getInt("shape", v.shape.color)
            v.shape.widthMm = tp.getFloat("shapeW", v.shape.widthMm); v.tape.color = tp.getInt("tape", v.tape.color); v.tape.widthMm = tp.getFloat("tapeW", v.tape.widthMm)
            v.night = night
            v.onSelectionChanged = { sel -> if (sel != null && v.tool == PcTool.LASSO) status.text = L.t("Ausgewählt – ziehen verschiebt, Ecke skaliert, Entf löscht") }
            v.onGraph = { k, t -> Features.graph(this, v, k to t) }
            // Notizen von außen ersetzt: erst getipptes Feld abschließen, danach Verlauf verwerfen und neu zeichnen
            sess.beforeReplace = { v.commitText(); v.clearSelection() }
            sess.afterReplace = { v.notesReplaced(); pdfDirty = true }
            // getipptes Feld gewählt: Leiste zeigt seine Art und Größe
            v.onEditChanged = { e -> e?.let { ed ->
                KINDS.indexOfFirst { it.first == ed.kind }.takeIf { it >= 0 }?.let { kindBox.selectedIndex = it }
                sizeBox.value = ed.size.toDouble()
            } }
            view?.let { contentPane.remove(it) }
            contentPane.remove(start)
            view = v
            contentPane.add(v, BorderLayout.CENTER)
            (toolGroup.elements.toList().firstOrNull { it.isSelected })?.doClick()
            showOptions()
            title = name + (if (sess.cloud) " (Nextcloud)" else "") + " – PDF Canvas"
            status.text = sess.openNote?.let { L.t(it) } ?: L.t("Gespeichert")
            revalidate(); repaint()
        } catch (e: Exception) { sess.close(); session = null; openFailed(e) }
    }

    // ---------------------------------------------------------------- Sichern

    private fun changed() {
        session?.let { it.edits++ }
        dirty = true; pdfDirty = true
        status.text = L.t("Nicht gespeichert")
        saveTimer.restart()
        if (session?.cloud == true) cloudTimer.restart()
    }

    /** Notizen sichern; true = gesichert (oder nichts zu tun). Ein Fehler bleibt sichtbar stehen. */
    private fun saveNow(): Boolean {
        val s = session ?: return true
        if (!dirty) return true
        saveTimer.stop()
        return try {
            s.saveNotes(); dirty = false
            status.text = if (pdfDirty) L.t("Notizen gesichert – PDF noch nicht gespeichert (Strg+S)") else L.t("Gespeichert")
            true
        } catch (e: Exception) {
            status.text = L.t("Nicht gespeichert") + ": " + (e.message ?: e.javaClass.simpleName); false
        }
    }

    /**
     * Notizen in die PDF schreiben. Beim ersten Mal für eine fremde PDF fragen: Original überschreiben oder daneben
     * „… annotiert.pdf“ (wie die App). Wurde die Datei inzwischen in einem anderen Programm geändert: fragen.
     */
    private fun savePdf(): Boolean {
        val s = session ?: return true
        view?.commitText()
        if (s.cloud) return cloudSave()
        if (!saveNow()) return false
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val f = file ?: return false
        val key = "pcTarget_" + s.sha
        var to = prefs.getString(key, null)?.let { File(it) }
        if (to == null) {
            val ours = prefs.getString("ownSha_" + s.sha, null) != null || prefs.getString("exSha_" + s.sha, null) != null
            to = if (ours) f else {
                val copy = File(f.parentFile, f.nameWithoutExtension + " annotiert.pdf")
                val opts = arrayOf(L.t("Original überschreiben"), L.t("Daneben speichern"), L.t("Abbrechen"))
                when (JOptionPane.showOptionDialog(this, L.t("Wohin sollen die Notizen gespeichert werden?") + "\n\n" + L.t("Daneben: {0}", copy.name),
                    "PDF Canvas", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, opts, opts[1])) {
                    0 -> f
                    1 -> copy
                    else -> return false
                }
            }
            prefs.edit().putString(key, to.path).commit()
        }
        if (s.target != to) {
            // anderes Ziel als bisher: dessen Stand gilt (Fremdänderungen dort erst ab jetzt erkennen)
            s.target = to
            // gibt es die Datei schon, wurde sie evtl. inzwischen von einem anderen Gerät gespeichert: nie als „unser Stand“
            // annehmen – ein Merker, der nie passt, schickt das Speichern durch die Prüfung (eigene Fassung → zusammenführen,
            // fremde → fragen)
            if (to.exists()) prefs.edit().putString("exTail_" + s.sha, "").commit()
            else prefs.edit().remove("exTail_" + s.sha).commit()
        }
        return writePdf(s, to, overwrite = false)
    }

    private fun writePdf(s: DocSession, to: File, overwrite: Boolean): Boolean {
        val r = CloudDialogs.busy(this, L.t("Speichere …")) { s.savePdf(overwrite, to) }
        r.onSuccess {
            pdfDirty = false
            view?.relayout()
            status.text = (s.openNote?.let { L.t(it) + " · " } ?: "") + L.t("Gespeichert: {0}", to.name)
            return true
        }
        val e = r.exceptionOrNull()!!
        if (e is TargetChangedPc) {
            val opts = arrayOf(L.t("Überschreiben"), L.t("Als Kopie speichern"), L.t("Abbrechen"))
            return when (JOptionPane.showOptionDialog(this, L.t("Die PDF wurde inzwischen in einem anderen Programm geändert."),
                "PDF Canvas", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, opts, opts[1])) {
                0 -> writePdf(s, to, overwrite = true)
                1 -> {
                    val fc = JFileChooser(to.parentFile).apply { selectedFile = File(to.parentFile, to.nameWithoutExtension + " (Kopie).pdf") }
                    if (fc.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) writePdf(s, fc.selectedFile, overwrite = true) else false
                }
                else -> { status.text = L.t("Nicht gespeichert"); false }
            }
        }
        e.printStackTrace()
        status.text = L.t("Nicht gespeichert") + ": " + (e.message ?: e.javaClass.simpleName)
        return false
    }

    // ---------------------------------------------------------------- WebDAV

    /** Ansicht nach Übernehmen/Zusammenführen auffrischen (Oberflächen-Thread). */
    private fun refreshAfter(r: CloudSync.Sync) {
        val s = session ?: return
        when (r) {
            CloudSync.Sync.ADOPTED, CloudSync.Sync.MERGED -> {
                view?.relayout(); pdfDirty = true
                status.text = if (r == CloudSync.Sync.MERGED) L.t("Änderungen vom anderen Gerät eingearbeitet") else L.t("Neuere Notizen vom WebDAV-Server geladen")
            }
            CloudSync.Sync.CLASH -> askClash(s, pdfOnly = false)
            else -> Unit
        }
    }

    private fun offline() { status.text = L.t("WebDAV nicht erreichbar") + " – " + L.t("Notizen sind hier gesichert") }

    /** Zwei-Fassungen-Frage offen: nicht erneut abgleichen/fragen, bis entschieden ist. */
    private var clashPending = false
    private var lastSync = 0L

    private fun syncLater() {
        val s = session ?: return
        if (clashPending) return
        lastSync = System.currentTimeMillis()
        cloudIo.execute {
            val r = runCatching { CloudSync.syncNotes(s, s.dirty()) }
            SwingUtilities.invokeLater { if (session === s) r.onSuccess { refreshAfter(it) }.onFailure { offline() } }
        }
    }

    private fun pushNotesLater() {
        val s = session ?: return
        if (!s.cloud) return
        saveNow()
        cloudIo.execute {
            val ok = runCatching { CloudSync.pushNotes(s) }
            SwingUtilities.invokeLater {
                if (session !== s) return@invokeLater
                ok.onSuccess { up -> if (!up && !clashPending) syncLater() }.onFailure { offline() }
            }
        }
    }

    /** Zwei Fassungen, die sich nicht von selbst zusammenführen lassen: fragen (wie showClash in der App). */
    private fun askClash(s: DocSession, pdfOnly: Boolean) {
        if (clashPending) return
        clashPending = true
        try { askClash0(s, pdfOnly) } finally { clashPending = false }
    }

    private fun askClash0(s: DocSession, pdfOnly: Boolean) {
        val opts = if (pdfOnly) arrayOf(L.t("Diese hier behalten"), L.t("Abbrechen"))
            else arrayOf(L.t("Zusammenführen"), L.t("Diese hier behalten"), L.t("Die vom Server"))
        val msg = if (pdfOnly) L.t("Die PDF auf dem Server wurde inzwischen in einem anderen Programm geändert.")
            else L.t("Auf dem Server liegen andere Notizen als hier (zwei Fassungen).")
        val r = JOptionPane.showOptionDialog(this, msg, L.t("Zwei Fassungen"), JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, opts, opts[0])
        when {
            pdfOnly && r == 0 -> cloudSave(force = true)
            !pdfOnly && r == 0 -> CloudDialogs.busy(this, L.t("Führe zusammen …")) { CloudSync.mergeRemote(s) }
                .onSuccess { refreshAfter(CloudSync.Sync.MERGED) }.onFailure { status.text = L.t("Nicht zusammengeführt: {0}", it.message ?: "") }
            !pdfOnly && r == 1 -> cloudSave(force = true)
            !pdfOnly && r == 2 -> CloudDialogs.busy(this, L.t("Lade vom Server …")) { CloudSync.takeRemote(s) }
                .onSuccess { refreshAfter(CloudSync.Sync.ADOPTED) }.onFailure { status.text = it.message ?: "" }
        }
    }

    /** PDF + Notizen auf den Server (beim ersten Mal fragen: Original überschreiben oder „… annotiert.pdf“ daneben). */
    private fun cloudSave(force: Boolean = false): Boolean {
        val s = session ?: return true
        if (!saveNow()) return false
        if (CloudSync.needsMode(ctx, s.sha)) {
            val opts = arrayOf(L.t("Original überschreiben"), L.t("Daneben speichern"), L.t("Abbrechen"))
            val mode = when (JOptionPane.showOptionDialog(this, L.t("Wohin sollen die Notizen gespeichert werden?"), "PDF Canvas",
                JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, opts, opts[1])) {
                0 -> Nextcloud.Mode.ORIGINAL; 1 -> Nextcloud.Mode.COPY; else -> return false
            }
            CloudDialogs.busy(this, L.t("Verbinde …")) { Nextcloud.chooseMode(ctx, s.sha, mode) }
        }
        val r = CloudDialogs.busy(this, L.t("Speichere auf dem Server …")) { CloudSync.pushPdf(s, force) }
        r.onSuccess { pdfDirty = false; status.text = L.t("Gespeichert") + " (Nextcloud)"; return true }
        val e = r.exceptionOrNull()!!
        if (e is Nextcloud.Clash) {
            // nur die Notizen kollidieren und der gemeinsame Stand ist bekannt: zusammenführen, dann noch einmal speichern
            if (!e.pdfOnly && NoteMerge.hasBase(ctx, s.sha)) {
                val m = CloudDialogs.busy(this, L.t("Führe zusammen …")) { CloudSync.mergeRemote(s) }
                if (m.isSuccess) { refreshAfter(CloudSync.Sync.MERGED); return cloudSave() }
            }
            askClash(s, e.pdfOnly); return false
        }
        status.text = L.t("Nicht hochgeladen ({0}) – Notizen sind hier gesichert", e.message ?: e.javaClass.simpleName)
        return false
    }

    // ---------------------------------------------------------------- Schließen

    private fun closeDoc(): Boolean {
        if (session == null) return true
        view?.commitText()
        if (!saveNow() || (pdfDirty && !savePdf())) {
            val r = JOptionPane.showConfirmDialog(this, L.t("Die PDF ist nicht gespeichert (die Notizen bleiben in PDF Canvas erhalten). Trotzdem schließen?"),
                "PDF Canvas", JOptionPane.YES_NO_OPTION)
            if (r != JOptionPane.YES_OPTION) return false
        }
        cloudTimer.stop()
        pdf?.close(); pdf = null; session?.close(); session = null
        view?.let { contentPane.remove(it) }; view = null
        title = "PDF Canvas"; status.text = " "; pageLabel.text = " "
        showStart()
        return true
    }
}
