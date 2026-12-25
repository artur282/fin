"""Deterministic + optional AI parser for uploaded financial framework documents."""

from __future__ import annotations

import json
import re
import unicodedata
from datetime import date, timedelta
from decimal import ROUND_HALF_UP, Decimal, InvalidOperation
from uuid import UUID

from py_core.ai.types import Message, Role
from py_core.errors import AppError
from pydantic import ValidationError
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.schemas import (
    FrameworkAccountDraft,
    FrameworkCategoryDraft,
    FrameworkConversionDraft,
    FrameworkDraft,
    FrameworkEntryDraft,
    FrameworkEventDraft,
    FrameworkGoalDraft,
    FrameworkInvestmentDraft,
    FrameworkMilestoneDraft,
    FrameworkPocketDraft,
    FrameworkReminderDraft,
    normalize_currency,
)
from fin_api.services.ai_gateway import _call_provider, _load_provider
from fin_api.services.periods import utc_today
from fin_api.services.planning import add_interval

_MONTHS = {
    "ene": 1,
    "jan": 1,
    "enero": 1,
    "feb": 2,
    "febrero": 2,
    "mar": 3,
    "marzo": 3,
    "abr": 4,
    "apr": 4,
    "abril": 4,
    "may": 5,
    "mayo": 5,
    "jun": 6,
    "junio": 6,
    "jul": 7,
    "julio": 7,
    "ago": 8,
    "aug": 8,
    "agosto": 8,
    "sep": 9,
    "sept": 9,
    "septiembre": 9,
    "oct": 10,
    "octubre": 10,
    "nov": 11,
    "noviembre": 11,
    "dic": 12,
    "dec": 12,
    "diciembre": 12,
}
_CURRENCY_TOKENS = ("USDC", "USDT", "USD", "EUR", "GBP", "VES", "BTC", "Bs", "$")
_HINT_WORDS = (
    ("comida", "needs"),
    ("internet", "needs"),
    ("gym", "wants"),
    ("opencode", "wants"),
    ("suscrip", "wants"),
    ("alquiler", "needs"),
    ("renta", "needs"),
    ("transporte", "needs"),
)


def _strip_md(value: str) -> str:
    return value.replace("**", "").replace("__", "").replace("`", "").strip()


def _amount_minor(raw: str) -> int | None:
    """Parse a Spanish/English money string to integer minor units (2 decimals)."""

    cleaned = (
        raw.replace(chr(0x2212), "-").replace(chr(0x2013), "-").replace("$", "").replace(" ", "")
    )
    match = re.search(r"[-+]?\d[\d.,]*", cleaned)
    if match is None:
        return None
    token = match.group(0)
    negative = token.startswith("-")
    token = token.lstrip("+-")
    if "," in token and "." in token:
        if token.rfind(",") > token.rfind("."):
            token = token.replace(".", "").replace(",", ".")
        else:
            token = token.replace(",", "")
    elif "," in token:
        if token.count(",") == 1 and len(token.split(",")[-1]) in (1, 2):
            token = token.replace(",", ".")
        elif (
            token.count(",") == 1
            and len(token.split(",")[-1]) == 3
            and len(token.split(",")[0]) <= 3
        ):
            token = token.replace(",", "")
        else:
            token = token.replace(",", "")
    elif "." in token and (
        token.count(".") > 1
        or (
            token.count(".") == 1
            and len(token.split(".")[-1]) == 3
            and len(token.split(".")[0]) <= 3
        )
    ):
        token = token.replace(".", "")
    try:
        value = Decimal(token)
    except InvalidOperation:
        return None
    minor = int((value * 100).quantize(Decimal("1"), rounding=ROUND_HALF_UP))
    return -minor if negative else minor


def _currency_in(raw: str, default: str = "USD") -> str:
    for token in _CURRENCY_TOKENS:
        if token == "$":
            if "$" in raw:
                return default
            continue
        if re.search(rf"\b{re.escape(token)}\b", raw) or (token in ("Bs",) and "Bs" in raw):
            if token == "Bs":
                return "VES"
            try:
                return normalize_currency(token)
            except ValueError:
                continue
    return default


