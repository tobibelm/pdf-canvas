package de.belm.pdfcanvas

import de.belm.pdfcanvas.EditorActivity.Companion.unsaved
import android.content.Intent
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.PopupWindow
import de.belm.pdfcanvas.EditorActivity.Companion.REQ_OPEN
import de.belm.pdfcanvas.EditorActivity.Pane
import de.belm.pdfcanvas.EditorActivity.Session
import java.io.File
import org.json.JSONObject

// EditorActivity: Dokumente öffnen, Notizen abgleichen, Tabs und geteilte Ansicht.

/**
 * Dokument in einem Fenster öffnen: aus der Bibliothek ([sha]), per Datei ([uri]) oder
 * aus der Nextcloud ([ncFile] + [ncPath]). Das vorherige Dokument des Fensters wird gespeichert.
 */
internal fun EditorActivity.open(pane: Pane, sha: String? = null, uri: Uri? = null, ncFile: File? = null, ncPath: String? = null,
                 ncEtag: String? = null, noMap: Boolean = false, ncAcc: String = "") {
    if (sha != null) panes.firstOrNull { it !== pane && it.s?.sha == sha }?.let {
        toast(L.t("„{0}“ ist schon im anderen Fenster offen", nameOf(sha))); activate(it); return
    }
    if (sha != null && pane.s?.sha == sha) return
    val prevSha = pane.s?.sha
    closeSession(pane)
    // was im anderen Fenster offen ist, darf das Laden nicht anfassen (dessen Speichern überschriebe es gleich wieder)
    val elsewhere = panes.mapNotNull { it.s?.sha }.toSet()
    openElsewhere = elsewhere
    pane.setLoading(true)
    val gen = ++pane.loadGen
    if (loader.isShutdown) return   // Activity schon beendet
    loader.execute {
        try {
            otherNotes = null; rebuilt = null
            val t0 = android.os.SystemClock.elapsedRealtime()
            // Zeiten der einzelnen Schritte fürs Log (langsames Öffnen eingrenzen)
            var tl = t0; val laps = StringBuilder()
            fun lap(n: String) { val t = android.os.SystemClock.elapsedRealtime(); laps.append(' ').append(n).append(' ').append(t - tl); tl = t }
            // Ladeanzeige: laufenden Schritt melden (gedrosselt – das Kopieren meldet jeden Block)
            var stepText = ""; var stepAt = 0L
            fun step(text: String, frac: Float = -1f) {
                val now = android.os.SystemClock.uptimeMillis()
                if (text == stepText && frac < 1f && now - stepAt < 80) return
                stepText = text; stepAt = now
                main.post { if (gen == pane.loadGen) pane.setProgress(L.t(text), frac) }
            }
            fun sizeIn(stamp: String?) = stamp?.substringBefore(':')?.toLongOrNull() ?: -1L
            /** Gespeicherte Datei (z. B. über die Nextcloud-App von einem anderen Gerät geändert): mitgereiste Notizen übernehmen. */
            fun readSaved(s0: String) {
                val eu = store.recent(s0)?.exportUri?.takeIf { !ncLinked(s0) }?.let(Uri::parse) ?: return
                // nur wenn sie sich seit dem letzten Blick erkennbar geändert hat. Ohne Stempel (Anbieter liefert keinen)
                // nicht jedes Mal komplett einlesen – das kostete bei jedem Öffnen Sekunden (PDFBox).
                val st = fileStamp(eu)
                if (st == null || st == prefs.getString("exStamp_$s0", null)) return
                runCatching {
                    // offline hängt der Anbieter (z. B. Nextcloud-App) gern: dann einfach die eigene Fassung öffnen
                    val imp = importWatched(eu, sizeIn(st), 10_000) { step("Datei lesen", it) }
                    // nur wenn die Datei als dieses Dokument erkannt wurde, sind ihre Änderungen übernommen. Sonst (anderes
                    // Programm hat sie neu geschrieben, Lesefehler) bleibt der alte Stand gemerkt – Speichern fragt dann
                    // statt die fremden Änderungen still zu überschreiben
                    // (Stand der gelesenen Bytes, nicht der Datei jetzt: während des Einlesens kann eine neuere ankommen)
                    val read = tailStamp(store.pdfFile(imp))
                    val ours = imp == s0 || originalOf(imp, null, s0) { step("Datei prüfen") } == s0
                    val taken = ours && takenOver(s0, imp)
                    // nicht übernommen: „unbekannt“ – das nächste Speichern fragt
                    prefs.edit().putString("exTail_$s0", if (taken) read else "").apply()
                    // erst nach erfolgreichem Lesen merken – sonst würde ein Abbruch (offline, Zeitüberschreitung) nie nachgeholt;
                    // gerade im anderen Fenster offen (nichts übernommen), oder es steht noch eine Frage dazu aus: beim nächsten Öffnen noch einmal einlesen
                    if (taken || s0 !in elsewhere && rebuilt == null) prefs.edit().putString("exStamp_$s0", st).apply()
                }
            }
            var reachable = true
            // eben geschlossene Notizen erst fertig schreiben, sonst liest das Öffnen den alten Stand
            runCatching { inkIo.submit(Runnable {}).get() }
            lap("warten")
            val s: String = when {
                sha != null -> sha.also { s0 ->
                    store.recent(s0)?.let { r -> store.touchRecent(r.uri, r.name, s0); readSaved(s0) }
                }
                ncFile != null && ncPath != null -> {
                    val imported = store.importFile(ncFile) { step("Wird kopiert", it) }
                    ncFile.delete()
                    val src = if (noMap) null else originalOf(imported, ncPath, Nextcloud.shaFor(this, ncPath, ncAcc), ncAcc, ncEtag,
                        home = { h -> Nextcloud.link(this, h)?.let { it.acc == ncAcc && it.target == ncPath } == true }) { step("Datei prüfen") }
                    val it = src ?: imported
                    if (it in elsewhere) throw AlreadyOpen(it, nameOf(it))
                    val name = ncPath.substringAfterLast('/')
                    val linked = Nextcloud.link(this, it)
                    // dasselbe Dokument ist schon mit einem anderen Konto verknüpft: diese Verknüpfung nicht überschreiben
                    // (sonst gingen deren Stand und Speicherziel verloren) – gespeichert wird weiter dorthin
                    val other = linked != null && linked.acc != ncAcc
                    val old = linked?.takeIf { l -> l.acc == ncAcc }
                    val taken = takenOver(it, imported)
                    // andere Notizen als hier: diese Datei weder zum Speicherziel noch zum Eintrag des eigenen Dokuments machen
                    val foreign = src != null && !taken && old?.path != ncPath && old?.target != ncPath && store.recent(it) != null
                    val known = ncEtag.takeIf { taken }   // nicht übernommen: beim Speichern fragen
                    if (other) main.post { toast(L.t("Schon verknüpft mit „{0}“ – speichert weiter dorthin", Nextcloud.accountName(this, linked!!.acc)), long = true) }
                    else when {
                        foreign -> Unit   // auch nicht verknüpfen: „Original überschreiben“ träfe sonst die fremde Datei
                        // annotierte Kopie geöffnet: Verknüpfung zum Original behalten bzw. herleiten
                        src != null && name.endsWith(" annotiert.pdf") -> if (old == null) Nextcloud.setLink(this, it,
                            Nextcloud.Link(ncPath.removeSuffix(" annotiert.pdf") + ".pdf", Nextcloud.Mode.COPY, known, acc = ncAcc))
                        // überschriebenes Original
                        src != null -> if (old?.path != ncPath) Nextcloud.setLink(this, it,
                            Nextcloud.Link(ncPath, Nextcloud.Mode.ORIGINAL, known, origEtag = known, acc = ncAcc))
                        old?.path == ncPath -> { old.origEtag = ncEtag; Nextcloud.setLink(this, it, old) }
                        else -> Nextcloud.setLink(this, it, Nextcloud.Link(ncPath, origEtag = ncEtag, acc = ncAcc))
                    }
                    store.touchRecent(store.recent(it)?.uri?.takeIf { foreign } ?: Nextcloud.recentUri(ncAcc, ncPath), store.recent(it)?.name ?: name.removeSuffix(" annotiert.pdf").let { n -> if (n.endsWith(".pdf")) n else "$n.pdf" }, it)
                    it
                }
                uri != null -> {
                    store.takePermission(uri, write = true); store.takePermission(uri)
                    // schon einmal geöffnet und seitdem unverändert: nicht wieder kopieren und einlesen (bei großen Skripten Sekunden)
                    val st = fileStamp(uri)
                    val known = if (noMap || st == null) null else store.recents().firstOrNull { it.uri == uri.toString() }
                        ?.takeIf { prefs.getString("inStamp_${it.sha}", null) == st && store.pdfFile(it.sha).exists() }
                    // schon einmal geöffnet: diese Fassung liegt in der App – Rückfall, wenn die Datei gerade nicht erreichbar ist
                    val prev = store.recents().firstOrNull { it.uri == uri.toString() }?.takeIf { store.pdfFile(it.sha).exists() }
                    var offline: Store.Recent? = null
                    if (known != null) { store.touchRecent(known.uri, known.name, known.sha); known.sha } else {
                        val name = timedOrNull(3000) { store.displayName(uri) } ?: prev?.name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Dokument.pdf"
                        val imported: String? = try {
                            importWatched(uri, sizeIn(st), if (prev != null) 12_000 else 30_000) { step("Wird kopiert", it) }
                        } catch (e: Exception) {
                            // offline (z. B. „Öffnen mit“ aus der Nextcloud-App ohne Netz): letzte Fassung aus der App, sonst gleichnamige
                            // (die Größe muss passen: „Übung 1.pdf“ gibt es in jedem Fach)
                            offline = prev ?: store.recents().filter { it.name == name && store.pdfFile(it.sha).exists() && sizeFits(it, sizeIn(st)) }.singleOrNull()
                            if (offline == null) throw java.io.IOException(
                                if (e is Stalled) L.t("Datei kommt nicht an – offline? Einmal mit Netz öffnen, danach geht es auch ohne.")
                                else L.t("Datei lässt sich nicht lesen: {0}", e.deutsch()), e)
                            null
                        }
                        val off = offline
                        if (off != null) {
                            reachable = false
                            main.post { toast(if (prev != null || st != null) L.t("Datei gerade nicht erreichbar (offline?) – letzte Fassung aus PDF Canvas geöffnet")
                                else L.t("Datei gerade nicht erreichbar (offline?) – gleichnamiges Dokument aus PDF Canvas geöffnet"), long = true) }
                            store.touchRecent(off.uri, off.name, off.sha)
                            off.sha
                        } else {
                            val imp = imported!!
                            val read = tailStamp(store.pdfFile(imp))   // Stand der gelesenen Bytes
                            // auch die eigene gespeicherte Datei (Speicherziel), z. B. über einen Dateimanager geöffnet: dann zählt ihr
                            // Notizen-Stand (sonst würden die Notizen eines anderen Geräts darin übergangen und beim Speichern überschrieben)
                            val guess = store.recents().firstOrNull { r -> r.uri == uri.toString() || r.exportUri == uri.toString() }?.sha
                            val it = (if (noMap) null else originalOf(imp, null, guess, home = { h -> store.recent(h)?.exportUri == uri.toString() }) { step("Datei prüfen") }) ?: imp
                            // vor dem Merken des Dateistands: sonst würde die Datei später nicht mehr eingelesen
                            if (it in elsewhere) throw AlreadyOpen(it, nameOf(it))
                            // die eigene, von PDF Canvas gespeicherte Datei: wieder dorthin speichern, ohne neu zu fragen. Eine fremde
                            // annotierte Kopie derselben Vorlage (z. B. von Kommilitonen) wird NICHT zum Speicherziel – sonst überschriebe
                            // das nächste Speichern deren Notizen mit den eigenen
                            // (nicht „schon einmal von hier geöffnet“: auch die fremde Kopie steht nach dem ersten Öffnen in der Liste)
                            // ownSha_ setzt nur das eigene Speichern (exSha_ setzt originalOf() auch beim bloßen Öffnen – taugt nicht als Beweis)
                            val mine = it != imp && (store.recent(it)?.exportUri == uri.toString() || prefs.getString("ownSha_$it", null) == imp)
                            val target = if (mine && canWrite(uri)) uri.toString() else store.recent(it)?.exportUri
                            // Kopie mit anderen Notizen: der Eintrag zeigt weiter auf die eigene Datei – sonst überschriebe „Original
                            // überschreiben“ (oder löschte „Datei löschen“) die fremde
                            val foreign = !mine && !takenOver(it, imp) && store.recent(it) != null
                            store.touchRecent(store.recent(it)?.uri?.takeIf { foreign } ?: uri.toString(), store.recent(it)?.name ?: name, it, target)
                            // eingelesen und zugleich Speicherziel: dieser Stand der Datei ist übernommen (sonst „unbekannt“: Speichern fragt)
                            if (target == uri.toString()) prefs.edit().putString("exTail_$it", if (takenOver(it, imp)) read else "").apply()
                            if (!noMap && st != null && !foreign && rebuilt == null) prefs.edit().putString("inStamp_$it", st).apply {
                                // dieselbe Datei ist auch das Speicherziel: beim nächsten Öffnen aus der Bibliothek nicht noch einmal einlesen
                                if (target == uri.toString()) putString("exStamp_$it", st)
                            }.apply()
                            it
                        }
                    }
                }
                else -> throw IllegalArgumentException(L.t("Keine Datei übergeben"))
            }
            if (s in elsewhere) throw AlreadyOpen(s, nameOf(s))
            // Original aus dem Ordner geöffnet: die daneben gespeicherte Fassung kann neuere Notizen eines anderen Geräts enthalten
            if (sha == null && uri != null && reachable && store.recent(s)?.exportUri != uri.toString()) readSaved(s)
            lap("datei")
            // Notizen aus der Nextcloud: nur wenn hier noch keine sind, vorab holen. Sonst gleicht syncNotes sie nach dem
            // Anzeigen im Hintergrund ab – das Öffnen wartet nicht aufs Netz.
            val linked = ncLinked(s)
            var pulled = false
            // nur beim ersten Öffnen aufs Netz warten: danach (z. B. Heft noch ohne Notizen) gleicht syncNotes im Hintergrund ab –
            // sonst kostete jeder Tabwechsel die Antwortzeit des Servers
            // (Anmerkungen aus der Vorlage zählen nicht als eigene Notizen: die bringt der Stand vom Server auch mit)
            if (linked && (!store.hasInk(s) || store.ownInk(s) == null) && !prefs.getBoolean("ncPulled_$s", false)) {
                step("Notizen holen")
                runCatching {
                    Nextcloud.pullInk(this, s, imgDir)?.let { remote ->
                        // eine fast leere Datei (Papier, Leinwand …) kann es schon geben: vorher sichern
                        if (store.inkJson(s) != null) store.backupInk(s)
                        store.parseInk(remote.json)   // unlesbar → wirft, hier bleibt alles
                        store.saveInk(remote.json, s)
                        Nextcloud.markSynced(this, s, remote.etag, remote.saved, json = remote.json)
                    }
                    pulled = true
                    prefs.edit().putBoolean("ncPulled_$s", true).apply()
                }
            }
            lap("cloud")
            // die Notiz-Datei nur einmal lesen (bei vollen Skripten viele MB)
            var inkText = store.inkJson(s)
            if (AnnotImport.prepare(this, store, s, prefs.getBoolean("annotEmbed", false), inkText) { step("Anmerkungen lesen") }) inkText = store.inkJson(s)
            lap("anmerkungen")
            // eben erst geschlossen und seitdem unverändert: schon ausgewertet im Speicher
            // genau der Inhalt, den die Sitzung zuletzt geschrieben hat? (SHA-256 statt einer zweiten Kopie im Speicher)
            val inkSha = inkText?.let { textSha(it) }
            // Notizen ließen sich zuletzt nicht sichern: deren Stand im Speicher ist der neueste – nicht die ältere Datei laden
            // (beim Übernehmen austragen: sonst nähme ein späteres Neuladen – nach Zusammenführen/Abgleich – wieder diesen alten Stand)
            // (erst austragen, wenn der Stand wirklich übernommen ist – bricht das Öffnen ab, bleibt er für den nächsten Versuch)
            val failed = unsaved[s]?.takeIf { !it.superseded }
            val reuse = parked?.takeIf { pk -> pk.session.sha == s && !pk.session.superseded && inkSha != null && pk.session.lastSha == inkSha }
                ?: failed?.let { EditorActivity.Parked(it, it.doc) }
            parked = null
            // … sonst schon auswerten, während die PDF geöffnet wird
            val parsed = if (reuse != null) null else inkText?.let { t ->
                java.util.concurrent.FutureTask(java.util.concurrent.Callable { store.parseInk(t) }).also { Thread(it, "ink-parse").start() }
            }
            val textDir = File(filesDir, "text").apply { mkdirs() }
            step("PDF wird geöffnet")
            val r = PageRenderer.open(store.shownPdf(s), File(textDir, "$s.sizes")) { i, n -> step("Seiten lesen", i / n.toFloat()) }
            lap("pdf")
            var idx0: DocIndex? = null
            // schlägt danach etwas fehl (Notizen unlesbar), PDF und Index wieder schließen – sonst bliebe die Datei offen
            val ink = try {
                idx0 = DocIndex(this, store.pdfFile(s), File(textDir, "$s.json"))
                lap("index")
                step("Notizen laden")
                reuse?.doc?.takeIf { it.pageCount == r.pageCount } ?: store.loadInk(s, r.pageCount, parsed?.let { p -> { p.get() } })
            } catch (e: Throwable) { runCatching { r.close() }; runCatching { idx0?.close() }; throw e }
            val idx = idx0!!
            lap("notizen")
            val startJson = inkText
            val startStamp = jsonStamp(inkText)
            val others = otherNotes; val built = rebuilt
            android.util.Log.i("PdfCanvas", "open ${tl - t0} ms:$laps")
            main.post {
                if (gen != pane.loadGen) { r.close(); idx.close(); return@post }
                if (isDestroyed || isFinishing || pane !in panes) { r.close(); idx.close(); return@post }
                if (panes.any { it !== pane && it.s?.sha == s }) {
                    r.close(); idx.close()
                    if (!isDestroyed) {
                        openFailed(pane, prevSha, L.t("„{0}“ ist schon im anderen Fenster offen", nameOf(s)), null)
                        panes.firstOrNull { it !== pane && it.s?.sha == s }?.let { activate(it) }
                    }
                    return@post
                }
                val session = Session(s, nameOf(s), r, ink, idx, startJson, reuse?.session?.textCache?.takeIf { ink === reuse.doc } ?: PageTextCache())
                pane.s = session
                // eigene Seitenfarbe dieser PDF (sonst die allgemeine)
                pane.view.night = paperNightFor(pane)
                session.lastSha = inkSha
                // übernommener, ungesicherter Stand: gleich noch einmal sichern
                if (failed != null && ink === failed.doc) { unsaved.remove(s, failed); session.inkDirty = true; main.post { saveInk(session) } }
                pane.setLoading(false)
                pane.view.history = if (histStamp[s] == startStamp) histories.getOrPut(s) { History() } else History().also { histories[s] = it }
                histStamp[s] = startStamp
                pane.view.textSource = { src, cb -> idx.charBoxes(src, cb) }
                pane.view.textPrefetch = { srcs, cb -> idx.prefetchBoxes(srcs, cb) }
                pane.view.setDocument(r, ink, prefs.getInt("page_$s", 0))
                // für die Kachel in der Bibliothek: „S. 12/40“
                prefs.edit().putInt("pages_$s", pane.view.pageCount).apply()
                pane.view.inputLocked = false
                // Suchtext schon jetzt im Hintergrund lesen – dann ist die Suche sofort da
                // nicht gleichzeitig mit einem laufenden PDF-Export (beide brauchen viel Speicher) – dann etwas später
                lateinit var texts: Runnable
                texts = Runnable { if (pane.s === session) { if (exporting.isEmpty()) idx.startTexts() else main.postDelayed(texts, 3000) } }
                main.postDelayed(texts, 2200)
                if (s !in tabs) { tabs.add(s); saveTabs() }
                // älteres Heft ohne gemerktes Papier: nachsehen, ob die PDF nur das Muster trägt
                if (ink.paper == null && isOwn(s)) io.execute {
                    val plain = runCatching { PdfMaker.isPatternOnly(this, store.pdfFile(s)) }.getOrDefault(false)
                    main.post { session.patternOnly = plain }
                }
                if (uploadAfterOpen) { uploadAfterOpen = false; pane.view.post { uploadToNextcloud(session) } }
                updateLabel(pane); updateUndo(); updateSaveBadge()
                // Handschrift durchsuchbar machen (nur geänderte Seiten, im Hintergrund)
                scheduleInkIndex(session, 4000)
                if (linked && !pulled) syncNotes(pane, session)
                // die PDF auf dem Server mit Firefox/Xodo am PC bearbeitet? Dann diese Änderungen übernehmen
                if (linked) syncPdf(pane, session)
                val then = pane.onLoaded.toList(); pane.onLoaded.clear()
                then.forEach { it() }
                if (others != null) askOther(session, others)
                else if (built != null) askRebuilt(session, built, server = ncFile != null)
                // „PDF wartet auf dich“: jetzt fragen – oder nachholen, wenn beim Öffnen schon alles übernommen wurde (nur nicht erreichbar: nicht jedes Mal).
                // Hinter syncPdf in derselben Warteschlange; führt der Abgleich gerade zusammen, folgt die PDF danach von selbst
                else if (then.isEmpty() && pdfDirty(s) && saveBlocked(s) && !prefs.getBoolean("saveLost_$s", false) && hasTarget(s))
                    io.execute { main.post { if (!session.gone && !session.superseded) runExport(session, quiet = true) } }
            }
        } catch (e: AlreadyOpen) {
            main.post {
                if (isDestroyed || gen != pane.loadGen) return@post   // inzwischen etwas anderes geöffnet
                openFailed(pane, prevSha, e.message!!, null)
                panes.firstOrNull { it !== pane && it.s?.sha == e.sha }?.let { activate(it) }
            }
        } catch (e: Exception) {
            main.post {
                if (isDestroyed || gen != pane.loadGen) return@post   // inzwischen etwas anderes geöffnet
                openFailed(pane, prevSha, if (e is InkUnreadable) e.message!! else L.t("PDF lässt sich nicht öffnen: {0}", e.deutsch()), e)
            }
        }
    }
}

