package de.belm.pdfcanvas

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import java.util.Locale
import kotlin.math.roundToInt

// Einstellungs-Rubriken, die Editor und Bibliothek teilen: Vorlesen und Design.

/** „20:00“ oder „20“ → halbe Stunden (40) für die Uhrzeit-Schieber; null, wenn keine Uhrzeit dasteht. */
internal fun halfHours(raw: String): Float? {
    val m = Regex("^(\\d{1,2})(?:[:.,](\\d{2}))?$").find(raw.trim()) ?: return null
    val h = m.groupValues[1].toIntOrNull() ?: return null
    val mi = m.groupValues[2].toIntOrNull() ?: 0
    if (mi !in 0..59) return null
    return (h * 60 + mi) / 30f
}

/** Schieber „Dunkel ab“ / „Hell ab“ (halbe Stunden); gleiche Zeit hieße nie dunkel – dann ein Hinweis. */
internal fun nightTimes(ui: PopupUi, parent: LinearLayout, prefs: SharedPreferences, changed: () -> Unit) {
    lateinit var same: android.widget.TextView
    fun check() { same.visibility = if (prefs.getInt("nightFrom", 20 * 60) == prefs.getInt("nightTo", 7 * 60)) View.VISIBLE else View.GONE }
    ui.slider(parent, L.t("Dunkel ab"), 0f, 47.5f, prefs.getInt("nightFrom", 20 * 60) / 30f, false, { hhmm(it.roundToInt() * 30) }, ::halfHours) {
        prefs.edit().putInt("nightFrom", it.roundToInt() * 30).apply(); changed(); check()
    }
    ui.slider(parent, L.t("Hell ab"), 0f, 47.5f, prefs.getInt("nightTo", 7 * 60) / 30f, false, { hhmm(it.roundToInt() * 30) }, ::halfHours) {
        prefs.edit().putInt("nightTo", it.roundToInt() * 30).apply(); changed(); check()
    }
    same = ui.hint(parent, L.t("Gleiche Uhrzeit: Die App wird nie dunkel."))
    check()
}

/** Rubrik „Ansicht“ der Bibliothek: Design (Hell/Dunkel/System/Uhrzeit), Statusleiste, Akzent. [changed]: Farben neu anwenden. */
internal fun buildLibraryViewSettings(act: Activity, ui: PopupUi, card: LinearLayout, prefs: SharedPreferences, changed: () -> Unit, reopen: () -> Unit) {
    languageSetting(act, ui, card)
    ui.label(card, L.t("Design"))
    val modes = listOf("off", "on", "system", "time")
    val cur = prefs.getString("nightMode", null) ?: if (prefs.getBoolean("night", false)) "on" else "off"
    if (Ui.eink) ui.hint(card, L.t("Im E-Ink-Modus bleibt die App hell. Für Hell oder Dunkel E-Ink unten ausschalten."))
    else {
        ui.segmented(card, listOf(L.t("Hell"), L.t("Dunkel"), "System", L.t("Uhrzeit")), modes.indexOf(cur).coerceAtLeast(0)) { i ->
            prefs.edit().putString("nightMode", modes[i]).putString("uiTheme", "auto").putBoolean("night", modes[i] == "on").apply()
            changed(); reopen()
        }
        if (cur == "time") nightTimes(ui, card, prefs, changed)
    }
    // wie im Dokument: Standard-Seitenfarbe aller PDFs (einzelne PDFs stellt man im Dokument-Menü um)
    ui.label(card, L.t("Seiten aller PDFs (Standard)"))
    val papers = listOf("follow", "light", "dark")
    val paper = prefs.getString("paperMode", null) ?: if (prefs.getBoolean("darkPaper", true)) "follow" else "light"
    ui.segmented(card, listOf(L.t("Wie Design"), L.t("Immer hell"), L.t("Immer dunkel")), papers.indexOf(paper).coerceAtLeast(0)) { i ->
        prefs.edit().putString("paperMode", papers[i]).apply(); changed()
    }
    ui.hint(card, L.t("Einzelne PDFs stellst du im Dokument-Menü unter „Seiten dieser PDF“ auf Hell oder Dunkel."))
    accentSetting(act, ui, card, changed, reopen)
    orientationSetting(act, ui, card)
    ui.label(card, "E-Ink")
    val emodes = listOf("off", "mono", "color")
    ui.segmented(card, listOf(L.t("Aus"), L.t("Schwarz-Weiß"), L.t("Farbe")), emodes.indexOf(Ui.einkModeOf(prefs)).coerceAtLeast(0)) { i ->
        prefs.edit().putString("einkMode", emodes[i]).apply(); changed(); reopen()
    }
    ui.hint(card, L.t("Für E-Ink-Tablets: hoher Kontrast; Schwarz-Weiß zeichnet Tinte schwarz, Farbe macht Farben satter."))
    ui.hint(card, L.t("Schreiben, Gesten, Leiste, Speichern und Papier stellst du im geöffneten Dokument ein (Menü → Einstellungen)."))
}

/**
 * Keine Vollbild-Eingabe der Tastatur (Handy quer): sie verdeckt sonst Seite und Leisten, man sieht nicht, wo man schreibt.
 * Für jedes Eingabefeld, das in [act] den Fokus bekommt.
 */
internal fun noFullscreenIme(act: Activity) {
    act.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
        if (now is android.widget.EditText) {
            val f = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
            if (now.imeOptions and f != f) {
                now.imeOptions = now.imeOptions or f
                (act.getSystemService(Activity.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).restartInput(now)
            }
        }
    }
}

