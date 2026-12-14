package de.belm.pdfcanvas

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale

/**
 * Übersetzer mit ML Kit: je Sprache ein Sprachpaket (ca. 30 MB), einmal geladen, danach offline. Die Sprache des Textes
 * erkennt die App selbst („Automatisch“). Nichts wird an einen Server geschickt – nur die Pakete kommen aus dem Netz.
 */
object Tr {
    const val AUTO = "auto"
    /** Oben in jeder Liste: die wichtigsten Sprachen. */
    val FAVORITES = listOf("de", "en", "fr", "es", "it")

    /** Alle Sprachen (Code) – wichtigste zuerst, dann alphabetisch nach deutschem Namen. */
    val ALL: List<String> by lazy {
        FAVORITES + TranslateLanguage.getAllLanguages().filter { it !in FAVORITES }.sortedBy { name(it) }
    }

    fun name(code: String): String = if (code == AUTO) L.t("Automatisch")
        else Locale(code).getDisplayLanguage(if (L.en) Locale.ENGLISH else Locale.GERMAN).replaceFirstChar { it.uppercase() }.ifBlank { code }

    /** Sprachname (deutsch/englisch, auch „Englische“, „ins Englische“) → Code; null = keine Sprache. */
    internal fun langOf(word: String): String? {
        val w = word.trim().lowercase(Locale.GERMAN).removePrefix("ins ").trim()
        if (w.isEmpty()) return null
        for (c in TranslateLanguage.getAllLanguages()) {
            val de = Locale(c).getDisplayLanguage(Locale.GERMAN).lowercase(Locale.GERMAN)
            val en = Locale(c).getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ENGLISH)
            if (w == de || w == en || (w.startsWith(de) && w.length - de.length <= 2)) return c   // englisch, englische, englischen
        }
        return when (w) { "deutsch", "german" -> "de"; "englisch", "english" -> "en"; else -> null }
    }

    /**
     * Übersetzen in der Schnelleingabe: „Hand in Englisch“, „Hand auf Englisch“, „übersetze Haus nach Französisch“,
     * „translate house to german“. Ergebnis: Text und Zielsprache; null = keine Übersetzung gemeint.
     */
    fun parseQuick(q: String): Pair<String, String>? {
        val t = q.trim().trimEnd('?', '!', '.').trim()
        Regex("""^(?:übersetze|übersetz|übersetzen|translate)\s+(.+?)\s+(?:nach|in|auf|ins|to|into)\s+(\S+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(t)?.let { m -> langOf(m.groupValues[2])?.let { return m.groupValues[1].trim() to it } }
        Regex("""^(.+?)\s+(?:auf|in|nach|ins|to|into)\s+(\S+)$""", RegexOption.IGNORE_CASE).matchEntire(t)?.let { m ->
            // nur ausgeschriebene Sprachnamen (kein „en“ o. ä. – „5 m in cm“ bleibt Umrechnen)
            val w = m.groupValues[2]
            if (w.length > 3 && m.groupValues[1].any { it.isLetter() }) langOf(w)?.let { return m.groupValues[1].trim() to it }
        }
        return null
    }

    // ---- ML Kit ----

    private fun model(code: String) = TranslateRemoteModel.Builder(code).build()

    /** Geladene Sprachpakete. */
    fun downloaded(done: (Set<String>) -> Unit) {
        RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java)
            .addOnSuccessListener { set -> done(set.map { it.language }.toSet()) }
            .addOnFailureListener { done(emptySet()) }
    }

    fun download(code: String, done: (Boolean) -> Unit) {
        RemoteModelManager.getInstance().download(model(code), DownloadConditions.Builder().build())
            .addOnSuccessListener { done(true) }.addOnFailureListener { done(false) }
    }

    fun delete(code: String, done: () -> Unit) {
        RemoteModelManager.getInstance().deleteDownloadedModel(model(code)).addOnCompleteListener { done() }
    }

    /** Sprache des Textes; null = nicht erkannt. */
    fun detect(text: String, done: (String?) -> Unit) {
        LanguageIdentification.getClient().identifyLanguage(text)
            .addOnSuccessListener { c -> done(c.takeIf { it != "und" && it in TranslateLanguage.getAllLanguages() }) }
            .addOnFailureListener { done(null) }
    }

    sealed class Result {
        class Ok(val text: String, val from: String) : Result()
        /** Sprachpaket fehlt: erst laden (fragen), dann noch einmal. */
        class Missing(val code: String) : Result()
        class Fail(val msg: String) : Result()
    }

    /** Übersetzen; [from] = [AUTO] erkennt die Sprache selbst. Lädt nichts ungefragt. */
    fun translate(text: String, from: String, to: String, done: (Result) -> Unit) {
        if (text.isBlank()) { done(Result.Ok("", from)); return }
        fun go(src: String) {
            if (src == to) { done(Result.Ok(text, src)); return }
            downloaded { have ->
                val miss = listOf(src, to).firstOrNull { it !in have }
                if (miss != null) { done(Result.Missing(miss)); return@downloaded }
                val client = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(to).build())
                client.translate(text)
                    .addOnSuccessListener { done(Result.Ok(it, src)); client.close() }
                    .addOnFailureListener { done(Result.Fail(it.message ?: L.t("Übersetzen fehlgeschlagen"))); client.close() }
            }
        }
        // einzelne Wörter („Hand“) erkennt keiner sicher; ebenso, wenn es angeblich schon die Zielsprache ist:
        // dann ist es Deutsch (bzw. Englisch, wenn ins Deutsche übersetzt werden soll)
        if (from != AUTO) go(from)
        else detect(text) { c -> go(if (c == null || c == to) (if (to != "de") "de" else "en") else c) }
    }
}

/** Sprachpakete verwalten: laden und löschen (alle Sprachen, wichtigste oben). */
internal fun PopupUi.languagePacks(ctx: Context, onChange: () -> Unit = {}) {
    Tr.downloaded { have ->
        dialog(L.t("Sprachpakete"), sub = L.t("einmal laden (je ca. 30 MB), danach offline")) { card, close ->
            hint(card, L.t("Geladen: {0}", have.map { Tr.name(it) }.sorted().joinToString(", ").ifEmpty { L.t("noch keine") }))
            val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            for (c in Tr.ALL) {
                val has = c in have
                listRow(list, if (has) R.drawable.ic_check else R.drawable.ic_export, Tr.name(c), if (has) L.t("geladen · antippen zum Löschen") else L.t("laden")) {
                    close()
                    if (has) confirm(L.t("{0} löschen?", Tr.name(c)), L.t("Das Sprachpaket wird entfernt und lässt sich jederzeit neu laden."), L.t("Löschen")) {
                        Tr.delete(c) { onChange(); languagePacks(ctx, onChange) }
                    } else {
                        android.widget.Toast.makeText(ctx, L.t("{0} wird geladen …", Tr.name(c)), android.widget.Toast.LENGTH_SHORT).show()
                        Tr.download(c) { ok ->
                            android.widget.Toast.makeText(ctx, if (ok) L.t("{0} geladen", Tr.name(c)) else L.t("{0} nicht ladbar (kein Internet?)", Tr.name(c)), android.widget.Toast.LENGTH_SHORT).show()
                            onChange()
                        }
                    }
                }
            }
            card.addView(list)   // der Dialog scrollt selbst
        }
    }
}

/**
 * Übersetzer wie eine klassische Übersetzer-App: oben Ausgangssprache ▾ ⇄ Zielsprache ▾, darunter Eingabe und
 * Übersetzung (übersetzt beim Tippen), Kopieren, Auf Seite, Sprachpakete.
 */
class TranslatePanel(private val ctx: Context, private val onInsert: (String) -> Unit) {
    private val ui = PopupUi(ctx)
    private val d = ui.d
    private fun px(v: Float) = (v * d).toInt()
    private val prefs = ctx.getSharedPreferences("tr", Context.MODE_PRIVATE)
    private var from = prefs.getString("from", Tr.AUTO) ?: Tr.AUTO
    private var to = prefs.getString("to", "en") ?: "en"
    private lateinit var input: EditText
    private lateinit var out: TextView
    private lateinit var status: TextView
    private lateinit var langRow: LinearLayout
    private var gen = 0
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var detected: String? = null

    fun build(width: Int, preset: String? = null): View {
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(10f), px(4f), px(10f), px(10f)) }
        langRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        root.addView(langRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8f) })
        input = EditText(ctx).apply {
            hint = L.t("Text eingeben"); textSize = 18f; gravity = Gravity.TOP
            ui.styleInput(this)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3; maxLines = 8
            setText(preset ?: prefs.getString("text", "") ?: "")
        }
        root.addView(input, LinearLayout.LayoutParams(-1, -2))
        val outCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(12f), px(10f), px(12f), px(10f))
            background = GradientDrawable().apply { setColor(Ui.RAISED); cornerRadius = 10 * d; setStroke(px(1f), Ui.LINE) }
        }
        out = TextView(ctx).apply { textSize = 18f; setTextColor(Ui.TEXT); setTextIsSelectable(true); minLines = 3 }
        status = TextView(ctx).apply { textSize = 12f; setTextColor(Ui.TEXT2); setPadding(0, px(6f), 0, 0) }
        outCard.addView(out); outCard.addView(status)
        root.addView(outCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
        val acts = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun act(label: String, primary: Boolean, f: () -> Unit) = acts.addView(TextView(ctx).apply {
            text = L.t(label); textSize = 13f; gravity = Gravity.CENTER
            setTextColor(if (primary) Ui.PRIMARY_TEXT else Ui.TEXT)
            background = GradientDrawable().apply { setColor(if (primary) Ui.TEXT else Ui.TILE); cornerRadius = 10 * d; if (!primary) setStroke(px(1f), Ui.LINE) }
            foreground = ctx.getDrawable(R.drawable.bar_button)
            setPadding(px(8f), px(8f), px(8f), px(8f))
            setOnClickListener { f() }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(px(3f), px(10f), px(3f), 0) })
        act("Sprachpakete", false) { ui.languagePacks(ctx) { run() } }
        act("Kopieren", false) {
            val t = out.text.toString().ifBlank { return@act }
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Übersetzung", t))
            android.widget.Toast.makeText(ctx, L.t("Kopiert"), android.widget.Toast.LENGTH_SHORT).show()
        }
        act("Auf Seite", true) { out.text.toString().ifBlank { null }?.let { onInsert(it) } }
        root.addView(acts)
        // andere Übersetzer-Apps (Google Übersetzer, DeepL …) bleiben erreichbar
        root.addView(TextView(ctx).apply {
            text = L.t("Mit anderer App übersetzen …"); textSize = 13f; setTextColor(Ui.ACCENT); setPadding(px(4f), px(10f), px(4f), px(2f))
            setOnClickListener {
                val i = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
                    .putExtra(Intent.EXTRA_PROCESS_TEXT, input.text.toString()).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
                if (ctx.packageManager.queryIntentActivities(i, 0).isEmpty()) android.widget.Toast.makeText(ctx, L.t("Keine andere Übersetzer-App installiert"), android.widget.Toast.LENGTH_LONG).show()
                else ctx.startActivity(Intent.createChooser(i, L.t("Übersetzen mit …")))
            }
        })
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                prefs.edit().putString("text", s?.toString().orEmpty().take(5000)).apply()
                main.removeCallbacksAndMessages(null)
                main.postDelayed({ run() }, 450)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        langs()
        run()
        // leeres Feld: gleich tippen können
        if (preset == null && input.text.isEmpty()) {
            input.requestFocus()
            input.post {
                (ctx as? EditorActivity)?.imeWanted(true)
                (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(input, 0)
            }
        }
        return android.widget.ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(root) }
    }

    /** Sprachzeile: [Automatisch ▾] ⇄ [Englisch ▾]. */
    private fun langs() {
        langRow.removeAllViews()
        val srcItems = listOf(Tr.AUTO) + Tr.ALL
        val fromLabel = if (from == Tr.AUTO) Tr.name(Tr.AUTO) + (detected?.let { " (${Tr.name(it)})" } ?: "") else Tr.name(from)
        langRow.addView(ui.dropdown(fromLabel, srcItems.map { Tr.name(it) }) { i -> from = srcItems[i]; save(); langs(); run() }, LinearLayout.LayoutParams(0, -2, 1f))
        langRow.addView(TextView(ctx).apply {
            text = "⇄"; textSize = 18f; gravity = Gravity.CENTER; setTextColor(Ui.TEXT)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.TILE); setStroke(px(1f), Ui.LINE) }
            foreground = ctx.getDrawable(R.drawable.bar_button)
            contentDescription = L.t("Sprachen tauschen")
            setOnClickListener {
                // tauschen: die (erkannte) Ausgangssprache wird Ziel, die Übersetzung wird der neue Text
                val src = if (from == Tr.AUTO) detected ?: return@setOnClickListener else from
                from = to; to = src; save()
                out.text.toString().takeIf { it.isNotBlank() }?.let { input.setText(it) }
                langs(); run()
            }
        }, LinearLayout.LayoutParams(px(36f), px(36f)).apply { setMargins(px(8f), 0, px(8f), 0) })
        langRow.addView(ui.dropdown(Tr.name(to), Tr.ALL.map { Tr.name(it) }) { i -> to = Tr.ALL[i]; save(); langs(); run() }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun save() = prefs.edit().putString("from", from).putString("to", to).apply()

    /** Übersetzen (nur das Neueste zählt: [gen]). */
    private fun run() {
        val text = input.text.toString()
        val g = ++gen
        if (text.isBlank()) { out.text = ""; status.text = ""; return }
        status.text = L.t("übersetzt …")
        Tr.translate(text, from, to) { r ->
            if (g != gen || !input.isAttachedToWindow) return@translate
            when (r) {
                is Tr.Result.Ok -> {
                    out.text = r.text
                    status.text = ""
                    if (from == Tr.AUTO && r.from != detected) { detected = r.from; langs() }
                }
                is Tr.Result.Missing -> {
                    out.text = ""
                    status.text = L.t("Sprachpaket {0} fehlt – antippen zum Laden (ca. 30 MB)", Tr.name(r.code))
                    status.setOnClickListener {
                        status.setOnClickListener(null)
                        status.text = L.t("{0} wird geladen …", Tr.name(r.code))
                        Tr.download(r.code) { ok -> if (input.isAttachedToWindow) { if (ok) run() else status.text = L.t("{0} nicht ladbar (kein Internet?)", Tr.name(r.code)) } }
                    }
                }
                is Tr.Result.Fail -> { out.text = ""; status.text = r.msg }
            }
        }
    }
}

/** Übersetzer als schwebendes Fenster (wie der Rechner); [preset] = gleich diesen Text übersetzen. Nochmal antippen schließt. */
internal fun EditorActivity.showTranslate(preset: String? = null) {
    popup?.dismiss()
    if (trWin != null) { hideTranslate(); if (preset == null) return }
    val panel = TranslatePanel(this) { f ->
        val p = active.view.addTextCentered(TextBox(0f, 0f, cfg.textSizePt, cfg.text.color, f, TextKind.TEXT))
        toast(L.t("Auf Seite {0} eingefügt – mit „Auswahl“ verschieben", p + 1), long = true)
    }
    trWin = floatingWindow("trGeom", 460f,
        header = { head -> head.addView(TextView(this).apply { text = L.t("Übersetzer"); textSize = 16f; setTextColor(Ui.TEXT) }) },
        content = { w -> panel.build(w, preset) },
        onClose = { hideTranslate() })
    updateToolUi()
}

internal fun EditorActivity.hideTranslate() {
    trWin?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
    trWin = null
    updateToolUi()
}
