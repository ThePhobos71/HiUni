package de.transio.hiuni.feature.learnweb.files

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.transio.hiuni.core.common.AppResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

interface LearnwebFilesRepository {
    fun observeFiles(courseId: Long): Flow<List<LearnwebFile>>
    fun observeListing(courseId: Long): Flow<LearnwebFileListing?>
    fun observeOfflineSummaries(): Flow<List<LearnwebOfflineSummary>>

    /**
     * Liest die Kursseite und gleicht die Dateiliste ab. Ohne [force] höchstens
     * alle [LIST_THROTTLE_MS]. Nur auf Aktion des Nutzers aufrufen.
     */
    suspend fun refreshListing(courseId: Long, courseUrl: String, force: Boolean): AppResult<Unit>

    /** Liest den Inhalt eines Ordners (ohne [force] nur, wenn noch nie gelesen). */
    suspend fun loadFolder(fileKey: String, force: Boolean): AppResult<Unit>

    /** Lädt eine Datei in den app-internen Speicher. [onProgress]: Bytes, Gesamtgröße falls bekannt. */
    suspend fun download(fileKey: String, onProgress: (Long, Long?) -> Unit): AppResult<LearnwebFile>

    /** Die geladene Kopie, null wenn nicht (mehr) vorhanden. */
    fun localFile(file: LearnwebFile): File?

    suspend fun markSeen(fileKey: String)
    suspend fun deleteLocal(fileKey: String)
    suspend fun deleteCourse(courseId: Long)

    companion object {
        const val LIST_THROTTLE_MS = 10L * 60 * 1000
    }
}

/** App-interner Speicherort: `<baseDir>/learnweb/<Kurs>/<Datei-Hash>/<Name>`. */
class LearnwebFileStorage(val baseDir: File) {
    fun courseDir(courseId: Long): File = File(baseDir, "$ROOT/$courseId")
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

    override fun observeFiles(courseId: Long) = dao.observeByCourse(courseId)
    override fun observeListing(courseId: Long) = dao.observeListing(courseId)
    override fun observeOfflineSummaries() = dao.observeOfflineSummaries()

    override suspend fun refreshListing(courseId: Long, courseUrl: String, force: Boolean): AppResult<Unit> =
        catching {
            val now = clock()
            val previous = dao.getListing(courseId)
            if (!force && previous != null && now - previous.listedAt < LearnwebFilesRepository.LIST_THROTTLE_MS) {
                return@catching
            }

            val content = readCourse(courseUrl)
            val listed = LearnwebFileMerge.flattenCourse(courseId, content)
            val result = LearnwebFileMerge.merge(
                existing = dao.getByCourse(courseId),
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
                mergeFolder(LearnwebFileMerge.folderKey(courseId, folder.cmId), files, now)
            }
            // Wenige Ordner gleich mit öffnen, damit "Alle laden" vollständig ist.
            if (folders.size <= AUTO_FOLDER_LIMIT) {
                for (folder in folders.filter { it.inlineFiles == null }) {
                    val key = LearnwebFileMerge.folderKey(courseId, folder.cmId)
                    runCatching { readFolder(key, now) }
                        .onFailure { if (it is CancellationException) throw it }
                        .onFailure { Timber.w("Learnweb-Dateien: Ordner nicht lesbar (%s)", it.javaClass.simpleName) }
                }
            }

            checkRevisions(courseId)

            dao.upsertListing(LearnwebFileListing(courseId, now, content.otherCount))
            Timber.i(
                "Learnweb-Dateien: %d Einträge, %d Ordner, %d andere Inhalte",
                listed.size, folders.size, content.otherCount
            )
        }

    override suspend fun loadFolder(fileKey: String, force: Boolean): AppResult<Unit> = catching {
        val folder = dao.get(fileKey) ?: error("Ordner nicht gefunden")
        if (!force && folder.folderLoadedAt != null) return@catching
        readFolder(fileKey, clock())
    }

    override suspend fun download(fileKey: String, onProgress: (Long, Long?) -> Unit): AppResult<LearnwebFile> =
        catching {
            val file = dao.get(fileKey) ?: error("Datei nicht gefunden")
            check(!file.isFolder) { "Ordner lassen sich nicht als Datei laden" }
            val dir = File(storage.courseDir(file.courseId), hash(file.fileKey))
            dir.mkdirs()
            val part = File(dir, "download.part")
            try {
                var meta = source.download(downloadUrl(file), part, onProgress)
                if (file.kind == LearnwebFile.KIND_FILE && isHtml(meta) && !meta.finalUrl.contains("pluginfile.php")) {
                    // Moodle hat eine Zwischenseite statt der Datei geliefert.
                    val html = part.readText()
                    val real = LearnwebContentParser.findFileLinkInResourcePage(html, meta.finalUrl)
                        ?: throw IOException("Diese Datei lässt sich nur im Browser öffnen")
                    meta = source.download(real, part, onProgress)
                }
                val name = fileNameFor(file, meta)
                val target = File(dir, name)
                dir.listFiles()?.filter { it != part }?.forEach { it.delete() }
                if (!part.renameTo(target)) throw IOException("Datei konnte nicht gespeichert werden")
                val revision = LearnwebContentParser.revisionOf(meta.finalUrl)
                val updated = file.copy(
                    localPath = storage.relative(target),
                    localName = name,
                    mimeType = LearnwebFileTypes.mimeFor(name, meta.contentType),
                    sizeBytes = target.length(),
                    downloadedAt = clock(),
                    downloadedRevision = revision,
                    remoteRevision = revision,
                    isNew = false
                )
                dao.upsertAll(listOf(updated))
                updated
            } catch (t: Throwable) {
                part.delete()
                if (dir.listFiles().isNullOrEmpty()) dir.delete()
                throw t
            }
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
                val othersKept = dao.getByCourse(file.courseId)
                    .any { it.parentKey == parentKey && it.fileKey != file.fileKey && it.isDownloaded }
                if (parent?.removedRemotely == true && !othersKept) deletes += parentKey
            }
            dao.deleteKeys(deletes)
        } else {
            dao.upsertAll(listOf(file.clearedLocal()))
        }
    }

    override suspend fun deleteCourse(courseId: Long) {
        storage.courseDir(courseId).deleteRecursively()
        val files = dao.getByCourse(courseId)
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
            existing = dao.getByCourse(folder.courseId),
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
    private suspend fun checkRevisions(courseId: Long) {
        val candidates = dao.getByCourse(courseId)
            .filter { it.kind == LearnwebFile.KIND_FILE && it.isDownloaded && !it.removedRemotely }
            .sortedBy { it.downloadedAt ?: 0L }
            .take(REVISION_CHECK_LIMIT)
        for (file in candidates) {
            val target = runCatching { source.redirectTarget(downloadUrl(file)) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull() ?: continue
            val revision = LearnwebContentParser.revisionOf(target) ?: continue
            if (revision != file.remoteRevision) {
                dao.get(file.fileKey)?.let { dao.upsertAll(listOf(it.copy(remoteRevision = revision))) }
            }
        }
    }

    private fun downloadUrl(file: LearnwebFile): String =
        if (file.kind == LearnwebFile.KIND_FILE) {
            file.url + (if (file.url.contains('?')) "&" else "?") + "redirect=1"
        } else {
            file.url
        }

    private fun isHtml(meta: DownloadMeta): Boolean =
        meta.contentType?.lowercase()?.startsWith("text/html") == true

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
        downloadedAt = null, downloadedRevision = null, remoteRevision = null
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
    }
}
