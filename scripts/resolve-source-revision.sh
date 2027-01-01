#!/usr/bin/env bash
# Shared source-revision resolution step for the container publish workflows.
# Reads the GitHub Actions event environment and writes ref/sha/short_sha/is_default_branch
# plus tag_latest and release_tag to GITHUB_OUTPUT.
#
# `tag_latest` is enabled only for a successful push CI workflow_run on the default branch
# whose checked-out SHA is still the current default-branch head. Manual workflow_dispatch
# runs publish only sha-<short> tags so they can never bypass CI or move `latest` backwards.
# Pushes of a `v*` tag publish `release_tag` (the git tag name) plus sha-<short>, never latest.
set -euo pipefail

release_tag=""
case "${EVENT_NAME:?EVENT_NAME is required}" in
  workflow_run)
    ref="${RUN_HEAD_SHA:?RUN_HEAD_SHA is required}"
    sha="${RUN_HEAD_SHA:?RUN_HEAD_SHA is required}"
    branch="${RUN_HEAD_BRANCH:?RUN_HEAD_BRANCH is required}"
    ;;
  push)
    ref="${PUSH_REF:?PUSH_REF is required}"
    sha="${PUSH_SHA:?PUSH_SHA is required}"
    branch=""
    case "$ref" in
      refs/tags/v*)
        release_tag="${ref#refs/tags/}"
        ;;
    esac
    ;;
  workflow_dispatch)
    ref="${DISPATCH_REF:?DISPATCH_REF is required}"
    sha="${DISPATCH_SHA:?DISPATCH_SHA is required}"
    branch="${DISPATCH_BRANCH:?DISPATCH_BRANCH is required}"
    ;;
  *)
    echo "Unsupported publish event: $EVENT_NAME" >&2
    exit 1
    ;;
esac
short_sha="${sha:0:7}"
default_branch="${DEFAULT_BRANCH:?DEFAULT_BRANCH is required}"
if [ "$branch" = "$default_branch" ]; then
  is_default_branch=true
else
  is_default_branch=false
fi
main_head="${MAIN_HEAD_SHA:-}"
if [ "$EVENT_NAME" = "workflow_run" ] \
  && [ "$is_default_branch" = "true" ] \
  && [ -n "$main_head" ] \
  && [ "$sha" = "$main_head" ]; then
  tag_latest=true
else
  tag_latest=false
fi
{
  echo "ref=$ref"
  echo "sha=$sha"
  echo "short_sha=$short_sha"
  echo "is_default_branch=$is_default_branch"
  echo "tag_latest=$tag_latest"
  echo "release_tag=$release_tag"
} >> "${GITHUB_OUTPUT:?GITHUB_OUTPUT is required}"