def _first_amount(raw: str, default_currency: str = "USD") -> tuple[int, str] | None:
    matches = list(re.finditer(r"[-+\u2212\u2013]?\s*\$?\s*\d[\d.,]*", raw))
    for match in matches:
        token = match.group(0)
        normalized = (
            token.replace(chr(0x2212), "-").replace(chr(0x2013), "-").replace("$", "").strip()
        )
        if (
            len(normalized.rstrip(".,")) == 4
            and normalized[:4].isdigit()
            and 1900 <= int(normalized[:4]) <= 2100
            and ("202" in normalized or "203" in normalized)
        ):
            # Skip years like 2026 when scanning amounts.
            continue
        amount = _amount_minor(normalized)
        if amount is None:
            continue
        before = raw[max(0, match.start() - 12) : match.start()]
        after = raw[match.end() : match.end() + 12]
        currency = _currency_in(before + token + after, default_currency)
        return amount, currency
    return None


def _month_number(label: str) -> int | None:
    token = re.sub(r"[^a-zA-Z]", "", label).lower()[:9]
    if not token:
        return None
    for key in sorted(_MONTHS, key=len, reverse=True):
        if token.startswith(key):
            return _MONTHS[key]
    return None


def _resolve_date(label: str, doc_date: date, *, future_default: bool = False) -> date | None:
    """Resolve labels like 31-ene, 14-dic, feb 2027, 2027-01-31."""

    iso = re.search(r"(20\d{2})-(\d{2})-(\d{2})", label)
    if iso:
        try:
            return date(int(iso.group(1)), int(iso.group(2)), int(iso.group(3)))
        except ValueError:
            return None
    year_match = re.search(r"(20\d{2})", label)
    month = None
    day = 1
    m = re.search(r"(\d{1,2})\s*[-/ ]?\s*([a-zA-Záéíóú]{3,})", label)
    if m:
        day = int(m.group(1))
        month = _month_number(m.group(2))
    if month is None:
        m2 = re.search(r"([a-zA-Záéíóú]{3,})\s+(\d{1,2})", label)
        if m2:
            month = _month_number(m2.group(1))
            day = int(m2.group(2))
    if month is None:
        m3 = re.search(r"([a-zA-Záéíóú]{3,})", label)
        if m3:
            month = _month_number(m3.group(1))
    if month is None:
        return None
    if year_match:
        year = int(year_match.group(1))
    elif future_default or (day == 1 and label.strip().lower() == label.strip().lower() and False):
        year = doc_date.year if month >= doc_date.month else doc_date.year + 1
    else:
        if month > doc_date.month or month == doc_date.month or doc_date.month - month <= 2:
            year = doc_date.year
        else:
            year = doc_date.year + 1
    try:
        day = max(1, min(day, _days_in_month(year, month)))
        return date(year, month, day)
    except ValueError:
        return None


def _days_in_month(year: int, month: int) -> int:
    if month == 12:
        return 31
    return (date(year, month + 1, 1) - timedelta(days=1)).day


def _table_rows(lines: list[str]) -> list[list[str]]:
    rows: list[list[str]] = []
    for line in lines:
        stripped = line.strip()
        if not stripped.startswith("|") or not stripped.endswith("|"):
            continue
        cells = [cell.strip() for cell in stripped.strip("|").split("|")]
        if all(re.fullmatch(r":?-{2,}:?", cell) for cell in cells if cell):
            continue
        rows.append(cells)
    return rows


def _section(lines: list[str], heading_contains: str) -> list[str]:
    collected: list[str] = []
    active = False
    for line in lines:
        if line.startswith("#"):
            if active and collected:
                break
            active = heading_contains.lower() in line.lower()
            continue
        if active:
            collected.append(line)
    return collected


