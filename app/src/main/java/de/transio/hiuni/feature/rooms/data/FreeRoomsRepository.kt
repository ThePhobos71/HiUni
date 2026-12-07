package de.transio.hiuni.feature.rooms.data

import de.transio.hiuni.core.common.AppResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import timber.log.Timber
import java.io.IOException
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** Ladefortschritt: [done] von [total] Raumplänen geholt (erfolgreich oder nicht). */
data class LoadProgress(val done: Int, val total: Int)

/**
 * Lädt die Raumpläne eines Campus für eine Kalenderwoche, erst wenn gesucht wird, und
 * merkt sie sich bis Tagesende ([FreeRoomsStore]).
 *
 * Ablauf eines vollen Ladens: Raumliste holen und auf den Campus filtern, dann je
 * Raum den Wochenplan der ISO-Kalenderwoche des gefragten Tages (`week=46_2026`) und
 * daraus den iCal-Export. Der Export enthält die Termine aller Tage dieser Woche; sie
 * werden für jeden Tag von Montag bis Sonntag ausgewertet ([RoomIcsParser]), sodass
 * ein anderer Tag derselben Woche keinen neuen Abruf braucht. Höchstens
 * [MAX_PARALLEL] Abrufe laufen gleichzeitig. Scheitert ein Raum, fehlt nur er
 * ([WeekSnapshot.missing]); [retryMissing] holt genau diese nach.
 */
@Singleton
class FreeRoomsRepository @Inject constructor(
    private val source: LsfRoomSource,
    private val store: FreeRoomsStore,
    private val clock: Clock
) {

    /** Stand von [campus] für die Woche von [date], aber nur, wenn er heute geladen wurde. */
    suspend fun cached(campus: Campus, date: LocalDate): WeekSnapshot? {
        val monday = weekStart(date).toString()
        val today = today().toString()
        return store.weeks(campus).firstOrNull { it.weekStart == monday && it.loadedOn == today }
    }

    /** Lädt alle Räume von [campus] für die Woche von [date] neu und ersetzt deren Stand. */
    suspend fun load(
        campus: Campus,
        date: LocalDate,
        onProgress: (LoadProgress) -> Unit = {}
    ): AppResult<WeekSnapshot> = guarded {
        val monday = weekStart(date)
        val allRooms = LsfRoomListParser.parse(source.fetchRoomList())
        // Nebenbei die Raumliste für die Spotlight-Suche auffrischen, ohne Extra-Abruf.
        if (allRooms.isNotEmpty()) {
            runCatching { store.saveRoomList(RoomListCache(clock.millis(), allRooms)) }
                .onFailure { Timber.w(it, "Raumfinder: Raumliste nicht gespeichert") }
        }
        val rooms = allRooms.filter { it.campus == campus }
        if (rooms.isEmpty()) throw RoomDataException("Keine Räume für ${campus.label} im LSF gefunden")
        onProgress(LoadProgress(0, rooms.size))
        val (loaded, missing) = fetchAll(rooms, monday, onProgress)
        if (loaded.isEmpty()) throw RoomDataException("Kein Raumplan konnte geladen werden")
        save(campus, monday, loaded, missing)
    }

    /**
     * Holt nur die Räume nach, die im heutigen Stand der Woche von [date] fehlen.
     * Ohne solchen Stand wird die Woche voll geladen.
     */
    suspend fun retryMissing(
        campus: Campus,
        date: LocalDate,
        onProgress: (LoadProgress) -> Unit = {}
    ): AppResult<WeekSnapshot> {
        val existing = cached(campus, date) ?: return load(campus, date, onProgress)
        if (existing.missing.isEmpty()) return AppResult.Success(existing)
        return guarded {
            val monday = weekStart(date)
            onProgress(LoadProgress(0, existing.missing.size))
            val (loaded, missing) = fetchAll(existing.missing, monday, onProgress)
            save(campus, monday, existing.rooms + loaded, missing)
        }
    }

    private suspend fun save(
        campus: Campus,
        monday: LocalDate,
        rooms: List<RoomWeek>,
        missing: List<LsfRoom>
    ): WeekSnapshot {
        val snapshot = WeekSnapshot(
            campus = campus,
            weekStart = monday.toString(),
            loadedOn = today().toString(),
            fetchedAt = clock.millis(),
            rooms = rooms.sortedBy { it.room.code },
            missing = missing.sortedBy { it.code }
        )
        store.saveWeek(snapshot)
        return snapshot
    }

    private suspend fun fetchAll(
        rooms: List<LsfRoom>,
        monday: LocalDate,
        onProgress: (LoadProgress) -> Unit
    ): Pair<List<RoomWeek>, List<LsfRoom>> = coroutineScope {
        val week = lsfWeek(monday)
        val semaphore = Semaphore(MAX_PARALLEL)
        val done = AtomicInteger(0)
        val results = rooms.map { room ->
            async {
                val roomWeek = semaphore.withPermit {
                    try {
                        fetchRoom(room, monday, week)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Timber.w(t, "Raumfinder: Plan für %s nicht geladen", room.code)
                        null
                    }
                }
                onProgress(LoadProgress(done.incrementAndGet(), rooms.size))
                room to roomWeek
            }
        }.awaitAll()
        results.mapNotNull { it.second } to results.filter { it.second == null }.map { it.first }
    }

    private suspend fun fetchRoom(room: LsfRoom, monday: LocalDate, week: String): RoomWeek {
        val days = when (val plan = LsfRoomPlanParser.parse(source.fetchWeekPlan(room.rgid, week))) {
            is LsfRoomPlanParser.Result.Ical -> {
                val ics = source.fetchText(plan.url)
                if (!ics.contains("BEGIN:VCALENDAR")) throw IOException("Kein iCal für ${room.code}")
                RoomIcsParser.busySpansByDay(ics, monday, DAYS_PER_WEEK)
                    .filterValues { it.isNotEmpty() }
                    .mapKeys { it.key.toString() }
            }
            LsfRoomPlanParser.Result.NoEvents -> emptyMap()
            LsfRoomPlanParser.Result.Invalid -> throw IOException("Kein Raumplan für ${room.code}")
        }
        return RoomWeek(room, days)
    }

    private inline fun guarded(block: () -> WeekSnapshot): AppResult<WeekSnapshot> = try {
        AppResult.Success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Timber.w(t, "Raumfinder: Laden fehlgeschlagen")
        AppResult.Failure(t)
    }

    private fun today(): LocalDate = ZonedDateTime.ofInstant(clock.instant(), RoomIcsParser.BERLIN).toLocalDate()

    companion object {
        /** Höchstens so viele LSF-Abrufe gleichzeitig. */
        const val MAX_PARALLEL = 4

        private const val DAYS_PER_WEEK = 7

        /** Montag der ISO-Kalenderwoche von [date]. */
        fun weekStart(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

        /** LSF-Wochenschlüssel: ISO-Kalenderwoche ohne führende Null und Wochenjahr, `46_2026`. */
        fun lsfWeek(date: LocalDate): String =
            "${date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}_${date.get(IsoFields.WEEK_BASED_YEAR)}"
    }
}

/**
 * Das LSF hat geantwortet, aber mit den Daten lässt sich nichts anfangen (keine
 * Räume für den Campus, kein auswertbarer Plan). Bewusst keine `IOException`: der
 * Screen soll dann den echten Grund nennen und nicht auf die Verbindung zeigen.
 */
class RoomDataException(message: String) : Exception(message)
