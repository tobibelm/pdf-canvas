# pdf-canvas — Änderungsprotokoll und Entwurfsnotizen

**Ziel (2026-11-05):** Skript-PDF an der Uni laden, direkt draufschreiben,
**und daneben/daneben-fließend Aufgaben rechnen** — Ergebnis bleibt ein PDF, das
auf dem PC in jedem Viewer aufgeht.

Status: **Android-App und PC-Version 0.46.1** (veröffentlicht am 2026-12-29). Änderungen je Version: Abschnitte „Neu in …“ unten.

Zielbild (2026-11-05 erweitert): eine App für **Android (APK), Linux und Windows**,
die (a) PDF-Skripte annotiert und pro Seite verbreitert und (b) ein **unendliches
Board** im Excalidraw-Stil hat — ohne Konto, ohne Cloud. Feature-Zuschnitt nach Xodo,
aber ohne Enterprise-Ballast.

Wichtigster Recherche-Fund: der Xodo-Web-Editor läuft auf der **kommerziellen
Apryes-SDK** — „alle Xodo-Features" heißt also nicht „PDF lesen", sondern „eine
kommerzielle PDF-SDK nachbauen". Deshalb ist der Zuschnitt in `docs/02` hart
gezogen: ~18 von ~40 Features sind Uni-relevant, der Rest ist Enterprise.

---

## Wie es funktioniert — in einfachen Worten

PDF-Seiten sind Papier. Also mache ich **das Papier breiter**, statt eine unendliche
Fläche zu bauen.

1. In der PDF-Datei steht pro Seite ein Kasten: „diese Seite ist 210 × 297 mm“. Das
   ist nur eine Zahl (MediaBox).
2. Die App ändert die Zahl auf **420 × 297 mm** (A3 quer). Der Skriptinhalt bleibt,
   wo er ist — links. Rechts ist jetzt leeres Papier.
3. Du schreibst. Die App merkt sich deine Stifzüge als Koordinaten.
4. Speichern: die Stifzüge werden als **Vektorzeichenbefehle** in die Seite geschrieben
   (nicht als Bild). Ergebnis: ein ganz normales PDF.
5. Am PC: PDF doppelklicken — breite Seite, Skript links, deine Rechnung rechts.

**Verbreitert wird pro Seite, nicht pro Dokument.** Standard bleibt A4; wenn du auf
einer Seite rechnest, ziehst du dort den Rand auf. Seiten ohne Rand bleiben A4.
Bewiesen mit `poc/gemischte_seiten.py` (ein PDF, drei Seitenbreiten):

```
Seite 1:  210.0 x  297.0 mm
Seite 2:  420.0 x  297.0 mm
Seite 3:  320.0 x  297.0 mm
```

**Warum kein unendliches Whiteboard:** ein PDF ist ein Papierstapel mit festen Seiten.
„Unendlich“ geht nur, wenn beim Speichern Objekte zerschnitten werden. Ein Rand von
einer ganzen A4-Breite (das ist die A3-quer-Variante) reicht für alles, was man neben
eine Skriptseite rechnet — und bleibt druckbar und überall lesbar.

---

## Der eine Trick, der das ganze Projekt entscheidet

Xodo & Co. können keine Aufgaben *neben* die Seite schreiben, weil PDF nur feste
Seitenkästen kennt. Lösung: **die Seite selbst verbreitern** — MediaBox/CropBox
wachsen nach rechts, der Originalinhalt bleibt unangetastet links, der neue
Rand ist normaler Seiteninhalt.

Beweis in diesem Ordner (`poc/seitenrand.py`, echter Lauf):

```
Rand: 255.1 pt = 90 mm
skript-original.pdf      MediaBox   595.3 x  841.9 pt (210.0 x 297.0 mm)
skript-mit-rand.pdf      MediaBox   850.4 x  841.9 pt (300.0 x 297.0 mm)
```

`poc/out/render-mit-rand.pdf` ist ein stinknormales PDF, gerendert mit
poppler (`pdftoppm`) — also mit einem völlig fremden Renderer, so wie später
Acrobat/Edge/Okular auf dem PC. Skripttext links unverändert, Handschrift rechts
im Rand, alles **Vektor** (3,7 kB statt Bitmap-Megabytes).

Elegante Zielgröße: statt A4 + 90 mm direkt **A3 quer (420 × 297 mm)** =
A4-Inhalt + eine halbe A4 als Aufgabenrand. Standardformat, druckt sauber auf A3,
und jeder Viewer kommt damit klar.

## Warum nicht "unendliches Whiteboard"

Siehe `docs/01-KONZEPT.md` §1 — kurz: unendlich ist eine UI-Illusion, die beim
PDF-Export zerschnittene Objekte produziert. Seitenverbreiterung liefert 95 % des
Nutzens (Platz für Aufgaben) bei 5 % des Aufwands und bleibt PDF-konform.

## Ordner

| Pfad | Inhalt |
|---|---|
| `README.md` | dieses Blatt: Ziel, Entscheidung, Stand |
| `docs/01-KONZEPT.md` | Varianten, Datenmodell, Export-Pipeline, Android-Stack, Lizenzen, Aufwand, offene Fragen |
| `docs/02-XODO-ANALYSE.md` | Feature-Inventar Xodo (gruppiert) mit Entscheidung bauen/später/nie + unsere Nische |
| `docs/03-ARCHITEKTUR.md` | 2 Welten, Board-Dateiformat, Stack-Vergleich (4 Varianten), pdfium als einzige PDF-Engine, Stift-Realität je Plattform, Sync |
| `docs/04-ROADMAP.md` | P0–P4 mit Schätzungen, Abnahmekriterien, Risiken, Abbruchkriterien, offene Entscheidungen |
| `docs/05-STIFT-LATENZ.md` | Latenz-Budget für das MatePad Pro 2019 (60 Hz), Techniken, Messverfahren, P0.5-Spike |
| `docs/07-SYNC-NEXTCLOUD.md` | Nextcloud-Anbindung: WebDAV-Design, ETag-Regeln, Konfliktfälle, Aufwand; warum nicht Syncthing |
| `docs/08-STAND-UEBERGABE.md` | **Einstieg:** aktueller Stand, Entscheidungen, Vorgaben, offene Punkte, Bauen und Testen |
| `docs/06-WERKZEUGE.md` | Werkzeugliste (Stift, Radierer, Lasso, Formen, Textmarker, Kommentar, Rand), was NICHT rein kommt, 3 Geschmacksfragen |
| `poc/seitenrand.py` | POC: Seite verbreitern + Vektorstriche in den Rand, pypdf + reportlab |
| `poc/schaubild.py` | Schaubild "vorher/nachher + Ablauf" (`out/schaubild.png`) |
| `poc/gemischte_seiten.py` | Beweis: pro Seite andere Breite im selben PDF (`out/gemischte-seitenbreiten.pdf/.png`) |
| `poc/echtes_skript.py` | Beispiel-Skript (S. 2) verbreitert + maßstabsgetreuer Vergleich (`out/vergleich-echtes-skript.png`, `out/skript-mit-breitem-rand.pdf`) |
| `poc/out/` | erzeugte PDFs + PNG-Renderings (Beweis, nicht im Git) |

## POC laufen lassen

```
cd poc
python3 seitenrand.py
pdftoppm -r 110 -png -singlefile out/skript-mit-rand.pdf out/render-mit-rand
```

## Nächster Schritt (offen)

Entscheidung nötig: **A) Seitenverbreiterung** (empfohlen) oder **B) Notizseite
dahinter** (Xournal++-Stil). Danach Android-MVP.

---

## Android-App – Stand 0.41.3 (2026-12-16)

**APK:** im Ordner [`apk/`](apk/) liegt immer genau eine, die neueste, mit Version im Namen (z. B. `pdf-canvas-0.25.0-72.apk`,
R8-verkleinert, ~11 MB, fester Schlüssel – installiert sich als Update über die vorhandene App). `gradlew assembleRelease`
legt sie dort ab und entfernt ältere; der Ordner wird mit eingecheckt.
Ab Android 10 (MatePad Pro 2019). Bedienung an Xodo angelehnt (`Bilder/` = Referenz-Screenshots).

### Neu in 0.46.1

**Behoben: „In einem anderen Programm geändert“, obwohl das nicht stimmte (App und PC):**
- Hatte ein zweites Gerät ein Skript mit Links gespeichert (Inhaltsverzeichnis, Verweise), hielt PDF Canvas die Links aus dem Skript für fremde Kommentare. Der
  Hinweis kam bei jedem Öffnen wieder, eine Frage dazu kam nie, und die PDF wurde nicht mehr aktualisiert. Die Notizen blieben in der App. Jetzt zählt nur, was
  wirklich neu ist. Was sich ältere Versionen falsch gemerkt haben, heilt beim nächsten Öffnen oder Speichern von selbst.
- Dasselbe galt für Skripte, die schon einmal mit PDF Canvas gespeichert waren oder in denen dieselbe Seite zweimal vorkommt.

**Wirklich woanders geändert:**
- Hat ein anderes Programm in deiner PDF Seiten eingefügt, gelöscht oder gedreht, kommt die Frage jetzt gleich beim Öffnen, und zwar einmal: dessen Fassung
  öffnen oder deine behalten. Bisher stand da nur ein kurzer Hinweis, am PC gar nichts.
- „Fassung aus dem anderen Programm öffnen“ macht daraus ein eigenes Dokument. Deine Fassung mit den Notizen bleibt in der Bibliothek und schreibt nicht mehr hinein.
  Hießen beide gleich, heißt deine dort jetzt „… (meine Fassung)“.
- Eine so geänderte Kopie in einem anderen Ordner öffnet sich als das, was sie ist. Bisher erschien stattdessen das eigene Skript ohne die Änderungen.
- Anderswo ausgefüllte Formularfelder werden bemerkt und nicht ungefragt überschrieben.

**Löschen und Überschreiben (App):**
- Lag unter dem Namen eines Skripts inzwischen eine neue Fassung, bot auch der alte Eintrag in der Bibliothek „Datei löschen“ an und hätte die neue Datei erwischt. Das
  bietet er nicht mehr an, und „In Ordner verschieben“ legt dann nur eine Kopie an.
- „Original überschreiben“ vergleicht vorher den Inhalt. Hatte die App vom Server nur die annotierte Kopie geöffnet, ersetzte sie im Original bisher auch eine ganz
  andere PDF ohne Frage. Umgekehrt fragt sie nicht mehr, wenn sich nur das Datum der Datei geändert hat.
- Eine PDF, deren Anmerkungen alle schon in der Datei standen, heißt nicht mehr „nur in der App“.

**Speichern:**
- Teilen sich in einem Skript zwei Seiten intern dieselbe Liste, erschien Geschriebenes in der gespeicherten PDF auf beiden.
- PDFs mit ungültigen Einträgen unter den Anmerkungen ließen sich nicht speichern.
- App: Hatte Android die Bibliothek im Hintergrund beendet, wurde die PDF beim Zurückgehen nicht aktualisiert, sondern erst beim nächsten Mal.

### Neu in 0.46.0 (nicht einzeln erschienen, steckt in 0.46.1)

**Nichts wird ungefragt überschrieben (App und PC):**
- Hat ein anderes Gerät oder ein anderes Programm die gespeicherte PDF geändert, fragt PDF Canvas, bevor es sie ersetzt; der erste Vorschlag ist „Übernehmen und
  speichern“. Das gilt jetzt auch für Dateien auf dem WebDAV-Server, für umbenannte Dateien und am PC, wenn „… annotiert.pdf“ schon daneben liegt.
- Liegt dort inzwischen eine ganz andere PDF (z. B. eine neue Fassung des Skripts), lässt sich nichts übernehmen. Das steht jetzt in der Frage, und der
  Vorschlag ist, deine Fassung daneben zu speichern. Überschrieben wird nur, wenn du genau das wählst, und nur genau diese PDF.
- App: Beim Verlassen erschien die Frage manchmal erst, wenn der Editor schon zuging, und verschwand mit ihm. Jetzt kommt sie vorher oder von selbst beim
  nächsten Öffnen. Bis dahin steht am Dokument „PDF wartet auf dich“.
- Die annotierte Kopie von jemand anderem geöffnet: Du wirst gefragt, ob seine Notizen zu deinen dazukommen. Seine Datei bleibt, wie sie ist.
- Was du bewusst ersetzt, bleibt 30 Tage unter „Frühere Fassungen“, auch die Notizen vom Server oder vom anderen Gerät.
- Keine Frage mehr, wo es nichts zu entscheiden gibt: Steckt eine Fassung schon in der anderen, wird sie einfach übernommen. Hat nur ein anderes Programm
  etwas dazugeschrieben, fragt die App beim Verlassen nicht mehr, ob du Änderungen behalten willst.
- App: In der Bibliothek stand „gespeichert“ auch an Skripten vom Server, deren Notizen noch in keiner PDF sind. Jetzt steht da „nur in der App“.
- Aus dem Papierkorb zurückholen geht auch, wenn du das Dokument inzwischen neu begonnen hast: Die alten Notizen kommen auf Wunsch dazu.
- Aus der Liste entfernt und dieselbe Datei wieder geöffnet: Die Notizen darin sind da. Am PC erschien sie leer, und das nächste Speichern leerte sie wirklich.

**Zusammenführen:**
- Notizen im verbreiterten Rand fehlten danach, wenn nur ein Gerät den Rand aufgezogen hatte.
- Auf gedrehten Seiten kam Gelöschtes zurück, und Verschobenes stand doppelt da.
- Eine neu eingefügte Seite konnte Lesezeichen und Notizen einer vorher gelöschten erben.
- Kommt währenddessen noch etwas dazu (Foto aus der Kamera, „Rückgängig“, Tab gewechselt, Editor geschlossen), bleibt es erhalten.

**PC:**
- „PDF-Werkzeuge“ zeigt alle Werkzeuge auf einen Blick, mit farbigen Symbolen in Gruppen wie auf dem Tablet. Zeigt man auf eines, steht da, was es tut.
- Die Werkzeuge sagen, wenn in der gewählten Datei Notizen fehlen, die nur in PDF Canvas liegen, und nehmen sie auf Wunsch mit (auch in der App).
- Schnell markiert, bevor der Text der Seite gelesen war: Die Markierung fehlte. Jetzt kommt sie nach.
- „Frühere Fassungen“: Hießen zwei Einträge gleich (selbe Minute, gleich viele Elemente), wurde die falsche geladen.
- Sind die Notizen eines Dokuments beschädigt, lässt sich gleich eine frühere Fassung laden.
- Datei während der Arbeit umbenannt, verschoben oder Stick abgezogen: Es wird gefragt, statt am alten Ort still eine neue anzulegen.

**PDF-Werkzeuge (App und PC):**
- Lesezeichen und Links führen nach dem Zusammenfügen, Aufteilen und Einfügen auf die richtige Seite, auch bei PDFs, die statt der Seite nur deren Nummer nennen.
- Formulare: Nur was du änderst, ändert sich, auch bei Mehrfachauswahl und mehreren Kästchen unter einem Namen. Ausgefülltes geht nicht mehr durch
  Danebentippen oder „Abbrechen“ verloren, erst wird gefragt.
- Bilder zu PDF am PC: Durchsichtiges wird mit „Dokument“ weiß statt schwarz, und mehrseitige TIFF-Scans kommen ganz hinein.
- Beschädigte PDFs, deren Inhaltsverzeichnis, Formularfelder oder Sprungziele im Kreis auf sich selbst zeigen, bringen PDF Canvas nicht mehr zum Hängen.
- Aufteilen in sehr viele Teile fragt vorher nach. Bricht es mittendrin ab, steht da, wie weit es kam.
- Eine kaputte oder gesperrte Datei unter mehreren wird genannt, der Rest der Auswahl bleibt.
- Exportierte Auszüge und Kopien ohne Notizen sind eigene Dokumente. Bisher öffnete sich stattdessen das ganze Skript.

### Neu in 0.45.0

**PC – neues Fenster:**
- Die Werkzeuge sitzen fest oben über die ganze Breite, statt als Band über der Seite zu schweben. Daneben stehen die Farben des Werkzeugs, hinter dem
  Knopf daneben alle seine Einstellungen; Seite und Zoom sind in derselben Leiste. Ob alles gespeichert ist, steht fest oben rechts neben den Tabs.
- Der Platz wird genutzt: In breiten Fenstern stehen zwei Seiten nebeneinander (Knopf ganz rechts, die Wahl bleibt gemerkt), links gibt es kleine
  Seitenbilder samt Notizen oder Inhalt und Lesezeichen (F4, Strg+B), und die Bibliothek geht über die ganze Breite. „An Breite anpassen“ bleibt, wenn
  sich das Fenster ändert.
- Bildlaufleisten zum Ziehen. Das Fenster kommt wieder da und so groß, wie es zuletzt war.

**PC – mit der Maus arbeiten:**
- Neues Werkzeug „Maus“ (V oder Esc), am Anfang gewählt. Ein zweiter Klick auf ein Werkzeug legt es weg und führt zur Maus zurück.
- Text der PDF mit der Maus markieren, dann kopieren oder in der Leiste als Markierung übernehmen; Doppelklick nimmt das Wort, Dreifachklick die Zeile.
- Notizen anklicken und verschieben, mit einem Rahmen mehrere wählen, Doppelklick öffnet zum Bearbeiten.
- Rechtsklick zeigt, was damit geht; Einfügen landet unter dem Mauszeiger. Mit gedrückter rechter Taste schiebt man weiter die Seite.
- Links anklicken: Inhaltsverzeichnis und Verweise der PDF springen genau an die Stelle, Webadressen öffnen im Browser, Alt+← geht zurück. Eine PDF
  kann darüber keine Programme oder Dateien starten.
- Am Tablet angelegte Links sind jetzt auch am PC zu sehen und gehen mit ihren Notizen mit. Bisher blieb beim Verschieben oder Löschen am PC eine
  leere antippbare Fläche zurück.

**PC – Bild und Tempo:**
- Text der PDF ist jetzt scharf. Bisher war er bei den meisten Vergrößerungen leicht verwaschen, vor allem mit Windows-Anzeige auf 125 %.
- Volle Seiten mit viel Handschrift rollen und beschreiben sich flüssig: Fertige Schrift wird nicht mehr bei jeder Bewegung neu gezeichnet.
- Nachtmodus: Beim Blättern blitzt es nicht mehr weiß auf.
- Geschlossene Dokumente geben ihren Speicher sofort frei.

**PC – Fehler behoben:**
- Entf und die Pfeiltasten wirken nur noch auf Gewähltes, das auch zu sehen ist. Bisher ließ sich nach dem Weiterrollen unbemerkt etwas auf einer
  anderen Seite löschen oder verschieben.
- Kommt beim Abgleich mit dem Tablet weiter vorn eine Seite dazu, bleibt am PC deine Seite im Bild. Fragen wie „Seite entfernen?“ gelten immer der
  Seite, um die es beim Fragen ging. Nach „Rückgängig“ steht eine gelöschte Seite gleich wieder vor dir.
- Esc oder ein Klick daneben schließt ein offenes Menü und tut sonst nichts. Bisher zeichnete der Klick mit dem Stift einen Punkt auf die Seite.

**App und PC:**
- Das Fenster „Update auf …“ zeigt lesbaren Text statt der Formatzeichen von GitHub (`##`, `**`). In der App ist er so kurz, dass „Installieren“ auch
  am Handy ohne Rollen zu sehen ist; gekürzt wird nur zwischen ganzen Sätzen oder Zeilen.

### Neu in 0.44.0

**Windows-Installer neu:**
- Auswahl beim Installieren: *Nur für mich* (ohne Administratorrechte) oder *Für alle Benutzer* in `C:\Programme`. Eine schon vorhandene Fassung
  wird im selben Ordner ersetzt; beim Wechsel zu „alle Benutzer“ wird die eigene danach entfernt.
- **Wichtig, falls 0.42.0 oder 0.43.0 in einen Ordner mit eigenen Dateien installiert wurde:** Deren Installer löscht beim Entfernen und beim
  Aktualisieren den ganzen Ordner, auch fremde Dateien. Bitte nicht von Hand entfernen, sondern die neue MSI darüber installieren – sie verhindert
  das. Im Vorgabeordner liegt nichts Eigenes, die Notizen sind immer woanders (`%APPDATA%\PDF Canvas`).
- Das eingestellte Programm für PDFs wird nicht mehr überschrieben; PDF Canvas steht unter „Öffnen mit“.

**Nichts geht verloren:**
- App: Was du tippst, wird schon währenddessen gesichert (nach einer kurzen Pause, spätestens alle 15 Sekunden). Bisher stand es erst nach „Fertig“
  oder beim Verlassen der App in den Notizen: Stürzte sie vorher ab, war es weg. Am PC war das schon so.
- App: „In Ordner kopieren“ und „Verschieben“ nehmen die Notizen immer mit. In der Kopie konnten sie fehlen, und ein eigenes Heft kam am neuen Ort leer an.
- App: Beim Entfernen aus der Bibliothek warnt sie auch dann, wenn die gespeicherte PDF oder der Server noch nicht alle Notizen hat. Wurde das Original
  gelöscht, landet die letzte Kopie im Papierkorb.
- App: Ist der Speicherort gelöscht, umbenannt oder gerade nicht da, steht das so da, mit „Speichern unter“. Nach dem Umbenennen lässt sich die Datei auch
  nach einem Neustart weiter beschreiben, und ein fehlender Ordner sieht nicht mehr aus wie ein leerer.
- App: Ohne Netz öffnete sich statt „Übung 1.pdf“ manchmal das gleichnamige Dokument eines anderen Fachs. Das Original aus dem Ordner zeigt jetzt auch
  neuere Notizen aus der annotierten Kopie daneben.
- App: Danebentippen wirft aufgenommene Fotos nicht mehr weg.
- PC: Strg+A beim Tippen wählte alle Notizen der Seite aus, die nächste Rücktaste löschte sie.
- PC: Kommt ein Abgleich mitten im Zeichnen oder Tippen, läuft der Strich weiter und das Feld bleibt offen (bisher ging der Strich verloren).
- PC: Notizen landen nicht mehr neben der Seite, wo man sie nie sieht.
- WebDAV: Nach einer abgelehnten Anmeldung versucht es nicht mehr jedes Dokument noch einmal (viele Server sperren sonst das Konto). Falsches Passwort und
  voller Speicher werden so genannt.

**Sicherheit (App und PC):** Mit den PDF-Werkzeugen entfernte oder abgetrennte Seiten steckten noch unsichtbar in der neuen Datei, wenn das Inhaltsverzeichnis
auf sie zeigte. Jetzt sind sie wirklich weg, samt ihren Überschriften, Formularwerten und Bildbeschreibungen. Wer so eine Datei weitergegeben hat und die
Seiten geheim halten wollte, sollte sie neu erstellen.

**Getippter Text – auf Tablet, PC und in der PDF gleich:**
- Gleichmäßige Buchstabenabstände. Neuer Text bricht überall an denselben Stellen um, und Markierungen darauf sitzen auch in der PDF richtig. Schon
  vorhandener Text behält Zeilen, Breite und Platz.
