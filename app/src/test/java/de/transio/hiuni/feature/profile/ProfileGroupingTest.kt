package de.transio.hiuni.feature.profile

import de.transio.hiuni.navigation.Destination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileGroupingTest {

    // Zuerst die Basisklasse laden, siehe ProfileGrouping.initDestinationsFirst: ein
    // Test, der als erster `Destination.Home` anfasst, würde sonst `Destination.all`
    // mit `null` füllen.
    private val all = Destination.all

    private fun flatten(sections: List<ProfileGroupSection>): List<Destination> =
        sections.flatMap { it.destinations }

    @Test
    fun `ohne Leiste erscheint jedes Ziel ausser Home und Profil genau einmal`() {
        val shown = flatten(ProfileGrouping.sections(Destination.all, barRoutes = emptySet()))
        val expected = Destination.all.filter {
            it != Destination.Home && it != Destination.Profile
        }
        for (dest in expected) {
            assertEquals("${dest.route} genau einmal", 1, shown.count { it.route == dest.route })
        }
        assertFalse(shown.contains(Destination.Home))
        assertFalse(shown.contains(Destination.Profile))
        assertEquals(expected.size, shown.size)
    }

    @Test
    fun `Ziele der unteren Leiste fehlen, alle anderen bleiben genau einmal`() {
        val bar = Destination.defaultPrimary.map { it.route }.toSet()
        val shown = flatten(ProfileGrouping.sections(Destination.all, bar))
        for (dest in Destination.all) {
            val expectedCount = when {
                dest == Destination.Home || dest == Destination.Profile -> 0
                dest.route in bar -> 0
                else -> 1
            }
            assertEquals(dest.route, expectedCount, shown.count { it.route == dest.route })
        }
    }

    @Test
    fun `Einstellungen bleibt auch dann sichtbar, wenn es in der Leiste liegt`() {
        val bar = setOf(Destination.Home.route, Destination.Settings.route, Destination.Grades.route)
        val shown = flatten(ProfileGrouping.sections(Destination.all, bar))
        assertEquals(1, shown.count { it == Destination.Settings })
        assertFalse(shown.contains(Destination.Grades))
    }

    @Test
    fun `unbekanntes Ziel landet in Weitere statt zu verschwinden`() {
        // EmailCompose steht in keiner Gruppe und vertritt hier ein künftig neues Ziel.
        val sections = ProfileGrouping.sections(
            Destination.all + Destination.EmailCompose,
            barRoutes = emptySet()
        )
        val weitere = sections.single { it.group == ProfileGroup.WEITERE }
        assertEquals(listOf(Destination.EmailCompose), weitere.destinations)
        assertEquals(ProfileGroup.WEITERE, sections.last().group)
    }

    @Test
    fun `Gruppen in fester Reihenfolge, leere Gruppen fallen weg`() {
        val sections = ProfileGrouping.sections(Destination.all, barRoutes = emptySet())
        assertEquals(
            listOf(ProfileGroup.STUDIUM, ProfileGroup.CAMPUS, ProfileGroup.FREIZEIT, ProfileGroup.APP),
            sections.map { it.group }
        )
        val onlyApp = ProfileGrouping.sections(
            listOf(Destination.Home, Destination.Settings, Destination.About),
            barRoutes = emptySet()
        )
        assertEquals(listOf(ProfileGroup.APP), onlyApp.map { it.group })
    }

    @Test
    fun `Zuordnung und Reihenfolge wie skizziert`() {
        val sections = ProfileGrouping.sections(
            Destination.all,
            barRoutes = Destination.defaultPrimary.map { it.route }.toSet()
        ).associate { it.group to it.destinations }
        assertEquals(
            listOf(Destination.Grades, Destination.Exams, Destination.Learnweb, Destination.Todos),
            sections[ProfileGroup.STUDIUM]
        )
        assertEquals(
            listOf(Destination.Bib, Destination.Rooms, Destination.Lecturers),
            sections[ProfileGroup.CAMPUS]
        )
        assertEquals(listOf(Destination.Sport, Destination.Movies), sections[ProfileGroup.FREIZEIT])
        assertEquals(
            listOf(Destination.Notifications, Destination.Search, Destination.Settings, Destination.About),
            sections[ProfileGroup.APP]
        )
    }

    @Test
    fun `doppelte Eingaben erscheinen nur einmal`() {
        val shown = flatten(
            ProfileGrouping.sections(
                listOf(Destination.Grades, Destination.Grades, Destination.Sport),
                barRoutes = emptySet()
            )
        )
        assertEquals(listOf(Destination.Grades, Destination.Sport), shown)
        assertTrue(shown.none { it == Destination.Home })
    }
}
