"""financial framework: wide currencies, transfers, planning, milestones, reminders, investments

Revision ID: c9f4a2b8e6d1
Revises: b6e2a1c9d4f7
Create Date: 2026-12-22 03:00:00.000000
"""

from __future__ import annotations

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "c9f4a2b8e6d1"
down_revision: str | None = "b6e2a1c9d4f7"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    for table, column in (
        ("users", "base_currency"),
        ("accounts", "currency"),
        ("transactions", "currency"),
        ("subscriptions", "currency"),
        ("budgets", "currency"),
        ("goals", "currency"),
        ("fx_rates", "from_currency"),
        ("fx_rates", "to_currency"),
    ):
        op.alter_column(
            table, column, type_=sa.String(length=10), existing_type=sa.String(length=3)
        )

    op.add_column("categories", sa.Column("bucket", sa.String(length=12), nullable=True))
    op.create_check_constraint(
        op.f("ck_categories_bucket_valid"),
        "categories",
        "bucket is null or bucket in ('needs', 'wants', 'savings')",
    )

    op.add_column("transactions", sa.Column("transfer_id", sa.Uuid(), nullable=True))
    op.create_index("ix_transactions_user_transfer", "transactions", ["user_id", "transfer_id"])

    op.add_column(
        "goals",
        sa.Column("priority", sa.Integer(), nullable=False, server_default="100"),
    )
    op.create_check_constraint(op.f("ck_goals_priority_non_negative"), "goals", "priority >= 0")

    op.add_column(
        "fx_rates",
        sa.Column("source", sa.String(length=40), nullable=False, server_default="manual"),
    )
    op.drop_index("ux_fx_rates_user_pair_date", table_name="fx_rates")
    op.create_index(
        "ux_fx_rates_user_pair_date_source",
        "fx_rates",
        ["user_id", "from_currency", "to_currency", "rate_date", "source"],
        unique=True,
        postgresql_where=sa.text("deleted_at IS NULL"),
    )
    op.drop_constraint(op.f("ck_fx_rates_currency_codes"), "fx_rates", type_="check")
    op.create_check_constraint(
        op.f("ck_fx_rates_currency_codes"),
        "fx_rates",
        "from_currency ~ '^[A-Z0-9]{3,10}$' AND to_currency ~ '^[A-Z0-9]{3,10}$'",
    )
    op.drop_constraint(op.f("ck_budgets_period_valid"), "budgets", type_="check")
    op.create_check_constraint(
        op.f("ck_budgets_period_valid"),
        "budgets",
        "period in ('week', 'month', 'quarter', 'year')",
    )

    op.create_table(
        "planned_events",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("name", sa.String(length=120), nullable=False),
        sa.Column("date", sa.Date(), nullable=False),
        sa.Column("direction", sa.String(length=8), nullable=False),
        sa.Column("amount_minor", sa.BigInteger(), nullable=False),
        sa.Column("currency", sa.String(length=10), nullable=False),
        sa.Column("scenario", sa.String(length=60), nullable=False, server_default="base"),
        sa.Column("status", sa.String(length=12), nullable=False, server_default="planned"),
        sa.Column(
            "include_in_projection",
            sa.Boolean(),
            nullable=False,
            server_default=sa.true(),
        ),
        sa.Column("recurrence", sa.String(length=10), nullable=False, server_default="none"),
        sa.Column("account_id", sa.Uuid(), nullable=True),
        sa.Column("category_id", sa.Uuid(), nullable=True),
        sa.Column("counterparty", sa.String(length=160), nullable=True),
        sa.Column("notes", sa.Text(), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.Column(
            "updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.ForeignKeyConstraint(["account_id"], ["accounts.id"], ondelete="SET NULL"),
        sa.ForeignKeyConstraint(["category_id"], ["categories.id"], ondelete="SET NULL"),
        sa.PrimaryKeyConstraint("id", name="pk_planned_events"),
        sa.CheckConstraint(
            "direction in ('income', 'expense')", name="ck_planned_events_direction_valid"
        ),
        sa.CheckConstraint("amount_minor > 0", name="ck_planned_events_amount_positive"),
        sa.CheckConstraint(
            "status in ('planned', 'pending', 'settled', 'cancelled')",
            name="ck_planned_events_status_valid",
        ),
        sa.CheckConstraint(
            "recurrence in ('none', 'weekly', 'monthly', 'quarterly', 'yearly')",
            name="ck_planned_events_recurrence_valid",
        ),
    )
    op.create_index("ix_planned_events_user_id", "planned_events", ["user_id"])
    op.create_index("ix_planned_events_user_date", "planned_events", ["user_id", "date"])

    op.create_table(
        "planning_settings",
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("needs_pct", sa.Integer(), nullable=False, server_default="50"),
        sa.Column("wants_pct", sa.Integer(), nullable=False, server_default="30"),
        sa.Column("savings_pct", sa.Integer(), nullable=False, server_default="20"),
        sa.Column("expected_monthly_income_minor", sa.BigInteger(), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.Column(
            "updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("user_id", name="pk_planning_settings"),
        sa.CheckConstraint(
            "needs_pct >= 0 and wants_pct >= 0 and savings_pct >= 0",
            name="ck_planning_settings_pct_non_negative",
        ),
        sa.CheckConstraint(
            "needs_pct + wants_pct + savings_pct = 100", name="ck_planning_settings_pct_sum"
        ),
    )

    op.create_table(
        "goal_milestones",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("goal_id", sa.Uuid(), nullable=False),
        sa.Column("name", sa.String(length=120), nullable=False),
        sa.Column("target_minor", sa.BigInteger(), nullable=False),
        sa.Column("target_date", sa.Date(), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.Column(
            "updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.ForeignKeyConstraint(["goal_id"], ["goals.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id", name="pk_goal_milestones"),
        sa.CheckConstraint("target_minor > 0", name="ck_goal_milestones_target_positive"),
    )
    op.create_index("ix_goal_milestones_user_id", "goal_milestones", ["user_id"])
    op.create_index("ix_goal_milestones_goal_id", "goal_milestones", ["goal_id"])
    op.create_index("ix_goal_milestones_goal", "goal_milestones", ["goal_id", "target_minor"])

    op.create_table(
        "reminders",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("title", sa.String(length=160), nullable=False),
        sa.Column("due_date", sa.Date(), nullable=False),
        sa.Column("cadence", sa.String(length=10), nullable=False, server_default="none"),
        sa.Column("notes", sa.Text(), nullable=True),
        sa.Column("completed_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.Column(
            "updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id", name="pk_reminders"),
        sa.CheckConstraint(
            "cadence in ('none', 'weekly', 'monthly', 'quarterly', 'yearly')",
            name="ck_reminders_cadence_valid",
        ),
    )
    op.create_index("ix_reminders_user_id", "reminders", ["user_id"])
    op.create_index("ix_reminders_user_due", "reminders", ["user_id", "due_date"])

    op.create_table(
        "investments",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("name", sa.String(length=120), nullable=False),
        sa.Column("symbol", sa.String(length=32), nullable=True),
        sa.Column("asset_class", sa.String(length=12), nullable=False, server_default="fund"),
        sa.Column("invested_minor", sa.BigInteger(), nullable=False, server_default="0"),
        sa.Column("current_value_minor", sa.BigInteger(), nullable=False, server_default="0"),
        sa.Column("currency", sa.String(length=10), nullable=False),
        sa.Column("notes", sa.Text(), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.Column(
            "updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id", name="pk_investments"),
        sa.CheckConstraint(
            "asset_class in ('fund', 'etf', 'stock', 'crypto', 'cash', 'other')",
            name="ck_investments_asset_class_valid",
        ),
        sa.CheckConstraint(
            "invested_minor >= 0 and current_value_minor >= 0",
            name="ck_investments_amounts_non_negative",
        ),
    )
    op.create_index("ix_investments_user_id", "investments", ["user_id"])

    op.create_table(
        "framework_documents",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("filename", sa.String(length=255), nullable=False),
        sa.Column("content", sa.Text(), nullable=False),
        sa.Column("draft", postgresql.JSONB(astext_type=sa.Text()), nullable=False),
        sa.Column(
            "warnings",
            postgresql.JSONB(astext_type=sa.Text()),
            nullable=False,
            server_default=sa.text("'[]'::jsonb"),
        ),
        sa.Column("status", sa.String(length=10), nullable=False, server_default="parsed"),
        sa.Column("provider", sa.String(length=32), nullable=True),
        sa.Column("model", sa.String(length=120), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.Column(
            "updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.Column("applied_at", sa.DateTime(timezone=True), nullable=True),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id", name="pk_framework_documents"),
        sa.CheckConstraint(
            "status in ('parsed', 'applied')", name="ck_framework_documents_status_valid"
        ),
    )
    op.create_index(
        "ix_framework_documents_user_created", "framework_documents", ["user_id", "created_at"]
    )


def downgrade() -> None:
    op.drop_index("ix_framework_documents_user_created", table_name="framework_documents")
    op.drop_table("framework_documents")
    op.drop_index("ix_investments_user_id", table_name="investments")
    op.drop_table("investments")
    op.drop_index("ix_reminders_user_due", table_name="reminders")
    op.drop_index("ix_reminders_user_id", table_name="reminders")
    op.drop_table("reminders")
    op.drop_index("ix_goal_milestones_goal", table_name="goal_milestones")
    op.drop_index("ix_goal_milestones_goal_id", table_name="goal_milestones")
    op.drop_index("ix_goal_milestones_user_id", table_name="goal_milestones")
    op.drop_table("goal_milestones")
    op.drop_table("planning_settings")
    op.drop_index("ix_planned_events_user_date", table_name="planned_events")
    op.drop_index("ix_planned_events_user_id", table_name="planned_events")
    op.drop_table("planned_events")

    op.drop_constraint(op.f("ck_budgets_period_valid"), "budgets", type_="check")
    op.create_check_constraint(
        op.f("ck_budgets_period_valid"),
        "budgets",
        "period in ('month', 'quarter', 'year')",
    )
    op.drop_constraint(op.f("ck_fx_rates_currency_codes"), "fx_rates", type_="check")
    op.create_check_constraint(
        op.f("ck_fx_rates_currency_codes"),
        "fx_rates",
        "from_currency ~ '^[A-Z]{3}$' AND to_currency ~ '^[A-Z]{3}$'",
    )
    op.drop_index("ux_fx_rates_user_pair_date_source", table_name="fx_rates")
    op.create_index(
        "ux_fx_rates_user_pair_date",
        "fx_rates",
        ["user_id", "from_currency", "to_currency", "rate_date"],
        unique=True,
        postgresql_where=sa.text("deleted_at IS NULL"),
    )
    op.drop_column("fx_rates", "source")
    op.drop_constraint(op.f("ck_goals_priority_non_negative"), "goals", type_="check")
    op.drop_column("goals", "priority")
    op.drop_index("ix_transactions_user_transfer", table_name="transactions")
    op.drop_column("transactions", "transfer_id")
    op.drop_constraint(op.f("ck_categories_bucket_valid"), "categories", type_="check")
    op.drop_column("categories", "bucket")
    for table, column in (
        ("users", "base_currency"),
        ("accounts", "currency"),
        ("transactions", "currency"),
        ("subscriptions", "currency"),
        ("budgets", "currency"),
        ("goals", "currency"),
        ("fx_rates", "from_currency"),
        ("fx_rates", "to_currency"),
    ):
        op.alter_column(
            table, column, type_=sa.String(length=3), existing_type=sa.String(length=10)
        )
