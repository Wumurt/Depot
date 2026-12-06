package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.time.LocalDate

class AccountLedgerTest {
    private val start = LocalDate.of(2026, 1, 1)

    @Test fun savingsBalanceIncludesWithdrawalsAndManualCorrections() {
        val savings = account(AccountType.SAVINGS, "300000")
        val withdrawn = Book(accounts = listOf(savings))
            .withAccountOperation(operation("withdrawal", AccountOperationKind.WITHDRAWAL, "50412", 1))
        assertEquals(money("249588"), withdrawn.activeAccounts.single().balance)

        val corrected = withdrawn.withEditedAccount(
            withdrawn.activeAccounts.single().copy(balance = money("250000"), stamp = Stamp(3, "a")),
            money("249588"), start.plusDays(2), "correction",
        )
        val rows = corrected.accountLedger("account")!!.rows
        assertEquals("412", rows.last().change.toPlainString())
        assertEquals(AccountOperationKind.CORRECTION, rows.last().operation.kind)
        assertEquals(money("250000"), corrected.activeAccounts.single().balance)
        assertEquals(money("300000"), corrected.accounts.single().balance)
        assertEquals(corrected, Codec.book(Codec.encodeBook(corrected)))
        assertEquals("250000", analyze(corrected, MarketCache(), Fx.RUB).gross.toPlainString())
        assertEquals("250000", balanceParts(corrected, MarketCache()).assets.single().amount!!.toPlainString())
    }

    @Test fun loanPaymentAllocatesInterestUsingEffectiveDate() {
        val credit = account(AccountType.CREDIT, "100000").copy(
            annualRate = "12".toBigDecimal(), balanceSince = start, loanTerms = LoanTerms(),
        )
        val afterPayment = Book(accounts = listOf(credit)).withAccountOperation(
            operation("p", AccountOperationKind.PAYMENT, "10000", 30),
        )
        val ledger = afterPayment.accountLedger("account")!!
        assertEquals("986.30", ledger.rows.single().interestPaid.toPlainString())
        assertEquals("9013.70", ledger.rows.single().principalPaid.toPlainString())
        assertEquals(money("90986.30"), ledger.balance)
        assertEquals("90986.30", analyze(afterPayment, MarketCache(), Fx.RUB).debt.toPlainString())
    }

    @Test fun interestShortfallCarriesToTheNextPayment() {
        val credit = account(AccountType.CREDIT, "100000").copy(
            annualRate = "12".toBigDecimal(), balanceSince = start, loanTerms = LoanTerms(),
        )
        val book = Book(accounts = listOf(credit))
            .withAccountOperation(operation("first", AccountOperationKind.PAYMENT, "500", 30))
            .withAccountOperation(operation("second", AccountOperationKind.PAYMENT, "1000", 30, stamp = Stamp(3, "a")))
        val ledger = book.accountLedger("account")!!
        assertEquals("486.30", ledger.rows.last().interestPaid.toPlainString())
        assertEquals(money("99486.30"), ledger.balance)
        assertEquals(0, ledger.accruedOn(start.plusDays(30)).signum())
    }

    @Test fun concurrentSavingsOperationsMergeByIdAndRepeatedSyncDoesNotDuplicate() {
        val opening = Book(accounts = listOf(account(AccountType.SAVINGS, "300000")))
        val phone = opening.withAccountOperation(operation("one", AccountOperationKind.TOP_UP, "15", 1))
        val tablet = opening.withAccountOperation(
            operation("two", AccountOperationKind.WITHDRAWAL, "20", 1, stamp = Stamp(2, "b")),
        )
        val merged = phone.merge(tablet)
        assertEquals(merged, tablet.merge(phone))
        assertEquals(merged, merged.merge(tablet))
        assertEquals(money("299995"), merged.activeAccounts.single().balance)
    }

    @Test fun simultaneousWithdrawalsSurfaceAConflictWithoutMakingBalanceNegative() {
        val opening = Book(accounts = listOf(account(AccountType.SAVINGS, "100")))
        val phone = opening.withAccountOperation(operation("one", AccountOperationKind.WITHDRAWAL, "60", 1))
        val tablet = opening.withAccountOperation(
            operation("two", AccountOperationKind.WITHDRAWAL, "60", 1, stamp = Stamp(2, "b")),
        )
        val ledger = phone.merge(tablet).accountLedger("account")!!
        assertEquals(money("40"), ledger.balance)
        assertEquals(listOf(true, false), ledger.rows.map { it.applied })
    }

