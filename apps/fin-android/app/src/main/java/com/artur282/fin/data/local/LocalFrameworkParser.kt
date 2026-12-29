package com.artur282.fin.data.local

import com.artur282.fin.data.api.FrameworkAccountDto
import com.artur282.fin.data.api.FrameworkCategoryDto
import com.artur282.fin.data.api.FrameworkConversionDto
import com.artur282.fin.data.api.FrameworkDraftDto
import com.artur282.fin.data.api.FrameworkEntryDto
import com.artur282.fin.data.api.FrameworkEventDto
import com.artur282.fin.data.api.FrameworkGoalDto
import com.artur282.fin.data.api.FrameworkInvestmentDto
import com.artur282.fin.data.api.FrameworkMilestoneDto
import com.artur282.fin.data.api.FrameworkPocketDto
import com.artur282.fin.data.api.FrameworkReminderDto
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.abs

data class ParsedFramework(
    val draft: FrameworkDraftDto,
    val warnings: List<String>,
)

/**
 * Deterministic port of apps/fin-api/src/fin_api/services/framework.py
 * (`parse_framework_deterministic`). Pure JVM: no Android framework calls.
 * The optional AI path lives outside this parser.
 */
object LocalFrameworkParser {

    private val SUPPORTED_SUFFIXES = setOf(".md", ".txt", ".markdown")

    private fun caseInsensitive(pattern: String): Regex =
        Pattern.compile(pattern, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE).toRegex()

    private val MONTHS: Map<String, Int> = linkedMapOf(
        "ene" to 1,
        "jan" to 1,
        "enero" to 1,
        "feb" to 2,
        "febrero" to 2,
        "mar" to 3,
        "marzo" to 3,
        "abr" to 4,
        "apr" to 4,
        "abril" to 4,
        "may" to 5,
        "mayo" to 5,
        "jun" to 6,
        "junio" to 6,
        "jul" to 7,
        "julio" to 7,
        "ago" to 8,
        "aug" to 8,
        "agosto" to 8,
        "sep" to 9,
        "sept" to 9,
        "septiembre" to 9,
        "oct" to 10,
        "octubre" to 10,
        "nov" to 11,
        "noviembre" to 11,
        "dic" to 12,
        "dec" to 12,
        "diciembre" to 12,
    )
    private val MONTH_ENTRIES: List<Pair<String, Int>> =
        MONTHS.entries.map { it.key to it.value }.sortedByDescending { it.first.length }

    private val CURRENCY_TOKENS =
        listOf("USDC", "USDT", "USD", "EUR", "GBP", "VES", "BTC", "Bs", "$")

    private val HINT_WORDS = listOf(
        "comida" to "needs",
        "internet" to "needs",
        "gym" to "wants",
        "opencode" to "wants",
        "suscrip" to "wants",
        "alquiler" to "needs",
        "renta" to "needs",
        "transporte" to "needs",
    )

    private val AMOUNT_SCAN = Regex("[-+−–]?\\s*[$]?\\s*\\d[\\d.,]*")
    private val AMOUNT_INNER = Regex("[-+]?\\d[\\d.,]*")
    private val SEPARATOR_CELL = Regex(":?-{2,}:?")
    private val UPDATE_DATE = caseInsensitive(
        "actualizaci[oó]n\\s+(\\d{1,2})-([a-zA-Z]{3,})",
    )
    private val EXPLICIT_DATE = Regex(
        "\\b(\\d{1,2})\\s*[-/ ]\\s*([a-zA-Z]{3,})\\s*[-/ ]\\s*(20\\d{2})\\b",
    )
    private val ANY_YEAR = Regex("\\b(20\\d{2})\\b")
    private val ISO_DATE = Regex("(20\\d{2})-(\\d{2})-(\\d{2})")
    private val YEAR_ONLY = Regex("(20\\d{2})")
    private val DAY_MONTH = Regex("(\\d{1,2})\\s*[-/ ]?\\s*([a-zA-Záéíóú]{3,})")
    private val MONTH_DAY = Regex("([a-zA-Záéíóú]{3,})\\s+(\\d{1,2})")
    private val MONTH_WORD = Regex("([a-zA-Záéíóú]{3,})")
    private val DATE_HINT = Regex("al\\s+([^·|]+)")
    private val GOAL_FALLBACK = caseInsensitive("Meta[^\\n]*?[$]\\s*([\\d][\\d.,]*)")
    private val FACTOR_NETO = caseInsensitive(
        "factor neto actual:[^0-9]*(\\d+[.,]\\d+)",
    )
    private val FACTOR_USDT = caseInsensitive(
        "(\\d+[.,]\\d+)\\s*USDT por cada",
    )
    private val TO_CURRENCY = Regex("\\b([A-Za-z]{3,10})\\b")
    private val EXPLICIT_FROM = Regex("por cada\\s+1\\s+([A-Za-z]{3,10})\\b")
    private val VES_WORD = Regex("\\b(?:VES|Bs)\\b")
    private val MIGRATION_DATE = caseInsensitive(
        "mudanza a españa en ([a-zA-Z]+ \\d{4})",
    )
    private val ARROW_SPLIT = Regex("→|->")
    private val RULE_PREFIX = Regex("^\\d+\\.")
    private val OPENCODE_TEN = Regex("OpenCode\\s*\\*{0,2}[$]?\\s*10")
    private val TOKEN_WORD = Regex("[a-z0-9]+")
    private val CURRENCY_CODE = Regex("[A-Z0-9]{3,10}")

