package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Releases
import de.belm.pdfcanvas.deutsch
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Desktop
import java.awt.Dimension
import java.net.URI
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

/**
 * Hinweis auf eine neue Version: eine Zeile auf der Startseite, bis sie installiert oder mit × ausgeblendet ist; „Herunterladen“ öffnet
 * ihre Seite im Browser. Nachgesehen wird höchstens einmal am Tag, aus dem Quelltext gestartet ([installed] = null) gar nicht.
 */
internal class NewVersion(
    private val ctx: Context,
    private val installed: String? = NewVersion::class.java.`package`?.implementationVersion,
    private val latest: () -> Releases.Release? = { Releases.latest(if (System.getProperty("os.name").startsWith("Windows")) ".msi" else ".deb") },
) {
    private val prefs = ctx.getSharedPreferences("library", Context.MODE_PRIVATE)
    private var busy = false
    var auto: Boolean
        get() = prefs.getBoolean("updAuto", true)
        set(v) { prefs.edit().putBoolean("updAuto", v).apply() }

    /** Still nachsehen, wenn es wieder Zeit ist; ohne Netz passiert nichts, der nächste Aufruf versucht es wieder. */
    fun check(done: () -> Unit) {
        if (installed == null || busy || !Releases.dueForCheck(ctx)) return
        busy = true
        thread(isDaemon = true, name = "update") {
            val r = runCatching(latest)
            SwingUtilities.invokeLater { busy = false; r.onSuccess { found(it); done() } }
        }
    }

    /** Gemerkt, damit die Zeile auch beim nächsten Start da ist, wenn heute schon nachgesehen wurde. */
    private fun found(r: Releases.Release?) {
        Releases.markChecked(ctx)
        prefs.edit().putString("updFound", r?.version).putString("updPage", r?.page).apply()
    }

    fun banner(refresh: () -> Unit): Banner? {
        val v = prefs.getString("updFound", null) ?: return null; val page = prefs.getString("updPage", null) ?: return null
        if (installed == null || !auto || !Releases.newer(v, installed) || v == prefs.getString("updSkip", null)) return null
        return Banner(L.t("Version {0} ist da – installiert ist {1}", v, installed), L.t("Herunterladen"), { browse(null, page) }) {
            prefs.edit().putString("updSkip", v).apply(); refresh()
        }
    }

    /** Auf Wunsch nachsehen und sagen, was dabei herauskam. */
    fun ask(win: Component) {
        val own = installed ?: "0"
        CloudDialogs.busy(win, L.t("Suche Update …"), latest).onSuccess { r ->
            found(r)
            if (r == null || !Releases.newer(r.version, own)) JOptionPane.showMessageDialog(win, L.t("Du hast die neueste Version") + " ($own)", "PDF Canvas", JOptionPane.INFORMATION_MESSAGE)
            else {
                val notes = notes(r.notes)
                if (Features.ask(win, JPanel(BorderLayout()).apply { add(notes) }, L.t("Update auf {0}", r.version), L.t("Herunterladen"), notes)) browse(win, r.page)
            }
        }.onFailure { JOptionPane.showMessageDialog(win, L.t("Keine Verbindung zu GitHub: {0}", it.deutsch()), "PDF Canvas", JOptionPane.WARNING_MESSAGE) }
    }

    /** Was neu ist: ohne Kasten und Rahmen, sonst klebte der Text am Rand. */
    internal fun notes(md: String) = JScrollPane(hintText(Releases.plain(md), 440)).apply {
        SideBar.quiet(this); isOpaque = false; viewport.isOpaque = false; preferredSize = Dimension(470, 260); verticalScrollBar.unitIncrement = 16
    }

    /** „Über“ wie in der App: Version, Haftungshinweis, Datenschutz; die Knöpfe öffnen die Seiten im Browser. */
    fun about(win: Component) {
        val pages = listOf("Projektseite" to "", "Lizenz" to "/blob/main/LICENSE", "Bestandteile von Dritten" to "/blob/main/THIRD_PARTY_NOTICES.md")
        val opts = (pages.map { L.t(it.first) } + L.t("Schließen")).toTypedArray()
        val text = PanelColumn("PDF Canvas" + (installed?.let { " $it" } ?: "")).apply {
            put(hintText(L.t("Ein privates Projekt zum Beschriften von Uni-Skripten. Nutzung auf eigene Gefahr: ohne Gewährleistung und ohne Haftung für verlorene Daten oder falsche Rechenergebnisse. Wichtige Dateien bitte zusätzlich sichern.")))
            put(hintText("\n" + L.t("Datenschutz: kein Konto, keine Werbung. Ins Netz geht PDF Canvas nur für WebDAV, Währungskurse und die Suche nach neuen Versionen.")))
        }
        val i = JOptionPane.showOptionDialog(win, text, L.t("Über PDF Canvas"), JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, opts, opts.last())
        pages.getOrNull(i)?.let { browse(win, "https://github.com/${Releases.REPO}" + it.second) }
    }
}

/** Seite im Browser öffnen. */
internal fun browse(win: Component?, url: String) {
    runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) Desktop.getDesktop().browse(URI(url))
        else ProcessBuilder("xdg-open", url).start()
    }.onFailure { JOptionPane.showMessageDialog(win, L.t("Kein Browser gefunden") + "\n" + url, "PDF Canvas", JOptionPane.WARNING_MESSAGE) }
}
