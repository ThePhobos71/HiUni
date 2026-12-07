# Learnweb-Dateien am Kurs (Design)

Stand: 2026-12-07.

## Absicht

Folien und Übungsblätter eines Learnweb-Kurses mit einem Tipp aufs Handy holen und
danach offline direkt am Kurs öffnen, ohne Browser, Login-Seite und Download-Ordner.
Bisher kennt die App nur die Kursliste und die Abgaben, nicht den Inhalt der Kurse.

## Ziele

- Im Learnweb-Bereich hat jeder Kurs eine Dateiliste, gegliedert wie im Learnweb
  (Abschnitt, Dateiname, Typ, Größe sobald bekannt).
- Tippen lädt eine Datei und öffnet sie mit der passenden App des Geräts. "Alle
  laden" holt alle Dateien eines Kurses (höchstens zwei Downloads gleichzeitig).
- Geladene Dateien bleiben im app-internen Speicher, sind offline da und markiert.
  Neue Dateien sind als "neu" markiert, geänderte als "geändert".
- Einzelne Dateien und ganze Kurse lassen sich löschen, der belegte Speicher ist
  sichtbar.
- Im Kurs-Detail der Kurse-Übersicht führt "Learnweb-Dateien" in die Dateiliste
  des zugeordneten Learnweb-Kurses.

## Nicht-Ziele

- Kein Laden im Hintergrund, keine Synchronisation ohne Tipp.
- Keine Links auf externe Seiten, keine Textseiten, Foren, Tests oder
  Aufgaben-Anhänge (das bleibt im Browser; die Liste nennt, wie viele andere
  Inhalte es gibt).
- Keine Ablage im öffentlichen Download-Ordner, kein Teilen aus der App heraus.

## Rahmenbedingungen (am echten Learnweb geprüft, 2026-12-07)

Mit einer Diagnose-Version im Emulator an neun der vierzehn Kurse abgelesen (nur
Struktur: Linkmuster, Anzahl, Abschnittsnamen, Dateityp-Symbole):

- Moodle 4 mit Kursformaten "Wochen" und "Themen", Kacheln kommen nicht vor. Alle
  Abschnitte stehen vollständig in der Kursseite (`li.section.course-section`,
  Name in `.sectionname`), auch eingeklappte. Nichts wird nachgeladen.
- Dateien sind `li.activity.modtype_resource` mit Link `mod/resource/view.php?id=`.
  Der Linktext trägt einen versteckten Zusatz " Datei" (`.accesshide`).
- Die Kursseite nennt weder Größe noch Datum. Der Dateityp steckt nur im Symbol
  (`.../f/pdf`, `.../f/document`).
- Dieselben Links stehen ein zweites Mal im Kursindex am Rand. Darum zählen nur
  Aktivitäten innerhalb der Abschnitte.
- Ordner (`mod/folder/view.php?id=`) gab es in einem Kurs (Studierendenvertretung).
  Ihre Dateien stehen nicht auf der Kursseite, sondern auf der Ordnerseite als
  `pluginfile.php/<ctx>/mod_folder/content/0/<Datei>`. Auch die Ordnerseite hat
  den Kursindex, also nur den Hauptbereich lesen.
- Direkt eingebettete `pluginfile.php`-Links auf Kursseiten kamen nicht vor, werden
  aber trotzdem erkannt.
- Viele Kurse haben daneben Links (`mod/url`), Textseiten (`mod/page`), Foren,
  Tests und Aufgaben. Ein Kurs (Fachschaft) hat gar keine Dateien.

## Wege

1. **Kursseite lesen, Links nach festen Moodle-Mustern sammeln (gewählt).** Ein
   Abruf je Kurs plus einer je Ordner. Unabhängig vom Layout, weil die Muster in
   jedem Moodle-Kursformat gleich sind.
2. **Moodle-Webservice (`core_course_get_contents`).** Liefert Größe und Datum,
   braucht aber ein Token für den Mobile-Dienst, das die App nicht hat. Verworfen.
3. **Übersichtsseite `course/resources.php`.** Kennt keine Ordnerinhalte und
   keine Abschnittsreihenfolge der Ordner. Verworfen.

## Entwurf

