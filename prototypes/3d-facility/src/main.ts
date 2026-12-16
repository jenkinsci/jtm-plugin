import './ui/styles.css';
import { Engine } from './core/Engine';
import { Input } from './core/Input';
import { JtmDataSource, LocalJsonSource, type TestDataSource } from './data/DataSource';
import { isFailure, type TestCaseResult, type TestRun, type TestRunSummary, type TriageState } from './data/model';
import { nextOpen, TriageStore } from './data/triage';
import { JtmTriageBackend, TriageSync } from './data/triageSync';
import { distinctErrors, sameErrorClusters, triageReport } from './data/analysis';
import { formatDuration } from './data/format';
import { Interactor } from './interaction/Interactor';
import { buildLobbyLevel, type LobbyCallbacks } from './levels/LobbyLevel';
import { pageLabel } from './levels/lobbyPages';
import { buildRunLevel, type RunLevel } from './levels/RunLevel';
import { shortName } from './levels/RunLevel';
import { PlayerController } from './player/PlayerController';
import { Travel } from './player/Travel';
import { DiagnosticsOverlay } from './ui/DiagnosticsOverlay';
import { Fader } from './ui/Fader';
import { escapeHtml, Hud } from './ui/Hud';
import { MapOverlay } from './ui/MapOverlay';
import { RunSelector } from './ui/RunSelector';
import { TestList } from './ui/TestList';
import { ScreenOverlay, type ScreenAction } from './ui/ScreenOverlay';
import { CollisionWorld } from './world/CollisionWorld';
import type { Level } from './world/Level';

/**
 * Glue layer: the only place that knows about data, levels *and* UI.
 *
 * Levels: Run Archive (entry) ⇄ one Test Run facility.
 *
 * App states:
 *   menu         start/pause screen, mouse free
 *   playing      pointer locked, player moves
 *   diagnostics  test diagnostics overlay open, mouse free
 *   selector     run archive list open, mouse free
 *   list         result list (sector console / run index) open, mouse free
 *   map          facility map (M) open, mouse free
 *   loading      level transition / teleport fade, input ignored
 *   travel       camera fly-over to a failure (N, map, H); N skips it
 */
type AppState = 'menu' | 'playing' | 'diagnostics' | 'selector' | 'list' | 'map' | 'loading' | 'travel';

/**
 * Data: `?jtm=/jenkins/jtm` (or VITE_JTM_URL) reads runs from JTM and shares the
 * triage through it; `&data=sample` keeps the bundled sample runs instead.
 * Served by the plugin (`/jtm/3d/`, `/jtm/runs/{id}/3d/`), the page carries the
 * same settings as `<meta name="jtm-base">` / `<meta name="jtm-run">`.
 * `?run=<id>` / jtm-run: open that run right away instead of the archive.
 */
const params = new URLSearchParams(location.search);
const meta = (name: string) => document.querySelector<HTMLMetaElement>(`meta[name="${name}"]`)?.content || undefined;
const embedded = !!meta('jtm-base');
const jtmBase = params.get('jtm') ?? meta('jtm-base') ?? import.meta.env.VITE_JTM_URL;
const startRunId = params.get('run') ?? meta('jtm-run');
const source: TestDataSource =
  jtmBase && params.get('data') !== 'sample' ? new JtmDataSource(jtmBase) : new LocalJsonSource();
const app = document.getElementById('app')!;
const uiRoot = document.getElementById('ui')!;

const engine = new Engine(app);
const input = new Input(engine.canvas);
const player = new PlayerController(engine.camera, input, new CollisionWorld());
const interactor = new Interactor(engine.camera);

const hud = new Hud(uiRoot);
const diagnostics = new DiagnosticsOverlay(uiRoot, (url) => source.loadText(url));
const selector = new RunSelector(uiRoot);
const testList = new TestList(uiRoot);
const screen = new ScreenOverlay(uiRoot);
const fader = new Fader(uiRoot);
const mapView = new MapOverlay(uiRoot);
const triage = new TriageStore();

/**
 * Optional: share the triage through JTM (`?jtm=/jenkins/jtm` or VITE_JTM_URL).
 * Without it the triage stays in this browser only.
 */
const jtmRunIds = new Map<string, string>();
const sync = jtmBase
  ? new TriageSync(triage, new JtmTriageBackend(jtmBase), (id) => jtmRunIds.get(id) ?? id, safeStorage())
  : undefined;
