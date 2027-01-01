#!/usr/bin/env bash
# Shared source-revision resolution step for the container publish workflows.
# Reads the GitHub Actions event environment and writes ref/sha/short_sha/is_default_branch
# plus tag_latest to GITHUB_OUTPUT.
#
# `tag_latest` is enabled only for a successful push CI workflow_run on the default branch
# whose checked-out SHA is still the current default-branch head. Manual workflow_dispatch
# runs only publish sha-<short> tags so they can never bypass CI or move `latest` backwards.
set -euo pipefail

if [ "${EVENT_NAME:?EVENT_NAME is required}" = "workflow_run" ]; then
  ref="${RUN_HEAD_SHA:?RUN_HEAD_SHA is required}"
  sha="${RUN_HEAD_SHA:?RUN_HEAD_SHA is required}"
  branch="${RUN_HEAD_BRANCH:?RUN_HEAD_BRANCH is required}"
else
  ref="${DISPATCH_REF:?DISPATCH_REF is required}"
  sha="${DISPATCH_SHA:?DISPATCH_SHA is required}"
  branch="${DISPATCH_BRANCH:?DISPATCH_BRANCH is required}"
fi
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
} >> "${GITHUB_OUTPUT:?GITHUB_OUTPUT is required}"
