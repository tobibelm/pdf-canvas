package de.belm.pdfcanvas

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

// EditorActivity: Einstellfenster der Werkzeuge (Stifte, Marker, Formen, Farben).

internal fun EditorActivity.showToolPanel(t: Tool, anchor: View) {
    if (t == Tool.NONE) return
    popup?.dismiss()
    val host = PanelHost(this)
    // zweispaltig nur, wenn auch Platz dafür ist (Handy hochkant: einspaltig, sonst fehlen die Schieber)
    val wide = (bar.dock == Dock.TOP || bar.dock == Dock.BOTTOM) && resources.configuration.screenWidthDp >= 600
    fun page(width: Int = if (wide) 560 else 360, build: (LinearLayout) -> Unit) {
        val card = ui.card(width)
        build(card)
        if (wide) {
            // aufgeklappt an der Leiste: keine Titelzeile (Tippen daneben schließt), Inhalt flach in Spalten
            if (card.getChildAt(0)?.tag == PopupUi.HEADER) card.removeViewAt(0)
            if (card.tag != "cols") compactColumns(card, keepFirst = false)
            tightenSliders(card)
        }
        host.show(card)
    }
    lateinit var styleFor: () -> Unit
    val presetTool = t == Tool.PEN || t == Tool.MARKER || t == Tool.HILITE || t == Tool.UNDERLINE
    // „Ein Knopf“: zuerst nur die Liste der Stifte/Marker; der Stil liegt hinter „Bearbeiten“
    // Markieren/Unterstreichen wie der Textmarker: erst die Liste, der Stil (Farbe) hinter „Bearbeiten“
    var listMode = penGroup && (t == Tool.PEN || t == Tool.MARKER && !smartTool) || t == Tool.HILITE || t == Tool.UNDERLINE
    val back: (() -> Unit)? = if (listMode) ({ listMode = true; styleFor() }) else null

    fun presetMeta(kind: Tool) = when (kind) {
        Tool.MARKER -> Triple(cfg.markers, R.drawable.ic_marker, "marker:")
        Tool.HILITE -> Triple(cfg.hilites, R.drawable.ic_hilite, "hilite:")
        Tool.UNDERLINE -> Triple(cfg.underlines, R.drawable.ic_underline, "underline:")
        else -> Triple(cfg.pens, R.drawable.ic_pen, "pen:")
    }
    fun activeIdx(kind: Tool) = when (kind) {
        Tool.MARKER -> cfg.activeMarker; Tool.HILITE -> cfg.activeHilite; Tool.UNDERLINE -> cfg.activeUnderline; else -> cfg.activePen
    }
    fun setActiveIdx(kind: Tool, i: Int) {
        when (kind) {
            Tool.MARKER -> cfg.activeMarker = i; Tool.HILITE -> cfg.activeHilite = i
            Tool.UNDERLINE -> cfg.activeUnderline = i; else -> cfg.activePen = i
        }
    }
    fun presetTitle(kind: Tool) = when (kind) {
        Tool.MARKER -> L.t("Textmarker"); Tool.HILITE -> L.t("Text markieren"); Tool.UNDERLINE -> L.t("Unterstreichen"); else -> L.t("Stift")
    }
    fun paletteFor(kind: Tool) = if (kind == Tool.MARKER || kind == Tool.HILITE) ToolConfig.MARKER_COLORS else ToolConfig.PEN_COLORS

    /** Vorlage [from] an Stelle [to] schieben; die gewählte bleibt gewählt, die Leiste behält jede Farbe an ihrem Knopf. */
    fun moveStyle(kind: Tool, from: Int, to: Int) {
        val (styles, _, pre) = presetMeta(kind)
        val active = styles[activeIdx(kind)]
        val order = styles.indices.toMutableList().apply { add(to, removeAt(from)) }   // neue Stelle → alter Index
        val moved = order.map { styles[it] }
        styles.clear(); styles.addAll(moved)
        setActiveIdx(kind, styles.indexOf(active))
        // Leisten-Knöpfe zeigen auf Indizes: umschreiben, damit jeder Knopf seine Farbe behält
        val newOf = IntArray(order.size).also { a -> order.forEachIndexed { nu, old -> a[old] = nu } }
        saveSlots(loadSlots().map { k -> if (k.startsWith(pre)) k.substringAfter(':').toIntOrNull()?.let { pre + newOf.getOrElse(it) { it } } ?: k else k })
        cfg.save()
        if (!penGroup) { fillBar(); bar.build(); updateUndo() }
        updateToolUi()
    }

    /** Reihe aller Presets eines Werkzeugs zum Wählen, „+“ legt einen neuen an. */
    fun chooser(card: LinearLayout, kind: Tool, editOnReTap: Boolean = true) {
        val (styles, icon, pre) = presetMeta(kind)
        val cur = activeIdx(kind)
        val name = presetTitle(kind)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val s = (44 * ui.d).toInt()
        styles.forEachIndexed { i, st ->
            row.addView(ToolButton(this, icon, name).apply {
                // wie in der Leiste: Stift/Marker mit Farbstrich, Markieren/Unterstreichen als farbiges Symbol
                if (kind == Tool.HILITE || kind == Tool.UNDERLINE) { iconColor = st.color; wavy = st.wavy }
                else { accent = st.color; markerLook = kind == Tool.MARKER }
                accentDp = when (kind) {
                    Tool.MARKER -> 3f + st.widthMm * 0.6f
                    Tool.HILITE -> 5f
                    Tool.UNDERLINE -> 2.5f
                    else -> 1.8f + st.widthMm * 2.2f
                }
                isSelected = i == cur
                setOnClickListener {
                    if (editOnReTap && i == cur) listMode = false
                    setActiveIdx(kind, i)
                    updateToolUi(); styleFor()
                }
                // halten und ziehen: Reihenfolge ändern (gilt im Ausklappmenü und in der Leiste)
                if (styles.size > 1) setOnLongClickListener { v ->
                    v.startDragAndDrop(null, View.DragShadowBuilder(v), i, 0); v.alpha = 0.3f; true
                }
            }, LinearLayout.LayoutParams(s, s))
        }
        row.setOnDragListener { _, e ->
            val from = e.localState as? Int ?: return@setOnDragListener false
            when (e.action) {
                android.view.DragEvent.ACTION_DROP -> {
                    // Ziel: vor dem ersten Knopf, dessen Mitte rechts vom Finger liegt
                    var to = (0 until styles.size).firstOrNull { k -> row.getChildAt(k).let { e.x < it.left + it.width / 2f } } ?: styles.size
                    if (to > from) to--
                    if (to != from) moveStyle(kind, from, to)
                    true
                }
                android.view.DragEvent.ACTION_DRAG_ENDED -> { styleFor(); true }
                else -> true
            }
        }
        if (styles.size < ToolConfig.MAX_PENS) row.addView(ToolButton(this, R.drawable.ic_add, L.t("Neu")).apply {
            setOnClickListener {
                val used = styles.map { it.color }.toSet()
                val last = styles[cur]
                val c = paletteFor(kind).firstOrNull { it !in used } ?: last.color
                styles.add(ToolStyle(c, last.widthMm, last.pressure, last.strength, 1f))
                setActiveIdx(kind, styles.size - 1)
                val keys = ArrayList(loadSlots())
                val lastSlot = keys.indexOfLast { it.startsWith(pre) }
                if (lastSlot >= 0) keys.add(lastSlot + 1, pre + (styles.size - 1)) else keys.add(pre + (styles.size - 1))
                cfg.save(); saveSlots(keys)
                if (!penGroup) { fillBar(); bar.build(); updateUndo() }
                updateToolUi(); styleFor()
            }
        }, LinearLayout.LayoutParams(s, s))
        card.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
    }

    fun listPage(kind: Tool) = page { card ->
        ui.header(card, when (kind) { Tool.MARKER -> L.t("Textmarker"); Tool.HILITE -> L.t("Text markieren"); Tool.UNDERLINE -> L.t("Unterstreichen"); else -> L.t("Stifte") })
        if (wide) {
            // Leiste oben/unten: erst nur ein dünner Streifen – die Stifte nebeneinander, rechts „Bearbeiten“
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            chooser(row, kind)
            row.getChildAt(0).layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            row.addView(ui.textLink(L.t("Bearbeiten")) { listMode = false; styleFor() })
            card.addView(row)
            card.tag = "cols"
        } else {
            chooser(card, kind)
            ui.listRow(card, R.drawable.ic_pen, L.t("Bearbeiten")) { listMode = false; styleFor() }
        }
    }

    /** Kleines „Löschen“ ganz unten auf der Stil-Seite – bewusst klein und abseits, damit man es nicht versehentlich trifft. */
    fun deleteLink(card: LinearLayout, kind: Tool, requireBack: Boolean = true) {
        val (styles, _, pre) = presetMeta(kind)
        if (requireBack && back == null) return
        // immer da und immer gleich rot (bei allen Arten); der letzte bleibt, dann nur ein Hinweis
        val only = styles.size < 2
        card.addView(TextView(this).apply {
            text = L.t("{0} löschen", presetTitle(kind))
            textSize = 13f; setTextColor(Ui.NEGATIVE)
            setPadding(0, (14 * ui.d).toInt(), (12 * ui.d).toInt(), (2 * ui.d).toInt())
            setOnClickListener {
                if (only) { toast(L.t("Das ist die einzige – mindestens eine bleibt")); return@setOnClickListener }
                val cur = activeIdx(kind)
                val keys = ArrayList(loadSlots())
                val at = keys.indexOf(pre + cur)
                val left = keys.mapNotNullTo(ArrayList()) { k ->
                    val i = if (k.startsWith(pre)) k.substringAfter(':').toIntOrNull() else null
                    when { i == null -> k; i == cur -> null; i > cur -> pre + (i - 1); else -> k }
                }
                styles.removeAt(cur)
                val now = cur.coerceAtMost(styles.size - 1)
                setActiveIdx(kind, now)
                if (left.none { it.startsWith(pre) } && at >= 0) left.add(at.coerceIn(0, left.size), pre + now)
                cfg.save(); saveSlots(left)
                if (!penGroup) { fillBar(); bar.build(); updateUndo() }
                if (requireBack) listMode = true
                updateToolUi(); styleFor()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    fun colorPage(title: String, initial: Int, presets: IntArray, set: (Int) -> Unit) = page { card ->
        ui.header(card, title, onBack = { styleFor() })
        ui.colorPicker(card, initial, presets) { set(it); updateToolUi() }
    }
    /** Farbe wählen: überall gleich – Zeile „Farbe ●“, dahinter die Seite mit Hex, Farbring und Vorgaben. */
    fun colorLine(parent: LinearLayout, color: Int, presets: IntArray, set: (Int) -> Unit) {
        ui.colorRow(parent, color) { colorPage(L.t("Farbe"), color, presets, set) }
    }

    styleFor = {
        if (listMode && presetTool) listPage(t) else when (t) {
            Tool.NONE -> Unit
            // Stil des aktiven Stifts (aus dem Stift-Menü über ✎ erreichbar)
            Tool.PEN -> if (wide) page { card ->
                // aufgeklappt an der Leiste: drei Spalten mit kleinen Überschriften, Farben direkt als Reihe
                val st = cfg.pen
                ui.header(card, L.t("Stift bearbeiten"), onBack = back)
                val (look, feel, auto) = columns(card, L.t("Aussehen"), L.t("Druck"), L.t("Automatik"))
                colorLine(look, st.color, ToolConfig.PEN_COLORS) { st.color = it }
                ui.slider(look, L.t("Breite"), 0.1f, 3f, st.widthMm, true, { "%.2f mm".format(L.locale, it) }) { st.widthMm = it; updateToolUi() }
                ui.slider(look, L.t("Deckkraft"), 0.1f, 1f, st.opacity, false, { "${(it * 100).toInt()} %" }) { st.opacity = it; cfg.save() }
                lateinit var strength: android.widget.SeekBar
                ui.switchRow(feel, L.t("Druck"), null, st.pressure) { strength.isEnabled = it; strength.alpha = if (it) 1f else 0.4f; st.pressure = it; cfg.save() }
                strength = ui.slider(feel, L.t("Stärke"), 0.05f, 1f, st.strength, false, { "${(it * 100).toInt()} %" }) { st.strength = it; cfg.save() }
                strength.isEnabled = st.pressure; strength.alpha = if (st.pressure) 1f else 0.4f
                feel.addView(ui.textLink(L.t("Stiftdruck kalibrieren")) { popup?.dismiss(); Calibration.show(this, cfg) { updateToolUi() } })
                ui.switchRow(auto, L.t("Formen erkennen"), null, cfg.autoShape) { cfg.autoShape = it; cfg.save() }
                ui.switchRow(auto, L.t("Gerade Linie beim Halten"), null, cfg.autoLine) { cfg.autoLine = it; cfg.save() }
                deleteLink(auto, Tool.PEN)
                card.tag = "cols"
            } else page(360) { card ->
                val st = cfg.pen
                ui.header(card, L.t("Stift bearbeiten"), onBack = back)
                // Leiste oben/unten: links Aussehen, rechts Druck und Erkennen – sonst wird das Panel höher als der Platz unter der Leiste
                val (look, feel) = card to card
                val preview = StrokePreview(this, cfg, false).apply { style = st }
                // ausgeklappt an der Leiste oben/unten: flache Vorschau, damit das Panel niedrig bleibt
                if (wide) preview.layoutParams.height = (44 * ui.d).toInt()
                look.addView(preview)
                colorLine(look, st.color, ToolConfig.PEN_COLORS) { st.color = it }
                ui.slider(look, L.t("Breite"), 0.1f, 3f, st.widthMm, true, { "%.2f mm".format(L.locale, it) }) {
                    st.widthMm = it; preview.invalidate(); updateToolUi()
                }
                ui.slider(look, L.t("Deckkraft"), 0.1f, 1f, st.opacity, false, { "${(it * 100).toInt()} %" }) {
                    st.opacity = it; preview.invalidate(); cfg.save()
                }
                if (!wide) ui.divider(card)
                lateinit var strength: android.widget.SeekBar
                ui.switchRow(feel, L.t("Druck"), null, st.pressure) {
                    st.pressure = it; strength.isEnabled = it; strength.alpha = if (it) 1f else 0.4f; preview.invalidate(); cfg.save()
                }
                strength = ui.slider(feel, L.t("Druckstärke"), 0.05f, 1f, st.strength, false, { "${(it * 100).toInt()} %" }) {
                    st.strength = it; preview.invalidate(); cfg.save()
                }
                strength.isEnabled = st.pressure; strength.alpha = if (st.pressure) 1f else 0.4f
                ui.button(feel, L.t("Stiftdruck kalibrieren …")) { popup?.dismiss(); Calibration.show(this, cfg) { updateToolUi() } }
                ui.divider(feel)
                ui.switchRow(feel, L.t("Formen erkennen"), null, cfg.autoShape) { cfg.autoShape = it; cfg.save() }
                ui.switchRow(feel, L.t("Gerade Linie beim Halten"), null, cfg.autoLine) { cfg.autoLine = it; cfg.save() }
                deleteLink(feel, Tool.PEN)
            }
            // Smart-Marker: ein eigener Stil (Farbe, Breite), keine Vorlagen-Liste
            Tool.MARKER -> if (smartTool) page { card ->
                ui.header(card, L.t("Smart-Marker"), onBack = null)
                val st = cfg.smart
                val preview = StrokePreview(this, cfg, true).apply { style = st }
                card.addView(preview)
                colorLine(card, st.color, ToolConfig.MARKER_COLORS) { st.color = it }
                ui.slider(card, L.t("Breite"), 1.5f, 15f, st.widthMm, true, { "%.1f mm".format(L.locale, it) }) {
                    st.widthMm = it; preview.invalidate(); updateToolUi()
                }
                ui.hint(card, L.t("Auf PDF-Text aufsetzen markiert den Text (wie „Text markieren“), daneben malt er frei wie ein Textmarker."))
            } else page { card ->
                ui.header(card, L.t("Textmarker bearbeiten"), onBack = back)
                val mk = cfg.freeMarker
                val preview = StrokePreview(this, cfg, true).apply { style = mk }
                card.addView(preview)
                colorLine(card, mk.color, ToolConfig.MARKER_COLORS) { mk.color = it }
                ui.slider(card, L.t("Breite"), 1.5f, 15f, mk.widthMm, true, { "%.1f mm".format(L.locale, it) }) {
                    mk.widthMm = it; preview.invalidate(); updateToolUi()
                }
                deleteLink(card, Tool.MARKER)
            }
            // eigene Presets fürs Text-Markieren (wie die Stifte)
            Tool.HILITE -> page { card ->
                ui.header(card, L.t("Markierung bearbeiten"), onBack = { listMode = true; styleFor() })
                colorLine(card, cfg.hilite.color, ToolConfig.MARKER_COLORS) { cfg.hilite.color = it }
                deleteLink(card, Tool.HILITE)
            }
            Tool.UNDERLINE -> page { card ->
                ui.header(card, L.t("Unterstreichung bearbeiten"), onBack = { listMode = true; styleFor() })
                colorLine(card, cfg.underline.color, ToolConfig.PEN_COLORS) { cfg.underline.color = it }
                ui.switchRow(card, L.t("Wellig"), null, cfg.underline.wavy) { cfg.underline.wavy = it; cfg.save(); updateToolUi() }
                deleteLink(card, Tool.UNDERLINE)
            }
            Tool.SHAPE -> page(if (wide) 760 else 360) { card ->
                shapePanel(card, 5, wide, openFill = {
                    // gleiche Seite wie beim Rand (Hex, Farbring, Vorgaben); eigene Farben so durchsichtig wie die Vorgaben, erste Vorgabe = keine
                    page { c ->
                        ui.header(c, L.t("Füllung"), onBack = { styleFor() })
                        ui.colorPicker(c, if (cfg.shapeFill != 0) cfg.shapeFill else 0xFF1E88E5.toInt(), ToolConfig.FILL_COLORS) {
                            cfg.shapeFill = if (it == 0) 0 else ToolConfig.fillAlpha(it); cfg.save(); updateToolUi()
                        }
                    }
                }) { colorPage(L.t("Farbe"), cfg.shape.color, ToolConfig.PEN_COLORS) { c -> cfg.shape.color = c } }
            }
            Tool.TEXT -> page { card ->
                ui.header(card, L.t("Text"))
                colorLine(card, cfg.text.color, ToolConfig.PEN_COLORS) { cfg.text.color = it }
                ui.slider(card, L.t("Größe"), 6f, 40f, cfg.textSizePt, true, { "%.0f pt".format(it) }) { cfg.textSizePt = it; updateToolUi() }
            }
            Tool.ERASER -> if (wide) page { card ->
                // flach: Titel, Art und Größe in einer Zeile, Chips in einer Reihe, „Seite leeren“ klein rechts
                card.tag = "cols"   // nicht in Spalten aufteilen
                val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                top.addView(TextView(this).apply { text = L.t("Radierer"); textSize = 16f; setTextColor(Ui.TEXT); setPadding(0, 0, (12 * ui.d).toInt(), 0) })
                val seg = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                ui.segmented(seg, listOf(L.t("Ganzer Strich"), L.t("Teilweise")), if (cfg.eraserPartial) 1 else 0) { cfg.eraserPartial = it == 1; updateToolUi() }
                top.addView(seg, LinearLayout.LayoutParams((280 * ui.d).toInt(), -2))
                val sl = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                ui.slider(sl, L.t("Größe"), 4f, 40f, cfg.eraserDp, false, { "%.1f mm".format(L.locale, it * 25.4f / 160f) }) { cfg.eraserDp = it; updateToolUi() }
                top.addView(sl, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (10 * ui.d).toInt() })
                card.addView(top)
                val kinds = ERASE_KINDS
                ui.chips(card, kinds.map { L.t(it.second) }, kinds.indices.filter { kinds[it].first in cfg.eraseWhat }.toSet(), perRow = 7) { i, on ->
                    cfg.eraseWhat = if (on) cfg.eraseWhat + kinds[i].first else cfg.eraseWhat - kinds[i].first
                    cfg.save()
                }
                card.addView(TextView(this).apply {
                    text = L.t("Diese Seite komplett leeren"); textSize = 13f; setTextColor(Ui.NEGATIVE); gravity = Gravity.END
                    setPadding(0, (8 * ui.d).toInt(), (4 * ui.d).toInt(), 0)
                    setOnClickListener {
                        popup?.dismiss()
                        ui.confirm(L.t("Seite leeren?"), L.t("Alle Notizen dieser Seite werden gelöscht. Rückgängig geht trotzdem; sie bleiben außerdem unter „Frühere Fassungen“."), L.t("Leeren"), danger = true) {
                            val p = active.view.clearCurrentPage()
                            toast(if (p < 0) L.t("Auf dieser Seite ist nichts") else L.t("Seite {0} geleert", p + 1))
                        }
                    }
                }, LinearLayout.LayoutParams(-1, -2))
            } else page { card ->
                ui.header(card, L.t("Radierer"))
                ui.segmented(card, listOf(L.t("Ganzer Strich"), L.t("Teilweise")), if (cfg.eraserPartial) 1 else 0) { cfg.eraserPartial = it == 1; updateToolUi() }
                ui.slider(card, L.t("Größe"), 4f, 40f, cfg.eraserDp, false, { "%.1f mm".format(L.locale, it * 25.4f / 160f) }) { cfg.eraserDp = it; updateToolUi() }
                ui.label(card, L.t("Radiert"))
                val kinds = ERASE_KINDS
                ui.chips(card, kinds.map { L.t(it.second) }, kinds.indices.filter { kinds[it].first in cfg.eraseWhat }.toSet()) { i, on ->
                    cfg.eraseWhat = if (on) cfg.eraseWhat + kinds[i].first else cfg.eraseWhat - kinds[i].first
                    cfg.save()
                }
                ui.button(card, L.t("Diese Seite komplett leeren")) {
                    popup?.dismiss()
                    ui.confirm(L.t("Seite leeren?"), L.t("Alle Notizen dieser Seite werden gelöscht. Rückgängig geht trotzdem; sie bleiben außerdem unter „Frühere Fassungen“."), L.t("Leeren"), danger = true) {
                        val p = active.view.clearCurrentPage()
                        toast(if (p < 0) L.t("Auf dieser Seite ist nichts") else L.t("Seite {0} geleert", p + 1))
                    }
                }.setTextColor(Ui.NEGATIVE)
            }
            Tool.TAPE -> page { card ->
                ui.header(card, L.t("Abdeckband"))
                ui.segmented(card, listOf(L.t("Washi"), L.t("Haftnotiz")), cfg.tapeStyle) { i -> cfg.tapeStyle = i; cfg.save(); updateToolUi(); panes.forEach { it.view.refreshInk() } }
                colorLine(card, cfg.tape.color, ToolConfig.TAPE_COLORS) { cfg.tape.color = it }
                ui.slider(card, L.t("Breite"), 2f, 20f, cfg.tape.widthMm, true, { "%.0f mm".format(it) }) { cfg.tape.widthMm = it; updateToolUi() }
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                card.addView(row)
                fun half(label: String, open: Boolean) {
                    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    row.addView(box, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (4 * ui.d).toInt() })
                    ui.button(box, label) {
                        val n = active.view.setAllTapes(open)
                        toast(if (n == 0) L.t("In dieser PDF gibt es noch kein Abdeckband") else if (open) L.t("{0} aufgedeckt", n) else L.t("{0} abgedeckt", n))
                    }
                }
                half(L.t("Alle aufdecken"), true); half(L.t("Alle abdecken"), false)
            // Lernen: Textmarkierungen zudecken (alle oder nur eine Farbe); zugedeckt deckt Antippen einzeln auf
            lateinit var hideSwitch: android.widget.Switch
            hideSwitch = ui.switchRow(card, L.t("Textmarkierungen verdecken"), null, active.view.hideMarks) { on ->
                val v = active.view
                if (on && !v.hasMarks()) { toast(L.t("Noch nichts markiert – erst mit „Text markieren“ Wichtiges markieren")); popup?.dismiss() }
                else v.setHideMarks(on)
            }
            // gibt es mehrere Markierfarben: alle oder nur eine Farbe verdecken
            val markCols = active.view.markColors()
            if (markCols.size > 1) {
                val choices = intArrayOf(0) + markCols.toIntArray()
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val views = ArrayList<View>()
                fun styleAll() = views.forEachIndexed { i, v ->
                    val sel = (choices[i] and 0xFFFFFF) == (active.view.hideMarkColor and 0xFFFFFF) && (choices[i] == 0) == (active.view.hideMarkColor == 0)
                    if (i == 0) (v as TextView).also { t -> t.setTextColor(if (sel) 0xFF141415.toInt() else Ui.TEXT2); t.background = GradientDrawable().apply { setColor(if (sel) Ui.ACCENT else Ui.TILE); cornerRadius = 8 * ui.d; setStroke((1 * ui.d).toInt(), if (sel) Ui.ACCENT else Ui.LINE) } }
                    else v.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL; setColor(choices[i] or 0xFF000000.toInt())
                        setStroke((if (sel) 2 else 1) * ui.d.toInt().coerceAtLeast(1), if (sel) Ui.TEXT else Ui.LINE_STRONG)
                    }
                }
                choices.forEachIndexed { i, c ->
                    val v: View = if (i == 0) TextView(this).apply { text = L.t("Alle"); textSize = 14f; gravity = Gravity.CENTER; setPadding((12 * ui.d).toInt(), 0, (12 * ui.d).toInt(), 0) }
                        else View(this)
                    v.setOnClickListener {
                        active.view.hideMarkColor = c
                        active.view.setHideMarks(true)   // Farbe gewählt: gleich verdecken
                        if (!hideSwitch.isChecked) hideSwitch.isChecked = true
                        styleAll()
                    }
                    views.add(v)
                    row.addView(v, if (i == 0) LinearLayout.LayoutParams(-2, (34 * ui.d).toInt()).apply { marginEnd = (10 * ui.d).toInt() }
                        else LinearLayout.LayoutParams((32 * ui.d).toInt(), (32 * ui.d).toInt()).apply { marginEnd = (10 * ui.d).toInt() })
                }
                styleAll()
                card.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * ui.d).toInt() })
            }
            }
            Tool.LASSO -> page { card ->
                ui.header(card, if (snip) L.t("Ausschnitt") else L.t("Auswahl"))
                ui.segmented(card, listOf(L.t("Lasso"), L.t("Rechteck")), if (if (snip) cfg.snipRect else cfg.lassoRect) 1 else 0) { i ->
                    if (snip) cfg.snipRect = i == 1 else cfg.lassoRect = i == 1
                    cfg.save()
                }
                // was das Lasso einsammelt (wie beim Radierer)
                if (!snip) {
                    ui.label(card, L.t("Wählt aus"))
                    val kinds = ERASE_KINDS
                    ui.chips(card, kinds.map { L.t(it.second) }, kinds.indices.filter { kinds[it].first in cfg.lassoWhat }.toSet(), perRow = if (wide) 7 else 3) { i, on ->
                        cfg.lassoWhat = if (on) cfg.lassoWhat + kinds[i].first else cfg.lassoWhat - kinds[i].first
                        cfg.save()
                    }
                }
            }
        }
    }
    styleFor()
    popup = bar.showPopup(anchor, host)
}

