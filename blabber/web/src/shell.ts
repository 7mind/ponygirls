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
 *
 * Signed in and signed out follow only a definitive answer (an identity, 401, 403). A read without one (no answer,
 * another refusal, no answer within `deadlineMs`) leaves what is shown as it is (nothing at all when there was nothing)
 * and is read again after a back-off on the page's clock, or at once when the browser reports that the network is back
 * (`online`). After `rate-limited` or `unavailable` with `Retry-After` no identity read is sent before that deadline,
 * whatever asks for it; what asked meanwhile is one read at the deadline.
 *
 * The person's own session change (C3): a password change, or a reset or invitation link redeemed in the signed-in
 * outlet, ends the old session on the server before the answer that carries the new cookie arrives, and the account
 * module aborts the request of an outlet that left the document. While such an operation is in flight (`OwnOperation`),
 * the credential's end (the socket's 4401, a 401 to a workspace read or to the identity read) and a notice that ends the
 * actor end the workspace but hold (`held`): the outlet stays, nothing is concluded or read, and the identification a
 * notice or the module's event asks for waits; a socket that opened again re-verifies the module only at the settlement.
 * Every operation that settled is followed by one identification, which is announced (P9), whether or not a hold was
 * entered.
 */
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { Aborted, ApiFailure, FAILURE_CODE, InvalidResponse, NetworkFailure, type Api } from "./api.ts";
import type { LiveRuntime } from "./live.ts";
import type { IdentityNotice } from "./notices.ts";
import { Workspace, type Clock, type WorkspaceEnd, type WorkspaceTiming } from "./workspace.ts";

/** What caused an identity read: the page itself, another tab's notice, or the account module's own event or the person's
 * own operation (P9). */
type Cause = "own" | "notice" | "module";
/** Of two triggers waiting for one read, the one whose identification is announced. */
const RANK: Readonly<Record<Cause, number>> = { notice: 0, own: 1, module: 2 };
const stronger = (a: Cause, b: Cause): Cause => (RANK[a] >= RANK[b] ? a : b);

/**
 * `booting`: the identity is being read and nothing is shown (at load, and after a credential that may have been
 * replaced). `unreachable`: an identity read without a workspace got no answer or an error. `server-error`: it got an
 * answer that is not the contract's (`invalid-response`): the server answered, with an error. `refused`: the server refuses
 * the page (`forbidden`: its origin or host is not the service's). `signed-in`: `serial` names the workspace (each is a
 * view of its own); `previous` names the account whose workspace this one replaced in this browser (view 3e), if another.
 * `held`: the credential ended while an own operation was in flight; the workspace has ended, and the view keeps only
 * the account outlet of `workspace` (`serial`) in the document until the operation has settled.
 */
export type ShellState =
  | { kind: "booting" }
  | { kind: "signed-out" }
  | { kind: "unreachable"; message: string }
  | { kind: "server-error"; message: string }
  | { kind: "refused"; message: string }
  | { kind: "signed-in"; workspace: Workspace; serial: number; previous: string | null }
  | { kind: "held"; workspace: Workspace; serial: number };

/** The identity read's deadline and the back-off of a read without a definitive answer. */
export interface ShellTiming { deadlineMs: number; firstRetryMs: number; maxRetryMs: number }
export const SHELL_TIMING: ShellTiming = Object.freeze({ deadlineMs: 15_000, firstRetryMs: 1_000, maxRetryMs: 30_000 });

/**
 * The account module's operation that changes this page's own session (a password change; a reset or invitation link
 * redeemed in the signed-in outlet), as the page sees it: whether one is in flight now, and a watch told of every
 * change of the document that can start or settle one (it returns the function that stops it).
 */
export interface OwnOperation {
  inFlight(): boolean;
  watch(changed: () => void): () => void;
}

export interface ShellDeps {
  api: Api;
  clock: Clock;
  identity: ShellTiming;
  /** The live socket of each workspace; `null` in tests that drive hints themselves. */
  live: LiveRuntime | null;
  timing: WorkspaceTiming;
  /** The page signed out by itself: the account module tears its area down (`account:invalidate`, `signed-out`). */
  signedOut(): void;
  /** A workspace's socket opened again: the account module re-reads its authority (after an own operation's settlement,
   * when one is in flight). */
  reconnected(): void;
  /** An identification to tell the other tabs (P9): the first definitive one since the load (a page loaded after a
   * sign-in, an enrollment or a recovery is how those complete), and one the account module's event or the settlement
   * of an own operation caused, also when a notice's read superseded it; with what it established (user and credential
   * ids, or signed out). */
  identified(notice: IdentityNotice): void;
  own: OwnOperation;
}

