package ru.depot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.depot.core.*
import ru.depot.data.DepotData
import ru.depot.data.newId
import java.time.LocalDate

@Composable
internal fun AccountDetailsPage(data: DepotData, id: String?, model: DepotViewModel) {
    val ledger = id?.let(data.book::accountLedger)
    if (ledger == null) {
        Copy("Счёт недоступен", 20, bold = true)
        return
    }
    val account = ledger.account
    val balance = ledger.balance
    val fx = balance.currency
    val today = LocalDate.now()
    val preferred = data.settings.currency
    val current = ledger.currentAccount
    val terms = account.loanTerms
    var limit by rememberSaveable { mutableIntStateOf(30) }
    Panel(Modifier.fillMaxWidth()) {
        Tag(account.type.title)
        Copy(account.name, 28, bold = true)
        Copy(if (account.type.isLoan) "Основной долг" else "Текущий остаток", 13, Muted)
        Copy(amount(balance.amount, fx), 32, bold = true, mono = true)
        if (preferred != fx) data.market.rates.convert(balance, preferred)?.let {
            Copy("≈ ${amount(it, preferred)}", 13, Muted)
        }
        if (terms != null) {
            val interest = ledger.accruedOn(today)
            account.annualRate?.let { KeyValue("Годовая ставка", "${decimal(it, 8)}%") }
            if (interest.signum() > 0) {
                KeyValue("Начисленные проценты", amount(interest, fx))
                KeyValue("Долг с процентами", amount(balance.amount + interest, fx))
            }
            ledger.nextPayment(today)?.let { KeyValue("Платёж по графику", it.label()) }
        }
        current.depositForecast(today)?.let { KeyValue("Проценты за ближайший месяц", amount(it.monthlyInterest, fx)) }
        current.contractInterest()?.let { KeyValue("Проценты за весь срок", amount(it, fx)) }
    }

    fun openOperation(kind: AccountOperationKind) = model.go(Page.ACCOUNT_OPERATION, account.id, portfolio = kind.name)
    if (account.type.isLoan) {
        Press(account.type.paymentAction(), Modifier.fillMaxWidth(), IconId.PLUS) {
            if (terms == null) model.go(Page.ACCOUNT_FORM, account.id) else openOperation(AccountOperationKind.PAYMENT)
        }
        if (terms == null) Copy("Укажите условия, чтобы Depot рассчитывал погашение.", 13, Muted)
        Press(account.type.issueAction(), Modifier.fillMaxWidth(), IconId.PLUS, secondary = true) {
            openOperation(AccountOperationKind.ISSUE)
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Press("Пополнить", Modifier.weight(1f), IconId.PLUS) { openOperation(AccountOperationKind.TOP_UP) }
            Press("Снять", Modifier.weight(1f), IconId.UPLOAD, secondary = true) { openOperation(AccountOperationKind.WITHDRAWAL) }
        }
        Press("Зачислить проценты", Modifier.fillMaxWidth(), secondary = true) { openOperation(AccountOperationKind.INTEREST) }
    }
    Press("Редактировать счёт", Modifier.fillMaxWidth(), IconId.EDIT, secondary = true) { model.go(Page.ACCOUNT_FORM, account.id) }

    Copy("История операций", 22, bold = true)
    for (row in ledger.rows.asReversed().take(limit)) {
        val operation = row.operation
        val rowCurrency = operation.money.currency
        val details = if (row.applied) buildString {
            append(operation.date.label()).append("\nОстаток · ").append(amount(row.balance.amount, fx))
            if (operation.kind == AccountOperationKind.PAYMENT) {
                append("\nВ основной долг · ").append(amount(row.principalPaid, fx))
                append("\nВ проценты · ").append(amount(row.interestPaid, fx))
            }
        } else "${operation.date.label()}\n${row.error}"
        AssetRow(
            account.type.operationTitle(operation.kind), details,
            when {
                !row.applied -> amount(operation.money.amount, rowCurrency)
                operation.kind == AccountOperationKind.PAYMENT -> amount(operation.money.amount, fx)
                else -> signed(row.change, fx)
            },
            if (row.applied) null else "Требуется проверка",
            if (row.applied) IconId.DOCUMENT else IconId.ALERT,
            if (row.applied) Moss else Rust,
            detailColor = Rust,
        ) {
            model.go(Page.ACCOUNT_OPERATION, id = account.id, security = operation.id)
        }
    }
    if (ledger.rows.size > limit) {
        Press("Показать ещё", Modifier.fillMaxWidth(), secondary = true) { limit += 30 }
    } else {
        Panel(Modifier.fillMaxWidth()) {
            KeyValue(if (account.balanceSince == null) "Перенесённый остаток" else "Начальный остаток",
                amount(account.balance.amount, fx))
            account.balanceSince?.let { Copy(it.label(), 12, Muted) }
        }
    }
}

