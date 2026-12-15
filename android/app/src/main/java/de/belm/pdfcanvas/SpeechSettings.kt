package de.belm.pdfcanvas

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import java.util.Locale
import kotlin.math.roundToInt

// Vorlesen: Sprache (Automatisch / Deutsch / Englisch), Stimme je Sprache, Engine, Tempo, Tonhöhe.

private val DE_WORDS = setOf("der", "die", "das", "und", "ist", "nicht", "ein", "eine", "mit", "von", "zu", "den", "im", "auf", "für", "sich", "dem", "des", "wir", "sie", "es", "bei", "als", "auch", "wird", "sind", "oder", "dass", "aus", "nach")
private val EN_WORDS = setOf("the", "and", "is", "of", "to", "in", "that", "for", "with", "are", "this", "as", "on", "be", "by", "it", "at", "from", "or", "an", "which", "we", "can", "have", "not")

/** „de“ oder „en“ – nach häufigen Wörtern; im Zweifel Deutsch. */
internal fun detectSpeechLang(text: String): String {
    var de = 0; var en = 0
    for (w in text.lowercase().split(Regex("[^a-zäöüß]+"))) {
        if (w in DE_WORDS) de++
        if (w in EN_WORDS) en++
    }
    return if (en > de + 1) "en" else "de"
}

/** Welche Sprache soll für [text] gesprochen werden? Einstellung „Automatisch“ erkennt sie am Text. */
internal fun speechLang(prefs: SharedPreferences, text: String): String = when (prefs.getString("ttsLang", "auto")) {
    "de" -> "de"
    "en" -> "en"
    else -> detectSpeechLang(text)
}

private fun localesOf(lang: String) = if (lang == "en") listOf(Locale.ENGLISH, Locale.US, Locale.UK) else listOf(Locale.GERMAN, Locale.GERMANY)

/** Sprache der Engine einstellen. Gibt die gewählte Sprache zurück, null wenn die Engine keine davon kann. */
internal fun pickSpeechLanguage(e: TextToSpeech, prefs: SharedPreferences, text: String): String? {
    val want = speechLang(prefs, text)
    val order = if (prefs.getString("ttsLang", "auto") == "auto") listOf(want, if (want == "de") "en" else "de") else listOf(want)
    for (lang in order) for (loc in localesOf(lang)) {
        val r = runCatching { e.setLanguage(loc) }.getOrElse { TextToSpeech.LANG_NOT_SUPPORTED }
        if (r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED) return lang
    }
    return null
}

/** Tempo, Tonhöhe und die gewählte Stimme dieser Sprache (nach [pickSpeechLanguage] aufrufen). */
internal fun applySpeechPrefs(e: TextToSpeech, prefs: SharedPreferences, lang: String) {
    runCatching {
        e.setSpeechRate(prefs.getFloat("ttsRate", 1f))
        e.setPitch(prefs.getFloat("ttsPitch", 1f))
        val name = prefs.getString("ttsVoice_$lang", null)
        if (name != null) e.voices?.firstOrNull { it.name == name && it.locale.language == lang }?.let { e.voice = it }
    }
}

private fun voiceTitle(v: Voice, n: Int): String =
    L.t("Stimme {0} · {1}", n, v.locale.toLanguageTag()) + if (v.isNetworkConnectionRequired) " · online" else ""

