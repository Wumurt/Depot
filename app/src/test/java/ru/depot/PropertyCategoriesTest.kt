package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*

class PropertyCategoriesTest {
    private val property = Property("studio", "Студия", Category.OTHER, Money("150".toBigDecimal(), Fx.RUB),
        Money("40".toBigDecimal(), Fx.RUB), null, customCategoryId = "art")

    @Test fun customCategoryIsShownInValuationAndSurvivesBackup() {
        val original = Book(properties = listOf(property)).withPropertyCategory("art", " Коллекция ", Stamp(1, "local"))
        val book = Codec.book(Codec.encodeBook(original))
        assertEquals(original, book)
        assertEquals("Коллекция", book.propertyCategoryTitle(property))
        assertEquals("Коллекция", balanceParts(book, MarketCache()).assets.single().detail)
        assertEquals("Коллекция", balanceParts(book, MarketCache()).debts.single().detail)
        assertEquals("Коллекция", analyze(book, MarketCache(), Fx.RUB).allocation.single().title)
    }

    @Test fun renameAndDeletionMergeWithoutRemovingAnyProperty() {
        val shared = Book(properties = listOf(property)).withPropertyCategory("art", "Коллекция", Stamp(1, "local"))
        val renamed = shared.withPropertyCategory("art", "Картины", Stamp(2, "phone"))
        assertEquals("Картины", shared.merge(renamed).propertyCategoryTitle(property))
        val deleted = shared.withoutPropertyCategory("art", Stamp(3, "tablet"))
        val merged = renamed.merge(deleted)
        assertTrue(merged.activePropertyCategories.isEmpty())
        assertEquals(property, merged.activeProperties.single())
        assertEquals("Другое", merged.propertyCategoryTitle(property))
        assertEquals(Stamp(4, "phone"), merged.nextStamp("phone"))
        assertEquals(merged, Codec.book(Codec.encodeBook(merged)))
    }

    @Test fun distinguishesSameNamedCategoriesFromConcurrentDevices() {
        val phone = Book().withPropertyCategory("art", "Коллекция", Stamp(1, "phone"))
        val tablet = Book().withPropertyCategory("books", "Коллекция", Stamp(1, "tablet"))
        val merged = phone.merge(tablet).copy(properties = listOf(property, property.copy(id = "bookshelf", customCategoryId = "books")))
        assertEquals(2, merged.activeProperties.map(merged::propertyCategoryTitle).distinct().size)
        assertEquals(2, analyze(merged, MarketCache(), Fx.RUB).allocation.size)
    }

    @Test fun locallyRejectsBuiltinAndDuplicateNames() {
        val book = Book().withPropertyCategory("art", "Картины", Stamp(1, "local"))
        assertThrows(IllegalArgumentException::class.java) {
            book.withPropertyCategory("other", " картины ", Stamp(2, "local"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            book.withPropertyCategory("other", "Транспорт", Stamp(2, "local"))
        }
    }
}
