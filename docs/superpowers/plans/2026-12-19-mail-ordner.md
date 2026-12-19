# Mail-Ordner vom Server Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Alle IMAP-Ordner des Uni-Postfachs erscheinen in HiUni, werden im Hintergrund synchronisiert und melden neue Mails pro Ordner einstellbar.

**Architecture:** Reine Regeln (Rollen, Standardwerte, Baum, Änderungsprüfung, Speicher-Schlüssel) in `feature/email/data/folders/`, Ordner-Metadaten in einer neuen Room-Tabelle `mail_folders`, Ordner-Mails in `emails` unter `folder = "srv:<path>"`. `EmailRepositoryImpl.refresh()` ruft nach Posteingang und Gesendet `syncFolders()` auf, das über eine einzige IMAP-Sitzung STATUS je Ordner prüft und nur geänderte Ordner lädt. Mitteilungen, Deep-Links und Aktionen werden ordnerfähig, die Mail-Ansicht bekommt eine Pille "Ordner" mit Liste.

**Tech Stack:** Kotlin, Jetpack Compose, Room (SQLCipher), Hilt, Jakarta/Angus Mail (IMAP), JUnit4, MockK, Robolectric (Migrationstest), Turbine.

**Spec:** `docs/superpowers/specs/2026-12-17-mail-ordner-design.md`

## Global Constraints

- Room-Datenbank von Version 38 auf **39**, Migration `MIGRATION_38_39` in `ALL_MIGRATIONS`, Schema-JSON `app/schemas/de.transio.hiuni.core.database.AppDatabase/39.json` committen.
- Ordner-Mails: `EmailEntity.folder = "srv:" + serverPath`. Logische Namen `INBOX`, `Sent`, `Archive` bleiben unverändert.
- Synchronisiert werden höchstens **40** Ordner je Sync (zuerst `notify = true`, dann nach Pfad). Header je Ordner: die neuesten **200**.
- Ordnerliste vom Server neu höchstens alle **6 Stunden** (oder bei Pull-to-Refresh in der Ordnerliste).
- Standardwerte: `NORMAL` synchronisiert, `notify = true`, `showInInbox = false`. `TRASH`, `JUNK`, `DRAFTS`: nicht synchronisiert, beides aus.
- Posteingangs-Mitteilungen behalten ID-Schema und Schlüssel `email_uid:<uid>`. Ordner-Mails: Schlüssel `email_msg:<folder>:<uid>` (folder = Speicherwert mit `srv:`), ID im Mail-Bereich von `MailNotificationPlanner`.
- Höchstens **8** Einzelmeldungen je Sync über alle Ordner zusammen.
- Archiv-Erkennung: Ein Ordner gilt nur als Server-Archiv (und wird dann **nicht** als `srv:`-Ordner synchronisiert), wenn er das SPECIAL-USE-Attribut `\Archive` trägt **oder** genau der Ordner ist, den `discoverArchiveFolder()` liefert **und** lokal mindestens eine Zeile mit `folder = "Archive"` existiert (die App hat dorthin archiviert). Ein reiner Namenstreffer "Archiv"/"Archive" ohne beides ist `NORMAL`.
- Kommentare und UI-Texte deutsch, keine Gedankenstriche, keine Emojis in UI-Strings. Handgestaltete Surface+Text-Pillen wie `FolderPill`/`CategoryPill` in `EmailScreen.kt`.
- Commits direkt auf `main`, ohne `Co-Authored-By`-Zeile. Nach jedem Task `./gradlew :app:testDebugUnitTest -q` grün.

## Review Focus

1. Server-Ordner heißt "Archiv" (Kjells Regel-Ordner könnte so heißen) ohne `\Archive`-Attribut und ohne lokale Archiv-Zeilen: muss als `NORMAL` synchronisiert werden und melden. Test in Task 1 (`rolle_archiv_name_allein_ist_normal`) und Task 4.
2. Ordnerpfade mit Umlauten, Leerzeichen und Trennzeichen (`INBOX/Prüfungsamt 2026`, `INBOX.Uni.SE`): Speicher-Schlüssel und Mitteilungs-Schlüssel müssen umkehrbar sein, auch wenn der Pfad `:` enthält. Test in Task 1 und Task 5.
3. Ordner verschwindet auf dem Server (umbenannt oder gelöscht): Zeilen, Ordner-Eintrag und offene Mitteilungen verschwinden, keine Absturzschleife. Test in Task 4.
4. Verbindungsabbruch mitten in `syncFolders()`: Posteingangs-Ergebnis von `refresh()` bleibt `Success`, bereits abgeglichene Ordner bleiben gespeichert. Test in Task 4.
5. Ein Ordner hat `\Noselect` (nur Elternknoten): erscheint als Überschrift, wird nie per STATUS/SELECT angefragt. Test in Task 1 (Baum) und Task 4.

