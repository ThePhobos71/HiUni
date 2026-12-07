# Globale Suche: Räume und Lehrende (Design)

Stand: 2026-12-07.

## Absicht

Kjell: "Globale Suche erweitern: Die vorhandene Suche findet zusätzlich Räume
("SC.B.0.37") und Dozenten und springt direkt in Raumfinder oder Dozenten-Übersicht."
Eine Dozenten-Übersicht gab es noch nicht, sie entsteht hier mit.

## Rahmenbedingungen (geprüft am 2026-12-07, ohne Login)

- Raumliste: die öffentliche LSF-Raumauswahl, der Raumfinder lädt sie schon.
- Personensuche `state=wsearchv&search=7&moduleParameter=person/person&personal.nachname=<Name>`
  (UTF-8, Teiltreffer: "Schmidt" findet auch "Goldschmidt"). Je Person ein Link mit
  `personal.pid`, Name mit Titel, optional "Funktion" (z.B. "Professor*innen - Abt. ...").
- Veranstaltungssuche nimmt `personal.pid` und `veranstaltung.semester` (`20262` =
  WiSe 2026/27, `20261` = SoSe 2026) an. Ohne Filter liefert ein häufiger Nachname
  "mehr als 300 Ergebnisse" und gar keine Liste; mit pid und Semester ist die Liste
  klein (Hesenius: 11).
- Detailseite je Veranstaltung: Tabellen "Übersicht über alle Veranstaltungstermine",
  je Gruppe eine, mit Kopfzeile (Tag, Zeit, Rhythmus, Dauer, Raum, Lehrperson, Status,
  Bemerkung, fällt aus am). Je Gruppe ein iCal-Export (`moduleCall=iCalendarGruppe`),
  je Termin eine Termin-ID (im Termin-iCal-Link, im Gruppen-iCal als `UID:<veranstid>:<termin>`).
- Der Gruppen-iCal enthält `RRULE` mit `INTERVAL` (14-täglich), `EXDATE` für Feiertage
  und Ausfälle, `LOCATION` mit Raum. `RoomIcsParser` wertet genau dieses Format schon aus.
- In Tutorien steht in der Spalte "Lehrperson" oft eine andere Person (Tutor*in oder
  die Platzhalter-Person "Tutoren") als die verantwortliche Lehrperson.
- Das als Vorlage genannte Skript `dozent.py` lag nicht mehr im Scratchpad; die Wege
  oben sind neu nachgeprüft.

## Ziele

- Spotlight findet Räume nach Code ("SC.B.0.37", auch ohne Punkte "scb037") und Art
  ("Hörsaal"); Tippen öffnet den Raumfinder auf dem Campus des Raums, der Raum steht
  oben als eigene Karte und ist in der Liste markiert.
- Spotlight zeigt Lehrende aus den eigenen Kursen direkt und bietet ab 3 Zeichen
  "Lehrende im LSF suchen: <Eingabe>" an. Beides öffnet die neue Übersicht mit
  vorbelegter, abgeschickter Suche.
