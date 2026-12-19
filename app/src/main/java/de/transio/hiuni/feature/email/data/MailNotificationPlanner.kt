package de.transio.hiuni.feature.email.data

import de.transio.hiuni.core.notifications.NotificationActionPlanner
import de.transio.hiuni.core.notifications.NotificationActionSpec
import java.time.Instant

/**
 * Was die Mitteilung über eine neue Mail wissen muss (Ausschnitt aus [EmailEntity]).
 * [folder] ist der Speicher-Ordner (`INBOX` oder `srv:<Pfad>`), [folderLabel] der
 * angezeigte Ordnername für den Titel (nur bei Server-Ordnern).
 */
data class MailNotice(
    val uid: Long,
    val fromName: String?,
    val fromAddress: String,
    val subject: String,
    val receivedAt: Instant,
    val folder: String = EmailEntity.FOLDER_INBOX,
    val folderLabel: String? = null
)

/** Eine zu zeigende Mitteilung für genau eine Mail. */
data class MailPost(
    val uid: Long,
    val systemId: Int,
    val title: String,
    val body: String,
    val refKey: String,
    val actions: List<NotificationActionSpec>,
    val folder: String
)

/**
 * Reine Entscheidungslogik der „Neue E-Mail"-Mitteilungen: je Mail eine eigene
 * Mitteilung mit stabiler ID aus der IMAP-UID, gebündelt unter einer Zusammenfassung.
 *
 * Stabile ID heißt: dieselbe Mail landet nach erneutem Sync oder App-Neustart unter
 * derselben ID und ersetzt sich höchstens selbst, und das Aufräumen findet sie wieder.
 */
object MailNotificationPlanner {

    /**
     * ID der Gruppen-Zusammenfassung. Die alte Sammel-Mitteilung lag ebenfalls auf
     * `-2`, eine nach dem Update noch stehende alte Meldung wird damit beim ersten
     * Aufräumen mit entfernt.
     */
    const val SUMMARY_ID = -2

    /** Gruppenschlüssel, unter dem Android die Einzelmeldungen bündelt. */
    const val GROUP_KEY = "de.transio.hiuni.mail.new"

    /** Obergrenze je Sync, damit ein Schwall nach langer Offline-Zeit nicht flutet. */
    const val MAX_INDIVIDUAL = 8

    /**
     * Bib endet bei -768 Mio., Aufgaben beginnen bei -1 Mrd., Noten/Kurse liegen
     * oberhalb von -470 Mio. Der Bereich überschneidet sich mit den IDs der
     * Laufende-Vorlesung-Mitteilung (`LiveLecturePlanner`). Das ist unkritisch, weil
     * jene mit Tag gepostet wird (Mitteilungen kollidieren nicht) und der Tipp-Intent
     * eine eigene Data-URI trägt (`NotificationPresenter.contentIntentData`).
     */
    private const val ID_BASE = -800_000_000
    private const val ID_SPAN = 150_000_000L

    /**
     * Mails aus Server-Ordnern bekommen einen eigenen, direkt anschließenden Bereich
     * `-999_999_999 .. -950_000_000`: Hash aus Ordner und UID, abgebildet auf
     * [FOLDER_ID_SPAN]. Getrennt vom Posteingang, weil dessen Formel den ganzen
     * Bereich darüber belegt; so kann eine Ordner-Mail nie die Meldung einer
     * Posteingangs-Mail (oder die Zusammenfassung, -2) überschreiben. Zwei Ordner-Mails
     * können sich per Hash treffen, das ist selten und ersetzt nur eine Meldung.
     * Aufgaben beginnen erst bei -1_000_000_001.
     */
    private const val FOLDER_ID_BASE = ID_BASE - ID_SPAN.toInt()
    private const val FOLDER_ID_SPAN = 50_000_000L

    /** Push-Center-Schlüssel einer Posteingangs-Mail: `email_uid:<uid>`. */
    const val REF_PREFIX = "email_uid:"

    /** Push-Center-Schlüssel einer Ordner-Mail: `email_msg:<folder>:<uid>`. */
    const val MSG_PREFIX = "email_msg:"

    /** Texte der Meldung bei aktiver Mail-Sperre. */
    const val LOCKED_TITLE = "Neue E-Mail"
    const val LOCKED_BODY = "Entsperren, um sie zu lesen."

    fun systemIdFor(uid: Long): Int = ID_BASE - Math.floorMod(uid, ID_SPAN).toInt()

    /** Posteingang wie bisher über [systemIdFor], Ordner-Mails im eigenen Bereich (siehe [FOLDER_ID_BASE]). */
    fun systemIdFor(folder: String, uid: Long): Int =
        if (folder == EmailEntity.FOLDER_INBOX) {
            systemIdFor(uid)
        } else {
            FOLDER_ID_BASE - Math.floorMod(folder.hashCode().toLong() * 31 + uid, FOLDER_ID_SPAN).toInt()
        }

