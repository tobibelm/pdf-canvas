package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Fehlersuche vor der Fassung nach 0.43.0: jeder Test stellt einen gemeldeten Fehler beim Tippen, Markieren und Auswählen nach. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BugHunt044InputTest {
    private val ctx = RuntimeEnvironment.getApplication().also { Fonts.init(it) }
    private val black = 0xFF000000.toInt()
    /** An diesen Stellen (Seiten-Koordinaten) wurde ein neues Textfeld verlangt. */
    private val asked = ArrayList<Pair<Float, Float>>()

    private fun view(canvas: Boolean = false, v: DocumentView = DocumentView(ctx, null)): Pair<DocumentView, DocState> {
        v.listener = object : DocumentView.Listener {
            override fun onInkChanged() {}
            override fun onHistoryChanged() {}
            override fun onPageChanged(page: Int, count: Int) {}
            override fun onStylusDetected() {}
            override fun onSelectionChanged(count: Int) {}
            override fun onTextRequest(page: Int, x: Float, y: Float, existing: TextBox?) { asked.add(x to y) }
        }
        v.cfg = ToolConfig(ctx.getSharedPreferences("bi", Context.MODE_PRIVATE))
        val d = DocState("e".repeat(64), 1); d.layout.clear(); d.layout.add(PageRef(0, -1, 0, 595f, 842f)); d.canvas = canvas
        v.doc = d; v.refs = d.layout.toList(); v.relayout(); v.layout(0, 0, 1600, 2200)
        return v to d
    }
    private var clock = 0L
    private fun touch(v: DocumentView, action: Int, x: Float, y: Float) {
        clock += 12
        val p = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val c = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.01f })
        val e = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis() + clock, action, 1, p, c, 0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_STYLUS, 0)
        v.onTouchEvent(e); e.recycle()
    }
    /** Mit dem Stift durch diese Punkte der Seite ziehen (einer = antippen). */
    private fun pen(v: DocumentView, vararg at: Pair<Float, Float>) {
        val s = at.map { (x, y) -> v.screenX(x, 0) to v.screenY(y, 0) }
        touch(v, MotionEvent.ACTION_DOWN, s[0].first, s[0].second)
        for ((x, y) in s.drop(1)) touch(v, MotionEvent.ACTION_MOVE, x, y)
        touch(v, MotionEvent.ACTION_UP, s.last().first, s.last().second)
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun text(s: String, x: Float = 60f, y: Float = 100f, wrap: Float = 0f) = TextBox(x, y, 12f, black, s, wrapW = wrap)
    /** Das Wort [w] im getippten Text markieren. */
    private fun mark(v: DocumentView, w: String): Highlight {
        val cs = v.typedChars(0).first; val i = cs.map { it.ch }.joinToString("").indexOf(w)
        return Highlight(v.hiliteRects(i, i + w.length - 1, cs), 0xFFFFE14D.toInt(), w).also { v.doc!!.page(0).highlights.add(it) }
    }
    /** Was die einzige Markierung gerade überdeckt. */
    private fun under(v: DocumentView): String {
        val h = v.doc!!.page(0).highlights.single()
        return v.typedChars(0).first.filter { h.contains((it.x0 + it.x1) / 2, (it.y0 + it.y1) / 2, 0f) }.map { it.ch }.joinToString("")
    }
    private fun inside(b: RectF, w: Float = 595f, h: Float = 842f) = assertTrue("$b", b.left >= -0.5f && b.top >= -0.5f && b.right <= w + 0.5f && b.bottom <= h + 0.5f)

    /** Über das Ende einer kurzen Zeile hinausgezogen sprang die Markierung in die längere Zeile darunter. */
    @Test fun markStaysInItsLine() {
        val (v, d) = view(); val t = text("Spule und\nKondensator speichern"); d.page(0).texts.add(t); v.tool = Tool.HILITE
        val b = t.bounds(); val row = b.height() / 2; val y = b.top + row / 2
        pen(v, 61f to y, 100f to y, 300f to y)
        assertEquals("Spule und", d.page(0).highlights.single().text)
        // in die nächste Zeile gezogen gehört sie dazu, auch weit dahinter
        d.page(0).highlights.clear(); pen(v, 61f to y, 100f to y + row, 300f to y + row)
        assertEquals("Spule und Kondensator speichern", d.page(0).highlights.single().text)
        // und wieder zurück
        d.page(0).highlights.clear(); pen(v, 61f to y, 100f to y + row, 300f to y + row, 90f to y, 300f to y)
        assertEquals("Spule und", d.page(0).highlights.single().text)
    }

    /** Eine lange Übersetzung stand als eine Zeile da und lief über den rechten Rand hinaus. */
    @Test fun insertedTextStaysOnThePage() {
        val (v, d) = view()
        v.addTextCentered(text("Ein langer übersetzter Satz ".repeat(12).trim()))
        inside(d.page(0).texts.single().bounds())
        v.addTextCentered(text("2 + 2 = 4")); assertEquals("Kurzes bleibt eine Zeile", 0f, d.page(0).texts.last().wrapW, 0f)
    }

    /** Tabelle in Seitenbreite: jeder Tipp in eine Zelle traf eine Zeilen- oder Spaltengrenze. */
    @Test fun cellsCanBeTapped() {
        val (v, _) = view()
        val t = TextBox(60f, 100f, 12f, black, "\t\t\n\t\t\n\t\t", TextKind.TABLE); val l = t.layout()
        v.setDraft(0, t, null)
        fun sx(x: Float) = v.screenX(t.x + x, 0)
        fun sy(y: Float) = v.screenY(t.y + y, 0)
        for (r in 0..2) for (c in 0..2) {
            val x = sx((l.cols!![c] + l.cols!![c + 1]) / 2); val y = sy((l.rows!![r] + l.rows!![r + 1]) / 2)
            assertEquals("Zeile in Zelle $r/$c", -1, v.rowBorderAt(x, y)); assertEquals("Spalte in Zelle $r/$c", -1, v.colBorderAt(x, y))
        }
        // die Linien selbst und die Griffe daneben gehen weiter
        val mid = sx((l.cols!![0] + l.cols!![1]) / 2)
        assertEquals(1, v.rowBorderAt(mid, sy(l.rows!![2]) + 3)); assertEquals(1, v.rowBorderAt(sx(0f) - 40, sy(l.rows!![2]) + 20))
        assertEquals(0, v.colBorderAt(sx(l.cols!![1]) + 3, sy(l.rows!![0]) + 20)); assertEquals(0, v.colBorderAt(sx(l.cols!![1]) + 20, sy(0f) - 30))
    }

    /** Seite gedreht: breiter Text ragte hinaus (danach ging kein Drehen mehr), und Markierungen lagen neben ihrem Wort. */
    @Test fun turningKeepsTextAndMarks() {
        val (v, d) = view()
        d.page(0).texts.add(text("Dieser Satz steht oben auf der Seite, das Wort darin ist markiert und er geht weiter", 40f, 20f)); mark(v, "Wort")
        repeat(4) { k ->
            assertTrue("Drehung $k: ${v.rotatePage(0)}", d.layout[0].w == if (k % 2 == 0) 842f else 595f)
            inside(d.page(0).texts.single().bounds(), d.layout[0].w, d.layout[0].h)
            assertEquals("Drehung $k", "Wort", under(v))
        }
    }

    /** „Bild hier“ im Rand setzte das Bild auf die Seite, und auf der Leinwand landete es weit weg vom Bildschirm. */
    @Test fun imageLandsWhereYouLook() {
        val (v, d) = view()
        d.page(0).marginPt = 300f; v.relayout()
        v.imageAt = 0 to PointF(745f, 400f); v.addImage("x.png", 100, 100)
        assertEquals(745f, d.page(0).images.single().let { it.x + it.w / 2 }, 2f)
        val (c, e) = view(canvas = true)
        e.page(0).marginL = 6000f; e.page(0).marginPt = 6000f; e.page(0).marginB = 6000f; c.relayout()
        c.tx += c.width / 2f - c.screenX(-3000f, 0); c.ty += c.height / 2f - c.screenY(3000f, 0)
        c.addImage("x.png", 100, 100)
        val im = e.page(0).images.single(); assertEquals(-3000f, im.x + im.w / 2, 2f); assertEquals(3000f, im.y + im.h / 2, 2f)
    }

    /** Griff über einer fast waagerechten Linie: sie wurde nicht höher, sondern zehnmal so dick. */
    @Test fun flatStrokeHasNoHeightHandle() {
        val (v, d) = view()
        val s = Stroke(Tool.PEN, black).apply { add(100f, 300f, 1.4f); add(200f, 301f, 1.4f); add(300f, 300f, 1.4f) }
        fun pick(vararg st: Stroke) { d.page(0).strokes.addAll(st); v.select(0, st.toList(), emptyList(), emptyList(), RectF(st.minOf { it.minX }, st.minOf { it.minY }, st.maxOf { it.maxX }, st.maxOf { it.maxY })) }
        pick(s)
        fun handle(k: Int) = v.handlePoints(v.sel!!)[k].let { (x, y) -> v.selHandle(v.screenX(x, 0), v.screenY(y, 0)) }
        assertEquals(-1, handle(4)); assertEquals(-1, handle(6)); assertTrue(handle(2) >= 0)
        // hoch genug: alle Griffe
        pick(Stroke(Tool.PEN, black).apply { add(100f, 300f, 1.4f); add(200f, 420f, 1.4f); add(300f, 300f, 1.4f) })
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7), (0..7).map { handle(it) })
    }

    /** Kleines Element: die acht Griffe lagen übereinander und auf dem Text – und beim Vergrößern wanderte die Gegenseite mit. */
    @Test fun handlesOfSmallThingsStayApart() {
        val (v, d) = view(); v.showWholePage(0); v.scale = 1.6f; v.clamp()
        for (s in listOf("ab", "Ein längerer Satz in einer Zeile")) {
            d.page(0).texts.clear(); val t = text(s, 200f, 300f); d.page(0).texts.add(t); v.select(0, emptyList(), listOf(t), emptyList(), t.bounds())
            val h = v.handlePoints(v.sel!!).map { (x, y) -> v.screenX(x, 0) to v.screenY(y, 0) }
            // Ecke (5 dp Radius) und Balken (9 dp nach jeder Seite) berühren sich nicht; 1 dp = 2 Pixel
            assertTrue("$s: oben ${h[0]} ${h[4]}", h[4].first - h[0].first >= 28f); assertTrue("$s: links ${h[0]} ${h[7]}", h[7].second - h[0].second >= 28f)
            val b = t.bounds(); val (x, y) = v.handlePoints(v.sel!!)[2]
            v.tool = Tool.LASSO; pen(v, x to y, x + 40f to y + 20f, x + 80f to y + 40f)
            val n = d.page(0).texts.single(); assertTrue("$s: ${n.size}", n.size > 12.5f)
            assertEquals("$s: links", b.left, n.bounds().left, 0.3f); assertEquals("$s: oben", b.top, n.bounds().top, 0.6f)
        }
    }

    /** In der Seitenübersicht fehlten Text, Tabellen, Notizen, Formeln, Graphen, Bilder und Links: volle Seiten sahen leer aus – und genau dort löscht man Seiten. */
    @Test fun overviewShowsEverythingOnThePage() {
        val (v, d) = view(); val pg = d.page(0)
        // weißes Papier: Karolinien sähen in jedem Feld nach Inhalt aus
        d.layout[0] = PageRef(0, -1, 0, 595f, 842f, Paper.DEFAULT.copy(pattern = Pattern.PLAIN))
        File(ctx.filesDir, "img").mkdirs(); File(ctx.filesDir, "img/rot.png").outputStream().use { o -> Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFF0000.toInt()) }.compress(Bitmap.CompressFormat.PNG, 90, o) }
        fun box(k: TextKind, s: String, x: Float, y: Float) = TextBox(x, y, 12f, black, s, k)
        val at = LinkedHashMap<String, RectF>()
        for ((n, t) in listOf("Text" to box(TextKind.TEXT, "Getippter Text", 40f, 40f), "Tabelle" to box(TextKind.TABLE, "a\tb\nc\td", 40f, 100f), "Notiz" to box(TextKind.NOTE, "Merken", 40f, 200f),
            "Formel" to box(TextKind.FORMULA, "x^2+1", 40f, 280f), "Code" to box(TextKind.CODE, "int a = 1;", 40f, 340f), "Graph" to box(TextKind.GRAPH, GraphSpec(listOf(GraphFn("x", black)), -5.0, 5.0, -5.0, 5.0, BooleanArray(4) { it != 2 }, false).toJson(), 40f, 420f))) {
            pg.texts.add(t); at[n] = t.bounds()
        }
        pg.images.add(ImageItem("rot.png", 400f, 40f, 80f, 80f)); at["Bild"] = RectF(400f, 40f, 480f, 120f)
        pg.images.add(ImageItem("fehlt.png", 400f, 160f, 80f, 80f)); at["Bild (fehlt)"] = RectF(400f, 160f, 480f, 240f)
        pg.links.add(PageLink(400f, 300f, 480f, 330f, "https://example.com")); at["Link"] = RectF(400f, 300f, 480f, 330f)
        pg.strokes.add(Stroke(Tool.PEN, black).apply { add(440f, 400f, 6f) }); at["Punkt"] = RectF(436f, 396f, 444f, 404f)
        pg.marginPt = 100f; pg.paper = Paper.DEFAULT.copy(pattern = Pattern.PLAIN, bgColor = 0xFF202020.toInt()); v.relayout(); at["Rand mit dunklem Papier"] = RectF(600f, 10f, 690f, 800f)
        val b = NotesThumb.page(v, 0, null, 300)!!; val s = 300f / 695f
        for ((n, r) in at) assertTrue(n, ((r.left * s).toInt()..(r.right * s).toInt()).any { x -> ((r.top * s).toInt()..(r.bottom * s).toInt()).any { y -> b.getPixel(x.coerceIn(0, b.width - 1), y.coerceIn(0, b.height - 1)) != -1 } })
        assertEquals(0xFFFF0000.toInt(), b.getPixel((440 * s).toInt(), (80 * s).toInt()))
    }

    /** Textfeld aus Versehen geöffnet und „Rückgängig“ gedrückt: dahinter verschwand zusätzlich der letzte Strich. */
    @Test fun undoWithAnOpenFieldTakesOneStep() {
        val a = Robolectric.buildActivity(EditorActivity::class.java).get(); a.ui = PopupUi(a); a.cfg = ToolConfig(ctx.getSharedPreferences("bi", Context.MODE_PRIVATE)); a.active = a.Pane()
        val (v, d) = view(v = a.active.view); v.addTextBox(0, text("eins"))
        a.textEdit = EditorActivity.TextEdit({ a.textEdit = null }, {}, v)
        a.undoStep(); assertNull(a.textEdit); assertEquals(listOf("eins"), d.page(0).texts.map { it.text })
        a.textEdit = EditorActivity.TextEdit({ a.textEdit = null; v.addTextBox(0, text("zwei", y = 200f)) }, {}, v)
        a.undoStep(); assertEquals(listOf("eins"), d.page(0).texts.map { it.text })
        v.redo(); assertEquals(listOf("eins", "zwei"), d.page(0).texts.map { it.text })
        a.undoStep(); a.undoStep(); assertTrue(d.page(0).texts.isEmpty())
    }

    /** Ein Feld nur geöffnet und geschlossen zählte als Änderung: „Wiederholen“ war danach leer, die PDF galt als ungespeichert. */
    @Test fun closingAnUntouchedFieldIsNoStep() {
        val (v, d) = view(); val t = text("eins"); v.addTextBox(0, t); v.addTextBox(0, text("zwei", y = 200f)); v.undo()
        v.updateText(0, t, t.text, t.size, t.color)
        assertTrue(v.history.canRedo); assertSame(t, d.page(0).texts.single())
        v.updateText(0, t, "eins!", t.size, t.color); assertEquals("eins!", d.page(0).texts.single().text)
    }

    /** Mit „Text markieren“ ins Leere getippt: irgendwo auf der Seite wurde das nächstgelegene Wort markiert. */
    @Test fun tapInEmptySpaceMarksNothing() {
        val (v, d) = view(); d.page(0).texts.add(text("Hallo Welt")); v.tool = Tool.HILITE
        pen(v, 400f to 600f); assertTrue(d.page(0).highlights.isEmpty())
        val c = v.typedChars(0).first[2]; pen(v, (c.x0 + c.x1) / 2 to c.y0 - 2f); assertEquals("Hallo", under(v))
    }

    /** Text in einer anderen Schrift: die Markierung war breiter oder schmaler als das Wort. */
    @Test fun markingUsesTheFontOfTheField() {
        val (v, d) = view(); val t = TextBox(60f, 100f, 20f, black, "iiiiiiiiii", font = "bld:FiraMono-Regular.ttf"); d.page(0).texts.add(t)
        assertNotEquals("die Schriften sind verschieden breit", t.layout().width, t.with(font = "").layout().width, 5f)
        assertEquals(t.x + t.layout().width, v.typedChars(0).first.last().x1, 0.5f)
    }

    /** Markierung auf getipptem Text blieb stehen, wenn der Text sich verschob. */
    @Test fun marksStayOnTheirWords() {
        val (v, d) = view(); fun t() = d.page(0).texts.single()
        d.page(0).texts.add(text("Das ist ein langer Satz mit einem Wort darin und noch mehr Text", wrap = 120f)); mark(v, "Wort"); assertEquals("Wort", under(v))
        fun type(s: String) = t().let { v.updateText(0, it, s, it.size, it.color) }
        type("Ganz neu: " + t().text); assertEquals("davor getippt", "Wort", under(v))
        t().let { v.updateText(0, it, it.text, 18f, it.color) }; assertEquals("größer", "Wort", under(v))
        t().let { b -> v.select(0, emptyList(), listOf(b), emptyList(), b.bounds()); v.stretchSelection(b.x, b.y, 2.5f, 1) }; assertEquals("breiter", "Wort", under(v))
        type(t().text.replace("Wort", "Wörtchen")); assertEquals("ersetzt", "Wörtchen", under(v)); assertEquals("Wörtchen", d.page(0).highlights.single().text)
        type(t().text.replace("Wörtchen ", "")); assertTrue("gelöscht", d.page(0).highlights.isEmpty())
        while (v.history.canUndo) v.undo(); assertEquals("zurück", "Wort", under(v))
    }

    /** Radierer nahm den Text weg und ließ die Markierung darin über leerem Papier stehen. */
    @Test fun erasingTextTakesItsMarks() {
        val (v, d) = view(); d.page(0).texts.add(text("Hallo Welt")); mark(v, "Welt"); d.page(0).texts.add(text("bleibt", y = 300f))
        d.page(0).highlights.add(Highlight(floatArrayOf(60f, 500f, 90f, 512f), black, "PDF"))
        v.tool = Tool.ERASER; v.cfg.eraseWhat = setOf("text"); pen(v, 65f to 108f)
        assertEquals("bleibt", d.page(0).texts.single().text); assertEquals("PDF", d.page(0).highlights.single().text)
    }

    /** Eine einzelne Markierung auf einem Scan (kein Text darunter) ließ sich mit dem Lasso nicht auswählen. */
    @Test fun lassoTakesASingleMark() {
        val (v, d) = view(); d.page(0).highlights.add(Highlight(floatArrayOf(100f, 100f, 200f, 112f), 0xFFFFE14D.toInt(), ""))
        v.tool = Tool.LASSO; pen(v, 80f to 80f, 220f to 80f, 220f to 130f, 80f to 130f, 80f to 82f)
        assertEquals(1, v.sel?.highlights?.size)
    }

    /** Lasso neben der Seite angesetzt: es passierte gar nichts. */
    @Test fun lassoCanStartBesideThePage() {
        val (v, d) = view(); v.zoomBy(0.4f); v.clamp()
        val s = Stroke(Tool.PEN, black).apply { add(20f, 100f, 1.4f); add(60f, 120f, 1.4f) }; d.page(0).strokes.add(s)
        v.tool = Tool.LASSO; assertTrue("links ist Platz", v.screenX(-30f, 0) > 0f)
        pen(v, -30f to 60f, 1f to 60f, 100f to 60f, 100f to 160f, 1f to 160f, -30f to 160f)
        assertSame(s, v.sel?.strokes?.singleOrNull())
        // ganz daneben geblieben: nichts, und danach geht alles weiter
        v.clearSelection(); pen(v, -30f to 60f, -30f to 90f); assertNull(v.sel); v.tool = Tool.PEN; pen(v, 200f to 200f, 250f to 250f); assertEquals(2, d.page(0).strokes.size)
    }

    /** Cursor direkt hinter dem Kästchen und Enter: statt eines leeren Punkts darüber verschwand das Kästchen. */
    @Test fun enterBeforeTheItemKeepsItsBox() {
        val e = SpannableStringBuilder("☐ \nMilch"); TextFormat.continueList(e, 2); assertEquals("☐ \n☐ Milch", e.toString())
        val end = SpannableStringBuilder("☐ Milch\n☐ \n\nRest"); TextFormat.continueList(end, 10); assertEquals("leerer Punkt beendet die Liste", "☐ Milch\n\nRest", end.toString())
    }

    /** Knapp neben ein Textfeld getippt: weder ausgewählt noch ein neues Feld. */
    @Test fun noDeadZoneAroundText() {
        val (v, d) = view(); d.page(0).texts.add(text("Hallo Welt")); v.tool = Tool.TEXT
        for (dp in 1..20) {
            asked.clear(); v.clearSelection(); v.textTapAt(0, v.screenX(60f, 0) - dp * v.density, v.screenY(107f, 0))
            assertTrue("$dp dp daneben", v.sel != null || asked.size == 1)
        }
    }

    /** Am rechten unteren Rand verdoppelt: die Kopie lag neben der Seite. */
    @Test fun copyStaysOnThePage() {
        val (v, d) = view(); val t = text("Rand", 595f - 40f, 842f - 20f).let { it.at(595f - it.bounds().width() - 2f, it.y) }; d.page(0).texts.add(t); mark(v, "Rand")
        v.select(0, emptyList(), listOf(t), emptyList(), t.bounds()); v.duplicateSelection()
        assertEquals(2, d.page(0).texts.size); inside(d.page(0).texts[1].bounds()); assertEquals(2, d.page(0).highlights.size)
        d.page(0).highlights.last().rects.let { inside(RectF(it[0], it[1], it[2], it[3])) }
    }

    private val sample = "Die Spannung am Widerstand ist proportional zum Strom, der hindurchfließt; bei fester Spannung sinkt der Strom mit wachsendem Widerstand. " +
        "Teilt man die Spannung durch den Strom, erhält man den Widerstand in Ohm."
    /** So liegt ein Feld aus einer früheren Fassung in der Datei: ohne Angabe zur Schrift. */
    private fun older(t: TextBox) = TextBox.fromJson(t.toJson().apply { remove("fn") })
    private fun TextBox.lines() = layout().runs.groupBy { it.y }.values.map { l -> l.joinToString("") { it.text }.trim() }

    /** Android rundet Buchstabenbreiten auf ganze Punkt: ungleiche Abstände, am PC andere Zeilen, Markierungen saßen in der PDF daneben. */
    @Test fun lettersAreMeasuredExactly() {
        PDFBoxResourceLoader.init(ctx)
        PDDocument().use { d ->
            val f = PDType0Font.load(d, ctx.assets.open(Fonts.SANS_ASSET), true)
            for (s in listOf(sample, "Wort Tee AVATAR To We.", "U = R · I = 230 V", "Pfeffer, Auflage")) for (size in listOf(7f, 9.5f, 12f, 20f))
                assertEquals("$size pt: $s", f.getStringWidth(s) / 1000 * size, TextLayout.measure(s, size, false), 0.3f)
        }
        // dieselben Zeilen verlangt BugHunt044PcTest am PC
        assertEquals(listOf("Die Spannung am Widerstand ist proportional zum", "Strom, der hindurchfließt; bei fester Spannung sinkt der",
            "Strom mit wachsendem Widerstand. Teilt man die", "Spannung durch den Strom, erhält man den", "Widerstand in Ohm."), text(sample, wrap = 300f).lines())
    }

    /** Was schon getippt ist, behält Zeilen und Breite – sonst passte die Handschrift daneben nicht mehr. */
    @Test fun olderTextKeepsItsLines() {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.sans; textSize = 12f }
        val want = ArrayList<String>()
        for (w in sample.split(' ')) if (want.isNotEmpty() && p.measureText(want.last() + " " + w) <= 300f) want[want.lastIndex] += " $w" else want.add(w)
        val t = older(text(sample, wrap = 300f))
        assertEquals(want, t.lines()); assertEquals(want.maxOf { p.measureText(it) }, t.layout().width, 0.01f)
        // jedes Wort beginnt, wo es früher begann: alte Markierungen und Striche liegen weiter richtig
        val c = t.layout().carets!!; var at = 0
        for (l in want) { for (k in l.indices) if (k == 0 || l[k - 1] == ' ') assertEquals("$l, Stelle $k", p.measureText(l.substring(0, k)), c[2 * (at + k)], 0.01f); at += l.length + 1 }
        assertEquals("bleibt beim Speichern so", want, older(t.at(80f, 90f)).lines())
    }

    /** Fettes Wort im getippten Text angetippt: die Nachbarn waren mit markiert, und im Text der Markierung fehlten Leerzeichen. */
    @Test fun marksKnowTheWordsOfFormattedText() {
        val (v, d) = view(); val t = TextBox(60f, 100f, 12f, black, "Das ist ein Satz", spans = intArrayOf(4, 7, TextLayout.BOLD)); d.page(0).texts.add(t)
        fun x(i: Int) = t.x + t.layout().carets!![2 * i] + 2f
        val marks = d.page(0).highlights; v.tool = Tool.HILITE
        pen(v, x(5) to 107f); assertEquals(listOf("ist"), marks.map { it.text }); marks.clear()
        pen(v, x(1) to 107f, x(6) to 107f, x(13) to 107f); assertEquals("as ist ein Sa", marks.single().text)
        marks.clear(); d.page(0).texts[0] = text(sample, wrap = 300f)
        val c = d.page(0).texts[0].layout().carets!!; val i = sample.indexOf("zum Strom"); val e = i + 8
        pen(v, 60f + c[2 * i] + 2f to 100f + c[2 * i + 1] - 4f, 60f + c[2 * e] + 2f to 100f + c[2 * e + 1] - 4f); assertEquals("zum Strom", marks.single().text)
    }

    /** Gezeichnet, beim Cursor und in der gespeicherten PDF steht jeder Buchstabe an derselben Stelle, auch in älteren Feldern. */
    @Test fun lettersStandWhereTheCursorIs() {
        PDFBoxResourceLoader.init(ctx); val (v, _) = view()
        val dir = File(ctx.cacheDir, "breite").apply { mkdirs() }; val src = File(dir, "a.pdf")
        PDDocument().use { d -> d.addPage(PDPage(PDRectangle.A4)); d.save(src) }
        fun check(name: String, t: TextBox) {
            val c = t.layout().carets!!; fun mid(i: Int) = (c[2 * i] + c[2 * i + 2]) / 2
            // Bildschirm: die senkrechten Striche der l auf halber Höhe
            val b = Bitmap.createBitmap(4000, 160, Bitmap.Config.ARGB_8888); val cv = Canvas(b)
            cv.scale(8f, 8f); cv.translate(-t.x, -t.y); v.drawText(cv, t)
            val row = IntArray(4000); b.getPixels(row, 0, 4000, 0, 56, 4000, 1)
            val seen = ArrayList<Float>(); var from = -1
            for (x in row.indices) { val on = row[x] ushr 24 > 127; if (on && from < 0) from = x; if (!on && from >= 0) { seen.add((from + x) / 16f); from = -1 } }
            val ls = t.text.indices.filter { t.text[it] == 'l' }
            assertEquals(name, ls.size, seen.size)
            for ((k, i) in ls.withIndex()) assertEquals("$name, Bildschirm, Buchstabe $i", mid(i), seen[k], 0.4f)
            // PDF
            val out = File(dir, "b.pdf"); val s = DocState("d".repeat(64), 1).apply { page(0).texts.add(t) }
            PdfExporter.export(ctx, src, s, out, PdfExporter.Options(gridInMargin = false, embed = false, annots = false, textAnnots = false))
            val at = HashMap<Int, Float>()
            PDDocument.load(out).use { d -> object : PDFTextStripper() {
                override fun processTextPosition(p: TextPosition) { at[at.size] = p.xDirAdj }
            }.getText(d) }
            assertEquals(name, t.text.length, at.size)
            for (i in t.text.indices) assertEquals("$name, PDF, Buchstabe $i", t.x + c[2 * i], at[i]!!, 0.4f)
        }
        val s = "lll ".repeat(12).trim()
        val bold = TextBox(60f, 100f, 12f, black, s, spans = intArrayOf(10, 31, TextLayout.BOLD))
        check("neu", text(s)); check("neu, teils fett", bold); check("früher", older(text(s))); check("früher, teils fett", older(bold))
    }

    /** „✓“ und „10⁻³“ standen in der PDF als „?“, „∠“ als „<“, Emojis als „??“ – in der Handschrift-Schrift auch „Ω“ als „Ohm“. Am PC: ExportPlaceTest. */
    @Test fun everyTypedCharacterReachesThePdf() {
        PDFBoxResourceLoader.init(ctx); Fonts.init(ctx)
        val dir = File(ctx.cacheDir, "zeichen").apply { mkdirs() }; val src = File(dir, "a.pdf"); PDDocument().use { d -> d.addPage(PDPage(PDRectangle.A4)); d.save(src) }
        val s = "230 V ∠ 30° ✓ ⇒ Ω→π 10⁻³ x∈ℝ 👍 ja\tso"
        for (font in listOf(FontLib.SANS, "", "bld:Caveat-Regular.ttf")) for (kind in listOf(TextKind.TEXT, TextKind.CODE)) {
            val name = "$kind „$font“"; val t = TextBox(60f, 100f, 12f, black, s, kind, font = font)
            val out = File(dir, "b.pdf"); PdfExporter.export(ctx, src, DocState("d".repeat(64), 1).apply { page(0).texts.add(t) }, out, PdfExporter.Options(gridInMargin = false, embed = false, annots = false, textAnnots = false))
            val at = ArrayList<TextPosition>()
            PDDocument.load(out).use { d ->
                object : PDFTextStripper() { override fun processTextPosition(p: TextPosition) { at.add(p) } }.getText(d)
                fun pictures(r: com.tom_roush.pdfbox.pdmodel.PDResources): Int = r.xObjectNames.sumOf { n -> r.getXObject(n).let { x -> if (x is com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject) pictures(x.resources) else 1 } }
                assertEquals("$name: Emoji als Bild", 1, pictures(d.getPage(0).resources))
            }
            assertEquals(name, s.filterNot { it.isWhitespace() || it.isSurrogate() }, at.joinToString("") { it.unicode }.filter { it != ' ' })
            if (kind == TextKind.TEXT) { val c = t.layout().carets!!; for (w in listOf("V", "Ω", "x", "ja", "so")) {
                val i = s.indexOf(w); val n = s.take(i).count { !it.isWhitespace() && !it.isSurrogate() }
                assertEquals("$name: „$w“", t.x + c[2 * i], at.filter { it.unicode != " " }[n].xDirAdj, 0.5f)
            } }
        }
    }

    /** Neben eine kurze Zeile getippt landete der Cursor in der längeren daneben, in Tabellen in der Nachbarzelle, bei Emojis zwischen den Hälften. */
    @Test fun aTapStaysInItsLineAndCell() {
        val (v, _) = view()
        fun line(t: TextBox, i: Int) = caretAt(t, i).second - t.size * 0.35f
        val s = "eine deutlich längere Zeile\nkurz\n\nnoch eine längere Zeile"; val t = text(s); val end = s.indexOf("kurz") + 4
        assertEquals(end, v.draftIndexAt(t, t.x + 140f, line(t, end))); assertEquals(end + 1, v.draftIndexAt(t, t.x + 140f, line(t, end + 1)))
        // links eine Zeile, rechts drei: unter der einen ist immer noch ihre Zelle; eine Zeile ohne zweite Zelle nimmt die erste
        val b = TextLayout.CELL_BREAK; val tab = TextBox(60f, 100f, 12f, black, "a\tb${b}c${b}d\nx", TextKind.TABLE); val x = tab.layout().cols!!
        assertEquals(1, v.draftIndexAt(tab, tab.x + x[1] - 1f, line(tab, 7))); assertEquals(7, v.draftIndexAt(tab, tab.x + x[2] - 1f, line(tab, 7)))
        assertEquals(9, v.draftIndexAt(tab, tab.x + x[2] - 1f, line(tab, 9)))
        val e = text("a\uD83D\uDE00b"); for (k in 0..200) assertNotEquals("bei ${k / 5f}", 2, v.draftIndexAt(e, e.x + k / 5f, line(e, 0)))
        // und jede Stelle findet sich selbst wieder
        for (f in listOf(t, tab, text(sample, wrap = 180f), older(text(sample, wrap = 180f)))) for (i in 0..f.text.length)
            assertEquals("$i in ${f.text.take(20)}", caretAt(f, i), caretAt(f, v.draftIndexAt(f, caretAt(f, i).first, line(f, i))))
    }

    /** Pos1, Ende, Hoch und Runter gingen auf einer echten Tastatur nur einen Buchstaben weit. */
    @Test fun cursorKeysFollowTheLinesOnPaper() {
        fun EditText.after(from: Int, code: Int, meta: Int = 0): Int {
            setSelection(from); for (act in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) dispatchKeyEvent(KeyEvent(0, 0, act, code, 0, meta)); return selectionEnd
        }
        val s = "kurz\neine deutlich längere Zeile\n\nEnde"; val i = open(text(s)); val end = s.indexOf("\n\n"); val empty = end + 1
        assertEquals(4, i.after(end, KeyEvent.KEYCODE_DPAD_UP)); assertEquals(empty, i.after(end, KeyEvent.KEYCODE_DPAD_DOWN)); assertEquals(s.length - 4, i.after(empty, KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(5, i.after(empty, KeyEvent.KEYCODE_DPAD_UP)); assertEquals(5, i.after(end, KeyEvent.KEYCODE_MOVE_HOME)); assertEquals(end, i.after(7, KeyEvent.KEYCODE_MOVE_END))
        assertEquals(end, i.after(7, KeyEvent.KEYCODE_MOVE_END, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON)); assertEquals(7, i.selectionStart)
        val t = open(TextBox(60f, 100f, 12f, black, "a\tb\nc\tdd", TextKind.TABLE))
        assertEquals(6, t.after(2, KeyEvent.KEYCODE_DPAD_DOWN)); assertEquals(2, t.after(6, KeyEvent.KEYCODE_DPAD_UP)); assertEquals(6, t.after(8, KeyEvent.KEYCODE_MOVE_HOME)); assertEquals(1, t.after(0, KeyEvent.KEYCODE_MOVE_END))
        // aus der Zelle hinausgezogen: jetzt sind Zellen gewählt, die Buchstaben davor nicht mehr (Löschen nahm sonst nur sie)
        t.setSelection(0, 1); (t.context as EditorActivity).textCells!!(0, 0, 0f, 0f); assertEquals(t.selectionStart, t.selectionEnd)
    }

    /** Beim Tippen vor einem markierten Wort lag die Markierung bis zum Schließen des Felds auf dem falschen Wort. */
    @Test fun marksFollowWhileTyping() {
        val (v, d) = view(); val t = text("Hallo Welt"); v.addTextBox(0, t); val c = t.layout().carets!!
        d.page(0).highlights.add(Highlight(floatArrayOf(t.x + c[12], t.y, t.x + c[20], t.y + 14f), 0xFFFFE14D.toInt(), "Welt"))
        /** Von wo bis wo auf der Seite Gelb zu sehen ist. */
        fun yellow(): Pair<Float, Float> {
            val b = Bitmap.createBitmap(1200, 500, Bitmap.Config.ARGB_8888); val cv = Canvas(b); cv.drawColor(-1); cv.scale(4f, 4f)
            v.recordInk(cv, 0, d.page(0)); v.draft?.let { v.drawDraft(cv, it) }
            val px = IntArray(1200 * 500); b.getPixels(px, 0, 1200, 0, 0, 1200, 500)
            val on = px.indices.filter { (px[it] shr 16 and 255) > 230 && (px[it] shr 8 and 255) > 200 && (px[it] and 255) < 210 }.map { it % 1200 }
            return on.min() / 4f to on.max() / 4f
        }
        fun check(nu: TextBox, i: Int) { val n = nu.layout().carets!!; val (a, b) = yellow(); assertEquals(nu.x + n[2 * i], a, 1f); assertEquals(nu.x + n[2 * i + 8], b, 1f) }
        check(t, 6)
        val nu = text("Neu: Hallo Welt"); v.setDraft(0, nu, t, 5); check(nu, 11)
        v.clearDraft(); check(t, 6)
    }

    /** Eine längere Notiz lief beim Tippen in einer Zeile rechts aus der Seite; eine mehrzeilige schrieb man hinter der Tastatur weiter (nur ihr Symbol blieb im Bild). */
    @Test fun longNotesStayInSightWhileTyping() {
        val (v, _) = view()
        fun note(s: String, x: Float, y: Float) = TextBox(x, y, 12f, black, s, TextKind.NOTE)
        /** Die aufgeklappte Notiz (gelbe Fläche) in Seiten-Koordinaten. */
        fun bubble(t: TextBox): RectF {
            v.setDraft(0, t, null, t.text.length)
            val b = Bitmap.createBitmap(1400, 1800, Bitmap.Config.ARGB_8888); val cv = Canvas(b); cv.drawColor(-1); cv.scale(2f, 2f); v.drawDraft(cv, t)
            val px = IntArray(1400 * 1800); b.getPixels(px, 0, 1400, 0, 0, 1400, 1800); val on = px.indices.filter { px[it] == 0xFFFFF6C8.toInt() }
            return RectF(on.minOf { it % 1400 } / 2f, on.min() / 1400 / 2f, on.maxOf { it % 1400 } / 2f, on.max() / 1400 / 2f)
        }
        val s = "Prüfungsrelevant: Kapitel 3 bis 5, ohne den Beweis auf Folie 12. Die Herleitung kommt sicher dran, vor allem der Schritt zum Strom."
        for ((x, y) in listOf(60f to 100f, 480f to 100f, 570f to 300f, 570f to 820f)) {
            val r = bubble(note(s, x, y)); assertTrue("Notiz bei $x, $y: $r", r.left >= 0f && r.right <= 595f && r.bottom <= 842f && r.height() > 20f)
            assertFalse("bei $x, $y verdeckt der Text das Symbol: $r", RectF.intersects(r, RectF(x + 1, y + 1, x + 17, y + 17)))
        }
        val t = note("Zeile\n".repeat(30) + "Ende", 60f, 300f); val low = bubble(t).bottom
        v.revealDraft(1000); assertTrue("Cursor bei ${v.screenY(low, 0)} hinter der Tastatur", v.screenY(low, 0) <= 1000f)
    }

    /** Nach dem Tippen stand die Seite woanders: ganz oben mit einer Lücke darüber, weiter unten ein Stück verschoben. */
    @Test fun thePageReturnsAfterTyping() {
        val (v, d) = view(); for (k in 1..2) d.layout.add(PageRef(k, -1, k, 595f, 842f)); v.refs = d.layout.toList(); v.relayout()
        fun keyboard(open: Boolean) = v.layout(0, 0, 1600, if (open) 1100 else 2200)
        /** Bei [y] tippen, mit [hand] dabei von Hand verschieben; Lage der Seite danach. */
        fun type(y: Float, s: String = "Text", hand: Float = 0f): Float {
            val zoom = v.scale; v.setDraft(0, text("Te", y = y), null, 2); v.revealDraft(2100); keyboard(true); v.revealDraft(1000); assertEquals(zoom, v.scale, 0f)
            v.setDraft(0, text(s, y = y), null, s.length); v.revealDraft(1000); assertTrue("Feld bei $y nicht zu sehen", v.screenY(y, 0) < 1000f && v.screenY(y + 15f, 0) > 0f || s.length > 99)
            v.ty += hand; v.clearDraft(); keyboard(false); return v.ty
        }
        val at = v.ty
        for (y in listOf(2f, 40f, 300f, 700f, 800f)) assertEquals("bei $y", at, type(y), 1f)
        // beim Blättern wurde die ganze Seite dabei so klein, dass man das Getippte kaum lesen konnte
        v.pageTurn = TURN_VERTICAL; v.showWholePage(0); val whole = v.ty; for (y in listOf(2f, 400f, 800f)) assertEquals("Blättern, bei $y", whole, type(y), 1f)
        v.pageTurn = TURN_SCROLL
        // von Hand tief gestellt (die Seite beginnt erst in Bildschirmmitte): das bleibt so
        v.ty = 1000f; assertEquals(1000f, type(100f), 1f)
        // beim Tippen selbst weitergeschoben: dort bleibt sie
        v.ty = at; val moved = type(700f, hand = -300f); assertTrue("$moved", moved < at - 300f)
        // lang getippt: die letzte Zeile bleibt im Bild
        v.ty = at; type(500f, "Zeile\n".repeat(40)); assertTrue(v.screenY(500f + 40 * 15f, 0) < 2200f)
        // Fenster beim Tippen verkleinert oder gedreht: die Seite lässt sich danach (und währenddessen) nicht aus dem Bild schieben
        fun low() { v.ty = 9999f; v.clamp(); assertTrue("${v.ty} bei Höhe ${v.height}", v.ty <= v.height / 2f + 1f) }
        for ((w, h) in listOf(1600 to 1100, 2200 to 900)) {
            v.layout(0, 0, 1600, 2200); v.ty = at; v.setDraft(0, text("Te", y = 300f), null, 2); keyboard(true); v.revealDraft(1000); low()
            v.layout(0, 0, w, h); v.revealDraft(h - 100); v.clearDraft()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3)); low()
        }
    }

    /** Vergrößert lief eine längere Zeile beim Tippen unter die Werkzeugleiste und aus dem Bild: man sah nicht mehr, was man schrieb. */
    @Test fun theTypedLineStaysInSight() {
        val (v, _) = view(); v.zoomBy(2f); val at = v.tx; val x0 = v.localX(900f, 0)
        /** Tippen neben einer Leiste, die rechts ab 1400 liegt; Lage des Cursors danach. */
        fun type(s: String): Float { val t = text(s, x = x0); v.setDraft(0, t, null, s.length); v.revealDraft(1000, 24, 1400); return v.screenX(caretAt(t, s.length).first, 0) }
        type("Hier"); assertEquals("noch Platz: die Seite bleibt stehen", at, v.tx, 0f)
        val s = "Die Spannung am Widerstand ist proportional"
        for (n in 5..s.length) type(s.take(n)).let { assertTrue("nach $n Zeichen bei $it", it in 24f..1400f) }
        val far = v.tx; assertTrue("$far", far < at - 300f)
        type("$s\nund").let { assertTrue("nächste Zeile bei $it", it in 24f..1400f) }
        v.clearDraft(); assertEquals("danach steht die Seite wie vorher", at, v.tx, 1f)
        // beim Tippen von Hand weitergeschoben: dort bleibt sie
        type(s); v.tx -= 40f; val moved = v.tx; v.clearDraft(); assertEquals(moved, v.tx, 1f)
    }

    /** Zeilenlinie ziehen, während die Tabelle knapp über der Tastatur steht: die Seite rückte dabei hoch, die Linie lief dem Finger davon. */
    @Test fun aDraggedTableLineStaysUnderTheFinger() {
        val (v, _) = view(); v.layout(0, 0, 1600, 1100)
        var s = TableStyle.EMPTY
        fun table() = TextBox(60f, 300f, 12f, black, "a\tb\nc\td", TextKind.TABLE, table = s)
        fun line() = v.screenY(300f + table().layout().rows!!.last(), 0)
        val plain = v.listener!!
        v.listener = object : DocumentView.Listener by plain {
            override fun onTableRowHeight(row: Int, height: Float) { s = s.withHeight(row, height); v.setDraft(0, table(), null, 0); v.revealDraft(1000) }
        }
        v.ty += 900f - line(); v.setDraft(0, table(), null, 0); v.revealDraft(1000)
        val x = v.screenX(70f, 0); val y = line()
        touch(v, MotionEvent.ACTION_DOWN, x, y)
        for (k in 1..10) { touch(v, MotionEvent.ACTION_MOVE, x, y + 4 * k); assertEquals("nach ${4 * k} px", y + 4 * k, line(), 2f) }
        touch(v, MotionEvent.ACTION_UP, x, y + 40)
        assertTrue("danach wieder ganz über der Leiste: ${line()}", line() < 1000f - 40f)
    }

    /** „Bild hier“ merkte sich die Stelle auf dem Bildschirm: rückte die Seite, bis das Bild gewählt war, landete es woanders. */
    @Test fun thePictureLandsWhereItWasWanted() {
        val (v, d) = view(); v.imageAt = 0 to PointF(300f, 400f)
        v.ty -= 200f; v.addImage("x.png", 100, 100)
        val b = d.page(0).images.single().bounds(); assertEquals(300f, b.centerX(), 1f); assertEquals(400f, b.centerY(), 1f)
    }

    /** „Ordner umbenennen“, „Gehe zu Seite“ …: Enter bestätigte nicht. Die Tastatur geht dort nie von selbst auf, erst beim Antippen des Felds. */
    @Test fun enterConfirmsDialogsThatOnlyAskForText() {
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get(); val ui = PopupUi(a)
        lateinit var f: EditText; var ok = 0
        val dlg = ui.dialog("Umbenennen") { c, _ -> f = ui.field(c, "Name", "alt"); ui.okOnEnter(f, ui.button(c, "Umbenennen", primary = true) { ok++ }) }
        shadowOf(Looper.getMainLooper()).idle()
        val imm = a.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager; val ime = shadowOf(imm)
        // Robolectric meldet Android „kein Touchscreen“, dann bekommt das erste Feld den Fokus: zurück auf Anfang wie am Tablet
        f.clearFocus(); imm.hideSoftInputFromWindow(f.windowToken, 0)
        val o = dlg.window!!.decorView.viewTreeObserver
        o.javaClass.getDeclaredMethod("dispatchOnWindowFocusChange", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(o, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("von selbst", ime.isSoftInputVisible)
        f.requestFocusFromTouch(); shadowOf(Looper.getMainLooper()).idle()
        assertTrue("angetippt", ime.isSoftInputVisible); assertEquals("alt", f.text.substring(f.selectionStart, f.selectionEnd))
        f.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE); assertEquals(1, ok)
        // eine echte Tastatur meldet Enter beim Drücken und beim Loslassen: zählt einmal
        for (w in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) f.dispatchKeyEvent(KeyEvent(w, KeyEvent.KEYCODE_ENTER)); assertEquals(2, ok)
    }

    /** Graph: reicht der Bereich bis zu einer Zahl der Achse (0 bis 10, −3 bis 4, 0 bis 100), lag die letzte Zahl auf dem „y“ bzw. „x“ an der Pfeilspitze. */
    @Test fun graphAxisNamesStayReadable() {
        val clash = ArrayList<String>()
        for ((x0, x1) in listOf(-4.0 to 4.0, 0.0 to 10.0, 0.0 to 100.0, 0.0 to 1000.0, 0.0 to 0.001, -100.0 to 0.0)) for ((y0, y1) in listOf(-3.0 to 4.0, 0.0 to 10.0, 0.0 to 1000.0, -1.0 to 1.0, -10.0 to 0.0)) {
            val t = GraphRender.build(GraphSpec(listOf(GraphFn("", 0)), x0, x1, y0, y1, BooleanArray(4), false)).texts
            for (n in t.filter { it.text == "x" || it.text == "y" }) t.filter { it !== n && RectF.intersects(it.bounds(), n.bounds()) }.forEach { clash.add("x $x0..$x1, y $y0..$y1: ${it.text} auf ${n.text}") }
        }
        assertEquals(emptyList<String>(), clash)
    }

    /** Graph: bei x² standen „Nullst. (0 | 0)“ und „Min (0 | 0)“ genau übereinander, bei x² − 4 überdeckten sich alle drei Beschriftungen. */
    @Test fun graphLabelsDoNotCoverEachOther() {
        for ((f, y) in listOf("x^2" to 6.0, "x^2" to 110.0, "x^2-4" to 6.0, "x^2-4" to 110.0, "x^3-9x" to 20.0, "sqrt(x)" to 6.0)) {
            val g = GraphRender.build(GraphSpec(listOf(GraphFn(f, 0xFF123456.toInt())), -10.0, 10.0, -y / 5, y, booleanArrayOf(true, true, false, true), false, 300f, 200f, emptyMap()))
            val labels = g.texts.filter { "|" in it.text }; assertTrue("$f: ${g.texts.map { it.text }}", labels.isNotEmpty())
            for (l in labels) {
                val b = l.bounds(); assertTrue("$f: ${l.text} ragt aus dem Bild: $b", b.left >= 0f && b.top >= 0f && b.right <= 300f && b.bottom <= 200f)
                b.inset(1f, 1.5f) // die Zeilenkästen haben oben und unten Luft
                for (o in g.texts) if (o !== l) { val c = o.bounds(); c.inset(1f, 1.5f); assertFalse("$f bis $y: ${l.text} über ${o.text}", b.intersects(c.left, c.top, c.right, c.bottom)) }
            }
        }
    }

    /** „Formular ausfüllen“ liest die Felder erst nach dem Öffnen ein; Android sperrt die Tastatur für Dialoge, die beim Öffnen keins hatten: Antippen half nicht. */
    @Test fun keyboardOpensForFieldsAddedAfterTheDialog() {
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get(); val ui = PopupUi(a)
        lateinit var c: android.widget.LinearLayout
        val dlg = ui.dialog("Formular ausfüllen") { card, _ -> c = card; ui.hint(card, "Formular wird gelesen …") }
        shadowOf(Looper.getMainLooper()).idle()
        fun locked() = dlg.window!!.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM != 0
        assertTrue("Voraussetzung: Android sperrt", locked())
        val f = ui.field(c, "Name", ""); shadowOf(Looper.getMainLooper()).idle(); f.clearFocus()
        f.requestFocusFromTouch(); shadowOf(Looper.getMainLooper()).idle()
        assertFalse(locked())
    }

    /** Ein Objekt, dessen Konstruktor hier nicht läuft (z. B. PageRenderer: PdfRenderer gibt es in Robolectric nicht). */
    @Suppress("UNCHECKED_CAST") private fun <T> blank(c: Class<T>): T {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, c) as T
    }
    private fun <T : android.view.View> find(g: ViewGroup, c: Class<T>, ok: (T) -> Boolean = { true }): T? = (0 until g.childCount).firstNotNullOfOrNull { k ->
        val w = g.getChildAt(k); if (c.isInstance(w) && ok(c.cast(w)!!)) c.cast(w) else (w as? ViewGroup)?.let { find(it, c, ok) } }

    /** Neuere Android-Versionen lehnen die erste Anfrage nach der Tastatur manchmal ab: das Textfeld war offen, die Tastatur fehlte. */
    @Test fun theKeyboardIsAskedForTwice() {
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get(); val f = EditText(a); a.setContentView(f); f.requestFocus()
        val imm = a.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager; val ime = shadowOf(imm); val main = shadowOf(Looper.getMainLooper())
        askIme(f); main.idle(); assertTrue(ime.isSoftInputVisible)
        // die erste Anfrage ging verloren
        imm.hideSoftInputFromWindow(f.windowToken, 0); main.idleFor(java.time.Duration.ofSeconds(1)); assertTrue(ime.isSoftInputVisible)
        // das Feld ist inzwischen zu: keine Tastatur mehr
        askIme(f); main.idle(); imm.hideSoftInputFromWindow(f.windowToken, 0); (f.parent as ViewGroup).removeView(f)
        main.idleFor(java.time.Duration.ofSeconds(1)); assertFalse(ime.isSoftInputVisible)
    }

    /** Mit einer Tastatur am Tablet drückte die Leertaste nach der ersten Taste den Menüknopf (und darin „Zurück zur Bibliothek“ …), statt zu blättern. */
    @Test fun keysTurnPagesInsteadOfPressingTheMenu() {
        val a = Robolectric.buildActivity(EditorActivity::class.java).get(); a.ui = PopupUi(a); a.cfg = ToolConfig(ctx.getSharedPreferences("bi", Context.MODE_PRIVATE)); a.store = Store(ctx)
        a.root = FrameLayout(a); a.bar = FloatingToolbar(a.root) { }; a.active = a.Pane(); a.panes.add(a.active); a.panesRow = android.widget.LinearLayout(a)
        a.root.addView(a.panesRow); a.panesRow.addView(a.active.frame)
        val host = Robolectric.buildActivity(android.app.Activity::class.java).setup().get(); host.setContentView(a.root)
        val (v, d) = view(v = a.active.view); for (k in 1..4) d.layout.add(PageRef(k, -1, k, 595f, 842f)); v.refs = d.layout.toList(); v.relayout()
        a.active.s = EditorActivity.Session(d.sha, "x", blank(PageRenderer::class.java), d, blank(DocIndex::class.java), null)
        var menu = 0; a.active.label.setOnClickListener { menu++ }; a.active.label.visibility = View.VISIBLE
        a.keysGoToPage()
        val decor = host.window.decorView; val window = View::class.java.getMethod("getViewRootImpl").invoke(decor)
        // Androids eigene Umschaltung: nach einer Berührung verlässt die erste Taste den Berührungsmodus; true = Fokus vergeben, Taste verbraucht
        fun touchMode(on: Boolean) = window.javaClass.getDeclaredMethod("ensureTouchModeLocally", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(window, on) as Boolean
        touchMode(true); assertNull(decor.findFocus())
        fun key(code: Int) {
            if (touchMode(false)) return
            for (act in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) KeyEvent(act, code).let { if (!decor.dispatchKeyEvent(it) && act == KeyEvent.ACTION_DOWN) a.onKeyDown(code, it) }
        }
        for (k in 1..3) { key(KeyEvent.KEYCODE_SPACE); assertEquals("nach $k-mal Leertaste (Menü gedrückt: $menu)", k, v.currentPage()) }
        key(KeyEvent.KEYCODE_PAGE_UP); assertEquals(2, v.currentPage()); assertEquals(0, menu)
        assertFalse("die Seite wird beim Fokus nicht eingefärbt", v.defaultFocusHighlightEnabled); assertFalse("beim Berühren ändert sich nichts", v.isFocusableInTouchMode)
    }

    /** Navigation, Reiter „Suche“: der Seitentext [pages], das Suchwort [q]; [hit] bekommt den angetippten Treffer. */
    private fun searchTab(v: DocumentView, pages: Array<String>, q: String, hit: (NavPanel.SearchHit) -> Unit = {}): android.widget.ListView? {
        val ix = blank(DocIndex::class.java); DocIndex::class.java.getDeclaredField("texts").apply { isAccessible = true }.set(ix, pages)
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val card = NavPanel(a, v, blank(PageRenderer::class.java), ix, {}, {}, {}, q) { _, h, i -> hit(h[i]) }.build(460, 1400, 1) as ViewGroup
        a.setContentView(card); shadowOf(Looper.getMainLooper()).idle()
        return find(card, android.widget.ListView::class.java)
    }

    /** Suche im Dokument: getippter Text und Notizen fehlten („Nichts gefunden“), nur der Text der PDF und die Handschrift zählten. */
    @Test fun theSearchFindsWhatWasTyped() {
        val (v, d) = view(); val t = text("Strom ist überall gleich. ".repeat(20) + "Maschenregel nach\nKirchhoff", y = 300f, wrap = 400f); d.page(0).texts.add(t)
        val hits = ArrayList<NavPanel.SearchHit>(); val list = searchTab(v, arrayOf("Ohmsches Gesetz"), "kirchhoff maschen", hits::add)!!
        assertEquals(1, list.adapter.count)
        list.performItemClick(list.getChildAt(0), 0, 0)
        val h = hits.single(); assertEquals(t.bounds(), h.inkRect)
        assertTrue("Ausschnitt um die Stelle: ${h.snippet}", "Maschenregel nach Kirchhoff" in h.snippet && h.snippet.length < 150)
    }

    /** Lässt sich der Text der PDF nicht lesen, sind die eigenen Notizen trotzdem zu finden. */
    @Test fun theSearchFindsNotesInAnUnreadablePdf() {
        val (v, d) = view(); d.page(0).texts.add(text("Kirchhoff", y = 300f))
        val ix = DocIndex(ctx, File(ctx.cacheDir, "kaputt.pdf").apply { writeText("kein PDF") }, File(ctx.cacheDir, "kaputt.json"))
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val card = NavPanel(a, v, blank(PageRenderer::class.java), ix, {}, {}, {}, "kirchhoff").build(460, 1400, 1) as ViewGroup; a.setContentView(card)
        val end = System.nanoTime() + 10_000_000_000L; while (!ix.textFailed && System.nanoTime() < end) Thread.sleep(20)
        Thread.sleep(100); shadowOf(Looper.getMainLooper()).idle(); assertTrue(ix.textFailed)
        val input = find(card, EditText::class.java)!!
        fun type(s: String) { input.setText(s); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1)) }
        type("kirchhof"); assertEquals(1, find(card, android.widget.ListView::class.java)!!.adapter.count)
        type(""); assertTrue(find(card, android.widget.TextView::class.java) { it.text.toString() == "Der Text dieser PDF lässt sich nicht lesen" } != null)
    }

    /** Am Tablet verdeckt die Tastatur fast alle Treffer: Wer an der Liste zieht, will sie sehen. */
    @Test fun draggingTheHitsHidesTheKeyboard() {
        val (v, d) = view(); d.layout[0] = PageRef(0, 0, 0, 595f, 842f)
        val list = searchTab(v, arrayOf("Strom und Spannung. ".repeat(40)), "strom")!!; assertEquals(40, list.adapter.count)
        val ime = shadowOf(list.context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
        assertTrue("beim Tippen", ime.isSoftInputVisible)
        // Robolectric reicht den Listener nicht an die echte Liste weiter: direkt rufen
        shadowOf(list).onScrollListener.onScrollStateChanged(list, android.widget.AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL)
        assertFalse("beim Ziehen", ime.isSoftInputVisible)
    }

    /** Am Zeilenende getrennte Wörter („elektri-“, „sche“) standen in der Trefferliste, auf der Seite war dann nichts markiert. */
    @Test fun aWordSplitAtTheLineEndIsMarked() {
        val (v, d) = view(); d.layout[0] = PageRef(0, 0, 0, 595f, 842f); v.refs = d.layout.toList()
        fun line(s: String, y: Float) = s.mapIndexed { i, c -> CharBox(60f + 6 * i, y, 66f + 6 * i, y + 12, c) }
        v.textSource = { _, done -> done(line("Die elektri-", 100f) + CharBox(132f, 100f, 132.1f, 112f, ' ') + line("sche Vor- und Nachteile", 114f)) }
        v.showSearchHitAt(0, "elektrische", 0)
        assertEquals("je Zeile ein Rechteck", listOf(84f, 100f, 132.1f, 112f, 60f, 114f, 84f, 126f), v.searchFocus.toList())
        v.showSearchHitAt(0, "vor- und", 0)
        assertEquals(listOf(90f, 114f, 138f, 126f), v.searchFocus.toList())
    }

    /** Das Eingabefeld des Textfelds [t] auf dem Blatt. */
    private fun open(t: TextBox): EditText {
        val a = Robolectric.buildActivity(EditorActivity::class.java).get(); a.ui = PopupUi(a); a.cfg = ToolConfig(ctx.getSharedPreferences("bi", Context.MODE_PRIVATE))
        a.root = FrameLayout(a); a.bar = FloatingToolbar(a.root) { }; a.active = a.Pane()
        val (v, _) = view(v = a.active.view); v.addTextBox(0, t); a.textEditor(a.active, 0, t.x, t.y, t)
        return find(a.root, EditText::class.java)!!
    }

    /** Tab sprang mitten im Tippen auf den Knopf „Text ▾“, das danach Getippte war weg. Er rückt ein wie am PC, in der Tabelle geht er in die nächste Zelle. */
    @Test fun tabStaysInTheText() {
        fun EditText.tab() = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).all { dispatchKeyEvent(KeyEvent(0, 0, it, KeyEvent.KEYCODE_TAB, 0)) }
        for (kind in listOf(TextKind.TEXT, TextKind.CODE, TextKind.NOTE)) {
            val i = open(TextBox(60f, 100f, 12f, black, "abc", kind)); i.setSelection(1, 2)
            assertTrue("$kind: Tab geht an den nächsten Knopf", i.tab()); assertEquals("a    c", i.text.toString()); assertEquals(5, i.selectionEnd)
            i.text.insert(5, "x\ty")   // ⇥ der Bildschirmtastatur oder aus Excel eingefügt
            assertEquals("a    x    yc", i.text.toString()); assertEquals(11, i.selectionEnd)
        }
        val t = open(TextBox(60f, 100f, 12f, black, "a\tb", TextKind.TABLE)); t.setSelection(0)
        assertTrue(t.tab()); assertEquals("a\tb", t.text.toString()); assertTrue(t.selectionEnd >= 2); t.text.insert(3, "\tc"); assertEquals("a\tb\tc", t.text.toString())
    }

    /** Navigation, Reiter „Notizen“: „Als Lernzettel teilen · Kopieren“ lag hinter dem ersten Eintrag der Liste. */
    @Test fun theNotesListStartsBelowItsButtons() {
        val (v, d) = view(); for (k in 0..40) d.page(0).highlights.add(Highlight(floatArrayOf(10f, 20f * k, 90f, 20f * k + 12), 0xFFFFE14D.toInt(), "Ohmsches Gesetz $k"))
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val card = NavPanel(a, v, blank(PageRenderer::class.java), blank(DocIndex::class.java), {}, {}, {}).build(460, 1400, 4) as ViewGroup
        fun exactly(n: Int) = android.view.View.MeasureSpec.makeMeasureSpec(n, android.view.View.MeasureSpec.EXACTLY)
        card.measure(exactly(920), exactly(1400)); card.layout(0, 0, 920, 1400)
        fun place(w: android.view.View) = android.graphics.Rect().also { w.getDrawingRect(it); card.offsetDescendantRectToMyCoords(w, it) }
        val copy = place(find(card, android.widget.TextView::class.java) { it.text.toString() == "Kopieren" }!!); val list = place(find(card, android.widget.ListView::class.java)!!)
        assertTrue("Knöpfe $copy, Liste $list", list.top >= copy.bottom && list.height() > 800 && list.bottom <= 1400)
    }

    /** Offener Text wurde erst nach „Fertig“ oder beim Verlassen gesichert: stürzte die App mitten im Tippen ab, war alles seit dem Öffnen des Felds weg. */
    @Test fun whatIsBeingTypedIsAlreadySaved() {
        val a = Robolectric.buildActivity(EditorActivity::class.java).get(); a.ui = PopupUi(a); a.cfg = ToolConfig(ctx.getSharedPreferences("bi", Context.MODE_PRIVATE)); a.store = Store(ctx)
        a.root = FrameLayout(a); a.bar = FloatingToolbar(a.root) { }; a.active = a.Pane(); a.panes.add(a.active); a.panesRow = android.widget.LinearLayout(a)
        val (v, d) = view(v = a.active.view); val old = text("alt", y = 300f); d.page(0).texts.add(old)
        val s = EditorActivity.Session(d.sha, "x", blank(PageRenderer::class.java), d, blank(DocIndex::class.java), null); a.active.s = s
        val plain = v.listener!!; v.listener = object : DocumentView.Listener by plain { override fun onInkChanged() = a.inkChanged(s) }
        // auf dem Server verknüpft (den Schlüsselspeicher gibt es hier nicht, darum der schon entschlüsselte Zugang)
        val url = "http://127.0.0.1:9"; ctx.getSharedPreferences("nextcloud", Context.MODE_PRIVATE).edit().putString("url", url).putString("user", "u").putString("pass", "x").putString("folder", "/").putBoolean("raw", true).commit()
        @Suppress("UNCHECKED_CAST") (Nextcloud::class.java.getDeclaredField("known").apply { isAccessible = true }.get(Nextcloud) as MutableMap<String, Pair<String, Nextcloud.Config>>)[""] = "$url|u|x|/|true" to Nextcloud.Config(url, "u", "p", "/", raw = true)
        Nextcloud.setLink(ctx, d.sha, Nextcloud.Link("/x.pdf")); assertTrue(a.ncLinked(d.sha))
        fun saved(): List<String>? {
            shadowOf(Looper.getMainLooper()).idleFor(2, java.util.concurrent.TimeUnit.SECONDS); a.inkIo.submit { }.get()
            return a.store.inkJson(d.sha)?.let { j -> DocState.fromJson(org.json.JSONObject(j), 1).page(0).texts.map { it.text } }
        }
        fun field() = find(a.root, EditText::class.java)!!

        a.textEditor(a.active, 0, 60f, 100f, null); assertNull("nur geöffnet", saved()); assertFalse(a.pdfDirty(d.sha))
        field().append("Vorlesung"); assertEquals(listOf("alt", "Vorlesung"), saved())
        assertEquals("steht erst nach „Fertig“ auf der Seite", 1, d.page(0).texts.size); assertTrue("fehlt noch in der PDF", a.pdfDirty(d.sha))
        assertEquals("auch ein stiller PDF-Export nimmt es mit", 2, a.current(s).page(0).texts.size)
        assertFalse("mitten im Tippen nicht hochladen: sonst käme die Frage nach der anderen Fassung", d.sha in a.notesUpPending)
        // verworfen: auch aus dem Gesicherten wieder weg, und die PDF ist so aktuell wie vorher
        find(a.root, android.widget.TextView::class.java) { it.text.toString() == "✕" }!!.performClick(); shadowOf(Looper.getMainLooper()).idle()
        find(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView as ViewGroup, android.widget.TextView::class.java) { it.text.toString() == "Verwerfen" }!!.let { (it.takeIf { w -> w.isClickable } ?: it.parent as android.view.View).performClick() }
        assertNull(a.textEdit); assertEquals(listOf("alt"), saved()); assertFalse(a.pdfDirty(d.sha))
        // vorhandenes Feld: einmal da, nicht zweimal
        a.notesUpPending.clear(); a.textEditor(a.active, 0, old.x, old.y, old); field().append(" neu"); assertEquals(listOf("alt neu"), saved()); assertFalse(d.sha in a.notesUpPending)
        a.textEdit!!.commit(); assertEquals(listOf("alt neu"), saved()); assertTrue(d.sha in a.notesUpPending)
        // ganz geleert und fertig: weg
        d.page(0).texts.single().let { a.textEditor(a.active, 0, it.x, it.y, it) }; field().setText(""); assertEquals(emptyList<String>(), saved()); a.textEdit!!.commit(); assertEquals(emptyList<String>(), saved())
    }

    /** Eine lange Reihe Emojis ohne Leerzeichen brach mitten in einem um: am Rand standen zwei halbe Zeichen. */
    @Test fun wrappingKeepsEmojiWhole() {
        for (w in 40..60) for (t in listOf(text("\uD83D\uDE00".repeat(20), wrap = w.toFloat()), text("a" + "\uD83D\uDE00".repeat(20), wrap = w.toFloat())))
            for (r in t.layout().runs) assertTrue("Breite $w: ${r.text.map { it.code.toString(16) }}", !r.text.first().isLowSurrogate() && !r.text.last().isHighSurrogate())
    }
}
