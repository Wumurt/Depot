package ru.depot.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Currency

enum class LoanDayCount(val title: String) {
    FIXED_365("365 дней в году"),
    CALENDAR_YEAR("365 или 366 дней по календарю"),
}

data class LoanTerms(
    val dayCount: LoanDayCount = LoanDayCount.FIXED_365,
    val firstPayment: LocalDate? = null,
    val openingInterest: BigDecimal = BigDecimal.ZERO,
)

enum class AccountOperationKind(val title: String) {
    TOP_UP("Пополнение"),
    WITHDRAWAL("Снятие"),
    INTEREST("Зачисление процентов"),
    ISSUE("Выдача"),
    PAYMENT("Погашение"),
    CORRECTION("Корректировка остатка"),
}

data class AccountOperation(
    override val id: String,
    val accountId: String,
    val kind: AccountOperationKind,
    val money: Money,
    val date: LocalDate,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
    val order: Stamp = stamp,
    val correctionDelta: BigDecimal? = null,
) : Entry {
    init {
        require(id.isNotBlank() && accountId.isNotBlank())
        require(correctionDelta == null || kind == AccountOperationKind.CORRECTION)
        require(kind == AccountOperationKind.CORRECTION || money.amount.signum() > 0) { "Введите сумму больше нуля" }
    }
}

fun AccountType.operationKinds(): List<AccountOperationKind> = when (this) {
    AccountType.SAVINGS, AccountType.DEPOSIT ->
        listOf(AccountOperationKind.TOP_UP, AccountOperationKind.WITHDRAWAL, AccountOperationKind.INTEREST)
    AccountType.CREDIT, AccountType.LOAN_TAKEN, AccountType.LOAN_GIVEN ->
        listOf(AccountOperationKind.PAYMENT, AccountOperationKind.ISSUE)
}

data class AccountLedgerRow(
    val operation: AccountOperation,
    val balance: Money,
    val change: BigDecimal,
    val interestPaid: BigDecimal = BigDecimal.ZERO,
    val principalPaid: BigDecimal = BigDecimal.ZERO,
    val error: String? = null,
) {
    val applied: Boolean get() = error == null
}

class AccountLedger internal constructor(
    val account: FinancialAccount,
    val balance: Money,
    val rows: List<AccountLedgerRow>,
    private val accrued: BigDecimal,
    private val through: LocalDate?,
) {
    val currentAccount: FinancialAccount = account.copy(
        balance = balance,
        openingPrincipal = account.openingPrincipal ?: account.balance.amount.takeIf { account.opened != null },
    )

    fun accruedOn(date: LocalDate): BigDecimal =
        account.postedInterest(accrued + account.interestBetween(balance.amount, through, date))

    fun nextPayment(onOrAfter: LocalDate): LocalDate? {
        val first = account.loanTerms?.firstPayment ?: return null
        if (balance.amount.signum() == 0 && accrued.signum() == 0) return null
        val months = ChronoUnit.MONTHS.between(YearMonth.from(first), YearMonth.from(onOrAfter)).coerceAtLeast(0)
        val due = first.plusMonths(months)
        val next = if (due < onOrAfter) {
            runCatching { first.plusMonths(months + 1) }.getOrNull() ?: return null
        } else due
        return next.takeIf { account.maturity == null || it <= account.maturity }
    }
}

private val accountOperationOrder = compareBy(AccountOperation::date, AccountOperation::order, AccountOperation::id)