export class Shell {
  private readonly deps: ShellDeps;
  private state: ShellState = { kind: "booting" };
  /** The generation of identity reads: only the newest read's answer applies. */
  private reads = 0;
  private reading: AbortController | null = null;
  private deadline: number | null = null;
  private retry: { timer: number; cause: Cause } | null = null;
  /** Reads in a row without a definitive answer. */
  private failures = 0;
  private identifiedOnce = false;
  private serials = 0;
  /** The account of the last workspace that ended for its credential: told apart from the one signed in after it. */
  private ended: string | null = null;
  private readonly listeners = new Set<() => void>();
  /** Whether an own operation was in flight when last seen; its settlement is handled once, when the watch tells it. */
  private operating = false;
  private stopWatching: (() => void) | null = null;
  /** What waited for an own operation to settle (a notice, the module's event): the read after it answers it. */
  private deferred: Cause | null = null;
  /** A socket opened again while an own operation was in flight: the account module re-reads at the settlement. */
  private reverify = false;
  /** An identification the first read since the load, the module's event or an own operation asked for is announced,
   * also when a later trigger superseded its read. */
  private owed = false;
  /** No identity read before this time (the server's `Retry-After` of a `rate-limited` or `unavailable`). */
  private pausedUntil: number | null = null;

  constructor(deps: ShellDeps) { this.deps = deps; }

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  snapshot = (): ShellState => this.state;

  /** Who is signed in now: at load, after Retry, and whenever a workspace or the shell needs fresh authority. */
  identify(): void { this.read("own"); }

  /**
   * Another tab's notice (P9). A tab with a confirmed identity compares: the same user and credential, nothing may have
   * changed here (ignored: nothing cleared, nothing read); the same user with another credential, the same actor with a
   * new session (its acts stay; what was read goes and is read again after this tab's identity read); another user, or
   * signed out, or a notice that cannot be read: the actor ended (everything discarded at once, then identified). A tab
   * without a confirmed identity identifies. An identification a notice caused is never announced. While an own operation
   * is in flight the identification waits for its settlement; a notice that ends the actor holds at once.
   */
  noticed(notice: IdentityNotice | null): void {
    const current = this.state;
    if (this.operatingNow()) {
      // A notice that ends the actor clears the workspace at once (the hold); only the identification waits.
      const sameAccount = current.kind === "signed-in" && notice !== null && notice.kind === "identity" && notice.userId === current.workspace.snapshot().identity.userId;
      if (!sameAccount) this.hold();
      this.defer("notice");
      return;
    }
    if (current.kind === "signed-in" && notice !== null && notice.kind === "identity") {
      const own = current.workspace.snapshot().identity;
      if (notice.userId === own.userId && notice.tokenId === own.tokenId) return;
      if (notice.userId === own.userId) { current.workspace.reduceReads(); this.read("notice"); return; }
    }
    if (current.kind === "signed-in") this.discard({ kind: "booting" });
    this.read("notice");
  }

  /** The account module's own event (`account:changed`: a sign-out or a session change of this page): who is signed in
   * now is read, and that identification is announced (P9). The person's acts stay until a definitive answer says the
   * actor changed (P1 as amended); what was read goes. */
  moduleChanged(): void {
    if (this.operatingNow()) { this.defer("module"); return; }
    if (this.state.kind === "signed-in") this.state.workspace.reduceReads();
    this.read("module");
  }

  /** The browser reports that the network is back: an identity read waiting for its back-off is made now. */
  online(): void {
    const retry = this.retry;
    if (retry !== null) this.read(retry.cause);
  }

  /** The page goes away: no read under way applies, the workspace ends. */
  dispose(): void {
    this.supersede();
    this.stopWatching?.();
    this.stopWatching = null;
    if (this.state.kind === "signed-in") this.state.workspace.dispose();
  }

  /** Whether an own operation is in flight, or settled without the watch having told it yet. */
  private operatingNow(): boolean {
    if (this.deps.own.inFlight()) this.operating = true;
    return this.operating;
  }

  private defer(cause: Cause): void { this.deferred = this.deferred === null ? cause : stronger(this.deferred, cause); }

  private ownChanged(): void {
    if (this.deps.own.inFlight()) { this.operating = true; return; }
    if (!this.operating) return;
    this.operating = false;
    const deferred = this.deferred;
    this.deferred = null;
    const reverify = this.reverify;
    this.reverify = false;
    const current = this.state;
    // The hold is over: the ordinary identifying state, with its ordinary failure handling.
    if (current.kind === "held") { this.set({ kind: "booting" }); this.read("module"); return; }
    if (current.kind === "signed-in") { if (reverify) this.deps.reconnected(); this.read("module"); return; }
    if (deferred !== null) this.read(deferred);
  }

  /** The credential ended while an own operation is in flight: the workspace ends, its outlet stays (`held`). */
  private hold(): boolean {
    const current = this.state;
    if (current.kind !== "signed-in" || !this.operatingNow()) return false;
    this.discard({ kind: "held", workspace: current.workspace, serial: current.serial });
    return true;
  }

