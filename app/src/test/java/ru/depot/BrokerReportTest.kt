package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime

class BrokerReportTest {
    @Test fun anAccountLevelCashPaymentTakesPriorityOverItsCreditSide() {
        val report = BrokerReport.read("Date,Type,Side,Currency,Amount\n2026-10-05,DIVIDEND,Credit,USD,3\n2026-10-05,COUPON,Credit,RUB,5".encodeToByteArray())
        assertTrue(report.problems.toString(), report.problems.isEmpty())
        assertEquals(listOf(BrokerKind.DIVIDEND, BrokerKind.COUPON), report.operations.map { it.kind })
        assertTrue(report.operations.all { it.instrument == null })
    }

    @Test fun aNativeExcelFractionInTheTimeColumnIsAccepted() {
        val report = BrokerReport.parse(listOf(BrokerSheet("Лист", listOf(
            BrokerRawRow(1, listOf("Date", "Time", "Type", "Symbol", "Currency", "Quantity", "Price")),
            BrokerRawRow(2, listOf("45292", "0.5", "BUY", "AAPL", "USD", "1", "120.50")),
        ))))
        assertTrue(report.problems.toString(), report.problems.isEmpty())
        assertEquals(java.time.LocalTime.NOON, report.operations.single().time)
    }

    @Test fun ambiguousGroupingIsFlaggedInsteadOfRescalingATrade() {
        val report = BrokerReport.read(("Date,Type,Symbol,Currency,Quantity,Price\n" +
            "2026-10-01,BUY,AAPL,USD,\"1,000\",100\n2026-10-02,BUY,AAPL,USD,1.000,100\n" +
            "2026-10-03,BUY,AAPL,USD,\"1 000\",100").encodeToByteArray())
        assertEquals(2, report.problems.size)
        assertEquals(0, decimal("1000").compareTo(report.operations.single().quantity))
    }

    @Test fun anUnquotedDecimalCommaCannotMoveTheNextCsvColumns() {
        val report = BrokerReport.read(("Date,Type,Symbol,Currency,Quantity,Price,Fee\n" +
            "2026-10-01,BUY,AAPL,USD,1,5,120,2\n2026-10-02,BUY,AAPL,USD,\"1,5\",120,2").encodeToByteArray())
        assertTrue(report.problems.single().reason.contains("лишние столбцы"))
        assertEquals(decimal("1.5"), report.operations.single().quantity)
    }

    @Test fun theExactFlexAssetCategoryHeadingProtectsPercentageBasedBonds() {
        val report = BrokerReport.read(("Trade Date,Buy/Sell,Symbol,Currency,Asset Category,Quantity,Trade Price,IB Commission\n" +
            "2024-01-03,BUY,BOND-NAME,USD,BOND,1,98,-2").encodeToByteArray())
        assertTrue(report.operations.isEmpty())
        assertTrue(report.problems.single().reason.contains("облигаций IBKR"))
    }

    @Test fun russianHeadersAndDecimalCommaNormalizeTradesAndCashOperations() {
        val report = csv("""
            Отчёт брокера
            Дата операции;Операция;Тикер;ISIN;Валюта;Количество;Цена;Комиссия;Сумма;ID
            01.11.2026;Покупка;SBER;RU0009029540;руб.;1,5;300,25;0,75;;1
            2026-11-02;Продажа;SBER;RU0009029540;RUB;-1,5;320;;480;2
            20261103;Дивиденды;SBER;RU0009029540;RUR;;;;10,25;3
            2026-11-03;Купон;;RU0009029540;RUB;;;;7;4
            2026-11-04;Комиссия;;;RUB;;;;-2,5;5
        """)

        assertEquals(emptyList<BrokerProblem>(), report.problems)
        val (buy, sell, dividend, coupon, fee) = report.operations
        assertEquals(BrokerKind.BUY, buy.kind)
        assertEquals(Fx.RUB, buy.currency)
        assertEquals("SBER", buy.instrument?.symbol)
        assertEquals(decimal("1.5"), buy.quantity)
        assertEquals(decimal("300.25"), buy.unitPrice)
        assertEquals(decimal("0.75"), buy.fee)
        assertEquals(BrokerKind.SELL, sell.kind)
        assertEquals(decimal("1.5"), sell.quantity)
        assertEquals(LocalDate.parse("2026-11-03"), dividend.date)
        assertEquals(decimal("10.25"), dividend.amount)
        assertEquals(Category.BOND, coupon.instrument?.category)
        assertEquals("RU0009029540", coupon.instrument?.symbol)
        assertEquals(decimal("2.5"), fee.amount)
        assertNull(fee.instrument)
    }

