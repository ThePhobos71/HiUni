package de.transio.hiuni.feature.mensa.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import de.transio.hiuni.ui.responsive.LocalWindowSizeClass
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LocalDining
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.transio.hiuni.core.common.isWeekend
import de.transio.hiuni.core.design.HiUniColors
import de.transio.hiuni.core.design.HiUniRadii
import de.transio.hiuni.feature.mensa.LocationMeals
import de.transio.hiuni.feature.mensa.data.Announcement
import de.transio.hiuni.feature.mensa.data.MealEntity
import de.transio.hiuni.feature.mensa.data.PriceGroup
import de.transio.hiuni.feature.mensa.data.priceLabelFor
import java.time.LocalDate
import java.util.Locale

/**
 * Mensen-Vergleich: je Standort eine Überschrift mit Zähler, darunter die
 * Gericht-Karten. Standorte ohne Treffer bleiben mit einem Hinweis sichtbar. Die
 * Hinweise der eigenen Mensa (Schließtage, Ausgaben) stehen direkt unter ihrer
 * Überschrift, weil man hier entscheidet, wohin man geht.
 */
@Composable
internal fun ComparisonList(
    sections: List<LocationMeals>,
    ownLocationId: Int?,
    ownAnnouncements: List<Announcement>,
    priceGroup: PriceGroup,
    onMealClick: (MealEntity) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        sections.forEach { section ->
            item(key = "location-${section.location.id}") {
                LocationSectionHeader(section = section, isOwn = section.location.id == ownLocationId)
            }
            if (section.location.id == ownLocationId) {
                items(
                    ownAnnouncements,
                    key = { "cmp-hint-" + it.date.toString() + "-" + it.text.hashCode() }
                ) { announcement ->
                    AnnouncementBanner(announcement = announcement)
                }
            }
            if (section.meals.isEmpty()) {
                item(key = "location-empty-${section.location.id}") {
                    Text(
                        text = if (section.total == 0) {
                            "Für diesen Tag liegt hier kein Speiseplan vor."
                        } else {
                            "Kein passendes Gericht für deine Filter."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = HiUniColors.semantics.onSurfaceMuted
                    )
                }
            }
            items(
                section.meals,
                key = { "cmp-" + it.sourceId + "-" + it.locationId + "-" + it.category }
            ) { meal ->
                MealCard(meal = meal, priceGroup = priceGroup, onClick = { onMealClick(meal) })
            }
        }
        item { Spacer(Modifier.height(80.dp)) }
    }
}

@Composable
private fun LocationSectionHeader(section: LocationMeals, isOwn: Boolean) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val shown = section.meals.size
    val count = when {
        section.total == 0 -> "Kein Angebot"
        shown == section.total -> if (shown == 1) "1 Gericht" else "$shown Gerichte"
        else -> "$shown von ${section.total}"
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
    ) {
        Text(
            text = section.location.name,
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (isOwn) {
            Surface(color = colors.primaryContainer, shape = RoundedCornerShape(8.dp)) {
                Text(
                    text = "Deine Mensa",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Text(
            text = count,
            style = MaterialTheme.typography.labelMedium,
            color = semantics.onSurfaceMuted
        )
    }
}

@Composable
internal fun MealList(
    announcements: List<Announcement>,
    meals: List<MealEntity>,
    selectedDate: LocalDate,
    priceGroup: PriceGroup,
    onMealClick: (MealEntity) -> Unit,
    /** Es gibt Gerichte, aber Preisgrenze oder Filter lassen keines übrig. */
    filteredOut: Boolean = false
) {
    val isEmpty = announcements.isEmpty() && meals.isEmpty()
    val isExpanded = LocalWindowSizeClass.current?.widthSizeClass == WindowWidthSizeClass.Expanded

    if (isExpanded) {
        // Tablet-Landscape: 2-Spalten-Grid. Announcements + Empty-State spannen
        // beide Spalten, damit der Hinweis-Banner nicht halb-breit wirkt.
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isEmpty) {
                item(
                    key = "empty-state",
                    span = { GridItemSpan(maxLineSpan) }
                ) {
                    EmptyStateCard(selectedDate = selectedDate, filteredOut = filteredOut)
                }
                return@LazyVerticalGrid
            }
            if (announcements.isNotEmpty()) {
                items(
                    announcements,
                    key = { it.date.toString() + "-" + it.text.hashCode() },
                    span = { GridItemSpan(maxLineSpan) }
                ) { announcement ->
                    AnnouncementBanner(announcement = announcement)
                }
            }
            items(
                meals,
                key = { it.sourceId + "-" + it.locationId + "-" + it.category }
            ) { meal ->
                MealCard(meal = meal, priceGroup = priceGroup, onClick = { onMealClick(meal) })
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(80.dp)) }
        }
        return
    }

    // Auch im Empty-State LazyColumn rendern, sonst frisst PullToRefreshBox
    // das Pull-Gesture nicht — das passiert v.a. bei Abend-Plan ohne Gerichte.
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (isEmpty) {
            item(key = "empty-state") {
                EmptyStateCard(selectedDate = selectedDate, filteredOut = filteredOut)
            }
            return@LazyColumn
        }
        if (announcements.isNotEmpty()) {
            items(announcements, key = { it.date.toString() + "-" + it.text.hashCode() }) { announcement ->
                AnnouncementBanner(announcement = announcement)
            }
        }
        items(meals, key = { it.sourceId + "-" + it.locationId + "-" + it.category }) { meal ->
            MealCard(meal = meal, priceGroup = priceGroup, onClick = { onMealClick(meal) })
        }
        item { Spacer(Modifier.height(80.dp)) }
    }
}

