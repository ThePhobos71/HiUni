package de.transio.hiuni.feature.lecturers.data

import org.jsoup.Jsoup
import org.jsoup.nodes.Element

private val PID = Regex("""personal\.pid=(\d+)""")
private val PUBLISH_ID = Regex("""publishid=(\d+)""")
private const val TOO_MANY_MARKER = "mehr als 300 Ergebnisse"

private fun String.squash(): String = replace(' ', ' ').replace(Regex("\\s+"), " ").trim()

/**
 * Öffentliche LSF-Personensuche (`state=wsearchv&search=7`).
 *
 * Beobachtetes Markup (2026-12-07): je Person ein Block `div.erg_list_entry` mit
 * Label "Name:" und einem Link `a[title=Mehr Informationen][href*=personal.pid=]`
 * (Text: Titel, Vorname, Nachname auf mehreren Zeilen), danach optional ein Block
 * "Funktion:" (`Professor*innen  -  Abt. ...`). Blöcke trennt `hr.erg_list_line`.
 * Kontaktdaten werden bewusst nicht gelesen.
 */
object LsfPersonSearchParser {

    fun parse(html: String): PersonSearchResult {
        if (TOO_MANY_MARKER in html) return PersonSearchResult(emptyList(), tooMany = true)
        val doc = Jsoup.parse(html)
        val persons = mutableListOf<LsfPerson>()
        var current: LsfPerson? = null
        var functionSeen = false
        for (entry in doc.select("div.erg_list_entry")) {
            val label = entry.selectFirst("div.erg_list_label")?.text()?.squash().orEmpty()
            when {
                label.startsWith("Name") -> {
                    current?.let(persons::add)
                    functionSeen = false
                    val link = entry.selectFirst("a[href*=personal.pid=]")
                    val pid = link?.attr("href")?.let { PID.find(it)?.groupValues?.get(1)?.toIntOrNull() }
                    val name = link?.text()?.squash().orEmpty()
                    current = if (pid != null && name.isNotEmpty()) LsfPerson(pid, name) else null
                }
                label.startsWith("Funktion") && current != null && !functionSeen -> {
                    functionSeen = true
                    current = current.copy(function = functionText(entry))
                }
            }
        }
        current?.let(persons::add)
        return PersonSearchResult(persons.distinctBy { it.pid })
    }

    /** `Professor*innen  -   Abt. X` wird zu `Professor*innen, Abt. X`. */
    private fun functionText(entry: Element): String? {
        val copy = entry.clone()
        copy.select("div.erg_list_label").remove()
        return copy.text().squash()
            .split(" - ")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(", ")
            .takeIf { it.isNotEmpty() }
    }
}

/**
 * Veranstaltungssuche nach Person und Semester (`state=wsearchv&search=1`,
 * `personal.pid`, `veranstaltung.semester`). Tabelle "Übersicht über alle
 * Veranstaltungen": Nummer, Titel-Zelle (Link `publishSubDir=veranstaltung` plus Links
 * auf alle Lehrenden), Art, Aktion und ohne Semesterfilter das Semester.
 */
object LsfLecturerCourseListParser {

    fun parse(html: String): CourseListResult {
        if (TOO_MANY_MARKER in html) return CourseListResult(emptyList(), tooMany = true)
        val doc = Jsoup.parse(html)
        val table = doc.selectFirst("table[summary=\"Übersicht über alle Veranstaltungen\"]")
            ?: return CourseListResult(emptyList())
        val courses = table.select("tr").mapNotNull { row ->
            val cells = row.select("td")
            if (cells.size < 3) return@mapNotNull null
            val link = cells[1].selectFirst("a[href*=publishSubDir=veranstaltung]") ?: return@mapNotNull null
            val id = PUBLISH_ID.find(link.attr("href"))?.groupValues?.get(1)?.toLongOrNull()
                ?: return@mapNotNull null
            val pids = cells[1].select("a[href*=personal.pid=]")
                .mapNotNull { PID.find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull() }
                .toSet()
            LecturerCourse(
                publishId = id,
                title = link.text().squash(),
                type = cells[2].text().squash().takeIf { it.isNotEmpty() },
                lecturerPids = pids
            )
        }
        return CourseListResult(courses.distinctBy { it.publishId })
    }
}

/**
 * Termin-Tabellen der Veranstaltungs-Detailseite ("Übersicht über alle
 * Veranstaltungstermine", je Gruppe eine). Die Caption trägt den Gruppen-iCal
 * (`moduleCall=iCalendarGruppe`), jede Zeile ihren Termin-iCal mit der Termin-ID
 * (`publishid=...&moduleCall=iCalendar`). Die Spalte "Lehrperson" wird über die
 * Kopfzeile gefunden.
 */
object LsfCourseTermsParser {

    fun parse(html: String): List<CourseTermGroup> {
        val doc = Jsoup.parse(html)
        return doc.select("table[summary=\"Übersicht über alle Veranstaltungstermine\"]").mapNotNull { table ->
            val icsUrl = table.selectFirst("caption a[href*=iCalendarGruppe]")?.attr("href")
                ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val headers = table.select("tr").firstOrNull { it.select("th").isNotEmpty() }
                ?.select("th")?.map { it.text().squash() }.orEmpty()
            val lecturerColumn = headers.indexOfFirst { it.startsWith("Lehrperson") }
            val terms = table.select("tr").mapNotNull { row ->
                val cells = row.select("td")
                if (cells.isEmpty()) return@mapNotNull null
                val terminId = row.select("a[href]")
                    .map { it.attr("href") }
                    .firstOrNull { "moduleCall=iCalendar&" in it || it.endsWith("moduleCall=iCalendar") }
                    ?.let { PUBLISH_ID.find(it)?.groupValues?.get(1) }
                val pids = cells.getOrNull(lecturerColumn)
                    ?.select("a[href*=personal.pid=]")
                    ?.mapNotNull { PID.find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull() }
                    ?.toSet()
                    .orEmpty()
                CourseTermRow(terminId = terminId, lecturerPids = pids)
            }
            CourseTermGroup(icsUrl = icsUrl, terms = terms)
        }
    }
}
