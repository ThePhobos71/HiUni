package de.transio.hiuni.feature.learnweb.files

import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.database.AppDatabase
import de.transio.hiuni.core.database.newInMemoryDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * Repository gegen echte Room-Tabellen (In-Memory), einen temporären Ordner als
 * App-Speicher und eine Fake-Quelle statt Learnweb. Alle Seiten sind selbst gebaut.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class LearnwebFilesRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var source: FakeSource
    private lateinit var repo: LearnwebFilesRepositoryImpl
    private var now = 1_000_000L

    private val base = "https://lw.example/learnweb2099"
    private val courseUrl = "$base/course/view.php?id=5"
    private val courseId = 5L

    @Before
    fun setUp() {
        db = newInMemoryDatabase()
        source = FakeSource()
        repo = LearnwebFilesRepositoryImpl(
            dao = db.learnwebFileDao(),
            source = source,
            storage = LearnwebFileStorage(tmp.root),
            clock = { now }
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    // ---- Hilfen -------------------------------------------------------------

    private fun activity(type: String, id: Long, name: String, icon: String = "pdf") =
        """<li class="activity $type modtype_$type"><div class="activity-item" data-activityname="$name">""" +
            """<img class="activityicon" src="$base/theme/image.php/classic/core/1/f/$icon">""" +
            """<a href="$base/mod/$type/view.php?id=$id"><span class="instancename">$name</span></a></div></li>"""

    private fun coursePage(vararg sections: Pair<String, List<String>>, other: Int = 0): String {
        val body = sections.joinToString("") { (name, items) ->
            """<li class="section course-section main"><h3 class="sectionname">$name</h3><ul class="section">""" +
                items.joinToString("") + (1..other).joinToString("") {
                    """<li class="activity forum modtype_forum"><a href="$base/mod/forum/view.php?id=9$it">F</a></li>"""
                } + "</ul></li>"
        }
        return """<html><body><div id="region-main"><ul class="weeks">$body</ul></div></body></html>"""
    }

    private fun folderPage(vararg paths: String) =
        """<html><body><div id="region-main">""" + paths.joinToString("") {
            """<a href="$base/pluginfile.php/77/mod_folder/content/0/$it?forcedownload=1">$it</a>"""
        } + "</div></body></html>"

    private fun pluginfile(id: Long, rev: Int, name: String) =
        "$base/pluginfile.php/$id/mod_resource/content/$rev/$name"

    private suspend fun files() = db.learnwebFileDao().getByCourse(courseId).associateBy { it.fileKey }

    // ---- Dateiliste ---------------------------------------------------------

    @Test
    fun `erstes Lesen speichert Dateien ohne neu-Markierung und zählt andere Inhalte`() = runTest {
        source.pages[courseUrl] = coursePage(
            "Allgemeines" to listOf(activity("resource", 1, "Skript")),
            "Woche 1" to listOf(activity("resource", 2, "Blatt 1", icon = "document")),
            other = 2
        )
        assertTrue(repo.refreshListing(courseId, courseUrl, force = false) is AppResult.Success)

        val stored = repo.observeFiles(courseId).first()
        assertEquals(listOf("Skript", "Blatt 1"), stored.map { it.name })
        assertEquals(listOf("Allgemeines", "Woche 1"), stored.map { it.sectionName })
        assertTrue(stored.none { it.isNew })
        val listing = repo.observeListing(courseId).first()
        assertEquals(now, listing?.listedAt)
        assertEquals(4, listing?.otherCount) // zwei Foren je Abschnitt
    }

    @Test
    fun `innerhalb von zehn Minuten wird nicht erneut gelesen, außer erzwungen`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(courseId, courseUrl, force = false)
        now += 5 * 60_000
        repo.refreshListing(courseId, courseUrl, force = false)
        assertEquals(1, source.pageCalls.count { it == courseUrl })

        repo.refreshListing(courseId, courseUrl, force = true)
        assertEquals(2, source.pageCalls.count { it == courseUrl })

        now += 11 * 60_000
        repo.refreshListing(courseId, courseUrl, force = false)
        assertEquals(3, source.pageCalls.count { it == courseUrl })
    }

    @Test
    fun `später hinzugekommene Datei ist neu`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(courseId, courseUrl, force = true)
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript"), activity("resource", 2, "Blatt 2")))
        repo.refreshListing(courseId, courseUrl, force = true)

        val byName = repo.observeFiles(courseId).first().associateBy { it.name }
        assertFalse(byName.getValue("Skript").isNew)
        assertTrue(byName.getValue("Blatt 2").isNew)

        repo.markSeen(byName.getValue("Blatt 2").fileKey)
        assertFalse(files().getValue("c5:res:2").isNew)
    }

    @Test
    fun `wenige Ordner werden gleich mit gelesen`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("folder", 30, "Blätter")))
        source.pages["$base/mod/folder/view.php?id=30"] = folderPage("Blatt%201.pdf", "L%C3%B6sungen/L1.pdf")
        repo.refreshListing(courseId, courseUrl, force = true)

        val stored = files()
        val folder = stored.getValue("c5:folder:30")
        assertNotNull(folder.folderLoadedAt)
        val children = stored.values.filter { it.parentKey == folder.fileKey }.sortedBy { it.position }
        assertEquals(listOf("Blatt 1.pdf", "L1.pdf"), children.map { it.name })
        assertEquals("Lösungen", children[1].subfolder)
    }

    @Test
    fun `viele Ordner werden erst auf Tipp gelesen`() = runTest {
        val folders = (1..6L).map { activity("folder", 40 + it, "Ordner $it") }
        source.pages[courseUrl] = coursePage("Archiv" to folders)
        repo.refreshListing(courseId, courseUrl, force = true)
        assertTrue(source.pageCalls.none { it.contains("/mod/folder/") })
        assertNull(files().getValue("c5:folder:41").folderLoadedAt)

        source.pages["$base/mod/folder/view.php?id=41"] = folderPage("a.pdf")
        assertTrue(repo.loadFolder("c5:folder:41", force = false) is AppResult.Success)
        assertEquals(1, source.pageCalls.count { it.contains("/mod/folder/") })
        assertTrue(files().containsKey("c5:folder:41:a.pdf"))

        // Schon gelesen: ohne force kein zweiter Abruf.
        repo.loadFolder("c5:folder:41", force = false)
        assertEquals(1, source.pageCalls.count { it.contains("/mod/folder/") })
    }

    @Test
    fun `Abschnittsseiten werden nachgeladen, wenn die Kursseite nur Zusammenfassungen zeigt`() = runTest {
        source.pages[courseUrl] = """<html><body><div id="region-main"><ul class="topics">
            <li class="section course-section"><h3 class="sectionname"><a href="$base/course/section.php?id=81">Thema 1</a></h3></li>
            </ul></div></body></html>"""
        source.pages["$base/course/section.php?id=81"] = coursePage("Thema 1" to listOf(activity("resource", 3, "Folien")))
        repo.refreshListing(courseId, courseUrl, force = true)
        assertEquals(listOf("Folien"), repo.observeFiles(courseId).first().map { it.name })
    }

    @Test
    fun `Fehler beim Lesen lässt den Bestand stehen`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(courseId, courseUrl, force = true)
        source.pages.remove(courseUrl)
        assertTrue(repo.refreshListing(courseId, courseUrl, force = true) is AppResult.Failure)
        assertEquals(1, files().size)
    }

    // ---- Download -------------------------------------------------------------

    @Test
    fun `Download über die Weiterleitung speichert Datei, Name, Typ, Größe und Revision`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(courseId, courseUrl, force = true)
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] =
            FakeFile("PDFDATA".toByteArray(), pluginfile(11, 3, "Skript%20gesamt.pdf"), "application/pdf")

        val result = repo.download("c5:res:1") { _, _ -> }
        val file = (result as AppResult.Success).data
        assertEquals("Skript gesamt.pdf", file.localName)
        assertEquals("application/pdf", file.mimeType)
        assertEquals(7L, file.sizeBytes)
        assertEquals("3", file.downloadedRevision)
        assertEquals(now, file.downloadedAt)
        val local = repo.localFile(file)!!
        assertEquals("PDFDATA", local.readText())
        assertTrue(local.path.startsWith(File(tmp.root, "learnweb/5").path))
        assertTrue("keine .part-Reste", tmp.root.walkTopDown().none { it.name.endsWith(".part") })

        val summary = repo.observeOfflineSummaries().first().single()
        assertEquals(1, summary.fileCount)
        assertEquals(7L, summary.bytes)
    }

    @Test
    fun `Zwischenseite statt Datei führt zum eigentlichen Datei-Link`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(courseId, courseUrl, force = true)
        val real = pluginfile(12, 4, "Skript.pdf")
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] = FakeFile(
            """<html><body><div id="region-main"><div class="resourceworkaround"><a href="$real">Skript.pdf</a></div></div></body></html>""".toByteArray(),
            "$base/mod/resource/view.php?id=1&redirect=1",
            "text/html; charset=utf-8"
        )
        source.files[real] = FakeFile("PDF".toByteArray(), real, "application/pdf")

        val file = (repo.download("c5:res:1") { _, _ -> } as AppResult.Success).data
        assertEquals("Skript.pdf", file.localName)
        assertEquals("4", file.downloadedRevision)
        assertEquals("PDF", repo.localFile(file)!!.readText())
    }

    @Test
    fun `Ressource ohne Datei meldet Fehler und hinterlässt nichts`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Nur Text")))
        repo.refreshListing(courseId, courseUrl, force = true)
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] = FakeFile(
            "<html><body><div id=\"region-main\">Kein Link</div></body></html>".toByteArray(),
            "$base/mod/resource/view.php?id=1&redirect=1",
            "text/html"
        )
        assertTrue(repo.download("c5:res:1") { _, _ -> } is AppResult.Failure)
        assertNull(files().getValue("c5:res:1").localPath)
        assertTrue(tmp.root.walkTopDown().none { it.isFile })
    }

    @Test
    fun `abgebrochener Download hinterlässt keine Datei`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(courseId, courseUrl, force = true)
        source.failDownloads = true
        assertTrue(repo.download("c5:res:1") { _, _ -> } is AppResult.Failure)
        assertTrue(tmp.root.walkTopDown().none { it.isFile })
        assertNull(files().getValue("c5:res:1").localPath)
    }

    @Test
    fun `Datei im Ordner wird direkt geladen, Name ohne Endung bekommt eine`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("folder", 30, "Blätter")))
        source.pages["$base/mod/folder/view.php?id=30"] = folderPage("Blatt1")
        repo.refreshListing(courseId, courseUrl, force = true)
        val url = "$base/pluginfile.php/77/mod_folder/content/0/Blatt1"
        source.files[url] = FakeFile("X".toByteArray(), url, "application/pdf")

        val file = (repo.download("c5:folder:30:Blatt1") { _, _ -> } as AppResult.Success).data
        assertEquals("Blatt1.pdf", file.localName)
    }

    @Test
    fun `neuere Fassung im Learnweb gilt als geändert`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(courseId, courseUrl, force = true)
        val redirect = "$base/mod/resource/view.php?id=1&redirect=1"
        source.files[redirect] = FakeFile("A".toByteArray(), pluginfile(11, 3, "s.pdf"), "application/pdf")
        repo.download("c5:res:1") { _, _ -> }

        source.redirects[redirect] = pluginfile(11, 3, "s.pdf")
        repo.refreshListing(courseId, courseUrl, force = true)
        assertFalse(files().getValue("c5:res:1").isChanged)

        source.redirects[redirect] = pluginfile(11, 4, "s.pdf")
        repo.refreshListing(courseId, courseUrl, force = true)
        assertTrue(files().getValue("c5:res:1").isChanged)

        // Erneut laden holt die neue Fassung, danach ist sie aktuell.
        source.files[redirect] = FakeFile("B".toByteArray(), pluginfile(11, 4, "s.pdf"), "application/pdf")
        val again = (repo.download("c5:res:1") { _, _ -> } as AppResult.Success).data
        assertFalse(again.isChanged)
        assertEquals("B", repo.localFile(again)!!.readText())
    }

    @Test
    fun `Revisionsprüfung nur für geladene Einzeldateien`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "A"), activity("resource", 2, "B")))
        repo.refreshListing(courseId, courseUrl, force = true)
        assertTrue(source.redirectCalls.isEmpty())
    }

    // ---- Löschen ----------------------------------------------------------------

    @Test
    fun `einzelne Datei und ganzen Kurs löschen`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "A"), activity("resource", 2, "B")))
        repo.refreshListing(courseId, courseUrl, force = true)
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] = FakeFile("AA".toByteArray(), pluginfile(1, 1, "a.pdf"), "application/pdf")
        source.files["$base/mod/resource/view.php?id=2&redirect=1"] = FakeFile("BBB".toByteArray(), pluginfile(2, 1, "b.pdf"), "application/pdf")
        val a = (repo.download("c5:res:1") { _, _ -> } as AppResult.Success).data
        repo.download("c5:res:2") { _, _ -> }
        val aFile = repo.localFile(a)!!

        repo.deleteLocal("c5:res:1")
        assertFalse(aFile.exists())
        assertNull(files().getValue("c5:res:1").localPath)
        assertEquals(3L, repo.observeOfflineSummaries().first().single().bytes)

        repo.deleteCourse(courseId)
        assertTrue(repo.observeOfflineSummaries().first().isEmpty())
        assertTrue(tmp.root.walkTopDown().none { it.isFile })
        assertEquals(2, files().size) // Liste bleibt, nur die Kopien sind weg
    }

    @Test
    fun `geladene Datei, die im Learnweb fehlt, verschwindet beim Löschen ganz`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "A")))
        repo.refreshListing(courseId, courseUrl, force = true)
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] = FakeFile("A".toByteArray(), pluginfile(1, 1, "a.pdf"), "application/pdf")
        repo.download("c5:res:1") { _, _ -> }
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 2, "Neu")))
        repo.refreshListing(courseId, courseUrl, force = true)
        assertTrue(files().getValue("c5:res:1").removedRemotely)

        repo.deleteLocal("c5:res:1")
        assertFalse(files().containsKey("c5:res:1"))
    }

    // ---- Fake -------------------------------------------------------------------

    class FakeFile(val bytes: ByteArray, val finalUrl: String, val contentType: String?)

    class FakeSource : LearnwebFileSource {
        val pages = mutableMapOf<String, String>()
        val files = mutableMapOf<String, FakeFile>()
        val redirects = mutableMapOf<String, String?>()
        val pageCalls = mutableListOf<String>()
        val redirectCalls = mutableListOf<String>()
        var failDownloads = false

        override suspend fun fetchPage(url: String): String {
            pageCalls += url
            return pages[url] ?: throw IOException("HTTP 404")
        }

        override suspend fun download(url: String, target: File, onProgress: (Long, Long?) -> Unit): DownloadMeta {
            val file = files[url] ?: throw IOException("HTTP 404")
            target.parentFile?.mkdirs()
            if (failDownloads) {
                target.writeBytes(file.bytes.copyOf(1))
                throw IOException("Verbindung abgebrochen")
            }
            target.writeBytes(file.bytes)
            onProgress(file.bytes.size.toLong(), file.bytes.size.toLong())
            return DownloadMeta(file.finalUrl, file.contentType, null)
        }

        override suspend fun redirectTarget(url: String): String? {
            redirectCalls += url
            return redirects[url]
        }
    }
}
