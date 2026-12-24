package de.belm.pdfcanvas

import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import de.belm.pdfcanvas.EditorActivity.Pane
import de.belm.pdfcanvas.EditorActivity.TextEdit

// EditorActivity: die Text-Leiste. Getippt wird direkt aufs Papier; die Leiste unten hat oben Art, Größe und Farbe,
// darunter die Werkzeuge der Art (Formatierung, Listen, Tabelle, Sprache, Zeichen) und rechts unten Abbrechen/Fertig.

/**
 * Statt Dialog: schmale Eingabeleiste unten (über der Tastatur). Jeder Tastendruck
 * erscheint sofort als Entwurf auf der Seite; die Seite scrollt die Stelle über die Tastatur.
 */
internal fun EditorActivity.textEditor(pane: Pane, page: Int, x: Float, y: Float, existing: TextBox?, startKind: TextKind? = null,
                                       startText: String? = null, startSize: Float? = null, startWidths: FloatArray? = null, startLineWidth: Float = 0f, startWrap: Float = 0f) {
    // Graph-Objekt: im Graph-Werkzeug bearbeiten (Funktionen, Bereich, Punkte)
    if (existing?.kind == TextKind.GRAPH) { activate(pane); showGraph(existing, page); return }
    FontLib.init(this)
    textEdit?.commit?.invoke()
    popup?.dismiss()
    val view = pane.view
    // an der Seite festmachen, nicht an ihrer Position: währenddessen kann eine Seite davor eingefügt/gelöscht werden
    val pageId = view.pid(page)
    fun pos() = view.doc?.indexOf(pageId) ?: -1
    var kind = existing?.kind ?: startKind ?: TextKind.of(prefs.getString("textKind", "text")).let { if (it == TextKind.TABLE || it == TextKind.NOTE) TextKind.TEXT else it }
    var lang = existing?.lang ?: prefs.getString("codeLang", "py")!!
    var size = existing?.size ?: startSize ?: cfg.textSizePt
    var color = existing?.color ?: cfg.text.color
    var tx = existing?.x ?: x
    var ty = existing?.y ?: y
    // feste Breite: aus dem aufgezogenen Rahmen bzw. vom bestehenden Feld
    var wrapW = if (existing != null) existing.wrapW else startWrap
    /** Platz von der Textstelle bis zum rechten Seitenrand (pt), mindestens ein schmales Feld. */
    fun room(): Float = (view.ext(pos().coerceAtLeast(0)).right - tx - 8f).coerceAtLeast(120f)
    // neues normales Textfeld ohne eigene Breite: bis zum Seitenrand, dort bricht die Zeile um (statt endlos weiterzulaufen)
    if (existing == null && wrapW == 0f && (startKind == null || startKind == TextKind.TEXT)) wrapW = room()
    var font = existing?.font ?: prefs.getString("textFont", "").orEmpty().ifEmpty { FontLib.SANS }
    if (!FontLib.exists(font)) font = FontLib.SANS
    val d = ui.d
    fun px(v: Float) = (v * d).toInt()
    val formatted = { kind == TextKind.TEXT || kind == TextKind.TABLE }
    var closed = false

    val barView = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(8f), px(6f), px(8f), px(6f))
        background = GradientDrawable().apply { setColor(Ui.PANEL); cornerRadius = 16 * d; setStroke(px(1f), Ui.LINE) }
        elevation = 14 * d
        isClickable = true
    }
    // getippt wird direkt auf dem Papier: das Feld nimmt nur die Tastatur entgegen und ist selbst nicht zu sehen
    var onCursor: () -> Unit = {}
    val input = object : EditText(this) {
        override fun onSelectionChanged(selStart: Int, selEnd: Int) { super.onSelectionChanged(selStart, selEnd); onCursor() }
    }.apply {
        setText(existing?.text ?: startText ?: if (kind == TextKind.TABLE) TextFormat.newTable() else "")
        existing?.let { TextFormat.apply(text, TextFormat.flags(text.length, it.spans)) }
        setSelection(if (kind == TextKind.TABLE && existing == null) 0 else text.length)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        alpha = 0f; isCursorVisible = false; background = null; setPadding(0, 0, 0, 0)
        // Handy quer: keine Vollbild-Eingabe, sonst verdeckt sie Seite und Textleiste
        imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
    }

    val text0 = input.text.toString()

    /** Was man tippt, bleibt über der Textleiste und seitlich dort, wo auch sie liegt: neben der Werkzeugleiste. */
    fun reveal() {
        val a = IntArray(2); barView.getLocationInWindow(a)
        val v = IntArray(2); view.getLocationInWindow(v)
        val x = a[0] - v[0]
        view.revealDraft((a[1] - v[1]).coerceAtMost(view.height), x.coerceAtLeast(px(12f)), (x + barView.width).coerceAtMost(view.width - px(12f)))
    }

    // ---- Bausteine: gleich große Kacheln, Gruppen durch feine Striche getrennt
    // an = deutlich: Akzentfläche mit dunkler Schrift (aus = ruhige Kachel)
    fun styleTile(b: TextView, on: Boolean) {
        b.setTextColor(if (on) Ui.onAccent() else Ui.TEXT2)
        b.background = GradientDrawable().apply { setColor(if (on) Ui.ACCENT else Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), if (on) Ui.ACCENT else Ui.LINE) }
    }
    fun line() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    // ausgeblendeter Rand: man sieht, dass es seitlich weitergeht (schmale Bildschirme)
    fun scroll(content: View) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(px(28f)); addView(content)
    }
    fun tile(row: LinearLayout, label: CharSequence, hint: String, f: () -> Unit) = TextView(this).apply {
        text = label; textSize = 15f; gravity = Gravity.CENTER; typeface = Fonts.sans
        setPadding(px(8f), 0, px(8f), 0); minWidth = px(36f)
        contentDescription = hint; tooltipText = hint
        styleTile(this, false)
        setOnClickListener { f() }
        row.addView(this, LinearLayout.LayoutParams(-2, px(36f)).apply { setMargins(0, 0, px(4f), 0) })
    }
    fun divider(row: LinearLayout) = row.addView(View(this).apply { setBackgroundColor(Ui.LINE_STRONG) },
        LinearLayout.LayoutParams(px(1f), px(22f)).apply { setMargins(px(6f), 0, px(10f), 0) })
    fun styled(s: String, span: Any) = android.text.SpannableString(s).apply { setSpan(span, 0, s.length, 0) }

    // ---- Zeile 1: Art | Größe | Farbe
    val header = line()
    lateinit var colorDot: View
    lateinit var render: () -> Unit
    var showColors: (View) -> Unit = {}
    var showSyms: (View) -> Unit = {}
    // kleines Fenster über einem Knopf (Farben, Sonderzeichen) – die Tastatur bleibt offen
    var pop: android.widget.PopupWindow? = null
    fun popGrid(anchor: View, cols: Int, cells: List<View>, cellW: Float, cellH: Float, at: IntArray? = null) {
        pop?.dismiss()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(8f), px(8f), px(8f), px(8f))
            background = GradientDrawable().apply { setColor(Ui.PANEL); cornerRadius = 12 * d; setStroke(px(1f), Ui.LINE_STRONG) }
        }
        cells.chunked(cols).forEach { rowCells ->
            val row = line()
            rowCells.forEach { row.addView(it, LinearLayout.LayoutParams(px(cellW), px(cellH)).apply { setMargins(px(3f), px(3f), px(3f), px(3f)) }) }
            card.addView(row)
        }
        card.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        pop = android.widget.PopupWindow(card, card.measuredWidth, -2, false).apply {
            isOutsideTouchable = true; elevation = 10 * d
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            // über dem Knopf (unten ist die Tastatur)
            if (at != null) showAtLocation(root, Gravity.NO_GRAVITY,
                at[0].coerceIn(0, maxOf(0, root.width - card.measuredWidth)), (at[1] - card.measuredHeight - px(16f)).coerceAtLeast(0))
            else showAsDropDown(anchor, 0, -(anchor.height + card.measuredHeight + px(8f)))
        }
    }
    /** Menü über einem Knopf: Zeilen mit Zeichen + Text; null = Trennstrich. Schließt nach der Wahl. */
    class Item(val glyph: String, val label: String, val face: android.graphics.Typeface? = null, val act: () -> Unit)
    fun popMenu(anchor: View, items: List<Item?>, at: IntArray? = null) {
        pop?.dismiss()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(6f), px(6f), px(6f), px(6f))
            background = GradientDrawable().apply { setColor(Ui.PANEL); cornerRadius = 12 * d; setStroke(px(1f), Ui.LINE_STRONG) }
        }
        // Haken („✓“) = gewählt: der Eintrag wird farbig hinterlegt statt mit Haken markiert; Zeichen-Spalte nur, wenn andere Zeichen vorkommen
        val hasGlyphs = items.any { it != null && it.glyph.isNotEmpty() && it.glyph != "✓" }
        for (it in items) {
            if (it == null) {
                card.addView(View(this).apply { setBackgroundColor(Ui.LINE_STRONG) }, LinearLayout.LayoutParams(-1, px(1f)).apply { setMargins(px(10f), px(4f), px(10f), px(4f)) })
                continue
            }
            val chosen = it.glyph == "✓"
            val row = line().apply {
                setPadding(px(12f), 0, px(18f), 0)
                background = if (chosen) android.graphics.drawable.LayerDrawable(arrayOf(
                    GradientDrawable().apply { setColor((Ui.ACCENT and 0xFFFFFF) or 0x2E000000); cornerRadius = 8 * d },
                    getDrawable(R.drawable.bar_button))) else getDrawable(R.drawable.bar_button)
                setOnClickListener { _ -> pop?.dismiss(); it.act() }
            }
            if (hasGlyphs) row.addView(TextView(this).apply { text = if (chosen) "" else it.glyph; textSize = 15f; setTextColor(Ui.TEXT2); gravity = Gravity.CENTER; typeface = Fonts.sans },
                LinearLayout.LayoutParams(px(30f), -2))
            row.addView(TextView(this).apply {
                text = it.label; textSize = 16f; setTextColor(if (chosen) Ui.ACCENT_TEXT else Ui.TEXT); setPadding(px(if (hasGlyphs) 8f else 0f), 0, 0, 0)
                it.face?.let { f -> typeface = f }
            })
            card.addView(row, LinearLayout.LayoutParams(-1, px(40f)))
        }
        card.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        // lange Menüs (viele Schriften) scrollen
        val maxH = (root.height * 0.55f).toInt()
        val h = minOf(card.measuredHeight, maxH)
        val content: View = if (card.measuredHeight > maxH) android.widget.ScrollView(this).apply {
            background = card.background; card.background = null; isVerticalScrollBarEnabled = false; addView(card)
        } else card
        pop = android.widget.PopupWindow(content, card.measuredWidth, if (card.measuredHeight > maxH) h else -2, false).apply {
            isOutsideTouchable = true; elevation = 10 * d
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            if (at != null) showAtLocation(root, Gravity.NO_GRAVITY,
                at[0].coerceIn(0, maxOf(0, root.width - card.measuredWidth)), (at[1] - h - px(16f)).coerceAtLeast(0))
            else showAsDropDown(anchor, 0, -(anchor.height + h + px(8f)))
        }
    }
    // Art als kleiner Knopf mit Menü (Text, Formel, Code, Notiz – und Löschen); Tabelle hat einen eigenen Werkzeug-Knopf
    var kindMenu: (View) -> Unit = {}
    lateinit var kindChip: TextView
    kindChip = tile(header, "", L.t("Art")) { if (pop?.isShowing == true) pop?.dismiss() else kindMenu(kindChip) }
    lateinit var widthChip: TextView
    val widthMenu = { anchor: View ->
        val room = room()
        fun on(w: Float) = if (w == 0f) wrapW == 0f else wrapW > 0f && kotlin.math.abs(wrapW - w) < 2f
        val items = ArrayList<Item?>()
        // Automatisch = bricht am Seitenrand um; eigene Breite in mm eintippen oder am rechten Rand des Felds ziehen
        items.add(Item(if (on(room)) "✓" else "", L.t("Automatisch (bis zum Seitenrand)")) { wrapW = room; render() })
        items.add(Item(if (on(0f)) "✓" else "", L.t("Kein Umbruch (Zeile läuft weiter)")) { wrapW = 0f; render() })
        val custom = wrapW > 0f && !on(room)
        items.add(Item(if (custom) "✓" else "", if (custom) L.t("Eigene Breite: {0} mm …", "%.0f".format(wrapW / 72f * 25.4f)) else L.t("Eigene Breite in mm …")) {
            ui.dialog(L.t("Breite des Textfelds"), width = 340) { c, close ->
                val f = ui.field(c, L.t("Breite in mm"), "%.0f".format((if (wrapW > 0f) wrapW else room) / 72f * 25.4f),
                    type = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL)
                ui.hint(c, L.t("Tipp: Die Breite lässt sich auch direkt am rechten Rand des Textfelds ziehen."))
                ui.okOnEnter(f, ui.button(c, L.t("Übernehmen"), primary = true) {
                    val mm = f.text.toString().replace(',', '.').toFloatOrNull()
                    if (mm == null || mm <= 0f) { toast(L.t("Bitte eine Zahl eingeben")); return@button }
                    close(); wrapW = (mm / 25.4f * 72f).coerceIn(20f, room); render(); imeWanted(true)
                })
            }
        })
        popMenu(anchor, items)
    }
    widthChip = tile(header, "", L.t("Breite")) { if (pop?.isShowing == true) pop?.dismiss() else widthMenu(widthChip) }
    lateinit var fontChip: TextView
    val fontMenu = { anchor: View ->
        val items = ArrayList<Item?>()
        for (e in FontLib.list(this)) items.add(Item(if (e.key == font.ifEmpty { FontLib.SANS }) "✓" else "", L.t(e.label), FontLib.typeface(e.key)) {
            font = e.key; prefs.edit().putString("textFont", e.key).apply(); render()
        })
        items.add(null)
        items.add(Item("+", L.t("Schrift importieren …")) { startActivityForResult(fontPickIntent(), EditorActivity.REQ_FONT) })
        popMenu(anchor, items)
    }
    fontChip = tile(header, "", L.t("Schrift")) { if (pop?.isShowing == true) pop?.dismiss() else fontMenu(fontChip) }
    val sizeLabel = TextView(this).apply { textSize = 13f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER; minWidth = px(46f) }
    val sizeBox = line().apply { setPadding(px(10f), 0, 0, 0) }
    tile(sizeBox, "−", L.t("Kleiner")) { size = (size / 1.15f).coerceAtLeast(minOf(6f, size)); render() }
    // Größe antippen: übliche Größen oder eine eigene eintippen
    sizeLabel.setOnClickListener { anchor ->
        if (pop?.isShowing == true) { pop?.dismiss(); return@setOnClickListener }
        val items = ArrayList<Item?>()
        for (pt in listOf(8, 10, 11, 12, 14, 16, 18, 20, 24, 28, 32, 40, 48))
            items.add(Item(if (kotlin.math.abs(size - pt) < 0.5f) "✓" else "", "$pt pt") { size = pt.toFloat(); render() })
        items.add(null)
        items.add(Item("…", L.t("Eigene Größe eintippen")) {
            ui.dialog(L.t("Schriftgröße"), width = 320) { c, close ->
                val f = ui.field(c, L.t("Größe in pt (6–96)"), "%.0f".format(size), type = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL)
                ui.okOnEnter(f, ui.button(c, L.t("Übernehmen"), primary = true) {
                    val v = f.text.toString().replace(',', '.').toFloatOrNull()
                    if (v == null) { toast(L.t("Bitte eine Zahl eingeben")); return@button }
                    close(); size = v.coerceIn(6f, 96f); render(); imeWanted(true)
                })
            }
        })
        popMenu(anchor, items)
    }
    sizeBox.addView(sizeLabel)
    tile(sizeBox, "+", L.t("Größer")) { size = (size * 1.15f).coerceAtMost(maxOf(96f, size)); render() }
    header.addView(sizeBox)
    colorDot = View(this).apply {
        contentDescription = L.t("Farbe"); tooltipText = L.t("Farbe")
        setOnClickListener { v -> if (pop?.isShowing == true) pop?.dismiss() else showColors(v) }
    }
    header.removeView(sizeBox)

    // ---- Zeile 2: Werkzeuge der Art
    val typing = HashMap<Int, Boolean>()   // Formatierung für das als Nächstes Getippte (Knopf ohne Auswahl)
    val fmtBtns = ArrayList<Pair<Int, TextView>>()
    var busy = false
    fun spans() = if (formatted()) TextFormat.spansOf(input.text) else TextBox.NO_SPANS
    var tstyle: TableStyle? = existing?.table ?: (startWidths != null || startLineWidth > 0f).let {
        if (it) TableStyle(startWidths ?: FloatArray(0), lineWidth = startLineWidth) else null
    }
    /**
     * Das Feld mit dem Inhalt [s], ganz auf der Seite [p]: am Rand getippt rückt es nach links bzw. oben, statt hinauszulaufen.
     * Tabellen erst am Schluss ([done]) – beim Ziehen an ihrem Rand liefe er sonst dem Finger davon.
     */
    fun box(p: Int, s: String = input.text.toString(), done: Boolean = false): TextBox {
        val b = TextBox(tx, ty, size, color, s, kind, if (kind == TextKind.CODE) lang else "", spans(), if (kind == TextKind.TABLE) tstyle else null,
            if (kind == TextKind.TEXT) wrapW else 0f, if (formatted()) font else "")
        return if (view.doc?.canvas == true || kind == TextKind.TABLE && !done || existing?.same(b) == true) b else b.inside(view.ext(p))
    }
    // markierte Zellen (Ecke, an der angefangen wurde, und aktuelle); null = keine
    var cellA: Pair<Int, Int>? = null
    var cellB: Pair<Int, Int>? = null
    fun selectedCells(): List<Pair<Int, Int>>? {
        val a = cellA ?: return null; val b = cellB ?: return null
        return (minOf(a.first, b.first)..maxOf(a.first, b.first)).flatMap { r -> (minOf(a.second, b.second)..maxOf(a.second, b.second)).map { r to it } }
    }
    fun showCellSel() {
        val a = cellA; val b = cellB
        view.cellSel = if (a == null || b == null) null else intArrayOf(minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))
        view.invalidate()
    }
    fun clearCells() { if (cellA != null) { cellA = null; cellB = null; showCellSel() } }
    var formatCellsRef: ((List<Pair<Int, Int>>, (IntArray, Int) -> Unit) -> Unit)? = null
    fun toggleFmt(bit: Int) {
        // mehrere Zellen markiert: auf deren ganzen Inhalt
        val many = if (kind == TextKind.TABLE) cellA?.let { cellA != cellB }.let { if (it == true) selectedCells() else null } else null
        if (many != null) {
            val g = TextFormat.grid(input.text); val f0 = TextFormat.flagsOf(input.text)
            val on = many.mapNotNull { (r, c) -> g.getOrNull(r)?.getOrNull(c) }.flatMap { it.start until it.end }.any { f0[it] and bit == 0 }
            formatCellsRef?.invoke(many) { f, i -> if (i >= 0) f[i] = if (on) f[i] or bit else f[i] and bit.inv() }
            return
        }
        val a = minOf(input.selectionStart, input.selectionEnd).coerceAtLeast(0); val b = maxOf(input.selectionStart, input.selectionEnd).coerceAtLeast(0)
        val f = TextFormat.flagsOf(input.text)
        if (a == b) {
            typing[bit] = !(typing[bit] ?: (f.getOrElse(a - 1) { 0 } and bit != 0))
        } else {
            val on = (a until b).any { f[it] and bit == 0 }
            for (i in a until b) f[i] = if (on) f[i] or bit else f[i] and bit.inv()
            TextFormat.apply(input.text, f)
        }
        render()
    }
    fun list(key: String) { input.setSelection(TextFormat.toggleList(input.text, input.selectionEnd.coerceAtLeast(0), key)); render() }
    /** Tabellen-Änderung: Text im Eingabefeld und – passend dazu – Breiten/Farben ([st] bekommt Zeile, Spalte vorher). */
    fun tableEdit(f: (android.text.Editable, Int) -> Int, st: ((TableStyle, Int, Int) -> TableStyle)? = null) {
        val (r, c) = TextFormat.cellAt(input.text, input.selectionEnd.coerceAtLeast(0))
        busy = true
        val cur = try { f(input.text, input.selectionEnd.coerceAtLeast(0)) } finally { busy = false }
        if (st != null) tstyle = st(tstyle ?: TableStyle.EMPTY, r, c).takeUnless { it.isEmpty }
        input.setSelection(cur.coerceIn(0, input.text.length))
        render()
    }
    /** Spaltenzahl vor einer Änderung (für Grenzen: letzte Spalte, einzige Zeile/Spalte – da ändert sich der Text nicht). */
    fun colCount() = TextFormat.grid(input.text).maxOfOrNull { it.size } ?: 0
    fun here() = TextFormat.cellAt(input.text, input.selectionEnd.coerceAtLeast(0))
    fun rowCells(): List<Pair<Int, Int>> { val (r, _) = here(); val g = TextFormat.grid(input.text); return g.getOrNull(r)?.indices?.map { r to it } ?: emptyList() }
    fun colCells(): List<Pair<Int, Int>> { val (_, c) = here(); return TextFormat.grid(input.text).indices.map { it to c } }
    /** Formatierung aller Zeichen in diesen Zellen ändern. */
    fun formatCells(cells: List<Pair<Int, Int>>, change: (IntArray, Int) -> Unit) {
        val g = TextFormat.grid(input.text)
        val f = TextFormat.flagsOf(input.text)
        val idx = cells.mapNotNull { (r, c) -> g.getOrNull(r)?.getOrNull(c) }.flatMap { it.start until it.end }
        change(f, -1)
        for (i in idx) change(f, i)
        TextFormat.apply(input.text, f); render()
    }
    formatCellsRef = { cells, change -> formatCells(cells, change) }
    fun boldCells(cells: List<Pair<Int, Int>>) {
        val g = TextFormat.grid(input.text); val f = TextFormat.flagsOf(input.text)
        val idx = cells.mapNotNull { (r, c) -> g.getOrNull(r)?.getOrNull(c) }.flatMap { it.start until it.end }
        val on = idx.any { f[it] and TextLayout.BOLD == 0 }
        for (i in idx) f[i] = if (on) f[i] or TextLayout.BOLD else f[i] and TextLayout.BOLD.inv()
        TextFormat.apply(input.text, f); render()
    }
    /** Eigene Farbe mit dem Farbwähler (Ring, Feld, Hex); danach Tastatur wieder da. */
    fun customColor(initial: Int, onPick: (Int) -> Unit) {
        pop?.dismiss()
        var picked = initial or 0xFF000000.toInt()
        ui.dialog(L.t("Eigene Farbe")) { c, close ->
            ui.colorPicker(c, picked, ToolConfig.PEN_COLORS) { picked = it or 0xFF000000.toInt() }
            ui.button(c, L.t("Übernehmen"), primary = true) { close(); onPick(picked) }
        }
    }
    /** Kachel „eigene Farbe“: kleiner Farbkreis */
    fun wheelCell(onClick: () -> Unit) = View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (Ui.mono) {
                // E-Ink Schwarz-Weiß: keine Farben – neutraler Ring wie im Farbwähler
                setColor(Ui.TILE); setStroke(px(1.5f), Ui.TEXT2)
            } else {
                gradientType = GradientDrawable.SWEEP_GRADIENT
                colors = intArrayOf(0xFFFF4040.toInt(), 0xFFFFD640.toInt(), 0xFF40D060.toInt(), 0xFF40B0FF.toInt(), 0xFF8050FF.toInt(), 0xFFFF4040.toInt())
                setStroke(px(1.5f), if (Ui.dark) 0x66FFFFFF else Ui.LINE_STRONG)
            }
        }
        contentDescription = L.t("Eigene Farbe"); tooltipText = L.t("Eigene Farbe")
        setOnClickListener { onClick() }
    }
    // Füllfarben: hell (durchscheinend), damit Text lesbar bleibt
    val fillColors = listOf<Int?>(null) + ToolConfig.PEN_COLORS.map { (it and 0xFFFFFF) or 0x66000000 }
    fun pickFill(anchor: View, cells: () -> List<Pair<Int, Int>>, at: IntArray? = null) = popGrid(anchor, 7, fillColors.map { fc ->
        View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(if (fc == null) 0 else onPaperColor(if (Ui.mono) Ui.iconGray(fc) else fc)); setStroke(px(1.5f), if (Ui.dark) 0x66FFFFFF else Ui.LINE_STRONG)
                if (fc == null) setStroke(px(2f), Ui.NEGATIVE)
            }
            contentDescription = if (fc == null) L.t("Keine Füllung") else L.t("Füllung")
            setOnClickListener {
                tstyle = (tstyle ?: TableStyle.EMPTY).withFill(cells(), fc).takeUnless { it.isEmpty }
                pop?.dismiss(); render()
            }
        }
    } + wheelCell {
        // eigene Füllfarbe: etwas durchscheinend, damit der Text lesbar bleibt
        customColor(0xFFFFE082.toInt()) { c -> tstyle = (tstyle ?: TableStyle.EMPTY).withFill(cells(), (c and 0xFFFFFF) or 0x66000000); render() }
    }, 34f, 34f, at)
    fun pickTextColor(anchor: View, cells: () -> List<Pair<Int, Int>>, at: IntArray? = null) = popGrid(anchor, 6, ToolConfig.PEN_COLORS.map { c ->
        View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (Ui.mono) Ui.iconGray(c) else c); setStroke(px(1.5f), if (Ui.dark) 0x66FFFFFF else Ui.LINE_STRONG) }
            setOnClickListener {
                pop?.dismiss()
                formatCells(cells()) { f, i -> if (i >= 0) f[i] = TextLayout.withColor(f[i], if ((c and 0xFFFFFF) == (color and 0xFFFFFF)) null else c) }
            }
        }
    } + wheelCell { customColor(color) { c -> formatCells(cells()) { f, i -> if (i >= 0) f[i] = TextLayout.withColor(f[i], c) } } }, 34f, 34f, at)
    /** Spaltenbreite: fest = wie jetzt gezeichnet (ab da Umbruch), 0 = wieder automatisch. */
    fun fixWidth(fixed: Boolean) {
        val (_, c) = here()
        val xs = view.draft?.layout()?.cols ?: return
        val w = if (fixed && c + 1 < xs.size) xs[c + 1] - xs[c] else 0f
        tstyle = (tstyle ?: TableStyle.EMPTY).withWidth(c, w).takeUnless { it.isEmpty }; render()
    }
    fun evenWidths() {
        val xs = view.draft?.layout()?.cols ?: return
        val n = xs.size - 1
        if (n <= 0) return
        tstyle = (tstyle ?: TableStyle.EMPTY).withWidths(FloatArray(n) { xs[n] / n }); render()
    }
    fun rowItems(anchor: View, at: IntArray? = null) = listOf(
        Item("↥", L.t("Zeile darüber einfügen")) { tableEdit({ e, p -> TextFormat.addRow(e, p, above = true) }) { s, r, _ -> s.insertRow(r) } },
        Item("↧", L.t("Zeile darunter einfügen")) { tableEdit({ e, p -> TextFormat.addRow(e, p) }) { s, r, _ -> s.insertRow(r + 1) } },
        Item("↑", L.t("Zeile nach oben")) { tableEdit({ e, p -> TextFormat.moveRow(e, p, -1) }) { s, r, _ -> if (r > 0) s.swapRows(r, r - 1) else s } },
        Item("↓", L.t("Zeile nach unten")) { tableEdit({ e, p -> TextFormat.moveRow(e, p, 1) }) { s, r, _ -> if (r + 1 < TextFormat.grid(input.text).size) s.swapRows(r, r + 1) else s } },
        null,
        Item("▧", L.t("Zeile füllen …")) { pickFill(anchor, ::rowCells, at) },
        Item("A", L.t("Textfarbe der Zeile …")) { pickTextColor(anchor, ::rowCells, at) },
        Item("B", L.t("Zeile fett")) { boldCells(rowCells()) },
        Item("▀", L.t("Erste Zeile als Kopfzeile")) {
            val g = TextFormat.grid(input.text); val head = g.firstOrNull()?.indices?.map { 0 to it } ?: emptyList()
            tstyle = (tstyle ?: TableStyle.EMPTY).withFill(head, 0x33808080); formatCells(head) { f, i -> if (i >= 0) f[i] = f[i] or TextLayout.BOLD }
        },
        null,
        Item("✕", L.t("Zeile löschen")) { val n = TextFormat.grid(input.text).size; tableEdit(TextFormat::removeRow) { s, r, _ -> if (n > 1) s.removeRow(r) else s } },
    )
    fun colItems(anchor: View, at: IntArray? = null) = listOf(
        Item("↤", L.t("Spalte links einfügen")) { tableEdit({ e, p -> TextFormat.addColumn(e, p, left = true) }) { s, _, c -> s.insertCol(c) } },
        Item("↦", L.t("Spalte rechts einfügen")) { tableEdit({ e, p -> TextFormat.addColumn(e, p) }) { s, _, c -> s.insertCol(c + 1) } },
        Item("←", L.t("Spalte nach links")) { tableEdit({ e, p -> TextFormat.moveColumn(e, p, -1) }) { s, _, c -> if (c > 0) s.swapCols(c, c - 1) else s } },
        Item("→", L.t("Spalte nach rechts")) { val n = colCount(); tableEdit({ e, p -> TextFormat.moveColumn(e, p, 1) }) { s, _, c -> if (c + 1 < n) s.swapCols(c, c + 1) else s } },
        null,
        Item("▧", L.t("Spalte füllen …")) { pickFill(anchor, ::colCells, at) },
        Item("A", L.t("Textfarbe der Spalte …")) { pickTextColor(anchor, ::colCells, at) },
        Item("B", L.t("Spalte fett")) { boldCells(colCells()) },
        null,
        Item("↔", L.t("Feste Breite (Text bricht um)")) { fixWidth(true) },
        Item("⇿", L.t("Breite automatisch")) { fixWidth(false) },
        Item("▥", L.t("Alle Spalten gleich breit")) { evenWidths() },
        null,
        Item("✕", L.t("Spalte löschen")) { val n = colCount(); tableEdit(TextFormat::removeColumn) { s, _, c -> if (n > 1) s.removeCol(c) else s } },
    )

    // Werkzeug-Gruppen brechen in weitere Zeilen um, statt seitlich zu scrollen
    val tools = FlowLayout(this, px(4f))
    // Formatierung (Text und Tabelle)
    val fmtGroup = line()
    fmtBtns.add(TextLayout.BOLD to tile(fmtGroup, styled("B", android.text.style.StyleSpan(android.graphics.Typeface.BOLD)), L.t("Fett")) { toggleFmt(TextLayout.BOLD) })
    fmtBtns.add(TextLayout.ITALIC to tile(fmtGroup, styled("I", android.text.style.StyleSpan(android.graphics.Typeface.ITALIC)), L.t("Kursiv")) { toggleFmt(TextLayout.ITALIC) })
    fmtBtns.add(TextLayout.UNDER to tile(fmtGroup, styled("U", android.text.style.UnderlineSpan()), L.t("Unterstrichen")) { toggleFmt(TextLayout.UNDER) })
    fmtBtns.add(TextLayout.STRIKE to tile(fmtGroup, styled("S", android.text.style.StrikethroughSpan()), L.t("Durchgestrichen")) { toggleFmt(TextLayout.STRIKE) })
    divider(fmtGroup)
    fun indent(by: Int) { input.setSelection(TextFormat.indent(input.text, input.selectionEnd.coerceAtLeast(0), by)); render() }
    lateinit var listBtn: TextView
    listBtn = tile(fmtGroup, "≡ ▾", L.t("Liste")) {
        if (pop?.isShowing == true) pop?.dismiss() else popMenu(listBtn, listOf(
            Item("•", L.t("Aufzählung")) { list("dot") },
            Item("1.", L.t("Nummerierte Liste")) { list("num") },
            Item(TextLayout.BOX_OPEN.toString(), L.t("Aufgaben-Liste")) { list("box") },
            Item("→", L.t("Pfeil-Liste")) { list("arrow") },
            null,
            Item("⇥", L.t("Einrücken")) { indent(1) },
            Item("⇤", L.t("Ausrücken")) { indent(-1) },
        ))
    }
    tools.addView(fmtGroup)
    // Tabelle
    val tableGroup = line()
    divider(tableGroup)
    tile(tableGroup, "⇥", L.t("Nächste Zelle (Tab)")) { tableEdit(TextFormat::nextCell) }
    lateinit var rowBtn: TextView
    rowBtn = tile(tableGroup, L.t("Zeile ▾"), L.t("Zeile")) { if (pop?.isShowing == true) pop?.dismiss() else popMenu(rowBtn, rowItems(rowBtn)) }
    lateinit var colBtn: TextView
    colBtn = tile(tableGroup, L.t("Spalte ▾"), L.t("Spalte")) { if (pop?.isShowing == true) pop?.dismiss() else popMenu(colBtn, colItems(colBtn)) }
    lateinit var cellFillBtn: TextView
    cellFillBtn = tile(tableGroup, "▧", L.t("Zellen füllen")) { if (pop?.isShowing == true) pop?.dismiss() else pickFill(cellFillBtn, { selectedCells() ?: listOf(here()) }) }
    lateinit var lineBtn: TextView
    lineBtn = tile(tableGroup, "▦", L.t("Linienstärke")) {
        if (pop?.isShowing == true) { pop?.dismiss(); return@tile }
        pop?.dismiss()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14f), px(12f), px(14f), px(12f))
            background = GradientDrawable().apply { setColor(Ui.PANEL); cornerRadius = 12 * d; setStroke(px(1f), Ui.LINE_STRONG) }
        }
        val curLw = tstyle?.lineWidth ?: 0f
        val presets = listOf(0f to "Auto", 0.4f to "0.4", 0.8f to "0.8", 1.2f to "1.2", 2f to "2.0", 3f to "3.0")
        val pRow = line()
        fun setLw(v: Float) {
            tstyle = (tstyle ?: TableStyle.EMPTY).withLineWidth(v).takeUnless { it.isEmpty }
            prefs.edit().putFloat("tableLinePt", v).apply()
            render()
        }
        presets.forEach { (w, lbl) ->
            val btn = TextView(this).apply {
                text = lbl; textSize = 13f; gravity = Gravity.CENTER; setPadding(px(8f), px(6f), px(8f), px(6f))
                styleTile(this, kotlin.math.abs(curLw - w) < 0.05f)
                setOnClickListener { setLw(w); pop?.dismiss() }
            }
            pRow.addView(btn, LinearLayout.LayoutParams(-2, px(34f)).apply { marginEnd = px(4f) })
        }
        card.addView(pRow)
        ui.slider(card, L.tc("Stärke", "line"), 0.2f, 4.0f, if (curLw > 0f) curLw else kotlin.math.max(size * 0.05f, 0.4f), false, { String.format(L.locale, "%.1f pt", it) }) { setLw(it) }
        card.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val pw = minOf(card.measuredWidth, root.width - px(24f))
        pop = android.widget.PopupWindow(card, pw, -2, false).apply {
            isOutsideTouchable = true; elevation = 10 * d
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            showAsDropDown(lineBtn, 0, -(lineBtn.height + card.measuredHeight + px(8f)))
        }
    }
    tools.addView(tableGroup)
    // Sonderzeichen ein-/ausklappen (Text)
    val symGroup = line()
    divider(symGroup)
    lateinit var symBtn: TextView
    symBtn = tile(symGroup, "Ω", L.t("Sonderzeichen")) { if (pop?.isShowing == true) pop?.dismiss() else showSyms(symBtn) }
    tools.addView(symGroup)
    // Sprache (Code)
    val langGroup = line()
    val langBtns = ArrayList<TextView>()
    for (l in Syntax.Lang.entries) langBtns.add(tile(langGroup, L.t(l.label), L.t(l.label)) { lang = l.key; render() }.apply { tag = l.key })
    tools.addView(langGroup)
    val toolsRow: View = tools

    // ---- Fenster: Sonderzeichen (bleibt offen für mehrere), Farben (zu nach der Wahl)
    fun insert(s: String) {
        val a = input.selectionStart.coerceAtLeast(0); val b = input.selectionEnd.coerceAtLeast(0)
        input.text.replace(minOf(a, b), maxOf(a, b), s)
        // Bruch: zuerst in den Zähler
        val k = s.indexOf("{}")
        if (k >= 0) input.setSelection(minOf(a, b) + k + 1)
    }
    val syms = listOf("x₂" to "_{}", "x²" to "^{}", "a/b" to "\\frac{}{}", "√" to "\\sqrt{}", "U̲" to "\\ul{}",
        "Ω" to "Ω", "µ" to "µ", "π" to "π", "φ" to "φ", "ω" to "ω", "Δ" to "Δ", "ε" to "ε", "τ" to "τ", "α" to "α",
        "‖" to "‖", "·" to "·", "≈" to "≈", "≤" to "≤", "≥" to "≥", "±" to "±", "→" to "→", "∞" to "∞", "°" to "°", "∠" to "∠", "∫" to "∫", "∑" to "∑")
    showSyms = { anchor ->
        popGrid(anchor, 7, syms.map { (label, ins) ->
            TextView(this).apply {
                text = label; textSize = 16f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER; typeface = Fonts.sans
                background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE) }
                setOnClickListener { insert(ins) }
            }
        }, 44f, 40f)
    }
    showColors = { anchor ->
        // E-Ink Schwarz-Weiß: Farben mit Namen statt bunter Kacheln
        if (Ui.mono) customColor(color) { c -> color = c; render() } else
        popGrid(anchor, 6, ToolConfig.PEN_COLORS.map { c ->
            View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(c)
                    val on = (c and 0xFFFFFF) == (color and 0xFFFFFF)
                    setStroke(if (on) px(3f) else px(1.5f), if (on) Ui.TEXT else if (Ui.dark) 0x66FFFFFF else Ui.LINE_STRONG)
                }
                setOnClickListener {
                    // markierter Text: nur der bekommt die Farbe (wie in Word); sonst das ganze Feld
                    val a = minOf(input.selectionStart, input.selectionEnd).coerceAtLeast(0); val b = maxOf(input.selectionStart, input.selectionEnd).coerceAtLeast(0)
                    val many = if (kind == TextKind.TABLE && cellA != null && cellA != cellB) selectedCells() else null
                    if (many != null) {
                        formatCellsRef?.invoke(many) { f, i -> if (i >= 0) f[i] = TextLayout.withColor(f[i], if ((c and 0xFFFFFF) == (color and 0xFFFFFF)) null else c) }
                    } else if (formatted() && a < b) {
                        val f = TextFormat.flagsOf(input.text)
                        for (i in a until b) f[i] = TextLayout.withColor(f[i], if ((c and 0xFFFFFF) == (color and 0xFFFFFF)) null else c)
                        TextFormat.apply(input.text, f)
                    } else color = c
                    pop?.dismiss(); render()
                }
            }
        } + wheelCell {
            val a = minOf(input.selectionStart, input.selectionEnd).coerceAtLeast(0); val b = maxOf(input.selectionStart, input.selectionEnd).coerceAtLeast(0)
            customColor(color) { c ->
                val many = if (kind == TextKind.TABLE && cellA != null && cellA != cellB) selectedCells() else null
                if (many != null) formatCellsRef?.invoke(many) { f, i -> if (i >= 0) f[i] = TextLayout.withColor(f[i], c) }
                else if (formatted() && a < b) {
                    val f = TextFormat.flagsOf(input.text)
                    for (i in a until b) f[i] = TextLayout.withColor(f[i], c)
                    TextFormat.apply(input.text, f); input.setSelection(a, b)
                } else color = c
                render()
            }
        }, 34f, 34f)
    }
    barView.addView(input, LinearLayout.LayoutParams(1, 1))

    // ---- Zeile 3: Aktionen (Hauptaktion rechts)
    val bottom = line()
    fun act(label: String, col: Int, f: () -> Unit) = bottom.addView(TextView(this).apply {
        text = label; textSize = 15f; setTextColor(col); gravity = Gravity.CENTER
        setPadding(px(12f), px(8f), px(12f), px(8f))
        background = getDrawable(R.drawable.bar_button)
        setOnClickListener { f() }
    })

    fun dot(v: View, c: Int, on: Boolean) {
        v.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(c)
            // Ring: auch Schwarz auf dunkler und Weiß auf heller Leiste sichtbar
            setStroke(if (on) px(3f) else px(1.5f), if (on) Ui.TEXT else if (Ui.dark) 0x66FFFFFF else Ui.LINE_STRONG)
        }
    }
    // (ein noch offenes Fenster für Größe, Breite oder Farbe kann nach dem Schließen des Felds bestätigt werden)
    var shown: TextBox? = null
    // Fassung der PDF, bevor hier getippt wurde (−1: sie war nicht aktuell; null: noch nichts getippt)
    var pdfBefore: Long? = null
    render = fun() {
        if (closed) return
        sizeLabel.text = "%.0f pt".format(size)
        kindChip.text = (if (kind == TextKind.TABLE) L.t("Tabelle") else L.t(kind.label)) + " ▾"
        fontChip.visibility = if (kind == TextKind.TEXT || kind == TextKind.TABLE) View.VISIBLE else View.GONE
        widthChip.visibility = if (kind == TextKind.TEXT) View.VISIBLE else View.GONE
        // aktuelle Breite gleich sehen: Auto, frei (kein Umbruch) oder in mm
        widthChip.text = L.t("Breite: {0}", when {
            wrapW == 0f -> L.t("frei")
            kotlin.math.abs(wrapW - room()) < 2f -> "Auto"
            else -> "%.0f mm".format(wrapW / 72f * 25.4f)
        }) + " ▾"
        fontChip.text = L.t(FontLib.label(this, font)).let { if (it.length > 12) it.take(11) + "…" else it } + " ▾"
        fmtGroup.visibility = if (formatted()) View.VISIBLE else View.GONE
        tableGroup.visibility = if (kind == TextKind.TABLE) View.VISIBLE else View.GONE
        symGroup.visibility = if (kind == TextKind.TEXT || kind == TextKind.TABLE || kind == TextKind.FORMULA) View.VISIBLE else View.GONE
        langGroup.visibility = if (kind == TextKind.CODE) View.VISIBLE else View.GONE
        toolsRow.visibility = if (kind == TextKind.NOTE) View.INVISIBLE else View.VISIBLE
        // Knöpfe zeigen die Formatierung an der Cursorstelle (bzw. was als Nächstes getippt wird)
        val at = (minOf(input.selectionStart, input.selectionEnd) - if (input.selectionStart == input.selectionEnd) 1 else 0).coerceAtLeast(0)
        val here = TextFormat.flagsOf(input.text).getOrElse(at) { 0 }
        for ((bit, b) in fmtBtns) styleTile(b, typing[bit] ?: (here and bit != 0))
        langBtns.forEach { styleTile(it, it.tag == lang) }
        dot(colorDot, color, false)
        val p = pos()
        if (p >= 0) {
            val b = box(p); tx = b.x; ty = b.y
            // wie ein Strich nach einer Pause sichern (nur öffnen zählt nicht)
            if (shown?.same(b)?.not() ?: (existing == null && b.text.isNotEmpty())) pane.s?.let { s ->
                if (pdfBefore == null) pdfBefore = if (pdfDirty(s.sha)) -1L else prefs.getLong("exSaved_${s.sha}", 0L)
                inkChanged(s, typing = true)
            }
            shown = b
            view.setDraft(p, b, existing, input.selectionEnd, input.selectionStart)
        }
        barView.post { reveal() }
    }

    val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
    fun close() {
        if (closed) return
        closed = true
        pop?.dismiss()
        textCursor = null; textSelect = null; textWidth = null; textCellMenu = null; textColWidth = null; textTableHandle = null; textMove = null; textCells = null; textRowHeight = null
        view.cellSel = null
        imm.hideSoftInputFromWindow(input.windowToken, 0)
        root.removeView(barView)
        imeWanted(false)
        view.clearDraft()
        textEdit = null
    }
    // Tabelle: leere Zellen am Ende gehören dazu (und nur geöffnet, z. B. mit Leerzeichen vom PC: nichts daran ändern)
    fun typed() = input.text.toString().let { if (kind == TextKind.TABLE || it == text0) it else it.trimEnd() }
    val put = { d: DocState ->
        val s = typed(); val p = pos()
        if (p >= 0) {
            val pg = d.page(pageId); val nu = if (if (kind == TextKind.TABLE) s.isEmpty() else s.isBlank()) null else box(p, s, done = true)
            if (existing != null && existing in pg.texts) { if (nu?.same(existing) != true) pg.swapText(existing, nu) } else if (nu != null) pg.texts.add(nu)
        }
    }
    val commit = {
        val s = typed()
        val open = !closed
        close()
        val page = pos()
        if (!open) Unit
        else if (page < 0) { if (s.isNotBlank()) toast(L.t("Die Seite gibt es nicht mehr – Text nicht eingefügt"), long = true) }
        else if (existing == null) {
            // Vorgaben fürs nächste neue Feld: nicht aus einem bearbeiteten alten, und Tabellen und Notizen haben ihre eigene Größe
            if (kind != TextKind.TABLE && kind != TextKind.NOTE) { prefs.edit().putString("textKind", kind.key).apply(); cfg.textSizePt = size }
            cfg.text.color = color
            if (kind == TextKind.CODE) prefs.edit().putString("codeLang", lang).apply()
            if (if (kind == TextKind.TABLE) s.isNotEmpty() else s.isNotBlank()) view.addTextBox(page, box(page, s, done = true))
            updateToolUi()
        } else box(page, s, done = true).let { b -> view.updateText(page, existing, s, b.size, b.color, b.kind, b.lang, b.spans, b.table, b.x, b.y, b.wrapW, b.font) }
    }
    val cancel = { close() }
    // ✕: auch aus dem schon Gesicherten nehmen; die PDF ist dann so aktuell wie vorher, außer sie wurde inzwischen neu geschrieben
    val discard = {
        cancel()
        pdfBefore?.let { was -> pane.s?.let { s ->
            inkChanged(s)
            if (was == prefs.getLong("exSaved_${s.sha}", 0L) && s.sha !in exporting) setPdfDirty(s.sha, false)
        } }
    }
    kindMenu = { anchor ->
        val kinds = if (kind == TextKind.TABLE) emptyList() else TextKind.entries.filter { it != TextKind.TABLE }
        val items = ArrayList<Item?>()
        for (k in kinds) items.add(Item(if (k == kind) "✓" else "", L.t(k.label)) { kind = k; render() })
        if (existing != null) {
            if (items.isNotEmpty()) items.add(null)
            items.add(Item("✕", if (kind == TextKind.TABLE) L.t("Tabelle löschen") else L.t("Löschen")) {
                close(); pos().let { p -> if (p >= 0) view.updateText(p, existing, "", size, color) }
            })
        }
        if (items.isNotEmpty()) popMenu(anchor, items)
    }
    header.removeView(kindChip)
    header.removeView(fontChip)
    header.removeView(widthChip)
    header.removeView(colorDot)
    act("✕", Ui.TEXT2) {
        if (input.text.isBlank() || input.text.toString() == text0) discard()
        else ui.confirm(L.t("Getipptes verwerfen?"), L.t("Es ist noch nicht auf der Seite und lässt sich nicht zurückholen."), L.t("Verwerfen"), danger = true) { discard() }
    }
    act(L.t("Fertig"), Ui.ACCENT_TEXT) { commit() }
    val acts = (0 until bottom.childCount).map { bottom.getChildAt(it) }
    bottom.removeAllViews()
    val sep = View(this).apply { setBackgroundColor(Ui.LINE_STRONG) }
    fun chipLp() = LinearLayout.LayoutParams(-2, px(36f)).apply { setMargins(0, 0, px(6f), 0) }
    var oneRow: Boolean? = null
    // eine Zeile, wenn alles nebeneinander passt (Querformat); sonst zwei: oben Art/Schrift/Breite und Fertig,
    // darunter Farbe/Größe/Werkzeuge (Handy, Hochformat, Tabelle) – nichts wird abgeschnitten
    fun arrange(one: Boolean) {
        if (oneRow == one) return
        oneRow = one
        (listOf(kindChip, fontChip, widthChip, colorDot, sizeBox, sep, toolsRow) + acts).forEach { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        for (i in barView.childCount - 1 downTo 0) if (barView.getChildAt(i) !== input) barView.removeViewAt(i)
        val dotLp = LinearLayout.LayoutParams(px(28f), px(28f)).apply { setMargins(px(2f), 0, px(8f), 0) }
        val sepLp = LinearLayout.LayoutParams(px(1f), px(22f)).apply { setMargins(px(6f), 0, px(10f), 0) }
        val tools = line().apply { addView(colorDot, dotLp); addView(sizeBox); addView(sep, sepLp); addView(toolsRow, LinearLayout.LayoutParams(-2, -2)) }
        val chips = line().apply { addView(kindChip, chipLp()); addView(fontChip, chipLp()); addView(widthChip, chipLp()) }
        if (one) {
            barView.orientation = LinearLayout.HORIZONTAL
            barView.addView(scroll(line().apply { addView(chips); addView(tools) }), LinearLayout.LayoutParams(0, -2, 1f))
            acts.forEach { barView.addView(it) }
        } else {
            barView.orientation = LinearLayout.VERTICAL
            val topRow = line()
            topRow.addView(scroll(chips), LinearLayout.LayoutParams(0, -2, 1f))
            acts.forEach { topRow.addView(it) }
            barView.addView(topRow, LinearLayout.LayoutParams(-1, -2))
            barView.addView(scroll(tools), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f) })
        }
    }
    fun barWidth(): Int {
        val tb = bar.bounds(android.graphics.RectF())
        val taken = if (bar.dock.vertical && !tb.isEmpty) tb.width().toInt() + px(12f) else 0
        return root.width - px(24f) - taken
    }
    fun fits(): Boolean {
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        var need = barView.paddingLeft + barView.paddingRight + px(18f + 38f + 17f + 8f)
        for (v in listOf(kindChip, fontChip, widthChip, sizeBox, toolsRow) + acts) if (v.visibility != View.GONE) { v.measure(spec, spec); need += v.measuredWidth }
        // niedriger Bildschirm (Handy quer): neben der Tastatur ist kaum Platz – eine Zeile zum Wischen, damit man sieht, was man schreibt
        return need <= barWidth() || resources.configuration.screenHeightDp < 500
    }
    arrange(fits())
    // Art gewechselt (Tabelle hat mehr Werkzeuge): neu entscheiden
    val render0 = render
    render = { render0(); barView.post { if (barView.parent != null) arrange(fits()) } }
    fun keyboard() { if (!input.hasFocus()) input.requestFocus(); imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
    textEdit = TextEdit(commit, cancel, view, put) { input.post { if (!closed) keyboard() } }
    textWidth = { w -> if (kind == TextKind.TEXT) { wrapW = w; render() } }
    textCursor = { i -> clearCells(); input.setSelection(i.coerceIn(0, input.text.length)); keyboard() }
    textSelect = { a, b -> input.setSelection(a.coerceIn(0, input.text.length), b.coerceIn(0, input.text.length)); keyboard() }
    // Linie zwischen zwei Spalten: die beiden teilen sich ihren Platz (eine wächst, die andere schrumpft);
    // nur der äußere Rand ändert die Breite der ganzen Tabelle
    textColWidth = { c, w ->
        val xs = view.draft?.layout()?.cols
        var s = tstyle ?: TableStyle.EMPTY
        if (xs != null && c + 2 < xs.size) {
            val total = xs[c + 2] - xs[c]; val min = size * 1.5f
            val a = w.coerceIn(min, total - min)
            s = s.withWidth(c, a).withWidth(c + 1, total - a)
        } else s = s.withWidth(c, w)
        tstyle = s; render()
    }
    textMove = { dx, dy -> tx += dx; ty += dy; render() }
    // Zeilen genauso: dazwischen teilen sich die zwei Zeilen die Höhe, unten ändert sich die Tabelle
    textRowHeight = { r, h ->
        val ys = view.draft?.layout()?.rows
        var s = tstyle ?: TableStyle.EMPTY
        if (ys != null && r + 2 < ys.size) {
            val total = ys[r + 2] - ys[r]; val min = size * 1.2f
            val a = h.coerceIn(min, total - min)
            s = s.withHeight(r, a).withHeight(r + 1, total - a)
        } else s = s.withHeight(r, h)
        tstyle = s.takeUnless { it.isEmpty }; render()
    }
    // Zellen aufziehen: Finger lange halten (oder Stift über die Zelle hinaus), weiterziehen = mehrere
    textCells = { i, phase, vx, vy ->
        val cell = TextFormat.cellAt(input.text, i)
        if (phase == 0) { cellA = cell; input.setSelection(i.coerceIn(0, input.text.length)) }
        cellB = cell
        showCellSel()
        if (phase == 2) {
            val loc = IntArray(2); view.getLocationInWindow(loc)
            val at = intArrayOf((loc[0] + vx).toInt(), (loc[1] + vy).toInt())
            val g = TextFormat.grid(input.text)
            val one = cellA == cellB
            // eine Zelle: ihr Text ist markiert – Tippen ersetzt ihn, B/I/U/S und Farbe wirken darauf
            if (one) g.getOrNull(cell.first)?.getOrNull(cell.second)?.let { input.setSelection(it.start, it.end) }
            keyboard()
            val cells = { selectedCells() ?: listOf(cell) }
            popMenu(view, listOf(
                Item("▧", if (one) L.t("Zelle füllen …") else L.t("Zellen füllen …")) { pickFill(view, cells, at) },
                Item("A", L.t("Textfarbe …")) { pickTextColor(view, cells, at) },
                Item("B", L.t("Fett")) { boldCells(cells()) },
                Item("⌫", L.t("Inhalt löschen")) {
                    val gg = TextFormat.grid(input.text)
                    val ranges = cells().mapNotNull { (r, c) -> gg.getOrNull(r)?.getOrNull(c) }.sortedByDescending { it.start }
                    busy = true
                    try { for (rg in ranges) input.text.delete(rg.start, rg.end) } finally { busy = false }
                    render()
                },
                null,
                Item("▤", L.t("Zeile …")) { popMenu(view, rowItems(view, at), at) },
                Item("▥", L.t("Spalte …")) { popMenu(view, colItems(view, at), at) },
            ), at)
        }
    }
    textTableHandle = { what, vx, vy ->
        val loc = IntArray(2); view.getLocationInWindow(loc)
        val at = intArrayOf((loc[0] + vx).toInt(), (loc[1] + vy).toInt())
        when (what) {
            0 -> popMenu(view, rowItems(view, at), at)
            1 -> popMenu(view, colItems(view, at), at)
            // „+“ unten/rechts: Zeile bzw. Spalte ans Ende
            2 -> tableEdit({ e, _ -> TextFormat.addRow(e, e.length) })
            else -> tableEdit({ e, _ -> TextFormat.addColumn(e, TextFormat.grid(e)[0].last().end) })
        }
    }
    // Finger lange auf einer Zelle: alles für Zeile und Spalte direkt dort
    textCellMenu = { i, vx, vy ->
        input.setSelection(i.coerceIn(0, input.text.length)); render()
        val loc = IntArray(2); view.getLocationInWindow(loc)
        val at = intArrayOf((loc[0] + vx).toInt(), (loc[1] + vy).toInt())
        // erst wählen, was gemeint ist – dann das passende Menü an derselben Stelle
        popMenu(view, listOf(
            Item("▤", L.t("Zeile …")) { popMenu(view, rowItems(view, at), at) },
            Item("▥", L.t("Spalte …")) { popMenu(view, colItems(view, at), at) },
            Item("▧", L.t("Zelle füllen …")) { pickFill(view, { listOf(here()) }, at) },
        ), at)
    }

    // Cursor woanders hingesetzt: vorgemerkte Formatierung verfällt
    var typedAt = -1
    onCursor = { if (textEdit != null) { if (input.selectionEnd != typedAt) typing.clear(); render() } }
    // Echte Tastatur: Tab = nächste Zelle, sonst einrücken (Android gäbe den Fokus dem nächsten Knopf, das weiter Getippte wäre weg).
    // Hoch, Runter, Pos1 und Ende gehen nach den Zeilen auf dem Papier – das Feld selbst ist einen Punkt breit und hielte jeden Buchstaben für eine Zeile
    input.setOnKeyListener { _, code, ev ->
        if (code == KeyEvent.KEYCODE_TAB && !ev.isCtrlPressed && !ev.isAltPressed) {
            if (ev.action == KeyEvent.ACTION_DOWN) {
                if (kind == TextKind.TABLE) tableEdit(TextFormat::nextCell)
                else input.text.replace(minOf(input.selectionStart, input.selectionEnd), maxOf(input.selectionStart, input.selectionEnd), TextLayout.INDENT)
            }
            return@setOnKeyListener true
        }
        val t = view.draft?.let { view.draftBody(it) }
        val go = when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MOVE_HOME -> -1
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MOVE_END -> 1
            else -> 0
        }
        if (go == 0 || t == null || kind == TextKind.FORMULA || ev.isCtrlPressed || ev.isAltPressed) return@setOnKeyListener false
        if (ev.action == KeyEvent.ACTION_DOWN) {
            val at = { i: Int -> caretAt(t, i) }; val from = input.selectionEnd
            val to = if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) TextLayout.lineStep(t, from, go, at) else TextLayout.lineEdge(t, from, go, at)
            if (ev.isShiftPressed) android.text.Selection.extendSelection(input.text, to) else input.setSelection(to)
        }
        true
    }
    input.addTextChangedListener(object : android.text.TextWatcher {
        var insAt = -1; var insN = 0
        override fun afterTextChanged(s: android.text.Editable?) {
            val e = s ?: return
            if (busy) return
            val at = insAt; val n = insN
            insAt = -1
            if (at >= 0 && n > 0) {
                busy = true
                try {
                    // vorgemerkte Formatierung auf das Getippte
                    if (typing.isNotEmpty() && formatted()) {
                        val f = TextFormat.flagsOf(e)
                        for (i in at until (at + n).coerceAtMost(f.size)) for ((bit, on) in typing) f[i] = if (on) f[i] or bit else f[i] and bit.inv()
                        TextFormat.apply(e, f)
                    }
                    if (n == 1 && e.getOrNull(at) == '\n' && formatted()) {
                        // Tabelle: Enter = neue Zeile in derselben Zelle (wie Word); Tab/⇥ = nächste Zelle
                        if (kind == TextKind.TABLE) e.replace(at, at + 1, TextLayout.CELL_BREAK.toString())
                        // Liste fortsetzen bzw. beenden
                        TextFormat.continueList(e, at)?.let { input.setSelection(it.coerceIn(0, e.length)) }
                    }
                    // ⇥ der Bildschirmtastatur, aus Excel eingefügt: nur eine Tabelle hat Zellen
                    if (kind != TextKind.TABLE) for (i in (at + n).coerceAtMost(e.length) - 1 downTo at) if (e[i] == '\t') e.replace(i, i + 1, TextLayout.INDENT)
                } finally { busy = false }
                typedAt = input.selectionEnd
            }
            render()
        }
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { if (!busy && c > 0) { insAt = a; insN = c; clearCells() } }
    })
    // über die ganze Bildschirmbreite (bis auf den Rand): so passen alle Gruppen in eine Zeile, auch das Ω
    // Werkzeugleiste an der Seite: die Textleiste endet davor und liegt nicht darüber
    val side = when (bar.dock) { Dock.RIGHT -> Gravity.START; Dock.LEFT -> Gravity.END; else -> Gravity.CENTER_HORIZONTAL }
    root.addView(barView, FrameLayout.LayoutParams(barWidth(), -2, Gravity.BOTTOM or side).apply {
        bottomMargin = px(10f)
        if (bar.dock == Dock.RIGHT) marginStart = px(12f)
        if (bar.dock == Dock.LEFT) marginEnd = px(12f)
    })
    // beim Schreiben gedreht: Leiste an die neue Breite anpassen (sonst ragt sie über den Rand, Fertig ist weg)
    root.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
            if (barView.parent == null) { v.removeOnLayoutChangeListener(this); return }
            if (r - l != or - ol) barView.post {
                val lp = barView.layoutParams as? FrameLayout.LayoutParams ?: return@post
                val nw = barWidth()
                if (barView.parent == null) return@post
                if (lp.width != nw) { lp.width = nw; barView.layoutParams = lp }
                arrange(fits())
            }
        }
    })
    // Tastatur auf/zu -> Stelle wieder über die Leiste holen
    barView.addOnLayoutChangeListener { _, _, t, _, _, _, ot, _, _ -> if (t != ot) reveal() }
    render()
    imeWanted(true)
    input.requestFocus()
    // neue Tabelle: in der ersten Zelle anfangen (das Fokussieren setzt den Cursor ans Ende)
    if (kind == TextKind.TABLE && existing == null) input.post { input.setSelection(0); render() }
    askIme(input)
}

