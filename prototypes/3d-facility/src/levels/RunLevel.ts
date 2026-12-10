import * as THREE from 'three';
import { countResults, isFailure, type TestCaseResult, type TestRun, type TriageState } from '../data/model';
import { tagInteractable } from '../interaction/Interactable';
import { LevelBuilder, T, type Area, type Level } from '../world/Level';
import { colorForStatus, hex, materials, statusColors, triageColors } from '../world/materials';
import { addPortal } from '../world/Portal';
import { createSign, fit, MONO, redrawSign } from '../world/Sign';
import { createStation, TERMINAL_FOOTPRINT, type Station } from '../world/Terminal';
import { failureRoute, HUB, planRunLayout, travelPath, type Point, standIn, type Place, type SectorPlan } from './runLayout';

/**
 * One test run as a facility. Layout comes from planRunLayout (pure, tested);
 * this file only turns the plan into geometry. See runLayout.ts for the map.
 */

export interface RunLevelCallbacks {
  openResult(result: TestCaseResult): void;
  /** Opens the HTML result list (sector console / run index). */
  openList(title: string, results: TestCaseResult[], onlyFailures: boolean): void;
  exitToArchive(): void;
  /** Current investigation state of a failure (read when building and on refresh). */
  triageOf(testCaseId: string): TriageState;
}

/** Something to show (and click) on the map. */
export interface MapMarker {
  id: string;
  kind: 'failure' | 'console' | 'exit';
  x: number;
  z: number;
  label: string;
  /** Failures reachable through this console only (beyond the station limit). */
  overflow?: string[];
}

export interface FacilityMap {
  areas: Area[];
  markers: MapMarker[];
}

/** A run facility: a Level plus what the workflow features need. */
export interface RunLevel extends Level {
  /** Failure ids in walking order: nearest sector first, then along its aisle. */
  readonly route: string[];
  readonly map: FacilityMap;
  /** Re-reads the triage state of one failure and updates station + door panel. */
  refreshTriage(testCaseId: string): void;
  /** Path through the rooms for the camera fly-over. */
  pathTo(from: Point, to: Point): Point[];
}

/** Location ids for Level.locate besides test case ids. */
export const RUN_INDEX_ID = 'run-index';
export const sectorId = (group: string) => `sector:${group}`;

const SPINE_LIGHT_PITCH = 12;
type Anim = (dt: number, t: number) => void;

