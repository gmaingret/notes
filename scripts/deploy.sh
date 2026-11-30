#!/usr/bin/env bash
# Deploy the checked-out commit of this repository to this server.
#
#   scripts/deploy.sh            deploy HEAD
#   scripts/deploy.sh --rollback put the previously deployed image back
#
# Refuses to deploy uncommitted changes, so production always matches a commit.
# Before switching it backs up the database and keeps the running image as
# notes-app:previous. If the new version fails its health check, it rolls the
# image back automatically. Database migrations are NOT rolled back: restore the
# backup printed below if a migration has to be undone.
set -euo pipefail
cd "$(dirname "$0")/.."

BACKUP_DIR=/root/backups
HEALTH_URL=http://localhost:8000/health

health_ok() {
  for _ in $(seq 1 45); do
    curl -sf "$HEALTH_URL" >/dev/null && return 0
    sleep 2
  done
  return 1
}

if [ "${1:-}" = "--rollback" ]; then
  docker image inspect notes-app:previous >/dev/null
  docker tag notes-app:previous notes-app:latest
  docker compose up -d --no-build app
  health_ok && echo "Rolled back to the previous image." || { echo "Rollback is not healthy either."; exit 1; }
  exit 0
fi

if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
  echo "Refusing to deploy: there are uncommitted changes (commit them first)." >&2
  git status --short --untracked-files=no >&2
  exit 1
fi

SHA=$(git rev-parse --short HEAD)
echo "Deploying $(git log -1 --format='%h %s')"

mkdir -p "$BACKUP_DIR"
DB_USER=$(grep '^DB_USER=' .env | cut -d= -f2-)
BACKUP="$BACKUP_DIR/notes-db-$(date +%F-%H%M)-before-$SHA.sql.gz"
docker compose exec -T db pg_dumpall -U "$DB_USER" | gzip > "$BACKUP"
echo "Database backup: $BACKUP"

docker image inspect notes-app:latest >/dev/null 2>&1 && docker tag notes-app:latest notes-app:previous
docker compose build app
docker tag notes-app:latest "notes-app:$SHA"
docker compose up -d app

if health_ok; then
  echo "$SHA" > .deployed-sha
  echo "Deployed $SHA."
else
  echo "Health check failed — rolling back the image." >&2
  docker tag notes-app:previous notes-app:latest
  docker compose up -d --no-build app
  exit 1
fi
