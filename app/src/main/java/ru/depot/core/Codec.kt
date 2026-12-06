package ru.depot.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

object Codec {
    private const val legacyVersion = 1
    private const val accountsVersion = 2
    private const val importedLotsVersion = 3
    private const val assetGroupsVersion = 4
    private const val ledgerVersion = 5
    private const val splitsVersion = 6
    private const val brokerVersion = 7
    private const val propertyCategoriesVersion = 8
    private const val propertyOrderVersion = 9
    private const val depositContractVersion = 10
    private const val cryptoVersion = 11
    private const val cryptoPortfolioVersion = 12
    private const val tiingoVersion = 13
    private const val accountLedgerVersion = 14
    const val maxFileSize = 12 * 1024 * 1024

    fun encodeBook(book: Book): ByteArray {
        val version = when {
            book.accountOperations.isNotEmpty() || book.accounts.any {
                it.type == AccountType.SAVINGS || it.balanceSince != null || it.loanTerms != null
            } -> accountLedgerVersion
            book.lots.any { it.listing.feed == Feed.TIINGO } || book.sales.any { it.listing.feed == Feed.TIINGO } ||
                book.splits.any { it.listing.feed == Feed.TIINGO } ||
                book.cashOperations.any { it.listing?.feed == Feed.TIINGO } -> tiingoVersion
            book.lots.any { it.listing.category == Category.CRYPTO } ||
                book.sales.any { it.listing.category == Category.CRYPTO } -> cryptoPortfolioVersion
            book.properties.any { it.crypto != null } -> cryptoVersion
            book.accounts.any { it.opened != null || it.openingPrincipal != null || it.termInterestOverride != null } -> depositContractVersion
            book.propertyOrders.isNotEmpty() -> propertyOrderVersion
            book.propertyCategories.isNotEmpty() || book.properties.any { it.customCategoryId != null } -> propertyCategoriesVersion
            book.cashOperations.isNotEmpty() || book.lots.any { it.time != null || it.sourceFingerprint != null } ||
                book.sales.any { it.time != null || it.sourceFingerprint != null } -> brokerVersion
            book.splits.isNotEmpty() || book.lots.any { it.manualPriceUnitsDate != null } -> splitsVersion
            book.sales.isNotEmpty() || book.lots.any { it.quoteLink != null } ||
                book.accounts.any { it.capitalization != Capitalization.NONE } -> ledgerVersion
            book.assetGroups.isNotEmpty() || book.assetPlacements.isNotEmpty() -> assetGroupsVersion
            book.lots.any { it.unitCost == null || it.quantityAsOf != null } -> importedLotsVersion
            book.accounts.isNotEmpty() -> accountsVersion
            else -> legacyVersion
        }
        return JSONObject()
            .put("version", version)
            .put("portfolios", JSONArray(book.portfolios.sortedBy { it.id }.map { header(it).put("name", it.name) }))
            .put("lots", JSONArray(book.lots.sortedBy { it.id }.map {
                header(it).put("portfolio", it.portfolioId).put("listing", listing(it.listing))
                    .put("quantity", it.quantity.toString()).put("price", it.unitCost?.let(::money))
                    .put("fee", it.fee.toString()).put("purchased", it.purchased.toString())
                    .put("quantityAsOf", it.quantityAsOf?.toString())
                    .put("debt", it.debt?.let(::money)).put("manual", it.manualPrice?.let(::money))
                    .put("manualPriceUnitsDate", it.manualPriceUnitsDate?.toString())
                    .put("time", it.time?.toString())
                    .put("sourceFingerprint", it.sourceFingerprint)
                    .put("quoteLink", it.quoteLink?.let(::quoteLink))
                    .put("legacyCrypto", it.legacyCrypto?.let(::legacyCrypto))
            }))
            .put("properties", JSONArray(book.properties.sortedBy { it.id }.map {
                header(it).put("name", it.name).put("category", it.category.name)
                    .put("value", money(it.value)).put("debt", it.debt?.let(::money))
                    .put("acquired", it.acquired?.toString()).put("note", it.note).put("customCategory", it.customCategoryId)
                    .put("crypto", it.crypto?.let(::crypto))
            })).apply {
                if (version >= propertyOrderVersion) {
                    put("propertyOrders", JSONArray(book.propertyOrders.sortedBy { it.id }.map {
                        header(it).put("order", it.order.toPlainString())
                    }))
                }
                if (version >= propertyCategoriesVersion) {
                    put("propertyCategories", JSONArray(book.propertyCategories.sortedBy { it.id }.map { header(it).put("name", it.name) }))
                }
                if (version >= accountsVersion) put("accounts", JSONArray(book.accounts.sortedBy { it.id }.map {
                    header(it).put("name", it.name).put("type", it.type.name).put("balance", money(it.balance))
                        .put("rate", it.annualRate?.toString()).put("maturity", it.maturity?.toString())
                        .put("capitalization", it.capitalization.name.takeIf { _ -> it.capitalization != Capitalization.NONE })
                        .put("opened", it.opened?.toString())
                        .put("openingPrincipal", it.openingPrincipal?.toPlainString())
                        .put("termInterestOverride", it.termInterestOverride?.toPlainString())
                        .put("balanceSince", it.balanceSince?.toString())
                        .put("loanTerms", it.loanTerms?.let { terms ->
                            JSONObject().put("dayCount", terms.dayCount.name)
                                .put("firstPayment", terms.firstPayment?.toString())
                                .put("openingInterest", terms.openingInterest.toString())
                        })
                }))
                if (version >= accountLedgerVersion) put("accountOperations", JSONArray(book.accountOperations.sortedBy { it.id }.map {
                    header(it).put("account", it.accountId).put("kind", it.kind.name)
                        .put("money", money(it.money)).put("date", it.date.toString())
                        .put("order", stampHeader(it.order)).put("correctionDelta", it.correctionDelta?.toString())
                }))
                if (version >= assetGroupsVersion) {
                    put("assetGroups", JSONArray(book.assetGroups.sortedBy { it.id }.map {
                        header(it).put("name", it.name).put("order", it.order.toPlainString())
                    }))
                    put("assetPlacements", JSONArray(book.assetPlacements.sortedBy { it.id }.map {
                        stampHeader(it.stamp).put("id", it.asset.id).put("kind", it.asset.kind.name)
                            .put("group", it.groupId).put("order", it.order.toPlainString())
                    }))
                }
                if (version >= ledgerVersion) put("sales", JSONArray(book.sales.sortedBy { it.id }.map {
                    header(it).put("portfolio", it.portfolioId).put("listing", listing(it.listing))
                        .put("quantity", it.quantity.toString()).put("price", money(it.unitPrice))
                        .put("fee", it.fee.toString()).put("date", it.date.toString())
                        .put("time", it.time?.toString())
                        .put("sourceFingerprint", it.sourceFingerprint)
                        .put("quoteLink", it.quoteLink?.let(::quoteLink))
                }))
                if (version >= splitsVersion) put("splits", JSONArray(book.splits.sortedBy { it.id }.map {
                    header(it).put("portfolio", it.portfolioId).put("listing", listing(it.listing))
                        .put("date", it.terms.date.toString()).put("before", it.terms.before.toString())
                        .put("after", it.terms.after.toString()).put("quoteLink", it.quoteLink?.let(::quoteLink))
                }))
                if (version >= brokerVersion) put("cashOperations", JSONArray(book.cashOperations.sortedBy { it.id }.map {
                    header(it).put("portfolio", it.portfolioId).put("date", it.date.toString())
                        .put("kind", it.kind.name).put("money", money(it.money)).put("listing", it.listing?.let(::listing))
                        .put("time", it.time?.toString())
                        .put("sourceFingerprint", it.sourceFingerprint)
                }))
            }.toString().encodeToByteArray().also {
                require(it.size <= maxFileSize) { "Книга активов превышает допустимый размер" }
            }
    }

