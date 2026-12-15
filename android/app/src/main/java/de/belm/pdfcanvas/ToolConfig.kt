package de.belm.pdfcanvas

import android.content.SharedPreferences
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.pow

/**
 * Farbe + Breite eines Werkzeugs. Breite in mm, weil man so über Stifte nachdenkt.
 * Druck und Deckkraft gelten pro Stift (wie bei Xodo: jeder Favorit hat seinen Stil).
 */
class ToolStyle(
    var color: Int,
    var widthMm: Float,
    var pressure: Boolean = true,
    /** Druckstärke: wie stark Druck die Breite ändert (0 = konstant, 1 = maximal). */
    var strength: Float = 0.65f,
    /** Deckkraft 0.1..1 */
    var opacity: Float = 1f,
    /** Unterstreichen: wellig statt gerade. */
    var wavy: Boolean = false,
) {
    val widthPt get() = widthMm * MM
    /** Farbe inkl. Deckkraft als Alpha. */
    val inkColor get() = (color and 0xFFFFFF) or ((opacity.coerceIn(0.1f, 1f) * 255).toInt() shl 24)
}

const val MM = 72f / 25.4f

/**
 * Alle Werkzeug-Einstellungen, gespeichert in den SharedPreferences.
 *
 * Druck: der Stift liefert 0..1, aber jeder drückt anders und jeder Stift
 * (M-Pencil, S-Pen, …) hat eine andere Kennlinie. Deshalb:
 *  - [pLo]/[pHi]: der eigene Druckbereich, gemessen per Kalibrierung -> wird auf 0..1 gedehnt
 *  - [gamma]: Härte der Kurve (< 1 weich: schon leichter Druck macht dick, > 1 hart)
 *  - pro Stift: Druck an/aus und Druckstärke ([ToolStyle.strength])
 */
class ToolConfig(private val prefs: SharedPreferences) {
    /** Eigene Stifte (wie Xodos Favoriten): beliebig viele, im Stift-Menü wählen/bearbeiten. */
    val pens = arrayListOf(
        ToolStyle(0xFF0D33BF.toInt(), 0.5f),
        ToolStyle(0xFF1A1A1A.toInt(), 0.35f),
        ToolStyle(0xFFD32F2F.toInt(), 0.7f),
    )
    var activePen = 0
    /** Eigene Textmarker, wie die Stifte. */
    val markers = arrayListOf(
        ToolStyle(0xFFFFE14D.toInt(), 5f),
        ToolStyle(0xFF9BEA7A.toInt(), 5f),
        ToolStyle(0xFFFF9EC7.toInt(), 5f),
    )
    var activeMarker = 0
    /** Der aktive freie Textmarker. */
    val freeMarker get() = markers[activeMarker]
    /** Eigene Text-Markierungs-Presets (wie die Stifte). */
    val hilites = arrayListOf(
        ToolStyle(0xFFFFE14D.toInt(), 5f),
        ToolStyle(0xFF9BEA7A.toInt(), 5f),
        ToolStyle(0xFFFF9EC7.toInt(), 5f),
    )
    var activeHilite = 0
    val hilite get() = hilites[activeHilite]
    /** Eigene Unterstreichen-Presets (Farben). */
    val underlines = arrayListOf(
        ToolStyle(0xFFD32F2F.toInt(), 1f),
        ToolStyle(0xFF0D33BF.toInt(), 1f),
    )
    var activeUnderline = 0
    val underline get() = underlines[activeUnderline]
    /** Gerade „Text markieren“ gewählt? Dann liefert [marker] dessen Stil. */
    var hiliting = false
    /** Smart-Marker: eigenes Werkzeug – auf PDF-Text aufgesetzt markiert er den Text, sonst malt er frei. */
    val smart = ToolStyle(0xFFFFE14D.toInt(), 5f)
    /** Gerade der Smart-Marker gewählt? Dann liefert [marker] dessen Stil. */
    var smarting = false
    /** Stil für Marker-Tinte im gewählten Werkzeug: freier Textmarker, Smart-Marker oder „Text markieren“ (die Zeichenfläche liest nur diesen). */
    val marker get() = when { hiliting -> hilite; smarting -> smart; else -> markers[activeMarker] }
    /** Papier für Ränder und neue Seiten (als Standard gemerkt). */
    var paper = Paper.DEFAULT
    /** Radierer: ganze Striche (false) oder nur den berührten Teil (true). */
    var eraserPartial = false
    /** Was der Radierer erwischt: pen, marker, shape, text, hilite, image. */
    var eraseWhat: Set<String> = ERASE_DEFAULT
    /** Was das Lasso auswählt (Schlüssel wie beim Radierer, ohne „image“-Sonderfall: alles standardmäßig). */
    var lassoWhat: Set<String> = SELECT_ALL
    /** Strich am Ende kurz halten: geschlossene Form wird perfekt (Kreis, Rechteck …). */
    var autoShape = true
    /** Strich am Ende kurz halten: wird zur geraden Linie. */
    var autoLine = true
    /** Auswahl als Rechteck statt freiem Lasso. */
    var lassoRect = false
    /** Ausschnitt: eigene Form, unabhängig von der Auswahl. */
    var snipRect = false
    /** Stil für Formen, die noch keinen eigenen haben (früher galt er für alle Formen gemeinsam). */
    private val shapeBase = ToolStyle(0xFF0D33BF.toInt(), 0.5f)
    /** Jede Form und jedes Schaltzeichen merkt sich Farbe und Breite selbst (Rechteck gelb, Linie grün …). */
    private val shapeStyles = HashMap<Shape, ToolStyle>()
    var shapeKind = Shape.LINE
    /** Füllfarbe für Rechteck/Ellipse (0 = keine). */
    var shapeFill = 0
    /** Formen gestrichelt zeichnen. */
    var shapeDash = false
    /** Stil der gerade gewählten Form. */
    val shape: ToolStyle get() = shapeStyles.getOrPut(shapeKind) {
        ToolStyle(prefs.getInt("shape_${shapeKind.key}_Color", shapeBase.color), prefs.getFloat("shape_${shapeKind.key}_Width", shapeBase.widthMm))
    }
    val text = ToolStyle(0xFF1A1A1A.toInt(), 0f)
    /** Abdeckband zum Lernen: Farbe und Breite (Höhe des Bands). */
    val tape = ToolStyle(0xFF8AB4E8.toInt(), 6f)
    /** Aussehen des Abdeckbands: 0 = Washi-Klebeband, 1 = Haftnotiz. */
    var tapeStyle = 0
    var textSizePt = 12f
    /** Radierer-Radius in dp (bildschirmbezogen, fühlt sich bei jedem Zoom gleich an). */
    var eraserDp = 14f

