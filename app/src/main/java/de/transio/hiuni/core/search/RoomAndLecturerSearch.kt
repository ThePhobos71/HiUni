package de.transio.hiuni.core.search

import de.transio.hiuni.feature.rooms.data.LsfRoom

/**
 * Raumsuche der Spotlight-Suche über die zwischengespeicherte Raumliste (nur Räume,
 * die der Raumfinder zeigt). Rein und ohne Netz: jeder Token muss in Code, Raumart
 * oder Campus vorkommen; Codes auch ohne Punkte und Leerzeichen ("scb037").
 * Reihenfolge: exakter Code, dann Codes mit diesem Anfang, dann alphabetisch.
 */
object RoomSearch {

    fun search(rooms: List<LsfRoom>, query: String, limit: Int = GlobalSearchRepository.MAX_PER_CATEGORY): List<LsfRoom> {
        val tokens = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        val whole = query.trim().lowercase()
        return rooms
            .filter { room -> matches(room, tokens) }
            .sortedWith(
                compareBy<LsfRoom> { room ->
                    val code = room.code.lowercase()
                    when {
                        code == whole || compact(code) == compact(whole) -> 0
                        code.startsWith(whole) -> 1
                        else -> 2
                    }
                }.thenBy { it.code }
            )
            .take(limit)
    }

    private fun matches(room: LsfRoom, tokens: List<String>): Boolean {
        val hay = "${room.code} ${room.type} ${room.campus.label}".lowercase()
        val compactCode = compact(room.code.lowercase())
        return tokens.all { token -> token in hay || compact(token).let { it.isNotEmpty() && it in compactCode } }
    }

    private fun compact(text: String): String = text.filterNot { it == '.' || it.isWhitespace() }
}

/** Lehrende in der Spotlight-Suche: bekannte Namen aus den eigenen Kursen plus LSF-Angebot. */
object LecturerSearch {

    /** Ab so vielen Zeichen bietet die Suche "Lehrende im LSF suchen" an. */
    const val MIN_LSF_QUERY = 3

    /** Bekannte Namen (z.B. `CourseEntity.professor`), die alle Tokens enthalten, dedupliziert. */
    fun known(names: List<String>, query: String, limit: Int = GlobalSearchRepository.MAX_PER_CATEGORY): List<String> {
        val tokens = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        return names.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .filter { name -> tokens.all { it in name.lowercase() } }
            .sorted()
            .take(limit)
            .toList()
    }

    /** Nachname für die LSF-Personensuche: Teil vor dem Komma bzw. letztes Wort. */
    fun surnameOf(name: String): String {
        val trimmed = name.trim()
        if (',' in trimmed) return trimmed.substringBefore(',').trim()
        return trimmed.split(Regex("\\s+")).last()
    }

    /** Eingabe, für die der Eintrag "Lehrende im LSF suchen" erscheint, sonst `null`. */
    fun lsfQueryFor(query: String): String? =
        query.trim().takeIf { it.length >= MIN_LSF_QUERY && it.none(Char::isDigit) }
}
