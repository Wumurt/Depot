package ru.depot.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

internal enum class BrokerKind(val title: String) {
    BUY("Покупка"), SELL("Продажа"), DIVIDEND("Дивиденды"), COUPON("Купон"), FEE("Комиссия");

    val isTrade get() = this == BUY || this == SELL
}

internal data class BrokerInstrument(
    val symbol: String,
    val isin: String,
    val name: String,
    val currency: Fx,
    val category: Category = Category.STOCK,
    val board: String = "",
    val feed: Feed = Feed.MANUAL,
    val market: String = "",
)

internal data class BrokerOperation(
    val key: String,
    val location: String,
    val kind: BrokerKind,
    val date: LocalDate,
    val currency: Fx,
    val instrument: BrokerInstrument?,
    val quantity: BigDecimal?,
    val unitPrice: BigDecimal?,
    val fee: BigDecimal,
    val amount: BigDecimal?,
    val time: LocalTime? = null,
    val sourceFingerprint: String = "",
)

internal data class BrokerProblem(val location: String, val reason: String)

internal data class BrokerReport(val operations: List<BrokerOperation>, val problems: List<BrokerProblem>) {
    companion object {
        fun read(bytes: ByteArray): BrokerReport = parse(BrokerTables.read(bytes))

        fun parse(sheets: List<BrokerSheet>): BrokerReport {
            val operations = linkedMapOf<String, BrokerOperation>()
            val fingerprints = mutableMapOf<String, String>()
            val conflicts = mutableSetOf<String>()
            val occurrences = mutableMapOf<String, Int>()
            val problems = mutableListOf<BrokerProblem>()
            var foundHeader = false
            for (sheet in sheets) {
                var header: BrokerHeader? = null
                var defaultAccount = ""
                for (raw in sheet.rows) {
                    val cells = raw.cells.map { it.trim().removePrefix("\uFEFF") }
                    if (cells.none { it.isNotEmpty() }) continue
                    val prefix = BrokerPrefix.read(cells)
                    if (prefix != null && prefix.marker in accountMarkers) {
                        defaultAccount = if (prefix.marker in startAccounts) prefix.section else ""
                        header = null
                        continue
                    }
                    if (prefix?.marker in sectionBoundaries) {
                        header = null
                        continue
                    }
                    val values = if (prefix == null) cells else cells.drop(2)
                    if (values.take(2).any { label(it) in summaryLabels }) continue
                    val candidate = if (prefix?.marker == "data") null else BrokerHeader.read(values, prefix?.section)
                    if (candidate != null || prefix?.marker == "header") {
                        header = candidate
                        foundHeader = foundHeader || candidate != null
                        continue
                    }
                    val active = header ?: continue
                    if (active.section != prefix?.section) continue
                    val location = "${sheet.name} · строка ${raw.number}"
                    try {
                        if (!sheet.fromWorkbook && values.size > active.columnCount) {
                            invalid("В строке лишние столбцы. Проверьте разделитель CSV и кавычки вокруг чисел с запятой")
                        }
                        val entry = BrokerRow(active, values, sheet.fromWorkbook).operation(location, sheet.date1904, defaultAccount)
                        val details = entry.fingerprint
                        val key = if (entry.reference.isEmpty()) {
                            val occurrence = (occurrences[details] ?: 0) + 1
                            occurrences[details] = occurrence
                            fingerprint("values", details, occurrence.toString())
                        } else {
                            val namespace = if (entry.operation.kind.isTrade) "trade" else entry.operation.kind.name
                            fingerprint("reference", entry.broker, entry.account, namespace, entry.reference)
                        }
                        if (key in conflicts) continue
                        val previous = fingerprints.putIfAbsent(key, details)
                        if (previous == null) {
                            operations[key] = entry.operation.copy(key = key, sourceFingerprint = details)
                        } else if (previous != details) {
                            val original = operations.remove(key)
                            conflicts.add(key)
                            problems.add(BrokerProblem(location, "Операции с одинаковым ID различаются (${original?.location})"))
                        }
                    } catch (error: InvalidBrokerRow) {
                        problems.add(BrokerProblem(location, error.reason))
                    }
                }
            }
            if (!foundHeader) {
                problems.add(BrokerProblem("Файл", "Не найдены колонки даты и типа операции"))
            } else if (operations.isEmpty() && problems.isEmpty()) {
                problems.add(BrokerProblem("Файл", "В таблице нет операций"))
            }
            return BrokerReport(operations.values.toList(), problems)
        }
    }
}

