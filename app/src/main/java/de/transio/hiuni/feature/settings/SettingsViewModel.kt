package de.transio.hiuni.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.transio.hiuni.core.auth.CasSession
import de.transio.hiuni.core.auth.CasState
import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.datastore.SettingsDataStore
import de.transio.hiuni.core.icon.AppIconManager
import de.transio.hiuni.core.notifications.NotificationPresenter
import de.transio.hiuni.core.notifications.data.NotificationKind
import de.transio.hiuni.core.push.PushRegistrationScheduler
import de.transio.hiuni.core.push.PushServerConfig
import de.transio.hiuni.core.security.CredentialsManager
import de.transio.hiuni.core.design.ThemeMode
import de.transio.hiuni.core.sync.LsfSyncScheduler
import de.transio.hiuni.core.sync.SportSyncScheduler
import de.transio.hiuni.feature.email.MailSwipeAction
import de.transio.hiuni.feature.email.data.EmailRepository
import de.transio.hiuni.feature.learnweb.data.LearnwebRepository
import de.transio.hiuni.feature.mensa.data.MensaRepository
import de.transio.hiuni.feature.movies.data.MoviesRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: SettingsDataStore,
    private val credentials: CredentialsManager,
    private val lsfSyncScheduler: LsfSyncScheduler,
    private val sportSyncScheduler: SportSyncScheduler,
    private val mensaRepository: MensaRepository,
    private val moviesRepository: MoviesRepository,
    private val emailRepository: EmailRepository,
    private val learnwebRepository: LearnwebRepository,
    private val notificationPresenter: NotificationPresenter,
    private val appIconManager: AppIconManager,
    private val pushRegistrationScheduler: PushRegistrationScheduler,
    private val pushServerConfig: PushServerConfig,
    private val casSession: CasSession
) : ViewModel() {

    private val _draft = MutableStateFlow(CredentialsDraft())
    private val _message = MutableStateFlow<String?>(null)
    private val _credentialsBump = MutableStateFlow(0)
    private val _runningSyncs = MutableStateFlow<Set<SyncJob>>(emptySet())

    private companion object {
        // Worker-basierte Syncs (LSF, Sport) liefern kein synchrones Completion-
        // Signal; deshalb halten wir den Lock für ~3 s, bis WorkManager garantiert
        // eingequeut hat. Repo-basierte Syncs lösen den Lock direkt nach
        // .refresh()-Return + kurzem Cooldown gegen Reflex-Doppelklick.
        const val WORKER_COOLDOWN_MS = 3000L
        const val REPO_COOLDOWN_MS = 800L
        const val TEST_NOTIFY_COOLDOWN_MS = 2000L
    }

    private fun markRunning(job: SyncJob, running: Boolean) {
        _runningSyncs.update { if (running) it + job else it - job }
    }

    /**
     * Alle Sync-Job-Timestamps + LSF-Intervall in einem Bundle. Sonst sprengen
     * wir das 5-Slot-Arity-Limit von [combine].
     */
    private data class SyncBundle(
        val lsfIntervalHours: Int,
        val lastLsf: Long,
        val lastLsfExams: Long,
        val lastMensa: Long,
        val lastMovies: Long,
        val lastSport: Long,
        val lastEmail: Long,
        val lastLearnweb: Long
    )

    private val syncBundle = combine(
        combine(
            settings.lsfSyncIntervalHours,
            settings.lastLsfSyncEpoch,
            settings.lastLsfExamsRefreshEpoch
        ) { i, lsf, ex -> Triple(i, lsf, ex) },
        combine(
            settings.lastMensaRefreshEpoch,
            settings.lastMoviesRefreshEpoch,
            settings.lastSportRefreshEpoch,
            settings.lastEmailSyncEpoch,
            settings.lastLearnwebRefreshEpoch
        ) { m, mo, s, e, lw -> listOf(m, mo, s, e, lw) }
    ) { lsf, others ->
        SyncBundle(
            lsfIntervalHours = lsf.first,
            lastLsf = lsf.second,
            lastLsfExams = lsf.third,
            lastMensa = others[0],
            lastMovies = others[1],
            lastSport = others[2],
            lastEmail = others[3],
            lastLearnweb = others[4]
        )
    }

    private val appearanceBundle = combine(
        combine(
            settings.mailSwipeRightAction,
            settings.mailSwipeLeftAction,
            settings.themeMode,
            settings.mailRequiresBiometric,
            settings.mailDeleteLocalOnly
        ) { right, left, theme, requiresBio, localOnly ->
            AppearanceBundle(
                swipeRight = MailSwipeAction.fromKey(right),
                swipeLeft = MailSwipeAction.fromKey(left),
                theme = ThemeMode.fromKey(theme),
                mailRequiresBiometric = requiresBio,
                mailDeleteLocalOnly = localOnly,
                appIconVariant = SettingsDataStore.DEFAULT_APP_ICON_VARIANT
            )
        },
        // App-Icon-Variante in zweitem combine, weil das 5-Arg-Limit oben
        // schon erschöpft war. Merger setzt das Feld auf den frischen Wert.
        settings.appIconVariant,
        settings.mailNotificationShowContent,
        settings.mailMuteRundmail
    ) { bundle, iconVariant, showContent, muteRundmail ->
        bundle.copy(
            appIconVariant = iconVariant,
            mailNotificationShowContent = showContent,
            mailMuteRundmail = muteRundmail
        )
    }

    /**
     * Erst-Semester (für „Ab welchem Semester ist Icon X freigeschaltet"-
     * Berechnung). Beim allerersten App-Start im HiUniApplication.onCreate
     * gesetzt; null nur direkt nach Install vor dem Init-Roundtrip.
     */
    private val firstSemester = settings.firstSemesterKey
        .map { it.takeIf { s -> s.isNotBlank() }?.let(de.transio.hiuni.core.common.Semester::fromStorageKey) }

    /** Beobachtet CAS-Auth-State — wenn `false`, sind alle Icon-Varianten offen. */
    private val isAuthenticated = casSession.state
        .map { it is CasState.Authenticated }

    /** Push-Sync-Settings (FCM): Schalter, Overrides, effektive Config, Tickle-Status. */
    private val pushBundle = combine(
        combine(settings.pushSyncEnabled, settings.pushServerUrlOverride, settings.pushApiKeyOverride) { enabled, url, key ->
            Triple(enabled, url, key)
        },
        pushServerConfig.resolved,
        settings.lastTickleEpoch,
        settings.lastTickleDeprioritizedEpoch
    ) { (enabled, url, key), resolved, lastTickle, lastDeprioritized ->
        // Ohne Server-Konfiguration (Build ohne Key, kein Override) läuft trotz
        // Default-an nichts, also auch nicht als „Aktiv" anzeigen.
        PushBundle(enabled && resolved.isComplete, url, key, resolved.isComplete, lastTickle, lastDeprioritized)
    }

    val state: StateFlow<SettingsUiState> = combine(
        combine(
            settings.mensaLocationId,
            settings.notificationMinutesBefore,
            settings.emailSyncIntervalMinutes
        ) { loc, rem, sync -> Triple(loc, rem, sync) },
        combine(_draft, _credentialsBump, _message, _runningSyncs) { d, _, msg, running ->
            Triple(d, msg, running)
        },
        syncBundle,
        combine(appearanceBundle, firstSemester, isAuthenticated, pushBundle) { a, sem, auth, push ->
            AppearanceState(a, sem, auth, push)
        }
    ) { locRemSync, draftMessageRunning, sync, appearanceState ->
        val appearance = appearanceState.bundle
        val firstSem = appearanceState.firstSemester
        val authenticated = appearanceState.isAuthenticated
        val (locationId, reminderMinutes, syncInterval) = locRemSync
        val (draft, message, running) = draftMessageRunning
        SettingsUiState(
            selectedLocationId = locationId,
            notificationMinutesBefore = reminderMinutes,
            emailSyncIntervalMinutes = syncInterval,
            emailUsername = credentials.getUsername().orEmpty(),
            hasStoredCredentials = credentials.hasCredentials(),
            credentialsDraft = draft,
            lsfSyncIntervalHours = sync.lsfIntervalHours,
            lastLsfSyncEpoch = sync.lastLsf,
            lastLsfExamsRefreshEpoch = sync.lastLsfExams,
            lastMensaRefreshEpoch = sync.lastMensa,
            lastMoviesRefreshEpoch = sync.lastMovies,
            lastSportRefreshEpoch = sync.lastSport,
            lastEmailSyncEpoch = sync.lastEmail,
            lastLearnwebRefreshEpoch = sync.lastLearnweb,
            runningSyncs = running,
            message = message,
            mailSwipeRightAction = appearance.swipeRight,
            mailSwipeLeftAction = appearance.swipeLeft,
            themeMode = appearance.theme,
            mailRequiresBiometric = appearance.mailRequiresBiometric,
            mailNotificationShowContent = appearance.mailNotificationShowContent,
            mailMuteRundmail = appearance.mailMuteRundmail,
            mailDeleteLocalOnly = appearance.mailDeleteLocalOnly,
            appIconVariant = appearance.appIconVariant,
            firstSemester = firstSem,
            currentSemester = de.transio.hiuni.core.common.Semester.fromDate(java.time.LocalDate.now()),
            isAuthenticated = authenticated,
            pushSyncEnabled = appearanceState.push.enabled,
            pushServerUrlOverride = appearanceState.push.serverUrlOverride,
            pushApiKeyOverride = appearanceState.push.apiKeyOverride,
            pushDefaultServerUrl = PushServerConfig.defaultServerUrl,
            pushConfigComplete = appearanceState.push.configComplete,
            lastTickleEpoch = appearanceState.push.lastTickleEpoch,
            lastTickleDeprioritizedEpoch = appearanceState.push.lastDeprioritizedEpoch
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(60_000), SettingsUiState())

    private data class AppearanceBundle(
        val swipeRight: MailSwipeAction,
        val swipeLeft: MailSwipeAction,
        val theme: ThemeMode,
        val mailRequiresBiometric: Boolean,
        val mailDeleteLocalOnly: Boolean,
        val appIconVariant: String,
        val mailNotificationShowContent: Boolean = false,
        val mailMuteRundmail: Boolean = true
    )

    private data class PushBundle(
        val enabled: Boolean,
        val serverUrlOverride: String,
        val apiKeyOverride: String,
        val configComplete: Boolean,
        val lastTickleEpoch: Long,
        val lastDeprioritizedEpoch: Long
    )

    private data class AppearanceState(
        val bundle: AppearanceBundle,
        val firstSemester: de.transio.hiuni.core.common.Semester?,
        val isAuthenticated: Boolean,
        val push: PushBundle
    )

    fun selectLocation(id: Int) = viewModelScope.launch {
        settings.setMensaLocationId(id)
    }

    fun setReminderMinutes(minutes: Int) = viewModelScope.launch {
        settings.setNotificationMinutesBefore(minutes)
    }

    fun setSyncInterval(minutes: Int) = viewModelScope.launch {
        settings.setEmailSyncIntervalMinutes(minutes)
    }

    fun setMailSwipeRight(action: MailSwipeAction) = viewModelScope.launch {
        settings.setMailSwipeRightAction(action.storageKey)
    }

    fun setMailSwipeLeft(action: MailSwipeAction) = viewModelScope.launch {
        settings.setMailSwipeLeftAction(action.storageKey)
    }

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch {
        settings.setThemeMode(mode.storageKey)
    }

    /**
     * Switcht das Launcher-Icon. [AppIconManager.setVariant] persistiert die
     * Variante auch im DataStore, sodass der State-Flow oben automatisch das
     * Highlight in der Settings-UI nachzieht. DONT_KILL_APP-Flag sorgt
     * darunter dafür, dass die App nicht vom PackageManager gekillt wird.
     */
    fun setAppIcon(variant: String) = viewModelScope.launch {
        appIconManager.setVariant(variant)
        _message.value = "App-Icon geändert. Launcher braucht ggf. einen Moment, bis das neue Symbol auftaucht."
    }

    fun setMailMuteRundmail(enabled: Boolean) = viewModelScope.launch {
        settings.setMailMuteRundmail(enabled)
    }

    fun setMailNotificationShowContent(enabled: Boolean) = viewModelScope.launch {
        settings.setMailNotificationShowContent(enabled)
    }

    fun setMailRequiresBiometric(enabled: Boolean) = viewModelScope.launch {
        settings.setMailRequiresBiometric(enabled)
    }

    fun setMailDeleteLocalOnly(enabled: Boolean) = viewModelScope.launch {
        settings.setMailDeleteLocalOnly(enabled)
    }

    // --- Push-Sync (FCM) -----------------------------------------------------

    fun setPushServerUrlOverride(url: String) = viewModelScope.launch {
        settings.setPushServerUrlOverride(url.trim())
    }

    fun setPushApiKeyOverride(key: String) = viewModelScope.launch {
        settings.setPushApiKeyOverride(key.trim())
    }

    /**
     * Master-Toggle für Push-Sync. Beim Einschalten: Feature-Flag setzen, dann
     * FCM-Token holen + beim Server registrieren (retry-fähiger Worker). Beim
     * Ausschalten: erst abmelden, dann Flag löschen, so nutzt der Unregister-Job
     * noch den zuletzt registrierten Token, bevor das Feature schläft.
     */
    fun setPushSyncEnabled(enabled: Boolean) = viewModelScope.launch {
        if (enabled) {
            if (!pushServerConfig.current().isComplete) {
                _message.value = "Kein Push-Server konfiguriert. Unter „Erweitert“ URL und API-Key eintragen."
                return@launch
            }
            settings.setPushSyncEnabled(true)
            pushRegistrationScheduler.enableAndRegister()
            _message.value = "Push-Sync aktiviert."
        } else {
            pushRegistrationScheduler.unregister()
            settings.setPushSyncEnabled(false)
            _message.value = "Push-Sync deaktiviert."
        }
    }

    fun setLsfInterval(hours: Int) = viewModelScope.launch {
        settings.setLsfSyncIntervalHours(hours)
        lsfSyncScheduler.ensureScheduled(hours)
    }

    fun syncLsfNow() {
        if (SyncJob.LSF in _runningSyncs.value) return
        markRunning(SyncJob.LSF, true)
        lsfSyncScheduler.triggerNow()
        _message.value = "LSF-Sync gestartet."
        viewModelScope.launch {
            delay(WORKER_COOLDOWN_MS)
            markRunning(SyncJob.LSF, false)
        }
    }

    fun syncMensaNow() {
        if (SyncJob.MENSA in _runningSyncs.value) return
        markRunning(SyncJob.MENSA, true)
        viewModelScope.launch {
            try {
                mensaRepository.refresh(force = true)
                _message.value = "Mensa-Plan aktualisiert."
            } finally {
                delay(REPO_COOLDOWN_MS)
                markRunning(SyncJob.MENSA, false)
            }
        }
    }

    fun syncMoviesNow() {
        if (SyncJob.MOVIES in _runningSyncs.value) return
        markRunning(SyncJob.MOVIES, true)
        viewModelScope.launch {
            try {
                moviesRepository.refresh(force = true)
                _message.value = "Uni-Kino-Programm aktualisiert."
            } finally {
                delay(REPO_COOLDOWN_MS)
                markRunning(SyncJob.MOVIES, false)
            }
        }
    }

    fun syncSportNow() {
        if (SyncJob.SPORT in _runningSyncs.value) return
        markRunning(SyncJob.SPORT, true)
        sportSyncScheduler.triggerNow()
        _message.value = "Sport-Sync gestartet."
        viewModelScope.launch {
            delay(WORKER_COOLDOWN_MS)
            markRunning(SyncJob.SPORT, false)
        }
    }

    fun syncLearnwebNow() {
        if (SyncJob.LEARNWEB in _runningSyncs.value) return
        if (casSession.state.value !is CasState.Authenticated) {
            _message.value = "Learnweb-Sync braucht die Uni-Anmeldung. Bitte zuerst im Bereich Konto anmelden."
            return
        }
        markRunning(SyncJob.LEARNWEB, true)
        viewModelScope.launch {
            try {
                when (val result = learnwebRepository.refresh(force = true)) {
                    is AppResult.Success -> _message.value = "Learnweb aktualisiert."
                    is AppResult.Failure ->
                        _message.value = result.error.message ?: "Learnweb-Sync fehlgeschlagen."
                }
            } finally {
                delay(REPO_COOLDOWN_MS)
                markRunning(SyncJob.LEARNWEB, false)
            }
        }
    }

    fun syncEmailNow() {
        if (SyncJob.EMAIL in _runningSyncs.value) return
        markRunning(SyncJob.EMAIL, true)
        viewModelScope.launch {
            try {
                emailRepository.refresh(force = true)
                _message.value = "Posteingang aktualisiert."
            } finally {
                delay(REPO_COOLDOWN_MS)
                markRunning(SyncJob.EMAIL, false)
            }
        }
    }

    /**
     * Feuert eine echte OS-Notification UND schreibt einen Eintrag ins
     * Push-Center — zum Validieren von beiden Pfaden ohne auf einen echten
     * Kalender-Reminder warten zu müssen.
     */
    fun sendTestNotification() {
        if (SyncJob.TEST_NOTIFY in _runningSyncs.value) return
        markRunning(SyncJob.TEST_NOTIFY, true)
        viewModelScope.launch {
            notificationPresenter.present(
                kind = NotificationKind.SYSTEM,
                title = "Test-Mitteilung",
                body = "Wenn du das hier siehst, funktioniert dein Push-Center.",
                refKey = "settings_test",
                systemId = NotificationPresenter.TEST_NOTIFICATION_ID
            )
            _message.value = "Test-Mitteilung gesendet."
            delay(TEST_NOTIFY_COOLDOWN_MS)
            markRunning(SyncJob.TEST_NOTIFY, false)
        }
    }

    fun updateUsername(value: String) {
        _draft.update { it.copy(username = value) }
    }

    fun updatePassword(value: String) {
        _draft.update { it.copy(password = value) }
    }

    fun saveCredentials() {
        val draft = _draft.value
        if (!draft.canSave) {
            _message.value = "Username und Passwort dürfen nicht leer sein."
            return
        }
        val ok = credentials.saveCredentials(draft.username, draft.password)
        if (ok) {
            _draft.value = CredentialsDraft(username = draft.username, password = "")
            _credentialsBump.value++
            _message.value = "Zugangsdaten gespeichert."
        } else {
            _message.value = "Speichern fehlgeschlagen. Diagnose: ${credentials.diagnose()}"
        }
    }

    fun clearCredentials() {
        if (credentials.clear()) {
            _draft.value = CredentialsDraft()
            _credentialsBump.value++
            _message.value = "Zugangsdaten gelöscht."
        } else {
            _message.value = "Konnte Zugangsdaten nicht löschen."
        }
    }

    fun consumeMessage() {
        _message.value = null
    }
}
