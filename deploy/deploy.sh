#!/usr/bin/env bash
# Deploys one commit on the Oracle VM. Started by the GitHub Actions deploy job over SSH, through
# ~/bin/interviewloop-deploy (installed by deploy/setup-vm.sh), from the project directory.
#
#   1. back up Postgres (prompts, golden set and all user data live there)
#   2. remember the running app image for rollback
#   3. check out the commit (.env and other git-ignored files are left alone)
#   4. rebuild and restart the services that are running now
#   5. wait for "Started InterviewerApplication"; if it doesn't come, roll back code and image
#
# Usage: deploy.sh <40-character commit sha>
set -euo pipefail

SHA="${1:?usage: deploy.sh <commit sha>}"
BACKUP_DIR="${BACKUP_DIR:-$HOME/interviewloop-backups}"
KEEP_BACKUPS="${KEEP_BACKUPS:-14}"
HEALTH_TIMEOUT="${HEALTH_TIMEOUT:-240}"

log() { echo "[deploy $(date -u +%H:%M:%S)] $*"; }

env_value() {  # reads KEY=value from .env without executing it
  grep -E "^$1=" .env | tail -1 | cut -d= -f2- | tr -d '"'"'" || true
}

[ -f .env ] || { log "No .env in $(pwd); refusing to deploy."; exit 1; }
[ -f docker-compose.yml ] || { log "No docker-compose.yml in $(pwd)."; exit 1; }

PREV_SHA="$(git rev-parse --verify -q HEAD || true)"
log "Deploying ${SHA:0:7} (currently ${PREV_SHA:0:7})"

# 1. backup -----------------------------------------------------------------
if [ -n "$(docker compose ps --status running -q postgres 2>/dev/null)" ]; then
  mkdir -p "$BACKUP_DIR"
  DB_USER="$(env_value DB_USER)"; DB_USER="${DB_USER:-interviewer}"
  DB_NAME="$(env_value DB_NAME)"; DB_NAME="${DB_NAME:-interviewer}"
  BACKUP="$BACKUP_DIR/$(date -u +%Y%m%d-%H%M%S)-${SHA:0:7}.sql.gz"
  docker compose exec -T postgres pg_dump -U "$DB_USER" -d "$DB_NAME" | gzip > "$BACKUP"
  log "Database backed up to $BACKUP ($(du -h "$BACKUP" | cut -f1))"
  # keep the newest $KEEP_BACKUPS
  ls -1t "$BACKUP_DIR"/*.sql.gz 2>/dev/null | tail -n +"$((KEEP_BACKUPS + 1))" | xargs -r rm --
else
  log "Postgres isn't running, so there is nothing to back up."
fi

# 2. rollback point ------------------------------------------------------------
PREV_IMAGE=""
APP_CID="$(docker compose ps -q app 2>/dev/null | head -1)"
if [ -n "$APP_CID" ]; then
  PREV_IMAGE="$(docker inspect -f '{{.Image}}' "$APP_CID")"
  docker tag "$PREV_IMAGE" interviewloop-app:previous
fi

rollback() {
  log "Rolling back to ${PREV_SHA:0:7}"
  [ -n "$PREV_SHA" ] && git checkout --force --quiet "$PREV_SHA"
  if [ -n "$PREV_IMAGE" ]; then
    docker tag interviewloop-app:previous interviewloop-app:latest
    docker compose up -d --no-build app
    log "Previous app image is running again."
  fi
  log "Database migrations already applied are not undone; the backup above has the data from before."
}

# 3. code -----------------------------------------------------------------------
git checkout --force --quiet "$SHA"

# 4. build and restart -------------------------------------------------------------
# Only services that are running now (whisper stays off when speech-to-text runs on Groq).
SERVICES="$(docker compose ps --services --status running 2>/dev/null | tr '\n' ' ')"
[ -n "${SERVICES// }" ] || SERVICES="postgres piper app"
STARTED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
log "Building and starting: $SERVICES"
if ! docker compose up -d --build $SERVICES; then
  log "Build or start failed."
  rollback
  exit 1
fi

# 5. health check -----------------------------------------------------------------
APP_CID="$(docker compose ps -q app | head -1)"
if [ -n "$APP_CID" ] && [ "$(docker inspect -f '{{.State.StartedAt}}' "$APP_CID")" \< "$STARTED" ] \
    && [ "$(docker inspect -f '{{.State.Running}}' "$APP_CID")" = "true" ]; then
  log "The app image didn't change and the app is still running. Done."
  exit 0
fi

log "Waiting up to ${HEALTH_TIMEOUT}s for the bot to start…"
deadline=$((SECONDS + HEALTH_TIMEOUT))
while [ "$SECONDS" -lt "$deadline" ]; do
  logs="$(docker compose logs --no-color --since "$STARTED" app 2>&1 || true)"
  if grep -q "Started InterviewerApplication" <<<"$logs"; then
    log "Bot is up: $(grep -m1 "Started InterviewerApplication" <<<"$logs" | sed 's/.*Started/Started/')"
    docker image prune -f --filter "until=168h" >/dev/null 2>&1 || true
    log "Deployed ${SHA:0:7}."
    exit 0
  fi
  if grep -qE "APPLICATION FAILED TO START|Migration .* failed|FlywayException" <<<"$logs"; then
    log "The app failed to start."
    break
  fi
  sleep 5
done

log "Last app log lines:"
docker compose logs --no-color --since "$STARTED" --tail 60 app || true
rollback
exit 1
