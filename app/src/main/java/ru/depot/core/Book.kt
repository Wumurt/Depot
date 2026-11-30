package ru.depot.core

import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import java.util.UUID

internal val precision = MathContext.DECIMAL128

enum class Fx(val sign: String) {
    RUB("₽"), USD("$"), EUR("€"), GBP("£"), CNY("¥"), CHF("CHF"), JPY("¥"),
    HKD("HK$"), AED("AED"), CAD("CA$"), AUD("A$"), KZT("₸"), SGD("S$"),
    INR("₹"), SEK("kr"), TRY("₺"), BRL("R$"), KRW("₩"), NZD("NZ$"),
    NOK("kr"), DKK("kr"), PLN("zł"), CZK("Kč"), ZAR("R"), ISK("kr"), ILS("₪");

    companion object {
        fun parse(code: String): Fx? = when (code.trim()) {
            "SUR", "RUR" -> RUB
            "GBX", "GBp" -> GBP
            "ZAc", "ZAC" -> ZAR
            "ILA" -> ILS
            else -> entries.find { it.name == code.trim().uppercase(Locale.ROOT) }
        }
    }
}

enum class Category(val title: String, val isProperty: Boolean = false) {
    STOCK("Акции"), BOND("Облигации"), FUND("Фонды"), SECURITY("Прочие бумаги"),
    HOME("Недвижимость", true), CAR("Транспорт", true), CASH("Деньги", true), OTHER("Другое", true),
    DEPOSIT("Вклады"), LOAN_GIVEN("Выданные займы");

    val isSecurity get() = ordinal <= SECURITY.ordinal
}

enum class Feed { MOEX, TWELVE, MANUAL }

data class Money(val amount: BigDecimal, val currency: Fx) {
    init { require(amount.signum() >= 0 && amount.precision() <= 32 && amount.scale() in -16..24) }
}

data class Listing(
    val symbol: String,
    val name: String,
    val isin: String,
    val currency: Fx,
    val feed: Feed = Feed.MANUAL,
    val board: String = "",
    val category: Category = Category.STOCK,
    val market: String = "",
) {
    init {
        require(symbol.isNotBlank() && name.isNotBlank() && category.isSecurity)
        require(isin.isEmpty() || validIsin(isin))
    }

    internal val legacyKey get() = "$feed:$board:$symbol:$currency"
    val key get() = "$legacyKey:${isin.uppercase(Locale.ROOT)}:$market"

    val isMoexAlias get() = feed == Feed.TWELVE && board.equals("MISX", true)

    fun matchesMoex(candidate: Listing): Boolean =
        isMoexAlias && candidate.feed == Feed.MOEX && currency == candidate.currency &&
            symbol.equals(candidate.symbol, true) && (isin.isEmpty() || isin.equals(candidate.isin, true))
}

fun combineListingResults(moex: List<Listing>, global: List<Listing>): List<Listing> =
    (moex + global.filterNot { listing -> moex.any(listing::matchesMoex) }).distinctBy { it.key }

data class Stamp(val counter: Long, val device: String) : Comparable<Stamp> {
    init { require(counter in 0 until Long.MAX_VALUE) }

    override fun compareTo(other: Stamp): Int = compareValuesBy(this, other, Stamp::counter, Stamp::device)

    companion object { val Initial = Stamp(0, "") }
}

data class QuoteLink(val originalKey: String, val stamp: Stamp)

interface Entry {
    val id: String
    val stamp: Stamp
    val deleted: Boolean
}

data class Portfolio(
    override val id: String,
    val name: String,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
) : Entry {
    init { require(id.isNotBlank() && name.isNotBlank() && name.length <= 80) }
}