    var pLo = 0f
    var pHi = 1f
    var gamma = 1f

    val pen get() = pens[activePen]

    /** Druck (roh, vom Stift) -> Breitenfaktor 0..1. */
    fun pressureCurve(raw: Float): Float {
        val span = (pHi - pLo).coerceAtLeast(0.05f)
        val n = ((raw - pLo) / span).coerceIn(0f, 1f)
        return n.pow(gamma)
    }

    /** Strichbreite in pt für einen Punkt. */
    fun penWidth(st: ToolStyle, raw: Float, stylus: Boolean): Float {
        val base = st.widthPt
        if (!st.pressure) return base
        val s = st.strength
        if (!stylus) return base * (1f - s * 0.35f)
        val f = (1f - s) + s * pressureCurve(raw)
        return base * f.coerceAtLeast(0.08f)
    }

    fun load() {
        val n = prefs.getInt("penCount", pens.size).coerceIn(1, MAX_PENS)
        while (pens.size < n) pens.add(ToolStyle(0xFF1A1A1A.toInt(), 0.5f))
        while (pens.size > n) pens.removeAt(pens.size - 1)
        for (i in pens.indices) {
            pens[i].color = prefs.getInt("pen${i}Color", pens[i].color)
            pens[i].widthMm = prefs.getFloat("pen${i}Width", pens[i].widthMm)
            pens[i].pressure = prefs.getBoolean("pen${i}Pressure", true)
            pens[i].strength = prefs.getFloat("pen${i}Strength", prefs.getFloat("sensitivity", 0.65f))
            pens[i].opacity = prefs.getFloat("pen${i}Opacity", 1f)
        }
        activePen = prefs.getInt("activePen", 0).coerceIn(0, pens.size - 1)
        val nm = prefs.getInt("markerCount", -1)
        if (nm < 0) {
            // altes Format: ein Marker
            markers[0].color = prefs.getInt("markerColor2", markers[0].color)
            markers[0].widthMm = prefs.getFloat("markerWidthMm", markers[0].widthMm)
        } else {
            while (markers.size < nm) markers.add(ToolStyle(0xFFFFE14D.toInt(), 5f))
            while (markers.size > nm.coerceAtLeast(1)) markers.removeAt(markers.size - 1)
            for (i in markers.indices) {
                markers[i].color = prefs.getInt("mk${i}Color", markers[i].color)
                markers[i].widthMm = prefs.getFloat("mk${i}Width", markers[i].widthMm)
            }
        }
        smart.color = prefs.getInt("smartColor", smart.color)
        smart.widthMm = prefs.getFloat("smartWidth", smart.widthMm)
        activeMarker = prefs.getInt("activeMarker", 0).coerceIn(0, markers.size - 1)
        val nh = prefs.getInt("hiliteCount", -1)
        if (nh < 0) {
            hilites[0].color = prefs.getInt("hiliteColor", markers[activeMarker].color)
        } else {
            while (hilites.size < nh) hilites.add(ToolStyle(0xFFFFE14D.toInt(), 5f))
            while (hilites.size > nh.coerceAtLeast(1)) hilites.removeAt(hilites.size - 1)
            for (i in hilites.indices) hilites[i].color = prefs.getInt("hl${i}Color", hilites[i].color)
        }
        activeHilite = prefs.getInt("activeHilite", 0).coerceIn(0, hilites.size - 1)
        val nu = prefs.getInt("underlineCount", -1)
        if (nu >= 0) {
            while (underlines.size < nu) underlines.add(ToolStyle(0xFFD32F2F.toInt(), 1f))
            while (underlines.size > nu.coerceAtLeast(1)) underlines.removeAt(underlines.size - 1)
            for (i in underlines.indices) underlines[i].color = prefs.getInt("ul${i}Color", underlines[i].color)
        }
        for (i in underlines.indices) underlines[i].wavy = prefs.getBoolean("ul${i}Wavy", false)
        activeUnderline = prefs.getInt("activeUnderline", 0).coerceIn(0, underlines.size - 1)
        // früher ein Schalter für alle: gilt dann für die gewählte Vorlage
        if (prefs.getBoolean("underlineWavy", false) && !prefs.contains("ul0Wavy")) underline.wavy = true
        paper = Paper.fromJson(prefs.getString("paper", null)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }) ?: Paper.DEFAULT
        eraserPartial = prefs.getBoolean("eraserPartial", false)
        lassoWhat = prefs.getString("lassoWhat", null)?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: SELECT_ALL
        eraseWhat = prefs.getString("eraseWhat", null)?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: ERASE_DEFAULT
        // einmalig: das Abdeckband hat jetzt einen eigenen Chip; wer „Formen“ radierte, radiert es weiter mit
        if (!prefs.getBoolean("eraseTapeMig", false)) {
            if ("shape" in eraseWhat) eraseWhat = eraseWhat + "tape"
            // Umstellung und neuen Wert in einem Schritt: stirbt der Prozess dazwischen, ist die Umstellung nicht verbrannt
            prefs.edit().putString("eraseWhat", eraseWhat.joinToString(",")).putBoolean("eraseTapeMig", true).apply()
        }
        autoShape = prefs.getBoolean("autoShape", true)
        autoLine = prefs.getBoolean("autoLine", true)
        lassoRect = prefs.getBoolean("lassoRect", false)
        snipRect = prefs.getBoolean("snipRect", lassoRect)
        shapeBase.color = prefs.getInt("shapeColor", shapeBase.color)
        shapeBase.widthMm = prefs.getFloat("shapeWidth", shapeBase.widthMm)
        shapeStyles.clear()
        shapeKind = Shape.of(prefs.getString("shapeKind", null))
        shapeFill = prefs.getInt("shapeFill", 0)
        shapeDash = prefs.getBoolean("shapeDash", false)
        text.color = prefs.getInt("textColor", text.color)
        tape.color = prefs.getInt("tapeColor", tape.color)
        tape.widthMm = prefs.getFloat("tapeWidth", tape.widthMm)
        tapeStyle = prefs.getInt("tapeStyle", 0)
        textSizePt = prefs.getFloat("textSize", textSizePt)
        eraserDp = prefs.getFloat("eraserDp", eraserDp)
        pLo = prefs.getFloat("pLo", pLo)
        pHi = prefs.getFloat("pHi", pHi)
        gamma = prefs.getFloat("gamma", gamma)
    }

    private val saver = android.os.Handler(android.os.Looper.getMainLooper())
    private var savePending = false
    private val saveRun = Runnable { savePending = false; write() }

    /** Vormerken: Slider und Tastatur rufen das bei jedem Tick auf – geschrieben wird kurz nach der letzten Änderung (und in [flush]). */
    fun save() { savePending = true; saver.removeCallbacks(saveRun); saver.postDelayed(saveRun, 300) }

    /** Vorgemerktes sofort schreiben (Editor wird pausiert/beendet). */
    fun flush() { if (savePending) { saver.removeCallbacks(saveRun); savePending = false; write() } }

    private fun write() {
        val e = prefs.edit()
        for (i in pens.indices) {
            e.putInt("pen${i}Color", pens[i].color).putFloat("pen${i}Width", pens[i].widthMm)
                .putBoolean("pen${i}Pressure", pens[i].pressure).putFloat("pen${i}Strength", pens[i].strength)
                .putFloat("pen${i}Opacity", pens[i].opacity)
        }
        for (i in markers.indices) e.putInt("mk${i}Color", markers[i].color).putFloat("mk${i}Width", markers[i].widthMm)
        e.putInt("smartColor", smart.color).putFloat("smartWidth", smart.widthMm)
        for (i in hilites.indices) e.putInt("hl${i}Color", hilites[i].color)
        for (i in underlines.indices) e.putInt("ul${i}Color", underlines[i].color).putBoolean("ul${i}Wavy", underlines[i].wavy)
        for ((k, st) in shapeStyles) e.putInt("shape_${k.key}_Color", st.color).putFloat("shape_${k.key}_Width", st.widthMm)
        e.putInt("penCount", pens.size).putInt("activePen", activePen)
            .putInt("markerCount", markers.size).putInt("activeMarker", activeMarker)
            .putInt("hiliteCount", hilites.size).putInt("activeHilite", activeHilite).putInt("hiliteColor", hilite.color)
            .putInt("underlineCount", underlines.size).putInt("activeUnderline", activeUnderline)
            .putString("paper", paper.toJson().toString()).putBoolean("eraserPartial", eraserPartial)
            .putString("lassoWhat", lassoWhat.joinToString(",")).putString("eraseWhat", eraseWhat.joinToString(",")).putBoolean("autoShape", autoShape).putBoolean("autoLine", autoLine).putBoolean("lassoRect", lassoRect).putBoolean("snipRect", snipRect)
            .putString("shapeKind", shapeKind.key).putInt("shapeFill", shapeFill).putBoolean("shapeDash", shapeDash).remove("underlineWavy")
            .putInt("textColor", text.color).putFloat("textSize", textSizePt)
            .putInt("tapeColor", tape.color).putFloat("tapeWidth", tape.widthMm).putInt("tapeStyle", tapeStyle)
            .putFloat("eraserDp", eraserDp)
            .putFloat("pLo", pLo).putFloat("pHi", pHi)
            .putFloat("gamma", gamma)
            .apply()
    }

    companion object {
        val SELECT_ALL = setOf("pen", "marker", "shape", "tape", "text", "hilite", "image")
        val ERASE_DEFAULT = setOf("pen", "marker", "shape", "tape", "text", "hilite")
        const val MAX_PENS = 10

        val PEN_COLORS = intArrayOf(
            0xFF1A1A1A.toInt(), 0xFF5F6368.toInt(), 0xFF0D33BF.toInt(), 0xFF1E88E5.toInt(),
            0xFF00897B.toInt(), 0xFF2E7D32.toInt(), 0xFF7CB342.toInt(), 0xFFF9A825.toInt(),
            0xFFEF6C00.toInt(), 0xFFD32F2F.toInt(), 0xFFC2185B.toInt(), 0xFF7B1FA2.toInt(),
        )
        /** Füllung von Formen: keine (0) und halbdurchsichtige Töne – Text darunter bleibt lesbar. */
        val FILL_COLORS = intArrayOf(
            0, 0x59D32F2F, 0x59EF6C00, 0x59F9A825, 0x592E7D32, 0x591E88E5, 0x597B1FA2, 0x595F6368,
        )
        /** Eigene Füllfarbe: so durchsichtig wie die Vorschläge. */
        fun fillAlpha(c: Int) = (c and 0xFFFFFF) or 0x59000000

        /** Abdeckband: kräftige, deckende Pastelltöne. */
        val TAPE_COLORS = intArrayOf(
            0xFF8AB4E8.toInt(), 0xFFF2A65A.toInt(), 0xFF9CCC65.toInt(), 0xFFF48FB1.toInt(),
            0xFFB39DDB.toInt(), 0xFFFFD54F.toInt(), 0xFF90A4AE.toInt(), 0xFF4DB6AC.toInt(),
        )
        val MARKER_COLORS = intArrayOf(
            0xFFFFE14D.toInt(), 0xFFFFB74D.toInt(), 0xFF9BEA7A.toInt(), 0xFF8FD3FF.toInt(),
            0xFFFF9EC7.toInt(), 0xFFC9A7FF.toInt(),
        )

        /** Schieber 0..1000 <-> Wert, logarithmisch: feine Abstufung bei dünnen Stiften. */
        fun toSlider(v: Float, min: Float, max: Float) =
            ((ln(v / min) / ln(max / min)) * 1000).toInt().coerceIn(0, 1000)

        fun fromSlider(p: Int, min: Float, max: Float) =
            (min * exp(ln(max / min) * p / 1000f))
    }
}
