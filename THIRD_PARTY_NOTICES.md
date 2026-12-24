# Bestandteile von Dritten

PDF Canvas selbst steht unter der [PolyForm Noncommercial License 1.0.0](LICENSE).
Die App enthält außerdem die folgenden Bestandteile, die **ihren eigenen Lizenzen** unterliegen. Diese Lizenzen gelten
unverändert weiter; die PolyForm-Lizenz von PDF Canvas ersetzt sie nicht.

## Bibliotheken

| Bestandteil | Verwendung | Lizenz |
|---|---|---|
| [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android) 2.0.27 (Port von Apache PDFBox) | PDF lesen, schreiben, Anmerkungen | Apache License 2.0 |
| [OkHttp](https://square.github.io/okhttp/) 4.12 (mit Okio) | WebDAV/Nextcloud-Sync, Update-Prüfung | Apache License 2.0 |
| [AndroidX](https://developer.android.com/jetpack/androidx) (core, graphics-core, input-motionprediction) | Grundbausteine, schnelles Zeichnen, Stift-Vorhersage | Apache License 2.0 |
| [ML Kit Digital Ink Recognition](https://developers.google.com/ml-kit) 18.1 | Handschrift erkennen (auf dem Gerät) | Google ML Kit Terms of Service (proprietär, kostenlos nutzbar) |
| Huawei Pen Engine (`com.huawei.stylus:penengine`) | Stift-Vorhersage auf EMUI/HarmonyOS | Huawei Developer-Bedingungen (proprietär) |

**PC-Version** (Windows/Linux) zusätzlich bzw. stattdessen:

| Bestandteil | Verwendung | Lizenz |
|---|---|---|
| [Apache PDFBox](https://pdfbox.apache.org) 2.0.27 (mit FontBox, Commons Logging) | PDF anzeigen, lesen, schreiben | Apache License 2.0 |
| [FlatLaf](https://www.formdev.com/flatlaf/) 3.5 | Aussehen der Oberfläche | Apache License 2.0 |
| [kXML2](https://kxml.sourceforge.net) 2.3 | WebDAV-Antworten lesen | MIT/BSD-artig (kXML-Lizenz) |
| org.json aus dem [Android Open Source Project](https://android.googlesource.com/platform/libcore/) (`desktop/src/main/java/org/json`, leicht angepasst) | Notizen lesen/schreiben wie auf Android | Apache License 2.0 |
| [Kotlin-Standardbibliothek](https://kotlinlang.org) | Programmiersprache | Apache License 2.0 |
| [Eclipse Temurin](https://adoptium.net) 25 (OpenJDK, verkleinert, im Paket enthalten) | Java-Laufzeit | GPLv2 mit Classpath Exception (Lizenztexte im Paket unter `runtime/legal`) |

Der Apache-2.0-Lizenztext steht unter <https://www.apache.org/licenses/LICENSE-2.0>. Die Bibliotheken werden unverändert eingebunden.

## Schriftarten (`android/app/src/main/assets/fonts/`)

Unter der **SIL Open Font License 1.1** (<https://openfontlicense.org>):
OpenDyslexic, Atkinson Hyperlegible, Lato, Fira Sans, Fira Mono, Indie Flower, Pacifico, Open Sans, Caveat, EB Garamond;
dazu Liberation Sans (aus PdfBox-Android). Urheber und Quellen: [`LICENSES.txt`](android/app/src/main/assets/fonts/LICENSES.txt).
Symbols.ttf ist eine umbenannte Auswahl von Zeichen (∠, ✓, ⇒ …) aus [DejaVu Sans](https://dejavu-fonts.github.io) 2.37 unter der
**Bitstream-Vera-/Arev-Lizenz** (freie Lizenz, voller Text ebenfalls in `LICENSES.txt`).
Die Schriften dürfen mitgeliefert, aber nicht allein verkauft werden.

## Hinweis für Weitergabe

- Wer die App weitergibt, sollte diese Datei und die [LICENSE](LICENSE) beilegen.
- Marken (Android, Google, Huawei, Nextcloud, Xodo, GoodNotes, Notability u. a.) gehören ihren Inhabern. Die Nennung dient nur der
  Beschreibung; PDF Canvas steht in keiner Verbindung zu diesen Firmen.