- Jedes Zeichen vom Bildschirm steht auch in der PDF: `∠`, `✓`, `⇒`, `∈`, `ℝ`, das Minus in `10⁻³`, in den Handschrift-Schriften auch `Ω`. Bisher stand
  dort „?“, „<“ oder „Ohm“. Emojis kommen als Bild mit. Der PC zeigt diese Zeichen jetzt auch auf dem Bildschirm (bisher oft nur Kästchen).
- Die Tab-Taste rückt ein (in Tabellen: nächste Zelle). In der App sprang sie bei angeschlossener Tastatur mitten im Text auf einen Knopf, und das
  Weitergetippte war weg; eingefügte Tabulatoren standen in der PDF als „?“.
- Langer Text und Felder am Rand bleiben auf der Seite. Der aufgeklappte Text einer langen Notiz lief bisher in einer Zeile über den Rand; beim
  Einbrennen und Drucken fehlte der Rest.
- Markierungen auf getipptem Text gehen mit ihren Wörtern mit (tippen, verschieben, andere Breite, Seite drehen) und verschwinden mit ihnen.
- Der Cursor landet da, wo man hintippt, auch neben einer kurzen Zeile oder in einer leeren Zelle. Pos1, Ende, Hoch und Runter folgen den Zeilen, Emojis
  werden nicht mehr geteilt.
- „Rückgängig“ bei offenem Textfeld nimmt nicht mehr zusätzlich den letzten Strich weg.

**Text markieren (App und PC):**
- Zieht man über das Ende einer kurzen Zeile hinaus, bleibt die Markierung in dieser Zeile. Bisher sprang sie in die längere darunter; am PC
  verschwand sie ganz.
- PC: geht jetzt wie in der App auch auf getipptem Text.
- App: Auf gedrehten Seiten markiert Antippen das ganze Wort, und kopierter, übersetzter oder vorgelesener Text heißt „Hallo“ statt „H a l l o“.

**Suche (App und PC):**
- App: Die Suche im Dokument findet auch getippten Text und Notizen. Bisher hieß es dort „Nichts gefunden“, nur der Text der PDF und die Handschrift
  zählten.
- App: Zieht man an der Trefferliste, geht die Tastatur zu; am Tablet verdeckte sie fast alle Treffer.
- App: Am Zeilenende getrennte Wörter („elektri-“ / „sche“) werden auch auf der Seite hervorgehoben, nicht nur in der Liste gezeigt.
- PC: findet wie die App auch getrennte Wörter, mehrere Wörter in beliebiger Reihenfolge sowie „fi“ und „µ“ in jeder Schreibweise.
- Bibliothek: Dateinamen mit Umlauten, die von einem Mac kommen, werden gefunden.

**App – Bedienung:**
- Beim Tippen bleibt die Seite ruhig und der Cursor immer zu sehen, auch herangezoomt, neben der Werkzeugleiste und in einer langen Notiz. Danach steht
  die Seite wieder da, wo sie war.
- Tabellen: Antippen trifft die Zelle statt der Linie daneben; beim Ziehen bleiben Linien und Griffe unter dem Finger.
- Tastatur: kommt nach Rückfragen wieder und geht jetzt auch in „Formular ausfüllen“ beim Antippen auf. Auf neueren Android-Versionen blieb sie manchmal
  weg, obwohl das Textfeld offen war. Umbenennen, Neuer Ordner, Gehe zu Seite: Antippen
  markiert den alten Text, Enter bestätigt.
- Seitenübersicht, Seitenauswahl und Bibliothek zeigen jetzt auch Text, Tabellen, Bilder und Graphen (bisher fehlten sie). Auch die Vorschau
  der PDF-Werkzeuge zeigt Handschrift und Formularinhalte, und eine eigene Vorlage behält ihre Handschrift.
- Angeschlossene Tastatur: Leertaste, Bild auf/ab, Pos1 und Ende blättern sofort. Bisher drückte die Leertaste den Menüknopf und dann dessen ersten Eintrag.
- Navigation → „Notizen“: Knöpfe und Liste liegen nicht mehr übereinander.
- „Bild hier“ landet an der gemeinten Stelle. Griffe kleiner Elemente liegen nicht mehr übereinander, beim Vergrößern bleibt die Gegenseite stehen, und eine
  flache Linie wird nicht mehr dick.
- Das Lasso lässt sich neben der Seite ansetzen und wählt auch eine einzelne Markierung aus. „Text markieren“ ins Leere getippt markiert nichts mehr.
- Durchsichtige Bilder werden weiß hinterlegt statt schwarz.

**PC – Bedienung:**
- Beim Tippen folgt das Fenster dem Cursor.
- Tabellen: Tab geht zur nächsten Zelle (am Ende in eine neue Zeile), Umschalt+Tab zurück. Eine leere Tabelle verschwindet nicht mehr beim Klick daneben.
- Drucken: jede Seite ganz auf dem Blatt, auch mit angebautem Rand.
- Zurück aus dem Dokument geht es im selben Ordner weiter. Ein abgeschaltetes Netzlaufwerk hält das Fenster nicht mehr an, und es passt auf kleine Bildschirme.
- Hinweise unten bleiben stehen (bisher verschwanden sie nach 1,5 Sekunden). Esc schließt die offenen Fenster.
- „Text markieren“ sitzt auch nach dem Drehen einer Seite und gleich nach dem Öffnen. Daumentasten der Maus und der zweite Klick eines Doppelklicks
  zeichnen nicht mehr.
- Notizen sehen am PC und in der PDF aus wie in der App (bisher ein gelbes Kästchen bzw. ein schwarzes Quadrat). Ein Klick in eine offene Notiz setzt
  den Cursor, statt sie zu schließen.
- Fetter Text ist gleichmäßig fett (bisher blieb mancher Buchstabe dünn).
- Rechner: Bei breiter Schrift lag der Hinweis unten über dem Knopf „Auf Seite“.
- „Abbrechen“, „Ja“ und die Dateiauswahl folgen der Sprache des Programms; Dateinamen werden immer als reiner Text gezeigt.
- Linux: Mehrere PDFs auf einmal öffnen („Öffnen mit“, .deb-Paket) startet das Programm nur noch einmal statt einmal je Datei.
- Linux: Eine PDF, die über eine Verknüpfung (Symlink) geöffnet wurde, wird beim Speichern in der Datei dahinter aktualisiert; bisher trat eine
  neue Datei an die Stelle der Verknüpfung und das Original blieb alt.

**PDF-Werkzeuge, Rechner und Graph (App und PC):**
- Zusammenfügen: Das Inhaltsverzeichnis des zweiten Skripts springt in das zweite, nicht in das erste. „Pro Blatt“ dreht das Blatt passend zu quer liegenden
  Folien. „Komprimieren“ verkleinert auch Bilder, die auf jeder Folie stehen.
- Formulare: Zeichen wie „č“ oder „Ω“ stehen im Feld; was sich nicht eintragen lässt, wird gemeldet. In der App gehen mehrzeilige Felder.
- Wasserzeichen und Seitenzahlen können jedes dieser Zeichen (bisher „?“).
- Rechner der App: „Kopieren“, STO und Rnd nehmen, was gerade dasteht, nicht das vorige Ergebnis. Die Anzeige von ‖ passt zur Rechnung (100‖100/2 sah aus
  wie (100‖100)/2). Der Löser hält Polstellen nicht mehr für Lösungen.
- Umrechner: „0.125 kg“ ist eine Kommazahl, kein Tausender.
- Graph: Beschriftungen liegen nicht mehr übereinander, die letzte Zahl einer Achse nicht mehr auf dem „x“ bzw. „y“. Nullstellen, die die Achse nur
  berühren, werden gefunden, und steile Kurven sind zu sehen.

### Neu in 0.43.0

Bitte auf **allen** Geräten aktualisieren: Der neue Schutz beim gleichzeitigen Schreiben wirkt erst, wenn Tablet und PC ihn haben.

**PC – neu:**
- Aussehen und Startseite wie die App: Kacheln mit Vorschau, Dokumente anheften, Ordner verknüpfen, schwebende Leisten, Hell/Dunkel/Wie System, Papierkorb, alles auch auf Englisch.
- Mehrere Dokumente als Tabs, zwei nebeneinander (Splitscreen); ein zweiter Doppelklick auf eine PDF öffnet sie im selben Fenster.
- Screenshots, Bilder und Text mit Strg+V einfügen; PDFs und Bilder ins Fenster ziehen.
- PDF-Werkzeuge wie in der App (Menü „PDF-Werkzeuge“), mit Vorschau; das Ergebnis ist immer eine neue Datei.
- Hinweis auf neue Versionen (Startseite, Menü „Hilfe“).

**PC und App – nichts geht verloren:**
- Zwei Geräte haben gleichzeitig geschrieben (eins ohne Netz) und das Sync-Programm lässt nur eine Fassung in der Datei: Bisher galten die
  Striche des anderen Geräts als gelöscht, oder die Datei wurde bei nachgehender Uhr still überschrieben. Jetzt merkt sich jeder Stand,
  aus welchen er entstanden ist, und beides wird zusammengeführt.
- Eine annotierte Kopie von jemand anderem wird nie zum Speicherziel; ein unbekannter Stand der Datei führt zu einer Frage statt zum Überschreiben.
- PC: Eine umbenannte oder verschobene PDF wird dort gespeichert, wo sie jetzt liegt (bisher entstand die alte Datei neu). Ist die annotierte Kopie weg,
  wird wieder gefragt, statt das Original zu überschreiben.
- PC: Lässt sich die PDF nicht schreiben (z. B. noch im Adobe Reader offen), sagt ein Fenster warum, mit „Nochmal versuchen“ und
  „Als Kopie speichern“ (bisher stand es nur klein in der Statuszeile). Auch ein gescheiterter Export oder Druck wird als Fenster gemeldet.
- Beim Zusammenführen: Wurde eine Seite auf einem Gerät gedreht und auf dem anderen beschrieben, dreht das Geschriebene mit; eine auf dem
  anderen Gerät geänderte Seitenreihenfolge bleibt.

**Sicherheit (PC, auch 0.42.0 betroffen):** Text aus einer PDF, vom Server oder aus Dateinamen, der mit `<html>` beginnt, wurde als HTML gedeutet.
Eine präparierte PDF konnte so unbemerkt eine Adresse im Netz abrufen, sobald man ihr Inhaltsverzeichnis öffnete. Solcher Text bleibt jetzt überall Text.

**PDF-Werkzeuge (App und PC):** gehen auch bei PDFs mit „Bearbeiten verboten“; „Seiten pro Blatt“ und „Seitengröße“ behalten Handschrift und Formularinhalte;
„Komprimieren“ lässt dünne Linien in Bildern stehen; Ergebnisse gelten als eigenes Dokument; „€“ im Passwort.

**Weitere Fehler:** Text markieren auf Seiten mit quer stehendem Text; Rechner-Ergebnisse liegen nicht mehr aufeinander; am PC: zweite sichtbare Seite blieb
manchmal leer, Abstürze beim Rückgängig während des Zeichnens, starker Zoom, Emoji löschen. Fehlermeldungen sind verständlicher (Passwort, kaputte oder gesperrte Datei),
englische Systemmeldungen als „Technischer Fehler“ gekennzeichnet.

### Neu in 0.42.0

**PC-Version für Windows und Linux** (erste Fassung, `desktop/`):
- PDF öffnen (Datei oder Nextcloud/WebDAV), zuletzt geöffnete Dokumente auf der Startseite.
- Alles Wesentliche der App: Stift/Textmarker (Breite), Text markieren/unterstreichen/durchstreichen/Welle, Formen und Schaltzeichen,
  Radierer, Lasso (verschieben, skalieren, kopieren, umfärben, löschen), Textfelder/Formeln/Code/Tabellen/Notizen (Formatierung aus
  der App bleibt beim Weitertippen), Graphen, Bilder, Ränder, Seiten einfügen/drehen/verschieben/entfernen, leeres Heft, Suche,
  Inhalt und Lesezeichen, Nachtmodus, Rechner wie in der App mit `plot`, Export in alle Formate der App, Drucken, Abdeckband und
  Markierungen verdecken, frühere Fassungen. Nicht am PC: Handschrift erkennen und Übersetzer (ML Kit nur Android).
- Speichern und Abgleich wie in der App – dieselben Programmdateien: Notizen in der PDF (inkrementell, Original bleibt),
  Notizen eines anderen Geräts werden eingearbeitet, fremd geänderte Dateien nie ungefragt überschrieben, WebDAV mit
  If-Match und Zusammenführen; ein Dokument kann nur in einem Fenster offen sein.
- Dunkles Aussehen wie die App, Symbole statt Text, Werkzeugfarben bleiben gespeichert.
- Pakete: Windows-MSI (für den eigenen Benutzer, Startmenü, „Öffnen mit“) und -ZIP (entpacken, starten), Linux `.deb` (Menü + „Öffnen mit“) und `.tar.gz`; Java ist enthalten.
- Geprüft mit echten App-PDFs (bytegleiche Notizen nach Hin und Zurück) und zwei/drei Geräten gegen einen WebDAV-Server.

**Android:**
- Sicherheit: Bildnamen aus Notizen vom Server werden nur als schlichte Dateinamen angenommen, die Herkunft einer PDF nur als
  echte SHA-256 – eine präparierte Datei kann nichts außerhalb des App-Ordners schreiben.
- Intern: ein paar Klassen in eigene Dateien verschoben, damit die PC-Version sie mitbenutzt (keine Verhaltensänderung).
- Große Fehlersuche (App und PC), behoben:
  - Frühere Fassung wiederherstellen: bekommt jetzt einen neuen Stand und wird hochgeladen – vorher konnte der nächste Abgleich
    sie durch die Fassung vom Server ersetzen.
  - Wurde die PDF in einem anderen Programm so geändert, dass sie nicht mehr sicher zu den Notizen passt (Seiten gedreht,
    umsortiert, Anmerkungen eingebrannt), fragt die App jetzt, statt beim nächsten Speichern still zu überschreiben.
  - Speicherorte ohne lesbares Dateiende: Änderungen von außen werden über Größe/Änderungszeit erkannt.
  - Vor dem ersten Holen der Notizen vom Server, vor „Diese hier behalten“ und vor dem Laden einer Sicherung wird gesichert;
    Sicherungen werden ganz geschrieben, bevor sie erscheinen; kaputte Notizen aus einer Datei werden nicht übernommen.
  - Zusammenführen: auf dem anderen Gerät umbenannte Lesezeichen bleiben umbenannt; neue Stände liegen nie hinter dem zuletzt
    abgeglichenen.
  - Hochladen der Notizen scheitert nicht nur am Netz (z. B. Anmeldung, Speicher voll): wird jetzt gemeldet.
  - Blättern: Seite blieb nach Stift/Tippen/Langdrücken verschoben; schnelles zweimaliges Wischen blätterte nur einmal;
    Dokumentwechsel während des Umblätterns öffnete die falsche Seite.
  - Formel antippen setzte den Cursor unsichtbar an den Anfang; Textbreite am linken Griff änderte die falsche Kante;
    gelöschte Auswahl ließ ihren Link zurück; ENG-Tasten sammelten unsichtbare Schritte.
  - Rechner: i, j, e, π, ans lassen sich nicht mehr belegen (die Belegung wurde still ignoriert – falsches Ergebnis).

### Neu in 0.41.3
- Blättern (↔ und ↕) zeigt immer nur eine Seite – auch auf hohen Handy-Bildschirmen, wo bisher Nachbarseiten mit im Bild waren.
- Ein Finger quer zur Blätterrichtung schiebt die Seite (↔: hoch/runter, ↕: links/rechts), zwei Finger schieben sie frei zum Schreiben.
- Gezoomt schiebt ein Finger bis zum Seitenrand, weiterziehen blättert um; die neue Seite kommt ganz. Rauszoomen springt zurück auf die ganze Seite (bisher blieb die Ansicht zwischen zwei Seiten hängen).
- „Blättern ↕“ gleitet jetzt wie ↔ Seite für Seite; Pfeiltasten blättern um.

### Neu in 0.41.2
- Lernmodus: Der Markdown-Export verrät zugedeckte Markierungen nicht mehr („[verdeckt]“); eine andere Farbe wählen deckt schon Aufgedecktes nicht wieder zu.
- „Farbe ändern“ färbt Textfelder ganz um, auch einzeln eingefärbte Wörter darin.
- Formen: Der Füllfarben-Wähler startet bei „Keine Füllung“ statt bei Blau.
- Rechner: Die angefangene Eingabe bleibt beim Schließen erhalten.
- Übersetzer: Ohne eigene Wahl übersetzt er in die andere Sprache als die App (deutsche App → Englisch, englische App → Deutsch). Die Schnelleingabe übersetzt erst, wenn du kurz nicht tippst.
- Text-Werkzeug: Größe bis 96 pt wie in der Textleiste.
- Design: Im E-Ink-Modus steht statt der wirkungslosen Auswahl ein Hinweis; gleiche Uhrzeit bei „Dunkel ab“ und „Hell ab“ wird angezeigt („wird nie dunkel“).
- Seiten-Manager: Das Seitenzahl-Schild folgt dem Design. PDF-Werkzeuge: Untertitel stimmt („Erst das Werkzeug, dann die PDF“).

### Neu in 0.41.1 (Fehlerrunde nach Prüfung)
- Bibliothek: Die Suche in getippten Notizen findet jetzt etwas (bisher immer „kein Treffer“).
- Bibliothek: Offline öffnet eine WebDAV-Kachel nicht mehr versehentlich ein gleichnamiges lokales Dokument.
- Bibliothek: Umbenennen einer Datei, die die Datei-App ablehnt, meldet den Fehler (statt still „nur in der Bibliothek umbenannt“ zu tun).
- Bibliothek: PDF-Werkzeug oder „Speichern unter“ übersteht jetzt einen Neubau der Activity (z. B. bei Speicherdruck), statt still verloren zu gehen.
- Papierkorb: Lässt sich eine Notiz nicht verschieben (Speicher voll), bleibt das Dokument in der Bibliothek – nichts liegt unsichtbar im Papierkorb.
- PDF-Werkzeuge: „Beschneiden“ trifft auf gedrehten Seiten (/Rotate 90/270) die richtigen Ränder; Seitenzahlen stehen dort waagerecht am gewählten Rand; Wasserzeichen stehen im eingestellten Winkel.
- Notizen: „Änderungen verwerfen“ merkt sich den neu geschriebenen Stand (Schnellweg beim nächsten Öffnen bleibt).
- Editor: Vorlesen überspringt keine Seite mehr, die zum Lesen länger braucht; ein überholter Sprachaufruf redet nicht mehr dazwischen; Seite weiterblättern wartet auf die richtige Antwort.
- Editor: „Mit anderer PDF/Seite verlinkt“ – Kontextmenü wird von Zurück und anderen Menüs jetzt mitgeschlossen.
- Elemente: Vorschau zeigt keine Verbindungsstriche zwischen getrennten Teilstrichen mehr; Markierungen in ausgewählten Textfeldern bleiben beim Speichern als Element erhalten.
- Tabelle: Nach dem Löschen einer Spalte steht der Cursor in der richtigen Spalte.
- Blättern mit Tastatur (Bild ↓/→): letzte Seitenreihe springt nicht mehr ans Reihenende.
- Seitenübersicht: Ziehen mit Auto-Scroll scrollt nicht mehr doppelt so schnell.
- Umrechner: Einheit passt nicht („5 kg in Meter“) sagt es jetzt auch auf Englisch; Zahlen werden je nach Sprache gelesen (1,500 vs. 1.500); sehr kleine/größte Werte erscheinen im Umrechner-Feld lesbar (nicht „1“); die Währungsumrechnung wartet auf alle Anfragen.
- Rechner: Ist 0 die einzige Lösung einer Gleichung, wird sie auch angezeigt.
- Vorlesen: eingefügte leere Seiten werden übersprungen statt das Vorlesen zu beenden.
- Englischer Modus: fehlende Texte ergänzt; Sprachkennungen werden korrekt gelesen (z. B. pt-BR).
- Bauteile: gradlew ist ausführbar, Übersetzungen vollständig (Test prüft jeden Text).

### Neu in 0.41.0
- Änderungen aus anderen Apps (z. B. Xodo) kommen sofort an: Beim Zurückwechseln übernimmt PDF Canvas sie automatisch, das Neue leuchtet kurz auf, unten „Rückgängig“.
- Unendliche Leinwand: „Zurück zum Inhalt“ jetzt unten links (weicht der Werkzeugleiste aus); Pfeile ‹ › springen zwischen getrennten Stellen mit Inhalt.
- Schnelleingabe: schlägt beim Tippen Befehle vor („umr“ → Umrechnen) und ergänzt Einheiten („5 km in mei“ → Meilen). Neuer Befehl Graph: „plot sin(x)“, „f(x) = x^2“ oder „2x+1“ setzt einen Graphen auf die Seite.
- Textauswahl: Vorlesen als Lautsprecher-Symbol, „Nachschlagen“ entfernt.
- Übersetzer: „Mit anderer App übersetzen“ entfernt.
- Englischer Modus: falsche Übersetzungen korrigiert (z. B. „Open PDF“), restliche deutsche Texte übersetzt.

### Neu in 0.40.0
- App auf Englisch: Einstellungen → Aussehen (oder Bibliothek) → „Sprache · Language“: Wie System, Deutsch, English. Zahlen und Datum passen sich an (1.5 statt 1,5).
- Übersetzer: eigenes Werkzeug wie eine Übersetzer-App (Sprache ▾ ⇄ Sprache ▾), übersetzt offline; Sprachpakete (Deutsch, Englisch, Französisch, Spanisch, Italienisch und rund 50 weitere) einmal laden. Markierten PDF-Text übersetzen: Übersetzen-Symbol in der Textauswahl.
- Schnelleingabe wie Raycast: leeres Feld zeigt Befehle (Übersetzen, Umrechnen, Rechnen, Konstanten); „Hand in Englisch“ übersetzt direkt; passt nichts, wird Übersetzen angeboten.
- Umrechner versteht jede Schreibweise (qm, m2, m^2, sq m, square meter, Kubikmeter, cbm …), alle SI-Vorsätze (pm, nm, Gm, Megawatt …), ganze Sätze („wie viele Meilen sind 5 km“, „convert 5 km to miles“) und Rechnungen im Betrag („10:4 m in cm“). Neue Einheiten: Daten (B, kB, GB, KiB, bit), Kraft, yd, acre, Gallone, Unze, Woche, Monat, Jahr, kcal, Seemeile, Lichtjahr.
- Rechner: „:“ rechnet als geteilt.
- Blättern: Einstellungen → Seiten & Blättern: Scrollen, Blättern ↕ oder Blättern ↔ (wie Folien, ganze Seite im Bild).
- Unendliche Leinwand: Knopf „Zurück zum Inhalt“, wenn das Geschriebene aus dem Bild ist.
- Frühere Fassungen: erst ansehen – das Dokument zeigt die Fassung zum Durchscrollen, oben „Zurück“ oder „Wiederherstellen“.
- Erkennen lernt vorsichtig aus deinen Korrekturen (erst nach mehrfacher gleicher Korrektur, abschaltbar und löschbar); neues Erkennen-Symbol.
- Einstellungen neu gegliedert mit klaren Beschriftungen.

