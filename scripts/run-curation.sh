#!/usr/bin/env bash
# One-shot scheduled orchestration for the NAS:
#   1. If a staging manifest exists and --discard-open-batch was not passed, run the
#      sidecar first to retry any open batch. With --discard-open-batch the pre-run
#      sidecar is skipped so a persistently failing batch cannot block the curator
#      from discarding it.
#   2. Run the curator. Exit code 3 (open batch / expected skip) is not a failure.
#   3. Run the sidecar again only when the curator created a new batch (manifest batchId changed).
#
# All arguments are forwarded to the curator, e.g. `scripts/run-curation.sh --discard-open-batch`.
#
# Overall exit codes:
#   0  success or expected skip (curator exit 3)
#   1  fatal error (curator error, sidecar fatal/config/validation error, unexpected code)
#   2  sidecar reported a partial upload (an open batch remains for retry)
#
# Injectable settings (also useful for tests):
#   COMPOSE_FILE       compose file path (default: ../docker-compose.yml next to this script)
#   DOCKER_BIN         docker executable (default: docker)
#   SIDECAR_COMMAND    executable replacing `docker compose ... run sidecar`
#   CURATOR_COMMAND    executable replacing `docker compose ... run curator`
#   STAGING_HOST_DIR   host staging bind-mount dir (environment or compose .env; default ./data/staging)
#   STAGING_DIR        host staging dir read for manifest.json (default derived from effective STAGING_HOST_DIR)
#   .env values next to COMPOSE_FILE are honored for STAGING_HOST_DIR; the wrapper never exports
#   default STAGING/STATE/EXPORT host dirs that would override compose's .env
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COMPOSE_FILE="${COMPOSE_FILE:-$SCRIPT_DIR/../docker-compose.yml}"
DOCKER_BIN="${DOCKER_BIN:-docker}"

if [[ -f "$COMPOSE_FILE" ]]; then
  COMPOSE_DIR="$(cd "$(dirname "$COMPOSE_FILE")" && pwd)"
else
  COMPOSE_DIR="$(cd "$(dirname "$COMPOSE_FILE")" 2>/dev/null && pwd || pwd)"
fi

