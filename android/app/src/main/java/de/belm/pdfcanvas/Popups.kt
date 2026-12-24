package de.belm.pdfcanvas

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Farben der Bedienoberfläche (Richtung: Papier und Füllertinte am Schreibtisch).
 * Graphit-Rampe für alles Bedienende, Tintenblau als einziger Akzent, das Papier ist das einzig Helle.
 * Design-Durchgang nach „unslop“ von Damir Sokolovsky (@heydamir), CC BY 4.0.
 */
object Ui {
    var dark = true
        private set
    var DEEP = 0xFF0F0F10.toInt()      // Leiste
        private set
    var PANEL = 0xFF19191B.toInt()     // Karten / Panels
        private set
    var TILE = 0xFF232325.toInt()      // erhöht: Eingaben, Kacheln, Segmente
        private set
    var RAISED = 0xFF2E2E31.toInt()    // aktiv: gewähltes Werkzeug / Segment
        private set
    var LINE = 0x14EDEDED              // Haarlinie: Primärtext bei 8 %
        private set
    var LINE_STRONG = 0x24EDEDED
        private set
    var TEXT = 0xFFEDEDED.toInt()
        private set
    var TEXT2 = 0xFFA1A1A6.toInt()
        private set
    var MUTED = 0xFF85858B.toInt()
        private set
    var DESK = 0xFF1E1E21.toInt()
        private set
    var BG = 0xFF141415.toInt()
        private set
    var PRIMARY_TEXT = 0xFF141415.toInt()
        private set
    /** Akzent (Standard: Tintenblau, für dunkle Flächen aufgehellt). In den Einstellungen wählbar. */
    var ACCENT = 0xFF7096F2.toInt()
        private set
    /** Vorschläge für den Akzent – alle mit genug Kontrast auf den dunklen Flächen. */
    val ACCENTS = intArrayOf(0xFF7096F2.toInt(), 0xFF4FB3BF.toInt(), 0xFF4CC38A.toInt(), 0xFFE5A04D.toInt(), 0xFFE8735A.toInt(), 0xFFE07AA8.toInt())

    /** E-Ink-Modus (Schwarz-Weiß oder Farbe): hoher Kontrast, keine Animationen nötig, immer „hell“. */
    var eink = false
        private set
    /** E-Ink mit Farbe (Kaleido/Gallery): Farben bleiben, werden aber satter und dunkler (blasse Farben sieht man dort kaum). */
    var einkColor = false
        private set

    /** „off“, „mono“ oder „color“ (früher nur ein Schalter „eink“). */
    fun einkModeOf(prefs: android.content.SharedPreferences): String =
        prefs.getString("einkMode", null) ?: if (prefs.getBoolean("eink", false)) "mono" else "off"

    /**
     * E-Ink: Schwarz-Weiß: Farbe → Schwarz (dunkle/mittlere, z. B. Stifte) bzw. ein deutliches Grau (helle, z. B. Textmarker).
     * Farb-E-Ink: Farbe bleibt, wird aber satter und höchstens mittelhell. Alpha bleibt.
     * [light]: Textmarker/Markieren – in Schwarz-Weiß immer hellgrau, sonst wäre der Text darunter nicht zu lesen.
     */
    /** E-Ink Schwarz-Weiß: keine Farben zeigen, nur Grau und den Farbnamen. */
    val mono get() = eink && !einkColor
    /**
     * Symbolfarbe in E-Ink Schwarz-Weiß: Grau nach Helligkeit der echten Farbe (0–190), damit auch Gelb
     * sichtbar bleibt – so unterscheiden sich z. B. schwarzer, blauer und roter Stift in der Leiste.
     */
    fun iconGray(c: Int): Int {
        // Wurzel spreizt die dunklen Töne (Schwarz/Blau/Rot liegen sonst fast gleich), höchstens 190 (Gelb bleibt sichtbar)
        val y = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0
        val l = (kotlin.math.sqrt(y) * 190).toInt().coerceIn(0, 190)
        return (c and 0xFF000000.toInt()) or (l shl 16) or (l shl 8) or l
    }

    fun einkInk(c: Int, light: Boolean = false): Int {
        if (einkColor) {
            val hsv = FloatArray(3); android.graphics.Color.colorToHSV(c or 0xFF000000.toInt(), hsv)
            hsv[1] = (hsv[1] * 1.3f).coerceAtMost(1f); hsv[2] = hsv[2].coerceAtMost(0.8f)
            return (android.graphics.Color.HSVToColor(hsv) and 0xFFFFFF) or (c and 0xFF000000.toInt())
        }
        val r = android.graphics.Color.red(c); val gr = android.graphics.Color.green(c); val b = android.graphics.Color.blue(c)
        if (light) return (c and 0xFF000000.toInt()) or 0xC4C4C4
        if (r == gr && gr == b) return c   // schon grau (z. B. bereits umgerechnet)
        val l = 0.299 * r + 0.587 * gr + 0.114 * b
        val g = if (l < 150) 0 else 100
        return (c and 0xFF000000.toInt()) or (g shl 16) or (g shl 8) or g
    }

    /** Grober deutscher Farbname (für Hover-Schilder): Schwarz, Grau, Weiß oder Farbton, ggf. „Dunkel-“/„Hell-“. */
    fun colorName(c: Int): String {
        val hsv = FloatArray(3); android.graphics.Color.colorToHSV(c or 0xFF000000.toInt(), hsv)
        val (h, sat, v) = Triple(hsv[0], hsv[1], hsv[2])
        if (v < 0.18f) return L.t("Schwarz")
        if (sat < 0.15f) return L.t(if (v > 0.9f) "Weiß" else "Grau")
        val name = when {
            h < 15 || h >= 340 -> "Rot"; h < 40 -> "Orange"; h < 70 -> "Gelb"; h < 160 -> "Grün"
            h < 195 -> "Türkis"; h < 250 -> "Blau"; h < 290 -> "Lila"; else -> "Pink"
        }
        return when { v < 0.45f -> L.t("Dunkel{0}", L.t(name).lowercase()); v > 0.92f && sat < 0.45f -> L.t("Hell{0}", L.t(name).lowercase()); else -> L.t(name) }
    }

    fun isNightActive(ctx: Context): Boolean {
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        if (einkModeOf(prefs) != "off") return false
        val mode = prefs.getString("nightMode", null) ?: if (prefs.getBoolean("night", false)) "on" else "off"
        return when (mode) {
            "on" -> true
            "system" -> (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
            "time" -> {
                val c = java.util.Calendar.getInstance()
                val now = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
                val from = prefs.getInt("nightFrom", 20 * 60); val to = prefs.getInt("nightTo", 7 * 60)
                if (from <= to) now in from until to else now >= from || now < to
            }
            else -> false
        }
    }

    fun applyTheme(isDark: Boolean) {
        dark = isDark
        if (isDark) {
            DEEP = 0xFF0F0F10.toInt()
            PANEL = 0xFF19191B.toInt()
            TILE = 0xFF232325.toInt()
            RAISED = 0xFF2E2E31.toInt()
            LINE = 0x14EDEDED
            LINE_STRONG = 0x24EDEDED
            TEXT = 0xFFEDEDED.toInt()
            TEXT2 = 0xFFA1A1A6.toInt()
            MUTED = 0xFF85858B.toInt()
            DESK = 0xFF1E1E21.toInt()
            BG = 0xFF141415.toInt()
            PRIMARY_TEXT = 0xFF141415.toInt()
        } else {
            DEEP = 0xFFF7F8FA.toInt()
            PANEL = 0xFFFFFFFF.toInt()
            TILE = 0xFFEEF0F4.toInt()
            RAISED = 0xFFDFE3EC.toInt()
            LINE = 0x1A141415
            LINE_STRONG = 0x33141415
            TEXT = 0xFF141415.toInt()
            TEXT2 = 0xFF525660.toInt()
            MUTED = 0xFF767A85.toInt()
            DESK = 0xFFE3E6EC.toInt()
            BG = 0xFFF3F4F7.toInt()
            PRIMARY_TEXT = 0xFFFDFDFC.toInt()
        }
    }

    fun load(ctx: Context, nightOverride: Boolean? = null) {
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        ACCENT = prefs.getInt("accent", ACCENTS[0])
        migrateDesign(prefs)
        // ein einziges „Design“ (Hell / Dunkel / System / Uhrzeit): Menüs und Papier folgen ihm
        val em = einkModeOf(prefs)
        eink = em != "off"; einkColor = em == "color"
        applyTheme(nightOverride ?: isNightActive(ctx))
        val mono = eink && !einkColor
        // E-Ink Schwarz-Weiß: schwarz; Farb-E-Ink: dunkle Töne (auf dem hellen E-Ink-Weiß sonst kaum zu lesen)
        POSITIVE = if (mono) 0xFF000000.toInt() else if (eink) 0xFF1E6B45.toInt() else 0xFF4CC38A.toInt()
        WARN = if (mono) 0xFF000000.toInt() else if (eink) 0xFF8A5300.toInt() else 0xFFE5A04D.toInt()
        NEGATIVE = if (mono) 0xFF000000.toInt() else if (eink) 0xFFB3261E.toInt() else 0xFFE5484D.toInt()
        if (eink) {
            // E-Ink: weiß/schwarz, Flächen nur ganz hell, Linien kräftig, Akzent schwarz
            dark = false
            DEEP = 0xFFFFFFFF.toInt(); PANEL = 0xFFFFFFFF.toInt(); TILE = 0xFFF0F0F0.toInt(); RAISED = 0xFFD9D9D9.toInt()
            LINE = 0x99000000.toInt(); LINE_STRONG = 0xFF000000.toInt()
            TEXT = 0xFF000000.toInt(); TEXT2 = 0xFF2B2B2B.toInt(); MUTED = 0xFF4A4A4A.toInt()
            DESK = 0xFFE6E6E6.toInt(); BG = 0xFFFFFFFF.toInt(); PRIMARY_TEXT = 0xFFFFFFFF.toInt()
            ACCENT = if (einkColor) 0xFF0B3D91.toInt() else 0xFF000000.toInt()
        }
    }

    /**
     * Früher getrennt: Design der Menüs („uiTheme“) und Nachtmodus. Jetzt gilt nur noch der Nachtmodus als Design.
     * Wer nur die Menüs hell/dunkel/System gestellt hatte, behält sein Aussehen (Papier bleibt dann hell).
     */
    private fun migrateDesign(prefs: android.content.SharedPreferences) {
        if (prefs.getBoolean("designV2", false)) return
        val e = prefs.edit()
        val night = prefs.getString("nightMode", null) ?: if (prefs.getBoolean("night", false)) "on" else "off"
        if (night == "off") {
            when (prefs.getString("uiTheme", "system")) {
                "light" -> e.putString("nightMode", "off").putBoolean("night", false)
                "dark" -> e.putString("nightMode", "on").putBoolean("night", true)
                "system" -> e.putString("nightMode", "system")
                else -> {}
            }
            if (!prefs.contains("paperMode")) e.putString("paperMode", "light")
        }
        e.putString("uiTheme", "auto").putBoolean("designV2", true).apply()
    }

    /** Akzent auf Papier: dunkler gemischt, damit Auswahl, Lasso und Lineal auf Weiß gut lesbar sind. */
    val ACCENT_ON_PAPER get() = Color.rgb((Color.red(ACCENT) * 0.62f).toInt(), (Color.green(ACCENT) * 0.62f).toInt(), (Color.blue(ACCENT) * 0.62f).toInt())
    /** Akzent für Schrift/Symbole auf Flächen: im hellen Design abgedunkelt, sonst auf Weiß zu blass (E-Ink: der Akzent selbst). */
    val ACCENT_TEXT get() = if (dark || eink) ACCENT else Color.rgb((Color.red(ACCENT) * 0.62f).toInt(), (Color.green(ACCENT) * 0.62f).toInt(), (Color.blue(ACCENT) * 0.62f).toInt())
    /** Schrift auf einer Akzentfläche: dunkel, außer der Akzent ist selbst dunkel (E-Ink, dunkle Wahl) → weiß. */
    fun onAccent(): Int = if (Color.luminance(ACCENT or 0xFF000000.toInt()) < 0.18f) 0xFFFFFFFF.toInt() else 0xFF141415.toInt()

    fun setAccent(ctx: Context, c: Int) {
        ACCENT = c or 0xFF000000.toInt()
        ctx.getSharedPreferences("editor", Context.MODE_PRIVATE).edit().putInt("accent", ACCENT).apply()
    }
    // Signalfarben; E-Ink Schwarz-Weiß macht sie schwarz (siehe [load])
    var POSITIVE = 0xFF4CC38A.toInt()
        private set
    var WARN = 0xFFE5A04D.toInt()
        private set
    var NEGATIVE = 0xFFE5484D.toInt()
        private set
    const val PAPER = 0xFFFDFDFC.toInt()
    /** Ein Bewegungs-Takt für alles: kurze Reaktion, etwas längeres Erscheinen. */
    const val FAST = 150L
    const val ENTER = 220L
}

/** Bausteine für die Panels. Alle Maße im 4-dp-Raster. */
class PopupUi(private val ctx: Context) {
    companion object { const val HEADER = "panelHeader" }
    val d = ctx.resources.displayMetrics.density
    private fun px(v: Float) = (v * d).toInt()
    private val medium: android.graphics.Typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 500, false)