    private val ITEMIZED_EXPENSES = listOf(
        Triple("gym\\s+\\*{0,2}[$]?\\s*(\\d[\\d.,]*)", "Gym", false),
        Triple("internet\\s+\\*{0,2}[$]?\\s*(\\d[\\d.,]*)", "Internet", false),
        Triple("comida\\s+\\*{0,2}[$]?\\s*(\\d[\\d.,]*)", "Comida", true),
        Triple("OpenCode\\s+\\*{0,2}[$]?\\s*(\\d[\\d.,]*)", "OpenCode", false),
    )

    private val EVENT_STOP_WORDS = setOf("de", "del", "la", "el", "los", "las", "y")

    /**
     * Deterministic parse of a .md/.txt framework document. [baseCurrency] is
     * the local profile default currency used when a line omits its currency.
     * [today] feeds relative/date defaults exactly where the server uses utc_today.
     */
    fun parse(
        filename: String,
        content: String,
        baseCurrency: String,
        today: LocalDate = LocalDate.now(),
    ): ParsedFramework {
        // Route-level guards from apps/fin-api/src/fin_api/routes/framework.py.
        val suffix = suffixOf(filename).lowercase(Locale.ROOT)
        if (suffix !in SUPPORTED_SUFFIXES) {
            throw IllegalArgumentException("only .md and .txt framework documents are supported")
        }
        if (content.isBlank()) {
            throw IllegalArgumentException("document is empty")
        }

        val lines = splitLines(content)
        val rows = tableRows(lines)
        val docDate = docDate(content, today)
        val warnings = mutableListOf<String>()

        val accounts = mutableListOf<FrameworkAccountDto>()
        val income = mutableListOf<FrameworkEntryDto>()
        val expenses = mutableListOf<FrameworkEntryDto>()
        val categories = mutableListOf<FrameworkCategoryDto>()
        val plannedEvents = mutableListOf<FrameworkEventDto>()
        val milestones = mutableListOf<FrameworkMilestoneDto>()
        val pocketScenarios = mutableListOf<FrameworkPocketDto>()
        val investments = mutableListOf<FrameworkInvestmentDto>()
        val reminders = mutableListOf<FrameworkReminderDto>()
        val rules = mutableListOf<String>()
        val checklist = mutableListOf<String>()
        var conversion: FrameworkConversionDto? = null
        var goal: FrameworkGoalDto? = null

        var parsedBaseCurrency = baseCurrency.trim().uppercase(Locale.ROOT).ifEmpty { "USD" }

        // --- main numbers table (Concepto | Valor) ---
        val numbersSection = section(lines, "números base").ifEmpty { section(lines, "numeros base") }
        val numberRows = if (numbersSection.isNotEmpty()) tableRows(numbersSection) else rows
        for (cells in numberRows) {
            if (cells.size < 2) continue
            val label = stripMd(cells[0])
            val value = stripMd(cells[1])
            val lowered = label.lowercase(Locale.ROOT)
            if ("saldo actual" in lowered || lowered == "fondo") {
                val parsed = firstAmount(value, parsedBaseCurrency)
                if (parsed != null && parsed.amount != 0L) {
                    val amount = parsed.amount
                    val currency = parsed.currency
                    accounts.add(
                        FrameworkAccountDto(
                            name = if (currency == "USDC") "Simple Earn USDC" else "Fondo $currency",
                            currency = currency,
                            balanceMinor = absMinor(amount),
                            type = "savings",
                        ),
                    )
                    parsedBaseCurrency = currency
                }
            } else if ("sueldo" in lowered) {
                val parsed = firstAmount(value, parsedBaseCurrency)
                if (parsed != null) {
                    income.add(
                        FrameworkEntryDto(
                            name = "Sueldo mensual",
                            amountMinor = absMinor(parsed.amount),
                            currency = parsed.currency,
                            note = "monthly",
                        ),
                    )
                }
            } else if ("gastos bcv" in lowered) {
                // A breakdown such as "gym $25 + internet $15 + ..." is parsed from
                // the itemized mentions below; the aggregate row would duplicate them.
                if ("+" in value || "=" in value) continue
                val parsed = firstAmount(value, parsedBaseCurrency)
                if (parsed != null) {
                    expenses.add(
                        FrameworkEntryDto(
                            name = "Gastos BCV",
                            amountMinor = absMinor(parsed.amount),
                            currency = parsed.currency,
                            note = "monthly",
                        ),
                    )
                }
            } else if ("gastos usdt" in lowered || "opencode" in lowered) {
                val parsed = firstAmount(value, parsedBaseCurrency)
                if (parsed != null) {
                    expenses.add(
                        FrameworkEntryDto(
                            name = "OpenCode",
                            amountMinor = absMinor(parsed.amount),
                            currency = parsed.currency,
                            note = "monthly",
                        ),
                    )
                }
            } else if ("por cobrar" in lowered) {
                val parsed = firstAmount(value, parsedBaseCurrency)
                if (parsed != null && parsed.amount != 0L) {
                    plannedEvents.add(
                        FrameworkEventDto(
                            name = "Por cobrar",
                            date = docDate.toString(),
                            direction = if (parsed.amount > 0) "income" else "expense",
                            amountMinor = absMinor(parsed.amount),
                            currency = parsed.currency,
                            scenario = "base",
                            includeInProjection = true,
                        ),
                    )
                }
            } else if (
                "moto" in lowered &&
                ("sin vender" in value.lowercase(Locale.ROOT) || "venta" in lowered)
            ) {
                val parsed = firstAmount(value, parsedBaseCurrency)
                if (parsed != null && parsed.amount != 0L) {
                    plannedEvents.add(
                        FrameworkEventDto(
                            name = "Venta de moto",
                            date = if (docDate.monthValue == 12) {
                                LocalDate.of(docDate.year, 12, 31).toString()
                            } else {
                                docDate.toString()
                            },
                            direction = "income",
                            amountMinor = absMinor(parsed.amount),
                            currency = parsed.currency,
                            scenario = "moto",
                            includeInProjection = false,
                        ),
                    )
                }
            } else if ("meta" in lowered) {
                val parsed = firstAmount(value, parsedBaseCurrency)
                val dateHint = DATE_HINT.find(value)
                var target = if (dateHint != null) {
                    resolveDate(dateHint.groupValues[1], docDate, futureDefault = true)
                } else {
                    null
                }
                if (target == null || target.isBefore(today)) {
                    target = today.plusDays(180L)
                }
                if (parsed != null && parsed.amount > 0) {
                    goal = FrameworkGoalDto(
                        name = "Meta ${formatMajor(parsed.amount)} ${parsed.currency}",
                        targetMinor = parsed.amount,
                        currency = parsed.currency,
                        targetDate = target.toString(),
                    )
                }
            } else if (
                ("pendiente pagar" in lowered || "pagar" in lowered) &&
                listOf("ninguno", "ninguna", "0").none { it in value.lowercase(Locale.ROOT) }
            ) {
                val parsed = firstAmount(value, parsedBaseCurrency)
                if (parsed != null && parsed.amount != 0L) {
                    plannedEvents.add(
                        FrameworkEventDto(
                            name = label.ifEmpty { "Pago pendiente" },
                            date = docDate.toString(),
                            direction = if (parsed.amount > 0) "expense" else "income",
                            amountMinor = absMinor(parsed.amount),
                            currency = parsed.currency,
                        ),
                    )
                }
            }
        }

        // --- itemized fixed expenses mentioned in prose ---
        for ((pattern, name, week) in ITEMIZED_EXPENSES) {
            val match = caseInsensitive(pattern).find(content) ?: continue
            val itemAmount = amountMinor(match.groupValues[1])
            if (itemAmount != null && itemAmount != 0L) {
                val note = if (week) "weekly" else "monthly"
                if (expenses.none { it.name == name }) {
                    expenses.add(
                        FrameworkEntryDto(
                            name = name,
                            amountMinor = absMinor(itemAmount),
                            currency = parsedBaseCurrency,
                            note = note,
                        ),
                    )
                }
                val bucket = bucketFor(name)
                if (bucket != null && categories.none { it.name == name }) {
                    categories.add(FrameworkCategoryDto(name = name, bucket = bucket))
                }
            }
        }

        for (entry in expenses) {
            val bucket = bucketFor(entry.name)
            if (bucket != null && categories.none { it.name == entry.name }) {
                categories.add(FrameworkCategoryDto(name = entry.name, bucket = bucket))
            }
        }

        // --- goal + milestones from "Próximos hitos" ---
        if (goal == null) {
            val goalMatch = GOAL_FALLBACK.find(content)
            if (goalMatch != null) {
                val goalAmount = amountMinor(goalMatch.groupValues[1])
                if (goalAmount != null && goalAmount > 0) {
                    goal = FrameworkGoalDto(
                        name = "Meta ${goalMatch.groupValues[1]} $parsedBaseCurrency",
                        targetMinor = goalAmount,
                        currency = parsedBaseCurrency,
                        targetDate = today.plusDays(180L).toString(),
                    )
                }
            }
        }

        val milestoneLines = section(lines, "hitos")
        for (cells in tableRows(milestoneLines)) {
            if (cells.size < 2) continue
            val dateLabel = stripMd(cells[0])
            val parsedDate = resolveDate(dateLabel, docDate)
            val parsedAmount = firstAmount(stripMd(cells[1]), parsedBaseCurrency)
            if (parsedDate == null || parsedAmount == null || parsedAmount.amount <= 0) continue
            milestones.add(
                FrameworkMilestoneDto(
                    name = "Hito $dateLabel".trim(),
                    targetMinor = absMinor(parsedAmount.amount),
                    targetDate = parsedDate.toString(),
                ),
            )
        }

        // --- known events table (month | event | amount) ---
        val eventLines = section(lines, "cobros y eventos")
        for (cells in tableRows(eventLines)) {
            if (cells.size < 3) continue
            val whenLabel = stripMd(cells[0])
            val eventName = stripMd(cells[1])
            val rawAmount = stripMd(cells[2])
            if (
                whenLabel.isEmpty() ||
                whenLabel.lowercase(Locale.ROOT).startsWith("cuándo") ||
                whenLabel.lowercase(Locale.ROOT).startsWith("cuando")
            ) {
                continue
            }
            if (
                eventName.isEmpty() ||
                "~~" in cells[2] ||
                "ya gastado" in rawAmount.lowercase(Locale.ROOT)
            ) {
                continue
            }
            val parsedDate = resolveDate(whenLabel, docDate)
            val parsedAmount = firstAmount(rawAmount, parsedBaseCurrency)
            if (parsedDate == null || parsedAmount == null || parsedAmount.amount == 0L) continue
            val amount = parsedAmount.amount
            val loweredName = eventName.lowercase(Locale.ROOT)
            val scenario = if ("moto" in loweredName) "moto" else "base"
            val include = !(
                scenario == "moto" &&
                    (
                        "sin vender" in rawAmount.lowercase(Locale.ROOT) ||
                            "no se cuenta" in cells[2].lowercase(Locale.ROOT)
                        )
                )
            if (
                plannedEvents.none {
                    it.name.lowercase(Locale.ROOT) == eventName.lowercase(Locale.ROOT) &&
                        it.amountMinor == absMinor(amount)
                }
            ) {
                plannedEvents.add(
                    FrameworkEventDto(
                        name = eventName.trim(),
                        date = parsedDate.toString(),
                        direction = if (amount > 0) "income" else "expense",
                        amountMinor = absMinor(amount),
                        currency = parsedAmount.currency,
                        scenario = scenario,
                        includeInProjection = include,
                    ),
                )
            }
        }

        // --- pocket scenarios table (goal | pocket) ---
        val pocketLines = section(lines, "bolsillo")
        for (cells in tableRows(pocketLines)) {
            if (cells.size < 2) continue
            val goalParsed = firstAmount(stripMd(cells[0]), parsedBaseCurrency)
            val pocketParsed = firstAmount(stripMd(cells[1]), parsedBaseCurrency)
            if (goalParsed != null && pocketParsed != null) {
                pocketScenarios.add(
                    FrameworkPocketDto(
                        goalMinor = absMinor(goalParsed.amount),
                        currency = goalParsed.currency,
                        pocketMinor = absMinor(pocketParsed.amount),
                    ),
                )
            }
        }

        // --- conversion factor ---
        val factorMatch = FACTOR_NETO.find(content) ?: FACTOR_USDT.find(content)
        if (factorMatch != null) {
            try {
                val factor = BigDecimal(factorMatch.groupValues[1].replace(",", "."))
                val rateMicros = factor
                    .multiply(BigDecimal(1_000_000))
                    .setScale(0, RoundingMode.HALF_UP)
                    .longValueExact()
                if (rateMicros > 0) {
                    val startCp = content.codePointCount(0, factorMatch.range.first)
                    val endCp = content.codePointCount(0, factorMatch.range.last + 1)
                    val after = cpSlice(content, endCp, endCp + 80)
                    val window = cpSlice(content, maxOf(0, startCp - 80), endCp + 80)
                    val toMatch = TO_CURRENCY.find(after)
                    var toCurrency = "USDT"
                    if (toMatch != null) {
                        val rawTo = toMatch.groupValues[1]
                        if (rawTo.lowercase(Locale.ROOT) !in MONTHS) {
                            toCurrency = normalizeCurrencyOrNull(rawTo) ?: "USDT"
                        }
                    }
                    var fromCurrency = "USD"
                    val explicitFrom = EXPLICIT_FROM.find(after)
                    if (
                        explicitFrom != null &&
                        explicitFrom.groupValues[1].lowercase(Locale.ROOT) !in MONTHS
                    ) {
                        fromCurrency = normalizeCurrencyOrNull(explicitFrom.groupValues[1]) ?: "USD"
                    } else if (VES_WORD.containsMatchIn(window)) {
                        fromCurrency = "VES"
                    }
                    conversion = FrameworkConversionDto(
                        fromCurrency = fromCurrency,
                        toCurrency = toCurrency,
                        rateMicros = rateMicros,
                        date = docDate.toString(),
                    )
                }
            } catch (_: Exception) {
                // InvalidOperation on the server: keep conversion null with no warning.
            }
        } else {
            warnings.add("No se encontró un factor de conversión explícito en el documento.")
        }

        // --- investments ---
        val contentLower = content.lowercase(Locale.ROOT)
        if ("msci" in contentLower || "indexados" in contentLower) {
            investments.add(
                FrameworkInvestmentDto(
                    name = "Fondos indexados MSCI World",
                    assetClass = "fund",
                    investedMinor = 0,
                    currentValueMinor = 0,
                    currency = parsedBaseCurrency,
                    symbol = "MSCI World",
                ),
            )
        }

        // --- checklist España + reminders ---
        val spainLines = section(lines, "checklist")
        val arrowLine = spainLines.firstOrNull { "→" in it || "->" in it }
        if (arrowLine != null) {
            val parts = ARROW_SPLIT.split(stripMd(arrowLine))
            val migration = MIGRATION_DATE.find(content)
            val migrationLabel = migration?.groupValues?.get(1) ?: "feb 2027"
            val spainDate = resolveDate(migrationLabel, docDate, futureDefault = true)
                ?: LocalDate.of(docDate.year + 1, 2, 1)
            for (part in parts) {
                val item = stripMd(part).trim(' ', '.', ',')
                if (item.isEmpty()) continue
                checklist.add(item)
                reminders.add(
                    FrameworkReminderDto(
                        title = "España: $item",
                        dueDate = spainDate.toString(),
                        cadence = "none",
                    ),
                )
            }
        }
        if ("auditoría trimestral" in contentLower || "auditoria trimestral" in contentLower) {
            reminders.add(
                FrameworkReminderDto(
                    title = "Auditoría trimestral de suscripciones",
                    dueDate = addInterval(today, "quarterly").toString(),
                    cadence = "quarterly",
                ),
            )
        }
        if ("cambio de tasas" in contentLower) {
            reminders.add(
                FrameworkReminderDto(
                    title = "Revisar tasas BCV/USDT y recalcular el factor",
                    dueDate = addInterval(today, "monthly").toString(),
                    cadence = "monthly",
                ),
            )
        }

        // --- operational rules ---
        val rulesLines = section(lines, "reglas operativas")
        for (line in rulesLines) {
            val stripped = stripMd(line).trim()
            if (RULE_PREFIX.containsMatchIn(stripped) || stripped.startsWith("-")) {
                rules.add(stripped)
            }
        }

        // --- consistency warnings (known framework defects) ---
        if ("OpenCode" in content && OPENCODE_TEN.containsMatchIn(content)) {
            warnings.add(
                "El documento menciona OpenCode con $5/mes y $10/mes; revisar cuál es el monto vigente.",
            )
        }
        if ("393" in content && "408" in content) {
            warnings.add(
                "El documento mezcla aportes de enero ($393 vs $408); revisar la base antes de aplicar.",
            )
        }
        if ("412" in content && "401" in content) {
            warnings.add(
                "El documento usa bases de conversión distintas ($412 vs $401 convertidos a USDT).",
            )
        }
        if (accounts.isEmpty()) {
            warnings.add(
                "No se detectó un saldo inicial de cuenta; agregá las cuentas manualmente si faltan.",
            )
        }
        if (goal == null) {
            warnings.add(
                "No se detectó una meta principal con monto; el borrador no creará un goal.",
            )
        }
        warnings.add(
            "Borrador generado con reglas determinísticas; " +
                "revisá montos, monedas y fechas antes de aplicar.",
        )

        val dedupedEvents = dedupeEvents(plannedEvents)

        val draft = FrameworkDraftDto(
            accounts = accounts,
            income = income,
            expenses = expenses,
            categories = categories,
            goal = goal,
            milestones = milestones,
            plannedEvents = dedupedEvents,
            investments = investments,
            reminders = reminders,
            conversion = conversion,
            pocketScenarios = pocketScenarios,
            rules = rules,
            checklist = checklist,
        )
        return ParsedFramework(draft = draft, warnings = warnings)
    }

