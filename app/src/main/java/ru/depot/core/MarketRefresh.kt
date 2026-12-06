package ru.depot.core

import java.time.LocalDate

enum class QuoteCheck { RECEIVED, UNAVAILABLE, OLDER }

data class MarketCheck(val quotes: Map<String, QuoteCheck>, val rates: QuoteCheck) {
    val received get() = quotes.count { it.value == QuoteCheck.RECEIVED }
    val missed get() = quotes.size - received
}

internal fun Quote.canReplace(old: Quote?): Boolean {
    if (old == null) return true
    if (day != old.day) return day > old.day
    if (isPreviousClose != old.isPreviousClose) return !isPreviousClose
    val newerTime = quotedAt
    val olderTime = old.quotedAt
    return olderTime == null || newerTime != null && newerTime >= olderTime
}

internal fun MarketCache.recordRefresh(
    retainedKeys: Set<String>,
    requestedKeys: Set<String>,
    received: Map<String, Quote>,
    rates: Rates?,
    completedAt: Long,
): MarketCache {
    val cached = quotes.filterKeys { it in retainedKeys }.toMutableMap()
    val check = requestedKeys.intersect(retainedKeys).associateWith { key ->
        val price = received[key]
        when {
            price == null -> QuoteCheck.UNAVAILABLE
            !price.canReplace(cached[key]) -> QuoteCheck.OLDER
            else -> {
                cached[key] = price
                QuoteCheck.RECEIVED
            }
        }
    }
    val oldRateDay = this.rates.day
    val rateDay = rates?.day
    val rateCheck = when {
        rateDay == null -> QuoteCheck.UNAVAILABLE
        oldRateDay != null && rateDay < oldRateDay -> QuoteCheck.OLDER
        else -> QuoteCheck.RECEIVED
    }
    return MarketCache(
        quotes = cached,
        rates = rates?.takeIf { rateCheck == QuoteCheck.RECEIVED } ?: this.rates,
        refreshedAt = completedAt,
        lastCheck = MarketCheck(check, rateCheck),
    )
}

internal enum class QuoteStatus { MISSING, CACHED, PENDING, RECEIVED, MANUAL }

internal data class QuoteReportRow(
    val listing: Listing,
    val status: QuoteStatus,
    val check: QuoteCheck?,
    val quote: Quote?,
    val manualPrice: Money?,
    val usesManualPrices: Boolean,
    val usesPurchasePrices: Boolean,
    val portfolioId: String,
    val lotId: String,
)

internal fun quoteReport(
    book: Book,
    cache: MarketCache,
    portfolioId: String? = null,
    asOf: LocalDate? = null,
): List<QuoteReportRow> {
    val openLots = if (asOf == null) book.tradeReport(portfolioId).openLots else
        Trading(book.lots, book.sales, book.splits, asOf).report.openLots
            .filter { portfolioId == null || it.lot.portfolioId == portfolioId }
    return openLots.groupBy { it.lot.listing.key }.map { (key, open) ->
        val listing = open.first().lot.listing
        val automatic = open.filter { it.lot.matchingManualPrice(it.lastSplitDate) == null &&
            (listing.feed != Feed.MANUAL || listing.canLookUpMoex) }
        val quote = automatic.firstNotNullOfOrNull { it.lot.matchingQuote(cache, it.lastSplitDate) }
        val check = cache.lastCheck?.quotes?.get(key)
        val status = when {
            automatic.isEmpty() -> QuoteStatus.MANUAL
            quote != null && check == QuoteCheck.RECEIVED -> QuoteStatus.RECEIVED
            quote != null -> QuoteStatus.CACHED
            check == null -> QuoteStatus.PENDING
            else -> QuoteStatus.MISSING
        }
        val manualPrices = open.mapNotNull { it.lot.matchingManualPrice(it.lastSplitDate) }.distinct()
        val example = (automatic.firstOrNull() ?: open.first()).lot
        QuoteReportRow(listing, status, check, quote, manualPrices.singleOrNull(), manualPrices.isNotEmpty(),
            open.any { it.position(cache).estimated }, example.portfolioId, example.id)
    }.sortedWith(compareBy({ it.status }, { it.listing.symbol }, { it.listing.board }))
}
