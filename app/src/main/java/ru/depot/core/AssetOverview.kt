package ru.depot.core

import java.math.BigDecimal
import java.text.Collator
import java.util.Locale

internal enum class AssetSort(val title: String) {
    VALUE_DESC("Стоимость по убыванию"), VALUE_ASC("Стоимость по возрастанию"),
    NAME_ASC("Название от А до Я"), NAME_DESC("Название от Я до А");

    fun <T> sorted(items: List<T>, title: (T) -> String, amount: (T) -> BigDecimal?): List<T> {
        val collator = Collator.getInstance(Locale.forLanguageTag("ru-RU"))
        val byName = Comparator<T> { first, second -> collator.compare(title(first), title(second)) }
        return when (this) {
            NAME_ASC -> items.sortedWith(byName)
            NAME_DESC -> items.sortedWith(byName.reversed())
            VALUE_DESC, VALUE_ASC -> {
                val byValue = if (this == VALUE_DESC) compareByDescending(amount) else compareBy(amount)
                items.sortedWith(compareBy<T> { amount(it) == null }.then(byValue).then(byName))
            }
        }
    }
}

internal data class OverviewValue(val amount: BigDecimal?, val approximate: Boolean = false)

internal data class OverviewPosition(val holding: Holding, val value: OverviewValue, val nativeValue: OverviewValue)

internal sealed interface OverviewAsset {
    val title: String
    val value: OverviewValue

    data class Separate(val entry: ValuationLine, override val value: OverviewValue) : OverviewAsset {
        override val title get() = entry.title
    }

    data class PortfolioRow(val portfolio: Portfolio, val positions: List<OverviewPosition>, override val value: OverviewValue) : OverviewAsset {
        override val title get() = portfolio.name

        fun valueForCurrency(preferred: Fx): Pair<OverviewValue, Fx> {
            val native = positions.map { it.holding.listing.currency }.distinct().singleOrNull()
            return if (value.amount == null && native != null) positions.map(OverviewPosition::nativeValue).total() to native
            else value to preferred
        }
    }
}

internal fun overviewAssets(book: Book, market: MarketCache, currency: Fx): List<OverviewAsset> = buildList {
    val report = book.tradeReport()
    val byPortfolio = report.openLots.groupBy { it.lot.portfolioId }
    for (portfolio in book.activePortfolios) {
        val lots = byPortfolio[portfolio.id].orEmpty()
        if (lots.isEmpty()) continue
        add(overviewPortfolio(portfolio, lots, market, currency))
    }
    for (entry in balanceParts(book, market).assets) {
        if (entry.ref.kind == AssetKind.LOT) continue
        add(OverviewAsset.Separate(entry, OverviewValue(entry.amount?.let { market.rates.convert(it, entry.currency, currency) })))
    }
}

internal fun overviewPortfolio(portfolio: Portfolio, lots: List<OpenLot>, market: MarketCache, currency: Fx): OverviewAsset.PortfolioRow {
    val positions = portfolioHoldings(TradeReport(lots, emptyList()), market).map { holding ->
        val native = holding.lots.map { OverviewValue(it.position.amount, it.position.estimated) }
        val converted = native.map { value ->
            value.copy(amount = value.amount?.let { market.rates.convert(it, holding.listing.currency, currency) })
        }
        OverviewPosition(holding, converted.total(), native.total())
    }
    return OverviewAsset.PortfolioRow(portfolio, positions, positions.map(OverviewPosition::value).total())
}

private fun List<OverviewValue>.total(): OverviewValue {
    val amounts = mapNotNull(OverviewValue::amount)
    return if (amounts.isEmpty()) OverviewValue(null) else
        OverviewValue(amounts.sumOf { it }, approximate = amounts.size < size || any(OverviewValue::approximate))
}
