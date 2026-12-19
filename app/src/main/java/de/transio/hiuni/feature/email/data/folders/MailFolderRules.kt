package de.transio.hiuni.feature.email.data.folders

/** Rolle eines Server-Ordners, bestimmt Standardwerte und ob er als `srv:`-Ordner läuft. */
enum class MailFolderRole { INBOX, SENT, ARCHIVE, TRASH, JUNK, DRAFTS, NORMAL }

/**
 * Ordner, wie ihn der Server meldet. [attributes] sind klein geschrieben und mit
 * Backslash, z.B. `"\\trash"` oder `"\\noselect"`.
 */
data class ServerFolderInfo(
    val path: String,
    val delimiter: Char?,
    val attributes: Set<String>,
    val selectable: Boolean,
)

/** Standardwerte für einen neu entdeckten Ordner. */
data class FolderDefaults(val synced: Boolean, val notify: Boolean, val showInInbox: Boolean)

/** STATUS-Werte eines Ordners (UIDVALIDITY, UIDNEXT, MESSAGES, UNSEEN). */
data class FolderStatusSnapshot(
    val uidValidity: Long,
    val uidNext: Long,
    val messageCount: Int,
    val unreadCount: Int,
)

/** Was der Sync mit einem Ordner tut: nichts, Header holen oder alles neu laden. */
enum class FolderSyncDecision { SKIP, FETCH, RESET }

/** Ein Ordner im Baum, mit letztem Pfadteil als Anzeigename und Tiefe ab 0. */
data class FolderNode(
    val info: ServerFolderInfo,
    val displayName: String,
    val parentPath: String?,
    val depth: Int,
)

/** Reine Regeln für Server-Ordner: Speicherschlüssel, Rollen, Baum und Abgleich. */
object MailFolderRules {

    /** Präfix für `EmailEntity.folder`, damit "Sent" oder "Archive" vom Server nicht mit den logischen Namen kollidieren. */
    const val STORAGE_PREFIX = "srv:"

    private val TRASH_NAMES = setOf(
        "trash", "deleted items", "deleted messages", "papierkorb", "gelöschte elemente", "gelöschte objekte",
    )
    private val JUNK_NAMES = setOf("junk", "spam", "junk-e-mail", "junk e-mail")
    private val DRAFTS_NAMES = setOf("drafts", "entwürfe", "entwuerfe")

    fun storageKey(path: String): String = STORAGE_PREFIX + path

    /** Server-Pfad aus dem Speicherschlüssel, `null` wenn das Präfix fehlt. */
    fun pathFromStorageKey(key: String): String? =
        if (key.startsWith(STORAGE_PREFIX)) key.removePrefix(STORAGE_PREFIX) else null

    /**
     * Rolle eines Ordners. SPECIAL-USE geht vor Namen. Gesendet und Archiv kommen nur aus
     * SPECIAL-USE oder der Discovery; ein Archiv aus der Discovery zählt nur, wenn die App
     * dorthin schon archiviert hat. Ein bloßer Name "Archiv" bleibt ein normaler Ordner.
     */
    fun roleOf(
        info: ServerFolderInfo,
        sentPath: String?,
        archivePath: String?,
        appHasArchived: Boolean,
    ): MailFolderRole {
        val attrs = info.attributes
        if (info.path.equals("INBOX", ignoreCase = true)) return MailFolderRole.INBOX
        if ("\\sent" in attrs || info.path == sentPath) return MailFolderRole.SENT
        if ("\\archive" in attrs || (appHasArchived && info.path == archivePath)) return MailFolderRole.ARCHIVE
        if ("\\trash" in attrs) return MailFolderRole.TRASH
        if ("\\junk" in attrs) return MailFolderRole.JUNK
        if ("\\drafts" in attrs) return MailFolderRole.DRAFTS
        val last = lastSegment(info.path).lowercase()
        return when (last) {
            in TRASH_NAMES -> MailFolderRole.TRASH
            in JUNK_NAMES -> MailFolderRole.JUNK
            in DRAFTS_NAMES -> MailFolderRole.DRAFTS
            else -> MailFolderRole.NORMAL
        }
    }

