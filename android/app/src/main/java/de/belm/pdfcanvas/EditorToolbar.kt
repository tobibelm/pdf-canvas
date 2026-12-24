package de.belm.pdfcanvas

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import de.belm.pdfcanvas.EditorActivity.Companion.CATALOG
import de.belm.pdfcanvas.EditorActivity.Companion.CATALOG_GROUPS
import de.belm.pdfcanvas.EditorActivity.Companion.REQ_IMAGE
import de.belm.pdfcanvas.EditorActivity.DragTag
import de.belm.pdfcanvas.EditorActivity.Slot
import de.belm.pdfcanvas.EditorActivity.ToolState
import org.json.JSONArray

// EditorActivity: Werkzeugleiste, Werkzeugwahl, Finger-Tipp-Befehle und der Leisten-Editor.

internal fun EditorActivity.defaultSlots(): List<String> =
    (0 until cfg.pens.size.coerceAtMost(3)).map { "pen:$it" } + listOf("marker:0", "hilite:0", "smart", "underline:0", "shape", "text", "table", "note", "eraser", "lasso", "snip", "tape", "ruler", "calc", "quick", "translate", "graph", "insert")

internal fun EditorActivity.loadSlots(): List<String> = runCatching {
    JSONArray(prefs.getString("barItems", null) ?: return@runCatching null).let { a -> (0 until a.length()).map { a.getString(it) } }
}.getOrNull()?.map { k ->
    when (k) {
        "hilite" -> "hilite:0"
        "underline" -> "underline:0"
        "setsquare" -> "ruler" // Lineal und Geodreieck sind jetzt ein Knopf
        "circuit" -> "shape"   // Schaltzeichen stecken jetzt in „Formen“
        else -> k
    }
}?.distinct()?.filter { k ->
    when {
        k.startsWith("pen:") -> k.substringAfter(':').toIntOrNull()?.let { it in cfg.pens.indices } == true
        k.startsWith("marker:") -> k.substringAfter(':').toIntOrNull()?.let { it in cfg.markers.indices } == true
        k.startsWith("hilite:") -> k.substringAfter(':').toIntOrNull()?.let { it in cfg.hilites.indices } == true
        k.startsWith("underline:") -> k.substringAfter(':').toIntOrNull()?.let { it in cfg.underlines.indices } == true
        else -> k in CATALOG.map { it.first }
    }
}?.filter { it != "undo" && it != "redo" && it != "learn" }?.let { list ->
    // einmalig: Lineal und Rechner in eine vorhandene Leiste aufnehmen (vor dem „+“)
    if (prefs.getBoolean("barMig4", false)) list else {
        val add = listOf("ruler", "calc").filter { it !in list }
        val out = if (add.isEmpty()) list else list.indexOf("insert").let { i -> if (i >= 0) list.take(i) + add + list.drop(i) else list + add }
        prefs.edit().putBoolean("barMig4", true).putString("barItems", JSONArray(out).toString()).apply()
        out
    }
}?.let { list ->
    // einmalig: Graph-Werkzeug hinter den Rechner
    if (prefs.getBoolean("barMig6", false) || "graph" in list) list else {
        val at = list.indexOf("calc")
        val out = if (at >= 0) list.take(at + 1) + "graph" + list.drop(at + 1) else list + "graph"
        prefs.edit().putBoolean("barMig6", true).putString("barItems", JSONArray(out).toString()).apply()
        out
    }
}?.let { list ->
    // einmalig: Notiz hinter Tabelle bzw. Text aufnehmen
    if (prefs.getBoolean("barMig7", false) || "note" in list) list else {
        val at = list.indexOf("table").takeIf { it >= 0 } ?: list.indexOf("text")
        val out = if (at >= 0) list.take(at + 1) + "note" + list.drop(at + 1) else list + "note"
        prefs.edit().putBoolean("barMig7", true).putString("barItems", JSONArray(out).toString()).apply()
        out
    }
}?.let { list ->
    // einmalig: Smart-Marker ist ein eigenes Werkzeug (hinter den Markern); „Text markieren“, das 0.37.1 aus der Leiste
    // genommen hatte, kommt zurück
    if (prefs.getBoolean("barMig9", false)) list else {
        val out = ArrayList(list)
        val after = { out.indexOfLast { it.startsWith("marker") || it.startsWith("hilite") }.let { if (it >= 0) it + 1 else out.size } }
        if (prefs.getBoolean("barMig8", false) && out.none { it.startsWith("hilite") }) out.add(after(), "hilite:0")
        if ("smart" !in out) out.add(after(), "smart")
        prefs.edit().putBoolean("barMig9", true).putString("barItems", JSONArray(out).toString()).apply()
        out
    }
}?.let { list ->
    // einmalig: Schnelleingabe hinter den Rechner
    if (prefs.getBoolean("barMig10", false) || "quick" in list) list else {
        val at = list.indexOf("calc")
        val out = if (at >= 0) list.take(at + 1) + "quick" + list.drop(at + 1) else list + "quick"
        prefs.edit().putBoolean("barMig10", true).putString("barItems", JSONArray(out).toString()).apply()
        out
    }
}?.let { list ->
    // einmalig: Übersetzer hinter die Schnelleingabe
    if (prefs.getBoolean("barMig11", false) || "translate" in list) list else {
        val at = list.indexOf("quick").takeIf { it >= 0 } ?: list.indexOf("calc")
        val out = if (at >= 0) list.take(at + 1) + "translate" + list.drop(at + 1) else list + "translate"
        prefs.edit().putBoolean("barMig11", true).putString("barItems", JSONArray(out).toString()).apply()
        out
    }
}?.let { list ->
    // einmalig: Abdeckband hinter Auswahl/Ausschnitt aufnehmen
    if (prefs.getBoolean("barMig5", false) || "tape" in list) list else {
        val at = list.indexOfLast { it == "snip" || it == "lasso" }
        val out = if (at >= 0) list.take(at + 1) + "tape" + list.drop(at + 1) else list + "tape"
        prefs.edit().putBoolean("barMig5", true).putString("barItems", JSONArray(out).toString()).apply()
        out
    }
} ?: defaultSlots() // Rückgängig/Wiederholen sind fest in der Leiste

