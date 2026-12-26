package de.belm.pdfcanvas.desktop

import android.content.Context
import de.belm.pdfcanvas.Fonts
import de.belm.pdfcanvas.L
import de.belm.pdfcanvas.Releases
import de.belm.pdfcanvas.Store
import java.awt.Container
import java.io.File
import java.nio.file.Files
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Hinweis auf neue Versionen: das richtige Release, höchstens einmal am Tag, abschaltbar, × gilt nur für diese Version. */
class NewVersionTest {
    private val ctx = Context(File(Files.createTempDirectory("neu").toFile(), "app")).also { L.init(it); Fonts.init(it) }
    private val prefs = ctx.getSharedPreferences("library", Context.MODE_PRIVATE)
    private var calls = 0
    private var answer: () -> Releases.Release? = { rel("0.43.0") }
    private fun rel(v: String) = Releases.Release(v, "", "", 0, "https://github.com/x/$v")
    private fun <T> ui(g: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(g) }; return r!!.getOrThrow() }

    /** Programmstart mit der installierten Version [v]: Startseite, einmal nachsehen lassen; liefert den Text der Zeile und das Fenster. */
    private fun start(v: String?): Pair<String?, MainWindow> {
        val w = ui { setupLook(false); MainWindow(ctx, Store(ctx), null, NewVersion(ctx, v) { calls++; answer() }) }
        Thread.getAllStackTraces().keys.filter { it.name == "update" }.forEach { it.join(5000) }
        return ui { text(w) } to w
    }
    private fun parts(c: Container): List<java.awt.Component> = c.components.flatMap { listOf(it) + if (it is Container) parts(it) else emptyList() }
    private fun banner(w: MainWindow) = parts(w.contentPane).filterIsInstance<Banner>().singleOrNull()
    private fun text(w: MainWindow) = banner(w)?.let { b -> (b.components.first() as JLabel).text }

    @Test fun lineStaysUntilInstalledOrHidden() {
        val (t, w) = start("0.42.0"); assertEquals("Version 0.43.0 ist da – installiert ist 0.42.0", t); assertEquals(1, calls)
        // nächster Start am selben Tag: kein neuer Abruf, die Zeile ist trotzdem da
        assertEquals(t, start("0.42.0").first); assertEquals(1, calls)
        ui { banner(w)!!.components.filterIsInstance<JButton>().last().doClick() }
        assertNull(ui { text(w) }); assertNull(start("0.42.0").first)
        // die nächste Version meldet sich wieder
        answer = { rel("0.43.1") }; prefs.edit().putLong("updChecked", System.currentTimeMillis() - 25 * 3600_000L).commit()
        assertEquals("Version 0.43.1 ist da – installiert ist 0.42.0", start("0.42.0").first); assertEquals(2, calls)
        assertNull(start("0.43.1").first, "installiert")
    }

    @Test fun quietWhenOffOfflineOrFromSource() {
        assertNull(start(null).first); assertEquals(0, calls)
        answer = { throw java.io.IOException("kein Netz") }
        assertNull(start("0.42.0").first); assertNull(start("0.42.0").first); assertEquals(2, calls, "ohne Netz beim nächsten Mal wieder")
        answer = { rel("0.43.0") }; prefs.edit().putBoolean("updAuto", false).commit()
        assertNull(start("0.42.0").first); assertEquals(2, calls)
        answer = { null }; prefs.edit().putBoolean("updAuto", true).commit()
        assertNull(start("0.42.0").first); assertEquals(3, calls); assertFalse(Releases.dueForCheck(ctx))
        prefs.edit().putLong("updChecked", System.currentTimeMillis() + 90L * 24 * 3600_000).commit()
        assertTrue(Releases.dueForCheck(ctx), "Uhr stand falsch: nicht monatelang still")
    }

    /** Im Fenster steht der Release-Text ohne `##` und `**`, und gekürzt wird nur zwischen ganzen Zeilen oder Sätzen. */
    @Test fun notesReadLikeText() {
        val md = "## PDF Canvas 0.44.0\r\n\r\n**Wichtig:** Die alte Fassung löscht mehr als nötig. Bitte die neue `pdf-canvas_0.44.0_amd64.deb` nehmen.\n\n\n**Installer**\n- Auswahl: *Nur für mich* oder *Für alle*\n* 2 * 3 * 4 = 24\n\nMehr im [CHANGELOG](https://example.org/a_b)."
        assertEquals("PDF Canvas 0.44.0\n\nWichtig: Die alte Fassung löscht mehr als nötig. Bitte die neue pdf-canvas_0.44.0_amd64.deb nehmen.\n\nInstaller\n• Auswahl: Nur für mich oder Für alle\n• 2 * 3 * 4 = 24\n\nMehr im CHANGELOG.", Releases.plain(md))
        assertEquals("PDF Canvas 0.44.0\n\nWichtig: Die alte Fassung löscht mehr als nötig. …", Releases.plain(md, 90))
        assertEquals("PDF Canvas 0.44.0\n\nWichtig: Die alte Fassung löscht mehr als nötig. Bitte die neue pdf-canvas_0.44.0_amd64.deb nehmen.\n\nInstaller\n• Auswahl: Nur für mich oder Für alle …", Releases.plain(md, 170))
        assertEquals("Ein Satz ohne Ende und …", Releases.plain("Ein Satz ohne Ende und Punkt", 25)); assertEquals("", Releases.plain(""))
    }

    @Test fun picksTheNewestReleaseForThisDevice() {
        fun r(tag: String, vararg files: String, more: String = "") = """{"tag_name":"$tag","html_url":"https://github.com/${Releases.REPO}/releases/tag/$tag","body":null,"draft":false,"prerelease":false$more,"assets":[${files.joinToString { """{"name":"$it","size":5,"browser_download_url":"https://x/$it"}""" }}]}"""
        val json = "[" + listOf(
            r("v0.44.0", "pdf-canvas-0.44.0-windows.msi").replace("\"draft\":false", "\"draft\":true"),
            r("v0.43.1", "pdf-canvas-0.43.1-150.apk"),
            r("v0.9.0", "pdf-canvas-0.9.0-windows.msi"),
            r("v0.43.0", "pdf-canvas-0.43.0-149.apk", "pdf-canvas-0.43.0-windows.msi", "pdf-canvas_0.43.0_amd64.deb"),
            r("v0.42.0", "pdf-canvas-0.42.0-148.apk", "pdf-canvas-0.42.0-windows.msi")).joinToString() + "]"
        assertEquals("0.43.1", Releases.pick(json, ".apk")!!.version)
        val pc = Releases.pick(json, ".msi")!!; assertEquals("0.43.0", pc.version); assertEquals("", pc.notes); assertTrue(pc.page.endsWith("/v0.43.0"))
        assertEquals("0.43.0", Releases.pick(json, ".deb")!!.version); assertNull(Releases.pick("[]", ".msi"))
        assertTrue(Releases.newer("v0.27.10", "0.27.9")); assertFalse(Releases.newer("0.42.0", "0.42")); assertFalse(Releases.newer("0.9.9", "0.42.0"))
    }
}