export function buildRunLevel(run: TestRun, cb: RunLevelCallbacks): RunLevel {
  const layout = planRunLayout(run.results);
  const { spine, sectors } = layout;
  const b = new LevelBuilder(4);
  const H = b.height;
  const animated: Anim[] = [];
  const failuresTotal = run.results.filter(isFailure).length;
  const ctx: BuildContext = { b, cb, animated, stations: new Map(), panels: new Map(), markers: [] };
  ctx.markers.push({ id: 'exit', kind: 'exit', x: 0, z: HUB.maxZ - 0.6, label: 'Run archive' });

  // ------------------------------------------------------------ hub
  b.room({ name: 'Central Hub', ...HUB }, [[-3.5, -3.5], [3.5, -3.5], [-3.5, 3.5], [3.5, 3.5]], [[-3.5, 0], [3.5, 0]]);
  b.wallAlongX(HUB.maxZ, HUB.minX, HUB.maxX, [{ x: 0, door: false, width: 2.2 }]);
  b.wallAlongX(HUB.minZ, HUB.minX, HUB.maxX, [{ x: 0 }]);
  b.wallAlongZ(HUB.minX, HUB.minZ, HUB.maxZ);
  b.wallAlongZ(HUB.maxX, HUB.minZ, HUB.maxZ);
  for (const [px, pz] of [[-6.1, -6.1], [6.1, -6.1], [-6.1, 6.1], [6.1, 6.1]]) {
    b.solid(px, H / 2, pz, 0.6, H, 0.6, materials.trim);
    for (const side of [-1, 1]) b.decor(px, H / 2, pz + side * 0.3, 0.2, H * 0.8, 0.04, materials.accentCyan);
  }
  addPortal(b, {
    x: 0, z: HUB.maxZ, facing: -1, color: statusColors.RUNNING,
    sign: { width: 2.6, height: 0.75, draw: (ctx, w, h) => drawLabel(ctx, w, h, 'RUN ARCHIVE', 'all test runs', statusColors.RUNNING) },
    onEnter: cb.exitToArchive,
  });
  const overview = createSign(3.9, 1.95, (ctx, w, h) => drawOverview(ctx, w, h, run));
  overview.position.set(-3.6, 2.0, HUB.minZ + 0.18);
  b.root.add(overview);
  const sectorBoard = createSign(3.9, 1.95, (ctx, w, h) => drawSectors(ctx, w, h, sectors));
  sectorBoard.position.set(3.6, 2.0, HUB.minZ + 0.18);
  b.root.add(sectorBoard);

  // Run index console: every result of the run as a filterable list
  addConsole(b, { x: HUB.minX + 1.6, z: 0.5, rotY: Math.PI / 2, facing: { x: 1, z: 0 } }, {
    headline: 'INDEX',
    title: `${run.results.length} results`,
    lines: [`${failuresTotal} failed`, 'list · filter · open any test'],
    color: failuresTotal ? statusColors.FAILED : statusColors.PASSED,
    prompt: 'Open run index',
    label: `All ${run.results.length} results of #${run.buildNumber}`,
    onInteract: () => cb.openList(`#${run.buildNumber} – all results`, run.results, failuresTotal > 0),
    id: RUN_INDEX_ID,
    animated,
  });
  ctx.markers.push({ id: RUN_INDEX_ID, kind: 'console', x: HUB.minX + 1.6, z: 0.5, label: 'Run index' });

  // ------------------------------------------------------------ spine
  const spineLights: Array<[number, number]> = [];
  for (let z = spine.maxZ - SPINE_LIGHT_PITCH / 2; z > spine.minZ; z -= SPINE_LIGHT_PITCH) spineLights.push([0, z]);
  const spinePanels: Array<[number, number]> = [];
  for (let z = spine.maxZ - 3; z > spine.minZ + 1; z -= 6) spinePanels.push([0, z]);
  b.room({ name: 'Main Corridor', ...spine }, spinePanels, spineLights);
  const doorsOn = (side: 1 | -1) =>
    sectors.filter((s) => s.side === side).map((s) => ({ x: s.aisleZ, frame: emissive(sectorColor(s), 1.4) }));
  b.wallAlongZ(spine.minX, spine.minZ, spine.maxZ, doorsOn(-1));
  b.wallAlongZ(spine.maxX, spine.minZ, spine.maxZ, doorsOn(1));
  b.wallAlongX(spine.minZ, spine.minX, spine.maxX);

  // ------------------------------------------------------------ sectors
  for (const s of sectors) buildSector(ctx, s);

  b.animate((dt, t) => animated.forEach((fn) => fn(dt, t)));
  const level = b.build(`#${run.buildNumber} ${run.jobName}`, { x: 0, z: 3.5, yaw: 0 });
  const route = failureRoute(layout);
  const sectorOf = new Map(sectors.flatMap((s) => s.results.map((r) => [r.testCaseId, s.group] as const)));
  return Object.assign(level, {
    route,
    map: { areas: [...b.areas], markers: ctx.markers },
    pathTo: (from: Point, to: Point) => travelPath(layout, from, to),
    refreshTriage(id: string) {
      ctx.stations.get(id)?.setTriage(cb.triageOf(id));
      const group = sectorOf.get(id);
      if (group !== undefined) ctx.panels.get(group)?.();
    },
  });
}

interface BuildContext {
  b: LevelBuilder;
  cb: RunLevelCallbacks;
  animated: Anim[];
  stations: Map<string, Station>;
  /** Sector group → redraw of its door panel + blade sign (triage progress). */
  panels: Map<string, () => void>;
  markers: MapMarker[];
}

