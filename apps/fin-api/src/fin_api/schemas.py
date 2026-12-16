"""Request and response models for the public API contract."""

from __future__ import annotations

from datetime import date as DateOnly
from datetime import datetime
from typing import Any, Literal
from uuid import UUID

from pydantic import (
    AliasChoices,
    BaseModel,
    ConfigDict,
    EmailStr,
    Field,
    field_validator,
    model_validator,
)

AccountType = Literal["checking", "savings", "cash", "credit_card", "loan", "other"]
CategoryKind = Literal["income", "expense", "transfer"]
EntityName = Literal[
    "account", "category", "transaction", "subscription", "budget", "goal", "fx_rate"
]
SubscriptionCadence = Literal["weekly", "monthly", "quarterly", "yearly"]
SubscriptionStatus = Literal["detected", "confirmed", "ignored", "cancelled"]
BudgetPeriod = Literal["month", "quarter", "year"]
AIProviderName = Literal[
    "mock",
    "openai",
    "anthropic",
    "gemini",
    "openrouter",
    "groq",
    "deepseek",
    "mistral",
    "together",
]
AICategorizeSource = Literal["rule", "history", "ai", "none"]
MutationOp = Literal["create", "update", "delete"]


def normalize_currency(value: str) -> str:
    normalized = value.strip().upper()
    if len(normalized) != 3 or not normalized.isalpha():
        raise ValueError("currency must be a three-letter ISO-4217 code")
    return normalized


_MAX_INT64 = 9_223_372_036_854_775_807

