package de.belm.pdfcanvas

import de.belm.pdfcanvas.EditorActivity.Companion.unsaved
import android.content.Intent
import android.provider.DocumentsContract
import android.widget.LinearLayout
import android.net.Uri
import android.os.Handler
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import de.belm.pdfcanvas.EditorActivity.Companion.AUTO_PDF_MS
import de.belm.pdfcanvas.EditorActivity.Companion.bumpEdits
import de.belm.pdfcanvas.EditorActivity.Companion.docEdits
import de.belm.pdfcanvas.EditorActivity.Companion.INK_TOKEN
import de.belm.pdfcanvas.EditorActivity.Companion.NC_TOKEN
import de.belm.pdfcanvas.EditorActivity.Companion.NOTES_UP_MS
import de.belm.pdfcanvas.EditorActivity.Companion.PDF_TOKEN
import de.belm.pdfcanvas.EditorActivity.Companion.REQ_EXPORT
import de.belm.pdfcanvas.EditorActivity.Companion.REQ_PAGES
import de.belm.pdfcanvas.EditorActivity.Session
import java.io.File
import org.json.JSONObject

// EditorActivity: Notizen sichern, als PDF speichern (Gerät / Nextcloud), exportieren und schließen.

/** „1-3, 5, 8-“ -> Seitenindizes (0-basiert). */
internal fun EditorActivity.parseRange(s: String, n: Int): List<Int> {
    val out = sortedSetOf<Int>()
    // Trenner wie bei den PDF-Werkzeugen: auch Punkt und Schrägstrich (Zahlentastatur ohne Komma)
    val norm = s.replace(Regex("\\s*[-–]\\s*"), "-")
    for (part in norm.split(Regex("[,;./\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }) {
        val ab = part.split('-', '–')
        val a = ab[0].toIntOrNull() ?: if (ab[0].isEmpty()) 1 else continue
        val b = if (ab.size > 1) ab[1].toIntOrNull() ?: n else a
        // nur über die vorhandenen Seiten laufen (eingetippt „1-2000000000“ hinge sonst bei jedem Tastendruck)
        for (i in maxOf(1, minOf(a, b))..minOf(n, maxOf(a, b))) out.add(i - 1)
    }
    return out.toList()
}

/** Wie die Notizen in eine exportierte PDF kommen. */
internal enum class PdfVariant(val label: String, val hint: String) {
    BURNED("Eingebrannt", "Notizen fest in den Seiten – sieht überall gleich aus, nicht mehr änderbar. Gut zum Abgeben und Drucken."),
    EDITABLE("Bearbeitbar", "Notizen als Anmerkungen – in Xodo, Acrobat & Co. verschieb- und löschbar."),
    NONE("Ohne Notizen", "Nur die Seiten, ohne Handschrift, Text und Markierungen (eingefügte Seiten bleiben leer)."),
}

/** Was beim Export mitkommen kann (Chips im Export-Dialog; Schlüssel wie beim Radierer). */
internal val EXPORT_KINDS = listOf("pen" to "Handschrift", "marker" to "Textmarker", "hilite" to "Markierungen", "text" to "Text",
    "shape" to "Formen", "tape" to "Abdeckband", "image" to "Bilder")

/** Aus der Kopie [snap] weglassen, was in [omit] steht (Schlüssel aus [EXPORT_KINDS]); das Dokument selbst bleibt unberührt. */
internal fun omitKinds(snap: DocState, omit: Set<String>) {
    if (omit.isEmpty()) return
    for (pg in snap.layout.mapNotNull { snap.peek(it.id) }) {
        pg.strokes.removeAll { s -> when { s.tool == Tool.TAPE -> "tape"; s.shape != null -> "shape"; s.tool == Tool.MARKER -> "marker"; else -> "pen" } in omit }
        if ("hilite" in omit) pg.highlights.clear()
        if ("text" in omit) pg.texts.clear()
        if ("image" in omit) pg.images.clear()
    }
}

/** Annotierte Fassung in eine Temp-Datei schreiben (gleicher Weg wie Speichern). */
internal fun EditorActivity.exportTemp(sha: String, snap: DocState, pages: Set<Int>? = null, variant: PdfVariant = PdfVariant.BURNED, omit: Set<String> = emptySet()): File {
    val f = File(cacheDir, "pages-$sha.pdf")
    omitKinds(snap, omit)
    // ohne Notizen: die Kopie leeren (Seitenfolge, eingefügte und gedrehte Seiten bleiben)
    if (variant == PdfVariant.NONE) for (pg in snap.layout.mapNotNull { snap.peek(it.id) }) {
        pg.strokes.clear(); pg.texts.clear(); pg.highlights.clear(); pg.images.clear(); pg.links.clear()
        pg.marginPt = 0f; pg.marginL = 0f; pg.marginT = 0f; pg.marginB = 0f
    }
    if (variant == PdfVariant.NONE) snap.bookmarks.clear()
    val opt = PdfExporter.Options(gridInPdf, snap.paper?.copy(template = null) ?: cfg.paper, imgDir,
        embed = false, flatten = variant != PdfVariant.EDITABLE, annots = variant == PdfVariant.EDITABLE, templateDir = Templates.dir(this), onlyPages = pages,
        canvas = snap.canvas)
    PdfExporter.export(applicationContext, store.pdfFile(sha), snap, f, opt)
    val miss = opt.failedImages.get()
    if (miss > 0) main.post { toast(L.t("Achtung: {0} in der PDF (Datei nicht lesbar oder zu wenig Speicher). Die Notizen in der App sind vollständig.", if (miss == 1) L.t("1 Bild fehlt") else L.t("{0} Bilder fehlen", miss)), long = true) }
    return f
}

/** Zwei Knöpfe nebeneinander: „Teilen“ und „Speichern“ (Hauptaktion rechts). */
internal fun EditorActivity.shareOrSave(card: LinearLayout, go: (share: Boolean) -> Unit) {
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    card.addView(row)
    for ((label, share) in listOf("Teilen" to true, "Speichern" to false)) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        row.addView(box, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (share) marginEnd = (8 * ui.d).toInt() })
        ui.button(box, L.t(label), primary = !share) { go(share) }
    }
}

internal fun EditorActivity.exportPagesDialog(start: Set<Int>? = null) {
    val s = active.s ?: return
    val v = active.view
    val n = v.pageCount
    ui.dialog(L.t("PDF exportieren"), sub = if (n == 1) L.t("1 Seite") else L.t("{0} Seiten", n), width = 460) { card, close ->
        // Vorschaubilder antippen oder Bereich tippen; beides hält sich gegenseitig aktuell
        lateinit var picked: () -> List<Int>
        var variant = PdfVariant.entries.getOrElse(prefs.getInt("pdfVariant", 0)) { PdfVariant.BURNED }
        picked = buildPagePicker(this, ui, card, v, s.renderer, start ?: (0 until n).toSet(), parse = { parseRange(it, n) }, onChange = {}, beforeGrid = {
          ui.label(card, L.t("Notizen"))
          lateinit var hint: android.widget.TextView
          ui.segmented(card, PdfVariant.entries.map { L.t(it.label) }, variant.ordinal) { i ->
              variant = PdfVariant.entries[i]; prefs.edit().putInt("pdfVariant", i).apply(); hint.text = L.t(variant.hint)
          }
          hint = ui.hint(card, L.t(variant.hint))
          // einzeln abwählbar, was mitkommt (z. B. ohne Markierungen, nur die Handschrift) – gemerkt
          var omit = prefs.getString("exportOmit", "")!!.split(',').filter { it.isNotEmpty() }.toSet()
          ui.label(card, L.t("Mit dabei"))
          ui.chips(card, EXPORT_KINDS.map { L.t(it.second) }, EXPORT_KINDS.indices.filter { EXPORT_KINDS[it].first !in omit }.toSet(), perRow = 4) { i, on ->
              omit = if (on) omit - EXPORT_KINDS[i].first else omit + EXPORT_KINDS[i].first
              prefs.edit().putString("exportOmit", omit.joinToString(",")).apply()
          }
          // Knöpfe über den Vorschaubildern: bleiben immer sichtbar
          shareOrSave(card) { share ->
            val pages = picked()
            if (pages.isEmpty()) { toast(L.t("Keine Seiten gewählt")); return@shareOrSave }
            close()
            val base = s.name.removeSuffix(".pdf")
            // zusammenhängend „S3-5“, sonst „S1,5“ (S1-5 sähe nach Seite 1 bis 5 aus)
            val contiguous = pages.zipWithNext().all { (a, b) -> b == a + 1 }
            val label = if (pages.size == n) "" else " " + (if (pages.size == 1) "S${pages[0] + 1}" else if (contiguous) "S${pages.first() + 1}-${pages.last() + 1}"
                else "S" + pages.take(6).joinToString(",") { "${it + 1}" } + if (pages.size > 6) ",…" else "")
            val suffix = when {
                variant == PdfVariant.NONE -> " (ohne Notizen)"
                omit.isNotEmpty() -> " (ohne " + EXPORT_KINDS.filter { it.first in omit }.joinToString(", ") { it.second } + ")"
                else -> ""
            }
            buildThenSave(s, "$base$label$suffix.pdf", "application/pdf", if (pages.size == 1) L.t("1 Seite gespeichert") else L.t("{0} Seiten gespeichert", pages.size), share) { snap, out ->
                // nur die gewählten Seiten werden überhaupt gebaut
                exportTemp(s.sha, snap, pages.toSet(), variant, omit).let { it.copyTo(out, overwrite = true); it.delete() }
                null
            }
          }
        })
    }
}

/**
 * „Exportieren als …“: gewählte Seiten (mit allen Notizen) als Bilder (PNG/JPG/WebP, mehrere als ZIP) oder als Dokument
 * (Word, OpenDocument, Webseite, Text). Dokumente enthalten entweder den Text der PDF oder jede Seite als Bild.
 */
