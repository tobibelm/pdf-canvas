package de.belm.pdfcanvas.desktop

import javax.swing.SwingUtilities

/**
 * [block] auf dem Oberflächen-Thread ausführen und das Ergebnis zurückgeben. Alles, was das offene Dokument liest oder
 * ändert (Schnappschuss, Zusammenführen, Neuladen), läuft dort – dazwischen kann kein Strich dazukommen oder verloren gehen.
 */
fun <T> onEdt(block: () -> T): T {
    if (SwingUtilities.isEventDispatchThread()) return block()
    var r: Result<T>? = null
    SwingUtilities.invokeAndWait { r = runCatching(block) }
    return r!!.getOrThrow()
}
