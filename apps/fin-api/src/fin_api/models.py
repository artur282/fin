"""SQLAlchemy models for the Fin server of record."""

from __future__ import annotations

from datetime import date, datetime
from typing import Any
from uuid import UUID

from py_core.ids import uuid7
from sqlalchemy import (
    BigInteger,
    Boolean,
    CheckConstraint,
    Date,
    DateTime,
    ForeignKey,
    Index,
    Integer,
    LargeBinary,
    MetaData,
    String,
    Text,
    UniqueConstraint,
    Uuid,
    func,
    text,
)
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column

NAMING_CONVENTION = {
    "ix": "ix_%(column_0_label)s",
    "uq": "uq_%(table_name)s_%(column_0_name)s",
    "ck": "ck_%(table_name)s_%(constraint_name)s",
    "fk": "fk_%(table_name)s_%(column_0_name)s_%(referred_table_name)s",
    "pk": "pk_%(table_name)s",
}


class Base(DeclarativeBase):
    metadata = MetaData(naming_convention=NAMING_CONVENTION)


class TimestampMixin:
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False
    )


class VersionMixin:
    version: Mapped[int] = mapped_column(Integer, nullable=False, default=1)


class SoftDeleteMixin:
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class User(Base, TimestampMixin):
    __tablename__ = "users"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    email: Mapped[str] = mapped_column(String(320), unique=True, nullable=False, index=True)
    password_hash: Mapped[str] = mapped_column(String(255), nullable=False)
    base_currency: Mapped[str] = mapped_column(String(10), nullable=False, default="EUR")
    preferred_language: Mapped[str] = mapped_column(
        String(8), nullable=False, default="en", server_default="en"
    )
    onboarding_completed_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    email_verified_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )

    __table_args__ = (
        CheckConstraint("preferred_language in ('en', 'es')", name="preferred_language_valid"),
    )


class Device(Base):
    __tablename__ = "devices"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    name: Mapped[str] = mapped_column(String(120), nullable=False)
    platform: Mapped[str] = mapped_column(String(32), nullable=False, default="other")
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    last_seen_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class RefreshToken(Base):
    __tablename__ = "refresh_tokens"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    device_id: Mapped[UUID] = mapped_column(
        ForeignKey("devices.id", ondelete="CASCADE"), nullable=False, index=True
    )
    token_hash: Mapped[str] = mapped_column(String(64), nullable=False, unique=True)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    replaced_by_id: Mapped[UUID | None] = mapped_column(Uuid, nullable=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )


class AuthToken(Base):
    __tablename__ = "auth_tokens"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    purpose: Mapped[str] = mapped_column(String(32), nullable=False)
    token_hash: Mapped[str] = mapped_column(String(64), nullable=False, unique=True)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    consumed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )

    __table_args__ = (
        CheckConstraint("purpose in ('verify_email', 'reset_password')", name="purpose_valid"),
    )


class Account(Base, TimestampMixin, VersionMixin, SoftDeleteMixin):
    __tablename__ = "accounts"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    name: Mapped[str] = mapped_column(String(120), nullable=False)
    type: Mapped[str] = mapped_column(String(20), nullable=False)
    currency: Mapped[str] = mapped_column(String(10), nullable=False)
    institution: Mapped[str | None] = mapped_column(String(120), nullable=True)
    opening_balance_minor: Mapped[int] = mapped_column(BigInteger, nullable=False, default=0)
    archived_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)

    __table_args__ = (
        Index("ix_accounts_user_deleted", "user_id", "deleted_at"),
        CheckConstraint("version >= 1", name="version_positive"),
    )


class Category(Base, TimestampMixin, VersionMixin, SoftDeleteMixin):
    __tablename__ = "categories"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    parent_id: Mapped[UUID | None] = mapped_column(
        ForeignKey("categories.id", ondelete="SET NULL"), nullable=True
    )
    name: Mapped[str] = mapped_column(String(80), nullable=False)
    kind: Mapped[str] = mapped_column(String(12), nullable=False, default="expense")
    color: Mapped[str | None] = mapped_column(String(20), nullable=True)
    bucket: Mapped[str | None] = mapped_column(String(12), nullable=True)

    __table_args__ = (
        Index("ix_categories_user_deleted", "user_id", "deleted_at"),
        CheckConstraint("kind in ('income', 'expense', 'transfer')", name="kind_valid"),
        CheckConstraint(
            "bucket is null or bucket in ('needs', 'wants', 'savings')", name="bucket_valid"
        ),
        CheckConstraint("version >= 1", name="version_positive"),
    )


