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

    // ---- Server-Ordner ----

    private fun folderNotice(uid: Long, folder: String = "srv:Uni/SE", label: String? = "SE", minute: Long = uid) =
        notice(uid, minute = minute).copy(folder = folder, folderLabel = label)

    @Test
    fun ordner_schluessel_mit_doppelpunkt_im_pfad_ist_umkehrbar() {
        val key = MailNotificationPlanner.refKeyFor("srv:INBOX/Uni: SE", 42L)
        assertEquals("email_msg:srv:INBOX/Uni: SE:42", key)
        assertEquals(FolderUid("srv:INBOX/Uni: SE", 42L), MailNotificationPlanner.keyFromRefKey(key))
        // Umlaute und Leerzeichen überstehen die Rundreise.
        val umlaut = MailNotificationPlanner.refKeyFor("srv:Prüfungsamt/Übungen 2026", 7L)
        assertEquals(FolderUid("srv:Prüfungsamt/Übungen 2026", 7L), MailNotificationPlanner.keyFromRefKey(umlaut))
        assertNull(MailNotificationPlanner.keyFromRefKey("email_msg:srv:Uni:abc"))
        assertNull(MailNotificationPlanner.keyFromRefKey("email_msg:42"))
        assertNull(MailNotificationPlanner.keyFromRefKey("email_inbox_sync"))
        assertNull(MailNotificationPlanner.keyFromRefKey(null))
    }

    @Test
    fun inbox_ids_und_schluessel_bleiben_wie_bisher() {
        for (uid in listOf(0L, 1L, 99L, 4711L, 149_999_999L, Long.MAX_VALUE)) {
            assertEquals(MailNotificationPlanner.systemIdFor(uid), MailNotificationPlanner.systemIdFor(EmailEntity.FOLDER_INBOX, uid))
            assertEquals("email_uid:$uid", MailNotificationPlanner.refKeyFor(EmailEntity.FOLDER_INBOX, uid))
            assertEquals(FolderUid(EmailEntity.FOLDER_INBOX, uid), MailNotificationPlanner.keyFromRefKey("email_uid:$uid"))
        }
        val post = MailNotificationPlanner.posts(listOf(notice(3)), mailLockEnabled = false).single()
        assertEquals(EmailEntity.FOLDER_INBOX, post.folder)
        assertEquals("email_uid:3", post.refKey)
        assertEquals("Prüfungsamt", post.title)
    }

    @Test
    fun ordner_ids_kollidieren_nicht_mit_inbox_ids_und_zusammenfassung() {
        val folders = listOf("srv:Uni/SE", "srv:INBOX/Uni: SE", "srv:Prüfungsamt", "srv:a", "srv:Newsletter")
        val uids = (0L..2_000L) + listOf(149_999_999L, 150_000_000L, Long.MAX_VALUE)
        val inboxIds = uids.mapTo(HashSet()) { MailNotificationPlanner.systemIdFor(it) }
        for (folder in folders) {
            for (uid in uids) {
                val id = MailNotificationPlanner.systemIdFor(folder, uid)
                assertFalse("$folder/$uid kollidiert mit Posteingang", id in inboxIds)
                assertNotEquals(MailNotificationPlanner.SUMMARY_ID, id)
                assertTrue(MailNotificationPlanner.isMailId(id))
                // Unterhalb von Bib/Vorlesung, oberhalb der Aufgaben (ab -1_000_000_001).
                assertTrue(id in -999_999_999..-800_000_000)
            }
        }
        assertEquals(MailNotificationPlanner.systemIdFor("srv:Uni/SE", 5L), MailNotificationPlanner.systemIdFor("srv:Uni/SE", 5L))
        assertNotEquals(MailNotificationPlanner.systemIdFor("srv:Uni/SE", 5L), MailNotificationPlanner.systemIdFor("srv:Uni/SE", 6L))
    }

    @Test
    fun ordner_titel_nennt_ordner() {
        val post = MailNotificationPlanner.posts(listOf(folderNotice(5)), mailLockEnabled = false).single()
        assertEquals("SE · Prüfungsamt", post.title)
        assertEquals("Betreff 5", post.body)
        assertEquals("srv:Uni/SE", post.folder)
        assertEquals("email_msg:srv:Uni/SE:5", post.refKey)
        assertEquals(MailNotificationPlanner.systemIdFor("srv:Uni/SE", 5L), post.systemId)

        val locked = MailNotificationPlanner.posts(listOf(folderNotice(5)), mailLockEnabled = true).single()
        assertEquals(MailNotificationPlanner.LOCKED_TITLE, locked.title)
        assertEquals(MailNotificationPlanner.LOCKED_BODY, locked.body)
    }

    @Test
    fun ordner_mail_hat_nur_als_gelesen() {
        val post = MailNotificationPlanner.posts(listOf(folderNotice(5)), mailLockEnabled = false).single()
        assertEquals(listOf(NotificationActionSpec.MarkMailsRead(listOf(5L), "srv:Uni/SE")), post.actions)
        assertTrue(MailNotificationPlanner.posts(listOf(folderNotice(5)), mailLockEnabled = true).single().actions.isEmpty())
    }

    @Test
    fun hoechstens_acht_ueber_posteingang_und_ordner() {
        val mixed = (1L..6L).map { notice(it) } + (101L..106L).map { folderNotice(it, minute = it - 100 + 6) }
        val posts = MailNotificationPlanner.posts(mixed, mailLockEnabled = false)
        assertEquals(MailNotificationPlanner.MAX_INDIVIDUAL, posts.size)
        assertEquals(listOf(106L, 105L, 104L, 103L, 102L, 101L, 6L, 5L), posts.map { it.uid })
    }

    @Test
    fun idsToCancel_ueber_ordner() {
        val inbox1 = MailNotificationPlanner.systemIdFor(1L)
        val folderKeep = MailNotificationPlanner.systemIdFor("srv:Uni/SE", 1L)
        val folderGone = MailNotificationPlanner.systemIdFor("srv:Uni/SE", 2L)
        val active = setOf(inbox1, folderKeep, folderGone, MailNotificationPlanner.SUMMARY_ID, 4711)
        val cancel = MailNotificationPlanner.idsToCancel(active, keep = setOf(FolderUid("srv:Uni/SE", 1L)))
        assertEquals(setOf(inbox1, folderGone), cancel)

        val all = MailNotificationPlanner.idsToCancel(setOf(folderGone, MailNotificationPlanner.SUMMARY_ID), keep = emptySet<FolderUid>())
        assertEquals(setOf(folderGone, MailNotificationPlanner.SUMMARY_ID), all)
    }
}
