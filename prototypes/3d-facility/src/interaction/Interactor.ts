import * as THREE from 'three';
import { interactableOf, type Interactable } from './Interactable';

/**
 * Casts a ray from the screen centre each frame and reports which
 * interactable (if any) the player is aiming at. Walls occlude: the ray hits
 * every solid object, and only the *first* hit counts.
 */
export class Interactor {
  focused: Interactable | undefined;
  private readonly raycaster = new THREE.Raycaster();
  private readonly centre = new THREE.Vector2(0, 0);

  constructor(
    private readonly camera: THREE.Camera,
    private solids: THREE.Object3D[] = [],
    readonly range = 2.6,
  ) {
    this.raycaster.far = range;
  }

  /** Swap the ray targets (when a new level is loaded). */
  setTargets(solids: THREE.Object3D[]): void {
    this.solids = solids;
    this.setFocus(undefined);
  }

  update(): void {
    this.raycaster.setFromCamera(this.centre, this.camera);
    const hit = this.raycaster.intersectObjects(this.solids, true)[0];
    this.setFocus(hit ? interactableOf(hit.object) : undefined);
  }

  /** Drops focus (e.g. when a modal opens). */
  clear(): void {
    this.setFocus(undefined);
  }

  private setFocus(next: Interactable | undefined): void {
    if (next === this.focused) return;
    this.focused?.setHighlighted?.(false);
    this.focused = next;
    next?.setHighlighted?.(true);
  }

  interact(): boolean {
    if (!this.focused) return false;
    this.focused.onInteract();
    return true;
  }
}
