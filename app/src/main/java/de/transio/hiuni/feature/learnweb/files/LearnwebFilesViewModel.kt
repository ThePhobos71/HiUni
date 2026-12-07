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

data class FileUi(val file: LearnwebFile, val progress: DownloadProgress?)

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
    val errorMessage: String? = null
) {
    private val realFiles get() = allFiles.filter { !it.isFolder }
    val offlineCount: Int get() = realFiles.count { it.isDownloaded }
    val offlineBytes: Long get() = realFiles.filter { it.isDownloaded }.sumOf { it.sizeBytes ?: 0L }
    val newCount: Int get() = allFiles.count { it.isNew }
    /** Dateien, die "Alle laden" noch holen würde (fehlend oder geändert). */
    val missingCount: Int get() = realFiles.count { !it.removedRemotely && (!it.isDownloaded || it.isChanged) }
    val unopenedFolderCount: Int get() = allFiles.count { it.isFolder && it.folderLoadedAt == null && !it.removedRemotely }
    val isDownloadingAll: Boolean get() = downloads.isNotEmpty()
}

sealed interface LearnwebFilesEvent {
    data class Open(val file: File, val mimeType: String, val displayName: String) : LearnwebFilesEvent
}

@HiltViewModel
class LearnwebFilesViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    learnwebRepository: LearnwebRepository,
    private val repository: LearnwebFilesRepository
) : ViewModel() {

    private val courseId: Long = checkNotNull(savedStateHandle.get<Long>(ARG_COURSE_ID)) { "courseId fehlt" }

    private val _downloads = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    private val _expanded = MutableStateFlow<Set<String>>(emptySet())
    private val _loadingFolders = MutableStateFlow<Set<String>>(emptySet())
    private val _refreshing = MutableStateFlow(false)
    private val _error = MutableStateFlow<String?>(null)
    private val _events = MutableSharedFlow<LearnwebFilesEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<LearnwebFilesEvent> = _events

    /** Höchstens zwei Downloads gleichzeitig, aus Rücksicht aufs Learnweb. */
    private val downloadSlots = Semaphore(MAX_PARALLEL_DOWNLOADS)

    private val course = learnwebRepository.observeCourses().map { list -> list.firstOrNull { it.courseId == courseId } }

    val state: StateFlow<LearnwebFilesUiState> = combine(
        course,
        repository.observeFiles(courseId),
        repository.observeListing(courseId),
        combine(_downloads, _expanded, _loadingFolders) { d, e, l -> Triple(d, e, l) },
        combine(_refreshing, _error) { r, e -> r to e }
    ) { course, files, listing, (downloads, expanded, loading), (refreshing, error) ->
        LearnwebFilesUiState(
            course = course,
            sections = buildSections(files, downloads, expanded, loading),
            allFiles = files,
            listing = listing,
            downloads = downloads,
            isRefreshing = refreshing,
            isContentLoaded = true,
            errorMessage = error
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(60_000), LearnwebFilesUiState())

    private var courseUrl: String? = null

    init {
        viewModelScope.launch {
            course.collect { c -> if (c != null && courseUrl == null) { courseUrl = c.url; refresh(force = false) } }
        }
    }

    fun refresh(force: Boolean = true) {
        val url = courseUrl ?: return
        if (_refreshing.value) return
        viewModelScope.launch {
            _refreshing.value = true
            try {
                val result = repository.refreshListing(courseId, url, force)
                if (result is AppResult.Failure) _error.value = messageFor(result.error, "Dateiliste nicht lesbar")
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

    fun toggleFolder(folder: LearnwebFile) {
        if (folder.fileKey in _expanded.value) {
            _expanded.update { it - folder.fileKey }
            return
        }
        _expanded.update { it + folder.fileKey }
        if (folder.folderLoadedAt == null) {
            viewModelScope.launch { loadFolder(folder.fileKey) }
        }
    }

    /** Holt alle fehlenden oder geänderten Dateien; ungelesene Ordner werden vorher gelesen. */
    fun downloadAll() {
        viewModelScope.launch {
            repository.observeFiles(courseId).first()
                .filter { it.isFolder && it.folderLoadedAt == null && !it.removedRemotely }
                .forEach { loadFolder(it.fileKey) }
            val todo = repository.observeFiles(courseId).first().filter {
                !it.isFolder && !it.removedRemotely && (!it.isDownloaded || it.isChanged) &&
                    it.fileKey !in _downloads.value
            }
            todo.forEach { file -> launch { downloadOne(file) } }
        }
    }

    fun deleteFile(file: LearnwebFile) {
        viewModelScope.launch { repository.deleteLocal(file.fileKey) }
    }

    fun deleteCourseFiles() {
        viewModelScope.launch { repository.deleteCourse(courseId) }
    }

    // ---- intern ---------------------------------------------------------------

    private suspend fun loadFolder(key: String) {
        _loadingFolders.update { it + key }
        try {
            val result = repository.loadFolder(key, force = false)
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
        _events.emit(
            LearnwebFilesEvent.Open(local, file.mimeType ?: LearnwebFileTypes.mimeFor(name, null), name)
        )
    }

    private fun messageFor(error: Throwable, fallback: String): String {
        val detail = error.message?.takeIf { it.isNotBlank() && it.length < 120 }
        return when {
            error is java.io.IOException && detail != null && detail.startsWith("Diese Datei") -> detail
            error is java.io.IOException -> "$fallback, bitte Verbindung prüfen"
            detail != null -> "$fallback: $detail"
            else -> fallback
        }
    }

    companion object {
        const val ARG_COURSE_ID = "courseId"
        const val MAX_PARALLEL_DOWNLOADS = 2
    }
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
                            .map { FileUi(it, downloads[it.fileKey]) },
                        expanded = file.fileKey in expanded,
                        loading = file.fileKey in loadingFolders
                    )
                } else {
                    FileEntryUi.Single(FileUi(file, downloads[file.fileKey]))
                }
            }
            FileSectionUi(inSection.first().sectionName, entries)
        }
}
