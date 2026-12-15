package de.belm.pdfcanvas

import android.content.Context
import android.widget.LinearLayout
import kotlin.math.roundToInt

/**
 * Papier-Auswahl für „Neue Seite“ und „Leeres Heft“: Vorschau, Muster, Abstand, Linienfarbe (+Deckkraft),
 * Papierfarbe und eigene Vorlagen. Baut sich in [c] ein; [onAddTemplate] soll eine PDF wählen lassen und
 * danach [templateAdded] rufen.
 */
class PaperPicker(private val ctx: Context, private val ui: PopupUi, c: LinearLayout, start: Paper, private val onAddTemplate: () -> Unit) {
    private var paper = start.copy(template = null)
    var template: String? = start.template?.takeIf { id -> Templates.list(ctx).any { it.first == id } }
        private set

    /** Auswahl zum Merken: Muster und Farben, dazu die gewählte Vorlage. */
    val state: Paper get() = paper.copy(template = template)
    /** Papier einer Seite: mit Vorlage ohne Muster (die Vorlage ist das Muster). */
    val result: Paper get() = if (template != null) paper.copy(pattern = Pattern.PLAIN, template = template) else paper
    /** Ohne Vorlage – für das Standard-Papier. */
    val plain: Paper get() = paper

    private val preview = PaperPreview(ctx, paper)
    private val segBox = box()
    private val lineBox = box()
    private val tplBox = box()

    private fun box() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    init {
        c.addView(preview, LinearLayout.LayoutParams(-1, (56 * ui.d).toInt()).apply { bottomMargin = (8 * ui.d).toInt() })
        c.addView(segBox)
        renderSeg()
        ui.slider(c, L.t("Abstand"), 2f, 15f, paper.spacingMm, false, { String.format(L.locale, "%.1f mm", (it * 2).roundToInt() / 2f) }) { upd(paper.copy(spacingMm = (it * 2).roundToInt() / 2f)) }
        // wie bei Stiften und Formen: Zeile „Linienfarbe ●“, dahinter der Farbwähler (Hex, Ring, Vorgaben)
        c.addView(lineBox)
        renderLine()
        ui.slider(c, L.t("Deckkraft"), 0.1f, 1f, (paper.lineColor ushr 24) / 255f, false, { "${(it * 100).toInt()} %" }) {
            upd(paper.copy(lineColor = (paper.lineColor and 0xFFFFFF) or ((it * 255).toInt() shl 24)))
        }
        val bgBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        c.addView(bgBox)
        fun renderBg() {
            bgBox.removeAllViews()
            ui.colorRow(bgBox, paper.bgColor, L.t("Papierfarbe")) {
                ui.dialog(L.t("Papierfarbe")) { cc, close ->
                    ui.colorPicker(cc, paper.bgColor, Paper.BG_COLORS) { col -> upd(paper.copy(bgColor = col or 0xFF000000.toInt())); renderBg() }
                    ui.button(cc, L.t("Fertig"), primary = true) { close(); renderBg() }
                }
            }
        }
        renderBg()
        ui.label(c, L.t("Eigene Vorlagen"))
        c.addView(tplBox)
        renderTpl()
        showTpl()
    }

    /** Neue Vorlage ist da: gleich auswählen. */
    fun templateAdded(id: String) {
        template = id; showTpl(); renderTpl(); renderSeg()
    }

    // wie in showTpl(): mit Vorlage ohne Muster, aber Papierfarbe/Deckkraft wirken weiter
    private fun upd(np: Paper) { paper = np; preview.paper = if (template == null) np else np.copy(pattern = Pattern.PLAIN) }

    /** Farbe wechseln, Deckkraft behalten. */
    private fun lineColor(col: Int) = upd(paper.copy(lineColor = (col and 0xFFFFFF) or (paper.lineColor and 0xFF000000.toInt())))

    private fun showTpl() {
        val id = template
        preview.template = if (id == null) null else Templates.bitmap(ctx, id) { if (template == id) preview.template = Templates.bitmap(ctx, id) { } }
        preview.paper = if (id != null) paper.copy(pattern = Pattern.PLAIN) else paper
    }

    /** Muster-Auswahl: bei gewählter Vorlage ohne Markierung. */
    private fun renderSeg() {
        segBox.removeAllViews()
        ui.segmented(segBox, Pattern.entries.map { L.t(it.label) }, if (template == null) paper.pattern.ordinal else -1) {
            paper = paper.copy(pattern = Pattern.entries[it]); template = null
            showTpl(); renderTpl()
        }
    }

    private fun renderLine() {
        lineBox.removeAllViews()
        ui.colorRow(lineBox, paper.lineColor, L.t("Linienfarbe")) {
            ui.dialog(L.t("Linienfarbe")) { cc, close ->
                ui.colorPicker(cc, paper.lineColor, Paper.LINE_COLORS) { col -> lineColor(col); renderLine() }
                ui.button(cc, L.t("Fertig"), primary = true) { close(); renderLine() }
            }
        }
    }

    private fun renderTpl() {
        tplBox.removeAllViews()
        val list = Templates.list(ctx)
        for ((id, name) in list) {
            ui.listRow(tplBox, if (id == template) R.drawable.ic_check else R.drawable.ic_file, name) {
                template = id; showTpl(); renderTpl(); renderSeg()
            }.setOnLongClickListener {
                templateMenu(id, name) {
                    // gelöschte Vorlage war gewählt: zurück zum Muster
                    if (template == id && Templates.list(ctx).none { it.first == id }) { template = null; showTpl(); renderSeg() }
                    renderTpl()
                }
                true
            }
        }
        if (list.isNotEmpty()) ui.hint(tplBox, L.t("Vorlage halten: umbenennen oder löschen"))
        ui.listRow(tplBox, R.drawable.ic_add, L.t("Vorlage hinzufügen"), L.t("PDF, erste Seite")) { onAddTemplate() }
    }

    /** Eigene Vorlage umbenennen oder löschen; danach [changed]. */
    private fun templateMenu(id: String, name: String, changed: () -> Unit) {
        ui.dialog(L.t("Vorlage"), sub = name) { c, close ->
            val field = ui.field(c, L.t("Name"), name)
            ui.button(c, L.t("Umbenennen"), primary = true) {
                val n = field.text.toString().trim()
                if (n.isEmpty()) return@button
                close(); Templates.rename(ctx, id, n); changed()
            }
            ui.button(c, L.t("Löschen")) {
                close()
                ui.confirm(L.t("Vorlage löschen?"), L.t("„{0}“ verschwindet aus der Liste. Seiten, die sie schon nutzen, zeigen dann nur das Papier.", name), L.t("Löschen"), danger = true) {
                    Templates.delete(ctx, id); changed()
                }
            }.setTextColor(Ui.NEGATIVE)
        }
    }
}
