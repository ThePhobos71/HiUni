package de.transio.hiuni.feature.rooms.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zwischenspeicher des Raumfinders im App-weiten Preferences-DataStore.
 *
 * Bewusst keine Room-Tabelle: Je Campus gibt es einen kleinen Stand (ein paar Dutzend
 * Räume mit ihren belegten Spannen für höchstens zwei Kalenderwochen), der immer als
 * Ganzes gelesen und ersetzt wird und nur bis Tagesende gilt. Gespeichert wird er als
 * JSON ([CampusWeeks]) unter `rooms_snapshot_<CAMPUS>`; dazu der zuletzt gewählte
 * Campus und die Raumliste (`rooms_list`) für die Spotlight-Suche.
 */
@Singleton
class FreeRoomsStore @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    json: Json
) {
    private val json: Json = Json(from = json) { ignoreUnknownKeys = true }

    /** Zuletzt gewählter Campus, `null` vor der ersten Wahl. */
    val selectedCampus: Flow<Campus?> = dataStore.data.map { Campus.fromName(it[KEY_CAMPUS]) }

    suspend fun setCampus(campus: Campus) {
        dataStore.edit { it[KEY_CAMPUS] = campus.name }
    }

    /** Zwischengespeicherte Raumliste für die Spotlight-Suche, `null` vor dem ersten Abruf. */
    val roomList: Flow<RoomListCache?> = dataStore.data.map { prefs ->
        prefs[KEY_ROOM_LIST]?.let { raw ->
            runCatching { json.decodeFromString(RoomListCache.serializer(), raw) }
                .onFailure { Timber.w(it, "Raumfinder: gespeicherte Raumliste unlesbar") }
                .getOrNull()
        }
    }

    suspend fun saveRoomList(cache: RoomListCache) {
        val encoded = json.encodeToString(RoomListCache.serializer(), cache)
        dataStore.edit { it[KEY_ROOM_LIST] = encoded }
    }

    /**
     * Gespeicherte Wochen für [campus], egal von welchem Tag (der Aufrufer prüft das
     * Ladedatum). Ein unlesbarer Stand, auch einer im früheren Tagesformat, zählt als leer.
     */
    suspend fun weeks(campus: Campus): List<WeekSnapshot> =
        decode(dataStore.data.first()[snapshotKey(campus)], campus)?.weeks.orEmpty()

    /**
     * Speichert [week] neben den anderen am selben Tag geladenen Wochen des Campus
     * (dieselbe Woche wird ersetzt). Wochen von früheren Tagen und Stände anderer
     * Campus ohne Woche von diesem Tag fliegen raus, damit der DataStore nicht mit
     * alten Plänen wächst.
     */
    suspend fun saveWeek(week: WeekSnapshot) {
        dataStore.edit { prefs ->
            val kept = decode(prefs[snapshotKey(week.campus)], week.campus)?.weeks.orEmpty()
                .filter { it.loadedOn == week.loadedOn && it.weekStart != week.weekStart }
            val updated = CampusWeeks(week.campus, (kept + week).sortedBy { it.weekStart })
            prefs[snapshotKey(week.campus)] = json.encodeToString(CampusWeeks.serializer(), updated)
            for (other in Campus.entries) {
                if (other == week.campus) continue
                val raw = prefs[snapshotKey(other)] ?: continue
                val current = runCatching { json.decodeFromString(CampusWeeks.serializer(), raw) }.getOrNull()
                if (current?.weeks?.any { it.loadedOn == week.loadedOn } != true) prefs.remove(snapshotKey(other))
            }
        }
    }

    private fun decode(raw: String?, campus: Campus): CampusWeeks? {
        raw ?: return null
        return runCatching { json.decodeFromString(CampusWeeks.serializer(), raw) }
            .onFailure { Timber.w(it, "Raumfinder: gespeicherter Stand für %s unlesbar, wird verworfen", campus) }
            .getOrNull()
    }

    companion object {
        private val KEY_CAMPUS = stringPreferencesKey("rooms_campus")
        private val KEY_ROOM_LIST = stringPreferencesKey("rooms_list")
        private fun snapshotKey(campus: Campus) = stringPreferencesKey("rooms_snapshot_${campus.name}")
    }
}