@Composable
private fun EmptyStateCard(selectedDate: LocalDate, filteredOut: Boolean = false) {
    val semantics = HiUniColors.semantics
    val message = if (filteredOut) {
        "Kein Gericht passt zu deinen Filtern. Nimm einen Filter heraus oder schau bei \"Alle Standorte\"."
    } else if (selectedDate.isWeekend()) {
        "Mensa hat am Wochenende geschlossen. Wähle einen Wochentag."
    } else {
        "Für diesen Tag liegen noch keine Daten vor. Pull-to-Refresh oder Aktualisieren versuchen."
    }
    Surface(
        color = semantics.surfaceAlt,
        shape = RoundedCornerShape(HiUniRadii.card),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
    ) {
        Column(
            modifier = Modifier.padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.LocalDining,
                contentDescription = null,
                tint = semantics.onSurfaceMuted
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = semantics.onSurfaceMuted
            )
        }
    }
}

@Composable
private fun AnnouncementBanner(announcement: Announcement) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    Surface(
        color = semantics.amberSurface,
        shape = RoundedCornerShape(HiUniRadii.card),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(HiUniRadii.tile))
                    .background(semantics.amber.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = semantics.amber,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "HINWEIS",
                    style = MaterialTheme.typography.labelSmall,
                    color = semantics.amber,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = announcement.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MealCard(meal: MealEntity, priceGroup: PriceGroup, onClick: () -> Unit) {
    val priceLabel = meal.priceLabelFor(priceGroup)
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val tagList = meal.tags.split(",").map { it.trim() }.filter { it.isNotBlank() }
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(HiUniRadii.card),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                role = Role.Button
                onClick(label = "Details anzeigen", action = null)
            }
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = meal.category.uppercase(Locale.GERMAN),
                        style = MaterialTheme.typography.labelSmall,
                        color = semantics.onSurfaceMuted
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = meal.name,
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.onSurface,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (priceLabel.isNotBlank()) {
                    Text(
                        text = priceLabel,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = colors.primary
                    )
                }
            }
            if (!meal.description.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = meal.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = semantics.onSurfaceMuted
                )
            }
            if (tagList.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = colors.outline.copy(alpha = 0.3f))
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    tagList.forEach { tag -> TagPill(label = tag) }
                }
            }
        }
    }
}

@Composable
private fun TagPill(label: String) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val isAllergen = label.startsWith("*")
    val displayLabel = if (isAllergen) label.removePrefix("*") else label
    val (background, foreground) = when {
        isAllergen -> semantics.redSurface to semantics.red
        displayLabel.contains("vegan", ignoreCase = true) -> semantics.greenSurface to semantics.green
        displayLabel.contains("veget", ignoreCase = true) -> semantics.greenSurface to semantics.green
        displayLabel.contains("fisch", ignoreCase = true) -> colors.primaryContainer to colors.primary
        displayLabel.contains("schwein", ignoreCase = true) -> semantics.amberSurface to semantics.amber
        displayLabel.contains("rind", ignoreCase = true) -> semantics.redSurface to semantics.red
        else -> semantics.surfaceAlt to semantics.onSurfaceMuted
    }
    Surface(color = background, shape = RoundedCornerShape(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            if (isAllergen) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = foreground,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = displayLabel,
                style = MaterialTheme.typography.labelSmall,
                color = foreground,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
