package de.transio.hiuni.feature.mensa

import de.transio.hiuni.feature.mensa.data.MealEntity
import de.transio.hiuni.feature.mensa.data.PriceGroup
import de.transio.hiuni.feature.settings.data.MensaLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Reine Logik des Mensen-Vergleichs: Abschnitte je Standort, Filter, Preisgrenze. */
class MensaComparisonTest {

    private val uni = MensaLocation(150, "Mensa Uni Hildesheim", "")
    private val cafeteria = MensaLocation(152, "Cafeteria Uni Hildesheim", "")
    private val hohnsen = MensaLocation(160, "Mensa HAWK Hohnsen", "")
    private val locations = listOf(uni, cafeteria, hohnsen)
    private val day = LocalDate.of(2026, 12, 7)

    private fun meal(
        name: String,
        loc: Int,
        student: Int? = 250,
        tags: String = "",
        category: String = "Essen 1",
        employee: Int? = student?.plus(100)
    ) = MealEntity(
        sourceId = "$name-$loc",
        locationId = loc,
        date = day,
        category = category,
        name = name,
        description = null,
        priceStudentCents = student,
        priceEmployeeCents = employee,
        priceGuestCents = null,
        tags = tags
    )

    private fun build(
        meals: List<MealEntity>,
        selected: Int? = 150,
        mealtime: Mealtime = Mealtime.MITTAG,
        diet: DietFilter? = null,
        cap: Boolean = false,
        group: PriceGroup = PriceGroup.STUDENT
    ) = MensaComparison.build(meals, locations, selected, mealtime, diet, cap, group)

    @Test
    fun `gewaehlter Standort steht oben, danach die feste Reihenfolge`() {
        val sections = build(listOf(meal("A", 150), meal("B", 152), meal("C", 160)), selected = 160)
        assertEquals(listOf(160, 150, 152), sections.map { it.location.id })
    }

    @Test
    fun `Gerichte je Standort sind nach Preis sortiert, ohne Preis zuletzt`() {
        val sections = build(listOf(meal("Teuer", 150, 390), meal("Ohne", 150, null, employee = null), meal("Billig", 150, 190)))
        assertEquals(listOf("Billig", "Teuer", "Ohne"), sections.first().meals.map { it.name })
    }

    @Test
    fun `Filter vegan laesst nur vegane Gerichte, Standorte ohne Treffer bleiben sichtbar`() {
        val sections = build(
            listOf(meal("Gemüsepfanne", 150, tags = "vegan"), meal("Currywurst", 150), meal("Suppe", 152)),
            diet = DietFilter.VEGAN
        )
        assertEquals(listOf("Gemüsepfanne"), sections[0].meals.map { it.name })
        assertEquals(2, sections[0].total)
        assertTrue(sections[1].meals.isEmpty())
        assertEquals(1, sections[1].total)
        assertEquals(0, sections[2].total)
    }

    @Test
    fun `unter 3 Euro ist strikt kleiner und rechnet mit der Preisgruppe`() {
        val meals = listOf(meal("Genau drei", 150, 300), meal("Knapp drunter", 150, 299), meal("Studi billig", 150, 250, employee = 350))
        assertEquals(
            listOf("Studi billig", "Knapp drunter"),
            build(meals, cap = true).first().meals.map { it.name }
        )
        assertEquals(
            emptyList<String>(),
            build(meals.takeLast(1), cap = true, group = PriceGroup.EMPLOYEE).first().meals.map { it.name }
        )
    }

    @Test
    fun `Gericht ohne Preis faellt bei aktiver Preisgrenze heraus`() {
        assertFalse(MensaComparison.underCap(meal("Ohne", 150, null, employee = null), PriceGroup.STUDENT))
        assertTrue(MensaComparison.underCap(meal("Suppe", 150, 190), PriceGroup.STUDENT))
    }

    @Test
    fun `abends zaehlen nur Abendgerichte`() {
        val sections = build(
            listOf(meal("Mittag", 150), meal("Abendpasta", 150, category = "Abend · Essen 1")),
            mealtime = Mealtime.ABEND
        )
        assertEquals(listOf("Abendpasta"), sections.first().meals.map { it.name })
        assertEquals("Essen 1", sections.first().meals.first().category)
        assertEquals(1, sections.first().total)
    }

    @Test
    fun `Gerichte unbekannter Standorte werden ignoriert`() {
        val sections = build(listOf(meal("Fremd", 999)))
        assertTrue(sections.all { it.meals.isEmpty() })
    }
}