def _doc_date(content: str) -> date:
    match = re.search(r"actualizaci[oó]n\s+(\d{1,2})-([a-zA-Z]{3,})", content, re.IGNORECASE)
    if match:
        month = _month_number(match.group(2))
        if month:
            day = int(match.group(1))
            # Prefer an explicit date with the same day/month elsewhere in the document
            # (for example "Números base (22-dic-2026)").
            for explicit in re.finditer(
                r"\b(\d{1,2})\s*[-/ ]\s*([a-zA-Z]{3,})\s*[-/ ]\s*(20\d{2})\b", content
            ):
                if int(explicit.group(1)) == day and _month_number(explicit.group(2)) == month:
                    year = int(explicit.group(3))
                    try:
                        return date(year, month, min(day, _days_in_month(year, month)))
                    except ValueError:
                        pass
            # Otherwise pick the year that puts the update date closest to today;
            # never the first unrelated year mentioned later in the document.
            today = utc_today()
            candidates = sorted(
                {int(year_text) for year_text in re.findall(r"\b(20\d{2})\b", content)}
            )
            if candidates:
                year = min(
                    candidates,
                    key=lambda candidate: abs(
                        (
                            date(candidate, month, min(day, _days_in_month(candidate, month)))
                            - today
                        ).days
                    ),
                )
            else:
                year = today.year
            try:
                return date(year, month, min(day, _days_in_month(year, month)))
            except ValueError:
                pass
    return utc_today()


def _bucket_for(name: str) -> str | None:
    lowered = name.lower()
    for word, bucket in _HINT_WORDS:
        if word in lowered:
            return bucket
    return None


