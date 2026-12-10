import type * as THREE from 'three';

/** Anything the player can aim at and activate with E. */
export interface Interactable {
  /** Stable id, e.g. the test case id for a test station. */
  id: string;
  /** Short verb phrase shown in the HUD, e.g. "Open diagnostics". */
  prompt: string;
  /** Secondary line in the HUD, e.g. the test name. */
  label: string;
  onInteract(): void;
  /** Visual feedback while the player aims at it. */
  setHighlighted?(on: boolean): void;
}

const KEY = 'interactable';

export function tagInteractable(obj: THREE.Object3D, it: Interactable): void {
  obj.traverse((o) => {
    o.userData[KEY] = it;
  });
}

export function interactableOf(obj: THREE.Object3D | null): Interactable | undefined {
  for (let o = obj; o; o = o.parent) {
    const it = o.userData[KEY] as Interactable | undefined;
    if (it) return it;
  }
  return undefined;
}
