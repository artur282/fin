package com.artur282.fin.data.local

import com.artur282.fin.data.api.ImportMappingDto
import com.artur282.fin.data.api.ImportMappingInferDto
import com.artur282.fin.data.api.ImportRowDto
import com.artur282.fin.data.db.TransactionEntity
import java.math.BigInteger
import java.security.MessageDigest
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

data class LocalImportPreview(
    val rows: List<ImportRowDto>,
    val rowsOk: Int,
    val rowsError: Int,
    val duplicates: Int,
)

/**
 * Local mirror of the server CSV import services (import_mapping.py,
 * csv_import.py and normalization.py). Rules only: there is no AI mapping
 * inference on the device. The parsing and row-validation rules match the
 * server preview/commit pipeline so the same file yields the same rows and
 * error strings locally and on the server.
 */
object LocalImports {

    private const val MAX_CONTENT_BYTES = 10 * 1024 * 1024
    private const val MAX_DATA_ROWS = 5000
    private const val MAX_INFER_ROWS = 6
    private const val CSV_FIELD_LIMIT = 131_072
    private const val MAX_COUNTERPARTY = 160
    private const val MAX_EXTERNAL_ID = 160
    private const val CSV_ONLY_MESSAGE = "Only CSV files are supported on this device"

    private val DATE_FORMATS = listOf(
        "%Y-%m-%d",
        "%d/%m/%Y",
        "%d-%m-%Y",
        "%d.%m.%Y",
        "%Y/%m/%d",
        "%m/%d/%Y",
        "%Y%m%d",
    )

    private val SYNONYMS: Map<String, Set<String>> = mapOf(
        "date" to setOf(
            "date",
            "fecha",
            "datum",
            "fecha valor",
            "transaction date",
            "booking date",
        ),
        "amount" to setOf("amount", "importe", "monto", "betrag", "total", "cantidad"),
        "description" to setOf(
            "description",
            "descripcion",
            "concepto",
            "details",
            "detail",
            "narrative",
            "memo",
            "purpose",
            "desc",
        ),
        "counterparty" to setOf(
            "counterparty",
            "merchant",
            "payee",
            "beneficiary",
            "beneficiario",
            "comercio",
            "recipient",
            "counterparty name",
        ),
        "currency" to setOf("currency", "moneda", "curr", "waehrung", "divisa"),
        "external_id" to setOf(
            "external id",
            "transaction id",
            "reference",
            "referencia",
            "fitid",
            "id",
        ),
    )

    private val PAYMENT_PREFIXES = listOf(
        "mercado pago",
        "card payment",
        "transferencia",
        "merpago",
        "paypal",
        "purchase",
        "payment to",
        "transfer",
        "mastercard",
        "compra",
        "payment",
        "visa",
        "debit",
        "sepa",
        "pos",
        "dd",
    )

    private const val EDGE_PUNCTUATION = " -*.,;:_#"

    /** Rule-based mapping inference (never AI), mirroring import_mapping.py. */
    fun inferMapping(filename: String, content: String): ImportMappingInferDto {
        requireCsvFilename(filename)
        val text = stripBom(content)
        val delimiter = detectDelimiter(text)
        val rows = parseSampleRows(text, delimiter, MAX_INFER_ROWS)
        val columns = rows[0]
        val inferred = rulesMapping(rows, delimiter)
        if (inferred != null) {
            return ImportMappingInferDto(
                mapping = inferred.first,
                source = "rules",
                confidence = inferred.second,
                columns = columns,
            )
        }
        if (columns.size < 2) {
            throw IllegalArgumentException("CSV needs at least date and amount columns")
        }
        val fallback = ImportMappingDto(
            delimiter = delimiter.toString(),
            dateColumn = columns[0],
            amountColumn = columns[1],
            dateFormat = DATE_FORMATS[0],
        )
        return ImportMappingInferDto(
            mapping = fallback,
            source = "rules",
            confidence = 20,
            columns = columns,
        )
    }

