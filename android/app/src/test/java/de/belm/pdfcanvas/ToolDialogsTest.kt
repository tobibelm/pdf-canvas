package de.belm.pdfcanvas

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** Dialoge der PDF-Werkzeuge in der App: was man eingegeben hat, geht weder durch einen Fehler noch durch Danebentippen verloren. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolDialogsTest {
    private val host = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = Store(host)
    private val said = ArrayList<String>()
    private val tools = PdfToolsUi(host, PopupUi(host), store, { it.run() }, { said += it }, {}) { _, f -> f.delete() }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun shown() = ShadowDialog.getShownDialogs().distinct().filter { it.isShowing }
    private fun views() = shown().lastOrNull()?.let { all(it.window!!.decorView) }.orEmpty()
    private fun press(text: String) { val b = views().firstOrNull { it is TextView && it.text.toString() == text } ?: error("kein „$text“ in " + views().filterIsInstance<TextView>().map { it.text }); generateSequence(b) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick(); idle() }
    private fun field() = views().filterIsInstance<EditText>().first()
    private fun pdf(name: String, build: (PDDocument) -> Unit = {}) = File(host.cacheDir, name).also { f -> PDDocument().use { d -> d.addPage(PDPage()); build(d); d.save(f) } }

    /** Gewählte PDFs: Notizen, die nur in PDF Canvas liegen, werden angeboten; eine kaputte Datei wird genannt, der Rest bleibt. */
    @Test fun pickedFilesAskForTheirNotes() {
        val noted = pdf("notiz.pdf") { it.addPage(PDPage()) }; val plain = pdf("leer.pdf") { repeat(3) { _ -> it.addPage(PDPage()) } }; val broken = File(host.cacheDir, "kaputt.pdf").apply { writeText("kaputt") }
        val sha = store.importFile(noted); val doc = store.loadInk(sha, 2)
        doc.page(doc.layout[0].id).strokes.add(Stroke(Tool.PEN, 0xFFFF0000.toInt()).apply { for (i in 0..30) add(100f + 8 * i, 300f, 5f) }); store.saveInk(doc.toJson().toString(), sha)
        fun ink(f: File) = PDDocument.load(f).use { d -> d.getPage(0).contents?.use { it.readBytes().size } ?: 0 }
        // unter Windows ist der „Dateiname“ einer file-Adresse im Test der ganze Pfad
        fun short(s: String) = s.substringAfterLast('\\')
        for (choice in listOf("Mitnehmen", "Nur die Datei", null)) {
            said.clear(); var got: List<PdfToolsUi.Picked>? = null
            tools.pick(listOf(noted, broken, plain).map(android.net.Uri::fromFile)) { got = it }; idle()
            assertTrue(said.toString(), short(said.single()).startsWith("kaputt“: ")); assertTrue(views().filterIsInstance<TextView>().any { it.text.endsWith("notiz") })
            if (choice == null) { shown().single().cancel(); idle(); assertEquals(null, got); assertEquals(0, host.cacheDir.listFiles()!!.count { it.name.startsWith("pick") }); continue }
            press(choice); assertEquals(listOf("notiz" to 2, "leer" to 4), got!!.map { short(it.name) to it.pages })
            assertEquals(choice, choice == "Mitnehmen", ink(got!![0].file) > 0); assertEquals(0, ink(got!![1].file)); got!!.forEach { it.file.delete() }
        }
        assertEquals(0, ink(noted))
    }

    /** Falsches Passwort: der Dialog bleibt mit der Eingabe offen, die Datei ist noch da; mit dem richtigen klappt es dann. */
    @Test fun inputsSurviveAnError() {
        val f = pdf("zu.pdf") { it.protect(StandardProtectionPolicy("besitzer", "geheim", AccessPermission())) }
        tools.run(PdfTool.UNLOCK, f, "zu", deleteSrc = true); idle()
        field().setText("gehiem"); press("Entsperren")
        assertEquals(listOf("Falsches Passwort"), said); assertEquals("gehiem", field().text.toString()); assertTrue(f.exists())
        field().setText("geheim"); press("Entsperren")
        assertTrue(said.last(), said.last().startsWith("Fertig")); assertEquals(0, shown().size); assertFalse("Zwischendatei", f.exists())
    }

    /** Ausgefülltes Formular: Danebentippen schließt nicht, Zurück fragt; „Zurück“ bringt das Ausgefüllte wieder. */
    @Test fun filledFormIsNotDroppedSilently() {
        fun form() = pdf("formular.pdf") { d -> d.documentCatalog.acroForm = PDAcroForm(d).also { a -> a.fields.add(PDTextField(a).apply { partialName = "name"; widgets[0].page = d.getPage(0); d.getPage(0).annotations.add(widgets[0]) }) } }
        val f = form(); tools.run(PdfTool.FORMS, f, "formular", deleteSrc = true); idle()
        assertFalse(shadowOf(shown().single()).isCancelableOnTouchOutside); field().setText("Muster")
        shown().single().cancel(); idle()
        press("Zurück"); assertEquals("Muster", field().text.toString()); assertTrue(f.exists())
        shown().single().cancel(); idle(); press("Verwerfen"); assertEquals(0, shown().size); assertFalse(f.exists())
        // nichts eingetragen: einfach zu
        val g = form(); tools.run(PdfTool.FORMS, g, "formular", deleteSrc = true); idle(); shown().single().cancel(); idle(); assertEquals(0, shown().size); assertFalse(g.exists())
    }
}
