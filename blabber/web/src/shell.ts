/**
 * The page's shell: who is signed in, and the workspace of that account. Every identity read belongs to the transition
 * that started it: a newer read or any change of the shell aborts it, and its answer is applied only while it is still
 * the newest (`generation`), so a late answer of an earlier shell or account can neither end a newer workspace nor
 * start one after a newer sign-out. Only the shell creates workspaces, and only from the read that is current.
 */
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { Aborted, ApiFailure, FAILURE_CODE, NetworkFailure, type Api } from "./api.ts";
import type { LiveRuntime } from "./live.ts";
import { Workspace, type Clock, type WorkspaceEnd, type WorkspaceTiming } from "./workspace.ts";

/**
 * `unreachable`: the first identity read got no answer or an error (at load). `refused`: the server refuses the page
 * (`forbidden`: its origin or host is not the service's). `signed-in`: `previous` names the account whose workspace
 * this one replaced in this browser (view 3e), if another.
 */
export type ShellState =
  | { kind: "booting" }
  | { kind: "signed-out" }
  | { kind: "unreachable"; message: string }
  | { kind: "refused"; message: string }
  | { kind: "signed-in"; workspace: Workspace; previous: string | null };

export interface ShellDeps {
  api: Api;
  clock: Clock;
  /** The live socket of each workspace; `null` in tests that drive hints themselves. */
  live: LiveRuntime | null;
  timing: WorkspaceTiming;
  /** The page signed out by itself: the account module tears its area down (`account:invalidate`, `signed-out`). */
  signedOut(): void;
  /** A workspace's socket opened again: the account module re-reads its authority. */
  reconnected(): void;
}

export class Shell {
  private readonly deps: ShellDeps;
  private state: ShellState = { kind: "booting" };
  private generation = 0;
  private reading: AbortController | null = null;
  /** The account of the last workspace whose credential ended: told apart from the one signed in after it. */
  private ended: string | null = null;
  private readonly listeners = new Set<() => void>();

  constructor(deps: ShellDeps) { this.deps = deps; }

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  snapshot = (): ShellState => this.state;

  /** At load, after Retry, and when the account module says the account may have changed: who is signed in now. */
  identify(): void {
    const generation = this.bump();
    const controller = new AbortController();
    this.reading = controller;
    if (this.state.kind === "unreachable" || this.state.kind === "refused") this.set({ kind: "booting" }, false);
    this.deps.api.call("whoami", null, undefined, controller.signal).then(
      (identity) => { if (generation === this.generation) this.signedIn(identity); },
      (error: unknown) => { if (generation === this.generation) this.failed(error); },
    );
  }

  /** The page goes away: no read under way applies, the workspace ends. */
  dispose(): void {
    this.bump();
    if (this.state.kind === "signed-in") this.state.workspace.dispose();
  }

  /** A newer transition: the identity read under way is aborted and its answer will not be applied. */
  private bump(): number {
    this.reading?.abort();
    this.reading = null;
    return ++this.generation;
  }

  private set(next: ShellState, transition: boolean): void {
    if (transition) this.bump();
    const previous = this.state;
    if (previous.kind === "signed-in" && (next.kind !== "signed-in" || next.workspace !== previous.workspace)) previous.workspace.dispose();
    this.state = next;
    for (const listener of [...this.listeners]) listener();
  }

  private signedIn(identity: Identity): void {
    this.reading = null;
    const current = this.state;
    if (current.kind === "signed-in" && current.workspace.snapshot().identity.userId === identity.userId) return;
    const before = current.kind === "signed-in" ? current.workspace.snapshot().identity.userId : this.ended;
    this.start(identity, before !== null && before !== identity.userId ? before : null);
  }

  private failed(error: unknown): void {
    this.reading = null;
    if (error instanceof Aborted) return;
    if (error instanceof ApiFailure && error.code === FAILURE_CODE.unauthorized) { this.signOut(); return; }
    if (error instanceof ApiFailure && error.code === FAILURE_CODE.forbidden) { this.set({ kind: "refused", message: error.message }, true); return; }
    if (!(error instanceof ApiFailure || error instanceof NetworkFailure)) throw error;
    // Without an answer the shell stays as it is: a workspace goes on, a signed-out page stays signed out; only at load
    // is there nothing to show but that the server cannot be reached.
    if (this.state.kind === "booting") this.set({ kind: "unreachable", message: error.message }, true);
  }

  private signOut(): void {
    const wasSignedIn = this.state.kind === "signed-in";
    this.set({ kind: "signed-out" }, true);
    if (wasSignedIn) this.deps.signedOut();
  }

  private start(identity: Identity, previous: string | null): void {
    const workspace: Workspace = new Workspace(identity, {
      api: this.deps.api, clock: this.deps.clock, live: this.deps.live, timing: this.deps.timing,
      ended: (end) => this.workspaceEnded(workspace, identity.userId, end),
      reconnected: this.deps.reconnected,
    });
    this.ended = null;
    this.set({ kind: "signed-in", workspace, previous }, true);
  }

  private workspaceEnded(workspace: Workspace, account: string, end: WorkspaceEnd): void {
    if (this.state.kind !== "signed-in" || this.state.workspace !== workspace) return;
    switch (end.kind) {
      case "signed-out": this.signOut(); return;
      case "credential-ended":
        // Nothing of the account stays on screen; who is signed in now (nobody, it again, another) is read afterwards.
        this.ended = account;
        this.signOut();
        this.identify();
        return;
      case "account-changed": this.start(end.identity, account); return;
      case "refused": this.set({ kind: "refused", message: end.message }, true); return;
    }
  }
}
