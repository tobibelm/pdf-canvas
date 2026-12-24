package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.FormatExport
import de.belm.pdfcanvas.GraphFn
import de.belm.pdfcanvas.GraphSpec
import de.belm.pdfcanvas.Highlight
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.PageInk
import de.belm.pdfcanvas.Paper
import de.belm.pdfcanvas.Pattern
import de.belm.pdfcanvas.PdfExporter
import de.belm.pdfcanvas.SearchText
import de.belm.pdfcanvas.TextBox
import de.belm.pdfcanvas.TextKind
import de.belm.pdfcanvas.deutsch
import de.belm.pdfcanvas.markRects
import de.belm.pdfcanvas.searchFold
import de.belm.pdfcanvas.textOf
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.printing.PDFPrintable
import org.apache.pdfbox.printing.Scaling
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.GridLayout
import java.awt.print.Book
import java.awt.print.PageFormat
import java.awt.print.PrinterJob
import java.io.File
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JDialog
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JTextField
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities
import javax.swing.SwingWorker
import javax.swing.filechooser.FileNameExtensionFilter

/** Dialoge und Aktionen der Menüs (Suche, Inhaltsverzeichnis, Graph, Tabelle, Export, Drucken, Lernen, Fassungen). */
object Features {

    // ---------------------------------------------------------------- Navigation

    /** Fenster, das neben dem Dokument offen bleibt: höchstens eins je Art. */
    private fun single(parent: Component, title: String, mod: java.awt.Dialog.ModalityType, v: PageView): JDialog {
        val w = parent as? java.awt.Window ?: SwingUtilities.getWindowAncestor(parent)
        w?.ownedWindows?.filterIsInstance<JDialog>()?.filter { it.title == title }?.forEach { it.dispose() }
        return JDialog(w, title, mod).apply { rootPane.putClientProperty(PageView::class.java, v); escCloses(this) }
    }

    /** Esc schließt das Fenster [d] (wie bei jeder Nachfrage). */
    fun escCloses(d: JDialog, close: () -> Unit = d::dispose) = d.rootPane.registerKeyboardAction({ close() }, javax.swing.KeyStroke.getKeyStroke("ESCAPE"), javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW)

    /** [change] bei jeder Änderung der Seitenfolge (verschoben, eingefügt, gedreht …), solange [d] offen ist: seine Seitenzahlen stimmten sonst nicht mehr. */
    private fun whilePages(d: JDialog, v: PageView, change: () -> Unit) {
        val l = java.beans.PropertyChangeListener { change() }
        v.addPropertyChangeListener("pages", l)
        d.addWindowListener(object : java.awt.event.WindowAdapter() { override fun windowClosed(e: java.awt.event.WindowEvent) = v.removePropertyChangeListener("pages", l) })
    }

    /** Eingabe-Dialog: Knopf sagt, was passiert ([ok] statt „OK“), und man kann sofort in [first] tippen; Enter bestätigt. */
    fun ask(parent: Component, form: JPanel, title: String, ok: String, first: Component): Boolean {
        val target = (first as? JSpinner)?.let { (it.editor as? JSpinner.DefaultEditor)?.textField } ?: first
        // erst nach dem Dialog selbst, der den Fokus sonst wieder auf den Knopf setzt
        val l = java.awt.event.HierarchyListener { e ->
            if (e.changeFlags and java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && target.isShowing)
                SwingUtilities.invokeLater { target.requestFocusInWindow(); (target as? javax.swing.text.JTextComponent)?.let { it.caretPosition = it.document.length } }
        }
        target.addHierarchyListener(l)
        val opts = arrayOf(ok, L.t("Abbrechen"))
        try { return JOptionPane.showOptionDialog(parent, form, title, JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, opts, ok) == 0 } finally { target.removeHierarchyListener(l) }
    }