    private fun suffixOf(filename: String): String {
        val name = filename.substringAfterLast('/').substringAfterLast('\\')
        val dot = name.lastIndexOf('.')
        return if (dot <= 0 || dot == name.length - 1) "" else name.substring(dot)
    }

    private fun splitLines(content: String): List<String> {
        val lines = mutableListOf<String>()
        var index = 0
        while (index < content.length) {
            var end = index
            while (end < content.length && content[end] != '\n' && content[end] != '\r') {
                end++
            }
            lines.add(content.substring(index, end))
            if (end < content.length) {
                if (
                    content[end] == '\r' &&
                    end + 1 < content.length &&
                    content[end + 1] == '\n'
                ) {
                    end += 2
                } else {
                    end += 1
                }
            }
            index = end
        }
        return lines
    }

    private fun stripMd(value: String): String =
        value.replace("**", "").replace("__", "").replace("`", "").trim()

    private fun absMinor(value: Long): Long =
        if (value == Long.MIN_VALUE) Long.MAX_VALUE else if (value < 0) -value else value

    private fun formatMajor(minor: Long): String =
        BigDecimal.valueOf(minor, 2).toPlainString()

    private data class AmountCurrency(val amount: Long, val currency: String)

    private fun amountMinor(raw: String): Long? {
        val cleaned = raw
            .replace('\u2212', '-')
            .replace('\u2013', '-')
            .replace("$", "")
            .replace(" ", "")
        val match = AMOUNT_INNER.find(cleaned) ?: return null
        var token = match.value
        val negative = token.startsWith("-")
        token = token.trimStart('+', '-')
        val commas = token.count { it == ',' }
        val dots = token.count { it == '.' }
        if (commas > 0 && dots > 0) {
            if (token.lastIndexOf(',') > token.lastIndexOf('.')) {
                token = token.replace(".", "").replace(",", ".")
            } else {
                token = token.replace(",", "")
            }
        } else if (commas > 0) {
            val parts = token.split(",")
            if (parts.size == 2 && parts[1].length in 1..2) {
                token = token.replace(",", ".")
            } else if (
                parts.size == 2 &&
                parts[1].length == 3 &&
                parts[0].length <= 3
            ) {
                token = token.replace(",", "")
            } else {
                token = token.replace(",", "")
            }
        } else if (
            dots > 0 &&
            (
                dots > 1 ||
                    (
                        dots == 1 &&
                            token.substringAfterLast('.').length == 3 &&
                            token.substringBefore('.').length <= 3
                        )
                )
        ) {
            token = token.replace(".", "")
        }
        val value = try {
            BigDecimal(token)
        } catch (_: NumberFormatException) {
            return null
        }
        val minor = try {
            value.multiply(BigDecimal(100)).setScale(0, RoundingMode.HALF_UP).longValueExact()
        } catch (_: ArithmeticException) {
            return null
        }
        return if (negative) -minor else minor
    }