/**
 * Vor einer neuen Tabelle: Zeilen × Spalten im Raster wählen (wie in Word) und die Schriftgröße; „Einfügen“ legt sie an
 * und öffnet sie zum Ausfüllen. Die Wahl bleibt fürs nächste Mal.
 */
internal fun EditorActivity.tablePicker(pane: Pane, page: Int, x: Float, y: Float) {
    var rows = prefs.getInt("tableRows", 3).coerceIn(1, 8)
    var cols = prefs.getInt("tableCols", 3).coerceIn(1, 8)
    var size = cfg.textSizePt
    val d = ui.d
    fun px(v: Float) = (v * d).toInt()
    ui.dialog(L.t("Tabelle"), width = 340) { c, close ->
        val label = TextView(this).apply { textSize = 15f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER }
        // Raster: antippen oder darüber ziehen = so viele Zeilen und Spalten
        val grid = object : View(this) {
            val n = 8
            val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            val r = android.graphics.RectF()
            override fun onDraw(cv: android.graphics.Canvas) {
                val cell = width / n.toFloat(); val gap = 3 * d
                for (i in 0 until n) for (j in 0 until n) {
                    val on = i < rows && j < cols
                    fill.color = if (on) Ui.ACCENT else Ui.TILE
                    r.set(j * cell + gap / 2, i * cell + gap / 2, (j + 1) * cell - gap / 2, (i + 1) * cell - gap / 2)
                    cv.drawRoundRect(r, 4 * d, 4 * d, fill)
                }
            }
            override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
                val cell = width / n.toFloat()
                cols = (e.x / cell).toInt().coerceIn(0, n - 1) + 1
                rows = (e.y / cell).toInt().coerceIn(0, n - 1) + 1
                label.text = L.t("{0} × {1} (Zeilen × Spalten)", rows, cols)
                invalidate()
                return true
            }
        }
        c.addView(grid, LinearLayout.LayoutParams(px(280f), px(280f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(4f) })
        label.text = L.t("{0} × {1} (Zeilen × Spalten)", rows, cols)
        c.addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f); bottomMargin = px(8f) })
        // Schriftgröße (bestimmt auch die Zellhöhe)
        val sizeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val sizeLabel = TextView(this).apply { textSize = 14f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER; minWidth = px(70f) }
        fun showSize() { sizeLabel.text = "%.0f pt".format(size) }
        fun step(s: String, f: () -> Unit) = sizeRow.addView(TextView(this).apply {
            text = s; textSize = 16f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE) }
            setOnClickListener { f(); showSize() }
        }, LinearLayout.LayoutParams(px(44f), px(38f)))
        sizeRow.addView(TextView(this).apply { text = L.t("Schrift"); textSize = 14f; setTextColor(Ui.TEXT2); setPadding(0, 0, px(12f), 0); minWidth = px(60f) })
        step("−") { size = (size / 1.15f).coerceAtLeast(6f) }
        sizeRow.addView(sizeLabel)
        step("+") { size = (size * 1.15f).coerceAtMost(48f) }
        showSize()
        c.addView(sizeRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(4f) })
        var linePt = prefs.getFloat("tableLinePt", 0f)
        val lineRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val lineLabel = TextView(this).apply { textSize = 14f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER; minWidth = px(70f) }
        fun showLine() { lineLabel.text = if (linePt <= 0f) "Auto" else String.format(L.locale, "%.1f pt", linePt) }
        fun stepLine(s: String, f: () -> Unit) = lineRow.addView(TextView(this).apply {
            text = s; textSize = 16f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 8 * d; setStroke(px(1f), Ui.LINE) }
            setOnClickListener { f(); showLine() }
        }, LinearLayout.LayoutParams(px(44f), px(38f)))
        lineRow.addView(TextView(this).apply { text = L.t("Linien"); textSize = 14f; setTextColor(Ui.TEXT2); setPadding(0, 0, px(12f), 0); minWidth = px(60f) })
        stepLine("−") { linePt = if (linePt <= 0.3f) 0f else (linePt - 0.2f).coerceAtLeast(0.2f) }
        lineRow.addView(lineLabel)
        stepLine("+") { linePt = if (linePt <= 0f) 0.4f else (linePt + 0.2f).coerceAtMost(4.0f) }
        showLine()
        c.addView(lineRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(4f) })
        ui.button(c, L.t("Einfügen"), primary = true) {
            close()
            prefs.edit().putInt("tableRows", rows).putInt("tableCols", cols).putFloat("tableLinePt", linePt).apply()
            // Breite: wächst mit dem Inhalt; Spaltenlinien ziehen setzt sie fest (dann bricht der Text um)
            // 1×1 wäre leer nicht von einem leeren Textfeld zu unterscheiden (verschwände beim Fertig): mindestens zwei Zellen
            textEditor(pane, page, x, y, null, TextKind.TABLE, TextFormat.newTable(if (cols * rows < 2) 2 else cols, rows), size, startLineWidth = linePt)
        }
    }
}

internal fun fontPickIntent() = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE)
    .setType("*/*").putExtra(android.content.Intent.EXTRA_MIME_TYPES, arrayOf("font/ttf", "font/otf", "font/sfnt", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream"))
