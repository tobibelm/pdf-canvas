package de.belm.pdfcanvas.desktop

import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDResources
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm
import org.apache.pdfbox.pdmodel.interactive.form.PDComboBox
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField
import java.io.File

/** Kleines Formular zum Testen: zwei Textfelder (eins mehrzeilig) und eine Auswahl. */
object FormPdf {
    fun write(f: File) = PDDocument().use { d ->
        val page = PDPage(PDRectangle.A4); d.addPage(page)
        val form = PDAcroForm(d); d.documentCatalog.acroForm = form
        form.defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
        form.defaultAppearance = "/Helv 12 Tf 0 g"
        fun place(w: org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget, y: Float, h: Float) { w.rectangle = PDRectangle(80f, y, 300f, h); w.page = page; page.annotations.add(w) }
        val name = PDTextField(form).apply { partialName = "name"; alternateFieldName = "Name, Vorname" }
        val text = PDTextField(form).apply { partialName = "begruendung"; alternateFieldName = "Begründung"; isMultiline = true }
        val box = PDComboBox(form).apply { partialName = "studiengang"; alternateFieldName = "Studiengang"; setOptions(listOf("Elektrotechnik", "Informatik", "Maschinenbau")) }
        form.fields.addAll(listOf(name, text, box))
        place(name.widgets[0], 700f, 22f); place(text.widgets[0], 580f, 90f); place(box.widgets[0], 530f, 22f)
        d.save(f)
    }
}
