import * as THREE from 'three';
import { formatWhen } from '../data/format';
import type { TestRunSummary } from '../data/model';
import { tagInteractable } from '../interaction/Interactable';
import { DOOR_H, DOOR_W, LevelBuilder, T, type Area, type Level } from '../world/Level';
import { colorForStatus, hex, materials, statusColors } from '../world/materials';
import { addPortal } from '../world/Portal';
import { createSign, fit, MONO } from '../world/Sign';
import { createStation, TERMINAL_FOOTPRINT } from '../world/Terminal';
import { clampPage, pageCount, pageLabel, pageOf, pageRuns } from './lobbyPages';

/**
 * Run Archive – the entry level, one step before a test run.
 *
 *   z=-6  ┌──[◊]──[◊]──[◊]──[◊]──[◊]──┐   gates to 5 runs (corridor 0: the newest)
 *         │                            │
 *  newer ═╡  [console]                 ╞═ older: next corridor, next 5 runs
 *         │              ▲ spawn       │
 *   z=+7  └────────────────────────────┘
 *
 * Gates give one-step access to what most people want (the latest runs). The
 * side doors lead to further corridors with the next older (east) or newer
 * (west) five runs; the console scales to any number of runs without a longer
 * walk. Each corridor is a level of its own, so its cost does not grow with
 * the number of runs.
 */

export interface LobbyCallbacks {
  enterRun(id: string): void;
  openRunSelector(): void;
  /** Walked through a side door from corridor `from` into corridor `page`. */
  enterCorridor(page: number, from: number): void;
}

/** Where the player arrives in the run archive. */
export interface LobbyEntry {
  /** Back from this run: its corridor, in front of its gate. */
  fromRunId?: string;
  /** Corridor to show (unless `fromRunId` is in the archive). */
  page?: number;
  /** Came through the side door of this corridor: arrive at that door. */
  fromPage?: number;
}

const ROOM: Area = { name: 'Run Archive', minX: -11, maxX: 11, minZ: -6, maxZ: 7 };
const GATE_X = [-8, -4, 0, 4, 8];
/** Side doors to the next corridors: centre z, depth of the passage behind them. */
const SIDE_DOOR_Z = -1;
const PASSAGE = 3;