/** Werkzeuge mit Vorlagen (Farben), die bei „Ein Knopf“ je als ein Knopf erscheinen. */
internal val PRESET_GROUPS = listOf("pen", "marker", "hilite", "underline")

/** „Ein Knopf“: alle Vorlagen einer Gruppe fallen an der Stelle der ersten zusammen. */
internal fun groupSlots(keys: List<String>) = keys.map { k -> PRESET_GROUPS.firstOrNull { k.startsWith("$it:") } ?: k }.distinct()

/** Umkehrung für „Leiste bearbeiten“ im Ein-Knopf-Modus: eine Gruppe steht für all ihre Vorlagen (in deren Reihenfolge). */
internal fun expandSlots(keys: List<String>, orig: List<String>) =
    keys.flatMap { k -> if (k in PRESET_GROUPS) orig.filter { it.startsWith("$k:") }.ifEmpty { listOf("$k:new") } else listOf(k) }

/** Knöpfe der Leiste: bei „ein Knopf“ fallen alle Stifte/Marker/Markierungen an der Stelle des ersten zusammen. */
internal fun EditorActivity.barKeys(): List<String> = loadSlots().let { keys -> if (!penGroup) keys else groupSlots(keys) }

// gespeicherte Leiste = vom Nutzer so gewollt: die einmaligen Ergänzungen (Notiz, Abdeckband, Smart-Marker) nicht mehr nachschieben
internal fun EditorActivity.saveSlots(keys: List<String>) = prefs.edit().putString("barItems", JSONArray(keys).toString())
    .putBoolean("barMig4", true).putBoolean("barMig5", true).putBoolean("barMig6", true).putBoolean("barMig7", true).putBoolean("barMig9", true).putBoolean("barMig10", true).putBoolean("barMig11", true).apply()

internal fun EditorActivity.slotIcon(key: String) = when {
    key.startsWith("pen") -> R.drawable.ic_pen
    key.startsWith("marker") -> R.drawable.ic_marker
    key.startsWith("hilite") -> R.drawable.ic_hilite
    key.startsWith("underline") -> R.drawable.ic_underline
    else -> CATALOG.firstOrNull { it.first == key }?.second ?: R.drawable.ic_add
}

internal fun EditorActivity.slotLabel(key: String) = when {
    key.startsWith("pen:") -> key.substringAfter(':').toIntOrNull()?.let { L.t("Stift {0}", it + 1) } ?: L.t("Stift (neu)")
    key.startsWith("marker:") -> key.substringAfter(':').toIntOrNull()?.let { L.t("Textmarker {0}", it + 1) } ?: L.t("Textmarker (neu)")
    key.startsWith("hilite:") -> key.substringAfter(':').toIntOrNull()?.let { L.t("Text markieren {0}", it + 1) } ?: L.t("Text markieren (neu)")
    key.startsWith("underline:") -> key.substringAfter(':').toIntOrNull()?.let { L.t("Unterstreichen {0}", it + 1) } ?: L.t("Unterstreichen (neu)")
    key == "pen" -> L.t("Stift")
    key == "marker" -> L.t("Textmarker")
    key == "hilite" -> L.t("Text markieren")
    key == "underline" -> L.t("Unterstreichen")
    else -> CATALOG.firstOrNull { it.first == key }?.third?.let { L.t(it) } ?: key
}

internal fun EditorActivity.buildToolbar() {
    bar = FloatingToolbar(root) { dk ->
        prefs.edit().putString("dock", dk.name).apply(); placeOverlays()
        if (slots.isNotEmpty()) updateToolUi()
    }
    fillBar()
    // eingeklappt ist die Leiste kurz: Menü-Knopf und Seitenzahl können wieder an ihren Platz
    bar.onCollapsedChanged = { prefs.edit().putBoolean("barCollapsed", it).apply(); window.decorView.post { clearOfBar() } }
    bar.along = prefs.getFloat("barAlong", -1f)
    bar.onPlaced = { prefs.edit().putFloat("barAlong", it).apply(); window.decorView.post { clearOfBar(); placeOverlays() } }
    val dock = runCatching { Dock.valueOf(prefs.getString("dock", "RIGHT")!!) }.getOrDefault(Dock.RIGHT)
    bar.setDock(dock)
    if (prefs.getBoolean("barCollapsed", false)) bar.setCollapsed(true)
}

/** Knöpfe nach der gespeicherten Liste neu einsetzen. */
internal fun EditorActivity.fillBar() {
    bar.clearItems(); slots.clear()
    bar.grip()
    for (key in barKeys()) {
        val b = ToolButton(this, slotIcon(key), slotLabel(key))
        b.setOnClickListener { slotTapped(key, b) }
        b.setOnLongClickListener { slotLongPressed(key, b) }
        bar.add(b); slots.add(Slot(key, b))
    }
    // keine eigene Trennlinie davor: passt die Leiste nicht ganz, rutscht dieser Knopf aus dem Bild und es stünden
    // zwei Linien direkt untereinander (die vor Rückgängig/Wiederholen trennt ohnehin)
    bar.add(ToolButton(this, R.drawable.ic_tune, L.t("Leiste bearbeiten")).apply { setOnClickListener { showBarEditor() } })
    // Rückgängig und Wiederholen: fest am Ende, auch wenn die Leiste scrollt oder eingeklappt ist
    undoBtn = ToolButton(this, R.drawable.ic_undo, L.t("Rückgängig")).apply { pinned = true; setOnClickListener { undoStep() }; bar.add(this) }
    redoBtn = ToolButton(this, R.drawable.ic_redo, L.t("Wiederholen")).apply { pinned = true; setOnClickListener { textEdit?.commit?.invoke(); active.view.redo() }; bar.add(this) }
}

