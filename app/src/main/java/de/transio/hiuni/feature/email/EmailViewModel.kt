package de.transio.hiuni.feature.email

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.datastore.SettingsDataStore
import de.transio.hiuni.core.search.PendingSearchSelection
import de.transio.hiuni.core.search.SearchSelectionHolder
import de.transio.hiuni.core.search.collectPending
import de.transio.hiuni.core.security.CredentialsManager
import de.transio.hiuni.feature.calendar.data.CalendarRepository
import de.transio.hiuni.feature.calendar.data.CustomEventEntity
import de.transio.hiuni.feature.email.data.EmailAttachment
import de.transio.hiuni.feature.email.data.EmailAttachments
import de.transio.hiuni.feature.email.data.EmailEntity
import de.transio.hiuni.feature.email.data.EmailRepository
import de.transio.hiuni.feature.email.data.IcsInvite
import de.transio.hiuni.feature.email.data.folders.MailFolderEntity
import de.transio.hiuni.feature.email.data.folders.MailFolderRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.Duration
import de.transio.hiuni.core.security.MailUnlockSession
import de.transio.hiuni.feature.email.data.MailCategorizer
import de.transio.hiuni.feature.email.data.MailCategory
import javax.inject.Inject

@HiltViewModel
class EmailViewModel @Inject constructor(
    private val repository: EmailRepository,
    private val credentialsManager: CredentialsManager,
    private val calendarRepository: CalendarRepository,
    private val settings: SettingsDataStore,
    @ApplicationContext private val context: Context,
    private val searchSelection: SearchSelectionHolder,
    private val unlockSession: MailUnlockSession
) : ViewModel() {

    private val _folder = MutableStateFlow(EmailFolder.INBOX)
    /** Filter im Posteingang, `null` = alle. Gilt nur für [EmailFolder.INBOX]. */
    private val _category = MutableStateFlow<MailCategory?>(null)
    /** Pfad des geöffneten Server-Ordners, `null` = einer der festen Ordner aus [_folder]. */
    private val _serverPath = MutableStateFlow<String?>(null)
    private val _isFolderSheetOpen = MutableStateFlow(false)
    private val _isRefreshingFolders = MutableStateFlow(false)
    private val _isSearchOpen = MutableStateFlow(false)
    private val _searchQuery = MutableStateFlow("")
    private val _selectedId = MutableStateFlow<Long?>(null)
    // Aus der Spotlight-Suche geöffnete Mail. Die Ordnerliste zeigt nur die 200
    // neuesten Mails; ein älterer Treffer steht dort nicht drin und dient deshalb als
    // Rückfall, damit das Detail trotzdem aufgeht.
    private val _openedFromSearch = MutableStateFlow<EmailEntity?>(null)
    private val _bodyPlain = MutableStateFlow<String?>(null)
    private val _bodyHtml = MutableStateFlow<String?>(null)
    private val _attachments = MutableStateFlow<List<EmailAttachment>>(emptyList())
    private val _invite = MutableStateFlow<IcsInvite?>(null)
    private val _downloadingPart = MutableStateFlow<Int?>(null)
    private val _isRefreshing = MutableStateFlow(false)
    // Nur für den allerersten Load (kein Cache) getrennt von _isRefreshing (Pull-to-
    // Refresh über vorhandenem Cache) — steuert Skeleton vs. Snackbar-Fehler.
    private val _isLoading = MutableStateFlow(false)
    private val _isLoadingBody = MutableStateFlow(false)
    private val _error = MutableStateFlow<String?>(null)
    private val _info = MutableStateFlow<String?>(null)
    private val _hasCredentials = MutableStateFlow(credentialsManager.hasCredentials())
    private val _swipeRight = MutableStateFlow(MailSwipeAction.DEFAULT_RIGHT)
    private val _swipeLeft = MutableStateFlow(MailSwipeAction.DEFAULT_LEFT)
    private val _requiresBiometric = MutableStateFlow(false)
    // Entsperrt für die ganze App-Sitzung (siehe MailUnlockSession), nicht nur für
    // diesen Screen: sonst müsste jede Mail, auch aus einer Mitteilung, neu entsperrt werden.
    private val _isUnlocked = unlockSession.isUnlocked

    // Debounce nur den Query-Stream — Folder-Wechsel sollen sofort durchschlagen,
    // damit die Liste nicht "hängt" wenn man zwischen Posteingang/Gesendet/Markiert
    // wechselt während noch Text im Suchfeld steht. Der leere Query geht ohne
    // Verzögerung durch: sonst wartet schon die allererste Liste 200 ms, und das
    // Leeren der Suche zeigt das Postfach sofort wieder.
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    private val debouncedQuery = _searchQuery
        .debounce { query -> if (query.isEmpty()) 0L else 200L }
        .distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val emailsFlow = combine(_folder, _serverPath, debouncedQuery) { folder, path, query ->
        Triple(folder, path, query)
    }.flatMapLatest { (folder, path, query) ->
        if (path != null) repository.observeServerFolder(path, query)
        else repository.observeSearch(folder, query)
    }.combine(_category) { list, category ->
        if (category == null || !isInboxView()) list
        else list.filter { MailCategorizer.categorize(it) == category }
    }

    // Leere Liste vorweg, damit der Bildschirm nicht auf die Ordnerliste wartet.
    private val foldersFlow = repository.observeFolders().onStart { emit(emptyList()) }

    private val folderSheetFlow = combine(foldersFlow, _isFolderSheetOpen, _isRefreshingFolders) { folders, open, refreshing ->
        FolderSheet(folders, open, refreshing)
    }

    private fun isInboxView() = _serverPath.value == null && _folder.value == EmailFolder.INBOX

    val state: StateFlow<EmailUiState> = combine(
        combine(_folder, emailsFlow, _selectedId, _openedFromSearch, _serverPath) { f, list, id, fromSearch, path ->
            val selected = id?.let { rowId ->
                list.firstOrNull { it.rowId == rowId }
                    ?: fromSearch?.takeIf { it.rowId == rowId }
            }
            FolderSelection(f, list, id, selected, path)
        },
        combine(_bodyPlain, _bodyHtml, _attachments, _invite) { p, h, a, inv -> BodyBundle(p, h, a, inv) },
        combine(_isRefreshing, _isLoadingBody, _downloadingPart, _isLoading) { r, lb, d, l -> RefreshFlags(r, lb, d, l) },
        combine(_error, _info, _hasCredentials, folderSheetFlow) { e, i, hc, sheet -> ErrorsAndFolders(e, i, hc, sheet) },
        combine(
            combine(_isSearchOpen, _searchQuery, _swipeRight, _swipeLeft) { open, q, sr, sl ->
                SearchAndSwipe(open, q, sr, sl)
            },
            combine(_requiresBiometric, _isUnlocked) { req, unl -> req to unl }
        ) { searchSwipe, lock -> SearchSwipeLock(searchSwipe, lock.first, lock.second) }
    ) { folderAndList, body, flagsTriple, errInfoCreds, ssl ->
        val (folder, emails, selectedId, selectedEmail, serverPath) = folderAndList
        val (refreshing, loadingBody, downloading, loading) = flagsTriple
        val (error, info, hasCreds, sheet) = errInfoCreds
        EmailUiState(
            folder = folder,
            emails = emails,
            selectedEmail = selectedEmail,
            selectedBodyPlain = if (selectedId != null) body.plain else null,
            selectedBodyHtml = if (selectedId != null) body.html else null,
            selectedAttachments = if (selectedId != null) body.attachments else emptyList(),
            selectedInvite = if (selectedId != null) body.invite else null,
            isRefreshing = refreshing,
            isLoading = loading,
            isLoadingBody = loadingBody,
            downloadingPartIndex = downloading,
            errorMessage = error,
            infoMessage = info,
            hasCredentials = hasCreds,
            isSearchOpen = ssl.search.isSearchOpen,
            searchQuery = ssl.search.searchQuery,
            swipeRightAction = ssl.search.swipeRight,
            swipeLeftAction = ssl.search.swipeLeft,
            category = if (folder == EmailFolder.INBOX && serverPath == null) _category.value else null,
            requiresBiometric = ssl.requiresBiometric,
            isUnlocked = ssl.isUnlocked,
            isContentLoaded = true,
            serverFolder = serverPath?.let { path -> sheet.folders.firstOrNull { it.path == path } },
            serverFolderPath = serverPath,
            folders = sheet.folders,
            // Nicht abgeglichene Ordner (Papierkorb, Spam, Entwürfe) zählen nicht: ihr
            // unreadCount stammt vom letzten Öffnen und ist meist veraltet.
            folderUnreadBadge = sheet.folders.filter { it.notify && it.synced }.sumOf { it.unreadCount },
            isFolderSheetOpen = sheet.isOpen,
            isRefreshingFolders = sheet.isRefreshing
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(60_000),
        // Zugangsstatus ist synchron bekannt: so poppt der Verfassen-FAB nicht nachträglich auf.
        EmailUiState(hasCredentials = _hasCredentials.value)
    )

    init {
        if (_hasCredentials.value) refresh(force = false)
        viewModelScope.launch {
            settings.mailSwipeRightAction.collect { key ->
                _swipeRight.value = MailSwipeAction.fromKey(key)
            }
        }
        viewModelScope.launch {
            settings.mailSwipeLeftAction.collect { key ->
                _swipeLeft.value = MailSwipeAction.fromKey(key)
            }
        }
        viewModelScope.launch {
            settings.mailRequiresBiometric.collect { required ->
                _requiresBiometric.value = required
                // Wenn der User das Setting ausschaltet, muss er nicht erst die
                // Mail-Seite verlassen und wieder öffnen damit's klickt — direkt
                // entsperrt markieren.
                if (!required) unlockSession.unlock()
            }
        }
        // Deep-Link aus der Spotlight-Suche (Mail-Treffer) oder aus einer Neue-Mail-
        // Mitteilung (UID). Die Mail geht in der Ansicht ihres Ordners auf (Posteingang
        // oder Server-Ordner), In-Tab-Suche wird zurückgesetzt, sonst stünde das Detail
        // ohne passende Liste dahinter.
        viewModelScope.launch {
            searchSelection.collectPending<PendingSearchSelection.Email> { selection ->
                openAfterUnlock { selection.email }
            }
        }
        viewModelScope.launch {
            searchSelection.collectPending<PendingSearchSelection.InboxMail> { selection ->
                openAfterUnlock {
                    repository.findInboxMail(selection.uid).also { found ->
                        if (found == null) _info.value = MAIL_GONE
                    }
                }
            }
        }
        viewModelScope.launch {
            searchSelection.collectPending<PendingSearchSelection.FolderMail> { selection ->
                openAfterUnlock {
                    repository.findMail(selection.folder, selection.uid).also { found ->
                        if (found == null) _info.value = FOLDER_MAIL_GONE
                    }
                }
            }
        }
    }

    private var pendingOpen: Job? = null
    private var folderOpen: Job? = null

    private companion object {
        const val MAIL_GONE = "Diese Mail liegt nicht mehr im Posteingang"
        const val FOLDER_MAIL_GONE = "Diese Mail liegt nicht mehr in diesem Ordner"
        const val FOLDER_LOAD_FAILED = "Ordner konnte nicht geladen werden"
    }

    /**
     * Öffnet eine von außen vorgemerkte Mail erst, wenn die Mail-Sperre offen ist.
     * Öffnen markiert die Mail als gelesen; das darf nicht hinter der Sperre passieren.
     * Die Einstellung wird frisch gelesen (der Startwert von `_requiresBiometric` ist
     * `false`, bevor DataStore geantwortet hat); unlesbar gilt als gesperrt. Eine
     * neuere Vormerkung ersetzt eine noch wartende.
     */
    private fun openAfterUnlock(resolve: suspend () -> EmailEntity?) {
        pendingOpen?.cancel()
        pendingOpen = viewModelScope.launch {
            val required = runCatching { settings.mailRequiresBiometric.first() }.getOrDefault(true)
            if (required) _isUnlocked.first { it }
            val email = resolve() ?: return@launch
            // Mails aus Server-Ordnern (auch über "Im Posteingang zeigen") gehen in ihrer
            // Ordner-Ansicht auf. Der Ordner wird nicht nachgeladen: die Mail ist schon da.
            val path = MailFolderRules.pathFromStorageKey(email.folder)
            folderOpen?.cancel()
            _isRefreshing.value = false
            _serverPath.value = path
            _folder.value = EmailFolder.INBOX
            _category.value = null
            closeSearch()
            _openedFromSearch.value = email
            openEmail(email)
        }
    }

    fun unlockMail() = unlockSession.unlock()
    fun lockMail() = unlockSession.lock()

    fun selectFolder(folder: EmailFolder) {
        folderOpen?.cancel()
        _isRefreshing.value = false
        _serverPath.value = null
        _folder.update { folder }
    }

    fun openFolderSheet() { _isFolderSheetOpen.value = true }

    fun closeFolderSheet() { _isFolderSheetOpen.value = false }

    /**
     * Öffnet die Ansicht eines Server-Ordners. Ordner außerhalb des Hintergrund-Syncs und
     * noch nie abgeglichene werden dabei geladen; das kann warten, solange ein
     * Hintergrund-Sync läuft, deshalb steht so lange [EmailUiState.isRefreshing].
     */
    fun selectServerFolder(path: String) {
        _isFolderSheetOpen.value = false
        _category.value = null
        _serverPath.value = path
        loadServerFolder(path)
    }

    private fun loadServerFolder(path: String) {
        folderOpen?.cancel()
        folderOpen = viewModelScope.launch {
            _isRefreshing.value = true
            try {
                repository.openServerFolder(path)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.w(t, "Ordner $path nicht geladen")
                if (_serverPath.value == path) _error.value = FOLDER_LOAD_FAILED
            } finally {
                if (_serverPath.value == path) _isRefreshing.value = false
            }
        }
    }

    fun setFolderNotify(path: String, value: Boolean) = viewModelScope.launch {
        repository.setFolderNotify(path, value)
    }

    fun setFolderShowInInbox(path: String, value: Boolean) = viewModelScope.launch {
        repository.setFolderShowInInbox(path, value)
    }

    /** Pull-to-Refresh im Ordner-Sheet: Ordnerliste sofort vom Server holen. */
    fun refreshFolders() = viewModelScope.launch {
        _isRefreshingFolders.value = true
        try {
            repository.refreshFolders(force = true)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.w(t, "Ordnerliste nicht geladen")
            _error.value = "Ordnerliste konnte nicht geladen werden"
        } finally {
            _isRefreshingFolders.value = false
        }
    }

    fun selectCategory(category: MailCategory?) { _category.value = category }

    fun openSearch() { _isSearchOpen.value = true }

    fun closeSearch() {
        _isSearchOpen.value = false
        _searchQuery.value = ""
    }

    fun setSearchQuery(query: String) { _searchQuery.value = query }

    fun openEmail(email: EmailEntity) = viewModelScope.launch {
        _selectedId.update { email.rowId }
        _bodyPlain.update { email.bodyPlain }
        _bodyHtml.update { email.bodyHtml }
        _attachments.update { EmailAttachments.decode(email.attachmentsJson) }
        _invite.update { null }
        if (!email.isRead) repository.markRead(email.rowId, true)
        if (email.bodyPlain.isNullOrBlank() && email.bodyHtml.isNullOrBlank()) {
            _isLoadingBody.update { true }
            val result = runCatching { repository.loadBody(email.rowId) }.getOrNull()
            _bodyPlain.update { result?.plain }
            _bodyHtml.update { result?.html }
            _attachments.update { result?.attachments.orEmpty() }
            _isLoadingBody.update { false }
        }
        // ICS-Invite parsen, falls Anhang vom Typ text/calendar dabei ist.
        val icsAttachment = _attachments.value.firstOrNull {
            it.mimeType.contains("calendar", ignoreCase = true) ||
                it.filename.endsWith(".ics", ignoreCase = true)
        }
        Timber.i(
            "openEmail uid=${email.uid} attachments=${_attachments.value.size} " +
                "icsCandidate=${icsAttachment?.filename}"
        )
        if (icsAttachment != null) {
            val parsed = runCatching { repository.loadIcsInvite(email, icsAttachment) }
                .onFailure { Timber.w(it, "ICS-Invite parsing failed for uid=${email.uid}") }
                .getOrNull()
            Timber.i("ICS-Invite for uid=${email.uid}: $parsed")
            _invite.update { parsed }
        }
    }

    fun closeEmail() {
        _selectedId.update { null }
        _openedFromSearch.update { null }
        _bodyPlain.update { null }
        _bodyHtml.update { null }
        _attachments.update { emptyList() }
        _invite.update { null }
    }

    fun toggleStar(email: EmailEntity) = viewModelScope.launch {
        repository.toggleStar(email)
    }

    fun deleteEmail(email: EmailEntity) = viewModelScope.launch {
        when (val result = repository.deleteEmail(email)) {
            is AppResult.Success -> _info.value = "Mail gelöscht"
            is AppResult.Failure -> _error.value =
                result.error.message ?: "Mail konnte nicht gelöscht werden"
        }
    }

    fun archiveEmail(email: EmailEntity) = viewModelScope.launch {
        if (!state.value.canArchive(email)) {
            _info.value = "Archivieren geht nur im Posteingang"
            return@launch
        }
        when (val result = repository.archiveEmail(email)) {
            is AppResult.Success -> _info.value = "Mail archiviert"
            is AppResult.Failure -> _error.value =
                result.error.message ?: "Mail konnte nicht archiviert werden"
        }
    }

    fun markEmailRead(email: EmailEntity) = viewModelScope.launch {
        if (!email.isRead) {
            repository.markRead(email.rowId, true)
            _info.value = "Als gelesen markiert"
        }
    }

    fun markEmailUnread(email: EmailEntity) = viewModelScope.launch {
        if (email.isRead) {
            repository.markRead(email.rowId, false)
            _info.value = "Als ungelesen markiert"
        }
    }

    fun openAttachment(attachment: EmailAttachment) = viewModelScope.launch {
        val email = _selectedId.value?.let { id -> state.value.emails.firstOrNull { it.rowId == id } }
            ?: return@launch
        _downloadingPart.update { attachment.partIndex }
        try {
            val file = repository.downloadAttachment(email, attachment)
            val uri = repository.shareableUri(file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, attachment.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ContextCompat.startActivity(context, intent, null)
        } catch (t: Throwable) {
            Timber.w(t, "Anhang öffnen fehlgeschlagen")
            _error.update { "Anhang konnte nicht geöffnet werden: ${t.message}" }
        } finally {
            _downloadingPart.update { null }
        }
    }

    fun addInviteToCalendar(invite: IcsInvite) = viewModelScope.launch {
        val title = invite.summary?.takeIf { it.isNotBlank() } ?: "Termineinladung"
        val start = invite.start ?: run {
            _error.update { "Termin ohne Startzeit — kann nicht gespeichert werden" }
            return@launch
        }
        val end = invite.end ?: start.plus(Duration.ofHours(1))
        calendarRepository.upsert(
            CustomEventEntity(
                title = title,
                description = invite.description,
                location = invite.location,
                startTime = start,
                endTime = end,
                sourceKind = CustomEventEntity.SOURCE_USER,
                sourceReference = invite.organizer,
                reminderMinutesBefore = 15
            )
        )
        _info.update { "Termin in Kalender gespeichert" }
    }

    fun refresh(force: Boolean = true) = viewModelScope.launch {
        if (!credentialsManager.hasCredentials()) {
            _error.value = "Bitte Uni-Mail-Zugang in den Einstellungen hinterlegen"
            _hasCredentials.value = false
            return@launch
        }
        _hasCredentials.value = true
        // Erster Load ohne Cache → Skeleton statt leerem Screen; sonst normaler
        // Pull-to-Refresh-Spinner über dem vorhandenen Cache.
        val isFirstLoad = state.value.emails.isEmpty()
        if (isFirstLoad) _isLoading.value = true else _isRefreshing.value = true
        _error.value = null
        when (val result = repository.refresh(force = force)) {
            is AppResult.Success -> Unit
            is AppResult.Failure -> _error.value =
                result.error.message ?: "Mailbox nicht erreichbar"
        }
        // In einer Ordner-Ansicht auch den Ordner selbst holen, falls er nicht im
        // Hintergrund mitläuft (Papierkorb, Spam, Entwürfe, jenseits der 40).
        _serverPath.value?.let { path ->
            try {
                repository.openServerFolder(path)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.w(t, "Ordner $path nicht geladen")
                _error.value = FOLDER_LOAD_FAILED
            }
        }
        _isLoading.value = false
        _isRefreshing.value = false
    }

    fun consumeError() { _error.update { null } }
    fun consumeInfo() { _info.update { null } }

    private data class FolderSelection(
        val folder: EmailFolder,
        val emails: List<EmailEntity>,
        val selectedId: Long?,
        val selectedEmail: EmailEntity?,
        val serverPath: String?
    )

    private data class FolderSheet(
        val folders: List<MailFolderEntity>,
        val isOpen: Boolean,
        val isRefreshing: Boolean
    )

    private data class ErrorsAndFolders(
        val error: String?,
        val info: String?,
        val hasCredentials: Boolean,
        val sheet: FolderSheet
    )

    private data class SearchAndSwipe(
        val isSearchOpen: Boolean,
        val searchQuery: String,
        val swipeRight: MailSwipeAction,
        val swipeLeft: MailSwipeAction
    )

    private data class SearchSwipeLock(
        val search: SearchAndSwipe,
        val requiresBiometric: Boolean,
        val isUnlocked: Boolean
    )

    private data class RefreshFlags(
        val isRefreshing: Boolean,
        val isLoadingBody: Boolean,
        val downloadingPartIndex: Int?,
        val isLoading: Boolean
    )

    private data class BodyBundle(
        val plain: String?,
        val html: String?,
        val attachments: List<EmailAttachment>,
        val invite: IcsInvite?
    )
}
