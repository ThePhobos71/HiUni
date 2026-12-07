package de.transio.hiuni.feature.learnweb.files

import de.transio.hiuni.core.auth.CasState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Kursmaterial gehört zum angemeldeten Konto. Sobald keine Anmeldung mehr besteht
 * ([CasState.NeedsLogin], also nach dem Abmelden oder vor einem Kontowechsel),
 * werden alle Learnweb-Dateien samt Listen gelöscht. Eine bloß abgelaufene
 * Anmeldung desselben Kontos ([CasState.NeedsReauth]) löscht nichts.
 *
 * Beim Start mit Anmeldung räumt der Wächter einmal Dateien ohne Tabellenzeile weg
 * (etwa nach einem Abbruch mitten im Löschen oder nach einer Schema-Migration).
 */
class LearnwebFilesAccountGuard(
    private val authState: StateFlow<CasState>,
    private val repository: LearnwebFilesRepository,
    private val scope: CoroutineScope
) {
    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            var first = true
            authState.distinctUntilChangedBy { it::class }.collect { state ->
                safely {
                    when {
                        state is CasState.NeedsLogin -> repository.deleteEverything()
                        first -> repository.sweepOrphans()
                    }
                }
                first = false
            }
        }
    }

    private suspend fun safely(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.w("Learnweb-Dateien: Aufräumen fehlgeschlagen (%s)", t.javaClass.simpleName)
        }
    }
}