  private read(cause: Cause): void {
    if (cause === "module" || (cause === "own" && !this.identifiedOnce)) this.owed = true;
    if (this.stopWatching === null) this.stopWatching = this.deps.own.watch(() => this.ownChanged());
    const now = this.deps.clock.now();
    if (this.pausedUntil !== null && now < this.pausedUntil) { this.later(cause, this.pausedUntil - now); return; }
    const generation = this.supersede();
    const controller = new AbortController();
    this.reading = controller;
    this.deadline = this.deps.clock.setTimeout(() => {
      if (generation !== this.reads) return;
      this.supersede();
      this.failed(new NetworkFailure("the identity read got no answer in time"), cause);
    }, this.deps.identity.deadlineMs);
    this.deps.api.call("whoami", null, undefined, controller.signal).then(
      (identity) => { if (generation === this.reads) { this.settle(); this.authorized(identity); this.definitive({ kind: "identity", userId: identity.userId, tokenId: identity.tokenId }); } },
      (error: unknown) => { if (generation === this.reads) { this.settle(); this.failed(error, cause); } },
    );
  }

  /** The read under way has its answer. */
  private settle(): void {
    this.reading = null;
    if (this.deadline !== null) this.deps.clock.clearTimeout(this.deadline);
    this.deadline = null;
  }

  /** A definitive answer: announced (P9) when an identification that is owed one asked for it (the first since the load,
   * the account module's own event, an own operation's settlement), also when a later trigger superseded its read; never
   * for a notice alone. `null`: nothing to announce (a refused page). */
  private definitive(notice: IdentityNotice | null): void {
    this.failures = 0;
    this.identifiedOnce = true;
    const owed = this.owed;
    this.owed = false;
    if (notice !== null && owed) this.deps.identified(notice);
  }

  /** One read after `wait`, for every trigger until then. */
  private later(cause: Cause, wait: number): void {
    const merged = this.retry === null ? cause : stronger(this.retry.cause, cause);
    if (this.retry !== null) this.deps.clock.clearTimeout(this.retry.timer);
    const timer = this.deps.clock.setTimeout(() => { this.retry = null; this.read(merged); }, wait);
    this.retry = { timer, cause: merged };
  }

  /** A newer transition: the identity read under way is aborted and its answer will not be applied; no read waits. */
  private supersede(): number {
    this.reading?.abort();
    this.settle();
    if (this.retry !== null) this.deps.clock.clearTimeout(this.retry.timer);
    this.retry = null;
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
      // The same account with another credential: the actor stays (P1 as amended), what was read goes (P9).
      if (held.userId === identity.userId) { current.workspace.replaceCredential(identity); return; }
      // Another account: the old workspace ends before the new one reads anything.
      this.ended = held.userId;
      current.workspace.dispose();
    }
    this.start(identity, this.ended !== null && this.ended !== identity.userId ? this.ended : null);
  }

  private failed(error: unknown, cause: Cause): void {
    if (error instanceof Aborted) return;
    if (error instanceof ApiFailure && error.code === FAILURE_CODE.unauthorized) {
      if (this.hold()) return;
      this.signOut();
      this.definitive({ kind: "signed-out" });
      return;
    }
    if (error instanceof ApiFailure && error.code === FAILURE_CODE.forbidden) { this.discard({ kind: "refused", message: error.message }); this.definitive(null); return; }
    if (!(error instanceof ApiFailure || error instanceof NetworkFailure)) throw error;
    // Without a definitive answer a workspace goes on and a signed-out page stays signed out; with nothing to show (at
    // load, after a credential that may have been replaced) the page says that the server cannot be reached. The read
    // is made again after the back-off, and not before the server's Retry-After.
    if (this.state.kind === "booting" || this.state.kind === "unreachable" || this.state.kind === "server-error") {
      this.set(error instanceof InvalidResponse ? { kind: "server-error", message: error.message } : { kind: "unreachable", message: error.message });
    }
    this.failures++;
    const backOff = Math.min(this.deps.identity.maxRetryMs, this.deps.identity.firstRetryMs * 2 ** (this.failures - 1));
    const wait = Math.max(backOff, error instanceof ApiFailure && error.retryAfterMs !== null ? error.retryAfterMs : 0);
    if (error instanceof ApiFailure && error.retryAfterMs !== null && (error.code === FAILURE_CODE.rateLimited || error.code === FAILURE_CODE.unavailable)) {
      this.pausedUntil = this.deps.clock.now() + error.retryAfterMs;
    }
    this.later(cause, wait);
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
      reconnected: () => { if (this.operatingNow()) this.reverify = true; else this.deps.reconnected(); },
    });
    this.ended = null;
    this.set({ kind: "signed-in", workspace, serial, previous });
  }

  private workspaceEnded(workspace: Workspace, end: WorkspaceEnd): void {
    if (this.state.kind !== "signed-in" || this.state.workspace !== workspace) return;
    switch (end.kind) {
      // A 401 to a workspace read, as the socket's 4401: only an identity read's answer concludes "signed out".
      case "signed-out":
      case "credential-ended":
        if (this.hold()) return;
        // Nothing of the account stays on screen; who is signed in now (nobody, it again, another) is read afterwards.
        this.signOut();
        this.identify();
        return;
      case "credential-replaced": this.discard({ kind: "booting" }); this.identify(); return;
      case "refused": this.discard({ kind: "refused", message: end.message }); return;
    }
  }
}
