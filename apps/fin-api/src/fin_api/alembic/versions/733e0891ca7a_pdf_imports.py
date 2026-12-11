"""pdf imports

Revision ID: 733e0891ca7a
Revises: 1c38c88cf848
Create Date: 2026-12-11 09:02:17.092036
"""

from __future__ import annotations

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "733e0891ca7a"
down_revision: str | None = "1c38c88cf848"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column("imports", sa.Column("file_hash", sa.String(length=64), nullable=True))
    op.add_column(
        "imports",
        sa.Column("source_format", sa.String(length=8), server_default="csv", nullable=False),
    )
    op.create_check_constraint(
        op.f("ck_imports_source_format_valid"),
        "imports",
        "source_format in ('csv', 'pdf')",
    )


def downgrade() -> None:
    op.drop_constraint(op.f("ck_imports_source_format_valid"), "imports", type_="check")
    op.drop_column("imports", "source_format")
    op.drop_column("imports", "file_hash")
