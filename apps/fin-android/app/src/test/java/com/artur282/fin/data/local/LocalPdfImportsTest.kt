package com.artur282.fin.data.local

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.api.ImportMappingDto
import com.artur282.fin.data.api.ImportMappingInferDto
import com.artur282.fin.data.api.ImportRowDto
import com.artur282.fin.data.db.TransactionEntity
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * Local PDF imports: real text-table PDFs built with pdfbox-android under
 * Robolectric, plus fake page renderer/vision callbacks for the OCR fallback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class LocalPdfImportsTest {

    private val serverRows = listOf(
        listOf("Date", "Amount", "Payee", "Description"),
        listOf("2026-12-01", "-12.50", "Mercadona", "Weekly groceries"),
        listOf("2026-12-02", "1234.56", "ACME", "Salary"),
        listOf("2026-12-03", "-9.99", "Cafe", "Coffee"),
    )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        LocalPdfImports.init(context)
    }

    @Test
    fun isPdfMatchesExtensionIgnoringCase() {
        assertTrue(LocalPdfImports.isPdf("statement.pdf"))
        assertTrue(LocalPdfImports.isPdf("STATEMENT.PDF"))
        assertTrue(LocalPdfImports.isPdf("bank.statement.PdF"))
        assertFalse(LocalPdfImports.isPdf("statement.csv"))
        assertFalse(LocalPdfImports.isPdf("pdf"))
        assertFalse(LocalPdfImports.isPdf(""))
        assertFalse(LocalPdfImports.isPdf("statement.pdf.csv"))
    }

    @Test
    fun decodeBase64RoundTripAndStrictErrors() {
        assertEquals("hello", String(LocalPdfImports.decodeBase64("aGVsbG8=")))

        assertEquals(
            "content_base64 is not valid base64",
            failureMessage { LocalPdfImports.decodeBase64("not base64!!") },
        )
        assertEquals(
            "content_base64 is not valid base64",
            failureMessage { LocalPdfImports.decodeBase64("aGVsbG8") },
        )
        assertEquals(
            "content_base64 is not valid base64",
            failureMessage { LocalPdfImports.decodeBase64("aGVs bG8=") },
        )
        assertEquals(
            "content_base64 is not valid base64",
            failureMessage { LocalPdfImports.decodeBase64("data:application/pdf;base64,aGVsbG8=") },
        )
        assertEquals(
            "request validation failed",
            failureMessage { LocalPdfImports.decodeBase64("") },
        )
        assertEquals(
            "request validation failed",
            failureMessage { LocalPdfImports.decodeBase64("A".repeat(BASE64_CAP + 1)) },
        )
        assertEquals(
            "import is too large",
            failureMessage { LocalPdfImports.decodeBase64("A".repeat(BASE64_CAP)) },
        )
    }

    @Test
    fun extractTextCsvBuildsCanonicalCsvWithMappingDelimiter() {
        val pdf = tablePdf(serverRows)
        val mapping = mapping(descriptionColumn = "Description", counterpartyColumn = "Payee")

        val canonical = LocalPdfImports.extractTextCsv(pdf, mapping)

        assertEquals(
            "Date,Amount,Payee,Description\n" +
                "2026-12-01,-12.50,Mercadona,Weekly groceries\n" +
                "2026-12-02,1234.56,ACME,Salary\n" +
                "2026-12-03,-9.99,Cafe,Coffee\n",
            canonical,
        )

        val semicolons = LocalPdfImports.extractTextCsv(pdf, mapping.copy(delimiter = ";"))
        assertEquals(
            "Date;Amount;Payee;Description\n" +
                "2026-12-01;-12.50;Mercadona;Weekly groceries\n" +
                "2026-12-02;1234.56;ACME;Salary\n" +
                "2026-12-03;-9.99;Cafe;Coffee\n",
            semicolons,
        )
    }

    @Test
    fun extractTextCsvQuotesDelimitersAndQuotesInCells() {
        val pdf = tablePdf(
            listOf(
                listOf("Date", "Amount", "Payee", "Description"),
                listOf("2026-12-01", "-5.00", "Cafe", "Coffee, tea"),
                listOf("2026-12-02", "-6.00", "Bar", "Say \"hi\""),
            ),
        )
        val mapping = mapping(descriptionColumn = "Description", counterpartyColumn = "Payee")

        val canonical = LocalPdfImports.extractTextCsv(pdf, mapping)

        assertEquals(
            "Date,Amount,Payee,Description\n" +
                "2026-12-01,-5.00,Cafe,\"Coffee, tea\"\n" +
                "2026-12-02,-6.00,Bar,\"Say \"\"hi\"\"\"\n",
            canonical,
        )
    }

    @Test
    fun previewTextPdfMatchesServerRowsAndDuplicates() = runTest {
        val pdf = tablePdf(serverRows)
        val mapping = mapping(descriptionColumn = "Description", counterpartyColumn = "Payee")

        val preview = LocalPdfImports.preview(
            accountId = ACCOUNT_ID,
            filename = "statement.pdf",
            bytes = pdf,
            mapping = mapping,
            accountCurrency = "EUR",
            existing = emptyList(),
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
            preview,
        )

        val existing = listOf(
            transaction("t1", externalId = "934beaa79f8b04fe239eb00ef7cb9f6a"),
        )
        val withDuplicate = LocalPdfImports.preview(
            accountId = ACCOUNT_ID,
            filename = "statement.pdf",
            bytes = pdf,
            mapping = mapping,
            accountCurrency = "EUR",
            existing = existing,
        )
        assertEquals(3, withDuplicate.rowsOk)
        assertEquals(0, withDuplicate.rowsError)
        assertEquals(1, withDuplicate.duplicates)
        assertEquals(listOf(true, false, false), withDuplicate.rows.map { it.duplicate })

        val semicolons = LocalPdfImports.preview(
            accountId = ACCOUNT_ID,
            filename = "statement.pdf",
            bytes = pdf,
            mapping = mapping.copy(delimiter = ";"),
            accountCurrency = "EUR",
            existing = emptyList(),
        )
        assertEquals(3, semicolons.rowsOk)
        assertEquals(0, semicolons.rowsError)
    }

    @Test
    fun extractTextCsvReportsInvalidPdfEncryptedPdfAndCaps() {
        val mapping = mapping(descriptionColumn = "Description", counterpartyColumn = "Payee")

        val corrupt = "%PDF-1.4 not a pdf".toByteArray(Charsets.US_ASCII)
        val corruptError = failure {
            LocalPdfImports.extractTextCsv(corrupt, mapping)
        }
        assertEquals("PDF could not be read", corruptError.message)
        assertEquals("invalid_pdf", corruptError.reason)

        val emptyBytes = failure { LocalPdfImports.extractTextCsv(ByteArray(0), mapping) }
        assertEquals("PDF could not be read", emptyBytes.message)
        assertEquals("invalid_pdf", emptyBytes.reason)

        val encrypted = encryptedPdf(serverRows)
        val encryptedError = failure { LocalPdfImports.extractTextCsv(encrypted, mapping) }
        assertEquals("encrypted PDF is not supported", encryptedError.message)
        assertEquals("encrypted_pdf", encryptedError.reason)

        val tooManyPages = blankPdf(51)
        assertEquals(
            "PDF has too many pages",
            failureMessage { LocalPdfImports.extractTextCsv(tooManyPages, mapping) },
        )

        val headerOnly = tablePdf(listOf(listOf("Date", "Amount", "Payee", "Description")))
        assertEquals(
            "PDF table has no data rows",
            failureMessage { LocalPdfImports.extractTextCsv(headerOnly, mapping) },
        )

        val missingColumns = tablePdf(
            listOf(
                listOf("Date", "Amount", "Notes"),
                listOf("2026-12-01", "-5.00", "Coffee"),
            ),
        )
        val missingError = failure { LocalPdfImports.extractTextCsv(missingColumns, mapping) }
        assertEquals("PDF table does not contain the mapped columns", missingError.message)
        assertEquals(
            listOf("Description", "Payee"),
            missingError.details["missing"],
        )

        assertNull(LocalPdfImports.extractTextCsv(blankPdf(1), mapping))
        assertNull(LocalPdfImports.extractTextCsv(blankPdf(0), mapping))
    }

    @Test
    fun extractTextCsvEnforcesRowAndCellCaps() {
        val mapping = mapping()

        val manyRows = listOf(listOf("Header", "Value")) + List(1000) { listOf("1", "2") }
        val rowPdf = tablePdf(
            manyRows,
            pageWidth = 300f,
            pageHeight = 8300f,
            fontSize = 6f,
            rowHeight = 8f,
            columnSpacing = 120f,
        )
        val rowError = failure { LocalPdfImports.extractTextCsv(rowPdf, mapping) }
        assertEquals("PDF table has too many rows", rowError.message)
        assertEquals(1000, rowError.details["max_rows"])

        val manyCells = List(101) { List(101) { "H" } }
        val cellPdf = tablePdf(
            manyCells,
            pageWidth = 1700f,
            pageHeight = 1400f,
            fontSize = 6f,
            rowHeight = 12f,
            columnSpacing = 14f,
            startX = 20f,
        )
        val cellError = failure { LocalPdfImports.extractTextCsv(cellPdf, mapping) }
        assertEquals("PDF table has too many cells", cellError.message)
        assertEquals(10_000, cellError.details["max_cells"])
    }

    @Test
    fun previewRejectsWrongExtensionMappingAndOversizedBytes() = runTest {
        val pdf = tablePdf(serverRows)
        val mapping = mapping(descriptionColumn = "Description", counterpartyColumn = "Payee")

        assertEquals(
            "content_base64 is only supported for PDF files",
            suspendFailureMessage {
                LocalPdfImports.preview(
                    accountId = ACCOUNT_ID,
                    filename = "statement.txt",
                    bytes = pdf,
                    mapping = mapping,
                    accountCurrency = "EUR",
                    existing = emptyList(),
                )
            },
        )
        assertEquals(
            "request validation failed",
            suspendFailureMessage {
                LocalPdfImports.preview(
                    accountId = ACCOUNT_ID,
                    filename = "",
                    bytes = pdf,
                    mapping = mapping,
                    accountCurrency = "EUR",
                    existing = emptyList(),
                )
            },
        )
        assertEquals(
            "request validation failed",
            suspendFailureMessage {
                LocalPdfImports.preview(
                    accountId = ACCOUNT_ID,
                    filename = "statement.pdf",
                    bytes = pdf,
                    mapping = mapping.copy(delimiter = ""),
                    accountCurrency = "EUR",
                    existing = emptyList(),
                )
            },
        )
        assertEquals(
            "delimiter must be a printable separator",
            suspendFailureMessage {
                LocalPdfImports.preview(
                    accountId = ACCOUNT_ID,
                    filename = "statement.pdf",
                    bytes = pdf,
                    mapping = mapping.copy(delimiter = "\""),
                    accountCurrency = "EUR",
                    existing = emptyList(),
                )
            },
        )
        assertEquals(
            "import is too large",
            suspendFailureMessage {
                LocalPdfImports.preview(
                    accountId = ACCOUNT_ID,
                    filename = "statement.pdf",
                    bytes = ByteArray(10 * 1024 * 1024 + 1),
                    mapping = mapping,
                    accountCurrency = "EUR",
                    existing = emptyList(),
                )
            },
        )
        assertEquals(
            "PDF could not be read",
            suspendFailureMessage {
                LocalPdfImports.preview(
                    accountId = ACCOUNT_ID,
                    filename = "statement.pdf",
                    bytes = "%PDF-1.4 not a pdf".toByteArray(Charsets.US_ASCII),
                    mapping = mapping,
                    accountCurrency = "EUR",
                    existing = emptyList(),
                )
            },
        )
        assertEquals(
            "encrypted PDF is not supported",
            suspendFailureMessage {
                LocalPdfImports.preview(
                    accountId = ACCOUNT_ID,
                    filename = "statement.pdf",
                    bytes = encryptedPdf(serverRows),
                    mapping = mapping,
                    accountCurrency = "EUR",
                    existing = emptyList(),
                )
            },
        )
        // Missing mapped columns never falls back to OCR, even with OCR callbacks.
        val missingColumns = tablePdf(
            listOf(
                listOf("Date", "Amount", "Notes"),
                listOf("2026-12-01", "-5.00", "Coffee"),
            ),
        )
        val renderer = FakePdfPageRenderer(listOf(jpegBytes(1)))
        var visionCalls = 0
        assertEquals(
            "PDF table does not contain the mapped columns",
            suspendFailureMessage {
                LocalPdfImports.preview(
                    accountId = ACCOUNT_ID,
                    filename = "statement.pdf",
                    bytes = missingColumns,
                    mapping = mapping,
                    accountCurrency = "EUR",
                    existing = emptyList(),
                    renderer = renderer,
                    visionComplete = { _, _, _ ->
                        visionCalls += 1
                        ocrJson("Mercadona")
                    },
                )
            },
        )
        assertEquals(0, renderer.calls)
        assertEquals(0, visionCalls)
    }

    @Test
    fun inferMappingFromPdfTableUsesServerRules() {
        val pdf = tablePdf(
            listOf(
                listOf("Fecha", "Importe", "Comercio", "Concepto", "Moneda"),
                listOf("15/01/2026", "-12,50", "Tienda", "Compra semanal", "EUR"),
                listOf("16/01/2026", "-7,20", "Tienda", "Compra diaria", "EUR"),
            ),
            columnSpacing = 110f,
        )

        val result = LocalPdfImports.inferMapping(pdf)

        assertEquals(
            ImportMappingInferDto(
                mapping = ImportMappingDto(
                    delimiter = ",",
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

        val unknownHeaders = tablePdf(
            listOf(
                listOf("alpha", "beta"),
                listOf("2026-01-10", "-12.50"),
            ),
            columnSpacing = 120f,
        )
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
            LocalPdfImports.inferMapping(unknownHeaders),
        )

        val noTable = failure { LocalPdfImports.inferMapping(blankPdf(1)) }
        assertEquals(
            "PDF has no extractable table; AI mapping inference needs a text table",
            noTable.message,
        )
        assertEquals("no_table", noTable.reason)

        val corrupt = failure {
            LocalPdfImports.inferMapping("%PDF-1.4 not a pdf".toByteArray(Charsets.US_ASCII))
        }
        assertEquals("PDF could not be read", corrupt.message)
        assertEquals("invalid_pdf", corrupt.reason)

        val encrypted = failure { LocalPdfImports.inferMapping(encryptedPdf(serverRows)) }
        assertEquals("encrypted PDF is not supported", encrypted.message)
        assertEquals("encrypted_pdf", encrypted.reason)
    }

    @Test
    fun inferMappingReadsOnlyTheFirstThreePages() {
        val rows = listOf(
            listOf("Date", "Amount", "Payee", "Description"),
            listOf("2026-12-01", "-12.50", "Mercadona", "Groceries"),
        )
        val onSecondPage = LocalPdfImports.inferMapping(tablePdf(rows, beforePages = 1))
        assertEquals("rules", onSecondPage.source)
        assertEquals("Date", onSecondPage.mapping.dateColumn)
        assertEquals("Amount", onSecondPage.mapping.amountColumn)
        assertEquals("Payee", onSecondPage.mapping.counterpartyColumn)
        assertEquals("Description", onSecondPage.mapping.descriptionColumn)
        assertEquals("%Y-%m-%d", onSecondPage.mapping.dateFormat)
        assertEquals(88, onSecondPage.confidence)

        val onFourthPage = failure {
            LocalPdfImports.inferMapping(tablePdf(rows, beforePages = 3))
        }
        assertEquals(
            "PDF has no extractable table; AI mapping inference needs a text table",
            onFourthPage.message,
        )
        assertEquals("no_table", onFourthPage.reason)
    }

    @Test
    fun androidPdfPageRendererRejectsEmptyBytes() {
        val renderer = AndroidPdfPageRenderer(
            ApplicationProvider.getApplicationContext<Application>(),
        )
        val error = failure { renderer.renderPages(ByteArray(0), 10) }
        assertEquals("PDF could not be read", error.message)
        assertEquals("invalid_pdf", error.reason)
    }

    @Test
    fun previewScannedPdfRunsOcrPerPageAndBuildsCanonicalRows() = runTest {
        val pdf = blankPdf(2)
        val images = listOf(jpegBytes(1), jpegBytes(2))
        val renderer = FakePdfPageRenderer(images)
        val vision = RecordingVision { index, _ ->
            if (index == 0) {
                ocrJson("Mercadona", date = "2026-01-15", amountMinor = 1250)
            } else {
                ocrJson("Cafe", date = "2026-01-16", amountMinor = 350)
            }
        }
        val mapping = mapping(descriptionColumn = "Description", counterpartyColumn = "Payee")
        var capturedBytes: ByteArray? = null

        val preview = LocalPdfImports.preview(
            accountId = ACCOUNT_ID,
            filename = "scanned.pdf",
            bytes = pdf,
            mapping = mapping,
            accountCurrency = "EUR",
            existing = emptyList(),
            renderer = renderer,
            visionComplete = { system, user, image ->
                capturedBytes = pdf
                vision.complete(system, user, image)
            },
        )

        assertEquals(1, renderer.calls)
        assertEquals(10, renderer.lastMaxPages ?: -1)
        assertTrue(renderer.lastBytes!!.contentEquals(pdf))
        assertTrue(capturedBytes!!.contentEquals(pdf))
        assertEquals(2, vision.calls.size)
        assertEquals(LocalAiPrompts.OCR_SYSTEM, vision.calls[0].first)
        assertEquals(LocalAiPrompts.OCR_USER, vision.calls[0].second)
        assertTrue(
            Base64.getDecoder().decode(vision.calls[0].third).contentEquals(images[0]),
        )
        assertTrue(
            Base64.getDecoder().decode(vision.calls[1].third).contentEquals(images[1]),
        )

        assertEquals(2, preview.rowsOk)
        assertEquals(0, preview.rowsError)
        assertEquals(0, preview.duplicates)
        assertEquals(2, preview.rows.size)
        val first = preview.rows[0]
        assertEquals(1, first.rowIndex)
        assertEquals("2026-01-15", first.date)
        assertEquals(1250L, first.amountMinor)
        assertEquals("EUR", first.currency)
        assertEquals("Mercadona", first.counterparty)
        assertNull(first.description)
        assertNotNull(first.externalId)
        assertNull(first.error)
        val second = preview.rows[1]
        assertEquals("2026-01-16", second.date)
        assertEquals(350L, second.amountMinor)
        assertEquals("Cafe", second.counterparty)

        val existing = listOf(transaction("t1", externalId = first.externalId))
        val duplicateVision = RecordingVision { index, _ ->
            if (index == 0) {
                ocrJson("Mercadona", date = "2026-01-15", amountMinor = 1250)
            } else {
                ocrJson("Cafe", date = "2026-01-16", amountMinor = 350)
            }
        }
        val duplicatePreview = LocalPdfImports.preview(
            accountId = ACCOUNT_ID,
            filename = "scanned.pdf",
            bytes = pdf,
            mapping = mapping,
            accountCurrency = "EUR",
            existing = existing,
            renderer = renderer,
            visionComplete = { system, user, image ->
                duplicateVision.complete(system, user, image)
            },
        )
        assertEquals(2, duplicatePreview.rowsOk)
        assertEquals(1, duplicatePreview.duplicates)
        assertEquals(listOf(true, false), duplicatePreview.rows.map { it.duplicate })
    }

    @Test
    fun previewScannedPdfRespectsMappingDateFormatDelimiterAndColumns() = runTest {
        val renderer = FakePdfPageRenderer(listOf(jpegBytes(1)))
        val mapping = mapping(
            delimiter = ";",
            dateFormat = "%d/%m/%Y",
            counterpartyColumn = null,
            descriptionColumn = "Description",
        )

        val preview = LocalPdfImports.preview(
            accountId = ACCOUNT_ID,
            filename = "scanned.pdf",
            bytes = blankPdf(1),
            mapping = mapping,
            accountCurrency = "EUR",
            existing = emptyList(),
            renderer = renderer,
            visionComplete = { _, _, _ -> ocrJson("Mock Merchant") },
        )

        assertEquals(1, preview.rowsOk)
        assertEquals(0, preview.rowsError)
        val row = preview.rows.single()
        assertEquals("2026-01-15", row.date)
        assertEquals(1250L, row.amountMinor)
        assertEquals("EUR", row.currency)
        assertEquals("Mock Merchant", row.description)
        assertNull(row.counterparty)
    }

    @Test
    fun previewScannedPdfWithoutProviderOrRendererIsTyped() = runTest {
        val pdf = blankPdf(1)
        val renderer = FakePdfPageRenderer(listOf(jpegBytes(1)))
        val noCallback = suspendFailure {
            LocalPdfImports.preview(
                accountId = ACCOUNT_ID,
                filename = "scanned.pdf",
                bytes = pdf,
                mapping = mapping(),
                accountCurrency = "EUR",
                existing = emptyList(),
                renderer = renderer,
                visionComplete = null,
            )
        }
        assertEquals("no vision-capable AI provider is configured", noCallback.message)
        assertEquals("no_vision_provider", noCallback.reason)
        assertEquals(0, renderer.calls)

        val nullResult = suspendFailure {
            LocalPdfImports.preview(
                accountId = ACCOUNT_ID,
                filename = "scanned.pdf",
                bytes = pdf,
                mapping = mapping(),
                accountCurrency = "EUR",
                existing = emptyList(),
                renderer = renderer,
                visionComplete = { _, _, _ -> null },
            )
        }
        assertEquals("no vision-capable AI provider is configured", nullResult.message)
        assertEquals("no_vision_provider", nullResult.reason)

        val noRenderer = suspendFailure {
            LocalPdfImports.preview(
                accountId = ACCOUNT_ID,
                filename = "scanned.pdf",
                bytes = pdf,
                mapping = mapping(),
                accountCurrency = "EUR",
                existing = emptyList(),
                renderer = null,
                visionComplete = { _, _, _ -> ocrJson("Mercadona") },
            )
        }
        assertEquals("PDF page renderer is not available", noRenderer.message)

        val zeroPagesNoProvider = suspendFailure {
            LocalPdfImports.preview(
                accountId = ACCOUNT_ID,
                filename = "blank.pdf",
                bytes = blankPdf(0),
                mapping = mapping(),
                accountCurrency = "EUR",
                existing = emptyList(),
                renderer = FakePdfPageRenderer(emptyList()),
                visionComplete = null,
            )
        }
        assertEquals(
            "no vision-capable AI provider is configured",
            zeroPagesNoProvider.message,
        )

        val zeroPages = suspendFailure {
            LocalPdfImports.preview(
                accountId = ACCOUNT_ID,
                filename = "blank.pdf",
                bytes = blankPdf(0),
                mapping = mapping(),
                accountCurrency = "EUR",
                existing = emptyList(),
                renderer = FakePdfPageRenderer(emptyList()),
                visionComplete = { _, _, _ -> ocrJson("Mercadona") },
            )
        }
        assertEquals("PDF has no pages to OCR", zeroPages.message)

        val emptyRender = suspendFailure {
            LocalPdfImports.preview(
                accountId = ACCOUNT_ID,
                filename = "scanned.pdf",
                bytes = pdf,
                mapping = mapping(),
                accountCurrency = "EUR",
                existing = emptyList(),
                renderer = FakePdfPageRenderer(emptyList()),
                visionComplete = { _, _, _ -> ocrJson("Mercadona") },
            )
        }
        assertEquals("PDF has no pages to OCR", emptyRender.message)
    }

    @Test
    fun previewScannedPdfCapsOcrPagesAtTen() = runTest {
        val renderer = FakePdfPageRenderer(List(12) { jpegBytes(it + 1) })
        val vision = RecordingVision { _, _ -> ocrJson("Mercadona") }

        val preview = LocalPdfImports.preview(
            accountId = ACCOUNT_ID,
            filename = "scanned.pdf",
            bytes = blankPdf(12),
            mapping = mapping(),
            accountCurrency = "EUR",
            existing = emptyList(),
            renderer = renderer,
            visionComplete = { system, user, image -> vision.complete(system, user, image) },
        )

        assertEquals(10, renderer.lastMaxPages)
        assertEquals(10, vision.calls.size)
        assertEquals(10, preview.rows.size)
        assertEquals(10, preview.rowsOk)
        assertEquals(0, preview.rowsError)
        assertEquals(9, preview.duplicates)
        assertEquals(listOf(false) + List(9) { true }, preview.rows.map { it.duplicate })
    }

    @Test
    fun previewScannedPdfValidatesRenderedImagesAndOcrResponse() = runTest {
        val pdf = blankPdf(1)
        val mapping = mapping()

        val invalidResponse = suspendFailure {
            LocalPdfImports.preview(
                accountId = ACCOUNT_ID,
                filename = "scanned.pdf",
                bytes = pdf,
                mapping = mapping,
                accountCurrency = "EUR",
                existing = emptyList(),
                renderer = FakePdfPageRenderer(listOf(jpegBytes(1))),
                visionComplete = { _, _, _ -> """{"merchant":""}""" },
            )
        }
        assertEquals("the AI provider returned an invalid receipt", invalidResponse.message)

        val oversizedImage = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) +
            ByteArray(5 * 1024 * 1024)
        val tooLarge = suspendFailure {
            LocalPdfImports.preview(
                accountId = ACCOUNT_ID,
                filename = "scanned.pdf",
                bytes = pdf,
                mapping = mapping,
                accountCurrency = "EUR",
                existing = emptyList(),
                renderer = FakePdfPageRenderer(listOf(oversizedImage)),
                visionComplete = { _, _, _ -> ocrJson("Mercadona") },
            )
        }
        assertEquals("image is too large", tooLarge.message)

        val notImage = suspendFailure {
            LocalPdfImports.preview(
                accountId = ACCOUNT_ID,
                filename = "scanned.pdf",
                bytes = pdf,
                mapping = mapping,
                accountCurrency = "EUR",
                existing = emptyList(),
                renderer = FakePdfPageRenderer(listOf("not an image".toByteArray())),
                visionComplete = { _, _, _ -> ocrJson("Mercadona") },
            )
        }
        assertEquals("unsupported image type", notImage.message)
    }

    // --- fixtures ----------------------------------------------------------

    private fun tablePdf(
        rows: List<List<String>>,
        pageWidth: Float = 600f,
        pageHeight: Float = 800f,
        fontSize: Float = 10f,
        rowHeight: Float = 16f,
        columnSpacing: Float = 110f,
        startX: Float = 30f,
        beforePages: Int = 0,
        afterPages: Int = 0,
    ): ByteArray {
        val document = PDDocument()
        try {
            repeat(beforePages) { document.addPage(PDPage(PDRectangle(pageWidth, pageHeight))) }
            val page = PDPage(PDRectangle(pageWidth, pageHeight))
            document.addPage(page)
            PDPageContentStream(document, page).use { content ->
                var y = pageHeight - 30f
                for (row in rows) {
                    for ((index, cell) in row.withIndex()) {
                        if (cell.isEmpty()) continue
                        content.beginText()
                        content.setFont(PDType1Font.HELVETICA, fontSize)
                        content.newLineAtOffset(startX + index * columnSpacing, y)
                        content.showText(cell)
                        content.endText()
                    }
                    y -= rowHeight
                }
            }
            repeat(afterPages) { document.addPage(PDPage(PDRectangle(pageWidth, pageHeight))) }
            return save(document)
        } finally {
            document.close()
        }
    }

    private fun blankPdf(pages: Int): ByteArray {
        val document = PDDocument()
        try {
            repeat(pages) { document.addPage(PDPage(PDRectangle(600f, 800f))) }
            return save(document)
        } finally {
            document.close()
        }
    }

    private fun encryptedPdf(rows: List<List<String>>): ByteArray {
        val document = PDDocument()
        try {
            val page = PDPage(PDRectangle(600f, 800f))
            document.addPage(page)
            PDPageContentStream(document, page).use { content ->
                var y = 760f
                for (row in rows) {
                    for ((index, cell) in row.withIndex()) {
                        content.beginText()
                        content.setFont(PDType1Font.HELVETICA, 10f)
                        content.newLineAtOffset(30f + index * 110f, y)
                        content.showText(cell)
                        content.endText()
                    }
                    y -= 16f
                }
            }
            val policy = StandardProtectionPolicy(
                "owner-secret",
                "user-secret",
                AccessPermission(),
            )
            policy.encryptionKeyLength = 128
            document.protect(policy)
            return save(document)
        } finally {
            document.close()
        }
    }

    private fun save(document: PDDocument): ByteArray {
        val output = ByteArrayOutputStream()
        document.save(output)
        return output.toByteArray()
    }

    private fun jpegBytes(marker: Int): ByteArray = byteArrayOf(
        0xFF.toByte(),
        0xD8.toByte(),
        0xFF.toByte(),
        0xE0.toByte(),
        marker.toByte(),
        0x00.toByte(),
    )

    private fun ocrJson(
        merchant: String,
        date: String = "2026-01-15",
        amountMinor: Long = 1250,
        currency: String = "EUR",
        direction: String = "expense",
    ): String = """{"merchant":"$merchant","date":"$date","amount_minor":$amountMinor,""" +
        """"currency":"$currency","direction":"$direction"}"""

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

    private fun transaction(
        id: String,
        externalId: String?,
        accountId: String = ACCOUNT_ID,
        deletedAt: String? = null,
    ): TransactionEntity = TransactionEntity(
        id = id,
        accountId = accountId,
        date = "2026-12-01",
        amountMinor = -1250,
        currency = "EUR",
        externalId = externalId,
        deletedAt = deletedAt,
    )

    private class FakePdfPageRenderer(
        private val images: List<ByteArray>,
    ) : PdfPageRenderer {
        var calls = 0
        var lastBytes: ByteArray? = null
        var lastMaxPages: Int? = null

        override fun renderPages(bytes: ByteArray, maxPages: Int): List<ByteArray> {
            calls += 1
            lastBytes = bytes
            lastMaxPages = maxPages
            return images.take(maxPages.coerceAtLeast(0))
        }
    }

    private class RecordingVision(
        private val responder: (Int, String) -> String?,
    ) {
        val calls = ArrayList<Triple<String, String, String>>()

        suspend fun complete(systemPrompt: String, userPrompt: String, image: String): String? {
            val index = calls.size
            calls.add(Triple(systemPrompt, userPrompt, image))
            return responder(index, image)
        }
    }

    private fun failure(block: () -> Unit): LocalPdfImportException {
        try {
            block()
        } catch (caught: LocalPdfImportException) {
            return caught
        } catch (caught: IllegalArgumentException) {
            throw AssertionError("Expected LocalPdfImportException, got ${caught.message}", caught)
        }
        throw AssertionError("Expected LocalPdfImportException")
    }

    private fun failureMessage(block: () -> Unit): String = failure(block).message ?: ""

    private suspend fun suspendFailure(block: suspend () -> Unit): LocalPdfImportException {
        try {
            block()
        } catch (caught: LocalPdfImportException) {
            return caught
        } catch (caught: IllegalArgumentException) {
            throw AssertionError("Expected LocalPdfImportException, got ${caught.message}", caught)
        }
        throw AssertionError("Expected LocalPdfImportException")
    }

    private suspend fun suspendFailureMessage(block: suspend () -> Unit): String =
        suspendFailure(block).message ?: ""

    private companion object {
        const val ACCOUNT_ID = "11111111-1111-1111-1111-111111111111"
        const val BASE64_CAP = 4 * ((10 * 1024 * 1024 + 2) / 3)
    }
}
