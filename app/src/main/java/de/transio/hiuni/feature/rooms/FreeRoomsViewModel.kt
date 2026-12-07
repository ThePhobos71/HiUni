package de.transio.hiuni.feature.rooms

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.search.PendingSearchSelection
import de.transio.hiuni.core.search.SearchSelectionHolder
import de.transio.hiuni.core.search.collectPending
import de.transio.hiuni.feature.rooms.data.Campus
import de.transio.hiuni.feature.rooms.data.FreeRoomCalculator
import de.transio.hiuni.feature.rooms.data.FreeRoomsRepository
import de.transio.hiuni.feature.rooms.data.FreeRoomsResult
import de.transio.hiuni.feature.rooms.data.FreeRoomsStore
import de.transio.hiuni.feature.rooms.data.LoadProgress
import de.transio.hiuni.feature.rooms.data.LsfRoom
import de.transio.hiuni.feature.rooms.data.RoomIcsParser
import de.transio.hiuni.feature.rooms.data.WeekSnapshot
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.ZonedDateTime
import javax.inject.Inject

data class FreeRoomsUiState(
    val today: LocalDate = LocalDate.MIN,
    /** Wählbare Tage: heute bis einschließlich heute plus [FreeRoomsViewModel.DAYS_AHEAD]. */
    val dayOptions: List<LocalDate> = emptyList(),
    /** Gewählter Tag, `null` = heute. Immer nach [today], sonst fällt er auf heute zurück. */
    val chosenDay: LocalDate? = null,
    /** Gewählter Campus, `null` bis zur ersten Wahl. */
    val campus: Campus? = null,
    /**
     * Gewählte Uhrzeit in Minuten ab Mitternacht, `null` = "Jetzt" (nur heute). An
     * einem anderen Tag ist immer eine volle Stunde gewählt.
     */
    val chosenMinute: Int? = null,
    /** Minute, für die [result] berechnet ist ("Jetzt" oder [chosenMinute]). */
    val atMinute: Int = 0,
    /** Wählbare Uhrzeiten (volle Stunden): heute die späteren, sonst 8 bis 20 Uhr. */
    val timeOptions: List<Int> = emptyList(),
    /** Stand der Woche von [day]; `null`, solange er fehlt (dann ist kein Raum frei). */
    val snapshot: WeekSnapshot? = null,
    val result: FreeRoomsResult = FreeRoomsResult(),
    /** Nicht `null`, solange geladen wird. */
    val progress: LoadProgress? = null,
    val error: String? = null,
    /**
     * Der gezeigte Stand war vom Vortag und wurde nach Mitternacht verworfen. Der
     * Screen bietet dann das Laden an, statt leer zu bleiben.
     */
    val snapshotExpired: Boolean = false,
    /** Raum aus der Spotlight-Suche, oben als eigene Karte gezeigt und in der Liste markiert. */
    val focusCode: String? = null,
    /** Status des [focusCode]-Raums ("frei bis 16:00"), `null` solange kein Stand da ist. */
    val focusStatus: String? = null,
    /** Der Raum ist zur gewählten Zeit frei (für die Farbe der Karte). */
    val focusFree: Boolean = false
) {
    val isLoading: Boolean get() = progress != null
    val missing: List<LsfRoom> get() = snapshot?.missing.orEmpty()

    /** Tag, für den gesucht wird. */
    val day: LocalDate get() = chosenDay ?: today
    val isToday: Boolean get() = chosenDay == null
}

/**
 * Raumfinder: Campus wählen, sofort die freien Räume sehen, heute oder an einem der
 * nächsten sechs Tage.
 *
 * Geladen wird nur auf Wunsch (Campus-Wahl, Tag in einer noch nicht geladenen Woche,
 * Neuladen, fehlende nachholen), nie im Hintergrund. Ein heute geladener Stand der
 * Woche aus dem Zwischenspeicher wird ohne Abruf gezeigt. Die Uhr läuft im
 * Minutentakt mit, damit "Jetzt" aktuell bleibt; nach Mitternacht wird der Stand vom
 * Vortag verworfen, und ein gewählter Tag, der nun heute oder vorbei ist, wird zu "Heute".
 * Tag und Uhrzeit werden nicht gespeichert.
 */