class CategoryRule(Base, TimestampMixin, VersionMixin, SoftDeleteMixin):
    """Learned counterparty -> category rule, maintained from manual corrections."""

    __tablename__ = "category_rules"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    match_pattern: Mapped[str] = mapped_column(String(160), nullable=False)
    category_id: Mapped[UUID] = mapped_column(
        ForeignKey("categories.id", ondelete="CASCADE"), nullable=False
    )

    __table_args__ = (
        Index(
            "ux_category_rules_user_pattern",
            "user_id",
            "match_pattern",
            unique=True,
            postgresql_where=text("deleted_at IS NULL"),
        ),
        CheckConstraint("version >= 1", name="version_positive"),
    )


class Transaction(Base, TimestampMixin, VersionMixin, SoftDeleteMixin):
    __tablename__ = "transactions"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    account_id: Mapped[UUID] = mapped_column(
        ForeignKey("accounts.id", ondelete="CASCADE"), nullable=False, index=True
    )
    date: Mapped[date] = mapped_column(Date, nullable=False)
    amount_minor: Mapped[int] = mapped_column(BigInteger, nullable=False)
    currency: Mapped[str] = mapped_column(String(10), nullable=False)
    counterparty: Mapped[str | None] = mapped_column(String(160), nullable=True)
    description: Mapped[str | None] = mapped_column(Text, nullable=True)
    category_id: Mapped[UUID | None] = mapped_column(
        ForeignKey("categories.id", ondelete="SET NULL"), nullable=True
    )
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    source: Mapped[str] = mapped_column(String(20), nullable=False, default="manual")
    external_id: Mapped[str | None] = mapped_column(String(160), nullable=True)
    transfer_id: Mapped[UUID | None] = mapped_column(Uuid, nullable=True)

    __table_args__ = (
        Index("ix_transactions_user_date", "user_id", text("date DESC")),
        Index("ix_transactions_user_transfer", "user_id", "transfer_id"),
        Index("ix_transactions_user_account_date", "user_id", "account_id", text("date DESC")),
        Index("ix_transactions_user_category_date", "user_id", "category_id", text("date DESC")),
        Index(
            "ux_transactions_account_external",
            "account_id",
            "external_id",
            unique=True,
            postgresql_where=text("external_id IS NOT NULL AND deleted_at IS NULL"),
        ),
        CheckConstraint("amount_minor <> 0", name="amount_not_zero"),
        CheckConstraint("version >= 1", name="version_positive"),
    )


class Subscription(Base, TimestampMixin, VersionMixin, SoftDeleteMixin):
    __tablename__ = "subscriptions"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    merchant: Mapped[str] = mapped_column(String(160), nullable=False)
    amount_minor: Mapped[int] = mapped_column(BigInteger, nullable=False)
    currency: Mapped[str] = mapped_column(String(10), nullable=False)
    cadence: Mapped[str] = mapped_column(String(10), nullable=False, default="monthly")
    next_renewal: Mapped[date] = mapped_column(Date, nullable=False)
    status: Mapped[str] = mapped_column(String(12), nullable=False, default="detected")
    confidence: Mapped[int] = mapped_column(Integer, nullable=False, default=50)
    direction: Mapped[str] = mapped_column(String(10), nullable=False, default="expense")

    __table_args__ = (
        Index("ix_subscriptions_user_status_renewal", "user_id", "status", "next_renewal"),
        CheckConstraint("direction in ('expense', 'income')", name="direction_valid"),
        CheckConstraint(
            "cadence in ('weekly', 'monthly', 'quarterly', 'yearly')", name="cadence_valid"
        ),
        CheckConstraint(
            "status in ('detected', 'confirmed', 'ignored', 'cancelled')", name="status_valid"
        ),
        CheckConstraint("amount_minor > 0", name="amount_positive"),
        CheckConstraint("confidence >= 0 and confidence <= 100", name="confidence_range"),
        CheckConstraint("version >= 1", name="version_positive"),
    )


