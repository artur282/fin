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
SubscriptionDirection = Literal["expense", "income"]
BudgetPeriod = Literal["week", "month", "quarter", "year"]
CategoryBucket = Literal["needs", "wants", "savings"]
AssetClass = Literal["fund", "etf", "stock", "crypto", "cash", "other"]
ReminderCadence = Literal["none", "weekly", "monthly", "quarterly", "yearly"]
EventDirection = Literal["income", "expense"]
EventStatus = Literal["planned", "pending", "settled", "cancelled"]
EventRecurrence = Literal["none", "weekly", "monthly", "quarterly", "yearly"]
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
    "opencode",
]
AICategorizeSource = Literal["rule", "history", "ai", "none"]
MutationOp = Literal["create", "update", "delete"]


def normalize_currency(value: str) -> str:
    normalized = value.strip().upper()
    if not __import__("re").fullmatch(r"[A-Z0-9]{3,10}", normalized):
        raise ValueError("currency must be a 3-10 character uppercase code")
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


PreferredLanguage = Literal["en", "es"]


class UserOut(BaseModel):
    id: UUID
    email: str
    base_currency: str
    preferred_language: str
    onboarding_completed: bool
    created_at: datetime


class UserUpdate(APIModel):
    preferred_language: PreferredLanguage | None = None
    base_currency: str | None = None
    onboarding_completed: bool | None = None

    @field_validator("base_currency")
    @classmethod
    def _normalize_base_currency(cls, value: str | None) -> str | None:
        if value is None:
            return None
        return normalize_currency(value)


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


class RegistrationStatusOut(BaseModel):
    registration_open: bool
    single_user: bool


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
    bucket: CategoryBucket | None = None


class CategoryUpdate(APIModel):
    name: str | None = Field(default=None, min_length=1, max_length=80)
    kind: CategoryKind | None = None
    parent_id: UUID | None = None
    color: str | None = Field(default=None, max_length=20)
    bucket: CategoryBucket | None = None


class CategoryOut(BaseModel):
    id: UUID
    parent_id: UUID | None
    name: str
    kind: str
    color: str | None
    bucket: str | None = None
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
    transfer_id: UUID | None = None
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
    direction: SubscriptionDirection = "expense"

    _normalize_currency = field_validator("currency")(normalize_currency)


class SubscriptionUpdate(APIModel):
    merchant: str | None = Field(default=None, min_length=1, max_length=160)
    amount_minor: int | None = Field(default=None, gt=0, le=_MAX_INT64)
    currency: str | None = None
    cadence: SubscriptionCadence | None = None
    next_renewal: DateOnly | None = None
    status: SubscriptionStatus | None = None
    confidence: int | None = Field(default=None, ge=0, le=100)
    direction: SubscriptionDirection | None = None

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
    direction: str = "expense"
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
    priority: int = Field(default=100, ge=0, le=10_000)

    _normalize_currency = field_validator("currency")(normalize_currency)


