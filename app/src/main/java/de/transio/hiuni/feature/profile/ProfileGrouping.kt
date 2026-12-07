package de.transio.hiuni.feature.profile

import de.transio.hiuni.navigation.Destination

/** Abschnitte der Profilseite in fester Reihenfolge. */
enum class ProfileGroup(val label: String) {
    STUDIUM("Studium"),
    CAMPUS("Campus"),
    FREIZEIT("Freizeit"),
    APP("App"),

    /** Auffang für Ziele ohne Zuordnung, damit ein neues Ziel nie stillschweigend fehlt. */
    WEITERE("Weitere")
}

/** Ein Abschnitt mit seinen Zielen, noch ohne Info-Texte. */
data class ProfileGroupSection(val group: ProfileGroup, val destinations: List<Destination>)

/**
 * Ordnet die Navigationsziele den Abschnitten der Profilseite zu.
 *
 * Reine Funktion ohne Android-Bezug, damit sie im JVM-Test vollständig geprüft
 * werden kann. Die Zuordnung läuft über die Route: ein Ziel, das hier fehlt, landet
 * in [ProfileGroup.WEITERE].
 */
object ProfileGrouping {

    // Muss vor `order` stehen: Wer zuerst ein Unterobjekt wie `Destination.Grades`
    // anfasst, startet die Initialisierung von `Destination` mittendrin, und
    // `Destination.all` enthält dann `null` statt dieses Objekts. Über den Companion
    // zuerst die Basisklasse zu laden, vermeidet das.
    @Suppress("unused")
    private val initDestinationsFirst = Destination.all

    /**
     * Gruppen mit ihren Routen in Anzeigereihenfolge. Innerhalb einer Gruppe stehen
     * zuerst die Ziele aus der Skizze, danach die, die meist schon in der unteren
     * Leiste liegen (Kurse, Kalender, E-Mail, Mensa).
     */
    private val order: Map<ProfileGroup, List<String>> = mapOf(
        ProfileGroup.STUDIUM to listOf(
            Destination.Grades.route,
            Destination.Exams.route,
            Destination.Learnweb.route,
            Destination.Todos.route,
            Destination.Courses.route,
            Destination.Calendar.route,
            Destination.Email.route
        ),
        ProfileGroup.CAMPUS to listOf(
            Destination.Bib.route,
            Destination.Rooms.route,
            Destination.Lecturers.route,
            Destination.Mensa.route
        ),
        ProfileGroup.FREIZEIT to listOf(
            Destination.Sport.route,
            Destination.Movies.route
        ),
        ProfileGroup.APP to listOf(
            Destination.Notifications.route,
            Destination.Search.route,
            Destination.Settings.route,
            Destination.About.route
        )
    )

    /** Ziele, die auf der Profilseite nie erscheinen. */
    private val excluded = setOf(Destination.Home.route, Destination.Profile.route)

    /** Bleibt sichtbar, auch wenn es in der unteren Leiste liegt. */
    private val alwaysShown = setOf(Destination.Settings.route)

    fun groupOf(destination: Destination): ProfileGroup =
        order.entries.firstOrNull { destination.route in it.value }?.key ?: ProfileGroup.WEITERE

    /**
     * Abschnitte für [destinations] (in der Regel `Destination.all`). Ziele aus
     * [barRoutes] fallen weg, außer Einstellungen; Home und Profil fallen immer weg;
     * leere Abschnitte erscheinen nicht.
     */
    fun sections(
        destinations: List<Destination>,
        barRoutes: Set<String>
    ): List<ProfileGroupSection> {
        val visible = destinations
            .distinctBy { it.route }
            .filter { it.route !in excluded }
            .filter { it.route !in barRoutes || it.route in alwaysShown }
        return ProfileGroup.entries.mapNotNull { group ->
            val members = if (group == ProfileGroup.WEITERE) {
                visible.filter { groupOf(it) == ProfileGroup.WEITERE }
            } else {
                val routes = order.getValue(group)
                visible.filter { it.route in routes }.sortedBy { routes.indexOf(it.route) }
            }
            members.takeIf { it.isNotEmpty() }?.let { ProfileGroupSection(group, it) }
        }
    }
}
