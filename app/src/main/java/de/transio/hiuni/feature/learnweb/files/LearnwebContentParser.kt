package de.transio.hiuni.feature.learnweb.files

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

/** Inhalt einer Learnweb-Kursseite, soweit er Dateien betrifft. */
data class ParsedCourseContent(
    /** Nur Abschnitte mit mindestens einer Datei, in Seitenreihenfolge. */
    val sections: List<ParsedSection>,
    /** Andere Inhalte (Foren, Links, Textseiten, Aufgaben, ...), die nur im Browser gehen. */
    val otherCount: Int,
    /**
     * Links auf Einzelabschnitte, falls die Seite nur Zusammenfassungen zeigt
     * (ein Abschnitt pro Seite). Sonst leer.
     */
    val sectionPageUrls: List<String> = emptyList()
)

data class ParsedSection(val name: String, val items: List<ParsedItem>)

sealed interface ParsedItem {
    val name: String
    val url: String
}

/** Einzeldatei (`mod/resource`). [typeKey] ist der Moodle-Symbolname (pdf, document, ...). */
data class ParsedResource(
    val cmId: Long,
    override val name: String,
    val typeKey: String?,
    override val url: String
) : ParsedItem

/** Ordner (`mod/folder`). [inlineFiles] ist gesetzt, wenn der Ordner seine Dateien direkt auf der Kursseite zeigt. */
data class ParsedFolder(
    val cmId: Long,
    override val name: String,
    override val url: String,
    val inlineFiles: List<ParsedFolderFile>? = null
) : ParsedItem

/** Direkt verlinkte Datei (`pluginfile.php`), zum Beispiel in einem Textfeld. */
data class ParsedEmbedded(
    override val name: String,
    val typeKey: String?,
    override val url: String
) : ParsedItem

/** Datei in einem Ordner. [path] ist eindeutig im Ordner (Unterordner/Name). */
data class ParsedFolderFile(
    val path: String,
    val name: String,
    val subfolder: String,
    val typeKey: String?,
    val url: String
)

/**
 * Liest Learnweb-Seiten (Moodle 4) nach festen Linkmustern statt nach Layout:
 * Einzeldatei `mod/resource/view.php?id=`, Ordner `mod/folder/view.php?id=`,
 * eingebettete Datei `pluginfile.php/...`. Am echten Learnweb geprüft: alle
 * Abschnitte stehen vollständig in der Seite (`li.section`), dieselben Links
 * stehen ein zweites Mal im Kursindex am Rand, deshalb zählt nur der Hauptbereich.
 */
object LearnwebContentParser {

    const val FALLBACK_SECTION = "Allgemein"

    fun parseCoursePage(html: String, pageUrl: String): ParsedCourseContent {
        val main = mainRegion(Jsoup.parse(html, pageUrl))
        val sectionElements = main.select("li.section, li.course-section").distinct()
        if (sectionElements.isEmpty()) return parseWithoutSections(main)

        val seen = HashSet<String>()
        var otherCount = 0
        var activityCount = 0
        val sections = sectionElements.mapNotNull { section ->
            val items = mutableListOf<ParsedItem>()
            val activities = section.select("li.activity")
                .filter { it.closest("li.section, li.course-section") == section }
            activityCount += activities.size
            for (activity in activities) {
                when {
                    activity.hasClass("modtype_resource") || activity.selectFirst(RESOURCE_LINK) != null &&
                        !activity.hasClass("modtype_label") -> resourceOf(activity)?.let { items.addIfNew(it, seen) }
                    activity.hasClass("modtype_folder") || activity.selectFirst(FOLDER_LINK) != null &&
                        !activity.hasClass("modtype_label") -> folderOf(activity)?.let { items.addIfNew(it, seen) }
                    else -> {
                        val embedded = embeddedIn(activity)
                        embedded.forEach { items.addIfNew(it, seen) }
                        if (!activity.hasClass("modtype_label")) otherCount++
                    }
                }
            }
            // Datei-Links in der Abschnittsbeschreibung (außerhalb der Aktivitäten).
            section.select(PLUGINFILE_LINK)
                .filter { it.closest("li.activity") == null && it.closest("li.section, li.course-section") == section }
                .mapNotNull(::embeddedOf)
                .forEach { items.addIfNew(it, seen) }
            if (items.isEmpty()) null else ParsedSection(sectionName(section), items)
        }

        val sectionPages = if (activityCount == 0 && sections.isEmpty()) {
            sectionElements.flatMap { it.select(SECTION_PAGE_LINK) }
                .map { it.absUrl("href") }
                .filter { it.isNotBlank() }
                .distinct()
        } else emptyList()

        return ParsedCourseContent(sections, otherCount, sectionPages)
    }

