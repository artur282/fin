"""subscription direction

Revision ID: a3f7c1e9d2b6
Revises: f3a9d2c7b1e4
Create Date: 2026-12-28 12:00:00.000000
"""

from __future__ import annotations

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "a3f7c1e9d2b6"
down_revision: str | None = "f3a9d2c7b1e4"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column(
        "subscriptions",
        sa.Column(
            "direction",
            sa.String(length=10),
            nullable=False,
            server_default="expense",
        ),
    )
    op.create_check_constraint(
        op.f("ck_subscriptions_direction_valid"),
        "subscriptions",
        "direction in ('expense', 'income')",
    )


def downgrade() -> None:
    op.drop_constraint(op.f("ck_subscriptions_direction_valid"), "subscriptions", type_="check")
    op.drop_column("subscriptions", "direction")
