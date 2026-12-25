"""allow the opencode AI provider

Revision ID: d4e8b1c6f2a9
Revises: c9f4a2b8e6d1
Create Date: 2026-12-25 01:35:00.000000
"""

from __future__ import annotations

from collections.abc import Sequence

from alembic import op

revision: str = "d4e8b1c6f2a9"
down_revision: str | None = "c9f4a2b8e6d1"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

_OLD = (
    "provider in ('mock', 'openai', 'anthropic', 'gemini', 'openrouter', "
    "'groq', 'deepseek', 'mistral', 'together')"
)
_NEW = (
    "provider in ('mock', 'openai', 'anthropic', 'gemini', 'openrouter', "
    "'groq', 'deepseek', 'mistral', 'together', 'opencode')"
)


def upgrade() -> None:
    op.drop_constraint(op.f("ck_ai_providers_provider_valid"), "ai_providers", type_="check")
    op.create_check_constraint(op.f("ck_ai_providers_provider_valid"), "ai_providers", _NEW)


def downgrade() -> None:
    op.drop_constraint(op.f("ck_ai_providers_provider_valid"), "ai_providers", type_="check")
    op.create_check_constraint(op.f("ck_ai_providers_provider_valid"), "ai_providers", _OLD)
