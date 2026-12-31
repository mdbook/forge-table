import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { BeatMsg, MatchStartParams, PromptMsg, PvpWelcome, ServerMessage, SnapshotMsg, WelcomeMsg } from '@forge-table/protocol';
import { Director } from './director/director';
import { rememberedDeck } from './lobby/pvp';
import type { ConnectionStatus, Refusal } from './net/source';
import { Runtime } from './runtime';
import { useUi } from './store/uiStore';
import { VirtualClock } from './util/clock';

/** The Runtime without its canvas and timers: messages in, store and Director out. */
interface Bare {
  director: Director;
  onMessage(m: ServerMessage): void;
  onStatus(status: ConnectionStatus, refusal?: Refusal): void;
  startMatch(params: MatchStartParams): Promise<void>;
}
type Rpc = (method: string) => Promise<unknown>;

const clock = new VirtualClock(1000);
const lists: Rpc = async (method) => (method === 'decks.list' ? ['A', 'B'] : method === 'ai.profiles' ? ['Default'] : undefined);
const dropped: Rpc = async () => {
  throw new Error('connection closed');
};
let rpc: Rpc;

function bare(): Bare {
  return Object.assign(Object.create(Runtime.prototype) as object, {
    clock,
    config: {},
    director: new Director({ clock }),
    source: { kind: 'live', rpc: (method: string) => rpc(method) },
  }) as unknown as Bare;
}

const welcome = (extra: Partial<WelcomeMsg> = {}): WelcomeMsg => ({
  t: 'welcome', proto: 1, session: 's1', forgeVersion: '2', features: [], match: false, defaults: { ai: 'Default' }, ...extra,
});
const pvp: PvpWelcome = { seat: 1, you: 'bob', opponent: 'alice', oppReady: false, youReady: false };
const snapshot = (seq: number): SnapshotMsg => ({
  t: 'snapshot', seq, viewer: 'p0', game: { turn: 0, phase: 'MAIN1', playerTurn: 'p0', stack: [] },
  players: { p0: { id: 'p0', life: 20, zones: {} }, p1: { id: 'p1', life: 20, zones: {} } }, cards: {}, asks: [], stops: {},
});
const phase = (seq: number): BeatMsg => ({ t: 'beat', seq, kind: 'phase', patch: { game: { turn: 9, phase: 'MAIN1', playerTurn: 'p0', stack: [] } } });
const mulligan: PromptMsg = {
  t: 'prompt', seq: 1, pid: 1, kind: 'mulligan', message: '', ok: { label: 'Keep', enabled: true }, cancel: { label: 'Mulligan', enabled: true },
  focusOk: true, selectable: [], highlighted: [], weak: {},
};

const initial = useUi.getState();
const settled = () => new Promise((r) => setTimeout(r, 0));

beforeEach(() => {
  rpc = lists;
  useUi.setState(initial, true);
  const store = new Map<string, string>();
  vi.stubGlobal('window', { location: { pathname: '/m/ab12/' } });
  vi.stubGlobal('sessionStorage', {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => void store.set(k, v),
    removeItem: (k: string) => void store.delete(k),
  });
});

afterEach(() => vi.unstubAllGlobals());

describe('runtime: a reconnect', () => {
  it('into a rematch shows its first prompt although the game before got far', async () => {
    const rt = bare();
    const step = (ms: number) => {
      for (let t = 0; t < ms; t += 16) {
        clock.advance(16);
        rt.director.update();
      }
    };
    rt.onMessage(welcome({ match: true, pvp }));
    rt.onMessage(snapshot(0));
    for (let seq = 1; seq <= 300; seq++) rt.onMessage(phase(seq));
    step(30_000);
    expect(rt.director.playedSeq).toBe(300);
    // The socket dropped, the opponent asked for a rematch, the same game process has no match for this seat.
    rt.onMessage(welcome({ match: false, pvp }));
    rt.onMessage(snapshot(0));
    step(48);
    rt.onMessage(mulligan);
    step(100);
    expect(rt.director.prompt?.kind).toBe('mulligan');
    await settled();
  });

  it('after a restart takes the restart banner away', () => {
    const rt = bare();
    rt.onMessage({ t: 'notice', kind: 'restart', seconds: 60 });
    expect(useUi.getState().restartAt).not.toBeNull();
    rt.onMessage(welcome({ match: true, session: 's2' }));
    expect(useUi.getState().restartAt).toBeNull();
    // A game that didn't survive it: the server is back and says so.
    rt.onMessage({ t: 'notice', kind: 'restart', seconds: 0 });
    rt.onStatus('closed');
    expect(useUi.getState().restartAt).not.toBeNull();
    rt.onStatus('refused', { status: 404, text: 'It ended.' });
    expect(useUi.getState()).toMatchObject({ restartAt: null, status: 'refused', refusal: { status: 404 } });
  });

  it("clears the start screen's error once the decks are there", async () => {
    for (const extra of [{}, { pvp: { ...pvp, youReady: true } }]) {
      const rt = bare();
      rpc = dropped;
      rt.onMessage(welcome(extra));
      await settled();
      expect(useUi.getState().start.error).toBe('connection closed');
      rpc = lists;
      rt.onMessage(welcome(extra));
      await settled();
      expect(useUi.getState().start).toMatchObject({ decks: ['A', 'B'] });
      expect(useUi.getState().start.error).toBeUndefined();
    }
  });
});

describe('runtime: a two-player game', () => {
  it('remembers the deck changed on the start screen, so a reload shows it', async () => {
    sessionStorage.setItem('forge-table.pvpDeck.ab12', 'A');
    const rt = bare();
    rt.onMessage(welcome({ pvp: { ...pvp, youReady: true } }));
    await settled();
    expect(useUi.getState().start.deck).toBe('A');
    await rt.startMatch({ deck: 'B' });
    expect(rememberedDeck('ab12')).toBe('B');
    // The reload: a new page with nothing but this tab's memory.
    useUi.setState(initial, true);
    bare().onMessage(welcome({ pvp: { ...pvp, youReady: true } }));
    await settled();
    expect(useUi.getState().start.deck).toBe('B');
  });

  it('keeps the remembered deck when the server refuses the new one', async () => {
    sessionStorage.setItem('forge-table.pvpDeck.ab12', 'A');
    const rt = Object.assign(bare(), { toast: () => {} });
    useUi.setState({ pvp: { lobby: pvp, presence: null } });
    rpc = dropped;
    await rt.startMatch({ deck: 'B' });
    expect(rememberedDeck('ab12')).toBe('A');
  });
});
