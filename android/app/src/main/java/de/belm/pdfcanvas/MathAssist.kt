package de.belm.pdfcanvas

import android.graphics.RectF
import android.view.Gravity
import android.widget.PopupWindow
import android.widget.TextView
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.RecognitionContext
import com.google.mlkit.vision.digitalink.WritingArea
import de.belm.pdfcanvas.EditorActivity.Pane
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Rechnen mit „=“ (wie GoodNotes Math Assist): Rechnung schreiben, „=“ dahinter – kurz danach steht das Ergebnis blass
 * daneben; Antippen schreibt es hin. Erkannt wird nur, wenn die letzten zwei Striche wie ein „=“ aussehen (spart Rechenzeit),
 * und nur mit schon geladenem Handschrift-Modell (kein Nachfragen mitten beim Schreiben).
 */
internal object MathAssist {
    var pending: Runnable? = null
    var chip: PopupWindow? = null

    /** Zwei kurze, waagerechte, gleich lange Striche übereinander? */
    fun isEquals(a: Stroke, b: Stroke): Boolean {
        fun flat(s: Stroke) = (s.maxX - s.minX) > 2.2f * max(0.5f, s.maxY - s.minY)
        if (!flat(a) || !flat(b)) return false
        val wa = a.maxX - a.minX; val wb = b.maxX - b.minX
        if (wa / wb !in 0.5f..2f) return false
        val overlap = min(a.maxX, b.maxX) - max(a.minX, b.minX)
        if (overlap < 0.5f * min(wa, wb)) return false
        val dy = abs((a.minY + a.maxY) / 2 - (b.minY + b.maxY) / 2)
        return dy > 0.08f * max(wa, wb) && dy < 1.1f * max(wa, wb)
    }

    /** Striche der Zeile links vom „=“ (samt „=“), von rechts nach links verkettet, solange die Lücke klein ist. */
    fun lineBefore(all: List<Stroke>, eq: RectF): List<Stroke> {
        val w = eq.width().coerceAtLeast(2f)
        val band = max(1.6f * w, eq.height() * 2.5f)
        val cy = eq.centerY()
        val cand = all.filter { it.tool == Tool.PEN && (it.shape == null || it.shape == Shape.LINE) &&
            it.maxX <= eq.right + 0.5f && (it.minY + it.maxY) / 2 in (cy - band)..(cy + band) }
            .sortedByDescending { it.maxX }
        val out = ArrayList<Stroke>()
        var left = eq.left
        for (s in cand) {
            if (s.minX >= eq.left - 0.5f) { out.add(s); continue }   // das „=“ selbst (und was darüber liegt)
            if (left - s.maxX > 2.5f * w) break
            out.add(s); left = min(left, s.minX)
        }
        return out
    }
}

/** Von [Pane.onStrokeAdded]: kurz nach dem Strich prüfen (weiterschreiben verschiebt die Prüfung). */
internal fun EditorActivity.mathOnStroke(pane: Pane, page: Int) {
    if (!prefs.getBoolean("mathAssist", false)) return
    MathAssist.chip?.dismiss(); MathAssist.chip = null
    MathAssist.pending?.let { main.removeCallbacks(it) }
    val r = Runnable { MathAssist.pending = null; mathCheck(pane, page) }
    MathAssist.pending = r
    main.postDelayed(r, 650)
}

