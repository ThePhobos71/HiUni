package de.transio.hiuni.feature.email

import android.content.Context
import app.cash.turbine.test
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.datastore.SettingsDataStore
import de.transio.hiuni.core.search.SearchFixtures
import de.transio.hiuni.core.search.SearchSelectionHolder
import de.transio.hiuni.core.security.CredentialsManager
import de.transio.hiuni.core.security.MailUnlockSession
import de.transio.hiuni.feature.calendar.data.CalendarRepository
import de.transio.hiuni.feature.email.data.EmailEntity
import de.transio.hiuni.feature.email.data.EmailRepository
import de.transio.hiuni.feature.email.data.folders.MailFolderEntity
import de.transio.hiuni.feature.email.data.folders.MailFolderRole
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Server-Ordner im Mail-ViewModel: wählen, öffnen, einstellen, Badge und Archiv-Geste. */
@OptIn(ExperimentalCoroutinesApi::class)
class EmailViewModelFoldersTest {

    private val repository = mockk<EmailRepository>(relaxed = true)
    private val credentials = mockk<CredentialsManager>(relaxed = true)
    private val calendarRepository = mockk<CalendarRepository>(relaxed = true)
    private val settings = mockk<SettingsDataStore>(relaxed = true)
    private val context = mockk<Context>(relaxed = true)
    private val dispatcher = StandardTestDispatcher()

    private val inbox = SearchFixtures.email(rowId = 1L, subject = "Posteingang")
    private val folderMail = SearchFixtures.email(rowId = 2L, subject = "Projekt").copy(folder = "srv:Projekte")
    private val foldersFlow = MutableStateFlow(
        listOf(
            folder("Projekte", notify = true, unread = 3),
            folder("Newsletter", notify = false, unread = 7),
            folder("Projekte/Alt", notify = true, unread = 2),
        )
    )

    private fun folder(path: String, notify: Boolean, unread: Int, lastSyncedAt: Long? = 5L) = MailFolderEntity(
        path = path,
        displayName = path.substringAfterLast('/'),
        parentPath = path.substringBeforeLast('/', "").ifEmpty { null },
        depth = path.count { it == '/' },
        role = MailFolderRole.NORMAL,
        selectable = true,
        synced = true,
        notify = notify,
        showInInbox = false,
        uidValidity = 1,
        uidNext = 10,
        messageCount = 5,
        unreadCount = unread,
        lastSyncedAt = lastSyncedAt,
        discoveredAt = 1L,
        sortIndex = 0
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { credentials.hasCredentials() } returns true
        coEvery { repository.refresh(any()) } returns AppResult.Success(Unit)
        every { repository.observeSearch(any(), any()) } returns MutableStateFlow(listOf(inbox))
        every { repository.observeServerFolder("Projekte", any()) } returns MutableStateFlow(listOf(folderMail))
        every { repository.observeFolders() } returns foldersFlow
        every { settings.mailSwipeRightAction } returns flowOf(MailSwipeAction.DEFAULT_RIGHT.storageKey)
        every { settings.mailSwipeLeftAction } returns flowOf(MailSwipeAction.DEFAULT_LEFT.storageKey)
        every { settings.mailRequiresBiometric } returns flowOf(false)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newVm() = EmailViewModel(
        repository, credentials, calendarRepository, settings, context, SearchSelectionHolder(), MailUnlockSession()
    )

    @Test
    fun ordner_waehlen_zeigt_ordner_mails() = runTest {
        val vm = newVm()
        vm.state.test {
            vm.openFolderSheet()
            advanceUntilIdle()
            assertTrue(expectMostRecentItem().isFolderSheetOpen)

            vm.selectServerFolder("Projekte")
            advanceUntilIdle()
            val s = expectMostRecentItem()
            assertFalse(s.isFolderSheetOpen)
            assertEquals("Projekte", s.serverFolder?.path)
            assertEquals(listOf(folderMail), s.emails)
            assertNull(s.category)
            cancelAndIgnoreRemainingEvents()
        }
        coVerify { repository.openServerFolder("Projekte") }
    }

    @Test
    fun ordner_oeffnen_zeigt_ladezustand_bis_der_ordner_geladen_ist() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.openServerFolder("Projekte") } coAnswers { gate.await() }
        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            vm.selectServerFolder("Projekte")
            advanceUntilIdle()
            assertTrue(expectMostRecentItem().isRefreshing)

