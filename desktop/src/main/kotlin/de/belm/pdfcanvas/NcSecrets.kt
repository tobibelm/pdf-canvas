package de.belm.pdfcanvas

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * WebDAV-Passwort am PC: AES-GCM wie in der App, der Schlüssel liegt in einer eigenen Datei im Benutzerordner (nur für den
 * eigenen Benutzer lesbar). shortcut: kein System-Schlüsselbund (Windows DPAPI / Secret Service) – schützt nicht gegen
 * Programme, die als derselbe Benutzer laufen; aufrüsten, falls der PC von mehreren genutzt wird.
 */
internal object NcSecrets {
    var keyFile: File = File(android.content.Context.defaultDir(), "key.bin")

    @Synchronized
    private fun key(): SecretKey {
        val f = keyFile
        if (!f.exists()) {
            f.parentFile.mkdirs()
            val b = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val tmp = File(f.path + ".tmp")
            tmp.writeBytes(b)
            runCatching { Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------")) }
            tmp.renameTo(f)
        }
        return SecretKeySpec(f.readBytes(), "AES")
    }

    fun encrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.getEncoder().encodeToString(c.iv + c.doFinal(s.toByteArray()))
    }

    fun decrypt(s: String): String {
        val b = Base64.getDecoder().decode(s)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }
}
