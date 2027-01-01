#!/usr/bin/env bash
# Automated tests for scripts/run-curation.sh using fake curator/sidecar commands
# and temporary staging directories. No Docker, Immich, or Aura access is used.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
WRAPPER="$SCRIPT_DIR/run-curation.sh"
COMPOSE_FILE="$REPO_ROOT/docker-compose.yml"

TEST_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/run-curation-test.XXXXXX")"
trap 'rm -rf "$TEST_ROOT"' EXIT

FAKE_BIN="$TEST_ROOT/fake-bin"
mkdir -p "$FAKE_BIN"

cat >"$FAKE_BIN/sidecar" <<'EOF'
#!/usr/bin/env bash
set -u
mkdir -p "$FAKE_TMP"
count_file="$FAKE_TMP/sidecar-count"
count=0
if [[ -f "$count_file" ]]; then
  count="$(cat "$count_file")"
fi
count=$((count + 1))
printf '%s\n' "$count" >"$count_file"
printf 'sidecar %s\n' "$count" >>"$FAKE_TMP/calls.log"
if [[ "$count" -eq 1 ]]; then
  exit "${FAKE_SIDECAR_EXIT_1:-0}"
fi
exit "${FAKE_SIDECAR_EXIT_2:-0}"
EOF

cat >"$FAKE_BIN/curator" <<'EOF'
#!/usr/bin/env bash
set -u
mkdir -p "$FAKE_TMP"
if [[ "$#" -gt 0 ]]; then
  printf 'curator %s\n' "$*" >>"$FAKE_TMP/calls.log"
else
  printf 'curator\n' >>"$FAKE_TMP/calls.log"
fi
if [[ -n "${FAKE_CURATOR_BATCH_ID:-}" ]]; then
  mkdir -p "$FAKE_STAGING_DIR"
  printf '{\n  "schemaVersion" : 1,\n  "batchId" : "%s"\n}\n' "$FAKE_CURATOR_BATCH_ID" \
    >"$FAKE_STAGING_DIR/manifest.json"
fi
exit "${FAKE_CURATOR_EXIT:-0}"
EOF

chmod +x "$FAKE_BIN/sidecar" "$FAKE_BIN/curator"

PASS=0
FAIL=0
CURRENT_TEST=""
CASE_FAILED=0
CASE_DIR=""
CASE_LOG=""
WRAPPER_RC=0

fail() {
  CASE_FAILED=1
  printf '  FAIL: %s\n' "$*" >&2
}

init_case() {
  local name="$1"
  CURRENT_TEST="$name"
  CASE_FAILED=0
  CASE_DIR="$TEST_ROOT/$name"
  rm -rf "$CASE_DIR"
  mkdir -p "$CASE_DIR/staging" "$CASE_DIR/state" "$CASE_DIR/export" "$CASE_DIR/tmp"
  export FAKE_TMP="$CASE_DIR/tmp"
  export FAKE_STAGING_DIR="$CASE_DIR/staging"
  export STAGING_DIR="$CASE_DIR/staging"
  export STAGING_HOST_DIR="$CASE_DIR/staging"
  export STATE_HOST_DIR="$CASE_DIR/state"
  export EXPORT_HOST_DIR="$CASE_DIR/export"
  export COMPOSE_FILE="$COMPOSE_FILE"
  export DOCKER_BIN="/nonexistent/docker"
  export SIDECAR_COMMAND="$FAKE_BIN/sidecar"
  export CURATOR_COMMAND="$FAKE_BIN/curator"
  unset FAKE_CURATOR_EXIT FAKE_CURATOR_BATCH_ID FAKE_SIDECAR_EXIT_1 FAKE_SIDECAR_EXIT_2
  CASE_LOG="$CASE_DIR/wrapper.log"
  WRAPPER_RC=0
}

seed_manifest() {
  local batch_id="$1"
  mkdir -p "$FAKE_STAGING_DIR"
  printf '{\n  "schemaVersion" : 1,\n  "batchId" : "%s"\n}\n' "$batch_id" \
    >"$FAKE_STAGING_DIR/manifest.json"
}