MAX_IMPORT_CONTENT_BYTES = 10 * 1024 * 1024
MAX_IMPORT_CONTENT_CHARS = MAX_IMPORT_CONTENT_BYTES
MAX_IMPORT_BASE64_CHARS = 4 * ((MAX_IMPORT_CONTENT_BYTES + 2) // 3)


class APIModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class AppliedFxRate(BaseModel):
    """A stored FX rate applied during conversion; reciprocal swaps direction."""

    from_currency: str
    to_currency: str
    rate_date: DateOnly
    rate_micros: int
    reciprocal: bool = False


# --- auth -----------------------------------------------------------------


class RegisterRequest(APIModel):
    email: EmailStr
    password: str = Field(min_length=8, max_length=128)
    base_currency: str = "EUR"

    _normalize_currency = field_validator("base_currency")(normalize_currency)


class LoginRequest(APIModel):
    email: EmailStr
    password: str = Field(min_length=1, max_length=128)
    device_name: str = Field(default="Unknown device", max_length=120)
    platform: str = Field(default="other", max_length=32)


class RefreshRequest(APIModel):
    refresh_token: str | None = Field(default=None, min_length=16, max_length=512)


class PasswordForgotRequest(APIModel):
    email: EmailStr


class PasswordResetRequest(APIModel):
    token: str = Field(min_length=1, max_length=512)
    new_password: str = Field(
        min_length=8,
        max_length=128,
        validation_alias=AliasChoices("new_password", "password"),
    )


class EmailVerifyRequest(APIModel):
    token: str = Field(min_length=1, max_length=512)


class EmailResendRequest(APIModel):
    email: EmailStr


class MessageOut(BaseModel):
    message: str


class TokenPair(BaseModel):
    access_token: str
    refresh_token: str
    token_type: str = "bearer"
    expires_in: int


class UserOut(BaseModel):
    id: UUID
    email: str
    base_currency: str
    created_at: datetime


class DeviceOut(BaseModel):
    id: UUID
    name: str
    platform: str
    created_at: datetime
    last_seen_at: datetime
    revoked_at: datetime | None = None


class AuthResponse(BaseModel):
    user: UserOut
    tokens: TokenPair


# --- accounts -------------------------------------------------------------


class AccountCreate(APIModel):
    name: str = Field(min_length=1, max_length=120)
    type: AccountType
    currency: str
    institution: str | None = Field(default=None, max_length=120)
    opening_balance_minor: int = Field(default=0, ge=-_MAX_INT64, le=_MAX_INT64)
    archived: bool = False
    archived_at: datetime | None = None

    _normalize_currency = field_validator("currency")(normalize_currency)


class AccountUpdate(APIModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    type: AccountType | None = None
    currency: str | None = None
    institution: str | None = Field(default=None, max_length=120)
    opening_balance_minor: int | None = Field(default=None, ge=-_MAX_INT64, le=_MAX_INT64)
    archived: bool | None = None
    archived_at: datetime | None = None

    @field_validator("currency")
    @classmethod
    def _normalize_optional_currency(cls, value: str | None) -> str | None:
        return normalize_currency(value) if value is not None else None


class AccountBalanceOut(BaseModel):
    account_id: UUID
    name: str
    currency: str
    balance_minor: int


class AccountOut(BaseModel):
    id: UUID
    name: str
    type: str
    currency: str
    institution: str | None
    opening_balance_minor: int
    archived_at: datetime | None
    version: int
    created_at: datetime
    updated_at: datetime


# --- categories -----------------------------------------------------------


class CategoryCreate(APIModel):
    name: str = Field(min_length=1, max_length=80)
    kind: CategoryKind = "expense"
    parent_id: UUID | None = None
    color: str | None = Field(default=None, max_length=20)


class CategoryUpdate(APIModel):
    name: str | None = Field(default=None, min_length=1, max_length=80)
    kind: CategoryKind | None = None
    parent_id: UUID | None = None
    color: str | None = Field(default=None, max_length=20)


class CategoryOut(BaseModel):
    id: UUID
    parent_id: UUID | None
    name: str
    kind: str
    color: str | None
    version: int
    created_at: datetime
    updated_at: datetime


# --- transactions ---------------------------------------------------------


class TransactionCreate(APIModel):
    account_id: UUID
    date: DateOnly
    amount_minor: int = Field(ge=-_MAX_INT64, le=_MAX_INT64)
    currency: str
    counterparty: str | None = Field(default=None, max_length=160)
    description: str | None = None
    category_id: UUID | None = None
    notes: str | None = None
    source: str = Field(default="manual", max_length=20)
    external_id: str | None = Field(default=None, max_length=160)

    _normalize_currency = field_validator("currency")(normalize_currency)

    @field_validator("amount_minor")
    @classmethod
    def _nonzero(cls, value: int) -> int:
        if value == 0:
            raise ValueError("amount_minor must not be zero")
        return value


class TransactionUpdate(APIModel):
    account_id: UUID | None = None
    date: DateOnly | None = None
    amount_minor: int | None = Field(default=None, ge=-_MAX_INT64, le=_MAX_INT64)
    currency: str | None = None
    counterparty: str | None = Field(default=None, max_length=160)
    description: str | None = None
    category_id: UUID | None = None
    notes: str | None = None
    external_id: str | None = Field(default=None, max_length=160)

    @field_validator("currency")
    @classmethod
    def _normalize_optional_currency(cls, value: str | None) -> str | None:
        return normalize_currency(value) if value is not None else None

    @field_validator("amount_minor")
    @classmethod
    def _nonzero(cls, value: int | None) -> int | None:
        if value == 0:
            raise ValueError("amount_minor must not be zero")
        return value


class TransactionOut(BaseModel):
    id: UUID
    account_id: UUID
    date: DateOnly
    amount_minor: int
    currency: str
    counterparty: str | None
    description: str | None
    category_id: UUID | None
    notes: str | None
    source: str
    external_id: str | None
    version: int
    created_at: datetime
    updated_at: datetime


class TransactionPage(BaseModel):
    items: list[TransactionOut]
    next_cursor: str | None = None


class BulkCategorizeRequest(APIModel):
    transaction_ids: list[UUID] = Field(min_length=1, max_length=500)
    category_id: UUID | None = None


# --- subscriptions --------------------------------------------------------


class SubscriptionCreate(APIModel):
    merchant: str = Field(min_length=1, max_length=160)
    amount_minor: int = Field(gt=0, le=_MAX_INT64)
    currency: str
    cadence: SubscriptionCadence = "monthly"
    next_renewal: DateOnly
    status: SubscriptionStatus = "detected"
    confidence: int = Field(default=50, ge=0, le=100)

    _normalize_currency = field_validator("currency")(normalize_currency)


class SubscriptionUpdate(APIModel):
    merchant: str | None = Field(default=None, min_length=1, max_length=160)
    amount_minor: int | None = Field(default=None, gt=0, le=_MAX_INT64)
    currency: str | None = None
    cadence: SubscriptionCadence | None = None
    next_renewal: DateOnly | None = None
    status: SubscriptionStatus | None = None
    confidence: int | None = Field(default=None, ge=0, le=100)

    @field_validator("currency")
    @classmethod
    def _normalize_optional_currency(cls, value: str | None) -> str | None:
        return normalize_currency(value) if value is not None else None


class SubscriptionOut(BaseModel):
    id: UUID
    merchant: str
    amount_minor: int
    currency: str
    cadence: str
    next_renewal: DateOnly
    status: str
    confidence: int
    version: int
    created_at: datetime
    updated_at: datetime


class SubscriptionDetectionSummary(BaseModel):
    detected: int
    updated: int
    skipped: int


# --- budgets --------------------------------------------------------------


class BudgetCreate(APIModel):
    category_id: UUID | None = None
    period: BudgetPeriod = "month"
    amount_minor: int = Field(gt=0, le=_MAX_INT64)
    currency: str
    rollover: bool = False

    _normalize_currency = field_validator("currency")(normalize_currency)


class BudgetUpdate(APIModel):
    category_id: UUID | None = None
    period: BudgetPeriod | None = None
    amount_minor: int | None = Field(default=None, gt=0, le=_MAX_INT64)
    currency: str | None = None
    rollover: bool | None = None

    @field_validator("currency")
    @classmethod
    def _normalize_optional_currency(cls, value: str | None) -> str | None:
        return normalize_currency(value) if value is not None else None


class BudgetOut(BaseModel):
    id: UUID
    category_id: UUID | None
    period: str
    amount_minor: int
    currency: str
    rollover: bool
    version: int
    created_at: datetime
    updated_at: datetime


class BudgetSuggestionOut(BaseModel):
    category_id: UUID
    category_name: str
    currency: str
    months_considered: int
    months_with_spending: int
    average_minor: int
    suggested_amount_minor: int
    existing_budget_id: UUID | None = None


class BudgetStatus(BaseModel):
    budget_id: UUID
    category_id: UUID | None
    category_name: str | None
    currency: str
    period: str
    window_start: DateOnly
    window_end: DateOnly
    amount_minor: int
    spent_minor: int
    remaining_minor: int
    percent: int
    alert: Literal["ok", "warning", "over"]
    converted_transactions: int = 0
    excluded_transactions: int = 0
    applied_rates: list[AppliedFxRate] = Field(default_factory=list)


# --- goals ----------------------------------------------------------------


class GoalCreate(APIModel):
    name: str = Field(min_length=1, max_length=120)
    target_minor: int = Field(gt=0, le=_MAX_INT64)
    currency: str
    target_date: DateOnly
    account_id: UUID | None = None

    _normalize_currency = field_validator("currency")(normalize_currency)


class GoalUpdate(APIModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    target_minor: int | None = Field(default=None, gt=0, le=_MAX_INT64)
    currency: str | None = None
    target_date: DateOnly | None = None
    account_id: UUID | None = None

    @field_validator("currency")
    @classmethod
    def _normalize_optional_currency(cls, value: str | None) -> str | None:
        return normalize_currency(value) if value is not None else None


class GoalOut(BaseModel):
    id: UUID
    name: str
    target_minor: int
    currency: str
    target_date: DateOnly
    account_id: UUID | None
    progress_minor: int = 0
    version: int
    created_at: datetime
    updated_at: datetime


# --- fx rates -------------------------------------------------------------


class FxRateCreate(APIModel):
    from_currency: str
    to_currency: str
    rate_date: DateOnly
    rate_micros: int = Field(gt=0, le=_MAX_INT64)

    _normalize_currencies = field_validator("from_currency", "to_currency")(normalize_currency)

    @model_validator(mode="after")
    def _distinct_pair(self) -> FxRateCreate:
        if self.from_currency == self.to_currency:
            raise ValueError("from_currency and to_currency must differ")
        return self


class FxRateUpdate(APIModel):
    from_currency: str | None = None
    to_currency: str | None = None
    rate_date: DateOnly | None = None
    rate_micros: int | None = Field(default=None, gt=0, le=_MAX_INT64)

    @field_validator("from_currency", "to_currency")
    @classmethod
    def _normalize_optional_currency(cls, value: str | None) -> str | None:
        return normalize_currency(value) if value is not None else None

    @model_validator(mode="after")
    def _distinct_pair(self) -> FxRateUpdate:
        if (
            self.from_currency is not None
            and self.to_currency is not None
            and self.from_currency == self.to_currency
        ):
            raise ValueError("from_currency and to_currency must differ")
        return self


class FxRateOut(BaseModel):
    id: UUID
    from_currency: str
    to_currency: str
    rate_date: DateOnly
    rate_micros: int
    version: int
    created_at: datetime
    updated_at: datetime


# --- imports --------------------------------------------------------------


class ImportMapping(APIModel):
    delimiter: str = Field(default=",", min_length=1, max_length=1)
    date_column: str = Field(min_length=1, max_length=80)
    amount_column: str = Field(min_length=1, max_length=80)
    description_column: str | None = Field(default=None, max_length=80)
    counterparty_column: str | None = Field(default=None, max_length=80)
    currency_column: str | None = Field(default=None, max_length=80)
    external_id_column: str | None = Field(default=None, max_length=80)
    date_format: str = Field(default="%Y-%m-%d", min_length=1, max_length=40)
    normalize_counterparty: bool = False

    @field_validator("delimiter")
    @classmethod
    def _safe_delimiter(cls, value: str) -> str:
        if value in {'"', "\r", "\n"}:
            raise ValueError("delimiter must be a printable separator")
        return value


class ImportMappingInferRequest(APIModel):
    filename: str = Field(min_length=1, max_length=255)
    content: str | None = Field(default=None, min_length=1, max_length=MAX_IMPORT_CONTENT_CHARS)
    content_base64: str | None = Field(
        default=None, min_length=1, max_length=MAX_IMPORT_BASE64_CHARS
    )

    @model_validator(mode="after")
    def _one_payload(self) -> ImportMappingInferRequest:
        if (self.content is None) == (self.content_base64 is None):
            raise ValueError("provide exactly one of content or content_base64")
        return self


class ImportMappingInferResponse(BaseModel):
    mapping: ImportMapping
    source: Literal["rules", "ai"]
    confidence: int
    columns: list[str]


class ImportPreviewRequest(APIModel):
    account_id: UUID
    filename: str = Field(min_length=1, max_length=255)
    content: str = Field(min_length=1, max_length=MAX_IMPORT_CONTENT_CHARS)
    mapping: ImportMapping


class ImportPreviewPdfRequest(APIModel):
    account_id: UUID
    filename: str = Field(min_length=1, max_length=255)
    content_base64: str = Field(min_length=1, max_length=MAX_IMPORT_BASE64_CHARS)
    mapping: ImportMapping


class ImportRow(BaseModel):
    row_index: int
    date: DateOnly | None = None
    amount_minor: int | None = None
    currency: str | None = None
    counterparty: str | None = None
    description: str | None = None
    external_id: str | None = None
    duplicate: bool = False
    error: str | None = None


class ImportPreviewResponse(BaseModel):
    import_id: UUID
    rows: list[ImportRow]
    rows_ok: int
    rows_error: int
    duplicates: int


class ImportCommitResponse(BaseModel):
    import_id: UUID
    created: int
    skipped: int
    errors: int
    status: str


class ImportOut(BaseModel):
    id: UUID
    account_id: UUID
    filename: str
    file_hash: str | None
    source_format: str
    status: str
    rows_ok: int
    rows_error: int
    created_at: datetime
    committed_at: datetime | None


# --- reports and forecast -------------------------------------------------


class CategoryTotal(BaseModel):
    category_id: UUID | None
    name: str
    amount_minor: int


class CounterpartyTotal(BaseModel):
    counterparty: str
    amount_minor: int


class SubscriptionSummary(BaseModel):
    count: int
    monthly_minor: int


class MonthlyReport(BaseModel):
    month: str
    currency: str
    income_minor: int
    expenses_minor: int
    net_minor: int
    top_categories: list[CategoryTotal]
    top_counterparties: list[CounterpartyTotal]
    subscriptions: SubscriptionSummary
    budget_variance: list[BudgetStatus]
    excluded_transactions: int
    note: str
    converted_transactions: int = 0
    applied_rates: list[AppliedFxRate] = Field(default_factory=list)


class RenewalItem(BaseModel):
    subscription_id: UUID
    merchant: str
    amount_minor: int
    expected_date: DateOnly


class ForecastMonth(BaseModel):
    month: str
    expected_income_minor: int
    expected_expenses_minor: int
    expected_net_minor: int
    lower_minor: int
    upper_minor: int
    renewals: list[RenewalItem]


class ForecastResponse(BaseModel):
    currency: str
    method: str
    based_on_months: int
    months: list[ForecastMonth]
    converted_transactions: int = 0
    excluded_transactions: int = 0
    applied_rates: list[AppliedFxRate] = Field(default_factory=list)


# --- AI gateway -----------------------------------------------------------


def normalize_base_url(value: str | None) -> str | None:
    if value is None:
        return None
    normalized = value.strip().rstrip("/")
    if not normalized.startswith(("http://", "https://")):
        raise ValueError("base_url must start with http:// or https://")
    return normalized


class AIProviderCreate(APIModel):
    provider: AIProviderName
    model: str = Field(min_length=1, max_length=120)
    api_key: str | None = Field(default=None, min_length=1, max_length=4096)
    base_url: str | None = Field(default=None, max_length=255)
    enabled: bool = True

    _normalize_base_url = field_validator("base_url")(normalize_base_url)


class AIProviderUpdate(APIModel):
    model: str | None = Field(default=None, min_length=1, max_length=120)
    api_key: str | None = Field(default=None, min_length=1, max_length=4096)
    base_url: str | None = Field(default=None, max_length=255)
    enabled: bool | None = None

    _normalize_base_url = field_validator("base_url")(normalize_base_url)


class AIProviderOut(BaseModel):
    id: UUID
    provider: str
    model: str
    base_url: str | None
    enabled: bool
    last_used_at: datetime | None
    last_error: str | None
    created_at: datetime
    updated_at: datetime


class AIStatusOut(BaseModel):
    available: bool
    providers: int
    master_key: bool


class AIUsageOut(BaseModel):
    input_tokens: int = 0
    output_tokens: int = 0
    total_tokens: int = 0
    estimated_cost_micros: int = 0


class AICitationOut(BaseModel):
    transaction_ids: list[UUID] = Field(default_factory=list)
    aggregate_ids: list[str] = Field(default_factory=list)


class AIAskRequest(APIModel):
    question: str = Field(min_length=1, max_length=2000)
    provider_id: UUID | None = None
    model: str | None = Field(default=None, min_length=1, max_length=120)


class AIAskResponse(BaseModel):
    answer: str
    insufficient_data: bool
    citations: AICitationOut
    cited_transactions: list[TransactionOut]
    provider: str
    model: str
    usage: AIUsageOut
    context_summary: str
    tools_used: list[str] = Field(default_factory=list)


class AISummaryRequest(APIModel):
    month: str | None = Field(default=None, pattern=r"^\d{4}-\d{2}$")
    currency: str | None = None
    provider_id: UUID | None = None
    model: str | None = Field(default=None, min_length=1, max_length=120)


class AISummaryResponse(BaseModel):
    month: str
    currency: str
    narrative: str
    key_points: list[str]
    generated_by: Literal["deterministic", "ai"]
    provider: str | None = None
    model: str | None = None
    usage: AIUsageOut | None = None


class AIOCRRequest(APIModel):
    image_base64: str = Field(min_length=1)
    provider_id: UUID | None = None
    model: str | None = Field(default=None, min_length=1, max_length=120)


class AIOCRResponse(BaseModel):
    merchant: str
    date: DateOnly
    amount_minor: int
    currency: str
    provider: str
    model: str
    usage: AIUsageOut
    suggested_category_id: UUID | None = None
    suggested_category_name: str | None = None
    suggested_category_confidence: int = 0
    suggested_category_source: AICategorizeSource = "none"
    duplicate_transactions: list[TransactionOut] = Field(default_factory=list)


class AICategorizeRequest(APIModel):
    transaction_id: UUID
    apply: bool = False


class AICategorizeResponse(BaseModel):
    transaction_id: UUID
    category_id: UUID | None
    category_name: str | None
    confidence: int
    source: AICategorizeSource
    applied: bool


class AICategorizeBulkRequest(APIModel):
    apply: bool = False
    limit: int = Field(default=20, ge=1, le=100)


class AICategorizeBulkResponse(BaseModel):
    items: list[AICategorizeResponse]
    applied: int
    remaining_uncategorized: int


class AICategoryRuleOut(BaseModel):
    id: UUID
    match_pattern: str
    category_id: UUID
    category_name: str
    version: int
    created_at: datetime
    updated_at: datetime


AnomalyType = Literal["duplicate", "unusual_amount", "subscription_price_change"]


class AnomalyOut(BaseModel):
    id: str
    type: AnomalyType
    severity: Literal["info", "warning"]
    title: str
    detail: str
    transaction_ids: list[UUID] = Field(default_factory=list)
    subscription_id: UUID | None = None
    amount_minor: int | None = None
    currency: str | None = None
    date: DateOnly | None = None


class AnomalyList(BaseModel):
    anomalies: list[AnomalyOut]
    summary: str
    ai_summary: str | None = None
    generated_at: datetime


class AIProviderTestOut(BaseModel):
    provider: str
    ok: bool
    message: str


# --- sync -----------------------------------------------------------------


class Mutation(APIModel):
    mutation_id: UUID
    client_id: UUID | None = None
    entity: EntityName
    entity_id: UUID
    op: MutationOp
    base_version: int = Field(ge=0)
    payload: dict[str, Any] = Field(default_factory=dict)


class PushRequest(APIModel):
    device_id: UUID | None = None
    mutations: list[Mutation] = Field(min_length=1, max_length=100)


class AppliedMutation(BaseModel):
    mutation_id: UUID
    entity_id: UUID
    version: int
    seq: int | None = None
    duplicate: bool = False


class ConflictItem(BaseModel):
    mutation_id: UUID
    entity: str
    entity_id: UUID
    server_version: int | None = None
    server_payload: dict[str, Any] | None = None
    reason: str


class PushResponse(BaseModel):
    applied: list[AppliedMutation]
    conflicts: list[ConflictItem]
    next_seq: int


class ChangeOut(BaseModel):
    seq: int
    entity: str
    entity_id: UUID
    op: str
    version: int
    payload: dict[str, Any]
    deleted_at: datetime | None = None


class PullResponse(BaseModel):
    changes: list[ChangeOut]
    next_seq: int
    has_more: bool


class BootstrapResponse(BaseModel):
    accounts: list[AccountOut]
    categories: list[CategoryOut]
    transactions: list[TransactionOut]
    subscriptions: list[SubscriptionOut]
    budgets: list[BudgetOut]
    goals: list[GoalOut]
    fx_rates: list[FxRateOut] = Field(default_factory=list)
    last_seq: int


# --- data export and deletion ---------------------------------------------


class DataExport(BaseModel):
    """Everything the user owns, without any credential or token material."""

    schema_version: Literal[1] = 1
    exported_at: datetime
    user: UserOut
    accounts: list[AccountOut]
    categories: list[CategoryOut]
    transactions: list[TransactionOut]
    subscriptions: list[SubscriptionOut]
    budgets: list[BudgetOut]
    goals: list[GoalOut]
    fx_rates: list[FxRateOut] = Field(default_factory=list)


class DeleteMeRequest(APIModel):
    password: str = Field(min_length=1, max_length=128)
    confirm: str = Field(min_length=1, max_length=16)
