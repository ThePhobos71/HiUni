package de.transio.hiuni.feature.learnweb.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.transio.hiuni.core.design.HiUniColors
import de.transio.hiuni.core.design.HiUniRadii
import de.transio.hiuni.core.design.components.EmptyState
import de.transio.hiuni.core.design.components.HiUniSkeletonList
import de.transio.hiuni.core.design.components.HiUniTopBar
import de.transio.hiuni.feature.learnweb.files.FileEntryUi
import de.transio.hiuni.feature.learnweb.files.FileUi
import de.transio.hiuni.feature.learnweb.files.LearnwebFile
import de.transio.hiuni.feature.learnweb.files.LearnwebFileTypes
import de.transio.hiuni.feature.learnweb.files.LearnwebFilesEvent
import de.transio.hiuni.feature.learnweb.files.LearnwebFilesUiState
import de.transio.hiuni.feature.learnweb.files.LearnwebFilesViewModel
import de.transio.hiuni.ui.responsive.FullWidthContent

/**
 * Dateien eines Learnweb-Kurses, gegliedert wie im Learnweb. Tippen lädt eine
 * Datei (falls nötig) und öffnet sie mit der passenden App des Geräts.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LearnwebFilesScreen(
    onBack: () -> Unit,
    viewModel: LearnwebFilesViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var confirmDeleteAll by remember { mutableStateOf(false) }

    LaunchedEffect(state.errorMessage) {
        val err = state.errorMessage ?: return@LaunchedEffect
        snackbar.showSnackbar(err)
        viewModel.consumeError()
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is LearnwebFilesEvent.OpenInBrowser -> runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(event.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                is LearnwebFilesEvent.Open -> {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", event.file)
                    val intent = Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, event.mimeType)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        // Ohne Chooser: so meldet Android "keine App" als Ausnahme, statt
                        // einen leeren Auswahldialog zu zeigen.
                        context.startActivity(intent)
                    } catch (e: ActivityNotFoundException) {
                        snackbar.showSnackbar(
                            "Keine App für ${LearnwebFileTypes.label(null, event.displayName)}-Dateien gefunden, die Datei ist aber gespeichert"
                        )
                    }
                }
            }
        }
    }
    val openInBrowser: () -> Unit = {
        (state.course?.url ?: state.listing?.courseUrl)?.let { url ->
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    FullWidthContent {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                HiUniTopBar(
                    title = state.courseName?.let(::shortCourseName) ?: "Learnweb-Dateien",
                    subtitle = "Learnweb-Dateien",
                    onBack = onBack
                )
            }
        ) { padding ->
            PullToRefreshBox(
                isRefreshing = state.isRefreshing,
                onRefresh = { viewModel.refresh(force = true) },
                modifier = Modifier.fillMaxSize().padding(padding)
            ) {
                FilesBody(
                    state = state,
                    onFileClick = viewModel::onFileClick,
                    onToggleFolder = viewModel::toggleFolder,
                    onDeleteFile = viewModel::deleteFile,
                    onDownloadAll = viewModel::requestDownloadAll,
                    onDeleteAll = { confirmDeleteAll = true },
                    onOpenInBrowser = openInBrowser,
                    onRetry = { viewModel.refresh(force = true) }
                )
            }
        }
    }

    state.confirmDownloadAll?.let { plan ->
        AlertDialog(
            onDismissRequest = viewModel::dismissDownloadAll,
            title = { Text(if (plan.files > 0) "${plan.files} Dateien laden?" else "${plan.folders} Ordner lesen und laden?") },
            text = {
                Text(
                    buildString {
                        if (plan.files > 0) append("${plan.files} Dateien werden geladen")
                        if (plan.folders > 0) {
                            append(if (plan.files > 0) ", vorher werden " else "Es werden ")
                            append("${plan.folders} Ordner gelesen und ihre Dateien ebenfalls geladen")
                        }
                        append(". Das kann dauern und belegt Speicher auf dem Gerät.")
                    }
                )
            },
            confirmButton = { TextButton(onClick = viewModel::confirmDownloadAll) { Text("Laden") } },
            dismissButton = { TextButton(onClick = viewModel::dismissDownloadAll) { Text("Abbrechen") } }
        )
    }

    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text("Offline-Dateien löschen?") },
            text = {
                Text(
                    "${state.offlineCount} Dateien (${LearnwebFileTypes.formatSize(state.offlineBytes)}) " +
                        "werden vom Gerät gelöscht. Im Learnweb bleiben sie erhalten."
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmDeleteAll = false; viewModel.deleteCourseFiles() }) { Text("Löschen") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAll = false }) { Text("Abbrechen") }
            }
        )
    }
}

/** "WiSe 2026/27: 3166 Titel" wird zu "Titel"; sonst unverändert. */
internal fun shortCourseName(name: String): String =
    name.substringAfter(": ", name).replace(Regex("""^\d{3,6}\s+"""), "").ifBlank { name }

