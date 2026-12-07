package de.transio.hiuni.feature.mensa.data

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.common.runCatchingApp
import de.transio.hiuni.core.datastore.SettingsDataStore
import de.transio.hiuni.feature.settings.data.HildesheimLocations
import de.transio.hiuni.di.ApplicationScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import timber.log.Timber
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

interface MensaRepository {
    fun observeForDate(date: LocalDate): Flow<List<MealEntity>>
    /** Gerichte aller bekannten Standorte für einen Tag (Mensen-Vergleich). */
    fun observeAllLocationsForDate(date: LocalDate): Flow<List<MealEntity>>
    fun observeAvailableDates(from: LocalDate): Flow<List<LocalDate>>
    fun observeAnnouncements(date: LocalDate): Flow<List<Announcement>>
    /**
     * Zuletzt bekannte Öffnungszeiten der aktuell gewählten Location (persistiert,
     * leer = noch nie geladen, dann greifen die Fallback-Slots in [MensaHours]).
     */
    fun observeOpeningHours(): Flow<List<OpeningHourBlock>>
    /**
     * Liefert das Such-Korpus: alle Mahlzeiten ab heute bis +`daysAhead` Tage für
     * die aktuell gewählte Mensa-Location. Klein genug (~70 Einträge) für In-Memory-Match.
     */
    fun observeSearchWindow(daysAhead: Int = 13): Flow<List<MealEntity>>
    /**
     * Holt das STW-ON Menü für die nächsten `daysAhead` Tage. `force = false` überspringt,
     * wenn der letzte Refresh < 6 h alt ist. Pull-to-Refresh setzt `force = true`.
     */
    suspend fun refresh(daysAhead: Int = 13, force: Boolean = false): AppResult<Unit>
    suspend fun currentLocationId(): Int
}