---

### Task 1: Reine Ordner-Regeln

**Files:**
- Create: `app/src/main/java/de/transio/hiuni/feature/email/data/folders/MailFolderRules.kt`
- Test: `app/src/test/java/de/transio/hiuni/feature/email/data/folders/MailFolderRulesTest.kt`

**Interfaces:**
- Produces:
  - `enum class MailFolderRole { INBOX, SENT, ARCHIVE, TRASH, JUNK, DRAFTS, NORMAL }`
  - `data class ServerFolderInfo(val path: String, val delimiter: Char?, val attributes: Set<String>, val selectable: Boolean)` (Attribute klein geschrieben, mit Backslash, z.B. `"\\trash"`)
  - `data class FolderDefaults(val synced: Boolean, val notify: Boolean, val showInInbox: Boolean)`
  - `data class FolderStatusSnapshot(val uidValidity: Long, val uidNext: Long, val messageCount: Int, val unreadCount: Int)`
  - `enum class FolderSyncDecision { SKIP, FETCH, RESET }`
  - `data class FolderNode(val info: ServerFolderInfo, val displayName: String, val parentPath: String?, val depth: Int)`
  - `object MailFolderRules` mit:
    - `const val STORAGE_PREFIX = "srv:"`
    - `fun storageKey(path: String): String`, `fun pathFromStorageKey(key: String): String?` (null wenn kein Präfix)
    - `fun roleOf(info: ServerFolderInfo, sentPath: String?, archivePath: String?, appHasArchived: Boolean): MailFolderRole`
    - `fun defaultsFor(role: MailFolderRole): FolderDefaults`
    - `fun tree(folders: List<ServerFolderInfo>): List<FolderNode>` (Vorordnung: Eltern vor Kindern, Geschwister nach `displayName` mit `String.CASE_INSENSITIVE_ORDER`)
    - `fun decide(previous: FolderStatusSnapshot?, current: FolderStatusSnapshot): FolderSyncDecision`
    - `fun syncOrder(candidates: List<Pair<String, Boolean>>, limit: Int = 40): List<String>` (Paar = Pfad, notify)

- [ ] **Step 1: Tests schreiben**

