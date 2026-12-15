package de.transio.hiuni.core.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MailUnlockSessionTest {

    private var now = 0L
    private val session = MailUnlockSession(clock = { now }, relockAfterMillis = 1_000L)

    @Test
    fun `startet gesperrt`() {
        assertFalse(session.isUnlocked.value)
    }

    @Test
    fun `bleibt nach kurzem Hintergrund entsperrt`() {
        session.unlock()
        session.onAppBackgrounded()
        now += 1_000L
        session.onAppForegrounded()
        assertTrue(session.isUnlocked.value)
    }

    @Test
    fun `sperrt nach langem Hintergrund wieder`() {
        session.unlock()
        session.onAppBackgrounded()
        now += 1_001L
        session.onAppForegrounded()
        assertFalse(session.isUnlocked.value)
    }

    @Test
    fun `Vordergrund ohne vorherigen Hintergrund aendert nichts`() {
        session.unlock()
        now += 10_000L
        session.onAppForegrounded()
        assertTrue(session.isUnlocked.value)
    }
}
