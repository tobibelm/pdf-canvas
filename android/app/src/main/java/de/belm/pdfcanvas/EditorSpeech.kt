package de.belm.pdfcanvas

import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import kotlin.math.roundToInt

// EditorActivity: Text vorlesen mit der Sprachausgabe des Geräts (offline, nichts verlässt das Tablet).
// Der Text wird in Sätze zerlegt und satzweise gesprochen – so gehen Pause, Vor/Zurück und Tempowechsel mittendrin.

internal fun EditorActivity.speaking() = ttsSpeaking

internal fun EditorActivity.stopSpeaking() {
    ttsGen++
    tts?.stop()
    ttsSpeaking = false
    ttsPaused = false
    ttsChunks = emptyList()
    ttsIdx = 0
    ttsPager = null
    if (hasTtsBar) ttsBar.visibility = View.GONE
}

/** Text in Sätze zerlegen (zu lange Sätze an Leerzeichen kürzen, kurze zusammenfassen). */
internal fun speechChunks(text: String, max: Int): List<String> {
    val limit = max.coerceIn(200, 800)
    val out = ArrayList<String>()
    val sb = StringBuilder()
    fun flush() { sb.toString().trim().takeIf { it.isNotEmpty() }?.let { out.add(it) }; sb.setLength(0) }
    // Vorlesen soll nicht „Punkt Punkt Punkt …“ sagen (Inhaltsverzeichnis) und getrennte Wörter („Randbedingun- gen“) zusammenfügen
    val cleaned = text
        .replace(Regex("(\\s?[.·]){4,}"), " ")
        .replace(Regex("(\\p{L})-[ \\t]+(?!(?:und|oder|bzw|sowie|bis)\\b)(\\p{Ll})"), "$1$2") // „Ein- und Ausgang“ bleibt
        .replace(Regex("[ \\t]+"), " ")
    for (s in cleaned.split(Regex("(?<=[.!?:;])\\s+|\\n+"))) {
        var t = s.trim()
        if (t.isEmpty()) continue
        while (t.length > limit) {
            val cut = t.lastIndexOf(' ', limit).takeIf { it > limit / 2 } ?: limit
            if (sb.isNotEmpty()) flush()
            out.add(t.substring(0, cut).trim()); t = t.substring(cut).trim()
        }
        if (sb.isNotEmpty() && sb.length + t.length + 1 > 160) flush()
        if (sb.isNotEmpty()) sb.append(' ')
        sb.append(t)
    }
    flush()
    return out
}

private fun EditorActivity.rateLabel() = java.util.Locale.ROOT.let { "%.2f".format(it, prefs.getFloat("ttsRate", 1f)).trimEnd('0').trimEnd('.') + "×" }

/** Leiste aktualisieren: Satz, Play/Pause, Tempo. */
internal fun EditorActivity.showSpeaking(starting: Boolean = false) {
    if (!hasTtsBar) return
    val clean = ttsChunks.getOrNull(ttsIdx)?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
    val short = if (clean.length > 26) clean.take(25) + "…" else clean
    ttsLabel.text = when {
        starting -> L.t("Startet …")
        ttsPaused -> L.t("Pausiert")
        short.isNotEmpty() -> short
        else -> L.t("Liest vor …")
    }
    updateSpeechButtons()
    ttsBar.visibility = View.VISIBLE
    avoidToolbar()
    ttsBar.bringToFront()
}

/** [text] vorlesen; läuft gerade etwas, wird es stattdessen angehalten. */
internal fun EditorActivity.speak(text: String, pager: ((Int, (String?) -> Unit) -> Unit)? = null) {
    if (speaking()) { stopSpeaking(); return }
    val clean = text.trim()
    if (clean.isEmpty()) { toast(L.t("Kein Text zum Vorlesen ausgewählt")); return }
    ttsSpeaking = true
    ttsPaused = false
    ttsPager = pager
    ttsChunks = speechChunks(clean, (TextToSpeech.getMaxSpeechInputLength() - 1))
    ttsIdx = 0
    showSpeaking(starting = true)
    val ready = tts
    if (ready != null && ttsReady) { playChunk(ready); return }
    ready?.shutdown()
    var engine: TextToSpeech? = null
    engine = TextToSpeech(this, { status ->
        main.post {
            val e = engine ?: return@post
            // überholter Aufruf (z. B. schnell Stopp → Vorlesen): inzwischen läuft eine andere Sprachausgabe
            if (isDestroyed || tts !== e) { e.shutdown(); return@post }
            if (status != TextToSpeech.SUCCESS) {
                stopSpeaking()
                toast(L.t("Keine Sprachausgabe auf dem Gerät eingerichtet"), long = true)
                e.shutdown(); if (tts === e) tts = null
                return@post
            }
            ttsReady = true
            if (!ttsSpeaking) return@post
            playChunk(e)
        }
    }, prefs.getString("ttsEngine", null))
    tts = engine; ttsReady = false
}

