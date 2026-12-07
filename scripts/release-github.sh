#!/usr/bin/env bash
# Start a plugin release on GitHub (manual GitLab job "release-github" on main).
#
# Releases are never automatic (.github/workflows/cd.yaml, use case #2): this script
# starts the CD workflow by hand, for the GitLab main commit of this pipeline, after
# checking that
#   - GitHub main has exactly the content of this commit (publish-github-pr ran and its
#     pull request is merged), so the release contains what GitLab tested, and
#   - every check on GitHub main has passed (ci.jenkins.io, GitHub Actions); the CD
#     workflow would otherwise skip the release silently.
# The CD workflow builds the release with release-drafter's notes (pull request titles,
# grouped by their labels, see scripts/publish-github-pr.sh) and deploys it to
# repo.jenkins-ci.org.
#
# Before starting a release, let the AI dev agent review it: a GitLab issue with the
# labels "ai-ready" and "ai-release" (see the agent's README). Its result is advice; this
# job does not depend on it.
#
# CI/CD variables: GITHUB_TOKEN (the token of publish-github-pr; starting a workflow
# needs a classic token with scope "repo", or a fine-grained one with "Actions: write").
# Optional: RELEASE_VALIDATE_ONLY=true only refreshes the release-notes draft.
set -euo pipefail

readonly GITHUB_REPOSITORY="jenkinsci/jtm-plugin"
readonly GITHUB_API="https://api.github.com"
readonly GITHUB_REMOTE="https://github.com/${GITHUB_REPOSITORY}.git"
readonly WORKFLOW="cd.yaml"
readonly VALIDATE_ONLY="${RELEASE_VALIDATE_ONLY:-false}"

if [[ -z "${GITHUB_TOKEN:-}" ]]; then
  echo "ERROR: Set GITHUB_TOKEN as a masked/protected GitLab CI/CD variable." >&2
  exit 1
fi
if [[ "${CI_COMMIT_BRANCH:-}" != "main" || -z "${CI_COMMIT_SHA:-}" ]]; then
  echo "ERROR: releases are only started from GitLab main pipelines." >&2
  exit 1
fi
if [[ "$VALIDATE_ONLY" != "true" && "$VALIDATE_ONLY" != "false" ]]; then
  echo "ERROR: RELEASE_VALIDATE_ONLY must be true or false." >&2
  exit 1
fi

auth_config="$(mktemp)"
trap 'rm -f "$auth_config"' EXIT
chmod 600 "$auth_config"
printf 'header = "Authorization: Bearer %s"\n' "$GITHUB_TOKEN" >"$auth_config"

github_api() {
  curl --fail-with-body --silent --show-error \
    --config "$auth_config" \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    "$@"
}

# --- 1. GitHub main must be this commit's content -----------------------------------

git fetch --quiet --no-tags "$GITHUB_REMOTE" "+refs/heads/main:refs/remotes/github/main"
github_main="$(git rev-parse refs/remotes/github/main)"
if [[ "$(git rev-parse "${github_main}^{tree}")" != "$(git rev-parse "${CI_COMMIT_SHA}^{tree}")" ]]; then
  echo "ERROR: GitHub main (${github_main:0:12}) does not have the content of this commit" >&2
  echo "(${CI_COMMIT_SHA:0:12}). Either its GitHub pull request is not merged yet (wait and" >&2
  echo "retry this job), or GitLab main has moved on: use the release job of the newest" >&2
  echo "main pipeline." >&2
  exit 1
fi

# --- 2. All checks on GitHub main passed ----------------------------------------------

# The CD workflow's own runs (one per finished check) are not part of the verdict.
pages=""
for page in $(seq 1 10); do
  batch="$(github_api "${GITHUB_API}/repos/${GITHUB_REPOSITORY}/commits/${github_main}/check-runs?per_page=100&page=${page}")"
  pages+="$(jq -c '[.check_runs[] | select(.name | startswith("maven-cd /") | not)]' <<<"$batch")"$'\n'
  (("$(jq '.check_runs | length' <<<"$batch")" == 100)) || break
done
checks="$(jq -cs '{check_runs: add}' <<<"$pages")"
pending="$(jq -r '[.check_runs[] | select(.status != "completed") | .name] | join(", ")' <<<"$checks")"
failed="$(jq -r '[.check_runs[]
  | select(.status == "completed"
           and (.conclusion | IN("success", "skipped", "neutral") | not))
  | "\(.name) (\(.conclusion))"] | join(", ")' <<<"$checks")"
if [[ -n "$failed" ]]; then
  echo "ERROR: checks failed on GitHub main ${github_main:0:12}: ${failed}" >&2
  exit 1
fi
if [[ -n "$pending" ]]; then
  echo "ERROR: checks still running on GitHub main ${github_main:0:12}: ${pending}." >&2
  echo "Retry this job when they have finished." >&2
  exit 1
fi
if [[ "$(jq '.check_runs | length' <<<"$checks")" == "0" ]]; then
  echo "ERROR: GitHub main ${github_main:0:12} has no checks yet (ci.jenkins.io not started?)." >&2
  exit 1
fi

# --- 3. Start the CD workflow -----------------------------------------------------------

payload="$(jq -n --arg validate "$VALIDATE_ONLY" '{ref: "main", inputs: {validate_only: $validate}}')"
if ! response="$(github_api -X POST -H "Content-Type: application/json" -d "$payload" \
  "${GITHUB_API}/repos/${GITHUB_REPOSITORY}/actions/workflows/${WORKFLOW}/dispatches")"; then
  echo "$response" >&2
  echo "ERROR: could not start the ${WORKFLOW} workflow. A 403/404 usually means GITHUB_TOKEN" >&2
  echo "may not start workflows (classic token: scope \"repo\"). Alternative: \"Run workflow\" on" >&2
  echo "https://github.com/${GITHUB_REPOSITORY}/actions/workflows/${WORKFLOW}" >&2
  exit 1
fi

if [[ "$VALIDATE_ONLY" == "true" ]]; then
  echo "Started ${WORKFLOW} (validate only) for GitHub main ${github_main:0:12}."
else
  echo "Started the release of GitHub main ${github_main:0:12} (GitLab ${CI_COMMIT_SHA:0:12})."
fi
echo "Workflow runs: https://github.com/${GITHUB_REPOSITORY}/actions/workflows/${WORKFLOW}"
echo "Releases:      https://github.com/${GITHUB_REPOSITORY}/releases"
