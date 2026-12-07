package de.transio.hiuni.feature.lecturers

import de.transio.hiuni.feature.lecturers.data.LecturerTerm
import de.transio.hiuni.feature.lecturers.data.StoredRule
import de.transio.hiuni.feature.rooms.data.RoomIcsParser
import de.transio.hiuni.feature.rooms.data.RoomLocation
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Semester in LSF-Schreibweise. Wintersemester: Oktober bis März (`20262` =
 * "WiSe 2026/27"), Sommersemester: April bis September (`20261` = "SoSe 2026").
 */
data class LsfSemester(val code: String, val label: String) {
    companion object {
        fun current(date: LocalDate): LsfSemester {
            val month = date.monthValue
            return when {
                month >= 10 -> winter(date.year)
                month <= 3 -> winter(date.year - 1)
                else -> LsfSemester("${date.year}1", "SoSe ${date.year}")
            }
        }

        private fun winter(startYear: Int) =
            LsfSemester("${startYear}2", "WiSe $startYear/${(startYear + 1) % 100}")
    }
}

/**
 * Reine, Android-freie Auswertung des Plans einer Lehrperson (Muster wie
 * [de.transio.hiuni.feature.rooms.data.FreeRoomCalculator]): aus den Gruppen-iCals
 * die Termine, daraus der Stand jetzt und der Wochenplan.
 *
 * Alles "laut LSF": eingetragen heißt nicht, dass die Person selbst im Raum steht.
 * Termine gelten wie im iCal (14-täglich über `INTERVAL`, Ausfälle über `EXDATE`).
 */
object LecturerSchedulePlanner {

    /** Ein Termin an einem konkreten Tag, Minuten ab Mitternacht. */
    data class Occurrence(
        val term: LecturerTerm,
        val date: LocalDate,
        val startMinute: Int,
        val endMinute: Int
    ) {
        val roomCode: String? get() = RoomLocation.parse(term.location)?.code
    }

    sealed interface NowStatus {
        data class Running(val current: Occurrence, val next: Occurrence?) : NowStatus
        data class Later(val next: Occurrence) : NowStatus
        data object NothingMoreToday : NowStatus
        data object NoTerms : NowStatus
    }

    data class WeeklyEntry(
        val term: LecturerTerm,
        val startMinute: Int,
        val endMinute: Int,
        val rhythm: String
    ) {
        val timeText: String get() = "${clock(startMinute)} bis ${clock(endMinute)}"
    }

    data class WeekDay(val day: DayOfWeek, val entries: List<WeeklyEntry>)

    data class Overview(val weekly: List<WeekDay>, val singles: List<Occurrence>)

    /**
     * Termine aus einem Gruppen-iCal. [keepTerminIds]: nur Termine, deren UID auf eine
     * dieser Termin-IDs endet (`<veranstid>:<terminId>`); `null` = alle.
     */
    fun termsFromIcs(
        ics: String,
        courseTitle: String,
        courseType: String?,
        keepTerminIds: Set<String>?
    ): List<LecturerTerm> =
        RoomIcsParser.parseEvents(ics)
            .filter { event ->
                keepTerminIds == null || event.uid?.substringAfterLast(':') in keepTerminIds
            }
            .map { event ->
                LecturerTerm(
                    courseTitle = courseTitle,
                    courseType = courseType,
                    location = event.location,
                    start = event.start.toString(),
                    end = event.end.toString(),
                    rule = event.rule?.let { rule ->
                        StoredRule(
                            frequency = rule.frequency,
                            interval = rule.interval,
                            until = rule.until?.toString(),
                            count = rule.count,
                            byDay = rule.byDay.map { it.name }.sorted()
                        )
                    },
                    exDates = event.exDates.map { it.toString() }.sorted()
                )
            }

    fun toEvent(term: LecturerTerm): RoomIcsParser.Event? = runCatching {
        RoomIcsParser.Event(
            start = LocalDateTime.parse(term.start),
            end = LocalDateTime.parse(term.end),
            rule = term.rule?.let { rule ->
                RoomIcsParser.Rule(
                    frequency = rule.frequency,
                    interval = rule.interval,
                    until = rule.until?.let(LocalDateTime::parse),
                    count = rule.count,
                    byDay = rule.byDay.mapNotNull { name -> runCatching { DayOfWeek.valueOf(name) }.getOrNull() }.toSet()
                )
            },
            exDates = term.exDates.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet(),
            location = term.location
        )
    }.getOrNull()

