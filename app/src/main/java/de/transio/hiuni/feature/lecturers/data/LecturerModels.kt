package de.transio.hiuni.feature.lecturers.data

import kotlinx.serialization.Serializable

/**
 * Eine Person aus der öffentlichen LSF-Personensuche.
 *
 * @property pid       LSF-Personen-ID (`personal.pid`), Schlüssel für die Kursliste.
 * @property name      Anzeigename mit Titel, z.B. `Prof. Dr. Erika Mustermann`.
 * @property function  Erste Funktion samt Einrichtung, z.B. `Professor*innen, Abt. ...`.
 */
@Serializable
data class LsfPerson(
    val pid: Int,
    val name: String,
    val function: String? = null
)

/** Ergebnis der Personensuche. [tooMany]: das LSF verlangt eine genauere Eingabe. */
data class PersonSearchResult(val persons: List<LsfPerson>, val tooMany: Boolean = false)

/** Eine Veranstaltung aus der Kursliste einer Person im gewählten Semester. */
data class LecturerCourse(
    val publishId: Long,
    val title: String,
    val type: String?,
    /** Alle in der Liste genannten Lehrenden (pids). */
    val lecturerPids: Set<Int>
)

data class CourseListResult(val courses: List<LecturerCourse>, val tooMany: Boolean = false)

/** Ein Termin (Zeile) in der Termin-Tabelle einer Veranstaltung. */
data class CourseTermRow(
    /** Termin-ID aus dem iCal-Link der Zeile, im Gruppen-iCal als `UID:<veranstid>:<terminId>`. */
    val terminId: String?,
    /** Personen aus der Spalte "Lehrperson"; leer, wenn dort niemand steht. */
    val lecturerPids: Set<Int>
)

/** Eine Termin-Gruppe ("1-Gruppe") mit ihrem iCal-Export. */
data class CourseTermGroup(val icsUrl: String, val terms: List<CourseTermRow>)

/**
 * Wiederholungsregel eines Termins, wie sie der LSF-iCal liefert (siehe
 * [de.transio.hiuni.feature.rooms.data.RoomIcsParser.Rule]). Zeiten als ISO-Text,
 * damit der Tages-Zwischenspeicher sie als JSON ablegen kann.
 */
@Serializable
data class StoredRule(
    val frequency: String,
    val interval: Int = 1,
    val until: String? = null,
    val count: Int? = null,
    /** Wochentage als `java.time.DayOfWeek`-Namen. */
    val byDay: List<String> = emptyList()
)

/** Ein Termin einer Person laut LSF, Zeiten lokal in Europe/Berlin. */
@Serializable
data class LecturerTerm(
    val courseTitle: String,
    val courseType: String? = null,
    /** LOCATION aus dem iCal, z.B. `Gebäude C (Samelson-Campus) - SC.C.2.13 (Seminarraum)`. */
    val location: String? = null,
    /** ISO `LocalDateTime` des ersten Termins. */
    val start: String,
    val end: String,
    val rule: StoredRule? = null,
    /** Ausgefallene Tage (ISO `LocalDate`). */
    val exDates: List<String> = emptyList()
)

/**
 * Plan einer Person für das aktuelle Semester, gültig für den Abruftag.
 *
 * @property missingCourses Titel der Veranstaltungen, die nicht geladen werden konnten.
 */
@Serializable
data class LecturerSchedule(
    val person: LsfPerson,
    val semesterLabel: String,
    val date: String,
    val fetchedAt: Long,
    val courseCount: Int,
    val terms: List<LecturerTerm>,
    val missingCourses: List<String> = emptyList()
)