run_wrapper() {
  local had_errexit=0
  case "$-" in
    *e*) had_errexit=1 ;;
  esac
  set +e
  "$WRAPPER" "$@" >"$CASE_LOG" 2>&1
  WRAPPER_RC=$?
  if [[ "$had_errexit" -eq 1 ]]; then
    set -e
  fi
}

assert_rc() {
  local expected="$1"
  if [[ "$WRAPPER_RC" -ne "$expected" ]]; then
    fail "wrapper exit code expected $expected, got $WRAPPER_RC; log: $(cat "$CASE_LOG")"
  fi
}

assert_log_contains() {
  local needle="$1"
  if ! grep -Fq -- "$needle" "$CASE_LOG"; then
    fail "wrapper log missing '$needle'; log: $(cat "$CASE_LOG")"
  fi
}

assert_calls() {
  local expected="$1"
  local actual=""
  if [[ -f "$FAKE_TMP/calls.log" ]]; then
    actual="$(cat "$FAKE_TMP/calls.log")"
  fi
  if [[ "$actual" != "$expected" ]]; then
    fail "call log mismatch; expected [$expected], actual [$actual]"
  fi
}

assert_calls_not_contains() {
  local needle="$1"
  if [[ -f "$FAKE_TMP/calls.log" ]] && grep -Fq -- "$needle" "$FAKE_TMP/calls.log"; then
    fail "call log must not contain '$needle'; log: $(cat "$FAKE_TMP/calls.log")"
  fi
}

run_test() {
  local name="$1"
  shift
  init_case "$name"
  set +e
  "$@"
  local rc=$?
  set -e
  if [[ "$rc" -ne 0 ]]; then
    fail "test body returned $rc"
  fi
  if [[ "$CASE_FAILED" -eq 0 ]]; then
    PASS=$((PASS + 1))
    printf 'PASS: %s\n' "$name"
  else
    FAIL=$((FAIL + 1))
    printf 'FAIL: %s\n' "$name" >&2
  fi
}

test_missing_manifest_and_new_batch_runs_post_sidecar() {
  export FAKE_CURATOR_BATCH_ID="aura-new"
  export FAKE_CURATOR_EXIT=0
  run_wrapper
  assert_rc 0
  assert_calls $'curator\nsidecar 1'
  assert_log_contains "skipping pre-run sidecar retry"
  assert_log_contains "curator created new batch aura-new; running sidecar"
  assert_log_contains "post-run sidecar completed (exit 0)"
}

test_open_batch_retry_then_curator_exit_3_is_expected_skip() {
  seed_manifest "aura-open"
  export FAKE_SIDECAR_EXIT_1=0
  export FAKE_CURATOR_EXIT=3
  run_wrapper
  assert_rc 0
  assert_calls $'sidecar 1\ncurator'
  assert_log_contains "running sidecar to retry any open batch"
  assert_log_contains "exit 3 treated as expected skip"
}

test_partial_pre_sidecar_then_curator_exit_3_returns_partial() {
  seed_manifest "aura-open"
  export FAKE_SIDECAR_EXIT_1=2
  export FAKE_CURATOR_EXIT=3
  run_wrapper
  assert_rc 2
  assert_calls $'sidecar 1\ncurator'
  assert_log_contains "pre-run sidecar reported a partial batch (exit 2)"
  assert_log_contains "exit 3 treated as expected skip"
}

test_new_batch_runs_post_sidecar() {
  seed_manifest "aura-old"
  export FAKE_SIDECAR_EXIT_1=0
  export FAKE_CURATOR_BATCH_ID="aura-new"
  export FAKE_CURATOR_EXIT=0
  export FAKE_SIDECAR_EXIT_2=0
  run_wrapper
  assert_rc 0
  assert_calls $'sidecar 1\ncurator\nsidecar 2'
  assert_log_contains "curator created new batch aura-new; running sidecar"
}

test_same_day_skip_without_new_batch_skips_post_sidecar() {
  seed_manifest "aura-same"
  export FAKE_SIDECAR_EXIT_1=0
  export FAKE_CURATOR_EXIT=0
  run_wrapper
  assert_rc 0
  assert_calls $'sidecar 1\ncurator'
  assert_log_contains "manifest batchId unchanged (aura-same)"
  assert_log_contains "no new batch, skipping post-run sidecar"
}

