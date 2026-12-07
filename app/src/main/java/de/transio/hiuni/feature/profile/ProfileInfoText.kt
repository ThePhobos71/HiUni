package de.transio.hiuni.feature.profile

import de.transio.hiuni.feature.rooms.data.Campus
import de.transio.hiuni.feature.settings.data.MensaLocation
import de.transio.hiuni.navigation.Destination
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Lokal vorliegende Daten, aus denen die Profilseite ihre Live-Infos baut. Alles,
 * was fehlt, ist `null` bzw. 0; die Texte entscheiden dann, ob überhaupt etwas
 * erscheint.
 */
data class ProfileLiveData(
    val gpa: Double? = null,
    val nextExamDate: LocalDate? = null,
    val openTodos: Int? = null,
    val learnwebCourses: Int = 0,
    val campus: Campus? = null,
    val mensa: MensaLocation? = null
)

/**
 * Texte rechts in den Zeilen der Profilseite. Reine Funktionen: Zahl oder Datum
 * hinein, Text heraus, `null`, wenn es nichts Sinnvolles zu sagen gibt (nie "0" und
 * kein Platzhalter-Strich).
 */
object ProfileInfoText {

    /** Gleiche Darstellung wie im Noten-Screen: eine Nachkommastelle, deutsches Komma. */
    fun gradeAverage(gpa: Double?): String? =
        gpa?.let { "Schnitt " + String.format(Locale.GERMAN, "%.1f", it) }

    fun nextExam(date: LocalDate?, today: LocalDate): String? {
        if (date == null) return null
        return when (val days = ChronoUnit.DAYS.between(today, date)) {
            in Long.MIN_VALUE..-1L -> null
            0L -> "nächste heute"
            1L -> "nächste morgen"
            else -> "nächste in $days Tagen"
        }
    }

    fun openTodos(count: Int?): String? = when {
        count == null || count < 0 -> null
        count == 0 -> "keine offenen"
        else -> "$count offene"
    }

    fun learnwebCourses(count: Int): String? = when {
        count <= 0 -> null
        count == 1 -> "1 Kurs"
        else -> "$count Kurse"
    }

    fun campus(campus: Campus?): String? = campus?.label

    /** Kurzname des Standorts ohne vorangestelltes "Mensa", damit er rechts in die Zeile passt. */
    fun mensa(location: MensaLocation?): String? =
        location?.name?.removePrefix("Mensa ")?.takeIf { it.isNotBlank() }

    /**
     * Live-Info für [destination] oder `null`. Noten, Klausuren und Learnweb hängen am
     * Uni-Konto und erscheinen nur bei Anmeldung; Aufgaben, Campus und Mensa sind rein
     * lokale Daten.
     */
    fun live(
        destination: Destination,
        data: ProfileLiveData,
        isAuthenticated: Boolean,
        today: LocalDate
    ): String? = when (destination) {
        Destination.Grades -> if (isAuthenticated) gradeAverage(data.gpa) else null
        Destination.Exams -> if (isAuthenticated) nextExam(data.nextExamDate, today) else null
        Destination.Learnweb -> if (isAuthenticated) learnwebCourses(data.learnwebCourses) else null
        Destination.Todos -> openTodos(data.openTodos)
        Destination.Rooms -> campus(data.campus)
        Destination.Mensa -> mensa(data.mensa)
        else -> null
    }

    /** Ruhiger Untertitel, wenn keine Live-Info vorliegt. `null` heißt: rechts bleibt leer. */
    fun fallback(destination: Destination): String? = when (destination) {
        Destination.Grades -> "Notenspiegel"
        Destination.Exams -> "Termine"
        Destination.Learnweb -> "Kursräume"
        Destination.Todos -> "Offene Aufgaben"
        Destination.Courses -> "Veranstaltungen"
        Destination.Calendar -> "Stundenplan"
        Destination.Email -> "Posteingang"
        Destination.Bib -> "Räume buchen"
        Destination.Rooms -> "Seminarräume"
        Destination.Mensa -> "Speiseplan"
        Destination.Sport -> "Hochschulsport"
        Destination.Movies -> "Uni-Kino"
        else -> null
    }

    /** Baut aus den Abschnitten und den lokalen Daten die fertigen Zeilen. */
    fun rows(
        sections: List<ProfileGroupSection>,
        data: ProfileLiveData,
        isAuthenticated: Boolean,
        today: LocalDate
    ): List<ProfileSection> = sections.map { section ->
        ProfileSection(
            group = section.group,
            rows = section.destinations.map { dest ->
                val live = live(dest, data, isAuthenticated, today)
                ProfileRow(
                    destination = dest,
                    info = live ?: fallback(dest),
                    isLive = live != null
                )
            }
        )
    }
}
