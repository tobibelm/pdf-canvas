package de.belm.pdfcanvas

import kotlin.math.abs

// Seitenweise blättern (Einstellungen → Blättern): statt fortlaufend zu scrollen springt die Ansicht von Seite zu Seite –
// senkrecht (wischen hoch/runter) oder waagerecht (wischen links/rechts). Es ist immer nur eine Seite (bzw. Reihe bei
// mehreren Spalten) zu sehen. Ein Finger blättert (bei ↔ schiebt er hoch/runter), zwei Finger schieben die Seite frei – zum
// Schreiben. Gezoomt schiebt ein Finger bis an den Seitenrand, weiter gezogen blättert er um (neue Seite ganz). Die Leinwand blättert nie.

internal const val TURN_SCROLL = 0
internal const val TURN_VERTICAL = 1
internal const val TURN_HORIZONTAL = 2

/** Seitenweise blättern eingeschaltet (nicht auf der Leinwand, nicht im endlosen Heft). */
internal fun DocumentView.pagedOn(): Boolean = pageTurn != TURN_SCROLL && doc?.canvas != true && listener?.endless() != true

/** Erste Seite der Reihe, die gerade gezeigt wird ([DocumentView.turnHome]). */
internal fun DocumentView.homeRow(): Int = rowStart(turnHome.coerceIn(0, (starts.size - 1).coerceAtLeast(0)))

internal fun DocumentView.rowStart(p: Int): Int {
    var q = p
    while (q > 0 && q < starts.size && starts[q - 1] == starts[q]) q--
    return q
}

internal fun DocumentView.rowEnd(p: Int): Int {
    var q = p
    while (q + 1 < starts.size && starts[q + 1] == starts[p]) q++
    return q
}

/** Höhe der Reihe ab Seite [p] samt Rändern (Seiten nebeneinander können verschieden hoch sein). */
internal fun DocumentView.rowH(p: Int): Float {
    var h = 0f
    for (q in p..rowEnd(p)) h = maxOf(h, sizes[q].height + mT(q) + mB(q))
    return h
}

/** Sichtbare Seiten: beim Blättern nur die gezeigte Reihe, sonst alles, was im Bild liegt. */
internal fun DocumentView.visibleRange(): IntRange {
    if (pagedOn() && starts.isNotEmpty()) { val f = homeRow(); return f..rowEnd(f) }
    val first = pageAtY(-ty / scale).coerceAtLeast(0)
    var last = first
    val wy1 = (height - ty) / scale
    while (last + 1 < sizes.size && starts[last + 1] < wy1) last++
    return first..last
}

/** Blättern aktiv: Modus an, nicht hineingezoomt. */
internal fun DocumentView.turnActive(): Boolean =
    pagedOn() && sizes.isNotEmpty() && initialized && scale <= wholeScale(turnHome) * 1.08f

/** Maßstab, bei dem die ganze Seite (Reihe bei mehreren Spalten, samt Rändern) ins Bild passt. */
internal fun DocumentView.wholeScale(p: Int, w: Int = width, h: Int = height): Float {
    val i = rowStart(p.coerceIn(0, sizes.size - 1))
    return minOf(w / (contentW + 2 * DocumentView.GAP_PT), h / (rowH(i) + 2 * DocumentView.GAP_PT)).coerceIn(minScale, maxScale)
}

/** Seite [p] ganz zeigen (ohne Bewegung); sie ist ab jetzt die gezeigte Seite. */
internal fun DocumentView.showWholePage(p: Int) {
    if (sizes.isEmpty() || width == 0) return
    scroller.forceFinished(true)
    turnHome = rowStart(p.coerceIn(0, sizes.size - 1))
    scale = wholeScale(turnHome)
    tx = (width - contentW * scale) / 2f
    ty = height / 2f - (starts[turnHome] + rowH(turnHome) / 2f) * scale
    clamp(); reportPage(); scheduleSettle(); invalidate()
    listener?.onScrolled()
}

/**
 * Beim Blättern bleibt die Ansicht auf der gezeigten Reihe (Nachbarseiten werden nicht gezeichnet): frei schiebbar wie
 * beim Scrollen, aber die halbe Seite (bzw. halber Bildschirm) bleibt immer im Bild. [DocumentView.extraBottom] (Tastatur) gibt unten Platz.
 */
internal fun DocumentView.clampHome() {
    val i = homeRow()
    val cw = contentW * scale
    val keepX = minOf(cw, width.toFloat()) / 2
    tx = tx.coerceIn(keepX - cw, width - keepX)
    val ch = rowH(i) * scale
    val y0 = starts[i] * scale
    val keepY = minOf(ch, height.toFloat()) / 2
    ty = ty.coerceIn(keepY - ch - y0 - extraBottom, homeH() - keepY - y0)
}

/** Nach dem Zoomen: kleiner als (fast) die ganze Seite gibt es beim Blättern nicht – zurück auf die ganze Seite. */
internal fun DocumentView.snapWhole() {
    if (!pagedOn() || !initialized || sizes.isEmpty() || width == 0 || panning || turnPage >= 0) return
    if (translationX != 0f || translationY != 0f) return   // Blätter-Animation läuft
    val w = wholeScale(turnHome)
    if (scale < w * 1.08f && abs(scale - w) > w * 0.001f) showWholePage(turnHome)
}

