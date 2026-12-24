package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Nextcloud
import de.belm.pdfcanvas.deutsch
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.GridLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.SwingWorker
import javax.swing.BorderFactory
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent

/** Anmelden und Dateien auf dem WebDAV-Server wählen. Netz läuft nie auf dem Oberflächen-Thread. */
object CloudDialogs {
    /** Anmelden (Adresse wie in der App: Nextcloud-Adresse oder direkte WebDAV-Adresse). Liefert das Konto oder null. */
    fun login(parent: Component, ctx: Context, forAcc: String? = null): String? {
        val last = Nextcloud.lastLogin(ctx)
        val url = JTextField(last?.url ?: "https://", 30).apply { putClientProperty("JTextField.selectAllOnFocusPolicy", "never") }   // „https://“ soll beim Tippen stehen bleiben
        val user = JTextField(last?.user ?: "", 30)
        val pass = JPasswordField(30)
        val folder = JTextField(last?.folder ?: "/", 30)
        val p = JPanel(GridLayout(0, 1, 2, 2)).apply {
            add(JLabel(L.t("Server-Adresse"))); add(url)
            add(JLabel(L.t("Benutzer"))); add(user)
            add(JLabel(L.t("App-Passwort"))); add(pass)
            add(JLabel(L.t("Startordner"))); add(folder)
        }
        while (true) {
            if (!Features.ask(parent, p, L.t("WebDAV / Nextcloud anmelden"), L.t("Anmelden"), if (last == null) url else pass)) return null
            val acc = forAcc ?: Nextcloud.accounts(ctx).firstOrNull()?.id ?: Nextcloud.newAccountId(ctx)
            val c = Nextcloud.Config(url.text.trim(), user.text.trim(), String(pass.password), folder.text.trim().ifEmpty { "/" }, acc = acc)
            val r = busy(parent, L.t("Verbinde …")) { Nextcloud.probe(c) }
            r.onSuccess { (ok, _) -> Nextcloud.save(ctx, ok); return acc }
            r.onFailure { JOptionPane.showMessageDialog(parent, it.deutsch(), L.t("Anmelden"), JOptionPane.ERROR_MESSAGE) }
        }
    }

    /** Ordner auf dem Server; geht es gerade nicht, der zuletzt gesehene Stand und der Grund. */
    fun listing(ctx: Context, c: Nextcloud.Config, f: String): Pair<List<Nextcloud.Entry>, Throwable?> =
        runCatching { Nextcloud.list(c, f).also { Nextcloud.saveListing(ctx, c.acc, f, it) } to null }
            .getOrElse { e -> (Nextcloud.cachedListing(ctx, c.acc, f) ?: throw e) to e }

    /** PDF auf dem Server wählen; liefert (Konto, Pfad) oder null. */
    fun pick(parent: Component, ctx: Context, acc: String): Pair<String, String>? {
        val c = Nextcloud.config(ctx, acc) ?: return null
        var folder = Nextcloud.folder(ctx, acc)
        val model = DefaultListModel<Nextcloud.Entry>()
        val list = JList(model).apply {
            cellRenderer = object : javax.swing.DefaultListCellRenderer() {
                override fun getListCellRendererComponent(l: JList<*>?, v: Any?, i: Int, sel: Boolean, foc: Boolean): Component {
                    val e = v as Nextcloud.Entry
                    return super.getListCellRendererComponent(l, (if (e.dir) "📁  " else "📄  ") + e.name, i, sel, foc)
                }
            }
        }
        val pathLabel = JLabel()
        var result: Pair<String, String>? = null
        val dlg = JDialog(javax.swing.SwingUtilities.getWindowAncestor(parent), L.t("Datei auf dem Server öffnen"), java.awt.Dialog.ModalityType.APPLICATION_MODAL)
        fun load(f: String) {
            pathLabel.text = L.t("Lade …")
            object : SwingWorker<Pair<List<Nextcloud.Entry>, Throwable?>, Unit>() {
                override fun doInBackground() = listing(ctx, c, f)
                override fun done() {
                    runCatching { get() }.onSuccess { (l, why) ->
                        folder = f; model.clear()
                        if (f != "/") model.addElement(Nextcloud.Entry(f.substringBeforeLast('/', "").ifEmpty { "/" }, "..", true, null, 0, null))
                        l.filter { it.dir && !it.name.startsWith(".") }.sortedBy { it.name.lowercase() }.forEach { model.addElement(it) }
                        l.filter { !it.dir && it.name.endsWith(".pdf", true) }.sortedBy { it.name.lowercase() }.forEach { model.addElement(it) }
                        pathLabel.text = f + (why?.let { "   (" + it.deutsch() + " – " + L.t("zuletzt gesehener Stand") + ")" } ?: "")
                    }.onFailure { pathLabel.text = L.t("Nicht erreichbar") + ": " + (it.cause ?: it).deutsch() }
                }
            }.execute()
        }
        fun choose() {
            val e = list.selectedValue ?: return
            if (e.dir) load(e.path) else { result = acc to e.path; dlg.dispose() }
        }
        list.addMouseListener(object : MouseAdapter() { override fun mouseClicked(ev: MouseEvent) { if (ev.clickCount == 2) choose() } })
        val open = JButton(L.t("Öffnen")).apply { addActionListener { choose() } }
        val cancel = JButton(L.t("Abbrechen")).apply { addActionListener { dlg.dispose() } }
        dlg.contentPane.add(JPanel(BorderLayout(6, 6)).apply {
            border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
            add(pathLabel, BorderLayout.NORTH)
            add(JScrollPane(list), BorderLayout.CENTER)
            add(JPanel().apply { add(cancel); add(open) }, BorderLayout.SOUTH)
        })
        dlg.rootPane.defaultButton = open; Features.escCloses(dlg)
        dlg.size = Dimension(520, 560); dlg.setLocationRelativeTo(parent)
        load(folder)
        dlg.isVisible = true
        return result
    }

    /** [work] im Hintergrund, solange ein kleines Warte-Fenster zeigt (blockiert die Oberfläche nicht). */
    fun <T> busy(parent: Component, text: String, work: () -> T): Result<T> {
        // kein sichtbares Fenster (Tests): nichts anzuzeigen
        if (!parent.isShowing) return runCatching(work)
        val dlg = JDialog(javax.swing.SwingUtilities.getWindowAncestor(parent), "PDF Canvas", java.awt.Dialog.ModalityType.APPLICATION_MODAL)
        dlg.contentPane.add(JLabel(text).apply { border = BorderFactory.createEmptyBorder(20, 30, 20, 30) })
        dlg.pack(); dlg.setLocationRelativeTo(parent)
        dlg.defaultCloseOperation = JDialog.DO_NOTHING_ON_CLOSE
        var r: Result<T>? = null
        object : SwingWorker<Unit, Unit>() {
            override fun doInBackground() { r = runCatching(work) }
            override fun done() { dlg.dispose() }
        }.execute()
        dlg.isVisible = true
        return r!!
    }
}