test_missing_manifest_after_curator_skips_post_sidecar() {
  export FAKE_CURATOR_EXIT=0
  run_wrapper
  assert_rc 0
  assert_calls "curator"
  assert_log_contains "no manifest present after curator run"
}

test_post_sidecar_partial_returns_2() {
  export FAKE_CURATOR_BATCH_ID="aura-new"
  export FAKE_CURATOR_EXIT=0
  export FAKE_SIDECAR_EXIT_1=2
  run_wrapper
  assert_rc 2
  assert_calls $'curator\nsidecar 1'
  assert_log_contains "post-run sidecar reported a partial batch (exit 2)"
}

test_pre_sidecar_fatal_aborts_and_never_falls_back() {
  seed_manifest "aura-open"
  export FAKE_SIDECAR_EXIT_1=1
  export FAKE_CURATOR_EXIT=0
  run_wrapper
  assert_rc 1
  assert_calls "sidecar 1"
  assert_log_contains "pre-run sidecar failed fatally (exit 1); aborting before curation"
}

test_post_sidecar_fatal_returns_1() {
  export FAKE_CURATOR_BATCH_ID="aura-new"
  export FAKE_CURATOR_EXIT=0
  export FAKE_SIDECAR_EXIT_1=1
  run_wrapper
  assert_rc 1
  assert_calls $'curator\nsidecar 1'
  assert_log_contains "post-run sidecar failed fatally (exit 1)"
}

test_curator_error_returns_1_without_post_sidecar() {
  seed_manifest "aura-open"
  export FAKE_SIDECAR_EXIT_1=0
  export FAKE_CURATOR_EXIT=1
  run_wrapper
  assert_rc 1
  assert_calls $'sidecar 1\ncurator'
  assert_log_contains "curator failed (exit 1)"
}

test_unexpected_sidecar_exit_is_fatal() {
  seed_manifest "aura-open"
  export FAKE_SIDECAR_EXIT_1=7
  run_wrapper
  assert_rc 1
  assert_calls "sidecar 1"
  assert_log_contains "unexpected exit code 7"
}

test_curator_flags_are_forwarded() {
  seed_manifest "aura-open"
  export FAKE_SIDECAR_EXIT_1=0
  export FAKE_CURATOR_EXIT=3
  run_wrapper --discard-open-batch
  assert_rc 0
  assert_calls "curator --discard-open-batch"
  assert_log_contains "skipping pre-run sidecar retry"
}

test_discard_open_batch_skips_failing_pre_sidecar_and_reaches_curator() {
  seed_manifest "aura-open"
  export FAKE_SIDECAR_EXIT_1=1
  export FAKE_CURATOR_EXIT=0
  run_wrapper --discard-open-batch
  assert_rc 0
  assert_calls "curator --discard-open-batch"
  assert_log_contains "discard-open-batch"
  assert_log_contains "skipping pre-run sidecar retry"
  assert_log_contains "curator completed (exit 0)"
  assert_calls_not_contains "sidecar"
}

test_discard_open_batch_still_fails_when_curator_fails() {
  seed_manifest "aura-open"
  export FAKE_SIDECAR_EXIT_1=1
  export FAKE_CURATOR_EXIT=1
  run_wrapper --discard-open-batch
  assert_rc 1
  assert_calls "curator --discard-open-batch"
  assert_log_contains "curator failed (exit 1)"
}

test_wrapper_honors_custom_dotenv_host_dirs() {
  local project="$CASE_DIR/project"
  mkdir -p "$project/custom-staging" "$project/custom-state" "$project/custom-export"
  cp "$COMPOSE_FILE" "$project/docker-compose.yml"
  cat >"$project/.env" <<'EOF'
STAGING_HOST_DIR=./custom-staging
STATE_HOST_DIR=./custom-state
EXPORT_HOST_DIR=./custom-export
EOF
  unset STAGING_DIR STAGING_HOST_DIR STATE_HOST_DIR EXPORT_HOST_DIR
  export COMPOSE_FILE="$project/docker-compose.yml"
  export FAKE_STAGING_DIR="$project/custom-staging"
  seed_manifest "aura-custom-open"
  export FAKE_SIDECAR_EXIT_1=0
  export FAKE_CURATOR_BATCH_ID="aura-custom-new"
  export FAKE_CURATOR_EXIT=0
  export FAKE_SIDECAR_EXIT_2=0
  run_wrapper
  assert_rc 0
  assert_calls $'sidecar 1\ncurator\nsidecar 2'
  assert_log_contains "manifest found at $project/custom-staging/manifest.json"
  assert_log_contains "curator created new batch aura-custom-new; running sidecar"
}

