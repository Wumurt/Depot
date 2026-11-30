package ru.depot.core

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.ext.DefaultHandler2
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.zip.ZipInputStream
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory

internal data class BrokerSheet(val name: String, val rows: List<BrokerRawRow>, val date1904: Boolean = false, val fromWorkbook: Boolean = true)
internal data class BrokerRawRow(val number: Int, val cells: List<String>)

internal object BrokerTables {
    const val maxBytes = 8 * 1024 * 1024
    private const val maxInflatedBytes = 32 * 1024 * 1024
    private const val maxArchiveParts = 256
    private const val maxSheets = 40
    private const val maxRows = 50_000
    private const val maxColumns = 512
    private const val maxCells = 300_000
    private const val maxCellLength = 32_767
    private const val maxXmlDepth = 64
    private const val maxExcelRow = 1_048_576
    private const val officeRels = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val strictOfficeRels = "http://purl.oclc.org/ooxml/officeDocument/relationships"
    private val spreadsheetEscape = Regex("_x([0-9A-Fa-f]{4})_")

    fun read(bytes: ByteArray): List<BrokerSheet> {
        require(bytes.size <= maxBytes) { "Отчёт брокера превышает 8 МБ" }
        require(bytes.isNotEmpty()) { "Файл отчёта пуст" }
        if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte() &&
            ((bytes[2] == 3.toByte() && bytes[3] == 4.toByte()) || (bytes[2] == 5.toByte() && bytes[3] == 6.toByte()))) {
            return readWorkbook(bytes)
        }
        return listOf(readCsv(bytes))
    }

    private fun readCsv(bytes: ByteArray): BrokerSheet {
        val hasBom = bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()
        val text = try {
            bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            require(!hasBom) { "Проверьте кодировку CSV. Поддерживаются UTF-8 и Windows-1251" }
            try {
                charset("windows-1251").newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                throw IllegalArgumentException("Проверьте кодировку CSV. Поддерживаются UTF-8 и Windows-1251")
            }
        }
        require(text.none { it.isISOControl() && it !in "\t\r\n" }) { "Ожидается отчёт в формате CSV или XLSX" }

        val delimiter = listOf(';', '\t', ',').maxBy { csvDelimiterScore(text, it) }
        val reader = CsvReader(text, delimiter)
        val budget = TableBudget()
        val rows = buildList {
            while (true) {
                val row = reader.nextRow() ?: break
                budget.add(row.cells.size)
                add(row)
            }
        }
        require(rows.any { row -> row.cells.any { it.isNotBlank() } }) { "Файл отчёта пуст" }
        return BrokerSheet("CSV", rows, fromWorkbook = false)
    }

    private fun csvDelimiterScore(text: String, delimiter: Char): Int {
        val reader = CsvReader(text, delimiter)
        val counts = IntArray(maxColumns + 1)
        val afterHeader = BooleanArray(maxColumns + 1)
        var previousHeaderWidth = 0
        for (sample in 0 until 96) {
            val row = try {
                reader.nextRow()
            } catch (_: IllegalArgumentException) {
                null
            } ?: break
            val width = row.cells.size
            if (width == 1 || row.cells.count { it.isNotBlank() } < 2) {
                previousHeaderWidth = 0
                continue
            }
            counts[width]++
            if (previousHeaderWidth == width) afterHeader[width] = true
            previousHeaderWidth = if (row.cells.count { cell -> cell.any(Char::isLetter) } >= 2) width else 0
        }
        return (2..maxColumns).filter { counts[it] > 0 }.maxOfOrNull { width ->
            (if (afterHeader[width]) 1_000_000 else 0) + counts[width] * 1_000 + width
        } ?: 0
    }

    private class CsvReader(private val text: String, private val delimiter: Char) {
        private var offset = 0
        private var line = 1

        fun nextRow(): BrokerRawRow? {
            if (offset == text.length) return null
            val startLine = line
            val cells = mutableListOf<String>()
            val cell = StringBuilder()
            var quoted = false
            var closedQuote = false

            fun finishCell() {
                require(cells.size < maxColumns) { "В строке $startLine больше $maxColumns столбцов" }
                cells.add(cell.toString())
                cell.setLength(0)
                closedQuote = false
            }

            while (offset < text.length) {
                val char = text[offset++]
                when {
                    char == '"' && quoted -> {
                        if (offset < text.length && text[offset] == '"') {
                            cell.append('"')
                            offset++
                        } else {
                            quoted = false
                            closedQuote = true
                        }
                    }
                    char == '\r' || char == '\n' -> {
                        val end = if (char == '\r' && offset < text.length && text[offset] == '\n') "\r\n" else char.toString()
                        if (end.length == 2) offset++
                        line++
                        if (quoted) cell.append(end) else {
                            finishCell()
                            return BrokerRawRow(startLine, cells)
                        }
                    }
                    quoted -> cell.append(char)
                    char == delimiter -> finishCell()
                    closedQuote -> require(char == ' ' || char == '\t') { "Проверьте кавычки в строке $startLine CSV" }
                    char == '"' && cell.isEmpty() -> quoted = true
                    else -> cell.append(char)
                }
                require(cell.length <= maxCellLength) { "Слишком длинная ячейка в строке $startLine CSV" }
            }
            require(!quoted) { "Не закрыта кавычка в строке $startLine CSV" }
            finishCell()
            return BrokerRawRow(startLine, cells)
        }
    }

    private class TableBudget {
        private var rows = 0
        private var cells = 0

        fun add(width: Int) {
            rows++
            cells += width
            require(rows <= maxRows) { "В отчёте больше $maxRows строк" }
            require(cells <= maxCells) { "В отчёте больше $maxCells ячеек" }
        }
    }

    private fun readWorkbook(bytes: ByteArray): List<BrokerSheet> {
        val parts = workbookParts(bytes)
        val workbookPath = if ("_rels/.rels" in parts) {
            val root = WorkbookRelationships().apply { parseXml(parts.getValue("_rels/.rels")) }
            root.relationships.values.firstOrNull { it.isType("officeDocument") }?.pathFrom("")
                ?: throw IllegalArgumentException("В файле XLSX не найдена книга")
        } else "xl/workbook.xml"

        fun part(path: String): ByteArray = parts[path] ?: throw IllegalArgumentException("В файле XLSX отсутствует часть книги")

        val workbook = Workbook().apply { parseXml(part(workbookPath)) }
        val folder = workbookPath.substringBeforeLast('/', "")
        val relsPath = listOf(folder, "_rels", workbookPath.substringAfterLast('/') + ".rels").filter(String::isNotEmpty).joinToString("/")
        val relationships = WorkbookRelationships().apply { parseXml(part(relsPath)) }.relationships
        val stringsPath = relationships.values.firstOrNull { it.isType("sharedStrings") }?.pathFrom(workbookPath)
        val strings = stringsPath?.let { path -> SharedStrings().apply { parseXml(part(path)) }.strings }.orEmpty()
        val budget = TableBudget()
        val sheets = workbook.sheets.mapNotNull { sheet ->
            val relationship = relationships[sheet.id] ?: throw IllegalArgumentException("В файле XLSX отсутствует описание листа «${sheet.name}»")
            if (!relationship.isType("worksheet")) return@mapNotNull null
            val path = relationship.pathFrom(workbookPath) ?: return@mapNotNull null
            val rows = Worksheet(budget, strings).apply { parseXml(part(path)) }.rows
            BrokerSheet(sheet.name, rows, workbook.date1904)
        }
        require(sheets.isNotEmpty()) { "В файле XLSX не найдены листы с таблицами" }
        return sheets
    }

    private fun workbookParts(bytes: ByteArray): Map<String, ByteArray> {
        val parts = mutableMapOf<String, ByteArray>()
        try {
            ZipInputStream(bytes.inputStream()).use { zip ->
                val buffer = ByteArray(8192)
                var totalBytes = 0
                var count = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    count++
                    require(count <= maxArchiveParts) { "В файле XLSX слишком много частей" }
                    val output = if (!entry.isDirectory && (entry.name.endsWith(".xml", true) || entry.name.endsWith(".rels", true))) {
                        ByteArrayOutputStream()
                    } else null
                    while (true) {
                        val read = zip.read(buffer)
                        if (read < 0) break
                        totalBytes += read
                        require(totalBytes <= maxInflatedBytes) { "Размер XLSX после распаковки превышает 32 МБ" }
                        output?.write(buffer, 0, read)
                    }
                    if (output != null) {
                        require(entry.name !in parts) { "В файле XLSX повторяется часть книги" }
                        parts[entry.name] = output.toByteArray()
                    }
                }
            }
        } catch (_: IOException) {
            throw IllegalArgumentException("Не удалось распаковать файл XLSX")
        }
        return parts
    }

    private data class WorkbookSheet(val id: String, val name: String)

    private class Workbook : XmlPart("workbook") {
        var date1904 = false
        val sheets = mutableListOf<WorkbookSheet>()

        override fun start(path: String, attributes: Attributes) {
            when (path) {
                "/workbook/workbookPr" -> date1904 = attributes.getValue("date1904") in setOf("1", "true")
                "/workbook/sheets/sheet" -> {
                    require(sheets.size < maxSheets) { "В файле XLSX больше $maxSheets листов" }
                    val id = attributes.getValue(officeRels, "id") ?: attributes.getValue(strictOfficeRels, "id")
                    val name = attributes.getValue("name")
                    require(!id.isNullOrBlank() && !name.isNullOrBlank()) { "Проверьте описание листа XLSX" }
                    sheets.add(WorkbookSheet(id, name))
                }
            }
        }
    }

    private data class Relationship(val type: String, val target: String, val external: Boolean) {
        fun isType(kind: String): Boolean = type == "$officeRels/$kind" || type == "$strictOfficeRels/$kind"

        fun pathFrom(source: String): String? {
            if (external) return null
            try {
                val targetUri = URI(target)
                require(!targetUri.isAbsolute && targetUri.rawAuthority == null && targetUri.rawQuery == null && targetUri.rawFragment == null)
                val base = source.substringBeforeLast('/', "")
                val path = targetUri.path
                val segments = mutableListOf<String>()
                for (segment in (if (path.startsWith('/')) path else "$base/$path").split('/')) {
                    when (segment) {
                        "", "." -> Unit
                        ".." -> {
                            require(segments.isNotEmpty())
                            segments.removeAt(segments.lastIndex)
                        }
                        else -> {
                            require(segment.none { it == '\\' || it.isISOControl() })
                            segments.add(segment)
                        }
                    }
                }
                require(segments.isNotEmpty())
                return segments.joinToString("/")
            } catch (_: URISyntaxException) {
                throw IllegalArgumentException("Проверьте путь к части книги XLSX")
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Проверьте путь к части книги XLSX")
            }
        }
    }

    private class WorkbookRelationships : XmlPart("Relationships") {
        val relationships = mutableMapOf<String, Relationship>()

        override fun start(path: String, attributes: Attributes) {
            if (path != "/Relationships/Relationship") return
            val id = attributes.getValue("Id")
            val type = attributes.getValue("Type")
            val target = attributes.getValue("Target")
            require(relationships.size < maxArchiveParts) { "В файле XLSX слишком много связей между частями" }
            require(!id.isNullOrEmpty() && id !in relationships && !type.isNullOrEmpty() && !target.isNullOrEmpty()) {
                "Проверьте связи между частями книги XLSX"
            }
            relationships[id] = Relationship(type, target, attributes.getValue("TargetMode").equals("External", ignoreCase = true))
        }
    }

    private class SharedStrings : XmlPart("sst") {
        val strings = mutableListOf<String>()
        private val text = StringBuilder()

        override fun start(path: String, attributes: Attributes) {
            if (path == "/sst/si") text.setLength(0)
        }

        override fun appendText(path: String, chars: CharArray, start: Int, count: Int) {
            if (path == "/sst/si/t" || path == "/sst/si/r/t") text.appendBounded(chars, start, count)
        }

        override fun finish(path: String) {
            if (path == "/sst/si") {
                require(strings.size < maxCells) { "В файле XLSX больше $maxCells общих строк" }
                strings.add(text.toString().decodeSpreadsheetEscapes())
            }
        }
    }

    private class Worksheet(private val budget: TableBudget, private val strings: List<String>) : XmlPart("worksheet") {
        companion object {
            private const val rowPath = "/worksheet/sheetData/row"
            private const val cellPath = "$rowPath/c"
        }

        val rows = mutableListOf<BrokerRawRow>()
        private var rowNumber = 0
        private var previousRowNumber = 0
        private var inferRowNumber = false
        private var rowCells = mutableListOf<String>()
        private var column = 0
        private var cellType = ""
        private val value = StringBuilder()
        private val inlineText = StringBuilder()

        override fun start(path: String, attributes: Attributes) {
            when (path) {
                rowPath -> {
                    val explicitNumber = attributes.getValue("r")
                    previousRowNumber = rowNumber
                    inferRowNumber = explicitNumber == null
                    val number = if (explicitNumber == null) rowNumber + 1 else explicitNumber.toIntOrNull() ?: 0
                    require(number in 1..maxExcelRow && number > rowNumber) { "Проверьте номер строки листа XLSX" }
                    rowNumber = number
                    rowCells = mutableListOf()
                }
                cellPath -> {
                    column = attributes.getValue("r")?.let(::columnNumber) ?: rowCells.size + 1
                    require(column in 1..maxColumns) { "В строке $rowNumber больше $maxColumns столбцов" }
                    require(column > rowCells.size) { "Проверьте порядок столбцов в строке $rowNumber XLSX" }
                    cellType = attributes.getValue("t").orEmpty()
                    value.setLength(0)
                    inlineText.setLength(0)
                }
            }
        }

        override fun appendText(path: String, chars: CharArray, start: Int, count: Int) {
            when (path) {
                "$cellPath/v" -> value.appendBounded(chars, start, count)
                "$cellPath/is/t", "$cellPath/is/r/t" -> inlineText.appendBounded(chars, start, count)
            }
        }

        override fun finish(path: String) {
            when (path) {
                cellPath -> {
                    val rawValue = value.toString()
                    val cell = when (cellType) {
                        "s" -> if (rawValue.isEmpty()) "" else rawValue.trim().toIntOrNull()?.let(strings::getOrNull)
                            ?: throw IllegalArgumentException("В строке $rowNumber XLSX не найдена общая строка")
                        "inlineStr" -> inlineText.toString().decodeSpreadsheetEscapes()
                        "str" -> rawValue.decodeSpreadsheetEscapes()
                        else -> rawValue
                    }
                    while (rowCells.size < column - 1) rowCells.add("")
                    rowCells.add(cell)
                }
                rowPath -> {
                    budget.add(rowCells.size)
                    rows.add(BrokerRawRow(rowNumber, rowCells))
                }
            }
        }

        private fun columnNumber(reference: String): Int {
            var column = 0
            var offset = 0
            while (offset < reference.length && reference[offset] in 'A'..'Z') {
                column = column * 26 + (reference[offset] - 'A' + 1)
                if (column > maxColumns) return column
                offset++
            }
            val number = reference.substring(offset).toIntOrNull() ?: 0
            val expected = if (inferRowNumber && rowCells.isEmpty()) number else rowNumber
            require(column > 0 && number == expected && number in previousRowNumber + 1..maxExcelRow) {
                "Проверьте адрес ячейки в строке $rowNumber XLSX"
            }
            rowNumber = expected
            return column
        }
    }

    private fun String.decodeSpreadsheetEscapes(): String = spreadsheetEscape.replace(this) {
        it.groupValues[1].toInt(16).toChar().toString()
    }

    private fun StringBuilder.appendBounded(chars: CharArray, start: Int, count: Int) {
        require(length + count <= maxCellLength) { "Слишком длинная ячейка в файле XLSX" }
        append(chars, start, count)
    }

    private abstract class XmlPart(private val root: String) : DefaultHandler2() {
        private var path = ""
        private var depth = 0

        fun parseXml(bytes: ByteArray) {
            try {
                val reader = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().xmlReader
                reader.setFeature("http://xml.org/sax/features/external-general-entities", false)
                reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                reader.setProperty("http://xml.org/sax/properties/lexical-handler", this)
                reader.contentHandler = this
                reader.entityResolver = this
                reader.errorHandler = this
                reader.parse(InputSource(bytes.inputStream()))
            } catch (_: SAXException) {
                throw IllegalArgumentException("Проверьте структуру XML в файле XLSX")
            } catch (_: ParserConfigurationException) {
                throw IllegalArgumentException("Не удалось безопасно прочитать XML в файле XLSX")
            } catch (_: IOException) {
                throw IllegalArgumentException("Не удалось прочитать XML в файле XLSX")
            }
        }

        final override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            depth++
            require(depth <= maxXmlDepth) { "Слишком большая вложенность XML в файле XLSX" }
            require(depth != 1 || localName == root) { "Проверьте структуру частей файла XLSX" }
            path += "/$localName"
            start(path, attributes)
        }

        final override fun endElement(uri: String, localName: String, qName: String) {
            finish(path)
            path = path.substringBeforeLast('/')
            depth--
        }

        final override fun characters(ch: CharArray, start: Int, length: Int) = appendText(path, ch, start, length)

        final override fun startDTD(name: String?, publicId: String?, systemId: String?) {
            throw IllegalArgumentException("В файле XLSX не допускаются объявления DTD")
        }

        final override fun resolveEntity(publicId: String?, systemId: String?): InputSource = rejectEntity()
        final override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource = rejectEntity()
        final override fun error(e: SAXParseException): Nothing = throw e
        final override fun fatalError(e: SAXParseException): Nothing = throw e

        private fun rejectEntity(): Nothing = throw IllegalArgumentException("В файле XLSX не допускаются внешние XML-сущности")

        open fun start(path: String, attributes: Attributes) = Unit
        open fun appendText(path: String, chars: CharArray, start: Int, count: Int) = Unit
        open fun finish(path: String) = Unit
    }
}
