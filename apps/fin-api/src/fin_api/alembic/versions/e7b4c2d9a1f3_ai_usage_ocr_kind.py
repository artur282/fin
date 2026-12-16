"""add ocr to ai usage kinds

Revision ID: e7b4c2d9a1f3
Revises: d9f3b2a7c1e4
Create Date: 2026-12-14 13:00:00.000000
"""

from __future__ import annotations

from collections.abc import Sequence

from alembic import op

revision: str = "e7b4c2d9a1f3"
down_revision: str | None = "d9f3b2a7c1e4"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.drop_constraint(op.f("ck_ai_usage_kind_valid"), "ai_usage", type_="check")
    op.create_check_constraint(
        op.f("ck_ai_usage_kind_valid"),
        "ai_usage",
        "kind in ('ask', 'categorize', 'probe', 'ocr')",
    )


def downgrade() -> None:
    op.drop_constraint(op.f("ck_ai_usage_kind_valid"), "ai_usage", type_="check")
    op.create_check_constraint(
        op.f("ck_ai_usage_kind_valid"),
        "ai_usage",
        "kind in ('ask', 'categorize', 'probe')",
    )
