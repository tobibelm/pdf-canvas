package de.belm.pdfcanvas

import android.content.Context
import java.util.Locale

/**
 * Sprache der App: Deutsch (Standard, die Texte im Code sind deutsch) oder Englisch.
 * `L.t("Deutscher Text")` liefert im englischen Modus die Übersetzung aus den EN_*-Wörterbüchern (L10n*.kt), sonst den
 * deutschen Text unverändert. Platzhalter: `L.t("Seite {0} von {1}", a, b)`.
 * Übersetzt wird beim Anzeigen – nie in Werten, die gespeichert oder verglichen werden (Einstellungs-Schlüssel, JSON, Einheiten).
 */
object L {
    /** Einstellung: "system" (wie das Gerät), "de" oder "en". */
    const val PREF = "appLang"

    @Volatile var en = false
        private set

    fun prefs(ctx: Context) = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)
    fun mode(ctx: Context) = prefs(ctx).getString(PREF, "system") ?: "system"

    /** Beim Start jeder Activity (vor dem Aufbau der Oberfläche). */
    fun init(ctx: Context) {
        en = when (mode(ctx)) {
            "en" -> true
            "de" -> false
            // (Robolectric-Tests laufen mit englischem System: dort bleibt es deutsch, die Tests prüfen deutsche Texte)
            else -> Locale.getDefault().language != "de" && android.os.Build.FINGERPRINT != "robolectric"
        }
    }

    fun setMode(ctx: Context, m: String) { prefs(ctx).edit().putString(PREF, m).apply(); init(ctx) }

    /** Für Zahlen und Datum: deutsch „1,5“ / englisch „1.5“. */
    val locale: Locale get() = if (en) Locale.US else Locale.GERMANY
    /** Dezimalzeichen der Anzeige. */
    val dec: Char get() = if (en) '.' else ','

    fun t(de: String): String = if (!en) de else EN[de] ?: de

    /** Mehrdeutiger Text ([de] heißt im Englischen hier anders, z. B. „Masse“ → Ground): Wörterbuch-Schlüssel „de#ctx“. */
    fun tc(de: String, ctx: String): String = if (!en) de else EN["$de#$ctx"] ?: t(de)

    fun t(de: String, vararg args: Any?): String {
        var s = t(de)
        // von hinten nach vorn: {10} vor {1}, und ein „{1}“ im Text eines Arguments wird nicht noch einmal ersetzt
        for (i in args.indices.reversed()) s = s.replace("{$i}", args[i].toString())
        return s
    }

    /** Texte aus XML-Layouts übersetzen (einmal nach setContentView). */
    fun tree(v: android.view.View) {
        if (!en) return
        if (v is android.widget.TextView) v.text?.toString()?.let { s -> EN[s]?.let { v.text = it } }
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) tree(v.getChildAt(i))
    }

    /** Alle Wörterbücher (je Bereich eine Datei). */
    val EN: Map<String, String> by lazy {
        HashMap<String, String>().apply {
            putAll(EN_CORE); putAll(EN_LIB); putAll(EN_MENUS); putAll(EN_SAVE); putAll(EN_CALC); putAll(EN_EDITOR); putAll(EN_MISC)
        }
    }
}

/** Grundbegriffe, die überall vorkommen. */
internal val EN_CORE = mapOf(
    // mehrdeutig (L.tc)
    "Masse#shape" to "Ground",
    "Größe#conv" to "Quantity",
    "Stärke#line" to "Width",
    "Ausrichtung#align" to "Alignment",
    "Leere PDF#error" to "Empty PDF",
    "Wird kopiert" to "Copying",
    "Sprache" to "Language",
    "Wie System" to "System",
    "Sprache der App" to "App language",
    "Die App startet die Ansicht neu, damit alle Texte wechseln." to "The app reloads the view so all texts switch.",
)