def parse_framework_deterministic(
    content: str, filename: str = "framework.md"
) -> tuple[FrameworkDraft, list[str]]:
    """Extract a framework draft from a markdown/text document without AI."""

    lines = content.splitlines()
    rows = _table_rows(lines)
    doc_date = _doc_date(content)
    warnings: list[str] = []

    accounts: list[FrameworkAccountDraft] = []
    income: list[FrameworkEntryDraft] = []
    expenses: list[FrameworkEntryDraft] = []
    categories: list[FrameworkCategoryDraft] = []
    planned_events: list[FrameworkEventDraft] = []
    milestones: list[FrameworkMilestoneDraft] = []
    pocket_scenarios: list[FrameworkPocketDraft] = []
    investments: list[FrameworkInvestmentDraft] = []
    reminders: list[FrameworkReminderDraft] = []
    rules: list[str] = []
    checklist: list[str] = []
    conversion: FrameworkConversionDraft | None = None
    goal: FrameworkGoalDraft | None = None

    base_currency = "USD"

    # --- main numbers table (Concepto | Valor) ---
    numbers_section = _section(lines, "números base") or _section(lines, "numeros base")
    number_rows = _table_rows(numbers_section) if numbers_section else rows
    for cells in number_rows:
        if len(cells) < 2:
            continue
        label = _strip_md(cells[0])
        value = _strip_md(cells[1])
        lowered = label.lower()
        if "saldo actual" in lowered or lowered == "fondo":
            parsed = _first_amount(value, base_currency)
            if parsed and parsed[0] != 0:
                amount, currency = parsed
                accounts.append(
                    FrameworkAccountDraft(
                        name="Simple Earn USDC" if currency == "USDC" else f"Fondo {currency}",
                        currency=currency,
                        balance_minor=abs(amount),
                        type="savings",
                    )
                )
                base_currency = currency
        elif "sueldo" in lowered:
            parsed = _first_amount(value, base_currency)
            if parsed:
                amount, currency = parsed
                income.append(
                    FrameworkEntryDraft(
                        name="Sueldo mensual",
                        amount_minor=abs(amount),
                        currency=currency,
                        note="monthly",
                    )
                )
        elif "gastos bcv" in lowered:
            # A breakdown such as "gym $25 + internet $15 + ..." is parsed from the
            # itemized mentions below; adding the aggregate row would duplicate them.
            if "+" in value or "=" in value:
                continue
            parsed = _first_amount(value, base_currency)
            if parsed:
                amount, currency = parsed
                expenses.append(
                    FrameworkEntryDraft(
                        name="Gastos BCV",
                        amount_minor=abs(amount),
                        currency=currency,
                        note="monthly",
                    )
                )
        elif "gastos usdt" in lowered or "opencode" in lowered:
            parsed = _first_amount(value, base_currency)
            if parsed:
                amount, currency = parsed
                expenses.append(
                    FrameworkEntryDraft(
                        name="OpenCode", amount_minor=abs(amount), currency=currency, note="monthly"
                    )
                )
        elif "por cobrar" in lowered:
            parsed = _first_amount(value, base_currency)
            if parsed and parsed[0] != 0:
                amount, currency = parsed
                planned_events.append(
                    FrameworkEventDraft(
                        name="Por cobrar",
                        date=doc_date,
                        direction="income" if amount > 0 else "expense",
                        amount_minor=abs(amount),
                        currency=currency,
                        scenario="base",
                        include_in_projection=True,
                    )
                )
        elif "moto" in lowered and ("sin vender" in value.lower() or "venta" in lowered):
            parsed = _first_amount(value, base_currency)
            if parsed and parsed[0] != 0:
                amount, currency = parsed
                planned_events.append(
                    FrameworkEventDraft(
                        name="Venta de moto",
                        date=date(doc_date.year, 12, 31) if doc_date.month == 12 else doc_date,
                        direction="income",
                        amount_minor=abs(amount),
                        currency=currency,
                        scenario="moto",
                        include_in_projection=False,
                    )
                )
        elif "meta" in lowered:
            parsed = _first_amount(value, base_currency)
            date_hint = re.search(r"al\s+([^·|]+)", value)
            target = (
                _resolve_date(date_hint.group(1), doc_date, future_default=True)
                if date_hint
                else None
            )
            if target is None or target < utc_today():
                target = utc_today() + timedelta(days=180)
            if parsed and parsed[0] > 0:
                amount, currency = parsed
                goal = FrameworkGoalDraft(
                    name=f"Meta {amount / 100:.2f} {currency}",
                    target_minor=amount,
                    currency=currency,
                    target_date=target,
                )
        elif ("pendiente pagar" in lowered or "pagar" in lowered) and not any(
            word in value.lower() for word in ("ninguno", "ninguna", "0")
        ):
            parsed = _first_amount(value, base_currency)
            if parsed and parsed[0] != 0:
                amount, currency = parsed
                planned_events.append(
                    FrameworkEventDraft(
                        name=label or "Pago pendiente",
                        date=doc_date,
                        direction="expense" if amount > 0 else "income",
                        amount_minor=abs(amount),
                        currency=currency,
                    )
                )

    # --- itemized fixed expenses mentioned in prose ---
    for pattern, name, week in (
        (r"gym\s+\*{0,2}\$?\s*(\d[\d.,]*)", "Gym", False),
        (r"internet\s+\*{0,2}\$?\s*(\d[\d.,]*)", "Internet", False),
        (r"comida\s+\*{0,2}\$?\s*(\d[\d.,]*)", "Comida", True),
        (r"OpenCode\s+\*{0,2}\$?\s*(\d[\d.,]*)", "OpenCode", False),
    ):
        match = re.search(pattern, content, re.IGNORECASE)
        if match:
            item_amount = _amount_minor(match.group(1))
            if item_amount:
                note = "weekly" if week else "monthly"
                if name not in {item.name for item in expenses}:
                    expenses.append(
                        FrameworkEntryDraft(
                            name=name,
                            amount_minor=abs(item_amount),
                            currency=base_currency,
                            note=note,
                        )
                    )
                bucket = _bucket_for(name)
                if bucket and name not in {item.name for item in categories}:
                    categories.append(FrameworkCategoryDraft(name=name, bucket=bucket))

    for entry in expenses:
        bucket = _bucket_for(entry.name)
        if bucket and entry.name not in {item.name for item in categories}:
            categories.append(FrameworkCategoryDraft(name=entry.name, bucket=bucket))

    # --- goal + milestones from "Próximos hitos" ---
    if goal is None:
        goal_match = re.search(r"Meta[^\n]*?\$\s*([\d][\d.,]*)", content, re.IGNORECASE)
        if goal_match:
            goal_amount = _amount_minor(goal_match.group(1))
            if goal_amount and goal_amount > 0:
                goal = FrameworkGoalDraft(
                    name=f"Meta {goal_match.group(1)} {base_currency}",
                    target_minor=goal_amount,
                    currency=base_currency,
                    target_date=utc_today() + timedelta(days=180),
                )

    milestone_lines = _section(lines, "hitos")
    for cells in _table_rows(milestone_lines):
        if len(cells) < 2:
            continue
        date_label = _strip_md(cells[0])
        parsed_date = _resolve_date(date_label, doc_date)
        parsed_amount = _first_amount(_strip_md(cells[1]), base_currency)
        if parsed_date is None or parsed_amount is None or parsed_amount[0] <= 0:
            continue
        milestones.append(
            FrameworkMilestoneDraft(
                name=f"Hito {date_label}".strip(),
                target_minor=abs(parsed_amount[0]),
                target_date=parsed_date,
            )
        )

    # --- known events table (month | event | amount) ---
    event_lines = _section(lines, "cobros y eventos")
    for cells in _table_rows(event_lines):
        if len(cells) < 3:
            continue
        when = _strip_md(cells[0])
        event_name = _strip_md(cells[1])
        raw_amount = _strip_md(cells[2])
        if not when or when.lower().startswith("cuándo") or when.lower().startswith("cuando"):
            continue
        if not event_name or "~~" in cells[2] or "ya gastado" in raw_amount.lower():
            continue
        parsed_date = _resolve_date(when, doc_date)
        parsed_amount = _first_amount(raw_amount, base_currency)
        if parsed_date is None or parsed_amount is None or parsed_amount[0] == 0:
            continue
        amount, currency = parsed_amount
        lowered_name = event_name.lower()
        scenario = "moto" if "moto" in lowered_name else "base"
        include = not (
            scenario == "moto"
            and ("sin vender" in raw_amount.lower() or "no se cuenta" in cells[2].lower())
        )
        if not any(
            ev.name.lower() == event_name.lower() and ev.amount_minor == abs(amount)
            for ev in planned_events
        ):
            planned_events.append(
                FrameworkEventDraft(
                    name=event_name.strip(),
                    date=parsed_date,
                    direction="income" if amount > 0 else "expense",
                    amount_minor=abs(amount),
                    currency=currency,
                    scenario=scenario,
                    include_in_projection=include,
                )
            )

    # --- pocket scenarios table (goal | pocket) ---
    pocket_lines = _section(lines, "bolsillo")
    for cells in _table_rows(pocket_lines):
        if len(cells) < 2:
            continue
        goal_parsed = _first_amount(_strip_md(cells[0]), base_currency)
        pocket_parsed = _first_amount(_strip_md(cells[1]), base_currency)
        if goal_parsed and pocket_parsed:
            pocket_scenarios.append(
                FrameworkPocketDraft(
                    goal_minor=abs(goal_parsed[0]),
                    currency=goal_parsed[1],
                    pocket_minor=abs(pocket_parsed[0]),
                )
            )

    # --- conversion factor ---
    factor_match = re.search(
        r"factor neto actual:[^0-9]*(\d+[.,]\d+)", content, re.IGNORECASE
    ) or re.search(r"(\d+[.,]\d+)\s*USDT por cada", content, re.IGNORECASE)
    if factor_match:
        try:
            factor = Decimal(factor_match.group(1).replace(",", "."))
            rate_micros = int(
                (factor * Decimal(1_000_000)).quantize(Decimal("1"), rounding=ROUND_HALF_UP)
            )
            if rate_micros > 0:
                after = content[factor_match.end() : factor_match.end() + 80]
                window = content[max(0, factor_match.start() - 80) : factor_match.end() + 80]
                to_match = re.search(r"\b([A-Za-z]{3,10})\b", after)
                to_currency = "USDT"
                if to_match and to_match.group(1).lower() not in _MONTHS:
                    try:
                        to_currency = normalize_currency(to_match.group(1))
                    except ValueError:
                        to_currency = "USDT"
                from_currency = "USD"
                explicit_from = re.search(r"por cada\s+1\s+([A-Za-z]{3,10})\b", after)
                if explicit_from and explicit_from.group(1).lower() not in _MONTHS:
                    try:
                        from_currency = normalize_currency(explicit_from.group(1))
                    except ValueError:
                        from_currency = "USD"
                elif re.search(r"\b(?:VES|Bs)\b", window):
                    from_currency = "VES"
                conversion = FrameworkConversionDraft(
                    from_currency=from_currency,
                    to_currency=to_currency,
                    rate_micros=rate_micros,
                    date=doc_date,
                )
        except InvalidOperation:
            pass
    else:
        warnings.append("No se encontró un factor de conversión explícito en el documento.")

    # --- investments ---
    if "msci" in content.lower() or "indexados" in content.lower():
        investments.append(
            FrameworkInvestmentDraft(
                name="Fondos indexados MSCI World",
                asset_class="fund",
                invested_minor=0,
                current_value_minor=0,
                currency=base_currency,
                symbol="MSCI World",
            )
        )

    # --- checklist España + reminders ---
    spain_lines = _section(lines, "checklist")
    "\n".join(spain_lines)
    arrow_line = next((line for line in spain_lines if "→" in line or "->" in line), None)
    if arrow_line:
        parts = re.split(r"→|->", _strip_md(arrow_line))
        migration = re.search(r"mudanza a españa en ([a-zA-Z]+ \d{4})", content, re.IGNORECASE)
        migration_label: str = migration.group(1) if migration is not None else "feb 2027"
        spain_date = _resolve_date(migration_label, doc_date, future_default=True) or date(
            doc_date.year + 1, 2, 1
        )
        for part in parts:
            item = _strip_md(part).strip(" .,")
            if not item:
                continue
            checklist.append(item)
            reminders.append(
                FrameworkReminderDraft(
                    title=f"España: {item}",
                    due_date=spain_date,
                    cadence="none",
                )
            )
    if "auditoría trimestral" in content.lower() or "auditoria trimestral" in content.lower():
        reminders.append(
            FrameworkReminderDraft(
                title="Auditoría trimestral de suscripciones",
                due_date=add_interval(utc_today(), "quarterly"),
                cadence="quarterly",
            )
        )
    if "cambio de tasas" in content.lower():
        reminders.append(
            FrameworkReminderDraft(
                title="Revisar tasas BCV/USDT y recalcular el factor",
                due_date=add_interval(utc_today(), "monthly"),
                cadence="monthly",
            )
        )

    # --- operational rules ---
    rules_lines = _section(lines, "reglas operativas")
    for line in rules_lines:
        stripped = _strip_md(line).strip()
        if re.match(r"^\d+\.", stripped) or stripped.startswith("-"):
            rules.append(stripped)

    # --- consistency warnings (known framework defects) ---
    if "OpenCode" in content and re.search(r"OpenCode\s*\*{0,2}\$?\s*10", content):
        warnings.append(
            "El documento menciona OpenCode con $5/mes y $10/mes; revisar cuál es el monto vigente."
        )
    if "393" in content and "408" in content:
        warnings.append(
            "El documento mezcla aportes de enero ($393 vs $408); revisar la base antes de aplicar."
        )
    if "412" in content and "401" in content:
        warnings.append(
            "El documento usa bases de conversión distintas ($412 vs $401 convertidos a USDT)."
        )
    if not accounts:
        warnings.append(
            "No se detectó un saldo inicial de cuenta; agregá las cuentas manualmente si faltan."
        )
    if goal is None:
        warnings.append(
            "No se detectó una meta principal con monto; el borrador no creará un goal."
        )
    warnings.append(
        "Borrador generado con reglas determinísticas; "
        "revisá montos, monedas y fechas antes de aplicar."
    )

    planned_events = _dedupe_events(planned_events)

    draft = FrameworkDraft(
        accounts=accounts,
        income=income,
        expenses=expenses,
        categories=categories,
        goal=goal,
        milestones=milestones,
        planned_events=planned_events,
        investments=investments,
        reminders=reminders,
        conversion=conversion,
        pocket_scenarios=pocket_scenarios,
        rules=rules,
        checklist=checklist,
    )
    return draft, warnings