    fun card(width: Int = 360): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(20f), px(16f), px(20f), px(20f))
        background = GradientDrawable().apply { setColor(Ui.PANEL); cornerRadius = 16 * d; setStroke(px(1f), Ui.LINE) }
        // nie breiter als der Bildschirm (Handy hochkant): sonst wären ✕ und rechte Knöpfe abgeschnitten
        layoutParams = LinearLayout.LayoutParams(minOf(px(width.toFloat()), ctx.resources.displayMetrics.widthPixels - px(32f)), LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    /** Kopfzeile: optional Zurück-Pfeil, Titel, optional Schließen. */
    fun header(parent: LinearLayout, s: String, onBack: (() -> Unit)? = null, onClose: (() -> Unit)? = null, sub: String? = null, onSettings: (() -> Unit)? = null) {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(12f))
            // ohne Zurück: darf im ausgeklappten Leisten-Panel wegfallen (dort schließt Tippen daneben)
            tag = if (onBack == null) HEADER else null
        }
        if (onBack != null) row.addView(iconBtn(R.drawable.ic_back, onBack))
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(if (onBack != null) px(8f) else 0, 0, px(8f), 0) }
        texts.addView(TextView(ctx).apply { text = s; textSize = 17f; setTextColor(Ui.TEXT); typeface = medium; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        if (sub != null) texts.addView(TextView(ctx).apply { text = sub; textSize = 13f; setTextColor(Ui.MUTED); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (onSettings != null) row.addView(iconBtn(R.drawable.ic_settings, onSettings))
        if (onClose != null) row.addView(iconBtn(R.drawable.ic_close, onClose))
        parent.addView(row)
    }

    private fun iconBtn(res: Int, f: () -> Unit) = ImageView(ctx).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(Ui.TEXT2)
        val p = px(8f); setPadding(p, p, p, p)
        layoutParams = LinearLayout.LayoutParams(px(36f), px(36f))
        background = ctx.getDrawable(R.drawable.bar_button)
        setOnClickListener { f() }
    }

    /** Abschnitts-Label: Satzschreibung, ruhig, nah an seinem Inhalt. */
    fun label(parent: LinearLayout, s: String) {
        parent.addView(TextView(ctx).apply {
            text = s; textSize = 13f; setTextColor(Ui.MUTED)
            setPadding(0, px(16f), 0, px(8f))
        })
    }

    /** Grauer Hinweistext; gibt das Textfeld zurück (falls er sich später ändert). */
    fun hint(parent: LinearLayout, s: String): TextView = TextView(ctx).apply {
        text = s; textSize = 13f; setTextColor(Ui.MUTED)
        setLineSpacing(0f, 1.25f)
        setPadding(0, px(12f), 0, 0)
        parent.addView(this)
    }

    fun divider(parent: LinearLayout) {
        parent.addView(View(ctx).apply { setBackgroundColor(Ui.LINE) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(1f)).apply { topMargin = px(12f); bottomMargin = px(4f) })
    }

    /** Kleiner Knopf: grauer Text in einem dünn umrandeten, runden Kasten (z. B. „Bearbeiten“ im ausgeklappten Panel). */
    fun textLink(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label; textSize = 14f; setTextColor(Ui.TEXT2); gravity = Gravity.CENTER
        setPadding(px(14f), px(7f), px(14f), px(7f))
        background = GradientDrawable().apply { cornerRadius = 10 * d; setColor(Ui.TILE); setStroke(px(1f), Ui.LINE_STRONG) }
        foreground = ctx.getDrawable(R.drawable.bar_button)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4f); bottomMargin = px(4f) }
    }

    /**
     * Farbreihe. [onCustom]: statt der letzten Farbe ein Farbwähler-Symbol – antippen öffnet die freie Auswahl
     * (es ist markiert, wenn die gewählte Farbe keine der Vorschläge ist).
     */
    fun colors(parent: LinearLayout, colors0: IntArray, selected: Int, onCustom: (() -> Unit)? = null, onPick: (Int) -> Unit) {
        val colors = if (onCustom != null && colors0.size > 1) colors0.copyOf(colors0.size - 1) else colors0
        val swatches = ArrayList<View>()
        fun styleAll(sel: Int) {
            swatches.forEachIndexed { i, v ->
                val c = colors[i]
                val on = (c and 0xFFFFFF) == (sel and 0xFFFFFF)
                v.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(onPaperColor(if (Ui.mono) Ui.iconGray(c) else c))
                    if (on) setStroke(px(2f), Ui.TEXT) else setStroke(px(1f), if (Color.luminance(c or 0xFF000000.toInt()) < 0.08f) (if (Ui.dark) 0x80EDEDED.toInt() else 0x80141415.toInt()) else Ui.LINE_STRONG)
                }
                v.scaleX = if (on) 1.08f else 1f; v.scaleY = v.scaleX
                if (c == 0) v.foreground = NoneMark(Ui.TEXT2)
            }
        }
        // alle Farben in einer Reihe nebeneinander (seitlich schiebbar, wenn es viele sind)
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        // angeschnittene Farbe am rechten Rand weich ausblenden (zeigt: hier geht es weiter)
        val scroll = android.widget.HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(px(24f)); addView(row) }
        // Farbwähler fest rechts daneben, nicht am Ende der schiebbaren Reihe (dort sähe man ihn nicht)
        val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        line.addView(scroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        parent.addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        colors.forEachIndexed { i, c ->
            val s = px(32f)
            val v = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(s, s).apply { setMargins(0, px(4f), px(12f), px(4f)) }
                setOnClickListener { styleAll(c); onPick(c) }
            }
            if (Ui.mono && c != 0) { v.contentDescription = Ui.colorName(c); v.tooltipText = Ui.colorName(c) }
            swatches.add(v)
            row.addView(v)
        }
        if (onCustom != null) {
            val s = px(32f)
            val own = colors.none { (it and 0xFFFFFF) == (selected and 0xFFFFFF) }
            line.addView(View(ctx).apply {
                // Farbkreis (Regenbogen-Ring); eigene Farbe gewählt: sie sitzt als Punkt in der Mitte
                background = SpectrumDrawable(if (own) selected or 0xFF000000.toInt() else null, Ui.TILE)
                contentDescription = L.t("Eigene Farbe"); tooltipText = L.t("Eigene Farbe")
                layoutParams = LinearLayout.LayoutParams(s, s).apply { setMargins(px(12f), px(4f), 0, px(4f)) }
                setOnClickListener { onCustom() }
            })
        }
        styleAll(selected)
    }

    /** Zeile „Farbe ●  ›“, öffnet den Farbwähler. */
    /**
     * E-Ink Schwarz-Weiß: statt Farbring eine Liste mit Farbnamen (Grau-Punkt + „Gelb“, „Blau“ …) – Farben sieht man dort nicht,
     * gewählt wird trotzdem die echte Farbe (wichtig für den Export und andere Geräte).
     */
    private fun namedColors(parent: LinearLayout, initial: Int, presets: IntArray, onPick: (Int) -> Unit) {
        val rows = ArrayList<Pair<Int, TextView>>()
        fun same(c: Int, sel: Int) = c == sel || (c != 0 && sel != 0 && (c and 0xFFFFFF) == (sel and 0xFFFFFF))
        fun mark(sel: Int) = rows.forEach { (c, tv) -> tv.setTextColor(if (same(c, sel)) Ui.TEXT else Ui.TEXT2); tv.paint.isFakeBoldText = same(c, sel); tv.invalidate() }
        val seen = HashSet<String>()
        for (c in presets) {
            // 0 = keine Farbe (z. B. Formfüllung) bleibt wählbar – sonst ließe sie sich in E-Ink nicht mehr abwählen
            // gleiche Namen (zwei Blautöne) nur einmal, sonst stehen zwei „Blau“ untereinander
            var name = if (c == 0) L.t("Keine Füllung") else Ui.colorName(c)
            if (!seen.add(name)) { var k = 2; while (!seen.add("$name $k")) k++; name = "$name $k" }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(44f)
                background = ctx.getDrawable(R.drawable.bar_button)
            }
            val chart = View(ctx).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (c == 0) 0 else Ui.iconGray(c) or 0xFF000000.toInt()); setStroke(px(1f), Ui.LINE_STRONG) } }
            if (c == 0) chart.foreground = NoneMark(Ui.TEXT2)
            row.addView(chart, LinearLayout.LayoutParams(px(22f), px(22f)).apply { marginEnd = px(12f) })
            val tv = TextView(ctx).apply { text = name; textSize = 15f }
            row.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
            row.setOnClickListener { mark(c); onPick(c) }
            rows.add(c to tv)
            parent.addView(row)
        }
        mark(initial)
    }

    fun colorRow(parent: LinearLayout, color: Int, label: String = L.t("Farbe"), none: Boolean = false, onClick: () -> Unit): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(44f)
            background = ctx.getDrawable(R.drawable.bar_button)
            setOnClickListener { onClick() }
        }
        row.addView(TextView(ctx).apply { text = label; textSize = 15f; setTextColor(Ui.TEXT) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        // E-Ink Schwarz-Weiß: Farbe als Wort (man sieht sie ja nicht) und das Feld in Grau
        if (Ui.mono) row.addView(TextView(ctx).apply { text = if (none) L.t("Keine Füllung") else Ui.colorName(color); textSize = 15f; setTextColor(Ui.TEXT2) },
            LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(10f) })
        row.addView(View(ctx).apply {
            if (none) {
                // „Keine Füllung“: leerer Ring mit Schrägstrich statt einer Farbe
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0); setStroke(px(1f), Ui.LINE_STRONG) }
                foreground = NoneMark(Ui.TEXT2)
            } else {
                // halbdurchsichtige Farben (Füllung) so zeigen, wie sie auf dem Papier ankommen
                val shown = if (Ui.mono) Ui.iconGray(color) else onPaperColor(color)
                // dunkle Farben (Schwarz) bekommen einen hellen Ring (im hellen Design einen dunklen), sonst verschwinden sie auf der Fläche
                val dark = Color.luminance(shown or 0xFF000000.toInt()) < 0.08f
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(shown or 0xFF000000.toInt()); setStroke(px(if (dark) 1.5f else 1f), if (dark) (if (Ui.dark) 0x80EDEDED.toInt() else 0x80141415.toInt()) else Ui.LINE_STRONG) }
            }
        }, LinearLayout.LayoutParams(px(24f), px(24f)))
        row.addView(ImageView(ctx).apply { setImageResource(R.drawable.ic_goto); imageTintList = ColorStateList.valueOf(Ui.MUTED) },
            LinearLayout.LayoutParams(px(16f), px(16f)).apply { marginStart = px(8f) })
        parent.addView(row)
        return row
    }

    private fun showIme(e: EditText) {
        (ctx as? EditorActivity)?.imeWanted(true)
        // Android sperrt die Tastatur für Dialoge, die beim Öffnen noch kein Feld hatten (Formular, andere Rubrik der Einstellungen)
        val win = e.rootView; val lp = win.layoutParams as? android.view.WindowManager.LayoutParams
        val lock = android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        if (lp != null && lp.flags and lock != 0) {
            lp.flags = lp.flags and lock.inv()
            (ctx.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).updateViewLayout(win, lp)
        }
        askIme(e)
    }

    private fun hideIme(e: View) {
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        e.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) }
        // auf der Seite wird getippt (Tabelle gerade eingefügt, Rückfrage beantwortet …): dieses Feld behält Fokus und Tastatur
        if ((ctx as? EditorActivity)?.textEdit != null) return
        (ctx as? android.app.Activity)?.let { act ->
            act.currentFocus?.let { cf -> cf.clearFocus(); cf.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) } }
            act.window?.decorView?.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) }
        }
        (ctx as? EditorActivity)?.imeWanted(false)
    }

    private fun detachHidesIme(v: View) {
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {}
            override fun onViewDetachedFromWindow(view: View) {
                hideIme(view)
                view.post { hideIme(view) }
            }
        })
    }

    /** Tastatur bei Fokus/Antippen auch in Popups öffnen (im Editor ist IME sonst wegen Stift-Sperre aus). */
    fun bindIme(e: EditText) {
        // Handy quer: keine Vollbild-Eingabe (verdeckt den Dialog)
        e.imeOptions = e.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
        val prev = e.onFocusChangeListener
        e.setOnClickListener { showIme(e) }
        e.setOnFocusChangeListener { v, f ->
            prev?.onFocusChange(v, f)
            if (f) showIme(e)
        }
    }

    /** Schieber mit Beschriftung. [fmt] formatiert den Wert für die Anzeige. */
    fun slider(
        parent: LinearLayout, label: String, min: Float, max: Float, value: Float,
        log: Boolean, fmt: (Float) -> String, parse: ((String) -> Float?)? = null, onChange: (Float) -> Unit,
    ): SeekBar {
        val compact = ctx.resources.displayMetrics.widthPixels < px(420f)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(44f)
        }
        row.addView(TextView(ctx).apply { text = label; textSize = 15f; setTextColor(Ui.TEXT) },
            LinearLayout.LayoutParams(px(if (compact) 90f else 112f), LinearLayout.LayoutParams.WRAP_CONTENT))
        // Wert rechts ist ein Eingabefeld: antippen, Zahl tippen, fertig (Komma oder Punkt; „%“-Werte in Prozent)
        val v = EditText(ctx).apply {
            textSize = 14f; setTextColor(Ui.TEXT2); gravity = Gravity.END or Gravity.CENTER_VERTICAL; setText(fmt(value))
            fontFeatureSettings = "tnum"; isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            imeOptions = imeOptions or EditorInfo.IME_ACTION_DONE
            setPadding(px(8f), px(6f), px(8f), px(6f))
            background = GradientDrawable().apply { setColor(0); cornerRadius = 6 * d }
            setSelectAllOnFocus(true)
        }
        bindIme(v)
        lateinit var sb: SeekBar
        /** Getippter Wert (begrenzt) oder null, wenn keine Zahl dasteht. */
        fun typed(): Float? {
            val raw = v.text.toString()
            // eigene Schreibweise (z. B. Uhrzeit „20:00“): die Anzeige lässt sich nicht als einfache Zahl lesen
            if (parse != null) return parse(raw)?.coerceIn(min, max)
            val num = Regex("-?[0-9]+([.,][0-9]+)?").find(raw)?.value?.replace(',', '.')?.toFloatOrNull() ?: return null
            // Prozent-Schieber (Anzeige „… %“): getippte Zahl ist immer Prozent, auch ohne „%“ („50“ = 50 %)
            // am Höchstwert erkennen, ob es ein Prozent-Schieber ist (der Startwert kann z. B. „aus“ heißen)
            val pct = raw.contains('%') || fmt(value).contains('%') || fmt(max).contains('%')
            return (if (pct) num / 100f else num).coerceIn(min, max)
        }
        // Schreibweise wie getippt: wer „0.7“ eingibt, sieht danach „0.70“ und nicht „0,70“
        var usePoint = false
        fun shown(x: Float) = fmt(x).let { if (usePoint) it.replace(',', '.') else it }
        fun commitTyped() {
            val x = typed()
            if (v.text.contains('.')) usePoint = true else if (v.text.contains(',')) usePoint = false
            if (x != null) {
                sb.progress = if (log) ToolConfig.toSlider(x, min, max) else (((x - min) / (max - min)) * 1000).toInt()
                onChange(x)
                v.setText(shown(x))
            } else v.setText(fmt(if (log) ToolConfig.fromSlider(sb.progress, min, max) else min + (max - min) * sb.progress / 1000f))
        }
        // schon beim Tippen übernehmen: sonst gilt der alte Wert, wenn man danach direkt einen Knopf drückt
        v.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) {
                if (!v.hasFocus()) return
                val x = typed() ?: return
                sb.progress = if (log) ToolConfig.toSlider(x, min, max) else (((x - min) / (max - min)) * 1000).toInt()
                onChange(x)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        v.setOnEditorActionListener { tv, a, ev ->
            // „Fertig“ auf der Bildschirmtastatur oder Enter auf einer echten Tastatur
            if (a == EditorInfo.IME_ACTION_DONE || (a == EditorInfo.IME_NULL && ev?.action == android.view.KeyEvent.ACTION_DOWN)) {
                commitTyped(); tv.clearFocus()
                hideIme(tv)
                true
            } else false
        }
        v.setOnFocusChangeListener { _, f ->
            v.background = GradientDrawable().apply { setColor(if (f) Ui.TILE else 0); cornerRadius = 6 * d; if (f) setStroke(px(1f), Ui.LINE_STRONG) }
            if (f) showIme(v) else { commitTyped(); hideIme(v) }
        }
        v.setOnClickListener { showIme(v) }
        sb = SeekBar(ctx).apply {
            this.max = 1000
            progress = if (log) ToolConfig.toSlider(value, min, max) else (((value - min) / (max - min)) * 1000).toInt()
            progressTintList = ColorStateList.valueOf(Ui.ACCENT)
            thumbTintList = ColorStateList.valueOf(Ui.TEXT)
            progressBackgroundTintList = ColorStateList.valueOf(Ui.RAISED)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val x = if (log) ToolConfig.fromSlider(p, min, max) else min + (max - min) * p / 1000f
                    v.setText(shown(x))
                    onChange(x)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        row.addView(sb, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(v, LinearLayout.LayoutParams(px(if (compact) 72f else 84f), LinearLayout.LayoutParams.WRAP_CONTENT))
        parent.addView(row)
        return sb
    }

    fun switchRow(parent: LinearLayout, label: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit): Switch {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(48f)
            setPadding(0, px(4f), 0, px(4f))
        }
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(ctx).apply { text = label; textSize = 15f; setTextColor(Ui.TEXT) })
        if (sub != null) texts.addView(TextView(ctx).apply { text = sub; textSize = 13f; setTextColor(Ui.MUTED) })
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = px(12f) })
        val sw = Switch(ctx).apply {
            isChecked = checked
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(Ui.TEXT, Ui.TEXT2))
            trackTintList = ColorStateList(states, intArrayOf(Ui.ACCENT, Ui.RAISED))
            setOnCheckedChangeListener { _, b -> onChange(b) }
        }
        row.addView(sw)
        row.setOnClickListener { sw.toggle() }
        parent.addView(row)
        return sw
    }

    /** Mehrfachauswahl als Chips (je Zeile [perRow]): an = Flächenstufe + Haarlinie + Haken. */
    fun chips(parent: LinearLayout, labels: List<String>, on: Set<Int>, perRow: Int = 3, onToggle: (Int, Boolean) -> Unit) {
        val state = on.toMutableSet()
        var row: LinearLayout? = null
        labels.forEachIndexed { i, l ->
            // nicht an der Textgrundlinie ausrichten: ein umbrechender Text schob sonst seinen Knopf nach unten
            if (i % perRow == 0) { row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }; parent.addView(row) }
            val chip = TextView(ctx).apply {
                text = l; textSize = 14f; gravity = Gravity.CENTER; maxLines = 1
                // passt der Text nicht (schmaler Bildschirm), wird die Schrift kleiner statt umzubrechen
                setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                setPadding(px(6f), 0, px(6f), 0)
            }
            fun style() {
                val sel = i in state
                chip.setTextColor(if (sel) Ui.TEXT else Ui.MUTED)
                chip.background = GradientDrawable().apply {
                    setColor(if (sel) (Ui.ACCENT and 0xFFFFFF) or 0x2E000000 else Ui.TILE); cornerRadius = 8 * d
                    setStroke(px(if (sel) 1.5f else 1f), if (sel) Ui.ACCENT else Ui.LINE)
                }
            }
            style()
            chip.setOnClickListener { val now = i !in state; if (now) state.add(i) else state.remove(i); style(); onToggle(i, now) }
            row!!.addView(chip, LinearLayout.LayoutParams(0, px(40f), 1f).apply { setMargins(0, px(4f), if (i % perRow == perRow - 1) 0 else px(8f), px(4f)) })
        }
        row?.let { r -> while (r.childCount < perRow) r.addView(View(ctx), LinearLayout.LayoutParams(0, px(40f), 1f).apply { if (r.childCount < perRow - 1) marginEnd = px(8f) }) }
    }

    /** Einfachauswahl als Kacheln (je Zeile [perRow]): gewählt = Flächenstufe + Haarlinie. */
    fun choice(parent: LinearLayout, labels: List<String>, selected: Int, perRow: Int = 3, onPick: (Int) -> Unit) {
        var cur = selected
        val cells = ArrayList<TextView>()
        fun style() = cells.forEachIndexed { i, c ->
            val sel = i == cur
            c.setTextColor(if (sel) Ui.TEXT else Ui.TEXT2)
            c.typeface = if (sel) medium else android.graphics.Typeface.DEFAULT
            c.background = GradientDrawable().apply {
                setColor(if (sel) Ui.RAISED else Ui.TILE); cornerRadius = 8 * d
                setStroke(px(if (sel) 1.5f else 1f), if (sel) Ui.ACCENT else Ui.LINE)
            }
        }
        var row: LinearLayout? = null
        labels.forEachIndexed { i, l ->
            if (i % perRow == 0) { row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }; parent.addView(row) }
            val cell = TextView(ctx).apply {
                text = l; textSize = 14f; gravity = Gravity.CENTER; maxLines = 1 // (mit isSingleLine verkleinert Android die Schrift nie)
                ellipsize = android.text.TextUtils.TruncateAt.END
                setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                setPadding(px(6f), 0, px(6f), 0)
                setOnClickListener { if (cur != i) { cur = i; style(); onPick(i) } }
            }
            cells.add(cell)
            row!!.addView(cell, LinearLayout.LayoutParams(0, px(40f), 1f).apply { setMargins(0, px(4f), if (i % perRow == perRow - 1) 0 else px(8f), px(4f)) })
        }
        row?.let { r -> while (r.childCount < perRow) r.addView(View(ctx), LinearLayout.LayoutParams(0, px(40f), 1f).apply { if (r.childCount < perRow - 1) marginEnd = px(8f) }) }
        style()
    }

    /** Segmente: aktive Wahl = Flächenstufe mit Haarlinie, kein Farbfeld. */
    /**
     * Seitenformat wählen: oben die Formate, darunter die Reiter Hochformat/Querformat.
     * [withSame]: zusätzlich „Wie diese Seite“ (dann ist [startName] null). Liefert (Name oder null, quer).
     */
    fun sizePicker(parent: LinearLayout, startName: String?, startLandscape: Boolean, withSame: Boolean): () -> Pair<String?, Boolean> {
        val names = (if (withSame) listOf("Wie diese") else emptyList()) + PdfMaker.BASES.keys
        var idx = if (startName == null) 0 else names.indexOf(startName).coerceAtLeast(0)
        var land = startLandscape
        val tabs = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun showTabs() {
            tabs.removeAllViews()
            val same = withSame && idx == 0
            val square = names[idx] == "Quadrat"
            if (!same && !square) segmented(tabs, listOf(L.t("Hochformat"), L.t("Querformat")), if (land) 1 else 0) { land = it == 1 }
        }
        choice(parent, names.map { L.t(it) }, idx, perRow = 4) { idx = it; showTabs() }
        parent.addView(tabs)
        showTabs()
        return { (if (withSame && idx == 0) null else names[idx]) to land }
    }

    fun segmented(parent: LinearLayout, labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false
            setPadding(px(4f), px(4f), px(4f), px(4f))
            background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 12 * d }
        }
        val btns = ArrayList<TextView>()
        fun style(sel: Int) = btns.forEachIndexed { i, b ->
            val on = i == sel
            b.setTextColor(if (on) Ui.TEXT else Ui.TEXT2)
            b.background = if (on) GradientDrawable().apply { setColor(Ui.RAISED); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE_STRONG) } else null
        }
        labels.forEachIndexed { i, l ->
            val b = TextView(ctx).apply {
                text = l; textSize = 13f; gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                setAutoSizeTextTypeUniformWithConfiguration(8, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                setPadding(px(4f), px(8f), px(4f), px(8f))
                setOnClickListener { style(i); onPick(i) }
            }
            btns.add(b)
            row.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        style(selected)
        parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f); bottomMargin = px(8f) })
    }

    /** Knopf: [primary] = helles Papierweiß mit dunkler Schrift (eine Hauptaktion pro Panel), sonst ruhig. */
    /** Auswahlfeld „Text ▾“: antippen zeigt die Liste. */
    fun dropdown(label: String, items: List<String>, size: Float = 15f, selected: Int = -1, pick: (Int) -> Unit) = TextView(ctx).apply {
        text = "$label  ▾"; textSize = size; setTextColor(Ui.TEXT); gravity = Gravity.CENTER_VERTICAL; maxLines = 1
        background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 10 * d; setStroke(px(1f), Ui.LINE_STRONG) }
        foreground = ctx.getDrawable(R.drawable.bar_button)
        setPadding(px(12f), px(7f), px(12f), px(7f))
        setOnClickListener { v ->
            // eigene Liste im App-Stil (das Android-Menü ist dunkel und holt die Statusleiste herein); lange Listen scrollen
            lateinit var pw: android.widget.PopupWindow
            val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(6f), px(6f), px(6f), px(6f)) }
            val picked = if (selected in items.indices) selected else items.indexOf(label)
            items.forEachIndexed { i, s ->
                val chosen = i == picked
                list.addView(TextView(ctx).apply {
                    text = s; textSize = 16f; gravity = Gravity.CENTER_VERTICAL
                    setTextColor(if (chosen) Ui.ACCENT_TEXT else Ui.TEXT)
                    setPadding(px(14f), 0, px(24f), 0)
                    background = if (chosen) android.graphics.drawable.LayerDrawable(arrayOf(
                        GradientDrawable().apply { setColor((Ui.ACCENT and 0xFFFFFF) or 0x2E000000); cornerRadius = 8 * d },
                        ctx.getDrawable(R.drawable.bar_button))) else ctx.getDrawable(R.drawable.bar_button)
                    setOnClickListener { pw.dismiss(); pick(i) }
                }, LinearLayout.LayoutParams(-1, px(40f)))
            }
            val scroll = android.widget.ScrollView(ctx).apply {
                addView(list)
                background = GradientDrawable().apply { setColor(Ui.PANEL); cornerRadius = 12 * d; setStroke(px(1f), Ui.LINE_STRONG) }
            }
            list.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val maxH = (v.rootView.height * 0.6f).toInt()
            pw = android.widget.PopupWindow(scroll, maxOf(v.width, list.measuredWidth), minOf(list.measuredHeight, maxH), false).apply {
                elevation = 10 * d; isOutsideTouchable = true
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            }
            (ctx as? EditorActivity)?.keepImmersive(scroll)
            pw.showAsDropDown(v)
            // gewählten Eintrag gleich sichtbar
            picked.takeIf { it > 3 }?.let { i -> scroll.post { scroll.scrollTo(0, px(40f) * (i - 2)) } }
        }
    }

    fun button(parent: LinearLayout, label: String, primary: Boolean = false, onClick: () -> Unit): TextView {
        val b = TextView(ctx).apply {
            text = label; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(if (primary) Ui.PRIMARY_TEXT else Ui.TEXT)
            if (primary) typeface = medium
            background = GradientDrawable().apply {
                setColor(if (primary) Ui.TEXT else Ui.TILE); cornerRadius = 10 * d
                if (!primary) setStroke(px(1f), Ui.LINE)
            }
            foreground = ctx.getDrawable(R.drawable.bar_button)
            setOnClickListener { onClick() }
        }
        parent.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(44f)).apply { topMargin = px(12f) })
        return b
    }

    /** Kachel-Reihe: gleich breite Kacheln, Icon in Textfarbe, kurzes Label. */
    fun tiles(parent: LinearLayout, items: List<Triple<Int, String, () -> Unit>>) {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        items.forEachIndexed { i, (icon, label, f) ->
            if (icon == 0) { row.addView(View(ctx), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) marginStart = px(8f) }); return@forEachIndexed }
            val t = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(px(4f), px(12f), px(4f), px(12f))
                background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 12 * d; setStroke(px(1f), Ui.LINE) }
                foreground = ctx.getDrawable(R.drawable.bar_button)
                setOnClickListener { f() }
            }
            val colored = runCatching { ctx.resources.getResourceEntryName(icon).startsWith("ic_c_") }.getOrDefault(false)
            t.addView(ImageView(ctx).apply { setImageResource(icon); if (!colored) imageTintList = ColorStateList.valueOf(Ui.TEXT) },
                LinearLayout.LayoutParams(px(if (colored) 32f else 20f), px(if (colored) 32f else 20f)))
            t.addView(TextView(ctx).apply {
                text = label; textSize = 12f; setTextColor(Ui.TEXT2); gravity = Gravity.CENTER
                setPadding(0, px(8f), 0, 0)
                // große Systemschrift: ein einzelnes Wort wird kleiner, statt mitten im Wort umzubrechen
                maxLines = if (label.any { it == ' ' || it == '-' }) 2 else 1
                if (maxLines == 1) setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }, LinearLayout.LayoutParams(-1, -2))
            row.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (i > 0) marginStart = px(8f)
            })
        }
        parent.addView(row)
    }

    /** Menüzeile: Icon (18 dp, ruhig) + Label + optional Meta rechts. */
    fun listRow(parent: LinearLayout, icon: Int, label: String, meta: String? = null, onClick: () -> Unit): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(44f)
            setPadding(px(8f), 0, px(8f), 0)
            background = ctx.getDrawable(R.drawable.bar_button)
            setOnClickListener { onClick() }
        }
        // Löschen ist immer rot – auf einen Blick zu erkennen
        val danger = icon == R.drawable.ic_delete
        row.addView(ImageView(ctx).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(if (danger) Ui.NEGATIVE else Ui.TEXT2) },
            LinearLayout.LayoutParams(px(18f), px(18f)))
        // („…“ nie allein in die zweite Zeile)
        val title = TextView(ctx).apply { text = label.replace(" …", "\u00A0…"); textSize = 15f; setTextColor(if (danger) Ui.NEGATIVE else Ui.TEXT); setPadding(px(12f), 0, px(12f), 0) }
        // längere Zusatztexte unter den Namen statt rechts abgeschnitten („Finger schiebe…n tut der Stift“)
        if (meta != null && meta.length > 22) {
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(6f), 0, px(6f)) }
            col.addView(title)
            col.addView(TextView(ctx).apply { text = meta; textSize = 12.5f; setTextColor(Ui.MUTED); setPadding(px(12f), px(1f), px(12f), 0) })
            row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(-8f), 0, px(-8f), 0) })
            return row
        }
        row.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (meta != null) row.addView(TextView(ctx).apply {
            text = meta; textSize = 13f; setTextColor(Ui.MUTED); fontFeatureSettings = "tnum"
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; maxWidth = px(170f)
        })
        parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(-8f), 0, px(-8f), 0) })
        return row
    }

    /** Kleiner dunkler Dialog im gleichen Stil wie die Panels (statt heller System-Dialoge). */
    fun dialog(title: String, sub: String? = null, width: Int = 400, build: (LinearLayout, () -> Unit) -> Unit): android.app.AlertDialog {
        val card = card(width)
        lateinit var dlg: android.app.AlertDialog
        val dismiss = { hideIme(card); dlg.dismiss() }
        header(card, title, sub = sub, onClose = dismiss)
        build(card, dismiss)
        detachHidesIme(card)
        dlg = android.app.AlertDialog.Builder(ctx).setView(scrolling(card)).create()
        showCentered(dlg, card.layoutParams.width)
        return dlg
    }

    /**
     * Langer Inhalt: Panel mit Rollbalken am eigenen Rand (nicht am Bildschirmrand daneben), höchstens so hoch,
     * dass oben und unten Rand bleibt. Das Panel-Aussehen wandert dazu vom Inhalt auf den Rollbereich.
     */
    fun scrolling(card: LinearLayout): View {
        val maxH = ctx.resources.displayMetrics.heightPixels - px(96f)
        val scroll = object : android.widget.ScrollView(ctx) {
            // höchstens maxH – und nie höher als das Fenster erlaubt (bei offener Tastatur setzt showCentered() es kleiner)
            override fun onMeasure(w: Int, h: Int) {
                val given = MeasureSpec.getSize(h)
                val limit = if (MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED || given <= 0) maxH else minOf(maxH, given)
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }
        scroll.background = card.background; card.background = null
        scroll.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND; scroll.clipToOutline = true
        scroll.scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
        scroll.addView(card, FrameLayout.LayoutParams(card.layoutParams.width, FrameLayout.LayoutParams.WRAP_CONTENT))
        return scroll
    }

    /** Dialog genau so breit wie sein Panel, in der Mitte des Bildschirms. */
    fun showCentered(dlg: android.app.AlertDialog, width: Int) {
        dlg.window?.setBackgroundDrawable(GradientDrawable().apply { setColor(0) })
        // Tastatur offen: Dialog schrumpft und scrollt, statt dass sie Knöpfe verdeckt
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // Vollbild der Activity übernehmen, sonst erscheint die Statusleiste, solange der Dialog offen ist
        @Suppress("DEPRECATION")
        (ctx as? android.app.Activity)?.window?.decorView?.systemUiVisibility?.let { dlg.window?.decorView?.systemUiVisibility = it }
        // erst ohne Fokus zeigen, Fokus nach dem ersten Zeichnen: sonst kommt die Systemleiste kurz herunter
        dlg.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        dlg.show()
        dlg.window?.decorView?.post { if (dlg.isShowing) dlg.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) }
        dlg.window?.setLayout(width, android.view.WindowManager.LayoutParams.WRAP_CONTENT)
        dlg.window?.setGravity(Gravity.CENTER)
        // Vollbild (Statusleiste aus): Android verkleinert den Dialog bei offener Tastatur nicht von selbst.
        // Dann oben anordnen und auf den sichtbaren Teil begrenzen (scrolling() misst danach neu).
        val win = dlg.window ?: return
        val dv = win.decorView
        val r = android.graphics.Rect()
        var imeOpen = false
        lateinit var check: Runnable
        fun update() {
            if (!dlg.isShowing) return
            // am Fenster der App messen: der Dialog selbst meldet je nach eigener Größe mal mehr, mal weniger Platz und sprang hin und her
            ((ctx as? android.app.Activity)?.window?.decorView ?: dv).getWindowVisibleDisplayFrame(r)
            val screenH = ctx.resources.displayMetrics.heightPixels
            val open = r.height() in 1 until (screenH * 0.8f).toInt()
            // offen: oben über der Tastatur, Fensterhöhe = sichtbarer Teil (Inhalt scrollt); zu: wieder so groß wie der Inhalt.
            // Auch während die Tastatur noch hochfährt nachziehen – sonst bleibt die Höhe vom ersten Bild und der Rest liegt unter der Tastatur
            val lp = win.attributes
            val wantY = if (open) r.top + px(8f) else 0
            val wantH = if (open) (r.height() - px(16f)).coerceAtLeast(px(160f)) else android.view.WindowManager.LayoutParams.WRAP_CONTENT
            if (open != imeOpen || lp.y != wantY || lp.height != wantH) {
                imeOpen = open
                lp.gravity = if (open) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.CENTER
                lp.y = wantY; lp.height = wantH
                win.attributes = lp
            }
            // im Vollbild meldet Android das Zuklappen der Tastatur dem Dialog nicht – solange sie offen ist, nachsehen
            dv.removeCallbacks(check)
            if (imeOpen) dv.postDelayed(check, 300)
        }
        check = Runnable { update() }
        dv.viewTreeObserver.addOnGlobalLayoutListener { update() }
    }

    /** Eine Rubrik im breiten Dialog: Symbol, Name und ihr Inhalt. */
    class Page(val icon: Int, val title: String, val build: (LinearLayout, () -> Unit) -> Unit)

    /** Breiter Dialog mit Rubriken: links die Liste, rechts der Inhalt (schmaler Bildschirm: Rubriken als Reihe oben). */
    fun paged(title: String, pages: List<Page>, start: Int = 0, onPage: (Int) -> Unit = {}): android.app.AlertDialog {
        val dm = ctx.resources.displayMetrics
        val sw = dm.widthPixels / d; val sh = dm.heightPixels / d
        val wide = sw >= 600f
        val w = minOf(if (wide) 720f else 440f, sw - 32f)
        // feste Höhe: der Dialog springt beim Wechsel der Rubrik nicht
        val h = minOf(if (wide) 420f else 400f, sh - (if (wide) 180f else 240f)).coerceAtLeast(180f)
        val card = card(w.toInt())
        lateinit var dlg: android.app.AlertDialog
        val dismiss = { hideIme(card); dlg.dismiss() }
        header(card, title, onClose = dismiss)
        detachHidesIme(card)
        val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(8f), 0, px(8f), px(8f)) }
        val scroll = android.widget.ScrollView(ctx).apply { addView(content, FrameLayout.LayoutParams(-1, -2)) }
        val rail = LinearLayout(ctx).apply { orientation = if (wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL }
        val items = ArrayList<LinearLayout>()
        var cur = -1
        fun show(i: Int) {
            if (i == cur) return
            cur = i
            items.forEachIndexed { k, it ->
                val sel = k == i
                it.background = if (sel) GradientDrawable().apply { setColor(Ui.RAISED); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE_STRONG) }
                else ctx.getDrawable(R.drawable.bar_button)
                (it.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(if (sel) Ui.ACCENT_TEXT else Ui.TEXT2)
                (it.getChildAt(1) as TextView).apply { setTextColor(if (sel) Ui.TEXT else Ui.TEXT2); typeface = if (sel) medium else android.graphics.Typeface.DEFAULT }
            }
            content.removeAllViews(); scroll.scrollTo(0, 0)
            pages[i].build(content, dismiss)
            onPage(i)
        }
        pages.forEachIndexed { i, p ->
            val item = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(px(12f), 0, px(14f), 0)
                setOnClickListener { show(i) }
            }
            item.addView(ImageView(ctx).apply { setImageResource(p.icon) }, LinearLayout.LayoutParams(px(18f), px(18f)))
            item.addView(TextView(ctx).apply { text = p.title; textSize = 15f; isSingleLine = true; setPadding(px(if (wide) 12f else 8f), 0, 0, 0) })
            items.add(item)
            rail.addView(item, if (wide) LinearLayout.LayoutParams(-1, px(44f)).apply { bottomMargin = px(2f) }
                else LinearLayout.LayoutParams(-2, px(40f)).apply { marginEnd = px(4f) })
        }
        if (wide) {
            val body = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            body.addView(rail, LinearLayout.LayoutParams(px(184f), -2))
            body.addView(View(ctx).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams(px(1f), -1).apply { marginStart = px(16f); marginEnd = px(12f) })
            body.addView(scroll, LinearLayout.LayoutParams(0, px(h), 1f))
            card.addView(body)
        } else {
            card.addView(android.widget.HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(rail) })
            card.addView(scroll, LinearLayout.LayoutParams(-1, px(h)))
        }
        show(start.coerceIn(0, pages.size - 1))
        dlg = android.app.AlertDialog.Builder(ctx).setView(card).create()
        showCentered(dlg, px(w))
        return dlg
    }

    /** Eingabe im Feld-Stil (erhöhte Fläche + Haarlinie) statt Android-Unterstrich – überall gleich. */
    fun styleInput(e: EditText) {
        e.setTextColor(Ui.TEXT); e.setHintTextColor(Ui.MUTED)
        e.background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE) }
        e.setPadding(px(12f), px(10f), px(12f), px(10f))
        bindIme(e)
    }

    /** Eingabefeld: Label darüber, erhöhte Fläche mit Haarlinie. */
    fun field(parent: LinearLayout, label: String, value: String, hint: String = "", type: Int = InputType.TYPE_CLASS_TEXT): EditText {
        label(parent, label)
        val e = EditText(ctx).apply {
            setText(value); this.hint = hint; inputType = type; isSingleLine = true
            textSize = 15f; setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED)
            setPadding(px(12f), 0, px(12f), 0)
            background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE) }
        }
        parent.addView(e, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(44f)))
        bindIme(e)
        return e
    }

    /** Der Dialog fragt nur nach diesem Text: Antippen markiert ihn, Enter = [ok]. Die Tastatur geht nie von selbst auf (Wunsch seit 0.26.6). */
    fun okOnEnter(e: EditText, ok: View) {
        e.setSelectAllOnFocus(true)
        e.setOnEditorActionListener { _, _, ev -> if (ev == null || ev.action == android.view.KeyEvent.ACTION_DOWN) ok.performClick(); true }
    }

    /** Kurzer Warte-Hinweis (statt hellem ProgressDialog). */
    fun busy(msg: String): android.app.AlertDialog {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(20f), px(16f), px(24f), px(16f))
            background = GradientDrawable().apply { setColor(Ui.PANEL); cornerRadius = 16 * d; setStroke(px(1f), Ui.LINE) }
        }
        row.addView(android.widget.ProgressBar(ctx).apply { indeterminateTintList = ColorStateList.valueOf(Ui.TEXT2) }, LinearLayout.LayoutParams(px(24f), px(24f)))
        row.addView(TextView(ctx).apply { text = msg; textSize = 15f; setTextColor(Ui.TEXT); setPadding(px(16f), 0, 0, 0) })
        // Fenster ist so breit wie ein Dialog, der Hinweis selbst nur so breit wie sein Text
        val holder = FrameLayout(ctx).apply { addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)) }
        val dlg = android.app.AlertDialog.Builder(ctx).setView(holder).setCancelable(false).create()
        dlg.window?.setBackgroundDrawable(GradientDrawable().apply { setColor(0) })
        // wie showCentered(): Vollbild der Activity übernehmen, erst ohne Fokus zeigen – sonst holt der Dialog die Systemleisten zurück
        @Suppress("DEPRECATION")
        (ctx as? android.app.Activity)?.window?.decorView?.systemUiVisibility?.let { dlg.window?.decorView?.systemUiVisibility = it }
        dlg.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        dlg.show()
        dlg.window?.decorView?.post { if (dlg.isShowing) dlg.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) }
        return dlg
    }

    /** Ja/Nein-Frage im Panel-Stil: zwei gleich breite Knöpfe, Abbrechen links, Aktion rechts (wie alle Dialoge). */
    fun confirm(title: String, message: String, yes: String, no: String = L.t("Abbrechen"), danger: Boolean = false, onYes: () -> Unit): android.app.AlertDialog =
        dialog(title) { c, close ->
            c.addView(TextView(ctx).apply { text = message; textSize = 15f; setTextColor(Ui.TEXT2); setLineSpacing(0f, 1.25f) })
            buttonRow(c, no, { close() }, yes, danger) { close(); onYes() }
        }

    /** Zwei Knöpfe nebeneinander: links zweitrangig, rechts die Hauptaktion (bei [danger] rot). */
    fun buttonRow(parent: LinearLayout, left: String, onLeft: () -> Unit, right: String, danger: Boolean = false, onRight: () -> Unit) {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        val l = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val r = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        row.addView(l, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = px(8f) })
        row.addView(r, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        button(l, left) { onLeft() }
        button(r, right, primary = !danger) { onRight() }.apply {
            if (danger) {
                setTextColor(if (Color.luminance(Ui.NEGATIVE or 0xFF000000.toInt()) > 0.18f) 0xFF141415.toInt() else 0xFFFFFFFF.toInt()); typeface = medium
                background = GradientDrawable().apply { setColor(Ui.NEGATIVE); cornerRadius = 10 * d }
            }
        }
        parent.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4f) })
    }

    /**
     * Farbwähler: Farbring + Sättigung/Helligkeit-Feld, Hex-Eingabe, Vorgaben.
     * Ändert live; [onPick] wird bei jeder Änderung gerufen.
     */
    fun colorPicker(parent: LinearLayout, initial: Int, presets: IntArray, onPick: (Int) -> Unit) {
        if (Ui.mono) { namedColors(parent, initial, presets, onPick); return }
        val hexRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val hex = EditText(ctx).apply {
            setText(if (initial == 0) "" else String.format("#%06X", initial and 0xFFFFFF))   // 0 = keine Farbe
            setTextColor(Ui.TEXT); textSize = 15f
            typeface = android.graphics.Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            imeOptions = imeOptions or EditorInfo.IME_ACTION_DONE
            backgroundTintList = ColorStateList.valueOf(Ui.LINE_STRONG)
        }
        bindIme(hex)
        val sample = View(ctx)
        fun showSample(c: Int) { sample.background = GradientDrawable().apply { setColor(onPaperColor(c)); cornerRadius = 8 * d; setStroke(px(1.5f), Ui.TEXT2) } }
        showSample(initial)
        hexRow.addView(hex, LinearLayout.LayoutParams(px(120f), LinearLayout.LayoutParams.WRAP_CONTENT))
        hexRow.addView(sample, LinearLayout.LayoutParams(0, px(32f), 1f).apply { marginStart = px(16f) })
        parent.addView(hexRow)

        lateinit var wheel: ColorWheel
        var fromWheel = false
        wheel = ColorWheel(ctx, initial) { c ->
            fromWheel = true
            hex.setText(String.format("#%06X", c and 0xFFFFFF))
            fromWheel = false
            showSample(c); onPick(c)
        }
        parent.addView(wheel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(180f)).apply { topMargin = px(12f) })
        hex.setOnEditorActionListener { _, _, _ ->
            val c = runCatching { Color.parseColor(hex.text.toString().trim().let { if (it.startsWith("#")) it else "#$it" }) }.getOrNull()
            if (c != null && !fromWheel) { wheel.setColor(c); showSample(c); onPick(c) }
            hex.clearFocus(); hideIme(hex)
            false
        }
        label(parent, L.t("Vorgaben"))
        colors(parent, presets, initial) { c -> wheel.setColor(c); hex.setText(String.format("#%06X", c and 0xFFFFFF)); showSample(c); onPick(c) }
    }
}

