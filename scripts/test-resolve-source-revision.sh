#!/usr/bin/env bash
# Tests for scripts/resolve-source-revision.sh using fake GitHub Actions environments.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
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

expect_file_contains() {
  local file="$1" needle="$2"
  local content
  content="$(<"$file")"
  if [[ "$content" != *"$needle"* ]]; then
    printf 'FAIL: %s: %s missing expected text [%s]\n' "$CURRENT_NAME" "$file" "$needle" >&2
    CASE_OK=0
  fi
}

expect_file_not_contains() {
  local file="$1" needle="$2"
  local content
  content="$(<"$file")"
  if [[ "$content" == *"$needle"* ]]; then
    printf 'FAIL: %s: %s contains forbidden text [%s]\n' "$CURRENT_NAME" "$file" "$needle" >&2
    CASE_OK=0
  fi
}

check_publish_workflow_contract() {
  local file="$1" image="$2"
  expect_file_contains "$file" "images: $image"
  expect_file_contains "$file" $'on:\n  push:\n    tags:\n      - \'v*\'\n  workflow_run:'
  expect_file_contains "$file" $'      (github.event_name == \'push\' &&\n       startsWith(github.ref, \'refs/tags/v\')) ||'
  expect_file_contains "$file" $'          PUSH_REF: ${{ github.ref }}\n          PUSH_SHA: ${{ github.sha }}'
  expect_file_contains "$file" $'            type=raw,value=${{ steps.source.outputs.release_tag }},enable=${{ steps.source.outputs.release_tag != \'\' }}'
  expect_file_contains "$file" $'            type=raw,value=latest,enable=${{ steps.source.outputs.tag_latest == \'true\' }}'
  expect_file_not_contains "$file" 'pull_request'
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
expect release_tag ""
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
expect release_tag ""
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
expect release_tag ""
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
expect release_tag ""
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
expect release_tag ""
finish_case

# Case 6: push of a v* tag -> release tag derived from the git tag, never latest.
CURRENT_NAME="push v tag publishes release tag without latest"
CURRENT_OUT="$TEST_ROOT/push-v-tag.out"
: >"$CURRENT_OUT"
GITHUB_OUTPUT="$CURRENT_OUT" \
  EVENT_NAME=push \
  PUSH_REF=refs/tags/v1.2.3 \
  PUSH_SHA=5555555eeeeeeeee \
  DEFAULT_BRANCH=main \
  MAIN_HEAD_SHA=5555555eeeeeeeee \
  bash "$RESOLVE"
CASE_OK=1
expect ref refs/tags/v1.2.3
expect sha 5555555eeeeeeeee
expect short_sha 5555555
expect is_default_branch false
expect tag_latest false
expect release_tag v1.2.3
finish_case

# Case 7: push of a non-v tag -> no release tag.
CURRENT_NAME="push non-v tag does not publish a release tag"
CURRENT_OUT="$TEST_ROOT/push-non-v-tag.out"
: >"$CURRENT_OUT"
GITHUB_OUTPUT="$CURRENT_OUT" \
  EVENT_NAME=push \
  PUSH_REF=refs/tags/release-1 \
  PUSH_SHA=6666666fffffffff \
  DEFAULT_BRANCH=main \
  MAIN_HEAD_SHA=6666666fffffffff \
  bash "$RESOLVE"
CASE_OK=1
expect is_default_branch false
expect tag_latest false
expect release_tag ""
finish_case

# Case 8: workflow_run on a branch named like a v tag -> no release tag.
CURRENT_NAME="workflow_run branch named like a v tag does not publish a release tag"
CURRENT_OUT="$TEST_ROOT/workflow-run-v-branch.out"
: >"$CURRENT_OUT"
GITHUB_OUTPUT="$CURRENT_OUT" \
  EVENT_NAME=workflow_run \
  RUN_HEAD_SHA=7777777aaaaaaaaa \
  RUN_HEAD_BRANCH=v1.2.3 \
  DEFAULT_BRANCH=main \
  MAIN_HEAD_SHA=7777777aaaaaaaaa \
  bash "$RESOLVE"
CASE_OK=1
expect is_default_branch false
expect tag_latest false
expect release_tag ""
finish_case

# Case 9: manual dispatch on a v tag -> sha tag only, no release or latest tag.
CURRENT_NAME="workflow_dispatch on v tag does not publish release or latest tags"
CURRENT_OUT="$TEST_ROOT/dispatch-v-tag.out"
: >"$CURRENT_OUT"
GITHUB_OUTPUT="$CURRENT_OUT" \
  EVENT_NAME=workflow_dispatch \
  DISPATCH_REF=refs/tags/v1.2.3 \
  DISPATCH_SHA=8888888bbbbbbbbb \
  DISPATCH_BRANCH=v1.2.3 \
  DEFAULT_BRANCH=main \
  MAIN_HEAD_SHA=8888888bbbbbbbbb \
  bash "$RESOLVE"
CASE_OK=1
expect is_default_branch false
expect tag_latest false
expect release_tag ""
finish_case

# Case 10: pull request event -> resolver fails closed and publishes nothing.
CURRENT_NAME="pull_request event is rejected"
CURRENT_OUT="$TEST_ROOT/pull-request.out"
: >"$CURRENT_OUT"
if GITHUB_OUTPUT="$CURRENT_OUT" \
  EVENT_NAME=pull_request \
  DISPATCH_REF=refs/pull/42/merge \
  DISPATCH_SHA=9999999ccccccccc \
  DISPATCH_BRANCH=feature/test \
  DEFAULT_BRANCH=main \
  MAIN_HEAD_SHA=9999999ccccccccc \
  bash "$RESOLVE" >/dev/null 2>&1 || [ -s "$CURRENT_OUT" ]; then
  FAIL=$((FAIL + 1))
  printf 'FAIL: %s\n' "$CURRENT_NAME" >&2
else
  PASS=$((PASS + 1))
  printf 'PASS: %s\n' "$CURRENT_NAME"
fi

# Case 11: curator workflow wires v* tags and release_tag through the resolver contract.
CURRENT_NAME="publish-curator workflow wires v* tag releases"
CASE_OK=1
check_publish_workflow_contract \
  "$REPO_ROOT/.github/workflows/publish-curator.yml" \
  "ghcr.io/schaefer-peter/immich-frame-curator"
finish_case

# Case 12: sidecar workflow wires v* tags and release_tag through the resolver contract.
CURRENT_NAME="publish-sidecar workflow wires v* tag releases"
CASE_OK=1
check_publish_workflow_contract \
  "$REPO_ROOT/.github/workflows/publish-sidecar.yml" \
  "ghcr.io/schaefer-peter/aura-sync-sidecar"
finish_case

# Case 13: resolver tag prefix and README release procedure stay aligned with workflows.
CURRENT_NAME="resolver and README match workflow v* release contract"
CASE_OK=1
expect_file_contains "$RESOLVE" 'refs/tags/v*)'
expect_file_contains "$REPO_ROOT/README.md" '### Cutting a tag-based image release'
expect_file_contains "$REPO_ROOT/README.md" 'Tags matching `v*`'
expect_file_contains "$REPO_ROOT/README.md" 'git tag v1.2.3'
expect_file_contains "$REPO_ROOT/README.md" 'git push origin v1.2.3'
finish_case

printf '\nSource revision resolver tests: %d passed, %d failed\n' "$PASS" "$FAIL"
if [[ "$FAIL" -ne 0 ]]; then
  exit 1
fi
