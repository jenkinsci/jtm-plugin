#!/usr/bin/env bash
# Publish GitLab main to GitHub main as a snapshot pull request with auto-merge.
#
# GitLab main carries history that must stay private (old commits, private
# e-mail addresses). Instead of pushing that history, this script creates ONE
# new commit on top of GitHub main whose content (tree) is exactly the GitLab
# commit, authored with a GitHub noreply address.
#
# Readable history on GitHub: the commit headline (and PR title) describes the
# change, e.g. "Accept updateTestCase status regardless of locale", not the
# sync itself. The body lists every GitLab commit with its description, without
# GitLab-only references ("Refs simon/jtm2#12" would point to a wrong place on
# GitHub), and ends with the trailers "GitLab-Commit: <sha>" and the commits'
# Co-authored-by lines. The pull request is squash-merged with exactly this
# message, so GitHub main gets one commit per sync and no "Merge pull request
# ... from gitlab-sync/<sha>" commits.
#
# Release notes: a change's category comes from the trailer "Changelog: <category>" of
# its GitLab commit (the merge commit of a merge request, or a commit pushed directly);
# the AI dev agent writes it into its merge commits, humans may add it when merging. The
# pull request gets the matching labels, from which release-drafter groups the release
# notes and the CD workflow (.github/workflows/cd.yaml) judges whether a release is worth
# it. Categories: breaking, removed, deprecated, enhancement (feature), bug (fix),
# localization, developer, documentation, dependencies, test, chore, skip-changelog
# (skip). For a merge commit with the trailer, the first line of its description is the
# change's headline (the agent writes the English release-note entry there).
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
# address of the maintainer account), GITHUB_MERGE_METHOD (SQUASH, default, or
# MERGE if the repository does not allow squash merging; the merge commit then
# also gets the readable headline).
set -euo pipefail

readonly GITHUB_REPOSITORY="jenkinsci/jtm-plugin"
readonly GITHUB_API="https://api.github.com"
readonly GITHUB_REMOTE="https://github.com/${GITHUB_REPOSITORY}.git"
readonly GITHUB_REF="refs/remotes/github/main"
readonly AUTHOR_NAME="${GITHUB_SYNC_AUTHOR_NAME:-Simon}"
readonly AUTHOR_EMAIL="${GITHUB_SYNC_AUTHOR_EMAIL:-13385403+0if0@users.noreply.github.com}"
readonly MAX_LISTED_COMMITS=50
readonly MAX_HEADLINE=72
readonly MERGE_METHOD="${GITHUB_MERGE_METHOD:-SQUASH}"

if [[ -z "${GITHUB_TOKEN:-}" ]]; then
  echo "ERROR: Set GITHUB_TOKEN as a masked/protected GitLab CI/CD variable." >&2
  exit 1
fi
if [[ "$MERGE_METHOD" != "SQUASH" && "$MERGE_METHOD" != "MERGE" ]]; then
  echo "ERROR: GITHUB_MERGE_METHOD must be SQUASH or MERGE." >&2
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

# A pipeline of an older commit (finished late, or retried) after a newer one was
# already published: GitHub is ahead, and a snapshot would only revert it.
if [[ -n "$last_synced" && "$last_synced" != "$source_sha" ]] \
  && git cat-file -e "${last_synced}^{commit}" 2>/dev/null \
  && git merge-base --is-ancestor "$source_sha" "$last_synced"; then
  echo "GitHub main already has the newer GitLab commit ${last_synced}," \
    "which includes ${source_sha}; nothing to publish."
  exit 0
fi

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

# Category of one change from its "Changelog:" trailer (empty if none or unknown).
change_category() {
  local value
  value="$(git log -1 --format='%(trailers:key=Changelog,valueonly)' "$1" \
    | sed -e 's/[[:space:]]*$//' -e '/^$/d' | tail -n 1 | tr '[:upper:]' '[:lower:]')"
  case "$value" in
    "") ;;
    breaking | removed | deprecated | enhancement | bug | localization | developer \
      | documentation | dependencies | test | chore | skip-changelog)
      printf '%s\n' "$value" ;;
    feature) echo enhancement ;;
    fix | bugfix) echo bug ;;
    docs) echo documentation ;;
    tests) echo test ;;
    skip | no-changelog) echo skip-changelog ;;
    *) echo "WARNING: unknown category 'Changelog: ${value}' in ${1:0:12}, ignored." >&2 ;;
  esac
}