/** Farbring (Farbton) links + Feld (Sättigung × Helligkeit) rechts. */
class ColorWheel(context: Context, initial: Int, private val onChange: (Int) -> Unit) : View(context) {
    private val d = resources.displayMetrics.density
    private val hsv = FloatArray(3).also { Color.colorToHSV(initial, it) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    // doppelter Marker (dunkler Rand + weißer Kern): sichtbar auch auf weißem Feld und auf hellem Gelb
    private val markerEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99000000.toInt(); strokeWidth = 5.5f * d }
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 3 * d }
    private val sq = RectF()
    private var cx = 0f; private var cy = 0f; private var rOut = 0f; private var rIn = 0f
    private var dragRing = false

    fun setColor(c: Int) { Color.colorToHSV(c, hsv); invalidate() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        rOut = h / 2f - 4 * d; rIn = rOut * 0.62f
        cx = rOut + 4 * d; cy = h / 2f
        val hues = IntArray(13) { Color.HSVToColor(floatArrayOf(it * 30f, 1f, 1f)) }
        ring.shader = SweepGradient(cx, cy, hues, null)
        ring.strokeWidth = rOut - rIn
        sq.set(cx + rOut + 20 * d, 4 * d, w - 4 * d, h - 4 * d)
    }

    override fun onDraw(c: Canvas) {
        c.drawCircle(cx, cy, (rOut + rIn) / 2, ring)
        // Feld: Farbton, dann Weiß→transparent (Sättigung), dann transparent→Schwarz (Helligkeit)
        fill.shader = null; fill.color = Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f))
        c.drawRoundRect(sq, 6 * d, 6 * d, fill)
        fill.shader = LinearGradient(sq.left, 0f, sq.right, 0f, Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawRoundRect(sq, 6 * d, 6 * d, fill)
        fill.shader = LinearGradient(0f, sq.top, 0f, sq.bottom, 0x00000000, Color.BLACK, Shader.TileMode.CLAMP)
        c.drawRoundRect(sq, 6 * d, 6 * d, fill)
        fill.shader = null
        val a = Math.toRadians(hsv[0].toDouble())
        val rm = (rOut + rIn) / 2
        val rx = cx + rm * cos(a).toFloat(); val ry = cy + rm * sin(a).toFloat(); val rr = (rOut - rIn) / 2 - 2 * d
        c.drawCircle(rx, ry, rr, markerEdge); c.drawCircle(rx, ry, rr, marker)
        val sx = sq.left + hsv[1] * sq.width(); val sy = sq.top + (1 - hsv[2]) * sq.height()
        c.drawCircle(sx, sy, 9 * d, markerEdge); c.drawCircle(sx, sy, 9 * d, marker)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        if (e.actionMasked == MotionEvent.ACTION_DOWN) dragRing = hypot(e.x - cx, e.y - cy) < rOut + 12 * d
        if (dragRing) {
            var deg = Math.toDegrees(atan2((e.y - cy).toDouble(), (e.x - cx).toDouble())).toFloat()
            if (deg < 0) deg += 360f
            hsv[0] = deg
        } else {
            hsv[1] = ((e.x - sq.left) / sq.width()).coerceIn(0f, 1f)
            hsv[2] = 1f - ((e.y - sq.top) / sq.height()).coerceIn(0f, 1f)
        }
        invalidate()
        onChange(Color.HSVToColor(hsv))
        return true
    }
}

