package com.artur282.fin.data.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.artur282.fin.data.api.ImportMappingDto
import com.artur282.fin.data.api.ImportMappingInferDto
import com.artur282.fin.data.db.TransactionEntity
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.util.Base64
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/** Renders PDF pages to JPEG bytes for the OCR fallback. */
interface PdfPageRenderer {
    /** Returns up to [maxPages] JPEG page images (<=1200px wide, each <=5 MiB). */
    fun renderPages(bytes: ByteArray, maxPages: Int = 10): List<ByteArray>
}

private const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
private const val OCR_RENDER_WIDTH = 1200
private val OCR_JPEG_QUALITIES = intArrayOf(85, 70, 50)
private const val MAX_RENDER_DOWNSCALES = 4

private fun pdfReadError(error: Throwable): LocalPdfImportException {
    val chain = generateSequence(error) { it.cause }.toList()
    val messages = chain.mapNotNull { it.message }
    val encrypted = chain.any { it is InvalidPasswordException } ||
        messages.any {
            it.contains("PDFPasswordIncorrect") ||
                it.contains("encrypted", ignoreCase = true) ||
                it.contains("password", ignoreCase = true)
        }
    if (encrypted) {
        return LocalPdfImportException(
            "encrypted PDF is not supported",
            reason = "encrypted_pdf",
        )
    }
    return LocalPdfImportException(
        "PDF could not be read",
        reason = "invalid_pdf",
    )
}

/**
 * Typed failure for PDF imports. It extends [IllegalArgumentException] so callers
 * can keep catching the same exception type used by [LocalImports], while [reason]
 * carries the server error detail (`encrypted_pdf`, `invalid_pdf`, `no_table`,
 * `no_vision_provider`) and [details] mirrors the server error details.
 */
class LocalPdfImportException(
    message: String,
    val reason: String? = null,
    val details: Map<String, Any?> = emptyMap(),
) : IllegalArgumentException(message)

/**
 * Android [PdfRenderer]-based renderer for the scanned-PDF OCR fallback.
 * Construction also initializes pdfbox-android resources so text extraction can
 * run without a separate manual init in the same process.
 */
class AndroidPdfPageRenderer(context: Context) : PdfPageRenderer {
    private val appContext = context.applicationContext

    init {
        PDFBoxResourceLoader.init(appContext)
    }

    override fun renderPages(bytes: ByteArray, maxPages: Int): List<ByteArray> {
        if (bytes.isEmpty()) {
            throw LocalPdfImportException("PDF could not be read", reason = "invalid_pdf")
        }
        val cacheDir = File(appContext.cacheDir, "fin-pdf-import")
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val file = File.createTempFile("page-", ".pdf", cacheDir)
        try {
            file.writeBytes(bytes)
            val descriptor = try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (error: Exception) {
                throw pdfReadError(error)
            }
            descriptor.use { fd ->
                val renderer = try {
                    PdfRenderer(fd)
                } catch (error: Exception) {
                    throw pdfReadError(error)
                }
                try {
                    val pageCount = minOf(renderer.pageCount, max(0, maxPages))
                    val images = ArrayList<ByteArray>(pageCount)
                    for (index in 0 until pageCount) {
                        val page = renderer.openPage(index)
                        try {
                            val sourceWidth = page.width
                            val sourceHeight = page.height
                            if (sourceWidth <= 0 || sourceHeight <= 0) continue
                            val scale = OCR_RENDER_WIDTH.toFloat() / sourceWidth.toFloat()
                            val targetWidth = OCR_RENDER_WIDTH
                            val targetHeight = max(1, (sourceHeight * scale).roundToInt())
                            val bitmap = Bitmap.createBitmap(
                                targetWidth,
                                targetHeight,
                                Bitmap.Config.ARGB_8888,
                            )
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                images.add(encodeBoundedJpeg(bitmap))
                            } finally {
                                bitmap.recycle()
                            }
                        } finally {
                            page.close()
                        }
                    }
                    return images
                } catch (error: LocalPdfImportException) {
                    throw error
                } catch (error: Exception) {
                    throw pdfReadError(error)
                } finally {
                    try {
                        renderer.close()
                    } catch (_: Exception) {
                        // Closing a renderer that already failed must not mask the typed error.
                    }
                }
            }
        } finally {
            try {
                file.delete()
            } catch (_: Exception) {
                // Temp file cleanup is best effort.
            }
        }
    }

    private fun encodeBoundedJpeg(source: Bitmap): ByteArray {
        var current = source
        var owned = false
        try {
            for (attempt in 0..MAX_RENDER_DOWNSCALES) {
                for (quality in OCR_JPEG_QUALITIES) {
                    val output = ByteArrayOutputStream()
                    val ok = current.compress(Bitmap.CompressFormat.JPEG, quality, output)
                    if (ok) {
                        val data = output.toByteArray()
                        if (data.size <= MAX_IMAGE_BYTES) return data
                    }
                }
                if (attempt < MAX_RENDER_DOWNSCALES) {
                    val nextWidth = max(1, current.width / 2)
                    val nextHeight = max(1, current.height / 2)
                    val scaled = Bitmap.createScaledBitmap(current, nextWidth, nextHeight, true)
                    if (owned) current.recycle()
                    current = scaled
                    owned = true
                }
            }
            throw LocalPdfImportException(
                "rendered PDF page is too large",
                details = mapOf("max_bytes" to MAX_IMAGE_BYTES),
            )
        } finally {
            if (owned) current.recycle()
        }
    }
}