class GoalUpdate(APIModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    target_minor: int | None = Field(default=None, gt=0, le=_MAX_INT64)
    currency: str | None = None
    target_date: DateOnly | None = None
    account_id: UUID | None = None
    priority: int | None = Field(default=None, ge=0, le=10_000)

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
    priority: int = 100
    required_monthly_minor: int = 0
    months_left: int = 0
    buffer_minor: int = 0
    version: int
    created_at: datetime
    updated_at: datetime


# --- fx rates -------------------------------------------------------------


class FxRateCreate(APIModel):
    from_currency: str
    to_currency: str
    rate_date: DateOnly
    rate_micros: int = Field(gt=0, le=_MAX_INT64)
    source: str = Field(default="manual", min_length=1, max_length=40)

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
    source: str | None = Field(default=None, min_length=1, max_length=40)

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
    source: str = "manual"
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


class AIAskHistoryMessage(APIModel):
    role: Literal["user", "assistant"]
    content: str = Field(min_length=1, max_length=4000)


class AIAskAttachment(APIModel):
    filename: str = Field(min_length=1, max_length=160)
    media_type: Literal[
        "image/png",
        "image/jpeg",
        "image/webp",
        "application/pdf",
        "text/plain",
        "text/markdown",
    ]
    data_base64: str = Field(min_length=1, max_length=8_000_000)


class AIAskRequest(APIModel):
    question: str = Field(default="", max_length=2000)
    provider_id: UUID | None = None
    model: str | None = Field(default=None, min_length=1, max_length=120)
    history: list[AIAskHistoryMessage] = Field(default_factory=list, max_length=12)
    attachments: list[AIAskAttachment] = Field(default_factory=list, max_length=4)

    @model_validator(mode="after")
    def _needs_question_or_attachment(self) -> AIAskRequest:
        if not self.question.strip() and not self.attachments:
            raise ValueError("question or attachment is required")
        return self


class AIProposedActionOut(BaseModel):
    kind: Literal[
        "create_transaction",
        "create_planned_event",
        "create_subscription",
        "create_goal",
        "create_budget",
        "create_account",
        "create_category",
    ]
    direction: EventDirection
    amount_minor: int
    amount_formatted: str
    currency: str
    account_id: UUID | None = None
    account_name: str | None = None
    date: DateOnly | None = None
    counterparty: str | None = None
    description: str | None = None
    category_id: UUID | None = None
    category_name: str | None = None
    name: str | None = None
    recurrence: EventRecurrence | None = None
    notes: str | None = None
    duplicate_transactions: list[TransactionOut] = Field(default_factory=list)
    period: str | None = None
    account_type: str | None = None
    bucket: str | None = None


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
    proposed_actions: list[AIProposedActionOut] = Field(default_factory=list)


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
    direction: Literal["expense", "income"] = "expense"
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


# --- transfers ------------------------------------------------------------


class TransferCreate(APIModel):
    from_account_id: UUID
    to_account_id: UUID
    date: DateOnly
    amount_minor: int = Field(gt=0, le=_MAX_INT64)
    to_amount_minor: int | None = Field(default=None, gt=0, le=_MAX_INT64)
    description: str | None = Field(default=None, max_length=200)
    notes: str | None = None


class TransferOut(BaseModel):
    id: UUID
    from_account_id: UUID
    to_account_id: UUID
    date: DateOnly
    amount_minor: int
    to_amount_minor: int
    from_currency: str
    to_currency: str
    rate_micros: int
    source_transaction_id: UUID
    target_transaction_id: UUID


# --- planned events and planning -------------------------------------------


class PlannedEventCreate(APIModel):
    name: str = Field(min_length=1, max_length=120)
    date: DateOnly
    direction: EventDirection
    amount_minor: int = Field(gt=0, le=_MAX_INT64)
    currency: str
    scenario: str = Field(default="base", min_length=1, max_length=60)
    status: EventStatus = "planned"
    include_in_projection: bool = True
    recurrence: EventRecurrence = "none"
    account_id: UUID | None = None
    category_id: UUID | None = None
    counterparty: str | None = Field(default=None, max_length=160)
    notes: str | None = None

    _normalize_currency = field_validator("currency")(normalize_currency)


class PlannedEventUpdate(APIModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    date: DateOnly | None = None
    direction: EventDirection | None = None
    amount_minor: int | None = Field(default=None, gt=0, le=_MAX_INT64)
    currency: str | None = None
    scenario: str | None = Field(default=None, min_length=1, max_length=60)
    status: EventStatus | None = None
    include_in_projection: bool | None = None
    recurrence: EventRecurrence | None = None
    account_id: UUID | None = None
    category_id: UUID | None = None
    counterparty: str | None = Field(default=None, max_length=160)
    notes: str | None = None

    @field_validator("currency")
    @classmethod
    def _normalize_optional_currency(cls, value: str | None) -> str | None:
        return normalize_currency(value) if value is not None else None


class PlannedEventOut(BaseModel):
    id: UUID
    name: str
    date: DateOnly
    direction: str
    amount_minor: int
    currency: str
    scenario: str
    status: str
    include_in_projection: bool
    recurrence: str
    account_id: UUID | None
    category_id: UUID | None
    counterparty: str | None
    notes: str | None
    created_at: datetime
    updated_at: datetime


class PlannedEventActionOut(BaseModel):
    event: PlannedEventOut
    transaction_id: UUID


class ProjectionEventOut(BaseModel):
    id: UUID
    name: str
    date: DateOnly
    direction: str
    amount_minor: int
    currency: str
    recurrence: str


class ProjectionCurrencyOut(BaseModel):
    currency: str
    starting_minor: int
    planned_income_minor: int
    planned_expenses_minor: int
    projected_minor: int
    events: list[ProjectionEventOut] = Field(default_factory=list)


class ProjectionOut(BaseModel):
    to: DateOnly
    scenario: str
    currencies: list[ProjectionCurrencyOut] = Field(default_factory=list)


class PlanVsRealRow(BaseModel):
    month: str
    currency: str
    actual_income_minor: int
    actual_expenses_minor: int
    actual_net_minor: int
    planned_income_minor: int
    planned_expenses_minor: int
    planned_net_minor: int
    difference_minor: int


class PlanVsRealOut(BaseModel):
    currency: str
    rows: list[PlanVsRealRow] = Field(default_factory=list)


class PlanningSettingsUpdate(APIModel):
    needs_pct: int | None = Field(default=None, ge=0, le=100)
    wants_pct: int | None = Field(default=None, ge=0, le=100)
    savings_pct: int | None = Field(default=None, ge=0, le=100)
    expected_monthly_income_minor: int | None = Field(default=None, ge=0, le=_MAX_INT64)


class PlanningSettingsOut(BaseModel):
    needs_pct: int
    wants_pct: int
    savings_pct: int
    expected_monthly_income_minor: int | None = None


class AllocationBucketOut(BaseModel):
    bucket: str
    pct: int
    target_minor: int
    spent_minor: int
    remaining_minor: int


class AllocationOut(BaseModel):
    month: str
    currency: str
    income_minor: int
    needs: AllocationBucketOut
    wants: AllocationBucketOut
    savings: AllocationBucketOut
    goals_required_monthly_minor: int
    pocket_minor: int
    uncategorized_spent_minor: int


class RunwayOut(BaseModel):
    currency: str
    total_assets_minor: int
    monthly_essential_minor: int
    months_covered: float | None = None
    target_3_months_minor: int
    target_6_months_minor: int


# --- goal milestones -------------------------------------------------------


class GoalMilestoneCreate(APIModel):
    name: str = Field(min_length=1, max_length=120)
    target_minor: int = Field(gt=0, le=_MAX_INT64)
    target_date: DateOnly | None = None


class GoalMilestoneUpdate(APIModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    target_minor: int | None = Field(default=None, gt=0, le=_MAX_INT64)
    target_date: DateOnly | None = None


class GoalMilestoneOut(BaseModel):
    id: UUID
    goal_id: UUID
    name: str
    target_minor: int
    target_date: DateOnly | None
    reached: bool = False
    created_at: datetime
    updated_at: datetime


# --- reminders -------------------------------------------------------------


class ReminderCreate(APIModel):
    title: str = Field(min_length=1, max_length=160)
    due_date: DateOnly
    cadence: ReminderCadence = "none"
    notes: str | None = None


class ReminderUpdate(APIModel):
    title: str | None = Field(default=None, min_length=1, max_length=160)
    due_date: DateOnly | None = None
    cadence: ReminderCadence | None = None
    notes: str | None = None


class ReminderOut(BaseModel):
    id: UUID
    title: str
    due_date: DateOnly
    cadence: str
    notes: str | None
    completed_at: datetime | None
    created_at: datetime
    updated_at: datetime


# --- investments -----------------------------------------------------------


class InvestmentCreate(APIModel):
    name: str = Field(min_length=1, max_length=120)
    symbol: str | None = Field(default=None, max_length=32)
    asset_class: AssetClass = "fund"
    invested_minor: int = Field(default=0, ge=0, le=_MAX_INT64)
    current_value_minor: int = Field(default=0, ge=0, le=_MAX_INT64)
    currency: str
    notes: str | None = None

    _normalize_currency = field_validator("currency")(normalize_currency)


class InvestmentUpdate(APIModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    symbol: str | None = Field(default=None, max_length=32)
    asset_class: AssetClass | None = None
    invested_minor: int | None = Field(default=None, ge=0, le=_MAX_INT64)
    current_value_minor: int | None = Field(default=None, ge=0, le=_MAX_INT64)
    currency: str | None = None
    notes: str | None = None

    @field_validator("currency")
    @classmethod
    def _normalize_optional_currency(cls, value: str | None) -> str | None:
        return normalize_currency(value) if value is not None else None


class InvestmentOut(BaseModel):
    id: UUID
    name: str
    symbol: str | None
    asset_class: str
    invested_minor: int
    current_value_minor: int
    gain_minor: int = 0
    currency: str
    notes: str | None
    created_at: datetime
    updated_at: datetime


class InvestmentTotalOut(BaseModel):
    currency: str
    invested_minor: int
    current_value_minor: int
    gain_minor: int


class InvestmentListOut(BaseModel):
    items: list[InvestmentOut] = Field(default_factory=list)
    totals: list[InvestmentTotalOut] = Field(default_factory=list)


# --- financial framework ingestion ----------------------------------------


class FrameworkEntryDraft(APIModel):
    name: str
    amount_minor: int
    currency: str
    note: str | None = None


class FrameworkCategoryDraft(APIModel):
    name: str
    bucket: CategoryBucket | None = None


class FrameworkGoalDraft(APIModel):
    name: str
    target_minor: int = Field(gt=0, le=_MAX_INT64)
    currency: str
    target_date: DateOnly | None = None


class FrameworkMilestoneDraft(APIModel):
    name: str
    target_minor: int = Field(gt=0, le=_MAX_INT64)
    target_date: DateOnly | None = None


class FrameworkEventDraft(APIModel):
    name: str
    date: DateOnly
    direction: EventDirection
    amount_minor: int = Field(gt=0, le=_MAX_INT64)
    currency: str
    scenario: str = "base"
    include_in_projection: bool = True
    recurrence: EventRecurrence = "none"


class FrameworkInvestmentDraft(APIModel):
    name: str
    asset_class: AssetClass = "other"
    invested_minor: int = Field(default=0, ge=0, le=_MAX_INT64)
    current_value_minor: int = Field(default=0, ge=0, le=_MAX_INT64)
    currency: str
    symbol: str | None = None


class FrameworkReminderDraft(APIModel):
    title: str
    due_date: DateOnly
    cadence: ReminderCadence = "none"


class FrameworkConversionDraft(APIModel):
    from_currency: str
    to_currency: str
    rate_micros: int = Field(gt=0, le=_MAX_INT64)
    date: DateOnly | None = None


class FrameworkPocketDraft(APIModel):
    goal_minor: int
    currency: str
    pocket_minor: int


class FrameworkAccountDraft(APIModel):
    name: str
    currency: str
    balance_minor: int = 0
    type: str = "checking"


class FrameworkDraft(APIModel):
    accounts: list[FrameworkAccountDraft] = Field(default_factory=list)
    income: list[FrameworkEntryDraft] = Field(default_factory=list)
    expenses: list[FrameworkEntryDraft] = Field(default_factory=list)
    categories: list[FrameworkCategoryDraft] = Field(default_factory=list)
    goal: FrameworkGoalDraft | None = None
    milestones: list[FrameworkMilestoneDraft] = Field(default_factory=list)
    planned_events: list[FrameworkEventDraft] = Field(default_factory=list)
    investments: list[FrameworkInvestmentDraft] = Field(default_factory=list)
    reminders: list[FrameworkReminderDraft] = Field(default_factory=list)
    conversion: FrameworkConversionDraft | None = None
    pocket_scenarios: list[FrameworkPocketDraft] = Field(default_factory=list)
    rules: list[str] = Field(default_factory=list)
    checklist: list[str] = Field(default_factory=list)


class FrameworkParseRequest(APIModel):
    filename: str = Field(min_length=1, max_length=255)
    content: str = Field(min_length=1, max_length=MAX_IMPORT_CONTENT_CHARS)


class FrameworkDocumentOut(BaseModel):
    id: UUID
    filename: str
    status: str
    draft: FrameworkDraft
    warnings: list[str] = Field(default_factory=list)
    provider: str | None = None
    model: str | None = None
    created_at: datetime
    updated_at: datetime
    applied_at: datetime | None = None


class FrameworkApplyRequest(APIModel):
    apply_accounts: bool = True
    apply_categories: bool = True
    apply_goal: bool = True
    apply_planned_events: bool = True
    apply_investments: bool = True
    apply_reminders: bool = True
    apply_conversion: bool = True


class FrameworkApplyOut(BaseModel):
    document_id: UUID
    status: str
    created_accounts: int = 0
    created_categories: int = 0
    created_goal_id: UUID | None = None
    created_milestones: int = 0
    created_planned_events: int = 0
    created_investments: int = 0
    created_reminders: int = 0
    created_fx_rate_id: UUID | None = None
