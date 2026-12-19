package de.transio.hiuni.feature.email.data.folders

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Ein Ordner, wie ihn der IMAP-Server per LIST meldet. Schlüssel ist der volle
 * Server-Pfad; [role] wird als Name (TEXT) gespeichert. Die Status-Felder
 * ([uidValidity], [uidNext], [messageCount]) bleiben leer, bis der Ordner zum
 * ersten Mal abgefragt wurde.
 */
@Entity(tableName = "mail_folders")
data class MailFolderEntity(
    @PrimaryKey val path: String,
    val displayName: String,
    val parentPath: String?,
    val depth: Int,
    val role: MailFolderRole,
    val selectable: Boolean,
    val synced: Boolean,
    val notify: Boolean,
    val showInInbox: Boolean,
    val uidValidity: Long?,
    val uidNext: Long?,
    val messageCount: Int?,
    val unreadCount: Int,
    val lastSyncedAt: Long?,
    val discoveredAt: Long,
    val sortIndex: Int
)