const SYNC_POLL_MS = 15000;

let state: AppState = 'menu';
let level: Level | undefined;
let runs: TestRunSummary[] = [];
let currentRun: TestRun | undefined;
/** Set while inside a test run (same object as `level`). */
let runLevel: RunLevel | undefined;
/** Diagnostics was opened from the result list: closing it returns there. */
let diagnosticsFromList = false;
/** Last failure visited (N target or opened diagnostics): N continues after it. */
let cursor: string | undefined;
/** testCaseId → failures with exactly the same error (current run). */
let clusters = new Map<string, string[]>();
/** When the analysis of a run started (first visit in this session), for the report. */
const analysisStart = new Map<string, number>();

function setState(next: AppState): void {
  state = next;
  player.enabled = next === 'playing';
  hud.setVisible(next !== 'menu' && next !== 'loading');
  if (next !== 'playing') input.clearKeys();
}

// ------------------------------------------------------------------ levels

function swapLevel(next: Level): void {
  level?.dispose();
  level = next;
  engine.scene.add(next.root);
  player.setCollision(next.collision);
  player.teleport(next.spawn.x, next.spawn.z, next.spawn.yaw);
  interactor.setTargets(next.solids);
}

/** Fades out, builds the next level, fades in. Keeps the pointer lock if held. */
async function transition(label: string, build: () => Promise<Level>): Promise<void> {
  if (state === 'loading') return;
  setState('loading');
  hud.setPrompt(undefined);
  await fader.out(label);
  try {
    swapLevel(await build());
    await engine.precompile();
  } catch (err) {
    console.error(err);
    await fader.in();
    setState('menu');
    screen.show('Could not load', String(err), 'Click to continue');
    return;
  }
  await fader.in();
  if (input.pointerLocked) setState('playing');
  else showPause();
}

const lobbyCallbacks: LobbyCallbacks = {
  enterRun: (id) => void enterRun(id),
  openRunSelector,
  enterCorridor: (page, from) => void enterCorridor(page, from),
};

function enterArchive(fromRunId?: string): Promise<void> {
  return transition('RUN ARCHIVE', async () => {
    runs = await source.listRuns();
    currentRun = undefined;
    runLevel = undefined;
    hud.setContext({ kind: 'archive', runCount: runs.length });
    return buildLobbyLevel(runs, lobbyCallbacks, { fromRunId });
  });
}

/** Side door of the run archive: the next corridor with older / newer runs (same run list). */
function enterCorridor(page: number, fromPage: number): Promise<void> {
  return transition(`RUN ARCHIVE · ${pageLabel(page, runs.length).toUpperCase()}`, async () =>
    buildLobbyLevel(runs, lobbyCallbacks, { page, fromPage }));
}

function enterRun(id: string): Promise<void> {
  const summary = runs.find((r) => r.id === id);
  return transition(summary ? `#${summary.buildNumber}  ${summary.jobName}` : 'LOADING RUN', async () => {
    const run = await source.loadRun(id);
    currentRun = run;
    if (run.jtmRunId) jtmRunIds.set(run.id, run.jtmRunId);
    void sync?.pull(run.id);
    cursor = undefined;
    clusters = sameErrorClusters(run.results);
    if (!analysisStart.has(run.id)) analysisStart.set(run.id, performance.now());
    hud.setContext({ kind: 'run', run });
    runLevel = buildRunLevel(run, {
      openResult: openDiagnostics,
      openList: openTestList,
      exitToArchive: () => void enterArchive(run.id),
      triageOf: (tc) => triage.get(run.id, tc),
    });
    refreshTriageHud();
    const { done, total } = triageProgress();
    if (total > done) {
      // Onboarding: the fastest way through a run is not obvious from the world
      setTimeout(() => hud.toast(
        `${total - done} open failures · ${distinctErrors(run.results)} distinct errors · ` +
        '<span class="key">N</span> next failure · <span class="key">M</span> map', 6000), 600);
    }
    return runLevel;
  });
}

// ------------------------------------------------------------------ triage + navigation

