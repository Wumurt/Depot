package ru.depot.core

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

enum class QuoteSource { ALOR, MOEX_ISS, TIINGO, TWELVE_DATA }

data class Quote(
    val money: Money,
    val day: LocalDate,
    val isPreviousClose: Boolean = false,
    val source: QuoteSource? = null,
    val quotedAt: Instant? = null,
)

data class Rates(val day: LocalDate? = null, val rubles: Map<Fx, BigDecimal> = emptyMap()) {
    fun convert(value: Money, target: Fx): BigDecimal? = convert(value.amount, value.currency, target)

    fun convert(amount: BigDecimal, currency: Fx, target: Fx): BigDecimal? {
        if (currency == target || amount.signum() == 0) return amount
        val from = rate(currency) ?: return null
        val to = rate(target) ?: return null
        return amount.multiply(from).divide(to, precision)
    }

    private fun rate(currency: Fx): BigDecimal? =
        if (currency == Fx.RUB) BigDecimal.ONE else rubles[currency]?.takeIf { it.signum() > 0 }
}

data class MarketCache(
    val quotes: Map<String, Quote> = emptyMap(),
    val rates: Rates = Rates(),
    val refreshedAt: Long = 0,
    val lastCheck: MarketCheck? = null,
)

fun MarketCache.matchListingKeys(listings: List<Listing>): MarketCache {
    if (quotes.isEmpty()) return this
    val remapped = quotes.toMutableMap()
    for ((oldKey, matches) in listings.groupBy(Listing::legacyKey)) {
        val previous = remapped.remove(oldKey) ?: continue
        val destination = matches.distinctBy(Listing::key).singleOrNull() ?: continue
        if (previous.money.currency == destination.currency) remapped.putIfAbsent(destination.key, previous)
    }
    return copy(quotes = remapped)
}

data class Position(
    val amount: BigDecimal?,
    val currency: Fx,
    val quote: Quote?,
    val manual: Boolean,
    val estimated: Boolean,
)

fun Lot.position(cache: MarketCache, units: BigDecimal = quantity): Position = position(cache, units, unitCost?.amount?.multiply(units), null)

fun OpenLot.position(cache: MarketCache): Position = lot.position(cache, remainingQuantity, remainingPrincipal, lastSplitDate)

private fun Lot.position(cache: MarketCache, units: BigDecimal, principal: BigDecimal?, lastSplit: LocalDate?): Position {
    val quote = matchingQuote(cache, lastSplit)
    val manual = matchingManualPrice(lastSplit)
    val unit = manual ?: quote?.money
    return Position(
        unit?.amount?.multiply(units) ?: principal,
        listing.currency,
        quote.takeIf { manual == null },
        manual != null,
        unit == null && principal != null,
    )
}

internal fun Lot.matchingQuote(cache: MarketCache, lastSplit: LocalDate?): Quote? =
    cache.quotes[listing.key]?.takeIf {
        listing.feed != Feed.MANUAL && it.money.currency == listing.currency && (lastSplit == null || it.day >= lastSplit)
    }

internal fun Lot.matchingManualPrice(lastSplit: LocalDate?): Money? =
    manualPrice.takeIf { manualPriceUnitsDate == lastSplit }

data class Slice(val category: Category, val amount: BigDecimal, val title: String = category.title)

data class Summary(
    val gross: BigDecimal,
    val debt: BigDecimal,
    val cost: BigDecimal,
    val securitiesValue: BigDecimal,
    val missingValues: Int,
    val missingDebts: Int,
    val missingCosts: Int,
    val purchaseEstimates: Int,
    val unpricedLots: Int,
    val unknownCosts: Int,
    val allocation: List<Slice>,
    val items: Int,
    val assetItems: Int,
) {
    val net get() = gross - debt
    val gain get() = securitiesValue - cost
    val gainPercent: BigDecimal?
        get() = if (cost.signum() > 0 && missingValues == 0 && missingCosts == 0 && purchaseEstimates == 0) {
            gain.multiply(BigDecimal(100)).divide(cost, precision)
        } else null
}

enum class SummaryScope { ALL, PROPERTY, ACCOUNTS }

fun analyze(
    book: Book,
    market: MarketCache,
    currency: Fx,
    portfolioId: String? = null,
    scope: SummaryScope = SummaryScope.ALL,
): Summary {
    val properties = if (portfolioId == null && scope != SummaryScope.ACCOUNTS) book.activeProperties else emptyList()
    val accounts = if (portfolioId == null && scope != SummaryScope.PROPERTY) book.activeAccounts else emptyList()
    val lots = if (scope == SummaryScope.ALL) book.activeLots.filter { portfolioId == null || it.portfolioId == portfolioId } else emptyList()
    val open = if (scope == SummaryScope.ALL) book.tradeReport(portfolioId).openLots else emptyList()
    val openIds = open.mapTo(hashSetOf()) { it.lot.id }
    val closedWithDebt = lots.count { it.id !in openIds && it.debt?.amount?.signum() == 1 }
    val groups = mutableMapOf<Pair<Category, String>, BigDecimal>()
    var cost = BigDecimal.ZERO
    var securities = BigDecimal.ZERO
    var debt = BigDecimal.ZERO
    var missingValues = 0
    var missingDebts = 0
    var missingCosts = 0
    var estimates = 0
    var unpriced = 0
    var unknownCosts = 0

    fun addValue(amount: BigDecimal, source: Fx, category: Category, title: String = category.title): BigDecimal? {
        val converted = market.rates.convert(amount, source, currency)
        if (converted == null) missingValues++ else groups.merge(category to title, converted, BigDecimal::add)
        return converted
    }

    fun addDebt(amount: Money?) {
        if (amount == null) return
        val converted = market.rates.convert(amount, currency)
        if (converted == null) missingDebts++ else debt += converted
    }

    for (position in open) {
        val lot = position.lot
        val price = position.position(market)
        if (price.estimated) estimates++
        val value = price.amount?.let { addValue(it, price.currency, lot.listing.category) }
        if (price.amount == null) {
            missingValues++
            unpriced++
        }
        val purchase = position.remainingBasis?.let {
            market.rates.convert(it, lot.listing.currency, currency)
        }
        if (position.remainingBasis == null) unknownCosts++
        if (purchase == null) missingCosts++
        if (purchase != null) cost += purchase
        if (value != null) securities += value
    }
    for (lot in lots) addDebt(lot.debt)

    for (item in properties) {
        addValue(item.value.amount, item.value.currency, item.category, book.propertyCategoryTitle(item))
        addDebt(item.debt)
    }

    for (account in accounts) {
        val category = account.type.assetCategory
        if (category == null) addDebt(account.balance)
        else addValue(account.balance.amount, account.balance.currency, category)
    }

    return Summary(
        groups.values.fold(BigDecimal.ZERO, BigDecimal::add), debt, cost, securities,
        missingValues, missingDebts, missingCosts, estimates, unpriced, unknownCosts,
        groups.entries.sortedByDescending { it.value }.map { (type, total) -> Slice(type.first, total, type.second) },
        open.size + properties.size + accounts.size + closedWithDebt,
        open.size + properties.size + accounts.count { !it.type.isDebt },
    )
}
