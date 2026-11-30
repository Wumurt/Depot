package ru.depot

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate

class AssetGroupsTest {
    private val lot = AssetRef(AssetKind.LOT, "same")
    private val property = AssetRef(AssetKind.PROPERTY, "same")
    private val account = AssetRef(AssetKind.ACCOUNT, "same")
    private val money = Money(BigDecimal.ONE, Fx.RUB)
    private val portfolio = Portfolio("p", "Портфель")
    private val purchase = Lot(lot.id, portfolio.id, Listing("TEST", "Тест", "", Fx.RUB),
        BigDecimal.ONE, money, BigDecimal.ZERO, LocalDate.parse("2026-01-01"), null)
    private val house = Property(property.id, "Дом", Category.HOME, money, null, null)
    private val deposit = FinancialAccount(account.id, "Вклад", AccountType.DEPOSIT, money)
    private val removed = purchase.copy(id = "removed", deleted = true)
    private val book = Book(
        portfolios = listOf(portfolio),
        lots = listOf(removed, purchase),
        properties = listOf(house),
        accounts = listOf(FinancialAccount("debt", "Кредит", AccountType.CREDIT, money), deposit),
    )

    @Test fun assetsWithoutPlacementsDefaultToOneDeterministicList() {
        assertEquals(listOf(lot, property, account), book.assetRefs(null))
        assertTrue(book.assetRefs("missing").isEmpty())
        assertTrue(book.activeAssetGroups.isEmpty())
        assertEquals(listOf(lot, property, account), Codec.book(Codec.encodeBook(book)).assetRefs(null))
    }

    @Test fun contiguousMovesStayWithinTheirGroup() {
        val moved = book.withAssetMoved(account, -1, Stamp(1, "a"))
        assertEquals(listOf(lot, account, property), moved.assetRefs(null))
        val grouped = moved.withAssetGroup("g", "Резерв", Stamp(2, "a"))
            .withAssetPlaced(account, "g", Stamp(3, "a"))
            .withAssetPlaced(lot, "g", Stamp(4, "a"))
        assertEquals(listOf(property), grouped.assetRefs(null))
        assertEquals(listOf(account, lot), grouped.assetRefs("g"))
        assertEquals(listOf(lot, account), grouped.withAssetMoved(account, 1, Stamp(5, "a")).assetRefs("g"))
        assertEquals(grouped, grouped.withAssetMoved(account, -1, Stamp(5, "a")))
        assertEquals(grouped, grouped.withAssetMoved(account, 2, Stamp(5, "a")))
        assertEquals(listOf(property, account), grouped.withAssetPlaced(account, null, Stamp(5, "a")).assetRefs(null))
    }

    @Test fun groupsAppendMoveAndKeepTheirPositionWhenRenamed() {
        val grouped = book.withAssetGroup("z", "Первый", Stamp(1, "a"))
            .withAssetGroup("a", "Второй", Stamp(2, "a"))
            .withAssetGroup("m", "Третий", Stamp(3, "a"))
        assertEquals(listOf("z", "a", "m"), grouped.activeAssetGroups.map { it.id })
        val moved = grouped.withAssetGroupMoved("z", 1, Stamp(4, "a"))
            .withAssetGroup("m", "Новое имя", Stamp(5, "a"))
        assertEquals(listOf("a", "z", "m"), moved.activeAssetGroups.map { it.id })
        assertEquals(listOf("Второй", "Первый", "Новое имя"), moved.activeAssetGroups.map { it.name })
        assertEquals(moved, moved.withAssetGroupMoved("m", 1, Stamp(6, "a")))
        assertEquals(moved, moved.withAssetGroupMoved("not-a-group", -1, Stamp(6, "a")))
    }

    @Test fun deletionPreservesAssetsAndAnOlderCopyCannotRestoreTheGroup() {
        val grouped = book.withAssetGroup("g", "Резерв", Stamp(1, "a"))
            .withAssetPlaced(account, "g", Stamp(2, "a"))
        val deleted = grouped.withoutAssetGroup("g", Stamp(3, "a"))
        val merged = grouped.merge(deleted)
        assertTrue(merged.activeAssetGroups.isEmpty())
        assertTrue(merged.assetRefs("g").isEmpty())
        assertEquals(setOf(lot, property, account), merged.assetRefs(null).toSet())
        assertEquals(grouped.activeAccounts, merged.activeAccounts)
        assertEquals(merged, merged.withAssetGroup("g", "Старая форма", Stamp(4, "a")))
        assertEquals(merged, merged.withAssetPlaced(property, "g", Stamp(4, "a")))
        assertEquals(merged, merged.withoutAssetGroup("g", Stamp(4, "a")))

        val roundTripped = Codec.book(Codec.encodeBook(merged))
        assertEquals(merged, roundTripped)
        assertTrue(roundTripped.merge(grouped).activeAssetGroups.isEmpty())
    }

