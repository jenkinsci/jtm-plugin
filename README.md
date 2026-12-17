# Jenkins Test Management (JTM)

[![CI](https://github.com/jenkinsci/jtm-plugin/actions/workflows/ci.yml/badge.svg)](https://github.com/jenkinsci/jtm-plugin/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**Your test plan, test results and release quality — right where your builds already live: in Jenkins.**

No extra tool, no extra login, no extra license. JTM turns Jenkins into a simple, friendly test management tool for the whole team — testers, developers and product owners alike.

![JTM in action: write a test case, plan a test run, record results, and watch the dashboard update](docs/images/jtm-demo.gif)

---

## Why JTM?

Most teams keep test cases in spreadsheets, wikis or an expensive separate tool — and the actual test results end up somewhere else entirely. JTM brings both together:

- 📋 **Keep all test cases in one place** — write them with steps, tag them, group them by project, and find them again quickly.
- ✅ **Run tests and tick off results** — manually in the browser, step by step, or automatically from your pipeline.
- 🔁 **Reuse what you already have** — import test cases from CSV or JSON, and test results from JUnit XML.
- 📊 **See the quality at a glance** — a dashboard shows what passed, what failed, how things are trending and which tests are flaky.
- 🔍 **Find out why tests failed** — error, stack trace, test output, screenshots and logs per failed test; mark failures as analysed, note the cause with a link to the ticket, and handle all failures with the same error at once.
- 🕹️ **Walk through a test run in 3D** — every failed test is a station in a sci-fi test facility; investigate it there and the analysis lands in JTM.
- 🚦 **Stop bad releases automatically** — a quality gate fails the build if too many tests fail.
- 📄 **Share reports in one click** — export clean HTML or PDF reports, optionally with your own logo.
- 🔒 **Control who can do what** — view, execute, edit and admin rights per user or group.

## Who is it for?

| You are… | JTM helps you… |
|----------|----------------|
| **A tester / QA engineer** | Manage test cases, execute test runs step by step, record results and comments. |
| **A developer** | Push automated test results from your pipeline and see which test cases they cover. |
| **A team lead / product owner** | Check release readiness on the dashboard and hand out a PDF report — without asking anyone. |
| **A Jenkins admin** | Add test management with one plugin from the Jenkins plugin manager. Data stays on your own Jenkins server. |

## What it looks like

**Dashboard** — project scope, quality overview KPIs, and insights.

![JTM dashboard — quality overview](docs/images/dashboard-quality-overview.png)

**Charts and recent activity** — status mix, failure trend over time, recent test runs and their progress.

![JTM dashboard — status mix, trends, and runs](docs/images/dashboard-panels.png)

**Manual execution** — testers set a status and a comment per step; the result of the test case follows automatically.

![Executing the steps of a test case in a test run](docs/images/run-detail-steps.png)

**Failure analysis** — every failed test shows its error, and under *Details* the stack trace, output, screenshots and logs. Note the cause next to it; ticket links become clickable chips.

![Failure analysis in a test run: details with screenshots, stack trace and output, and a cause note with a linked ticket](docs/images/run-detail-analysis.png)

**3D test facility** — walk through a test run: step through the gate of a run, follow the corridor into the sector of a failed test, read its screenshot and error at the terminal, and write the cause. The note is saved in JTM. Then fly to the next failure, or open the map.

![The 3D test facility: from the run archive through the gate of run #88, across the hub and the main corridor into the UI Testing sector, to the terminal of a failed checkout test; its diagnostics with screenshot, a note with a ticket link, a flight to the next failure and the map](docs/images/facility3d-demo.gif)

**Reports** — one click turns a test run into an HTML or PDF document for release sign-off.

![Exported HTML test run report](docs/images/export-report.png)

## Get started in 3 steps

1. **Install the plugin** — in Jenkins go to **Manage Jenkins → Plugins → Available plugins**, search for **Test Management (JTM)**, tick it and click **Install**. Restart Jenkins if asked. ([More install options](#installation))
2. **Give your team access** — under **Manage Jenkins → Security**, grant the **JTM** permissions (View, Execute, Edit, Admin) to your users or groups.
3. **Open JTM** — click **JTM Testmanagement** in the Jenkins side panel (or go to `https://<your-jenkins>/jtm/`), create a project, and add your first test cases — or import existing ones from CSV.

That's it — your team can start testing. Hooking up your pipeline is optional and can come later.

> 💡 **Already have test cases in a spreadsheet?** Save them as CSV and [import them](#importing-test-cases). **Already running JUnit tests?** Add the [JUnit import](#import-junit-xml-results) as a post-build step and results flow in automatically.

## Is my data safe?

Yes. JTM stores everything as plain JSON files on your own Jenkins controller under `$JENKINS_HOME/jtm/`. Nothing is sent to external services, and your normal Jenkins backup covers it. Changes are recorded in an audit log.

---

# User guide

This guide describes every feature of JTM in detail. Use the table of contents to jump to what you need.

- [Core concepts](#core-concepts)
- [Installation](#installation)
- [Permissions](#permissions)
- [Projects](#projects)
- [Dashboard](#dashboard)
- [Test cases](#test-cases)
- [Importing test cases](#importing-test-cases) (CSV, JSON, XML)
- [Test runs](#test-runs)
- [Executing a test run manually](#executing-a-test-run-manually)
  - [Analysing failures](#analysing-failures)
- [3D test facility](#3d-test-facility)
- [Reports and exports](#reports-and-exports)
- [Automation: getting results from Jenkins jobs](#automation-getting-results-from-jenkins-jobs)
  - [Import JUnit XML results](#import-junit-xml-results)
  - [Pipeline step `publishJTMResults`](#pipeline-step-publishjtmresults) (JSON results file)
  - [Pipeline step `enforceQualityGate`](#pipeline-step-enforcequalitygate)
  - [Pipeline step `updateTestCase`](#pipeline-step-updatetestcase)
- [REST API](#rest-api)
- [Data storage and backup](#data-storage-and-backup)
- [FAQ and troubleshooting](#faq-and-troubleshooting)

## Core concepts

| Term | Meaning |
|------|---------|
| **Project** | A label (for example `Webshop` or `Mobile App`) that groups test cases and test runs. All lists and the dashboard can be filtered by project. |
| **Test case** | A single thing to verify: title, description, classification (type, priority, risk, lifecycle), tags and an optional list of **steps**. IDs look like `TC-0001`. |
| **Test step** | One action inside a test case with its expected result, e.g. *"Click 'Add to cart'" → "Cart counter increases by one"*. |
| **Test run** | One execution of a set of test cases — a manual test session or a pipeline build. IDs look like `RUN-0001`. |
| **Linked test cases** | The test cases planned for a run (its scope). They start as `PENDING` until someone records a result. |
| **Result** | The outcome of one test case in one run, with optional comment, assignee, duration, error message and per-step statuses. |
| **Analysis** | The triage of one failed or blocked result: *open* or *analysed*, plus a note on the cause (often with a ticket link). It never changes the result. |
| **Quality gate** | A set of rules (minimum pass rate, maximum failures, …) evaluated against a run; it can fail the Jenkins build. |

### Result statuses

| Status | Meaning | Counts as passed? |
|--------|---------|-------------------|
| `PASSED` | Works as expected. | ✅ |
| `FAILED` | Product defect found. | ❌ |
| `BLOCKED` | Could not be tested (environment down, dependency missing). | ❌ (makes a run `FAILED`) |
| `SKIPPED` | Deliberately not executed. | – |
| `FALSE_POSITIVE` | The test reported a problem, but it was a test issue, not a product issue. | ✅ |
| `PENDING` | Not executed yet. | – |

Steps use `NOT_RUN`, `PASSED`, `FAILED`, `BLOCKED` and `FALSE_POSITIVE`.

## Installation

JTM is published in the official Jenkins plugin repository under the ID **`jtm`** ([plugins.jenkins.io/jtm](https://plugins.jenkins.io/jtm/)).

**Requirements:** Jenkins **2.541.3** or newer.

**Option A — Plugin manager (recommended)**

1. **Manage Jenkins → Plugins → Available plugins**
2. Search for **Test Management (JTM)** (or `jtm`), tick it, click **Install**.
3. Restart Jenkins if the plugin manager asks for it.

Updates appear under **Manage Jenkins → Plugins → Updates** like for any other plugin.

**Option B — Configuration as code / Docker images**

```bash
jenkins-plugin-cli --plugins jtm
```

or add `jtm` to the `plugins.txt` of your Jenkins Docker image.

**Option C — Manual upload (air-gapped controllers, test builds)**

Download the `.hpi` from the plugin site (or [build it yourself](#build-the-plugin)) and upload it under **Manage Jenkins → Plugins → Advanced settings → Deploy Plugin**.

After installation, JTM appears as **JTM Testmanagement** in the Jenkins side panel and is reachable at `https://<your-jenkins>/jtm/`.

## Permissions

JTM adds a permission group **Test Management (JTM)** to Jenkins. Assign it under **Manage Jenkins → Security → Authorization** (for example with *Matrix-based security* or *Role-based strategy*). Each permission includes the ones below it.

| Permission | Allows |
|------------|--------|
| **JTM/Admin** | Everything below, plus [export branding](#branding-your-reports) (company logo). |
| **JTM/Edit** | Create, edit, import and delete test cases; create and delete projects; create test runs from the *New test run* page. |
| **JTM/Execute** | Record results and step statuses, record the analysis of failures, assign testers, link/unlink test cases to runs, delete runs, create runs and upload attachments via API. |
| **JTM/View** | See the dashboard, test cases, test runs (including screenshots and logs) and the 3D test facility, and export reports. |

Jenkins administrators (*Overall/Administer*) have all JTM permissions. Pipeline steps run with the permissions of the build (usually `SYSTEM`).

## Projects

Projects keep different products or teams apart. Every test case and test run can belong to one project (or to none).

- **Create a project:** on the dashboard, under *Scope & projects*, click **New project**, enter a name, **Create**. (JTM/Edit)
- **Switch project:** pick it in the *Project* dropdown on the dashboard, the test case list or the test run list. Choose **All projects** to see everything. JTM remembers your last choice per user.
- **Delete a project:** select it and click **Delete project**. This is only possible when no test case and no test run uses the project anymore — JTM tells you how many still do.

Test cases get their project in the create/edit form or via the `projectKey` column/field when importing. Test runs get it in the *New test run* form, via JUnit import or via the API.

## Dashboard

The dashboard (`/jtm/`) answers "how good is our release?" for the selected project.

![Full JTM dashboard](docs/images/dashboard-quality-overview.png)

| Widget | What it shows |
|--------|---------------|
| **Quality overview** | Number of test cases in the portfolio, overall pass rate, and the passed / failed / false positive / blocked / pending counts. The counts come from the **latest run of each Jenkins job** (manual runs count as their job name), so old runs do not distort the picture. |
| **Flaky signals** | How many test cases are currently considered flaky (see [flaky score](#flaky-score)). |
| **Status mix** | Donut chart of the same counts. |
| **Failed tests over time** | Number of failed tests per run, oldest → newest, up to 80 runs. |
| **Recent test runs** | The five newest runs with pass rate and status; *View all runs* opens the run list. |
| **Run progress** | Pick any run and see its passed / failed / blocked / pending numbers and pass rate. |
| **Duration (automated cases)** | Sum of the reported `durationMs` per run, counting only test cases of type `AUTOMATED`. |
| **Flaky tests** | The most unstable test cases with their score. |
| **Shortcuts** | Quick links to failed, blocked and manual test cases, and to the dashboard API. |

![Run progress widget](docs/images/run-progress.png)

## Test cases

### Finding test cases

**Test cases** in the side panel (`/jtm/testcases/`) lists the catalog of the selected project.

![Test case list](docs/images/testcases-list.png)

- **Search** matches ID, title and tags.
- **Type** and **Project** filters narrow the list; click **Apply filters** (changing the project reloads immediately).
- The **Flaky** column shows the [flaky score](#flaky-score); flaky cases also get a *FLAKY* badge next to the title.
- Click a title to open the test case, **Edit** to change it.
- Tick several rows (or the header checkbox to select all) and click **Delete selected** for bulk deletion. (JTM/Edit)

### Creating a test case

Click **New test case** (side panel or list header). Fill in at least a **title**; everything else is optional and can be refined later.

![New test case form](docs/images/new-test-case.png)

Add test steps with **+ Add** — each step has an *action* and an *expected result*. Empty step rows are ignored when saving. New test cases start with lifecycle `DRAFT` and get the next free ID (`TC-0001`, `TC-0002`, …).

### Test case fields

| Field | Values | Notes |
|-------|--------|-------|
| **Title** | text | Required. |
| **Type** | `MANUAL`, `AUTOMATED`, `EXPLORATORY`, `PERFORMANCE`, `SECURITY` | Default `MANUAL`. Only `AUTOMATED` cases are counted in the duration chart. |
| **Priority** | `CRITICAL`, `HIGH`, `MEDIUM`, `LOW` | Default `MEDIUM`. A failed `CRITICAL` case can fail the [quality gate](#pipeline-step-enforcequalitygate). |
| **Risk** | `HIGH`, `MEDIUM`, `LOW` | Default `MEDIUM`. |
| **Lifecycle** | `DRAFT`, `READY`, `BLOCKED`, `DEPRECATED` | Default `DRAFT`. Informational. |
| **Description** | text | What the test verifies. |
| **Preconditions** | text | What must be true before starting (edit form). |
| **Overall expected result** | text | Expected outcome of the whole case (edit form). |
| **Tags** | comma-separated | e.g. `login, smoke`. Searchable. |
| **Project** | project name | See [Projects](#projects). |
| **Requirement ID**, **Jira ticket** | text | For traceability (edit form). |
| **Steps** | list of action → expected result | Executed one by one in a test run. |

### Viewing and editing a test case

The detail page shows description, steps, all classification fields, the last execution (status, build, user), the flaky score, tags and audit information (who created and last modified it). Every change increases the **version** number.

![Test case detail](docs/images/testcase-detail.png)

**Edit test case** (or **Manage steps**) opens the full form with all fields from the table above. Steps can be added and removed there; empty step rows are ignored on save.

![Editing a test case](docs/images/testcase-edit.png)

**Delete** removes the test case (JTM/Edit). Results already stored in test runs remain in those runs.

### Flaky score

Every test case has a flaky score from 0 to 100. Whenever its last status **changes** (e.g. `PASSED` → `FAILED`, but not from `PENDING`), the score increases — by 8 for updates from `publishJTMResults` and `updateTestCase`, and by 5 for results recorded in the UI, by the JUnit import or via the REST API. The score does not decrease automatically. From a score of **40** the case is considered **flaky**: it is listed on the dashboard, marked in the test case list, and reported as a warning by the quality gate.

## Importing test cases

Bring existing test cases into JTM in one go: open **Test cases**, expand **Import test cases**, choose a file and click **Import**. (JTM/Edit)

![Import panel](docs/images/testcases-import.png)

Afterwards JTM reports how many test cases were **created** and how many were **skipped**.

General rules for all formats:

- Files must be **UTF-8** (a byte-order mark is fine — so "CSV UTF-8" from Excel works).
- Only **`title`** is required.
- If **`id`** is given and a test case with this ID already exists, the row is **skipped** — imports never overwrite existing test cases. Without `id`, JTM assigns the next free `TC-NNNN` ID.
- Enum values (`type`, `priority`, `risk`, `lifecycleStatus`) are case-insensitive. Unknown or empty values fall back to the defaults (`MANUAL`, `MEDIUM`, `MEDIUM`, `DRAFT`).
- The format is chosen by file extension: `.csv` → CSV, `.json` → JSON, `.xml` → JUnit XML, `.txt` → detected from the content (`{` = JSON, `<` = XML, otherwise CSV).

### CSV format

The first line is the header. Column names are case-insensitive and may appear in any order; unknown columns are ignored.

| Column | Required | Content |
|--------|----------|---------|
| `id` | no | Test case ID, e.g. `TC-001`. |
| `title` | **yes** | Title. |
| `description` | no | Description. |
| `type` | no | `MANUAL`, `AUTOMATED`, `EXPLORATORY`, `PERFORMANCE`, `SECURITY` |
| `priority` | no | `CRITICAL`, `HIGH`, `MEDIUM`, `LOW` |
| `risk` | no | `HIGH`, `MEDIUM`, `LOW` |
| `lifecycleStatus` | no | `DRAFT`, `READY`, `BLOCKED`, `DEPRECATED` |
| `projectKey` | no | Project name, e.g. `Webshop`. |
| `tags` | no | Tags separated by `;` (e.g. `login;smoke`). |
| `steps` | no | Steps separated by `\|`; each step is `action=>expected result`. |

Example (`webshop-testcases.csv`):

```csv
id,title,description,type,priority,risk,lifecycleStatus,projectKey,tags,steps
TC-001,Customer can log in with e-mail and password,Valid credentials open the dashboard,AUTOMATED,CRITICAL,HIGH,READY,Webshop,login;smoke,Open the login page=>Login form is shown|Enter valid e-mail and password=>Customer dashboard opens
TC-004,User can register a new account,Registration sends a confirmation e-mail,MANUAL,HIGH,MEDIUM,READY,Webshop,registration,Open the sign-up page=>Registration form is shown|Submit valid data=>Confirmation e-mail is sent|Click the link in the e-mail=>Account is activated
TC-009,Explore the new wishlist,Free exploration of the wishlist,EXPLORATORY,MEDIUM,MEDIUM,DRAFT,Webshop,wishlist,
```

CSV limitations to keep in mind:

- Use **commas** as separators (not semicolons — if Excel saves with `;`, change the list separator or use JSON).
- A value that contains a comma must be wrapped in double quotes: `"Enter name, e-mail and password"`. The quote characters themselves are removed and cannot be escaped, so avoid `"` inside texts.
- Each test case must be on **one line** (no line breaks inside a value).

A larger example lives in [e2e/fixtures/jtm-demo.csv](e2e/fixtures/jtm-demo.csv).

### JSON format

JSON is the most robust format — use it for texts with commas, quotes or line breaks.

```json
{
  "version": 1,
  "testCases": [
    {
      "id": "TC-101",
      "title": "Pay with credit card",
      "description": "Checkout with a test card creates an order.\nUses the payment sandbox.",
      "type": "AUTOMATED",
      "priority": "CRITICAL",
      "risk": "HIGH",
      "lifecycleStatus": "READY",
      "projectKey": "Webshop",
      "tags": ["checkout", "payment"],
      "steps": [
        { "action": "Proceed to checkout", "expectedResult": "Payment page is shown" },
        { "action": "Enter test card and confirm", "expectedResult": "Order confirmation is shown" }
      ]
    }
  ]
}
```

All fields except `title` are optional. A complete example is [e2e/fixtures/jtm-seed-import.json](e2e/fixtures/jtm-seed-import.json).

### XML (JUnit) format

Uploading a JUnit XML report on the import page creates one `AUTOMATED` test case per `<testcase>` — handy to register an existing automated suite in the catalog. The ID and title are taken from the testcase `name` if it looks like a JTM ID (`TC-…`), otherwise an ID `AUTO-<classname>_<name>` is generated (if that is longer than 80 characters, its end is kept and prefixed with a short hash of the full name). No results are recorded by this import; to record results use the [JUnit post-build step](#import-junit-xml-results).

## Test runs

A test run collects the results of one execution. Runs are created in three ways:

| Source | How |
|--------|-----|
| **Manual** | *New test run* page — for manual, exploratory or acceptance testing. |
| **JUnit XML** | The [JUnit import post-build step](#import-junit-xml-results) creates a run per build. |
| **Pipeline / API** | [`publishJTMResults`](#pipeline-step-publishjtmresults) or the [REST API](#rest-api). |

### Test run list

**Test runs** in the side panel (`/jtm/runs/`) shows the newest 20 runs of the selected project with job, build, branch, pass rate, passed/failed counts, run status and quality gate result.

![Test run list](docs/images/testruns-list.png)

Tick runs to **export** them together (HTML or PDF, see [multi-run export](#multi-run-export)) or to **delete** them.

### Creating a test run manually

Click **New test run** and fill in:

| Field | Notes |
|-------|-------|
| **Display name** | e.g. *Manual acceptance — Release 2.4.0*. Defaults to `<job name> #<build>`. |
| **Job name** / **Build #** | Free labels, e.g. `manual` / `24`. They group the run on the dashboard ("latest run per job"). |
| **Branch / ref** | Optional, e.g. `release/2.4`. |
| **Notes** | What was executed, environment, ticket links… |
| **Project** | Project of the run. |
| **Test cases in this run** | Tick the test cases to include. Filter by type and use *Select all visible* for large lists. |

![New test run form](docs/images/new-test-run.png)

The new run starts with status `PARTIAL`; all linked test cases are `PENDING`.

### Run status and pass rate

The **pass rate** is the share of `PASSED` + `FALSE_POSITIVE` results. If the run has linked test cases, it is calculated against **all linked cases** (so pending cases lower the pass rate); otherwise against all results.

The **run status** of manual runs is recalculated after every change:

| Status | When |
|--------|------|
| `FAILED` | At least one result is `FAILED` or `BLOCKED`. |
| `PARTIAL` | No failures, but some linked test cases are still `PENDING` (or the run has no results yet). |
| `PASSED` | All results are done and none failed or is blocked. |

Runs published by a pipeline are `PASSED` when there is no `FAILED` or `BLOCKED` result and at least one passed one, otherwise `FAILED`.

## Executing a test run manually

Open a run from the list or the dashboard. The header shows the status, job, branch and the KPIs (pass rate, passed, failed, false positive, blocked, pending).

![Run header with KPIs](docs/images/run-detail-summary.png)

Below, **Test cases in this run** lists every linked test case. For each one you can:

- **Set the result** with the status dropdown — it is saved immediately, no save button needed.
- **Assign** a Jenkins user who should execute it.
- Expand **Steps** to execute step by step: set a status and an optional comment for each step.
- Remove the test case from the run with **×**.

![Step-by-step execution](docs/images/run-detail-steps.png)

When you work with steps, the test case result follows them automatically:

| Step statuses | Resulting test case status |
|---------------|----------------------------|
| any step `FAILED` | `FAILED` |
| else any step `BLOCKED` | `BLOCKED` |
| else any step `NOT_RUN` | `PENDING` |
| else any step `FALSE_POSITIVE` | `FALSE_POSITIVE` |
| all steps `PASSED` | `PASSED` |

Test cases without steps get a **Case comment** field instead.

Recording a result also updates the test case's *last status* (shown in the catalog) and its [flaky score](#flaky-score).

**Add more test cases to this run** at the bottom links further test cases to the run later on. **Delete run** removes the run with all its results.

### Analysing failures

Every `FAILED` or `BLOCKED` result has an **Analysis**: a state (*open* / *analysed*) and a note for the cause. Writing a note marks the failure as analysed; everything is saved as you type, no save button. The analysis never changes the result itself. The header counts *Analysed* failures and *Distinct errors* (failures with exactly the same error message count once), so you see how many causes are left to look at.

![Failure analysis: error and details on the left, state and cause note with a ticket chip on the right](docs/images/run-detail-analysis.png)

- **Links in the note** – a ticket, chat thread or build URL in the note becomes a clickable chip under it, e.g. `https://jira.example.com/browse/PAY-123` → **PAY-123 ↗**, a GitHub/GitLab issue or pull/merge request → **#91 ↗**. Only `http(s)` links; they open in a new tab.
- **same error ×N** highlights all failures with the same error message; **apply to all** copies state and note (with its links) to them.
- **Copy analysis report** copies a Markdown summary of all failures, grouped by error, for a ticket or chat.
- **Details** below the error shows the stack trace, the test output and the screenshots and logs of the failure (from the [JUnit import](#import-junit-xml-results), [`publishJTMResults`](#pipeline-step-publishjtmresults) or the [REST API](#rest-api)). Screenshots open full size in a new tab; files are served sandboxed, so an uploaded file can never run as a page.
- The analysis is shared: everyone with *JTM/Execute* sees and edits the same state and note, in the run view and in the [3D test facility](#3d-test-facility).

## 3D test facility

The 3D test facility shows a test run as a building you walk through, like a small sci-fi game. Its real job is to make failed tests quick to investigate: the hub shows the run at a glance, every test area (project or suite) is a sector, and every failed test is a red station with its error on the screen. You open a failure, read its screenshot, stack trace and logs, write down the cause — and the analysis is saved in JTM, where the rest of the team sees it in the normal run view.

![The hub of a test run: run overview and sectors with failures, nearest first](docs/images/facility3d-hub.png)

**Open it:** every test run shows **Open in 3D**, and the test run list shows **3D archive** (all runs as gates; walk into one to enter it). Direct links: `/jtm/3d/` and `/jtm/runs/<id>/3d/`.

**Requirements:** a browser with WebGL 2 (current Chrome, Edge, Firefox or Safari) and keyboard and mouse. Reading needs *JTM/View*, saving the analysis *JTM/Execute*.

| | |
|---|---|
| ![Map of a run with open and analysed failures](docs/images/facility3d-map.png) | ![Diagnostics of a failed e2e test with screenshot and a cause note with a ticket link](docs/images/facility3d-diagnostics.png) |
| **Map (M)** — every failure as a marker; click one to fly there. | **Diagnostics (E)** — error, screenshot, stack trace and logs; the cause note with clickable ticket links. |

**Controls**

| Key | Action |
|-----|--------|
| Click | Enter (captures the mouse); **Esc** releases it and opens the menu |
| **W A S D** / arrow keys, mouse | Walk and look around (**Shift** to sprint) |
| **E** | Open the diagnostics of the station in front of you / close them |
| **N** | Go to the next open (not analysed) failure |
| **I** | Mark the failure as analysed (toggle); **Shift+I** marks it and goes to the next one |
| **C** | Write the cause in the diagnostics; links (`https://…`) become clickable chips |
| **M** | Map of the run |
| **H** | Back to the hub |
| **L** | Jump to the logs in the diagnostics |

In the diagnostics, *same error* lists the other failures with the same error message, and **apply to all** copies the analysis to them. *Copy triage report* in the menu (Esc) copies the Markdown report, *Open run in JTM* goes back to the normal run view.

![The run archive: the newest runs as gates](docs/images/facility3d-archive.png)

**How the analysis is saved:** every change is stored in the browser at once and sent to JTM in the background; changes of others appear within about 15 seconds. Without the *JTM/Execute* permission, or while Jenkins is unreachable, changes stay in the browser and the facility says so.

## Reports and exports

### Single run report

On a run's page click **Export HTML** or **Export PDF**. The report contains the run metadata (ID, job/build, project, start time), the execution summary and one row per test case with result, assignee, and the step-by-step evidence including step comments. It is a self-contained file you can attach to a release ticket or archive.

![Exported report](docs/images/export-report.png)

### Multi-run export

In the test run list, tick several runs, choose **HTML** or **PDF** and click **Export selected**. You get one flat table with all results of all selected runs, each row labelled with its run — useful for a release summary across several test sessions and pipeline builds.

### Branding your reports

JTM admins can add the company logo to all exports: **Branding…** on a run page, or `/jtm/exportBranding`. Upload a PNG, JPEG or GIF (max. 2 MB); SVG is supported in HTML exports only. The logo is stored in `$JENKINS_HOME/jtm/branding/` and can be removed again on the same page.

![Export branding page](docs/images/export-branding.png)

## Automation: getting results from Jenkins jobs

There are two ways to bring automated results into JTM:

| You have… | Use |
|-----------|-----|
| JUnit XML reports (Maven Surefire/Failsafe, Gradle, pytest `--junitxml`, Jest, Playwright, …) | [JUnit import post-build step](#import-junit-xml-results) |
| Your own result format, or you want release/environment metadata | Generate a small JSON file and use [`publishJTMResults`](#pipeline-step-publishjtmresults) |

Both can be followed by the [quality gate](#pipeline-step-enforcequalitygate).

### Import JUnit XML results

**Freestyle jobs:** *Configure → Post-build Actions → Add post-build action →* **JTM: Import JUnit results into test run**.

![JUnit import post-build step](docs/images/postbuild-junit-import.png)

| Field | Description |
|-------|-------------|
| **JUnit XML file** | Workspace-relative path, e.g. `target/surefire-reports/TEST-shop.xml`. Wildcards (`*`, `?`, `**`) are allowed; then **all** matching files are imported into the same run. |
| **Target run ID** | Optional. Add the results to an existing run (e.g. `RUN-0042`) instead of creating a new one. |
| **New run name** | Optional. Defaults to `JUnit Import — <job> #<build>`. |
| **Project scope** | Optional project for the import: used for the new run, for created test cases and for matching test cases by title. If empty, the `name` attribute of `<testsuite>` is used instead (see below). |
| **Create missing test cases** | Create an `AUTOMATED` test case for each result that does not match an existing one. |

All fields support build variables, e.g. `Regression ${BUILD_NUMBER}` or `reports/${BRANCH_NAME}/*.xml`.

**Pipeline jobs** use the same step via `step`:

```groovy
post {
  always {
    junit 'target/surefire-reports/*.xml'   // optional: the regular Jenkins JUnit report
    step([$class: 'JtmImportJUnitRecorder',
          junitFile: 'target/surefire-reports/*.xml',
          runId: '',
          runName: "Regression ${env.BUILD_NUMBER}",
          projectScope: 'Webshop',
          createMissingTestCases: true])
  }
}
```

#### What the XML must look like

Any standard JUnit XML works — a single `<testsuite>` or several inside `<testsuites>`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="Webshop" tests="4" failures="1" errors="0" skipped="1" time="4.2">
  <!-- name is a JTM id: the result is recorded for TC-005 -->
  <testcase classname="shop.CheckoutIT" name="TC-005" time="1.2">
    <failure message="cart total">Expected cart total 59.90 but was 0.00</failure>
  </testcase>
  <testcase classname="shop.CheckoutIT" name="TC-006" time="0.9"/>
  <!-- no JTM id: matched by title within the project, or created -->
  <testcase classname="shop.SearchIT" name="Search suggests products while typing" time="1.6"/>
  <testcase classname="shop.SearchIT" name="Search handles special characters" time="0.5">
    <skipped/>
  </testcase>
</testsuite>
```

How JTM reads it:

| XML | JTM |
|-----|-----|
| `<testcase>` with `<failure>` | `FAILED`; error message = text of `<failure>` up to the first stack frame (the `message` attribute if the text is empty), stack trace = the whole text |
| `<testcase>` with `<error>` | `BLOCKED`, error message and stack trace as for `<failure>` |
| `<system-out>` / `<system-err>` of a failed or blocked test | *Output* / *Error output* in the result details (the last 64 KB) |
| `[[ATTACHMENT\|path]]` lines in that output | screenshots and logs of the result (see below) |
| `<testcase>` with `<skipped/>` | `SKIPPED` |
| `<testcase>` without any of these | `PASSED` |
| `time` (seconds) | duration in ms |
| `name` | test case title (when a test case is created); `classname.name` if the same `name` occurs in several classes of the project (see below) |
| `name` of the enclosing `<testsuite>` | project of the created test cases and of the new run, **only if *Project scope* is empty** |

**Matching results to test cases:**

1. If the testcase `name` is a JTM ID (`TC-` followed by letters, digits, `.`, `_` or `-`, e.g. `TC-005`), the result belongs to exactly that test case. This is the most reliable way — make your test framework report the JTM ID as the test name (e.g. `@DisplayName("TC-005")` in JUnit 5).
2. Otherwise JTM looks for an existing test case with the **same title** (= testcase `name`, case-insensitive) **in the same project** (= *Project scope*, or testsuite `name` if empty) and reuses it. Re-running the same suite therefore does not create duplicates. If the same `name` occurs in several classes (e.g. `addsItem()` in `shop.CartIT` and `shop.WishlistIT`), the title is `classname.name` (`shop.CartIT.addsItem`), so each class keeps its own test case. Once a name has such titles in a project, later imports keep using `classname.name` for it, even if they contain only one of the classes.
3. Otherwise a new ID `TC-NNNN` is assigned. With *Create missing test cases* enabled, the test case is created; without it, the result is stored in the run only.

**Screenshots and logs of failures:** a line `[[ATTACHMENT|path]]` in the output of a failed test — written by Playwright's JUnit reporter and by the JUnit Attachments convention — makes JTM copy that file into the run. The path may be relative to the JUnit file, relative to the workspace, or absolute inside the workspace. Kept are images (`.png`, `.jpg`, `.gif`, `.webp`) and text logs (`.txt`, `.log`) inside the workspace, up to 10 MB per file, 10 per result and 100 MB per import; other files (e.g. `trace.zip`, videos) are skipped. The run page shows them under *Details* below the error, next to the stack trace and the output. They are stored under `$JENKINS_HOME/jtm/attachments/` and deleted with the run. For Playwright use `reporter: [['junit', { outputFile: 'results/junit.xml' }]]` and `use: { screenshot: 'only-on-failure' }`.

The build console shows a summary, e.g. `[JTM] importJUnit Imported 4 results from 2 file(s) into run RUN-0013 (created cases: 2, attachments: 3)`. If no file matches or a file is not valid XML, the build is marked **UNSTABLE** (the results of the other files are still imported).

### Pipeline step `publishJTMResults`

Reads a JSON results file from the workspace, creates a test run and updates the last status of the referenced test cases. Returns the new run ID.

```groovy
env.JTM_RUN_ID = publishJTMResults(resultsFile: 'build/jtm-results.json')
```

| Parameter | Default | Description |
|-----------|---------|-------------|
| `resultsFile` | — (required) | Workspace-relative path to the JSON file. |
| `updateTestCases` | `true` | Update *last status*, last build and flaky score of the test cases. |
| `createMissingTestCases` | `false` | Create an `AUTOMATED` test case titled `Auto: <id>` for unknown IDs. |
| `failOnParseError` | `false` | Fail the step if the file is missing or invalid (otherwise only a log message, returns `null`). |
| `projectScope` | — | Project of the run and of test cases created by `createMissingTestCases`. See [Project of the run](#project-of-the-run). |

#### Results file format

```json
{
  "runName": "Release candidate 2.4.0",
  "release": "2.4.0",
  "branch": "release/2.4",
  "commitId": "9f3c2a1",
  "environment": "staging",
  "projectScope": "Webshop",
  "results": [
    { "testCaseId": "TC-001", "status": "PASSED", "durationMs": 1840 },
    { "testCaseId": "TC-005", "status": "FAILED", "durationMs": 3120,
      "errorMessage": "Expected cart total 59.90 but was 0.00",
      "stackTrace": "java.lang.AssertionError: ...\n\tat shop.CheckoutIT...",
      "systemOut": "checkout started\ncart is empty",
      "attachments": ["screenshots/checkout-failed.png", "logs/server.log"] },
    { "testCaseId": "TC-008", "status": "SKIPPED", "comment": "Not on staging" }
  ]
}
```

| Field | Required | Description |
|-------|----------|-------------|
| `runName` | no | Display name. Default: `<job> #<build>`. |
| `release`, `environment`, `commitId` | no | Stored with the run. |
| `branch` | no | Default `unknown`. |
| `projectScope` | no | Project of the run, used when the step has no `projectScope` parameter. |
| `results[].testCaseId` | **yes** | JTM test case ID. Entries without it are ignored. |
| `results[].status` | **yes** | `PASSED`, `FAILED`, `BLOCKED`, `SKIPPED`, `FALSE_POSITIVE`, `PENDING` (case-insensitive). Unknown values are recorded as `FAILED`. |
| `results[].durationMs` | no | Duration in milliseconds. |
| `results[].comment`, `errorMessage`, `stackTrace` | no | Shown in the run. |
| `results[].systemOut`, `systemErr` | no | Output of the test, shown under *Details*; the last 64 KB are kept. |
| `results[].attachments` | no | Workspace paths of screenshots and logs, relative to the results file's folder or to the workspace (absolute paths must lie in the workspace). Same rules as the [JUnit import](#import-junit-xml-results): images and `.txt`/`.log` only, 10 MB per file, 10 per result, 100 MB per step. Missing or refused files are skipped with a line in the build log. |

Job name and build number are taken from the Jenkins build. Results for IDs that do not exist as test cases are still stored in the run.

#### Project of the run

The run is assigned to a project in this order:

1. the step parameter `projectScope`,
2. the field `projectScope` in the results file,
3. the project of the referenced test cases, if all of them that have a project share the same one.

Otherwise the run has no project and appears only when *All projects* is selected.

The console output summarises what happened:

![Pipeline console with publishJTMResults and enforceQualityGate](docs/images/pipeline-console.png)

### Pipeline step `enforceQualityGate`

Evaluates a run against your quality rules, stores the outcome on the run (column *Gate* in the run list) and — by default — fails the build if a rule is violated.

```groovy
enforceQualityGate(minPassRate: 95, maxFailures: 0, blockOnBlocked: true, blockOnCritical: true)
```

| Parameter | Default | Rule |
|-----------|---------|------|
| `runId` | see below | Run to evaluate. |
| `minPassRate` | `95` | Pass rate (0–100) must be at least this value. |
| `maxFailures` | `-1` | Maximum number of `FAILED` results; `-1` = unlimited. |
| `blockOnBlocked` | `false` | Any `BLOCKED` result violates the gate (otherwise only a warning). |
| `blockOnCritical` | `true` | A failed test case with priority `CRITICAL` violates the gate. |
| `blockOnFailure` | `true` | On violation, set the build to `FAILURE` and stop. With `false` the step only returns `false`. |

The run is chosen in this order: the `runId` parameter → the run published by `publishJTMResults` earlier in the same build → the environment variable `JTM_RUN_ID`. The step returns `true` (passed) or `false`. Flaky test cases in the run are reported as warnings.

### Pipeline step `updateTestCase`

Sets the last status of a single test case without creating a run — e.g. after a smoke test.

```groovy
updateTestCase(testCaseId: 'TC-001', status: 'PASSED', comment: 'Smoke test on staging')
```

| Parameter | Default | Description |
|-----------|---------|-------------|
| `testCaseId` | — (required) | Test case ID. |
| `status` | — (required) | `PENDING`, `PASSED`, `FAILED`, `BLOCKED`, `SKIPPED`, `FALSE_POSITIVE` (case-insensitive). |
| `comment` | — | Written to the build log. |
| `durationMs` | `-1` | Optional duration in milliseconds, written to the build log (`-1` = unset). |
| `failOnNotFound` | `false` | Fail the step if the test case does not exist. |

### Complete pipeline example

```groovy
pipeline {
  agent any
  stages {
    stage('Test') {
      steps {
        sh 'mvn verify'
        // write build/jtm-results.json from your test runner
      }
      post {
        always {
          script {
            env.JTM_RUN_ID = publishJTMResults(resultsFile: 'build/jtm-results.json')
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

All steps are also available in the Jenkins *Pipeline Syntax* snippet generator.

## REST API

All endpoints live under `https://<your-jenkins>/jtm/api/` and exchange JSON. Authenticate with a Jenkins user and **API token** (HTTP basic auth); with an API token no CSRF crumb is needed.

| Method | Endpoint | Permission | Description |
|--------|----------|------------|-------------|
| `GET` | `/jtm/api/testcases/` | View | List test cases. Query parameters: `page` (from 0), `pageSize` (default 50), `type`, `status`, `suite`, `q` (text). Returns `items`, `totalCount`, `page`, `totalPages`, `hasNext`, … |
| `GET` | `/jtm/api/testcase/{id}/` | View | One test case. |
| `POST` | `/jtm/api/testcases/create` | Edit | Create a test case (test case JSON, see below). Returns `201`. |
| `POST` | `/jtm/api/testcase/{id}/update` | Edit | Update a test case; fields missing from the body keep their current value. |
| `POST` | `/jtm/api/testcase/{id}/delete` | Edit | Delete a test case. |
| `POST` | `/jtm/api/testcase/{id}/status` | Execute | Set the last status of the test case `{id}`: `{"status": "PASSED", "buildNumber": 42}`. An `id` in the body is optional and must match the URL; the change is always recorded for the authenticated user. |
| `POST` | `/jtm/api/testruns` | Execute | Create or update (same `id`) a test run (test run JSON, see below). `/jtm/api/testruns/create` is an alias. |
| `POST` | `/jtm/api/testruns/{runId}/results/{testCaseId}/attachments` | Execute | Upload a screenshot or log for one result (multipart, field `file`). Adds to the result's files; `?replace=true` removes the earlier ones first. Returns `201` with `name`, `file`, `type` (`image`/`log`), `size`, `url`. |
| `GET` | `/jtm/api/dashboard/summary` | View | Status counts, pass rate, number of test cases, flaky tests, recent runs. |

Errors are returned as `{"error": true, "status": 404, "message": "…"}`.

Examples:

```bash
JENKINS=https://jenkins.example.com
AUTH="maria:<api-token>"

# Search test cases
curl -u "$AUTH" "$JENKINS/jtm/api/testcases/?q=login&type=AUTOMATED"

# Create a test case with steps
curl -u "$AUTH" -H 'Content-Type: application/json' -X POST "$JENKINS/jtm/api/testcases/create" -d '{
  "title": "Coupon code reduces the order total",
  "type": "MANUAL", "priority": "HIGH", "projectKey": "Webshop",
  "tags": ["checkout", "coupon"],
  "steps": [ { "orderIndex": 1, "action": "Apply coupon SAVE10", "expectedResult": "Total is reduced by 10 %" } ]
}'

# Create a test run with results
curl -u "$AUTH" -H 'Content-Type: application/json' -X POST "$JENKINS/jtm/api/testruns" -d '{
  "n": "Nightly regression #112",
  "jobName": "webshop-nightly", "buildNumber": 112,
  "branch": "main", "release": "2.4.0", "environment": "staging",
  "projectKey": "Webshop",
  "status": "FAILED",
  "linkedTestCaseIds": ["TC-001", "TC-005"],
  "results": [
    { "testCaseId": "TC-001", "status": "PASSED", "durationMs": 1840 },
    { "testCaseId": "TC-005", "status": "FAILED", "durationMs": 3120, "errorMessage": "Cart total is 0.00" }
  ]
}'

# Attach a screenshot to the failed result (the run must already contain TC-005)
curl -u "$AUTH" -X POST -F "file=@checkout-failed.png" \
  "$JENKINS/jtm/api/testruns/RUN-0042/results/TC-005/attachments"
```

Test run JSON fields: `id` (optional; new `RUN-NNNN` if omitted), `n` (display name), `jobName`, `buildNumber`, `branch`, `commitId`, `release`, `environment`, `projectKey`, `status` (`RUNNING`, `PASSED`, `FAILED`, `ABORTED`, `PARTIAL`), `startedAt`/`finishedAt` (ISO-8601), `notes`, `linkedTestCaseIds`, `results[]` (`testCaseId`, `status`, `durationMs`, `comment`, `errorMessage`, `stackTrace`, `systemOut`, `systemErr`, `assignedTo`, `stepStatuses`, `stepComments`). Output is cut to its last 64 KB. An `attachments` list in this JSON is ignored: files come only from the upload endpoint and the imports, and an update keeps the files already stored.

Uploads accept images (`.png`, `.jpg`, `.gif`, `.webp`) and text logs (`.txt`, `.log`), up to 10 MB per file and 10 per result; anything else returns `400`, an unknown run or result `404`.

Test case JSON fields (`id` is always assigned by JTM on create): `title`, `description`, `preconditions`, `expectedResult`, `type`, `priority`, `risk`, `lifecycleStatus`, `tags`, `projectKey`, `requirementId`, `jiraTicket`, `linkedJob`, `steps[]` (`orderIndex`, `action`, `expectedResult`).

## Data storage and backup

```
$JENKINS_HOME/jtm/
├── testcases/    TC-0001.json, …      one file per test case
├── suites/       SUITE-0001.json, …
├── runs/         RUN-0001.json, …     one file per test run incl. results
├── attachments/  <run>/<test case>/…  screenshots and logs of results (deleted with the run)
├── branding/     export logo
└── audit/        YYYY-MM/audit-YYYY-MM-DD.jsonl   who changed what, when
```

Everything is plain JSON — back it up together with `$JENKINS_HOME`, and inspect it with any text editor if needed.

## FAQ and troubleshooting

**The import says "0 created, N skipped".**
Test cases with these IDs already exist; imports never overwrite. Remove the `id` column/field to import them as new test cases, or edit the existing ones.

**The import fails with "invalid JSON/CSV/TXT format".**
Check the file extension (`.csv`, `.json`, `.xml`, `.txt`), UTF-8 encoding, comma separators and that each CSV row is on a single line. For complex texts use JSON.

**JUnit import creates duplicate test cases.**
Duplicates appear when the test name or the project (*Project scope*, or `<testsuite name>` if that is empty) changes between builds. Set *Project scope* and use JTM IDs (`TC-…`) as test names for a stable mapping.

**My pipeline run doesn't show up in the run list.**
Select *All projects*, or give the run a project: pass `projectScope:` to `publishJTMResults` (see [Project of the run](#project-of-the-run)).

**The quality gate fails with "No JTM run id found".**
Call `publishJTMResults` earlier in the same build, set `JTM_RUN_ID`, or pass `runId:` explicitly.

**There is no *Open in 3D* button, or `/jtm/3d/` answers 404.**
The plugin was built without the 3D test facility (`-Djtm3d.skip=true`). Build it without that flag.

**The 3D test facility stays black or says WebGL is missing.**
Use a current Chrome, Edge, Firefox or Safari with hardware acceleration switched on (Chrome: *Settings → System → Use graphics acceleration*). Remote desktops and some VMs have no WebGL.

**Screenshots of my e2e tests do not appear.**
Only `.png`, `.jpg`, `.gif`, `.webp` and `.txt`/`.log` files inside the build workspace are copied, up to 10 MB each and 10 per result; the build log names every skipped file. For the JUnit import the test output must contain `[[ATTACHMENT|path]]` lines (Playwright's JUnit reporter writes them).

**I can't see the JTM link / get "access denied".**
Ask your Jenkins admin for at least *JTM/View* (see [Permissions](#permissions)).

---

# Development

Everything below is for contributors who want to build, test or extend JTM.

## Requirements

- **Java 17+** and Maven 3.8+ (or use `./mvnw`)
- Jenkins **2.541.3** or compatible (see `pom.xml`)

## Build the plugin

```bash
mvn clean verify
# HPI: target/jtm.hpi
```

`mvn verify` runs SpotBugs from the Jenkins plugin parent and fails the build on findings (`spotbugs.failOnError=true`).

### Run Jenkins locally with the plugin

```bash
mvn hpi:run
# Open http://localhost:8080/jenkins/jtm/
```

More detail: **[BUILD.md](BUILD.md)**.

## Repository layout

| Path | Purpose |
|------|---------|
| `pom.xml`, `src/` | Jenkins plugin (Maven project at repository root, `.hpi` in `target/`) |
| `docs/images/` | README screenshots |
| `e2e/` | Playwright tests against a running Jenkins (optional CI) |
| `scripts/` | Helper scripts used by GitLab deploy jobs (optional) |

## End-to-end tests (`e2e/`)

Optional. The tests reset JTM data, so never point them at a Jenkins whose data you need.

With Docker, run them against a throw-away Jenkins that is created for the run and removed afterwards (this is what GitLab CI does):

```bash
mvn package
bash scripts/e2e-docker.sh   # report in e2e/playwright-report/, Jenkins log in e2e/jenkins.log
E2E_ARGS='tests/result-attachments.spec.ts' bash scripts/e2e-docker.sh   # only some tests
```

Against a running Jenkins with JTM installed:

```bash
cd e2e
npm ci
npx playwright test
```

Set `JENKINS_BASE_URL` (and optionally `JENKINS_USER` / `JENKINS_PASSWORD`) as in `e2e/playwright.config.ts`.

`tests/result-attachments.spec.ts` creates its own jobs (freestyle with a shell step, and a pipeline), so that Jenkins needs the plugins `workflow-basic-steps` and `workflow-durable-task-step` besides JTM's dependencies (see `e2e/docker/plugins.txt`).

### README demo GIF

`docs/images/jtm-demo.gif` is generated by [e2e/demo/record-demo.mjs](e2e/demo/record-demo.mjs). It creates a `Demo-Webshop` project with sample data, records the workflow, and assembles the GIF:

```bash
cd e2e
# JENKINS_BASE_URL, JENKINS_USER and JENKINS_TOKEN (API token) must be set
npm run demo:record
npm run demo:gif
npm run demo:cleanup   # removes the demo project, its test cases and runs
```

The pictures of the 3D test facility (`docs/images/facility3d-*.png`, `facility3d-demo.gif`) and `run-detail-analysis.png` come from [e2e/demo/record-3d.mjs](e2e/demo/record-3d.mjs). It needs the 3D test facility switched on and the large sample run in JTM:

```bash
cd prototypes/3d-facility
JTM_JENKINS=$JENKINS_BASE_URL JTM_AUTH=$JENKINS_USER:$JENKINS_TOKEN npm run seed-jtm   # run #88 with output, logs, screenshots
cd ../../e2e
npm run demo:record-3d   # renders on the GPU; JTM_3D_SOFTWARE=1 without one (slow, choppy GIF)
```

## Continuous integration

- **GitHub Actions:** [.github/workflows/ci.yml](.github/workflows/ci.yml) — `mvn verify` on a JDK matrix (21/25), plus optional Playwright smoke if Jenkins secrets are configured
- **GitLab CI:** [.gitlab-ci.yml](.gitlab-ci.yml) — build, Playwright against a throw-away Jenkins in Docker, deploy of the tested build to a manual test Jenkins, then open a PR from `main` to GitHub and enable auto-merge

To enable GitLab-to-GitHub publishing, add a masked/protected `GITHUB_TOKEN` CI/CD variable with `contents: write` and `pull_requests: write` access to `jenkinsci/jtm-plugin`. Enable GitHub auto-merge and require the desired CI checks on `main`; the PR will merge after those checks pass.

## Contributing

Ideas, bug reports and pull requests are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md). Security issues: see [SECURITY.md](SECURITY.md).

## License

[MIT](LICENSE) (see also `pom.xml`).

## Publishing metadata

**Repository:** [github.com/jenkinsci/jtm-plugin](https://github.com/jenkinsci/jtm-plugin)

`pom.xml` lists this repository as **home** (`<url>` and `<scm>`). If you fork to another GitHub org or user, update those entries and the CI badge above to match.