/**
 * Vorschau-Strich auf „Papier“: zeigt Breite, Deckkraft und Druckverlauf so,
 * wie sie auf der Seite ankommen (Seite bei 100 %).
 */
class StrokePreview(context: Context, private val cfg: ToolConfig, var marker: Boolean) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.PAPER }
    private val rect = RectF()
    var style: ToolStyle = cfg.pen
    private val pxPerPt get() = resources.displayMetrics.xdpi / 72f

    init {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (84 * d).toInt()).apply {
            bottomMargin = (6 * d).toInt()
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        c.drawRoundRect(rect, 14 * d, 14 * d, paper)
        val n = 90
        val x0 = 28 * d; val x1 = w - 28 * d
        if (marker) {
            paint.color = if (Ui.mono) Ui.iconGray(style.color) else style.color; paint.alpha = DocumentView.MARKER_ALPHA
            paint.blendMode = BlendMode.MULTIPLY
            paint.strokeWidth = style.widthPt * pxPerPt
            val p = Path()
            for (i in 0..n) {
                val t = i / n.toFloat()
                val x = x0 + (x1 - x0) * t; val y = h / 2 + sin(t * 2 * PI).toFloat() * h * 0.12f
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            c.drawPath(p, paint)
            return
        }
        paint.blendMode = null
        paint.color = (if (Ui.mono) Ui.iconGray(style.color) else style.color) or 0xFF000000.toInt()
        val alpha = (style.opacity * 255).toInt()
        if (alpha < 255) c.saveLayerAlpha(0f, 0f, w, h, alpha)
        var px = 0f; var py = 0f
        for (i in 0..n) {
            val t = i / n.toFloat()
            val x = x0 + (x1 - x0) * t
            val y = h / 2 + sin(t * 2 * PI).toFloat() * h * 0.22f
            // Druck schwillt an und ab: leicht -> fest -> leicht
            val pressure = sin(t * PI).toFloat()
            val raw = cfg.pLo + (cfg.pHi - cfg.pLo) * pressure
            if (i > 0) {
                paint.strokeWidth = cfg.penWidth(style, raw, true) * pxPerPt
                c.drawLine(px, py, x, y, paint)
            }
            px = x; py = y
        }
        if (alpha < 255) c.restore()
    }
}

