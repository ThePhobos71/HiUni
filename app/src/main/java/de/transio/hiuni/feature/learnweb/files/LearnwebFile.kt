package de.transio.hiuni.feature.learnweb.files

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Eine Datei (oder ein Ordner) eines Learnweb-Kurses, wie sie die Kursseite zeigt,
 * dazu der Zustand der Kopie auf dem Gerät. Der Inhalt selbst liegt nur als Datei
 * im app-internen Speicher ([localPath], relativ zu `filesDir`).
 */
@Entity(
    tableName = "learnweb_files",
    indices = [Index(value = ["courseKey"])]
)
data class LearnwebFile(
    /**
     * Eindeutig über alle Kurse und Jahresinstanzen, zum Beispiel
     * `learnweb2026-12:res:345` oder `learnweb2026-12:folder:6:Sub/a.pdf`.
     */
    @PrimaryKey val fileKey: String,
    /** Kurs samt Instanz, siehe [LearnwebCourseKeys]. */
    val courseKey: String,
    /** [KIND_FILE], [KIND_FOLDER], [KIND_FOLDER_FILE] oder [KIND_EMBEDDED]. */
    val kind: String,
    /** Bei Dateien in einem Ordner der Schlüssel des Ordners, sonst null. */
    val parentKey: String? = null,
    val sectionIndex: Int,
    val sectionName: String,
    val position: Int,
    val name: String,
    /** Unterordner innerhalb eines Ordners ("" auf oberster Ebene). */
    val subfolder: String = "",
    /** Moodle-Symbolname der Kursseite (pdf, document, ...), null wenn unbekannt. */
    val typeKey: String? = null,
    /** Abruf-URL: bei Einzeldateien die Ressourcen-Seite, sonst der Datei-Link. */
    val url: String,
    /** Seit dem letzten Abruf neu oder umbenannt und noch nicht angesehen. */
    val isNew: Boolean = false,
    /** Im Learnweb nicht mehr vorhanden, die geladene Kopie bleibt bis zum Löschen. */
    val removedRemotely: Boolean = false,
    val localPath: String? = null,
    val localName: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
    val downloadedAt: Long? = null,
    /** Revision der geladenen Kopie (`mod_resource/content/<rev>`). */
    val downloadedRevision: String? = null,
    /** Zuletzt im Learnweb gesehene Revision. */
    val remoteRevision: String? = null,
    /** Nur für Ordner: wann ihr Inhalt zuletzt gelesen wurde. */
    val folderLoadedAt: Long? = null,
    val firstSeenAt: Long,
    /** Wann die Revision der geladenen Kopie zuletzt im Learnweb nachgefragt wurde. */
    val revisionCheckedAt: Long? = null
) {
    val isDownloaded: Boolean get() = localPath != null

    /** Geladen, aber im Learnweb gibt es inzwischen eine neuere Fassung. */
    val isChanged: Boolean
        get() = isDownloaded && downloadedRevision != null && remoteRevision != null &&
            downloadedRevision != remoteRevision

    val isFolder: Boolean get() = kind == KIND_FOLDER

    companion object {
        const val KIND_FILE = "FILE"
        const val KIND_FOLDER = "FOLDER"
        const val KIND_FOLDER_FILE = "FOLDER_FILE"
        const val KIND_EMBEDDED = "EMBEDDED"
    }
}

/**
 * Je Kurs: wann die Dateiliste zuletzt gelesen wurde, wie viele andere Inhalte es
 * gibt, dazu Name und Adresse des Kurses. Name und Adresse bleiben hier, damit
 * geladene Dateien auch dann erreichbar sind, wenn der Kurs aus der Learnweb-Liste
 * verschwindet (Semesterwechsel).
 */
@Entity(tableName = "learnweb_file_listings")
data class LearnwebFileListing(
    @PrimaryKey val courseKey: String,
    val courseId: Long,
    val courseName: String,
    val courseUrl: String,
    val listedAt: Long,
    val otherCount: Int
)

/**
 * Schlüssel eines Learnweb-Kurses für die Dateien: Jahresinstanz plus Kurs-ID,
 * etwa `learnweb2026-845`. Die Kurs-IDs gelten nur innerhalb einer Instanz
 * (`learnweb2026`, `learnweb2027`, ...), deshalb gehört die Instanz dazu.
 */
object LearnwebCourseKeys {
    fun of(courseUrl: String, courseId: Long): String {
        val instance = LearnwebContentParser.instanceBase(courseUrl)
            ?.substringAfterLast('/')
            ?.replace(Regex("[^A-Za-z0-9_]"), "_")
            ?.takeIf { it.isNotBlank() }
            ?: "learnweb"
        return "$instance-$courseId"
    }
}

/** Belegter Speicher eines Kurses. [courseName] stammt aus der letzten Dateiliste. */
data class LearnwebOfflineSummary(
    val courseKey: String,
    val courseName: String?,
    val fileCount: Int,
    val bytes: Long
)

@Dao
interface LearnwebFileDao {

    @Query(
        "SELECT * FROM learnweb_files WHERE courseKey = :courseKey " +
            "ORDER BY sectionIndex, position, subfolder COLLATE NOCASE, name COLLATE NOCASE"
    )
    fun observeByCourse(courseKey: String): Flow<List<LearnwebFile>>

    @Query("SELECT * FROM learnweb_files WHERE courseKey = :courseKey")
    suspend fun getByCourse(courseKey: String): List<LearnwebFile>

    @Query("SELECT * FROM learnweb_files WHERE localPath IS NOT NULL")
    suspend fun getDownloaded(): List<LearnwebFile>

    @Query("SELECT * FROM learnweb_files WHERE fileKey = :key")
    suspend fun get(key: String): LearnwebFile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(files: List<LearnwebFile>)

    @Query("DELETE FROM learnweb_files WHERE fileKey IN (:keys)")
    suspend fun deleteKeys(keys: List<String>)

    @Transaction
    suspend fun apply(upserts: List<LearnwebFile>, deletes: List<String>) {
        if (deletes.isNotEmpty()) deleteKeys(deletes)
        if (upserts.isNotEmpty()) upsertAll(upserts)
    }

    @Query(
        "SELECT f.courseKey AS courseKey, l.courseName AS courseName, COUNT(*) AS fileCount, " +
            "COALESCE(SUM(f.sizeBytes), 0) AS bytes " +
            "FROM learnweb_files f LEFT JOIN learnweb_file_listings l ON l.courseKey = f.courseKey " +
            "WHERE f.localPath IS NOT NULL GROUP BY f.courseKey"
    )
    fun observeOfflineSummaries(): Flow<List<LearnwebOfflineSummary>>

    @Query("SELECT * FROM learnweb_file_listings WHERE courseKey = :courseKey")
    fun observeListing(courseKey: String): Flow<LearnwebFileListing?>

    @Query("SELECT * FROM learnweb_file_listings WHERE courseKey = :courseKey")
    suspend fun getListing(courseKey: String): LearnwebFileListing?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertListing(listing: LearnwebFileListing)

    @Query("DELETE FROM learnweb_files")
    suspend fun deleteAllFiles()

    @Query("DELETE FROM learnweb_file_listings")
    suspend fun deleteAllListings()

    @Transaction
    suspend fun deleteEverything() {
        deleteAllFiles()
        deleteAllListings()
    }
}