    /** Dateiauswahl im zuletzt benutzten Ordner (sonst fing sie jedes Mal wieder in „Dokumente“ an). */
    fun chooser(ctx: Context) = JFileChooser(ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE).getString("lastDir", null))
    fun remember(ctx: Context, f: File) { f.absoluteFile.parent?.let { ctx.getSharedPreferences("pctools", Context.MODE_PRIVATE).edit().putString("lastDir", it).apply() } }

    /**
     * Wohin speichern? Vorschlag „[name].[ext]“ in [dir] (sonst im zuletzt benutzten Ordner); null = abgebrochen.
     * Nie in eine Datei, die gerade als Tab offen ist: deren Notizen gehörten danach zu einem anderen Inhalt.
     */
    fun target(parent: Component, ctx: Context, name: String, ext: String, dir: File? = null): File? {
        val fc = chooser(ctx).apply { dir?.let { currentDirectory = it }; fileFilter = FileNameExtensionFilter(ext.uppercase(), ext); selectedFile = File("$name.$ext") }
        while (true) {
            if (fc.showSaveDialog(parent) != JFileChooser.APPROVE_OPTION) return null
            val out = fc.selectedFile.let { if (it.extension.equals(ext, true)) it else File(it.path + ".$ext") }
            if ((parent as? MainWindow)?.uses(out) == true) JOptionPane.showMessageDialog(parent, L.t("„{0}“ ist gerade offen. Bitte einen anderen Namen wählen.", out.name), "PDF Canvas", JOptionPane.WARNING_MESSAGE)
            else if (!out.exists() || JOptionPane.showConfirmDialog(parent, L.t("„{0}“ ersetzen?", out.name), "PDF Canvas", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) { remember(ctx, out); return out }
        }
    }

    /** [src] nach [out] kopieren: erst daneben ganz schreiben, dann umbenennen – nie liegt eine halbe Datei unter dem Endnamen. */
    fun place(src: File, out: File) {
        val part = File(out.absoluteFile.parentFile, "." + out.name + ".part")
        try { src.copyTo(part, true); java.nio.file.Files.move(part.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) } finally { part.delete() }
    }

    /** Gehe zu Seite (1-basiert). */
    fun goTo(parent: Component, v: PageView) {
        val s = JOptionPane.showInputDialog(parent, L.t("Seite (1–{0})", v.pageCount), L.t("Gehe zu Seite"), JOptionPane.PLAIN_MESSAGE) ?: return
        val n = s.trim().toIntOrNull()
        if (n != null && n in 1..v.pageCount) v.goToPage(n - 1)
        else { JOptionPane.showMessageDialog(parent, L.t("Seite (1–{0})", v.pageCount)); goTo(parent, v) }
    }

    /**
     * Suche im PDF-Text und in den eigenen Notizen (Textfelder, Markierungen): Liste der Treffer, Klick springt hin,
     * Treffer werden auf der Seite hervorgehoben.
     */
    fun search(parent: Component, v: PageView) {
        // schon offen: Strg+F führt zurück ins Suchfeld, Suche und Treffer bleiben
        (parent as? java.awt.Window)?.ownedWindows?.filterIsInstance<JDialog>()?.firstOrNull { it.isShowing && it.title == L.t("Suchen") && it.rootPane.getClientProperty(PageView::class.java) === v }?.let { d ->
            d.toFront(); (d.rootPane.getClientProperty(JTextField::class.java) as JTextField).apply { requestFocusInWindow(); selectAll() }; return
        }
        val dlg = single(parent, L.t("Suchen"), java.awt.Dialog.ModalityType.MODELESS, v)
        val field = JTextField(24)
        dlg.rootPane.putClientProperty(JTextField::class.java, field)
        val model = DefaultListModel<Hit>()
        val list = JList(model)
        val info = JLabel(" ")
        var worker: SwingWorker<*, *>? = null
        var searched = ""
        fun query() = searchFold(field.text.trim()).lowercase()
        fun count() = if (model.size == 1) L.t("1 Treffer") else L.t("{0} Treffer", model.size)
        fun run() {
            val q = query(); val words = q.split(' ').filter { it.isNotEmpty() }
            searched = q; v.searchFocus = null
            worker?.cancel(true); model.clear(); v.searchRects = emptyMap()
            if (q.length < 2) { info.text = if (q.isEmpty()) " " else L.t("Bitte mindestens zwei Zeichen eingeben"); return }
            info.text = L.t("Suche …")
            val found = HashMap<Int, ArrayList<FloatArray>>()
            /** Eigener Text mit allen Wörtern: Ausschnitt um das erste. */
            fun own(t: String): String? {
                val low = searchFold(t).lowercase(); if (!words.all { it in low }) return null
                val a = words.minOf { low.indexOf(it) } - 30
                return (if (a > 0) "… " else "") + t.replace('\n', ' ').drop(a.coerceAtLeast(0)).take(80)
            }
            // eigene Notizen zuerst (sofort)
            for (p in 0 until v.pageCount) {
                val pg = v.doc.peek(v.pid(p)) ?: continue
                for (t in pg.texts) if (t.kind != TextKind.GRAPH) own(t.text)?.let { s ->
                    val b = t.bounds(); val on = found.getOrPut(p) { ArrayList() }
                    model.addElement(Hit(p, b.top, L.t("Notiz") + ": " + s, on.size)); on.add(floatArrayOf(b.left, b.top, b.right, b.bottom))
                }
                for (h in pg.highlights) own(h.text)?.let { s -> model.addElement(Hit(p, h.rects.getOrElse(1) { 0f }, L.t("Markierung") + ": " + s)) }
            }
            // dann der PDF-Text, Seite für Seite im Hintergrund
            val w = object : SwingWorker<Unit, Pair<Int, List<Pair<String?, FloatArray>>>>() {
                override fun doInBackground() {
                    for (p in 0 until v.pageCount) {
                        if (isCancelled) return
                        val lock = Object(); var chars: List<de.belm.pdfcanvas.CharBox>? = null
                        SwingUtilities.invokeAndWait { v.pageChars(p) { c -> synchronized(lock) { chars = c; lock.notifyAll() } } }
                        synchronized(lock) { while (chars == null && !isCancelled) lock.wait(200) }
                        val cs = chars ?: continue
                        // wie in der App: alle Wörter müssen auf der Seite stehen; ein Treffer je Fundstelle des längsten, die anderen nur markiert
                        val at = SearchText(cs).find(q); if (at.any { it.isEmpty() }) continue
                        publish(p to at[0].take(200).map { textOf(cs, (it.first - 30).coerceAtLeast(0), (it.last + 40).coerceAtMost(cs.size - 1)) to markRects(cs, it.first, it.last) } +
                            at.drop(1).flatten().map { null to markRects(cs, it.first, it.last) })
                    }
                }
                override fun process(chunks: List<Pair<Int, List<Pair<String?, FloatArray>>>>) {
                    if (isCancelled) return   // späte Treffer der vorigen Suche
                    for ((p, hits) in chunks) for ((c, r) in hits) {
                        val on = found.getOrPut(p) { ArrayList() }
                        if (c != null) model.addElement(Hit(p, r[1], "… $c …", on.size))
                        on.add(r)
                    }
                    v.searchRects = found.mapValues { it.value.toList() }
                    info.text = count()
                }
                override fun done() { if (!isCancelled) info.text = if (model.isEmpty) L.t("Nichts gefunden") else count() }
            }
            worker = w; w.execute()
            v.searchRects = found.mapValues { it.value.toList() }
        }
        field.addActionListener {
            // Enter: erst suchen, dann zum nächsten Treffer
            if (model.isEmpty || query() != searched) run() else { list.selectedIndex = (list.selectedIndex + 1) % model.size }
        }
        list.addListSelectionListener { list.selectedValue?.let { h -> v.searchFocus = h.page to h.idx; v.showSpot(h.page, h.y) } }
        list.cellRenderer = object : javax.swing.DefaultListCellRenderer() {
            override fun getListCellRendererComponent(l: JList<*>?, value: Any?, i: Int, sel: Boolean, foc: Boolean): Component {
                val h = value as Hit
                return super.getListCellRendererComponent(l, L.t("S. {0}", h.page + 1) + "   " + h.text, i, sel, foc)
            }
        }
        dlg.contentPane.add(JPanel(BorderLayout(6, 6)).apply {
            border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
            add(JPanel(BorderLayout(6, 0)).apply { add(field, BorderLayout.CENTER); add(JButton(L.t("Suchen")).apply { addActionListener { run() } }, BorderLayout.EAST) }, BorderLayout.NORTH)
            add(JScrollPane(list), BorderLayout.CENTER); add(info, BorderLayout.SOUTH)
        })
        dlg.addWindowListener(object : java.awt.event.WindowAdapter() { override fun windowClosed(e: java.awt.event.WindowEvent) { worker?.cancel(true); v.searchRects = emptyMap() } })
        whilePages(dlg, v) { if (searched.length >= 2) run() }
        dlg.defaultCloseOperation = JDialog.DISPOSE_ON_CLOSE
        dlg.size = Dimension(520, 460); dlg.setLocationRelativeTo(parent); dlg.isVisible = true
    }

    class Hit(val page: Int, val y: Float, val text: String, val idx: Int = -1)

    /** Inhaltsverzeichnis der PDF und eigene Lesezeichen; Klick springt hin. Lesezeichen anlegen/umbenennen/entfernen. */
    fun outline(parent: Component, v: PageView, changed: () -> Unit) {
        val dlg = single(parent, L.t("Inhalt und Lesezeichen"), java.awt.Dialog.ModalityType.MODELESS, v)
        val model = DefaultListModel<Pair<String, Int>>()
        fun fill() {
            model.clear()
            for ((id, name) in v.doc.bookmarks) v.doc.indexOf(id).takeIf { it >= 0 }?.let { model.addElement("★ $name" to it) }
            v.pdf.outline().forEach { (title, src, depth) -> v.doc.displayOfSrc(src).takeIf { it >= 0 }?.let { model.addElement("  ".repeat(depth) + title to it) } }
            if (model.isEmpty) model.addElement(L.t("Kein Inhaltsverzeichnis und keine Lesezeichen") to -1)
        }
        val list = JList(model).apply {
            cellRenderer = object : javax.swing.DefaultListCellRenderer() {
                override fun getListCellRendererComponent(l: JList<*>?, value: Any?, i: Int, sel: Boolean, foc: Boolean): Component {
                    @Suppress("UNCHECKED_CAST") val e = value as Pair<String, Int>
                    return super.getListCellRendererComponent(l, if (e.second >= 0) "${e.first}   ·  ${e.second + 1}" else e.first, i, sel, foc)
                }
            }
            addListSelectionListener { selectedValue?.second?.takeIf { it >= 0 }?.let { v.goToPage(it) } }
        }
        val add = JButton(L.t("Lesezeichen hier")).apply {
            addActionListener {
                val p = v.currentPage(); val id = v.pid(p)
                val name = JOptionPane.showInputDialog(dlg, L.t("Name"), v.doc.bookmarks[id] ?: L.t("Seite {0}", p + 1)) ?: return@addActionListener
                if (name.isBlank()) v.doc.bookmarks.remove(id) else v.doc.bookmarks[id] = name.trim()
                changed(); fill()
            }
        }
        val del = JButton(L.t("Lesezeichen entfernen")).apply {
            isEnabled = false
            list.addListSelectionListener { isEnabled = list.selectedValue?.first?.startsWith("★") == true }
            addActionListener {
                val e = list.selectedValue ?: return@addActionListener
                if (!e.first.startsWith("★")) return@addActionListener
                v.doc.bookmarks.remove(v.pid(e.second)); changed(); fill()
            }
        }
        fill(); whilePages(dlg, v, ::fill)
        dlg.contentPane.add(JPanel(BorderLayout(6, 6)).apply {
            border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
            add(JScrollPane(list), BorderLayout.CENTER)
            add(JPanel().apply { add(add); add(del) }, BorderLayout.SOUTH)
        })
        dlg.defaultCloseOperation = JDialog.DISPOSE_ON_CLOSE
        dlg.size = Dimension(440, 520); dlg.setLocationRelativeTo(parent); dlg.isVisible = true
    }

    // ---------------------------------------------------------------- Graph, Tabelle

    private val GRAPH_COLORS = intArrayOf(0xFF0D33BF.toInt(), 0xFFD32F2F.toInt(), 0xFF2E7D32.toInt())

    /** Graph anlegen bzw. bearbeiten (bis zu 3 Funktionen, Bereich); wird als Graph-Objekt auf die Seite gesetzt wie in der App. */
    fun graph(parent: Component, v: PageView, old: Pair<Int, TextBox>? = null, preset: String? = null) {
        val spec = old?.second?.let { GraphSpec.of(it.text) }
        val fns = List(3) { JTextField(spec?.fns?.getOrNull(it)?.text ?: if (it == 0) preset ?: "" else "", 22) }
        val nums = listOf(spec?.x0 ?: -5.0, spec?.x1 ?: 5.0, spec?.y0 ?: -5.0, spec?.y1 ?: 5.0).map { JTextField(fmt(it), 6) }
        val deg = JCheckBox(L.t("Winkel in Grad"), spec?.deg ?: false)
        val p = JPanel(GridLayout(0, 2, 6, 4)).apply {
            fns.forEachIndexed { i, f -> add(JLabel("${"fgh"[i]}(x) =")); add(f) }
            fun range(n: String, a: JTextField, b: JTextField) {
                add(JLabel(L.t("{0} von – bis", n)))
                add(JPanel(GridLayout(1, 2, 6, 0)).apply { add(a); add(b) })
            }
            range("x", nums[0], nums[1]); range("y", nums[2], nums[3])
            add(deg)
        }
        var r: List<Double?>; var list: List<GraphFn>
        // bei einem Tippfehler kommt der Dialog mit den Eingaben wieder
        while (true) {
            if (!ask(parent, p, L.t("Graph"), if (old != null) L.t("Übernehmen") else L.t("Einfügen"), fns[0])) return
            r = nums.map { it.text.replace(',', '.').trim().toDoubleOrNull() }
            list = fns.mapIndexedNotNull { i, f -> f.text.trim().takeIf { it.isNotEmpty() }?.let { GraphFn(it, GRAPH_COLORS[i]) } }
            val math = de.belm.pdfcanvas.GraphMath(spec?.vars ?: emptyMap(), deg.isSelected)
            val bad = if (r.any { it == null } || r[0]!! >= r[1]!! || r[2]!! >= r[3]!!) L.t("Bereich ungültig")
                else if (list.isEmpty()) L.t("Bitte eine Funktion eingeben, z. B. sin(x)") else list.firstNotNullOfOrNull { f -> math.valid(f.text)?.let { "${f.text}: $it" } }
            if (bad == null) break
            JOptionPane.showMessageDialog(parent, bad)
        }
        val json = GraphSpec(list, r[0]!!, r[1]!!, r[2]!!, r[3]!!, spec?.show ?: BooleanArray(4) { it != 2 }, deg.isSelected, spec?.w ?: 300f, spec?.h ?: 200f, spec?.vars ?: emptyMap()).toJson()
        if (old != null) v.replaceText(old.first, old.second, old.second.with(text = json)) else v.insertText(json, TextKind.GRAPH)
    }

    private fun fmt(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString().replace('.', L.dec)

    /** Tabelle anlegen: Zeilen × Spalten, gleich zum Ausfüllen offen (Tab = nächste Zelle). */
    fun table(parent: Component, v: PageView) {
        val rows = JSpinner(SpinnerNumberModel(3, 1, 40, 1)); val cols = JSpinner(SpinnerNumberModel(3, 1, 12, 1))
        val p = JPanel(GridLayout(0, 2, 6, 4)).apply { add(JLabel(L.t("Zeilen"))); add(rows); add(JLabel(L.t("Spalten"))); add(cols) }
        if (!ask(parent, p, L.t("Tabelle"), L.t("Einfügen"), rows)) return
        val c = (cols.value as Int); val r = (rows.value as Int)
        v.tool = PcTool.TEXT
        v.beginTextWith(TextKind.TABLE, List(r) { "\t".repeat(c - 1) }.joinToString("\n"))
    }

    // ---------------------------------------------------------------- Papier

    /** Papier wählen (Muster, Abstand): für neue Seiten und Ränder; [pages] = zusätzlich die Seitenzahl eines neuen Hefts. */
    fun pickPaper(parent: Component, current: Paper = Paper.DEFAULT, title: String = L.t("Papier"), pages: JSpinner? = null): Paper? {
        val kinds = Pattern.entries
        val kind = JComboBox(kinds.map { L.t(it.label) }.toTypedArray()).apply { selectedIndex = kinds.indexOf(current.pattern) }
        val sp = JSpinner(SpinnerNumberModel(current.spacingMm.toDouble(), 2.0, 20.0, 0.5))
        val p = JPanel(GridLayout(0, 2, 6, 4)).apply { add(JLabel(L.t("Muster"))); add(kind); add(JLabel(L.t("Abstand (mm)"))); add(sp); pages?.let { add(JLabel(L.t("Seiten"))); add(it) } }
        if (!ask(parent, p, title, if (pages != null) L.t("Weiter …") else L.t("Übernehmen"), kind)) return null
        return current.copy(pattern = kinds[kind.selectedIndex], spacingMm = (sp.value as Number).toFloat())
    }

    // ---------------------------------------------------------------- Export, Drucken

    enum class Variant(val label: String) { BURNED("Eingebrannt"), EDITABLE("Bearbeitbar"), NONE("Ohne Notizen") }

    /** Bilder, die nicht in die PDF kamen (Datei fehlt oder ist kaputt): sagen statt „gespeichert“ zu melden und zu schweigen. */
    fun warnImages(opt: PdfExporter.Options) {
        val n = opt.failedImages.get()
        if (n > 0) SwingUtilities.invokeLater { JOptionPane.showMessageDialog(null, L.t("Achtung: {0} in der PDF (Datei nicht lesbar oder zu wenig Speicher). Die Notizen in der App sind vollständig.",
            if (n == 1) L.t("1 Bild fehlt") else L.t("{0} Bilder fehlen", n)), "PDF Canvas", JOptionPane.WARNING_MESSAGE) }
    }

    /** Fassung als PDF in eine Temp-Datei (wie exportTemp der App). */
    fun exportTemp(ctx: Context, s: DocSession, variant: Variant): File {
        val snap = s.current()
        if (variant == Variant.NONE) for (pg in snap.layout.mapNotNull { snap.peek(it.id) }) {
            pg.strokes.clear(); pg.texts.clear(); pg.highlights.clear(); pg.images.clear(); pg.links.clear()
            pg.marginPt = 0f; pg.marginL = 0f; pg.marginT = 0f; pg.marginB = 0f
        }
        val f = File(ctx.cacheDir, "export-${s.sha}-${variant.name}.pdf")
        val opt = PdfExporter.Options(true, snap.paper?.copy(template = null) ?: Paper.DEFAULT, s.imgDir,
            embed = false, flatten = variant != Variant.EDITABLE, annots = variant == Variant.EDITABLE, canvas = snap.canvas)
        PdfExporter.export(ctx, s.store.pdfFile(s.sha), snap, f, opt)
        warnImages(opt)
        return f
    }

    /** Seiten als Bilder (für ZIP, Word/ODT/Webseite mit Seitenbildern). */
    internal fun renderPages(ctx: Context, pdf: File, png: Boolean, dpi: Float): List<FormatExport.RenderedPage> = PDDocument.load(pdf).use { d ->
        val r = PDFRenderer(d)
        (0 until d.numberOfPages).map { i ->
            val pg = d.getPage(i); val b = pg.cropBox
            val img = r.renderImageWithDPI(i, dpi, ImageType.RGB)
            val f = File.createTempFile("page", if (png) ".png" else ".jpg", ctx.cacheDir)
            ImageIO.write(img, if (png) "png" else "jpg", f)
            val rot = pg.rotation % 180 != 0
            FormatExport.RenderedPage(f, img.width, img.height, (if (rot) b.height else b.width).toInt(), (if (rot) b.width else b.height).toInt())
        }
    }

    /** Exportieren: Format wählen, Datei wählen, schreiben (im Hintergrund). */
    fun export(parent: Component, ctx: Context, s: DocSession, name: String, status: (String) -> Unit) {
        val choices = listOf(
            "PDF – " + L.t("Eingebrannt") to "pdf-b", "PDF – " + L.t("Bearbeitbar") to "pdf-e", "PDF – " + L.t("Ohne Notizen") to "pdf-n",
            L.t("Bilder") + " (PNG, ZIP)" to "png", "Word (.docx)" to "docx", "OpenDocument (.odt)" to "odt", L.t("Webseite") + " (.html)" to "html",
            "Text (.txt)" to "txt", L.t("Notizen als Markdown") + " (.md)" to "md")
        val box = JComboBox(choices.map { it.first }.toTypedArray())
        val asImages = JCheckBox(L.t("Seiten als Bilder (Handschrift bleibt sichtbar)"), true)
        val p = JPanel(GridLayout(0, 1, 4, 4)).apply { add(box); add(asImages) }
        // wirkt nur bei Word, OpenDocument und Webseite
        fun imgs() { asImages.isEnabled = choices[box.selectedIndex].second in setOf("docx", "odt", "html") }
        box.addActionListener { imgs() }; imgs()
        if (!ask(parent, p, L.t("Exportieren"), L.t("Weiter …"), box)) return
        val key = choices[box.selectedIndex].second
        val ext = when (key) { "pdf-b", "pdf-e", "pdf-n" -> "pdf"; "png" -> "zip"; else -> key }
        val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
        val suffix = when (key) { "pdf-b" -> " (${L.t("Eingebrannt").lowercase()})"; "pdf-e" -> " (${L.t("Bearbeitbar").lowercase()})"; "pdf-n" -> " (${L.t("Ohne Notizen").replaceFirstChar { it.lowercase() }})"; "md" -> "-" + L.t("Notizen"); else -> "" }
        val out = target(parent, ctx, "$base$suffix", ext) ?: return
        status(L.t("Exportiere …"))
        val r = CloudDialogs.busy(parent, L.t("Exportiere …")) {
            val tmp = File(out.parentFile, "." + out.name + ".part")
            try {
                when (key) {
                    "md" -> tmp.writeText(markdown(s.current(), base))
                    "pdf-b", "pdf-e", "pdf-n" -> exportTemp(ctx, s, when (key) { "pdf-e" -> Variant.EDITABLE; "pdf-n" -> Variant.NONE; else -> Variant.BURNED }).let { it.copyTo(tmp, true); it.delete() }
                    else -> {
                        val pdf = exportTemp(ctx, s, Variant.BURNED)
                        try {
                            val imgs = if (key == "png") renderPages(ctx, pdf, true, 200f) else if (asImages.isSelected && key != "txt") renderPages(ctx, pdf, false, 150f) else null
                            try {
                                tmp.outputStream().buffered().use { os ->
                                    when (key) {
                                        "png" -> FormatExport.zipImages(os, base, "png", imgs!!, imgs.indices.toList())
                                        "txt" -> FormatExport.writeTxt(os, base, FormatExport.pageTexts(ctx, pdf))
                                        "html" -> FormatExport.writeHtml(os, base, if (imgs != null) emptyList() else FormatExport.pageTexts(ctx, pdf), imgs)
                                        "docx" -> FormatExport.writeDocx(os, base, if (imgs != null) emptyList() else FormatExport.pageTexts(ctx, pdf), imgs)
                                        "odt" -> FormatExport.writeOdt(os, base, if (imgs != null) emptyList() else FormatExport.pageTexts(ctx, pdf), imgs)
                                    }
                                }
                            } finally { imgs?.forEach { it.file.delete() } }
                        } finally { pdf.delete() }
                    }
                }
                java.nio.file.Files.move(tmp.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally { tmp.delete() }
        }
        r.onSuccess { status(L.t("Exportiert: {0}", out.name)) }.onFailure { failed(parent, L.t("Export fehlgeschlagen: {0}", it.deutsch()), status) }
    }

    /** Etwas Verlangtes ging nicht: als Fenster sagen, die kleine Statuszeile übersieht man. */
    private fun failed(parent: Component, msg: String, status: (String) -> Unit) { status(msg); JOptionPane.showMessageDialog(parent, msg, "PDF Canvas", JOptionPane.WARNING_MESSAGE) }

    /** Markierungen, Textfelder, Notizen und Lesezeichen je Seite als Markdown (wie exportMarkdown der App). */
    fun markdown(doc: DocState, title: String): String {
        val md = StringBuilder("# ").append(title).append("\n\n")
        for ((p, ref) in doc.layout.withIndex()) {
            val pg = doc.peek(ref.id) ?: PageInk()   // auch ohne Notizen kann ein Lesezeichen da sein
            val part = StringBuilder()
            doc.bookmarks[ref.id]?.let { part.append(L.t("**Lesezeichen:** {0}", it)).append("\n\n") }
            for (h in pg.highlights.sortedBy { it.rects.getOrElse(1) { 0f } }) {
                val t = if (Learn.hides(h) && h !in Learn.open) L.t("[verdeckt]") else h.text.replace(Regex("\\s+"), " ").trim()
                if (t.isEmpty()) continue
                part.append(when (h.kind) { Highlight.HL_UNDER, Highlight.HL_WAVY -> "- _${t}_\n"; Highlight.HL_STRIKE -> "- ~~$t~~\n"; else -> "- **$t**\n" })
            }
            if (pg.highlights.isNotEmpty()) part.append('\n')
            for (t in pg.texts.sortedBy { it.y }) {
                val x = t.text.trim(); if (x.isEmpty()) continue
                part.append(when (t.kind) {
                    TextKind.NOTE -> L.t("> Notiz: {0}", x.replace("\n", "\n> "))
                    TextKind.FORMULA -> "\$\$ $x \$\$"
                    TextKind.CODE, TextKind.TABLE -> "```\n$x\n```"
                    TextKind.GRAPH -> "Graph: " + (GraphSpec.of(t.text)?.fns?.joinToString(", ") { it.text } ?: "")
                    else -> x
                }).append("\n\n")
            }
            if (part.isNotBlank()) md.append(L.t("## Seite {0}", p + 1)).append("\n\n").append(part)
        }
        return md.toString()
    }

    /** Drucken: eingebrannte Fassung an den Druckdialog des Systems. */
    fun print(parent: Component, ctx: Context, s: DocSession, status: (String) -> Unit) {
        val job = PrinterJob.getPrinterJob()
        val pdf = CloudDialogs.busy(parent, L.t("Bereite Druck vor …")) { exportTemp(ctx, s, Variant.BURNED) }.getOrElse { failed(parent, L.t("Drucken fehlgeschlagen: {0}", it.deutsch()), status); return }
        try {
            PDDocument.load(pdf).use { d ->
                job.setPageable(sheets(d, job.defaultPage(), job::validatePage))
                if (job.printDialog()) { CloudDialogs.busy(parent, L.t("Drucke …")) { job.print() }.getOrThrow(); status(L.t("An den Drucker geschickt")) }
            }
        } catch (e: Exception) { failed(parent, L.t("Drucken fehlgeschlagen: {0}", e.deutsch()), status) } finally { pdf.delete() }
    }

    /** Jede Seite ganz auf ein Blatt, hoch oder quer wie sie selbst: breitere (angebauter Rand) werden verkleinert – in Originalgröße schnitte der Drucker sie ab. */
    internal fun sheets(d: PDDocument, sheet: PageFormat, fit: (PageFormat) -> PageFormat = { it }) = Book().apply {
        val page = PDFPrintable(d, Scaling.SHRINK_TO_FIT)
        for (p in d.pages) append(page, fit((sheet.clone() as PageFormat).apply {
            // das ganze Blatt; was der Drucker als Rand braucht, zieht [fit] ab
            paper = paper.apply { setImageableArea(0.0, 0.0, width, height) }
            orientation = if ((p.cropBox.width > p.cropBox.height) != (p.rotation % 180 != 0)) PageFormat.LANDSCAPE else PageFormat.PORTRAIT
        }))
    }

    // ---------------------------------------------------------------- Fassungen

    /**
     * Frühere Fassungen der Notizen (Sicherungen): wählen und wiederherstellen. Der jetzige Stand wird vorher gesichert;
     * die wiederhergestellte Fassung bekommt einen neuen Stempel, damit ein Abgleich sie nicht für veraltet hält.
     */
    fun versions(parent: Component, s: DocSession, restored: () -> Unit) {
        val list = s.store.versions(s.sha)
        if (list.isEmpty()) { JOptionPane.showMessageDialog(parent, L.t("Keine Sicherungen vorhanden.")); return }
        val fmt = java.text.SimpleDateFormat("d. MMM yyyy, HH:mm", L.locale)
        val labels = list.map { (ts, f) ->
            val n = runCatching { DocState.fromJson(org.json.JSONObject(f.readText()), s.pageCount).let { d -> d.touched().sumOf { id -> d.page(id).let { it.strokes.size + it.texts.size + it.highlights.size } } } }.getOrNull()
            fmt.format(java.util.Date(ts)) + "   ·   " + (n?.let { L.t("{0} Elemente", it) } ?: L.t("nicht lesbar"))
        }
        val pick = JOptionPane.showInputDialog(parent, L.t("Diese Fassung wiederherstellen (der jetzige Stand wird vorher gesichert):"),
            L.t("Frühere Fassungen"), JOptionPane.PLAIN_MESSAGE, null, labels.toTypedArray(), labels[0]) ?: return
        val (_, f) = list[labels.indexOf(pick)]
        val d = runCatching { DocState.fromJson(org.json.JSONObject(f.readText()), s.pageCount) }.getOrElse { JOptionPane.showMessageDialog(parent, L.t("Sicherung nicht lesbar")); return }
        d.seen.addAll(s.doc.seen)   // ersetzt bewusst den jetzigen Stand (siehe Store.restamped)
        s.replaceNotes { s.store.backupInk(s.sha); s.store.saveInk(d.toJsonText(s.nextStamp()), s.sha) }
        restored()
    }
}

/** Lernen: Markierungen verdecken (Klick mit Strg deckt eine auf), Abdeckband auf-/zudecken. Wie Learn.kt der App. */
object Learn {
    @Volatile var hideMarks = false
    val open: MutableSet<Highlight> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())
    fun hides(h: Highlight) = hideMarks && h.kind == Highlight.HL_MARK
}
