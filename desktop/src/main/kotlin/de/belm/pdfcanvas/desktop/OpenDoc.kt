package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Nextcloud
import de.belm.pdfcanvas.NoteMerge
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.deutsch
import java.io.File
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Ein offenes Dokument (Tab): Ansicht, Seitenbilder und alles zum Sichern. Jedes hat eigene Timer und einen eigenen Status –
 * ein Tab im Hintergrund sichert und lädt genauso hoch wie der, an dem man gerade schreibt.
 * Notizen werden 1,5 s nach der letzten Änderung gesichert (wie in der App) und beim Schließen; die PDF beim Speichern (Strg+S),
 * beim Weg in die Bibliothek und beim Schließen. WebDAV-Dokumente laden die Notizen ~15 s nach der letzten Änderung hoch.
 */
class OpenDoc(private val win: MainWindow, private val ctx: Context, private val store: Store, val session: DocSession, val pdf: PdfPages, file: File?, name: String, tools: Tools) {
    /** Datei dazu (null: vom Server) und ihr Name; „Speichern unter“ wechselt beides. */
    var file = file; private set
    var name = name; private set
    private val saveTimer = Timer(1500) { saveNow() }.apply { isRepeats = false }
    /** WebDAV: Notizen ~15 s nach der letzten Änderung hochladen (wie die App). */
    private val cloudTimer = Timer(15000) { pushNotesLater() }.apply { isRepeats = false }
    val view = PageView(session.doc, pdf, session.imgDir, tools) { changed() }
    /** Ordner der Datei bzw. auf dem Server (für den Tab). */
    val folder: String get() = file?.absoluteFile?.parent ?: ("WebDAV " + session.uri.substringAfterLast(':').substringBeforeLast('/'))
    /** Notizen ungesichert / PDF ungespeichert. */
    var dirty = false; private set
    var pdfDirty = session.pdfStale
    /** Die Datei hat nicht den Stand, der hier zu sehen ist. */
    val unsaved get() = pdfDirty || session.behind
    /** Meldung rechts neben den Tabs; das Fenster zeigt die des aktiven Dokuments. */
    var status = session.openNote?.let { L.t(it) } ?: stateText()
        set(v) { field = v; win.showStatus(this) }
    private var state = stateText()
    /** Stand in die Zeile (gesichert, ungespeichert, Server weg …). [quiet]: ein Hinweis, der inzwischen dasteht, bleibt – sonst verdrängte ihn das Sichern nach 1,5 s. */
    private fun showState(t: String, quiet: Boolean = false) { if (!quiet || status == state) status = t; state = t }
    /** Reihenfolge der Benutzung: nach dem Schließen kommt das zuletzt benutzte Dokument. */
    var used = 0
    /** Beim Weg in die Bibliothek nicht gespeichert (Frage abgebrochen, Fehler): erst beim Schließen wieder versuchen. */
    private var declined = false
    private val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)

    init {
        // Notizen von außen ersetzt: erst getipptes Feld abschließen, danach Verlauf verwerfen und neu zeichnen
        session.beforeReplace = view::beforeReplace
        session.afterReplace = { view.notesReplaced(); pdfDirty = true }
        view.onTyping = { session.edits++; saveSoon() }
        session.pending = view::putPending
        // weiterlesen, wo man aufgehört hat (wie die App: page_<sha>)
        view.startPage = prefs.getInt("page_${session.sha}", 0)
    }

    /** Frage zu diesem Dokument: erst zeigen, worum es geht (der Tab kann im Hintergrund liegen). Gibt die Nummer des Knopfs zurück. */
    private fun ask(msg: String, opts: Array<String>, first: Int, type: Int = JOptionPane.QUESTION_MESSAGE): Int {
        win.select(this)
        return JOptionPane.showOptionDialog(win, msg, "$name – PDF Canvas", JOptionPane.DEFAULT_OPTION, type, null, opts, opts[first])
    }

    /** Die geöffnete PDF bringt andere Notizen mit, ist aber nicht unsere Datei (z. B. Kopie von jemand anderem). */
    fun askOther() {
        if (session.closed) return
        if (session.newer) {
            if (ask(L.t("In dieser PDF steckt eine neuere Fassung deiner Notizen.") + "\n" + L.t("Übernehmen: Was dort dazukam oder gelöscht wurde, gilt dann auch hier."),
                    arrayOf(L.t("Übernehmen"), L.t("Meine behalten")), 0) != 0) return
        } else if (ask(L.t("In dieser PDF stecken andere Notizen als in deiner Fassung.") + "\n" + L.t("Dazunehmen fügt sie zu deinen hinzu – gelöscht wird nichts."),
                arrayOf(L.t("Meine behalten"), L.t("Dazunehmen")), 0) != 1) return
        runCatching { session.takeOther() }.onSuccess { changed(); if (session.ours) store.touchRecent(session.uri, name, session.sha) }.onFailure { status = L.t("Nicht zusammengeführt: {0}", it.deutsch()) }
    }

    /**
     * Ein anderes Programm hat Seiten dieser PDF geändert. Zu sehen ist die eigene Fassung, darin fehlt das: einmal fragen, welche man will – danach
     * fragt erst wieder das Speichern.
     */
    fun askRebuilt() {
        if (session.closed) return
        prefs.edit().putString("rebuilt_" + session.sha, session.rebuilt).apply()
        if (ask(L.t("In dieser Datei wurden woanders Seiten geändert (eingefügt, gelöscht, gedreht …). PDF Canvas kann das nicht übernehmen – beim Überschreiben ginge es verloren."),
                arrayOf(L.t("Fassung aus dem anderen Programm öffnen"), L.t("Meine behalten")), 0) == 0) win.openTheirs(this)
    }

    // ---------------------------------------------------------------- Sichern

    /** Seit wann Ungesichertes wartet: wer ohne Pause schreibt, wird trotzdem spätestens nach 15 s gesichert (wie in der App). */
    private var dirtySince = 0L
    private fun saveSoon() {
        val now = System.currentTimeMillis()
        if (!dirty) dirtySince = now
        dirty = true
        saveTimer.initialDelay = if (now - dirtySince >= 15_000) 0 else 1500
        saveTimer.restart()
    }

    fun changed() {
        session.edits++
        saveSoon(); pdfDirty = true
        showState(L.t("Nicht gespeichert"))
        win.refreshState()
        if (session.cloud) cloudTimer.restart()
    }

    /** Text zum Stand des Dokuments (wenn ein Hinweis wieder verschwindet). */
    fun stateText() = if (dirty) L.t("Nicht gespeichert") else if (unsaved) L.t("Notizen gesichert – PDF noch nicht gespeichert (Strg+S)") else L.t("Gespeichert")

    /** Notizen sichern; true = gesichert (oder nichts zu tun). Ein Fehler bleibt sichtbar stehen. */
    fun saveNow(): Boolean {
        if (!dirty) return true
        saveTimer.stop()
        return try {
            session.saveNotes(); dirty = false
            showState(stateText(), quiet = true)
            true
        } catch (e: Exception) {
            showState(L.t("Nicht gespeichert") + ": " + e.deutsch())
            // von selbst noch einmal versuchen (Platte voll, Datei kurz gesperrt)
            saveTimer.initialDelay = 10_000; saveTimer.restart()
            false
        }
    }

    /**
     * Notizen in die PDF schreiben. Beim ersten Mal für eine fremde PDF fragen: Original überschreiben oder daneben
     * „… annotiert.pdf“ (wie die App). Wurde die Datei inzwischen in einem anderen Programm geändert: fragen.
     */
    fun savePdf(): Boolean {
        val s = session
        view.commitText()
        if (s.cloud) return cloudSave()
        if (!saveNow()) return false
        val f = file ?: return false
        // nichts Neues und die PDF hat den Stand schon: Datei nicht anfassen
        if (!unsaved && !s.pdfStale && s.target.exists() && prefs.getLong("exSaved_" + s.sha, 0L).let { it > 0 && it >= store.inkSavedAt(s.sha) }) { status = L.t("Gespeichert"); return true }
        var overwrite = false
        val key = "pcTarget_" + s.sha
        // das gemerkte Ziel ist weg (verschoben, gelöscht): wieder fragen, sonst entstünde es am alten Ort neu
        var to = if (s.ours) s.target else prefs.getString(key, null)?.let { File(it) }?.takeIf { it.exists() }
        // … und liegt auch die geöffnete Datei nicht mehr da, gibt es kein „Original“ zum Überschreiben
        val gone = (to ?: f).takeIf { !it.exists() }
        if (gone != null) when (ask(L.t("„{0}“ ist nicht mehr da – umbenannt, verschoben oder gelöscht?", gone.name),
            arrayOf(L.t("Speichern unter …"), L.t("Hier neu anlegen"), L.t("Abbrechen")), 0, JOptionPane.WARNING_MESSAGE)) {
            0 -> return saveAs(gone.nameWithoutExtension, gone.parentFile)
            1 -> to = gone
            else -> return false
        }
        if (to == null) {
            var (copy, notes) = beside(f)
            to = when (askPlace(copy.name)) {
                0 -> { overwrite = s.otherNotes != null; f }
                1 -> {
                    if (notes) when (ask(L.t("„{0}“ gibt es schon, mit anderen Notizen zu dieser PDF.", copy.name),
                        arrayOf(L.t("Zusammenführen"), L.t("Anderer Name"), L.t("Abbrechen")), 0)) {
                        0 -> Unit
                        1 -> copy = Features.free(f.parentFile, copy.nameWithoutExtension, "pdf")
                        else -> return false
                    }
                    copy
                }
                else -> return false
            }
        }
        if (prefs.getString(key, null) != to.path) prefs.edit().putString(key, to.path).commit()
        if (!DocSession.samePath(s.target, to)) {
            // anderes Ziel als bisher: dessen Stand gilt (Fremdänderungen dort erst ab jetzt erkennen)
            s.target = to
            // gibt es die Datei schon, wurde sie evtl. inzwischen von einem anderen Gerät gespeichert: nie als „unser Stand“
            // annehmen – ein Merker, der nie passt, schickt das Speichern durch die Prüfung (eigene Fassung → zusammenführen,
            // fremde → fragen)
            if (to.exists()) prefs.edit().putString("exTail_" + s.sha, "").commit()
            else prefs.edit().remove("exTail_" + s.sha).commit()
        }
        return writePdf(to, overwrite)
    }

    /** Original überschreiben (0) oder daneben speichern (1)? Stecken in der PDF andere Notizen, die hier fehlen, steht es da; sie bleiben dann unter „Frühere Fassungen“. */
    private fun askPlace(beside: String): Int {
        val others = session.otherNotes?.takeIf { !session.otherTaken }
        return ask(L.t("Wohin sollen die Notizen gespeichert werden?") + "\n\n" + L.t("Daneben: {0}", beside) +
            (if (others != null) "\n" + L.t("Ersetzen: Die anderen Notizen fehlen danach in {0}.", name) else ""),
            arrayOf(if (others != null) L.t("Andere Notizen ersetzen") else L.t("Original überschreiben"), L.t("Daneben speichern"), L.t("Abbrechen")), 1)
    }

    /** „… annotiert.pdf“ neben [f]; gibt es dort schon etwas anderes unter dem Namen, der nächste freie. true: die Datei hat Notizen zu dieser PDF, die hier fehlen. */
    private fun beside(f: File): Pair<File, Boolean> {
        val name = f.nameWithoutExtension + " annotiert"; val copy = File(f.parentFile, "$name.pdf")
        if (!copy.exists()) return copy to false
        val notes = CloudDialogs.busy(win, L.t("Lese {0} …", copy.name)) { session.notesIn(copy) }.getOrNull() ?: return Features.free(f.parentFile, name, "pdf") to false
        return copy to !session.has(notes)
    }

    /** In eine andere Datei speichern; das Dokument gehört ab dann zu ihr. */
    private fun saveAs(name: String, dir: File?): Boolean {
        return writePdf(Features.target(win, ctx, store, name, "pdf", dir) ?: return false, overwrite = true, move = true)
    }

    private fun writePdf(to: File, overwrite: Boolean, move: Boolean = false): Boolean {
        val s = session
        val r = CloudDialogs.busy(win, L.t("Speichere …")) { s.savePdf(overwrite, to, move) }
        r.onSuccess {
            if (move) {
                file = to; name = to.name
                prefs.edit().putString("pcTarget_" + s.sha, to.path).commit(); store.touchRecent(s.uri, name, s.sha)
                win.refreshState()
            }
            pdfDirty = false; s.pdfStale = false; declined = false
            view.relayout()
            status = (s.openNote?.let { L.t(it) + " · " } ?: "") + L.t("Gespeichert: {0}", to.name)
            return true
        }
        val e = r.exceptionOrNull()!!; val changed = e is TargetChangedPc
        if (!changed) e.printStackTrace()
        return when (ask(if (changed) L.t("Die PDF wurde inzwischen in einem anderen Programm geändert.")
                else L.t("PDF nicht gespeichert") + " (" + to.name + "): " + e.deutsch() + "\n" + L.t("Deine Notizen sind in der App gesichert."),
            arrayOf(if (changed) L.t("Überschreiben") else L.t("Nochmal versuchen"), L.t("Als Kopie speichern"), L.t("Abbrechen")), if (changed) 1 else 0, JOptionPane.WARNING_MESSAGE)) {
            0 -> writePdf(to, overwrite || changed, move)
            1 -> saveAs(to.nameWithoutExtension + " (" + L.t("Kopie") + ")", to.parentFile)
            else -> { status = L.t("Nicht gespeichert") + if (changed) "" else ": " + e.deutsch(); false }
        }
    }

    // ---------------------------------------------------------------- WebDAV

    /** Ansicht nach Übernehmen/Zusammenführen auffrischen (Oberflächen-Thread). */
    private fun refreshAfter(r: CloudSync.Sync) {
        when (r) {
            CloudSync.Sync.ADOPTED, CloudSync.Sync.MERGED -> {
                view.relayout(); pdfDirty = true
                status = if (r == CloudSync.Sync.MERGED) L.t("Änderungen vom anderen Gerät eingearbeitet") else L.t("Neuere Notizen vom WebDAV-Server geladen")
            }
            // liegt der Tab im Hintergrund, erst fragen, wenn man ihn wieder ansieht ([shown] gleicht dann erneut ab)
            CloudSync.Sync.CLASH -> if (win.isShown(this)) askClash(pdfOnly = false, saving = false) else lastSync = 0
            else -> Unit
        }
    }

    /** Abgleich ging nicht – mit Grund: keine Verbindung ist etwas anderes als ein geändertes Passwort oder ein voller Server. */
    internal fun offline(e: Throwable) { offline = true; showState("WebDAV: " + e.deutsch() + " – " + L.t("Notizen sind hier gesichert")) }
    private var offline = false
    /** Der Server hat geantwortet: die Meldung von vorhin gilt nicht mehr. */
    private fun online() { if (offline) { offline = false; showState(stateText(), quiet = true) } }

    /** Zwei-Fassungen-Frage offen: nicht erneut abgleichen/fragen, bis entschieden ist. */
    private var clashPending = false
    private var lastSync = 0L

    /** Wieder im Bild (Tab gewählt, Fenster nach vorn geholt): am Server könnte inzwischen das Tablet gespeichert haben. */
    fun shown() { if (session.cloud && System.currentTimeMillis() - lastSync > 30_000) syncLater() }

    fun syncLater() {
        if (clashPending) return
        lastSync = System.currentTimeMillis()
        win.cloudIo.execute {
            val r = runCatching { CloudSync.syncNotes(session, session.dirty()) }
            SwingUtilities.invokeLater { if (!session.closed) r.onSuccess { online(); refreshAfter(it) }.onFailure(::offline) }
        }
    }

    private fun pushNotesLater() {
        saveNow()
        win.cloudIo.execute {
            val ok = runCatching { CloudSync.pushNotes(session) }
            SwingUtilities.invokeLater {
                if (session.closed) return@invokeLater
                ok.onSuccess { up -> online(); if (!up && !clashPending) syncLater() }.onFailure(::offline)
            }
        }
    }

    /** Zwei Fassungen, die sich nicht von selbst zusammenführen lassen: fragen (wie showClash in der App). [saving]: beim Speichern gefragt – true = danach ist gespeichert. */
    private fun askClash(pdfOnly: Boolean, saving: Boolean, foreign: String? = null): Boolean {
        if (clashPending) return false
        clashPending = true
        val go = try { if (pdfOnly) askPdfClash(foreign) else askNotesClash() } finally { clashPending = false }
        if (go == Go.NO) return false
        if (saving) return cloudSave(force = go == Go.REPLACE)
        if (go == Go.KEEP) pushNotesLater()   // nur ein Abgleich: die Notizen hoch, die PDF erst beim Speichern
        return true
    }

    /** Antwort auf „zwei Fassungen“: abgebrochen oder fehlgeschlagen · zusammengeführt (oder die vom Server genommen) · die Notizen hier gelten · auch die PDF dort ersetzen. */
    private enum class Go { NO, MERGED, KEEP, REPLACE }

    private fun askNotesClash(): Go {
        val s = session
        val pick = ask(L.t("Auf dem Server liegen andere Notizen als hier (zwei Fassungen)."), arrayOf(L.t("Zusammenführen"), L.t("Diese hier behalten"), L.t("Die vom Server")), 0, JOptionPane.WARNING_MESSAGE)
        when (pick) {
            0 -> CloudDialogs.busy(win, L.t("Führe zusammen …")) { CloudSync.mergeRemote(s) }
            1 -> CloudDialogs.busy(win, L.t("Verbinde …")) { CloudSync.keepMine(s) }
            2 -> CloudDialogs.busy(win, L.t("Lade vom Server …")) { CloudSync.takeRemote(s) }
            else -> return Go.NO
        }.onFailure { offline(it); return Go.NO }
        if (pick != 1) refreshAfter(if (pick == 0) CloudSync.Sync.MERGED else CloudSync.Sync.ADOPTED)
        return if (pick == 1) Go.KEEP else Go.MERGED
    }

    /** [foreign]: siehe [Nextcloud.Clash.foreign] – dann gleich die zweite Frage. */
    private fun askPdfClash(foreign: String?): Go {
        val s = session; var other = foreign
        if (other == null) {
            val r = ask(L.t("Die PDF auf dem Server wurde inzwischen in einem anderen Programm geändert."), arrayOf(L.t("Übernehmen und speichern"), L.t("Diese hier behalten"), L.t("Abbrechen")), 0, JOptionPane.WARNING_MESSAGE)
            if (r != 0) return if (r == 1) Go.REPLACE else Go.NO
            other = CloudDialogs.busy(win, L.t("Führe zusammen …")) { CloudSync.mergePdf(s) }.getOrElse { offline(it); return Go.NO } ?: return Go.MERGED
        }
        // ersetzt wäre sie weg: Vorschlag ist daneben (wenn es nicht schon die Kopie ist), sonst Abbrechen
        val beside = Nextcloud.link(ctx, s.sha)?.mode == Nextcloud.Mode.ORIGINAL
        val r = ask(L.t("Was dort geändert wurde, lässt sich nicht übernehmen (andere PDF, Stempel oder Ähnliches)."),
            listOfNotNull(L.t("Daneben speichern").takeIf { beside }, L.t("Überschreiben"), L.t("Abbrechen")).toTypedArray(), if (beside) 0 else 1, JOptionPane.WARNING_MESSAGE)
        if (beside && r == 0) return if (CloudDialogs.busy(win, L.t("Verbinde …")) { Nextcloud.chooseMode(ctx, s.sha, Nextcloud.Mode.COPY) }.onFailure(::offline).isSuccess) Go.MERGED else Go.NO
        if (r != (if (beside) 1 else 0)) return Go.NO
        Nextcloud.pdfKnown(ctx, s.sha, other)
        return Go.REPLACE
    }

    /** PDF + Notizen auf den Server (beim ersten Mal fragen: Original überschreiben oder „… annotiert.pdf“ daneben). [merged]: gerade schon zusammengeführt – noch eine zweite Fassung wird gefragt. */
    private fun cloudSave(force: Boolean = false, merged: Boolean = false): Boolean {
        val s = session
        if (!saveNow()) return false
        var replace = force
        if (CloudSync.needsMode(ctx, s.sha)) {
            val mode = when (askPlace(name.removeSuffix(".pdf") + " annotiert.pdf")) {
                // PDF mit fremden Notizen: dass sie ersetzt werden, stand gerade da
                0 -> { replace = replace || s.otherNotes != null; Nextcloud.Mode.ORIGINAL }
                1 -> Nextcloud.Mode.COPY; else -> return false
            }
            CloudDialogs.busy(win, L.t("Verbinde …")) { Nextcloud.chooseMode(ctx, s.sha, mode) }
                // ohne gemerktes Ziel nicht hochladen: es wäre offen, welche Datei überschrieben wird
                .onFailure { status = L.t("Nicht hochgeladen ({0}) – Notizen sind hier gesichert", it.deutsch()); return false }
        }
        val r = CloudDialogs.busy(win, L.t("Speichere auf dem Server …")) { CloudSync.pushPdf(s, replace) }
        r.onSuccess { pdfDirty = false; status = L.t("Gespeichert") + " (WebDAV)"; return true }
        val e = r.exceptionOrNull()!!
        if (e is Nextcloud.Clash) {
            // nur die Notizen kollidieren und der gemeinsame Stand ist bekannt: zusammenführen, dann noch einmal speichern
            if (!e.pdfOnly && !merged && NoteMerge.hasBase(ctx, s.sha)) {
                val m = CloudDialogs.busy(win, L.t("Führe zusammen …")) { CloudSync.mergeRemote(s) }
                if (m.isSuccess) { refreshAfter(CloudSync.Sync.MERGED); return cloudSave(replace, merged = true) }
            }
            return askClash(e.pdfOnly, saving = true, foreign = e.foreign)
        }
        status = L.t("Nicht hochgeladen ({0}) – Notizen sind hier gesichert", e.deutsch())
        return false
    }

    // ---------------------------------------------------------------- Schließen

    /** Für die Kachel in der Bibliothek („S. 12/40“), und beim nächsten Öffnen geht es dort weiter (Schlüssel wie in der App). */
    private fun rememberPage() = prefs.edit().putInt("page_${session.sha}", view.lastPage).putInt("pages_${session.sha}", view.pageCount).apply()

    /**
     * Weg in die Bibliothek (der Tab bleibt offen): PDF gleich speichern, sonst sähe das Tablet im gemeinsamen Ordner den alten
     * Stand. WebDAV braucht das nicht, dort gehen die Notizen von selbst hoch.
     */
    fun park() {
        view.settle(); saveNow(); rememberPage()
        if (!session.cloud && pdfDirty && !declined) declined = !savePdf()
    }

    /** Vor dem Schließen alles sichern, notfalls fragen; false = offen lassen. */
    fun mayClose(): Boolean {
        view.settle()
        val notesOk = saveNow()
        if (notesOk && (!pdfDirty || savePdf())) return true
        win.select(this)
        val kept = notesOk && !dirty
        // Vorgabe (Enter) ist, was nichts verliert
        return ask(if (kept) L.t("Die PDF ist nicht gespeichert (die Notizen bleiben in PDF Canvas erhalten). Trotzdem schließen?")
            else L.t("Die letzten Notizen ließen sich NICHT sichern und gehen beim Schließen verloren. Trotzdem schließen?"),
            arrayOf(L.t("Offen lassen"), L.t("Trotzdem schließen")), if (kept) 1 else 0, if (kept) JOptionPane.QUESTION_MESSAGE else JOptionPane.WARNING_MESSAGE) == 1
    }

    /** Endgültig zu (nach [mayClose]): Timer aus, Seite merken, Sperre frei. */
    fun close() {
        saveNow(); saveTimer.stop(); cloudTimer.stop(); dirty = false
        rememberPage()
        pdf.close(); session.close()
    }
}
