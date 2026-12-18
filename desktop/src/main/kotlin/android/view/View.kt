package android.view

/** Nur damit L.tree übersetzt: am PC gibt es keine Android-Views. */
open class View
open class ViewGroup : View() {
    val childCount get() = 0
    fun getChildAt(@Suppress("UNUSED_PARAMETER") i: Int): View = throw IndexOutOfBoundsException()
}
