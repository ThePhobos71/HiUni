package de.transio.hiuni.feature.mensa

import de.transio.hiuni.core.common.LoadStatus
import de.transio.hiuni.feature.settings.data.HildesheimLocations
import de.transio.hiuni.feature.mensa.data.Announcement
import de.transio.hiuni.feature.mensa.data.MealEntity
import de.transio.hiuni.feature.mensa.data.OpeningHourBlock
import de.transio.hiuni.feature.mensa.data.PriceGroup
import java.time.LocalDate
import java.time.LocalTime

enum class Mealtime(val label: String, val from: LocalTime, val to: LocalTime, val apiToken: String) {
    MITTAG("Mittag", LocalTime.of(11, 30), LocalTime.of(14, 30), "noon"),
    ABEND("Abend", LocalTime.of(17, 30), LocalTime.of(20, 0), "evening");

    companion object {
        fun autoSelect(now: LocalTime = LocalTime.now()): Mealtime =
            if (now.isBefore(LocalTime.of(14, 0))) MITTAG else ABEND
    }
}

/**
 * Ernährungs-/Präferenzen-Filter über die `tags`-Spalte der Mensa-Gerichte.
 * Ersetzt die alte „Essen 1 / Essen 2 / Beilage"-Kategorie-Pille, die für den
 * User wenig bedeutete — Präferenzen sind das, wonach man tatsächlich filtert.
 *
 * Positive Filterung: jedes Gericht muss mindestens ein Tag-Match haben.
 */
enum class DietFilter(val label: String, private val matcher: (List<String>) -> Boolean) {
    VEGAN("Vegan", { tags -> tags.any { it.contains("vegan", ignoreCase = true) } }),
    VEGETARISCH("Vegetarisch", { tags ->
        tags.any { it.contains("veget", ignoreCase = true) || it.contains("vegan", ignoreCase = true) }
    }),
    FISCH("Fisch", { tags -> tags.any { it.contains("fisch", ignoreCase = true) } }),
    GEFLUEGEL("Geflügel", { tags -> tags.any { it.contains("geflügel", ignoreCase = true) } }),
    SCHWEIN("Schwein", { tags -> tags.any { it.contains("schwein", ignoreCase = true) } }),
    RIND("Rind", { tags -> tags.any { it.contains("rind", ignoreCase = true) } }),
    KLIMA("Klimaessen", { tags -> tags.any { it.contains("klima", ignoreCase = true) } });

    fun matches(meal: MealEntity): Boolean = matcher(splitTags(meal))

    companion object {
        private fun splitTags(meal: MealEntity): List<String> =
            meal.tags.split(",").map { it.trim() }.filter { it.isNotBlank() }
    }
}

