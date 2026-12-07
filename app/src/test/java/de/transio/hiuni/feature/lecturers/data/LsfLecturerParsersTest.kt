package de.transio.hiuni.feature.lecturers.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Personensuche, Kursliste und Termin-Tabellen mit gekürzten echten LSF-Seiten vom 2026-12-07. */
class LsfLecturerParsersTest {

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/lehrende/$name")) { "Fixture $name fehlt" }
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

    @Test
    fun `Personensuche liefert pid, Namen mit Titel und Funktion`() {
        val result = LsfPersonSearchParser.parse(fixture("personensuche.html"))
        assertFalse(result.tooMany)
        assertEquals(listOf(6923, 8386, 4034, 4476), result.persons.map { it.pid })
        val hans = result.persons[2]
        assertEquals("Prof. Hans Mustermann-Klein", hans.name)
        assertEquals("Lehrbeauftragte*r, Inst. für Geschichte", hans.function)
        assertNull(result.persons[0].function)
        assertEquals("Ehem. Mitglieder, Inst. für GS-Didaktik u. Sachunterr.", result.persons[3].function)
    }

    @Test
    fun `Personensuche ohne Treffer ist leer`() {
        val result = LsfPersonSearchParser.parse(fixture("personensuche_leer.html"))
        assertTrue(result.persons.isEmpty())
        assertFalse(result.tooMany)
    }

    @Test
    fun `Kursliste liefert publishid, Titel, Art und Lehrende`() {
        val result = LsfLecturerCourseListParser.parse(fixture("kursliste.html"))
        assertFalse(result.tooMany)
        assertEquals(listOf(125697L, 125698L, 124693L), result.courses.map { it.publishId })
        val seminar = result.courses[2]
        assertEquals("Seminar: Engineering Interactive Applications (Human-Computer Interaction)", seminar.title)
        assertEquals("Seminar", seminar.type)
        assertEquals(setOf(1001, 8372), seminar.lecturerPids)
    }

    @Test
    fun `mehr als 300 Ergebnisse wird erkannt`() {
        val result = LsfLecturerCourseListParser.parse(fixture("kursliste_zu_viele.html"))
        assertTrue(result.tooMany)
        assertTrue(result.courses.isEmpty())
    }

    @Test
    fun `Termin-Tabelle liefert Gruppen-iCal und Termin-IDs ohne eigene Lehrperson`() {
        val groups = LsfCourseTermsParser.parse(fixture("veranstaltung_vorlesung.html"))
        assertEquals(1, groups.size)
        val group = groups.single()
        assertTrue(group.icsUrl.contains("veranstaltung.veranstid=124227"))
        assertTrue(group.icsUrl.contains("moduleCall=iCalendarGruppe"))
        assertFalse(group.icsUrl.contains("&amp;"))
        assertEquals(listOf("318733", "323156"), group.terms.map { it.terminId })
        assertTrue(group.terms.all { it.lecturerPids.isEmpty() })
    }

    @Test
    fun `Tutorien-Gruppen nennen die Lehrperson je Termin`() {
        val groups = LsfCourseTermsParser.parse(fixture("veranstaltung_tutorien.html"))
        assertEquals(2, groups.size)
        assertTrue(groups[1].icsUrl.contains("veransttermin.parallelid=2"))
        assertEquals(setOf(2002), groups[0].terms.single().lecturerPids)
    }

    @Test
    fun `Veranstaltung ohne Termine liefert keine Gruppen`() {
        assertTrue(LsfCourseTermsParser.parse(fixture("veranstaltung_ohne_termine.html")).isEmpty())
    }
}
