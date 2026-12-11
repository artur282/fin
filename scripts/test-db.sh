#!/usr/bin/env bash
# Start or stop the disposable PostgreSQL instance used by the API tests.
set -euo pipefail

NAME="${FIN_TEST_DB_NAME:-fin-test-db}"
PORT="${FIN_TEST_DB_PORT:-55432}"
PASSWORD="${FIN_TEST_DB_PASSWORD:-fin}"

case "${1:-start}" in
  start)
    if ! docker ps -a --format '{{.Names}}' | grep -qx "$NAME"; then
      docker run -d --name "$NAME" \
        -e POSTGRES_USER=fin -e POSTGRES_PASSWORD="$PASSWORD" -e POSTGRES_DB=fin_test \
        -p "$PORT:5432" postgres:16-alpine >/dev/null
    else
      docker start "$NAME" >/dev/null
    fi
    for _ in $(seq 1 60); do
      if docker exec "$NAME" pg_isready -U fin -d fin_test >/dev/null 2>&1; then
        echo "postgres test database ready on 127.0.0.1:$PORT"
        exit 0
      fi
      sleep 1
    done
    echo "postgres test database did not become ready" >&2
    exit 1
    ;;
  stop)
    docker stop "$NAME" >/dev/null 2>&1 || true
    echo "postgres test database stopped"
    ;;
  *)
    echo "usage: $0 [start|stop]" >&2
    exit 2
    ;;
esac