    @Test fun backdatedWithdrawalThatWouldBreakANewerOperationIsRejected() {
        val book = Book(accounts = listOf(account(AccountType.SAVINGS, "100")))
            .withAccountOperation(operation("a", AccountOperationKind.WITHDRAWAL, "70", 3))
        assertThrows(IllegalArgumentException::class.java) {
            book.withAccountOperation(operation("b", AccountOperationKind.WITHDRAWAL, "50", 2, stamp = Stamp(3, "a")))
        }
    }

    @Test fun anUnchangedStaleEditorDoesNotUndoAPaymentOrWithdrawal() {
        val opening = account(AccountType.SAVINGS, "100")
        val book = Book(accounts = listOf(opening))
            .withAccountOperation(operation("withdraw", AccountOperationKind.WITHDRAWAL, "30", 1))
        val saved = book.withEditedAccount(opening.copy(name = "Renamed", stamp = Stamp(3, "a")),
            opening.balance, start.plusDays(1), "adjustment")
        assertEquals(money("70"), saved.activeAccounts.single().balance)
        assertEquals("Renamed", saved.activeAccounts.single().name)
        assertEquals(1, saved.accountOperations.size)
    }

    @Test fun correctionPreservesAnIndependentEarlierWithdrawalAfterSync() {
        val savings = account(AccountType.SAVINGS, "100")
        val book = Book(accounts = listOf(savings))
        val firstDevice = book.withEditedAccount(
            savings.copy(balance = money("120"), stamp = Stamp(2, "a")), savings.balance, start.plusDays(2), "correction",
        )
        val secondDevice = book.withAccountOperation(operation("withdrawal", AccountOperationKind.WITHDRAWAL, "30", 1))
        val merged = firstDevice.merge(secondDevice)
        assertEquals(money("90"), merged.activeAccounts.single().balance)
        assertEquals("20", merged.accountLedger(savings.id)!!.rows.last().change.toPlainString())
    }

    @Test fun actualLegacyDepositKeepsItsOpeningBalanceAndForecastAfterFirstWithdrawal() {
        val oldJson = """{"version":10,"portfolios":[],"lots":[],"properties":[],"sales":[],"splits":[],
            "assetGroups":[],"assetPlacements":[],"propertyOrders":[],"propertyCategories":[],"cashOperations":[],
            "accounts":[{"id":"account","name":"Вклад","type":"DEPOSIT","counter":1,"device":"a","deleted":false,
            "balance":{"amount":"1000","currency":"RUB"},"rate":"10","opened":"2026-01-01",
            "maturity":"2027-01-01","openingPrincipal":"1000"}]}"""
        val original = Codec.book(oldJson.encodeToByteArray())
        val after = original.withAccountOperation(operation("withdrawal", AccountOperationKind.WITHDRAWAL, "30", 1))
        val beforeDeposit = original.activeAccounts.single()
        val afterDeposit = after.activeAccounts.single()
        assertEquals(money("970"), afterDeposit.balance)
        assertEquals(beforeDeposit.contractInterest(), afterDeposit.contractInterest())
        assertTrue(afterDeposit.depositForecast(start)!!.monthlyInterest < beforeDeposit.depositForecast(start)!!.monthlyInterest)
        assertEquals(after, Codec.book(Codec.encodeBook(after)))
    }

    @Test fun leapYearUsesTheConfiguredCalendarBasis() {
        val leapStart = LocalDate.of(2024, 1, 1)
        val credit = account(AccountType.LOAN_GIVEN, "100000").copy(
            annualRate = "12".toBigDecimal(), balanceSince = leapStart,
            loanTerms = LoanTerms(LoanDayCount.CALENDAR_YEAR, leapStart.plusMonths(1)),
        )
        val paid = Book(accounts = listOf(credit)).withAccountOperation(
            operation("p", AccountOperationKind.PAYMENT, "10000", 30).copy(date = leapStart.plusDays(30)),
        )
        val ledger = paid.accountLedger("account")!!
        assertEquals("983.61", ledger.rows.single().interestPaid.toPlainString())
        assertEquals(money("90983.61"), ledger.balance)
        assertEquals(leapStart.plusMonths(1), ledger.nextPayment(leapStart.plusDays(30)))
        assertEquals(90983.61.toBigDecimal(), balanceParts(paid, MarketCache()).assets.single().amount)
    }