- **Abruf:** `LearnwebClient.fetchPageHtml(url)` holt Kurs- und Ordnerseiten und
  meldet sich bei abgelaufener Sitzung einmal über CAS neu an.
  `LearnwebFileSource` kapselt Seitenabruf, Download und Revisionsprüfung, damit
  das Repository ohne Netz testbar ist.
- **Parser:** `LearnwebContentParser` (rein, Jsoup) liefert Abschnitte mit
  Dateien, Ordnern und eingebetteten Dateien sowie die Zahl anderer Inhalte.
  Ohne Abschnitte liest er den Hauptbereich als "Allgemein". Stehen in den
  Abschnitten keine Aktivitäten, aber Links auf Einzelabschnitte, holt das
  Repository bis zu 20 Abschnittsseiten nach (nicht am echten System gesehen,
  nur als Absicherung).
- **Abgleich:** `LearnwebFileMerge` (rein) vergleicht neue und alte Liste. Beim
  ersten Abruf eines Kurses ist nichts "neu", danach jede bisher unbekannte Datei
  und jede, deren Name oder Typ sich geändert hat. Verschwundene Dateien fliegen
  aus der Liste, außer sie sind geladen: dann bleiben sie mit dem Hinweis "nicht
  mehr im Learnweb".
- **Geändert:** Weil die Kursseite kein Datum nennt, fragt der Abruf für bis zu 15
  geladene Einzeldateien je Aktualisierung die Weiterleitung ab
  (`view.php?id=…&redirect=1` ohne ihr zu folgen). Die Revisionsnummer im Ziel
  (`mod_resource/content/<rev>/`) wird mit der beim Laden gemerkten verglichen.
- **Download:** `view.php?id=…&redirect=1` leitet auf die eigentliche Datei. Liefert
  Moodle stattdessen eine Zwischenseite (HTML), sucht der Download dort den
  `pluginfile`-Link und lädt den. Ziel: `filesDir/learnweb/<Kurs>/`, erst `.part`,
  dann umbenannt. Öffnen über `FileProvider` und `ACTION_VIEW`.
- **Speicher:** Tabellen `learnweb_files` (je Datei) und `learnweb_file_listings`
  (je Kurs: wann zuletzt gelesen, Zahl anderer Inhalte), Migration 36 auf 37.
- **Verknüpfung:** `LearnwebCourseLinker` (rein) ordnet einen LSF-Kurs einem
  Learnweb-Kurs zu: erst Veranstaltungsnummer plus Semester, dann (für Übungen)
  die Nummer der übergeordneten Vorlesung plus Semester, dann gleicher
  normalisierter Titel im selben Semester (ohne " - Übung" und Klammerzusätze).
  Nur ein eindeutiger Treffer zählt, sonst keine Zuordnung.
- **UI:** Learnweb-Liste: Tippen auf einen Kurs öffnet seine Dateien, das
  Browser-Symbol bleibt. Dateiliste mit Pills wie in den anderen Screens. Im
  Kurs-Detail eine Karte "LEARNWEB": mit Zuordnung ein Einstieg "Learnweb-Dateien",
  ohne Zuordnung die ruhige Zeile "Kein Learnweb-Kurs zugeordnet".

## Nachträge aus dem Review (2026-12-07)

- **Nur die eigene Instanz:** Links und Weiterleitungen zählen nur, wenn Schema,
  Host, Port und Pfad zur Learnweb-Instanz des Kurses passen (etwa
  `https://www.uni-hildesheim.de/learnweb2026/`). Fremde Datei-Links zählen als
  "andere Inhalte, nur im Browser". Der Download prüft die Adresse nach allen
  Weiterleitungen, bevor ein Byte gelesen wird.
- **Positivliste zum Öffnen:** Der MIME-Typ fürs Öffnen kommt aus einer Liste nach
  Dateiendung (PDF, Office, OpenDocument, Bilder ohne SVG, Text und Quelltext, ZIP,
  Audio, Video). Der Server-Typ darf nur innerhalb dieser Liste präzisieren. APK,
  ausführbare Dateien, HTML und SVG werden nie an eine andere App gegeben: bekannte
  Fälle werden gar nicht geladen, sondern im Browser angeboten; erst nach dem Laden
  erkannte werden wieder gelöscht.
