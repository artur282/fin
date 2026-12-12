.PHONY: install test lint format type check check-all build clean core-install core-test core-check api-install api-check api-lint api-type api-test cli-install cli-check cli-lint cli-type cli-test web-install web-check android-check desktop-install desktop-build db-up db-down demo demo-reset

install: core-install api-install cli-install
	@echo "install complete"

core-install:
	cd packages/py-core && uv venv --python 3.12 .venv && uv pip install --python .venv/bin/python -e ".[dev]"

api-install:
	cd apps/fin-api && uv sync --extra dev

cli-install:
	cd apps/fin-cli && uv sync --extra dev

web-install:
	cd apps/fin-web && npm ci

core-test:
	cd packages/py-core && .venv/bin/pytest -q

core-check:
	cd packages/py-core && .venv/bin/ruff check . && .venv/bin/ruff format --check . && .venv/bin/mypy src && .venv/bin/pytest -q

api-lint:
	cd apps/fin-api && uv run ruff check . && uv run ruff format --check .

api-type:
	cd apps/fin-api && uv run mypy src

api-test: db-up
	cd apps/fin-api && uv run pytest -q

api-check: api-lint api-type api-test

cli-lint:
	cd apps/fin-cli && uv run ruff check . && uv run ruff format --check .

cli-type:
	cd apps/fin-cli && uv run mypy src

cli-test:
	cd apps/fin-cli && uv run pytest -q

cli-check: cli-lint cli-type cli-test

web-check:
	cd apps/fin-web && npm run typecheck && npm run test && npm run build

android-check:
	cd apps/fin-android && ./gradlew --no-daemon :app:assembleDebug :app:testDebugUnitTest

desktop-install:
	cd apps/fin-desktop && npm ci

desktop-build:
	./scripts/desktop-build.sh

db-up:
	./scripts/test-db.sh start

db-down:
	./scripts/test-db.sh stop

demo:
	./scripts/demo.sh

demo-reset:
	./scripts/demo.sh --reset

test: core-test api-test
	@echo "tests passed"

lint: api-lint
	cd packages/py-core && .venv/bin/ruff check .

format:
	cd packages/py-core && .venv/bin/ruff format .

type: api-type
	cd packages/py-core && .venv/bin/mypy src

check: core-check api-check cli-check web-check
	@echo "all checks passed"

check-all: check android-check
	@echo "all checks including Android passed"

build:
	cd packages/py-core && .venv/bin/python -m build
	cd apps/fin-api && uv run python -m build
	cd apps/fin-cli && uv run python -m build

clean:
	rm -rf packages/py-core/dist packages/py-core/build packages/py-core/.pytest_cache packages/py-core/.mypy_cache packages/py-core/.ruff_cache
	rm -rf apps/fin-api/dist apps/fin-api/.pytest_cache apps/fin-api/.mypy_cache apps/fin-api/.ruff_cache apps/fin-cli/dist apps/fin-cli/.pytest_cache apps/fin-cli/.mypy_cache apps/fin-cli/.ruff_cache apps/fin-web/dist
