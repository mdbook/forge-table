/**
 * The live WebSocket to the sidecar. Sends `hello` with the client's motion settings, keeps
 * the RPC table, and reconnects with backoff. A reconnect gets a fresh `welcome` + `snapshot`, which the
 * Director treats as a resume (collapse). A page whose game was opened somewhere else doesn't reconnect: two pages
 * would keep taking the seat from each other.
 */
import {
  PROTOCOL_VERSION,
  type ActMsg,
  type ClientInfo,
  type ClientMessage,
  type ReplyMsg,
  type RpcMethod,
  type RpcResultMsg,
  type ServerMessage,
} from '@forge-table/protocol';
import type { ConnectionStatus, MessageSource, Refusal } from './source';

/** The server's close codes that retrying can't help: a bad token, and the game opened somewhere else. */
const UNAUTHORIZED = 4001;
const REPLACED = 4002;
/** Failed attempts in a row before the client asks why. */
const ASK_AFTER = 3;

export interface ConnectionOptions {
  url: string;
  /** The page's own address, asked over HTTP why the socket is refused. */
  page: string;
  token: string;
  client: () => ClientInfo;
}

export class LiveConnection implements MessageSource {
  readonly kind = 'live' as const;
  private ws: WebSocket | null = null;
  private onMessage: (m: ServerMessage) => void = () => {};
  private onStatus: (s: ConnectionStatus, refusal?: Refusal) => void = () => {};
  private rpcSeq = 0;
  private pending = new Map<string, { resolve: (v: unknown) => void; reject: (e: Error) => void }>();
  private closed = false;
  private retry = 0;
  private outbox: ClientMessage[] = [];
  /** The server said why it refuses the socket: that stays on screen between the attempts. */
  private refused = false;

  constructor(private readonly opts: ConnectionOptions) {}

  start(onMessage: (m: ServerMessage) => void, onStatus: (s: ConnectionStatus, refusal?: Refusal) => void): void {
    this.onMessage = onMessage;
    this.onStatus = onStatus;
    this.open();
  }

  private open(): void {
    if (this.closed) return;
    if (!this.refused) this.onStatus('connecting');
    const ws = new WebSocket(this.opts.url);
    this.ws = ws;
    ws.onopen = () => {
      this.retry = 0;
      this.refused = false;
      this.raw({ t: 'hello', proto: PROTOCOL_VERSION, token: this.opts.token, client: this.opts.client() });
      this.onStatus('open');
      for (const m of this.outbox.splice(0)) this.raw(m);
    };
    ws.onmessage = (ev) => {
      let msg: ServerMessage;
      try {
        msg = JSON.parse(String(ev.data)) as ServerMessage;
      } catch {
        return;
      }
      if (msg.t === 'rpcResult') {
        this.settleRpc(msg);
        return;
      }
      this.onMessage(msg);
    };
    ws.onclose = (ev) => {
      this.ws = null;
      if (!this.refused) this.onStatus(ev.code === REPLACED ? 'replaced' : ev.code === UNAUTHORIZED ? 'unauthorized' : 'closed');
      for (const p of this.pending.values()) p.reject(new Error('connection closed'));
      this.pending.clear();
      // The caller was just told they failed: sent later, an import would happen twice.
      this.outbox = this.outbox.filter((m) => m.t !== 'rpc');
      if (this.closed || ev.code === UNAUTHORIZED || ev.code === REPLACED) return;
      const delay = Math.min(5000, 250 * 2 ** this.retry++);
      if (this.retry >= ASK_AFTER) void this.askWhy();
      setTimeout(() => this.open(), delay);
    };
  }

  /**
   * A refused WebSocket never says why, but the page's own address does: the router answers 404 (over), 503 (paused or
   * still starting), 403 or 401 in plain text. Anything else (no answer, a proxy's error page) means the server is away.
   */
  private async askWhy(): Promise<void> {
    let why: Refusal | null = null;
    try {
      const res = await fetch(this.opts.page, { cache: 'no-store', redirect: 'manual' });
      const plain = !!res.headers.get('content-type')?.startsWith('text/plain');
      // A login proxy sends a signed-out browser to its sign-in page instead of answering 401.
      if (res.status === 401 || res.type === 'opaqueredirect') why = { status: 401, text: '' };
      else if (plain && [403, 404, 503].includes(res.status)) why = { status: res.status, text: await res.text() };
    } catch {
      // The server is away: keep retrying.
    }
    if (this.retry === 0 || this.closed) return; // connected meanwhile
    if (why) {
      this.refused = true;
      this.onStatus('refused', why);
    } else if (this.refused) {
      this.refused = false;
      this.onStatus('closed');
    }
  }

  private raw(m: ClientMessage): void {
    const json = JSON.stringify(m);
    if (this.ws && this.ws.readyState === WebSocket.OPEN) this.ws.send(json);
    else if (m.t !== 'ack' && m.t !== 'hello') this.outbox.push(m);
  }

  private settleRpc(m: RpcResultMsg): void {
    const p = this.pending.get(m.id);
    if (!p) return;
    this.pending.delete(m.id);
    if (m.ok) p.resolve(m.value);
    else p.reject(new Error(m.error ?? 'rpc failed'));
  }

  act(msg: ActMsg): void {
    this.raw(msg);
  }

  reply(msg: ReplyMsg): void {
    this.raw(msg);
  }

  rpc<T = unknown>(method: RpcMethod, params?: Record<string, unknown>): Promise<T> {
    const id = `r${++this.rpcSeq}`;
    return new Promise<T>((resolve, reject) => {
      this.pending.set(id, { resolve: resolve as (v: unknown) => void, reject });
      this.raw({ t: 'rpc', id, method, params: params ?? {} });
    });
  }

  ack(playedSeq: number, backlogMs: number, hidden: boolean): void {
    if (this.ws?.readyState === WebSocket.OPEN) this.raw({ t: 'ack', playedSeq, backlogMs: Math.round(backlogMs), hidden });
  }

  close(): void {
    this.closed = true;
    this.ws?.close();
  }
}
