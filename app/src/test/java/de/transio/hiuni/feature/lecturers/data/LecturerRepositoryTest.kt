package de.transio.hiuni.feature.lecturers.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import de.transio.hiuni.core.common.AppResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class LecturerRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var store: LecturerScheduleStore
    private val source = FakeSource()

    /** Montag, 07.12.2026, 11:00 in Berlin. */
    private var clock: Clock = Clock.fixed(Instant.parse("2026-12-07T10:00:00Z"), ZoneId.of("Europe/Berlin"))

    private val erika = LsfPerson(1001, "Prof. Dr. Erika Mustermann")

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/lehrende/$name")).bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun repo() = LecturerRepository(source, store, clock)

    @Before
    fun setUp() {
        val file = tmp.newFile("lecturers.preferences_pb")
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = CoroutineScope(dispatcher), produceFile = { file })
        store = LecturerScheduleStore(dataStore, Json)
        source.courseList = fixture("kursliste.html")
        // Kursliste: 125697, 125698 (Vorlesungs-Detailseite), 124693 (Tutorien, Lehrperson 2002).
        source.details[125697L] = fixture("veranstaltung_vorlesung.html")
        source.details[125698L] = fixture("veranstaltung_ohne_termine.html")
        source.details[124693L] = fixture("veranstaltung_tutorien.html")
        source.ics = fixture("gruppe_vorlesung.ics")
    }

    @Test
    fun `laedt das aktuelle Semester und laesst Termine anderer Lehrpersonen weg`() = runTest(dispatcher) {
        val schedule = (repo().loadSchedule(erika) as AppResult.Success).data

        assertEquals(listOf("1001:20262"), source.courseListRequests)
        assertEquals("WiSe 2026/27", schedule.semesterLabel)
        assertEquals(3, schedule.courseCount)
        // Nur die Vorlesung liefert Termine; die Tutorien nennen Lehrperson 2002.
        assertEquals(2, schedule.terms.size)
        assertTrue(schedule.terms.all { it.courseTitle == "Welcome Event" })
        assertEquals(1, source.icsRequests.get())
        assertTrue(schedule.missingCourses.isEmpty())
    }

    @Test
    fun `Tutorien zaehlen fuer die eingetragene Lehrperson`() = runTest(dispatcher) {
        val tutor = LsfPerson(2002, "Tutor")
        val schedule = (repo().loadSchedule(tutor) as AppResult.Success).data
        // Vorlesung (leere Spalte) plus beide Tutorien-Gruppen.
        assertEquals(1 + 2, source.icsRequests.get())
        assertTrue(schedule.terms.isNotEmpty())
    }

    @Test
    fun `fehlende Veranstaltung fehlt nur selbst`() = runTest(dispatcher) {
        source.failingDetails += 124693L
        val schedule = (repo().loadSchedule(erika) as AppResult.Success).data
        assertEquals(listOf("Seminar: Engineering Interactive Applications (Human-Computer Interaction)"), schedule.missingCourses)
        assertEquals(2, schedule.terms.size)
    }

    @Test
    fun `scheitern alle Veranstaltungen, ist das ein Fehler`() = runTest(dispatcher) {
        source.failingDetails += listOf(125697L, 125698L, 124693L)
        assertTrue(repo().loadSchedule(erika) is AppResult.Failure)
    }

    @Test
    fun `hoechstens vier Abrufe gleichzeitig`() = runTest(dispatcher) {
        val many = (1..10).joinToString("\n") { i ->
            """<tr><td>$i</td><td><a href="x?publishid=${900 + i}&amp;publishSubDir=veranstaltung">K$i</a></td><td>Vorlesung</td></tr>"""
        }
        source.courseList = """<table summary="Übersicht über alle Veranstaltungen">$many</table>"""
        (901L..910L).forEach { source.details[it] = fixture("veranstaltung_vorlesung.html") }
        source.detailDelayMs = 50
        repo().loadSchedule(erika)
        assertTrue("max parallel ${source.maxParallel.get()}", source.maxParallel.get() <= 4)
        assertEquals(10, source.detailRequests.get())
    }

    @Test
    fun `Plan gilt fuer den Tag und kommt danach nicht mehr aus dem Speicher`() = runTest(dispatcher) {
        repo().loadSchedule(erika)
        assertEquals("2026-12-07", repo().cached(erika)?.date)
        clock = Clock.fixed(Instant.parse("2026-12-08T07:00:00Z"), ZoneId.of("Europe/Berlin"))
        assertNull(repo().cached(erika))
    }

    @Test
    fun `Personensuche sortiert exakte Nachnamen und aktuelle Mitglieder nach vorn`() = runTest(dispatcher) {
        source.personSearch = fixture("personensuche.html")
        val persons = (repo().searchPersons("Mustermann") as AppResult.Success).data
        assertEquals(listOf(6923, 8386, 4034, 4476), source.personSearch.let { LsfPersonSearchParser.parse(it).persons.map { p -> p.pid } })
        // Jonas und Erika heißen exakt Mustermann; Maria ist ehemaliges Mitglied.
        assertEquals(listOf(6923, 8386, 4476, 4034), persons.map { it.pid })
    }

    private class FakeSource : LsfLecturerSource {
        var personSearch = ""
        var courseList = ""
        val details = mutableMapOf<Long, String>()
        val failingDetails = mutableSetOf<Long>()
        var ics = ""
        var detailDelayMs = 0L
        val courseListRequests = mutableListOf<String>()
        val detailRequests = AtomicInteger(0)
        val icsRequests = AtomicInteger(0)
        private val running = AtomicInteger(0)
        val maxParallel = AtomicInteger(0)

        override suspend fun fetchPersonSearch(lastName: String) = personSearch

        override suspend fun fetchCourseList(pid: Int, semesterCode: String): String {
            courseListRequests += "$pid:$semesterCode"
            return courseList
        }

        override suspend fun fetchCourseDetail(publishId: Long): String {
            detailRequests.incrementAndGet()
            val now = running.incrementAndGet()
            maxParallel.updateAndGet { maxOf(it, now) }
            try {
                if (detailDelayMs > 0) delay(detailDelayMs)
                if (publishId in failingDetails) throw IOException("kaputt")
                return details[publishId] ?: throw IOException("unbekannt")
            } finally {
                running.decrementAndGet()
            }
        }

        override suspend fun fetchIcs(url: String): String {
            icsRequests.incrementAndGet()
            return ics
        }
    }
}
