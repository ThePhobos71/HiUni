package de.transio.hiuni.feature.email.data

import android.content.Context
import androidx.core.content.FileProvider
import androidx.sqlite.db.SimpleSQLiteQuery
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.common.runCatchingApp
import de.transio.hiuni.core.datastore.SettingsDataStore
import de.transio.hiuni.core.notifications.data.NotificationKind
import de.transio.hiuni.core.notifications.data.NotificationLogRepository
import de.transio.hiuni.core.notifications.NotificationPresenter
import de.transio.hiuni.di.ApplicationScope
import de.transio.hiuni.di.IoDispatcher
import de.transio.hiuni.feature.email.EmailFolder
import de.transio.hiuni.feature.email.data.folders.FolderSyncOutcome
import de.transio.hiuni.feature.email.data.folders.MailFolderDao
import de.transio.hiuni.feature.email.data.folders.MailFolderEntity
import de.transio.hiuni.feature.email.data.folders.MailFolderRules
import de.transio.hiuni.feature.email.data.folders.MailFolderSync
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class EmailBodyResult(
    val plain: String?,
    val html: String?,
    val attachments: List<EmailAttachment>
)

/** Header vom Server als neue Zeile unter dem lokalen Ordner-Schlüssel [folder]. */
internal fun ImapHeaders.toEntity(folder: String): EmailEntity = EmailEntity(
    rowId = 0L,
    uid = uid,
    folder = folder,
    fromAddress = fromAddress,
    fromName = fromName,
    subject = subject,
    snippet = snippet,
    bodyPlain = null,
    bodyHtml = null,
    attachmentsJson = null,
    toAddresses = toAddresses.takeIf { it.isNotEmpty() }?.joinToString(", "),
    ccAddresses = ccAddresses.takeIf { it.isNotEmpty() }?.joinToString(", "),
    bccAddresses = bccAddresses.takeIf { it.isNotEmpty() }?.joinToString(", "),
    hasAttachments = hasAttachments,
    hasCalendarInvite = hasCalendarInvite,
    receivedAt = receivedAt,
    isRead = isRead,
    isStarred = isStarred,
    messageId = messageId,
    referencesHeader = referencesHeader
)

/** Eintrag im Compose-Autocomplete: bekannte Adresse mit optionalem Anzeige-Namen. */
data class EmailContact(val address: String, val name: String?)

interface EmailRepository {
    fun observeInbox(): Flow<List<EmailEntity>>
    fun observeSent(): Flow<List<EmailEntity>>
    fun observeArchived(): Flow<List<EmailEntity>>
    fun observeStarred(): Flow<List<EmailEntity>>
    /**
     * Volltext-Suche scoped auf den jeweiligen Folder (Markiert: isStarred=1 statt
     * folder-Filter). Bei leerem/blank Query delegiert die Funktion an
     * `observeInbox/observeSent/observeStarred` — die UI muss nicht selbst switchen.
     */
    fun observeSearch(folder: EmailFolder, query: String): Flow<List<EmailEntity>>
    /** Alle bekannten Kontakte aus From/To/Cc der letzten 500 Mails — dedupliziert. */
    fun observeKnownContacts(): Flow<List<EmailContact>>
    suspend fun loadBody(rowId: Long): EmailBodyResult?
    suspend fun loadIcsInvite(email: EmailEntity, attachment: EmailAttachment): IcsInvite?

    /**
     * Setzt gelesen/ungelesen sofort lokal und danach im Hintergrund `\Seen` auf dem
     * IMAP-Server. Scheitert der Server, wird beim nächsten erfolgreichen [refresh]
     * erneut versucht ([PendingMailFlagStore]). Gleiches gilt für [toggleStar] (`\Flagged`).
     */
    suspend fun markRead(rowId: Long, read: Boolean = true)

    /**
     * Mail im lokalen Posteingang per IMAP-UID, oder `null`, wenn sie dort nicht
     * (mehr) liegt. Stabiler Schlüssel für die Aktionen der „Neue E-Mail"-Notification:
     * die UID steht schon beim Sync fest, die rowId erst nach dem Insert.
     */
    suspend fun findInboxMail(uid: Long): EmailEntity?
    suspend fun toggleStar(email: EmailEntity)
    suspend fun downloadAttachment(email: EmailEntity, attachment: EmailAttachment): File
    suspend fun shareableUri(file: File): android.net.Uri
    suspend fun refresh(force: Boolean = false): AppResult<Unit>
    suspend fun sendMail(
        to: List<String>,
        cc: List<String> = emptyList(),
        bcc: List<String> = emptyList(),
        subject: String,
        body: String,
        /**
         * RFC 5322 Message-ID der Mail, auf die geantwortet wird (inkl. spitzer Klammern).
         * Default null → kein Reply-Header. Bei Forward bewusst NICHT setzen, sonst
         * landet die weitergeleitete Mail im Original-Thread.
         */
        inReplyTo: String? = null,
        /**
         * RFC 5322 References-Header: Whitespace-separierte Message-ID-Liste, üblicherweise
         * `originalReferences + " " + originalMessageId`. Damit kann Mail-Client
         * server-seitig den Thread korrekt aufbauen.
         */
        references: String? = null
    ): AppResult<Unit>