### Neu in 0.39.1
- Umrechner im Rechner neu und übersichtlicher, umschaltbar „Tasten | Tastatur“ wie der Rechner:
  - Tasten: Größe als Auswahlfeld statt 15 Chips, Wert und Ergebnis mit Einheit ▾, ⇅ tauscht, die übrigen Einheiten nur auf „Alle Einheiten anzeigen“. Neue Größe „Währung“ mit EZB-Kursen.
  - Tastatur: frei tippen („100 usd in chf“, „5 km in mi“), Ergebnis schon beim Tippen, Vorschläge für Einheiten, die letzten Umrechnungen zum Antippen.
- Rechner wieder wie vorher: die Schnelleingabe-Leiste oben ist weg (die Schnelleingabe über den Blitz-Knopf bleibt).
- Kursdatum im deutschen Format.

### Neu in 0.39.0
- Schnelleingabe wie Raycast: neuer Blitz-Knopf in der Leiste (und Strg+Leertaste). Tippen und sofort sehen – Rechnung, Umrechnung samt Währung („12 $ in €“, „100 km/h in m/s“), Konstanten („planck“, „licht“) und Funktionen. Antippen setzt das Ergebnis auf die Seite, das Symbol daneben kopiert, Enter nimmt das oberste. Dasselbe Feld steht im Rechner ganz oben.
- Rechner: der Reiter „Konstanten“ hat ein Suchfeld; im Tastatur-Modus erscheint eine Umrechnung schon beim Tippen.
- Nach jedem automatischen Speichern (Verlassen, Schließen, alle 10 min) kurz unten: „„Name“ als PDF gespeichert“.
- Speicher-Status stimmt: wartet das Speichern auf deine Entscheidung (Datei woanders geändert), steht dort „PDF wartet“ mit orangem Punkt statt „PDF folgt“. Bewusst „nur in der App behalten“ ist kein Alarm mehr.

Große Fehlersuche Speichern, Export und Notizen (zwei Prüfrunden, auf dem Tablet getestet, auch mit Xodo) – behoben:
- Notizen eines anderen Geräts in der gespeicherten PDF wurden übergangen und beim nächsten Speichern überschrieben (beim Weiterschreiben hier, oder wenn die eigene PDF über einen Dateimanager geöffnet wurde). Jetzt werden beide Stände zusammengeführt.
- „Original überschreiben“ prüft, ob die Datei seit dem Öffnen woanders geändert wurde (z. B. in Xodo am PC) und fragt dann.
- Tab schnell geschlossen und wieder geöffnet: neue Striche fehlten in der PDF, obwohl „gespeichert“ angezeigt wurde.
- Neue Zieldatei („Speichern unter“, neuer Ordner): kein falsches „woanders geändert“ mehr, das automatische Speichern dorthin blieb sonst still aus.
- Abgebrochenes Speichern (App beendet, Akku): nach dem Nachholen galt die eigene Datei als fremd, gelöschte Striche kamen zurück.
- Notizen-Upload zum WebDAV-Server: ein Netzfehler zählte als Erfolg – jetzt wird es später erneut versucht. Neuere Notizen vom Server markieren die PDF im Gerät als neu zu schreiben.
- Bibliothek: „Kopieren“ in einen Ordner machte eine Kopie ohne Notizen zum Speicherziel; aus dem Papierkorb Geholtes galt als gespeichert; WebDAV-Ordner umbenennen/löschen ließ das Speichern der Dokumente darin scheitern.
- Speichern nach einem Neustart der App während der Dateiauswahl; fehlgeschlagenes Speichern aus dem Schließen-Dialog fragt beim nächsten Zurück wieder.
- Bilder-ZIP, Text- und Web-Export einer Seitenauswahl tragen die echten Seitennummern.

### Neu in 0.38.0
- Umrechnen wie Raycast im Rechner (Tastatur): frei tippen „12 $ in €“, „12 dollar to euro“, „100 euro in pfund“, „5 km in mi“, „100 °F in °C“, „3 stunden nach minuten“, „1000000 mm2 to m2“, „20 % von 80“ – deutsch und englisch. Währungen mit den Tageskursen der EZB (einmal Internet, danach letzter Kurs offline). „Auf Seite“ setzt die Umrechnung ein.
- Erkennen (Lasso → Erkennen): oben wählbar Automatisch · Text · Formel – Text liest nur Schrift, Formel bevorzugt Rechnungen/Brüche/Wurzeln; die Wahl bleibt gemerkt.
- Export: „Mit dabei“ – Handschrift, Textmarker, Markierungen, Text, Formen, Abdeckband, Bilder einzeln abwählbar (PDF exportieren und Exportieren als …); der Dateiname sagt, was fehlt.
- Reihenfolge der Stifte, Textmarker, Markierungen und Unterstreichungen im Ausklappmenü: Farbe halten und an die neue Stelle ziehen (statt Knöpfen).
- Angetippte Text-Markierung/Unterstreichung: neues Farb-Symbol zum Umfärben. „Farbe ändern“ in der Auswahl kennt jetzt auch das Abdeckband.
- Speichern: „Neben dem Original speichern“ legt „… annotiert.pdf“ direkt neben die PDF (verknüpfte Ordner ohne Nachfrage, sonst öffnet der Speichern-Dialog gleich in deren Ordner).

### Neu in 0.37.5
Zweite Fehlersuche (Text/Tabellen/Navigation/Rechner, WebDAV/Xodo-Abgleich, Gegenprüfung der letzten Fixes) – behoben:
- Fremde annotierte Kopie: der Schutz vor dem Überschreiben griff doch nicht (die App hielt die Datei schon beim Öffnen für die eigene) – jetzt zählt nur, was die App selbst gespeichert hat.
- Ungesicherter Stand ging verloren, wenn das Wiederöffnen abgebrochen wurde.
- Bearbeitetes Textfeld: die ausgeblendete alte Fassung ließ sich antippen – das Feld wurde dann verdoppelt.
- Notizen und Textfelder auf gedrehten Seiten wanderten bei jedem Einlesen einer anderswo geänderten PDF um ein Stück.
- WebDAV: auf dem Server gelöschte Notizen-/PDF-Datei blockierte das Hochladen dauerhaft; „Als Kopie daneben“ überschrieb eine schon vorhandene fremde „… annotiert.pdf“ ohne Nachfrage; große Notizen galten als „unlesbar“; ab- und wieder angemeldet waren alle Dokumente nicht mehr verknüpft; Server mit vollen Adressen in der Ordnerliste; doppelter Abgleich kurz hintereinander.
- Hängender Server hält das Speichern der PDF nicht mehr auf.
- Xodo: Stempel/Kommentare werden auch erkannt, wenn zugleich alle eigenen Anmerkungen gelöscht wurden.
- Rechner: „Auf Seite“ setzte bei einer fehlerhaften Eingabe das vorige Ergebnis ein; zweimal AC (auch nach DEL halten) löschte unbeabsichtigt den ganzen Verlauf; ENG auf eine nicht gerechnete Eingabe; STO blieb über andere Tasten hängen; winzige Rundungsreste zählten als komplexe Zahl.
- Splitscreen: Suche sprang im falschen Fenster; Inhaltsverzeichnis überschrieb einen inzwischen gewählten anderen Reiter; seltener Absturz in Handschrift-Suchtreffern.
- Tabelle 1 × 1 verschwand beim Fertig (jetzt mindestens zwei Zellen).
- Aufräumen bei kaputter Bibliotheksliste gibt keine Ordnerrechte benutzter Dateien mehr frei.

### Neu in 0.37.4
Große Fehlersuche (Editor, Bibliothek/Export/Rechner, letzte Änderungen) – behoben:
- Absturz, wenn ein Upload/eine Ordnerauswahl erst nach dem Schließen des Editors fertig wurde.
- Absturz bei sehr langer Seitenzahl in „PDF aufteilen“; Hänger bei riesigem Seitenbereich im Seiten-Feld.
- Graph mit riesigen Werten (z. B. 1e17 + x) hing endlos – auch beim Zeichnen der Seite mit dem Graph.
- Seiten-Übersicht: Vorschaubilder nach Rückgängig/Wiederholen aktualisiert; Drehen mit Notizen im Rand sagt jetzt, warum es nicht geht.
- Rechner: sin, cos, tan usw. mit komplexer Zahl melden einen Fehler statt still falsch zu rechnen.
- Neue PDF im Ordner, wenn der Name dort schon existiert: wird angelegt und geöffnet (mit Hinweis) statt „fehlgeschlagen“.
- Reine Text-Markierungen ausgewählt: der Finger schiebt die Seite statt zu malen.
- Lineal bleibt stehen, wenn die Leinwand nach links/oben wächst oder ein linker Rand dazukommt.
- Auswahl nur angetippt: verrutscht nicht mehr und erzeugt keinen Rückgängig-Schritt.
- Werkzeug gewählt, während die Stifttaste gehalten wird: die Wahl gilt danach. Stifttaste „Textmarker“ malt immer als normaler Textmarker.
- „Zurück zum vorigen Werkzeug“ kennt den Smart-Marker; Taste M wählt den normalen Textmarker.
- Aus der Leiste entfernte Werkzeuge kommen nicht mehr von selbst zurück.
- Zu wenig Speicher beim Öffnen meldet nicht mehr „Notizen unlesbar“; fremde annotierte Kopie wird auch beim zweiten Öffnen nicht Speicherziel; nach einmal kaputter Bibliotheksliste wird wieder aufgeräumt (Papierkorb, Zwischendateien); ein ungesicherter Stand überschreibt keinen später zusammengeführten mehr.

### Neu in 0.37.3
- Smart-Marker als eigenes Werkzeug (Symbol: Textmarker mit „A“): auf PDF-Text aufgesetzt markiert er den Text live wie „Text markieren“, daneben malt er frei. Eigene Farbe und Breite.
- Textmarker malt wieder nur frei, „Text markieren“ ist zurück in der Leiste (0.37.1 hatte es herausgenommen).
- Leiste bearbeiten bei „Ein Knopf“: Stifte, Textmarker, Markieren und Unterstreichen stehen je als eine Kachel; die Farben verwaltet man im Ausklappmenü des Knopfs – dort jetzt auch „Nach vorn / Nach hinten“.

### Neu in 0.37.2
Runde gegen Datenverlust (gezielte Prüfung aller Speicher-, Abgleich- und Exportwege):
- Wurde die gespeicherte PDF von einem anderen Programm neu geschrieben, überschreibt die App sie nicht mehr still, sondern fragt beim Speichern.
- Eine fremde annotierte Kopie derselben Vorlage (z. B. von Kommilitonen) wird nicht mehr zum Speicherziel – ihre Notizen werden nicht mit den eigenen überschrieben.
- Zu wenig Arbeitsspeicher beim Öffnen gilt nicht mehr als „Notizen unlesbar“; beim Laden einer früheren Fassung wird die jetzige vorher gesichert.
- Nur-WebDAV: ein fehlgeschlagener Upload gilt nicht mehr als gespeicherter Stand (sonst konnte ein späteres Zusammenführen nie hochgeladene Striche löschen).
- Zusammenführen zweier Geräte: wird eine Seite auf einem gelöscht und auf dem anderen weiterbeschrieben, bleibt sie samt Notizen; Seitenlinks zeigen nach dem Umnummerieren auf die richtige Seite.
- Nachgeholtes Speichern nimmt den neuesten Stand, auch wenn das Dokument inzwischen wieder geöffnet wurde.
- Splitscreen: neu Laden im einen Fenster verwirft nicht mehr den Text, der im anderen getippt wird.
- App gleich nach dem Schreiben weggewischt: die letzten Striche werden jetzt noch fertig gesichert.
- Zu wenig Speicher beim Speichern bringt die App nicht mehr zum Absturz.
- Ließen sich Notizen nicht sichern (Speicher voll), geht dieser Stand beim Schließen und Wiederöffnen nicht mehr verloren.
- „Verwerfen“ legt den verworfenen Stand unter „Frühere Fassungen“ ab.
- Unlesbare Bibliotheksliste: das Aufräumen räumt dann keine Notizen mehr als „verwaist“ weg.
- Am PC geänderter Text eines Textfelds: Tabellen-Stil und Breite bleiben; verschwinden nur wenige App-Anmerkungen aus der PDF, werden die Notizen nicht mehr gelöscht.

### Neu in 0.37.1
- Textmarker ist jetzt ein Werkzeug für beides: auf PDF-Text aufgesetzt markiert er den Text live Zeichen für Zeichen (wie „Text markieren“, in der Markerfarbe), daneben malt er frei. „Text markieren“ ist deshalb aus der Leiste genommen (im Leisten-Katalog weiter zu finden).
- „Text erkennen“ wird pro Textmarker gespeichert, nicht mehr für alle gemeinsam.
- Behoben: Papier je Randseite ging beim Speichern verloren, wenn sich sonst nichts an der Seite geändert hatte; beim Zusammenführen mit einem anderen Gerät wurde es nicht übernommen.
- Behoben: Stifttaste „Normal schreiben“ war nach dem Neustart wieder Radierer.
- Leinwand: Punktpapier bremste beim Zoomen stark (Muster wurde über die ganze Leinwand gezeichnet); Schwung in Richtung Rand ließ den Inhalt springen; Rückgängig konnte den gewachsenen Platz wieder verkleinern; Ausschnitt-Export enthielt unsichtbar alles außerhalb des Ausschnitts – jetzt nur noch den Ausschnitt.
- Graph: nach Löschen und Neuanlegen einer Funktion bekamen zwei Funktionen dieselbe Farbe (Tabelle zeigte falsche Namen / „?“).

### Neu in 0.37.0
- Unendliche Leinwand (Neu / Öffnen → „Unendliche Leinwand“): Papier ohne Seitengrenzen, wächst beim Schieben in jede Richtung mit (bis etwa 7 m je Richtung), alle Werkzeuge wie gewohnt. Bleibt in der App – beim Schließen wird nicht nach einem Speicherort gefragt.
- Leinwand exportieren (Menü → „Leinwand exportieren …“): alles mit Inhalt oder genau der sichtbare Bereich, als PDF (eine große Seite oder A4-Blätter, leere Blätter fallen weg) oder als PNG-Bild.
- Rückgängig auf der Leinwand nimmt nur Striche zurück, nicht den schon gewachsenen Platz (die Ansicht springt nicht).

### Neu in 0.36.3
- Karo verschwand beim Zoomen weiterhin (vor allem nach starkem Hinein- und wieder Herauszoomen, im Rand): Das Grafiksystem gibt eine Weile nicht gezeichnete Muster frei, die App nahm sie dann leer wieder her. Jetzt wird so ein Muster neu aufgenommen – gilt auch für die Tinten-Kacheln.
- Eingeklappte Werkzeugleiste frei an jeder Kante platzierbar: am Griff ziehen und loslassen, sie rastet an Anfang, Mitte und Ende ein (sonst bleibt sie, wo man sie hinzieht) und merkt sich den Platz. Aufgeklappt sitzt sie wie gewohnt.

### Neu in 0.36.2
- Umrechner: Länge, Fläche (mm² … m², a, ha, km²), Volumen (ml, l, cm³, m³ …), Masse, Zeit, Geschwindigkeit und Druck stehen jetzt vorne.
- Kurz gesetzter dicker Punkt oder kurzer Strich wird nicht mehr zum Kreis: Formen werden erst ab einer sichtbaren Größe erkannt, und das Halten zählt nur, wenn der Stift wirklich stillsteht.
- Karo verschwand bei manchen Zoomstufen (z. B. im rechten Rand), bis man wieder bewegt hat – behoben.
- Lineal: wer gegen die Kante drückt und dabei auf dem Lineal aufsetzt, zeichnet jetzt genau an der nächsten Kante entlang (vorher wurde nur knapp neben der Kante eingerastet).
- Rand & Papier: Papier jetzt auch je Randseite (Ganz, Links, Oben, Rechts, Unten) – auf der Seite, beim Speichern und im PDF-Export.
- Stifte mit Tasten: Taste 1 und Taste 2 einstellbar (Einstellungen → Gesten): Radierer, Textmarker, Text markieren, Auswahl oder normal schreiben. Taste halten, aufsetzen – nach dem Abheben ist wieder das vorige Werkzeug dran.
- Graph-Wertetabelle neu: richtige Tabelle mit Tabs Werte, Nullstellen, Extrema (Hoch-/Tiefpunkt), Wendepunkte und Schnittpunkte (mit „f = g“), alles im sichtbaren Bereich.

### Neu in 0.36.1
- Werkzeugleiste: eingeklappt verschoben und dann wieder aufgeklappt, lief sie über den Bildschirmrand (Griff und Knöpfe weg) – passt jetzt in jeder Lage. Eingeklappt rückt der Menü-Knopf wieder an seinen Platz.
- Tippen mit 3 oder 4 Fingern: jetzt auch Textmarker, Text markieren, Unterstreichen, Auswahl, Ausschnitt, Text, Formen und Abdeckband – wie beim Radierer: nochmal tippen wechselt zurück zum vorigen Werkzeug.
- E-Ink Schwarz-Weiß: keine bunten Farben mehr – Farben stehen als Wort da („Farbe: Gelb“), die Farbwahl ist eine Liste mit Namen, Stifte in der Leiste und die Vorschau in unterscheidbaren Grautönen. Gewählt wird weiter die echte Farbe (Export, andere Geräte).

### Neu in 0.36.0
- Notiz als eigenes Werkzeug in der Leiste (neben Tabelle): antippen, auf die Seite tippen, schreiben.
- Werkzeugleiste zeigt die Einstellung gleich im Symbol: Unterstreichen wellig (Wellenlinie), Formen gestrichelt (auch im Formen-Raster).
- Wellig ist jetzt pro Unterstreich-Vorlage (wie die Farbe) – z. B. „rot gerade“ und „blau wellig“ nebeneinander.
- Wellige Unterstreichung ist eine runde Welle statt Zickzack (Seite und gespeicherte PDF).
- Textleiste: passt alles nebeneinander (Querformat), eine Zeile; sonst zwei (oben Art/Schrift/Breite/Fertig, darunter Farbe/Größe/Formatierung). Farbkreis wird nicht mehr abgeschnitten; dreht man beim Schreiben, passt sich die Leiste an; seitlich weiterschiebbare Zeilen sind am Rand ausgeblendet.
- Tastatur kommt in jedem Eingabefeld im Editor (Graph, Rechner im Tastatur-Modus, Umrechner, Schieberwerte) – aber nur nach Antippen, nicht wenn der Fokus von selbst weiterrutscht.
- Graph-/Rechner-Fenster rücken bei offener Tastatur nach oben (und werden notfalls kürzer), statt unter der Tastatur zu liegen.
- „Gehe zu Seite“ und andere Fenster springen bei offener Tastatur nicht mehr hin und her und liegen ganz über der Tastatur.
- Langes Drücken auf ein Element: nur noch ein Menü (die Auswahlleiste kommt danach).
- Auswahlleiste liegt nicht mehr unter der Werkzeugleiste.
- Zurück-Taste hebt erst eine Auswahl auf, statt das Dokument zu verlassen.
- Statusleiste im Editor standardmäßig ausgeblendet (Einstellungen → Ansicht).
- Stiftdruck kalibrieren: die Druckstärke dort gilt für alle Stifte; einzeln nachstellen geht im Stift unter „Bearbeiten“.
- Begrüßung: Hell/Dunkel/Wie Android mit eigenen Symbolen.
- Smarter Textmarker: ein Textmarker-Strich auf einer Textzeile wird zur sauberen Text-Markierung, sonst bleibt er ein freier Strich (abschaltbar im Textmarker: „Text erkennen“).
- Ausrichtung (Einstellungen → Ansicht): Automatisch, Immer quer oder Immer hochkant – liegt das Tablet flach, startet die App so nicht mehr hochkant.
- Dokument-Menü während der Textbearbeitung: schließt erst das Textfeld ab (war halb hinter der Tastatur abgeschnitten).
- Menü-Knopf immer oben links; steht die Leiste links, sitzt er oben rechts (Seitenzahl entsprechend unten rechts) statt halb eingerückt.
- Farbwahl überall gleich: Zeile „Farbe ●“ (bzw. Rand, Füllung, Linienfarbe, Papierfarbe, Akzentfarbe, Ordnerfarbe), dahinter derselbe Farbwähler mit Hex, Farbring und Vorgaben – auch bei Leiste oben/unten (dort war es bisher eine Farbreihe). Knopf „Eigene Linienfarbe“ entfällt.
- Bibliothek: beim Aufklappen von „Neu / Öffnen“ kommt die Statusleiste nicht mehr herunter.
- Handy quer: keine Vollbild-Eingabe der Tastatur mehr (verdeckte Seite und Textleiste); Textleiste dort einzeilig, damit man sieht, was man schreibt.
- Leiste links: das Dokument-Menü geht auf der Seite des Menü-Knopfs (rechts) auf.
- Tastatur bleibt offen beim Wechsel zum nächsten Feld (Weiter/Tab) und kommt auch nach langem Antippen eines Felds.
- Graph-/Rechner-Fenster bleiben bei offener Tastatur über ihr, auch wenn sich der Inhalt ändert (neue Funktion, Fehlermeldung) – und kehren danach an ihren Platz zurück.
- Ausrichtung gilt sofort in Bibliothek und Dokument (auch wenn sie im anderen geändert wurde).
- Auswahlleiste wählt oben/unten passend zu ihrer Lage neben der Werkzeugleiste.
- Papier: der Farbpunkt zeigt die gewählte Farbe sofort.
- Werkzeugleiste: passt nicht alles hinein, zeigt ein leichter Verlauf am Rand, dass es per Wischen weitergeht (kein Pfeil).
- Wort antippen (Markieren/Unterstreichen): es wird nur markiert – Griffe und Löschen kommen erst, wenn man die Markierung danach antippt.
- Leiste über einer angetippten Markierung: welche Arten an sind (Markieren, U, wellig, S), zeigt eine umrandete Kachel – auch beim gelben „A“.

