package de.belm.pdfcanvas

import android.graphics.RectF
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.Ink
import com.google.mlkit.vision.digitalink.RecognitionContext
import com.google.mlkit.vision.digitalink.WritingArea

/**
 * Handschrift erkennen (ML Kit Digital Ink, läuft auf dem Gerät; das Sprachmodell wird einmal geladen):
 * Lasso um Geschriebenes → „Erkennen“ → als Text einsetzen, ausrechnen („= 10“ daneben), im Rechner öffnen oder plotten.
 */
object InkRecog {
    val model: DigitalInkRecognitionModel by lazy {
        DigitalInkRecognitionModel.builder(DigitalInkRecognitionModelIdentifier.fromLanguageTag("de-DE")!!).build()
    }

    /** Striche (Seiten-Koordinaten) → ML-Kit-Ink; Zeitstempel gleichmäßig erfunden (gespeichert sind nur die Punkte). */
    fun ink(strokes: List<Stroke>): Ink {
        val b = Ink.builder()
        var t = 0L
        // in Schreibreihenfolge: so wie gespeichert (neuere Striche hinten)
        for (s in strokes) {
            if (s.n == 0) continue
            val sb = Ink.Stroke.builder()
            for (i in 0 until s.n) { sb.addPoint(Ink.Point.create(s.x(i), s.y(i), t)); t += 8 }
            b.addStroke(sb.build()); t += 120
        }
        return b.build()
    }