/**
 * Druck-Kalibrierung: man schreibt ein paar Wörter so, wie man immer schreibt.
 * Wir messen den eigenen Druckbereich (5.–95. Perzentil) und dehnen ihn auf 0..1 —
 * dann bringt leichter Druck dünne und fester Druck dicke Linien, egal welcher Stift.
 */
class CalibrationPad(context: Context, private val cfg: ToolConfig, private val onSample: (Float, Boolean) -> Unit) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.PAPER }
    private val meter = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ACCENT }
    private val rect = RectF()
    private val segs = ArrayList<FloatArray>()
    private var lx = 0f; private var ly = 0f
    private var lastP = 0f
    val samples = ArrayList<Float>()
    /** Nach jedem Strich (Stift oder Finger abgehoben). */
    var onStrokeEnd: (() -> Unit)? = null
    private val pxPerPt get() = resources.displayMetrics.xdpi / 72f

    init {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (190 * d).toInt()).apply { topMargin = (8 * d).toInt() }
    }

    fun clear() { segs.clear(); invalidate() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        // Handballen zuerst aufgelegt: der Stift ist dann nicht Finger 0 – ihn suchen, sonst zählt der Ballen statt des Stifts
        val i = (0 until e.pointerCount).firstOrNull { e.getToolType(it) == MotionEvent.TOOL_TYPE_STYLUS } ?: 0
        val stylus = e.getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS
        parent?.requestDisallowInterceptTouchEvent(true)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lx = e.getX(i); ly = e.getY(i) }
            MotionEvent.ACTION_POINTER_DOWN -> if (stylus && e.actionIndex == i) { lx = e.getX(i); ly = e.getY(i) }
            MotionEvent.ACTION_MOVE -> {
                for (h in 0 until e.historySize) add(e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalPressure(i, h), stylus)
                add(e.getX(i), e.getY(i), e.getPressure(i), stylus)
                invalidate()
            }
            // abgebrochene Striche (z. B. Handballen-Erkennung) auch auswerten
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onStrokeEnd?.invoke()
            MotionEvent.ACTION_POINTER_UP -> if (stylus && e.actionIndex == i) onStrokeEnd?.invoke()
        }
        return true
    }

    private fun add(x: Float, y: Float, p: Float, stylus: Boolean) {
        if (hypot(x - lx, y - ly) < 1f) return
        if (stylus) samples.add(p)
        lastP = p
        onSample(p, stylus)
        segs.add(floatArrayOf(lx, ly, x, y, cfg.penWidth(cfg.pen, p, stylus) * pxPerPt * 1.5f))
        lx = x; ly = y
    }

    override fun onDraw(c: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRoundRect(rect, 14 * d, 14 * d, paper)
        // Druckanzeige rechts
        val bh = (height - 24 * d) * lastP.coerceIn(0f, 1f)
        c.drawRoundRect(width - 14 * d, height - 12 * d - bh, width - 8 * d, height - 12 * d, 3 * d, 3 * d, meter)
        paint.color = cfg.pen.color or 0xFF000000.toInt()
        for (s in segs) { paint.strokeWidth = s[4]; c.drawLine(s[0], s[1], s[2], s[3], paint) }
    }
}