data class Lot(
    override val id: String,
    val portfolioId: String,
    val listing: Listing,
    val quantity: BigDecimal,
    val unitCost: Money?,
    val fee: BigDecimal,
    val purchased: LocalDate,
    val debt: Money?,
    val manualPrice: Money? = null,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
    val quantityAsOf: LocalDate? = null,
    val quoteLink: QuoteLink? = null,
    val manualPriceUnitsDate: LocalDate? = null,
    val time: LocalTime? = null,
    val sourceFingerprint: String? = null,
) : Entry {
    init {
        require(id.isNotBlank() && portfolioId.isNotBlank())
        require(quantity.signum() > 0 && quantity.precision() <= 20 && quantity.scale() in -10..12)
        require(fee.signum() >= 0 && fee.precision() <= 20 && fee.scale() in -10..12)
        require(unitCost == null || unitCost.currency == listing.currency)
        require(manualPrice == null || manualPrice.currency == listing.currency)
        require(quantityAsOf == null || quantityAsOf >= purchased) { "Дата покупки позже даты снимка количества" }
    }
}

data class Property(
    override val id: String,
    val name: String,
    val category: Category,
    val value: Money,
    val debt: Money?,
    val acquired: LocalDate?,
    val note: String = "",
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
) : Entry {
    init {
        require(id.isNotBlank() && name.isNotBlank() && name.length <= 100)
        require(category.isProperty && note.length <= 1000)
    }
}

enum class AccountType(val title: String, val assetCategory: Category? = null) {
    DEPOSIT("Вклад", Category.DEPOSIT),
    LOAN_GIVEN("Выданный заём", Category.LOAN_GIVEN),
    LOAN_TAKEN("Полученный заём"),
    CREDIT("Кредит");

    val isDebt get() = assetCategory == null
}

data class FinancialAccount(
    override val id: String,
    val name: String,
    val type: AccountType,
    val balance: Money,
    val annualRate: BigDecimal? = null,
    val maturity: LocalDate? = null,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
    val capitalization: Capitalization = Capitalization.NONE,
) : Entry {
    init {
        require(id.isNotBlank() && name.isNotBlank() && name.length <= 100)
        require(annualRate == null || annualRate.signum() >= 0 && annualRate.scale() in 0..8 && annualRate.precision() <= 24)
        require(type == AccountType.DEPOSIT || capitalization == Capitalization.NONE)
    }
}