    /**
     * Löscht die Mail hart: erst Server (`\Deleted` + EXPUNGE), dann lokal. Wenn der
     * Server-Call scheitert, bleibt die lokale Zeile bewusst stehen — sonst würde der
     * nächste Sync sie eh wiederherstellen.
     */
    suspend fun deleteEmail(email: EmailEntity): AppResult<Unit>

    /**
     * Verschiebt die Mail in den Archive-Folder. Wenn der Server keinen Archive-Folder
     * hat (Discovery returnt null), liefert die Funktion `AppResult.Failure` — die UI
     * zeigt dann eine Snackbar wie "Kein Archiv-Ordner auf Server".
     */
    suspend fun archiveEmail(email: EmailEntity): AppResult<Unit>

    /** Alle Server-Ordner (ohne Posteingang, Gesendet, Archiv) in Baum-Reihenfolge. */
    fun observeFolders(): Flow<List<MailFolderEntity>>

    /** Mails eines Server-Ordners [path], bei nicht leerer [query] gefiltert wie [observeSearch]. */
    fun observeServerFolder(path: String, query: String): Flow<List<EmailEntity>>

    /**
     * Beim Öffnen eines Ordners: läuft er nicht im Hintergrund-Sync mit (Papierkorb, Spam,
     * Entwürfe oder jenseits der 40) oder wurde er noch nie abgeglichen, werden seine Mails
     * jetzt geladen. Wirft bei Fehlern.
     */
    suspend fun openServerFolder(path: String)

    /** Ordnerliste vom Server holen, höchstens alle 6 Stunden oder sofort bei [force]. */
    suspend fun refreshFolders(force: Boolean)

    suspend fun setFolderNotify(path: String, value: Boolean)
    suspend fun setFolderShowInInbox(path: String, value: Boolean)

    /** Mail per lokalem Ordner-Schlüssel (`INBOX`, `srv:<Pfad>`, ...) und UID. */
    suspend fun findMail(folder: String, uid: Long): EmailEntity?
}