class Budget(Base, TimestampMixin, VersionMixin, SoftDeleteMixin):
    __tablename__ = "budgets"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    category_id: Mapped[UUID | None] = mapped_column(
        ForeignKey("categories.id", ondelete="SET NULL"), nullable=True
    )
    period: Mapped[str] = mapped_column(String(10), nullable=False, default="month")
    amount_minor: Mapped[int] = mapped_column(BigInteger, nullable=False)
    currency: Mapped[str] = mapped_column(String(10), nullable=False)
    rollover: Mapped[bool] = mapped_column(Boolean, nullable=False, default=False)

    __table_args__ = (
        Index("ix_budgets_user_period", "user_id", "period"),
        CheckConstraint("period in ('week', 'month', 'quarter', 'year')", name="period_valid"),
        CheckConstraint("amount_minor > 0", name="amount_positive"),
        CheckConstraint("version >= 1", name="version_positive"),
    )


class Goal(Base, TimestampMixin, VersionMixin, SoftDeleteMixin):
    __tablename__ = "goals"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    name: Mapped[str] = mapped_column(String(120), nullable=False)
    target_minor: Mapped[int] = mapped_column(BigInteger, nullable=False)
    currency: Mapped[str] = mapped_column(String(10), nullable=False)
    target_date: Mapped[date] = mapped_column(Date, nullable=False)
    account_id: Mapped[UUID | None] = mapped_column(
        ForeignKey("accounts.id", ondelete="SET NULL"), nullable=True
    )
    priority: Mapped[int] = mapped_column(
        Integer, nullable=False, default=100, server_default="100"
    )

    __table_args__ = (
        CheckConstraint("priority >= 0", name="priority_non_negative"),
        CheckConstraint("target_minor > 0", name="target_positive"),
        CheckConstraint("version >= 1", name="version_positive"),
    )


class FxRate(Base, TimestampMixin, VersionMixin, SoftDeleteMixin):
    __tablename__ = "fx_rates"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    from_currency: Mapped[str] = mapped_column(String(10), nullable=False)
    to_currency: Mapped[str] = mapped_column(String(10), nullable=False)
    rate_date: Mapped[date] = mapped_column(Date, nullable=False)
    rate_micros: Mapped[int] = mapped_column(BigInteger, nullable=False)
    source: Mapped[str] = mapped_column(
        String(40), nullable=False, default="manual", server_default="manual"
    )

    __table_args__ = (
        Index(
            "ux_fx_rates_user_pair_date_source",
            "user_id",
            "from_currency",
            "to_currency",
            "rate_date",
            "source",
            unique=True,
            postgresql_where=text("deleted_at IS NULL"),
        ),
        CheckConstraint("from_currency <> to_currency", name="pair_distinct"),
        CheckConstraint(
            "from_currency ~ '^[A-Z0-9]{3,10}$' AND to_currency ~ '^[A-Z0-9]{3,10}$'",
            name="currency_codes",
        ),
        CheckConstraint("rate_micros > 0", name="rate_positive"),
        CheckConstraint("version >= 1", name="version_positive"),
    )


class Import(Base):
    __tablename__ = "imports"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    account_id: Mapped[UUID] = mapped_column(
        ForeignKey("accounts.id", ondelete="CASCADE"), nullable=False
    )
    filename: Mapped[str] = mapped_column(String(255), nullable=False)
    content: Mapped[str] = mapped_column(Text, nullable=False)
    mapping: Mapped[dict[str, Any]] = mapped_column(JSONB, nullable=False)
    file_hash: Mapped[str | None] = mapped_column(String(64), nullable=True)
    source_format: Mapped[str] = mapped_column(
        String(8), nullable=False, default="csv", server_default="csv"
    )
    status: Mapped[str] = mapped_column(String(12), nullable=False, default="previewed")
    rows_ok: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    rows_error: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    errors: Mapped[list[dict[str, Any]]] = mapped_column(JSONB, nullable=False, default=list)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )
    committed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)

    __table_args__ = (
        Index("ix_imports_user_created", "user_id", "created_at"),
        CheckConstraint("status in ('previewed', 'committed', 'failed')", name="status_valid"),
        CheckConstraint("source_format in ('csv', 'pdf')", name="source_format_valid"),
    )