const isOpenFailure = (id: string) => !!currentRun && triage.get(currentRun.id, id) === 'NOT_INVESTIGATED';
const resultById = (id: string) => currentRun?.results.find((r) => r.testCaseId === id);
const nextTarget = () => (runLevel ? nextOpen(runLevel.route, cursor, isOpenFailure) : undefined);

function triageProgress(): { done: number; total: number } {
  return currentRun && runLevel ? triage.progress(currentRun.id, runLevel.route) : { done: 0, total: 0 };
}

function refreshTriageHud(): void {
  const { done, total } = triageProgress();
  const next = nextTarget();
  const r = next ? resultById(next) : undefined;
  hud.setTriage(done, total, r && { id: r.testCaseId, name: shortName(r.name) });
}

triage.onChange((runId, id, state, origin) => {
  if (runId !== currentRun?.id) return;
  runLevel?.refreshTriage(id);
  const shown = diagnostics.current;
  if (shown?.testCaseId === id) diagnostics.setTriage(state);
  // The open count and the same-error list change with this failure and with its cluster
  if (shown && (shown.testCaseId === id || (clusters.get(shown.testCaseId) ?? []).includes(id))) {
    diagnostics.setContext(diagnosticsContext(shown));
  }
  testList.update();
  refreshTriageHud();
  if (origin === 'remote') {
    const e = triage.entry(runId, id);
    if (e.by) hud.toast(`${escapeHtml(id)} → ${state === 'NOT_INVESTIGATED' ? 'open' : state.toLowerCase()} · by ${escapeHtml(e.by)}`, 2500);
    return;
  }
  const { done, total } = triageProgress();
  if (state !== 'NOT_INVESTIGATED' && total && done === total) {
    hud.toast(`All ${total} failures triaged in ${formatDuration(analysisTime())} · ` +
      'copy the report from the run index or the pause menu · <span class="key">H</span> hub', 7000);
  }
});

function analysisTime(): number {
  const t0 = currentRun && analysisStart.get(currentRun.id);
  return t0 === undefined || t0 === null ? 0 : Math.round(performance.now() - t0);
}

/** Position in the N route + same-error failures for the diagnostics header. */
function diagnosticsContext(r: TestCaseResult) {
  if (!currentRun || !runLevel || !isFailure(r)) return undefined;
  const run = currentRun;
  const route = runLevel.route;
  const { done, total } = triageProgress();
  const pos = route.indexOf(r.testCaseId) + 1;
  const similar = (clusters.get(r.testCaseId) ?? []).filter((id) => id !== r.testCaseId);
  const e = triage.entry(run.id, r.testCaseId);
  return {
    position: `failure ${pos} of ${total} · ${total - done} open`,
    similar: similar.map((id) => ({ id, name: resultById(id)?.name ?? id, state: triage.get(run.id, id) })),
    apply: similar.length
      ? {
          label: `mark all ${similar.length + 1} investigated${e.comment ? ' + copy note' : ''}`,
          title: e.state === 'NOT_INVESTIGATED' && !e.comment
            ? 'Mark this failure (I) or write a note first'
            : 'Same error message: apply state and note of this failure to all of them',
          enabled: e.state !== 'NOT_INVESTIGATED' || !!e.comment,
        }
      : undefined,
  };
}

/** Applies state + note of the shown failure to all failures with the same error. */
function applyToSimilar(): void {
  const r = diagnostics.current;
  if (!currentRun || !r) return;
  const e = triage.entry(currentRun.id, r.testCaseId);
  const state = 'INVESTIGATED';
  const ids = clusters.get(r.testCaseId) ?? [];
  for (const id of ids) {
    if (e.comment) triage.setComment(currentRun.id, id, e.comment);
    triage.set(currentRun.id, id, state);
  }
  hud.toast(`${ids.length} failures with the same error → ${state.toLowerCase()}${e.comment ? ' (note copied)' : ''}`, 2500);
}

function triageReportText(): string | undefined {
  const run = currentRun;
  if (!run) return undefined;
  return triageReport(run, (id) => triage.entry(run.id, id), { durationMs: analysisTime() });
}

