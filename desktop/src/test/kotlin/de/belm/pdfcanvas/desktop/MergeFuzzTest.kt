package de.belm.pdfcanvas.desktop

import de.belm.pdfcanvas.DocState
import de.belm.pdfcanvas.NoteMerge
import de.belm.pdfcanvas.PageRef
import de.belm.pdfcanvas.Stroke
import de.belm.pdfcanvas.Tool
import de.belm.pdfcanvas.turn
import org.json.JSONObject
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Zwei Geräte ändern zufällig dieselben Notizen: nichts Neues geht verloren, nichts liegt auf der falschen Seite. */
class MergeFuzzTest {
    private val sha = "a".repeat(64)
    private val pdf = java.io.File.createTempFile("merge", ".pdf").apply { deleteOnExit(); org.apache.pdfbox.pdmodel.PDDocument().use { d -> repeat(4) { d.addPage(org.apache.pdfbox.pdmodel.PDPage(org.apache.pdfbox.pdmodel.common.PDRectangle(500f, 700f))) }; d.save(this) } }
    /** Wo der Strich (Farbe = Nummer) auf der ungedrehten Seite 500 × 700 liegt, und dieselbe Stelle auf der um [rot] gedrehten. */
    private fun spot(n: Int, rot: Int): Pair<Float, Float> { val x = 10f + n * 7 % 450; val y = 20f + n * 13 % 650; return when (rot) { 90 -> 700 - y to x; 180 -> 500 - x to 700 - y; 270 -> y to 500 - x; else -> x to y } }
    private fun line(n: Float, rot: Int) = Stroke(Tool.PEN, 0xFF000000.toInt() or n.toInt()).apply { val (x, y) = spot(n.toInt(), rot); add(x, y, 1f); add(x + 1f, y, 1f) }
    private fun json(d: DocState) = d.toJsonText(1L)
    private fun read(j: String) = DocState.fromJson(JSONObject(j), 4)
    private fun xs(d: DocState) = d.layout.flatMap { r -> d.peek(r.id)?.strokes.orEmpty().map { it.color and 0xFFFFFF } }
    private var next = 1f

    private fun change(d: DocState, r: Random, log: MutableList<String>) {
        val p = r.nextInt(d.layout.size); val ref = d.layout[p]; val pg = d.page(ref.id)
        when (r.nextInt(9)) {
            0, 1, 2 -> { log.add("Strich auf ${ref.id}"); pg.strokes.add(line(next++, ref.rot)) }
            3 -> if (pg.strokes.isNotEmpty()) { log.add("weg auf ${ref.id}"); pg.strokes.removeAt(r.nextInt(pg.strokes.size)) }
            4 -> { log.add("neue Seite nach $p"); d.layout.add(p + 1, PageRef(d.nextId(), -1, 0, 500f, 700f)) }
            5 -> if (d.layout.size > 1) { log.add("Seite ${ref.id} weg"); d.layout.removeAt(p) }
            6 -> { val t = r.nextInt(d.layout.size); log.add("Seite ${ref.id} nach $t"); d.layout.add(t, d.layout.removeAt(p)) }
            7 -> if (!ref.blank) { log.add("Seite ${ref.id} drehen"); val n = ref.rotated(90); d.layout[p] = n; if (ref.rot % 180 == 0) pg.turn(500f, 700f) else pg.turn(700f, 500f) }
            8 -> { log.add("Lesezeichen ${ref.id}"); d.bookmarks[ref.id] = "L${next++}" }
        }
    }

    @Test fun nothingNewIsLost() {
        val fails = LinkedHashMap<String, Pair<Int, String>>()
        for (seed in 1..8000) {
            val r = Random(seed); next = 1f; val log = ArrayList<String>()
            val b = DocState(sha, 4); repeat(4) { change(b, r, log) }
            val base = json(b); val l = read(base); val m = read(base)
            log.add("| hier:"); repeat(r.nextInt(4)) { change(l, r, log) }
            log.add("| dort:"); repeat(r.nextInt(4)) { change(m, r, log) }
            val withBase = r.nextInt(5) > 0
            val out = read(NoteMerge.merge(if (withBase) base else null, json(l), json(m), 2L, pdf))
            fun check(what: String, ok: Boolean, info: () -> String = { "" }) { if (!ok && what !in fails) fails[what] = seed to "Basis=$withBase ${info()}\n   $log" }
            val bx = xs(b).toSet(); val got = xs(out)
            for ((who, d) in listOf("hier" to l, "dort" to m)) { val lost = xs(d).filter { it !in bx && it !in got }; check("neuer Strich von $who verloren", lost.isEmpty()) { "$lost" } }
            check("gemeinsamer Strich verloren", xs(l).filter { it in xs(m) }.all { it in got })
            // (eingefügte Seiten ohne gemeinsamen Stand: lieber zweimal als verloren)
            val once = out.layout.filter { withBase || it.src >= 0 }.flatMap { p -> out.peek(p.id)?.strokes.orEmpty().map { it.color and 0xFFFFFF } }
            check("Strich doppelt", once.toSet().size == once.size) { "$once" }
            check("falsch gedreht", out.layout.all { ref -> out.peek(ref.id)?.strokes.orEmpty().all { s -> val (x, y) = spot(s.color and 0xFFFFFF, ref.rot); kotlin.math.abs(s.x(0) - x) < 0.1f && kotlin.math.abs(s.y(0) - y) < 0.1f } }) { out.layout.map { "${it.id}/${it.rot}" }.toString() }
            check("Seite doppelt", out.layout.map { it.id }.toSet().size == out.layout.size)
            if (withBase) {
                // geändert hat nur eine Seite: ihr Stand gilt ganz
                if (json(l) == base) check("nur dort geändert", json(out) == json(m)) { "\n   ${json(out)}\n   ${json(m)}" }
                if (json(m) == base) check("nur hier geändert", json(out) == json(l)) { "\n   ${json(out)}\n   ${json(l)}" }
                if (l.layout == b.layout) { val keep = m.layout.map { it.id }; check("Reihenfolge von dort", out.layout.map { it.id }.filter { it in keep } == keep) { "${out.layout.map { it.id }} statt $keep" } }
                if (m.layout == b.layout) { val keep = l.layout.map { it.id }; check("Reihenfolge von hier", out.layout.map { it.id }.filter { it in keep } == keep) { "${out.layout.map { it.id }} statt $keep" } }
                val bothGone = b.layout.map { it.id }.filter { i -> l.layout.none { it.id == i } && m.layout.none { it.id == i } }
                check("gelöschte Seite wieder da", out.layout.none { it.id in bothGone && it.src >= 0 })
                // einzeln gelöscht (die Seite gibt es dort noch) – auch wenn das andere Gerät die Seite gedreht hat
                for ((who, d) in listOf("hier" to l, "dort" to m)) {
                    val gone = b.layout.filter { p -> d.layout.any { it.id == p.id } }.flatMap { p -> b.peek(p.id)?.strokes.orEmpty().map { it.color and 0xFFFFFF } }.filter { it !in xs(d) }
                    check("$who gelöschter Strich wieder da", gone.none { it in got }) { "$gone in $got" }
                }
            }
        }
        assertTrue(fails.isEmpty(), fails.entries.joinToString("\n") { "${it.key}: Lauf ${it.value.first} ${it.value.second}" })
    }

