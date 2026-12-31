/**
 * Where server messages come from and where client messages go: the live WebSocket or a recorded replay.
 * The rest of the client only sees this interface.
 */
import type { ActMsg, ReplyMsg, RpcMethod, ServerMessage } from '@forge-table/protocol';

/**
 * `closed` is retried by itself, and so is `refused` (the server answers, but not with this game: see Refusal).
 * `replaced` (opened somewhere else) and `unauthorized` (bad token) stay as they are until the page is loaded again.
 */
export type ConnectionStatus = 'connecting' | 'open' | 'closed' | 'refused' | 'replaced' | 'unauthorized' | 'replay';

/** Why the server refuses the socket: its HTTP status for the page (401: signed out) and its own words, if any. */
export interface Refusal {
  status: number;
  text: string;
}

export interface MessageSource {
  readonly kind: 'live' | 'replay';
  /** Start delivering messages to `onMessage`. */
  start(onMessage: (m: ServerMessage) => void, onStatus: (s: ConnectionStatus, refusal?: Refusal) => void): void;
  act(msg: ActMsg): void;
  reply(msg: ReplyMsg): void;
  rpc<T = unknown>(method: RpcMethod, params?: Record<string, unknown>): Promise<T>;
  /** Report playback progress (the ack), sent from a timer at ~20 Hz. */
  ack(playedSeq: number, backlogMs: number, hidden: boolean): void;
  /** Replays only: feed more messages when the playhead has room (called every frame). */
  pump?(): void;
  close(): void;
}
