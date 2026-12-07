package de.transio.hiuni.feature.rooms.data

/**
 * Ein Raum aus einer LSF-Ortsangabe wie
 * `Gebäude C (Samelson-Campus) - SC.C.2.13 (Seminarraum)`.
 *
 * @property inRoomFinder Der Raumfinder zeigt diesen Raum (bekannter Campus und
 *   Lernraum nach [LsfRoomListParser.isStudyRoom]). Nur dann lohnt ein Sprung dorthin.
 */
data class RoomRef(
    val code: String,
    val type: String,
    val campus: Campus?
) {
    val inRoomFinder: Boolean
        get() = campus != null && LsfRoomListParser.isStudyRoom(if (type.isBlank()) code else "$code ($type)")
}

object RoomLocation {

    /** `null`, wenn die Angabe leer ist. Ohne " - " gilt der ganze Text als Raum. */
    fun parse(location: String?): RoomRef? {
        val text = location?.replace(' ', ' ')?.replace(Regex("\\s+"), " ")?.trim()
            ?.takeIf { it.isNotEmpty() } ?: return null
        val roomPart = text.substringAfterLast(" - ").trim()
        val open = roomPart.indexOf(" (")
        val close = roomPart.lastIndexOf(')')
        val (code, type) = if (open > 0 && close > open) {
            roomPart.substring(0, open).trim() to roomPart.substring(open + 2, close).trim()
        } else {
            roomPart to ""
        }
        if (code.isEmpty()) return null
        return RoomRef(code = code, type = type, campus = Campus.fromPrefix(code.substringBefore('.')))
    }
}
