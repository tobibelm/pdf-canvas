package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class GraphTest {
    private val m = GraphMath(emptyMap(), deg = false)
    private fun pts(vararg f: String, x0: Double = -10.0, x1: Double = 10.0, roots: Boolean = true, ext: Boolean = true, infl: Boolean = false, cross: Boolean = true) =
        m.points(f.mapIndexed { i, t -> GraphFn(t, i) }, x0, x1, 12.0, roots, ext, infl, cross)

    @Test fun auswerten() {
        assertEquals(4.0, m.f("x^2", 2.0)!!, 1e-12)
        assertEquals(6.0, m.f("2x+2", 2.0)!!, 1e-12)
        assertEquals(1.0, m.f("sin(x)", PI / 2)!!, 1e-12)
        assertEquals(9.0, m.f("f(x) = x^2", 3.0)!!, 1e-12) // „f(x) =“ davor ist erlaubt
        assertEquals(null, m.f("√(x)", -1.0)) // komplex → nicht gezeichnet
        assertEquals(null, m.f("1/x", 0.0))
    }

    @Test fun nullstellen() {
        val r = pts("x^2 − 4", ext = false, cross = false).filter { it.kind == GraphPoint.ROOT }.map { it.x }
        assertEquals(2, r.size); assertEquals(-2.0, r[0], 1e-9); assertEquals(2.0, r[1], 1e-9)
        val s = pts("sin(x)", ext = false, cross = false).map { it.x }
        assertEquals(listOf(-3 * PI, -2 * PI, -PI, 0.0, PI, 2 * PI, 3 * PI).size, s.size)
        for ((a, b) in s.zip(listOf(-3 * PI, -2 * PI, -PI, 0.0, PI, 2 * PI, 3 * PI))) assertEquals(b, a, 1e-9)
        // Polstellen sind keine Nullstellen
        assertTrue(pts("1/x", ext = false, cross = false).isEmpty())
        assertTrue(pts("tan(x)", ext = false, cross = false).all { kotlin.math.abs(kotlin.math.sin(it.x)) < 1e-6 })
    }

    @Test fun extrema() {
        val e = pts("x^2 − 4", roots = false, cross = false)
        assertEquals(1, e.size); assertEquals(GraphPoint.MIN, e[0].kind); assertEquals(0.0, e[0].x, 1e-6); assertEquals(-4.0, e[0].y, 1e-9)
        val s = pts("sin(x)", x0 = 0.0, x1 = 2 * PI, roots = false, cross = false)
        assertEquals(2, s.size)
        assertEquals(PI / 2, s[0].x, 1e-6); assertEquals(GraphPoint.MAX, s[0].kind)
        assertEquals(3 * PI / 2, s[1].x, 1e-6); assertEquals(GraphPoint.MIN, s[1].kind)
        assertTrue(pts("1/x", roots = false, cross = false).isEmpty()) // kein Extremum an der Polstelle
    }

    @Test fun wendepunkte() {
        val w = pts("x^3", roots = false, ext = false, infl = true, cross = false)
        assertEquals(1, w.size); assertEquals(0.0, w[0].x, 1e-4)
        assertTrue(pts("x^2", roots = false, ext = false, infl = true, cross = false).isEmpty())
    }

    @Test fun schnittpunkte() {
        val c = pts("x", "x^2", roots = false, ext = false).filter { it.kind == GraphPoint.CROSS }.map { it.x }
        assertEquals(2, c.size); assertEquals(0.0, c[0], 1e-9); assertEquals(1.0, c[1], 1e-9)
        val p = pts("sin(x)", "0,5", x0 = 0.0, x1 = PI, roots = false, ext = false).filter { it.kind == GraphPoint.CROSS }.map { it.x }
        assertEquals(PI / 6, p[0], 1e-9); assertEquals(5 * PI / 6, p[1], 1e-9)
    }

    @Test fun achsenSchritte() {
        assertEquals(2.0, GraphMath.niceStep(20.0, 8), 1e-12)
        assertEquals(0.5, GraphMath.niceStep(3.0, 6), 1e-12)
        assertEquals("1,571", GraphMath.short(PI / 2))
        assertEquals("−2", GraphMath.short(-2.0000000001))
    }
}
