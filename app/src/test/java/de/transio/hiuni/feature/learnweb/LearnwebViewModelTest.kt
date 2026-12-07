package de.transio.hiuni.feature.learnweb

import de.transio.hiuni.core.auth.CasSession
import de.transio.hiuni.core.auth.CasState
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.feature.learnweb.data.LearnwebRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

/**
 * Pop-in: vor der ersten Room-Emission darf weder „Mit Uni-Login anmelden" noch
 * „0 KURSE" aufblitzen, wenn der User längst angemeldet ist.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LearnwebViewModelTest {

    private val repo = mockk<LearnwebRepository>(relaxed = true)
    private val cas = mockk<CasSession>(relaxed = true)
    private val files = mockk<de.transio.hiuni.feature.learnweb.files.LearnwebFilesRepository> {
        every { observeOfflineSummaries() } returns flowOf(emptyList())
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { cas.state } returns MutableStateFlow(CasState.Authenticated("kjell", Instant.EPOCH))
        every { repo.observeCourses() } returns flowOf(emptyList())
        every { repo.observeUpcomingAssignments() } returns flowOf(emptyList())
        coEvery { repo.refresh(any()) } returns AppResult.Success(Unit)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `vor der ersten Room-Emission gilt angemeldet, aber nicht geladen`() = runTest {
        every { repo.observeCourses() } returns MutableSharedFlow()
        val vm = LearnwebViewModel(repo, cas, files)

        val job = launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
        assertFalse(vm.state.value.isContentLoaded)
        assertTrue("Login-Hinweis würde aufblitzen", vm.state.value.isAuthenticated)
        job.cancel()
    }

    @Test
    fun `nach der ersten Room-Emission ist die Kursliste geladen`() = runTest {
        val vm = LearnwebViewModel(repo, cas, files)

        val job = launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
        assertTrue(vm.state.value.isContentLoaded)
        job.cancel()
    }

    @Test
    fun `Offline-Dateien von Kursen, die nicht mehr in der Liste stehen, bleiben sichtbar`() = runTest {
        val current = de.transio.hiuni.feature.learnweb.data.LearnwebCourse(
            courseId = 5, name = "Aktueller Kurs", url = "https://lw.example/learnweb2099/course/view.php?id=5", syncedAt = 0
        )
        every { repo.observeCourses() } returns flowOf(listOf(current))
        every { files.observeOfflineSummaries() } returns flowOf(
            listOf(
                de.transio.hiuni.feature.learnweb.files.LearnwebOfflineSummary("learnweb2099-5", "Aktueller Kurs", 2, 10),
                de.transio.hiuni.feature.learnweb.files.LearnwebOfflineSummary("learnweb2098-5", "Alter Kurs", 3, 30)
            )
        )
        val vm = LearnwebViewModel(repo, cas, files)
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
        val state = vm.state.value
        assertEquals(2, state.offlineFor(current)?.fileCount)
        assertEquals(listOf("learnweb2098-5"), state.formerCourses.map { it.courseKey })
        job.cancel()
    }
}
