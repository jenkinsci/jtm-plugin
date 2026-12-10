import { el, q } from './Hud';

export interface ScreenAction {
  label: string;
  onClick(): void;
}

/** Full-screen start / pause screen. A click on it is the user gesture that grabs the mouse. */
export class ScreenOverlay {
  private readonly root: HTMLElement;
  private readonly title: HTMLElement;
  private readonly sub: HTMLElement;
  private readonly primary: HTMLElement;
  private readonly actions: HTMLElement;
  private readonly keys: HTMLElement;
  onActivate: () => void = () => {};

  constructor(parent: HTMLElement) {
    this.root = el('div', 'screen');
    this.root.innerHTML = `
      <div class="screen-card">
        <div class="screen-kicker">JTM 3D MODE</div>
        <h1 data-title>Test Facility</h1>
        <p data-sub></p>
        <button type="button" class="screen-btn" data-primary>Click to enter</button>
        <div class="screen-actions" data-actions></div>
        <div class="screen-keys" data-keys>
          <span><span class="key">W</span><span class="key">A</span><span class="key">S</span><span class="key">D</span> move</span>
          <span><span class="key">Mouse</span> look</span>
          <span><span class="key">←</span><span class="key">→</span> turn</span>
          <span><span class="key">Shift</span> sprint</span>
          <span><span class="key">E</span> interact</span>
          <span><span class="key">N</span> next failure</span>
          <span><span class="key">M</span> map</span>
          <span><span class="key">Esc</span> menu</span>
        </div>
      </div>
      <div class="screen-hint"><span class="key">Click</span> to continue</div>`;
    parent.appendChild(this.root);
    this.title = q(this.root, '[data-title]');
    this.sub = q(this.root, '[data-sub]');
    this.primary = q(this.root, '[data-primary]');
    this.actions = q(this.root, '[data-actions]');
    this.keys = q(this.root, '[data-keys]');
    this.root.addEventListener('click', () => this.onActivate());
  }

  /** Shows the screen. A click anywhere activates; actions are extra buttons. */
  show(title: string, sub: string, primary = 'Click to enter', actions: ScreenAction[] = []): void {
    this.title.textContent = title;
    this.sub.textContent = sub;
    this.primary.textContent = primary;
    this.actions.replaceChildren(
      ...actions.map((a) => {
        const b = el('button', 'screen-btn secondary');
        b.type = 'button';
        b.textContent = a.label;
        b.addEventListener('click', (e) => {
          e.stopPropagation(); // don't also trigger onActivate
          a.onClick();
        });
        return b;
      }),
    );
    this.root.classList.remove('compact');
    this.root.hidden = false;
  }

  /**
   * Minimal "click to continue" over the still visible world. Used when a
   * dialog was closed with Esc: browsers don't treat Esc as a user gesture, so
   * the mouse can't be re-captured without one more click.
   */
  showHint(): void {
    this.root.classList.add('compact');
    this.root.hidden = false;
  }

  /** The key legend is pointless where there is no keyboard. */
  setKeysVisible(visible: boolean): void {
    this.keys.style.display = visible ? '' : 'none';
  }

  hide(): void {
    this.root.hidden = true;
  }
}
