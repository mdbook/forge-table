import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PromptBody } from '@forge-table/protocol';

const rt = vi.hoisted(() => ({ visibleAsks: () => [], director: { gameOver: null }, inputLive: true, primary: vi.fn(), secondary: vi.fn() }));
vi.mock('../runtime', () => ({ runtime: () => rt }));
// No DOM here: run the effect at once, so the hook binds its keys on the window below.
vi.mock('react', async (original) => ({ ...(await original<typeof import('react')>()), useEffect: (run: () => void) => run() }));

import { useUi } from '../store/uiStore';
import { useKeyboard } from './Actions';

const button = (box?: string) => ({ tagName: 'BUTTON', closest: (sel: string) => (box && sel.split(', ').includes(box) ? {} : null) });

/** Press a key with `target` focused; whether the browser's own press of the button still goes ahead. */
function press(key: string, target: object): boolean {
  const e = Object.assign(new Event('keydown', { cancelable: true }), { key });
  Object.defineProperty(e, 'target', { value: target });
  return window.dispatchEvent(e);
}

const CONFIRM: PromptBody = { pid: 1, kind: 'confirm', message: 'Draw a card?', ok: { label: 'Yes', enabled: true }, cancel: { label: 'No', enabled: true }, focusOk: true, selectable: [], highlighted: [], weak: {} };

beforeEach(() => {
  vi.stubGlobal('window', new EventTarget());
  vi.stubGlobal('HTMLInputElement', class {});
  rt.primary.mockClear();
  rt.secondary.mockClear();
  useKeyboard();
});
afterEach(() => vi.unstubAllGlobals());

describe('useKeyboard', () => {
  it('leaves every key to the page outside a match (Start, Import, the deck picker)', () => {
    useUi.setState({ inMatch: false, prompt: null });
    for (const key of ['Enter', ' ', 'Backspace']) expect(press(key, button())).toBe(true);
    expect(rt.primary).not.toHaveBeenCalled();
    expect(rt.secondary).not.toHaveBeenCalled();
  });

  it('drives the table in a match', () => {
    useUi.setState({ inMatch: true, prompt: null });
    expect(press('Enter', button())).toBe(false);
    expect(rt.primary).toHaveBeenCalledTimes(1);
  });

  it('leaves Enter on a focused answer of a yes/no prompt to that answer', () => {
    useUi.setState({ inMatch: true, prompt: CONFIRM });
    expect(press('Enter', button('.answer'))).toBe(true);
    expect(rt.primary).not.toHaveBeenCalled();
    expect(press('Enter', button())).toBe(false);
    expect(rt.primary).toHaveBeenCalledTimes(1);
  });
});
