import { el } from './Hud';

/** Full-screen fade used for level transitions (hides the rebuild hitch). */
export class Fader {
  private readonly root: HTMLElement;
  private readonly label: HTMLElement;

  constructor(parent: HTMLElement) {
    this.root = el('div', 'fader');
    this.label = el('div', 'fader-label');
    this.root.appendChild(this.label);
    parent.appendChild(this.root);
  }

  /** Fades to black and resolves when fully covered. */
  out(label: string): Promise<void> {
    this.label.textContent = label;
    this.root.classList.add('on');
    return wait(260);
  }

  in(): Promise<void> {
    this.root.classList.remove('on');
    return wait(260);
  }
}

const wait = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
