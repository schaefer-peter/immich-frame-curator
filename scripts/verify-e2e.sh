#!/usr/bin/env bash
# End-to-end verification of the sidecar Quarkus jar against a temporary staging
# fixture manifest v1 + staged JPEG using only the dry-run and manual-export
# adapters. This performs NO live Immich or Aura calls and does not validate the
# unofficial Aura API; the completed manual spike results are recorded in
# docs/spikes/aura-spike-results.md.
#
# Usage:
#   scripts/verify-e2e.sh              # builds :aura-sync-sidecar:quarkusBuild first
#   SKIP_BUILD=1 scripts/verify-e2e.sh # reuse existing build/quarkus-app jar
#   KEEP_TMP=1 scripts/verify-e2e.sh   # keep the temporary fixture/state/export dirs
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
SIDECAR_JAR="${SIDECAR_JAR:-$REPO_ROOT/aura-sync-sidecar/build/quarkus-app/quarkus-run.jar}"

# 64x48 RGB JPEG used as a synthetic staged Immich original.
FIXTURE_JPEG_B64="/9j/4AAQSkZJRgABAgAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAAwAEADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDxCK19quRWvtV6K19quRWvtWkGZ0MSUYrX2q7Fa+1XorX2q5Fa+1dkGezQxJRitfarkVr7VeitfarsVr7V2QZ7NDElGK19quRWvtV6K19quRWvtXZBns0MScHFa+1XYrX2q7Fa+1XYrX2r5mDPxOhiSjFa+1XIrX2q9Fa+1XIrX2rsgz2aGJKMVr7Vditfar0Vr7VcitfauyDPZoYkoxWvtVyO2AGTwB3q9HbADJ4A71BNmY7EGIx+tc2ZZtSy6jzz1k9l3/4HdnuYSs5s5eK19quRWvtV6K19quRWvtXnQZ+IUMSUYrX2q7Fa+1XorX2q5Fa+1dkGezQxJRitfarkdsAMngDvV6O2AGTwB3qCbMx2IMRj9a5syzall1HnnrJ7Lv8A8Duz3MJWc2UZszHYgxGP1p8Vr7VeitfarkVr7V+b4jGVsXWdas7t/h5LyPp8NiFFWR//2Q=="

TMP_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/sidecar-e2e.XXXXXX")"
cleanup() {
  if [[ "${KEEP_TMP:-0}" == "1" ]]; then
    printf 'Kept temporary verification directory: %s\n' "$TMP_ROOT"
  else
    rm -rf "$TMP_ROOT"
  fi
}
trap cleanup EXIT

LAST_RC=0
LAST_LOG=""
FAILURES=0
CHECKS=0

fail() {
  FAILURES=$((FAILURES + 1))
  printf 'FAIL: %s\n' "$*" >&2
}

pass() {
  CHECKS=$((CHECKS + 1))
  printf 'PASS: %s\n' "$*"
}

assert_rc() {
  local expected="$1" label="$2"
  if [[ "$LAST_RC" -ne "$expected" ]]; then
    fail "$label: expected exit code $expected, got $LAST_RC; log: $(cat "$LAST_LOG" 2>/dev/null || true)"
  else
    pass "$label exit code $expected"
  fi
}

assert_file() {
  local path="$1" label="$2"
  if [[ ! -s "$path" ]]; then
    fail "$label: expected non-empty file $path"
  else
    pass "$label"
  fi
}

assert_log_contains() {
  local needle="$1" label="$2"
  if ! grep -Fq -- "$needle" "$LAST_LOG" 2>/dev/null; then
    fail "$label: log missing '$needle'; log: $(cat "$LAST_LOG" 2>/dev/null || true)"
  else
    pass "$label"
  fi
}

assert_json_status_success() {
  local path="$1" label="$2"
  if ! grep -Eq '"status"[[:space:]]*:[[:space:]]*"success"' "$path" 2>/dev/null; then
    fail "$label: expected status success in $path"
  else
    pass "$label"
  fi
}

