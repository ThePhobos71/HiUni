package de.transio.hiuni.feature.learnweb.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixtures unter `src/test/resources/learnweb/` sind selbst gebaut und bilden nur
 * den am echten Learnweb (Moodle 4) beobachteten Aufbau nach, ohne echte Namen.
 */
class LearnwebContentParserTest {

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/learnweb/$name")) { name }
            .bufferedReader().use { it.readText() }

    private val pageUrl = "https://lw.example/learnweb2099/course/view.php?id=5"

    @Test
    fun `Abschnitte in Reihenfolge, Name ohne versteckten Zusatz, Typ aus Symbol`() {
        val content = LearnwebContentParser.parseCoursePage(fixture("course_weeks.html"), pageUrl)

        assertEquals(listOf("Allgemeines", "1. Woche", "Allgemein"), content.sections.map { it.name })
        val first = content.sections[0].items.single() as ParsedResource
        assertEquals(101L, first.cmId)
        assertEquals("Einführung", first.name)
        assertEquals("pdf", first.typeKey)
        assertEquals(
            "https://lw.example/learnweb2099/mod/resource/view.php?id=101",
            first.url
        )
        val slides = content.sections[1].items.single() as ParsedResource
        assertEquals("Folien Kapitel 1", slides.name)
        assertEquals("powerpoint", slides.typeKey)
    }

    @Test
    fun `Kursindex am Rand zählt nicht doppelt`() {
        val content = LearnwebContentParser.parseCoursePage(fixture("course_weeks.html"), pageUrl)
        val resources = content.sections.flatMap { it.items }.filterIsInstance<ParsedResource>()
        assertEquals(listOf(101L, 102L), resources.map { it.cmId })
    }

    @Test
    fun `Ordner und eingebettete Datei im namenlosen Abschnitt`() {
        val content = LearnwebContentParser.parseCoursePage(fixture("course_weeks.html"), pageUrl)
        val items = content.sections[2].items
        val folder = items[0] as ParsedFolder
        assertEquals(301L, folder.cmId)
        assertEquals("Übungsblätter", folder.name)
        val embedded = items[1] as ParsedEmbedded
        assertEquals("Formelsammlung Teil A.pdf", embedded.name)
        assertEquals("pdf", embedded.typeKey)
        assertEquals(2, items.size) // Bild im Text ist kein Datei-Link
    }

    @Test
    fun `leere Abschnitte fallen weg, andere Inhalte werden gezählt`() {
        val content = LearnwebContentParser.parseCoursePage(fixture("course_weeks.html"), pageUrl)
        assertTrue(content.sections.none { it.name == "3. Woche" })
        // Forum, Link, Textseite, Aufgabe
        assertEquals(4, content.otherCount)
        assertTrue(content.sectionPageUrls.isEmpty())
    }

    @Test
    fun `Kurs ohne Dateien liefert keine Abschnitte, aber andere Inhalte`() {
        val content = LearnwebContentParser.parseCoursePage(fixture("course_no_files.html"), pageUrl)
        assertTrue(content.sections.isEmpty())
        assertEquals(3, content.otherCount)
        assertTrue(content.sectionPageUrls.isEmpty())
    }

    @Test
    fun `nur Abschnitts-Zusammenfassungen liefern die Abschnittsseiten`() {
        val content = LearnwebContentParser.parseCoursePage(fixture("course_section_links.html"), pageUrl)
        assertTrue(content.sections.isEmpty())
        assertEquals(
            listOf(
                "https://lw.example/learnweb2099/course/section.php?id=81",
                "https://lw.example/learnweb2099/course/view.php?id=5&section=2"
            ),
            content.sectionPageUrls
        )
    }

    @Test
    fun `ohne Abschnitts-Markup zählt der Hauptbereich als Allgemein`() {
        val content = LearnwebContentParser.parseCoursePage(fixture("course_without_sections.html"), pageUrl)
        val section = content.sections.single()
        assertEquals("Allgemein", section.name)
        assertEquals(61L, (section.items[0] as ParsedResource).cmId)
        assertEquals("Skript", section.items[0].name)
        assertNull((section.items[0] as ParsedResource).typeKey)
        assertEquals("Plan.xlsx", section.items[1].name)
        assertEquals("spreadsheet", (section.items[1] as ParsedEmbedded).typeKey)
    }

