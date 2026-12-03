package ru.depot.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import ru.depot.core.*
import ru.depot.data.newId
import java.time.LocalDate
import java.util.Locale

@Composable
internal fun CryptoForm(item: Property?, defaultFx: Fx, model: DepotViewModel) {
    val existing = item?.crypto
    val recordId = rememberSaveable { item?.id ?: newId() }
    var name by rememberSaveable { mutableStateOf(item?.name.orEmpty()) }
    var symbol by rememberSaveable { mutableStateOf(existing?.symbol.orEmpty()) }
    var quantity by rememberSaveable { mutableStateOf(existing?.quantity.input()) }
    var unitPrice by rememberSaveable { mutableStateOf(existing?.unitPrice?.amount.input()) }
    var fx by rememberSaveable { mutableStateOf(existing?.unitPrice?.currency ?: defaultFx) }
    var storage by rememberSaveable { mutableStateOf(existing?.storage.orEmpty()) }
    var pricedOn by rememberSaveable {
        mutableStateOf(if (item == null) LocalDate.now().toString() else existing?.pricedOn?.toString().orEmpty())
    }
    var acquired by rememberSaveable { mutableStateOf(item?.acquired?.toString().orEmpty()) }
    var note by rememberSaveable { mutableStateOf(item?.note.orEmpty()) }
    var debt by rememberSaveable { mutableStateOf(item?.debt?.amount.input()) }
    var debtFx by rememberSaveable { mutableStateOf(item?.debt?.currency ?: fx) }
    var error by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }

    fun holding() = CryptoHolding(symbol.trim().uppercase(Locale.ROOT),
        quantity.number("Количество монет", 18), Money(unitPrice.number("Цена одной монеты", 18), fx),
        pricedOn.takeIf(String::isNotBlank)?.let(LocalDate::parse), storage.trim())
    val estimate = remember(symbol, quantity, unitPrice, fx, pricedOn, storage) {
        runCatching { holding().value }.getOrNull()
    }

    Panel(Modifier.fillMaxWidth()) {
        Field("Тикер", symbol, { symbol = it }, "BTC, ETH", limit = 16)
        Field("Название", name, { name = it }, "По умолчанию тикер", limit = 100)
        NumberField("Количество монет", quantity, { quantity = it })
        Field("Место хранения", storage, { storage = it }, "Например, холодный кошелёк", limit = 100)
    }
    Panel(Modifier.fillMaxWidth()) {
        MoneyField("Цена одной монеты", unitPrice, { unitPrice = it }, fx, "Валюта цены") { currency ->
            if (debt.isBlank()) debtFx = currency
            fx = currency
        }
        DayField("Дата оценки", pricedOn, optional = true) { pricedOn = it }
        estimate?.let { Copy("Стоимость позиции · ${amount(it.amount, it.currency)}", 16, bold = true) }
        DayField("Дата приобретения", acquired, optional = true) { acquired = it }
        Field("Заметка", note, { note = it }, "Необязательно", limit = 1000, singleLine = false)
    }
    DebtPanel(debt, { debt = it }, debtFx) { debtFx = it }
    ErrorLine(error)
    Press("Сохранить криптоактив", Modifier.fillMaxWidth(), IconId.CHECK, enabled = !model.working) {
        try {
            val crypto = holding()
            model.property(Property(recordId, name.trim().ifBlank { crypto.symbol }, Category.CRYPTO, crypto.value,
                debt.debt(debtFx), acquired.takeIf(String::isNotBlank)?.let(LocalDate::parse), note.trim(), crypto = crypto))
            error = ""
        } catch (failure: IllegalArgumentException) {
            error = failure.message?.takeUnless { it == "Failed requirement." } ?: "Проверьте количество и стоимость"
        }
    }
    if (item != null) {
        Press("Удалить криптоактив", Modifier.fillMaxWidth(), danger = true, enabled = !model.working) { confirm = true }
        if (confirm) Confirm("Удалить криптоактив?", item.name, { confirm = false }, "Удалить") {
            confirm = false
            model.deleteProperty(item.id)
        }
    }
}
