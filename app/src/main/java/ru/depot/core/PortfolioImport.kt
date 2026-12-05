package ru.depot.core

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.math.BigDecimal
import java.nio.charset.CharacterCodingException
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.UUID

data class ImportPosition(val listing: Listing, val quantity: BigDecimal, val unitCost: Money?, val fee: BigDecimal)

class PortfolioImport private constructor(
    val purchaseDate: LocalDate,
    val quantityAsOf: LocalDate?,
    val positions: List<ImportPosition>,
    private val fingerprint: UUID,
) {
    fun lotsFor(portfolioId: String): List<Lot> = positions.mapIndexed { index, row ->
        val id = UUID.nameUUIDFromBytes("depot-portfolio:$fingerprint:$index:$portfolioId".encodeToByteArray())
        Lot(id.toString(), portfolioId, row.listing, row.quantity, row.unitCost, row.fee, purchaseDate, null,
            quantityAsOf = quantityAsOf)
    }

    companion object {
        const val maxBytes = 1024 * 1024
        private const val maxPositions = 1000
        private val headerFields = setOf("format", "version", "purchaseDate", "quantityAsOf", "currency", "positions")
        private val rowFields = setOf("symbol", "name", "isin", "quantity", "currency", "unitCost", "fee", "category", "feed", "board", "market")
        private val tickerPattern = Regex("[A-Z0-9][A-Z0-9._/^=+\\-]{0,31}")
        private val decimalPattern = Regex("[0-9]{1,16}(\\.[0-9]{1,8})?")
        private val datePattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        private val codePattern = Regex("[A-Z0-9]{4}")
        private val marketPattern = Regex("[a-z0-9_]{1,32}")

        fun read(bytes: ByteArray): PortfolioImport {
            require(bytes.size <= maxBytes) { "Файл покупок превышает 1 МБ" }
            val text = try {
                bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
            } catch (_: CharacterCodingException) {
                throw IllegalArgumentException("Сохраните файл в кодировке UTF-8")
            }
            val (header, entries) = readFile(text)
            require(header.string("format") == "depot-portfolio") { "Ожидается файл покупок Depot (depot-portfolio)" }
            require(header.string("version") == "1") { "Версия файла покупок не поддерживается" }
            val purchase = header.date("purchaseDate", required = true)!!
            val snapshot = header.date("quantityAsOf")
            if (snapshot != null && snapshot < purchase) header.fail("quantityAsOf", "дата раньше покупки")
            val currency = header.currency(required = true)!!
            if (entries.isEmpty()) header.fail("positions", "укажите от 1 до $maxPositions позиций")
            val rows = entries.map { readPosition(it, currency) }
            val canonical = buildString {
                append(purchase).append('/').append(snapshot).append('/')
                for (row in rows) {
                    val listing = row.listing
                    val values = listOf(listing.symbol, listing.name, listing.isin, listing.currency.name, listing.category.name,
                        listing.feed.name, listing.board, listing.market, row.quantity.toPlainString(),
                        row.unitCost?.amount?.toPlainString().orEmpty(), row.fee.toPlainString())
                    values.forEach { append(it.length).append(':').append(it) }
                }
            }
            return PortfolioImport(purchase, snapshot, rows, UUID.nameUUIDFromBytes(canonical.encodeToByteArray()))
        }

        private fun readFile(text: String): Pair<Fields, List<Fields>> {
            val header = Fields("Файл")
            val rows = mutableListOf<Fields>()
            try {
                JsonReader(text.reader()).use { source ->
                    source.strictness = Strictness.STRICT
                    readFields(source, header, headerFields) { field ->
                        when (field) {
                            "positions" -> {
                                if (source.peek() != JsonToken.BEGIN_ARRAY) header.fail(field, "ожидается список позиций")
                                source.beginArray()
                                while (source.hasNext()) {
                                    if (rows.size == maxPositions) header.fail(field, "максимум $maxPositions позиций")
                                    val row = Fields("Позиция ${rows.size + 1}")
                                    readFields(source, row, rowFields) { row.readString(source, it) }
                                    rows.add(row)
                                }
                                source.endArray()
                                ""
                            }
                            "version" -> {
                                if (source.peek() != JsonToken.NUMBER) header.fail(field, "ожидается целое число")
                                source.nextString()
                            }
                            else -> header.readString(source, field)
                        }
                    }
                    if (source.peek() != JsonToken.END_DOCUMENT) header.fail("JSON", "лишние данные после объекта")
                }
            } catch (_: IOException) {
                header.fail("JSON", "проверьте структуру файла")
            }
            return header to rows
        }

        private fun readFields(source: JsonReader, fields: Fields, known: Set<String>, readValue: (String) -> String) {
            if (source.peek() != JsonToken.BEGIN_OBJECT) fields.fail("JSON", "ожидается объект")
            source.beginObject()
            while (source.hasNext()) {
                val name = source.nextName()
                if (name !in known) fields.fail("JSON", "обнаружено неизвестное поле")
                if (name in fields.values) fields.fail(name, "поле указано дважды")
                fields.values[name] = readValue(name)
            }
            source.endObject()
        }

        private fun readPosition(row: Fields, defaultCurrency: Fx): ImportPosition {
            val symbol = row.string("symbol", required = true)!!.uppercase(Locale.ROOT)
            if (!tickerPattern.matches(symbol)) row.fail("symbol", "проверьте тикер")
            val name = row.string("name") ?: symbol
            if (name.length > 160) row.fail("name", "максимум 160 символов")
            val isin = row.string("isin")?.uppercase(Locale.ROOT).orEmpty()
            if (isin.isNotEmpty() && !validIsin(isin)) row.fail("isin", "проверьте код ISIN")
            val currency = row.currency() ?: defaultCurrency
            val feed = row.string("feed")?.let { value ->
                Feed.entries.firstOrNull { it.name == value } ?: row.fail("feed", "ожидается MANUAL, MOEX, TWELVE или TIINGO")
            } ?: Feed.MANUAL
            val board = row.string("board", required = feed != Feed.MANUAL)?.uppercase(Locale.ROOT).orEmpty()
            if (board.isNotEmpty() && (feed == Feed.MANUAL || !codePattern.matches(board))) {
                row.fail("board", "ожидается код биржи или режима торгов из четырёх символов")
            }
            val market = row.string("market").orEmpty()
            if (market.isNotEmpty() && (feed != Feed.MOEX || !marketPattern.matches(market))) {
                row.fail("market", "ожидается код рынка Мосбиржи")
            }
            val category = row.string("category")?.let { category ->
                Category.entries.firstOrNull { it.isSecurity && it.name == category }
                    ?: row.fail("category", "ожидается STOCK, BOND, FUND или SECURITY")
            } ?: if (market == "bonds") Category.BOND else Category.STOCK
            if (market == "bonds" && category != Category.BOND || market == "shares" && category == Category.BOND) {
                row.fail("category", "тип бумаги не соответствует рынку Мосбиржи")
            }
            val quantity = row.decimal("quantity", required = true)!!
            if (quantity.signum() <= 0 || quantity.precision() > 20) row.fail("quantity", "положительное число до 20 цифр")
            val cost = row.decimal("unitCost")?.let { Money(it, currency) }
            val fee = row.decimal("fee") ?: BigDecimal.ZERO
            if (fee.precision() > 20) row.fail("fee", "допустимо до 20 цифр")
            return ImportPosition(Listing(symbol, name, isin, currency, feed, board, category, market), quantity, cost, fee)
        }

        private class Fields(private val label: String) {
            val values = mutableMapOf<String, String>()

            fun fail(key: String, reason: String): Nothing = throw IllegalArgumentException("$label · $key: $reason")

            fun readString(source: JsonReader, key: String): String {
                if (source.peek() != JsonToken.STRING) fail(key, "ожидается строка")
                return source.nextString()
            }

            fun string(key: String, required: Boolean = false): String? {
                val value = values[key] ?: if (required) fail(key, "обязательное поле") else return null
                return value.trim().takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
                    ?: fail(key, "ожидается непустая строка")
            }

            fun currency(required: Boolean = false): Fx? = string("currency", required)?.let { code ->
                Fx.entries.firstOrNull { it.name == code } ?: fail("currency", "валюта не поддерживается")
            }

            fun decimal(key: String, required: Boolean = false): BigDecimal? = string(key, required)?.let {
                if (!decimalPattern.matches(it)) fail(key, "укажите число строкой, с точкой для дробной части")
                BigDecimal(it.toBigDecimal().stripTrailingZeros().toPlainString())
            }

            fun date(key: String, required: Boolean = false): LocalDate? = string(key, required)?.let {
                if (!datePattern.matches(it)) fail(key, "ожидается дата ГГГГ-ММ-ДД")
                try {
                    LocalDate.parse(it)
                } catch (_: DateTimeParseException) {
                    fail(key, "проверьте дату")
                }
            }
        }
    }
}