/** Copies the Markdown report; falls back to a download if the clipboard is not available. */
async function copyTriageReport(): Promise<void> {
  const text = triageReportText();
  if (!text || !currentRun) return;
  try {
    await navigator.clipboard.writeText(text);
    hud.toast('Triage report copied as Markdown – paste it into a ticket or chat', 3500);
  } catch {
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([text], { type: 'text/markdown' }));
    a.download = `triage-${currentRun.jobName.replace(/\W+/g, '-')}-${currentRun.buildNumber}.md`;
    a.click();
    URL.revokeObjectURL(a.href);
    hud.toast('Clipboard not available – report downloaded as Markdown file', 3500);
  }
}

function allDoneToast(): void {
  const { total } = triageProgress();
  hud.toast(total ? `No open failures left (${total}/${total} triaged) · <span class="key">H</span> back to the hub` : 'This run has no failures');
}

/** Toggles a triage state on a failure of the current run (I, buttons). */
function markTriage(id: string, state: Exclude<TriageState, 'NOT_INVESTIGATED'> | 'NOT_INVESTIGATED', toggle: boolean): void {
  const r = resultById(id);
  if (!currentRun || !r || !isFailure(r)) return;
  if (toggle && state !== 'NOT_INVESTIGATED') {
    const now = triage.toggle(currentRun.id, id, state);
    if (state === 'INVESTIGATED') {
      hud.toast(`${escapeHtml(id)} → ${now === 'NOT_INVESTIGATED' ? 'not investigated' : now.toLowerCase()}`, 1800);
    }
  } else triage.set(currentRun.id, id, state);
  cursor = id;
  refreshTriageHud();
}

/** Users who asked the OS for less motion get the fade instead of the fly-over. */
const reducedMotion = window.matchMedia?.('(prefers-reduced-motion: reduce)');
let travel: { anim: Travel; resolve: () => void; last: number } | undefined;
const BASE_FOV = engine.camera.fov;

/**
 * Fast camera fly-over through the rooms to `pose` (the doors open on the
 * way). Resolves on arrival; the caller decides what comes next.
 */
/** Number of fly-overs started (smoke test: a short flight can finish between two polls). */
let travelCount = 0;

function flyTo(pose: { x: number; z: number; yaw: number }): Promise<void> {
  const path = runLevel?.pathTo({ x: player.x, z: player.z }, pose);
  if (!path || reducedMotion?.matches || state === 'loading' || state === 'travel') {
    player.teleport(pose.x, pose.z, pose.yaw);
    return Promise.resolve();
  }
  setState('travel');
  travelCount++;
  hud.setPrompt(undefined);
  interactor.clear();
  return new Promise((resolve) => (travel = { anim: new Travel(path, player.heading, pose.yaw), resolve, last: performance.now() }));
}

function updateTravel(): void {
  if (!travel) return;
  const { anim } = travel;
  // Wall-clock time, not the clamped frame dt: the fly-over must not take
  // longer on a slow machine (it may just show fewer frames)
  const now = performance.now();
  const p = anim.update((now - travel.last) / 1000);
  travel.last = now;
  player.teleport(p.x, p.z, p.yaw);
  // Slight FOV kick for a sense of speed
  engine.camera.fov = BASE_FOV + 8 * Math.sin(Math.PI * anim.progress);
  engine.camera.updateProjectionMatrix();
  if (anim.done) {
    const { resolve } = travel;
    travel = undefined;
    engine.camera.fov = BASE_FOV;
    engine.camera.updateProjectionMatrix();
    resolve();
  }
}

/** Fly to a pose in the world and continue playing there. */
async function goTo(pose: { x: number; z: number; yaw: number }, label: string): Promise<void> {
  if (reducedMotion?.matches || !runLevel) return jump(pose, label);
  await flyTo(pose);
  if (input.pointerLocked) setState('playing');
  else {
    setState('menu');
    hud.setVisible(true);
    screen.showHint();
  }
}

/** Short fade + teleport inside the current level. */
async function jump(pose: { x: number; z: number; yaw: number }, label: string): Promise<void> {
  if (state === 'loading') return;
  setState('loading');
  hud.setPrompt(undefined);
  await fader.out(label);
  player.teleport(pose.x, pose.z, pose.yaw);
  await fader.in();
  if (input.pointerLocked) setState('playing');
  else {
    setState('menu');
    hud.setVisible(true);
    screen.showHint();
  }
}