@HiltViewModel
class FreeRoomsViewModel @Inject constructor(
    private val repository: FreeRoomsRepository,
    private val store: FreeRoomsStore,
    private val clock: Clock,
    private val searchSelection: SearchSelectionHolder
) : ViewModel() {

    private val _state = MutableStateFlow(FreeRoomsUiState())
    val state: StateFlow<FreeRoomsUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    /** Montag der Woche, die gerade geladen wird, `null` ohne laufendes Laden. */
    private var loadingWeek: LocalDate? = null

    /**
     * Vom Nutzer gewählte Uhrzeit, `null` = keine Wahl ("Jetzt" bzw. Voreinstellung).
     * Bleibt beim Tageswechsel stehen und gilt, wo sie wählbar ist.
     */
    private var pickedMinute: Int? = null

    init {
        recompute()
        viewModelScope.launch {
            val remembered = runCatching { store.selectedCampus.first() }.getOrNull()
            if (remembered != null && _state.value.campus == null) showCampus(remembered, persist = false)
        }
        viewModelScope.launch {
            while (true) {
                delay(TICK_MS)
                recompute()
            }
        }
        // Raum aus der Spotlight-Suche: Campus wählen (lädt nur ohne heutigen Stand)
        // und den Raum hervorheben. Der gewählte Tag bleibt.
        viewModelScope.launch {
            searchSelection.collectPending<PendingSearchSelection.Room> { selection ->
                focus(selection.code, selection.campus)
            }
        }
    }

    private fun focus(code: String, campus: Campus) {
        _state.update { it.copy(focusCode = code) }
        val s = _state.value
        if (s.campus != campus || (s.snapshot == null && !s.isLoading)) {
            showCampus(campus, persist = true)
        } else {
            recompute()
        }
    }

    /** Schließt die Karte "Gesuchter Raum". */
    fun clearFocus() {
        _state.update { it.copy(focusCode = null, focusStatus = null, focusFree = false) }
    }

    /** Campus-Pill: zeigt den heutigen Stand der Woche oder lädt ihn. */
    fun selectCampus(campus: Campus) {
        // Ein anderer Campus passt nicht mehr zum gesuchten Raum.
        if (campus != _state.value.campus) clearFocus()
        if (campus == _state.value.campus && (_state.value.snapshot != null || _state.value.isLoading)) return
        showCampus(campus, persist = true)
    }

    /**
     * Tages-Pill. Ein Tag derselben Woche kommt aus dem vorhandenen Stand; für eine
     * andere Woche wird deren Stand aus dem Speicher genommen oder einmal geladen.
     */
    fun selectDay(date: LocalDate) {
        _state.update { it.copy(chosenDay = date.takeIf { d -> d.isAfter(it.today) }) }
        recompute()
        val s = _state.value
        val campus = s.campus ?: return
        if (s.snapshot != null) return
        if (s.isLoading && loadingWeek == FreeRoomsRepository.weekStart(s.day)) return
        showCampus(campus, persist = false)
    }

    /** Uhrzeit-Pill: `null` = "Jetzt" (an anderen Tagen: Voreinstellung), sonst Minute ab Mitternacht. */
    fun selectTime(minute: Int?) {
        pickedMinute = minute
        recompute()
    }

    /** Manuelles Neuladen der Woche des gewählten Tages. */
    fun reload() {
        val campus = _state.value.campus ?: return
        val day = _state.value.day
        startLoad(day) { repository.load(campus, day, ::onProgress) }
    }

    /** Lädt nur die Räume der Woche nach, die beim letzten Mal gefehlt haben. */
    fun retryMissing() {
        val campus = _state.value.campus ?: return
        val day = _state.value.day
        startLoad(day) { repository.retryMissing(campus, day, ::onProgress) }
    }

    private fun showCampus(campus: Campus, persist: Boolean) {
        loadJob?.cancel()
        loadingWeek = null
        _state.update {
            it.copy(campus = campus, snapshot = null, progress = null, error = null, snapshotExpired = false)
        }
        recompute()
        val day = _state.value.day
        loadJob = viewModelScope.launch {
            if (persist) runCatching { store.setCampus(campus) }
            val cached = runCatching { repository.cached(campus, day) }.getOrNull()
            if (cached != null) {
                _state.update { it.copy(snapshot = cached) }
                recompute()
            } else {
                runLoad(day) { repository.load(campus, day, ::onProgress) }
            }
        }
    }

    private fun startLoad(day: LocalDate, block: suspend () -> AppResult<WeekSnapshot>) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch { runLoad(day, block) }
    }

    private suspend fun runLoad(day: LocalDate, block: suspend () -> AppResult<WeekSnapshot>) {
        val campus = _state.value.campus
        val week = FreeRoomsRepository.weekStart(day)
        loadingWeek = week
        _state.update { it.copy(progress = LoadProgress(0, 0), error = null, snapshotExpired = false) }
        val result = try {
            block()
        } finally {
            if (loadingWeek == week) loadingWeek = null
        }
        // Inzwischen anderer Campus oder andere Woche gewählt: dieses Ergebnis nicht zeigen.
        if (_state.value.campus != campus || FreeRoomsRepository.weekStart(_state.value.day) != week) {
            _state.update { it.copy(progress = null) }
            return
        }
        when (result) {
            is AppResult.Success -> _state.update { it.copy(snapshot = result.data, progress = null, error = null) }
            is AppResult.Failure -> _state.update { it.copy(progress = null, error = messageFor(result.error)) }
        }
        recompute()
    }

    private fun onProgress(progress: LoadProgress) {
        _state.update { if (it.progress != null) it.copy(progress = progress) else it }
    }

    /** Aktualisiert Datum, Tagesauswahl, "Jetzt", Uhrzeit-Auswahl und Ergebnis. */
    private fun recompute() {
        val now = ZonedDateTime.ofInstant(clock.instant(), RoomIcsParser.BERLIN)
        val today = now.toLocalDate()
        val nowMinute = now.hour * 60 + now.minute
        _state.update { s ->
            val dayOptions = (0..DAYS_AHEAD).map { today.plusDays(it.toLong()) }
            val chosenDay = s.chosenDay?.takeIf { it.isAfter(today) && it in dayOptions }
            val day = chosenDay ?: today
            val isToday = chosenDay == null
            val options = if (isToday) timeOptionsAfter(nowMinute) else fullDayOptions()
            val picked = pickedMinute?.takeIf { it in options }
            val chosen = if (isToday) picked else picked ?: defaultMinuteOtherDay(nowMinute)
            val at = chosen ?: nowMinute
            val fresh = s.snapshot?.takeIf { it.loadedOn == today.toString() }
            val rooms = fresh?.roomsOn(day)
            val snapshot = fresh?.takeIf { rooms != null }
            val result = rooms?.let { FreeRoomCalculator.evaluate(it, at) } ?: FreeRoomsResult()
            val focusFree = result.free.firstOrNull { it.room.code == s.focusCode }
            val focusBusy = result.busy.firstOrNull { it.room.code == s.focusCode }
            s.copy(
                today = today,
                dayOptions = dayOptions,
                chosenDay = chosenDay,
                snapshot = snapshot,
                snapshotExpired = s.snapshotExpired || (s.snapshot != null && fresh == null),
                chosenMinute = chosen,
                atMinute = at,
                timeOptions = options,
                result = result,
                focusStatus = focusFree?.let { FreeRoomCalculator.statusText(it, isToday) }
                    ?: focusBusy?.let { FreeRoomCalculator.statusText(it, isToday) },
                focusFree = focusFree != null
            )
        }
    }

    private fun messageFor(t: Throwable): String = when (t) {
        is IOException -> "LSF nicht erreichbar. Prüfe deine Verbindung und versuch es erneut."
        else -> t.message ?: "Raumpläne konnten nicht geladen werden"
    }

    companion object {
        private const val TICK_MS = 60_000L

        /** Wie viele Tage nach heute wählbar sind (eine Woche voraus). */
        const val DAYS_AHEAD = 6

        /** Früheste wählbare Uhrzeit an einem anderen Tag (volle Stunde). */
        const val FIRST_HOUR = 8

        /** Späteste wählbare Uhrzeit (volle Stunde). */
        const val LAST_HOUR = 20

        /** Volle Stunden nach [nowMinute] bis einschließlich [LAST_HOUR] Uhr. */
        fun timeOptionsAfter(nowMinute: Int): List<Int> =
            ((nowMinute / 60) + 1..LAST_HOUR).map { it * 60 }

        /** Volle Stunden von [FIRST_HOUR] bis [LAST_HOUR] Uhr für einen anderen Tag. */
        fun fullDayOptions(): List<Int> = (FIRST_HOUR..LAST_HOUR).map { it * 60 }

        /**
         * Voreinstellung an einem anderen Tag: die nächste volle Stunde nach [nowMinute],
         * wenn sie zwischen [FIRST_HOUR] und [LAST_HOUR] Uhr liegt, sonst [FIRST_HOUR] Uhr.
         */
        fun defaultMinuteOtherDay(nowMinute: Int): Int {
            val next = nowMinute / 60 + 1
            return (if (next in FIRST_HOUR..LAST_HOUR) next else FIRST_HOUR) * 60
        }

        private val SHORT_WEEKDAYS = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

        /** "Heute", "Morgen", sonst Wochentag kurz mit Datum wie "Mi 9.12.". */
        fun dayLabel(date: LocalDate, today: LocalDate): String = when (date) {
            today -> "Heute"
            today.plusDays(1) -> "Morgen"
            else -> "${SHORT_WEEKDAYS[date.dayOfWeek.value - 1]} ${date.dayOfMonth}.${date.monthValue}."
        }
    }
}
