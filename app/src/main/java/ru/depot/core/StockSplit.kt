package ru.depot.core

import java.math.BigDecimal
import java.time.LocalDate

/** Quantities entered on the effective trading date already use the new share units. */
data class SplitTerms(val date: LocalDate, val before: BigDecimal, val after: BigDecimal) {
    init {
        require(before.isSplitCount() && after.isSplitCount() && before.compareTo(after) != 0) {
            "Укажите два разных целых количества от 1 до 999 999 999"
        }
    }
}

data class StockSplit(
    override val id: String,
    val portfolioId: String,
    val listing: Listing,
    val terms: SplitTerms,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
    val quoteLink: QuoteLink? = null,
) : Entry {
    init {
        require(id.isNotBlank() && portfolioId.isNotBlank() && listing.category != Category.BOND && listing.category != Category.CRYPTO)
    }
}

private val maxSplitCount = BigDecimal("999999999")
private fun BigDecimal.isSplitCount() = signum() > 0 && this <= maxSplitCount && stripTrailingZeros().scale() <= 0

internal val Lot.availableOn: LocalDate
    get() {
        val recorded = quantityAsOf ?: purchased
        return if (legacyCrypto == null) recorded else minOf(recorded, LocalDate.now())
    }
