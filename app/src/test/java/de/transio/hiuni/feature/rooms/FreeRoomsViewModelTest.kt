package de.transio.hiuni.feature.rooms

import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.search.PendingSearchSelection
import de.transio.hiuni.core.search.SearchSelectionHolder
import de.transio.hiuni.feature.rooms.data.BusySpan
import de.transio.hiuni.feature.rooms.data.Campus
import de.transio.hiuni.feature.rooms.data.FreeRoomCalculator
import de.transio.hiuni.feature.rooms.data.FreeRoomsRepository
import de.transio.hiuni.feature.rooms.data.FreeRoomsStore
import de.transio.hiuni.feature.rooms.data.LoadProgress
import de.transio.hiuni.feature.rooms.data.LsfRoom
import de.transio.hiuni.feature.rooms.data.RoomWeek
import de.transio.hiuni.feature.rooms.data.WeekSnapshot
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class FreeRoomsViewModelTest {

    private val repository = mockk<FreeRoomsRepository>(relaxed = true)
    private val store = mockk<FreeRoomsStore>(relaxed = true)
    private val campusFlow = MutableStateFlow<Campus?>(null)

    /** Donnerstag, 12.11.2026, 13:42 in Berlin. */
    private val clock = Clock.fixed(Instant.parse("2026-11-12T12:42:00Z"), ZoneId.of("Europe/Berlin"))

    private fun room(code: String, rgid: Int) = LsfRoom(rgid, code, "Seminarraum", Campus.SAMELSON)

    /** KW 46: Belegung für Donnerstag (heute) und Freitag (morgen). */
    private val snapshot = WeekSnapshot(
        campus = Campus.SAMELSON,
        weekStart = "2026-11-09",
        loadedOn = "2026-11-12",
        fetchedAt = 0,
        rooms = listOf(
            RoomWeek(
                room("SC.A.0.09", 2),
                mapOf("2026-11-12" to listOf(BusySpan(960, 1080)), "2026-11-13" to listOf(BusySpan(480, 900)))
            ),
            RoomWeek(room("SC.B.0.37", 245), mapOf("2026-11-12" to listOf(BusySpan(855, 900)))),
            RoomWeek(room("SC.A.1.02", 21), mapOf("2026-11-13" to listOf(BusySpan(1080, 1200)))),
            RoomWeek(room("SC.B.1.03", 239), mapOf("2026-11-12" to listOf(BusySpan(720, 840))))
        ),
        missing = listOf(room("SC.C.2.13", 29))
    )

    /** KW 47, am selben Tag geladen. */
    private val nextWeek = WeekSnapshot(
        campus = Campus.SAMELSON,
        weekStart = "2026-11-16",
        loadedOn = "2026-11-12",
        fetchedAt = 0,
        rooms = listOf(
            RoomWeek(room("SC.A.0.09", 2), mapOf("2026-11-17" to listOf(BusySpan(480, 1440)))),
            RoomWeek(room("SC.A.1.02", 21), emptyMap())
        )
    )

    private fun inWeek46(date: LocalDate) = date in LocalDate.of(2026, 11, 9)..LocalDate.of(2026, 11, 15)
    private fun inWeek47(date: LocalDate) = date in LocalDate.of(2026, 11, 16)..LocalDate.of(2026, 11, 22)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { store.selectedCampus } returns campusFlow
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val selection = SearchSelectionHolder()

    private fun newVm() = FreeRoomsViewModel(repository, store, clock, selection)

    @Test
    fun `ohne gemerkten Campus wird nichts geladen`() {
        val vm = newVm()
        assertNull(vm.state.value.campus)
        assertEquals(LocalDate.of(2026, 11, 12), vm.state.value.today)
        coVerify(exactly = 0) { repository.load(any(), any(), any()) }
    }

    @Test
    fun `gemerkter Campus zeigt den heutigen Stand ohne Abruf, sortiert wie die Skizze`() {
        campusFlow.value = Campus.SAMELSON
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot

        val s = newVm().state.value

        assertEquals(Campus.SAMELSON, s.campus)
        assertEquals(13 * 60 + 42, s.atMinute)
        assertEquals(listOf("SC.A.1.02", "SC.A.0.09", "SC.B.0.37"), s.result.free.map { it.room.code })
        assertEquals(listOf("SC.B.1.03"), s.result.busy.map { it.room.code })
        assertEquals(listOf("SC.C.2.13"), s.missing.map { it.code })
        coVerify(exactly = 0) { repository.load(any(), any(), any()) }
    }

    @Test
    fun `Campus waehlen ohne Stand laedt und merkt sich die Wahl`() {
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns null
        coEvery { repository.load(Campus.SAMELSON, any(), any()) } coAnswers {
            thirdArg<(LoadProgress) -> Unit>().invoke(LoadProgress(3, 9))
            AppResult.Success(snapshot)
        }
        val vm = newVm()

        vm.selectCampus(Campus.SAMELSON)

        coVerify { store.setCampus(Campus.SAMELSON) }
        coVerify(exactly = 1) { repository.load(Campus.SAMELSON, any(), any()) }
        assertFalse(vm.state.value.isLoading)
        assertEquals(snapshot, vm.state.value.snapshot)
    }

    @Test
    fun `andere Uhrzeit rechnet neu, vergangene Stunden sind nicht waehlbar`() {
        campusFlow.value = Campus.SAMELSON
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        val vm = newVm()

        assertEquals((14..20).map { it * 60 }, vm.state.value.timeOptions)
        vm.selectTime(16 * 60)
        val s = vm.state.value
        assertEquals(16 * 60, s.atMinute)
        assertEquals(listOf("SC.A.1.02", "SC.B.0.37", "SC.B.1.03"), s.result.free.map { it.room.code })
        assertEquals(listOf("SC.A.0.09"), s.result.busy.map { it.room.code })

        vm.selectTime(null)
        assertEquals(13 * 60 + 42, vm.state.value.atMinute)

        vm.selectTime(9 * 60)
        assertNull(vm.state.value.chosenMinute)
    }

    @Test
    fun `LSF erreichbar aber ohne Raeume nennt den echten Grund`() {
        coEvery { repository.cached(any(), any()) } returns null
        coEvery { repository.load(any(), any(), any()) } returns
            AppResult.Failure(de.transio.hiuni.feature.rooms.data.RoomDataException("Keine Räume für Samelsonplatz im LSF gefunden"))
        val vm = newVm()

        vm.selectCampus(Campus.SAMELSON)

        assertEquals("Keine Räume für Samelsonplatz im LSF gefunden", vm.state.value.error)
    }

    @Test
    fun `nach Mitternacht ist der Stand verworfen und als abgelaufen markiert`() {
        var now = Instant.parse("2026-11-12T12:42:00Z")
        val ticking = object : Clock() {
            override fun getZone() = ZoneId.of("Europe/Berlin")
            override fun withZone(zone: ZoneId?) = this
            override fun instant() = now
        }
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        val vm = FreeRoomsViewModel(repository, store, ticking, selection)
        vm.selectCampus(Campus.SAMELSON)
        assertFalse(vm.state.value.snapshotExpired)

        now = Instant.parse("2026-11-13T06:00:00Z")
        vm.selectTime(null) // rechnet neu, wie der Minutentakt

        assertNull(vm.state.value.snapshot)
        assertEquals(true, vm.state.value.snapshotExpired)
    }

    @Test
    fun `Neuladen hebt die Abgelaufen-Markierung auf`() {
        var now = Instant.parse("2026-11-12T12:42:00Z")
        val ticking = object : Clock() {
            override fun getZone() = ZoneId.of("Europe/Berlin")
            override fun withZone(zone: ZoneId?) = this
            override fun instant() = now
        }
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        val vm = FreeRoomsViewModel(repository, store, ticking, selection)
        vm.selectCampus(Campus.SAMELSON)
        now = Instant.parse("2026-11-13T06:00:00Z")
        vm.selectTime(null)
        coEvery { repository.load(any(), any(), any()) } returns AppResult.Success(snapshot.copy(loadedOn = "2026-11-13"))

        vm.reload()

        assertFalse(vm.state.value.snapshotExpired)
        assertEquals("2026-11-13", vm.state.value.snapshot?.loadedOn)
    }

    @Test
    fun `Fehler beim Laden zeigt eine Meldung und beendet das Laden`() {
        coEvery { repository.cached(any(), any()) } returns null
        coEvery { repository.load(any(), any(), any()) } returns AppResult.Failure(IOException("offline"))
        val vm = newVm()

        vm.selectCampus(Campus.HAUPTCAMPUS)

        val s = vm.state.value
        assertFalse(s.isLoading)
        assertEquals("LSF nicht erreichbar. Prüfe deine Verbindung und versuch es erneut.", s.error)
        assertNull(s.snapshot)
    }

    @Test
    fun `Neuladen und fehlende nachholen gehen an das Repository`() {
        campusFlow.value = Campus.SAMELSON
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        coEvery { repository.load(any(), any(), any()) } returns AppResult.Success(snapshot)
        coEvery { repository.retryMissing(any(), any(), any()) } returns AppResult.Success(snapshot.copy(missing = emptyList()))
        val vm = newVm()

        vm.retryMissing()
        coVerify(exactly = 1) { repository.retryMissing(Campus.SAMELSON, any(), any()) }
        assertEquals(emptyList<LsfRoom>(), vm.state.value.missing)

        vm.reload()
        coVerify(exactly = 1) { repository.load(Campus.SAMELSON, any(), any()) }
    }

    @Test
    fun `Uhrzeit-Optionen`() {
        assertEquals((14..20).map { it * 60 }, FreeRoomsViewModel.timeOptionsAfter(13 * 60 + 42))
        assertEquals(listOf(20 * 60), FreeRoomsViewModel.timeOptionsAfter(19 * 60))
        assertEquals(emptyList<Int>(), FreeRoomsViewModel.timeOptionsAfter(20 * 60 + 5))
    }

    @Test
    fun `Raum aus der Suche waehlt seinen Campus und zeigt ihn mit Status`() {
        campusFlow.value = Campus.HAUPTCAMPUS
        coEvery { repository.cached(Campus.HAUPTCAMPUS, any()) } returns null
        coEvery { repository.load(Campus.HAUPTCAMPUS, any(), any()) } returns AppResult.Failure(IOException("x"))
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        selection.stage(PendingSearchSelection.Room("SC.B.1.03", Campus.SAMELSON))

        val s = newVm().state.value

        assertEquals(Campus.SAMELSON, s.campus)
        assertEquals("SC.B.1.03", s.focusCode)
        assertEquals("belegt bis 14:00, danach frei", s.focusStatus)
        assertNull(selection.pending.value)
        coVerify(exactly = 0) { repository.load(Campus.SAMELSON, any(), any()) }
    }

    @Test
    fun `Raum aus der Suche im lebenden Raumfinder, Fokus laesst sich schliessen`() {
        campusFlow.value = Campus.SAMELSON
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        val vm = newVm()

        selection.stage(PendingSearchSelection.Room("SC.A.1.02", Campus.SAMELSON))
        assertEquals("SC.A.1.02", vm.state.value.focusCode)
        assertEquals("frei, heute nichts mehr", vm.state.value.focusStatus)

        vm.clearFocus()
        assertNull(vm.state.value.focusCode)
    }

    @Test
    fun `Raum ohne Stand im Speicher zeigt keinen Status`() {
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot.copy(rooms = emptyList())
        val vm = newVm()
        selection.stage(PendingSearchSelection.Room("SC.B.0.37", Campus.SAMELSON))
        assertEquals("SC.B.0.37", vm.state.value.focusCode)
        assertNull(vm.state.value.focusStatus)
    }
    // ── Kommende Tage ───────────────────────────────────────────────────

    private class TickingClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneId.of("Europe/Berlin")
        override fun withZone(zone: ZoneId?) = this
        override fun instant() = now
    }

    private fun d(iso: String) = LocalDate.parse(iso)

    @Test
    fun `Tagesauswahl - heute bis heute plus 6, Beschriftung`() {
        val vm = newVm()
        val s = vm.state.value
        assertEquals((12..18).map { d("2026-11-%02d".format(it)) }, s.dayOptions)
        assertEquals(d("2026-11-12"), s.day)
        assertTrue(s.isToday)
        assertEquals(
            listOf("Heute", "Morgen", "Sa 14.11.", "So 15.11.", "Mo 16.11.", "Di 17.11.", "Mi 18.11."),
            s.dayOptions.map { FreeRoomsViewModel.dayLabel(it, s.today) }
        )
        assertEquals("Mi 9.12.", FreeRoomsViewModel.dayLabel(d("2026-12-09"), d("2026-12-07")))
    }

    @Test
    fun `Voreinstellung der Uhrzeit an einem anderen Tag`() {
        assertEquals(14 * 60, FreeRoomsViewModel.defaultMinuteOtherDay(13 * 60 + 42))
        assertEquals(14 * 60, FreeRoomsViewModel.defaultMinuteOtherDay(13 * 60))
        assertEquals(8 * 60, FreeRoomsViewModel.defaultMinuteOtherDay(7 * 60 + 10))
        assertEquals(8 * 60, FreeRoomsViewModel.defaultMinuteOtherDay(2 * 60))
        assertEquals(20 * 60, FreeRoomsViewModel.defaultMinuteOtherDay(19 * 60 + 59))
        assertEquals(8 * 60, FreeRoomsViewModel.defaultMinuteOtherDay(20 * 60))
        assertEquals(8 * 60, FreeRoomsViewModel.defaultMinuteOtherDay(23 * 60 + 30))
    }

    @Test
    fun `Morgen in derselben Woche - kein Abruf, volle Stunden 8 bis 20, naechste Stunde vorgewaehlt`() {
        campusFlow.value = Campus.SAMELSON
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        val vm = newVm()

        vm.selectDay(d("2026-11-13"))

        val s = vm.state.value
        assertEquals(d("2026-11-13"), s.day)
        assertFalse(s.isToday)
        assertEquals((8..20).map { it * 60 }, s.timeOptions)
        assertEquals(14 * 60, s.chosenMinute)
        assertEquals(14 * 60, s.atMinute)
        // 14 Uhr am Freitag: SC.A.0.09 belegt (8 bis 15), SC.A.1.02 frei bis 18:00, Rest frei.
        assertEquals(listOf("SC.B.0.37", "SC.B.1.03", "SC.A.1.02"), s.result.free.map { it.room.code })
        assertEquals(listOf("SC.A.0.09"), s.result.busy.map { it.room.code })
        coVerify(exactly = 0) { repository.load(any(), any(), any()) }

        vm.selectTime(9 * 60)
        assertEquals(9 * 60, vm.state.value.atMinute)
        vm.selectTime(null) // kein "Jetzt" an anderen Tagen: zurück zur Voreinstellung
        assertEquals(14 * 60, vm.state.value.chosenMinute)
    }

    @Test
    fun `zurueck auf Heute gilt wieder Jetzt`() {
        campusFlow.value = Campus.SAMELSON
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        val vm = newVm()

        vm.selectDay(d("2026-11-13"))
        vm.selectDay(d("2026-11-12"))

        val s = vm.state.value
        assertTrue(s.isToday)
        assertNull(s.chosenMinute)
        assertEquals(13 * 60 + 42, s.atMinute)
        assertEquals((14..20).map { it * 60 }, s.timeOptions)
    }

    @Test
    fun `selbst gewaehlte Uhrzeit bleibt beim Tageswechsel, wenn sie dort waehlbar ist`() {
        campusFlow.value = Campus.SAMELSON
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        val vm = newVm()

        vm.selectTime(16 * 60)
        vm.selectDay(d("2026-11-13"))
        assertEquals(16 * 60, vm.state.value.chosenMinute)
        vm.selectTime(9 * 60)
        vm.selectDay(d("2026-11-12"))
        assertNull(vm.state.value.chosenMinute) // 9 Uhr ist heute vorbei
        vm.selectDay(d("2026-11-14"))
        assertEquals(9 * 60, vm.state.value.chosenMinute)
    }

    @Test
    fun `Tag in der naechsten Woche laedt diese Woche genau einmal`() {
        campusFlow.value = Campus.SAMELSON
        coEvery { repository.cached(Campus.SAMELSON, match { inWeek46(it) }) } returns snapshot
        coEvery { repository.cached(Campus.SAMELSON, match { inWeek47(it) }) } returns null
        coEvery { repository.load(Campus.SAMELSON, match { inWeek47(it) }, any()) } returns AppResult.Success(nextWeek)
        val vm = newVm()

        vm.selectDay(d("2026-11-17"))
        assertEquals(nextWeek, vm.state.value.snapshot)
        assertEquals(listOf("SC.A.1.02"), vm.state.value.result.free.map { it.room.code })
        assertEquals(
            "an diesem Tag durchgehend belegt",
            FreeRoomCalculator.statusText(vm.state.value.result.busy.single(), today = false)
        )

        vm.selectDay(d("2026-11-18"))
        vm.selectDay(d("2026-11-16"))
        coVerify(exactly = 1) { repository.load(any(), any(), any()) }

        vm.selectDay(d("2026-11-13"))
        assertEquals(snapshot, vm.state.value.snapshot)
        coVerify(exactly = 1) { repository.load(any(), any(), any()) }
    }

    @Test
    fun `fehlt die Woche, ist kein Raum frei`() {
        campusFlow.value = Campus.SAMELSON
        coEvery { repository.cached(Campus.SAMELSON, match { inWeek46(it) }) } returns snapshot
        coEvery { repository.cached(Campus.SAMELSON, match { inWeek47(it) }) } returns null
        coEvery { repository.load(Campus.SAMELSON, any(), any()) } returns AppResult.Failure(IOException("offline"))
        val vm = newVm()

        vm.selectDay(d("2026-11-16"))

        val s = vm.state.value
        assertNull(s.snapshot)
        assertTrue(s.result.free.isEmpty())
        assertEquals("LSF nicht erreichbar. Prüfe deine Verbindung und versuch es erneut.", s.error)
    }

    @Test
    fun `Neuladen und fehlende nachholen gelten der Woche des gewaehlten Tages`() {
        campusFlow.value = Campus.SAMELSON
        coEvery { repository.cached(Campus.SAMELSON, match { inWeek46(it) }) } returns snapshot
        coEvery { repository.cached(Campus.SAMELSON, match { inWeek47(it) }) } returns nextWeek
        coEvery { repository.load(any(), any(), any()) } returns AppResult.Success(nextWeek)
        coEvery { repository.retryMissing(any(), any(), any()) } returns AppResult.Success(nextWeek)
        val vm = newVm()

        vm.selectDay(d("2026-11-17"))
        vm.reload()
        vm.retryMissing()

        coVerify(exactly = 1) { repository.load(Campus.SAMELSON, d("2026-11-17"), any()) }
        coVerify(exactly = 1) { repository.retryMissing(Campus.SAMELSON, d("2026-11-17"), any()) }
    }

    @Test
    fun `um Mitternacht verschiebt sich Heute, Morgen wird Heute mit Jetzt`() {
        val ticking = TickingClock(Instant.parse("2026-11-12T12:42:00Z"))
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        val vm = FreeRoomsViewModel(repository, store, ticking, selection)
        vm.selectCampus(Campus.SAMELSON)
        vm.selectDay(d("2026-11-13"))

        ticking.now = Instant.parse("2026-11-13T06:00:00Z") // 7:00 Uhr am Freitag
        vm.selectTime(null) // rechnet neu, wie der Minutentakt

        val s = vm.state.value
        assertEquals(d("2026-11-13"), s.today)
        assertEquals(d("2026-11-13"), s.day)
        assertTrue(s.isToday)
        assertNull(s.chosenMinute)
        assertEquals((13..19).map { d("2026-11-%02d".format(it)) }, s.dayOptions)
        assertNull(s.snapshot)
        assertTrue(s.snapshotExpired)
    }

    @Test
    fun `gewaehlter Tag in der Vergangenheit faellt auf Heute zurueck`() {
        val ticking = TickingClock(Instant.parse("2026-11-12T12:42:00Z"))
        val vm = FreeRoomsViewModel(repository, store, ticking, selection)
        vm.selectDay(d("2026-11-13"))

        ticking.now = Instant.parse("2026-11-14T09:00:00Z")
        vm.selectTime(null)

        assertEquals(d("2026-11-14"), vm.state.value.day)
        assertTrue(vm.state.value.isToday)
    }

    @Test
    fun `Raum aus der Suche bleibt beim Tageswechsel im Fokus mit dem Status des Tages`() {
        campusFlow.value = Campus.SAMELSON
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        val vm = newVm()
        selection.stage(PendingSearchSelection.Room("SC.A.1.02", Campus.SAMELSON))
        assertEquals("frei, heute nichts mehr", vm.state.value.focusStatus)

        vm.selectDay(d("2026-11-13"))

        assertEquals("SC.A.1.02", vm.state.value.focusCode)
        assertEquals("frei bis 18:00", vm.state.value.focusStatus)
        vm.selectTime(19 * 60)
        assertEquals("belegt bis 20:00, danach frei", vm.state.value.focusStatus)
        vm.selectTime(20 * 60)
        assertEquals("frei, an diesem Tag nichts mehr", vm.state.value.focusStatus)
    }

    @Test
    fun `Raum aus der Suche bei gewaehltem Tag zeigt den Status fuer diesen Tag`() {
        campusFlow.value = Campus.HAUPTCAMPUS
        coEvery { repository.cached(Campus.HAUPTCAMPUS, any()) } returns null
        coEvery { repository.load(Campus.HAUPTCAMPUS, any(), any()) } returns AppResult.Failure(IOException("x"))
        coEvery { repository.cached(Campus.SAMELSON, any()) } returns snapshot
        val vm = newVm()
        vm.selectDay(d("2026-11-13"))

        selection.stage(PendingSearchSelection.Room("SC.A.0.09", Campus.SAMELSON))

        val s = vm.state.value
        assertEquals(Campus.SAMELSON, s.campus)
        assertEquals(d("2026-11-13"), s.day)
        assertEquals("belegt bis 15:00, danach frei", s.focusStatus)
    }
}
