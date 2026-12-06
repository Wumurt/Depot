package ru.depot.core

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import java.util.PriorityQueue

data class Sale(
    override val id: String,
    val portfolioId: String,
    val listing: Listing,
    val quantity: BigDecimal,
    val unitPrice: Money,
    val fee: BigDecimal,
    val date: LocalDate,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
    val quoteLink: QuoteLink? = null,
    val time: LocalTime? = null,
    val sourceFingerprint: String? = null,
) : Entry {
    init {
        require(id.isNotBlank() && portfolioId.isNotBlank())
        require(listing.validTradeQuantity(quantity)) { "Проверьте количество" }
        require(fee.signum() >= 0 && fee.precision() <= 20 && fee.scale() in -10..12)
        require(unitPrice.currency == listing.currency)
    }
}

@ConsistentCopyVisibility
data class OpenLot internal constructor(
    val lot: Lot,
    internal val shares: Shares,
    val remainingBasis: BigDecimal?,
    val instrumentKey: String,
    val remainingPrincipal: BigDecimal?,
    val unitCost: BigDecimal?,
    val lastSplitDate: LocalDate? = null,
) {
    val remainingQuantity: BigDecimal get() = shares.decimal()
}

internal fun Iterable<OpenLot>.totalShares(): BigDecimal = fold(Shares.ZERO) { total, row -> total + row.shares }.decimal()

data class SaleResult(
    val sale: Sale,
    val unmatchedQuantity: BigDecimal,
    val netProceeds: BigDecimal,
    val costBasis: BigDecimal?,
    val instrumentKey: String,
    val executedQuantity: BigDecimal = sale.quantity,
) {
    val realizedProfit: BigDecimal? get() = costBasis?.let(netProceeds::subtract)
}

data class TradeReport(val openLots: List<OpenLot>, val sales: List<SaleResult>)

