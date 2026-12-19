# Mail-Ordner vom Server (Design)

Stand: 2026-12-17. Projekt, volles Design.

## Absicht

Kjell: "die vom mail server abrufen", "habe von der unimail nämlich einen auto sort
in einen ordner und die mails werden einfach nicht angezeigt", "wie machen das
richtige mail apps? so machen".

Eine Regel auf dem Uni-Mailserver sortiert eingehende Mails automatisch in einen
Ordner. HiUni synchronisiert nur Posteingang und Gesendet, diese Mails tauchen in der
App deshalb nie auf und lösen keine Mitteilung aus. Kjell verpasst sie. Ziel: alle
Server-Ordner sind in HiUni sichtbar, werden im Hintergrund synchronisiert, und neue
Mails in ihnen melden sich wie im Posteingang, gesteuert pro Ordner wie in
Thunderbird, K-9 oder FairEmail.

## Ausgangslage (gelesen am 2026-12-17)

- `EmailEntity.folder` ist ein logischer Name: `INBOX`, `Sent`, `Archive`. Eindeutig
  ist `(folder, uid)`. UIDs gelten je IMAP-Ordner, nicht global.
- `EmailRepositoryImpl.refresh()` holt Posteingang (`fetchHeaders`, neue UIDs
  einfügen, `pruneNotIn`), dann Best-Effort `syncSent()`. Danach Mitteilungen für neue
  ungelesene Posteingangs-Mails über `MailNotificationPlanner` und Aufräumen über
  `reconcileMailNotifications()` (nur `INBOX`, `unreadInboxUids`).
- `Archive` ist lokal: archivierte Mails werden auf dem Server per MOVE verschoben und
  lokal nur umetikettiert (`markFolderByRowId`), mit der alten INBOX-UID. Der
  Archiv-Ordner des Servers wird nicht synchronisiert.
- `ImapClient` öffnet je Aufruf eine eigene Verbindung (`fetchHeaders`, `moveByUid`, …).
  `discoverSentFolder`/`discoverArchiveFolder` listen bereits alle Ordner
  (`store.defaultFolder.list("*")`).
- Mitteilungs-IDs: `MailNotificationPlanner.systemIdFor(uid)`, Push-Center-Schlüssel
  `email_uid:<uid>`, Tipp öffnet über `PendingSearchSelection.InboxMail(uid)`. Alles
  setzt stillschweigend den Posteingang voraus.
- Rundmails werden auf Wunsch stumm gemeldet (`mailMuteRundmail`), die Mail-Sperre
  verbirgt Inhalte (`mailRequiresBiometric`, `mailNotificationShowContent`).
- Sync-Auslöser: periodischer Worker, `PushSyncWorker` (Push-Weckruf), Login-Sync,
  Pull-to-Refresh. Alle rufen `refresh()`.
- Room-Datenbank Version 38, Schema-Export an.

## Ziele

- Alle Ordner des Servers erscheinen in HiUni, mit Unterordnern und Zahl ungelesener
  Mails.
- Jeder synchronisierte Ordner wird bei jedem Sync im Hintergrund abgeglichen.
- Neue ungelesene Mails in einem Ordner lösen eine Mitteilung aus, wenn für den Ordner
  "Mitteilungen" an ist. Die Mitteilung nennt den Ordner, ein Tipp öffnet die Mail im
  richtigen Ordner (nach dem Entsperren der Mail-Sperre, wie heute).
- Pro Ordner zwei Schalter: **Mitteilungen** und **Im Posteingang zeigen**.
- Mails in Ordnern lassen sich lesen, als gelesen/ungelesen markieren, markieren
  (Stern) und löschen wie Posteingangs-Mails, Änderungen gehen an den Server.
- Mitteilungen verschwinden, sobald die Mail gelesen, gelöscht oder vom Server
  verschwunden ist, auch für Ordner-Mails; das Push-Center folgt wie bei Inbox-Mails.

## Nicht-Ziele

- Kein Verschieben von Mails in Ordner (eigener späterer Schritt).
- Keine Ordner anlegen, umbenennen oder löschen.
- Keine Server-Filterregeln (Sieve) in der App verwalten.
- Kein IMAP IDLE pro Ordner; es bleibt beim bestehenden Sync-Rhythmus plus Push.
- Archivieren bleibt wie es ist (lokal umetikettiert, Server-Archiv nicht als Ordner
  synchronisiert, siehe unten).

