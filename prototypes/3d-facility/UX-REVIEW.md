# UX review – JTM 3D Mode Test Facility (iteration 5)

Goal from the brief: **efficiency of failure analysis beats atmosphere.** This
review checks the prototype against that goal, fixes what blocks it, and
prepares a session with real users to compare against the normal JTM run view.

## Method

- **Heuristic walkthrough** of the core analysis tasks (below) against
  Nielsen's usability heuristics, on the large sample run
  `shop-platform/nightly-full #88` (227 results, 8 groups, 22 failures).
- **Measurements** from the layout (walking distances, `runLayout.ts`) and from
  the automated browser run (`npm run smoke`, which drives every workflow with
  keys and mouse).
- Severity: **high** = slows down or blocks the analysis, **medium** = costs
  time or causes errors now and then, **low** = cosmetic / rare.

What this review cannot do: say how *people* do with it. That needs the
session in [Protocol for a real session](#protocol-for-a-real-session).

## Key numbers (#88)

| Measure | Value |
|---|---|
| Failures / distinct error messages | 22 / **14**: 8 failures repeat an error that is already shown elsewhere |
| Biggest same-error groups | 5× HTTP 500, 3× "Apply filter" timeout, 2× unique constraint, 2× NPE `customer.address` |
| Walk from hub to a failure | avg. 29 m (max. 47 m): ≈ 3.9 s sprint / 7.3 s walking, plus orientation |
| Walking all failures in route order | 192 m: ≈ 26 s sprint / 48 s walking |
| N (teleport to the next open failure) | 1 key, ≈ 0.5 s fade |

## Tasks: before and after

"Before" is iteration 3 (world + lists, no workflow features).

| Task | Before | Now |
|---|---|---|
| T1 Reach the first failure from the hub | Read the sector board, walk ≈ 29 m, find the station, E | **N**, E (or N then E) |
| T2 Go through all failures | Walk 192 m; per failure E, read, E; keep track in your head | E once, then per failure: read, **⇧I** (mark + next). Same-error groups: note once, **mark all** |
| T3 Record the cause | Not possible | **C**, type; saved while typing; writing marks it investigated |
| T4 Know what is left | Count yourself | HUD `TRIAGE x/y`, `NEXT`; "failure 17 of 22 · 19 open" in details; list filter **open**; map colours |
| T5 Share the result | Retype into ticket / chat | **copy triage report** (Markdown, grouped by error, with notes) |
| T6 Continue after an interruption | Start over | Triage + notes persist; N continues after the last failure |
| T7 Find a specific test | Run index console → search (iteration 3) | unchanged; search now also finds notes (ticket ids) |

Keys for analysing #88 completely, assuming one note per distinct error:
≈ 1 (N) + 1 (E) + 14 × (C + note + Esc + mark-all / ⇧I) + 8 skipped by
mark-all. Without same-error grouping it would be 22 analyses instead of 14
(**−36 %**).

## Findings

### Fixed in this iteration

| ID | Finding | Heuristic | Severity | Fix |
|---|---|---|---|---|
| U1 | The same error is analysed again and again (22 failures, 14 errors); nothing shows that failures belong together | Recognition rather than recall | high | Details list the **failures with the same error** (chips with triage colour, click to open). **"mark all n"** applies the state and note to all of them. Lists show **×n**. The grouping is strict (same message), so different causes are never merged. |
| U2 | Details give no feedback on how far along you are | Visibility of system status | medium | "failure 17 of 22 · 19 open" in the triage bar |
| U3 | Mark and go to the next failure needs two keys, ~22 times per run | Flexibility and efficiency | medium | **⇧I**: mark and show the next open failure (⇧R until iteration 10) |
| U4 | The analysis result stays in the tool; sharing means retyping | Match with the real world (work ends in a ticket / chat) | high | **Triage report** as Markdown: one section per error, notes, progress, analysis time. Run index button + pause menu; download if the clipboard is blocked |
| U5 | N and M (the fastest paths) are not discoverable; the world invites walking | Help and documentation | medium | Hint when entering a run with open failures: "22 open failures · 14 distinct errors · N next failure · M map" |
| U6 | **Bug:** mouse clicks in the triage bar (buttons, next) did nothing; keyboard worked | Error prevention | high | Attribute clash fixed; smoke test clicks the buttons now |
| U7 | Lists showed only the first line of the error; for RestAssured that is "1 expectation failed." without the status code | Visibility | medium | All lines, joined with " · " |
| U8 | N in details opened from a list: back in the list the selection was still on the old test | Consistency | low | The list follows the shown test |

### Fixed in earlier feedback rounds

Turning with arrow keys (touchpad blocked while typing), Esc showing "Paused"
instead of closing the dialog, sector signs too high (blade sign + eye-level
panel), cause note per failure.

### Open (recommendations)

| ID | Finding | Severity | Recommendation |
|---|---|---|---|
| O1 | ~~Triage and notes are stored only in the browser~~ **done in iteration 6:** shared through JTM (`?jtm=…`), with outbox + offline cache; the JTM run view edits the same data | — | — |
| O2 | Analysis time counts from entering the run, idle time included | medium | Good enough for the report; use a stopwatch in the user session |
| O3 | Triage colours on the map are colour only (amber / blue) | medium | Add shapes (ring / check mark) for colour-blind users |
| O4 | No reduced-motion option (head bob, floating holograms, fades) | medium | Respect `prefers-reduced-motion`; switch off bob and fades |
| O5 | Same-error links are not visible in the 3D world | low | e.g. the same light colour / a beam between stations; only if the user session shows a need |
| O6 | After Esc one click is needed to capture the mouse again | low | Browser rule (Esc is no user gesture); E / Enter avoid it |
| O7 | 30+ groups make a very long corridor | low | N / M make the distance irrelevant for the workflow; merge groups by package if needed |
| O8 | **Question for the user session:** with N, ⇧I and the lists, the fastest way through a run hardly uses the 3D world any more | — | Measure what the world adds: overview / orientation (where are the failures, which area is affected) versus a plain list. See H2 below. |

## Protocol for a real session

Compares the **normal JTM run view** with the **3D facility** on the same kind
of run. Takes about 45 minutes per person.

**Participants:** 3–5 people who analyse test failures in their daily work
(devs, testers). At least one has never seen the facility.

**Setup**
- Two runs of similar size with known causes, e.g. #88 and a copy with other
  failures, so nobody analyses the same run twice.
- Order counterbalanced: half start with JTM, half with 3D.
- 3D: fresh browser profile (empty triage), 2 minutes to try the controls
  first. Screen recording, think aloud.

**Tasks** (per tool, time from first input to "done"):
1. *"Find out why the run failed: write down the cause of every failure."*
   Measures: time, number of correct causes, number of failures analysed
   twice.
2. *"Which failures have the same cause?"* Measure: correct groups.
3. *"Open the screenshot / log of test X."* Measures: time, detours.
4. *"Post the result for the team."* (3D: report; JTM: as usual). Measure: time.

**Afterwards**
- SUS questionnaire (10 items) per tool.
- Three open questions: What was faster? What was in the way? What would you
  miss in the other tool?

**Hypotheses**
- H1: same-error grouping + N make task 1 faster in 3D than in the JTM view,
  for runs with ≥ 10 failures.
- H2: the 3D overview (sectors, map) helps with "which area is affected",
  but not with single failures, for which the HTML details are what counts.
- H3: first-time users need N / M explained once; afterwards walking is
  hardly used.

**Results template**

| Person | Tool | T1 time | T1 correct | T2 groups | T3 time | T4 time | SUS | Notes |
|---|---|---|---|---|---|---|---|---|
| P1 | JTM | | | | | | | |
| P1 | 3D | | | | | | | |
