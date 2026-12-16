"""add category rules and ai insight usage kinds

Revision ID: b6e2a1c9d4f7
Revises: f4a7c2e9b1d6
Create Date: 2026-12-16 10:00:00.000000
"""

from __future__ import annotations

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "b6e2a1c9d4f7"
down_revision: str | None = "f4a7c2e9b1d6"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_table(
        "category_rules",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("match_pattern", sa.String(length=160), nullable=False),
        sa.Column("category_id", sa.Uuid(), nullable=False),
        sa.Column("version", sa.Integer(), nullable=False, server_default="1"),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            server_default=sa.func.now(),
            nullable=False,
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(timezone=True),
            server_default=sa.func.now(),
            nullable=False,
        ),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.ForeignKeyConstraint(["category_id"], ["categories.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id", name="pk_category_rules"),
        sa.CheckConstraint("version >= 1", name="ck_category_rules_version_positive"),
    )
    op.create_index("ix_category_rules_user_id", "category_rules", ["user_id"])
    op.create_index(
        "ux_category_rules_user_pattern",
        "category_rules",
        ["user_id", "match_pattern"],
        unique=True,
        postgresql_where=sa.text("deleted_at IS NULL"),
    )
    op.drop_constraint(op.f("ck_ai_usage_kind_valid"), "ai_usage", type_="check")
    op.create_check_constraint(
        op.f("ck_ai_usage_kind_valid"),
        "ai_usage",
        "kind in ('ask', 'categorize', 'probe', 'ocr', 'summary', 'insight', 'import_mapping')",
    )


def downgrade() -> None:
    op.drop_constraint(op.f("ck_ai_usage_kind_valid"), "ai_usage", type_="check")
    op.create_check_constraint(
        op.f("ck_ai_usage_kind_valid"),
        "ai_usage",
        "kind in ('ask', 'categorize', 'probe', 'ocr')",
    )
    op.drop_index("ux_category_rules_user_pattern", table_name="category_rules")
    op.drop_index("ix_category_rules_user_id", table_name="category_rules")
    op.drop_table("category_rules")
