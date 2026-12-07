# Mail-Mitteilungen: direkt zur Mail, weg wenn gelesen (Design)

Stand: 2026-12-07. Kleine Änderung, kurzes Design.

## Absicht

Kjell: "Notifications, z.B. bei Mail: dass die direkt zur E-Mail führen, und wenn
die Mail gelesen ist, die auch weg sind. Dass das Notification-Handling besser ist."

## Ausgangslage (gelesen am 2026-12-07)

- `EmailRepositoryImpl.refresh()` meldet neue ungelesene Mails als EINE Sammel-
  Mitteilung unter der festen ID `-2` ("Neue E-Mail" bzw. "3 neue E-Mails", Text
  nur von der ersten Mail). Jeder Sync mit neuen Mails überschreibt sie.
- Tippen führt über `navTargetFor(MAIL)` nur ins Postfach, ohne Nutzdaten.
- Die Mitteilung bleibt stehen, bis man sie wegwischt oder antippt. Liest man die
  Mail in der App, archiviert oder löscht sie, bleibt sie trotzdem sichtbar.
- Aktionen "Als gelesen"/"Archivieren" gibt es nur ohne Mail-Sperre; sie entfernen
  die Mitteilung schon heute (der Receiver cancelt die ID).
- Die Spotlight-Suche öffnet eine Mail über `PendingSearchSelection.Email`. Das
  markiert die Mail sofort als gelesen, auch wenn die biometrische Mail-Sperre noch
  davor steht.

## Ziele

- Tippen auf eine Mail-Mitteilung öffnet genau diese Mail.
- Eine Mitteilung verschwindet, sobald ihre Mail gelesen, archiviert, gelöscht oder
  vom Server verschwunden ist, oder der Server sie beim Abgleich als gelesen meldet.
- Keine doppelten Mitteilungen nach Neustart oder erneutem Sync.
- Die Mail-Sperre bleibt wirksam: ein Tipp öffnet die Mail erst nach dem Entsperren
  und markiert sie vorher nicht als gelesen.
- Tippen auf den Mail-Eintrag im Push-Center öffnet ebenfalls die Mail.

## Nicht-Ziele

- Kein Abgleich des Gelesen-Status vom Server in die lokale Datenbank. Der Sync
  lässt bewusst den lokalen Stand gewinnen (offene Flag-Änderungen); daran ändert
  sich nichts. Nur die Mitteilung reagiert auf "auf dem Server gelesen".
- Push-Center-Einträge werden nicht gelöscht, wenn die Mail gelesen ist: das Center
  ist ein Verlauf.
- Kein Umbau aller anderen Mitteilungsarten (siehe Liste unten).

## Wege

1. **Je Mail eine Mitteilung mit stabiler ID, gruppiert (gewählt):** ID aus der
   IMAP-UID, eine Gruppen-Zusammenfassung unter der alten ID `-2`. Tippen öffnet die
   Mail, Aufräumen geht je Mail. Android bündelt die Gruppe selbst.
2. **Sammel-Mitteilung behalten, nur Ziel und Aufräumen verbessern:** bei mehreren
   Mails ist unklar, welche aufgehen soll; die Mitteilung könnte erst weg, wenn alle
   gelesen sind, und ihr Text passt dann nicht mehr. Verworfen.

## Entwurf

- **`MailNotificationPlanner`** (rein, JVM-getestet): ID je UID
  (`-800_000_000 - uid mod 150_000_000`, freier Bereich zwischen Bib und Aufgaben),
  Titel (Absender), Text (Betreff), Push-Center-Schlüssel `email_uid:<uid>`,
  Aktionen (wie bisher nur ohne Mail-Sperre), höchstens 8 Einzelmeldungen je Sync
  (die neuesten), und welche aktiven IDs beim Aufräumen wegfallen (inklusive der
  Zusammenfassung, wenn kein Kind mehr übrig ist).
- **`NotificationPresenter`**: `present` bekommt optional Gruppe und Mail-UID für den
  Tipp; neu sind `presentGroupSummary` (ohne Push-Center-Eintrag), `dismiss(id)` und
  `activeNotificationIds()`.
- **`EmailRepositoryImpl`**: nach dem Sync je neue ungelesene Mail eine Mitteilung,
  danach `reconcileMailNotifications`: behalten wird nur, was lokal ungelesen im
  Posteingang liegt (nicht ausgeblendet) und vom Server nicht als gelesen gemeldet
  wurde. Gleiches Aufräumen nach `markRead`, `archiveEmail`, `deleteEmail`. Doppelte
  gibt es nicht, weil nur UIDs gemeldet werden, die beim Sync neu in die Datenbank
  kommen (wie bisher), und die ID je UID stabil ist.