internal fun EditorActivity.slotButton(key: String) = slots.firstOrNull { it.key == key }?.btn

/** Anker für Panels: der passende Knopf, sonst irgendeiner der Leiste. */
internal fun EditorActivity.anchorFor(vararg keys: String): View = keys.firstNotNullOfOrNull { slotButton(it) } ?: slots.firstOrNull()?.btn ?: root

internal fun EditorActivity.deselectTool() {
    if (currentTool == Tool.NONE) return
    currentTool = Tool.NONE
    cfg.hiliting = false; cfg.smarting = false
    panes.forEach { it.view.buttonPrev = null; it.view.tool = Tool.NONE }
    updateToolUi()
    if (!prefs.getBoolean("deselectHint", false)) {
        prefs.edit().putBoolean("deselectHint", true).apply()
        toast(L.t("Kein Werkzeug aktiv – Werkzeug gedrückt halten ändert den Stil"), long = true)
    }
}

private fun EditorActivity.slotLongPressed(key: String, b: ToolButton): Boolean {
    if (key == "ruler") { showRulerChooser(b); return true }
    val idx = key.substringAfter(':', "").toIntOrNull()
    val t = when {
        key.startsWith("pen") -> { if (idx != null) cfg.activePen = idx; Tool.PEN }
        key.startsWith("marker") -> { if (idx != null) cfg.activeMarker = idx; smartTool = false; Tool.MARKER }
        key == "smart" -> { smartTool = true; Tool.MARKER }
        key.startsWith("hilite") -> { if (idx != null) cfg.activeHilite = idx; Tool.HILITE }
        key.startsWith("underline") -> { if (idx != null) cfg.activeUnderline = idx; Tool.UNDERLINE }
        key == "shape" || key == "circuit" -> {
            val circuit = if (currentTool == Tool.SHAPE) shapeCircuit else prefs.getBoolean("shapeGroupCircuit", false)
            shapeCircuit = circuit
            val last = runCatching { Shape.valueOf(prefs.getString(if (circuit) "shapeCircuit" else "shapeBasic", "")!!) }.getOrNull()
            cfg.shapeKind = last?.takeIf { it.circuit == circuit } ?: Shape.entries.first { it.circuit == circuit }
            Tool.SHAPE
        }
        key == "text" -> { tableTool = false; noteTool = false; Tool.TEXT }
        key == "eraser" -> Tool.ERASER
        key == "tape" -> Tool.TAPE
        key == "lasso" -> { snip = false; Tool.LASSO }
        key == "snip" -> { snip = true; Tool.LASSO }
        else -> return false
    }
    pick(t, -1, b, openPanel = false)
    showToolPanel(t, b)
    return true
}

internal fun EditorActivity.slotTapped(key: String, b: ToolButton) {
    val idx = key.substringAfter(':', "").toIntOrNull()
    when {
        key.startsWith("pen:") && idx != null -> {
            if (currentTool == Tool.PEN && cfg.activePen == idx) deselectTool()
            else { cfg.activePen = idx; pick(Tool.PEN, -1, b, openPanel = false) }
        }
        key.startsWith("marker:") && idx != null -> {
            if (currentTool == Tool.MARKER && !smartTool && cfg.activeMarker == idx) deselectTool()
            else { cfg.activeMarker = idx; smartTool = false; pick(Tool.MARKER, -1, b, openPanel = false) }
        }
        key == "smart" -> if (currentTool == Tool.MARKER && smartTool) deselectTool() else { smartTool = true; pick(Tool.MARKER, -1, b, openPanel = false) }
        key.startsWith("hilite:") && idx != null -> {
            if (currentTool == Tool.HILITE && cfg.activeHilite == idx) deselectTool()
            else { cfg.activeHilite = idx; pick(Tool.HILITE, -1, b, openPanel = false) }
        }
        key.startsWith("underline:") && idx != null -> {
            if (currentTool == Tool.UNDERLINE && cfg.activeUnderline == idx) deselectTool()
            else { cfg.activeUnderline = idx; pick(Tool.UNDERLINE, -1, b, openPanel = false) }
        }
        key == "pen" -> if (currentTool == Tool.PEN) deselectTool() else pick(Tool.PEN, -1, b, openPanel = false)
        key == "marker" -> if (currentTool == Tool.MARKER && !smartTool) deselectTool() else { smartTool = false; pick(Tool.MARKER, -1, b, openPanel = false) }
        key == "hilite" -> if (currentTool == Tool.HILITE) deselectTool() else pick(Tool.HILITE, -1, b, openPanel = false)
        key == "underline" -> if (currentTool == Tool.UNDERLINE) deselectTool() else pick(Tool.UNDERLINE, -1, b, openPanel = false)
        key == "shape" || key == "circuit" -> {
            val circuit = if (currentTool == Tool.SHAPE) shapeCircuit else prefs.getBoolean("shapeGroupCircuit", false)
            if (currentTool == Tool.SHAPE && shapeCircuit == circuit) { deselectTool(); return }
            shapeCircuit = circuit
            val last = runCatching { Shape.valueOf(prefs.getString(if (circuit) "shapeCircuit" else "shapeBasic", "")!!) }.getOrNull()
            cfg.shapeKind = last?.takeIf { it.circuit == circuit } ?: Shape.entries.first { it.circuit == circuit }
            pick(Tool.SHAPE, -1, b, openPanel = false)
        }
        key == "text" -> if (currentTool == Tool.TEXT && !tableTool && !noteTool) deselectTool() else { tableTool = false; noteTool = false; pick(Tool.TEXT, -1, b, openPanel = false) }
        // Tabelle: Text-Werkzeug, das beim Antippen eine Tabelle anlegt
        key == "table" -> if (currentTool == Tool.TEXT && tableTool) deselectTool() else { tableTool = true; noteTool = false; pick(Tool.TEXT, -1, b, openPanel = false) }
        key == "note" -> if (currentTool == Tool.TEXT && noteTool) deselectTool() else { noteTool = true; tableTool = false; pick(Tool.TEXT, -1, b, openPanel = false) }
        key == "eraser" -> if (currentTool == Tool.ERASER) deselectTool() else pick(Tool.ERASER, -1, b, openPanel = false)
        key == "tape" -> if (currentTool == Tool.TAPE) deselectTool() else pick(Tool.TAPE, -1, b, openPanel = false)
        key == "lasso" -> if (currentTool == Tool.LASSO && !snip) deselectTool() else { snip = false; pick(Tool.LASSO, -1, b, openPanel = false) }
        key == "snip" -> if (currentTool == Tool.LASSO && snip) deselectTool() else { snip = true; pick(Tool.LASSO, -1, b, openPanel = false) }
        key == "insert" -> if (popup?.isShowing == true) popup?.dismiss() else showInsertMenu(b)
        // Lineal/Geodreieck: antippen schaltet das zuletzt gewählte ein bzw. aus, Gedrückthalten wählt Lineal oder Geodreieck
        key == "ruler" -> { toggleRuler(active.view.ruler.kind.takeIf { it != Ruler.Kind.NONE } ?: chosenRulerKind()); updateToolUi() }
        key == "image" -> { pendingPane = active; startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), REQ_IMAGE) }
        key == "camera" -> takePhoto()
        key == "calc" -> showCalc(b)
        key == "quick" -> showQuickBar()
        key == "translate" -> showTranslate()
        key == "graph" -> if (graphWin != null) hideGraph() else showGraph()
        key == "page" -> newPageDialog()
        key == "margin" -> showMarginPanel(active.view.currentPage(), b)
    }
}

