"""Regression guards for the dependency policy from issue #29."""

from __future__ import annotations

import tomllib
from pathlib import Path

PACKAGE_DIR = Path(__file__).resolve().parents[1]


def _satisfies(version: str, spec: str) -> bool:
    parts = tuple(int(part) for part in version.split(".")[:3])
    for clause in spec.split(","):
        clause = clause.strip()
        boundary = tuple(int(part) for part in clause.lstrip("<>=~").split("."))
        if clause.startswith(">=") and parts < boundary:
            return False
        if clause.startswith("<") and not clause.startswith("<=") and parts >= boundary:
            return False
    return True


def test_declared_pytest_pin() -> None:
    project = tomllib.loads((PACKAGE_DIR / "pyproject.toml").read_text(encoding="utf-8"))["project"]
    assert "pytest>=9.0.3,<10" in project["optional-dependencies"]["dev"]


def test_lock_honours_declared_pytest_pin() -> None:
    lock = tomllib.loads((PACKAGE_DIR / "uv.lock").read_text(encoding="utf-8"))
    versions = {package["name"]: package["version"] for package in lock["package"]}
    assert _satisfies(versions["pytest"], ">=9.0.3,<10")