/**
 * Öffnen ging schief: vorheriges Dokument des Fensters wieder öffnen, sonst das zweite Fenster schließen,
 * sonst (einziges Fenster, nichts offen) zurück zur Bibliothek.
 */
internal fun EditorActivity.openFailed(pane: Pane, prevSha: String?, msg: String, e: Exception?) {
    pane.setLoading(false)
    if (pane !in panes || pane.s != null) { toast(msg, long = true); return }
    pane.onLoaded.clear()
    // Notizen unlesbar: gleich hier eine frühere Fassung anbieten (die unlesbare Datei bleibt als Kopie erhalten)
    val versions = (e as? InkUnreadable)?.let { store.versions(it.sha) }.orEmpty()
    if (e is InkUnreadable && versions.isNotEmpty()) {
        val fmt = java.text.SimpleDateFormat(if (L.en) "MMM d, yyyy, HH:mm" else "d. MMM yyyy, HH:mm", L.locale)
        var restoring = false
        ui.dialog(L.t("Notizen nicht lesbar"), width = 400) { c, close ->
            ui.hint(c, L.t("{0}. Du kannst eine frühere Fassung laden – die unlesbare Datei wird vorher als Kopie aufgehoben.", msg))
            for ((ts, f) in versions) ui.listRow(c, R.drawable.ic_undo, fmt.format(java.util.Date(ts)), "${f.length() / 1024} KB") {
                restoring = true; close()
                pane.setLoading(true)
                Thread({
                    // die jetzige Datei vorher sichern – vielleicht war sie gar nicht kaputt (dann bleibt sie in „Frühere Fassungen“)
                    // erst lesen und prüfen (eine halb geschriebene Sicherung wäre wieder unlesbar); neuer Stempel, sonst hielte
                    // der Abgleich die geladene Fassung für alt und ersetzte sie durch die vom Server
                    val ok = runCatching {
                        val text = store.restamped(f.readText(), e.sha)
                        store.backupInk(e.sha, replaced = true); store.saveInk(text, e.sha)
                    }.isSuccess  // erst lesen: das Sichern räumt alte Fassungen auf
                    main.post {
                        if (isDestroyed) return@post
                        if (ok) { toast(L.t("Frühere Fassung geladen")); open(pane, sha = e.sha) }
                        else openFailed(pane, prevSha, L.t("Frühere Fassung nicht lesbar"), null)
                    }
                }, "restore-version").start()
            }
            ui.divider(c)
            ui.listRow(c, R.drawable.ic_close, L.t("Nicht jetzt"), null) { close() }
        }.setOnDismissListener { if (!restoring && !isDestroyed) openFailed(pane, prevSha, msg, null) }
        return
    }
    when {
        prevSha != null && store.pdfFile(prevSha).exists() && panes.none { it.s?.sha == prevSha } -> {
            toast(msg, long = true); open(pane, sha = prevSha)
        }
        panes.size > 1 -> { toast(msg, long = true); closeSplit(pane) }
        else -> ui.dialog(L.t("PDF lässt sich nicht öffnen")) { c, close ->
            ui.hint(c, e?.deutsch() ?: msg)
            ui.button(c, L.t("Zurück"), primary = true) { close(); finish() }
        }.setOnDismissListener { if (!isFinishing) finish() }
    }
}

