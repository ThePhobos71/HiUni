package de.transio.hiuni.feature.rooms.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import de.transio.hiuni.core.common.AppResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class FreeRoomsRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var store: FreeRoomsStore
    private val source = FakeSource()

    /** Donnerstag, 12.11.2026, 13:42 in Berlin. */
    private var clock: Clock = Clock.fixed(Instant.parse("2026-11-12T12:42:00Z"), ZoneId.of("Europe/Berlin"))

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/raumfinder/$name")).bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun repo() = FreeRoomsRepository(source, store, clock)

    @Before
    fun setUp() {
        val file = tmp.newFile("rooms.preferences_pb")
        dataStore = PreferenceDataStoreFactory.create(scope = CoroutineScope(dispatcher), produceFile = { file })
        store = FreeRoomsStore(dataStore, Json)
        source.roomList = fixture("raumliste.html")
        // SC.A.0.09 (rgid 2) hat Termine, SC.B.0.37 (rgid 245) ist leer.
        source.plans[2] = fixture("raumplan_woche.html")
        source.plans[245] = fixture("raumplan_leer.html")
        source.ics = fixture("sc_a_1_19_kw46.ics")
    }

    private fun d(iso: String) = LocalDate.parse(iso)
    private fun at(instant: String) {
        clock = Clock.fixed(Instant.parse(instant), ZoneId.of("Europe/Berlin"))
    }

    @Test
    fun `laedt nur Raeume des Campus, wertet die ganze Woche aus und fragt sie einmal an`() = runTest(dispatcher) {
        val progress = mutableListOf<LoadProgress>()
        val result = repo().load(Campus.SAMELSON, d("2026-11-12")) { progress += it }

        val snap = (result as AppResult.Success).data
        assertEquals("2026-11-09", snap.weekStart)
        assertEquals("2026-11-12", snap.loadedOn)
        assertEquals(listOf("SC.A.0.09", "SC.B.0.37"), snap.rooms.map { it.room.code })
        val thursday = snap.roomsOn(d("2026-11-12"))!!
        assertEquals(
            listOf(BusySpan(540, 600), BusySpan(660, 720), BusySpan(780, 840), BusySpan(960, 1080)),
            thursday.first { it.room.rgid == 2 }.busy
        )
        assertEquals(emptyList<BusySpan>(), thursday.first { it.room.rgid == 245 }.busy)
        // Mittwoch derselben Woche aus demselben Export: Serie plus Einzeltermin.
        assertEquals(listOf(BusySpan(600, 840)), snap.roomsOn(d("2026-11-11"))!!.first { it.room.rgid == 2 }.busy)
        assertEquals(emptyList<BusySpan>(), snap.roomsOn(d("2026-11-15"))!!.first { it.room.rgid == 2 }.busy)
        assertEquals(listOf("46_2026", "46_2026"), source.requestedWeeks)
        assertEquals(LoadProgress(0, 2), progress.first())
        assertEquals(LoadProgress(2, 2), progress.last())
    }

    @Test
    fun `ausserhalb der geladenen Woche gibt es keine Belegung, also nie falsch frei`() = runTest(dispatcher) {
        val snap = (repo().load(Campus.SAMELSON, d("2026-11-12")) as AppResult.Success).data
        assertNull(snap.roomsOn(d("2026-11-08")))
        assertNull(snap.roomsOn(d("2026-11-16")))
    }

    @Test
    fun `anderer Tag derselben Woche kommt ohne neuen Abruf aus dem Speicher`() = runTest(dispatcher) {
        repo().load(Campus.SAMELSON, d("2026-11-12"))
        val calls = source.calls.get()

        assertEquals("2026-11-09", repo().cached(Campus.SAMELSON, d("2026-11-13"))?.weekStart)
        assertEquals("2026-11-09", repo().cached(Campus.SAMELSON, d("2026-11-15"))?.weekStart)
        assertNull(repo().cached(Campus.SAMELSON, d("2026-11-16")))
        assertEquals(calls, source.calls.get())
    }

    @Test
    fun `Tag in der naechsten Woche laedt diese Woche und behaelt die aktuelle`() = runTest(dispatcher) {
        repo().load(Campus.SAMELSON, d("2026-11-12"))
        source.requestedWeeks.clear()

        val next = (repo().load(Campus.SAMELSON, d("2026-11-17")) as AppResult.Success).data

        assertEquals(listOf("47_2026", "47_2026"), source.requestedWeeks)
        assertEquals("2026-11-16", next.weekStart)
        assertEquals("2026-11-16", repo().cached(Campus.SAMELSON, d("2026-11-22"))?.weekStart)
        assertEquals("2026-11-09", repo().cached(Campus.SAMELSON, d("2026-11-12"))?.weekStart)
    }

    @Test
    fun `Stand gilt bis Tagesende und kommt danach nicht mehr aus dem Speicher`() = runTest(dispatcher) {
        repo().load(Campus.SAMELSON, d("2026-11-12"))
        repo().load(Campus.SAMELSON, d("2026-11-18"))
        val calls = source.calls.get()
        assertEquals("2026-11-12", repo().cached(Campus.SAMELSON, d("2026-11-12"))?.loadedOn)
        assertEquals(calls, source.calls.get())

        at("2026-11-12T22:59:00Z")
        assertEquals("2026-11-12", repo().cached(Campus.SAMELSON, d("2026-11-13"))?.loadedOn)

        at("2026-11-12T23:01:00Z")
        assertNull(repo().cached(Campus.SAMELSON, d("2026-11-13")))
        assertNull(repo().cached(Campus.SAMELSON, d("2026-11-18")))
    }

    @Test
    fun `Jahreswechsel - Woche 53 und Woche 1 mit LSF-Schluessel und Montag`() = runTest(dispatcher) {
        at("2026-12-31T09:00:00Z")
        val week53 = (repo().load(Campus.SAMELSON, d("2027-01-01")) as AppResult.Success).data
        assertEquals("2026-12-28", week53.weekStart)
        assertEquals(setOf("53_2026"), source.requestedWeeks.toSet())
        assertEquals("2026-12-28", repo().cached(Campus.SAMELSON, d("2026-12-31"))?.weekStart)
        assertEquals("2026-12-28", repo().cached(Campus.SAMELSON, d("2027-01-03"))?.weekStart)

        source.requestedWeeks.clear()
        val week1 = (repo().load(Campus.SAMELSON, d("2027-01-04")) as AppResult.Success).data
        assertEquals("2027-01-04", week1.weekStart)
        assertEquals(setOf("1_2027"), source.requestedWeeks.toSet())
        // Montag 28.12. fällt per EXDATE aus, Montag 4.1. findet statt.
        assertEquals(emptyList<BusySpan>(), week53.roomsOn(d("2026-12-28"))!!.first { it.room.rgid == 2 }.busy)
        assertEquals(
            listOf(BusySpan(540, 720), BusySpan(960, 1080)),
            week1.roomsOn(d("2027-01-04"))!!.first { it.room.rgid == 2 }.busy
        )
    }

    @Test
    fun `alter Stand im bisherigen Format wird still verworfen`() = runTest(dispatcher) {
        val legacy = """{"campus":"SAMELSON","date":"2026-11-12","fetchedAt":1,""" +
            """"rooms":[{"room":{"rgid":2,"code":"SC.A.0.09","type":"Seminarraum","campus":"SAMELSON"},""" +
            """"busy":[{"startMinute":0,"endMinute":1440}]}],"missing":[]}"""
        dataStore.edit {
            it[stringPreferencesKey("rooms_snapshot_SAMELSON")] = legacy
            it[stringPreferencesKey("rooms_snapshot_HAUPTCAMPUS")] = legacy.replace("SAMELSON", "HAUPTCAMPUS")
        }

        assertNull(repo().cached(Campus.SAMELSON, d("2026-11-12")))
        assertEquals(emptyList<WeekSnapshot>(), store.weeks(Campus.SAMELSON))

        val loaded = (repo().load(Campus.SAMELSON, d("2026-11-12")) as AppResult.Success).data
        assertEquals(loaded, repo().cached(Campus.SAMELSON, d("2026-11-12")))
        // Der unlesbare Stand des anderen Campus wird beim Speichern mit aufgeräumt.
        assertNull(dataStore.data.first()[stringPreferencesKey("rooms_snapshot_HAUPTCAMPUS")])
    }

    @Test
    fun `Teilfehler - geladene Raeume bleiben, fehlende werden benannt und einzeln nachgeholt`() = runTest(dispatcher) {
        source.failing += 245
        val first = (repo().load(Campus.SAMELSON, d("2026-11-12")) as AppResult.Success).data
        assertEquals(listOf("SC.A.0.09"), first.rooms.map { it.room.code })
        assertEquals(listOf("SC.B.0.37"), first.missing.map { it.code })

        source.failing.clear()
        source.requestedRooms.clear()
        source.requestedWeeks.clear()
        val second = (repo().retryMissing(Campus.SAMELSON, d("2026-11-14")) as AppResult.Success).data
        assertEquals(listOf(245), source.requestedRooms)
        assertEquals(listOf("46_2026"), source.requestedWeeks)
        assertEquals(listOf("SC.A.0.09", "SC.B.0.37"), second.rooms.map { it.room.code })
        assertTrue(second.missing.isEmpty())
        assertEquals(second, repo().cached(Campus.SAMELSON, d("2026-11-12")))
    }

    @Test
    fun `fehlende nachholen ohne Stand der Woche laedt diese Woche voll`() = runTest(dispatcher) {
        repo().load(Campus.SAMELSON, d("2026-11-12"))
        source.requestedWeeks.clear()

        repo().retryMissing(Campus.SAMELSON, d("2026-11-17"))

        assertEquals(listOf("47_2026", "47_2026"), source.requestedWeeks)
    }

    @Test
    fun `alles fehlgeschlagen ist ein Fehler und laesst den alten Stand stehen`() = runTest(dispatcher) {
        repo().load(Campus.SAMELSON, d("2026-11-12"))
        val before = repo().cached(Campus.SAMELSON, d("2026-11-12"))
        source.failing += listOf(2, 245)
        at("2026-11-12T13:30:00Z")

        val result = repo().load(Campus.SAMELSON, d("2026-11-12"))
        assertTrue(result is AppResult.Failure)
        assertEquals(before, repo().cached(Campus.SAMELSON, d("2026-11-12")))
    }

    @Test
    fun `erreichbare Raumliste ohne Raeume ist ein Datenfehler, kein Verbindungsfehler`() = runTest(dispatcher) {
        source.roomList = "<html><body>nichts</body></html>"

        val result = repo().load(Campus.SAMELSON, d("2026-11-12"))

        assertTrue((result as AppResult.Failure).error is RoomDataException)
    }

    @Test
    fun `Raumliste nicht erreichbar ist ein Fehler`() = runTest(dispatcher) {
        source.roomListFails = true
        assertTrue(repo().load(Campus.SAMELSON, d("2026-11-12")) is AppResult.Failure)
        assertNull(repo().cached(Campus.SAMELSON, d("2026-11-12")))
    }

    @Test
    fun `hoechstens vier Abrufe gleichzeitig`() = runTest(dispatcher) {
        val many = (1..10).joinToString("\n") { i ->
            """<a class="regular" href="rds?raum.rgid=${1000 + i}&x=1">SC.Z.0.$i (Seminarraum) -</a>"""
        }
        source.roomList = "<html><body>$many</body></html>"
        (1..10).forEach { source.plans[1000 + it] = fixture("raumplan_leer.html") }
        source.planDelayMs = 50

        val snap = (repo().load(Campus.SAMELSON, d("2026-11-12")) as AppResult.Success).data
        assertEquals(10, snap.rooms.size)
        assertEquals(FreeRoomsRepository.MAX_PARALLEL, source.maxConcurrent)
    }

    @Test
    fun `gemerkter Campus und Aufraeumen alter Staende`() = runTest(dispatcher) {
        assertNull(store.selectedCampus.first())
        store.setCampus(Campus.HAUPTCAMPUS)
        assertEquals(Campus.HAUPTCAMPUS, store.selectedCampus.first())

        store.saveWeek(WeekSnapshot(Campus.HAUPTCAMPUS, "2026-11-09", "2026-11-11", 0, emptyList()))
        store.saveWeek(WeekSnapshot(Campus.SAMELSON, "2026-11-16", "2026-11-11", 0, emptyList()))
        store.saveWeek(WeekSnapshot(Campus.SAMELSON, "2026-11-09", "2026-11-12", 0, emptyList()))
        assertEquals(emptyList<WeekSnapshot>(), store.weeks(Campus.HAUPTCAMPUS))
        // Die Woche vom Vortag fliegt raus, die heutige bleibt.
        assertEquals(listOf("2026-11-09"), store.weeks(Campus.SAMELSON).map { it.weekStart })

        store.saveWeek(WeekSnapshot(Campus.SAMELSON, "2026-11-16", "2026-11-12", 0, emptyList()))
        store.saveWeek(WeekSnapshot(Campus.SAMELSON, "2026-11-09", "2026-11-12", 5, emptyList()))
        assertEquals(
            listOf("2026-11-09" to 5L, "2026-11-16" to 0L),
            store.weeks(Campus.SAMELSON).map { it.weekStart to it.fetchedAt }.sortedBy { it.first }
        )
    }

    @Test
    fun `LSF-Wochenschluessel nach ISO ohne fuehrende Null`() {
        assertEquals("46_2026", FreeRoomsRepository.lsfWeek(LocalDate.of(2026, 11, 12)))
        assertEquals("53_2026", FreeRoomsRepository.lsfWeek(LocalDate.of(2027, 1, 1)))
        assertEquals("1_2027", FreeRoomsRepository.lsfWeek(LocalDate.of(2027, 1, 4)))
    }

    @Test
    fun `Laden im Raumfinder legt die ganze Raumliste fuer die Suche ab`() = runTest(dispatcher) {
        repo().load(Campus.SAMELSON, d("2026-11-12"))
        val cached = store.roomList.first()
        assertEquals(7, cached?.rooms?.size)
        assertTrue(cached!!.rooms.any { it.campus == Campus.HAUPTCAMPUS })
    }

    @Test
    fun `Raumliste fuer die Suche wird nur geholt, wenn sie fehlt oder alt ist`() = runTest(dispatcher) {
        val directory = RoomDirectory(source, store, clock)
        directory.refreshIfStale()
        directory.refreshIfStale()
        assertEquals(1, source.calls.get())
        assertEquals(7, directory.rooms.first().size)

        clock = Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneId.of("Europe/Berlin"))
        RoomDirectory(source, store, clock).refreshIfStale()
        assertEquals(2, source.calls.get())
    }

    @Test
    fun `Raumliste fuer die Suche uebersteht Offline`() = runTest(dispatcher) {
        source.roomListFails = true
        val directory = RoomDirectory(source, store, clock)
        directory.refreshIfStale()
        assertTrue(directory.rooms.first().isEmpty())
    }

    private class FakeSource : LsfRoomSource {
        var roomList = ""
        var roomListFails = false
        val plans = mutableMapOf<Int, String>()
        var ics = ""
        val failing = mutableSetOf<Int>()
        val requestedWeeks = mutableListOf<String>()
        val requestedRooms = mutableListOf<Int>()
        val calls = AtomicInteger(0)
        var planDelayMs = 0L
        private var concurrent = 0
        var maxConcurrent = 0

        override suspend fun fetchRoomList(): String {
            calls.incrementAndGet()
            if (roomListFails) throw IOException("offline")
            return roomList
        }

        override suspend fun fetchWeekPlan(rgid: Int, week: String): String {
            calls.incrementAndGet()
            requestedWeeks += week
            requestedRooms += rgid
            concurrent++
            maxConcurrent = maxOf(maxConcurrent, concurrent)
            try {
                if (planDelayMs > 0) delay(planDelayMs)
                if (rgid in failing) throw IOException("HTTP 503")
                return plans[rgid] ?: throw IOException("unbekannt")
            } finally {
                concurrent--
            }
        }

        override suspend fun fetchText(url: String): String {
            calls.incrementAndGet()
            return ics
        }
    }
}
