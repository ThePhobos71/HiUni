package de.transio.hiuni.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AssignmentLate
import androidx.compose.material.icons.filled.AssignmentTurnedIn
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CoPresent
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Grade
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocalDining
import androidx.compose.material.icons.filled.LocalLibrary
import androidx.compose.material.icons.filled.MeetingRoom
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsBasketball
import androidx.compose.ui.graphics.vector.ImageVector

sealed class Destination(val route: String, val label: String, val icon: ImageVector) {
    data object Home : Destination("home", "Home", Icons.Filled.Home)
    data object Calendar : Destination("calendar", "Kalender", Icons.Filled.CalendarMonth)
    data object Mensa : Destination("mensa", "Mensa", Icons.Filled.LocalDining)
    data object Movies : Destination("movies", "Filme", Icons.Filled.Movie)
    data object Courses : Destination("courses", "Kurse", Icons.Filled.MenuBook)
    data object Bib : Destination("bib", "Bibliothek", Icons.Filled.LocalLibrary)
    /** Raumfinder: jetzt freie Seminarräume und Hörsäle eines Campus (LSF). */
    data object Rooms : Destination("rooms", "Freie Räume", Icons.Filled.MeetingRoom)
    /** Lehrenden-Übersicht: Plan einer Lehrperson laut LSF (aktuelles Semester). */
    data object Lecturers : Destination("lecturers", "Lehrende", Icons.Filled.CoPresent)
    data object Email : Destination("email", "E-Mail", Icons.Filled.Email)
    data object Todos : Destination("todos", "Aufgaben", Icons.Filled.AssignmentTurnedIn)
    data object Settings : Destination("settings", "Einstellungen", Icons.Filled.Settings)
    data object About : Destination("about", "Über", Icons.Filled.Info)
    data object Profile : Destination("profile", "Profil", Icons.Filled.Person)
    data object Notifications : Destination("notifications", "Mitteilungen", Icons.Filled.Notifications)
    data object Sport : Destination("sport", "Sport", Icons.Filled.SportsBasketball)
    data object Exams : Destination("exams", "Klausuren", Icons.Filled.AssignmentLate)
    data object Grades : Destination("grades", "Noten", Icons.Filled.Grade)
    data object Learnweb : Destination("learnweb", "Learnweb", Icons.Outlined.School)
    // Spotlight-Suche: kein Tab-Ziel (würde sonst die Bottom-Bar voll machen) —
    // wird über das Such-Icon im HomeHeader und das `Destination.all`-Drawer-Menü
    // angesteuert.
    data object Search : Destination("search", "Suche", Icons.Filled.Search)

    // Sub-Action der E-Mail-Sicht — kein Tab-Ziel, daher nicht in defaultPrimary/secondary.
    data object EmailCompose : Destination("email/compose", "Verfassen", Icons.Filled.Edit)

    object MovieDetail {
        const val ROUTE_PATTERN = "movie-detail/{filmId}/{sessionId}"
        fun route(filmId: String, sessionId: String): String = "movie-detail/$filmId/$sessionId"
    }

    /** Dateien eines Learnweb-Kurses (aus dem Learnweb-Bereich oder dem Kurs-Detail). */
    object LearnwebFiles {
        const val ROUTE_PATTERN = "learnweb-files/{courseKey}"
        fun route(courseKey: String): String = "learnweb-files/${android.net.Uri.encode(courseKey)}"
    }

    object SportDetail {
        const val ROUTE_PATTERN = "sport-detail/{slotId}"
        fun route(slotId: Long): String = "sport-detail/$slotId"
    }

    object NavSettings {
        const val ROUTE = "settings/nav"
    }

    object HomeSettings {
        const val ROUTE = "settings/home"
    }

    object QuickAccessSettings {
        const val ROUTE = "settings/quick-access"
    }

    object AccountSettings {
        const val ROUTE = "settings/account"
    }

    object SyncSettings {
        const val ROUTE = "settings/sync"
    }

    object MailSettings {
        const val ROUTE = "settings/mail"
    }

    object AppearanceSettings {
        const val ROUTE = "settings/appearance"
    }

    object RemindersSettings {
        const val ROUTE = "settings/reminders"
    }

    /** Vorlesungs-Mitteilungen je Kurs (Live-Anzeige, Erinnerung), aus „Erinnerungen & Push". */
    object LectureNotificationSettings {
        const val ROUTE = "settings/reminders/lectures"
    }

    object MensaSettings {
        const val ROUTE = "settings/mensa"
    }

    /** App-Updates aus GitHub Releases, auch Ziel der Update-Mitteilung. */
    object AppUpdateSettings {
        const val ROUTE = "settings/updates"
    }

    object MensaCard {
        const val ROUTE = "mensa-card"
    }

    companion object {
        // Die Listen sind `by lazy`: Wird ein Unterobjekt (z.B. `Destination.Grades`) vor
        // der Basisklasse geladen, läuft dieser Companion-Initialisierer, während das
        // Unterobjekt selbst noch nicht fertig ist. Eine sofort gebaute Liste enthielte
        // dann `null` an seiner Stelle. Lazy baut die Listen erst beim ersten Zugriff.

        // Default Primary-Tabs, der User kann sie via NavSettings überschreiben.
        val defaultPrimary: List<Destination> by lazy { listOf(Home, Calendar, Mensa, Courses, Email) }

        // Settings reachable via Home-Quicktile/Cog; Movies via Home-Teaser; Bib Stub bis Phase 3.
        @Deprecated("Use NavTabsViewModel.tabs for the user-configurable list")
        val primary: List<Destination> get() = defaultPrimary
        // Reihenfolge im Drawer/Schnellzugriff: User-Anchor-Items zuerst (Profile,
        // Settings, Notifications, Search), dann Feature-Tabs, About ganz unten.
        val secondary: List<Destination> by lazy {
            listOf(
                Profile, Settings, Notifications, Search,
                Movies, Bib, Rooms, Lecturers, Todos, Sport, Exams, Grades, Learnweb,
                About
            )
        }
        val all: List<Destination> by lazy { defaultPrimary + secondary }

        fun fromRoute(route: String?): Destination? = when (route) {
            Home.route -> Home
            Calendar.route -> Calendar
            Mensa.route -> Mensa
            Movies.route -> Movies
            Courses.route -> Courses
            Bib.route -> Bib
            Rooms.route -> Rooms
            Lecturers.route -> Lecturers
            Email.route -> Email
            Todos.route -> Todos
            Settings.route -> Settings
            About.route -> About
            Profile.route -> Profile
            Notifications.route -> Notifications
            Sport.route -> Sport
            Exams.route -> Exams
            Grades.route -> Grades
            Learnweb.route -> Learnweb
            Search.route -> Search
            else -> null
        }
    }
}
