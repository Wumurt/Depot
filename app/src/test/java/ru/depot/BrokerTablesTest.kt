package ru.depot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import ru.depot.core.BrokerRawRow
import ru.depot.core.BrokerTables
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BrokerTablesTest {
    @Test fun readsSemicolonCsvWithDecimalCommasAndQuotedRecords() {
        val csv = "\uFEFFОтчёт брокера\r\nТикер;Цена;Описание\r\n" +
            "SBER;123,45;\"ПАО \"\"Сбербанк\"\"; акция\r\nпервый выпуск\"\r\nVTBR;88,66;"

        val sheet = BrokerTables.read(csv.encodeToByteArray()).single()

        assertEquals(listOf(
            BrokerRawRow(1, listOf("Отчёт брокера")),
            BrokerRawRow(2, listOf("Тикер", "Цена", "Описание")),
            BrokerRawRow(3, listOf("SBER", "123,45", "ПАО \"Сбербанк\"; акция\r\nпервый выпуск")),
            BrokerRawRow(5, listOf("VTBR", "88,66", "")),
        ), sheet.rows)
        assertFalse(sheet.date1904)
    }

    @Test fun readsCommaCsvWithQuotedDecimalCommasAndUnquotedSemicolons() {
        val csv = "Тикер,Цена,Описание\nYDEX,\"42,01\",обыкновенная; акция\nSBER,\"123,45\",акция; рубли"

        val rows = BrokerTables.read(csv.encodeToByteArray()).single().rows

        assertEquals(listOf("YDEX", "42,01", "обыкновенная; акция"), rows[1].cells)
        assertEquals(listOf("SBER", "123,45", "акция; рубли"), rows[2].cells)
    }

    @Test fun readsWindows1251TabSeparatedText() {
        val csv = "Тикер\tЦена\rSBER\t123,45"

        val rows = BrokerTables.read(csv.toByteArray(charset("windows-1251"))).single().rows

        assertEquals(listOf(BrokerRawRow(1, listOf("Тикер", "Цена")), BrokerRawRow(2, listOf("SBER", "123,45"))), rows)
    }

    @Test fun rejectsUnterminatedCsvQuotes() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            BrokerTables.read("Тикер;Цена;Описание\nSBER;123,45;\"акция".encodeToByteArray())
        }

        assertTrue(error.message.orEmpty(), "кавыч" in error.message.orEmpty())
    }

    @Test fun readsWorkbookOrderNamesSparseCellsRichStringsAndCachedValues() {
        val bytes = workbook(
            firstSheet = """
                <row r="7" xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <c r="A7" t="s"><v>0</v></c>
                  <c r="C7" t="inlineStr"><is><r><t>Сбер</t></r><r><t xml:space="preserve"> банк</t></r></is></c>
                  <c r="D7"><f>1+2</f><v>7</v></c>
                  <c r="E7"><f>1+2</f></c>
                  <c r="F7" t="inlineStr"><is><t>_x005F_x0041_</t></is></c>
                </row>
                <row><c><v>45301</v></c></row>
            """,
            secondSheet = "<row r=\"3\"><c r=\"B3\" t=\"str\"><v>РУБ</v></c></row>",
            strings = "<si><r><t>Ти</t></r><rPh sb=\"0\" eb=\"2\"><t>игнор</t></rPh><r><t>кер</t></r></si>",
        )

        val sheets = BrokerTables.read(bytes)

        assertEquals(listOf("Сделки & обмен", "Остатки"), sheets.map { it.name })
        assertTrue(sheets.all { it.date1904 })
        assertEquals(listOf(
            BrokerRawRow(7, listOf("Тикер", "", "Сбер банк", "7", "", "_x0041_")),
            BrokerRawRow(8, listOf("45301")),
        ), sheets.first().rows)
        assertEquals(listOf(BrokerRawRow(3, listOf("", "РУБ"))), sheets.last().rows)
    }

    @Test fun infersMissingWorksheetRowNumberFromTheFirstCellReference() {
        val bytes = workbook(firstSheet = """
            <row><c r="B900"><v>12</v></c><c><v>24</v></c></row>
            <row><c><v>36</v></c></row>
        """)

        val rows = BrokerTables.read(bytes).first().rows

        assertEquals(listOf(BrokerRawRow(900, listOf("", "12", "24")), BrokerRawRow(901, listOf("36"))), rows)
    }

    @Test fun rejectsDtdInWorkbook() {
        val bytes = zip("xl/workbook.xml" to """
            <!DOCTYPE workbook [<!ENTITY label "Небезопасный лист">]>
            <workbook><sheets><sheet name="&label;"/></sheets></workbook>
        """.trimIndent())

        val error = assertThrows(IllegalArgumentException::class.java) { BrokerTables.read(bytes) }

        assertTrue(error.message.orEmpty(), "DTD" in error.message.orEmpty())
    }

    @Test fun rejectsOversizedInputAndExcessiveRowsOrColumns() {
        val tooWide = workbook(firstSheet = "<row><c r=\"XFD1\"><v>1</v></c></row>")
        val cases = listOf(
            ByteArray(8 * 1024 * 1024 + 1) to "8 МБ",
            "SBER;123,45\n".repeat(55_000).encodeToByteArray() to "строк",
            tooWide to "столбц",
        )

        for ((bytes, reason) in cases) {
            val error = assertThrows(IllegalArgumentException::class.java) { BrokerTables.read(bytes) }
            assertTrue(error.message.orEmpty(), reason in error.message.orEmpty())
        }
    }

    @Test fun boundsInflationEvenForPartsOutsideTheWorkbook() {
        val bytes = zip("large.bin" to "A".repeat(34 * 1024 * 1024))

        val error = assertThrows(IllegalArgumentException::class.java) { BrokerTables.read(bytes) }

        assertTrue(error.message.orEmpty(), "распак" in error.message.orEmpty())
    }

    private fun workbook(firstSheet: String, secondSheet: String = "", strings: String = ""): ByteArray {
        val main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val relationships = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        return zip(
            "xl/tables/data-b.xml" to "<worksheet xmlns=\"$main\"><sheetData>$secondSheet</sheetData></worksheet>",
            "xl/tables/data-a.xml" to "<worksheet xmlns=\"$main\"><sheetData>$firstSheet</sheetData></worksheet>",
            "xl/lookups.xml" to "<sst xmlns=\"$main\">$strings</sst>",
            "xl/workbook.xml" to """
                <workbook xmlns="$main" xmlns:r="$relationships">
                  <workbookPr date1904="1"/>
                  <sheets><sheet name="Сделки &amp; обмен" sheetId="1" r:id="anyA"/>
                  <sheet name="Остатки" sheetId="2" r:id="anyB"/></sheets>
                </workbook>
            """.trimIndent(),
            "xl/_rels/workbook.xml.rels" to """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="anyB" Type="$relationships/worksheet" Target="/xl/tables/data-b.xml"/>
                  <Relationship Id="anyA" Type="$relationships/worksheet" Target="tables/data-a.xml"/>
                  <Relationship Id="lookup" Type="$relationships/sharedStrings" Target="lookups.xml"/>
                  <Relationship Id="remote" Type="$relationships/externalLink" Target="https://example.invalid/file.xlsx" TargetMode="External"/>
                </Relationships>
            """.trimIndent(),
        )
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((path, content) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.encodeToByteArray())
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