/** N: next open failure in route order. In the world: walk-free teleport there. */
function goNext(): void {
  const id = nextTarget();
  const pose = id && runLevel?.locate(id);
  if (!id || !pose) return allDoneToast();
  cursor = id;
  refreshTriageHud();
  if (state === 'diagnostics') {
    // Close the details, fly to the next station, open its details again
    const fromList = diagnosticsFromList;
    diagnostics.close();
    void flyTo(pose).then(() => {
      setState('diagnostics');
      diagnosticsFromList = fromList;
      showDiagnostics(resultById(id)!);
      if (fromList) testList.select(id);
    });
    return;
  }
  const r = resultById(id);
  void goTo(pose, r ? `${id}  ${shortName(r.name)}` : id);
}

function goHub(): void {
  if (!runLevel) return;
  void goTo(runLevel.spawn, 'CENTRAL HUB');
}

function openMap(): void {
  if (!runLevel || !currentRun) return hud.toast('The map is available inside a test run');
  openModal('map');
  const next = nextTarget();
  mapView.open({
    map: runLevel.map,
    player: { x: player.x, z: player.z, heading: player.heading },
    triageOf: (id) => triage.get(currentRun!.id, id),
    commentOf: (id) => triage.comment(currentRun!.id, id),
    nextId: next,
    // Ring the station itself; overflow failures live at their sector console
    nextPos: next ? (runLevel.map.markers.find((m) => m.id === next) ?? runLevel.locate(next)) : undefined,
    title: `#${currentRun.buildNumber} ${currentRun.jobName}`,
    progress: triageProgress(),
  });
}

function closeMap(): void {
  mapView.close();
  void resume();
}

mapView.onPick = (id) => {
  const pose = runLevel?.locate(id);
  if (!pose) return;
  mapView.close();
  if (resultById(id)) cursor = id;
  refreshTriageHud();
  void input.requestLock(); // inside the click / Enter gesture
  void goTo(pose, id);
};
mapView.onClose = closeMap;

// ------------------------------------------------------------------ modals

function openModal(kind: 'diagnostics' | 'selector' | 'list' | 'map'): void {
  setState(kind); // set first so the pointer-unlock below is not treated as "pause"
  interactor.clear();
  hud.setPrompt(undefined);
  input.releaseLock();
}

/**
 * Re-grabs the pointer (needs a user gesture: E, Enter and clicks qualify,
 * Escape does not). If refused, keep the world visible and ask for one click.
 */
async function resume(): Promise<void> {
  if (await input.requestLock()) return;
  setState('menu');
  hud.setVisible(true);
  screen.showHint();
}

function triageFor(r: TestCaseResult): TriageState | undefined {
  return currentRun && isFailure(r) ? triage.get(currentRun.id, r.testCaseId) : undefined;
}

function showDiagnostics(result: TestCaseResult): void {
  if (isFailure(result)) cursor = result.testCaseId;
  refreshTriageHud();
  diagnostics.open(result, triageFor(result), currentRun ? triage.comment(currentRun.id, result.testCaseId) : '');
  diagnostics.setContext(diagnosticsContext(result));
}

function openDiagnostics(result: TestCaseResult): void {
  diagnosticsFromList = false;
  openModal('diagnostics');
  showDiagnostics(result);
}

function closeDiagnostics(): void {
  diagnostics.close();
  if (diagnosticsFromList) {
    diagnosticsFromList = false;
    setState('list');
    testList.reopen();
    return;
  }
  void resume();
}

function openTestList(title: string, results: TestCaseResult[], onlyFailures: boolean): void {
  openModal('list');
  testList.onReport = currentRun ? () => void copyTriageReport() : undefined;
  testList.open(title, results, onlyFailures);
}

function closeTestList(): void {
  testList.close();
  void resume();
}

testList.onPick = (result) => {
  testList.close();
  diagnosticsFromList = true;
  setState('diagnostics');
  showDiagnostics(result);
};
testList.triageOf = triageFor;
testList.sameErrorCount = (r) => clusters.get(r.testCaseId)?.length ?? 0;
diagnostics.onOpenSimilar = (id) => {
  const r = resultById(id);
  if (!r) return;
  const pose = runLevel?.locate(id);
  if (pose) player.teleport(pose.x, pose.z, pose.yaw);
  showDiagnostics(r);
  if (diagnosticsFromList) testList.select(id);
};
diagnostics.onApplySimilar = applyToSimilar;
testList.commentOf = (r) => (currentRun ? triage.comment(currentRun.id, r.testCaseId) : '');
diagnostics.onComment = (text) => {
  const r = diagnostics.current;
  if (!currentRun || !r || !isFailure(r)) return;
  triage.setComment(currentRun.id, r.testCaseId, text);
  // A written cause means it has been looked at
  if (text.trim() && triage.get(currentRun.id, r.testCaseId) === 'NOT_INVESTIGATED') {
    triage.set(currentRun.id, r.testCaseId, 'INVESTIGATED');
  }
};
diagnostics.onTriage = (st) => {
  const r = diagnostics.current;
  if (r) markTriage(r.testCaseId, st, false);
};
diagnostics.onNext = goNext;
testList.onClose = closeTestList;

