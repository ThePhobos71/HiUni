package de.transio.hiuni.feature.email.data.folders

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MailFolderDao {

    @Query("SELECT * FROM mail_folders ORDER BY sortIndex")
    fun observeAll(): Flow<List<MailFolderEntity>>

    @Query("SELECT * FROM mail_folders ORDER BY sortIndex")
    suspend fun all(): List<MailFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(list: List<MailFolderEntity>)

    /** Entfernt Ordner, die der Server nicht mehr meldet. */
    @Query("DELETE FROM mail_folders WHERE path NOT IN (:paths)")
    suspend fun deleteNotIn(paths: List<String>)

    @Query("UPDATE mail_folders SET notify = :value WHERE path = :path")
    suspend fun setNotify(path: String, value: Boolean)

    @Query("UPDATE mail_folders SET showInInbox = :value WHERE path = :path")
    suspend fun setShowInInbox(path: String, value: Boolean)

    @Query(
        "UPDATE mail_folders SET uidValidity = :uidValidity, uidNext = :uidNext, " +
            "messageCount = :messageCount, unreadCount = :unreadCount, lastSyncedAt = :lastSyncedAt " +
            "WHERE path = :path"
    )
    suspend fun updateStatus(
        path: String,
        uidValidity: Long,
        uidNext: Long,
        messageCount: Int,
        unreadCount: Int,
        lastSyncedAt: Long
    )
}