export function buildLobbyLevel(runs: TestRunSummary[], cb: LobbyCallbacks, at: LobbyEntry = {}): Level {
  const b = new LevelBuilder(5);
  const H = b.height;
  const runPage = at.fromRunId ? pageOf(runs, at.fromRunId) : undefined;
  const page = clampPage(runPage ?? at.page ?? 0, runs.length);
  const gated = pageRuns(runs, page);
  const newer = page > 0 ? page - 1 : undefined;
  const older = page < pageCount(runs.length) - 1 ? page + 1 : undefined;
  const title = page === 0 ? 'Run Archive' : `Run Archive · ${pageLabel(page, runs.length)}`;

  b.room({ ...ROOM, name: title }, [[-6, -2], [0, -2], [6, -2], [-6, 3.5], [0, 3.5], [6, 3.5]], [[-5, 0.5], [5, 0.5]]);
  b.wallAlongX(ROOM.minZ, ROOM.minX, ROOM.maxX, gated.map((_, i) => ({ x: GATE_X[i], door: false, width: 2.2 })));
  b.wallAlongX(ROOM.maxZ, ROOM.minX, ROOM.maxX);
  b.wallAlongZ(ROOM.minX, ROOM.minZ, ROOM.maxZ, newer === undefined ? [] : [{ x: SIDE_DOOR_Z }]);
  b.wallAlongZ(ROOM.maxX, ROOM.minZ, ROOM.maxZ, older === undefined ? [] : [{ x: SIDE_DOOR_Z }]);
  if (newer !== undefined) addPassage(b, -1, `◀ NEWER · ${pageLabel(newer, runs.length)}`, () => cb.enterCorridor(newer, page));
  if (older !== undefined) addPassage(b, 1, `OLDER · ${pageLabel(older, runs.length)} ▶`, () => cb.enterCorridor(older, page));

  gated.forEach((run, i) => {
    const color = colorForStatus(run.status);
    const x = GATE_X[i];
    const field = addPortal(b, {
      x, z: ROOM.minZ, facing: 1, color,
      sign: { width: 3.4, height: 1.5, draw: (ctx, w, h) => drawGateSign(ctx, w, h, run, page === 0 && i === 0) },
      onEnter: () => cb.enterRun(run.id),
    });
    tagInteractable(field, {
      id: run.id,
      prompt: 'Enter test run',
      label: `#${run.buildNumber} ${run.jobName} – ${run.status}`,
      onInteract: () => cb.enterRun(run.id),
    });
    b.locations.set(run.id, { x, z: -3.6, yaw: 0 });
    // Guide line on the floor from the centre aisle to the gate
    b.decor(x, 0.006, -3.2, 0.06, 0.004, 5, emissive(color));
  });

  // Console for the full archive
  const consoleX = -7;
  const consoleZ = 3;
  const station = createStation({
    headline: 'ARCHIVE',
    title: `${runs.length} test runs`,
    lines: ['Browse, filter and open', 'any run'],
    color: statusColors.RUNNING,
  });
  station.root.position.set(consoleX, 0, consoleZ);
  b.root.add(station.root);
  b.solids.push(station.root);
  b.collision.addBox(consoleX, consoleZ, TERMINAL_FOOTPRINT.sizeX, TERMINAL_FOOTPRINT.sizeZ);
  tagInteractable(station.root, {
    id: 'run-selector',
    prompt: 'Browse all runs',
    label: `${runs.length} runs · filter by job, branch, status`,
    onInteract: cb.openRunSelector,
    setHighlighted: (on) => station.setHighlighted(on),
  });
  b.animate((dt, t) => station.update(dt, t));

  // Decorative columns along the side walls
  for (const z of [-3, 1, 5]) {
    for (const x of [ROOM.minX + 0.45, ROOM.maxX - 0.45]) {
      b.solid(x, H / 2, z, 0.6, H, 0.6, materials.trim);
      b.decor(x + (x < 0 ? 0.31 : -0.31), H / 2, z, 0.02, H * 0.85, 0.12, materials.accentCyan);
    }
  }

  // Spawn: in front of the gate we came back from (facing away), at the side
  // door we came through (facing into the room), else centre.
  const from = at.fromRunId ? gated.findIndex((r) => r.id === at.fromRunId) : -1;
  const side = from >= 0 || at.fromPage === undefined ? 0 : Math.sign(at.fromPage - page);
  const spawn =
    from >= 0 ? { x: GATE_X[from], z: -3.6, yaw: Math.PI }
    : side !== 0 ? { x: side * (ROOM.maxX - 2.5), z: SIDE_DOOR_Z, yaw: (side * Math.PI) / 2 }
    : { x: 0, z: 4.5, yaw: 0 };
  return b.build(title, spawn);
}

/**
 * Short passage behind the side door in the west (`side` -1) or east (+1)
 * wall; walking to its far end fires `onEnter` (next corridor). The wall
 * needs a doorway at SIDE_DOOR_Z.
 */
