package de.belm.pdfcanvas

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** „Text erkennen“ gehört jedem Textmarker selbst – auch bei gleicher Farbe; der alte gemeinsame Schalter ist der Startwert. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MarkerSmartTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("mk", Context.MODE_PRIVATE)

    @Test fun jederMarkerEigen() {
        prefs.edit().clear().apply()
        val a = ToolConfig(prefs).apply { load() }
        a.markers[1].color = a.markers[0].color
        a.markers[1].smart = false
        a.markers[1].widthMm = 9f
        a.save(); a.flush()
        val b = ToolConfig(prefs).apply { load() }
        assertEquals(true, b.markers[0].smart)
        assertEquals(false, b.markers[1].smart)
        assertEquals(9f, b.markers[1].widthMm, 0f)
        assertEquals(5f, b.markers[0].widthMm, 0f)
    }

    @Test fun alterSchalterAlsStartwert() {
        prefs.edit().clear().putBoolean("smartMarker", false).putInt("markerCount", 2).apply()
        val c = ToolConfig(prefs).apply { load() }
        assertEquals(false, c.markers[0].smart)
        assertEquals(false, c.markers[1].smart)
    }
}