    fun book(bytes: ByteArray): Book {
        require(bytes.size <= maxFileSize)
        val json = JSONObject(bytes.decodeToString())
        val version = json.getInt("version")
        require(version in legacyVersion..accountLedgerVersion) { "Обновите приложение, чтобы открыть эту версию книги активов" }
        return Book(
            json.getJSONArray("portfolios").decode { Portfolio(id(), getString("name"), stamp(), deleted()) },
            json.getJSONArray("lots").decode {
                Lot(id(), getString("portfolio"), listing(getJSONObject("listing")),
                    getString("quantity").toBigDecimal(),
                    if (version < importedLotsVersion || has("price")) money(getJSONObject("price")) else null,
                    getString("fee").toBigDecimal(), LocalDate.parse(getString("purchased")),
                    optJSONObject("debt")?.let(::money), optJSONObject("manual")?.let(::money), stamp(), deleted(),
                    if (version >= importedLotsVersion) day("quantityAsOf") else null, readQuoteLink(),
                    if (version >= splitsVersion) day("manualPriceUnitsDate") else null,
                    if (version >= brokerVersion) time() else null, if (version >= brokerVersion) sourceFingerprint() else null,
                    if (version >= cryptoPortfolioVersion) optJSONObject("legacyCrypto")?.let(::legacyCrypto) else null)
            },
            json.getJSONArray("properties").decode {
                Property(id(), getString("name"), Category.valueOf(getString("category")),
                    money(getJSONObject("value")), optJSONObject("debt")?.let(::money),
                    day("acquired"), optString("note"), stamp(), deleted(),
                    if (version >= propertyCategoriesVersion) optString("customCategory").takeIf(String::isNotBlank) else null,
                    if (version >= cryptoVersion) optJSONObject("crypto")?.let(::crypto) else null)
            },
            if (version == legacyVersion) emptyList() else json.getJSONArray("accounts").decode {
                FinancialAccount(id(), getString("name"), AccountType.valueOf(getString("type")),
                    money(getJSONObject("balance")), optString("rate").takeIf { it.isNotEmpty() }?.toBigDecimal(),
                    day("maturity"), stamp(), deleted(),
                    if (version >= ledgerVersion && has("capitalization")) Capitalization.valueOf(getString("capitalization"))
                    else Capitalization.NONE,
                    opened = if (version >= depositContractVersion) day("opened") else null,
                    openingPrincipal = if (version >= depositContractVersion) optionalAmount("openingPrincipal") else null,
                    termInterestOverride = if (version >= depositContractVersion) optionalAmount("termInterestOverride") else null,
                    balanceSince = if (version >= accountLedgerVersion) day("balanceSince") else null,
                    loanTerms = if (version >= accountLedgerVersion) optJSONObject("loanTerms")?.let { terms ->
                        LoanTerms(LoanDayCount.valueOf(terms.getString("dayCount")), terms.day("firstPayment"),
                            terms.getString("openingInterest").toBigDecimal())
                    } else null)
            },
            if (version < assetGroupsVersion) emptyList() else json.getJSONArray("assetGroups").decode {
                AssetGroup(id(), getString("name"), order(), stamp(), deleted())
            },
            if (version < assetGroupsVersion) emptyList() else json.getJSONArray("assetPlacements").decode {
                AssetPlacement(AssetRef(AssetKind.valueOf(getString("kind")), id()),
                    if (has("group")) getString("group") else null, order(), stamp())
            },
            if (version < ledgerVersion) emptyList() else json.getJSONArray("sales").decode {
                Sale(id(), getString("portfolio"), listing(getJSONObject("listing")), getString("quantity").toBigDecimal(),
                    money(getJSONObject("price")), getString("fee").toBigDecimal(), LocalDate.parse(getString("date")),
                    stamp(), deleted(), readQuoteLink(), if (version >= brokerVersion) time() else null,
                    if (version >= brokerVersion) sourceFingerprint() else null)
            },
            if (version < splitsVersion) emptyList() else json.getJSONArray("splits").decode {
                StockSplit(id(), getString("portfolio"), listing(getJSONObject("listing")),
                    SplitTerms(LocalDate.parse(getString("date")), getString("before").toBigDecimal(), getString("after").toBigDecimal()),
                    stamp(), deleted(), readQuoteLink())
            },
            if (version < brokerVersion) emptyList() else json.getJSONArray("cashOperations").decode {
                CashOperation(id(), getString("portfolio"), LocalDate.parse(getString("date")), CashKind.valueOf(getString("kind")),
                    money(getJSONObject("money")), optJSONObject("listing")?.let(::listing), time(), stamp(), deleted(), sourceFingerprint())
            },
            if (version < propertyCategoriesVersion) emptyList() else json.getJSONArray("propertyCategories").decode {
                PropertyCategory(id(), getString("name"), stamp(), deleted())
            },
            if (version < propertyOrderVersion) emptyList() else json.getJSONArray("propertyOrders").decode {
                PropertyOrder(id(), order(), stamp())
            },
            if (version < accountLedgerVersion) emptyList() else json.getJSONArray("accountOperations").decode {
                AccountOperation(id(), getString("account"), AccountOperationKind.valueOf(getString("kind")),
                    money(getJSONObject("money")), LocalDate.parse(getString("date")), stamp(), deleted(),
                    getJSONObject("order").stamp(), optionalAmount("correctionDelta"))
            },
        ).migrateCryptoProperties()
    }

