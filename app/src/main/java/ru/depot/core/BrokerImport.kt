package ru.depot.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import java.util.UUID

internal val BrokerInstrument.identity: String
    get() = "${currency.name}:${isin.ifBlank { symbol }.uppercase(Locale.ROOT)}:${board.uppercase(Locale.ROOT)}"

internal fun BrokerInstrument.matches(listing: Listing): Boolean = currency == listing.currency &&
    (isin.ifBlank { symbol }.equals(if (isin.isBlank()) listing.symbol else listing.isin, true)) &&
    (board.isBlank() || board.equals(listing.board, true))

internal fun BrokerInstrument.manualListing(): Listing =
    Listing(symbol.ifBlank { isin }, name.ifBlank { symbol.ifBlank { isin } }, isin, currency, board = board, category = category)

internal fun Book.brokerListingMatches(portfolioId: String, instrument: BrokerInstrument): List<Listing> {
    val target = activeLots.asSequence().filter { it.portfolioId == portfolioId }.map(Lot::listing) +
        activeSales.asSequence().filter { it.portfolioId == portfolioId }.map(Sale::listing)
    val all = activeLots.asSequence().map(Lot::listing) + activeSales.asSequence().map(Sale::listing)
    val inPortfolio = target.filter(instrument::matches).distinctBy(Listing::key).toList()
    val elsewhere = all.filter(instrument::matches).distinctBy(Listing::key).toList()
    return inPortfolio.ifEmpty { elsewhere }
}

internal enum class BrokerRowStatus(val title: String) {
    READY("К импорту"), DUPLICATE("Уже в книге"), NEEDS_LISTING("Нужна бумага"),
    CONFLICT("Требует проверки"), EXCLUDED("Пропущена"),
}

internal data class BrokerImportRow(
    val operation: BrokerOperation,
    val status: BrokerRowStatus,
    val listing: Listing? = null,
    val detail: String? = null,
)

internal data class BrokerImportPlan(val rows: List<BrokerImportRow>, val result: Book?) {
    val readyCount = rows.count { it.status == BrokerRowStatus.READY }
    val blocked = result == null
}

/** Recomputed under the repository lock at commit time. The preview never mutates the book. */
internal fun Book.planBrokerImport(
    portfolioId: String,
    report: BrokerReport,
    resolved: Map<String, Listing>,
    excluded: Set<String> = emptySet(),
    stamp: Stamp = nextStamp("preview"),
    today: LocalDate = LocalDate.now(),
): BrokerImportPlan {
    require(activePortfolios.any { it.id == portfolioId }) { "Выберите доступный портфель" }
    val known = buildMap {
        for (lot in lots) put(lot.id, StoredBrokerOperation(lot.deleted, lot.sourceFingerprint))
        for (sale in sales) put(sale.id, StoredBrokerOperation(sale.deleted, sale.sourceFingerprint))
        for (payment in cashOperations) put(payment.id, StoredBrokerOperation(payment.deleted, payment.sourceFingerprint))
    }.toMutableMap()
    val purchases = mutableListOf<Lot>()
    val disposals = mutableListOf<Sale>()
    val payments = mutableListOf<CashOperation>()
    val idsByKey = hashMapOf<String, String>()
    val listings = hashMapOf<String, Listing?>()
    val rows = report.operations.map { row ->
        val id = brokerId(portfolioId, row.key)
        idsByKey[row.key] = id
        if (row.key in excluded) return@map BrokerImportRow(row, BrokerRowStatus.EXCLUDED)
        val fingerprint = row.sourceFingerprint.takeIf(String::isNotBlank)
        known[id]?.let { previous ->
            if (!previous.deleted && previous.fingerprint != null && fingerprint != null && previous.fingerprint != fingerprint) {
                return@map BrokerImportRow(row, BrokerRowStatus.CONFLICT, detail = "В отчёте изменились данные операции с тем же ID")
            }
            return@map BrokerImportRow(row, BrokerRowStatus.DUPLICATE)
        }
        if (row.date > today) return@map BrokerImportRow(row, BrokerRowStatus.CONFLICT, detail = "Дата операции в будущем")
        val paper = row.instrument
        val match = paper?.let { instrument ->
            if (instrument.identity !in listings) {
                listings[instrument.identity] = resolved[instrument.identity]?.takeIf(instrument::matches)
                    ?: brokerListingMatches(portfolioId, instrument).singleOrNull()
                    ?: instrument.declaredListing()
            }
            listings[instrument.identity]
        }
        val trade = row.kind == BrokerKind.BUY || row.kind == BrokerKind.SELL
        if (trade && match == null) return@map BrokerImportRow(row, BrokerRowStatus.NEEDS_LISTING)
        val listing = match ?: if (trade) null else paper?.manualListing()
        try {
            when (row.kind) {
                BrokerKind.BUY -> purchases += Lot(id, portfolioId, checkNotNull(listing), checkNotNull(row.quantity),
                    Money(checkNotNull(row.unitPrice), row.currency), row.fee, row.date, null, stamp = stamp, time = row.time,
                    sourceFingerprint = fingerprint)
                BrokerKind.SELL -> disposals += Sale(id, portfolioId, checkNotNull(listing), checkNotNull(row.quantity),
                    Money(checkNotNull(row.unitPrice), row.currency), row.fee, row.date, stamp = stamp, time = row.time,
                    sourceFingerprint = fingerprint)
                BrokerKind.DIVIDEND, BrokerKind.COUPON, BrokerKind.FEE -> payments += CashOperation(
                    id, portfolioId, row.date, CashKind.valueOf(row.kind.name), Money(checkNotNull(row.amount), row.currency),
                    listing, row.time, stamp, sourceFingerprint = fingerprint,
                )
            }
            known[id] = StoredBrokerOperation(false, fingerprint)
            BrokerImportRow(row, BrokerRowStatus.READY, listing)
        } catch (_: IllegalArgumentException) {
            BrokerImportRow(row, BrokerRowStatus.CONFLICT, listing, "Проверьте количество, цену или сумму операции")
        }
    }
    if (purchases.isEmpty() && disposals.isEmpty() && payments.isEmpty()) {
        return BrokerImportPlan(rows, takeUnless { rows.any { it.status.blocksImport } })
    }
    val candidate = copy(lots = (lots + purchases).sortedBy(Lot::id), sales = (sales + disposals).sortedBy(Sale::id),
        cashOperations = (cashOperations + payments).sortedBy(CashOperation::id))
    val conflicts = mapBrokerSaleConflicts(portfolioId, candidate, purchases, disposals)
    val verified = rows.map { row ->
        val reason = conflicts[idsByKey[row.operation.key]]
        if (reason != null && row.status == BrokerRowStatus.READY) row.copy(status = BrokerRowStatus.CONFLICT, detail = reason) else row
    }
    return BrokerImportPlan(verified, candidate.takeUnless { verified.any { it.status.blocksImport } })
}