```kotlin
@Test fun speicherschluessel_ist_umkehrbar() {
    val p = "INBOX/Prüfungsamt 2026: Sommer"
    assertEquals("srv:$p", MailFolderRules.storageKey(p))
    assertEquals(p, MailFolderRules.pathFromStorageKey("srv:$p"))
    assertNull(MailFolderRules.pathFromStorageKey("INBOX"))
}
@Test fun rolle_aus_special_use() {
    assertEquals(MailFolderRole.TRASH, role("Papierkorb", setOf("\\trash")))
    assertEquals(MailFolderRole.JUNK, role("Spam", setOf("\\junk")))
    assertEquals(MailFolderRole.DRAFTS, role("Entwürfe", setOf("\\drafts")))
    assertEquals(MailFolderRole.ARCHIVE, role("Ablage", setOf("\\archive")))
}
@Test fun rolle_aus_namen_ohne_attribute() {
    assertEquals(MailFolderRole.TRASH, role("Trash")); assertEquals(MailFolderRole.TRASH, role("INBOX.Papierkorb"))
    assertEquals(MailFolderRole.JUNK, role("Junk")); assertEquals(MailFolderRole.JUNK, role("Spam"))
    assertEquals(MailFolderRole.DRAFTS, role("Drafts")); assertEquals(MailFolderRole.DRAFTS, role("Entwürfe"))
    assertEquals(MailFolderRole.INBOX, role("INBOX")); assertEquals(MailFolderRole.NORMAL, role("INBOX/SE-Projekt"))
}
@Test fun rolle_gesendet_und_archiv_aus_discovery() {
    assertEquals(MailFolderRole.SENT, MailFolderRules.roleOf(info("Gesendet"), sentPath = "Gesendet", archivePath = null, appHasArchived = false))
    assertEquals(MailFolderRole.ARCHIVE, MailFolderRules.roleOf(info("Archiv"), sentPath = null, archivePath = "Archiv", appHasArchived = true))
}
@Test fun rolle_archiv_name_allein_ist_normal() {
    assertEquals(MailFolderRole.NORMAL, MailFolderRules.roleOf(info("Archiv"), sentPath = null, archivePath = "Archiv", appHasArchived = false))
    assertEquals(MailFolderRole.NORMAL, MailFolderRules.roleOf(info("INBOX/Archive"), sentPath = null, archivePath = null, appHasArchived = true))
}
@Test fun standardwerte() {
    assertEquals(FolderDefaults(synced = true, notify = true, showInInbox = false), MailFolderRules.defaultsFor(MailFolderRole.NORMAL))
    listOf(MailFolderRole.TRASH, MailFolderRole.JUNK, MailFolderRole.DRAFTS).forEach {
        assertEquals(FolderDefaults(false, false, false), MailFolderRules.defaultsFor(it))
    }
}
@Test fun baum_mit_trennzeichen_und_noselect() {
    val nodes = MailFolderRules.tree(listOf(
        ServerFolderInfo("Uni/SE", '/', emptySet(), true),
        ServerFolderInfo("Uni", '/', setOf("\\noselect"), false),
        ServerFolderInfo("Privat", '/', emptySet(), true),
        ServerFolderInfo("Uni/Prüfungsamt", '/', emptySet(), true)))
    assertEquals(listOf("Privat", "Uni", "Uni/Prüfungsamt", "Uni/SE"), nodes.map { it.info.path })
    assertEquals(listOf(0, 0, 1, 1), nodes.map { it.depth })
    assertEquals("SE", nodes.last().displayName); assertEquals("Uni", nodes.last().parentPath)
}
@Test fun entscheidung_aus_status() {
    val s = FolderStatusSnapshot(uidValidity = 7, uidNext = 100, messageCount = 40, unreadCount = 2)
    assertEquals(FolderSyncDecision.FETCH, MailFolderRules.decide(null, s))
    assertEquals(FolderSyncDecision.SKIP, MailFolderRules.decide(s, s))
    assertEquals(FolderSyncDecision.FETCH, MailFolderRules.decide(s, s.copy(uidNext = 101, messageCount = 41)))
    assertEquals(FolderSyncDecision.FETCH, MailFolderRules.decide(s, s.copy(messageCount = 39)))
    assertEquals(FolderSyncDecision.FETCH, MailFolderRules.decide(s, s.copy(unreadCount = 1)))
    assertEquals(FolderSyncDecision.RESET, MailFolderRules.decide(s, s.copy(uidValidity = 8)))
}
@Test fun reihenfolge_und_obergrenze() {
    val c = (1..45).map { "F%02d".format(it) to (it % 2 == 0) }
    val order = MailFolderRules.syncOrder(c)
    assertEquals(40, order.size)
    assertTrue(order.take(22).all { it.removePrefix("F").toInt() % 2 == 0 })
}
```
(`role(name, attrs = emptySet())` und `info(name)` sind private Test-Helfer mit `sentPath = null, archivePath = null, appHasArchived = false`.)

- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*MailFolderRulesTest' -q` schlägt fehl (Klassen fehlen).
- [ ] **Step 3:** `MailFolderRules.kt` umsetzen. Namenslisten (Vergleich auf den letzten Pfadteil, klein): Trash `trash, deleted items, deleted messages, papierkorb, gelöschte elemente, gelöschte objekte`; Junk `junk, spam, junk-e-mail, junk e-mail`; Drafts `drafts, entwürfe, entwuerfe`. `SENT`/`ARCHIVE` nur über die Parameter bzw. SPECIAL-USE (`\sent`, `\archive`), Archiv per Discovery nur mit `appHasArchived`. `decide`: RESET bei anderer `uidValidity`, SKIP nur wenn alle vier Werte gleich.
- [ ] **Step 4:** Test grün.
- [ ] **Step 5:** Commit `feat(email): Regeln für Server-Ordner (Rollen, Baum, Abgleich)`.

### Task 2: Tabelle `mail_folders`, Migration 38 auf 39

**Files:**
- Create: `app/src/main/java/de/transio/hiuni/feature/email/data/folders/MailFolderEntity.kt`, `.../folders/MailFolderDao.kt`
- Modify: `core/database/AppDatabase.kt` (Entity, `abstract fun mailFolderDao()`, `version = 39`), `core/database/Migrations.kt` (`MIGRATION_38_39`, in `ALL_MIGRATIONS`), `di/DatabaseModule.kt` (DAO bereitstellen wie die anderen), `feature/email/data/EmailDao.kt`
- Test: `app/src/test/java/de/transio/hiuni/core/database/RoomMigrationTest.kt`, `app/src/test/java/de/transio/hiuni/feature/email/data/folders/MailFolderDaoTest.kt`

