#!/usr/bin/env bash
# Separate, long-lived JTM test Jenkins in Docker for trying out a branch by hand.
#
# Builds the plugin from the working tree inside a Maven container (no Java or
# Maven on the Docker host), and runs it in its own Jenkins container next to
# the manual Jenkins without touching it: own container, port, volume. Uses the
# image of the e2e tests (e2e/docker: same core, plugin dependencies, login).
# Rebuilding replaces only the plugin; data (runs, test cases) is kept.
#
#   scripts/test-jenkins.sh [--remote user@host] [up|down|reset|logs|status]
#
#   up      build the plugin, start or update the test Jenkins (default)
#   down    stop and remove the container, keep the data
#   reset   remove container and data
#   logs    follow the Jenkins log
#
# --remote: copies the working tree (committed + uncommitted changes of tracked
# files, no push needed) to the host via ssh and runs the command there, e.g.
#   scripts/test-jenkins.sh --remote root@192.168.188.29
#
# Env: JTM_TEST_PORT (8091), JTM_TEST_USER / JTM_TEST_PASSWORD (admin / admin),
#      JTM_TEST_MEMORY (1g), JTM_TEST_NAME (jtm-test-jenkins)
set -euo pipefail

readonly NAME="${JTM_TEST_NAME:-jtm-test-jenkins}"
readonly PORT="${JTM_TEST_PORT:-8091}"
readonly USER_ID="${JTM_TEST_USER:-admin}"
readonly PASSWORD="${JTM_TEST_PASSWORD:-admin}"
readonly MEMORY="${JTM_TEST_MEMORY:-1g}"
readonly VOLUME="${NAME}-home"
readonly M2_VOLUME="jtm-test-m2"
readonly MAVEN_IMAGE="${JTM_TEST_MAVEN_IMAGE:-maven:3.9-eclipse-temurin-21}"
readonly JENKINS_IMAGE="${JTM_E2E_JENKINS_IMAGE:-jenkins/jenkins:2.568.3-lts-jdk21}"
readonly REMOTE_DIR="/opt/jtm-test/src"

cd "$(dirname "$0")/.."

# ------------------------------------------------------------------ remote mode

if [[ "${1:-}" == "--remote" ]]; then
  host="${2:?--remote needs user@host}"
  shift 2
  # Working tree incl. uncommitted changes of tracked files (no stash entry is created)
  tree="$(git stash create 2>/dev/null || true)"
  tree="${tree:-HEAD}"
  echo "Copying $(git rev-parse --abbrev-ref HEAD) @ $(git rev-parse --short HEAD)$([[ "$tree" != HEAD ]] && echo ' + local changes') to ${host}:${REMOTE_DIR}"
  git archive --format=tar "$tree" \
    | ssh "$host" "rm -rf '${REMOTE_DIR}' && mkdir -p '${REMOTE_DIR}' && tar -x -C '${REMOTE_DIR}'"
  env_args=()
  for v in JTM_TEST_PORT JTM_TEST_USER JTM_TEST_PASSWORD JTM_TEST_MEMORY JTM_TEST_NAME JTM_TEST_MAVEN_IMAGE JTM_E2E_JENKINS_IMAGE; do
    [[ -n "${!v:-}" ]] && env_args+=("${v}=$(printf '%q' "${!v}")")
  done
  # -t: Ctrl+C also stops "logs" on the host
  exec ssh -t "$host" "cd '${REMOTE_DIR}' && ${env_args[*]:-} bash scripts/test-jenkins.sh $*"
fi

cmd="${1:-up}"

if ! docker info >/dev/null 2>&1; then
  echo "ERROR: docker is not usable by $(id -un) on $(hostname)." >&2
  exit 1
fi

exists() { docker container inspect "$NAME" >/dev/null 2>&1; }

case "$cmd" in
  down)
    docker rm -f "$NAME" >/dev/null 2>&1 && echo "Removed ${NAME} (data kept in volume ${VOLUME})." || echo "${NAME} is not running."
    exit 0 ;;
  reset)
    docker rm -f "$NAME" >/dev/null 2>&1 || true
    docker volume rm "$VOLUME" >/dev/null 2>&1 || true
    echo "Removed ${NAME} and its data."
    exit 0 ;;
  logs)
    exec docker logs -f --tail 200 "$NAME" ;;
  status)
    docker ps -a --filter "name=^${NAME}$" --format '{{.Names}}  {{.Status}}  {{.Ports}}'
    exit 0 ;;
  up) ;;
  *)
    echo "Unknown command: ${cmd} (up|down|reset|logs|status)" >&2
    exit 2 ;;
esac

