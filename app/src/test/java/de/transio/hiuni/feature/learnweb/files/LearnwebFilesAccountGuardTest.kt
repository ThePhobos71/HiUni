package de.transio.hiuni.feature.learnweb.files

import de.transio.hiuni.core.auth.CasState
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant

/**
 * Kursmaterial eines Kontos darf nach dem Abmelden nicht liegen bleiben. Der Wächter
 * löscht alles, sobald keine Anmeldung mehr besteht, und räumt sonst beim Start Reste auf.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LearnwebFilesAccountGuardTest {

    private val repo = mockk<LearnwebFilesRepository>(relaxed = true)
    private val authed = CasState.Authenticated("nutzer", Instant.EPOCH)

    private fun TestScope.guard(state: MutableStateFlow<CasState>) =
        LearnwebFilesAccountGuard(state, repo, backgroundScope + UnconfinedTestDispatcher(testScheduler))

    @Test
    fun `Abmelden löscht alle Learnweb-Dateien`() = runTest {
        val state = MutableStateFlow<CasState>(authed)
        guard(state).start()
        coVerify(exactly = 0) { repo.deleteEverything() }
        coVerify(exactly = 1) { repo.sweepOrphans() }

        state.value = CasState.NeedsLogin
        coVerify(exactly = 1) { repo.deleteEverything() }
    }

    @Test
    fun `Start ohne Anmeldung räumt ebenfalls alles weg`() = runTest {
        guard(MutableStateFlow(CasState.NeedsLogin)).start()
        coVerify(exactly = 1) { repo.deleteEverything() }
    }

    @Test
    fun `abgelaufene Anmeldung desselben Kontos löscht nichts`() = runTest {
        val state = MutableStateFlow<CasState>(authed)
        guard(state).start()
        state.value = CasState.NeedsReauth
        coVerify(exactly = 0) { repo.deleteEverything() }
    }
}
