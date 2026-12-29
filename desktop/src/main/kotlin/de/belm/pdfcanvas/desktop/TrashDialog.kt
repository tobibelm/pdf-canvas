package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Store
import de.belm.pdfcanvas.deutsch
import de.belm.pdfcanvas.relTime
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import javax.swing.BorderFactory
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.SwingUtilities
import javax.swing.event.ListDataEvent
import javax.swing.event.ListDataListener

/**
 * Papierkorb wie in der App (Einstellungen › Papierkorb): „Aus der Liste entfernen“ legt die Notizen hierher;
 * Wiederherstellen, einzeln endgültig löschen oder alles leeren – Endgültiges immer erst nach Nachfrage.
 */
object TrashDialog {
    fun show(parent: Component, ctx: android.content.Context, store: Store, changed: () -> Unit) {
        val model = DefaultListModel<Store.Trashed>()
        fun reload() { model.clear(); runCatching { store.trashed() }.getOrDefault(emptyList()).forEach { model.addElement(it) } }
        reload()
        val list = JList(model).apply {
            fixedCellHeight = 46
            cellRenderer = object : DefaultListCellRenderer() {
                override fun getListCellRendererComponent(l: JList<*>?, v: Any?, i: Int, sel: Boolean, foc: Boolean): Component {
                    val t = v as Store.Trashed
                    val title = t.name?.removeSuffix(".pdf") ?: L.t("Notizen vom {0}", relTime(t.at))
                    return super.getListCellRendererComponent(l, title + "   ·   " + relTime(t.at) + (if (t.pdf == null) "  ·  " + L.t("nur Notizen") else ""), i, sel, foc)
                        .also { (it as JComponent).border = BorderFactory.createEmptyBorder(4, 12, 4, 12) }
                }
            }
        }
        val dlg = JDialog(SwingUtilities.getWindowAncestor(parent), L.t("Papierkorb"), java.awt.Dialog.ModalityType.APPLICATION_MODAL)
        val empty = JLabel(L.t("Der Papierkorb ist leer.")).apply { foreground = Theme.TEXT2; border = BorderFactory.createEmptyBorder(16, 12, 16, 12) }
        fun work(text: String, job: () -> Unit) {
            CloudDialogs.busy(dlg, text, job).onFailure { JOptionPane.showMessageDialog(dlg, L.t("Fehlgeschlagen: {0}", it.deutsch())) }
            reload(); changed()
        }
        val restore = JButton(L.t("Wiederherstellen")).apply {
            addActionListener {
                val t = list.selectedValue ?: return@addActionListener
                if (DocSession.inUse(ctx, t.sha)) { JOptionPane.showMessageDialog(dlg, L.t("Das Dokument ist gerade offen. Schließ zuerst seinen Tab.")); return@addActionListener }
                // dieselbe PDF inzwischen wieder geöffnet und beschrieben: beides behalten, aber nur auf Wunsch
                val both = store.startedOver(t); val opts = arrayOf(L.t("Dazunehmen"), L.t("Abbrechen"))
                if (both && JOptionPane.showOptionDialog(dlg, L.t("Das Dokument hat inzwischen neue Notizen.") + "\n" + L.t("Die aus dem Papierkorb kommen dazu – gelöscht wird nichts."), L.t("Wiederherstellen"),
                        JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, opts, opts[0]) != 0) return@addActionListener
                var ok = true
                work(L.t("Stelle wieder her …")) { ok = store.restore(t, merge = both) }
                JOptionPane.showMessageDialog(dlg, when {
                    !ok -> L.t("Das Dokument ist schon wieder in der Bibliothek – nichts überschrieben")
                    t.pdf == null -> L.t("Notizen erscheinen, sobald du die PDF wieder öffnest")
                    else -> L.t("Wiederhergestellt")
                })
            }
        }
        val purge = JButton(L.t("Endgültig löschen")).apply {
            addActionListener {
                val t = list.selectedValue ?: return@addActionListener
                if (JOptionPane.showConfirmDialog(dlg, L.t("Die Notizen lassen sich danach nicht mehr zurückholen."), L.t("Endgültig löschen?"),
                        JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION) work(L.t("Lösche …")) { store.purge(t) }
            }
        }
        val clear = JButton(L.t("Papierkorb leeren")).apply {
            addActionListener {
                val all = (0 until model.size()).map { model[it] }
                if (all.isEmpty()) return@addActionListener
                val msg = if (all.size == 1) L.t("Der Eintrag wird endgültig gelöscht und lässt sich nicht mehr zurückholen.")
                    else L.t("Alle {0} Einträge werden endgültig gelöscht und lassen sich nicht mehr zurückholen.", all.size)
                if (JOptionPane.showConfirmDialog(dlg, msg, L.t("Papierkorb leeren?"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION)
                    work(L.t("Leere Papierkorb …")) { all.forEach { store.purge(it) } }
            }
        }
        fun states() {
            val sel = list.selectedValue != null
            restore.isEnabled = sel; purge.isEnabled = sel; clear.isEnabled = !model.isEmpty
            empty.isVisible = model.isEmpty
        }
        list.addListSelectionListener { states() }
        model.addListDataListener(object : ListDataListener {
            override fun intervalAdded(e: ListDataEvent?) = states()
            override fun intervalRemoved(e: ListDataEvent?) = states()
            override fun contentsChanged(e: ListDataEvent?) = states()
        })
        states()
        dlg.contentPane.add(JPanel(BorderLayout(8, 8)).apply {
            border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
            add(JLabel(L.t("Entfernte Dokumente: Die Notizen bleiben hier, bis du sie endgültig löschst.")).apply { foreground = Theme.TEXT2 }, BorderLayout.NORTH)
            add(JPanel(BorderLayout()).apply { add(empty, BorderLayout.NORTH); add(JScrollPane(list), BorderLayout.CENTER) }, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply { add(clear); add(purge); add(restore) }, BorderLayout.SOUTH)
        })
        Features.escCloses(dlg)
        dlg.size = Dimension(620, 440); dlg.setLocationRelativeTo(parent)
        dlg.isVisible = true
    }
}
