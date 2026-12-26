package de.belm.pdfcanvas.desktop

import java.awt.Image
import java.awt.Toolkit
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.io.File
import java.util.UUID

/**
 * Zwischenablage des Systems. Kopierte Notizen bleiben in [PageView] und werden hier nur angemeldet – so gewinnt beim Einfügen,
 * was zuletzt kopiert wurde, egal in welchem Programm.
 */
object Clip {
    private val NOTES = DataFlavor("application/x-pdfcanvas-notes;class=java.lang.String", "PDF Canvas")
    /** Tests nehmen eine eigene: die Zwischenablage des Nutzers geht sie nichts an. */
    internal val board: Clipboard? by lazy {
        if (System.getProperty("ownClipboard") != null) Clipboard("Test") else runCatching { Toolkit.getDefaultToolkit().systemClipboard }.getOrNull()
    }
    private var mark = ""
    private var told = false

    /** Notizen wurden kopiert; [text] = Text darin, für andere Programme. */
    fun putNotes(text: String) {
        mark = UUID.randomUUID().toString()
        val flavors = if (text.isEmpty()) arrayOf(NOTES) else arrayOf(NOTES, DataFlavor.stringFlavor)
        val t = object : Transferable {
            private val id = mark
            override fun getTransferDataFlavors() = flavors
            override fun isDataFlavorSupported(f: DataFlavor) = f in flavors
            override fun getTransferData(f: DataFlavor): Any = when (f) { NOTES -> id; in flavors -> text; else -> throw UnsupportedFlavorException(f) }
        }
        told = retry { board?.setContents(t, null) } != null
    }

    /** Markierter Text der PDF. */
    fun putText(text: String) { if (retry { board?.setContents(java.awt.datatransfer.StringSelection(text), null) } != null) mark = "" }

    fun get(): Transferable? = retry { board?.getContents(null) }

    /** Sind die zuletzt kopierten Notizen das Neueste? (Ließen sie sich nicht anmelden, gelten sie als das Neueste.) */
    fun isNotes(t: Transferable?) = mark.isNotEmpty() && (!told || t == null || of<String>(t, NOTES) == mark)

    fun files(t: Transferable): List<File> = of<List<*>>(t, DataFlavor.javaFileListFlavor)?.filterIsInstance<File>().orEmpty()
    fun text(t: Transferable): String? = of<String>(t, DataFlavor.stringFlavor)?.takeIf { it.isNotBlank() }
    fun image(t: Transferable): BufferedImage? = of<Image>(t, DataFlavor.imageFlavor)?.takeIf { it.getWidth(null) > 0 && it.getHeight(null) > 0 }?.let(Pics::plain)

    @Suppress("UNCHECKED_CAST")
    private fun <T> of(t: Transferable, f: DataFlavor): T? = if (t.isDataFlavorSupported(f)) runCatching { t.getTransferData(f) as T }.getOrNull() else null

    /** Andere Programme halten die Zwischenablage manchmal kurz fest: ein paar Mal versuchen. */
    private fun <T> retry(f: () -> T?): T? { repeat(6) { try { return f() } catch (_: IllegalStateException) { Thread.sleep(25) } }; return null }
}