function buildSector(bc: BuildContext, s: SectorPlan): void {
  const { b, cb, animated } = bc;
  const { rect, side, aisleZ } = s;
  const depth = rect.maxX - rect.minX;
  const color = sectorColor(s);
  const lights: Array<[number, number]> =
    depth > 18 ? [[rect.minX + depth * 0.3, aisleZ], [rect.minX + depth * 0.7, aisleZ]] : [[(rect.minX + rect.maxX) / 2, aisleZ]];
  const panels: Array<[number, number]> = [];
  for (let x = rect.minX + 2.5; x < rect.maxX - 1.5; x += 4) panels.push([x, aisleZ]);
  b.room({ name: `Sector: ${s.group}`, ...rect }, panels, lights);

  // Walls: the spine wall (with the door) is built by the spine.
  b.wallAlongX(rect.minZ, rect.minX, rect.maxX);
  b.wallAlongX(rect.maxZ, rect.minX, rect.maxX);
  const endX = side === 1 ? rect.maxX : rect.minX;
  b.wallAlongZ(endX, rect.minZ, rect.maxZ);

  // Door signage, readable without looking up (see README D21):
  //  - blade sign sticking out of the corridor wall, visible from far down
  //    the corridor in both directions, just above head height
  //  - door panel at eye level next to the door for when you stand in front
  const failureIds = [...s.stations.map((st) => st.result.testCaseId), ...s.overflow.map((r) => r.testCaseId)];
  const progress = () => failureIds.filter((id) => cb.triageOf(id) !== 'NOT_INVESTIGATED').length;
  const wallFace = side * (2 - T / 2);
  const signZ = aisleZ + 1.95; // hub side of the door: you see it while walking north
  const blade = new THREE.Group();
  const bladeFaces = [0, Math.PI].map((rot) => {
    const face = createSign(1.5, 0.52, (ctx, w, h) => drawBlade(ctx, w, h, s, progress()), { side: THREE.FrontSide });
    face.rotation.y = rot;
    face.position.z = rot ? -0.012 : 0.012;
    blade.add(face);
    return face;
  });
  blade.add(new THREE.Mesh(new THREE.BoxGeometry(1.56, 0.58, 0.018), materials.trim));
  blade.position.set(wallFace - side * 0.83, 2.5, signZ);
  b.root.add(blade);
  b.decor(wallFace - side * 0.83, 2.81, signZ, 1.6, 0.04, 0.04, materials.trim); // bracket
  const doorPanel = createSign(1.1, 0.74, (ctx, w, h) => drawDoorPanel(ctx, w, h, s, progress()), { side: THREE.FrontSide });
  doorPanel.position.set(wallFace - side * 0.012, 1.55, signZ);
  doorPanel.rotation.y = side === 1 ? -Math.PI / 2 : Math.PI / 2;
  b.root.add(doorPanel);
  bc.panels.set(s.group, () => {
    const done = progress();
    for (const f of bladeFaces) redrawSign(f, (ctx, w, h) => drawBlade(ctx, w, h, s, done));
    redrawSign(doorPanel, (ctx, w, h) => drawDoorPanel(ctx, w, h, s, done));
  });

  // Guide line on the floor along the aisle
  b.decor((rect.minX + rect.maxX) / 2, 0.006, aisleZ, depth - 1, 0.004, 0.06, emissive(color, 0.9));

  // Failure stations
  for (const { result, place } of s.stations) {
    const station = createStation({
      headline: result.status,
      title: shortName(result.name),
      lines: [className(result.name), result.errorMessage?.split('\n').pop() ?? ''],
      color: colorForStatus(result.status),
      alert: isFailure(result),
    });
    station.root.position.set(place.x, 0, place.z);
    station.root.rotation.y = place.rotY;
    b.root.add(station.root);
    b.solids.push(station.root);
    addFootprint(b, place);
    tagInteractable(station.root, {
      id: result.testCaseId,
      prompt: 'Open diagnostics',
      label: result.name,
      onInteract: () => cb.openResult(result),
      setHighlighted: (on) => station.setHighlighted(on),
    });
    b.locations.set(result.testCaseId, standIn(place));
    animated.push((dt, t) => station.update(dt, t));
    station.setTriage(cb.triageOf(result.testCaseId));
    bc.stations.set(result.testCaseId, station);
    bc.markers.push({ id: result.testCaseId, kind: 'failure', x: place.x, z: place.z, label: shortName(result.name) });
  }

  // Console with the full sector list (incl. overflow failures)
  const more = s.overflow.length ? `+${s.overflow.length} more failures (list)` : 'all results of this sector';
  addConsole(b, s.console, {
    headline: 'SECTOR',
    title: s.group,
    lines: [`${s.counts.failed} failed · ${s.counts.passed} passed`, more],
    color,
    prompt: 'Open sector list',
    label: `${s.group}: ${s.counts.total} results`,
    onInteract: () => cb.openList(`Sector ${s.group}`, s.results, s.counts.failed > 0),
    id: sectorId(s.group),
    animated,
    holo: false,
  });
  // Failures without a station are located at the console
  for (const r of s.overflow) b.locations.set(r.testCaseId, standIn(s.console));
  bc.markers.push({
    id: sectorId(s.group), kind: 'console', x: s.console.x, z: s.console.z, label: `${s.group} list`,
    overflow: s.overflow.map((r) => r.testCaseId),
  });

  // LED rack: one LED per result on the end wall
  const rack = createRack(s);
  rack.position.set(s.rack.x, 0, s.rack.z);
  rack.rotation.y = s.rack.rotY;
  b.root.add(rack);
}

