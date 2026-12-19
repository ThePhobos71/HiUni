package de.transio.hiuni.feature.notifications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.transio.hiuni.core.notifications.data.NotificationCategory
import de.transio.hiuni.core.notifications.data.NotificationKind
import de.transio.hiuni.core.notifications.data.NotificationLogEntity
import de.transio.hiuni.core.search.PendingSearchSelection
import de.transio.hiuni.core.search.SearchSelectionHolder
import de.transio.hiuni.feature.email.data.EmailEntity
import de.transio.hiuni.feature.email.data.MailNotificationPlanner
import de.transio.hiuni.core.notifications.data.NotificationLogRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.inject.Inject

@HiltViewModel
class NotificationsViewModel @Inject constructor(
    private val repository: NotificationLogRepository,
    private val searchSelection: SearchSelectionHolder
) : ViewModel() {

    private val _isRefreshing = MutableStateFlow(false)
    private val _selectedCategory = MutableStateFlow<NotificationCategory?>(null)

    val state: StateFlow<NotificationsUiState> = combine(
        repository.observeRecent(),
        repository.observeUnreadCount(),
        _isRefreshing,
        _selectedCategory
    ) { items, unread, refreshing, selected ->
        // Verfügbare Kategorien in kanonischer Enum-Reihenfolge, aber nur die,
        // die auch wirklich vorkommen — leere Pills wären Rauschen.
        val present = items.map { NotificationCategory.of(it.kind) }.toSet()
        val available = NotificationCategory.entries.filter { it in present }
        // Ein zuvor gewählter Filter, dessen Kategorie nicht mehr existiert (alles
        // gelöscht), fällt auf „Alle" zurück.
        val effectiveSelected = selected?.takeIf { it in present }
        val visible = if (effectiveSelected == null) items
        else items.filter { NotificationCategory.of(it.kind) == effectiveSelected }
        NotificationsUiState(
            items = visible,
            unreadCount = unread,
            isRefreshing = refreshing,
            selectedCategory = effectiveSelected,
            availableCategories = available
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(60_000), NotificationsUiState())

    init {
        // Beim Aufruf des Push-Centers ältere Einträge wegräumen — der User
        // sieht ohnehin nur frische Mitteilungen, Historie wandert sonst ins
        // Nichts und treibt die DB-Größe in die Höhe.
        viewModelScope.launch {
            runCatching {
                repository.prune(olderThan = Instant.now().minus(30, ChronoUnit.DAYS))
            }
        }
    }

    /** Setzt den Kategorie-Filter. `null` = „Alle". */
    fun selectCategory(category: NotificationCategory?) {
        _selectedCategory.value = category
    }

    /**
     * Vor dem Sprung ins Feature: Mail-Einträge mit UID im Schlüssel (siehe
     * [MailNotificationPlanner.refKeyFor]) merken genau diese Mail vor, im Posteingang
     * oder im Server-Ordner; das Postfach öffnet sie dann wie beim Tipp auf die
     * OS-Mitteilung. Ältere Einträge ohne UID führen weiter nur ins Postfach.
     */
    fun prepareOpen(entry: NotificationLogEntity) {
        if (entry.kind != NotificationKind.MAIL) return
        val key = MailNotificationPlanner.keyFromRefKey(entry.refKey) ?: return
        val target = if (key.folder == EmailEntity.FOLDER_INBOX) {
            PendingSearchSelection.InboxMail(key.uid)
        } else {
            PendingSearchSelection.FolderMail(key.folder, key.uid)
        }
        searchSelection.stage(target)
    }

    fun markRead(id: Long) {
        viewModelScope.launch { repository.markRead(id) }
    }

    fun markAllRead() {
        viewModelScope.launch { repository.markAllRead() }
    }

    fun delete(id: Long) {
        viewModelScope.launch { repository.delete(id) }
    }

    /**
     * Pull-to-Refresh: nichts Server-seitiges zu syncen — der Center ist lokal.
     * Wir nutzen die Geste als sichtbares "frische Sicht"-Ack + Trigger fürs
     * Prune. ~600ms Indicator-Dauer gibt dem User Feedback ohne ihn warten zu
     * lassen.
     */
    fun refresh() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            runCatching {
                repository.prune(olderThan = Instant.now().minus(30, ChronoUnit.DAYS))
            }
            delay(600L)
            _isRefreshing.value = false
        }
    }
}
