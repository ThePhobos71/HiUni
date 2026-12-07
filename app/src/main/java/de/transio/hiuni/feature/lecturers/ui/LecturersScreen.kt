package de.transio.hiuni.feature.lecturers.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.transio.hiuni.core.design.HiUniColors
import de.transio.hiuni.core.design.HiUniRadii
import de.transio.hiuni.feature.lecturers.LecturerSchedulePlanner
import de.transio.hiuni.feature.lecturers.LecturerSchedulePlanner.NowStatus
import de.transio.hiuni.feature.lecturers.LecturersUiState
import de.transio.hiuni.feature.lecturers.LecturersViewModel
import de.transio.hiuni.feature.lecturers.data.LecturerTerm
import de.transio.hiuni.feature.lecturers.data.LsfPerson
import de.transio.hiuni.feature.rooms.data.RoomLocation
import de.transio.hiuni.feature.rooms.data.RoomRef
import de.transio.hiuni.ui.responsive.FullWidthContent
import java.util.Locale

/**
 * Lehrenden-Übersicht: Nachname suchen, Person wählen, Plan laut LSF sehen. Aufbau
 * wie der Raumfinder (Kopf mit Titel, Untertitel und Eingabe, darunter Karten), alles
 * handgestylt aus Surface und Text. Räume, die der Raumfinder kennt, sind antippbar.
 */
@Composable
fun LecturersScreen(
    onOpenRoomFinder: () -> Unit,
    viewModel: LecturersViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val onOpenRoom: (RoomRef) -> Unit = { room ->
        if (viewModel.openRoom(room)) onOpenRoomFinder()
    }
    val colors = MaterialTheme.colorScheme

    FullWidthContent {
        Column(modifier = Modifier.fillMaxSize().background(colors.background)) {
            LecturersHeader(
                state = state,
                onQueryChange = viewModel::setQuery,
                onSearch = viewModel::search
            )
            LecturersBody(
                state = state,
                onSelectPerson = viewModel::selectPerson,
                onBack = viewModel::backToResults,
                onReload = viewModel::reload,
                onOpenRoom = onOpenRoom
            )
        }
    }
}

@Composable
private fun LecturersHeader(
    state: LecturersUiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val focus = LocalFocusManager.current
    val submit = {
        focus.clearFocus()
        onSearch()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .statusBarsPadding()
            .padding(start = 22.dp, end = 22.dp, top = 20.dp, bottom = 14.dp)
    ) {
        Text(
            text = "Lehrende",
            style = MaterialTheme.typography.headlineMedium,
            color = colors.onSurface,
            fontWeight = FontWeight.ExtraBold
        )
        Text(
            text = state.schedule?.let { "Plan laut LSF · ${it.semesterLabel}" } ?: "Plan laut LSF, aktuelles Semester",
            style = MaterialTheme.typography.bodySmall,
            color = semantics.onSurfaceMuted,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(top = 2.dp)
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(
                value = state.query,
                onValueChange = onQueryChange,
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        text = "Nachname, z.B. Mustermann",
                        style = MaterialTheme.typography.bodyMedium,
                        color = semantics.onSurfaceMuted
                    )
                },
                singleLine = true,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = semantics.surfaceAlt,
                    unfocusedContainerColor = semantics.surfaceAlt,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                shape = RoundedCornerShape(HiUniRadii.pill),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() })
            )
            ActionPill(text = "Suchen", clickLabel = "Im LSF suchen", onClick = submit)
        }
    }
}