    /** Beste Erkennung eines Teils (für [MathLayout.eval]); null, wenn nichts erkannt wurde. */
    fun leaf(strokes: List<Stroke>, cb: (String?) -> Unit) {
        val b = floatArrayOf(strokes.minOf { it.minX }, strokes.minOf { it.minY }, strokes.maxOf { it.maxX }, strokes.maxOf { it.maxY })
        val ctx = RecognitionContext.builder().setPreContext("").setWritingArea(WritingArea((b[2] - b[0]).coerceAtLeast(1f), (b[3] - b[1]).coerceAtLeast(1f))).build()
        val rec = runCatching { DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model).build()) }.getOrNull() ?: return cb(null)
        rec.recognize(ink(strokes), ctx)
            .addOnCompleteListener { rec.close() }
            .addOnSuccessListener { r -> cb(pickLeaf(r.candidates.map { it.text.trim() }.filter { it.isNotEmpty() })) }
            .addOnFailureListener { cb(null) }
    }

    /** Sieht wie ein Wort aus (drei Buchstaben hintereinander, ohne Funktionsnamen): dann sind Hochzahlen nur wackelnde Buchstaben. */
    fun wordy(s: String) = Regex("[A-Za-zÄÖÜäöüß]{3,}").containsMatchIn(s.replace(Regex("(?i)arcsin|arccos|arctan|sinh|cosh|tanh|sin|cos|tan|log|exp|abs|sqrt|wurzel"), ""))

    /** Einzelnes Zeichen unter Wurzel/Bruch: ein Buchstabe, der wie eine Ziffer aussieht („o“, „l“, „s“), ist eher die Zahl dahinter. */
    fun pickLeaf(c: List<String>): String? {
        val best = c.firstOrNull() ?: return null
        if (best.length != 1 || best[0] !in "oOlI|sSzZbgq") return best
        return c.take(4).firstOrNull { it.all { ch -> ch.isDigit() } } ?: best
    }

    private val SUP = mapOf('⁰' to '0', '¹' to '1', '²' to '2', '³' to '3', '⁴' to '4', '⁵' to '5', '⁶' to '6', '⁷' to '7', '⁸' to '8', '⁹' to '9', '⁻' to '−', '⁺' to '+')
    /** Funktionsnamen, wie sie die Erkennung liefert (groß, „arcsin“, „Wurzel“ …) → Rechner-Schreibweise. */
    private val FN = listOf("arcsin" to "asin", "arccos" to "acos", "arctan" to "atan", "asin" to "asin", "acos" to "acos", "atan" to "atan",
        "sinh" to "sinh", "cosh" to "cosh", "tanh" to "tanh", "sin" to "sin", "cos" to "cos", "tan" to "tan", "tg" to "tan",
        "ln" to "ln", "lg" to "log", "log" to "log", "exp" to "exp", "abs" to "abs", "sqrt" to "√", "wurzel" to "√")
    private const val FNS = "asin|acos|atan|sinh|cosh|tanh|sin|cos|tan|ln|log|exp|abs"

    /**
     * Erkannten Text in Rechner-Schreibweise bringen: √ (auch „V9“, „sqrt“, „Wurzel“), sin/cos/tan/ln/log (auch groß
     * geschrieben, ohne Klammer: „sin30“ → sin(30)), Hochzahlen (²,³ → ^(2)), π („pi“, „Π“), Mal/Geteilt/Minus-Zeichen,
     * typische Verwechsler zwischen Ziffern (O → 0, l/I/| → 1). [keepX]: x bleibt Variable (Plotten).
     */
    fun toMath(s: String, keepX: Boolean = false): String {
        var e = s.trim().trimEnd('=', ' ')
        // Hochzahlen-Zeichen → ^(…)
        e = Regex("[⁰¹²³⁴⁵⁶⁷⁸⁹⁻⁺]+").replace(e) { m -> "^(" + m.value.map { SUP[it] }.joinToString("") + ")" }
        e = e.replace(" ", "").replace("\u2009", "")
        e = e.replace("°", "").replace("˚", "")   // Gradzeichen: der Rechner rechnet ohnehin in Grad
        // Betragsstriche |−3| (vor der Verwechslung | → 1); „|+|“ aus „1+1“ hat keine Ziffer innen und bleibt
        e = Regex("\\|([0-9(−\\-][^|]*[0-9)])\\|").replace(e) { "abs(" + it.groupValues[1] + ")" }
        // Prozent: 20% = (20÷100), „20% von 50“ = 20% × 50
        e = Regex("([0-9]+(?:[.,][0-9]+)?)%").replace(e) { "(" + it.groupValues[1] + "÷100)" }
        e = Regex("(?i)(?<=[0-9)])von(?=[0-9(])").replace(e, "×")
        // Zehnerpotenz „2,5e3“ → 2,5E3
        e = Regex("(?<=[0-9])e(?=[+\\-−]?[0-9])").replace(e, "E")
        // Funktionsnamen (egal ob groß/klein)
        for ((from, to) in FN) e = Regex("(?i)(?<![a-z])$from(?![a-z])").replace(e, to)
        e = Regex("(?i)(?<![a-z])(pi|Π)(?![a-z])").replace(e, "π")
        // sin²(30) = (sin(30))²
        e = Regex("($FNS)\\^\\((\\d)\\)\\(([^()]*)\\)").replace(e) { "(" + it.groupValues[1] + "(" + it.groupValues[3] + "))^(" + it.groupValues[2] + ")" }
        // (2+3)2 = (2+3)·2
        e = e.replace(Regex("(?<=\\))(?=[0-9π√∛])"), "×")
        // Komma ist das Dezimalzeichen; ein Punkt zwischen Zahlen ist der Malpunkt (die Erkennung liefert ihn als „.“)
        e = Regex("(?<=[0-9)π])[.•∙⋅](?=[0-9(π√])").replace(e, "×")
        // „V“ vor einer Zahl/Klammer (am Anfang oder nach einem Rechenzeichen) ist eine Wurzel
        e = Regex("(^|[+\\-−×÷*/(^=])[Vv√](?=[0-9(π${if (keepX) "x" else ""}])").replace(e) { it.groupValues[1] + "√" }
        // Verwechsler mitten in Zahlen
        e = Regex("(?<=[0-9])[Oo](?=[0-9+\\-−×÷*/^):.,]|$)").replace(e, "0")
        e = Regex("(?<=^|[+\\-−×÷*/(^:])[Oo](?=[0-9.,])").replace(e, "0")
        e = Regex("(?<=[0-9+\\-−×÷*/(])[lI|](?=[0-9)+\\-−×÷*/]|$)|^[lI|](?=[0-9+\\-−×÷*/])").replace(e, "1")
        // Funktion ohne Klammer: „sin30“, „√9“, „ln2“ → Argument einklammern (Zahl, π, x oder Zahl mit x)
        val arg = if (keepX) "[0-9.,]+x?|π|x" else "[0-9.,]+|π"
        e = Regex("($FNS|√|∛)(?!\\()($arg)").replace(e) { it.groupValues[1] + "(" + it.groupValues[2] + ")" }
        // Mal: x/X/·/* zwischen Zahlen bzw. Klammern; Geteilt: „:“; Minus
        e = e.replace(Regex("(?<=[0-9)π])[·*](?=[0-9(π√a-z])"), "×")
        if (!keepX) e = e.replace(Regex("(?<=[0-9)])[xX](?=[0-9(√])"), "×")
        e = e.replace(':', '÷').replace('-', '−').replace('–', '−')
        if (!keepX) e = e.replace('/', '÷')
        return e
    }

    /** Rechnung aus erkanntem Text (siehe [toMath]); null = sieht nicht nach Rechnung aus. */
    fun calcExpr(s: String): String? {
        val e = toMath(s).substringBefore('=').trim()   // „3+4=7“: gerechnet wird, was vor dem „=“ steht
        if (e.isEmpty() || e.none { it.isDigit() || it == 'π' || it == 'e' }) return null
        // eine Unbekannte (x, y …) ist keine Rechnung, sondern eine Funktion (→ Plotten)
        if (Regex("(?<![a-zA-Z])[xyXY](?![a-zA-Z])").containsMatchIn(e)) return null
        // übrige Buchstaben nur als bekannte Funktionen
        // (j: imaginäre Einheit, e: Eulersche Zahl, E: Zehnerpotenz zwischen Zahlen)
        if (Regex("[a-zA-Z]+").findAll(e.replace(Regex("(?<=[0-9,.])E(?=[+\\-−]?[0-9])"), "")).any { it.value != "j" && it.value != "e" && !Regex("^($FNS)$").matches(it.value) }) return null
        return if (e.any { it in "+−×÷^√∛π∠" } || Regex("($FNS)\\(").containsMatchIn(e) || Regex("[0-9)]!").containsMatchIn(e) || Regex("[0-9,.]E[+\\-−]?[0-9]").containsMatchIn(e)) e else null
    }

    /** Funktion zum Plotten: enthält x; „y=“ / „f(x)=“ vorne weg. */
    fun plotExpr(s: String): String? {
        var e = s.trim().replace(" ", "")
        e = e.replace(Regex("^(y|f\\(x\\)|f)="), "")
        if (!e.contains('x') && !e.contains('X') || e.contains('=')) return null
        e = toMath(e, keepX = true).replace('X', 'x')
        return e.replace('·', '*')
    }
}

