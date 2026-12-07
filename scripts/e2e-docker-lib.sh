# Shared helpers for the throw-away Jenkins containers of the e2e jobs
# (scripts/e2e-docker.sh, scripts/e2e-upgrade-docker.sh). Source it, do not run it.
#
# Every container gets an expiry label, so leftovers of cancelled jobs (whose EXIT trap
# never ran) are removed by later runs. Jenkins' data lives in the container's anonymous
# volume and is removed together with the container.
#
# Optional CI/CD variables:
#   JTM_E2E_JENKINS_IMAGE     base image (default: same core as the manual Jenkins)
#   JTM_E2E_START_TIMEOUT     seconds until Jenkins must serve /jtm/ (default 600)
#   JTM_E2E_MAX_AGE           seconds after which leftovers are removed (default 10800)

readonly E2E_JENKINS_IMAGE="${JTM_E2E_JENKINS_IMAGE:-jenkins/jenkins:2.568.3-lts-jdk21}"
readonly E2E_START_TIMEOUT="${JTM_E2E_START_TIMEOUT:-600}"
readonly E2E_MAX_AGE="${JTM_E2E_MAX_AGE:-10800}"
readonly E2E_EXPIRES_LABEL="jtm-e2e.expires"
# Credentials of the throw-away Jenkins only (see e2e/docker/init.groovy.d). Fixed on
# purpose: JENKINS_USER/JENKINS_PASSWORD from the project's CI variables belong to the
# manual Jenkins and must not leak into the tests.
readonly E2E_USER="testtest"
readonly E2E_PASSWORD="testtest"
readonly E2E_HOME="/var/jenkins_home"

e2e_container=""
e2e_log_file=""
e2e_work_dir=""  # temporary directory of the calling script, removed on exit

e2e_require_docker() {
  if ! docker info >/dev/null 2>&1; then
    echo "ERROR: docker is not usable by $(id -un) on $(hostname) (installed? user in group docker?)." >&2
    exit 1
  fi
}