@Composable
private fun LecturersBody(
    state: LecturersUiState,
    onSelectPerson: (LsfPerson) -> Unit,
    onBack: () -> Unit,
    onReload: () -> Unit,
    onOpenRoom: (RoomRef) -> Unit
) {
    val semantics = HiUniColors.semantics
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val selected = state.selected
        if (selected == null) {
            when {
                state.isSearching -> item(key = "searching") { InfoCard("Suche im LSF", "Einen Moment.") }
                state.error != null -> item(key = "error") {
                    InfoCard("Suche fehlgeschlagen", state.error, accent = semantics.red)
                }
                state.persons == null -> item(key = "intro") {
                    InfoCard(
                        title = "Lehrende suchen",
                        body = "Gib einen Nachnamen ein und tippe auf \"Suchen\". Erst dann fragt die App " +
                            "das LSF. Danach siehst du, wo die Person laut LSF heute ist und ihren Wochenplan."
                    )
                }
                state.persons.isEmpty() -> item(key = "none") {
                    InfoCard("Niemand gefunden", "Das LSF kennt keine Person mit \"${state.query.trim()}\" im Nachnamen.")
                }
                else -> {
                    item(key = "persons-header") { SectionLabel("${state.persons.size} Treffer") }
                    items(state.persons, key = { "person-${it.pid}" }) { person ->
                        PersonCard(person = person, onClick = { onSelectPerson(person) })
                    }
                }
            }
            return@LazyColumn
        }

        item(key = "selected") {
            SelectedPersonCard(
                person = selected,
                canGoBack = (state.persons?.size ?: 0) > 1,
                canReload = !state.isLoading,
                onBack = onBack,
                onReload = onReload
            )
        }
        state.progress?.let { progress ->
            item(key = "progress") {
                InfoCard(
                    title = if (progress.total > 0) "Lade Veranstaltungen: ${progress.done} von ${progress.total}" else "Lade Veranstaltungsliste",
                    body = "Einmal pro Tag und Person, danach kommt der Plan aus dem Speicher."
                )
            }
        }
        state.error?.let { error ->
            item(key = "load-error") { InfoCard("Plan nicht geladen", error, accent = semantics.red) }
        }
        val schedule = state.schedule ?: return@LazyColumn
        val status = state.status
        if (status != null) {
            item(key = "status") { StatusCard(status = status, onOpenRoom = onOpenRoom) }
        }
        item(key = "hint") {
            HintRow("Laut LSF eingetragen heißt nicht, dass die Person selbst im Raum steht. Übungen halten oft Tutor*innen.")
        }
        if (schedule.missingCourses.isNotEmpty()) {
            item(key = "missing") {
                val n = schedule.missingCourses.size
                InfoCard(
                    title = if (n == 1) "1 Veranstaltung nicht geladen" else "$n Veranstaltungen nicht geladen",
                    body = schedule.missingCourses.joinToString(", ") + ". Neu laden versucht es erneut.",
                    accent = semantics.amber
                )
            }
        }
        val overview = state.overview ?: return@LazyColumn
        if (overview.weekly.isEmpty() && overview.singles.isEmpty()) {
            item(key = "empty") {
                InfoCard(
                    title = "Keine Termine",
                    body = "Für ${schedule.semesterLabel} stehen im LSF ab heute keine Termine " +
                        "(${schedule.courseCount} Veranstaltungen geprüft)."
                )
            }
        }
        overview.weekly.forEach { day ->
            item(key = "day-${day.day}") { SectionLabel(LecturerSchedulePlanner.dayLabel(day.day)) }
            // Index im Schlüssel: zwei Gruppen derselben Übung können Tag, Zeit, Titel und
            // Raum teilen, doppelte Schlüssel ließen die LazyColumn abstürzen.
            itemsIndexed(
                day.entries,
                key = { index, it -> "w-${day.day}-$index-${it.term.courseTitle}-${it.startMinute}" }
            ) { _, entry ->
                TermCard(
                    time = entry.timeText,
                    term = entry.term,
                    rhythm = entry.rhythm,
                    onOpenRoom = onOpenRoom
                )
            }
        }
        if (overview.singles.isNotEmpty()) {
            item(key = "singles") { SectionLabel("Einzeltermine") }
            itemsIndexed(
                overview.singles,
                key = { index, it -> "s-$index-${it.date}-${it.startMinute}-${it.term.courseTitle}" }
            ) { _, occ ->
                TermCard(
                    time = "${LecturerSchedulePlanner.dateLabel(occ.date)}, " +
                        "${LecturerSchedulePlanner.clock(occ.startMinute)} bis ${LecturerSchedulePlanner.clock(occ.endMinute)}",
                    term = occ.term,
                    rhythm = null,
                    onOpenRoom = onOpenRoom
                )
            }
        }
    }
}

@Composable
private fun PersonCard(person: LsfPerson, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(HiUniRadii.card),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(HiUniRadii.card))
            .clickable(onClickLabel = "Plan laut LSF zeigen", onClick = onClick)
            .semantics { role = Role.Button }
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                text = person.name,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                fontWeight = FontWeight.Bold
            )
            person.function?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onSurfaceMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun SelectedPersonCard(
    person: LsfPerson,
    canGoBack: Boolean,
    canReload: Boolean,
    onBack: () -> Unit,
    onReload: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = person.name,
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface,
                fontWeight = FontWeight.Bold
            )
            person.function?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (canGoBack) ActionPill(text = "Andere Person", clickLabel = "Zur Trefferliste", onClick = onBack)
        if (canReload) ActionPill(text = "Neu laden", clickLabel = "Plan neu laden", onClick = onReload)
    }
}

