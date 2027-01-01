#!/usr/bin/env bash
# Shared source-revision resolution step for the container publish workflows.
# Reads the GitHub Actions event environment and writes ref/sha/short_sha/is_default_branch
# to GITHUB_OUTPUT.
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
if [ "$branch" = "${DEFAULT_BRANCH:?DEFAULT_BRANCH is required}" ]; then
  is_default_branch=true
else
  is_default_branch=false
fi
{
  echo "ref=$ref"
  echo "sha=$sha"
  echo "short_sha=$short_sha"
  echo "is_default_branch=$is_default_branch"
} >> "${GITHUB_OUTPUT:?GITHUB_OUTPUT is required}"
