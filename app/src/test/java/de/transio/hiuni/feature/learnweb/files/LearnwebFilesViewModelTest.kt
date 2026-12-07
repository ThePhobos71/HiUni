package de.transio.hiuni.feature.learnweb.files

import androidx.lifecycle.SavedStateHandle
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.feature.learnweb.data.LearnwebCourse
import de.transio.hiuni.feature.learnweb.data.LearnwebRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LearnwebFilesViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var fake: FakeRepo
    private val learnweb = mockk<LearnwebRepository>()
    private val course = LearnwebCourse(courseId = 5, name = "WiSe 2099/00: 1 Beispiel", url = "https://lw.example/learnweb2099/course/view.php?id=5", syncedAt = 0)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        fake = FakeRepo()
        every { learnweb.observeCourses() } returns flowOf(listOf(course))
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun file(
        key: String,
        name: String,
        section: Int = 0,
        position: Int = 0,
        kind: String = LearnwebFile.KIND_FILE,
        parent: String? = null,
        local: String? = null,
        size: Long? = null,
        isNew: Boolean = false
    ) = LearnwebFile(
        fileKey = key, courseKey = "learnweb2099-5", kind = kind, parentKey = parent, sectionIndex = section,
        sectionName = "Abschnitt $section", position = position, name = name, url = "u/$key",
        localPath = local, localName = local?.let { if (it.contains('.')) it.substringAfterLast('/') else "$name.pdf" },
        sizeBytes = size, isNew = isNew, firstSeenAt = 0
    )

    private fun TestScope.newVm(): LearnwebFilesViewModel {
        val vm = LearnwebFilesViewModel(SavedStateHandle(mapOf("courseKey" to "learnweb2099-5")), learnweb, fake)
        backgroundScope.launch { vm.state.collect { } }
        return vm
    }

    @Test
    fun `Öffnen liest die Liste einmal ohne Zwang`() = runTest(dispatcher) {
        newVm()
        advanceUntilIdle()
        assertEquals(listOf(false), fake.refreshCalls)
    }

    @Test
    fun `Liste nach Abschnitten, Ordnerdateien unter ihrem Ordner, Speicher summiert`() = runTest(dispatcher) {
        fake.files.value = listOf(
            file("a", "Skript", section = 0, local = "x", size = 1000, isNew = true),
            file("f", "Blätter", section = 1, kind = LearnwebFile.KIND_FOLDER),
            file("f1", "Blatt 1.pdf", section = 1, kind = LearnwebFile.KIND_FOLDER_FILE, parent = "f", local = "y", size = 500),
            file("b", "Folien", section = 1, position = 1)
        )
        val vm = newVm()
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals(listOf("Abschnitt 0", "Abschnitt 1"), state.sections.map { it.name })
        val second = state.sections[1].entries
        val folder = second[0] as FileEntryUi.Folder
        assertEquals(listOf("Blatt 1.pdf"), folder.children.map { it.file.name })
        assertEquals("Folien", (second[1] as FileEntryUi.Single).file.name)
        assertEquals(2, state.offlineCount)
        assertEquals(1500L, state.offlineBytes)
        assertEquals(1, state.newCount)
        assertEquals(1, state.missingCount) // nur "Folien" fehlt noch
    }

    @Test
    fun `Tippen auf nicht geladene Datei lädt und öffnet sie`() = runTest(dispatcher) {
        fake.files.value = listOf(file("a", "Skript"))
        val vm = newVm()
        advanceUntilIdle()
        val events = mutableListOf<LearnwebFilesEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect { events += it } }
        runCurrent()

        vm.onFileClick(vm.state.value.allFiles.single())
        advanceUntilIdle()

        assertEquals(listOf("a"), fake.downloadCalls)
        val open = events.single() as LearnwebFilesEvent.Open
        assertEquals("a.pdf", open.file.name)
        assertEquals("application/pdf", open.mimeType)
    }

    @Test
    fun `Tippen auf geladene Datei öffnet ohne Netz und nimmt die neu-Markierung weg`() = runTest(dispatcher) {
        fake.files.value = listOf(file("a", "Skript", local = "learnweb/5/a.pdf", isNew = true))
        val vm = newVm()
        advanceUntilIdle()
        val events = mutableListOf<LearnwebFilesEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect { events += it } }
        runCurrent()

        vm.onFileClick(vm.state.value.allFiles.single())
        advanceUntilIdle()

        assertTrue(fake.downloadCalls.isEmpty())
        assertEquals(listOf("a"), fake.seen)
        assertTrue(events.single() is LearnwebFilesEvent.Open)
    }

    @Test
    fun `fehlgeschlagener Download meldet sich`() = runTest(dispatcher) {
        fake.files.value = listOf(file("a", "Skript"))
        fake.failDownload = true
        val vm = newVm()
        advanceUntilIdle()
        vm.onFileClick(vm.state.value.allFiles.single())
        advanceUntilIdle()
        assertNotNull(vm.state.value.errorMessage)
        assertTrue(vm.state.value.downloads.isEmpty())
    }

    @Test
    fun `Alle laden öffnet ungelesene Ordner und lädt höchstens zwei Dateien gleichzeitig`() = runTest(dispatcher) {
        fake.files.value = listOf(
            file("a", "A"), file("b", "B", position = 1), file("c", "C", position = 2),
            file("d", "D", position = 3, local = "schon da"),
            file("f", "Ordner", position = 4, kind = LearnwebFile.KIND_FOLDER)
        )
        fake.folderChildren["f"] = listOf(
            file("f1", "F1", position = 4, kind = LearnwebFile.KIND_FOLDER_FILE, parent = "f")
        )
        fake.gate = CompletableDeferred()
        val vm = newVm()
        advanceUntilIdle()

        vm.requestDownloadAll()
        advanceUntilIdle()
        assertEquals(listOf("f"), fake.folderCalls)
        assertEquals(2, fake.maxParallel)
        // Alle vier stehen an (zwei laufen, zwei warten).
        assertEquals(4, vm.state.value.downloads.size)

        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(setOf("a", "b", "c", "f1"), fake.downloadCalls.toSet())
        assertEquals(2, fake.maxParallel)
        assertTrue(vm.state.value.downloads.isEmpty())
    }

    @Test
    fun `Ordner aufklappen liest ihn beim ersten Mal`() = runTest(dispatcher) {
        fake.files.value = listOf(file("f", "Ordner", kind = LearnwebFile.KIND_FOLDER))
        fake.folderChildren["f"] = listOf(file("f1", "F1", kind = LearnwebFile.KIND_FOLDER_FILE, parent = "f"))
        val vm = newVm()
        advanceUntilIdle()

        val folder = vm.state.value.sections.single().entries.single() as FileEntryUi.Folder
        assertFalse(folder.expanded)
        vm.toggleFolder(folder.folder)
        advanceUntilIdle()
        val expanded = vm.state.value.sections.single().entries.single() as FileEntryUi.Folder
        assertTrue(expanded.expanded)
        assertEquals(listOf("f"), fake.folderCalls)
        assertEquals(listOf("F1"), expanded.children.map { it.file.name })

        vm.toggleFolder(expanded.folder)
        advanceUntilIdle()
        assertFalse((vm.state.value.sections.single().entries.single() as FileEntryUi.Folder).expanded)
    }

    @Test
    fun `Fehler beim Lesen der Liste wird gezeigt und lässt sich quittieren`() = runTest(dispatcher) {
        fake.refreshResult = AppResult.Failure(IOException("weg"))
        val vm = newVm()
        advanceUntilIdle()
        assertNotNull(vm.state.value.errorMessage)
        assertFalse(vm.state.value.isRefreshing)
        vm.consumeError()
        advanceUntilIdle()
        assertNull(vm.state.value.errorMessage)
    }

    @Test
    fun `Kurs löschen und Datei löschen gehen ans Repository`() = runTest(dispatcher) {
        fake.files.value = listOf(file("a", "A", local = "x", size = 3))
        val vm = newVm()
        advanceUntilIdle()
        vm.deleteFile(vm.state.value.allFiles.single())
        vm.deleteCourseFiles()
        advanceUntilIdle()
        assertEquals(listOf("a"), fake.deletedFiles)
        assertEquals(listOf("learnweb2099-5"), fake.deletedCourses)
    }

    // ---- Review-Befunde -----------------------------------------------------------

    private fun TestScope.collectEvents(vm: LearnwebFilesViewModel): MutableList<LearnwebFilesEvent> {
        val events = mutableListOf<LearnwebFilesEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect { events += it } }
        return events
    }

    @Test
    fun `nicht öffnbare Datei wird nicht geladen, sondern im Browser angeboten`() = runTest(dispatcher) {
        fake.files.value = listOf(
            file("f", "Ordner", kind = LearnwebFile.KIND_FOLDER),
            file("f1", "tool.apk", kind = LearnwebFile.KIND_FOLDER_FILE, parent = "f")
        )
        val vm = newVm()
        advanceUntilIdle()
        val events = collectEvents(vm)
        val apk = vm.state.value.allFiles.first { it.fileKey == "f1" }
        assertFalse((vm.state.value.sections.single().entries.single() as FileEntryUi.Folder).children.single().openable)

        vm.onFileClick(apk)
        advanceUntilIdle()
        assertTrue(fake.downloadCalls.isEmpty())
        assertEquals(LearnwebFilesEvent.OpenInBrowser("u/f"), events.single())
    }

    @Test
    fun `Fehlermeldung nennt den echten Grund`() = runTest(dispatcher) {
        fake.files.value = listOf(file("a", "Skript"))
        val vm = newVm()
        advanceUntilIdle()

        fake.downloadError = LearnwebAuthExpiredException()
        vm.onFileClick(vm.state.value.allFiles.single())
        advanceUntilIdle()
        assertEquals(LearnwebAuthExpiredException().message, vm.state.value.errorMessage)

        vm.consumeError()
        fake.downloadError = IOException("write failed: ENOSPC (No space left on device)")
        vm.onFileClick(vm.state.value.allFiles.single())
        advanceUntilIdle()
        assertEquals("\"Skript\" nicht geladen: nicht genug Speicher auf dem Gerät", vm.state.value.errorMessage)

        vm.consumeError()
        fake.downloadError = java.net.UnknownHostException("x")
        vm.onFileClick(vm.state.value.allFiles.single())
        advanceUntilIdle()
        assertEquals("\"Skript\" nicht geladen: keine Verbindung zum Learnweb", vm.state.value.errorMessage)
    }

    @Test
    fun `Aufklappen eines gelesenen Ordners fragt das Repository erneut`() = runTest(dispatcher) {
        fake.files.value = listOf(file("f", "Ordner", kind = LearnwebFile.KIND_FOLDER).copy(folderLoadedAt = 1))
        val vm = newVm()
        advanceUntilIdle()
        vm.toggleFolder(vm.state.value.allFiles.single())
        advanceUntilIdle()
        assertEquals(listOf("f"), fake.folderCalls)
        assertEquals(listOf(false), fake.folderForce)
    }

    @Test
    fun `Ziehen nach unten liest aufgeklappte Ordner erzwungen neu`() = runTest(dispatcher) {
        fake.files.value = listOf(
            file("f", "Ordner", kind = LearnwebFile.KIND_FOLDER).copy(folderLoadedAt = 1),
            file("g", "Zu", position = 1, kind = LearnwebFile.KIND_FOLDER).copy(folderLoadedAt = 1)
        )
        val vm = newVm()
        advanceUntilIdle()
        vm.toggleFolder(vm.state.value.allFiles.first { it.fileKey == "f" })
        advanceUntilIdle()
        fake.folderCalls.clear(); fake.folderForce.clear()

        vm.refresh(force = true)
        advanceUntilIdle()
        assertEquals(listOf("f"), fake.folderCalls)
        assertEquals(listOf(true), fake.folderForce)
    }

    @Test
    fun `Alle laden liest alle Ordner frisch und ist nicht doppelt startbar`() = runTest(dispatcher) {
        fake.files.value = listOf(
            file("f", "Gelesen", kind = LearnwebFile.KIND_FOLDER).copy(folderLoadedAt = 1),
            file("g", "Ungelesen", position = 1, kind = LearnwebFile.KIND_FOLDER)
        )
        fake.gate = CompletableDeferred()
        val vm = newVm()
        advanceUntilIdle()
        vm.requestDownloadAll()
        vm.requestDownloadAll()
        advanceUntilIdle()
        assertEquals(listOf("f", "g"), fake.folderCalls)
        assertEquals(listOf(true, true), fake.folderForce)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.state.value.bulk)
    }

    @Test
    fun `Alle laden zeigt den Fortschritt`() = runTest(dispatcher) {
        fake.files.value = listOf(file("a", "A"), file("b", "B", position = 1))
        fake.gate = CompletableDeferred()
        val vm = newVm()
        advanceUntilIdle()
        vm.requestDownloadAll()
        advanceUntilIdle()
        val bulk = vm.state.value.bulk
        assertNotNull(bulk)
        assertEquals(2, bulk!!.total)
        assertEquals(0, bulk.done)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.state.value.bulk)
    }

    @Test
    fun `viele Dateien brauchen eine Rückfrage vor Alle laden`() = runTest(dispatcher) {
        fake.files.value = (1..31).map { file("d$it", "D$it", position = it) }
        val vm = newVm()
        advanceUntilIdle()
        vm.requestDownloadAll()
        advanceUntilIdle()
        assertEquals(DownloadAllPlan(files = 31, folders = 0), vm.state.value.confirmDownloadAll)
        assertTrue(fake.downloadCalls.isEmpty())

        vm.dismissDownloadAll()
        advanceUntilIdle()
        assertNull(vm.state.value.confirmDownloadAll)

        vm.requestDownloadAll()
        vm.confirmDownloadAll()
        advanceUntilIdle()
        assertEquals(31, fake.downloadCalls.size)
    }

    @Test
    fun `mehr als zehn Ordner brauchen ebenfalls eine Rückfrage`() = runTest(dispatcher) {
        fake.files.value = (1..11).map { file("o$it", "O$it", position = it, kind = LearnwebFile.KIND_FOLDER) }
        val vm = newVm()
        advanceUntilIdle()
        vm.requestDownloadAll()
        advanceUntilIdle()
        assertEquals(DownloadAllPlan(files = 0, folders = 11), vm.state.value.confirmDownloadAll)
        assertTrue(fake.folderCalls.isEmpty())
    }

    @Test
    fun `Offline löschen ist während laufender Downloads gesperrt`() = runTest(dispatcher) {
        fake.files.value = listOf(file("a", "A"), file("b", "B", position = 1, local = "x"))
        fake.gate = CompletableDeferred()
        val vm = newVm()
        advanceUntilIdle()
        vm.onFileClick(vm.state.value.allFiles.first { it.fileKey == "a" })
        advanceUntilIdle()
        vm.deleteCourseFiles()
        advanceUntilIdle()
        assertTrue(fake.deletedCourses.isEmpty())
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `Dateien eines früheren Kurses bleiben erreichbar, ohne Abruf`() = runTest(dispatcher) {
        every { learnweb.observeCourses() } returns flowOf(emptyList())
        fake.listing.value = LearnwebFileListing("learnweb2099-5", 5, "Alter Kurs", "https://lw.example/learnweb2099/course/view.php?id=5", 1, 0)
        fake.files.value = listOf(file("a", "Skript", local = "x", size = 3))
        val vm = newVm()
        advanceUntilIdle()
        val state = vm.state.value
        assertTrue(state.isFormerCourse)
        assertEquals("Alter Kurs", state.courseName)
        assertEquals(1, state.offlineCount)
        assertTrue(fake.refreshCalls.isEmpty())
    }

    // ---- Fake -------------------------------------------------------------------

    private class FakeRepo : LearnwebFilesRepository {
        val files = MutableStateFlow<List<LearnwebFile>>(emptyList())
        val listing = MutableStateFlow<LearnwebFileListing?>(null)
        val refreshCalls = mutableListOf<Boolean>()
        val downloadCalls = mutableListOf<String>()
        val folderCalls = mutableListOf<String>()
        val folderForce = mutableListOf<Boolean>()
        val folderChildren = mutableMapOf<String, List<LearnwebFile>>()
        val seen = mutableListOf<String>()
        val deletedFiles = mutableListOf<String>()
        val deletedCourses = mutableListOf<String>()
        var refreshResult: AppResult<Unit> = AppResult.Success(Unit)
        var failDownload = false
        var downloadError: Throwable? = null
        var gate: CompletableDeferred<Unit>? = null
        var running = 0
        var maxParallel = 0

        override fun observeFiles(courseKey: String): Flow<List<LearnwebFile>> = files
        override fun observeListing(courseKey: String): Flow<LearnwebFileListing?> = listing
        override fun observeOfflineSummaries(): Flow<List<LearnwebOfflineSummary>> = files.map { emptyList() }

        override suspend fun refreshListing(course: LearnwebCourse, force: Boolean): AppResult<Unit> {
            refreshCalls += force
            return refreshResult
        }

        override suspend fun loadFolder(fileKey: String, force: Boolean): AppResult<Unit> {
            folderCalls += fileKey
            folderForce += force
            files.value = files.value.map { if (it.fileKey == fileKey) it.copy(folderLoadedAt = 1) else it } +
                folderChildren[fileKey].orEmpty()
            return AppResult.Success(Unit)
        }

        override suspend fun download(fileKey: String, onProgress: (Long, Long?) -> Unit): AppResult<LearnwebFile> {
            downloadCalls += fileKey
            running++
            maxParallel = maxOf(maxParallel, running)
            try {
                onProgress(1, 2)
                gate?.await()
                downloadError?.let { return AppResult.Failure(it) }
                if (failDownload) return AppResult.Failure(IOException("weg"))
                val updated = files.value.first { it.fileKey == fileKey }
                    .copy(localPath = "learnweb/5/$fileKey.pdf", localName = "$fileKey.pdf", mimeType = "application/pdf")
                files.value = files.value.map { if (it.fileKey == fileKey) updated else it }
                return AppResult.Success(updated)
            } finally {
                running--
            }
        }

        override fun localFile(file: LearnwebFile): File? = file.localPath?.let { File("/tmp/fake", it) }

        override suspend fun markSeen(fileKey: String) {
            seen += fileKey
        }

        override suspend fun deleteLocal(fileKey: String) {
            deletedFiles += fileKey
        }

        override suspend fun deleteCourse(courseKey: String) {
            deletedCourses += courseKey
        }

        override suspend fun deleteEverything() {}

        override suspend fun sweepOrphans() {}
    }
}
