package de.belm.pdfcanvas

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import de.belm.pdfcanvas.DocumentView.Companion.DRAG_OFF
import de.belm.pdfcanvas.DocumentView.Companion.DWELL_PX
import de.belm.pdfcanvas.DocumentView.Companion.LONG_PRESS_MS
import de.belm.pdfcanvas.DocumentView.Companion.MERGE_MS
import de.belm.pdfcanvas.DocumentView.Companion.MIN_SEL_DP
import de.belm.pdfcanvas.DocumentView.Companion.MT_IDS
import de.belm.pdfcanvas.DocumentView.Companion.MT_MS
import de.belm.pdfcanvas.DocumentView.Companion.MT_FINGER_DP
import de.belm.pdfcanvas.DocumentView.Companion.MT_SPREAD_DP
import de.belm.pdfcanvas.DocumentView.Companion.PALM_DP
import de.belm.pdfcanvas.DocumentView.Companion.PALM_MS
import de.belm.pdfcanvas.DocumentView.Companion.PULL_DP
import de.belm.pdfcanvas.DocumentView.Companion.SNAP_RAD
import de.belm.pdfcanvas.DocumentView.Companion.STRAIGHTEN_MS
import de.belm.pdfcanvas.DocumentView.Mode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// DocumentView: Eingabe – Handballen, Finger-Tipps, Stift-Striche, Formen, Schieben und Zoomen.

// Schweben zählt nur, solange Hover-Ereignisse kommen (falls HOVER_EXIT ausbleibt)
internal fun DocumentView.penActive(t: Long) = (penNear && t - hoverT < 1000) || penDown || t - penAwayT < PALM_MS

/** Finger, der vermutlich der Handballen ist: riesige Auflagefläche, oder Stift aktiv (nur wenn der Finger nicht zeichnet). */
internal fun DocumentView.palm(e: MotionEvent, i: Int): Boolean {
    if (!isFinger(e, i) || penTip(e, i)) return false
    if (bigTouch(e, i)) return true
    return !fingerDraws && penActive(e.eventTime)
}

internal fun DocumentView.bigTouch(e: MotionEvent, i: Int) = isFinger(e, i) && e.getTouchMajor(i) > PALM_DP * density

/**
 * Stiftspitze, die das Gerät beim Aufsetzen als Finger meldet: setzt genau dort auf, wo der Stift eben noch schwebte.
 * (Sonst hielte die Handballen-Sperre den Stift selbst für die Hand.)
 */
internal fun DocumentView.penTip(e: MotionEvent, i: Int) = isFinger(e, i) && !bigTouch(e, i) && e.eventTime - hoverT < 300 &&
    hypot(e.getX(i) - hoverX, e.getY(i) - hoverY) < 32 * density

/** Finger [i] setzt auf: zählt er zu einem möglichen Mehrfinger-Tipp? */
internal fun DocumentView.mtDown(e: MotionEvent, i: Int): Boolean {
    val id = e.getPointerId(i)
    if (id !in 0 until MT_IDS || !isFinger(e, i) || bigTouch(e, i) || penTip(e, i)) return false
    // Handballen statt Fingerkuppe: große Auflage (strenger als beim Schieben), oder der Stift war eben noch dran
    if (e.getTouchMajor(i) > MT_FINGER_DP * density) return false
    if (penActive(e.eventTime)) return false
    // weit von den anderen Fingern weg: eher Handballen + Finger als ein Zwei-Finger-Tipp
    for (k in 0 until e.pointerCount) if (k != i) {
        val oid = e.getPointerId(k)
        if (oid in 0 until MT_IDS && hypot(e.getX(i) - mtX[oid], e.getY(i) - mtY[oid]) > MT_SPREAD_DP * density) return false
    }
    mtX[id] = e.getX(i); mtY[id] = e.getY(i)
    return true
}

/** Tipp-Versuch vorbei, sobald ein Finger wandert oder es zu lange dauert – ab dann wird normal geschoben/gezoomt. */
internal fun DocumentView.mtCheck(e: MotionEvent) {
    if (!mtOn) return
    var ok = e.eventTime - mtT <= MT_MS
    var i = 0
    while (ok && i < e.pointerCount) {
        val id = e.getPointerId(i)
        ok = id in 0 until MT_IDS && hypot(e.getX(i) - mtX[id], e.getY(i) - mtY[id]) <= 10 * density &&
            // Auflage wächst (Handballen legt sich ab): kein Tipp
            e.getTouchMajor(i) <= MT_FINGER_DP * density
        i++
    }
    if (!ok) { mtOn = false; if (panning && e.pointerCount > 1) resetPanAnchor(e, -1) }
}

internal fun DocumentView.trackPen(e: MotionEvent) {
    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> if (isPen(e, e.actionIndex)) { penDown = true; penNear = false }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (isPen(e, e.actionIndex)) { penDown = false; penAwayT = e.eventTime }
        MotionEvent.ACTION_CANCEL -> if (penDown) { penDown = false; penAwayT = e.eventTime }
    }
}