assert_json_contains() {
  local path="$1" pattern="$2" label="$3"
  if ! grep -Eq -- "$pattern" "$path" 2>/dev/null; then
    fail "$label: expected pattern '$pattern' in $path"
  else
    pass "$label"
  fi
}

assert_mode_644() {
  local path="$1" label="$2"
  if ! command -v stat >/dev/null 2>&1; then
    pass "$label (stat unavailable; permission check skipped)"
    return
  fi
  local mode
  mode="$(stat -c '%a' "$path" 2>/dev/null || echo unknown)"
  if [[ "$mode" != "644" ]]; then
    fail "$label: expected mode 644, got $mode for $path"
  else
    pass "$label"
  fi
}

create_fixture() {
  local base="$1" batch_id="$2"
  local staging="$base/staging"
  local staged_file="batches/$batch_id/asset-e2e.jpg"
  mkdir -p "$staging/batches/$batch_id" "$base/state" "$base/export"
  printf '%s' "$FIXTURE_JPEG_B64" | base64 -d >"$staging/$staged_file"
  local sha256
  sha256="$(sha256sum "$staging/$staged_file" | awk '{print $1}')"
  cat >"$staging/manifest.json" <<EOF
{
  "schemaVersion" : 1,
  "batchId" : "$batch_id",
  "generatedAt" : "2027-01-01T12:00:00Z",
  "sinkId" : "aura",
  "dryRun" : false,
  "window" : {
    "referenceDate" : "2027-01-01",
    "daysBefore" : 14,
    "daysAfter" : 14
  },
  "cleanupPolicy" : "replace-tracked",
  "items" : [ {
    "assetId" : "asset-e2e",
    "fileName" : "e2e.jpg",
    "stagedFile" : "$staged_file",
    "sha256" : "$sha256",
    "capturedAt" : "2025-07-04T12:00:00Z",
    "captureDate" : "2025-07-04",
    "width" : 64,
    "height" : 48
  } ]
}
EOF
}

run_sidecar() {
  local log_file="$1" adapter="$2" staging="$3" state="$4" export="$5"
  LAST_LOG="$log_file"
  set +e
  env \
    SIDECAR_STAGING_DIR="$staging" \
    SIDECAR_STATE_DIR="$state" \
    SIDECAR_EXPORT_DIR="$export" \
    SIDECAR_ADAPTER="$adapter" \
    SIDECAR_UPLOAD_DELAY_BETWEEN_ASSETS_MS=0 \
    AURA_USER_ID="" \
    AURA_AUTH_TOKEN="" \
    AURA_FRAME_ID="" \
    AURA_FRAME_ALLOWLIST="" \
    AURA_LOGIN_ENABLED=false \
    java -jar "$SIDECAR_JAR" >"$log_file" 2>&1
  LAST_RC=$?
  set -e
}

printf 'Sidecar end-to-end verification (fixture only; no live Immich/Aura)\n'

if [[ "${SKIP_BUILD:-0}" != "1" ]]; then
  printf 'Building :aura-sync-sidecar:quarkusBuild...\n'
  (cd "$REPO_ROOT" && ./gradlew :aura-sync-sidecar:quarkusBuild --no-daemon)
fi
if [[ ! -f "$SIDECAR_JAR" ]]; then
  printf 'ERROR: sidecar jar not found at %s\n' "$SIDECAR_JAR" >&2
  exit 1
fi