@Composable
private fun FilesBody(
    state: LearnwebFilesUiState,
    onFileClick: (LearnwebFile) -> Unit,
    onToggleFolder: (LearnwebFile) -> Unit,
    onDeleteFile: (LearnwebFile) -> Unit,
    onDownloadAll: () -> Unit,
    onDeleteAll: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onRetry: () -> Unit
) {
    when {
        !state.isContentLoaded -> Box(Modifier.fillMaxSize())
        state.allFiles.isEmpty() && state.listing == null && state.isRefreshing ->
            HiUniSkeletonList(modifier = Modifier.fillMaxSize())
        state.allFiles.isEmpty() && state.listing == null -> LazyColumn(Modifier.fillMaxSize()) {
            item {
                EmptyState(
                    modifier = Modifier.padding(top = 48.dp),
                    icon = Icons.Outlined.FolderOff,
                    title = "Dateiliste nicht geladen",
                    body = "Die Kursseite ließ sich gerade nicht lesen. Ziehe nach unten oder versuche es erneut.",
                    action = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ActionPill("Erneut versuchen", onRetry)
                            ActionPill("Im Browser öffnen", onOpenInBrowser)
                        }
                    }
                )
            }
        }
        state.allFiles.isEmpty() -> LazyColumn(Modifier.fillMaxSize()) {
            item {
                val other = state.listing?.otherCount ?: 0
                EmptyState(
                    modifier = Modifier.padding(top = 48.dp),
                    icon = Icons.Outlined.FolderOff,
                    title = "Keine Dateien gefunden",
                    body = "In diesem Kurs hat die App keine Dateien zum Herunterladen gefunden." +
                        if (other > 0) " Es gibt $other andere Inhalte (zum Beispiel Foren, Links oder Textseiten), die nur im Browser gehen." else "",
                    action = { ActionPill("Im Browser öffnen", onOpenInBrowser) }
                )
            }
        }
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "summary") {
                SummaryCard(state, onDownloadAll, onDeleteAll, onOpenInBrowser)
            }
            state.sections.forEachIndexed { index, section ->
                item(key = "section-$index") { SectionHeader(section.name) }
                fileEntries(index, section.entries, onFileClick, onToggleFolder, onDeleteFile)
            }
            val other = state.listing?.otherCount ?: 0
            if (other > 0) {
                item(key = "other") {
                    Text(
                        text = "Außerdem $other Inhalte, die nur im Browser gehen (zum Beispiel Foren, Links oder Textseiten).",
                        style = MaterialTheme.typography.bodySmall,
                        color = HiUniColors.semantics.onSurfaceMuted,
                        modifier = Modifier.padding(top = 12.dp, start = 4.dp, end = 4.dp)
                    )
                }
            }
        }
    }
}