### Neu in 0.35.9
- Unterstreichen wellig: im Unterstreichen-Werkzeug „Wellig“ einschalten, oder an einer angetippten Markierung den Knopf mit der Wellenlinie. In der gespeicherten PDF eine echte Wellenlinie (Squiggly), auch aus anderen Programmen so übernommen.
- Formen gestrichelt: im Formen-Werkzeug „Gestrichelt“, für schon gezeichnete Formen lange drücken → „Gestrichelt“ / „Durchgezogen“. Auch in der gespeicherten PDF gestrichelt.
- Gespeicherte PDF: Textmarker und halbdurchsichtige Stifte sehen in anderen Programmen (Acrobat, Browser …) wieder so kräftig aus wie in der App – die Deckkraft wurde bisher doppelt angewendet.
- Stiftdruck kalibrieren: Liegt der Handballen zuerst auf, zählt trotzdem der Stift (bisher wurde der Ballen gemessen bzw. „mit dem Stift schreiben“ gemeldet).
- Frühere Fassungen: Die App sichert die Notizen jetzt automatisch – den Stand beim Öffnen und beim Bearbeiten alle 30 Minuten (zusätzlich wie bisher vor dem Ersetzen durch eine andere Fassung). Es bleiben die neuesten 5, je Tag eine (2 Wochen) und je Woche eine (8 Wochen), höchstens 40 MB je Dokument; bei weniger als 200 MB freiem Speicher wird nicht automatisch gesichert.
- Lassen sich Notizen nicht lesen, bietet die Fehlermeldung gleich die früheren Fassungen zum Laden an.
- Fehler behoben (aus einer Prüfung der ganzen App):
  - Markierungen in Textfeldern gehen beim Ausschneiden/Einfügen und beim Ziehen ins andere Fenster nicht mehr verloren, wandern beim Verschieben eines bearbeiteten Textfelds mit und verschwinden mit dem gelöschten Feld.
  - Tabellen: „Spalte nach rechts“ in der letzten Spalte und „Zeile/Spalte löschen“ bei nur einer Zeile/Spalte verschieben keine Füllungen und Breiten mehr.
  - Rechnen mit „=“: kein Absturz mehr, wenn das Fenster oder Dokument vor dem Ergebnis geschlossen wird.
  - Bild-/Tasten: Bild ab, Leertaste und Pfeil rechts blättern auch bei 2–3 Spalten zur nächsten Reihe; Taste T schaltet die Tabelle aus.
  - Abdeckband: Washi/Haftnotiz bleibt gespeichert.
  - Rechner-/Graph-Fenster: kein wachsender Speicherverbrauch mehr bei häufigem Öffnen.
  - Nextcloud: große Notizen werden auch bei langsamer Verbindung geladen (bisher Abbruch nach 5 Sekunden).
  - PDF-Werkzeuge: Scheitert das Speichern am Ziel, wird das Ergebnis nicht mehr gelöscht.
  - Entfernen: Die einzige Kopie einer eigenen PDF wird nicht gelöscht, wenn sie (Speicher voll) nicht in den Papierkorb kommt.
- Nextcloud-Abgleich sicherer:
  - Eine am PC geänderte PDF gilt nicht mehr still als bekannt, wenn ein anderes Gerät gerade Notizen hochgeladen hat – das nächste Speichern fragt bzw. führt zusammen, statt die PC-Änderung zu überschreiben. (Solange ein Gerät noch eine ältere App-Fassung hat, kann die Frage „zwei Fassungen“ dafür öfter kommen.)
  - Umbenennen/Verschieben in der App nimmt die „annotiert“-Kopie mit; Notizen, die noch im alten Ordner neben der Datei lagen, werden danach zentral hochgeladen statt still liegen zu bleiben. Wird die Kopie selbst umbenannt, fragt das nächste Speichern neu, wohin.
  - Aus dem Papierkorb geholte Nextcloud-Dokumente gleichen wieder ab; aus Ordnern geöffnete Dateien öffnen sich nach dem Wiederherstellen wieder (die Freigabe wird erst beim endgültigen Löschen abgegeben – gilt für ab jetzt entfernte Dokumente).
  - Notizen-Upload und PDF-Upload laufen nie gleichzeitig: kein falsches „zwei Fassungen“ kurz nach dem Speichern.

### Neu in 0.35.8
- Angetippte Markierung: U, S und Markieren kommen an derselben Stelle **dazu** statt die vorhandene Art zu ersetzen; schon vorhandene Arten sind hervorgehoben, nochmal tippen nimmt sie weg.
- Formen: Die Füllfarbe wählt man auf derselben Seite wie den Rand (Hex, Farbring, Vorgaben).
- Papierkorb: „Papierkorb leeren“ (mit Rückfrage).

### Neu in 0.35.7

- Die Systemleiste bzw. ein schwarzer Balken oben kommt nicht mehr mit herunter, wenn ein Panel oder Menü aufgeht (Statusleistenfarbe im Vollbild transparent).
- Textleiste (Text-Werkzeug) steht über der Tastatur, auch bei ausgeblendeter Statusleiste.
- Textmarkierung antippen: Kopieren steht links neben Löschen.
- Markierungen über mehrere Zeilen nehmen die Einrückung am Zeilenanfang nicht mehr mit.
- Formen mit Füllung zeigen die Füllung im Symbol der Leiste und im Formen-Raster.
- Panels und Dialoge öffnen sich, ohne dass die Systemleiste kurz herunterkommt (der Fokus wird erst nach dem ersten Zeichnen übernommen).
- Leiste oben: Der Menü-Knopf (☰) sitzt links neben der Leiste, nicht darunter oder dahinter; die Leiste endet vor dem Rand. Das ☰-Menü öffnet links unter der Leiste, scrollt bei wenig Platz und deckt die Leiste nicht ab.
- Rechner: Anzeige mit festen Zeilenhöhen und etwas kleiner – Tasten und Größe springen nicht mehr (Verlauf über der Rechnung zeigt die letzte Rechnung).

### Neu in 0.35.6

- Das Aufklapp-Menü (☰ und die anderen Aufklappfenster) geht nicht mehr bis ganz nach oben, sondern lässt oben Platz; die Werkzeugleiste bleibt dadurch sichtbar.

### Neu in 0.35.5

- Oben kein leerer Streifen mehr: Bibliothek und Editor reichen bis ganz nach oben (bei „Statusleiste ausblenden“); auf Geräten, die ihre Kamera melden, weicht der Inhalt ihr aus.
- Handschrift-Formeln: eine kleine Hochzahl (² ³), die oben über dem Rand des Zeichens davor hängt, wird als Hochzahl erkannt; bei 10⁻² gehört das Minus zur Hochzahl.

### Neu in 0.35.4

- „… löschen“ ist in allen Stift- und Markierungs-Panels immer rot (vorher grau, wenn nur eine Variante übrig war).

### Neu in 0.35.3

- Überall gleich: kein ✕ mehr in Werkzeug-Panels und Popup-Menüs (Tippen daneben schließt); „… löschen“ steht bei Stiften, Textmarkern, Markierungen und Unterstreichungen immer da; in der Leiste für ausgewählten PDF-Text sind Kopieren und Löschen Symbole, das Löschen wie bei Objekten ganz rechts.
- Abdeckband-Panel: kürzer, ohne langen Hinweistext. „Textmarkierungen verdecken“: bei mehreren Markierfarben wählbar, ob alle oder nur eine Farbe verdeckt wird.
- Lasso: „Wählt aus“ wie beim Radierer (Stift, Textmarker, Formen, Abdeckband, Text, Markierungen, Bilder).
- Formen-Werkzeug: ein ausgewähltes Rechteck oder eine Ellipse lässt sich auch von innen anfassen und verschieben, wie ein Text.
- Textleiste (Text und Tabelle): immer zwei saubere Zeilen – oben Art, Schrift, Größe, Farbe und „Fertig“, darunter alle Werkzeuge; nichts bricht mehr schief um.

### Neu in 0.35.2

- Formen-Werkzeug: ein Tipp mit dem Stift, auch wenn er leicht wackelt (bis ca. 10 dp), wählt die Form darunter aus; vorher zählte ein wackelnder Tipp als neues, winziges Rechteck. Neu entsteht ein Rechteck erst beim Ziehen.
- Rechner: zweimal „AC“ hintereinander leert das ganze Display (Verlauf und Ans-Kästchen), nicht nur die Eingabe; Variablen bleiben.
- Auswählen per Tipp ist großzügiger: die Trefferfläche um Linien und Formen ist größer (im Formen-Werkzeug noch mehr), auch ein Tipp ins Innere eines leeren Rechtecks oder einer Ellipse wählt sie aus.
- Getippter Text: Antippen wählt ihn aus, noch einmal antippen (Doppeltipp) öffnet ihn zum Schreiben mit Cursor und Tastatur – mit Finger und Stift, in jedem Werkzeug; ein leichtes Wackeln verschiebt ihn dabei nicht.
- Textleiste (Text bearbeiten): nutzt die Bildschirmbreite bis zur Werkzeugleiste an der Seite; Formatierung, Liste und Sonderzeichen (Ω) stehen in einer Zeile.

### Neu in 0.35.1

**Datenverlust vorgebeugt**
- Entfernen eines eigenen Dokuments (Foto-PDF, Zusammenfügen, Teilen, Komprimieren) ohne Notizen löschte die einzige PDF-Kopie für immer; jetzt geht sie in den App-Papierkorb und lässt sich zurückholen. Der Dialog warnt, wenn es das Dokument nur in der App gibt.
- Seite löschen oder leeren: die Notizen der Seite waren nach einem Neustart endgültig weg. Jetzt legt die App vor dem nächsten Speichern eine Sicherung an („Frühere Fassungen“). Gleiche Sicherungen entstehen nicht mehr doppelt und verdrängen die letzte gute nicht mehr.
- Gefüllte Formen verloren beim Verschieben die Füllung (Fehler aus 0.35.0).
- Speichern meldet jetzt, wenn nichts gespeichert wurde (kein Speicherort) oder wenn Bilder nicht in die PDF kamen; der Stand bleibt dann „ungespeichert“.
- Fremde Annotationen (Xodo & Co.), die sich nicht in Notizen umwandeln ließen, bleiben beim Speichern in der PDF.
- Abgebrochenes Speichern: die fertige Sicherungskopie wird nicht mehr weggeworfen, wenn das Ziel kurz nicht lesbar ist (Anbieter offline).
- „In Ordner verschieben“ bewegt jetzt die echte Datei (nicht die saubere App-Kopie) und löscht die Quelle erst, wenn die Größe stimmt.
- Eine einmalige Lesestörung der Bibliotheksliste lässt sie nicht mehr auf einen Eintrag schrumpfen; ältere Sicherungen der Liste bleiben.
- Bilder und Ausschnitte werden erst vollständig geschrieben, dann abgelegt; Fehler (Speicher voll) werden gemeldet.

**Abstürze**
- Umrechner: kein Absturz mehr bei ∞ oder NaN („In die Rechnung“, „Ans übernehmen“).
- Absturz beim Nachladen eines Bildes im Hintergrund behoben; Eingabe-Sperre lässt keine halben Gesten mehr hängen; Fenstergröße 0 (Split-Screen) zerstört den Zoom nicht mehr; sehr lange Klammerketten im Rechner stürzen nicht mehr ab.

**Rechnen**
- Handgeschriebener Bruch vor weiteren Zeichen wird richtig geklammert (½·C·U²).
- Variable vor Klammer (`R1(2+3)`), griechische Namen (`ω = 2π50`), Leerzeichen vor Einheiten (`5 V`, `4,7 k`).
- Einheiten-Rechner: `1/2πRC` rechnet 1/(2πRC); x², x⁻¹ und x², x³ als Tastenfolge rechnen von links nach rechts.
- `round(2,5)` = 3, Rnd/Fix runden weg von Null, kein „−0,0000“; `(−8)^(1/3)` = −2.
- Komplexe Potenzen ohne Rundungsrauschen (`im(j²)` = 0), Überlauf und undefinierte Werte melden „Math ERROR“, kleine Imaginärteile (fF, pF) bleiben sichtbar, Brüche kleiner Werte zeigen kein „0/1“.
- Das Hintergrund-Ergebnis hinter „=“ auf der Seite ändert `Ans` des Rechners nicht mehr; DEG/RAD-Wechsel rechnet `ans` nicht mehr neu; Ans und Variablen bleiben nach dem Neustart erhalten.
- Graph: gespeicherte Graphen behalten Rechner-Variablen; kleine Achsenwerte (ns, pF) werden nicht als „0“ beschriftet.
- Textsuche findet µ/μ, Ω, Ligaturen (ﬁ, ﬂ) und geschützte Leerzeichen.
- Dezimalzeichen bleibt das Komma, ein Punkt zwischen Ziffern ist weiter der Malpunkt.

**Speicher und Akku**
- Tinten-Kacheln weggescrollter Seiten werden sofort freigegeben; bei knappem Speicher gibt die App im Vordergrund Seitenbilder und Ebenen ab.
- Einstellungen werden beim Ziehen eines Schiebers nicht mehr bei jedem Tick geschrieben.

**Bedienung**
- Formen-Panel: „Füllung“ steht direkt unter „Rand“ (bzw. „Farbe“), danach die Linienbreite; das Fenster wächst mit, sodass nichts abgeschnitten wird. Farbwahlen sind überall gleich aufgebaut: aufgeklappt an der Leiste eine Reihe mit Überschrift, sonst eine Zeile mit eigener Seite (auch die Füllung). Halbdurchsichtige Füllfarben erscheinen im Panel so, wie sie auf dem Papier aussehen.
- Formen-Werkzeug: Antippen wählt die Form darunter aus (Rand, bei Rechteck/Ellipse auch die Fläche); ein neues Rechteck entsteht erst beim Ziehen.
- „Ausrechnen“ setzt nur die Zahl neben die Auswahl, ohne „=“.
- Vollbild (Statusleiste ausgeblendet): Panels, Menüs und Dialoge holen die Android-Systemleiste nicht mehr zurück.

**Sonstiges**
- Lesemodus entfernt (war nirgends einschaltbar); „Markierungen verdecken“ ist ein Schalter im Abdeckband-Panel; Abdeckband hat einen eigenen Radierer-Chip, das Radierer-Panel zeigt alle Chips voll beschriftet.
- Handschrift-Erkennung: Dezimalkommas, geklammerte Rechnungen mit Doppelpunkt, dicker Malpunkt im Nenner, Wurzel mit Index, `j²`, kurzer Bruchstrich; Text mit zufälligen Hochzahlen bleibt Text; neue Zeichen: `e`, `!`, `|x|`, `%`, `°`, `sin²`, `2,5E3`.
- E-Ink Schwarz-Weiß: Link-Rahmen und Ordner grau. Markierungen haben im PDF kein Textfeld mehr (kein Hover-Feld in Firefox).
- Texte in Menüs und README angeglichen.

### Neu in 0.35.0

- Formen füllen: Rechteck und Kreis/Ellipse mit Rand- und Füllfarbe (halbdurchsichtig, kommt mit in die PDF).
- Leiste oben/unten: das Werkzeug-Panel geht wie eine Falltür aus der Mitte der Leiste auf; Leiste und Panel sind eine Fläche (die Ecken gehen fließend über). Im Ein-Knopf-Modus zuerst nur ein Streifen mit den Stiften und „Bearbeiten“, dann das Panel in Spalten (Aussehen · Druck · Automatik); ohne Titelzeile und ohne ✕.
- Farbwähler als Regenbogen-Ring am Ende jeder Farbreihe (auch bei der Akzentfarbe).
- Menü-Knopf immer oben links, Seitenzahl immer unten links.
- „Markierungen verdecken“ ist ein Knopf in der Leiste (durchgestrichenes Auge) statt im Menü; die Karteikarten sind wieder raus.
- Im Menü nur noch einmal „Einstellungen“ (das Zahnrad oben).
- Text markieren: der Textcursor im Symbol ist im Dunkelmodus wieder hell.
- Wurzel: auch erkannt, wenn das Dach rund aus dem Aufstrich kommt oder leicht ansteigt (vorher fiel die erste Ziffer unter dem Dach heraus, z. B. „9√5+1“ statt „√(9+16)“).
- Malpunkt: i-/j-Punkte zählen sicherer nicht als Mal.
- E-Ink Schwarz-Weiß: Graph-Kurven schwarz (unterscheidbar an der Strichart), Suchtreffer grau, Lernmodus-Abdeckung grau, Seiten- und Bibliotheksvorschau in Graustufen.

### Neu in 0.34.1

- Malpunkt wird an seiner Lage erkannt (kleiner Punkt auf halber Höhe zwischen zwei Zeichen) – auch wenn die Handschrift-Erkennung ihn verschluckt („3·4“ wurde manchmal „34“).
- Komma wird nicht mehr für einen Index gehalten („2,5·2“ rechnet richtig).
- „=“-Vorschau rechnet jetzt auch Zeilen mit Bruch, Wurzel, Hochzahl oder Malpunkt.

### Neu in 0.34.0

- Rechner wie CalcES: die letzten Rechnungen stehen direkt im Display, das vorige Ergebnis erscheint als Kästchen (statt „Ans“), Tausender mit Abstand (1 120 000); Display mit fester Höhe, damit die Tasten nicht springen. „Ans“ gilt auch nach einem Neustart.
- Toolleiste oben/unten: das Werkzeug-Panel klappt nahtlos aus der Leiste auf und verteilt sich auf Spalten (flacher).
- Abdeckband: zwei Stile zur Wahl – Washi (Muster, Zickzack-Schnitt) und Haftnotiz (Pastell, Eselsohr).
- Handschrift: ein Punkt zwischen Zahlen ist der Malpunkt (Komma bleibt Dezimalzeichen, auch beim Rechnen mit Einheiten); einzelne Ziffer unter Wurzel/Bruch wird nicht mehr als Buchstabe gelesen.
- E-Ink Schwarz-Weiß: Textmarker und Markieren hellgrau statt schwarz, keine Farbreste mehr (Marker-Striche, Rechner, Warnpunkt); beim Hovern über Stifte steht „Stift 2 · Rot · 0,5 mm“.
- Auswahl: in der Mitte anfassen verschiebt, nur die Ränder ändern die Größe (auch bei flachen Auswahlen).
- PDF: Markierungen und Notizen haben ein Datum (PC-Programme zeigten „1. Januar 1970“).
- „Zurück zur Bibliothek“ öffnet die Bibliothek auch bei PDFs, die aus einer anderen App kamen.
- Bibliothek: kein grauer Punkt mehr bei „PDF folgt“; dünneres Achsen-Symbol; Erklärungen bei den Speichern-Einstellungen.

### Neu in 0.33.2

- Abdeckband schöner: Verlauf, weicher Schatten, dünne Kante und fein gerissene Enden.

### Neu in 0.33.1
- **Einstellungen:** Zahnrad in der Kopfzeile des Hauptmenüs (nicht mehr nur ganz unten); neue Rubrik „Über“ (Version, Haftungshinweis, Projektseite, Lizenz, Bestandteile von Dritten, Datenschutz) im Editor und in der Bibliothek
- **Kleinigkeiten:** Radierer-Größe in mm; Teilstriche-Optionen nur noch bei „Achsen“ und „Kreuz“; kürzere Namen bei den Tipp-Gesten („Hell/Dunkel: PDF“); Hinweistexte (Tooltips) an den Symbolen der Bibliothek

### Neu in 0.33.0
- **Leiste oben/unten:** Das Werkzeug-Panel (Stift, Marker, Formen …) ist jetzt genau so breit wie die Leiste, sitzt bündig daran und gleitet wie ein Ausklapp-Streifen heraus (mit sanfter Animation); die Farben stehen immer in einer Reihe nebeneinander (seitlich schiebbar)

### Neu in 0.32.0
- **E-Ink-Modus** (Einstellungen → Ansicht, ganz unten): „Schwarz-Weiß“ (reines Schwarz/Weiß, Stifte schwarz, Textmarker grau, Seiten mit mehr Kontrast) oder „Farbe“ (Farben satter und dunkler, für Farb-E-Ink)
- **Einstellungen:** Zahnrad als Symbol (statt Schiebereglern)
- **Leiste:** Graph-Symbol klarer (Achsenkreuz mit Pfeilen, dünne Kurve); beim „Text markieren“ ist das A im Feld je nach Farbe schwarz oder weiß

### Neu in 0.31.0
- **Lernen:** Hauptmenü → „Markierungen verdecken“ (antippen deckt auf); „Karteikarten“ aus Markierungen als Lückentext; Export „Notizen (Markdown)“
- **Rechner:** Verlauf (Reiter „Verlauf“ bzw. SHIFT + „=“, bleibt über App-Neustarts, antippen holt die Rechnung zurück); im Tastatur-Modus fehlte der Umschalter zurück zu „Tasten“ (behoben)
- Rechner: im hellen Modus leichtes Grau statt Weiß, kräftigeres Orange/Lila
- Update-Dialog: „Installieren“ (hervorgehoben) links neben „Überspringen“

### Neu in 0.30.1
- Erkennen: der Bruchstrich wird auch neben einem „=“ gleicher Breite und bei weiter entferntem Nenner erkannt (vorher konnte er als Teil des „=“ gelten)

### Neu in 0.30.0 (Fehlerrunde nach Prüfung)
- **Datensicherheit:** „Übernehmen und speichern“ merkt den gemeinsamen Stand erst nach erfolgreichem Schreiben (vorher konnten frische Striche als „dort gelöscht“ gelten); Notizen vom Server werden vor dem Übernehmen geprüft (keine Fehlerseiten); ein fertiger Export wird nur nach erfolgreichem Kopieren gelöscht; Sicherungen (.bak) bleiben nach „Entfernen“ 30 Tage; Abgleich und PDF-Upload laufen nicht mehr gleichzeitig auf derselben Verknüpfung; erkannte Handschrift wird mit dem Dokument gelöscht; Android-Backup aus
- **Frühere Fassungen:** Hauptmenü → „Frühere Fassungen …“ zeigt die Sicherungen der Notizen und stellt eine wieder her (der jetzige Stand wird vorher gesichert)
- **Suche** in der Bibliothek: „Alles“ (Dateinamen und Inhalt zusammen), „Dateinamen“ oder „Inhalt“
- **Erkennung:** Unterstreichung ist kein Bruchstrich mehr, mehrzeiliger Text hat keine Schein-Exponenten, „=“-Vorschau schweigt bei Brüchen/Wurzeln/Exponenten statt falsch zu rechnen, Erkenner werden freigegeben, Handschrift-Index bleibt nicht mehr an einer dichten Seite hängen, kein Absturz nach Drehen mitten in der Erkennung
- **Editor:** weniger Speicher beim schnellen Durchscrollen, im Hintergrund werden Seitenbilder abgegeben; lange Striche glätten beim Schreiben nicht mehr quadratisch; viele frische Striche werden früher eingearbeitet; Papiermuster flackert beim Zoomen nicht mehr neu; Lasso über Handschrift und Textmarker behält die Markierung; Autosave spätestens nach 15 s
- **Updater:** Version wird aus dem Dateinamen der APK gelesen (der Tag der Release darf beliebig heißen)

### Neu in 0.29.5
- nur Versionsnummer (Test des Updates über GitHub Releases); neue README mit Kurzanleitung, Lizenz-Datei

### Neu in 0.29.4
- „Rechnen mit „=““ ist von Haus aus aus (Einstellungen → Schreiben einschalten)

### Neu in 0.29.3
- Einheiten: „5 kΩ x 2 mA“ (x mit Leerzeichen), ⋅/∙, Ohm-Zeichen, Vorsilbe c; die „=“-Vorschau wiederholt keinen bloßen Wert mehr („4,7 kΩ =“)

### Neu in 0.29.2
- Erkennen für Elektrotechnik: Hoch-/Tiefgestelltes (x², U₁, R_ges) wird an der Lage der Striche gefunden; „Als Formel einsetzen“ setzt es gesetzt (`^{2}`, `_{ges}`)
- Rechnen mit Einheiten (SI, Vorsilben p n µ m k M G T): „5 kΩ · 2 mA“ → 10 V, „R1 ‖ R2“, Ausgabe in sinnvoller Vorsilbe; auch bei „=“-Vorschau
- „Mit Werten rechnen“: Formel wie „U = R·I“ erkannt → Werte mit Einheit eintragen, die leere Größe wird berechnet (Einheit wird aus der Formel abgeleitet)
- komplexe Zahlen (j, ∠) im Ausrechnen