private val accountMarkers = setOf("bof", "boa", "eof", "eoa")
private val startAccounts = setOf("bof", "boa")
private val sectionBoundaries = setOf("bos", "eos")
private val sectionMarkers = sectionBoundaries + setOf("header", "data")
private val summaryLabels = setOf("total", "totals", "subtotal", "subtotals", "grandtotal", "summary", "итого", "всего")

private data class BrokerPrefix(val marker: String, val section: String) {
    companion object {
        fun read(cells: List<String>): BrokerPrefix? {
            val first = label(cells.getOrNull(0).orEmpty())
            val second = label(cells.getOrNull(1).orEmpty())
            if (first in accountMarkers) return BrokerPrefix(first, cells.getOrNull(1).orEmpty())
            if (second in sectionMarkers && first.isNotEmpty()) return BrokerPrefix(second, first)
            return if (first in sectionMarkers && second.isNotEmpty()) BrokerPrefix(first, second) else null
        }
    }
}

private enum class BrokerField(vararg val aliases: String) {
    DATE("Trade Date", "Date", "Operation Date", "Transaction Date", "Дата сделки", "Дата операции", "Дата"),
    DATE_TIME("Date/Time", "Trade Date/Time", "Дата и время", "Дата и время операции"),
    TIME("Trade Time", "Time", "Время сделки", "Время операции", "Время"),
    SIDE("Buy/Sell", "Side", "Направление", "Вид сделки", "Покупка продажа"),
    TYPE("Type", "Operation Type", "Transaction Type", "Operation", "Action", "Тип операции", "Вид операции", "Операция", "Тип"),
    ACTIVITY("Activity Code"),
    CURRENCY("CurrencyPrimary", "Currency", "Trade Currency", "Валюта сделки", "Валюта расчётов", "Валюта операции", "Валюта"),
    SYMBOL("Symbol", "Ticker", "Тикер", "Код бумаги", "Код ценной бумаги", "Код инструмента", "Код актива"),
    ISIN("ISIN", "Код ISIN"),
    NAME("Name", "Security Name", "Instrument Name", "Description", "Наименование бумаги", "Наименование", "Название"),
    DESCRIPTION("Activity Description"),
    CATEGORY("Asset Category", "Asset Class", "Category", "Security Type", "Тип инструмента", "Категория", "Вид бумаги", "Тип актива"),
    QUANTITY("Quantity", "Qty", "Trade Quantity", "Количество", "Количество бумаг", "Кол-во", "Кол-во ЦБ"),
    PRICE("Trade Price", "Unit Price", "Price", "T. Price", "Цена сделки", "Цена за единицу", "Цена за 1 шт.", "Цена"),
    FEE("IB Commission", "Trade Commission", "Commission", "Fee", "Comm/Fee", "Комиссия всего", "Комиссия", "Комиссия брокера"),
    FEE_CURRENCY("IB Commission Currency", "Fee Currency", "Commission Currency", "Валюта комиссии"),
    TAXES("Taxes"),
    AMOUNT("Amount", "Cash Amount", "Payment Amount", "Сумма операции", "Сумма выплаты", "Сумма"),
    CREDIT("Credit", "Кредит", "Зачисление"),
    DEBIT("Debit", "Дебет", "Списание"),
    ID("Transaction ID", "Operation ID", "ID", "Номер операции", "Номер транзакции", "ID операции"),
    TRADE_ID("Trade ID", "Execution ID", "IB Execution ID", "Номер сделки", "ID сделки"),
    CASH_ID("Cash Transaction ID"),
    BROKER("Broker", "Broker Name", "Брокер"),
    ACCOUNT("Client Account ID", "Account ID", "Account", "Acct ID", "Счёт", "Брокерский счёт", "Номер счёта", "Номер договора"),
    STATUS("Status", "Статус", "Статус операции", "Статус сделки"),
    CODES("Notes/Codes", "Trade Code", "Codes", "Code"),
    ORIGINAL_TRADE("Original Trade ID"),
    DETAIL("Level Of Detail"),
    MULTIPLIER("Multiplier"),
    BOARD("Board", "Board ID", "Код режима торгов", "Режим торгов", "Код площадки"),
    FEED("Feed", "Источник котировок"),
    MARKET("Market", "Рынок"),
}

