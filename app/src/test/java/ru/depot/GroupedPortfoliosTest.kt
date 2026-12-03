package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*

class GroupedPortfoliosTest {
    private val book = Codec.book(checkNotNull(javaClass.getResourceAsStream("/demo/holdings.json")).use { it.readBytes() })

    @Test fun demoEquitiesGroupShowsTwoExpandablePortfolios() {
        val rows = book.groupAssetRows(book.assetRefs("demo-group-equities"))
        assertEquals(listOf("demo-moex", "demo-sp500"), rows.map { it.portfolio?.id })
        assertEquals(listOf(10, 10), rows.map { it.assets.size })
    }

    @Test fun keepsLegacyMembershipWhenOnePortfolioIsSplitAcrossGroups() {
        val lot = AssetRef(AssetKind.LOT, "demo-moex-sber")
        val split = book.withAssetPlaced(lot, "demo-group-real-estate", Stamp(2, "phone"))
        val equities = split.groupAssetRows(split.assetRefs("demo-group-equities"))
        val realEstate = split.groupAssetRows(split.assetRefs("demo-group-real-estate"))
        assertEquals(9, equities.first().assets.size)
        assertEquals(listOf(lot), realEstate.single { it.portfolio?.id == "demo-moex" }.assets)
        assertEquals(3, realEstate.count { it.portfolio == null })
    }

    @Test fun portfolioUsesNativeValueWhenTheDisplayRateIsMissing() {
        val market = Codec.market(checkNotNull(javaClass.getResourceAsStream("/demo/market.json")).use { it.readBytes() })
        val row = overviewPortfolio(book.activePortfolios.single { it.id == "demo-sp500" },
            book.tradeReport("demo-sp500").openLots, market.copy(rates = Rates()), Fx.RUB)
        val (value, currency) = row.valueForCurrency(Fx.RUB)
        assertEquals(Fx.USD, currency)
        assertEquals("30186.25", value.amount?.setScale(2)?.toPlainString())
    }

    @Test fun movingPortfolioDoesNotOverwriteAnIndependentTransferOfProperty() {
        val group = "demo-group-equities"
        val target = "demo-group-real-estate"
        val car = AssetRef(AssetKind.PROPERTY, "demo-car")
        val starting = book.withAssetPlaced(car, group, Stamp(2, "phone"))
        val movedProperty = starting.withAssetPlaced(car, target, Stamp(3, "a"))
        val reordered = starting.withGroupedAssetMoved(group, "portfolio:demo-moex", 1, Stamp(3, "z"))
        assertTrue(car in reordered.merge(movedProperty).assetRefs(target))
    }

    @Test fun movingOnePortfolioRowMovesItsEntireBlock() {
        val group = "demo-group-equities"
        val car = AssetRef(AssetKind.PROPERTY, "demo-car")
        val mixed = book.withAssetPlaced(car, group, Stamp(2, "phone"))
        val original = mixed.groupAssetRows(mixed.assetRefs(group))
        val moved = mixed.withGroupedAssetMoved(group, original.first().key, 2, Stamp(3, "phone"))
        val restored = Codec.book(Codec.encodeBook(moved))
        assertEquals(listOf(original[1], original[2], original[0]), restored.groupAssetRows(restored.assetRefs(group)))
        assertEquals(mixed.assetRefs(group).toSet(), restored.assetRefs(group).toSet())
    }
}