### Neu in 0.29.1
- Erkennen: Brüche (Strich mit Zeichen darüber/darunter) und Wurzeln (Zeichen unter dem Dach) werden an der Lage der Striche gefunden, einzeln erkannt und zu „(a)/(b)“ / „√(a)“ zusammengesetzt; dazu „Als Formel einsetzen“ (gesetzter Bruch/Wurzel)
- Ergebnis-Vorschau neben „=“: lange drücken schaltet sie aus (wieder an: Einstellungen → Schreiben)

### Neu in 0.29.0
- Rechnen mit „=“ (wie GoodNotes Math Assist): Rechnung schreiben, „=“ dahinter – das Ergebnis erscheint blass daneben, Antippen schreibt es hin (Einstellungen → Schreiben)
- Handschrift durchsuchbar: wird im Hintergrund zeilenweise erkannt (nur geänderte Seiten, files/text/<sha>.ink.json); Suche im Dokument (✎-Treffer, Zeile wird markiert) und in der Bibliothek („in deiner Handschrift“)
- Elemente: Lasso-Auswahl „Als Element speichern“, über „+“ → Elemente mit Vorschau wieder einfügen, umbenennen, löschen
- Mathe-Erkennung versteht √ (auch „V9“, „Wurzel“), sin/cos/tan/ln/log (auch groß und ohne Klammer), Hochzahlen (², ³), π, typische Verwechsler (O/0, l/1); „Im Rechner öffnen“ wird immer angeboten; Aktionen folgen dem korrigierten Text
- Behoben: Speichern beim „Zurück zur Bibliothek“ abgebrochen (Ortsauswahl weggewischt) → beim nächsten Mal wurde nicht mehr gefragt

### Neu in 0.28.1
- Export-Menü wie die PDF-Werkzeuge: Kacheln mit farbigen Symbolen in den Abschnitten PDF, Bilder, Dokument
- Drucken (Android-Druckdialog, Notizen eingebrannt)
- „PDF teilen / exportieren“: Seiten wählen, Notizen eingebrannt / bearbeitbar / ohne, dann Teilen oder Speichern
- Teilen auch für Bilder, Word, ODT, Webseite und Text
- Markierungen auf PDF-Text sind beim Einbrennen fest in der Seite – fehlten vorher im Druck, in Seitenbildern und Word-Seitenbild

### Neu in 0.28.0
- Handschrift erkennen im Dokument: Lasso um Geschriebenes → erster Knopf der Auswahl-Leiste „Erkennen“ → Text prüfen/korrigieren (Vorschläge antippen), dann „Als Text einsetzen“ (ersetzt die Handschrift, ein Rückgängig-Schritt), „Ausrechnen“ (schreibt „= Ergebnis“ daneben), „Im Rechner öffnen“ oder „Plotten“ (bei x, auch „y = …“ / „f(x) = …“). Läuft auf dem Gerät (ML Kit), Modell einmal laden
- Begradigte gerade Striche zählen zur Handschrift; Graph aus Handschrift heißt „Auf Seite“

### Neu in 0.27.10
- Release-Version startete nicht (R8 entfernte WorkManager-/ML-Kit-Klassen) – behoben; Handschrift-Test fängt Fehler ab
- Stift kalibrieren stellt sich beim Schreiben selbst ein: Druckbereich und Härte aus der eigenen Schrift (Härte von Hand bleibt)
- Handy: Stift-/Formen-Panel bei Leiste unten wieder einspaltig (sonst fehlten die Schieber), App-Name im Kopf nicht mehr umgebrochen, lange Zusatztexte in Listen unter dem Namen statt abgeschnitten
- Links: wandern beim Verschieben der Auswahl mit, gehen beim Zusammenführen zweier Geräte nicht verloren, liegen in der gespeicherten PDF auch bei Rand links/oben richtig

### Neu in 0.27.9
- Papierkorb in der Bibliothek (Einstellungen → Papierkorb): entfernte Dokumente 30 Tage samt PDF-Kopie wiederherstellen oder endgültig löschen; überschreibt nie ein wieder geöffnetes Dokument
- App-Update über GitHub Releases (Einstellungen → Update, Repo `tobibelm/pdf-canvas`): einmal am Tag still nachsehen, APK laden und installieren
- Rechner: ˣ√ als echte Vorlage wie bei CalcES (SHIFT √: erst Index, ▶, dann die Zahl); Antippen im Display setzt den Cursor genau dorthin, auch in Zähler, Nenner und Hochzahl
- Formelsatz kann Wurzeln mit Index (`\sqrt[n]{x}`)
- Labor: Handschrift-Test (ML Kit Digital Ink, erkennt auf dem Gerät; Modell ~20 MB einmal laden) – prüft, ob es auf dem MatePad ohne Google-Dienste geht

### Neu in 0.27.8
- Werkzeug-Symbole in echter Farbe: Schwarz bleibt schwarz (auf dunkler Leiste mit feinem hellem Rand statt grau)
- Text markieren: nur das Feld hinter dem „A“ in der Markierfarbe; Unterstreichen: nur der Strich unter dem „U“
- Formen und Schaltzeichen merken sich Farbe und Linienbreite jeweils einzeln (Rechteck gelb, Linie grün …)
- Bibliothek, Kachelansicht: farbiger Punkt für den Speicherstand (grün gespeichert, grau PDF folgt, orange Warnung) wie in der Liste
- Leiste oben/unten: Werkzeug-Panels verdecken die Leiste nicht mehr (zu hoch = scrollen); Stift- und Formen-Panel zweispaltig

### Neu in 0.27.7
- Graph-Werkzeug (eigener Knopf in der Leiste, hinter dem Rechner): bis zu 5 Funktionen von x, ein Finger verschiebt, zwei zoomen, antippen zeigt den Punkt auf der Kurve, doppelt tippen passt ein; Nullstellen, Extrema, Wendepunkte, Schnittpunkte einblendbar; Wertetabelle; Grad/Bogenmaß
- Graph-Objekt auf der Seite: „Auf Seite“ setzt einen Graphen, der sich merkt, was er zeigt – antippen wählt ihn aus, nochmal antippen öffnet „Graph bearbeiten“, „Übernehmen“ ändert ihn auf der Seite; größer ziehen skaliert ihn; im gespeicherten PDF als scharfe Vektorzeichnung
- PDF-Werkzeuge mit neuen farbigen Symbolen; neu: „Formular ausfüllen“ (Textfelder, Kästchen, Auswahl; optional danach fest einbrennen) und „Flatten“ (Anmerkungen und Formulare fest einbrennen)
- Werkzeugleiste oben/unten: Panels breiter und flacher (Radierer in drei Zeilen, Formen 8 je Reihe)
- Neuer Test GraphTest (Nullstellen, Extrema, Wendepunkte, Schnittpunkte, keine falschen Nullstellen an Polstellen)

### Neu in 0.27.6
- Rechner neu, wie Casio fx-991ES / CalcES: Modus „Tasten“ nur mit Tastendrücken (kein Eingabefeld), Display mit der Rechnung als Formel und dem Ergebnis; „Tastatur“ ist ein eigener Modus zum Tippen der ganzen Formel
- Tasten an den Casio-Plätzen: SHIFT (orange) / ALPHA (lila) über den Tasten, CONST = SHIFT 7, CONV = SHIFT 8, Rnd = SHIFT 0, STO/RCL, Variablen A B C D X Y, ET-Präfixe auf ALPHA
- MODE = SETUP: Norm 1/2, Fix 0–9, Sci 1–10, Grad/Bogenmaß; Rnd rundet wirklich auf die angezeigten Stellen; S⇔D Bruch ↔ Dezimal; ENG Exponent in Dreierschritten
- Reiter Rechnen · Konstanten · Umrechnen in der Titelleiste; Umrechner mit großem Ergebnis, ⇅ zum Tauschen und allen Einheiten auf einen Blick
- Rechnung antippen setzt den Cursor dorthin; offene Klammern schließt „=“ selbst; Fenster passt sich in der Höhe an, Tasten werden bei wenig Platz flacher
- Richtig gerechnet (wie Casio): 1÷2π = 1÷(2π), ×10ˣ gehört zur Zahl (1÷2×10³ = 0,0005), sin(180°) = 0, tan(90°) = Math ERROR, log(0) = Math ERROR, √(−4) = 2j, 2A = 2·A bei gespeicherter Variable; neuer Test CalcKeysTest prüft alle Tasten

### Neu in 0.27.5
- Menüs und Werkzeug-Panels gehen aus ihrem Knopf heraus auf (kurz wachsen und einblenden, wie bei GoodNotes/Notability) – Werkzeugleiste, „Neu / Öffnen“, Menü beim langen Drücken
- Werkzeugleiste: Markieren, Unterstreichen, Formen, Text und Abdeckband zeigen ihr Symbol in ihrer Farbe (Stift und Textmarker weiter mit Farbstrich darunter); sehr dunkle Farben bleiben auf der dunklen Leiste hellgrau
- Auswahl-Chips (z. B. „Radiert“ beim Radierer): gewählt = Akzent-Rahmen statt Haken, nichts wird mehr abgeschnitten

### Neu in 0.27.4
- Links: etwas auswählen (Lasso oder lange drücken) → „Verlinken“ → Ziel: Seite dieser PDF, andere PDF der Bibliothek (mit Seite) oder Webseite. Antippen springt hin, lange drücken: öffnen, Ziel ändern, entfernen. Links auf Seiten und Webseiten stehen auch in der gespeicherten PDF als echte PDF-Links
- Bibliothek: Sortierung heißt jetzt „Geöffnet | Geändert | Name“ (Geöffnet = zuletzt geöffnet, Geändert = Notizen oder Datei zuletzt geändert)
- Bibliothek: der Speicherstand („PDF folgt“ → „gespeichert“) aktualisiert sich sofort, wenn die PDF im Hintergrund fertig geschrieben ist

### Neu in 0.27.3
- Abdeckband zum Lernen (Werkzeugleiste, hinter Auswahl/Ausschnitt): über die Antwort ziehen → deckendes Band; antippen (Stift oder Finger, mit jedem Werkzeug) deckt auf und wieder zu. Lange drücken: Farbe, Breite, „Alle aufdecken / abdecken“. Beim nächsten Öffnen ist alles wieder abgedeckt
- Löschen ist überall rot (Menüs, Auswahlleiste); in der Bibliothek steht „Löschen …“ ganz unten im Menü, „Aus der Liste entfernen“ ganz außen in der Auswahl

### Neu in 0.27.2
- Rechner-Tastenfeld wie am Casio fx-991 / CalcES: SHIFT (orange) und ALPHA (rot) mit Zweitfunktionen über den Tasten, ALPHA auf den Ziffern = Vorsätze (k, M, m, µ, n, p …)
- Steuerkreuz: ◀ ▶ bewegt den Cursor, ▲ ▼ holt frühere Rechnungen zurück
- Math-Anzeige: die Rechnung erscheint beim Tippen als Formel – Brüche übereinander, Wurzelstrich, Hochzahlen, ε₀ usw.
- Ergebnis antippen: Format wählen (Dezimal, Technisch, Bruch, Wissenschaftlich, Grad-Minuten-Sekunden, bei komplex Kartesisch/Polar), Zeile antippen kopiert
- Rechnerfenster startet größer (460 × 760 dp)

### Neu in 0.27.1
- Rechner: ganze Formel tippen – Knopf „Tastatur“ direkt am Eingabefeld (geht mit jedem Reiter), Eingabe bricht in bis zu 4 Zeilen um
- Vorschläge beim Tippen: Konstanten (auch per Name, z. B. „lad“ → Elementarladung), Funktionen mit Erklärung, eigene Variablen; antippen ersetzt das Wort
- Konstanten auch als ε₀ / ε0 / µ0 / c / ħ / kB …, Hochzahlen tippbar (10⁻³, x², x⁻¹), „2 x 10^3“, Fakultät n!, ∛, log₂, sinh/cosh/tanh (+ Umkehrung), runden/ab-/aufrunden, Kehrwert
- Winkelmodus DEG/RAD (wie am Taschenrechner, Standard DEG); Tippfehler: „meintest du eps0?“
- Tastenfelder neu: Zahlen (AC, ◀ ▶, ×10ˣ, xʸ, ans), Funktionen (sin…tanh, Umkehrungen, √ ∛ ln log eˣ 10ˣ n! |x|), ET (j ∠ ‖, Re/Im/conj, dB, Präfixe)

### Neu in 0.27.0
- PDF-Werkzeuge mit Vorschau: Beschneiden mit ziehbarem Rahmen (Zahlen daneben, beides synchron), Wasserzeichen, Seitenzahlen, Pro Blatt und Seitengröße zeigen das Ergebnis vorab
- Neue Symbole für Beschneiden, Seitengröße, Pro Blatt, Seitenzahlen, Wasserzeichen, Reparieren, Aufteilen, Komprimieren
- Metadaten: Titel, Autor, Thema, Stichwörter bearbeiten oder alle löschen (Bibliothek); im Dokument unter „Eigenschaften“ mit „Alle leeren“
- Ordner: ein „+“ für „Ordner“, „Neue PDF“, „PDF aus Bild“, „PDF aus Foto“ – die neue PDF wird gleich dort gespeichert (auch WebDAV)
- Textfeld: Werkzeuge brechen in Zeilen um (kein seitliches Schieben mehr); Breite „Automatisch“, „Kein Umbruch“ oder eigene Breite in mm, Knopf zeigt die aktuelle Breite
- Rechner: Ergebnis wie am Taschenrechner („1,23 × 10³⁵“), Knopf „Runden“ (3/4/6/10 Stellen), Reiter „Konstanten“ (CODATA 2018 + Materialwerte, antippen setzt das Kürzel ein, z. B. eps0) und „Umrechnen“ (Leistung/dBm, Pegel, Temperatur, Winkel, Frequenz, Länge, Leiterquerschnitt/AWG, Energie)
- Dialoge passen sich der Tastatur an und werden nach dem Schließen wieder groß
- Einheitliche Namen: „PDF aufteilen“, „PDF aus Bild“, Ergebnis „(Metadaten geändert)“

### Neu in 0.26.6
- Werkzeugleiste ohne Pfeil
- „Gehe zu Seite“: Tastatur geht nicht mehr von selbst auf
- Dialoge mit Eingabefeld rücken bei offener Tastatur nach oben und scrollen (auch bei ausgeblendeter Statusleiste)
- Bibliothek sortiert nach „Datum“, „Geändert“ oder „Name“ (kein „Typ“ mehr); dieselbe Wahl nochmal antippen dreht die Reihenfolge (Pfeil ↑/↓), Ordner stehen immer vorne

### Neu in 0.26.5
- Bibliothek wieder ohne Seitenleiste (Ordner wie vorher unter den Kacheln)
- „Neu / Öffnen ▾“: Zeile „PDF aus“ mit zwei beschrifteten Knöpfen „Bild“ und „Kamera“
- Werkzeugleiste wieder mit festen 44-dp-Knöpfen; passt nicht alles, scrollt der Mittelteil und zeigt dabei nur ganze Knöpfe
- Dokument-Menü: „Seiten dieser PDF (Standard / Hell / Dunkel)“ ganz unten über „Einstellungen“

### Neu in 0.26.4
- Seitenübersicht: eigenes Dreh-Symbol (vorher dasselbe wie „Wiederholen“), gewählte Seiten „Als neue PDF“, beim Auswählen ist die aktuelle Seite nicht mehr wie eine gewählte gefärbt
- Rechner-Knopf leuchtet, solange der Rechner offen ist
- Fehlermeldungen auf Deutsch („Keine Verbindung zum Server“, „Kein Zugriff …“) statt englischer Systemtexte

### Neu in 0.26.3
- Einheitlich: Menü-Kachel „Suche“ wie der Reiter in der Navigation, Lineal-Panel heißt „Lineal / Geodreieck“, „Text markieren 1“ statt „Markieren 1“
- „Leiste bearbeiten“ erklärt, warum Stifte dort einzeln stehen, obwohl die Leiste „Ein Knopf“ zeigt

### Neu in 0.26.2
- Werkzeugleiste: Knöpfe werden bei wenig Platz etwas kleiner, statt dass der letzte (Lineal) halb abgeschnitten hängt
- Unterordner (Gerät, Cloud-App, WebDAV): umbenennen und löschen im „⋮“-Menü
- Ordner-Vorschauen aus der Nextcloud-App nicht mehr quadratisch abgeschnitten; schon geöffnete PDFs zeigen ihr eigenes Bild samt Notizen
- PDF-Werkzeuge der Bibliothek sinnvoll gruppiert („Zusammenfügen und Aufteilen“, Komprimieren unter „Schutz und Datei“), „Metadaten löschen“ eindeutig
- „Per WebDAV hochladen“ nur, wenn ein Konto da ist und die PDF nicht schon über die Nextcloud-App läuft
- Bibliothek-Einstellungen: auch „Seiten aller PDFs (Standard)“ und Hinweis, wo die übrigen Einstellungen sind
- Einheitlich: Tabs und Splitscreen-Auswahl ohne „.pdf“, „Seiten dieser PDF“ als Überschrift, „Papier dieser PDF“ statt „Heft-Papier“, keine „Skript“-Texte mehr

### Neu in 0.26.1
- „Neu / Öffnen ▾“ aufgeräumt: „Neue PDF“ (eigenes Symbol), „PDF aus Bild“ (Galerie, Kamera-Knopf daneben), „PDF öffnen“
- Zeiten in der Bibliothek immer deutsch und kurz („vor 20 Min.“, „gestern, 15:48“) – vorher je nach Gerät englisch
- Mit Seitenleiste stehen alle zuletzt geöffneten PDFs als Raster da (keine seitlich versteckten Kacheln mehr)
- Leerer Start: auch „WebDAV verbinden“, Text „Noch keine PDFs“

### Neu in 0.26.0
- Bibliothek: Seitenleiste auf breiten Bildschirmen (Bibliothek, Angeheftet, Ordner, WebDAV – Ziehen & Ablegen geht auch dorthin)
- Kacheln zeigen, wo die PDF liegt (Gerät / Ordner / WebDAV), bis wohin gelesen („S. 12/40“) und einen Warnpunkt bei „nur in der App“
- PDFs anheften (⋮ → Anheften): stehen oben unter „Angeheftet“
- Suche getrennt: „Dateinamen“ oder „Inhalt“ (Text der PDFs und getippte Notizen, Treffer öffnen auf der Seite)
- Ersteinrichtung bei einer frischen App: Stift ja/nein, Hell/Dunkel, wo die PDFs liegen
- Hell/Dunkel: im Dokument-Menü oben „Standard / Hell / Dunkel“; Einstellungen = Standard für alle übrigen PDFs (mit „Alle wieder auf Standard“); Gesten „Hell/Dunkel (diese PDF)“ und „Nachtmodus (alles)“

### Neu in 0.25.11
- Hell/Dunkel pro PDF: im Menü „Seiten dieser PDF: Automatisch / Hell / Dunkel“, wird pro Datei gemerkt (Splitscreen: Skript hell, Mitschrift dunkel); Geste „Hell/Dunkel“ schaltet nur die aktive PDF

### Neu in 0.25.10
- Tipp-Gesten mit drei und vier Fingern statt zwei und drei (Standard: 3 = Rückgängig, 4 = Wiederholen); zwei Finger nur noch Zoomen/Schieben

### Neu in 0.25.9
- Zwei-/Drei-Finger-Tipp strenger: Finger müssen fast gleichzeitig aufsetzen und abheben, Zoomen zählt nie als Tipp (Handballen/Zoom lösten manchmal Rückgängig aus)
- Geteilte Ansicht: Lineal/Geodreieck nur im aktiven Fenster, Knopf zeigt dessen Stand
- „In Ordner speichern …“: Explorer durch verknüpfte Ordner samt Unterordnern (mit „Neuer Ordner“, Dateiname änderbar, „Hier speichern“), WebDAV-Konten und „Anderer Ort“
- Bibliothek: Knopf „Neu / Öffnen ▾“, „Leeres Heft“ heißt jetzt „Neue PDF“

### Neu in 0.25.8
- Wolken-Knopf zeigt immer die Liste der WebDAV-Konten mit „Weiteres WebDAV-Konto“ – mehrere Server (Nextcloud, ownCloud, pCloud, Koofr, NAS …) gleichzeitig
- Texte allgemein „WebDAV“ bzw. „Cloud-App“ statt „Nextcloud“; Hinweis beim Einrichten, welche Adresse man eingibt

### Neu in 0.25.7

- **Markierungen:** Leerzeichen am Anfang/Ende gehören nie dazu; Länge ändert sich live beim Ziehen (ein Rückgängig-Schritt).
- **Werkzeug bestimmt, was ein Stift-Tipp trifft:** Unterstreichen → nur Unter-/Durchgestrichenes, Text markieren → nur Markierungen; ohne Werkzeug, Finger oder Lasso → alle. Liegen mehrere übereinander, wechselt nochmal Antippen zur nächsten.
- **Handballen löst kein Rückgängig mehr aus:** Mehrfinger-Tipps nur mit Fingerkuppen (≤ 45 dp Auflage, auch während der Berührung), Finger höchstens 250 dp auseinander, nicht direkt nach dem Stift.
- **Panels Markieren/Unterstreichen wie beim Textmarker:** erst die Liste, Farbe hinter „Bearbeiten“; keine doppelte Farbreihe, keine Nummern in Überschriften.
- Bibliothek: PDF-Werkzeuge und WebDAV wieder als eigene Symbole (WebDAV ohne Text).

### Neu in 0.25.6 – Auswahl mit Stift und Finger

| | Finger | Stift mit Schreibwerkzeug | Stift mit Lasso |
|---|---|---|---|
| Antippen | wählt aus | schreibt, wählt nie aus | wählt aus |
| Auswahl verschieben | überall in der Auswahl | direkt auf ausgewähltem Strich/Text | überall in der Auswahl |
| Ausgewähltes Bild | verschiebt | **schreibt auf dem Bild** | verschiebt |
| Ziehpunkte | ja | ja | ja |

### Neu in 0.25.4 (Fehlersuche)

- **Griffe einer Markierung auch mit dem Stift ziehen** (vorher nur mit dem Finger); **Lasso** auf eine Markierung tippen oder genau eine umfahren: bearbeiten mit Griffen.
- Leiste über ausgewähltem Text: kein Absturz mehr, wenn die App in den 0,2 s bis zum Erscheinen verlassen wird (gleiche Ursache wie der Absturz am Stift-Hinweis).
- Zusammenführen von einem anderen Gerät wartet, bis der Stift abgesetzt ist (sonst ging der gerade gezogene Strich verloren).
- Zusammenführen ohne gemeinsamen Stand: dieselbe eingefügte Seite wird nicht mehr verdoppelt.
- Lint: feste Zahlen als View-Kennungen im Seiten-Raster durch Ressourcen-Kennungen ersetzt.

### Neu in 0.25.3

- **Bibliothek: Kopfleiste aufgeräumt.** Statt „WebDAV“, „Neu“, „PDF öffnen“ und Werkzeug-Symbol ein Knopf „Öffnen ▾“ mit Menü: PDF öffnen, Von WebDAV, Leeres Heft, Aus Fotos, Foto aufnehmen, PDF-Werkzeuge.