private class BrokerHeader(
    val section: String?,
    val ibkr: Boolean,
    val ledger: Boolean,
    val columnCount: Int,
    private val indices: Map<BrokerField, List<Int>>,
) {
    fun value(field: BrokerField, cells: List<String>): String =
        indices[field].orEmpty().firstNotNullOfOrNull { index ->
            cells.getOrNull(index)?.takeUnless { it in emptyValues }
        }.orEmpty()

    companion object {
        private val aliases = BrokerField.entries.associateWith { field -> field.aliases.map(::label) }
        private val dateLabels = aliases.getValue(BrokerField.DATE) + aliases.getValue(BrokerField.DATE_TIME)
        private val kindLabels = aliases.getValue(BrokerField.TYPE) + aliases.getValue(BrokerField.SIDE) +
            aliases.getValue(BrokerField.ACTIVITY)
        private val ibkrSections = setOf("trades", "trnt", "trns", "cashtransactions", "ctrn", "statementoffunds")

        fun read(cells: List<String>, section: String?): BrokerHeader? {
            val names = cells.map { if (it.length <= 64) label(it) else "" }
            if (names.none { it in dateLabels } || names.none { it in kindLabels }) return null
            val byName = names.withIndex().groupBy({ it.value }, { it.index })
            val indices = aliases.mapValues { (_, keys) -> keys.flatMap { key -> byName[key].orEmpty() } }
            val ledger = indices[BrokerField.ACTIVITY].orEmpty().isNotEmpty()
            val ibkr = ledger || section in ibkrSections || names.any { it in ibkrColumns }
            return BrokerHeader(section, ibkr, ledger, cells.size, indices)
        }
    }
}

private val ibkrColumns = setOf("ibcommission", "ibcommissioncurrency", "fxratetobase", "currencyprimary", "clientaccountid")
private val ibkrNames = setOf("ibkr", "interactivebrokers", "interactivebrokersllc", "interactivebrokersltd", "ib")
private val emptyValues = setOf("", "-", "–", "—", "N/A")
private val badStatus = setOf(
    "canceled", "cancelled", "cancel", "reversed", "reversal", "corrected", "correction", "void",
    "pending", "rejected", "отменено", "отменена", "отмена", "сторно", "корректировка", "отклонено", "вобработке",
)
private val badTradeCodes = setOf("ca", "co", "a", "ex", "ep", "ge", "gea", "hfi", "hfr")
private val tradeTypes = setOf("exchtrade", "exchangetrade", "trade", "buy", "sell")
private val buyTypes = setOf("buy", "покупка", "купля", "купить", "покупкацб", "покупкаценнойбумаги")
private val sellTypes = setOf("sell", "продажа", "продать", "продажацб", "продажаценнойбумаги")
private val dividendTypes = setOf(
    "div", "dividend", "dividends", "cashdividend", "cashdividends", "дивиденд", "дивиденды", "выплатадивидендов",
)
private val couponTypes = setOf(
    "intr", "bondinterest", "bondinterestpaidandreceived", "coupon", "coupons", "couponpayment",
    "купон", "купоны", "купонныйдоход", "выплатакупона",
)
private val feeTypes = setOf(
    "fee", "fees", "commission", "commissions", "brokerfee", "brokercommission",
    "otherfee", "otherfees", "advisorfees", "managementfee", "managementfees", "mfee", "ofee",
    "комиссия", "комиссии", "комиссияброкера", "брокерскаякомиссия", "сбор",
)