/**
 * Größe + Änderungszeit einer Datei (null, wenn der Anbieter das nicht liefert oder nicht antwortet – offline hängt
 * z. B. die Nextcloud-App bei der Abfrage, darum mit Zeitlimit).
 */
/** Kann [r] die Datei mit [size] Bytes sein – so groß wie sein Original, die eingelesene oder die gespeicherte Fassung? -1 (unbekannt): ja. */
internal fun EditorActivity.sizeFits(r: Store.Recent, size: Long) = size < 0 || size == store.pdfFile(r.sha).length() ||
    listOf("inStamp_", "exStamp_").any { prefs.getString(it + r.sha, null)?.substringBefore(':')?.toLongOrNull() == size }

internal fun EditorActivity.fileStamp(u: Uri): String? = timedOrNull(4000) { fileStampNow(u) }

private fun EditorActivity.fileStampNow(u: Uri): String? = runCatching {
    contentResolver.query(u, arrayOf(android.provider.OpenableColumns.SIZE, android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED),
        null, null, null)?.use { c ->
        if (!c.moveToFirst() || c.isNull(0) || c.isNull(1)) null else "${c.getLong(0)}:${c.getLong(1)}"
    }
}.getOrNull() ?: runCatching {
    // Anbieter ohne Änderungszeit (z. B. „Öffnen mit“ aus einer anderen App): die Datei selbst fragen –
    // sonst würde ein großes Skript bei jedem Öffnen neu kopiert und eingelesen
    contentResolver.openFileDescriptor(u, "r")?.use { pfd ->
        android.system.Os.fstat(pfd.fileDescriptor).let { if (it.st_size > 0) "${it.st_size}:${it.st_mtime * 1000}" else null }
    }
}.getOrNull()