    @Test fun staleOrNonAssetReferencesDoNotCreatePlacementRecords() {
        val grouped = book.withAssetGroup("g", "Резерв", Stamp(1, "a"))
        val stale = listOf(AssetRef(AssetKind.LOT, "removed"), AssetRef(AssetKind.LOT, "unknown"),
            AssetRef(AssetKind.ACCOUNT, "debt"))
        for (asset in stale) {
            assertEquals(grouped, grouped.withAssetPlaced(asset, "g", Stamp(2, "a")))
            assertEquals(grouped, grouped.withAssetMoved(asset, -1, Stamp(2, "a")))
        }
        assertEquals(grouped, grouped.withAssetPlaced(lot, "missing", Stamp(2, "a")))
        assertEquals(grouped, grouped.withAssetPlaced(lot, null, Stamp(2, "a")))
    }

    @Test fun concurrentEditsMergePlacementsAndAssetDataIndependently() {
        val base = book.withAssetGroup("g", "Резерв", Stamp(1, "a"))
            .withAssetGroup("other", "Другое", Stamp(2, "a"))
        val left = base.withAssetPlaced(lot, "g", Stamp(3, "a"))
        val right = base.withAssetPlaced(property, "other", Stamp(3, "b"))
            .copy(lots = listOf(purchase.copy(quantity = BigDecimal.TEN, stamp = Stamp(4, "b"))))
        val merged = left.merge(right)
        assertEquals(merged, right.merge(left))
        assertEquals(listOf(lot), merged.assetRefs("g"))
        assertEquals(listOf(property), merged.assetRefs("other"))
        assertEquals(listOf(account), merged.assetRefs(null))
        assertEquals(BigDecimal.TEN, merged.activeLots.single().quantity)
        assertEquals(5L, merged.nextStamp("a").counter)
        assertEquals(4L, left.nextStamp("a").counter)
    }

    @Test fun groupMovesCanCrossEqualRanksFromConcurrentCreation() {
        val base = Book().withAssetGroup("first", "Первый", Stamp(1, "a"))
        val left = base.withAssetGroup("second", "Второй", Stamp(2, "a"))
        val right = base.withAssetGroup("third", "Третий", Stamp(2, "b"))
        val merged = left.merge(right)
        val moved = merged.withAssetGroupMoved("first", 1, Stamp(3, "a"))
        assertEquals(listOf("second", "first", "third"), moved.activeAssetGroups.map { it.id })
        assertEquals(moved, Codec.book(Codec.encodeBook(moved)))
    }

    @Test fun concurrentReorderCannotRestoreADeletedGroup() {
        val first = book.withAssetGroup("first", "Первый", Stamp(1, "a"))
        val left = first.withAssetGroup("second", "Второй", Stamp(2, "a"))
        val right = first.withAssetGroup("third", "Третий", Stamp(2, "b"))
        val base = left.merge(right).withAssetPlaced(account, "second", Stamp(3, "a"))
        val deleted = base.withoutAssetGroup("second", Stamp(4, "a"))
        val reordered = base.withAssetGroupMoved("first", 1, Stamp(4, "b"))
        assertEquals(listOf("second", "first", "third"), reordered.activeAssetGroups.map { it.id })

        val merged = deleted.merge(reordered)
        assertEquals(merged, reordered.merge(deleted))
        assertEquals(listOf("first", "third"), merged.activeAssetGroups.map { it.id })
        assertTrue(account in merged.assetRefs(null))
        assertEquals(5L, merged.nextStamp("a").counter)
    }

    @Test fun onlyOrganizationUsesVersionFourAndRoundTripsWithImportedLots() {
        val old = book.copy(accounts = emptyList())
        val imported = book.copy(lots = listOf(purchase.copy(unitCost = null, quantityAsOf = purchase.purchased)))
        assertEquals(1, version(Codec.encodeBook(old)))
        assertEquals(2, version(Codec.encodeBook(book)))
        assertEquals(3, version(Codec.encodeBook(imported)))
        val moved = imported.withAssetMoved(account, -1, Stamp(1, "a"))
        val bytes = Codec.encodeBook(moved)
        assertEquals(4, version(bytes))
        assertEquals(listOf(lot, account, property), Codec.book(bytes).assetRefs(null))
        assertEquals(moved, Codec.book(bytes))
    }

    private fun version(bytes: ByteArray) = JSONObject(bytes.decodeToString()).getInt("version")
}