private class InvalidBrokerRow(val reason: String) : RuntimeException(reason)

private fun invalid(reason: String): Nothing = throw InvalidBrokerRow(reason)

private class BrokerRow(private val header: BrokerHeader, private val cells: List<String>, private val fromWorkbook: Boolean) {
    private operator fun get(field: BrokerField) = header.value(field, cells)

    fun operation(location: String, date1904: Boolean, defaultAccount: String): BrokerEntry {
        val status = label(this[BrokerField.STATUS])
        val type = label(this[BrokerField.TYPE])
        if (status in badStatus || type in badStatus) invalid("Операция отменена, исправлена или не исполнена")
        val kind = kind()
        val brokerName = this[BrokerField.BROKER]
        val ibkr = header.ibkr || label(brokerName) in ibkrNames
        val broker = if (ibkr) "ibkr" else brokerName.lowercase(Locale.ROOT).replace(whitespace, " ")
        val account = this[BrokerField.ACCOUNT].ifEmpty { defaultAccount }.uppercase(Locale.ROOT)
        val (date, time) = readDateTime(date1904)
        val currency = currency(this[BrokerField.CURRENCY], "валюту операции")
        val instrument = instrument(kind, currency)
        val operation = if (kind.isTrade) trade(location, kind, date, time, currency, instrument!!, ibkr)
        else cash(location, kind, date, time, currency, instrument, ibkr)
        val reference = if (kind.isTrade) this[BrokerField.TRADE_ID].ifEmpty { this[BrokerField.ID] }
        else this[BrokerField.CASH_ID].ifEmpty { this[BrokerField.ID] }
        return BrokerEntry(operation, broker, account, reference.takeUnless { it == "0" }.orEmpty())
    }

    private fun kind(): BrokerKind {
        when (label(this[BrokerField.TYPE])) {
            in dividendTypes -> return BrokerKind.DIVIDEND
            in couponTypes -> return BrokerKind.COUPON
            in feeTypes -> return BrokerKind.FEE
        }
        val value = this[BrokerField.ACTIVITY].ifEmpty { this[BrokerField.SIDE] }.ifEmpty { this[BrokerField.TYPE] }
        return when (label(value)) {
            in buyTypes -> BrokerKind.BUY
            in sellTypes -> BrokerKind.SELL
            in dividendTypes -> BrokerKind.DIVIDEND
            in couponTypes -> BrokerKind.COUPON
            in feeTypes -> BrokerKind.FEE
            else -> invalid(if (value.isEmpty()) "Не указан тип операции" else "Тип операции не поддерживается: ${value.take(80)}")
        }
    }

    private fun readDateTime(date1904: Boolean): Pair<LocalDate, LocalTime?> {
        val date = this[BrokerField.DATE]
        val combined = this[BrokerField.DATE_TIME]
        val stated = if (date.isEmpty()) null else readBrokerDate(date, date1904, fromWorkbook)
        val stamped = if (combined.isEmpty()) null else readBrokerDate(combined, date1904, fromWorkbook)
        val day = stamped?.first ?: stated?.first ?: invalid("Укажите дату операции")
        if (stated != null && stated.first != day) invalid("Даты операции в колонках различаются")
        val timeText = this[BrokerField.TIME]
        val explicitTime = if (timeText.isEmpty()) null else readBrokerTime(timeText, fromWorkbook)
        val times = listOfNotNull(explicitTime, stamped?.second, stated?.second).distinct()
        if (times.size > 1) invalid("Время операции в колонках различается")
        return day to times.firstOrNull()
    }

