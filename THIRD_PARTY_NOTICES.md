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

Der Apache-2.0-Lizenztext steht unter <https://www.apache.org/licenses/LICENSE-2.0>. Die Bibliotheken werden unverändert eingebunden.

## Schriftarten (`android/app/src/main/assets/fonts/`)

Alle unter der **SIL Open Font License 1.1** (<https://openfontlicense.org>):
OpenDyslexic, Atkinson Hyperlegible, Lato, Fira Sans, Fira Mono, Indie Flower, Pacifico, Open Sans, Caveat, EB Garamond;
dazu Liberation Sans (aus PdfBox-Android). Urheber und Quellen: [`LICENSES.txt`](android/app/src/main/assets/fonts/LICENSES.txt).
Die Schriften dürfen mitgeliefert, aber nicht allein verkauft werden.

## Hinweis für Weitergabe

- Wer die App weitergibt, sollte diese Datei und die [LICENSE](LICENSE) beilegen.
- Marken (Android, Google, Huawei, Nextcloud, Xodo, GoodNotes, Notability u. a.) gehören ihren Inhabern. Die Nennung dient nur der
  Beschreibung; PDF Canvas steht in keiner Verbindung zu diesen Firmen.
