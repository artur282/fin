# syntax=docker/dockerfile:1

# Production image for the Fin API: Python 3.12, uv-managed virtualenv, non-root.
FROM python:3.12-slim

# Install uv from its official image instead of polluting the system interpreter.
COPY --from=ghcr.io/astral-sh/uv:0.13.2 /uv /uvx /bin/

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    UV_COMPILE_BYTECODE=1 \
    UV_LINK_MODE=copy \
    UV_NO_CACHE=1 \
    UV_PYTHON=3.12 \
    UV_PYTHON_DOWNLOADS=never \
    UV_PROJECT_ENVIRONMENT=/app/.venv

WORKDIR /app

# fin-api depends on py-core through ../../packages/py-core, so the repository
# layout must be preserved inside the image.
COPY packages/py-core/pyproject.toml packages/py-core/README.md /app/packages/py-core/
COPY packages/py-core/src /app/packages/py-core/src
COPY apps/fin-api/pyproject.toml apps/fin-api/uv.lock apps/fin-api/README.md /app/apps/fin-api/
COPY apps/fin-api/src /app/apps/fin-api/src

RUN uv sync --frozen --no-editable --no-dev --project /app/apps/fin-api

RUN groupadd --gid 10001 fin \
 && useradd --uid 10001 --gid fin --home-dir /app --shell /usr/sbin/nologin fin

ENV PATH="/app/.venv/bin:$PATH"

USER fin
WORKDIR /app/apps/fin-api

EXPOSE 8000

# Apply migrations before serving. If the migration fails the container exits
# without starting the server, so a broken schema never serves traffic.
CMD ["sh", "-c", "fin-api migrate && exec fin-api serve --host 0.0.0.0 --port 8000"]