/**
 * Leiste oben/unten: Inhalt unter der Kopfzeile der Reihe nach auf 2–3 Spalten verteilen (etwa gleich hoch),
 * damit das ausgeklappte Panel flach bleibt.
 */
internal fun EditorActivity.compactColumns(card: LinearLayout, keepFirst: Boolean = true) {
    val from = if (keepFirst) 1 else 0
    // Trennlinien weglassen: in Spalten stünden sie sonst einzeln am Spaltenende
    val all = (from until card.childCount).map { card.getChildAt(it) }
    if (all.size < 3) return
    all.filter { it.javaClass == View::class.java }.forEach { card.removeView(it) }
    val kids = (from until card.childCount).map { card.getChildAt(it) }
    val n = if (resources.configuration.screenWidthDp >= 1000) 3 else 2
    val colW = ((resources.configuration.screenWidthDp - 40) * ui.d / n - 28 * ui.d).toInt().coerceAtLeast(1)
    val hs = kids.map { it.measure(View.MeasureSpec.makeMeasureSpec(colW, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED); it.measuredHeight + (it.layoutParams as? android.view.ViewGroup.MarginLayoutParams).let { m -> (m?.topMargin ?: 0) + (m?.bottomMargin ?: 0) } }
    val target = hs.sum() / n
    kids.forEach { card.removeView(it) }
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    var col: LinearLayout? = null; var used = 0; var made = 0
    kids.forEachIndexed { i, v ->
        // neue Spalte, wenn die jetzige voll ist (Trennlinien am Spaltenanfang/-ende fallen weg)
        if (col == null || used >= target && made < n) {
            if (col != null) row.addView(View(this).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams((1 * ui.d).toInt().coerceAtLeast(1), LinearLayout.LayoutParams.MATCH_PARENT).apply { marginStart = (12 * ui.d).toInt(); marginEnd = (12 * ui.d).toInt() })
            col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            used = 0; made++
        }
        col!!.addView(v); used += hs[i]
    }
    card.addView(row)
}

/** In schmalen Spalten: Schieber-Beschriftung nur so breit wie der Text, Wertfeld schmaler – die Spur bekommt den Rest. */
internal fun EditorActivity.tightenSliders(v: View) {
    if (v is LinearLayout && v.childCount == 3 && v.getChildAt(1) is android.widget.SeekBar) {
        v.getChildAt(0).layoutParams = LinearLayout.LayoutParams((84 * ui.d).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
        v.getChildAt(2).layoutParams = LinearLayout.LayoutParams((80 * ui.d).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
        return
    }
    if (v is android.view.ViewGroup) for (i in 0 until v.childCount) tightenSliders(v.getChildAt(i))
}

/** Leiste oben/unten: drei Spalten mit kleinen grauen Überschriften, getrennt durch feine Linien. */
internal fun EditorActivity.columns(card: LinearLayout, a: String, b: String, c: String): Triple<LinearLayout, LinearLayout, LinearLayout> {
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val cols = listOf(a, b, c).mapIndexed { i, t ->
        if (i > 0) row.addView(View(this).apply { setBackgroundColor(Ui.LINE) },
            LinearLayout.LayoutParams((1 * ui.d).toInt().coerceAtLeast(1), LinearLayout.LayoutParams.MATCH_PARENT).apply { marginStart = (14 * ui.d).toInt(); marginEnd = (14 * ui.d).toInt() })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(android.widget.TextView(this).apply { text = t.uppercase(); textSize = 11f; letterSpacing = 0.08f; setTextColor(Ui.MUTED); setPadding(0, 0, 0, (6 * ui.d).toInt()) })
        // erste Spalte etwas breiter: dort stehen die Farben in einer Reihe
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, if (i == 0) 1.35f else 1f))
        col
    }
    card.addView(row)
    return Triple(cols[0], cols[1], cols[2])
}

/** Leiste oben/unten: Panel in zwei Spalten statt lang nach unten (unter bzw. über der Leiste ist die Höhe knapp). */
internal fun EditorActivity.twoColumns(card: LinearLayout): Pair<LinearLayout, LinearLayout> {
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (14 * ui.d).toInt() })
    row.addView(View(this).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams((1 * ui.d).toInt().coerceAtLeast(1), LinearLayout.LayoutParams.MATCH_PARENT))
    row.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (14 * ui.d).toInt() })
    card.addView(row)
    return left to right
}