# ------------------------------------------------------------------ 1. plugin build

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
echo "Building the plugin in ${MAVEN_IMAGE} …"
# Sources in via stdin, HPI out via stdout: no files owned by the container's root
# on the host. Only pom.xml + src (+ the 3D facility, built into the plugin by npm):
# the incrementals extension in .mvn needs a .git. Node and the npm cache live in
# the Maven volume, so only the first build downloads them.
tar --exclude=node_modules --exclude='dist*' -cf - pom.xml src prototypes/3d-facility \
  | docker run --rm -i -v "${M2_VOLUME}:/root/.m2" -e MAVEN_OPTS=-Xmx768m \
      -e npm_config_cache=/root/.m2/npm-cache "$MAVEN_IMAGE" sh -c '
      set -e
      mkdir /build && cd /build && tar -xf -
      mvn -B -q --no-transfer-progress package -DskipTests \
        -Dspotbugs.skip -Djacoco.skip -Dspotless.check.skip=true -Dcheckstyle.skip >&2
      cat target/*.hpi' > "${work}/jtm.jpi"
[[ -s "${work}/jtm.jpi" ]] || { echo "ERROR: plugin build produced no .hpi" >&2; exit 1; }
echo "Plugin built ($(du -h "${work}/jtm.jpi" | cut -f1))."

# ------------------------------------------------------------------ 2. Jenkins image
# Same tag computation as scripts/e2e-docker.sh: the image of the e2e runs is reused.

image_hash="$(
  {
    printf '%s\n' "$JENKINS_IMAGE"
    find e2e/docker -type f -print0 | sort -z | xargs -0 sha256sum
  } | sha256sum | cut -c1-16
)"
image="jtm-e2e-jenkins:${image_hash}"
if docker image inspect "$image" >/dev/null 2>&1; then
  echo "Using image ${image}"
else
  echo "Building ${image} from ${JENKINS_IMAGE}"
  docker build --pull --build-arg "JENKINS_IMAGE=${JENKINS_IMAGE}" -t "$image" e2e/docker
fi

host_ip="$(hostname -I 2>/dev/null | awk '{print $1}')"
url="http://${host_ip:-localhost}:${PORT}/"

# A container from an older image is replaced (data stays in the volume)
if exists && [[ "$(docker container inspect -f '{{.Config.Image}}' "$NAME")" != "$image" ]]; then
  echo "Image changed: recreating ${NAME} (data kept)."
  docker rm -f "$NAME" >/dev/null
fi

if ! exists; then
  docker create \
    --name "$NAME" \
    --label jtm-test=1 \
    --restart unless-stopped \
    --memory "$MEMORY" \
    -p "${PORT}:8080" \
    -v "${VOLUME}:/var/jenkins_home" \
    -e "JTM_E2E_USER=${USER_ID}" \
    -e "JTM_E2E_PASSWORD=${PASSWORD}" \
    -e "JTM_TEST_URL=${url}" \
    -e "JAVA_OPTS=-Djenkins.install.runSetupWizard=false -Xmx640m" \
    "$image" >/dev/null
  echo "Created ${NAME} on port ${PORT}."
fi

# ------------------------------------------------------------------ 3. plugin + URL into the container
# ".override": Jenkins' entrypoint copies these into JENKINS_HOME on every start,
# replacing the plugin of the previous build. The URL script runs after the e2e
# security script (which sets 127.0.0.1) and sets the address of this host.

cat > "${work}/zz-test-url.groovy.override" <<'GROOVY'
// test-jenkins.sh: Jenkins URL as seen from outside (links, API answers)
def url = System.getenv('JTM_TEST_URL')
if (url) jenkins.model.JenkinsLocationConfiguration.get().setUrl(url)
// Experimental features on in this test instance – once, so switching them off
// in Manage Jenkins → System sticks
def exp = jenkins.model.GlobalConfiguration.all().getDynamic('io.jenkins.plugins.jtm.ui.facility3d.JtmExperimentalConfiguration')
if (exp != null && !new File(jenkins.model.Jenkins.get().rootDir, exp.id + '.xml').exists()) exp.setFacility3d(true)
GROOVY
mkdir -p "${work}/plugins" "${work}/init.groovy.d"
mv "${work}/jtm.jpi" "${work}/plugins/jtm.jpi.override"
mv "${work}/zz-test-url.groovy.override" "${work}/init.groovy.d/"
tar -C "$work" --owner=1000 --group=1000 --mode=u=rwX,go=rX -cf - plugins init.groovy.d \
  | docker cp - "${NAME}:/usr/share/jenkins/ref/"

if [[ "$(docker container inspect -f '{{.State.Running}}' "$NAME")" == "true" ]]; then
  echo "Restarting ${NAME} with the new plugin …"
  docker restart "$NAME" >/dev/null
else
  docker start "$NAME" >/dev/null
fi

# ------------------------------------------------------------------ 4. wait

echo -n "Waiting for /jtm/ "
deadline=$((SECONDS + 600))
while :; do
  if [[ "$(docker container inspect -f '{{.State.Running}}' "$NAME")" != "true" ]]; then
    echo; echo "ERROR: Jenkins stopped during startup:" >&2
    docker logs --tail 80 "$NAME" >&2 || true
    exit 1
  fi
  code="$(docker exec "$NAME" curl -s -m 10 -o /dev/null -w '%{http_code}' \
    -u "${USER_ID}:${PASSWORD}" http://127.0.0.1:8080/jtm/ 2>/dev/null || true)"
  [[ "$code" == "200" ]] && break
  if ((SECONDS >= deadline)); then
    echo; echo "ERROR: /jtm/ not reachable within 600 s (last HTTP ${code:-none}):" >&2
    docker logs --tail 80 "$NAME" >&2 || true
    exit 1
  fi
  echo -n "."
  sleep 5
done
echo
echo "JTM test Jenkins is ready: ${url}jtm/   (login ${USER_ID} / ${PASSWORD})"
echo "Stop it when done (it shares the RAM with the e2e jobs): scripts/test-jenkins.sh --remote <host> down"