dotenv_value() {
  local file="$1" key="$2"
  if [[ ! -f "$file" ]]; then
    return 0
  fi
  local line
  line="$(grep -E "^[[:space:]]*(export[[:space:]]+)?${key}[[:space:]]*=" "$file" | tail -n 1 || true)"
  if [[ -z "$line" ]]; then
    return 0
  fi
  local value="${line#*=}"
  value="${value#"${value%%[![:space:]]*}"}"
  value="${value%"${value##*[![:space:]]}"}"
  if [[ "$value" =~ ^\".*\"$ ]]; then
    value="${value:1:${#value}-2}"
  elif [[ "$value" =~ ^\'.*\'$ ]]; then
    value="${value:1:${#value}-2}"
  else
    value="${value%%[[:space:]]#*}"
    value="${value%"${value##*[![:space:]]}"}"
  fi
  printf '%s\n' "$value"
}

resolve_host_path() {
  local raw="${1#./}"
  case "$raw" in
    /*) printf '%s\n' "$raw" ;;
    *) printf '%s/%s\n' "$COMPOSE_DIR" "$raw" ;;
  esac
}

if [[ -z "${STAGING_HOST_DIR:-}" ]]; then
  STAGING_HOST_DIR="$(dotenv_value "$COMPOSE_DIR/.env" STAGING_HOST_DIR || true)"
fi
STAGING_HOST_DIR="${STAGING_HOST_DIR:-./data/staging}"
STAGING_DIR="${STAGING_DIR:-$(resolve_host_path "$STAGING_HOST_DIR")}"
MANIFEST_FILE="$STAGING_DIR/manifest.json"

log() {
  printf '%s [run-curation] %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*" >&2
}

read_manifest_batch_id() {
  if [[ ! -f "$MANIFEST_FILE" ]]; then
    return 0
  fi
  sed -n 's/.*"batchId"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$MANIFEST_FILE" 2>/dev/null | head -n 1
}

run_sidecar() {
  if [[ -n "${SIDECAR_COMMAND:-}" ]]; then
    "$SIDECAR_COMMAND"
  else
    "$DOCKER_BIN" compose -f "$COMPOSE_FILE" run --rm --no-deps sidecar
  fi
}

run_curator() {
  if [[ -n "${CURATOR_COMMAND:-}" ]]; then
    "$CURATOR_COMMAND" "$@"
  else
    "$DOCKER_BIN" compose -f "$COMPOSE_FILE" run --rm --no-deps curator "$@"
  fi
}

overall_rc=0
record_rc() {
  local rc="$1"
  case "$rc" in
    0) ;;
    1) overall_rc=1 ;;
    2)
      if [[ "$overall_rc" -eq 0 ]]; then
        overall_rc=2
      fi
      ;;
    *) overall_rc=1 ;;
  esac
}

discard_open_batch=0
for arg in "$@"; do
  case "$arg" in
    --discard-open-batch)
      discard_open_batch=1
      ;;
  esac
done

if [[ "$discard_open_batch" -eq 1 ]]; then
  log "--discard-open-batch requested; skipping pre-run sidecar retry so the curator can handle the discard"
elif [[ -f "$MANIFEST_FILE" ]]; then
  log "manifest found at $MANIFEST_FILE; running sidecar to retry any open batch"
  sidecar_rc=0
  if run_sidecar; then
    sidecar_rc=0
  else
    sidecar_rc=$?
  fi
  case "$sidecar_rc" in
    0)
      log "pre-run sidecar completed (exit 0)"
      ;;
    2)
      log "pre-run sidecar reported a partial batch (exit 2); curation will remain blocked until retry or discard"
      record_rc 2
      ;;
    1)
      log "pre-run sidecar failed fatally (exit 1); aborting before curation"
      exit 1
      ;;
    *)
      log "pre-run sidecar failed with unexpected exit code $sidecar_rc; aborting before curation"
      exit 1
      ;;
  esac
else
  log "no staging manifest at $MANIFEST_FILE; skipping pre-run sidecar retry"
fi

before_batch_id=""
if [[ -f "$MANIFEST_FILE" ]]; then
  before_batch_id="$(read_manifest_batch_id || true)"
  if [[ -z "$before_batch_id" ]]; then
    log "warning: existing manifest at $MANIFEST_FILE has no readable batchId"
  fi
fi

log "running curator"
curator_rc=0
if run_curator "$@"; then
  curator_rc=0
else
  curator_rc=$?
fi
case "$curator_rc" in
  0)
    log "curator completed (exit 0)"
    ;;
  3)
    log "curator skipped because a batch is open (exit 3 treated as expected skip)"
    exit "$overall_rc"
    ;;
  1)
    log "curator failed (exit 1)"
    exit 1
    ;;
  *)
    log "curator failed with unexpected exit code $curator_rc"
    exit 1
    ;;
esac

if [[ ! -f "$MANIFEST_FILE" ]]; then
  log "no manifest present after curator run; skipping post-run sidecar"
  exit "$overall_rc"
fi

after_batch_id="$(read_manifest_batch_id || true)"
if [[ -z "$after_batch_id" ]]; then
  log "warning: manifest at $MANIFEST_FILE has no readable batchId after curator run; skipping post-run sidecar"
  exit "$overall_rc"
fi

if [[ "$after_batch_id" == "$before_batch_id" ]]; then
  log "manifest batchId unchanged ($after_batch_id); no new batch, skipping post-run sidecar"
  exit "$overall_rc"
fi

log "curator created new batch $after_batch_id; running sidecar"
post_rc=0
if run_sidecar; then
  post_rc=0
else
  post_rc=$?
fi
case "$post_rc" in
  0)
    log "post-run sidecar completed (exit 0)"
    ;;
  2)
    log "post-run sidecar reported a partial batch (exit 2)"
    record_rc 2
    ;;
  1)
    log "post-run sidecar failed fatally (exit 1)"
    record_rc 1
    ;;
  *)
    log "post-run sidecar failed with unexpected exit code $post_rc"
    record_rc 1
    ;;
esac

exit "$overall_rc"