    /**
     * Parse the CSV with the given mapping, mirroring server preview semantics.
     * Whole-file failures throw IllegalArgumentException with server-matching
     * messages; row-level failures stay in [LocalImportPreview.rows].
     */
    fun preview(
        accountId: String,
        filename: String,
        content: String,
        mapping: ImportMappingDto,
        accountCurrency: String,
        existing: List<TransactionEntity>,
    ): LocalImportPreview {
        requireCsvFilename(filename)
        validateMapping(mapping)
        val bytes = content.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_CONTENT_BYTES) {
            throw IllegalArgumentException("import is too large")
        }

        val text = stripBom(content)
        val reader = StrictCsvReader(text, mapping.delimiter[0])
        val header = try {
            reader.nextRecord() ?: throw IllegalArgumentException("CSV has no header row")
        } catch (error: CsvFormatException) {
            throw IllegalArgumentException(csvErrorMessage(error))
        }
        val headerColumns = header.toSet()
        val missing = mappedColumns(mapping).filter { it !in headerColumns }
        if (missing.isNotEmpty()) {
            throw IllegalArgumentException("CSV is missing required columns")
        }

        val parsed = ArrayList<ParsedRow>()
        var rowIndex = 0
        try {
            while (true) {
                val record = reader.nextRecord() ?: break
                if (record.isEmpty()) continue
                rowIndex += 1
                if (rowIndex > MAX_DATA_ROWS) {
                    throw IllegalArgumentException("import is too large")
                }
                parsed.add(parseRow(rowIndex, cellsFor(header, record), mapping, accountCurrency))
            }
        } catch (error: CsvFormatException) {
            throw IllegalArgumentException(csvErrorMessage(error))
        }