    private fun normalizeCurrencyOrNull(value: String): String? {
        val normalized = value.trim().uppercase(Locale.ROOT)
        return if (CURRENCY_CODE.matches(normalized)) normalized else null
    }

    private fun currencyIn(raw: String, default: String = "USD"): String {
        for (token in CURRENCY_TOKENS) {
            if (token == "$") {
                if ("$" in raw) return default
                continue
            }
            if (token == "Bs") {
                if ("Bs" in raw) return "VES"
                continue
            }
            val pattern = Regex("\\b${Regex.escape(token)}\\b")
            if (pattern.containsMatchIn(raw)) {
                val normalized = normalizeCurrencyOrNull(token) ?: continue
                return normalized
            }
        }
        return default
    }

    private fun cpSlice(value: String, startCp: Int, endCp: Int): String {
        val length = value.codePointCount(0, value.length)
        val start = startCp.coerceIn(0, length)
        val end = endCp.coerceIn(0, length)
        if (end <= start) return ""
        val startOffset = value.offsetByCodePoints(0, start)
        val endOffset = value.offsetByCodePoints(0, end)
        return value.substring(startOffset, endOffset)
    }

    private fun firstAmount(raw: String, defaultCurrency: String = "USD"): AmountCurrency? {
        for (match in AMOUNT_SCAN.findAll(raw)) {
            val token = match.value
            val normalized = token
                .replace('\u2212', '-')
                .replace('\u2013', '-')
                .replace("$", "")
                .trim()
            val trimmed = normalized.trimEnd('.', ',')
            val firstFour = normalized.take(4)
            if (
                trimmed.length == 4 &&
                firstFour.length == 4 &&
                firstFour.all { it in '0'..'9' }
            ) {
                val year = firstFour.toInt()
                if (year in 1900..2100 && ("202" in normalized || "203" in normalized)) {
                    // Skip years like 2026 when scanning amounts.
                    continue
                }
            }
            val amount = amountMinor(normalized) ?: continue
            val startCp = raw.codePointCount(0, match.range.first)
            val endCp = raw.codePointCount(0, match.range.last + 1)
            val before = cpSlice(raw, maxOf(0, startCp - 12), startCp)
            val after = cpSlice(raw, endCp, endCp + 12)
            val currency = currencyIn(before + token + after, defaultCurrency)
            return AmountCurrency(amount = amount, currency = currency)
        }
        return null
    }