/** Console = a station without failure semantics. */
function addConsole(
  b: LevelBuilder,
  place: Place,
  o: {
    headline: string; title: string; lines: string[]; color: number; prompt: string; label: string;
    onInteract(): void; id: string; animated: Anim[]; holo?: boolean;
  },
): void {
  const station = createStation({ headline: o.headline, title: o.title, lines: o.lines, color: o.color, holo: o.holo });
  station.root.position.set(place.x, 0, place.z);
  station.root.rotation.y = place.rotY;
  b.root.add(station.root);
  b.solids.push(station.root);
  addFootprint(b, place);
  tagInteractable(station.root, {
    id: o.id, prompt: o.prompt, label: o.label, onInteract: o.onInteract,
    setHighlighted: (on) => station.setHighlighted(on),
  });
  b.locations.set(o.id, standIn(place));
  o.animated.push((dt, t) => station.update(dt, t));
}

/** Collision for a station; the footprint swaps for stations turned by ±90°. */
function addFootprint(b: LevelBuilder, p: Place): void {
  const turned = Math.abs(p.facing.x) > 0.5;
  const { sizeX, sizeZ } = TERMINAL_FOOTPRINT;
  b.collision.addBox(p.x, p.z, turned ? sizeZ : sizeX, turned ? sizeX : sizeZ);
}

/** LED wall (InstancedMesh: one draw call however many tests). Local front +Z. */
function createRack(s: SectorPlan): THREE.Group {
  const g = new THREE.Group();
  const width = 6.2;
  const top = 3.12;
  const bottom = 1.95;
  const n = s.results.length;
  // Largest square cell that fits all LEDs
  let cell = 0.4;
  while (cell > 0.05 && Math.floor(width / cell) * Math.floor((top - bottom) / cell) < n) cell *= 0.92;
  const cols = Math.floor(width / cell);
  const back = new THREE.Mesh(new THREE.BoxGeometry(width + 0.3, top - bottom + 0.8, 0.06), materials.trim);
  back.position.set(0, (top + bottom) / 2 + 0.25, -0.04);
  g.add(back);

  const led = new THREE.InstancedMesh(
    new THREE.BoxGeometry(cell * 0.72, cell * 0.72, 0.03),
    new THREE.MeshBasicMaterial({ toneMapped: false }),
    n,
  );
  const m = new THREE.Matrix4();
  const c = new THREE.Color();
  // Failures first, so they sit together in the top-left
  const sorted = [...s.results].sort((a, b) => Number(isFailure(b)) - Number(isFailure(a)));
  sorted.forEach((r, i) => {
    m.makeTranslation(-width / 2 + cell * ((i % cols) + 0.5), top - cell * (Math.floor(i / cols) + 0.5), 0);
    led.setMatrixAt(i, m);
    c.setHex(colorForStatus(r.status)).multiplyScalar(isFailure(r) ? 2.2 : 1.1);
    led.setColorAt(i, c);
  });
  g.add(led);

  const title = createSign(width, 0.42, (ctx, w, h) => {
    ctx.fillStyle = '#050a10';
    ctx.fillRect(0, 0, w, h);
    ctx.textBaseline = 'middle';
    ctx.font = `bold ${h * 0.55}px ${MONO}`;
    ctx.fillStyle = '#eef4fa';
    ctx.fillText(`${s.group.toUpperCase()} · ${s.counts.total} RESULTS`, 20, h / 2);
    ctx.textAlign = 'right';
    ctx.fillStyle = hex(sectorColor(s));
    ctx.fillText(s.counts.failed ? `${s.counts.failed} FAILED` : 'ALL GREEN', w - 20, h / 2);
  });
  title.position.set(0, top + 0.3, 0.01);
  g.add(title);
  return g;
}

function sectorColor(s: SectorPlan): number {
  const c = s.counts;
  return c.failed ? statusColors.FAILED : c.pending ? statusColors.RUNNING : c.passed ? statusColors.PASSED : statusColors.SKIPPED;
}

/** Per-level emissive material (disposed with the level). */
function emissive(color: number, intensity = 1.6): THREE.MeshStandardMaterial {
  return new THREE.MeshStandardMaterial({ color: 0x000000, emissive: color, emissiveIntensity: intensity });
}

/** "PaymentApiTest.capturePayment_returns200" → "capturePayment_returns200" */
export function shortName(name: string): string {
  return name.split('.').pop() ?? name;
}
function className(name: string): string {
  const parts = name.split('.');
  return parts.length > 1 ? parts[parts.length - 2] : '';
}

