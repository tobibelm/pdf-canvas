package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Englischer Modus: jeder Text, der im Code mit L.t(...) markiert ist, hat eine Übersetzung mit denselben Platzhaltern. */
class L10nTest {
    private val src = listOf(File("src/main/java/de/belm/pdfcanvas"), File("app/src/main/java/de/belm/pdfcanvas")).first { it.isDirectory }

    /** Kotlin-String-Literal zurückübersetzen (\" \\ \$ \n). */
    private fun unescape(s: String) = s.replace("\\\"", "\"").replace("\\$", "$").replace("\\n", "\n").replace("\\\\", "\\")

    private fun keys(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val re = Regex("""L\.t\(\s*"((?:[^"\\]|\\.)*)"""")
        for (f in src.listFiles { f -> f.name.endsWith(".kt") }.orEmpty()) {
            if (f.name.startsWith("L10n") || f.name == "L.kt") continue
            for (m in re.findAll(f.readText())) out.putIfAbsent(unescape(m.groupValues[1]), f.name)
        }
        return out
    }

    @Test fun jederTextHatEineUebersetzung() {
        val missing = keys().filter { (k, _) -> k !in L.EN }
        assertTrue("Ohne Übersetzung (${missing.size}):\n" + missing.entries.take(60).joinToString("\n") { "${it.value}: ${it.key}" }, missing.isEmpty())
    }

    @Test fun keineVariablenImSchluessel() {
        val bad = keys().filter { (k, _) -> Regex("""\$[a-zA-Z{]""").containsMatchIn(k) }
        assertTrue("\$-Variablen im Schlüssel (statt {0}):\n" + bad.entries.joinToString("\n") { "${it.value}: ${it.key}" }, bad.isEmpty())
    }

    @Test fun platzhalterPassen() {
        val ph = Regex("""\{\d+\}""")
        val wrong = L.EN.filter { (de, en) -> ph.findAll(de).map { it.value }.toSortedSet() != ph.findAll(en).map { it.value }.toSortedSet() }
        assertTrue("Platzhalter verschieden:\n" + wrong.entries.joinToString("\n") { "${it.key} -> ${it.value}" }, wrong.isEmpty())
    }

    @Test fun keineWiderspruechlichenDoppel() {
        // derselbe deutsche Text in zwei Wörterbüchern mit verschiedener Übersetzung: das spätere gewänne still
        val maps = listOf(EN_CORE, EN_LIB, EN_MENUS, EN_SAVE, EN_CALC, EN_EDITOR, EN_MISC, EN_PC)
        val seen = HashMap<String, String>()
        val bad = ArrayList<String>()
        for (m in maps) for ((k, v) in m) { val old = seen.put(k, v); if (old != null && old != v) bad.add("$k: $old / $v") }
        assertTrue("Verschiedene Übersetzungen:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** Technische Meldungen: bekannte Fälle in eigenen Worten, sonst als technisch gekennzeichnet; eigene Texte bleiben. */
    @Test fun systemFehlerWerdenErklaert() {
        assertEquals("Technischer Fehler: Connection reset, read failed", java.io.IOException("Connection reset, read failed").deutsch())
        assertEquals("Kein Zugriff – ist die Datei noch in einem anderen Programm offen?", java.nio.file.AccessDeniedException("x.pdf").deutsch())
        assertEquals("Gespeicherte PDF hat keine Seiten", IllegalStateException("Gespeicherte PDF hat keine Seiten").deutsch())
    }

    @Test fun deutschBleibtDeutsch() {
        // ohne englischen Modus kommt der deutsche Text unverändert zurück (Tests und Oberfläche bleiben gleich)
        assertEquals("Seite 3 von 5", L.t("Seite {0} von {1}", 3, 5))
        assertEquals("Speichern", L.t("Speichern"))
    }
}
