package de.belm.pdfcanvas

import android.app.Activity
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import java.io.File
import java.util.concurrent.Executor
import java.util.Locale

/** Werkzeuge, die eine PDF in eine neue PDF umwandeln (Ergebnis kommt als eigenes Dokument in die Bibliothek). */
internal enum class PdfTool(val label: String, val short: String, val hint: String, val icon: Int) {
    PROTECT("PDF schützen", "Schützen", "Mit Passwort sperren", R.drawable.ic_c_protect),
    UNLOCK("Passwortschutz entfernen", "Entsperren", "Sperre aufheben", R.drawable.ic_c_unlock),
    CROP("PDF beschneiden", "Beschneiden", "Ränder abschneiden", R.drawable.ic_c_crop),
    WATERMARK("Wasserzeichen einfügen", "Wasserzeichen", "Text quer über jede Seite", R.drawable.ic_c_watermark),
    NUMBERS("Seitenzahlen einfügen", "Seitenzahlen", "Oben oder unten", R.drawable.ic_c_numbers),
    NUP("Seiten pro Blatt", "Pro Blatt", "2 oder 4 Seiten auf ein Blatt", R.drawable.ic_c_nup),
    RESIZE("PDF-Seitengröße ändern", "Seitengröße", "A4, A5, Letter …", R.drawable.ic_c_resize),
    META_CLEAR("Metadaten bearbeiten", "Metadaten", "Titel, Autor … ändern oder löschen", R.drawable.ic_c_meta),
    REPAIR("PDF reparieren", "Reparieren", "Neu aufbauen", R.drawable.ic_c_repair),
    FORMS("Formular ausfüllen", "Formular", "Felder der PDF ausfüllen", R.drawable.ic_c_forms),
    FLATTEN("PDF flatten", "Flatten", "Anmerkungen und Formulare fest einbrennen", R.drawable.ic_c_flatten),
}

/**
 * Gemeinsame Oberfläche für die PDF-Werkzeuge: Optionen abfragen, im Hintergrund umwandeln, Ergebnis in die Bibliothek legen.
 * Bibliothek und Editor benutzen dasselbe; [deleteSrc]: Quelldatei danach löschen (Zwischenkopie).
 */
