# Mensen vergleichen und Mensa HAWK Hohnsen (Design)

Stand: 2026-12-07. Kleine Änderung, kurzes Design.

## Absicht

Auf einen Blick sehen, was es an einem Tag an allen Hildesheimer Standorten gibt,
und das nach Ernährungsform oder Preis eingrenzen, ohne in den Einstellungen die
Mensa umzuschalten. Dazu kommt die Mensa HAWK Hohnsen als vierter Standort, weil
sie für Kjell in der Nähe liegt.

## Ziele

- Mensa HAWK Hohnsen (STW-ON-Location 160) als wählbarer Standort.
- Im Mensa-Tab eine Pill "Alle Standorte": die Gerichte des gewählten Tages und
  der gewählten Tageszeit, nach Standort gruppiert.
- Eine Filter-Pill "Unter 3 €", gerechnet mit der eingestellten Preisgruppe.
- Die vorhandenen Filter (vegan, vegetarisch, ...) wirken auch im Vergleich.

## Nicht-Ziele

- Kein eigener Vergleichs-Screen, keine drei Spalten nebeneinander.
- Der Lieblingsgericht-Alarm, die Startseite und das Widget bleiben bei der in den
  Einstellungen gewählten Mensa.
- Cafeteria HAWK Hohnsen (162) kommt nicht dazu: die API liefert dort keinen Plan.

## Rahmenbedingungen (geprüft am 2026-12-07)

- Die STW-ON-API liefert je Standort einen kleinen Abruf ohne Login. Für heute:
  Mensa Uni 13 Gerichte, Cafeteria Uni 3, Bistro Bühler 5. Hohnsen: 41 Gerichte in
  sieben Tagen, nur mittags, mit denselben drei Preisgruppen.
- Die Tabelle `meals` hat `locationId` schon im Primärschlüssel, kein Schema-Umbau.
- Bisher lädt `MensaRepository.refresh()` nur den gewählten Standort.

## Wege

1. **Nach Standort gruppiert (gewählt):** je Standort ein Abschnitt, darin die
   Gerichte nach Preis. Man entscheidet zuerst, wohin man geht.
2. **Eine Liste, günstigstes zuerst, Standort als Pill:** besser fürs reine
   Preis-Suchen, aber man verliert den Überblick je Standort. Verworfen.
3. **Drei oder vier Spalten nebeneinander:** passt nicht auf einen Handy-Bildschirm.

Kjell hat Hohnsen und den Vergleich am 2026-12-07 bestellt. Die Wahl zwischen
Weg 1 und 2 hat er offen gelassen, Weg 1 ist meine Festlegung.

## Entwurf

- **Standorte:** `HildesheimLocations` bekommt `160 Mensa HAWK Hohnsen`.
- **Laden:** `refresh()` lädt wie bisher den gewählten Standort (dessen Fehler ist
  der Fehler des Refresh). Die übrigen Standorte laden danach abgekoppelt im
  App-Scope, der Refresh wartet nicht auf sie (Ergebnis des Reviews); scheitert
  einer davon, fehlt nur er. Fehlt für einen anderen Standort jeder Plan ab heute (zum Beispiel
  direkt nach dem Update), wird er auch bei gedrosseltem Refresh einmal je
  App-Lauf nachgeladen.
- **Logik:** `MensaComparison.build(...)` ist eine reine Funktion: Gerichte aller
  Standorte, Tageszeit, Filter und Preisgrenze ergeben Abschnitte. Der gewählte
  Standort steht oben, danach die Reihenfolge aus `HildesheimLocations`.
- **Preisgrenze:** "Unter 3 €" heißt Preis der eigenen Preisgruppe kleiner als
  3,00 €. Gerichte ohne Preis fallen heraus. Die Pill wirkt auch ohne "Alle
  Standorte".
- **UI:** eine Pill-Zeile im Mensa-Kopf ("Alle Standorte", "Unter 3 €"). Im
  Vergleich je Standort eine Überschrift mit Zähler ("3 von 13") und die bekannten
  Gericht-Karten; Tippen öffnet wie gewohnt das Detail. Standorte ohne Treffer
  bleiben sichtbar mit "Kein passendes Gericht" bzw. "Kein Angebot".

## Meine Festlegungen (nicht von Kjell entschieden)

- Weg 1 (gruppiert) statt Weg 2.
- Feste Grenze 3 €, keine einstellbare.
- "Alle Standorte" wird nicht gespeichert, der Tab startet immer mit der eigenen Mensa.
- Hinweise (Schließtage) und Öffnungszeiten werden weiter nur für die gewählte
  Mensa gespeichert und gezeigt.

## Tests

- `MensaComparison` als JVM-Unit-Test (Reihenfolge, Filter, Preisgrenze, leere Standorte).
- Repository: alle Standorte werden geladen, Fehler eines anderen Standorts lässt
  den Refresh erfolgreich, Nachladen fehlender Standorte.
- ViewModel: Umschalten füllt den Vergleich, Preisgrenze filtert.