# First non-empty line of a commit's description.
first_body_line() {
  local text
  text="$(git log -1 --format=%b "$1" | sed -n '/[^[:space:]]/p')"
  printf '%s\n' "${text%%$'\n'*}"
}

# What a GitHub reader should see for one change on GitLab main's first-parent
# line: for a merged merge request with a "Changelog:" trailer the first line of
# its description (the release-note entry), otherwise the subject of its only
# commit, or the MR title (from GitLab's merge commit message, without the
# 'Resolve "..."' wrapper) when it has several; for a commit pushed directly,
# its subject.
change_label() {
  local sha="$1" title count
  if ! git rev-parse --verify --quiet "${sha}^2" >/dev/null; then
    git log -1 --format=%s "$sha"
    return
  fi
  if [[ -n "$(change_category "$sha" 2>/dev/null)" ]]; then
    title="$(first_body_line "$sha")"
    if [[ -n "$title" && "$title" != "See merge request "* ]]; then
      printf '%s\n' "${title^}"
      return
    fi
  fi
  count="$(git rev-list --no-merges --count "${sha}^1..${sha}")"
  if [[ "$count" == "1" ]]; then
    git log --no-merges -1 --format=%s "${sha}^1..${sha}"
    return
  fi
  title="$(first_body_line "$sha")"
  if [[ -z "$title" || "$title" == "See merge request "* ]]; then
    git log -1 --format=%s "$sha"
    return
  fi
  if [[ "$title" =~ ^Resolve\ \"(.*)\"$ ]]; then
    title="${BASH_REMATCH[1]}"
  fi
  printf '%s\n' "${title^}"
}

# Commit description without GitLab-only references and trailers that are
# collected separately; indented so it reads as part of its list entry.
commit_details() {
  git log -1 --format=%b "$1" \
    | { grep -Eiv '^(refs|closes|fixes|resolves|see merge request)[: ].*(#|!)[0-9]+[[:space:]]*$|^co-authored-by:' || true; } \
    | sed -e 's/[[:space:]]*$//' | cat -s | sed -e '/./,$!d' -e 's/^./  &/'
}

mapfile -t changes < <(git rev-list --first-parent --reverse "${list_from}..${source_sha}")
mapfile -t commits < <(git rev-list --no-merges --reverse --ancestry-path "${list_from}..${source_sha}")
labels=()
categories=()
for sha in "${changes[@]}"; do
  labels+=("$(change_label "$sha")")
  category="$(change_category "$sha")"
  if [[ -n "$category" ]]; then
    categories+=("$category")
  else
    echo "NOTE: no 'Changelog:' trailer in ${sha:0:12}; the change gets no release-notes category."
  fi
done

# Pull request labels: every category once; "skip-changelog" only if it applies to all
# changes, because release-drafter would drop the whole pull request from the notes.
pr_labels=()
if ((${#categories[@]} > 0)); then
  mapfile -t pr_labels < <(printf '%s\n' "${categories[@]}" | grep -vx skip-changelog | sort -u || true)
  if ((${#pr_labels[@]} == 0)) && ((${#categories[@]} == ${#changes[@]})); then
    pr_labels=(skip-changelog)
  fi
fi

short_sha="$(git rev-parse --short=12 "$source_sha")"
if ((${#labels[@]} == 0)); then
  headline="Sync GitLab main ${short_sha}"
elif ((${#labels[@]} == 1)); then
  headline="${labels[0]}"
else
  headline="$(printf '%s; ' "${labels[@]}")"
  headline="${headline%; }"
  if ((${#headline} > MAX_HEADLINE)); then
    headline="${labels[0]} (+$((${#labels[@]} - 1)) more)"
  fi
fi

details=""
for sha in "${commits[@]:0:MAX_LISTED_COMMITS}"; do
  details+="* $(git log -1 --format=%s "$sha")"$'\n'
  body="$(commit_details "$sha")"
  if [[ -n "$body" ]]; then
    details+=$'\n'"${body}"$'\n'
  fi
  details+=$'\n'
done
if ((${#commits[@]} > MAX_LISTED_COMMITS)); then
  details+="* ... and $((${#commits[@]} - MAX_LISTED_COMMITS)) more commits"$'\n\n'
fi

trailers="GitLab-Commit: ${source_sha}"
if ((${#commits[@]} > 0)); then
  while IFS= read -r coauthor; do
    trailers+=$'\n'"Co-authored-by: ${coauthor}"
  done < <(git log --no-walk=unsorted --format='%(trailers:key=Co-authored-by,valueonly)' "${commits[@]}" \
    | sed -e 's/[[:space:]]*$//' -e '/^$/d' | awk '!seen[tolower($0)]++')
fi

message_body="${details}${trailers}"
message="${headline}"$'\n\n'"${message_body}"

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
  echo "--- pull request labels: ${pr_labels[*]:-(none)}"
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

  body="$(printf 'Automated snapshot sync of GitLab main `%s` after its pipeline succeeded.\n\n```text\n%s\n```\n' \
    "$short_sha" "$message_body")"
  payload="$(jq -n \
    --arg title "$headline" \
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

# Labels for release-drafter (also for an existing pull request, e.g. on a job retry).
if ((${#pr_labels[@]} > 0)); then
  labels_payload="$(jq -n '{labels: $ARGS.positional}' --args "${pr_labels[@]}")"
  github_api -X POST -H "Content-Type: application/json" -d "$labels_payload" \
    "${GITHUB_API}/repos/${GITHUB_REPOSITORY}/issues/${pull_number}/labels" >/dev/null
  echo "GitHub PR #${pull_number} labelled: ${pr_labels[*]}"
fi

# The final commit on GitHub main gets the readable headline plus the PR number,
# and the full description with the "GitLab-Commit:" trailer the next run needs.
merge_payload="$(jq -n \
  --arg query 'mutation($pullRequestId: ID!, $mergeMethod: PullRequestMergeMethod!, $headline: String!, $body: String!) { enablePullRequestAutoMerge(input: {pullRequestId: $pullRequestId, mergeMethod: $mergeMethod, commitHeadline: $headline, commitBody: $body}) { pullRequest { id } } }' \
  --arg pull_request_id "$pull_node_id" \
  --arg merge_method "$MERGE_METHOD" \
  --arg headline "${headline} (#${pull_number})" \
  --arg body "$message_body" \
  '{query: $query, variables: {pullRequestId: $pull_request_id, mergeMethod: $merge_method, headline: $headline, body: $body}}')"
merge_result="$(github_api \
  -X POST \
  -H "Content-Type: application/json" \
  -d "$merge_payload" \
  "${GITHUB_API}/graphql")"

# Auto-merge can only be enabled while something is still pending. If GitHub
# already considers the pull request mergeable ("clean status": no required
# check outstanding), merge it right away, exactly the snapshot commit and with
# the same message.
if jq -e '[.errors // [] | .[].message | test("clean status")] | any' >/dev/null <<<"$merge_result"; then
  direct_payload="$(jq -n \
    --arg sha "$snapshot" \
    --arg method "$(tr '[:upper:]' '[:lower:]' <<<"$MERGE_METHOD")" \
    --arg title "${headline} (#${pull_number})" \
    --arg message "$message_body" \
    '{sha: $sha, merge_method: $method, commit_title: $title, commit_message: $message}')"
  github_api -X PUT -H "Content-Type: application/json" -d "$direct_payload" \
    "${GITHUB_API}/repos/${GITHUB_REPOSITORY}/pulls/${pull_number}/merge" >/dev/null
  echo "GitHub PR #${pull_number} was already mergeable and is merged: https://github.com/${GITHUB_REPOSITORY}/pull/${pull_number}"
  exit 0
fi
if jq -e '(.errors // []) | length > 0' >/dev/null <<<"$merge_result"; then
  jq -r '.errors[].message' <<<"$merge_result" >&2
  echo "ERROR: Could not enable GitHub auto-merge (${MERGE_METHOD}) for PR #${pull_number}." >&2
  echo "If the repository does not allow squash merging, set GITHUB_MERGE_METHOD=MERGE." >&2
  exit 1
fi
if ! jq -e '.data.enablePullRequestAutoMerge.pullRequest.id != null' >/dev/null <<<"$merge_result"; then
  echo "ERROR: GitHub did not queue auto-merge for PR #${pull_number}." >&2
  exit 1
fi

echo "GitHub PR #${pull_number} is queued for auto-merge: https://github.com/${GITHUB_REPOSITORY}/pull/${pull_number}"