            gate.complete(Unit)
            advanceUntilIdle()
            assertFalse(expectMostRecentItem().isRefreshing)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun ordner_laden_fehlgeschlagen_zeigt_fehler() = runTest {
        coEvery { repository.openServerFolder("Projekte") } throws RuntimeException("offline")
        val vm = newVm()
        vm.state.test {
            vm.selectServerFolder("Projekte")
            advanceUntilIdle()
            val s = expectMostRecentItem()
            assertEquals("Ordner konnte nicht geladen werden", s.errorMessage)
            assertFalse(s.isRefreshing)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun ordner_pfad_und_titel_auch_ohne_listeneintrag() = runTest {
        every { repository.observeServerFolder("Archiv/2025", any()) } returns MutableStateFlow(emptyList())
        val vm = newVm()
        vm.state.test {
            vm.selectServerFolder("Projekte")
            advanceUntilIdle()
            val bekannt = expectMostRecentItem()
            assertEquals("Projekte", bekannt.serverFolderPath)
            assertEquals("Projekte", bekannt.serverFolderTitle)

            vm.selectServerFolder("Archiv/2025")
            advanceUntilIdle()
            val unbekannt = expectMostRecentItem()
            assertNull(unbekannt.serverFolder)
            assertEquals("Archiv/2025", unbekannt.serverFolderPath)
            assertEquals("2025", unbekannt.serverFolderTitle)

            vm.selectFolder(EmailFolder.INBOX)
            advanceUntilIdle()
            val posteingang = expectMostRecentItem()
            assertNull(posteingang.serverFolderPath)
            assertNull(posteingang.serverFolderTitle)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun zurueck_zu_posteingang_hebt_ordner_auf() = runTest {
        val vm = newVm()
        vm.state.test {
            vm.selectServerFolder("Projekte")
            advanceUntilIdle()
            assertEquals("Projekte", expectMostRecentItem().serverFolder?.path)

            vm.selectFolder(EmailFolder.INBOX)
            advanceUntilIdle()
            val s = expectMostRecentItem()
            assertNull(s.serverFolder)
            assertEquals(EmailFolder.INBOX, s.folder)
            assertEquals(listOf(inbox), s.emails)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun badge_zaehlt_nur_benachrichtigende_ordner() = runTest {
        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            val s = expectMostRecentItem()
            assertEquals(5, s.folderUnreadBadge)
            assertEquals(3, s.folders.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun badge_ignoriert_ordner_ohne_hintergrund_abgleich() = runTest {
        // Papierkorb und Co. werden nicht abgeglichen: ihr unreadCount ist veraltet.
        foldersFlow.value = foldersFlow.value + folder("Papierkorb", notify = true, unread = 4).copy(synced = false)
        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            assertEquals(5, expectMostRecentItem().folderUnreadBadge)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun archivieren_nur_fuer_inbox_mails() {
        val state = EmailUiState()
        assertTrue(state.canArchive(inbox))
        assertFalse(state.canArchive(folderMail))
        assertFalse(state.canArchive(inbox.copy(folder = EmailEntity.FOLDER_SENT)))
        assertFalse(state.canArchive(inbox.copy(folder = EmailEntity.FOLDER_ARCHIVE)))
    }

    @Test
    fun archivieren_einer_ordner_mail_wird_abgelehnt() = runTest {
        val vm = newVm()
        vm.archiveEmail(folderMail)
        advanceUntilIdle()
        coVerify(exactly = 0) { repository.archiveEmail(any()) }
    }

    @Test
    fun ordner_einstellungen_gehen_an_das_repository() = runTest {
        val vm = newVm()
        vm.setFolderNotify("Projekte", false)
        vm.setFolderShowInInbox("Projekte", true)
        vm.refreshFolders()
        advanceUntilIdle()
        coVerify { repository.setFolderNotify("Projekte", false) }
        coVerify { repository.setFolderShowInInbox("Projekte", true) }
        coVerify { repository.refreshFolders(true) }
    }

    @Test
    fun pull_to_refresh_in_ordner_ansicht_laedt_auch_den_ordner() = runTest {
        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            vm.selectServerFolder("Projekte")
            advanceUntilIdle()
            vm.refresh()
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }
        coVerify { repository.refresh(true) }
        coVerify(exactly = 2) { repository.openServerFolder("Projekte") }
    }
}