test_wrapper_does_not_export_default_host_dirs_to_compose() {
  local project="$CASE_DIR/project"
  mkdir -p "$project/custom-staging"
  cp "$COMPOSE_FILE" "$project/docker-compose.yml"
  cat >"$project/.env" <<'EOF'
STAGING_HOST_DIR=./custom-staging
STATE_HOST_DIR=./custom-state
EXPORT_HOST_DIR=./custom-export
EOF
  unset STAGING_DIR STAGING_HOST_DIR STATE_HOST_DIR EXPORT_HOST_DIR SIDECAR_COMMAND CURATOR_COMMAND
  export COMPOSE_FILE="$project/docker-compose.yml"
  local fake_docker="$CASE_DIR/fake-docker"
  cat >"$fake_docker" <<'EOF'
#!/usr/bin/env bash
set -u
{
  printf 'STAGING_HOST_DIR=%s\n' "${STAGING_HOST_DIR-<unset>}"
  printf 'STATE_HOST_DIR=%s\n' "${STATE_HOST_DIR-<unset>}"
  printf 'EXPORT_HOST_DIR=%s\n' "${EXPORT_HOST_DIR-<unset>}"
} >>"$FAKE_TMP/docker-env.log"
exit 0
EOF
  chmod +x "$fake_docker"
  export DOCKER_BIN="$fake_docker"
  run_wrapper
  assert_rc 0
  if ! grep -Fqx 'STAGING_HOST_DIR=<unset>' "$FAKE_TMP/docker-env.log"; then
    fail "wrapper exported default STAGING_HOST_DIR over compose .env"
  fi
  if ! grep -Fqx 'STATE_HOST_DIR=<unset>' "$FAKE_TMP/docker-env.log"; then
    fail "wrapper exported default STATE_HOST_DIR over compose .env"
  fi
  if ! grep -Fqx 'EXPORT_HOST_DIR=<unset>' "$FAKE_TMP/docker-env.log"; then
    fail "wrapper exported default EXPORT_HOST_DIR over compose .env"
  fi
}

test_compose_requires_explicit_adapter_and_sidecar_read_only_staging() {
  if ! grep -Fq 'SIDECAR_ADAPTER: "${SIDECAR_ADAPTER:?' "$COMPOSE_FILE"; then
    fail "compose must require SIDECAR_ADAPTER explicitly with \${VAR:?...}"
  fi
  if grep -Eq 'SIDECAR_ADAPTER:[[:space:]]*"?\$\{SIDECAR_ADAPTER:-' "$COMPOSE_FILE"; then
    fail "compose must not default SIDECAR_ADAPTER to an implicit adapter"
  fi
  if ! grep -Fq '}:/staging:ro"' "$COMPOSE_FILE"; then
    fail "compose must mount staging read-only in the sidecar"
  fi
  if ! grep -Fq '}:/staging"' "$COMPOSE_FILE"; then
    fail "compose must mount staging read-write for the curator"
  fi
  if ! grep -Fq 'CURATOR_SIDECAR_RESULTS_DIR: /state/results' "$COMPOSE_FILE"; then
    fail "compose must share /state/results with the curator"
  fi
  if grep -Fq 'SIDECAR_ADAPTER' "$WRAPPER"; then
    fail "wrapper must not select or fall back upload adapters"
  fi
}