data class Book(
    val portfolios: List<Portfolio> = emptyList(),
    val lots: List<Lot> = emptyList(),
    val properties: List<Property> = emptyList(),
    val accounts: List<FinancialAccount> = emptyList(),
    val assetGroups: List<AssetGroup> = emptyList(),
    val assetPlacements: List<AssetPlacement> = emptyList(),
    val sales: List<Sale> = emptyList(),
    val splits: List<StockSplit> = emptyList(),
    val cashOperations: List<CashOperation> = emptyList(),
) {
    val activeLots get() = lots.filterNot { it.deleted }
    val activeSales get() = sales.filterNot { it.deleted }
    val activeProperties get() = properties.filterNot { it.deleted }
    val activeAccounts get() = accounts.filterNot { it.deleted }
    val activeCashOperations get() = cashOperations.filterNot { it.deleted }
    private val trading by lazy { Trading(lots, sales, splits) }

    fun instrumentKey(portfolioId: String, listing: Listing): String = trading.instrumentKey(portfolioId, listing)

    fun splitsFor(portfolioId: String, listing: Listing): List<StockSplit> =
        trading.splitRecords(portfolioId, instrumentKey(portfolioId, listing)).filterNot(StockSplit::deleted)

    fun splitsForPortfolio(portfolioId: String): List<StockSplit> = trading.splitRecords(portfolioId).filterNot(StockSplit::deleted)

    fun tradeReport(portfolioId: String? = null): TradeReport {
        val report = trading.report
        if (portfolioId == null) return report
        return TradeReport(report.openLots.filter { it.lot.portfolioId == portfolioId },
            report.sales.filter { it.sale.portfolioId == portfolioId })
    }

    val activePortfolios: List<Portfolio>
        get() {
            val known = portfolios.associateBy { it.id }
            val active = portfolios.filterNot { it.deleted }
            val activeIds = active.mapTo(mutableSetOf()) { it.id }
            val recovered = (activeLots.map { it.portfolioId } + activeSales.map { it.portfolioId } + activeCashOperations.map { it.portfolioId })
                .distinct().filterNot { it in activeIds }
                .map { id -> Portfolio(id, known[id]?.name ?: "Восстановленный портфель") }
            return (active + recovered).sortedWith(compareBy({ it.name.lowercase(Locale.ROOT) }, { it.id }))
        }

    val activeAssetGroups: List<AssetGroup> by lazy {
        assetGroups.filterNot { it.deleted }.sortedWith(compareBy(AssetGroup::order, AssetGroup::id))
    }
    private val assetOrganization by lazy { AssetOrganization(this) }

    fun assetRefs(groupId: String?): List<AssetRef> = assetOrganization.inGroup(groupId).map(AssetPlacement::asset)

    fun withAssetGroup(id: String, name: String, stamp: Stamp): Book {
        val previous = assetGroups.find { it.id == id }
        val trimmed = name.trim()
        if (previous != null && (previous.deleted || stamp <= previous.stamp || trimmed == previous.name)) return this
        val order = previous?.order ?: orderAfter(activeAssetGroups.lastOrNull()?.order)
        return copy(assetGroups = mergeEntries(assetGroups, listOf(AssetGroup(id, trimmed, order, stamp))))
    }

    fun withoutAssetGroup(id: String, stamp: Stamp): Book {
        val group = activeAssetGroups.find { it.id == id } ?: return this
        if (stamp <= group.stamp) return this
        return copy(assetGroups = mergeEntries(assetGroups, listOf(group.copy(stamp = stamp, deleted = true))))
    }

    fun withAssetPlaced(asset: AssetRef, groupId: String?, stamp: Stamp): Book {
        val group = assetOrganization
        val current = group.placement(asset) ?: return this
        if (stamp <= current.stamp || groupId == group.groupOf(current) || groupId != null && !group.hasGroup(groupId)) return this
        val order = orderAfter(group.inGroup(groupId).lastOrNull()?.order)
        return copy(assetPlacements = mergeEntries(assetPlacements, listOf(current.copy(groupId = groupId, order = order, stamp = stamp))))
    }

    fun withAssetMoved(asset: AssetRef, offset: Int, stamp: Stamp): Book {
        val group = assetOrganization
        val current = group.placement(asset) ?: return this
        val assets = group.inGroup(group.groupOf(current))
        val moved = assets.adjacentMove(assets.indexOf(current), offset, AssetPlacement::order)
        if (moved.isEmpty() || moved.any { (entry, _) -> stamp <= entry.stamp }) return this
        return copy(assetPlacements = mergeEntries(assetPlacements, moved.map { (entry, order) ->
            entry.copy(order = order, stamp = stamp)
        }))
    }

    fun withAssetGroupMoved(id: String, offset: Int, stamp: Stamp): Book {
        val groups = activeAssetGroups
        val moved = groups.adjacentMove(groups.indexOfFirst { it.id == id }, offset, AssetGroup::order)
        if (moved.isEmpty() || moved.any { (entry, _) -> stamp <= entry.stamp }) return this
        return copy(assetGroups = mergeEntries(assetGroups, moved.map { (entry, order) ->
            entry.copy(order = order, stamp = stamp)
        }))
    }

    fun nextStamp(device: String): Stamp {
        val entries = sequenceOf(portfolios, lots, properties, accounts, assetGroups, assetPlacements, sales, splits, cashOperations)
            .flatten().map { it.stamp.counter }
        val links = lots.asSequence().mapNotNull { it.quoteLink?.stamp?.counter } +
            sales.asSequence().mapNotNull { it.quoteLink?.stamp?.counter } +
            splits.asSequence().mapNotNull { it.quoteLink?.stamp?.counter }
        val max = (entries + links).maxOrNull() ?: 0L
        return Stamp(max + 1, device)
    }

    fun withSavedAccount(account: FinancialAccount): Book {
        require(accounts.none { it.id == account.id && it.deleted }) { "Этот счёт уже удалён" }
        return copy(accounts = mergeEntries(accounts, listOf(account)))
    }

    fun withSavedLots(purchases: List<Lot>, stamp: Stamp): Book {
        require(purchases.isNotEmpty()) { "Добавьте хотя бы одну покупку" }
        val first = purchases.first()
        require(purchases.all { it.portfolioId == first.portfolioId && it.purchased == first.purchased }) {
            "Выберите один портфель и одну дату для всех покупок"
        }
        require(activePortfolios.any { it.id == first.portfolioId }) { "Этот портфель уже удалён" }
        val ids = purchases.mapTo(hashSetOf()) { it.id }
        require(ids.size == purchases.size) { "В списке есть повторяющиеся покупки" }
        require(lots.none { it.id in ids && it.deleted }) { "Одна из покупок уже удалена" }
        val previous = lots.associateBy(Lot::id)
        val changed = purchases.filter { item -> previous[item.id]?.let { stamp > it.stamp } ?: true }.map { item ->
            val stored = previous[item.id]
            if (stored?.quoteLink?.originalKey == item.listing.key) item.copy(listing = stored.listing) else item
        }
        val verified = changed.mapNotNull { item ->
            val old = previous[item.id]?.listing ?: return@mapNotNull null
            if (old != item.listing && old.canResolveToMoex(item.listing)) old to item.listing else null
        }.toMap()
        val routed = replaceMoexRoutes(verified, stamp, includeManualPrices = true)
        val changedIds = changed.mapTo(hashSetOf(), Lot::id)
        val routedById = routed.lots.associateBy(Lot::id)
        val updated = routed.copy(lots = mergeEntries(routed.lots.filterNot { it.id in changedIds },
            changed.map { lot ->
                val link = routedById[lot.id]?.takeIf { it.listing.key == lot.listing.key }?.quoteLink
                lot.copy(stamp = stamp, deleted = false, quoteLink = link,
                    sourceFingerprint = previous[lot.id]?.sourceFingerprint ?: lot.sourceFingerprint)
            }))
        return validateTradeChange(updated)
    }

    fun withoutLot(id: String, stamp: Stamp): Book {
        val lot = lots.find { it.id == id } ?: return this
        if (lot.deleted || stamp <= lot.stamp) return this
        return validateTradeChange(copy(lots = mergeEntries(lots, listOf(lot.copy(stamp = stamp, deleted = true)))))
    }

    fun withSavedSale(sale: Sale): Book {
        val previous = sales.find { it.id == sale.id }
        require(previous == null || !previous.deleted) { "Эта продажа уже удалена" }
        if (previous != null && sale.stamp <= previous.stamp) return this
        require(sale.date <= LocalDate.now()) { "Дата продажи не может быть в будущем" }
        require(activePortfolios.any { it.id == sale.portfolioId }) { "Этот портфель уже удалён" }
        val listing = previous?.takeIf { it.quoteLink?.originalKey == sale.listing.key }?.listing ?: sale.listing
        val link = previous?.takeIf { it.listing.key == listing.key }?.quoteLink
        val updated = copy(sales = mergeEntries(sales, listOf(sale.copy(listing = listing, deleted = false, quoteLink = link,
            sourceFingerprint = previous?.sourceFingerprint ?: sale.sourceFingerprint))))
        return validateTradeChange(updated, sale.id)
    }

    fun withoutSale(id: String, stamp: Stamp): Book {
        val sale = sales.find { it.id == id } ?: return this
        if (sale.deleted || stamp <= sale.stamp) return this
        return copy(sales = mergeEntries(sales, listOf(sale.copy(stamp = stamp, deleted = true))))
    }

    fun withoutCashOperation(id: String, stamp: Stamp): Book {
        val operation = cashOperations.find { it.id == id } ?: return this
        if (operation.deleted || stamp <= operation.stamp) return this
        return copy(cashOperations = mergeEntries(cashOperations, listOf(operation.copy(stamp = stamp, deleted = true))))
    }

    fun withSavedSplit(portfolioId: String, listing: Listing, terms: SplitTerms, stamp: Stamp, replacingId: String? = null): Book {
        require(terms.date <= LocalDate.now()) { "Дата сплита не может быть в будущем" }
        require(listing.category != Category.BOND) { "Сплиты доступны для акций и фондов" }
        val key = instrumentKey(portfolioId, listing)
        val eligible = activeLots.any { it.portfolioId == portfolioId && it.availableOn < terms.date &&
            instrumentKey(portfolioId, it.listing) == key }
        require(eligible) { "В этом портфеле нет покупок или снимков остатка до даты сплита" }
        val records = trading.splitRecords(portfolioId, key)
        val replacing = replacingId?.let { id ->
            requireNotNull(records.find { it.id == id && !it.deleted }) { "Сплит уже изменён или удалён" }
        }
        val previous = records.find { it.terms.date == terms.date }
        require(previous == null || previous.deleted || previous.id == replacingId) { "Сплит на эту дату уже применён" }
        if (previous != null && stamp <= previous.stamp) return this
        if (replacing != null && stamp <= replacing.stamp) return this
        val origin = "${portfolioId.length}:$portfolioId:$key:${terms.date}"
        val usedIds = splits.mapTo(hashSetOf(), StockSplit::id)
        val id = replacing?.id ?: previous?.id ?: generateSequence(0) { it + 1 }
            .map { UUID.nameUUIDFromBytes("$origin:$it".encodeToByteArray()).toString() }.first { it !in usedIds }
        val split = StockSplit(id, portfolioId, listing, terms, stamp,
            quoteLink = (replacing ?: previous)?.takeIf { it.listing.key == listing.key }?.quoteLink)
        return validateTradeChange(copy(splits = mergeEntries(splits, listOf(split))))
    }

    fun withoutSplit(id: String, stamp: Stamp): Book {
        val previous = splits.find { it.id == id } ?: return this
        if (previous.deleted || stamp <= previous.stamp) return this
        val removed = previous.copy(stamp = stamp, deleted = true)
        return validateTradeChange(copy(splits = mergeEntries(splits, listOf(removed))))
    }

    private fun validateTradeChange(updated: Book, savedSaleId: String? = null): Book {
        if (updated.sales.none { !it.deleted }) return updated
        val shortages = updated.tradeReport().sales.filter { it.unmatchedQuantity.signum() > 0 }
        require(shortages.none { it.sale.id == savedSaleId }) { "На дату продажи недостаточно бумаг в портфеле" }
        if (shortages.isNotEmpty()) {
            val previous = tradeReport().sales.associate { it.sale.id to it.unmatchedQuantity }
            require(shortages.none { it.unmatchedQuantity > (previous[it.sale.id] ?: BigDecimal.ZERO) }) {
                "После изменения не хватит бумаг для сохранённой продажи"
            }
        }
        return updated
    }

    fun withImportedLots(purchases: List<Lot>): Book {
        val known = lots.mapTo(hashSetOf(), Lot::id)
        val new = purchases.filterNot { it.id in known }
        // An edit or deletion on either device must win over an independent import of the same file.
        return if (new.isEmpty()) this else withSavedLots(new, Stamp.Initial)
    }

    fun withResolvedMoexListings(resolved: Map<Listing, Listing>, device: String): Book {
        if (resolved.isEmpty()) return this
        val migrated = replaceMoexRoutes(resolved, nextStamp(device))
        // A relink is metadata repair. Do not change which sales are covered by purchases.
        return try {
            validateTradeChange(migrated)
        } catch (_: IllegalArgumentException) {
            this
        }
    }

    private fun replaceMoexRoutes(resolved: Map<Listing, Listing>, stamp: Stamp, includeManualPrices: Boolean = false): Book {
        if (resolved.isEmpty()) return this
        val candidates = activeLots.filter {
            includeManualPrices || it.matchingManualPrice(splitsFor(it.portfolioId, it.listing).lastOrNull()?.terms?.date) == null
        }.mapNotNull { lot ->
            val target = resolved[lot.listing]?.takeIf(lot.listing::canResolveToMoex) ?: return@mapNotNull null
            (lot.portfolioId to instrumentKey(lot.portfolioId, lot.listing)) to target
        }.groupBy({ it.first }, { it.second })
        val shared = candidates.mapValues { (_, targets) -> targets.distinctBy { it.isin.ifEmpty { it.key } }.singleOrNull() }
        fun target(portfolio: String, original: Listing): Listing? =
            shared[portfolio to instrumentKey(portfolio, original)]?.takeIf(original::canResolveToMoex)
        return copy(
            lots = lots.map { lot ->
                val direct = target(lot.portfolioId, lot.listing)
                if (!lot.deleted && direct != null && direct != lot.listing) {
                    lot.copy(listing = direct, quoteLink = QuoteLink(lot.quoteLink?.originalKey ?: lot.listing.key, stamp))
                } else lot
            },
            sales = sales.map { sale ->
                val direct = target(sale.portfolioId, sale.listing)
                if (!sale.deleted && direct != null && direct != sale.listing) {
                    sale.copy(listing = direct, quoteLink = QuoteLink(sale.quoteLink?.originalKey ?: sale.listing.key, stamp))
                } else sale
            },
            splits = splits.map { split ->
                val direct = target(split.portfolioId, split.listing)
                if (direct != null && direct != split.listing) {
                    split.copy(listing = direct, quoteLink = QuoteLink(split.quoteLink?.originalKey ?: split.listing.key, stamp))
                } else split
            },
        )
    }

    fun merge(other: Book): Book = Book(
        mergeEntries(portfolios, other.portfolios),
        mergeTrades(lots, other.lots, Lot::listing, Lot::quoteLink) { lot, listing, link -> lot.copy(listing = listing, quoteLink = link) },
        mergeEntries(properties, other.properties),
        mergeEntries(accounts, other.accounts),
        mergeAssetGroups(assetGroups, other.assetGroups),
        mergeEntries(assetPlacements, other.assetPlacements),
        mergeTrades(sales, other.sales, Sale::listing, Sale::quoteLink) { sale, listing, link -> sale.copy(listing = listing, quoteLink = link) },
        mergeTrades(splits, other.splits, StockSplit::listing, StockSplit::quoteLink) { split, listing, link -> split.copy(listing = listing, quoteLink = link) },
        mergeEntries(cashOperations, other.cashOperations),
    )
}

