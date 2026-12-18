package de.belm.pdfcanvas

import android.content.Context
import android.net.Uri

/** Verknüpfte Ordner der App sind Android-Freigaben (SAF); am PC sind Ordner einfach Pfade – nichts freizugeben. */
object Folders {
    fun persistIfNeeded(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") uri: Uri, @Suppress("UNUSED_PARAMETER") write: Boolean) {}
    fun release(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") uri: Uri) {}
}
