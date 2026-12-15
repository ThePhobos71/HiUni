package de.transio.hiuni.core.security

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Entsperr-Zustand der Mail-Sperre für die ganze App-Sitzung. Lag früher im
 * `EmailViewModel` und ging bei jedem Öffnen des Mail-Screens verloren, sodass jede
 * Mail (auch aus einer Mitteilung) erneut entsperrt werden musste.
 *
 * Bleibt entsperrt, solange die App im Vordergrund ist oder nur kurz im Hintergrund
 * war. Nach mehr als [relockAfterMillis] im Hintergrund sperrt sie wieder. Rein
 * in-memory: ein Prozess-Ende sperrt ebenfalls.
 */
@Singleton
class MailUnlockSession(
    private val clock: () -> Long,
    private val relockAfterMillis: Long
) {
    // Monotone Uhr: ein Zurückstellen der Systemzeit darf die Sperre nicht aushebeln.
    @Inject constructor() : this(SystemClock::elapsedRealtime, DEFAULT_RELOCK_AFTER_MILLIS)

    private val _isUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    private var backgroundSince: Long? = null

    fun unlock() { _isUnlocked.value = true }

    fun lock() { _isUnlocked.value = false }

    /** Die App ist in den Hintergrund gegangen (Activity `onStop`). */
    fun onAppBackgrounded() {
        backgroundSince = clock()
    }

    /** Die App ist wieder sichtbar (Activity `onStart`). */
    fun onAppForegrounded() {
        val since = backgroundSince ?: return
        backgroundSince = null
        if (clock() - since > relockAfterMillis) lock()
    }

    companion object {
        const val DEFAULT_RELOCK_AFTER_MILLIS = 5L * 60 * 1000
    }
}
