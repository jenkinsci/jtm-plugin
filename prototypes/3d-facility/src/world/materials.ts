import * as THREE from 'three';
import { ceilingMaps, floorMaps, wallMaps } from './textures';

const floor = floorMaps();
const wall = wallMaps();
const ceiling = ceilingMaps();

/**
 * Shared materials – reused across meshes and levels (never disposed with a
 * level, see disposeLevel). Emissive intensities > 1 feed the bloom pass.
 */
export const materials = {
  floor: new THREE.MeshStandardMaterial({
    color: 0x8a939e, map: floor.map, bumpMap: floor.bump, bumpScale: 1.2, roughness: 0.42, metalness: 0.55,
  }),
  ceiling: new THREE.MeshStandardMaterial({
    color: 0x5a616b, map: ceiling.map, bumpMap: ceiling.bump, bumpScale: 1, roughness: 0.9, metalness: 0.2,
  }),
  wall: new THREE.MeshStandardMaterial({
    color: 0x7d8794, map: wall.map, bumpMap: wall.bump, bumpScale: 1.5, roughness: 0.62, metalness: 0.35,
  }),
  trim: new THREE.MeshStandardMaterial({ color: 0x4a535f, roughness: 0.35, metalness: 0.8 }),
  prop: new THREE.MeshStandardMaterial({ color: 0x3e4651, roughness: 0.45, metalness: 0.65 }),
  doorPanel: new THREE.MeshStandardMaterial({ color: 0x5b6572, roughness: 0.35, metalness: 0.75 }),
  lightPanel: new THREE.MeshStandardMaterial({ color: 0x000000, emissive: 0xe4eeff, emissiveIntensity: 1.5 }),
  accentCyan: new THREE.MeshStandardMaterial({ color: 0x000000, emissive: 0x2ad4ff, emissiveIntensity: 1.25 }),
  coveStrip: new THREE.MeshStandardMaterial({ color: 0x000000, emissive: 0x2a9dff, emissiveIntensity: 1.1 }),
};

export const sharedMaterials = new Set<THREE.Material>(Object.values(materials));

/** Result status colours, used for emissive accents and signage. */
export const statusColors = {
  PASSED: 0x2ee59d,
  FAILED: 0xff3b4e,
  UNSTABLE: 0xffc23d,
  SKIPPED: 0x8a94a3,
  RUNNING: 0x2ad4ff,
} as const;

/** Maps result / run status strings to a display colour. */
export function colorForStatus(status: string): number {
  switch (status) {
    case 'PASSED':
    case 'FALSE_POSITIVE':
      return statusColors.PASSED;
    case 'FAILED':
    case 'BLOCKED':
      return statusColors.FAILED;
    case 'PARTIAL':
      return statusColors.UNSTABLE;
    case 'RUNNING':
    case 'PENDING':
      return statusColors.RUNNING;
    default:
      return statusColors.SKIPPED;
  }
}

export const hex = (c: number): string => '#' + c.toString(16).padStart(6, '0');

/**
 * Triage colours (investigation progress). Deliberately not status colours:
 * an investigated failure is still FAILED, so red stays on the station and
 * only the floor ring / tag change.
 */
export const triageColors = {
  NOT_INVESTIGATED: 0xff3b4e,
  INVESTIGATED: 0xffa12e,
} as const;
