package de.belm.pdfcanvas

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import kotlin.math.max
import kotlin.math.min

enum class Dock { TOP, BOTTOM, LEFT, RIGHT;
    val vertical get() = this == LEFT || this == RIGHT
}

/** Rundes Icon-Knöpfchen der Leiste, optional mit Farbpunkt (Stiftfarbe) oder Status-Punkt. */
class ToolButton(context: Context, iconRes: Int, label: String) : View(context) {
    private val d = resources.displayMetrics.density
    private var icon: Drawable = context.getDrawable(iconRes)!!.mutate()
    private var iconId = iconRes

    /** Icon tauschen (z. B. Marker ↔ Text markieren). */
    fun setIcon(res: Int) { if (res != iconId) { iconId = res; icon = context.getDrawable(res)!!.mutate(); split = splitOf(res); invalidate() } }

    /** Symbole, bei denen nur ein Teil die Werkzeugfarbe trägt: Markieren das Feld hinter dem „A“, Unterstreichen der Strich. */
    private fun splitOf(res: Int) = when (res) {
        R.drawable.ic_hilite -> R.drawable.ic_hilite_base to R.drawable.ic_hilite_mark
        R.drawable.ic_underline -> R.drawable.ic_underline_base to R.drawable.ic_underline_mark
        else -> null
    }?.let { (b, m) -> context.getDrawable(b)!!.mutate() to context.getDrawable(m)!!.mutate() }
    private var split = splitOf(iconRes)
    /** Unterstreichen: Strich im Symbol wellig. */
    var wavy = false
        set(v) {
            if (field == v) return
            field = v
            if (iconId == R.drawable.ic_underline) split = split?.let { it.first to context.getDrawable(if (v) R.drawable.ic_underline_wavy_mark else R.drawable.ic_underline_mark)!!.mutate() }
            invalidate()
        }
    private val cursor by lazy { context.getDrawable(R.drawable.ic_hilite_cursor)!!.mutate() }
    private var themeDark = Ui.dark
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.RAISED }
    private val hair = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Ui.LINE_STRONG }
    private var tintOn = android.graphics.PorterDuffColorFilter(Ui.TEXT, android.graphics.PorterDuff.Mode.SRC_IN)
    private var tintOff = android.graphics.PorterDuffColorFilter(Ui.TEXT2, android.graphics.PorterDuff.Mode.SRC_IN)
    private val dangerTint = android.graphics.PorterDuffColorFilter(Ui.NEGATIVE, android.graphics.PorterDuff.Mode.SRC_IN)
    /** Bleibt unsichtbar, auch wenn die Leiste ausgeklappt ist (z. B. Wiederholen ohne etwas zum Wiederholen). */
    var forceHidden = false
    /** Bleibt auch bei eingeklappter Leiste sichtbar (Rückgängig/Wiederholen). */
    var pinned = false
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xCCFFFFFF.toInt(); strokeWidth = 1.2f * resources.displayMetrics.density
    }
    private val rect = RectF()
    private val path = android.graphics.Path()
    private val squiggle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val chev = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    /** Schnörkel halbtransparent zeichnen (Textmarker). */
    var markerLook = false

    /** Zeigt statt des Symbols die gerade gewählte Form (null = normales Symbol). */
    var glyphKind: Shape? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    private var glyph: ShapeIcon? = null
    /** Füllung der gewählten Form im Symbol (0 = keine). */
    var glyphFill = 0
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Gewählte Form gestrichelt zeigen. */
    var glyphDash = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /**
     * Symbol selbst in der Werkzeugfarbe (0 = normal grau/weiß). Für Werkzeuge ohne Farbstrich darunter
     * (Markieren, Unterstreichen, Formen, Text, Abdeckband) – Stift und Marker zeigen ihre Farbe als Strich ([accent]).
     * Die Farbe bleibt echt (Schwarz ist schwarz); ist sie auf der Leiste kaum zu sehen, bekommt sie einen feinen hellen Rand.
     */
    var iconColor = 0
        set(v0) {
            // E-Ink: Schwarz-Weiß in Graustufen (Stifte unterscheidbar), Farb-E-Ink satter
            val v = if (Ui.mono && v0 != 0) Ui.iconGray(v0 or 0xFF000000.toInt()) else if (Ui.eink && v0 != 0) Ui.einkInk(v0 or 0xFF000000.toInt()) else v0
            if (field == v) return
            field = v
            iconTint = if (v == 0) null else android.graphics.PorterDuffColorFilter(v or 0xFF000000.toInt(), android.graphics.PorterDuff.Mode.SRC_IN)
            invalidate()
        }
    private var iconTint: android.graphics.ColorFilter? = null
    private var haloTint = android.graphics.PorterDuffColorFilter(haloColor(), android.graphics.PorterDuff.Mode.SRC_IN)

    /** Sehr dunkle Farben (Schwarz) auf der dunklen Leiste bzw. sehr helle auf der hellen brauchen einen Rand. */
    private fun needsHalo(c: Int): Boolean {
        val lum = android.graphics.Color.luminance(c or 0xFF000000.toInt())
        return Ui.dark && lum < 0.08f || !Ui.dark && lum > 0.85f
    }
    private fun haloColor() = if (Ui.dark) 0x8CEDEDED.toInt() else 0x66141415

    /** [draw] in der Werkzeugfarbe zeichnen, bei Bedarf vorher rundherum leicht versetzt im Randton. */
    private inline fun withHalo(c: Canvas, color: Int, draw: (halo: Boolean) -> Unit) {
        if (needsHalo(color)) {
            val o = 0.9f * d
            for (k in 0 until 8) {
                val a = k * Math.PI / 4
                c.save(); c.translate((kotlin.math.cos(a) * o).toFloat(), (kotlin.math.sin(a) * o).toFloat())
                draw(true)
                c.restore()
            }
        }
        draw(false)
    }

    /** Farbpunkt unter dem Icon (0 = keiner). */
    var accent = 0
        set(v) { field = if (Ui.mono && v != 0) Ui.iconGray(v or 0xFF000000.toInt()) else if (Ui.eink && v != 0) Ui.einkInk(v or 0xFF000000.toInt()) else v; invalidate() }
    /** Dicke des Farb-Schnörkels in dp (zeigt die Stiftbreite an). */
    var accentDp = 2.5f
        set(v) { field = v; invalidate() }
    /** Kleiner Pfeil „‹“: dieser Knopf klappt eine Leiste aus (wie bei Xodo). */
    var flyout = false
        set(v) { field = v; invalidate() }
    /** Seite, auf der der Pfeil sitzt (zeigt Richtung Ausklappen). */
    var flyoutSide = Gravity.START
        set(v) { field = v; invalidate() }
    /** Kleiner Status-Punkt oben rechts (0 = keiner). */
    var badge = 0
        set(v) { field = v; invalidate() }
    /** Kleine Zahl unten rechts (z. B. offene Tabs); nur ab 2 sichtbar. */
    var count = 0
        set(v) { if (field != v) { field = v; invalidate() } }
    private val countPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; textSize = 9.5f * resources.displayMetrics.scaledDensity; isFakeBoldText = true
    }

    /** Name für die Hover-Anzeige (contentDescription kann von außen anders gesetzt sein). */
    var tipLabel: CharSequence = label

    init {
        contentDescription = label
        isClickable = true
        isFocusable = true
        background = context.getDrawable(R.drawable.bar_button)
        val s = (48 * d).toInt()
        layoutParams = LinearLayout.LayoutParams(s, s)
    }

    override fun setSelected(selected: Boolean) {
        super.setSelected(selected)
        invalidate()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.35f
    }

    // Stift (oder Maus) schwebt über dem Knopf: Fläche hervorheben und nach kurzer Zeit den Namen zeigen
    private var hoverOn = false
    private var hoverTip: android.widget.PopupWindow? = null
    private val showTip = Runnable {
        // Fenster des Knopfs schon zu (z. B. Pinsel-Auswahl nach dem Antippen geschlossen): kein Schild – sonst Absturz
        if (!hoverOn || !isAttachedToWindow || windowToken == null || !isShown || tipLabel.isBlank()) return@Runnable
        // ein noch stehendes Schild (Gerät schickte kein HOVER_EXIT) erst schließen
        hoverTip?.dismiss(); hoverTip = null
        val tv = android.widget.TextView(context).apply {
            text = tipLabel; textSize = 13f; setTextColor(Ui.TEXT); maxLines = 1; includeFontPadding = false
            setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.DEEP); cornerRadius = 8 * d; setStroke(d.toInt().coerceAtLeast(1), Ui.LINE_STRONG) }
        }
        tv.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        // eigenes Fenster: Vollbild-Flags der Activity übernehmen, damit die Systemleiste nicht mitkommt
        (context as? EditorActivity)?.keepImmersive(tv)
        val loc = IntArray(2); getLocationOnScreen(loc)
        val sw = resources.displayMetrics.widthPixels
        // links vom Knopf, wenn rechts kein Platz ist, sonst rechts; bei Leiste oben/unten darunter/darüber
        val right = loc[0] + width + tv.measuredWidth + 8 * d < sw
        val x = if (right) loc[0] + width + (6 * d).toInt() else loc[0] - tv.measuredWidth - (6 * d).toInt()
        val y = loc[1] + (height - tv.measuredHeight) / 2
        // feste Größe statt „wrap“: manche Android-10-Geräte zeigten sonst nur ein leeres dunkles Kästchen
        hoverTip = android.widget.PopupWindow(tv, tv.measuredWidth, tv.measuredHeight, false).apply {
            isTouchable = false; elevation = 6 * d
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        }
        // nur ein Hinweis: lässt Android das Fenster gerade nicht zu, einfach weglassen
        runCatching { hoverTip?.showAtLocation(this@ToolButton, android.view.Gravity.NO_GRAVITY, x, y) }.onFailure { hoverTip = null }
    }

    private fun hideTip() { removeCallbacks(showTip); runCatching { hoverTip?.dismiss() }; hoverTip = null }


    override fun onHoverEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_HOVER_ENTER -> { hoverOn = true; invalidate(); removeCallbacks(showTip); postDelayed(showTip, 450) }
            android.view.MotionEvent.ACTION_HOVER_EXIT -> { hoverOn = false; invalidate(); hideTip() }
        }
        return true
    }

    // Antippen beendet das Schweben auch dann, wenn das Gerät kein HOVER_EXIT schickt
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) { hideTip(); if (hoverOn) { hoverOn = false; invalidate() } }
        return super.onTouchEvent(e)
    }

    override fun onDetachedFromWindow() { hoverOn = false; hideTip(); super.onDetachedFromWindow() }

    private val hoverBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22808080 }

    private fun syncTheme() {
        if (themeDark == Ui.dark) return
        themeDark = Ui.dark
        bg.color = Ui.RAISED
        hair.color = Ui.LINE_STRONG
        tintOn = android.graphics.PorterDuffColorFilter(Ui.TEXT, android.graphics.PorterDuff.Mode.SRC_IN)
        tintOff = android.graphics.PorterDuffColorFilter(Ui.TEXT2, android.graphics.PorterDuff.Mode.SRC_IN)
        haloTint = android.graphics.PorterDuffColorFilter(haloColor(), android.graphics.PorterDuff.Mode.SRC_IN)
    }

    override fun onDraw(c: Canvas) {
        syncTheme()
        val w = width.toFloat(); val h = height.toFloat()
        if (hoverOn && !isSelected) {
            rect.set(4 * d, 4 * d, w - 4 * d, h - 4 * d)
            c.drawRoundRect(rect, 10 * d, 10 * d, hoverBg)
        }
        if (isSelected) {
            // aktiv = eine Flächenstufe mit Haarlinie, kein Farbfeld
            rect.set(4 * d, 4 * d, w - 4 * d, h - 4 * d)
            c.drawRoundRect(rect, 10 * d, 10 * d, bg)
            hair.strokeWidth = 1 * d
            c.drawRoundRect(rect, 10 * d, 10 * d, hair)
        }
        val s = (20 * d).toInt()
        val shift = if (accent != 0) (5 * d).toInt() else 0
        val l = ((w - s) / 2).toInt(); val t = ((h - s) / 2).toInt() - shift
        val plain = if (isSelected) tintOn else tintOff
        val gk = glyphKind
        val sp = split
        val tint = iconTint
        if (gk != null) {
            val g = glyph ?: ShapeIcon(context, gk).also { glyph = it }
            g.kind = gk; g.fill = glyphFill; g.dash = glyphDash
            c.save(); c.translate(l.toFloat(), t.toFloat())
            if (iconColor != 0) withHalo(c, iconColor) { halo ->
                g.color = if (halo) haloColor() else iconColor or 0xFF000000.toInt()
                g.drawInto(c, s.toFloat(), s.toFloat(), 1.6f * d)
            } else {
                g.color = if (isSelected) Ui.TEXT else Ui.TEXT2
                g.drawInto(c, s.toFloat(), s.toFloat(), 1.6f * d)
            }
            c.restore()
        } else if (sp != null && tint != null) {
            // nur das Feld bzw. der Strich in Werkzeugfarbe, Buchstabe wie die anderen Symbole
            val (base, mark) = sp
            mark.setBounds(l, t, l + s, t + s); base.setBounds(l, t, l + s, t + s)
            withHalo(c, iconColor) { halo -> mark.colorFilter = if (halo) haloTint else tint; mark.draw(c) }
            if (iconId == R.drawable.ic_hilite) {
                // „A“ im Feld: je nach Feldfarbe schwarz oder weiß, damit es immer lesbar ist (helles Gelb → schwarzes A,
                // E-Ink S/W: das helle Marker-Grau bekommt ein schwarzes A)
                val field = if (iconColor != 0) iconColor else if (isSelected) Ui.TEXT else Ui.TEXT2
                val fg = if (android.graphics.Color.luminance(field or 0xFF000000.toInt()) > 0.18f) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
                base.colorFilter = android.graphics.PorterDuffColorFilter(fg, android.graphics.PorterDuff.Mode.SRC_IN)
            } else base.colorFilter = plain
            base.draw(c)
            if (iconId == R.drawable.ic_hilite) cursor.apply { setBounds(l, t, l + s, t + s); colorFilter = plain; draw(c) }
        } else {
            icon.setBounds(l, t, l + s, t + s)
            // Löschen-Knopf immer rot (ausgegraut, wenn gesperrt)
            if (iconId == R.drawable.ic_delete) { icon.colorFilter = dangerTint; icon.draw(c) }
            else if (tint != null) withHalo(c, iconColor) { halo -> icon.colorFilter = if (halo) haloTint else tint; icon.draw(c) }
            else { icon.colorFilter = plain; icon.draw(c) }
        }
        if (accent != 0) {
            // Schnörkel in Werkzeugfarbe unter dem Icon (wie bei Xodo), Dicke = Strichbreite
            val sw = accentDp.coerceIn(1.5f, 7f) * d
            val cy = h - 9 * d
            path.rewind()
            path.moveTo(w / 2 - 9 * d, cy + 1 * d)
            path.cubicTo(w / 2 - 4 * d, cy - 4 * d, w / 2, cy + 4 * d, w / 2 + 4 * d, cy - 1 * d)
            path.quadTo(w / 2 + 7 * d, cy - 3 * d, w / 2 + 9 * d, cy - 1 * d)
            val lum = android.graphics.Color.luminance(accent or 0xFF000000.toInt())
            if (Ui.dark && lum < 0.08f) {
                squiggle.color = 0x59EDEDED; squiggle.strokeWidth = sw + 2 * d
                c.drawPath(path, squiggle)
            } else if (!Ui.dark && lum > 0.85f) {
                squiggle.color = 0x55141415; squiggle.strokeWidth = sw + 2 * d
                c.drawPath(path, squiggle)
            }
            squiggle.color = accent or 0xFF000000.toInt()
            squiggle.alpha = if (markerLook) 170 else 255
            squiggle.strokeWidth = sw
            c.drawPath(path, squiggle)
        }
        if (flyout) {
            // kleines Eck oben in Richtung der ausklappenden Leiste: „hier steckt mehr drin“
            chev.style = Paint.Style.FILL
            chev.color = if (isSelected) Ui.TEXT2 else Ui.MUTED
            val k = 5f * d; val i = 8f * d
            val left = flyoutSide != Gravity.END
            val top = flyoutSide != Gravity.BOTTOM
            val x = if (left) i else w - i
            val y = if (top) i else h - i
            path.rewind()
            path.moveTo(x, y)
            path.lineTo(x + (if (left) k else -k), y)
            path.lineTo(x, y + (if (top) k else -k))
            path.close()
            c.drawPath(path, chev)
        }
        if (badge != 0) {
            dot.color = badge
            c.drawCircle(w - 11 * d, 11 * d, 4 * d, dot)
        }
        if (count > 1) {
            // ruhig: kleine Zahl auf einer Flächenstufe unten rechts
            val t = if (count > 9) "9+" else count.toString()
            val r = 7.5f * d; val cx = w - r - 1 * d; val cy = h - r - 1 * d
            dot.color = Ui.RAISED; c.drawCircle(cx, cy, r, dot)
            hair.strokeWidth = 1 * d; c.drawCircle(cx, cy, r, hair)
            countPaint.color = Ui.TEXT2
            c.drawText(t, cx, cy - (countPaint.ascent() + countPaint.descent()) / 2, countPaint)
        }
    }
}

