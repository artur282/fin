"""user onboarding state and preferred language

Revision ID: f3a9d2c7b1e4
Revises: d4e8b1c6f2a9
Create Date: 2026-12-25 04:30:00.000000
"""

from __future__ import annotations

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "f3a9d2c7b1e4"
down_revision: str | None = "d4e8b1c6f2a9"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column(
        "users",
        sa.Column(
            "preferred_language",
            sa.String(length=8),
            nullable=False,
            server_default="en",
        ),
    )
    op.add_column(
        "users",
        sa.Column("onboarding_completed_at", sa.DateTime(timezone=True), nullable=True),
    )
    op.create_check_constraint(
        op.f("ck_users_preferred_language_valid"),
        "users",
        "preferred_language in ('en', 'es')",
    )
    # Existing accounts already finished setting up Fin; do not force them
    # through the first-run tour after upgrading.
    op.execute(
        "UPDATE users SET onboarding_completed_at = created_at "
        "WHERE onboarding_completed_at IS NULL"
    )


def downgrade() -> None:
    op.drop_constraint(op.f("ck_users_preferred_language_valid"), "users", type_="check")
    op.drop_column("users", "onboarding_completed_at")
    op.drop_column("users", "preferred_language")
