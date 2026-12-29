package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.MM
import de.belm.pdfcanvas.PdfTools
import de.belm.pdfcanvas.deutsch
import org.apache.pdfbox.io.MemoryUsageSetting
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.GridLayout
import java.awt.Insets
import java.awt.RenderingHints
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.File
import java.util.EnumSet
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.event.MenuKeyEvent
import javax.swing.event.MenuKeyListener
import javax.swing.filechooser.FileNameExtensionFilter
import javax.swing.text.JTextComponent

/**
 * PDF-Werkzeuge wie in der App (PdfToolsUi, LibraryActivity): einstellen, im Hintergrund umwandeln, als eigene Datei speichern, als Tab
 * öffnen. Mit offenem Dokument arbeitet ein Werkzeug auf einer Kopie samt Notizen, sonst auf einer gewählten Datei; das Original bleibt.
 */
class PdfToolsPc(private val win: MainWindow, private val ctx: Context) {
    /** [label] und [hint] stehen im Menü, [title] über dem Dialog; das Symbol heißt wie das Werkzeug (ic_c_….xml der App). */
    enum class Tool(val label: String, val title: String, val hint: String) {
        MERGE("Zusammenfügen", "PDFs zusammenfügen", "Mehrere PDFs hintereinander in eine Datei"), SPLIT("Aufteilen", "PDF aufteilen", "Seitenbereiche als eigene PDFs"),
        FORMS("Formular ausfüllen", "Formular ausfüllen", "Felder der PDF ausfüllen"), FLATTEN("Fest einbrennen", "Fest einbrennen (Flatten)", "Anmerkungen und Formulare fest einbrennen"),
        IMAGES("Bilder zu PDF", "PDF aus Bild", "Jedes Bild wird eine Seite"),
        CROP("Beschneiden", "PDF beschneiden", "Ränder abschneiden"), RESIZE("Seitengröße", "PDF-Seitengröße ändern", "A4, A5, Letter …"), NUP("Seiten pro Blatt", "Seiten pro Blatt", "2 oder 4 Seiten auf ein Blatt"),
        NUMBERS("Seitenzahlen", "Seitenzahlen einfügen", "Oben oder unten"), WATERMARK("Wasserzeichen", "Wasserzeichen einfügen", "Text quer über jede Seite"),
        COMPRESS("Komprimieren", "PDF komprimieren", "Bilder kleiner rechnen"), PROTECT("Schützen", "PDF schützen", "Mit Passwort sperren"), UNLOCK("Entsperren", "Passwortschutz entfernen", "Sperre aufheben"),
        META("Metadaten", "Metadaten bearbeiten", "Titel, Autor … ändern oder löschen"), REPAIR("Reparieren", "PDF reparieren", "Neu aufbauen"),
    }

    /** Quelle: [file] (bei [copy] eine Zwischendatei, danach löschen), [name] ohne „.pdf“, [dir] als Vorschlag beim Speichern. */
    internal class Src(val file: File, val name: String, val dir: File?, val copy: Boolean, val pages: Int)

    /** Was nach „OK“ zu tun ist: Namenszusatz, Text im Warte-Fenster, Umwandlung (liefert auf Wunsch eine Meldung). */
    private class Job(val suffix: String, val busy: String, val run: (File) -> String?)

    /** Das Menü [p] neu füllen: Kacheln in Gruppen wie im Werkzeug-Fenster der App, unten steht, womit die Werkzeuge gerade arbeiten. */
    fun fill(p: JPopupMenu, run: (Tool) -> Unit = ::start) {
        p.removeAll(); p.layout = GridBagLayout()
        fun at(x: Int, y: Int, w: Int, vararg i: Int) = GridBagConstraints().apply { gridx = x; gridy = y; gridwidth = w; fill = GridBagConstraints.HORIZONTAL; insets = Insets(i[0], i[1], i[2], i[3]) }
        val left = EnumSet.allOf(Tool::class.java).iterator(); var y = 0
        for (row in GROUPS) {
            var x = 0
            for ((name, n) in row) {
                p.add(JLabel(L.t(name)).apply { foreground = Theme.MUTED }, at(x, y, n, 8, 12, 6, 4))
                repeat(n) { val t = left.next(); p.add(ToolTile(L.t(t.label), AppIcon(t.name.lowercase())) { run(t) }.apply { toolTipText = L.t(t.hint) }, at(x, y + 1, 1, 0, if (x == 0) 10 else 4, 4, if (++x == COLS) 10 else 4)) }
            }
            y += 2
        }
        p.add(JLabel(if (win.cur == null) L.t("Erst das Werkzeug, dann die PDF wählen") else L.t("Arbeitet auf einer Kopie: dort sind deine Notizen fest eingezeichnet, im Original bleiben sie bearbeitbar")).apply { foreground = Theme.MUTED }, at(0, y, COLS, 8, 12, 8, 12))
    }

    fun start(t: Tool) {
        if (t == Tool.IMAGES) { val f = choose(L.t("Bilder"), *Pics.EXT, dir = null); if (f.isNotEmpty()) images(f); return }
        val s = source(t) ?: return
        try {
            when (t) {
                Tool.MERGE -> merge(s)
                Tool.SPLIT -> split(s.first())
                else -> single(t, s.first())
            }
        } finally { drop(s) }
    }

    /** Die PDF [f] ließ sich wegen eines Passworts nicht öffnen: gleich eine Kopie ohne Passwort anbieten. */
    fun unlock(f: File) = single(Tool.UNLOCK, Src(f, base(f.name), f.absoluteFile.parentFile, false, -1), L.t("„{0}“ ist mit einem Passwort geschützt. PDF Canvas öffnet eine Kopie ohne Passwort; das Original bleibt, wie es ist.", f.name))

    // ---------------------------------------------------------------- Quelle und Ergebnis