    @Test fun ibkrTradeRecordsUseTradeIdTradeDateAndSignedCommission() {
        val report = csv("""
            ClientAccountID,CurrencyPrimary,AssetClass,Symbol,Description,ISIN,TradeID,TradeDate,TradeTime,TransactionType,Quantity,TradePrice,IBCommission,IBCommissionCurrency,Buy/Sell,LevelOfDetail,Notes/Codes
            U101,USD,STK,AAPL,APPLE INC,US0378331005,80015,20261102,091513,ExchTrade,2,240.10,-1.25,USD,BUY,EXECUTION,O
            U101,USD,STK,AAPL,APPLE INC,US0378331005,80016,20261102,103011,ExchTrade,-2,242,-1,USD,SELL,EXECUTION,C
            U101,USD,STK,AAPL,APPLE INC,US0378331005,80017,20261102,104040,ExchTrade,-2,242,-1,EUR,SELL,EXECUTION,C
            U101,USD,STK,AAPL,APPLE INC,US0378331005,80018,20261102,104040,ExchTrade,-2,242,1,USD,SELL,EXECUTION,C
            U101,USD,STK,AAPL,APPLE INC,US0378331005,80019,20261102,104040,ExchTrade,-2,242,-1,USD,SELL,EXECUTION,C;Ca
            U101,USD,STK,AAPL,APPLE INC,US0378331005,80020,20261102,104040,ExchTrade,-2,242,-1,USD,SELL,CLOSED_LOT,C
            U101,USD,OPT,AAPL,APPLE OPTION,,80021,20261102,104040,ExchTrade,-2,242,-1,USD,SELL,EXECUTION,C
        """)

        assertEquals(listOf(BrokerKind.BUY, BrokerKind.SELL), report.operations.map { it.kind })
        assertEquals(LocalTime.of(9, 15, 13), report.operations.first().time)
        assertEquals(decimal("1.25"), report.operations.first().fee)
        assertEquals(5, report.problems.size)
    }

    @Test fun ibkrLedgerCreditsAndDebitsAreKeptSeparateFromWithdrawalsAndReversals() {
        val report = csv("""
            Statement of Funds,Header,Account ID,Date,Currency,Activity Code,Debit,Credit,Amount,Symbol,ISIN,Transaction ID
            Statement of Funds,Data,U101,20261103,USD,DIV,,5.40,5.40,AAPL,US0378331005,21
            Statement of Funds,Data,U101,20261104,USD,INTR,,12,,ACME,,22
            Statement of Funds,Data,U101,20261105,USD,OFEE,-2,,-2,,,23
            Statement of Funds,Data,U101,20261105,USD,WITH,-30,,-30,,,24
            Statement of Funds,Data,U101,20261106,USD,DIV,-5.40,,-5.40,AAPL,US0378331005,25
            Statement of Funds,Data,U101,20261106,USD,OFEE,,2,2,,,26
            Statement of Funds,Data,U101,20261106,USD,BUY,-99,,-99,AAPL,US0378331005,27
        """)

        assertEquals(listOf(BrokerKind.DIVIDEND, BrokerKind.COUPON, BrokerKind.FEE), report.operations.map { it.kind })
        assertEquals(listOf(decimal("5.4"), decimal("12"), decimal("2")), report.operations.map { it.amount })
        assertEquals(4, report.problems.size)
    }

    @Test fun separateSectionsDoNotApplyEarlierHeadersToUnrelatedData() {
        val report = csv("""
            Header,Trades,Account ID,Currency,Asset Class,Symbol,Trade ID,DateTime,Buy/Sell,Quantity,Trade Price,IB Commission
            Data,Trades,U101,USD,STK,AAPL,T1,20261102;103011,BUY,4,240,-1
            Header,Cash Transactions,Account ID,Currency,Symbol,DateTime,Type,Amount,Transaction ID
            Data,Cash Transactions,U101,USD,AAPL,20261102;114501,Dividends,14.40,D1
            Header,Positions,Currency,Symbol,Position
            Data,Positions,USD,AAPL,4
        """)

        assertEquals(listOf(BrokerKind.BUY, BrokerKind.DIVIDEND), report.operations.map { it.kind })
        assertEquals(LocalTime.of(11, 45, 1), report.operations.last().time)
    }

    @Test fun sourceKeysSurviveOverlappingExportsAndReordering() {
        val first = csv("""
            Date,Type,Symbol,Currency,Quantity,Price,ID,Account,Broker
            2026-11-02,BUY,AAPL,USD,1,241,X1,U1,Acme Broker
            2026-11-02,BUY,AAPL,USD,2,241.0,,U1,Acme Broker
            2026-11-02,BUY,AAPL,USD,2,241,,U1,Acme Broker
            2026-11-02,BUY,AAPL,USD,1,241,X1,U2,Acme Broker
        """)
        val second = csv("""
            Broker,Account,ID,Price,Quantity,Currency,Symbol,Type,Date
            ACME BROKER,U1,,241.00,2.0,USD,AAPL,Buy,02.11.2026
            Acme Broker,U1,X1,999,1,USD,AAPL,BUY,03.11.2026
            Acme Broker,U1,,241.00,2.00,USD,AAPL,BUY,20261102
        """)

        val original = first.operations.map { it.key }
        assertEquals(4, original.distinct().size)
        assertEquals(listOf(original[1], original[0], original[2]), second.operations.map { it.key })
    }

