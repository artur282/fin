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
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LocalFrameworkParserTest {

    private val today = LocalDate.of(2026, 12, 29)

    private val deterministicWarning =
        "Borrador generado con reglas determinísticas; " +
            "revisá montos, monedas y fechas antes de aplicar."

    @Test
    fun parsesFullSpanishFrameworkDocument() {
        val content = """# Marco de gestión financiera personal

*Documento vivo (v23, actualización 22-dic-2026).*

## Números base

| Concepto | Valor |
|---|---|
| Saldo actual | **1.558 USDC** en Simple Earn flexible ≈ **${'$'}1.559** |
| Sueldo mensual | **${'$'}500/mes** |
| Gastos BCV | gym ${'$'}25 + internet **${'$'}15** + comida ${'$'}12/semana (~${'$'}48) = **${'$'}88/mes** |
| Gastos USDT | OpenCode **${'$'}5/mes** (compartido) |
| Por cobrar | **${'$'}115 USDT** — 110 + 5 |
| Moto | **sin vender** — venta de **${'$'}650** aún sin concretar (no contada en la proyección base) |
| Meta | **${'$'}2.400** al 31-ene · faltan **${'$'}333** sin moto |

Factor neto actual: **0,93488 USDT por cada ${'$'}1** comprado.

## Cobros y eventos conocidos

| Cuándo | Evento | Monto |
|---|---|---|
| Octubre | Cobrar préstamo (te lo devuelven) | **+${'$'}330** |
| Noviembre | Pagar deuda propia | **−${'$'}95** |
| Diciembre | Venta de la moto | **+${'$'}650** — todavía sin vender; no se cuenta hasta cobrarla |

## Próximos hitos

| Fecha | Checkpoint |
|---|---|
| 30-nov | **${'$'}900** ✅ (cerrado) |
| 31-dic | ~**${'$'}1.674** sin moto |
| 31-ene | **${'$'}2.067** sin moto |

## Bolsillo

| Meta | Bolsillo |
|---|---|
| ${'$'}2.400 | ${'$'}333 |
| **${'$'}2.400** | **${'$'}333** |

## Checklist España

- contrato de alquiler → DNI → NUSS

## Reglas operativas

1. El fondo NUNCA financia compras.
2. Revisar el factor cada mes.
- Registrar gastos semanales.

## Notas

Fondos indexados MSCI World. Auditoría trimestral de suscripciones. Cambio de tasas BCV/USDT. Meta mayor: mudanza a España en feb 2027.
""".trimIndent()

        val parsed = LocalFrameworkParser.parse("marco.md", content, "USD", today)

        val expected = FrameworkDraftDto(
            accounts = listOf(
                FrameworkAccountDto(
                    name = "Simple Earn USDC",
                    currency = "USDC",
                    balanceMinor = 155800L,
                    type = "savings",
                ),
            ),
            income = listOf(
                FrameworkEntryDto(
                    name = "Sueldo mensual",
                    amountMinor = 50000L,
                    currency = "USDC",
                    note = "monthly",
                ),
            ),
            expenses = listOf(
                FrameworkEntryDto("OpenCode", 500L, "USDC", "monthly"),
                FrameworkEntryDto("Gym", 2500L, "USDC", "monthly"),
                FrameworkEntryDto("Internet", 1500L, "USDC", "monthly"),
                FrameworkEntryDto("Comida", 1200L, "USDC", "weekly"),
            ),
            categories = listOf(
                FrameworkCategoryDto("Gym", "wants"),
                FrameworkCategoryDto("Internet", "needs"),
                FrameworkCategoryDto("Comida", "needs"),
                FrameworkCategoryDto("OpenCode", "wants"),
            ),
            goal = FrameworkGoalDto(
                name = "Meta 2400.00 USDC",
                targetMinor = 240000L,
                currency = "USDC",
                targetDate = "2027-01-31",
            ),
            milestones = listOf(
                FrameworkMilestoneDto("Hito 30-nov", 90000L, "2026-11-30"),
                FrameworkMilestoneDto("Hito 31-dic", 167400L, "2026-12-31"),
                FrameworkMilestoneDto("Hito 31-ene", 206700L, "2027-01-31"),
            ),
            plannedEvents = listOf(
                FrameworkEventDto(
                    name = "Por cobrar",
                    date = "2026-12-22",
                    direction = "income",
                    amountMinor = 11500L,
                    currency = "USDT",
                    scenario = "base",
                    includeInProjection = true,
                    recurrence = "none",
                ),
                FrameworkEventDto(
                    name = "Venta de moto",
                    date = "2026-12-31",
                    direction = "income",
                    amountMinor = 65000L,
                    currency = "USDC",
                    scenario = "moto",
                    includeInProjection = false,
                    recurrence = "none",
                ),
                FrameworkEventDto(
                    name = "Cobrar préstamo (te lo devuelven)",
                    date = "2026-10-01",
                    direction = "income",
                    amountMinor = 33000L,
                    currency = "USDC",
                    scenario = "base",
                    includeInProjection = true,
                    recurrence = "none",
                ),
                FrameworkEventDto(
                    name = "Pagar deuda propia",
                    date = "2026-11-01",
                    direction = "expense",
                    amountMinor = 9500L,
                    currency = "USDC",
                    scenario = "base",
                    includeInProjection = true,
                    recurrence = "none",
                ),
            ),
            investments = listOf(
                FrameworkInvestmentDto(
                    name = "Fondos indexados MSCI World",
                    assetClass = "fund",
                    investedMinor = 0L,
                    currentValueMinor = 0L,
                    currency = "USDC",
                    symbol = "MSCI World",
                ),
            ),
            reminders = listOf(
                FrameworkReminderDto("España: - contrato de alquiler", "2027-02-20", "none"),
                FrameworkReminderDto("España: DNI", "2027-02-20", "none"),
                FrameworkReminderDto("España: NUSS", "2027-02-20", "none"),
                FrameworkReminderDto(
                    "Auditoría trimestral de suscripciones",
                    "2027-03-29",
                    "quarterly",
                ),
                FrameworkReminderDto(
                    "Revisar tasas BCV/USDT y recalcular el factor",
                    "2027-01-29",
                    "monthly",
                ),
            ),
            conversion = FrameworkConversionDto(
                fromCurrency = "USD",
                toCurrency = "USDT",
                rateMicros = 934880L,
                date = "2026-12-22",
            ),
            pocketScenarios = listOf(
                FrameworkPocketDto(goalMinor = 240000L, currency = "USDC", pocketMinor = 33300L),
                FrameworkPocketDto(goalMinor = 240000L, currency = "USDC", pocketMinor = 33300L),
            ),
            rules = listOf(
                "1. El fondo NUNCA financia compras.",
                "2. Revisar el factor cada mes.",
                "- Registrar gastos semanales.",
            ),
            checklist = listOf(
                "- contrato de alquiler",
                "DNI",
                "NUSS",
            ),
        )

        assertEquals(expected, parsed.draft)
        assertEquals(listOf(deterministicWarning), parsed.warnings)
    }

    @Test
    fun parsesRealisticUserFrameworkSampleFromServerTests() {
        val content = """# Marco de gestión financiera personal — Luis

*Documento vivo (v22, actualización 22-dic; fondo 1.558 USDC en Simple Earn flexible;
por cobrar ${'$'}115; moto aún sin vender; proyección ${'$'}2.067 al 31-ene sin moto).*

Meta mayor: mudanza a España en feb 2027.

## Números base (22-dic-2026)

| Concepto | Valor |
|---|---|
| Saldo actual | **1.558 USDC** en Simple Earn flexible ≈ **${'$'}1.559** (22-dic) |
| Por cobrar | **${'$'}115 USDT** — 110 + 5 |
| Pendiente pagar | ninguno |
| Moto | **sin vender** — venta de **${'$'}650** aún sin concretar (no contada en la proyección base) |
| Sueldo mensual | **${'$'}500/mes** |
| Gastos BCV | gym ${'$'}25 + internet **${'$'}15** + comida ${'$'}12/semana (~${'$'}48) = **${'$'}88/mes** |
| Gastos USDT | OpenCode **${'$'}5/mes** (compartido) |
| Meta | **${'$'}2.400** al 31-ene · faltan **${'$'}333** sin moto |

Factor neto actual: **0,93488 USDT por cada ${'$'}1** comprado.

## Cobros y eventos conocidos

| Cuándo | Evento | Monto |
|---|---|---|
| Octubre | Cobrar préstamo (te lo devuelven) | **+${'$'}330** |
| Noviembre | Pagar deuda propia | **−${'$'}95** |
| Diciembre | Venta de la moto | **+${'$'}650** — todavía sin vender; no se cuenta hasta cobrarla |
| Diciembre | Aguinaldo (neto de gastos) | **+${'$'}310** — ya en el fondo |
| Diciembre | Te deben | **+${'$'}115** (110 + 5) — pendientes |

## Próximos hitos

| Fecha | Checkpoint |
|---|---|
| 30-nov | **${'$'}900** ✅ (cerrado) |
| 31-dic | ~**${'$'}1.674** sin moto |
| 31-ene | **${'$'}2.067** sin moto |
""".trimIndent()

        val parsed = LocalFrameworkParser.parse(
            "marco.md",
            content,
            "USD",
            LocalDate.of(2026, 12, 22),
        )

        val expected = FrameworkDraftDto(
            accounts = listOf(
                FrameworkAccountDto(
                    name = "Simple Earn USDC",
                    currency = "USDC",
                    balanceMinor = 155800L,
                    type = "savings",
                ),
            ),
            income = listOf(
                FrameworkEntryDto("Sueldo mensual", 50000L, "USDC", "monthly"),
            ),
            expenses = listOf(
                FrameworkEntryDto("OpenCode", 500L, "USDC", "monthly"),
                FrameworkEntryDto("Gym", 2500L, "USDC", "monthly"),
                FrameworkEntryDto("Internet", 1500L, "USDC", "monthly"),
                FrameworkEntryDto("Comida", 1200L, "USDC", "weekly"),
            ),
            categories = listOf(
                FrameworkCategoryDto("Gym", "wants"),
                FrameworkCategoryDto("Internet", "needs"),
                FrameworkCategoryDto("Comida", "needs"),
                FrameworkCategoryDto("OpenCode", "wants"),
            ),
            goal = FrameworkGoalDto("Meta 2400.00 USDC", 240000L, "USDC", "2027-01-31"),
            milestones = listOf(
                FrameworkMilestoneDto("Hito 30-nov", 90000L, "2026-11-30"),
                FrameworkMilestoneDto("Hito 31-dic", 167400L, "2026-12-31"),
                FrameworkMilestoneDto("Hito 31-ene", 206700L, "2027-01-31"),
            ),
            plannedEvents = listOf(
                FrameworkEventDto(
                    name = "Por cobrar",
                    date = "2026-12-22",
                    direction = "income",
                    amountMinor = 11500L,
                    currency = "USDT",
                    scenario = "base",
                    includeInProjection = true,
                    recurrence = "none",
                ),
                FrameworkEventDto(
                    name = "Venta de moto",
                    date = "2026-12-31",
                    direction = "income",
                    amountMinor = 65000L,
                    currency = "USDC",
                    scenario = "moto",
                    includeInProjection = false,
                    recurrence = "none",
                ),
                FrameworkEventDto(
                    name = "Cobrar préstamo (te lo devuelven)",
                    date = "2026-10-01",
                    direction = "income",
                    amountMinor = 33000L,
                    currency = "USDC",
                    scenario = "base",
                    includeInProjection = true,
                    recurrence = "none",
                ),
                FrameworkEventDto(
                    name = "Pagar deuda propia",
                    date = "2026-11-01",
                    direction = "expense",
                    amountMinor = 9500L,
                    currency = "USDC",
                    scenario = "base",
                    includeInProjection = true,
                    recurrence = "none",
                ),
                FrameworkEventDto(
                    name = "Aguinaldo (neto de gastos)",
                    date = "2026-12-01",
                    direction = "income",
                    amountMinor = 31000L,
                    currency = "USDC",
                    scenario = "base",
                    includeInProjection = true,
                    recurrence = "none",
                ),
                FrameworkEventDto(
                    name = "Te deben",
                    date = "2026-12-01",
                    direction = "income",
                    amountMinor = 11500L,
                    currency = "USDC",
                    scenario = "base",
                    includeInProjection = true,
                    recurrence = "none",
                ),
            ),
            conversion = FrameworkConversionDto("USD", "USDT", 934880L, "2026-12-22"),
        )

        assertEquals(expected, parsed.draft)
        assertEquals(listOf(deterministicWarning), parsed.warnings)
    }

    @Test
    fun parsesEnglishDocumentWithTheServerRecognizedTokens() {
        val content = """# Personal finance framework

## Checklist

- passport -> visa -> bank account

## Notes

gym **${'$'}25** and internet **${'$'}20** monthly, OpenCode **${'$'}10/mes**, MSCI World indexados.

Goal fallback: Meta savings ${'$'}1.200.
""".trimIndent()

        val parsed = LocalFrameworkParser.parse("framework.md", content, "USD", today)

        val expected = FrameworkDraftDto(
            expenses = listOf(
                FrameworkEntryDto("Gym", 2500L, "USD", "monthly"),
                FrameworkEntryDto("Internet", 2000L, "USD", "monthly"),
                FrameworkEntryDto("OpenCode", 1000L, "USD", "monthly"),
            ),
            categories = listOf(
                FrameworkCategoryDto("Gym", "wants"),
                FrameworkCategoryDto("Internet", "needs"),
                FrameworkCategoryDto("OpenCode", "wants"),
            ),
            goal = FrameworkGoalDto(
                name = "Meta 1.200. USD",
                targetMinor = 120000L,
                currency = "USD",
                targetDate = "2027-06-27",
            ),
            investments = listOf(
                FrameworkInvestmentDto(
                    name = "Fondos indexados MSCI World",
                    assetClass = "fund",
                    investedMinor = 0L,
                    currentValueMinor = 0L,
                    currency = "USD",
                    symbol = "MSCI World",
                ),
            ),
            reminders = listOf(
                FrameworkReminderDto("España: - passport", "2027-02-20", "none"),
                FrameworkReminderDto("España: visa", "2027-02-20", "none"),
                FrameworkReminderDto("España: bank account", "2027-02-20", "none"),
            ),
            checklist = listOf("- passport", "visa", "bank account"),
        )

        assertEquals(expected, parsed.draft)
        assertEquals(
            listOf(
                "No se encontró un factor de conversión explícito en el documento.",
                "El documento menciona OpenCode con \$5/mes y \$10/mes; revisar cuál es el monto vigente.",
                "No se detectó un saldo inicial de cuenta; agregá las cuentas manualmente si faltan.",
                deterministicWarning,
            ),
            parsed.warnings,
        )
    }

    @Test
    fun usesBaseCurrencyWhenLineOmitsItsCurrency() {
        val content = """## Números base

| Concepto | Valor |
|---|---|
| Fondo | 250,50 |
| Sueldo mensual | 1000 |
| Meta | 5000 al 31-dic |
| Pendiente pagar | 75,5 |
""".trimIndent()

        val parsed = LocalFrameworkParser.parse("omitted.md", content, "EUR", today)

        val expected = FrameworkDraftDto(
            accounts = listOf(
                FrameworkAccountDto(
                    name = "Fondo EUR",
                    currency = "EUR",
                    balanceMinor = 25050L,
                    type = "savings",
                ),
            ),
            income = listOf(
                FrameworkEntryDto("Sueldo mensual", 100000L, "EUR", "monthly"),
            ),
            goal = FrameworkGoalDto("Meta 5000.00 EUR", 500000L, "EUR", "2026-12-31"),
            plannedEvents = listOf(
                FrameworkEventDto(
                    name = "Pendiente pagar",
                    date = "2026-12-29",
                    direction = "expense",
                    amountMinor = 7550L,
                    currency = "EUR",
                    scenario = "base",
                    includeInProjection = true,
                    recurrence = "none",
                ),
            ),
        )

        assertEquals(expected, parsed.draft)
        assertEquals(
            listOf(
                "No se encontró un factor de conversión explícito en el documento.",
                deterministicWarning,
            ),
            parsed.warnings,
        )
    }

    @Test
    fun malformedLinesProduceWarningsWithoutThrowing() {
        val content = """# Broken framework

Prose: OpenCode ${'$'}10/mes. Aportes 393 vs 408. Bases 412 vs 401.

| Concepto | Valor |
|---|---|
| Sueldo mensual | sin monto |
| Saldo actual | 0 |
| Meta | ${'$'}0 al 32-xyz |
| Por cobrar | nada |
| Gastos BCV | ${'$'}10 + ${'$'}20 |
| Pendiente pagar | ninguno |
| OpenCode | ${'$'}10/mes |

## Cobros y eventos conocidos

| Cuándo | Evento | Monto |
|---|---|---|
| 32-foo | Evento raro | ${'$'}50 |
| Enero | Tachado | ~~${'$'}10~~ |
| Febrero | Ya gastado | ${'$'}20 ya gastado |
| Marzo | Cero | ${'$'}0 |

## Próximos hitos

| Fecha | Checkpoint |
|---|---|
| 31-xxx | ${'$'}100 |
| 31-dic | ${'$'}0 |

## Bolsillo

| Meta | Bolsillo |
|---|---|
| nada | ${'$'}10 |

## Checklist

- sin flecha

## Reglas operativas

texto sin viñeta
""".trimIndent()

        val parsed = LocalFrameworkParser.parse("broken.md", content, "USD", today)

        val expected = FrameworkDraftDto(
            expenses = listOf(
                FrameworkEntryDto("OpenCode", 1000L, "USD", "monthly"),
            ),
            categories = listOf(
                FrameworkCategoryDto("OpenCode", "wants"),
            ),
        )

        assertEquals(expected, parsed.draft)
        assertEquals(
            listOf(
                "No se encontró un factor de conversión explícito en el documento.",
                "El documento menciona OpenCode con \$5/mes y \$10/mes; revisar cuál es el monto vigente.",
                "El documento mezcla aportes de enero (\$393 vs \$408); revisar la base antes de aplicar.",
                "El documento usa bases de conversión distintas (\$412 vs \$401 convertidos a USDT).",
                "No se detectó un saldo inicial de cuenta; agregá las cuentas manualmente si faltan.",
                "No se detectó una meta principal con monto; el borrador no creará un goal.",
                deterministicWarning,
            ),
            parsed.warnings,
        )
    }

    @Test
    fun arbitraryTextReturnsAnEmptyDraftWithWarnings() {
        val parsed = LocalFrameworkParser.parse(
            "notes.txt",
            "just some words\n|||\n|broken",
            "EUR",
            today,
        )

        assertEquals(FrameworkDraftDto(), parsed.draft)
        assertEquals(
            listOf(
                "No se encontró un factor de conversión explícito en el documento.",
                "No se detectó un saldo inicial de cuenta; agregá las cuentas manualmente si faltan.",
                "No se detectó una meta principal con monto; el borrador no creará un goal.",
                deterministicWarning,
            ),
            parsed.warnings,
        )
    }

    @Test
    fun emptyInputFollowsTheServerRouteValidation() {
        for (content in listOf("", "   \n\t")) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                LocalFrameworkParser.parse("framework.md", content, "EUR", today)
            }
            assertEquals("document is empty", error.message)
        }
    }

    @Test
    fun unsupportedFileTypeFollowsTheServerRouteValidation() {
        for (filename in listOf("marco.docx", "marco", ".md", "marco.md.")) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                LocalFrameworkParser.parse(filename, "hola", "EUR", today)
            }
            assertEquals(
                "only .md and .txt framework documents are supported",
                error.message,
            )
        }
        // .markdown is accepted by the server route too.
        val parsed = LocalFrameworkParser.parse("marco.markdown", "hola", "EUR", today)
        assertEquals(FrameworkDraftDto(), parsed.draft)
    }
}
