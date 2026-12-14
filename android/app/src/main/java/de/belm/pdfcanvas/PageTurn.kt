package de.belm.pdfcanvas

import kotlin.math.abs

// Seitenweise blättern (Einstellungen → Blättern): statt fortlaufend zu scrollen springt die Ansicht von Seite zu Seite –
// senkrecht (wischen hoch/runter) oder waagerecht (wischen links/rechts, ganze Seite im Bild, hoch/runter scrollt nicht).
// Hineingezoomt wird wie gewohnt frei geschoben; die Leinwand blättert nie.

internal const val TURN_SCROLL = 0
internal const val TURN_VERTICAL = 1
internal const val TURN_HORIZONTAL = 2

/** Blättern aktiv: Modus an, keine Leinwand, nicht hineingezoomt. */
internal fun DocumentView.turnActive(): Boolean =
    pageTurn != TURN_SCROLL && doc?.canvas != true && listener?.endless() != true && sizes.isNotEmpty() && initialized &&
        scale <= wholeScale(currentPage()) * 1.08f

/** Maßstab, bei dem die ganze Seite (Reihe bei mehreren Spalten, samt Rändern) ins Bild passt. */
internal fun DocumentView.wholeScale(p: Int): Float {
    val i = p.coerceIn(0, sizes.size - 1)
    val pageH = sizes[i].height + mT(i) + mB(i)
    return minOf(width / (contentW + 2 * DocumentView.GAP_PT), height / (pageH + 2 * DocumentView.GAP_PT)).coerceIn(minScale, maxScale)
}

/** Wohin Seite [p] gehört: ganz im Bild, mittig. */
private fun DocumentView.wholeTarget(p: Int): Triple<Float, Float, Float> {
    val i = p.coerceIn(0, sizes.size - 1)
    val s = wholeScale(i)
    val pageH = sizes[i].height + mT(i) + mB(i)
    return Triple(s, (width - contentW * s) / 2f, height / 2f - (starts[i] + pageH / 2f) * s)
}

/** Seite [p] ganz zeigen (ohne Bewegung). */
internal fun DocumentView.showWholePage(p: Int) {
    if (sizes.isEmpty() || width == 0) return
    scroller.forceFinished(true)
    val (s, x, y) = wholeTarget(p)
    scale = s; tx = x; ty = y
    clamp(); reportPage(); scheduleSettle(); invalidate()
    listener?.onScrolled()
}

/** Nächste ([dir] > 0) bzw. vorige Reihe ab Seite [p] (bei 2–3 Spalten stehen mehrere Seiten auf einer Höhe). */
internal fun DocumentView.rowFrom(p: Int, dir: Int): Int {
    if (p !in starts.indices) return (p + dir).coerceIn(0, sizes.size - 1)
    var q = p
    if (dir > 0) { while (q < starts.size && starts[q] == starts[p]) q++; return q.coerceAtMost(starts.size - 1) }
    if (q == 0) return 0
    q--
    while (q > 0 && starts[q - 1] == starts[q]) q--
    return q
}

/** Vorschau: Finger und Stift schieben und zoomen nur (auch Blättern); kein Schreiben, kein Antippen. */
internal fun DocumentView.previewTouch(e: android.view.MotionEvent): Boolean {
    when (e.actionMasked) {
        android.view.MotionEvent.ACTION_DOWN -> {
            scroller.forceFinished(true)
            velocity?.recycle(); velocity = android.view.VelocityTracker.obtain()
            startPan(e)
            mainHandler.removeCallbacks(longPress)
        }
        android.view.MotionEvent.ACTION_POINTER_DOWN -> if (panning) resetPanAnchor(e, -1)
        android.view.MotionEvent.ACTION_MOVE -> if (panning) { velocity?.addMovement(e); pan(e) }
        android.view.MotionEvent.ACTION_POINTER_UP -> if (panning) resetPanAnchor(e, e.actionIndex)
        android.view.MotionEvent.ACTION_UP -> {
            if (panning) {
                val v = velocity
                if (v != null) {
                    v.addMovement(e); v.computeCurrentVelocity(1000)
                    if (!turnEnd(v.xVelocity, v.yVelocity)) fling(if (!panFreeX) 0f else v.xVelocity, v.yVelocity)
                } else turnEnd(0f, 0f)
            }
            panning = false
            velocity?.recycle(); velocity = null
            scheduleSettle()
        }
        android.view.MotionEvent.ACTION_CANCEL -> { panning = false; velocity?.recycle(); velocity = null }
    }
    return true
}

/** Blättermodus setzen; an: gleich die aktuelle Seite ganz zeigen. */
internal fun DocumentView.setPageTurn(mode: Int) {
    pageTurn = mode
    turnPage = -1; translationX = 0f
    if (mode != TURN_SCROLL && initialized && doc?.canvas != true && listener?.endless() != true) showWholePage(currentPage())
}

/** Beginn eines Wischens (Finger zum Schieben). */
internal fun DocumentView.turnStart() {
    if (translationX != 0f) { animate().cancel(); translationX = 0f }
    turnPage = if (turnActive()) currentPage() else -1
    turnTy0 = ty; turnDx = 0f
}

/**
 * Während des Wischens: waagerecht steht die Seite (kein Scrollen), sie folgt nur sichtbar dem Finger; senkrecht
 * folgt sie wie gewohnt. [txIn]/[tyIn] = Stand vor diesem Schritt, [dx] = Fingerweg seitlich.
 */
internal fun DocumentView.turnMove(txIn: Float, tyIn: Float, dx: Float) {
    if (turnPage < 0 || pageTurn != TURN_HORIZONTAL) return
    tx = txIn; ty = tyIn
    turnDx += dx
    translationX = turnDx
}

/** Ende des Wischens: weiterblättern, zurückblättern oder an der Seite bleiben. true = erledigt (kein Schwung mehr). */
internal fun DocumentView.turnEnd(vx: Float, vy: Float): Boolean {
    val from = turnPage
    turnPage = -1
    if (from < 0) { if (translationX != 0f) animate().translationX(0f).setDuration(150).start(); return false }
    // inzwischen hineingezoomt: frei schieben wie gewohnt
    if (abs(scale - wholeScale(from)) > wholeScale(from) * 0.08f) { if (translationX != 0f) animate().translationX(0f).setDuration(150).start(); return false }
    if (pageTurn == TURN_VERTICAL) {
        val d = ty - turnTy0
        val dir = when { d < -height * 0.12f || vy < -900f -> 1; d > height * 0.12f || vy > 900f -> -1; else -> 0 }
        val target = if (dir == 0) from else rowFrom(from, dir)
        val (s, x, y) = wholeTarget(target)
        scale = s
        scroller.forceFinished(true)
        scroller.startScroll(tx.toInt(), ty.toInt(), (x - tx).toInt(), (y - ty).toInt(), 240)
        postInvalidateOnAnimation()
        return true
    }
    // waagerecht: Seite gleitet hinaus, die nächste kommt von der anderen Seite herein
    val d = translationX
    val dir = when { d < -width * 0.15f || (vx < -900f && abs(vx) > abs(vy)) -> 1; d > width * 0.15f || (vx > 900f && abs(vx) > abs(vy)) -> -1; else -> 0 }
    val target = if (dir == 0) from else rowFrom(from, dir)
    if (target == from) { animate().translationX(0f).setDuration(150).start(); return true }
    val out = if (dir > 0) -width.toFloat() else width.toFloat()
    animate().translationX(out).setDuration(130).withEndAction {
        showWholePage(target)
        translationX = -out
        animate().translationX(0f).setDuration(170).start()
    }.start()
    return true
}
