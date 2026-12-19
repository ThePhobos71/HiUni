package de.transio.hiuni.core.notifications

import de.transio.hiuni.core.search.PendingSearchSelection
import de.transio.hiuni.core.search.SearchSelectionHolder
import de.transio.hiuni.feature.widgets.WidgetDeepLinkController
import org.junit.Assert.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Kaltstart-Szenario: MainActivity signalisiert das Sprungziel in onCreate, BEVOR
 * der AppNavGraph komponiert ist und zuhört. Das Signal muss trotzdem ankommen,
 * und zwar genau einmal (kein erneuter Sprung nach Rotation/Recomposition).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NotificationDeepLinkControllerTest {

    @Test
    fun `Signal vor dem Zuhoeren geht nicht verloren`() = runTest {
        val controller = NotificationDeepLinkController(SearchSelectionHolder())
        controller.signalOpenCenter()
        assertNotNull(withTimeoutOrNull(1_000) { controller.openCenter.first() })
    }

    @Test
    fun `Signal wird genau einmal ausgeliefert`() = runTest {
        val controller = NotificationDeepLinkController(SearchSelectionHolder())
        controller.signalOpenTodos()
        controller.openTodos.first()
        // Zweiter Collector (z.B. nach Rotation) darf denselben Sprung nicht nochmal sehen.
        assertNull(withTimeoutOrNull(1_000) { controller.openTodos.first() })
    }

    @Test
    fun `Noten-Signal vor dem Zuhoeren kommt an`() = runTest {
        val controller = NotificationDeepLinkController(SearchSelectionHolder())
        controller.signalOpenGrades()
        assertNotNull(withTimeoutOrNull(1_000) { controller.openGrades.first() })
    }

    @Test
    fun `Bib-Signal vor dem Zuhoeren kommt an`() = runTest {
        val controller = NotificationDeepLinkController(SearchSelectionHolder())
        controller.signalOpenBib()
        assertNotNull(withTimeoutOrNull(1_000) { controller.openBib.first() })
    }

    @Test
    fun `Mensa-Signal aus der Lieblingsgericht-Meldung kommt genau einmal an`() = runTest {
        val controller = NotificationDeepLinkController(SearchSelectionHolder())
        controller.signalOpenMensa()
        assertNotNull(withTimeoutOrNull(1_000) { controller.openMensa.first() })
        assertNull(withTimeoutOrNull(1_000) { controller.openMensa.first() })
    }

    @Test
    fun `Kalender-Signal aus der Laufende-Vorlesung-Mitteilung kommt an`() = runTest {
        val controller = NotificationDeepLinkController(SearchSelectionHolder())
        controller.signalOpenCalendar()
        assertNotNull(withTimeoutOrNull(1_000) { controller.openCalendar.first() })
    }

    @Test
    fun `Mail-Signal mit UID merkt genau diese Mail vor`() = runTest {
        val holder = SearchSelectionHolder()
        val controller = NotificationDeepLinkController(holder)
        controller.signalOpenEmail(mailUid = 77L)
        assertEquals(PendingSearchSelection.InboxMail(77L), holder.pending.value)
        assertNotNull(withTimeoutOrNull(1_000) { controller.openEmail.first() })
    }

    @Test
    fun `Mail-Signal ohne UID oeffnet nur das Postfach`() = runTest {
        val holder = SearchSelectionHolder()
        val controller = NotificationDeepLinkController(holder)
        controller.signalOpenEmail()
        assertNull(holder.pending.value)
        assertNotNull(withTimeoutOrNull(1_000) { controller.openEmail.first() })
    }

    @Test
    fun `Klausur-, Kurs- und Learnweb-Signal kommen an`() = runTest {
        val controller = NotificationDeepLinkController(SearchSelectionHolder())
        controller.signalOpenExams()
        controller.signalOpenCourses()
        controller.signalOpenLearnweb()
        assertNotNull(withTimeoutOrNull(1_000) { controller.openExams.first() })
        assertNotNull(withTimeoutOrNull(1_000) { controller.openCourses.first() })
        assertNotNull(withTimeoutOrNull(1_000) { controller.openLearnweb.first() })
    }

    @Test
    fun `Widget-Signal vor dem Zuhoeren geht nicht verloren`() = runTest {
        val controller = WidgetDeepLinkController()
        controller.handleIntent(android.content.Intent(WidgetDeepLinkController.ACTION_OPEN_MENSA))
        assertNotNull(withTimeoutOrNull(1_000) { controller.openMensa.first() })
    }

    @Test
    fun ordner_mail_stagt_FolderMail() = runTest {
        val holder = SearchSelectionHolder()
        val controller = NotificationDeepLinkController(holder)
        controller.signalOpenEmail(mailUid = 5L, mailFolder = "srv:Uni/SE")
        assertEquals(PendingSearchSelection.FolderMail("srv:Uni/SE", 5L), holder.pending.value)
        assertNotNull(withTimeoutOrNull(1_000) { controller.openEmail.first() })
    }

    @Test
    fun inbox_mail_stagt_weiter_InboxMail() = runTest {
        val holder = SearchSelectionHolder()
        val controller = NotificationDeepLinkController(holder)
        controller.signalOpenEmail(mailUid = 5L, mailFolder = "INBOX")
        assertEquals(PendingSearchSelection.InboxMail(5L), holder.pending.value)
        val other = SearchSelectionHolder()
        NotificationDeepLinkController(other).signalOpenEmail(mailUid = 6L, mailFolder = null)
        assertEquals(PendingSearchSelection.InboxMail(6L), other.pending.value)
    }
}
