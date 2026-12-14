"""Regression guards for the dependency policy and automation from issue #29."""

from __future__ import annotations

import tomllib
from pathlib import Path

import yaml

PACKAGE_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = PACKAGE_DIR.parents[1]


def test_declared_dependency_pins() -> None:
    project = tomllib.loads((PACKAGE_DIR / "pyproject.toml").read_text(encoding="utf-8"))["project"]
    dev = project["optional-dependencies"]["dev"]
    assert "pytest>=9.0.3,<10" in dev
    assert "pytest-asyncio>=1.5,<2" in dev


def test_asyncio_fixture_loop_scope_is_explicit() -> None:
    pyproject = tomllib.loads((PACKAGE_DIR / "pyproject.toml").read_text(encoding="utf-8"))
    scope = pyproject["tool"]["pytest"]["ini_options"]["asyncio_default_fixture_loop_scope"]
    assert scope == "fixture-scope"


def test_dependabot_covers_every_ecosystem() -> None:
    path = REPO_ROOT / ".github" / "dependabot.yml"
    config = yaml.safe_load(path.read_text(encoding="utf-8"))
    assert config["version"] == 2
    entries = [(update["package-ecosystem"], update["directory"]) for update in config["updates"]]
    assert len(entries) == len(set(entries))
    expected = {
        ("pip", "/packages/py-core"),
        ("pip", "/apps/fin-api"),
        ("pip", "/apps/fin-cli"),
        ("npm", "/apps/fin-web"),
        ("cargo", "/apps/fin-desktop/src-tauri"),
        ("docker", "/apps/fin-api"),
        ("docker", "/apps/fin-web"),
        ("github-actions", "/"),
    }
    assert expected <= set(entries)


def test_ci_audits_every_dependency_family() -> None:
    path = REPO_ROOT / ".github" / "workflows" / "ci.yml"
    workflow = yaml.safe_load(path.read_text(encoding="utf-8"))
    jobs = workflow["jobs"]

    def runs(job: str) -> str:
        return "".join(step.get("run", "") for step in jobs[job]["steps"])

    def uses(job: str) -> list[str]:
        return [step.get("uses", "") for step in jobs[job]["steps"]]

    assert "pip-audit" in runs("api")
    assert "pip-audit" in runs("cli")
    assert "npm audit" in runs("web")
    assert any(action.startswith("rustsec/audit-check@") for action in uses("desktop"))
