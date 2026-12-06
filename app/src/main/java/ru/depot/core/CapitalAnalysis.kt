package ru.depot.core

import java.math.BigDecimal

data class ValuationLine(
    val ref: AssetRef,
    val title: String,
    val detail: String,
    val category: Category?,
    val amount: BigDecimal?,
    val currency: Fx,
    val portfolioId: String? = null,
)

data class BalanceParts(val assets: List<ValuationLine>, val debts: List<ValuationLine>)

internal fun analyticsCurrency(lines: List<ValuationLine>, rates: Rates, preferred: Fx): Fx {
    val native = lines.filter { it.amount?.signum() == 1 }.map(ValuationLine::currency).distinct().singleOrNull()
    return native?.takeIf { rates.convert(BigDecimal.ONE, it, preferred) == null } ?: preferred
}

internal data class CapitalSlice<K>(val key: K, val amount: BigDecimal)

internal data class CapitalDistribution<K>(val slices: List<CapitalSlice<K>>, val missing: Int) {
    val total = slices.sumOf { it.amount }
}

internal fun <K> capitalDistribution(
    lines: List<ValuationLine>, rates: Rates, currency: Fx, key: (ValuationLine) -> K,
): CapitalDistribution<K> {
    val totals = mutableMapOf<K, BigDecimal>()
    var missing = 0
    for (line in lines) {
        val value = line.amount?.let { rates.convert(it, line.currency, currency) }
        if (value == null) missing++
        else if (value.signum() > 0) totals.merge(key(line), value, BigDecimal::add)
    }
    return CapitalDistribution(totals.map { CapitalSlice(it.key, it.value) }.sortedByDescending { it.amount }, missing)
}

fun balanceParts(book: Book, market: MarketCache, portfolioId: String? = null): BalanceParts {
    val assets = mutableListOf<ValuationLine>()
    val debts = mutableListOf<ValuationLine>()
    val names = book.activePortfolios.associate { it.id to it.name }
    fun addDebt(ref: AssetRef, name: String, detail: String, debt: Money?, portfolio: String? = null) {
        if (debt != null && debt.amount.signum() > 0) {
            debts.add(ValuationLine(ref, name, detail, null, debt.amount, debt.currency, portfolio))
        }
    }
    for (open in book.tradeReport(portfolioId).openLots) {
        val lot = open.lot
        val price = open.position(market)
        assets.add(ValuationLine(AssetRef(AssetKind.LOT, lot.id), lot.listing.symbol, names[lot.portfolioId].orEmpty(),
            lot.listing.category, price.amount, price.currency, lot.portfolioId))
    }
    for (lot in book.activeLots) {
        if (portfolioId == null || lot.portfolioId == portfolioId) {
            addDebt(AssetRef(AssetKind.LOT, lot.id), lot.listing.symbol, names[lot.portfolioId].orEmpty(), lot.debt, lot.portfolioId)
        }
    }
    if (portfolioId != null) return BalanceParts(assets, debts)
    for (property in book.activeProperties) {
        val ref = AssetRef(AssetKind.PROPERTY, property.id)
        val title = book.propertyCategoryTitle(property)
        assets.add(ValuationLine(ref, property.name, title, property.category, property.value.amount, property.value.currency))
        addDebt(ref, property.name, title, property.debt)
    }
    for (account in book.activeAccounts) {
        val ref = AssetRef(AssetKind.ACCOUNT, account.id)
        val category = account.type.assetCategory
        if (category == null) addDebt(ref, account.name, account.type.title, account.balance)
        else assets.add(ValuationLine(ref, account.name, account.type.title, category, account.balance.amount, account.balance.currency))
    }
    return BalanceParts(assets, debts)
}

data class PricedLot(val open: OpenLot, val position: Position)

data class Holding(
    val key: String,
    val listing: Listing,
    val quantity: BigDecimal,
    val value: BigDecimal?,
    val cost: BigDecimal?,
    val lots: List<PricedLot>,
) {
    val quote: Quote? get() = lots.mapNotNull { it.position.quote }.maxByOrNull(Quote::day)
    val hasEstimates get() = lots.any { it.position.estimated }
    val gain: BigDecimal? get() = if (hasEstimates || cost == null || value == null) null else value - cost
}

internal data class HoldingReturn(val amount: BigDecimal?, val percent: BigDecimal?)

internal fun Holding.returnIn(rates: Rates, currency: Fx): HoldingReturn? {
    val gain = gain ?: return null
    val percent = cost?.takeIf { it.signum() > 0 }?.let { gain.movePointRight(2).divide(it, precision) }
    return HoldingReturn(rates.convert(gain, listing.currency, currency), percent)
}

fun portfolioHoldings(report: TradeReport, market: MarketCache): List<Holding> = report.openLots
    .groupBy(OpenLot::instrumentKey).map { (key, lots) ->
        val priced = lots.map { PricedLot(it, it.position(market)) }
        val primary = priced.firstOrNull { it.position.quote != null } ?: priced.first()
        Holding(key, primary.open.lot.listing, lots.totalShares(),
            sumIfComplete(priced.map { it.position.amount }), sumIfComplete(lots.map(OpenLot::remainingBasis)), priced)
    }

fun quoteIssues(report: TradeReport, market: MarketCache): List<PricedLot> = report.openLots.mapNotNull {
    val price = it.position(market)
    if (price.estimated || price.amount == null) PricedLot(it, price) else null
}

data class PortfolioResults(
    val realized: BigDecimal?,
    val incompleteSales: Int,
    val realizedSales: Int,
    val currency: Fx,
)

fun portfolioResults(report: TradeReport, rates: Rates, preferred: Fx): PortfolioResults {
    val native = report.sales.map { it.sale.listing.currency }.distinct().singleOrNull()
    val currency = native?.takeIf { rates.convert(BigDecimal.ONE, it, preferred) == null } ?: preferred
    val realized = report.sales.map { result ->
        result.realizedProfit?.let { rates.convert(it, result.sale.listing.currency, currency) }
    }
    return PortfolioResults(sumIfComplete(realized), realized.count { it == null }, realized.size, currency)
}

private fun sumIfComplete(values: List<BigDecimal?>): BigDecimal? {
    if (values.any { it == null }) return null
    return values.filterNotNull().fold(BigDecimal.ZERO, BigDecimal::add)
}
