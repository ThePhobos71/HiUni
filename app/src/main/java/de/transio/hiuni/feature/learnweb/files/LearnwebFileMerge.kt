package de.transio.hiuni.feature.learnweb.files

/** Ein Eintrag der frisch gelesenen Liste, bereits mit stabilem Schlüssel. */
data class ListedFile(
    val key: String,
    val courseKey: String,
    val kind: String,
    val parentKey: String?,
    val sectionIndex: Int,
    val sectionName: String,
    val position: Int,
    val name: String,
    val subfolder: String,
    val typeKey: String?,
    val url: String
)

data class MergeResult(val upserts: List<LearnwebFile>, val deletes: List<String>)

/**
 * Gleicht eine frisch gelesene Dateiliste mit dem Bestand ab, rein und ohne Android.
 *
 * - Beim ersten Lesen ([firstListing]) ist nichts "neu", danach jede bisher
 *   unbekannte Datei und jede, deren Name oder Typ sich geändert hat.
 * - Was im Learnweb fehlt, fliegt raus, außer es ist geladen: dann bleibt es mit
 *   [LearnwebFile.removedRemotely], damit die Kopie nicht still verschwindet.
 * - Abgeglichen wird nur eine Ebene ([scopeParent]): die Kursseite (null) oder ein
 *   Ordner. So lässt ein Kursabruf die Inhalte bereits geöffneter Ordner stehen.
 */
object LearnwebFileMerge {

    fun flattenCourse(courseKey: String, content: ParsedCourseContent): List<ListedFile> =
        content.sections.flatMapIndexed { sectionIndex, section ->
            section.items.mapIndexed { position, item ->
                when (item) {
                    is ParsedResource -> ListedFile(
                        key = "$courseKey:res:${item.cmId}", courseKey = courseKey,
                        kind = LearnwebFile.KIND_FILE, parentKey = null,
                        sectionIndex = sectionIndex, sectionName = section.name, position = position,
                        name = item.name, subfolder = "", typeKey = item.typeKey, url = item.url
                    )
                    is ParsedFolder -> ListedFile(
                        key = folderKey(courseKey, item.cmId), courseKey = courseKey,
                        kind = LearnwebFile.KIND_FOLDER, parentKey = null,
                        sectionIndex = sectionIndex, sectionName = section.name, position = position,
                        name = item.name, subfolder = "", typeKey = null, url = item.url
                    )
                    is ParsedEmbedded -> ListedFile(
                        key = "$courseKey:emb:${pluginfilePath(item.url)}", courseKey = courseKey,
                        kind = LearnwebFile.KIND_EMBEDDED, parentKey = null,
                        sectionIndex = sectionIndex, sectionName = section.name, position = position,
                        name = item.name, subfolder = "", typeKey = item.typeKey, url = item.url
                    )
                }
            }
        }

    fun flattenFolder(folder: LearnwebFile, files: List<ParsedFolderFile>): List<ListedFile> =
        files.mapIndexed { index, file ->
            ListedFile(
                key = "${folder.fileKey}:${file.path}", courseKey = folder.courseKey,
                kind = LearnwebFile.KIND_FOLDER_FILE, parentKey = folder.fileKey,
                sectionIndex = folder.sectionIndex, sectionName = folder.sectionName,
                position = index, name = file.name, subfolder = file.subfolder,
                typeKey = file.typeKey, url = file.url
            )
        }

    fun folderKey(courseKey: String, cmId: Long): String = "$courseKey:folder:$cmId"

    fun merge(
        existing: List<LearnwebFile>,
        listed: List<ListedFile>,
        scopeParent: String?,
        firstListing: Boolean,
        now: Long
    ): MergeResult {
        val inScope = existing.filter { it.parentKey == scopeParent }.associateBy { it.fileKey }
        val upserts = mutableListOf<LearnwebFile>()
        val deletes = mutableListOf<String>()

        for (item in listed) {
            val old = inScope[item.key]
            upserts += if (old == null) {
                LearnwebFile(
                    fileKey = item.key, courseKey = item.courseKey, kind = item.kind, parentKey = item.parentKey,
                    sectionIndex = item.sectionIndex, sectionName = item.sectionName, position = item.position,
                    name = item.name, subfolder = item.subfolder, typeKey = item.typeKey, url = item.url,
                    isNew = !firstListing, firstSeenAt = now
                )
            } else {
                val renamed = old.name != item.name ||
                    (old.typeKey != null && item.typeKey != null && old.typeKey != item.typeKey)
                old.copy(
                    kind = item.kind, sectionIndex = item.sectionIndex, sectionName = item.sectionName,
                    position = item.position, name = item.name, subfolder = item.subfolder,
                    typeKey = item.typeKey ?: old.typeKey, url = item.url,
                    isNew = old.isNew || (renamed && !firstListing),
                    removedRemotely = false
                )
            }
        }

        val listedKeys = listed.mapTo(HashSet()) { it.key }
        for (gone in inScope.values.filter { it.fileKey !in listedKeys }) {
            val children = existing.filter { it.parentKey == gone.fileKey }
            val keptChildren = children.filter { it.isDownloaded }
            deletes += children.filterNot { it.isDownloaded }.map { it.fileKey }
            upserts += keptChildren.map { it.copy(removedRemotely = true) }
            if (gone.isDownloaded || keptChildren.isNotEmpty()) {
                upserts += gone.copy(removedRemotely = true)
            } else {
                deletes += gone.fileKey
            }
        }
        return MergeResult(upserts, deletes)
    }

    private fun pluginfilePath(url: String): String {
        val noQuery = url.substringBefore('?').substringBefore('#')
        val idx = noQuery.indexOf("/pluginfile.php")
        return if (idx >= 0) noQuery.substring(idx) else noQuery
    }
}
