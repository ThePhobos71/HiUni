package de.transio.hiuni.feature.email.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.transio.hiuni.core.design.HiUniColors
import de.transio.hiuni.core.design.HiUniRadii
import de.transio.hiuni.feature.email.data.folders.MailFolderEntity

/**
 * Liste der Server-Ordner als Bottom Sheet. Unterordner sind nach [MailFolderEntity.depth]
 * eingerückt; fehlt ein Elternordner (z.B. INBOX, der nie gespeichert wird), steht das
 * Kind einfach auf oberster Ebene. Ordner ohne `selectable` sind nur Überschriften.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MailFolderSheet(
    folders: List<MailFolderEntity>,
    activePath: String?,
    isRefreshing: Boolean,
    onDismiss: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onToggleNotify: (String, Boolean) -> Unit,
    onToggleShowInInbox: (String, Boolean) -> Unit,
    onRefresh: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sorted = remember(folders) { folders.sortedBy { it.sortIndex } }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface
    ) {
        Text(
            text = "Ordner",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = colors.onSurface,
            modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 8.dp)
        )
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp)
        ) {
            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                if (sorted.isEmpty()) {
                    item {
                        Text(
                            text = "Keine weiteren Ordner auf dem Server.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = semantics.onSurfaceMuted,
                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 24.dp)
                        )
                    }
                }
                items(sorted, key = { it.path }) { folder ->
                    FolderRow(
                        folder = folder,
                        active = folder.path == activePath,
                        onOpen = { onOpenFolder(folder.path) },
                        onToggleNotify = { onToggleNotify(folder.path, !folder.notify) },
                        onToggleShowInInbox = { onToggleShowInInbox(folder.path, !folder.showInInbox) }
                    )
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun FolderRow(
    folder: MailFolderEntity,
    active: Boolean,
    onOpen: () -> Unit,
    onToggleNotify: () -> Unit,
    onToggleShowInInbox: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val indent = (folder.depth * 16).dp
    if (!folder.selectable) {
        // Nur Überschrift: nicht antippbar, keine Glocke, kein Menü.
        Text(
            text = folder.displayName,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = semantics.onSurfaceMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 22.dp + indent, end = 22.dp, top = 14.dp, bottom = 6.dp)
        )
        return
    }
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (active) colors.primaryContainer else colors.surface)
            .clickable(onClickLabel = "Ordner öffnen", role = Role.Button, onClick = onOpen)
            .padding(start = 22.dp + indent, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = folder.displayName,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (folder.unreadCount > 0) FontWeight.Bold else FontWeight.Medium,
            color = if (active) colors.primary else colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (folder.unreadCount > 0) {
            Surface(
                color = if (active) colors.surface else semantics.surfaceAlt,
                shape = RoundedCornerShape(HiUniRadii.tile)
            ) {
                Text(
                    text = folder.unreadCount.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.primary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
        if (folder.synced) {
            IconButton(onClick = onToggleNotify) {
                Icon(
                    imageVector = if (folder.notify) Icons.Outlined.Notifications else Icons.Outlined.NotificationsOff,
                    contentDescription = if (folder.notify) "Mitteilungen ausschalten" else "Mitteilungen einschalten",
                    tint = if (folder.notify) colors.primary else semantics.onSurfaceMuted,
                    modifier = Modifier.size(20.dp)
                )
            }
        } else {
            // Ordner ohne Hintergrund-Abgleich melden nie etwas: keine Glocke, aber der
            // Platz bleibt, damit die Menü-Punkte untereinander stehen.
            Spacer(Modifier.size(48.dp))
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(
                    imageVector = Icons.Outlined.MoreVert,
                    contentDescription = "Ordner-Optionen",
                    tint = semantics.onSurfaceMuted,
                    modifier = Modifier.size(20.dp)
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Im Posteingang zeigen") },
                    onClick = {
                        menuOpen = false
                        onToggleShowInInbox()
                    },
                    trailingIcon = {
                        if (folder.showInInbox) {
                            Icon(Icons.Outlined.Check, contentDescription = "An", tint = colors.primary)
                        }
                    }
                )
            }
        }
    }
}