def _event_name_key(name: str) -> str:
    normalized = (
        unicodedata.normalize("NFKD", name).encode("ascii", "ignore").decode("ascii").lower()
    )
    tokens = [
        token
        for token in re.findall(r"[a-z0-9]+", normalized)
        if token not in {"de", "del", "la", "el", "los", "las", "y"}
    ]
    return " ".join(tokens)


def _dedupe_events(events: list[FrameworkEventDraft]) -> list[FrameworkEventDraft]:
    """Collapse the same planned event mentioned in several tables or paragraphs."""

    deduped: list[FrameworkEventDraft] = []
    seen: dict[tuple[str, int, str], int] = {}
    for event in events:
        key = (_event_name_key(event.name), event.amount_minor, event.direction)
        index = seen.get(key)
        if index is None:
            seen[key] = len(deduped)
            deduped.append(event)
            continue
        existing = deduped[index]
        if existing.include_in_projection and not event.include_in_projection:
            deduped[index] = event
    return deduped


_SYSTEM_PROMPT = (
    "You convert a personal-finance markdown document into a JSON object matching the "
    "provided schema. Extract accounts and balances, monthly income and expenses (minor units, "
    "2 decimals), categories with bucket needs/wants/savings, a main goal with target/date, "
    "milestones, planned/pending events, investments, reminders, FX conversion factor and "
    "rules. Currency codes are 3-10 uppercase characters (USDC, USDT, VES, USD, EUR). "
    "Every planned_events item MUST include direction: 'income' for money coming in "
    "(collecting a loan, salary bonus, sale of an asset, receivables) or 'expense' for money "
    "going out (paying a debt, purchases). A negative or '-$' amount is an expense; a "
    "positive or '+$' amount is income. Use the document date as the reference year for "
    "month-day labels such as '30-nov': past checkpoints/milestones belong to that year and "
    "future ones (goal, next January) to the next year. Use 2-decimal minor units. "
    "Return only JSON."
)


