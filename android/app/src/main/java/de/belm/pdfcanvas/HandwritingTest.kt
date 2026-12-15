package de.belm.pdfcanvas

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.Ink

/**
 * Test, ob Handschrift-Erkennung (ML Kit Digital Ink) auf dem Gerät läuft – vor allem ohne Google-Dienste (MatePad):
 * Modell einmal laden, dann ins Feld schreiben, „Erkennen“. Sieht das Erkannte wie eine Rechnung aus, rechnet der
 * Rechner sie gleich aus (Vorgeschmack auf „Lasso → ausrechnen“). Erkannt wird auf dem Gerät, ohne Netz.
 */
object HandwritingTest {
    private val model by lazy {
        DigitalInkRecognitionModel.builder(DigitalInkRecognitionModelIdentifier.fromLanguageTag("de-DE")!!).build()
    }

    fun show(a: Activity, ui: PopupUi) {
        // ML Kit nicht startbar (z. B. fehlt etwas auf dem Gerät): melden statt abstürzen
        val mgr = runCatching { RemoteModelManager.getInstance() }.getOrElse { e ->
            ui.confirm(L.t("Handschrift-Test"), L.t("ML Kit lässt sich hier nicht starten: {0}", e.message ?: e.javaClass.simpleName), L.t("OK")) {}
            return
        }
        ui.dialog(L.t("Handschrift-Test"), width = 520) { c, _ ->
            val status = TextView(a).apply { textSize = 14f; setTextColor(Ui.TEXT2); setPadding(0, 0, 0, (8 * ui.d).toInt()) }
            c.addView(status)
            val pad = Pad(a)
            c.addView(pad, LinearLayout.LayoutParams(-1, (220 * ui.d).toInt()))
            val out = TextView(a).apply { textSize = 18f; setTextColor(Ui.TEXT); setPadding(0, (8 * ui.d).toInt(), 0, (8 * ui.d).toInt()) }
            c.addView(out)
            fun ready(on: Boolean) { status.text = L.t(if (on) "Modell da – schreib etwas (z. B. 5+5) und tippe „Erkennen“." else "Modell (Deutsch, ~20 MB) noch nicht geladen.") }
            runCatching { mgr.isModelDownloaded(model).addOnSuccessListener { ready(it) }.addOnFailureListener { status.text = L.t("Prüfen fehlgeschlagen: {0}", it.message) } }
                .onFailure { status.text = L.t("ML Kit startet nicht: {0}", it.message ?: it.javaClass.simpleName) }
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            c.addView(row)
            fun half(label: String, primary: Boolean, f: () -> Unit): TextView {
                val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
                row.addView(box, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = (4 * ui.d).toInt() })
                return ui.button(box, label, primary) { f() }
            }
            lateinit var loadBtn: TextView
            loadBtn = half(L.t("Modell laden"), false) {
                // während des Ladens nicht noch einmal antippen (sonst zwei Downloads)
                loadBtn.isEnabled = false; loadBtn.alpha = 0.5f
                fun done(msg: String) { loadBtn.isEnabled = true; loadBtn.alpha = 1f; status.text = msg }
                status.text = L.t("Lade Modell …")
                val t0 = System.currentTimeMillis()
                runCatching { mgr.download(model, DownloadConditions.Builder().build()) }
                    .getOrElse { done(L.t("Laden fehlgeschlagen: {0}", it.message)); return@half }
                    .addOnSuccessListener { done(L.t("Modell geladen ({0} s) – jetzt schreiben und „Erkennen“.", (System.currentTimeMillis() - t0) / 1000)) }
                    .addOnFailureListener { done(L.t("Laden fehlgeschlagen: {0}", it.message ?: it.javaClass.simpleName)) }
            }
            half(L.t("Leeren"), false) { pad.clear(); out.text = "" }
            half(L.t("Erkennen"), true) {
                val ink = pad.ink() ?: run { out.text = L.t("Erst etwas schreiben"); return@half }
                val t0 = System.currentTimeMillis()
                val client = runCatching { DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model).build()) }
                    .getOrElse { out.text = L.t("Erkenner startet nicht: {0}", it.message); return@half }
                client.recognize(ink)
                    .addOnSuccessListener { r ->
                        val best = r.candidates.firstOrNull()?.text.orEmpty()
                        val calc = runCatching {
                            val e = best.replace('x', '×').replace('X', '×').replace(':', '÷').replace(" ", "")
                            if (e.any { it in "+-−×÷*/^" } && e.any { it.isDigit() }) CasioFmt.show(EtCalc().eval(e.trimEnd('=')).second.re) else null
                        }.getOrNull()
                        out.text = buildString {
                            append(best.ifEmpty { L.t("(nichts erkannt)") })
                            if (calc != null) append("  =  ").append(calc)
                            append("\n")
                            r.candidates.drop(1).take(3).forEach { append("· ").append(it.text).append("  ") }
                            append("(${System.currentTimeMillis() - t0} ms)")
                        }
                    }
                    .addOnFailureListener { out.text = L.t("Erkennen fehlgeschlagen: {0}", it.message) }
                    .addOnCompleteListener { client.close() }
            }
        }
    }

    /** Schreibfeld: sammelt die Striche (Stift oder Finger) als ML-Kit-Ink. */
    @SuppressLint("ClickableViewAccessibility")
    private class Pad(ctx: Context) : View(ctx) {
        private val strokes = ArrayList<Ink.Stroke.Builder>()
        private var cur: Ink.Stroke.Builder? = null
        private val path = Path()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3f * ctx.resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Ui.TEXT
        }
        private val bg = Paint().apply { color = Ui.TILE }

        fun clear() { strokes.clear(); path.rewind(); cur = null; invalidate() }
        fun ink(): Ink? = if (strokes.isEmpty()) null else Ink.builder().apply { strokes.forEach { addStroke(it.build()) } }.build()

        override fun onTouchEvent(e: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            val t = System.currentTimeMillis()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { cur = Ink.Stroke.builder().also { strokes.add(it) }; path.moveTo(e.x, e.y) }
                MotionEvent.ACTION_MOVE -> for (h in 0 until e.historySize) { cur?.addPoint(Ink.Point.create(e.getHistoricalX(h), e.getHistoricalY(h), t)); path.lineTo(e.getHistoricalX(h), e.getHistoricalY(h)) }
            }
            cur?.addPoint(Ink.Point.create(e.x, e.y, t))
            if (e.actionMasked != MotionEvent.ACTION_DOWN) path.lineTo(e.x, e.y)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) cur = null
            invalidate()
            return true
        }

        override fun onDraw(c: Canvas) {
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 12f, 12f, bg)
            c.drawPath(path, paint)
        }
    }
}