# Newest file matching the glob (default: the HPI of this pipeline's build-job).
e2e_find_hpi() {
  local glob="${1:-${JENKINS_HPI_GLOB:-target/*.hpi}}" files
  shopt -s nullglob
  # shellcheck disable=SC2206 # the glob must expand here
  files=( $glob )
  shopt -u nullglob
  if ((${#files[@]} == 0)); then
    echo "ERROR: no .hpi matching ${glob} (build-job artifacts missing?)." >&2
    exit 1
  fi
  ls -t "${files[@]}" | head -n 1
}

e2e_remove_expired() {
  local now id expires
  now="$(date +%s)"
  while read -r id expires; do
    if [[ "$expires" =~ ^[0-9]+$ ]] && ((expires < now)); then
      echo "Removing expired e2e container ${id}"
      docker rm -f -v "$id" >/dev/null 2>&1 || true
    fi
  done < <(docker ps -a --filter "label=${E2E_EXPIRES_LABEL}" \
    --format "{{.ID}} {{.Label \"${E2E_EXPIRES_LABEL}\"}}")
}

# Jenkins image, rebuilt only when e2e/docker or the base image changes. Prints its name.
e2e_build_image() {
  local hash image
  hash="$(
    {
      printf '%s\n' "$E2E_JENKINS_IMAGE"
      find e2e/docker -type f -print0 | sort -z | xargs -0 sha256sum
    } | sha256sum | cut -c1-16
  )"
  image="jtm-e2e-jenkins:${hash}"
  if docker image inspect "$image" >/dev/null 2>&1; then
    echo "Using cached image ${image}" >&2
  else
    echo "Building ${image} from ${E2E_JENKINS_IMAGE}" >&2
    docker build --pull --build-arg "JENKINS_IMAGE=${E2E_JENKINS_IMAGE}" -t "$image" e2e/docker >&2
  fi
  printf '%s\n' "$image"
}

# Removes the container on exit; its log is kept in $e2e_log_file.
e2e_cleanup() {
  local status=$?
  if [[ -n "$e2e_work_dir" ]]; then
    rm -rf "$e2e_work_dir"
  fi
  if [[ -n "$e2e_container" ]]; then
    if [[ -n "$e2e_log_file" ]]; then
      docker logs "$e2e_container" >"$e2e_log_file" 2>&1 || true
    fi
    # -v: also remove the anonymous volume holding JENKINS_HOME
    docker rm -f -v "$e2e_container" >/dev/null 2>&1 || true
  fi
  exit "$status"
}

# e2e_create_container IMAGE NAME LOG_FILE: created, not started.
e2e_create_container() {
  local image="$1" name="$2"
  e2e_log_file="$3"
  trap e2e_cleanup EXIT
  trap 'exit 130' INT TERM
  e2e_container="$(docker create \
    --name "$name" \
    --label "${E2E_EXPIRES_LABEL}=$(($(date +%s) + E2E_MAX_AGE))" \
    --memory 2g \
    -e "JTM_E2E_USER=${E2E_USER}" \
    -e "JTM_E2E_PASSWORD=${E2E_PASSWORD}" \
    "$image")"
}

# e2e_copy_plugin HPI DIR: copies the plugin as DIR/jtm.jpi into the container (running
# or stopped). tar sets owner and mode independent of the runner's umask.
e2e_copy_plugin() {
  local hpi="$1" dir="$2" staging
  staging="$(mktemp -d)"
  cp "$hpi" "${staging}/jtm.jpi"
  tar -C "$staging" --owner=1000 --group=1000 --mode=0644 -cf - jtm.jpi \
    | docker cp - "${e2e_container}:${dir}/"
  rm -rf "$staging"
}

# Starts the container and waits until /jtm/ answers with HTTP 200.
e2e_start_and_wait() {
  local deadline code started=$SECONDS
  docker start "$e2e_container" >/dev/null
  echo "Started Jenkins container ${e2e_container:0:12}; waiting for /jtm/ (timeout ${E2E_START_TIMEOUT}s)..."
  deadline=$((SECONDS + E2E_START_TIMEOUT))
  while :; do
    if [[ "$(docker inspect -f '{{.State.Running}}' "$e2e_container")" != "true" ]]; then
      echo "ERROR: Jenkins container stopped during startup:" >&2
      docker logs --tail 100 "$e2e_container" >&2 || true
      exit 1
    fi
    code="$(docker exec "$e2e_container" curl -s -m 10 -o /dev/null -w '%{http_code}' \
      -u "${E2E_USER}:${E2E_PASSWORD}" http://127.0.0.1:8080/jtm/ 2>/dev/null || true)"
    if [[ "$code" == "200" ]]; then
      echo "Jenkins is ready, /jtm/ HTTP 200 after $((SECONDS - started))s."
      return 0
    fi
    if ((SECONDS >= deadline)); then
      echo "ERROR: /jtm/ not reachable within ${E2E_START_TIMEOUT}s (last HTTP ${code:-none}):" >&2
      docker logs --tail 100 "$e2e_container" >&2 || true
      exit 1
    fi
    sleep 5
  done
}

# e2e_api METHOD PATH [JSON]: request against the running container's Jenkins as the e2e
# user, with a session and CSRF crumb for POST. Prints the body; fails on HTTP >= 400.
# A redirect is an error too: Stapler redirects index URLs without a trailing slash, and the
# redirect's empty body would pass for a valid answer. Needs jq on the runner host.
e2e_api() {
  local method="$1" path="$2" body="${3:-}" crumb
  local -a curl=(curl -sS --fail-with-body -L --max-redirs 0 -m 60
    -c /tmp/e2e-cookies -b /tmp/e2e-cookies -u "${E2E_USER}:${E2E_PASSWORD}")
  if [[ "$method" == "GET" ]]; then
    docker exec "$e2e_container" "${curl[@]}" "http://127.0.0.1:8080${path}"
    return
  fi
  crumb="$(docker exec "$e2e_container" "${curl[@]}" http://127.0.0.1:8080/crumbIssuer/api/json \
    | jq -r '"\(.crumbRequestField): \(.crumb)"')"
  printf '%s' "$body" | docker exec -i "$e2e_container" "${curl[@]}" -X "$method" \
    -H "$crumb" -H 'Content-Type: application/json' --data-binary @- \
    "http://127.0.0.1:8080${path}"
}
