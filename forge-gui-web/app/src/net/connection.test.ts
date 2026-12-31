import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ClientInfo } from '@forge-table/protocol';
import { LiveConnection } from './connection';
import type { ConnectionStatus, Refusal } from './source';

class FakeSocket {
  static readonly OPEN = 1;
  static all: FakeSocket[] = [];
  readyState = 0;
  sent: Array<{ t: string; method?: string; kind?: string }> = [];
  onopen: () => void = () => {};
  onclose: (e: { code: number }) => void = () => {};
  constructor() {
    FakeSocket.all.push(this);
  }
  send(s: string) {
    this.sent.push(JSON.parse(s));
  }
  open() {
    this.readyState = 1;
    this.onopen();
  }
  drop(code = 1006) {
    this.readyState = 3;
    this.onclose({ code });
  }
}
const last = () => FakeSocket.all[FakeSocket.all.length - 1]!;

const plain = (status: number, text: string) => new Response(text, { status, headers: { 'content-type': 'text/plain; charset=utf-8' } });
let answer: () => Response;
let seen: Array<ConnectionStatus | [ConnectionStatus, Refusal]>;

function connect(): LiveConnection {
  const c = new LiveConnection({ url: 'ws://x/m/ab/ws', page: '/m/ab/', token: 't', client: () => ({}) as ClientInfo });
  c.start(() => {}, (s, refusal) => seen.push(refusal ? [s, refusal] : s));
  return c;
}

/** The next attempt is made and refused `n` times. */
async function refuse(n: number): Promise<void> {
  for (let i = 0; i < n; i++) {
    last().drop();
    await vi.advanceTimersByTimeAsync(5000);
  }
}

beforeEach(() => {
  vi.useFakeTimers();
  FakeSocket.all = [];
  seen = [];
  answer = () => {
    throw new TypeError('no server');
  };
  vi.stubGlobal('WebSocket', FakeSocket);
  vi.stubGlobal('fetch', vi.fn(async () => answer()));
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('live connection', () => {
  it('reconnects after a drop, with a new hello', async () => {
    connect();
    last().open();
    last().drop();
    await vi.advanceTimersByTimeAsync(5000);
    expect(FakeSocket.all).toHaveLength(2);
    last().open();
    expect(last().sent.map((m) => m.t)).toEqual(['hello']);
    expect(seen).toEqual(['connecting', 'open', 'closed', 'connecting', 'open']);
  });

  it('stays away once the game was opened somewhere else, or its token is refused', async () => {
    for (const [code, status] of [[4002, 'replaced'], [4001, 'unauthorized']] as const) {
      FakeSocket.all = [];
      connect();
      last().open();
      last().drop(code);
      await vi.advanceTimersByTimeAsync(60_000);
      expect(FakeSocket.all).toHaveLength(1);
      expect(seen[seen.length - 1]).toBe(status);
    }
  });

  it('keeps retrying without a reason while the server is away, or a proxy answers for it', async () => {
    connect();
    await refuse(4);
    answer = () => new Response('<h1>Service unavailable</h1>', { status: 503, headers: { 'content-type': 'text/html' } });
    await refuse(2);
    expect(fetch).toHaveBeenCalled();
    expect(new Set(seen)).toEqual(new Set(['connecting', 'closed']));
  });

  it("says why the server refuses the game, holds that between attempts, and connects once it's back", async () => {
    connect();
    last().open();
    answer = () => plain(503, 'It was saved. Resume it from the lobby.');
    await refuse(3);
    const why: [ConnectionStatus, Refusal] = ['refused', { status: 503, text: 'It was saved. Resume it from the lobby.' }];
    expect(seen[seen.length - 1]).toEqual(why);
    const from = seen.length;
    await refuse(3);
    expect(seen.slice(from).every((s) => Array.isArray(s) && s[0] === 'refused')).toBe(true);
    last().open(); // resumed
    expect(seen[seen.length - 1]).toBe('open');
  });

  it('tells a signed-out player so, whether the server or a login proxy answers', async () => {
    for (const res of [plain(401, 'not signed in'), { status: 0, type: 'opaqueredirect', headers: new Headers() } as Response]) {
      answer = () => res;
      connect();
      await refuse(3);
      expect(seen[seen.length - 1]).toEqual(['refused', { status: 401, text: '' }]);
    }
  });

  it('never sends a request it has already answered with an error; acts still go', async () => {
    const c = connect();
    last().open();
    last().drop();
    await vi.advanceTimersByTimeAsync(5000);
    const failed = expect(c.rpc('decks.import', { text: '20 Island' })).rejects.toThrow('connection closed');
    c.act({ t: 'act', kind: 'concede' });
    last().drop();
    await failed;
    await vi.advanceTimersByTimeAsync(5000);
    last().open();
    expect(last().sent.map((m) => m.method ?? m.kind ?? m.t)).toEqual(['hello', 'concede']);
  });
});