/** Lineal mit einem Finger schieben, mit zwei Fingern drehen. Der Stift dreht nie, er zeichnet (am Lineal entlang). */
internal fun DocumentView.rulerTouch(e: MotionEvent) {
    val am = e.actionMasked
    val ai = e.actionIndex
    if (am == MotionEvent.ACTION_POINTER_DOWN && isPen(e, ai)) {
        if (inkPointer == -1 && wantsInk(e, ai)) startInk(e, ai)
        return
    }
    if (inkPointer != -1) when (am) {
        MotionEvent.ACTION_MOVE -> moveInk(e)
        MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> if (e.getPointerId(ai) == inkPointer) { moveInk(e); finishInk() }
        MotionEvent.ACTION_CANCEL -> cancelInk()
    }
    // nur Finger bewegen das Lineal
    val skip = if (am == MotionEvent.ACTION_POINTER_UP || am == MotionEvent.ACTION_UP) ai else -1
    var f0 = -1; var f1 = -1
    for (i in 0 until e.pointerCount) {
        if (i == skip || isPen(e, i)) continue
        if (f0 < 0) f0 = i else if (f1 < 0) f1 = i
    }
    when (am) {
        MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
            if (f1 >= 0) rulerA = atan2(e.getY(f1) - e.getY(f0), e.getX(f1) - e.getX(f0))
            if (f0 < 0) return
            rulerFx = (e.getX(f0) - tx) / scale; rulerFy = (e.getY(f0) - ty) / scale
        }
        MotionEvent.ACTION_MOVE -> {
            if (f0 < 0) return
            // solange daran gezeichnet wird, liegt das Lineal still (Anker läuft mit)
            val still = inkPointer != -1
            val wx = (e.getX(f0) - tx) / scale; val wy = (e.getY(f0) - ty) / scale
            if (!still) { ruler.cx += wx - rulerFx; ruler.cy += wy - rulerFy }
            rulerFx = wx; rulerFy = wy
            if (f1 >= 0) {
                val a = atan2(e.getY(f1) - e.getY(f0), e.getX(f1) - e.getX(f0))
                if (!still) {
                    // um den ersten Finger drehen
                    val da = a - rulerA
                    val c = cos(da); val sn = sin(da)
                    val rx = ruler.cx - wx; val ry = ruler.cy - wy
                    ruler.cx = wx + rx * c - ry * sn; ruler.cy = wy + rx * sn + ry * c
                    ruler.ang += da
                }
                rulerA = a
            }
            if (!still) invalidate()
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { ruler.snapAngle(); rulerDrag = false; invalidate() }
    }
}

internal fun DocumentView.isPen(e: MotionEvent, i: Int): Boolean {
    val t = e.getToolType(i)
    return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
}

/** Finger; unbekannte Zeiger (Bedienungshilfen, eingespeiste Gesten) zählen auch dazu. */
internal fun DocumentView.isFinger(e: MotionEvent, i: Int) = e.getToolType(i).let { it == MotionEvent.TOOL_TYPE_FINGER || it == MotionEvent.TOOL_TYPE_UNKNOWN }

internal fun DocumentView.wantsInk(e: MotionEvent, i: Int): Boolean {
    if (tool == Tool.NONE) {
        if (isPen(e, i) && !stylusSeen) {
            stylusSeen = true
            if (fingerDraws) { fingerDraws = false; listener?.onStylusDetected() }
        }
        return false
    }
    if (isPen(e, i)) {
        if (!stylusSeen) {
            stylusSeen = true
            if (fingerDraws) { fingerDraws = false; listener?.onStylusDetected() }
        }
        return true
    }
    if (e.getToolType(i) == MotionEvent.TOOL_TYPE_MOUSE || penTip(e, i)) return true
    return fingerDraws && e.pointerCount == 1
}

