# Profilseite als gruppierte Liste (Design)

Stand: 2026-12-07. Kleine Änderung, kurzes Design.

## Absicht

Die Profilseite war ein Raster aus 16 gleich aussehenden Kacheln plus einer großen
Einstellungs-Kachel, darüber zwei Karten mit Kontodaten. Sie war lang, unruhig und
sagte nichts, sie verlinkte nur. Kjell fand das Layout anstrengend ("die vielen
Kacheln, uff") und hat Richtung A gewählt: schlanke Zeilen, nach Thema gruppiert,
mit echten Infos rechts.

## Ziele

- Kontodaten oben als ein kompakter Block: kleiner Avatar links, Name daneben,
  darunter Mail, UID und Matrikel.
- Darunter Abschnitte Studium, Campus, Freizeit, App mit je einer schlanken Zeile
  pro Ziel (Icon, Titel, rechts Info, Pfeil).
- Rechts eine echte Info, wo lokal Daten vorliegen: Notenschnitt, nächste Klausur,
  offene Aufgaben, Learnweb-Kurse, zuletzt gewählter Campus, gewählte Mensa.
- Ziele, die der Nutzer in der unteren Leiste hat, werden ausgeblendet.

## Nicht-Ziele

- Kein neuer Sync von der Profilseite aus, nur beobachtete lokale Flows.
- Keine Studierendenausweis-Karte, kein QR-Code (bleibt in FEATURES.md offen).
- Keine zweispaltige Tablet-Ansicht.

## Entwurf

- **Gruppierung:** `ProfileGrouping.sections(destinations, barRoutes)` ist eine
  reine Funktion. Sie ordnet jedes Ziel über seine Route einer Gruppe zu, lässt
  Home und Profil weg und blendet Ziele aus `barRoutes` aus. Einstellungen bleibt
  immer sichtbar. Ein Ziel ohne Zuordnung (etwa ein künftig neues `Destination`)
  landet in der Gruppe "Weitere", es verschwindet nicht stillschweigend. Leere
  Gruppen fallen weg.
- **Reihenfolge:** innerhalb der Gruppe zuerst die Ziele aus Kjells Skizze, danach
  die, die meist in der Leiste stehen (Kurse, Kalender, E-Mail, Mensa).
- **Untere Leiste:** die Routen kommen aus `SettingsDataStore.navigationOrder`,
  dekodiert mit derselben Funktion wie in `NavTabsViewModel` (dafür als
  `decodeNavTabs` herausgezogen), leer heißt Standard-Tabs.
- **Info-Texte:** `ProfileInfoText` enthält reine Funktionen (Zahl bzw. Datum
  hinein, Text heraus): "Schnitt 2,1", "nächste heute/morgen/in 42 Tagen",
  "keine offenen/1 offene/3 offene", "1 Kurs/14 Kurse", Campus- und Mensa-Name.
  Ohne Daten liefern sie `null`, dann steht dort der ruhige Untertitel des Ziels
  oder nichts. Nie "0" oder ein Strich.
- **Anmeldung:** Noten, Klausuren und Learnweb zeigen ihre Info nur bei
  angemeldetem Nutzer. Aufgaben, Campus und Mensa sind rein lokal und zeigen sie
  immer.
- **Notenschnitt:** derselbe Wert wie im Noten-Screen (`GradesSummaryEntity.gpa`
  aus dem Konto 8997), formatiert mit einer Nachkommastelle und deutschem Komma.
- **ViewModel:** `ProfileViewModel` kombiniert CAS-Profil und -Status, die
  Tab-Leiste, Notensumme, nächste Klausur (am Tageswechsel neu abgefragt), offene
  Aufgaben, Learnweb-Kurse, Raumfinder-Campus und Mensa-Standort zu
  `ProfileUiState.sections`.
- **UI:** je Gruppe ein Versalien-Label und eine Surface-Fläche mit Zeilen und
  feinen Trennlinien. Jede Zeile ist ein Button (min. 52 dp hoch) mit Vorlese-Text
  "Titel, Info". Live-Infos stehen kräftiger, ruhige Untertitel gedämpft. Auf
  breiten Displays ist die Liste auf 640 dp begrenzt und zentriert.
- **Kopf:** Mail antippen öffnet mailto, Matrikel antippen kopiert mit Toast und
  Haptik, nicht angemeldet zeigt den Anmelde-Hinweis mit Knopf zu den
  Einstellungen.

## Festlegungen (nicht von Kjell entschieden)

- Gruppenzuordnung wie oben; E-Mail stand in keiner Gruppe der Vorgabe und kommt
  zu Studium.
- "Sport" und "Kino" sowie die App-Ziele bekommen je eine eigene Zeile statt einer
  geteilten: zwei Tippziele in einer Zeile wären zu klein oder bräuchten eine
  zweite Bedienlogik.
- Der Notenschnitt steht sichtbar auf der Seite. Wer beim Zeigen des Handys nicht
  will, dass er auftaucht, braucht später einen Schalter; das entscheidet Kjell.

## Tests

- `ProfileGroupingTest`: jedes Ziel aus `Destination.all` außer Home und Profil
  erscheint genau einmal, sofern es nicht in der Leiste liegt; Einstellungen
  bleibt; unbekanntes Ziel landet in "Weitere"; leere Gruppen fallen weg.
- `ProfileInfoTextTest`: Einzahl und Mehrzahl, heute/morgen, vergangene Klausur,
  deutsches Komma, kein Text bei fehlenden Daten.
- `ProfileViewModelTest`: mit MutableStateFlows; Tabs der Leiste fehlen, Live-Infos
  sind befüllt, ohne Anmeldung fallen die anmeldepflichtigen Infos weg.