internal fun EditorActivity.exportAsDialog(kind: Int? = null, doc: Int? = null) {
    val s = active.s ?: return
    // aus dem Export-Menü schon gewählt (Bilder / Word …): als Vorauswahl übernehmen, umstellen geht im Dialog weiter
    prefs.edit().apply { kind?.let { putInt("exKind", it) }; doc?.let { putInt("exDoc", it) } }.apply()
    val v = active.view
    val n = v.pageCount
    ui.dialog(L.t("Exportieren als …"), sub = L.t("{0}, mit allen Notizen", if (n == 1) L.t("1 Seite") else L.t("{0} Seiten", n)), width = 460) { card, close ->
        lateinit var picked: () -> List<Int>
        var kind = prefs.getInt("exKind", 0)                       // 0 Bilder, 1 Dokument
        var imgFmt = prefs.getInt("exImg", 0).coerceIn(0, 2)       // PNG, JPG, WebP
        var docFmt = prefs.getInt("exDoc", 0).coerceIn(0, 3)       // Word, ODT, HTML, TXT
        var content = prefs.getInt("exContent", 0).coerceIn(0, 1)  // Text / Seitenbild
        val imgFormats = listOf(OutFormat.PNG, OutFormat.JPG, OutFormat.WEBP)
        val docFormats = listOf(OutFormat.DOCX, OutFormat.ODT, OutFormat.HTML, OutFormat.TXT)
        // ganzes Dokument vorgewählt (meist will man alles); einzelne Seiten per „Aktuelle“ oder Seitenzahlen
        picked = buildPagePicker(this, ui, card, v, s.renderer, (0 until n).toSet(), parse = { parseRange(it, n) }, onChange = {}, beforeGrid = {
            val opts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            lateinit var rebuild: () -> Unit
            rebuild = {
                opts.removeAllViews()
                ui.label(opts, L.t("Format"))
                ui.segmented(opts, listOf(L.t("Bilder"), L.t("Dokument")), kind) { kind = it; prefs.edit().putInt("exKind", it).apply(); rebuild() }
                if (kind == 0) {
                    ui.segmented(opts, imgFormats.map { it.label }, imgFmt) { imgFmt = it; prefs.edit().putInt("exImg", it).apply() }
                    ui.hint(opts, L.t("Mehrere Seiten kommen als ZIP-Datei mit einem Bild je Seite."))
                } else {
                    ui.segmented(opts, listOf(L.t("Word"), L.t("OpenDocument"), L.t("Webseite"), L.t("Nur Text")), docFmt) { docFmt = it; prefs.edit().putInt("exDoc", it).apply(); rebuild() }
                    if (docFormats[docFmt] != OutFormat.TXT) {
                        ui.label(opts, L.t("Inhalt"))
                        ui.segmented(opts, listOf(L.t("Text"), L.t("Seitenbild")), content) { content = it; prefs.edit().putInt("exContent", it).apply(); rebuild() }
                        ui.hint(opts, if (content == 0) L.t("Der Text der PDF zum Weiterbearbeiten. Handschrift ist kein Text und fehlt; das Layout wird vereinfacht.")
                            else L.t("Jede Seite, wie sie aussieht (samt Handschrift), als Bild im Dokument – nicht als Text bearbeitbar."))
                    } else ui.hint(opts, L.t("Nur der Text der PDF, ohne Formatierung. Handschrift ist kein Text und fehlt."))
                }
            }
            rebuild()
            card.addView(opts)
            var omit = prefs.getString("exportOmit", "")!!.split(',').filter { it.isNotEmpty() }.toSet()
            ui.label(card, L.t("Mit dabei"))
            ui.chips(card, EXPORT_KINDS.map { L.t(it.second) }, EXPORT_KINDS.indices.filter { EXPORT_KINDS[it].first !in omit }.toSet(), perRow = 4) { i, on ->
                omit = if (on) omit - EXPORT_KINDS[i].first else omit + EXPORT_KINDS[i].first
                prefs.edit().putString("exportOmit", omit.joinToString(",")).apply()
            }
            shareOrSave(card) { share ->
                val pages = picked()
                if (pages.isEmpty()) { toast(L.t("Keine Seiten gewählt")); return@shareOrSave }
                val fmt = if (kind == 0) imgFormats[imgFmt] else docFormats[docFmt]
                val asImages = kind == 1 && content == 1 && fmt != OutFormat.TXT
                close()
                val base = s.name.removeSuffix(".pdf")
                val contiguous = pages.zipWithNext().all { (a, b) -> b == a + 1 }
                val label = if (pages.size == n) "" else if (pages.size == 1) " S${pages[0] + 1}" else if (contiguous) " S${pages.first() + 1}-${pages.last() + 1}" else " Auswahl"
                val zip = fmt.images && pages.size > 1
                val ext = if (zip) "zip" else fmt.ext
                val mime = if (zip) "application/zip" else fmt.mime
                buildThenSave(s, "$base$label.$ext", mime, L.t("Als {0} gespeichert", L.t(fmt.label)), share) { snap, outFile ->
                    val files = ArrayList<File>()
                    var noText = false
                    try {
                        val tmp = exportTemp(s.sha, snap, pages.toSet(), omit = omit); files.add(tmp)
                        java.io.BufferedOutputStream(outFile.outputStream()).use { out ->
                            if (fmt.images) {
                                val cf = when (fmt) {
                                    OutFormat.PNG -> android.graphics.Bitmap.CompressFormat.PNG
                                    OutFormat.JPG -> android.graphics.Bitmap.CompressFormat.JPEG
                                    else -> @Suppress("DEPRECATION") android.graphics.Bitmap.CompressFormat.WEBP
                                }
                                val imgs = FormatExport.renderPages(this, tmp, cf, if (fmt == OutFormat.PNG) 100 else 92, 200f, 6000)
                                imgs.forEach { files.add(it.file) }
                                if (zip) FormatExport.zipImages(out, base, fmt.ext, imgs, pages.sorted()) else imgs[0].file.inputStream().use { it.copyTo(out) }
                            } else {
                                val imgs = if (asImages) FormatExport.renderPages(this, tmp, android.graphics.Bitmap.CompressFormat.JPEG, 85, 150f, 2400) else null
                                imgs?.forEach { files.add(it.file) }
                                val texts = if (asImages) emptyList() else FormatExport.pageTexts(this, tmp)
                                if (!asImages) noText = texts.all { it.isEmpty() }
                                when (fmt) {
                                    OutFormat.DOCX -> FormatExport.writeDocx(out, base, texts, imgs)
                                    OutFormat.ODT -> FormatExport.writeOdt(out, base, texts, imgs)
                                    OutFormat.HTML -> FormatExport.writeHtml(out, base, texts, imgs, pages.sorted())
                                    else -> FormatExport.writeTxt(out, base, texts, pages.sorted())
                                }
                            }
                        }
                    } finally { files.forEach { runCatching { it.delete() } } }
                    if (noText) L.t("Gespeichert – die PDF enthält aber keinen Text (Scan oder nur Handschrift). Nimm „Seitenbild“.") else null
                }
            }
        })
    }
}

/** Aktuelle Seite (mit Notizen) als PNG, 200 dpi. */
internal fun EditorActivity.exportPng(share: Boolean = false) {
    val s = active.s ?: return
    val page = active.view.currentPage()
    buildThenSave(s, "${s.name.removeSuffix(".pdf")} S${page + 1}.png", "image/png", L.t("Seite {0} als Bild gespeichert", page + 1), share) { snap, out ->
        val tmp = exportTemp(s.sha, snap, setOf(page))
        try {
            val imgs = FormatExport.renderPages(this, tmp, android.graphics.Bitmap.CompressFormat.PNG, 100, 200f, 6000)
            try { imgs[0].file.copyTo(out, overwrite = true) } finally { imgs.forEach { it.file.delete() } }
        } finally { tmp.delete() }
        null
    }
}

/** [typing]: im noch offenen Textfeld getippt – nur sichern; hochgeladen wird nach „Fertig“ (sonst käme mitten im Tippen die Frage nach einer anderen Fassung). */
internal fun EditorActivity.inkChanged(s: Session, typing: Boolean = false) {
    scheduleInkIndex(s)
    s.inkDirty = true
    s.changed = true
    s.edits++
    bumpEdits(s.sha)
    // nach onDestroy nichts mehr planen, nur noch sichern
    if (isDestroyed) { saveInk(s); return }
    main.removeCallbacksAndMessages(tok(INK_TOKEN, s.sha))
    // wer ohne Pause durchschreibt, wird spätestens nach 15 s gesichert (sonst erst beim Verlassen der App)
    val nowT = android.os.SystemClock.uptimeMillis()
    if (s.dirtySince == 0L) s.dirtySince = nowT
    main.postDelayed({ s.dirtySince = 0L; saveInk(s) }, tok(INK_TOKEN, s.sha), if (nowT - s.dirtySince >= 15_000) 0L else 1500L)
    if (!pdfDirty(s.sha)) setPdfDirty(s.sha, true)
    if (typing) return
    // Nextcloud direkt: nur die kleinen Notizen nach einer Pause hoch (KB statt der ganzen PDF)
    if (ncLinked(s.sha) && s.sha !in ncRefused) {
        main.removeCallbacksAndMessages(tok(NC_TOKEN, s.sha))
        main.postDelayed({ pushNotes(s) }, tok(NC_TOKEN, s.sha), NOTES_UP_MS)
        notesUpPending.add(s.sha)
    }
    // die große PDF höchstens alle 10 min (sonst beim Schließen / Verlassen der App, siehe onPause)
    if (autoPdf && pdfPending.add(s.sha)) main.postDelayed({
        pdfPending.remove(s.sha)
        if (autoPdf && pdfDirty(s.sha) && hasTarget(s.sha) && sessions.contains(s) && s.sha !in clashPending) runExport(s, quiet = true)
    }, tok(PDF_TOKEN, s.sha), AUTO_PDF_MS)
}

/** Notizen sichern und – ohne PDF – in die Nextcloud legen. Gibt es dort eine andere Fassung, fragt der nächste PDF-Upload. */
internal fun EditorActivity.pushNotes(s: Session) {
    main.removeCallbacksAndMessages(tok(NC_TOKEN, s.sha))
    notesUpPending.remove(s.sha)
    if (isDestroyed || s.superseded || !sessions.contains(s) || s.sha in clashPending || !ncLinked(s.sha)) return
    saveInk(s)
    val app = applicationContext
    val ink = inkIo
    // erst nach dem Schreiben lesen (gleiche Warteschlange wie saveInk), dann hochladen – auch wenn der Editor inzwischen zu ist
    runCatching {
        io.execute {
            runCatching { ink.submit(Runnable {}).get() }
            val json = store.inkJson(s.sha) ?: return@execute
            // nicht angenommen: auf dem Server liegt inzwischen eine andere Fassung (anderes Gerät) – gleich abgleichen
            val ok = runCatching { Nextcloud.pushInk(app, s.sha, json, imgDir) }.getOrElse {
                // Netz weg / Serverfehler: später nochmal (sonst blieben die Notizen auf dem Server alt); kein Netzproblem
                // (Anmeldung abgelehnt, Speicher voll …): einmal sagen – sonst glaubte man, sie wären oben
                val refused = it is Nextcloud.Refused
                if (!Nextcloud.isOffline(it)) main.post { if (!isDestroyed && ncInkFailTold.add(s.sha)) toast(
                    if (refused) L.t("Notizen nicht hochgeladen: {0}. In der App sind sie gesichert.", it.deutsch())
                    else L.t("Notizen nicht hochgeladen: {0} – wird wiederholt", it.deutsch()), long = true) }
                if (refused) main.post { ncRefused.add(s.sha) }
                else main.post { if (!isDestroyed && sessions.contains(s)) { notesUpPending.add(s.sha); main.postDelayed({ pushNotes(s) }, tok(NC_TOKEN, s.sha), NOTES_UP_MS) } }
                true
            }
            if (!ok) main.post { if (!isDestroyed) panes.firstOrNull { it.s === s }?.let { syncNotes(it, s) } }
        }
    }
}

/** Noch nicht hochgeladene Notizen jetzt hoch (Dokument wird geschlossen, Editor beendet). */
internal fun EditorActivity.flushNotes(s: Session) {
    if (s.sha in notesUpPending) pushNotes(s)
}

/** Handler vergleicht Tokens per Identität -> internierte Strings. */
internal fun EditorActivity.tok(kind: String, sha: String) = (kind + sha).intern()

/**
 * „saved“-Stempel für den nächsten Notizen-Stand: die Uhrzeit, aber nie älter als ein schon bekannter Stand.
 * So bleibt die Reihenfolge der Fassungen richtig, auch wenn die Uhr eines anderen Geräts vorgeht.
 */
internal fun EditorActivity.nextStamp(s: Session): Long {
    val t = maxOf(maxOf(System.currentTimeMillis(), s.stamp + 1), maxOf(store.inkSavedAt(s.sha), Nextcloud.link(this, s.sha)?.syncedAt ?: 0L) + 1)
    s.stamp = t
    return t
}

/** Jetziger Stand mit dem Text, der gerade getippt wird (auf der Seite steht er erst nach „Fertig“) – für alles, was gesichert wird: ein Absturz kostet dann höchstens Sekunden. */
internal fun EditorActivity.current(s: Session): DocState = s.doc.snapshot().also { d -> textEdit?.takeIf { it.view?.doc === s.doc }?.put?.invoke(d) }

