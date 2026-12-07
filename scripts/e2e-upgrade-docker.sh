#!/usr/bin/env bash
# Upgrade test: data written by the last released plugin must survive the update to the
# HPI of this pipeline.
#
#   1. Throw-away Jenkins (as in scripts/e2e-docker.sh) with the previous release from
#      repo.jenkins-ci.org.
#   2. Seed data through the REST API: test cases with steps and tags, one of them
#      deleted again, and a test run with results.
#   3. Stop Jenkins, replace the plugin with the new HPI, start again.
#   4. Check: the new version is active; test cases, the deleted one and the run read back
#      exactly as before; the UI pages render; a new test case gets a new id; no JTM
#      errors in the log after the restart.
#
# The comparison covers the fields the old version wrote, so new fields are fine, while
# renamed or lost fields fail the test.
#
# Host requirements: docker (the runner user in group "docker"), curl, jq, bash.
#
# Optional CI/CD variables (more in scripts/e2e-docker-lib.sh):
#   JTM_UPGRADE_FROM_VERSION  released version to upgrade from (default: the latest
#                             release in repo.jenkins-ci.org)
set -euo pipefail

readonly REPO_URL="https://repo.jenkins-ci.org/releases/io/jenkins/plugins/jtm"

cd "${CI_PROJECT_DIR:-$(pwd)}"
project_dir="$(pwd)"
# shellcheck source=scripts/e2e-docker-lib.sh
source scripts/e2e-docker-lib.sh

for tool in curl jq; do
  if ! command -v "$tool" >/dev/null; then
    echo "ERROR: ${tool} is missing on $(hostname)." >&2
    exit 1
  fi
done
e2e_require_docker
new_hpi="$(e2e_find_hpi)"

# --- 1. Previous release -----------------------------------------------------------

from="${JTM_UPGRADE_FROM_VERSION:-}"
if [[ -z "$from" ]]; then
  from="$(curl -fsSL -m 60 "${REPO_URL}/maven-metadata.xml" \
    | sed -n 's:.*<release>\(.*\)</release>.*:\1:p' | head -n 1)"
fi
if [[ ! "$from" =~ ^[0-9A-Za-z._-]+$ ]]; then
  echo "ERROR: could not determine the previous release (got '${from}')." >&2
  exit 1
fi
work="$(mktemp -d)"
e2e_work_dir="$work"
old_hpi="${work}/jtm-${from}.hpi"
# The repository redirects downloads to its storage (-L).
curl -fsSL -m 300 -o "$old_hpi" "${REPO_URL}/${from}/jtm-${from}.hpi"
if [[ ! -s "$old_hpi" ]]; then
  echo "ERROR: downloaded ${from} is empty." >&2
  exit 1
fi
echo "Upgrade test: ${from} -> ${new_hpi}"

e2e_remove_expired
image="$(e2e_build_image)"
mkdir -p "${project_dir}/e2e"
e2e_create_container "$image" "jtm-e2e-upgrade-${CI_JOB_ID:-$$}" "${project_dir}/e2e/jenkins-upgrade.log"
e2e_copy_plugin "$old_hpi" /usr/share/jenkins/ref/plugins
e2e_start_and_wait

plugin_version() {
  e2e_api GET '/pluginManager/api/json?depth=1&tree=plugins%5BshortName,version%5D' \
    | jq -r '.plugins[] | select(.shortName == "jtm") | .version'
}