config_parity_errors() {
  local root="$1"
  python3 - "$root" <<'PY'
import re
import sys
from pathlib import Path

root = Path(sys.argv[1])
errors = []

properties = {}
for rel in (
    "curator/src/main/resources/application.properties",
    "aura-sync-sidecar/src/main/resources/application.properties",
):
    path = root / rel
    for line in path.read_text().splitlines():
        match = re.match(r"^[A-Za-z0-9_.-]+=\$\{([A-Z0-9_]+):(.*)\}$", line.strip())
        if match:
            var, default = match.group(1), match.group(2)
            value = default if default else "unset"
            if var in properties and properties[var] != value:
                errors.append(
                    f"conflicting defaults for {var} across application.properties files "
                    f"({properties[var]} vs {value})"
                )
            else:
                properties[var] = value

readme_text = (root / "README.md").read_text()
readme = {}
for line in readme_text.splitlines():
    match = re.match(r"^\|\s*`([A-Z][A-Z0-9_]*)`\s*\|\s*`?([^`|]+?)`?\s*\|", line)
    if match:
        readme[match.group(1)] = match.group(2).strip()

compose_text = (root / "docker-compose.yml").read_text()
compose_vars = set()
compose_defaults = {}
required_vars = set()
for line in compose_text.splitlines():
    if line.strip().startswith("#"):
        continue
    for match in re.finditer(r"\$\{([A-Z0-9_]+)", line):
        compose_vars.add(match.group(1))
    match = re.match(r'^\s*([A-Z0-9_]+):\s*"\$\{\1:-([^}]*)\}"', line)
    if match:
        compose_defaults[match.group(1)] = match.group(2)
    match = re.match(r'^\s*([A-Z0-9_]+):\s*"\$\{\1:\?', line)
    if match:
        required_vars.add(match.group(1))
if "CURATOR_EXCLUDED_EXTENSIONS" not in compose_defaults:
    errors.append("could not read CURATOR_EXCLUDED_EXTENSIONS default from docker-compose.yml")

env_path = root / ".env.example"
if not env_path.is_file():
    errors.append(".env.example is missing")
else:
    env_vars = set()
    env_uncommented = set()
    for line in env_path.read_text().splitlines():
        match = re.match(r"^(#?)\s*([A-Z0-9_]+)=", line)
        if match:
            env_vars.add(match.group(2))
            if match.group(1) == "":
                env_uncommented.add(match.group(2))
    if compose_vars != env_vars:
        errors.append(
            ".env.example variables differ from docker-compose.yml "
            f"(missing: {sorted(compose_vars - env_vars)}; extra: {sorted(env_vars - compose_vars)})"
        )
    for var in sorted(required_vars):
        if var not in env_uncommented:
            errors.append(f".env.example must define required variable {var} uncommented")

if ".env.example" not in readme_text:
    errors.append("README must reference .env.example instead of duplicating the env template")

for var, default in sorted(properties.items()):
    if var not in readme:
        errors.append(f"README configuration table is missing {var}")
    elif var == "AURA_TOKEN_CACHE_FILE":
        if readme[var] != "<state>/sidecar/aura-token.json":
            errors.append(
                f"README default for {var} ({readme[var]}) differs from expected derived default "
                "<state>/sidecar/aura-token.json"
            )
    elif readme[var] != default:
        errors.append(
            f"README default for {var} ({readme[var]}) differs from application.properties ({default})"
        )

for var, default in sorted(compose_defaults.items()):
    if not default:
        continue
    if var == "CURATOR_DRY_RUN":
        if default != "false":
            errors.append(
                f"docker-compose.yml CURATOR_DRY_RUN override expected false, got {default}"
            )
        continue
    if var not in properties:
        errors.append(f"docker-compose.yml default for {var} has no application.properties default to compare")
    elif properties[var] != default:
        errors.append(
            f"docker-compose.yml default for {var} ({default}) differs from "
            f"application.properties ({properties[var]})"
        )

extensions = properties.get("CURATOR_EXCLUDED_EXTENSIONS", "")
for extension in ("hif", "jp2", "psd", "svg", "3fr", "raw", "x3f"):
    if f",{extension}," not in f",{extensions},":
        errors.append(f"CURATOR_EXCLUDED_EXTENSIONS default is missing {extension}")

for error in errors:
    print(error)
PY
}

test_config_defaults_parity() {
  local errors
  if ! errors="$(config_parity_errors "$REPO_ROOT")"; then
    fail "config parity checker did not run successfully"
    return
  fi
  if [[ -n "$errors" ]]; then
    while IFS= read -r line; do fail "$line"; done <<< "$errors"
  fi
}

