import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AskMsg, ConfirmAsk, TextAsk } from '@forge-table/protocol';

const replies = vi.hoisted(() => [] as unknown[]);
vi.mock('../runtime', () => ({ runtime: () => ({ reply: (_ask: unknown, v: unknown) => replies.push(v) }) }));
vi.mock('./BattlefieldPeek', () => ({ useBattlefieldPeek: () => ({ className: '', inert: undefined }) }));
// A server render runs no effects: run them, so the overlays bind their keys on the window below.
vi.mock('react', async (original) => ({ ...(await original<typeof import('react')>()), useEffect: (run: () => void) => run() }));

import { useUi } from '../store/uiStore';
import { AskLayer } from './AskLayer';

/** A focused element that sits in `box` (a selector the page would find above it, or none). */
const focused = (box?: string) => ({ tagName: 'BUTTON', closest: (sel: string) => (box && sel.split(', ').includes(box) ? {} : null) });

/** Press a key with `target` focused; whether the browser's own press of the button still goes ahead. */
function press(key: string, target: object): boolean {
  const e = Object.assign(new Event('keydown', { cancelable: true }), { key });
  Object.defineProperty(e, 'target', { value: target });
  return window.dispatchEvent(e);
}

/** A server render reads the store's initial state, so the ask goes there. */
function open(ask: AskMsg) {
  Object.assign(useUi.getInitialState(), { asks: [ask] });
  renderToStaticMarkup(createElement(AskLayer));
}

const MAY: ConfirmAsk = { t: 'ask', seq: 1, id: 'q1', kind: 'confirm', message: 'Draw a card?', options: ['Yes', 'No'], default: 0 };
const NUMBER: TextAsk = { t: 'ask', seq: 1, id: 'q2', kind: 'text', numeric: true, message: 'Enter a number between 2 and 40:' };

beforeEach(() => {
  replies.length = 0;
  vi.stubGlobal('window', new EventTarget());
});
afterEach(() => vi.unstubAllGlobals());

describe('Enter in an overlay', () => {
  it('leaves a focused answer to the browser, and takes the default otherwise', () => {
    open(MAY);
    expect(press('Enter', focused('.answer'))).toBe(true);
    expect(replies).toEqual([]);
    expect(press('Enter', focused())).toBe(false);
    expect(replies).toEqual([0]);
  });

  it('still answers by number with an answer focused', () => {
    open(MAY);
    press('2', focused('.answer'));
    expect(replies).toEqual([1]);
  });

  it('leaves a focused Cancel in the X picker to the browser, and confirms from the ± buttons', () => {
    open(NUMBER);
    expect(press('Enter', focused('.pf-foot .btn'))).toBe(true);
    expect(replies).toEqual([]);
    expect(press('Enter', focused())).toBe(false);
    expect(replies).toHaveLength(1);
  });
});
