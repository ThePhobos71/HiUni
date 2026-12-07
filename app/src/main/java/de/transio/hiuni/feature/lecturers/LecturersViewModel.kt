package de.transio.hiuni.feature.lecturers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.search.PendingSearchSelection
import de.transio.hiuni.core.search.SearchSelectionHolder
import de.transio.hiuni.core.search.collectPending
import de.transio.hiuni.feature.lecturers.LecturerSchedulePlanner.NowStatus
import de.transio.hiuni.feature.lecturers.LecturerSchedulePlanner.Overview
import de.transio.hiuni.feature.lecturers.data.LecturerRepository
import de.transio.hiuni.feature.lecturers.data.LecturerSchedule
import de.transio.hiuni.feature.lecturers.data.LsfPerson
import de.transio.hiuni.feature.rooms.data.LoadProgress
import de.transio.hiuni.feature.rooms.data.RoomIcsParser
import de.transio.hiuni.feature.rooms.data.RoomRef
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZonedDateTime
import javax.inject.Inject

data class LecturersUiState(
    val query: String = "",
    val isSearching: Boolean = false,
    /** `null`: noch nicht gesucht. */
    val persons: List<LsfPerson>? = null,
    val selected: LsfPerson? = null,
    val schedule: LecturerSchedule? = null,
    /** Nicht `null`, solange der Plan geladen wird. */
    val progress: LoadProgress? = null,
    val error: String? = null,
    val status: NowStatus? = null,
    val overview: Overview? = null
) {
    val isLoading: Boolean get() = progress != null
    val headline: String? get() = status?.let(LecturerSchedulePlanner::headline)
}

/**
 * Lehrenden-Übersicht: Person im LSF suchen, wählen, Plan laut LSF sehen.
 *
 * Abrufe nur auf Wunsch: Suche abschicken (ein Abruf) bzw. Person wählen (Plan laden,
 * es sei denn, er ist von heute gemerkt). Bei genau einem Treffer wird die Person
 * direkt gewählt. Der Stand "gerade/heute noch" läuft im Minutentakt mit.
 */
@HiltViewModel
class LecturersViewModel @Inject constructor(
    private val repository: LecturerRepository,
    private val searchSelection: SearchSelectionHolder,
    private val clock: Clock
) : ViewModel() {

    private val _state = MutableStateFlow(LecturersUiState())
    val state: StateFlow<LecturersUiState> = _state.asStateFlow()

    private var job: Job? = null

    init {
        viewModelScope.launch {
            searchSelection.collectPending<PendingSearchSelection.LecturerQuery> { selection ->
                setQuery(selection.query)
                search()
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(TICK_MS)
                recompute()
            }
        }
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
    }

    /** Suche abschicken: Personen mit diesem Nachnamen im LSF. */
    fun search() {
        val query = _state.value.query.trim()
        if (query.isEmpty()) return
        job?.cancel()
        _state.update {
            it.copy(
                isSearching = true, persons = null, selected = null, schedule = null,
                progress = null, error = null, status = null, overview = null
            )
        }
        job = viewModelScope.launch {
            when (val result = repository.searchPersons(query)) {
                is AppResult.Success -> {
                    _state.update { it.copy(isSearching = false, persons = result.data) }
                    result.data.singleOrNull()?.let { showPerson(it) }
                }
                is AppResult.Failure -> _state.update {
                    it.copy(isSearching = false, persons = emptyList(), error = messageFor(result.error))
                }
            }
        }
    }

    fun selectPerson(person: LsfPerson) {
        job?.cancel()
        job = viewModelScope.launch { showPerson(person) }
    }

    /** Zurück zur Trefferliste. */
    fun backToResults() {
        job?.cancel()
        _state.update { it.copy(selected = null, schedule = null, progress = null, error = null, status = null, overview = null) }
    }

    /**
     * Raum antippen: im Raumfinder vormerken. `false`, wenn der Raumfinder ihn nicht
     * zeigt (dann bleibt der Screen stehen).
     */
    fun openRoom(room: RoomRef): Boolean {
        val campus = room.campus ?: return false
        if (!room.inRoomFinder) return false
        searchSelection.stage(PendingSearchSelection.Room(room.code, campus))
        return true
    }

    /** Plan der gewählten Person neu laden. */
    fun reload() {
        val person = _state.value.selected ?: return
        job?.cancel()
        job = viewModelScope.launch { load(person) }
    }

    private suspend fun showPerson(person: LsfPerson) {
        _state.update { it.copy(selected = person, schedule = null, error = null, status = null, overview = null) }
        val cached = runCatching { repository.cached(person) }.getOrNull()
        if (cached != null) {
            _state.update { it.copy(schedule = cached) }
            recompute()
        } else {
            load(person)
        }
    }

    private suspend fun load(person: LsfPerson) {
        _state.update { it.copy(progress = LoadProgress(0, 0), error = null) }
        val result = repository.loadSchedule(person) { progress ->
            _state.update { if (it.progress != null) it.copy(progress = progress) else it }
        }
        if (_state.value.selected != person) return
        when (result) {
            is AppResult.Success -> _state.update { it.copy(schedule = result.data, progress = null) }
            is AppResult.Failure -> _state.update { it.copy(progress = null, error = messageFor(result.error)) }
        }
        recompute()
    }

    private fun recompute() {
        val now: LocalDateTime = ZonedDateTime.ofInstant(clock.instant(), RoomIcsParser.BERLIN).toLocalDateTime()
        _state.update { s ->
            val schedule = s.schedule
            if (schedule == null) {
                s.copy(status = null, overview = null)
            } else {
                s.copy(
                    status = LecturerSchedulePlanner.status(schedule.terms, now),
                    overview = LecturerSchedulePlanner.overview(schedule.terms, now.toLocalDate())
                )
            }
        }
    }

    private fun messageFor(t: Throwable): String = when (t) {
        is IOException -> "LSF nicht erreichbar. Prüfe deine Verbindung und versuch es erneut."
        else -> t.message ?: "Daten aus dem LSF konnten nicht geladen werden"
    }

    private companion object {
        const val TICK_MS = 60_000L
    }
}
