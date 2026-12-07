package de.transio.hiuni.feature.learnweb.files

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.transio.hiuni.core.auth.CasSession
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import de.transio.hiuni.feature.learnweb.data.LearnwebCourse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

interface LearnwebFilesRepository {
    fun observeFiles(courseKey: String): Flow<List<LearnwebFile>>
    fun observeListing(courseKey: String): Flow<LearnwebFileListing?>
    fun observeOfflineSummaries(): Flow<List<LearnwebOfflineSummary>>

    /**
     * Liest die Kursseite und gleicht die Dateiliste ab. Ohne [force] höchstens
     * alle [LIST_THROTTLE_MS]. Nur auf Aktion des Nutzers aufrufen.
     */
    suspend fun refreshListing(course: LearnwebCourse, force: Boolean): AppResult<Unit>

    /** Liest den Inhalt eines Ordners (ohne [force] nur, wenn noch nie gelesen). */
    suspend fun loadFolder(fileKey: String, force: Boolean): AppResult<Unit>

    /** Lädt eine Datei in den app-internen Speicher. [onProgress]: Bytes, Gesamtgröße falls bekannt. */
    suspend fun download(fileKey: String, onProgress: (Long, Long?) -> Unit): AppResult<LearnwebFile>

    /** Die geladene Kopie, null wenn nicht (mehr) vorhanden. */
    fun localFile(file: LearnwebFile): File?

    suspend fun markSeen(fileKey: String)
    suspend fun deleteLocal(fileKey: String)
    suspend fun deleteCourse(courseKey: String)

    /** Löscht alle Learnweb-Dateien samt Listen, etwa beim Abmelden. */
    suspend fun deleteEverything()

    /** Entfernt Dateien unter `learnweb/`, zu denen es keine Zeile mehr gibt. */
    suspend fun sweepOrphans()

    companion object {
        const val LIST_THROTTLE_MS = 10L * 60 * 1000
    }
}

/** App-interner Speicherort: `<baseDir>/learnweb/<Kurs>/<Datei-Hash>/<Name>`. */
class LearnwebFileStorage(val baseDir: File) {
    fun courseDir(courseKey: String): File = File(baseDir, "$ROOT/${LearnwebFileTypes.safeFileName(courseKey)}")
    fun rootDir(): File = File(baseDir, ROOT)
    fun resolve(localPath: String): File = File(baseDir, localPath)
    fun relative(file: File): String = file.relativeTo(baseDir).path

    companion object {
        const val ROOT = "learnweb"
    }
}

