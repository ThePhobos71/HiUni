package de.transio.hiuni.feature.rooms.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.time.Clock
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Raumliste für die Spotlight-Suche. Die Suche liest nur den Zwischenspeicher, nie das
 * Netz. Aufgefrischt wird die Liste bei jedem Laden im Raumfinder und über
 * [refreshIfStale] (ein Abruf, wenn sie fehlt oder älter als [MAX_AGE] ist), das die
 * Suche beim Öffnen einmal anstößt. Die Liste ändert sich selten.
 */
@Singleton
class RoomDirectory @Inject constructor(
    private val source: LsfRoomSource,
    private val store: FreeRoomsStore,
    private val clock: Clock
) {
    private val mutex = Mutex()

    val rooms: Flow<List<LsfRoom>> = store.roomList.map { it?.rooms.orEmpty() }

    /** Holt die Raumliste, wenn sie fehlt oder zu alt ist. Wirft nie. */
    suspend fun refreshIfStale() = mutex.withLock {
        try {
            val cached = store.roomList.first()
            val age = cached?.let { Duration.ofMillis(clock.millis() - it.fetchedAt) }
            if (cached != null && cached.rooms.isNotEmpty() && age != null && age < MAX_AGE) return@withLock
            val rooms = LsfRoomListParser.parse(source.fetchRoomList())
            if (rooms.isNotEmpty()) store.saveRoomList(RoomListCache(clock.millis(), rooms))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.w(t, "Raumliste für die Suche nicht geladen")
        }
    }

    companion object {
        val MAX_AGE: Duration = Duration.ofDays(30)
    }
}