/** Auswahl-Leiste → „Erkennen“. */
internal fun EditorActivity.recognizeSelection() {
    val v = active.view
    val s = v.sel ?: return
    // Handschrift = Stift-Striche; gerade gezogene Striche („1“, „+“, „−“) wurden evtl. zur Linie begradigt – gehören dazu
    val strokes = s.strokes.filter { it.tool == Tool.PEN && (it.shape == null || it.shape == Shape.LINE) }
    if (strokes.isEmpty()) { toast(L.t("In der Auswahl ist keine Handschrift")); return }
    val mgr = runCatching { RemoteModelManager.getInstance() }.getOrElse { toast(L.t("Handschrift-Erkennung startet nicht: {0}", it.message)); return }
    val busy = ui.busy(L.t("Erkenne …"))
    fun fail(msg: String) { busy.dismiss(); toast(msg) }
    fun run() {
        val ink = InkRecog.ink(strokes)
        val ctx = RecognitionContext.builder().setPreContext("")
            .setWritingArea(WritingArea(s.bounds.width().coerceAtLeast(1f), s.bounds.height().coerceAtLeast(1f))).build()
        val rec = runCatching { DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(InkRecog.model).build()) }
            .getOrElse { fail(L.t("Erkenner startet nicht: {0}", it.message)); return }
        rec.recognize(ink, ctx)
            .addOnCompleteListener { rec.close() }
            .addOnSuccessListener { r ->
                if (isDestroyed) return@addOnSuccessListener
                busy.dismiss()
                // Vorschläge, die sich nur in Leerzeichen unterscheiden („7 +1“, „7+ 1“), nur einmal
                val c = r.candidates.map { it.text.trim() }.filter { it.isNotBlank() }.distinctBy { it.replace(" ", "") }
                // Bruch / Wurzel: Teile einzeln erkennen und zusammensetzen (steht dann als erster Vorschlag)
                val plan = MathLayout.parse(strokes)
                if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) android.util.Log.d("MathLayout", "plan=" + plan.map { it.javaClass.simpleName } + " strokes=" + strokes.joinToString { s -> (0 until s.n).joinToString(",", "[", "]") { "%.0f/%.0f".format(s.x(it), s.y(it)) } })
                // gewählte Art (oben im Ergebnis umstellbar): Text = nur Schrift, Formel = als Rechnung/Formel lesen
                val mode = prefs.getInt("recogMode", RECOG_AUTO)
                val asText = mode == RECOG_TEXT || mode == RECOG_AUTO && (MathLayout.isPlain(plan) || MathLayout.onlyScripts(plan) && InkRecog.wordy(c.firstOrNull().orEmpty()))
                if (c.isEmpty() && (asText || MathLayout.isPlain(plan))) toast(L.t("Nichts erkannt"))
                else if (asText) recognizedDialog(s.page, RectF(s.bounds), strokes, c, null)
                else if (MathLayout.isPlain(plan)) {
                    // Formel ohne Bruch/Wurzel: Vorschläge, die sich ausrechnen lassen, nach vorn
                    recognizedDialog(s.page, RectF(s.bounds), strokes, c.sortedByDescending { t -> InkRecog.calcExpr(t)?.let { e -> calc.peek(e) != null } == true }, null)
                } else {
                    val busy2 = ui.busy(L.t("Erkenne Formel …"))
                    MathLayout.eval(plan, InkRecog::leaf) { out ->
                        if (isDestroyed) return@eval
                        busy2.dismiss()
                        recognizedDialog(s.page, RectF(s.bounds), strokes, listOf(out.calc) + c, out.tex)
                    }
                }
            }
            .addOnFailureListener { fail(L.t("Erkennen fehlgeschlagen: {0}", it.message)) }
    }
    mgr.isModelDownloaded(InkRecog.model).addOnSuccessListener { have ->
        if (have) run() else {
            busy.dismiss()
            ui.confirm(L.t("Handschrift-Erkennung"), L.t("Dafür wird einmal das Sprachmodell geladen (~20 MB). Danach geht es ohne Netz."), L.t("Laden")) {
                val b2 = ui.busy(L.t("Lade Modell …"))
                mgr.download(InkRecog.model, DownloadConditions.Builder().build())
                    .addOnSuccessListener { b2.dismiss(); recognizeSelection() }
                    .addOnFailureListener { b2.dismiss(); toast(L.t("Laden fehlgeschlagen: {0}", it.message)) }
            }
        }
    }.addOnFailureListener { fail(L.t("Prüfen fehlgeschlagen: {0}", it.message)) }
}

