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
# Optional CI/CD variables (more in scripts/e2e-docker-lib.sh):
#   JTM_E2E_PLAYWRIGHT_IMAGE  must match the Playwright version in e2e/package-lock.json
#   E2E_ARGS                  extra arguments for "playwright test", e.g. tests/result-attachments.spec.ts
set -euo pipefail

readonly PLAYWRIGHT_IMAGE="${JTM_E2E_PLAYWRIGHT_IMAGE:-mcr.microsoft.com/playwright:v1.58.2-noble}"

cd "${CI_PROJECT_DIR:-$(pwd)}"
project_dir="$(pwd)"
# shellcheck source=scripts/e2e-docker-lib.sh
source scripts/e2e-docker-lib.sh

e2e_require_docker
hpi="$(e2e_find_hpi)"
echo "Plugin under test: ${hpi}"
e2e_remove_expired
image="$(e2e_build_image)"

# Copied into the reference directory, from where Jenkins' entrypoint installs it into
# the empty JENKINS_HOME on the first start.
e2e_create_container "$image" "jtm-e2e-${CI_JOB_ID:-$$}" "${project_dir}/e2e/jenkins.log"
e2e_copy_plugin "$hpi" /usr/share/jenkins/ref/plugins
e2e_start_and_wait

# --- Playwright ------------------------------------------------------------------

docker run --rm \
  --network "container:${e2e_container}" \
  --user "$(id -u):$(id -g)" \
  --shm-size 1g \
  -e HOME=/tmp \
  -e CI=1 \
  -e JENKINS_BASE_URL=http://127.0.0.1:8080 \
  -e "JENKINS_USER=${E2E_USER}" \
  -e "JENKINS_PASSWORD=${E2E_PASSWORD}" \
  -e "E2E_ARGS=${E2E_ARGS:-}" \
  -v "${project_dir}/e2e:/work" \
  -w /work \
  "$PLAYWRIGHT_IMAGE" \
  sh -c 'npm ci --no-audit --no-fund && npx playwright test $E2E_ARGS'