@Singleton
class LearnwebFilesRepositoryImpl(
    private val dao: LearnwebFileDao,
    private val source: LearnwebFileSource,
    private val storage: LearnwebFileStorage,
    private val clock: () -> Long
) : LearnwebFilesRepository {

    @Inject
    constructor(dao: LearnwebFileDao, source: LearnwebFileSource, storage: LearnwebFileStorage) :
        this(dao, source, storage, { System.currentTimeMillis() })

    private val downloadLocks = ConcurrentHashMap<String, Mutex>()

    override fun observeFiles(courseKey: String) = dao.observeByCourse(courseKey)
    override fun observeListing(courseKey: String) = dao.observeListing(courseKey)
    override fun observeOfflineSummaries() = dao.observeOfflineSummaries()

    override suspend fun refreshListing(course: LearnwebCourse, force: Boolean): AppResult<Unit> =
        catching {
            val courseKey = LearnwebCourseKeys.of(course.url, course.courseId)
            val courseUrl = course.url
            val now = clock()
            val previous = dao.getListing(courseKey)
            if (!force && previous != null && now - previous.listedAt < LearnwebFilesRepository.LIST_THROTTLE_MS) {
                return@catching
            }

            val content = readCourse(courseUrl)
            val listed = LearnwebFileMerge.flattenCourse(courseKey, content)
            val result = LearnwebFileMerge.merge(
                existing = dao.getByCourse(courseKey),
                listed = listed,
                scopeParent = null,
                firstListing = previous == null,
                now = now
            )
            dao.apply(result.upserts, result.deletes)

            // Ordner mit Inhalt direkt auf der Kursseite.
            val folders = content.sections.flatMap { it.items }.filterIsInstance<ParsedFolder>()
            for (folder in folders) {
                val files = folder.inlineFiles ?: continue
                mergeFolder(LearnwebFileMerge.folderKey(courseKey, folder.cmId), files, now)
            }
            // Wenige Ordner gleich mit öffnen, damit "Alle laden" vollständig ist.
            if (folders.size <= AUTO_FOLDER_LIMIT) {
                for (folder in folders.filter { it.inlineFiles == null }) {
                    val key = LearnwebFileMerge.folderKey(courseKey, folder.cmId)
                    runCatching { readFolder(key, now) }
                        .onFailure { if (it is CancellationException) throw it }
                        .onFailure { Timber.w("Learnweb-Dateien: Ordner nicht lesbar (%s)", it.javaClass.simpleName) }
                }
            }

            checkRevisions(courseKey)

            dao.upsertListing(LearnwebFileListing(courseKey, course.courseId, course.name, course.url, now, content.otherCount))
            Timber.i(
                "Learnweb-Dateien: %d Einträge, %d Ordner, %d andere Inhalte",
                listed.size, folders.size, content.otherCount
            )
        }

    override suspend fun loadFolder(fileKey: String, force: Boolean): AppResult<Unit> = catching {
        val folder = dao.get(fileKey) ?: error("Ordner nicht gefunden")
        val now = clock()
        val loadedAt = folder.folderLoadedAt
        if (!force && loadedAt != null && now - loadedAt < LearnwebFilesRepository.LIST_THROTTLE_MS) return@catching
        readFolder(fileKey, now)
    }

    override suspend fun download(fileKey: String, onProgress: (Long, Long?) -> Unit): AppResult<LearnwebFile> =
        catching {
            val requestedAt = clock()
            // Eine Sperre je Datei: zwei Bildschirme (Back-Stack) dürfen nicht in
            // dieselbe .part-Datei schreiben.
            val lock = downloadLocks.computeIfAbsent(fileKey) { Mutex() }
            lock.withLock {
                val file = dao.get(fileKey) ?: error("Datei nicht gefunden")
                // Wer gewartet hat, bekommt die gerade geladene Kopie statt eines zweiten Abrufs.
                if (file.isDownloaded && !file.isChanged && (file.downloadedAt ?: 0L) >= requestedAt) {
                    return@withLock file
                }
                downloadLocked(file, onProgress)
            }
        }

    private suspend fun downloadLocked(file: LearnwebFile, onProgress: (Long, Long?) -> Unit): LearnwebFile {
        check(!file.isFolder) { "Ordner lassen sich nicht als Datei laden" }
        val base = LearnwebContentParser.instanceBase(file.url) ?: throw LearnwebForeignHostException()
        if (!LearnwebContentParser.isOwnUrl(file.url, base)) throw LearnwebForeignHostException()
        // Vorab: was sicher nicht geöffnet werden darf, wird gar nicht erst geladen.
        val knownExtension = file.kind != LearnwebFile.KIND_FILE && LearnwebFileTypes.extensionOf(file.name) != null
        if (knownExtension && !LearnwebFileTypes.isOpenable(file.name)) throw LearnwebNotOpenableException()
        if (file.kind == LearnwebFile.KIND_FILE && LearnwebFileTypes.isBlockedTypeKey(file.typeKey)) {
            throw LearnwebNotOpenableException()
        }

        val dir = File(storage.courseDir(file.courseKey), hash(file.fileKey))
        dir.mkdirs()
        val part = File(dir, PART_NAME)
        try {
            val meta = fetchFile(file, downloadUrl(file), base, part, onProgress, renewed = false)
            var name = fileNameFor(file, meta)
            if (LearnwebFileTypes.extensionOf(name) == null) {
                LearnwebFileTypes.extensionForMime(meta.contentType)?.let { name = "$name.$it" }
            }
            val mime = LearnwebFileTypes.mimeFor(name, meta.contentType) ?: throw LearnwebNotOpenableException()
            val target = File(dir, LearnwebFileTypes.safeFileName(name))
            dir.listFiles()?.filter { it != part }?.forEach { it.deleteRecursively() }
            if (!part.renameTo(target)) throw IOException("Datei konnte nicht gespeichert werden")
            val revision = LearnwebContentParser.revisionOf(meta.finalUrl)
            val now = clock()
            // Frisch lesen und nur die Download-Felder setzen: ein Listenabruf während
            // des Ladens darf nicht überschrieben werden.
            val fresh = dao.get(file.fileKey) ?: file
            val updated = fresh.copy(
                localPath = storage.relative(target),
                localName = target.name,
                mimeType = mime,
                sizeBytes = target.length(),
                downloadedAt = now,
                downloadedRevision = revision,
                remoteRevision = revision,
                revisionCheckedAt = now,
                isNew = false
            )
            dao.upsertAll(listOf(updated))
            return updated
        } catch (t: Throwable) {
            part.delete()
            if (dir.listFiles().isNullOrEmpty()) dir.delete()
            throw t
        }
    }

    /**
     * Lädt [url] nach [part] und prüft, was zurückkam: nur die eigene Instanz,
     * nie eine HTML-Seite als Datei. Bei einer Login-Seite (Moodle oder CAS) wird
     * einmal neu angemeldet; eine Zwischenseite einer Ressource führt zum
     * eigentlichen Datei-Link.
     */
    private suspend fun fetchFile(
        file: LearnwebFile,
        url: String,
        base: String,
        part: File,
        onProgress: (Long, Long?) -> Unit,
        renewed: Boolean,
        intermediate: Boolean = false
    ): DownloadMeta {
        part.delete()
        val meta = source.download(url, part, onProgress) { LearnwebContentParser.isOwnUrl(it, base) }
        if (!meta.written || !LearnwebContentParser.isOwnUrl(meta.finalUrl, base)) {
            part.delete()
            if (!looksLikeLogin(meta.finalUrl)) throw LearnwebForeignHostException()
            return renewAndRetry(file, url, base, part, onProgress, renewed, intermediate)
        }
        if (!isHtml(meta, part)) return meta

        val html = part.readText()
        part.delete()
        if (!LearnwebContentParser.looksAuthenticated(html)) {
            return renewAndRetry(file, url, base, part, onProgress, renewed, intermediate)
        }
        if (file.kind == LearnwebFile.KIND_FILE && !intermediate) {
            val real = LearnwebContentParser.findFileLinkInResourcePage(html, meta.finalUrl)
                ?: throw LearnwebUnexpectedPageException()
            return fetchFile(file, real, base, part, onProgress, renewed, intermediate = true)
        }
        throw LearnwebUnexpectedPageException()
    }

    private suspend fun renewAndRetry(
        file: LearnwebFile,
        url: String,
        base: String,
        part: File,
        onProgress: (Long, Long?) -> Unit,
        renewed: Boolean,
        intermediate: Boolean
    ): DownloadMeta {
        if (renewed) throw LearnwebAuthExpiredException()
        source.renewSession()
        return fetchFile(file, url, base, part, onProgress, renewed = true, intermediate = intermediate)
    }

    private fun looksLikeLogin(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("/login") || lower.substringAfter("://").startsWith("cas.")
    }

    override fun localFile(file: LearnwebFile): File? =
        file.localPath?.let(storage::resolve)?.takeIf { it.isFile }

    override suspend fun markSeen(fileKey: String) {
        val file = dao.get(fileKey) ?: return
        if (file.isNew) dao.upsertAll(listOf(file.copy(isNew = false)))
    }

    override suspend fun deleteLocal(fileKey: String) {
        val file = dao.get(fileKey) ?: return
        file.localPath?.let { storage.resolve(it).parentFile?.deleteRecursively() }
        if (file.removedRemotely) {
            val deletes = mutableListOf(file.fileKey)
            // Verschwundener Ordner ohne weitere geladene Datei geht mit.
            file.parentKey?.let { parentKey ->
                val parent = dao.get(parentKey)
                val othersKept = dao.getByCourse(file.courseKey)
                    .any { it.parentKey == parentKey && it.fileKey != file.fileKey && it.isDownloaded }
                if (parent?.removedRemotely == true && !othersKept) deletes += parentKey
            }
            dao.deleteKeys(deletes)
        } else {
            dao.upsertAll(listOf(file.clearedLocal()))
        }
    }

    override suspend fun deleteEverything() {
        storage.rootDir().deleteRecursively()
        dao.deleteEverything()
    }

    override suspend fun sweepOrphans() {
        val root = storage.rootDir()
        val courseDirs = root.listFiles() ?: return
        val referenced = dao.getDownloaded()
            .mapNotNull { it.localPath?.let(storage::resolve)?.parentFile?.canonicalPath }
            .toSet()
        val recent = clock() - ORPHAN_GRACE_MS
        for (courseDir in courseDirs) {
            if (!courseDir.isDirectory) {
                courseDir.delete()
                continue
            }
            for (child in courseDir.listFiles().orEmpty()) {
                if (child.canonicalPath in referenced) continue
                // Ein gerade laufender Download hat noch keine Zeile: in Ruhe lassen.
                val part = File(child, PART_NAME)
                if (part.isFile && part.lastModified() > recent) continue
                child.deleteRecursively()
            }
            if (courseDir.listFiles().isNullOrEmpty()) courseDir.delete()
        }
    }

    override suspend fun deleteCourse(courseKey: String) {
        storage.courseDir(courseKey).deleteRecursively()
        val files = dao.getByCourse(courseKey)
        val gone = files.filter { it.removedRemotely }.map { it.fileKey }
        val cleared = files.filter { !it.removedRemotely && it.isDownloaded }.map { it.clearedLocal() }
        dao.apply(cleared, gone)
    }

    // ---- intern ---------------------------------------------------------------

    private suspend fun readCourse(courseUrl: String): ParsedCourseContent {
        val content = LearnwebContentParser.parseCoursePage(source.fetchPage(courseUrl), courseUrl)
        if (content.sectionPageUrls.isEmpty()) return content
        val sections = mutableListOf<ParsedSection>()
        var other = content.otherCount
        for (url in content.sectionPageUrls.take(SECTION_PAGE_LIMIT)) {
            val page = LearnwebContentParser.parseCoursePage(source.fetchPage(url), url)
            sections += page.sections
            other += page.otherCount
        }
        return ParsedCourseContent(sections, other)
    }

    private suspend fun readFolder(folderKey: String, now: Long) {
        val folder = dao.get(folderKey) ?: return
        val files = LearnwebContentParser.parseFolderPage(source.fetchPage(folder.url), folder.url)
        mergeFolder(folderKey, files, now)
    }

    private suspend fun mergeFolder(folderKey: String, files: List<ParsedFolderFile>, now: Long) {
        val folder = dao.get(folderKey) ?: return
        val result = LearnwebFileMerge.merge(
            existing = dao.getByCourse(folder.courseKey),
            listed = LearnwebFileMerge.flattenFolder(folder, files),
            scopeParent = folderKey,
            firstListing = folder.folderLoadedAt == null,
            now = now
        )
        dao.apply(result.upserts + folder.copy(folderLoadedAt = now), result.deletes)
    }

    /**
     * Die Kursseite nennt kein Datum. Für geladene Einzeldateien fragen wir die
     * Weiterleitung ab (ohne ihr zu folgen): ihr Ziel trägt die Revision.
     */
    private suspend fun checkRevisions(courseKey: String) {
        val candidates = dao.getByCourse(courseKey)
            .filter { it.kind == LearnwebFile.KIND_FILE && it.isDownloaded && !it.removedRemotely }
            // Reihum: am längsten nicht geprüfte zuerst, damit bei mehr als
            // REVISION_CHECK_LIMIT geladenen Dateien jede irgendwann drankommt.
            .sortedWith(compareBy({ it.revisionCheckedAt ?: 0L }, { it.downloadedAt ?: 0L }))
            .take(REVISION_CHECK_LIMIT)
        for (file in candidates) {
            val base = LearnwebContentParser.instanceBase(file.url) ?: continue
            val target = runCatching { source.redirectTarget(downloadUrl(file)) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
            val revision = target
                ?.takeIf { LearnwebContentParser.isOwnUrl(it, base) }
                ?.let(LearnwebContentParser::revisionOf)
            val fresh = dao.get(file.fileKey) ?: continue
            dao.upsertAll(
                listOf(fresh.copy(remoteRevision = revision ?: fresh.remoteRevision, revisionCheckedAt = clock()))
            )
        }
    }

    private fun downloadUrl(file: LearnwebFile): String =
        if (file.kind == LearnwebFile.KIND_FILE) {
            file.url + (if (file.url.contains('?')) "&" else "?") + "redirect=1"
        } else {
            file.url
        }

    /** HTML am Content-Type oder am Anfang der Datei erkannt (manche Server sagen octet-stream). */
    private fun isHtml(meta: DownloadMeta, part: File): Boolean {
        if (meta.contentType?.lowercase()?.let { it.startsWith("text/html") || it.startsWith("application/xhtml") } == true) {
            return true
        }
        if (!part.isFile) return false
        val head = part.inputStream().use { input ->
            val buffer = ByteArray(512)
            val read = input.read(buffer)
            if (read <= 0) "" else String(buffer, 0, read, Charsets.ISO_8859_1)
        }.trimStart().lowercase()
        return head.startsWith("<!doctype html") || head.startsWith("<html")
    }

    private fun fileNameFor(file: LearnwebFile, meta: DownloadMeta): String {
        val fromUrl = meta.finalUrl.takeIf { it.contains("pluginfile.php") }
            ?.let(LearnwebContentParser::fileNameOf)
        val fromHeader = meta.contentDisposition
            ?.let { DISPOSITION_NAME.find(it)?.groupValues?.get(1) }
        var name = LearnwebFileTypes.safeFileName(
            fromUrl?.takeIf { it.isNotBlank() } ?: fromHeader?.takeIf { it.isNotBlank() } ?: file.name
        )
        if (LearnwebFileTypes.extensionOf(name) == null) {
            LearnwebFileTypes.extensionForMime(meta.contentType)?.let { name = "$name.$it" }
        }
        return name
    }

    private fun LearnwebFile.clearedLocal() = copy(
        localPath = null, localName = null, mimeType = null, sizeBytes = null,
        downloadedAt = null, downloadedRevision = null, remoteRevision = null, revisionCheckedAt = null
    )

    private fun hash(key: String): String =
        MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }

    /** Wie runCatchingApp, aber Abbruch bleibt Abbruch. */
    private inline fun <T> catching(block: () -> T): AppResult<T> = try {
        AppResult.Success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Timber.w("Learnweb-Dateien: %s", t.javaClass.simpleName)
        AppResult.Failure(t)
    }

    private companion object {
        const val AUTO_FOLDER_LIMIT = 5
        const val SECTION_PAGE_LIMIT = 20
        const val REVISION_CHECK_LIMIT = 15
        const val PART_NAME = "download.part"
        const val ORPHAN_GRACE_MS = 60L * 60 * 1000
        val DISPOSITION_NAME = Regex("""filename="?([^";]+)"?""")
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LearnwebFilesModule {
    @Binds
    @Singleton
    abstract fun bindRepository(impl: LearnwebFilesRepositoryImpl): LearnwebFilesRepository

    @Binds
    @Singleton
    abstract fun bindSource(impl: LearnwebHttpFileSource): LearnwebFileSource

    companion object {
        @Provides
        @Singleton
        fun provideStorage(@ApplicationContext context: Context): LearnwebFileStorage =
            LearnwebFileStorage(context.filesDir)

        @Provides
        @Singleton
        fun provideAccountGuard(
            casSession: CasSession,
            repository: LearnwebFilesRepository,
            @ApplicationScope scope: CoroutineScope
        ): LearnwebFilesAccountGuard = LearnwebFilesAccountGuard(casSession.state, repository, scope)
    }
}