/**
 * Local PDF imports: text-table extraction to canonical CSV mirroring the server
 * `pdf_import.py` service, plus the scanned-PDF plan through [PdfPageRenderer] and
 * the configured vision provider (server `ocr.py` prompt/schema and
 * `receipts_to_csv` canonical rows).
 */
object LocalPdfImports {

    private const val MAX_CONTENT_BYTES = 10 * 1024 * 1024
    private const val MAX_IMPORT_BASE64_CHARS = 4 * ((MAX_CONTENT_BYTES + 2) / 3)
    private const val MAX_PDF_PAGES = 50
    private const val MAX_PDF_TABLE_ROWS = 1000
    private const val MAX_PDF_TABLE_CELLS = 10_000
    private const val MAX_OCR_PAGES = 10
    private const val MAX_INFER_ROWS = 6
    private const val MAX_FILENAME_CHARS = 255
    private val BASE64_STRICT = Regex("^[A-Za-z0-9+/]+={0,2}$")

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

    /**
     * Initializes pdfbox-android resources (standard font metrics are loaded from
     * the library assets). Call once from the Android app (Application.onCreate or
     * AppContainer) before PDF extraction. Constructing [AndroidPdfPageRenderer]
     * also performs this initialization.
     */
    fun init(context: Context) {
        PDFBoxResourceLoader.init(context.applicationContext)
    }

    fun isPdf(filename: String): Boolean =
        filename.lowercase(Locale.ROOT).endsWith(".pdf")

    /** Strict base64 decode with the server schema and decoded-byte size caps. */
    fun decodeBase64(contentBase64: String): ByteArray {
        if (contentBase64.isEmpty() || contentBase64.length > MAX_IMPORT_BASE64_CHARS) {
            throw LocalPdfImportException("request validation failed")
        }
        if (contentBase64.length % 4 != 0 || !BASE64_STRICT.matches(contentBase64)) {
            throw LocalPdfImportException("content_base64 is not valid base64")
        }
        val raw = try {
            Base64.getDecoder().decode(contentBase64)
        } catch (_: IllegalArgumentException) {
            throw LocalPdfImportException("content_base64 is not valid base64")
        }
        if (raw.size > MAX_CONTENT_BYTES) {
            throw LocalPdfImportException(
                "import is too large",
                details = mapOf("bytes" to raw.size, "max_bytes" to MAX_CONTENT_BYTES),
            )
        }
        return raw
    }

    /**
     * Returns the canonical CSV when the PDF has a text table with the mapped
     * columns, or null when it has no extractable table (scanned PDF, OCR path).
     */
    fun extractTextCsv(bytes: ByteArray, mapping: ImportMappingDto): String? {
        validateMapping(mapping)
        requireFileSize(bytes)
        return extractTextResult(bytes, mapping).canonicalCsv
    }

