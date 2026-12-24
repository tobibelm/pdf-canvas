package de.belm.pdfcanvas

import android.text.SpannableStringBuilder
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Textfelder: Formatierung, Listen, Tabellen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)   // echte Schriftbreiten
class TextFormatTest {

    @Test fun spansSurviveEditorAndJson() {
        val e = SpannableStringBuilder("fett und kursiv")
        val f = IntArray(e.length)
        for (i in 0 until 4) f[i] = TextLayout.BOLD
        for (i in 9 until 15) f[i] = TextLayout.ITALIC or TextLayout.UNDER
        TextFormat.apply(e, f)
        val sp = TextFormat.spansOf(e)
        assertArrayEquals(intArrayOf(0, 4, TextLayout.BOLD, 9, 15, TextLayout.ITALIC or TextLayout.UNDER), sp)
        // am Ende weitertippen: Formatierung wächst mit
        e.append("e")
        assertEquals(TextLayout.ITALIC or TextLayout.UNDER, TextFormat.flagsOf(e)[15])
        val t = TextBox(1f, 2f, 12f, 0, "fett und kursiv", spans = sp)
        val back = TextBox.fromJson(JSONObject(t.toJson().toString()))
        assertArrayEquals(sp, back.spans)
        // ohne Formatierung: kein Eintrag in der Datei
        assertEquals(false, TextBox(0f, 0f, 12f, 0, "x").toJson().has("st"))
    }

    @Test fun listsContinueAndEnd() {
        val e = SpannableStringBuilder("Einkauf")
        var c = TextFormat.toggleList(e, 3, "num")
        assertEquals("1. Einkauf", e.toString()); assertEquals(6, c)
        e.append("\n")
        c = TextFormat.continueList(e, e.length - 1)!!
        assertEquals("1. Einkauf\n2. ", e.toString()); assertEquals(e.length, c)
        // leerer Punkt + Enter: Liste endet
        e.append("\n")
        c = TextFormat.continueList(e, e.length - 1)!!
        assertEquals("1. Einkauf\n", e.toString()); assertEquals(e.length, c)
        // Kästchen: nach einem abgehakten kommt ein offenes
        val b = SpannableStringBuilder("☑ fertig\n")
        TextFormat.continueList(b, b.length - 1)
        assertEquals("☑ fertig\n☐ ", b.toString())
        // gleicher Knopf nochmal: Anfang weg
        val d = SpannableStringBuilder("• Punkt")
        TextFormat.toggleList(d, 4, "dot")
        assertEquals("Punkt", d.toString())
        assertNull(TextFormat.continueList(SpannableStringBuilder("ohne\n"), 4))
    }

    @Test fun boxesToggle() {
        assertEquals("a\n☑ b", TextFormat.toggleBox("a\n☐ b", 2))
        assertEquals("☐ b", TextFormat.toggleBox("☑ b", 0))
        // in einer Tabellenzelle
        assertEquals("x\t☑ b", TextFormat.toggleBox("x\t☐ b", 2))
        // nicht am Zeilenanfang / kein Kästchen
        assertNull(TextFormat.toggleBox("a☐", 1))
        assertNull(TextFormat.toggleBox("a\nb", 2))
    }