# 1. dry-run adapter: exit 0, writes marked per-batch result, no state/export;
# a subsequent real adapter run on the same batch still proceeds.
DRY_BASE="$TMP_ROOT/dry-run"
create_fixture "$DRY_BASE" "e2e-dry-run-batch"
run_sidecar "$TMP_ROOT/dry-run.log" "dry-run" "$DRY_BASE/staging" "$DRY_BASE/state" "$DRY_BASE/export"
assert_rc 0 "dry-run"
DRY_RESULT="$DRY_BASE/state/results/e2e-dry-run-batch.json"
assert_file "$DRY_RESULT" "dry-run wrote per-batch result"
assert_json_status_success "$DRY_RESULT" "dry-run result status success"
assert_json_contains "$DRY_RESULT" '"dryRun"[[:space:]]*:[[:space:]]*true' "dry-run result is marked dryRun"
assert_json_contains "$DRY_RESULT" '"cleanupStatus"[[:space:]]*:[[:space:]]*"skipped"' "dry-run cleanup is skipped"
if [[ -e "$DRY_BASE/state/sidecar/state.json" ]]; then
  fail "dry-run must not mutate sidecar state"
else
  pass "dry-run wrote no sidecar state"
fi
if [[ -e "$DRY_BASE/state/sidecar-state.json" || -e "$DRY_BASE/state/aura-token.json" ]]; then
  fail "sidecar state must live under /state/sidecar, not the /state root"
else
  pass "dry-run wrote no sidecar state or token cache at /state root"
fi
if [[ -d "$DRY_BASE/export" ]] && find "$DRY_BASE/export" -type f | grep -q .; then
  fail "dry-run adapter must not write export files"
else
  pass "dry-run adapter wrote no export files"
fi
run_sidecar "$TMP_ROOT/dry-run-then-real.log" "manual-export" "$DRY_BASE/staging" "$DRY_BASE/state" "$DRY_BASE/export"
assert_rc 0 "real adapter after dry-run"
if find "$DRY_BASE/export" -type f -name '*.jpg' | grep -q .; then
  pass "real adapter after dry-run still exported the same batch"
else
  fail "real adapter after dry-run did not process the batch"
fi
assert_json_contains "$DRY_RESULT" '"dryRun"[[:space:]]*:[[:space:]]*false' "real run replaced dry-run result"
assert_file "$DRY_BASE/state/sidecar/state.json" "real adapter after dry-run wrote sidecar state"

# 2. manual-export adapter: exit 0, prepares JPEG and export result, records success.
MANUAL_BASE="$TMP_ROOT/manual-export"
create_fixture "$MANUAL_BASE" "e2e-manual-export-batch"
run_sidecar "$TMP_ROOT/manual-export.log" "manual-export" "$MANUAL_BASE/staging" "$MANUAL_BASE/state" "$MANUAL_BASE/export"
assert_rc 0 "manual-export"
assert_file "$MANUAL_BASE/state/results/e2e-manual-export-batch.json" "manual-export wrote per-batch result"
assert_json_status_success "$MANUAL_BASE/state/results/e2e-manual-export-batch.json" "manual-export result status success"
assert_file "$MANUAL_BASE/state/sidecar/state.json" "manual-export wrote sidecar state"
EXPORT_BATCH_DIR="$MANUAL_BASE/export/e2e-manual-export-batch"
assert_file "$EXPORT_BATCH_DIR/result.json" "manual-export wrote export result"
assert_mode_644 "$EXPORT_BATCH_DIR/result.json" "manual-export result is operator readable"
assert_mode_644 "$MANUAL_BASE/state/results/e2e-manual-export-batch.json" "sidecar batch result is operator readable"
if grep -Fq 'e2e-manual-export-batch' "$EXPORT_BATCH_DIR/result.json"; then
  pass "manual-export result records batch id"
else
  fail "manual-export result missing batch id"
fi
EXPORTED_JPEG="$(find "$EXPORT_BATCH_DIR" -maxdepth 1 -type f -name '*.jpg' | head -n 1)"
if [[ -n "$EXPORTED_JPEG" && -s "$EXPORTED_JPEG" ]]; then
  pass "manual-export wrote prepared JPEG $(basename "$EXPORTED_JPEG")"
  assert_mode_644 "$EXPORTED_JPEG" "manual-export JPEG is operator readable"
  JPEG_MAGIC="$(od -An -tx1 -N2 "$EXPORTED_JPEG" | tr -d ' \n')"
  if [[ "$JPEG_MAGIC" == "ffd8" ]]; then
    pass "manual-export JPEG starts with JPEG SOI marker"
  else
    fail "manual-export JPEG magic mismatch: $JPEG_MAGIC"
  fi
