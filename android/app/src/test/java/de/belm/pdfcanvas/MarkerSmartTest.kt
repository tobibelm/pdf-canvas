package de.belm.pdfcanvas

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Smart-Marker: eigenes Werkzeug mit eigenem Stil; Leiste im Ein-Knopf-Modus: je Gruppe eine Kachel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MarkerSmartTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("mk", Context.MODE_PRIVATE)

    @Test fun smartStilEigenUndGespeichert() {
        prefs.edit().clear().apply()
        val a = ToolConfig(prefs).apply { load() }
        a.smart.color = 0xFF9BEA7A.toInt(); a.smart.widthMm = 8f
        a.markers[0].widthMm = 3f
        a.save(); a.flush()
        val b = ToolConfig(prefs).apply { load() }
        assertEquals(0xFF9BEA7A.toInt(), b.smart.color)
        assertEquals(8f, b.smart.widthMm, 0f)
        assertEquals(3f, b.markers[0].widthMm, 0f)
        // die Zeichenfläche liest den Stil des gewählten Werkzeugs
        b.smarting = true
        assertEquals(b.smart, b.marker)
        b.smarting = false
        assertEquals(b.markers[b.activeMarker], b.marker)
    }

    @Test fun gruppenKachelnHinUndZurueck() {
        val orig = listOf("pen:0", "pen:1", "marker:0", "smart", "hilite:0", "eraser", "pen:2")
        val grouped = groupSlots(orig)
        assertEquals(listOf("pen", "marker", "smart", "hilite", "eraser"), grouped)
        // Stifte ans Ende verschoben, Markieren entfernt: Stifte bleiben alle (in ihrer Reihenfolge), Markieren fällt weg
        val moved = listOf("marker", "smart", "eraser", "pen")
        assertEquals(listOf("marker:0", "smart", "eraser", "pen:0", "pen:1", "pen:2"), expandSlots(moved, orig))
        // neue Gruppe aus dem Katalog: eine neue Vorlage
        assertEquals(listOf("underline:new"), expandSlots(listOf("underline"), orig))
    }
}