function openRunSelector(): void {
  openModal('selector');
  screen.hide();
  selector.open(runs);
}

function closeRunSelector(): void {
  selector.close();
  void resume();
}

selector.onPick = (id) => {
  selector.close();
  void input.requestLock(); // inside the click / Enter gesture
  void enterRun(id);
};
selector.onClose = closeRunSelector;
diagnostics.onClose = closeDiagnostics;

function showPause(): void {
  setState('menu');
  const actions: ScreenAction[] = currentRun
    ? [
        { label: 'Copy triage report', onClick: () => void copyTriageReport() },
        { label: 'Back to run archive', onClick: () => backToArchive() },
      ]
    : [{ label: 'Browse all runs', onClick: openRunSelector }];
  const jtmPage = jtmPageUrl();
  if (jtmPage) actions.push({ label: currentRun ? 'Open run in JTM' : 'Open JTM', onClick: () => location.assign(jtmPage) });
  screen.show('Paused', level?.title ?? '', 'Click to continue', actions);
}

/** The normal JTM page for where the player is (run view, or the run list). */
function jtmPageUrl(): string | undefined {
  if (!jtmBase || params.get('data') === 'sample') return undefined;
  const base = jtmBase.replace(/\/+$/, '');
  const id = currentRun && (currentRun.jtmRunId ?? currentRun.id);
  return id ? `${base}/runs/${encodeURIComponent(id)}/` : `${base}/runs/`;
}

function backToArchive(): void {
  screen.hide();
  void input.requestLock(); // inside the click gesture
  void enterArchive(currentRun?.id);
}

// ------------------------------------------------------------------ input

document.addEventListener('pointerlockchange', () => {
  if (input.pointerLocked) {
    screen.hide();
    if (state !== 'loading') setState('playing');
  } else if (state === 'playing') {
    showPause();
  }
});

screen.onActivate = () => void input.requestLock();

/** Failure the key applies to: shown in diagnostics, or the station in the crosshair. */
function triageTarget(): string | undefined {
  if (state === 'diagnostics') return diagnostics.current?.testCaseId;
  if (state === 'playing') return interactor.focused?.id;
  return undefined;
}

input.onPress('KeyN', () => {
  if (state === 'travel') travel?.anim.finish(); // impatient: skip the fly-over
  else if ((state === 'playing' || state === 'diagnostics') && runLevel) goNext();
});
/** I toggles; with Shift: set and go straight to the next open failure (one key per failure). */
function triageKey(e: KeyboardEvent, st: 'INVESTIGATED'): void {
  const id = triageTarget();
  if (!id || !resultById(id) || !isFailure(resultById(id)!)) return;
  if (e.shiftKey) {
    markTriage(id, st, false);
    goNext();
  } else markTriage(id, st, true);
}
input.onPress('KeyI', (e) => triageKey(e, 'INVESTIGATED'));
input.onPress('KeyC', () => state === 'diagnostics' && diagnostics.focusComment());
input.onPress('KeyH', () => state === 'playing' && goHub());
input.onPress('KeyM', () => {
  if (state === 'playing') openMap();
  else if (state === 'map') closeMap();
});

input.onPress('KeyE', () => {
  if (state === 'playing') interactor.interact();
  else if (state === 'diagnostics') closeDiagnostics();
});
input.onPress('Escape', () => {
  if (state === 'diagnostics' && !diagnostics.handleEscape()) closeDiagnostics();
  else if (state === 'selector') closeRunSelector();
  else if (state === 'list') closeTestList();
  else if (state === 'map') closeMap();
});
input.onPress('ArrowLeft', () => state === 'diagnostics' && diagnostics.step(-1));
input.onPress('ArrowRight', () => state === 'diagnostics' && diagnostics.step(1));
input.onPress('KeyL', () => state === 'diagnostics' && diagnostics.scrollTo('logs'));

