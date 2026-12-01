package de.belm.pdfcanvas

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import kotlin.math.abs
import kotlin.math.sin

/** Test-Skript (3 Seiten A4, mit Text) und Notizen dazu: Stift, Marker, Form, Texte, Markierungen, Rand, gedrehte Seite. */
object Sample {
    fun pdf(out: File) {
        PDDocument().use { doc ->
            for (label in listOf("Seite A", "Seite B", "Seite C")) {
                val page = PDPage(PDRectangle(595f, 842f))
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    for (i in 0 until 12) {
                        cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f)
                        cs.newLineAtOffset(60f, 842f - 100f - i * 40f); cs.showText("Zeile ${i + 1}: Beispieltext auf $label"); cs.endText()
                    }
                }
            }
            doc.save(out)
        }
    }

    private fun wave(x0: Float, y0: Float, n: Int = 12, w0: Float = 1.2f, press: Boolean = true) = (0 until n).joinToString(",") { i ->
        val w = if (press) w0 * (0.6f + 0.8f * abs(sin(i / 3f))) else w0
        "%.2f,%.2f,%.2f".format(java.util.Locale.US, x0 + i * 4, y0 + 8 * sin(i / 2f), w)
    }

    private fun st(tool: String, c: String, p: String, shape: String? = null): String {
        val sh = if (shape != null) ",\"shape\":\"$shape\"" else ""
        return "{\"t\":\"$tool\",\"c\":\"$c\",\"p\":[$p]$sh}"
    }

    private fun tx(x: Int, y: Int, size: Int, c: String, s: String, kind: String = "text") =
        "{\"x\":$x,\"y\":$y,\"size\":$size.0,\"c\":\"$c\",\"s\":\"$s\",\"kind\":\"$kind\"}"

    fun notes(sha: String): String {
        val s0 = listOf(
            st("pen", "#FF000000", wave(100f, 200f)), st("pen", "#FF000000", wave(150f, 205f)), st("pen", "#FF000000", wave(200f, 198f)),
            st("pen", "#FFD32F2F", wave(400f, 500f, press = false)),
            st("marker", "#FFFFEB3B", "80,300,14,300,300,14"),
            st("pen", "#FF1565C0", "100,600,1.5,300,650,1.5", "line"),
            st("pen", "#8000A000", wave(300f, 700f, w0 = 3f, press = false)),
            st("pen", "#FF000000", "50,750,1,70,750,1,0,0,0,90,750,2,0,0,0,110,750,1,130,760,1"),
            st("pen", "#FF000000", wave(620f, 100f)),
            st("pen", "#FF6A1B9A", wave(100f, 400f, n = 20)),
        ).joinToString(",")
        val t0 = listOf(
            tx(100, 100, 14, "#FF000000", "Hallo Welt\\nZeile zwei"), tx(300, 120, 16, "#FF1565C0", "x^2 + y_1", "formula"),
            tx(100, 450, 12, "#FFD32F2F", "Zweiter Text"), tx(350, 300, 12, "#FF000000", "Dritter Text"),
            // Formatierung (fett, kursiv+unterstrichen) und Kästchen-Liste, Tabelle
            "{\"x\":100,\"y\":520,\"size\":12.0,\"c\":\"#FF000000\",\"s\":\"\u2610 Aufgabe\\n\u2611 Erledigt fett\",\"kind\":\"text\",\"st\":[2,9,1,10,24,6]}",
            tx(300, 520, 11, "#FF000000", "Wert\\tEinheit\\nU\\tV\\nI\\tA", "table"),
        ).joinToString(",")
        val h0 = "{\"c\":\"#FFFFE14D\",\"s\":\"Zeile 1\",\"r\":[60,90,200,106]},{\"c\":\"#FF80D8FF\",\"s\":\"Zeile 2\",\"r\":[60,130,200,146]}," +
            "{\"c\":\"#FF1565C0\",\"s\":\"Zeile 3\",\"r\":[60,170,200,186],\"k\":1},{\"c\":\"#FFE53935\",\"s\":\"Zeile 4\",\"r\":[60,210,200,226],\"k\":2}"
        val p0 = "{\"margin\":100,\"ml\":30,\"mt\":20,\"strokes\":[$s0],\"texts\":[$t0],\"highlights\":[$h0]}"
        val p1 = "{\"margin\":0,\"strokes\":[" + st("pen", "#FF000000", wave(100f, 100f)) + "," + st("marker", "#FF80FF80", "200,200,12,400,200,12") +
            "],\"texts\":[" + tx(100, 300, 14, "#FF000000", "Text auf gedrehter Seite") + "]}"
        return "{\"schema\":3,\"sha256\":\"$sha\",\"pageCount\":3,\"pages\":{\"0\":$p0,\"1\":$p1},\"bookmarks\":{}," +
            "\"layout\":[{\"id\":0,\"src\":0,\"rot\":0},{\"id\":1,\"src\":1,\"rot\":90},{\"id\":2,\"src\":2,\"rot\":0}],\"saved\":1000}"
    }
}