object Calibration {
    /**
     * Aus sortierten Druckwerten: Bereich = 5.–95. Perzentil, Härte so, dass der mittlere (typische) Druck die halbe
     * Strichbreite ergibt – wer leicht schreibt, bekommt eine weichere Kurve. Liefert (pLo, pHi, gamma).
     */
    internal fun fit(s: List<Float>): Triple<Float, Float, Float> {
        val lo = s[(s.size * 0.05f).toInt()]
        val hi = s[(s.size * 0.95f).toInt().coerceAtMost(s.size - 1)].coerceAtLeast(lo + 0.05f)
        val med = ((s[s.size / 2] - lo) / (hi - lo)).coerceIn(0.05f, 0.95f)
        return Triple(lo, hi, (kotlin.math.ln(0.5f) / kotlin.math.ln(med)).coerceIn(0.4f, 2.5f))
    }

    fun show(ctx: Context, cfg: ToolConfig, onDone: () -> Unit) {
        val ui = PopupUi(ctx)
        val box = ui.card(460)
        lateinit var dlg: AlertDialog
        ui.header(box, L.t("Stiftdruck kalibrieren"), onClose = { dlg.dismiss() })
        ui.hint(box, L.t("Ein paar Wörter schreiben, so fest wie sonst auch – Bereich und Härte stellen sich dabei von selbst ein."))
        val live = TextView(ctx).apply { textSize = 13f; setTextColor(Ui.ACCENT_TEXT); setPadding(0, (6 * ui.d).toInt(), 0, 0) }
        box.addView(live)
        lateinit var pad: CalibrationPad
        var sawFinger = false
        pad = CalibrationPad(ctx, cfg) { p, stylus ->
            if (!stylus) sawFinger = true
            val s = pad.samples
            live.text = if (s.isEmpty()) String.format(L.locale, L.t("Druck jetzt: %.2f  (Finger – kein echter Druck)"), p)
            else String.format(L.locale, L.t("Druck jetzt: %.2f · deine Spanne bisher: %.2f – %.2f"), p, s.min(), s.max())
        }
        box.addView(pad)
        // alles hier gilt für alle Stifte; einzeln nachstellen geht danach im Stift unter „Bearbeiten“
        ui.label(box, L.t("Für alle Stifte"))
        ui.slider(box, L.t("Druckstärke"), 0f, 1f, if (cfg.pen.pressure) cfg.pen.strength else 0f, false, { if (it < 0.03f) L.t("aus") else "${(it * 100).toInt()} %" }) {
            for (p in cfg.pens) { p.strength = it; p.pressure = it >= 0.03f }
            pad.clear()
        }
        // Härte von Hand gestellt: dann nicht mehr automatisch überschreiben
        var gammaByHand = false
        fun hardness(g: Float) = L.t(when { g < 0.8f -> "weich"; g > 1.25f -> "hart"; else -> "normal" })
        val hard = ui.slider(box, L.t("Härte"), 0.4f, 2.5f, cfg.gamma, true, { hardness(it) }) { cfg.gamma = it; gammaByHand = true; pad.clear() }
        val info = TextView(ctx).apply {
            textSize = 12f; setTextColor(Ui.TEXT2)
            text = String.format(L.locale, L.t("Gemessener Bereich: %.2f – %.2f"), cfg.pLo, cfg.pHi)
            setPadding(0, (8 * ui.d).toInt(), 0, 0)
        }
        box.addView(info)
        // nach jedem Strich automatisch: Bereich = 5.–95. Perzentil der eigenen Schrift; Härte so, dass der typische
        // (mittlere) Druck die halbe Strichbreite ergibt – wer leicht schreibt, bekommt eine weichere Kurve
        pad.onStrokeEnd = {
            val s = pad.samples.sorted()
            when {
                s.isEmpty() -> if (sawFinger) info.text = L.t("Mit dem Finger gibt es keinen Druck – bitte mit dem Stift schreiben.")
                s.size < 40 -> info.text = L.t("Weiterschreiben … ({0}/40 Messpunkte)", s.size)
                else -> {
                    val (lo, hi, g) = fit(s)
                    cfg.pLo = lo; cfg.pHi = hi
                    if (!gammaByHand) {
                        cfg.gamma = g
                        hard.progress = ToolConfig.toSlider(cfg.gamma, 0.4f, 2.5f)
                        ((hard.parent as? LinearLayout)?.getChildAt(2) as? TextView)?.text = hardness(cfg.gamma)
                    }
                    info.text = String.format(L.locale, L.t("Automatisch eingestellt: Bereich %.2f – %.2f · Härte %s – weiterschreiben verfeinert es"), lo, hi, hardness(cfg.gamma))
                    // nur die letzten ~600 Punkte zählen: so folgt es, wenn man sich umgewöhnt
                    if (pad.samples.size > 600) pad.samples.subList(0, pad.samples.size - 600).clear()
                }
            }
        }
        ui.button(box, L.t("Zurücksetzen")) {
            cfg.pLo = 0f; cfg.pHi = 1f; cfg.gamma = 1f; gammaByHand = false
            hard.progress = ToolConfig.toSlider(1f, 0.4f, 2.5f)
            ((hard.parent as? LinearLayout)?.getChildAt(2) as? TextView)?.text = hardness(1f)
            info.text = L.t("Bereich und Härte zurückgesetzt")
            pad.clear(); pad.samples.clear()
        }
        dlg = AlertDialog.Builder(ctx).setView(ui.scrolling(box)).setOnDismissListener { cfg.save(); onDone() }.create()
        ui.showCentered(dlg, box.layoutParams.width)
    }
}