/**
 * War [imported] eine von der App gespeicherte PDF (Original überschrieben oder annotierte Kopie),
 * liefert das saubere Original – sonst lägen die Notizen doppelt vor (fest im PDF + bearbeitbar). [home]: Speichert dieses Dokument in genau diese Datei?
 */
internal fun EditorActivity.originalOf(imported: String, ncPath: String?, guess: String? = null, ncAcc: String = "", ncEtag: String? = null,
                                       home: (String) -> Boolean = { it == guess }, onRead: (() -> Unit)? = null): String? {
    // genau diese gespeicherte Fassung ist schon bekannt (nur der Zeitstempel der Datei ist neu, z. B. nach dem Abgleich
    // durch die Nextcloud-App): nicht wieder mit PDFBox einlesen – bei großen Skripten viele Sekunden
    if (guess != null && guess != imported && prefs.getString("exSha_$guess", null) == imported && store.pdfFile(guess).exists()) {
        store.dropIfUnused(imported); return guess
    }
    // als eigenes Dokument schon bekannt (umgebaute Kopie, „Fassung aus dem anderen Programm“): das bleibt sie
    if (store.recent(imported) != null || !PdfExporter.maybeOurs(store.pdfFile(imported))) return null
    onRead?.invoke()
    // Herkunft, mitgereiste Notizen (und das Original, wenn es hier fehlt) aus der PDF
    val emb = PdfExporter.readEmbedded(this, store.pdfFile(imported), cacheDir, imgDir) {
        it != null && it != imported && !store.pdfFile(it).exists()
    }
    val src = emb.source?.takeIf { it != imported } ?: return null
    // ohne Notizen (zum Weitergeben exportiert, neu gedruckt) und nicht die eigene gespeicherte Datei: ein Dokument für sich
    if (emb.notes == null && src != guess) { emb.original?.delete(); return null }
    // Stand der Datei (auf dem Server der ETag): damit merkt sich die App, was sie dazu schon gesagt und gefragt hat
    val state = if (ncPath != null) ncEtag.orEmpty() else tailStamp(store.pdfFile(imported))
    // Seiten woanders eingefügt/gelöscht (z. B. Xodo)? Dann gilt dieser Stand nicht als übernommen – Speichern fragt
    val expected = prefs.getInt("exPages_$src", -1)
    val got = pdfPageCount(store.pdfFile(imported))
    // (mit PDF Canvas auf einem anderen Gerät eingefügt: dann passt die Zahl zu den mitgereisten Notizen)
    val otherPages = expected > 0 && got != null && got != expected &&
        got != runCatching { store.parseInk(emb.notes!!).let { o -> DocState.fromJson(o, o.optInt("pageCount")).layout.size } }.getOrNull()
    // umgebaute Kopie: zeigen, was darin steht – es käme sonst das eigene Skript, ohne die Änderungen, wegen derer man sie antippt
    if ((emb.unsafe || otherPages) && !home(src)) {
        emb.original?.delete()
        main.post { toast(L.t("In dieser PDF wurden woanders Seiten geändert – als eigenes Dokument geöffnet"), long = true) }
        return null
    }
    if (!store.pdfFile(src).exists() && emb.original != null) runCatching { store.importFile(emb.original) }
    emb.original?.delete()
    if (!store.pdfFile(src).exists() && ncPath != null) {
        val tmp = File(cacheDir, "src-$src.pdf")
        if (Nextcloud.fetchSource(this, ncPath, src, tmp, ncAcc)) runCatching { store.importFile(tmp) }
        tmp.delete()
    }
    if (!store.pdfFile(src).exists()) {
        // von PDF Canvas gespeichert, aber inzwischen von einem anderen Programm komplett neu geschrieben, und das
        // Original ist auf diesem Gerät nicht da: Notizen nicht bearbeitbar – sagen statt still als neue PDF öffnen
        if (emb.notes != null) main.post { toast(L.t("Original dieser PDF fehlt (anderes Programm hat sie neu geschrieben) – Notizen hier nur als feste Anmerkungen"), long = true) }
        return null
    }
    // Stempel zählt nur bei der eigenen gespeicherten Datei dieses Dokuments – nicht bei einer fremden Kopie (z. B. von Kommilitonen)
    val notesOk = emb.notes?.let { adoptFileNotes(src, it, trusted = src == guess) } ?: false
    val taken = notesOk && !emb.unsafe && !otherPages &&
        emb.changes?.let { adoptAnnotChanges(src, it, state) } != false
    store.dropIfUnused(imported)
    // Nur ein wirklich übernommener Stand gilt als bekannt (siehe [takenOver]) – sonst überschriebe das nächste Speichern die Datei still
    if (taken) prefs.edit().putString("exSha_$src", imported).apply { if (got != null) putInt("exPages_$src", got) }.apply()
    else if (src !in openElsewhere) {
        // unsere Datei, aber anderswo so umgebaut (Seiten eingefügt/gedreht/umsortiert, Anmerkungen eingebrannt), dass sie nicht mehr passt
        if (otherPages || notesOk || src == guess) { if (home(src) && state != prefs.getString("rebuilt_$src", null)) rebuilt = state }
        else if (inkSavedIn(emb.notes!!) !in store.seen(src) && runCatching { store.parseInk(emb.notes) }.isSuccess) otherNotes = emb.notes
    }
    return src
}

/**
 * Die PDF von [s] hat ein anderes Programm umgebaut (Stand [state]), und das lässt sich nicht übernehmen: gleich fragen – einmal, danach erst wieder,
 * wenn es etwas zu speichern gibt. [server]: es ist die auf dem WebDAV-Server.
 */
internal fun EditorActivity.askRebuilt(s: Session, state: String, server: Boolean) {
    if (state == prefs.getString("rebuilt_${s.sha}", null)) return
    val saf = if (server) null else target(s.sha) ?: return
    prefs.edit().putString("rebuilt_${s.sha}", state).apply()
    if (saf != null) foreignPagesDialog(s, saf, state) else showClash(s.sha, Nextcloud.Clash(0, pdfOnly = true, foreign = state))
}

/** Steckt der Inhalt der eingelesenen Datei [imported] ganz in den Notizen von [sha]? (nach [originalOf]) */
internal fun EditorActivity.takenOver(sha: String, imported: String) = sha == imported || prefs.getString("exSha_$sha", null) == imported