@Composable
internal fun AccountOperationPage(book: Book, route: Route, model: DepotViewModel) {
    val ledger = route.id?.let(book::accountLedger)
    val savedRow = route.security?.let { id -> ledger?.rows?.firstOrNull { it.operation.id == id } }
    val saved = savedRow?.operation
    if (ledger == null || (route.security != null && saved == null)) {
        Copy("Операция недоступна", 20, bold = true)
        return
    }
    val account = ledger.account
    val fx = account.balance.currency
    val entryCurrency = saved?.money?.currency ?: fx
    val id = rememberSaveable { saved?.id ?: newId() }
    val kind = saved?.kind ?: AccountOperationKind.entries.firstOrNull { it.name == route.portfolio }
        ?: account.type.operationKinds().first()
    val correction = kind == AccountOperationKind.CORRECTION
    val originalDevice = rememberSaveable { saved?.stamp?.device.orEmpty() }
    val originalCounter = rememberSaveable { saved?.stamp?.counter ?: 0L }
    val originalStamp = saved?.let { Stamp(originalCounter, originalDevice) }
    val writtenAmount = if (correction && savedRow?.applied == true) savedRow.balance.amount else saved?.money?.amount
    var entered by rememberSaveable { mutableStateOf(writtenAmount.input()) }
    var date by rememberSaveable { mutableStateOf((saved?.date ?: LocalDate.now()).toString()) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val form = remember(entered, date, fx, kind, id, book) {
        if (entered.isBlank()) null else runCatching {
            require(saved == null || saved.money.currency == fx) { "Валюта операции отличается от валюты счёта" }
            val value = if (writtenAmount != null && entered == writtenAmount.input()) writtenAmount
                else entered.number(if (correction) "Новый остаток" else "Сумма")
            val operation = AccountOperation(id, account.id, kind, Money(value, fx), LocalDate.parse(date), book.nextStamp("preview"))
            val updated = book.withAccountOperation(operation, originalStamp).accountLedger(account.id)!!
            operation to updated.rows.first { it.operation.id == id }
        }
    }
    val preview = form?.getOrNull()
    Panel(Modifier.fillMaxWidth()) {
        Copy(account.type.operationTitle(kind), 24, bold = true)
        Copy(account.name, 13, Muted)
        NumberField(if (correction) "Новый остаток, ${entryCurrency.name}" else "Сумма, ${entryCurrency.name}", entered, { entered = it })
        DayField(if (kind == AccountOperationKind.PAYMENT && account.type == AccountType.CREDIT) "Дата зачисления банком"
            else "Дата операции", date) { date = it }
    }
    if (preview != null) {
        val row = preview.second
        Panel(Modifier.fillMaxWidth()) {
            if (kind == AccountOperationKind.PAYMENT) {
                KeyValue("В основной долг", amount(row.principalPaid, fx))
                KeyValue("В проценты", amount(row.interestPaid, fx))
            }
            KeyValue(if (account.type.isLoan) "Основной долг после операции" else "Остаток после операции",
                amount(row.balance.amount, fx), Moss)
        }
    }
    ErrorLine(form?.exceptionOrNull()?.message.orEmpty())
    Press("Сохранить операцию", Modifier.fillMaxWidth(), IconId.CHECK, enabled = !model.working && preview != null) {
        preview?.first?.let { model.saveAccountOperation(it, originalStamp) }
    }
    if (saved != null) {
        Press("Удалить операцию", Modifier.fillMaxWidth(), danger = true, enabled = !model.working) { confirm = true }
        if (confirm) Confirm("Удалить операцию?", "Остаток и последующие операции будут пересчитаны.", { confirm = false }) {
            confirm = false
            model.deleteAccountOperation(account.id, saved.id)
        }
    }
}

private fun AccountType.paymentAction() = if (this == AccountType.LOAN_GIVEN) "Записать погашение" else "Внести платёж"
private fun AccountType.issueAction() = if (this == AccountType.LOAN_GIVEN) "Выдать ещё" else "Записать выдачу"

private fun AccountType.operationTitle(kind: AccountOperationKind) = when (kind) {
    AccountOperationKind.ISSUE -> if (this == AccountType.LOAN_GIVEN) "Выдача займа" else "Получение средств"
    AccountOperationKind.PAYMENT -> if (this == AccountType.LOAN_GIVEN) "Погашение займа" else "Платёж"
    else -> kind.title
}
