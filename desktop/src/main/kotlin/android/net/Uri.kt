package android.net

import java.io.File

/** Am PC: eine Adresse als Text; Dateien als file:-Adresse oder einfacher Pfad. */
class Uri private constructor(private val s: String) {
    private val u = runCatching { java.net.URI(s) }.getOrNull()
    val host: String? get() = u?.host
    val scheme: String? get() = u?.scheme
    val lastPathSegment: String? get() = (u?.path ?: s).trimEnd('/').substringAfterLast('/').ifEmpty { null }
    val file: File get() = if (u?.scheme == "file") File(u) else File(s)
    override fun toString() = s
    override fun equals(other: Any?) = other is Uri && other.s == s
    override fun hashCode() = s.hashCode()

    companion object {
        fun parse(s: String) = Uri(s)
        fun fromFile(f: File) = Uri(f.toURI().toString())
    }
}
