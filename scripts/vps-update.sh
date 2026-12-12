#!/usr/bin/env bash
# Fin VPS auto-update: checkout the latest v* release, rebuild Compose, verify health, rollback on failure.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

DEPLOY_DIR="${DEPLOY_DIR:-$ROOT/deploy/fin}"
COMPOSE_FILE="${COMPOSE_FILE:-$DEPLOY_DIR/docker-compose.yml}"
ENV_FILE="${ENV_FILE:-$DEPLOY_DIR/.env}"
HEALTH_URL="${HEALTH_URL:-}"
CHECK_ONLY=0
DRY_RUN=0

usage() {
  echo "usage: $0 [--check] [--dry-run]" >&2
  echo "  --check    report whether a newer v* tag exists" >&2
  echo "  --dry-run  print the actions without changing the checkout" >&2
  echo "env: DEPLOY_DIR, COMPOSE_FILE, ENV_FILE, HEALTH_URL" >&2
}

for arg in "$@"; do
  case "$arg" in
    --check) CHECK_ONLY=1 ;;
    --dry-run) DRY_RUN=1 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "unknown option: $arg" >&2; usage; exit 2 ;;
  esac
done

for tool in git docker curl; do
  command -v "$tool" >/dev/null 2>&1 || { echo "missing $tool" >&2; exit 1; }
done

git fetch --tags --prune --force origin

current="$(git describe --tags --exact-match 2>/dev/null || true)"
latest="$(git tag --list 'v*' --sort=-v:refname | head -n1)"

if [ -z "$latest" ]; then
  echo "no v* release tags found"
  exit 0
fi

if [ "$latest" = "$current" ]; then
  echo "already on $latest"
  exit 0
fi

if [ "$CHECK_ONLY" = 1 ]; then
  printf 'update available: %s (current: %s)\n' "$latest" "${current:-detached}"
  exit 0
fi

if [ "$DRY_RUN" = 1 ]; then
  printf 'would checkout %s, run docker compose up -d --build, and verify %s\n' "$latest" "${HEALTH_URL:-health (not set)}"
  exit 0
fi

[ -f "$ENV_FILE" ] || { echo "missing env file: $ENV_FILE" >&2; exit 1; }
[ -f "$COMPOSE_FILE" ] || { echo "missing compose file: $COMPOSE_FILE" >&2; exit 1; }

previous="$(git rev-parse HEAD)"
echo "updating ${current:-detached} -> $latest"
git checkout --detach "$latest"

if docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" up -d --build --remove-orphans; then
  if [ -n "$HEALTH_URL" ]; then
    for _ in $(seq 1 60); do
      if curl -fsS "$HEALTH_URL" >/dev/null 2>&1; then
        echo "health ok: $HEALTH_URL"
        exit 0
      fi
      sleep 2
    done
    echo "health check failed; rolling back" >&2
  else
    echo "deploy started; set HEALTH_URL to gate updates on /health"
    exit 0
  fi
else
  echo "compose update failed; rolling back" >&2
fi

git checkout --detach "$previous"
docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" up -d --build --remove-orphans
echo "rolled back to $previous" >&2
exit 1