/** Werkzeug wählen (nochmaliges Antippen wählt in [slotTapped] ab; Stil über Gedrückthalten oder den Stil-Knopf). */
internal fun EditorActivity.pick(t: Tool, pen: Int, btn: View, openPanel: Boolean = false) {
    val same = currentTool == t
    currentTool = t
    cfg.hiliting = t == Tool.HILITE
    cfg.smarting = t == Tool.MARKER && smartTool
    if (t == Tool.MARKER || t == Tool.HILITE) { hiliteMode = t == Tool.HILITE; prefs.edit().putBoolean("hiliteMode", hiliteMode).apply() }
    // gewählt, während eine Stifttaste gehalten wird: nach dem Abheben gilt die Wahl, nicht das Werkzeug von vorher
    panes.forEach { it.view.buttonPrev = null; it.view.tool = t }
    if (pen >= 0) cfg.activePen = pen
    updateToolUi()
    if (same && openPanel) showToolPanel(t, btn)
}

internal fun EditorActivity.toolState() = ToolState(currentTool, currentTool == Tool.LASSO && snip,
    when (currentTool) {
        Tool.PEN -> cfg.activePen; Tool.MARKER -> cfg.activeMarker
        Tool.HILITE -> cfg.activeHilite; Tool.UNDERLINE -> cfg.activeUnderline
        else -> 0
    },
    if (currentTool == Tool.SHAPE) cfg.shapeKind else null, currentTool == Tool.MARKER && smartTool)

internal fun EditorActivity.applyTool(st: ToolState) {
    when (st.tool) {
        Tool.PEN -> cfg.activePen = st.idx.coerceIn(0, cfg.pens.size - 1)
        Tool.MARKER -> { smartTool = st.smart; if (!st.smart) cfg.activeMarker = st.idx.coerceIn(0, cfg.markers.size - 1) }
        Tool.HILITE -> cfg.activeHilite = st.idx.coerceIn(0, cfg.hilites.size - 1)
        Tool.UNDERLINE -> cfg.activeUnderline = st.idx.coerceIn(0, cfg.underlines.size - 1)
        Tool.SHAPE -> st.shape?.let { shapeCircuit = it.circuit; cfg.shapeKind = it }
        Tool.LASSO -> snip = st.snip
        else -> {}
    }
    pick(st.tool, -1, root, openPanel = false)
}

// ---- Tippen mit zwei / drei Fingern: Befehl frei wählbar ----
/** Befehl für das Tippen mit [fingers] (3 oder 4) Fingern; eigene Schlüssel, damit die alte 2/3-Finger-Belegung nicht mitwandert. */
/** Werkzeug, solange Stifttaste [k] (0 oder 1) gehalten wird; null = normal weiterschreiben. */
internal val PEN_BUTTON_TOOLS = listOf("eraser" to Tool.ERASER, "marker" to Tool.MARKER, "hilite" to Tool.HILITE, "lasso" to Tool.LASSO, "none" to null)
internal fun EditorActivity.penButton(k: Int): Tool? =
    (PEN_BUTTON_TOOLS.firstOrNull { it.first == prefs.getString("penButton$k", "eraser") } ?: PEN_BUTTON_TOOLS[0]).second

internal fun EditorActivity.tapCmd(fingers: Int) = prefs.getString("fingerTap$fingers", if (fingers == 3) "undo" else "redo")!!

/** Finger-Tippen auf ein Werkzeug: ist es schon aktiv ([on]), zurück zum vorigen (sonst Stift), sonst wählen. */
private fun EditorActivity.tapToggle(on: Boolean, select: () -> Unit) {
    if (on) applyTool(toolPrev ?: ToolState(Tool.PEN, false, cfg.activePen, null)) else select()
}

/** Ein Schritt zurück. Offenes Textfeld: das Getippte; war nichts getippt, geht nur das Feld zu – sonst verschwände dahinter noch ein Strich. */
internal fun EditorActivity.undoStep() {
    val t = textEdit
    val v = t?.view ?: active.view
    val last = v.history.last
    t?.commit?.invoke()
    if (t == null || v.history.last !== last) v.undo()
}