/** Notizen aus der Datei übernehmen, wenn hier keine oder ältere sind (eigene vorher sichern). false: die Datei enthält Notizen, die hier fehlen. */
internal fun EditorActivity.adoptFileNotes(sha: String, json: String, trusted: Boolean = false): Boolean {
    if (sha in openElsewhere) return false
    val local = store.inkJson(sha)
    if (local != null && NoteMerge.sameNotes(local, json)) return true
    val fileSaved = inkSavedIn(json)
    // maßgeblich ist, was dieses Gerät zuletzt in die Datei geschrieben hat – nicht der Stand hier: sonst überging ein hier
    // weitergeschriebener (aber nicht gespeicherter) Stand die Notizen eines anderen Geräts, und das nächste Speichern überschrieb sie
    if (local != null && !trusted) return false
    val last = prefs.getLong("exSaved_$sha", 0L)
    if (local != null && NoteMerge.known(store.seen(sha), json, last)) return true
    // kaputte/abgeschnittene Notizen aus der Datei nicht übernehmen – das Dokument ließe sich sonst nicht mehr öffnen
    if (runCatching { store.parseInk(json) }.isFailure) return false
    if (local != null) store.backupInk(sha)
    // hier seit dem letzten Speichern in die Datei auch weitergeschrieben (z. B. offline), oder die Datei kennt dieses Speichern nicht?
    // Dann beides zusammenführen, sonst gingen diese Notizen verloren (lägen nur noch in der Sicherung)
    val changedHere = local != null && (store.inkSavedAt(sha) > last || NoteMerge.seenIn(json)?.contains(last) == false)
    val result = if (changedHere) NoteMerge.merge(NoteMerge.fileBase(this, store, sha, json), local!!, json,
        store.stampAfter(sha, fileSaved), store.pdfFile(sha)) else json
    store.saveInk(result, sha)
    NoteMerge.saveBase(this, NoteMerge.fileKey(sha), json)
    // dieser Stand der Datei ist bekannt – sonst gälte er beim nächsten Mal als „hier weitergeschrieben“
    prefs.edit().putLong("exSaved_$sha", maxOf(last, fileSaved)).commit()
    if (changedHere) {
        // was von hier stammt, fehlt in der Datei noch: nicht „gespeichert“ melden, beim Verlassen nachschreiben
        prefs.edit().putBoolean("pdfDirty_$sha", true).commit()
        main.post { toast(L.t("Notizen aus der Datei mit deinen zusammengeführt"), long = true) }
    }
    return true
}

/**
 * In der gespeicherten PDF hat ein anderes Programm Kommentare/Stempel hinzugefügt, die die App nicht als Notizen
 * übernehmen kann. Dann genau diesen Stand der Datei ([state]: Dateiende, beim Server der ETag) nicht mehr ungefragt überschreiben
 * (siehe runExport) – gleich, wie sie inzwischen heißt und ob der Speicherort beim Einlesen schon feststand.
 */
internal fun EditorActivity.noteForeignKept(sha: String, ch: AnnotSync.Changes, state: String) {
    if ((ch.kept > 0) == (state in foreignKept(sha))) return   // schon gesagt
    setForeignKept(sha, if (ch.kept > 0) (foreignKept(sha) + state).takeLast(5) else foreignKept(sha) - state)
    if (ch.kept > 0) main.post { toast(L.t("In der PDF sind Kommentare/Stempel aus einem anderen Programm – die App überschreibt sie nicht ungefragt"), long = true) }
}

/** Stände der gespeicherten PDF mit fremden Kommentaren, die beim Überschreiben verloren gingen. */
internal fun EditorActivity.foreignKept(sha: String): List<String> = prefs.getString("foreignKept_$sha", null)?.lines().orEmpty()
internal fun EditorActivity.setForeignKept(sha: String, states: List<String>) { prefs.edit().putString("foreignKept_$sha", if (states.isEmpty()) null else states.joinToString("\n")).commit() }

/** Was ein anderes Programm (Xodo & Co.) an den Anmerkungen der gespeicherten PDF geändert hat, in die Notizen eintragen (vorher sichern). */
internal fun EditorActivity.adoptAnnotChanges(sha: String, ch: AnnotSync.Changes, state: String): Boolean {
    noteForeignKept(sha, ch, state)
    if (sha in openElsewhere) return false
    return runCatching {
        val o = store.parseInk(store.inkJson(sha) ?: return true)
        val state = DocState.fromJson(o, o.optInt("pageCount"))
        if (!AnnotSync.apply(state, ch)) return true
        store.backupInk(sha)
        store.saveInk(state.toJsonText(store.stampAfter(sha)), sha)
    }.isSuccess
}

/**
 * Kopie mit anderen Notizen geöffnet (von jemand anderem oder aus einem anderen Ordner): fragen, ob sie dazukommen. Die Datei bleibt, wie sie ist.
 * Sind sie aus dem Stand hier entstanden, ist es eine neuere eigene Fassung – dann gilt auch, was dort gelöscht wurde.
 */
internal fun EditorActivity.askOther(s: Session, notes: String) {
    val newer = store.inkSavedAt(s.sha) in NoteMerge.seenIn(notes).orEmpty()
    ui.dialog(L.t("Zwei Fassungen"), sub = s.name.removeSuffix(".pdf")) { card, close ->
        ui.hint(card, if (newer) L.t("In dieser PDF steckt eine neuere Fassung deiner Notizen.") + "\n" + L.t("Übernehmen: Was dort dazukam oder gelöscht wurde, gilt dann auch hier.")
            else L.t("In dieser PDF stecken andere Notizen als in deiner Fassung.") + "\n" + L.t("Dazunehmen fügt sie zu deinen hinzu – gelöscht wird nichts."))
        ui.button(card, if (newer) L.t("Übernehmen") else L.t("Dazunehmen"), primary = newer) {
            close()
            swapNotes(s.sha, { L.t("Nicht zusammengeführt: {0}", it) }, job = { now ->
                putNotes(now) { mergeIn(now.sha, if (newer) NoteMerge.fileBase(this, store, now.sha, notes) else null, notes) }
            }, done = {
                setPdfDirty(s.sha, true)
                toast(L.t("Zusammengeführt – deine Fassung liegt zusätzlich als Sicherung in der App"), long = true)
            }) { pushNotes(it) }
        }
        ui.button(card, L.t("Meine behalten"), primary = !newer) { close() }
    }
}

/**
 * Notizen eines Nextcloud-Skripts nach dem Öffnen im Hintergrund abgleichen: dort neuer und hier nichts geändert →
 * übernehmen (Dokument lädt kurz neu), beide geändert → fragen.
 */
internal fun EditorActivity.syncNotes(pane: Pane, s: Session) {
    val sha = s.sha
    val edits0 = s.edits
    Thread({
        synchronized(Nextcloud.ioLock) { runCatching {
            val l = Nextcloud.link(this, sha) ?: return@runCatching
            val remote = Nextcloud.pullInk(this, sha, imgDir) ?: return@runCatching
            if (remote.etag != null && remote.etag == l.inkEtag) {
                // Server unverändert, hier aber neuer (App beim letzten Mal beendet, bevor die Notizen oben waren): jetzt nachholen
                if (store.inkSavedAt(sha) > l.syncedAt && !s.superseded) {
                    runCatching { inkIo.submit(Runnable {}).get() }
                    store.inkJson(sha)?.let { json -> runCatching { Nextcloud.pushInk(this, sha, json, imgDir) } }
                }
                return@runCatching
            }
            // erst nach einem laufenden Sichern vergleichen
            inkIo.submit(Runnable {}).get()
            val local = store.ownInk(sha); val at = store.inkSavedAt(sha)
            // gleich, oder der Stand dort steckt schon in unserem (z. B. über die PDF gekommen): dann nur unseren nachreichen
            val same = local != null && NoteMerge.sameNotes(local, remote.json)
            if (same || local != null && remote.saved in store.seen(sha)) {
                Nextcloud.markSynced(this, sha, remote.etag, remote.saved, json = remote.json)
                if (!same && !s.superseded) runCatching { Nextcloud.pushInk(this, sha, local!!, imgDir) }
                return@runCatching
            }
            // hier seit dem letzten Abgleich nichts Neues, oder der Stand dort ist aus unserem entstanden
            val untouched = local == null || at <= l.syncedAt || NoteMerge.seenIn(remote.json)?.contains(at) == true
            main.post {
                // (zweiter Abgleich kurz danach: die Sitzung ist schon ersetzt – nicht noch einmal zusammenführen; Editor geht zu: beim nächsten Öffnen)
                if (isDestroyed || pane.s !== s || s.gone || s.superseded || sha in clashPending) return@post
                if (!untouched || s.edits != edits0 || s.inkDirty || textEdit != null) {
                    // beide geändert: mit bekanntem gemeinsamen Stand still zusammenführen, sonst fragen
                    if (textEdit == null && NoteMerge.hasBase(this, sha)) mergeRemote(s, auto = true)
                    else showClash(sha, Nextcloud.Clash(remote.saved, pdfOnly = false))
                    return@post
                }
                swapNotes(sha, { L.t("Nicht geladen: {0}", it) }, job = { now -> takeNotes(now, remote) }, done = {
                    // eigene PDF-Datei im Gerät hat noch die alten Notizen: neu schreiben
                    if (target(sha) != null) setPdfDirty(sha, true)
                    toast(L.t("Neuere Notizen vom WebDAV-Server geladen"))
                })
            }
        } }
    }, "nc-sync").start()
}