else
  fail "manual-export did not write a JPEG under $EXPORT_BATCH_DIR"
fi

# 3. Adapter selection is explicit and failures never silently fall back.
NO_ADAPTER_BASE="$TMP_ROOT/no-adapter"
create_fixture "$NO_ADAPTER_BASE" "e2e-no-adapter-batch"
run_sidecar "$TMP_ROOT/no-adapter.log" "" "$NO_ADAPTER_BASE/staging" "$NO_ADAPTER_BASE/state" "$NO_ADAPTER_BASE/export"
assert_rc 1 "missing adapter"
assert_log_contains "must be configured explicitly" "missing adapter error mentions explicit selection"

BOGUS_BASE="$TMP_ROOT/bogus"
create_fixture "$BOGUS_BASE" "e2e-bogus-batch"
run_sidecar "$TMP_ROOT/bogus.log" "bogus" "$BOGUS_BASE/staging" "$BOGUS_BASE/state" "$BOGUS_BASE/export"
assert_rc 1 "unknown adapter"
assert_log_contains "Unsupported upload adapter" "unknown adapter error names unsupported adapter"

AURA_BASE="$TMP_ROOT/aura-no-creds"
create_fixture "$AURA_BASE" "e2e-aura-batch"
run_sidecar "$TMP_ROOT/aura-no-creds.log" "aura-api" "$AURA_BASE/staging" "$AURA_BASE/state" "$AURA_BASE/export"
assert_rc 1 "aura-api without credentials"
assert_log_contains "AURA_FRAME_ID" "aura-api failure names missing AURA_FRAME_ID"
assert_log_contains "no fallback" "aura-api failure states no fallback"
if [[ -f "$AURA_BASE/state/results/e2e-aura-batch.json" ]]; then
  fail "failed aura-api config must not write a batch result"
else
  pass "failed aura-api config wrote no batch result"
fi
if [[ -d "$AURA_BASE/export" ]] && find "$AURA_BASE/export" -type f | grep -q .; then
  fail "aura-api failure must not silently export via manual-export"
else
  pass "aura-api failure wrote no manual-export files"
fi

# 4. Discarded batch with missing staged file short-circuits to exit 0 before validation.
DISCARD_BASE="$TMP_ROOT/discarded-corrupt"
create_fixture "$DISCARD_BASE" "e2e-discarded-batch"
mkdir -p "$DISCARD_BASE/state/results"
cat >"$DISCARD_BASE/state/results/e2e-discarded-batch.json" <<'EOF'
{
  "schemaVersion" : 1,
  "batchId" : "e2e-discarded-batch",
  "status" : "discarded",
  "startedAt" : "2027-01-01T12:00:00Z",
  "finishedAt" : "2027-01-01T12:05:00Z",
  "items" : []
}
EOF
rm "$DISCARD_BASE/staging/batches/e2e-discarded-batch/asset-e2e.jpg"
run_sidecar "$TMP_ROOT/discarded-corrupt.log" "manual-export" "$DISCARD_BASE/staging" "$DISCARD_BASE/state" "$DISCARD_BASE/export"
assert_rc 0 "discarded batch with missing staged file"
assert_log_contains "Skipped: true" "discarded batch reports skipped"
if [[ -d "$DISCARD_BASE/export" ]] && find "$DISCARD_BASE/export" -type f | grep -q .; then
  fail "discarded batch must not export files"
else
  pass "discarded batch wrote no export files"
fi

printf '\nE2E verification checks passed: %d (failures: %d)\n' "$CHECKS" "$FAILURES"
printf 'Note: live Immich and Aura are not exercised here; see docs/spikes/aura-spike-results.md.\n'
if [[ "$FAILURES" -ne 0 ]]; then
  exit 1
fi