    private fun instrument(kind: BrokerKind, currency: Fx): BrokerInstrument? {
        val fromDetails = securityInDescription.find(this[BrokerField.DESCRIPTION])
        val isin = this[BrokerField.ISIN].ifEmpty { fromDetails?.groupValues?.get(2).orEmpty() }.uppercase(Locale.ROOT)
        if (isin.isNotEmpty() && !validIsin(isin)) invalid("Проверьте код ISIN")
        val reportedSymbol = this[BrokerField.SYMBOL].ifEmpty { fromDetails?.groupValues?.get(1).orEmpty() }
        if (reportedSymbol.isBlank() && isin.isBlank() && !kind.isTrade) return null
        val symbol = reportedSymbol.uppercase(Locale.ROOT).replace(whitespace, " ")
            .takeIf(ticker::matches) ?: isin
        if (symbol.isEmpty()) invalid("Укажите тикер или ISIN")
        val name = this[BrokerField.NAME].ifEmpty { reportedSymbol.ifEmpty { symbol } }
        val market = this[BrokerField.MARKET].lowercase(Locale.ROOT)
        val category = category(this[BrokerField.CATEGORY], kind, market)
        val board = this[BrokerField.BOARD].uppercase(Locale.ROOT)
        val feedText = this[BrokerField.FEED].uppercase(Locale.ROOT)
        val feed = if (feedText.isEmpty()) Feed.MANUAL
        else Feed.entries.firstOrNull { it.name == feedText } ?: invalid("Источник котировок не поддерживается")
        if ((feed != Feed.MANUAL || board.isNotEmpty()) && !boardId.matches(board)) {
            invalid("Укажите четырёхсимвольный код режима торгов или биржи")
        }
        if (market.isNotEmpty() && !marketId.matches(market)) invalid("Проверьте код рынка")
        if (market == "bonds" && category != Category.BOND || market == "shares" && category == Category.BOND) {
            invalid("Тип бумаги не соответствует рынку")
        }
        return BrokerInstrument(symbol, isin, name, currency, category, board, feed, market)
    }

    private fun trade(
        location: String, kind: BrokerKind, date: LocalDate, time: LocalTime?, currency: Fx,
        instrument: BrokerInstrument, ibkr: Boolean,
    ): BrokerOperation {
        if (header.ledger) invalid("Для сделок нужен раздел Trades с ценой исполнения")
        val detail = label(this[BrokerField.DETAIL])
        if (detail.isNotEmpty() && detail !in setOf("execution", "executions")) invalid("Нужна строка исполнения сделки")
        val codes = this[BrokerField.CODES].split(codeSeparator).map(::label)
        if (codes.any { it in badTradeCodes } || this[BrokerField.ORIGINAL_TRADE] !in setOf("", "0")) {
            invalid("Отмена, исправление или специальная сделка не поддерживается")
        }
        if (ibkr) {
            val type = label(this[BrokerField.TYPE])
            if (type.isNotEmpty() && type !in tradeTypes) invalid("Специальная сделка IBKR не поддерживается")
            if (instrument.category == Category.BOND) invalid("Для облигаций IBKR требуется цена в валюте за бумагу")
        }
        val multiplier = decimal(BrokerField.MULTIPLIER, "множитель")
        if (multiplier != null && multiplier.compareTo(BigDecimal.ONE) != 0) invalid("Множитель сделки не равен 1")
        val quantity = decimal(BrokerField.QUANTITY, "количество") ?: invalid("Укажите количество бумаг")
        if (quantity.signum() == 0 || kind == BrokerKind.BUY && quantity.signum() < 0) invalid("Некорректное количество бумаг")
        val price = decimal(BrokerField.PRICE, "цену", maxPrecision = 32, maxScale = 24)
            ?: invalid("Укажите цену за бумагу")
        if (price.signum() <= 0) invalid("Цена за бумагу должна быть положительной")
        val commission = decimal(BrokerField.FEE, "комиссию") ?: BigDecimal.ZERO
        val feeCurrency = this[BrokerField.FEE_CURRENCY]
        if (commission.signum() != 0 && feeCurrency.isNotEmpty() && currency(feeCurrency, "валюту комиссии") != currency) {
            invalid("Валюта комиссии отличается от валюты сделки")
        }
        val taxes = decimal(BrokerField.TAXES, "налоги") ?: BigDecimal.ZERO
        if (ibkr && (commission.signum() > 0 || taxes.signum() > 0)) invalid("Возврат комиссии или налога не поддерживается")
        if (!ibkr && taxes.signum() != 0) invalid("Налог по сделке указан отдельно от комиссии")
        val fee = commission.abs().add(taxes.abs()).stripTrailingZeros()
        checkDecimal(fee, "комиссию", 20, 12)
        return BrokerOperation("", location, kind, date, currency, instrument, quantity.abs(), price, fee, null, time)
    }