// ------------------------------------------------------------------ signage

function panel(ctx: CanvasRenderingContext2D, w: number, h: number, accent: number): void {
  ctx.fillStyle = '#050a10';
  ctx.fillRect(0, 0, w, h);
  ctx.fillStyle = 'rgba(255,255,255,0.02)';
  for (let y = 0; y < h; y += 4) ctx.fillRect(0, y, w, 1);
  ctx.strokeStyle = hex(accent);
  ctx.lineWidth = 6;
  ctx.strokeRect(3, 3, w - 6, h - 6);
  ctx.textBaseline = 'top';
}

function drawLabel(ctx: CanvasRenderingContext2D, w: number, h: number, title: string, sub: string, color: number): void {
  panel(ctx, w, h, color);
  ctx.fillStyle = hex(color);
  ctx.font = `bold ${Math.round(h * 0.36)}px ${MONO}`;
  ctx.fillText(title, 30, h * 0.14);
  ctx.fillStyle = '#9fb0c2';
  ctx.font = `${Math.round(h * 0.2)}px ${MONO}`;
  ctx.fillText(sub, 30, h * 0.6);
}

/** Blade sign (both faces): sector name on its own line, failures + triage progress below. */
function drawBlade(ctx: CanvasRenderingContext2D, w: number, h: number, s: SectorPlan, done: number): void {
  const color = sectorColor(s);
  const failed = s.counts.failed;
  panel(ctx, w, h, color);
  ctx.fillStyle = hex(color);
  ctx.fillRect(0, 0, 14, h);
  ctx.fillStyle = '#eef4fa';
  ctx.font = `bold ${h * 0.2}px ${MONO}`;
  ctx.fillText(fit(ctx, s.group.toUpperCase(), w - 56), 34, h * 0.17);
  ctx.font = `bold ${h * 0.22}px ${MONO}`;
  ctx.fillStyle = hex(color);
  ctx.fillText(failed ? `${failed} ✕` : '✓ ok', 34, h * 0.56);
  if (failed) {
    ctx.textAlign = 'right';
    ctx.fillStyle = done === failed ? hex(triageColors.INVESTIGATED) : '#9fb0c2';
    ctx.font = `${h * 0.17}px ${MONO}`;
    ctx.fillText(`${done}/${failed} triaged`, w - 26, h * 0.6);
    ctx.textAlign = 'left';
  }
}

/** Eye-level panel next to the door. */
function drawDoorPanel(ctx: CanvasRenderingContext2D, w: number, h: number, s: SectorPlan, done: number): void {
  const color = sectorColor(s);
  const c = s.counts;
  panel(ctx, w, h, color);
  const pad = 26;
  ctx.fillStyle = '#6f8396';
  ctx.font = `bold ${h * 0.075}px ${MONO}`;
  ctx.fillText(`SECTOR  ${s.side === 1 ? '▶' : '◀'}`, pad, pad);
  ctx.fillStyle = '#eef4fa';
  ctx.font = `bold ${h * 0.15}px ${MONO}`;
  ctx.fillText(fit(ctx, s.group.toUpperCase(), w - 2 * pad), pad, h * 0.2);
  ctx.font = `bold ${h * 0.085}px ${MONO}`;
  const rows: Array<[string, string, string]> = [
    ['FAILED', String(c.failed), c.failed ? hex(statusColors.FAILED) : '#3a4552'],
    ['PASSED', String(c.passed), hex(statusColors.PASSED)],
    ['OTHER', String(c.skipped + c.pending), '#9fb0c2'],
  ];
  rows.forEach(([label, n, col], i) => {
    const y = h * 0.4 + i * h * 0.105;
    ctx.fillStyle = '#6f8396';
    ctx.fillText(label, pad, y);
    ctx.fillStyle = col;
    ctx.textAlign = 'right';
    ctx.fillText(n, w - pad, y);
    ctx.textAlign = 'left';
  });
  if (c.failed) {
    const barY = h * 0.86;
    const barW = w - 2 * pad;
    ctx.fillStyle = '#1b2430';
    ctx.fillRect(pad, barY, barW, h * 0.05);
    ctx.fillStyle = hex(triageColors.INVESTIGATED);
    ctx.fillRect(pad, barY, (barW * done) / c.failed, h * 0.05);
    ctx.fillStyle = '#9fb0c2';
    ctx.font = `${h * 0.07}px ${MONO}`;
    ctx.fillText(`triaged ${done}/${c.failed}`, pad, barY - h * 0.095);
  }
}

