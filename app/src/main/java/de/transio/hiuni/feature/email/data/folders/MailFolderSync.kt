package de.transio.hiuni.feature.email.data.folders

import de.transio.hiuni.core.datastore.SettingsDataStore
import de.transio.hiuni.feature.email.data.EmailDao
import de.transio.hiuni.feature.email.data.EmailEntity
import de.transio.hiuni.feature.email.data.FolderSyncRequest
import de.transio.hiuni.feature.email.data.FolderSyncResult
import de.transio.hiuni.feature.email.data.FolderUid
import de.transio.hiuni.feature.email.data.ImapClient
import de.transio.hiuni.feature.email.data.toEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ergebnis eines Ordner-Abgleichs. [newUnread] sind die Mails, die gemeldet werden
 * dürfen (neu eingefügt, ungelesen, Ordner mit Mitteilungen, siehe [MailFolderSync.sync]).
 * [serverReadKeys] sind lokal bekannte Mails, die der Server als gelesen meldet.
 */
data class FolderSyncOutcome(
    val newUnread: List<EmailEntity>,
    val serverReadKeys: Set<FolderUid>,
)

/**
 * Hält die Server-Ordner (alles außer Posteingang, Gesendet und Archiv) lokal aktuell:
 * Ordnerliste per LIST, Mails per STATUS und Header-Abruf über eine Verbindung.
 * Mails liegen unter `srv:<Pfad>` in der `emails`-Tabelle.
 */