**Interfaces:**
- Consumes: `MailFolderRole` (Task 1), gespeichert als `TEXT` (Name).
- Produces:
  - `@Entity(tableName = "mail_folders") data class MailFolderEntity(@PrimaryKey val path: String, val displayName: String, val parentPath: String?, val depth: Int, val role: MailFolderRole, val selectable: Boolean, val synced: Boolean, val notify: Boolean, val showInInbox: Boolean, val uidValidity: Long?, val uidNext: Long?, val messageCount: Int?, val unreadCount: Int, val lastSyncedAt: Long?, val discoveredAt: Long, val sortIndex: Int)`
  - `MailFolderDao`: `fun observeAll(): Flow<List<MailFolderEntity>>` (nach `sortIndex`), `suspend fun all(): List<MailFolderEntity>`, `suspend fun upsertAll(list: List<MailFolderEntity>)`, `suspend fun deleteNotIn(paths: List<String>)`, `suspend fun setNotify(path: String, value: Boolean)`, `suspend fun setShowInInbox(path: String, value: Boolean)`, `suspend fun updateStatus(path: String, uidValidity: Long, uidNext: Long, messageCount: Int, unreadCount: Int, lastSyncedAt: Long)`
  - `EmailDao` neu: `@Query("SELECT COUNT(*) FROM emails WHERE folder = 'Archive'") suspend fun archivedCount(): Int`, `@Query("DELETE FROM emails WHERE folder = :folder") suspend fun deleteFolder(folder: String)`, `@Query("SELECT folder, uid FROM emails WHERE isRead = 0 AND isHiddenLocally = 0 AND (folder = 'INBOX' OR folder LIKE 'srv:%')") suspend fun unreadKeys(): List<FolderUid>` mit `data class FolderUid(val folder: String, val uid: Long)` in `EmailDao.kt`, sowie `fun observeInboxWithFolders(folders: List<String>): Flow<List<EmailEntity>>` (`folder = 'INBOX' OR folder IN (:folders)`, sonst wie `observeFolder`).
  - Typ-Konverter für `MailFolderRole` in `core/database/Converters.kt`.

- [ ] **Step 1: Migrationstest** `migration_38_39_legt_mail_folders_an()` nach dem Muster der vorhandenen Tests: DB v38 anlegen, migrieren und validieren, danach `INSERT` einer Zeile in `mail_folders` mit allen Spalten und Lesen zurück. `kette_deckt_alle_versionen_von_1_bis_38_ab` auf **39** umstellen (Name und `assertEquals(39, end)`).
- [ ] **Step 2: DAO-Test** mit `InMemoryDatabase` (vorhanden in `core/database`): `upsertAll` + `observeAll` sortiert nach `sortIndex`; `deleteNotIn(listOf("A"))` lässt nur "A"; `setNotify` ändert nur den einen Ordner; `unreadKeys()` liefert INBOX- und `srv:`-Zeilen, nicht `Sent`/`Archive`.
- [ ] **Step 3:** Tests rot.
- [ ] **Step 4:** Umsetzen; `./gradlew :app:kspDebugKotlin` erzeugt `39.json`.
- [ ] **Step 5:** Tests grün, Commit `feat(email): Tabelle mail_folders (DB 39)` inklusive `39.json`.

### Task 3: IMAP: Ordnerliste und Abgleich in einer Sitzung

**Files:**
- Modify: `app/src/main/java/de/transio/hiuni/feature/email/data/ImapClient.kt`
- Test: `app/src/test/java/de/transio/hiuni/feature/email/data/ImapFolderMappingTest.kt`