data class MensaUiState(
    val selectedDate: LocalDate = LocalDate.now(),
    val selectedMealtime: Mealtime = Mealtime.autoSelect(),
    val availableDates: List<LocalDate> = emptyList(),
    val mealsByCategory: Map<String, List<MealEntity>> = emptyMap(),
    val activeDietFilter: DietFilter? = null,
    val announcements: List<Announcement> = emptyList(),
    /**
     * Vereinheitlichter Lade-/Fehler-Status (siehe [LoadStatus]). `isLoading`
     * = Erst-Load ohne Cache (Skeleton), `isRefreshing` = Pull-to-Refresh über
     * vorhandenem Cache, `error` = Fehlermeldung. Die delegierenden Accessoren
     * unten halten `state.isLoading`/`isRefreshing`/`errorMessage` in Screens
     * und Tests unverändert lesbar.
     */
    val load: LoadStatus = LoadStatus.Idle,
    val isSearchOpen: Boolean = false,
    val searchQuery: String = "",
    val searchResults: List<MealEntity> = emptyList(),
    /** Aktuell gewählte Mensa-Location. Wird fürs Opening-Hours-Lookup gebraucht. */
    val mensaLocationId: Int? = null,
    /** Gerichtsdetail-Sheet — null = zu, sonst das Gericht das angeklickt wurde. */
    val mealDetail: MealEntity? = null,
    /** Prozessweiter Netz-Status (aus ConnectivityObserver). Für die Stale-/Offline-Kennzeichnung. */
    val isOnline: Boolean = true,
    /** Epoch-ms des letzten erfolgreichen Speiseplan-Refresh (0 = nie). Speist das StalenessLabel. */
    val lastRefreshEpoch: Long = 0L,
    /**
     * `false` bis Room den Speiseplan für den gewählten Tag zum ersten Mal geliefert hat.
     * Unterscheidet „noch nicht gelesen" von „gelesen und leer", damit der Empty-State
     * nicht kurz aufblitzt, bevor der Cache da ist.
     */
    val isContentLoaded: Boolean = false,
    /** Persistierte Öffnungszeiten der Location; leer = Fallback-Slots aus [Mealtime]. */
    val openingHours: List<OpeningHourBlock> = emptyList(),
    /** Effektive Preisgruppe (Einstellung oder aus dem Uni-Login erkannt); steuert alle Preisanzeigen. */
    val priceGroup: PriceGroup = PriceGroup.STUDENT,
    /** Gemerkte Stichwörter des Lieblingsgericht-Alarms (Stern im Gerichtsdetail). */
    val favoriteKeywords: List<String> = emptyList(),
    /** Das zuletzt eingegebene Stichwort wurde abgelehnt (zu kurz, doppelt, Liste voll). */
    val favoriteKeywordRejected: Boolean = false,
    /** Pill "Alle Standorte": statt der eigenen Mensa der Vergleich aller Standorte. */
    val compareAll: Boolean = false,
    /** Pill "Unter 3 €": nur Gerichte unter [MensaComparison.PRICE_CAP_CENTS] in der eigenen Preisgruppe. */
    val priceCapActive: Boolean = false,
    /** Gerichte aller Standorte für den gewählten Tag, ungefiltert. Quelle für [comparison]. */
    val allLocationMeals: List<MealEntity> = emptyList()
) {
    /** Abschnitte des Mensen-Vergleichs, leer solange [compareAll] aus ist. */
    val comparison: List<LocationMeals>
        get() = if (!compareAll) {
            emptyList()
        } else {
            MensaComparison.build(
                meals = allLocationMeals,
                locations = HildesheimLocations,
                selectedLocationId = mensaLocationId,
                mealtime = selectedMealtime,
                dietFilter = activeDietFilter,
                priceCapActive = priceCapActive,
                priceGroup = priceGroup
            )
        }

    /** Gerichte, aus denen die angebotenen Filter-Pills berechnet werden. */
    private val filterBasis: List<MealEntity>
        get() = if (compareAll) {
            allLocationMeals.filter { matchesMealtime(it, selectedMealtime) }
        } else {
            mealsByCategory.values.flatten()
        }

    val isRefreshing: Boolean get() = load.isRefreshing
    val isLoading: Boolean get() = load.isLoading
    val errorMessage: String? get() = load.error

    /**
     * Ist für den aktuell gewählten Tag/Slot überhaupt etwas im Cache? Steuert
     * ob Fehler/Loading als Vollbild-State (ErrorState/Skeleton) erscheinen oder
     * — bei vorhandenen Stale-Daten — nur als Snackbar.
     */
    val hasContent: Boolean
        get() = mealsByCategory.isNotEmpty() || announcements.isNotEmpty() ||
            (compareAll && comparison.any { it.total > 0 })

    /** Skeleton nur beim Erst-Load ohne jeden Cache (`isLoading` ist bei Cache schon `false`). */
    val showSkeleton: Boolean
        get() = isContentLoaded && isLoading && !hasContent

    /** Leer-Hinweis erst, wenn sicher feststeht, dass für Tag und Slot nichts kommt. */
    val showEmptyState: Boolean
        get() = isContentLoaded && !hasContent && !showSkeleton && errorMessage == null

    /**
     * Die eigene Mensa hat an dem Tag Gerichte, aber Preisgrenze oder Filter lassen
     * keines übrig. Dann heißt der Leer-Hinweis "passt nicht zu deinen Filtern" und
     * nicht "keine Daten".
     */
    val isFilteredEmpty: Boolean
        get() = !compareAll && mealsByCategory.isNotEmpty() && visibleMeals.isEmpty() &&
            (priceCapActive || activeDietFilter != null)

    val visibleMeals: List<MealEntity>
        get() {
            val all = mealsByCategory.values.flatten()
                .filter { !priceCapActive || MensaComparison.underCap(it, priceGroup) }
            val filter = activeDietFilter ?: return all
            return all.filter { filter.matches(it) }
        }

    /**
     * Welche Diet-Filter haben heute überhaupt Treffer? Damit das UI keine
     * leeren "Schwein"-Pillen anbietet, wenn nirgends Schwein gekocht wird.
     */
    val availableDietFilters: List<DietFilter>
        get() {
            val all = filterBasis
            return DietFilter.entries.filter { f -> all.any { f.matches(it) } }
        }
}