/** Rubrik „Vorlesen“. [reopen] baut sie nach einer Auswahl neu auf. */
internal fun buildSpeechSettings(act: Activity, ui: PopupUi, card: LinearLayout, prefs: SharedPreferences, reopen: () -> Unit) {
    var engine: TextToSpeech? = null
    var ready = false
    val enginePkg = prefs.getString("ttsEngine", null)
    engine = TextToSpeech(act, { st -> ready = st == TextToSpeech.SUCCESS }, enginePkg)
    card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {}
        override fun onViewDetachedFromWindow(v: View) { engine?.stop(); engine?.shutdown(); engine = null }
    })

    // Verhalten beim Vorlesen einer Seite
    ui.label(card, L.t("Beim Vorlesen"))
    ui.switchRow(card, L.t("Nach der Seite weiterlesen"), L.t("Liest die nächste Seite automatisch vor"), prefs.getBoolean("ttsContinue", true)) {
        prefs.edit().putBoolean("ttsContinue", it).apply()
    }
    ui.label(card, L.t("Springen mit den Pfeilen"))
    ui.segmented(card, listOf(L.t("Satz"), L.t("Seite")), if (prefs.getString("ttsSkip", "satz") == "seite") 1 else 0) { i ->
        prefs.edit().putString("ttsSkip", if (i == 1) "seite" else "satz").apply()
    }
    ui.hint(card, L.t("„Seite“ springt zur nächsten/vorigen Seite (nur bei „Seite vorlesen“). Die Art lässt sich auch in der Vorlese-Leiste umschalten."))

    // Sprache
    ui.label(card, L.t("Sprache"))
    val langs = listOf("auto", "de", "en")
    ui.segmented(card, listOf(L.t("Automatisch"), L.t("Deutsch"), L.t("Englisch")), langs.indexOf(prefs.getString("ttsLang", "auto")).coerceAtLeast(0)) { i ->
        prefs.edit().putString("ttsLang", langs[i]).apply(); reopen()
    }
    ui.hint(card, L.t("Automatisch erkennt Deutsch oder Englisch am Text und wechselt die Stimme von Satz zu Satz."))

    // Verfügbarkeit: zeigt sofort, ob die Engine Deutsch/Englisch überhaupt kann
    val status = android.widget.TextView(act).apply { textSize = 13f; setTextColor(Ui.MUTED); setPadding(0, 0, 0, (4 * ui.d).toInt()) }
    card.addView(status)
    card.postDelayed(object : Runnable {
        var tries = 0
        override fun run() {
            val e = engine ?: return
            if (!ready) { if (++tries < 20) card.postDelayed(this, 250); return }
            fun ok(lang: String) = localesOf(lang).any { l -> runCatching { e.isLanguageAvailable(l) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE }
            status.text = L.t("Diese Engine kann: Deutsch {0}   Englisch {1}", if (ok("de")) "✓" else "✗", if (ok("en")) "✓" else "✗")
        }
    }, 300)

    // Engine
    ui.label(card, L.t("Sprachausgabe"))
    ui.listRow(card, R.drawable.ic_settings, L.t("Engine wählen"), enginePkg?.split('.')?.takeLast(2)?.joinToString(".") ?: L.t("Standard des Geräts")) {
        val list = runCatching { engine?.engines }.getOrNull().orEmpty()
        if (!ready || list.isEmpty()) {
            // gemerkte Engine startet nicht mehr (z. B. deinstalliert): Weg zurück auf die Standard-Engine anbieten,
            // sonst käme man hier nie wieder heraus (ready bleibt dann für immer false)
            if (!ready && enginePkg != null) {
                ui.dialog(L.t("Sprachausgabe-Engine"), width = 360) { c, close ->
                    ui.hint(c, L.t("Die gespeicherte Sprachausgabe startet nicht mehr – vermutlich wurde sie deinstalliert."))
                    ui.listRow(c, R.drawable.ic_check, L.t("Standard des Geräts"), L.t("aktiv")) {
                        prefs.edit().remove("ttsEngine").apply(); resetSpeech(act); close(); reopen()
                    }
                }
                return@listRow
            }
            Toast.makeText(act, L.t("Engines werden noch geladen – gleich nochmal"), Toast.LENGTH_SHORT).show(); return@listRow
        }
        ui.dialog(L.t("Sprachausgabe-Engine"), width = 360) { c, close ->
            ui.listRow(c, R.drawable.ic_check, L.t("Standard des Geräts"), if (enginePkg == null) L.t("aktiv") else null) {
                prefs.edit().remove("ttsEngine").apply(); resetSpeech(act); close(); reopen()
            }
            for (en in list) ui.listRow(c, R.drawable.ic_read, en.label, if (en.name == enginePkg) L.t("aktiv") else null) {
                prefs.edit().putString("ttsEngine", en.name).apply(); resetSpeech(act); close(); reopen()
            }
        }
    }

    // Stimmen je Sprache
    for (lang in listOf("de", "en")) {
        if (prefs.getString("ttsLang", "auto").let { it != "auto" && it != lang }) continue
        val cur = prefs.getString("ttsVoice_$lang", null)
        val name = if (lang == "de") L.t("Deutsch") else L.t("Englisch")
        ui.listRow(card, R.drawable.ic_speaker, L.t("Stimme {0}", name), if (cur == null) L.t("Automatisch") else L.t("gewählt")) {
            val e = engine
            val all = if (ready) runCatching { e?.voices?.toList() }.getOrNull().orEmpty() else emptyList()
            val list = all.filter { it.locale.language == lang }.sortedBy { it.isNetworkConnectionRequired }
            when {
                !ready -> Toast.makeText(act, L.t("Stimmen werden noch geladen – gleich nochmal"), Toast.LENGTH_SHORT).show()
                list.isEmpty() -> Toast.makeText(act, L.t("Diese Engine hat keine {0}-Stimme. Engine wechseln oder in den Android-Einstellungen eine installieren.", name), Toast.LENGTH_LONG).show()
                else -> ui.dialog(L.t("Stimme {0}", name), width = 340) { c, close ->
                    ui.listRow(c, R.drawable.ic_check, L.t("Automatisch"), if (cur == null) L.t("aktiv") else null) {
                        prefs.edit().remove("ttsVoice_$lang").apply(); close(); reopen()
                    }
                    list.forEachIndexed { i, v ->
                        ui.listRow(c, R.drawable.ic_read, voiceTitle(v, i + 1), if (v.name == cur) L.t("aktiv") else null) {
                            prefs.edit().putString("ttsVoice_$lang", v.name).apply(); close(); reopen()
                        }
                    }
                }
            }
        }
    }

    // Tempo & Klang
    ui.label(card, L.t("Geschwindigkeit & Klang"))
    ui.slider(card, L.t("Tempo"), 0.5f, 2.5f, prefs.getFloat("ttsRate", 1f), false, { String.format(L.locale, "%.2f×", it) }) {
        prefs.edit().putFloat("ttsRate", (it * 20).roundToInt() / 20f).apply()
    }
    ui.slider(card, L.t("Tonhöhe"), 0.5f, 1.5f, prefs.getFloat("ttsPitch", 1f), false, { String.format(L.locale, "%.2f", it) }) {
        prefs.edit().putFloat("ttsPitch", (it * 20).roundToInt() / 20f).apply()
    }

    fun probe(sample: String) {
        val e = engine
        if (!ready || e == null) { Toast.makeText(act, L.t("Sprachausgabe startet noch …"), Toast.LENGTH_SHORT).show(); return }
        e.stop()
        val lang = pickSpeechLanguage(e, prefs, sample)
        if (lang == null) { Toast.makeText(act, L.t("Diese Engine kann weder Deutsch noch Englisch."), Toast.LENGTH_LONG).show(); return }
        applySpeechPrefs(e, prefs, lang)
        var started = false
        e.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { started = true }
            override fun onDone(utteranceId: String?) {}
            @Deprecated("API < 21") override fun onError(utteranceId: String?) {}
        })
        e.speak(sample, TextToSpeech.QUEUE_FLUSH, null, "probe")
        card.postDelayed({
            if (!started && card.isAttachedToWindow) Toast.makeText(act, L.t("Keine Wiedergabe – für diese Sprache fehlt eine Stimme. Eine installieren oder eine andere Engine wählen."), Toast.LENGTH_LONG).show()
        }, 5000)
    }
    val pl = prefs.getString("ttsLang", "auto")
    if (pl == "auto" || pl == "de") ui.button(card, L.t("Probe anhören (Deutsch)"), primary = pl != "en") { probe("Das ist eine Hörprobe. So klingt das Vorlesen mit diesen Einstellungen.") }
    if (pl == "auto" || pl == "en") ui.button(card, L.t("Probe anhören (Englisch)"), primary = pl == "en") { probe("This is a sample. This is how reading aloud sounds with these settings.") }
    ui.hint(card, L.t("Mehr Stimmen oder Sprachen installierst du in den Sprachausgabe-Einstellungen von Android."))
    ui.listRow(card, R.drawable.ic_settings, L.t("Android-Sprachausgabe öffnen")) {
        runCatching { act.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            .onFailure { runCatching { act.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) } }
    }
}

/** Die Engine hat gewechselt: eine schon laufende Sprachausgabe des Editors verwerfen, die nächste startet neu. */
private fun resetSpeech(act: Activity) {
    (act as? EditorActivity)?.let { it.stopSpeaking(); it.tts?.shutdown(); it.tts = null; it.ttsReady = false }
}
