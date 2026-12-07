package de.transio.hiuni.feature.courses

import de.transio.hiuni.feature.courses.data.CourseEntity
import de.transio.hiuni.feature.learnweb.data.LearnwebCourse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Nachgebaut aus dem echten Abgleich vom 2026-12-07 (Titel und Nummern erfunden,
 * Aufbau wie im Learnweb und im LSF): Learnweb-Kurse heißen
 * "WiSe 2026/27: 1111 Titel", LSF-Kurse "Titel (1111)" mit Semester "Winter 2026/27".
 */
class LearnwebCourseLinkerTest {

    private fun lw(id: Long, name: String) =
        LearnwebCourse(courseId = id, name = name, url = "https://lw.example/course/view.php?id=$id", syncedAt = 0)

    private fun lsf(
        name: String,
        code: String?,
        semester: String = "Winter 2026/27",
        lsfId: String? = null,
        parentLsfId: String? = null
    ) = CourseEntity(
        name = name, professor = "", credits = 0, semester = semester,
        source = CourseEntity.SOURCE_LSF, lsfCode = code, lsfId = lsfId, parentLsfId = parentLsfId
    )

    private val learnweb = listOf(
        lw(1, "Fachschaft Beispiel"),
        lw(2, "SoSe 2026: 1204 Lager und Transport 1"),
        lw(3, "WiSe 2026/27: 1204 Planungssysteme I, Teil 1: Grundlagen"),
        lw(4, "WiSe 2026/27: 1166 Planungssysteme I, Teil 2: Fallstudien"),
        lw(5, "WiSe 2026/27: 1202 Optimierung 1 / Netzwerke"),
        lw(6, "WiSe 2026/27: 1536 Softwaretechnik"),
        lw(7, "WiSe 2026/27: 1234 Volkswirtschaft II (V)")
    )

    @Test
    fun `Nummer plus Semester`() {
        val course = lsf("Planungssysteme I, Teil 2: Fallstudien (1166)", "1166")
        assertEquals(4L, LearnwebCourseLinker.link(course, null, learnweb)?.courseId)
    }

    @Test
    fun `gleiche Nummer in anderem Semester wird nicht genommen`() {
        val winter = lsf("Planungssysteme I, Teil 1: Grundlagen (1204)", "1204")
        assertEquals(3L, LearnwebCourseLinker.link(winter, null, learnweb)?.courseId)

        val summer = lsf("Lager und Transport 1 (1204)", "1204", semester = "Sommer 2026")
        assertEquals(2L, LearnwebCourseLinker.link(summer, null, learnweb)?.courseId)

        val otherYear = lsf("Lager und Transport 1 (1204)", "1204", semester = "Sommer 2025")
        assertNull(LearnwebCourseLinker.link(otherYear, null, learnweb))
    }

    @Test
    fun `Übung ohne eigenen Kurs über den Titel im selben Semester`() {
        val exercise = lsf("Softwaretechnik - Übung (1537)", "1537")
        assertEquals(6L, LearnwebCourseLinker.link(exercise, null, learnweb)?.courseId)

        val sameTitle = lsf("Optimierung 1 / Netzwerke (1203)", "1203")
        assertEquals(5L, LearnwebCourseLinker.link(sameTitle, null, learnweb)?.courseId)
    }

    @Test
    fun `Übung über die übergeordnete Vorlesung`() {
        val lecture = lsf("Optimierung 1 / Netzwerke (1202)", "1202", lsfId = "L1")
        val tutorial = lsf("Tutorium zur Optimierung (1299)", "1299", parentLsfId = "L1")
        assertEquals(5L, LearnwebCourseLinker.link(tutorial, lecture, learnweb)?.courseId)
    }

    @Test
    fun `LSF-Kurs ohne Learnweb-Kurs bekommt keine Zuordnung`() {
        val course = lsf("Seminar Datenschutz (1999)", "1999")
        assertNull(LearnwebCourseLinker.link(course, null, learnweb))
    }

    @Test
    fun `Titel in anderem Semester zählt nicht`() {
        val course = lsf("Softwaretechnik - Übung (1537)", "1537", semester = "Sommer 2026")
        assertNull(LearnwebCourseLinker.link(course, null, learnweb))
    }

    @Test
    fun `mehrdeutig wird nie geraten`() {
        val twice = learnweb + lw(8, "WiSe 2026/27: 1536 Softwaretechnik (Gruppe B)")
        val course = lsf("Softwaretechnik (1536)", "1536")
        assertNull(LearnwebCourseLinker.link(course, null, twice))

        val twiceByTitle = learnweb + lw(9, "WiSe 2026/27: 1777 Softwaretechnik")
        val exercise = lsf("Softwaretechnik - Übung (1537)", "1537")
        assertNull(LearnwebCourseLinker.link(exercise, null, twiceByTitle))
    }

    @Test
    fun `Nummer aus dem Namen, wenn lsfCode fehlt`() {
        val course = lsf("Volkswirtschaft II (1234)", null)
        assertEquals(7L, LearnwebCourseLinker.link(course, null, learnweb)?.courseId)
    }

    @Test
    fun `Learnweb-Kurse ohne Semester-Präfix werden nie zugeordnet`() {
        val course = lsf("Fachschaft Beispiel", null)
        assertNull(LearnwebCourseLinker.link(course, null, learnweb))
    }

    @Test
    fun `Kurs ohne Semester bekommt keine Zuordnung`() {
        val course = lsf("Softwaretechnik (1536)", "1536", semester = "")
        assertNull(LearnwebCourseLinker.link(course, null, learnweb))
    }

    @Test
    fun `parallele Übungsgruppen mit gleichem Titel gehören beide zur Vorlesung`() {
        val gruppeA = lsf("Softwaretechnik - Übung (1537)", "1537")
        val gruppeB = lsf("Softwaretechnik - Übung (1538)", "1538")
        assertEquals(6L, LearnwebCourseLinker.link(gruppeA, null, learnweb)?.courseId)
        assertEquals(6L, LearnwebCourseLinker.link(gruppeB, null, learnweb)?.courseId)
    }
}