function drawOverview(ctx: CanvasRenderingContext2D, w: number, h: number, run: TestRun): void {
  const color = colorForStatus(run.status);
  const c = countResults(run.results);
  panel(ctx, w, h, color);
  const pad = 48;
  ctx.fillStyle = '#6f8396';
  ctx.font = `bold ${h * 0.05}px ${MONO}`;
  ctx.fillText('RUN OVERVIEW', pad, pad);
  ctx.fillStyle = '#eef4fa';
  ctx.font = `bold ${h * 0.1}px ${MONO}`;
  ctx.fillText(fit(ctx, `#${run.buildNumber}  ${run.jobName}`, w - 2 * pad), pad, h * 0.15);
  ctx.fillStyle = '#9fb0c2';
  ctx.font = `${h * 0.055}px ${MONO}`;
  ctx.fillText(fit(ctx, `${run.name} · ${run.branch ?? ''} · ${run.environment ?? ''}`, w - 2 * pad), pad, h * 0.29);
  ctx.fillStyle = hex(color);
  ctx.font = `bold ${h * 0.12}px ${MONO}`;
  ctx.fillText(run.status, pad, h * 0.39);

  const cols: Array<[string, number, number]> = [
    ['FAILED', c.failed, statusColors.FAILED],
    ['PASSED', c.passed, statusColors.PASSED],
    ['SKIPPED', c.skipped, statusColors.SKIPPED],
    ['PENDING', c.pending, statusColors.RUNNING],
    ['TOTAL', c.total, 0xeef4fa],
  ];
  const colW = (w - 2 * pad) / cols.length;
  cols.forEach(([label, n, col], i) => {
    const x = pad + i * colW;
    ctx.fillStyle = n > 0 || label === 'TOTAL' ? hex(col) : '#3a4552';
    ctx.font = `bold ${h * 0.15}px ${MONO}`;
    ctx.fillText(String(n), x, h * 0.57);
    ctx.fillStyle = '#6f8396';
    ctx.font = `bold ${h * 0.045}px ${MONO}`;
    ctx.fillText(label, x, h * 0.77);
  });

  const barY = h * 0.87;
  const barW = w - 2 * pad;
  let x = pad;
  for (const [n, col] of [[c.passed, statusColors.PASSED], [c.failed, statusColors.FAILED], [c.skipped, statusColors.SKIPPED], [c.pending, statusColors.RUNNING]] as const) {
    const segW = c.total ? (n / c.total) * barW : 0;
    ctx.fillStyle = hex(col);
    ctx.fillRect(x, barY, segW, h * 0.04);
    x += segW;
  }
}

function drawSectors(ctx: CanvasRenderingContext2D, w: number, h: number, sectors: SectorPlan[]): void {
  const anyFailed = sectors.some((s) => s.counts.failed);
  panel(ctx, w, h, anyFailed ? statusColors.FAILED : statusColors.PASSED);
  const pad = 48;
  ctx.fillStyle = '#6f8396';
  ctx.font = `bold ${h * 0.05}px ${MONO}`;
  ctx.fillText('SECTORS  (nearest first)', pad, pad);
  const rowH = Math.min(h * 0.14, (h - pad * 2 - h * 0.08) / Math.max(sectors.length, 1));
  sectors.forEach((s, i) => {
    const col = sectorColor(s);
    const y = h * 0.16 + i * rowH;
    ctx.fillStyle = hex(col);
    ctx.beginPath();
    ctx.arc(pad + 14, y + rowH * 0.4, Math.min(12, rowH * 0.22), 0, Math.PI * 2);
    ctx.fill();
    ctx.fillStyle = '#eef4fa';
    ctx.font = `bold ${rowH * 0.5}px ${MONO}`;
    ctx.fillText(fit(ctx, `${s.side === 1 ? '▶' : '◀'} ${s.group}`, w * 0.55), pad + 40, y + rowH * 0.12);
    ctx.textAlign = 'right';
    ctx.fillStyle = hex(col);
    ctx.fillText(s.counts.failed ? `${s.counts.failed} failed` : s.counts.pending ? `${s.counts.pending} pending` : 'ok', w - pad - 110, y + rowH * 0.12);
    ctx.fillStyle = '#6f8396';
    ctx.fillText(`/${s.counts.total}`, w - pad, y + rowH * 0.12);
    ctx.textAlign = 'left';
  });
}
