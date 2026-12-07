package de.transio.hiuni.feature.lecturers.data

import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.feature.lecturers.LecturerSchedulePlanner
import de.transio.hiuni.feature.lecturers.LsfSemester
import de.transio.hiuni.feature.rooms.data.LoadProgress
import de.transio.hiuni.feature.rooms.data.RoomIcsParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import timber.log.Timber
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lehrenden-Übersicht: Personen im LSF suchen und den Semesterplan einer Person laden.
 * Nur öffentliche Seiten, nur auf Wunsch (kein Hintergrund-Abruf).
 *
 * Plan laden: Kursliste der Person im aktuellen Semester, dann je Veranstaltung die
 * Detailseite (Gruppen, Termin-IDs, Lehrperson je Termin) und der Gruppen-iCal (genaue
 * Termine samt Ausfällen). Höchstens [MAX_PARALLEL] Veranstaltungen gleichzeitig.
 * Termine, bei denen in der Spalte "Lehrperson" nur andere Personen stehen (typisch:
 * Tutorien), fallen weg. Scheitert eine Veranstaltung, fehlt nur sie
 * ([LecturerSchedule.missingCourses]). Der Plan gilt bis Tagesende ([LecturerScheduleStore]).
 */
@Singleton
class LecturerRepository @Inject constructor(
    private val source: LsfLecturerSource,
    private val store: LecturerScheduleStore,
    private val clock: Clock
) {

    suspend fun searchPersons(lastName: String): AppResult<List<LsfPerson>> = guarded {
        val query = lastName.trim()
        if (query.isEmpty()) return@guarded emptyList()
        val result = LsfPersonSearchParser.parse(source.fetchPersonSearch(query))
        if (result.tooMany) throw LecturerDataException("Zu viele Treffer, bitte genauer eingeben")
        sortPersons(result.persons, query)
    }

    /** Heutiger Plan aus dem Zwischenspeicher, sonst `null`. */
    suspend fun cached(person: LsfPerson): LecturerSchedule? =
        runCatching { store.schedule(person.pid) }.getOrNull()?.takeIf { it.date == today().toString() }

    suspend fun loadSchedule(
        person: LsfPerson,
        onProgress: (LoadProgress) -> Unit = {}
    ): AppResult<LecturerSchedule> = guarded {
        val today = today()
        val semester = LsfSemester.current(today)
        val list = LsfLecturerCourseListParser.parse(source.fetchCourseList(person.pid, semester.code))
        if (list.tooMany) throw LecturerDataException("Das LSF hat zu viele Veranstaltungen geliefert")
        val courses = list.courses
        onProgress(LoadProgress(0, courses.size))
        val semaphore = Semaphore(MAX_PARALLEL)
        val done = AtomicInteger(0)
        val results = coroutineScope {
            courses.map { course ->
                async {
                    val terms = semaphore.withPermit {
                        try {
                            loadCourse(course, person.pid)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            Timber.w(t, "Lehrende: Termine von %d nicht geladen", course.publishId)
                            null
                        }
                    }
                    onProgress(LoadProgress(done.incrementAndGet(), courses.size))
                    course to terms
                }
            }.awaitAll()
        }
        val missing = results.filter { it.second == null }.map { it.first.title }
        if (courses.isNotEmpty() && missing.size == courses.size) {
            throw IOException("Keine Veranstaltung konnte geladen werden")
        }
        val schedule = LecturerSchedule(
            person = person,
            semesterLabel = semester.label,
            date = today.toString(),
            fetchedAt = clock.millis(),
            courseCount = courses.size,
            terms = results.flatMap { it.second.orEmpty() },
            missingCourses = missing.sorted()
        )
        runCatching { store.save(schedule) }.onFailure { Timber.w(it, "Lehrende: Plan nicht gespeichert") }
        schedule
    }

    private suspend fun loadCourse(course: LecturerCourse, pid: Int): List<LecturerTerm> {
        val groups = LsfCourseTermsParser.parse(source.fetchCourseDetail(course.publishId))
        val terms = mutableListOf<LecturerTerm>()
        for (group in groups) {
            // Termine anderer Lehrpersonen (Tutor*innen) fallen weg; leere Spalte heißt
            // "laut LSF die Veranstaltung", also behalten.
            val own = group.terms.filter { it.lecturerPids.isEmpty() || pid in it.lecturerPids }
            if (own.isEmpty()) continue
            val ids = own.mapNotNull { it.terminId }.toSet()
            val keep = if (ids.size == own.size) ids else null
            val ics = source.fetchIcs(group.icsUrl)
            if (!ics.contains("BEGIN:VCALENDAR")) throw IOException("Kein iCal für ${course.title}")
            terms += LecturerSchedulePlanner.termsFromIcs(ics, course.title, course.type, keep)
        }
        return terms
    }

    private inline fun <T> guarded(block: () -> T): AppResult<T> = try {
        AppResult.Success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Timber.w(t, "Lehrende: Abruf fehlgeschlagen")
        AppResult.Failure(t)
    }

    private fun today(): LocalDate = ZonedDateTime.ofInstant(clock.instant(), RoomIcsParser.BERLIN).toLocalDate()

    companion object {
        /** Höchstens so viele Veranstaltungen gleichzeitig, wie im Raumfinder. */
        const val MAX_PARALLEL = 4

        /**
         * Exakter Nachname zuerst, dann aktuelle vor ehemaligen Mitgliedern, sonst
         * Reihenfolge des LSF.
         */
        fun sortPersons(persons: List<LsfPerson>, query: String): List<LsfPerson> {
            val q = query.trim().lowercase()
            return persons.withIndex().sortedWith(
                compareBy<IndexedValue<LsfPerson>> { (_, p) ->
                    if (p.name.lowercase().split(' ').lastOrNull() == q) 0 else 1
                }.thenBy { (_, p) -> if (p.function?.startsWith("Ehem.") == true) 1 else 0 }
                    .thenBy { it.index }
            ).map { it.value }
        }
    }
}

/** Das LSF hat geantwortet, aber nicht verwertbar. Keine `IOException`: der Screen nennt den Grund. */
class LecturerDataException(message: String) : Exception(message)