/** Kleiner Helfer: Inhalt eines Panels austauschen (Stil ↔ Farbe), ohne das Popup neu zu öffnen. */
/**
 * Menü/Panel „wächst“ aus seinem Knopf: kurz von 90 % auf 100 % und blendet ein, mit dem Drehpunkt ([px], [py], in
 * Pixeln innerhalb der View) dort, wo der Knopf ist – so sieht man, woher es kommt.
 */
fun View.growFrom(px: Float, py: Float) {
    pivotX = px; pivotY = py
    scaleX = 0.9f; scaleY = 0.9f; alpha = 0f
    animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(170)
        .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
}

/** Wie [growFrom], Drehpunkt = Mitte des Ankers, umgerechnet auf die Lage des Popups ([x], [y] auf dem Bildschirm). */
/**
 * [onStep] bekommt, wie weit die Falltür offen ist (0–1).
 * Panel an der Leiste oben/unten: die Leiste wächst wie ein Tropfen nach unten (bzw. oben) – der sichtbare Teil wird
 * von [fromH] auf [toH] größer, mit runden Ecken an der wachsenden Kante und weich auslaufend; der Inhalt blendet
 * dabei ein.
 */
fun View.dropOpen(fromTop: Boolean, fromH: Int, toH: Int, r: Float, onStep: ((Float) -> Unit)? = null) {
    var cur = fromH.toFloat()
    // Falltür: beim ersten Öffnen kommt das Panel schmal in der Mitte heraus und geht nach außen auf;
    // beim Weiterwachsen (Streifen -> großes Panel) ist es schon ganz breit
    val door = fromH == 0
    var open = if (door) 0.12f else 1f
    clipToOutline = true
    outlineProvider = object : android.view.ViewOutlineProvider() {
        override fun getOutline(v: View, o: android.graphics.Outline) {
            val h = cur.toInt().coerceIn(0, v.height)
            // mindestens 1 px breit/hoch: setRoundRect lehnt left >= right bzw. top >= bottom ab (vor dem ersten Layout, width 0)
            val half = maxOf(1, (v.width * open / 2).toInt()); val cx = v.width / 2
            // an der Naht über den Rand hinaus, damit dort keine Rundung sichtbar ist
            if (fromTop) {
                val top = -r.toInt()
                o.setRoundRect(cx - half, top, cx + half, maxOf(h, top + 1), r)
            } else {
                val top = v.height - h
                o.setRoundRect(cx - half, top, cx + half, maxOf(v.height + r.toInt(), top + 1), r)
            }
        }
    }
    // Inhalt blendet mit und gleitet dabei ein paar dp aus der Leiste heraus
    val content = (this as? android.view.ViewGroup)?.getChildAt(0)
    val d = resources.displayMetrics.density
    content?.alpha = 0f; content?.translationY = (if (fromTop) -10f else 10f) * d
    content?.animate()?.alpha(1f)?.translationY(0f)?.setStartDelay(60)?.setDuration(300)
        ?.setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))?.start()
    android.animation.ValueAnimator.ofFloat(fromH.toFloat(), toH.toFloat()).apply {
        // weiche Kurve (schnell los, lange sanft auslaufend), kein Nachfedern
        duration = 380
        interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
        addUpdateListener {
            cur = it.animatedValue as Float
            // die Tür geht schneller auf, als das Panel nach unten wächst: nach gut der halben Zeit ist sie ganz offen
            if (door) open = 0.12f + 0.88f * android.view.animation.DecelerateInterpolator(1.6f).getInterpolation((it.animatedFraction * 1.6f).coerceAtMost(1f))
            invalidateOutline(); onStep?.invoke(open)
        }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: android.animation.Animator) { clipToOutline = false; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND }
        })
        start()
    }
}