    fun encodeMarket(cache: MarketCache): ByteArray = JSONObject()
        .put("quotes", JSONObject(cache.quotes.mapValues { (_, quote) ->
            JSONObject().put("money", money(quote.money)).put("day", quote.day.toString())
                .put("close", quote.isPreviousClose).put("source", quote.source?.name)
                .put("quotedAt", quote.quotedAt?.toString())
        }))
        .put("rates", JSONObject(cache.rates.rubles.mapKeys { it.key.name }.mapValues { it.value.toString() }))
        .put("day", cache.rates.day?.toString())
        .put("updated", cache.refreshedAt)
        .put("lastCheck", cache.lastCheck?.let { check ->
            JSONObject().put("quotes", JSONObject(check.quotes.mapValues { it.value.name }))
                .put("rates", check.rates.name)
        }).toString().encodeToByteArray()

    fun market(bytes: ByteArray): MarketCache {
        val json = JSONObject(bytes.decodeToString())
        val quotes = json.getJSONObject("quotes")
        val rates = json.getJSONObject("rates")
        return MarketCache(quotes.keys().asSequence().associateWith { key ->
            val quote = quotes.getJSONObject(key)
            Quote(money(quote.getJSONObject("money")), LocalDate.parse(quote.getString("day")), quote.optBoolean("close"),
                QuoteSource.entries.find { it.name == quote.optString("source") },
                runCatching { Instant.parse(quote.optString("quotedAt")) }.getOrNull())
        }, Rates(json.day("day"), rates.keys().asSequence().associate { key ->
            Fx.valueOf(key) to rates.getString(key).toBigDecimal()
        }), json.optLong("updated"), json.optJSONObject("lastCheck")?.let { check ->
            val rateCheck = QuoteCheck.entries.find { it.name == check.optString("rates") }
            val checkedQuotes = check.optJSONObject("quotes")
            if (rateCheck == null || checkedQuotes == null) null else MarketCheck(
                checkedQuotes.keys().asSequence().mapNotNull { key ->
                    QuoteCheck.entries.find { it.name == checkedQuotes.optString(key) }?.let { key to it }
                }.toMap(), rateCheck,
            )
        })
    }