/** Ausrichtung (Ansicht): „auto“ folgt dem Lagesensor, sonst fest quer bzw. hochkant (beide Richtungen). */
internal fun applyOrientation(act: Activity) {
    act.requestedOrientation = when (act.getSharedPreferences("editor", Activity.MODE_PRIVATE).getString("orientation", "auto")) {
        "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER
    }
}

/** Auswahl der Ausrichtung – gilt für Bibliothek und Dokumente. */
internal fun orientationSetting(act: Activity, ui: PopupUi, card: LinearLayout) {
    val p = act.getSharedPreferences("editor", Activity.MODE_PRIVATE)
    val keys = listOf("auto", "landscape", "portrait")
    ui.label(card, L.t("Ausrichtung"))
    ui.segmented(card, listOf(L.t("Automatisch"), L.t("Immer quer"), L.t("Immer hochkant")), keys.indexOf(p.getString("orientation", "auto")).coerceAtLeast(0)) { i ->
        p.edit().putString("orientation", keys[i]).apply(); applyOrientation(act)
    }
    ui.hint(card, L.t("Liegt das Tablet flach, weiß Android nicht, wie herum es liegt – dann hilft „Immer quer“."))
}

/** Akzentfarbe: Vorschläge und eigene Farbe (Farbwähler). */
internal fun accentSetting(act: Activity, ui: PopupUi, card: LinearLayout, changed: () -> Unit, reopen: () -> Unit) {
    // E-Ink: der Akzent ist dort fest (schwarz bzw. dunkelblau) – die Auswahl hätte keine Wirkung
    if (Ui.eink) return
    // wie überall: Zeile „Akzentfarbe ●“, dahinter der Farbwähler (Hex, Ring, Vorgaben)
    ui.colorRow(card, Ui.ACCENT, L.t("Akzentfarbe")) {
        var picked = Ui.ACCENT
        ui.dialog(L.t("Akzentfarbe")) { c, close ->
            ui.colorPicker(c, picked, Ui.ACCENTS) { picked = it or 0xFF000000.toInt() }
            ui.button(c, L.t("Übernehmen"), primary = true) { close(); Ui.setAccent(act, picked); changed(); reopen() }
        }
    }
}

/** Rubrik „Über“: Version, Haftungshinweis, Projektseite, Lizenz und Bestandteile von Dritten. */
internal fun buildAboutPage(act: Activity, ui: PopupUi, card: LinearLayout) {
    fun open(url: String) { runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }.onFailure { Toast.makeText(act, L.t("Kein Browser gefunden"), Toast.LENGTH_LONG).show() } }
    ui.label(card, "PDF Canvas ${Updater.installed(act)}")
    ui.hint(card, L.t("Ein privates Projekt zum Beschriften von Uni-Skripten. Nutzung auf eigene Gefahr: ohne Gewährleistung und ohne Haftung für verlorene Daten oder falsche Rechenergebnisse. Wichtige Dateien bitte zusätzlich sichern."))
    ui.listRow(card, R.drawable.ic_cloud, L.t("Projektseite"), "github.com/tobibelm/pdf-canvas") { open("https://github.com/tobibelm/pdf-canvas") }
    ui.listRow(card, R.drawable.ic_file, L.t("Lizenz"), L.t("PolyForm Noncommercial 1.0.0 – nur nicht kommerziell")) { open("https://github.com/tobibelm/pdf-canvas/blob/main/LICENSE") }
    ui.listRow(card, R.drawable.ic_tools, L.t("Bestandteile von Dritten"), L.t("Bibliotheken und Schriften")) {
        ui.dialog(L.t("Bestandteile von Dritten"), width = 420) { c, _ ->
            ui.hint(c, L.t("Apache License 2.0: PdfBox-Android, OkHttp, AndroidX.\nSIL Open Font License 1.1: die mitgelieferten Schriften (OpenDyslexic, Atkinson Hyperlegible, Lato, Fira, Indie Flower, Pacifico, Open Sans, Caveat, EB Garamond, Liberation Sans).\nGoogle ML Kit (Handschrift-Erkennung, läuft auf dem Gerät) und Huawei Pen Engine (Stift-Vorhersage) unter deren eigenen Bedingungen."))
            ui.listRow(c, R.drawable.ic_file, L.t("Ausführlich im Projekt"), "THIRD_PARTY_NOTICES.md") { open("https://github.com/tobibelm/pdf-canvas/blob/main/THIRD_PARTY_NOTICES.md") }
        }
    }
    ui.hint(card, L.t("Datenschutz: kein Konto, keine Werbung. Netz nur auf Wunsch (WebDAV-Sync, Update-Prüfung, einmaliger Download des Handschrift-Modells)."))
}

/** Sprache der App: wie das Gerät, Deutsch oder Englisch. Umschalten baut die Ansicht neu auf (Notizen sind gesichert). */
internal fun languageSetting(act: Activity, ui: PopupUi, card: LinearLayout) {
    // in beiden Sprachen auffindbar
    ui.label(card, "Sprache · Language")
    val modes = listOf("system", "de", "en")
    ui.segmented(card, listOf(L.t("Wie System"), "Deutsch", "English"), modes.indexOf(L.mode(act)).coerceAtLeast(0)) { i ->
        if (modes[i] == L.mode(act)) return@segmented
        val was = L.en
        L.setMode(act, modes[i])
        if (L.en != was) act.recreate()
    }
}