/** Aktuellen Satz sprechen; danach geht es von selbst weiter. */
private fun EditorActivity.playChunk(e: TextToSpeech) {
    if (!ttsSpeaking || ttsPaused) return
    val chunk = ttsChunks.getOrNull(ttsIdx)
    if (chunk == null) { stopSpeaking(); return }
    e.setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    )
    val lang = pickSpeechLanguage(e, prefs, chunk)
    if (lang == null) {
        stopSpeaking()
        toast(L.t("Die Sprachausgabe kann weder Deutsch noch Englisch. Unter Einstellungen → Vorlesen eine andere Engine wählen."), long = true)
        return
    }
    applySpeechPrefs(e, prefs, lang)
    val gen = ++ttsGen
    val idx = ttsIdx
    val id = "pc_${gen}_$idx"
    e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) { main.post { if (!isDestroyed && gen == ttsGen) { ttsStartedGen = gen; showSpeaking() } } }
        override fun onDone(utteranceId: String?) {
            main.post {
                if (isDestroyed || gen != ttsGen || !ttsSpeaking || ttsPaused) return@post
                ttsIdx = idx + 1
                if (ttsIdx < ttsChunks.size) { playChunk(e); return@post }
                // Ende des Textes: bei „Seite vorlesen“ (und eingeschaltetem „Weiterlesen“) mit der nächsten Seite weitermachen
                val more = ttsPager?.takeIf { prefs.getBoolean("ttsContinue", true) }
                if (more == null) { stopSpeaking(); return@post }
                ttsIdx = ttsChunks.size
                more(1) { t ->
                    main.post {
                        if (isDestroyed || gen != ttsGen || !ttsSpeaking || ttsPaused) return@post
                        val nc = t?.let { speechChunks(it, TextToSpeech.getMaxSpeechInputLength() - 1) }.orEmpty()
                        if (nc.isEmpty()) stopSpeaking() else { ttsChunks = nc; ttsIdx = 0; playChunk(e) }
                    }
                }
            }
        }
        @Deprecated("API < 21")
        override fun onError(utteranceId: String?) { fail(gen, null) }
        override fun onError(utteranceId: String?, errorCode: Int) { fail(gen, errorCode) }
        private fun fail(g: Int, code: Int?) {
            main.post {
                if (!isDestroyed && g == ttsGen && ttsSpeaking) {
                    stopSpeaking()
                    toast(if (code == null) L.t("Sprachausgabe fehlgeschlagen – bitte System-TTS prüfen") else L.t("Sprachausgabe fehlgeschlagen ({0})", code), long = true)
                }
            }
        }
    })
    if (e.speak(chunk, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
        stopSpeaking()
        toast(L.t("Sprachausgabe konnte Text nicht abspielen"), long = true)
    } else {
        showSpeaking()
        // kommt nichts an (z. B. die Sprachausgabe des Geräts kann kein Deutsch), nicht ewig „vorlesen“ anzeigen
        main.postDelayed({
            if (!isDestroyed && gen == ttsGen && ttsSpeaking && !ttsPaused && ttsStartedGen != gen) {
                stopSpeaking()
                toast(L.t("Die Sprachausgabe des Geräts startet nicht – vermutlich fehlt eine deutsche Stimme. Unter Einstellungen → Vorlesen lässt sich die Android-Sprachausgabe öffnen."), long = true)
            }
        }, 6000)
    }
}