    /** Alle Termine an [date] (ohne Ausfälle), nach Beginn sortiert. Nur eintägige Termine. */
    fun occurrencesOn(terms: List<LecturerTerm>, date: LocalDate): List<Occurrence> =
        terms.mapNotNull { term ->
            val event = toEvent(term) ?: return@mapNotNull null
            if (date in event.exDates || !RoomIcsParser.occursOn(event, date)) return@mapNotNull null
            val start = minuteOf(event.start)
            val duration = java.time.Duration.between(event.start, event.end).toMinutes().toInt()
            if (duration <= 0) return@mapNotNull null
            Occurrence(term, date, start, (start + duration).coerceAtMost(MINUTES_PER_DAY))
        }.sortedWith(compareBy({ it.startMinute }, { it.endMinute }, { it.term.courseTitle }))

    /**
     * Stand um [now]: läuft gerade etwas (Beginn <= jetzt < Ende), kommt heute noch
     * etwas, oder nichts mehr. Bei mehreren laufenden gilt der zuerst begonnene.
     */
    fun status(terms: List<LecturerTerm>, now: LocalDateTime): NowStatus {
        if (terms.isEmpty()) return NowStatus.NoTerms
        val minute = minuteOf(now)
        val today = occurrencesOn(terms, now.toLocalDate())
        val running = today.firstOrNull { minute >= it.startMinute && minute < it.endMinute }
        val next = today.firstOrNull { it.startMinute > minute && it !== running }
        return when {
            running != null -> NowStatus.Running(running, next)
            next != null -> NowStatus.Later(next)
            else -> NowStatus.NothingMoreToday
        }
    }

    /** Kopfzeile der Übersicht. */
    fun headline(status: NowStatus): String = when (status) {
        is NowStatus.Running ->
            "Hat laut LSF gerade Veranstaltung" + inRoom(status.current) + " bis ${clock(status.current.endMinute)}"
        is NowStatus.Later -> "Heute noch ${clock(status.next.startMinute)}" + inRoom(status.next)
        NowStatus.NothingMoreToday -> "Heute laut LSF nichts mehr"
        NowStatus.NoTerms -> "In diesem Semester laut LSF keine Termine"
    }

    private fun inRoom(occurrence: Occurrence): String = occurrence.roomCode?.let { " in $it" }.orEmpty()

    /**
     * Wochenplan: Serien, die an oder nach [today] noch laufen, nach Wochentag; dazu die
     * Einzeltermine ab [today]. Rhythmus aus der Regel.
     */
    fun overview(terms: List<LecturerTerm>, today: LocalDate): Overview {
        val weekly = mutableMapOf<DayOfWeek, MutableList<WeeklyEntry>>()
        val singles = mutableListOf<Occurrence>()
        for (term in terms) {
            val event = toEvent(term) ?: continue
            val start = minuteOf(event.start)
            val end = (start + java.time.Duration.between(event.start, event.end).toMinutes().toInt())
                .coerceAtMost(MINUTES_PER_DAY)
            if (end <= start) continue
            val rule = event.rule
            if (rule == null) {
                val date = event.start.toLocalDate()
                if (!date.isBefore(today) && date !in event.exDates) {
                    singles += Occurrence(term, date, start, end)
                }
                continue
            }
            if (rule.until != null && rule.until.toLocalDate().isBefore(today)) continue
            val days = if (rule.frequency == "WEEKLY") rule.byDay.ifEmpty { setOf(event.start.dayOfWeek) }
            else setOf(event.start.dayOfWeek)
            for (day in days) {
                weekly.getOrPut(day) { mutableListOf() } += WeeklyEntry(term, start, end, rhythmOf(rule))
            }
        }
        return Overview(
            weekly = weekly.toSortedMap().map { (day, entries) ->
                WeekDay(day, entries.sortedWith(compareBy({ it.startMinute }, { it.term.courseTitle })))
            },
            singles = singles.sortedWith(compareBy({ it.date }, { it.startMinute }))
        )
    }

    fun rhythmOf(rule: RoomIcsParser.Rule): String = when {
        rule.frequency == "WEEKLY" && rule.interval == 1 -> "wöchentlich"
        rule.frequency == "WEEKLY" && rule.interval == 2 -> "14-täglich"
        rule.frequency == "WEEKLY" -> "alle ${rule.interval} Wochen"
        else -> "unregelmäßig"
    }

    fun dayLabel(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "Montag"
        DayOfWeek.TUESDAY -> "Dienstag"
        DayOfWeek.WEDNESDAY -> "Mittwoch"
        DayOfWeek.THURSDAY -> "Donnerstag"
        DayOfWeek.FRIDAY -> "Freitag"
        DayOfWeek.SATURDAY -> "Samstag"
        DayOfWeek.SUNDAY -> "Sonntag"
    }

    private val DATE = DateTimeFormatter.ofPattern("EE d.M.", Locale.GERMAN)

    fun dateLabel(date: LocalDate): String = date.format(DATE)

    fun clock(minuteOfDay: Int): String = "%02d:%02d".format(minuteOfDay / 60, minuteOfDay % 60)

    private fun minuteOf(t: LocalDateTime): Int = t.hour * 60 + t.minute

    private const val MINUTES_PER_DAY = 24 * 60
}