private data class StoredBrokerOperation(val deleted: Boolean, val fingerprint: String?)

private val BrokerRowStatus.blocksImport get() = this == BrokerRowStatus.NEEDS_LISTING || this == BrokerRowStatus.CONFLICT

private fun BrokerInstrument.declaredListing(): Listing? = if (feed == Feed.MANUAL || board.isBlank() || symbol.isBlank()) null
    else Listing(symbol, name.ifBlank { symbol }, isin, currency, feed, board, category, market)

private fun Book.mapBrokerSaleConflicts(portfolioId: String, candidate: Book, purchases: List<Lot>, imported: List<Sale>): Map<String, String> {
    if (purchases.isEmpty() && imported.isEmpty()) return emptyMap()
    val before = tradeReport(portfolioId).sales.associate { it.sale.id to it.unmatchedQuantity }
    val ids = imported.mapTo(hashSetOf(), Sale::id)
    val after = candidate.tradeReport(portfolioId).sales
    return buildMap {
        for (result in after) {
            if (result.unmatchedQuantity <= (before[result.sale.id] ?: BigDecimal.ZERO)) continue
            if (result.sale.id in ids) put(result.sale.id, "На дату продажи недостаточно бумаг")
            else {
                val old = result.sale.listing
                val relevantBuys = purchases.filter { candidate.instrumentKey(portfolioId, it.listing) == result.instrumentKey ||
                    it.listing.currency == old.currency && it.listing.symbol.equals(old.symbol, true) }.map(Lot::id)
                val relevantSales = imported.filter { candidate.instrumentKey(portfolioId, it.listing) == result.instrumentKey &&
                    it.noLaterThan(result.sale) }.map(Sale::id)
                val affected = (relevantBuys + relevantSales).ifEmpty { purchases.map(Lot::id) + imported.map(Sale::id) }
                for (id in affected) put(id, "После импорта не хватит бумаг для сохранённой продажи ${old.symbol}")
            }
        }
    }
}

private fun Sale.noLaterThan(other: Sale): Boolean = date < other.date ||
    date == other.date && (time ?: LocalTime.MAX) <= (other.time ?: LocalTime.MAX)

private fun brokerId(portfolio: String, key: String) =
    "broker-${UUID.nameUUIDFromBytes("${portfolio.length}:$portfolio:$key".encodeToByteArray())}"