@Singleton
class EmailRepositoryImpl @Inject constructor(
    private val dao: EmailDao,
    private val imap: ImapClient,
    private val smtp: SmtpClient,
    private val settings: SettingsDataStore,
    private val presenter: NotificationPresenter,
    private val notificationLog: NotificationLogRepository,
    private val flagStore: PendingMailFlagStore,
    private val folderDao: MailFolderDao,
    private val folderSync: MailFolderSync,
    @ApplicationContext private val context: Context,
    @IoDispatcher private val io: CoroutineDispatcher,
    @ApplicationScope private val appScope: CoroutineScope
) : EmailRepository {

    private companion object {
        const val THROTTLE_MS = 5L * 60 * 1000 // 5 Minuten
        const val ATTACHMENT_DIR = "email_attachments"
        const val FILE_PROVIDER_AUTHORITY_SUFFIX = ".provider"
        const val PREFETCH_LIMIT = 20
        const val SENT_FETCH_LIMIT = 100

        const val SUMMARY_TITLE = "Neue E-Mails"
        const val SUMMARY_TEXT = "Zum Posteingang tippen"
    }

    /**
     * In-Memory-Cache des Server-spezifischen Sent-Folder-Namens (z.B. "Sent",
     * "Gesendet", "INBOX.Sent"). Wir resolven einmal pro Process-Lifetime —
     * bei Auth-Change wird der Process eh recreated, ein expliziter Invalidate
     * ist also nicht nötig.
     */
    @Volatile private var sentServerFolder: String? = null

    /**
     * In-Memory-Cache des Server-spezifischen Archive-Folder-Namens. Im Gegensatz
     * zu Sent kann das Archive-Discovery legitim `null` ergeben (Server hat keinen
     * Archive-Folder konfiguriert) — der Cache merkt sich diesen Zustand NICHT,
     * damit wir bei erneutem Versuch (z.B. nach Mailbox-Konfiguration im Webmail)
     * wieder neu fragen können. Erfolgreiche Discovery wird gecached.
     */
    @Volatile private var archiveServerFolder: String? = null

    /**
     * Serialisiert das Abarbeiten der Flag-Warteschlange: schnelle Wechsel
     * (gelesen, ungelesen, gelesen) dürfen sich auf dem Server nicht überholen.
     */
    private val flagSyncMutex = Mutex()

    private suspend fun resolveServerFolder(logicalFolder: String): String = when (logicalFolder) {
        EmailEntity.FOLDER_INBOX -> "INBOX"
        // Nur ein echter Fund wird gemerkt: ein kurzer Fehler bei der Suche soll nicht
        // für den ganzen Prozess auf "Sent" festnageln.
        EmailEntity.FOLDER_SENT -> sentServerFolder
            ?: imap.discoverSentFolder()?.also { sentServerFolder = it }
            ?: "Sent"
        EmailEntity.FOLDER_ARCHIVE -> archiveServerFolder ?: run {
            val resolved = imap.discoverArchiveFolder()
                ?: error("Kein Archive-Folder auf Server verfügbar")
            archiveServerFolder = resolved
            resolved
        }
        // Server-Ordner liegen lokal unter `srv:<Pfad>`, auf dem Server unter `<Pfad>`.
        else -> MailFolderRules.pathFromStorageKey(logicalFolder) ?: logicalFolder
    }

    /**
     * Resolver speziell fürs Archivieren: returnt den Server-Folder-Namen oder `null`,
     * wenn der Server kein Archive bietet. Im Erfolgsfall wird der Name gecached.
     * Anders als [resolveServerFolder] wirft das hier NICHT, weil archiveEmail() den
     * Failure-Fall sauber als `AppResult.Failure` propagieren muss.
     */
    private suspend fun resolveArchiveServerFolder(): String? {
        archiveServerFolder?.let { return it }
        val discovered = imap.discoverArchiveFolder() ?: return null
        archiveServerFolder = discovered
        return discovered
    }

    /** Posteingang plus die Mails aller Ordner mit "Im Posteingang zeigen". */
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeInbox(): Flow<List<EmailEntity>> =
        folderDao.observeAll()
            .map { folders -> folders.filter { it.showInInbox }.map { MailFolderRules.storageKey(it.path) } }
            .distinctUntilChanged()
            .flatMapLatest { keys -> dao.observeInboxWithFolders(keys) }
            .repairedText()

    override fun observeSent(): Flow<List<EmailEntity>> =
        dao.observeFolder(EmailEntity.FOLDER_SENT).repairedText()

    override fun observeArchived(): Flow<List<EmailEntity>> =
        dao.observeFolder(EmailEntity.FOLDER_ARCHIVE).repairedText()

    override fun observeStarred(): Flow<List<EmailEntity>> = dao.observeStarred().repairedText()

    /**
     * Vor dem Charset-Fix gespeicherte Vorschautexte können C1-Zeichen statt € oder
     * Halbgeviertstrich enthalten (siehe [MailTextDecoder.repairC1]). Der Sync fügt
     * nur neue Mails ein, alte Zeilen werden deshalb beim Lesen repariert. Saubere
     * Zeilen bleiben dieselbe Instanz.
     */
    private fun Flow<List<EmailEntity>>.repairedText(): Flow<List<EmailEntity>> = map { list ->
        list.map { email ->
            val snippet = MailTextDecoder.repairC1(email.snippet)!!
            if (snippet === email.snippet) email else email.copy(snippet = snippet)
        }
    }

    override fun observeSearch(folder: EmailFolder, query: String): Flow<List<EmailEntity>> {
        val tokens = searchTokens(query)
        if (tokens.isEmpty()) {
            return when (folder) {
                EmailFolder.INBOX -> observeInbox()
                EmailFolder.SENT -> observeSent()
                EmailFolder.ARCHIVE -> observeArchived()
                EmailFolder.STARRED -> observeStarred()
            }
        }
        val args = mutableListOf<Any>()
        val scopeClause = when (folder) {
            EmailFolder.INBOX -> { args.add(EmailEntity.FOLDER_INBOX); "folder = ?" }
            EmailFolder.SENT -> { args.add(EmailEntity.FOLDER_SENT); "folder = ?" }
            EmailFolder.ARCHIVE -> { args.add(EmailEntity.FOLDER_ARCHIVE); "folder = ?" }
            EmailFolder.STARRED -> "isStarred = 1"
        }
        return searchIn(scopeClause, args, tokens)
    }

    override fun observeServerFolder(path: String, query: String): Flow<List<EmailEntity>> {
        val key = MailFolderRules.storageKey(path)
        val tokens = searchTokens(query)
        if (tokens.isEmpty()) return dao.observeFolder(key).repairedText()
        return searchIn("folder = ?", mutableListOf(key), tokens)
    }

    private fun searchTokens(query: String): List<String> =
        query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }

    private fun searchIn(scopeClause: String, args: MutableList<Any>, tokens: List<String>): Flow<List<EmailEntity>> {
        // Wir nutzen `@RawQuery` + `SimpleSQLiteQuery`, weil die Anzahl der Tokens zur
        // Compile-Zeit unbekannt ist. SQL-Struktur ist statisch (LIKE-Klauseln werden
        // programmatisch zusammengesetzt), Tokenwerte fließen ausschließlich als
        // gebundene `?`-Args — damit ist SQL-Injection ausgeschlossen.
        val tokenClauses = tokens.joinToString(separator = " AND ") { token ->
            val pattern = "%$token%"
            // 4 Spalten → 4× das gleiche Pattern als Arg
            repeat(4) { args.add(pattern) }
            "(subject LIKE ? COLLATE NOCASE " +
                "OR fromName LIKE ? COLLATE NOCASE " +
                "OR fromAddress LIKE ? COLLATE NOCASE " +
                "OR bodyPlain LIKE ? COLLATE NOCASE)"
        }
        val sql = "SELECT * FROM emails WHERE $scopeClause AND isHiddenLocally = 0 " +
            "AND $tokenClauses ORDER BY receivedAt DESC LIMIT 200"
        return dao.searchRaw(SimpleSQLiteQuery(sql, args.toTypedArray())).repairedText()
    }

    override fun observeKnownContacts(): Flow<List<EmailContact>> =
        dao.observeKnownAddressRows().map { rows ->
            // Reihenfolge: jüngste Mail zuerst (vom Query) → erste Bekanntschaft mit
            // einer Adresse bleibt durch distinctBy erhalten. Der erste Treffer hat
            // i.d.R. auch den freundlichsten From-Namen.
            buildList {
                rows.forEach { row ->
                    add(EmailContact(row.fromAddress, row.fromName))
                    row.toAddresses?.let { joined ->
                        joined.splitAddressesForAutocomplete().forEach { addr ->
                            add(EmailContact(addr, null))
                        }
                    }
                    row.ccAddresses?.let { joined ->
                        joined.splitAddressesForAutocomplete().forEach { addr ->
                            add(EmailContact(addr, null))
                        }
                    }
                }
            }
                .asSequence()
                .map { it.copy(address = it.address.trim()) }
                .filter { it.address.contains('@') && it.address.length > 3 }
                .distinctBy { it.address.lowercase() }
                .toList()
        }

    /** Splits "Max <max@x>, max2@x" → ["max@x", "max2@x"]. Display-Name-Brackets werden gestrippt. */
    private fun String.splitAddressesForAutocomplete(): List<String> =
        this.split(',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { raw ->
                val angleStart = raw.indexOf('<')
                val angleEnd = raw.indexOf('>')
                if (angleStart >= 0 && angleEnd > angleStart) {
                    raw.substring(angleStart + 1, angleEnd).trim()
                } else raw
            }

    override suspend fun loadBody(rowId: Long): EmailBodyResult? {
        val entity = dao.findByRowId(rowId) ?: return null
        if (!entity.bodyPlain.isNullOrBlank() || !entity.bodyHtml.isNullOrBlank()) {
            // Vor dem Charset-Fix gecachte Bodies können C1-Zeichen statt € oder
            // Halbgeviertstrich enthalten; beim Lesen reparieren statt neu zu laden.
            return EmailBodyResult(
                plain = MailTextDecoder.repairC1(entity.bodyPlain),
                html = MailTextDecoder.repairC1(entity.bodyHtml),
                attachments = EmailAttachments.decode(entity.attachmentsJson)
            )
        }
        // WICHTIG: Sent-Mails leben nicht in INBOX. Server-Folder resolven, sonst
        // schlägt fetchBody mit "Mail nicht gefunden" fehl.
        val serverFolder = resolveServerFolder(entity.folder)
        val body = imap.fetchBody(entity.uid, folderName = serverFolder)
        val attachmentsJson = EmailAttachments.encode(body.attachments)
        dao.setBody(rowId, body.plain, body.html, attachmentsJson)
        return EmailBodyResult(plain = body.plain, html = body.html, attachments = body.attachments)
    }

    override suspend fun markRead(rowId: Long, read: Boolean) {
        val email = dao.findByRowId(rowId)
        dao.setRead(rowId, read)
        if (email != null) syncFlagToServer(email, MailFlag.SEEN, read)
        if (read) reconcileMailNotifications()
    }

    /**
     * Räumt „Neue E-Mail"-Mitteilungen ab: stehen bleiben nur Meldungen für Mails,
     * die lokal ungelesen im Posteingang oder in einem Server-Ordner liegen und die der
     * Server beim letzten Abgleich nicht als gelesen gemeldet hat ([serverReadKeys]).
     * Fällt die letzte Einzelmeldung weg, geht auch die Zusammenfassung. Die passenden
     * Einträge im Push-Center (beide Schlüssel-Formate) werden als gelesen markiert,
     * sonst blieben sie dort hervorgehoben, obwohl die Mail längst gelesen ist. Wirft nie.
     */
    private suspend fun reconcileMailNotifications(serverReadKeys: Set<FolderUid> = emptySet()) {
        val keep = runCatching {
            dao.unreadKeys().toSet() - serverReadKeys
        }.getOrElse {
            Timber.w(it, "Ungelesene Mails ließen sich nicht lesen")
            return
        }
        runCatching {
            val active = presenter.activeNotificationIds()
            if (active.any { MailNotificationPlanner.isMailId(it) || it == MailNotificationPlanner.SUMMARY_ID }) {
                MailNotificationPlanner.idsToCancel(active, keep).forEach(presenter::dismiss)
            }
        }.onFailure { Timber.w(it, "Mail-Mitteilungen ließen sich nicht abräumen") }
        runCatching {
            // Erst die Einträge, dann die ungelesenen Mails frisch lesen: ein paralleler
            // Sync legt die Mail-Zeile an, bevor er ihren Eintrag loggt. Jeder hier
            // gefundene Eintrag hat seine Mail also schon in der zweiten Abfrage, eine
            // gerade eingetroffene Mail wird nicht fälschlich als gelesen markiert.
            val entries = notificationLog.unreadWithRefPrefix(MailNotificationPlanner.REF_PREFIX) +
                notificationLog.unreadWithRefPrefix(MailNotificationPlanner.MSG_PREFIX)
            if (entries.isEmpty()) return@runCatching
            val stillUnread = dao.unreadKeys().toSet() - serverReadKeys
            val ids = entries.filter { entry ->
                val key = MailNotificationPlanner.keyFromRefKey(entry.refKey)
                key != null && key !in stillUnread
            }.map { it.id }
            if (ids.isNotEmpty()) notificationLog.markRead(ids)
        }.onFailure { Timber.w(it, "Mail-Einträge im Push-Center ließen sich nicht abgleichen") }
    }

    override suspend fun findInboxMail(uid: Long): EmailEntity? =
        dao.findByUid(EmailEntity.FOLDER_INBOX, uid)

    override suspend fun findMail(folder: String, uid: Long): EmailEntity? = dao.findByUid(folder, uid)

    override fun observeFolders(): Flow<List<MailFolderEntity>> = folderDao.observeAll()

    override suspend fun openServerFolder(path: String) {
        if (folderSync.needsLoadOnOpen(path)) folderSync.loadOnOpen(path)
    }

    /**
     * Ein Archiv ohne `\Archive`-Attribut gilt erst als Archiv, wenn die App schon einmal
     * archiviert hat. Steht es noch als normaler Server-Ordner in der Liste, würde der
     * nächste Ordner-Sync die gerade archivierte Mail dort als neu melden. Deshalb die
     * Liste sofort neu holen, Best-Effort: ein Fehler lässt das Archivieren gelingen.
     */
    private suspend fun refreshFolderListIfArchiveIsServerFolder(archive: String) {
        try {
            val listed = folderDao.all().any { it.path.equals(archive, ignoreCase = true) }
            if (listed) folderSync.refreshFolderList(force = true)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.w(t, "Ordnerliste nach dem Archivieren nicht abrufbar")
        }
    }

    override suspend fun refreshFolders(force: Boolean) {
        folderSync.refreshFolderList(force)
        // Ein erzwungener Abruf kann Ordner samt Mails entfernen: deren Mitteilungen und
        // Push-Center-Einträge sollen nicht bis zum nächsten refresh() stehen bleiben.
        if (force) reconcileMailNotifications()
    }

    override suspend fun setFolderNotify(path: String, value: Boolean) = folderDao.setNotify(path, value)

    override suspend fun setFolderShowInInbox(path: String, value: Boolean) = folderDao.setShowInInbox(path, value)

    override suspend fun toggleStar(email: EmailEntity) {
        val starred = !email.isStarred
        dao.setStarred(email.rowId, starred)
        syncFlagToServer(email, MailFlag.FLAGGED, starred)
    }

    /**
     * Bringt eine lokale Flag-Änderung auf den IMAP-Server. Room ist zu diesem Zeitpunkt
     * schon aktualisiert (optimistisch, die UI reagiert sofort). Die Änderung wird zuerst
     * persistent eingereiht und erst nach Server-Bestätigung wieder entfernt: so geht sie
     * weder bei Offline/Serverfehler noch bei einem Prozess-Ende mitten im Aufruf
     * verloren und wird beim nächsten erfolgreichen [refresh] nachgereicht.
     *
     * Der Server-Aufruf läuft im App-Scope, damit Öffnen einer Mail (Body-Laden) und
     * Notification-Aktionen nicht auf eine zusätzliche IMAP-Verbindung warten.
     */
    private suspend fun syncFlagToServer(email: EmailEntity, flag: MailFlag, value: Boolean) {
        if (email.folder == EmailEntity.FOLDER_ARCHIVE) {
            // Archivierte Zeilen tragen noch die INBOX-UID; im Archiv-Ordner hat die Mail
            // nach dem MOVE eine neue UID. Die alte könnte dort eine fremde Mail treffen.
            Timber.i("Flag $flag für archivierte Mail uid=${email.uid} nur lokal gesetzt")
            return
        }
        runCatching { flagStore.enqueue(PendingMailFlag(flag, email.folder, email.uid, value)) }
            .onFailure { Timber.w(it, "Flag-Änderung konnte nicht eingereiht werden") }
        appScope.launch { flushPendingFlags() }
    }

    /**
     * Schickt alle offenen Flag-Änderungen an den Server. Bestätigte und nicht mehr
     * zustellbare (Mail auf dem Server weg) fliegen raus, alles andere bleibt für den
     * nächsten Versuch liegen. Wirft nie.
     */
    private suspend fun flushPendingFlags() = flagSyncMutex.withLock {
        val pending = runCatching { flagStore.pending() }
            .onFailure { Timber.w(it, "Flag-Warteschlange nicht lesbar") }
            .getOrNull().orEmpty()
        for (change in pending) {
            val delivered = try {
                val serverFolder = resolveServerFolder(change.folder)
                if (!imap.setFlag(change.uid, change.flag, change.value, folderName = serverFolder)) {
                    Timber.i("Flag-Änderung verworfen, Mail nicht mehr auf dem Server: $change")
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.w(t, "Flag-Änderung bleibt in der Warteschlange: $change")
                false
            }
            if (delivered) {
                runCatching { flagStore.remove(change) }
                    .onFailure { Timber.w(it, "Flag-Änderung konnte nicht ausgetragen werden") }
            }
        }
    }

    override suspend fun loadIcsInvite(email: EmailEntity, attachment: EmailAttachment): IcsInvite? = withContext(io) {
        if (!attachment.mimeType.contains("calendar", ignoreCase = true) &&
            !attachment.filename.endsWith(".ics", ignoreCase = true)
        ) {
            Timber.d("loadIcsInvite skipped — attachment ${attachment.filename} mime=${attachment.mimeType}")
            return@withContext null
        }
        Timber.i("loadIcsInvite downloading uid=${email.uid} part=${attachment.partIndex} ${attachment.filename}")
        val serverFolder = resolveServerFolder(email.folder)
        val bytes = imap.downloadAttachment(email.uid, attachment.partIndex, folderName = serverFolder)
        val text = bytes.toString(Charsets.UTF_8)
        val invite = IcsParser.parse(text)
        Timber.i("loadIcsInvite parsed: $invite")
        invite
    }

    override suspend fun downloadAttachment(email: EmailEntity, attachment: EmailAttachment): File = withContext(io) {
        val serverFolder = resolveServerFolder(email.folder)
        val bytes = imap.downloadAttachment(email.uid, attachment.partIndex, folderName = serverFolder)
        val dir = File(context.cacheDir, ATTACHMENT_DIR).apply { mkdirs() }
        val safeName = attachment.filename
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "attachment_${email.uid}_${attachment.partIndex}" }
        val target = File(dir, "${email.uid}-${attachment.partIndex}-$safeName")
        target.writeBytes(bytes)
        target
    }

    override suspend fun shareableUri(file: File): android.net.Uri =
        FileProvider.getUriForFile(
            context,
            context.packageName + FILE_PROVIDER_AUTHORITY_SUFFIX,
            file
        )

    override suspend fun refresh(force: Boolean): AppResult<Unit> = runCatchingApp {
        if (!force) {
            val lastSync = settings.lastEmailSyncEpoch.first()
            val age = System.currentTimeMillis() - lastSync
            if (lastSync > 0 && age < THROTTLE_MS) return@runCatchingApp
        }
        val headers = imap.fetchHeaders()
        // Server ist erreichbar: offene Gelesen-/Stern-Änderungen nachreichen. Bestehende
        // Zeilen werden unten nicht neu eingefügt, der lokale Zustand gewinnt also auch
        // dann, wenn der Server die Mail noch als ungelesen meldet.
        flushPendingFlags()
        val existingByUid = dao.knownUids(EmailEntity.FOLDER_INBOX).toSet()
        val mapped = headers.map { h -> h.toEntity(EmailEntity.FOLDER_INBOX) }
        val toInsert = mapped.filter { it.uid !in existingByUid }
        if (toInsert.isNotEmpty()) dao.upsert(toInsert)
        val serverUids = mapped.map { it.uid }
        if (serverUids.isNotEmpty()) dao.pruneNotIn(EmailEntity.FOLDER_INBOX, serverUids)
        // Sent-Folder sync — Best-Effort: Failure hier soll den Inbox-Sync nicht
        // entwerten (Inbox-Headers/Prune sind oben schon committed).
        runCatching { syncSent() }.onFailure { Timber.w(it, "Sent-Sync fehlgeschlagen") }
        val folderOutcome = syncServerFolders()
        settings.setLastEmailSyncEpoch(System.currentTimeMillis())

        // Mitteilungen für inzwischen gelesene, verschwundene oder auf dem Server (z.B.
        // im Webmail) gelesene Mails abräumen. Der lokale Gelesen-Status bleibt dabei
        // unangetastet, siehe oben. Läuft VOR dem Posten neuer Meldungen: das System
        // listet frisch gepostete Mitteilungen nicht sofort als aktiv, eine gerade
        // gepostete Zusammenfassung sähe sonst kinderlos aus und würde entfernt.
        val serverReadKeys = mapped.filter { it.isRead && it.uid in existingByUid }
            .mapTo(HashSet()) { FolderUid(EmailEntity.FOLDER_INBOX, it.uid) }
        folderOutcome?.let { serverReadKeys += it.serverReadKeys }
        reconcileMailNotifications(serverReadKeys)

        // Benachrichtigung nur ab dem zweiten Sync: der initiale Inbox-Pull nach
        // Install/Login ist kein "Neue Mail ist da"-Ereignis. Außerdem nur ungelesene
        // zählen: gelesene Server-Status (z.B. parallel im Webmail markiert) sollten
        // den User nicht benachrichtigen.
        //
        // Je Mail eine eigene Mitteilung mit stabiler ID aus der UID (siehe
        // MailNotificationPlanner), gebündelt unter einer Zusammenfassung. Ein Tipp
        // öffnet genau diese Mail. Doppelte gibt es nicht: gemeldet wird nur, was
        // gerade neu in die Datenbank kam. Der Presenter loggt zusätzlich ins Center
        // und respektiert die Kategorie „Mails" in den Einstellungen.
        // Rundmails bleiben auf Wunsch still (Einstellung, Standard an): sie landen im
        // Posteingang, lösen aber keine Mitteilung aus.
        //
        // Neue Mails aus Server-Ordnern mit Mitteilungen kommen dazu. Ob sie gemeldet
        // werden dürfen (auch beim ersten Abgleich), hat MailFolderSync schon
        // entschieden; die Rundmail-Regel gilt für sie genauso. Die Obergrenze von
        // MAX_INDIVIDUAL Einzelmeldungen gilt über alle Ordner zusammen.
        val muteRundmail = runCatching { settings.mailMuteRundmail.first() }.getOrDefault(true)
        val notifies = { mail: EmailEntity ->
            !mail.isRead && !(muteRundmail && MailCategorizer.categorize(mail) == MailCategory.RUNDMAIL)
        }
        val freshUnread = if (existingByUid.isNotEmpty()) toInsert.filter(notifies) else emptyList()
        val freshInFolders = folderOutcome?.newUnread.orEmpty().filter(notifies)
        if (freshUnread.isNotEmpty() || freshInFolders.isNotEmpty()) {
            // Aktions-Buttons nur ohne Mail-Sperre, siehe NotificationActionPlanner.mailActions.
            // Lässt sich die Einstellung nicht lesen, gilt die Sperre als aktiv.
            val mailLockEnabled = runCatching { settings.mailRequiresBiometric.first() }.getOrDefault(true)
            val showContent = runCatching { settings.mailNotificationShowContent.first() }.getOrDefault(false)
            val labels = folderLabels(freshInFolders)
            val notices = freshUnread.map { MailNotice(it.uid, it.fromName, it.fromAddress, it.subject, it.receivedAt) } +
                freshInFolders.map {
                    MailNotice(
                        it.uid, it.fromName, it.fromAddress, it.subject, it.receivedAt,
                        folder = it.folder,
                        folderLabel = labels[it.folder] ?: MailFolderRules.pathFromStorageKey(it.folder)
                    )
                }
            val posts = MailNotificationPlanner.posts(notices, mailLockEnabled, showContent)
            runCatching {
                for (post in posts) {
                    presenter.present(
                        kind = NotificationKind.MAIL,
                        title = post.title,
                        body = post.body,
                        refKey = post.refKey,
                        systemId = post.systemId,
                        actions = post.actions,
                        group = MailNotificationPlanner.GROUP_KEY,
                        mailUid = post.uid,
                        // Posteingang ohne Ordner-Angabe, wie vor den Server-Ordnern.
                        mailFolder = post.folder.takeIf { it != EmailEntity.FOLDER_INBOX }
                    )
                }
                presenter.presentGroupSummary(
                    kind = NotificationKind.MAIL,
                    title = SUMMARY_TITLE,
                    text = SUMMARY_TEXT,
                    systemId = MailNotificationPlanner.SUMMARY_ID,
                    group = MailNotificationPlanner.GROUP_KEY
                )
            }.onFailure { Timber.w(it, "Neue-Mail-Benachrichtigung fehlgeschlagen") }
        }

        // Background-Prefetch: lade Bodies der Top-N pending Mails in einer einzigen
        // IMAP-Session. Damit ist beim Tap meist schon alles im Cache.
        appScope.launch { prefetchBodies(PREFETCH_LIMIT) }
    }

    override suspend fun sendMail(
        to: List<String>,
        cc: List<String>,
        bcc: List<String>,
        subject: String,
        body: String,
        inReplyTo: String?,
        references: String?
    ): AppResult<Unit> {
        // SmtpClient liefert eine sealed SendResult — wir mappen auf AppResult, damit
        // die Aufrufer (ViewModel) das gleiche Pattern wie bei refresh() nutzen können.
        // Kein DB-Write in einen lokalen "sent"-Folder: der Submission-Server kopiert
        // die Nachricht typischerweise via Auto-BCC in den IMAP-Sent-Folder, und falls
        // nicht, taucht sie beim nächsten Inbox-Refresh ohnehin nicht auf (anderes
        // Folder). Wir vermeiden so doppelte Quellen-of-truth in v1.
        return when (val result = smtp.send(
            to = to,
            cc = cc,
            bcc = bcc,
            subject = subject,
            bodyPlain = body,
            inReplyTo = inReplyTo,
            references = references
        )) {
            is SmtpClient.SendResult.Success -> {
                val totalRcpts = to.size + cc.size + bcc.size
                Timber.i("Mail gesendet an ${to.firstOrNull().orEmpty()}, $totalRcpts Empfänger")
                // Post-Send-Refresh fire-and-forget: damit die gerade gesendete Mail
                // sofort im Sent-Tab auftaucht statt erst beim nächsten Periodic-Sync.
                // force=true umgeht den 5-Minuten-Throttle.
                appScope.launch {
                    runCatching { refresh(force = true) }
                        .onFailure { Timber.w(it, "Post-Send-Refresh fehlgeschlagen") }
                }
                AppResult.Success(Unit)
            }
            is SmtpClient.SendResult.Failure -> AppResult.Failure(result.error)
        }
    }

    /**
     * Sent-Folder-Sync. Discovery → Fetch → Upsert mit logischem Folder-Wert
     * `FOLDER_SENT` (NICHT der Server-Name — sonst kann die UI nicht einheitlich
     * filtern, wenn der Server-Name z.B. "Gesendet" ist). Prune analog zur Inbox.
     */
    private suspend fun syncSent() {
        val serverFolder = resolveServerFolder(EmailEntity.FOLDER_SENT)
        val headers = imap.fetchHeaders(folderName = serverFolder, limit = SENT_FETCH_LIMIT)
        val existingByUid = dao.knownUids(EmailEntity.FOLDER_SENT).toSet()
        val mapped = headers.map { h -> h.toEntity(EmailEntity.FOLDER_SENT) }
        val toInsert = mapped.filter { it.uid !in existingByUid }
        if (toInsert.isNotEmpty()) dao.upsert(toInsert)
        val serverUids = mapped.map { it.uid }
        if (serverUids.isNotEmpty()) dao.pruneNotIn(EmailEntity.FOLDER_SENT, serverUids)
        Timber.i("Sent-Sync persisted: total=${mapped.size} new=${toInsert.size} server=$serverFolder")
    }

    /** Anzeigename je Speicher-Ordner (`srv:<Pfad>`) der übergebenen Mails, leer bei Fehler. */
    private suspend fun folderLabels(mails: List<EmailEntity>): Map<String, String> {
        if (mails.isEmpty()) return emptyMap()
        return runCatching {
            folderDao.all().associate { MailFolderRules.storageKey(it.path) to it.displayName }
        }.getOrElse {
            Timber.w(it, "Ordnernamen für Mitteilungen nicht lesbar")
            emptyMap()
        }
    }

    /**
     * Server-Ordner abgleichen, Best-Effort wie [syncSent]: Fehler werden nur geloggt.
     * Die Ordnerliste läuft getrennt, damit ein Fehler dort den Abgleich der schon
     * bekannten Ordner nicht verhindert. Liefert das Ergebnis für Mitteilungen und
     * Aufräumen, `null` wenn der Abgleich fehlschlug.
     */
    private suspend fun syncServerFolders(): FolderSyncOutcome? {
        try {
            folderSync.refreshFolderList(force = false)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.w(t, "Ordnerliste nicht abrufbar")
        }
        return try {
            folderSync.sync().also { outcome ->
                Timber.i(
                    "Ordner-Sync: ${outcome.newUnread.size} neu ungelesen, " +
                        "${outcome.serverReadKeys.size} auf dem Server gelesen"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.w(t, "Ordner-Sync fehlgeschlagen")
            null
        }
    }

    private suspend fun prefetchBodies(limit: Int) {
        val pending = dao.pendingBodies(EmailEntity.FOLDER_INBOX, limit)
        if (pending.isEmpty()) return
        Timber.i("Body-Prefetch starting for ${pending.size} mails")
        val bodies = runCatching { imap.fetchBodiesBatch(pending.map { it.uid }) }
            .onFailure { Timber.w(it, "Body-Prefetch IMAP-Fetch failed") }
            .getOrNull() ?: return
        for (body in bodies) {
            val entity = dao.findByUid(EmailEntity.FOLDER_INBOX, body.uid) ?: continue
            dao.setBody(
                entity.rowId,
                body.plain,
                body.html,
                EmailAttachments.encode(body.attachments)
            )
        }
        Timber.i("Body-Prefetch persisted ${bodies.size} bodies")
    }

    override suspend fun deleteEmail(email: EmailEntity): AppResult<Unit> = runCatchingApp {
        // „Nur lokal löschen"-Modus: User möchte die Mail aus der App entfernen,
        // sie soll aber auf dem IMAP-Server liegen bleiben (z.B. für Web-Mail
        // oder andere Geräte). Wir setzen isHiddenLocally statt zu deleten —
        // sonst würde der nächste IMAP-Sync die Mail wieder reinpullen.
        val localOnly = settings.mailDeleteLocalOnly.first()
        if (localOnly) {
            dao.setHiddenLocally(email.rowId, true)
            Timber.i("deleteEmail (local-only) rowId=${email.rowId} uid=${email.uid} folder=${email.folder}")
            reconcileMailNotifications()
            return@runCatchingApp
        }
        // Reihenfolge ist wichtig: erst Server, dann lokal. Wenn der Server-Call
        // wirft, bleibt die lokale Zeile bestehen — sonst würde die Mail beim
        // nächsten refresh() vom Server wieder synced werden und der User sähe
        // sie "geistermäßig" wiederkehren.
        val serverFolder = resolveServerFolder(email.folder)
        imap.deleteByUid(uid = email.uid, folderName = serverFolder)
        dao.deleteByRowId(email.rowId)
        Timber.i("deleteEmail rowId=${email.rowId} uid=${email.uid} folder=${email.folder} done")
        reconcileMailNotifications()
    }

    override suspend fun archiveEmail(email: EmailEntity): AppResult<Unit> = runCatchingApp {
        val archive = resolveArchiveServerFolder()
            ?: throw IllegalStateException("Kein Archiv-Ordner auf Server")
        val source = resolveServerFolder(email.folder)
        if (source.equals(archive, ignoreCase = true)) {
            // Schon im Archiv — no-op statt sinnlosem MOVE auf sich selbst, was
            // bei manchen Servern fehlschlagen kann.
            Timber.i("archiveEmail rowId=${email.rowId} bereits im Archiv ($archive) — skip")
            return@runCatchingApp
        }
        imap.moveByUid(uid = email.uid, fromFolder = source, toFolder = archive)
        // Lokal in den logischen Archive-Folder umetikettieren. Der refresh()
        // synced aktuell nur INBOX + SENT — bis das Archive separat synced wird,
        // ist der lokale Marker die einzige Quelle für "diese Mail ist archiviert".
        dao.markFolderByRowId(email.rowId, EmailEntity.FOLDER_ARCHIVE)
        Timber.i("archiveEmail rowId=${email.rowId} uid=${email.uid} ${email.folder} -> $archive done")
        refreshFolderListIfArchiveIsServerFolder(archive)
        reconcileMailNotifications()
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class EmailRepositoryModule {
    @Binds
    @Singleton
    abstract fun bindEmailRepository(impl: EmailRepositoryImpl): EmailRepository
}
