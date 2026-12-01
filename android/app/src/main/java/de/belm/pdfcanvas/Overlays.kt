package de.belm.pdfcanvas

import android.app.Activity
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import kotlin.math.max

// Ab Android 15 zeichnen Apps (targetSdk 35+) randlos – unter Status- und Navigationsleiste. Hier bekommt der Inhalt
// den Platz der Systemleisten als Rand, und die schwebenden Leisten weichen der Werkzeugleiste aus.

/** Inhalt der Activity unter Status-/Navigationsleiste herausholen (nur Android 15+; davor ändert sich nichts). */
internal fun Activity.fitSystemBars() {
    val content = findViewById<View>(android.R.id.content)
    if (Build.VERSION.SDK_INT < 35) {
        // Kamera-Loch: Fenster bis ganz nach oben (sonst sperrt Huawei den Streifen oben), Inhalt nur seitlich neben der Kamera
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.also { it.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
            content.setOnApplyWindowInsetsListener { v, ins ->
                val c = ins.displayCutout
                // alle vier Seiten: Kamera links/rechts (Querformat) oder oben (Hochformat, mittig), egal bei welchem Tablet
                // unten auch die Tastatur: im Vollbild (LAYOUT_FULLSCREEN) ignoriert Android adjustResize, die Leiste bliebe darunter
                @Suppress("DEPRECATION") val kb = if (window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN != 0) ins.systemWindowInsetBottom else 0
                v.setPadding(c?.safeInsetLeft ?: 0, c?.safeInsetTop ?: 0, c?.safeInsetRight ?: 0, max(c?.safeInsetBottom ?: 0, kb))
                v.onApplyWindowInsets(ins)
            }
            content.requestApplyInsets()
        }
        return
    }
    content.setOnApplyWindowInsetsListener { v, ins ->
        val b = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        v.setPadding(b.left, b.top, b.right, b.bottom)
        WindowInsets.CONSUMED
    }
    content.requestApplyInsets()
}

/** Farbe hinter den Systemleisten (statusBarColor wirkt ab Android 15 nicht mehr). */
internal fun Activity.systemBarColor(c: Int) {
    if (Build.VERSION.SDK_INT >= 35) findViewById<View>(android.R.id.content).setBackgroundColor(c)
}

/**
 * Schwebende Leisten (Vorlesen oben, Auswahl und Suche unten) rücken von der Werkzeugleiste weg: liegt sie rechts/links,
 * bekommen sie auf dieser Seite einen Rand; liegt sie oben/unten, rutschen sie dahinter. Zusätzlich bleibt auf schmalen
 * Bildschirmen oben Platz für den Menü-Knopf.
 */
internal fun EditorActivity.avoidToolbar() {
    if (root.width == 0 || !barReady()) return
    val d = ui.d
    fun px(v: Float) = (v * d).toInt()
    val gap = px(8f); val base = px(12f)
    val r = android.graphics.RectF()
    val toolbarShown = !chromeHidden && bar.bounds(r).let { !it.isEmpty }
    var start = base; var end = base; var top = base; var bottom = base
    if (toolbarShown) when (bar.dock) {
        Dock.RIGHT -> end = max(base, (root.width - r.left).toInt() + gap)
        Dock.LEFT -> start = max(base, r.right.toInt() + gap)
        Dock.TOP -> top = max(base, r.bottom.toInt() + gap)
        Dock.BOTTOM -> bottom = max(base, (root.height - r.top).toInt() + gap)
    }
    fun set(v: View, s: Int, e: Int, t: Int, b: Int) {
        val lp = v.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.marginStart != s || lp.marginEnd != e || lp.topMargin != t || lp.bottomMargin != b) {
            lp.marginStart = s; lp.marginEnd = e; lp.topMargin = t; lp.bottomMargin = b
            v.layoutParams = lp
        }
    }
    // Vorlese-Leiste: oben; auf Handys unter dem Menü-Knopf (oben links), sonst daneben nicht nötig
    val ttsTop = if (root.width < px(600f)) max(top, px(64f)) else max(top, px(16f))
    if (hasTtsBar) {
        // feste Breite im freien Bereich (höchstens 360 dp), mittig dort – nicht abhängig vom Satztext
        val avail = (root.width - start - end).coerceAtLeast(px(200f))
        val w = minOf(avail, px(360f))
        val lp = ttsBar.layoutParams as FrameLayout.LayoutParams
        val left = start + (avail - w) / 2
        if (lp.width != w || lp.gravity != (Gravity.TOP or Gravity.START) || lp.leftMargin != left || lp.topMargin != ttsTop || lp.rightMargin != 0) {
            lp.width = w; lp.gravity = Gravity.TOP or Gravity.START
            lp.setMargins(left, ttsTop, 0, base); lp.marginStart = left; lp.marginEnd = 0
            ttsBar.layoutParams = lp
        }
        clampTts()
    }
    val topClear = if (root.width < px(600f)) max(top, px(64f)) else top
    // Auswahl-/Suchleiste mittig im freien Bereich neben der Werkzeugleiste. Selbst ausrechnen: „mittig“ mit ungleichen
    // Rändern verschiebt Android nur, statt schmaler zu machen – die Leiste lag dann unter der Werkzeugleiste
    for (v in listOf<View>(selBar, searchBar)) {
        val lp = v.layoutParams as? FrameLayout.LayoutParams ?: continue
        val atTop = (lp.gravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.TOP
        val avail = (root.width - start - end).coerceAtLeast(px(200f))
        v.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val w = minOf(v.measuredWidth, avail)
        val left = start + (avail - w) / 2
        val g = (if (atTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.START
        val width = if (v.measuredWidth > avail) avail else FrameLayout.LayoutParams.WRAP_CONTENT
        val t = if (atTop) topClear else base; val b = if (atTop) base else bottom
        if (lp.gravity != g || lp.width != width || lp.leftMargin != left || lp.marginStart != left || lp.topMargin != t || lp.bottomMargin != b || lp.rightMargin != 0) {
            lp.gravity = g; lp.width = width
            lp.setMargins(left, t, 0, b); lp.marginStart = left; lp.marginEnd = 0
            v.layoutParams = lp
        }
    }
}

/** Die verschobene Vorlese-Leiste bleibt ganz auf dem Bildschirm (auch nach Drehen oder anderer Leistenposition). */
internal fun EditorActivity.clampTts() {
    if (!hasTtsBar || root.width == 0) return
    val v = ttsBar
    if (v.visibility != View.VISIBLE) return
    if (v.width == 0) { v.post { clampTts() }; return }
    v.translationX = v.translationX.coerceIn(-v.left.toFloat(), (root.width - v.right).toFloat().coerceAtLeast(-v.left.toFloat()))
    v.translationY = v.translationY.coerceIn(-v.top.toFloat(), (root.height - v.bottom).toFloat().coerceAtLeast(-v.top.toFloat()))
}