/**
 * Schwebende Werkzeugleiste, an jede Kante andockbar. Am Griff ziehen und loslassen:
 * sie springt an die nächste Kante. Bei zu wenig Platz scrollt nur der mittlere Teil:
 * Griff und die angehefteten Knöpfe (Rückgängig/Wiederholen) bleiben immer sichtbar.
 */
@SuppressLint("ClickableViewAccessibility")
class FloatingToolbar(private val root: FrameLayout, private val onDockChanged: (Dock) -> Unit) {
    private val ctx = root.context
    private val d = ctx.resources.displayMetrics.density
    var dock = Dock.TOP
        private set
    /** Eingeklappt: nur Griff + aktives Werkzeug sichtbar. */
    var collapsed = false
        private set
    var onCollapsedChanged: ((Boolean) -> Unit)? = null
    /** Eingeklappt: Lage entlang der Kante (0 = Anfang, ½ = Mitte, 1 = Ende), -1 = Standardplatz. */
    var along = -1f
    /** Eingeklappte Leiste vom Nutzer neu platziert: Lage merken, Menü-Knopf usw. neu ausweichen lassen. */
    var onPlaced: ((Float) -> Unit)? = null
    private val items = ArrayList<View>()
    private var container: LinearLayout? = null
    private var visible = true
    private lateinit var bar: LinearLayout
    private var tailSep: View? = null