private fun mergeAssetGroups(first: List<AssetGroup>, second: List<AssetGroup>): List<AssetGroup> {
    val removed = (first + second).filter { it.deleted }.mapTo(hashSetOf(), AssetGroup::id)
    // Group IDs are never re-used. A concurrent rename or reorder can carry a newer stamp.
    return mergeEntries(first, second).map { group ->
        if (!group.deleted && group.id in removed) group.copy(deleted = true) else group
    }
}

private fun <T : Entry> mergeEntries(first: List<T>, second: List<T>): List<T> =
    (first + second).groupBy { it.id }.values.map { entries -> entries.maxBy { it.stamp } }.sortedBy { it.id }

private fun <T : Entry> mergeTrades(
    first: List<T>, second: List<T>, listing: (T) -> Listing, link: (T) -> QuoteLink?,
    relink: (T, Listing, QuoteLink) -> T,
): List<T> = (first + second).groupBy { it.id }.values.map { entries ->
    val record = entries.maxBy { it.stamp }
    if (record.deleted) record else {
        val original = link(record)?.originalKey ?: listing(record).key
        val newest = entries.filter { !it.deleted && listing(it).currency == listing(record).currency }
            .mapNotNull { entry -> link(entry)?.takeIf { it.originalKey == original }?.let { entry to it } }
            .maxByOrNull { it.second.stamp }
        if (newest == null) record else relink(record, listing(newest.first), newest.second)
    }
}.sortedBy { it.id }

fun validIsin(value: String): Boolean {
    val isin = value.trim().uppercase(Locale.ROOT)
    if (!isin.matches(Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]"))) return false
    val digits = buildString {
        for (char in isin) {
            if (char in 'A'..'Z') append(char - 'A' + 10) else append(char)
        }
    }
    return digits.reversed().mapIndexed { index, char ->
        val n = char.digitToInt() * if (index % 2 == 0) 1 else 2
        n / 10 + n % 10
    }.sum() % 10 == 0
}