**Interfaces:**
- Consumes: `ServerFolderInfo`, `FolderStatusSnapshot`, `FolderSyncDecision`, `MailFolderRules.decide` (Task 1).
- Produces (in `ImapClient`):
  - `suspend fun listFolders(): List<ServerFolderInfo>` (`store.defaultFolder.list("*")`, `fullName`, `separator`, `IMAPFolder.attributes` klein, `selectable = (type and Folder.HOLDS_MESSAGES) != 0` und kein `\noselect`)
  - `data class FolderSyncRequest(val path: String, val previous: FolderStatusSnapshot?, val forceFetch: Boolean = false)`
  - `data class FolderSyncResult(val path: String, val status: FolderStatusSnapshot?, val decision: FolderSyncDecision, val headers: List<ImapHeaders>?, val error: Throwable?)`
  - `suspend fun syncFolders(requests: List<FolderSyncRequest>, limit: Int = 200): List<FolderSyncResult>`: **eine** Verbindung; je Ordner STATUS über `IMAPFolder.doCommand` bzw. `IMAPFolder.getStatusItem` für `UIDNEXT`, `UIDVALIDITY`, `MESSAGES`, `UNSEEN`; `decide`; bei FETCH/RESET (oder `forceFetch`) Header wie in `fetchHeaders` (gleiche FetchProfile- und Mapping-Logik, in eine private Funktion `readHeaders(folder: IMAPFolder, limit: Int)` herausziehen, die `fetchHeaders` ebenfalls nutzt). Fehler eines Ordners landen in `error`, die Schleife läuft weiter; Verbindungsverlust bricht ab und liefert für die restlichen Ordner `error`.
  - `internal fun toServerFolderInfo(fullName: String, separator: Char, attributes: Array<String>?, type: Int): ServerFolderInfo` als testbare reine Abbildung.

- [ ] **Step 1: Test** `toServerFolderInfo` mit `attributes = arrayOf("\\HasNoChildren", "\\Trash")` ergibt `attributes = setOf("\\hasnochildren", "\\trash")`, `selectable = true`; mit `"\\Noselect"` bzw. `type = Folder.HOLDS_FOLDERS` `selectable = false`; `separator = '.'` bleibt `'.'`.
- [ ] **Step 2:** rot. **Step 3:** umsetzen, `fetchHeaders` auf `readHeaders` umstellen (Verhalten unverändert, bestehende Tests müssen grün bleiben). **Step 4:** `./gradlew :app:testDebugUnitTest -q` grün.
- [ ] **Step 5:** Commit `feat(email): IMAP-Ordnerliste und STATUS-Abgleich in einer Sitzung`.

### Task 4: Repository: Ordner synchronisieren, lesen, einstellen

**Files:**
- Create: `app/src/main/java/de/transio/hiuni/feature/email/data/folders/MailFolderSync.kt` (Klasse `MailFolderSync`, von `EmailRepositoryImpl` genutzt)
- Modify: `feature/email/data/EmailRepository.kt`, `core/datastore/SettingsDataStore.kt`
- Test: `app/src/test/java/de/transio/hiuni/feature/email/data/folders/MailFolderSyncTest.kt`, bestehende `EmailRepository*Test.kt` (Konstruktor)

**Interfaces:**
- Consumes: Tasks 1 bis 3.
- Produces:
  - `SettingsDataStore`: `val mailFoldersInitialized: Flow<Boolean>` (Standard `false`), `suspend fun setMailFoldersInitialized(value: Boolean)`, `val mailFolderListFetchedAt: Flow<Long>` (Standard `0`), `suspend fun setMailFolderListFetchedAt(epochMillis: Long)`.
  - `class MailFolderSync @Inject constructor(imap: ImapClient, emailDao: EmailDao, folderDao: MailFolderDao, settings: SettingsDataStore, clock: Clock)` mit
    - `suspend fun refreshFolderList(force: Boolean)`: alle 6 h oder bei `force`; Rollen über `MailFolderRules.roleOf` mit `imap.discoverSentFolder()`, `imap.discoverArchiveFolder()`, `appHasArchived = emailDao.archivedCount() > 0`; neue Ordner bekommen `defaultsFor`, bestehende behalten `notify`/`showInInbox`; Ordner mit Rolle `INBOX`, `SENT`, `ARCHIVE` werden **nicht** gespeichert; verschwundene: `folderDao.deleteNotIn` und `emailDao.deleteFolder("srv:$path")`.
    - `suspend fun sync(): FolderSyncOutcome` mit `data class FolderSyncOutcome(val newUnread: List<EmailEntity>, val serverReadKeys: Set<FolderUid>)`: Kandidaten `synced && selectable`, Reihenfolge `MailFolderRules.syncOrder`; Ergebnis je Ordner: RESET verwirft Zeilen und lädt still; FETCH fügt neue UIDs ein (wie `refresh()` für INBOX, `folder = "srv:$path"`), `pruneNotIn`, sammelt `serverReadKeys` (Server meldet gelesen, Zeile bekannt); `updateStatus`.
    - **Melde-Regel** für `newUnread`: Mail ist neu eingefügt und ungelesen und Ordner hat `notify`; zusätzlich: `mailFoldersInitialized == true` (sonst alles still, danach auf `true` setzen); Ordner mit `lastSyncedAt == null` (erster Abgleich) meldet nur Mails mit `receivedAt > discoveredAt` des Ordners. `discoveredAt` ist beim allerersten Listen-Abruf der Abrufzeitpunkt, später der Zeitpunkt des vorherigen Listen-Abrufs.
    - `suspend fun loadOnOpen(path: String)`: lädt einen nicht synchronisierten Ordner (Trash/Junk/Drafts oder jenseits der 40) per `syncFolders(listOf(FolderSyncRequest(path, previous, forceFetch = true)))`, ohne Meldungen.
  - `EmailRepository` neu: `fun observeFolders(): Flow<List<MailFolderEntity>>`, `fun observeServerFolder(path: String, query: String): Flow<List<EmailEntity>>`, `suspend fun openServerFolder(path: String)` (ruft `loadOnOpen`, wenn `!synced`), `suspend fun refreshFolders(force: Boolean)`, `suspend fun setFolderNotify(path: String, value: Boolean)`, `suspend fun setFolderShowInInbox(path: String, value: Boolean)`, `suspend fun findMail(folder: String, uid: Long): EmailEntity?`. `observeInbox()` nutzt `observeInboxWithFolders` mit allen `showInInbox`-Pfaden (als `srv:`-Schlüssel).
  - `refresh()`: nach `syncSent()` `runCatching { folderSync.refreshFolderList(false); folderSync.sync() }`, Fehler nur loggen. `newUnread` geht in die Mitteilungen aus Task 5 (bis dahin: Liste an die bestehende Posteingangs-Logik weiterreichen, die in Task 5 umgebaut wird). `resolveServerFolder` liefert für `srv:`-Schlüssel den Pfad.