/** Erkannter Text (änderbar) + was man damit machen kann. */
private const val RECOG_AUTO = 0
private const val RECOG_TEXT = 1
private const val RECOG_FORMULA = 2

private fun EditorActivity.recognizedDialog(page: Int, area: RectF, strokes: List<Stroke>, cands: List<String>, tex: String?) {
    val v = active.view
    val mode = prefs.getInt("recogMode", RECOG_AUTO)
    // Größe und Farbe wie die Handschrift: Schrifthöhe ≈ 60 % der Zeilenhöhe der Auswahl (mehrzeilig: grob geteilt)
    val color = strokes.groupingBy { it.color }.eachCount().maxByOrNull { it.value }?.key ?: cfg.text.color
    ui.dialog(L.t("Erkannt"), width = 440) { c, close ->
        // Art umstellen: noch einmal erkennen (die Auswahl ist noch da)
        ui.segmented(c, listOf("Automatisch", "Text", "Formel").map { L.t(it) }, mode) { m ->
            if (m == mode) return@segmented
            prefs.edit().putInt("recogMode", m).apply(); close(); recognizeSelection()
        }
        // aus früheren Korrekturen gelernt (vorsichtig, siehe RecogLearn) – nicht bei zusammengesetzten Formeln (Bruch/Wurzel)
        val (better, list) = if (tex == null) RecogLearn.improve(this, cands) else null to cands
        // sieht es nach Rechnung aus, den Vorschlag nehmen, der sich auch ausrechnen lässt (z. B. „sin(30)“ statt „Sin 30“) – nicht bei „Text“
        val first = better ?: if (mode == RECOG_TEXT) cands[0] else cands.firstOrNull { t -> InkRecog.calcExpr(t)?.let { e -> calc.peek(e) != null } == true }
            ?.takeIf { mode == RECOG_FORMULA || cands[0].any { it.isDigit() } } ?: cands[0]
        val field = ui.field(c, L.t("Text (zum Korrigieren antippen)"), first)
        if (better != null) ui.hint(c, L.t("Angepasst nach deinen früheren Korrekturen (erkannt: „{0}“)", cands[0]))
        val alts = list.filter { it != first }
        if (alts.isNotEmpty()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (alt in alts.take(4)) row.addView(TextView(this).apply {
                text = alt; textSize = 13f; setTextColor(Ui.TEXT2); maxLines = 1
                val p = (6 * ui.d).toInt(); setPadding(p * 2, p, p * 2, p)
                background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 14 * ui.d; setStroke((1 * ui.d).toInt(), Ui.LINE) }
                setOnClickListener { field.setText(alt) }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * ui.d).toInt(); topMargin = (6 * ui.d).toInt() })
            c.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        }
        fun text() = field.text.toString().trim()
        /** Ergebnis benutzt: daraus lernen (was ML Kit erkannt hat → was man genommen hat). */
        fun used() = RecogLearn.learn(this, cands[0], text())
        val lines = text().count { it == '\n' } + 1
        val size = (area.height() / lines * 0.62f).coerceIn(8f, 36f)
        /** Textfeld an [x]/[y] (oben links) setzen. */
        fun box(t: String, kind: TextKind = TextKind.TEXT) = TextBox(0f, 0f, size, color, t, kind).let { b -> val r = b.bounds(); b to r }
        ui.divider(c)
        // Aktionen passen sich an, wenn der Text im Feld korrigiert wird
        val acts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(acts)
        fun fill() {
            acts.removeAllViews()
            // Bruch/Wurzel erkannt und Text nicht verändert: als gesetzte Formel einsetzen
            if (tex != null && text() == cands[0]) ui.listRow(acts, R.drawable.ic_text, L.t("Als Formel einsetzen"), tex) {
                close()
                val fs = (area.height() * (if (tex.contains("\\frac")) 0.3f else 0.55f)).coerceIn(8f, 36f)
                val b = TextBox(0f, 0f, fs, color, tex, TextKind.FORMULA); val r = b.bounds()
                v.replaceSelectionWithText(page, strokes, b.at(area.left - r.left, area.top - r.top))
                toast(L.t("Eingesetzt – Rückgängig holt die Handschrift zurück"))
            }
            ui.listRow(acts, R.drawable.ic_text, L.t("Als Text einsetzen"), L.t("ersetzt die Handschrift")) {
                val t = text(); if (t.isEmpty()) return@listRow
                used(); close()
                val (b, r) = box(t)
                v.replaceSelectionWithText(page, strokes, b.at(area.left - r.left, area.top - r.top))
                toast(L.t("Eingesetzt – Rückgängig holt die Handschrift zurück"))
            }
            val expr = InkRecog.calcExpr(text())
            val value = expr?.let { e -> calc.peek(e)?.let { z -> if (z.isReal) CasioFmt.show(z.re) else EtCalc.show(z).replace("\n", "  ·  ") } }
                ?: Units.evalText(text())
            if (value != null) ui.listRow(acts, R.drawable.ic_calc, L.t(if (expr == null) "Ausrechnen (mit Einheiten)" else "Ausrechnen"), value) {
                used(); close()
                val (b, r) = box(value)
                v.clearSelection()
                v.addTextBox(page, b.at(area.right + size * 0.4f - r.left, area.centerY() - r.height() / 2 - r.top))
            }
            // Formel mit Größen („U = R·I“): Werte eintragen, die leere Größe wird berechnet
            Units.parseEq(text())?.let { eq ->
                ui.listRow(acts, R.drawable.ic_calc, L.t("Mit Werten rechnen"), eq.vars.joinToString(", ")) {
                    used(); close()
                    solveDialog(eq, text()) { t ->
                        val (b, r) = box(t)
                        v.clearSelection()
                        v.addTextBox(page, b.at(area.right + size * 0.4f - r.left, area.centerY() - r.height() / 2 - r.top))
                    }
                }
            }
            // immer anbieten – auch wenn es nach Text aussieht: im Rechner lässt es sich korrigieren
            val forCalc = expr ?: InkRecog.toMath(text())
            ui.listRow(acts, R.drawable.ic_calc, L.t("Im Rechner öffnen"), forCalc) { used(); close(); v.clearSelection(); showCalcWith(InkRecog.toMath(text())) }
            InkRecog.plotExpr(text())?.let { f ->
                ui.listRow(acts, R.drawable.ic_graph, L.t("Plotten"), "f(x) = $f") { used(); close(); v.clearSelection(); showGraphWith(f) }
            }
        }
        fill()
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) = fill()
            override fun beforeTextChanged(a: CharSequence?, b0: Int, b1: Int, b2: Int) {}
            override fun onTextChanged(a: CharSequence?, b0: Int, b1: Int, b2: Int) {}
        })
    }
}