internal fun FinancialAccount.ledger(operations: List<AccountOperation>): AccountLedger {
    var through = balanceSince
    var accrued = loanTerms?.openingInterest ?: BigDecimal.ZERO
    var current = balance
    val allowed = type.operationKinds()
    val rows = operations.sortedWith(accountOperationOrder)
        .map { operation ->
            val value = operation.money.amount
            fun invalid(message: String) = AccountLedgerRow(operation, current, BigDecimal.ZERO, error = message)
            if (operation.money.currency != current.currency) return@map invalid("Валюта операции отличается от валюты счёта")
            if (operation.kind !in allowed && operation.kind != AccountOperationKind.CORRECTION) {
                return@map invalid("Операция недоступна для этого типа счёта")
            }
            if (balanceSince != null && operation.date < balanceSince) return@map invalid("Дата операции раньше начала учёта")
            if (operation.kind == AccountOperationKind.PAYMENT && loanTerms == null) {
                return@map invalid("Укажите условия займа или кредита")
            }

            val atDate = accrued + interestBetween(current.amount, through, operation.date)
            val interestPaid = if (operation.kind == AccountOperationKind.PAYMENT) minOf(value, postedInterest(atDate))
                else BigDecimal.ZERO
            val principalPaid = if (operation.kind == AccountOperationKind.PAYMENT) value - interestPaid else BigDecimal.ZERO
            val nextAmount = when (operation.kind) {
                AccountOperationKind.TOP_UP, AccountOperationKind.ISSUE, AccountOperationKind.INTEREST -> current.amount + value
                AccountOperationKind.WITHDRAWAL -> current.amount - value
                AccountOperationKind.PAYMENT -> current.amount - principalPaid
                AccountOperationKind.CORRECTION -> current.amount + (operation.correctionDelta
                    ?: return@map invalid("Сумма корректировки недоступна"))
            }
            if (nextAmount.signum() < 0) return@map invalid(
                when (operation.kind) {
                    AccountOperationKind.PAYMENT -> "Платёж превышает сумму долга с процентами"
                    AccountOperationKind.CORRECTION -> "Для корректировки недостаточно средств"
                    else -> "Недостаточно средств на счёте"
                },
            )
            val next = runCatching { Money(nextAmount, current.currency) }.getOrNull()
                ?: return@map invalid("Остаток счёта выходит за допустимые пределы")
            through = operation.date
            accrued = if (operation.kind == AccountOperationKind.PAYMENT && interestPaid >= postedInterest(atDate)) {
                BigDecimal.ZERO
            } else atDate - interestPaid
            val row = AccountLedgerRow(operation, next, next.amount - current.amount, interestPaid, principalPaid)
            current = next
            row
        }
    return AccountLedger(this, current, rows, accrued, through)
}

private fun FinancialAccount.postedInterest(interest: BigDecimal): BigDecimal = interest.setScale(
    Currency.getInstance(balance.currency.name).defaultFractionDigits.coerceAtLeast(0), RoundingMode.HALF_UP,
)

private fun FinancialAccount.interestBetween(balance: BigDecimal, from: LocalDate?, to: LocalDate): BigDecimal {
    val terms = loanTerms ?: return BigDecimal.ZERO
    val rate = annualRate ?: return BigDecimal.ZERO
    if (from == null || to <= from || rate.signum() == 0 || balance.signum() == 0) return BigDecimal.ZERO
    val annualInterest = balance.multiply(rate.movePointLeft(2), precision)
    fun prorate(start: LocalDate, end: LocalDate, yearLength: Int): BigDecimal =
        annualInterest.multiply(ChronoUnit.DAYS.between(start, end).toBigDecimal(), precision)
            .divide(yearLength.toBigDecimal(), precision)
    return when {
        terms.dayCount == LoanDayCount.FIXED_365 -> prorate(from, to, 365)
        from.year == to.year -> prorate(from, to, from.lengthOfYear())
        else -> {
            val first = prorate(from, LocalDate.of(from.year + 1, 1, 1), from.lengthOfYear())
            val last = prorate(LocalDate.of(to.year, 1, 1), to, to.lengthOfYear())
            val wholeYears = (to.year.toLong() - from.year - 1).toBigDecimal()
            first + last + annualInterest.multiply(wholeYears, precision)
        }
    }
}

