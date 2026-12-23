package de.belm.pdfcanvas.desktop

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/**
 * Doppelklick auf eine PDF, während PDF Canvas schon läuft: das laufende Fenster öffnet sie als Tab. Abgesprochen wird über Dateien
 * in [dir]: ein Fenster hält „window.lock“ und sieht regelmäßig nach Aufträgen (*.open, ein Pfad je Zeile). Wer einen Auftrag löschen
 * konnte, öffnet ihn – so geht keiner verloren, und keiner wird doppelt geöffnet.
 */
class Handover(private val dir: File) {
    private var lock: FileChannel? = null

    /** Dieses Fenster nimmt die Aufträge an; false = ein anderes tut es schon. Gehen Sperren hier nicht, hat jedes sein eigenes. */
    fun claim(): Boolean {
        if (lock != null) return true
        try {
            dir.mkdirs()
            val ch = FileChannel.open(File(dir, "window.lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            if (ch.tryLock() == null) { ch.close(); return false }
            lock = ch
        } catch (_: java.nio.channels.OverlappingFileLockException) { return false } catch (_: Exception) { }
        return true
    }

    /** Dateien dem laufenden Fenster geben; false = es antwortet nicht (z. B. ist dort gerade eine Frage offen). */
    fun send(files: List<File>, waitMs: Long = 5000): Boolean {
        val f = runCatching {
            val tmp = File.createTempFile("req", ".tmp", dir); tmp.writeText(files.joinToString("\n") { it.path })
            Files.move(tmp.toPath(), File(dir, tmp.nameWithoutExtension + ".open").toPath()).toFile()
        }.getOrNull() ?: return false
        val end = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < end) { if (!f.exists()) return true; Thread.sleep(50) }
        return !mine(f)
    }

    /** Wartende Dateien (regelmäßig fragen). */
    fun take(): List<File> {
        if (!claim()) return emptyList()
        return dir.listFiles { _, n -> n.endsWith(".open") }.orEmpty().flatMap { f ->
            // älter als eine Minute: der Absender ist längst weg
            val stale = System.currentTimeMillis() - f.lastModified() > 60_000
            val text = runCatching { f.readText() }.getOrNull()
            if (text != null && mine(f) && !stale) text.lines().filter { it.isNotBlank() }.map(::File) else emptyList()
        }
    }

    private fun mine(f: File) = runCatching { Files.deleteIfExists(f.toPath()) }.getOrDefault(false)
}
