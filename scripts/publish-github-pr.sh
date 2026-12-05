#!/usr/bin/env bash
# Publish GitLab main to GitHub main as a snapshot pull request with auto-merge.
#
# GitLab main carries history that must stay private (old commits, private
# e-mail addresses). Instead of pushing that history, this script creates ONE
# new commit on top of GitHub main whose content (tree) is exactly the GitLab
# commit, authored with a GitHub noreply address. The commit message lists
# the GitLab commits it contains and ends with "GitLab-Commit: <sha>".
#
# Safety: the snapshot replaces the content of GitHub main. It is only created
# if GitHub main has no changes that GitLab main lacks, i.e. if
#   - GitHub main is an ancestor of the GitLab commit (it was merged into
#     GitLab, e.g. the initial sync), or
#   - all changes made on GitHub since the last snapshot are already in the
#     GitLab commit: a three-way merge of GitHub main into the GitLab commit,
#     based on the GitLab commit of the last snapshot (its "GitLab-Commit:"
#     line), yields exactly the GitLab commit.
# Otherwise (e.g. a pull request was merged directly on GitHub) the job fails:
# bring those changes to GitLab main first, preferably with git cherry-pick
# (a plain merge conflicts, because the snapshots are not in GitLab history).
#
# CI/CD variables: GITHUB_TOKEN (classic token, scope public_repo; add
# "workflow" if .github/workflows changes are published). Optional:
# GITHUB_SYNC_AUTHOR_NAME, GITHUB_SYNC_AUTHOR_EMAIL (default: the noreply
# address of the maintainer account).
set -euo pipefail

readonly GITHUB_REPOSITORY="jenkinsci/jtm-plugin"
readonly GITHUB_API="https://api.github.com"
readonly GITHUB_REMOTE="https://github.com/${GITHUB_REPOSITORY}.git"
readonly GITHUB_REF="refs/remotes/github/main"
readonly AUTHOR_NAME="${GITHUB_SYNC_AUTHOR_NAME:-Simon}"
readonly AUTHOR_EMAIL="${GITHUB_SYNC_AUTHOR_EMAIL:-13385403+0if0@users.noreply.github.com}"
readonly MAX_LISTED_COMMITS=50

if [[ -z "${GITHUB_TOKEN:-}" ]]; then
  echo "ERROR: Set GITHUB_TOKEN as a masked/protected GitLab CI/CD variable." >&2
  exit 1
fi
if [[ "${CI_COMMIT_BRANCH:-}" != "main" || -z "${CI_COMMIT_SHA:-}" ]]; then
  echo "ERROR: GitHub publishing only supports GitLab main branch pipelines." >&2
  exit 1
fi

auth_config="$(mktemp)"
askpass="$(mktemp)"
trap 'rm -f "$auth_config" "$askpass"' EXIT
chmod 600 "$auth_config"
printf 'header = "Authorization: Bearer %s"\n' "$GITHUB_TOKEN" >"$auth_config"
cat >"$askpass" <<'ASKPASS'
#!/bin/sh
case "$1" in
  *Username*) printf '%s\n' 'x-access-token' ;;
  *Password*) printf '%s\n' "$GITHUB_TOKEN" ;;
  *) exit 1 ;;
esac
ASKPASS
chmod 700 "$askpass"

github_api() {
  curl --fail --silent --show-error \
    --config "$auth_config" \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    "$@"
}

github_git() {
  GIT_ASKPASS="$askpass" GIT_TERMINAL_PROMPT=0 git "$@"
}

tree_of() {
  git rev-parse "$1^{tree}"
}

# True if merging GitHub main into the GitLab commit (base: the last published
# GitLab commit) changes nothing, i.e. GitLab already has every GitHub change.
github_changes_included() {
  local base="$1" merged
  if [[ "$(tree_of "$github_main")" == "$(tree_of "$base")" ]]; then
    return 0  # nothing changed on GitHub since the last snapshot
  fi
  # needs git >= 2.40; on older git or conflicts this fails, which is safe
  merged="$(git merge-tree --write-tree --merge-base="$base" "$source_sha" "$github_main" 2>/dev/null)" || return 1
  [[ "${merged%%$'\n'*}" == "$(tree_of "$source_sha")" ]]
}

