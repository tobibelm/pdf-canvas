package android.database

/** Am PC liefert die Abfrage nie etwas (Namen kommen aus dem Dateipfad). */
interface Cursor : java.io.Closeable {
    fun moveToFirst(): Boolean
    fun getString(i: Int): String?
    fun getLong(i: Int): Long
}