internal fun DocumentView.startInk(e: MotionEvent, idx: Int) {
    clearSearchHighlight()
    val sx = e.getX(idx); val sy = e.getY(idx)
    val p = pageAtScreen(sx, sy)
    val finger = isFinger(e, idx) && !penTip(e, idx)
    // bestehende Auswahl zuerst (auch wenn Ziehpunkt/Auswahl neben der Seite liegt).
    // Stift mit Schreibwerkzeug: nur Ziehpunkte oder direkt auf einem ausgewählten Strich/Text – auf Bildern und
    // leeren Stellen der Auswahl wird geschrieben. Finger und Lasso: überall in der Auswahl (mit Rand)
    // nur Markierungen ausgewählt: nichts zu ziehen (sie kleben am PDF-Text), ein neuer Griff startet etwas Neues
    val ms = sel?.takeIf { it.movable }
    val h = if (ms != null) selHandle(sx, sy) else -1
    val onSel = ms != null && (h >= 0 || if (finger || tool == Tool.LASSO) selectionHit(sx, sy, true) else penOnSelectedInk(sx, sy))
    if (p < 0 && finger && !onSel) { clearSelection(); startPan(e); return }
    val d = doc ?: return
    inkPointer = e.getPointerId(idx)
    inkPage = p
    inkIsFinger = finger
    inkIsStylus = isPen(e, idx)
    downX = sx; downY = sy
    lastSx = sx; lastSy = sy
    // Sofort-Zustellung nur für „Direkt“/„Mit Vorhersage“ (dort zählt jede Millisekunde). Auf Android 10 (Huawei)
    // blieben damit Stift-Eingaben hängen („App reagiert nicht“, oft nach dem Zurückkehren in die App)
    if (lowLatency) requestUnbufferedDispatch(e)

    // Stifttaste gehalten: deren Werkzeug für diesen Strich (manche Stifte melden die Tasten als Maustasten)
    if (isPen(e, idx) && buttonPrev == null) {
        val b = e.buttonState
        val k = when {
            (b and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY)) != 0 -> 0
            (b and (MotionEvent.BUTTON_STYLUS_SECONDARY or MotionEvent.BUTTON_TERTIARY)) != 0 -> 1
            else -> -1
        }
        penButtons.getOrNull(k)?.let { t -> buttonPrev = tool; buttonSnip = snip; tool = t; snip = false }
    }
    val erase = tool == Tool.ERASER || e.getToolType(idx) == MotionEvent.TOOL_TYPE_ERASER
    mode = when {
        // Radierer neben der Seite ist erlaubt (eraseAt sucht die Seite selbst)
        erase && !(finger && onSel) -> Mode.ERASE
        // bestehende Auswahl: Ziehpunkte und Verschieben gehen mit jedem Werkzeug
        onSel -> {
            pendingHandle = h
            when {
                h >= 20 -> Mode.CROP_SEL
                h >= 10 -> Mode.END_SEL
                h >= 0 -> Mode.RESIZE_SEL
                else -> Mode.MOVE_SEL
            }
        }
        // neben der Seite angesetzt: es beginnt, sobald der Stift die Seite erreicht (moveInk)
        p < 0 -> when (tool) {
            Tool.PEN, Tool.MARKER -> Mode.DRAW
            Tool.LASSO -> Mode.LASSO
            Tool.SHAPE, Tool.TAPE -> Mode.SHAPE
            Tool.HILITE, Tool.UNDERLINE -> Mode.HILITE
            else -> Mode.NONE
        }
        tool == Tool.LASSO -> Mode.LASSO
        tool == Tool.SHAPE || tool == Tool.TAPE -> Mode.SHAPE
        tool == Tool.TEXT -> Mode.TEXT_TAP
        tool == Tool.HILITE || tool == Tool.UNDERLINE -> startHilite(p)
        // Textmarker auf Text aufgesetzt: wie „Text markieren“ (live Zeichen für Zeichen), sonst frei malen
        tool == Tool.MARKER && cfg.smarting && buttonPrev == null && markerOnText(p, sx, sy) -> { markerHilite = true; Mode.HILITE }
        tool == Tool.NONE -> Mode.NONE
        else -> Mode.DRAW
    }
    if (mode != Mode.MOVE_SEL && mode != Mode.RESIZE_SEL && mode != Mode.END_SEL && mode != Mode.CROP_SEL && mode != Mode.NONE) clearSelection()
    // Front-Buffer-Ebene („Direkt“) beim Verändern einer Auswahl wegnehmen: auf manchen Geräten (MatePad)
    // verdeckt sie sonst während der Berührung die normale Anzeige – das Objekt war bis zum Loslassen weg
    if (mode == Mode.MOVE_SEL || mode == Mode.RESIZE_SEL || mode == Mode.END_SEL || mode == Mode.CROP_SEL) parkOverlay(true)

    when (mode) {
        Mode.ERASE -> { if (p >= 0) history.touch(d, pid(p)); eraseAt(sx, sy) }
        Mode.DRAW -> if (p >= 0) beginStroke(e, idx, sx, sy)
        Mode.SHAPE, Mode.LASSO, Mode.HILITE -> if (p >= 0) beginOnPage(sx, sy)
        Mode.MOVE_SEL -> { selDx = 0f; selDy = 0f; dragRawX = e.getRawX(idx); dragRawY = e.getRawY(idx) }
        Mode.RESIZE_SEL -> sel?.let { s ->
            val hp = handlePoints(s)
            // Ecke: Gegenecke ist der Anker; Seitenmitte: gegenüberliegende Seite (die des Elements, sonst wanderte sie mit)
            val opp = if (pendingHandle < 4) (pendingHandle + 2) % 4 else 4 + (pendingHandle - 4 + 2) % 4
            val o = hp[pendingHandle]; val a = hp[opp]
            selAxis = when (pendingHandle) { 5, 7 -> 1; 4, 6 -> 2; else -> 0 }
            selOx = o.first; selOy = o.second; selK = 1f
            selAx = a.first.coerceIn(s.bounds.left, s.bounds.right); selAy = a.second.coerceIn(s.bounds.top, s.bounds.bottom)
        }
        Mode.END_SEL -> sel?.let { s ->
            endIdx = pendingHandle - 10
            val st = s.strokes[0]
            endPreview = Stroke(st.tool, st.color)
            val g = axesGeom(st)
            if (g != null) { axG = g; val (hx, hy) = axisPoint(g, axisEnds(st)[endIdx]); endX = hx; endY = hy }
            else { endX = st.x(endIdx); endY = st.y(endIdx) }
            endX0 = endX; endY0 = endY
            rebuildEndPreview(s)
        }
        Mode.CROP_SEL -> sel?.let { s -> cropEdge = pendingHandle - 20; cropPreview = s.images[0] }
        else -> Unit
    }
    invalidate()
}

/** Form, Lasso oder Markierung auf [inkPage] anfangen: beim Aufsetzen oder sobald der Stift von außen die Seite erreicht. */
private fun DocumentView.beginOnPage(sx: Float, sy: Float) {
    val x = localX(sx, inkPage); val y = localY(sy, inkPage)
    when (mode) {
        Mode.SHAPE -> {
            shapeX0 = x; shapeY0 = y
            cur = if (tool == Tool.TAPE) Stroke(Tool.TAPE, cfg.tape.color) else Stroke(Tool.PEN, cfg.shape.color, cfg.shapeKind, if (cfg.shapeKind.closed) cfg.shapeFill else 0, cfg.shapeDash)
            buildShape(x, y)
        }
        Mode.LASSO -> { lassoN = 0; addLasso(x, y) }
        Mode.HILITE -> { hiStart = nearestChar(x, y); hiEnd = hiStart; hiRects = hiliteRects(hiStart, hiEnd) }
        else -> Unit
    }
}

/** Strich auf [inkPage] anfangen: beim Aufsetzen oder sobald der Stift von außen die Seite erreicht. */
internal fun DocumentView.beginStroke(e: MotionEvent, idx: Int, sx: Float, sy: Float) {
    val marker = tool == Tool.MARKER
    cur = Stroke(if (marker) Tool.MARKER else Tool.PEN, if (marker) inkMarker().color else cfg.pen.inkColor)
    lastW = 0f
    straight = false; shaped = false
    // Halbtransparentes (Marker, Stift mit Deckkraft) würde sich im Front-Buffer an den Fugen verdunkeln
    frontActive = !marker && cfg.pen.opacity >= 0.999f && lowLatency && overlay?.available == true
    frontSent = 0; hasPred = false
    if (frontActive) overlay?.beginStroke()
    dwellX = sx; dwellY = sy
    dwellPath = 0f; dwellLx = sx; dwellLy = sy
    rulerEdge = if (ruler.kind != Ruler.Kind.NONE) ruler.snapEdge((sx - tx) / scale, (sy - ty) / scale, 32 * density / scale) else -1
    addPoint(sx, sy, e.getPressure(idx))
    mainHandler.removeCallbacks(straighten)
    mainHandler.postDelayed(straighten, STRAIGHTEN_MS)
    // Vorhersage: neuer Strich, erster Punkt (auch wenn der Strich mit POINTER_DOWN beginnt)
    if (HuaweiInk.available) { HuaweiInk.reset(); HuaweiInk.record(e, inkPointer) } else runCatching { predictor?.record(e) }
    pushFront()
}

