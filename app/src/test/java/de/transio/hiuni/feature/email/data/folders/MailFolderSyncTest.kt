package de.transio.hiuni.feature.email.data.folders

import de.transio.hiuni.core.datastore.SettingsDataStore
import de.transio.hiuni.feature.email.data.EmailDao
import de.transio.hiuni.feature.email.data.EmailEntity
import de.transio.hiuni.feature.email.data.FolderSyncRequest
import de.transio.hiuni.feature.email.data.FolderSyncResult
import de.transio.hiuni.feature.email.data.FolderUid
import de.transio.hiuni.feature.email.data.ImapClient
import de.transio.hiuni.feature.email.data.ImapHeaders
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Abgleich der Server-Ordner: welche Ordner angefragt werden, was eingefügt, verworfen
 * und gemeldet wird. IMAP und DAOs sind gemockt.
 */
class MailFolderSyncTest {

    private val now = 10_000_000L
    private val imap = mockk<ImapClient>()
    private val emailDao = mockk<EmailDao>(relaxed = true)
    private val folderDao = mockk<MailFolderDao>(relaxed = true)
    private val settings = mockk<SettingsDataStore>(relaxed = true)
    private val clock = Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC)

    private val sync = MailFolderSync(imap, emailDao, folderDao, settings, clock)

    init {
        every { settings.mailFoldersInitialized } returns flowOf(true)
        every { settings.mailFolderListFetchedAt } returns flowOf(0L)
        coEvery { emailDao.archivedCount() } returns 0
        coEvery { emailDao.knownUids(any()) } returns emptyList()
    }

    private val status = FolderStatusSnapshot(uidValidity = 1, uidNext = 10, messageCount = 3, unreadCount = 1)

    private fun folder(
        path: String,
        notify: Boolean = true,
        synced: Boolean = true,
        selectable: Boolean = true,
        lastSyncedAt: Long? = 5_000L,
        discoveredAt: Long = 1_000L,
        showInInbox: Boolean = false,
    ) = MailFolderEntity(
        path = path,
        displayName = path.substringAfterLast('/'),
        parentPath = null,
        depth = 0,
        role = MailFolderRole.NORMAL,
        selectable = selectable,
        synced = synced,
        notify = notify,
        showInInbox = showInInbox,
        uidValidity = if (lastSyncedAt != null) status.uidValidity else null,
        uidNext = if (lastSyncedAt != null) status.uidNext else null,
        messageCount = if (lastSyncedAt != null) status.messageCount else null,
        unreadCount = 0,
        lastSyncedAt = lastSyncedAt,
        discoveredAt = discoveredAt,
        sortIndex = 0
    )

    private fun header(uid: Long, read: Boolean = false, receivedAt: Long = 2_000L) = ImapHeaders(
        uid = uid, fromAddress = "a@b.de", fromName = "A", subject = "S$uid", snippet = "",
        receivedAt = Instant.ofEpochMilli(receivedAt), isRead = read, isStarred = false,
        toAddresses = emptyList(), ccAddresses = emptyList(), bccAddresses = emptyList(),
        hasAttachments = false, hasCalendarInvite = false, messageId = null, referencesHeader = null
    )

    private fun fetched(path: String, vararg headers: ImapHeaders, decision: FolderSyncDecision = FolderSyncDecision.FETCH) =
        FolderSyncResult(path, status.copy(uidNext = 20), decision, headers.toList(), null)

    private fun info(path: String, vararg attrs: String, selectable: Boolean = true) =
        ServerFolderInfo(path, '/', attrs.toSet(), selectable)

    @Test
    fun erster_abgleich_nach_update_bleibt_still_und_setzt_merker() = runBlocking {
        every { settings.mailFoldersInitialized } returns flowOf(false)
        coEvery { folderDao.all() } returns listOf(folder("Projekte"))
        coEvery { imap.syncFolders(any(), any()) } returns listOf(fetched("Projekte", header(5)))

        val outcome = sync.sync()

        assertTrue(outcome.newUnread.isEmpty())
        coVerify { emailDao.upsert(match { list -> list.map { it.uid } == listOf(5L) }) }
        coVerify { settings.setMailFoldersInitialized(true) }
    }

    @Test
    fun neue_mail_in_bekanntem_ordner_wird_gemeldet() = runBlocking {
        // Ordner war leer, ist aber schon abgeglichen: die erste Mail wird gemeldet.
        coEvery { folderDao.all() } returns listOf(folder("Projekte"))
        coEvery { imap.syncFolders(any(), any()) } returns listOf(fetched("Projekte", header(12)))

        val outcome = sync.sync()

        assertEquals(listOf(FolderUid("srv:Projekte", 12)), outcome.newUnread.map { FolderUid(it.folder, it.uid) })
        coVerify(exactly = 0) { settings.setMailFoldersInitialized(any()) }
        coVerify { folderDao.updateStatus("Projekte", 1, 20, 3, 1, now) }
    }

    @Test
    fun notify_aus_meldet_nicht() = runBlocking {
        coEvery { folderDao.all() } returns listOf(folder("Projekte", notify = false))
        coEvery { imap.syncFolders(any(), any()) } returns listOf(fetched("Projekte", header(7)))

        val outcome = sync.sync()

        assertTrue(outcome.newUnread.isEmpty())
        coVerify { emailDao.upsert(match { list -> list.map { it.uid } == listOf(7L) }) }
    }

    @Test
    fun neuer_ordner_meldet_nur_mails_nach_discoveredAt() = runBlocking {
        coEvery { folderDao.all() } returns listOf(folder("Regel", lastSyncedAt = null, discoveredAt = 3_000L))
        coEvery { imap.syncFolders(any(), any()) } returns listOf(
            fetched("Regel", header(1, receivedAt = 2_999L), header(2, receivedAt = 3_001L))
        )

        val outcome = sync.sync()

        assertEquals(listOf(2L), outcome.newUnread.map { it.uid })
    }

    @Test
    fun zurueckgerutschte_alte_mail_wird_eingefuegt_aber_nicht_gemeldet() = runBlocking {
        // uidNext vor dem Abgleich ist 10: uid 3 war schon einmal da (z.B. Mail #201, die
        // nach dem Löschen einer neueren wieder ins Fenster rutscht), uid 10 ist wirklich neu.
        coEvery { folderDao.all() } returns listOf(folder("Projekte"))
        coEvery { imap.syncFolders(any(), any()) } returns listOf(fetched("Projekte", header(3), header(10)))

        val outcome = sync.sync()

        assertEquals(listOf(10L), outcome.newUnread.map { it.uid })
        coVerify { emailDao.upsert(match { list -> list.map { it.uid } == listOf(3L, 10L) }) }
    }

    @Test
    fun ohne_gespeichertes_uidNext_entscheidet_die_zeit_seit_letztem_abgleich() = runBlocking {
        // Kein uidNext gespeichert: gemeldet wird nur, was höchstens 10 Minuten vor dem
        // letzten Abgleich (5_000_000) oder danach einging.
        val lastSync = 5_000_000L
        val margin = 10L * 60 * 1000
        coEvery { folderDao.all() } returns listOf(folder("Projekte", lastSyncedAt = lastSync).copy(uidNext = null))
        coEvery { imap.syncFolders(any(), any()) } returns listOf(
            fetched("Projekte", header(1, receivedAt = lastSync - margin - 1), header(2, receivedAt = lastSync - margin))
        )

        val outcome = sync.sync()

        assertEquals(listOf(2L), outcome.newUnread.map { it.uid })
    }

    @Test
    fun uidvalidity_wechsel_laedt_still_neu() = runBlocking {
        coEvery { folderDao.all() } returns listOf(folder("X"))
        coEvery { emailDao.knownUids("srv:X") } returns listOf(1L)
        coEvery { imap.syncFolders(any(), any()) } returns listOf(
            fetched("X", header(1), header(2), decision = FolderSyncDecision.RESET)
        )

        val outcome = sync.sync()

        assertTrue(outcome.newUnread.isEmpty())
        coVerify { emailDao.deleteFolder("srv:X") }
        coVerify { emailDao.upsert(match { list -> list.map { it.uid } == listOf(1L, 2L) }) }
    }

    @Test
    fun verschwundener_ordner_wird_samt_mails_entfernt() = runBlocking {
        coEvery { imap.listFolders(any(), any()) } returns listOf(info("INBOX"), info("A"))
        coEvery { folderDao.all() } returns listOf(folder("A"), folder("Weg"))

        sync.refreshFolderList(force = true)

        coVerify { emailDao.deleteFolder("srv:Weg") }
        coVerify(exactly = 0) { emailDao.deleteFolder("srv:A") }
        coVerify { folderDao.deleteNotIn(listOf("A")) }
        coVerify { settings.setMailFolderListFetchedAt(now) }
    }

    @Test
    fun archiv_name_ohne_attribut_wird_synchronisiert() = runBlocking {
        coEvery { imap.listFolders(any(), any()) } returns listOf(info("INBOX"), info("Archiv"))
        coEvery { emailDao.archivedCount() } returns 0
        coEvery { folderDao.all() } returns emptyList()
        val saved = slot<List<MailFolderEntity>>()
        coEvery { folderDao.upsertAll(capture(saved)) } returns Unit

        sync.refreshFolderList(force = true)

        val archiv = saved.captured.single()
        assertEquals("Archiv", archiv.path)
        assertEquals(MailFolderRole.NORMAL, archiv.role)
        assertTrue(archiv.synced)
        assertEquals(now, archiv.discoveredAt)
    }

    @Test
    fun noselect_ordner_wird_nicht_angefragt() = runBlocking {
        coEvery { folderDao.all() } returns listOf(
            folder("Eltern", selectable = false),
            folder("Eltern/Kind"),
            folder("Papierkorb", synced = false)
        )
        val requests = slot<List<FolderSyncRequest>>()
        coEvery { imap.syncFolders(capture(requests), any()) } returns emptyList()

        sync.sync()

        assertEquals(listOf("Eltern/Kind"), requests.captured.map { it.path })
    }

    @Test
    fun fehler_in_einem_ordner_bricht_andere_nicht_ab() = runBlocking {
        coEvery { folderDao.all() } returns listOf(folder("A"), folder("B"))
        coEvery { imap.syncFolders(any(), any()) } returns listOf(
            FolderSyncResult("A", null, FolderSyncDecision.SKIP, null, RuntimeException("kaputt")),
            fetched("B", header(14))
        )

        val outcome = sync.sync()

        assertEquals(listOf(FolderUid("srv:B", 14)), outcome.newUnread.map { FolderUid(it.folder, it.uid) })
        coVerify(exactly = 0) { folderDao.updateStatus("A", any(), any(), any(), any(), any()) }
        coVerify { folderDao.updateStatus("B", any(), any(), any(), any(), any()) }
    }

    @Test
    fun im_webmail_gelesen_landet_in_serverReadKeys() = runBlocking {
        coEvery { folderDao.all() } returns listOf(folder("A"))
        coEvery { emailDao.knownUids("srv:A") } returns listOf(3L)
        coEvery { imap.syncFolders(any(), any()) } returns listOf(fetched("A", header(3, read = true)))

        val outcome = sync.sync()

        assertEquals(setOf(FolderUid("srv:A", 3)), outcome.serverReadKeys)
        assertTrue(outcome.newUnread.isEmpty())
        // Bekannte Zeilen werden nicht neu eingefügt (lokaler Gelesen-Status gewinnt).
        coVerify(exactly = 0) { emailDao.upsert(match { it.isNotEmpty() }) }
    }

    @Test
    fun bestehende_ordner_behalten_ihre_einstellungen() = runBlocking {
        every { settings.mailFolderListFetchedAt } returns flowOf(4_000L)
        coEvery { imap.listFolders(any(), any()) } returns listOf(info("A"), info("Neu"))
        coEvery { folderDao.all() } returns listOf(folder("A", notify = false, showInInbox = true, discoveredAt = 1_000L))
        val saved = slot<List<MailFolderEntity>>()
        coEvery { folderDao.upsertAll(capture(saved)) } returns Unit

        sync.refreshFolderList(force = true)

        val byPath = saved.captured.associateBy { it.path }
        val a = byPath.getValue("A")
        assertEquals(false, a.notify)
        assertEquals(true, a.showInInbox)
        assertEquals(1_000L, a.discoveredAt)
        assertEquals(5_000L, a.lastSyncedAt)
        // Neuer Ordner: Standardwerte, entdeckt zum Zeitpunkt des vorherigen Listen-Abrufs.
        val neu = byPath.getValue("Neu")
        assertEquals(true, neu.notify)
        assertEquals(4_000L, neu.discoveredAt)
    }

    @Test
    fun ordnerliste_wird_hoechstens_alle_6_stunden_geholt() = runBlocking {
        every { settings.mailFolderListFetchedAt } returns flowOf(now - 60_000L)

        sync.refreshFolderList(force = false)

        coVerify(exactly = 0) { imap.listFolders(any(), any()) }
    }

    @Test
    fun leere_ordnerliste_loescht_nichts() = runBlocking {
        coEvery { imap.listFolders(any(), any()) } returns emptyList()
        coEvery { folderDao.all() } returns listOf(folder("A"))

        sync.refreshFolderList(force = true)

        coVerify(exactly = 0) { folderDao.deleteNotIn(any()) }
        coVerify(exactly = 0) { emailDao.deleteFolder(any()) }
    }

    @Test
    fun loadOnOpen_holt_header_erzwungen_und_meldet_nichts() = runBlocking {
        coEvery { folderDao.all() } returns listOf(folder("Papierkorb", synced = false, lastSyncedAt = null))
        val requests = slot<List<FolderSyncRequest>>()
        coEvery { imap.syncFolders(capture(requests), any()) } returns listOf(fetched("Papierkorb", header(9)))

        sync.loadOnOpen("Papierkorb")

        assertEquals(listOf(FolderSyncRequest("Papierkorb", null, forceFetch = true)), requests.captured)
        coVerify { emailDao.upsert(match { list -> list.single().folder == "srv:Papierkorb" }) }
    }

    @Test
    fun gesendet_und_archiv_ohne_attribut_kommen_aus_der_liste_ohne_extra_abfrage() = runBlocking {
        coEvery { emailDao.archivedCount() } returns 3
        coEvery { imap.listFolders(any(), any()) } returns
            listOf(info("INBOX"), info("Gesendet"), info("Archiv"), info("Projekte"))
        coEvery { folderDao.all() } returns emptyList()
        val saved = slot<List<MailFolderEntity>>()
        coEvery { folderDao.upsertAll(capture(saved)) } returns Unit

        sync.refreshFolderList(force = true)

        assertEquals(listOf("Projekte"), saved.captured.map { it.path })
        // Keine eigenen Discovery-Verbindungen, die einzeln scheitern könnten.
        coVerify(exactly = 0) { imap.discoverSentFolder(any(), any()) }
        coVerify(exactly = 0) { imap.discoverArchiveFolder(any(), any()) }
    }

    @Test
    fun fehler_beim_ordnerabruf_aendert_nichts() = runBlocking {
        coEvery { imap.listFolders(any(), any()) } throws RuntimeException("offline")
        coEvery { folderDao.all() } returns listOf(folder("A"))

        runCatching { sync.refreshFolderList(force = true) }

        coVerify(exactly = 0) { folderDao.upsertAll(any()) }
        coVerify(exactly = 0) { folderDao.deleteNotIn(any()) }
        coVerify(exactly = 0) { emailDao.deleteFolder(any()) }
        coVerify(exactly = 0) { settings.setMailFolderListFetchedAt(any()) }
    }

    @Test
    fun noch_nie_abgeglichener_hintergrund_ordner_wird_beim_oeffnen_geladen() = runBlocking {
        coEvery { folderDao.all() } returns listOf(folder("Neu", lastSyncedAt = null), folder("Alt"))

        assertTrue(sync.needsLoadOnOpen("Neu"))
        assertEquals(false, sync.needsLoadOnOpen("Alt"))
    }

    @Test
    fun ordner_ausserhalb_des_hintergrund_syncs_wird_beim_oeffnen_geladen() = runBlocking {
        coEvery { folderDao.all() } returns listOf(folder("Papierkorb", synced = false))

        assertTrue(sync.needsLoadOnOpen("Papierkorb"))
    }
}