    @Test fun tableEditing() {
        assertEquals("\t\n\t", TextFormat.newTable(2, 2))
        fun ed(s: String) = SpannableStringBuilder(s)
        // nächste Zelle, am Ende eine neue Zeile
        var e = ed("A\t\n\t")
        assertEquals(2, TextFormat.nextCell(e, 1))
        e = ed("A\tB\nC\tD")
        assertEquals(8, TextFormat.nextCell(e, 7)); assertEquals("A\tB\nC\tD\n\t", e.toString())
        e = ed("A\tB\nC\tD")
        assertEquals(2, TextFormat.addColumn(e, 0)); assertEquals("A\t\tB\nC\t\tD", e.toString())
        e = ed("A\tB\nC\tD")
        TextFormat.removeColumn(e, 6); assertEquals("A\nC", e.toString())
        e = ed("A\tB\nC\tD")
        TextFormat.removeColumn(e, 0); assertEquals("B\nD", e.toString())
        e = ed("A\tB\nC\tD")
        assertEquals(4, TextFormat.addRow(e, 0)); assertEquals("A\tB\n\t\nC\tD", e.toString())
        e = ed("A\tB\nC\tD")
        TextFormat.removeRow(e, 0); assertEquals("C\tD", e.toString())
        e = ed("A\tB\nC\tD")
        TextFormat.removeRow(e, 6); assertEquals("A\tB", e.toString())
        // ungleich lange Zeilen werden aufgefüllt
        e = ed("A\tB\nC")
        TextFormat.addRow(e, 0); assertEquals("A\tB\n\t\nC\t", e.toString())
        // letzte Zeile/Spalte bleibt
        e = ed("A"); TextFormat.removeRow(e, 0); TextFormat.removeColumn(e, 0); assertEquals("A", e.toString())
        // Formatierung wandert mit
        e = ed("fett\tB")
        TextFormat.apply(e, IntArray(e.length) { if (it < 4) TextLayout.BOLD else 0 })
        TextFormat.addColumn(e, 0)
        assertArrayEquals(intArrayOf(0, 4, TextLayout.BOLD), TextFormat.spansOf(e))
        // Listen in einer Zelle (Umbruch in der Zelle)
        e = ed("x\t• eins" + TextLayout.CELL_BREAK)
        TextFormat.continueList(e, e.length - 1)
        assertEquals("x\t• eins" + TextLayout.CELL_BREAK + "• ", e.toString())
        // Layout: jede Textstelle hat eine Cursor-Lage, Zellen nebeneinander, Zelle mit zwei Zeilen
        val t = TextBox(0f, 0f, 12f, 0, "Wert\tEinheit\nU\tV" + TextLayout.CELL_BREAK + "mV", TextKind.TABLE)
        val l = t.layout()
        assertEquals(2 * (t.text.length + 1), l.carets!!.size)
        assertEquals(true, l.runs[1].x > l.runs[0].x)
        assertEquals(true, l.runs[2].y > l.runs[0].y)
        assertEquals(true, l.runs[4].y > l.runs[3].y)
    }

    @Test fun tableInsertBetweenAndMove() {
        fun ed(s: String) = SpannableStringBuilder(s)
        var e = ed("A\tB\nC\tD")
        assertEquals(4, TextFormat.addRow(e, 4, above = true)); assertEquals("A\tB\n\t\nC\tD", e.toString())
        e = ed("A\tB\nC\tD")
        TextFormat.addColumn(e, 2, left = true); assertEquals("A\t\tB\nC\t\tD", e.toString())
        // Zeile nach unten, Spalte nach rechts – Formatierung wandert mit
        e = ed("A\tB\nC\tD")
        TextFormat.apply(e, IntArray(e.length) { if (it == 0) TextLayout.BOLD else 0 })
        assertEquals(5, TextFormat.moveRow(e, 0, 1)); assertEquals("C\tD\nA\tB", e.toString())
        assertArrayEquals(intArrayOf(4, 5, TextLayout.BOLD), TextFormat.spansOf(e))
        TextFormat.moveColumn(e, 4, 1); assertEquals("D\tC\nB\tA", e.toString())
        assertArrayEquals(intArrayOf(6, 7, TextLayout.BOLD), TextFormat.spansOf(e))
        // am Rand: nichts
        assertEquals(0, TextFormat.moveRow(ed("A\nB"), 0, -1))
    }

