package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.EtCalc
import de.belm.pdfcanvas.Fx
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.QuickConvert
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Window
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.SwingUtilities

/**
 * Rechner am PC = der Tastatur-Modus des App-Rechners (EtCalc + QuickConvert, dieselben Regeln: Dezimalkomma, Malpunkt,
 * komplexe Zahlen, Einheiten, „12 $ in €“, „20 % von 80“). Enter rechnet; „Auf Seite“ setzt „Rechnung = Ergebnis“ ein
 * (ins getippte Feld an der Schreibmarke, sonst als neues Feld). Bleibt neben dem Dokument offen.
 */
class CalcWindow(owner: Window, private val ctx: Context, private val insert: (String) -> Boolean, private val plot: (String) -> Boolean = { true }) : JDialog(owner, L.t("Rechner"), ModalityType.MODELESS) {
    private val calc = EtCalc()
    private val input = JTextField()
    private val result = JLabel(" ")
    private val err = JLabel(" ")
    private val history = DefaultListModel<String>()
    /** Zuletzt Gerechnetes als „Rechnung = Ergebnis“ (das kommt auf die Seite). */
    private var last: String? = null
    /** Eingabe, zu der [last] gehört. */
    private var lastInput = ""

    init {
        input.font = Font(Font.MONOSPACED, Font.PLAIN, 18)
        result.font = result.font.deriveFont(Font.BOLD, 22f)
        err.foreground = Color(0xC62828)
        val list = JList(history).apply {
            font = Font(Font.MONOSPACED, Font.PLAIN, 13)
            addMouseListener(object : java.awt.event.MouseAdapter() {
                override fun mouseClicked(e: java.awt.event.MouseEvent) {
                    // Doppelklick holt eine frühere Rechnung zurück
                    if (e.clickCount == 2) selectedValue?.let { input.text = it.substringBeforeLast(" = "); input.requestFocusInWindow() }
                }
            })
        }
        val toPage = JButton(L.t("Auf Seite")).apply { addActionListener { toPage() } }
        val top = JPanel(BorderLayout(4, 4)).apply {
            add(input, BorderLayout.NORTH); add(result, BorderLayout.CENTER); add(err, BorderLayout.SOUTH)
        }
        val foot = JPanel(BorderLayout(8, 0)).apply { add(JLabel(L.t("Enter = rechnen · Doppelklick = zurückholen")), BorderLayout.CENTER); add(toPage, BorderLayout.EAST) }
        contentPane.add(JPanel(BorderLayout(6, 6)).apply {
            border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
            add(top, BorderLayout.NORTH)
            add(JScrollPane(list), BorderLayout.CENTER)
            add(foot, BorderLayout.SOUTH)
        })
        input.addActionListener { run() }
        Features.escCloses(this) { isVisible = false }
        pack() // erst danach steht fest, wie breit der Fensterrahmen ist
        size = Dimension(maxOf(440, foot.preferredSize.width + 16 + insets.left + insets.right), 420) // breite Schrift (Linux): Hinweis und Knopf nebeneinander
        setLocationRelativeTo(owner)
    }

    /** Auf die Seite – immer das, was oben steht (noch nicht oder anders gerechnet: erst rechnen). */
    internal fun toPage() {
        if (input.text != lastInput || last == null) { last = null; if (!run()) return }
        last?.let { if (!insert(it)) err.text = L.t("Kein Dokument offen") }
    }

    /** Wie CalcPanel.run in der App: erst Umrechnung/Prozent, sonst normal rechnen. */
    fun run(): Boolean {
        val e = input.text.ifBlank { return false }
        // „plot sin(x)“, „f(x) = x^2“: Graph auf die Seite (wie die Schnelleingabe der App)
        PLOT.matchEntire(e.trim())?.groupValues?.get(1)?.trim()?.let { f ->
            val bad = de.belm.pdfcanvas.GraphMath(calc.vars, calc.angleDeg).valid(f)
            if (bad == null && !plot(f)) { err.text = L.t("Kein Dokument offen"); return false }
            if (bad == null) { last = null; result.text = L.t("Graph eingefügt: f(x) = {0}", f); err.text = " "; history.add(0, "plot $f"); return true }
            err.text = bad; return false
        }
        when (val q = QuickConvert.answer(e, Fx.rates(ctx))) {
            is QuickConvert.Answer.Done -> { show(q.text.substringAfter(" = "), q.text); return true }
            is QuickConvert.Answer.NeedRates -> {
                err.text = L.t("Wechselkurse werden geladen …")
                Fx.load(ctx) { ok -> SwingUtilities.invokeLater { if (ok) { err.text = " "; run() } else err.text = L.t("Wechselkurse nicht ladbar (kein Internet?)") } }
                return false
            }
            is QuickConvert.Answer.Fail -> { err.text = q.msg; return false }
            null -> Unit
        }
        return try {
            val (name, v) = calc.eval(e)
            val shown = EtCalc.show(v)
            show((if (name != null) "$name = " else "") + shown, "$e = $shown")
            true
        } catch (x: Exception) { err.text = x.message ?: L.t("Fehler"); false } catch (x: StackOverflowError) { err.text = L.t("Ausdruck zu verschachtelt"); false }
    }

    private fun show(res: String, line: String) {
        result.text = res; err.text = " "; last = line; lastInput = input.text
        history.add(0, line)
        input.selectAll()
    }

    private val PLOT = Regex("""^(?:plot|plotte|graph|zeichne|draw|f\(x\)\s*=|y\s*=)\s*(.+)$""", RegexOption.IGNORE_CASE)

    /** Für Tests: Eingabe setzen und rechnen. */
    fun calc(s: String): String? { input.text = s; return if (run()) last else null }

    override fun setVisible(b: Boolean) { super.setVisible(b); if (b) input.requestFocusInWindow() }
}
