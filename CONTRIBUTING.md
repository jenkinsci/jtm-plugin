# Contributing

Thanks for your interest in Jenkins Test Management (JTM).

## Development setup

The POM uses Jenkins **incrementals** versioning: `${revision}.${changelist}` (see `pom.xml`). Local builds resolve to **`1.999999-SNAPSHOT`** until you set a release changelist (see [CD of plugins](https://www.jenkins.io/doc/developer/publishing/releasing-cd/)).

1. JDK **17+**, **Maven 3.8+**
2. Clone the repository and build:

   ```bash
   mvn clean verify
   ```

3. For a local Jenkins with the plugin:

   ```bash
   mvn hpi:run
   ```

## Pull requests

- Open a PR against the default branch (`main`).
- Keep changes focused; match existing code style and naming.
- Ensure `mvn clean verify` passes (unit tests, integration tests, and SpotBugs).  
  SpotBugs is configured with `spotbugs.failOnError=true`, so new findings fail the build.

## Release notes and releases

Releases are published by the [CD workflow](.github/workflows/cd.yaml) and only when a maintainer starts one; merging a pull request does not release. The release notes are drafted from the titles of the merged pull requests, grouped by their labels: `breaking`, `removed`, `deprecated`, `enhancement`, `bug`, `localization`, `developer`, `documentation`, `dependencies`, `test`, `chore`, or `skip-changelog` to leave a change out. Use a pull request title that tells users what changed.

Changes developed in the GitLab mirror reach GitHub through `scripts/publish-github-pr.sh`. There the category comes from the trailer `Changelog: <category>` at the end of the merge commit message, and the first line of the merge commit's description becomes the title. Before a release, `scripts/e2e-upgrade-docker.sh` checks that data written by the previous release survives the update.

## Project metadata

The canonical repo is [jenkinsci/jtm-plugin](https://github.com/jenkinsci/jtm-plugin). Forks should update `pom.xml` (`<url>`, `<scm>`) and the CI badge in [README.md](README.md).

## Security

See [SECURITY.md](SECURITY.md). Jenkins plugins follow the project-wide process: report via the **SECURITY** project in [Jenkins Jira](https://issues.jenkins.io/) (details on [jenkins.io/security](https://www.jenkins.io/security/)), not via public GitHub issues.
