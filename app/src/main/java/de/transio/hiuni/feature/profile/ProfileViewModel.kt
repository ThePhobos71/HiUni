package de.transio.hiuni.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.transio.hiuni.core.auth.CasSession
import de.transio.hiuni.core.auth.CasState
import de.transio.hiuni.core.common.currentDateFlow
import de.transio.hiuni.core.datastore.SettingsDataStore
import de.transio.hiuni.feature.grades.data.GradesRepository
import de.transio.hiuni.feature.learnweb.data.LearnwebRepository
import de.transio.hiuni.feature.lsf.data.LsfExamsRepository
import de.transio.hiuni.feature.rooms.data.FreeRoomsStore
import de.transio.hiuni.feature.settings.data.locationById
import de.transio.hiuni.feature.settings.decodeNavTabs
import de.transio.hiuni.feature.todos.data.TodosRepository
import de.transio.hiuni.navigation.Destination
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject

/**
 * Profilseite: Kontodaten plus gruppierte Liste der Ziele mit Live-Infos.
 *
 * Beobachtet nur lokal gespeicherte Daten (Room, DataStore) und stößt selbst keinen
 * Sync an. Ziele, die in der unteren Leiste liegen, fallen weg (siehe
 * [ProfileGrouping.sections]); die Texte rechts baut [ProfileInfoText].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ProfileViewModel @Inject constructor(
    casSession: CasSession,
    settings: SettingsDataStore,
    gradesRepository: GradesRepository,
    examsRepository: LsfExamsRepository,
    todosRepository: TodosRepository,
    learnwebRepository: LearnwebRepository,
    freeRoomsStore: FreeRoomsStore,
    clock: Clock
) : ViewModel() {

    // Wie auf Home: geteilter Tagestakt, damit "nächste in N Tagen" um Mitternacht
    // weiterzählt und die Klausur-Abfrage ihr "heute" neu einfriert.
    private val today: Flow<LocalDate> = currentDateFlow(clock)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(0, 0), replay = 1)

    private val nextExamDate: Flow<LocalDate?> = today
        .flatMapLatest { examsRepository.observeUpcoming(limit = 1) }
        .map { exams -> exams.firstOrNull()?.examDate }

    private val liveData: Flow<ProfileLiveData> = combine(
        gradesRepository.observeSummary(),
        nextExamDate,
        todosRepository.observeOpenCount(),
        learnwebRepository.observeCourses().map { it.size },
        combine(freeRoomsStore.selectedCampus, settings.mensaLocationId) { campus, mensaId ->
            campus to locationById(mensaId)
        }
    ) { summary, examDate, todos, learnweb, (campus, mensa) ->
        ProfileLiveData(
            gpa = summary?.gpa,
            nextExamDate = examDate,
            openTodos = todos,
            learnwebCourses = learnweb,
            campus = campus,
            mensa = mensa
        )
    }

    private val barRoutes: Flow<Set<String>> = settings.navigationOrder
        .map { stored -> decodeNavTabs(stored).map { it.route }.toSet() }

    val state: StateFlow<ProfileUiState> = combine(
        casSession.profile,
        casSession.state,
        barRoutes,
        liveData,
        today
    ) { profile, casState, bar, live, day ->
        val isAuthenticated = casState is CasState.Authenticated
        ProfileUiState(
            profile = profile,
            isAuthenticated = isAuthenticated,
            sections = ProfileInfoText.rows(
                sections = ProfileGrouping.sections(Destination.all, bar),
                data = live,
                isAuthenticated = isAuthenticated,
                today = day
            )
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(60_000),
        // Bis die Flows liefern: Standard-Leiste und ruhige Untertitel, damit die
        // Liste nicht leer aufblitzt.
        initialValue = ProfileUiState.EMPTY.copy(
            sections = ProfileInfoText.rows(
                sections = ProfileGrouping.sections(
                    Destination.all,
                    Destination.defaultPrimary.map { it.route }.toSet()
                ),
                data = ProfileLiveData(),
                isAuthenticated = false,
                today = LocalDate.now(clock)
            )
        )
    )
}