    private fun base(name: String) = if (name.endsWith(".pdf", true)) name.dropLast(4) else name
    private fun choose(what: String, vararg ext: String, dir: File?, several: Boolean = true): List<File> {
        val fc = Features.chooser(ctx).apply { dir?.let { currentDirectory = it }; fileFilter = FileNameExtensionFilter(what, *ext); isMultiSelectionEnabled = several }
        if (fc.showOpenDialog(win) != JFileChooser.APPROVE_OPTION) return emptyList()
        Features.remember(ctx, fc.selectedFile)
        return if (several) fc.selectedFiles.toList() else listOf(fc.selectedFile)
    }

    private fun source(t: Tool): List<Src>? {
        win.cur?.let { d -> return listOf(load(d) ?: return null) }
        return load(choose("PDF", "pdf", dir = null, several = t == Tool.MERGE), t != Tool.UNLOCK)?.ifEmpty { null }
    }

    /** Offenes Dokument samt Notizen als Zwischendatei. */
    private fun load(d: OpenDoc) = burned(d.name, d.file, d.view.pageCount) { Features.exportTemp(ctx, d.session, Features.Variant.BURNED) }

    private fun burned(name: String, file: File?, pages: Int, make: () -> File): Src? = CloudDialogs.busy(win, L.t("Lese {0} …", name)) {
        val f = make()
        // eigener Name: beim Zusammenfügen kann dasselbe Dokument mehrmals vorkommen
        val own = File.createTempFile("tool-src", ".pdf", ctx.cacheDir)
        java.nio.file.Files.move(f.toPath(), own.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        Src(own, base(name), file?.absoluteFile?.parentFile, true, pages)
    }.getOrElse { fail(it); null }

    /**
     * Dateien als Quelle. Was sich nicht lesen lässt, wird genannt und weggelassen; ist eine als Tab offen, zählt der Stand dort. Liegen in PDF
     * Canvas Notizen, die in einer Datei fehlen, wird gefragt. null: abgebrochen. [check] = false (Entsperren): auch, was sich nicht lesen lässt.
     */
    internal fun load(fs: List<File>, check: Boolean = true): List<Src>? {
        val read = ArrayList<Triple<File, Int, PdfTools.Notes?>>()
        for (f in fs) {
            val r = if (win.docOf(f) != null) null else CloudDialogs.busy(win, L.t("Lese {0} …", f.name)) { PdfTools.pageCount(ctx, f) to PdfTools.missingNotes(ctx, win.store, f) }
            val e = r?.exceptionOrNull()
            if (check && e != null) fail(PdfTools.named(f.name, e)) else read += Triple(f, r?.getOrNull()?.first ?: -1, r?.getOrNull()?.second)
        }
        val more = read.filter { it.third != null }
        val opts = arrayOf(L.t("Mitnehmen"), L.t("Nur die Datei"), L.t("Abbrechen"))
        val take = more.isNotEmpty() && when (JOptionPane.showOptionDialog(win, L.t("In PDF Canvas liegen Notizen, die in der Datei fehlen:") + "\n" + more.map { it.first.name }.distinct().joinToString("\n") + "\n\n" + L.t("Sollen sie mit in die neue PDF?") +
                (if (more.any { it.third!!.drops }) "\n" + L.t("Was ein anderes Programm in der Datei geändert hat, fehlt dann darin.") else ""),
            "PDF Canvas", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, opts, opts[0])) { 0 -> true; 1 -> false; else -> return null }
        val out = ArrayList<Src>()
        for ((f, pages, notes) in read) {
            val d = win.docOf(f)
            out += (if (d != null) load(d) else if (take && notes != null) burned(f.name, f, notes.doc.layout.size) { Features.exportTemp(ctx, win.store, notes.sha, notes.doc, Features.Variant.BURNED) }
                else Src(f, base(f.name), f.absoluteFile.parentFile, false, pages)) ?: run { drop(out); return null }
        }
        return out
    }
    private fun drop(s: List<Src>) = s.filter { it.copy }.forEach { it.file.delete() }

    private fun title(t: Tool, s: Src) = if (t == Tool.MERGE || t == Tool.IMAGES) L.t(t.title) else L.t(t.title) + " – " + s.name
    /** Rückfrage; Enter und Esc heißen [no]. */
    private fun sure(text: String, yes: String, no: String = L.t("Abbrechen")): Boolean {
        val opts = arrayOf(no, yes)
        return JOptionPane.showOptionDialog(win, text, "PDF Canvas", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, opts, no) == 1
    }
    private fun fail(e: Throwable, unlock: Boolean = false) = win.tell(PdfTools.problem(e, unlock), true)

    /**
     * Einstellungen zeigen, bis das Ergebnis gespeichert ist oder abgebrochen wird: Bei einem Fehler (falscher Seitenbereich, falsches
     * Passwort) oder „Abbrechen“ beim Speichern kommt der Dialog mit den Eingaben wieder. [filled]: Eingaben, um die es schade wäre.
     */
    private fun ask(t: Tool, s: Src, ok: String, first: Component, form: JPanel, filled: () -> Boolean = { false }, job: () -> Job) {
        while (true) {
            if (!Features.ask(win, form, title(t, s), ok, first)) { if (!filled() || sure(L.t("Eingaben verwerfen?"), L.t("Verwerfen"), L.t("Zurück"))) return else continue }
            val j = runCatching(job).onFailure { fail(it) }.getOrNull() ?: continue
            val tmp = File.createTempFile("tool", ".pdf", ctx.cacheDir)
            try {
                val done = CloudDialogs.busy(win, j.busy) { j.run(tmp) }.onFailure { fail(it, t == Tool.UNLOCK) }
                if (done.isFailure) continue
                val out = Features.target(win, ctx, win.store, if (j.suffix.isEmpty()) s.name else "${s.name} (${j.suffix})", "pdf", s.dir) ?: continue
                if (CloudDialogs.busy(win, L.t("Speichere …")) { Features.place(tmp, out) }.onFailure { fail(it) }.isFailure) continue
                // geschützte Kopie: sie ließe sich hier nur mit dem Passwort wieder öffnen
                if (t != Tool.PROTECT) win.open(out)
                win.tell(done.getOrNull() ?: L.t("Gespeichert: {0}", out.name), t == Tool.PROTECT)
                return
            } finally { tmp.delete() }
        }
    }

    // ---------------------------------------------------------------- Werkzeuge

    private fun merge(first: List<Src>) {
        val temps = ArrayList<File>()
        val list = Order(first.map { it.file to it.name }) { load(choose("PDF", "pdf", dir = first[0].dir)).orEmpty().map { if (it.copy) temps += it.file; it.file to it.name } }
        ask(Tool.MERGE, Src(first[0].file, L.t("Zusammengefügt {0}", today()), first[0].dir, false, 0), L.t("Zusammenfügen"), list.list, row(PanelColumn(L.t("Reihenfolge")).apply { put(list) })) {
            require(list.files.size > 1) { L.t("Bitte mindestens zwei PDFs auswählen") }
            val f = list.files; val n = list.names; Job("", L.t("Füge zusammen …")) { PdfTools.merge(ctx, f, it, n); null }
        }
        temps.forEach { it.delete() }
    }

    internal fun images(first: List<File>) {
        val list = Order(first.map { it to it.name }) { choose(L.t("Bilder"), *Pics.EXT, dir = first[0].parentFile).map { it to it.name } }
        var fit = true; var enhance = false
        val col = PanelColumn(L.t("Reihenfolge")).apply {
            put(list); gap()
            flag(L.t("Auf A4 einpassen"), fit) { fit = it }
            flag(L.t("Dokument-Modus"), enhance) { enhance = it }
            hint(L.t("Dokument-Modus: Graustufen mit weißem Hintergrund – für Fotos von Tafel oder Übungsblatt."))
        }
        val name = if (first.size == 1) first[0].nameWithoutExtension else L.t("Bild {0}", today())
        ask(Tool.IMAGES, Src(first[0], name, first[0].absoluteFile.parentFile, false, 0), L.t("Erstellen"), list.list, row(col)) {
            require(list.files.isNotEmpty()) { L.t("Nichts ausgewählt") }
            val f = list.files; Job("", L.t("Erstelle PDF …")) { fromImages(f, it, fit, enhance); null }
        }
    }

    internal fun fromImages(files: List<File>, out: File, fitA4: Boolean, enhance: Boolean) {
        val dir = java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(), "bilder").toFile()
        try {
            PDDocument(MemoryUsageSetting.setupMixed(48L shl 20)).use { doc ->
                for (f in files) for (p in runCatching { Pics.all(f, dir) }.getOrNull().orEmpty().ifEmpty { throw IllegalArgumentException(L.t("Bild unlesbar: {0}", f.name)) }) {
                    val pic = File(dir, p.name)
                    // Durchsichtiges erst auf Weiß: sonst wäre es schwarz
                    if (enhance) Pics.fit(ImageIO.read(pic), Int.MAX_VALUE).let { i ->
                        val px = i.getRGB(0, 0, i.width, i.height, null, 0, i.width); PdfTools.whiten(px)
                        val gray = BufferedImage(i.width, i.height, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, width, height, px, 0, width) }
                        pic.writeBytes(Pics.jpeg(gray))
                    }
                    PdfTools.imagePage(doc, PDImageXObject.createFromFileByContent(pic, doc), fitA4)
                    pic.delete()
                }
                doc.save(out)
            }
        } finally { dir.deleteRecursively() }
    }

    /** Mehrere Ergebnisse: in einen Ordner nach Wahl, ohne etwas zu ersetzen und ohne sie alle zu öffnen. */
    private fun split(s: Src) {
        val ranges = JTextField(18).apply { putClientProperty("JTextField.placeholderText", L.t("z. B. 1-3, 4-7, 8")) }
        val every = JSpinner(SpinnerNumberModel(minOf(10, s.pages), 1, maxOf(1, s.pages), 1))
        val mode = JComboBox(arrayOf(L.t("Bereichen"), L.t("Je n Seiten")))
        fun upd() { ranges.isEnabled = mode.selectedIndex == 0; every.isEnabled = !ranges.isEnabled }
        mode.addActionListener { upd() }; upd()
        val col = PanelColumn(L.t("{0} Seiten", s.pages)).apply {
            field(L.t("Aufteilen nach"), mode); field(L.t("Bereiche"), ranges); field(L.t("Jede … Seiten"), every)
            hint(L.t("Jeder Teil wird eine eigene PDF. Den Ordner wählst du danach."))
        }
        while (Features.ask(win, row(col), title(Tool.SPLIT, s), L.t("Aufteilen"), ranges)) {
            val parts = if (mode.selectedIndex == 1) PdfTools.everyN(every.value as Int, s.pages) else PdfTools.parseRanges(ranges.text, s.pages)
            if (parts == null) { win.tell(L.t("Bitte Bereiche wie „1-3, 4-7“ eingeben (1 bis {0})", s.pages), true); continue }
            if (parts.size > PdfTools.MANY && !sure(L.t("Das ergibt {0} einzelne PDFs.", parts.size), L.t("Aufteilen"))) continue
            val fc = Features.chooser(ctx).apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; dialogTitle = L.t("Ordner für die Teile"); s.dir?.let { currentDirectory = it; selectedFile = it } }
            if (fc.showDialog(win, L.t("Hier speichern")) != JFileChooser.APPROVE_OPTION) continue
            val dir = fc.selectedFile
            CloudDialogs.busy(win, L.t("Teile …")) { splitInto(s.file, s.name, parts, dir) }
                .onSuccess { win.tell(if (it.size == 1) L.t("1 neue PDF in „{0}“", dir.name) else L.t("{0} neue PDFs in „{1}“", it.size, dir.name), true); return }.onFailure { fail(it) }
        }
    }

    internal fun splitInto(src: File, name: String, parts: List<List<Int>>, dir: File): List<File> {
        val made = ArrayList<File>()
        try {
            PdfTools.split(ctx, src, parts) { i, f ->
                val p = parts[i]
                val label = if (p.size == 1) L.t("Seite {0}", p[0] + 1) else L.t("Seite {0}-{1}", p.first() + 1, p.last() + 1)
                val to = generateSequence(1) { it + 1 }.map { n -> File(dir, "$name ($label)" + (if (n > 1) " ($n)" else "") + ".pdf") }.first { !it.exists() }
                Features.place(f, to); made.add(to)
            }
        } catch (e: Exception) { throw if (made.isEmpty()) e else IllegalArgumentException(L.t("Nach {0} von {1} Teilen abgebrochen: {2}", made.size, parts.size, e.deutsch()), e) }
        return made
    }

    /** Werkzeuge mit einer Quelle und einem Ergebnis. [intro]: warum gefragt wird. */
    private fun single(t: Tool, s: Src, intro: String? = null) {
        val c = PanelColumn(if (t in PREVIEW) L.t("Einstellungen") else "")
        intro?.let { c.hint(it); c.gap() }
        val pv = if (t in PREVIEW) ToolPreview(ctx, s.file) else null
        val form = if (pv == null) row(c) else row(PanelColumn(L.t("Vorschau")).apply { put(pv) }, c)
        /** „Seiten“ (leer = alle), geprüft. */
        fun range(): () -> Set<Int>? { val f = c.text(L.t("Seiten (leer = alle)"), "", L.t("z. B. 1-3, 5")); return { PdfTools.pageSet(f.text, s.pages) } }
        try {
            when (t) {
                Tool.FORMS -> forms(s, c, form)
                Tool.FLATTEN -> {
                    var forms = true; var annots = true
                    c.flag(L.t("Formularfelder"), true) { forms = it }; c.flag(L.t("Anmerkungen"), true) { annots = it }
                    c.hint(L.t("Brennt Anmerkungen (Markierungen, Notizen, Stempel) und ausgefüllte Formularfelder fest in die Seiten ein. Danach lassen sie sich nicht mehr ändern – gut zum Abgeben oder Drucken."))
                    ask(t, s, L.t("Einbrennen"), c, form) { val f = forms; val a = annots; Job(L.t("flatten"), L.t("Brenne ein …")) { PdfTools.flatten(ctx, s.file, it, f, a); null } }
                }
                Tool.CROP -> {
                    val f = listOf(L.t("Links (mm)"), L.t("Oben (mm)"), L.t("Rechts (mm)"), L.t("Unten (mm)")).map { it to JSpinner(SpinnerNumberModel(10.0, 0.0, 500.0, 1.0)) }
                    fun now() = FloatArray(4) { (f[it].second.value as Number).toFloat() }
                    var own = false
                    c.put(JPanel(GridLayout(0, 2, 12, 2)).apply { isOpaque = false; f.forEach { (n, sp) -> add(JPanel(GridLayout(0, 1)).apply { isOpaque = false; add(JLabel(n)); add(sp) }) } })
                    f.forEach { (_, sp) -> sp.addChangeListener { if (!own) pv!!.crop = now() } }
                    pv!!.crop = now()
                    pv.onCrop = { v -> own = true; f.forEachIndexed { i, (_, sp) -> sp.value = Math.round(v[i]).toDouble() }; own = false }
                    c.gap(); val pages = range()
                    c.hint(L.t("Rahmen in der Vorschau an Kanten und Ecken ziehen – oder die Ränder eintippen. Der Inhalt bleibt erhalten, nur der sichtbare Ausschnitt wird kleiner."))
                    pv.update()
                    ask(t, s, L.t("Beschneiden"), f[0].second, form) { val v = now(); val p = pages(); Job(L.t("beschnitten"), L.t("Beschneide …")) { PdfTools.crop(ctx, s.file, it, v[0], v[1], v[2], v[3], p); null } }
                }
                Tool.RESIZE -> {
                    val names = PdfTools.BASES.keys.toList()
                    val box = JComboBox(names.map { L.t(it) }.toTypedArray()).apply { selectedIndex = names.indexOf("A4"); addActionListener { pv!!.update() } }
                    c.field(L.t("Zielformat"), box)
                    c.hint(L.t("Querformat-Seiten bleiben quer. Der Inhalt wird eingepasst und zentriert.") + " " + L.t("Inhaltsverzeichnis und Links fallen dabei weg."))
                    fun size() = PdfTools.sizeOf(names[box.selectedIndex], false)
                    pv!!.make { val z = size(); { a, o -> PdfTools.resize(ctx, a, o, z, true); 0 } }
                    ask(t, s, L.t("Anpassen"), box, form) { val z = size(); Job(names[box.selectedIndex], L.t("Passe an …")) { PdfTools.resize(ctx, s.file, it, z, true); null } }
                }
                Tool.NUP -> {
                    val box = JComboBox(arrayOf("2", "4")).apply { addActionListener { pv!!.update() } }
                    fun per() = if (box.selectedIndex == 0) 2 else 4
                    c.field(L.t("Seiten pro Blatt"), box)
                    c.hint(L.t("Inhaltsverzeichnis und Links fallen dabei weg."))
                    pv!!.make { val n = per(); { a, o -> PdfTools.nUp(ctx, a, o, n); 0 } }
                    ask(t, s, L.t("Anordnen"), box, form) { val n = per(); Job(L.t("{0} pro Blatt", n), L.t("Ordne an …")) { PdfTools.nUp(ctx, s.file, it, n); null } }
                }
                Tool.NUMBERS -> {
                    var size = 10f; var align = 1; var top = false; var skip = false
                    val fmt = c.text(L.t("Format"), "{n} / {N}", L.t("{n} = Seite, {N} = Gesamt")) { pv!!.update() }
                    val start = JSpinner(SpinnerNumberModel(1, 0, 9999, 1)).apply { addChangeListener { pv!!.update() } }
                    c.field(L.t("Erste Zahl"), start)
                    c.slider("Größe", size, 6f, 36f, 1f, { "%.0f pt".format(it) }) { size = it; pv!!.update() }
                    c.pick(L.tc("Ausrichtung", "align"), listOf(L.t("Links"), L.t("Mitte"), L.t("Rechts")), align) { align = it; pv!!.update() }
                    c.pick(L.t("Ort"), listOf(L.t("Unten"), L.t("Oben")), 0) { top = it == 1; pv!!.update() }
                    c.flag(L.t("Erste Seite überspringen"), false) { skip = it; pv!!.update() }
                    val pages = range()
                    // in der Vorschau stehen nur die ersten Seiten: die Gesamtzahl vorher einsetzen
                    fun op(f: String): (File, File, Set<Int>?) -> Unit { val (z, a, o) = Triple(size, align, top); val n = start.value as Int; val k = skip; return { from, to, p -> PdfTools.pageNumbers(ctx, from, to, f, a, o, n, z, p, k) } }
                    fun text() = fmt.text.ifBlank { "{n}" }
                    pv!!.make { val f = text().replace("{N}", ((start.value as Int) + s.pages - 1).toString()); val g = op(f); val k = skip; { a, o -> g(a, o, null); if (k) 1 else 0 } }
                    ask(t, s, L.t("Einfügen"), fmt, form) { val p = pages(); val g = op(text()); Job(L.t("nummeriert"), L.t("Nummeriere …")) { g(s.file, it, p); null } }
                }
                Tool.WATERMARK -> {
                    var size = 64f; var opacity = 0.25f; var angle = 45f
                    val text = c.text(L.t("Text"), L.t("ENTWURF")) { pv!!.update() }
                    c.slider("Größe", size, 20f, 140f, 1f, { "%.0f pt".format(it) }) { size = it; pv!!.update() }
                    c.slider("Deckkraft", opacity, 0.1f, 0.8f, 0.05f, { "%.0f %%".format(it * 100) }) { opacity = it; pv!!.update() }
                    c.pick(L.tc("Ausrichtung", "align"), listOf(L.t("Diagonal"), L.t("Waagerecht")), 0) { angle = if (it == 0) 45f else 0f; pv!!.update() }
                    val pages = range()
                    fun op(): (File, File, Set<Int>?) -> Unit { val x = text.text; val (z, q, a) = Triple(size, opacity, angle); return { from, to, p -> PdfTools.watermark(ctx, from, to, x, z, q, a, p) } }
                    pv!!.make { val g = op(); { a, o -> g(a, o, null); 0 } }
                    ask(t, s, L.t("Einfügen"), text, form) {
                        require(text.text.isNotBlank()) { L.t("Bitte Text eingeben") }
                        val p = pages(); val g = op(); Job(L.t("Wasserzeichen"), L.t("Füge ein …")) { g(s.file, it, p); null }
                    }
                }
                Tool.PROTECT -> {
                    var print = true; var copy = true
                    val pw = c.text(L.t("Passwort zum Öffnen"))
                    c.flag(L.t("Drucken erlauben"), true) { print = it }; c.flag(L.t("Text kopieren erlauben"), true) { copy = it }
                    c.hint(L.t("Ohne das Passwort lässt sich die geschützte Kopie nicht öffnen – merke es dir gut, es gibt keine Wiederherstellung."))
                    ask(t, s, L.t("Schützen"), pw, form) {
                        val p = pw.text; val a = print; val b = copy
                        require(p.isNotEmpty()) { L.t("Bitte ein Passwort eingeben") }
                        Job(L.t("geschützt"), L.t("Schütze …")) { PdfTools.protect(ctx, s.file, it, p, a, b); null }
                    }
                }
                Tool.UNLOCK -> {
                    // ein offenes Dokument braucht kein Passwort mehr
                    val pw = if (s.copy) null else c.text(if (intro == null) L.t("Passwort (falls zum Öffnen nötig)") else L.t("Passwort"))
                    if (intro == null) c.hint(L.t("Entfernt Schreib-, Druck- und Kopiersperren. Ein vergessenes Öffnen-Passwort lässt sich damit nicht umgehen."))
                    ask(t, s, L.t("Entsperren"), pw ?: c, form) { val p = pw?.text.orEmpty(); Job(L.t("entsperrt"), L.t("Entsperre …")) { PdfTools.unlock(ctx, s.file, it, p); null } }
                }
                Tool.COMPRESS -> {
                    val lv = PdfTools.Level.entries; var level = lv[1]
                    val about = c.hint("")
                    c.pick(L.t("Stärke"), lv.map { L.t(it.label) }, 1) { level = lv[it]; about.text = L.t(level.hint) }
                    about.text = L.t(level.hint); c.put(about)
                    c.hint(L.t("Nur Bilder werden kleiner gerechnet; Text und Handschrift bleiben scharf."))
                    ask(t, s, L.t("Komprimieren"), c, form) { val l = level; Job(L.t("klein"), L.t("Komprimiere …")) { compress(s.file, it, l) } }
                }
                Tool.META -> meta(s, c, form)
                Tool.REPAIR -> {
                    c.hint(L.t("Schreibt die PDF neu und baut dabei eine beschädigte Struktur wieder auf. Hilft, wenn sie sich schlecht öffnen lässt."))
                    ask(t, s, L.t("Reparieren"), c, form) { Job(L.t("repariert"), L.t("Repariere …")) { PdfTools.repair(ctx, s.file, it); null } }
                }
                else -> error(t)
            }
        } finally { pv?.close() }
    }

    /** Lohnt es sich nicht, sagt eine Ausnahme warum – dann wird nichts gespeichert. */
    internal fun compress(src: File, out: File, level: PdfTools.Level): String {
        fun size(b: Long) = if (b >= 1_000_000) String.format(L.locale, "%.1f MB", b / 1e6) else "${(b / 1000).coerceAtLeast(1)} KB"
        val n = PdfTools.compress(ctx, src, out, level)
        val before = src.length(); val after = out.length()
        require(after < before * 0.97) { L.t("Kein Gewinn: {0} → {1} (die Datei enthält kaum Bilder). Nichts gespeichert.", size(before), size(after)) }
        return L.t("{0} Bilder neu gepackt: {1} → {2}", n, size(before), size(after))
    }

    private fun meta(s: Src, c: PanelColumn, form: JPanel) {
        val m = CloudDialogs.busy(win, L.t("Lese die Angaben …")) { PdfTools.readMetadata(ctx, s.file) }.getOrElse { fail(it); return }
        val f = listOf("title" to L.t("Titel"), "author" to L.t("Autor"), "subject" to L.t("Thema"), "keywords" to L.t("Stichwörter")).associate { (k, n) -> k to c.text(n, m[k].orEmpty(), if (k == "keywords") L.t("durch Komma trennen") else null) }
        val facts = listOfNotNull(m["creator"]?.let { L.t("Erstellt mit {0}", it) }, m["producer"]?.let { L.t("PDF von {0}", it) }).joinToString("  ·  ")
        if (facts.isNotEmpty()) c.hint(facts)
        val all = JCheckBox(L.t("Alle Angaben löschen")).apply { isOpaque = false; addActionListener { f.values.forEach { it.isEnabled = !isSelected } } }
        c.put(all)
        ask(Tool.META, s, L.t("Speichern …"), f.getValue("title"), form) {
            val now = f.mapValues { it.value.text.trim() }
            if (all.isSelected) Job(L.t("ohne Metadaten"), L.t("Entferne …")) { PdfTools.clearMetadata(ctx, s.file, it); null }
            else Job(L.t("Metadaten geändert"), L.t("Schreibe …")) { PdfTools.setMetadata(ctx, s.file, it, now); null }
        }
    }

    private fun forms(s: Src, c: PanelColumn, form: JPanel) {
        val fields = CloudDialogs.busy(win, L.t("Lese Felder …")) { PdfTools.formFields(ctx, s.file) }.getOrElse { fail(it); return }
        if (fields.isEmpty()) { win.tell(L.t("Diese PDF hat keine ausfüllbaren Formularfelder. Zum Ausfüllen von Hand: PDF öffnen und mit dem Text-Werkzeug hineinschreiben."), true); return }
        val values = fields.associateTo(LinkedHashMap()) { it.name to it.value }
        c.hint(if (fields.size == 1) L.t("1 Feld. Was du leer lässt, bleibt leer.") else L.t("{0} Felder. Was du leer lässt, bleibt leer.", fields.size))
        c.gap()
        val col = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS); border = BorderFactory.createEmptyBorder(2, 2, 2, 14) }
        var first: Component = c
        fun put(x: JComponent) { col.add(x.apply { alignmentX = 0f; maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height) }) }
        for (f in fields) {
            val edit: JComponent = when {
                // leerer Eintrag: nichts ausgewählt – nicht einfach die erste Möglichkeit nehmen
                f.options.isNotEmpty() -> JComboBox((listOf("") + f.options).toTypedArray()).apply { selectedIndex = f.options.indexOf(f.value) + 1; addActionListener { values[f.name] = selectedItem as String } }
                f.check -> JCheckBox(plain(f.label), f.value == "on").apply { addActionListener { values[f.name] = if (isSelected) "on" else "off" } }
                f.multi -> JTextArea(f.value, 3, 30).apply { lineWrap = true; wrapStyleWord = true; onText { values[f.name] = text } }
                else -> JTextField(f.value, 30).apply { onText { values[f.name] = text } }
            }
            if (!f.check) put(JLabel(f.label).apply { border = BorderFactory.createEmptyBorder(6, 0, 2, 0) })
            put(if (edit is JTextArea) JScrollPane(edit) else edit)
            if (first === c) first = edit
        }
        c.put(JScrollPane(col).apply { border = BorderFactory.createEmptyBorder(); verticalScrollBar.unitIncrement = 20; preferredSize = Dimension(420, minOf(col.preferredSize.height + 6, 420)) })
        c.gap()
        var flat = false
        c.flag(L.t("Danach fest einbrennen (flatten)"), false) { flat = it }
        ask(Tool.FORMS, s, L.t("Ausgefüllt speichern"), first, form, { fields.any { values[it.name] != it.value } }) { val v = HashMap(values); val b = flat; Job(L.t("ausgefüllt"), L.t("Fülle aus …")) { PdfTools.fillForm(ctx, s.file, it, v, b); null } }
    }

    private fun today() = java.time.LocalDate.now().toString()

    private companion object {
        val PREVIEW = setOf(Tool.CROP, Tool.RESIZE, Tool.NUP, Tool.NUMBERS, Tool.WATERMARK)
        /** Zeilen des Menüs: Überschrift und Zahl der Werkzeuge, in der Reihenfolge von [Tool]. */
        const val COLS = 5
        val GROUPS = listOf(listOf("Zusammenfügen und Aufteilen" to 2, "Inhalt" to 2, "In PDF umwandeln" to 1), listOf("Seiten gestalten" to COLS), listOf("Schutz und Datei" to COLS))
    }
}

