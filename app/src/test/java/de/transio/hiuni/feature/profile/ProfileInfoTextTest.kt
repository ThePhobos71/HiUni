package de.transio.hiuni.feature.profile

import de.transio.hiuni.feature.rooms.data.Campus
import de.transio.hiuni.feature.settings.data.locationById
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class ProfileInfoTextTest {

    private val today = LocalDate.of(2026, 12, 7)

    @Test
    fun `Notenschnitt mit deutschem Komma und einer Nachkommastelle`() {
        assertEquals("Schnitt 2,1", ProfileInfoText.gradeAverage(2.1))
        assertEquals("Schnitt 1,0", ProfileInfoText.gradeAverage(1.0))
        assertEquals("Schnitt 3,7", ProfileInfoText.gradeAverage(3.7))
        assertNull(ProfileInfoText.gradeAverage(null))
    }

    @Test
    fun `naechste Klausur heute, morgen und in N Tagen`() {
        assertEquals("nächste heute", ProfileInfoText.nextExam(today, today))
        assertEquals("nächste morgen", ProfileInfoText.nextExam(today.plusDays(1), today))
        assertEquals("nächste in 2 Tagen", ProfileInfoText.nextExam(today.plusDays(2), today))
        assertEquals("nächste in 42 Tagen", ProfileInfoText.nextExam(today.plusDays(42), today))
    }

    @Test
    fun `keine oder vergangene Klausur ergibt keinen Text`() {
        assertNull(ProfileInfoText.nextExam(null, today))
        assertNull(ProfileInfoText.nextExam(today.minusDays(1), today))
    }

    @Test
    fun `offene Aufgaben`() {
        assertEquals("keine offenen", ProfileInfoText.openTodos(0))
        assertEquals("1 offene", ProfileInfoText.openTodos(1))
        assertEquals("3 offene", ProfileInfoText.openTodos(3))
        assertNull(ProfileInfoText.openTodos(null))
    }

    @Test
    fun `Learnweb-Kurse Einzahl und Mehrzahl, null statt 0`() {
        assertEquals("1 Kurs", ProfileInfoText.learnwebCourses(1))
        assertEquals("14 Kurse", ProfileInfoText.learnwebCourses(14))
        assertNull(ProfileInfoText.learnwebCourses(0))
    }

    @Test
    fun `Campus und Mensa als Kurzname`() {
        assertEquals("Samelsonplatz", ProfileInfoText.campus(Campus.SAMELSON))
        assertNull(ProfileInfoText.campus(null))
        assertEquals("Uni Hildesheim", ProfileInfoText.mensa(locationById(150)))
        assertEquals("HAWK Hohnsen", ProfileInfoText.mensa(locationById(160)))
        assertEquals("Bistro Bühler", ProfileInfoText.mensa(locationById(153)))
        assertNull(ProfileInfoText.mensa(null))
    }
}
