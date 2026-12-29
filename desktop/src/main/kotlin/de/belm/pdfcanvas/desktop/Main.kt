package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.InkUnreadable
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Nextcloud
import de.belm.pdfcanvas.NoteMerge
import de.belm.pdfcanvas.PageLink
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.deutsch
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
    val ctx = Context()
    val files = args.map { File(it).absoluteFile }
    // läuft schon ein Fenster, öffnet es die Dateien als Tabs
    val handover = Handover(File(ctx.baseDir, "open"))
    if (files.isNotEmpty() && !handover.claim() && handover.send(files)) return
    setupLook(Theme.wantsDark(design(ctx)))
    L.init(ctx)
    javax.swing.JComponent.setDefaultLocale(L.locale) // „Abbrechen“, „Ja“ und die Dateiauswahl in der Sprache des Programms
    Fonts.init(ctx)
    Thread { runCatching { Store(ctx).cleanTemp() } }.apply { isDaemon = true }.start()
    SwingUtilities.invokeLater { MainWindow(ctx, Store(ctx), handover).apply { restorePlace(); isVisible = true; files.forEach(::open) } }
}

/** Gewähltes Design (wie „Design“ in der App, Standard hell). */
fun design(ctx: Context): String = ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE).getString("design", "light") ?: "light"

/** Hell oder dunkles Graphit, Akzent-Blau, runde Ecken wie die App (FlatLaf). Geht auch, während Fenster offen sind. */
fun setupLook(dark: Boolean = false) {
    Theme.apply(dark)
    if (dark) com.formdev.flatlaf.FlatDarkLaf.setup() else com.formdev.flatlaf.FlatLightLaf.setup()
    fun c(x: Color) = javax.swing.plaf.ColorUIResource(x)
    mapOf(
        "Panel.background" to c(Theme.PANEL), "RootPane.background" to c(Theme.DEEP), "Component.accentColor" to c(Theme.ACCENT),
        "Component.focusColor" to c(Theme.ACCENT), "Button.background" to c(Theme.TILE), "Button.borderColor" to c(Theme.LINE),
        "Button.foreground" to c(Theme.TEXT), "Button.default.background" to c(Theme.TEXT), "Button.default.foreground" to c(Theme.PRIMARY_TEXT),
        // (das helle FlatLaf färbt den Knopf mit Fokus hellblau: weiße Schrift darauf war unlesbar)
        "Button.default.focusedBackground" to c(Theme.TEXT), "PasswordField.background" to c(Theme.TILE),
        "Button.default.borderColor" to c(Theme.TEXT), "Button.default.focusedBorderColor" to c(Theme.ACCENT),
        "ToggleButton.background" to c(Theme.PANEL), "ToggleButton.selectedBackground" to c(Theme.RAISED),
        "ToggleButton.selectedForeground" to c(Theme.TEXT), "Label.foreground" to c(Theme.TEXT), "TextField.background" to c(Theme.TILE),
        "TextField.foreground" to c(Theme.TEXT), "FormattedTextField.background" to c(Theme.TILE), "TextArea.background" to c(Theme.TILE),
        "List.background" to c(Theme.PANEL), "List.selectionBackground" to c(Theme.RAISED), "List.selectionForeground" to c(Theme.TEXT),
        "OptionPane.background" to c(Theme.PANEL), "ToolTip.background" to c(Theme.TILE), "ToolTip.foreground" to c(Theme.TEXT),
        "ComboBox.background" to c(Theme.TILE), "Spinner.background" to c(Theme.TILE), "Component.borderColor" to c(Theme.LINE),
        "PopupMenu.background" to c(Theme.PANEL), "MenuItem.background" to c(Theme.PANEL), "Menu.background" to c(Theme.PANEL),
        "MenuItem.selectionBackground" to c(Theme.RAISED), "Menu.selectionBackground" to c(Theme.RAISED), "MenuItem.selectionForeground" to c(Theme.TEXT),
        "Menu.selectionForeground" to c(Theme.TEXT), "MenuBar.background" to c(Theme.DEEP), "TitlePane.background" to c(Theme.DEEP),
        "TitlePane.inactiveBackground" to c(Theme.DEEP), "PopupMenu.borderColor" to c(Theme.LINE), "Separator.foreground" to c(Theme.LINE),
        "ScrollPane.background" to c(Theme.BG), "Viewport.background" to c(Theme.BG), "ScrollBar.track" to c(Theme.BG),
        "ScrollBar.thumb" to c(Theme.LINE_STRONG), "Dialog.background" to c(Theme.PANEL), "CheckBox.background" to c(Theme.PANEL),
    ).forEach { (k, v) -> UIManager.put(k, v) }
    UIManager.put("Button.arc", 10); UIManager.put("ToggleButton.arc", 10); UIManager.put("Component.arc", 10); UIManager.put("TextComponent.arc", 10)
    UIManager.put("Desk.background", c(Theme.DESK))   // Bildlaufleiste auf dem Tisch hinter der Seite
    // der Klick, der ein Menü schließt, zeichnet oder radiert nicht auch noch; rechts daneben geklickt öffnet er gleich das nächste
    UIManager.put("PopupMenu.consumeEventOnClose", javax.swing.UIDefaults.ActiveValue { (java.awt.EventQueue.getCurrentEvent() as? java.awt.event.MouseEvent)?.button != java.awt.event.MouseEvent.BUTTON3 })
    UIManager.put("PopupMenu.arc", 12); UIManager.put("ScrollBar.thumbArc", 999); UIManager.put("ScrollBar.width", 10)
    UIManager.put("MenuItem.selectionArc", 8); UIManager.put("Button.toolbar.hoverBackground", Theme.TILE)
    UIManager.put("Slider.trackValueColor", Theme.ACCENT); UIManager.put("Slider.thumbColor", Theme.TEXT); UIManager.put("Slider.trackColor", Theme.LINE)
    UIManager.put("Slider.hoverThumbColor", Theme.TEXT); UIManager.put("Slider.pressedThumbColor", Theme.TEXT); UIManager.put("Slider.trackWidth", 3); UIManager.put("Slider.thumbSize", Dimension(15, 15))
    UIManager.put("Button.toolbar.selectedBackground", Theme.RAISED); UIManager.put("TitlePane.unifiedBackground", true)
    // etwas enger als üblich: sonst passt das Fenster mit allen neun Menüs nicht auf einen halben Laptop-Bildschirm (1920×1080 bei 150 %)
    UIManager.put("MenuBar.itemMargins", java.awt.Insets(3, 6, 3, 6))
    UIManager.put("TitlePane.titleMinimumWidth", 0)   // im schmalen Fenster gehört die Zeile den Menüs; wie die Datei heißt, steht am Tab
    for (k in listOf("LabelUI", "ToolTipUI", "RootPaneUI")) UIManager.put(k, PlainUI::class.java.name)
    mapOf("background" to Theme.DEEP, "selectedBackground" to Theme.PANEL, "hoverColor" to Theme.RAISED, "focusColor" to Theme.PANEL, "underlineColor" to Theme.ACCENT,
        "foreground" to Theme.TEXT2, "selectedForeground" to Theme.TEXT, "tabSeparatorColor" to Theme.LINE, "contentAreaColor" to Theme.LINE).forEach { (k, v) -> UIManager.put("TabbedPane.$k", c(v)) }
    UIManager.put("TabbedPane.tabHeight", 34); UIManager.put("TabbedPane.showTabSeparators", true); UIManager.put("TabbedPane.tabInsets", java.awt.Insets(4, 12, 4, 10))
    // wie FlatLaf.updateUI(), aber ohne schon geschlossene Fenster: die meldeten ihre Tastenkürzel wieder an und blieben für immer im Speicher
    java.awt.Window.getWindows().filter { it.isDisplayable }.forEach(SwingUtilities::updateComponentTreeUI)
}

/**
 * Das Fenster: alle offenen Dokumente als Tabs (wie in der App), eins oder zwei davon im Bild (Splitscreen), sonst die Bibliothek.
 * Sichern, Speichern und WebDAV macht jedes Dokument für sich ([OpenDoc]).
 */