internal class Trading(
    private val allLots: List<Lot>,
    private val allSales: List<Sale>,
    private val splits: List<StockSplit> = emptyList(),
    private val asOf: LocalDate = LocalDate.now(),
    private val through: LocalTime = LocalTime.MAX,
) {
    private val lots = allLots.filterNot(Lot::deleted)
    private val sales = allSales.filterNot(Sale::deleted)
    private data class Route(val name: String, val symbol: String, val currency: Fx)
    private data class Group(val portfolioId: String, val key: String)

    private val knownIsins = buildMap<Pair<String, Route>, MutableSet<String>> {
        fun add(portfolioId: String, listing: Listing) {
            val isin = listing.normalizedIsin()
            if (isin.isNotEmpty()) getOrPut(portfolioId to listing.route()) { mutableSetOf() }.add(isin)
        }
        lots.forEach { add(it.portfolioId, it.listing) }
        sales.forEach { add(it.portfolioId, it.listing) }
    }

    private val quoteAliases by lazy {
        buildList {
            for (lot in allLots) lot.quoteLink?.let { add((lot.portfolioId to it.originalKey) to baseInstrumentKey(lot.portfolioId, lot.listing)) }
            for (sale in allSales) sale.quoteLink?.let { add((sale.portfolioId to it.originalKey) to baseInstrumentKey(sale.portfolioId, sale.listing)) }
        }.groupBy({ it.first }, { it.second }).mapValues { (_, candidates) -> candidates.distinct().singleOrNull() }
    }

    fun instrumentKey(portfolioId: String, listing: Listing): String =
        quoteAliases[portfolioId to listing.key] ?: baseInstrumentKey(portfolioId, listing)

    private fun baseInstrumentKey(portfolioId: String, listing: Listing): String {
        if (listing.category == Category.CRYPTO) return "crypto:${listing.currency}:${listing.symbol}"
        val route = listing.route()
        val candidates = knownIsins[portfolioId to route].orEmpty()
        val isin = listing.normalizedIsin().ifEmpty { candidates.singleOrNull().orEmpty() }
        if (isin.isNotEmpty()) return "isin:${listing.currency}:$isin"
        // In an ambiguous route, missing identifiers cannot link different quote routes.
        val venue = if (candidates.isEmpty()) route.name else listing.exactVenue()
        return "route:${route.currency}:${venue.length}:$venue:${route.symbol}"
    }

    private val splitsByGroup by lazy {
        splits.filter { it.terms.date <= asOf }.groupBy { Group(it.portfolioId, instrumentKey(it.portfolioId, it.listing)) }
            .mapValues { (_, rows) ->
                rows.groupBy { it.terms.date }.values.map { duplicates ->
                    duplicates.maxWith(compareBy(StockSplit::stamp, StockSplit::deleted, StockSplit::id))
                }.sortedBy { it.terms.date }
            }
    }

    fun splitRecords(portfolioId: String, key: String? = null): List<StockSplit> =
        if (key != null) splitsByGroup[Group(portfolioId, key)].orEmpty()
        else splitsByGroup.asSequence().filter { it.key.portfolioId == portfolioId }.flatMap { it.value }.toList()

    val report: TradeReport by lazy {
        val purchases = lots.map { lot -> Inventory(lot, instrumentKey(lot.portfolioId, lot.listing)) }
        val inventories = purchases.groupBy { Group(it.lot.portfolioId, it.instrumentKey) }.mapValues { (group, rows) ->
            InventoryQueue(rows, splitsByGroup[group].orEmpty().filterNot(StockSplit::deleted).map(StockSplit::terms))
        }
        // Date-only sales are known by the current cutoff. Earlier intraday frames omit their entire day.
        fun saleTime(sale: Sale) = sale.time ?: if (sale.date == asOf) through else LocalTime.MAX
        val results = sales.filter { it.date < asOf || it.date == asOf && saleTime(it) <= through }
            .sortedWith(compareBy(Sale::date, ::saleTime, Sale::id)).map { sale ->
                val key = instrumentKey(sale.portfolioId, sale.listing)
                val inventory = inventories[Group(sale.portfolioId, key)]
                inventory?.sell(sale, key, saleTime(sale)) ?: SaleResult(sale, sale.quantity, sale.netProceeds(), null, key)
            }
        inventories.values.forEach { it.advanceTo(asOf, through) }
        val open = purchases.filter {
            !it.remaining.isZero && (it.availableOn < asOf || it.availableOn == asOf && it.availableTime <= through)
        }.sortedWith(purchaseOrder).map { row ->
            row.openLot(inventories.getValue(Group(row.lot.portfolioId, row.instrumentKey)).latestSplitDate)
        }
        TradeReport(open, results)
    }

    private fun Listing.route() = Route(
        when {
            feed == Feed.MOEX || isMoexAlias -> Feed.MOEX.name
            canUseTiingo -> "US:${usListingBoard()}"
            else -> exactVenue()
        },
        if (canUseTiingo) usTicker() else symbol.uppercase(Locale.ROOT), currency,
    )

    private fun Listing.normalizedIsin() = isin.trim().uppercase(Locale.ROOT)
    private fun Listing.exactVenue() = "$feed:${board.uppercase(Locale.ROOT)}"
}

private fun Sale.netProceeds() = unitPrice.amount.multiply(quantity).subtract(fee)

// Purchases on the same day are equivalent in time. The ID gives a stable FIFO order after edits.
private val purchaseOrder = compareBy<Inventory>({ it.lot.purchased }, { it.lot.time ?: LocalTime.MIN }, { it.lot.id })

private class Inventory(val lot: Lot, val instrumentKey: String) {
    val availableOn get() = lot.availableOn
    val availableTime get() = if (lot.quantityAsOf == null) lot.time ?: LocalTime.MIN else LocalTime.MIN
    var remaining = Shares.of(lot.quantity)
        private set
    private var principal = lot.unitCost?.amount?.multiply(lot.quantity)
    private var remainingFee = lot.fee

    fun split(terms: SplitTerms) { remaining = remaining.after(terms) }

    fun take(quantity: Shares): BigDecimal? {
        val allocatedFee = quantity.portionOf(remainingFee, remaining)
        val allocatedCost = principal?.let { quantity.portionOf(it, remaining) }
        remaining -= quantity
        remainingFee -= allocatedFee
        if (allocatedCost != null) principal = checkNotNull(principal) - allocatedCost
        return allocatedCost?.add(allocatedFee)
    }

    fun openLot(latestSplitDate: LocalDate?) = OpenLot(
        lot, remaining, principal?.add(remainingFee), instrumentKey,
        remainingPrincipal = principal, unitCost = principal?.let(remaining::unitPrice), lastSplitDate = latestSplitDate,
    )
}

private class InventoryQueue(purchases: List<Inventory>, private val splits: List<SplitTerms>) {
    private val incoming = purchases.sortedWith(compareBy(Inventory::availableOn, Inventory::availableTime)).iterator()
    private var pending = incoming.nextOrNull()
    private val available = PriorityQueue(purchaseOrder)
    private var nextSplit = 0
    val latestSplitDate: LocalDate? get() = splits.getOrNull(nextSplit - 1)?.date

