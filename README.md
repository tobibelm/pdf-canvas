# PDF Canvas

Eigener PDF-Annotator für Android – gebaut, um **Uni-Skripte direkt zu beschriften und daneben zu rechnen**.
Skript-PDF laden, mit dem Stift draufschreiben, Rand dazu, Aufgaben nebenher rechnen. Das Ergebnis bleibt ein
**normales PDF**, das auf dem PC in jedem Viewer aufgeht (Xodo, Okular, Acrobat …). Kein Konto, keine Cloud-Pflicht.

Entwickelt für ein Huawei MatePad Pro (Android 10, **ohne Google-Dienste**), läuft auch auf dem Handy –
und seit 0.42.0 auch auf **Windows und Linux** (siehe [PC-Version](#pc-version-windows-und-linux)).

## Was es kann

**Schreiben und Markieren**
- Stift, Textmarker, Radierer, Formen (Linie, Rechteck, Kreis, Pfeil …) mit Farbe und Breite je Werkzeug;
  Rechteck und Kreis/Ellipse auch gefüllt (Rand- und Füllfarbe, halbdurchsichtig)
- Text markieren, unterstreichen, durchstreichen – wird als echte PDF-Anmerkung gespeichert
- Lasso: auswählen, verschieben, skalieren, kopieren; Ausschnitte (Snip) als Bild
- Seitenrand dazu (Seite wird verbreitert, Notizen im Rand), Papier- und Linienvorlagen
- Textfelder, Formeln (LaTeX-ähnlich: Brüche, Wurzeln, Indizes), Tabellen, Code
- Stift-Kalibrierung (Druckkurve passt sich dem Stift an)

**Rechnen**
- Taschenrechner nach Art des CASIO (Wurzeln, Brüche, komplexe Zahlen, `j`, `∠`, Parallelschaltung `‖`);
  die letzten Rechnungen stehen im Display, das vorige Ergebnis als Kästchen
- Graphen plotten, Funktionen auf die Seite setzen
- **Handschrift erkennen** (Lasso → *Erkennen*): Text, Rechnung, Funktion, Bruch, Wurzel, Hoch-/Tiefgestelltes, Malpunkt –
  läuft auf dem Gerät (ML Kit Digital Ink, Sprachmodell einmalig ~20 MB)
- **Rechnen mit Einheiten**: `5 kΩ · 2 mA` → `10 V`, Vorsilben p n µ m k M G T
- **Formeln mit Werten**: `U = R·I` erkannt → Werte eintragen, die leere Größe wird berechnet
- Optional: Ergebnis-Vorschau neben „=“ (Einstellungen → Schreiben, standardmäßig aus)
- **Schnelleingabe** (Blitz-Knopf in der Leiste oder Strg+Leertaste): Rechnen, Umrechnen, Konstanten,
  Übersetzen und Graph direkt tippen – z. B. `12 $ in €`, `Hand in Englisch` oder `plot sin(x)`;
  Vorschläge für Befehle und Einheiten beim Tippen

**Übersetzen und Sprache**
- **Übersetzer** als eigenes Fenster (Sprache ▾ ⇄ Sprache ▾): übersetzt **offline**, die Sprachpakete
  werden einmal geladen. Markierten PDF-Text direkt übersetzen: Übersetzen-Symbol in der Textauswahl
- **Englischer Modus**: Einstellungen → „Sprache · Language“ (Wie System, Deutsch, English); Zahlen und Datum passen sich an

**Blättern und Fassungen**
- Blättern wie Folien: Einstellungen → Seiten & Blättern: Scrollen, Blättern ↕ oder Blättern ↔ (ganze Seite im Bild)
- Frühere Fassungen ansehen und wiederherstellen (Hauptmenü → *Frühere Fassungen …*): erst durchscrollen, dann *Zurück* oder *Wiederherstellen*
- Unendliche Leinwand: Knopf „Zurück zum Inhalt“ und Pfeile ‹ › springen zu den Stellen mit Inhalt

**Lernen**
- Textmarkierungen verdecken (Schalter im Abdeckband-Panel): antippen deckt auf; Abdeckband (Washi oder Haftnotiz) für eigene Stellen
- Notizen (Markierungen, Texte, Handschrift, Lesezeichen) als Markdown exportieren

**E-Ink**
- E-Ink-Modus (Einstellungen → Ansicht, ganz unten): „Schwarz-Weiß“ (hoher Kontrast, Tinte schwarz, Textmarker als Grau, keine Farbreste)
  oder „Farbe“ (satte Farben für Farb-E-Ink). Schwebt der Stift über einem Stift-Knopf, steht dort Name, Farbe und Breite.

**Organisieren**
- Bibliothek mit Status je PDF, Suche im Text, in Notizen und (optional) in der erkannten Handschrift
- Papierkorb mit Wiederherstellen
- Elemente: eigene Bausteine (Lasso-Auswahl) speichern und überall einfügen
- Sync mit Nextcloud/WebDAV im Hintergrund, Änderungen vom PC werden übernommen
- Export: PDF (eingebrannt / bearbeitbar / ohne Notizen), Bilder, Word, OpenDocument, Webseite, Text; Drucken, Teilen

Details je Version: [CHANGELOG.md](CHANGELOG.md).

## Installieren und aktualisieren

1. Auf der Seite **Releases** die `pdf-canvas-<Version>-<Code>.apk` laden.
2. Auf dem Gerät öffnen und „Installation aus dieser Quelle“ erlauben (Android fragt einmal).
3. Android 10 oder neuer.

**Updates in der App:** *Bibliothek → Einstellungen → Update* prüft die neueste Release auf GitHub
(einmal am Tag im Hintergrund, oder per Knopf) und installiert sie über die vorhandene App. Alle Daten bleiben erhalten,
weil jede APK mit demselben Schlüssel signiert ist.

## PC-Version (Windows und Linux)

Dieselben Notizen auf Tablet und PC: die PC-Version benutzt das Notiz-Format, das Speichern in die PDF und den
WebDAV-Abgleich **derselben Programmdateien** wie die App – was das Tablet schreibt, liest der PC und umgekehrt.

**Installieren** (Java ist dabei, sonst nichts nötig):
- **Windows:** `pdf-canvas-<Version>-windows.msi` laden, doppelklicken und wählen: *Nur für mich* (ohne Administratorrechte) oder
  *Für alle Benutzer* (in `C:\Programme`, Windows fragt nach Administratorrechten). Mit Startmenü, Desktop-Verknüpfung und „Öffnen mit“
  für PDFs; dein eingestelltes PDF-Programm bleibt eingestellt. Eine neuere MSI ersetzt die alte im selben Ordner, Notizen bleiben.
  Ohne Installation: `pdf-canvas-<Version>-windows.zip` entpacken und `PDF Canvas.exe` starten.
- **Linux (Debian/Ubuntu):** `pdf-canvas_<Version>_amd64.deb` laden, `sudo apt install ./pdf-canvas_<Version>_amd64.deb`;
  danach im Menü unter *Büro* und bei PDFs unter „Öffnen mit“. Andere Linux: `pdf-canvas-<Version>-linux.tar.gz` entpacken, `PDF Canvas/bin/PDF Canvas` starten.
- **Neue Version:** die Startseite sagt Bescheid, wenn eine da ist (*Hilfe* → „Automatisch nachsehen“, höchstens einmal am Tag);
  *Herunterladen* öffnet ihre Seite im Browser. Von selbst installiert wird nichts.

**Das Fenster:** Die Werkzeuge sitzen fest oben. Am Anfang ist die *Maus* gewählt, wie in anderen Programmen: Text und Notizen
anklicken oder mit gedrückter Taste markieren, dann kopieren, verschieben, löschen; Doppelklick nimmt das Wort, Dreifachklick die Zeile,
Rechtsklick zeigt, was geht. Ein Klick auf einen Link springt an die Stelle oder öffnet die Webseite, Alt+← geht zurück. Ein zweiter Klick auf
ein Werkzeug legt es wieder weg. Neben den Werkzeugen stehen die Farben, hinter dem Knopf daneben alle Einstellungen. Links sind kleine Seitenbilder oder Inhalt und Lesezeichen (F4), auf breiten Bildschirmen stehen zwei Seiten
nebeneinander (Knopf ganz rechts), und oben rechts steht, ob alles gespeichert ist.

**Was geht – wie in der App:** PDF öffnen (Datei oder Nextcloud/WebDAV), leeres Heft, Stift und Textmarker (Breite einstellbar),
Text markieren/unterstreichen/durchstreichen/Wellenlinie, Formen und Schaltzeichen (gefüllt, gestrichelt), Radierer, Lasso
(verschieben, Ecke = skalieren, kopieren/ausschneiden/einfügen, umfärben, löschen), Textfelder, Formeln, Code, Tabellen, Notizen,
Graphen, Bilder einfügen, Rand anbauen (Strg+M) und Ränder einstellen, Seiten einfügen/drehen/verschieben/entfernen, Papier,
Suche im Text und in den Notizen, Inhaltsverzeichnis und Lesezeichen, Nachtmodus, Rechner mit Einheiten/Währungen und `plot`,
Export (PDF eingebrannt/bearbeitbar/ohne Notizen, Bilder, Word, OpenDocument, Webseite, Text, Markdown), Drucken,
Abdeckband und Markierungen verdecken (Strg+Klick deckt auf), frühere Fassungen wiederherstellen.

**Mehrere Dokumente:** jedes PDF ist ein Tab; *Splitscreen* zeigt zwei nebeneinander (Skript und Übungsblatt), Notizen lassen sich
von einem ins andere kopieren.

**Hineinziehen und einfügen:** PDFs ins Fenster ziehen öffnet sie, Bilder landen auf der Seite, auf der man sie loslässt.
Strg+V setzt einen Screenshot, ein kopiertes Bild oder Text ein.

**PDF-Werkzeuge** (eigenes Menü): zusammenfügen, aufteilen, Formular ausfüllen, fest einbrennen, beschneiden, Seitengröße,
Seiten pro Blatt, Seitenzahlen, Wasserzeichen, schützen, entsperren, komprimieren, Metadaten, reparieren, Bilder zu PDF.
Das Ergebnis ist immer eine neue Datei, das Original bleibt.

Speichern wie in der App: Notizen kommen in die PDF (Original bleibt drin), gleichzeitige Änderungen von Tablet und PC
werden zusammengeführt, eine inzwischen anders geänderte Datei wird nie ungefragt überschrieben.

**Nur in der App:** Handschrift erkennen und Offline-Übersetzer (Google ML Kit gibt es nur für Android), Stift-Druck und
-Kalibrierung, E-Ink-Modus, Blättern wie Folien, unendliche Leinwand, eigene Links anlegen, Teilen, Vorlesen.

**Tasten:** Strg+O öffnen · Strg+Umschalt+O Nextcloud · Strg+S speichern · Strg+E exportieren · Strg+P drucken ·
Strg+Z/Y rückgängig/wiederholen · Strg+X/C/V Auswahl · Strg+A alles auf der Seite · Entf löschen ·
V Maus (auch Esc) · P Stift · M Textmarker · H Text markieren · F Formen · E Radierer · L Lasso · T Text · Leertaste schieben ·
Strg+M Rand · Strg+N neue Seite · Strg+F suchen · F4 Seitenleiste · Strg+B Inhalt/Lesezeichen · Strg+J gehe zu Seite · Alt+← zurück nach einem Link · Strg+D Nachtmodus ·
Strg+R Rechner · Strg+G Graph · Strg+Tab nächster Tab · Strg+W schließen · Strg+Mausrad zoomen · Bild auf/ab blättern. Beim Tippen: Enter neue Zeile, Esc oder Strg+Enter fertig.

Notizen und Einstellungen liegen unter `%APPDATA%\PDF Canvas` (Windows) bzw. `~/.local/share/pdf-canvas` (Linux).

## Kurzanleitung

**PDF öffnen.** In der Bibliothek *Neu / Öffnen* tippen und ein PDF wählen (oder aus dem Datei-Manager „Öffnen mit“).
Die Kacheln zeigen mit einem Punkt, ob das PDF Notizen hat und ob alles gespeichert ist. Ordner und WebDAV-Konten gibt es unter *Öffnen*.

**Oben links der runde Knopf** ist das Hauptmenü: *Zurück zur Bibliothek*, Navigation (Seiten, Lesezeichen, Notizen, Suche),
Speichern, Export; das Zahnrad oben öffnet die Einstellungen. Ein Punkt am Knopf heißt: es gibt Ungespeichertes. Beim Schließen fragt die App:
speichern, nur in der App behalten oder verwerfen. Die Seitenzahl steht unten links.

![Hauptmenü](docs/screenshots/03-menue.png)

*Das Hauptmenü hinter dem runden Knopf: Navigation, Speichern, Exportieren, Tabs, Splitscreen; oben das Zahnrad für die Einstellungen.*

**Schreiben.** Die Werkzeugleiste (verschiebbar nach oben, unten oder zur Seite) hat drei Stifte mit eigenen Farben, Textmarker,
Formen, Text, Tabelle, Radierer, Lasso, Ausschnitt, Abdeckband, Lineal und Rechner. **Antippen wählt das Werkzeug**
(nochmal antippen schaltet es ab), **gedrückt halten öffnet sein Panel** mit Farbe, Breite, Deckkraft und Stiftdruck. Steht die Leiste oben oder
unten, klappt das Panel wie eine Falltür aus der Leiste heraus und zeigt alles flach in Spalten; ein Tipp daneben schließt es.
Farben stehen als Reihe, der Regenbogen-Ring am Ende öffnet die freie Farbauswahl. Der Radierer kann einzeln wählen, was er löscht.
„Formen erkennen“ und „Gerade Linie beim Halten“ lassen sich abschalten.

![Editor mit Werkzeugleiste](docs/screenshots/01-editor.png)

![Stift-Panel: Farbe, Breite, Deckkraft, Druck](docs/screenshots/02-stift-panel.png)

*Oben: das Skript mit Markierung, Handschrift und gefülltem Rechteck, die Werkzeugleiste oben. Unten: das Panel des Stifts (Werkzeug gedrückt halten).*

**Formen.** Im Formen-Panel Linie, Pfeil, Rechteck, Ellipse oder Achsen wählen (oder unter *Schaltzeichen* Widerstand, Spule …) und aufziehen.
Rechteck und Ellipse haben neben der **Randfarbe** eine **Füllung**: keine (durchgestrichener Kreis), eine der halbdurchsichtigen Farben oder eine
eigene über den Regenbogen-Ring. Der Text darunter bleibt lesbar; die Füllung kommt mit in die PDF.

![Formen-Panel mit Rand und Füllung](docs/screenshots/08-formen.png)

**Gesten.** Zwei Finger zoomen und schieben. Ein Tipp mit **drei** Fingern = Rückgängig, mit **vier** = Wiederholen
(unter *Einstellungen → Gesten* änderbar). Lange mit dem Finger auf das Papier drücken öffnet ein Menü: Einfügen (aus der Zwischenablage),
Text hier, Notiz hier, Tabelle hier, Bild hier, Neue Seite danach. Auf einem Objekt: Kopieren, Ausschneiden, Farbe, Löschen.
Handballen und Stift-Schweben werden ignoriert.

**Text im PDF.** PDF-Text lange mit dem Finger drücken: Wort ist gewählt, an den Griffen erweitern. Dann *Kopieren*,
*Markieren*, unterstreichen, durchstreichen oder vorlesen.

**Lasso und Auswahl.** Mit dem Lasso etwas umkreisen, dann verschieben, skalieren, kopieren, Farbe ändern oder die Leiste nutzen:
*Erkennen* (siehe unten), *Als Element speichern*, *Verlinken*.

![Lasso-Auswahl mit Leiste](docs/screenshots/05-lasso.png)

*Handgeschriebener Bruch mit dem Lasso umkreist. In der Leiste unten: Erkennen, verkleinern/vergrößern, Farbe, Kopieren, Ausschneiden, Duplizieren,
Als Element speichern, Verlinken, Löschen.*

**Lernen.** Abdeckband gedrückt halten, dann *Textmarkierungen verdecken* einschalten: alle Textmarkierungen sind zugedeckt, antippen deckt
eine Stelle auf, ausschalten zeigt wieder alles.
Unter *Exportieren → Notizen (Markdown)* gibt es alles Notierte als Textdatei zum Weiterverwenden.

**Mehr in „+“.** Bild, Foto, neue Seite, Rand & Papier und eigene Elemente. Rechner, Graph, Lineal/Geodreieck und Abdeckband (zum Lernen:
Antwort zudecken, antippen deckt auf) haben eigene Knöpfe in der Leiste.

**Rechnen und Handschrift.**
1. *Erkennen*: Geschriebenes mit dem Lasso umkreisen, in der Auswahl-Leiste auf *Erkennen* tippen. Beim ersten Mal lädt die App einmal
   das Sprachmodell. Danach kannst du den erkannten Text korrigieren und wählen: *Als Text einsetzen*, *Ausrechnen*,
   *Im Rechner öffnen*, *Plotten*, *Als Formel einsetzen* (Brüche, Wurzeln, Indizes) oder *Mit Werten rechnen*.
2. Brüche (Strich mit Zeichen darüber und darunter), Wurzeln (Zeichen unter dem Dach) und den Malpunkt (kleiner Punkt auf halber Höhe)
   erkennt die App an der Lage der Striche. Das Komma ist das Dezimalzeichen. Schreibe Zähler und Nenner deutlich getrennt vom Strich,
   Exponenten und Indizes klein und etwas versetzt.
3. Einheiten: `5 kΩ · 2 mA` ergibt `10 V`. Formeln wie `U = R·I` kannst du mit Werten füllen: ein Feld leer lassen, das wird berechnet.
4. *Rechnen mit „=“* (Einstellungen → Schreiben, standardmäßig aus): Rechnung schreiben, „=“ dahinter, das Ergebnis erscheint blass
   daneben; antippen schreibt es hin, lange drücken schaltet es aus.
5. Der **Rechner** arbeitet wie ein CASIO fx-991ES: Tasten, SHIFT/ALPHA, komplexe Zahlen, Konstanten, Umrechnen. Wie bei CalcES stehen die
   letzten Rechnungen direkt im Display (antippen holt eine zurück, ▲/▼ blättert); tippst du nach „=“ ein Rechenzeichen, steht das vorige
   Ergebnis als Kästchen vorn. Große Zahlen mit Abstand (`112 000`), Komma als Dezimalzeichen. Im Modus „Tastatur“ tippst du die ganze Formel.
   Der Reiter *Verlauf* (oder SHIFT + „=“) zeigt alle bisherigen Rechnungen.

![Taschenrechner](docs/screenshots/06-rechner.png)

*Der Rechner schwebt über der Seite, oben im Display die letzten Rechnungen. „Auf Seite“ setzt das Ergebnis als Text ins Dokument.*

**Suchen.** In der Navigation: Suche im PDF-Text, in deinen Notizen und (Einstellungen → „Handschrift durchsuchbar“) in deiner Handschrift
(Treffer mit ✎). Die Bibliothek durchsucht alle PDFs.

**Bibliothek und Einstellungen.** Die Bibliothek zeigt alle PDFs als Kacheln oder Liste, mit Status je PDF, offenen Tabs, Ordnern und Suche.
Die Einstellungen erreichst du im Editor über das Hauptmenü (Schreiben, Schrift & Sprache, Seiten & Blättern, Aussehen, Gesten & Tasten, Leiste, Speichern, Vorlesen, Über),
in der Bibliothek über das Zahnrad (Ansicht, Vorlesen, Papierkorb, Update, Labor, Über).

![Bibliothek](docs/screenshots/07-bibliothek.png)

![Einstellungen](docs/screenshots/04-einstellungen.png)

**Sichern und synchronisieren.** *Speichern* schreibt die Notizen in die PDF (sie öffnet sich überall). In der Bibliothek unter *Öffnen*
lässt sich ein Nextcloud/WebDAV-Konto hinzufügen; die App gleicht im Hintergrund ab und übernimmt Änderungen vom PC.
Entfernte PDFs landen im Papierkorb (*Bibliothek → Einstellungen → Papierkorb*), von dort lassen sie sich zurückholen.

**Exportieren.** Hauptmenü → *Export*: PDF (eingebrannt, bearbeitbar oder ohne Notizen), einzelne Seite oder alle als Bilder,
Word, OpenDocument, Webseite, reiner Text; dazu *Drucken* und *Teilen*.

## Selbst bauen

Voraussetzungen: Android Studio (liefert JDK und SDK), Android-SDK-Plattform 36.

```bash
cd android
# local.properties:  sdk.dir=<Pfad zum Android-SDK>
export JAVA_HOME="<Android Studio>/jbr"
./gradlew testDebugUnitTest        # Unit-Tests (Robolectric)
./gradlew assembleRelease          # signierte, verkleinerte APK -> apk/
```

- Für die Release-APK braucht es `android/keystore/pdf-canvas.keystore` (steht **nicht** im Repo, `.gitignore`).
  Ohne ihn lässt sich Debug bauen: `./gradlew assembleDebug` (App-ID `de.belm.pdfcanvas.debug`, läuft neben der Release-App).
- `assembleRelease` führt vorher die Tests aus und legt die APK mit Version im Namen in `apk/` ab.
- `-PallAbis` baut zusätzlich x86 (für den Emulator); sonst nur arm64-v8a und armeabi-v7a.
- `gradlew` muss ausführbar sein (`chmod +x gradlew`; in Git als 100755 eingecheckt) – sonst `sh ./gradlew …`.
- Die Unit-Tests brauchen beim ersten Lauf Netz (ML Kit wird geladen); `--offline` schlägt fehl.

### PC-Version bauen

Voraussetzung: JDK 25 mit `jpackage` (z. B. Eclipse Temurin); für die MSI zusätzlich [WiX 3](https://github.com/wixtoolset/wix3/releases) im `PATH`.

```bash
cd desktop
export JAVA_HOME="<JDK 25>"
./gradlew test installDist           # Tests, dann das Programm nach build/install
bash packaging/package.sh windows    # unter Windows (Git-Bash): build/dist/pdf-canvas-<v>-windows.zip und .msi
pwsh packaging/msi-test.ps1          # unter Windows: Installer prüfen (an einem Testprodukt, braucht PowerShell 7)
bash packaging/package.sh linux      # unter Linux (z. B. WSL-Ubuntu): .deb und .tar.gz
```

Die mitbenutzten App-Dateien stehen in `desktop/build.gradle.kts` (`shared`); fehlende Android-Teile sind in
`desktop/src/main/kotlin/android` nachgebaut. Benutzt eine geteilte Datei etwas, das es am PC nicht gibt, scheitert der Build.

## Release veröffentlichen

1. `versionName`/`versionCode` in `android/app/build.gradle.kts` erhöhen, `./gradlew assembleRelease`.
2. Auf GitHub eine Release mit Tag `v<versionName>` anlegen und die APK aus `apk/` anhängen.
3. Die App vergleicht den Tag mit ihrer eigenen Version und bietet das Update an.

## Aufbau

| Pfad | Inhalt |
|---|---|
| `android/` | die App (Kotlin, ohne Compose; PDF über pdfium, Handschrift über ML Kit) |
| `desktop/` | die PC-Version (Kotlin + Swing; benutzt Notiz-, Export- und Sync-Dateien der App mit) |
| `apk/` | die jeweils neueste fertige APK |
| `docs/screenshots/` | Bilder für diese Seite |
| `poc/` | frühe Python-Versuche (Seite verbreitern, Rand) |

Das Dateiformat ist bewusst einfach: Notizen liegen als JSON neben dem PDF und zusätzlich **im PDF selbst** eingebettet,
Markierungen sind echte PDF-Anmerkungen.

## Datenschutz

- Kein Konto, keine Werbung, keine Analyse. Dokumente bleiben auf dem Gerät.
- Netzwerk nur auf Wunsch: Nextcloud/WebDAV-Sync mit deinen Zugangsdaten, Update-Prüfung bei GitHub und der einmalige Download
  des Handschrift-Sprachmodells (danach läuft die Erkennung ohne Netz).

## Nutzung auf eigene Gefahr

Diese App ist ein privates Hobby-Projekt und wird **ohne jede Gewährleistung** bereitgestellt („wie besehen“).
Die Nutzung geschieht **auf eigene Gefahr**. Der Entwickler übernimmt keine Haftung für Schäden jeder Art, insbesondere
nicht für verlorene, beschädigte oder überschriebene Dokumente und Notizen, fehlerhafte Rechenergebnisse
(auch bei Einheiten und Formeln), nicht gespeicherte Änderungen, Synchronisationsfehler oder Folgen eines Updates.

- **Mach Sicherungen.** Bewahre wichtige PDFs und Notizen zusätzlich außerhalb der App auf (zum Beispiel in der Nextcloud oder auf dem PC).
- **Prüfe Ergebnisse selbst.** Handschrift-Erkennung und Rechner können sich irren; verlasse dich bei Klausuren, Berechnungen
  oder Sicherheitsfragen nicht allein auf sie.
- Die Software steht unter der [PolyForm Noncommercial License 1.0.0](LICENSE), die ebenfalls jede Gewährleistung und Haftung ausschließt.

## Lizenz

[PolyForm Noncommercial 1.0.0](LICENSE): privat, für Studium, Forschung und andere nicht kommerzielle Zwecke frei nutzbar,
änderbar und teilbar – **nicht** zum Verkaufen oder in kommerziellen Produkten.
Das ist eine „Source-available“-Lizenz, keine Open-Source-Lizenz im Sinne der OSI. Bestandteile von Dritten (Bibliotheken, Schriften)
behalten ihre eigenen Lizenzen: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
