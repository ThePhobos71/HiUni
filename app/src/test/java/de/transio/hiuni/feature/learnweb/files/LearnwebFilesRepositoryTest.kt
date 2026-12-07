package de.transio.hiuni.feature.learnweb.files

import de.transio.hiuni.core.common.AppResult
import de.transio.hiuni.core.database.AppDatabase
import de.transio.hiuni.core.database.newInMemoryDatabase
import de.transio.hiuni.feature.learnweb.data.LearnwebCourse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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
    private val course = LearnwebCourse(courseId = 5, name = "Beispielkurs", url = courseUrl, syncedAt = 0)
    private val ck = "learnweb2099-5"
    private val logout = """<a href="$base/login/logout.php?sesskey=x">Abmelden</a>"""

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

    private suspend fun files() = db.learnwebFileDao().getByCourse(ck).associateBy { it.fileKey }

    // ---- Dateiliste ---------------------------------------------------------

    @Test
    fun `erstes Lesen speichert Dateien ohne neu-Markierung und zählt andere Inhalte`() = runTest {
        source.pages[courseUrl] = coursePage(
            "Allgemeines" to listOf(activity("resource", 1, "Skript")),
            "Woche 1" to listOf(activity("resource", 2, "Blatt 1", icon = "document")),
            other = 2
        )
        assertTrue(repo.refreshListing(course, force = false) is AppResult.Success)

        val stored = repo.observeFiles(ck).first()
        assertEquals(listOf("Skript", "Blatt 1"), stored.map { it.name })
        assertEquals(listOf("Allgemeines", "Woche 1"), stored.map { it.sectionName })
        assertTrue(stored.none { it.isNew })
        val listing = repo.observeListing(ck).first()
        assertEquals(now, listing?.listedAt)
        assertEquals(4, listing?.otherCount) // zwei Foren je Abschnitt
    }

    @Test
    fun `innerhalb von zehn Minuten wird nicht erneut gelesen, außer erzwungen`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(course, force = false)
        now += 5 * 60_000
        repo.refreshListing(course, force = false)
        assertEquals(1, source.pageCalls.count { it == courseUrl })

        repo.refreshListing(course, force = true)
        assertEquals(2, source.pageCalls.count { it == courseUrl })

        now += 11 * 60_000
        repo.refreshListing(course, force = false)
        assertEquals(3, source.pageCalls.count { it == courseUrl })
    }

    @Test
    fun `später hinzugekommene Datei ist neu`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(course, force = true)
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript"), activity("resource", 2, "Blatt 2")))
        repo.refreshListing(course, force = true)

        val byName = repo.observeFiles(ck).first().associateBy { it.name }
        assertFalse(byName.getValue("Skript").isNew)
        assertTrue(byName.getValue("Blatt 2").isNew)

        repo.markSeen(byName.getValue("Blatt 2").fileKey)
        assertFalse(files().getValue("learnweb2099-5:res:2").isNew)
    }

    @Test
    fun `wenige Ordner werden gleich mit gelesen`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("folder", 30, "Blätter")))
        source.pages["$base/mod/folder/view.php?id=30"] = folderPage("Blatt%201.pdf", "L%C3%B6sungen/L1.pdf")
        repo.refreshListing(course, force = true)

        val stored = files()
        val folder = stored.getValue("learnweb2099-5:folder:30")
        assertNotNull(folder.folderLoadedAt)
        val children = stored.values.filter { it.parentKey == folder.fileKey }.sortedBy { it.position }
        assertEquals(listOf("Blatt 1.pdf", "L1.pdf"), children.map { it.name })
        assertEquals("Lösungen", children[1].subfolder)
    }

    @Test
    fun `viele Ordner werden erst auf Tipp gelesen`() = runTest {
        val folders = (1..6L).map { activity("folder", 40 + it, "Ordner $it") }
        source.pages[courseUrl] = coursePage("Archiv" to folders)
        repo.refreshListing(course, force = true)
        assertTrue(source.pageCalls.none { it.contains("/mod/folder/") })
        assertNull(files().getValue("learnweb2099-5:folder:41").folderLoadedAt)

        source.pages["$base/mod/folder/view.php?id=41"] = folderPage("a.pdf")
        assertTrue(repo.loadFolder("learnweb2099-5:folder:41", force = false) is AppResult.Success)
        assertEquals(1, source.pageCalls.count { it.contains("/mod/folder/") })
        assertTrue(files().containsKey("learnweb2099-5:folder:41:a.pdf"))

        // Schon gelesen: ohne force kein zweiter Abruf.
        repo.loadFolder("learnweb2099-5:folder:41", force = false)
        assertEquals(1, source.pageCalls.count { it.contains("/mod/folder/") })
    }

    @Test
    fun `Abschnittsseiten werden nachgeladen, wenn die Kursseite nur Zusammenfassungen zeigt`() = runTest {
        source.pages[courseUrl] = """<html><body><div id="region-main"><ul class="topics">
            <li class="section course-section"><h3 class="sectionname"><a href="$base/course/section.php?id=81">Thema 1</a></h3></li>
            </ul></div></body></html>"""
        source.pages["$base/course/section.php?id=81"] = coursePage("Thema 1" to listOf(activity("resource", 3, "Folien")))
        repo.refreshListing(course, force = true)
        assertEquals(listOf("Folien"), repo.observeFiles(ck).first().map { it.name })
    }

    @Test
    fun `Fehler beim Lesen lässt den Bestand stehen`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(course, force = true)
        source.pages.remove(courseUrl)
        assertTrue(repo.refreshListing(course, force = true) is AppResult.Failure)
        assertEquals(1, files().size)
    }

    // ---- Download -------------------------------------------------------------

    @Test
    fun `Download über die Weiterleitung speichert Datei, Name, Typ, Größe und Revision`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(course, force = true)
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] =
            FakeFile("PDFDATA".toByteArray(), pluginfile(11, 3, "Skript%20gesamt.pdf"), "application/pdf")

        val result = repo.download("learnweb2099-5:res:1") { _, _ -> }
        val file = (result as AppResult.Success).data
        assertEquals("Skript gesamt.pdf", file.localName)
        assertEquals("application/pdf", file.mimeType)
        assertEquals(7L, file.sizeBytes)
        assertEquals("3", file.downloadedRevision)
        assertEquals(now, file.downloadedAt)
        val local = repo.localFile(file)!!
        assertEquals("PDFDATA", local.readText())
        assertTrue(local.path.startsWith(File(tmp.root, "learnweb/learnweb2099-5").path))
        assertTrue("keine .part-Reste", tmp.root.walkTopDown().none { it.name.endsWith(".part") })

        val summary = repo.observeOfflineSummaries().first().single()
        assertEquals(1, summary.fileCount)
        assertEquals(7L, summary.bytes)
    }

    @Test
    fun `Zwischenseite statt Datei führt zum eigentlichen Datei-Link`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(course, force = true)
        val real = pluginfile(12, 4, "Skript.pdf")
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] = FakeFile(
            """<html><body><div id="region-main"><div class="resourceworkaround"><a href="$real">Skript.pdf</a></div></div>$logout</body></html>""".toByteArray(),
            "$base/mod/resource/view.php?id=1&redirect=1",
            "text/html; charset=utf-8"
        )
        source.files[real] = FakeFile("PDF".toByteArray(), real, "application/pdf")

        val file = (repo.download("learnweb2099-5:res:1") { _, _ -> } as AppResult.Success).data
        assertEquals("Skript.pdf", file.localName)
        assertEquals("4", file.downloadedRevision)
        assertEquals("PDF", repo.localFile(file)!!.readText())
    }

    @Test
    fun `Ressource ohne Datei meldet Fehler und hinterlässt nichts`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Nur Text")))
        repo.refreshListing(course, force = true)
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] = FakeFile(
            "<html><body><div id=\"region-main\">Kein Link</div>$logout</body></html>".toByteArray(),
            "$base/mod/resource/view.php?id=1&redirect=1",
            "text/html"
        )
        assertTrue(repo.download("learnweb2099-5:res:1") { _, _ -> } is AppResult.Failure)
        assertNull(files().getValue("learnweb2099-5:res:1").localPath)
        assertTrue(tmp.root.walkTopDown().none { it.isFile })
    }

    @Test
    fun `abgebrochener Download hinterlässt keine Datei`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(course, force = true)
        source.failDownloads = true
        assertTrue(repo.download("learnweb2099-5:res:1") { _, _ -> } is AppResult.Failure)
        assertTrue(tmp.root.walkTopDown().none { it.isFile })
        assertNull(files().getValue("learnweb2099-5:res:1").localPath)
    }

    @Test
    fun `Datei im Ordner wird direkt geladen, Name ohne Endung bekommt eine`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("folder", 30, "Blätter")))
        source.pages["$base/mod/folder/view.php?id=30"] = folderPage("Blatt1")
        repo.refreshListing(course, force = true)
        val url = "$base/pluginfile.php/77/mod_folder/content/0/Blatt1"
        source.files[url] = FakeFile("X".toByteArray(), url, "application/pdf")

        val file = (repo.download("learnweb2099-5:folder:30:Blatt1") { _, _ -> } as AppResult.Success).data
        assertEquals("Blatt1.pdf", file.localName)
    }

    @Test
    fun `neuere Fassung im Learnweb gilt als geändert`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(course, force = true)
        val redirect = "$base/mod/resource/view.php?id=1&redirect=1"
        source.files[redirect] = FakeFile("A".toByteArray(), pluginfile(11, 3, "s.pdf"), "application/pdf")
        repo.download("learnweb2099-5:res:1") { _, _ -> }

        source.redirects[redirect] = pluginfile(11, 3, "s.pdf")
        repo.refreshListing(course, force = true)
        assertFalse(files().getValue("learnweb2099-5:res:1").isChanged)

        source.redirects[redirect] = pluginfile(11, 4, "s.pdf")
        repo.refreshListing(course, force = true)
        assertTrue(files().getValue("learnweb2099-5:res:1").isChanged)

        // Erneut laden holt die neue Fassung, danach ist sie aktuell.
        source.files[redirect] = FakeFile("B".toByteArray(), pluginfile(11, 4, "s.pdf"), "application/pdf")
        val again = (repo.download("learnweb2099-5:res:1") { _, _ -> } as AppResult.Success).data
        assertFalse(again.isChanged)
        assertEquals("B", repo.localFile(again)!!.readText())
    }

    @Test
    fun `Revisionsprüfung nur für geladene Einzeldateien`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "A"), activity("resource", 2, "B")))
        repo.refreshListing(course, force = true)
        assertTrue(source.redirectCalls.isEmpty())
    }

    // ---- Löschen ----------------------------------------------------------------

    @Test
    fun `einzelne Datei und ganzen Kurs löschen`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "A"), activity("resource", 2, "B")))
        repo.refreshListing(course, force = true)
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] = FakeFile("AA".toByteArray(), pluginfile(1, 1, "a.pdf"), "application/pdf")
        source.files["$base/mod/resource/view.php?id=2&redirect=1"] = FakeFile("BBB".toByteArray(), pluginfile(2, 1, "b.pdf"), "application/pdf")
        val a = (repo.download("learnweb2099-5:res:1") { _, _ -> } as AppResult.Success).data
        repo.download("learnweb2099-5:res:2") { _, _ -> }
        val aFile = repo.localFile(a)!!

        repo.deleteLocal("learnweb2099-5:res:1")
        assertFalse(aFile.exists())
        assertNull(files().getValue("learnweb2099-5:res:1").localPath)
        assertEquals(3L, repo.observeOfflineSummaries().first().single().bytes)

        repo.deleteCourse(ck)
        assertTrue(repo.observeOfflineSummaries().first().isEmpty())
        assertTrue(tmp.root.walkTopDown().none { it.isFile })
        assertEquals(2, files().size) // Liste bleibt, nur die Kopien sind weg
    }

    @Test
    fun `geladene Datei, die im Learnweb fehlt, verschwindet beim Löschen ganz`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "A")))
        repo.refreshListing(course, force = true)
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] = FakeFile("A".toByteArray(), pluginfile(1, 1, "a.pdf"), "application/pdf")
        repo.download("learnweb2099-5:res:1") { _, _ -> }
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 2, "Neu")))
        repo.refreshListing(course, force = true)
        assertTrue(files().getValue("learnweb2099-5:res:1").removedRemotely)

        repo.deleteLocal("learnweb2099-5:res:1")
        assertFalse(files().containsKey("learnweb2099-5:res:1"))
    }

    // ---- W1: nur eigene Instanz, nur sichere Typen ------------------------------

    private suspend fun listSingle(vararg items: String) {
        source.pages[courseUrl] = coursePage("S" to items.toList())
        repo.refreshListing(course, force = true)
    }

    @Test
    fun `Weiterleitung auf fremden Host bricht ab und speichert nichts`() = runTest {
        listSingle(activity("resource", 1, "Skript"))
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] =
            FakeFile("X".toByteArray(), "https://fremd.example/learnweb2099/pluginfile.php/1/mod_resource/content/1/s.pdf", "application/pdf")

        val result = repo.download("learnweb2099-5:res:1") { _, _ -> }
        assertTrue((result as AppResult.Failure).error is LearnwebForeignHostException)
        assertTrue("nichts vom fremden Host geschrieben", source.writtenFrom.isEmpty())
        assertTrue(tmp.root.walkTopDown().none { it.isFile })
        assertNull(files().getValue("learnweb2099-5:res:1").localPath)
    }

    @Test
    fun `APK aus dem Learnweb wird nicht als Datei behalten`() = runTest {
        listSingle(activity("resource", 1, "App", icon = "unknown"))
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] =
            FakeFile("PK".toByteArray(), pluginfile(1, 1, "app.apk"), "application/vnd.android.package-archive")

        val result = repo.download("learnweb2099-5:res:1") { _, _ -> }
        assertTrue((result as AppResult.Failure).error is LearnwebNotOpenableException)
        assertTrue(tmp.root.walkTopDown().none { it.isFile })
        assertNull(files().getValue("learnweb2099-5:res:1").localPath)
    }

    @Test
    fun `APK im Ordner und HTML-Ressource werden gar nicht erst geladen`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("folder", 30, "Ordner"), activity("resource", 2, "Webseite", icon = "markup")))
        source.pages["$base/mod/folder/view.php?id=30"] = folderPage("tool.apk", "seite.html")
        repo.refreshListing(course, force = true)

        for (key in listOf("learnweb2099-5:folder:30:tool.apk", "learnweb2099-5:folder:30:seite.html", "learnweb2099-5:res:2")) {
            val result = repo.download(key) { _, _ -> }
            assertTrue(key, (result as AppResult.Failure).error is LearnwebNotOpenableException)
        }
        assertTrue(source.downloadCalls.isEmpty())
    }

    @Test
    fun `gespeicherter MIME-Typ kommt aus der Positivliste, nicht vom Server`() = runTest {
        listSingle(activity("resource", 1, "Skript"))
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] =
            FakeFile("PDF".toByteArray(), pluginfile(1, 1, "s.pdf"), "application/vnd.android.package-archive")
        val file = (repo.download("learnweb2099-5:res:1") { _, _ -> } as AppResult.Success).data
        assertEquals("application/pdf", file.mimeType)
    }

    // ---- W2: HTML statt Datei, abgelaufene Anmeldung --------------------------

    @Test
    fun `Ordnerdatei mit HTML-Antwort wird nicht gespeichert`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("folder", 30, "Ordner")))
        source.pages["$base/mod/folder/view.php?id=30"] = folderPage("Blatt.pdf")
        repo.refreshListing(course, force = true)
        val url = "$base/pluginfile.php/77/mod_folder/content/0/Blatt.pdf"
        source.files[url] = FakeFile("<html><body>Fehler $logout</body></html>".toByteArray(), url, "text/html; charset=utf-8")

        val result = repo.download("learnweb2099-5:folder:30:Blatt.pdf") { _, _ -> }
        assertTrue((result as AppResult.Failure).error is LearnwebUnexpectedPageException)
        assertTrue(tmp.root.walkTopDown().none { it.isFile })
        assertNull(files().getValue("learnweb2099-5:folder:30:Blatt.pdf").localPath)
        assertEquals(0, source.renewCalls)
    }

    @Test
    fun `eingebettete Datei mit Login-Seite meldet neu an und lädt dann`() = runTest {
        val url = "$base/pluginfile.php/9/mod_label/intro/Plan.pdf"
        source.pages[courseUrl] = """<html><body><div id="region-main"><ul><li class="section course-section"><h3 class="sectionname">S</h3>
            <ul><li class="activity label modtype_label"><a href="$url">Plan</a></li></ul></li></ul></div></body></html>"""
        repo.refreshListing(course, force = true)
        val key = "learnweb2099-5:emb:/pluginfile.php/9/mod_label/intro/Plan.pdf"
        source.files[url] = FakeFile("<html><body><form>Anmelden</form></body></html>".toByteArray(), "$base/login/index.php", "text/html")
        source.filesAfterRenew[url] = FakeFile("PDF".toByteArray(), url, "application/pdf")

        val file = (repo.download(key) { _, _ -> } as AppResult.Success).data
        assertEquals(1, source.renewCalls)
        assertEquals("PDF", repo.localFile(file)!!.readText())
    }

    @Test
    fun `Weiterleitung zu CAS meldet einmal neu an, sonst Anmeldung abgelaufen`() = runTest {
        listSingle(activity("resource", 1, "Skript"))
        val redirect = "$base/mod/resource/view.php?id=1&redirect=1"
        val cas = FakeFile("<html>CAS</html>".toByteArray(), "https://cas.example/cas/login?service=x", "text/html")
        source.files[redirect] = cas
        source.filesAfterRenew[redirect] = cas

        val result = repo.download("learnweb2099-5:res:1") { _, _ -> }
        assertTrue((result as AppResult.Failure).error is LearnwebAuthExpiredException)
        assertEquals(1, source.renewCalls)
        assertTrue(source.writtenFrom.isEmpty())
        assertTrue(tmp.root.walkTopDown().none { it.isFile })
    }

    @Test
    fun `Weiterleitung zu CAS, nach Anmeldung kommt die Datei`() = runTest {
        listSingle(activity("resource", 1, "Skript"))
        val redirect = "$base/mod/resource/view.php?id=1&redirect=1"
        source.files[redirect] = FakeFile("<html>CAS</html>".toByteArray(), "https://cas.example/cas/login?service=x", "text/html")
        source.filesAfterRenew[redirect] = FakeFile("PDF".toByteArray(), pluginfile(1, 2, "s.pdf"), "application/pdf")
        val file = (repo.download("learnweb2099-5:res:1") { _, _ -> } as AppResult.Success).data
        assertEquals("s.pdf", file.localName)
    }

    // ---- W3: Revisionsprüfung reihum --------------------------------------------

    @Test
    fun `bei mehr als 15 geladenen Dateien kommt nach zwei Abrufen jede dran`() = runTest {
        val ids = (1..20L)
        source.pages[courseUrl] = coursePage("S" to ids.map { activity("resource", it, "Datei $it") })
        repo.refreshListing(course, force = true)
        for (id in ids) {
            source.files["$base/mod/resource/view.php?id=$id&redirect=1"] =
                FakeFile("x".toByteArray(), pluginfile(id, 1, "d$id.pdf"), "application/pdf")
            now += 1
            repo.download("learnweb2099-5:res:$id") { _, _ -> }
        }
        now += 60_000
        repo.refreshListing(course, force = true)
        assertEquals(15, source.redirectCalls.size)
        now += 60_000
        repo.refreshListing(course, force = true)
        val checked = source.redirectCalls.map { it.substringAfter("id=").substringBefore("&") }.toSet()
        assertEquals(ids.map { it.toString() }.toSet(), checked)
    }

    // ---- W4: Ordner erneut lesen ------------------------------------------------

    @Test
    fun `gelesener Ordner wird nach Ablauf der Frist neu gelesen und zeigt neue Dateien`() = runTest {
        val folders = (1..6L).map { activity("folder", 40 + it, "Ordner $it") }
        source.pages[courseUrl] = coursePage("Archiv" to folders)
        repo.refreshListing(course, force = true)
        val folderUrl = "$base/mod/folder/view.php?id=41"
        source.pages[folderUrl] = folderPage("a.pdf")
        repo.loadFolder("learnweb2099-5:folder:41", force = false)

        source.pages[folderUrl] = folderPage("a.pdf", "b.pdf")
        now += 5 * 60_000
        repo.loadFolder("learnweb2099-5:folder:41", force = false)
        assertFalse(files().containsKey("learnweb2099-5:folder:41:b.pdf"))

        now += 6 * 60_000
        repo.loadFolder("learnweb2099-5:folder:41", force = false)
        val b = files().getValue("learnweb2099-5:folder:41:b.pdf")
        assertTrue(b.isNew)

        source.pages[folderUrl] = folderPage("a.pdf", "b.pdf", "c.pdf")
        repo.loadFolder("learnweb2099-5:folder:41", force = true)
        assertTrue(files().containsKey("learnweb2099-5:folder:41:c.pdf"))
    }

    // ---- W5: Abmelden, frühere Kurse, Instanzen ---------------------------------

    private suspend fun downloadedSkript(c: LearnwebCourse = course): LearnwebFile {
        val b = c.url.substringBefore("/course/")
        source.pages[c.url] = """<html><body><div id="region-main"><ul class="weeks"><li class="section course-section"><h3 class="sectionname">S</h3><ul>""" +
            """<li class="activity resource modtype_resource"><a href="$b/mod/resource/view.php?id=1">Skript</a></li></ul></li></ul></div></body></html>"""
        repo.refreshListing(c, force = true)
        source.files["$b/mod/resource/view.php?id=1&redirect=1"] =
            FakeFile("A".toByteArray(), "$b/pluginfile.php/1/mod_resource/content/1/s.pdf", "application/pdf")
        val key = LearnwebCourseKeys.of(c.url, c.courseId) + ":res:1"
        return (repo.download(key) { _, _ -> } as AppResult.Success).data
    }

    @Test
    fun `alles löschen entfernt Dateien, Zeilen und Listen`() = runTest {
        downloadedSkript()
        repo.deleteEverything()
        assertTrue(files().isEmpty())
        assertNull(repo.observeListing(ck).first())
        assertTrue(repo.observeOfflineSummaries().first().isEmpty())
        assertTrue(tmp.root.walkTopDown().none { it.isFile })
    }

    @Test
    fun `Speicherübersicht kennt den Kursnamen auch ohne Kursliste`() = runTest {
        downloadedSkript()
        val summary = repo.observeOfflineSummaries().first().single()
        assertEquals(ck, summary.courseKey)
        assertEquals("Beispielkurs", summary.courseName)
    }

    @Test
    fun `gleiche Kurs-ID in zwei Jahresinstanzen mischt sich nicht`() = runTest {
        val old = LearnwebCourse(courseId = 5, name = "Alter Kurs", url = "https://lw.example/learnweb2098/course/view.php?id=5", syncedAt = 0)
        val a = downloadedSkript(old)
        val b = downloadedSkript(course)
        assertEquals("learnweb2098-5:res:1", a.fileKey)
        assertEquals("learnweb2099-5:res:1", b.fileKey)
        assertTrue(repo.localFile(a)!!.path != repo.localFile(b)!!.path)

        repo.deleteCourse("learnweb2098-5")
        assertNull(repo.localFile(db.learnwebFileDao().get(a.fileKey)!!))
        assertNotNull(repo.localFile(db.learnwebFileDao().get(b.fileKey)!!))
        assertEquals(listOf("learnweb2099-5"), repo.observeOfflineSummaries().first().map { it.courseKey })
    }

    @Test
    fun `verwaiste Dateien ohne Zeile werden aufgeräumt, gültige bleiben`() = runTest {
        val kept = downloadedSkript()
        val stray = File(tmp.root, "learnweb/845/abc/alt.pdf").apply { parentFile!!.mkdirs(); writeText("x") }
        repo.sweepOrphans()
        assertFalse(stray.exists())
        assertFalse(File(tmp.root, "learnweb/845").exists())
        assertTrue(repo.localFile(kept)!!.exists())
    }

    // ---- Kleinkram --------------------------------------------------------------

    @Test
    fun `Download überschreibt keine Änderungen, die während des Ladens passierten`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(course, force = true)
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] =
            FakeFile("A".toByteArray(), pluginfile(1, 1, "s.pdf"), "application/pdf")
        source.duringDownload = {
            val row = db.learnwebFileDao().get("learnweb2099-5:res:1")!!
            db.learnwebFileDao().upsertAll(listOf(row.copy(name = "Skript neu", sectionName = "Neu")))
        }
        repo.download("learnweb2099-5:res:1") { _, _ -> }
        val row = files().getValue("learnweb2099-5:res:1")
        assertEquals("Skript neu", row.name)
        assertEquals("Neu", row.sectionName)
        assertNotNull(row.localPath)
    }

    @Test
    fun `zweimal dieselbe Datei gleichzeitig lädt nur einmal`() = runTest {
        source.pages[courseUrl] = coursePage("S" to listOf(activity("resource", 1, "Skript")))
        repo.refreshListing(course, force = true)
        source.files["$base/mod/resource/view.php?id=1&redirect=1"] =
            FakeFile("A".toByteArray(), pluginfile(1, 1, "s.pdf"), "application/pdf")
        source.gate = kotlinx.coroutines.CompletableDeferred()
        val first = async { repo.download("learnweb2099-5:res:1") { _, _ -> } }
        val second = async { repo.download("learnweb2099-5:res:1") { _, _ -> } }
        testScheduler.runCurrent()
        source.gate!!.complete(Unit)
        assertTrue(first.await() is AppResult.Success)
        assertTrue(second.await() is AppResult.Success)
        assertEquals(1, source.downloadCalls.size)
    }

    // ---- Fake -------------------------------------------------------------------

    class FakeFile(val bytes: ByteArray, val finalUrl: String, val contentType: String?)

    class FakeSource : LearnwebFileSource {
        val pages = mutableMapOf<String, String>()
        val files = mutableMapOf<String, FakeFile>()
        /** Antworten nach erneuter Anmeldung (für Sitzungs-Tests). */
        val filesAfterRenew = mutableMapOf<String, FakeFile>()
        val redirects = mutableMapOf<String, String?>()
        val pageCalls = mutableListOf<String>()
        val downloadCalls = mutableListOf<String>()
        val redirectCalls = mutableListOf<String>()
        val writtenFrom = mutableListOf<String>()
        var renewCalls = 0
        var failDownloads = false
        var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var duringDownload: (suspend () -> Unit)? = null

        override suspend fun fetchPage(url: String): String {
            pageCalls += url
            return pages[url] ?: throw IOException("HTTP 404")
        }

        override suspend fun download(
            url: String,
            target: File,
            onProgress: (Long, Long?) -> Unit,
            accept: (String) -> Boolean
        ): DownloadMeta {
            downloadCalls += url
            gate?.await()
            duringDownload?.invoke()
            val file = (if (renewCalls > 0) filesAfterRenew[url] else null) ?: files[url] ?: throw IOException("HTTP 404")
            if (!accept(file.finalUrl)) {
                return DownloadMeta(file.finalUrl, file.contentType, null, written = false)
            }
            target.parentFile?.mkdirs()
            writtenFrom += file.finalUrl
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

        override suspend fun renewSession() {
            renewCalls++
        }
    }
}
