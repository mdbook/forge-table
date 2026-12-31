import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';

const where = vi.hoisted(() => ({ router: true, guest: false }));
vi.mock('../runtime', () => ({ runtime: () => ({ nextGame: () => {} }) }));
vi.mock('../net/token', () => ({ underRouter: () => where.router, guestTable: () => where.guest }));
vi.mock('./Panels', () => ({ AnvilMark: () => null }));
vi.mock('../lobby/DeckGallery', () => ({ DeckPickerSheet: () => null }));
vi.mock('./ImportPanel', () => ({ ImportPanel: () => null }));

import { useUi, type UiState } from '../store/uiStore';
import { StartScreen } from './StartScreen';

/** A server render reads the store's initial state (useSyncExternalStore's server snapshot), so seed that. */
const seed = (patch: Partial<UiState>) => Object.assign(useUi.getInitialState(), patch);
const lobby = { seat: 0 as const, you: 'alice', opponent: 'bob', youReady: true, oppReady: true };
const render = () => renderToStaticMarkup(createElement(StartScreen));

describe('StartScreen between two people', () => {
  it('has a way back to the lobby while a saved game waits for the other player', () => {
    Object.assign(where, { router: true, guest: false });
    seed({ status: 'open', pvp: { lobby: { ...lobby, resuming: true }, presence: null } });
    expect(render()).toContain('Waiting for bob');
    expect(render()).toContain('data-testid="to-lobby"');
  });

  it('has the same one before the game', () => {
    seed({ status: 'open', pvp: { lobby: { ...lobby, youReady: false, oppReady: false }, presence: null } });
    expect(render()).toContain('data-testid="to-lobby"');
  });

  it('has none for a guest or without a router, who have no lobby', () => {
    for (const w of [{ router: true, guest: true }, { router: false, guest: false }]) {
      Object.assign(where, w);
      seed({ status: 'open', pvp: { lobby: { ...lobby, resuming: true }, presence: null } });
      expect(render()).not.toContain('to-lobby');
    }
  });
});