    private fun cash(
        location: String, kind: BrokerKind, date: LocalDate, time: LocalTime?, currency: Fx,
        instrument: BrokerInstrument?, ibkr: Boolean,
    ): BrokerOperation {
        val codes = this[BrokerField.CODES].split(codeSeparator).map(::label)
        if (codes.any { it in badStatus || it in setOf("ca", "co") }) invalid("Отмена или исправление выплаты не поддерживается")
        val side = label(this[BrokerField.SIDE])
        if (kind == BrokerKind.FEE && side in setOf("credit", "зачисление") ||
            kind != BrokerKind.FEE && side in setOf("debit", "списание")) {
            invalid("Направление выплаты или комиссии не соответствует типу операции")
        }
        if (kind == BrokerKind.FEE && ibkr && this[BrokerField.TRADE_ID] !in setOf("", "0")) {
            invalid("Комиссия, связанная со сделкой, учитывается в строке исполнения")
        }
        val amount = decimal(BrokerField.AMOUNT, "сумму", maxPrecision = 32, maxScale = 24)
        val debit = decimal(BrokerField.DEBIT, "дебет", maxPrecision = 32, maxScale = 24)
        val credit = decimal(BrokerField.CREDIT, "кредит", maxPrecision = 32, maxScale = 24)
        if (credit != null && credit.signum() < 0 || ibkr && debit != null && debit.signum() > 0) {
            invalid("Некорректный знак дебета или кредита")
        }
        if ((debit?.signum() ?: 0) != 0 && (credit?.signum() ?: 0) != 0) {
            invalid("Одновременно указаны дебет и кредит")
        }
        val signed = if (debit != null || credit != null) {
            (credit ?: BigDecimal.ZERO).subtract(debit?.abs() ?: BigDecimal.ZERO)
        } else null
        if (amount != null && signed != null && amount.compareTo(signed) != 0) {
            invalid("Сумма не соответствует дебету и кредиту")
        }
        val fee = if (kind == BrokerKind.FEE && amount == null && signed == null && !ibkr) {
            decimal(BrokerField.FEE, "комиссию")
        } else null
        val value = amount ?: signed ?: fee ?: invalid("Укажите сумму операции")
        if (value.signum() == 0 || kind != BrokerKind.FEE && value.signum() < 0 ||
            kind == BrokerKind.FEE && (ibkr || signed != null) && value.signum() > 0
        ) {
            invalid("Нулевая сумма или возврат выплаты либо комиссии")
        }
        return BrokerOperation("", location, kind, date, currency, instrument, null, null, BigDecimal.ZERO,
            value.abs().stripTrailingZeros(), time)
    }

    private fun decimal(field: BrokerField, description: String, maxPrecision: Int = 20, maxScale: Int = 12): BigDecimal? {
        val value = this[field]
        if (value.isEmpty()) return null
        val grouping = ambiguousGrouping.matchEntire(value)
        if (grouping != null && !(grouping.groupValues[1] == "." && (fromWorkbook || header.ibkr))) {
            invalid("Неоднозначное число в поле «$description». Укажите значение без разделителя тысяч")
        }
        val parsed = readBrokerDecimal(value) ?: invalid("Проверьте $description")
        checkDecimal(parsed, description, maxPrecision, maxScale)
        return parsed
    }
}

