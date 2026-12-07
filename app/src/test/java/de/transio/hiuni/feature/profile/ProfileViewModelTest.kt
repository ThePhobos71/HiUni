package de.transio.hiuni.feature.profile

import de.transio.hiuni.core.auth.CasSession
import de.transio.hiuni.core.auth.CasState
import de.transio.hiuni.core.auth.UserProfile
import de.transio.hiuni.core.datastore.SettingsDataStore
import de.transio.hiuni.feature.grades.data.GradesRepository
import de.transio.hiuni.feature.grades.data.GradesSummaryEntity
import de.transio.hiuni.feature.learnweb.data.LearnwebCourse
import de.transio.hiuni.feature.learnweb.data.LearnwebRepository
import de.transio.hiuni.feature.lsf.data.ExamEntity
import de.transio.hiuni.feature.lsf.data.LsfExamsRepository
import de.transio.hiuni.feature.rooms.data.Campus
import de.transio.hiuni.feature.rooms.data.FreeRoomsStore
import de.transio.hiuni.feature.todos.data.TodosRepository
import de.transio.hiuni.navigation.Destination
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileViewModelTest {

    // Basisklasse vor den Unterobjekten laden, siehe ProfileGrouping.initDestinationsFirst.
    private val allDestinations = Destination.all

    private val zone = ZoneId.of("Europe/Berlin")
    /** Montag, 07.12.2026, 10:00 in Berlin. */
    private val clock: Clock = Clock.fixed(Instant.parse("2026-12-07T09:00:00Z"), zone)
    private val today = LocalDate.of(2026, 12, 7)

    private val casSession = mockk<CasSession>(relaxed = true)
    private val settings = mockk<SettingsDataStore>(relaxed = true)
    private val gradesRepository = mockk<GradesRepository>(relaxed = true)
    private val examsRepository = mockk<LsfExamsRepository>(relaxed = true)
    private val todosRepository = mockk<TodosRepository>(relaxed = true)
    private val learnwebRepository = mockk<LearnwebRepository>(relaxed = true)
    private val freeRoomsStore = mockk<FreeRoomsStore>(relaxed = true)

    private val casState = MutableStateFlow<CasState>(CasState.NeedsLogin)
    private val profile = MutableStateFlow(UserProfile.EMPTY)
    private val navOrder = MutableStateFlow("")
    private val mensaId = MutableStateFlow(150)
    private val summary = MutableStateFlow<GradesSummaryEntity?>(null)
    private val exams = MutableStateFlow<List<ExamEntity>>(emptyList())
    private val openTodos = MutableStateFlow(0)
    private val learnwebCourses = MutableStateFlow<List<LearnwebCourse>>(emptyList())
    private val campus = MutableStateFlow<Campus?>(null)

    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { casSession.state } returns casState
        every { casSession.profile } returns profile
        every { settings.navigationOrder } returns navOrder
        every { settings.mensaLocationId } returns mensaId
        every { gradesRepository.observeSummary() } returns summary
        every { examsRepository.observeUpcoming(any()) } returns exams
        every { todosRepository.observeOpenCount() } returns openTodos
        every { learnwebRepository.observeCourses() } returns learnwebCourses
        every { freeRoomsStore.selectedCampus } returns campus
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newVm() = ProfileViewModel(
        casSession, settings, gradesRepository, examsRepository,
        todosRepository, learnwebRepository, freeRoomsStore, clock
    )

    private fun exam(date: LocalDate?) = ExamEntity(
        veranstaltungsNumber = "5395",
        pruefungstext = "Klausur",
        moduleName = "Modul",
        parentModule = null,
        examDate = date,
        examTime = null,
        rooms = emptyList(),
        semester = "WiSe 26/27",
        semesterCode = "20262",
        registrationDate = null,
        cancellationDeadline = null,
        pruefer = null,
        courseId = null
    )

    private fun ProfileUiState.row(dest: Destination): ProfileRow? =
        sections.flatMap { it.rows }.firstOrNull { it.destination == dest }

    private fun ProfileUiState.destinations(): List<Destination> =
        sections.flatMap { it.rows }.map { it.destination }

    @Test
    fun `Tabs der unteren Leiste werden ausgeblendet und folgen der Einstellung`() = runTest(dispatcher) {
        val vm = newVm()
        backgroundScope.launch { vm.state.collect {} }

        // Leere Einstellung heißt Standard-Tabs.
        var shown = vm.state.value.destinations()
        for (dest in Destination.defaultPrimary) assertFalse(dest.route, dest in shown)
        assertTrue(Destination.Grades in shown)

        navOrder.value = "home,grades,settings"
        shown = vm.state.value.destinations()
        assertFalse(Destination.Grades in shown)
        assertTrue(Destination.Settings in shown)
        assertTrue(Destination.Calendar in shown)
        assertTrue(Destination.Mensa in shown)
        assertFalse(Destination.Home in shown)
        assertFalse(Destination.Profile in shown)
    }

    @Test
    fun `Live-Infos werden bei Anmeldung aus den lokalen Flows befuellt`() = runTest(dispatcher) {
        casState.value = CasState.Authenticated("abc", Instant.EPOCH)
        summary.value = GradesSummaryEntity(gpa = 2.1, weightedLp = 100, totalLp = 120, fetchedAt = 0)
        exams.value = listOf(exam(today.plusDays(42)))
        openTodos.value = 3
        learnwebCourses.value = List(14) { mockk(relaxed = true) }
        campus.value = Campus.SAMELSON
        navOrder.value = "home,calendar,email"

        val vm = newVm()
        backgroundScope.launch { vm.state.collect {} }
        val state = vm.state.value

        assertTrue(state.isAuthenticated)
        assertEquals(ProfileRow(Destination.Grades, "Schnitt 2,1", isLive = true), state.row(Destination.Grades))
        assertEquals("nächste in 42 Tagen", state.row(Destination.Exams)?.info)
        assertEquals("3 offene", state.row(Destination.Todos)?.info)
        assertEquals("14 Kurse", state.row(Destination.Learnweb)?.info)
        assertEquals("Samelsonplatz", state.row(Destination.Rooms)?.info)
        assertEquals(ProfileRow(Destination.Mensa, "Uni Hildesheim", isLive = true), state.row(Destination.Mensa))

        // Änderungen an den Quellen kommen ohne neues ViewModel an.
        openTodos.value = 0
        exams.value = listOf(exam(today.plusDays(1)))
        assertEquals("keine offenen", vm.state.value.row(Destination.Todos)?.info)
        assertEquals("nächste morgen", vm.state.value.row(Destination.Exams)?.info)
    }

    @Test
    fun `ohne Anmeldung zeigen anmeldepflichtige Zeilen nur den ruhigen Untertitel`() = runTest(dispatcher) {
        summary.value = GradesSummaryEntity(gpa = 2.1, weightedLp = 100, totalLp = 120, fetchedAt = 0)
        exams.value = listOf(exam(today.plusDays(42)))
        learnwebCourses.value = List(14) { mockk(relaxed = true) }
        openTodos.value = 2

        val vm = newVm()
        backgroundScope.launch { vm.state.collect {} }
        val state = vm.state.value

        assertFalse(state.isAuthenticated)
        val grades = state.row(Destination.Grades)!!
        assertFalse(grades.isLive)
        assertEquals(ProfileInfoText.fallback(Destination.Grades), grades.info)
        assertFalse(state.row(Destination.Exams)!!.isLive)
        assertFalse(state.row(Destination.Learnweb)!!.isLive)
        // Aufgaben sind rein lokal und zählen auch ohne Anmeldung.
        assertEquals("2 offene", state.row(Destination.Todos)?.info)
    }

    @Test
    fun `fehlende Daten ergeben keine 0 und keinen Strich`() = runTest(dispatcher) {
        casState.value = CasState.Authenticated("abc", Instant.EPOCH)
        exams.value = listOf(exam(null))

        val vm = newVm()
        backgroundScope.launch { vm.state.collect {} }
        val rows = vm.state.value.sections.flatMap { it.rows }

        assertFalse(vm.state.value.row(Destination.Grades)!!.isLive)
        assertFalse(vm.state.value.row(Destination.Exams)!!.isLive)
        assertFalse(vm.state.value.row(Destination.Learnweb)!!.isLive)
        assertNull(vm.state.value.row(Destination.Lecturers)!!.info)
        for (row in rows) {
            val info = row.info ?: continue
            assertFalse(info, info.startsWith("0"))
            assertFalse(info, info == "—" || info == "–" || info == "-")
        }
    }
}
