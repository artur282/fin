#!/usr/bin/env bash
# 60-second demo: disposable PostgreSQL, seeded data, API and web on localhost.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

RESET=""
if [[ "${1:-}" == "--reset" ]]; then
  RESET="1"
fi

export FIN_DATABASE_URL="${FIN_DATABASE_URL:-postgresql+asyncpg://fin:fin@127.0.0.1:55432/fin_demo}"
START=$SECONDS

./scripts/test-db.sh start >/dev/null

if [[ -n "$RESET" ]]; then
  docker exec fin-test-db psql -U fin -d postgres -qc "DROP DATABASE IF EXISTS fin_demo" >/dev/null
fi
if ! docker exec fin-test-db psql -U fin -d postgres -tAc "SELECT 1 FROM pg_database WHERE datname='fin_demo'" | grep -q 1; then
  docker exec fin-test-db createdb -U fin fin_demo
fi

echo "Migrating and seeding fin_demo..."
(cd apps/fin-api && uv run fin-api migrate >/dev/null && uv run fin-api seed)

setsid uv --directory apps/fin-api run fin-api serve --host 127.0.0.1 --port 8000 &
API_PID=$!
setsid npm --prefix apps/fin-web run dev -- --host 127.0.0.1 --port 5173 &
WEB_PID=$!

cleanup() {
  kill -TERM -"$API_PID" -"$WEB_PID" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

for _ in $(seq 1 60); do
  if curl -sf http://127.0.0.1:8000/health >/dev/null 2>&1 \
    && curl -sf http://127.0.0.1:5173/ >/dev/null 2>&1; then
    break
  fi
  sleep 0.5
done

if ! curl -sf http://127.0.0.1:8000/health >/dev/null 2>&1; then
  echo "The API did not start. Check the logs above." >&2
  exit 1
fi

cat <<EOF

Fin demo is ready in $((SECONDS-START))s.

  Web:  http://127.0.0.1:5173
  API:  http://127.0.0.1:8000/docs
  User: demo@example.com
  Pass: demo-password-123

Follow docs/demo.md for the 60-second tour. Press Ctrl+C to stop.
EOF

wait