test_config_defaults_parity_detects_drift() {
  local fixture="$TEST_ROOT/config-parity-drift"
  local errors
  mkdir -p "$fixture/curator/src/main/resources" "$fixture/aura-sync-sidecar/src/main/resources"
  cp "$REPO_ROOT/docker-compose.yml" "$fixture/docker-compose.yml"
  cp "$REPO_ROOT/README.md" "$fixture/README.md"
  cp "$REPO_ROOT/.env.example" "$fixture/.env.example"
  cp "$REPO_ROOT/curator/src/main/resources/application.properties" \
    "$fixture/curator/src/main/resources/application.properties"
  cp "$REPO_ROOT/aura-sync-sidecar/src/main/resources/application.properties" \
    "$fixture/aura-sync-sidecar/src/main/resources/application.properties"
  sed -i 's/CURATOR_BATCH_SIZE:30/CURATOR_BATCH_SIZE:40/' \
    "$fixture/curator/src/main/resources/application.properties"
  if ! errors="$(config_parity_errors "$fixture")"; then
    fail "config parity checker did not run successfully on drift fixture"
    return
  fi
  if [[ "$errors" != *"README default for CURATOR_BATCH_SIZE"* ]]; then
    fail "config parity checker did not report CURATOR_BATCH_SIZE drift: ${errors:-<no errors>}"
  fi
}

test_config_defaults_parity_reports_checker_failure() {
  local fixture="$TEST_ROOT/config-parity-missing"
  mkdir -p "$fixture"
  if config_parity_errors "$fixture" >/dev/null 2>&1; then
    fail "config parity checker should fail when input files are missing"
  fi
}

run_test config_defaults_parity test_config_defaults_parity
run_test config_defaults_parity_detects_drift test_config_defaults_parity_detects_drift
run_test config_defaults_parity_reports_checker_failure test_config_defaults_parity_reports_checker_failure

run_test missing_manifest_and_new_batch_runs_post_sidecar test_missing_manifest_and_new_batch_runs_post_sidecar
run_test open_batch_retry_then_curator_exit_3_is_expected_skip test_open_batch_retry_then_curator_exit_3_is_expected_skip
run_test partial_pre_sidecar_then_curator_exit_3_returns_partial test_partial_pre_sidecar_then_curator_exit_3_returns_partial
run_test new_batch_runs_post_sidecar test_new_batch_runs_post_sidecar
run_test same_day_skip_without_new_batch_skips_post_sidecar test_same_day_skip_without_new_batch_skips_post_sidecar
run_test missing_manifest_after_curator_skips_post_sidecar test_missing_manifest_after_curator_skips_post_sidecar
run_test post_sidecar_partial_returns_2 test_post_sidecar_partial_returns_2
run_test pre_sidecar_fatal_aborts_and_never_falls_back test_pre_sidecar_fatal_aborts_and_never_falls_back
run_test post_sidecar_fatal_returns_1 test_post_sidecar_fatal_returns_1
run_test curator_error_returns_1_without_post_sidecar test_curator_error_returns_1_without_post_sidecar
run_test unexpected_sidecar_exit_is_fatal test_unexpected_sidecar_exit_is_fatal
run_test curator_flags_are_forwarded test_curator_flags_are_forwarded
run_test discard_open_batch_skips_failing_pre_sidecar_and_reaches_curator test_discard_open_batch_skips_failing_pre_sidecar_and_reaches_curator
run_test discard_open_batch_still_fails_when_curator_fails test_discard_open_batch_still_fails_when_curator_fails
run_test compose_requires_explicit_adapter_and_sidecar_read_only_staging test_compose_requires_explicit_adapter_and_sidecar_read_only_staging
run_test wrapper_honors_custom_dotenv_host_dirs test_wrapper_honors_custom_dotenv_host_dirs
run_test wrapper_does_not_export_default_host_dirs_to_compose test_wrapper_does_not_export_default_host_dirs_to_compose

printf '\nWrapper tests: %d passed, %d failed\n' "$PASS" "$FAIL"
if [[ "$FAIL" -ne 0 ]]; then
  exit 1
fi
