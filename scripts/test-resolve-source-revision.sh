#!/usr/bin/env bash
# Tests for scripts/resolve-source-revision.sh using fake GitHub Actions environments.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RESOLVE="$SCRIPT_DIR/resolve-source-revision.sh"
TEST_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/resolve-source-revision-test.XXXXXX")"
trap 'rm -rf "$TEST_ROOT"' EXIT

PASS=0
FAIL=0
CURRENT_OUT=""
CURRENT_NAME=""

expect() {
  local key="$1" expected="$2"
  local actual
  actual="$(grep -E "^${key}=" "$CURRENT_OUT" | tail -n 1 | cut -d= -f2- || true)"
  if [[ "$actual" != "$expected" ]]; then
    printf 'FAIL: %s: %s expected [%s], got [%s]\n' "$CURRENT_NAME" "$key" "$expected" "$actual" >&2
    CASE_OK=0
  fi
}

finish_case() {
  if [[ "$CASE_OK" -eq 1 ]]; then
    PASS=$((PASS + 1))
    printf 'PASS: %s\n' "$CURRENT_NAME"
  else
    FAIL=$((FAIL + 1))
    printf 'FAIL: %s\n' "$CURRENT_NAME" >&2
  fi
}

# Case 1: workflow_run on main at current head -> latest allowed.
CURRENT_NAME="workflow_run main current head allows latest"
CURRENT_OUT="$TEST_ROOT/workflow-run-current.out"
: >"$CURRENT_OUT"
GITHUB_OUTPUT="$CURRENT_OUT" \
  EVENT_NAME=workflow_run \
  RUN_HEAD_SHA=abcdef0123456789 \
  RUN_HEAD_BRANCH=main \
  DEFAULT_BRANCH=main \
  MAIN_HEAD_SHA=abcdef0123456789 \
  bash "$RESOLVE"
CASE_OK=1
expect ref abcdef0123456789
expect sha abcdef0123456789
expect short_sha abcdef0
expect is_default_branch true
expect tag_latest true
finish_case

# Case 2: workflow_run on main for an older commit -> sha tag only, latest not moved backwards.
CURRENT_NAME="workflow_run main older head does not move latest backwards"
CURRENT_OUT="$TEST_ROOT/workflow-run-old.out"
: >"$CURRENT_OUT"
GITHUB_OUTPUT="$CURRENT_OUT" \
  EVENT_NAME=workflow_run \
  RUN_HEAD_SHA=1111111aaaaaaaaa \
  RUN_HEAD_BRANCH=main \
  DEFAULT_BRANCH=main \
  MAIN_HEAD_SHA=2222222bbbbbbbbb \
  bash "$RESOLVE"
CASE_OK=1
expect sha 1111111aaaaaaaaa
expect is_default_branch true
expect tag_latest false
finish_case

# Case 3: manual dispatch on main -> sha tag only, never latest.
CURRENT_NAME="workflow_dispatch on main never tags latest"
CURRENT_OUT="$TEST_ROOT/dispatch-main.out"
: >"$CURRENT_OUT"
GITHUB_OUTPUT="$CURRENT_OUT" \
  EVENT_NAME=workflow_dispatch \
  DISPATCH_REF=refs/heads/main \
  DISPATCH_SHA=abcdef0123456789 \
  DISPATCH_BRANCH=main \
  DEFAULT_BRANCH=main \
  MAIN_HEAD_SHA=abcdef0123456789 \
  bash "$RESOLVE"
CASE_OK=1
expect is_default_branch true
expect tag_latest false
finish_case

# Case 4: workflow_run on a feature branch -> neither default nor latest.
CURRENT_NAME="workflow_run feature branch is neither default nor latest"
CURRENT_OUT="$TEST_ROOT/workflow-run-feature.out"
: >"$CURRENT_OUT"
GITHUB_OUTPUT="$CURRENT_OUT" \
  EVENT_NAME=workflow_run \
  RUN_HEAD_SHA=3333333ccccccccc \
  RUN_HEAD_BRANCH=feature/test \
  DEFAULT_BRANCH=main \
  MAIN_HEAD_SHA=3333333ccccccccc \
  bash "$RESOLVE"
CASE_OK=1
expect is_default_branch false
expect tag_latest false
finish_case

# Case 5: workflow_run on main with missing head verification -> no latest.
CURRENT_NAME="workflow_run main without head SHA does not tag latest"
CURRENT_OUT="$TEST_ROOT/workflow-run-no-head.out"
: >"$CURRENT_OUT"
GITHUB_OUTPUT="$CURRENT_OUT" \
  EVENT_NAME=workflow_run \
  RUN_HEAD_SHA=4444444ddddddddd \
  RUN_HEAD_BRANCH=main \
  DEFAULT_BRANCH=main \
  bash "$RESOLVE"
CASE_OK=1
expect is_default_branch true
expect tag_latest false
finish_case

printf '\nSource revision resolver tests: %d passed, %d failed\n' "$PASS" "$FAIL"
if [[ "$FAIL" -ne 0 ]]; then
  exit 1
fi