internal fun EditorActivity.runTap(cmd: String) {
    when (cmd) {
        "undo" -> undoStep()
        "redo" -> { textEdit?.commit?.invoke(); active.view.redo() }
        "eraser" -> tapToggle(currentTool == Tool.ERASER) { pick(Tool.ERASER, -1, root, openPanel = false) }
        // wie der Radierer: einmal tippen = Werkzeug, nochmal = zurück zum vorigen
        "marker" -> tapToggle(currentTool == Tool.MARKER && !smartTool) { smartTool = false; pick(Tool.MARKER, -1, root, openPanel = false) }
        "smart" -> tapToggle(currentTool == Tool.MARKER && smartTool) { smartTool = true; pick(Tool.MARKER, -1, root, openPanel = false) }
        "hilite" -> tapToggle(currentTool == Tool.HILITE) { pick(Tool.HILITE, -1, root, openPanel = false) }
        "underline" -> tapToggle(currentTool == Tool.UNDERLINE) { pick(Tool.UNDERLINE, -1, root, openPanel = false) }
        "lasso" -> tapToggle(currentTool == Tool.LASSO && !snip) { snip = false; pick(Tool.LASSO, -1, root, openPanel = false) }
        "snip" -> tapToggle(currentTool == Tool.LASSO && snip) { snip = true; pick(Tool.LASSO, -1, root, openPanel = false) }
        "text" -> tapToggle(currentTool == Tool.TEXT && !tableTool && !noteTool) { tableTool = false; noteTool = false; pick(Tool.TEXT, -1, root, openPanel = false) }
        "shape" -> tapToggle(currentTool == Tool.SHAPE) { pick(Tool.SHAPE, -1, root, openPanel = false) }
        "tape" -> tapToggle(currentTool == Tool.TAPE) { pick(Tool.TAPE, -1, root, openPanel = false) }
        "last" -> toolPrev?.let { applyTool(it) }
        // nur die aktive PDF umschalten (wird für diese Datei gemerkt)
        "nightAll" -> applyNightState(!nightActiveNow())
        "night" -> active.s?.let { s -> setDocPaper(s.sha, if (active.view.night) "light" else "dark") }
        "fit" -> active.view.fitWidth()
    }
}

internal fun EditorActivity.keepScreen(on: Boolean) {
    if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
}

internal fun EditorActivity.pageOff(sha: String) = pageOffs.getOrPut(sha) { prefs.getInt("pageOff_$sha", 1) }

internal fun EditorActivity.setPageOff(sha: String, o: Int) {
    pageOffs[sha] = o
    prefs.edit().apply { if (o > 1) putInt("pageOff_$sha", o) else remove("pageOff_$sha") }.apply()
}

/** Die zuletzt gewählte Form der Gruppe (Formen oder Schaltzeichen) – sie steht im Werkzeug-Symbol. */
internal fun EditorActivity.shapeIconKind(circuit: Boolean): Shape =
    if (cfg.shapeKind.circuit == circuit) cfg.shapeKind
    else runCatching { Shape.valueOf(prefs.getString(if (circuit) "shapeCircuit" else "shapeBasic", "")!!) }.getOrNull()
        ?.takeIf { it.circuit == circuit } ?: Shape.entries.first { it.circuit == circuit }

internal fun EditorActivity.updateToolUi() {
    val t = currentTool
    if (t != Tool.NONE && chromeHidden) hideChrome(false)
    // „Letztes Werkzeug“: nur ein anderes Werkzeug zählt, nicht eine andere Form oder ein anderer Stift desselben
    if (t != Tool.NONE) toolState().let { if (it != toolNow) { if (it.tool != toolNow?.tool || it.snip != toolNow?.snip || it.smart != toolNow?.smart) toolPrev = toolNow; toolNow = it } }
    val ruler = active.view.ruler.kind
    for (sl in slots) {
        val b = sl.btn
        val idx = sl.key.substringAfter(':', "").toIntOrNull()
        b.flyout = false
        when {
            sl.key.startsWith("pen:") && idx != null && idx in cfg.pens.indices -> {
                val st = cfg.pens[idx]
                b.isSelected = t == Tool.PEN && cfg.activePen == idx
                b.accent = st.color; b.accentDp = 1.8f + st.widthMm * 2.2f; b.flyout = b.isSelected
                b.tipLabel = penTip(sl.key, st.color, st.widthMm)
            }
            sl.key.startsWith("marker:") && idx != null && idx in cfg.markers.indices -> {
                val st = cfg.markers[idx]
                b.isSelected = t == Tool.MARKER && !smartTool && cfg.activeMarker == idx
                b.accent = lightInk(st.color); b.accentDp = 3f + st.widthMm * 0.6f; b.markerLook = true; b.flyout = b.isSelected
                b.tipLabel = penTip(sl.key, st.color, st.widthMm)
            }
            sl.key.startsWith("hilite:") && idx != null && idx in cfg.hilites.indices -> {
                val st = cfg.hilites[idx]
                b.isSelected = t == Tool.HILITE && cfg.activeHilite == idx
                b.iconColor = lightInk(st.color); b.flyout = b.isSelected
                b.tipLabel = penTip(sl.key, st.color, null)
            }
            sl.key.startsWith("underline:") && idx != null && idx in cfg.underlines.indices -> {
                val st = cfg.underlines[idx]
                b.isSelected = t == Tool.UNDERLINE && cfg.activeUnderline == idx
                b.iconColor = st.color; b.wavy = st.wavy; b.flyout = b.isSelected
            }
            sl.key == "pen" -> { b.isSelected = t == Tool.PEN; b.accent = cfg.pen.color; b.accentDp = 1.8f + cfg.pen.widthMm * 2.2f; b.flyout = b.isSelected }
            sl.key == "marker" -> {
                b.isSelected = t == Tool.MARKER && !smartTool; b.accent = lightInk(cfg.freeMarker.color); b.accentDp = 3f + cfg.freeMarker.widthMm * 0.6f; b.markerLook = true; b.flyout = b.isSelected
            }
            // Stift/Marker: Farbe als Strich darunter; die übrigen Werkzeuge: Symbol selbst in ihrer Farbe
            sl.key == "smart" -> { b.isSelected = t == Tool.MARKER && smartTool; b.accent = lightInk(cfg.smart.color); b.accentDp = 3f + cfg.smart.widthMm * 0.6f; b.markerLook = true; b.flyout = b.isSelected }
            sl.key == "hilite" -> { b.isSelected = t == Tool.HILITE; b.iconColor = lightInk(cfg.hilite.color); b.flyout = b.isSelected }
            sl.key == "underline" -> { b.isSelected = t == Tool.UNDERLINE; b.iconColor = cfg.underline.color; b.flyout = b.isSelected }
            sl.key == "shape" -> { b.glyphKind = shapeIconKind(shapeCircuit); b.glyphFill = if (shapeIconKind(shapeCircuit).closed) cfg.shapeFill else 0; b.glyphDash = cfg.shapeDash; b.isSelected = t == Tool.SHAPE; b.iconColor = cfg.shape.color; b.flyout = b.isSelected }
            sl.key == "text" -> { b.isSelected = t == Tool.TEXT && !tableTool && !noteTool; b.iconColor = cfg.text.color; b.flyout = b.isSelected }
            sl.key == "table" -> b.isSelected = t == Tool.TEXT && tableTool
            sl.key == "note" -> b.isSelected = t == Tool.TEXT && noteTool
            sl.key == "eraser" -> { b.isSelected = t == Tool.ERASER; b.flyout = b.isSelected }
            sl.key == "tape" -> { b.isSelected = t == Tool.TAPE; b.iconColor = cfg.tape.color; b.flyout = b.isSelected }
            sl.key == "lasso" -> { b.isSelected = t == Tool.LASSO && !snip; b.flyout = b.isSelected }
            sl.key == "snip" -> { b.isSelected = t == Tool.LASSO && snip; b.flyout = b.isSelected }
            // Rechner offen: Knopf leuchtet wie ein aktives Werkzeug (antippen schließt ihn wieder)
            sl.key == "calc" -> b.isSelected = calcWin != null
            sl.key == "graph" -> b.isSelected = graphWin != null
            sl.key == "quick" -> b.isSelected = quickPop != null
            sl.key == "translate" -> b.isSelected = trWin != null
            sl.key == "ruler" -> {
                b.isSelected = ruler != Ruler.Kind.NONE
                b.setIcon(if ((if (ruler != Ruler.Kind.NONE) ruler else chosenRulerKind()) == Ruler.Kind.SET_SQUARE) R.drawable.ic_setsquare else R.drawable.ic_ruler)
            }
        }
    }
    bar.refreshCollapsed()
    cfg.save()
    val v = active.view
    prefs.edit().putString("tool", t.key).putBoolean("smartTool", smartTool).putBoolean("fingerDraws", v.fingerDraws)
        .putBoolean("lowLatency2", v.lowLatency).putBoolean("predict2", v.predict)
        .putBoolean("autoPdf", autoPdf).putBoolean("gridInPdf2", gridInPdf).apply()
}

