"""fx rates

Revision ID: c4f1a9d2b7e6
Revises: a8e2901cb0b8
Create Date: 2026-12-14 10:00:00.000000
"""

from __future__ import annotations

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "c4f1a9d2b7e6"
down_revision: str | None = "a8e2901cb0b8"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_table(
        "fx_rates",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("from_currency", sa.String(length=3), nullable=False),
        sa.Column("to_currency", sa.String(length=3), nullable=False),
        sa.Column("rate_date", sa.Date(), nullable=False),
        sa.Column("rate_micros", sa.BigInteger(), nullable=False),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            server_default=sa.text("now()"),
            nullable=False,
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(timezone=True),
            server_default=sa.text("now()"),
            nullable=False,
        ),
        sa.Column("version", sa.Integer(), nullable=False),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True),
        sa.CheckConstraint(
            "from_currency ~ '^[A-Z]{3}$' AND to_currency ~ '^[A-Z]{3}$'",
            name=op.f("ck_fx_rates_currency_codes"),
        ),
        sa.CheckConstraint("from_currency <> to_currency", name=op.f("ck_fx_rates_pair_distinct")),
        sa.CheckConstraint("rate_micros > 0", name=op.f("ck_fx_rates_rate_positive")),
        sa.CheckConstraint("version >= 1", name=op.f("ck_fx_rates_version_positive")),
        sa.ForeignKeyConstraint(
            ["user_id"],
            ["users.id"],
            name=op.f("fk_fx_rates_user_id_users"),
            ondelete="CASCADE",
        ),
        sa.PrimaryKeyConstraint("id", name=op.f("pk_fx_rates")),
    )
    op.create_index(op.f("ix_fx_rates_user_id"), "fx_rates", ["user_id"], unique=False)
    op.create_index(
        "ux_fx_rates_user_pair_date",
        "fx_rates",
        ["user_id", "from_currency", "to_currency", "rate_date"],
        unique=True,
        postgresql_where=sa.text("deleted_at IS NULL"),
    )


def downgrade() -> None:
    op.drop_index("ux_fx_rates_user_pair_date", table_name="fx_rates")
    op.drop_index(op.f("ix_fx_rates_user_id"), table_name="fx_rates")
    op.drop_table("fx_rates")