- [ ] **Step 1: Tests** (`MailFolderSyncTest`, MockK, `Clock.fixed`):
  - `erster_abgleich_nach_update_bleibt_still_und_setzt_merker`
  - `neue_mail_in_bekanntem_ordner_wird_gemeldet` (auch wenn der Ordner vorher leer war, `lastSyncedAt != null`)
  - `notify_aus_meldet_nicht`
  - `neuer_ordner_meldet_nur_mails_nach_discoveredAt`
  - `uidvalidity_wechsel_laedt_still_neu` (verify `deleteFolder("srv:X")`, keine Meldung)
  - `verschwundener_ordner_wird_samt_mails_entfernt`
  - `archiv_name_ohne_attribut_wird_synchronisiert` (Ordner "Archiv", `archivedCount() == 0`)
  - `noselect_ordner_wird_nicht_angefragt` (verify `syncFolders` ohne diesen Pfad)
  - `fehler_in_einem_ordner_bricht_andere_nicht_ab`
  - `im_webmail_gelesen_landet_in_serverReadKeys`
  - In `EmailRepositoryNotificationTest`: `ordner_sync_fehler_laesst_refresh_erfolgreich` (`syncFolders` wirft, `refresh()` ist `AppResult.Success`).
- [ ] **Step 2:** rot. **Step 3:** umsetzen; `MailFolderSync` per Hilt in `EmailRepositoryImpl` injizieren, Testkonstruktoren anpassen. **Step 4:** grün.
- [ ] **Step 5:** Commit `feat(email): Server-Ordner im Hintergrund synchronisieren`.

### Task 5: Mitteilungen, Push-Center, Deep-Link und Aktionen ordnerfähig

**Files:**
- Modify: `feature/email/data/MailNotificationPlanner.kt`, `feature/email/data/EmailRepository.kt` (Melden und `reconcileMailNotifications`), `core/notifications/NotificationPresenter.kt`, `core/notifications/NotificationActions.kt`, `core/notifications/NotificationActionIntents.kt`, `core/notifications/NotificationActionHandler.kt`, `core/notifications/NotificationDeepLinkController.kt`, `MainActivity.kt`, `core/search/SearchSelectionHolder.kt`, `feature/notifications/NotificationsViewModel.kt`
- Test: `MailNotificationPlannerTest.kt`, `EmailRepositoryNotificationTest.kt`, `NotificationDeepLinkControllerTest.kt`, `NotificationNavTargetTest.kt`, Test zu `NotificationActionIntents` (vorhandenes Muster suchen, sonst neu `NotificationActionIntentsTest.kt`)

