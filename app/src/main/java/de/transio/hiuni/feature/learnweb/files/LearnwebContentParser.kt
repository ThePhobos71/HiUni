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
        val base = instanceBase(pageUrl) ?: return ParsedCourseContent(emptyList(), 0)
        val own: (String) -> Boolean = { isOwnUrl(it, base) }
        val sectionElements = main.select("li.section, li.course-section").distinct()
        if (sectionElements.isEmpty()) return parseWithoutSections(main, own)

        val seen = HashSet<String>()
        var otherCount = 0
        var activityCount = 0
        val sections = sectionElements.mapNotNull { section ->
            val items = mutableListOf<ParsedItem>()
            val activities = section.select("li.activity")
                .filter { it.closest("li.section, li.course-section") == section }
            activityCount += activities.size
            for (activity in activities) {
                val isLabel = activity.hasClass("modtype_label")
                when {
                    !isLabel && (activity.hasClass("modtype_resource") || activity.selectFirst(RESOURCE_LINK) != null) -> {
                        val resource = resourceOf(activity, own)
                        if (resource != null) items.addIfNew(resource, seen) else otherCount++
                    }
                    !isLabel && (activity.hasClass("modtype_folder") || activity.selectFirst(FOLDER_LINK) != null) -> {
                        val folder = folderOf(activity, own)
                        if (folder != null) items.addIfNew(folder, seen) else otherCount++
                    }
                    else -> {
                        val links = activity.select(PLUGINFILE_LINK)
                        links.filter { own(it.absUrl("href")) }.mapNotNull(::embeddedOf).forEach { items.addIfNew(it, seen) }
                        // Fremde Datei-Links gehen nur im Browser.
                        otherCount += links.count { !own(it.absUrl("href")) }
                        if (!isLabel) otherCount++
                    }
                }
            }
            // Datei-Links in der Abschnittsbeschreibung (außerhalb der Aktivitäten).
            val summaryLinks = section.select(PLUGINFILE_LINK)
                .filter { it.closest("li.activity") == null && it.closest("li.section, li.course-section") == section }
            summaryLinks.filter { own(it.absUrl("href")) }.mapNotNull(::embeddedOf).forEach { items.addIfNew(it, seen) }
            otherCount += summaryLinks.count { !own(it.absUrl("href")) }
            if (items.isEmpty()) null else ParsedSection(sectionName(section), items)
        }

        val sectionPages = if (activityCount == 0 && sections.isEmpty()) {
            sectionElements.flatMap { it.select(SECTION_PAGE_LINK) }
                .map { it.absUrl("href") }
                .filter { it.isNotBlank() && own(it) }
                .distinct()
        } else emptyList()

        return ParsedCourseContent(sections, otherCount, sectionPages)
    }

    /** Dateien einer Ordnerseite. Doppelte Links (Baum und Liste) zählen einmal. */
    fun parseFolderPage(html: String, pageUrl: String): List<ParsedFolderFile> {
        val main = mainRegion(Jsoup.parse(html, pageUrl))
        val base = instanceBase(pageUrl) ?: return emptyList()
        return folderFilesIn(main) { isOwnUrl(it, base) }
    }

    /**
     * Findet auf einer Zwischenseite einer Ressource (Moodle zeigt sie statt der
     * Datei, etwa bei "Klicken Sie auf den Link") die eigentliche Datei.
     */
    fun findFileLinkInResourcePage(html: String, pageUrl: String): String? {
        val main = mainRegion(Jsoup.parse(html, pageUrl))
        val base = instanceBase(pageUrl) ?: return null
        val candidates = sequenceOf(
            main.select(".resourceworkaround a[href*=pluginfile.php]").map { it.absUrl("href") },
            main.select("object[data*=pluginfile.php]").map { it.absUrl("data") },
            main.select("iframe[src*=pluginfile.php], embed[src*=pluginfile.php]").map { it.absUrl("src") },
            main.select("a[href*=pluginfile.php][href*=/mod_resource/]").map { it.absUrl("href") },
            main.select("img[src*=pluginfile.php][src*=/mod_resource/]").map { it.absUrl("src") }
        )
        return candidates.flatten().firstOrNull { it.isNotBlank() && isOwnUrl(it, base) }
    }

    /**
     * Basis der Learnweb-Instanz einer Seite, etwa `https://host/learnweb2026`:
     * alles vor `/course/`, `/mod/`, `/pluginfile.php` oder `/login/`. Null, wenn
     * die URL keinem dieser Muster folgt.
     */
    fun instanceBase(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.rawPath ?: return null
        val cut = INSTANCE_MARKERS.mapNotNull { m -> path.indexOf(m).takeIf { it >= 0 } }.minOrNull() ?: return null
        val port = if (uri.port >= 0) ":${uri.port}" else ""
        return "$scheme://$host$port${path.substring(0, cut)}"
    }

    /**
     * Gehört [url] zur Instanz [base]? Gleiches Schema, gleicher Host, gleicher Port
     * und Pfad unterhalb der Basis. Alles andere (fremder Host, http statt https,
     * andere Jahresinstanz) ist nie eine ladbare Datei.
     */
    fun isOwnUrl(url: String, base: String): Boolean {
        val target = runCatching { URI(url) }.getOrNull() ?: return false
        val own = runCatching { URI(base) }.getOrNull() ?: return false
        if (!target.scheme.equals(own.scheme, ignoreCase = true)) return false
        if (!target.host.equals(own.host, ignoreCase = true) || target.host == null) return false
        if (target.port != own.port) return false
        val basePath = own.rawPath.orEmpty().trimEnd('/')
        return target.rawPath.orEmpty().startsWith("$basePath/")
    }

    /**
     * Wie `LearnwebClient`: eine angemeldete Moodle-Seite trägt den Abmelde-Link
     * (`logout.php`) oder "Sie sind angemeldet als". Login-Seiten (Moodle oder CAS)
     * haben beides nicht.
     */
    fun looksAuthenticated(html: String): Boolean =
        html.contains("logout.php", ignoreCase = true) ||
            html.contains("Sie sind angemeldet als", ignoreCase = true)

    /** Revisionsnummer aus einem Datei-Link `.../mod_resource/content/<rev>/...`, sonst null. */
    fun revisionOf(url: String): String? = REVISION_REGEX.find(url)?.groupValues?.get(1)

    /** Dateiname (dekodiert) aus dem letzten Pfadteil eines Links. */
    fun fileNameOf(url: String): String =
        decodedPath(url).substringAfterLast('/').trim()

    // ---- intern ------------------------------------------------------------

    private fun parseWithoutSections(main: Element, own: (String) -> Boolean): ParsedCourseContent {
        val seen = HashSet<String>()
        val items = mutableListOf<ParsedItem>()
        var otherCount = 0
        for (link in main.select("$RESOURCE_LINK, $FOLDER_LINK, $PLUGINFILE_LINK")) {
            val href = link.absUrl("href")
            if (!own(href)) {
                otherCount++
                continue
            }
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
        return ParsedCourseContent(sections, otherCount)
    }

    private fun resourceOf(activity: Element, own: (String) -> Boolean): ParsedResource? {
        val link = activity.selectFirst(RESOURCE_LINK) ?: return null
        val href = link.absUrl("href")
        if (!own(href)) return null
        val cmId = cmIdOf(href) ?: return null
        return ParsedResource(cmId, activityName(activity, link), iconType(activity), stripFragment(href))
    }

    private fun folderOf(activity: Element, own: (String) -> Boolean): ParsedFolder? {
        val link = activity.selectFirst(FOLDER_LINK) ?: return null
        val href = link.absUrl("href")
        if (!own(href)) return null
        val cmId = cmIdOf(href) ?: return null
        val inline = folderFilesIn(activity, own).takeIf { it.isNotEmpty() }
        return ParsedFolder(cmId, activityName(activity, link), stripFragment(href), inline)
    }

    private fun embeddedOf(link: Element): ParsedEmbedded? {
        val url = stripQuery(link.absUrl("href"))
        val name = fileNameOf(url).ifBlank { return null }
        return ParsedEmbedded(name, LearnwebFileTypes.typeKeyForName(name), url)
    }

    private fun folderFilesIn(root: Element, own: (String) -> Boolean): List<ParsedFolderFile> {
        val seen = HashSet<String>()
        return root.select("a[href*=pluginfile.php][href*=/mod_folder/content/]").mapNotNull { link ->
            val url = stripQuery(link.absUrl("href"))
            if (!own(url)) return@mapNotNull null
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

    private val INSTANCE_MARKERS = listOf("/course/", "/mod/", "/pluginfile.php", "/login/")
    private val CM_ID_REGEX = Regex("""[?&]id=(\d+)""")
    private val ICON_TYPE_REGEX = Regex("""/f/([a-z0-9_-]+)""")
    private val REVISION_REGEX = Regex("""/mod_resource/content/(\d+)/""")
}
