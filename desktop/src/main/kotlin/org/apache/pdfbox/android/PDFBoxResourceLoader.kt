package org.apache.pdfbox.android

/** pdfbox-android braucht das zum Laden der Schriften; PDFBox am PC nicht. */
object PDFBoxResourceLoader {
    fun init(@Suppress("UNUSED_PARAMETER") ctx: android.content.Context) {}
}