fun View.growFromAnchor(anchor: View, x: Int, y: Int, w: Int, h: Int) {
    val a = IntArray(2); anchor.getLocationOnScreen(a)
    val cx = (a[0] + anchor.width / 2f - x).coerceIn(0f, w.toFloat())
    val cy = (a[1] + anchor.height / 2f - y).coerceIn(0f, h.toFloat())
    growFrom(cx, cy)
}

class PanelHost(context: Context) : FrameLayout(context) {
    /** Wird gerufen, wenn eine andere Seite gezeigt wird (Popup passt dann seine Größe an). */
    var onPageChanged: (() -> Unit)? = null

    fun show(v: View) {
        removeAllViews()
        // lange Seiten (z. B. Stift bearbeiten) scrollbar halten
        val sv = android.widget.ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(v) }
        addView(sv, LayoutParams(v.layoutParams?.width ?: LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        onPageChanged?.invoke()
    }
}

@Suppress("unused")
private fun clampByte(v: Float) = max(0, min(255, v.toInt()))

/** Farbwähler-Symbol: Ring mit allen Farbtönen, innen die eigene Farbe (oder neutral). */
class SpectrumDrawable(private val inner: Int?, private val hole: Int) : android.graphics.drawable.Drawable() {
    private val ring = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds; val cx = b.exactCenterX(); val cy = b.exactCenterY(); val r = minOf(b.width(), b.height()) / 2f
        ring.shader = android.graphics.SweepGradient(cx, cy, intArrayOf(0xFFFF3B30.toInt(), 0xFFFFCC00.toInt(), 0xFF34C759.toInt(),
            0xFF00C7FF.toInt(), 0xFF007AFF.toInt(), 0xFFAF52DE.toInt(), 0xFFFF2D55.toInt(), 0xFFFF3B30.toInt()), null)
        if (Ui.eink && !Ui.einkColor) ring.shader = null.also { ring.color = 0xFF000000.toInt() }   // E-Ink Schwarz-Weiß: schwarzer Ring
        c.drawCircle(cx, cy, r, ring)
        fill.color = hole; c.drawCircle(cx, cy, r * 0.62f, fill)
        if (inner != null) { fill.color = inner; c.drawCircle(cx, cy, r * 0.48f, fill) }
    }
    override fun setAlpha(a: Int) { ring.alpha = a; fill.alpha = a }
    override fun setColorFilter(f: android.graphics.ColorFilter?) { ring.colorFilter = f; fill.colorFilter = f }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** „Keine Farbe“: Schrägstrich über dem leeren Kreis. */
/** Halbdurchsichtige Farbe (Füllung) so zeigen, wie sie auf weißem Papier ankommt – auf dem Panel wirkte sie grau/anders. */
internal fun onPaperColor(c: Int): Int {
    val a = c ushr 24
    if (a == 0 || a == 255) return c
    fun ch(s: Int) = ((c shr s and 0xFF) * a + 255 * (255 - a)) / 255
    return 0xFF000000.toInt() or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

class NoneMark(private val color: Int) : android.graphics.drawable.Drawable() {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; strokeCap = android.graphics.Paint.Cap.ROUND }
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds; val i = b.width() * 0.22f
        p.color = color; p.strokeWidth = b.width() * 0.07f
        c.drawLine(b.left + i, b.bottom - i, b.right - i, b.top + i, p)
    }
    override fun setAlpha(a: Int) { p.alpha = a }
    override fun setColorFilter(f: android.graphics.ColorFilter?) { p.colorFilter = f }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/**
 * Tastatur für [e] holen. Kurz davor wurde die Sperre des Fensters aufgehoben ([EditorActivity.imeWanted]). Neuere Android-Versionen melden
 * das dem System nebenbei, und eine Anfrage, die es überholt, verfällt – darum gleich noch einmal (steht sie schon, ändert das nichts).
 */
internal fun askIme(e: EditText) {
    val imm = e.context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
    fun ask() { if (e.isAttachedToWindow && e.hasFocus()) imm.showSoftInput(e, 0) }
    e.post { ask() }; e.postDelayed({ ask() }, 250)
}