internal class PdfToolsUi(
    private val act: Activity,
    private val ui: PopupUi,
    private val store: Store,
    private val bg: Executor,
    private val toast: (String) -> Unit,
    private val onDone: () -> Unit,
    /** Datei an einen Ort nach Wahl speichern (Dateiauswahl); die Datei gehört danach dem Aufrufer (löschen). */
    private val saveAs: (suggestedName: String, file: File) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val d = ui.d

    private fun num(s: String, def: Float) = s.trim().replace(',', '.').toFloatOrNull() ?: def

    /** Datei als eigenes Dokument in die Bibliothek aufnehmen. Gibt den Namen zurück. */
    fun addResult(base: String, file: File): String {
        val clean = base.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").removeSuffix(".pdf")
        val sha = store.importFile(file)
        val taken = store.recents().filter { it.sha != sha }.map { it.name.lowercase() }.toSet()
        var name = "$clean.pdf"
        var i = 2
        while (name.lowercase() in taken) name = "$clean (${i++}).pdf"
        store.touchRecent("local:$name", name, sha)
        return name
    }

    /** Gewählte PDF, kopiert in den Zwischenspeicher; [pages] -1: nicht gezählt. */
    class Picked(val file: File, val pages: Int, val name: String)

    /**
     * Gewählte PDFs in den Zwischenspeicher holen, dann [then] (dem die Dateien ab da gehören). Was sich nicht lesen lässt, wird genannt und
     * weggelassen – außer bei [count] = false (Entsperren, Reparieren). Liegen in PDF Canvas Notizen, die in einer Datei fehlen, wird gefragt,
     * ob sie mitsollen: sonst fehlten sie still im Ergebnis.
     */
    fun pick(uris: List<Uri>, count: Boolean = true, then: (List<Picked>) -> Unit) {
        val got = ArrayList<Picked>(); val more = LinkedHashMap<Picked, PdfTools.Notes>(); val bad = ArrayList<String>()
        fun drop() = got.forEach { it.file.delete() }
        fun work(text: String, job: () -> Unit, after: () -> Unit) {
            val pd = ui.busy(text)
            bg.execute {
                val r = runCatching(job)
                main.post {
                    if (act.isDestroyed) { drop(); return@post }
                    pd.dismiss()
                    r.onSuccess { after() }.onFailure { drop(); toast(PdfTools.problem(it)) }
                }
            }
        }
        work(L.t("Lese …"), {
            for (u in uris) {
                val name = store.displayName(u).removeSuffix(".pdf"); val f = File.createTempFile("pick", ".pdf", act.cacheDir)
                try {
                    act.contentResolver.openInputStream(u).use { inp -> f.outputStream().use { o -> requireNotNull(inp) { L.t("Datei nicht lesbar") }.copyTo(o) } }
                    val p = Picked(f, if (count) PdfTools.pageCount(act, f) else -1, name)
                    PdfTools.missingNotes(act, store, f)?.let { more[p] = it }
                    got += p
                } catch (e: Exception) { f.delete(); bad += PdfTools.named(name, e).message!! }
            }
        }) {
            if (bad.isNotEmpty()) toast(bad.joinToString("\n"))
            if (got.isEmpty()) return@work
            if (more.isEmpty()) { then(got); return@work }
            var take: Boolean? = null
            ui.dialog(L.t("Notizen mitnehmen?")) { c, close ->
                ui.hint(c, L.t("In PDF Canvas liegen Notizen, die in der Datei fehlen:") + "\n" + more.keys.map { it.name }.distinct().joinToString("\n") +
                    if (more.values.any { it.drops }) "\n\n" + L.t("Was ein anderes Programm in der Datei geändert hat, fehlt dann darin.") else "")
                ui.buttonRow(c, L.t("Nur die Datei"), { take = false; close() }, L.t("Mitnehmen")) { take = true; close() }
            }.apply {
                setCanceledOnTouchOutside(false)
                setOnDismissListener {
                    when (take) {
                        null -> drop()
                        false -> then(got)
                        true -> { var miss = 0; work(L.t("Lese …"), { for ((p, n) in more) { miss += EntryFiles.burn(act, store, n, p.file); got[got.indexOf(p)] = Picked(p.file, n.doc.layout.size, p.name) } }) {
                            EntryFiles.missing(miss)?.let(toast); then(got)
                        } }
                    }
                }
            }
        }
    }

    /** Ausführen im Hintergrund: [op] schreibt in die Ausgabedatei; [done] nur, wenn es geklappt hat. */
    private fun execute(src: File, deleteSrc: Boolean, resultName: String, busy: String, tool: PdfTool, op: (File) -> Unit, done: () -> Unit) {
        val pd = ui.busy(busy)
        // Geschützte PDF: die App kann sie selbst nicht mehr öffnen (kein Passwortdialog) – darum nicht in die Bibliothek,
        // sondern per „Speichern unter“ dorthin, wo man sie braucht
        val external = tool == PdfTool.PROTECT
        bg.execute {
            val out = File.createTempFile(if (external) "pages-" else "tool", ".pdf", act.cacheDir)
            val r = runCatching { op(out); if (external) "$resultName.pdf" else addResult(resultName, out) }
            if (!external || r.isFailure) out.delete()
            if (deleteSrc && r.isSuccess) src.delete()
            main.post {
                if (act.isDestroyed) { if (external) out.delete(); if (deleteSrc) src.delete(); return@post }
                pd.dismiss()
                r.onSuccess { name ->
                    done()
                    if (external) saveAs(name, out)
                    else { toast(L.t("Fertig: „{0}“ liegt in der Bibliothek", name.removeSuffix(".pdf"))); onDone() }
                }.onFailure { toast(friendly(it, tool)) }
            }
        }
    }

    private fun friendly(t: Throwable, tool: PdfTool) = PdfTools.problem(t, unlock = tool == PdfTool.UNLOCK)

    fun run(tool: PdfTool, src: File, name: String, deleteSrc: Boolean) {
        val ctx = act.applicationContext
        fun pages(text: String) = if (text.isBlank()) null else PdfTools.pageSet(text, PdfTools.pageCount(ctx, src))
        var done = false
        /** Eingaben, um die es schade wäre (ausgefülltes Formular). */
        var filled = { false }
        // Seiten-Werkzeuge mit Vorschau: breiter Dialog, links die Seite, rechts die Einstellungen
        // (schmaler Bildschirm: Vorschau oben)
        val withPreview = tool in setOf(PdfTool.CROP, PdfTool.WATERMARK, PdfTool.NUMBERS, PdfTool.NUP, PdfTool.RESIZE)
        val sw = act.resources.displayMetrics.widthPixels / d
        val side = withPreview && sw >= 700f
        val dlg = ui.dialog(L.t(tool.label), sub = name, width = if (side) 700 else 400) { card, close ->
            // der Dialog bleibt, bis es geklappt hat: nach einem Fehler sind die Eingaben noch da
            fun go(suffix: String, busy: String, op: (File) -> Unit) = execute(src, deleteSrc, "$name ($suffix)", busy, tool, op) { done = true; close() }
            val pv: ToolPreview? = if (withPreview) ToolPreview(act, src) else null
            val c: LinearLayout = if (pv == null) card else LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            if (pv != null) {
                if (side) {
                    val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
                    row.addView(pv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { topMargin = (8 * d).toInt() })
                    row.addView(c, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f).apply { marginStart = (16 * d).toInt() })
                    card.addView(row)
                } else {
                    card.addView(pv, LinearLayout.LayoutParams(-1, (240 * d).toInt()))
                    card.addView(c)
                }
            }
            when (tool) {
                PdfTool.PROTECT -> {
                    val pw = ui.field(c, L.t("Passwort zum Öffnen"), "", L.t("mindestens 1 Zeichen"))
                    var print = true; var copy = true
                    ui.switchRow(c, L.t("Drucken erlauben"), null, true) { print = it }
                    ui.switchRow(c, L.t("Text kopieren erlauben"), null, true) { copy = it }
                    ui.hint(c, L.t("Du wählst gleich, wo die geschützte Kopie gespeichert wird. Ohne das Passwort lässt sie sich nicht öffnen – merke es dir gut, es gibt keine Wiederherstellung. Diese App öffnet geschützte PDFs nicht; zum Bearbeiten erst „Entsperren“."))
                    ui.button(c, L.t("Schützen"), primary = true) {
                        val p = pw.text.toString()
                        if (p.isEmpty()) { toast(L.t("Bitte ein Passwort eingeben")); return@button }
                        go(L.t("geschützt"), L.t("Schütze …")) { PdfTools.protect(ctx, src, it, p, print, copy) }
                    }
                }
                PdfTool.UNLOCK -> {
                    val pw = ui.field(c, L.t("Passwort (falls zum Öffnen nötig)"), "", L.t("leer lassen, wenn keins"))
                    ui.hint(c, L.t("Entfernt Schreib-, Druck- und Kopiersperren. Ein vergessenes Öffnen-Passwort lässt sich damit nicht umgehen."))
                    ui.button(c, L.t("Entsperren"), primary = true) { go(L.t("entsperrt"), L.t("Entsperre …")) { PdfTools.unlock(ctx, src, it, pw.text.toString()) } }
                }
                PdfTool.CROP -> {
                    val type = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    // zwei Spalten: Links | Rechts, Oben | Unten
                    fun pair(): Pair<LinearLayout, LinearLayout> {
                        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
                        val a = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                        val b = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                        row.addView(a, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = (8 * d).toInt() })
                        row.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
                        c.addView(row); return a to b
                    }
                    val (c1, c2) = pair()
                    val l = ui.field(c1, L.t("Links (mm)"), "10", type = type)
                    val r = ui.field(c2, L.t("Rechts (mm)"), "10", type = type)
                    val (c3, c4) = pair()
                    val t = ui.field(c3, L.t("Oben (mm)"), "10", type = type)
                    val b = ui.field(c4, L.t("Unten (mm)"), "10", type = type)
                    val fields = listOf(l, t, r, b)
                    var syncing = false
                    fun fromFields() = FloatArray(4) { num(fields[it].text.toString(), 0f).coerceAtLeast(0f) }
                    pv?.crop = fromFields()
                    // Rahmen gezogen → Zahlen; Zahlen getippt → Rahmen
                    pv?.onCropChange = { v ->
                        syncing = true
                        fields.forEachIndexed { i, f -> f.setText("%.0f".format(v[i])) }
                        syncing = false
                    }
                    for (f in fields) f.addTextChangedListener(object : android.text.TextWatcher {
                        override fun afterTextChanged(e: android.text.Editable?) { if (!syncing) pv?.crop = fromFields() }
                        override fun beforeTextChanged(a: CharSequence?, b0: Int, b1: Int, b2: Int) {}
                        override fun onTextChanged(a: CharSequence?, b0: Int, b1: Int, b2: Int) {}
                    })
                    val range = ui.field(c, L.t("Seiten (leer = alle)"), "", L.t("z. B. 1-3, 5"), type = InputType.TYPE_CLASS_PHONE)
                    ui.hint(c, L.t("Rahmen in der Vorschau an Kanten und Ecken ziehen – oder die Ränder eintippen. Der Inhalt bleibt erhalten, nur der sichtbare Ausschnitt wird kleiner."))
                    ui.button(c, L.t("Beschneiden"), primary = true) {
                        val v = fromFields()
                        val rt = range.text.toString()
                        go(L.t("beschnitten"), L.t("Beschneide …")) { PdfTools.crop(ctx, src, it, v[0], v[1], v[2], v[3], pages(rt)) }
                    }
                }
                PdfTool.WATERMARK -> {
                    val text = ui.field(c, L.t("Text"), L.t("ENTWURF"))
                    var size = 64f; var opacity = 0.25f; var angle = 45f
                    fun upd() { pv?.apply { watermark = text.text.toString(); wmSize = size; wmOpacity = opacity; wmAngle = angle; invalidate() } }
                    text.addTextChangedListener(object : android.text.TextWatcher {
                        override fun afterTextChanged(e: android.text.Editable?) = upd()
                        override fun beforeTextChanged(a: CharSequence?, b0: Int, b1: Int, b2: Int) {}
                        override fun onTextChanged(a: CharSequence?, b0: Int, b1: Int, b2: Int) {}
                    })
                    ui.slider(c, L.t("Größe"), 20f, 140f, size, false, { "${it.toInt()} pt" }) { size = it; upd() }
                    ui.slider(c, L.t("Deckkraft"), 0.1f, 0.8f, opacity, false, { "${(it * 100).toInt()} %" }) { opacity = it; upd() }
                    ui.label(c, L.tc("Ausrichtung", "align"))
                    ui.segmented(c, listOf(L.t("Diagonal"), L.t("Waagerecht")), 0) { angle = if (it == 0) 45f else 0f; upd() }
                    val range = ui.field(c, L.t("Seiten (leer = alle)"), "", L.t("z. B. 1-3, 5"), type = InputType.TYPE_CLASS_PHONE)
                    upd()
                    ui.button(c, L.t("Einfügen"), primary = true) {
                        val tx = text.text.toString()
                        if (tx.isBlank()) { toast(L.t("Bitte Text eingeben")); return@button }
                        val rt = range.text.toString()
                        go(L.t("Wasserzeichen"), L.t("Füge ein …")) { PdfTools.watermark(ctx, src, it, tx, size, opacity, angle, pages(rt)) }
                    }
                }
                PdfTool.NUMBERS -> {
                    val fmt = ui.field(c, L.t("Format"), "{n} / {N}", L.t("{n} = Seite, {N} = Gesamt"))
                    val start = ui.field(c, L.t("Erste Zahl"), "1", type = InputType.TYPE_CLASS_NUMBER)
                    var nsize = 10f
                    var align = 1; var top = false; var skip = false
                    fun upd() {
                        val st = start.text.toString().toIntOrNull() ?: 1
                        val total = pv?.pageCount ?: 1
                        pv?.apply {
                            number = if (skip) null else fmt.text.toString().ifBlank { "{n}" }.replace("{n}", st.toString()).replace("{N}", (st + total - 1).toString())
                            numSize = nsize; numAlign = align; numTop = top; invalidate()
                        }
                    }
                    val watcher = object : android.text.TextWatcher {
                        override fun afterTextChanged(e: android.text.Editable?) = upd()
                        override fun beforeTextChanged(a: CharSequence?, b0: Int, b1: Int, b2: Int) {}
                        override fun onTextChanged(a: CharSequence?, b0: Int, b1: Int, b2: Int) {}
                    }
                    fmt.addTextChangedListener(watcher); start.addTextChangedListener(watcher)
                    ui.slider(c, L.t("Schriftgröße"), 6f, 36f, nsize, false, { "${it.toInt()} pt" }) { nsize = it; upd() }
                    ui.label(c, L.tc("Ausrichtung", "align"))
                    ui.segmented(c, listOf(L.t("Links"), L.t("Mitte"), L.t("Rechts")), align) { align = it; upd() }
                    ui.label(c, L.t("Ort"))
                    ui.segmented(c, listOf(L.t("Unten"), L.t("Oben")), 0) { top = it == 1; upd() }
                    ui.switchRow(c, L.t("Erste Seite überspringen"), L.t("Für ein Deckblatt"), false) { skip = it; upd() }
                    val range = ui.field(c, L.t("Seiten (leer = alle)"), "", L.t("z. B. 2-10"), type = InputType.TYPE_CLASS_PHONE)
                    upd(); pv?.postDelayed({ upd() }, 600) // Seitenzahl {N} erst nach dem Lesen der PDF bekannt
                    ui.button(c, L.t("Einfügen"), primary = true) {
                        val f = fmt.text.toString().ifBlank { "{n}" }
                        val rt = range.text.toString()
                        go(L.t("nummeriert"), L.t("Nummeriere …")) { PdfTools.pageNumbers(ctx, src, it, f, align, top, start.text.toString().toIntOrNull() ?: 1, size = nsize, only = pages(rt), skipFirst = skip) }
                    }
                }
                PdfTool.NUP -> {
                    var per = 2
                    pv?.nUp = 2
                    ui.label(c, L.t("Seiten pro Blatt"))
                    ui.segmented(c, listOf("2", "4"), 0) { per = if (it == 0) 2 else 4; pv?.apply { nUp = per; invalidate() } }
                    ui.hint(c, L.t("Inhaltsverzeichnis und Links fallen dabei weg."))
                    ui.button(c, L.t("Anordnen"), primary = true) { go(L.t("{0} pro Blatt", per), L.t("Ordne an …")) { PdfTools.nUp(ctx, src, it, per) } }
                }
                PdfTool.RESIZE -> {
                    var pick: () -> Pair<String?, Boolean> = { "A4" to false }
                    fun upd() { val (fn, _) = pick(); val sz = PdfMaker.sizeOf(fn ?: "A4", false); pv?.apply { target = android.util.SizeF(sz.width, sz.height); invalidate() } }
                    ui.label(c, L.t("Zielformat"))
                    pick = ui.sizePicker(c, "A4", false, withSame = false)
                    upd()
                    // Auswahl antippen: Vorschau folgt (Formate sind Kacheln im Picker)
                    c.viewTreeObserver.addOnGlobalLayoutListener { upd() }
                    ui.hint(c, L.t("Querformat-Seiten bleiben quer. Der Inhalt wird eingepasst und zentriert.") + " " + L.t("Inhaltsverzeichnis und Links fallen dabei weg."))
                    ui.button(c, L.t("Anpassen"), primary = true) {
                        val (fmtName, _) = pick()
                        val sz = PdfMaker.sizeOf(fmtName ?: "A4", false)
                        go(fmtName ?: "A4", L.t("Passe an …")) { PdfTools.resize(ctx, src, it, sz, true) }
                    }
                }
                PdfTool.META_CLEAR -> {
                    // aktuelle Angaben lesen (im Hintergrund) und zum Ändern vorbelegen
                    val title = ui.field(c, L.t("Titel"), "")
                    val author = ui.field(c, L.t("Autor"), "")
                    val subject = ui.field(c, L.t("Thema"), "")
                    val keywords = ui.field(c, L.t("Stichwörter"), "", L.t("durch Komma trennen"))
                    val facts = ui.hint(c, L.t("Lese die Angaben …"))
                    var metaLoaded = false
                    bg.execute {
                        val m = runCatching { PdfTools.readMetadata(ctx, src) }.getOrDefault(emptyMap())
                        main.post {
                            // schon getippt? dann die Eingabe des Nutzers stehen lassen
                            if (title.text.isNullOrEmpty()) title.setText(m["title"].orEmpty())
                            if (author.text.isNullOrEmpty()) author.setText(m["author"].orEmpty())
                            if (subject.text.isNullOrEmpty()) subject.setText(m["subject"].orEmpty())
                            if (keywords.text.isNullOrEmpty()) keywords.setText(m["keywords"].orEmpty())
                            metaLoaded = true
                            facts.text = listOfNotNull(m["creator"]?.takeIf { it.isNotBlank() }?.let { L.t("Erstellt mit {0}", it) },
                                m["producer"]?.takeIf { it.isNotBlank() }?.let { L.t("PDF von {0}", it) }).joinToString("  ·  ").ifEmpty { L.t("Keine weiteren Angaben") }
                        }
                    }
                    ui.button(c, L.t("Speichern"), primary = true) {
                        // noch nicht gelesen: die leeren Felder würden sonst Titel/Autor/… löschen
                        if (!metaLoaded) { toast(L.t("Die Angaben werden noch gelesen – gleich nochmal")); return@button }
                        val now = mapOf("title" to title.text.toString().trim(), "author" to author.text.toString().trim(),
                            "subject" to subject.text.toString().trim(), "keywords" to keywords.text.toString().trim())
                        go(L.t("Metadaten geändert"), L.t("Schreibe …")) { PdfTools.setMetadata(ctx, src, it, now) }
                    }
                    ui.button(c, L.t("Alle löschen")) { go(L.t("ohne Metadaten"), L.t("Entferne …")) { PdfTools.clearMetadata(ctx, src, it) } }
                }
                PdfTool.REPAIR -> {
                    ui.hint(c, L.t("Schreibt die PDF neu und baut dabei eine beschädigte Struktur wieder auf. Hilft, wenn sie sich schlecht öffnen lässt."))
                    ui.button(c, L.t("Reparieren"), primary = true) { go(L.t("repariert"), L.t("Repariere …")) { PdfTools.repair(ctx, src, it) } }
                }
                PdfTool.FLATTEN -> {
                    ui.hint(c, L.t("Brennt Anmerkungen (Markierungen, Notizen, Stempel) und ausgefüllte Formularfelder fest in die Seiten ein. Danach lassen sie sich nicht mehr ändern – gut zum Abgeben oder Drucken."))
                    var forms = true; var annots = true
                    ui.switchRow(c, L.t("Formularfelder"), null, true) { forms = it }
                    ui.switchRow(c, L.t("Anmerkungen"), null, true) { annots = it }
                    ui.button(c, L.t("Flatten"), primary = true) { go(L.t("flatten"), L.t("Brenne ein …")) { PdfTools.flatten(ctx, src, it, forms, annots) } }
                }
                PdfTool.FORMS -> {
                    // Felder lesen lädt die ganze PDF – im Hintergrund, der Dialog füllt sich, sobald sie da sind
                    val wait = ui.hint(c, L.t("Lese Felder …"))
                    bg.execute {
                        val found = runCatching { PdfTools.formFields(ctx, src) }
                        main.post {
                            if (act.isDestroyed) return@post
                            c.removeView(wait)
                    val fields = found.getOrNull()
                    if (fields == null) {
                        // nicht als „keine Felder“ ausgeben, wenn die PDF sich z. B. nicht lesen ließ
                        ui.hint(c, friendly(found.exceptionOrNull()!!, tool))
                        ui.button(c, L.t("Schließen")) { close() }
                    } else if (fields.isEmpty()) {
                        ui.hint(c, L.t("Diese PDF hat keine ausfüllbaren Formularfelder. Zum Ausfüllen von Hand: PDF öffnen und mit dem Text-Werkzeug hineinschreiben."))
                        ui.button(c, L.t("Schließen")) { close() }
                    } else {
                        val values = LinkedHashMap<String, String>()
                        ui.hint(c, if (fields.size == 1) L.t("1 Feld. Was du leer lässt, bleibt leer.") else L.t("{0} Felder. Was du leer lässt, bleibt leer.", fields.size))
                        filled = { fields.any { values[it.name] != it.value } }
                        for (f in fields) {
                            values[f.name] = f.value
                            when {
                                f.options.isNotEmpty() -> {
                                    ui.label(c, f.label)
                                    // -1 = nichts ausgewählt (z. B. Optionsfeld ohne Auswahl) – nicht einfach die erste Möglichkeit markieren
                                    ui.choice(c, f.options, f.options.indexOf(f.value), perRow = 3) { i -> values[f.name] = f.options[i] }
                                }
                                f.check -> ui.switchRow(c, f.label, null, f.value == "on") { on -> values[f.name] = if (on) "on" else "off" }
                                else -> {
                                    val e = ui.field(c, f.label, f.value)
                                    // mehrzeiliges Feld: Enter macht einen Absatz (Text neu setzen: einzeilig kürzt Android Langes)
                                    if (f.multi) { e.isSingleLine = false; e.setText(f.value); e.minLines = 3; e.layoutParams.height = -2; ui.styleInput(e) }
                                    e.addTextChangedListener(object : android.text.TextWatcher {
                                        override fun afterTextChanged(s: android.text.Editable?) { values[f.name] = s?.toString().orEmpty() }
                                        override fun beforeTextChanged(a: CharSequence?, b0: Int, b1: Int, b2: Int) {}
                                        override fun onTextChanged(a: CharSequence?, b0: Int, b1: Int, b2: Int) {}
                                    })
                                }
                            }
                        }
                        var flat = false
                        ui.switchRow(c, L.t("Danach fest einbrennen (flatten)"), L.t("Felder sind dann nicht mehr änderbar"), false) { flat = it }
                        ui.button(c, L.t("Ausgefüllt speichern"), primary = true) {
                            val v = HashMap(values)
                            go(L.t("ausgefüllt"), L.t("Fülle aus …")) { PdfTools.fillForm(ctx, src, it, v, flat) }
                        }
                    }
                        }
                    }
                }
            }
        }
        // danebengetippt zählt nicht
        dlg.setCanceledOnTouchOutside(false)
        dlg.setOnDismissListener {
            fun end() { if (deleteSrc) src.delete() }
            if (done || !filled()) { end(); return@setOnDismissListener }
            var drop = false
            ui.confirm(L.t("Eingaben verwerfen?"), L.t("Noch nirgends gespeichert."), L.t("Verwerfen"), no = L.t("Zurück"), danger = true) { drop = true; end() }
                .setOnDismissListener { if (!drop) dlg.show() }
        }
    }
}

/** Gemeinsame Gruppen für beide Menüs: Seiten-Werkzeuge und Schutz & Datei. */
internal val PAGE_TOOLS = listOf(PdfTool.CROP, PdfTool.RESIZE, PdfTool.NUP, PdfTool.NUMBERS, PdfTool.WATERMARK)
internal val FILE_TOOLS = listOf(PdfTool.PROTECT, PdfTool.UNLOCK, PdfTool.META_CLEAR, PdfTool.REPAIR)
/** Inhalt der PDF: Formular ausfüllen, Anmerkungen/Formulare fest einbrennen. */
internal val EDIT_TOOLS = listOf(PdfTool.FORMS, PdfTool.FLATTEN)

/** Abschnitt mit Überschrift und Kacheln (je drei in einer Reihe, Rest leer aufgefüllt). */
internal fun PopupUi.toolSection(card: LinearLayout, title: String, items: List<Triple<Int, String, () -> Unit>>) {
    label(card, title)
    for (chunk in items.chunked(3)) {
        val row = ArrayList(chunk)
        while (row.size < 3) row.add(Triple(0, "", {}))
        tiles(card, row)
        card.addView(View(card.context), LinearLayout.LayoutParams(1, (8 * d).toInt()))
    }
}