fun Book.withAccountOperation(operation: AccountOperation, expectedStamp: Stamp? = null): Book {
    val ledger = requireNotNull(accountLedger(operation.accountId)) { "Этот счёт уже удалён" }
    val existing = accountOperations.find { it.id == operation.id }
    require(existing == null || existing.accountId == operation.accountId && !existing.deleted) { "Операция уже удалена" }
    require(expectedStamp == null || expectedStamp == existing?.stamp) {
        "Операция изменилась на другом устройстве. Откройте её снова."
    }
    if (existing != null && existing.stamp >= operation.stamp) return this
    val ordered = operation.copy(order = existing?.order ?: operation.stamp)
    val saved = if (ordered.kind == AccountOperationKind.CORRECTION) {
        // Persist the adjustment itself so another device can merge earlier independent movements.
        val before = accountOperations.filter {
            it.accountId == ordered.accountId && !it.deleted && it.id != ordered.id &&
                accountOperationOrder.compare(it, ordered) < 0
        }
        val prior = ledger.account.ledger(before).balance.amount
        ordered.copy(correctionDelta = ordered.money.amount - prior)
    } else ordered
    val next = copy(accountOperations = upsertAccountOperation(saved))
    val row = next.accountLedger(operation.accountId)!!.rows.first { it.operation.id == operation.id }
    require(row.applied) { row.error.orEmpty() }
    next.requirePreservedRows(this, operation.accountId)
    return next
}

fun Book.withoutAccountOperation(accountId: String, id: String, stamp: Stamp): Book {
    val operation = accountOperations.find { it.id == id && it.accountId == accountId && !it.deleted } ?: return this
    if (accountLedger(accountId) == null || stamp <= operation.stamp) return this
    val next = copy(accountOperations = upsertAccountOperation(operation.copy(stamp = stamp, deleted = true)))
    next.requirePreservedRows(this, accountId)
    return next
}

fun Book.withEditedAccount(
    draft: FinancialAccount, shownBalance: Money?, date: LocalDate, correctionId: String, expectedStamp: Stamp? = null,
): Book {
    val original = accountLedger(draft.id) ?: return withSavedAccount(draft)
    require(expectedStamp == null || expectedStamp == original.account.stamp) {
        "Счёт изменился на другом устройстве. Откройте его снова."
    }
    if (draft.stamp <= original.account.stamp) return this
    require(original.account.balanceSince == null || draft.balanceSince != null) { "Укажите дату начала учёта" }
    require(original.rows.isEmpty() || (original.account.type == draft.type && original.balance.currency == draft.balance.currency)) {
        "Тип и валюту счёта с операциями изменить нельзя"
    }
    val baseline = if (draft.balance.currency == original.balance.currency) original.account.balance else draft.balance
    val saved = if (draft.opened != null && draft.openingPrincipal == null) draft.copy(openingPrincipal = draft.balance.amount) else draft
    val next = withSavedAccount(saved.copy(balance = baseline))
    next.requirePreservedRows(this, draft.id)
    val requested = draft.balance
    val edited = shownBalance == null || requested.currency != shownBalance.currency ||
        requested.amount.compareTo(shownBalance.amount) != 0
    if (!edited || requested.currency != original.balance.currency) return next
    require(shownBalance == null || original.balance.amount.compareTo(shownBalance.amount) == 0) {
        "Остаток счёта изменился. Откройте редактор снова."
    }
    val current = next.accountLedger(draft.id)!!.balance
    if (requested.amount.compareTo(current.amount) == 0) return next
    return next.withAccountOperation(AccountOperation(correctionId, draft.id, AccountOperationKind.CORRECTION, requested, date, draft.stamp))
}

private fun Book.upsertAccountOperation(operation: AccountOperation): List<AccountOperation> =
    (accountOperations.filterNot { it.id == operation.id } + operation).sortedBy(AccountOperation::id)

private fun Book.requirePreservedRows(previous: Book, accountId: String) {
    val applied = previous.accountLedger(accountId)?.rows.orEmpty().filter(AccountLedgerRow::applied)
        .mapTo(hashSetOf()) { it.operation.id }
    val broken = accountLedger(accountId)?.rows.orEmpty().firstOrNull { !it.applied && it.operation.id in applied }
    require(broken == null) { "Изменение нарушит операцию от ${broken?.operation?.date}: ${broken?.error}" }
}