**Interfaces:**
- Consumes: `FolderSyncOutcome`, `FolderUid`, `EmailDao.unreadKeys()`, `EmailRepository.findMail` (Task 2, 4).
- Produces:
  - `MailNotice` bekommt `val folder: String = EmailEntity.FOLDER_INBOX` und `val folderLabel: String? = null`.
  - `MailNotificationPlanner`: `fun systemIdFor(folder: String, uid: Long): Int` (INBOX: wie bisher `systemIdFor(uid)`; sonst `ID_BASE - floorMod((folder.hashCode().toLong() * 31 + uid), ID_SPAN)`), `fun refKeyFor(folder: String, uid: Long): String` (INBOX: `email_uid:<uid>`, sonst `email_msg:<folder>:<uid>`), `fun keyFromRefKey(refKey: String?): FolderUid?` (beide Formate; bei `email_msg:` UID hinter dem **letzten** `:`), `fun idsToCancel(activeIds: Set<Int>, keep: Set<FolderUid>): Set<Int>`, `const val MSG_PREFIX = "email_msg:"`. Titel mit Ordner: `"<folderLabel> · <Absender>"`; bei gesperrtem Inhalt `LOCKED_TITLE` unverändert.
  - `MailPost` bekommt `val folder: String`.
  - `NotificationActionSpec.MarkMailsRead(uids: List<Long>, folder: String = EmailEntity.FOLDER_INBOX)`; `NotificationActionPlanner.mailActions(newUnreadUids, mailLockEnabled, folder: String = INBOX)` liefert für Ordner-Mails nur `MarkMailsRead`, kein `ArchiveMail`. `NotificationActionIntents` trägt den Ordner als Extra `hiuni_action_mail_folder`.
  - `NotificationPresenter.present(..., mailUid: Long? = null, mailFolder: String? = null)`, Extra `EXTRA_MAIL_FOLDER = "hiuni_mail_folder"`; `contentIntentData` bleibt je `systemId` eindeutig.
  - `PendingSearchSelection.FolderMail(val folder: String, val uid: Long)`; `NotificationDeepLinkController.signalOpenEmail(mailUid: Long? = null, mailFolder: String? = null)` stagt `InboxMail` für INBOX/null, sonst `FolderMail`; `MainActivity` liest und entfernt beide Extras.
  - `NotificationsViewModel.prepareOpen` stagt je nach `keyFromRefKey` `InboxMail` oder `FolderMail`.
  - `reconcileMailNotifications(serverReadKeys: Set<FolderUid>)`: `keep = dao.unreadKeys().toSet() - serverReadKeys`; Push-Center-Abgleich über beide Präfixe (`email_uid:` und `email_msg:`).

- [ ] **Step 1: Tests**
  - Planner: `ordner_schluessel_mit_doppelpunkt_im_pfad_ist_umkehrbar` (`"srv:INBOX/Uni: SE"`, uid 42), `inbox_ids_und_schluessel_bleiben_wie_bisher`, `ordner_titel_nennt_ordner`, `ordner_mail_hat_nur_als_gelesen`, `idsToCancel_ueber_ordner`.
  - Repository: `neue_ordner_mail_meldet_mit_ordner_und_schluessel` (verify `present(... refKey = "email_msg:srv:Uni/SE:5", mailFolder = "srv:Uni/SE")`), `lesen_einer_ordner_mail_raeumt_mitteilung_und_push_center_ab`, `hoechstens_acht_meldungen_ueber_alle_ordner`.
  - Deep-Link: `ordner_mail_stagt_FolderMail`, `inbox_mail_stagt_weiter_InboxMail`.
  - Aktionen: Intent-Rundreise mit Ordner, Handler markiert über `findMail(folder, uid)`.
- [ ] **Step 2:** rot. **Step 3:** umsetzen. **Step 4:** alle Unit-Tests grün.
- [ ] **Step 5:** Commit `feat(notifications): Mail-Mitteilungen für Server-Ordner`.

### Task 6: ViewModel: Ordner wählen, einstellen, öffnen

**Files:**
- Modify: `feature/email/EmailViewModel.kt`, `feature/email/EmailUiState.kt`
- Test: `app/src/test/java/de/transio/hiuni/feature/email/EmailViewModelFoldersTest.kt`, `EmailViewModelSearchSelectionTest.kt`

