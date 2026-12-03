package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.time.LocalDate

class PropertyOrderTest {
    private val custom = PropertyCategory("art", "Антиквариат")
    private val book = Book(propertyCategories = listOf(custom), properties = listOf(
        item("c", "Шлем", "200", Fx.USD, "20", Fx.USD),
        item("b", "Гараж", "5000", Fx.RUB, "5000", Fx.RUB, Category.OTHER, custom.id),
        item("a", "Автомобиль", "6000", Fx.RUB, null, Fx.RUB),
        item("d", "Яхта", "200", Fx.EUR, null, Fx.RUB),
    ))
    private val rates = Rates(LocalDate.of(2026, 12, 1), mapOf(Fx.USD to "90".toBigDecimal()))

    @Test fun sortsEstimatedValuesAndDebtsInTheDisplayCurrencyWithMissingValuesLast() {
        assertEquals(listOf("a", "b", "c", "d"), book.sortedProperties(PropertySort.NAME_ASC, rates, Fx.RUB).ids())
        assertEquals(listOf("c", "a", "b", "d"), book.sortedProperties(PropertySort.VALUE_DESC, rates, Fx.RUB).ids())
        assertEquals(listOf("b", "c", "a", "d"), book.sortedProperties(PropertySort.DEBT_DESC, rates, Fx.RUB).ids())
        assertEquals(listOf("b", "a", "c", "d"), book.sortedProperties(PropertySort.TYPE_ASC, rates, Fx.RUB).ids())
    }

    @Test fun movingSeveralPlacesRoundTripsAndKeepsConcurrentValueEdits() {
        val reordered = book.withPropertyMoved("c", -2, Stamp(1, "phone"))
        assertEquals(listOf("c", "a", "b", "d"), reordered.sortedProperties(PropertySort.MANUAL, rates, Fx.RUB).ids())
        val changed = book.properties.first().copy(value = Money("230".toBigDecimal(), Fx.USD), stamp = Stamp(1, "tablet"))
        val edited = book.copy(properties = book.properties.map { if (it.id == changed.id) changed else it })
        val restored = Codec.book(Codec.encodeBook(reordered)).merge(edited)
        assertEquals(changed, restored.activeProperties.single { it.id == "c" })
        assertEquals(listOf("c", "a", "b", "d"), restored.sortedProperties(PropertySort.MANUAL, rates, Fx.RUB).ids())
        assertEquals(listOf("a", "b", "c", "d"), restored.sortedProperties(PropertySort.NAME_ASC, rates, Fx.RUB).ids())
        assertEquals(Stamp(2, "phone"), restored.nextStamp("phone"))
    }

    @Test fun concurrentFirstMovesKeepBothChangedRanks() {
        val phone = book.withPropertyMoved("a", 3, Stamp(1, "phone"))
        val tablet = book.withPropertyMoved("c", -2, Stamp(1, "tablet"))
        assertEquals(listOf("c", "b", "d", "a"), phone.merge(tablet).sortedProperties(PropertySort.MANUAL, rates, Fx.RUB).ids())
    }

    @Test fun sharedMovementAllowsDraggingAcrossMultipleRows() {
        assertEquals(0f, orderScrollStep(300f, 50f, 500f, 50f, 12f), 0.001f)
        assertEquals(6f, orderScrollStep(475f, 50f, 500f, 50f, 12f), 0.001f)
        assertEquals(-12f, orderScrollStep(45f, 50f, 500f, 50f, 12f), 0.001f)
        assertEquals(2, reorderOffset(0, 40f, 160f, mapOf(0 to 40f, 1 to 115f, 2 to 193f, 3 to 260f)))
        assertEquals(-2, reorderOffset(3, 260f, -155f, mapOf(0 to 40f, 1 to 115f, 2 to 193f, 3 to 260f)))
        assertEquals(0, reorderOffset(1, 115f, 50f, mapOf(0 to 40f, 1 to 115f, 2 to 193f)))
        val groups = (1..4).fold(Book()) { acc, rank -> acc.withAssetGroup("g$rank", "Группа $rank", Stamp(rank.toLong(), "phone")) }
        assertEquals(listOf("g2", "g3", "g4", "g1"),
            groups.withAssetGroupMoved("g1", 3, Stamp(5, "phone")).activeAssetGroups.map(AssetGroup::id))
    }

    private fun List<Property>.ids() = map(Property::id)

    private fun item(id: String, name: String, value: String, currency: Fx, debt: String?, debtFx: Fx,
                     category: Category = Category.CAR, customId: String? = null) =
        Property(id, name, category, Money(value.toBigDecimal(), currency), debt?.let { Money(it.toBigDecimal(), debtFx) },
            null, customCategoryId = customId)
}