    init {
        // Fenstergröße geändert (Drehen, Splitscreen von Android): Knopfgröße neu anpassen
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            val now = if (dock.vertical) b - t else r - l
            val before = if (dock.vertical) ob - ot else or - ol
            if (now != before && now > 0 && container != null) root.post { build() }
        }
    }

    fun add(v: View) { items.add(v) }

    /** Alle Knöpfe entfernen (Leiste wird neu zusammengestellt). */
    fun clearItems() { items.forEach { (it.parent as? ViewGroup)?.removeView(it) }; items.clear() }

    fun separator() {
        items.add(View(ctx).apply { tag = SEP; setBackgroundColor(Ui.LINE_STRONG) })
    }

    fun grip(): ToolButton = ToolButton(ctx, R.drawable.ic_grip, L.t("Leiste verschieben · antippen klappt ein")).also { g ->
        g.tag = GRIP
        var sx = 0f; var sy = 0f; var t0x = 0f; var t0y = 0f
        g.setOnTouchListener { _, e ->
            val c = container ?: return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // sonst klaut der Scroll-Container der Leiste die Ziehbewegung
                    g.parent.requestDisallowInterceptTouchEvent(true)
                    sx = e.rawX; sy = e.rawY; c.alpha = 0.85f
                    t0x = c.translationX; t0y = c.translationY
                }
                MotionEvent.ACTION_MOVE -> { c.translationX = t0x + e.rawX - sx; c.translationY = t0y + e.rawY - sy }
                MotionEvent.ACTION_CANCEL -> { c.alpha = 1f; c.translationX = t0x; c.translationY = t0y }
                MotionEvent.ACTION_UP -> {
                    c.alpha = 1f
                    val moved = kotlin.math.hypot(e.rawX - sx, e.rawY - sy) > 12 * d
                    if (!moved) { c.translationX = t0x; c.translationY = t0y; setCollapsed(!collapsed); return@setOnTouchListener true }
                    val loc = IntArray(2); root.getLocationOnScreen(loc)
                    val x = e.rawX - loc[0]; val y = e.rawY - loc[1]
                    val dists = mapOf(
                        Dock.LEFT to x, Dock.RIGHT to root.width - x,
                        Dock.TOP to y, Dock.BOTTOM to root.height - y,
                    )
                    val next = dists.minBy { it.value }.key
                    if (collapsed) {
                        // eingeklappt frei entlang der Kante: Mitte der Leiste da, wo losgelassen wurde; rastet an Anfang/Mitte/Ende
                        val (lo, hi) = range(next, c)
                        val f = (((if (next.vertical) y - c.height / 2f else x - c.width / 2f) - lo) / (hi - lo).coerceAtLeast(1f)).coerceIn(0f, 1f)
                        along = floatArrayOf(0f, 0.5f, 1f).firstOrNull { kotlin.math.abs(it - f) < SNAP } ?: f
                    }
                    if (next != dock) setDock(next) else placeAlong()
                    if (collapsed) onPlaced?.invoke(along)
                }
            }
            true
        }
        items.add(g)
    }

    /** Spielraum der eingeklappten Leiste entlang der Kante [dk] (Anfang/Ende ihrer oberen bzw. linken Kante im root). */
    private fun range(dk: Dock, c: View): Pair<Float, Float> {
        val m = 10 * d
        return if (dk.vertical) m to root.height - c.height - m
        else (if (dk == Dock.TOP) MENU_ROOM_DP * d else m) to root.width - c.width - m
    }

    /** Eingeklappt mit eigener Lage: dorthin schieben (über die Verschiebung, das Layout bleibt), sonst Standardplatz. */
    private fun placeAlong() { container?.let { applyAlong(it) } }

    private fun applyAlong(c: View) {
        if (!collapsed || along < 0f || c.width == 0) { c.translationX = 0f; c.translationY = 0f; return }
        val (lo, hi) = range(dock, c)
        val want = lo + along * (hi - lo).coerceAtLeast(0f)
        if (dock.vertical) { c.translationX = 0f; c.translationY = want - c.top }
        else { c.translationY = 0f; c.translationX = want - c.left }
    }

    fun setCollapsed(v: Boolean) {
        collapsed = v
        refreshCollapsed()
        onCollapsedChanged?.invoke(v)
    }

    /** Sichtbarkeit nach Einklapp-Zustand: Griff und ausgewähltes Werkzeug bleiben. */
    fun refreshCollapsed() {
        items.forEach { v ->
            val hidden = (v as? ToolButton)?.forceHidden == true
            val pinned = (v as? ToolButton)?.pinned == true
            v.visibility = if (!hidden && (!collapsed || v.tag == GRIP || v.isSelected || pinned)) View.VISIBLE else View.GONE
        }
        tailSep?.visibility = if (collapsed) View.GONE else View.VISIBLE
        // eingeklappt: nur das aktive Werkzeug – keine feste (leere) Scroll-Länge
        scrollView?.let { sv ->
            val lp = sv.layoutParams as? LinearLayout.LayoutParams ?: return@let
            val len = if (collapsed) -2 else scrollFixed
            if (dock.vertical) lp.height = len else lp.width = len
            sv.layoutParams = lp
        }
        placeAlong()
    }

    fun setDock(dk: Dock) {
        dock = dk
        build()
        onDockChanged(dk)
    }

    private var rebuildPosted = false
    /** Scrollbereich und seine feste Länge bei Überlauf (-2 = so groß wie der Inhalt). */
    private var scrollView: View? = null
    private var scrollFixed = -2

    fun build() {
        container?.let { (it.parent as? ViewGroup)?.removeView(it) }
        items.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        val vertical = dock.vertical
        bar = LinearLayout(ctx).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        // außen: Griff | scrollender Teil | angeheftete Knöpfe
        val outer = LinearLayout(ctx).apply {
            orientation = bar.orientation
            gravity = Gravity.CENTER
            val p = (4 * d).toInt()
            setPadding(p, p, p, p)
        }
        fun sepParams() = if (vertical) LinearLayout.LayoutParams((20 * d).toInt(), (1 * d).toInt()).apply {
            setMargins(0, (6 * d).toInt(), 0, (6 * d).toInt())
        } else LinearLayout.LayoutParams((1 * d).toInt(), (20 * d).toInt()).apply {
            setMargins((6 * d).toInt(), 0, (6 * d).toInt(), 0)
        }
        val scroll: FrameLayout = if (vertical) ScrollView(ctx) else HorizontalScrollView(ctx)
        scroll.isVerticalScrollBarEnabled = false
        scroll.isHorizontalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        // nur ein leichter Verlauf am Ende, wo es weitergeht (kein Pfeil) – verschwindet am Anfang bzw. Ende von selbst
        if (vertical) scroll.isVerticalFadingEdgeEnabled = true else scroll.isHorizontalFadingEdgeEnabled = true
        scroll.setFadingEdgeLength((18 * d).toInt())
        scroll.addView(bar)
        val tail = items.filter { (it as? ToolButton)?.pinned == true }
        // feste Größe 44 dp (gut zu treffen). Passt nicht alles, scrollt der mittlere Teil – dann zeigt er nur ganze
        // Knöpfe, keinen halb abgeschnittenen (kein Pfeil: bewusst so gewünscht – nur ein leichter Verlauf).
        val btn = (44 * d).toInt()
        // Leiste oben: links bleibt Platz für den Menü-Knopf (☰), er sitzt neben der Leiste, nicht darunter oder dahinter
        val menuRoom = if (dock == Dock.TOP) (MENU_ROOM_DP * d).toInt() - (10 * d).toInt() else 0
        val space = (if (vertical) root.height else root.width) - menuRoom
        if (space == 0 && !rebuildPosted) { rebuildPosted = true; root.post { rebuildPosted = false; if ((if (dock.vertical) root.height else root.width) > 0) build() } }
        // ausgeklappte Länge rechnen – auch wenn gerade eingeklappt (sonst lief die Leiste nach dem Aufklappen über den Rand)
        val middle = items.filter { it.tag != GRIP && (it as? ToolButton)?.pinned != true && (it as? ToolButton)?.forceHidden != true }
        val middleLen = middle.sumOf { if (it.tag == SEP) (13 * d).toInt() else btn }
        val pinnedCount = items.count { (it as? ToolButton)?.pinned == true }
        val availMiddle = space - ((20 + 8 + 28 + 13) * d).toInt() - pinnedCount * btn
        val overflow = space > 0 && middleLen > availMiddle
        val scrollLen = if (overflow) maxOf(btn, availMiddle / btn * btn) else -2
        for (v in items) {
            if (v.tag != SEP) v.layoutParams = if (v.tag == GRIP) {
                if (vertical) LinearLayout.LayoutParams(btn, (28 * d).toInt()) else LinearLayout.LayoutParams((28 * d).toInt(), btn)
            } else LinearLayout.LayoutParams(btn, btn)
            if (v.tag == SEP) v.layoutParams = sepParams()
            when {
                v.tag == GRIP -> outer.addView(v)
                v in tail -> Unit
                else -> bar.addView(v)
            }
        }
        outer.addView(scroll, if (vertical) LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, scrollLen)
            else LinearLayout.LayoutParams(scrollLen, ViewGroup.LayoutParams.WRAP_CONTENT))
        scrollView = scroll; scrollFixed = scrollLen
        tailSep = null
        if (tail.isNotEmpty()) {
            tailSep = View(ctx).apply { setBackgroundColor(Ui.LINE_STRONG) }
            outer.addView(tailSep, sepParams())
            tail.forEach { outer.addView(it) }
        }
        outer.background = GradientDrawable().apply {
            setColor(Ui.DEEP)
            cornerRadius = 16 * d
            setStroke((1 * d).toInt(), Ui.LINE_STRONG)
        }
        outer.elevation = 6 * d
        outer.clipToOutline = true
        val m = (10 * d).toInt()
        outer.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            when (dock) {
                // oben: rechts neben dem Menü-Knopf (zentriert würde sie über den Rand ragen, weil links mehr Rand ist)
                Dock.TOP -> Gravity.TOP or Gravity.START
                Dock.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                Dock.LEFT -> Gravity.START or Gravity.CENTER_VERTICAL
                Dock.RIGHT -> Gravity.END or Gravity.CENTER_VERTICAL
            },
        ).apply { setMargins(m, m, m, m); if (dock == Dock.TOP) marginStart = (MENU_ROOM_DP * d).toInt() }
        container = outer
        // Länge ändert sich (eingeklappt/aufgeklappt, anderes Werkzeug): eigene Lage neu anwenden
        outer.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> applyAlong(v) }
        root.addView(outer)
        if (!visible) outer.visibility = View.GONE   // ausgeblendet bleibt ausgeblendet (z. B. beim Neuaufbau)
        refreshCollapsed()
    }

    /** Fläche der Leiste im root (für die Front-Buffer-Ebene: dort nie hinmalen). */
    /** Fläche der Leiste auf dem Bildschirm; null, solange sie nicht angezeigt wird. */
    fun screenBounds(): android.graphics.Rect? {
        val c = container ?: return null
        if (!c.isShown || c.width == 0) return null
        val a = IntArray(2); c.getLocationOnScreen(a)
        return android.graphics.Rect(a[0], a[1], a[0] + c.width, a[1] + c.height)
    }

    fun bounds(out: RectF): RectF {
        val c = container ?: return out.apply { setEmpty() }
        out.set(c.left.toFloat(), c.top.toFloat(), c.right.toFloat(), c.bottom.toFloat())
        return out
    }

    fun setVisible(visible: Boolean) {
        this.visible = visible
        container?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun makePopup(content: View, pw: Int, ph: Int) = PopupWindow(content, pw, ph, true).apply {
        elevation = 12 * d
        isOutsideTouchable = true
        inputMethodMode = PopupWindow.INPUT_METHOD_NEEDED
        // Aufgehen macht growFrom (aus dem Knopf heraus), das Fenster blendet nur aus
        animationStyle = R.style.PopupAnimOut
        setBackgroundDrawable(GradientDrawable().apply { setColor(0); cornerRadius = 16 * d })
        (ctx as? EditorActivity)?.keepImmersive(content)
        setOnDismissListener {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            content.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) }
            root.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) }
            root.post {
                (ctx as? EditorActivity)?.let { act ->
                    if (act.textEdit == null) {
                        act.currentFocus?.let { cf -> cf.clearFocus(); cf.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) } }
                        root.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) }
                        act.imeWanted(false)
                    }
                }
            }
        }
    }

    /** Popup neben einem Knopf öffnen — auf der Seite, die von der Kante weg zeigt. */
    fun showPopup(anchor: View, content: View): PopupWindow {
        // Leiste oben/unten: das Panel ist genau so breit wie die Leiste und sitzt bündig daran (Ausklapp-Streifen)
        if (!dock.vertical && barBox().width > 0) fitWidth(content, barBox().width)
        val (pw, ph) = measure(content, room(anchor))
        val popup = makePopup(content, pw, ph)
        if (!dock.vertical) joinBar(content, popup)
        val (x, y) = place(anchor, pw, ph)
        popup.showSoft(root, Gravity.NO_GRAVITY, x, y)
        if (dock.vertical) content.growFromAnchor(anchor, x, y, pw, ph) else content.dropOpen(dock == Dock.TOP, 0, ph, 16 * d) { open -> seamRadius(16 * d * (1f - open)) }
        // Panels mit mehreren Seiten (Liste -> Bearbeiten): Größe beim Seitenwechsel anpassen
        (content as? PanelHost)?.onPageChanged = {
            if (popup.isShowing) {
                if (!dock.vertical && barBox().width > 0) fitWidth(content, barBox().width)
                val h0 = popup.height
                val (w2, h2) = measure(content, room(anchor))
                val (x2, y2) = place(anchor, w2, h2)
                popup.update(x2, y2, w2, h2)
                // oben/unten: neue Seite bekommt das Leisten-Aussehen und wächst aus der alten Höhe weiter
                if (!dock.vertical) { styleCard(content); if (h2 > h0) content.dropOpen(dock == Dock.TOP, h0, h2, 16 * d) }
            }
        }
        return popup
    }

    /**
     * Popup direkt unter (oder über) einem Anker, z. B. der Dokument-Pille. [cover]: bündig mit dem Anker, über ihm
     * (wie ein aufgeklapptes Menü) – Hauptmenü und Navigation gehen so gleich auf, egal wie hoch sie sind.
     */
    fun showPopupBelow(anchor: View, content: View, cover: Boolean = false): PopupWindow {
        // Das Menü bleibt an seiner Stelle (Oberkante am Anker); ist es höher als der Platz darunter, wird es kürzer und scrollt –
        // statt nach oben zu rutschen und dort die Werkzeugleiste zu verdecken
        // Leiste oben: das Menü beginnt unter ihr (links), deckt sie also nicht ab
        fun top(): Int {
            val g = (8 * d).toInt()
            val a = IntArray(2); anchor.getLocationOnScreen(a)
            // immer unter dem Anker – auch das Hauptmenü: der Menü-Knopf bleibt frei, nochmal antippen schließt es
            val t = a[1] + anchor.height + g
            val bar = if (dock == Dock.TOP) screenBounds()?.bottom?.plus(g) else null
            return if (bar != null) max(t, bar) else t
        }
        fun below(): Int {
            val g = (8 * d).toInt()
            val r = IntArray(2); root.getLocationOnScreen(r)
            return (r[1] + root.height - g - top()).coerceAtLeast((160 * d).toInt())
        }
        val (pw, ph) = measure(content, below())
        val popup = makePopup(content, pw, ph)
        fun pos(w: Int, h: Int): Pair<Int, Int> {
            val gap = (8 * d).toInt()
            val a = IntArray(2); anchor.getLocationOnScreen(a)
            val r = IntArray(2); root.getLocationOnScreen(r)
            // Hauptmenü/Navigation (cover): an der Seite des Menü-Knopfs (Leiste links: Knopf und Menü rechts), nur der kleine Rand
            val rightSide = a[0] + anchor.width / 2 > r[0] + root.width / 2
            val x = if (cover) (if (rightSide) r[0] + root.width - w - gap else r[0] + gap)
                else a[0].coerceIn(r[0] + gap, max(r[0] + gap, r[0] + root.width - w - gap))
            var y = top()
            if (y + h > r[1] + root.height - gap) y = if (cover) r[1] + root.height - gap - h else a[1] - h - gap
            return x to y.coerceAtLeast(r[1] + topGap())
        }
        val (x, y) = pos(pw, ph)
        popup.showSoft(root, Gravity.NO_GRAVITY, x, y)
        content.growFromAnchor(anchor, x, y, pw, ph)
        (content as? PanelHost)?.onPageChanged = {
            if (popup.isShowing) { val (w2, h2) = measure(content, below()); val (x2, y2) = pos(w2, h2); popup.update(x2, y2, w2, h2) }
        }
        return popup
    }

    /**
     * Höhe, die ein Werkzeug-Panel haben darf: bei Leiste oben/unten nur der Platz zwischen Leiste und Rand –
     * es soll die Leiste nie verdecken (ist es höher, scrollt es).
     */
    private fun room(anchor: View): Int {
        val gap = (8 * d).toInt()
        val a = IntArray(2); anchor.getLocationOnScreen(a)
        val r = IntArray(2); root.getLocationOnScreen(r)
        val h = when (dock) {
            Dock.TOP -> r[1] + root.height - (a[1] + anchor.height + gap) - gap
            Dock.BOTTOM -> a[1] - gap - (r[1] + gap)
            else -> root.height - 2 * gap
        }
        return h.coerceAtLeast((160 * d).toInt())
    }

    /** Abstand der Aufklapp-Fenster nach oben: im Vollbild (Inhalt bis ganz oben, auch hinter der Kamera) etwas mehr als sonst. */
    private fun topGap(): Int {
        val r = IntArray(2); root.getLocationOnScreen(r)
        return ((if (r[1] > 0) 8 else 40) * d).toInt()
    }

    private fun measure(content: View, roomH: Int = Int.MAX_VALUE): Pair<Int, Int> {
        val gap = (8 * d).toInt()
        val maxW = (root.width - 2 * gap).coerceAtLeast(1)
        val maxH = min(root.height - gap - topGap(), roomH).coerceAtLeast(1)
        val lp = (content as? PanelHost)?.getChildAt(0)?.layoutParams ?: content.layoutParams
        val want = lp?.width ?: -1
        val wantH = lp?.height ?: -1
        content.measure(
            if (want > 0) View.MeasureSpec.makeMeasureSpec(min(want, maxW), View.MeasureSpec.EXACTLY)
            else View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
            if (wantH > 0) View.MeasureSpec.makeMeasureSpec(min(wantH, maxH), View.MeasureSpec.EXACTLY)
            else View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST),
        )
        return content.measuredWidth to min(content.measuredHeight, maxH)
    }

    /**
     * Leiste oben/unten: Panel als Verlängerung der Leiste – gleicher Hintergrund und Rand, an der Naht eckig
     * (Leiste unten bzw. oben eckig, solange das Panel offen ist).
     */
    private fun joinBar(content: View, popup: PopupWindow) {
        val c = container ?: return
        styleCard(content)
        content.elevation = 0f
        popup.elevation = c.elevation
        content.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                // Panel zu: Ecken an der Naht runden sich weich wieder ab
                android.animation.ValueAnimator.ofFloat(0f, 16 * d).apply {
                    duration = 220; interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                    addUpdateListener { seamRadius(it.animatedValue as Float) }
                    start()
                }
                v.removeOnAttachStateChangeListener(this)
            }
        })
    }

    /**
     * Ecken der Leiste an der Naht zum Panel: [rs] = Rundung dort (16 dp = ganz rund, 0 = eckig). Beim Aufklappen wird sie
     * kleiner, während das Panel wächst – Leiste und Panel gehen so fließend ineinander über statt umzuspringen.
     */
    private fun seamRadius(rs: Float) {
        val c = container ?: return
        val r = 16 * d
        val radii = if (dock == Dock.TOP) floatArrayOf(r, r, r, r, rs, rs, rs, rs) else floatArrayOf(rs, rs, rs, rs, r, r, r, r)
        // eigenen Hintergrund merken: cornerRadii abfragen stürzt auf Android 10 ab, wenn nie einzeln gesetzt
        val bg = seamBg?.takeIf { c.background === it }
            ?: GradientDrawable().apply { setColor(Ui.DEEP); setStroke((1 * d).toInt(), Ui.LINE_STRONG) }.also { seamBg = it; c.background = it }
        bg.cornerRadii = radii
    }
    private var seamBg: GradientDrawable? = null

    /** Karte im Panel wie die Leiste färben, an der Naht eckig. */
    private fun styleCard(content: View) {
        val r = 16 * d
        val first = (content as? PanelHost)?.getChildAt(0) ?: content
        val card = (first as? android.widget.ScrollView)?.getChildAt(0) ?: first
        card.background = GradientDrawable().apply {
            setColor(Ui.DEEP); setStroke((1 * d).toInt(), Ui.LINE_STRONG)
            cornerRadii = if (dock == Dock.TOP) floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r) else floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
    }

    /** Die sichtbare Leiste (mit Rand und Polster), nicht nur ihr Inneres. */
    private fun barBox(): View = container ?: bar

    /** Breite des Panels auf [w] setzen (Panel samt Scroll-Container und Karte darin). */
    private fun fitWidth(content: View, w: Int) {
        val first = (content as? PanelHost)?.getChildAt(0) ?: content
        first.layoutParams?.width = w
        if (first is android.widget.ScrollView) first.getChildAt(0)?.layoutParams?.width = w
    }

    private fun place(anchor: View, pw: Int, ph: Int): Pair<Int, Int> {
        val gap = (8 * d).toInt()
        // Knopf nicht mehr in der Leiste (Leiste neu aufgebaut, Seite im Panel gewechselt): die Leiste selbst als Bezug
        val attached = anchor.isAttachedToWindow
        val a = IntArray(2); if (attached) anchor.getLocationOnScreen(a) else barBox().getLocationOnScreen(a)
        val r = IntArray(2); root.getLocationOnScreen(r)
        val b = IntArray(2); barBox().getLocationOnScreen(b)
        val ax = a[0]; val ay = a[1]
        val aw = if (attached) anchor.width else barBox().width
        val ah = if (attached) anchor.height else barBox().height
        // oben/unten: Panel setzt die Leiste fort (überlappt ihren Rand um 1 dp, keine Fuge)
        val seam = -(1 * d).toInt()
        var x: Int; var y: Int
        when (dock) {
            Dock.TOP -> { x = b[0]; y = b[1] + barBox().height + seam }
            Dock.BOTTOM -> { x = b[0]; y = b[1] - ph - seam }
            Dock.LEFT -> { x = ax + aw + gap; y = ay + ah / 2 - ph / 2 }
            Dock.RIGHT -> { x = ax - pw - gap; y = ay + ah / 2 - ph / 2 }
        }
        x = x.coerceIn(r[0] + gap, max(r[0] + gap, r[0] + root.width - pw - gap))
        y = y.coerceIn(r[1] + gap, max(r[1] + gap, r[1] + root.height - ph - gap))
        return x to y
    }

    companion object {
        /** Platz links der Leiste (Leiste oben) für den Menü-Knopf: 12 dp Rand + 44 dp Knopf + 8 dp Abstand. */
        const val MENU_ROOM_DP = 64
        private const val SEP = "sep"
        private const val GRIP = "grip"
        /** So nah (Anteil des Spielraums) an Anfang/Mitte/Ende rastet die eingeklappte Leiste ein. */
        private const val SNAP = 0.07f
    }
}