/** Kachel wie in der App: farbiges Symbol, Name darunter. Als Menü-Eintrag gehen Maus, Pfeiltasten, Enter und Esc wie in jedem Menü. */
internal class ToolTile(text: String, icon: Icon, run: () -> Unit) : JMenuItem(text, icon) {
    init {
        isOpaque = false
        addActionListener { run() }
        addMenuKeyListener(object : MenuKeyListener {
            override fun menuKeyPressed(e: MenuKeyEvent) { if (isArmed) next(e.keyCode)?.let { n -> e.menuSelectionManager.selectedPath = e.path.copyOf().also { it[it.size - 1] = n }; e.consume() } }
            override fun menuKeyReleased(e: MenuKeyEvent) {}
            override fun menuKeyTyped(e: MenuKeyEvent) {}
        })
    }
    /** Nachbar in Pfeilrichtung; null = Rand, dann gilt, was die Taste im Menü sonst tut. */
    private fun next(key: Int): ToolTile? {
        val dx = when (key) { KeyEvent.VK_LEFT -> -1; KeyEvent.VK_RIGHT -> 1; else -> 0 }; val dy = when (key) { KeyEvent.VK_UP -> -1; KeyEvent.VK_DOWN -> 1; else -> 0 }
        return parent.components.filterIsInstance<ToolTile>().filter { it.y == y && (it.x - x) * dx > 0 || (it.y - y) * dy > 0 }.minByOrNull { Math.abs(it.y - y) * 100 + Math.abs(it.x - x) }
    }
    /** Alle gleich breit, nach dem längsten Namen. */
    override fun getPreferredSize() = Dimension((parent?.components.orEmpty().filterIsInstance<ToolTile>() + this).maxOf { getFontMetrics(font).stringWidth(it.text) } + 24, 80)
    override fun paintComponent(g0: Graphics) {
        val g = (g0.create() as Graphics2D).smooth()
        val r = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, 12f, 12f)
        g.color = if (isArmed) Theme.RAISED else Theme.TILE; g.fill(r); g.color = if (isArmed) Theme.ACCENT else Theme.LINE; g.draw(r)
        icon.paintIcon(this, g, (width - icon.iconWidth) / 2, 12)
        g.font = font; g.color = if (isArmed) Theme.TEXT else Theme.TEXT2
        g.drawString(text, (width - g.fontMetrics.stringWidth(text)) / 2, height - 14)
        g.dispose()
    }
}