/** Dokument neu aus der App laden, ohne vorher zu speichern (nach „Fassung aus der Nextcloud“). */
internal fun EditorActivity.reload(pane: Pane) {
    val s = pane.s ?: return
    // Text in diesem Fenster gehört zum alten Stand (wird verworfen); im anderen Fenster getippter bleibt – übernehmen statt wegwerfen
    textEdit?.let { if (it.view == null || it.view === pane.view) it.cancel() else it.commit() }
    pane.view.clearSelection()
    detach(pane)
    s.renderer.close(); s.index.close()
    histories.remove(s.sha)
    open(pane, sha = s.sha)
}

/** Fenster vom Dokument lösen: bis das nächste geladen ist, keine Eingaben (sonst gingen Striche ins geschlossene). */
internal fun EditorActivity.detach(pane: Pane) {
    pane.view.inputLocked = true
    pane.view.textSource = null; pane.view.textPrefetch = null
    pane.s?.gone = true
    pane.s = null
}

/** Dokument im Fenster schließen: Notizen sichern, PDF ggf. aktualisieren. */
internal fun EditorActivity.closeSession(pane: Pane) {
    val s = pane.s ?: return
    if (pane === active) { closeSearchNav(); stopSpeaking() }
    // offene Texteingabe gehört noch zu diesem Dokument
    textEdit?.commit?.invoke()
    saveInk(s)
    prefs.edit().putInt("page_${s.sha}", pane.view.currentPage()).apply()
    if (autoPdf && pdfDirty(s.sha) && hasTarget(s.sha) && s.sha !in clashPending) runExport(s, quiet = true)
    flushNotes(s)
    pane.view.clearSelection()
    // für den schnellen Wechsel zurück behalten – nicht bei sehr großen Notizen (Speicher)
    parked = if (!s.superseded && ((histStamp[s.sha] ?: 0L) ushr 32) < Runtime.getRuntime().maxMemory() / 24) EditorActivity.Parked(s, s.doc) else null
    if (popup?.isShowing == true) popup?.dismiss() // z. B. Navigation mit dem alten Index
    detach(pane)
    s.renderer.close()
    s.index.close()
}

internal fun EditorActivity.openSplit() {
    if (panes.size > 1) { toast(L.t("Splitscreen ist schon offen")); return }
    val p = addPane()
    activate(p)
    chooseDocFor(p, cancelRemovesPane = true)
}

internal fun EditorActivity.closeSplit(which: Pane = active) {
    if (panes.size < 2) return
    closeSession(which)
    val i = panesRow.indexOfChild(which.frame)
    panesRow.removeView(which.frame)
    // Trennlinie mit entfernen
    if (panesRow.childCount > 1) panesRow.removeViewAt((i - 1).coerceAtLeast(0).coerceAtMost(panesRow.childCount - 1))
    else if (panesRow.childCount == 1 && panes.none { it.frame === panesRow.getChildAt(0) }) panesRow.removeViewAt(0)
    panes.remove(which)
    if (pendingPane === which) pendingPane = null
    active = panes[0]
    orientPanes()
    placeOverlays()
    panes.forEach { it.showActive(false); updateLabel(it) }
    updateUndo(); updateSaveBadge()
}

/** Tippen auf den Trenner: kleine Leiste ✕ ⇄ ✕ – das ✕ auf einer Seite schließt diese Seite. */
internal fun EditorActivity.splitMenu(handle: View, rawX: Float, rawY: Float) {
    if (panes.size < 2) return
    popup?.dismiss()
    val vertical = panesRow.orientation == LinearLayout.VERTICAL
    val bar = LinearLayout(this).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val p = (4 * ui.d).toInt(); setPadding(p, p, p, p)
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Ui.PANEL); cornerRadius = 22 * ui.d; setStroke((1 * ui.d).toInt(), Ui.LINE_STRONG)
        }
    }
    var pw: PopupWindow? = null
    fun btn(icon: Int, desc: String, f: () -> Unit) = bar.addView(android.widget.ImageView(this).apply {
        setImageResource(icon); imageTintList = android.content.res.ColorStateList.valueOf(Ui.TEXT)
        contentDescription = desc
        val p = (8 * ui.d).toInt(); setPadding(p, p, p, p)
        background = getDrawable(R.drawable.bar_button)
        setOnClickListener { pw?.dismiss(); f() }
    }, LinearLayout.LayoutParams((36 * ui.d).toInt(), (36 * ui.d).toInt()))
    // erst beim Tippen nachsehen: inzwischen kann ein Fenster schon zu sein
    btn(R.drawable.ic_close, if (vertical) L.t("Oben schließen") else L.t("Links schließen")) { if (panes.size > 1) closeSplit(panes[0]) }
    btn(if (vertical) R.drawable.ic_swap_v else R.drawable.ic_swap, L.t("Seiten tauschen")) { swapPanes() }
    btn(R.drawable.ic_close, if (vertical) L.t("Unten schließen") else L.t("Rechts schließen")) { if (panes.size > 1) closeSplit(panes[1]) }
    bar.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
    val r = IntArray(2); root.getLocationOnScreen(r)
    // mittig auf der Tippstelle des Trenners, ganz im Bild
    val x = (rawX - r[0] - bar.measuredWidth / 2f).toInt().coerceIn(0, maxOf(0, root.width - bar.measuredWidth))
    val y = (rawY - r[1] - bar.measuredHeight / 2f).toInt().coerceIn(0, maxOf(0, root.height - bar.measuredHeight))
    keepImmersive(bar)
    pw = PopupWindow(bar, -2, -2, true).apply {
        elevation = 8 * ui.d; isOutsideTouchable = true
        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        showSoft(handle, Gravity.NO_GRAVITY, x + r[0], y + r[1])
    }
    popup = pw
}

/** Die beiden Fenster tauschen die Seiten (jedes behält seine Breite). */
internal fun EditorActivity.swapPanes() {
    if (panes.size < 2) return
    val a = panes[0]; val b = panes[1]
    val handle = (0 until panesRow.childCount).map { panesRow.getChildAt(it) }.firstOrNull { v -> panes.none { it.frame === v } } ?: return
    textEdit?.commit?.invoke()
    panes.forEach { it.view.clearSelection() }
    panesRow.removeAllViews()
    panes.reverse()
    panesRow.addView(b.frame); panesRow.addView(handle); panesRow.addView(a.frame)
    splitRatio = 1f - splitRatio
    prefs.edit().putFloat("splitRatio", splitRatio).apply()
    orientPanes()
    placeOverlays()
    panes.forEach { it.showActive(it === active); updateLabel(it); it.view.invalidate() }
}

/** Auswahl: offene Tabs/Bibliothek oder eine neue PDF – für ein Fenster. */
internal fun EditorActivity.chooseDocFor(p: Pane, cancelRemovesPane: Boolean = false) {
    val open = panes.mapNotNull { it.s?.sha }.toSet()
    val choices = (tabs + store.recents().map { it.sha }).distinct().filter { it !in open && store.pdfFile(it).exists() }.take(30)
    val labels = choices.map { nameOf(it).removeSuffix(".pdf") } + L.t("Andere PDF wählen …")
    var picked = false
    val dlg = ui.dialog(L.t("Welches Dokument?")) { card, close ->
        labels.forEachIndexed { i, l ->
            ui.listRow(card, if (i < choices.size) R.drawable.ic_file else R.drawable.ic_add, l) {
                picked = true; close()
                if (i < choices.size) open(p, sha = choices[i])
                else { pendingPane = p; pendingRemoveOnCancel = cancelRemovesPane; startActivityForResult(openIntent(), REQ_OPEN) }
            }
        }
    }
    dlg.setOnDismissListener { if (!picked && cancelRemovesPane && p.s == null) closeSplit(p) }
}

internal fun EditorActivity.openIntent() = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf")