## Anti-Ziele

- Der Sync darf merklich nicht langsamer werden, wenn sich nichts geändert hat.
- Keine Mitteilungsflut beim ersten Sync nach dem Update (bestehende Ordner-Mails sind
  nicht "neu").
- Keine doppelten Mails: dieselbe Server-Mail darf nicht zweimal in der Liste stehen.

## Wege

1. **Alle Ordner im Hintergrund synchronisieren (gewählt, Kjell: "B").** Nur so
   melden sich auto-sortierte Mails von selbst. Kosten werden über eine
   Änderungsprüfung je Ordner (STATUS) klein gehalten.
2. **Laden beim Öffnen, zwischenspeichern.** Schont Akku, aber genau die
   auto-sortierten Mails bleiben unbemerkt, bis man den Ordner öffnet. Löst Kjells
   Problem nicht. Verworfen.
3. **Nur live anzeigen.** Offline leer, jedes Öffnen wartet. Passt nicht zur sonst
   offline-fähigen Mail-App. Verworfen.

Darstellung folgt dem Muster der großen Clients (Kjell: "so machen"): Mails bleiben im
Ordner, in den der Server sie sortiert hat; was benachrichtigt und was im Posteingang
mit erscheint, wird pro Ordner eingestellt.

## Entwurf

### Daten

- **Neue Room-Tabelle `mail_folders`** (Migration 38 auf 39):
  `path` (Server-Pfad, Primärschlüssel), `displayName` (letzter Pfadteil),
  `parentPath` (aus dem Trennzeichen des Servers, `null` für oberste Ebene),
  `role` (`NORMAL`, `TRASH`, `JUNK`, `DRAFTS`, `SENT`, `ARCHIVE`, `INBOX`),
  `notify`, `showInInbox` (Booleans), `uidValidity`, `uidNext`, `unreadCount`,
  `messageCount`, `lastSyncedAt`, `selectable` (Ordner ohne `\Noselect`).
- **Ordner-Mails** in `emails` mit `folder = "srv:<path>"`. Das Präfix verhindert
  Kollisionen mit den logischen Namen `INBOX`/`Sent`/`Archive` (ein Server-Ordner
  heißt oft genau "Sent" oder "Archive"). `resolveServerFolder` schneidet das Präfix
  ab. Kein neues Feld in `EmailEntity` nötig.
- **Rollen** zuerst aus den SPECIAL-USE-Attributen des Servers (`\Trash`, `\Junk`,
  `\Drafts`, `\Sent`, `\Archive`), sonst über Namen (deutsch und englisch, wie in
  `discoverSentFolder`/`discoverArchiveFolder`).
- **Nicht als `srv:`-Ordner synchronisiert:** `INBOX` (bleibt `INBOX`), der als
  Gesendet erkannte Ordner (bleibt `Sent`) und der als Archiv erkannte Ordner (bleibt
  lokal `Archive`, sonst stünden archivierte Mails doppelt da). Sie erscheinen in der
  Ordnerliste nicht ein zweites Mal.

### Standardwerte

| Rolle | Synchronisiert | Mitteilungen | Im Posteingang zeigen |
|---|---|---|---|
| `NORMAL` (eigene Ordner, auch Unterordner von INBOX) | ja | **an** | aus |
| `TRASH`, `JUNK` | nein (Mails nur beim Öffnen) | aus | aus |
| `DRAFTS` | nein (beim Öffnen) | aus | aus |

Bewusste Abweichung von Gmail (Label-Mitteilungen dort standardmäßig aus): in Kjells
Ordner sortiert eine Server-Regel ein, genau diese Mails sollen sich melden. Neu
auftauchende Ordner bekommen dieselben Standardwerte.

### Sync

- `refresh()` bleibt der einzige Einstieg. Nach Posteingang und Gesendet folgt
  `syncFolders()`, Best-Effort wie `syncSent()` (Fehler darin entwerten den
  Posteingangs-Sync nicht).
- Ordnerliste neu vom Server höchstens alle 6 Stunden oder bei Pull-to-Refresh auf
  der Ordnerliste; dazwischen aus `mail_folders`.
