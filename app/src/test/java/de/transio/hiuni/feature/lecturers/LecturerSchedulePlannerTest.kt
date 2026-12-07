package de.transio.hiuni.feature.lecturers

import de.transio.hiuni.feature.lecturers.LecturerSchedulePlanner.NowStatus
import de.transio.hiuni.feature.lecturers.data.LecturerTerm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * `gruppe_vorlesung.ics` ist ein echter Gruppen-iCal (2026-12-07). `gruppe_tutorium.ics`
 * ist aus einem echten Export abgeleitet: Montags-Termin auf 14-täglich gesetzt, ein
 * Einzeltermin am 10.12.
 */
class LecturerSchedulePlannerTest {

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/lehrende/$name")) { "Fixture $name fehlt" }
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

    private val vorlesung: List<LecturerTerm> =
        LecturerSchedulePlanner.termsFromIcs(fixture("gruppe_vorlesung.ics"), "HCI", "Vorlesung", keepTerminIds = null)
    private val tutorium: List<LecturerTerm> =
        LecturerSchedulePlanner.termsFromIcs(
            fixture("gruppe_tutorium.ics"), "Lineare Algebra (Tutorium)", "Tutorium",
            keepTerminIds = setOf("322196", "323628")
        )
    private val all = vorlesung + tutorium

    @Test
    fun `aktuelles Semester in LSF-Schreibweise und als Code`() {
        assertEquals(LsfSemester("20262", "WiSe 2026/27"), LsfSemester.current(LocalDate.of(2026, 12, 7)))
        assertEquals(LsfSemester("20262", "WiSe 2026/27"), LsfSemester.current(LocalDate.of(2027, 3, 31)))
        assertEquals(LsfSemester("20261", "SoSe 2026"), LsfSemester.current(LocalDate.of(2026, 4, 1)))
        assertEquals(LsfSemester("20261", "SoSe 2026"), LsfSemester.current(LocalDate.of(2026, 9, 30)))
        assertEquals(LsfSemester("20262", "WiSe 2026/27"), LsfSemester.current(LocalDate.of(2026, 10, 1)))
    }

    @Test
    fun `iCal-Termine werden nach Termin-ID gefiltert und behalten Raum und Regel`() {
        assertEquals(2, vorlesung.size)
        assertEquals(2, tutorium.size)
        val biweekly = tutorium.first { it.rule != null }
        assertEquals(2, biweekly.rule?.interval)
        assertEquals("Gebäude B (Samelson-Campus) - SC.B.0.37 (Seminarraum)", biweekly.location)
        assertEquals(listOf("2026-12-24", "2026-12-31"), vorlesung.first().exDates.sorted())
    }

    @Test
    fun `laufende Veranstaltung mit Raum und Ende`() {
        val status = LecturerSchedulePlanner.status(all, LocalDateTime.of(2026, 12, 7, 12, 30))
        assertTrue(status is NowStatus.Running)
        status as NowStatus.Running
        assertEquals(14 * 60, status.current.endMinute)
        assertEquals("Hat laut LSF gerade Veranstaltung in SC.B.0.37 bis 14:00", LecturerSchedulePlanner.headline(status))
    }

    @Test
    fun `14-taeglich findet in der Zwischenwoche nicht statt`() {
        val status = LecturerSchedulePlanner.status(all, LocalDateTime.of(2026, 12, 14, 12, 30))
        assertEquals(NowStatus.NothingMoreToday, status)
        assertEquals("Heute laut LSF nichts mehr", LecturerSchedulePlanner.headline(status))
    }

    @Test
    fun `spaeter heute nennt den naechsten Termin`() {
        val status = LecturerSchedulePlanner.status(all, LocalDateTime.of(2026, 12, 7, 10, 0))
        assertTrue(status is NowStatus.Later)
        assertEquals("Heute noch 12:00 in SC.B.0.37", LecturerSchedulePlanner.headline(status))
    }

    @Test
    fun `laufend mit weiterem Termin danach`() {
        val status = LecturerSchedulePlanner.status(all, LocalDateTime.of(2026, 12, 10, 13, 30))
        status as NowStatus.Running
        assertEquals(16 * 60, status.next?.startMinute)
        assertEquals("SC.C.2.13", status.current.roomCode)
    }

    @Test
    fun `Ausfall per EXDATE zaehlt nicht`() {
        assertEquals(
            NowStatus.NothingMoreToday,
            LecturerSchedulePlanner.status(all, LocalDateTime.of(2026, 12, 24, 15, 0))
        )
    }

    @Test
    fun `ohne Termine im Semester eigener Text`() {
        val status = LecturerSchedulePlanner.status(emptyList(), LocalDateTime.of(2026, 12, 7, 10, 0))
        assertEquals(NowStatus.NoTerms, status)
    }

    @Test
    fun `Wochenplan nach Wochentag mit Rhythmus, Einzeltermine ab heute extra`() {
        val overview = LecturerSchedulePlanner.overview(all, LocalDate.of(2026, 12, 7))
        assertEquals(
            listOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
            overview.weekly.map { it.day }
        )
        val monday = overview.weekly.first().entries.single()
        assertEquals("14-täglich", monday.rhythm)
        assertEquals("12:00 bis 14:00", monday.timeText)
        assertEquals("wöchentlich", overview.weekly[1].entries.single().rhythm)
        assertEquals(listOf(LocalDate.of(2026, 12, 10)), overview.singles.map { it.date })
    }

    @Test
    fun `vergangene Einzeltermine und beendete Serien fallen aus der Uebersicht`() {
        val overview = LecturerSchedulePlanner.overview(all, LocalDate.of(2027, 3, 1))
        assertTrue(overview.weekly.isEmpty())
        assertTrue(overview.singles.isEmpty())
    }
}