- Neue Übersicht "Lehrende": Person suchen und wählen, oben der Stand laut LSF ("hat
  gerade ... in SC.C.2.13 bis 18:00", "heute noch 16:00 ...", "heute nichts mehr"),
  darunter der Wochenplan des aktuellen Semesters mit Rhythmus, Einzeltermine extra.
  Räume, die der Raumfinder kennt, sind antippbar.

## Nicht-Ziele

- Keine Suche nach Studierenden, keine Daten hinter dem Login (E-Mail-Adressen zeigt
  das LSF ohnehin nur nach Login), keine Kontaktdaten in der App.
- Kein LSF-Abruf beim Tippen in Spotlight; keine Hintergrund-Abrufe.
- Kein Umbau des Raumfinders über die Markierung hinaus, kein Kalender-Umbau.

## Wege

1. **Gruppen-iCal plus Detailseite (gewählt):** Detailseite liefert Gruppen, Termin-IDs
   und die Lehrperson je Termin; der Gruppen-iCal die genauen Termine mit Ausfällen und
   14-täglich. Je Veranstaltung 1 plus Anzahl Gruppen Abrufe.
2. **Nur Detailseite (Tabelle):** ein Abruf je Veranstaltung, aber Feiertage stehen dort
   nicht, und 14-täglich müsste aus der Dauer erraten werden. Verworfen.
3. **Persönlicher Wochenplan der Person:** kam im Test leer zurück. Verworfen.

## Entwurf

### Räume
- `RoomDirectory`: die geparste Raumliste (nur Räume, die der Raumfinder zeigt) im
  Preferences-DataStore samt Abrufzeit. Gefüllt bei jedem Raumfinder-Laden und, wenn
  sie fehlt oder älter als 30 Tage ist, einmal beim Öffnen der Suche (ein Abruf).
- `RoomSearch` (rein): Treffer nach Code, Code ohne Punkte, Art und Campus-Name.
- Labore, Computerräume, gesperrte Räume werden nicht angeboten: der Raumfinder zeigt
  sie nicht, ein Sprung dorthin liefe ins Leere. Das gleiche Kriterium entscheidet in der
  Lehrenden-Übersicht, ob ein Raum antippbar ist.
- `PendingSearchSelection.Room(code, campus)`: `FreeRoomsViewModel` wählt den Campus
  (lädt nur, wenn für heute nichts gemerkt ist) und setzt `focusCode`. Der Screen zeigt
  oben eine Karte "Gesuchter Raum" mit Status und markiert die Karte in der Liste.

### Lehrende
- Parser (Jsoup, Fixtures gekürzt aus echten Seiten): `LsfPersonSearchParser`,
  `LsfLecturerCourseListParser`, `LsfCourseTermsParser`. `RoomIcsParser.Event` trägt
  zusätzlich `uid`, `location`, `summary`.
- `LecturerRepository`: Personensuche (1 Abruf); Plan laden = Kursliste (pid, Semester),
  dann je Veranstaltung Detailseite und Gruppen-iCal, höchstens 4 gleichzeitig. Termine,
  deren Spalte "Lehrperson" andere Personen nennt, fallen weg; leere Spalte zählt als
  "laut LSF". Scheitert eine Veranstaltung, fehlt nur sie (Hinweis mit Anzahl).
- `LecturerScheduleStore`: Plan je Person für den Tag (JSON im DataStore, Pläne von
  anderen Tagen werden beim Speichern entfernt).
- `LecturerSchedulePlanner` (rein): aktuelles Semester (Okt. bis März WiSe, sonst SoSe),
  Stand jetzt, Wochenplan nach Wochentag mit Rhythmus ("wöchentlich", "14-täglich",
  "unregelmäßig"), Einzeltermine ab heute.
- UI `LecturersScreen` im Stil des Raumfinders (Kopf mit Titel, Suchfeld, Pills;
  Surface-und-Text-Karten). Hinweis: "Laut LSF eingetragen. Übungen halten oft Tutor*innen."
- Ziel `Destination.Lecturers` (Route `lecturers`, im Menü neben "Freie Räume").
  `PendingSearchSelection.LecturerQuery(query)` belegt die Suche vor und schickt sie ab.

## Meine Festlegungen (nicht von Kjell entschieden)

- Nur Raumfinder-Räume in der Suche (Begründung oben).
- Lehrende aus eigenen Kursen: Name aus `CourseEntity.professor`, gesucht wird im LSF
  mit dem Nachnamen (letztes Wort bzw. Teil vor dem Komma).
- Bei mehreren Treffern muss man die Person wählen (exakte Nachnamen zuerst); bei genau
  einem Treffer wird sie direkt gewählt und ihr Plan geladen.
- Zeiten wie im LSF-iCal (c.t. wird nicht eingerechnet).
- Die Übersicht lädt nur das aktuelle Semester.

## Tests

- Parser mit gekürzten echten Seiten unter `app/src/test/resources/lehrende/`.
- `LecturerSchedulePlanner`: Semester, laufend, später heute, nichts mehr, Ausfall
  (EXDATE), 14-täglich, Wochenplan-Gruppierung.
- `LecturerRepository`: Filter nach Lehrperson, Parallelität begrenzt, fehlende
  Veranstaltung, Tages-Cache.
- `RoomSearch`, `RoomLocation`, `FreeRoomsViewModel`-Fokus, Spotlight-Mapping.
