/**
 * The page's shell: who is signed in, and the workspace of that credential. The shell is the one place that reads the
 * identity (`identify`): a newer read aborts an older one, and an answer is applied only while its read is the newest,
 * so an older answer can never be applied after a newer read started.
 *
 * The workspace is the authority epoch of a credential (an account and its `Identity.tokenId`). When the credential is
 * lost or may have been replaced (the socket's 4401, a 401, `actor-mismatch`, a sign-in or sign-out notice of the account
 * module or of another tab), the shell ends the workspace at once, which discards everything it read and aborts its
 * requests, and only then reads the identity again. An identity of another account or another `tokenId` replaces the
 * workspace the same way, the old one ended before the new one reads anything; fresh authority of the same credential
 * goes to the workspace (`Workspace.authorize`: a demotion discards there).
 */
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { Aborted, ApiFailure, FAILURE_CODE, NetworkFailure, type Api } from "./api.ts";
import type { LiveRuntime } from "./live.ts";
import { Workspace, type Clock, type WorkspaceEnd, type WorkspaceTiming } from "./workspace.ts";

/**
 * `booting`: the identity is being read and nothing is shown (at load, and after a credential that may have been
 * replaced). `unreachable`: an identity read without a workspace got no answer or an error. `refused`: the server refuses
 * the page (`forbidden`: its origin or host is not the service's). `signed-in`: `serial` names the workspace (each is a
 * view of its own); `previous` names the account whose workspace this one replaced in this browser (view 3e), if another.
 */
export type ShellState =
  | { kind: "booting" }
  | { kind: "signed-out" }
  | { kind: "unreachable"; message: string }
  | { kind: "refused"; message: string }
  | { kind: "signed-in"; workspace: Workspace; serial: number; previous: string | null };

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
  /** The generation of identity reads: only the newest read's answer applies. */
  private reads = 0;
  private reading: AbortController | null = null;
  private serials = 0;
  /** The account of the last workspace that ended for its credential: told apart from the one signed in after it. */
  private ended: string | null = null;
  private readonly listeners = new Set<() => void>();

  constructor(deps: ShellDeps) { this.deps = deps; }

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  snapshot = (): ShellState => this.state;

  /** Who is signed in now: at load, after Retry, and whenever a workspace or the shell needs fresh authority. */
  identify(): void {
    const generation = this.supersede();
    const controller = new AbortController();
    this.reading = controller;
    if (this.state.kind === "unreachable" || this.state.kind === "refused") this.set({ kind: "booting" });
    this.deps.api.call("whoami", null, undefined, controller.signal).then(
      (identity) => { if (generation === this.reads) { this.reading = null; this.authorized(identity); } },
      (error: unknown) => { if (generation === this.reads) { this.reading = null; this.failed(error); } },
    );
  }

  /** A sign-in or sign-out completed (the account module's notice, or another tab's): the credential may have changed.
   * Nothing read under the current one stays; then the identity is read. */
  noticed(): void {
    if (this.state.kind === "signed-in") this.discard({ kind: "booting" });
    this.identify();
  }

  /** The page goes away: no read under way applies, the workspace ends. */
  dispose(): void {
    this.supersede();
    if (this.state.kind === "signed-in") this.state.workspace.dispose();
  }

  /** A newer transition: the identity read under way is aborted and its answer will not be applied. */
  private supersede(): number {
    this.reading?.abort();
    this.reading = null;
    return ++this.reads;
  }

  private set(next: ShellState): void {
    this.state = next;
    for (const listener of [...this.listeners]) listener();
  }

  /** Ends the workspace, if any, synchronously (its data and requests go with it), and shows `next`. */
  private discard(next: Exclude<ShellState, { kind: "signed-in" }>): void {
    this.supersede();
    const current = this.state;
    if (current.kind === "signed-in") {
      this.ended = current.workspace.snapshot().identity.userId;
      current.workspace.dispose();
    }
    this.set(next);
  }

  private authorized(identity: Identity): void {
    const current = this.state;
    if (current.kind === "signed-in") {
      const held = current.workspace.snapshot().identity;
      if (held.userId === identity.userId && held.tokenId === identity.tokenId) { current.workspace.authorize(identity); return; }
      // Another credential: the old workspace ends before the new one reads anything.
      this.ended = held.userId;
      current.workspace.dispose();
    }
    this.start(identity, this.ended !== null && this.ended !== identity.userId ? this.ended : null);
  }

  private failed(error: unknown): void {
    if (error instanceof Aborted) return;
    if (error instanceof ApiFailure && error.code === FAILURE_CODE.unauthorized) { this.signOut(); return; }
    if (error instanceof ApiFailure && error.code === FAILURE_CODE.forbidden) { this.discard({ kind: "refused", message: error.message }); return; }
    if (!(error instanceof ApiFailure || error instanceof NetworkFailure)) throw error;
    // Without an answer a workspace goes on and a signed-out page stays signed out; with nothing to show (at load, after
    // a credential that may have been replaced) the page says that the server cannot be reached.
    if (this.state.kind === "booting") this.set({ kind: "unreachable", message: error.message });
  }

  private signOut(): void {
    const wasSignedIn = this.state.kind === "signed-in";
    this.discard({ kind: "signed-out" });
    if (wasSignedIn) this.deps.signedOut();
  }

  private start(identity: Identity, previous: string | null): void {
    const serial = ++this.serials;
    const workspace: Workspace = new Workspace(identity, {
      api: this.deps.api, clock: this.deps.clock, live: this.deps.live, timing: this.deps.timing,
      ended: (end) => this.workspaceEnded(workspace, end),
      identify: () => { if (this.state.kind === "signed-in" && this.state.workspace === workspace) this.identify(); },
      reconnected: this.deps.reconnected,
    });
    this.ended = null;
    this.set({ kind: "signed-in", workspace, serial, previous });
  }

  private workspaceEnded(workspace: Workspace, end: WorkspaceEnd): void {
    if (this.state.kind !== "signed-in" || this.state.workspace !== workspace) return;
    switch (end.kind) {
      case "signed-out": this.signOut(); return;
      case "credential-ended":
        // Nothing of the account stays on screen; who is signed in now (nobody, it again, another) is read afterwards.
        this.signOut();
        this.identify();
        return;
      case "credential-replaced": this.discard({ kind: "booting" }); this.identify(); return;
      case "refused": this.discard({ kind: "refused", message: end.message }); return;
    }
  }
}
