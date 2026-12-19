package de.transio.hiuni.feature.email.data.folders

import de.transio.hiuni.core.database.AppDatabase
import de.transio.hiuni.core.database.newInMemoryDatabase
import de.transio.hiuni.feature.email.data.EmailEntity
import de.transio.hiuni.feature.email.data.FolderUid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * DAO-Tests für [MailFolderDao] und die neuen Ordner-Abfragen im EmailDao.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class MailFolderDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: MailFolderDao

    private fun folder(path: String, sortIndex: Int, notify: Boolean = false) = MailFolderEntity(
        path = path,
        displayName = path.substringAfterLast('/'),
        parentPath = null,
        depth = 0,
        role = MailFolderRole.NORMAL,
        selectable = true,
        synced = true,
        notify = notify,
        showInInbox = false,
        uidValidity = null,
        uidNext = null,
        messageCount = null,
        unreadCount = 0,
        lastSyncedAt = null,
        discoveredAt = 1L,
        sortIndex = sortIndex
    )

    private fun mail(folder: String, uid: Long, isRead: Boolean = false) = EmailEntity(
        uid = uid,
        folder = folder,
        fromAddress = "a@b.de",
        fromName = null,
        subject = "S",
        snippet = "",
        bodyPlain = null,
        receivedAt = Instant.ofEpochMilli(uid),
        isRead = isRead
    )

    @Before
    fun setUp() {
        db = newInMemoryDatabase()
        dao = db.mailFolderDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun observeAll_liefert_nach_sortIndex_sortiert() = runTest {
        dao.upsertAll(listOf(folder("C", 2), folder("A", 0), folder("B", 1)))
        assertEquals(listOf("A", "B", "C"), dao.observeAll().first().map { it.path })
    }

    @Test
    fun deleteNotIn_laesst_nur_die_genannten_ordner() = runTest {
        dao.upsertAll(listOf(folder("A", 0), folder("B", 1), folder("C", 2)))
        dao.deleteNotIn(listOf("A"))
        assertEquals(listOf("A"), dao.all().map { it.path })
    }

    @Test
    fun setNotify_aendert_nur_den_einen_ordner() = runTest {
        dao.upsertAll(listOf(folder("A", 0), folder("B", 1)))
        dao.setNotify("A", true)
        val byPath = dao.all().associateBy { it.path }
        assertTrue(byPath.getValue("A").notify)
        assertFalse(byPath.getValue("B").notify)
    }

    @Test
    fun observeInboxWithFolders_mischt_inbox_und_gelistete_ordner_nach_datum() = runTest {
        val emailDao = db.emailDao()
        emailDao.upsert(
            listOf(
                mail("INBOX", 1),
                mail("srv:Projekte", 4),
                mail("srv:Andere", 5),
                mail("Sent", 6),
                mail("INBOX", 3),
                mail("srv:Projekte", 2).copy(isHiddenLocally = true)
            )
        )

        val rows = emailDao.observeInboxWithFolders(listOf("srv:Projekte")).first()

        assertEquals(
            listOf(FolderUid("srv:Projekte", 4), FolderUid("INBOX", 3), FolderUid("INBOX", 1)),
            rows.map { FolderUid(it.folder, it.uid) }
        )
        // Ohne gelistete Ordner bleibt es beim reinen Posteingang.
        assertEquals(listOf(3L, 1L), emailDao.observeInboxWithFolders(emptyList()).first().map { it.uid })
    }

    @Test
    fun unreadKeys_liefert_inbox_und_server_ordner() = runTest {
        db.emailDao().upsert(
            listOf(
                mail("INBOX", 1),
                mail("INBOX", 2, isRead = true),
                mail("srv:Projekte", 3),
                mail("Sent", 4),
                mail("Archive", 5)
            )
        )
        assertEquals(
            setOf(FolderUid("INBOX", 1), FolderUid("srv:Projekte", 3)),
            db.emailDao().unreadKeys().toSet()
        )
    }
}
