#!/usr/bin/env bash
# Browser smoke test of the 3D test facility (prototypes/3d-facility, npm run smoke) in the
# Playwright container: the runner is a shell executor, so the job's Node would otherwise
# be the host's. Runs as the runner's user, so no root-owned files are left behind.
#
# Host requirements: docker (the runner user in group "docker"), bash.
# Optional: JTM_3D_PLAYWRIGHT_IMAGE (must match the Playwright version in
# prototypes/3d-facility/package-lock.json); SMOKE_VIEWPORT (default 960x600) and
# SMOKE_TIME_FACTOR (default 4): software WebGL on the test host renders only a few fps.
set -euo pipefail

readonly PLAYWRIGHT_IMAGE="${JTM_3D_PLAYWRIGHT_IMAGE:-mcr.microsoft.com/playwright:v1.58.2-noble}"

cd "${CI_PROJECT_DIR:-$(pwd)}"
mkdir -p .npm smoke-3d-shots

docker run --rm \
  --user "$(id -u):$(id -g)" \
  --shm-size 1g \
  -e HOME=/tmp \
  -e CI=1 \
  -e npm_config_cache=/work/.npm \
  -e SMOKE_SHOTS=/work/smoke-3d-shots \
  -e "SMOKE_VIEWPORT=${SMOKE_VIEWPORT:-960x600}" \
  -e "SMOKE_TIME_FACTOR=${SMOKE_TIME_FACTOR:-4}" \
  -v "$(pwd):/work" \
  -w /work/prototypes/3d-facility \
  "$PLAYWRIGHT_IMAGE" \
  sh -c 'node --version && npm ci --no-audit --no-fund && npm run smoke'
