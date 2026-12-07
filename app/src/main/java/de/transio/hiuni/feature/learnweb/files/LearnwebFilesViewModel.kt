package de.transio.hiuni.feature.learnweb.files

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.feature.learnweb.data.LearnwebCourse
import de.transio.hiuni.feature.learnweb.data.LearnwebRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import javax.inject.Inject

/** Fortschritt eines laufenden Downloads; [total] null, wenn der Server die Größe nicht nennt. */
data class DownloadProgress(val bytes: Long, val total: Long?) {
    val fraction: Float? get() = total?.takeIf { it > 0 }?.let { (bytes.toFloat() / it).coerceIn(0f, 1f) }
}

data class FileUi(val file: LearnwebFile, val progress: DownloadProgress?, val openable: Boolean = true)

sealed interface FileEntryUi {
    data class Single(val item: FileUi) : FileEntryUi {
        val file: LearnwebFile get() = item.file
    }

    data class Folder(
        val folder: LearnwebFile,
        val children: List<FileUi>,
        val expanded: Boolean,
        val loading: Boolean
    ) : FileEntryUi
}

data class FileSectionUi(val name: String, val entries: List<FileEntryUi>)

data class LearnwebFilesUiState(
    val course: LearnwebCourse? = null,
    val sections: List<FileSectionUi> = emptyList(),
    val allFiles: List<LearnwebFile> = emptyList(),
    val listing: LearnwebFileListing? = null,
    val downloads: Map<String, DownloadProgress> = emptyMap(),
    val isRefreshing: Boolean = false,
    val isContentLoaded: Boolean = false,
    val errorMessage: String? = null,
    val bulk: BulkProgress? = null,
    val confirmDownloadAll: DownloadAllPlan? = null,
    val isFormerCourse: Boolean = false,
    val courseName: String? = null
) {
    private val realFiles get() = allFiles.filter { !it.isFolder }
    val offlineCount: Int get() = realFiles.count { it.isDownloaded }
    val offlineBytes: Long get() = realFiles.filter { it.isDownloaded }.sumOf { it.sizeBytes ?: 0L }
    val newCount: Int get() = allFiles.count { it.isNew }
    /** Dateien, die "Alle laden" noch holen würde (fehlend oder geändert). */
    val missingCount: Int get() = planDownloadAll(allFiles).files
    val unopenedFolderCount: Int get() = allFiles.count { it.isFolder && it.folderLoadedAt == null && !it.removedRemotely }
    val isDownloading: Boolean get() = downloads.isNotEmpty() || bulk != null
}

sealed interface LearnwebFilesEvent {
    data class Open(val file: File, val mimeType: String, val displayName: String) : LearnwebFilesEvent
    data class OpenInBrowser(val url: String) : LearnwebFilesEvent
}

data class BulkProgress(val done: Int, val total: Int, val readingFolders: Boolean)

data class DownloadAllPlan(val files: Int, val folders: Int)

