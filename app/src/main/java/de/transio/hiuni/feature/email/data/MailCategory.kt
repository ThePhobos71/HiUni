package de.transio.hiuni.feature.email.data

/**
 * Grobe Sortierung des Posteingangs. Bewusst regelbasiert über den Absender statt
 * über ein Modell: Uni-Mails kommen von wenigen, gut erkennbaren Adressen, und
 * Regeln sind nachvollziehbar, offline und kosten keine App-Größe.
 */
enum class MailCategory(val label: String) {
    /** Von Menschen an dich (Lehrende, Kommiliton:innen, Ämter mit persönlicher Adresse). */
    PERSONAL("Persönlich"),

    /** Verteiler-Mails an alle (z. B. `rundmail@uni-hildesheim.de`, Newsletter). */
    RUNDMAIL("Rundmails"),

    /** Automatische Mails von Systemen (Learnweb, LSF, noreply-Absender). */
    SYSTEM("Systeme");
}

object MailCategorizer {

    /** Lokale Teile (vor dem @), die auf einen Verteiler hindeuten. */
    private val RUNDMAIL_MARKERS = listOf("rundmail", "rundschreiben", "newsletter", "info-list", "announce")

    /** Lokale Teile automatischer Absender. */
    private val SYSTEM_LOCAL_MARKERS = listOf(
        "noreply", "no-reply", "no_reply", "donotreply", "do-not-reply", "do_not_reply",
        "mailer-daemon", "postmaster", "notification", "notifications", "benachrichtigung",
        "automailer", "bounce", "system"
    )

    /** Domains bzw. Subdomains von Uni-Systemen, die nur automatisch schreiben. */
    private val SYSTEM_DOMAIN_MARKERS = listOf("learnweb", "lsf", "moodle", "ilias", "stud.ip", "studip")

    fun categorize(fromAddress: String): MailCategory {
        val address = fromAddress.trim().lowercase()
        val local = address.substringBefore('@')
        val domain = address.substringAfter('@', missingDelimiterValue = "")
        return when {
            RUNDMAIL_MARKERS.any { it in local } -> MailCategory.RUNDMAIL
            SYSTEM_LOCAL_MARKERS.any { it in local } -> MailCategory.SYSTEM
            SYSTEM_DOMAIN_MARKERS.any { it in domain || local == it } -> MailCategory.SYSTEM
            else -> MailCategory.PERSONAL
        }
    }

    fun categorize(email: EmailEntity): MailCategory = categorize(email.fromAddress)
}
