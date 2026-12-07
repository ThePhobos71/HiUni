package de.transio.hiuni.feature.mensa

import de.transio.hiuni.feature.mensa.data.MealEntity
import de.transio.hiuni.feature.mensa.data.PriceGroup
import de.transio.hiuni.feature.mensa.data.priceFor
import de.transio.hiuni.feature.settings.data.MensaLocation

/**
 * Ein Abschnitt des Mensen-Vergleichs.
 *
 * @property meals die Gerichte nach Tageszeit, Filter und Preisgrenze.
 * @property total alle Gerichte des Standorts zur Tageszeit, ohne Filter. Daraus
 *   entsteht der Zähler "3 von 13" und die Unterscheidung "kein Angebot" (0) von
 *   "kein passendes Gericht".
 */
data class LocationMeals(
    val location: MensaLocation,
    val meals: List<MealEntity>,
    val total: Int
)

/**
 * Reine, Android-freie Logik des Mensen-Vergleichs: aus den Gerichten aller
 * Standorte eines Tages werden Abschnitte je Standort.
 */
object MensaComparison {

    /** Grenze der Pill "Unter 3 €", in Cent. Strikt kleiner zählt. */
    const val PRICE_CAP_CENTS = 300

    /** Liegt der Preis der eigenen Preisgruppe unter der Grenze? Ohne Preis: nein. */
    fun underCap(meal: MealEntity, group: PriceGroup): Boolean {
        val cents = meal.priceFor(group)?.cents ?: return false
        return cents < PRICE_CAP_CENTS
    }

    /**
     * @param meals              Gerichte aller Standorte für einen Tag.
     * @param locations          bekannte Standorte in fester Reihenfolge.
     * @param selectedLocationId die eigene Mensa, ihr Abschnitt steht oben.
     * @param priceCapActive     Pill "Unter 3 €" an.
     */
    fun build(
        meals: List<MealEntity>,
        locations: List<MensaLocation>,
        selectedLocationId: Int?,
        mealtime: Mealtime,
        dietFilter: DietFilter?,
        priceCapActive: Boolean,
        priceGroup: PriceGroup
    ): List<LocationMeals> {
        val ordered = locations.sortedBy { if (it.id == selectedLocationId) 0 else 1 }
        val byLocation = meals.filter { matchesMealtime(it, mealtime) }.groupBy { it.locationId }
        return ordered.map { location ->
            val all = byLocation[location.id].orEmpty()
            val visible = all
                .filter { dietFilter == null || dietFilter.matches(it) }
                .filter { !priceCapActive || underCap(it, priceGroup) }
                .sortedWith(
                    compareBy<MealEntity> { it.priceFor(priceGroup)?.cents ?: Int.MAX_VALUE }.thenBy { it.name }
                )
                .map { it.copy(category = stripMealtimePrefix(it.category)) }
            LocationMeals(location = location, meals = visible, total = all.size)
        }
    }
}

/** Gehört das Gericht zur Tageszeit? Abendgerichte tragen das Präfix "Abend" in der Kategorie. */
internal fun matchesMealtime(meal: MealEntity, mealtime: Mealtime): Boolean {
    val isEvening = meal.category.startsWith("Abend", ignoreCase = true)
    return when (mealtime) {
        Mealtime.MITTAG -> !isEvening && !meal.category.startsWith("Frühstück", ignoreCase = true)
        Mealtime.ABEND -> isEvening
    }
}

internal fun stripMealtimePrefix(category: String): String =
    category.removePrefix("Abend · ").removePrefix("Frühstück · ").ifBlank { "Hauptgericht" }