class AIProvider(Base, TimestampMixin):
    """Per-user AI provider configuration. The secret is AES-256-GCM encrypted."""

    __tablename__ = "ai_providers"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    provider: Mapped[str] = mapped_column(String(32), nullable=False)
    model: Mapped[str] = mapped_column(String(120), nullable=False)
    base_url: Mapped[str | None] = mapped_column(String(255), nullable=True)
    secret: Mapped[bytes | None] = mapped_column(LargeBinary, nullable=True)
    enabled: Mapped[bool] = mapped_column(Boolean, nullable=False, default=True)
    last_used_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    last_error: Mapped[str | None] = mapped_column(String(255), nullable=True)

    __table_args__ = (
        UniqueConstraint("user_id", "provider", name="uq_ai_providers_user_provider"),
        CheckConstraint(
            "provider in ('mock', 'openai', 'anthropic', 'gemini', 'openrouter', "
            "'groq', 'deepseek', 'mistral', 'together', 'opencode')",
            name="provider_valid",
        ),
        CheckConstraint("provider = 'mock' or secret is not null", name="secret_required"),
    )


class AIUsage(Base):
    """Append-only ledger of AI provider token usage and estimated cost in micros."""

    __tablename__ = "ai_usage"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    provider_id: Mapped[UUID | None] = mapped_column(
        ForeignKey("ai_providers.id", ondelete="SET NULL"), nullable=True
    )
    provider: Mapped[str] = mapped_column(String(32), nullable=False)
    kind: Mapped[str] = mapped_column(String(16), nullable=False)
    input_tokens: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    output_tokens: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    total_tokens: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    cost_micros: Mapped[int] = mapped_column(BigInteger, nullable=False, default=0)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )

    __table_args__ = (
        Index("ix_ai_usage_user_created", "user_id", "created_at"),
        CheckConstraint(
            "kind in ('ask', 'categorize', 'probe', 'ocr', 'summary', 'insight', 'import_mapping')",
            name="kind_valid",
        ),
        CheckConstraint(
            "input_tokens >= 0 and output_tokens >= 0 and total_tokens >= 0",
            name="tokens_non_negative",
        ),
        CheckConstraint("cost_micros >= 0", name="cost_non_negative"),
    )


class Change(Base):
    """Append-only change log that powers sync pull and idempotency."""

    __tablename__ = "changes"

    seq: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    entity: Mapped[str] = mapped_column(String(32), nullable=False)
    entity_id: Mapped[UUID] = mapped_column(Uuid, nullable=False)
    op: Mapped[str] = mapped_column(String(8), nullable=False)
    version: Mapped[int] = mapped_column(Integer, nullable=False)
    payload: Mapped[dict[str, Any]] = mapped_column(JSONB, nullable=False)
    client_id: Mapped[UUID | None] = mapped_column(Uuid, nullable=True)
    mutation_id: Mapped[UUID | None] = mapped_column(Uuid, nullable=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), nullable=False
    )

    __table_args__ = (
        Index("ix_changes_user_seq", "user_id", "seq"),
        Index(
            "ux_changes_user_mutation",
            "user_id",
            "mutation_id",
            unique=True,
            postgresql_where=text("mutation_id IS NOT NULL"),
        ),
    )


class PlannedEvent(Base, TimestampMixin):
    """Future income/expense used by the deterministic projection and plan-vs-real."""

    __tablename__ = "planned_events"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    name: Mapped[str] = mapped_column(String(120), nullable=False)
    date: Mapped[date] = mapped_column(Date, nullable=False)
    direction: Mapped[str] = mapped_column(String(8), nullable=False)
    amount_minor: Mapped[int] = mapped_column(BigInteger, nullable=False)
    currency: Mapped[str] = mapped_column(String(10), nullable=False)
    scenario: Mapped[str] = mapped_column(String(60), nullable=False, default="base")
    status: Mapped[str] = mapped_column(String(12), nullable=False, default="planned")
    include_in_projection: Mapped[bool] = mapped_column(Boolean, nullable=False, default=True)
    recurrence: Mapped[str] = mapped_column(String(10), nullable=False, default="none")
    account_id: Mapped[UUID | None] = mapped_column(
        ForeignKey("accounts.id", ondelete="SET NULL"), nullable=True
    )
    category_id: Mapped[UUID | None] = mapped_column(
        ForeignKey("categories.id", ondelete="SET NULL"), nullable=True
    )
    counterparty: Mapped[str | None] = mapped_column(String(160), nullable=True)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)

    __table_args__ = (
        Index("ix_planned_events_user_date", "user_id", "date"),
        CheckConstraint("direction in ('income', 'expense')", name="direction_valid"),
        CheckConstraint("amount_minor > 0", name="amount_positive"),
        CheckConstraint(
            "status in ('planned', 'pending', 'settled', 'cancelled')", name="status_valid"
        ),
        CheckConstraint(
            "recurrence in ('none', 'weekly', 'monthly', 'quarterly', 'yearly')",
            name="recurrence_valid",
        ),
    )


