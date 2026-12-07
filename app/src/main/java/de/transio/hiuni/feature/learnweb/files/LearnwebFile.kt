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
    indices = [Index(value = ["courseId"])]
)
data class LearnwebFile(
    /** Eindeutig über alle Kurse, zum Beispiel `c12:res:345` oder `c12:folder:6:Sub/a.pdf`. */
    @PrimaryKey val fileKey: String,
    val courseId: Long,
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
    val firstSeenAt: Long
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

/** Je Kurs: wann die Dateiliste zuletzt gelesen wurde und wie viele andere Inhalte es gibt. */
@Entity(tableName = "learnweb_file_listings")
data class LearnwebFileListing(
    @PrimaryKey val courseId: Long,
    val listedAt: Long,
    val otherCount: Int
)

/** Belegter Speicher eines Kurses. */
data class LearnwebOfflineSummary(
    val courseId: Long,
    val fileCount: Int,
    val bytes: Long
)

@Dao
interface LearnwebFileDao {

    @Query(
        "SELECT * FROM learnweb_files WHERE courseId = :courseId " +
            "ORDER BY sectionIndex, position, subfolder COLLATE NOCASE, name COLLATE NOCASE"
    )
    fun observeByCourse(courseId: Long): Flow<List<LearnwebFile>>

    @Query("SELECT * FROM learnweb_files WHERE courseId = :courseId")
    suspend fun getByCourse(courseId: Long): List<LearnwebFile>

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
        "SELECT courseId, COUNT(*) AS fileCount, COALESCE(SUM(sizeBytes), 0) AS bytes " +
            "FROM learnweb_files WHERE localPath IS NOT NULL GROUP BY courseId"
    )
    fun observeOfflineSummaries(): Flow<List<LearnwebOfflineSummary>>

    @Query("SELECT * FROM learnweb_file_listings WHERE courseId = :courseId")
    fun observeListing(courseId: Long): Flow<LearnwebFileListing?>

    @Query("SELECT * FROM learnweb_file_listings WHERE courseId = :courseId")
    suspend fun getListing(courseId: Long): LearnwebFileListing?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertListing(listing: LearnwebFileListing)
}
