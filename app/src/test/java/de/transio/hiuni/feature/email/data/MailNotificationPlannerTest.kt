package de.transio.hiuni.feature.email.data

import de.transio.hiuni.core.notifications.NotificationActionSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MailNotificationPlannerTest {

    private fun notice(uid: Long, from: String? = "Prüfungsamt", subject: String = "Betreff $uid", minute: Long = uid) =
        MailNotice(
            uid = uid,
            fromName = from,
            fromAddress = "pa@uni-hildesheim.de",
            subject = subject,
            receivedAt = Instant.parse("2026-12-07T10:00:00Z").plusSeconds(minute * 60)
        )

    @Test
    fun `ID je UID ist stabil und liegt im freien Mail-Bereich`() {
        val a = MailNotificationPlanner.systemIdFor(4711L)
        assertEquals(a, MailNotificationPlanner.systemIdFor(4711L))
        assertNotEquals(a, MailNotificationPlanner.systemIdFor(4712L))
        assertTrue(MailNotificationPlanner.isMailId(a))
        // Bib endet bei -768 Mio., Aufgaben beginnen bei -1 Mrd.
        assertTrue(a in -950_000_000..-800_000_000)
        assertTrue(MailNotificationPlanner.isMailId(MailNotificationPlanner.systemIdFor(Long.MAX_VALUE)))
        assertFalse(MailNotificationPlanner.isMailId(MailNotificationPlanner.SUMMARY_ID))
        assertFalse(MailNotificationPlanner.isMailId(-500_000_000))
    }

    @Test
    fun `Push-Center-Schluessel traegt die UID hin und zurueck`() {
        assertEquals("email_uid:99", MailNotificationPlanner.refKeyFor(99L))
        assertEquals(99L, MailNotificationPlanner.uidFromRefKey("email_uid:99"))
        assertNull(MailNotificationPlanner.uidFromRefKey("email_inbox_sync"))
        assertNull(MailNotificationPlanner.uidFromRefKey(null))
        assertNull(MailNotificationPlanner.uidFromRefKey("email_uid:abc"))
    }

    @Test
    fun `eine Meldung je Mail mit Absender als Titel und Betreff als Text`() {
        val posts = MailNotificationPlanner.posts(listOf(notice(2), notice(3, from = null, subject = "")), mailLockEnabled = false)
        assertEquals(listOf(3L, 2L), posts.map { it.uid })
        val first = posts.first()
        assertEquals("pa@uni-hildesheim.de", first.title)
        assertEquals("(kein Betreff)", first.body)
        assertEquals(MailNotificationPlanner.systemIdFor(3L), first.systemId)
        assertEquals("email_uid:3", first.refKey)
        assertEquals("Prüfungsamt", posts[1].title)
        assertEquals("Betreff 2", posts[1].body)
    }

    @Test
    fun `ohne Mail-Sperre Als gelesen und Archivieren fuer genau diese Mail`() {
        val post = MailNotificationPlanner.posts(listOf(notice(5)), mailLockEnabled = false).single()
        assertEquals(
            listOf(NotificationActionSpec.MarkMailsRead(listOf(5L)), NotificationActionSpec.ArchiveMail(5L)),
            post.actions
        )
    }

    @Test
    fun `mit Mail-Sperre verraet die Meldung weder Absender noch Betreff`() {
        val post = MailNotificationPlanner.posts(listOf(notice(7, from = "Prüfungsamt", subject = "Ihre Note")), mailLockEnabled = true).single()
        assertEquals("Neue E-Mail", post.title)
        assertFalse(post.body.contains("Note"))
        assertFalse(post.title.contains("Prüfungsamt"))
        assertFalse(post.body.contains("Prüfungsamt"))
        // Der Sprung zur Mail bleibt erhalten, geöffnet wird erst nach dem Entsperren.
        assertEquals(7L, post.uid)
    }

    @Test
    fun `mit Mail-Sperre und freigegebenem Inhalt Absender und Betreff, aber keine Aktionen`() {
        val post = MailNotificationPlanner.posts(listOf(notice(1)), mailLockEnabled = true, showContentWhenLocked = true).single()
        assertEquals("Prüfungsamt", post.title)
        assertEquals("Betreff 1", post.body)
        assertTrue(post.actions.isEmpty())
    }

    @Test
    fun `mit Mail-Sperre keine Aktionen`() {
        val post = MailNotificationPlanner.posts(listOf(notice(5)), mailLockEnabled = true).single()
        assertTrue(post.actions.isEmpty())
    }

    @Test
    fun `hoechstens acht Einzelmeldungen, die neuesten zuerst`() {
        val posts = MailNotificationPlanner.posts((1L..12L).map { notice(it) }, mailLockEnabled = true)
        assertEquals(MailNotificationPlanner.MAX_INDIVIDUAL, posts.size)
        assertEquals((12L downTo 5L).toList(), posts.map { it.uid })
    }

    @Test
    fun `Aufraeumen entfernt Meldungen gelesener Mails und laesst fremde IDs in Ruhe`() {
        val id1 = MailNotificationPlanner.systemIdFor(1L)
        val id2 = MailNotificationPlanner.systemIdFor(2L)
        val active = setOf(id1, id2, MailNotificationPlanner.SUMMARY_ID, -500_000_123, 42)
        val cancel = MailNotificationPlanner.idsToCancel(active, keepUids = setOf(2L))
        assertEquals(setOf(id1), cancel)
    }

    @Test
    fun `ohne verbleibende Einzelmeldung faellt auch die Zusammenfassung weg`() {
        val id1 = MailNotificationPlanner.systemIdFor(1L)
        val cancel = MailNotificationPlanner.idsToCancel(setOf(id1, MailNotificationPlanner.SUMMARY_ID), keepUids = emptySet())
        assertEquals(setOf(id1, MailNotificationPlanner.SUMMARY_ID), cancel)
    }

    @Test
    fun `alleinstehende Zusammenfassung wird entfernt`() {
        val cancel = MailNotificationPlanner.idsToCancel(setOf(MailNotificationPlanner.SUMMARY_ID), keepUids = setOf(7L))
        assertEquals(setOf(MailNotificationPlanner.SUMMARY_ID), cancel)
    }

    @Test
    fun `nichts aktiv, nichts zu tun`() {
        assertTrue(MailNotificationPlanner.idsToCancel(emptySet(), keepUids = setOf(1L)).isEmpty())
    }
}
