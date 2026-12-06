#!/usr/bin/env bash
# Run the Playwright e2e tests against a throw-away Jenkins in Docker.
#
# Every run gets its own Jenkins container (image e2e/docker, built on demand and
# cached by content), with the HPI of this pipeline installed before the first
# start, so no upload/restart is needed. Playwright runs in its own container that
# shares the Jenkins container's network (http://127.0.0.1:8080), as the runner's
# user, so no root-owned files are left in the build directory. Both containers
# and Jenkins' data are removed afterwards; the Jenkins log is kept as
# e2e/jenkins.log. Parallel pipelines do not share any state, and the manual test
# Jenkins is not touched (its data is no longer reset by the tests).
#
# Host requirements: docker (the runner user in group "docker"), git, bash.
#
# Optional CI/CD variables:
#   JTM_E2E_JENKINS_IMAGE     base image (default: same core as the manual Jenkins)
#   JTM_E2E_PLAYWRIGHT_IMAGE  must match the Playwright version in e2e/package-lock.json
#   JTM_E2E_START_TIMEOUT     seconds until Jenkins must serve /jtm/ (default 600)
#   JTM_E2E_MAX_AGE           seconds after which leftovers of cancelled jobs are
#                             removed by later runs (default 10800)
set -euo pipefail

readonly HPI_GLOB="${JENKINS_HPI_GLOB:-target/*.hpi}"
readonly JENKINS_IMAGE="${JTM_E2E_JENKINS_IMAGE:-jenkins/jenkins:2.568.3-lts-jdk21}"
readonly PLAYWRIGHT_IMAGE="${JTM_E2E_PLAYWRIGHT_IMAGE:-mcr.microsoft.com/playwright:v1.58.2-noble}"
readonly START_TIMEOUT="${JTM_E2E_START_TIMEOUT:-600}"
readonly MAX_AGE="${JTM_E2E_MAX_AGE:-10800}"
readonly EXPIRES_LABEL="jtm-e2e.expires"
# Credentials of the throw-away Jenkins only (see e2e/docker/init.groovy.d). Fixed on
# purpose: JENKINS_USER/JENKINS_PASSWORD from the project's CI variables belong to the
# manual Jenkins and must not leak into the tests.
readonly E2E_USER="testtest"
readonly E2E_PASSWORD="testtest"

cd "${CI_PROJECT_DIR:-$(pwd)}"
project_dir="$(pwd)"

if ! docker info >/dev/null 2>&1; then
  echo "ERROR: docker is not usable by $(id -un) on $(hostname) (installed? user in group docker?)." >&2
  exit 1
fi

# --- 1. Plugin build of this pipeline ----------------------------------------------

shopt -s nullglob
hpis=( $HPI_GLOB )
shopt -u nullglob
if ((${#hpis[@]} == 0)); then
  echo "ERROR: no .hpi matching ${HPI_GLOB} (build-job artifacts missing?)." >&2
  exit 1
fi
hpi="$(ls -t "${hpis[@]}" | head -n 1)"
echo "Plugin under test: ${hpi}"

# --- 2. Leftovers of cancelled jobs (their EXIT trap never ran) --------------------

now="$(date +%s)"
while read -r id expires; do
  if [[ "$expires" =~ ^[0-9]+$ ]] && ((expires < now)); then
    echo "Removing expired e2e container ${id}"
    docker rm -f -v "$id" >/dev/null 2>&1 || true
  fi
done < <(docker ps -a --filter "label=${EXPIRES_LABEL}" --format "{{.ID}} {{.Label \"${EXPIRES_LABEL}\"}}")

# --- 3. Jenkins image, rebuilt only when e2e/docker or the base image changes -------

image_hash="$(
  {
    printf '%s\n' "$JENKINS_IMAGE"
    find e2e/docker -type f -print0 | sort -z | xargs -0 sha256sum
  } | sha256sum | cut -c1-16
)"
image="jtm-e2e-jenkins:${image_hash}"
if docker image inspect "$image" >/dev/null 2>&1; then
  echo "Using cached image ${image}"
else
  echo "Building ${image} from ${JENKINS_IMAGE}"
  docker build --pull --build-arg "JENKINS_IMAGE=${JENKINS_IMAGE}" -t "$image" e2e/docker
fi

# --- 4. Throw-away Jenkins with the plugin -----------------------------------------

container=""
cleanup() {
  local status=$?
  if [[ -n "$container" ]]; then
    docker logs "$container" >"${project_dir}/e2e/jenkins.log" 2>&1 || true
    # -v: also remove the anonymous volume holding JENKINS_HOME
    docker rm -f -v "$container" >/dev/null 2>&1 || true
  fi
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

container="$(docker create \
  --name "jtm-e2e-${CI_JOB_ID:-$$}" \
  --label "${EXPIRES_LABEL}=$((now + MAX_AGE))" \
  --memory 2g \
  -e "JTM_E2E_USER=${E2E_USER}" \
  -e "JTM_E2E_PASSWORD=${E2E_PASSWORD}" \
  "$image")"

# Copied into the reference directory, from where Jenkins' entrypoint installs it into
# the empty JENKINS_HOME on the first start. tar sets owner and mode independent of the
# runner's umask.
staging="$(mktemp -d)"
cp "$hpi" "${staging}/jtm.jpi"
tar -C "$staging" --owner=1000 --group=1000 --mode=0644 -cf - jtm.jpi \
  | docker cp - "${container}:/usr/share/jenkins/ref/plugins/"
rm -rf "$staging"

docker start "$container" >/dev/null
echo "Started Jenkins container ${container:0:12}; waiting for /jtm/ (timeout ${START_TIMEOUT}s)..."

deadline=$((SECONDS + START_TIMEOUT))
while :; do
  if [[ "$(docker inspect -f '{{.State.Running}}' "$container")" != "true" ]]; then
    echo "ERROR: Jenkins container stopped during startup:" >&2
    docker logs --tail 100 "$container" >&2 || true
    exit 1
  fi
  code="$(docker exec "$container" curl -s -m 10 -o /dev/null -w '%{http_code}' \
    -u "${E2E_USER}:${E2E_PASSWORD}" http://127.0.0.1:8080/jtm/ 2>/dev/null || true)"
  if [[ "$code" == "200" ]]; then
    echo "Jenkins is ready, /jtm/ HTTP 200 after $((SECONDS - deadline + START_TIMEOUT))s."
    break
  fi
  if ((SECONDS >= deadline)); then
    echo "ERROR: /jtm/ not reachable within ${START_TIMEOUT}s (last HTTP ${code:-none}):" >&2
    docker logs --tail 100 "$container" >&2 || true
    exit 1
  fi
  sleep 5
done

# --- 5. Playwright ------------------------------------------------------------------

docker run --rm \
  --network "container:${container}" \
  --user "$(id -u):$(id -g)" \
  --shm-size 1g \
  -e HOME=/tmp \
  -e CI=1 \
  -e JENKINS_BASE_URL=http://127.0.0.1:8080 \
  -e "JENKINS_USER=${E2E_USER}" \
  -e "JENKINS_PASSWORD=${E2E_PASSWORD}" \
  -v "${project_dir}/e2e:/work" \
  -w /work \
  "$PLAYWRIGHT_IMAGE" \
  sh -c 'npm ci --no-audit --no-fund && npx playwright test'
