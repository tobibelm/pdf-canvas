package de.belm.pdfcanvas

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Druck-Kalibrierung: aus der eigenen Schrift gemessen, für alle Stifte übernommen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CalibrationTest {
    @Test fun typischerDruckGibtHalbeBreite() {
        // jemand schreibt leicht: Druck meist zwischen 0,15 und 0,45
        val s = (0 until 400).map { 0.15f + 0.3f * it / 399f }.sorted()
        val (lo, hi, g) = Calibration.fit(s)
        assertEquals(0.165f, lo, 0.01f)
        assertEquals(0.435f, hi, 0.01f)
        val cfg = ToolConfig(RuntimeEnvironment.getApplication().getSharedPreferences("t", Context.MODE_PRIVATE))
        cfg.pLo = lo; cfg.pHi = hi; cfg.gamma = g
        // mittlerer Druck -> halbe Strichbreite, leichtester -> dünn, festester -> voll
        assertEquals(0.5f, cfg.pressureCurve(s[s.size / 2]), 0.02f)
        assertEquals(0f, cfg.pressureCurve(0.1f), 0.001f)
        assertEquals(1f, cfg.pressureCurve(0.5f), 0.001f)
    }

    @Test fun haerteBleibtImRahmen() {
        // fast alles ganz leicht mit wenigen festen Ausreißern: Härte wird begrenzt, nicht absurd
        val s = (List(380) { 0.2f } + List(20) { 0.9f }).sorted()
        val (lo, hi, g) = Calibration.fit(s)
        assertTrue(hi >= lo + 0.05f)
        assertTrue(g in 0.4f..2.5f)
    }
}
