package de.transio.hiuni.feature.email.data

import de.transio.hiuni.core.notifications.NotificationActionPlanner
import de.transio.hiuni.core.notifications.NotificationActionSpec
import java.time.Instant

/** Was die Mitteilung über eine neue Mail wissen muss (Ausschnitt aus [EmailEntity]). */
data class MailNotice(
    val uid: Long,
    val fromName: String?,
    val fromAddress: String,
    val subject: String,
    val receivedAt: Instant
)

/** Eine zu zeigende Mitteilung für genau eine Mail. */
data class MailPost(
    val uid: Long,
    val systemId: Int,
    val title: String,
    val body: String,
    val refKey: String,
    val actions: List<NotificationActionSpec>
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

    const val REF_PREFIX = "email_uid:"

    /** Texte der Meldung bei aktiver Mail-Sperre. */
    const val LOCKED_TITLE = "Neue E-Mail"
    const val LOCKED_BODY = "Entsperren, um sie zu lesen."

    fun systemIdFor(uid: Long): Int = ID_BASE - Math.floorMod(uid, ID_SPAN).toInt()

    fun isMailId(id: Int): Boolean = id <= ID_BASE && id > ID_BASE - ID_SPAN

    fun refKeyFor(uid: Long): String = "$REF_PREFIX$uid"

    fun uidFromRefKey(refKey: String?): Long? =
        refKey?.takeIf { it.startsWith(REF_PREFIX) }?.removePrefix(REF_PREFIX)?.toLongOrNull()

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
                MailPost(
                    uid = mail.uid,
                    systemId = systemIdFor(mail.uid),
                    // Mit Mail-Sperre verrät die Meldung standardmäßig nichts über die
                    // Mail: sie steht auf dem Sperrbildschirm und im Push-Center, beides
                    // ohne Sperre. Wer den Inhalt sehen will, schaltet ihn frei.
                    title = if (hideContent) {
                        LOCKED_TITLE
                    } else {
                        mail.fromName?.takeIf { it.isNotBlank() } ?: mail.fromAddress
                    },
                    body = if (hideContent) {
                        LOCKED_BODY
                    } else {
                        mail.subject.takeIf { it.isNotBlank() } ?: "(kein Betreff)"
                    },
                    refKey = refKeyFor(mail.uid),
                    actions = NotificationActionPlanner.mailActions(listOf(mail.uid), mailLockEnabled)
                )
            }
    }

    /**
     * Welche der gerade angezeigten Mitteilungen ([activeIds], alle IDs der App) weg
     * müssen: Mail-Meldungen, deren UID nicht mehr in [keepUids] steht (gelesen,
     * archiviert, gelöscht, vom Server verschwunden), und die Zusammenfassung, sobald
     * keine Mail-Meldung mehr übrig bleibt. Fremde IDs bleiben unberührt.
     */
    fun idsToCancel(activeIds: Set<Int>, keepUids: Set<Long>): Set<Int> {
        val keepIds = keepUids.mapTo(HashSet()) { systemIdFor(it) }
        val mailIds = activeIds.filter { isMailId(it) }
        val cancel = mailIds.filterTo(HashSet()) { it !in keepIds }
        val remaining = mailIds.size - cancel.size
        if (remaining == 0 && SUMMARY_ID in activeIds) cancel += SUMMARY_ID
        return cancel
    }
}