    @Test fun interestFreeLoanIncludesEveryPaymentAndCanCloseAtZero() {
        val credit = account(AccountType.LOAN_TAKEN, "100").copy(
            annualRate = "0".toBigDecimal(), balanceSince = start, loanTerms = LoanTerms(),
        )
        val paid = Book(accounts = listOf(credit)).withAccountOperation(operation("p", AccountOperationKind.PAYMENT, "100", 0))
        assertEquals(0, paid.activeAccounts.single().balance.amount.signum())
        assertEquals(0, paid.accountLedger("account")!!.rows.single().interestPaid.signum())
    }

    @Test fun syncedOperationDeletionWinsOverAConcurrentEdit() {
        val recorded = Book(accounts = listOf(account(AccountType.SAVINGS, "100")))
            .withAccountOperation(operation("one", AccountOperationKind.WITHDRAWAL, "10", 2))
        val removed = recorded.withoutAccountOperation("account", "one", Stamp(3, "a"))
        val edited = recorded.withAccountOperation(operation("one", AccountOperationKind.WITHDRAWAL, "20", 2, Stamp(3, "b")))
        assertEquals(money("100"), removed.merge(edited).activeAccounts.single().balance)
        assertEquals(edited.merge(removed), removed.merge(edited))
    }

    @Test fun migratedCreditKeepsPaymentHistoryWhenAnOlderAppEditedThePrincipalOffline() {
        val oldJson = """{"version":2,"lots":[],"portfolios":[],"properties":[],"accounts":[
            {"id":"account","name":"Кредит","type":"CREDIT","counter":1,"device":"a","deleted":false,
            "balance":{"amount":"100000","currency":"RUB"},"rate":"12"}]}"""
        val original = Codec.book(oldJson.encodeToByteArray())
        val old = original.activeAccounts.single()
        val activated = original.withEditedAccount(
            old.copy(balanceSince = start, loanTerms = LoanTerms(), stamp = Stamp(2, "a")),
            old.balance, start, "not-needed",
        )
        val withPayment = activated.withAccountOperation(
            operation("p", AccountOperationKind.PAYMENT, "10000", 30, Stamp(3, "a")),
        )
        val legacyBranch = Book(accounts = listOf(old.copy(balance = money("90000"), stamp = Stamp(10, "b"))))
        val merged = legacyBranch.merge(withPayment)
        assertEquals(money("90986.30"), merged.activeAccounts.single().balance)
        assertEquals(withPayment, Codec.book(Codec.encodeBook(merged)))
    }

    @Test fun staleOperationEditorCannotUndoSyncedAmount() {
        val original = Book(accounts = listOf(account(AccountType.SAVINGS, "100")))
            .withAccountOperation(operation("one", AccountOperationKind.WITHDRAWAL, "10", 2))
        val newer = original.withAccountOperation(operation("one", AccountOperationKind.WITHDRAWAL, "20", 2, Stamp(3, "b")))
        assertThrows(IllegalArgumentException::class.java) {
            newer.withAccountOperation(operation("one", AccountOperationKind.WITHDRAWAL, "10", 2, Stamp(4, "a")), Stamp(2, "a"))
        }
        assertEquals(money("80"), newer.activeAccounts.single().balance)
    }

    @Test fun fallbackDepositContractUsesTheOriginalPrincipalAfterMovements() {
        val deposit = account(AccountType.DEPOSIT, "1000").copy(
            opened = start, maturity = start.plusYears(1), annualRate = "10".toBigDecimal(),
        )
        val after = Book(accounts = listOf(deposit))
            .withAccountOperation(operation("deposit", AccountOperationKind.TOP_UP, "200", 1))
        assertEquals(deposit.contractInterest(), after.activeAccounts.single().contractInterest())
    }

    private fun money(amount: String) = Money(amount.toBigDecimal(), Fx.RUB)

    private fun account(type: AccountType, amount: String) =
        FinancialAccount("account", "Account", type, money(amount), stamp = Stamp(1, "a"))

    private fun operation(
        id: String, kind: AccountOperationKind, amount: String, days: Long, stamp: Stamp = Stamp(2, "a"),
    ) = AccountOperation(id, "account", kind, money(amount), start.plusDays(days), stamp)
}
