package de.transio.hiuni.feature.email

import android.content.Context
import app.cash.turbine.test
import de.transio.hiuni.core.datastore.SettingsDataStore
import de.transio.hiuni.core.search.PendingSearchSelection
import de.transio.hiuni.core.search.SearchFixtures
import de.transio.hiuni.core.security.MailUnlockSession
import de.transio.hiuni.core.search.SearchSelectionHolder
import de.transio.hiuni.core.security.CredentialsManager
import de.transio.hiuni.feature.calendar.data.CalendarRepository
import de.transio.hiuni.feature.email.data.EmailEntity
import de.transio.hiuni.feature.email.data.EmailRepository
import de.transio.hiuni.feature.email.data.folders.MailFolderEntity
import de.transio.hiuni.feature.email.data.folders.MailFolderRole
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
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

/**
 * Deep-Link aus der Spotlight-Suche in die Mail-Detailansicht. Die Treffer stammen aus
 * dem Posteingang, können aber älter als die 200 neuesten Mails der Liste sein. Das
 * Detail muss trotzdem aufgehen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EmailViewModelSearchSelectionTest {

    private val repository = mockk<EmailRepository>(relaxed = true)
    private val credentials = mockk<CredentialsManager>(relaxed = true)
    private val calendarRepository = mockk<CalendarRepository>(relaxed = true)
    private val settings = mockk<SettingsDataStore>(relaxed = true)
    private val context = mockk<Context>(relaxed = true)
    private val selectionHolder = SearchSelectionHolder()
    private val unlockSession = MailUnlockSession()

    private val inboxFlow = MutableStateFlow<List<EmailEntity>>(emptyList())
    private val folderFlow = MutableStateFlow<List<EmailEntity>>(emptyList())
    private val dispatcher = StandardTestDispatcher()
    private val projekte = MailFolderEntity(
        path = "Projekte", displayName = "Projekte", parentPath = null, depth = 0,
        role = MailFolderRole.NORMAL, selectable = true, synced = true, notify = true,
        showInInbox = false, uidValidity = 1, uidNext = 10, messageCount = 1, unreadCount = 1,
        lastSyncedAt = 5L, discoveredAt = 1L, sortIndex = 0
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { credentials.hasCredentials() } returns false
        every { repository.observeSearch(any(), any()) } returns inboxFlow
        every { repository.observeServerFolder(any(), any()) } returns folderFlow
        every { repository.observeFolders() } returns flowOf(listOf(projekte))
        every { settings.mailSwipeRightAction } returns flowOf(MailSwipeAction.DEFAULT_RIGHT.storageKey)
        every { settings.mailSwipeLeftAction } returns flowOf(MailSwipeAction.DEFAULT_LEFT.storageKey)
        every { settings.mailRequiresBiometric } returns flowOf(false)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newVm() = EmailViewModel(
        repository, credentials, calendarRepository, settings, context, selectionHolder, unlockSession
    )

    @Test
    fun `vorgemerkte Mail oeffnet die Detailansicht im Posteingang`() = runTest {
        val email = SearchFixtures.email(rowId = 42L)
        inboxFlow.value = listOf(SearchFixtures.email(rowId = 1L, subject = "Andere"), email)
        selectionHolder.stage(PendingSearchSelection.Email(email))

        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            val s = expectMostRecentItem()
            assertEquals(EmailFolder.INBOX, s.folder)
            assertEquals(42L, s.selectedEmail?.rowId)
            assertEquals("Hallo", s.selectedBodyPlain)
            cancelAndIgnoreRemainingEvents()
        }
        assertNull(selectionHolder.pending.value)
    }

    @Test
    fun `alte Mail ausserhalb der Liste wird trotzdem geoeffnet`() = runTest {
        val old = SearchFixtures.email(rowId = 7L)
        inboxFlow.value = listOf(SearchFixtures.email(rowId = 1L, subject = "Neu"))
        selectionHolder.stage(PendingSearchSelection.Email(old))

        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            assertEquals(old, expectMostRecentItem().selectedEmail)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `lebendes ViewModel im Gesendet-Ordner mit offener Suche springt in den Posteingang`() =
        runTest {
            val vm = newVm()
            vm.selectFolder(EmailFolder.SENT)
            vm.openSearch()
            vm.setSearchQuery("foo")
            val email = SearchFixtures.email(rowId = 42L)
            inboxFlow.value = listOf(email)

            selectionHolder.stage(PendingSearchSelection.Email(email))

            vm.state.test {
                advanceUntilIdle()
                val s = expectMostRecentItem()
                assertEquals(EmailFolder.INBOX, s.folder)
                assertFalse(s.isSearchOpen)
                assertEquals(42L, s.selectedEmail?.rowId)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `geschlossene Mail oeffnet sich nach Neuaufbau nicht erneut`() = runTest {
        val email = SearchFixtures.email(rowId = 42L)
        inboxFlow.value = listOf(email)
        selectionHolder.stage(PendingSearchSelection.Email(email))
        val vm = newVm()
        advanceUntilIdle()

        vm.closeEmail()
        val recreated = newVm()

        vm.state.test {
            advanceUntilIdle()
            assertNull(expectMostRecentItem().selectedEmail)
            cancelAndIgnoreRemainingEvents()
        }
        recreated.state.test {
            advanceUntilIdle()
            assertNull(expectMostRecentItem().selectedEmail)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Mitteilungs-Tipp per UID oeffnet genau diese Mail`() = runTest {
        val email = SearchFixtures.email(rowId = 42L).copy(uid = 900L, isRead = false)
        coEvery { repository.findInboxMail(900L) } returns email
        selectionHolder.stage(PendingSearchSelection.InboxMail(900L))

        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            val s = expectMostRecentItem()
            assertEquals(EmailFolder.INBOX, s.folder)
            assertEquals(42L, s.selectedEmail?.rowId)
            cancelAndIgnoreRemainingEvents()
        }
        coVerify { repository.markRead(42L, true) }
        assertNull(selectionHolder.pending.value)
    }

    @Test
    fun `Mitteilungs-Tipp auf eine nicht mehr vorhandene Mail zeigt einen Hinweis`() = runTest {
        coEvery { repository.findInboxMail(901L) } returns null
        selectionHolder.stage(PendingSearchSelection.InboxMail(901L))

        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            val s = expectMostRecentItem()
            assertNull(s.selectedEmail)
            assertEquals("Diese Mail liegt nicht mehr im Posteingang", s.infoMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `mit Mail-Sperre oeffnet und markiert der Tipp erst nach dem Entsperren`() = runTest {
        every { settings.mailRequiresBiometric } returns flowOf(true)
        val email = SearchFixtures.email(rowId = 42L).copy(uid = 900L, isRead = false)
        coEvery { repository.findInboxMail(900L) } returns email
        selectionHolder.stage(PendingSearchSelection.InboxMail(900L))

        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            val locked = expectMostRecentItem()
            assertTrue(locked.isLocked)
            assertNull(locked.selectedEmail)
            coVerify(exactly = 0) { repository.markRead(any(), any()) }

            vm.unlockMail()
            advanceUntilIdle()
            assertEquals(42L, expectMostRecentItem().selectedEmail?.rowId)
            cancelAndIgnoreRemainingEvents()
        }
        coVerify(exactly = 1) { repository.markRead(42L, true) }
    }

    @Test
    fun `mit Mail-Sperre wartet auch ein Suchtreffer auf das Entsperren`() = runTest {
        every { settings.mailRequiresBiometric } returns flowOf(true)
        val email = SearchFixtures.email(rowId = 42L).copy(isRead = false)
        inboxFlow.value = listOf(email)
        selectionHolder.stage(PendingSearchSelection.Email(email))

        val vm = newVm()
        advanceUntilIdle()
        coVerify(exactly = 0) { repository.markRead(any(), any()) }
        vm.unlockMail()
        advanceUntilIdle()
        coVerify(exactly = 1) { repository.markRead(42L, true) }
    }

    @Test
    fun spotlight_treffer_aus_ordner_oeffnet_ordner_ansicht() = runTest {
        val email = SearchFixtures.email(rowId = 50L).copy(folder = "srv:Projekte")
        folderFlow.value = listOf(email)
        selectionHolder.stage(PendingSearchSelection.Email(email))

        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            val s = expectMostRecentItem()
            assertEquals("Projekte", s.serverFolder?.path)
            assertEquals(listOf(email), s.emails)
            assertEquals(50L, s.selectedEmail?.rowId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun FolderMail_oeffnet_mail_im_ordner_nach_entsperren() = runTest {
        every { settings.mailRequiresBiometric } returns flowOf(true)
        val email = SearchFixtures.email(rowId = 60L).copy(folder = "srv:Projekte", uid = 77L, isRead = false)
        folderFlow.value = listOf(email)
        coEvery { repository.findMail("srv:Projekte", 77L) } returns email
        selectionHolder.stage(PendingSearchSelection.FolderMail("srv:Projekte", 77L))

        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            val locked = expectMostRecentItem()
            assertTrue(locked.isLocked)
            assertNull(locked.selectedEmail)
            assertNull(locked.serverFolder)
            coVerify(exactly = 0) { repository.markRead(any(), any()) }

            vm.unlockMail()
            advanceUntilIdle()
            val s = expectMostRecentItem()
            assertEquals("Projekte", s.serverFolder?.path)
            assertEquals(60L, s.selectedEmail?.rowId)
            cancelAndIgnoreRemainingEvents()
        }
        coVerify(exactly = 1) { repository.markRead(60L, true) }
        assertNull(selectionHolder.pending.value)
    }

    @Test
    fun FolderMail_fehlt_zeigt_hinweis() = runTest {
        coEvery { repository.findMail("srv:Projekte", 78L) } returns null
        selectionHolder.stage(PendingSearchSelection.FolderMail("srv:Projekte", 78L))

        val vm = newVm()
        vm.state.test {
            advanceUntilIdle()
            val s = expectMostRecentItem()
            assertNull(s.selectedEmail)
            assertEquals("Diese Mail liegt nicht mehr in diesem Ordner", s.infoMessage)
            cancelAndIgnoreRemainingEvents()
        }
        coVerify(exactly = 0) { repository.findInboxMail(any()) }
    }
}
