package ru.depot.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

data class MonthlyPortfolioFrame(val date: LocalDate, val holdings: List<OpenLot>, val inventoryKnown: Boolean)

data class MonthlyPortfolioPoint(val date: LocalDate, val value: BigDecimal?)

internal data class MonthlyValueChange(val amount: BigDecimal, val percent: BigDecimal?)

internal fun MonthlyPortfolioPoint.changeFrom(previous: MonthlyPortfolioPoint?): MonthlyValueChange? {
    val currentValue = value ?: return null
    val previousValue = previous?.value ?: return null
    if (YearMonth.from(previous.date).plusMonths(1) != YearMonth.from(date)) return null
    val delta = currentValue - previousValue
    val percent = previousValue.takeIf { it.signum() > 0 }?.let { delta.movePointRight(2).divide(it, precision) }
    return MonthlyValueChange(delta, percent)
}

fun monthlyPortfolioFrames(book: Book, portfolioId: String, today: LocalDate): List<MonthlyPortfolioFrame> {
    val lots = book.activeLots.filter { it.portfolioId == portfolioId && it.purchased <= today }
    val firstHolding = lots.minOfOrNull(Lot::availableOn) ?: return emptyList()
    if (firstHolding > today) return emptyList()
    val matchingLots = book.lots.filter { it.portfolioId == portfolioId }
    val sales = book.sales.filter { it.portfolioId == portfolioId }
    val splits = book.splits.filter { it.portfolioId == portfolioId }
    val latestSnapshot = lots.mapNotNull(Lot::quantityAsOf).maxOrNull()
    val currentMonth = YearMonth.from(today)
    val firstMonth = maxOf(YearMonth.from(firstHolding), currentMonth.minusMonths(11))
    return generateSequence(firstMonth) { it.plusMonths(1).takeIf { next -> next <= currentMonth } }.map { month ->
        val date = minOf(today, month.atEndOfMonth())
        val report = Trading(matchingLots, sales, splits, date).report
        // An imported holding's balance before its snapshot is unknown even if another holding is recorded.
        val inventoryKnown = (latestSnapshot == null || latestSnapshot <= date) && report.sales.none { it.unmatchedQuantity.signum() > 0 }
        MonthlyPortfolioFrame(date, report.openLots, inventoryKnown)
    }.toList()
}

fun portfolioHistoryCurrency(frames: List<MonthlyPortfolioFrame>, preferred: Fx): Fx = frames.asSequence()
    .filter(MonthlyPortfolioFrame::inventoryKnown)
    .flatMap { it.holdings.asSequence() }
    .map { it.lot.listing.currency }
    .distinct()
    .singleOrNull() ?: preferred

fun valueMonthlyPortfolio(
    frames: List<MonthlyPortfolioFrame>,
    today: LocalDate,
    currency: Fx,
    monthlyCloses: Map<String, Map<YearMonth, Money>>,
    market: MarketCache,
    historicalRates: Map<LocalDate, Rates>,
): List<MonthlyPortfolioPoint> = frames.map { frame ->
    val current = frame.date == today
    val datedRates = historicalRates[frame.date]?.takeIf { it.isEffectiveOn(frame.date) }
    val cachedRates = market.rates.takeIf { current && it.isEffectiveOn(frame.date) }
    val rates = listOfNotNull(datedRates, cachedRates).maxByOrNull { it.day ?: LocalDate.MIN } ?: Rates()
    val value = if (frame.inventoryKnown) frame.value(current, currency, monthlyCloses, market, rates) else null
    MonthlyPortfolioPoint(frame.date, value)
}

private fun MonthlyPortfolioFrame.value(
    current: Boolean,
    currency: Fx,
    monthlyCloses: Map<String, Map<YearMonth, Money>>,
    market: MarketCache,
    rates: Rates,
): BigDecimal? {
    val month = YearMonth.from(date)
    var total = BigDecimal.ZERO
    for (open in holdings) {
        val listing = open.lot.listing
        val price = if (current) open.currentValuationPrice(market, date)
            else monthlyCloses[listing.key]?.get(month)?.takeIf { it.amount.signum() > 0 }
        if (price == null || price.currency != listing.currency) return null
        val value = rates.convert(price.amount.multiply(open.remainingQuantity), price.currency, currency) ?: return null
        total += value
    }
    return total
}

internal fun OpenLot.currentValuationPrice(market: MarketCache, date: LocalDate): Money? = lot.matchingManualPrice(lastSplitDate)
    ?: lot.matchingQuote(market, lastSplitDate)?.takeIf { it.money.amount.signum() > 0 && it.day.isRecentOn(date) }?.money

internal fun Rates.isEffectiveOn(date: LocalDate): Boolean = day?.isRecentOn(date) == true

// Permit holidays and weekends while rejecting stale responses and future prices or rates.
private fun LocalDate.isRecentOn(date: LocalDate): Boolean = this in date.minusDays(14)..date