@HiltViewModel
class LearnwebFilesViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    learnwebRepository: LearnwebRepository,
    private val repository: LearnwebFilesRepository
) : ViewModel() {

    private val courseKey: String = checkNotNull(savedStateHandle.get<String>(ARG_COURSE_KEY)) { "courseKey fehlt" }

    private val _downloads = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    private val _expanded = MutableStateFlow<Set<String>>(emptySet())
    private val _loadingFolders = MutableStateFlow<Set<String>>(emptySet())
    private val _refreshing = MutableStateFlow(false)
    private val _error = MutableStateFlow<String?>(null)
    private val _bulk = MutableStateFlow<BulkProgress?>(null)
    private val _confirm = MutableStateFlow<DownloadAllPlan?>(null)
    private val _coursesLoaded = MutableStateFlow(false)
    private val _events = MutableSharedFlow<LearnwebFilesEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<LearnwebFilesEvent> = _events

    /** Höchstens zwei Downloads gleichzeitig, aus Rücksicht aufs Learnweb. */
    private val downloadSlots = Semaphore(MAX_PARALLEL_DOWNLOADS)

    private val course = learnwebRepository.observeCourses()
        .map { list -> list.firstOrNull { LearnwebCourseKeys.of(it.url, it.courseId) == courseKey } }
        .onEach { _coursesLoaded.value = true }

    private data class Ui(
        val downloads: Map<String, DownloadProgress>,
        val expanded: Set<String>,
        val loading: Set<String>,
        val bulk: BulkProgress?,
        val confirm: DownloadAllPlan?
    )

    private val ui = combine(_downloads, _expanded, _loadingFolders, _bulk, _confirm) { d, e, l, b, c -> Ui(d, e, l, b, c) }

    val state: StateFlow<LearnwebFilesUiState> = combine(
        course,
        repository.observeFiles(courseKey),
        repository.observeListing(courseKey),
        ui,
        combine(_refreshing, _error, _coursesLoaded) { r, e, loaded -> Triple(r, e, loaded) }
    ) { course, files, listing, ui, (refreshing, error, coursesLoaded) ->
        LearnwebFilesUiState(
            course = course,
            sections = buildSections(files, ui.downloads, ui.expanded, ui.loading),
            allFiles = files,
            listing = listing,
            downloads = ui.downloads,
            isRefreshing = refreshing,
            isContentLoaded = true,
            errorMessage = error,
            bulk = ui.bulk,
            confirmDownloadAll = ui.confirm,
            isFormerCourse = coursesLoaded && course == null,
            courseName = course?.name ?: listing?.courseName
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(60_000), LearnwebFilesUiState())

    private var currentCourse: LearnwebCourse? = null

    init {
        viewModelScope.launch {
            course.collect { c ->
                if (c != null && currentCourse == null) {
                    currentCourse = c
                    refresh(force = false)
                }
            }
        }
    }

    /**
     * Liest die Dateiliste. Mit [force] (Ziehen nach unten) werden auch die
     * aufgeklappten Ordner sofort neu gelesen. Für frühere Kurse, die nicht mehr
     * in der Learnweb-Liste stehen, gibt es keinen Abruf.
     */
    fun refresh(force: Boolean = true) {
        val c = currentCourse ?: return
        if (_refreshing.value) return
        viewModelScope.launch {
            _refreshing.value = true
            try {
                val result = repository.refreshListing(c, force)
                if (result is AppResult.Failure) {
                    _error.value = messageFor(result.error, "Dateiliste nicht lesbar")
                } else if (force) {
                    _expanded.value.forEach { key -> loadFolder(key, force = true) }
                }
            } finally {
                _refreshing.value = false
            }
        }
    }

    fun consumeError() {
        _error.value = null
    }

    fun onFileClick(file: LearnwebFile) {
        if (file.isFolder || file.fileKey in _downloads.value) return
        viewModelScope.launch {
            if (!isOpenable(file)) {
                _events.emit(LearnwebFilesEvent.OpenInBrowser(browserUrlFor(file)))
                return@launch
            }
            val local = if (file.isDownloaded) repository.localFile(file) else null
            if (local != null) {
                if (file.isNew) repository.markSeen(file.fileKey)
                emitOpen(file, local)
                return@launch
            }
            val downloaded = downloadOne(file) ?: return@launch
            repository.localFile(downloaded)?.let { emitOpen(downloaded, it) }
        }
    }

    /** Aufklappen liest den Ordner, wenn sein Stand älter als die Listen-Frist ist (entscheidet das Repository). */
    fun toggleFolder(folder: LearnwebFile) {
        if (folder.fileKey in _expanded.value) {
            _expanded.update { it - folder.fileKey }
            return
        }
        _expanded.update { it + folder.fileKey }
        if (currentCourse != null) viewModelScope.launch { loadFolder(folder.fileKey, force = false) }
    }

    /** Tipp auf "Alle laden": bei vielen Dateien oder Ordnern erst nachfragen. */
    fun requestDownloadAll() {
        if (_bulk.value != null || currentCourse == null) return
        val plan = planDownloadAll(state.value.allFiles)
        if (plan.files > CONFIRM_FILES || plan.folders > CONFIRM_FOLDERS) {
            _confirm.value = plan
        } else {
            downloadAll()
        }
    }

    fun confirmDownloadAll() {
        if (_confirm.value == null) return
        _confirm.value = null
        downloadAll()
    }

    fun dismissDownloadAll() {
        _confirm.value = null
    }

    fun deleteFile(file: LearnwebFile) {
        if (file.fileKey in _downloads.value) return
        viewModelScope.launch { repository.deleteLocal(file.fileKey) }
    }

    /** Löscht alle Offline-Kopien des Kurses, nicht während Downloads laufen. */
    fun deleteCourseFiles() {
        if (_downloads.value.isNotEmpty() || _bulk.value != null) return
        viewModelScope.launch { repository.deleteCourse(courseKey) }
    }

    // ---- intern ---------------------------------------------------------------

    /** Holt alle fehlenden oder geänderten Dateien; vorher werden alle Ordner frisch gelesen. */
    private fun downloadAll() {
        if (_bulk.value != null) return
        _bulk.value = BulkProgress(done = 0, total = 0, readingFolders = true)
        viewModelScope.launch {
            try {
                val folders = repository.observeFiles(courseKey).first().filter { it.isFolder && !it.removedRemotely }
                folders.forEachIndexed { index, folder ->
                    _bulk.value = BulkProgress(done = index, total = folders.size, readingFolders = true)
                    loadFolder(folder.fileKey, force = true)
                }
                val todo = repository.observeFiles(courseKey).first().filter {
                    !it.isFolder && !it.removedRemotely && (!it.isDownloaded || it.isChanged) &&
                        isOpenable(it) && it.fileKey !in _downloads.value
                }
                _bulk.value = BulkProgress(done = 0, total = todo.size, readingFolders = false)
                coroutineScope {
                    todo.forEach { file ->
                        launch {
                            downloadOne(file)
                            _bulk.update { it?.copy(done = it.done + 1) }
                        }
                    }
                }
            } finally {
                _bulk.value = null
            }
        }
    }

    private suspend fun loadFolder(key: String, force: Boolean) {
        _loadingFolders.update { it + key }
        try {
            val result = repository.loadFolder(key, force)
            if (result is AppResult.Failure) _error.value = messageFor(result.error, "Ordner nicht lesbar")
        } finally {
            _loadingFolders.update { it - key }
        }
    }

    private suspend fun downloadOne(file: LearnwebFile): LearnwebFile? {
        _downloads.update { it + (file.fileKey to DownloadProgress(0, null)) }
        try {
            return downloadSlots.withPermit {
                when (val result = repository.download(file.fileKey) { bytes, total ->
                    _downloads.update { it + (file.fileKey to DownloadProgress(bytes, total)) }
                }) {
                    is AppResult.Success -> result.data
                    is AppResult.Failure -> {
                        _error.value = messageFor(result.error, "\"${file.name}\" nicht geladen")
                        null
                    }
                }
            }
        } finally {
            _downloads.update { it - file.fileKey }
        }
    }

    private suspend fun emitOpen(file: LearnwebFile, local: File) {
        val name = file.localName ?: local.name
        // Nie etwas außerhalb der Positivliste an eine andere App geben.
        val mime = LearnwebFileTypes.mimeFor(name, file.mimeType)
        if (mime == null) {
            _events.emit(LearnwebFilesEvent.OpenInBrowser(browserUrlFor(file)))
            return
        }
        _events.emit(LearnwebFilesEvent.Open(local, mime, name))
    }

    /** Browser-Ziel: Ressourcen-Seite, Ordnerseite oder Kursseite, nie der rohe Datei-Link. */
    private fun browserUrlFor(file: LearnwebFile): String {
        val courseUrl = currentCourse?.url ?: state.value.listing?.courseUrl ?: file.url
        return when (file.kind) {
            LearnwebFile.KIND_FILE -> file.url
            LearnwebFile.KIND_FOLDER_FILE ->
                state.value.allFiles.firstOrNull { it.fileKey == file.parentKey }?.url ?: courseUrl
            else -> courseUrl
        }
    }

    private fun messageFor(error: Throwable, fallback: String): String = when {
        error is LearnwebFileException -> error.message ?: fallback
        error is java.net.UnknownHostException || error is java.net.ConnectException ||
            error is java.net.SocketTimeoutException || error is java.net.NoRouteToHostException ->
            "$fallback: keine Verbindung zum Learnweb"
        error.message?.let { it.contains("ENOSPC") || it.contains("No space left", ignoreCase = true) } == true ->
            "$fallback: nicht genug Speicher auf dem Gerät"
        else -> fallback
    }

    companion object {
        const val ARG_COURSE_KEY = "courseKey"
        const val MAX_PARALLEL_DOWNLOADS = 2
        const val CONFIRM_FILES = 30
        const val CONFIRM_FOLDERS = 10
    }
}

/** Was "Alle laden" holen würde: fehlende oder geänderte Dateien und zu lesende Ordner. */
internal fun planDownloadAll(files: List<LearnwebFile>): DownloadAllPlan = DownloadAllPlan(
    files = files.count { !it.isFolder && !it.removedRemotely && (!it.isDownloaded || it.isChanged) && isOpenable(it) },
    folders = files.count { it.isFolder && !it.removedRemotely }
)

/**
 * Lässt sich die Datei in der App öffnen? Geladen: nach ihrer echten Endung.
 * Noch nicht geladen: Einzeldateien nach dem Symbol der Kursseite, Ordner- und
 * eingebettete Dateien nach der Endung im Namen (ohne Endung: erst nach dem Laden).
 */
internal fun isOpenable(file: LearnwebFile): Boolean = when {
    file.isFolder -> false
    file.isDownloaded -> LearnwebFileTypes.isOpenable(file.localName ?: file.name)
    file.kind == LearnwebFile.KIND_FILE -> !LearnwebFileTypes.isBlockedTypeKey(file.typeKey)
    LearnwebFileTypes.extensionOf(file.name) == null -> true
    else -> LearnwebFileTypes.isOpenable(file.name)
}

/** Gliedert die Dateien wie im Learnweb: Abschnitte, darin Dateien und Ordner mit ihren Dateien. */
internal fun buildSections(
    files: List<LearnwebFile>,
    downloads: Map<String, DownloadProgress>,
    expanded: Set<String>,
    loadingFolders: Set<String>
): List<FileSectionUi> {
    val children = files.filter { it.parentKey != null }.groupBy { it.parentKey }
    val topLevel = files.filter { it.parentKey == null }
    return topLevel
        .groupBy { it.sectionIndex }
        .toSortedMap()
        .map { (_, inSection) ->
            val entries = inSection.sortedBy { it.position }.map { file ->
                if (file.isFolder) {
                    FileEntryUi.Folder(
                        folder = file,
                        children = children[file.fileKey].orEmpty()
                            .sortedWith(compareBy({ it.subfolder.lowercase() }, { it.position }))
                            .map { FileUi(it, downloads[it.fileKey], isOpenable(it)) },
                        expanded = file.fileKey in expanded,
                        loading = file.fileKey in loadingFolders
                    )
                } else {
                    FileEntryUi.Single(FileUi(file, downloads[file.fileKey], isOpenable(file)))
                }
            }
            FileSectionUi(inSection.first().sectionName, entries)
        }
}
