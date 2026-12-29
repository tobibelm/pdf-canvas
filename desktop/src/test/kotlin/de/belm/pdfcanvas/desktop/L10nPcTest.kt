package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.L
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Jeder sichtbare Text der PC-Version hat eine englische Übersetzung (Texte in L.t und in den Helfern, die selbst übersetzen). */
class L10nPcTest {
    @Test fun everyTextIsTranslated() {
        val s = """"((?:[^"\\]|\\.)*)""""
        val res = listOf("""L\.t\(\s*$s""", """\b(?:item|menu|sw|column|slider)\(\s*$s""", """PcTool\.\w+, $s, "[^"]*"""", """(?:openNote|note) = $s""", """(?:TextKind|Highlight)\.\w+ to $s""").map(::Regex)
        val missing = File("src/main/kotlin/de/belm/pdfcanvas/desktop").listFiles()!!.filter { it.extension == "kt" }.flatMap { f ->
            val t = f.readText()
            res.flatMap { r -> r.findAll(t).map { it.groupValues[1].replace("\\n", "\n").replace("\\\"", "\"") } }.filter { it !in L.EN }.map { "${f.name}: $it" }
        }.distinct()
        assertTrue(missing.isEmpty(), "Ohne Übersetzung (${missing.size}):\n" + missing.joinToString("\n"))
        assertEquals(emptyList(), PdfToolsPc.Tool.entries.flatMap { listOf(it.label, it.title, it.hint) }.filter { it !in L.EN })
    }
}