// -------------------------------------------------------------------- Bausteine der Dialoge

/** Spalten nebeneinander, oben bündig. */
private fun row(vararg c: JComponent) = JPanel().apply { layout = BoxLayout(this, BoxLayout.X_AXIS); isOpaque = false; c.forEach { add(it) } }

private fun JTextComponent.onText(run: () -> Unit) = document.addDocumentListener(object : DocumentListener {
    override fun insertUpdate(e: DocumentEvent?) = run(); override fun removeUpdate(e: DocumentEvent?) = run(); override fun changedUpdate(e: DocumentEvent?) = run()
})

private fun PanelColumn.gap() { add(Box.createVerticalStrut(8)) }
private fun PanelColumn.field(label: String, c: JComponent) { put(JLabel(label)); put(c); gap() }
private fun PanelColumn.text(label: String, value: String = "", tip: String? = null, change: () -> Unit = {}) =
    JTextField(value, 26).also { f -> tip?.let { f.putClientProperty("JTextField.placeholderText", it); f.toolTipText = it }; field(label, f); f.onText(change) }

/** Auswahl nebeneinander (wie „segmented“ der App). */
private fun PanelColumn.pick(label: String, items: List<String>, cur: Int, set: (Int) -> Unit) {
    val box = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false }
    fun show(i: Int) { box.removeAll(); box.add(Segmented(items, i) { n -> show(n); set(n); box.components.firstOrNull()?.requestFocusInWindow() }); box.revalidate(); box.repaint() }
    show(cur); field(label, box)
}
private fun PanelColumn.flag(label: String, on: Boolean, set: (Boolean) -> Unit) = put(JCheckBox(label, on).apply { isOpaque = false; addActionListener { set(isSelected) } })
private fun PanelColumn.hint(t: String) = hintText(t).also { if (t.isNotEmpty()) put(it) }