class MainWindow internal constructor(private val ctx: Context, internal val store: Store, handover: Handover? = null, private val updates: NewVersion = NewVersion(ctx)) : JFrame("PDF Canvas") {
    /** Offene Dokumente in der Reihenfolge der Tabs. */
    internal val docs = ArrayList<OpenDoc>()
    /** Hält Tabs, Seitenzahl und Zoom aktuell. */
    private val tick = Timer(250) { refreshState() }
    /** Links und rechts im Bild (ohne Splitscreen eins); bleibt gemerkt, solange die Bibliothek davor liegt. */
    internal var panes = emptyList<OpenDoc>(); private set
    /** Das bediente Dokument; null = Bibliothek. */
    internal var cur: OpenDoc? = null; private set
    internal val view get() = cur?.view
    /** Splitscreen mit nur einem offenen Dokument: das nächste geöffnete erscheint rechts neben diesem. */
    private var beside: OpenDoc? = null
    private var uses = 0
    private val tools = Tools().apply { load(ctx) }
    /** Speicherstand und Meldungen, fest neben den Tabs. */
    private val status = object : JLabel(" ", RIGHT) {
        init { border = javax.swing.BorderFactory.createEmptyBorder(0, 16, 0, 10) }
        // lange Meldungen drängen die Tabs nicht weg: dann gekürzt, ganz im Hinweis
        override fun getPreferredSize(): Dimension = super.getPreferredSize().apply { width = minOf(width, 130) }
    }
    private val pageLabel = JLabel(" ")
    /** Ein Netz-Auftrag nach dem anderen (wie Nextcloud.ioLock in der App). */
    internal val cloudIo = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "cloud").apply { isDaemon = true } }
    private fun row() = JPanel(FlowLayout(FlowLayout.LEFT, 1, 0))
    /** Leiste: Datei und Suche, Werkzeuge, Einstellungen des gewählten Werkzeugs, Seite und Zoom. */
    private val files = row(); private val toolBox = row(); private val options = row(); private val nav = row()
    /** Einstellungen des Werkzeugs unter der Leiste (Knopf neben den Farben). */
    internal val panel = Floating(ColumnsLayout(), padV = 8)
    private val zoomLabel = JLabel(" ", JLabel.CENTER)
    private val sideBtn = ToolButton(LineIcon.side())
    private val twoBtn = ToolButton(LineIcon.two())
    private val prefs = ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE)
    /** Lage des Fensters, wenn es nicht den ganzen Bildschirm füllt. */
    private var normal = bounds
    internal lateinit var undoBtn: JButton
    private lateinit var redoBtn: JButton
    private var curTool = PcTool.MOUSE
    /** Regler: erst sichern, wenn man kurz stillhält (jedes Sichern schreibt bis auf die Platte). */
    private val toolTimer = Timer(400) { tools.save(ctx) }.apply { isRepeats = false }
    /** Zuletzt gezeigte Einstellungen – das Panel wird nur neu gebaut, wenn es nötig ist. */
    private var chip: Chip? = null
    private val toolGroup = ButtonGroup()
    private var calc: CalcWindow? = null
    /** Nachtmodus (gemerkt); vor init deklariert, weil das Menü ihn beim Aufbau setzt. */
    private var night = false
    /** Menüpunkte, die ein offenes Dokument brauchen; vor init deklariert (siehe [night]). */
    private val docItems = ArrayList<javax.swing.JMenuItem>()
    internal val toolButtons = HashMap<PcTool, JToggleButton>()
    /** Startseite (Bibliothek wie in der App), solange kein Dokument offen ist. */
    private var library: Library? = null
    /** Wo man dort zuletzt war: zurück aus dem Dokument geht es im selben Ordner weiter. */
    private var place: Library.Loc = Library.Loc.Home
    /** Dokument mit Leiste, Einstellungen und Statuszeile. */
    internal val stage = Stage(DockBar(files, toolBox, options, nav), panel)
    /** Tabs über Dokument und Bibliothek (ihre Seiten sind leer, die Dokument-Fläche liegt darunter); ohne offenes Dokument unsichtbar. */
    internal val tabs = object : javax.swing.JTabbedPane(TOP, SCROLL_TAB_LAYOUT) {
        /** Sonst wechselt jede Maustaste den Tab: die mittlere schließt, die rechte öffnet das Menü. */
        override fun processMouseEvent(e: java.awt.event.MouseEvent) {
            if (e.button <= java.awt.event.MouseEvent.BUTTON1) { super.processMouseEvent(e); return }
            val d = docs.getOrNull(indexAtLocation(e.x, e.y)) ?: return
            if (e.id == java.awt.event.MouseEvent.MOUSE_RELEASED) if (SwingUtilities.isMiddleMouseButton(e)) closeDoc(d) else tabMenu(d).show(this, e.x, e.y)
        }
    }
    /** Eigene Änderungen an der Tab-Leiste sind kein Klick. */
    private var tabSync = false
    private val splitBtn = ToolButton(LineIcon.split())
    /** Zur Bibliothek, vorn in der Tab-Leiste (dort liegt sie wie ein erster Tab). */
    private val homeBtn = ToolButton(LineIcon.library(20))
    private val banner = JPanel(BorderLayout()).apply { isVisible = false }

    internal val pdfTools = PdfToolsPc(this, ctx)
    internal fun calcWindow() = calc ?: CalcWindow(this, ctx, { s -> view?.insertText(s); view != null }) { f ->
        // „plot …“: Graph der Funktion mitten auf die Seite (wie die Schnelleingabe der App)
        view?.insertText(de.belm.pdfcanvas.GraphSpec(listOf(de.belm.pdfcanvas.GraphFn(f, 0xFF0D33BF.toInt())), -5.0, 5.0, -5.0, 5.0, BooleanArray(4) { it != 2 }, false).toJson(), de.belm.pdfcanvas.TextKind.GRAPH)
        view != null
    }.also { calc = it }

    init {
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        javaClass.getResource("/pdf-canvas.png")?.let { iconImage = javax.imageio.ImageIO.read(it) }
        size = startSize(java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds)
        setLocationRelativeTo(null); normal = bounds
        addComponentListener(object : java.awt.event.ComponentAdapter() {
            // später: beim Maximieren meldet Windows die neue Lage noch vor dem neuen Zustand
            override fun componentResized(e: java.awt.event.ComponentEvent) = SwingUtilities.invokeLater { if (extendedState == NORMAL) normal = bounds }
            override fun componentMoved(e: java.awt.event.ComponentEvent) = componentResized(e)
        })
        if (prefs.contains("side")) stage.sideOpen = prefs.getBoolean("side", false)
        buildNav()
        restyle()

        files.add(sideBtn.apply { style(this, L.t("Seitenleiste") + "  (F4)"); addActionListener { toggleSide() } })
        // Symbole statt Text (Namen und Kürzel im Hinweis beim Darüberfahren); Knöpfe fest 44 px wie in der App
        button(files, LineIcon.save(), "ctrl S", L.t("Speichern") + "  (" + L.t("Strg") + "+S)") { cur?.savePdf() }
        key("ctrl T") { toLibrary() }
        key("ctrl O") { chooseAndOpen() }
        key("ctrl shift O") { openCloud() }
        gap(files)
        undoBtn = button(files, LineIcon.undo(), "ctrl Z", L.t("Rückgängig") + "  (" + L.t("Strg") + "+Z)") { view?.undo(); refreshState() }
        redoBtn = button(files, LineIcon.redo(), "ctrl Y", L.t("Wiederholen") + "  (" + L.t("Strg") + "+Y)") { view?.redo(); refreshState() }
        gap(files)
        button(files, LineIcon.search(22), null, L.t("Suchen") + "  (" + L.t("Strg") + "+F)") { view?.let { Features.search(this, it) } }
        toolButton(LineIcon.mouse(), L.t("Maus") + "  (V)", PcTool.MOUSE, "V")
        toolButton(LineIcon.hand(), L.t("Verschieben") + "  (" + L.t("Leertaste") + ")", PcTool.HAND, "SPACE")
        gap(toolBox)
        toolButton(LineIcon.pen { view?.let { Color(it.pen.color) } }, L.t("Stift") + "  (P)", PcTool.PEN, "P")
        toolButton(LineIcon.marker { view?.let { Color(it.marker.color) } }, L.t("Textmarker") + "  (M)", PcTool.MARKER, "M")
        toolButton(LineIcon.hilite { view?.let { Color(if (it.hiliteKind == de.belm.pdfcanvas.Highlight.HL_MARK) it.hilite.color else it.underline.color) } }, L.t("Text markieren") + "  (H)", PcTool.HILITE, "H")
        toolButton(LineIcon.shape { view?.let { Color(it.shape.color) } }, L.t("Formen") + "  (F)", PcTool.SHAPE, "F")
        toolButton(LineIcon.eraser(), L.t("Radierer") + "  (E)", PcTool.ERASER, "E")
        toolButton(LineIcon.lasso(), "Lasso  (L)", PcTool.LASSO, "L")
        toolButton(LineIcon.text(), "Text  (T)", PcTool.TEXT, "T")
        gap(toolBox)
        button(toolBox, LineIcon.calc(), "ctrl R", L.t("Rechner") + "  (" + L.t("Strg") + "+R)") { calcWindow().isVisible = true }
        key("ctrl EQUALS") { zoom(1.25f) }
        key("ctrl ADD") { zoom(1.25f) }
        key("ctrl SUBTRACT") { zoom(1 / 1.25f) }
        key("ctrl SPACE") { calcWindow().isVisible = true }
        key("ESCAPE") {
            val menus = javax.swing.MenuSelectionManager.defaultManager()
            if (menus.selectedPath.isNotEmpty()) menus.clearSelectedPath() else if (stage.panelOpen) stage.panelOpen = false else setTool(PcTool.MOUSE)
        }
        key("DELETE") { view?.run { if (inSight != null) deleteSelection() } }
        key("PAGE_DOWN") { view?.let { it.turnPage(1) } }
        key("PAGE_UP") { view?.let { it.turnPage(-1) } }
        // Strg+Tab wechselt den Tab – auch aus dem Suchfeld heraus, wo Swing damit sonst nur den Fokus weitergibt
        key("ctrl TAB") { step(1) }
        key("ctrl shift TAB") { step(-1) }
        setFocusTraversalKeys(java.awt.KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, setOf(KeyStroke.getKeyStroke("TAB")))
        setFocusTraversalKeys(java.awt.KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, setOf(KeyStroke.getKeyStroke("shift TAB")))

        jMenuBar = menus()
        minimumSize = Dimension(jMenuBar.preferredSize.width + 140, 480)   // alle Menüs, daneben Symbol und Fensterknöpfe
        buildTabs()
        transferHandler = Drop()
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) = quit()
            // zurück im Fenster: am Server könnte inzwischen das Tablet gespeichert haben
            override fun windowActivated(e: WindowEvent) { if (cur != null) panes.forEach { it.shown() } }
        })
        tick.start()
        // Doppelklick auf weitere PDFs; nicht, solange hier eine Frage offen ist (der zweite Start macht dann ein eigenes Fenster auf)
        handover?.let { h -> Timer(400) {
            if (getWindows().none { it is java.awt.Dialog && it.isModal && it.isShowing }) h.take().let { if (it.isNotEmpty()) { toTop(); it.forEach(::open) } }
        }.start() }
        // Abmelden, Herunterfahren, Beenden von außen: die letzten Sekunden noch sichern (nach normalem Schließen ist kein Dokument mehr offen)
        val open = docs   // nur die Liste: mit dem Fenster selbst bliebe es nach dem Schließen im Speicher
        Runtime.getRuntime().addShutdownHook(Thread {
            if (open.isEmpty()) return@Thread
            val done = java.util.concurrent.CountDownLatch(1)
            SwingUtilities.invokeLater { try { open.forEach { it.saveNow() } } finally { done.countDown() } }
            done.await(4, java.util.concurrent.TimeUnit.SECONDS)
        })
        showStart()
    }

    override fun dispose() { tick.stop(); super.dispose() }

    /** Meldung nach einer Seiten-Aktion in der Statuszeile. */
    private fun say(msg: String) { if (msg.isNotEmpty()) cur?.status = msg }

    /** Statuszeile von [d] hat sich geändert; zu sehen ist die des bedienten Dokuments. */
    internal fun showStatus(d: OpenDoc) { if (cur === d) { status.text = d.status; status.toolTipText = d.status } }

    /** Menüs wie das Haupt-/Seitenmenü der App; Kürzel stehen dabei. Aktionen ohne offenes Dokument tun nichts. */
    private fun menus(): javax.swing.JMenuBar {
        val mb = javax.swing.JMenuBar()
        docItems.clear()
        fun menu(t: String, doc: Boolean = false, build: javax.swing.JMenu.() -> Unit) = mb.add(javax.swing.JMenu(L.t(t)).apply(build).also { if (doc) docItems.add(it) })
        /** [doc]: braucht ein offenes Dokument (sonst grau). */
        fun javax.swing.JMenu.item(t: String, ks: String?, run: () -> Unit, doc: Boolean = false) = add(javax.swing.JMenuItem(L.t(t)).apply {
            ks?.let { accelerator = KeyStroke.getKeyStroke(it) }; addActionListener { run() }; if (doc) docItems.add(this)
        })
        /** Bei jedem Öffnen neu füllen. */
        fun javax.swing.JMenu.fresh(fill: () -> Unit) = addMenuListener(object : javax.swing.event.MenuListener {
            override fun menuSelected(e: javax.swing.event.MenuEvent?) = fill()
            override fun menuDeselected(e: javax.swing.event.MenuEvent?) {}
            override fun menuCanceled(e: javax.swing.event.MenuEvent?) {}
        })
        fun withView(run: (PageView) -> Unit) = { view?.let(run); Unit }
        fun withDoc(run: (OpenDoc) -> Unit) = { cur?.let(run); Unit }
        menu("Datei") {
            item("Öffnen …", "ctrl O", { chooseAndOpen() })
            item("Datei auf dem Server öffnen …", "ctrl shift O", { openCloud() })
            item("Leeres Heft …", null, { newNotebook() })
            item("Speichern", "ctrl S", withDoc { it.savePdf() }, true)
            addSeparator()
            item("Exportieren …", "ctrl E", withDoc { d -> Features.export(this@MainWindow, ctx, d.session, d.name) { say(it) } }, true)
            item("Drucken …", "ctrl P", withDoc { d -> Features.print(this@MainWindow, ctx, d.session) { say(it) } }, true)
            addSeparator()
            item("Papierkorb …", null, { trash() })
            item("Frühere Fassungen …", null, withDoc { d -> Features.versions(this@MainWindow, d.session) { d.view.layoutChanged(); d.pdfDirty = true; d.status = L.t("Fassung wiederhergestellt") } }, true)
            item("Schließen", "ctrl W", { closeDoc() }, true)
            addSeparator()
            item("Beenden", "ctrl Q", ::quit)
        }
        menu("Bearbeiten", doc = true) {
            item("Rückgängig", "ctrl Z", withView { it.undo() })
            item("Wiederholen", "ctrl Y", withView { it.redo() })
            addSeparator()
            item("Ausschneiden", "ctrl X", withView { it.copySelection(cut = true) })
            item("Kopieren", "ctrl C", withView { it.copySelection() })
            item("Einfügen", "ctrl V", { paste() })
            item("Alles auf der Seite auswählen", "ctrl A", withView { it.selectAll() })
            item("Auswahl löschen", null, withView { it.deleteSelection() })
        }
        menu("Einfügen", doc = true) {
            item("Bild …", "ctrl I", withView { v ->
                val fc = Features.chooser(ctx).apply { fileFilter = FileNameExtensionFilter(L.t("Bilder"), *Pics.EXT) }
                if (fc.showOpenDialog(this@MainWindow) == JFileChooser.APPROVE_OPTION) { Features.remember(ctx, fc.selectedFile); if (!v.insertImage(fc.selectedFile)) say(L.t("Bild unlesbar: {0}", fc.selectedFile.name)) }
            })
            item("Tabelle …", null, withView { Features.table(this@MainWindow, it) })
            item("Graph …", "ctrl G", withView { Features.graph(this@MainWindow, it) })
        }
        menu("Seite", doc = true) {
            item("Rand rechts anbauen / einfahren", "ctrl M", withView { say(PageOps.cycleMargin(it)) })
            item("Ränder einstellen …", null, withView { marginsDialog(it) })
            addSeparator()
            item("Neue Seite danach …", "ctrl N", withView { v -> askPage(v, { Features.pickPaper(this@MainWindow, v.doc.paper ?: de.belm.pdfcanvas.Paper.DEFAULT) }) { p, paper -> PageOps.insertBlank(v, p, paper) } })
            item("Papier dieser Seite …", null, withView { v ->
                val r = v.refs[v.currentPage()]
                if (!r.blank) say(L.t("Nur eingefügte Seiten haben ein eigenes Papier")) else askPage(v, { Features.pickPaper(this@MainWindow, r.paper) }) { p, paper -> PageOps.setPagePaper(v, p, paper) }
            })
            item("Seite drehen", "ctrl shift R", withView { say(PageOps.rotatePage(it, it.currentPage())) })
            item("Seite nach oben", "ctrl shift UP", withView { PageOps.movePage(it, it.currentPage(), it.currentPage() - 1) })
            item("Seite nach unten", "ctrl shift DOWN", withView { PageOps.movePage(it, it.currentPage(), it.currentPage() + 1) })
            addSeparator()
            fun yes(q: String) = (JOptionPane.showConfirmDialog(this@MainWindow, q, "PDF Canvas", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION).takeIf { it }
            item("Notizen dieser Seite löschen", null, withView { v -> askPage(v, { yes(L.t("Alle Notizen auf Seite {0} löschen? (Rückgängig möglich)", it + 1)) }) { p, _ -> PageOps.clearPage(v, p) } })
            item("Seite entfernen", null, withView { v ->
                askPage(v, { yes(L.t("Seite {0} aus dem Dokument nehmen? (Rückgängig möglich)", it + 1)) }) { p, _ -> if (!PageOps.deletePage(v, p)) say(L.t("Die letzte Seite bleibt")) }
            })
        }
        menu("Ansicht") {
            item("Suchen …", "ctrl F", { view?.let { Features.search(this@MainWindow, it) } ?: library?.focusSearch() })
            item("Gehe zu Seite …", "ctrl J", withView { Features.goTo(this@MainWindow, it) }, true)
            item("Zurück zur vorigen Stelle", "alt LEFT", withView(::jumpBack), true)
            addSeparator()
            item("Seitenleiste", "F4", { toggleSide() }, true)
            item("Inhalt und Lesezeichen", "ctrl B", { toggleSide(contents = true) }, true)
            item("Zwei Seiten nebeneinander", null, withView { toggleTwo(it) }, true)
            addSeparator()
            item("Vergrößern", "ctrl PLUS", withView { it.zoomAt(1.25f, it.width / 2f, it.height / 2f) }, true)
            item("Verkleinern", "ctrl MINUS", withView { it.zoomAt(1 / 1.25f, it.width / 2f, it.height / 2f) }, true)
            item("An Breite anpassen", "ctrl 0", withView { it.fitWidth() }, true)
            addSeparator()
            item("Splitscreen an / aus", null, { split() }, true)
            item("Seiten tauschen", null, withDoc { d -> if (panes.size > 1) { panes = panes.reversed(); arrange(d) } }, true)
            item("Nächster Tab", "ctrl TAB", { step(1) }, true)
            addSeparator()
            add(javax.swing.JMenu(L.t("Design")).apply { fresh { removeAll(); designMenu().components.filterIsInstance<javax.swing.JMenuItem>().forEach { add(it) } } })
            add(javax.swing.JCheckBoxMenuItem(L.t("Nachtmodus")).apply {
                accelerator = KeyStroke.getKeyStroke("ctrl D")
                addActionListener { night = isSelected; panes.forEach { it.view.night = night }; stage.repaint(); ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE).edit().putBoolean("night", night).apply() }
                night = ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE).getBoolean("night", false); isSelected = night
            })
        }
        menu("Werkzeuge") {
            // Taste steht nur dabei: als Menü-Kürzel griffe sie auch beim Tippen in Eingabefelder
            for ((t, n, k) in listOf(Triple(PcTool.MOUSE, "Maus", "V"), Triple(PcTool.HAND, "Verschieben", "Leertaste"), Triple(PcTool.PEN, "Stift", "P"), Triple(PcTool.MARKER, "Textmarker", "M"), Triple(PcTool.HILITE, "Text markieren", "H"), Triple(PcTool.SHAPE, "Formen", "F"),
                Triple(PcTool.ERASER, "Radierer", "E"), Triple(PcTool.LASSO, "Lasso", "L"), Triple(PcTool.TEXT, "Text", "T")))
                add(javax.swing.JMenuItem(L.t(n) + "  (" + L.t(k) + ")").apply { addActionListener { setTool(t) }; docItems.add(this) })
            addSeparator()
            item("Rechner (Rechnen, Umrechnen, plot …)", "ctrl R", { calcWindow().isVisible = true })
        }
        menu("PDF-Werkzeuge") { fresh { pdfTools.fill(popupMenu) } }
        menu("Lernen", doc = true) {
            item("Abdeckband", "ctrl shift T", { setTool(PcTool.TAPE) })
            add(javax.swing.JCheckBoxMenuItem(L.t("Textmarkierungen verdecken")).apply {
                addActionListener { Learn.hideMarks = isSelected; Learn.open.clear(); stage.repaint() }
            })
            item("Alles wieder zudecken", null, { Learn.open.clear(); Ink2D.tapeOpen.clear(); stage.repaint() })
            addSeparator()
            add(javax.swing.JMenuItem(L.t("Strg+Klick deckt ein Band oder eine Markierung auf")).apply { isEnabled = false })
        }
        menu("Hilfe") {
            item("Nach neuer Version suchen …", null, { updates.ask(this@MainWindow); refreshBanner() })
            add(javax.swing.JCheckBoxMenuItem(L.t("Automatisch nachsehen") + " (" + L.t("einmal am Tag beim Start") + ")", updates.auto).apply {
                addActionListener { updates.auto = isSelected; updates.check(::refreshBanner); refreshBanner() }
            })
            addSeparator()
            item("Über PDF Canvas …", null, { updates.about(this@MainWindow) })
        }
        docItems.forEach { it.isEnabled = cur != null }
        return mb
    }

    /**
     * Leeres Heft wie in der App: PDF mit leeren A4-Seiten anlegen; die Seiten bekommen das gewählte Papier (als eingefügte
     * Seiten, das Heft merkt sich sein Papier für neue Seiten und Ränder).
     */
    internal fun newNotebook() {
        val sp = javax.swing.JSpinner(javax.swing.SpinnerNumberModel(10, 1, 500, 1))
        val paper = Features.pickPaper(this, title = L.t("Leeres Heft"), pages = sp) ?: return
        val n = sp.value as Int
        val fc = Features.chooser(ctx).apply { selectedFile = Features.free(currentDirectory, L.t("Heft"), "pdf"); fileFilter = FileNameExtensionFilter("PDF", "pdf") }
        var f: File
        while (true) {
            if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return
            f = fc.selectedFile.let { if (it.extension.equals("pdf", true)) it else File(it.path + ".pdf") }
            if (!f.exists()) break
            JOptionPane.showMessageDialog(this, L.t("„{0}“ gibt es schon", f.name))   // noch einmal, anderer Name
        }
        Features.remember(ctx, f)
        val r = CloudDialogs.busy(this, L.t("Lege Heft an …")) {
            org.apache.pdfbox.pdmodel.PDDocument().use { d -> repeat(n) { d.addPage(org.apache.pdfbox.pdmodel.PDPage(org.apache.pdfbox.pdmodel.common.PDRectangle.A4)) }; d.save(f) }
            val s = DocSession.open(ctx, store, f)
            for (i in s.doc.layout.indices) { val ref = s.doc.layout[i]; s.doc.layout[i] = de.belm.pdfcanvas.PageRef(ref.id, -1, 0, 595.27563f, 841.8898f, paper) }
            s.doc.paper = paper
            s.edits++; s.saveNotes()
            // die eigene, gerade angelegte Datei: nicht erst fragen, ob das „Original“ überschrieben werden darf
            ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().putString("pcTarget_" + s.sha, f.path).commit(); s
        }
        r.onSuccess { s -> store.touchRecent(s.uri, f.name, s.sha); show(s, f, f.name)?.let { it.pdfDirty = true; it.savePdf() } }.onFailure { openFailed(it) }
    }

    /** Erst fragen, dann [run] mit der Seite, um die es ging – auch wenn der Abgleich inzwischen Seiten einfügt oder entfernt. */
    internal fun <T : Any> askPage(v: PageView, ask: (Int) -> T?, run: (Int, T) -> Unit) {
        val p = v.currentPage(); val id = v.pid(p); val a = ask(p) ?: return
        v.refs.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { run(it, a) }
    }

    /** Ränder in mm für die aktuelle Seite (oder alle). */
    internal fun marginsDialog(v: PageView) {
        val pg = v.doc.page(v.pid(v.currentPage()))
        val mm = de.belm.pdfcanvas.MM
        val f = listOf(pg.marginL, pg.marginT, pg.marginPt, pg.marginB).map { javax.swing.JSpinner(javax.swing.SpinnerNumberModel((it / mm).toDouble().let { d -> Math.round(d * 10) / 10.0 }, 0.0, 600.0, 5.0)) }
        val all = javax.swing.JCheckBox(L.t("Für alle Seiten"))
        val panel = JPanel(java.awt.GridLayout(0, 2, 6, 4)).apply {
            listOf("Links", "Oben", "Rechts", "Unten").forEachIndexed { i, n -> add(JLabel(L.t(n) + " (mm)")); add(f[i]) }
            add(all)
        }
        askPage(v, { Features.ask(this, panel, L.t("Ränder"), L.t("Übernehmen"), f[0]).takeIf { it } }) { p, _ ->
            val m = f.map { (it.value as Number).toFloat() * mm }
            say(PageOps.setMargins(v, if (all.isSelected) (0 until v.pageCount).toList() else listOf(p), m[0], m[1], m[2], m[3], null))
        }
    }

    /** Zur Bibliothek; die Dokumente bleiben als Tabs offen. */
    internal fun toLibrary() {
        if (cur == null) return
        docs.toList().forEach { it.park() }
        showStart()
    }

    /** Bibliothek wie in der App (Kacheln, Ordner, WebDAV); ohne Werkzeugleiste. */
    private fun showStart() {
        cur?.view?.leave(); cur = null; status.text = " "; status.toolTipText = null
        stage.panelOpen = false
        closeDialogs()
        // der Nachtmodus gilt nur im Dokument; Vorschaubilder dürfen jetzt wieder entstehen
        Ink2D.night = false
        Thumbs.paused = false
        library?.let { place = it.loc; contentPane.remove(it) }
        contentPane.remove(stage)
        stage.show(emptyList(), 0)   // sonst blieben geschlossene Dokumente im Speicher
        val lib = Library(ctx, store, Library.Actions(
            openRecent = ::openRecent, openFile = ::open, openCloud = ::openCloudPath, chooseFile = ::chooseAndOpen,
            newNotebook = ::newNotebook, pickCloud = ::openCloud, login = { CloudDialogs.login(this, ctx) },
            tools = { c -> javax.swing.JPopupMenu().apply { pdfTools.fill(this) }.under(c) },
            settings = { c -> designMenu().apply { addSeparator(); add(javax.swing.JMenuItem(L.t("Papierkorb …")).apply { addActionListener { trash() } }) }.under(c) }), place)
        library = lib
        docItems.forEach { it.isEnabled = false }
        contentPane.add(lib, BorderLayout.CENTER)
        title = "PDF Canvas"
        refreshTabs(); refreshBanner(); updates.check(::refreshBanner)
        revalidate(); repaint()
    }

    /** Zeile unter den Tabs: was die Bibliothek gerade wissen oder fragen will. */
    private fun refreshBanner() {
        banner.removeAll()
        if (library != null) (beside?.let { d -> Banner(L.t("Dokument wählen – es erscheint rechts neben „{0}“", d.name), L.t("Abbrechen"), { select(d) }) }
            ?: updates.banner(::refreshBanner))?.let(banner::add)
        banner.isVisible = banner.componentCount > 0
        banner.revalidate(); banner.repaint()
    }

    /** Farben nach dem Design – auch nach einem Wechsel zur Laufzeit (FlatLaf färbt nur seine eigenen Teile um). */
    internal fun restyle() {
        contentPane.background = Theme.DESK
        listOf(status, pageLabel, zoomLabel).forEach { it.foreground = Theme.TEXT2 }
        // auf der Startseite hängt die Dokument-Fläche nicht im Fenster: FlatLaf erreicht sie dann nicht selbst
        if (stage.parent == null) SwingUtilities.updateComponentTreeUI(stage)
        docs.forEach { SwingUtilities.updateComponentTreeUI(it.view) }   // Tabs im Hintergrund auch nicht
        if (library != null) showStart()
        if (view != null) showOptions()
        stage.repaint()
    }

    /** Design wie in der App: Hell, Dunkel oder wie Windows; gilt sofort. */
    private fun designMenu() = javax.swing.JPopupMenu().apply {
        val cur = design(ctx)
        val group = ButtonGroup()
        add(JLabel("  " + L.t("Design")).apply { foreground = Theme.MUTED; border = BorderFactory.createEmptyBorder(4, 6, 4, 6) })
        for ((k, t) in listOf("light" to "Hell", "dark" to "Dunkel", "system" to "Wie System")) add(javax.swing.JRadioButtonMenuItem(L.t(t), k == cur).apply {
            group.add(this); addActionListener { setDesign(k) }
        })
    }

    private fun trash() = TrashDialog.show(this, ctx, store) { library?.rebuild() }

    private fun setDesign(mode: String) {
        ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE).edit().putString("design", mode).apply()
        setupLook(Theme.wantsDark(mode))
        restyle()
    }

    internal fun openRecent(r: Store.Recent) = openPlace(r.uri, r)

    /** Die PDF von [d], wie ein anderes Programm sie umgebaut hat, als eigenes Dokument öffnen. [d] schreibt nicht mehr hinein; seine Notizen bleiben in der Bibliothek. */
    internal fun openTheirs(d: OpenDoc) {
        d.pdfDirty = false; if (!closeDoc(d)) return
        // sonst stünden in der Bibliothek zwei gleiche
        store.recent(d.session.sha)?.let { store.renameRecent(it.sha, L.t("{0} (meine Fassung)", it.name.removeSuffix(".pdf")) + ".pdf") }
        openPlace(d.session.uri, null, asIs = true)
    }

    private fun openPlace(uri: String, r: Store.Recent?, asIs: Boolean = false) {
        if (uri.startsWith("file:")) {
            open(File(uri.removePrefix("file:")), r, asIs); return
        }
        // nextcloud:<pfad> oder nextcloud:<konto>:<pfad>
        val rest = uri.removePrefix("nextcloud:")
        val (acc, path) = if (rest.startsWith("/")) "" to rest else rest.substringBefore(':') to rest.substringAfter(':')
        openCloudPath(acc, path, r, asIs)
    }

    /** Datei vom WebDAV-Server öffnen (meldet bei Bedarf erst an). [from]: über diesen Eintrag der Bibliothek. */
    private fun openCloudPath(acc: String, path: String, from: Store.Recent? = null, asIs: Boolean = false) {
        docs.firstOrNull { it.session.uri == Nextcloud.recentUri(acc, path) }?.let { select(it); it.shown(); tellReplaced(it, null, from); return }
        if (Nextcloud.config(ctx, acc) == null && CloudDialogs.login(this, ctx, acc) == null) { from?.let { rescue(it, L.t("WebDAV ist nicht angemeldet")) }; return }
        val s = load(L.t("Lade vom Server …"), from = from) { CloudSync.open(ctx, store, acc, path, asIs) } ?: return
        val own = store.recent(s.sha)?.takeIf { s.otherNotes != null }
        val before = replaced(s); val name = path.substringAfterLast('/')
        store.touchRecent(own?.uri ?: s.uri, own?.name ?: tileName(s.sha, name), s.sha)
        show(s, null, name)?.let { tellReplaced(it, before, from) }
    }

    /** Name der Kachel: der Dateiname – außer man hat sie in der Bibliothek umbenannt. */
    private fun tileName(sha: String, file: String) =
        store.recent(sha)?.takeIf { it.name.removeSuffix(".pdf") != it.uri.split('/', '\\').last().removeSuffix(".pdf") }?.name ?: file

    /** Erstmals geöffnet, aber unter derselben Adresse lag schon eine andere PDF mit Notizen (neue Fassung eines Skripts)? Dann deren Eintrag. */
    private fun replaced(s: DocSession) = if (store.recent(s.sha) != null) null else store.recents().firstOrNull { it.uri == s.uri && store.hasInk(it.sha) }

    private fun tellReplaced(d: OpenDoc, before: Store.Recent?, from: Store.Recent?) {
        if (from != null && from.sha != d.session.sha && store.hasInk(from.sha)) rescue(from, L.t("„{0}“ ist jetzt eine andere PDF als bisher.", d.name))
        else if (before != null) d.status = L.t("Andere PDF als bisher – die mit deinen Notizen liegt noch in der Bibliothek")
    }

    /**
     * Die Datei eines Eintrags ist weg, kaputt oder durch eine andere ersetzt ([why]). PDF und Notizen liegen noch in PDF Canvas: anbieten,
     * wieder eine Datei daraus zu machen – neben der jetzigen, ersetzt wird nichts.
     */
    private fun rescue(r: Store.Recent, why: String) {
        val opts = arrayOf(L.t("Kopie speichern …"), L.t("Abbrechen"))
        if (JOptionPane.showOptionDialog(this, why + "\n\n" + L.t("In PDF Canvas liegt noch eine Kopie mit deinen Notizen."), "PDF Canvas",
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, opts, opts[0]) != 0) return
        val dir = r.uri.takeIf { it.startsWith("file:") }?.let { File(it.removePrefix("file:")).parentFile }
        val there = CloudDialogs.busy(this, L.t("Öffne …")) { dir?.isDirectory == true }.getOrDefault(false)
        val out = Features.target(this, ctx, store, r.name.removeSuffix(".pdf"), "pdf", dir?.takeIf { there }) ?: return
        if (CloudDialogs.busy(this, L.t("Speichere …")) { Features.place(store.pdfFile(r.sha), out) }.onFailure { openFailed(it) }.isFailure) return
        ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().putString("pcTarget_" + r.sha, out.path).commit()
        open(out); docs.firstOrNull { it.session.sha == r.sha }?.savePdf()   // die Notizen gleich mit hinein
    }

    private fun gap(to: JPanel) = to.add(javax.swing.Box.createHorizontalStrut(12))

    private fun style(b: AbstractButton, tip: String?) {
        b.isFocusable = false
        b.toolTipText = tip
        b.putClientProperty("JButton.buttonType", "toolBarButton")
        val d = Dimension(44, 44)
        b.preferredSize = d; b.minimumSize = d; b.maximumSize = d
    }

    private fun button(to: JPanel, icon: javax.swing.Icon, keyStroke: String?, tip: String?, run: () -> Unit): JButton {
        val b = JButton(icon); style(b, tip)
        b.addActionListener { run() }
        to.add(b)
        keyStroke?.let { key(it, run) }
        return b
    }

    private fun zoom(f: Float) { view?.let { it.zoomAt(f, it.width / 2f, it.height / 2f) }; refreshState() }

    /** Rechts in der Leiste: blättern, Seite, Zoom. Klick auf die Seitenzahl springt zu einer Seite. */
    private fun buildNav() {
        fun small(icon: javax.swing.Icon, tip: String, run: () -> Unit) = nav.add(JButton(icon).apply {
            style(this, tip); val d = Dimension(32, 32); preferredSize = d; minimumSize = d; maximumSize = d; addActionListener { run(); refreshState() }
        })
        fun text(l: JLabel, tip: String, run: () -> Unit) = nav.add(l.apply {
            toolTipText = tip; cursor = java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR)
            addMouseListener(object : java.awt.event.MouseAdapter() { override fun mousePressed(e: java.awt.event.MouseEvent) { run(); refreshState() } })
        })
        pageLabel.horizontalAlignment = JLabel.CENTER
        small(LineIcon.prev(), L.t("Vorherige Seite")) { view?.let { it.turnPage(-1) } }
        text(pageLabel, L.t("Gehe zu Seite …") + "  (" + L.t("Strg") + "+J)") { view?.let { Features.goTo(this, it) } }
        small(LineIcon.next(), L.t("Nächste Seite")) { view?.let { it.turnPage(1) } }
        nav.add(javax.swing.Box.createHorizontalStrut(10))
        small(LineIcon.zoomOut(), L.t("Verkleinern") + "  (" + L.t("Strg") + "+−)") { zoom(1 / 1.25f) }
        zoomLabel.preferredSize = Dimension(46, 32)
        text(zoomLabel, L.t("An Breite anpassen") + "  (" + L.t("Strg") + "+0)") { view?.fitWidth() }
        small(LineIcon.zoomIn(), L.t("Vergrößern") + "  (" + L.t("Strg") + "++)") { zoom(1.25f) }
        small(LineIcon.fitW(), L.t("An Breite anpassen") + "  (" + L.t("Strg") + "+0)") { view?.fitWidth() }
        nav.add(twoBtn.apply { style(this, L.t("Zwei Seiten nebeneinander")); val d = Dimension(32, 32); preferredSize = d; minimumSize = d; maximumSize = d; addActionListener { view?.let(::toggleTwo) } })
    }

    /** Ein oder zwei Seiten nebeneinander; gilt für alle Dokumente im selben Format und bleibt gemerkt. */
    private fun toggleTwo(v: PageView) { v.toggleTwo(); tools.save(ctx); panes.forEach { it.view.resized() }; refreshState() }

    /** Seitenleiste auf oder zu (gemerkt); [contents] = mit Inhalt und Lesezeichen. */
    private fun toggleSide(contents: Boolean = false) {
        val open = !stage.side.isVisible || contents && !stage.side.showsContents
        if (contents) stage.side.showContents(true)
        stage.sideOpen = open; prefs.edit().putBoolean("side", open).apply()
        stage.validate(); refreshState()
    }

    /** Seitenzahl, Zoom, Rückgängig/Wiederholen (grau, wenn es nichts gibt). */
    internal fun refreshState() {
        refreshTabs()
        val v = view ?: return
        val p = "${v.currentPage() + 1} / ${v.pageCount}"
        // so breit wie die letzte Seitenzahl: beim Blättern verschiebt sich nichts
        if (pageLabel.text != p) { pageLabel.text = p; pageLabel.preferredSize = Dimension(maxOf(48, pageLabel.getFontMetrics(pageLabel.font).stringWidth("${v.pageCount} / ${v.pageCount}") + 12), 32) }
        "${v.zoomPercent} %".let { if (zoomLabel.text != it) zoomLabel.text = it }
        stage.side.tick(); sideBtn.isSelected = stage.side.isVisible; twoBtn.isSelected = v.cols == 2; twoBtn.isEnabled = v.canTwo
        undoBtn.isEnabled = v.history.canUndo || v.edit != null; redoBtn.isEnabled = v.history.canRedo
    }

    private fun toolButton(icon: javax.swing.Icon, tip: String, t: PcTool, keyStroke: String?) {
        val b = ToolButton(icon); style(b, tip); b.isSelected = t == curTool
        // das gewählte Werkzeug nochmal angeklickt: weglegen, zurück zur Maus
        b.addActionListener { pickTool(if (curTool == t) PcTool.MOUSE else t) }
        toolGroup.add(b); toolBox.add(b); toolButtons[t] = b
        keyStroke?.let { key(it) { pickTool(t) } }
    }

    /** Werkzeug aus der Leiste oder per Taste. Ist gerade Text gewählt, markiert „Text markieren“ ihn gleich. */
    private fun pickTool(t: PcTool) = setTool(if (t == PcTool.HILITE && view?.markText() == true) curTool else t)

    /** Werkzeug wählen: Knopf markieren, Einstellungen dazu zeigen. */
    internal fun setTool(t: PcTool) {
        toolButtons[t]?.isSelected = true
        if (t == PcTool.TAPE) toolGroup.clearSelection()
        curTool = t
        panes.forEach { it.view.tool = t }
        showOptions()
    }

    /** Wofür Farben und Einstellungen gerade gelten: das Werkzeug; mit der Maus das, was gewählt ist oder getippt wird (null = nichts). */
    private fun target(v: PageView): PcTool? = when (v.tool) {
        PcTool.MOUSE -> if (v.edit != null) PcTool.TEXT else if (v.marked != null) PcTool.HILITE else if (v.selection != null) PcTool.LASSO else null
        PcTool.HAND, PcTool.ERASER -> null
        else -> v.tool
    }

    /** Farbe des gewählten Werkzeugs lesen und setzen (Auswahl: umfärben; gewählter Text: markieren). */
    private fun currentColor(v: PageView) = when (target(v)) {
        PcTool.MARKER -> v.marker.color
        PcTool.HILITE -> if (v.hiliteKind == de.belm.pdfcanvas.Highlight.HL_MARK) v.hilite.color else v.underline.color
        PcTool.TEXT -> v.textColor; PcTool.SHAPE -> v.shape.color; PcTool.TAPE -> v.tape.color
        else -> v.pen.color
    }

    private fun setColor(v: PageView, c: Int) {
        val argb = c or 0xFF000000.toInt()
        when (target(v)) {
            PcTool.LASSO -> { if (v.selection != null) v.recolorSelection(argb); return }
            PcTool.MARKER -> v.marker.color = argb
            PcTool.HILITE -> { (if (v.hiliteKind == de.belm.pdfcanvas.Highlight.HL_MARK) v.hilite else v.underline).color = argb; v.markText() }
            PcTool.TEXT -> v.textColor = argb
            PcTool.SHAPE -> { v.shape.color = argb; if (v.shapeFill != 0) v.shapeFill = Tools.fillOf(argb) }
            PcTool.TAPE -> v.tape.color = argb
            else -> v.pen.color = argb
        }
        tools.save(ctx); showOptions(); toolBox.repaint()
    }

    private fun customColor(v: PageView) { JColorChooser.showDialog(this, L.t("Eigene Farbe"), Color(currentColor(v)))?.let { setColor(v, it.rgb) } }

    private fun palette(v: PageView) = when {
        target(v) == PcTool.MARKER || (target(v) == PcTool.HILITE && v.hiliteKind == de.belm.pdfcanvas.Highlight.HL_MARK) -> de.belm.pdfcanvas.ToolConfig.MARKER_COLORS
        target(v) == PcTool.TAPE -> de.belm.pdfcanvas.ToolConfig.TAPE_COLORS
        else -> de.belm.pdfcanvas.ToolConfig.PEN_COLORS
    }

    /** Die vier schnellen Farben in der Leiste; die gewählte ist immer dabei. */
    private fun quickColors(v: PageView): List<Int> {
        val q = if (palette(v) === de.belm.pdfcanvas.ToolConfig.PEN_COLORS) QUICK_PEN else palette(v).take(4)
        val cur = currentColor(v)
        return if (target(v) == PcTool.LASSO || q.any { it and 0xFFFFFF == cur and 0xFFFFFF }) q else q.dropLast(1) + cur
    }

    private fun mm(w: Float) = "%.2f mm".format(L.locale, w)
    private fun pt(s: Float) = (if (s % 1f == 0f) "%.0f pt" else "%.1f pt").format(L.locale, s)

    private fun summary(v: PageView): String? = when (target(v)) {
        PcTool.PEN -> mm(v.pen.widthMm); PcTool.MARKER -> mm(v.marker.widthMm); PcTool.TAPE -> mm(v.tape.widthMm)
        PcTool.HILITE -> L.t(MARKS.first { it.first == v.hiliteKind }.second)
        PcTool.SHAPE -> L.t(v.shapeKind.label)
        PcTool.TEXT -> L.t(KINDS.firstOrNull { it.first == v.textKind }?.second ?: "Text") + " · " + pt(v.textSize)
        else -> null
    }

    /** Rechter Teil der Leiste (schnelle Farben, Einstellung) und das Panel zum gewählten Werkzeug. */
    private fun showOptions() {
        options.removeAll(); panel.removeAll(); chip = null
        val v = view; val t = v?.let(::target)
        if (t == null || t == PcTool.LASSO) stage.panelOpen = false
        if (v != null && t != null) {
            options.add(Divider())
            val lasso = t == PcTool.LASSO; val any = !lasso || v.selection != null
            fun act(icon: javax.swing.Icon, tip: String, on: Boolean, run: () -> Unit) = options.add(JButton(icon).apply { style(this, tip); preferredSize = Dimension(38, 44); isEnabled = on; addActionListener { run() } })
            if (lasso || v.marked != null) act(LineIcon.copy(), L.t("Kopieren") + "  (" + L.t("Strg") + "+C)", any) { v.copySelection() }
            if (lasso) {
                act(LineIcon.cut(), L.t("Ausschneiden") + "  (" + L.t("Strg") + "+X)", any) { v.copySelection(cut = true) }
                act(LineIcon.paste(), L.t("Einfügen") + "  (" + L.t("Strg") + "+V)", true) { paste() }
                act(LineIcon.trash(), L.t("Löschen") + "  (" + L.t("Entf") + ")", any) { v.deleteSelection() }
            }
            val cur = currentColor(v)
            quickColors(v).forEach { c -> options.add(Swatch(c, !lasso && c and 0xFFFFFF == cur and 0xFFFFFF, 20) { setColor(v, c) }.apply { isEnabled = any }) }
            if (lasso) options.add(Swatch(null, false, 20, spectrum = true) { customColor(v) }.apply { isEnabled = any })
            summary(v)?.let { s -> options.add(javax.swing.Box.createHorizontalStrut(6)); options.add(Chip(s) { stage.panelOpen = !stage.panelOpen }.also { chip = it }) }
            if (!lasso) buildPanel(v)
        }
        panel.revalidate(); options.revalidate(); stage.repaint()
    }

    /** Wert geändert, Aufbau gleich: nur Text und Vorschau auffrischen (das Panel bleibt stehen, während man zieht). */
    private fun tuned() { toolTimer.restart(); view?.let { v -> summary(v)?.let { chip?.text = it } }; options.revalidate(); panel.repaint() }

    /** Einstellungen wie die Werkzeug-Panels der App. */
    private fun buildPanel(v: PageView) {
        val pen = de.belm.pdfcanvas.Tool.PEN; val mk = de.belm.pdfcanvas.Tool.MARKER
        fun column(t: String, build: PanelColumn.() -> Unit) { if (panel.componentCount > 0) panel.add(Divider(110)); panel.add(PanelColumn(L.t(t)).apply(build)) }
        fun PanelColumn.palette() = colors(this@MainWindow.palette(v), currentColor(v), custom = { customColor(v) }) { setColor(v, it) }
        fun <T> PanelColumn.pick(items: List<Pair<T, String>>, cur: T, set: (T) -> Unit) {
            put(Segmented(items.map { L.t(it.second) }, items.indexOfFirst { it.first == cur }) { i -> set(items[i].first); tools.save(ctx); showOptions() }.apply { isFocusable = false })
            add(javax.swing.Box.createVerticalStrut(8))
        }
        fun preview(make: () -> de.belm.pdfcanvas.Stroke) = column("Vorschau") { put(StrokePreview(make)) }
        when (target(v)) {
            PcTool.PEN -> {
                column("Aussehen") {
                    palette()
                    slider("Breite", v.pen.widthMm, 0.1f, 5f, 0.05f, ::mm) { v.pen.widthMm = it; tuned() }
                    slider("Deckkraft", v.pen.opacity, 0.1f, 1f, 0.05f, { "${Math.round(it * 100)} %" }) { v.pen.opacity = it; tuned() }
                }
                preview { StrokePreview.wave(pen, v.pen.inkColor, v.pen.widthPt) }
            }
            PcTool.MARKER -> {
                column("Aussehen") { palette(); slider("Breite", v.marker.widthMm, 1f, 20f, 0.5f, ::mm) { v.marker.widthMm = it; tuned() } }
                preview { StrokePreview.wave(mk, v.marker.color, v.marker.widthPt) }
            }
            PcTool.TAPE -> column("Abdeckband") { palette(); slider("Höhe", v.tape.widthMm, 2f, 20f, 0.5f, ::mm) { v.tape.widthMm = it; tuned() } }
            PcTool.HILITE -> column("Text markieren") { pick(MARKS, v.hiliteKind) { v.hiliteKind = it; v.markText() }; palette() }
            PcTool.SHAPE -> {
                val (circuit, plain) = de.belm.pdfcanvas.Shape.entries.partition { it.circuit }
                fun set(k: de.belm.pdfcanvas.Shape) { v.shapeKind = k; tools.save(ctx); showOptions() }
                column("Formen") { shapes(plain, v.shapeKind, 3, { v.shape.color }, ::set) }
                column("Schaltzeichen") { shapes(circuit, v.shapeKind, 3, { v.shape.color }, ::set) }
                column("Aussehen") {
                    palette()
                    slider("Breite", v.shape.widthMm, 0.1f, 5f, 0.05f, ::mm) { v.shape.widthMm = it; tuned() }
                    put(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
                        isOpaque = false
                        fun sw(t: String, on: Boolean, set: (Boolean) -> Unit) { add(JLabel(L.t(t))); add(javax.swing.Box.createHorizontalStrut(8)); add(Switch(on, L.t(t), set)); add(javax.swing.Box.createHorizontalStrut(24)) }
                        sw("Gestrichelt", v.shapeDash) { v.shapeDash = it; tools.save(ctx) }
                        // Füllung gibt es nur bei Rechteck und Ellipse
                        if (v.shapeKind.closed) sw("Gefüllt", v.shapeFill != 0) { v.shapeFill = if (it) Tools.fillOf(v.shape.color) else 0; tools.save(ctx) }
                    })
                }
            }
            PcTool.TEXT -> column("Text") {
                pick(KINDS, v.textKind) { v.textKind = it }
                palette()
                slider("Größe", v.textSize, 4f, 96f, 1f, ::pt) { v.textSize = it; tuned() }
                add(javax.swing.Box.createVerticalStrut(6))
                put(JButton(L.t("Tabelle …")).apply { isFocusable = false; addActionListener { stage.panelOpen = false; Features.table(this@MainWindow, v) } })
            }
            else -> {}
        }
    }

    private fun key(stroke: String, run: () -> Unit) {
        val root = rootPane
        root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(stroke), stroke)
        val plain = KeyStroke.getKeyStroke(stroke).modifiers and (java.awt.event.InputEvent.CTRL_DOWN_MASK or java.awt.event.InputEvent.ALT_DOWN_MASK or java.awt.event.InputEvent.META_DOWN_MASK) == 0
        root.actionMap.put(stroke, object : javax.swing.AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) = run()
            // einfache Tasten (P, M, Leertaste, Entf …) gehören beim Tippen in ein Feld dem Feld
            override fun isEnabled() = !(plain && java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner is javax.swing.text.JTextComponent)
        })
    }

    companion object {
        /** Startgröße: 1200 × 900, auf kleineren Bildschirmen so groß wie der Platz neben der Taskleiste. */
        internal fun startSize(room: java.awt.Rectangle) = Dimension(minOf(1200, room.width), minOf(900, room.height))
        /** Gemerkte Lage „x y Breite Höhe füllt“; null = der ganze Bildschirm: beim ersten Start, oder wenn sie auf keinen Bildschirm mehr passt. */
        internal fun placeOf(saved: String?, screens: List<java.awt.Rectangle>): Pair<java.awt.Rectangle?, Boolean> {
            val s = saved?.split(' ').orEmpty(); val n = s.take(4).mapNotNull { it.toIntOrNull() }
            if (s.size != 5 || n.size != 4) return null to true
            val r = java.awt.Rectangle(n[0], n[1], n[2], n[3])
            // die Titelleiste muss zu fassen sein
            val seen = screens.any { b -> r.width <= b.width + 40 && r.height <= b.height + 40 && b.intersection(java.awt.Rectangle(r.x, r.y, r.width, 30)).let { it.width >= 100 && it.height >= 15 } }
            return if (seen) r to s[4].toBoolean() else null to true
        }
        private const val JUMPED = "Alt+← geht zurück"
        private const val NEED_DOC = "Für ein Bild zuerst ein Dokument öffnen, dann hineinziehen"
        /** Arten von Textfeldern, die man am PC tippen kann (Formel: an LaTeX angelehnt wie in der App, z. B. \frac{U}{R}). */
        val KINDS = listOf(de.belm.pdfcanvas.TextKind.TEXT to "Text", de.belm.pdfcanvas.TextKind.FORMULA to "Formel", de.belm.pdfcanvas.TextKind.CODE to "Code",
            de.belm.pdfcanvas.TextKind.NOTE to "Notiz")
        val MARKS = listOf(de.belm.pdfcanvas.Highlight.HL_MARK to "Markieren", de.belm.pdfcanvas.Highlight.HL_UNDER to "Unterstreichen",
            de.belm.pdfcanvas.Highlight.HL_STRIKE to "Durchstreichen", de.belm.pdfcanvas.Highlight.HL_WAVY to "Wellenlinie")
        /** Schwarz, Blau, Rot, Grün: die Stiftfarben, die man ständig braucht (alle aus PEN_COLORS). */
        val QUICK_PEN = listOf(0xFF1A1A1A.toInt(), 0xFF0D33BF.toInt(), 0xFFD32F2F.toInt(), 0xFF2E7D32.toInt())
    }

    // ---------------------------------------------------------------- Öffnen

    private fun chooseAndOpen() {
        val fc = Features.chooser(ctx).apply { cur?.file?.parentFile?.let { currentDirectory = it }; fileFilter = FileNameExtensionFilter("PDF", "pdf"); isMultiSelectionEnabled = true }
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) { Features.remember(ctx, fc.selectedFile); fc.selectedFiles.forEach(::open) }
    }

    /** Datei als Tab öffnen; ist sie schon offen, den Tab zeigen. */
    fun open(f: File, from: Store.Recent? = null, asIs: Boolean = false) {
        val uri = "file:" + f.absolutePath
        // auf der Platte unverändert (oder gerade nicht da): nichts neu einlesen
        docs.firstOrNull { it.session.holds(f) || (it.session.uri == uri && !f.exists()) }?.let { select(it); tellReplaced(it, null, from); return }
        // inzwischen woanders geändert: sichern, schließen, neu einlesen – dabei werden die Notizen zusammengeführt
        docs.firstOrNull { it.session.uri == uri }?.let { if (!closeDoc(it)) return }
        // ob es die Datei noch gibt, fragt erst der Hintergrund: ein abgeschaltetes Netzlaufwerk antwortet viele Sekunden nicht
        var g = f
        val s = load(L.t("Öffne …"), f, from) {
            // das Original ist weg, die Datei mit den Notizen („… annotiert.pdf“) ist da: dann die
            if (!f.exists()) g = from?.let { ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).getString("pcTarget_" + it.sha, null) }?.let { File(it) }?.takeIf { it.exists() }
                ?: throw java.nio.file.NoSuchFileException(f.path)
            DocSession.open(ctx, store, g, asIs = asIs)
        } ?: return
        // Kopie mit fremden Notizen: der Eintrag der Bibliothek zeigt weiter auf die eigene Datei
        val own = store.recent(s.sha)?.takeIf { s.otherNotes != null }
        val before = replaced(s)
        store.touchRecent(own?.uri ?: s.uri, own?.name ?: tileName(s.sha, g.name), s.sha)
        show(s, g, g.name)?.let { d -> tellReplaced(d, before, from); if (g != f) d.status = L.t("{0} ist nicht mehr da – geöffnet ist {1}", f.name, g.name) }
    }

    /** Dokument laden. Liegt es unter anderem Namen schon in einem Tab (Original und annotierte Kopie), wird der erst gesichert und geschlossen. */
    private fun load(text: String, f: File? = null, from: Store.Recent? = null, job: () -> DocSession): DocSession? {
        val r = CloudDialogs.busy(this, text, job)
        val e = r.exceptionOrNull() ?: return r.getOrThrow()
        if (e is InkUnreadable && Features.repair(this, store, e)) return load(text, f, from, job)
        val tab = (e as? AlreadyOpenPc)?.let { a -> docs.firstOrNull { it.session.sha == a.sha } }
        if (tab == null) { if (f != null && e is org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException) pdfTools.unlock(f) else openFailed(e, from); return null }
        return if (closeDoc(tab)) load(text, f, from, job) else null
    }

    private fun openCloud() {
        val acc = Nextcloud.accounts(ctx).firstOrNull { Nextcloud.config(ctx, it.id) != null }?.id ?: CloudDialogs.login(this, ctx) ?: return
        val (a, path) = CloudDialogs.pick(this, ctx, acc) ?: return
        openCloudPath(a, path)
    }

    /** [from]: der Eintrag der Bibliothek, der sich nicht öffnen ließ. */
    private fun openFailed(e: Throwable, from: Store.Recent? = null) {
        val msg = if (e is InkUnreadable || e is AlreadyOpenPc) e.message
            else if (e is java.nio.file.NoSuchFileException) L.t("Datei nicht gefunden") + ":\n" + e.file
            else if (e is org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException) L.t("Die PDF ist mit einem Passwort geschützt. Lade sie auf den PC und öffne sie dort: PDF Canvas legt dann eine Kopie ohne Passwort an.")
            else L.t("Datei nicht lesbar") + ": " + e.deutsch()
        if (from != null && e !is InkUnreadable && e !is AlreadyOpenPc && store.pdfFile(from.sha).exists()) rescue(from, msg!!)
        else JOptionPane.showMessageDialog(this, msg, "PDF Canvas", JOptionPane.ERROR_MESSAGE)
    }

    /** Offenes Dokument, zu dem [f] gehört (geöffnete Datei oder die, in die es gespeichert wird). */
    internal fun docOf(f: File) = docs.firstOrNull { d -> d.file?.absoluteFile == f.absoluteFile || !d.session.cloud && DocSession.samePath(d.session.target, f) }

    /** Geladenes Dokument als neuen Tab zeigen. */
    internal fun show(sess: DocSession, f: File?, name: String): OpenDoc? {
        var p: PdfPages? = null
        val d = try { p = PdfPages(sess.shownPdf); OpenDoc(this, ctx, store, sess, p, f, name, tools) }
            catch (e: Exception) { p?.close(); sess.close(); openFailed(e); return null }
        val v = d.view
        // auf der Seite weiterarbeiten schließt die Einstellungen (wie in der App); im Splitscreen wird sie die bediente
        v.onPress = { stage.panelOpen = false; select(d) }
        v.onSelectionChanged = { sel -> if (cur === d) {
            // Einfügen, Alles auswählen, Rechtsklick: die Seite hat selbst zur Maus gewechselt
            if (curTool != v.tool) setTool(v.tool) else showOptions()
            val hint = L.t("Ausgewählt – ziehen verschiebt, Ecke skaliert, Entf löscht")
            if (sel != null) d.status = hint else if (d.status == hint) d.status = d.stateText()
        } }
        v.onGraph = { k, t -> Features.graph(this, v, k to t) }
        v.onHint = { d.status = it }
        v.onLink = { follow(d, it) }; v.linkTitle = { linkTitle(d, it) }
        v.onMenu = { x, y -> pageMenu(d, java.awt.Point(x, y)).show(v, x, y) }
        // getipptes Feld gewählt: Leiste zeigt seine Art und Größe
        v.onEditChanged = { e -> if (cur === d) {
            if (e != null) {
                if (curTool != PcTool.TEXT && curTool != PcTool.MOUSE) setTool(PcTool.TEXT)   // z. B. Tabelle aus dem Menü
                if (KINDS.any { it.first == e.kind }) v.textKind = e.kind
                v.textSize = e.size
            }
            if (e != null || curTool == PcTool.MOUSE) showOptions()
        } }
        docs += d
        select(d)
        if (sess.otherNotes != null && !sess.otherTaken) SwingUtilities.invokeLater { d.askOther() }
        else if (sess.rebuilt != null) SwingUtilities.invokeLater { d.askRebuilt() }
        return d
    }

    // ---------------------------------------------------------------- Links

    internal var openWeb: (String) -> Unit = { browse(this, it) }

    /** Seite, auf die ein Link in diesem Dokument führt; -1 = gibt es nicht mehr. */
    private fun linkPage(d: OpenDoc, l: PageLink) = l.target.substringAfter(':').substringBefore('#').toIntOrNull()
        ?.let { if (l.kind == "src") d.session.doc.displayOfSrc(it) else d.session.doc.indexOf(it) } ?: -1

    /** Wohin ein Link führt (Kurzinfo unter der Maus). */
    internal fun linkTitle(d: OpenDoc, l: PageLink): String = when (l.kind) {
        "url" -> l.href.orEmpty()
        "pdf" -> (store.recent(l.pdfSha.orEmpty())?.name?.removeSuffix(".pdf") ?: L.t("PDF (nicht mehr in der Bibliothek)")) + L.t(" · S. {0}", l.pdfPage + 1)
        else -> linkPage(d, l).let { if (it < 0) L.t("Seite (gelöscht)") else L.t("Seite {0}", it + 1) }
    }

    /** Link angeklickt: Seite, andere PDF der Bibliothek oder Webseite. */
    internal fun follow(d: OpenDoc, l: PageLink) {
        fun jump(p: Int, y: Float? = null) {
            if (p < 0) { d.status = L.t("Die verlinkte Seite gibt es nicht mehr"); return }
            d.view.jump(p, y); d.status = L.t(JUMPED)
        }
        when (l.kind) {
            "url" -> l.href.orEmpty().let { u ->
                // eine PDF kann auch auf Programme und Dateien zeigen: nur Webseiten und Mail
                if (!Regex("(https?://|mailto:).+", RegexOption.IGNORE_CASE).matches(u)) d.status = L.t("Nicht geöffnet: {0}", u)
                else openWeb(u.replace(Regex("[ \"<>{}|\\\\^`]")) { "%%%02X".format(it.value[0].code) })
            }
            "pdf" -> {
                val r = store.recent(l.pdfSha.orEmpty())
                if (l.pdfSha == d.session.sha) jump(l.pdfPage)
                else if (r == null) d.status = L.t("Diese PDF ist nicht mehr in der Bibliothek")
                else { openRecent(r); cur?.takeIf { it.session.sha == r.sha }?.view?.startAt(l.pdfPage) }
            }
            else -> jump(linkPage(d, l), l.target.substringAfter('#', "").toFloatOrNull())
        }
    }
    private fun jumpBack(v: PageView) {
        if (!v.jumpBack()) say(L.t("Keine vorige Stelle")) else cur?.let { if (it.status == L.t(JUMPED)) it.status = it.stateText() }
    }

    // ---------------------------------------------------------------- Einfügen und Hineinziehen

    /** Rechtsklick auf die Seite: was mit dem Gewählten geht, auf leerer Fläche Einfügen genau hier ([at]). */
    internal fun pageMenu(d: OpenDoc, at: java.awt.Point) = javax.swing.JPopupMenu().apply {
        val v = d.view; val s = v.selection
        fun item(t: String, run: () -> Unit) = add(javax.swing.JMenuItem(L.t(t)).apply { addActionListener { run() } })
        when {
            v.edit != null -> item("Einfügen") { paste() }
            v.marked != null -> { item("Kopieren") { v.copySelection() }; addSeparator(); MARKS.forEach { (k, t) -> item(t) { v.markText(k) } } }
            s != null -> {
                if (s.texts.size == 1 && s.strokes.isEmpty() && s.images.isEmpty()) item("Bearbeiten") { v.editSelected() }
                item("Kopieren") { v.copySelection() }; item("Ausschneiden") { v.copySelection(cut = true) }
                addSeparator()
                item("Löschen") { v.deleteSelection() }.foreground = Theme.DANGER
            }
            else -> { item("Einfügen") { paste(at) }; item("Alles auf der Seite auswählen") { v.selectAll() } }
        }
    }

    /** Strg+V: das zuletzt Kopierte – eigene Notizen, sonst Dateien, Text oder Bild aus anderen Programmen; [at] = Stelle auf der Seite. */
    internal fun paste(at: java.awt.Point? = null) {
        val d = cur ?: return; val v = d.view
        val t = Clip.get()
        val text = t?.let(Clip::text)
        if (v.edit != null && text != null) { v.typeText(text); return }
        if (Clip.isNotes(t)) { v.paste(at); return }
        val files = Clip.files(t ?: return)
        when {
            files.isNotEmpty() -> insertFiles(files, d, at)
            text != null -> if (text.length > 20_000) say(L.t("Der Text ist zu lang für eine Seite")) else v.pasteText(text, at)
            else -> Clip.image(t)?.let { v.insertImage(it, at) } ?: say(L.t("Nichts zum Einfügen in der Zwischenablage"))
        }
    }

    /** Bilder auf die Seite von [d] ([at] = Stelle darin), PDFs als Tabs. */
    internal fun insertFiles(files: List<File>, d: OpenDoc?, at: java.awt.Point?) {
        val (pdfs, rest) = files.partition { it.extension.equals("pdf", true) }
        val (pics, other) = rest.partition { it.extension.lowercase() in Pics.EXT }
        // mehrere Bilder nicht genau übereinander
        val bad = other + if (d == null) emptyList() else pics.filterIndexed { i, f ->
            !d.view.insertImage(f, at, 24 * i) }
        val msg = if (bad.isNotEmpty()) L.t("Nur PDFs und Bilder (PNG, JPG, GIF, BMP, TIFF) lassen sich öffnen: {0}", bad.joinToString { it.name })
            else if (d == null && pics.isNotEmpty()) L.t(NEED_DOC) else null
        // Fragen und Warte-Fenster erst danach: sie hielten sonst das Programm auf, aus dem gerade gezogen wird
        SwingUtilities.invokeLater {
            pdfs.forEach(::open)
            if (msg != null) tell(msg)
        }
    }

    /** Meldung: im Dokument oben rechts neben den Tabs, in der Bibliothek (dort steht kein Status) oder mit [box] als Fenster. */
    internal fun tell(msg: String, box: Boolean = false) { if (cur != null && !box) say(msg) else JOptionPane.showMessageDialog(this, msg, "PDF Canvas", JOptionPane.INFORMATION_MESSAGE) }

    private inner class Drop : javax.swing.TransferHandler() {
        override fun canImport(s: TransferSupport): Boolean {
            // nur kopieren: nähme man „Verschieben“ an, löschte der Explorer danach das Original
            if (!s.isDrop || s.sourceDropActions and COPY == 0) return false
            s.dropAction = COPY
            return s.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.javaFileListFlavor) || s.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.imageFlavor)
        }
        override fun importData(s: TransferSupport): Boolean {
            if (!canImport(s)) return false
            val files = Clip.files(s.transferable); val image = if (files.isEmpty()) Clip.image(s.transferable) else null
            dropAt(files, image, SwingUtilities.convertPoint(s.component, s.dropLocation.dropPoint, stage))
            toFront()
            return files.isNotEmpty() || image != null
        }
    }

    /** An der Stelle [p] der Dokument-Fläche losgelassen: im Splitscreen gilt die Seite darunter. */
    internal fun dropAt(files: List<File>, image: java.awt.image.BufferedImage?, p: java.awt.Point) {
        val d = if (cur == null) null else panes.firstOrNull { it.view.bounds.contains(p) } ?: cur
        d?.let(::select)
        val at = d?.let { SwingUtilities.convertPoint(stage, p, it.view) }
        if (image == null) insertFiles(files, d, at) else if (d != null) d.view.insertImage(image, at) else SwingUtilities.invokeLater { tell(L.t(NEED_DOC)) }
    }

    // ---------------------------------------------------------------- Tabs und Splitscreen

    private fun buildTabs() {
        fun btn(b: AbstractButton, tip: String, run: () -> Unit) = b.apply { style(this, tip); val s = Dimension(34, 30); preferredSize = s; minimumSize = s; maximumSize = s; addActionListener { run() } }
        val end = JPanel(BorderLayout()).apply {
            isOpaque = false; border = BorderFactory.createEmptyBorder(2, 4, 2, 6)
            add(btn(JButton(LineIcon.add(18)), L.t("Weiteres Dokument öffnen") + "  (" + L.t("Strg") + "+T)") { toLibrary() }, BorderLayout.WEST)
            add(status, BorderLayout.CENTER)
            add(btn(splitBtn, L.t("Splitscreen: zwei Dokumente nebeneinander")) { split() }, BorderLayout.EAST)
        }
        tabs.apply {
            isFocusable = false
            putClientProperty("JTabbedPane.tabClosable", true)
            putClientProperty("JTabbedPane.tabCloseToolTipText", L.t("Schließen") + "  (" + L.t("Strg") + "+W)")
            putClientProperty("JTabbedPane.tabCloseCallback", java.util.function.BiConsumer<javax.swing.JTabbedPane, Int> { _, i -> docs.getOrNull(i)?.let(::closeDoc) })
            putClientProperty("JTabbedPane.maximumTabWidth", 260)
            putClientProperty("JTabbedPane.showContentSeparator", false)
            putClientProperty("JTabbedPane.leadingComponent", JPanel(BorderLayout()).apply {
                isOpaque = false; border = BorderFactory.createEmptyBorder(2, 6, 2, 4)
                add(btn(homeBtn, L.t("Bibliothek") + "  (" + L.t("Strg") + "+T)") { toLibrary(); refreshTabs() })
            })
            putClientProperty("JTabbedPane.trailingComponent", end)
            addChangeListener { if (!tabSync) docs.getOrNull(selectedIndex)?.let(::select) }
        }
        contentPane.add(JPanel(BorderLayout()).apply { add(tabs, BorderLayout.NORTH); add(banner, BorderLayout.CENTER) }, BorderLayout.NORTH)
    }

    private fun tabMenu(d: OpenDoc) = javax.swing.JPopupMenu().apply {
        fun item(t: String, on: Boolean, run: () -> Unit) = add(javax.swing.JMenuItem(L.t(t)).apply { isEnabled = on; addActionListener { run() } })
        item("Rechts daneben zeigen", docs.size > 1) { other(d)?.let { panes = listOf(it, d); arrange(d) } }
        addSeparator()
        item("Schließen", true) { closeDoc(d) }
        item("Andere schließen", docs.size > 1) { docs.filter { it !== d }.all { closeDoc(it) } }
    }

    /** Tab-Leiste an [docs] und [cur] angleichen. */
    private fun refreshTabs() {
        tabSync = true
        while (tabs.tabCount > docs.size) tabs.removeTabAt(tabs.tabCount - 1)
        while (tabs.tabCount < docs.size) tabs.addTab("", JPanel(null))
        docs.forEachIndexed { i, d ->
            // gleich heißende Dateien (Blatt1.pdf in zwei Fächern): Ordner dazu
            val t = plain(d.name.removeSuffix(".pdf") + if (docs.count { it.name == d.name } > 1) " – " + d.folder.substringAfterLast('/').substringAfterLast('\\') else "")
            if (tabs.getTitleAt(i) != t) tabs.setTitleAt(i, t)
            val tip = plain(d.name + "\n" + d.folder + if (d.unsaved) "\n" + L.t("PDF noch nicht gespeichert (Strg+S)") else "")
            if (tabs.getToolTipTextAt(i) != tip) tabs.setToolTipTextAt(i, tip)
            // im Splitscreen sind zwei zu sehen: beide kräftig, der Rest blass
            tabs.setForegroundAt(i, if (isShown(d)) Theme.TEXT else null)
            if ((tabs.getIconAt(i) != null) != d.unsaved) tabs.setIconAt(i, if (d.unsaved) LineIcon.dot().apply { fg = { Theme.TEXT2 } } else null)
        }
        docs.indexOf(cur).let { if (tabs.selectedIndex != it) tabs.selectedIndex = it }
        tabs.isVisible = docs.isNotEmpty()
        splitBtn.isEnabled = cur != null; splitBtn.isSelected = cur != null && panes.size > 1; homeBtn.isSelected = cur == null
        tabSync = false
    }

    /** Dokument zeigen und bedienen: ist es im Bild, wird nur seine Seite die aktive, sonst kommt es an die Stelle des zuletzt bedienten. */
    internal fun select(d: OpenDoc) {
        val left = beside?.takeIf { it !== d }; beside = null
        if (cur === d) return
        if (d !in panes) panes = if (left != null) listOf(left, d) else if (panes.size < 2) listOf(d)
            else panes.maxBy { it.used }.let { last -> panes.map { if (it === last) d else it } }
        arrange(d)
    }

    /** [panes] ins Fenster bringen; bedient wird [d]. */
    private fun arrange(d: OpenDoc) {
        if (cur !== d) cur?.view?.leave()
        cur = d; d.used = ++uses
        library?.let { place = it.loc; contentPane.remove(it); library = null; contentPane.add(stage, BorderLayout.CENTER); refreshBanner() }
        // keine Vorschaubilder neben dem offenen Dokument (Rechenzeit)
        Thumbs.paused = true
        panes.forEach { it.view.night = night; it.view.resized() }
        stage.show(panes.map { it.view }, panes.indexOf(d))
        PdfPages.visible = panes.size
        docs.forEach { if (it !in panes) it.view.trim() }
        closeDialogs()
        setTool(curTool); refreshState(); showStatus(d)
        docItems.forEach { it.isEnabled = true }
        title = d.name + (if (d.session.cloud) " (WebDAV)" else "") + " – PDF Canvas"
        revalidate(); repaint()
        d.view.requestFocusInWindow()
        d.shown()
    }

    internal fun isShown(d: OpenDoc) = cur != null && d in panes

    /** Das zuletzt benutzte Dokument außer [d]. */
    private fun other(d: OpenDoc) = docs.filter { it !== d }.maxByOrNull { it.used }

    /** Splitscreen an: das zuletzt benutzte andere Dokument kommt rechts daneben (gibt es keins, erst eins wählen). Aus: das bediente bleibt. */
    internal fun split() {
        val d = cur ?: return
        if (panes.size > 1) { panes = listOf(d); arrange(d); return }
        val o = other(d)
        if (o != null) { panes = listOf(d, o); arrange(d) } else { toLibrary(); beside = d; refreshBanner() }
    }

    private fun step(by: Int) { if (docs.isNotEmpty()) select(docs[Math.floorMod((if (cur == null && by < 0) 0 else docs.indexOf(cur)) + by, docs.size)]) }

    /** Suche, Inhalt … gehören zu einem Dokument: ist es nicht mehr im Bild, gehen sie zu (der Rechner bleibt). */
    private fun closeDialogs() = ownedWindows.filterIsInstance<javax.swing.JDialog>()
        .filter { w -> w.rootPane.getClientProperty(PageView::class.java)?.let { v -> cur == null || panes.none { it.view === v } } == true }.forEach { it.dispose() }

    /** Über andere Fenster heben (Doppelklick auf eine PDF): Windows lässt ein Programm im Hintergrund sonst nicht von selbst nach vorn. */
    private fun toTop() {
        extendedState = extendedState and ICONIFIED.inv()
        isAlwaysOnTop = true; toFront(); isAlwaysOnTop = false
    }

    // ---------------------------------------------------------------- Schließen

    /** Dokument sichern und schließen; danach kommt das zuletzt benutzte, sonst die Bibliothek. false = offen geblieben. */
    internal fun closeDoc(d: OpenDoc? = cur): Boolean {
        if (d == null) return true
        if (!d.mayClose()) return false
        val shown = cur != null; val wasCur = cur === d
        if (wasCur) cur = null
        drop(d)
        val next = if (wasCur) panes.firstOrNull() ?: docs.maxByOrNull { it.used } else cur
        if (shown && next != null) { if (panes.isEmpty()) panes = listOf(next); arrange(next) } else showStart()
        return true
    }

    /** Alles sichern und schließen. Erst alle fragen, dann schließen: nach einem „Nein“ ist noch alles offen. */
    internal fun closeAll(): Boolean {
        if (!docs.toList().all { it.mayClose() }) return false
        cur = null
        docs.toList().forEach(::drop)
        showStart()
        return true
    }

    private fun drop(d: OpenDoc) {
        docs -= d; panes = panes - d
        if (beside === d) beside = null
        d.close()
        if (toolTimer.isRunning) { toolTimer.stop(); tools.save(ctx) }
    }

    private fun quit() {
        if (!closeAll()) return
        prefs.edit().putString("window", "${normal.x} ${normal.y} ${normal.width} ${normal.height} ${extendedState and MAXIMIZED_BOTH == MAXIMIZED_BOTH}").commit()
        dispose(); System.exit(0)
    }

    /** Fenster wie beim letzten Mal, beim ersten Start über den ganzen Bildschirm. */
    internal fun restorePlace() {
        val (r, full) = placeOf(prefs.getString("window", null), java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration.bounds })
        r?.let { bounds = it; normal = it }
        if (full) extendedState = MAXIMIZED_BOTH
    }
}