    /**
     * Rule-based mapping inference from the first text table of the PDF, mirroring
     * the server `infer-mapping` PDF path (sample rows from the first three pages,
     * comma delimiter). There is no AI mapping fallback on the device.
     */
    fun inferMapping(bytes: ByteArray): ImportMappingInferDto {
        requireFileSize(bytes)
        val rows = extractSampleRows(bytes)
        val columns = rows[0]
        val inferred = rulesMapping(rows, ',')
        if (inferred != null) {
            return ImportMappingInferDto(
                mapping = inferred.first,
                source = "rules",
                confidence = inferred.second,
                columns = columns,
            )
        }
        if (columns.size < 2) {
            throw LocalPdfImportException(
                "CSV needs at least date and amount columns",
                details = mapOf("columns" to columns),
            )
        }
        val fallback = ImportMappingDto(
            delimiter = ",",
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
     * Full PDF preview for the local imports screen. Text-table PDFs are converted
     * to canonical CSV and previewed through [LocalImports.preview]; scanned PDFs
     * render up to 10 pages to JPEG via [renderer] and run OCR through
     * [visionComplete] with the server OCR prompt, assembling canonical rows before
     * previewing. Whole-file failures throw [LocalPdfImportException] (an
     * [IllegalArgumentException]) with server-matching messages.
     */
    suspend fun preview(
        accountId: String,
        filename: String,
        bytes: ByteArray,
        mapping: ImportMappingDto,
        accountCurrency: String,
        existing: List<TransactionEntity>,
        renderer: PdfPageRenderer? = null,
        visionComplete: (suspend (systemPrompt: String, userPrompt: String, imageJpegBase64: String) -> String?)? = null,
    ): LocalImportPreview {
        if (filename.isEmpty() || filename.length > MAX_FILENAME_CHARS) {
            throw LocalPdfImportException("request validation failed")
        }
        if (!isPdf(filename)) {
            throw LocalPdfImportException("content_base64 is only supported for PDF files")
        }
        validateMapping(mapping)
        requireFileSize(bytes)
        val extraction = extractTextResult(bytes, mapping)
        val canonical = extraction.canonicalCsv
            ?: ocrCsv(bytes, extraction.pages, mapping, renderer, visionComplete)
        return LocalImports.preview(
            accountId = accountId,
            filename = "import.csv",
            content = canonical,
            mapping = mapping,
            accountCurrency = accountCurrency,
            existing = existing,
        )
    }

    // --- text table extraction --------------------------------------------

    private data class TextExtraction(
        val canonicalCsv: String?,
        val pages: Int,
    )

    private data class Glyph(
        val x: Float,
        val endX: Float,
        val y: Float,
        val height: Float,
        val text: String,
    )

    private data class CellGroup(
        val xStart: Float,
        val xEnd: Float,
        val text: String,
    )

    private data class TextLine(
        val y: Float,
        val height: Float,
        val groups: List<CellGroup>,
    )

    private class ColumnInterval(var xStart: Float, var xEnd: Float)

    private class PositionCollector : PDFTextStripper() {
        val positionsByPage = LinkedHashMap<Int, MutableList<TextPosition>>()

        init {
            sortByPosition = true
        }

        public override fun processTextPosition(text: TextPosition) {
            val page = currentPageNo
            positionsByPage.getOrPut(page) { ArrayList() }.add(text)
        }
    }

    private fun extractTextResult(raw: ByteArray, mapping: ImportMappingDto): TextExtraction {
        val wanted = mappedColumns(mapping)
        var firstHeader: List<String>? = null
        var headerOnlyHeader: List<String>? = null
        var pages = 0
        var totalRows = 0
        var totalCells = 0
        val document = loadPdf(raw)
        try {
            pages = document.numberOfPages
            if (pages > MAX_PDF_PAGES) {
                throw LocalPdfImportException(
                    "PDF has too many pages",
                    details = mapOf("pages" to pages, "max_pages" to MAX_PDF_PAGES),
                )
            }
            val tables = extractTables(document, pages)
            for (table in tables) {
                totalRows += table.size
                totalCells += table.sumOf { it.size }
                if (totalRows > MAX_PDF_TABLE_ROWS) {
                    throw LocalPdfImportException(
                        "PDF table has too many rows",
                        details = mapOf("rows" to totalRows, "max_rows" to MAX_PDF_TABLE_ROWS),
                    )
                }
                if (totalCells > MAX_PDF_TABLE_CELLS) {
                    throw LocalPdfImportException(
                        "PDF table has too many cells",
                        details = mapOf("cells" to totalCells, "max_cells" to MAX_PDF_TABLE_CELLS),
                    )
                }
                val rows = table.map { row -> row.map { it.trim() } }
                if (rows.isEmpty()) continue
                val header = rows[0]
                if (firstHeader == null) firstHeader = header
                if (rows.size < 2) {
                    if (wanted.all { it in header } && headerOnlyHeader == null) {
                        headerOnlyHeader = header
                    }
                    continue
                }
                if (wanted.all { it in header }) {
                    return TextExtraction(
                        canonicalCsv = csvText(rows, mapping.delimiter[0]),
                        pages = pages,
                    )
                }
            }
        } finally {
            closeQuietly(document)
        }
        if (firstHeader == null) return TextExtraction(canonicalCsv = null, pages = pages)
        if (headerOnlyHeader != null) {
            throw LocalPdfImportException(
                "PDF table has no data rows",
                details = mapOf("header" to headerOnlyHeader),
            )
        }
        val missing = wanted.filter { it !in firstHeader }
        throw LocalPdfImportException(
            "PDF table does not contain the mapped columns",
            details = mapOf("header" to firstHeader, "missing" to missing),
        )
    }

    private fun loadPdf(raw: ByteArray): PDDocument {
        if (raw.isEmpty()) {
            throw LocalPdfImportException("PDF could not be read", reason = "invalid_pdf")
        }
        val document = try {
            PDDocument.load(raw)
        } catch (error: InvalidPasswordException) {
            throw LocalPdfImportException("encrypted PDF is not supported", reason = "encrypted_pdf")
        } catch (error: Exception) {
            throw pdfReadError(error)
        }
        if (document.isEncrypted) {
            closeQuietly(document)
            throw LocalPdfImportException("encrypted PDF is not supported", reason = "encrypted_pdf")
        }
        return document
    }

    private fun extractTables(document: PDDocument, pages: Int): List<List<List<String>>> {
        if (pages <= 0) return emptyList()
        val collector = PositionCollector()
        try {
            collector.getText(document)
        } catch (error: LocalPdfImportException) {
            throw error
        } catch (error: InvalidPasswordException) {
            throw LocalPdfImportException("encrypted PDF is not supported", reason = "encrypted_pdf")
        } catch (error: Exception) {
            throw pdfReadError(error)
        }
        val tables = ArrayList<List<List<String>>>()
        for (page in 1..pages) {
            val positions = collector.positionsByPage[page] ?: continue
            if (positions.isEmpty()) continue
            val pageTables = try {
                pageTables(positions)
            } catch (error: LocalPdfImportException) {
                throw error
            } catch (error: Exception) {
                throw pdfReadError(error)
            }
            tables.addAll(pageTables)
        }
        return tables
    }

    private fun pageTables(positions: List<TextPosition>): List<List<List<String>>> {
        val lines = buildTextLines(positions)
        val tables = ArrayList<List<List<String>>>()
        var index = 0
        while (index < lines.size) {
            if (lines[index].groups.size < 2) {
                index++
                continue
            }
            val block = ArrayList<TextLine>()
            while (index < lines.size && lines[index].groups.size >= 2) {
                block.add(lines[index])
                index++
            }
            val aligned = alignColumns(block)
            if (aligned.isNotEmpty()) tables.add(aligned)
        }
        return tables
    }

    private fun buildTextLines(positions: List<TextPosition>): List<TextLine> {
        val glyphs = ArrayList<Glyph>(positions.size)
        for (position in positions) {
            val text = position.unicode ?: continue
            if (text.isEmpty()) continue
            val rawHeight = when {
                position.heightDir > 0.5f -> position.heightDir
                position.height > 0.5f -> position.height
                else -> position.fontSizeInPt
            }
            val height = if (rawHeight > 0.5f) rawHeight else 10f
            glyphs.add(
                Glyph(
                    x = position.xDirAdj,
                    endX = position.xDirAdj + position.widthDirAdj,
                    y = position.yDirAdj,
                    height = height,
                    text = text,
                ),
            )
        }
        if (glyphs.isEmpty()) return emptyList()
        val medianHeight = median(glyphs.map { it.height })
        val yTolerance = max(2f, medianHeight * 0.5f)
        val sorted = glyphs.sortedWith(compareBy<Glyph> { it.y }.thenBy { it.x })
        val rawLines = ArrayList<MutableList<Glyph>>()
        var current = ArrayList<Glyph>()
        var currentY = sorted.first().y
        for (glyph in sorted) {
            if (current.isEmpty()) {
                current.add(glyph)
                currentY = glyph.y
            } else if (glyph.y - currentY <= yTolerance) {
                current.add(glyph)
            } else {
                rawLines.add(current)
                current = ArrayList()
                current.add(glyph)
                currentY = glyph.y
            }
        }
        if (current.isNotEmpty()) rawLines.add(current)

        val lines = ArrayList<TextLine>(rawLines.size)
        for (lineGlyphs in rawLines) {
            val ordered = lineGlyphs.sortedBy { it.x }
            val lineHeight = median(ordered.map { it.height })
            val groups = segmentCells(ordered, lineHeight)
            if (groups.isEmpty()) continue
            lines.add(TextLine(y = ordered.first().y, height = lineHeight, groups = groups))
        }
        return lines
    }

    private fun segmentCells(glyphs: List<Glyph>, lineHeight: Float): List<CellGroup> {
        val columnGap = max(5f, lineHeight * 0.85f)
        val wordGap = max(1.5f, lineHeight * 0.25f)
        val groups = ArrayList<CellGroup>()
        val cell = StringBuilder()
        var cellStart = 0f
        var cellEnd = 0f
        var lastEnd = 0f
        var hasCell = false
        var hasContent = false

        fun finishCell() {
            val text = cell.toString().trim()
            if (hasContent && text.isNotEmpty()) {
                groups.add(CellGroup(cellStart, cellEnd, text))
            }
            cell.setLength(0)
            hasCell = false
            hasContent = false
        }

        for (glyph in glyphs) {
            val text = glyph.text
            if (text.isBlank()) {
                if (hasContent && !cell.endsWith(" ")) cell.append(' ')
                lastEnd = max(lastEnd, glyph.endX)
                continue
            }
            if (hasCell && glyph.x - lastEnd > columnGap) {
                finishCell()
            }
            if (!hasCell) {
                hasCell = true
                hasContent = true
                cellStart = glyph.x
                cellEnd = glyph.endX
            } else {
                if (hasContent && glyph.x - lastEnd > wordGap && !cell.endsWith(" ")) {
                    cell.append(' ')
                }
                cellEnd = max(cellEnd, glyph.endX)
            }
            cell.append(text)
            lastEnd = max(lastEnd, glyph.endX)
        }
        finishCell()
        return groups
    }

    private fun alignColumns(block: List<TextLine>): List<List<String>> {
        val allGroups = block.flatMap { it.groups }
        if (allGroups.isEmpty()) return emptyList()
        val medianHeight = median(block.flatMap { line -> line.groups.map { line.height } })
        val mergeTolerance = max(2f, medianHeight * 0.3f)
        val ordered = allGroups.sortedBy { it.xStart }
        val columns = ArrayList<ColumnInterval>()
        for (group in ordered) {
            val last = columns.lastOrNull()
            if (last != null && group.xStart <= last.xEnd + mergeTolerance) {
                last.xStart = minOf(last.xStart, group.xStart)
                last.xEnd = maxOf(last.xEnd, group.xEnd)
            } else {
                columns.add(ColumnInterval(group.xStart, group.xEnd))
            }
        }
        val rows = ArrayList<List<String>>()
        for (line in block) {
            val cells = Array(columns.size) { "" }
            for (group in line.groups) {
                val index = bestColumn(columns, group)
                cells[index] = if (cells[index].isEmpty()) {
                    group.text
                } else {
                    "${cells[index]} ${group.text}"
                }
            }
            val row = cells.map { it.trim() }
            if (row.any { it.isNotEmpty() }) rows.add(row)
        }
        return rows
    }

    private fun bestColumn(columns: List<ColumnInterval>, group: CellGroup): Int {
        var bestIndex = 0
        var bestOverlap = -1f
        for ((index, column) in columns.withIndex()) {
            val overlap = minOf(column.xEnd, group.xEnd) - maxOf(column.xStart, group.xStart)
            if (overlap > bestOverlap) {
                bestOverlap = overlap
                bestIndex = index
            }
        }
        if (bestOverlap >= 0f) return bestIndex
        val center = (group.xStart + group.xEnd) / 2f
        var nearest = 0
        var nearestDistance = Float.MAX_VALUE
        for ((index, column) in columns.withIndex()) {
            val columnCenter = (column.xStart + column.xEnd) / 2f
            val distance = kotlin.math.abs(center - columnCenter)
            if (distance < nearestDistance) {
                nearestDistance = distance
                nearest = index
            }
        }
        return nearest
    }

    private fun extractSampleRows(raw: ByteArray): List<List<String>> {
        val document = loadPdf(raw)
        try {
            val pages = document.numberOfPages
            if (pages <= 0) {
                throw LocalPdfImportException(
                    "PDF has no extractable table; AI mapping inference needs a text table",
                    reason = "no_table",
                    details = mapOf("reason" to "no_table"),
                )
            }
            val lastPage = minOf(pages, 3)
            val collector = PositionCollector()
            collector.startPage = 1
            collector.endPage = lastPage
            try {
                collector.getText(document)
            } catch (error: InvalidPasswordException) {
                throw LocalPdfImportException(
                    "encrypted PDF is not supported",
                    reason = "encrypted_pdf",
                )
            } catch (error: Exception) {
                throw pdfReadError(error)
            }
            for (page in 1..lastPage) {
                val positions = collector.positionsByPage[page] ?: continue
                if (positions.isEmpty()) continue
                val pageTables = try {
                    pageTables(positions)
                } catch (error: LocalPdfImportException) {
                    throw error
                } catch (error: Exception) {
                    throw pdfReadError(error)
                }
                for (table in pageTables) {
                    if (table.isNotEmpty()) {
                        return table.take(MAX_INFER_ROWS).map { row -> row.map { it.trim() } }
                    }
                }
            }
        } finally {
            closeQuietly(document)
        }
        throw LocalPdfImportException(
            "PDF has no extractable table; AI mapping inference needs a text table",
            reason = "no_table",
            details = mapOf("reason" to "no_table"),
        )
    }

    // --- scanned PDF OCR fallback -----------------------------------------

    private suspend fun ocrCsv(
        raw: ByteArray,
        pages: Int,
        mapping: ImportMappingDto,
        renderer: PdfPageRenderer?,
        visionComplete: (suspend (String, String, String) -> String?)?,
    ): String {
        if (visionComplete == null) throw noVisionProvider()
        if (pages == 0) {
            throw LocalPdfImportException("PDF has no pages to OCR", details = mapOf("pages" to 0))
        }
        val pageRenderer = renderer
            ?: throw LocalPdfImportException(
                "PDF page renderer is not available",
                reason = "renderer_unavailable",
            )
        val images = try {
            pageRenderer.renderPages(raw, MAX_OCR_PAGES)
        } catch (error: LocalPdfImportException) {
            throw error
        } catch (error: Exception) {
            throw pdfReadError(error)
        }
        if (images.isEmpty()) {
            throw LocalPdfImportException("PDF has no pages to OCR", details = mapOf("pages" to pages))
        }
        val receipts = ArrayList<ParsedReceipt>()
        for (image in images.take(MAX_OCR_PAGES)) {
            if (image.size > MAX_IMAGE_BYTES) {
                throw LocalPdfImportException(
                    "image is too large",
                    details = mapOf("bytes" to image.size, "max_bytes" to MAX_IMAGE_BYTES),
                )
            }
            if (image.isEmpty()) throw LocalPdfImportException("unsupported image type")
            sniffImageMime(image)
            val encoded = Base64.getEncoder().encodeToString(image)
            val text = visionComplete(
                LocalAiPrompts.OCR_SYSTEM,
                LocalAiPrompts.OCR_USER,
                encoded,
            ) ?: throw noVisionProvider()
            val receipt = try {
                parseReceipt(text)
            } catch (error: LocalPdfImportException) {
                throw error
            } catch (error: IllegalArgumentException) {
                throw LocalPdfImportException(
                    error.message ?: "the AI provider returned an invalid receipt",
                    reason = "ai_invalid_response",
                )
            }
            receipts.add(receipt)
        }
        return receiptsToCsv(mapping, receipts)
    }

    private fun noVisionProvider(): LocalPdfImportException = LocalPdfImportException(
        "no vision-capable AI provider is configured",
        reason = "no_vision_provider",
        details = mapOf(
            "reason" to "no_vision_provider",
            "hint" to "Add a vision-capable provider in Settings > AI.",
        ),
    )

    private fun sniffImageMime(raw: ByteArray) {
        if (raw.size >= 3 && raw[0] == 0xFF.toByte() && raw[1] == 0xD8.toByte() &&
            raw[2] == 0xFF.toByte()
        ) {
            return
        }
        if (raw.size >= 8 && raw[0] == 0x89.toByte() && raw[1] == 0x50.toByte() &&
            raw[2] == 0x4E.toByte() && raw[3] == 0x47.toByte() && raw[4] == 0x0D.toByte() &&
            raw[5] == 0x0A.toByte() && raw[6] == 0x1A.toByte() && raw[7] == 0x0A.toByte()
        ) {
            return
        }
        if (raw.size >= 12 &&
            raw[0] == 'R'.code.toByte() && raw[1] == 'I'.code.toByte() &&
            raw[2] == 'F'.code.toByte() && raw[3] == 'F'.code.toByte() &&
            raw[8] == 'W'.code.toByte() && raw[9] == 'E'.code.toByte() &&
            raw[10] == 'B'.code.toByte() && raw[11] == 'P'.code.toByte()
        ) {
            return
        }
        throw LocalPdfImportException(
            "unsupported image type",
            details = mapOf("allowed" to listOf("image/jpeg", "image/png", "image/webp")),
        )
    }

    private fun receiptsToCsv(mapping: ImportMappingDto, receipts: List<ParsedReceipt>): String {
        val columns = mappedColumns(mapping)
        val rows = ArrayList<List<String>>(receipts.size + 1)
        rows.add(columns)
        val merchantColumn = mapping.counterpartyColumn ?: mapping.descriptionColumn
        for (receipt in receipts) {
            val values = HashMap<String, String>()
            values[mapping.dateColumn] = formatDateForMapping(receipt.date, mapping.dateFormat)
            values[mapping.amountColumn] = formatAmountMinor(receipt.amountMinor)
            if (merchantColumn != null) values[merchantColumn] = receipt.merchant
            if (mapping.currencyColumn != null) values[mapping.currencyColumn] = receipt.currency
            if (mapping.externalIdColumn != null) values[mapping.externalIdColumn] = ""
            rows.add(columns.map { values[it] ?: "" })
        }
        return csvText(rows, mapping.delimiter[0])
    }

    private fun formatAmountMinor(amountMinor: Long): String {
        val sign = if (amountMinor < 0) "-" else ""
        val magnitude = if (amountMinor < 0) -amountMinor else amountMinor
        val units = magnitude / 100
        val cents = magnitude % 100
        return "$sign$units.${cents.toString().padStart(2, '0')}"
    }

    private fun formatDateForMapping(isoDate: String, format: String): String {
        return try {
            val date = LocalDate.parse(isoDate)
            val output = StringBuilder()
            var index = 0
            while (index < format.length) {
                val char = format[index]
                if (char != '%') {
                    output.append(char)
                    index += 1
                    continue
                }
                if (index + 1 >= format.length) throw IllegalArgumentException("bad directive")
                when (format[index + 1]) {
                    'Y' -> output.append(date.year.toString().padStart(4, '0'))
                    'y' -> output.append((date.year % 100).toString().padStart(2, '0'))
                    'm' -> output.append(date.monthValue.toString().padStart(2, '0'))
                    'd' -> output.append(date.dayOfMonth.toString().padStart(2, '0'))
                    'H', 'M', 'S' -> output.append("00")
                    '%' -> output.append('%')
                    else -> throw IllegalArgumentException("bad directive")
                }
                index += 2
            }
            output.toString()
        } catch (_: Exception) {
            isoDate
        }
    }

    // --- mapping inference (server import_mapping.py rules) ----------------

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
                if (parseDateValue(value, candidate) != null) score += 1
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
            if (normalized in synonyms || column.lowercase(Locale.ROOT).trim() in synonyms) {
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

    private fun parseDateValue(value: String, format: String): LocalDate? {
        val pattern = StringBuilder()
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
            if (index + 1 >= format.length) return null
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
                else -> return null
            }
            index += 2
        }
        val match = try {
            Regex(pattern.toString()).matchEntire(value)
        } catch (_: RuntimeException) {
            return null
        } ?: return null
        var year = 1900
        var month = 1
        var day = 1
        for ((groupIndex, directive) in directives.withIndex()) {
            val group = match.groupValues[groupIndex + 1]
            when (directive) {
                'Y' -> year = group.toIntOrNull() ?: return null
                'y' -> {
                    val short = group.toIntOrNull() ?: return null
                    year = if (short >= 69) 1900 + short else 2000 + short
                }
                'm' -> month = group.trim().toIntOrNull() ?: return null
                'd' -> day = group.trim().toIntOrNull() ?: return null
            }
        }
        if (year !in 1..9999) return null
        val monthLength = try {
            YearMonth.of(year, month).lengthOfMonth()
        } catch (_: RuntimeException) {
            return null
        }
        if (day > monthLength) return null
        return try {
            LocalDate.of(year, month, day)
        } catch (_: RuntimeException) {
            null
        }
    }

    // --- CSV helpers -------------------------------------------------------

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

    private fun csvText(rows: List<List<String>>, delimiter: Char): String {
        val output = StringBuilder()
        for (row in rows) {
            row.forEachIndexed { index, cell ->
                if (index > 0) output.append(delimiter)
                output.append(csvField(cell, delimiter))
            }
            output.append('\n')
        }
        return output.toString()
    }

    private fun csvField(value: String, delimiter: Char): String {
        val needsQuote = value.indexOf(delimiter) >= 0 ||
            value.indexOf('"') >= 0 ||
            value.indexOf('\n') >= 0 ||
            value.indexOf('\r') >= 0
        if (!needsQuote) return value
        val output = StringBuilder(value.length + 2)
        output.append('"')
        for (char in value) {
            if (char == '"') output.append('"')
            output.append(char)
        }
        output.append('"')
        return output.toString()
    }

    // --- shared helpers ----------------------------------------------------

    private fun validateMapping(mapping: ImportMappingDto) {
        if (mapping.delimiter.length != 1) {
            throw LocalPdfImportException("request validation failed")
        }
        if (mapping.delimiter in setOf("\"", "\r", "\n")) {
            throw LocalPdfImportException("delimiter must be a printable separator")
        }
    }

    private fun requireFileSize(bytes: ByteArray) {
        if (bytes.size > MAX_CONTENT_BYTES) {
            throw LocalPdfImportException(
                "import is too large",
                details = mapOf("bytes" to bytes.size, "max_bytes" to MAX_CONTENT_BYTES),
            )
        }
    }

    private fun closeQuietly(document: PDDocument) {
        try {
            document.close()
        } catch (_: Exception) {
            // Closing a document after a parse failure must not mask the typed error.
        }
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 10f
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0) {
            (sorted[middle - 1] + sorted[middle]) / 2f
        } else {
            sorted[middle]
        }
    }
}