/** Dateien in einer Reihenfolge, die man ändern kann. */
private class Order(first: List<Pair<File, String>>, private val more: () -> List<Pair<File, String>>) : JPanel(java.awt.BorderLayout(8, 0)) {
    private val model = DefaultListModel<Pair<File, String>>().apply { first.forEach(::addElement) }
    val list = JList(model).apply {
        cellRenderer = object : javax.swing.DefaultListCellRenderer() {
            override fun getListCellRendererComponent(l: JList<*>?, v: Any?, i: Int, sel: Boolean, foc: Boolean): Component =
                super.getListCellRendererComponent(l, "${i + 1}.  ${(v as Pair<*, *>).second}", i, sel, foc)
        }
        selectedIndex = 0
    }
    val files get() = model.elements().toList().map { it.first }
    val names get() = model.elements().toList().map { it.second }
    init {
        isOpaque = false
        fun btn(t: String, run: () -> Unit) = JButton(t).apply { addActionListener { run() } }
        fun move(by: Int) { val i = list.selectedIndex; val to = i + by; if (i < 0 || to !in 0 until model.size) return; model.add(to, model.remove(i)); list.selectedIndex = to; list.ensureIndexIsVisible(to) }
        add(JScrollPane(list).apply { preferredSize = Dimension(330, 190) }, java.awt.BorderLayout.CENTER)
        add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            isOpaque = false
            add(JPanel(GridLayout(0, 1, 0, 6)).apply {
                isOpaque = false
                add(btn(L.t("Hinzufügen …")) { more().forEach(model::addElement); if (list.selectedIndex < 0) list.selectedIndex = 0 })
                add(btn(L.t("Nach oben")) { move(-1) }); add(btn(L.t("Nach unten")) { move(1) })
                add(btn(L.t("Entfernen")) { val i = list.selectedIndex; if (i >= 0) { model.remove(i); list.selectedIndex = minOf(i, model.size - 1) } })
            })
        }, java.awt.BorderLayout.EAST)
    }
}

