package de.belm.pdfcanvas

import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** E-Ink Schwarz-Weiß: Farben als unterscheidbare Grautöne und als Wort. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EinkTest {
    @Test fun grautoeneUnterscheidbarUndGrau() {
        val black = Ui.iconGray(0xFF1A1A1A.toInt()); val blue = Ui.iconGray(0xFF0D33BF.toInt())
        val red = Ui.iconGray(0xFFD32F2F.toInt()); val yellow = Ui.iconGray(0xFFFFE14D.toInt())
        for (g in listOf(black, blue, red, yellow)) assertTrue(Color.red(g) == Color.green(g) && Color.green(g) == Color.blue(g))
        // dunkel → hell, mit sichtbarem Abstand; Gelb bleibt auf hellem Grund sichtbar
        assertTrue(Color.red(blue) - Color.red(black) >= 20)
        assertTrue(Color.red(red) - Color.red(blue) >= 20)
        assertTrue(Color.red(yellow) in 150..190)
    }

    @Test fun farbnamen() {
        assertEquals("Gelb", Ui.colorName(0xFFFFE14D.toInt()))
        assertEquals("Blau", Ui.colorName(0xFF0D33BF.toInt()))
        assertEquals("Rot", Ui.colorName(0xFFD32F2F.toInt()))
        assertEquals("Schwarz", Ui.colorName(0xFF1A1A1A.toInt()))
    }
}
