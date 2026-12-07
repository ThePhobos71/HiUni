package de.transio.hiuni.feature.lecturers.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tages-Zwischenspeicher der Lehrenden-Übersicht im App-weiten Preferences-DataStore:
 * je Person ein [LecturerSchedule] als JSON unter `lecturer_schedule_<pid>`. Beim
 * Speichern fliegen Pläne anderer Tage raus, damit nichts anwächst.
 */
@Singleton
class LecturerScheduleStore @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    json: Json
) {
    private val json: Json = Json(from = json) { ignoreUnknownKeys = true }

    suspend fun schedule(pid: Int): LecturerSchedule? {
        val raw = dataStore.data.first()[key(pid)] ?: return null
        return runCatching { json.decodeFromString(LecturerSchedule.serializer(), raw) }
            .onFailure { Timber.w(it, "Lehrende: gespeicherter Plan %d unlesbar", pid) }
            .getOrNull()
    }

    suspend fun save(schedule: LecturerSchedule) {
        val encoded = json.encodeToString(LecturerSchedule.serializer(), schedule)
        dataStore.edit { prefs ->
            prefs.asMap().keys
                .filter { it.name.startsWith(PREFIX) && it.name != key(schedule.person.pid).name }
                .forEach { other ->
                    @Suppress("UNCHECKED_CAST")
                    val raw = prefs[other as Preferences.Key<String>]
                    val date = runCatching { raw?.let { json.decodeFromString(LecturerSchedule.serializer(), it).date } }
                        .getOrNull()
                    if (date != schedule.date) prefs.remove(other)
                }
            prefs[key(schedule.person.pid)] = encoded
        }
    }

    private companion object {
        const val PREFIX = "lecturer_schedule_"
        fun key(pid: Int) = stringPreferencesKey("$PREFIX$pid")
    }
}