@Singleton
class MensaRepositoryImpl @Inject constructor(
    private val dao: MealDao,
    private val api: MensaApiService,
    private val settings: SettingsDataStore,
    private val extras: MensaExtrasStore,
    private val favoriteWatcher: FavoriteMealWatcher,
    @ApplicationScope private val appScope: CoroutineScope
) : MensaRepository {

    private companion object {
        const val THROTTLE_MS = 6L * 60 * 60 * 1000 // 6 Stunden
    }

    /**
     * Standorte, die in diesem App-Lauf schon erfolgreich nachgeladen wurden.
     * Verhindert, dass ein Standort ohne Plan (Ferien) bei jedem gedrosselten
     * Refresh erneut angefragt wird. Ein gescheiterter Abruf zählt nicht.
     */
    private val backfillDone = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    /** Serialisiert das Laden der übrigen Standorte, damit parallele Refreshes nicht doppelt abrufen. */
    private val othersMutex = Mutex()

    override fun observeAllLocationsForDate(date: LocalDate): Flow<List<MealEntity>> =
        dao.observeForDateAllLocations(date)

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeForDate(date: LocalDate): Flow<List<MealEntity>> =
        settings.mensaLocationId.flatMapLatest { id -> dao.observeForDate(date, id) }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeAvailableDates(from: LocalDate): Flow<List<LocalDate>> =
        settings.mensaLocationId.flatMapLatest { id -> dao.observeAvailableDates(id, from) }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeSearchWindow(daysAhead: Int): Flow<List<MealEntity>> =
        settings.mensaLocationId.flatMapLatest { id ->
            val from = LocalDate.now()
            val to = from.plusDays(daysAhead.toLong())
            dao.observeRange(from, to, id)
        }

    // Hinweise kommen aus dem persistenten Cache, damit sie nicht erst nach dem
    // Netz-Refresh aufpoppen. Veraltete Einträge filtert `covers(date)` weg.
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeAnnouncements(date: LocalDate): Flow<List<Announcement>> =
        settings.mensaLocationId.flatMapLatest { id ->
            extras.observeAnnouncements(id).map { list ->
                list.filter { it.covers(date) }.distinctBy { it.text }
            }
        }

    // Persistierte Öffnungszeiten wärmen nebenbei den In-Memory-Lookup in MensaHours,
    // damit auch Aufrufer ohne eigene Blöcke (Home-Kachel) die echten Zeiten sehen.
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeOpeningHours(): Flow<List<OpeningHourBlock>> =
        settings.mensaLocationId.flatMapLatest { id ->
            extras.observeOpeningHours(id).onEach { MensaHours.updateFromApi(id, it) }
        }

    override suspend fun refresh(daysAhead: Int, force: Boolean): AppResult<Unit> = runCatchingApp {
        val locationId = settings.mensaLocationId.first()
        val from = LocalDate.now()
        val to = from.plusDays(daysAhead.toLong())
        if (!force) {
            val lastRefresh = settings.lastMensaRefreshEpoch.first()
            val age = System.currentTimeMillis() - lastRefresh
            if (lastRefresh > 0 && age < THROTTLE_MS) {
                // Gedrosselt, aber Standorte ganz ohne Plan (frisch nach dem Update,
                // neuer Standort) einmal je App-Lauf nachholen.
                launchOtherLocations(locationId, from, to, onlyMissing = true)
                return@runCatchingApp
            }
        }
        val result = api.fetchMenu(locationId, from, to)
        dao.replaceWindow(locationId, from, to, result.meals)
        dao.pruneOlderThan(locationId, from)
        extras.saveAnnouncements(locationId, result.announcements)
        extras.saveOpeningHours(locationId, result.openingHours)
        settings.setLastMensaRefreshEpoch(System.currentTimeMillis())
        checkFavorites()
        launchOtherLocations(locationId, from, to, onlyMissing = false)
    }

    /**
     * Die übrigen Standorte laden abgekoppelt im App-Scope: der Refresh der eigenen
     * Mensa (Spinner, Prefetch-Kette) wartet nicht auf sie, und ein hängender
     * Standort hält nichts auf. Die Daten erscheinen über Room von selbst im Vergleich.
     */
    private fun launchOtherLocations(selectedId: Int, from: LocalDate, to: LocalDate, onlyMissing: Boolean) {
        appScope.launch {
            othersMutex.withLock { refreshOtherLocations(selectedId, from, to, onlyMissing) }
        }
    }

    /**
     * Lädt die Speisepläne der übrigen Standorte für den Mensen-Vergleich. Scheitert
     * einer, fehlt nur er: der Refresh der eigenen Mensa ist davon unabhängig.
     * Hinweise und Öffnungszeiten bleiben der gewählten Mensa vorbehalten.
     */
    private suspend fun refreshOtherLocations(
        selectedId: Int,
        from: LocalDate,
        to: LocalDate,
        onlyMissing: Boolean
    ) {
        for (location in HildesheimLocations) {
            if (location.id == selectedId) continue
            try {
                if (onlyMissing) {
                    if (location.id in backfillDone) continue
                    if (dao.countFrom(location.id, from) > 0) continue
                }
                val result = api.fetchMenu(location.id, from, to)
                dao.replaceWindow(location.id, from, to, result.meals)
                dao.pruneOlderThan(location.id, from)
                backfillDone.add(location.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Mensa-Standort ${location.id} nicht geladen")
            }
        }
    }

    /**
     * Lieblingsgericht-Alarm auf dem frisch geladenen Plan. Ein Fehler dort darf den
     * Refresh nicht scheitern lassen: der Speiseplan ist ja da.
     */
    private suspend fun checkFavorites() {
        try {
            favoriteWatcher.check()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Lieblingsgericht-Check fehlgeschlagen")
        }
    }

    override suspend fun currentLocationId(): Int = settings.mensaLocationId.first()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class MensaRepositoryModule {

    @Binds
    @Singleton
    abstract fun bindMensaRepository(impl: MensaRepositoryImpl): MensaRepository
}