internal fun DocumentView.moveInk(e: MotionEvent) {
    val idx = e.findPointerIndex(inkPointer)
    if (idx < 0) return
    val sx = e.getX(idx); val sy = e.getY(idx)
    if (inkPage < 0) when (mode) {
        // neben der Seite angesetzt: Strich beginnt dort, wo der Stift die Seite erreicht
        Mode.DRAW -> {
            val p = pageAtScreen(sx, sy)
            if (p < 0) return
            inkPage = p; lastSx = sx; lastSy = sy
            beginStroke(e, idx, sx, sy)
            if (!frontActive) invalidate()
            return
        }
        Mode.LASSO, Mode.SHAPE, Mode.HILITE -> {
            val p = pageAtScreen(sx, sy)
            if (p < 0) return
            inkPage = p; downX = sx; downY = sy; lastSx = sx; lastSy = sy
            if (mode == Mode.HILITE) mode = startHilite(p)
            beginOnPage(sx, sy); invalidate()
            return
        }
        Mode.ERASE, Mode.MOVE_SEL, Mode.RESIZE_SEL, Mode.END_SEL, Mode.CROP_SEL -> Unit
        else -> return
    }
    lastSx = sx; lastSy = sy
    when (mode) {
        Mode.DRAW -> {
            if (shaped) {
                // erkannte Form bleibt, wie sie ist
            } else if (straight) {
                setStraightEnd(sx, sy)
            } else {
                // alle Zwischen-Samples mitnehmen, sonst wird schnelle Schrift eckig
                for (h in 0 until e.historySize) {
                    addPoint(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h), e.getHistoricalPressure(idx, h))
                }
                addPoint(sx, sy, e.getPressure(idx))
                dwellPath += hypot(sx - dwellLx, sy - dwellLy); dwellLx = sx; dwellLy = sy
                if (hypot(sx - dwellX, sy - dwellY) > DWELL_PX * density || dwellPath > 3 * DWELL_PX * density) {
                    dwellX = sx; dwellY = sy; dwellPath = 0f
                    mainHandler.removeCallbacks(straighten)
                    mainHandler.postDelayed(straighten, STRAIGHTEN_MS)
                }
                pushFront()
            }
        }
        Mode.ERASE -> {
            for (h in 0 until e.historySize) eraseAt(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h))
            eraseAt(sx, sy)
        }
        Mode.SHAPE -> buildShape(localX(sx, inkPage), localY(sy, inkPage))
        Mode.RESIZE_SEL -> {
            val s = sel ?: return
            val lx = localX(sx, s.page); val ly = localY(sy, s.page)
            val vx = selOx - selAx; val vy = selOy - selAy
            val len2 = vx * vx + vy * vy
            if (selAxis != 0) {
                // nur eine Richtung: Abstand zur Gegenseite entlang dieser Achse; nicht dünner als ~8 dp
                val span = if (selAxis == 1) vx else vy
                if (abs(span) > 0.01f) {
                    val sz = (if (selAxis == 1) s.bounds.width() else s.bounds.height()) * scale
                    val kMin = (MIN_SEL_DP * density / max(sz, 1f)).coerceAtMost(1f)
                    selK = ((if (selAxis == 1) lx - selAx else ly - selAy) / span).coerceIn(kMin, 10f)
                }
            } else if (len2 > 0.01f) {
                // nicht unter ~8 dp auf dem Schirm (auch nicht durch Ziehen über die Gegenecke), Schrift bleibt in 4..200 pt
                val (kLo, kHi) = kRange(s)
                val sz = max(s.bounds.width(), s.bounds.height()) * scale
                val kMin = max(kLo, (MIN_SEL_DP * density / max(sz, 1f)).coerceAtMost(1f))
                selK = (((lx - selAx) * vx + (ly - selAy) * vy) / len2).coerceIn(kMin, max(kMin, min(kHi, 10f)))
            }
        }
        Mode.END_SEL -> {
            val s = sel ?: return
            endX = localX(sx, s.page); endY = localY(sy, s.page)
            rebuildEndPreview(s)
        }
        Mode.CROP_SEL -> {
            val s = sel ?: return
            val im = s.images[0]
            val full = im.fullRect()
            val fw = full.width(); val fh = full.height()
            val lx = localX(sx, s.page); val ly = localY(sy, s.page)
            val m = 8f
            cropPreview = when (cropEdge) {
                0 -> { val nx = lx.coerceIn(full.left, max(full.left, im.x + im.w - m)); ImageItem(im.file, nx, im.y, im.x + im.w - nx, im.h, (nx - full.left) / fw, im.ct, im.cr, im.cb) }
                1 -> { val ny = ly.coerceIn(full.top, max(full.top, im.y + im.h - m)); ImageItem(im.file, im.x, ny, im.w, im.y + im.h - ny, im.cl, (ny - full.top) / fh, im.cr, im.cb) }
                2 -> { val nr = lx.coerceIn(min(im.x + m, full.right), full.right); ImageItem(im.file, im.x, im.y, nr - im.x, im.h, im.cl, im.ct, (nr - full.left) / fw, im.cb) }
                else -> { val nb = ly.coerceIn(min(im.y + m, full.bottom), full.bottom); ImageItem(im.file, im.x, im.y, im.w, nb - im.y, im.cl, im.ct, im.cr, (nb - full.top) / fh) }
            }
        }
        Mode.LASSO -> if (if (snip) cfg.snipRect else cfg.lassoRect) rectLasso(localX(sx, inkPage), localY(sy, inkPage)) else addLasso(localX(sx, inkPage), localY(sy, inkPage))
        Mode.MOVE_SEL -> {
            if (sel == null) return
            // frei ziehen (auch auf andere Seiten); eingepasst wird beim Loslassen
            selDx = (sx - downX) / scale
            selDy = (sy - downY) / scale
            edgeScroll(sy)
            getLocationOnScreen(screenLoc)
            dragRawX = sx + screenLoc[0]; dragRawY = sy + screenLoc[1]
            listener?.onSelectionDrag(dragRawX, dragRawY, false)
        }
        Mode.HILITE -> {
            val lx = localX(sx, inkPage); val ly = localY(sy, inkPage)
            val n = markEnd(hiChars, hiEnd, nearestChar(lx, ly, hiGroup.getOrNull(hiStart)), lx, ly) { hiGroup.getOrElse(it) { -1 } }
            if (n != hiEnd) { hiEnd = n; hiRects = hiliteRects(hiStart, hiEnd) }
        }
        Mode.TEXT_TAP -> Unit
        else -> Unit
    }
    if (!(mode == Mode.DRAW && frontActive) || rulerEdge >= 0 || mode == Mode.TEXT_TAP) invalidate()
}

