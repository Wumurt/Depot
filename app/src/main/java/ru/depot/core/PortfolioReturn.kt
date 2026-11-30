package ru.depot.core

import java.math.BigDecimal
import java.time.LocalDate

/**
 * Unrealized return on [covered] of [total] open purchase lots.
 * [missingBasis] and [missingPrice] may count the same lot. [missingExchange] counts only lots
 * with both a known basis and a current price that cannot be converted into [currency].
 */
data class PortfolioReturn(
    val currency: Fx,
    val gain: BigDecimal?,
    val percent: BigDecimal?,
    val covered: Int,
    val total: Int,
    val missingBasis: Int,
    val missingPrice: Int,
    val missingExchange: Int,
)

/**
 * Uses the currency that covers the most lots, starting with the preferred currency,
 * then the currencies of fully priced lots in enum order.
 */
fun portfolioReturn(report: TradeReport, market: MarketCache, preferred: Fx, asOf: LocalDate = LocalDate.now()): PortfolioReturn {
    var missingBasis = 0
    var missingPrice = 0
    val pricedLots = report.openLots.mapNotNull { open ->
        val basis = open.remainingBasis
        val price = open.currentValuationPrice(market, asOf)
        if (basis == null) missingBasis++
        if (price == null) missingPrice++
        if (basis == null || price == null) null else PricedReturnLot(price.currency, basis, price.amount.multiply(open.remainingQuantity))
    }

    fun calculate(currency: Fx): PortfolioReturn {
        var basis = BigDecimal.ZERO
        var value = BigDecimal.ZERO
        var covered = 0
        for (lot in pricedLots) {
            val convertedBasis = market.rates.convert(lot.basis, lot.currency, currency) ?: continue
            val convertedValue = market.rates.convert(lot.value, lot.currency, currency) ?: continue
            basis += convertedBasis
            value += convertedValue
            covered++
        }
        val gain = (value - basis).takeIf { covered > 0 }
        val percent = gain?.takeIf { basis.signum() > 0 }?.multiply(BigDecimal(100))?.divide(basis, precision)
        return PortfolioReturn(
            currency, gain, percent, covered, report.openLots.size,
            missingBasis, missingPrice, pricedLots.size - covered,
        )
    }

    val preferredReturn = calculate(preferred)
    if (preferredReturn.missingExchange == 0) return preferredReturn

    val currencies = pricedLots.map { it.currency }.toSortedSet() - preferred
    return (sequenceOf(preferredReturn) + currencies.asSequence().map(::calculate)).maxBy { it.covered }
}

private data class PricedReturnLot(val currency: Fx, val basis: BigDecimal, val value: BigDecimal)
