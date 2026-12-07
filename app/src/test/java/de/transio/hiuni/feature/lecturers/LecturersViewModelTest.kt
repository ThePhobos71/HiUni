package de.transio.hiuni.feature.lecturers

import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.search.PendingSearchSelection
import de.transio.hiuni.core.search.SearchSelectionHolder
import de.transio.hiuni.feature.lecturers.data.LecturerRepository
import de.transio.hiuni.feature.lecturers.data.LecturerSchedule
import de.transio.hiuni.feature.lecturers.data.LecturerTerm
import de.transio.hiuni.feature.lecturers.data.LsfPerson
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class LecturersViewModelTest {

    private val repository = mockk<LecturerRepository>(relaxed = true)
    private val selection = SearchSelectionHolder()

    /** Montag, 07.12.2026, 12:30 in Berlin. */
    private val clock = Clock.fixed(Instant.parse("2026-12-07T11:30:00Z"), ZoneId.of("Europe/Berlin"))

    private val erika = LsfPerson(1001, "Prof. Dr. Erika Mustermann", "Professor*innen")
    private val jonas = LsfPerson(1002, "Jonas Mustermann")

    private val schedule = LecturerSchedule(
        person = erika,
        semesterLabel = "WiSe 2026/27",
        date = "2026-12-07",
        fetchedAt = 0,
        courseCount = 1,
        terms = listOf(
            LecturerTerm(
                courseTitle = "Lineare Algebra",
                location = "Gebäude B (Samelson-Campus) - SC.B.0.37 (Seminarraum)",
                start = "2026-10-26T12:00",
                end = "2026-10-26T14:00",
                rule = de.transio.hiuni.feature.lecturers.data.StoredRule("WEEKLY", 1, "2027-02-05T23:59", null, listOf("MONDAY"))
            )
        )
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newVm() = LecturersViewModel(repository, selection, clock)

    @Test
    fun `Suche aus Spotlight wird vorbelegt und abgeschickt`() {
        coEvery { repository.searchPersons("Mustermann") } returns AppResult.Success(listOf(erika, jonas))
        selection.stage(PendingSearchSelection.LecturerQuery("Mustermann"))

        val s = newVm().state.value

        assertEquals("Mustermann", s.query)
        assertEquals(listOf(erika, jonas), s.persons)
        assertNull(s.selected)
        coVerify(exactly = 0) { repository.loadSchedule(any(), any()) }
    }

    @Test
    fun `genau ein Treffer wird direkt gewaehlt, heutiger Stand ohne Abruf`() {
        coEvery { repository.searchPersons("Mustermann") } returns AppResult.Success(listOf(erika))
        coEvery { repository.cached(erika) } returns schedule
        val vm = newVm()
        vm.setQuery("Mustermann")
        vm.search()

        val s = vm.state.value
        assertEquals(erika, s.selected)
        assertEquals("Hat laut LSF gerade Veranstaltung in SC.B.0.37 bis 14:00", s.headline)
        assertEquals(1, s.overview?.weekly?.size)
        coVerify(exactly = 0) { repository.loadSchedule(any(), any()) }
    }

    @Test
    fun `Person waehlen laedt den Plan, Fehler wird genannt`() {
        coEvery { repository.cached(jonas) } returns null
        coEvery { repository.loadSchedule(jonas, any()) } returns AppResult.Failure(IOException("offline"))
        val vm = newVm()
        vm.selectPerson(jonas)

        val s = vm.state.value
        assertEquals(jonas, s.selected)
        assertTrue(s.error!!.contains("LSF nicht erreichbar"))
        assertNull(s.schedule)
    }

    @Test
    fun `leere Eingabe sucht nicht`() {
        val vm = newVm()
        vm.setQuery("  ")
        vm.search()
        coVerify(exactly = 0) { repository.searchPersons(any()) }
    }
}