    @Test fun tableStyleFollowsEdits() {
        var s = TableStyle().withWidth(1, 80f).withFill(listOf(1 to 1), 0x33FF0000)
        // Spalte links einfügen: Breite und Farbe wandern eine Spalte weiter
        s = s.insertCol(0)
        assertEquals(80f, s.width(2), 0f); assertEquals(0x33FF0000, s.fill(1, 2))
        s = s.swapRows(1, 0); assertEquals(0x33FF0000, s.fill(0, 2))
        s = s.removeCol(2); assertNull(s.fill(0, 2)); assertEquals(0f, s.width(2), 0f)
        // Zeilenhöhe wandert mit, Datei behält sie, Zeile wird mindestens so hoch
        var h = TableStyle().withHeight(0, 40f).insertRow(0)
        assertEquals(40f, h.height(1), 0f); h = h.swapRows(1, 0); assertEquals(40f, h.height(0), 0f)
        val tall = TextBox(0f, 0f, 12f, 0, "A\nB", TextKind.TABLE, table = h)
        assertEquals(40f, tall.layout().rows!![1], 0.01f)
        assertEquals(40f, TextBox.fromJson(JSONObject(tall.toJson().toString())).table!!.height(0), 0.01f)
        // Datei: rein und raus
        val t = TextBox(0f, 0f, 12f, 0, "A\tB", TextKind.TABLE, table = TableStyle().withWidth(0, 50f).withFill(listOf(0 to 1), 0x3300FF00))
        val back = TextBox.fromJson(JSONObject(t.toJson().toString()))
        assertEquals(50f, back.table!!.width(0), 0.01f); assertEquals(0x3300FF00, back.table!!.fill(0, 1))
        // feste Breite: Text bricht in der Zelle um, Zeile wird höher; Füllung liegt unter der Zelle
        val long = "ein ziemlich langer Text in der Zelle"
        val free = TextBox(0f, 0f, 12f, 0, long, TextKind.TABLE).layout()
        val fixed = TextBox(0f, 0f, 12f, 0, long, TextKind.TABLE, table = TableStyle().withWidth(0, 20f).withFill(listOf(0 to 0), 0x33000000)).layout()
        assertEquals(20f, fixed.width, 0.01f)
        assertEquals(true, fixed.height > free.height * 2)
        assertEquals(1, fixed.fills.size)
        assertEquals(2 * (long.length + 1), fixed.carets!!.size)
        // skaliert mit
        assertEquals(30f, TextBox(0f, 0f, 12f, 0, "A", TextKind.TABLE, table = TableStyle().withWidth(0, 60f)).at(0f, 0f, 6f).table!!.width(0), 0.01f)
    }

    @Test fun indentAndColor() {
        val e = SpannableStringBuilder("• eins")
        TextFormat.indent(e, 3, 1)
        assertEquals("    • eins", e.toString())
        assertEquals("dot", TextFormat.listKind(e.toString()))
        e.append("\n")
        TextFormat.continueList(e, e.length - 1)
        assertEquals("    • eins\n    • ", e.toString())
        // leerer eingerückter Punkt + Enter: eine Stufe zurück
        e.append("\n")
        TextFormat.continueList(e, e.length - 1)
        assertEquals("    • eins\n• ", e.toString())
        // Farbe je Zeichen
        val c = SpannableStringBuilder("rot")
        TextFormat.apply(c, IntArray(3) { TextLayout.withColor(TextLayout.BOLD, 0xFFD32F2F.toInt()) })
        val f = TextFormat.flagsOf(c)
        assertEquals(0xFFD32F2F.toInt(), TextLayout.colorOf(f[0]))
        assertEquals(TextLayout.BOLD, f[0] and 0xF)
        val t = TextBox(0f, 0f, 12f, 0xFF000000.toInt(), "rot", spans = TextFormat.spansOf(c))
        assertEquals(0xFFD32F2F.toInt(), t.layout().runs[0].color)
        // Kästchen hinter Einrückung lässt sich abhaken
        assertEquals("    ☑ x", TextFormat.toggleBox("    ☐ x", 4))
    }

    @Test fun tableLineWidthAndTheme() {
        val st = TableStyle().withLineWidth(2.4f).withWidth(0, 80f)
        assertEquals(false, st.isEmpty)
        val back = TableStyle.fromJson(st.toJson())!!
        assertEquals(2.4f, back.lineWidth, 0.01f)
        assertEquals(2.4f, back.insertRow(0).insertCol(0).lineWidth, 0.01f)
        assertEquals(1.2f, back.scaled(0.5f).lineWidth, 0.01f)
        val laid = TextBox(0f, 0f, 12f, 0xFF000000.toInt(), "a\tb\nc\td", TextKind.TABLE, table = st).layout()
        assertEquals(true, laid.rules.isNotEmpty())
        assertEquals(2.4f, laid.rules[0].t, 0.01f)
    }
}
