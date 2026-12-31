import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { GameOverMsg } from '@forge-table/protocol';
import { useUi, type UiState } from '../store/uiStore';
import { ConnectionBadge, connectionView } from './TableHud';

afterEach(() => vi.unstubAllGlobals());

/** A server render reads the store's initial state (useSyncExternalStore's server snapshot), so seed that. */
function render(patch: Partial<UiState>, pathname = '/m/ab12/'): string {
  vi.stubGlobal('window', { location: { pathname } });
  Object.assign(useUi.getInitialState(), { refusal: null, gameOver: null }, patch);
  return renderToStaticMarkup(createElement(ConnectionBadge));
}

describe('connection line and panel', () => {
  it('says nothing while connected, and a line while it sorts itself out', () => {
    expect(render({ status: 'open' })).toBe('');
    expect(render({ status: 'replay' })).toBe('');
    expect(render({ status: 'connecting' })).toContain('Connecting to the server…');
    expect(render({ status: 'closed' })).toContain('Disconnected, retrying…');
  });

  it('never says it is retrying when it is not', () => {
    for (const status of ['unauthorized', 'replaced'] as const) expect(render({ status })).not.toContain('retrying');
  });

  it('says the game is open somewhere else, with a button to take it back', () => {
    const html = render({ status: 'replaced' });
    expect(html).toContain('Open somewhere else');
    expect(html).toContain('Play here');
  });

  it('says why the server refuses a game, with the way to the lobby', () => {
    const html = render({ status: 'refused', refusal: { status: 503, text: 'It was saved. Resume it from the lobby.' } });
    expect(html).toContain('It was saved. Resume it from the lobby.');
    expect(html).toContain('href="/"');
    expect(connectionView('refused', { status: 404, text: 'It ended.' }, false)).toMatchObject({ title: 'This game is over', lobby: true });
    expect(connectionView('refused', { status: 401, text: '' }, false)).toMatchObject({ reload: 'Sign in' });
  });

  it('never sends a guest to the lobby', () => {
    for (const status of [403, 404, 503]) {
      const html = render({ status: 'refused', refusal: { status, text: status === 503 ? 'Resume it from the lobby.' : 'Closed.' } }, '/g/ab12/');
      expect(html).not.toContain('href="/"');
      expect(html).not.toContain('lobby.');
    }
  });

  it("keeps a finished game's result readable", () => {
    const html = render({ status: 'refused', refusal: { status: 404, text: 'It ended.' }, gameOver: { won: true } as GameOverMsg });
    expect(html).toContain('This game is over');
    expect(html).not.toContain('scrim');
  });
});