    /**
     * Standardwerte je Rolle. INBOX, Gesendet und Archiv laufen über ihre eigenen logischen
     * Ordner und werden nicht als `srv:`-Ordner synchronisiert.
     */
    fun defaultsFor(role: MailFolderRole): FolderDefaults = when (role) {
        MailFolderRole.NORMAL -> FolderDefaults(synced = true, notify = true, showInInbox = false)
        MailFolderRole.TRASH, MailFolderRole.JUNK, MailFolderRole.DRAFTS,
        MailFolderRole.INBOX, MailFolderRole.SENT, MailFolderRole.ARCHIVE,
        -> FolderDefaults(synced = false, notify = false, showInInbox = false)
    }

    /**
     * Baum in Vorordnung: Eltern vor Kindern, Geschwister nach Anzeigename ohne Rücksicht
     * auf Groß- und Kleinschreibung. Fehlt ein Elternordner in der Liste, steht das Kind
     * auf oberster Ebene (Tiefe 0), behält aber seinen [FolderNode.parentPath].
     */
    fun tree(folders: List<ServerFolderInfo>): List<FolderNode> {
        val byPath = folders.associateBy { it.path }
        val nodes = folders.map { f ->
            val d = f.delimiter
            val cut = if (d == null) -1 else f.path.lastIndexOf(d)
            val parent = if (cut > 0) f.path.substring(0, cut) else null
            val name = if (cut >= 0) f.path.substring(cut + 1) else f.path
            FolderNode(f, name, parent, 0)
        }
        val children = nodes.groupBy { n -> n.parentPath?.takeIf { it in byPath } }
        val result = mutableListOf<FolderNode>()
        fun walk(parent: String?, depth: Int) {
            children[parent].orEmpty()
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
                .forEach { n ->
                    result += n.copy(depth = depth)
                    walk(n.info.path, depth + 1)
                }
        }
        walk(null, 0)
        return result
    }

    /** RESET bei anderer UIDVALIDITY, SKIP nur wenn alle vier Werte gleich sind, sonst FETCH. */
    fun decide(previous: FolderStatusSnapshot?, current: FolderStatusSnapshot): FolderSyncDecision = when {
        previous == null -> FolderSyncDecision.FETCH
        previous.uidValidity != current.uidValidity -> FolderSyncDecision.RESET
        previous == current -> FolderSyncDecision.SKIP
        else -> FolderSyncDecision.FETCH
    }

    /** Pfade für einen Sync: Ordner mit Mitteilungen zuerst, dann nach Pfad, höchstens [limit]. */
    fun syncOrder(candidates: List<Pair<String, Boolean>>, limit: Int = 40): List<String> =
        candidates
            .sortedWith(compareBy<Pair<String, Boolean>> { !it.second }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.first })
            .take(limit)
            .map { it.first }

    /**
     * Gesendet-Ordner aus einer schon geholten Liste, nach denselben Regeln wie
     * `ImapClient.discoverSentFolder`: SPECIAL-USE `\Sent`, sonst Name in fester Reihenfolge.
     * `null`, wenn keiner passt.
     */
    fun sentPathIn(folders: List<ServerFolderInfo>): String? =
        pathIn(folders, "\\sent", listOf("Sent", "Gesendet", "INBOX.Sent", "Sent Items"))

    /** Archiv-Ordner aus einer schon geholten Liste, Regeln wie `ImapClient.discoverArchiveFolder`. */
    fun archivePathIn(folders: List<ServerFolderInfo>): String? =
        pathIn(folders, "\\archive", listOf("Archive", "Archiv", "INBOX.Archive", "INBOX.Archiv"))

    private fun pathIn(folders: List<ServerFolderInfo>, attribute: String, names: List<String>): String? =
        folders.firstOrNull { attribute in it.attributes }?.path
            ?: names.firstNotNullOfOrNull { name -> folders.firstOrNull { it.path.equals(name, ignoreCase = true) }?.path }

    /** Letzter Pfadteil, getrennt durch `/` oder `.`. */
    fun lastSegment(path: String): String =
        path.substring(path.indexOfLast { it == '/' || it == '.' } + 1)
}