### Neu in 0.25.2 (Fehlerrunde nach Rückmeldung)

- **Absturz behoben:** Stift schwebte über einem Knopf, dessen Fenster (z. B. Pinsel-Auswahl) sich gerade schloss – das Namensschild wollte in ein geschlossenes Fenster.
- **Speicherfrage allgemein:** „Original überschreiben“, „Als Kopie speichern …“; verknüpfte Ordner gesammelt unter „In verknüpften Ordner …“ statt einzeln.
- **Umbenennen und Löschen in der Bibliothek betreffen die echte Datei** (Gerät, Nextcloud-App, WebDAV); Löschen fragt „Nur aus der Bibliothek“ oder „Datei löschen“.
- **Stift kurz auf Text** (Text markieren / Unterstreichen): ganzes Wort markiert, gleich mit Griffen; auf vorhandener Markierung: bearbeiten statt doppelt markieren.
- Schieberegler behalten die getippte Schreibweise (Punkt bleibt Punkt).
- Schriftgröße antippbar: übliche Größen oder eigene eintippen (bis 96 pt).
- **Notizsymbol** immer gleich groß; lange drücken wählt die Notiz aus (verschieben, Farbe, löschen).

### Neu in 0.25.1

- **Offene Tabs in der Bibliothek:** schmale Chip-Zeile ganz oben (nur wenn Tabs offen sind) – ein Tipp öffnet das Dokument.
- Tabs-Liste im Editor geht wie die anderen Menüs über dem runden Knopf auf.
- Symbol „Text markieren“ wie bei Xodo: „A“ im hinterlegten Feld mit Textcursor (vorher „A“ mit Strich – sah aus wie Unterstreichen).

### Neu in 0.25.0 (auf dem MatePad getestet)

- **Mehrere Seiten auf einmal verschieben:** Seiten-Raster → Auswählen, dann eine der gewählten lange drücken und ziehen – alle wandern mit (Reihenfolge bleibt, ein Rückgängig).
- **Neue Seite:** zusätzlich Anzahl und Stelle (nach dieser Seite, davor, ans Ende).
- **Seitenauswahl:** Export-Dialog öffnet oben beim Seitenfeld, alle Seiten vorgewählt; Seitenfelder mit Zahlentastatur; Trenner auch Leerzeichen, Punkt, Schrägstrich, „8-“ = bis zum Ende. Dialoge schrumpfen bei offener Tastatur.
- **Schieberegler:** getippter Wert gilt sofort (vorher erst nach „Fertig“ – sonst nahm ein direkt gedrückter Knopf den alten Wert).
- **Seiten in anderem Programm geändert** (z. B. in Xodo eingefügt): wird erkannt; Speichern überschreibt nicht mehr still, sondern bietet Kopie / fremde Fassung öffnen / überschreiben.
- **Lernzettel:** Navigation → Notizen → „Als Lernzettel teilen“ / „Kopieren“; Markierungen aus Xodo zeigen ihr Wort.
- **Übersetzen / Nachschlagen** in der Textauswahl (an Übersetzer-Apps bzw. die Websuche des Geräts).
- **Bibliothek:** „Mehrere auswählen“ zum Aufräumen.
- Hauptmenü, Navigation & Co. gehen einheitlich über dem runden Knopf auf.

### Neu in 0.24.0

- **Offline:** Abfragen an andere Apps (Nextcloud-App) mit Zeitlimit und nicht mehr im Bedienungs-Thread; kommt die Datei nicht an, öffnet die letzte Fassung aus der App.
- **WebDAV offline:** Ordnerlisten werden gemerkt; schon geöffnete Skripte lassen sich ohne Netz öffnen; offline geschriebene Notizen gehen hoch, sobald wieder Netz da ist.
- **Zusammenführen statt Fassung wählen:** Notizen zweier Geräte (WebDAV oder in der PDF gespeichert) werden elementweise vereint, mit dem letzten gemeinsamen Stand als Basis (Gelöschtes bleibt gelöscht); neu eingefügte Seiten beider Geräte bleiben beide erhalten. Die eigene Fassung liegt zusätzlich als Sicherung in der App.
- **Markierungen bearbeiten:** Markierung/Unterstreichung antippen → Griffe zum Verlängern/Kürzen, Löschen, Art wechseln; gerade Stift-/Markerstriche haben Endgriffe.

### Neu in 0.20.0

- **Tabellen** mit eigenem Knopf in der Leiste: vorher Zeilen × Spalten im Raster wählen, Schriftgröße und Breite (nach Inhalt, halbe oder ganze Seite).
  - Griffe an der aktuellen Zeile (links) und Spalte (oben): antippen = Menü dort (einfügen darüber/darunter/links/rechts, verschieben, löschen, füllen, Textfarbe, fett, Kopfzeile).
  - „+“ rechts/unten hängt eine Spalte/Zeile an; Spaltengrenzen ziehen = Breite (Text bricht dann in der Zelle um).
  - Finger lange auf einer Zelle = Zellen-Menü; Tab/⇥ = nächste Zelle, Enter = neue Zeile in der Zelle.
  - Zellen können alles, was Text kann; Füllfarben je Zelle/Zeile/Spalte.
- **Textfelder wie in Word**: Text markieren (Stift ziehen, Finger lange halten und ziehen, Doppeltipp = Wort), dann fett/kursiv/unter-/durchgestrichen oder **Farbe nur für die Auswahl**. Listen (Punkt, Nummer, Kästchen zum Abhaken, Pfeil) mit Ein-/Ausrücken in einem kleinen Menü.
- **Aufgeräumte Text-Leiste**: Farben und Sonderzeichen als kleines Fenster am Knopf statt Leisten zum Scrollen.
- **Notiz** (Symbol, Text beim Antippen) – im PDF eine echte Notiz-Anmerkung, Xodo-Änderungen kommen zurück.
- **PDF-Text unter-/durchstreichen und vorlesen** (Leiste beim langen Drücken); Übernahme von Xodos Unter-/Durchstreichen.
- **Übersicht „Notizen“** in der Navigation: alle Markierungen, Textfelder und Notizen mit Seite.
- Textauswahl über mehrere Seiten, am Bildschirmrand scrollt es mit.
- Die App öffnet sich so, wie man das Tablet hält (vorher manchmal erst hochkant).

### Neu in 0.19.0

- **PDF-Text mit dem Finger lange drücken** (wie Xodo): Wort ausgewählt, an den Griffen erweitern – auch über mehrere Seiten, am Bildschirmrand scrollt es mit –, Leiste „Kopieren“ / „Markieren“.
- **Tastatur**: Pfeiltasten/Bild↑↓/Leertaste blättern, Pos1/Ende, Strg+Z/Y/F/S/C/0, Esc, Entf; Werkzeuge P M H E L T F.
- **Zwischenablage des Geräts**: kopierte Textfelder als Text, ein Bild bzw. ein Ausschnitt als Bild – in anderen Apps einfügbar.
- **Nachtmodus** aus / an / wie Android / nach Uhrzeit; **Statusleiste ausblenden** (Einstellungen → Ansicht).
- **Auswahl strecken**: Griffe an den Seitenmitten ziehen nur in die Breite bzw. Höhe (Textfelder wandern mit).
- **Textfelder mit dem Finger**: ausgewähltes Textfeld nochmal antippen = bearbeiten; mit dem Text-Werkzeug auch per Finger setzen.
- **Achsen**: Teilstriche an/aus und Abstand (1–20 mm).

### Neu in 0.18.4

- **Markierungen hinter der Schrift** (wie Xodo): Textmarker und „Text markieren“ als eigene, abdunkelnd aufgelegte Ebene – die Schrift bleibt voll lesbar.
- Markierungen/Tinte fehlten nach dem Wechsel in eine andere App, bis man zoomte – beim Zurückkehren wird neu aufgebaut.
- Weitere „App reagiert nicht“ mit dem Stift: Sofort-Zustellung der Stift-Ereignisse nur noch in den Modi „Direkt“/„Mit Vorhersage“.
- „Zurück zur Bibliothek → Speichern“ geht sofort zur Bibliothek; Export/Upload laufen im Hintergrund fertig. Nicht hochgeladene Notizen werden beim nächsten Öffnen nachgeholt.

### Neu in 0.18.3 (Fehlerrunde)

- **Fremde Kommentare/Stempel** (Xodo/Acrobat), die die App nicht als Notizen übernehmen kann, werden nicht mehr beim nächsten Speichern still entfernt: die App fragt („Als Kopie speichern“ / „Trotzdem überschreiben“).
- In einem anderen Programm **umsortierte oder gedrehte Seiten** werden erkannt – keine Übernahme mehr auf falsche Seiten.
- Fehlgeschlagenes Einlesen fremder Anmerkungen wird beim nächsten Öffnen wiederholt (vorher dauerhaft übersprungen).
- Bearbeitete Formel/Code aus dem anderen Programm wird nicht mehr umgebrochen.
- Einfrieren/Speicher: „Verwerfen“ und der Vergleich beim Schließen mit dem schnellen Leser; WebDAV-Abgleich sucht Bildnamen ohne die kompletten Notizen auszuwerten; eine volle Notizen-Kopie je Sitzung weniger; Seitentext-Lesen wartet, bis ein Export fertig ist; Ausschnitte werden sofort gespeichert (nicht hinter einem langen Export); Lecks bei fehlgeschlagenem Öffnen/Export.
- Rand-Papier „für alle Seiten“ übernahm die Randbreiten der aktuellen Seite; Druckstärke getippt bei „aus“ ergab 100 %; Dialoge nie breiter als der Bildschirm; Stift-Grenze auch beim Ziehen in die Leiste; Suche: Tastatur verdeckt die Treffer nicht; Bibliothek zeigt „PDF folgt“ wie der Editor; Texte („1 Seite“, „in der PDF“, „Stiftdruck kalibrieren“, Dateiname S1,5); Rechner fügt Zuweisungen nicht doppelt ein.

### Neu in 0.18.2 (Fehlerrunde)

- **Getippter Text in gespeicherten PDFs** (seit 0.18.0): beim inkrementellen Speichern wurde die Schrift nicht eingebettet – Text in Xodo/Firefox kaputt. Behoben; betroffene PDFs werden beim nächsten Speichern automatisch neu geschrieben. Die Prüfung nach dem Speichern kontrolliert jetzt auch Seitenzahl und Schrift.
- Geerbte Seitenangaben (Größe, Drehung, Ressourcen vom Seitenbaum) gingen beim Einfügen/Löschen von Seiten verloren bzw. Ergänzungen landeten in nicht mitgeschriebenen Objekten – behoben.
- Fehlt nach einer fremden Komplett-Neuschreibung das Original, sagt die App das, statt still eine neue PDF zu öffnen.
- Rückgängig nach übernommenen PC-Änderungen konnte diese wieder entfernen – der Verlauf gilt nur noch für den Stand, den die App selbst geschrieben hat.
- Text-Editor hängt an der Seite statt an ihrer Position (Seiten einfügen/löschen während des Tippens); Getipptes geht nicht mehr verloren, wenn das Feld inzwischen gelöscht wurde.
- Absturz in der Seitenübersicht nach Löschen einer Seite; Bild landete nach Tabwechsel im falschen Dokument; offener Rückgängig-Schritt nach PDF-Übernahme; hängende Hover-Schilder; ausstehende Aktionen geschlossener Fenster.
- Gleichzeitige Importe teilten sich eine Zwischendatei.
- Aussehen: doppelte Trennlinie in der Werkzeugleiste, „Seite komplett leeren“ rot.

### Neu in 0.18.1

- „App reagiert nicht“ beim Werkzeugwechsel mit dem Stift (Huawei): beim Ab-/Anmelden des M-Pencil schaltet EMUI die Tastatur um und spielt eigene Stift-Ereignisse ein; Android reichte sie über die Tastatur, deren Antwort ging verloren und alle Stift-Eingaben stauten sich. Das Editor-Fenster ist jetzt nur noch beim Tippen mit der Tastatur verbunden (FLAG_ALT_FOCUSABLE_IM).

### Neu in 0.18.0

- **Speichern wie Xodo, nur sauberer:** die PDF besteht aus den unveränderten Bytes des Originals plus genau einem angehängten Teil mit den Notizen (inkrementelles Speichern nach PDF-Standard, bei jedem Speichern neu von der Basis gebaut – die Datei wächst nicht). Die eingebettete zweite Kopie des Originals entfällt; das Original erkennt die App am Dateianfang (Länge + SHA-256). Verschlüsselte Skripte und alles, was die Prüfung nicht besteht, werden wie bisher komplett geschrieben.
- **Lesezeichen als echte PDF-Lesezeichen** (Xodo, Firefox zeigen sie); ein vorhandenes Inhaltsverzeichnis bleibt unverändert, die eigenen kommen als Ordner „Lesezeichen“ dahinter.
- Geprüft: 200-Seiten-Skript mit 24 000 Strichen (pypdf streng ohne Warnung, Original Byte für Byte am Anfang), Xodo auf dem MatePad zeigt die Datei korrekt.

### Neu in 0.17.1 (Fehlerrunde)

- Umzug in den zentralen Ordner: PDF ganz oben im Konto löschte die eben hochgeladenen Notizen (alter = neuer Ort) – behoben; abgebrochener Umzug führt nicht mehr zu „zwei Fassungen“; alte Notiz-Datei wird nur gelöscht, wenn sie noch unser Stand ist.
- Sicheres Überschreiben: nur eine geprüfte PDF wird als Wiederherstellungs-Kopie abgelegt; beim Nachholen wird nie über eine inzwischen woanders gespeicherte PDF geschrieben; WebDAV-Upload bei Dokumenten mit Datei- *und* WebDAV-Ziel ging nicht mehr – behoben.
- Mehrere Konten: dasselbe Dokument von einem zweiten Konto geöffnet überschreibt nicht mehr die Verknüpfung zum ersten; nach Abmelden des ersten Kontos erbt ein neues Konto nicht dessen Verknüpfungen.
- Text markieren: misslungenes Lesen des Seitentexts blockiert die Seite nicht mehr dauerhaft; Trenner-Leiste stürzt nicht ab, wenn ein Fenster inzwischen zu ist.

### Neu in 0.17.0

- **Ein zentraler `.pdfcanvas`-Ordner** oben im WebDAV-Konto statt einem neben jeder Datei. Bestehende Ordner ziehen beim nächsten Abgleich um (Notizen, sauberes Original, Bilder); der alte Ordner verschwindet nur, wenn er danach ganz leer ist.
- **Sichereres Überschreiben lokaler PDFs:** die neue PDF wird in der App fertig erzeugt und geprüft, dann ins Ziel geschrieben und nachgelesen. Bricht das Schreiben ab (Akku, App beendet), holt die App es beim nächsten Start automatisch nach.

### Neu in 0.16.1

- WebDAV-Dokument ohne Notizen: nur das erste Öffnen wartet auf den Server, danach gleicht die App im Hintergrund ab (Tabwechsel vorher jedes Mal ~1,7 s).

### Neu in 0.16.0

- **Text markieren sofort:** Zeichenpositionen der aktuellen Seite und ihrer Nachbarn werden im Hintergrund vorab gelesen und im Cache gespeichert – kein „Seitentext wird gelesen“ mehr beim ersten Wischen.
- **Schneller Tabwechsel:** das zuletzt geschlossene Dokument bleibt ausgewertet im Speicher und wird beim Zurückwechseln übernommen (nur wenn die Notiz-Datei exakt dem zuletzt Gesicherten entspricht).
- **Splitscreen-Trenner:** Tippen zeigt eine kleine Leiste ✕ ⇄ ✕ – Seiten tauschen oder eine Seite schließen.
- **Mehrere WebDAV-Konten:** jedes Konto als eigener Ordner mit eigenem Namen in der Bibliothek; bestehende Verknüpfungen bleiben beim ersten Konto.

### Neu in 0.15.0

- **Tippen direkt auf dem Papier:** Es gibt kein Eingabefeld mehr. Der Text erscheint nur auf der Seite, mit Cursor an der richtigen Stelle. Ein Tipp in den Text setzt den Cursor dorthin. Unten über der Tastatur bleibt nur die Leiste mit Text, Formel und Code, Größe, Sonderzeichen, Farben und Fertig.
- **Dialoge mittig:** Lange Dialoge (Leeres Heft, WebDAV-Liste) sitzen in der Mitte mit Rand oben und unten. Die Scrollleiste liegt am Rand des Dialogs statt daneben.

### Neu in 0.14.0

- **Getippten Text markieren:** „Text markieren“ funktioniert jetzt auch auf deinen Textfeldern, wortgenau und sofort, auch auf eingefügten Seiten. Eine Markierung bleibt innerhalb eines Textfelds. Verschiebst oder skalierst du das Textfeld, wandert die Markierung mit. Löschst du es, verschwindet sie mit.
- **Getippter Text als normaler PDF-Text:** Beim Speichern als PDF wird getippter Text zu echtem, durchsuchbarem Seitentext, den man in Firefox, Xodo und Co. markieren kann. Wer ihn lieber als verschiebbares Textfeld möchte: Einstellungen → „Getippter Text in der PDF“ → „Textfeld“.
- Kleine Textfelder lassen sich mit dem Text-Werkzeug leichter zum Bearbeiten antippen (größere Trefferfläche).
- Auf dem MatePad geprüft: Textfelder aus Firefox werden zu normalen, bearbeitbaren App-Texten (mit dem Text-Werkzeug draufzippen).

### Neu in 0.13.1

- Übernahme von PC-Änderungen auch auf dem MatePad geprüft, mit einem Test-Server, der per `adb reverse` über USB erreichbar war. Getestet wurden das Übernehmen beim Öffnen aus der Bibliothek und „Übernehmen und speichern“.
- Nur die Debug-App nimmt zum Testen auch `http://localhost` als Server an. Die normale App bleibt bei https.

### Neu in 0.13.0 – Änderungen vom PC übernehmen

- **WebDAV:** Wurde die gespeicherte PDF am PC bearbeitet (Firefox, Xodo …), übernimmt die App das jetzt auch beim Öffnen aus der Bibliothek, im Hintergrund nach dem Öffnen. Neu Markiertes oder Gezeichnetes wird zu normalen Notizen. Verschobene, umgefärbte und gelöschte App-Anmerkungen werden angepasst. Alles bleibt bearbeitbar und lässt sich mit „Rückgängig“ zurücknehmen.
- **Beim Speichern:** Wurde die PDF inzwischen woanders geändert, heißt der erste Knopf jetzt „Übernehmen und speichern“, bei WebDAV und bei einer gespeicherten Datei. Vorher ging nur Überschreiben, wodurch die PC-Änderungen verloren gingen, oder das Öffnen als eigenes Dokument.
- Stehen in der Datei neuere Notizen eines anderen Geräts, wird nichts automatisch übernommen und nichts überschrieben. Es kommt eine Meldung.
- Im Emulator und auf dem MatePad mit dem Test-Server geprüft. Die PC-Bearbeitung war nachgestellt, mit einem echten Firefox ist das noch nicht getestet.

### Neu in 0.12.2

- Stift „Direkt“: Die schnelle Ebene zeichnet den laufenden Strich gebündelt (gleiche Breite = ein Zeichenbefehl). Lange Striche werden dadurch nicht mehr immer zäher. Auf dem MatePad geprüft: Ein langer Strich erscheint vollständig und steht nach dem Absetzen ohne Lücke oder Doppelung in der Seite.
- Viele große Fotos auf einmal können sich beim Laden im Hintergrund nicht mehr endlos gegenseitig verdrängen. Ein gerade geladenes Bild wird dann sofort gelesen.

### Neu in 0.12.1 (auf dem MatePad gemessen)

- Geänderte Tinten-Kacheln werden in ihre vorhandene Grafik-Ebene neu gezeichnet, statt jedes Mal neuen Grafikspeicher anzulegen. Das gilt auch, wenn die ganze Seite neu aufgebaut wird, etwa bei Rückgängig.
- Messung mit einem 200-Seiten-Skript mit rund 24.000 Strichen (90 % der Bilder schneller als …):

  | | 0.11.4 | 0.12.1 |
  |---|---|---|
  | Blättern | 32 ms (99 %: 65 ms) | 19 ms (99 %: 31 ms) |
  | Auswahl verschieben | – | 11 ms |
  | Schreiben + Einarbeiten | – | 14 ms |
  | Radieren (Sprünge quer über die Seite) | 42 ms | 38 ms |
  | Öffnen | 0,3 s | 0,3 s |

  Der Rest beim Radieren liegt im System-Render-Thread, der rund 25 Kachel-Ebenen auf den Bildschirm bringt. Die App selbst braucht dafür unter 1,5 ms pro Bild.

### Neu in 0.12.0 – schneller bei vollen Skripten

- **Tinte in Kacheln:** Die Notizen einer Seite liegen nicht mehr in einer großen Grafik-Ebene, sondern in Kacheln von 256 pt. Radieren, Auswählen und das Einarbeiten frisch geschriebener Striche bauen nur die betroffenen Kacheln neu auf, nicht die ganze Seite. Weit hineingezoomt gibt es nur die sichtbaren Kacheln.
- **Auswahl verschieben:** Die Auswahl liegt beim Ziehen als fertiges Bild vor, statt jeden Strich in jedem Bild neu zu zeichnen.
- **Seitenbilder:** Die Seiten werden direkt in den Grafikspeicher gerendert, ohne ruckelndes Hochladen beim Blättern und ohne neuen Speicher pro Seite. Das Sichtbare hat Vorrang, die gerade offene PDF-Seite wird nicht für jeden Ausschnitt neu gelesen.
- **Papier-Muster:** Punkt- und Karopapier werden nicht mehr in jedem Bild neu aufgebaut.
- **Bilder:** Eingefügte Bilder werden im Hintergrund geladen, statt das Blättern zu blockieren.
- **Sichern:** Unveränderte Seiten werden nicht jedes Mal neu in Text umgewandelt. Bei vollen Skripten ist das ein Bruchteil der Arbeit. Ein Test stellt sicher, dass genau derselbe Text entsteht.

### Neu in 0.11.6

- Die gespeicherte PDF enthält die Notizen nur noch einmal, als komprimierten Anhang. Die zusätzliche, unkomprimierte Kopie pro Seite (`/PieceInfo`) entfällt, weil sie nirgends gelesen wurde. Volle Skripte werden dadurch deutlich kleiner, und der Export braucht weniger Speicher.

### Neu in 0.11.5 (auf dem MatePad getestet)

- **Volle Skripte lassen sich wieder als PDF speichern:** Mit einem 200-Seiten-Skript mit rund 24.000 Strichen lief der Export bei 512 MB Speicher voll und brach ab (die Notizen blieben dabei sicher). Ursachen: über eine Million einzelne Zahlobjekte für die Anmerkungen und eine zweite Kopie aller Notizen. Jetzt dauert der Export etwa 15 Sekunden.
- Die mitgegebene Notizdatei in der PDF ist komprimiert: 52 statt 62 MB beim Test-Skript.
- **„Zieldatei woanders geändert“ ohne Fehlalarm:** Der Downloads-Ordner meldet nach dem Schreiben eine Zeit lang die alte Größe. Verglichen wird jetzt die Datei selbst (Größe und Prüfsumme des Endes). Auf dem MatePad geprüft: Rückfrage bei Änderung von außen, „Nicht überschreiben“ lässt die Datei unangetastet, „Überschreiben“ schreibt sauber, und danach speichert die App ohne Rückfrage.
- Liegen gebliebene Zwischendateien eines abgebrochenen Exports werden aufgeräumt.

