package ru.depot

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate

class AccountsTest {
    @Test fun depositsAndLoansGivenIncreaseAssetsWhileBorrowingIncreasesDebt() {
        val accounts = listOf(
            account("deposit", AccountType.DEPOSIT, "1000"),
            account("given", AccountType.LOAN_GIVEN, "250"),
            account("taken", AccountType.LOAN_TAKEN, "150"),
            account("credit", AccountType.CREDIT, "400"),
        )
        val home = Property("home", "Квартира", Category.HOME, rub("10000"), rub("2000"), null)
        val portfolio = Portfolio("portfolio", "Фондовый")
        val stock = Lot("stock", portfolio.id, Listing("TEST", "Тест", "", Fx.RUB),
            BigDecimal(2), rub("50"), BigDecimal.ZERO, LocalDate.parse("2026-01-01"), rub("20"))
        val book = Book(listOf(portfolio), listOf(stock), listOf(home), accounts)
        val total = analyze(book, MarketCache(), Fx.RUB)
        val onlyAccounts = analyze(book, MarketCache(), Fx.RUB, scope = SummaryScope.ACCOUNTS)
        val onlyProperty = analyze(book, MarketCache(), Fx.RUB, scope = SummaryScope.PROPERTY)

        assertEquals("11350", total.gross.toPlainString())
        assertEquals("2570", total.debt.toPlainString())
        assertEquals("8780", total.net.toPlainString())
        assertEquals(setOf(Category.HOME, Category.DEPOSIT, Category.LOAN_GIVEN, Category.STOCK), total.allocation.map { it.category }.toSet())
        assertEquals("700", onlyAccounts.net.toPlainString())
        assertEquals(4, onlyAccounts.items)
        assertEquals(2, onlyAccounts.assetItems)
        assertEquals("8000", onlyProperty.net.toPlainString())
        val onlyPortfolio = analyze(book, MarketCache(), Fx.RUB, portfolioId = portfolio.id)
        assertEquals(1, onlyPortfolio.items)
        assertEquals("80", onlyPortfolio.net.toPlainString())
    }

    @Test fun accountBalancesConvertAndMissingRatesDoNotTurnDebtIntoZero() {
        val deposit = account("deposit", AccountType.DEPOSIT, "100", Fx.USD)
        val credit = account("credit", AccountType.CREDIT, "20", Fx.EUR)
        val book = Book(accounts = listOf(deposit, credit))
        val rates = Rates(rubles = mapOf(Fx.USD to BigDecimal(90), Fx.EUR to BigDecimal(100)))
        val converted = analyze(book, MarketCache(rates = rates), Fx.RUB)
        assertEquals("7000", converted.net.toPlainString())
        val unavailable = analyze(book, MarketCache(), Fx.RUB)
        assertEquals(1, unavailable.missingValues)
        assertEquals(1, unavailable.missingDebts)
        assertEquals(1, unavailable.assetItems)
    }

    @Test fun accountFormatCanRoundTripAndExistingVersionOneBooksStillOpen() {
        val prior = """{"version":1,"lots":[],"portfolios":[
            {"id":"p","name":"Старый","counter":1,"device":"a","deleted":false}],"properties":[]}"""
        val old = Codec.book(prior.encodeToByteArray())
        assertEquals("Старый", old.activePortfolios.single().name)
        assertTrue(old.activeAccounts.isEmpty())
        assertEquals(1, JSONObject(Codec.encodeBook(old).decodeToString()).getInt("version"))

        val account = account("deposit", AccountType.DEPOSIT, "200.25", Fx.EUR).copy(
            annualRate = "7.50".toBigDecimal(), maturity = LocalDate.parse("2027-08-01"), stamp = Stamp(2, "a"))
        val upgraded = old.copy(accounts = listOf(account))
        val bytes = Codec.encodeBook(upgraded)
        val document = JSONObject(bytes.decodeToString())
        assertEquals(2, document.getInt("version"))
        assertEquals(upgraded, Codec.book(bytes))
        document.remove("accounts")
        assertThrows(Exception::class.java) { Codec.book(document.toString().encodeToByteArray()) }
    }

    @Test fun synchronizedAccountDeletionSurvivesAnOlderCopy() {
        val original = account("credit", AccountType.CREDIT, "300").copy(stamp = Stamp(8, "a"))
        val deleted = original.copy(balance = rub("0"), stamp = Stamp(9, "b"), deleted = true)
        val older = Book(accounts = listOf(original))
        val newer = Book(accounts = listOf(deleted))
        assertEquals(9L, older.nextStamp("a").counter)
        assertEquals(newer, older.merge(newer))
        assertEquals(newer, newer.merge(older))
        val document = Codec.encodeBook(newer)
        assertEquals(2, JSONObject(document.decodeToString()).getInt("version"))
        assertTrue(Codec.book(document).activeAccounts.isEmpty())
        assertEquals("0", analyze(newer, MarketCache(), Fx.RUB).debt.toPlainString())
    }

    @Test fun anOpenEditorCannotRestoreAnAccountRemovedBySync() {
        val account = account("credit", AccountType.CREDIT, "300").copy(stamp = Stamp(8, "a"))
        val fromCloud = account.copy(stamp = Stamp(9, "b"), deleted = true)
        val book = Book(accounts = listOf(account)).merge(Book(accounts = listOf(fromCloud)))
        val edit = account.copy(balance = rub("200"), stamp = book.nextStamp("a"))
        assertThrows(IllegalArgumentException::class.java) { book.withSavedAccount(edit) }
        assertEquals(fromCloud, book.accounts.single())
    }

    private fun rub(amount: String) = Money(amount.toBigDecimal(), Fx.RUB)

    private fun account(id: String, type: AccountType, balance: String, fx: Fx = Fx.RUB) =
        FinancialAccount(id, id, type, Money(balance.toBigDecimal(), fx))
}
