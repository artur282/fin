"""Regression guards for the dependency policy from issue #29."""

from __future__ import annotations

import tomllib
from pathlib import Path
from typing import Any

import pytest
from packaging.requirements import InvalidRequirement, Requirement
from packaging.specifiers import InvalidSpecifier, SpecifierSet
from packaging.utils import canonicalize_name
from packaging.version import InvalidVersion, Version

PACKAGE_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = PACKAGE_DIR.parents[1]

MANIFESTS = {
    "fin-api": REPO_ROOT / "apps" / "fin-api" / "pyproject.toml",
    "fin-cli": REPO_ROOT / "apps" / "fin-cli" / "pyproject.toml",
    "py-core": REPO_ROOT / "packages" / "py-core" / "pyproject.toml",
}
LOCKS = {
    "fin-api": REPO_ROOT / "apps" / "fin-api" / "uv.lock",
    "fin-cli": REPO_ROOT / "apps" / "fin-cli" / "uv.lock",
}
# Which manifest groups each tracked lock must resolve.
POLICY = {
    "fin-api": {
        "fin-api": ("dependencies", "dev"),
        "py-core": ("dependencies", "dev"),
    },
    "fin-cli": {
        "fin-cli": ("dependencies", "dev"),
        "py-core": ("dependencies", "keyring"),
    },
}
SUPPORTED_OPERATORS = frozenset({">=", "<=", "==", "!=", "~=", ">", "<"})


def _parse_specifier(spec: str) -> SpecifierSet:
    try:
        parsed = SpecifierSet(spec)
    except InvalidSpecifier as exc:
        raise ValueError(f"unsupported specifier: {spec!r}") from exc
    for clause in parsed:
        if clause.operator not in SUPPORTED_OPERATORS:
            raise ValueError(f"unsupported specifier operator: {clause.operator!r}")
    return parsed


def _satisfies(version: str, spec: str) -> bool:
    try:
        parsed_version = Version(version)
    except InvalidVersion as exc:
        raise ValueError(f"invalid version: {version!r}") from exc
    return _parse_specifier(spec).contains(parsed_version)


def _locked_versions(lock_text: str) -> dict[str, str]:
    lock = tomllib.loads(lock_text)
    versions: dict[str, str] = {}
    for package in lock["package"]:
        name = canonicalize_name(package["name"])
        version = package["version"]
        if name in versions:
            raise ValueError(
                f"duplicate locked versions for {name}: {versions[name]} and {version}"
            )
        versions[name] = version
    return versions


def _load_manifest(path: Path) -> dict[str, Any]:
    return tomllib.loads(path.read_text(encoding="utf-8"))


def _group_entries(manifest: dict[str, Any], group: str) -> list[str]:
    project = manifest["project"]
    if group == "dependencies":
        return list(project.get("dependencies", []))
    if group == "dev":
        entries = list(project.get("optional-dependencies", {}).get("dev", []))
        entries.extend(manifest.get("dependency-groups", {}).get("dev", []))
        return entries
    if group == "keyring":
        return list(project.get("optional-dependencies", {}).get("keyring", []))
    raise ValueError(f"unknown manifest group: {group!r}")


def _parse_requirement(raw: str) -> tuple[str, str]:
    try:
        requirement = Requirement(raw)
    except InvalidRequirement as exc:
        raise ValueError(f"invalid requirement: {raw!r}") from exc
    return canonicalize_name(requirement.name), str(requirement.specifier)


def _declared(manifest: dict[str, Any], group: str) -> dict[str, str]:
    requirements: dict[str, str] = {}
    for raw in _group_entries(manifest, group):
        name, spec = _parse_requirement(raw)
        requirements[name] = spec
    return requirements


@pytest.mark.parametrize(
    ("manifest_name", "group", "dependency"),
    [
        ("fin-cli", "dependencies", "rich"),
        ("py-core", "dependencies", "rich"),
        ("fin-api", "dev", "mypy"),
        ("fin-cli", "dev", "mypy"),
        ("py-core", "dev", "mypy"),
        ("fin-api", "dev", "reportlab"),
    ],
)
def test_declared_policy_pins(manifest_name: str, group: str, dependency: str) -> None:
    manifest = _load_manifest(MANIFESTS[manifest_name])
    spec = _declared(manifest, group)[dependency]
    assert spec, f"{dependency} in {manifest_name} must keep an upper bound"
    width = {"rich": 16, "mypy": 3, "reportlab": 6}[dependency]
    assert _satisfies(f"{width}.0.0", spec) is False
    assert _satisfies(f"{width - 1}.0.0", spec) is True


@pytest.mark.parametrize("lock_name", sorted(POLICY))
def test_tracked_lock_honours_declared_pins(lock_name: str) -> None:
    versions = _locked_versions(LOCKS[lock_name].read_text(encoding="utf-8"))
    for manifest_name, groups in POLICY[lock_name].items():
        manifest = _load_manifest(MANIFESTS[manifest_name])
        for group in groups:
            for name, spec in _declared(manifest, group).items():
                assert name in versions, f"{manifest_name} {group}: {name} missing from {lock_name}"
                if spec:
                    assert _satisfies(versions[name], spec), (
                        f"{lock_name} locks {name}=={versions[name]}, "
                        f"which violates {manifest_name} {group} pin {spec}"
                    )


def test_satisfies_uses_pep440_specifiers() -> None:
    assert _satisfies("15.4.0", ">=13.7,<16") is True
    assert _satisfies("16.0.0", ">=13.7,<16") is False
    assert _satisfies("13.7.1", "~=13.7") is True
    assert _satisfies("14.0.0", "~=13.7") is False
    assert _satisfies("1.5.0", "!=1.5.0") is False


def test_unsupported_specifiers_fail() -> None:
    with pytest.raises(ValueError, match="unsupported specifier"):
        _satisfies("15.0.0", "^15.0.0")
    with pytest.raises(ValueError, match="unsupported specifier"):
        _satisfies("15.0.0", ">=not-a-version")
    with pytest.raises(ValueError, match="unsupported specifier operator"):
        _satisfies("15.0.0", "===15.0.0")


def test_duplicate_lock_versions_fail() -> None:
    lock_text = (
        "version = 1\n"
        '[[package]]\nname = "rich"\nversion = "14.0.0"\n'
        '[[package]]\nname = "rich"\nversion = "15.0.0"\n'
    )
    with pytest.raises(ValueError, match="duplicate locked versions"):
        _locked_versions(lock_text)


def test_locked_mismatch_fails() -> None:
    versions = _locked_versions('version = 1\n[[package]]\nname = "rich"\nversion = "15.0.0"\n')
    assert _satisfies(versions["rich"], ">=13.7,<16") is True
    assert _satisfies(versions["rich"], ">=13.7,<15") is False
