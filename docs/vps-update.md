# VPS auto-update

Fin updates a Docker Compose VPS by checking out the newest `v*` release tag,
rebuilding the stack and verifying `/health` before accepting it. A failed
build or health check returns to the previous commit and rebuilds it.

## Manual use

    cd /opt/fin
    ./scripts/vps-update.sh --check
    ./scripts/vps-update.sh --dry-run
    HEALTH_URL="https://fin.example.com/ready" ./scripts/vps-update.sh

Required files: `deploy/fin/.env` and `deploy/fin/docker-compose.yml`. The
script uses git tags, not the GitHub API; the VPS checkout must have the
`origin` remote and tags.

## systemd timer

`/etc/systemd/system/fin-update.service`

    [Unit]
    Description=Update Fin to the latest release
    After=docker.service network-online.target
    Wants=network-online.target

    [Service]
    Type=oneshot
    WorkingDirectory=/opt/fin
    Environment=HEALTH_URL=https://fin.example.com/ready
    ExecStart=/opt/fin/scripts/vps-update.sh

`/etc/systemd/system/fin-update.timer`

    [Unit]
    Description=Daily Fin update check

    [Timer]
    OnCalendar=daily
    Persistent=true

    [Install]
    WantedBy=timers.target

Enable it:

    sudo systemctl daemon-reload
    sudo systemctl enable --now fin-update.timer
    systemctl list-timers fin-update.timer

## Limits

- The script updates source and containers; it does not update the host OS or Docker.
- The database is not dumped before an update. The compose backup service keeps
  nightly dumps; for high-risk releases run `pg_dump` first and test the restore.
- Cloudflare Tunnel/DNS is not touched. If cloudflared runs on the host, update it
  separately.
- A release tag must exist and match the code; tags are not reused.
- The first real test needs a VPS with SSH access and a domain; the local Compose
  smoke test covers the stack itself.