@Composable
private fun StatusCard(status: NowStatus, onOpenRoom: (RoomRef) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val (accent, surface) = when (status) {
        is NowStatus.Running -> colors.primary to colors.primaryContainer
        is NowStatus.Later -> semantics.amber to semantics.amberSurface
        else -> semantics.onSurfaceMuted to semantics.surfaceAlt
    }
    val occurrence = when (status) {
        is NowStatus.Running -> status.current
        is NowStatus.Later -> status.next
        else -> null
    }
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(HiUniRadii.card),
        border = BorderStroke(2.dp, surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Surface(color = surface, shape = RoundedCornerShape(8.dp)) {
                Text(
                    text = when (status) {
                        is NowStatus.Running -> "JETZT"
                        is NowStatus.Later -> "HEUTE"
                        else -> "HEUTE"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
            Text(
                text = LecturerSchedulePlanner.headline(status),
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp)
            )
            if (occurrence != null) {
                Text(
                    text = occurrence.term.courseTitle + " · " +
                        "${LecturerSchedulePlanner.clock(occurrence.startMinute)} bis ${LecturerSchedulePlanner.clock(occurrence.endMinute)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onSurfaceMuted,
                    modifier = Modifier.padding(top = 2.dp)
                )
                RoomLocation.parse(occurrence.term.location)?.let { room ->
                    Spacer(Modifier.height(8.dp))
                    RoomPill(room = room, onOpenRoom = onOpenRoom)
                }
            }
            if (status is NowStatus.Running && status.next != null) {
                val next = status.next
                Text(
                    text = "Danach heute noch ${LecturerSchedulePlanner.clock(next.startMinute)}" +
                        (next.roomCode?.let { " in $it" } ?: "") + ": ${next.term.courseTitle}",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onSurfaceMuted,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun TermCard(time: String, term: LecturerTerm, rhythm: String?, onOpenRoom: (RoomRef) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val room = RoomLocation.parse(term.location)
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(HiUniRadii.card),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = time,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                rhythm?.let {
                    Surface(color = semantics.surfaceAlt, shape = RoundedCornerShape(8.dp)) {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelSmall,
                            color = semantics.onSurfaceMuted,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
            Text(
                text = term.courseTitle,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp)
            )
            term.courseType?.let {
                Text(text = it, style = MaterialTheme.typography.bodySmall, color = semantics.onSurfaceMuted)
            }
            if (room != null) {
                Spacer(Modifier.height(8.dp))
                RoomPill(room = room, onOpenRoom = onOpenRoom)
            }
        }
    }
}

/** Raum als Pill. Antippbar nur, wenn der Raumfinder den Raum zeigt. */
@Composable
private fun RoomPill(room: RoomRef, onOpenRoom: (RoomRef) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val label = if (room.type.isBlank()) room.code else "${room.code} · ${room.type}"
    if (room.inRoomFinder) {
        Surface(
            color = colors.primaryContainer,
            shape = RoundedCornerShape(HiUniRadii.pill),
            modifier = Modifier
                .clip(RoundedCornerShape(HiUniRadii.pill))
                .clickable(onClickLabel = "Im Raumfinder zeigen", onClick = { onOpenRoom(room) })
                .semantics { role = Role.Button }
        ) {
            Text(
                text = "$label ▸",
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }
    } else {
        Surface(
            color = semantics.surfaceAlt,
            shape = RoundedCornerShape(HiUniRadii.pill),
            modifier = Modifier.semantics { contentDescription = "Raum $label" }
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = semantics.onSurfaceMuted,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }
    }
}

@Composable
private fun HintRow(text: String) {
    val semantics = HiUniColors.semantics
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(HiUniRadii.tile))
            .background(semantics.surfaceAlt)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Icon(
            imageVector = Icons.Outlined.Info,
            contentDescription = null,
            tint = semantics.onSurfaceMuted,
            modifier = Modifier.size(16.dp)
        )
        Text(text = text, style = MaterialTheme.typography.bodySmall, color = semantics.onSurfaceMuted)
    }
}

@Composable
private fun InfoCard(title: String, body: String, accent: Color? = null) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(HiUniRadii.card),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = accent ?: colors.onSurface,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = semantics.onSurfaceMuted,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(Locale.GERMAN),
        style = MaterialTheme.typography.labelSmall,
        color = HiUniColors.semantics.onSurfaceMuted,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp)
    )
}

/** Kleine Aktions-Pill im Stil des Raumfinders. */
@Composable
private fun ActionPill(text: String, clickLabel: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.primaryContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .widthIn(min = 0.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = clickLabel, onClick = onClick)
            .semantics { role = Role.Button }
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = colors.primary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}