@Suppress("UNUSED_PARAMETER")
internal fun EditorActivity.updateLabel(p: Pane) {
    // nur ein Menü-Knopf, auch im Splitscreen
    val host = menuPane()
    panes.forEach { if (it !== host) it.label.visibility = View.GONE }
    val withDoc = panes.filter { it.s != null && it.view.pageCount > 0 }
    if (withDoc.isEmpty()) return
    // nur Auffälliges als Punkt am Knopf; „gespeichert“ und „Notizen gesichert, PDF folgt“ bleiben ruhig
    host.label.badge = withDoc.firstNotNullOfOrNull { q -> saveStatus(q.s!!)?.second?.takeIf { it != Ui.POSITIVE && it != Ui.MUTED } } ?: 0
    // mehrere Tabs offen: kleine Zahl am Knopf (sonst sieht man sie nur im Menü)
    host.label.count = tabs.size
    val a = if (hasActive && active in withDoc) active else withDoc[0]
    host.label.contentDescription = L.t("{0}, Seite {1} von {2}", a.s!!.name.removeSuffix(".pdf"), a.view.currentPage() + 1, a.view.pageCount)
    host.label.visibility = View.VISIBLE
}

/** Speicherstand fürs Dokument (Wort + Punktfarbe) – null, solange es keine eigenen Notizen gibt. */
internal fun EditorActivity.saveStatus(s: Session): Pair<String, Int>? = when {
    s.sha in exporting -> L.t("speichert …") to Ui.ACCENT
    s.sha in clashPending -> L.t("zwei Fassungen") to Ui.WARN
    !s.doc.hasChanges() || !s.inkDirty && store.fromFile(s.sha) -> null
    // „Nur in der App behalten“ bewusst gewählt: kein Alarm
    !hasTarget(s.sha) -> if (s.doc.canvas) L.t("Leinwand · in der App") to Ui.MUTED
        else if (prefs.getBoolean("keepInApp_${s.sha}", false)) L.t("nur in der App") to Ui.MUTED else L.t("nur in der App") to Ui.WARN
    // die PDF kommt erst nach deiner Entscheidung – nicht „PDF folgt“
    pdfDirty(s.sha) && saveBlocked(s.sha) -> (if (prefs.getBoolean("saveLost_${s.sha}", false)) L.t("PDF wartet: Datei nicht erreichbar") else L.t("PDF wartet: woanders geändert")) to Ui.WARN
    // Notizen liegen schon sicher in der App; die PDF wird beim Verlassen oder spätestens nach 10 min geschrieben
    pdfDirty(s.sha) -> if (autoPdf) L.t("Notizen gesichert, PDF folgt") to Ui.MUTED else L.t("PDF nicht gespeichert") to Ui.WARN
    else -> L.t("gespeichert") to Ui.POSITIVE
}

/** Das Dokument ist schon im anderen Fenster offen: Laden abbrechen, bevor etwas geschrieben wird. */
internal class AlreadyOpen(val sha: String, name: String) : Exception(L.t("„{0}“ ist schon im anderen Fenster offen", name))

/**
 * Was ein anderes Programm (Firefox, Xodo am PC …) in der gespeicherten PDF geändert hat, in die offenen Notizen
 * eintragen – wie beim Öffnen, aber ohne das Dokument neu zu laden: verschoben, umgefärbt, gelöscht, neu dazugekommen.
 * Alles bleibt danach normale, bearbeitbare Notiz und lässt sich mit „Rückgängig“ zurücknehmen.
 */
internal enum class Merge { APPLIED, NOT_OURS, NEWER_NOTES }

/** [state]: der Stand der gelesenen Datei, siehe [noteForeignKept]. */
internal fun EditorActivity.applyExternal(s: Session, emb: PdfExporter.Embedded, state: String, flash: Boolean = false): Merge {
    // (gone: der Editor geht gerade zu – als übernommen gälte sonst, was ein gleich wieder geöffneter nicht hat)
    if (s.superseded || s.gone || emb.source != s.sha || !sessions.contains(s)) return Merge.NOT_OURS
    // in der Datei stehen Notizen, die hier noch nicht drin sind: ein anderes Gerät hat mit der App gespeichert. Nur die Anmerkungen zu übernehmen und dann zu speichern, würde dessen Notizen überschreiben.
    if (emb.notes != null && !NoteMerge.known(s.doc.seen, emb.notes, prefs.getLong("exSaved_${s.sha}", 0L))) return Merge.NEWER_NOTES
    // Datei passt nicht mehr sicher zu den Notizen: nicht „übernommen“ melden – sonst überschriebe das nächste Speichern sie ungefragt
    if (emb.unsafe) return Merge.NOT_OURS
    // ohne die mitgereisten Notizen (anderes Programm hat sie verworfen) ist nicht zu erkennen, was sich geändert hat
    val ch = emb.changes ?: return if (emb.notes == null) Merge.NOT_OURS else Merge.APPLIED
    noteForeignKept(s.sha, ch, state)
    val pane = panes.firstOrNull { it.s === s } ?: return Merge.NOT_OURS
    // gehört auch in den Stand, zu dem „Verwerfen“ zurückkehrt: das nimmt nur zurück, was hier geschrieben wurde
    if (ch.pages.values.any { !it.isEmpty }) runCatching {
        val start = s.startJson
        s.startJson = (if (start != null) DocState.fromJson(store.parseInk(start), s.doc.pageCount) else DocState(s.sha, s.doc.pageCount))
            .also { AnnotSync.apply(it, ch) }.toJsonText(start?.let(::inkSavedIn) ?: 0L)
    }
    textEdit?.commit?.invoke()
    val v = pane.view
    v.endGesture(); v.clearSelection()
    // für „Rückgängig“: Stand vorher merken
    for (id in ch.pages.keys) v.history.touch(s.doc, id)
    // auch ohne Änderung abschließen: sonst hinge der offene Vorher-Stand an der nächsten, fremden Rückgängig-Aktion
    if (!AnnotSync.apply(s.doc, ch)) { v.history.commit(s.doc); return Merge.APPLIED }
    // (nur Fremdes, und das steht schon in der Datei: seinetwegen beim Verlassen nicht „Änderungen behalten?“ fragen)
    val own = s.changed; v.changed(ch.pages.keys); s.changed = own
    if (!flash) { toast(L.t("Änderungen aus der PDF übernommen")); return Merge.APPLIED }
    // Neues und Geändertes kurz aufleuchten lassen, Pille mit Rückgängig
    val rects = HashMap<Int, List<RectF>>()
    var n = 0
    for ((id, pc) in ch.pages) {
        val i = s.doc.layout.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: continue
        val rs = ArrayList<RectF>()
        (pc.added.strokes + pc.strokes.flatMap { it.new }).forEach { rs.add(RectF(it.minX, it.minY, it.maxX, it.maxY)) }
        (pc.added.texts + pc.texts.flatMap { it.new }).forEach { rs.add(it.bounds()) }
        (pc.added.highlights + pc.highlights.flatMap { it.new }).forEach { h -> var k = 0; while (k + 3 < h.rects.size) { rs.add(RectF(h.rects[k], h.rects[k + 1], h.rects[k + 2], h.rects[k + 3])); k += 4 } }
        n += pc.added.strokes.size + pc.added.texts.size + pc.added.highlights.size + pc.strokes.size + pc.texts.size + pc.highlights.size
        if (rs.isNotEmpty()) rects[i] = rs
    }
    v.flash(rects)
    undoPill(pane, if (n == 1) L.t("1 Änderung aus anderer App übernommen") else L.t("{0} Änderungen aus anderer App übernommen", n)) { v.undo(); updateUndo() }
    return Merge.APPLIED
}

/**
 * Zurück in der App: wurde die gespeicherte PDF eines offenen Dokuments inzwischen in einem anderen Programm geändert
 * (Xodo …), die Änderungen gleich übernehmen – nicht erst beim nächsten Speichern fragen. Schwierige Fälle (Seiten
 * eingefügt, neuere Notizen eines anderen Geräts, Datei nicht lesbar) bleiben beim Speichern-Dialog.
 */