    private fun monthNumber(label: String): Int? {
        val token = label
            .filter { it in 'a'..'z' || it in 'A'..'Z' }
            .lowercase(Locale.ROOT)
            .take(9)
        if (token.isEmpty()) return null
        for ((key, month) in MONTH_ENTRIES) {
            if (token.startsWith(key)) return month
        }
        return null
    }

    private fun daysInMonth(year: Int, month: Int): Int = try {
        YearMonth.of(year, month).lengthOfMonth()
    } catch (_: DateTimeException) {
        31
    }

    private fun resolveDate(
        label: String,
        docDate: LocalDate,
        futureDefault: Boolean = false,
    ): LocalDate? {
        val iso = ISO_DATE.find(label)
        if (iso != null) {
            return try {
                LocalDate.of(
                    iso.groupValues[1].toInt(),
                    iso.groupValues[2].toInt(),
                    iso.groupValues[3].toInt(),
                )
            } catch (_: Exception) {
                null
            }
        }
        val yearMatch = YEAR_ONLY.find(label)
        var month: Int? = null
        var day = 1
        val m = DAY_MONTH.find(label)
        if (m != null) {
            day = m.groupValues[1].toInt()
            month = monthNumber(m.groupValues[2])
        }
        if (month == null) {
            val m2 = MONTH_DAY.find(label)
            if (m2 != null) {
                month = monthNumber(m2.groupValues[1])
                day = m2.groupValues[2].toInt()
            }
        }
        if (month == null) {
            val m3 = MONTH_WORD.find(label)
            if (m3 != null) {
                month = monthNumber(m3.groupValues[1])
            }
        }
        if (month == null) return null
        val year = if (yearMatch != null) {
            yearMatch.groupValues[1].toInt()
        } else if (futureDefault) {
            if (month >= docDate.monthValue) docDate.year else docDate.year + 1
        } else {
            if (
                month > docDate.monthValue ||
                month == docDate.monthValue ||
                docDate.monthValue - month <= 2
            ) {
                docDate.year
            } else {
                docDate.year + 1
            }
        }
        return try {
            val clampedDay = maxOf(1, minOf(day, daysInMonth(year, month)))
            LocalDate.of(year, month, clampedDay)
        } catch (_: Exception) {
            null
        }
    }

