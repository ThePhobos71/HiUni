package de.transio.hiuni.feature.email.data

import android.content.Context
import de.transio.hiuni.core.datastore.SettingsDataStore
import de.transio.hiuni.core.notifications.NotificationActionSpec
import de.transio.hiuni.core.notifications.NotificationPresenter
import de.transio.hiuni.core.notifications.data.NotificationKind
import de.transio.hiuni.core.notifications.data.NotificationLogDao
import de.transio.hiuni.core.notifications.data.NotificationLogRepositoryImpl
import de.transio.hiuni.core.notifications.data.NotificationRefRow
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.feature.email.data.folders.MailFolderDao
import de.transio.hiuni.feature.email.data.folders.MailFolderEntity
import de.transio.hiuni.feature.email.data.folders.MailFolderRole
import de.transio.hiuni.feature.email.data.folders.FolderSyncOutcome
import de.transio.hiuni.feature.email.data.folders.MailFolderSync
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant

/**
 * Neue ungelesene Mails lösen je Mail eine echte System-Benachrichtigung aus (über
 * den [NotificationPresenter]), deren Tipp genau diese Mail öffnet. Der Erst-Sync nach
 * Login bleibt still. Gelesene, archivierte, gelöschte oder auf dem Server gelesene
 * Mails verlieren ihre Mitteilung.
 */
class EmailRepositoryNotificationTest {

    private val dao = mockk<EmailDao>(relaxed = true)
    private val imap = mockk<ImapClient>(relaxed = true)
    private val settings = mockk<SettingsDataStore>(relaxed = true)
    private val presenter = mockk<NotificationPresenter>(relaxed = true)
    private val logDao = mockk<NotificationLogDao>(relaxed = true)
    private val folderDao = mockk<MailFolderDao>(relaxed = true)

    private fun repo(
        folderSync: MailFolderSync = MailFolderSync(imap, dao, folderDao, settings, Clock.systemUTC())
    ) = EmailRepositoryImpl(
        dao = dao,
        imap = imap,
        smtp = mockk(relaxed = true),
        settings = settings,
        presenter = presenter,
        notificationLog = NotificationLogRepositoryImpl(logDao),
        flagStore = mockk(relaxed = true),
        folderDao = folderDao,
        folderSync = folderSync,
        context = mockk<Context>(relaxed = true),
        io = Dispatchers.Unconfined,
        appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    )

    private fun header(uid: Long, read: Boolean = false) = ImapHeaders(
        uid = uid, fromAddress = "kjell@example.org", fromName = "Kjell", subject = "Test $uid",
        snippet = "", receivedAt = Instant.EPOCH, isRead = read, isStarred = false,
        toAddresses = emptyList(), ccAddresses = emptyList(), bccAddresses = emptyList(),
        hasAttachments = false, hasCalendarInvite = false, messageId = null, referencesHeader = null
    )

    init {
        every { settings.lastEmailSyncEpoch } returns flowOf(0L)
        every { settings.mailRequiresBiometric } returns flowOf(false)
        every { presenter.activeNotificationIds() } returns emptySet()
        every { settings.mailFoldersInitialized } returns flowOf(true)
        every { settings.mailFolderListFetchedAt } returns flowOf(0L)
    }

    private fun mailId(uid: Long) = MailNotificationPlanner.systemIdFor(uid)

    @Test
    fun `je neue ungelesene Mail eine eigene Mitteilung mit Tipp auf genau diese Mail`() = runBlocking {
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns listOf(header(1), header(2), header(3))

        repo().refresh(force = true)

        for (uid in listOf(2L, 3L)) {
            coVerify(exactly = 1) {
                presenter.present(
                    kind = NotificationKind.MAIL,
                    title = "Kjell",
                    body = "Test $uid",
                    refKey = "email_uid:$uid",
                    systemId = mailId(uid),
                    actions = listOf(
                        NotificationActionSpec.MarkMailsRead(listOf(uid)),
                        NotificationActionSpec.ArchiveMail(uid)
                    ),
                    group = MailNotificationPlanner.GROUP_KEY,
                    mailUid = uid
                )
            }
        }
        coVerify(exactly = 1) {
            presenter.presentGroupSummary(
                NotificationKind.MAIL, any(), any(), MailNotificationPlanner.SUMMARY_ID, MailNotificationPlanner.GROUP_KEY
            )
        }
    }