        val seen = HashSet<String>()
        for (transaction in existing) {
            if (
                transaction.accountId == accountId &&
                transaction.deletedAt == null &&
                transaction.externalId != null
            ) {
                seen.add(transaction.externalId)
            }
        }
        var duplicates = 0
        val rows = ArrayList<ImportRowDto>(parsed.size)
        for (row in parsed) {
            var duplicate = false
            val externalId = row.externalId
            if (row.error == null && externalId != null) {
                duplicate = externalId in seen
                seen.add(externalId)
                if (duplicate) duplicates += 1
            }
            rows.add(
                ImportRowDto(
                    rowIndex = row.rowIndex,
                    date = row.date,
                    amountMinor = row.amountMinor,
                    currency = row.currency,
                    counterparty = row.counterparty,
                    description = row.description,
                    externalId = row.externalId,
                    duplicate = duplicate,
                    error = row.error,
                ),
            )
        }
        val rowsError = parsed.count { it.error != null }
        val rowsOk = parsed.size - rowsError
        return LocalImportPreview(
            rows = rows,
            rowsOk = rowsOk,
            rowsError = rowsError,
            duplicates = duplicates,
        )
    }

    // --- inference ---------------------------------------------------------

    private fun parseSampleRows(text: String, delimiter: Char, maxRows: Int): List<List<String>> {
        val reader = StrictCsvReader(text, delimiter)
        val rows = ArrayList<List<String>>()
        try {
            while (rows.size < maxRows) {
                val record = reader.nextRecord() ?: break
                if (record.isEmpty()) continue
                rows.add(record.map { it.trim() })
            }
        } catch (_: CsvFormatException) {
            throw IllegalArgumentException("CSV is malformed")
        }
        if (rows.isEmpty() || rows[0].isEmpty()) {
            throw IllegalArgumentException("CSV has no header row")
        }
        return rows
    }

    private fun detectDelimiter(content: String): Char {
        val line = content.lineSequence().firstOrNull { it.trim().isNotEmpty() } ?: ""
        val candidates = listOf(',', ';', '\t', '|')
        var best = candidates[0]
        var bestCount = line.count { it == best }
        for (candidate in candidates.drop(1)) {
            val count = line.count { it == candidate }
            if (count > bestCount) {
                best = candidate
                bestCount = count
            }
        }
        return if (bestCount > 0) best else ','
    }

    private fun rulesMapping(
        rows: List<List<String>>,
        delimiter: Char,
    ): Pair<ImportMappingDto, Int>? {
        val columns = rows[0]
        val used = HashSet<String>()
        val dateColumn = findColumn(columns, "date", used)
        if (dateColumn != null) used.add(dateColumn)
        val amountColumn = findColumn(columns, "amount", used)
        if (amountColumn != null) used.add(amountColumn)
        if (dateColumn == null || amountColumn == null) return null

        val descriptionColumn = findColumn(columns, "description", used)
        if (descriptionColumn != null) used.add(descriptionColumn)
        val counterpartyColumn = findColumn(columns, "counterparty", used)
        if (counterpartyColumn != null) used.add(counterpartyColumn)
        val currencyColumn = findColumn(columns, "currency", used)
        if (currencyColumn != null) used.add(currencyColumn)
        val externalIdColumn = findColumn(columns, "external_id", used)
        if (externalIdColumn != null) used.add(externalIdColumn)

        val dateIndex = columns.indexOf(dateColumn)
        val dateFormat = detectDateFormat(rows, dateIndex)
        val optional = listOf(
            descriptionColumn,
            counterpartyColumn,
            currencyColumn,
            externalIdColumn,
        )
        val optionalCount = optional.count { it != null }
        val confidence = minOf(99, 80 + optionalCount * 4)
        val mapping = ImportMappingDto(
            delimiter = delimiter.toString(),
            dateColumn = dateColumn,
            amountColumn = amountColumn,
            descriptionColumn = descriptionColumn,
            counterpartyColumn = counterpartyColumn,
            currencyColumn = currencyColumn,
            externalIdColumn = externalIdColumn,
            dateFormat = dateFormat,
            normalizeCounterparty = false,
        )
        return mapping to confidence
    }

    private fun detectDateFormat(rows: List<List<String>>, columnIndex: Int): String {
        val values = rows.drop(1).mapNotNull { row ->
            if (columnIndex < row.size) {
                row[columnIndex].trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
        }
        if (values.isEmpty()) return DATE_FORMATS[0]
        var bestFormat = DATE_FORMATS[0]
        var bestScore = -1
        for (candidate in DATE_FORMATS) {
            var score = 0
            for (value in values) {
                try {
                    parseDate(value, candidate)
                    score += 1
                } catch (_: IllegalArgumentException) {
                    // Candidate format does not match this sample value.
                }
            }
            if (score > bestScore) {
                bestFormat = candidate
                bestScore = score
            }
        }
        return bestFormat
    }

    private fun findColumn(columns: List<String>, field: String, used: Set<String>): String? {
        val synonyms = SYNONYMS[field] ?: return null
        for (column in columns) {
            if (column in used) continue
            val normalized = tokens(column).sorted().joinToString(" ")
            if (
                normalized in synonyms ||
                column.lowercase(Locale.ROOT).trim() in synonyms
            ) {
                return column
            }
        }
        for (column in columns) {
            if (column in used) continue
            val columnTokens = tokens(column)
            if (columnTokens.isEmpty()) continue
            if (synonyms.any { synonym -> tokens(synonym).any { it in columnTokens } }) {
                return column
            }
        }
        return null
    }

    private fun tokens(value: String): Set<String> {
        val lowered = value.lowercase(Locale.ROOT)
        val cleaned = buildString(lowered.length) {
            for (char in lowered) {
                append(if (char.isLetterOrDigit()) char else ' ')
            }
        }
        return cleaned.split(' ').filter { it.isNotEmpty() }.toSet()
    }

    // --- preview row parsing ----------------------------------------------

    private fun mappedColumns(mapping: ImportMappingDto): List<String> {
        val columns = ArrayList<String>()
        columns.add(mapping.dateColumn)
        columns.add(mapping.amountColumn)
        mapping.descriptionColumn?.let(columns::add)
        mapping.counterpartyColumn?.let(columns::add)
        mapping.currencyColumn?.let(columns::add)
        mapping.externalIdColumn?.let(columns::add)
        return columns.distinct()
    }

    private fun cellsFor(header: List<String>, record: List<String>): Map<String, String> {
        val cells = HashMap<String, String>()
        val paired = minOf(header.size, record.size)
        for (index in 0 until paired) {
            cells[header[index]] = record[index]
        }
        for (index in paired until header.size) {
            if (!cells.containsKey(header[index])) cells[header[index]] = ""
        }
        return cells
    }

    private fun parseRow(
        index: Int,
        cells: Map<String, String>,
        mapping: ImportMappingDto,
        accountCurrency: String,
    ): ParsedRow {
        var dateValue: String? = null
        var amountMinor: Long? = null
        var currency: String? = null
        var counterparty: String? = null
        var description: String? = null
        var externalId: String? = null
        try {
            val rawDate = (cells[mapping.dateColumn] ?: "").trim()
            val parsedDate = parseDate(rawDate, mapping.dateFormat).toString()
            dateValue = parsedDate
            val parsedAmount = parseAmount(cells[mapping.amountColumn] ?: "")
            amountMinor = parsedAmount
            if (mapping.currencyColumn != null) {
                currency = (cells[mapping.currencyColumn] ?: "")
                    .trim()
                    .uppercase(Locale.ROOT)
            }
            if (currency.isNullOrEmpty()) currency = accountCurrency
            if (currency != accountCurrency) {
                throw RowParseException(
                    "currency $currency does not match the account currency $accountCurrency",
                )
            }
            if (mapping.counterpartyColumn != null) {
                counterparty = (cells[mapping.counterpartyColumn] ?: "")
                    .trim()
                    .takeIf { it.isNotEmpty() }
                if (counterparty != null && mapping.normalizeCounterparty) {
                    counterparty = cleanCounterparty(counterparty)
                }
            }
            if (mapping.descriptionColumn != null) {
                description = (cells[mapping.descriptionColumn] ?: "")
                    .trim()
                    .takeIf { it.isNotEmpty() }
            }
            if (mapping.externalIdColumn != null) {
                externalId = (cells[mapping.externalIdColumn] ?: "")
                    .trim()
                    .takeIf { it.isNotEmpty() }
            }
            if (counterparty != null && codePointLength(counterparty) > MAX_COUNTERPARTY) {
                throw RowParseException("counterparty is longer than 160 characters")
            }
            if (externalId != null && codePointLength(externalId) > MAX_EXTERNAL_ID) {
                throw RowParseException("external_id is longer than 160 characters")
            }
            if (externalId == null) {
                externalId = deriveExternalId(parsedDate, parsedAmount, description, counterparty)
            }
        } catch (error: RowParseException) {
            return ParsedRow(
                rowIndex = index,
                date = dateValue,
                amountMinor = amountMinor,
                currency = currency,
                counterparty = counterparty,
                description = description,
                externalId = externalId,
                error = error.message,
            )
        }
        return ParsedRow(
            rowIndex = index,
            date = dateValue,
            amountMinor = amountMinor,
            currency = currency,
            counterparty = counterparty,
            description = description,
            externalId = externalId,
            error = null,
        )
    }

    private fun parseAmount(raw: String): Long {
        var text = buildString(raw.length) {
            for (char in raw) {
                if (!char.isWhitespace()) append(char)
            }
        }
        if (text.isEmpty()) throw RowParseException("amount is empty")

        var negative = false
        if (text.startsWith("(") || text.endsWith(")")) {
            if (!(text.startsWith("(") && text.endsWith(")"))) {
                throw RowParseException("invalid amount: ${pythonRepr(raw)}")
            }
            negative = true
            text = text.substring(1, text.length - 1)
        }
        if (text.startsWith("-")) {
            negative = true
            text = text.substring(1)
        } else if (text.startsWith("+")) {
            text = text.substring(1)
        }
        if (text.isEmpty()) throw RowParseException("invalid amount: ${pythonRepr(raw)}")

        val comma = text.lastIndexOf(',')
        val dot = text.lastIndexOf('.')
        val decimalSeparator: Char? = when {
            comma != -1 && dot != -1 -> if (comma > dot) ',' else '.'
            dot != -1 -> if (text.count { it == '.' } == 1) '.' else null
            comma != -1 -> {
                val trailing = text.length - comma - 1
                if (text.count { it == ',' } == 1 && trailing in 1..2) ',' else null
            }
            else -> null
        }

        val integerPart: String
        val fractional: String
        if (decimalSeparator == null) {
            integerPart = text.replace(",", "").replace(".", "")
            fractional = ""
        } else {
            val cut = text.lastIndexOf(decimalSeparator)
            integerPart = text.substring(0, cut).replace(",", "").replace(".", "")
            fractional = text.substring(cut + 1)
        }

        if (integerPart.isEmpty() && fractional.isEmpty()) {
            throw RowParseException("invalid amount: ${pythonRepr(raw)}")
        }
        if (integerPart.isNotEmpty() && !integerPart.all { it.isDigit() }) {
            throw RowParseException("invalid amount: ${pythonRepr(raw)}")
        }
        if (fractional.isNotEmpty() && !fractional.all { it.isDigit() }) {
            throw RowParseException("invalid amount: ${pythonRepr(raw)}")
        }
        if (fractional.length > 2) {
            throw RowParseException("amount has more than two decimal places")
        }

        val minorDigits = integerPart.ifEmpty { "0" } + fractional.padEnd(2, '0')
        val minorValue = try {
            BigInteger(minorDigits)
        } catch (_: NumberFormatException) {
            throw RowParseException("invalid amount: ${pythonRepr(raw)}")
        }
        if (minorValue == BigInteger.ZERO) {
            throw RowParseException("amount must not be zero")
        }
        if (minorValue.abs() > BigInteger.valueOf(Long.MAX_VALUE)) {
            throw RowParseException("amount is out of range")
        }
        val minor = minorValue.toLong()
        return if (negative) -minor else minor
    }

    private fun deriveExternalId(
        dateValue: String,
        amountMinor: Long,
        description: String?,
        counterparty: String?,
    ): String {
        val material = "$dateValue|$amountMinor|${description ?: ""}|${counterparty ?: ""}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8))
        val hex = buildString(digest.size * 2) {
            for (byte in digest) {
                val value = byte.toInt() and 0xff
                append(HEX_DIGITS[value ushr 4])
                append(HEX_DIGITS[value and 0x0f])
            }
        }
        return hex.substring(0, 32)
    }

    private const val HEX_DIGITS = "0123456789abcdef"

    // --- counterparty normalization (normalization.py) --------------------

    private fun cleanCounterparty(value: String?): String? {
        if (value == null) return null
        val cleaned = stripPaymentPrefixes(collapseWhitespace(value))
        if (cleaned.isEmpty()) return null
        val titled = if (isAllUpper(cleaned)) titleCase(cleaned) else cleaned
        return truncateCodePoints(titled, MAX_COUNTERPARTY)
    }

    private fun collapseWhitespace(value: String): String {
        val result = StringBuilder(value.length)
        var pendingSpace = false
        for (char in value) {
            if (char.isWhitespace()) {
                if (result.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    result.append(' ')
                    pendingSpace = false
                }
                result.append(char)
            }
        }
        return result.toString()
    }

    private fun stripPaymentPrefixes(value: String): String {
        var current = value
        var changed = true
        while (changed) {
            changed = false
            val lowered = current.lowercase(Locale.ROOT)
            for (prefix in PAYMENT_PREFIXES) {
                if (!lowered.startsWith(prefix)) continue
                val rest = current.substring(prefix.length)
                val first = rest.firstOrNull()
                if (first != '*' && first != ' ' && first != '-' && first != ':') continue
                val candidate = rest
                    .trimStart { it == ' ' || it == '*' || it == '-' || it == ':' }
                    .trim()
                if (candidate.isEmpty() || candidate.lowercase(Locale.ROOT) == lowered) continue
                current = candidate
                changed = true
                break
            }
        }
        return current.trim { it in EDGE_PUNCTUATION }
    }

    private fun isAllUpper(value: String): Boolean {
        var hasCased = false
        for (char in value) {
            if (char.isUpperCase() || char.isTitleCase()) hasCased = true
            if (char.isLowerCase()) return false
        }
        return hasCased
    }

    private fun titleCase(value: String): String {
        val result = StringBuilder(value.length)
        var previousCased = false
        for (char in value) {
            val cased = char.isUpperCase() || char.isLowerCase() || char.isTitleCase()
            if (!cased) {
                result.append(char)
                previousCased = false
            } else if (previousCased) {
                result.append(char.lowercaseChar())
                previousCased = true
            } else {
                result.append(char.titlecaseChar())
                previousCased = true
            }
        }
        return result.toString()
    }

    // --- dates (strptime subset used by imports) ---------------------------

    private fun parseDate(value: String, format: String): LocalDate {
        val pattern = StringBuilder("^")
        val directives = ArrayList<Char>()
        var index = 0
        while (index < format.length) {
            val char = format[index]
            if (char != '%') {
                if (char.isWhitespace()) {
                    pattern.append("\\s+")
                    while (index + 1 < format.length && format[index + 1].isWhitespace()) index += 1
                } else {
                    pattern.append(Regex.escape(char.toString()))
                }
                index += 1
                continue
            }
            if (index + 1 >= format.length) {
                throw RowParseException("'%' is a bad directive in format ${pythonRepr(format)}")
            }
            val directive = format[index + 1]
            when (directive) {
                'Y' -> {
                    pattern.append("([0-9]{4})")
                    directives.add(directive)
                }
                'y' -> {
                    pattern.append("([0-9]{2})")
                    directives.add(directive)
                }
                'm' -> {
                    pattern.append("(1[0-2]|0[1-9]|[1-9])")
                    directives.add(directive)
                }
                'd' -> {
                    pattern.append("(3[0-1]|[1-2][0-9]|0[1-9]|[1-9]| [1-9])")
                    directives.add(directive)
                }
                'H' -> {
                    pattern.append("(2[0-3]|[0-1][0-9]|[0-9])")
                    directives.add(directive)
                }
                'M' -> {
                    pattern.append("([0-5][0-9]|[0-9])")
                    directives.add(directive)
                }
                'S' -> {
                    pattern.append("(6[0-1]|[0-5][0-9]|[0-9])")
                    directives.add(directive)
                }
                '%' -> pattern.append("%")
                else -> throw RowParseException(
                    "'$directive' is a bad directive in format ${pythonRepr(format)}",
                )
            }
            index += 2
        }

        val match = Regex(pattern.toString()).find(value)
            ?: throw RowParseException(
                "time data ${pythonRepr(value)} does not match format ${pythonRepr(format)}",
            )
        val consumed = match.range.last + 1
        if (consumed != value.length) {
            throw RowParseException("unconverted data remains: ${value.substring(consumed)}")
        }

        var year = 1900
        var month = 1
        var day = 1
        for ((groupIndex, directive) in directives.withIndex()) {
            val group = match.groupValues[groupIndex + 1]
            when (directive) {
                'Y' -> year = group.toInt()
                'y' -> {
                    val short = group.toInt()
                    year = if (short >= 69) 1900 + short else 2000 + short
                }
                'm' -> month = group.trim().toInt()
                'd' -> day = group.trim().toInt()
                else -> Unit
            }
        }
        if (year < 1 || year > 9999) {
            throw RowParseException("year $year is out of range")
        }
        val monthLength = try {
            YearMonth.of(year, month).lengthOfMonth()
        } catch (_: RuntimeException) {
            throw RowParseException("month must be in 1..12")
        }
        if (day > monthLength) {
            throw RowParseException("day is out of range for month")
        }
        return try {
            LocalDate.of(year, month, day)
        } catch (_: RuntimeException) {
            throw RowParseException("day is out of range for month")
        }
    }

    // --- helpers -----------------------------------------------------------

    private fun requireCsvFilename(filename: String) {
        if (!filename.lowercase(Locale.ROOT).endsWith(".csv")) {
            throw IllegalArgumentException(CSV_ONLY_MESSAGE)
        }
    }

    private fun validateMapping(mapping: ImportMappingDto) {
        if (mapping.delimiter.length != 1) {
            throw IllegalArgumentException("request validation failed")
        }
        if (mapping.delimiter in setOf("\"", "\r", "\n")) {
            throw IllegalArgumentException("delimiter must be a printable separator")
        }
    }

    private fun stripBom(content: String): String = content.removePrefix("\uFEFF")

    private fun csvErrorMessage(error: CsvFormatException): String =
        if (error.fieldTooLarge) "CSV field is too large" else "CSV is malformed"

    private fun codePointLength(value: String): Int = value.codePointCount(0, value.length)

    private fun truncateCodePoints(value: String, max: Int): String {
        if (value.codePointCount(0, value.length) <= max) return value
        return value.substring(0, value.offsetByCodePoints(0, max))
    }

    private fun pythonRepr(value: String): String {
        val quote = if (value.contains('\'') && !value.contains('"')) '"' else '\''
        val result = StringBuilder(value.length + 2)
        result.append(quote)
        for (char in value) {
            when (char) {
                '\\' -> result.append("\\\\")
                quote -> result.append('\\').append(quote)
                '\n' -> result.append("\\n")
                '\r' -> result.append("\\r")
                '\t' -> result.append("\\t")
                else -> result.append(char)
            }
        }
        result.append(quote)
        return result.toString()
    }

    private class RowParseException(message: String) : IllegalArgumentException(message)

    private data class ParsedRow(
        val rowIndex: Int,
        val date: String? = null,
        val amountMinor: Long? = null,
        val currency: String? = null,
        val counterparty: String? = null,
        val description: String? = null,
        val externalId: String? = null,
        val error: String? = null,
    )

    // --- strict CSV reader (Python csv.reader, strict=True) ----------------

    private class CsvFormatException(
        message: String,
        val fieldTooLarge: Boolean = false,
    ) : Exception(message)

    private class StrictCsvReader(
        private val text: String,
        private val delimiter: Char,
    ) {
        private var position = 0

        /** Returns the next record, or null at end of input. Blank lines yield an empty record. */
        fun nextRecord(): List<String>? {
            if (position >= text.length) return null
            val fields = ArrayList<String>()
            val field = StringBuilder()
            var state = STATE_START
            var recordStarted = false

            fun appendFieldChar(char: Char) {
                field.append(char)
                if (field.length > CSV_FIELD_LIMIT) {
                    throw CsvFormatException(
                        "field larger than field limit ($CSV_FIELD_LIMIT)",
                        fieldTooLarge = true,
                    )
                }
            }

            fun finishField() {
                fields.add(field.toString())
                field.setLength(0)
            }

            while (true) {
                if (position >= text.length) {
                    return when (state) {
                        STATE_QUOTED -> throw CsvFormatException("unexpected end of data")
                        STATE_START -> {
                            if (!recordStarted) return null
                            finishField()
                            fields
                        }
                        else -> {
                            finishField()
                            fields
                        }
                    }
                }
                val char = text[position]
                if (char == '\u0000') throw CsvFormatException("line contains NUL")
                when (state) {
                    STATE_START -> when {
                        char == '"' -> {
                            state = STATE_QUOTED
                            recordStarted = true
                            position += 1
                        }
                        char == delimiter -> {
                            finishField()
                            recordStarted = true
                            position += 1
                        }
                        char == '\n' -> {
                            position += 1
                            if (recordStarted) finishField()
                            return if (recordStarted) fields else emptyList()
                        }
                        char == '\r' -> {
                            position += 1
                            if (position < text.length && text[position] == '\n') position += 1
                            if (recordStarted) finishField()
                            return if (recordStarted) fields else emptyList()
                        }
                        else -> {
                            appendFieldChar(char)
                            state = STATE_UNQUOTED
                            recordStarted = true
                            position += 1
                        }
                    }
                    STATE_UNQUOTED -> when (char) {
                        delimiter -> {
                            finishField()
                            state = STATE_START
                            position += 1
                        }
                        '\n' -> {
                            position += 1
                            finishField()
                            return fields
                        }
                        '\r' -> {
                            position += 1
                            if (position < text.length && text[position] == '\n') position += 1
                            finishField()
                            return fields
                        }
                        else -> {
                            appendFieldChar(char)
                            position += 1
                        }
                    }
                    STATE_QUOTED -> {
                        if (char == '"') {
                            if (position + 1 < text.length && text[position + 1] == '"') {
                                appendFieldChar('"')
                                position += 2
                            } else {
                                state = STATE_AFTER_QUOTE
                                position += 1
                            }
                        } else {
                            appendFieldChar(char)
                            position += 1
                        }
                    }
                    STATE_AFTER_QUOTE -> when (char) {
                        delimiter -> {
                            finishField()
                            state = STATE_START
                            position += 1
                        }
                        '\n' -> {
                            position += 1
                            finishField()
                            return fields
                        }
                        '\r' -> {
                            position += 1
                            if (position < text.length && text[position] == '\n') position += 1
                            finishField()
                            return fields
                        }
                        else -> throw CsvFormatException("'$delimiter' expected after '\"'")
                    }
                    else -> throw CsvFormatException("unexpected state")
                }
            }
        }

        private companion object {
            const val STATE_START = 0
            const val STATE_UNQUOTED = 1
            const val STATE_QUOTED = 2
            const val STATE_AFTER_QUOTE = 3
        }
    }
}