    private fun tableRows(lines: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        for (line in lines) {
            val stripped = line.trim()
            if (!stripped.startsWith("|") || !stripped.endsWith("|")) continue
            val cells = stripped.trim('|').split("|").map { it.trim() }
            if (cells.filter { it.isNotEmpty() }.all { SEPARATOR_CELL.matches(it) }) continue
            rows.add(cells)
        }
        return rows
    }

    private fun section(lines: List<String>, headingContains: String): List<String> {
        val collected = mutableListOf<String>()
        var active = false
        val needle = headingContains.lowercase(Locale.ROOT)
        for (line in lines) {
            if (line.startsWith("#")) {
                if (active && collected.isNotEmpty()) break
                active = line.lowercase(Locale.ROOT).contains(needle)
                continue
            }
            if (active) collected.add(line)
        }
        return collected
    }

    private fun docDate(content: String, today: LocalDate): LocalDate {
        val match = UPDATE_DATE.find(content)
        if (match != null) {
            val month = monthNumber(match.groupValues[2])
            if (month != null) {
                val day = match.groupValues[1].toInt()
                for (explicit in EXPLICIT_DATE.findAll(content)) {
                    if (
                        explicit.groupValues[1].toInt() == day &&
                        monthNumber(explicit.groupValues[2]) == month
                    ) {
                        val year = explicit.groupValues[3].toInt()
                        try {
                            return LocalDate.of(
                                year,
                                month,
                                minOf(day, daysInMonth(year, month)),
                            )
                        } catch (_: DateTimeException) {
                            // Try the next candidate, matching the server's ValueError pass.
                        }
                    }
                }
                val candidates = ANY_YEAR.findAll(content)
                    .map { it.value.toInt() }
                    .toSortedSet()
                var bestYear: Int? = null
                var bestDiff = Long.MAX_VALUE
                for (candidate in candidates) {
                    val candidateDate = try {
                        LocalDate.of(
                            candidate,
                            month,
                            minOf(day, daysInMonth(candidate, month)),
                        )
                    } catch (_: DateTimeException) {
                        continue
                    }
                    val diff = abs(ChronoUnit.DAYS.between(candidateDate, today))
                    if (bestYear == null || diff < bestDiff) {
                        bestYear = candidate
                        bestDiff = diff
                    }
                }
                val year = bestYear ?: today.year
                try {
                    return LocalDate.of(year, month, minOf(day, daysInMonth(year, month)))
                } catch (_: DateTimeException) {
                    // Fall through to today.
                }
            }
        }
        return today
    }

