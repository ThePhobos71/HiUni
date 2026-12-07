package de.transio.hiuni.feature.learnweb

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.transio.hiuni.core.auth.CasSession
import de.transio.hiuni.core.auth.CasState
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.common.LoadStatus
import de.transio.hiuni.feature.learnweb.data.LearnwebAssignment
import de.transio.hiuni.feature.learnweb.data.LearnwebCourse
import de.transio.hiuni.feature.learnweb.data.LearnwebRepository
import de.transio.hiuni.feature.learnweb.files.LearnwebCourseKeys
import de.transio.hiuni.feature.learnweb.files.LearnwebFilesRepository
import de.transio.hiuni.feature.learnweb.files.LearnwebOfflineSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LearnwebUiState(
    val courses: List<LearnwebCourse> = emptyList(),
    /** Anstehende Assignment-Deadlines, sortiert nach Abgabe aufsteigend. */
    val upcomingAssignments: List<LearnwebAssignment> = emptyList(),
    val isAuthenticated: Boolean = false,
    /**
     * `true` sobald wir nach Cold-Start mindestens einen `refresh()`-Roundtrip
     * abgeschlossen haben (egal ob Erfolg oder Fehler). Wird im UI gebraucht,
     * um „noch nicht synchronisiert" vs. „synchronisiert, aber leer" zu
     * unterscheiden.
     */
    val initialSyncDone: Boolean = false,
    /**
     * Vereinheitlichter Lade-/Fehler-Status (siehe [LoadStatus]). Learnweb
     * nutzt `isRefreshing` + `error`; der Erst-Load-Zustand wird stattdessen
     * über [initialSyncDone] modelliert. Die Accessoren unten halten
     * `state.isRefreshing`/`errorMessage` in Screen und Tests unverändert lesbar.
     */
    val load: LoadStatus = LoadStatus.Idle,
    /**
     * `false` bis Room zum ersten Mal geliefert hat. Unterscheidet „noch nicht gelesen"
     * von „gelesen und leer", damit Empty-State und Status-Pill nicht vor dem Cache
     * mit falschem Inhalt aufblitzen.
     */
    val isContentLoaded: Boolean = false,
    /** Offline gespeicherte Learnweb-Dateien je Kurs-Schlüssel (nur Kurse mit mindestens einer Datei). */
    val offlineByCourse: Map<String, LearnwebOfflineSummary> = emptyMap()
) {
    fun offlineFor(course: LearnwebCourse): LearnwebOfflineSummary? =
        offlineByCourse[LearnwebCourseKeys.of(course.url, course.courseId)]

    /**
     * Offline-Dateien von Kursen, die nicht mehr in der Learnweb-Liste stehen
     * (Semesterwechsel). Sie werden nie still gelöscht, sondern bleiben hier
     * erreichbar und löschbar.
     */
    val formerCourses: List<LearnwebOfflineSummary>
        get() {
            val current = courses.mapTo(HashSet()) { LearnwebCourseKeys.of(it.url, it.courseId) }
            return offlineByCourse.values.filter { it.courseKey !in current }.sortedBy { it.courseName ?: it.courseKey }
        }

    val isRefreshing: Boolean get() = load.isRefreshing
    val errorMessage: String? get() = load.error
}

@HiltViewModel
class LearnwebViewModel @Inject constructor(
    private val repository: LearnwebRepository,
    private val casSession: CasSession,
    filesRepository: LearnwebFilesRepository
) : ViewModel() {

    private val _isRefreshing = MutableStateFlow(false)
    private val _initialSyncDone = MutableStateFlow(false)
    private val _error = MutableStateFlow<String?>(null)

    val state: StateFlow<LearnwebUiState> = combine(
        repository.observeCourses(),
        repository.observeUpcomingAssignments(),
        casSession.state,
        combine(_isRefreshing, _initialSyncDone, _error) { r, s, e -> Triple(r, s, e) },
        filesRepository.observeOfflineSummaries()
    ) { courses, assignments, casState, statusTriple, offline ->
        val (refreshing, syncDone, err) = statusTriple
        LearnwebUiState(
            courses = courses,
            upcomingAssignments = assignments,
            isAuthenticated = casState is CasState.Authenticated,
            initialSyncDone = syncDone,
            load = LoadStatus(isRefreshing = refreshing, error = err),
            isContentLoaded = true,
            offlineByCourse = offline.associateBy { it.courseKey }
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(60_000),
        // Login-Status ist synchron bekannt: kein kurzes „Mit Uni-Login anmelden".
        LearnwebUiState(isAuthenticated = casSession.state.value is CasState.Authenticated)
    )

    init {
        viewModelScope.launch {
            // Beim Cold-Start einmal probieren, nur wenn auth — sonst no-op
            // (Repository würde sonst sowieso direkt mit "keine Session" abbrechen).
            if (casSession.state.value is CasState.Authenticated) {
                triggerRefresh(force = false)
            } else {
                _initialSyncDone.value = true
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            triggerRefresh(force = true)
        }
    }

    fun consumeError() {
        _error.value = null
    }

    private suspend fun triggerRefresh(force: Boolean) {
        _isRefreshing.value = true
        try {
            when (val res = repository.refresh(force = force)) {
                is AppResult.Success -> _error.value = null
                is AppResult.Failure -> _error.value =
                    res.error.message ?: "Aktualisieren fehlgeschlagen"
            }
        } finally {
            _isRefreshing.value = false
            _initialSyncDone.value = true
        }
    }
}