internal fun EditorActivity.saveInk(s: Session) {
    if (!s.inkDirty || s.superseded) return
    s.inkDirty = false
    main.removeCallbacksAndMessages(tok(INK_TOKEN, s.sha))
    // nur die flache Kopie hier; JSON bauen und schreiben im Hintergrund (sonst stockt der Stift kurz).
    // Eigene Warteschlange: wartet nie hinter einem PDF-Export oder Upload.
    val snap = current(s); val saved = nextStamp(s)
    val backup = s.doc.droppedInk; s.doc.droppedInk = false
    val write = Runnable {
        runCatching {
            val text = snap.toJsonText(saved, s.textCache)
            if (backup) store.backupInk(s.sha)   // Seite gelöscht/geleert: die alte Fassung bleibt unter „Frühere Fassungen“
            else store.autoBackup(s.sha, first = !s.savedOnce)   // Stand beim Öffnen und alle 30 Minuten
            s.savedOnce = true
            store.saveInk(text, s.sha); s.lastSha = textSha(text); histStamp[s.sha] = jsonStamp(text)
            unsaved.remove(s.sha, s)
        }.onFailure { e ->
            // nicht stillschweigend verlieren (Speicher voll): melden und später noch einmal versuchen
            main.post {
                s.inkDirty = true
                unsaved[s.sha] = s
                if (backup) s.doc.droppedInk = true
                if (!isDestroyed) {
                    toast(L.t("Notizen nicht gesichert: {0}", e.deutsch()))
                    main.postDelayed({ saveInk(s) }, tok(INK_TOKEN, s.sha), 30_000)
                } else android.widget.Toast.makeText(applicationContext, L.t("Notizen nicht gesichert (Speicher voll?): {0}", e.deutsch()), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    if (inkIo.isShutdown) write.run() else runCatching { inkIo.execute(write) }.onFailure { write.run() }
}

/** Speicherstand steht in der Dokument-Pille jedes Fensters. */
/** Automatisches Speichern wartet auf eine Entscheidung (Datei woanders geändert, fremde Kommentare, [lost]: Datei weg): die PDF kommt erst danach. */
internal fun EditorActivity.saveBlocked(sha: String) = prefs.getBoolean("saveBlocked_$sha", false)
internal fun EditorActivity.setSaveBlocked(sha: String, v: Boolean, lost: Boolean = false) {
    if (v == saveBlocked(sha) && lost == prefs.getBoolean("saveLost_$sha", false)) return
    prefs.edit().apply { for ((k, on) in listOf("saveBlocked_$sha" to v, "saveLost_$sha" to lost)) if (on) putBoolean(k, true) else remove(k) }.apply()
    updateSaveBadge()
}

internal fun EditorActivity.updateSaveBadge() {
    if (hasActive) panes.forEach { updateLabel(it) }
}

internal fun EditorActivity.saveClicked(askTarget: Boolean) {
    val s = active.s ?: return
    // Leinwand bleibt in der App: „Speichern“ heißt hier einen Ausschnitt exportieren
    if (s.doc.canvas) { canvasExportDialog(); return }
    // eine neue (leere) PDF darf man auch ohne Notizen schon irgendwo ablegen
    if (!s.doc.hasChanges() && !isOwn(s.sha)) { toast(L.t("Noch keine Notizen auf diesem Dokument")); return }
    if (!askTarget && hasTarget(s.sha)) runExport(s, quiet = false) else if (askTarget) askTarget(s) else askWhere(s)
}

/** Erstes Speichern: Original überschreiben oder Kopie? Die Antwort gilt danach für dieses Dokument. */
internal fun EditorActivity.askWhere(s: Session) {
    val nc = Nextcloud.link(this, s.sha)?.takeIf { Nextcloud.config(this, it.acc) != null }
    val r = store.recent(s.sha)
    val orig = r?.uri?.takeIf { it.startsWith("content:") }?.let(Uri::parse)
    var picked = false
    val dlg = ui.dialog(L.t("Wohin mit deinen Notizen?"), sub = s.name.removeSuffix(".pdf")) { c, close ->
        if (nc != null) {
            ui.listRow(c, R.drawable.ic_save, L.t("Original überschreiben"), nc.path.substringAfterLast('/')) { picked = true; close(); chooseNc(s, Nextcloud.Mode.ORIGINAL) }
            ui.listRow(c, R.drawable.ic_copy, L.t("Als Kopie daneben"), nc.annoPath.substringAfterLast('/')) { picked = true; close(); chooseNc(s, Nextcloud.Mode.COPY) }
        } else {
            // in der App angelegt (Heft, Fotos, Zusammengefügt): kein Original – einfach „speichern“, ohne „annotiert“
            val own = isOwn(s.sha)
            if (orig != null) ui.listRow(c, R.drawable.ic_save, L.t("Original überschreiben"), r.name) { picked = true; close(); overwriteLocal(s, orig) }
            if (orig != null && !own) ui.listRow(c, R.drawable.ic_copy, L.t("Neben dem Original speichern"), fileNameFor(s)) { picked = true; close(); saveBesideOriginal(s, orig) }
            ui.listRow(c, if (own) R.drawable.ic_saveas else R.drawable.ic_copy, if (own) L.t("Speichern unter …") else L.t("Als Kopie speichern …"), L.t("Ort wählen")) { picked = true; close(); askTarget(s) }
            // verknüpfte Ordner nicht einzeln in der Hauptliste (allgemein halten), sondern gesammelt in einer Zeile
            val folders = Folders.usable(this)
            val servers = Nextcloud.accounts(this).count { Nextcloud.config(this, it.id) != null }
            if (folders.isNotEmpty() || servers > 0) ui.listRow(c, R.drawable.ic_folder, L.t("In Ordner speichern …"),
                L.t("Verknüpfte Ordner und WebDAV durchsuchen")) { picked = true; close(); saveBrowser(s) }
        }
    }
    dlg.setOnDismissListener { if (!picked) cancelClosing(s) }
}

/**
 * „In Ordner speichern“: erst alle Orte (verknüpfte Ordner, WebDAV-Konten, andere App), dann wie im Datei-Explorer
 * durch die Unterordner klicken und „Hier speichern“.
 */
internal fun EditorActivity.saveBrowser(s: Session) {
    val finish = closing
    var picked = false
    val dlg = ui.dialog(L.t("Wo speichern?"), sub = fileNameFor(s), width = 440) { box, close ->
        for (f in Folders.usable(this)) ui.listRow(box, R.drawable.ic_folder, Folders.name(this, f), Folders.source(this, f)) {
            picked = true; close(); saveBrowse(s, f, listOf(Folders.rootId(f) to Folders.name(this, f)), finish)
        }
        for (a in Nextcloud.accounts(this)) {
            val c = Nextcloud.config(this, a.id) ?: continue
            ui.listRow(box, R.drawable.ic_cloud, a.name, L.t("WebDAV – wird abgeglichen")) { picked = true; close(); uploadToNextcloud(s, c, thenFinish = finish) }
        }
        ui.divider(box)
        ui.listRow(box, R.drawable.ic_saveas, L.t("Anderer Ort …"), L.t("Android-Dateiauswahl")) { picked = true; close(); askTarget(s) }
    }
    dlg.setOnDismissListener { if (!picked) cancelClosing(s) }
}

/** Ein Ordner im Explorer: [path] = Ordnerkette ab dem verknüpften Ordner (docId, Name), der letzte ist der aktuelle. */
private fun EditorActivity.saveBrowse(s: Session, tree: Uri, path: List<Pair<String, String>>, finish: Boolean) {
    val (docId, _) = path.last()
    val busy = ui.busy(L.t("Lade {0} …", path.last().second))
    io.execute {
        val r = runCatching { Folders.children(this, tree, docId) }
        main.post {
            busy.dismiss()
            if (isFinishing || isDestroyed) return@post
            r.onFailure { toast(L.t("Ordner lässt sich nicht lesen: {0}", it.deutsch()), long = true); cancelClosing(s) }
            r.onSuccess { entries ->
                var picked = false
                val dlg = ui.dialog(L.t("Wo speichern?"), sub = path.joinToString(" › ") { it.second }, width = 440) { box, close ->
                    val name = ui.field(box, L.t("Dateiname"), fileNameFor(s).removeSuffix(".pdf"))
                    ui.listRow(box, R.drawable.ic_back, if (path.size > 1) L.t("Übergeordneter Ordner") else L.t("Alle Orte")) {
                        picked = true; close()
                        if (path.size > 1) saveBrowse(s, tree, path.dropLast(1), finish) else saveBrowser(s)
                    }
                    val dirs = entries.filter { it.dir }
                    for (e in dirs) ui.listRow(box, R.drawable.ic_folder, e.name) {
                        picked = true; close(); saveBrowse(s, tree, path + (e.docId to e.name), finish)
                    }
                    val pdfs = entries.count { !it.dir }
                    if (pdfs > 0) ui.hint(box, if (pdfs == 1) L.t("1 PDF in diesem Ordner") else L.t("{0} PDFs in diesem Ordner", pdfs))
                    ui.listRow(box, R.drawable.ic_add, L.t("Neuer Ordner")) {
                        picked = true; close()
                        var made = false
                        val d2 = ui.dialog(L.t("Neuer Ordner"), sub = path.last().second) { b2, close2 ->
                            val f = ui.field(b2, L.t("Name"), "")
                            ui.okOnEnter(f, ui.button(b2, L.t("Anlegen"), primary = true) {
                                val n = f.text.toString().trim()
                                if (n.isEmpty()) return@button
                                made = true; close2()
                                io.execute {
                                    val m = runCatching { Folders.createFolder(this, tree, docId, n) }
                                    main.post {
                                        if (isDestroyed) return@post
                                        m.onFailure { toast(it.deutsch(), long = true); saveBrowse(s, tree, path, finish) }
                                        m.onSuccess { u -> saveBrowse(s, tree, path + (DocumentsContract.getDocumentId(u) to n), finish) }
                                    }
                                }
                            })
                        }
                        d2.setOnDismissListener { if (!made) saveBrowse(s, tree, path, finish) }
                    }
                    ui.button(box, L.t("Hier speichern"), primary = true) {
                        val n = name.text.toString().trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifEmpty { fileNameFor(s).removeSuffix(".pdf") }
                        picked = true; close(); saveIntoFolder(s, tree, docId, "$n.pdf", finish)
                    }
                }
                dlg.setOnDismissListener { if (!picked) cancelClosing(s) }
            }
        }
    }
}

/** Kopie direkt in einen verknüpften Ordner (Gerät oder Cloud-App) anlegen und ab dann dorthin speichern. */
internal fun EditorActivity.saveIntoFolder(s: Session, tree: Uri, parentDocId: String = Folders.rootId(tree), fileName: String = fileNameFor(s),
                                           finishAfter: Boolean? = null) {
    val finish = finishAfter ?: closing; closing = false
    io.execute {
        val r = runCatching { Folders.createPdfIn(this, tree, parentDocId, Folders.freeName(this, tree, parentDocId, fileName)) ?: error(L.t("Datei lässt sich nicht anlegen")) }
        main.post {
            // nicht gespeichert: beim nächsten Zurück wieder fragen
            r.onFailure { toast(L.t("Nicht gespeichert: {0}", it.deutsch()), long = true); if (finish && !sameAsStart(s)) s.changed = true }
            r.onSuccess { uri ->
                store.recent(s.sha)?.let { store.touchRecent(it.uri, it.name, s.sha, uri.toString()) }
                if (sessions.contains(s)) runExport(s, quiet = false, thenFinish = finish)
            }
        }
    }
}

/** In der App angelegt (leeres Heft, aus Fotos, zusammengefügt) – es gibt keine Original-Datei. */
internal fun EditorActivity.isOwn(sha: String) = store.recent(sha)?.uri?.startsWith("local:") == true

/** Dateiname beim Speichern: eigene Hefte heißen wie sie sind, Skripte bekommen „annotiert“. */
internal fun EditorActivity.fileNameFor(s: Session) = s.name.removeSuffix(".pdf").removeSuffix(".PDF") + if (isOwn(s.sha)) ".pdf" else " annotiert.pdf"

internal fun EditorActivity.chooseNc(s: Session, mode: Nextcloud.Mode) {
    val finish = closing; closing = false
    io.execute {
        val r = runCatching { Nextcloud.chooseMode(this, s.sha, mode) }
        main.post {
            r.onFailure { toast(L.t("WebDAV nicht erreichbar: {0}", it.deutsch()), long = true); if (finish && !sameAsStart(s)) s.changed = true }
            updateSaveBadge()
            if (r.isSuccess && sessions.contains(s)) runExport(s, quiet = false, thenFinish = finish)
        }
    }
}

internal fun EditorActivity.overwriteLocal(s: Session, uri: Uri, checked: Boolean = false) {
    store.takePermission(uri, write = true)
    if (!canWrite(uri)) {
        toast(L.t("Für diese Datei hat die App keine Schreibrechte. Bitte als Kopie speichern"), long = true)
        askTarget(s); return
    }
    if (!checked) {
        // seit dem Einlesen woanders geändert (z. B. in Xodo am PC annotiert, per Sync hier)? Dann nicht ungefragt überschreiben –
        // die App hat diese Fassung nie gesehen, ihre Änderungen lägen nicht einmal in einer Sicherung
        val known = prefs.getString("inStamp_${s.sha}", null)
        io.execute {
            val now = fileStamp(uri)
            // nur das Datum anders oder kein Stand gemerkt: dann entscheidet, ob dort noch die Vorlage liegt
            val same = now != null && now == known || targetStamp(uri)?.let { it == tailStamp(store.pdfFile(s.sha)) } ?: (known == null || now == null)
            main.post {
                if (isDestroyed || !sessions.contains(s)) return@post
                if (same) { overwriteLocal(s, uri, checked = true); return@post }
                var chose = false
                ui.dialog(L.t("Original inzwischen geändert"), sub = store.displayName(uri).removeSuffix(".pdf")) { card, close ->
                    ui.hint(card, L.t("Die Datei wurde seit dem Öffnen woanders geändert (z. B. in einem anderen Programm annotiert). Beim Überschreiben gingen diese Änderungen verloren."))
                    ui.button(card, L.t("Als Kopie speichern"), primary = true) { chose = true; close(); askTarget(s) }
                    ui.button(card, L.t("Trotzdem überschreiben")) { chose = true; close(); overwriteLocal(s, uri, checked = true) }.setTextColor(Ui.NEGATIVE)
                }.setOnDismissListener { if (!chose) cancelClosing(s) }
            }
        }
        return
    }
    store.recent(s.sha)?.let { store.touchRecent(it.uri, it.name, s.sha, uri.toString()) }
    val finish = closing; closing = false
    runExport(s, quiet = false, thenFinish = finish)
}

/** Lokales Dokument (Heft, Fotos, Datei vom Gerät) in einen Nextcloud-Ordner hochladen und ab dann synchronisieren. */
internal fun EditorActivity.uploadToNextcloud(s: Session) {
    val ready = Nextcloud.accounts(this).mapNotNull { a -> Nextcloud.config(this, a.id)?.let { a to it } }
    when {
        ready.isEmpty() -> toast(L.t("Erst in der Bibliothek unter „WebDAV“ anmelden"), long = true)
        ready.size == 1 -> uploadToNextcloud(s, ready[0].second)
        else -> ui.dialog(L.t("Auf welchen Server?"), sub = s.name.removeSuffix(".pdf")) { box, close ->
            for ((a, c) in ready) ui.listRow(box, R.drawable.ic_cloud, a.name) { close(); uploadToNextcloud(s, c) }
        }
    }
}

internal fun EditorActivity.uploadToNextcloud(s: Session, c: Nextcloud.Config, thenFinish: Boolean = false) {
    // ausdrückliches „Als PDF speichern“ beim Schließen: bis der Upload klappt (und ein Ort für die Notizen gewählt ist),
    // gilt das Dokument weiter als geändert – sonst fragt „Zurück“ beim nächsten Mal nicht mehr
    if (thenFinish) s.changed = true
    pickFolder(c, c.folder, s.name, onPick = { folder ->
        val pane = panes.firstOrNull { it.s === s }
        pane?.setLoading(true)
        io.execute {
            val r = runCatching { Nextcloud.uploadNew(this, s.sha, store.pdfFile(s.sha), folder, s.name, c.acc) }
            main.post {
                // Editor inzwischen zu: kein Dialog mehr auf einem beendeten Fenster (Absturz)
                if (isDestroyed) return@post
                pane?.setLoading(false)
                r.onFailure {
                    toast(L.t("Nicht hochgeladen: {0}", it.deutsch()), long = true)
                    if (thenFinish) closing = false   // s.changed bleibt gesetzt: Zurück fragt wieder
                }
                r.onSuccess { path ->
                    toast(L.t("Hochgeladen: {0}", path))
                    updateSaveBadge()
                    // Notizen: wie bei jedem Nextcloud-Skript einmal fragen, Original oder Kopie
                    if (s.doc.hasChanges() && sessions.contains(s)) {
                        if (thenFinish) { closing = true; s.changed = false }
                        askWhere(s)
                    } else if (thenFinish) {
                        closing = false; finish()
                    }
                }
            }
        }
    }, onCancel = { if (thenFinish) closing = false })
}

/** Ordner in der Nextcloud wählen (mit „Neuer Ordner“). */
internal fun EditorActivity.pickFolder(c: Nextcloud.Config, folder: String, fileName: String, onPick: (String) -> Unit,
                                        picked: BooleanArray = BooleanArray(1), onCancel: (() -> Unit)? = null) {
    val busy = ui.busy(L.t("Lade {0} …", folder))
    io.execute {
        val r = runCatching { Nextcloud.list(c, folder).filter { it.dir && !it.name.startsWith(".") } }
        main.post {
            busy.dismiss()
            if (isDestroyed) return@post
            r.onFailure { e ->
                if (folder != "/") pickFolder(c, "/", fileName, onPick, picked, onCancel)
                else { toast("WebDAV: ${e.deutsch()}", long = true); onCancel?.invoke() }
            }
            r.onSuccess { dirs ->
                var moved = false   // nur Blättern/Weitergehen, kein Abbruch
                val dlg = ui.dialog(L.t("Wohin hochladen?"), sub = folder, width = 440) { box, close ->
                    if (folder != "/") ui.listRow(box, R.drawable.ic_back, L.t("Übergeordneter Ordner")) {
                        moved = true; close(); pickFolder(c, folder.substringBeforeLast('/').ifEmpty { "/" }, fileName, onPick, picked, onCancel)
                    }
                    for (e in dirs) ui.listRow(box, R.drawable.ic_folder, e.name) {
                        moved = true; close(); pickFolder(c, e.path, fileName, onPick, picked, onCancel)
                    }
                    ui.listRow(box, R.drawable.ic_add, L.t("Neuer Ordner")) {
                        moved = true; close()
                        var created = false
                        val d2 = ui.dialog(L.t("Neuer Ordner"), sub = folder) { b2, close2 ->
                            val name = ui.field(b2, L.t("Name"), "")
                            ui.okOnEnter(name, ui.button(b2, L.t("Anlegen"), primary = true) {
                                val n = name.text.toString().trim().replace("/", "_")
                                if (n.isEmpty()) return@button
                                created = true
                                close2()
                                val path = folder.trimEnd('/') + "/" + n
                                io.execute {
                                    val m = runCatching { Nextcloud.makeFolder(c, path) }
                                    main.post {
                                        if (isDestroyed) return@post
                                        m.onFailure { toast(it.deutsch(), long = true) }
                                        pickFolder(c, if (m.isSuccess) path else folder, fileName, onPick, picked, onCancel)
                                    }
                                }
                            })
                        }
                        if (onCancel != null) d2.setOnDismissListener { if (!created) onCancel() }
                    }
                    ui.button(box, L.t("Hier hochladen"), primary = true) { picked[0] = true; moved = true; close(); onPick(folder) }
                }
                // Auswahl weggewischt/„Zurück“ im System: Vorgang abgebrochen
                if (onCancel != null) dlg.setOnDismissListener { if (!moved) onCancel() }
            }
        }
    }
}

/** Zwei Fassungen: fragen, welche bleibt. */
internal fun EditorActivity.showClash(sha: String, c: Nextcloud.Clash) {
    val s = sessions.firstOrNull { it.sha == sha } ?: return
    if (!clashPending.add(sha)) return   // steht schon da (Abgleich und Speichern finden denselben Konflikt)
    updateSaveBadge()
    // nur zeigen, wenn es ein Zeitpunkt sein kann (ältere Notizen ohne Stempel, Uhr des anderen Geräts verstellt)
    val whenTxt = if (c.remoteSaved in 1_600_000_000_000L..System.currentTimeMillis() + 86_400_000L)
        java.text.SimpleDateFormat(if (L.en) "MMMM d, HH:mm" else "d. MMMM, HH:mm", L.locale).format(java.util.Date(c.remoteSaved)) else null
    var picked = false
    val dlg = ui.dialog(L.t("Zwei Fassungen"), sub = s.name.removeSuffix(".pdf")) { card, close ->
        val l = Nextcloud.link(this, sha)
        // (das Dokument kann neu geladen sein, während die Frage steht: die Antwort gilt dem jetzigen)
        fun answer(text: String, primary: Boolean = false, act: (Session) -> Unit) = ui.button(card, text, primary) {
            picked = true; close(); clashPending.remove(sha); act(sessions.firstOrNull { it.sha == sha } ?: s)
        }
        if (c.foreign != null) {
            // ersetzt wäre sie weg: Vorschlag ist, was beide behält
            ui.hint(card, if (c.foreign == prefs.getString("rebuilt_$sha", null)) L.t("In dieser Datei wurden woanders Seiten geändert (eingefügt, gelöscht, gedreht …). PDF Canvas kann das nicht übernehmen – beim Überschreiben ginge es verloren.")
                else L.t("Was dort geändert wurde, lässt sich nicht übernehmen (andere PDF, Stempel oder Ähnliches)."))
            val copy = l?.mode == Nextcloud.Mode.ORIGINAL
            if (copy) answer(L.t("Als Kopie daneben"), primary = true) { chooseNc(it, Nextcloud.Mode.COPY) }
            answer(L.t("Die vom Server öffnen"), primary = !copy) { keepRemote(it, pdfOnly = true) }
            answer(L.t("Überschreiben")) { Nextcloud.pdfKnown(this, sha, c.foreign); runExport(it, quiet = false, force = true) }.setTextColor(Ui.NEGATIVE)
            return@dialog
        }
        ui.hint(card, if (c.pdfOnly) L.t("Die PDF wurde außerhalb der App geändert.")
            else (whenTxt?.let { L.t("Auch auf einem anderen Gerät geändert, zuletzt am {0}.", it) } ?: L.t("Auch auf einem anderen Gerät geändert.")))
        if (c.pdfOnly) answer(L.t("Übernehmen und speichern"), primary = true) {
            val nc = Nextcloud.configFor(this, sha)
            mergeThenSave(sha, read = { f -> if (l?.target != null && nc != null) Nextcloud.download(nc, l.target!!, f) else null },
                accepted = { Nextcloud.pdfKnown(this, sha, it) }, notOurs = { showClash(sha, Nextcloud.Clash(0, pdfOnly = true, foreign = it)) })
        }
        // Notizen auf beiden Geräten geändert: beides behalten (Striche, Texte, Markierungen von beiden Seiten)
        else answer(L.t("Zusammenführen"), primary = true) { mergeRemote(it) }
        answer(L.t("Diese hier behalten")) { if (c.pdfOnly) runExport(it, quiet = false, force = true) else keepMine(sha) }
        answer(if (c.pdfOnly) L.t("Die vom Server öffnen") else L.t("Die vom Server")) { keepRemote(it, c.pdfOnly) }
    }
    // nicht versehentlich durch Tippen daneben schließen; per ✕ geschlossen: beim nächsten Speichern wieder fragen
    // (sonst bliebe das automatische Speichern still aus)
    dlg.setCanceledOnTouchOutside(false)
    dlg.setOnDismissListener { if (!picked) { clashPending.remove(sha); updateSaveBadge() } }
}

/**
 * „Diese hier behalten“: die Notizen auf dem Server überstimmen ([Nextcloud.overrule]), dann speichern. Geht das gerade nicht, bleibt dort alles,
 * wie es ist, und das nächste Speichern fragt wieder.
 */
internal fun EditorActivity.keepMine(sha: String) = io.execute {
    val r = runCatching { Nextcloud.overrule(this, store, sha) }
    main.post {
        val s = sessions.firstOrNull { it.sha == sha }
        if (isDestroyed || s == null || s.gone) return@post
        r.onFailure { toast(L.t("Nicht gespeichert: {0}", it.deutsch()), long = true) }
        r.onSuccess { known ->
            s.doc.seen.addAll(known); s.inkDirty = true
            // noch kein Platz für die PDF gewählt: wenigstens die Notizen hoch
            if (!ncReady(sha)) pushNotes(s)
            if (hasTarget(sha)) runExport(s, quiet = false)
        }
    }
}

/**
 * Die Notizen des offenen Dokuments ersetzt [job] im Hintergrund (über [putNotes], nach allem schon Geschriebenen); danach lädt es neu, und [then] läuft
 * mit der neuen Sitzung. So lange ist das Papier gesperrt. Kommt trotzdem etwas dazu (Foto aus der Kamera, Rückgängig über die Leiste), wird es ins
 * Ergebnis eingearbeitet. Scheitert [job], geht es hier weiter wie zuvor ([failed] = Meldung); ist das Dokument da schon zu, bleibt so Dazugekommenes
 * als „frühere Fassung“. [done]: sobald die neuen Notizen liegen, auch wenn der Editor schon zu ist.
 */
internal fun EditorActivity.swapNotes(sha: String, failed: (String) -> String, job: (Session) -> Unit, done: () -> Unit, then: (Session) -> Unit = {}) {
    // (die Sitzung von jetzt: stand eine Frage offen, kann der Abgleich inzwischen neu geladen haben)
    val pane = panes.firstOrNull { it.s?.sha == sha } ?: return
    val s = pane.s!!
    // gerade wird geschrieben (Stift/Finger auf dem Papier; sonst ginge der Strich verloren) oder schon ersetzt: gleich noch einmal
    if (pane.view.inkPointer != -1 || s.superseded) {
        fun again() = swapNotes(sha, failed, job, done, then)
        main.postDelayed({ if (!isDestroyed) { if (pane.s == null) pane.onLoaded.add { again() } else again() } }, 1500)
        return
    }
    textEdit?.commit?.invoke()
    saveInk(s)
    pane.view.inputLocked = true; s.superseded = true
    pane.setLoading(true)
    var edits = s.edits; var before: String? = null
    fun end(r: Result<Unit>) {
        if (r.isSuccess) { setSaveBlocked(s.sha, false); done() }   // (steht noch etwas anderes im Weg, sagt es das nächste Speichern)
        else if (s.gone && s.edits != edits) current(s).toJsonText(store.stampAfter(s.sha)).let { late -> inkIo.execute { runCatching { store.backupText(s.sha, late) } } }
        if (isDestroyed) return
        pane.setLoading(false)
        r.onFailure { e ->
            s.superseded = false
            if (s.gone) { s.inkDirty = false; return }   // nicht mehr im Fenster: von hier nichts mehr schreiben
            pane.view.inputLocked = false
            saveInk(s); toast(failed(e.deutsch()), long = true)
            return
        }
        if (s.gone) return
        s.inkDirty = false
        main.removeCallbacksAndMessages(tok(INK_TOKEN, s.sha))
        prefs.edit().putInt("page_${s.sha}", pane.view.currentPage()).apply()
        pane.onLoaded.add { pane.s?.let { ns -> if (ns.sha == s.sha) then(ns) } }
        reload(pane)
    }
    fun run(work: () -> Unit): Unit = io.execute {
        val r = runCatching(work)
        main.post {
            if (r.isFailure || s.edits == edits) { end(r); return@post }
            // trotz Sperre dazugekommen: gegenüber dem Stand davor ins Ergebnis einarbeiten
            val old = before; val late = current(s).toJsonText(store.stampAfter(s.sha))
            edits = s.edits; before = late
            run {
                runCatching { putNotes(s) { store.saveInk(NoteMerge.merge(old, late, store.inkJson(s.sha)!!, store.stampAfter(s.sha), store.pdfFile(s.sha)), s.sha) } }
                    .onFailure { e -> runCatching { store.backupText(s.sha, late) }; main.post { toast(failed(e.deutsch()), long = true) } }
            }
        }
    }
    run { inkIo.submit { before = store.inkJson(s.sha) }.get(); job(s) }
}

/** Notizen von [s] im Speicher der App ersetzen. Ist das Dokument inzwischen zu (oder neu geöffnet), passiert nichts: sonst überschriebe es das Ergebnis mit dem alten Stand. */
internal fun EditorActivity.putNotes(s: Session, write: () -> Unit) {
    val f = inkIo.submit { check(!s.gone) { L.t("Dokument ist inzwischen zu") }; write() }
    try { f.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
}

/** [notes] in die eigenen einarbeiten (die liegen danach unter „Frühere Fassungen“). [base]: gemeinsamer Stand – ohne ihn wird nichts gelöscht. */
internal fun EditorActivity.mergeIn(sha: String, base: String?, notes: String) {
    val merged = NoteMerge.merge(base, store.inkJson(sha) ?: notes, notes, store.stampAfter(sha, inkSavedIn(notes)), store.pdfFile(sha))
    store.backupInk(sha)
    store.saveInk(merged, sha)
}

/** Notizen vom Server an die Stelle der eigenen setzen (die liegen danach unter „Frühere Fassungen“); [replaced] wie bei [Store.backupInk]. */
internal fun EditorActivity.takeNotes(s: Session, remote: Nextcloud.Remote, replaced: Boolean = false) {
    putNotes(s) {
        store.parseInk(remote.json)   // unlesbar → wirft, die eigenen bleiben
        if (store.inkJson(s.sha) != null) store.backupInk(s.sha, replaced)
        store.saveInk(remote.json, s.sha)
    }
    Nextcloud.markSynced(this, s.sha, remote.etag, remote.saved, json = remote.json)
}

/**
 * Notizen vom Server mit den eigenen zusammenführen ([NoteMerge]) statt eine Fassung zu verwerfen. Das Ergebnis wird gleich wieder hochgeladen.
 * [auto]: ohne Nachfrage beim Abgleich.
 */
internal fun EditorActivity.mergeRemote(s: Session, auto: Boolean = false) = swapNotes(s.sha, { L.t("Nicht zusammengeführt: {0}", it) }, job = { now ->
    val remote = Nextcloud.pullInk(this, now.sha, imgDir) ?: throw IllegalStateException(L.t("Keine Notizen auf dem Server"))
    putNotes(now) { mergeIn(now.sha, NoteMerge.base(this, now.sha), remote.json) }
    // Server-Stand gilt als abgeglichen; der zusammengeführte ist neuer und geht gleich hoch
    Nextcloud.markSynced(this, now.sha, remote.etag, remote.saved, json = remote.json)
}, done = {
    setPdfDirty(s.sha, true)   // die PDF enthält die neuen Notizen noch nicht
    toast(if (auto) L.t("Änderungen vom anderen Gerät eingearbeitet") else L.t("Zusammengeführt – deine Fassung liegt zusätzlich als Sicherung in der App"), long = !auto)
}) { pushNotes(it) }

/**
 * In der PDF stehen neuere Notizen eines anderen Geräts (über die Nextcloud-App o. Ä. gespeichert): mit den eigenen
 * zusammenführen statt eine Fassung zu verwerfen. Danach lädt das Dokument neu und [then] läuft mit der neuen Sitzung.
 */
internal fun EditorActivity.mergeFileNotes(s: Session, fileNotes: String, then: (Session) -> Unit) = swapNotes(s.sha, { L.t("Nicht zusammengeführt: {0}", it) }, job = { now ->
    putNotes(now) { mergeIn(now.sha, NoteMerge.fileBase(this, store, now.sha, fileNotes), fileNotes) }
    // die Notizen dieser Datei sind jetzt eingearbeitet: nicht noch einmal als „neuer“ melden
    NoteMerge.saveBase(this, NoteMerge.fileKey(now.sha), fileNotes)
    prefs.edit().putLong("exSaved_${now.sha}", maxOf(prefs.getLong("exSaved_${now.sha}", 0L), inkSavedIn(fileNotes))).apply()
}, done = {
    setPdfDirty(s.sha, true)
    toast(L.t("Notizen vom anderen Gerät mit deinen zusammengeführt – deine Fassung liegt zusätzlich als Sicherung in der App"), long = true)
}, then)

/** „Die vom Server“ – bei [pdfOnly] öffnet sich die PDF von dort als eigenes Dokument, und dieses hier schreibt nicht mehr dorthin. */
internal fun EditorActivity.keepRemote(s: Session, pdfOnly: Boolean) {
    val pane = panes.firstOrNull { it.s?.sha == s.sha } ?: return
    if (!pdfOnly) {
        swapNotes(s.sha, { L.t("Nicht geladen: {0}", it) }, job = { now ->
            takeNotes(now, Nextcloud.pullInk(this, now.sha, imgDir) ?: throw IllegalStateException(L.t("Keine Notizen auf dem Server")), replaced = true)
        }, done = {
            // eigene PDF-Datei im Gerät hat noch die verworfene Fassung: neu schreiben
            setPdfDirty(s.sha, target(s.sha) != null)
            toast(L.t("Fassung vom Server geladen. Deine liegt als Sicherung in der App"), long = true)
        })
        return
    }
    pane.setLoading(true)
    io.execute {
        val r = runCatching {
            val l = Nextcloud.link(this, s.sha) ?: throw IllegalStateException(L.t("Diese PDF kommt nicht vom WebDAV-Server"))
            val c = Nextcloud.config(this, l.acc) ?: throw IllegalStateException(L.t("WebDAV nicht angemeldet"))
            val path = l.target ?: throw IllegalStateException(L.t("Kein Ziel auf dem WebDAV-Server"))
            val f = File(File(cacheDir, "nc").apply { mkdirs() }, path.substringAfterLast('/'))
            val etag = Nextcloud.download(c, path, f)
            l.mode = null; Nextcloud.setLink(this, s.sha, l)
            // (liegt dort nur wieder die Vorlage, bleibt es dieses Dokument)
            Pair(Triple(f, path, etag), l.acc) to (store.shaOf(f) != s.sha)
        }
        main.post {
            if (isDestroyed) return@post
            pane.setLoading(false)
            r.onFailure { toast(L.t("Nicht geladen: {0}", it.deutsch()), long = true) }
            r.onSuccess { (from, other) ->
                val (t, acc) = from
                setPdfDirty(s.sha, false); setSaveBlocked(s.sha, false); if (other) setBesides(s, t.first.name)
                open(pane, ncFile = t.first, ncPath = t.second, ncEtag = t.third, noMap = true, ncAcc = acc)
            }
        }
    }
}

internal fun EditorActivity.askTarget(s: Session, near: Uri? = null) {
    pendingTargetSha = s.sha
    val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("application/pdf")
        .putExtra(Intent.EXTRA_TITLE, fileNameFor(s))
    // im Ordner dieser Datei anfangen (z. B. neben dem Original)
    if (near != null) i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, near)
    startActivityForResult(i, REQ_EXPORT)
}

/**
 * „Neben dem Original“: liegt es in einem verknüpften Ordner, direkt dort als „… annotiert.pdf“ anlegen; sonst den
 * Speichern-Dialog von Android gleich in dessen Ordner öffnen (Name schon eingetragen – ein Tipp).
 */
internal fun EditorActivity.saveBesideOriginal(s: Session, orig: Uri) {
    io.execute {
        val tree = Folders.containing(this, orig)
        val parent = tree?.let { t ->
            runCatching {
                DocumentsContract.findDocumentPath(contentResolver, DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getDocumentId(orig)))
                    ?.path?.let { p -> p.getOrNull(p.size - 2) }
            }.getOrNull()
        }
        main.post {
            if (isDestroyed) return@post
            if (tree != null && parent != null) saveIntoFolder(s, tree, parent, fileNameFor(s)) else askTarget(s, near = orig)
        }
    }
}

internal fun EditorActivity.canWrite(u: Uri) = Folders.writable(this, u)

/** [force]: „diese hier behalten“ für die PDF auf dem Server. [overwrite]: genau dieser fremde Stand der Zieldatei ([TargetChanged.state]) darf ersetzt werden. */
internal fun EditorActivity.runExport(s: Session, quiet: Boolean, thenFinish: Boolean = false, force: Boolean = false,
                                      overwrite: String? = null) {
    val sha = s.sha
    // diese Fassung wird gerade durch die vom Server ersetzt: nicht wieder hochladen. Schon neu geladen (während eine Frage offen stand): dann gilt die
    if (s.superseded) { sessions.firstOrNull { it.sha == sha && !it.superseded }?.let { runExport(it, quiet, thenFinish, force, overwrite) }; return }
    // nach onDestroy nimmt io nichts mehr an; die PDF bleibt als „ungespeichert“ markiert und wird beim nächsten Öffnen nachgeholt
    if (isDestroyed || io.isShutdown) { saveInk(s); return }
    if (quiet && sha in clashPending) return
    main.removeCallbacksAndMessages(tok(PDF_TOKEN, sha)); pdfPending.remove(sha)
    if (sha in exporting) {
        // läuft schon: danach nochmal (mit dieser Sitzung, auch wenn ihr Tab bis dahin zu ist); Schließen nicht vergessen
        exportAgain[sha] = s
        if (thenFinish) finishAfterExport = true
        return
    }
    saveInk(s)
    val nc = ncReady(sha)
    // Notizen gehen mit der PDF hoch – nur dann den eigenen Notizen-Upload sparen
    if (nc) { main.removeCallbacksAndMessages(tok(NC_TOKEN, sha)); notesUpPending.remove(sha) }
    exporting.add(sha)
    updateSaveBadge()
    val prog = if (!quiet) panes.firstOrNull { it.s === s }?.also { it.setLoading(true) } else null
    // Schnappschuss: Export läuft im Hintergrund, man darf weiterschreiben
    val snapshot = current(s)
    val gen = s.edits
    val genAll = docEdits[sha] ?: 0
    val saved = nextStamp(s)
    s.doc.seen.add(saved)
    val opt = PdfExporter.Options(gridInMargin = gridInPdf, defaultPaper = snapshot.paper?.copy(template = null) ?: cfg.paper, imgDir = imgDir, templateDir = Templates.dir(this),
        annots = prefs.getBoolean("pdfAnnots", true), saved = saved, textAnnots = prefs.getBoolean("textAnnots", false))
    // Dieselbe Datei läge sonst zweimal im Ziel: in der Nextcloud-App (die sie selbst hochlädt) und per WebDAV – das gäbe
    // Konflikte. Ist das Ziel eine Datei der Nextcloud-App und das Dokument zugleich per WebDAV verknüpft, schreibt nur WebDAV.
    val saf = target(sha)?.let { t ->
        if (nc && t.authority?.contains("nextcloud", ignoreCase = true) == true) {
            android.util.Log.i("PdfCanvas", "Speichern: Ziel in der Nextcloud-App übersprungen, WebDAV übernimmt ($t)")
            if (!quiet && !prefs.getBoolean("ncDoubleTold_$sha", false)) {
                prefs.edit().putBoolean("ncDoubleTold_$sha", true).apply()
                toast(L.t("Dieses Dokument liegt in der Nextcloud-App und ist per WebDAV verknüpft – gespeichert wird nur per WebDAV"), long = true)
            }
            null
        } else t
    }
    var clash: Nextcloud.Clash? = null
    var ncFailed = false
    var ncFailMsg: String? = null  // Meldung „nicht hochgeladen“ (nicht über den Text suchen – der ist übersetzt)
    var imgMissing = 0          // Bilder, die nicht in die PDF kamen
    var wroteNothing = false    // weder Datei noch WebDAV: es wurde nichts gespeichert
    // „ungespeichert“ bleibt stehen, bis der Export wirklich geklappt hat (sonst ginge es beim Beenden verloren)
    val app = applicationContext
    io.execute {
        var snapshotJson = ""
        val tmp = File(cacheDir, "export-$sha.pdf")
        val res = runCatching {
            // hier drin: zu wenig Speicher beim Zusammenstellen ist ein gemeldeter Fehler, kein Absturz (der nähme ungesicherte Striche mit)
            snapshotJson = snapshot.toJsonText(saved, s.textCache)
            // derselbe Notizen-Text kommt in die PDF (nicht ein zweites Mal bauen – bei vollen Skripten viele MB)
            opt.notesJson = snapshotJson
            val r = PdfExporter.export(app, store.pdfFile(sha), snapshot, tmp, opt)
            // die eigene Fassung merken: taucht sie beim Öffnen wieder auf, muss sie nicht eingelesen werden;
            // und den Stand der mitgegebenen Notizen (neuere in der Datei stammen dann von einem anderen Gerät)
            // (erst nach dem erfolgreichen Schreiben des Ziels – sonst gälte ein Strich als „dort gelöscht“, wenn das Ziel
            // geändert war oder das Schreiben scheitert)
            val remember = {
                runCatching { val own = store.shaOf(tmp); prefs.edit().putString("exSha_$sha", own).putString("ownSha_$sha", own).putLong("exSaved_$sha", saved).putInt("exPages_$sha", snapshot.layout.size).apply() }
                // Notizen in der gespeicherten PDF: gemeinsamer Ausgangsstand, falls ein anderes Gerät diese Datei weiterbearbeitet
                NoteMerge.saveBase(app, NoteMerge.fileKey(sha), snapshotJson)
            }
            val msgs = ArrayList<String>()
            // erst die neue PDF prüfen (dauert bei großen Skripten), dann nach dem Ziel sehen: gleich danach wird geschrieben
            if (saf != null) PendingWrites.check(tmp)
            val before = saf?.let { targetStamp(it) }
            // fremde Kommentare/Stempel in genau dieser Fassung, die die App nicht übernehmen kann: nur auf ausdrücklichen Wunsch überschreiben
            foreignKept(sha).let { kept ->
                val at = if (saf == null) null else before ?: prefs.getString("exTail_$sha", null)
                val etag = if (nc) Nextcloud.link(app, sha)?.pdfEtag.orEmpty() else null
                val hits = listOfNotNull(at, etag, if (saf != null || nc) targetId(sha) else null).filter { it in kept }
                if (hits.isNotEmpty()) { if (reallyForeign(sha, saf, nc)) throw ForeignKept(hits[0]) else setForeignKept(sha, kept - hits.toSet()) }
            }
            if (saf != null) {
                // seit dem letzten eigenen Speichern woanders geändert (Xodo am PC, anderes Gerät per Sync)? Dann nicht ungefragt überschreiben.
                notMine(sha, saf, before)?.let { now ->
                    if (prefs.contains(if (before != null) "exTail_$sha" else "exStamp_$sha") && now != overwrite) throw TargetChanged(now)
                    // bewusst ersetzt, oder zum ersten Mal hierher gespeichert (und es ist nicht das unveränderte Original)
                    if (before != tailStamp(store.pdfFile(sha))) setAside(sha, saf, before)
                }
                // fertige Kopie ablegen, dann das Ziel anfassen (siehe PendingWrites)
                PendingWrites.begin(app, sha, saf, tmp, before, saved, snapshot.layout.size)
                val want = tailStamp(tmp)
                try {
                    writeTarget(saf, tmp)
                    // nachlesen: genau die neue PDF angekommen? Sonst noch einmal über „wt“, dann melden (die Kopie bleibt für den nächsten Start)
                    if (targetStamp(saf).let { it != null && it != want }) {
                        PendingWrites.write(contentResolver, saf, tmp, truncateOnOpen = true)
                        if (targetStamp(saf).let { it != null && it != want }) throw IllegalStateException(L.t("PDF kam nicht vollständig an"))
                    }
                } catch (e: Throwable) { PendingWrites.failed(sha); throw e }
                // erst die eigene Fassung merken (sonst gälte die Datei nach einem Abbruch genau hier als fremd), dann den
                // neuen Stand der Datei, dann den Merker entfernen
                remember()
                prefs.edit().putString("exTail_$sha", want).commit()
                PendingWrites.done(app, sha)
                fileStamp(saf)?.let { st ->
                    prefs.edit().putString("exStamp_$sha", st).apply {
                        // nur wenn das Ziel auch die Datei ist, aus der geöffnet wird – sonst passt der Stempel nicht zu ihr
                        if (saf.toString() == store.recent(sha)?.uri) putString("inStamp_$sha", st)
                    }.apply()
                }
                msgs.add(L.t("Gespeichert: {0}", store.displayName(saf)))
            }
            if (nc) {
                val up = runCatching { synchronized(Nextcloud.ioLock) { Nextcloud.push(app, sha, tmp, snapshotJson, store.pdfFile(sha), imgDir, force) } }
                clash = up.exceptionOrNull() as? Nextcloud.Clash
                msgs.add(up.getOrElse {
                    if (it is Nextcloud.Clash) L.t("WebDAV: zwei Fassungen")
                    else L.t("WebDAV: nicht hochgeladen ({0}), wird beim nächsten Speichern nachgeholt", it.deutsch()).also { m -> ncFailMsg = m }
                })
                ncFailed = up.isFailure
                // nur WebDAV: erst jetzt (hochgeladen) ist das der gespeicherte Stand – sonst hielte ein späteres Zusammenführen
                // nie hochgeladene Striche für „dort gelöscht“
                if (saf == null && up.isSuccess) remember()
            }
            imgMissing = opt.failedImages.get()
            if (imgMissing > 0) msgs.add(L.t("Achtung: {0} in der PDF (Datei nicht lesbar oder zu wenig Speicher). Die Notizen in der App sind vollständig.", if (imgMissing == 1) L.t("1 Bild fehlt") else L.t("{0} Bilder fehlen", imgMissing)))
            if (saf == null && !nc) { wroteNothing = true; msgs.add(L.t("Nicht gespeichert: kein Speicherort. Bitte „Speichern unter …“ wählen.")) }
            r to msgs
        }
        tmp.delete()
        main.post {
            var failed = false
            exporting.remove(sha); updateSaveBadge()
            prog?.setLoading(false)
            res.onSuccess { (_, msgs) ->
                // nur aktuell, wenn alles angekommen ist und seit dem Schnappschuss nichts dazukam
                // seit dem Schnappschuss nichts dazugekommen – auch nicht in einer inzwischen neu geöffneten Sitzung (docEdits)
                if (clash == null && !ncFailed && imgMissing == 0 && !wroteNothing && (docEdits[sha] ?: 0) == genAll) setPdfDirty(sha, false)
                if (ncFailed && clash == null && ncLinked(sha) && !isDestroyed && sha !in ncRefused) {
                    // Upload ging nicht: wenigstens die Notizen später nochmal einzeln hoch
                    main.removeCallbacksAndMessages(tok(NC_TOKEN, sha))
                    main.postDelayed({ pushNotes(s) }, tok(NC_TOKEN, sha), NOTES_UP_MS)
                    notesUpPending.add(sha)
                }
                if (clash == null && !wroteNothing) { setSaveBlocked(sha, false); targetChangedTold.remove(sha) }   // erledigt: die nächste fremde Änderung ist eine neue Frage
                if (clash == null) {
                    // bewusst gespeichert: das ist ab jetzt der Stand, zu dem „Verwerfen“ zurückkehrt
                    if (!quiet) { s.changed = s.edits != gen; s.startJson = snapshotJson; s.startAt = saved; s.startIsSave = true }
                    if (!quiet) toast(msgs.joinToString("\n"), long = ncFailed || imgMissing > 0 || wroteNothing)
                    // im Hintergrund: ein nicht erreichbarer Server wird nicht bei jedem Speichern wieder gemeldet
                    else if (ncFailed) { if (!ncFailTold) ncFailMsg?.let { toast(it, long = true) } }
                    // automatisch gespeichert (Verlassen, Schließen, alle 10 min): kurz sagen, welche PDF – man soll es wissen
                    else if (wroteNothing) Unit
                    else if (imgMissing == 0) Toast.makeText(applicationContext, L.t("„{0}“ als PDF gespeichert", s.name.removeSuffix(".pdf")), Toast.LENGTH_SHORT).show()
                    else Toast.makeText(applicationContext, msgs.joinToString("\n"), Toast.LENGTH_LONG).show()
                    if (nc) ncFailTold = ncFailed
                }
            }.onFailure { e ->
                android.util.Log.e("pdfcanvas", "Export fehlgeschlagen", e)
                failed = true
                if (!pdfDirty(sha)) setPdfDirty(sha, true)
                if (e is TargetChanged || e is ForeignKept || e is TargetLost) setSaveBlocked(sha, true, lost = e is TargetLost)
                // fragen, solange das Dokument noch offen ist – sonst ein Hinweis, und die Frage kommt beim nächsten Öffnen.
                // Automatisch: einmal je Dokument, danach still nicht überschreiben; bewusst gespeichert: immer
                val leaving = isFinishing || isDestroyed
                val open = if (leaving) null else sessions.firstOrNull { it.sha == sha }
                val ask = open?.takeIf { !quiet || targetChangedTold.add(sha) }
                if (e is TargetChanged) {
                    if (open == null) toldChanged(sha)
                    ask?.let { targetChanged(it, saf!!, e.state) }
                    finishAfterExport = false; exportAgain.remove(sha)
                    return@post
                }
                if (e is ForeignKept) {
                    if (open == null) Toast.makeText(app, L.t("„{0}“ nicht gespeichert: fremde Kommentare in der Datei – beim nächsten Öffnen fragt die App", store.recent(sha)?.name ?: "PDF"), Toast.LENGTH_LONG).show()
                    ask?.let { ss ->
                        ui.dialog(L.t("Fremde Kommentare in der PDF"), sub = ss.name.removeSuffix(".pdf")) { card, close ->
                            ui.hint(card, L.t("Ein anderes Programm hat Kommentare, Stempel oder ausgefüllte Felder hinzugefügt, die die App nicht übernehmen kann. Beim Überschreiben gehen sie verloren."))
                            ui.button(card, L.t("Als Kopie speichern"), primary = true) { close(); askTarget(ss) }
                            ui.button(card, L.t("Trotzdem überschreiben")) {
                                // gilt für genau die Fassung mit diesen Kommentaren; hat inzwischen jemand anders gespeichert, wird danach gefragt
                                close(); setForeignKept(sha, foreignKept(sha) - e.state)
                                runExport(ss, quiet = false)
                            }.setTextColor(Ui.NEGATIVE)
                        }
                    }
                    finishAfterExport = false; exportAgain.remove(sha)
                    return@post
                }
                if (e is TargetLost && !leaving) {
                    // gelöscht, verschoben – oder nur gerade nicht erreichbar (offline, Karte fehlt; Anbieter melden beides gleich):
                    // Ziel behalten, sonst speicherte die App danach nie wieder dorthin. Automatisch nur einmal je Dokument melden
                    ask?.let { ss ->
                        ui.dialog(L.t("Zieldatei nicht erreichbar")) { card, close ->
                            ui.hint(card, L.t("Die gespeicherte PDF wurde gelöscht, verschoben oder ist gerade nicht erreichbar. Deine Notizen sind in der App gesichert."))
                            ui.button(card, L.t("Speichern unter"), primary = true) { close(); askTarget(ss) }
                            ui.button(card, L.t("Nochmal versuchen")) { close(); runExport(ss, quiet = false) }
                        }
                    }
                    finishAfterExport = false; exportAgain.remove(sha)
                    return@post
                }
                if (leaving) Toast.makeText(app, L.t("PDF-Speichern fehlgeschlagen: {0}", e.deutsch()), Toast.LENGTH_LONG).show()
                else ui.confirm(L.t("PDF nicht gespeichert"), e.deutsch() + "\n" + L.t("Deine Notizen sind in der App gesichert."),
                    L.t("Nochmal versuchen"), no = L.t("Schließen")) { sessions.firstOrNull { it.sha == sha }?.let { runExport(it, quiet = false) } }
            }
            updateSaveBadge()
            // nach einem Fehler offen bleiben, sonst verschwindet die Meldung mit dem Editor
            if (failed) { finishAfterExport = false; exportAgain.remove(sha); return@post }
            val fin = thenFinish || finishAfterExport
            clash?.let { c ->
                exportAgain.remove(sha); finishAfterExport = false
                val ss = if (isFinishing || isDestroyed) null else sessions.firstOrNull { it.sha == sha }
                // nur die Notizen kollidieren und der gemeinsame Stand ist bekannt: zusammenführen statt fragen (danach neu speichern)
                if (!c.pdfOnly && ss != null && textEdit == null && NoteMerge.hasBase(this, sha)) { mergeRemote(ss, auto = true); return@post }
                setSaveBlocked(sha, true)
                // Dokument schon zu: hier sähe die Frage keiner mehr – ein Hinweis, und beim nächsten Öffnen kommt sie von selbst
                if (ss == null) toldChanged(sha) else showClash(sha, c)
                return@post
            }
            // ist das Dokument inzwischen wieder offen, gilt dessen (neuere) Sitzung – nicht die gemerkte geschlossene
            val again = exportAgain.remove(sha)?.let { a -> sessions.firstOrNull { it.sha == sha } ?: a }
            if (again != null && pdfDirty(sha) && !isDestroyed) {
                // Nachzügler exportieren (auch wenn der Tab inzwischen zu ist), danach ggf. schließen
                finishAfterExport = false
                runExport(again, quiet = true, thenFinish = fin)
                return@post
            }
            if (fin && finishCancelled) finishCancelled = false
            else if (fin) {
                // erst beenden, wenn kein anderer Export mehr läuft – dessen Ende beendet dann
                if (exporting.isEmpty()) { finishAfterExport = false; if (!isFinishing) finish() }
                else finishAfterExport = true
            }
        }
    }
}

/** Stehen in der PDF ([saf] und/oder [server]) wirklich fremde Kommentare? Bis 0.46 merkte sich die App auch welche, die nur die Links im Skript waren. Nicht lesbar: lieber ja. */
private fun EditorActivity.reallyForeign(sha: String, saf: android.net.Uri?, server: Boolean): Boolean {
    val f = File(cacheDir, "kept-$sha.pdf")
    fun clean(read: () -> Unit) = runCatching { read(); PdfExporter.readEmbedded(this, f, cacheDir, null) { false }.changes?.kept == 0 }.getOrDefault(false)
    return try {
        saf != null && !clean { contentResolver.openInputStream(saf)!!.use { i -> f.outputStream().use { i.copyTo(it) } } } ||
            server && !clean { Nextcloud.link(this, sha)!!.let { l -> Nextcloud.download(Nextcloud.config(this, l.acc)!!, l.target!!, f) } }
    } finally { f.delete() }
}

private fun EditorActivity.toldChanged(sha: String) =
    Toast.makeText(applicationContext, L.t("„{0}“ wurde woanders geändert und nicht überschrieben", store.recent(sha)?.name ?: "PDF"), Toast.LENGTH_LONG).show()

internal fun EditorActivity.sameAsStart(s: Session): Boolean = runCatching {
    // noch etwas rückgängig zu machen = nicht der Stand vom Öffnen; spart den teuren Vergleich großer Mitschriften
    if (histories[s.sha]?.canUndo == true) return false
    // ohne Notizen geöffnet: gleich ist es, wenn wieder nichts da ist
    val start = s.startJson ?: return !s.doc.hasChanges()
    // schneller Leser und Text-Ausgabe (org.json-Bäume wären bei vollen Skripten Sekunden auf dem Hauptthread)
    NoteMerge.sameNotes(DocState.fromJson(store.parseInk(start), s.doc.pageCount).toJsonText(0), s.doc.toJsonText(0))
}.getOrDefault(false)

/** Schließen: wurde etwas geändert, fragen – speichern, nur in der App behalten oder verwerfen. */
internal fun EditorActivity.close(unsavedOk: Boolean = false) {
    finishCancelled = false
    // Notizen, die sich zuletzt nicht sichern ließen (Speicher voll), stehen nur im Arbeitsspeicher: noch einmal versuchen, sonst nicht schließen
    if (!unsavedOk && sessions.any { unsaved[it.sha] === it }) {
        sessions.filter { unsaved[it.sha] === it }.forEach { it.inkDirty = true; saveInk(it) }
        inkIo.execute { main.post {
            if (isDestroyed) return@post
            if (sessions.none { unsaved[it.sha] === it }) { close(); return@post }
            ui.dialog(L.t("Notizen nicht gesichert")) { card, dismiss ->
                ui.hint(card, L.t("Die letzten Änderungen ließen sich nicht sichern, vermutlich ist der Speicher voll. Bitte Platz schaffen – beim Schließen können sie verloren gehen."))
                ui.button(card, L.t("Nochmal versuchen"), primary = true) { dismiss(); close() }
                ui.button(card, L.t("Trotzdem schließen")) { dismiss(); close(unsavedOk = true) }.setTextColor(Ui.NEGATIVE)
            }
        } }
        return
    }
    // alles rückgängig gemacht -> gleicher Stand wie beim Öffnen, nicht fragen
    sessions.filter { it.changed && sameAsStart(it) }.forEach { it.changed = false }
    // ohne Speicherziel einmal „Nur in der App behalten“ gewählt: bei diesem Skript nicht jedes Mal wieder fragen
    sessions.filter { it.changed && !hasTarget(it.sha) && prefs.getBoolean("keepInApp_${it.sha}", false) }.forEach { it.changed = false }
    // Leinwand: lebt nur in der App (Notizen sind gesichert) – nichts zu fragen
    sessions.filter { it.changed && it.doc.canvas && !hasTarget(it.sha) }.forEach { it.changed = false }
    val s = sessions.firstOrNull { it.changed } ?: run { finish(); return }
    fun next() = this@close.close(unsavedOk)
    ui.dialog(L.t("Änderungen behalten?"), sub = s.name.removeSuffix(".pdf")) { card, dismiss ->
        if (hasTarget(s.sha)) {
            // schon jetzt nachsehen, ob jemand anders die Datei geändert hat: dann erst fragen, statt den Editor zu schließen (einmal – sonst käme man nicht mehr raus)
            var asks = false
            target(s.sha)?.let { t -> io.execute {
                val r = runCatching { targetStamp(t).let { notMine(s.sha, t, it) != null || it in foreignKept(s.sha) } }
                main.post { asks = r.getOrDefault(false) }
            } }
            ui.buttonRow(card, L.t("Verwerfen"), { dismiss(); confirmDiscard(s) }, L.t("Speichern")) {
                dismiss(); s.changed = false
                val more = sessions.any { it.changed }
                if (asks && targetChangedTold.add(s.sha)) { s.changed = true; runExport(s, quiet = false, thenFinish = !more); return@buttonRow }
                // sofort zur Bibliothek: Export und Upload laufen im Hintergrund fertig (die Notizen sind ohnehin gesichert;
                // klappt es nicht, bleibt die PDF als ungespeichert markiert und wird beim nächsten Öffnen nachgeholt)
                if (pdfDirty(s.sha)) runExport(s, quiet = true)
                if (more) next() else finish()
            }
        } else {
            // „geändert“ fällt erst weg, wenn ein Ort gewählt ist – wird die Auswahl weggewischt, setzt cancelClosing es zurück
            ui.button(card, L.t("Als PDF speichern"), primary = true) { dismiss(); s.changed = false; closing = true; askWhere(s) }
            ui.button(card, L.t("Nur in der App behalten")) {
                dismiss(); s.changed = false
                prefs.edit().putBoolean("keepInApp_${s.sha}", true).apply()
                next()
            }
            ui.button(card, L.t("Verwerfen")) { dismiss(); confirmDiscard(s) }.setTextColor(Ui.NEGATIVE)
        }
    }
}

/**
 * Speichern beim Schließen abgebrochen (Ortsauswahl weggewischt): nicht mehr schließen, und das Dokument gilt wieder als
 * geändert – sonst fragte „Zurück zur Bibliothek“ beim nächsten Mal nicht mehr.
 */
internal fun EditorActivity.cancelClosing(s: Session) {
    if (!closing) return
    closing = false
    if (!sameAsStart(s)) s.changed = true
}

/** Verwerfen ist endgültig: vorher sagen, bis wohin es zurückgeht. */
internal fun EditorActivity.confirmDiscard(s: Session) {
    val t = java.text.SimpleDateFormat("HH:mm", L.locale).format(java.util.Date(s.startAt))
    val since = if (s.startIsSave) L.t("seit dem Speichern ({0})", t) else L.t("seit dem Öffnen ({0})", t)
    ui.confirm(L.t("Änderungen verwerfen?"), L.t("Alle Änderungen {0} gehen verloren.", since), L.t("Verwerfen"), danger = true) { discard(s) }
}

/** Änderungen dieser Sitzung zurücknehmen; hat das Dokument ein Ziel, wird die PDF mit dem alten Stand neu geschrieben. */
internal fun EditorActivity.discard(s: Session) {
    main.removeCallbacksAndMessages(tok(INK_TOKEN, s.sha))
    main.removeCallbacksAndMessages(tok(PDF_TOKEN, s.sha)); pdfPending.remove(s.sha)
    main.removeCallbacksAndMessages(tok(NC_TOKEN, s.sha))
    textEdit?.cancel?.invoke()
    val old = s.startJson; val seen = s.doc.seen
    s.doc = if (old != null) DocState.fromJson(store.parseInk(old), s.renderer.pageCount) else DocState(s.sha, s.renderer.pageCount)
    s.doc.seen.addAll(seen)   // auch was verworfen wird, ist bekannt – sonst nähme ein anderes Gerät es wieder dazu
    s.inkDirty = false; s.changed = false; s.edits++; bumpEdits(s.sha)
    // Fenster zeigt sonst weiter den alten Stand (und schriebe hinein); Rückgängig gehört zum alten Stand
    panes.firstOrNull { it.s === s }?.let { p ->
        p.view.clearSelection()
        histories[s.sha] = History().also { p.view.history = it }
        p.view.setDocument(s.renderer, s.doc, p.view.currentPage())
        if (p === active) updateUndo()
    }
    val json = s.doc.toJsonText(nextStamp(s))
    // der neu geschriebene Stand ist jetzt der gemerkte: beim nächsten Öffnen zählt er als eigener (Schnellweg bleibt)
    s.lastSha = textSha(json); histStamp[s.sha] = jsonStamp(json)
    // verworfener Stand bleibt unter „Frühere Fassungen“ (falls versehentlich getippt); Fehler melden statt schlucken
    runCatching { inkIo.execute { runCatching { store.backupInk(s.sha, replaced = true); store.saveInk(json, s.sha) }.onFailure { e ->
        main.post { android.widget.Toast.makeText(applicationContext, L.t("Verwerfen nicht gespeichert: {0}", e.deutsch()), android.widget.Toast.LENGTH_LONG).show() }
    } } }
    // ohne PDF-Ziel geht der alte Stand nur so in die Nextcloud (die verworfenen Notizen sind evtl. schon oben)
    if (ncLinked(s.sha) && !ncReady(s.sha)) { notesUpPending.add(s.sha); flushNotes(s) }
    val more = sessions.any { it.changed }
    if (hasTarget(s.sha)) {
        setPdfDirty(s.sha, true)
        runExport(s, quiet = true, thenFinish = !more)
    } else if (!more) finish()
    if (more) close()
}

/**
 * PDF in die Zieldatei: erst ganz schreiben, dann auf die neue Länge kürzen – so ist die Datei nie leer oder halb,
 * falls die App dabei beendet wird. Anbieter ohne „rw“ (oder ohne Kürzen): klassisch mit „wt“.
 */
internal fun EditorActivity.writeTarget(saf: android.net.Uri, tmp: File) = PendingWrites.write(contentResolver, saf, tmp)

internal fun tailStamp(f: File): String = PendingWrites.tailStamp(f)

/**
 * Die Zieldatei wird gleich ersetzt: was an Notizen darin hier fehlt, liegt danach unter „Frühere Fassungen“ ([Store.setAside]).
 * Ist dort inzwischen ein anderer Stand als [state], wird wieder gefragt. Nicht lesbar: nichts aufzuheben.
 */
internal fun EditorActivity.setAside(sha: String, saf: android.net.Uri, state: String?) {
    val f = File(cacheDir, "over-$sha.pdf")
    try {
        runCatching { contentResolver.openInputStream(saf)?.use { i -> f.outputStream().use { i.copyTo(it) } } }.getOrNull() ?: return
        if (f.length() == 0L) return
        tailStamp(f).let { if (state != null && it != state) throw TargetChanged(it) }
        if (PdfExporter.maybeOurs(f)) store.setAside(f, sha, imgDir)
    } finally { f.delete() }
}

/** Stempel der Zieldatei (null: Anbieter liefert keine echte Datei, z. B. ein Datenstrom – dann wird nicht verglichen). */
internal fun EditorActivity.targetStamp(u: android.net.Uri): String? = PendingWrites.stamp(contentResolver, u)

/**
 * Stand der Zieldatei, wenn er nicht von hier stammt (sonst null). Verglichen wird die Datei selbst (Größe + Ende, [before]), nicht die Angaben des
 * Anbieters – die hinken teils hinterher; nur wo sich das Ende nicht lesen lässt, zählen sie.
 */
private fun EditorActivity.notMine(sha: String, saf: android.net.Uri, before: String?): String? {
    val now = before ?: fileStamp(saf) ?: return null
    if (now == prefs.getString(if (before != null) "exTail_$sha" else "exStamp_$sha", null)) return null
    // (Rest eines eigenen, abgebrochenen Schreibversuchs ist kein fremdes Speichern)
    return now.takeUnless { before != null && PendingWrites.unfinished(applicationContext, sha) && PendingWrites.ownLeftover(applicationContext, sha, saf) }
}

/** Zieldatei seit dem letzten Speichern woanders geändert ([state] = ihr Stand): Änderungen übernehmen (Hauptweg) oder überschreiben. [foreign]: daraus ließ sich nichts übernehmen. */
internal fun EditorActivity.targetChanged(s: Session, saf: android.net.Uri, state: String, foreign: Boolean = false) {
    // in einem anderen Programm Seiten eingefügt/gelöscht: die kann die App nicht übernehmen
    if (state == prefs.getString("rebuilt_${s.sha}", null)) { foreignPagesDialog(s, saf, state); return }
    ui.dialog(L.t("Datei woanders geändert"), sub = store.displayName(saf).removeSuffix(".pdf")) { card, close ->
        if (foreign) ui.hint(card, L.t("Was dort geändert wurde, lässt sich nicht übernehmen (andere PDF, Stempel oder Ähnliches)."))
        else ui.button(card, L.t("Übernehmen und speichern"), primary = true) {
            close()
            mergeThenSave(s.sha, read = { f ->
                contentResolver.openInputStream(saf)?.use { i -> f.outputStream().use { i.copyTo(it) } }?.let { "" }
            }, accepted = { ts ->
                // dieser Stand der Datei ist übernommen: das folgende Speichern darf ihn ersetzen
                prefs.edit().putString("exTail_${s.sha}", ts).apply()
            }, notOurs = { targetChanged(s, saf, state, foreign = true) })
        }
        // nicht überschreiben, solange es einen sicheren Weg gibt: Kopie speichern als Hauptknopf
        if (foreign) ui.button(card, L.t("Als Kopie speichern"), primary = true) { close(); askTarget(s) }
        ui.button(card, L.t("Überschreiben"), primary = false) { close(); runExport(s, quiet = false, overwrite = state) }.setTextColor(Ui.NEGATIVE)
    }
}

/** Gleich geht die Fassung von woanders auf, ihre Datei heißt [theirs]. Heißt [s] genauso, bekommt es in der Bibliothek einen anderen Namen: sonst stünden dort zwei gleiche. */
private fun EditorActivity.setBesides(s: Session, theirs: String) {
    var n = s.name.removeSuffix(".pdf")
    if (n == theirs.removeSuffix(".pdf")) { n = L.t("{0} (meine Fassung)", n); store.renameRecent(s.sha, "$n.pdf") }
    tabs.remove(s.sha); saveTabs()
    toast(L.t("Deine Fassung liegt als „{0}“ in der Bibliothek", n), long = true)
}

/**
 * Die Zieldatei hat inzwischen andere Seiten (z. B. in Xodo eine Seite eingefügt). Notizen hängen an den Seiten des
 * Originals – diese fremden Seiten kann die App nicht übernehmen. Überschreiben entfernte sie, darum fragen.
 */
internal fun EditorActivity.foreignPagesDialog(s: Session, saf: android.net.Uri, state: String) {
    ui.dialog(L.t("Seiten in anderem Programm geändert"), sub = store.displayName(saf).removeSuffix(".pdf")) { card, close ->
        ui.hint(card, L.t("In dieser Datei wurden woanders Seiten geändert (eingefügt, gelöscht, gedreht …). PDF Canvas kann das nicht übernehmen – beim Überschreiben ginge es verloren."))
        // nichts Eigenes zu speichern: dann will man sehen, was dort geändert wurde
        val unsaved = pdfDirty(s.sha)
        fun copy() = ui.button(card, L.t("Als Kopie speichern"), primary = unsaved) { close(); askTarget(s) }
        fun theirs() = ui.button(card, L.t("Fassung aus dem anderen Programm öffnen"), primary = !unsaved) {
            close()
            panes.firstOrNull { it.s === s }?.let { p ->
                // als eigenes Dokument (mit dessen Seiten). Die Datei gehört ab jetzt ihm, weder Speichern noch „Datei löschen“ darf sie von hier aus treffen:
                // war sie das Original, gibt es dieses hier nur noch in der App (wie nach [Store.moved])
                val orig = store.recent(s.sha)?.uri?.takeUnless { store.sameFile(it, saf.toString()) }
                store.touchRecent(orig ?: "local:${s.name}", s.name, s.sha, null)
                if (orig == null) prefs.edit().remove("inStamp_${s.sha}").apply()
                setPdfDirty(s.sha, false); setSaveBlocked(s.sha, false); setBesides(s, store.displayName(saf))
                open(p, uri = saf, noMap = true)
            }
        }
        if (unsaved) { copy(); theirs() } else { theirs(); copy() }
        ui.button(card, L.t("Trotzdem überschreiben")) { close(); runExport(s, quiet = false, overwrite = state) }.setTextColor(Ui.NEGATIVE)
    }
}

/**
 * Ausgabe erst vollständig im Zwischenspeicher bauen ([make] schreibt in die Datei; Rückgabe = andere Erfolgsmeldung oder null),
 * dann den Speicherort wählen lassen. So geht nichts verloren, wenn Android die App während der Dateiauswahl beendet.
 */
internal fun EditorActivity.buildThenSave(s: Session, name: String, mime: String, okMsg: String, share: Boolean = false, make: (DocState, File) -> String?) {
    val pane = panes.firstOrNull { it.s === s } ?: active
    val snap = s.doc.snapshot()
    pane.setLoading(true)
    io.execute {
        val out = File(cacheDir, "pages-out-" + System.nanoTime() + "." + name.substringAfterLast('.', "bin"))
        val r = runCatching { make(snap, out) }
        main.post {
            pane.setLoading(false)
            if (isDestroyed) { out.delete(); return@post }
            r.onSuccess { msg -> if (share) { shareFile(name, out, mime); msg?.takeIf { it != okMsg }?.let { toast(it, long = true) } } else saveFileAs(name, out, mime, msg ?: okMsg) }
                .onFailure { out.delete(); android.util.Log.e("PdfCanvas", "Export $name", it); toast(L.t("Fehlgeschlagen: {0}", it.deutsch()), long = true) }
        }
    }
}

/** Fertige Datei (im Cache) an eine andere App geben (Mail, Messenger, Nextcloud …); sie wird dafür nach cache/share verschoben. */
internal fun EditorActivity.shareFile(name: String, file: File, mime: String) {
    val clean = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
    val dir = File(cacheDir, "share").apply { mkdirs() }
    // Altes aufräumen; Frisches bleibt, falls die andere App es erst später liest
    dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L) it.delete() }
    val out = File(dir, clean)
    if (!file.renameTo(out)) { file.copyTo(out, overwrite = true); file.delete() }
    val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", out)
    val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, clean.substringBeforeLast('.')).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = android.content.ClipData.newRawUri(clean, uri)
    runCatching { startActivity(Intent.createChooser(send, null)) }.onFailure { toast(L.t("Keine App zum Teilen gefunden")) }
}