internal fun EditorActivity.shapePanel(outer: LinearLayout, perRow: Int = 5, wide: Boolean = false, openFill: () -> Unit = {}, openColor: () -> Unit) {
    ui.header(outer, L.t("Formen"))
    // breit: links die Formen, rechts Farbe, Breite und Achsen
    val (card, side) = if (wide) twoColumns(outer) else outer to outer
    val icons = ArrayList<Pair<Shape, View>>()
    /** Symbole im Raster zeigen die gewählte Füllung der geschlossenen Formen. */
    fun refreshFills() { icons.forEach { (k, v) -> ((v as? LinearLayout)?.getChildAt(0) as? ShapeIcon)?.fill = if (k.closed) cfg.shapeFill else 0 } }
    // Farbe und Breite gehören zur gewählten Form: beim Wechsel neu füllen
    val styleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val axisBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun fillStyle() {
        styleBox.removeAllViews()
        // Farbwahlen sind überall gleich: Zeile „Rand/Farbe ●“ bzw. „Füllung ●“ mit eigener Seite (Hex, Ring, Vorgaben)
        val edge = if (cfg.shapeKind.closed) L.t("Rand") else L.t("Farbe")
        ui.colorRow(styleBox, cfg.shape.color, edge) { openColor() }
        if (cfg.shapeKind.closed) {
            val none = cfg.shapeFill == 0
            val row = ui.colorRow(styleBox, if (none) 0xFFFFFFFF.toInt() else cfg.shapeFill, L.t("Füllung")) { openFill() }
            if (none) ((row as? LinearLayout)?.getChildAt(1))?.foreground = NoneMark(Ui.TEXT2)
        }
        ui.slider(styleBox, L.t("Linienbreite"), 0.1f, 3f, cfg.shape.widthMm, true, { "%.2f mm".format(L.locale, it) }) { cfg.shape.widthMm = it; updateToolUi() }
        ui.switchRow(styleBox, L.t("Gestrichelt"), null, cfg.shapeDash) { cfg.shapeDash = it; cfg.save(); updateToolUi(); icons.forEach { (_, v) -> ((v as? android.view.ViewGroup)?.getChildAt(0) as? ShapeIcon)?.dash = it } }
        // Teilstriche gibt es nur bei Achsen und Kreuz
        axisBox.visibility = if (cfg.shapeKind == Shape.AXES || cfg.shapeKind == Shape.AXES4) View.VISIBLE else View.GONE
        // Die Höhe ändert sich (Flächen bekommen eine Füllzeile): das Fenster neu messen, sonst werden Füllung und Breite abgeschnitten
        var host: View? = styleBox
        while (host != null && host !is PanelHost) host = host.parent as? View
        (host as? PanelHost)?.let { h -> styleBox.post { h.onPageChanged?.invoke() } }
    }
    val gridBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun grid(shapes: List<Shape>) {
        val card = gridBox
        var row: LinearLayout? = null
        fun pad() { val r = row ?: return; while (r.childCount < perRow) r.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
        shapes.forEachIndexed { i, s ->
            if (i % perRow == 0) { pad(); row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; card.addView(row) }
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(0, (6 * ui.d).toInt(), 0, (4 * ui.d).toInt())
                setOnClickListener {
                    cfg.shapeKind = s; updateToolUi()
                    prefs.edit().putString(if (s.circuit) "shapeCircuit" else "shapeBasic", s.name).apply()
                    icons.forEach { (k, v) -> styleCell(v, k == s) }
                    fillStyle()
                }
            }
            cell.addView(ShapeIcon(this, s).apply { fill = if (s.closed) cfg.shapeFill else 0; dash = cfg.shapeDash }, LinearLayout.LayoutParams((44 * ui.d).toInt(), (34 * ui.d).toInt()))
            cell.addView(TextView(this).apply { text = L.tc(s.label, "shape"); textSize = 12f; setTextColor(Ui.TEXT2); gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            icons.add(s to cell)
            styleCell(cell, s == cfg.shapeKind)
            row!!.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins((2 * ui.d).toInt(), (2 * ui.d).toInt(), (2 * ui.d).toInt(), (2 * ui.d).toInt())
            })
        }
        pad()
    }
    // Schaltzeichen gehören zu den Formen: oben umschalten
    ui.segmented(card, listOf(L.t("Formen"), L.t("Schaltzeichen")), if (shapeCircuit) 1 else 0) { i ->
        val circuit = i == 1
        if (circuit == shapeCircuit) return@segmented
        shapeCircuit = circuit
        prefs.edit().putBoolean("shapeGroupCircuit", circuit).apply()
        val last = runCatching { Shape.valueOf(prefs.getString(if (circuit) "shapeCircuit" else "shapeBasic", "")!!) }.getOrNull()
        cfg.shapeKind = last?.takeIf { it.circuit == circuit } ?: Shape.entries.first { it.circuit == circuit }
        gridBox.removeAllViews(); icons.clear()
        grid(Shape.entries.filter { it.circuit == circuit })
        fillStyle()
        updateToolUi()
    }
    card.addView(gridBox)
    grid(Shape.entries.filter { it.circuit == shapeCircuit })
    if (!wide) ui.divider(card)
    side.addView(styleBox)
    fillStyle()
    // Achsen / Achsenkreuz: Teilstriche an/aus und ihr Abstand
    if (!shapeCircuit) {
        side.addView(axisBox)
        ui.label(axisBox, L.t("Achsen"))
        val tickBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ui.switchRow(axisBox, L.t("Teilstriche"), null, prefs.getBoolean("axisTicks", true)) { on ->
            prefs.edit().putBoolean("axisTicks", on).apply(); applyAxisTicks()
            tickBox.visibility = if (on) View.VISIBLE else View.GONE
        }
        axisBox.addView(tickBox)
        tickBox.visibility = if (prefs.getBoolean("axisTicks", true)) View.VISIBLE else View.GONE
        fillStyle()
        ui.slider(tickBox, L.t("Abstand"), 1f, 20f, prefs.getFloat("axisTickMm", 5f), false, { "%.0f mm".format(it) }) { v ->
            prefs.edit().putFloat("axisTickMm", Math.round(v).toFloat()).apply(); applyAxisTicks()
        }
    }
}

/** Teilstriche für neue Achsen aus den Einstellungen. */
internal fun EditorActivity.applyAxisTicks() {
    Shapes.tickMm = if (prefs.getBoolean("axisTicks", true)) prefs.getFloat("axisTickMm", 5f).coerceIn(1f, 20f) else 0f
}

internal fun EditorActivity.styleCell(v: View, on: Boolean) {
    v.background = GradientDrawable().apply {
        setColor(if (on) Ui.RAISED else Ui.TILE); cornerRadius = 8 * ui.d
        setStroke(ui.d.toInt().coerceAtLeast(1), if (on) Ui.ACCENT else Ui.LINE)
    }
}

/** Was der Radierer löschen darf (Chips im Radierer-Panel; Schlüssel siehe [ToolConfig.eraseWhat]). */
private val ERASE_KINDS = listOf("pen" to "Stift", "marker" to "Textmarker", "shape" to "Formen", "tape" to "Abdeckband", "text" to "Text", "hilite" to "Markierungen", "image" to "Bilder")
