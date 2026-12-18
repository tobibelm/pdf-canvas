package android.util

/** Meldungen der mitbenutzten App-Dateien gehen am PC auf stderr. */
object Log {
    fun w(tag: String, msg: String, t: Throwable? = null): Int { System.err.println("$tag: $msg ${t ?: ""}"); if (System.getProperty("pdfcDebug") != null) t?.printStackTrace(); return 0 }
    fun e(tag: String, msg: String, t: Throwable? = null) = w(tag, msg, t)
    fun i(tag: String, msg: String) = 0
    fun d(tag: String, msg: String) = 0
}