    @Test
    fun `Rundmails bleiben standardmaessig still, ausgeschaltet melden sie sich`() = runBlocking {
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns
            listOf(header(1), header(2).copy(fromAddress = "rundmail@uni-hildesheim.de"))

        every { settings.mailMuteRundmail } returns flowOf(true)
        repo().refresh(force = true)
        coVerify(exactly = 0) { presenter.present(any(), any(), any(), any(), any(), any(), any(), any()) }

        every { settings.mailMuteRundmail } returns flowOf(false)
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L)
        repo().refresh(force = true)
        coVerify(exactly = 1) {
            presenter.present(any(), any(), any(), any(), mailId(2L), any(), any(), 2L)
        }
    }

    @Test
    fun `Erst-Sync nach Login bleibt still`() = runBlocking {
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns emptyList()
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns listOf(header(1), header(2))

        repo().refresh(force = true)

        coVerify(exactly = 0) { presenter.present(any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { presenter.presentGroupSummary(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `bereits gelesene neue Mail bleibt still`() = runBlocking {
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns listOf(header(1), header(2, read = true))

        repo().refresh(force = true)

        coVerify(exactly = 0) { presenter.present(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `mit aktiver Mail-Sperre kommt die Meldung ohne Aktionen`() = runBlocking {
        every { settings.mailRequiresBiometric } returns flowOf(true)
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns listOf(header(1), header(2))

        repo().refresh(force = true)

        coVerify(exactly = 1) {
            presenter.present(
                kind = NotificationKind.MAIL,
                title = any(),
                body = any(),
                refKey = any(),
                systemId = mailId(2L),
                actions = emptyList(),
                group = any(),
                mailUid = 2L
            )
        }
    }

    @Test
    fun `Sync entfernt Mitteilungen gelesener, verschwundener und auf dem Server gelesener Mails`() = runBlocking {
        // uid 1: lokal ungelesen, Server meldet gelesen. uid 2: lokal gelesen. uid 3 ungelesen.
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L, 2L, 3L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns
            listOf(header(1, read = true), header(2), header(3))
        coEvery { dao.unreadKeys() } returns listOf(FolderUid(EmailEntity.FOLDER_INBOX, 1L), FolderUid(EmailEntity.FOLDER_INBOX, 3L))
        every { presenter.activeNotificationIds() } returns
            setOf(mailId(1L), mailId(2L), mailId(3L), mailId(9L), MailNotificationPlanner.SUMMARY_ID, 4711)

        repo().refresh(force = true)

        verify(exactly = 1) { presenter.dismiss(mailId(1L)) }
        verify(exactly = 1) { presenter.dismiss(mailId(2L)) }
        verify(exactly = 1) { presenter.dismiss(mailId(9L)) }
        verify(exactly = 0) { presenter.dismiss(mailId(3L)) }
        verify(exactly = 0) { presenter.dismiss(MailNotificationPlanner.SUMMARY_ID) }
        verify(exactly = 0) { presenter.dismiss(4711) }
    }

    @Test
    fun `als gelesen markieren entfernt die Mitteilung samt leerer Zusammenfassung`() = runBlocking {
        coEvery { dao.findByRowId(5L) } returns inbox(rowId = 5L, uid = 50L)
        coEvery { dao.unreadKeys() } returns emptyList()
        every { presenter.activeNotificationIds() } returns setOf(mailId(50L), MailNotificationPlanner.SUMMARY_ID)

        repo().markRead(5L, true)

        verify(exactly = 1) { presenter.dismiss(mailId(50L)) }
        verify(exactly = 1) { presenter.dismiss(MailNotificationPlanner.SUMMARY_ID) }
    }

    @Test
    fun `Loeschen und Archivieren raeumen die Mitteilung ab`() = runBlocking {
        val mail = inbox(rowId = 5L, uid = 50L)
        coEvery { dao.unreadKeys() } returns emptyList()
        every { presenter.activeNotificationIds() } returns setOf(mailId(50L))
        every { settings.mailDeleteLocalOnly } returns flowOf(true)
        coEvery { imap.discoverArchiveFolder() } returns "Archive"

        repo().deleteEmail(mail)
        repo().archiveEmail(mail)

        verify(exactly = 2) { presenter.dismiss(mailId(50L)) }
    }

    @Test
    fun `ohne angezeigte Mail-Mitteilungen wird nichts abgeraeumt`() = runBlocking {
        coEvery { dao.findByRowId(5L) } returns inbox(rowId = 5L, uid = 50L)
        every { presenter.activeNotificationIds() } returns setOf(4711)

        repo().markRead(5L, true)

        verify(exactly = 0) { presenter.dismiss(any()) }
    }

    @Test
    fun `gelesene Mails gelten auch im Push-Center als gelesen`() = runBlocking {
        // uid 50 gerade gelesen, uid 60 noch ungelesen, Eintrag 3 ohne UID (alt) bleibt.
        coEvery { dao.findByRowId(5L) } returns inbox(rowId = 5L, uid = 50L)
        coEvery { dao.unreadKeys() } returns listOf(FolderUid(EmailEntity.FOLDER_INBOX, 60L))
        coEvery { logDao.unreadWithRefPrefix(MailNotificationPlanner.REF_PREFIX) } returns listOf(
            NotificationRefRow(1L, "email_uid:50"),
            NotificationRefRow(2L, "email_uid:60"),
            NotificationRefRow(3L, "email_uid:kaputt")
        )
        // Auch ohne angezeigte System-Mitteilung (z.B. schon weggewischt).
        every { presenter.activeNotificationIds() } returns emptySet()

        repo().markRead(5L, true)

        coVerify(exactly = 1) { logDao.markReadIds(listOf(1L)) }
    }

    @Test
    fun `Sync markiert auf dem Server gelesene Mails im Push-Center als gelesen`() = runBlocking {
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L, 2L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns listOf(header(1, read = true), header(2))
        coEvery { dao.unreadKeys() } returns listOf(FolderUid(EmailEntity.FOLDER_INBOX, 1L), FolderUid(EmailEntity.FOLDER_INBOX, 2L))
        coEvery { logDao.unreadWithRefPrefix(MailNotificationPlanner.REF_PREFIX) } returns listOf(
            NotificationRefRow(10L, "email_uid:1"),
            NotificationRefRow(20L, "email_uid:2")
        )

        repo().refresh(force = true)

        coVerify(exactly = 1) { logDao.markReadIds(listOf(10L)) }
    }

    private fun inbox(rowId: Long, uid: Long) = EmailEntity(
        rowId = rowId, uid = uid, folder = EmailEntity.FOLDER_INBOX, fromAddress = "a@b.de", fromName = null,
        subject = "s", snippet = "", bodyPlain = null, receivedAt = Instant.EPOCH
    )

    @Test
    fun ordner_sync_fehler_laesst_refresh_erfolgreich() = runBlocking {
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns listOf(header(1))
        coEvery { folderDao.all() } returns listOf(
            MailFolderEntity(
                path = "Projekte", displayName = "Projekte", parentPath = null, depth = 0,
                role = MailFolderRole.NORMAL, selectable = true, synced = true, notify = true,
                showInInbox = false, uidValidity = null, uidNext = null, messageCount = null,
                unreadCount = 0, lastSyncedAt = null, discoveredAt = 0L, sortIndex = 0
            )
        )
        coEvery { imap.syncFolders(any(), any()) } throws RuntimeException("Login fehlgeschlagen")

        val result = repo().refresh(force = true)

        assertTrue(result is AppResult.Success)
        coVerify(exactly = 1) { imap.syncFolders(any(), any()) }
        coVerify { settings.setLastEmailSyncEpoch(any()) }
    }

    @Test
    fun ordner_sync_abbruch_wird_nicht_verschluckt() = runBlocking {
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns listOf(header(1))
        coEvery { folderDao.all() } returns listOf(
            MailFolderEntity(
                path = "Projekte", displayName = "Projekte", parentPath = null, depth = 0,
                role = MailFolderRole.NORMAL, selectable = true, synced = true, notify = true,
                showInInbox = false, uidValidity = null, uidNext = null, messageCount = null,
                unreadCount = 0, lastSyncedAt = null, discoveredAt = 0L, sortIndex = 0
            )
        )
        coEvery { imap.syncFolders(any(), any()) } throws kotlinx.coroutines.CancellationException("abgebrochen")

        val result = repo().refresh(force = true)

        // Ein Abbruch darf nicht als "Ordner-Sync fehlgeschlagen" geschluckt werden.
        assertTrue(result is AppResult.Failure)
    }

    // ---- Server-Ordner ----

    private val seFolder = MailFolderEntity(
        path = "Uni/SE", displayName = "SE", parentPath = "Uni", depth = 1,
        role = MailFolderRole.NORMAL, selectable = true, synced = true, notify = true,
        showInInbox = false, uidValidity = 1L, uidNext = 10L, messageCount = 3,
        unreadCount = 1, lastSyncedAt = 1L, discoveredAt = 0L, sortIndex = 0
    )

    private fun folderMail(uid: Long, rowId: Long = uid, from: String = "kjell@example.org", minute: Long = uid) = EmailEntity(
        rowId = rowId, uid = uid, folder = "srv:Uni/SE", fromAddress = from, fromName = "Kjell",
        subject = "Test $uid", snippet = "", bodyPlain = null, receivedAt = Instant.EPOCH.plusSeconds(minute * 60)
    )

    private fun folderSyncReturning(outcome: FolderSyncOutcome) = mockk<MailFolderSync>(relaxed = true).also {
        coEvery { it.sync() } returns outcome
    }

    private fun folderId(uid: Long) = MailNotificationPlanner.systemIdFor("srv:Uni/SE", uid)

    @Test
    fun neue_ordner_mail_meldet_mit_ordner_und_schluessel() = runBlocking {
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns listOf(header(1))
        coEvery { folderDao.all() } returns listOf(seFolder)
        val sync = folderSyncReturning(FolderSyncOutcome(listOf(folderMail(5)), emptySet()))

        repo(sync).refresh(force = true)

        coVerify(exactly = 1) {
            presenter.present(
                kind = NotificationKind.MAIL,
                title = "SE · Kjell",
                body = "Test 5",
                refKey = "email_msg:srv:Uni/SE:5",
                systemId = folderId(5L),
                actions = listOf(NotificationActionSpec.MarkMailsRead(listOf(5L), "srv:Uni/SE")),
                group = MailNotificationPlanner.GROUP_KEY,
                mailUid = 5L,
                mailFolder = "srv:Uni/SE"
            )
        }
        coVerify(exactly = 1) {
            presenter.presentGroupSummary(
                NotificationKind.MAIL, any(), any(), MailNotificationPlanner.SUMMARY_ID, MailNotificationPlanner.GROUP_KEY
            )
        }
    }

    @Test
    fun rundmail_in_ordner_bleibt_still() = runBlocking {
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns listOf(header(1))
        coEvery { folderDao.all() } returns listOf(seFolder)
        every { settings.mailMuteRundmail } returns flowOf(true)
        val sync = folderSyncReturning(
            FolderSyncOutcome(listOf(folderMail(5, from = "rundmail@uni-hildesheim.de")), emptySet())
        )

        repo(sync).refresh(force = true)

        coVerify(exactly = 0) { presenter.present(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun hoechstens_acht_meldungen_ueber_alle_ordner() = runBlocking {
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns (1L..6L).map { header(it) }
        coEvery { folderDao.all() } returns listOf(seFolder)
        val sync = folderSyncReturning(FolderSyncOutcome((101L..110L).map { folderMail(it) }, emptySet()))

        repo(sync).refresh(force = true)

        coVerify(exactly = 8) { presenter.present(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun lesen_einer_ordner_mail_raeumt_mitteilung_und_push_center_ab() = runBlocking {
        coEvery { dao.findByRowId(7L) } returns folderMail(5L, rowId = 7L)
        coEvery { dao.unreadKeys() } returns listOf(FolderUid(EmailEntity.FOLDER_INBOX, 60L), FolderUid("srv:Uni/SE", 6L))
        every { presenter.activeNotificationIds() } returns
            setOf(folderId(5L), folderId(6L), mailId(60L), MailNotificationPlanner.SUMMARY_ID)
        coEvery { logDao.unreadWithRefPrefix(MailNotificationPlanner.MSG_PREFIX) } returns listOf(
            NotificationRefRow(1L, "email_msg:srv:Uni/SE:5"),
            NotificationRefRow(2L, "email_msg:srv:Uni/SE:6")
        )
        coEvery { logDao.unreadWithRefPrefix(MailNotificationPlanner.REF_PREFIX) } returns listOf(
            NotificationRefRow(3L, "email_uid:60")
        )

        repo().markRead(7L, true)

        verify(exactly = 1) { presenter.dismiss(folderId(5L)) }
        verify(exactly = 0) { presenter.dismiss(folderId(6L)) }
        verify(exactly = 0) { presenter.dismiss(mailId(60L)) }
        verify(exactly = 0) { presenter.dismiss(MailNotificationPlanner.SUMMARY_ID) }
        coVerify(exactly = 1) { logDao.markReadIds(listOf(1L)) }
    }

    @Test
    fun auf_dem_server_gelesene_ordner_mail_verliert_ihre_mitteilung() = runBlocking {
        coEvery { dao.knownUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L)
        coEvery { imap.fetchHeaders(any(), any(), any(), "INBOX") } returns listOf(header(1))
        coEvery { dao.unreadKeys() } returns listOf(FolderUid(EmailEntity.FOLDER_INBOX, 1L), FolderUid("srv:Uni/SE", 5L))
        every { presenter.activeNotificationIds() } returns setOf(mailId(1L), folderId(5L))
        val sync = folderSyncReturning(FolderSyncOutcome(emptyList(), setOf(FolderUid("srv:Uni/SE", 5L))))

        repo(sync).refresh(force = true)

        verify(exactly = 1) { presenter.dismiss(folderId(5L)) }
        verify(exactly = 0) { presenter.dismiss(mailId(1L)) }
    }

    @Test
    fun erstes_archivieren_in_ordner_ohne_attribut_holt_die_ordnerliste_neu() = runBlocking {
        // "Archive" steht noch als normaler Server-Ordner in der Liste: ohne neuen Abruf
        // würde die gerade archivierte Mail dort als neu gemeldet.
        coEvery { imap.discoverArchiveFolder() } returns "Archive"
        coEvery { folderDao.all() } returns listOf(seFolder.copy(path = "Archive", displayName = "Archive", parentPath = null, depth = 0))

        repo().archiveEmail(inbox(rowId = 5L, uid = 50L))

        coVerify(exactly = 1) { imap.listFolders(any(), any()) }
    }

    @Test
    fun archivieren_ohne_archiv_in_der_ordnerliste_fragt_die_liste_nicht_ab() = runBlocking {
        coEvery { imap.discoverArchiveFolder() } returns "Archive"
        coEvery { folderDao.all() } returns listOf(seFolder)

        repo().archiveEmail(inbox(rowId = 5L, uid = 50L))

        coVerify(exactly = 0) { imap.listFolders(any(), any()) }
    }

    @Test
    fun ordnerliste_neu_laden_raeumt_mitteilungen_verschwundener_ordner_ab() = runBlocking {
        coEvery { dao.unreadKeys() } returns emptyList()
        every { presenter.activeNotificationIds() } returns setOf(folderId(5L))

        repo().refreshFolders(force = true)

        verify(exactly = 1) { presenter.dismiss(folderId(5L)) }
    }

    @Test
    fun fehlgeschlagene_gesendet_suche_wird_nicht_gemerkt() = runBlocking {
        every { settings.mailDeleteLocalOnly } returns flowOf(false)
        coEvery { imap.discoverSentFolder() } returnsMany listOf(null, "Gesendet")
        val sent = inbox(rowId = 5L, uid = 50L).copy(folder = EmailEntity.FOLDER_SENT)
        val repo = repo()

        repo.deleteEmail(sent)
        repo.deleteEmail(sent)

        coVerify(exactly = 1) { imap.deleteByUid(50L, "Sent", any(), any()) }
        coVerify(exactly = 1) { imap.deleteByUid(50L, "Gesendet", any(), any()) }
    }
}