async def parse_framework(
    session: AsyncSession,
    settings: Settings,
    user_id: UUID,
    filename: str,
    content: str,
) -> tuple[FrameworkDraft, list[str], str | None, str | None]:
    """Try the configured AI provider first; fall back to deterministic rules."""

    draft, warnings = parse_framework_deterministic(content, filename)
    try:
        provider_row = await _load_provider(session, user_id, None)
    except AppError:
        return draft, warnings, None, None
    if provider_row.provider == "mock":
        # The mock provider echoes text instead of valid JSON; deterministic wins.
        return draft, warnings, None, None
    schema = FrameworkDraft.model_json_schema()
    try:
        chat = await _call_provider(
            settings,
            provider_row,
            [
                Message(role=Role.SYSTEM, content=_SYSTEM_PROMPT),
                Message(role=Role.USER, content=content[:40_000]),
            ],
            model=provider_row.model,
            response_schema=schema,
            max_tokens=3000,
        )
        payload = json.loads(chat.text)
        if isinstance(payload, dict) and "draft" in payload and isinstance(payload["draft"], dict):
            payload = payload["draft"]
        ai_draft = FrameworkDraft.model_validate(payload)
        return (
            ai_draft,
            ["Borrador generado por IA; revisá montos, monedas y fechas antes de aplicar."],
            provider_row.provider,
            provider_row.model,
        )
    except (AppError, ValidationError, ValueError, TypeError) as exc:
        warnings.append(
            f"No se pudo usar la IA para interpretar el documento ({exc}); "
            "se usó el parser determinístico."
        )
        return draft, warnings, None, None