internal fun DocumentView.addPoint(sxIn: Float, syIn: Float, pressure: Float) {
    val c = cur ?: return
    var sx = sxIn; var sy = syIn
    if (rulerEdge >= 0) {
        // exakt an der Linealkante entlang
        val (wx, wy) = ruler.project(rulerEdge, (sx - tx) / scale, (sy - ty) / scale)
        sx = wx * scale + tx; sy = wy * scale + ty
    }
    val x = localX(sx, inkPage)
    val y = localY(sy, inkPage)
    // Punkte unter ~1,2 px Abstand sind Digitizer-Zittern, keine Bewegung
    if (c.n > 0 && hypot(x - c.x(c.n - 1), y - c.y(c.n - 1)) < 1.2f / scale) return
    val w = if (c.tool == Tool.MARKER) {
        inkMarker().widthPt
    } else {
        val target = cfg.penWidth(cfg.pen, pressure, inkIsStylus)
        // Druck leicht glätten, sonst flackert die Breite
        if (lastW == 0f) target else lastW + (target - lastW) * 0.3f
    }
    lastW = w
    c.add(x, y, w)
}

/** Was beim Schreiben schon so aussieht wie der fertige Strich: Handschrift wird live genauso geglättet wie beim Absetzen. */
internal fun DocumentView.liveStroke(c: Stroke): Stroke =
    // sehr lange Striche (Glätten ist je Ereignis O(n)) bleiben beim Schreiben roh; beim Absetzen werden sie wie immer geglättet
    if (mode == Mode.DRAW && !straight && !shaped && rulerEdge < 0 && c.n <= 700) c.smoothed() else c

internal fun DocumentView.seg(c: Stroke, i: Int, p: Int, out: FloatArray, o: Int) {
    out[o] = screenX(c.x(i), p); out[o + 1] = screenY(c.y(i), p)
    out[o + 2] = screenX(c.x(i + 1), p); out[o + 3] = screenY(c.y(i + 1), p)
    out[o + 4] = (c.w(i) + c.w(i + 1)) / 2 * scale
}

/** Neue Segmente + Vorhersage in den Front-Buffer schicken. */
internal fun DocumentView.pushFront() {
    if (!frontActive) return
    val ov = overlay ?: return
    val c = liveStroke(cur ?: return)
    val p = inkPage
    val color = shownColor(c.color)
    if (c.n == 1) {
        val x = screenX(c.x(0), p); val y = screenY(c.y(0), p)
        ov.render(InkOverlay.Op(floatArrayOf(x, y, x + 0.01f, y, c.w(0) * scale), 1, null, 0, null, null, pageClip(p), color, full = true))
        frontSent = 1
        return
    }
    // jedes Mal den ganzen Strich: robust gegen Geräte, deren „Front-Buffer“ in Wahrheit zwei Puffer tauscht
    // (dann fehlten zwischendurch Stücke und der Strich wurde erst am Ende nachgemalt)
    val count = c.n - 1
    val segs = FloatArray(count * 5)
    for (k in 0 until count) seg(c, k, p, segs, k * 5)
    frontSent = c.n
    hasPred = false

    var pred: FloatArray? = null
    val usePred = predict && !noPred
    val hw = if (usePred) HuaweiInk.predict() else null
    val pe = if (hw == null && usePred) runCatching { predictor?.predict() }.getOrNull() else null
    if (hw != null || pe != null) {
        val pi = pe?.let { ev -> ev.findPointerIndex(inkPointer).takeIf { it >= 0 } ?: 0 } ?: 0
        val px = hw?.get(0) ?: pe!!.getX(pi); val py = hw?.get(1) ?: pe!!.getY(pi)
        val lx = screenX(c.x(c.n - 1), p); val ly = screenY(c.y(c.n - 1), p)
        // nicht überschwingen: höchstens ein kurzes Stück voraus und ungefähr in Schreibrichtung
        // (Haken beim Richtungswechsel waren das „komische“ Vorauszeichnen)
        val dist = hypot(px - lx, py - ly)
        var along = true
        if (c.n >= 2) {
            val dx = lx - screenX(c.x(c.n - 2), p); val dy = ly - screenY(c.y(c.n - 2), p)
            val dl = hypot(dx, dy)
            if (dl > 0.5f) along = ((px - lx) * dx + (py - ly) * dy) / (dist * dl) > 0.6f
        }
        if (along && dist > 0.5f && dist < 16f * density) {
            val w = c.w(c.n - 1) * scale
            pred = floatArrayOf(lx, ly, px, py, w)
            predRect.set(min(lx, px), min(ly, py), max(lx, px), max(ly, py))
            predRect.inset(-w - 2f, -w - 2f)
            hasPred = true
        }
        pe?.recycle()
    }
    ov.render(InkOverlay.Op(segs, count, null, 0, pred, null, pageClip(p), color, full = true))
    // kommt binnen ~2 Bildern kein neuer Punkt, war die Vorhersage falsch (Stift hält an) → weg damit
    mainHandler.removeCallbacks(predStale)
    if (hasPred) mainHandler.postDelayed(predStale, 34)
}