    private fun admit(through: LocalDate, time: LocalTime?) {
        while (true) {
            val next = pending ?: return
            if (next.availableOn > through || next.availableOn == through && (time == null || next.availableTime > time)) return
            available.add(next)
            pending = incoming.nextOrNull()
        }
    }

    fun advanceTo(date: LocalDate, time: LocalTime = LocalTime.MAX) {
        while (nextSplit < splits.size && splits[nextSplit].date <= date) {
            val split = splits[nextSplit++]
            admit(split.date, null)
            available.forEach { it.split(split) }
        }
        admit(date, time)
    }

    fun sell(sale: Sale, key: String, time: LocalTime): SaleResult {
        advanceTo(sale.date, time)
        var left = Shares.of(sale.quantity)
        if (latestSplitDate != null && available.isNotEmpty()) {
            val exactBalance = available.fold(Shares.ZERO) { total, lot -> total + lot.remaining }
            // A broker-facing sale uses a decimal quantity. Closing the entire displayed balance
            // must also consume a ratio's sub-precision remainder and reconcile the final basis.
            if (sale.quantity.compareTo(exactBalance.forSale()) == 0) left = exactBalance
        }
        val executed = left
        var basis: BigDecimal? = BigDecimal.ZERO
        while (!left.isZero && available.isNotEmpty()) {
            val lot = available.element()
            val fill = minOf(left, lot.remaining)
            val cost = lot.take(fill)
            basis = if (basis != null && cost != null) basis.add(cost) else null
            left -= fill
            if (lot.remaining.isZero) available.remove()
        }
        return SaleResult(sale, left.decimal(), executed.valueAt(sale.unitPrice.amount) - sale.fee,
            basis.takeIf { left.isZero }, key, executed.decimal())
    }

    private fun Iterator<Inventory>.nextOrNull() = if (hasNext()) next() else null
}

// Keep fractions exact in the ledger so an inverse split cancels its predecessor.
@ConsistentCopyVisibility
internal data class Shares private constructor(val numerator: BigInteger, val denominator: BigInteger) : Comparable<Shares> {
    val isZero get() = numerator.signum() == 0

    override fun compareTo(other: Shares) = (numerator * other.denominator).compareTo(other.numerator * denominator)

    operator fun plus(other: Shares) = of(numerator * other.denominator + other.numerator * denominator, denominator * other.denominator)

    operator fun minus(other: Shares) = of(numerator * other.denominator - other.numerator * denominator, denominator * other.denominator)

    fun after(terms: SplitTerms) = of(numerator * terms.after.toBigIntegerExact(), denominator * terms.before.toBigIntegerExact())

    fun decimal() = BigDecimal(numerator).ledgerDivide(BigDecimal(denominator))

    fun valueAt(price: BigDecimal) = price.multiply(BigDecimal(numerator)).ledgerDivide(BigDecimal(denominator))

    fun forSale(): BigDecimal = BigDecimal(numerator).divide(BigDecimal(denominator), 12, RoundingMode.HALF_EVEN)
        .max(BigDecimal("0.000000000001"))

    fun unitPrice(value: BigDecimal) = value.multiply(BigDecimal(denominator)).ledgerDivide(BigDecimal(numerator))

    fun portionOf(value: BigDecimal, total: Shares): BigDecimal {
        if (this == total || value.signum() == 0) return value
        val dividend = value.multiply(BigDecimal(numerator * total.denominator))
        return dividend.ledgerDivide(BigDecimal(denominator * total.numerator)).min(value)
    }

    companion object {
        val ZERO = Shares(BigInteger.ZERO, BigInteger.ONE)
        fun of(value: BigDecimal): Shares = if (value.scale() < 0) of(value.toBigIntegerExact(), BigInteger.ONE)
            else of(value.unscaledValue(), BigInteger.TEN.pow(value.scale()))

        private fun of(numerator: BigInteger, denominator: BigInteger): Shares {
            val gcd = numerator.gcd(denominator)
            return Shares(numerator / gcd, denominator / gcd)
        }
    }
}

private fun BigDecimal.ledgerDivide(divisor: BigDecimal): BigDecimal = try {
    divide(divisor)
} catch (_: ArithmeticException) {
    divide(divisor, precision)
}
