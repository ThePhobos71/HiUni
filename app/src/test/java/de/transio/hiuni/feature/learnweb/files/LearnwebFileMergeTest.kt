package de.transio.hiuni.feature.learnweb.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnwebFileMergeTest {

    private val courseKey = "learnweb2099-7"

    private fun content(vararg sections: ParsedSection, other: Int = 0) =
        ParsedCourseContent(sections.toList(), other)

    private fun res(id: Long, name: String, type: String? = "pdf") =
        ParsedResource(id, name, type, "https://lw.example/mod/resource/view.php?id=$id")

    @Test
    fun `Kursseite wird zu Schlüsseln mit Abschnitt und Position`() {
        val listed = LearnwebFileMerge.flattenCourse(
            courseKey,
            content(
                ParsedSection("Allgemeines", listOf(res(1, "A"))),
                ParsedSection("Woche 1", listOf(res(2, "B"), ParsedFolder(3, "Ordner", "https://lw.example/mod/folder/view.php?id=3"))),
                ParsedSection("Woche 2", listOf(ParsedEmbedded("C.pdf", "pdf", "https://lw.example/pluginfile.php/9/mod_label/intro/C.pdf")))
            )
        )
        assertEquals(
            listOf("learnweb2099-7:res:1", "learnweb2099-7:res:2", "learnweb2099-7:folder:3", "learnweb2099-7:emb:/pluginfile.php/9/mod_label/intro/C.pdf"),
            listed.map { it.key }
        )
        assertEquals(listOf(0, 1, 1, 2), listed.map { it.sectionIndex })
        assertEquals(listOf(0, 0, 1, 0), listed.map { it.position })
        assertEquals(LearnwebFile.KIND_FOLDER, listed[2].kind)
        assertEquals(
            "https://lw.example/mod/resource/view.php?id=2",
            listed[1].url
        )
    }

    @Test
    fun `beim ersten Abruf ist nichts neu`() {
        val listed = LearnwebFileMerge.flattenCourse(courseKey, content(ParsedSection("S", listOf(res(1, "A"), res(2, "B")))))
        val result = LearnwebFileMerge.merge(emptyList(), listed, scopeParent = null, firstListing = true, now = 100)
        assertEquals(2, result.upserts.size)
        assertTrue(result.upserts.none { it.isNew })
        assertTrue(result.upserts.all { it.firstSeenAt == 100L && it.courseKey == courseKey })
        assertTrue(result.deletes.isEmpty())
    }

    @Test
    fun `neue Datei bei späterem Abruf ist neu, bekannte bleibt wie sie war`() {
        val first = LearnwebFileMerge.merge(
            emptyList(),
            LearnwebFileMerge.flattenCourse(courseKey, content(ParsedSection("S", listOf(res(1, "A"))))),
            null, true, 100
        ).upserts
        val downloaded = first.map { it.copy(localPath = "learnweb/learnweb2099-7/a.pdf", sizeBytes = 10, downloadedRevision = "2") }

        val second = LearnwebFileMerge.merge(
            downloaded,
            LearnwebFileMerge.flattenCourse(courseKey, content(ParsedSection("Neu benannt", listOf(res(1, "A"), res(2, "B"))))),
            null, false, 200
        ).upserts.associateBy { it.fileKey }

        val known = second.getValue("learnweb2099-7:res:1")
        assertFalse(known.isNew)
        assertEquals("learnweb/learnweb2099-7/a.pdf", known.localPath)
        assertEquals(10L, known.sizeBytes)
        assertEquals("2", known.downloadedRevision)
        assertEquals(100L, known.firstSeenAt)
        assertEquals("Neu benannt", known.sectionName)
        assertTrue(second.getValue("learnweb2099-7:res:2").isNew)
    }

    @Test
    fun `umbenannte Datei gilt als neu`() {
        val old = LearnwebFileMerge.merge(
            emptyList(),
            LearnwebFileMerge.flattenCourse(courseKey, content(ParsedSection("S", listOf(res(1, "Blatt 1"))))),
            null, true, 100
        ).upserts
        val renamed = LearnwebFileMerge.merge(
            old,
            LearnwebFileMerge.flattenCourse(courseKey, content(ParsedSection("S", listOf(res(1, "Blatt 1 korrigiert"))))),
            null, false, 200
        ).upserts.single()
        assertTrue(renamed.isNew)
        assertEquals("Blatt 1 korrigiert", renamed.name)
    }

    @Test
    fun `verschwundene Datei fliegt raus, geladene bleibt mit Hinweis`() {
        val old = LearnwebFileMerge.merge(
            emptyList(),
            LearnwebFileMerge.flattenCourse(courseKey, content(ParsedSection("S", listOf(res(1, "A"), res(2, "B"))))),
            null, true, 100
        ).upserts.map { if (it.fileKey == "learnweb2099-7:res:2") it.copy(localPath = "learnweb/learnweb2099-7/b.pdf") else it }

        val result = LearnwebFileMerge.merge(old, emptyList(), null, false, 200)
        assertEquals(listOf("learnweb2099-7:res:1"), result.deletes)
        val kept = result.upserts.single()
        assertEquals("learnweb2099-7:res:2", kept.fileKey)
        assertTrue(kept.removedRemotely)
    }

    @Test
    fun `Ordnerinhalt wird nur im Ordner abgeglichen`() {
        val folder = LearnwebFileMerge.merge(
            emptyList(),
            LearnwebFileMerge.flattenCourse(courseKey, content(ParsedSection("S", listOf(ParsedFolder(3, "Ordner", "u"))))),
            null, true, 100
        ).upserts.single()
        val files = listOf(
            ParsedFolderFile("Blatt 1.pdf", "Blatt 1.pdf", "", "pdf", "https://lw.example/pluginfile.php/1/mod_folder/content/0/Blatt%201.pdf"),
            ParsedFolderFile("Lösungen/L1.pdf", "L1.pdf", "Lösungen", "pdf", "https://lw.example/pluginfile.php/1/mod_folder/content/0/L%C3%B6sungen/L1.pdf")
        )
        val listed = LearnwebFileMerge.flattenFolder(folder, files)
        assertEquals(listOf("learnweb2099-7:folder:3:Blatt 1.pdf", "learnweb2099-7:folder:3:Lösungen/L1.pdf"), listed.map { it.key })
        assertTrue(listed.all { it.parentKey == folder.fileKey && it.sectionName == "S" })

        val children = LearnwebFileMerge.merge(listOf(folder), listed, scopeParent = folder.fileKey, firstListing = true, now = 150).upserts
        assertEquals(2, children.size)
        assertEquals("Lösungen", children[1].subfolder)

        // Ein späterer Kursabruf ohne Ordnerinhalt lässt die Ordnerdateien stehen.
        val courseAgain = LearnwebFileMerge.merge(
            listOf(folder) + children,
            LearnwebFileMerge.flattenCourse(courseKey, content(ParsedSection("S", listOf(ParsedFolder(3, "Ordner", "u"))))),
            null, false, 200
        )
        assertTrue(courseAgain.deletes.isEmpty())
    }

    @Test
    fun `verschwundener Ordner nimmt ungeladene Dateien mit, geladene bleiben`() {
        val folder = LearnwebFile(
            fileKey = "learnweb2099-7:folder:3", courseKey = courseKey, kind = LearnwebFile.KIND_FOLDER,
            sectionIndex = 0, sectionName = "S", position = 0, name = "Ordner", url = "u", firstSeenAt = 1
        )
        val a = folder.copy(fileKey = "learnweb2099-7:folder:3:a.pdf", kind = LearnwebFile.KIND_FOLDER_FILE, parentKey = folder.fileKey, name = "a.pdf")
        val b = a.copy(fileKey = "learnweb2099-7:folder:3:b.pdf", name = "b.pdf", localPath = "learnweb/learnweb2099-7/b.pdf")

        val result = LearnwebFileMerge.merge(listOf(folder, a, b), emptyList(), null, false, 200)
        assertEquals(setOf("learnweb2099-7:folder:3:a.pdf"), result.deletes.toSet())
        val kept = result.upserts.associateBy { it.fileKey }
        assertTrue(kept.getValue("learnweb2099-7:folder:3:b.pdf").removedRemotely)
        assertTrue(kept.getValue("learnweb2099-7:folder:3").removedRemotely)
    }

    @Test
    fun `Ordner ohne geladene Dateien verschwindet ganz`() {
        val folder = LearnwebFile(
            fileKey = "learnweb2099-7:folder:3", courseKey = courseKey, kind = LearnwebFile.KIND_FOLDER,
            sectionIndex = 0, sectionName = "S", position = 0, name = "Ordner", url = "u", firstSeenAt = 1
        )
        val a = folder.copy(fileKey = "learnweb2099-7:folder:3:a.pdf", kind = LearnwebFile.KIND_FOLDER_FILE, parentKey = folder.fileKey)
        val result = LearnwebFileMerge.merge(listOf(folder, a), emptyList(), null, false, 200)
        assertEquals(setOf("learnweb2099-7:folder:3", "learnweb2099-7:folder:3:a.pdf"), result.deletes.toSet())
        assertTrue(result.upserts.isEmpty())
    }
}