    @Test fun flexAccountBoundariesSupplyScopeAndDoNotCountASecondTradeFee() {
        val report = csv("""
            BOF,U101,2,20261101,20261105,20261106;091100,100,100
            TRNT,BOS,Trades
            TRNT,HEADER,CurrencyPrimary,Symbol,TradeID,DateTime,Buy/Sell,Quantity,TradePrice,IBCommission,Taxes
            TRNT,DATA,USD,AAPL,T1,20261102091513,BUY,1,240,-1,-0.25
            TRNT,EOS,1,0
            CTRN,HEADER,CurrencyPrimary,DateTime,Type,Amount,TradeID
            CTRN,DATA,USD,20261102091513,Other Fees,-1,T1
            EOF,U101
            BOF,U102,1,20261101,20261105,20261106;091100,100,100
            TRNT,HEADER,CurrencyPrimary,Symbol,TradeID,DateTime,Buy/Sell,Quantity,TradePrice,IBCommission,Taxes
            TRNT,DATA,USD,AAPL,T1,20261102091513,BUY,1,240,-1,-0.25
            EOF,U102
        """)

        assertEquals(2, report.operations.size)
        assertEquals(2, report.operations.map { it.key }.distinct().size)
        assertEquals(listOf(decimal("1.25"), decimal("1.25")), report.operations.map { it.fee })
        assertEquals(1, report.problems.size)
    }

    @Test fun percentageBondPricesAndCorrectionsWithAnExplicitSideAreExcluded() {
        val report = csv("""
            Date,Currency,Asset Class,Symbol,Side,Type,Quantity,Price,Fee
            20261102,RUB,BOND,SU26238RMFS4,BUY,Trade,2,710,1
            20261102,RUB,BOND,SU26238RMFS4,BUY,Correction,2,710,1
            Date,CurrencyPrimary,AssetClass,Symbol,Buy/Sell,TransactionType,Quantity,TradePrice,IBCommission
            20261102,USD,BOND,BOND,BUY,ExchTrade,2000,95,-1
        """)

        assertEquals(1, report.operations.size)
        assertEquals(Category.BOND, report.operations.single().instrument?.category)
        assertEquals(2, report.problems.size)
    }

    @Test fun conflictingNativeReferencesAreExcludedWhileExactDuplicatesAreDeduplicated() {
        val report = csv("""
            Date,Type,Symbol,Currency,Quantity,Price,ID
            2026-11-02,BUY,AAPL,USD,1,241,X1
            2026-11-02,BUY,AAPL,USD,1.0,241.00,X1
            2026-11-02,BUY,AAPL,USD,1,241,X2
            2026-11-02,BUY,AAPL,USD,2,241,X2
        """)

        assertEquals(1, report.operations.size)
        assertEquals(1, report.problems.size)
        assertTrue(report.problems.single().location.contains("5"))
    }

    @Test fun excelSerialDatesRespectWorkbookDateSystem() {
        val rows = listOf(
            BrokerRawRow(1, listOf("Date", "Type", "Currency", "Amount")),
            BrokerRawRow(2, listOf("45000.5", "FEE", "USD", "2")),
        )
        val standard = BrokerReport.parse(listOf(BrokerSheet("1900", rows))).operations.single()
        val mac = BrokerReport.parse(listOf(BrokerSheet("1904", rows, date1904 = true))).operations.single()

        assertEquals(LocalDate.of(2023, 3, 15), standard.date)
        assertEquals(LocalDate.of(2027, 3, 16), mac.date)
        assertEquals(LocalTime.NOON, mac.time)
    }

    @Test fun invalidRowsAndTotalsAreReportedWithoutGuessingMeaning() {
        val report = csv("""
            Date,Type,Symbol,Currency,Quantity,Price,Amount
            2026-02-30,BUY,AAPL,USD,1,10,
            2026-04-13,BUY,AAPL,USD,-1,10,
            2026-04-13,BUY,AAPL,USD,1 2,10,
            2026-04-13,BUY,AAPL,GBp,1,10,
            2026-04-13,WITHDRAWAL,,USD,,,-90
            2026-04-13,DIVIDEND,,USD,,,10
            TOTAL,,,,,,100
        """)

        assertEquals(BrokerKind.DIVIDEND, report.operations.single().kind)
        assertNull(report.operations.single().instrument)
        assertEquals(5, report.problems.size)
    }

    private fun decimal(value: String): BigDecimal = value.toBigDecimal()
    private fun csv(value: String): BrokerReport = BrokerReport.read(value.trimIndent().encodeToByteArray())
}
