.RECIPEPREFIX = >
.PHONY: install test lint format type check build clean

install:
> cd packages/py-core && uv venv --python 3.12 .venv && uv pip install --python .venv/bin/python -e ".[dev]"

test:
> cd packages/py-core && .venv/bin/pytest -q

lint:
> cd packages/py-core && .venv/bin/ruff check .

format:
> cd packages/py-core && .venv/bin/ruff format .

type:
> cd packages/py-core && .venv/bin/mypy src

check: lint type test

build:
> cd packages/py-core && .venv/bin/python -m build

clean:
> rm -rf packages/py-core/dist packages/py-core/build packages/py-core/.pytest_cache packages/py-core/.mypy_cache packages/py-core/.ruff_cache
