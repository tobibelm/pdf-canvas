package de.belm.pdfcanvas

/** Datei weg? In einem verknüpften Ordner meldet Android das als IllegalArgumentException; die Ursache steht nur im Text. */
internal fun Throwable.missing() = this is java.io.FileNotFoundException || this is IllegalArgumentException && message?.contains("FileNotFoundException") == true

/**
 * Fehlermeldung für die Oberfläche: typische System-Fehler (englisch, technisch) auf Deutsch,
 * eigene Meldungen der App (schon deutsch) bleiben, wie sie sind.
 */
internal fun Throwable.deutsch(): String {
    val chain = generateSequence(this) { it.cause }.toList()
    fun has(k: Class<*>) = chain.any { k.isInstance(it) }
    return when {
        has(java.net.UnknownHostException::class.java) || has(java.net.ConnectException::class.java) ||
            has(java.net.NoRouteToHostException::class.java) -> L.t("Keine Verbindung zum Server")
        has(java.net.SocketTimeoutException::class.java) -> L.t("Der Server antwortet nicht (Zeitüberschreitung)")
        has(javax.net.ssl.SSLException::class.java) -> L.t("Sichere Verbindung zum Server nicht möglich (Zertifikat?)")
        has(java.nio.file.AccessDeniedException::class.java) -> L.t("Kein Zugriff – ist die Datei noch in einem anderen Programm offen?")
        chain.any { it.missing() } || has(java.nio.file.NoSuchFileException::class.java) -> L.t("Datei nicht gefunden oder kein Zugriff")
        has(SecurityException::class.java) -> L.t("Kein Zugriff – bitte Ordner bzw. Datei neu freigeben")
        has(OutOfMemoryError::class.java) -> L.t("Zu wenig Arbeitsspeicher")
        else -> {
            // Dateisystem-Fehler tragen im Text nur Pfade, der Grund steht daneben
            val m = chain.firstNotNullOfOrNull { ((it as? java.nio.file.FileSystemException)?.reason ?: it.message)?.takeIf { s -> s.isNotBlank() } }
            when {
                m == null -> L.t("Unbekannter Fehler ({0})", javaClass.simpleName)
                // englische Systemtexte erkennen: kein Umlaut und typische Wörter (nur im deutschen Modus – englisch passt dort ohnehin)
                !L.en && Regex("\\b(failed|unable|cannot|could not|not found|denied|invalid|error|exception)\\b", RegexOption.IGNORE_CASE).containsMatchIn(m) &&
                    !Regex("[äöüÄÖÜß]").containsMatchIn(m) -> L.t("Technischer Fehler: {0}", m)
                else -> L.t(m)  // deutsche Meldung, die beim Werfen nicht übersetzt wurde
            }
        }
    }
}
