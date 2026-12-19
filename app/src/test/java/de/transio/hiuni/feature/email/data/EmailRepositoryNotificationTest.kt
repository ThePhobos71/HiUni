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

    private fun repo() = EmailRepositoryImpl(
        dao = dao,
        imap = imap,
        smtp = mockk(relaxed = true),
        settings = settings,
        presenter = presenter,
        notificationLog = NotificationLogRepositoryImpl(logDao),
        flagStore = mockk(relaxed = true),
        folderDao = folderDao,
        folderSync = MailFolderSync(imap, dao, folderDao, settings, Clock.systemUTC()),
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
        coEvery { dao.unreadInboxUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L, 3L)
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
        coEvery { dao.unreadInboxUids(EmailEntity.FOLDER_INBOX) } returns emptyList()
        every { presenter.activeNotificationIds() } returns setOf(mailId(50L), MailNotificationPlanner.SUMMARY_ID)

        repo().markRead(5L, true)

        verify(exactly = 1) { presenter.dismiss(mailId(50L)) }
        verify(exactly = 1) { presenter.dismiss(MailNotificationPlanner.SUMMARY_ID) }
    }

    @Test
    fun `Loeschen und Archivieren raeumen die Mitteilung ab`() = runBlocking {
        val mail = inbox(rowId = 5L, uid = 50L)
        coEvery { dao.unreadInboxUids(EmailEntity.FOLDER_INBOX) } returns emptyList()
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
        coEvery { dao.unreadInboxUids(EmailEntity.FOLDER_INBOX) } returns listOf(60L)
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
        coEvery { dao.unreadInboxUids(EmailEntity.FOLDER_INBOX) } returns listOf(1L, 2L)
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
}
