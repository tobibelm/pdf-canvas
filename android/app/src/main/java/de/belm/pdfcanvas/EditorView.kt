package de.belm.pdfcanvas

import android.content.res.Configuration
import android.view.View
import android.widget.PopupWindow

// EditorActivity: Ansicht – Nachtmodus (von Hand, wie Android, nach Uhrzeit), Papier hell/dunkel, Tools hell/dunkel.

/** Nachtmodus-Einstellung: "off", "on", "system" (wie Android) oder "time" (feste Uhrzeit). */
internal fun EditorActivity.nightMode(): String =
    prefs.getString("nightMode", null) ?: if (prefs.getBoolean("night", false)) "on" else "off"

/** Papier: "follow" (wie das Design), "light" (immer hell) oder "dark" (immer dunkel). */
internal fun EditorActivity.paperMode(): String =
    prefs.getString("paperMode", null) ?: if (prefs.getBoolean("darkPaper", true)) "follow" else "light"

/** Was der automatische Nachtmodus jetzt verlangt; null = von Hand (nichts automatisch umschalten). */
internal fun EditorActivity.autoNight(): Boolean? = when (nightMode()) {
    "system" -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    "time" -> {
        val c = java.util.Calendar.getInstance()
        val now = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
        val from = prefs.getInt("nightFrom", 20 * 60); val to = prefs.getInt("nightTo", 7 * 60)
        // über Mitternacht (20–7 Uhr) oder am Tag (z. B. 13–15 Uhr)
        if (from <= to) now in from until to else now >= from || now < to
    }
    else -> null
}

/** Ob der Nachtmodus gerade aktiv ist (auch wenn Papier hell bleibt). */
internal fun EditorActivity.nightActiveNow(): Boolean =
    autoNight() ?: prefs.getBoolean("night", nightMode() == "on")

/** Ob das Papier im Editor jetzt dunkel gezeichnet werden soll. */
internal fun EditorActivity.paperNightNow(): Boolean = when (paperMode()) {
    "light" -> false
    "dark" -> true
    else -> nightActiveNow()
}

/** Eigene Seitenfarbe einer PDF: "light", "dark" oder null (folgt der allgemeinen Papierfarbe). Wird pro Datei gemerkt. */
internal fun EditorActivity.docPaper(sha: String?): String? = sha?.let { prefs.getString("docPaper_$it", null) }

/** Ob die Seiten in diesem Fenster dunkel gezeichnet werden: eigene Wahl der PDF, sonst die allgemeine Einstellung. */
internal fun EditorActivity.paperNightFor(p: EditorActivity.Pane): Boolean = when (docPaper(p.s?.sha)) {
    "light" -> false
    "dark" -> true
    else -> paperNightNow()
}

/** Seitenfarbe in allen Fenstern neu setzen (jedes nach seiner PDF). */
internal fun EditorActivity.applyPaper() = panes.forEach {
    val dark = paperNightFor(it)
    if (it.view.night != dark) { it.view.night = dark; it.view.invalidate() }
}

/** Seitenfarbe einer PDF festlegen ([mode] null = wieder automatisch). */
internal fun EditorActivity.setDocPaper(sha: String, mode: String?) {
    prefs.edit().apply { if (mode == null) remove("docPaper_$sha") else putString("docPaper_$sha", mode) }.apply()
    applyPaper()
}

/** Nachtmodus (Papier + ggf. Tools) auf alle Fenster anwenden; PDFs mit eigener Seitenfarbe behalten sie. */
internal fun EditorActivity.applyNightState(nightOn: Boolean) {
    prefs.edit().putBoolean("night", nightOn).apply()
    applyPaper()
    refreshUiTheme(nightOn)
}

/** Automatischen Nachtmodus anwenden (beim Zurückkehren in die App und jede Minute). */
internal fun EditorActivity.applyNight(force: Boolean = false) {
    val b = autoNight() ?: run { lastAutoNight = null; return }
    // nur beim Wechsel (z. B. 20:00) umschalten – von Hand (Geste) Umgeschaltetes bleibt bis dahin
    if (!force && b == lastAutoNight) return
    lastAutoNight = b
    applyNightState(b)
}

/** Android-Statusleiste ausblenden + Systemleisten-Icons hell/dunkel passend zum Theme. */
@Suppress("DEPRECATION")
internal fun EditorActivity.applyStatusBar() {
    val hide = prefs.getBoolean("hideStatus", true)
    // Vollbild: Hat ein Panel/Menü den Fokus, nimmt Android der Activity das FULLSCREEN-Flag weg und malt die Statusleistenfarbe über die Werkzeugleiste – transparent, dann bleibt nichts zu sehen
    window.statusBarColor = if (hide) android.graphics.Color.TRANSPARENT else Ui.DEEP
    var flags = if (hide)
        View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    else 0
    if (!Ui.dark) {
        flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }
    window.decorView.systemUiVisibility = flags
}

/** Panels und Menüs sind eigene Fenster: ohne die Vollbild-Flags der Activity holen sie die Systemleisten zurück, solange sie den Fokus haben. */
@Suppress("DEPRECATION")
internal fun EditorActivity.keepImmersive(v: View) {
    val f = window.decorView.systemUiVisibility
    v.systemUiVisibility = f
    // Huawei: allein am Inhalt reicht es nicht, das Popup-Fenster selbst bekommt die Flags, sobald es angebunden ist
    v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(a: View) { a.rootView.systemUiVisibility = f }
        override fun onViewDetachedFromWindow(a: View) {}
    })
}

/**
 * Popup zeigen, ohne dass beim Fokuswechsel die Systemleiste kurz herunterkommt: erst nicht fokussierbar zeigen
 * (die Activity behält Fokus und Vollbild-Flags), den Fokus erst nach dem ersten Zeichnen übernehmen.
 */
internal fun PopupWindow.showSoft(parent: View, gravity: Int, x: Int, y: Int) {
    val wantFocus = isFocusable
    isFocusable = false
    showAtLocation(parent, gravity, x, y)
    if (wantFocus) contentView.post { if (isShowing) { isFocusable = true; update() } }
}

internal fun hhmm(min: Int) = "%02d:%02d".format(min / 60 % 24, min % 60)