**Interfaces:**
- Consumes: `EmailRepository`-Funktionen aus Task 4, `PendingSearchSelection.FolderMail` aus Task 5, `FolderNode`-Felder über `MailFolderEntity`.
- Produces:
  - `EmailUiState`: `val serverFolder: MailFolderEntity? = null` (gesetzt = Ordner-Ansicht, `folder` bleibt dann `INBOX`-unabhängig ignoriert), `val folders: List<MailFolderEntity> = emptyList()`, `val folderUnreadBadge: Int = 0` (Summe `unreadCount` über `notify`-Ordner), `val isFolderSheetOpen: Boolean = false`.
  - `EmailViewModel`: `fun openFolderSheet()`, `fun closeFolderSheet()`, `fun selectServerFolder(path: String)` (schließt das Sheet, ruft `repository.openServerFolder(path)`, Liste aus `observeServerFolder(path, query)`), `fun selectFolder(folder: EmailFolder)` setzt `serverFolder = null`, `fun setFolderNotify(path, value)`, `fun setFolderShowInInbox(path, value)`, `fun refreshFolders()` (Pull-to-Refresh im Sheet, `force = true`). Pull-to-Refresh in einer Ordner-Ansicht ruft `refresh(force = true)`.
  - `FolderMail` wird wie `InboxMail` über `openAfterUnlock` geöffnet: `repository.findMail(folder, uid)`, Ordner-Ansicht auf `pathFromStorageKey(folder)` setzen; fehlt sie, Hinweis `"Diese Mail liegt nicht mehr in diesem Ordner"`.
  - Archiv-Wischgeste: `EmailUiState.canArchive(email: EmailEntity): Boolean = email.folder == EmailEntity.FOLDER_INBOX`.
  - Spotlight-Treffer (`PendingSearchSelection.Email`) mit `srv:`-Ordner öffnen die Mail in der passenden Ordner-Ansicht statt im Posteingang.
  - Lesen, Stern und Löschen von Ordner-Mails laufen über die bestehenden Repository-Funktionen; `resolveServerFolder` (Task 4) liefert den Server-Pfad, die Flag-Warteschlange braucht keine Änderung, solange sie den Speicherwert `folder` mitführt (prüfen, sonst ergänzen).

- [ ] **Step 1: Tests:** `spotlight_treffer_aus_ordner_oeffnet_ordner_ansicht`, `ordner_waehlen_zeigt_ordner_mails`, `zurueck_zu_posteingang_hebt_ordner_auf`, `badge_zaehlt_nur_benachrichtigende_ordner`, `FolderMail_oeffnet_mail_im_ordner_nach_entsperren`, `FolderMail_fehlt_zeigt_hinweis`, `archivieren_nur_fuer_inbox_mails`.
- [ ] **Step 2:** rot. **Step 3:** umsetzen. **Step 4:** grün.
- [ ] **Step 5:** Commit `feat(email): Ordner im Mail-ViewModel`.

### Task 7: Oberfläche: Pille "Ordner", Ordnerliste, Etikett

**Files:**
- Create: `app/src/main/java/de/transio/hiuni/feature/email/ui/MailFolderSheet.kt`
- Modify: `feature/email/ui/EmailScreen.kt`, `docs/FEATURES.md`

**Interfaces:**
- Consumes: `EmailUiState` und `EmailViewModel` aus Task 6.

- [ ] **Step 1:** In `EmailHeader` nach "Markiert" eine `FolderPill` "Ordner" bzw. "Ordner N" (`folderUnreadBadge > 0`), aktiv wenn `serverFolder != null`; Tipp `openFolderSheet()`. Kopfzeile zeigt bei `serverFolder` dessen `displayName` statt "Posteingang"; Kategorie-Chips nur bei `folder == INBOX && serverFolder == null`.
- [ ] **Step 2:** `MailFolderSheet` (ModalBottomSheet): Zeilen nach `sortIndex`, Einrückung `depth * 16.dp`, Ungelesen-Zahl rechts, Glocke (`Icons.Outlined.Notifications` / `NotificationsOff`) schaltet `notify`, Zeilen-Menü (drei Punkte) mit Häkchen-Eintrag "Im Posteingang zeigen"; nicht `selectable` = nur Überschrift ohne Glocke; Pull-to-Refresh ruft `refreshFolders()`; leer: "Keine weiteren Ordner auf dem Server."
- [ ] **Step 3:** In der Listenzeile bei `email.folder` mit `srv:`-Präfix ein kleines Etikett mit dem Ordnernamen (letzter Pfadteil), nur in der Posteingangs-Ansicht. Archiv-Wischgeste über `canArchive`.
- [ ] **Step 4:** `docs/FEATURES.md` im Abschnitt "Mail": Zeile "Server-Ordner" mit Kurzbeschreibung (Sync, Schalter, Mitteilungen).
- [ ] **Step 5:** `./gradlew :app:testDebugUnitTest -q` und `./gradlew :app:assembleDebug -q` grün.
- [ ] **Step 6:** Commit `feat(email): Ordnerliste und Ordner-Ansicht in der Mail-App`.