/** Nächste ([dir] > 0) bzw. vorige Reihe ab Seite [p] (bei 2–3 Spalten stehen mehrere Seiten auf einer Höhe). */
internal fun DocumentView.rowFrom(p: Int, dir: Int): Int {
    if (p !in starts.indices) return (p + dir).coerceIn(0, sizes.size - 1)
    var q = p
    if (dir > 0) { while (q < starts.size && starts[q] == starts[p]) q++; return if (q >= starts.size) p else q }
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
    val p = if (initialized) currentPage() else turnHome
    pageTurn = mode
    turnPage = -1; translationX = 0f; translationY = 0f
    turnHome = p
    if (pagedOn() && initialized) showWholePage(p) else if (initialized) { clamp(); invalidate() }
}

/** Beginn eines Wischens (Finger zum Schieben). */
internal fun DocumentView.turnStart() {
    // schnelles zweites Wischen bricht die laufende Animation ab, ohne deren Ende – das Ziel gilt trotzdem
    if (turnPending >= 0) { animate().cancel(); val p = turnPending; turnPending = -1; showWholePage(p) }
    if (translationX != 0f || translationY != 0f) { animate().cancel(); translationX = 0f; translationY = 0f }
    turnPage = if (pagedOn() && sizes.isNotEmpty() && initialized) homeRow() else -1
    turnZoomed = turnPage >= 0 && scale > wholeScale(turnPage) * 1.08f
    turnPos0 = if (pageTurn == TURN_VERTICAL) ty else tx
    turnDx = 0f; turnDy = 0f
}

/**
 * Während des Wischens folgt die Seite in Blätterrichtung nur sichtbar dem Finger; quer dazu wird sie wirklich geschoben.
 * [txIn]/[tyIn] = Stand vor diesem Schritt, [dx]/[dy] = Fingerweg.
 */
internal fun DocumentView.turnMove(txIn: Float, tyIn: Float, dx: Float, dy: Float) {
    if (turnPage < 0) return
    val vert = pageTurn == TURN_VERTICAL
    if (turnZoomed) { zoomedTurnMove(vert, if (vert) tyIn else txIn, if (vert) dy else dx); return }
    // quer zur Blätterrichtung schiebt ein Finger wirklich (↔: hoch/runter, ↕: links/rechts)
    if (vert) { ty = tyIn; turnDy += dy; translationY = turnDy } else { tx = txIn; turnDx += dx; translationX = turnDx }
}

/**
 * Gezoomt: in Blätterrichtung frei schieben bis an den Seitenrand (bzw. bis wohin zwei Finger sie vorher geschoben haben);
 * was darüber hinaus gezogen wird, zieht die Seite sichtbar weg – genug davon blättert beim Loslassen um.
 */
private fun DocumentView.zoomedTurnMove(vert: Boolean, prev: Float, step: Float) {
    var over = if (vert) turnDy else turnDx
    var d = step
    // zurück: erst den Zug über den Rand zurücknehmen
    if (over != 0f && (d > 0f) != (over > 0f)) { val use = if (abs(d) > abs(over)) -over else d; over += use; d -= use }
    val i = homeRow()
    val (edgeLo, edgeHi) = if (vert) {
        val ch = rowH(i) * scale; val y0 = starts[i] * scale
        if (ch <= height) turnPos0 to turnPos0 else (height - y0 - ch) to -y0
    } else {
        val cw = contentW * scale
        if (cw <= width) turnPos0 to turnPos0 else (width - cw) to 0f
    }
    val want = prev + d
    val pos = want.coerceIn(minOf(edgeLo, turnPos0), maxOf(edgeHi, turnPos0))
    over += want - pos
    if (vert) { ty = pos; turnDy = over; translationY = over } else { tx = pos; turnDx = over; translationX = over }
}

/** Zwei Finger: kein Blättern, die Seite wird frei geschoben bzw. gezoomt. */
internal fun DocumentView.turnCancel() {
    if (turnPage < 0) return
    turnPage = -1
    slideBack()
}

private fun DocumentView.slideBack() {
    if (translationX != 0f || translationY != 0f) animate().translationX(0f).translationY(0f).setDuration(150).start()
}

/** Ende des Wischens: weiterblättern, zurückblättern oder an der Seite bleiben. true = erledigt (kein Schwung mehr). */
internal fun DocumentView.turnEnd(vx: Float, vy: Float): Boolean {
    val from = turnPage
    turnPage = -1
    // nicht beim Blättern begonnen (oder mit zwei Fingern): frei schieben
    if (from < 0) { slideBack(); return false }
    val vert = pageTurn == TURN_VERTICAL
    val d = if (vert) translationY else translationX
    val size = if (vert) height else width
    val v = if (vert) vy else vx
    val across = if (vert) vx else vy
    // gezoomt zählt nur der Zug über den Rand (schneller Schwung allein schiebt nur weiter); ungezoomt auch der Schwung
    val fast = !turnZoomed || abs(d) > size * 0.04f
    val dir = when { d < -size * 0.15f || (fast && v < -900f && abs(v) > abs(across)) -> 1; d > size * 0.15f || (fast && v > 900f && abs(v) > abs(across)) -> -1; else -> 0 }
    val target = if (dir == 0) from else rowFrom(from, dir)
    // gezoomt und nicht umgeblättert: Schwung wie gewohnt (bis zum Seitenrand)
    if (target == from) { slideBack(); scheduleSettle(); return !turnZoomed }
    // Seite gleitet hinaus, die nächste kommt von der anderen Seite herein
    val out = if (dir > 0) -size.toFloat() else size.toFloat()
    val a = animate().setDuration(130)
    turnPending = target
    (if (vert) a.translationY(out) else a.translationX(out)).withEndAction {
        if (turnPending != target) return@withEndAction
        turnPending = -1
        showWholePage(target)
        if (vert) translationY = -out else translationX = -out
        animate().translationX(0f).translationY(0f).setDuration(170).start()
    }.start()
    return true
}
