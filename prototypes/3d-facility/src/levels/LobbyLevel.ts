import * as THREE from 'three';
import { formatWhen } from '../data/format';
import type { TestRunSummary } from '../data/model';
import { tagInteractable } from '../interaction/Interactable';
import { LevelBuilder, type Area, type Level } from '../world/Level';
import { colorForStatus, hex, materials, statusColors } from '../world/materials';
import { addPortal } from '../world/Portal';
import { fit, MONO } from '../world/Sign';
import { createStation, TERMINAL_FOOTPRINT } from '../world/Terminal';

/**
 * Run Archive – the entry level, one step before a test run.
 *
 *   z=-6  ┌──[◊]──[◊]──[◊]──[◊]──[◊]──┐   gates to the 5 most recent runs
 *         │                            │
 *         │  [console]                 │   console: browse / filter ALL runs
 *         │              ▲ spawn       │
 *   z=+7  └────────────────────────────┘
 *
 * Gates give one-step access to what most people want (the latest runs); the
 * console scales to any number of runs without a longer walk.
 */

export interface LobbyCallbacks {
  enterRun(id: string): void;
  openRunSelector(): void;
}

export const GATE_COUNT = 5;
const ROOM: Area = { name: 'Run Archive', minX: -11, maxX: 11, minZ: -6, maxZ: 7 };
const GATE_X = [-8, -4, 0, 4, 8];

export function buildLobbyLevel(runs: TestRunSummary[], cb: LobbyCallbacks, returnFromRunId?: string): Level {
  const b = new LevelBuilder(5);
  const H = b.height;
  const gated = runs.slice(0, GATE_COUNT);

  b.room(ROOM, [[-6, -2], [0, -2], [6, -2], [-6, 3.5], [0, 3.5], [6, 3.5]], [[-5, 0.5], [5, 0.5]]);
  b.wallAlongX(ROOM.minZ, ROOM.minX, ROOM.maxX, gated.map((_, i) => ({ x: GATE_X[i], door: false, width: 2.2 })));
  b.wallAlongX(ROOM.maxZ, ROOM.minX, ROOM.maxX);
  b.wallAlongZ(ROOM.minX, ROOM.minZ, ROOM.maxZ);
  b.wallAlongZ(ROOM.maxX, ROOM.minZ, ROOM.maxZ);

  gated.forEach((run, i) => {
    const color = colorForStatus(run.status);
    const x = GATE_X[i];
    const field = addPortal(b, {
      x, z: ROOM.minZ, facing: 1, color,
      sign: { width: 3.4, height: 1.5, draw: (ctx, w, h) => drawGateSign(ctx, w, h, run, i === 0) },
      onEnter: () => cb.enterRun(run.id),
    });
    tagInteractable(field, {
      id: run.id,
      prompt: 'Enter test run',
      label: `#${run.buildNumber} ${run.jobName} – ${run.status}`,
      onInteract: () => cb.enterRun(run.id),
    });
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

  // Spawn: in front of the gate we came back from (facing away), else centre.
  const from = returnFromRunId ? gated.findIndex((r) => r.id === returnFromRunId) : -1;
  const spawn = from >= 0 ? { x: GATE_X[from], z: -3.6, yaw: Math.PI } : { x: 0, z: 4.5, yaw: 0 };
  return b.build('Run Archive', spawn);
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