- **Tipp**: der Content-Intent trägt die UID; `MainActivity` gibt sie an
  `NotificationDeepLinkController.signalOpenEmail(uid)`, der eine
  `PendingSearchSelection.InboxMail(uid)` vormerkt und ins Postfach springt.
  `EmailViewModel` wartet auf das Entsperren, sucht die Mail per UID und öffnet sie;
  ist sie nicht mehr im Posteingang, kommt der Hinweis "Diese Mail liegt nicht mehr
  im Posteingang". Die Zusammenfassung führt ins Postfach.
- **Sperre**: Android verlangt für das Öffnen einer Activity vom Sperrbildschirm
  ohnehin das Entsperren des Geräts. Die Mail-Sperre der App greift danach wie
  gewohnt; das Öffnen (und Gelesen-Markieren) wartet auf sie. Das gilt nun auch für
  Treffer aus der Spotlight-Suche.
- **Ohne POST_NOTIFICATIONS**: wie bisher nur der Push-Center-Eintrag; das Aufräumen
  findet dann keine aktiven IDs und tut nichts.

## Meine Festlegungen (nicht von Kjell entschieden)

- Weg 1, höchstens 8 Einzelmeldungen je Sync; weitere neue Mails stehen nur im
  Postfach (selten: der Erst-Sync bleibt ohnehin still).
- Titel = Absender, Text = Betreff (wie in üblichen Mail-Apps); "(kein Betreff)"
  bei leerem Betreff.
- Push-Center: ein Eintrag je Mail statt je Sync.

## Weitere Mitteilungsarten mit demselben Muster

Behoben (klein und eindeutig):
- Klausuren, Kurse, Learnweb und Termin-Erinnerungen führten nur ins Push-Center,
  obwohl es passende Screens gibt (das Push-Center selbst springt schon dorthin).
  Jetzt: Klausuren-Screen, Kurse-Tab, Learnweb-Tab, Kalender.
- Aufgaben-Erinnerung blieb stehen, wenn die Aufgabe in der App abgehakt oder
  gelöscht wurde. Jetzt wird sie dabei entfernt.

Nicht behoben, mit Vorschlag:
- Noten: die Meldung bleibt stehen, nachdem man den Noten-Screen geöffnet hat.
  Vorschlag: beim Öffnen des Noten-Screens die Noten-IDs abräumen (wie
  `reconcileMailNotifications`, Bereich ab -100 Mio.).
- Kurse ("Neuer Kurs"): Tipp führt nur in den Kurse-Tab, nicht ins Kurs-Detail;
  bleibt stehen. Vorschlag: `refKey` auf `PendingSearchSelection.Course` abbilden.
- Klausuren: Tipp führt in den Klausuren-Screen, nicht zur Klausur; eine angezeigte
  Erinnerung bleibt nach Abmeldung oder Absage stehen (`ReminderDiffEngine` cancelt
  nur den Alarm). Vorschlag: `PendingSearchSelection.Exam` (hebt schon hervor) und
  `dismissPosted` im Diff.
- Learnweb-Abgaben: Erinnerung bleibt nach Abgabe stehen, Tipp nur in den Tab.
  Vorschlag wie Klausuren.
- Termine: Tipp öffnet den Kalender, nicht den Tag; gelöschter Termin lässt eine
  schon angezeigte Erinnerung stehen. Vorschlag: `PendingSearchSelection.CalendarEvent`
  und `dismissPosted` beim Löschen. Kalender selbst bleibt unangetastet.
- Bib "Lieblingsraum frei" und Mensa "Lieblingsgericht": bleiben stehen, wenn das
  Zeitfenster vorbei bzw. der Tag um ist. Vorschlag: `setTimeoutAfter` bis Blockende
  bzw. Ende der Essenszeit.
- Sport und Kino: es gibt derzeit keine Mitteilungen dieser Art, das Ziel
  Push-Center ist daher folgenlos.

## Tests

- `MailNotificationPlannerTest`: ID-Bereich und Stabilität, Text, Aktionen mit und
  ohne Sperre, Obergrenze, Aufräumen inklusive Zusammenfassung.
- `EmailRepositoryNotificationTest`: je Mail eine Meldung, Erst-Sync still,
  Aufräumen nach Sync, `markRead`, Archivieren, Löschen.
- `EmailViewModel`: Vormerkung per UID öffnet die Mail, wartet auf die Sperre,
  Hinweis bei fehlender Mail.
- Deep-Link-Controller und Nav-Ziele.
