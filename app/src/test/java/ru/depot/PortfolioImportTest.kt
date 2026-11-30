package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate

class PortfolioImportTest {
    private val file = """
        {"format":"depot-portfolio","version":1,"purchaseDate":"2022-02-01",
         "quantityAsOf":"2026-10-30","currency":"USD","positions":[
           {"symbol":"NVDA","name":"NVIDIA","quantity":"40","feed":"TWELVE","board":"XNAS"},
           {"symbol":"SBER","isin":"RU0009029540","quantity":"2.5","unitCost":"135.65",
            "fee":"1.0","currency":"RUB","feed":"MOEX","board":"TQBR","market":"shares"}
         ]}
    """.trimIndent()
    @Test fun preservesSnapshotQuantitiesAndUnknownCostsThroughBackup() {
        val parsed = PortfolioImport.read(("\uFEFF" + file).encodeToByteArray())
        val rows = parsed.lotsFor("p")
        val (nvda, sber) = rows
        assertEquals(LocalDate.parse("2022-02-01"), nvda.purchased)
        assertEquals(LocalDate.parse("2026-10-30"), nvda.quantityAsOf)
        assertEquals(BigDecimal("40"), nvda.quantity)
        assertNull(nvda.unitCost)
        assertEquals(Feed.TWELVE, nvda.listing.feed)
        assertEquals("shares", sber.listing.market)
        assertEquals(BigDecimal("2.5"), sber.quantity)
        assertEquals(Money(BigDecimal("135.65"), Fx.RUB), sber.unitCost)
        val book = Book(portfolios = listOf(Portfolio("p", "Main"))).withImportedLots(rows)
        assertEquals(book, Codec.book(Codec.encodeBook(book)))
    }

    @Test fun errorsIdentifyTheInvalidFieldAndPosition() {
        val invalid = mapOf(
            file.replace("\"version\":1", "\"version\":2") to "Версия",
            file.replace("2026-10-30", "2020-01-01") to "quantityAsOf",
            file.replace("\"2.5\"", "\"2,5\"") to "Позиция 2 · quantity",
            file.replace("\"40\"", "40") to "Позиция 1 · quantity",
            file.replace("\"TQBR\"", "\"\"") to "Позиция 2 · board",
            file.replace("RU0009029540", "RU0009029541") to "Позиция 2 · isin",
            file.replace("\"40\"", "\"40\",\"quantity\":\"4\"") to "Позиция 1 · quantity",
            file.replace("\"40\"", "[".repeat(10_000) + "]".repeat(10_000)) to "Позиция 1 · quantity",
            "$file\u0000garbage" to "JSON",
            "$file garbage" to "JSON",
        )
        for ((payload, expected) in invalid) {
            val error = runCatching { PortfolioImport.read(payload.encodeToByteArray()) }.exceptionOrNull()
            assertTrue("Expected $expected, got $error", error is IllegalArgumentException && expected in error.message.orEmpty())
        }
    }

    @Test fun sameFileDoesNotOverwriteChangesOrResurrectDeletedPurchases() {
        val input = PortfolioImport.read(file.encodeToByteArray())
        val rows = input.lotsFor("p")
        val original = Book(portfolios = listOf(Portfolio("p", "Main"), Portfolio("q", "Other")))
        val previous = original.withImportedLots(rows)
        val changed = previous.copy(lots = previous.lots.map {
            val edit = Stamp(2, "test")
            if (it.id == rows.first().id) it.copy(quantity = BigDecimal.ONE, stamp = edit)
            else it.copy(deleted = true, stamp = edit)
        })
        val reformatted = "\uFEFF" + file.replace("\n", "\r\n").replace("\"40\"", "\"40.0\"")
        val readAgain = PortfolioImport.read(reformatted.encodeToByteArray())
        assertEquals(changed, changed.withImportedLots(readAgain.lotsFor("p")))
        assertEquals(changed, original.withImportedLots(readAgain.lotsFor("p")).merge(changed))
        assertEquals(3, changed.withImportedLots(input.lotsFor("q")).activeLots.size)
    }

    @Test fun moexBondMarketUsesBondValuation() {
        val bonds = file.replace("\"shares\"", "\"bonds\"")
        val listing = PortfolioImport.read(bonds.encodeToByteArray()).positions.last().listing
        assertEquals(Category.BOND, listing.category)
        val mismatch = bonds.replace("\"market\":\"bonds\"", "\"market\":\"bonds\",\"category\":\"STOCK\"")
        val error = runCatching { PortfolioImport.read(mismatch.encodeToByteArray()) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException && "Позиция 2 · category" in error.message.orEmpty())
    }

    @Test fun unknownCostDoesNotPreventValuationAndNeverCountsAsZeroCost() {
        val lot = PortfolioImport.read(file.encodeToByteArray()).lotsFor("p").first()
        val book = Book(lots = listOf(lot))
        val empty = analyze(book, MarketCache(), Fx.USD)
        assertNull(lot.position(MarketCache()).amount)
        assertEquals(1, empty.unpricedLots)
        assertEquals(1, empty.missingValues)
        assertEquals(0, empty.purchaseEstimates)
        val quote = Quote(Money(BigDecimal("125"), Fx.USD), lot.purchased)
        val valued = analyze(book, MarketCache(quotes = mapOf(lot.listing.key to quote)), Fx.USD)
        assertEquals(BigDecimal("5000"), valued.gross)
        assertEquals(0, valued.missingValues)
        assertEquals(1, valued.unknownCosts)
        assertNull(valued.gainPercent)
    }
}