internal fun EditorActivity.adoptTargetChanges() {
    for (p in panes) {
        val s = p.s ?: continue
        val sha = s.sha
        if (s.superseded || sha in exporting || sha in clashPending) continue
        val saf = target(sha) ?: continue
        val known = prefs.getString("exTail_$sha", null) ?: continue
        io.execute {
            val now = targetStamp(saf) ?: return@execute
            if (now == known || now == prefs.getString("rebuilt_$sha", null) || PendingWrites.unfinished(this, sha)) return@execute
            val f = File(cacheDir, "adopt-$sha.pdf")
            var samePages = true
            val emb = try {
                if (contentResolver.openInputStream(saf)?.use { i -> f.outputStream().use { i.copyTo(it) } } == null) return@execute
                val pages = prefs.getInt("exPages_$sha", -1)
                samePages = pages <= 0 || pdfPageCount(f) == pages
                runCatching { PdfExporter.readEmbedded(this, f, cacheDir, imgDir) { false } }.getOrNull() ?: return@execute
            } finally { f.delete() }
            main.post {
                // inzwischen selbst gespeichert oder Dokument zu: nichts tun
                if (isDestroyed || p.s !== s || sha in exporting || prefs.getString("exTail_$sha", null) != known) return@post
                if (emb.unsafe && emb.source == sha) { askRebuilt(s, now, server = false); return@post }
                // (auf einem anderen Gerät mit PDF Canvas eingefügte Seiten: die holt das nächste Speichern oder Öffnen)
                if (!samePages || applyExternal(s, emb, now, flash = true) != Merge.APPLIED) return@post
                // dieser Stand der Datei ist übernommen; die PDF wird mit unseren Notizen neu geschrieben (wie sonst auch)
                prefs.edit().putString("exTail_$sha", now).apply()
                if (emb.changes?.pages?.values?.any { !it.isEmpty } == true) setPdfDirty(sha, true)
            }
        }
    }
}

/** Kleine Pille unten im Fenster mit einer Aktion (z. B. Rückgängig); verschwindet nach ein paar Sekunden. */
internal fun EditorActivity.undoPill(pane: Pane, msg: String, undo: () -> Unit) {
    val d = ui.d
    fun px(v: Float) = (v * d).toInt()
    val pill = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply { cornerRadius = 100 * d; setColor(Ui.DEEP); setStroke(px(1f), Ui.LINE_STRONG) }
        elevation = 6 * d
        setPadding(px(16f), px(4f), px(4f), px(4f))
        addView(TextView(this@undoPill).apply { text = msg; textSize = 14f; setTextColor(Ui.TEXT) })
    }
    val gone = Runnable { pill.animate().alpha(0f).setDuration(200).withEndAction { (pill.parent as? ViewGroup)?.removeView(pill) } }
    pill.addView(TextView(this).apply {
        text = L.t("Rückgängig"); textSize = 14f; setTextColor(Ui.ACCENT); paint.isFakeBoldText = true
        setPadding(px(14f), px(8f), px(14f), px(8f))
        foreground = getDrawable(R.drawable.bar_button)
        setOnClickListener { undo(); pill.removeCallbacks(gone); gone.run() }
    })
    pane.frame.addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(24f) })
    pill.postDelayed(gone, 8000)
}


/** Nach dem Öffnen im Hintergrund: hat sich die PDF auf dem Server geändert (nicht durch uns), die Änderungen übernehmen. */
internal fun EditorActivity.syncPdf(pane: Pane, s: Session) {
    val sha = s.sha
    io.execute {
        runCatching {
            val l = Nextcloud.link(this, sha) ?: return@runCatching
            val c = Nextcloud.config(this, l.acc) ?: return@runCatching
            val target = l.target ?: return@runCatching
            // nur wenn wir die Fassung dort kennen (sonst gibt es nichts, wogegen sich vergleichen ließe)
            val known = l.pdfEtag ?: return@runCatching
            val now = Nextcloud.stat(c, target) ?: return@runCatching
            if (now == known) return@runCatching
            val f = File(File(cacheDir, "nc").apply { mkdirs() }, "check-$sha.pdf")
            try {
                val etag = Nextcloud.download(c, target, f) ?: return@runCatching
                val emb = PdfExporter.readEmbedded(this, f, cacheDir, imgDir) { false }
                main.post {
                    if (isDestroyed || pane.s !== s) return@post
                    // übernommen (oder nichts zu übernehmen): diese Fassung gilt jetzt als bekannt – beim Speichern kein „zwei Fassungen“
                    if (applyExternal(s, emb, etag) == Merge.APPLIED) Nextcloud.pdfKnown(this, sha, etag)
                    else if (emb.unsafe && emb.source == sha) askRebuilt(s, etag, server = true)
                }
            } finally { f.delete() }
        }
    }
}

/**
 * „Übernehmen und speichern“: die woanders geänderte PDF ([read] holt sie im Hintergrund, null = nicht lesbar) einlesen,
 * ihre Änderungen eintragen, dann speichern. [read] liefert den Stand der gelesenen Datei ("": deren Dateiende zählt), [accepted] läuft danach auf
 * dem Hauptthread (diesen Stand merken) – oder [notOurs]: daraus lässt sich nichts übernehmen.
 */
internal fun EditorActivity.mergeThenSave(sha: String, read: (File) -> String?, accepted: (stamp: String) -> Unit, notOurs: (stamp: String) -> Unit) {
    val pane = panes.firstOrNull { it.s?.sha == sha } ?: return
    pane.setLoading(true)
    io.execute {
        val f = File(cacheDir, "merge-$sha.pdf")
        val got = runCatching { read(f) }.getOrNull()
        val emb = got?.let { runCatching { PdfExporter.readEmbedded(this, f, cacheDir, imgDir) { false } }.getOrNull() }
        val bare = got != null && runCatching { store.isOriginal(f, sha) }.getOrDefault(false)
        // Stand genau der gelesenen Bytes: kommt währenddessen eine neuere Fassung an, gilt sie nicht als übernommen
        val stamp = got.orEmpty().ifEmpty { runCatching { tailStamp(f) }.getOrDefault("") }
        f.delete()
        main.post {
            if (isDestroyed) return@post
            pane.setLoading(false)
            val s = pane.s?.takeIf { it.sha == sha && !it.gone } ?: return@post
            if (emb == null) { toast(L.t("Die geänderte Datei ließ sich nicht lesen"), long = true); return@post }
            when (if (bare) Merge.APPLIED else applyExternal(s, emb, stamp)) {
                Merge.NOT_OURS -> { notOurs(stamp); return@post }
                Merge.NEWER_NOTES -> {
                    // neuere Notizen eines anderen Geräts: zusammenführen, dann fremde Anmerkungen eintragen und speichern
                    val notes = emb.notes!!
                    mergeFileNotes(s, notes) { ns ->
                        // Seiten dort umgebaut: Notizen sind drin, die Datei selbst aber nicht ungefragt ersetzen
                        if (applyExternal(ns, emb, stamp) == Merge.NOT_OURS) { notOurs(stamp); return@mergeFileNotes }
                        accepted(stamp)
                        setPdfDirty(ns.sha, true)
                        runExport(ns, quiet = false)
                    }
                    return@post
                }
                Merge.APPLIED -> Unit
            }
            accepted(stamp)
            setPdfDirty(s.sha, true)
            runExport(s, quiet = false)
        }
    }
}

/** [block] in eigenem Thread; null, wenn er fehlschlägt oder länger als [ms] braucht (Anbieter hängt, z. B. offline). */
internal fun <T> timedOrNull(ms: Long, block: () -> T?): T? {
    val f = java.util.concurrent.FutureTask(java.util.concurrent.Callable { block() })
    Thread(f, "timed").apply { isDaemon = true }.start()
    return try { f.get(ms, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: Exception) { f.cancel(true); null }
}

/**
 * Datei in die App kopieren wie [Store.import], aber abbrechen, wenn [stallMs] lang nichts ankommt (Anbieter wartet aufs
 * Netz). Wirft dann eine IOException – der Aufrufer kann auf die schon vorhandene Fassung zurückfallen.
 */
/** Der Anbieter liefert nichts mehr (wartet z. B. aufs Netz). */
internal class Stalled : java.io.IOException(L.t("Datei kommt nicht an"))

internal fun EditorActivity.importWatched(uri: Uri, total: Long, stallMs: Long, onProgress: (Float) -> Unit): String {
    val last = java.util.concurrent.atomic.AtomicLong(android.os.SystemClock.uptimeMillis())
    val f = java.util.concurrent.FutureTask(java.util.concurrent.Callable {
        store.import(uri, total) { last.set(android.os.SystemClock.uptimeMillis()); onProgress(it) }
    })
    Thread(f, "import").apply { isDaemon = true }.start()
    while (true) {
        try {
            return f.get(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            if (android.os.SystemClock.uptimeMillis() - last.get() > stallMs) { f.cancel(true); throw Stalled() }
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause as? Exception) ?: e
        }
    }
}

/** Seitenzahl einer PDF (schnell, ohne sie ganz einzulesen); null, wenn sie sich nicht öffnen lässt (z. B. geschützt). */
internal fun pdfPageCount(f: File): Int? = runCatching {
    android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        android.graphics.pdf.PdfRenderer(fd).use { it.pageCount }
    }
}.getOrNull()
