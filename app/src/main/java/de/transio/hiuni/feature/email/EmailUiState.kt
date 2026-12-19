package de.transio.hiuni.feature.email

import de.transio.hiuni.feature.email.data.EmailAttachment
import de.transio.hiuni.feature.email.data.EmailEntity
import de.transio.hiuni.feature.email.data.IcsInvite
import de.transio.hiuni.feature.email.data.folders.MailFolderEntity
import de.transio.hiuni.feature.email.data.folders.MailFolderRules

enum class EmailFolder { INBOX, SENT, ARCHIVE, STARRED }

data class EmailUiState(
    val folder: EmailFolder = EmailFolder.INBOX,
    val emails: List<EmailEntity> = emptyList(),
    val selectedEmail: EmailEntity? = null,
    val selectedBodyPlain: String? = null,
    val selectedBodyHtml: String? = null,
    val selectedAttachments: List<EmailAttachment> = emptyList(),
    val selectedInvite: IcsInvite? = null,
    val isRefreshing: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingBody: Boolean = false,
    val downloadingPartIndex: Int? = null,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val hasCredentials: Boolean = false,
    val isSearchOpen: Boolean = false,
    val searchQuery: String = "",
    val swipeRightAction: MailSwipeAction = MailSwipeAction.DEFAULT_RIGHT,
    val swipeLeftAction: MailSwipeAction = MailSwipeAction.DEFAULT_LEFT,
    /** Aktiver Kategorie-Filter im Posteingang, `null` = alle. */
    val category: de.transio.hiuni.feature.email.data.MailCategory? = null,
    val requiresBiometric: Boolean = false,
    val isUnlocked: Boolean = true,
    /**
     * `false` bis Room zum ersten Mal geliefert hat. Unterscheidet „noch nicht gelesen"
     * von „gelesen und leer", damit der Empty-State nicht vor dem Cache aufblitzt.
     */
    val isContentLoaded: Boolean = false,
    /**
     * Geöffneter Server-Ordner. Gesetzt = Ordner-Ansicht, [folder] wird dann ignoriert.
     * Während der Ordner beim Öffnen geladen wird, steht [isRefreshing] auf `true`.
     */
    val serverFolder: MailFolderEntity? = null,
    /**
     * Pfad des geöffneten Server-Ordners, direkt aus dem ViewModel. Anders als [serverFolder]
     * auch gesetzt, wenn der Ordner (noch) nicht in der Ordnerliste steht. `null` = keine Ordner-Ansicht.
     */
    val serverFolderPath: String? = null,
    /** Alle Server-Ordner in Baum-Reihenfolge, für das Ordner-Sheet. */
    val folders: List<MailFolderEntity> = emptyList(),
    /** Summe der ungelesenen Mails über alle Ordner mit Mitteilungen. */
    val folderUnreadBadge: Int = 0,
    val isFolderSheetOpen: Boolean = false,
    /** Ordnerliste wird im Sheet per Pull-to-Refresh vom Server geholt. */
    val isRefreshingFolders: Boolean = false
) {
    /** Lock-Wall zeigen sobald Setting an UND noch nicht entsperrt. */
    val isLocked: Boolean get() = requiresBiometric && !isUnlocked
    val unreadCount: Int get() = emails.count { !it.isRead }
    val isSearchActive: Boolean get() = isSearchOpen && searchQuery.isNotBlank()

    /** Anzeigename des geöffneten Server-Ordners, ohne Listeneintrag der letzte Pfadteil. */
    val serverFolderTitle: String?
        get() = serverFolder?.displayName ?: serverFolderPath?.let { path -> MailFolderRules.lastSegment(path).ifEmpty { path } }

    /** Archivieren per Wischgeste geht nur im Posteingang, nicht in Ordnern, Gesendet oder Archiv. */
    fun canArchive(email: EmailEntity): Boolean = email.folder == EmailEntity.FOLDER_INBOX
}