function addPassage(b: LevelBuilder, side: 1 | -1, label: string, onEnter: () => void): void {
  const wall = side * ROOM.maxX;
  const end = wall + side * PASSAGE;
  const half = DOOR_W / 2 + 0.2;
  const area: Area = {
    name: label.replace(/[◀▶]/g, '').trim(),
    minX: Math.min(wall, end), maxX: Math.max(wall, end),
    minZ: SIDE_DOOR_Z - half, maxZ: SIDE_DOOR_Z + half,
  };
  b.room(area, [[(wall + end) / 2, SIDE_DOOR_Z]], [], { cove: false });
  b.wallAlongX(area.minZ, area.minX, area.maxX);
  b.wallAlongX(area.maxZ, area.minX, area.maxX);
  b.wallAlongZ(end, area.minZ, area.maxZ);
  // Glowing end wall: the way on
  b.decor(end - side * (T / 2 + 0.01), DOOR_H / 2, SIDE_DOOR_Z, 0.02, DOOR_H, DOOR_W - 0.4, emissive(statusColors.RUNNING));

  // Sign above the door, on the room side
  const sign = createSign(3.2, 0.6, (ctx, w, h) => drawPassageSign(ctx, w, h, label));
  sign.position.set(wall - side * (T / 2 + 0.02), DOOR_H + 0.5, SIDE_DOOR_Z);
  sign.rotation.y = (-side * Math.PI) / 2; // face into the room
  b.root.add(sign);

  const x1 = wall + side * (PASSAGE / 2);
  b.trigger({ minX: Math.min(x1, end), maxX: Math.max(x1, end), minZ: area.minZ, maxZ: area.maxZ }, onEnter);
}

function drawPassageSign(ctx: CanvasRenderingContext2D, w: number, h: number, label: string): void {
  const color = hex(statusColors.RUNNING);
  ctx.fillStyle = '#050a10';
  ctx.fillRect(0, 0, w, h);
  ctx.strokeStyle = color;
  ctx.lineWidth = 4;
  ctx.strokeRect(2, 2, w - 4, h - 4);
  ctx.fillStyle = color;
  ctx.font = `bold ${h * 0.42}px ${MONO}`;
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  ctx.fillText(fit(ctx, label, w - 40), w / 2, h / 2);
}

/** Per-level emissive material (disposed with the level). */
function emissive(color: number): THREE.MeshStandardMaterial {
  return new THREE.MeshStandardMaterial({ color: 0x000000, emissive: color, emissiveIntensity: 1.2 });
}

function drawGateSign(ctx: CanvasRenderingContext2D, w: number, h: number, run: TestRunSummary, latest: boolean): void {
  const color = hex(colorForStatus(run.status));
  const pad = 34;
  ctx.fillStyle = '#050a10';
  ctx.fillRect(0, 0, w, h);
  ctx.fillStyle = color;
  ctx.fillRect(0, 0, w, 12);
  ctx.strokeStyle = color;
  ctx.lineWidth = 4;
  ctx.strokeRect(2, 2, w - 4, h - 4);
  ctx.textBaseline = 'top';

  // Row 1: build number left, status right
  ctx.font = `bold ${h * 0.2}px ${MONO}`;
  ctx.fillStyle = '#eef4fa';
  ctx.fillText(`#${run.buildNumber}`, pad, h * 0.1);
  ctx.fillStyle = color;
  ctx.textAlign = 'right';
  ctx.fillText(run.status, w - pad, h * 0.1);
  ctx.textAlign = 'left';

  // Row 2/3: job, branch + time
  ctx.fillStyle = '#eef4fa';
  ctx.font = `bold ${h * 0.1}px ${MONO}`;
  ctx.fillText(fit(ctx, run.jobName, w - 2 * pad), pad, h * 0.38);
  ctx.fillStyle = '#9fb0c2';
  ctx.font = `${h * 0.085}px ${MONO}`;
  ctx.fillText(fit(ctx, `${run.branch ?? ''} · ${formatWhen(run.startedAt)}`, w - 2 * pad), pad, h * 0.53);

  // Row 4: counts
  const c = run.counts;
  ctx.font = `bold ${h * 0.11}px ${MONO}`;
  ctx.fillStyle = c.failed ? hex(statusColors.FAILED) : '#3a4552';
  ctx.fillText(`${c.failed} failed`, pad, h * 0.72);
  ctx.fillStyle = '#9fb0c2';
  ctx.textAlign = 'right';
  ctx.fillText(`${c.passed}/${c.total} passed`, w - pad, h * 0.72);
  ctx.textAlign = 'left';
  if (latest) {
    ctx.fillStyle = hex(statusColors.RUNNING);
    ctx.font = `bold ${h * 0.07}px ${MONO}`;
    ctx.fillText('LATEST', pad, h * 0.88);
  }
}
