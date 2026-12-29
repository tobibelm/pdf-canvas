package de.belm.pdfcanvas

import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.random.Random

/** Zufällige Bedienfolgen mit dem Stift: kein Absturz, Rückgängig führt genau zurück, Sichern verliert nichts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppStressTest {
    private var t = 1000L
    private fun touch(v: DocumentView, action: Int, x: Float, y: Float) {
        t += 12
        val p = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val c = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.01f })
        val e = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis() + t, action, 1, p, c, 0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_STYLUS, 0)
        v.onTouchEvent(e); e.recycle()
    }
    /** (vergebene Seitennummern bleiben auch nach „Rückgängig“ vergeben) */
    private fun norm(d: DocState) = d.snapshot().apply { seen.clear() }.toJsonText(1L).replace(Regex("\"lastId\":\\d+,"), "")

    @Test fun zufaelligeBedienung() {
        val ctx = RuntimeEnvironment.getApplication()
        var strokes = 0
        for (seed in 1..60) {
            val r = Random(seed); val log = ArrayList<String>()
            val v = DocumentView(ctx, null); v.cfg = ToolConfig(ctx.getSharedPreferences("st$seed", Context.MODE_PRIVATE))
            val d = DocState("d".repeat(64), 1); d.layout.clear(); for (i in 0..2) d.layout.add(PageRef(i, -1, 0, 595f, 842f))
            v.doc = d; v.refs = d.layout.toList(); v.relayout(); v.layout(0, 0, 1600, 2200)
            val start = norm(d); var clip: DocumentView.Clip? = null
            try {
                repeat(120) {
                    val x = r.nextInt(100, 1500).toFloat(); val y = r.nextInt(100, 2100).toFloat()
                    when (r.nextInt(24)) {
                        in 0..10 -> {
                            v.tool = listOf(Tool.PEN, Tool.PEN, Tool.MARKER, Tool.ERASER, Tool.LASSO, Tool.SHAPE, Tool.TAPE)[r.nextInt(7)]; log.add("${v.tool}")
                            touch(v, MotionEvent.ACTION_DOWN, x, y)
                            repeat(r.nextInt(8)) { touch(v, MotionEvent.ACTION_MOVE, x + r.nextInt(-200, 200), y + r.nextInt(-200, 200)) }
                            when (r.nextInt(12)) { 0 -> { log.add("undo beim Zeichnen"); v.undo() }; 1 -> { log.add("Seite weg beim Zeichnen"); v.deletePage(r.nextInt(d.layout.size)) }; 2 -> { log.add("drehen beim Zeichnen"); v.rotatePage(r.nextInt(d.layout.size)) } }
                            touch(v, if (r.nextInt(10) == 0) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, x + r.nextInt(-200, 200), y + r.nextInt(-200, 200))
                        }
                        11 -> { log.add("undo"); v.undo() }
                        12 -> { log.add("redo"); v.redo() }
                        13 -> { log.add("Text"); v.addTextCentered(TextBox(0f, 0f, 12f, 0xFF000000.toInt(), "x = ${r.nextInt(99)}")) }
                        14 -> { log.add("drehen"); v.rotatePage(r.nextInt(d.layout.size)) }
                        15 -> { log.add("neue Seite"); v.insertBlank(r.nextInt(d.layout.size), Paper.DEFAULT) }
                        16 -> { log.add("Seite weg"); v.deletePage(r.nextInt(d.layout.size)) }
                        17 -> { log.add("verschieben"); v.movePage(r.nextInt(d.layout.size), r.nextInt(d.layout.size)) }
                        18 -> { log.add("Rand"); v.cycleMargin() }
                        20 -> { log.add("ausschneiden"); v.cutSelection()?.let { clip = it } }
                        21 -> { log.add("einfügen"); (v.copySelection() ?: clip)?.let { clip = it; v.pasteClip(it, x, y) } }
                        22 -> { log.add("doppeln"); v.duplicateSelection() }
                        23 -> { log.add("umfärben"); v.recolorSelection(0xFF00AA00.toInt()) }
                        else -> { log.add("leeren"); v.clearCurrentPage() }
                    }
                    shadowOf(android.os.Looper.getMainLooper()).idle()
                    assertEquals(d.layout.map { it.id }, v.refs.map { it.id })
                }
                strokes += d.allPages().sumOf { it.strokes.size }
                v.endGesture(); while (v.history.canRedo) v.redo()
                val end = norm(d)
                assertEquals("Sichern und Laden", end, norm(DocState.fromJson(JSONObject(end), 1)))
                while (v.history.canUndo) v.undo()
                assertEquals("alles rückgängig", start, norm(d))
                while (v.history.canRedo) v.redo()
                assertEquals("alles wiederholt", end, norm(d))
            } catch (e: Throwable) { throw AssertionError("Lauf $seed: ${e.message?.take(400)}\n${log.takeLast(12)}", e) }
        }
        assertTrue("es wurde gar nicht gezeichnet", strokes > 30)
    }

    /** Quer stehender Text (gedrehte Seite): eine Zeile ergibt ein Rechteck, nicht eins je Zeichen. */
    @Test fun querStehendeZeileIstEinRechteck() {
        val v = DocumentView(RuntimeEnvironment.getApplication(), null)
        val down = "Hallo".mapIndexed { i, c -> CharBox(100f, 50f + 7 * i, 112f, 57f + 7 * i, c) }
        assertEquals(listOf(100f, 50f, 112f, 85f), v.hiliteRects(0, 4, down).toList())
        val up = "Hallo".mapIndexed { i, c -> CharBox(100f, 78f - 7 * i, 112f, 85f - 7 * i, c) }
        assertEquals(listOf(100f, 50f, 112f, 85f), v.hiliteRects(0, 4, up).toList())
        // gelesen und kopiert wird „Hallo“, nicht „H a l l o“, und Antippen nimmt das ganze Wort
        for (c in listOf(down, up)) { assertEquals("Hallo", textOf(c, 0, 4)); assertEquals(0..4, wordRange(c, IntArray(5) { -1 }, 2)) }
        // einzelne Zeichen untereinander sind keine quer stehende Zeile
        val column = "123".mapIndexed { i, c -> CharBox(10f, 10f + 14 * i, 17f, 24f + 14 * i, c) }
        assertEquals("1 2 3", textOf(column, 0, 2)); assertEquals(1..1, wordRange(column, IntArray(3) { 0 }, 1)); assertEquals(12, v.hiliteRects(0, 2, column).size)
        // zwei Zellen einer Tabellenzeile
        val cells = "ab".mapIndexed { i, c -> CharBox(10f + 60 * i, 10f, 17f + 60 * i, 24f, c) }
        assertEquals("a b", textOf(cells, 0, 1))
        // zwei normale Zeilen bleiben zwei
        val two = "ab".mapIndexed { i, c -> CharBox(10f + 7 * i, 10f, 17f + 7 * i, 22f, c) } + "cd".mapIndexed { i, c -> CharBox(10f + 7 * i, 30f, 17f + 7 * i, 42f, c) }
        assertEquals(8, v.hiliteRects(0, 3, two).size)
    }
}