# --- 1. Current state of GitHub main --------------------------------------------

github_git fetch --quiet --no-tags "$GITHUB_REMOTE" "+refs/heads/main:${GITHUB_REF}"
github_main="$(git rev-parse "$GITHUB_REF")"
source_sha="$(git rev-parse "${CI_COMMIT_SHA}^{commit}")"

if [[ "$(tree_of "$github_main")" == "$(tree_of "$source_sha")" ]]; then
  echo "GitHub main already has the content of ${source_sha}; nothing to publish."
  exit 0
fi

# --- 2. Safety check: GitHub main must not contain changes GitLab lacks ----------

last_synced="$(git log --format=%B -n 500 "$github_main" \
  | sed -n 's/^GitLab-Commit: \([0-9a-f]\{40\}\)$/\1/p' | head -n 1)"

if git merge-base --is-ancestor "$github_main" "$source_sha"; then
  list_from="${last_synced:-$github_main}"
elif [[ -n "$last_synced" ]] \
  && git cat-file -e "${last_synced}^{commit}" 2>/dev/null \
  && git merge-base --is-ancestor "$last_synced" "$source_sha" \
  && github_changes_included "$last_synced"; then
  list_from="$last_synced"
else
  echo "ERROR: GitHub main (${github_main}) contains changes that GitLab main lacks." >&2
  echo "Publishing a snapshot would revert them. Bring them to GitLab main first:" >&2
  echo "  git fetch ${GITHUB_REMOTE} main" >&2
  echo "  git log FETCH_HEAD   # commits after the last \"Sync GitLab main ...\" merge" >&2
  echo "  git cherry-pick <those commits>" >&2
  echo "then rerun this job (with the new GitLab main pipeline)." >&2
  [[ -n "$last_synced" ]] && echo "Last published GitLab commit: ${last_synced}" >&2
  exit 1
fi
if ! git merge-base --is-ancestor "$list_from" "$source_sha"; then
  list_from="$github_main"
fi

# --- 3. Snapshot commit (deterministic: same input, same commit) -------------------

