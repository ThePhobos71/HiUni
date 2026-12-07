package de.transio.hiuni.feature.rooms.data

import kotlinx.serialization.Serializable
import java.time.LocalDate

/**
 * Standorte, die der Raumfinder anbietet. Der Campus steckt im Präfix des
 * LSF-Raumnamens (`SC.A.0.09` liegt am Samelsonplatz). Das Leesterhaus (`WL`)
 * fehlt bewusst: dort gibt es nur Musik-Übungsräume der Musikschule.
 */
enum class Campus(val prefix: String, val label: String) {
    SAMELSON("SC", "Samelsonplatz"),
    HAUPTCAMPUS("HC", "Hauptcampus"),
    BUEHLER("BC", "Bühler-Campus"),
    KULTURCAMPUS("KC", "Kulturcampus"),
    SCHUETZENALLEE("SH", "Schützenallee");

    companion object {
        fun fromPrefix(prefix: String): Campus? = entries.firstOrNull { it.prefix == prefix }
        fun fromName(name: String?): Campus? = entries.firstOrNull { it.name == name }
    }
}

/**
 * Ein Raum aus der LSF-Raumliste.
 *
 * @property rgid  LSF-Raum-ID (`raum.rgid`), Schlüssel für den Wochenplan.
 * @property code  Raumname wie `SC.A.0.09` oder `HC.E.0.Hörsaal 3`.
 * @property type  Raumart wie `Großer Seminarraum` oder `Hörsaal`.
 */
@Serializable
data class LsfRoom(
    val rgid: Int,
    val code: String,
    val type: String,
    val campus: Campus
)

/**
 * Belegte Zeitspanne eines Tages in Minuten ab Mitternacht, halboffen
 * `[startMinute, endMinute)`. `endMinute` darf 1440 sein (bis Tagesende).
 */
@Serializable
data class BusySpan(val startMinute: Int, val endMinute: Int)

/** Belegung eines Raums an einem Tag, Eingang der Frei/Belegt-Logik. */
data class RoomDay(
    val room: LsfRoom,
    val busy: List<BusySpan>
)

/**
 * Belegung eines Raums für eine ganze Kalenderwoche.
 *
 * @property days Belegte Spannen je Tag (`yyyy-MM-dd`). Tage ohne Eintrag sind frei;
 *                das gilt nur innerhalb der Woche, zu der der Eintrag gehört.
 */
@Serializable
data class RoomWeek(
    val room: LsfRoom,
    val days: Map<String, List<BusySpan>>
)

/**
 * Zwischengespeicherter Stand eines Campus für eine ISO-Kalenderwoche.
 *
 * Ein Abruf des LSF-Wochenplans liefert die Termine aller Tage dieser Woche (geprüft
 * am 2026-12-07, auch Samstag und Sonntag), deshalb wird immer die ganze Woche
 * gespeichert. Gültig ist der Stand nur an dem Tag, an dem er geladen wurde.
 *
 * @property weekStart  Montag der Woche, `yyyy-MM-dd`.
 * @property loadedOn   Tag des Abrufs, `yyyy-MM-dd`; nach Mitternacht ist der Stand alt.
 * @property fetchedAt  Abrufzeit (Epoch-Millis) für die Anzeige "Stand 13:42".
 * @property rooms      Erfolgreich geladene Räume.
 * @property missing    Räume, deren Plan nicht geladen werden konnte.
 */
@Serializable
data class WeekSnapshot(
    val campus: Campus,
    val weekStart: String,
    val loadedOn: String,
    val fetchedAt: Long,
    val rooms: List<RoomWeek>,
    val missing: List<LsfRoom> = emptyList()
) {
    /** Liegt [date] in dieser Woche? */
    fun covers(date: LocalDate): Boolean {
        val start = LocalDate.parse(weekStart)
        return !date.isBefore(start) && date.isBefore(start.plusDays(7))
    }

    /** Belegung aller geladenen Räume an [date], `null` außerhalb der Woche (nie "frei" raten). */
    fun roomsOn(date: LocalDate): List<RoomDay>? {
        if (!covers(date)) return null
        val key = date.toString()
        return rooms.map { RoomDay(it.room, it.days[key].orEmpty()) }
    }
}

/**
 * Alle heute geladenen Wochen eines Campus, gespeichert unter `rooms_snapshot_<CAMPUS>`.
 * [weeks] ist bewusst ohne Vorgabewert: Ein Stand im früheren Format (ein Tag statt
 * Wochen) lässt sich so nicht lesen und wird verworfen.
 */
@Serializable
data class CampusWeeks(
    val campus: Campus,
    val weeks: List<WeekSnapshot>
)

/** Raumliste (nur Raumfinder-Räume) mit Abrufzeit, Grundlage der Raumsuche in Spotlight. */
@Serializable
data class RoomListCache(
    val fetchedAt: Long,
    val rooms: List<LsfRoom>
)
