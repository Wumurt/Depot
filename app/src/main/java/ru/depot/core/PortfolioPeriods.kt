package ru.depot.core

import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

enum class PortfolioPeriod(val title: String) {
    DAY("День"), MONTH("Месяц"), YEAR("Год"),
}

data class PortfolioPoint(val time: ZonedDateTime, val value: BigDecimal?)

data class PortfolioFrame(val time: ZonedDateTime, val holdings: List<OpenLot>, val inventoryKnown: Boolean) {
    val date: LocalDate get() = time.toLocalDate()
}

internal data class PortfolioValueChange(val amount: BigDecimal, val percent: BigDecimal?)

internal fun List<PortfolioPoint>.periodChange(): PortfolioValueChange? {
    if (size < 2) return null
    val first = first().value ?: return null
    val last = last().value ?: return null
    val change = last - first
    return PortfolioValueChange(change, first.takeIf { it.signum() > 0 }?.let {
        change.movePointRight(2).divide(it, precision)
    })
}

internal fun portfolioTimes(period: PortfolioPeriod, now: ZonedDateTime): List<ZonedDateTime> {
    val today = now.toLocalDate()
    fun endOfDay(day: LocalDate) = day.plusDays(1).atStartOfDay(now.zone).minusSeconds(1)
    return when (period) {
        PortfolioPeriod.DAY -> {
            val start = now.minusHours(24)
            buildList {
                add(start)
                var hour = start.truncatedTo(ChronoUnit.HOURS).plusHours(1)
                while (hour.isBefore(now)) {
                    add(hour)
                    hour = hour.plusHours(1)
                }
                add(now)
            }
        }
        PortfolioPeriod.MONTH -> (30L downTo 1).map { endOfDay(today.minusDays(it)) } + now
        PortfolioPeriod.YEAR -> {
            val month = YearMonth.from(now)
            (11L downTo 1).map { endOfDay(month.minusMonths(it).atEndOfMonth()) } + now
        }
    }
}

internal fun portfolioFrames(book: Book, portfolioId: String, period: PortfolioPeriod, now: ZonedDateTime): List<PortfolioFrame> {
    val lots = book.lots.filter { it.portfolioId == portfolioId }
    val activeLots = lots.filterNot(Lot::deleted).filter { it.purchased <= now.toLocalDate() }
    val first = activeLots.minOfOrNull(Lot::availableOn) ?: return emptyList()
    val snapshot = activeLots.mapNotNull(Lot::quantityAsOf).maxOrNull()
    val sales = book.sales.filter { it.portfolioId == portfolioId }
    val splits = book.splits.filter { it.portfolioId == portfolioId }
    val undatedTimes = if (period == PortfolioPeriod.DAY) {
        (activeLots.filter { it.quantityAsOf == null && (it.time == null || it.sourceFingerprint != null) }.map(Lot::purchased) +
            sales.filter { !it.deleted && (it.time == null || it.sourceFingerprint != null) }.map(Sale::date) +
            activeLots.mapNotNull(Lot::quantityAsOf)).toSet()
    } else emptySet()
    return portfolioTimes(period, now).mapNotNull { time ->
        val day = time.toLocalDate()
        if (day < first) return@mapNotNull null
        // Date-only trades, snapshots and imported times without a zone cannot be assigned to an hour.
        val current = time == now
        if (snapshot != null && snapshot > day || !current && day in undatedTimes) {
            return@mapNotNull PortfolioFrame(time, emptyList(), false)
        }
        val report = if (period == PortfolioPeriod.DAY) {
            Trading(lots, sales, splits, day, time.toLocalTime()).report
        } else Trading(lots, sales, splits, day).report
        PortfolioFrame(time, report.openLots, report.sales.none { it.unmatchedQuantity.signum() > 0 })
    }
}

internal fun rangePortfolioCurrency(frames: List<PortfolioFrame>, preferred: Fx): Fx =
    portfolioHistoryCurrency(frames.map { MonthlyPortfolioFrame(it.date, it.holdings, it.inventoryKnown) }, preferred)

internal fun valueRangePortfolio(
    frames: List<PortfolioFrame>,
    period: PortfolioPeriod,
    currency: Fx,
    prices: Map<String, List<Quote>>,
    market: MarketCache,
    historicalRates: Map<LocalDate, Rates>,
): List<PortfolioPoint> = frames.mapIndexed { index, frame ->
    val current = index == frames.lastIndex
    val at = frame.time.toInstant()
    val rates = listOfNotNull(
        historicalRates[frame.date]?.takeIf { it.isEffectiveOn(frame.date) },
        market.rates.takeIf { frame.date == frames.last().date && it.isEffectiveOn(frame.date) },
    ).maxByOrNull { it.day ?: LocalDate.MIN } ?: Rates()
    val value = if (!frame.inventoryKnown) null else frame.holdings.fold(BigDecimal.ZERO as BigDecimal?) { sum, open ->
        val listing = open.lot.listing
        val history = prices[listing.key].orEmpty().filter { quote ->
            quote.money.currency == listing.currency && quote.money.amount.signum() > 0 &&
                (open.lastSplitDate == null || quote.day >= open.lastSplitDate)
        }
        val historical = when (period) {
            PortfolioPeriod.DAY -> history.asSequence().filter { quote ->
                quote.quotedAt?.let { it <= at && it >= at.minus(Duration.ofHours(8)) } == true
            }.maxByOrNull { it.quotedAt!! }
            // Daily history uses exchange trading dates, rather than a synthetic device-local close time.
            else -> history.filter { it.day in frame.date.minusDays(7)..frame.date }.maxByOrNull(Quote::day)
        }
        val manual = if (current) open.lot.matchingManualPrice(open.lastSplitDate) else null
        val cached = if (current) open.lot.matchingQuote(market, open.lastSplitDate)?.takeIf {
            it.day in frame.date.minusDays(14)..frame.date && it.money.amount.signum() > 0 &&
                (it.quotedAt == null || it.quotedAt <= at)
        } else null
        val price = manual ?: listOfNotNull(historical, cached).maxWithOrNull(
            compareBy<Quote>({ it.day }, { it.quotedAt }),
        )?.money
        if (sum == null || price == null || price.currency != listing.currency) null
        else rates.convert(price.amount.multiply(open.remainingQuantity), price.currency, currency)?.let(sum::add)
    }
    PortfolioPoint(frame.time, value)
}
