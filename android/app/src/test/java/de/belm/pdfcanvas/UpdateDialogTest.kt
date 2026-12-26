package de.belm.pdfcanvas

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** Update-Fenster: „Installieren“ ist auch auf einem kleinen Handy ohne Rollen zu sehen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UpdateDialogTest {
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    @Test fun installNeedsNoScrolling() {
        val host = Robolectric.buildActivity(android.app.Activity::class.java).setup().get(); val lib = Robolectric.buildActivity(LibraryActivity::class.java).get()
        LibraryActivity::class.java.getDeclaredField("ui").apply { isAccessible = true }.set(lib, PopupUi(host))
        val notes = "## PDF Canvas 9.0.0\n\n**Bitte zuerst lesen:** Dieser Absatz ist so lang wie der längste in einem echten Release. ".padEnd(560, 'x') + "\n\n**Neu**\n" +
            (1..30).joinToString("\n") { "- App: Punkt $it ist ein ganz gewöhnlicher Satz über eine Änderung" }
        LibraryActivity::class.java.getDeclaredMethod("offerUpdate", Releases.Release::class.java).apply { isAccessible = true }
            .invoke(lib, Releases.Release("9.0.0", notes, "https://example.org/x.apk", 25_000_000, "https://example.org"))
        shadowOf(Looper.getMainLooper()).idle()
        val scroll = all(ShadowDialog.getLatestDialog().window!!.decorView).filterIsInstance<ScrollView>()
            .single { s -> all(s).any { it is TextView && it.text.startsWith("Installieren") } }
        val inside = scroll.getChildAt(0)
        // (Robolectric ordnet Dialoge nicht an: selbst messen, so breit wie das Panel und höchstens so hoch wie der Bildschirm)
        scroll.measure(View.MeasureSpec.makeMeasureSpec(inside.layoutParams.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(host.resources.displayMetrics.heightPixels, View.MeasureSpec.AT_MOST))
        assertTrue("Inhalt ${inside.measuredHeight} > Fenster ${scroll.measuredHeight}", scroll.measuredHeight > 0 && inside.measuredHeight <= scroll.measuredHeight)
    }
}
