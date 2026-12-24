package de.belm.pdfcanvas

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

// Lernen: Markierungen verdecken (antippen deckt auf), Notizen als Markdown.

private val hiderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

/** Verdeckt die markierte Stelle samt dem PDF-Text darunter (liegt vorne, mit normaler Mischung). */
internal fun DocumentView.drawHider(c: Canvas, h: Highlight) {
    // dunkle Variante der Markierfarbe, damit man sieht, dass dort etwas verdeckt ist
    val hsv = FloatArray(3); Color.colorToHSV(h.color or 0xFF000000.toInt(), hsv)
    hsv[1] = (hsv[1] * 0.9f).coerceAtMost(1f); hsv[2] = (hsv[2] * 0.62f).coerceIn(0.35f, 0.7f)
    hiderPaint.color = if (Ui.eink && !Ui.einkColor) 0xFF8C8C8C.toInt() else Color.HSVToColor(hsv)   // E-Ink: Grau wie das Abdeckband
    var k = 0
    while (k + 3 < h.rects.size) {
        val pad = (h.rects[k + 3] - h.rects[k + 1]) * 0.08f
        c.drawRoundRect(h.rects[k] - pad, h.rects[k + 1] - pad, h.rects[k + 2] + pad, h.rects[k + 3] + pad, pad * 2, pad * 2, hiderPaint)
        k += 4
    }
}

/** Wird diese Markierung gerade verdeckt (eingeschaltet, und alle Farben oder genau ihre)? */
internal fun DocumentView.hides(h: Highlight) =
    hideMarks && h.kind == Highlight.HL_MARK && (hideMarkColor == 0 || (h.color and 0xFFFFFF) == (hideMarkColor and 0xFFFFFF))

/** Die Farben der Textmarkierungen in diesem Dokument (jede einmal), für die Auswahl „welche Farbe verdecken“. */
internal fun DocumentView.markColors(): List<Int> {
    val d = doc ?: return emptyList()
    val seen = LinkedHashMap<Int, Int>()
    for (ref in d.layout) d.peek(ref.id)?.highlights?.forEach { if (it.kind == Highlight.HL_MARK) seen.putIfAbsent(it.color and 0xFFFFFF, it.color) }
    return seen.values.toList()
}

/** Markierungen verdecken bzw. wieder zeigen (alle bzw. die gewählte Farbe zugedeckt, wenn eingeschaltet). */
internal fun DocumentView.setHideMarks(on: Boolean, keepOpen: Boolean = false) {
    hideMarks = on
    if (!keepOpen) marksOpen.clear()
    pictures.clear()
    invalidate()
}

/** Verdeckte Markierung unter dem Bildschirmpunkt auf- bzw. zudecken. false = nichts getroffen (oder nicht im Lernmodus). */
internal fun DocumentView.toggleMarkAt(sx: Float, sy: Float): Boolean {
    if (!hideMarks) return false
    val d = doc ?: return false
    val p = pageAtScreen(sx, sy)
    if (p < 0) return false
    val pg = d.peek(pid(p)) ?: return false
    val x = localX(sx, p); val y = localY(sy, p)
    val hit = pg.highlights.lastOrNull { hides(it) && it.contains(x, y, 3 * density / scale) } ?: return false
    if (!marksOpen.remove(hit)) marksOpen.add(hit)
    pictures.remove(pid(p))
    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    invalidate()
    return true
}

internal fun DocumentView.hasMarks(): Boolean {
    val d = doc ?: return false
    return d.layout.any { ref -> d.peek(ref.id)?.highlights?.any { it.kind == Highlight.HL_MARK } == true }
}


/** Markierungen, Textfelder, Notizen, Lesezeichen und erkannte Handschrift je Seite als Markdown. */
internal fun EditorActivity.exportMarkdown() {
    val s = active.s ?: return
    val doc = active.view.doc ?: return
    popup?.dismiss()
    val ink = runCatching { InkIndex.load(this, s.sha) }.getOrDefault(emptyMap())
    val md = StringBuilder("# ").append(s.name.removeSuffix(".pdf")).append("\n\n")
    var any = false
    for ((p, ref) in doc.layout.withIndex()) {
        val pg = doc.peek(ref.id) ?: PageInk()   // auch ohne Notizen kann ein Lesezeichen da sein
        val part = StringBuilder()
        doc.bookmarks[ref.id]?.let { part.append(L.t("**Lesezeichen:** {0}", it)).append("\n\n") }
        for (h in pg.highlights.sortedBy { it.rects.getOrElse(1) { 0f } }) {
            // Lernmodus: noch zugedeckte Antworten nicht verraten
            val t = if (active.view.hides(h) && h !in active.view.marksOpen) L.t("[verdeckt]") else h.text.replace(Regex("\\s+"), " ").trim()
            if (t.isEmpty()) continue
            part.append(when (h.kind) { Highlight.HL_UNDER, Highlight.HL_WAVY -> "- _${t}_\n"; Highlight.HL_STRIKE -> "- ~~$t~~\n"; else -> "- **$t**\n" })
        }
        if (pg.highlights.isNotEmpty()) part.append('\n')
        for (t in pg.texts.sortedBy { it.y }) {
            val x = t.text.trim()
            if (x.isEmpty()) continue
            part.append(when (t.kind) {
                TextKind.NOTE -> L.t("> Notiz: {0}", x.replace("\n", "\n> "))
                TextKind.FORMULA -> "\$\$ $x \$\$"
                TextKind.CODE, TextKind.TABLE -> "```\n$x\n```"
                TextKind.GRAPH -> "Graph: " + (GraphSpec.of(t.text)?.fns?.joinToString(", ") { it.text } ?: "")
                else -> x
            }).append("\n\n")
        }
        ink[ref.id]?.takeIf { it.isNotEmpty() }?.let { lines ->
            part.append(L.t("Handschrift:")).append("\n\n")
            lines.forEach { part.append("- ✎ ").append(it.text).append('\n') }
            part.append('\n')
        }
        if (part.isNotBlank()) { any = true; md.append(L.t("## Seite {0}", p + 1)).append("\n\n").append(part) }
    }
    if (!any) { toast(L.t("Nichts zu exportieren: keine Markierungen, Texte oder Notizen")); return }
    val name = s.name.removeSuffix(".pdf") + "-Notizen.md"
    ui.dialog(L.t("Notizen als Markdown"), sub = name, width = 380) { c, close ->
        fun file(): File = File(cacheDir, "notes-${System.currentTimeMillis()}.md").also { f ->
            // frühere Exporte derselben Sitzung wegräumen (jeder Export legte bisher eine neue Datei an)
            cacheDir.listFiles { _, n -> n.startsWith("notes-") && n.endsWith(".md") && n != f.name }?.forEach { it.delete() }
            f.writeText(md.toString())
        }
        ui.listRow(c, R.drawable.ic_export, L.t("Speichern unter …")) { close(); saveFileAs(name, file(), "text/markdown", L.t("Markdown gespeichert")) }
        ui.listRow(c, R.drawable.ic_c_share, L.t("Teilen")) { close(); shareFile(name, file(), "text/markdown") }
    }
}