internal fun DocumentView.pageClip(p: Int): RectF { val e = ext(p); return RectF(screenX(e.left, p), screenY(e.top, p), screenX(e.right, p), screenY(e.bottom, p)) }

internal fun DocumentView.doStraighten() {
    val c = cur ?: return
    if (mode != Mode.DRAW || straight || c.n < 4 || rulerEdge >= 0) return
    // geschlossene Form gezeichnet? -> perfekte Form (Kreis, Rechteck, Dreieck …) – nicht bei kleinen Kritzeln/dicken Punkten
    val size = max(c.maxX - c.minX, c.maxY - c.minY)
    val big = size * scale >= 40 * density && size >= 5 * MM
    val rec = if (c.tool != Tool.MARKER && cfg.autoShape && big) Geometry.recognize(c) else null
    rec?.let { (name, pts) ->
        if (name != "Linie") {
            val w = c.avgWidth()
            c.clear()
            for (k in 0 until pts.size / 2) c.add(pts[2 * k], pts[2 * k + 1], w)
            straight = true; shaped = true
            if (frontActive) { frontActive = false; overlay?.cancelStroke() }
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            listener?.onMessage(L.t(name))
            invalidate()
            return
        }
    }
    if (!cfg.autoLine) return
    val len = hypot(c.x(c.n - 1) - c.x(0), c.y(c.n - 1) - c.y(0)) * scale
    if (len < 30 * density) return
    // nur fast gerade Striche: gehaltene Handschrift bleibt Handschrift
    if (rec?.first != "Linie" && !Geometry.nearlyStraight(c)) return
    straightX0 = c.x(0); straightY0 = c.y(0)
    straightW = if (c.tool == Tool.MARKER) c.w(0) else c.avgWidth()
    straight = true
    if (frontActive) { frontActive = false; overlay?.cancelStroke() }
    setStraightEnd(lastSx, lastSy)
    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    invalidate()
}

internal fun DocumentView.setStraightEnd(sx: Float, sy: Float) {
    val c = cur ?: return
    val (x, y) = snapAngle(straightX0, straightY0, localX(sx, inkPage), localY(sy, inkPage))
    c.clear()
    c.add(straightX0, straightY0, straightW)
    c.add(x, y, straightW)
}

/** Auf 0°/45°/90°… einrasten, wenn man fast genau trifft. */
internal fun DocumentView.snapAngle(x0: Float, y0: Float, x1: Float, y1: Float): Pair<Float, Float> {
    val dx = x1 - x0; val dy = y1 - y0
    val len = hypot(dx, dy)
    if (len < 1f) return x1 to y1
    val a = atan2(dy, dx)
    val step = (PI / 4).toFloat()
    val snapped = (a / step).roundToInt() * step
    return if (abs(a - snapped) < SNAP_RAD) (x0 + len * cos(snapped)) to (y0 + len * sin(snapped)) else x1 to y1
}

internal fun DocumentView.buildShape(x1in: Float, y1in: Float) {
    val c = cur ?: return
    if (c.tool == Tool.TAPE) { buildTape(c, shapeX0, shapeY0, x1in, y1in); return }
    val k = cfg.shapeKind
    val (x1, y1) = if (Shapes.snaps(k)) snapAngle(shapeX0, shapeY0, x1in, y1in) else x1in to y1in
    Shapes.build(c, k, shapeX0, shapeY0, x1, y1, cfg.shape.widthPt)
}