    /** Dateien einer Ordnerseite. Doppelte Links (Baum und Liste) zählen einmal. */
    fun parseFolderPage(html: String, pageUrl: String): List<ParsedFolderFile> {
        val main = mainRegion(Jsoup.parse(html, pageUrl))
        return folderFilesIn(main)
    }

    /**
     * Findet auf einer Zwischenseite einer Ressource (Moodle zeigt sie statt der
     * Datei, etwa bei "Klicken Sie auf den Link") die eigentliche Datei.
     */
    fun findFileLinkInResourcePage(html: String, pageUrl: String): String? {
        val main = mainRegion(Jsoup.parse(html, pageUrl))
        val candidates = sequenceOf(
            main.select(".resourceworkaround a[href*=pluginfile.php]").map { it.absUrl("href") },
            main.select("object[data*=pluginfile.php]").map { it.absUrl("data") },
            main.select("iframe[src*=pluginfile.php], embed[src*=pluginfile.php]").map { it.absUrl("src") },
            main.select("a[href*=pluginfile.php][href*=/mod_resource/]").map { it.absUrl("href") },
            main.select("img[src*=pluginfile.php][src*=/mod_resource/]").map { it.absUrl("src") }
        )
        return candidates.flatten().firstOrNull { it.isNotBlank() }
    }

    /** Revisionsnummer aus einem Datei-Link `.../mod_resource/content/<rev>/...`, sonst null. */
    fun revisionOf(url: String): String? = REVISION_REGEX.find(url)?.groupValues?.get(1)

    /** Dateiname (dekodiert) aus dem letzten Pfadteil eines Links. */
    fun fileNameOf(url: String): String =
        decodedPath(url).substringAfterLast('/').trim()

    // ---- intern ------------------------------------------------------------

    private fun parseWithoutSections(main: Element): ParsedCourseContent {
        val seen = HashSet<String>()
        val items = mutableListOf<ParsedItem>()
        for (link in main.select("$RESOURCE_LINK, $FOLDER_LINK, $PLUGINFILE_LINK")) {
            val href = link.absUrl("href")
            val item: ParsedItem? = when {
                href.contains("/mod/resource/view.php") -> cmIdOf(href)?.let {
                    ParsedResource(it, link.text().trim().ifBlank { "Datei" }, null, stripFragment(href))
                }
                href.contains("/mod/folder/view.php") -> cmIdOf(href)?.let {
                    ParsedFolder(it, link.text().trim().ifBlank { "Ordner" }, stripFragment(href))
                }
                else -> embeddedOf(link)
            }
            item?.let { items.addIfNew(it, seen) }
        }
        val sections = if (items.isEmpty()) emptyList() else listOf(ParsedSection(FALLBACK_SECTION, items))
        return ParsedCourseContent(sections, otherCount = 0)
    }

    private fun resourceOf(activity: Element): ParsedResource? {
        val link = activity.selectFirst(RESOURCE_LINK) ?: return null
        val href = link.absUrl("href")
        val cmId = cmIdOf(href) ?: return null
        return ParsedResource(cmId, activityName(activity, link), iconType(activity), stripFragment(href))
    }

    private fun folderOf(activity: Element): ParsedFolder? {
        val link = activity.selectFirst(FOLDER_LINK) ?: return null
        val href = link.absUrl("href")
        val cmId = cmIdOf(href) ?: return null
        val inline = folderFilesIn(activity).takeIf { it.isNotEmpty() }
        return ParsedFolder(cmId, activityName(activity, link), stripFragment(href), inline)
    }