- **Eine IMAP-Verbindung für alle Ordner** (neue `ImapClient`-Funktion, die eine
  Sitzung öffnet und pro Ordner arbeitet), statt einer Verbindung je Ordner.
- Je synchronisiertem Ordner zuerst **STATUS** (`UIDNEXT`, `UIDVALIDITY`, `UNSEEN`,
  `MESSAGES`). Unverändert (`uidNext`, `messageCount` und `unreadCount` gleich) heißt:
  keine Header holen. Ändert sich nur `UNSEEN` (z.B. im Webmail gelesen), werden die
  Header trotzdem geholt, damit wie im Posteingang auf dem Server gelesene Mails ihre
  Mitteilung verlieren (`serverReadUids` je Ordner). *(Entscheidung des Designs nach
  Builder-Check.)*
- Geändert: Header der neuesten 200 holen (wie Posteingang), neue UIDs einfügen,
  `pruneNotIn` für den Ordner. `UIDVALIDITY` geändert: alle Zeilen des Ordners
  verwerfen und neu laden, ohne Mitteilungen.
- Ordner, die auf dem Server verschwunden sind: Zeilen und Eintrag löschen.
- **Obergrenze:** höchstens 40 synchronisierte Ordner je Sync (die mit `notify` zuerst,
  dann nach Name). Mehr ist beim Uni-Postfach nicht zu erwarten; Ordner jenseits
  der Grenze laden beim Öffnen.
- Ordner mit Rolle `TRASH`/`JUNK`/`DRAFTS` werden nur beim Öffnen geladen (gleicher
  Code, angestoßen aus der Ordner-Ansicht).
- Body-Prefetch bleibt auf den Posteingang beschränkt; Ordner-Mails laden den Body beim
  Öffnen.

### Mitteilungen

- Gemeldet werden nur Mails, die **bei diesem Sync neu** in einen Ordner mit
  `notify = true` kamen und ungelesen sind.
- **Wann ein Ordner still bleibt** *(Entscheidung nach Builder-Check)*: Maßgeblich ist
  `lastSyncedAt`, nicht "keine bekannten UIDs". Ein leerer, schon abgeglichener Ordner
  meldet seine erste Mail also. Still bleibt nur der allererste Abgleich aller Ordner
  nach dem Update (Merker in den Einstellungen, `folderSyncInitialized`). Ordner, die
  später neu auf dem Server auftauchen (z.B. von einer Regel frisch angelegt), melden
  beim ersten Abgleich nur ungelesene Mails, die nach dem vorherigen Ordnerlisten-Abruf
  eingegangen sind (`receivedAt`). So meldet sich ein neuer Regel-Ordner, ein im
  Webmail angelegter Ordner mit verschobenen Alt-Mails aber nicht.
- Stummgeschaltete Rundmails, Mail-Sperre und Inhalts-Schalter gelten unverändert.
- **IDs und Schlüssel ordnerfähig machen:** `MailNotificationPlanner` bekommt neben
  der UID den Ordner. Posteingang behält die heutigen IDs und den Schlüssel
  `email_uid:<uid>` (bestehende Einträge bleiben gültig). Ordner-Mails bekommen den
  Schlüssel `email_msg:<folder>:<uid>` und eine ID aus einem stabilen Hash von
  `(folder, uid)` im selben Mail-ID-Bereich, Kollisionen dort werden in Kauf
  genommen (gleiches Prinzip wie heute `uid mod 150_000_000`).
- Titel mit Ordner: "Ordnername · Absender", Text: Betreff (bei Sperre ohne
  Freigabe wie heute nur "Neue E-Mail"). Alle Mail-Meldungen bleiben in der einen
  Gruppe mit gemeinsamer Zusammenfassung, das Limit von 8 Einzelmeldungen gilt je Sync
  über alle Ordner.
- **Aufräumen** (`reconcileMailNotifications`) über alle Ordner: behalten wird nur,
  was lokal ungelesen ist, egal in welchem Ordner. Push-Center-Einträge mit beiden
  Schlüsselformen werden als gelesen markiert, wenn ihre Mail gelesen oder weg ist.
- **Tipp** öffnet über eine neue `PendingSearchSelection.FolderMail(folder, uid)` die
  Mail; die Mail-Ansicht wechselt dabei in den passenden Ordner.
