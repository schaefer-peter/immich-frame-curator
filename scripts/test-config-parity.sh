#!/usr/bin/env bash
# Tests for scripts/check-config-parity.py, including negative cases that prove
# drift in any covered configuration source is reported and checker failures are
# never silently treated as success.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
CHECKER="$SCRIPT_DIR/check-config-parity.py"

TEST_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/config-parity-test.XXXXXX")"
trap 'rm -rf "$TEST_ROOT"' EXIT

PASS=0
FAIL=0
CURRENT_TEST=""
CASE_FAILED=0
CHECKER_RC=0
CHECKER_OUTPUT=""

fail() {
  CASE_FAILED=1
  printf '  FAIL: %s\n' "$*" >&2
}

run_checker() {
  local root="$1"
  set +e
  CHECKER_OUTPUT="$(python3 "$CHECKER" --root "$root" 2>&1)"
  CHECKER_RC=$?
  set -e
}

make_fixture() {
  local name="$1"
  local fixture="$TEST_ROOT/$name"
  rm -rf "$fixture"
  mkdir -p "$fixture/curator/src/main" \
    "$fixture/aura-sync-sidecar/src/main" \
    "$fixture/curator/src/main/resources" \
    "$fixture/aura-sync-sidecar/src/main/resources" \
    "$fixture/scripts"
  cp -R "$REPO_ROOT/curator/src/main/java" "$fixture/curator/src/main/java"
  cp -R "$REPO_ROOT/aura-sync-sidecar/src/main/java" "$fixture/aura-sync-sidecar/src/main/java"
  cp "$REPO_ROOT/curator/src/main/resources/application.properties" \
    "$fixture/curator/src/main/resources/application.properties"
  cp "$REPO_ROOT/aura-sync-sidecar/src/main/resources/application.properties" \
    "$fixture/aura-sync-sidecar/src/main/resources/application.properties"
  cp "$REPO_ROOT/curator/Containerfile.jvm" "$fixture/curator/Containerfile.jvm"
  cp "$REPO_ROOT/aura-sync-sidecar/Containerfile.jvm" "$fixture/aura-sync-sidecar/Containerfile.jvm"
  cp "$REPO_ROOT/scripts/run-curation.sh" "$fixture/scripts/run-curation.sh"
  cp "$REPO_ROOT/docker-compose.yml" "$fixture/docker-compose.yml"
  cp "$REPO_ROOT/README.md" "$fixture/README.md"
  cp "$REPO_ROOT/.env.example" "$fixture/.env.example"
  printf '%s\n' "$fixture"
}