class PlanningSettings(Base, TimestampMixin):
    """Per-user allocation percentages for the 50/30/20 (or custom) split."""

    __tablename__ = "planning_settings"

    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), primary_key=True
    )
    needs_pct: Mapped[int] = mapped_column(Integer, nullable=False, default=50)
    wants_pct: Mapped[int] = mapped_column(Integer, nullable=False, default=30)
    savings_pct: Mapped[int] = mapped_column(Integer, nullable=False, default=20)
    expected_monthly_income_minor: Mapped[int | None] = mapped_column(BigInteger, nullable=True)

    __table_args__ = (
        CheckConstraint(
            "needs_pct >= 0 and wants_pct >= 0 and savings_pct >= 0", name="pct_non_negative"
        ),
        CheckConstraint("needs_pct + wants_pct + savings_pct = 100", name="pct_sum"),
    )


class GoalMilestone(Base, TimestampMixin):
    __tablename__ = "goal_milestones"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    goal_id: Mapped[UUID] = mapped_column(
        ForeignKey("goals.id", ondelete="CASCADE"), nullable=False, index=True
    )
    name: Mapped[str] = mapped_column(String(120), nullable=False)
    target_minor: Mapped[int] = mapped_column(BigInteger, nullable=False)
    target_date: Mapped[date | None] = mapped_column(Date, nullable=True)

    __table_args__ = (
        Index("ix_goal_milestones_goal", "goal_id", "target_minor"),
        CheckConstraint("target_minor > 0", name="target_positive"),
    )


class Reminder(Base, TimestampMixin):
    __tablename__ = "reminders"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    title: Mapped[str] = mapped_column(String(160), nullable=False)
    due_date: Mapped[date] = mapped_column(Date, nullable=False)
    cadence: Mapped[str] = mapped_column(String(10), nullable=False, default="none")
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    completed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)

    __table_args__ = (
        Index("ix_reminders_user_due", "user_id", "due_date"),
        CheckConstraint(
            "cadence in ('none', 'weekly', 'monthly', 'quarterly', 'yearly')",
            name="cadence_valid",
        ),
    )


class Investment(Base, TimestampMixin):
    __tablename__ = "investments"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    name: Mapped[str] = mapped_column(String(120), nullable=False)
    symbol: Mapped[str | None] = mapped_column(String(32), nullable=True)
    asset_class: Mapped[str] = mapped_column(String(12), nullable=False, default="fund")
    invested_minor: Mapped[int] = mapped_column(BigInteger, nullable=False, default=0)
    current_value_minor: Mapped[int] = mapped_column(BigInteger, nullable=False, default=0)
    currency: Mapped[str] = mapped_column(String(10), nullable=False)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)

    __table_args__ = (
        CheckConstraint(
            "asset_class in ('fund', 'etf', 'stock', 'crypto', 'cash', 'other')",
            name="asset_class_valid",
        ),
        CheckConstraint(
            "invested_minor >= 0 and current_value_minor >= 0", name="amounts_non_negative"
        ),
    )


class FrameworkDocument(Base, TimestampMixin):
    """Uploaded .md/.txt financial framework plus the parsed draft."""

    __tablename__ = "framework_documents"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=uuid7)
    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    filename: Mapped[str] = mapped_column(String(255), nullable=False)
    content: Mapped[str] = mapped_column(Text, nullable=False)
    draft: Mapped[dict[str, Any]] = mapped_column(JSONB, nullable=False, default=dict)
    warnings: Mapped[list[str]] = mapped_column(JSONB, nullable=False, default=list)
    status: Mapped[str] = mapped_column(String(10), nullable=False, default="parsed")
    provider: Mapped[str | None] = mapped_column(String(32), nullable=True)
    model: Mapped[str | None] = mapped_column(String(120), nullable=True)
    applied_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)

    __table_args__ = (
        Index("ix_framework_documents_user_created", "user_id", "created_at"),
        CheckConstraint("status in ('parsed', 'applied')", name="status_valid"),
    )