internal fun DocumentView.finishInk() {
    val d = doc
    mainHandler.removeCallbacks(straighten)
    when (mode) {
        Mode.DRAW, Mode.SHAPE -> {
            val c = cur
            // Abdeckband nur angetippt: vorhandenes Band auf-/zudecken statt ein winziges neues
            val tapeTap = c != null && c.tool == Tool.TAPE && c.n >= 2 && hypot(c.x(1) - c.x(0), c.y(1) - c.y(0)) * scale < 12 * density
            if (tapeTap) toggleTapeAt(downX, downY)
            else if (d != null && c != null && c.n > 0 && inkPage >= 0) {
                val tiny = mode == Mode.SHAPE && c.tool != Tool.TAPE && cfg.shapeKind != Shape.NODE &&
                    (c.maxX - c.minX) * scale < 10 * density && (c.maxY - c.minY) * scale < 10 * density
                // nur angetippt (nicht gezogen): vorhandene Form auswählen, statt ein winziges Neues zu verwerfen
                if (tiny) tapSelect(downX, downY, inside = true)
                val id = pid(inkPage)
                // smarter Textmarker: auf einer Textzeile wird daraus eine saubere Text-Markierung
                val smart = !tiny && mode == Mode.DRAW && c.tool == Tool.MARKER && cfg.smarting && buttonPrev == null &&
                    run { history.touch(d, id); smartHilite(c, inkPage) }
                if (smart) changed(listOf(id))
                if (!tiny && !smart) {
                    history.touch(d, id)
                    // Handschrift glätten; gerade Linien, Formen und Lineal-Striche bleiben exakt
                    val hand = mode == Mode.DRAW && !straight && !shaped && rulerEdge < 0
                    val st = if (hand) c.smoothed() else c
                    d.page(id).strokes.add(st)
                    if (st.tool == Tool.PEN) listener?.onStrokeAdded(inkPage)
                    // neuer Strich: Seiten-Ebene nicht sofort neu aufbauen (bei vollen Seiten teuer),
                    // sondern ihn obendrauf zeichnen und erst in einer Schreibpause einarbeiten
                    if (pictures.containsKey(id) && sel?.page != inkPage) {
                        fresh.getOrPut(id) { ArrayList() }.add(st)
                        if (history.commit(d)) { listener?.onHistoryChanged(); listener?.onInkChanged() }
                        // bei vielen frischen Strichen nicht weiter warten: jeder Stift-Hoch baute sonst alle neu auf
                        mainHandler.removeCallbacks(mergeFresh); mainHandler.postDelayed(mergeFresh, if ((fresh[id]?.size ?: 0) >= 30) 0L else MERGE_MS)
                        invalidate()
                    } else changed(listOf(id))
                }
            }
            if (frontActive) overlay?.endStroke()
        }
        Mode.ERASE -> if (d != null) changed(emptyList())
        Mode.LASSO -> if (inkPage >= 0) finishLasso()
        // ins andere Fenster gezogen? Dann hat die Activity sie dort abgelegt
        Mode.MOVE_SEL -> {
            stopEdgeScroll()
            val s = sel
            val one = s?.takeIf { it.strokes.isEmpty() && it.images.isEmpty() }?.texts?.singleOrNull()
            // nur angetippt (nicht gezogen) und genau ein Text ausgewählt: Text bearbeiten (Cursor hinein, Tastatur)
            if (s != null && one != null && hypot(selDx, selDy) * scale < 8 * density) {
                selDx = 0f; selDy = 0f
                clearSelection()
                listener?.onTextRequest(s.page, one.x, one.y, one)
            }
            else if (listener?.onSelectionDrag(dragRawX, dragRawY, true) == true) { selDx = 0f; selDy = 0f; invalidate() } else finishMove()
        }
        Mode.RESIZE_SEL -> {
            if (abs(selK - 1f) > 0.001f) { if (selAxis == 0) scaleSelectionAt(selAx, selAy, selK) else stretchSelection(selAx, selAy, selK, selAxis) }
            selK = 1f; selAxis = 0
        }
        Mode.END_SEL -> finishEnd()
        Mode.CROP_SEL -> finishCrop()
        Mode.HILITE -> finishHilite()
        Mode.TEXT_TAP -> {
            val dx = lastSx - downX; val dy = lastSy - downY
            if (hypot(dx, dy) < 12 * density) textTapAt(inkPage, downX, downY)
            // Rahmen aufgezogen: Textfeld mit fester Breite, Zeilen brechen dort um
            else if (abs(dx) > 40 * density && inkPage >= 0) {
                val x0 = min(downX, lastSx)
                listener?.onTextBox(inkPage, localX(x0, inkPage), localY(min(downY, lastSy), inkPage), abs(dx) / scale)
            }
        }
        Mode.NONE -> Unit
    }
    resetInk()
}

internal fun DocumentView.cancelInk() {
    mainHandler.removeCallbacks(straighten)
    if (mode == Mode.ERASE && doc != null) changed(emptyList()) // schon Gelöschtes bleibt, aber rückgängig machbar
    if (frontActive) overlay?.cancelStroke()
    mainHandler.removeCallbacks(longPress)
    // Verschieben abgebrochen: Lage zurück, Rand-Scrollen aus, Ablage-Rahmen im anderen Fenster weg (Position weit außerhalb)
    if (mode == Mode.MOVE_SEL) { stopEdgeScroll(); selDx = 0f; selDy = 0f; listener?.onSelectionDrag(DRAG_OFF, DRAG_OFF, false) }
    resetInk()
}

internal fun DocumentView.parkOverlay(park: Boolean) {
    val ov = overlay ?: return
    if (!lowLatency) return
    val v = if (park) android.view.View.INVISIBLE else android.view.View.VISIBLE
    if (ov.visibility != v) { if (park) ov.clearNow(); ov.visibility = v }
}

internal fun DocumentView.resetInk() {
    parkOverlay(false)
    cur = null; inkPointer = -1; inkPage = -1; mode = Mode.NONE
    frontActive = false; straight = false; shaped = false; rulerEdge = -1
    lassoN = 0
    hiRects = FloatArray(0); hiStart = -1; hiEnd = -1
    markerHilite = false
    eraserX = Float.NaN
    buttonPrev?.let { tool = it; snip = buttonSnip; buttonPrev = null }
    invalidate()
}

internal fun DocumentView.drawPull(c: Canvas) {
    val thr = PULL_DP * density
    val k = (pull / thr).coerceIn(0f, 1f)
    val armed = pull >= thr
    val label = L.t("+  Neue Seite")
    pullText.textSize = 14f * resources.displayMetrics.scaledDensity
    val w = pullText.measureText(label) + 36 * density; val h = 40 * density
    // schiebt sich von unten herein
    val cy = height - extraBottom + h / 2 - (h + 20 * density) * k
    pullRect.set(width / 2f - w / 2, cy - h / 2, width / 2f + w / 2, cy + h / 2)
    pullPaint.style = Paint.Style.FILL
    pullPaint.color = if (armed) Ui.ACCENT else Ui.DEEP
    pullPaint.alpha = (255 * k).toInt()
    c.drawRoundRect(pullRect, h / 2, h / 2, pullPaint)
    if (!armed) {
        pullPaint.style = Paint.Style.STROKE; pullPaint.strokeWidth = density
        pullPaint.color = Ui.LINE_STRONG
        c.drawRoundRect(pullRect, h / 2, h / 2, pullPaint)
    }
    pullText.color = if (armed) Ui.DEEP else Ui.TEXT
    pullText.alpha = (255 * k).toInt()
    c.drawText(label, width / 2f, cy - (pullText.ascent() + pullText.descent()) / 2, pullText)
}

