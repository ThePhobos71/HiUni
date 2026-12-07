package de.transio.hiuni.feature.courses

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.transio.hiuni.core.common.LoadStatus
import de.transio.hiuni.core.notifications.lecture.CourseNotificationPrefs
import de.transio.hiuni.core.notifications.lecture.CourseNotificationPrefsStore
import de.transio.hiuni.core.search.PendingSearchSelection
import de.transio.hiuni.core.search.SearchSelectionHolder
import de.transio.hiuni.core.search.collectPending
import de.transio.hiuni.core.sync.LsfSyncScheduler
import de.transio.hiuni.feature.courses.data.CourseEntity
import de.transio.hiuni.feature.courses.data.CourseRepository
import de.transio.hiuni.feature.grades.data.GradeEntity
import de.transio.hiuni.feature.grades.data.GradesRepository
import de.transio.hiuni.feature.learnweb.data.LearnwebCourse
import de.transio.hiuni.feature.learnweb.data.LearnwebRepository
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Kurse werden ausschließlich über den LSF-Import (Settings) angelegt und gelöscht.
 * Der User kann pro Kurs nur seine eigenen Tracking-Felder editieren — Stammdaten
 * (Name, Dozent, LP, Semester, Raum) sind read-only weil sie beim nächsten Sync
 * sowieso vom LSF überschrieben werden.
 *
 * Semester-Switcher: default ist das neueste vorhandene Semester. User kann via
 * Chip-Row in der UI wechseln; die Auswahl überlebt nicht App-Restart (kein DataStore).
 */
@HiltViewModel
class CoursesViewModel @Inject constructor(
    private val repository: CourseRepository,
    private val gradesRepository: GradesRepository,
    private val lsfSyncScheduler: LsfSyncScheduler,
    private val searchSelection: SearchSelectionHolder,
    private val notificationPrefs: CourseNotificationPrefsStore,
    learnwebRepository: LearnwebRepository
) : ViewModel() {

    private val _selectedId = MutableStateFlow<String?>(null)
    private val _editing = MutableStateFlow<CourseEntity?>(null)
    private val _selectedSemester = MutableStateFlow<String?>(null)
    private val _isRefreshing = MutableStateFlow(false)

    val state: StateFlow<CoursesUiState> = combine(
        repository.observeAll(),
        gradesRepository.observeAll(),
        _selectedId,
        _editing,
        _selectedSemester,
        _isRefreshing,
        notificationPrefs.observeAll(),
        learnwebRepository.observeCourses()
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val courses = values[0] as List<CourseEntity>
        @Suppress("UNCHECKED_CAST")
        val grades = values[1] as List<GradeEntity>
        val selectedId = values[2] as String?
        val editing = values[3] as CourseEntity?
        val userSemester = values[4] as String?
        val refreshing = values[5] as Boolean
        @Suppress("UNCHECKED_CAST")
        val prefs = values[6] as Map<String, CourseNotificationPrefs>
        @Suppress("UNCHECKED_CAST")
        val learnwebCourses = values[7] as List<LearnwebCourse>
        // Wenn der User noch nichts gewählt hat → neuestes Semester aus der Liste.
        val semesters = courses.map { it.semester }
            .filter { it.isNotBlank() }
            .distinct()
            .sortedByDescending(::semesterSortKey)
        val effectiveSemester = userSemester?.takeIf { it in semesters }
            ?: semesters.firstOrNull()
        CoursesUiState(
            courses = courses,
            grades = grades,
            selectedSemester = effectiveSemester,
            selectedCourseId = selectedId,
            editing = editing,
            load = LoadStatus(isRefreshing = refreshing),
            isContentLoaded = true,
            notificationPrefs = prefs,
            learnwebCourses = learnwebCourses
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(60_000), CoursesUiState())

    init {
        // Deep-Link aus der Spotlight-Suche: Semester des Kurses einstellen und
        // direkt in seine Detail-Ansicht springen.
        viewModelScope.launch {
            searchSelection.collectPending<PendingSearchSelection.Course> { openCourse(it.course) }
        }
    }

    /**
     * Pull-to-Refresh: triggert den LSF-Sync, der auch die Kurse mitbringt.
     * Analog zu [de.transio.hiuni.feature.exams.ExamsViewModel.refresh] — der
     * Worker meldet kein synchrones Completion-Signal, daher bleibt der
     * Indicator 3 s sichtbar und der eigentliche Datenfluss kommt über
     * `observeAll()` automatisch nach.
     */
    fun refresh() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            lsfSyncScheduler.triggerNow()
            delay(3000L)
            _isRefreshing.value = false
        }
    }

    fun select(id: String?) { _selectedId.update { id } }

    /** Springe direkt in die Detail-Ansicht eines Kurses anhand seiner LSF-publishid. */
    fun selectByLsfId(lsfId: String) = viewModelScope.launch {
        repository.findByLsfId(lsfId)?.let { course ->
            _selectedSemester.update { course.semester }
            _selectedId.update { course.id }
        }
    }

    private fun openCourse(course: CourseEntity) {
        _editing.update { null }
        if (course.semester.isNotBlank()) _selectedSemester.update { course.semester }
        _selectedId.update { course.id }
    }

    fun selectSemester(semester: String) { _selectedSemester.update { semester } }

    fun startEdit(course: CourseEntity) { _editing.update { course } }

    fun dismissSheet() { _editing.update { null } }

    // ── Mitteilungen je Kurs ────────────────────────────────────────────────
    //
    // Schreiben nur in den Einstellungs-Store. Der LiveLectureScheduler beobachtet
    // ihn und plant Live-Anzeige und Erinnerungen sofort neu.

    fun setLiveEnabled(course: CourseEntity, enabled: Boolean) = viewModelScope.launch {
        notificationPrefs.setLiveEnabled(CourseNotificationPrefs.keyFor(course), enabled)
    }

    /** `null` = Erinnerung aus. */
    fun setReminderMinutes(course: CourseEntity, minutes: Int?) = viewModelScope.launch {
        notificationPrefs.setReminderMinutes(CourseNotificationPrefs.keyFor(course), minutes)
    }

    fun save(course: CourseEntity) = viewModelScope.launch {
        repository.upsert(course)
        dismissSheet()
    }

    // ── Notes-Autosave ──────────────────────────────────────────────────────
    //
    // Pro Keystroke kommt ein (courseId, notes)-Paar rein. Wir debouncen 500ms,
    // damit nur die letzte Pause-Variante in die DB geschrieben wird, statt jede
    // Buchstaben-Änderung einzeln. Course-spezifische DistinctUntilChanged-Logik
    // brauchen wir nicht — REPLACE-Upsert ist idempotent.

    private val _notesEdits = MutableSharedFlow<Pair<String, String>>(
        extraBufferCapacity = 16
    )

    init {
        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            _notesEdits
                .debounce(500L)
                .collect { (courseId, notes) ->
                    val current = repository.findById(courseId) ?: return@collect
                    val clean = notes.takeIf { it.isNotBlank() }
                    if (current.notes == clean) return@collect
                    repository.upsert(current.copy(notes = clean))
                }
        }
    }

    /**
     * Setzt die Notiz für [courseId]. Aufruf pro Keystroke OK — wird gedebounced.
     * Beim ersten Wechsel zwischen Kursen geht ggf. ein pending Edit für den
     * vorigen Kurs trotzdem durch (debounce sammelt nicht nach Key).
     */
    fun updateNotes(courseId: String, notes: String) {
        _notesEdits.tryEmit(courseId to notes)
    }
}
