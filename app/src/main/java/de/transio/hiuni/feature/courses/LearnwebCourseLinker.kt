package de.transio.hiuni.feature.courses

import de.transio.hiuni.core.common.Semester
import de.transio.hiuni.feature.courses.data.CourseEntity
import de.transio.hiuni.feature.learnweb.data.LearnwebCourse

/**
 * Ordnet einen LSF-Kurs der Kurse-Übersicht seinem Learnweb-Kurs zu, read-only.
 *
 * Learnweb-Kurse heißen an der Uni Hildesheim "WiSe 2026/27: 3166 Titel", LSF-Kurse
 * "Titel (3166)" mit Semester "Winter 2026/27". Die Nummer allein ist nicht
 * eindeutig (dieselbe Nummer kommt in verschiedenen Semestern mit anderem Inhalt
 * vor), deshalb zählt immer auch das Semester.
 *
 * Reihenfolge, jeweils nur bei genau einem Treffer:
 *  1. Veranstaltungsnummer plus Semester.
 *  2. Nummer der übergeordneten Vorlesung plus Semester (Tutorien, Übungen).
 *  3. Gleicher normalisierter Titel im selben Semester (ohne Nummer,
 *     Klammerzusätze und " - Übung").
 * Mehrere Treffer oder keiner: keine Zuordnung. Es wird nie geraten; ein
 * LSF-Kurs ohne Learnweb-Kurs ist normal.
 */
object LearnwebCourseLinker {

    fun link(course: CourseEntity, parent: CourseEntity?, learnweb: List<LearnwebCourse>): LearnwebCourse? {
        val semester = Semester.parseLabel(course.semester) ?: return null
        val candidates = learnweb.mapNotNull { lw -> parse(lw)?.takeIf { it.semester == semester } }
        if (candidates.isEmpty()) return null

        numberOf(course)?.let { nr ->
            val byNr = candidates.filter { it.number == nr }
            if (byNr.size == 1) return byNr.single().course
            if (byNr.size > 1) return null
        }
        parent?.let(::numberOf)?.let { nr ->
            val byParent = candidates.filter { it.number == nr }
            if (byParent.size == 1) return byParent.single().course
            if (byParent.size > 1) return null
        }
        val title = normalizeTitle(course.name)
        if (title.isBlank()) return null
        val byTitle = candidates.filter { it.title == title }
        return byTitle.singleOrNull()?.course
    }

    private data class ParsedLearnweb(
        val course: LearnwebCourse,
        val semester: Semester,
        val number: String?,
        val title: String
    )

    private fun parse(lw: LearnwebCourse): ParsedLearnweb? {
        val match = LEARNWEB_NAME.find(lw.name) ?: return null
        val semester = Semester.parseLabel(match.groupValues[1]) ?: return null
        val rest = match.groupValues[2].trim()
        val nr = LEADING_NR.find(rest)?.groupValues?.get(1)
        return ParsedLearnweb(lw, semester, nr, normalizeTitle(rest))
    }

    private fun numberOf(course: CourseEntity): String? =
        course.lsfCode?.trim()?.takeIf { it.isNotBlank() }
            ?: TRAILING_NR.find(course.name)?.groupValues?.get(1)

    internal fun normalizeTitle(raw: String): String =
        raw.lowercase()
            .replace(' ', ' ')
            .replace(LEADING_NR, "")
            .replace(PAREN, " ")
            .replace(WHITESPACE, " ")
            .trim()
            .replace(EXERCISE_SUFFIX, "")
            .trim()

    /** "WiSe 2026/27: Rest" bzw. "SoSe 2026: Rest". */
    private val LEARNWEB_NAME =
        Regex("""^\s*((?:WiSe|SoSe|WS|SS|Winter|Sommer)\w*\s*\d{2,4}(?:/\d{2,4})?)\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val LEADING_NR = Regex("""^\s*(\d{3,6})\s+""")
    private val TRAILING_NR = Regex("""\((\d{3,6})\)\s*$""")
    private val PAREN = Regex("""\([^)]*\)""")
    private val WHITESPACE = Regex("""\s+""")
    private val EXERCISE_SUFFIX = Regex("""\s*[-–]\s*(übung|uebung|tutorium)$""")
}