@Singleton
class MailFolderSync @Inject constructor(
    private val imap: ImapClient,
    private val emailDao: EmailDao,
    private val folderDao: MailFolderDao,
    private val settings: SettingsDataStore,
    private val clock: Clock,
) {

    private companion object {
        const val LIST_INTERVAL_MS = 6L * 60 * 60 * 1000
        /** Spielraum für die Zeitregel, wenn kein uidNext gespeichert ist. */
        const val NEW_MAIL_MARGIN_MS = 10L * 60 * 1000
        val NOT_STORED = setOf(MailFolderRole.INBOX, MailFolderRole.SENT, MailFolderRole.ARCHIVE)
    }

    /** Verhindert, dass Hintergrund-Sync und Laden beim Öffnen dieselben Zeilen gleichzeitig schreiben. */
    private val mutex = Mutex()

    /**
     * Holt die Ordnerliste vom Server, höchstens alle 6 Stunden (oder sofort bei [force]).
     * Neue Ordner bekommen die Standardwerte ihrer Rolle, bekannte behalten Mitteilungen,
     * "Im Posteingang zeigen" und ihren Abgleich-Stand. Verschwundene Ordner werden samt
     * ihrer Mails entfernt. Eine leere Liste gilt als Fehler und ändert nichts.
     */
    suspend fun refreshFolderList(force: Boolean) = mutex.withLock {
        val now = clock.millis()
        val fetchedAt = settings.mailFolderListFetchedAt.first()
        if (!force && fetchedAt > 0 && now - fetchedAt < LIST_INTERVAL_MS) return@withLock

        val infos = imap.listFolders()
        if (infos.isEmpty()) {
            Timber.w("Ordnerliste vom Server ist leer, lokale Ordner bleiben unverändert")
            return@withLock
        }
        // Gesendet und Archiv aus derselben Liste bestimmen statt über eigene Discovery-
        // Verbindungen: deren Fehler sähe aus wie "kein solcher Ordner", und "Gesendet"
        // würde bis zum nächsten Abruf als normaler Ordner doppelt geladen.
        val sentPath = MailFolderRules.sentPathIn(infos)
        val archivePath = MailFolderRules.archivePathIn(infos)
        val appHasArchived = emailDao.archivedCount() > 0

        val roles = infos.associate { it.path to MailFolderRules.roleOf(it, sentPath, archivePath, appHasArchived) }
        // Posteingang, Gesendet und Archiv laufen über ihre logischen Ordner. Der Baum wird
        // ohne sie gebaut, ihre Unterordner stehen dann auf oberster Ebene.
        val kept = infos.filter { roles.getValue(it.path) !in NOT_STORED }
        val existing = folderDao.all().associateBy { it.path }
        // Beim allerersten Abruf gilt dieser Zeitpunkt, danach der des vorherigen Abrufs:
        // Ein neuer Ordner meldet nur Mails, die seit dem letzten Blick auf die Liste kamen.
        val discoveredAt = if (fetchedAt > 0) fetchedAt else now

        val entities = MailFolderRules.tree(kept).mapIndexed { index, node ->
            val role = roles.getValue(node.info.path)
            val defaults = MailFolderRules.defaultsFor(role)
            val old = existing[node.info.path]
            MailFolderEntity(
                path = node.info.path,
                displayName = node.displayName,
                parentPath = node.parentPath,
                depth = node.depth,
                role = role,
                selectable = node.info.selectable,
                synced = defaults.synced,
                notify = old?.notify ?: defaults.notify,
                showInInbox = old?.showInInbox ?: defaults.showInInbox,
                uidValidity = old?.uidValidity,
                uidNext = old?.uidNext,
                messageCount = old?.messageCount,
                unreadCount = old?.unreadCount ?: 0,
                lastSyncedAt = old?.lastSyncedAt,
                discoveredAt = old?.discoveredAt ?: discoveredAt,
                sortIndex = index,
            )
        }

        val keepPaths = entities.map { it.path }
        val gone = existing.keys - keepPaths.toSet()
        for (path in gone) emailDao.deleteFolder(MailFolderRules.storageKey(path))
        // Nie mit leerer Liste: das würde alle Ordner löschen. Hat der Server nur
        // Posteingang, Gesendet und Archiv, bleiben alte Einträge ausnahmsweise stehen.
        if (keepPaths.isNotEmpty()) folderDao.deleteNotIn(keepPaths)
        if (entities.isNotEmpty()) folderDao.upsertAll(entities)
        settings.setMailFolderListFetchedAt(now)
        Timber.i("Ordnerliste: ${entities.size} Ordner, ${gone.size} entfernt")
    }

    /**
     * Gleicht alle synchronisierten, wählbaren Ordner ab (höchstens 40, die mit
     * Mitteilungen zuerst). Gemeldet wird eine Mail nur, wenn sie neu eingefügt und
     * ungelesen ist, ihr Ordner Mitteilungen hat und der allererste Ordner-Abgleich nach
     * dem Update schon gelaufen ist. Neu eingefügt heißt nicht neu angekommen (siehe
     * [isNewArrival]). Ein Ordner ohne bisherigen Abgleich meldet nur Mails, die nach
     * seiner Entdeckung eingingen. Ein Ordner mit Fehler bricht die anderen nicht ab.
     */
    suspend fun sync(): FolderSyncOutcome = mutex.withLock {
        val initialized = settings.mailFoldersInitialized.first()
        val folders = folderDao.all().filter { it.synced && it.selectable }
        val byPath = folders.associateBy { it.path }
        val order = MailFolderRules.syncOrder(folders.map { it.path to it.notify })

        val newUnread = mutableListOf<EmailEntity>()
        val serverReadKeys = HashSet<FolderUid>()
        if (order.isNotEmpty()) {
            val results = imap.syncFolders(order.map { FolderSyncRequest(it, byPath.getValue(it).snapshot()) })
            val now = clock.millis()
            for (result in results) {
                val folder = byPath[result.path] ?: continue
                val applied = apply(folder, result, now) ?: continue
                serverReadKeys += applied.serverReadKeys
                if (initialized && folder.notify && result.decision != FolderSyncDecision.RESET) {
                    newUnread += applied.inserted.filter { mail -> !mail.isRead && isNewArrival(folder, mail) }
                }
            }
        }
        // Auch ohne erfolgreichen Ordner setzen: ab dann greift für noch nie abgeglichene
        // Ordner die discoveredAt-Regel, alte Mails bleiben also trotzdem still.
        if (!initialized) settings.setMailFoldersInitialized(true)
        FolderSyncOutcome(newUnread, serverReadKeys)
    }

    /**
     * Lädt einen Ordner, der nicht im Hintergrund läuft (Papierkorb, Spam, Entwürfe oder
     * jenseits der 40), beim Öffnen. Holt die Header auch bei unverändertem STATUS und
     * meldet nichts. Wirft, wenn der Ordner nicht geladen werden konnte.
     */
    suspend fun loadOnOpen(path: String): Unit = mutex.withLock {
        val folder = folderDao.all().firstOrNull { it.path == path } ?: return@withLock
        if (!folder.selectable) return@withLock
        val result = imap.syncFolders(listOf(FolderSyncRequest(path, folder.snapshot(), forceFetch = true)))
            .firstOrNull { it.path == path } ?: return@withLock
        result.error?.let { throw it }
        apply(folder, result, clock.millis())
    }

    /**
     * `true`, wenn der Ordner beim Hintergrund-Sync abgeglichen wird; sonst muss er beim
     * Öffnen über [loadOnOpen] geladen werden.
     */
    suspend fun isSyncedInBackground(path: String): Boolean {
        val candidates = folderDao.all().filter { it.synced && it.selectable }
        return path in MailFolderRules.syncOrder(candidates.map { it.path to it.notify })
    }

    /**
     * `true`, wenn [path] beim Öffnen über [loadOnOpen] geladen werden muss: er läuft nicht
     * im Hintergrund mit, oder er wurde noch nie abgeglichen (neu entdeckt, der nächste
     * Hintergrund-Sync steht noch aus). Sonst sähe man einen leeren Ordner.
     */
    suspend fun needsLoadOnOpen(path: String): Boolean {
        val folder = folderDao.all().firstOrNull { it.path == path } ?: return false
        return folder.lastSyncedAt == null || !isSyncedInBackground(path)
    }

    /**
     * `true`, wenn [mail] seit dem letzten Abgleich von [folder] angekommen ist. Eingefügt
     * wird auch, was nur ins Fenster der neuesten 200 zurückrutscht (z.B. nach dem Löschen
     * einer neueren Mail); solche Mails haben eine UID unter dem vorher gespeicherten
     * uidNext und bleiben still. Ohne gespeichertes uidNext entscheidet die Zeit seit dem
     * letzten Abgleich (mit etwas Spielraum), bei einem noch nie abgeglichenen Ordner die
     * Zeit seit seiner Entdeckung.
     */
    private fun isNewArrival(folder: MailFolderEntity, mail: EmailEntity): Boolean {
        val received = mail.receivedAt.toEpochMilli()
        val lastSynced = folder.lastSyncedAt ?: return received > folder.discoveredAt
        val previousNext = folder.uidNext?.takeIf { it > 0 }
        return if (previousNext != null) mail.uid >= previousNext else received >= lastSynced - NEW_MAIL_MARGIN_MS
    }

    private class Applied(val inserted: List<EmailEntity>, val serverReadKeys: Set<FolderUid>)

    /** Schreibt das Ergebnis eines Ordners in die Datenbank, `null` bei Fehler. */
    private suspend fun apply(folder: MailFolderEntity, result: FolderSyncResult, now: Long): Applied? {
        result.error?.let {
            Timber.w(it, "Ordner ${folder.path} nicht abgeglichen")
            return null
        }
        val key = MailFolderRules.storageKey(folder.path)
        val reset = result.decision == FolderSyncDecision.RESET
        // Neue UIDVALIDITY: alte UIDs zeigen auf andere Mails, also alles verwerfen.
        if (reset) emailDao.deleteFolder(key)

        var inserted = emptyList<EmailEntity>()
        val serverRead = HashSet<FolderUid>()
        val headers = result.headers
        if (headers != null) {
            val known = if (reset) emptySet() else emailDao.knownUids(key).toSet()
            val mapped = headers.map { it.toEntity(key) }
            inserted = mapped.filter { it.uid !in known }
            if (inserted.isNotEmpty()) emailDao.upsert(inserted)
            if (mapped.isNotEmpty()) {
                emailDao.pruneNotIn(key, mapped.map { it.uid })
            } else if (result.status?.messageCount == 0) {
                // Auf dem Server leer geräumt: lokale Zeilen ebenfalls weg.
                emailDao.deleteFolder(key)
            }
            mapped.filter { it.isRead && it.uid in known }.mapTo(serverRead) { FolderUid(key, it.uid) }
        }
        result.status?.let { s ->
            folderDao.updateStatus(folder.path, s.uidValidity, s.uidNext, s.messageCount, s.unreadCount, now)
        }
        return Applied(inserted, serverRead)
    }

    private fun MailFolderEntity.snapshot(): FolderStatusSnapshot? {
        val validity = uidValidity ?: return null
        val next = uidNext ?: return null
        val count = messageCount ?: return null
        return FolderStatusSnapshot(validity, next, count, unreadCount)
    }
}