// ------------------------------------------------------------------ loop

engine.onUpdate((dt) => {
  updateTravel();
  player.update(dt);
  hud.tickFps(dt);
  level?.update(dt, player.x, player.z, travel?.anim.ahead);
  if (state !== 'playing' || !level) return;
  interactor.update();
  hud.setArea(level.areaAt(player.x, player.z) ?? '—');
  const f = interactor.focused;
  hud.setPrompt(f && { key: 'E', text: f.prompt, label: f.label });
});

/**
 * Walking needs pointer lock, a mouse and a keyboard. Phones and tablets
 * without a mouse have none of them: say so instead of a world that can't be
 * controlled.
 */
function unsupportedDevice(): boolean {
  const finePointer = window.matchMedia?.('(any-pointer: fine)').matches ?? true;
  return !finePointer || !('requestPointerLock' in Element.prototype);
}

function showUnsupported(): void {
  const base = jtmBase && params.get('data') !== 'sample' ? jtmBase.replace(/\/+$/, '') : undefined;
  const jtmPage = base && (startRunId ? `${base}/runs/${encodeURIComponent(startRunId)}/` : `${base}/runs/`);
  screen.show(
    'Not available on this device',
    'The 3D test facility needs a mouse and a keyboard. Open it on a desktop browser.',
    jtmPage ? (startRunId ? 'Back to the run in JTM' : 'Back to JTM') : 'Go back',
  );
  screen.setKeysVisible(false);
  screen.onActivate = () => (jtmPage ? location.assign(jtmPage) : history.back());
}

async function boot(): Promise<void> {
  setState('loading');
  try {
    runs = await source.listRuns();
  } catch (err) {
    const hint = source instanceof JtmDataSource
      ? embedded
        ? ' · Are you still logged in to Jenkins?'
        : ` · JTM ${jtmBase}: is Jenkins reachable and the dev server started with JTM_JENKINS / JTM_AUTH?`
      : '';
    screen.show('Could not load test runs', String(err) + hint, 'Reload page');
    screen.onActivate = () => location.reload();
    return;
  }
  hud.setContext({ kind: 'archive', runCount: runs.length });
  swapLevel(buildLobbyLevel(runs, lobbyCallbacks));
  setState('menu');
  if (startRunId && params.get('data') !== 'sample') {
    // Opened from a JTM run: straight into that run (ends on the pause screen)
    void enterRun(startRunId);
    return;
  }
  const failing = runs.filter((r) => r.status === 'FAILED').length;
  screen.show('Test Facility', `Run archive · ${runs.length} runs · ${failing} failing`, 'Click to enter');
}

// ?touch=force skips the check (trying it out on a touch device)
if (unsupportedDevice() && params.get('touch') !== 'force') showUnsupported();
else {
  engine.start();
  void boot();
}

// Expose for manual debugging and smoke tests.
Object.assign(window, {
  __facility: {
    engine, player, source,
    get level() { return level; },
    get state() { return state; },
    enterRun, enterArchive, enterCorridor, triage, sync,
    /** Target of N and the test shown in diagnostics (smoke test). */
    get next() { return nextTarget(); },
    get shown() { return diagnostics.current?.testCaseId; },
    get travels() { return travelCount; },
    report: triageReportText,
  },
});

// ------------------------------------------------------------------ JTM triage sync

if (sync) {
  hud.setSync(sync.current);
  sync.onStatus((st) => {
    hud.setSync(st);
    if (st.kind === 'error') hud.toast(`JTM refused a triage change (${escapeHtml(st.message ?? '')}) – kept in this browser only`, 5000);
  });
  // Changes of other people: pull while inside a run; send the outbox when back online
  setInterval(() => {
    if (currentRun && document.visibilityState === 'visible') void sync.pull(currentRun.id);
  }, SYNC_POLL_MS);
  window.addEventListener('online', () => void (currentRun ? sync.pull(currentRun.id) : sync.flush()));
}

function safeStorage(): Storage | undefined {
  try {
    return localStorage;
  } catch {
    return undefined;
  }
}