    @Test
    fun `Ordnerseite liefert Dateien mit Unterordner, ohne Index und Doppelte`() {
        val files = LearnwebContentParser.parseFolderPage(fixture("folder_page.html"), "https://lw.example/learnweb2099/mod/folder/view.php?id=301")
        assertEquals(2, files.size)
        assertEquals("Blatt 01.pdf", files[0].name)
        assertEquals("", files[0].subfolder)
        assertEquals("Blatt 01.pdf", files[0].path)
        assertEquals("pdf", files[0].typeKey)
        assertEquals(
            "https://lw.example/learnweb2099/pluginfile.php/777/mod_folder/content/0/Blatt%2001.pdf",
            files[0].url
        )
        assertEquals("Lösung 01.docx", files[1].name)
        assertEquals("Lösungen", files[1].subfolder)
        assertEquals("document", files[1].typeKey)
    }

    @Test
    fun `Zwischenseite einer Ressource verweist auf die Datei im Hauptbereich`() {
        val url = LearnwebContentParser.findFileLinkInResourcePage(
            fixture("resource_intermediate.html"),
            "https://lw.example/learnweb2099/mod/resource/view.php?id=7&redirect=1"
        )
        assertEquals(
            "https://lw.example/learnweb2099/pluginfile.php/888/mod_resource/content/4/Skript%20gesamt.pdf",
            url
        )
    }

    @Test
    fun `Revision aus dem Datei-Link`() {
        assertEquals(
            "3",
            LearnwebContentParser.revisionOf("https://lw.example/learnweb2099/pluginfile.php/23/mod_resource/content/3/x.pdf")
        )
        assertNull(LearnwebContentParser.revisionOf("https://lw.example/learnweb2099/mod/resource/view.php?id=1"))
    }

    @Test
    fun `Name mit Anführungszeichen bleibt vollständig`() {
        val html = """<div id="region-main"><ul><li class="section course-section"><h3 class="sectionname">S</h3><ul>
            <li class="activity resource modtype_resource"><div class="activity-item" data-activityname="Folien &quot;Beispiel&quot; Teil 2">
            <a href="https://lw.example/learnweb2099/mod/resource/view.php?id=8"><span class="instancename">Folien "Beispiel" Teil 2 <span class="accesshide"> Datei</span></span></a></div></li>
            </ul></li></ul></div>"""
        val item = LearnwebContentParser.parseCoursePage(html, pageUrl).sections.single().items.single()
        assertEquals("Folien \"Beispiel\" Teil 2", item.name)
    }

    @Test
    fun `nur Links der eigenen Learnweb-Instanz sind Dateien, fremde zählen als andere Inhalte`() {
        val content = LearnwebContentParser.parseCoursePage(fixture("course_foreign_links.html"), "https://lw.example/learnweb2099/course/view.php?id=5")
        val items = content.sections.single().items
        assertEquals(listOf("Skript", "b.pdf"), items.map { it.name })
        // Altes Skript (andere Instanz), Spiegel (http), fremder Ordner, a.pdf, werkzeug.apk
        assertEquals(5, content.otherCount)
    }

    @Test
    fun `eigene Instanz wird an Schema, Host und Pfad erkannt`() {
        val base = LearnwebContentParser.instanceBase("https://lw.example/learnweb2099/course/view.php?id=5")
        assertEquals("https://lw.example/learnweb2099", base)
        assertTrue(LearnwebContentParser.isOwnUrl("https://LW.example/learnweb2099/pluginfile.php/1/a.pdf", base!!))
        assertFalse(LearnwebContentParser.isOwnUrl("https://lw.example/learnweb2098/pluginfile.php/1/a.pdf", base))
        assertFalse(LearnwebContentParser.isOwnUrl("https://lw.example/learnweb20999/pluginfile.php/1/a.pdf", base))
        assertFalse(LearnwebContentParser.isOwnUrl("http://lw.example/learnweb2099/pluginfile.php/1/a.pdf", base))
        assertFalse(LearnwebContentParser.isOwnUrl("https://lw.example.fremd.example/learnweb2099/x", base))
        assertFalse(LearnwebContentParser.isOwnUrl("https://cas.example/cas/login?service=x", base))
        assertNull(LearnwebContentParser.instanceBase("https://lw.example/irgendwas"))
    }

    @Test
    fun `Zwischenseite mit fremdem Datei-Link liefert nichts`() {
        val html = """<div id="region-main"><div class="resourceworkaround"><a href="https://fremd.example/learnweb2099/pluginfile.php/1/mod_resource/content/1/x.pdf">x</a></div></div>"""
        assertNull(LearnwebContentParser.findFileLinkInResourcePage(html, "https://lw.example/learnweb2099/mod/resource/view.php?id=7&redirect=1"))
    }

    @Test
    fun `angemeldete Seite erkennen`() {
        assertTrue(LearnwebContentParser.looksAuthenticated("<a href=\"https://lw.example/login/logout.php?sesskey=x\">Abmelden</a>"))
        assertFalse(LearnwebContentParser.looksAuthenticated("<form id=\"fm1\" action=\"/cas/login\">Benutzername</form>"))
    }
}
