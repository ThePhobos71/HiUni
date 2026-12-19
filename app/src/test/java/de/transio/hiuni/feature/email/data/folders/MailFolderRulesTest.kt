package de.transio.hiuni.feature.email.data.folders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MailFolderRulesTest {

    private fun info(name: String, attrs: Set<String> = emptySet()) =
        ServerFolderInfo(name, '/', attrs, true)

    private fun role(name: String, attrs: Set<String> = emptySet()) =
        MailFolderRules.roleOf(info(name, attrs), sentPath = null, archivePath = null, appHasArchived = false)

    @Test fun speicherschluessel_ist_umkehrbar() {
        val p = "INBOX/Prüfungsamt 2026: Sommer"
        assertEquals("srv:$p", MailFolderRules.storageKey(p))
        assertEquals(p, MailFolderRules.pathFromStorageKey("srv:$p"))
        assertNull(MailFolderRules.pathFromStorageKey("INBOX"))
    }

    @Test fun rolle_aus_special_use() {
        assertEquals(MailFolderRole.TRASH, role("Papierkorb", setOf("\\trash")))
        assertEquals(MailFolderRole.JUNK, role("Spam", setOf("\\junk")))
        assertEquals(MailFolderRole.DRAFTS, role("Entwürfe", setOf("\\drafts")))
        assertEquals(MailFolderRole.ARCHIVE, role("Ablage", setOf("\\archive")))
    }

    @Test fun rolle_aus_namen_ohne_attribute() {
        assertEquals(MailFolderRole.TRASH, role("Trash")); assertEquals(MailFolderRole.TRASH, role("INBOX.Papierkorb"))
        assertEquals(MailFolderRole.JUNK, role("Junk")); assertEquals(MailFolderRole.JUNK, role("Spam"))
        assertEquals(MailFolderRole.DRAFTS, role("Drafts")); assertEquals(MailFolderRole.DRAFTS, role("Entwürfe"))
        assertEquals(MailFolderRole.INBOX, role("INBOX")); assertEquals(MailFolderRole.NORMAL, role("INBOX/SE-Projekt"))
    }

    @Test fun rolle_gesendet_und_archiv_aus_discovery() {
        assertEquals(MailFolderRole.SENT, MailFolderRules.roleOf(info("Gesendet"), sentPath = "Gesendet", archivePath = null, appHasArchived = false))
        assertEquals(MailFolderRole.ARCHIVE, MailFolderRules.roleOf(info("Archiv"), sentPath = null, archivePath = "Archiv", appHasArchived = true))
    }

    @Test fun rolle_archiv_name_allein_ist_normal() {
        assertEquals(MailFolderRole.NORMAL, MailFolderRules.roleOf(info("Archiv"), sentPath = null, archivePath = "Archiv", appHasArchived = false))
        assertEquals(MailFolderRole.NORMAL, MailFolderRules.roleOf(info("INBOX/Archive"), sentPath = null, archivePath = null, appHasArchived = true))
    }

    @Test fun standardwerte() {
        assertEquals(FolderDefaults(synced = true, notify = true, showInInbox = false), MailFolderRules.defaultsFor(MailFolderRole.NORMAL))
        listOf(MailFolderRole.TRASH, MailFolderRole.JUNK, MailFolderRole.DRAFTS).forEach {
            assertEquals(FolderDefaults(false, false, false), MailFolderRules.defaultsFor(it))
        }
    }

    @Test fun baum_mit_trennzeichen_und_noselect() {
        val nodes = MailFolderRules.tree(listOf(
            ServerFolderInfo("Uni/SE", '/', emptySet(), true),
            ServerFolderInfo("Uni", '/', setOf("\\noselect"), false),
            ServerFolderInfo("Privat", '/', emptySet(), true),
            ServerFolderInfo("Uni/Prüfungsamt", '/', emptySet(), true)))
        assertEquals(listOf("Privat", "Uni", "Uni/Prüfungsamt", "Uni/SE"), nodes.map { it.info.path })
        assertEquals(listOf(0, 0, 1, 1), nodes.map { it.depth })
        assertEquals("SE", nodes.last().displayName); assertEquals("Uni", nodes.last().parentPath)
    }

    @Test fun entscheidung_aus_status() {
        val s = FolderStatusSnapshot(uidValidity = 7, uidNext = 100, messageCount = 40, unreadCount = 2)
        assertEquals(FolderSyncDecision.FETCH, MailFolderRules.decide(null, s))
        assertEquals(FolderSyncDecision.SKIP, MailFolderRules.decide(s, s))
        assertEquals(FolderSyncDecision.FETCH, MailFolderRules.decide(s, s.copy(uidNext = 101, messageCount = 41)))
        assertEquals(FolderSyncDecision.FETCH, MailFolderRules.decide(s, s.copy(messageCount = 39)))
        assertEquals(FolderSyncDecision.FETCH, MailFolderRules.decide(s, s.copy(unreadCount = 1)))
        assertEquals(FolderSyncDecision.RESET, MailFolderRules.decide(s, s.copy(uidValidity = 8)))
    }

    @Test fun reihenfolge_und_obergrenze() {
        val c = (1..45).map { "F%02d".format(it) to (it % 2 == 0) }
        val order = MailFolderRules.syncOrder(c)
        assertEquals(40, order.size)
        assertTrue(order.take(22).all { it.removePrefix("F").toInt() % 2 == 0 })
    }

    @Test
    fun sentPathIn_attribut_vor_namen_sonst_name_sonst_null() {
        assertEquals("Mein Ausgang", MailFolderRules.sentPathIn(listOf(info("Sent"), info("Mein Ausgang", setOf("\\sent")))))
        assertEquals("Gesendet", MailFolderRules.sentPathIn(listOf(info("INBOX"), info("Gesendet"))))
        assertEquals(null, MailFolderRules.sentPathIn(listOf(info("INBOX"))))
    }

    @Test
    fun archivePathIn_findet_archiv_per_name() {
        assertEquals("Archiv", MailFolderRules.archivePathIn(listOf(info("INBOX"), info("Archiv"))))
        assertEquals(null, MailFolderRules.archivePathIn(listOf(info("INBOX"))))
    }
}