    private fun bucketFor(name: String): String? {
        val lowered = name.lowercase(Locale.ROOT)
        for ((word, bucket) in HINT_WORDS) {
            if (word in lowered) return bucket
        }
        return null
    }

    private fun addInterval(start: LocalDate, cadence: String): LocalDate {
        if (cadence == "weekly") return start.plusDays(7L)
        val months = when (cadence) {
            "monthly" -> 1
            "quarterly" -> 3
            "yearly" -> 12
            else -> return start
        }
        val total = start.year * 12 + (start.monthValue - 1) + months
        val year = total / 12
        val month = total % 12 + 1
        val day = minOf(start.dayOfMonth, YearMonth.of(year, month).lengthOfMonth())
        return LocalDate.of(year, month, day)
    }

    private data class EventKey(val name: String, val amountMinor: Long, val direction: String)

    private fun eventNameKey(name: String): String {
        val decomposed = Normalizer.normalize(name, Normalizer.Form.NFKD)
        val ascii = buildString {
            for (ch in decomposed) {
                if (ch.code < 128) append(ch)
            }
        }.lowercase(Locale.ROOT)
        return TOKEN_WORD.findAll(ascii)
            .map { it.value }
            .filter { it !in EVENT_STOP_WORDS }
            .joinToString(" ")
    }

    private fun dedupeEvents(events: List<FrameworkEventDto>): List<FrameworkEventDto> {
        val deduped = mutableListOf<FrameworkEventDto>()
        val seen = HashMap<EventKey, Int>()
        for (event in events) {
            val key = EventKey(eventNameKey(event.name), event.amountMinor, event.direction)
            val index = seen[key]
            if (index == null) {
                seen[key] = deduped.size
                deduped.add(event)
            } else {
                val existing = deduped[index]
                if (existing.includeInProjection && !event.includeInProjection) {
                    deduped[index] = event
                }
            }
        }
        return deduped
    }
}
