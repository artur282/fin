#!/bin/sh
# Periodic PostgreSQL dump with retention, run by the "backup" service.
# POSIX sh so it works in postgres:16-alpine without extra packages.
set -eu

: "${POSTGRES_USER:?POSTGRES_USER must be set}"
: "${POSTGRES_DB:?POSTGRES_DB must be set}"
: "${POSTGRES_PASSWORD:?POSTGRES_PASSWORD must be set}"
: "${BACKUP_RETENTION_DAYS:=7}"
: "${BACKUP_INTERVAL_SECONDS:=86400}"

BACKUP_DIR=/backups
PGHOST=db

export PGPASSWORD="${POSTGRES_PASSWORD}"

log() {
	printf '%s [backup] %s\n' "$(date -u '+%Y-%m-%dT%H:%M:%SZ')" "$*"
}

prune() {
	# Delete dumps last modified more than BACKUP_RETENTION_DAYS days ago.
	find "${BACKUP_DIR}" -maxdepth 1 -type f -name '*.dump' \
		-mtime "+${BACKUP_RETENTION_DAYS}" -delete
}

dump_once() {
	file="${BACKUP_DIR}/${POSTGRES_DB}-$(date -u '+%Y%m%dT%H%M%SZ').dump"
	log "starting pg_dump of ${POSTGRES_DB} into ${file}"
	if ! pg_dump --host="${PGHOST}" --username="${POSTGRES_USER}" \
		--dbname="${POSTGRES_DB}" -Fc --file="${file}"; then
		rm -f "${file}"
		log "pg_dump failed; removing the partial file"
		return 1
	fi
	log "backup written: ${file}"
	prune
	log "pruned dumps older than ${BACKUP_RETENTION_DAYS} days"
}

mkdir -p "${BACKUP_DIR}"
log "backup loop starting: host=${PGHOST} db=${POSTGRES_DB} interval=${BACKUP_INTERVAL_SECONDS}s retention=${BACKUP_RETENTION_DAYS}d"

# Dump immediately so a fresh deployment has a backup, then sleep between runs.
while true; do
	if dump_once; then
		:
	else
		log "backup failed; retrying at the next interval"
	fi
	sleep "${BACKUP_INTERVAL_SECONDS}"
done
