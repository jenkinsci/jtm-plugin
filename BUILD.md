# Jenkins Test Management (JTM) — Build Instructions

## Prerequisites
- Java 17 or higher: `java -version`
- Maven 3.8+: `mvn -version` (optional: use `./mvnw` from the repository root)
- Network access to repo.jenkins-ci.org

## Quick Build

```bash
# Build the plugin (skip tests for speed)
mvn clean package -DskipTests

# Output: target/jtm.hpi  (~2 MB)
```

The build also bundles the experimental 3D test facility (`prototypes/3d-facility`,
via `frontend-maven-plugin`; Node is downloaded into `target/` and cached in
`~/.m2`) and runs its unit tests (Vitest) with the Java tests; `-DskipTests` skips both.
`-Djtm3d.skip=true` leaves it out; `/jtm/3d/` then answers 404. The browser smoke test of
the facility (`npm run smoke` in `prototypes/3d-facility`) runs as the GitLab job `smoke-3d`.

## Experimental: 3D Test Facility

Off by default. Switch on in *Manage Jenkins → System → JTM – experimental
features → 3D test facility*. There is no button; open it by link:

- `/jtm/3d/` – run archive
- `/jtm/runs/<id>/3d/` – straight into one run

Needs the *View* permission of JTM and WebGL in the browser. The analysis set
there is the same as in the run view. See `prototypes/3d-facility/README.md`.

## Run Locally

```bash
# Start Jenkins with JTM pre-installed on http://localhost:8080
mvn hpi:run
# Then visit: http://localhost:8080/jenkins/jtm/   (port busy? add -Dport=8099)
```

## Try a Branch on the Test VM (Docker)

`scripts/test-jenkins.sh` runs a separate, long-lived Jenkins with the plugin of
your working tree on a Docker host – next to the manual Jenkins there, without
touching it (own container `jtm-test-jenkins`, port 8091, own volume). The plugin
is built in a Maven container on the host; no push, Java or Maven needed locally.

```bash
scripts/test-jenkins.sh --remote root@192.168.188.29          # build + start / update (~40 s; first run ~10 min)
# → http://192.168.188.29:8091/jtm/   login admin / admin
scripts/test-jenkins.sh --remote root@192.168.188.29 logs     # follow the log
scripts/test-jenkins.sh --remote root@192.168.188.29 down     # stop, keep data (frees RAM for e2e jobs)
scripts/test-jenkins.sh --remote root@192.168.188.29 reset    # stop and delete its data
```

Updating keeps the data (runs, test cases) and replaces only the plugin. The 3D
test facility is switched on in this instance on its first start
(`…:8091/jtm/runs/<id>/3d/`); switching it off in *Manage Jenkins* sticks. Uses the
image of the e2e tests (`e2e/docker`), so the core version matches the manual
Jenkins. Options: `JTM_TEST_PORT`, `JTM_TEST_USER` / `JTM_TEST_PASSWORD`,
`JTM_TEST_MEMORY` (1g).

## Run Tests

```bash
# Full build with integration tests (requires Jenkins test harness download ~5 min first run)
mvn clean test
```

## Install in Production Jenkins

Released versions are installed from the Jenkins update center: **Manage Jenkins → Plugins → Available plugins → Test Management (JTM)** (plugin ID `jtm`). See the [README](README.md#installation).

To install a self-built snapshot instead:

1. Build: `mvn clean package -DskipTests`
2. Open Jenkins → Manage Jenkins → Plugins → Advanced → Deploy Plugin
3. Upload: `target/jtm.hpi`
4. Restart Jenkins when prompted
5. Navigate to: `https://your-jenkins/jtm/`

## Configure Permissions

Jenkins → Manage Jenkins → Security → Authorization (Matrix-based security):
- Add rows for each user/group
- Add columns: `JTM/View`, `JTM/Execute`, `JTM/Edit`, `JTM/Admin`

## Pipeline Usage

```groovy
pipeline {
  agent any
  stages {
    stage('Test') {
      steps {
        sh 'mvn test'
        // Generate jtm-results.json from your test runner
      }
      post {
        always {
          script {
            env.JTM_RUN_ID = publishJTMResults(
              resultsFile: 'build/jtm-results.json',
              updateTestCases: true
            )
          }
        }
      }
    }
    stage('Quality Gate') {
      steps {
        enforceQualityGate(minPassRate: 95, blockOnCritical: true)
      }
    }
  }
}
```

## File Layout After Build

```
target/
├── jtm.hpi    ← Upload this to Jenkins
└── classes/                       ← Compiled class files
```

## Data Storage

After installation, test data is stored at:
```
$JENKINS_HOME/jtm/
├── testcases/    TC-0001.json, TC-0002.json, ...
├── suites/       SUITE-0001.json, ...
├── runs/         RUN-0001.json, ...
└── audit/        2024-01/audit-2024-01-15.jsonl
```
