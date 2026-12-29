package de.belm.pdfcanvas

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.zip.CRC32
import kotlin.concurrent.thread

/** Kleiner WebDAV-Server für die Tests von App und PC: Dateien unter [root], ETag aus Inhalt und Zeit, If-Match und If-None-Match wie bei Nextcloud. */
class Dav(val root: File) {
    /** Anfragen (Methode, Pfad), nach denen die Verbindung abbricht: ausgeführt sind sie, nur die Antwort kommt nie an. (Darf auch warten.) */
    @Volatile var cut: (String, String) -> Boolean = { _, _ -> false }
    private val open = java.util.concurrent.atomic.AtomicInteger()
    /** Gerade eine Anfrage in Arbeit? */
    val busy get() = open.get() > 0
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${server.localPort}"
    init {
        thread(isDaemon = true) { while (true) { val c = try { server.accept() } catch (_: IOException) { break }; thread(isDaemon = true) { open.incrementAndGet(); try { runCatching { c.use(::handle) } } finally { open.decrementAndGet() } } } }
    }
    fun stop() = server.close()

    private fun local(path: String) = File(root, path.replace(Regex("^/remote\\.php/(dav/files/[^/]+|webdav)"), "").trim('/'))
    private fun tag(f: File) = CRC32().apply { update(f.readBytes()) }.value.toString(16) + "-" + f.lastModified().toString(16)

    private fun handle(c: Socket) {
        val input = c.getInputStream().buffered()
        fun line() = ByteArrayOutputStream().also { b -> while (true) { val x = input.read(); if (x < 0 || x == 10) break; if (x != 13) b.write(x) } }.toString("UTF-8")
        val (method, target) = line().split(' ')
        val head = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val body = ByteArray(head["content-length"]?.toInt() ?: 0); var n = 0
        while (n < body.size) n += input.read(body, n, body.size - n).also { check(it > 0) }

        val f = local(URI(target).path); var out = ByteArray(0)
        val old = if (f.isFile) tag(f) else null
        val want = head["if-match"]?.trim('"')
        val code = when (method) {
            "GET" -> if (old == null) 404 else { out = f.readBytes(); 200 }
            "PUT" -> if (want != null && want != old || old != null && head["if-none-match"] == "*") 412
                else if (!f.parentFile!!.isDirectory) 409 else { f.writeBytes(body); if (old == null) 201 else 204 }
            "DELETE" -> if (!f.exists()) 404 else if (want != null && want != old) 412 else { f.deleteRecursively(); 204 }
            "MKCOL" -> if (f.exists()) 405 else if (f.mkdir()) 201 else 409
            "MOVE" -> local(URI(head["destination"]!!).path).let { to -> if (!f.exists()) 404 else if (to.exists()) 412 else if (f.renameTo(to)) 201 else 409 }
            "PROPFIND" -> if (!f.exists()) 404 else {
                val all = listOf(f) + if (head["depth"] == "1") f.listFiles().orEmpty().toList() else emptyList()
                out = all.joinToString("", "<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\">", "</d:multistatus>") { e ->
                    val href = target.trimEnd('/') + if (e === f) "" else "/" + java.net.URLEncoder.encode(e.name, "UTF-8").replace("+", "%20")
                    "<d:response><d:href>$href</d:href><d:propstat><d:prop>" + (if (e.isFile) "<d:getetag>\"${tag(e)}\"</d:getetag><d:getcontentlength>${e.length()}</d:getcontentlength><d:resourcetype/>"
                        else "<d:resourcetype><d:collection/></d:resourcetype>") + "</d:prop></d:propstat></d:response>"
                }.toByteArray(); 207
            }
            else -> 405
        }
        if (cut(method, "/" + f.relativeTo(root).path.replace('\\', '/'))) return
        val etag = if (f.isFile) "ETag: \"${tag(f)}\"\r\n" else ""
        c.getOutputStream().apply { write("HTTP/1.1 $code x\r\n${etag}Content-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(out); flush() }
    }
}