/**
 * Vorschau: das echte Werkzeug auf den ersten Seiten, im Hintergrund – was man sieht, kommt auch heraus. Beim Beschneiden die erste
 * Seite mit ziehbarem Rahmen ([crop]: Ränder in mm links, oben, rechts, unten).
 */
internal class ToolPreview(private val ctx: Context, private val src: File) : JPanel(null), AutoCloseable {
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "tool-preview").apply { isDaemon = true } }
    /** Die ersten Seiten als eigene kleine PDF (nur im Hintergrund-Thread). */
    private var sample: File? = null
    private var img: BufferedImage? = null
    private var failed = false
    /** Größe der gezeigten Seite in pt. */
    private var pw = 595f; private var ph = 842f
    @Volatile private var gen = 0
    private var op: (() -> (File, File) -> Int)? = null
    private val wait = Timer(150) { run() }.apply { isRepeats = false }
    var crop: FloatArray? = null
        set(v) { field = v; repaint() }
    var onCrop: ((FloatArray) -> Unit)? = null

    init {
        isOpaque = false; preferredSize = Dimension(330, 430)
        getAccessibleContext().accessibleName = L.t("Vorschau")
        val m = object : MouseAdapter() {
            private var hit = 0   // Bits wie in crop: 1 links, 2 oben, 4 rechts, 8 unten
            override fun mouseMoved(e: MouseEvent) { cursor = Cursor.getPredefinedCursor(CURSORS[edges(e)] ?: Cursor.DEFAULT_CURSOR) }
            override fun mousePressed(e: MouseEvent) { hit = edges(e) }
            override fun mouseReleased(e: MouseEvent) { hit = 0 }
            override fun mouseDragged(e: MouseEvent) {
                val c = crop?.copyOf() ?: return; val r = page()
                if (hit == 0) return
                val x = ((e.x - r.x) / r.width * pw / MM).toFloat(); val y = ((e.y - r.y) / r.height * ph / MM).toFloat()
                val w = pw / MM; val h = ph / MM
                // mindestens 20 mm Seite übrig lassen
                if (hit and 1 != 0) c[0] = x.coerceIn(0f, maxOf(0f, w - c[2] - 20f)); if (hit and 4 != 0) c[2] = (w - x).coerceIn(0f, maxOf(0f, w - c[0] - 20f))
                if (hit and 2 != 0) c[1] = y.coerceIn(0f, maxOf(0f, h - c[3] - 20f)); if (hit and 8 != 0) c[3] = (h - y).coerceIn(0f, maxOf(0f, h - c[1] - 20f))
                crop = c; onCrop?.invoke(c)
            }
        }
        addMouseListener(m); addMouseMotionListener(m)
    }

    /** [m] liest die Einstellungen (Oberflächen-Thread) und liefert, was zu tun ist: (Eingabe, Ausgabe) → Seite, die gezeigt wird. */
    fun make(m: () -> (File, File) -> Int) { op = m; run() }
    fun update() { if (op == null) run() else wait.restart() }

    private fun run() {
        val g = ++gen; val op = op?.invoke()
        exec.execute {
            if (g != gen) return@execute
            val r = runCatching {
                val s = sample ?: File.createTempFile("preview", ".pdf", ctx.cacheDir).also { f ->
                    PdfTools.split(ctx, src, listOf((0 until minOf(4, PdfTools.pageCount(ctx, src))).toList())) { _, p -> p.copyTo(f, true) }; sample = f
                }
                if (op == null) render(s, 0) else {
                    val o = File.createTempFile("preview", ".pdf", ctx.cacheDir)
                    try { val p = op(s, o); render(o, p) } finally { o.delete() }
                }
            }
            SwingUtilities.invokeLater { if (g == gen) { failed = r.isFailure; r.onSuccess { (i, w, h) -> img = i; pw = w; ph = h }; repaint() } }
        }
    }

    private fun render(f: File, page: Int): Triple<BufferedImage, Float, Float> = PDDocument.load(f).use { d ->
        val i = page.coerceIn(0, d.numberOfPages - 1); val p = d.getPage(i); val b = p.cropBox
        val turned = p.rotation % 180 != 0; val w = if (turned) b.height else b.width; val h = if (turned) b.width else b.height
        Triple(PDFRenderer(d).renderImage(i, 1000f / maxOf(w, h, 1f), ImageType.RGB), w, h)
    }

    /** Platz der Seite in der Vorschau. */
    private fun page(): Rectangle2D.Double {
        val s = minOf((width - 12) / pw, (height - 12) / ph).toDouble()
        return Rectangle2D.Double((width - pw * s) / 2, (height - ph * s) / 2, pw * s, ph * s)
    }
    private fun frame(): Rectangle2D.Double? = crop?.let { c ->
        val r = page(); val s = r.width / pw * MM
        Rectangle2D.Double(r.x + c[0] * s, r.y + c[1] * s, maxOf(0.0, r.width - (c[0] + c[2]) * s), maxOf(0.0, r.height - (c[1] + c[3]) * s))
    }
    private fun edges(e: MouseEvent): Int {
        val f = frame() ?: return 0
        if (img == null || e.x < f.minX - 9 || e.x > f.maxX + 9 || e.y < f.minY - 9 || e.y > f.maxY + 9) return 0
        val x = if (Math.abs(e.x - f.minX) < 9) 1 else if (Math.abs(e.x - f.maxX) < 9) 4 else 0
        return x or if (Math.abs(e.y - f.minY) < 9) 2 else if (Math.abs(e.y - f.maxY) < 9) 8 else 0
    }

    override fun paintComponent(g0: Graphics) {
        val g = (g0.create() as Graphics2D).smooth()
        g.color = Theme.DESK; g.fillRoundRect(0, 0, width, height, 12, 12)
        val i = img; val r = page()
        if (i == null || failed) {
            val t = if (failed) L.t("Keine Vorschau möglich") else L.t("Vorschau lädt …")
            g.color = Theme.MUTED; g.drawString(t, (width - g.fontMetrics.stringWidth(t)) / 2, height / 2); g.dispose(); return
        }
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.drawImage(i, r.x.toInt(), r.y.toInt(), r.width.toInt(), r.height.toInt(), null)
        g.color = Theme.LINE_STRONG; g.drawRect(r.x.toInt(), r.y.toInt(), r.width.toInt(), r.height.toInt())
        frame()?.let { f ->
            g.color = Color(0, 0, 0, 110); g.fill(java.awt.geom.Area(r).apply { subtract(java.awt.geom.Area(f)) })
            g.color = Theme.ACCENT; g.stroke = BasicStroke(2f); g.draw(f)
            for (x in listOf(f.minX, f.maxX)) for (y in listOf(f.minY, f.maxY)) g.fill(Ellipse2D.Double(x - 5, y - 5, 10.0, 10.0))
        }
        g.dispose()
    }

    override fun close() { wait.stop(); gen++; exec.execute { sample?.delete() }; exec.shutdown() }

    private companion object {
        val CURSORS = mapOf(1 to Cursor.W_RESIZE_CURSOR, 4 to Cursor.E_RESIZE_CURSOR, 2 to Cursor.N_RESIZE_CURSOR, 8 to Cursor.S_RESIZE_CURSOR,
            3 to Cursor.NW_RESIZE_CURSOR, 6 to Cursor.NE_RESIZE_CURSOR, 9 to Cursor.SW_RESIZE_CURSOR, 12 to Cursor.SE_RESIZE_CURSOR)
    }
}