- **Aktions-Knöpfe** *(Entscheidung nach Builder-Check)*: werden ordnerfähig.
  Ordner-Mails bekommen nur "Als gelesen" (kein "Archivieren", siehe unten). Die
  Aktion trägt Ordner und UID, `NotificationActionHandler` sucht die Mail über beide
  statt über `findInboxMail`.

### Oberfläche

- Hinter den festen Pillen eine Pille **"Ordner"** mit Zahl der ungelesenen Mails in
  Ordnern mit `notify = true` (z.B. "Ordner 3"), keine Zahl bei 0.
- Tipp öffnet eine Liste (Bottom Sheet) aller Ordner, Unterordner eingerückt, mit
  Ungelesen-Zahl. Pro Zeile Tipp öffnet den Ordner; ein Glocken-Symbol schaltet
  "Mitteilungen". Ein Menü pro Zeile (oder langes Drücken) enthält
  "Im Posteingang zeigen". Ordner ohne `selectable` sind nur Überschriften.
- Ein geöffneter Ordner nutzt die bestehende Liste: Kopfzeile mit Ordnername statt
  "Posteingang", Wischgesten wie im Posteingang, aber ohne "Archivieren" (Archiv-Logik
  hängt an Inbox-UIDs, siehe Nicht-Ziele). Kategorie-Chips (Persönlich/Rundmails/
  Systeme) nur im Posteingang, wie heute.
- **Im Posteingang zeigen:** Die Posteingangs-Liste enthält zusätzlich die Mails aller
  Ordner mit `showInInbox = true`, nach Datum gemischt, jede mit einem kleinen
  Ordner-Etikett in der Zeile. *(Entscheidungen nach Builder-Check:)* Die
  Kategorie-Chips gelten auch für diese Mails (die Einordnung hängt nur am Absender).
  Die Wischgeste "Archivieren" ist für Mails außerhalb von `INBOX` ausgeblendet, auch
  in der gemischten Liste. `showInInbox` steuert nur die Anzeige, Mitteilungen hängen
  allein an `notify`.
- Suche: Ordner-Mails sind in der In-Tab-Suche über "Alle Ordner" nicht enthalten;
  gesucht wird wie heute im aktuell gewählten Ordner. Die globale Spotlight-Suche
  findet Ordner-Mails mit, und ein Treffer öffnet sie im richtigen Ordner.

### Lese-, Stern-, Lösch-Aktionen

- Flag-Änderungen (gelesen, Stern) laufen über die bestehende Warteschlange
  (`PendingMailFlagStore`), mit dem Server-Pfad des Ordners. Löschen wie heute
  (Server, dann lokal; "nur lokal löschen" setzt `isHiddenLocally`).
- `Markiert`-Ansicht zeigt markierte Mails aller Ordner (heute schon ordnerübergreifend
  über `isStarred`).

## Tests

- Rein und JVM-getestet: Rollen-Erkennung (SPECIAL-USE und Namen), Standardwerte,
  Baum aus Pfaden und Trennzeichen, Änderungsentscheidung aus STATUS-Werten,
  `MailNotificationPlanner` mit Ordnern (IDs, Schlüssel, Titel, Aufräumen über
  Ordner), Schlüssel-Parsing beider Formate.
- Repository (MockK wie `EmailRepositoryNotificationTest`): neue Mail in
  benachrichtigendem Ordner meldet sich, Erst-Laden still, `notify = false` still,
  UIDVALIDITY-Wechsel still, Lesen räumt Ordner-Mitteilung und Push-Center-Eintrag ab.
- Migration 38 auf 39 mit Room-Migrationstest, falls das Projekt solche hat, sonst
  Schema-JSON committen.

## Dem Bauenden überlassen

- Genaue Form der Ordnerliste (Bottom Sheet vs. eigene Seite), solange sie zum
  bestehenden Pillen-Stil passt (handgestaltete Surface+Text, keine Emojis).
- Wie die eine IMAP-Sitzung für alle Ordner im `ImapClient` geschnitten wird.
- Hash-Funktion für Ordner-Mitteilungs-IDs.
- Ob die Ordnerliste ein eigenes ViewModel bekommt.