short_sha="$(git rev-parse --short=12 "$source_sha")"
mapfile -t subjects < <(git log --no-merges --ancestry-path --format='- %s' "${list_from}..${source_sha}")
message="Sync GitLab main ${short_sha} to GitHub main"$'\n\n'
if ((${#subjects[@]} > 0)); then
  message+="Contains:"$'\n'
  message+="$(printf '%s\n' "${subjects[@]:0:MAX_LISTED_COMMITS}")"$'\n'
  if ((${#subjects[@]} > MAX_LISTED_COMMITS)); then
    message+="- ... and $((${#subjects[@]} - MAX_LISTED_COMMITS)) more"$'\n'
  fi
  message+=$'\n'
fi
message+="GitLab-Commit: ${source_sha}"

source_date="$(git log -1 --format=%cI "$source_sha")"
snapshot="$(printf '%s\n' "$message" \
  | GIT_AUTHOR_NAME="$AUTHOR_NAME" GIT_AUTHOR_EMAIL="$AUTHOR_EMAIL" GIT_AUTHOR_DATE="$source_date" \
    GIT_COMMITTER_NAME="$AUTHOR_NAME" GIT_COMMITTER_EMAIL="$AUTHOR_EMAIL" GIT_COMMITTER_DATE="$source_date" \
    git commit-tree "$(tree_of "$source_sha")" -p "$github_main")"
echo "Snapshot ${snapshot} of GitLab ${source_sha} on top of GitHub main ${github_main}"
git diff --stat "$github_main" "$snapshot" | tail -n 1

if [[ -n "${PUBLISH_DRY_RUN:-}" ]]; then
  echo "--- commit message"
  git log -1 --format='Author: %an <%ae>%n%n%B' "$snapshot"
  echo "Dry run: nothing pushed."
  exit 0
fi

# --- 4. Pull request with auto-merge ------------------------------------------------

branch="gitlab-sync/${source_sha}"
encoded_head="$(jq -rn --arg head "jenkinsci:${branch}" '$head | @uri')"
pulls_url="${GITHUB_API}/repos/${GITHUB_REPOSITORY}/pulls?state=all&head=${encoded_head}&base=main"
pulls="$(github_api "$pulls_url")"
pull_state="$(jq -r '.[0].state // empty' <<<"$pulls")"
pull_number="$(jq -r '.[0].number // empty' <<<"$pulls")"
pull_node_id="$(jq -r '.[0].node_id // empty' <<<"$pulls")"
pull_merged_at="$(jq -r '.[0].merged_at // empty' <<<"$pulls")"

if [[ -n "$pull_number" && -n "$pull_merged_at" ]]; then
  echo "GitLab commit ${source_sha} is already merged in GitHub PR #${pull_number}."
  exit 0
fi
if [[ "$pull_state" == "closed" ]]; then
  echo "ERROR: GitHub PR #${pull_number} for this commit was closed without merging." >&2
  exit 1
fi

if [[ -z "$pull_number" ]]; then
  # Never forced: an existing branch with other content makes the push fail.
  github_git push --quiet "$GITHUB_REMOTE" "${snapshot}:refs/heads/${branch}"

  title="Sync GitLab main ${short_sha} to GitHub main"
  body="$(printf 'Automated snapshot sync after the GitLab pipeline succeeded.\n\n- Source commit: `%s`\n- GitLab pipeline: %s\n\n%s\n' \
    "$source_sha" "${CI_PIPELINE_URL:-not available}" "$(printf '%s\n' "${subjects[@]:0:MAX_LISTED_COMMITS}")")"
  payload="$(jq -n \
    --arg title "$title" \
    --arg head "$branch" \
    --arg base "main" \
    --arg body "$body" \
    '{title: $title, head: $head, base: $base, body: $body}')"
  pull="$(github_api \
    -X POST \
    -H "Content-Type: application/json" \
    -d "$payload" \
    "${GITHUB_API}/repos/${GITHUB_REPOSITORY}/pulls")"
  pull_number="$(jq -er '.number' <<<"$pull")"
  pull_node_id="$(jq -er '.node_id' <<<"$pull")"
fi

merge_payload="$(jq -n \
  --arg query 'mutation($pullRequestId: ID!, $mergeMethod: PullRequestMergeMethod!) { enablePullRequestAutoMerge(input: {pullRequestId: $pullRequestId, mergeMethod: $mergeMethod}) { pullRequest { id } } }' \
  --arg pull_request_id "$pull_node_id" \
  '{query: $query, variables: {pullRequestId: $pull_request_id, mergeMethod: "MERGE"}}')"
merge_result="$(github_api \
  -X POST \
  -H "Content-Type: application/json" \
  -d "$merge_payload" \
  "${GITHUB_API}/graphql")"

if jq -e '(.errors // []) | length > 0' >/dev/null <<<"$merge_result"; then
  jq -r '.errors[].message' <<<"$merge_result" >&2
  echo "ERROR: Could not enable GitHub auto-merge for PR #${pull_number}." >&2
  exit 1
fi
if ! jq -e '.data.enablePullRequestAutoMerge.pullRequest.id != null' >/dev/null <<<"$merge_result"; then
  echo "ERROR: GitHub did not queue auto-merge for PR #${pull_number}." >&2
  exit 1
fi

echo "GitHub PR #${pull_number} is queued for auto-merge: https://github.com/${GITHUB_REPOSITORY}/pull/${pull_number}"