internal fun EditorActivity.speechPauseToggle() {
    if (!ttsSpeaking) return
    ttsPaused = !ttsPaused
    if (ttsPaused) { ttsGen++; tts?.stop(); showSpeaking() } else tts?.let { playChunk(it) }
}

internal fun EditorActivity.skipByPage() = prefs.getString("ttsSkip", "satz") == "seite" && ttsPager != null

/** Symbole und Beschriftungen der Vorlese-Leiste passend zum Zustand (läuft/pausiert, Springen-Art, Tempo). */
internal fun EditorActivity.updateSpeechButtons() {
    if (!hasTtsBar) return
    ttsPlayBtn.setImageResource(if (ttsPaused) R.drawable.ic_play else R.drawable.ic_pause)
    ttsPlayBtn.contentDescription = if (ttsPaused) L.t("Weiter") else L.t("Pause")
    val page = skipByPage()
    ttsPrevBtn.setImageResource(if (page) R.drawable.ic_prev2 else R.drawable.ic_prev)
    ttsNextBtn.setImageResource(if (page) R.drawable.ic_next2 else R.drawable.ic_next)
    ttsPrevBtn.contentDescription = if (page) L.t("Vorige Seite") else L.t("Voriger Satz")
    ttsNextBtn.contentDescription = if (page) L.t("Nächste Seite") else L.t("Nächster Satz")
    // ohne „Seite vorlesen“ (z. B. nur eine Textauswahl) gibt es keine Seiten zum Springen: Schalter ausblenden
    ttsModeTv.visibility = if (ttsPager != null) View.VISIBLE else View.GONE
    ttsModeTv.text = if (page) L.t("Seite") else L.t("Satz")
    ttsRateTv.text = rateLabel()
}

/** [delta] Sätze oder – je nach Einstellung – Seiten vor (+) oder zurück (−). */
internal fun EditorActivity.speechSkip(delta: Int) {
    if (!ttsSpeaking) return
    val pager = ttsPager
    if (skipByPage() && pager != null) {
        val g = ++ttsGen; tts?.stop()
        pager(delta) { t ->
            main.post {
                // inzwischen weitergeblättert, neu gestartet oder gestoppt: diese Antwort ist überholt
                if (isDestroyed || g != ttsGen || !ttsSpeaking) return@post
                val nc = t?.let { speechChunks(it, TextToSpeech.getMaxSpeechInputLength() - 1) }.orEmpty()
                when {
                    nc.isNotEmpty() -> { ttsChunks = nc; ttsIdx = 0 }
                    delta > 0 -> { stopSpeaking(); return@post }   // letzte Seite erreicht
                    else -> ttsIdx = 0                              // erste Seite: von vorn
                }
                if (ttsPaused) showSpeaking() else tts?.let { playChunk(it) }
            }
        }
        return
    }
    ttsIdx = (ttsIdx + delta).coerceIn(0, (ttsChunks.size - 1).coerceAtLeast(0))
    if (ttsPaused) showSpeaking() else tts?.let { playChunk(it) }
}

/** Tempo in 0,25er-Schritten; wirkt sofort: der laufende Satz beginnt mit dem neuen Tempo von vorn. */
internal fun EditorActivity.speechRate(delta: Float) {
    val r = ((prefs.getFloat("ttsRate", 1f) + delta) * 4).roundToInt() / 4f
    applySpeechRateNow(r.coerceIn(0.5f, 2.5f))
}

/** Tippen auf die Zahl: zurück auf Normaltempo. */
internal fun EditorActivity.speechRateReset() = applySpeechRateNow(1f)

private fun EditorActivity.applySpeechRateNow(r: Float) {
    prefs.edit().putFloat("ttsRate", r).apply()
    showSpeaking()
    val e = tts ?: return
    if (!ttsSpeaking || ttsPaused) return
    // laufende Ausgabe anhalten, Tempo setzen, den Satz neu starten (manche Engines übernehmen das Tempo sonst erst später)
    ttsGen++
    val g = ttsGen
    e.stop()
    runCatching { e.setSpeechRate(r) }
    // nur neu starten, wenn inzwischen niemand gestoppt/weitergeschaltet oder die Engine gewechselt hat
    main.postDelayed({ if (!isDestroyed && ttsSpeaking && !ttsPaused && tts === e && g == ttsGen) playChunk(e) }, 80)
}