internal fun EditorActivity.updateUndo() {
    undoBtn?.isEnabled = active.view.history.canUndo
    redoBtn?.isEnabled = active.view.history.canRedo
}

internal fun EditorActivity.showBarEditor() {
    popup?.dismiss()
    // „Ein Knopf“: je Gruppe eine Kachel (Farben verwaltet man im Ausklappmenü des Knopfs)
    val orig = loadSlots()
    val work = ArrayList(if (penGroup) groupSlots(orig) else orig)
    /** Aus dem Katalog: einzeln eine neue Vorlage, im Ein-Knopf-Modus die ganze Gruppe. */
    fun newKey(key: String) = if (penGroup) key else when (key) {
        "pen" -> "pen:new"; "marker" -> "marker:new"
        "hilite" -> "hilite:new"; "underline" -> "underline:new"
        else -> key
    }
    val d = ui.d
    fun px(v: Float) = (v * d).toInt()
    val cols = if (root.width < px(380f)) 3 else if (root.width < px(520f)) 4 else 5
    lateinit var barGrid: LinearLayout
    lateinit var render: () -> Unit

    fun tile(key: String, inBar: Boolean, index: Int): View {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(px(4f), px(8f), px(4f), px(8f))
            background = GradientDrawable().apply { setColor(Ui.TILE); cornerRadius = 10 * d; setStroke(px(1f), Ui.LINE) }
            foreground = getDrawable(R.drawable.bar_button)
        }
        val icon = ToolButton(this, slotIcon(key), slotLabel(key)).apply {
            // nur Bild: kein Tooltip/Klick, sonst schluckt das Symbol Tippen und Ziehen der Kachel
            isClickable = false; isFocusable = false; isLongClickable = false; tooltipText = null; background = null
            val idx = key.substringAfter(':', "").toIntOrNull()
            when {
                key.startsWith("pen:") && idx != null && idx in cfg.pens.indices -> { accent = cfg.pens[idx].color; accentDp = 2.5f }
                key.startsWith("marker:") && idx != null && idx in cfg.markers.indices -> { accent = lightInk(cfg.markers[idx].color); accentDp = 4f; markerLook = true }
                key.startsWith("hilite:") && idx != null && idx in cfg.hilites.indices -> { accent = lightInk(cfg.hilites[idx].color); accentDp = 4.5f; markerLook = true }
                key.startsWith("underline:") && idx != null && idx in cfg.underlines.indices -> { accent = cfg.underlines[idx].color; accentDp = 2.5f; wavy = cfg.underlines[idx].wavy }
                // Gruppen-Kachel (Ein-Knopf-Modus): Farbe der gewählten Vorlage
                inBar && penGroup && key == "pen" -> { accent = cfg.pen.color; accentDp = 2.5f }
                inBar && penGroup && key == "marker" -> { accent = lightInk(cfg.freeMarker.color); accentDp = 4f; markerLook = true }
                inBar && penGroup && key == "hilite" -> { accent = lightInk(cfg.hilite.color); accentDp = 4.5f; markerLook = true }
                inBar && penGroup && key == "underline" -> { accent = cfg.underline.color; accentDp = 2.5f; wavy = cfg.underline.wavy }
            }
        }
        cell.addView(icon, LinearLayout.LayoutParams(px(44f), px(44f)))
        cell.addView(TextView(this).apply {
            text = when {
                inBar && key == "pen:new" -> L.t("Stift (neu)")
                inBar && key == "marker:new" -> L.t("Textmarker (neu)")
                inBar && key == "hilite:new" -> L.t("Text markieren (neu)")
                inBar && key == "underline:new" -> L.t("Unterstr. (neu)")
                else -> slotLabel(key)
            }
            textSize = 12f; setTextColor(Ui.TEXT2); gravity = Gravity.CENTER; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (inBar) {
            cell.setOnClickListener { work.removeAt(index); render() }
            cell.contentDescription = L.t("{0} – antippen entfernt, halten und ziehen sortiert", slotLabel(key))
        } else {
            cell.setOnClickListener {
                val k = newKey(key)
                val isNew = k in listOf("pen:new", "marker:new", "hilite:new", "underline:new")
                if (!isNew && k in work) toast(L.t("Ist schon in der Leiste"))
                else if (k == "pen:new" && work.count { it.startsWith("pen") } >= ToolConfig.MAX_PENS) toast(L.t("Höchstens {0} Stifte", ToolConfig.MAX_PENS))
                else if (k == "marker:new" && work.count { it.startsWith("marker") } >= ToolConfig.MAX_PENS) toast(L.t("Höchstens {0} Textmarker", ToolConfig.MAX_PENS))
                else if (k == "hilite:new" && work.count { it.startsWith("hilite") } >= ToolConfig.MAX_PENS) toast(L.t("Höchstens {0} Markierungen", ToolConfig.MAX_PENS))
                else if (k == "underline:new" && work.count { it.startsWith("underline") } >= ToolConfig.MAX_PENS) toast(L.t("Höchstens {0} Unterstreichungen", ToolConfig.MAX_PENS))
                else { work.add(k); render() }
            }
        }
        cell.setOnLongClickListener { v ->
            v.startDragAndDrop(android.content.ClipData.newPlainText("tool", key), View.DragShadowBuilder(v), DragTag(inBar, index, key), 0)
            if (inBar) v.alpha = 0.3f
            true
        }
        return cell
    }

    fun grid(parent: LinearLayout, keys: List<String>, inBar: Boolean) {
        parent.removeAllViews()
        var row: LinearLayout? = null
        keys.forEachIndexed { i, k ->
            if (i % cols == 0) { row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; parent.addView(row) }
            row!!.addView(tile(k, inBar, i), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(px(4f), px(4f), px(4f), px(4f))
            })
        }
        row?.let { r -> while (r.childCount < cols) r.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(px(4f), 0, px(4f), 0) }) }
    }

    /** Einfügeposition aus der Drop-Stelle im Leisten-Raster. */
    fun dropIndex(x: Float, y: Float): Int {
        var i = 0
        for (r in 0 until barGrid.childCount) {
            val row = barGrid.getChildAt(r) as LinearLayout
            val tiles = (0 until row.childCount).map { row.getChildAt(it) }.filter { it.javaClass != View::class.java }
            if (y > row.bottom) { i += tiles.size; continue }
            for (v in tiles) { if (x < row.left + v.left + v.width / 2f) return i; i++ }
            return i
        }
        return work.size
    }

    ui.dialog(L.t("Leiste bearbeiten"), width = 560) { card, close ->
        ui.hint(card, L.t("Antippen entfernt · halten und ziehen sortiert"))
        if (penGroup) ui.hint(card, L.t("„Ein Knopf“ ist an: Stifte, Textmarker, Markieren und Unterstreichen stehen hier je als eine Kachel. Farben fügst du im Ausklappmenü des Knopfs hinzu, ordnest oder löschst sie dort."))
        barGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4f), px(4f), px(4f), px(4f))
            minimumHeight = px(96f)
            background = GradientDrawable().apply {
                cornerRadius = 12 * d; setColor(0)
                setStroke(px(1f), Ui.LINE_STRONG, 6 * d, 4 * d)
            }
            setOnDragListener { v, e ->
                val tag = e.localState as? DragTag ?: return@setOnDragListener false
                when (e.action) {
                    android.view.DragEvent.ACTION_DRAG_ENTERED -> { v.alpha = 0.85f; true }
                    android.view.DragEvent.ACTION_DRAG_EXITED -> { v.alpha = 1f; true }
                    android.view.DragEvent.ACTION_DROP -> {
                        v.alpha = 1f
                        var at = dropIndex(e.x, e.y).coerceIn(0, work.size)
                        if (tag.fromBar) {
                            val k = work.removeAt(tag.index)
                            if (tag.index < at) at--
                            work.add(at.coerceIn(0, work.size), k)
                        } else {
                            val k = newKey(tag.key)
                            val isNew = k in listOf("pen:new", "marker:new", "hilite:new", "underline:new")
                            if (k == "pen:new" && work.count { it.startsWith("pen") } >= ToolConfig.MAX_PENS) { toast(L.t("Höchstens {0} Stifte", ToolConfig.MAX_PENS)); render(); return@setOnDragListener true }
                            if (k == "marker:new" && work.count { it.startsWith("marker") } >= ToolConfig.MAX_PENS) { toast(L.t("Höchstens {0} Textmarker", ToolConfig.MAX_PENS)); render(); return@setOnDragListener true }
                            if (k == "hilite:new" && work.count { it.startsWith("hilite") } >= ToolConfig.MAX_PENS) { toast(L.t("Höchstens {0} Markierungen", ToolConfig.MAX_PENS)); render(); return@setOnDragListener true }
                            if (k == "underline:new" && work.count { it.startsWith("underline") } >= ToolConfig.MAX_PENS) { toast(L.t("Höchstens {0} Unterstreichungen", ToolConfig.MAX_PENS)); render(); return@setOnDragListener true }
                            if (k in work && !isNew) { work.remove(k); if (at > work.size) at = work.size }
                            work.add(at.coerceIn(0, work.size), k)
                        }
                        render(); true
                    }
                    android.view.DragEvent.ACTION_DRAG_ENDED -> { render(); true }
                    else -> true
                }
            }
        }
        card.addView(barGrid)
        val catalog = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // aus der Leiste hierher ziehen = entfernen
            setOnDragListener { _, e ->
                val tag = e.localState as? DragTag ?: return@setOnDragListener false
                if (e.action == android.view.DragEvent.ACTION_DROP && tag.fromBar) { work.removeAt(tag.index); render() }
                true
            }
        }
        card.addView(catalog)
        render = {
            grid(barGrid, work, true)
            catalog.removeAllViews()
            for ((title, keys) in CATALOG_GROUPS) {
                ui.label(catalog, L.t(title))
                val g = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                catalog.addView(g)
                grid(g, keys, false)
            }
        }
        render()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        card.addView(row, LinearLayout.LayoutParams(-1, -2))
        val half = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val half2 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        row.addView(half, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(8f) })
        row.addView(half2, LinearLayout.LayoutParams(0, -2, 1f))
        ui.button(half, L.t("Zurücksetzen")) { work.clear(); work.addAll(if (penGroup) groupSlots(defaultSlots()) else defaultSlots()); render() }
        ui.button(half2, L.t("Fertig"), primary = true) { close(); applySlots(if (penGroup) expandSlots(work, orig) else work) }
    }
}

