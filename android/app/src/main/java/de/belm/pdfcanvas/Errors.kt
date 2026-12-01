package de.belm.pdfcanvas

/**
 * Fehlermeldung für die Oberfläche: typische System-Fehler (englisch, technisch) auf Deutsch,
 * eigene Meldungen der App (schon deutsch) bleiben, wie sie sind.
 */
internal fun Throwable.deutsch(): String {
    val chain = generateSequence(this) { it.cause }.toList()
    fun has(k: Class<*>) = chain.any { k.isInstance(it) }
    return when {
        has(java.net.UnknownHostException::class.java) || has(java.net.ConnectException::class.java) ||
            has(java.net.NoRouteToHostException::class.java) -> "Keine Verbindung zum Server"
        has(java.net.SocketTimeoutException::class.java) -> "Der Server antwortet nicht (Zeitüberschreitung)"
        has(javax.net.ssl.SSLException::class.java) -> "Sichere Verbindung zum Server nicht möglich (Zertifikat?)"
        has(java.io.FileNotFoundException::class.java) -> "Datei nicht gefunden oder kein Zugriff"
        has(SecurityException::class.java) -> "Kein Zugriff – bitte Ordner bzw. Datei neu freigeben"
        has(OutOfMemoryError::class.java) -> "Zu wenig Arbeitsspeicher"
        else -> {
            val m = chain.firstNotNullOfOrNull { it.message?.takeIf { s -> s.isNotBlank() } }
            when {
                m == null -> "Unbekannter Fehler (${javaClass.simpleName})"
                // englische Systemtexte erkennen: kein Umlaut und typische Wörter
                Regex("\b(failed|unable|cannot|could not|not found|denied|invalid|error|exception)\b", RegexOption.IGNORE_CASE).containsMatchIn(m) &&
                    !Regex("[äöüÄÖÜß]").containsMatchIn(m) -> "Technischer Fehler: $m"
                else -> m
            }
        }
    }
}