internal fun DocumentView.startPan(e: MotionEvent) {
    pull = 0f
    tapX = e.x; tapY = e.y; tapT = e.eventTime; tapMoved = false
    panPen = tool == Tool.NONE && (isPen(e, 0) || e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)
    mainHandler.removeCallbacks(longPress)
    if ((isFinger(e, 0) || panPen) && e.pointerCount == 1) mainHandler.postDelayed(longPress, LONG_PRESS_MS)
    panning = true
    panFreeX = false; panLockY = false; panAccX = 0f; panAccY = 0f
    velocity?.addMovement(e)
    resetPanAnchor(e, -1)
    turnStart()
}

internal fun DocumentView.resetPanAnchor(e: MotionEvent, skip: Int) {
    focus(e, skip)
    lastFx = fx; lastFy = fy; lastSpan = span
}

internal fun DocumentView.focus(e: MotionEvent, skip: Int) {
    var sx = 0f; var sy = 0f; var n = 0
    for (i in 0 until e.pointerCount) {
        if (i == skip || (!panPen && isPen(e, i))) continue
        sx += e.getX(i); sy += e.getY(i); n++
    }
    if (n == 0) { span = 0f; return }
    fx = sx / n; fy = sy / n
    var sd = 0f
    for (i in 0 until e.pointerCount) {
        if (i == skip || (!panPen && isPen(e, i))) continue
        sd += hypot(e.getX(i) - fx, e.getY(i) - fy)
    }
    span = if (n > 1) sd / n else 0f
}

internal fun DocumentView.pan(e: MotionEvent) {
    clearSearchHighlight()
    focus(e, -1)
    val ty0 = ty
    val txIn = tx
    if (span > 0f && lastSpan > 0f) {
        val ns = (scale * span / lastSpan).coerceIn(minScale, maxScale)
        val wx = (lastFx - tx) / scale
        val wy = (lastFy - ty) / scale
        if (ns != scale) zoomT = android.os.SystemClock.uptimeMillis()
        scale = ns
        tx = fx - wx * scale
        ty = fy - wy * scale
        turnCancel()
    } else {
        // Blättern läuft gerade: die Richtung der ersten Bewegung entscheidet, ob die Seite nur senkrecht
        // läuft oder frei geschoben wird; deutlich seitliches Ziehen löst sie auch später noch
        if (!panFreeX) {
            panAccX += fx - lastFx; panAccY += fy - lastFy
            val fits = contentW * scale <= width
            if (!panLockY) {
                if (hypot(panAccX, panAccY) > (if (fits) 24 else 12) * density) {
                    if (abs(panAccY) >= abs(panAccX) * (if (fits) 1f else 2f)) panLockY = true
                    else { panFreeX = true; if (!fits) tx += panAccX }
                }
            } else if (abs(panAccX) > 48 * density && abs(panAccX) > abs(panAccY)) panFreeX = true
        } else tx += fx - lastFx
        ty += fy - lastFy
        turnMove(txIn, ty0, fx - lastFx, fy - lastFy)
    }
    lastFx = fx; lastFy = fy; lastSpan = span
    // zurückschieben nimmt zuerst den Zug am Heftende zurück
    if (pull > 0f && ty > ty0) { val use = min(pull, ty - ty0); pull -= use; ty -= use }
    val want = ty
    growCanvas()
    clamp(); reportPage(); scheduleSettle()
    // Blättern: neue Seite nur von der letzten aus heranziehen
    if (want < ty && canAppend() && (!pagedOn() || rowFrom(homeRow(), 1) == homeRow())) {
        val thr = PULL_DP * density
        val was = pull
        pull += ty - want
        if (was < thr && pull >= thr) performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    }
    listener?.onScrolled()
    invalidate()
}

internal fun DocumentView.fling(vx: Float, vy: Float) {
    if (hypot(vx, vy) < 300f) return
    val pad = (24 * density).toInt()
    val cw = (contentW * scale).toInt()
    // Blättern: nur die gezeigte Seite zählt
    val paged = pagedOn() && starts.isNotEmpty()
    val ch = ((if (paged) rowH(homeRow()) else contentH) * scale).toInt()
    val y0 = if (paged) (starts[homeRow()] * scale).toInt() else 0
    // Schwung endet am Blattrand; was von Hand weiter hinausgeschoben wurde, bleibt dort
    val minX = if (cw <= width) tx.toInt() else min(tx.toInt(), width - cw - pad)
    val maxX = if (cw <= width) tx.toInt() else max(tx.toInt(), pad)
    val minY = if (ch <= height) ty.toInt() else min(ty.toInt(), height - ch - y0 - (if (paged) 0 else pad))
    val maxY = if (ch <= height) ty.toInt() else max(ty.toInt(), (if (paged) 0 else pad) - y0)
    scroller.fling(tx.toInt(), ty.toInt(), vx.toInt(), vy.toInt(), minX, maxX, minY, maxY)
    postInvalidateOnAnimation()
}

/** Text-Werkzeug: Tipp auf die Seite (Stift oder Finger) – neues Textfeld, vorhandenes bearbeiten oder Cursor setzen. */
internal fun DocumentView.textTapAt(p: Int, sx: Float, sy: Float) {
    if (p < 0) return
    val lx = localX(sx, p); val ly = localY(sy, p)
    val tol = max(4f, 12f * density / scale)
    // so nah wie in tapSelect: dazwischen wurde weder ausgewählt noch ein neues Feld angelegt
    val near = 9f * density / scale
    val dr = draft
    if (dr != null && draftPage == p && dr.bounds().apply { inset(-tol, -tol) }.contains(lx, ly)) {
        // in den gerade getippten Text: nur den Cursor setzen
        listener?.onDraftCursor(draftIndexAt(dr, lx, ly))
    } else {
        val hit = doc?.peek(pid(p))?.texts?.lastOrNull { it !== draftHides && it.bounds().apply { inset(-near, -near) }.contains(lx, ly) }
        // vorhandenes Feld: erst auswählen (verschieben, Größe), nochmal antippen = bearbeiten
        if (hit != null) { tapSelect(sx, sy); return }
        listener?.onTextRequest(p, lx, ly - cfg.textSizePt * 0.6f, null)
    }
}
