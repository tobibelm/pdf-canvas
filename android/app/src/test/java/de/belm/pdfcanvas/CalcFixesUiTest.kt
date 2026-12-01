package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Rechner-Panel (Ans bei DEG/RAD, Ans nach Neustart) und Formel-Aufbau aus Strichen (Bruch in Klammern, „T“). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CalcFixesUiTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun press(p: CalcPanel, k: String) {
        val m = CalcPanel::class.java.getDeclaredMethod("press", String::class.java).apply { isAccessible = true }
        // DEG/RAD baut danach die Tasten neu (ohne build() nicht möglich): die Rechnung ist da schon geschehen
        runCatching { m.invoke(p, k) }
    }

    // 13: DEG/RAD rechnet „ans×2“ neu mit dem alten Ans, nicht mit dem neuen
    @Test fun drgRechnetMitAltemAns() {
        val calc = EtCalc()
        val p = CalcPanel(ctx, calc, {}, {})
        p.preset("7"); press(p, "#=")
        press(p, "×"); press(p, "2"); press(p, "#=")
        assertEquals(14.0, calc.ans!!.re, 0.0)
        press(p, "#DRG"); assertEquals(14.0, calc.ans!!.re, 0.0)
        press(p, "#DRG"); assertEquals(14.0, calc.ans!!.re, 0.0)
    }

    // 14: Ans (und Variablen) überleben den Neustart genau – auch bei Ergebnissen < 0,01, die als „5 × 10⁻³“ im Verlauf stehen
    @Test fun zweimalAcLeertDasDisplay() {
        val ctx = RuntimeEnvironment.getApplication()
        val calc = EtCalc()
        val p = CalcPanel(ctx, calc, {}, {})
        p.preset("7"); press(p, "#="); press(p, "#="); 
        val sp = ctx.getSharedPreferences("calc", android.content.Context.MODE_PRIVATE)
        press(p, "#AC")   // einmal: nur die Eingabe, Verlauf und Ans bleiben
        assertTrue(calc.ans != null)
        press(p, "#AC")   // zweimal hintereinander: alles weg
        assertEquals(null, calc.ans)
        assertEquals("[]", sp.getString("hist", "[]"))
        assertEquals(null, sp.getString("ans", null))
    }

    @Test fun ansUeberlebtNeustart() {
        val calc = EtCalc()
        val p = CalcPanel(ctx, calc, {}, {})
        p.preset("R1=0,001×5"); press(p, "#=")
        val fresh = EtCalc()
        CalcPanel(ctx, fresh, {}, {})
        assertNotNull(fresh.ans)
        assertEquals(0.005, fresh.ans!!.re, 1e-15)
        assertEquals(0.005, fresh.vars["R1"]!!.re, 1e-15)
    }

    private fun line(vararg p: Float): Stroke {
        val pts = FloatArray(p.size / 2 * 3)
        for (i in 0 until p.size / 2) { pts[i * 3] = p[i * 2]; pts[i * 3 + 1] = p[i * 2 + 1]; pts[i * 3 + 2] = 1f }
        return Stroke(Tool.PEN, 0xFF000000.toInt(), pts, p.size / 2)
    }
    private fun bar(x0: Float, x1: Float, y: Float) = line(x0, y, (x0 + x1) / 2, y + 0.5f, x1, y)
    private fun blob(x: Float, y: Float, s: Float = 16f) = line(x, y, x + s / 2, y + s / 2, x, y + s)

    private fun calcOf(plan: List<MathLayout.Node>, vararg texts: String): String {
        var out: MathLayout.Out? = null
        val q = ArrayDeque(texts.toList())
        MathLayout.eval(plan, { _, cb -> cb(q.removeFirst()) }) { out = it }
        return out!!.calc
    }

    // 2: handgeschriebener Bruch neben anderen Zeichen steht in Klammern (der Rechner bindet „2C“ stärker als „/“)
    @Test fun bruchInKlammern() {
        val plan = MathLayout.parse(listOf(blob(50f, 80f), blob(110f, 60f), bar(90f, 150f, 95f), blob(110f, 110f), blob(200f, 80f)))
        assertEquals(3, plan.size)
        val calc = calcOf(plan, "2", "1", "3", "C")
        assertEquals("2(1/3)C", calc)
        val c = EtCalc(); c.vars["C"] = Cx(3.0)
        assertEquals(2.0, c.eval(calc).second.re, 1e-12)   // vorher „21/3C“ = 21/(3·3)
        // 1/2 vor C: (1/2)·C, nicht 1/(2C)
        val plan2 = MathLayout.parse(listOf(blob(110f, 60f), bar(90f, 150f, 95f), blob(110f, 110f), blob(200f, 80f)))
        assertEquals(1.5, EtCalc().apply { vars["C"] = Cx(3.0) }.eval(calcOf(plan2, "1", "2", "C")).second.re, 1e-12)
    }

    // 24: Querbalken eines „T“ mit Schaft darunter und Zeichen in der Zeile darüber ist kein Bruch
    @Test fun tQuerbalkenIstKeinBruch() {
        val plan = MathLayout.parse(listOf(blob(110f, 60f), bar(90f, 150f, 95f), line(120f, 95f, 120f, 125f)))
        assertTrue(plan.none { it is MathLayout.Frac })
    }
}