private data class BrokerEntry(val operation: BrokerOperation, val broker: String, val account: String, val reference: String) {
    val fingerprint get() = operation.run {
        fingerprint("broker-operation-v1", broker, account, kind.name, date.toString(), time?.toString().orEmpty(),
            currency.name, instrument?.isin.orEmpty(), instrument?.symbol.orEmpty(),
            instrument?.board.orEmpty(), instrument?.category?.name.orEmpty(),
            quantity.canonical(), unitPrice.canonical(), fee.canonical(), amount.canonical())
    }
}

private fun fingerprint(vararg fields: String): String = UUID.nameUUIDFromBytes(buildString {
    fields.forEach { append(it.length).append(':').append(it) }
}.encodeToByteArray()).toString()

private fun BigDecimal?.canonical(): String = this?.stripTrailingZeros()?.toPlainString().orEmpty()

private val whitespace = Regex("[\\s\\u00a0\\u202f]+")
private val labelSeparators = Regex("[^\\p{L}\\p{N}]")
private val codeSeparator = Regex("[;,\\s]+")
private val ticker = Regex("[\\p{L}0-9][\\p{L}0-9._/^=+ -]{0,31}")
private val boardId = Regex("[A-Z0-9]{4}")
private val marketId = Regex("[a-z0-9_]{1,32}")
private val securityInDescription = Regex("^([A-Za-z0-9.\\-]{1,32})\\s*\\(([A-Za-z]{2}[A-Za-z0-9]{9}[0-9])\\)")

private fun label(value: String): String = value.lowercase(Locale.ROOT).replace('ё', 'е').replace(labelSeparators, "")

private fun category(value: String, kind: BrokerKind, market: String): Category = when (label(value)) {
    "" -> if (kind == BrokerKind.COUPON || market == "bonds") Category.BOND else Category.STOCK
    "stk", "stock", "stocks", "equity", "equities", "акция", "акции" -> Category.STOCK
    "bond", "bonds", "fixedincome", "облигация", "облигации" -> Category.BOND
    "fund", "funds", "etf", "mutualfund", "фонд", "фонды", "пиф", "бпиф" -> Category.FUND
    "security", "прочиебумаги", "ценнаябумага" -> Category.SECURITY
    else -> invalid("Тип инструмента не поддерживается: ${value.take(80)}")
}

private fun currency(value: String, field: String): Fx {
    val code = when (label(value)) {
        "руб", "рубль", "рубли" -> "RUB"
        else -> value
    }
    val minorUnit = code == "GBp" || code.uppercase(Locale.ROOT) in setOf("GBX", "ZAC", "ILA")
    if (minorUnit) invalid("Для котировки в дробных единицах требуется цена в основной валюте")
    return (if (code == "₽") Fx.RUB else Fx.parse(code.uppercase(Locale.ROOT)))
        ?: invalid("Проверьте $field")
}

private val numeric = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)(?:[Ee][+-]?[0-9]{1,3})?")
private val groupedDigits = Regex("[0-9]{1,3}(?: [0-9]{3})+")
private val ambiguousGrouping = Regex("[+−(\\-]?[1-9][0-9]{0,2}([.,])[0-9]{3}\\)?")

private fun readBrokerDecimal(value: String): BigDecimal? {
    if (value.length > 80) return null
    val raw = value.replace(whitespace, " ").replace('−', '-')
    val signed = if (raw.startsWith('(') && raw.endsWith(')')) "-${raw.substring(1, raw.lastIndex)}" else raw
    if (numeric.matches(signed)) return signed.toBigDecimalOrNull()?.stripTrailingZeros()
    val decimal = signed.lastIndexOfAny(charArrayOf('.', ','))
    val integer = if (decimal < 0) signed else signed.substring(0, decimal)
    val fraction = if (decimal < 0) "" else signed.substring(decimal + 1)
    if (decimal >= 0 && (fraction.isEmpty() || fraction.any { it !in '0'..'9' })) return null
    val sign = integer.take(1).takeIf { it == "-" || it == "+" }.orEmpty()
    val digits = integer.removePrefix(sign)
    val separator = if ('.' in digits) '.' else if (',' in digits) ',' else ' '
    if (decimal >= 0 && separator == signed[decimal]) return null
    val grouping = digits.replace(separator, ' ')
    if (!grouping.all { it in '0'..'9' } && !groupedDigits.matches(grouping)) return null
    if (separator != ' ' && ' ' in digits) return null
    val normalized = sign + grouping.replace(" ", "") + if (decimal < 0) "" else ".$fraction"
    return if (numeric.matches(normalized)) normalized.toBigDecimalOrNull()?.stripTrailingZeros() else null
}

