package de.belm.pdfcanvas

import android.view.KeyEvent
import android.view.View

// EditorActivity: Steuerung mit einer echten Tastatur (Blättern, Rückgängig, Werkzeuge). Tippt man gerade Text,
// bekommt das Textfeld die Tasten – hier landet dann nichts.

/**
 * Nach der ersten Taste gibt Android den Fokus dem ersten Knopf (dem Menü) und verschluckt sie; die nächste Leertaste drückte dann das
 * Menü, statt zu blättern. Hat stattdessen die Seite den Fokus, kommen alle Tasten bei [handleKey] an.
 */
internal fun EditorActivity.keysGoToPage() {
    root.viewTreeObserver.addOnTouchModeChangeListener { touch -> if (!touch && hasActive && root.rootView.findFocus() == null) active.view.requestFocus() }
}

/** true = Taste verwendet. */
internal fun EditorActivity.handleKey(code: Int, e: KeyEvent): Boolean {
    if (textEdit != null || !hasActive || previewExit != null) return false
    val v = active.view
    val ctrl = e.isCtrlPressed
    val shift = e.isShiftPressed
    if (ctrl) return when (code) {
        KeyEvent.KEYCODE_Z -> { if (shift) v.redo() else v.undo(); updateUndo(); true }
        KeyEvent.KEYCODE_Y -> { v.redo(); updateUndo(); true }
        KeyEvent.KEYCODE_F -> { showNav(1); true }
        KeyEvent.KEYCODE_C -> if (v.tsPage >= 0) { copyTextToSystem(v.textSelText()); v.clearTextSel(); toast(L.t("Kopiert")); true } else false
        KeyEvent.KEYCODE_S -> { saveClicked(false); true }
        KeyEvent.KEYCODE_0 -> { v.fitWidth(); true }
        KeyEvent.KEYCODE_SPACE -> { showQuickBar(); true }
        else -> false
    }
    return when (code) {
        // Blättern: Seite für Seite …
        KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT -> { v.goToPage(v.rowStep(1)); true }
        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_LEFT -> { v.goToPage(v.rowStep(-1)); true }
        KeyEvent.KEYCODE_SPACE -> { v.goToPage(v.rowStep(if (shift) -1 else 1)); true }
        // … oder ein Stück
        KeyEvent.KEYCODE_DPAD_DOWN -> { v.scrollStep(v.height * 0.15f); true }
        KeyEvent.KEYCODE_DPAD_UP -> { v.scrollStep(-v.height * 0.15f); true }
        KeyEvent.KEYCODE_MOVE_HOME -> { v.goToPage(0); true }
        KeyEvent.KEYCODE_MOVE_END -> { v.goToPage(v.pageCount - 1); true }
        KeyEvent.KEYCODE_ESCAPE -> {
            if (v.sel != null) v.clearSelection()
            else if (currentTool != Tool.NONE) deselectTool()
            else if (searchBar.visibility == View.VISIBLE) closeSearchNav()
            true
        }
        KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> if (v.tsEdit != null) { v.deleteEditedHighlight(); true } else if (v.sel != null) { v.deleteSelection(); true } else false
        // Werkzeuge
        KeyEvent.KEYCODE_P -> tool("pen", Tool.PEN)
        KeyEvent.KEYCODE_M -> tool("marker", Tool.MARKER)
        KeyEvent.KEYCODE_H -> tool("hilite", Tool.HILITE)
        KeyEvent.KEYCODE_U -> tool("underline", Tool.UNDERLINE)
        KeyEvent.KEYCODE_E -> tool("eraser", Tool.ERASER)
        KeyEvent.KEYCODE_L -> { snip = false; tool("lasso", Tool.LASSO) }
        KeyEvent.KEYCODE_T -> { tableTool = false; noteTool = false; tool("text", Tool.TEXT) }
        KeyEvent.KEYCODE_F -> {
            // wie der Knopf in der Leiste: Gruppe (Formen/Bauteile) und die zuletzt gewählte Form aus den Einstellungen
            val circuit = prefs.getBoolean("shapeGroupCircuit", false)
            shapeCircuit = circuit
            val last = runCatching { Shape.valueOf(prefs.getString(if (circuit) "shapeCircuit" else "shapeBasic", "")!!) }.getOrNull()
            cfg.shapeKind = last?.takeIf { it.circuit == circuit } ?: Shape.entries.first { it.circuit == circuit }
            tool("shape", Tool.SHAPE)
        }
        else -> false
    }
}

/** Werkzeug wie per Knopf wählen (ohne das Einstellungs-Panel zu öffnen). */
private fun EditorActivity.tool(key: String, t: Tool): Boolean {
    val slot = slots.firstOrNull { it.key == key || it.key.startsWith("$key:") }
    when (t) {
        Tool.PEN -> pick(Tool.PEN, -1, slot?.btn ?: root, openPanel = false)
        Tool.MARKER -> { smartTool = false; pick(Tool.MARKER, -1, slot?.btn ?: root, openPanel = false) }
        else -> pick(t, -1, slot?.btn ?: root, openPanel = false)
    }
    return true
}
