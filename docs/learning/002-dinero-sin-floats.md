# 002 — Dinero sin floats: unidades menores enteras

**Estado:** implementado en `py-core` y `fin-api`. La conversión FX sigue fuera de v1.

## 1. La regla

Todo importe se guarda como un entero en la unidad menor de su moneda (`amount_minor`) más un código ISO-4217 de tres letras (`currency`). Nunca se usa `float` para dinero.

Un `float` IEEE-754 no representa `0.10` de forma exacta. Sumar cientos de movimientos acumula error, rompe la igualdad entre el total y la suma de las partes y hace que dos informes del mismo mes discrepen. Un entero no tiene ese problema: la aritmética es exacta y el redondeo queda confinado a bordes explícitos, como la conversión y la presentación.

## 2. `Money` en `py-core`

`packages/py-core/src/py_core/money.py` define un modelo Pydantic `frozen`:

- `amount_minor: int` y `currency: str` de tres caracteres.
- `from_decimal` convierte con `Decimal(str(amount))`, multiplica por 100 y redondea `ROUND_HALF_UP`.
- `to_decimal` divide por 100 y cuantiza a dos decimales.
- `add` y `subtract` rechazan monedas distintas con `cannot combine EUR with USD`.
- `__str__` devuelve `"12.34 EUR"`.

La validación de moneda normaliza con `strip().upper()` y exige tres letras. No consulta la lista oficial ISO-4217: `AAA` pasa la validación de forma aunque no sea una moneda real. Es una limitación conocida, no una promesa de validez.

## 3. Ejemplo trabajado

Para 12,34 EUR:

- `Money.from_decimal("12.34", "eur")` normaliza `eur` a `EUR` y devuelve `amount_minor=1234`.
- `to_decimal()` devuelve `Decimal("12.34")`.
- `__str__` devuelve `"12.34 EUR"`.
- Sumar 2,50 EUR es sumar enteros: `1234 + 250 = 1484`, que se lee `14.84 EUR`.

En la convención de signos de Fin, `1234` es un ingreso de 12,34 EUR y `-1234` es un gasto de 12,34 EUR. Los informes separan por signo: `amount_minor > 0` es ingreso y `amount_minor < 0` es gasto.

`test_money_uses_minor_units` fija exactamente el par 12,34 ↔ 1234. `test_money_rounds_half_up` fija `1.005 USD → 101`: el redondeo es una política explícita, no un artefacto binario.

## 4. En la base de datos y en la API

- `apps/fin-api/src/fin_api/models.py` guarda enteros en todas las entidades de dinero: `opening_balance_minor` en cuentas, `amount_minor` en transacciones, suscripciones y presupuestos, y `target_minor` en metas; todas llevan `currency` como `String(3)`.
- Restricciones: `transactions.amount_minor <> 0`; `subscriptions` y `budgets` exigen `amount_minor > 0`; `goals` exige `target_minor > 0`.
- `apps/fin-api/src/fin_api/schemas.py` declara `amount_minor: int` y normaliza `currency`; un JSON con parte fraccionaria no se acepta como importe.
- Para dinero, la API devuelve enteros y códigos, nunca cadenas formateadas: el formato (`1.234,56 €`) es responsabilidad del cliente.

## 5. La regla de la moneda de la cuenta

Cada cuenta tiene una sola moneda y cada transacción debe coincidir con ella:

- `prepare_transaction` en `apps/fin-api/src/fin_api/entities.py` rechaza una transacción cuya moneda no sea la de la cuenta; en un update sin `currency`, conserva la moneda actual.
- `prepare_account` prohíbe cambiar la moneda de una cuenta que tiene transacciones vivas.
- En CSV, `_parse_row` en `apps/fin-api/src/fin_api/services/csv_import.py` convierte una moneda distinta en error de fila: `currency USD does not match the account currency EUR`.

Así no existen transacciones "medio EUR, medio USD". Una transferencia entre monedas necesitará dos legs y una tasa explícita, que es trabajo posterior.

## 6. Informes de una sola moneda (ADR 0003)

`apps/fin-api/src/fin_api/services/reports.py` filtra por moneda en cada consulta:

- `window_totals` suma solo `Transaction.currency == currency`.
- `_excluded_count` cuenta las transacciones vivas de la ventana con otra moneda y las expone como `excluded_transactions`.
- El informe añade una nota con el texto `"Only {currency} transactions are included; {excluded} transactions in other currencies are excluded because v1 has no FX conversion."`.
- `budget_status` filtra por `Transaction.currency == budget.currency`, y el informe descarta los presupuestos de otra moneda.
- El forecast usa la misma moneda para ingresos, gastos y renovaciones; si no hay historial devuelve `method: insufficient_history`.

No hay conversión, ni tasa del día, ni patrimonio neto multimoneda. La decisión y sus consecuencias están en el [ADR 0003](../decisions/0003-single-currency-reports.md). `test_s4_monthly_report_totals_note_and_subscriptions` cubre un informe EUR con una transacción USD y comprueba la nota y el contador.

## 7. CSV: límites del parseo de importes

`parse_amount` en `services/csv_import.py` acepta formatos bancarios y devuelve unidades menores:

- `1.234,56` y `1,234.56` → `123456`.
- `1,2` → `120`; `1,234` → `123400` (coma de miles, no decimal).
- `(9,99)` → `-999`; `.50` y `,50` → `50`.
- Rechaza `12.345` (más de dos decimales), `0`, `1e5`, `$12.50` y paréntesis desbalanceados.

Los límites del importador son `MAX_CONTENT_BYTES = 10 * 1024 * 1024` y `MAX_DATA_ROWS = 5000`; superarlos devuelve `invalid_input`. `test_parse_amount_accepts_bank_formats`, `test_parse_amount_rejects_invalid_values`, `test_row_count_limit_is_5000` y `test_currency_mismatch_is_a_row_error` fijan el comportamiento.

## 8. Límites conocidos

- Todas las monedas se asumen con dos decimales: `from_decimal` siempre multiplica por 100. Una moneda ISO-4217 con 0 decimales (JPY) o 3 (KWD, TND) no se representa bien todavía; haría falta una tabla de exponentes por moneda.
- La validación comprueba la forma del código, no que pertenezca a la lista ISO-4217.
- No hay FX: informes, presupuestos y forecast son de una sola moneda (ADR 0003).
- `from_decimal` redondea medio hacia arriba; el CSV, en cambio, rechaza más de dos decimales en vez de redondear. Son dos políticas distintas y documentadas por sus tests.

## 9. Referencias

- [ADR 0003 — informes de una sola moneda](../decisions/0003-single-currency-reports.md)
- [ADR 0006 — sincronización con el servidor como autoridad](../decisions/0006-server-authoritative-sync.md)
- Código: [money.py](../../packages/py-core/src/py_core/money.py), [models.py](../../apps/fin-api/src/fin_api/models.py), [entities.py](../../apps/fin-api/src/fin_api/entities.py), [reports.py](../../apps/fin-api/src/fin_api/services/reports.py), [csv_import.py](../../apps/fin-api/src/fin_api/services/csv_import.py)
- Pruebas: [test_money.py](../../packages/py-core/tests/test_money.py), [test_imports.py](../../apps/fin-api/tests/test_imports.py), [test_phase1_reports_contract.py](../../apps/fin-api/tests/test_phase1_reports_contract.py)
- Ver también: [001 — Sincronización sin CRDT](001-sincronizacion-sin-crdt.md)
