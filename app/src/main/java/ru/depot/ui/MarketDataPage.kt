package ru.depot.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import ru.depot.core.*
import ru.depot.data.DepotData
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun MarketDataLink(data: DepotData, model: DepotViewModel, portfolioId: String? = null) {
    val rows = remember(data.book, data.market, portfolioId) { quoteReport(data.book, data.market, portfolioId) }
    val checked = rows.count { it.status != QuoteStatus.MANUAL && it.check != null }
    val received = rows.count { it.status == QuoteStatus.RECEIVED }
    val caption = when {
        model.refreshing -> "Обновляем данные…"
        checked > 0 -> "Получено $received из $checked котировок"
        data.market.lastCheck != null -> "Посмотреть источники и даты"
        else -> "Последняя проверка ещё не сохранена"
    }
    AssetRow("Котировки и курсы", caption, "", null, IconId.DATE) { model.go(Page.MARKET_DATA, portfolioId) }
}

@Composable
internal fun MarketDataPage(data: DepotData, model: DepotViewModel, portfolioId: String?) {
    val rows = remember(data.book, data.market, portfolioId) { quoteReport(data.book, data.market, portfolioId) }
    var filter by rememberSaveable { mutableStateOf(QuoteFilter.ALL) }
    val check = data.market.lastCheck
    val showing = rows.filter { filter.includes(it.status) }
    val portfolio = data.book.activePortfolios.firstOrNull { it.id == portfolioId }
    Panel(Modifier.fillMaxWidth()) {
        Copy(portfolio?.name ?: "Все портфели", 22, bold = true)
        val time = data.market.refreshedAt.takeIf { check != null && it > 0 }?.let { Instant.ofEpochMilli(it).displayTime() }
        Copy(time?.let { "Последняя проверка $it" } ?: "Запустите обновление, чтобы увидеть результат проверки.", 13, Muted)
        KeyValue("Котировки получены", rows.count { it.status == QuoteStatus.RECEIVED }.toString(), Moss)
        KeyValue("Без обновления", rows.count { QuoteFilter.MISSED.includes(it.status) }.toString())
        KeyValue("Без автообновления", rows.count { it.status == QuoteStatus.MANUAL }.toString())
        Press(if (model.refreshing) "Обновляем…" else "Обновить котировки и курсы",
            Modifier.fillMaxWidth(), IconId.REFRESH, enabled = !model.refreshing, onClick = model::refresh)
    }

    Panel(Modifier.fillMaxWidth()) {
        Copy("Курсы валют", 16, bold = true)
        val rateCaption = data.market.rates.day?.label()?.let { "Банк России · $it" } ?: "Банк России · данных пока нет"
        KeyValue(rateCaption, when (check?.rates) {
            QuoteCheck.RECEIVED -> "Получены"
            QuoteCheck.OLDER -> "Сохранённые курсы"
            QuoteCheck.UNAVAILABLE -> if (data.market.rates.day == null) "Недоступны" else "Сохранённые курсы"
            null -> "Без проверки"
        })
    }

    if (rows.isEmpty()) {
        Copy("В открытых портфелях нет бумаг.", 14, Muted)
        return
    }
    Choice("Показать бумаги", filter, QuoteFilter.entries, QuoteFilter::title) { filter = it }
    if (showing.isEmpty()) Copy("Нет бумаг с таким статусом.", 14, Muted)
    for (row in showing) {
        val listing = row.listing
        val price = row.quote?.money ?: row.manualPrice.takeIf { row.status == QuoteStatus.MANUAL }
        val value = price?.let { "${decimal(it.amount, 6)} ${it.currency.sign}" }.orEmpty()
        val caption = buildList {
            listing.name.takeUnless { it.equals(listing.symbol, true) }?.let(::add)
            val quote = row.quote
            if (quote != null) {
                add(quote.originAndDate())
            } else {
                if (row.status != QuoteStatus.MANUAL) add(sourcesFor(listing, data))
                when {
                    row.usesManualPrices -> add("Ручная оценка")
                    row.usesPurchasePrices -> add("Оценка по цене покупки")
                    row.status == QuoteStatus.MANUAL -> add("Цена не указана")
                }
            }
        }.joinToString("\n")
        val status = when (row.status) {
            QuoteStatus.RECEIVED -> "Получена"
            QuoteStatus.CACHED -> if (row.check == QuoteCheck.OLDER) "Ответ старее сохранённой цены" else "Сохранённая"
            QuoteStatus.MISSING -> "Без котировки"
            QuoteStatus.PENDING -> "Не проверялась"
            QuoteStatus.MANUAL -> "Без автообновления"
        }
        // Keep long status messages in the full-width column on compact screens.
        AssetRow(listing.symbol, "$status\n$caption", value, null, listing.category.icon(),
            tint = when (row.status) {
                QuoteStatus.RECEIVED -> Moss
                QuoteStatus.MISSING -> Rust
                else -> Muted
            }) {
            model.go(Page.HOLDING, row.lotId, row.portfolioId)
        }
    }
}

private enum class QuoteFilter(val title: String) {
    ALL("Все"), RECEIVED("Полученные"), MISSED("Без обновления"), MANUAL("Без автообновления");

    fun includes(status: QuoteStatus) = when (this) {
        ALL -> true
        RECEIVED -> status == QuoteStatus.RECEIVED
        MISSED -> status in setOf(QuoteStatus.CACHED, QuoteStatus.MISSING, QuoteStatus.PENDING)
        MANUAL -> status == QuoteStatus.MANUAL
    }
}

private fun sourcesFor(listing: Listing, data: DepotData): String {
    if (listing.canLookUpMoex) {
        return if (listing.category == Category.BOND) "Мосбиржа ISS" else "АЛОР / Мосбиржа ISS"
    }
    val tiingo = listing.canUseTiingo && data.settings.tiingoKey.isNotBlank()
    val twelve = listing.feed == Feed.TWELVE && data.settings.marketKey.isNotBlank()
    return when {
        tiingo && twelve -> "Tiingo / Twelve Data"
        tiingo -> "Tiingo"
        twelve -> "Twelve Data"
        else -> "Подключите источник в настройках"
    }
}

internal fun Quote.originAndDate(): String {
    val origin = when (source) {
        QuoteSource.ALOR -> "АЛОР"
        QuoteSource.MOEX_ISS -> "Мосбиржа ISS"
        QuoteSource.TIINGO -> "Tiingo"
        QuoteSource.TWELVE_DATA -> "Twelve Data"
        null -> "Источник не сохранён"
    }
    val date = quotedAt?.displayTime() ?: day.label()
    val kind = if (isPreviousClose) "Закрытие" else "Котировка"
    return "$origin · $kind $date"
}

private val quoteTimeFormat = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Russian)

private fun Instant.displayTime(): String = atZone(ZoneId.systemDefault()).format(quoteTimeFormat)