/** Neue Liste übernehmen: Presets in Leisten-Reihenfolge neu nummerieren, neue anlegen, entfernte löschen. */
internal fun EditorActivity.applySlots(work: List<String>) {
    val pens = ArrayList<ToolStyle>(); val markers = ArrayList<ToolStyle>()
    val hilites = ArrayList<ToolStyle>(); val underlines = ArrayList<ToolStyle>()
    val keys = work.map { k ->
        when {
            k == "pen:new" -> {
                val used = (pens + cfg.pens).map { it.color }.toSet()
                val c = ToolConfig.PEN_COLORS.firstOrNull { it !in used } ?: cfg.pen.color
                pens.add(ToolStyle(c, cfg.pen.widthMm, cfg.pen.pressure, cfg.pen.strength, 1f)); "pen:${pens.size - 1}"
            }
            k.startsWith("pen:") -> { pens.add(cfg.pens[k.substringAfter(':').toInt()]); "pen:${pens.size - 1}" }
            k == "marker:new" -> {
                val used = (markers + cfg.markers).map { it.color }.toSet()
                val c = ToolConfig.MARKER_COLORS.firstOrNull { it !in used } ?: cfg.freeMarker.color
                markers.add(ToolStyle(c, cfg.freeMarker.widthMm)); "marker:${markers.size - 1}"
            }
            k.startsWith("marker:") -> { markers.add(cfg.markers[k.substringAfter(':').toInt()]); "marker:${markers.size - 1}" }
            k == "hilite:new" -> {
                val used = (hilites + cfg.hilites).map { it.color }.toSet()
                val c = ToolConfig.MARKER_COLORS.firstOrNull { it !in used } ?: cfg.hilite.color
                hilites.add(ToolStyle(c, 5f)); "hilite:${hilites.size - 1}"
            }
            k.startsWith("hilite:") -> { hilites.add(cfg.hilites[k.substringAfter(':').toInt()]); "hilite:${hilites.size - 1}" }
            k == "underline:new" -> {
                val used = (underlines + cfg.underlines).map { it.color }.toSet()
                val c = ToolConfig.PEN_COLORS.firstOrNull { it !in used } ?: cfg.underline.color
                underlines.add(ToolStyle(c, 1f)); "underline:${underlines.size - 1}"
            }
            k.startsWith("underline:") -> { underlines.add(cfg.underlines[k.substringAfter(':').toInt()]); "underline:${underlines.size - 1}" }
            else -> k
        }
    }
    val curPen = cfg.pen; val curMarker = cfg.freeMarker
    val curHilite = cfg.hilite; val curUnderline = cfg.underline
    // mindestens ein Stil bleibt (für Tastenkürzel, Stift-Taste usw.), auch wenn er nicht in der Leiste ist
    if (pens.isEmpty()) pens.add(curPen)
    if (markers.isEmpty()) markers.add(curMarker)
    if (hilites.isEmpty()) hilites.add(curHilite)
    if (underlines.isEmpty()) underlines.add(curUnderline)
    cfg.pens.clear(); cfg.pens.addAll(pens)
    cfg.markers.clear(); cfg.markers.addAll(markers)
    cfg.hilites.clear(); cfg.hilites.addAll(hilites)
    cfg.underlines.clear(); cfg.underlines.addAll(underlines)
    cfg.activePen = pens.indexOf(curPen).takeIf { it >= 0 } ?: 0
    cfg.activeMarker = markers.indexOf(curMarker).takeIf { it >= 0 } ?: 0
    cfg.activeHilite = hilites.indexOf(curHilite).takeIf { it >= 0 } ?: 0
    cfg.activeUnderline = underlines.indexOf(curUnderline).takeIf { it >= 0 } ?: 0
    cfg.save()
    saveSlots(keys)
    fillBar()
    bar.build()
    updateToolUi(); updateUndo()
}

/** Textmarker/Markieren auf der Leiste: in E-Ink Schwarz-Weiß hellgrau wie auf der Seite. */
private fun lightInk(c: Int) = if (Ui.eink) Ui.einkInk(c or 0xFF000000.toInt(), light = true) else c

/** Schild beim Hovern: „Stift 2 · Rot · 0,5 mm“ – auf E-Ink sieht man die Farbe sonst nicht. */
private fun EditorActivity.penTip(key: String, color: Int, mm: Float?) =
    listOfNotNull(slotLabel(key), Ui.colorName(color), mm?.let { String.format(L.locale, "%.1f mm", it) }).joinToString(" · ")