### Neu in 0.11.4

**Datensicherheit**
- Unlesbare Notizen öffnen nicht mehr als leeres Dokument (der nächste Strich hätte sie überschrieben). Das Öffnen bricht mit einer Meldung ab, die Datei bleibt unangetastet, und eine Kopie `.bad-…` liegt außerhalb der Sicherungs-Runde.
- Alle Editor-Fenster schreiben über eine gemeinsame Warteschlange: Wer gleich nach dem Schließen wieder öffnet, sieht den neuesten Stand.
- Notizen werden nur noch per atomarem Umbenennen ersetzt; klappt das nicht, bleibt die alte Datei stehen und „ungesichert“ wird angezeigt.
- Zieldatei woanders geändert (Xodo am PC, anderes Gerät): Sie wird nicht mehr ungefragt überschrieben.
- Die Zieldatei wird erst ganz geschrieben und dann gekürzt, damit sie nie leer oder halb ist.
- „Die vom Server“ und die automatische Übernahme können nicht mehr durch ein gleichzeitiges Speichern rückgängig gemacht werden.
- Die gespeicherte PDF trägt jetzt den Stand-Stempel der Notizen. Ein Gerät mit älterem Stand übernimmt so die neueren Notizen aus der eigenen Zieldatei.
- Nichts Laufendes überschreibt mehr ein Dokument, das im anderen Fenster offen ist.
- Ist die Bibliothek unlesbar, räumt der Hintergrund-Job nichts mehr als „verwaist“ weg.

**Ungereimtheiten wie Lasso/Ausschnitt**
- Der Formen-Knopf bleibt bei den Grundformen, wenn es einen eigenen Schaltzeichen-Knopf gibt. Die gewählte Gruppe wird nach dem Neustart richtig angezeigt.
- „Finger schreibt“ schaltet sich nach Neustart oder Splitscreen nicht mehr selbst aus.
- Deckkraft, Druck an/aus und Druckstärke werden gespeichert.
- „Letztes Werkzeug“ springt zum vorigen Werkzeug, nicht zur vorigen Form.
- Die Kalibrierung zeigt „aus“, wenn der Druck aus ist.
- Das Lineal erscheint im zweiten Fenster mit.
- Lesezeichen mit Standardnamen („Seite 5“) zeigen nach dem Verschieben von Seiten die richtige Nummer.
- Umbenennen einer Datei im Ordner oder auf WebDAV benennt auch den Bibliothekseintrag um.
- „Standard-Papier“ in den Einstellungen zeigt das echte Standard-Papier, nicht das des Hefts.
- „Gehe zu Seite“ mit Seitenversatz trifft nach dem Verschieben von Seiten die richtige Seite.
- Langes Drücken in der Liste öffnet das Menü wie bei den Kacheln. Die Suche verhält sich in beiden Ansichten gleich.
- Gedrehte Seiten erscheinen in den Vorschaubildern der Bibliothek und der Seitenübersicht richtig.
- Ein Dokument nur mit Lesezeichen zählt jetzt überall als „mit Notizen“.
- „Leeres Heft“ merkt sich die Vorlage.
- „WebDAV“ im Menü meldet, wenn man abgemeldet ist.

**Weitere Fehler**
- Der Rechner zeigt 470k nicht mehr als „47“.
- Die Suche zählt alle Treffer.
- Ein Kommentar `/*/` im Code-Block wird richtig hervorgehoben.
- Beim Zusammenfügen bleiben keine Temp-Dateien liegen.
- Textmaße stimmen auch während eines Exports im Hintergrund.

**Leistung**
- Striche werden gebündelt gezeichnet: viel weniger Zeichenbefehle beim Aufbau einer Seite.
- Der Radierer baut die Seite höchstens alle 60 ms neu auf.
- Die Lasso-Auswahl testet gegen eine Fläche statt gegen jeden Lasso-Punkt.
- Ausgewählte Striche werden schneller ausgeblendet.
- Der Export hält große Skripte nicht ganz im Speicher. Das Lesen des Suchtexts läuft mit Hintergrund-Priorität.
- Die verdeckte Bibliothek rendert keine Vorschaubilder mehr.

### Neu in 0.11.3

- **Ausschnitt und Auswahl getrennt:** Lasso/Rechteck merkt sich jedes Werkzeug selbst.
- **Notizen gehen beim Schließen noch in die Nextcloud:** Wer innerhalb von 15 s nach dem letzten Strich schließt oder den Tab wechselt, verliert den Upload nicht mehr. „Verwerfen“ lädt den alten Stand auch ohne PDF-Ziel hoch.
- **Ausschnitte sicher gespeichert:** Das Bild wird erst unter seinem Namen abgelegt, wenn es ganz geschrieben ist (vorher konnte eine halbe Datei hochgeladen oder exportiert werden). Ein unlesbares PNG beim Export wird nicht mehr still übergangen.
- Lasso-Ausschnitt in Form einer Acht wird nicht mehr verworfen.
- „Öffnen mit“, während der Editor nach „Zurück“ noch speichert: Der Editor bleibt mit dem neuen Dokument offen.
- Bildnamen aus fremden PDFs dürfen keine Pfade mehr enthalten.
- Keine falsche Meldung „schon im anderen Fenster offen“, wenn die geteilte Ansicht während des Ladens geschlossen wird.

### Neu in 0.11.2

- **Nur noch ein Editor:** „Öffnen mit“ aus einer anderen App, während der Editor schon läuft, öffnet die PDF als Tab im selben Editor statt in einem zweiten Fenster. Ist sie schon offen und unverändert, wird nur dorthin gewechselt.
- **WebDAV-Meldung nur einmal:** Ist der Server nicht erreichbar, kommt „nicht hochgeladen“ beim Speichern im Hintergrund nur einmal, bis ein Upload wieder klappt.
- **Verwaiste Bilder:** Bilder und Ausschnitte, die in keinen Notizen (auch nicht in Sicherungen oder im Papierkorb) mehr vorkommen, werden nach einer Woche gelöscht.
- **Leerer Lasso-Ausschnitt:** Ein Lasso ohne Fläche (nur ein Strich) legt kein unsichtbares Bild mehr an.
- **Ohne Notizen geöffnet, alles rückgängig:** Schließen fragt nicht mehr nach „Änderungen behalten?“.
- Dokument war schon im anderen Fenster offen: dorthin wechseln statt nur zu melden.

### Neu in 0.11.1
- **Ausschnitt mit Lasso ist freigestellt:** außerhalb der Lasso-Linie ist das Bild durchsichtig (PNG) statt weiß; der Rechteck-Ausschnitt bleibt ein JPEG. Beim Speichern als PDF bleibt die Durchsichtigkeit erhalten.
- **Abgleich unabhängig von der Geräte-Uhr:** jeder Speicherstand bekommt einen Stempel, der sicher größer ist als der letzte bekannte (auch der vom Server) – eine vorgehende Uhr auf einem anderen Gerät lässt neue Notizen nicht mehr „älter“ aussehen.
- **„Zwei Fassungen“** zeigt das Datum der Server-Fassung nur noch, wenn es plausibel ist.
- **„Änderungen behalten?“** fragt bei einem Skript ohne Speicherziel nur einmal: nach „Nur in der App behalten“ kommt die Frage für dieses Skript nicht wieder.
- **Texte aus anderen Apps auf gedrehten Seiten** (FreeText ohne eigenes Erscheinungsbild) wurden nicht angezeigt – sie werden jetzt umgewandelt.
- **Lasso** bei vielen Strichen schneller (erst das umgebende Rechteck, dann die Punkte).
- **Automatische Tests** (`android/app/src/test`, Robolectric): Notizdatei lesen/schreiben, Als-PDF-Speichern samt Wieder-Einlesen, Rundweg über ein anderes Programm. Laufen bei jedem Release-Build mit (`./gradlew testDebugUnitTest`).
- Der Ordner ist jetzt ein **Git-Repository** (APKs ausgenommen).

### Neu in 0.11.0
- **Cloud-Abgleich im Hintergrund:** ein mit WebDAV/Nextcloud verknüpftes Skript öffnet sofort mit dem Stand auf dem Gerät; die Notizen vom Server werden danach abgeglichen. Dort neuer und hier nichts geändert → werden übernommen (der alte Stand bleibt als Sicherung), beide geändert → die App fragt wie bisher.
- **Große Notizdateien laden schneller**, und beim Öffnen zeigt eine **Ladeanzeige** den Schritt samt Fortschritt (Kopieren, Seiten lesen, Notizen laden …).
- **Tipp-Gesten:** Zwei-Finger-Tipp = Rückgängig, Drei-Finger-Tipp = Wiederholen. Unter Einstellungen → Gesten lässt sich jedem Tipp ein anderer Befehl geben (Radierer, Letztes Werkzeug, Nachtmodus, Seite einpassen) oder keiner.
- **Bildschirm anlassen**, solange ein Dokument offen ist (Einstellungen → Ansicht, abschaltbar).
- **Seitenzahl-Versatz:** hat die PDF keine eigenen Seitennummern, lässt sich in „Gehe zu Seite“ angeben, welche Seite die aufgedruckte „1“ trägt – Anzeige und Sprung rechnen dann damit.
- **Echte PDF-Anmerkungen:** Striche, Marker, Formen, Texte und Markierungen werden als Anmerkungen gespeichert, die Xodo & Co. verschieben, umfärben und löschen können; solche Änderungen übernimmt die App beim nächsten Öffnen. Einstellungen → Speichern → „Notizen in der PDF“: Bearbeitbar | Fest.
- **Fester Signaturschlüssel** (`android/keystore/pdf-canvas.keystore`): Updates lassen sich von jedem Rechner aus bauen und über die installierte App installieren. Die Datei sichern – ohne sie geht kein Update mehr.
- **Einstellungen** breiter, mit Bereichen links (Schreiben, Gesten, Ansicht, Leiste, Speichern, Papier).
- Intern: `EditorActivity` und `DocumentView` in kleinere Dateien aufgeteilt (`Editor*.kt`, `Document*.kt`).

### Neu in 0.10.14
- **Schnelleres Öffnen großer Skripte:** eine schon bekannte PDF wird nicht mehr neu kopiert und eingelesen, wenn der Anbieter keine Änderungszeit liefert („Öffnen mit“ aus einer anderen App) oder sich nur der Zeitstempel geändert hat (z. B. nach dem Abgleich durch die Nextcloud-App). Die zuletzt selbst gespeicherte Fassung wird am Inhalt wiedererkannt.

### Neu in 0.10.13
- **Stift-Liste kleiner:** „Bearbeiten“ ist eine schlichte Zeile; „Stift löschen“ steht nur noch klein unten auf der Bearbeiten-Seite – kein versehentliches Löschen mehr.
- **Gerades Scrollen:** schnelles Wischen nach unten/oben bleibt senkrecht, auch hineingezoomt; seitlich schiebt es erst bei einer deutlich schrägen oder waagerechten Bewegung.

### Neu in 0.10.12
- **Fremde Anmerkungen – Einstellung:** Einstellungen → „Notizen aus anderen Apps“: „Umwandeln“ (bearbeitbar, wie bisher) oder „Einbetten“ (fest in der Anzeige). Gilt für PDFs, die danach zum ersten Mal geöffnet werden.
- **Ausschnitt:** neues Werkzeug in der Leiste – Rechteck oder frei umranden, der Bereich (Seite samt Notizen) wird zum Bild, das sich verschieben, skalieren, kopieren und in ein anderes Dokument einfügen lässt. Nochmal antippen: Lasso/Rechteck.
- **Frei schieben:** die Seite lässt sich in alle Richtungen schieben, auch wenn sie ganz auf den Schirm passt; senkrechtes Scrollen bleibt gerade.
- **Rand auf einer Seite** verschiebt die anderen Seiten nicht mehr.
- **Aufgedruckte Seitenzahlen:** hat die PDF eigene Seitennummern (römisch, Zählung ab dem Inhalt), zeigt die Seitenanzeige sie mit an, und „Gehe zu Seite“ nimmt die aufgedruckte Nummer.
- **„Ein Knopf“ für Stifte:** das Fenster zeigt erst nur die Stifte mit „Löschen“ und „Bearbeiten“; der Stil liegt auf einer eigenen Seite.
- **Text markieren:** eigene Farbe wählbar.

### Neu in 0.10.11
- **Anmerkungen aus Xodo & Co. sichtbar:** beim Öffnen werden fremde PDF-Anmerkungen in eigene Notizen umgewandelt und sind damit bearbeitbar – Freihand, Textmarker, Markierungen, Unter-/Durchstreichen, Linien/Pfeile, Rahmen/Ellipsen, einfacher Text. Alles andere (Stempel, gefüllte Flächen …) wird fest in die Anzeige eingebettet. Gilt auch für schon geöffnete Dokumente (beim nächsten Öffnen). Das Original bleibt unangetastet; beim Speichern ersetzen die Notizen die umgewandelten Anmerkungen (keine Doppelten).

### Neu in 0.10.10
- **Schneller öffnen:** ein schon geöffnetes Skript ist in Bruchteilen einer Sekunde da (269 Seiten: ~0,2 s statt mehrerer Sekunden) – Seitengrößen werden gemerkt, fremde PDFs nicht mehr komplett vorgeladen, eigene nur noch einmal gelesen.
- **Ohne Netz:** der WebDAV-Abgleich beim Öffnen gibt nach wenigen Sekunden auf und öffnet die lokale Kopie; ein fehlgeschlagener Upload wird gemeldet und beim nächsten Speichern nachgeholt. Notizen werden immer zuerst lokal gesichert.
- **Leiste:** Griff oben und Rückgängig/Wiederholen unten stehen fest, nur die Werkzeuge dazwischen scrollen.
- **Suchen im Dokument:** deutlich schneller; mehrere Wörter müssen nur auf derselben Seite stehen, Trennstriche am Zeilenende („elektri- sche“) stören nicht mehr.
- **WebDAV:** der direkte Zugang heißt überall „WebDAV“ und geht mit jedem WebDAV-Server (Nextcloud wird automatisch erkannt).
- **Einstellung „Stifte in der Leiste“:** „Jeder einzeln“ oder „Ein Knopf“.
- **Durchsicht (Logik/Stabilität):** unlesbare Notizdatei wird gesichert statt überschrieben; Notizen und Bibliotheksliste werden mit fsync geschrieben; Speichern-Fehler werden angezeigt und wiederholt; fehlgeschlagener Export lässt das Dokument offen; schnelles Wechseln zwischen Dokumenten kann keinen alten Ladevorgang mehr einspielen; Rückgängig schließt ein offenes Textfeld zuerst ab; Absturz bei Text auf sehr kurzen Seiten behoben.

### Neu in 0.10.9
- **Auto-Seite am Heftende:** auf der letzten Seite eines Hefts weiter nach oben schieben – „+ Neue Seite“ erscheint, loslassen hängt eine Seite mit dem Heft-Papier an (Rückgängig nimmt sie wieder weg). Gilt auch, wenn die letzte Seite eine eingefügte leere Seite ist, und für ältere Hefte ohne gemerktes Papier.
- **Heft-Papier nachträglich ändern:** Menü → „Heft-Papier“ stellt Muster, Abstand, Farben oder Vorlage aller Heftseiten auf einmal um; Notizen bleiben, Rückgängig stellt das alte Papier wieder her. In einer normalen PDF heißt die Zeile „Papier leerer Seiten“ und ändert nur die eingefügten Seiten.
- **Teilen:** Menü → „Teilen“ gibt die PDF samt Notizen an eine andere App (Mail, Messenger, Nextcloud-App …).
- **Bibliothek durchsuchen:** Lupe oben filtert Dokumente und Ordner nach Namen (Kachel- und Listenansicht).
- **Gehe zu Seite:** beim Blättern erscheint „3 / 12“; antippen und Seitenzahl eingeben springt dorthin.
- **Stift:** ein Stift-Aufsetzen, das das Tablet als Finger meldet, zählt direkt nach dem Schweben an derselben Stelle trotzdem als Stift; Leisten-Knöpfe hängen nach dem Schweben nicht mehr im Hover-Zustand. (Anlass: „Stift kann bei 0.10.8 nichts mehr antippen oder schreiben, nur Schweben geht“ – im Emulator mit Android 10 und 15 nicht nachstellbar, Ursache offen.)
- **Bibliothek:** Kacheln zeigen das Papier eingefügter Seiten (vorher weiß).

### Neu in 0.10.8
- **Leeres Heft mit allen Papier-Einstellungen:** Muster, Abstand, Linienfarbe (+Deckkraft), Papierfarbe und eigene Vorlagen – dieselbe Auswahl wie bei „Neue Seite“; Format und Seitenzahl werden gemerkt. „Erstellen und Papier als Standard merken“ übernimmt das Papier als Standard.
- **Das Heft merkt sich sein Papier:** „Rechts 90 mm“, andere Ränder und „+ Karoseite/Linienseite“ nutzen Abstand und Farben des Hefts statt des Standard-Papiers; „Neue Seite“ startet mit dem Heft-Papier (auch mit dessen Vorlage). Gilt ebenso beim PDF-Speichern.
- **Hefte aus einer Vorlage bleiben klein:** alle Seiten teilen sich eine Kopie der Vorlage (10 Seiten ≈ 5 kB statt 10 Kopien); beim Export ebenso.
- **Vorlage hinzufügen:** der Dialog bleibt offen, die neue Vorlage ist danach gleich ausgewählt.
- **Papier-Vorschau:** zeigt auch bei großem Abstand (10–15 mm) eine Linie; der Abstand-Regler zeigt den gerundeten Wert (10.0 statt 9.9 mm).
- **Gleicher Name:** ein zweites neues Dokument mit demselben Namen heißt „… (2)“ statt doppelt in der Bibliothek zu liegen.

### Neu in 0.10.7
- **Zoomen flüssig:** während des Pinch-Zooms wird die Seiten-Ebene nur gestreckt statt bei jeder Zoomstufe neu gerastert; scharf neu aufgebaut wird danach, höchstens eine Seite pro Bild. Stark hineingezoomt hält die Ebene nur den sichtbaren Ausschnitt plus Rand (vorher fiel sie dort auf „jedes Bild alle Linien“ zurück). Emulator, 3 volle Seiten: Pinch-Zoom Median 500 → 200 ms pro Bild, Ausreißer bis 5 s → höchstens 0,45 s.
- **Nach viel Schreiben:** frische Striche liegen in einer eigenen kleinen Ebene (nur so groß wie die Striche) statt jedes Bild einzeln neu gezeichnet zu werden; eingearbeitet wird nach 2,5 s Pause und nie während Schreiben/Schieben.
- **Sichern ohne Ruckeln:** Notizen werden mit einem eigenen JSON-Schreiber gespeichert (gleiche Ausgabe, ~10× schneller, kaum Speichermüll) – betrifft das Sichern nach jeder Schreibpause, den PDF-Export und den Nextcloud-Upload.
- **Bibliothek:** liest Notizdateien ohne Zeitstempel am Ende nicht mehr komplett ein; Statuszeilen werden nur noch für die Listenansicht berechnet.

### Neu in 0.10.6
- **Pfeil-/Linienende ziehen:** die Form bleibt beim Ziehen sichtbar (die Vorschau hatte Farbe 0 = durchsichtig – in jedem Stift-Modus).
- **Viel Geschriebenes bleibt flüssig:** die Tinte jeder Seite liegt als fertige Grafik-Ebene (RenderNode, auf der GPU zwischengespeichert) vor, statt bei jedem Bild alle Linien neu zu zeichnen. Neue Striche kommen zuerst obendrauf und werden erst in einer Schreibpause (1,2 s) eingearbeitet. Emulator mit 3 vollen Seiten: Verschieben 2700 → 150 ms pro Bild, Schreiben 1450 → ~100 ms (Emulator-Grenze).
- **Schnelleres Laden:** eigener JSON-Leser für die Notizen (25× schneller als org.json); die Bibliothek liest für das Notiz-Datum nur noch das Dateiende (Start mit vollem Dokument: 31 s → 0,5 s im Emulator).

### Neu in 0.10.5
- **Stift „Direkt“/„Mit Vorhersage“:** beim Verschieben, Größe-Ziehen, Linienenden-Ziehen und Zuschneiden wird die Front-Buffer-Ebene ausgeblendet. Auf dem MatePad verdeckte sie während der Berührung die normale Anzeige – das Objekt war bis zum Loslassen unsichtbar.

### Neu in 0.10.4
- **Stift „Direkt“/„Mit Vorhersage“:** der laufende Strich wird bei jedem Punkt ganz neu in den Front-Buffer gemalt – auf Geräten, deren Front-Buffer intern zwei Puffer tauscht (vermutlich das MatePad), verschwand er sonst kurz und wurde am Ende nachgemalt.
- **Auswahl ins andere Splitscreen-Fenster ziehen:** die Auswahl schwebt sichtbar unter dem Finger mit (vorher abgeschnitten, bis man losließ).
- **Neue Seite:** Abstand, Linienfarbe und Papierfarbe wie bei „Rand & Papier“ einstellbar, optional als Standard merken.
- **Hover-Name an den Werkzeugen:** feste Größe, damit statt eines leeren Kästchens der Name erscheint.

### Neu in 0.10.3
Großer Fehler-Durchgang (Code-Prüfung + Emulator):
- **Kein Datenverlust mehr bei laufendem Export:** Notizen speichern hat einen eigenen Faden; die PDF gilt erst nach erfolgreichem Export als gespeichert; Schließen während eines Exports wird nicht mehr verschluckt; keine Abstürze durch Timer nach dem Schließen.
- **Handballen-Erkennung:** solange der Stift schwebt oder gerade abgehoben wurde, verschiebt/markiert ein aufliegender Finger nichts und öffnet kein Menü.
- **Kein ungewolltes Begradigen** von Handschrift mehr – nur fast gerade Striche werden zur Linie.
- Auswahl: nichts verschwindet mehr beim Wechsel der Auswahl, kleine Objekte lassen sich verschieben, Ziehpunkte am Seitenrand greifbar, Größe-Ändern skaliert auch die Strichdicke, Stift-Tippen im Auswahl-Werkzeug wählt Striche.
- Striche/Radieren dürfen knapp neben der Seite beginnen; am Lineal mit dem Stift zeichnen, während der Finger es hält; Teil-Radierer löscht Text/Bilder; Seite drehen verzerrt keine Bilder mehr.
- „Verwerfen“ fragt nach; alles Rückgängig gemachte gilt nicht als Änderung; Tastatur-Hülle startet den Editor nicht mehr neu.
- Splitscreen: Menüs erscheinen am Menüknopf; Tab-Anzahl als Zahl am Menüknopf.
- Bibliothek: kompaktere Ordner-Kacheln, Umbenennen/Löschen auch in Ordnern und Nextcloud, verlorene Ordner-Freigabe wird angezeigt („neu verknüpfen“), Nextcloud-Dateien öffnen ohne erneuten Download (auch offline), Ansicht bleibt beim Zurückkommen stehen.
- Abmelden bei Nextcloud behält die Verknüpfungen; Downloads/Vorschauen/Liste werden abbruchsicher geschrieben; alte Vorschauen, Backups und Fotos werden aufgeräumt (Notizen kommen erst in einen Papierkorb, 30 Tage).
- Eigene Vorlagen umbenennen/löschen (lange drücken), Textmarker hat eigene Farbe, %-Felder, Texte vereinheitlicht, kurze Hinweise verschwinden schneller.

