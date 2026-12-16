# JTM 3D Mode – Test Facility (experimental prototype)

A standalone, browser-based first-person "test facility" for investigating
failed tests. **This is an experiment.** It is not part of the JTM plugin build,
needs no Jenkins and talks to no server. Test data comes from local JSON files
behind a data-source interface that a JTM REST adapter can replace later.

> Guiding principle: it should feel like a small sci-fi game, but its real job
> is to make failed tests fast and pleasant to investigate.

## Quick start

```bash
cd prototypes/3d-facility
npm install
npm run dev          # http://localhost:5173
```

| Command             | Purpose                                 |
|---------------------|-----------------------------------------|
| `npm run dev`       | Dev server with hot reload              |
| `npm run build`     | Type-check + production build → `dist/` |
| `npm run build:plugin` | Build for the JTM plugin (no sample data) → `$JTM3D_OUT_DIR`; run by the plugin's Maven build |
| `npm run preview`   | Serve the production build              |
| `npm test`          | Unit tests (Vitest)                     |
| `npm run smoke`     | Build + end-to-end smoke test in headless Chromium (`SMOKE_SHOTS=dir` saves screenshots) |
| `npm run typecheck` | TypeScript only                         |
| `npm run sample-data` | Regenerate the sample run archive and log files |
| `npm run seed-jtm`  | Copy sample runs (default #88) with their test cases into a JTM (see *Data and team triage from JTM*) |
| `npm run e2e-jtm`   | End-to-end check against a real JTM: 3D → run view → 3D (see the script header) |

Requires Node ≥ 20 and a WebGL2-capable browser (Chrome, Edge or Firefox are current).

### Controls

| Key           | Action                                       |
|---------------|----------------------------------------------|
| Click         | Enter the facility (captures the mouse)      |
| Walk into a gate | Enter that test run (run archive) / return to the archive (hub) |
| W A S D / ↑↓  | Move (physical keys, so QWERTZ works as well) |
| Mouse         | Look around                                  |
| ← →           | Turn (alternative to the mouse, see note below); switch screenshots in diagnostics |
| Shift         | Sprint                                       |
| E             | Interact / close the diagnostics view        |
| N             | Next open (not investigated) failure: teleport there; in diagnostics: show it directly |
| I             | Mark as **I**nvestigated (toggle) – in diagnostics or while looking at a station |
| ⇧I            | Mark and go straight to the next open failure |
| C             | Diagnostics: write the cause / note of a failure (Esc or Ctrl+Enter leaves the field) |
| M             | Map of the current run (click a marker to go there, Enter = next open failure) |
| H             | Back to the central hub                      |
| L             | Diagnostics: jump to the logs               |
| ↑ ↓ Enter     | Run archive / result lists: select and open  |
| Esc           | Close enlarged screenshot → close diagnostics / run list → release the mouse (pause menu, with "Back to run archive") |

> **Laptop touchpads:** many desktops (GNOME: *Settings → Mouse & Touchpad →
> Disable while typing*) switch the touchpad off while a key is held. You then
> cannot walk and look around at the same time, and the browser gets no input
> it could work around. Use ← → to turn, or switch the setting off
> (`gsettings set org.gnome.desktop.peripherals.touchpad disable-while-typing false`).

## Technical assessment

**Three.js + TypeScript + Vite is a good fit.** Reasoning:

- The scene is small (rooms, terminals, a few dozen meshes). It needs good
  lighting, materials and a reliable first-person camera, and no physics or
  networking. That is exactly what Three.js does well, at about 140 kB gzipped.
- A full engine (Babylon.js, PlayCanvas) brings its own UI, physics and asset
  pipeline. That is more than we need, and those engines are harder to embed in
  a Jenkins page later. Unity/Godot WebGL exports are much heavier and have
  slow cold starts, which is wrong for a tool you open between two builds.
- **The UI stays HTML/CSS.** Diagnostics content (stack traces, logs,
  expected/actual) must be selectable, scrollable and crisp. In-world text
  (canvas textures) is used only for short "at a glance" labels.
- Vite gives instant reloads, which matters for the many small iterations
  this project is meant to go through.

**Risks / open questions identified so far**

- *Pointer lock quirks*: browsers require a user gesture to capture the mouse,
  and Esc always releases it (the page can't intercept that). Chromium also
  reports a bogus jump on the first mouse event after locking. Both are handled.
  See *Decisions*.
- *Scale*: hundreds of failures cannot each be a hand-placed room. Iteration 3/4
  must generate sectors and stations procedurally from groups.
- *Efficiency vs. walking*: walking must stay optional. "Jump to next failure"
  (N) and the map (M) are core features, not extras.

## Structure of the world

```
Run Archive (entry level)                 Test Run (one per run)
                                                 ┌─────┐
┌──[◊]─[◊]─[◊]─[◊]─[◊]──┐               ┌────────┤  s  ├────────┐  one sector per test group,
│  gates: 5 newest runs │               │ sector ▭  p  ▭ sector │  most failures nearest the hub
│ [console] all runs,   ╞═ door: next   ├────────┤  i  ├────────┤
│  search + filter      │  5 older runs │ sector ▭  n  ▭ sector │  sector: failure stations along
└───────────────────────┘ ── a gate ──▶ └────────┤  e  ├────────┘  an aisle, console + LED rack
                          ◀── portal ──   ┌──────┘ ▭▭  └──────┐
                                          │ [index] CENTRAL HUB │  status wall, run index console
                                          └────────[◊]──────────┘
```

The run archive is a level of its own: a test run is chosen there, not
preloaded. The five most recent runs are gates you can walk through (one step
to the run you usually want). A door in the east wall leads to a further
corridor with the next five older runs (runs 6–10, then 11–15, …), a door in
its west wall back to the newer ones; each corridor is built on its own, so the
cost stays the same for any number of runs. Back from a run, you arrive in front
of its gate in its corridor. The console opens a searchable list of all runs,
so no run is more than one list away.

Inside a run, each test group (suite) is a **sector**. Only failures get a
station of their own; passed / skipped / pending results are aggregated into an
LED rack (one LED per result) and the sector console's list. That keeps the
world small even for hundreds of results: a run with 227 results and 22
failures has 8 sectors and 22 stations. The *run index* console in the hub
lists every result of the run (pre-filtered to failures) and opens any of them
directly, so no test is more than one list away.

## Architecture

```
src/
  main.ts                  glue: data source → levels → UI, app state machine, level switching
  core/Engine.ts           renderer, scene, camera, bloom post-processing, frame loop
  core/Input.ts            keyboard state, mouse delta, pointer lock
  player/PlayerController  first-person walker (accel/damping, head bob, key turning)
  data/model.ts            data types (mirror JTM domain)
  data/DataSource.ts       TestDataSource interface + LocalJsonSource
  levels/LobbyLevel.ts     run archive: gates + console (knows run summaries)
  levels/runLayout.ts      pure layout planning: sectors, stations, consoles (unit tested)
  levels/RunLevel.ts       one run: turns the plan into geometry (hub, spine, sectors, LED racks)
  world/Level.ts           Level interface + LevelBuilder (walls, doorways, rooms, triggers)
  world/CollisionWorld.ts  2D circle-vs-rectangle collision (pure TS, unit tested)
  world/Door.ts, Portal.ts sliding doors, walk-in gates
  world/Terminal.ts        station: console, holo sign, floor ring, highlight
  world/Sign.ts            canvas-texture signage
  world/textures.ts        procedural floor/wall/ceiling textures + UV scaling
  world/materials.ts       shared materials and status colours
  interaction/             raycast "what am I looking at", Interactable tagging + highlight
  ui/                      HTML: HUD, diagnostics, log viewer, run selector, result list, pause screen, fader
public/data/runs/          sample run archive (index.json + one file per run), generated
public/attachments/        sample screenshots and log files
scripts/                   sample-data generator (+ template), smoke test
```

Rules:

- `world/` knows nothing about tests. A station takes a headline, a few lines
  and a colour; a portal takes a colour, a sign and a callback.
- `levels/` turns data into worlds (data + world, no UI). It reports user
  intent through callbacks (`openResult`, `enterRun`, …).
- `ui/` knows test data but nothing about Three.js.
- `data/` has no dependencies. Only `main.ts` combines levels and UI.

### Data model and JTM alignment

`data/model.ts` mirrors `io.jenkins.plugins.jtm.core.domain.TestRun` /
`TestCaseResult` (same field names: `buildNumber`, `jobName`, `status`,
`durationMs`, `errorMessage`, `stackTrace`, `attachmentUrl`, and the same
enum values). The 3D view also needs fields JTM does not have yet: `name`,
`group`, `summary`, `expected`, `actual`, `log` and `history`. These are
optional and marked *3D extension*. A later JTM REST adapter only has to map
`TestCase.title` → `name`, suite → `group`, and fill the extensions where
available.

The data source has three async calls: `listRuns()` (summaries for the archive),
`loadRun(id)` and `loadText(url)` (log files, loaded only when the tab is opened).
JTM today has no GET list endpoint for runs (`/jtm/api/dashboard/summary` returns
only the recent ones). The full archive needs one; see *Next steps*.

Screenshots: `screenshotsOf()` combines `attachments` of type `image` with
JTM's existing `attachmentUrl` (if it points to an image). So a JTM result with
a single screenshot link already works without any extension. Log files are
`attachments` of type `log`; the inline `log` field is shown as "Test output".

Triage state (`NOT_INVESTIGATED / INVESTIGATED`) is a separate type and never
changes the result `status`. There is no "resolved" (D35); a stored or received
`RESOLVED` from before iteration 10 reads as investigated.

### Data and team triage from JTM

Without configuration the facility shows the bundled sample runs, and triage
and notes stay in the browser (localStorage). With `?jtm=<JTM root>` (or
`VITE_JTM_URL` at build time) it **reads the runs from JTM** and shares the
triage with the JTM run view: same state, same note, both directions
(`&data=sample` keeps the sample runs and syncs only the triage). This needs
the plugin branch `feature/result-triage`, which adds

| Endpoint | Purpose |
|---|---|
| `GET  /jtm/runs/json?limit=200` | Run summaries with result counts, newest first (`TEST_VIEW`) |
| `GET  /jtm/runs/{id}/json` | A run with its results: test case title, group, history of the same job, analysis (`TEST_VIEW`) |
| `GET  /jtm/runs/{id}/triage` | State, note, user and time of every failure of a run (`TEST_VIEW`) |
| `POST /jtm/runs/{id}/setTriage` | `testCaseId` + `triageState` and/or `triageNote` (`TEST_EXECUTE`, audited); never changes the status |
| `POST /jtm/runs/{id}/setTriageSameError` | `testCaseId`: its state + note on every failure with the same error (`TEST_EXECUTE`, audited) |
| `GET  /jtm/runs/{id}/triageReport` | Markdown report grouped by error (`TEST_VIEW`; `?download=1` as file) |

Mapping (`JtmDataSource` in `data/DataSource.ts`): name = test case title;
sector = the test case's suite, else its project (a JUnit import stores the
`<testsuite>` there, usually the class; shown as simple class name), else
"Tests"; history = results in the previous 5 runs of the same job. JTM has no
logs, screenshots per step or expected/actual yet: those panels stay empty
(`attachmentUrl` is shown if it is an image).

How the facility syncs (`data/triageSync.ts`):

- Every local change goes into an **outbox** (localStorage) and is sent in
  order. Offline or Jenkins down: the HUD shows `JTM offline · n pending`; it
  retries (2 s … 60 s) and when the browser is back online, also after a reload.
- Entering a run and every 15 s inside it, the server state is **pulled**. The
  server wins, except for tests with unsent local changes. Changes by others
  show up in the world and as a toast ("TC-311 → investigated · by alice").
- Analysis made before JTM was connected is sent to JTM instead of being lost.
- A change JTM refuses (unknown test, no permission) stays local and is
  reported in the HUD.

`JTM_JENKINS` is the Jenkins URL **including the context path** (default
`http://localhost:8080/jenkins`, as `hpi:run` starts it). The facility always
uses `?jtm=/jenkins/jtm`; the Vite proxy maps `/jenkins` to that URL.

**On a separate test Jenkins in Docker** (test VM) – no local Java build, the
manual Jenkins there is not touched. From the plugin repository on branch
`feature/result-triage` (no push needed, local changes are included):

```bash
scripts/test-jenkins.sh --remote root@192.168.188.29        # build + start/update, ~40 s
scripts/test-jenkins.sh --remote root@192.168.188.29 down   # stop when done (RAM)
```

It builds the plugin in a Maven container on the VM and runs it in its own
Jenkins (`http://192.168.188.29:8091/jtm/`, login `admin` / `admin`). Then,
from `prototypes/3d-facility` on your machine:

```bash
export JTM_JENKINS=http://192.168.188.29:8091 JTM_AUTH=admin:admin
npm run seed-jtm     # optional: sample run #88 (+ test cases) into an empty JTM
npm run dev          # open http://localhost:5173/?jtm=/jenkins/jtm
npm run e2e-jtm      # optional: checks 3D → run view → 3D automatically
```

Then mark failures in 3D and open
`$JTM_JENKINS/jtm/runs/shop-platform-nightly-full-88/`: the *Analysis* column
shows the same state and notes, and edits there reach the facility within
15 s. `npm run e2e-jtm` checks both directions automatically.

**Local Jenkins** instead: `git switch feature/result-triage && ./mvnw hpi:run`
(port 8080 busy? add `-Dport=8099` and set
`JTM_JENKINS=http://localhost:8099/jenkins`), then steps 3 without `JTM_AUTH`.

## Decisions

| # | Decision | Why |
|---|----------|-----|
| D1 | Three.js, TypeScript, Vite | See assessment above. Small, embeddable, fast iteration. |
| D2 | No physics engine. Custom 2D collision (circle vs. axis-aligned rectangles) on the floor plane | The player never jumps and the facility is axis-aligned. This is exact, deterministic, sub-stepped against tunnelling, gives natural wall-sliding, and is unit-testable. Revisit if we need ramps/stairs or rotated props. |
| D3 | Own look controls instead of `PointerLockControls` | Needed to filter Chromium's bogus first-move delta and to control sensitivity and pitch clamp. About 20 lines. |
| D4 | Diagnostics as HTML overlay, mouse released while open | Readability and text selection come first. Closing with E or a click re-captures the mouse right away. Closing with Esc goes to the pause screen, because browsers do not allow Esc to re-capture the mouse. |
| D5 | Procedural geometry, no GLTF assets yet | Keeps iteration 1 dependency-free. GLTF/GLB can be added for props in iteration 2 without changing the architecture. |
| D6 | No shadows, few point lights, shared materials | Performance headroom for later (bloom, more stations). |
| D7 | Prototype lives in `prototypes/3d-facility`, outside the Maven build | Experimental, must not affect the plugin release. |
| D8 | Run archive as its own level; gates for the newest runs + list for all | Walking stays a shortcut for the common case; the list keeps the archive usable with hundreds of runs. |
| D9 | Levels are rebuilt on every switch and fully disposed (shared materials excepted) | Simple and leak-free. A level builds in a few ms; a 0.25 s fade hides it. |
| D10 | Procedural canvas textures + bump maps instead of downloaded PBR textures | No assets, no licences, tiny bundle. One shared material per surface; UVs are scaled to world size so tiles fit any wall. |
| D11 | Bloom (UnrealBloomPass, threshold 0.82) | Makes status light the most visible thing in the scene. Only bright emissives bloom, so text stays sharp. |
| D12 | Doors open by proximity, no key press | Doors are atmosphere; they must never cost the user an action. |
| D13 | Log viewer opens on the first error line | Usually the reason you open a log. Capped at the last 5000 lines to keep the DOM fast. |
| D14 | Sample data generated from one hand-written template | Consistent history across 13 runs (same failure details, real per-test history) without hand-editing 13 files. |
| D15 | Sectors per group along a central spine, sorted by failures | The sectors you need are next to the hub; adding groups only makes the spine longer. Layout is a pure function (`planRunLayout`), unit tested for overlaps and placement. |
| D16 | Stations only for failures (max. 24 per sector), everything else aggregated | A station per result would not scale (hundreds of meshes and textures) and adds no information for passed tests. Overflow failures stay reachable via the sector list. |
| D17 | No light source per station; emissive + bloom instead | Forward rendering cost grows with every point light for every pixel. Lights per level are now hub 2 + spine 1/12 m + 1–2 per sector. |
| D18 | Diagnostics opened from a list return to that list | Working through many failures: list → details → Esc → next, without walking. |
| D19 | Esc closing a dialog → small "click to continue" hint instead of the pause screen | Browsers do not let Esc re-capture the mouse (no user gesture). The world and HUD stay visible; one click continues. |
| D20 | `Level.locate(id)` for every station / console | Smoke tests use it; it is the basis for "jump to next failure" (N). |
| D21 | Sector door signage: blade sign (2.2–2.8 m, sticks out of the corridor wall) + door panel at eye level, instead of a sign above the door | The sign above the 2.8 m door hung at ~3.5 m: you had to look up when standing in front of it. Blade signs (as in stations and hospitals) are read from far down the corridor in both directions, the panel when you stand at the door. Two back-to-back one-sided planes, so text is never mirrored. |
| D22 | Triage state stored separately from the result (`TriageStore`, localStorage `jtm3d.triage.v1`, per run + test case) | The brief: triage never changes the test result. The store interface (get / set / onChange) is small enough for a JTM-backed implementation shared by a team. |
| D23 | N follows a fixed route (nearest sector first, along the aisle, then list-only failures) and continues after the last failure you looked at | Predictable: N walks the facility like a person would, without backtracking. Wraps around; skips investigated / resolved. Pure function `nextOpen`, unit tested. |
| D24 | N / map / H move by teleport with a short fade, not by walking | Efficiency beats atmosphere. Walking stays available for orientation. |
| D26 | Free-text cause note per failure, stored with the triage state; writing one marks an open failure as investigated | A note is the result of an investigation, so the extra click is saved. The note stays when the state is reset (knowledge is not thrown away). Saved on every keystroke, no save button. |
| D27 | "Same error" = identical error message (whitespace normalised), no fuzzy matching | Wrongly merged causes cost more than a missed group. Strict matching still finds 8 of 22 repeats in #88. Easy to explain to users. |
| D28 | "mark all" copies the state **and** the note of the shown failure to its same-error group, on explicit click only | One analysis per cause, but never a silent bulk change. |
| D29 | Triage report as Markdown (clipboard, download as fallback), grouped by error | Results end up in tickets and chat; Markdown pastes well into GitLab, Jira and Teams. |
| D30 | UX findings and the user test protocol live in `UX-REVIEW.md` | Keeps the README a user guide; the review is a separate document for the team. |
| D31 | N / map / H fly the camera through the rooms (0.45–1.5 s, eased) instead of fading; details close before and reopen after the flight | Keeps the spatial context ("where is this failure?") at almost no time cost. The path follows aisle → door → corridor (`travelPath`, tested), timed by the wall clock so slow machines do not stretch it. N skips the flight; `prefers-reduced-motion` keeps the fade. |
| D32 | Rendering: 4× MSAA on the composer target, RoomEnvironment reflections (intensity 0.32), Neutral tone mapping, light vignette | The composer ignored `antialias: true` (jagged edges). Neutral keeps status colours true; reflections make metal and floor read as materials. Cost: one multisampled target. |
| D33 | UI theme: glass panels, sans-serif text, mono only for code / ids / errors, pill buttons, neutral key caps | Easier to read and closer to current tools; kept as one override block in `styles.css`. |
| D34 | Triage sync: localStorage stays the source for the UI, JTM is mirrored through an outbox; pull = server wins except for unsent local changes | Every key press stays instant (no waiting for Jenkins), works offline, and nothing typed is lost. Conflicts are rare (one person per failure) and resolve to "last saved in JTM". No WebSocket: a 15 s pull is enough for a team and needs no plugin infrastructure. |
| D35 | Only two triage states: open / investigated (the run view says "analysed"); no "resolved" | A failure is never fixed in its own run – the next run shows that. A third state made people decide something the data does not say, and a separate R key for little gain. Old RESOLVED values read as investigated. |
| D25 | Investigated stations stop pulsing, the floor ring turns amber and a tag appears; the red FAILED stays | Open work stands out across a room, while the status stays honest. |

## Iteration log

### Iteration 1 – technical proof of concept ✅

- Vite + TypeScript + Three.js project
- First-person camera, WASD + mouse, sprint, slight head bob
- Small facility: Central Hub → corridor → Test Bay A, door frames, ceiling lights
- Collision with walls, pillars, crates and the terminal
- One interactive diagnostic terminal showing the first failed test
  (`PaymentApiTest`: HTTP 503). E opens the HTML diagnostics overlay
  (name, status, summary, expected/actual, error message, stack trace).
- HUD: build, run status, failed count, current area, interaction prompt, FPS
- Unit tests for collision (6)

Verified with a headless Chromium smoke run (enter, walk to the terminal, E
opens, E closes and re-locks, no console errors) and `npm run build`.

**Known limitations**: only one station. Sliding doors, N/M and triage are not implemented. The art is a functional
placeholder. Rooms are fairly dark.

### Iteration 1.1 – feedback round ✅

Feedback: *controls feel good, but walking and looking at the same time doesn't
work; the terminal needs room for screenshots (important for e2e tests).*

- **Walk + look:** the code doesn't couple keys and mouse. The cause is the OS
  touchpad setting "disable while typing" (active on the dev laptop).
  ← → now turn the view, so you can play with the keyboard alone. ↑ ↓ still
  move. The README explains the setting.
- **Screenshots in the diagnostics view:** with screenshots the view becomes two
  columns: diagnosis (expected/actual, error message) on the left, the screenshot
  on the right (16:10, the largest element on the screen). Several screenshots
  show as thumbnails; ← → switches between them. A click enlarges the screenshot
  to full screen, and Esc closes it again. A missing image shows a placeholder
  instead of a broken icon.
- New sample test `CheckoutE2ETest.guestCheckout_showsOrderConfirmation` (UI
  Testing) with two screenshots ("before submit", "failure state"). It fails
  from the same cause as the payment API test.
- Every test of the run now gets its own station (four in Test Bay A), so the
  e2e case can be reached in the world.

### Iteration 2 – visual design + run archive + logs ✅

Feedback: *screenshots are great; log files must be viewable too. The entry
point should be one level above a run, so you first walk into (or select) a
run, because there are many.*

**Run archive (new entry level)**
- Start in the *Run Archive*: gates for the five newest runs, each with a
  status-coloured energy field, a sign (build, status, job, branch, time,
  failed/total) and a floor guide line. Walk in to enter the run.
- *Archive console*: E opens a list of all runs with search (job, branch, #build),
  status filter chips, ratio bars and keyboard navigation (↑ ↓ Enter).
- In a run, a portal in the hub's south wall leads back. You arrive in front of
  the gate of the run you came from. The pause menu also has *Back to run archive*.
- Data access is async through `TestDataSource`; 13 sample runs in two jobs,
  including a RUNNING (pending tests) and an ABORTED (skipped tests) run.

**Logs**
- Log section in diagnostics: one tab per log file plus the inline test output.
  ERROR/WARN, exceptions, stack frames and HTTP 4xx/5xx lines are highlighted.
  Filter with match highlighting, "errors & warnings only", "first error",
  "open raw". Files load on first view; long logs are capped at 5000 lines.
- Section bar in the diagnostics header (Overview · Screenshot · Stack trace ·
  Logs); `L` jumps to the logs. A history strip shows the last builds' results
  for this test (flaky or new?).

**Visuals**
- Bloom post-processing; procedural panel textures for floor, walls and
  ceiling (with bump mapping); cove light strips; lit pillars.
- Sliding double doors that open when you approach.
- Stations: floating holographic status sign readable from the bay entrance,
  floor ring, failures pulse, the targeted station lights up.
- Hub status wall: run overview (status, counts, ratio bar) and sectors (groups
  sorted by failures).

**Quality**
- `npm run smoke`: end-to-end check of the whole workflow in headless Chromium.
- Unit tests: collision (7, incl. door toggling), log parsing (3).
- Found and fixed with the smoke test: the "E" that opened the run list was
  typed into its search field; shortcuts no longer fire while typing in a field.

**Known limitations**
- Still one bay with four slots: runs with more results only show the first four
  (procedural sectors are the next step).
- Performance on a real GPU is not measured yet (headless software rendering:
  about 20 fps at 1440×900 incl. bloom). Light count per level is 9 to 13.
- No N (next failure), M (map) or triage state yet.
- Bundle is about 152 kB gzipped (three.js + post-processing).

### Iteration 2.1 – feedback round ✅

Feedback: *leaving the run archive dialog shows "Paused" right away instead of
just closing the dialog. About 60 fps.*

- Cause: Esc is not a user gesture, so the browser refuses to re-capture the
  mouse. Now the dialog closes, the world and HUD stay visible and a small
  "Click to continue" hint appears (no pause screen). E, Enter and clicks still
  continue directly. The smoke test simulates the refusal.
- 60 fps measured on the dev machine with bloom (iteration 2).

### Iteration 3 – scale: sectors per test group ✅

- New run layout: hub → central corridor (spine) → one sector per group on both
  sides, sorted by failures (nearest first). Sliding doors in the spine walls;
  door frames and signs in sector colour (failed / green / running).
- Sector: aisle with failure stations on both sides (facing the aisle, max. 24),
  floor guide line, console at the end (sector list), LED rack with one LED per
  result (instanced: one draw call).
- Hub: run index console (all results, pre-filtered to failures), sector board
  lists sectors nearest first and on which side they are (▶ ◀).
- Result list (sector / run index): search over name, id, group and error,
  status chips, keyboard; failures first. Details opened from the list return to
  the list with filter and selection kept.
- Large sample run `shop-platform/nightly-full #88`: 227 results, 8 groups,
  22 failures of 7 realistic kinds (assertion, HTTP 500, timeout, NPE, DB
  constraint, UI locator, performance budget), 3 skipped, plus #86/#87 history.
- Removed per-station point lights (bloom + emissive instead).
- Unit tests: layout (7: order, no overlaps, both sides, caps/overflow, stations
  inside sectors and apart, standing spot faces the station, spine length).
  Smoke test extended: sectors via doors, large run, every failure located,
  run index → details → back to list, Esc fallback.

**Known limitations**
- Walking from the hub to the farthest sector of #88 takes about 6 s at sprint
  speed. N (jump to next failure) and the map (M) will fix that (iteration 4).
- Sector count is not capped: 30+ groups would make a very long spine. Then
  groups should be merged (e.g. by package) or sectors stacked on floors.
- More than 24 failures in one sector: the extra ones are only in the list.

### Iteration 4 – workflow: N, map, triage ✅

- Sector doors (feedback): the high sign above each door is replaced by a
  double-sided **blade sign** sticking out of the corridor wall just above head
  height (sector, failures, triage progress) and a **door panel at eye level**
  (failed / passed / other, triage progress bar). See D21.
- **Triage** (not investigated / investigated / resolved), stored locally per
  run, never changes the result. Set in diagnostics (segmented control, I / R)
  or with I / R while looking at a station.
- **N** – next open failure: teleports (short fade) to the standing spot in
  front of its station; failures that only live in a sector list lead to the
  sector console. In diagnostics N shows the next failure directly (and moves
  the player there behind the scenes). When nothing is open: toast + H hint.
- **H** – back to the hub. **M** – map: rooms, failures coloured by triage,
  consoles (with "+n" for list-only failures), player arrow, next target
  ringed; click a marker to go there, Enter = next open failure.
- HUD: `TRIAGE x/y investigated` and `NEXT <id> <test>`; key hints for N/M/I/R/H.
- Stations: investigated / resolved ones stop pulsing, the floor ring turns
  amber / blue, a tag appears on the screen, the hologram dims.
- Result lists: triage column and an **open** filter (failures not yet
  investigated).
- Tests: `triage.test.ts` (store, persistence, corrupt storage, `nextOpen`
  incl. wrap-around), route test in `runLayout.test.ts` (29 unit tests).
  Smoke test: route, N in world and diagnostics, I / R, result stays FAILED,
  map + Enter, H, list triage + open filter, persistence across reload,
  screenshots of the corridor signs.

**Known limitations**
- Triage lives in the browser (localStorage): not shared, not in JTM. A
  `TriageStore` against a JTM endpoint is the obvious next step.
- No "assignee" / comment on a triage entry yet.
- The map is static while open (the player cannot move with it open).
- N in diagnostics opened from a list returns to the list on close, not to
  the new station.

### Iteration 4.1 – feedback round ✅

- **Cause / note** per failure in the diagnostics triage bar (key C).
  Writing a note marks an open failure as investigated; saved while typing.
  First Esc (or Ctrl+Enter) leaves the field, the next Esc closes diagnostics.
- The note is shown in the result lists (✎ line, searchable) and in the map
  tooltip, and survives reloads. Old triage data (iteration 4) is migrated.
- Tests: 32 unit tests (note storage, reset keeps the note, migration);
  smoke test: C + typing fires no shortcuts, Esc behaviour, list, reload.

### Iteration 5 – UX review ✅

Full review with numbers, findings and a protocol for a session with real
users: **[UX-REVIEW.md](UX-REVIEW.md)**. Implemented from it:

- **Same error:** details list the other failures with an identical error
  message (click to open, triage colours) and offer **mark all n** (state +
  note). Lists show **×n**. #88: 22 failures, 14 distinct errors.
- **Progress in details:** "failure 17 of 22 · 19 open".
- **⇧I / ⇧R:** mark and go to the next open failure (one key per failure).
- **Triage report:** Markdown grouped by error, with notes, progress and
  analysis time; button in the result lists and the pause menu.
- **Onboarding hint** when entering a run: open failures, distinct errors, N / M.
- Lists show all lines of the error message (RestAssured's useful part is on
  line 2); the list follows N in details.
- **Bug fixed:** clicks in the triage bar of the diagnostics did nothing
  (attribute clash); keyboard was not affected. Covered by the smoke test now.
- Tests: 37 unit tests (`analysis.test.ts`: signature, clusters, distinct
  count, report); smoke test: onboarding hint, same-error list, mark all,
  ⇧R, next button by mouse, report via clipboard, ×n in lists.

**Known limitations:** see the open findings in UX-REVIEW.md (team-wide
triage, colour-only map markers, no reduced-motion option).

### Iteration 5.1 – feedback round ✅

- **Fly-over:** N in the details closes the window, the camera flies through
  the rooms to the next station (doors open on the way) and the details open
  again. N in the world, map clicks and H fly too. N during a flight skips it.
- **Look:** anti-aliasing (was missing because of the post-processing chain),
  soft reflections, truer colours, vignette; new UI theme (glass panels,
  sans-serif, pills, window animation).
- Lists drop the generic "1 expectation failed." header when details follow.
- Tests: 42 unit tests (`travelPath` never leaves the rooms and crosses walls
  only at doors; `Travel` arrives exactly, bounded duration, skip); smoke test:
  fly-over state, skip with N.

### Iteration 6 – team triage through JTM ✅

- **JTM run view** (plugin branch `feature/result-triage`): analysis state and
  cause note per failure, autosave, "Analysed x/y", error message in the
  results table; `GET …/triage` and `POST …/setTriage`.
- **Facility** syncs with it (`?jtm=/jenkins/jtm`): outbox, retry, pull every
  15 s, HUD row `JTM synced / saving / offline · n pending`, toast for changes
  by others. `npm run seed-jtm` loads run #88 into a local JTM.
- Tests: plugin 8 JenkinsRule tests for triage (97 in total); facility 52 unit
  tests (sync: offline + reload, no echo, merge of fast typing, refusal,
  migration of local analysis); smoke test against a fake JTM (other user's
  analysis, crumb, offline → pending → sent, pull of a remote change);
  `npm run e2e-jtm` against a real JTM (`hpi:run`): note and state set in 3D
  appear in the run view, an edit there arrives in 3D.
- Shaders are compiled behind the loading fade (`Engine.precompile`): the
  first flight into a new sector no longer stutters (with software rendering
  it froze for seconds).

### Iteration 7 – runs from JTM ✅

- **Plugin:** `GET /jtm/runs/json` (summaries) and `GET /jtm/runs/{id}/json`
  (results with title, group, history, analysis). Robustness: runs with a
  result without test case id (possible through the testruns API) no longer
  fail on later imports.
- **Facility:** `JtmDataSource` – with `?jtm=…` the archive and every run come
  from JTM; sectors from suite / JUnit class; history from the previous runs
  of the job. No seeding needed for real runs.
- `npm run seed-jtm` creates test cases (title, project) too, idempotent, so a
  seeded run looks like a JUnit import.
- Tests: plugin 5 JenkinsRule tests for the run JSON; facility 57 unit tests
  (mapping, defaults, simple class names); `npm run e2e-jtm` against the test
  Jenkins on the VM with JTM data.

### Iteration 8 – inside the plugin ✅

- **Maven** builds the facility (`frontend-maven-plugin`, `npm run build:plugin`)
  into the plugin's classpath; `-Djtm3d.skip=true` leaves it out.
- **Switch** *Manage Jenkins → System → JTM – experimental features → 3D test
  facility*, off by default; while off every 3D URL answers 404. No button.
- **URLs:** `/jtm/3d/` (archive) and `/jtm/runs/{id}/3d/` (straight into the
  run); assets under `/jtm/3d/assets/` (hashed, cached for a year). The page
  gets `<base href>` and its settings as `<meta name="jtm-base">` /
  `<meta name="jtm-run">` – no inline script. Same origin, so login, crumb and
  permissions are the ones of Jenkins; no dev server, no `JTM_AUTH`.
- **Facility:** `?run=<id>` / `jtm-run` starts in a run; the pause screen has
  *Open run in JTM* (back to the normal run view).
- Tests: plugin 4 JenkinsRule tests (off → 404, page + settings + asset,
  rejected paths, switch saved); `npm run e2e-jtm` against the plugin-served page.

### Iteration 9 – same-error groups and report in the JTM run view ✅

- Same rule as `data/analysis.ts` (plugin: `SameError`): failures with the same
  error message show *Same error: n failures* (click highlights them) and
  *Apply to all n* – state and note of this failure on all of them
  (`POST /jtm/runs/{id}/setTriageSameError`, audited, never the status).
- Summary stat *Distinct errors*; *Copy analysis report* copies the Markdown of
  `GET /jtm/runs/{id}/triageReport` (same layout as in 3D; `?download=1` as
  file). Over plain HTTP browsers have no clipboard API: a dialog shows the
  text with *Copy* and *Download .md*.
- Tests: plugin 5 JenkinsRule tests; browser check against the test Jenkins.

### Iteration 10 – two states, quieter run view ✅

- "Resolved" removed (D35) in plugin and facility; stored / sent `RESOLVED`
  reads as investigated. No R key; ⇧I marks and goes on.
- Run view: small state select (*open* / *analysed*) next to the cause field,
  the state only as a thin left mark; saved-by, *same error ×n* and *apply to
  all* as one small line below (hidden when empty).

### Iteration 11 – stack traces, output and screenshots from Jenkins ✅

- **JUnit import** (plugin): error message = failure text up to the first stack
  / code frame (Playwright header dropped) – real imports now group by cause;
  stack trace separate; `system-out` / `system-err` of failures (last 64 KB);
  files from `[[ATTACHMENT|…]]` lines (Playwright, JUnit attachments) copied
  from the workspace into `jtm/attachments/` (images, .txt/.log, size limits,
  workspace only), served sandboxed at `runs/{id}/attachment/{case}/{file}`.
- **Run view:** error message, *Details · n screenshots · output* and the
  analysis report now also for JUnit-import runs (linked test cases).
- **Facility:** output → "Test output" log, attachments → screenshots / log
  files (`JtmDataSource`); sectors keep file names like `checkout.spec.ts`.
- Tests: plugin 7 new (parser incl. Surefire / Playwright samples, import with
  workspace files and a path outside the workspace, serving); demo job
  `jtm-demo-e2e` on the test Jenkins.

### Iteration 12 – attachments from every source, links in the note ✅

- **Plugin:** screenshots, logs and output also from `publishJTMResults`
  (`systemOut`, `systemErr`, `attachments` per result) and a REST upload
  (`POST /jtm/api/testruns/{run}/results/{case}/attachments`); same limits
  as the JUnit import.
- **Links in the cause note:** http(s) URLs become clickable chips under the
  note (Jira key → `PAY-123`, issue / pull / merge request → `#91`, else
  host + last segment), in the run view (server-rendered and live while
  typing) and in the diagnostics view (`data/noteLinks.ts`, same rules as
  `NoteLinks.java`). No extra field: *apply to all* and the report carry them.
- e2e `result-attachments.spec.ts`: REST, JUnit import and pipeline end to
  end, triage with link chips.
- **Way in:** with the switch on, the run view shows *Open in 3D* and the run
  list *3D archive* (before: by URL only).
- `seed-jtm` also sends the test output and uploads the sample logs and
  screenshots (SVG rendered to PNG), so the plugin shows the same diagnostics
  as the standalone prototype.
- README pictures: `e2e/demo/record-3d.mjs` records stills and the GIF from a
  Jenkins (headless Chromium on the GPU, CDP screencast; GIF frames keep only
  changed pixels: 2 MB instead of 7 MB).
- Fixes: HUD hint still showed the removed R key; the diagnostics line
  "failure n of m · k open" did not count down when the shown failure was
  marked.

### Next steps (proposal)

1. **User session** with the protocol in [UX-REVIEW.md](UX-REVIEW.md): the
   3D facility against the normal JTM run view, 3–5 people, measured times and SUS.
2. Merge to main (the switch keeps the 3D view invisible for everyone else).
3. More from JTM per result: expected / actual; bare ticket keys (`PAY-123`)
   as links with a configurable tracker URL.
5. Accessibility: shapes in addition to colours on the map, `prefers-reduced-motion`.