    private fun header(entry: Entry) = stampHeader(entry.stamp).put("id", entry.id).put("deleted", entry.deleted)

    private fun stampHeader(stamp: Stamp) = JSONObject().put("counter", stamp.counter).put("device", stamp.device)

    private fun quoteLink(link: QuoteLink) = stampHeader(link.stamp).put("originalKey", link.originalKey)
    private fun JSONObject.readQuoteLink() = optJSONObject("quoteLink")?.let { QuoteLink(it.getString("originalKey"), it.stamp()) }

    private fun JSONObject.id() = getString("id")
    private fun JSONObject.stamp() = Stamp(getLong("counter"), getString("device"))
    private fun JSONObject.deleted() = optBoolean("deleted")
    private fun JSONObject.order() = getString("order").let { text ->
        require(!text.contains('e', ignoreCase = true))
        text.toBigDecimal()
    }
    private fun JSONObject.optionalAmount(key: String) = optString(key).takeIf(String::isNotBlank)?.toBigDecimal()
    private fun JSONObject.day(key: String) = optString(key).takeIf { it.isNotBlank() }?.let(LocalDate::parse)
    private fun JSONObject.time() = optString("time").takeIf { it.isNotBlank() }?.let(LocalTime::parse)
    private fun JSONObject.sourceFingerprint() = optString("sourceFingerprint").takeIf { it.isNotBlank() }

    private fun crypto(value: CryptoHolding) = JSONObject().put("symbol", value.symbol)
        .put("quantity", value.quantity.toPlainString()).put("unitPrice", money(value.unitPrice))
        .put("pricedOn", value.pricedOn?.toString()).put("storage", value.storage)

    private fun crypto(json: JSONObject) = with(json) {
        CryptoHolding(getString("symbol"), getString("quantity").toBigDecimal(),
            money(getJSONObject("unitPrice")), day("pricedOn"), optString("storage"))
    }

    private fun money(value: Money) = JSONObject().put("amount", value.amount.toString())
        .put("currency", value.currency.name)

    private fun money(json: JSONObject) =
        Money(json.getString("amount").toBigDecimal(), Fx.valueOf(json.getString("currency")))

    private fun legacyCrypto(value: LegacyCryptoDetails) = JSONObject().put("storage", value.storage)
        .put("note", value.note).put("pricedOn", value.pricedOn?.toString())
        .put("purchaseDateKnown", value.purchaseDateKnown)

    private fun legacyCrypto(json: JSONObject) = with(json) {
        LegacyCryptoDetails(optString("storage"), optString("note"), day("pricedOn"), getBoolean("purchaseDateKnown"))
    }

    private fun listing(value: Listing) = JSONObject().put("symbol", value.symbol).put("name", value.name)
        .put("isin", value.isin).put("currency", value.currency.name).put("feed", value.feed.name)
        .put("market", value.market).put("board", value.board).put("category", value.category.name)

    private fun listing(json: JSONObject) = with(json) {
        Listing(getString("symbol"), getString("name"), getString("isin"), Fx.valueOf(getString("currency")),
            Feed.valueOf(getString("feed")), getString("board"), Category.valueOf(getString("category")), optString("market"))
    }

    private fun <T : Entry> JSONArray.decode(read: JSONObject.() -> T): List<T> {
        val entries = List(length()) { index -> getJSONObject(index).read() }
        require(entries.distinctBy { it.id }.size == entries.size) { "Повторяющиеся идентификаторы в файле" }
        return entries.sortedBy { it.id }
    }
}
