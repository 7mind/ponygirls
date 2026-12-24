import type { Command, Entry, Result, Session, Target } from '../../generated/typescript/reins/api/index.js';
import type { Answer, Network, NetworkAction, Snapshot } from './model.js';

export type Signal = { state: 'live'; roster: Session[] } | { state: Exclude<Snapshot['connection'], 'live'> };
/** What the server says of the watched route's tail: `reset` replaces what was said before, otherwise it follows it. */
export interface Tail { readonly route: string; readonly reset: boolean; readonly entries: readonly Entry[] }
export interface Listener {
  signal(event: Signal): void;
  transcript(tail: Tail): void;
}
export type Dispatch = (target: Target, command: Command) => Promise<Answer<Result>>;
export type Manage = (action: NetworkAction) => Promise<Answer<Network>>;

export interface Link {
  start(listener: Listener): void;
  call: Dispatch;
  network: Manage;
  /** The one route whose tail this connection is to be sent, or none. A connection starts with none. */
  watch(route: string | null): void;
  reconnect(): void;
  close(): void;
}

/** An in-process bridge, with no browser, timer or server dependency. */
export class LocalLink implements Link {
  private listener: Listener | null = null;
  private roster: Session[] = [];
  private connected = false;
  private readonly dispatch: Dispatch;
  private readonly manage: Manage;
  /** Every watch this link was asked for, in order: a server forgets the watch of a connection that ended. */
  readonly watches: (string | null)[] = [];

  constructor(dispatch: Dispatch, manage: Manage) {
    this.dispatch = dispatch;
    this.manage = manage;
  }
  start(listener: Listener): void { this.listener = listener; }
  publish(roster: Session[]): void {
    this.connected = true;
    this.roster = roster;
    this.listener?.signal({ state: 'live', roster });
  }
  disconnect(): void { this.signal('lost'); }
  /** Ends the connection in the state the server left it in. */
  signal(state: 'lost' | 'signed-out' | 'incompatible'): void {
    this.connected = false;
    this.listener?.signal({ state });
  }
  watch(route: string | null): void { if (this.connected) this.watches.push(route); }
  /** The server's part: says what it holds of a route's tail. */
  say(route: string, reset: boolean, entries: readonly Entry[]): void { if (this.connected) this.listener?.transcript({ route, reset, entries }); }
  async call(target: Target, command: Command): Promise<Answer<Result>> {
    return this.connected ? this.dispatch(target, command) : { ok: false, error: 'offline' };
  }
  async network(action: NetworkAction): Promise<Answer<Network>> {
    return this.connected ? this.manage(action) : { ok: false, error: 'offline' };
  }
  reconnect(): void { this.publish(this.roster); }
  close(): void { this.listener = null; this.connected = false; this.roster = []; }
}