### Neu in 0.10.2
- **Lange drücken** (Finger, ½ s) auf dem Papier öffnet ein Menü an der Stelle:
  - auf einem Objekt: Kopieren, Ausschneiden, Farbe ändern, Löschen (Objekt wird dabei ausgewählt);
  - auf leerem Papier: Einfügen (falls etwas kopiert ist – genau an der Stelle, auch andere Seite/Dokument/Fenster),
    Text hier, Bild hier, Neue Seite danach.
- Zwischenablage der App; Auswahl-Leiste hat jetzt Kopieren und Ausschneiden (Duplizieren mit eigenem Symbol).

### Neu in 0.10.1
- Schweben: kein Kreis mehr über der Seite; stattdessen heben Leisten-Knöpfe sich hervor, wenn Stift/Maus darüber
  schwebt, und zeigen nach kurzer Zeit ihren Namen (wie ein Tooltip mit der Maus).
- Zuschneiden über einen Knopf in der Auswahl-Leiste (nur bei einem einzelnen Bild); erst dann erscheinen die Kanten-Balken.
- Mit dem Finger auf ein Objekt tippen wählt es aus (Strich, Form, Text, Bild – mit jedem Werkzeug, wenn der Finger
  nicht schreibt); daneben tippen hebt die Auswahl auf. Ziehpunkte und Verschieben gehen dann ebenfalls mit jedem Werkzeug.

### Neu in 0.10.0
- **Hänger beim Öffnen**: Front-Buffer wird nur noch angelegt, wenn der Stift „Direkt“ steht; Huaweis Systembibliothek
  lädt nur bei „Mit Vorhersage“ und im Hintergrund. Stift steht jetzt standardmäßig auf **Normal**.
- **Hänger-Melder** (`CrashLog`): reagiert der Haupt-Thread 6 s nicht, wird festgehalten, woran er hängt; beim nächsten
  Start bietet die Bibliothek den Bericht an („Die App hing“).
- Hineingezoomt seitlich weit über den Seitenrand schiebbar (bis ~45 % der Breite) – am Rand in der Bildschirmmitte schreiben.
- Auswahl umfärben **je Art**: bei gemischter Auswahl Liste „Alle / Stift / Formen / Marker / Text“ mit ihrer Farbe.
- **Bilder**: mit dem Finger verschiebbar (auch wenn der Finger sonst nur schiebt); **zuschneiden** über Balken in den Kantenmitten.
- **Achsen**: Ziehpunkte an den Enden; Kreuz alle vier (−x, +x, +y, −y), einfache Achsen +x und +y – jedes einzeln länger/kürzer.
- **Neue Seite**: Menü mit Format (wie diese, A4/A5 hoch/quer) und Papier (Karo, Linien … oder **eigene Vorlage**).
  Eigene Vorlagen = beliebige PDF (erste Seite), in `files/templates`, beim Export als Vektor eingebettet (`Templates.kt`).
- Kurz „Gespeichert“, wenn beim Verlassen der App oder Schließen die PDF gespeichert wurde.

### Neu in 0.9.9
- **Kachel-Ansicht der Bibliothek** (Umschalter oben neben „Nextcloud“, `LibraryGrid.kt`):
  - „Zuletzt geöffnet“ als Reihe mit Vorschau der ersten Seite samt Notizen und Rändern.
  - Ordner als Kacheln: verknüpfte Ordner (Gerät/Nextcloud-App) und Nextcloud direkt; antippen = hineingehen,
    Pfad oben („Bibliothek › Nextcloud › Test“) zum Zurückspringen, System-Zurück geht einen Ordner hoch.
  - PDF-Vorschau: Dateien in Ordnern direkt; Nextcloud-Dateien aus der eigenen Kopie (falls schon geöffnet),
    sonst über den Vorschau-Dienst des Servers (falls der PDFs kann), sonst Symbol. Zwischengespeichert in `cache/thumbs`.
  - Sortieren Datum | Typ | Name; Ordnerfarben über „⋮“ (nur Anzeige in der App).

### Neu in 0.9.8
- Speichern nach dem Modell „Notizen oft, PDF selten“:
  - Notizen lokal nach jeder kurzen Pause (1,5 s, wie bisher).
  - Nextcloud direkt: nur die Notizdatei (`.pdfcanvas/<sha>.json`, wenige KB) 15 s nach einer Pause (`Nextcloud.pushInk`).
    Liegt dort eine andere Fassung, passiert nichts – der nächste PDF-Upload fragt dann.
  - Die PDF (groß) beim Schließen, beim Verlassen der App/Sperren und sonst höchstens alle 10 min
    (vorher 20 s nach jeder Pause → in Vorlesungen sehr viele volle Uploads).

### Neu in 0.9.7
- Ziehpunkte an der Auswahl: Ecken vergrößern/verkleinern (Gegenecke bleibt stehen), bei Linie/Leitung/Pfeil beide Enden einzeln ziehen.
  Eine einzelne Form (Linie, Achsen, Schaltzeichen …) zeigt nur die Ziehpunkte, keinen Auswahlkasten.
- Auswahl über Seiten hinweg ziehen: frei verschiebbar, am oberen/unteren Rand scrollt die Ansicht mit, landet auf der Seite unter dem Finger.
- Einstellungen: statt zwei Schaltern eine Wahl „Stift: Normal | Direkt | Mit Vorhersage“; Vorhersage ist jetzt standardmäßig aus.
- Radierer-Auswahl („Markierung“ u. a.): Knöpfe brechen nicht mehr um und rutschen nicht mehr nach unten (Grundlinien-Ausrichtung aus).

### Neu in 0.9.6
- Vorhersage: bleibt der Stift stehen (kein neuer Punkt nach ~2 Bildern), wird das vorausgezeichnete Stück wieder weggenommen.
  Vorher ragte die Linie beim Anhalten/Langsamwerden über den Stift hinaus und sprang zurück – mit Google- wie Huawei-Vorhersage.

### Neu in 0.9.5
- Splitscreen: Trenner in der Mitte ziehen (20–80 %, wird gemerkt); nur noch **ein** Menü-Knopf, das Menü gilt dem aktiven Fenster.
- Auswahl im Splitscreen ins andere Fenster ziehen: Zielfenster leuchtet, beim Loslassen wandert sie in das andere Dokument
  (Ausschneiden hier, Einfügen dort, je ein Rückgängig-Schritt).
- Vorhersage ruhiger: höchstens ~1 Bild voraus, max. 16 dp, nur ungefähr in Schreibrichtung; Schalter „Strich vorhersagen“.
- Schaltzeichen im Formen-Menü (Umschalter Formen | Schaltzeichen), nicht mehr unter „+“.

### Neu in 0.9.4
- Absturz behoben: Seite sollte nach dem Schließen noch gerendert werden (`RejectedExecutionException` aus `PageRenderer`).
- Keine Lücken mehr beim Schreiben: beim Wegwischen der Vorhersage wird alles vom laufenden Strich im Rechteck neu gemalt (Schleifen).
- Kein kurzes Hängen mehr nach Schreibpausen: Notizen/Export werden im Hintergrund in JSON gewandelt (`DocState.snapshot()`).
- Glattere Tinte: fertige Handstriche werden geglättet (Lage leicht, Breite stärker), Zittern unter 1,2 px ignoriert.
- Auswahl: „Farbe ändern“ mit Farbwähler statt Stiftfarbe; Lasso-Panel mit Lasso/Rechteck.
- Schneller öffnen: normale PDFs werden nicht mehr mit PDFBox nach App-Daten durchsucht (Byte-Vorabtest),
  gespeicherte Datei wird nur neu eingelesen, wenn sie sich geändert hat; weggescrollte Seiten werden nicht mehr gerendert.

### Neu in 0.9.3
- **Huawei-Stiftvorhersage** (Pencil Engine, `com.huawei.stylus:penengine:11.1.0.300`, `HuaweiInk.kt`): auf Huawei-Tablets mit
  EMUI 11 / HarmonyOS 2 kommt die Vorhersage aus dem System (`com.huawei.penkit.impl`), sonst wie bisher androidx.
  Einstellungen → „Stift ohne Verzögerung“ zeigt auf Huawei-Geräten, ob sie greift. Kein Huawei-Konto, kein Netz nötig.

### Neu in 0.9.2
- Erklärtexte entfernt: keine Hinweis-Absätze mehr in Panels und Dialogen, keine Untertitel an Schaltern.
  Geblieben sind nur Fehlermeldungen, leere Zustände und wenige Kurzzeilen (Leiste bearbeiten, App-Passwort, Druck-Kalibrierung).

### Neu in 0.9.1
- **Rückgängig und Wiederholen fest unten in der Leiste**, immer sichtbar (auch eingeklappt); nicht mehr über „Leiste bearbeiten“ entfernbar.
- Leisten-Knöpfe 44 dp, damit die Standard-Leiste komplett auf den Bildschirm passt.
- In der App angelegte Hefte: beim Speichern „In ‚Ordner‘ speichern“ / „Speichern unter“, Dateiname ohne „annotiert“.
- Bibliothek zeigt, in welchem verknüpften Ordner ein Dokument gespeichert ist.

### Neu in 0.9
- **Ordner verknüpfen** (Bibliothek → „Ordner“): ein Ordner auf dem Gerät oder aus der **Nextcloud-App**. PDFs darin öffnen,
  direkt in die Datei speichern, die jeweilige App synchronisiert. Beim ersten Speichern zusätzlich „Kopie in <Ordner>“.
  Der direkte Nextcloud-Zugang (App-Passwort, mit Kollisionsfrage) bleibt daneben bestehen.
- **Notizen reisen in der PDF mit**: jede gespeicherte PDF enthält das saubere Original und die Notizen (plus eingefügte Bilder)
  als Anhang. Öffnet man sie auf einem anderen Gerät oder nach Neuinstallation, ist alles wieder bearbeitbar.
  Die Datei wird dadurch etwa doppelt so groß. Neuere Notizen aus der Datei werden beim Öffnen übernommen (eigene als Sicherung).
- Wird eine solche Datei neu geöffnet, speichert die App ohne Nachfrage wieder dorthin.
- Nach „Als PDF speichern“ fragt das Schließen nicht mehr; „Verwerfen“ geht zum zuletzt gespeicherten Stand zurück.
- **Design überall angeglichen**: Leiste mit fester Knopfgröße (scrollt, wenn sie zu lang wird); Auswahl, Lasso und Lineal in der
  Akzentfarbe; Seiten-Übersicht, Seiten-Menü, Lesezeichen und Ja/Nein-Fragen als dunkle Panels; einheitliche Knöpfe
  (Hauptaktion rechts, „Löschen“ rot), einheitliche Eingabefelder; Symbole statt ★/✎; einheitliche Radien.

### Neu in 0.8
- **Leiste frei zusammenstellen wie bei Xodo**: unten in der Leiste „Leiste bearbeiten“. Oben steht die Leiste (antippen = entfernen,
  halten und ziehen = sortieren), darunter alle Werkzeuge (antippen oder hochziehen = hinzufügen). Stift und Marker beliebig oft,
  jeder mit eigener Farbe/Breite. Formen und Schaltzeichen sind getrennte Werkzeuge; dazu Lineal, Geodreieck, Bild, Foto,
  neue Seite, Rechner, Rand, Rückgängig/Wiederholen.
- **Runder Menü-Knopf oben links** statt der Leiste mit Namen: darin „Zurück zur Bibliothek“, Navigation, Speichern, Export,
  Einstellungen. Ein Punkt am Knopf zeigt, wenn etwas nicht gespeichert ist. „Zurück“ ist nicht mehr in der Werkzeugleiste.
- **Schließen fragt bei Änderungen**: Speichern, nur in der App behalten oder **Verwerfen** (Stand beim Öffnen wiederherstellen).
- **Werte eintippen**: die Zahl rechts neben jedem Schieber (mm, %, pt …) ist ein Eingabefeld.
- **Radierer**: auswählbar, was er löscht (Stift, Marker, Formen, Text, Markierung, Bilder).
- **Formerkennung und gerade Linie beim Halten** einzeln abschaltbar (Stift-Panel und Einstellungen).
- **Akzentfarbe** in den Einstellungen wählbar.
- Das „+“ neben den Seiten ist weg; Seite und Rand gibt es im „+“ (Einfügen) der Leiste.
- **Stift ohne Verzögerung flackert nicht mehr**: fertige Striche bleiben in der schnellen Ebene stehen, bis die Seite sie
  nachweislich selbst zeigt (Frame-Commit), statt nach festen zwei Bildern gelöscht zu werden.
- **Absturz-Bericht**: stürzt die App ab, bietet die Bibliothek beim nächsten Start an, den Bericht zu teilen (nichts wird automatisch verschickt).

### Neu in 0.7.1
- **Lasso nach Teil-Radieren**: Der Teil-Radierer zerlegt einen Strich jetzt in echte Einzelstriche. Radierst du die Mitte weg,
  kannst du jede Hälfte für sich lassoen. Ältere so radierte Striche werden beim ersten Lasso auf der Seite automatisch zerlegt.
- **Lokale Dokumente in die Nextcloud hochladen** (Hefte, Fotos-PDFs, Dateien vom Gerät): Bibliothek „···“ oder Pille →
  „In Nextcloud hochladen“ → Ordner wählen (auch „Neuer Ordner“) → „Hier hochladen“. Gibt es den Namen schon, wird
  „Name (2).pdf“ genommen. Danach wie jedes Nextcloud-Skript: einmal „Original überschreiben oder Kopie“, Sync mit Kollisionsfrage.

### Neu in 0.7 (Speichern & Nextcloud-Sync)
- **Beim ersten Speichern fragt die App: „Original überschreiben“ oder „Als Kopie“** (Nextcloud: `Skript annotiert.pdf` daneben,
  lokal: Ort wählen). Gilt danach für dieses Dokument; umstellen über Pille → Nextcloud.
- **Überschriebene Originale bleiben bearbeitbar**: jede gespeicherte PDF trägt die Herkunft (`PdfCanvasSource` im PDF-Info).
  Öffnet man sie wieder, nimmt die App das saubere Original + Notizen statt die Striche doppelt zu zeigen.
  In der Nextcloud liegt das saubere Original dafür einmalig in `.pdfcanvas/src/<sha>.pdf` (für andere Geräte).
- **Zwei Fassungen → du entscheidest**: Vor jedem Hochladen prüft die App, ob in der Nextcloud noch der Stand liegt, den sie kennt
  (ETag von Notizen und PDF). Wenn nicht (anderes Gerät oder PDF am PC geändert): Dialog „Diese hier behalten“ /
  „Die aus der Nextcloud“. Beim Öffnen genauso, wenn auf beiden Seiten geändert wurde; nur dort geändert → still übernommen.
  Ersetzte eigene Notizen bleiben als Sicherung in der App (`ink/<sha>.json.bak-…`), Nextcloud hebt ersetzte Dateien unter „Versionen“ auf.
  Keine Konfliktkopien mehr, auch nicht beim ersten Speichern auf einem zweiten Gerät.
- Nextcloud-Feld „Ordner mit den Skripten“ heißt jetzt **Startordner** (nur Startpunkt der Dateiansicht).
- Getestet gegen lokalen WebDAV-Server (wsgidav): Überschreiben, Wiederöffnen, beide Kollisionsarten, beide Antworten.
  Noch nicht gegen einem echten Nextcloud-Server.

### Neu in 0.6.1
- **Startseite im neuen Design**: dunkel, ruhige Liste mittig (max. 880 dp), Datei-Symbol, Speicherstand mit Punkt wie in der Pille,
  „···“ pro Eintrag zum Entfernen; Neu, Leeres Heft, Fotos, Zusammenfügen und Nextcloud als dunkle Panels statt heller System-Dialoge.
- **Leiste verfeinert**: Ausklapp-Hinweis als kleines Eck statt Pfeil außerhalb, dunkle Farben (z. B. schwarzer Text) mit hellem Saum
  sichtbar, flacherer Griff, ruhigere Trennlinien.

### Neu in 0.6 (Design & Bedienfluss)
Gestaltet nach den Regeln von [unslop](https://github.com/heydamir/unslop) von Damir Sokolovsky (@heydamir), CC BY 4.0:
dunkles Graphit, ein Tinten-Blau als Akzent, das Papier ist das einzig Helle; ein Linien-Icon-Satz; 4-dp-Raster;
aktiv = Flächenstufe + Haarlinie statt Farbfeld.
- **Schlanke Leiste**: Zurück · Stift · Marker · Formen · Text · Radierer · Lasso · Rückgängig (Wiederholen erscheint nur, wenn möglich) · **+**
- **Marker-Menü** enthält jetzt auch **Text markieren** (PDF-Text); der Marker-Knopf merkt sich, was zuletzt gewählt war.
- **Dokument-Pille** oben links: „Name · Seite/Seiten · ● Speicherstand“ (gespeichert / gleich gespeichert / nur in der App / speichert …).
  Antippen → Dokument-Menü: Inhalt, Suchen, Seiten, Lesezeichen, **Als PDF speichern**, Tabs, Splitscreen,
  Speichern unter, Seiten als neue PDF, Seite als Bild, Nextcloud, Einstellungen.
- **Einfügen (+)**: Bild, **Foto mit der Kamera**, neue Seite, Lineal, Geodreieck, Rechner, Schaltzeichen & Formen, Rand & Papier.
- **Einstellungen** als eigene Seite (Schreiben, Ansicht, Leiste, Speichern, Standard-Papier).
- Helle System-Dialoge im Editor durch dunkle Panels ersetzt; kürzere Meldungen.

### Neu in 0.5
- **Rand auf allen Seiten** (links/oben/rechts/unten) über das „+“ neben jeder Seite; Papier im Rand frei einstellbar
  (Karo, Linien, Punkte, mm, leer; Abstand, Linienfarbe inkl. hellgrau + Deckkraft, Papierfarbe, als Standard merken).
- **Marker wie Stifte** (mehrere, eigenes Ausklapp-Menü).
- **PDF erstellen** (Bibliothek → Neu): leeres Heft, aus Fotos/Kamera, PDFs zusammenfügen; Seiten exportieren, Seite als PNG.
- **Lineal & Geodreieck** (am Rand entlang zeichnen = gerade), **Bilder einfügen**, **Formerkennung** (Strich halten → Linie,
  Dreieck, Rechteck, Kreis/Ellipse), **Teil-Radierer**.
- **Code-Hervorhebung** für Python, C, C++, Java, JavaScript, MATLAB, VHDL, Bash.
- Nextcloud: Bilder werden mit synchronisiert, erster Upload legt nie fremde Dateien über (If-None-Match).

### Neu in 0.4.3
- **Text live auf dem Papier tippen**: Text-Werkzeug, auf die Seite tippen → schmale Eingabeleiste unten statt Dialog;
  jeder Tastendruck erscheint sofort auf der Seite (Rahmen + blinkender Cursor), auch Formeln halbfertig.
  Die Seite scrollt die Stelle automatisch über Leiste/Tastatur. Text/Formel/Code, Größe A−/A+, Farben, Symbole;
  „Fertig“ (oder Zurück) übernimmt.
- **Stifte wie bei Xodo** (0.4.2):  ein Stift-Knopf (mit kleinem ‹), antippen klappt daneben eine Leiste mit deinen Stiften aus
  (Icon + Farbschnörkel). Antippen = wählen · aktiven Stift nochmal antippen oder lange drücken = Farbe/Breite/Deckkraft/Druck ·
  „+“ = neuer Stift (bis 10) · löschen in den Stift-Einstellungen.

### Neu in 0.4 (Runde 2)
- **Seiten bearbeiten** (Navigation → Seiten, lange drücken): Karo-/Linien-/leere Seite dahinter einfügen, drehen
  (Notizen drehen mit), verschieben, löschen – alles mit Rückgängig. Notizen hängen an der Seite, nicht an der Position.
  Schnell: ⋮ → „Karoseite +“.
- **Text markieren**: über den Skripttext ziehen → markiert genau die Zeichen; im PDF eine echte `/Highlight`-Annotation
  mit dem markierten Text (am PC bearbeitbar, Text bleibt kopierbar).
- **Tabs**: zuletzt offene Skripte, Wechsel im aktiven Fenster (Knopf „Tabs & Splitscreen“).
- **Splitscreen**: zwei PDFs nebeneinander (Hochformat: untereinander), z. B. Übungsblatt + Skript; aktives Fenster = blaue Linie.
- **ET-Rechner** (⋮ → ET-Rechner): komplex (`j`, `230∠30`), Präfixe/Einheiten (`4,7kΩ`, `100nF`), Parallelschaltung `‖`,
  Variablen (`R1 = 4,7k`), `abs arg re im conj sqrt ln log exp db sind cosd …`; Ergebnis kartesisch + polar;
  „Auf die Seite“ setzt Rechnung + Ergebnis als Formel.
- **Nextcloud-Sync** (Bibliothek → ☁ Nextcloud, mit App-Passwort; im Android-Keystore verschlüsselt):
  Ordner durchsuchen, Skript öffnen; beim Speichern landet `<Name> annotiert.pdf` neben dem Original, die Notizen
  als JSON in `.pdfcanvas/` (ein zweites Gerät übernimmt neuere Notizen beim Öffnen). Wurde die annotierte PDF
  woanders geändert → eigene Fassung als „(Konflikt …)“-Kopie, nie überschreiben.
  Getestet gegen einen lokalen WebDAV-Server mit Nextcloud-Pfadstruktur, **noch nicht gegen einem echten Nextcloud-Server**.

### Aus 0.3
- Stifte + Marker mit Stil-Panel (Farbe/Farbring, Breite in mm, Deckkraft, **Druck an/aus + Druckstärke**), Druck-Kalibrierung
- Stift ohne Verzögerung (Front-Buffer + Vorhersage), am Strichende halten → gerade Linie
- Formen, Achsen/Achsenkreuz, **Schaltzeichen (DIN)**; Text/**Formel**/**Code**; Lasso; Radierer; Rand pro Seite mit Karo
- Inhaltsverzeichnis, Volltextsuche, Seitenübersicht, Lesezeichen; Leiste an jede Kante andockbar/einklappbar
- PDF automatisch speichern (beim Schließen + 20 s nach Änderungen); Text im PDF als echter Text (Liberation Sans)

### Bauen (Windows)

Gradle 9.8 + Android Gradle Plugin 9.5 (Kotlin eingebaut), läuft mit dem Java aus Android Studio:
```
cd android
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr
gradlew assembleRelease
```
Ergebnis: `android/app/build/outputs/apk/release/app-release.apk`, signiert mit `android/keystore/pdf-canvas.keystore`
(derselbe Schlüssel wie alle bisherigen APKs – Updates gehen über die installierte Version).