private fun LazyListScope.fileEntries(
    sectionIndex: Int,
    entries: List<FileEntryUi>,
    onFileClick: (LearnwebFile) -> Unit,
    onToggleFolder: (LearnwebFile) -> Unit,
    onDeleteFile: (LearnwebFile) -> Unit
) {
    entries.forEach { entry ->
        when (entry) {
            is FileEntryUi.Single -> item(key = entry.file.fileKey) {
                FileRow(entry.item, indent = false, onClick = { onFileClick(entry.file) }, onDelete = { onDeleteFile(entry.file) })
            }
            is FileEntryUi.Folder -> {
                item(key = entry.folder.fileKey) {
                    FolderRow(entry, onClick = { onToggleFolder(entry.folder) })
                }
                if (entry.expanded) {
                    if (entry.children.isEmpty() && !entry.loading && entry.folder.folderLoadedAt != null) {
                        item(key = "${entry.folder.fileKey}-empty") {
                            Text(
                                "Ordner ist leer",
                                style = MaterialTheme.typography.bodySmall,
                                color = HiUniColors.semantics.onSurfaceMuted,
                                modifier = Modifier.padding(start = 28.dp, top = 2.dp, bottom = 4.dp)
                            )
                        }
                    }
                    items(entry.children, key = { it.file.fileKey }) { child ->
                        FileRow(child, indent = true, onClick = { onFileClick(child.file) }, onDelete = { onDeleteFile(child.file) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(
    state: LearnwebFilesUiState,
    onDownloadAll: () -> Unit,
    onDeleteAll: () -> Unit,
    onOpenInBrowser: () -> Unit
) {
    val semantics = HiUniColors.semantics
    val fileCount = state.allFiles.count { !it.isFolder }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(HiUniRadii.card),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            val folders = state.allFiles.count { it.isFolder }
            val parts = buildList {
                add(if (fileCount == 1) "1 Datei" else "$fileCount Dateien")
                if (folders > 0) add(if (folders == 1) "1 Ordner" else "$folders Ordner")
                if (state.offlineCount > 0) add("${state.offlineCount} offline (${LearnwebFileTypes.formatSize(state.offlineBytes)})")
            }
            Text(
                text = parts.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (state.newCount > 0) {
                Text(
                    text = if (state.newCount == 1) "1 neue Datei seit dem letzten Mal" else "${state.newCount} neue Dateien seit dem letzten Mal",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.purple,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val bulk = state.bulk
                when {
                    bulk != null && bulk.readingFolders ->
                        StatusPill("Liest Ordner ${bulk.done + 1} von ${bulk.total}", semantics.amber, semantics.amberSurface)
                    bulk != null -> StatusPill("Lädt ${bulk.done} von ${bulk.total}", semantics.amber, semantics.amberSurface)
                    state.downloads.isNotEmpty() ->
                        StatusPill(if (state.downloads.size == 1) "Lädt 1 Datei" else "Lädt ${state.downloads.size} Dateien", semantics.amber, semantics.amberSurface)
                    state.isFormerCourse -> StatusPill("Nicht mehr in deiner Kursliste", semantics.onSurfaceMuted, semantics.surfaceAlt)
                    state.missingCount > 0 || state.unopenedFolderCount > 0 -> ActionPill(
                        if (state.unopenedFolderCount > 0) "Alle laden" else "Alle laden (${state.missingCount})",
                        onDownloadAll
                    )
                    else -> StatusPill("Alles offline", semantics.green, semantics.greenSurface)
                }
                ActionPill("Im Browser öffnen", onOpenInBrowser)
                // Während Downloads laufen, nicht löschbar (sonst schreibt ein Download weiter).
                if (state.offlineCount > 0 && !state.isDownloading) ActionPill("Offline löschen", onDeleteAll)
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = HiUniColors.semantics.onSurfaceMuted,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 2.dp, start = 4.dp)
    )
}

@Composable
private fun FileRow(item: FileUi, indent: Boolean, onClick: () -> Unit, onDelete: () -> Unit) {
    val file = item.file
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val typeLabel = LearnwebFileTypes.label(file.typeKey, file.localName)
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(HiUniRadii.tile),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (indent) 20.dp else 0.dp)
            .clip(RoundedCornerShape(HiUniRadii.tile))
            .clickable(
                onClickLabel = when {
                    !item.openable -> "Im Browser öffnen"
                    file.isDownloaded -> "Öffnen"
                    else -> "Laden und öffnen"
                },
                role = Role.Button,
                onClick = onClick
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TypeTile(typeLabel, downloaded = file.isDownloaded)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (file.subfolder.isNotBlank()) "${file.subfolder} / ${file.name}" else file.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = buildList {
                    add(typeLabel)
                    file.sizeBytes?.let { add(LearnwebFileTypes.formatSize(it)) }
                    item.progress?.let { p ->
                        add(if (p.bytes > 0) "lädt, ${LearnwebFileTypes.formatSize(p.bytes)}" else "wartet")
                    }
                }.joinToString(" · ")
                Text(meta, style = MaterialTheme.typography.bodySmall, color = semantics.onSurfaceMuted)
                val badges = buildList {
                    if (file.isNew) add(Triple("neu", semantics.purple, semantics.purpleSurface))
                    if (file.isChanged) add(Triple("geändert", semantics.amber, semantics.amberSurface))
                    if (file.isDownloaded && !file.isChanged) add(Triple("offline", semantics.green, semantics.greenSurface))
                    if (file.removedRemotely) add(Triple("nicht mehr im Learnweb", semantics.onSurfaceMuted, semantics.surfaceAlt))
                    if (!item.openable) add(Triple("nur im Browser", semantics.onSurfaceMuted, semantics.surfaceAlt))
                }
                if (badges.isNotEmpty()) {
                    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        badges.forEach { (t, c, bg) -> StatusPill(t, c, bg) }
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            when {
                item.progress != null -> {
                    val fraction = item.progress.fraction
                    if (fraction != null) {
                        CircularProgressIndicator(progress = { fraction }, modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    } else {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    }
                }
                file.isDownloaded -> Text(
                    text = "✕",
                    style = MaterialTheme.typography.titleMedium,
                    color = semantics.onSurfaceMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClickLabel = "Offline-Kopie löschen", onClick = onDelete)
                        .semantics { role = Role.Button }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
                !item.openable -> Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = "Im Browser öffnen", tint = semantics.onSurfaceMuted)
                else -> Icon(Icons.Outlined.FileDownload, contentDescription = "Laden", tint = semantics.onSurfaceMuted)
            }
        }
    }
}

@Composable
private fun FolderRow(entry: FileEntryUi.Folder, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val folder = entry.folder
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(HiUniRadii.tile),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(HiUniRadii.tile))
            .clickable(
                onClickLabel = if (entry.expanded) "Zuklappen" else "Aufklappen",
                role = Role.Button,
                onClick = onClick
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(40.dp).background(semantics.amberSurface, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (entry.expanded) Icons.Outlined.FolderOpen else Icons.Outlined.Folder,
                    contentDescription = null,
                    tint = semantics.amber
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    folder.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                val sub = when {
                    entry.loading -> "Ordner · wird gelesen"
                    folder.folderLoadedAt == null -> "Ordner · Tippen zum Öffnen"
                    else -> {
                        val offline = entry.children.count { it.file.isDownloaded }
                        "Ordner · ${entry.children.size} Dateien" + if (offline > 0) ", $offline offline" else ""
                    }
                }
                Text(sub, style = MaterialTheme.typography.bodySmall, color = semantics.onSurfaceMuted)
                val newChildren = entry.children.count { it.file.isNew }
                if (folder.isNew || newChildren > 0 || folder.removedRemotely) {
                    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (folder.isNew || newChildren > 0) StatusPill("neu", semantics.purple, semantics.purpleSurface)
                        if (folder.removedRemotely) StatusPill("nicht mehr im Learnweb", semantics.onSurfaceMuted, semantics.surfaceAlt)
                    }
                }
            }
            if (entry.loading) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
            } else {
                Text(if (entry.expanded) "▾" else "▸", color = semantics.onSurfaceMuted, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun TypeTile(label: String, downloaded: Boolean) {
    val semantics = HiUniColors.semantics
    val (fg, bg) = if (downloaded) semantics.green to semantics.greenSurface else semantics.purple to semantics.purpleSurface
    Box(
        modifier = Modifier.size(40.dp).background(bg, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label.take(4).uppercase(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.ExtraBold,
            color = fg,
            maxLines = 1
        )
    }
}

@Composable
private fun StatusPill(text: String, color: Color, background: Color) {
    Surface(color = background, shape = RoundedCornerShape(8.dp)) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun ActionPill(text: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.primaryContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = text, onClick = onClick)
            .semantics { role = Role.Button }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            if (text == "Im Browser öffnen") {
                Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, tint = colors.primary, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(text = text, style = MaterialTheme.typography.labelMedium, color = colors.primary, fontWeight = FontWeight.Bold)
        }
    }
}