    private fun at(x: Float) = Stroke(Tool.PEN, 0xFF000000.toInt() or next++.toInt()).apply { add(x, 100f, 1f); add(x + 1f, 100f, 1f) }
    private fun merged(b: DocState?, l: DocState, r: DocState) = read(NoteMerge.merge(b?.let(::json), json(l), json(r), 2L, pdf))
    private fun doc(f: (DocState) -> Unit) = DocState(sha, 4).also(f)

    /** Ein Gerät schreibt in den Rand, das andere hat (dort) keinen: der Rand muss mitkommen, sonst liegt die Notiz unsichtbar neben der Seite. */
    @Test fun marginNotesStayVisible() {
        fun DocState.margin(v: Float) { page(0).marginPt = v }
        val inMargin = at(550f); val inPage = at(50f)
        // noch nichts auf der Seite: hier ein Strich, dort Rand + Notiz darin
        merged(DocState(sha, 4), doc { it.page(0).strokes.add(inPage) }, doc { it.margin(120f); it.page(0).strokes.add(inMargin) }).page(0).let {
            assertEquals(120f, it.marginPt); assertEquals(2, it.strokes.size)
        }
        // gemeinsamer Rand; einer fährt ihn ein, der andere schreibt hinein – in beide Richtungen
        val base = doc { it.margin(120f) }
        val none = doc { it.page(0).strokes.add(inPage) }; val wrote = doc { it.margin(120f); it.page(0).strokes.add(inMargin) }
        assertEquals(120f, merged(base, none, wrote).page(0).marginPt)
        assertEquals(120f, merged(base, wrote, none).page(0).marginPt)
        // steht nichts darin, bleibt er eingefahren
        assertEquals(0f, merged(base, none, doc { it.margin(120f); it.page(0).strokes.add(at(80f)) }).page(0).marginPt)
        // links genauso
        assertEquals(90f, merged(null, doc { it.page(0).strokes.add(inPage) }, doc { it.page(0).marginL = 90f; it.page(0).strokes.add(at(-40f)) }).page(0).marginL)
    }

    /** Eine gelöschte eingefügte Seite gibt ihre Nummer nicht her: sonst hinge ihr Lesezeichen an der nächsten neuen Seite, und was das andere Gerät noch auf sie schreibt, landete dort. */
    @Test fun deletedPageNumberIsNotReused() {
        val base = doc { it.layout.add(PageRef(it.nextId(), -1, 0, 500f, 700f)); it.bookmarks[4] = "alt"; it.page(4).strokes.add(at(10f)) }
        val l = read(json(base)); l.removePage(4)
        val again = read(json(read(json(l))))
        val id = again.nextId(); again.layout.add(PageRef(id, -1, 0, 500f, 700f)); val mine = at(20f); again.page(id).strokes.add(mine)
        assertTrue(id != 4, "Nummer wiederverwendet"); assertEquals(null, again.bookmarks[id])
        val r = read(json(base)); val theirs = at(30f); r.page(4).strokes.add(theirs)
        val out = merged(base, again, r)
        assertEquals(listOf(mine.color), out.page(id).strokes.map { it.color })
        assertTrue(out.layout.any { it.id == 4 } && out.page(4).strokes.any { it.color == theirs.color }, "die weiterbeschriebene Seite bleibt")
        // auch nach dem Zusammenführen bleibt die Nummer vergeben
        val both = merged(base, l, read(json(base)))
        assertTrue(both.layout.none { it.id == 4 }); assertTrue(both.nextId() > 4)
    }
}