    private fun embeddedIn(activity: Element): List<ParsedEmbedded> =
        activity.select(PLUGINFILE_LINK).mapNotNull(::embeddedOf)

    private fun embeddedOf(link: Element): ParsedEmbedded? {
        val url = stripQuery(link.absUrl("href"))
        val name = fileNameOf(url).ifBlank { return null }
        return ParsedEmbedded(name, LearnwebFileTypes.typeKeyForName(name), url)
    }

    private fun folderFilesIn(root: Element): List<ParsedFolderFile> {
        val seen = HashSet<String>()
        return root.select("a[href*=pluginfile.php][href*=/mod_folder/content/]").mapNotNull { link ->
            val url = stripQuery(link.absUrl("href"))
            val path = decodedPath(url).substringAfter("/mod_folder/content/", "")
                .substringAfter('/', "")
                .trim('/')
            if (path.isBlank() || !seen.add(path)) return@mapNotNull null
            val name = path.substringAfterLast('/')
            val subfolder = if (path.contains('/')) path.substringBeforeLast('/') else ""
            ParsedFolderFile(path, name, subfolder, LearnwebFileTypes.typeKeyForName(name), url)
        }
    }

    private fun activityName(activity: Element, link: Element): String {
        activity.selectFirst("[data-activityname]")?.attr("data-activityname")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }
        val instance = (link.selectFirst(".instancename") ?: link).clone()
        instance.select(".accesshide, .visually-hidden, .sr-only").remove()
        return instance.text().trim().ifBlank { "Datei" }
    }

    private fun iconType(activity: Element): String? {
        val src = activity.selectFirst("img.activityicon, img.iconlarge, .activityiconcontainer img, img")
            ?.attr("src").orEmpty()
        return ICON_TYPE_REGEX.find(src)?.groupValues?.get(1)
    }

    private fun sectionName(section: Element): String =
        section.selectFirst(".sectionname, h3, h2")?.text()?.trim()
            ?.takeIf { it.isNotBlank() } ?: FALLBACK_SECTION

    private fun mainRegion(doc: Document): Element {
        // Nicht klonen: ein Klon verliert die Basis-URL, absUrl() wäre dann leer.
        doc.select("#courseindex, .courseindex, .drawer, .langmenu, nav").remove()
        return doc.selectFirst("#region-main") ?: doc.selectFirst("[role=main]") ?: doc.body()
    }

    private fun MutableList<ParsedItem>.addIfNew(item: ParsedItem, seen: MutableSet<String>) {
        val key = when (item) {
            is ParsedResource -> "r${item.cmId}"
            is ParsedFolder -> "f${item.cmId}"
            is ParsedEmbedded -> "e${item.url}"
        }
        if (seen.add(key)) add(item)
    }

    private fun cmIdOf(href: String): Long? = CM_ID_REGEX.find(href)?.groupValues?.get(1)?.toLongOrNull()

    private fun stripQuery(url: String): String = url.substringBefore('#').substringBefore('?')

    private fun stripFragment(url: String): String = url.substringBefore('#')

    private fun decodedPath(url: String): String =
        runCatching { URI(stripQuery(url)).path }.getOrNull() ?: stripQuery(url)

    private const val RESOURCE_LINK = "a[href*=/mod/resource/view.php]"
    private const val FOLDER_LINK = "a[href*=/mod/folder/view.php]"
    private const val PLUGINFILE_LINK = "a[href*=pluginfile.php]"
    private const val SECTION_PAGE_LINK = "a[href*=course/section.php], a[href*=course/view.php][href*=section=]"

    private val CM_ID_REGEX = Regex("""[?&]id=(\d+)""")
    private val ICON_TYPE_REGEX = Regex("""/f/([a-z0-9_-]+)""")
    private val REVISION_REGEX = Regex("""/mod_resource/content/(\d+)/""")
}
