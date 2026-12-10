/**
 * Keyboard state + accumulated mouse look delta.
 * Uses KeyboardEvent.code (physical key) so WASD also works on QWERTZ/AZERTY.
 */
const MAX_MOUSE_DELTA = 300; // px per event

export class Input {
  private readonly down = new Set<string>();
  private mouseDX = 0;
  private mouseDY = 0;
  private readonly pressHandlers = new Map<string, Array<(e: KeyboardEvent) => void>>();

  constructor(private readonly lockTarget: HTMLElement) {
    window.addEventListener('keydown', (e) => {
      // Typing in a text field (log filter, run search) must not trigger
      // shortcuts – except Escape, which still closes things.
      if (isEditable(e.target) && e.code !== 'Escape') return;
      this.down.add(e.code);
      if (!e.repeat) this.pressHandlers.get(e.code)?.forEach((h) => h(e));
    });
    window.addEventListener('keyup', (e) => this.down.delete(e.code));
    window.addEventListener('blur', () => this.down.clear());
    // Chromium sometimes reports a huge bogus movement (cursor → centre) on the
    // first mousemove after locking, and occasional spikes afterwards. Drop
    // the first event after each lock change and anything implausibly large.
    let skipNext = false;
    document.addEventListener('pointerlockchange', () => {
      skipNext = true;
      this.mouseDX = 0;
      this.mouseDY = 0;
    });
    document.addEventListener('mousemove', (e) => {
      if (!this.pointerLocked) return;
      if (skipNext) {
        skipNext = false;
        return;
      }
      if (Math.abs(e.movementX) > MAX_MOUSE_DELTA || Math.abs(e.movementY) > MAX_MOUSE_DELTA) return;
      this.mouseDX += e.movementX;
      this.mouseDY += e.movementY;
    });
  }

  get pointerLocked(): boolean {
    return document.pointerLockElement === this.lockTarget;
  }

  isDown(code: string): boolean {
    return this.down.has(code);
  }

  /** Fires once per physical key press (no auto-repeat). */
  onPress(code: string, handler: (e: KeyboardEvent) => void): void {
    const list = this.pressHandlers.get(code) ?? [];
    list.push(handler);
    this.pressHandlers.set(code, list);
  }

  /** Returns and resets the mouse movement since the last call. */
  consumeMouse(): { dx: number; dy: number } {
    const d = { dx: this.mouseDX, dy: this.mouseDY };
    this.mouseDX = 0;
    this.mouseDY = 0;
    return d;
  }

  clearKeys(): void {
    this.down.clear();
  }

  /** Must be called from a user gesture (click / key press other than Escape). */
  async requestLock(): Promise<boolean> {
    try {
      await this.lockTarget.requestPointerLock();
      return true;
    } catch {
      return false;
    }
  }

  releaseLock(): void {
    if (this.pointerLocked) document.exitPointerLock();
  }
}

function isEditable(t: EventTarget | null): boolean {
  return t instanceof HTMLElement && (t.isContentEditable || t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.tagName === 'SELECT');
}