/** Fertige Datei (im Cache) per Dateiauswahl speichern; danach wird sie gelöscht. Merkt sich die Datei auch über einen Neustart. */
internal fun EditorActivity.saveFileAs(name: String, file: File, mime: String = "application/pdf", okMsg: String = L.t("Gespeichert")) {
    prefs.edit().putString("pendingSave", file.path).putString("pendingSaveMsg", okMsg).apply()
    pendingPagesJob = null
    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name), REQ_PAGES)
}

/** Ergebnis der Dateiauswahl für [saveFileAs]: vorbereitete Datei hineinkopieren (auch nach einem Neustart der App). */
internal fun EditorActivity.finishPendingSave(uri: Uri?) {
    val path = prefs.getString("pendingSave", null) ?: return
    val msg = prefs.getString("pendingSaveMsg", null) ?: L.t("Gespeichert")
    prefs.edit().remove("pendingSave").remove("pendingSaveMsg").apply()
    val file = File(path)
    if (uri == null || !file.exists()) { file.delete(); return }
    io.execute {
        val r = runCatching { contentResolver.openOutputStream(uri, "wt").use { os -> requireNotNull(os) { L.t("Datei nicht beschreibbar") }; file.inputStream().use { it.copyTo(os) } } }
        // nur nach Erfolg löschen: sonst wäre die fertige Datei bei vollem Ziel weg
        if (r.isSuccess) file.delete()
        main.post { r.onSuccess { toast(msg, long = msg.length > 40) }.onFailure { toast(L.t("Fehlgeschlagen: {0}", it.deutsch()), long = true) } }
    }
}