- **HTML ist nie eine Datei:** Liefert Learnweb eine Seite statt der Datei, wird
  sie bei jeder Dateiart verworfen. Eine Login-Seite (Moodle oder CAS) führt zu
  einer erneuten Anmeldung und einem zweiten Versuch, danach "Anmeldung abgelaufen".
- **Revisionsprüfung reihum** über `revisionCheckedAt`, damit bei mehr als 15
  geladenen Dateien jede drankommt.
- **Ordner neu lesen:** beim Aufklappen, wenn der Stand älter als 10 Minuten ist;
  Ziehen nach unten liest aufgeklappte Ordner sofort neu; "Alle laden" liest alle
  Ordner frisch und fragt ab 31 Dateien oder 11 Ordnern nach.
- **Kurs-Schlüssel mit Instanz** (`learnweb2026-845`), weil Kurs-IDs nur je
  Jahresinstanz gelten. Migration 37 auf 38 legt die Tabellen neu an (37 war
  unveröffentlicht); Reste auf dem Gerät räumt `sweepOrphans()` beim Start weg.
- **Frühere Kurse:** Dateien von Kursen, die aus der Learnweb-Liste verschwinden,
  bleiben unter "Offline von früheren Kursen" erreichbar und löschbar, nie still
  gelöscht.

## Meine Festlegungen (nicht von Kjell entschieden)

- Die Dateiliste wird beim Öffnen des Kurses gelesen (eine Seite plus Ordner),
  höchstens alle 10 Minuten; Ziehen nach unten liest sofort neu. Dateien selbst
  lädt nur ein Tipp.
- Ordner werden beim Lesen gleich mit geöffnet (höchstens 20 je Kurs), damit "Alle
  laden" vollständig ist und die Liste ehrlich zeigt, was da ist.
- Größe erscheint erst nach dem Laden (die Kursseite nennt sie nicht).
- Keine Benachrichtigung über neue Dateien, nur die Markierung in der Liste.
- "neu" verschwindet, sobald die Datei geöffnet oder geladen wurde.
- LSF-Kurs ohne Learnweb-Kurs und Learnweb-Kurs ohne LSF-Kurs sind normal: das
  erste zeigt eine ruhige Zeile, das zweite braucht keine Verknüpfung.

## Datenschutz und Urheberrecht

Kursmaterial liegt nur im app-internen Speicher. `allowBackup=false` allein reicht
dafür nicht: ab Android 12 gilt es nicht für die Übertragung von Gerät zu Gerät.
Deshalb schließt `res/xml/data_extraction_rules.xml` den Ordner `learnweb/` für
Cloud-Backup und Geräteübertragung ausdrücklich aus (Korrektur nach dem Review;
die erste Fassung behauptete, das Backup-Verbot genüge). Beim Abmelden werden alle
Learnweb-Dateien samt Tabellenzeilen gelöscht, damit Material eines Kontos nicht
beim nächsten liegt. Logs nennen nur Anzahlen, keine Datei- oder Kursnamen. Test-Fixtures sind selbst
gebaute HTML-Stücke ohne echte Namen, IDs oder Sitzungswerte.

## Tests

- Parser: Abschnitte, versteckter Zusatz, Kursindex doppelt, Typ aus Symbol,
  Ordnerseite mit Unterordnern, eingebettete Dateien, Seite ohne Dateien, Seite
  ohne Abschnitte, Abschnittslinks.
- Abgleich: erster Abruf, neue Datei, geänderter Name, verschwundene Datei
  (geladen und nicht geladen), Download-Zustand bleibt erhalten.
- Verknüpfung: die echten Fälle (anonymisiert): Nummer plus Semester, gleiche
  Nummer in anderem Semester, Übung über Vorlesung und über Titel, kein
  Learnweb-Kurs, mehrdeutig.
- Repository mit In-Memory-Room, Fake-Quelle und temporärem Ordner: Abruf,
  Ordner, Download, Zwischenseite, Löschen, Speicherbelegung, Revisionsprüfung.
- ViewModel: Zustand der Liste, Laden, Fehler.
