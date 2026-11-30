package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.time.LocalDate

class SyncTest {
    @Test fun compatibleChangesAndDeletionSurviveMergeAndRoundTrip() {
        val original = Book(portfolios = listOf(Portfolio("A", "Основной", Stamp(1, "a"))))
        val deleted = original.copy(portfolios = listOf(Portfolio("A", "Основной", Stamp(2, "a"), true)))
        val property = Property("B", "Авто", Category.CAR, Money("9000.50".toBigDecimal(), Fx.EUR),
            Money("123.45".toBigDecimal(), Fx.USD), LocalDate.parse("2023-05-03"), stamp = Stamp(2, "b"))
        val updated = original.copy(properties = listOf(property))
        val merged = deleted.merge(updated)
        assertEquals(merged, updated.merge(deleted))
        assertEquals(emptyList<Portfolio>(), merged.activePortfolios)
        assertEquals(listOf(property), merged.activeProperties)
        assertEquals(merged, Codec.book(Codec.encodeBook(merged)))
    }

    @Test fun anotherDeviceCannotResurrectAPreviouslyDeletedRecord() {
        val removed = Portfolio("id", "Home", Stamp(10, "A"), true)
        assertEquals(removed, Book(portfolios = listOf(removed))
            .merge(Book(portfolios = listOf(removed.copy(stamp = Stamp(9, "B"), deleted = false)))).portfolios.single())
    }

    @Test fun concurrentPurchaseRemainsVisibleIfPortfolioWasDeleted() {
        val listing = Listing("SBER", "Сбербанк", "", Fx.RUB)
        val removed = Portfolio("id", "Портфель", Stamp(4, "A"), true)
        val lot = Lot("lot", "id", listing, "1".toBigDecimal(), Money("20".toBigDecimal(), Fx.RUB),
            "0".toBigDecimal(), LocalDate.parse("2026-01-01"), null, stamp = Stamp(4, "B"))
        val book = Book(portfolios = listOf(removed)).merge(Book(lots = listOf(lot)))
        assertEquals("id", book.activePortfolios.single().id)
        assertEquals("lot", book.activeLots.single().id)
    }

    @Test fun aMergedBookCannotBeSerializedBeyondTheReadableSize() {
        val day = LocalDate.parse("2026-01-01")
        val first = Property("id", "Дом", Category.HOME, Money("1".toBigDecimal(), Fx.RUB),
            null, day, note = "x".repeat(1000))
        val oversized = Book(properties = List(12_000) { first.copy(id = "property-$it") })
        assertThrows(IllegalArgumentException::class.java) { Codec.encodeBook(oversized) }
    }

    @Test fun cloudEnvelopeIsAuthenticatedAndEncrypted() {
        val data = "личный баланс: 10000000".encodeToByteArray()
        val passphrase = "mist snow 1289 water"
        val encrypted = CloudCipher.encrypt(data, passphrase)
        assertFalse(encrypted.contentEquals(CloudCipher.encrypt(data, passphrase)))
        assertArrayEquals(data, CloudCipher.decrypt(encrypted, passphrase))
        assertThrows(Exception::class.java) { CloudCipher.decrypt(encrypted, "wrong password") }
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { CloudCipher.decrypt(encrypted, passphrase) }
    }

    @Test fun retriesConflictWithFreshVersionAndPreservesBothDevices() {
        val local = Book(portfolios = listOf(Portfolio("A", "Мой", Stamp(1, "a"))))
        val remote = Book(portfolios = listOf(Portfolio("B", "Второй", Stamp(1, "b"))))
        val phrase = "mist snow 1289 water"
        var reads = 0
        val storage = object : CloudRemote {
            override fun read(): CloudDocument? {
                reads++
                return if (reads == 1) null else CloudDocument(CloudCipher.encrypt(Codec.encodeBook(remote), phrase), "\"v2\"")
            }
            override fun write(bytes: ByteArray, previousTag: String?): Boolean {
                if (reads == 1) {
                    assertNull(previousTag)
                    return false
                }
                assertEquals("\"v2\"", previousTag)
                assertEquals(setOf("A", "B"), Codec.book(CloudCipher.decrypt(bytes, phrase)).activePortfolios.map { it.id }.toSet())
                return true
            }
        }
        assertEquals(listOf("A", "B"), synchronize(storage, local, phrase).portfolios.map { it.id })
        assertEquals(2, reads)
    }
}