/** Formel mit Größen: für jede Größe einen Wert eintragen (mit Einheit, z. B. „4,7 kΩ“); die leere wird berechnet. */
private fun EditorActivity.solveDialog(eq: Units.Eq, shown: String, write: (String) -> Unit) {
    ui.dialog(L.t("Mit Werten rechnen"), sub = shown, width = 420) { c, close ->
        ui.hint(c, L.t("Eine Größe leer lassen – die wird berechnet. Einheiten und Vorsilben (k, m, µ …) gehen."))
        val fields = eq.vars.map { it to ui.field(c, it, "", L.t("z. B. 4,7 kΩ")) }
        val res = ui.hint(c, "")
        var last: String? = null
        ui.button(c, L.t("Berechnen"), primary = true) {
            val known = LinkedHashMap<String, Units.Q>()
            var unknown: String? = null
            var err: String? = null
            for ((n, f) in fields) {
                val t = f.text.toString().trim()
                if (t.isEmpty()) { if (unknown != null) err = L.t("Nur eine Größe darf leer sein."); unknown = n; continue }
                val q = Units.value(t)
                if (q == null) err = L.t("„{0}“ verstehe ich nicht (bei {1}).", t, n) else known[n] = q
            }
            if (unknown == null && err == null) err = L.t("Eine Größe leer lassen – die wird berechnet.")
            val sol = if (err == null) Units.solve(eq, known, unknown!!) else null
            last = null
            res.text = when {
                err != null -> err
                sol == null -> L.t("Das geht so nicht auf (Einheiten oder Werte passen nicht).")
                else -> { last = "$unknown = ${Units.show(sol.q)}"; last + if (sol.unitKnown) "" else L.t("   (Einheit prüfen)") }
            }
        }
        ui.button(c, L.t("Auf die Seite schreiben")) { last?.let { close(); write(it) } ?: toast(L.t("Erst berechnen")) }
    }
}