    fun isMailId(id: Int): Boolean = id <= ID_BASE && id > FOLDER_ID_BASE - FOLDER_ID_SPAN

    fun refKeyFor(uid: Long): String = "$REF_PREFIX$uid"

    fun refKeyFor(folder: String, uid: Long): String =
        if (folder == EmailEntity.FOLDER_INBOX) refKeyFor(uid) else "$MSG_PREFIX$folder:$uid"

    fun uidFromRefKey(refKey: String?): Long? =
        refKey?.takeIf { it.startsWith(REF_PREFIX) }?.removePrefix(REF_PREFIX)?.toLongOrNull()

    /**
     * Ordner und UID aus einem Push-Center-Schlüssel, beide Formate. Bei `email_msg:`
     * steht die UID hinter dem letzten `:`, denn Ordnerpfade dürfen selbst `:`
     * enthalten, die UID nie. `null` für fremde oder kaputte Schlüssel.
     */
    fun keyFromRefKey(refKey: String?): FolderUid? {
        if (refKey == null) return null
        uidFromRefKey(refKey)?.let { return FolderUid(EmailEntity.FOLDER_INBOX, it) }
        if (!refKey.startsWith(MSG_PREFIX)) return null
        val rest = refKey.removePrefix(MSG_PREFIX)
        val cut = rest.lastIndexOf(':')
        if (cut <= 0) return null
        val uid = rest.substring(cut + 1).toLongOrNull() ?: return null
        return FolderUid(rest.substring(0, cut), uid)
    }

    /**
     * Mitteilungen für die beim Sync neu eingetroffenen, ungelesenen Mails, die
     * neuesten zuerst, höchstens [MAX_INDIVIDUAL]. Aktionen wie bisher nur ohne
     * Mail-Sperre (siehe [NotificationActionPlanner.mailActions]). Absender und
     * Betreff verbirgt die Sperre nur, solange [showContentWhenLocked] aus ist.
     */
    fun posts(
        freshUnread: List<MailNotice>,
        mailLockEnabled: Boolean,
        showContentWhenLocked: Boolean = false
    ): List<MailPost> {
        val hideContent = mailLockEnabled && !showContentWhenLocked
        return freshUnread
            .sortedWith(compareByDescending<MailNotice> { it.receivedAt }.thenByDescending { it.uid })
            .take(MAX_INDIVIDUAL)
            .map { mail ->
                val sender = mail.fromName?.takeIf { it.isNotBlank() } ?: mail.fromAddress
                val label = mail.folderLabel?.takeIf { it.isNotBlank() && mail.folder != EmailEntity.FOLDER_INBOX }
                MailPost(
                    uid = mail.uid,
                    systemId = systemIdFor(mail.folder, mail.uid),
                    // Mit Mail-Sperre verrät die Meldung standardmäßig nichts über die
                    // Mail: sie steht auf dem Sperrbildschirm und im Push-Center, beides
                    // ohne Sperre. Wer den Inhalt sehen will, schaltet ihn frei.
                    // Ordner-Mails nennen ihren Ordner vor dem Absender.
                    title = when {
                        hideContent -> LOCKED_TITLE
                        label != null -> "$label · $sender"
                        else -> sender
                    },
                    body = if (hideContent) {
                        LOCKED_BODY
                    } else {
                        mail.subject.takeIf { it.isNotBlank() } ?: "(kein Betreff)"
                    },
                    refKey = refKeyFor(mail.folder, mail.uid),
                    actions = NotificationActionPlanner.mailActions(listOf(mail.uid), mailLockEnabled, mail.folder),
                    folder = mail.folder
                )
            }
    }

    /**
     * Welche der gerade angezeigten Mitteilungen ([activeIds], alle IDs der App) weg
     * müssen: Mail-Meldungen, deren UID nicht mehr in [keepUids] steht (gelesen,
     * archiviert, gelöscht, vom Server verschwunden), und die Zusammenfassung, sobald
     * keine Mail-Meldung mehr übrig bleibt. Fremde IDs bleiben unberührt.
     */
    @JvmName("idsToCancelInbox")
    fun idsToCancel(activeIds: Set<Int>, keepUids: Set<Long>): Set<Int> =
        idsToCancel(activeIds, keep = keepUids.mapTo(HashSet()) { FolderUid(EmailEntity.FOLDER_INBOX, it) })

    /** Wie oben, über Posteingang und Server-Ordner: [keep] sind die Mails, deren Meldung bleiben darf. */
    fun idsToCancel(activeIds: Set<Int>, keep: Set<FolderUid>): Set<Int> {
        val keepIds = keep.mapTo(HashSet()) { systemIdFor(it.folder, it.uid) }
        val mailIds = activeIds.filter { isMailId(it) }
        val cancel = mailIds.filterTo(HashSet()) { it !in keepIds }
        val remaining = mailIds.size - cancel.size
        if (remaining == 0 && SUMMARY_ID in activeIds) cancel += SUMMARY_ID
        return cancel
    }
}