# Fields written by the old version, in a stable order.
testcases() {
  e2e_api GET '/jtm/api/testcases/?pageSize=500' | jq -S '
    .items
    | map({id, title, description, type, priority, tags,
           steps: [(.steps // [])[] | {action, expectedResult}]})
    | sort_by(.id)'
}

run_state() {
  e2e_api GET /jtm/api/dashboard/summary/ | jq -S --arg id "$1" '
    [.recentRuns[] | select(.id == $id)
     | {id, name, linkedTestCaseIds,
        results: [(.results // [])[] | {testCaseId, status, errorMessage}]}]'
}

fail() {
  echo "UPGRADE TEST FAILED: $*" >&2
  exit 1
}

running="$(plugin_version)"
[[ "$running" == "$from" ]] || fail "expected the old plugin ${from}, Jenkins runs '${running}'"

# --- 2. Data written by the old version --------------------------------------------

create_case() {
  e2e_api POST /jtm/api/testcases/create "$1" | jq -er '.id'
}
case_a="$(create_case '{"title":"Upgrade: login works","description":"Created by the upgrade test",
  "type":"MANUAL","priority":"HIGH","tags":["upgrade","smoke"],
  "steps":[{"action":"Open the login page","expectedResult":"Form is shown"},
           {"action":"Log in","expectedResult":"Dashboard is shown"}]}')"
case_b="$(create_case '{"title":"Upgrade: deleted again","type":"AUTOMATED","priority":"LOW"}')"
case_c="$(create_case '{"title":"Upgrade: export","type":"AUTOMATED","priority":"MEDIUM",
  "tags":["upgrade"],"steps":[{"action":"Export the run","expectedResult":"A file is downloaded"}]}')"
e2e_api POST "/jtm/api/testcase/${case_b}/delete" '' >/dev/null

run_payload="$(jq -n --arg a "$case_a" --arg c "$case_c" '{
  name: "Upgrade test run", linkedTestCaseIds: [$a, $c],
  results: [{testCaseId: $a, status: "PASSED", durationMs: 1200},
            {testCaseId: $c, status: "FAILED", durationMs: 800, errorMessage: "boom"}]}')"
run_id="$(e2e_api POST /jtm/api/testruns/ "$run_payload" | jq -er '.id')"
echo "Seeded test cases ${case_a}, ${case_c} (${case_b} deleted) and run ${run_id}"

before_cases="$(testcases)"
before_run="$(run_state "$run_id")"
[[ "$(jq length <<<"$before_cases")" == "2" ]] || fail "old version lists $(jq length <<<"$before_cases") test cases, expected 2"
[[ "$(jq length <<<"$before_run")" == "1" ]] || fail "old version does not list run ${run_id}"

# Test cases are written asynchronously: wait until the files match before stopping.
deadline=$((SECONDS + 60))
until docker exec "$e2e_container" test -f "${E2E_HOME}/jtm/testcases/${case_c}.json" \
  && ! docker exec "$e2e_container" test -e "${E2E_HOME}/jtm/testcases/${case_b}.json"; do
  ((SECONDS < deadline)) || fail "the old version did not write its data within 60s"
  sleep 2
done

# --- 3. Update to the new plugin ---------------------------------------------------

docker stop -t 120 "$e2e_container" >/dev/null
e2e_copy_plugin "$new_hpi" "${E2E_HOME}/plugins"
e2e_copy_plugin "$new_hpi" /usr/share/jenkins/ref/plugins
restart_time="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
e2e_start_and_wait

# --- 4. Checks ---------------------------------------------------------------------

running="$(plugin_version)"
[[ -n "$running" && "$running" != "$from" ]] || fail "Jenkins still runs '${running}' after the update"
echo "Jenkins now runs jtm ${running}"

after_cases="$(testcases)"
if [[ "$after_cases" != "$before_cases" ]]; then
  diff <(echo "$before_cases") <(echo "$after_cases") >&2 || true
  fail "test cases differ after the update (diff above: < before, > after)"
fi
after_run="$(run_state "$run_id")"
if [[ "$after_run" != "$before_run" ]]; then
  diff <(echo "$before_run") <(echo "$after_run") >&2 || true
  fail "run ${run_id} differs after the update (diff above: < before, > after)"
fi
if e2e_api GET "/jtm/api/testcase/${case_b}/" >/dev/null 2>&1; then
  fail "deleted test case ${case_b} is back after the update"
fi

for page in /jtm/ /jtm/testcases/ /jtm/runs/ "/jtm/runs/${run_id}/"; do
  e2e_api GET "$page" >/dev/null || fail "page ${page} does not render after the update"
done

case_d="$(create_case '{"title":"Upgrade: created after the update","type":"MANUAL","priority":"LOW"}')"
for old in "$case_a" "$case_b" "$case_c"; do
  [[ "$case_d" != "$old" ]] || fail "new test case reuses the id ${old}"
done

errors="$(docker logs --since "$restart_time" "$e2e_container" 2>&1 \
  | grep -Ei '(SEVERE|WARNING).*(\[JTM|io\.jenkins\.plugins\.jtm)|\[JTM[^]]*\].*(fail|error|exception)' || true)"
if [[ -n "$errors" ]]; then
  echo "$errors" >&2
  fail "JTM reported problems in the Jenkins log after the update (lines above)"
fi

echo "Upgrade test passed: ${from} -> ${running} (test cases, deleted case, run ${run_id}, UI, new id ${case_d})."
