import type { Command, Result, Session, Target } from '../../generated/typescript/reins/api/index.js';
import type { Answer, Network, NetworkAction, Snapshot } from './model.js';

export type Signal = { state: 'live'; roster: Session[] } | { state: Exclude<Snapshot['connection'], 'live'> };
export type Listen = (event: Signal) => void;
export type Dispatch = (target: Target, command: Command) => Promise<Answer<Result>>;
export type Manage = (action: NetworkAction) => Promise<Answer<Network>>;

export interface Link {
  start(receive: Listen): void;
  call: Dispatch;
  network: Manage;
  reconnect(): void;
  close(): void;
}

/** An in-process bridge, with no browser, timer or server dependency. */
export class LocalLink implements Link {
  private listener: Listen | null = null;
  private roster: Session[] = [];
  private connected = false;
  private readonly dispatch: Dispatch;
  private readonly manage: Manage;

  constructor(dispatch: Dispatch, manage: Manage) {
    this.dispatch = dispatch;
    this.manage = manage;
  }
  start(receive: Listen): void { this.listener = receive; }
  publish(roster: Session[]): void {
    this.connected = true;
    this.roster = roster;
    this.listener?.({ state: 'live', roster });
  }
  disconnect(): void {
    this.connected = false;
    this.listener?.({ state: 'lost' });
  }
  async call(target: Target, command: Command): Promise<Answer<Result>> {
    return this.connected ? this.dispatch(target, command) : { ok: false, error: 'offline' };
  }
  async network(action: NetworkAction): Promise<Answer<Network>> {
    return this.connected ? this.manage(action) : { ok: false, error: 'offline' };
  }
  reconnect(): void { this.publish(this.roster); }
  close(): void { this.listener = null; this.connected = false; this.roster = []; }
}
