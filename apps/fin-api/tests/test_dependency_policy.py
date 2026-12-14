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


def _locked_versions() -> dict[str, str]:
    lock = tomllib.loads((PACKAGE_DIR / "uv.lock").read_text(encoding="utf-8"))
    versions: dict[str, str] = {}
    for package in lock["package"]:
        versions.setdefault(package["name"], package["version"])
    return versions


def test_declared_dependency_pins() -> None:
    project = tomllib.loads((PACKAGE_DIR / "pyproject.toml").read_text(encoding="utf-8"))["project"]
    dev = project["optional-dependencies"]["dev"]
    assert "cryptography>=50,<52" in project["dependencies"]
    assert "pytest>=9.0.3,<10" in dev
    assert "pytest-asyncio>=1.5,<2" in dev


def test_lock_honours_declared_pins() -> None:
    versions = _locked_versions()
    assert _satisfies(versions["cryptography"], ">=50,<52")
    assert _satisfies(versions["pytest"], ">=9.0.3,<10")
    assert _satisfies(versions["pytest-asyncio"], ">=1.5,<2")