private fun checkDecimal(value: BigDecimal, field: String, maxPrecision: Int, maxScale: Int) {
    val minScale = if (maxPrecision == 20) -10 else -16
    if (value.precision() > maxPrecision || value.scale() !in minScale..maxScale) invalid("Слишком большая точность: $field")
}

private val datePart = Regex("""(\d{4}-\d{2}-\d{2}|\d{2}\.\d{2}\.\d{4}|\d{8})(?:[Tt ;,]?([0-9:.]+))?""")
private val dottedDate = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
private val compactTime = DateTimeFormatter.ofPattern("HHmmss").withResolverStyle(ResolverStyle.STRICT)
private val standardEpoch = LocalDate.of(1899, 12, 31)
private val macEpoch = LocalDate.of(1904, 1, 1)
private const val nanosPerDay = 86_400_000_000_000L

private fun readBrokerDate(value: String, date1904: Boolean, fromWorkbook: Boolean): Pair<LocalDate, LocalTime?> {
    datePart.matchEntire(value)?.let { match ->
        val text = match.groupValues[1]
        val formatter = when {
            '.' in text -> dottedDate
            '-' in text -> DateTimeFormatter.ISO_LOCAL_DATE
            else -> DateTimeFormatter.BASIC_ISO_DATE
        }
        val date = runCatching { LocalDate.parse(text, formatter) }.getOrNull() ?: invalid("Проверьте дату операции")
        if (date.year < 1900) invalid("Проверьте дату операции")
        return date to match.groupValues[2].takeIf { it.isNotEmpty() }?.let { readBrokerTime(it, false) }
    }
    if (!fromWorkbook) invalid("Проверьте дату операции")
    val serial = readBrokerDecimal(value)
    if (serial == null || serial.signum() < 0 || serial >= BigDecimal("2957004")) invalid("Проверьте дату операции")
    val days = serial.toLong()
    if (!date1904 && days in setOf(0L, 60L)) invalid("Проверьте серийную дату Excel")
    val time = serial.subtract(BigDecimal.valueOf(days)).multiply(BigDecimal.valueOf(nanosPerDay))
        .setScale(0, RoundingMode.DOWN).toLong()
    val date = if (date1904) macEpoch.plusDays(days) else standardEpoch.plusDays(if (days < 60) days else days - 1)
    if (date.year > 9999) invalid("Проверьте дату операции")
    return date to time.takeIf { it != 0L }?.let(LocalTime::ofNanoOfDay)
}

private fun readBrokerTime(value: String, fromWorkbook: Boolean): LocalTime {
    if (fromWorkbook && ('.' in value || ',' in value || value == "0" || 'E' in value.uppercase(Locale.ROOT))) {
        val fraction = readBrokerDecimal(value)
        if (fraction != null && fraction.signum() >= 0 && fraction < BigDecimal.ONE) {
            val nanos = fraction.multiply(BigDecimal.valueOf(nanosPerDay)).setScale(0, RoundingMode.DOWN).toLong()
            return LocalTime.ofNanoOfDay(nanos)
        }
    }
    val parsed = runCatching {
        if (':' in value) LocalTime.parse(value) else LocalTime.parse(value.padStart(6, '0'), compactTime)
    }.getOrNull()
    return parsed ?: invalid("Проверьте время операции")
}