private fun EditorActivity.mathCheck(pane: Pane, page: Int) {
    val v = pane.view
    val d = v.doc ?: return
    val pg = d.peek(v.pid(page)) ?: return
    val pens = pg.strokes.filter { it.tool == Tool.PEN }
    if (pens.size < 3) return
    val a = pens[pens.size - 2]; val b = pens[pens.size - 1]
    if (!MathAssist.isEquals(a, b)) return
    val eq = RectF(min(a.minX, b.minX), min(a.minY, b.minY), max(a.maxX, b.maxX), max(a.maxY, b.maxY))
    val line = MathAssist.lineBefore(pg.strokes, eq)
    if (line.size < 3) return
    val plan = MathLayout.parse(line)
    val mgr = runCatching { RemoteModelManager.getInstance() }.getOrNull() ?: return
    mgr.isModelDownloaded(InkRecog.model).addOnSuccessListener { have ->
        if (!have || isDestroyed) return@addOnSuccessListener
        if (!MathLayout.isPlain(plan)) {
            // Bruch, Wurzel, Hochzahl, Malpunkt: Teile einzeln erkennen (flach gelesen gäbe es ein falsches Ergebnis)
            MathLayout.eval(plan, InkRecog::leaf) { out ->
                if (isDestroyed || MathAssist.pending != null) return@eval
                val e = InkRecog.calcExpr(out.calc) ?: return@eval
                val value = calc.peek(e)?.takeIf { it.isReal }?.let { CasioFmt.show(it.re) } ?: return@eval
                val box = RectF(eq).apply { line.forEach { union(it.minX, it.minY, it.maxX, it.maxY) } }
                val color = line.groupingBy { it.color }.eachCount().maxByOrNull { it.value }?.key ?: cfg.pen.color
                showMathChip(pane, d, page, eq, box.height(), value, color)
            }
            return@addOnSuccessListener
        }
        // in Schreibreihenfolge erkennen
        val ordered = pg.strokes.filter { it in line }
        val box = RectF(eq).apply { ordered.forEach { union(it.minX, it.minY, it.maxX, it.maxY) } }
        val ctx = RecognitionContext.builder().setPreContext("").setWritingArea(WritingArea(box.width().coerceAtLeast(1f), box.height().coerceAtLeast(1f))).build()
        val rec = runCatching { DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(InkRecog.model).build()) }.getOrNull()
        rec?.recognize(InkRecog.ink(ordered), ctx)
            ?.addOnCompleteListener { rec.close() }
            ?.addOnSuccessListener { res ->
                if (isDestroyed || MathAssist.pending != null) return@addOnSuccessListener   // inzwischen weitergeschrieben
                val value = res.candidates.asSequence().map { it.text.trim() }.filter { it.endsWith("=") }.mapNotNull { t ->
                    val e = InkRecog.calcExpr(t) ?: return@mapNotNull Units.evalText(t)
                    calc.peek(e)?.takeIf { it.isReal }?.let { CasioFmt.show(it.re) }
                }.firstOrNull() ?: return@addOnSuccessListener
                val color = ordered.groupingBy { it.color }.eachCount().maxByOrNull { it.value }?.key ?: cfg.pen.color
                showMathChip(pane, d, page, eq, box.height(), value, color)
            }
    }
}

/** Ergebnis blass rechts neben dem „=“; Antippen schreibt es als Text hin. Verschwindet beim nächsten Strich. */
private fun EditorActivity.showMathChip(pane: Pane, doc: DocState, page: Int, eq: RectF, lineH: Float, value: String, color: Int) {
    val v = pane.view
    // Erkennung dauert: inzwischen Fenster zu, anderes Dokument oder Seite weg – dann nichts zeigen (sonst Absturz bzw. falsches Dokument)
    if (pane !in panes || v.doc !== doc || page !in v.refs.indices || v.windowToken == null) return
    val size = (lineH * 0.7f).coerceIn(8f, 40f)
    val loc = IntArray(2); v.getLocationOnScreen(loc)
    val sx = v.screenX(eq.right, page) + 6 * ui.d
    val sy = v.screenY(eq.centerY(), page)
    val tv = TextView(this).apply {
        text = value; setTextColor((color and 0xFFFFFF) or 0x73000000)
        textSize = (size * v.scale / resources.displayMetrics.scaledDensity).coerceIn(12f, 48f)
        typeface = Fonts.sans; gravity = Gravity.CENTER_VERTICAL
        val p = (4 * ui.d).toInt(); setPadding(p, 0, p, 0)
        contentDescription = L.t("Ergebnis {0} übernehmen", value)
    }
    val pw = PopupWindow(tv, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, false)
    pw.isOutsideTouchable = false; pw.isTouchable = true
    tv.setOnClickListener {
        pw.dismiss(); MathAssist.chip = null
        if (v.doc !== doc || page !in v.refs.indices) return@setOnClickListener
        val t = TextBox(0f, 0f, size, color, value, TextKind.TEXT)
        val r = t.bounds()
        v.addTextBox(page, t.at(eq.right + size * 0.35f - r.left, eq.centerY() - r.height() / 2 - r.top))
    }
    // lange drücken: Vorschau ganz ausschalten
    tv.setOnLongClickListener {
        pw.dismiss(); MathAssist.chip = null
        ui.confirm(L.t("Ergebnis-Vorschau ausschalten?"), L.t("Wieder einschalten: Einstellungen → Schreiben → Rechnen mit „=“."), L.t("Ausschalten")) {
            prefs.edit().putBoolean("mathAssist", false).apply()
        }
        true
    }
    tv.measure(0, 0)
    if (runCatching { pw.showAtLocation(v, Gravity.NO_GRAVITY, (loc[0] + sx).toInt(), (loc[1] + sy - tv.measuredHeight / 2f).toInt()) }.isFailure) return
    MathAssist.chip = pw
    // nicht ewig stehen lassen
    main.postDelayed({ if (MathAssist.chip === pw) { pw.dismiss(); MathAssist.chip = null } }, 20_000)
}
