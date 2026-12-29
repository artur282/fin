package com.artur282.fin.data.local

import com.artur282.fin.data.api.ImportMappingDto
import com.artur282.fin.data.api.ImportMappingInferDto
import com.artur282.fin.data.api.ImportRowDto
import com.artur282.fin.data.db.TransactionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalImportsTest {

    private val threeRows = "Date,Amount,Payee,Description\n" +
        "2026-12-01,-12.50,Mercadona,Weekly groceries\n" +
        "2026-12-02,\"1.234,56\",ACME,Salary\n" +
        "2026-12-03,\"(9,99)\",Cafe,Coffee\n"

    @Test
    fun inferMappingDetectsSpanishHeadersAndDateOrder() {
        val content = "Fecha;Importe;Comercio;Concepto;Moneda\n" +
            "15/01/2026;-12,50;MERPAGO*TIENDA;Compra semanal;EUR\n" +
            "16/01/2026;-7,20;MERPAGO*TIENDA;Compra diaria;EUR\n"

        val result = LocalImports.inferMapping("bank.csv", content)

        assertEquals(
            ImportMappingInferDto(
                mapping = ImportMappingDto(
                    delimiter = ";",
                    dateColumn = "Fecha",
                    amountColumn = "Importe",
                    descriptionColumn = "Concepto",
                    counterpartyColumn = "Comercio",
                    currencyColumn = "Moneda",
                    externalIdColumn = null,
                    dateFormat = "%d/%m/%Y",
                    normalizeCounterparty = false,
                ),
                source = "rules",
                confidence = 92,
                columns = listOf("Fecha", "Importe", "Comercio", "Concepto", "Moneda"),
            ),
            result,
        )
    }

    @Test
    fun inferMappingDetectsPipeAndTabDelimitersAndEnglishAliases() {
        val pipe = "Transaction Date|Total|Narrative|Merchant|Reference\n" +
            "01/15/2026|-10.00|Coffee|Cafe|R1\n"
        val pipeResult = LocalImports.inferMapping("bank.csv", pipe)
        assertEquals(
            ImportMappingInferDto(
                mapping = ImportMappingDto(
                    delimiter = "|",
                    dateColumn = "Transaction Date",
                    amountColumn = "Total",
                    descriptionColumn = "Narrative",
                    counterpartyColumn = "Merchant",
                    currencyColumn = null,
                    externalIdColumn = "Reference",
                    dateFormat = "%m/%d/%Y",
                    normalizeCounterparty = false,
                ),
                source = "rules",
                confidence = 92,
                columns = listOf(
                    "Transaction Date",
                    "Total",
                    "Narrative",
                    "Merchant",
                    "Reference",
                ),
            ),
            pipeResult,
        )

        val tab = "booking date\tBetrag\tDesc\n2026-01-05\t-4,50\tSnack\n"
        val tabResult = LocalImports.inferMapping("bank.csv", tab)
        assertEquals(
            ImportMappingInferDto(
                mapping = ImportMappingDto(
                    delimiter = "\t",
                    dateColumn = "booking date",
                    amountColumn = "Betrag",
                    descriptionColumn = "Desc",
                    dateFormat = "%Y-%m-%d",
                ),
                source = "rules",
                confidence = 84,
                columns = listOf("booking date", "Betrag", "Desc"),
            ),
            tabResult,
        )
    }

    @Test
    fun inferMappingFallsBackWhenHeadersAreUnknown() {
        val content = "alpha,beta\n2026-01-10,-12.50\n"

        assertEquals(
            ImportMappingInferDto(
                mapping = ImportMappingDto(
                    delimiter = ",",
                    dateColumn = "alpha",
                    amountColumn = "beta",
                    dateFormat = "%Y-%m-%d",
                ),
                source = "rules",
                confidence = 20,
                columns = listOf("alpha", "beta"),
            ),
            LocalImports.inferMapping("bank.csv", content),
        )
    }

    @Test
    fun inferMappingDetectsEveryServerDateFormat() {
        assertEquals(
            "%d/%m/%Y",
            LocalImports.inferMapping("bank.csv", "Date,Amount\n01/02/2026,-1.00\n").mapping.dateFormat,
        )
        assertEquals(
            "%m/%d/%Y",
            LocalImports.inferMapping("bank.csv", "Date,Amount\n03/25/2026,-1.00\n").mapping.dateFormat,
        )
        assertEquals(
            "%Y%m%d",
            LocalImports.inferMapping("bank.csv", "Date,Amount\n20260325,-1.00\n").mapping.dateFormat,
        )
        assertEquals(
            "%d.%m.%Y",
            LocalImports.inferMapping("bank.csv", "Date,Amount\n25.03.2026,-1.00\n").mapping.dateFormat,
        )
        assertEquals(
            "%d-%m-%Y",
            LocalImports.inferMapping("bank.csv", "Date,Amount\n25-03-2026,-1.00\n").mapping.dateFormat,
        )
        assertEquals(
            "%Y/%m/%d",
            LocalImports.inferMapping("bank.csv", "Date,Amount\n2026/03/25,-1.00\n").mapping.dateFormat,
        )
    }

    @Test
    fun inferMappingRejectsEmptyContentNonCsvAndSingleColumn() {
        assertEquals(
            "CSV has no header row",
            failureMessage { LocalImports.inferMapping("bank.csv", "") },
        )
        assertEquals(
            "Only CSV files are supported on this device",
            failureMessage {
                LocalImports.inferMapping("bank.pdf", "Date,Amount\n2026-01-01,-1.00\n")
            },
        )
        assertEquals(
            "CSV needs at least date and amount columns",
            failureMessage { LocalImports.inferMapping("bank.csv", "alpha\n2026-01-01\n") },
        )
        assertEquals(
            "CSV is malformed",
            failureMessage {
                LocalImports.inferMapping("bank.csv", "Date,Amount\n\"2026-01-01,-1.00\n")
            },
        )
    }

    @Test
    fun previewParsesServerThreeRowsFixture() {
        val result = preview(
            threeRows,
            mapping(descriptionColumn = "Description", counterpartyColumn = "Payee"),
        )

        assertEquals(
            LocalImportPreview(
                rows = listOf(
                    ImportRowDto(
                        rowIndex = 1,
                        date = "2026-12-01",
                        amountMinor = -1250,
                        currency = "EUR",
                        counterparty = "Mercadona",
                        description = "Weekly groceries",
                        externalId = "934beaa79f8b04fe239eb00ef7cb9f6a",
                    ),
                    ImportRowDto(
                        rowIndex = 2,
                        date = "2026-12-02",
                        amountMinor = 123456,
                        currency = "EUR",
                        counterparty = "ACME",
                        description = "Salary",
                        externalId = "51bd1c1f35910dabb81abc99d178abe3",
                    ),
                    ImportRowDto(
                        rowIndex = 3,
                        date = "2026-12-03",
                        amountMinor = -999,
                        currency = "EUR",
                        counterparty = "Cafe",
                        description = "Coffee",
                        externalId = "070067df60475c217d616bd57310b65e",
                    ),
                ),
                rowsOk = 3,
                rowsError = 0,
                duplicates = 0,
            ),
            result,
        )
    }

    @Test
    fun previewStripsBomAndKeepsMissingDescriptionNull() {
        val result = preview(
            "\uFEFFDate,Amount,Description\n2026-12-01,-1.00,\n",
            mapping(descriptionColumn = "Description"),
        )

        assertEquals(
            LocalImportPreview(
                rows = listOf(
                    ImportRowDto(
                        rowIndex = 1,
                        date = "2026-12-01",
                        amountMinor = -100,
                        currency = "EUR",
                        description = null,
                        externalId = "cc07331fcf703b8bbc98e833ab2fa4e9",
                    ),
                ),
                rowsOk = 1,
                rowsError = 0,
                duplicates = 0,
            ),
            result,
        )
    }

    @Test
    fun previewParsesBankAmountFormats() {
        val cases = listOf(
            "12.50" to 1250L,
            "-12.50" to -1250L,
            "+3,20" to 320L,
            "1.234,56" to 123456L,
            "1,234.56" to 123456L,
            "1 234,56" to 123456L,
            "1\u00a0234,56" to 123456L,
            "1,234" to 123400L,
            "1,2" to 120L,
            ".50" to 50L,
            ",50" to 50L,
            "(9,99)" to -999L,
            "(1.234,56)" to -123456L,
            "12" to 1200L,
        )
        val content = "Date;Amount\n" + cases.mapIndexed { index, (raw, _) ->
            val day = (index + 1).toString().padStart(2, '0')
            "2026-01-$day;$raw"
        }.joinToString("\n") + "\n"

        val result = preview(content, mapping(delimiter = ";"))

        assertEquals(cases.size, result.rowsOk)
        assertEquals(0, result.rowsError)
        assertEquals(0, result.duplicates)
        assertEquals(cases.map { it.second }, result.rows.map { it.amountMinor })
        assertTrue(result.rows.all { it.error == null && it.currency == "EUR" })
    }

    @Test
    fun previewReportsInvalidAmountMessages() {
        val cases = listOf(
            "" to "amount is empty",
            "   " to "amount is empty",
            "abc" to "invalid amount: 'abc'",
            "0" to "amount must not be zero",
            "0.00" to "amount must not be zero",
            "(0,00)" to "amount must not be zero",
            "\$12.50" to "invalid amount: '\$12.50'",
            "12.345" to "amount has more than two decimal places",
            "(12,50" to "invalid amount: '(12,50'",
            ")" to "invalid amount: ')'",
            "1e5" to "invalid amount: '1e5'",
            "99999999999999999999" to "amount is out of range",
        )
        val content = "Date;Amount\n" + cases.joinToString("\n") {
            "2026-12-01;${it.first}"
        } + "\n"

        val result = preview(content, mapping(delimiter = ";"))

        assertEquals(0, result.rowsOk)
        assertEquals(cases.size, result.rowsError)
        assertEquals(0, result.duplicates)
        assertEquals(cases.map { it.second }, result.rows.map { it.error })
        assertEquals((1..cases.size).toList(), result.rows.map { it.rowIndex })
        assertTrue(
            result.rows.all {
                it.date == "2026-12-01" && it.amountMinor == null && it.currency == null
            },
        )
    }

    @Test
    fun previewReportsRowErrorsWithoutBlockingValidRows() {
        val content = "Date,Amount,Payee,Description\n" +
            "not-a-date,-10.00,Cafe,Coffee\n" +
            "2026-12-02,abc,Cafe,Coffee\n" +
            "2026-12-03,-3.50,Cafe,Snack\n"

        val result = preview(
            content,
            mapping(descriptionColumn = "Description", counterpartyColumn = "Payee"),
        )

        assertEquals(1, result.rowsOk)
        assertEquals(2, result.rowsError)
        assertEquals(0, result.duplicates)
        assertEquals(
            listOf(
                ImportRowDto(
                    rowIndex = 1,
                    error = "time data 'not-a-date' does not match format '%Y-%m-%d'",
                ),
                ImportRowDto(
                    rowIndex = 2,
                    date = "2026-12-02",
                    error = "invalid amount: 'abc'",
                ),
                ImportRowDto(
                    rowIndex = 3,
                    date = "2026-12-03",
                    amountMinor = -350,
                    currency = "EUR",
                    counterparty = "Cafe",
                    description = "Snack",
                    externalId = "35b59524484f02e86457c630fdbc8f41",
                ),
            ),
            result.rows,
        )
    }

    @Test
    fun previewValidatesCurrencyColumnAgainstAccountCurrency() {
        val content = "Date,Amount,Currency\n" +
            "2026-12-01,-1.00,usd\n" +
            "2026-12-02,-2.00,EUR\n" +
            "2026-12-03,-3.00,\n"

        val result = preview(content, mapping(currencyColumn = "Currency"))

        assertEquals(2, result.rowsOk)
        assertEquals(1, result.rowsError)
        assertEquals(0, result.duplicates)
        assertEquals(
            listOf(
                ImportRowDto(
                    rowIndex = 1,
                    date = "2026-12-01",
                    amountMinor = -100,
                    currency = "USD",
                    error = "currency USD does not match the account currency EUR",
                ),
                ImportRowDto(
                    rowIndex = 2,
                    date = "2026-12-02",
                    amountMinor = -200,
                    currency = "EUR",
                    externalId = "db46af5c766cb9382ee6db592a076a91",
                ),
                ImportRowDto(
                    rowIndex = 3,
                    date = "2026-12-03",
                    amountMinor = -300,
                    currency = "EUR",
                    externalId = "49c65ae33803e56d78b8d371a1c9daf0",
                ),
            ),
            result.rows,
        )
    }

    @Test
    fun previewTreatsOverlongCounterpartyAndExternalIdAsRowErrors() {
        val longPayee = "P".repeat(161)
        val longRef = "R".repeat(161)
        val content = "Date,Amount,Payee,Reference\n" +
            "2026-12-01,-1.00,$longPayee,ok\n" +
            "2026-12-02,-2.00,Cafe,$longRef\n" +
            "2026-12-03,-3.00,Shop,short\n"

        val result = preview(
            content,
            mapping(counterpartyColumn = "Payee", externalIdColumn = "Reference"),
        )

        assertEquals(1, result.rowsOk)
        assertEquals(2, result.rowsError)
        assertEquals(0, result.duplicates)
        assertEquals("counterparty is longer than 160 characters", result.rows[0].error)
        assertEquals(longPayee, result.rows[0].counterparty)
        assertEquals("ok", result.rows[0].externalId)
        assertEquals("external_id is longer than 160 characters", result.rows[1].error)
        assertEquals("Cafe", result.rows[1].counterparty)
        assertEquals(longRef, result.rows[1].externalId)
        assertEquals(
            ImportRowDto(
                rowIndex = 3,
                date = "2026-12-03",
                amountMinor = -300,
                currency = "EUR",
                counterparty = "Shop",
                externalId = "short",
            ),
            result.rows[2],
        )
    }

    @Test
    fun previewFlagsDuplicatesAgainstExistingTransactionsAndWithinThePreview() {
        val content = "Date,Amount,Payee,Description,Ref\n" +
            "2026-12-01,-5.00,Cafe,Coffee,R1\n" +
            "2026-12-01,-5.00,Cafe,Coffee,R1\n" +
            "2026-12-02,-6.00,Cafe,Tea,R2\n"

        val result = preview(
            content,
            mapping(
                descriptionColumn = "Description",
                counterpartyColumn = "Payee",
                externalIdColumn = "Ref",
            ),
        )

        assertEquals(3, result.rowsOk)
        assertEquals(0, result.rowsError)
        assertEquals(1, result.duplicates)
        assertEquals(listOf(false, true, false), result.rows.map { it.duplicate })
        assertEquals(listOf("R1", "R1", "R2"), result.rows.map { it.externalId })
    }

    @Test
    fun previewDuplicateCheckIgnoresSoftDeletedAndOtherAccountRows() {
        val existing = listOf(
            existingTx("t1", "bank-ref-1"),
            existingTx("t2", "bank-ref-9", deletedAt = "2026-12-02T00:00:00Z"),
            existingTx("t3", "other-ref", accountId = "another-account"),
            existingTx("t4", null),
        )
        val content = "Date,Amount,Payee,Description,Ref\n" +
            "2026-12-01,-7.50,Gym,Membership,bank-ref-1\n" +
            "2026-12-02,-2.00,Cafe,Coffee,bank-ref-2\n" +
            "2026-12-03,-4.00,Cafe,Coffee,bank-ref-9\n" +
            "2026-12-04,-4.00,Cafe,Coffee,other-ref\n"

        val result = preview(
            content,
            mapping(
                descriptionColumn = "Description",
                counterpartyColumn = "Payee",
                externalIdColumn = "Ref",
            ),
            existing = existing,
        )

        assertEquals(4, result.rowsOk)
        assertEquals(0, result.rowsError)
        assertEquals(1, result.duplicates)
        assertEquals(listOf(true, false, false, false), result.rows.map { it.duplicate })
    }

    @Test
    fun previewFlagsDerivedExternalIdDuplicatesAndSkipsErrorRows() {
        val content = "Date,Amount,Payee,Description\n" +
            "2026-12-01,-5.00,Cafe,Coffee\n" +
            "2026-12-01,-5.00,Cafe,Coffee\n" +
            "2026-12-01,-5.00,Cafe,Coffee\n"
        val derivedMapping = mapping(
            descriptionColumn = "Description",
            counterpartyColumn = "Payee",
        )

        val result = preview(content, derivedMapping)

        assertEquals(3, result.rowsOk)
        assertEquals(2, result.duplicates)
        assertEquals(listOf(false, true, true), result.rows.map { it.duplicate })
        assertEquals(
            List(3) { "5316716decb403d3eb07b1c55b1c247a" },
            result.rows.map { it.externalId },
        )

        val withErrorRow = "Date,Amount,Ref\nbad,-1.00,R1\n2026-12-01,-2.00,R1\n"
        val errorResult = preview(withErrorRow, mapping(externalIdColumn = "Ref"))
        assertEquals(1, errorResult.rowsOk)
        assertEquals(1, errorResult.rowsError)
        assertEquals(0, errorResult.duplicates)
        assertEquals(listOf(false, false), errorResult.rows.map { it.duplicate })

        val existingDerived = listOf(
            existingTx("t1", "5316716decb403d3eb07b1c55b1c247a"),
        )
        val againstExisting = preview(
            "Date,Amount,Payee,Description\n2026-12-01,-5.00,Cafe,Coffee\n",
            derivedMapping,
            existing = existingDerived,
        )
        assertEquals(1, againstExisting.duplicates)
        assertTrue(againstExisting.rows.single().duplicate)
    }

    @Test
    fun previewNormalizesCounterpartyOnlyWhenRequested() {
        val content = "date,amount,counterparty\n2026-01-10,-12.50,MERPAGO*TIENDA\n"
        val baseMapping = mapping(
            dateColumn = "date",
            amountColumn = "amount",
            counterpartyColumn = "counterparty",
        )

        val raw = preview(content, baseMapping)
        assertEquals(
            ImportRowDto(
                rowIndex = 1,
                date = "2026-01-10",
                amountMinor = -1250,
                currency = "EUR",
                counterparty = "MERPAGO*TIENDA",
                externalId = "59b2e3a69b614694a126275468cd8f97",
            ),
            raw.rows.single(),
        )

        val normalized = preview(content, baseMapping.copy(normalizeCounterparty = true))
        assertEquals(
            ImportRowDto(
                rowIndex = 1,
                date = "2026-01-10",
                amountMinor = -1250,
                currency = "EUR",
                counterparty = "Tienda",
                externalId = "cc87207e75c204eee63e850004f14f78",
            ),
            normalized.rows.single(),
        )
    }

    @Test
    fun previewAppliesCounterpartyNoiseRules() {
        val content = "date,amount,counterparty\n" +
            "2026-01-10,-1.00,PAYMENT TO ACME\n" +
            "2026-01-11,-2.00,visa*HOTEL SOL\n" +
            "2026-01-12,-3.00,Transferencia: Alquiler\n" +
            "2026-01-13,-4.00,merpago*tienda\n" +
            "2026-01-14,-5.00,---\n"

        val result = preview(
            content,
            mapping(
                dateColumn = "date",
                amountColumn = "amount",
                counterpartyColumn = "counterparty",
                normalizeCounterparty = true,
            ),
        )

        assertEquals(5, result.rowsOk)
        assertEquals(0, result.rowsError)
        assertEquals(
            listOf("Acme", "Hotel Sol", "Alquiler", "tienda", null),
            result.rows.map { it.counterparty },
        )
        assertEquals("b5f0deffeeefdd23d8f1b5aec0f993e4", result.rows[4].externalId)
    }

    @Test
    fun previewHonorsDelimiterAndSkipsBlankLines() {
        val semicolons = preview(
            "Date;Amount\n2026-12-01;1.234,56\n",
            mapping(delimiter = ";"),
        )
        assertEquals(1, semicolons.rowsOk)
        assertEquals(0, semicolons.rowsError)
        assertEquals(123456L, semicolons.rows.single().amountMinor)

        val tabs = preview(
            "Date\tAmount\n2026-12-01\t-1,50\n",
            mapping(delimiter = "\t"),
        )
        assertEquals(1, tabs.rowsOk)
        assertEquals(0, tabs.rowsError)
        assertEquals(-150L, tabs.rows.single().amountMinor)

        val blankLines = preview(
            "Date,Amount\n2026-12-01,-1.00\n\n2026-12-02,-2.00\n",
            mapping(),
        )
        assertEquals(2, blankLines.rowsOk)
        assertEquals(0, blankLines.rowsError)
        assertEquals(listOf(1, 2), blankLines.rows.map { it.rowIndex })
    }

    @Test
    fun previewRejectsWholeFileFailuresWithServerMessages() {
        val base = mapping()

        assertEquals(
            "Only CSV files are supported on this device",
            failureMessage { preview(threeRows, base, filename = "statement.pdf") },
        )
        assertEquals(
            "Only CSV files are supported on this device",
            failureMessage { preview(threeRows, base, filename = "statement.TXT") },
        )
        assertEquals(
            "CSV has no header row",
            failureMessage { preview("", base) },
        )
        assertEquals(
            "CSV is missing required columns",
            failureMessage {
                preview(
                    "Date,Amount\n2026-12-01,-1.00\n",
                    mapping(descriptionColumn = "Description", counterpartyColumn = "Payee"),
                )
            },
        )
        assertEquals(
            "CSV is malformed",
            failureMessage { preview("Date,Amount\n\"2026-12-01,-1.00\n", base) },
        )
        assertEquals(
            "CSV is malformed",
            failureMessage { preview("Date,Amount\n2026-12-01,\"-1.00\"x\n", base) },
        )
        assertEquals(
            "CSV is malformed",
            failureMessage { preview("\"Date,Amount\n2026-12-01,-1.00\n", base) },
        )
        assertEquals(
            "CSV field is too large",
            failureMessage {
                preview("Date,Amount\n2026-12-01," + "1".repeat(200_000) + "\n", base)
            },
        )
        assertEquals(
            "CSV is missing required columns",
            failureMessage { preview("Date;Amount\n2026-12-01;-1.00\n", base) },
        )
        assertEquals(
            "import is too large",
            failureMessage { preview("x".repeat(10 * 1024 * 1024 + 1), base) },
        )
    }

    @Test
    fun previewEnforcesThe5000RowLimit() {
        val acceptedRows = (1..5000).joinToString("\n") { "2026-12-01,-$it.00" }
        val accepted = preview("Date,Amount\n$acceptedRows\n", mapping())
        assertEquals(5000, accepted.rowsOk)
        assertEquals(0, accepted.rowsError)
        assertEquals(0, accepted.duplicates)
        assertEquals(5000, accepted.rows.size)

        val tooManyRows = (1..5001).joinToString("\n") { "2026-12-01,-$it.00" }
        assertEquals(
            "import is too large",
            failureMessage { preview("Date,Amount\n$tooManyRows\n", mapping()) },
        )
    }

    private fun preview(
        content: String,
        mapping: ImportMappingDto = defaultMapping(),
        currency: String = "EUR",
        existing: List<TransactionEntity> = emptyList(),
        filename: String = "statement.csv",
        accountId: String = ACCOUNT_ID,
    ): LocalImportPreview = LocalImports.preview(
        accountId = accountId,
        filename = filename,
        content = content,
        mapping = mapping,
        accountCurrency = currency,
        existing = existing,
    )

    private fun defaultMapping(): ImportMappingDto = mapping()

    private fun mapping(
        delimiter: String = ",",
        dateColumn: String = "Date",
        amountColumn: String = "Amount",
        descriptionColumn: String? = null,
        counterpartyColumn: String? = null,
        currencyColumn: String? = null,
        externalIdColumn: String? = null,
        dateFormat: String = "%Y-%m-%d",
        normalizeCounterparty: Boolean = false,
    ): ImportMappingDto = ImportMappingDto(
        delimiter = delimiter,
        dateColumn = dateColumn,
        amountColumn = amountColumn,
        descriptionColumn = descriptionColumn,
        counterpartyColumn = counterpartyColumn,
        currencyColumn = currencyColumn,
        externalIdColumn = externalIdColumn,
        dateFormat = dateFormat,
        normalizeCounterparty = normalizeCounterparty,
    )

    private fun existingTx(
        id: String,
        externalId: String?,
        accountId: String = ACCOUNT_ID,
        deletedAt: String? = null,
    ): TransactionEntity = TransactionEntity(
        id = id,
        accountId = accountId,
        date = "2026-12-01",
        amountMinor = -1,
        currency = "EUR",
        externalId = externalId,
        deletedAt = deletedAt,
    )

    private fun failureMessage(block: () -> Unit): String {
        val error = try {
            block()
            null
        } catch (caught: IllegalArgumentException) {
            caught
        }
        if (error == null) throw AssertionError("Expected IllegalArgumentException")
        return error.message ?: ""
    }

    private companion object {
        const val ACCOUNT_ID = "11111111-1111-1111-1111-111111111111"
    }
}