run_test() {
  local name="$1"
  shift
  CURRENT_TEST="$name"
  CASE_FAILED=0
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

test_repository_config_defaults_parity() {
  run_checker "$REPO_ROOT"
  if [[ "$CHECKER_RC" -ne 0 ]]; then
    fail "config parity checker failed on repository: $CHECKER_OUTPUT"
  fi
}

test_checker_failure_is_not_silently_treated_as_success() {
  local fixture="$TEST_ROOT/missing-files"
  rm -rf "$fixture"
  mkdir -p "$fixture"
  run_checker "$fixture"
  if [[ "$CHECKER_RC" -eq 0 ]]; then
    fail "config parity checker must fail when required input files are missing"
  fi
}

assert_checker_reports() {
  local needle="$1"
  if [[ "$CHECKER_RC" -eq 0 ]]; then
    fail "checker unexpectedly succeeded; expected drift report containing '$needle'"
  elif [[ "$CHECKER_OUTPUT" != *"$needle"* ]]; then
    fail "checker output missing '$needle'; output: $CHECKER_OUTPUT"
  fi
}

test_curator_java_default_drift_is_reported() {
  local fixture
  fixture="$(make_fixture curator-java-drift)"
  sed -i 's|@WithDefault("./staging")|@WithDefault("./stage")|' \
    "$fixture/curator/src/main/java/dev/schaefer/immich/curator/config/CuratorConfig.java"
  run_checker "$fixture"
  assert_checker_reports "Java @WithDefault for curator.staging-dir"
}

test_sidecar_java_default_drift_is_reported() {
  local fixture
  fixture="$(make_fixture sidecar-java-drift)"
  sed -i 's|@WithDefault("crop")|@WithDefault("fill")|' \
    "$fixture/aura-sync-sidecar/src/main/java/dev/schaefer/immich/sidecar/config/SidecarConfig.java"
  run_checker "$fixture"
  assert_checker_reports "Java @WithDefault for sidecar.presentation.landscape"
}

test_sidecar_run_settings_constant_drift_is_reported() {
  local fixture
  fixture="$(make_fixture sidecar-settings-drift)"
  sed -i 's/DEFAULT_MAX_ATTEMPTS = 3;/DEFAULT_MAX_ATTEMPTS = 4;/' \
    "$fixture/aura-sync-sidecar/src/main/java/dev/schaefer/immich/sidecar/application/SidecarRunSettings.java"
  run_checker "$fixture"
  assert_checker_reports "SidecarRunSettings DEFAULT_MAX_ATTEMPTS"
}

test_compose_host_path_default_drift_is_reported() {
  local fixture
  fixture="$(make_fixture compose-host-drift)"
  sed -i 's|STAGING_HOST_DIR:-./data/staging|STAGING_HOST_DIR:-./data/stage|g' \
    "$fixture/docker-compose.yml"
  run_checker "$fixture"
  assert_checker_reports "README default for STAGING_HOST_DIR"
}

test_compose_mount_dropping_host_path_default_is_reported() {
  local fixture
  fixture="$(make_fixture compose-host-mount-missing-default)"
  sed -i 's|"${STAGING_HOST_DIR:-./data/staging}:/staging:ro"|"${STAGING_HOST_DIR}:/staging:ro"|' \
    "$fixture/docker-compose.yml"
  run_checker "$fixture"
  assert_checker_reports 'docker-compose.yml reference ${STAGING_HOST_DIR} for STAGING_HOST_DIR must use explicit :- default'
}

test_compose_host_path_dash_form_drift_is_reported() {
  local fixture
  fixture="$(make_fixture compose-host-dash-form-drift)"
  python3 - "$fixture/docker-compose.yml" <<'PY'
from pathlib import Path
import sys

path = Path(sys.argv[1])
text = path.read_text()
old = '- "${STATE_HOST_DIR:-./data/state}:/state"'
new = '- "${STATE_HOST_DIR-./data/other}:/state"'
if old not in text:
    raise SystemExit("test fixture text not found in docker-compose.yml")
path.write_text(text.replace(old, new, 1))
PY
  run_checker "$fixture"
  assert_checker_reports 'docker-compose.yml reference ${STATE_HOST_DIR-./data/other} for STATE_HOST_DIR must use explicit :- default'
}

test_readme_host_path_default_drift_is_reported() {
  local fixture
  fixture="$(make_fixture readme-host-drift)"
  sed -i 's|defaults `./data/staging`, `./data/state`, `./data/export`|defaults `./data/staging`, `./data/state`, `./data/exports`|' \
    "$fixture/README.md"
  run_checker "$fixture"
  assert_checker_reports "README default for EXPORT_HOST_DIR"
}

test_readme_wrapper_host_path_prose_drift_is_reported() {
  local fixture
  fixture="$(make_fixture readme-wrapper-host-prose-drift)"
  sed -i 's|it defaults to `./data/staging` relative|it defaults to `./data/stage` relative|' \
    "$fixture/README.md"
  run_checker "$fixture"
  assert_checker_reports "README wrapper prose default for STAGING_HOST_DIR"
}

test_readme_excluded_extensions_prose_drift_is_reported() {
  local fixture
  fixture="$(make_fixture readme-excluded-extensions-prose-drift)"
  sed -i 's|`sr2`, `srf`, `x3f`)—are excluded|`sr2`, `srf`, `x3e`)—are excluded|' \
    "$fixture/README.md"
  run_checker "$fixture"
  assert_checker_reports "README CURATOR_EXCLUDED_EXTENSIONS prose list differs"
}

test_readme_max_attempts_prose_drift_is_reported() {
  local fixture
  fixture="$(make_fixture readme-max-attempts-prose-drift)"
  sed -i 's|with default max attempts `3`|with default max attempts `4`|' \
    "$fixture/README.md"
  run_checker "$fixture"
  assert_checker_reports "README max-attempts prose"
}

test_readme_staging_retention_prose_drift_is_reported() {
  local fixture
  fixture="$(make_fixture readme-staging-retention-prose-drift)"
  sed -i 's|last successful batch (`1`)|last successful batch (`2`)|' \
    "$fixture/README.md"
  run_checker "$fixture"
  assert_checker_reports "README CURATOR_STAGING_RETENTION prose default"
}

test_readme_token_cache_prose_drift_is_reported() {
  local fixture
  fixture="$(make_fixture readme-token-cache-prose-drift)"
  sed -i 's|defaults to `/state/sidecar/aura-token.json`|defaults to `/state/sidecar/token.json`|' \
    "$fixture/README.md"
  run_checker "$fixture"
  assert_checker_reports "README token cache prose default"
}

test_readme_duplicated_env_template_is_detected() {
  local fixture
  fixture="$(make_fixture readme-duplicate-env)"
  cat >>"$fixture/README.md" <<'EOF'

## Duplicate environment template

```dotenv
IMMICH_BASE_URL=http://immich.lan:2283
IMMICH_API_KEY=replace-with-read-only-immich-api-key
```
EOF
  run_checker "$fixture"
  assert_checker_reports "README appears to duplicate .env template"
}

test_readme_tilde_fenced_env_template_is_detected() {
  local fixture
  fixture="$(make_fixture readme-tilde-duplicate-env)"
  cat >>"$fixture/README.md" <<'EOF'

## Duplicate environment template

~~~dotenv
IMMICH_BASE_URL=http://immich.lan:2283
IMMICH_API_KEY=replace-with-read-only-immich-api-key
~~~
EOF
  run_checker "$fixture"
  assert_checker_reports "README appears to duplicate .env template"
}

test_readme_indented_env_template_is_detected() {
  local fixture
  fixture="$(make_fixture readme-indented-duplicate-env)"
  cat >>"$fixture/README.md" <<'EOF'

## Duplicate environment template

    IMMICH_BASE_URL=http://immich.lan:2283
    IMMICH_API_KEY=replace-with-read-only-immich-api-key
EOF
  run_checker "$fixture"
  assert_checker_reports "README appears to duplicate .env template"
}

test_documented_curator_dry_run_override_mismatch_is_reported() {
  local fixture
  fixture="$(make_fixture dry-run-override-drift)"
  python3 - "$fixture/README.md" <<'PY'
from pathlib import Path
import sys

path = Path(sys.argv[1])
text = path.read_text()
old = "live `CURATOR_DRY_RUN` default\n`false`"
new = "live `CURATOR_DRY_RUN` default\n`true`"
if old not in text:
    raise SystemExit("test fixture text not found in README")
path.write_text(text.replace(old, new, 1))
PY
  run_checker "$fixture"
  assert_checker_reports "README CURATOR_DRY_RUN Compose override"
}

test_compose_read_only_staging_drift_is_reported() {
  local fixture
  fixture="$(make_fixture compose-readonly-drift)"
  sed -i 's|}:/staging:ro"|}:/staging"|' "$fixture/docker-compose.yml"
  run_checker "$fixture"
  assert_checker_reports "docker-compose.yml must mount staging read-only in the sidecar"
}

test_compose_adapter_requirement_drift_is_reported() {
  local fixture
  fixture="$(make_fixture compose-adapter-drift)"
  sed -i 's|SIDECAR_ADAPTER: "${SIDECAR_ADAPTER:?Set SIDECAR_ADAPTER explicitly to aura-api, manual-export, or dry-run}"|SIDECAR_ADAPTER: "${SIDECAR_ADAPTER:-dry-run}"|' \
    "$fixture/docker-compose.yml"
  run_checker "$fixture"
  assert_checker_reports "SIDECAR_ADAPTER must be required explicitly"
}

test_wrapper_staging_host_fallback_drift_is_reported() {
  local fixture
  fixture="$(make_fixture wrapper-host-fallback-drift)"
  sed -i 's|STAGING_HOST_DIR:-./data/staging|STAGING_HOST_DIR:-./data/stage|' \
    "$fixture/scripts/run-curation.sh"
  run_checker "$fixture"
  assert_checker_reports "run-curation.sh default for STAGING_HOST_DIR"
}

test_token_cache_layout_drift_is_reported() {
  local fixture
  fixture="$(make_fixture token-cache-layout-drift)"
  sed -i 's|TOKEN_CACHE_FILE = "aura-token.json"|TOKEN_CACHE_FILE = "token.json"|' \
    "$fixture/aura-sync-sidecar/src/main/java/dev/schaefer/immich/sidecar/config/SidecarStateLayout.java"
  run_checker "$fixture"
  assert_checker_reports "README default for AURA_TOKEN_CACHE_FILE"
}

test_other_java_config_constant_drift_is_reported() {
  local fixture
  fixture="$(make_fixture other-java-constants-drift)"
  sed -i 's/DEFAULT_MAX_PER_DAY = 3;/DEFAULT_MAX_PER_DAY = 4;/' \
    "$fixture/curator/src/main/java/dev/schaefer/immich/curator/application/BatchBalancer.java"
  sed -i 's/"hif"/"hifx"/' \
    "$fixture/curator/src/main/java/dev/schaefer/immich/curator/application/SeasonalWindowFilter.java"
  run_checker "$fixture"
  assert_checker_reports "BatchBalancer DEFAULT_MAX_PER_DAY"
  if [[ "$CHECKER_OUTPUT" != *"SeasonalWindowFilter DEFAULT_EXCLUDED_EXTENSIONS"* ]]; then
    fail "checker output missing SeasonalWindowFilter constant drift; output: $CHECKER_OUTPUT"
  fi
}

test_compose_unquoted_or_missing_default_drift_is_reported() {
  local fixture
  fixture="$(make_fixture compose-unquoted-drift)"
  sed -i 's|CURATOR_BATCH_SIZE: "${CURATOR_BATCH_SIZE:-30}"|CURATOR_BATCH_SIZE: ${CURATOR_BATCH_SIZE:-40}|' \
    "$fixture/docker-compose.yml"
  run_checker "$fixture"
  assert_checker_reports "docker-compose.yml default for CURATOR_BATCH_SIZE"

  fixture="$(make_fixture compose-missing-default-drift)"
  sed -i 's|CURATOR_BATCH_SIZE: "${CURATOR_BATCH_SIZE:-30}"|CURATOR_BATCH_SIZE: "${CURATOR_BATCH_SIZE}"|' \
    "$fixture/docker-compose.yml"
  run_checker "$fixture"
  assert_checker_reports "must use explicit :- default or :? required interpolation"

  fixture="$(make_fixture compose-unsupported-interpolation-drift)"
  sed -i 's|CURATOR_BATCH_SIZE: "${CURATOR_BATCH_SIZE:-30}"|CURATOR_BATCH_SIZE: "${CURATOR_BATCH_SIZE-40}"|' \
    "$fixture/docker-compose.yml"
  run_checker "$fixture"
  assert_checker_reports "uses unsupported interpolation"
}

test_blank_compose_default_for_known_property_is_reported() {
  local fixture
  fixture="$(make_fixture compose-blank-default-drift)"
  sed -i 's|CURATOR_BATCH_SIZE: "${CURATOR_BATCH_SIZE:-30}"|CURATOR_BATCH_SIZE: "${CURATOR_BATCH_SIZE:-}"|' \
    "$fixture/docker-compose.yml"
  run_checker "$fixture"
  assert_checker_reports "docker-compose.yml default for CURATOR_BATCH_SIZE is blank/missing"
}

test_env_example_concrete_optional_default_is_reported() {
  local fixture
  fixture="$(make_fixture env-example-commented-default-drift)"
  sed -i 's|^# CURATOR_BATCH_SIZE=$|# CURATOR_BATCH_SIZE=40|' \
    "$fixture/.env.example"
  run_checker "$fixture"
  assert_checker_reports "optional variable CURATOR_BATCH_SIZE must stay empty/commented"

  fixture="$(make_fixture env-example-uncommented-default-drift)"
  sed -i 's|^# CURATOR_BATCH_SIZE=$|CURATOR_BATCH_SIZE=30|' \
    "$fixture/.env.example"
  run_checker "$fixture"
  assert_checker_reports "optional variable CURATOR_BATCH_SIZE must stay empty/commented"
}

test_fixed_compose_containerfile_and_readme_drift_is_reported() {
  local fixture
  fixture="$(make_fixture containerfile-env-drift)"
  sed -i 's|ENV CURATOR_STAGING_DIR=/staging|ENV CURATOR_STAGING_DIR=/other|' \
    "$fixture/curator/Containerfile.jvm"
  run_checker "$fixture"
  assert_checker_reports "docker-compose.yml fixed env for CURATOR_STAGING_DIR"

  fixture="$(make_fixture compose-fixed-env-drift)"
  sed -i 's|CURATOR_STATE_FILE: /state/curator/state.json|CURATOR_STATE_FILE: /state/other.json|' \
    "$fixture/docker-compose.yml"
  run_checker "$fixture"
  assert_checker_reports "README documented Compose override for CURATOR_STATE_FILE"

  fixture="$(make_fixture readme-compose-override-drift)"
  sed -i 's|`CURATOR_STAGING_DIR=/staging`|`CURATOR_STAGING_DIR=/other`|' \
    "$fixture/README.md"
  run_checker "$fixture"
  assert_checker_reports "README documented Compose override for CURATOR_STAGING_DIR"
}

test_readme_single_shell_env_example_is_not_flagged() {
  local fixture
  fixture="$(make_fixture readme-single-env-example)"
  cat >>"$fixture/README.md" <<'EOF'

```bash
SIDECAR_ADAPTER=manual-export docker compose run --rm sidecar
```
EOF
  run_checker "$fixture"
  if [[ "$CHECKER_RC" -ne 0 ]]; then
    fail "single shell env example should not be flagged as duplicated template: $CHECKER_OUTPUT"
  fi
}

test_config_parity_negative_cases_cover_each_source() {
  local fixture
  fixture="$(make_fixture application-property-drift)"
  sed -i 's/CURATOR_BATCH_SIZE:30/CURATOR_BATCH_SIZE:40/' \
    "$fixture/curator/src/main/resources/application.properties"
  run_checker "$fixture"
  assert_checker_reports "README default for CURATOR_BATCH_SIZE"

  fixture="$(make_fixture readme-table-drift)"
  sed -i 's/| `CURATOR_BATCH_SIZE` | `30` |/| `CURATOR_BATCH_SIZE` | `40` |/' \
    "$fixture/README.md"
  run_checker "$fixture"
  assert_checker_reports "README default for CURATOR_BATCH_SIZE"

  fixture="$(make_fixture compose-env-drift)"
  sed -i 's/CURATOR_BATCH_SIZE:-30/CURATOR_BATCH_SIZE:-40/' \
    "$fixture/docker-compose.yml"
  run_checker "$fixture"
  assert_checker_reports "docker-compose.yml default for CURATOR_BATCH_SIZE"

  fixture="$(make_fixture env-example-drift)"
  sed -i '/^# CURATOR_DRY_RUN=$/d' "$fixture/.env.example"
  run_checker "$fixture"
  assert_checker_reports ".env.example variables differ from docker-compose.yml"
}

run_test repository_config_defaults_parity test_repository_config_defaults_parity
run_test checker_failure_is_not_silently_treated_as_success test_checker_failure_is_not_silently_treated_as_success
run_test curator_java_default_drift_is_reported test_curator_java_default_drift_is_reported
run_test sidecar_java_default_drift_is_reported test_sidecar_java_default_drift_is_reported
run_test sidecar_run_settings_constant_drift_is_reported test_sidecar_run_settings_constant_drift_is_reported
run_test compose_host_path_default_drift_is_reported test_compose_host_path_default_drift_is_reported
run_test compose_mount_dropping_host_path_default_is_reported test_compose_mount_dropping_host_path_default_is_reported
run_test compose_host_path_dash_form_drift_is_reported test_compose_host_path_dash_form_drift_is_reported
run_test readme_host_path_default_drift_is_reported test_readme_host_path_default_drift_is_reported
run_test readme_wrapper_host_path_prose_drift_is_reported test_readme_wrapper_host_path_prose_drift_is_reported
run_test readme_excluded_extensions_prose_drift_is_reported test_readme_excluded_extensions_prose_drift_is_reported
run_test readme_max_attempts_prose_drift_is_reported test_readme_max_attempts_prose_drift_is_reported
run_test readme_staging_retention_prose_drift_is_reported test_readme_staging_retention_prose_drift_is_reported
run_test readme_token_cache_prose_drift_is_reported test_readme_token_cache_prose_drift_is_reported
run_test wrapper_staging_host_fallback_drift_is_reported test_wrapper_staging_host_fallback_drift_is_reported
run_test token_cache_layout_drift_is_reported test_token_cache_layout_drift_is_reported
run_test other_java_config_constant_drift_is_reported test_other_java_config_constant_drift_is_reported
run_test readme_duplicated_env_template_is_detected test_readme_duplicated_env_template_is_detected
run_test readme_tilde_fenced_env_template_is_detected test_readme_tilde_fenced_env_template_is_detected
run_test readme_indented_env_template_is_detected test_readme_indented_env_template_is_detected
run_test readme_single_shell_env_example_is_not_flagged test_readme_single_shell_env_example_is_not_flagged
run_test documented_curator_dry_run_override_mismatch_is_reported test_documented_curator_dry_run_override_mismatch_is_reported
run_test compose_read_only_staging_drift_is_reported test_compose_read_only_staging_drift_is_reported
run_test compose_adapter_requirement_drift_is_reported test_compose_adapter_requirement_drift_is_reported
run_test compose_unquoted_or_missing_default_drift_is_reported test_compose_unquoted_or_missing_default_drift_is_reported
run_test blank_compose_default_for_known_property_is_reported test_blank_compose_default_for_known_property_is_reported
run_test env_example_concrete_optional_default_is_reported test_env_example_concrete_optional_default_is_reported
run_test fixed_compose_containerfile_and_readme_drift_is_reported test_fixed_compose_containerfile_and_readme_drift_is_reported
run_test config_parity_negative_cases_cover_each_source test_config_parity_negative_cases_cover_each_source

printf '\nConfig parity tests: %d passed, %d failed\n' "$PASS" "$FAIL"
if [[ "$FAIL" -ne 0 ]]; then
  exit 1
fi
