/**
 * Blabber for Pi: one session opts into one room, the agent gets a tool to
 * send and read, and incoming messages are handed to Pi between turns.
 * Without an enabled state of this session the extension does nothing: no
 * request, no timer, and the tool is hidden.
 */
import { randomInt } from "node:crypto";
import { readFileSync } from "node:fs";
import { hostname, userInfo } from "node:os";
import { join } from "node:path";
import { defineTool, getAgentDir, type ExtensionAPI, type ExtensionCommandContext, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import type { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import type { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import type { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { BORDER_ORDER, borderBadge } from "@ponygirls/pi-ui";
import { blabberBadge, blabberBadgeCompact, type BadgeInput } from "./src/badge.ts";
import { BlabberFailure, CLIENT_CODE, requireCoherentAttach, requireSupportedVersion, sessionKeyFor, type BlabberClient, type TokenUse } from "./src/client.ts";
import { COMMAND_DESCRIPTION, COMMAND_NAME, completeBlabberArguments, defaultNick, parseCommand, type Command } from "./src/commands.ts";
import { CredentialBinding } from "./src/credential.ts";
import { drawMarker, frame, safeHandle, sanitizeNotice } from "./src/framing.ts";
import { HttpBlabberClient } from "./src/http-client.ts";
import { sameAgent, selfIdentity, type SelfIdentity } from "./src/identity.ts";
import { decideDelivery, isDirect, isEligible, reportedActivity, splitBatches, WAKE_BUDGET } from "./src/policy.ts";
import { describeFailure, Poller, type PollFailure } from "./src/poller.ts";
import { configurationHelp, DEFAULTS_FILENAME, readToken, requireUsableCredential, resolveConnection, type Connection, type Credential, type SettingsEnvironment, type SettingsResolution } from "./src/settings.ts";
import {
  deliveredCount, enableCursor, hasBlabberRecord, holdCauseAtStart, journalCursor, MESSAGE_TYPE, NOTICE_TYPE, reconstructState, reconstructWake, resumeCursor, STATE_TYPE, STATE_VERSION, WAKE_TYPE,
  type AcceptMode, type BlabberState, type HoldCause, type JournalEntry, type WakeEntry, type WakeState,
} from "./src/state.ts";
import { ACCEPT_TEXT, failureText, statusText, WAKE_TEXT } from "./src/status.ts";
import { PRODUCTION_TIMING, systemScheduler, type Scheduler, type Timing } from "./src/timing.ts";
import { runTool, TOOL_DESCRIPTION, TOOL_GUIDELINES, TOOL_NAME, TOOL_PARAMETERS, toolError } from "./src/tool.ts";
import { parseBatchView, renderBatch, shownMessage, toolRenderers, type BatchView, type Held } from "./src/transcript.ts";

const UNSUPPORTED_SDK = "UNSUPPORTED_SDK: Blabber needs the Pi of this flake, whose retained-ingress patch provides pi.enqueueMessage; this Pi cannot deliver messages between turns.";
const STALE_CONTEXT = "This extension ctx is stale";
const NOT_ENABLED = "Blabber is not enabled in this session; the user enables it with /blabber enable <room>";
/** Why an enabled session has no poller: there are no connection settings at all. */
const HALT_UNCONFIGURED = "unconfigured";
/** Widget key of the border badge; its place on the border is BORDER_ORDER.blabber. */
const BADGE_KEY = "ponygirls-blabber";

type NoticeLevel = "info" | "warning" | "error";
/** The transitions that leave a line in the transcript. */
type NoticeKind = "wake-budget-spent" | "outage" | "recovered" | "stopped" | "credential-changed";

export interface BlabberDependencies {
  /** Path of the defaults file, for messages. */
  defaultsPath: string;
  /** Content of the defaults file; null when there is none. */
  readDefaults(): string | null;
  env: SettingsEnvironment;
  /** Reads the token now; throws `SettingsError` when it is unusable. */
  readToken(credential: Credential): string;
  /** A client of the instance; `readToken` is called for each request with what it is for, and a throw sends nothing. */
  connect(connection: Connection, readToken: (use: TokenUse) => string): BlabberClient;
  timing: Timing;
  scheduler: Scheduler;
  /** A fresh framing marker. */
  nextMarker(): string;
  /** The operating-system account and the host this Pi runs on; null when it cannot be told. */
  host: { username(): string | null; hostname(): string | null };
}

/** One session runtime: its recorded state and, while enabled, its connection. */
interface Session {
  ctx: ExtensionContext;
  sessionId: string;
  state: BlabberState;
  client: BlabberClient | null;
  poller: Poller | null;
  /** This session's handle in the room, as the server reported it. Shown only through `safeHandle`. */
  handle: string | null;
  /** The account `attach` confirmed for the running membership; null before the first confirmation. */
  owner: string | null;
  /** The token the last successful attach used, as a digest in memory: other requests of the membership carry only it. */
  credential: CredentialBinding;
  /** The cursor of the current room that the journal, the recorded state or `attach` established. */
  baseCursor: number;
  /** Restored from the journal at session start; only the user's input refills it. */
  budget: number;
  /** Set by an aborted run, enabled or not, and by a start without proof of a clean stop; only the user's input lifts it. */
  abortHold: boolean;
  /** What set the hold, for the transcript line; meaningful while `abortHold` is set. */
  holdCause: HoldCause;
  /** The session has Blabber records of its own: only then is anything written to its journal. */
  tracked: boolean;
  delivered: number;
  /** Why an enabled session has no poller. */
  halted: PollFailure | null;
  /** The identification the room has for this session: that of the last successful attach. */
  reportedAgent: AgentInfo | null;
  /** Why a changed identification could not be sent. */
  identityFailure: PollFailure | null;
  identityTimer: unknown;
  /** The runtime is disabled but the journal's newest state entry still says enabled. */
  unsavedDisable: boolean;
  /** The last write of a wake record failed; said once per streak. */
  wakeUnsaved: boolean;
  /** Aborted when the runtime ends: cancels requests of commands and tool calls. */
  lifetime: AbortController;
  /** Commands and every other change of the room membership run one at a time. */
  queue: Promise<void>;
  /** An outage of the running poller is under way. */
  outage: boolean;
  /** Messages delivered while idle without waking the session since the last run started, and the direct ones among them. */
  waiting: number;
  waitingDirect: number;
  /** The published border badge; null while none is shown. */
  badge: BadgeHandle | null;
}

/** An attach that answered its request, and whether it replaced the token the membership was confirmed with. */
interface Attached {
  result: AttachResult;
  replaced: boolean;
}

interface BadgeHandle {
  /** Redraws the badge; null until Pi has mounted it. */
  requestRender: (() => void) | null;
  /** What the badge showed last, for a render after the session left the room. */
  last: BadgeInput;
}

function acceptOf(mode: AcceptMode): Accept {
  return mode === "own" ? Accept.Own : Accept.Room;
}

function isStale(error: unknown): boolean {
  return error instanceof Error && error.message.includes(STALE_CONTEXT);
}

/** An answer that does not answer the request (another room, participant, policy): what the room did is unknown. */
function doesNotAnswer(error: unknown): boolean {
  return error instanceof BlabberFailure && error.code === CLIENT_CODE.invalidResponse;
}

export function registerBlabber(pi: ExtensionAPI, deps: BlabberDependencies): void {
  let session: Session | null = null;
  let toolVisible = false;

  const resolve = (): SettingsResolution => {
    let text: string | null;
    try {
      text = deps.readDefaults();
    } catch {
      return { kind: "error", code: "invalid-defaults", detail: "the defaults file cannot be read" };
    }
    return requireUsableCredential(resolveConnection(text, deps.env), deps.readToken);
  };

  /** The Decisions pattern: a hidden tool cannot be reached; the active set follows the exposure. */
  const reconcileTool = (enabled: boolean): void => {
    if (toolVisible !== enabled) {
      pi.registerTool({ ...tool, exposure: enabled ? "direct" : "hidden" });
      toolVisible = enabled;
    }
    const active = pi.getActiveTools();
    if (active.includes(TOOL_NAME) === enabled) return;
    pi.setActiveTools(enabled ? [...active, TOOL_NAME] : active.filter((name) => name !== TOOL_NAME));
  };

  const cancelIdentityTimer = (s: Session): void => {
    if (s.identityTimer !== null) deps.scheduler.clearTimeout(s.identityTimer);
    s.identityTimer = null;
  };

  const stopPolling = (s: Session): void => {
    s.poller?.stop();
    s.poller = null;
    cancelIdentityTimer(s);
  };

  /** Takes the badge off the border; a context Pi has replaced already took it with it. */
  const removeBadge = (s: Session): void => {
    if (s.badge === null) return;
    s.badge = null;
    try {
      s.ctx.ui.setWidget(BADGE_KEY, undefined);
    } catch (error) {
      if (!isStale(error)) throw error;
    }
  };

  /** Ends a session runtime's work without telling the server: a resumed session attaches again. */
  const release = (s: Session): void => {
    stopPolling(s);
    s.lifetime.abort();
    removeBadge(s);
    if (session === s) session = null;
  };

  /**
   * Work that touches Pi from outside a handler. Pi replaces contexts without
   * always emitting `session_shutdown`; a stale one ends this runtime quietly.
   */
  const withHost = <T>(s: Session, fallback: T, work: () => T): T => {
    try {
      return work();
    } catch (error) {
      if (isStale(error)) {
        release(s);
        return fallback;
      }
      throw error;
    }
  };

  const notify = (s: Session, message: string, level: NoticeLevel): void => {
    if (session !== s) return;
    withHost(s, undefined, () => s.ctx.ui.notify(sanitizeNotice(message), level));
  };

  /**
   * A line in the transcript that outlives a reload: a custom message that
   * never asks for a turn, shown by Pi's default rendering, and left out of
   * every provider request by the `context` handler. If Pi does not take it,
   * the user is told through the interface instead.
   */
  const transcriptNotice = (s: Session, room: string, kind: NoticeKind, message: string, level: NoticeLevel): void => {
    if (session !== s) return;
    try {
      pi.enqueueMessage({ customType: NOTICE_TYPE, content: sanitizeNotice(message), display: true, details: { v: STATE_VERSION, sessionId: s.sessionId, room, kind } },
        { triggerTurn: false, deliverAs: "steer" });
    } catch (error) {
      if (isStale(error)) release(s);
      else notify(s, message, level);
    }
  };

  /** What the badge shows now; null while the session is in no room. */
  const badgeInput = (s: Session): BadgeInput | null => {
    const { enabled, room } = s.state;
    // Without connection settings the extension shows nothing beyond its diagnostic.
    if (!enabled || room === null || (s.halted !== null && s.halted.code === HALT_UNCONFIGURED)) return null;
    const stopped = s.halted !== null || (s.poller !== null && s.poller.connection.kind === "stopped");
    return { room, link: stopped ? "stopped" : s.outage ? "offline" : "ok", waiting: s.waiting, waitingDirect: s.waitingDirect };
  };

  /**
   * Publishes, redraws or removes the border badge after a change of what it
   * shows. A session that is in no room publishes nothing and arms nothing.
   */
  const refreshBadge = (s: Session): void => {
    if (session !== s) return;
    const input = badgeInput(s);
    if (input === null) {
      removeBadge(s);
      return;
    }
    if (s.badge !== null) {
      s.badge.last = input;
      s.badge.requestRender?.();
      return;
    }
    withHost(s, undefined, () => {
      if (!s.ctx.hasUI) return;
      const handle: BadgeHandle = { requestRender: null, last: input };
      s.badge = handle;
      const look = () => {
        const now = session === s && s.badge === handle ? badgeInput(s) : null;
        if (now !== null) handle.last = now;
        return blabberBadge(handle.last);
      };
      // Styled when drawn, through the theme Pi hands over: a theme switch restyles the badge.
      s.ctx.ui.setWidget(BADGE_KEY, (tui, theme) => {
        handle.requestRender = () => tui.requestRender();
        return {
          render: (width: number) => [borderBadge(theme, look(), width)],
          renderCompact: (width: number) => blabberBadgeCompact(theme, look(), width),
          invalidate: () => {},
          dispose: () => {
            handle.requestRender = null;
          },
        };
      }, { placement: "borderBottomLeft", order: BORDER_ORDER.blabber });
    });
  };

  const current = (ctx: ExtensionContext): Session | null =>
    session !== null && session.sessionId === ctx.sessionManager.getSessionId() ? session : null;

  /** Runs `task` after everything queued before it; a failure of one task does not stop the next. */
  const enqueue = <T>(s: Session, task: () => Promise<T>): Promise<T> => {
    const run = s.queue.then(task);
    s.queue = run.then(() => undefined, () => undefined);
    return run;
  };

  /**
   * Appends the state entry. The runtime state follows only when the journal
   * took it; what `pi.appendEntry` throws is the caller's to handle.
   * `base`: the cursor of `next.room` established without the journal's batches.
   */
  const record = (s: Session, next: BlabberState, entries: readonly JournalEntry[], base: number): void => {
    const known = next.room !== null && next.endpoint !== null;
    const delivered = known ? journalCursor(entries, { sessionId: s.sessionId, endpoint: next.endpoint!, owner: next.owner, room: next.room! }) : null;
    const state: BlabberState = { ...next, cursor: known ? Math.max(base, delivered === null ? 0 : delivered) : 0 };
    pi.appendEntry(STATE_TYPE, state);
    s.state = state;
    s.tracked = true;
  };

  /**
   * Appends a wake record and says whether the journal took it. A refusal is
   * said once per streak; what it means is the caller's to decide, and every
   * caller decides for less authority, never for more.
   */
  const writeWake = (s: Session, wake: WakeState, sealed: boolean): boolean => {
    const entry: WakeEntry = { v: STATE_VERSION, sessionId: s.sessionId, budget: wake.budget, abortHold: wake.abortHold, sealed };
    try {
      pi.appendEntry(WAKE_TYPE, entry);
      s.tracked = true;
      s.wakeUnsaved = false;
      return true;
    } catch (error) {
      if (isStale(error)) {
        release(s);
        return false;
      }
      if (s.wakeUnsaved) return false;
      s.wakeUnsaved = true;
      notify(s, `Blabber: the session journal refused the wake record (${failureText(describeFailure(error))}). No message starts or continues a run until it can be written; after a reload the session waits for your next prompt.`, "error");
      return false;
    }
  };

  /** What this session reports about itself now. Model and thinking level are read from Pi at the time of the call. */
  const identityOf = (s: Session): SelfIdentity => {
    const { model, effort } = withHost(s, { model: null, effort: null }, () => {
      const selected = s.ctx.model;
      const level = s.ctx.thinkingLevel;
      return { model: selected === undefined ? null : `${selected.provider}/${selected.id}`, effort: level === undefined ? null : level };
    });
    return selfIdentity(s.sessionId, { username: deps.host.username(), hostname: deps.host.hostname(), model, effort });
  };

  /**
   * Attaches with the identification as it is now. Every caller runs inside
   * the session's queue, so two attaches never overtake each other.
   */
  const attachNow = async (s: Session, client: BlabberClient, room: string, nick: string, about: string, accept: AcceptMode, signal: AbortSignal): Promise<Attached> => {
    const { agent } = identityOf(s);
    const request = new AttachRequest(room, sessionKeyFor(s.sessionId), agent, nick, about, acceptOf(accept), undefined);
    const result = await client.attach(request, signal);
    // Before anything of it is used: its cursor may become a checkpoint.
    requireCoherentAttach(request, result);
    let replaced = false;
    if (session === s) {
      s.handle = result.participant.handle;
      s.reportedAgent = agent;
      s.identityFailure = null;
      replaced = s.credential.confirm(request);
    }
    return { result, replaced };
  };

  /** The membership was confirmed under another token than before, while the session was enabled. */
  const credentialNotice = (s: Session, room: string): void => {
    transcriptNotice(s, room, "credential-changed",
      `Blabber: the credential changed; this session continues in room ${room} as ${safeHandle(s.handle === null ? "" : s.handle)}.`, "info");
  };

  /** A client whose every request first reads the token and holds it against the one the membership was confirmed with. */
  const connectFor = (s: Session, connection: Connection): BlabberClient => deps.connect(connection, (use) => {
    const token = deps.readToken(connection.credential);
    s.credential.admit(use, token);
    return token;
  });

  /** The room has an older identification than the current one: send it, unless nothing can be sent now. */
  const reportIdentity = async (s: Session): Promise<void> => {
    const { room, nick } = s.state;
    const client = s.client;
    if (session !== s || !s.state.enabled || room === null || nick === null || client === null || s.poller === null) return;
    // A stopped poller needs /blabber enable; before the first attach of a resumed session the poller's own attach carries the identity.
    if (s.poller.connection.kind === "stopped" || s.reportedAgent === null) return;
    if (sameAgent(identityOf(s).agent, s.reportedAgent)) {
      s.identityFailure = null;
      return;
    }
    try {
      const { result, replaced } = await attachNow(s, client, room, nick, s.state.about, s.state.accept, s.lifetime.signal);
      if (replaced) credentialNotice(s, room);
      // Another account answered (the token changed): its membership has a cursor of its own.
      if (session === s && result.participant.owner !== s.owner) reconfirm(s);
    } catch (error) {
      if (session !== s) return;
      if (doesNotAnswer(error)) reconfirm(s);
      const first = s.identityFailure === null;
      s.identityFailure = describeFailure(error);
      // During an outage the poller has said so already; the change is sent when the room is back.
      if (first && s.poller !== null && s.poller.connection.kind === "connected") {
        notify(s, `Blabber: the changed model or thinking level could not be reported to room ${room} (${failureText(s.identityFailure)}); the room keeps the previous identification.`, "warning");
      }
    }
  };

  /** Reports the identification one debounce interval after the last change, in line with the commands. */
  const scheduleIdentity = (s: Session): void => {
    if (session !== s || !s.state.enabled || s.client === null || s.poller === null) return;
    cancelIdentityTimer(s);
    s.identityTimer = deps.scheduler.setTimeout(() => {
      s.identityTimer = null;
      void enqueue(s, () => reportIdentity(s)).catch(() => undefined);
    }, deps.timing.identityDebounceMs);
  };

  const pokePoller = (s: Session): void => {
    s.poller?.activityChanged();
  };

  /**
   * The user aborted a run. This counts whether or not the session is enabled:
   * enabling afterwards is a slash command, for which Pi fires no `input`. A
   * session without Blabber records keeps the hold in memory and writes nothing.
   * A refused write needs no remedy here: the aborted run's own entries follow
   * the last seal in the journal, so a later start finds no proof of a clean stop.
   */
  const hold = (s: Session): void => {
    if (session !== s) return;
    s.holdCause = "abort";
    if (s.abortHold) return;
    s.abortHold = true;
    if (s.tracked) writeWake(s, { budget: s.budget, abortHold: true }, false);
    pokePoller(s);
  };

  const deliver = (s: Session, endpoint: string, room: string, result: PullResult): void => {
    const owner = s.owner;
    // The poller pulls only after an attach confirmed the account.
    if (owner === null) throw new Error("a pull result arrived for a membership no attach has confirmed");
    const running = withHost(s, false, () => !s.ctx.isIdle());
    splitBatches(result.messages).forEach((batch, index) => {
      const direct = batch.filter(isDirect).length;
      const omitted = index === 0 ? result.omitted : 0;
      const framed = frame({ kind: "incoming", room, self: s.handle, messages: batch, omitted }, deps.nextMarker);
      // The unit is debited in the journal before Pi is asked for the turn: a wake whose debit
      // cannot be written is not asked for, so no reload can find it unspent.
      const triggerTurn = decideDelivery(direct, s.state.wake, s.budget, s.abortHold).triggerTurn
        && writeWake(s, { budget: s.budget - 1, abortHold: false }, false);
      if (triggerTurn) s.budget -= 1;
      // What kept the batch from asking for a turn, in the order decideDelivery weighs it; a refused debit last.
      const held: Held | null = triggerTurn ? null
        : !isEligible(direct, s.state.wake) ? "wake" : s.abortHold ? s.holdCause : s.budget === 0 ? "budget" : "unsaved";
      const details: BatchView = {
        v: STATE_VERSION, sessionId: s.sessionId, endpoint, owner, room, firstSeq: batch[0]!.seq, lastSeq: batch[batch.length - 1]!.seq,
        count: batch.length, omitted, direct, triggered: triggerTurn,
        self: s.handle, running, held, messages: batch.map(shownMessage),
      };
      try {
        pi.enqueueMessage({ customType: MESSAGE_TYPE, content: framed.text, display: true, details }, { triggerTurn, deliverAs: "steer" });
      } catch (error) {
        // Pi did not take the batch, so the turn was not asked for: the unit is given back. The journal keeps the
        // debit, which is less than the session has; the next debit or the seal writes the real figure.
        if (triggerTurn) s.budget += 1;
        if (isStale(error)) release(s);
        throw error;
      }
      s.delivered += batch.length;
      if (!running && !triggerTurn) {
        s.waiting += batch.length;
        s.waitingDirect += direct;
        refreshBadge(s);
      }
      if (triggerTurn && s.budget === 0) {
        transcriptNotice(s, room, "wake-budget-spent",
          `Blabber: the wake budget of ${WAKE_BUDGET} is spent. Further messages will wait for your next prompt; they are still added to the transcript.`, "warning");
      }
    });
  };

  /**
   * `confirm`: the session attaches before its first pull, with its recorded
   * state: a resumed session, and one whose membership the room may hold
   * differently than the journal does. False when it attached just now.
   * `cursorOwner`: the account `cursor` belongs to. When the confirming attach
   * names another one (the token changed), the pull starts from that
   * account's checkpoint, or without one from the cursor `attach` returned.
   */
  const startPoller = (s: Session, client: BlabberClient, endpoint: string, room: string, confirm: boolean, cursor: number, cursorOwner: string | null): void => {
    const poller: Poller = new Poller({
      client, timing: deps.timing, scheduler: deps.scheduler, room, sessionKey: sessionKeyFor(s.sessionId), cursor,
      attach: !confirm ? null : (signal) => enqueue(s, async () => {
        const { nick } = s.state;
        // A command that ran first may have ended this poller or changed what is to be sent.
        if (session !== s || s.poller !== poller || !s.state.enabled || s.state.room !== room || nick === null) return null;
        const { result, replaced } = await attachNow(s, client, room, nick, s.state.about, s.state.accept, signal);
        if (session !== s || s.poller !== poller) return null;
        if (replaced) credentialNotice(s, room);
        const owner = result.participant.owner;
        s.owner = owner;
        if (owner === cursorOwner) return null;
        const key = { sessionId: s.sessionId, endpoint, owner, room };
        const rebased = enableCursor(withHost(s, [], () => s.ctx.sessionManager.getEntries()), key, result.cursor);
        // Kept in memory: every later state entry carries this account, and every start confirms it again.
        s.state = { ...s.state, owner };
        s.baseCursor = rebased;
        return rebased;
      }),
      activity: () => withHost(s, Activity.Unknown, () => reportedActivity(!s.ctx.isIdle(), s.state.wake, s.budget, s.abortHold)),
      deliver: (result) => deliver(s, endpoint, room, result),
      credentialChanged: () => {
        if (s.poller === poller) recredential(s);
      },
      reporter: {
        failing: (kind, failure) => {
          if (kind === "outage") {
            s.outage = true;
            refreshBadge(s);
            transcriptNotice(s, room, "outage", `Blabber: room ${room} cannot be polled (${failureText(failure)}). Retrying; messages sent meanwhile arrive once it works again.`, "warning");
          } else {
            // Pi refused a message, so the notice does not go the same way.
            notify(s, `Blabber: messages of room ${room} could not be handed to Pi (${failureText(failure)}). Retrying.`, "warning");
          }
        },
        recovered: (kind) => {
          if (kind === "outage") {
            s.outage = false;
            refreshBadge(s);
            transcriptNotice(s, room, "recovered", `Blabber: room ${room} is polled again.`, "info");
            if (s.identityFailure !== null) scheduleIdentity(s);
          } else {
            notify(s, `Blabber: delivery of room ${room} resumed.`, "info");
          }
        },
        stopped: (failure) => {
          refreshBadge(s);
          transcriptNotice(s, room, "stopped",
            `Blabber: polling of room ${room} stopped (${failureText(failure)}). Run /blabber enable ${room} again once this is resolved.`, "error");
        },
      },
    });
    s.poller = poller;
    s.outage = false;
    poller.start();
    refreshBadge(s);
  };

  /**
   * The room may hold this membership otherwise than the session assumes: an
   * attach was answered by something that does not answer it, or by another
   * account. The running pull is withdrawn, and nothing is pulled until an
   * attach with the recorded state has been confirmed.
   */
  const reconfirm = (s: Session): void => {
    const { poller, client } = s;
    const { endpoint, room } = s.state;
    if (poller === null || client === null || endpoint === null || room === null || poller.connection.kind === "stopped") return;
    const cursor = poller.cursor;
    stopPolling(s);
    startPoller(s, client, endpoint, room, true, cursor, s.owner);
  };

  /**
   * A request of the membership met another token than its last attach used,
   * and nothing was sent. The running pull is withdrawn and nothing is pulled
   * until an attach under the new token has confirmed room, nick, owner and
   * policy; the owner it confirms selects the cursor. Returns the poller that
   * confirms, or null when none can (polling stopped).
   */
  const recredential = (s: Session): Poller | null => {
    if (s.poller === null || s.poller.connection.kind === "stopped") return null;
    if (!s.poller.confirming) reconfirm(s);
    return s.poller;
  };

  const resume = (s: Session, endpoint: string, room: string, entries: readonly JournalEntry[]): void => {
    const halt = (failure: PollFailure, message: string): void => {
      s.halted = failure;
      reconcileTool(false);
      refreshBadge(s);
      notify(s, message, "error");
    };
    if (typeof pi.enqueueMessage !== "function") {
      halt({ code: "unsupported-sdk", detail: "this Pi has no pi.enqueueMessage", retryAfterMs: null }, UNSUPPORTED_SDK);
      return;
    }
    const settings = resolve();
    if (settings.kind !== "ready") {
      const failure: PollFailure = settings.kind === "error"
        ? { code: settings.code, detail: settings.detail, retryAfterMs: null }
        : { code: HALT_UNCONFIGURED, detail: "no connection settings", retryAfterMs: null };
      halt(failure, `Blabber: this session is enabled for room ${room}, but the connection settings are unusable (${failureText(failure)}). Nothing is polled; run /blabber for details.`);
      return;
    }
    if (settings.connection.endpoint !== endpoint) {
      // A cursor of one service instance says nothing about a room of the same name on another.
      halt({ code: "endpoint-changed", detail: `the saved membership is of ${endpoint}; the settings now name ${settings.connection.endpoint}`, retryAfterMs: null },
        `Blabber: this session is enabled for room ${room} on ${endpoint}, but the connection settings now name ${settings.connection.endpoint}. Nothing is polled; run /blabber enable ${room} to join there, or /blabber disable.`);
      return;
    }
    const client = connectFor(s, settings.connection);
    s.client = client;
    // Provisional: the attach before the first pull confirms the account, and another account has another cursor.
    s.baseCursor = resumeCursor(entries, { sessionId: s.sessionId, endpoint, owner: s.state.owner, room });
    reconcileTool(true);
    startPoller(s, client, endpoint, room, true, s.baseCursor, s.state.owner);
  };

  pi.on("session_start", (event, ctx) => {
    if (session !== null) release(session);
    const sessionId = ctx.sessionManager.getSessionId();
    const entries: readonly JournalEntry[] = ctx.sessionManager.getEntries();
    const state = reconstructState(entries, sessionId);
    // The budget and the hold belong to the session, not to this run of it. A session that existed before carries
    // them over only with proof of a clean stop; a new one (a new session, a fork, a clone) starts full.
    const wake = reconstructWake(entries, sessionId, event.reason !== "new" && event.reason !== "fork");
    const s: Session = {
      ctx, sessionId, state, client: null, poller: null, handle: null, owner: null, credential: new CredentialBinding(), baseCursor: 0, budget: wake.budget, abortHold: wake.abortHold,
      holdCause: holdCauseAtStart(entries, sessionId),
      tracked: hasBlabberRecord(entries, sessionId),
      delivered: deliveredCount(entries, sessionId), halted: null, reportedAgent: null, identityFailure: null, identityTimer: null,
      unsavedDisable: false, wakeUnsaved: false, lifetime: new AbortController(), queue: Promise.resolve(),
      outage: false, waiting: 0, waitingDirect: 0, badge: null,
    };
    session = s;
    if (state.enabled && state.room !== null && state.nick !== null && state.endpoint !== null) resume(s, state.endpoint, state.room, entries);
    else reconcileTool(false);
  });

  pi.on("session_tree", (_event, ctx) => {
    const s = current(ctx);
    reconcileTool(s !== null && s.state.enabled && s.client !== null);
  });

  pi.on("session_shutdown", () => {
    const s = session;
    if (s === null) return;
    // The seal: what the next start of this session may carry over. Only an idle session stops cleanly;
    // one that ends during a run leaves an open record, and the next start waits for the user's prompt.
    if (s.tracked) writeWake(s, { budget: s.budget, abortHold: s.abortHold }, withHost(s, false, () => s.ctx.isIdle()));
    release(s);
  });

  pi.on("agent_start", (_event, ctx) => {
    const s = current(ctx);
    if (s === null) return;
    // As ponygirls-bg-tasks: an abort skips agent_before_settle and may hit a tool rather than a model response.
    // The abort is noted for a disabled session too; noting it sends nothing and arms no timer.
    const signal = ctx.signal;
    if (signal !== undefined) {
      if (signal.aborted) hold(s);
      else signal.addEventListener("abort", () => hold(s), { once: true });
    }
    // A run reads what waited; the badge counts from here.
    if (s.waiting > 0) {
      s.waiting = 0;
      s.waitingDirect = 0;
      refreshBadge(s);
    }
    pokePoller(s);
  });

  pi.on("agent_end", (_event, ctx) => {
    const s = current(ctx);
    if (s !== null && s.state.enabled) pokePoller(s);
  });

  pi.on("agent_settled", (event, ctx) => {
    const s = current(ctx);
    if (s === null) return;
    if (event.aborted) hold(s);
    pokePoller(s);
  });

  // Pi's two notifications of a changed model and of a changed thinking level (a model change can clamp the level and fire both).
  pi.on("model_select", (_event, ctx) => {
    const s = current(ctx);
    if (s !== null) scheduleIdentity(s);
  });

  pi.on("thinking_level_select", (_event, ctx) => {
    const s = current(ctx);
    if (s !== null) scheduleIdentity(s);
  });

  // The user's input, and nothing else, refills the wake budget and lifts the abort hold: also while disabled,
  // so that a session the user has prompted since does not come back exhausted. Pi fires no `input` for slash commands.
  pi.on("input", (event, ctx) => {
    const s = current(ctx);
    if (s === null || event.source === "extension") return;
    if (s.budget === WAKE_BUDGET && !s.abortHold) return;
    s.budget = WAKE_BUDGET;
    s.abortHold = false;
    // A grant the journal refuses holds for this runtime only; each wake still needs its own debit written first.
    if (s.tracked) writeWake(s, { budget: s.budget, abortHold: false }, false);
    pokePoller(s);
  });

  pi.on("context", (event, ctx) => {
    // Pi forwards the original messages when a context handler throws, so every path here returns.
    const s = current(ctx);
    const batches = s !== null && s.state.enabled;
    // Notices are for the user and never reach a provider; batches do while the session is enabled.
    const kept = event.messages.filter((message) => message.role !== "custom" || (message.customType !== NOTICE_TYPE && (batches || message.customType !== MESSAGE_TYPE)));
    return kept.length === event.messages.length ? undefined : { messages: kept };
  });

  const tool = defineTool({
    name: TOOL_NAME,
    label: "Blabber",
    description: TOOL_DESCRIPTION,
    promptGuidelines: [...TOOL_GUIDELINES],
    annotations: { readOnlyHint: false, destructiveHint: false, openWorldHint: true },
    parameters: TOOL_PARAMETERS,
    renderCall: (args, theme, context) => toolRenderers.renderCall(args, theme, context),
    renderResult: (result, options, theme, context) => toolRenderers.renderResult(result, options, theme, context),
    async execute(toolCallId, params, signal, _onUpdate, ctx) {
      const s = current(ctx);
      if (s === null || !s.state.enabled || s.client === null || s.state.room === null) throw new Error(NOT_ENABLED);
      const combined = signal === undefined ? s.lifetime.signal : AbortSignal.any([signal, s.lifetime.signal]);
      const attempt = async () => {
        if (!s.state.enabled || s.client === null || s.state.room === null) throw new Error(NOT_ENABLED);
        return runTool({ client: s.client, room: s.state.room, sessionKey: sessionKeyFor(s.sessionId), self: s.handle, nextMarker: deps.nextMarker },
          toolCallId, params, combined);
      };
      try {
        let outcome;
        try {
          outcome = await attempt();
        } catch (error) {
          if (!(error instanceof BlabberFailure && error.code === CLIENT_CODE.credentialChanged)) throw error;
          // Nothing was sent: the call goes out once the membership is confirmed under the new token.
          const poller = recredential(s);
          if (poller === null) throw error;
          const confirmed = await poller.attachOutcome(combined);
          if (!confirmed.ok) throw confirmed.error;
          outcome = await attempt();
        }
        return { content: [{ type: "text", text: outcome.text }], details: outcome.details };
      } catch (error) {
        throw toolError(error);
      }
    },
  });

  pi.registerTool({ ...tool, exposure: "hidden" });

  // One line per delivered batch; an entry without the presentation fields keeps Pi's default rendering.
  pi.registerMessageRenderer(MESSAGE_TYPE, (message, options, theme) => {
    const view = parseBatchView(message.details);
    return view === null ? undefined : renderBatch(view, options.expanded, theme, options.outputPad);
  });

  const say = (ctx: ExtensionCommandContext, message: string, level: NoticeLevel): void => ctx.ui.notify(sanitizeNotice(message), level);
  const alive = (s: Session): boolean => session === s && !s.lifetime.signal.aborted;
  const reasonOf = (error: unknown): string => failureText(describeFailure(error));

  /** The runtime of a session that is in no room: nothing polls, nothing can be sent, the tool is hidden. */
  const leaveRuntime = (s: Session): void => {
    stopPolling(s);
    s.client = null;
    s.handle = null;
    s.owner = null;
    s.halted = null;
    s.reportedAgent = null;
    s.identityFailure = null;
    s.outage = false;
    s.waiting = 0;
    s.waitingDirect = 0;
    reconcileTool(false);
  };

  /**
   * Records that the session is disabled. If the journal refuses, the runtime
   * is disabled all the same and the refusal is returned: the saved session
   * then still says enabled and attaches again when it is reopened.
   */
  const recordDisabled = (s: Session, from: BlabberState, entries: readonly JournalEntry[]): string | null => {
    const disabled: BlabberState = { ...from, enabled: false };
    try {
      record(s, disabled, entries, s.baseCursor);
      s.unsavedDisable = false;
      return null;
    } catch (error) {
      s.state = disabled;
      s.unsavedDisable = true;
      return reasonOf(error);
    } finally {
      refreshBadge(s);
    }
  };

  const unsavedNote = (reason: string): string =>
    ` The session journal refused the change (${reason}): the saved session still says enabled and will attach again when it is reopened. Run /blabber disable again once the session can be written.`;

  const enable = async (s: Session, ctx: ExtensionCommandContext, command: Extract<Command, { kind: "enable" }>, connection: Connection): Promise<void> => {
    if (typeof pi.enqueueMessage !== "function") {
      say(ctx, UNSUPPORTED_SDK, "error");
      return;
    }
    const previous = s.state;
    const endpoint = connection.endpoint;
    // The same room of the same service instance: a room of that name elsewhere is another membership.
    const sameRoom = previous.room === command.room && previous.endpoint === endpoint;
    const nick = command.nick !== null ? command.nick : sameRoom && previous.nick !== null ? previous.nick : defaultNick(ctx.cwd, s.sessionId);
    const about = command.about !== null ? command.about : sameRoom ? previous.about : "";
    const sessionKey = sessionKeyFor(s.sessionId);
    const signal = s.lifetime.signal;
    const client = connectFor(s, connection);
    try {
      await requireSupportedVersion(client, signal);
    } catch (error) {
      if (alive(s)) say(ctx, `Blabber: cannot enable (${reasonOf(error)}). Nothing changed.`, "error");
      return;
    }
    if (!alive(s)) return;
    // Leaving another room comes first; a change within the same room keeps polling until the attach succeeded.
    let leftPrevious = false;
    if (previous.enabled && previous.room !== null && !sameRoom) {
      leftPrevious = true;
      const old = s.client;
      stopPolling(s);
      if (old !== null) {
        try {
          await old.detach(new DetachRequest(previous.room, sessionKey, undefined), signal);
        } catch (error) {
          if (!alive(s)) return;
          say(ctx, `Blabber: could not detach from room ${previous.room} (${reasonOf(error)}); it shows this session until its presence expires.`, "warning");
        }
        if (!alive(s)) return;
      }
    }
    let result: AttachResult;
    try {
      // A user's enable names the handle in its answer; a replaced token needs no notice of its own.
      ({ result } = await attachNow(s, client, command.room, nick, about, previous.accept, signal));
    } catch (error) {
      if (!alive(s)) return;
      const reason = reasonOf(error);
      if (!leftPrevious) {
        if (previous.enabled && sameRoom && doesNotAnswer(error)) {
          reconfirm(s);
          say(ctx, `Blabber: could not join room ${command.room} as ${nick} (${reason}). The recorded state stands; nothing is delivered until the room has confirmed it.`, "error");
          return;
        }
        say(ctx, `Blabber: could not join room ${command.room} as ${nick} (${reason}). Nothing changed.`, "error");
        return;
      }
      leaveRuntime(s);
      const unsaved = recordDisabled(s, previous, ctx.sessionManager.getEntries());
      say(ctx, `Blabber: could not join room ${command.room} as ${nick} (${reason}). This session left room ${String(previous.room)} and is now disabled.${unsaved === null ? "" : unsavedNote(unsaved)}`, "error");
      return;
    }
    if (!alive(s)) return;
    const owner = result.participant.owner;
    const entries = ctx.sessionManager.getEntries();
    const base = enableCursor(entries, { sessionId: s.sessionId, endpoint, owner, room: command.room }, result.cursor);
    try {
      record(s, { ...previous, enabled: true, endpoint, owner, room: command.room, nick, about }, entries, base);
    } catch (error) {
      const reason = reasonOf(error);
      if (previous.enabled && sameRoom) {
        say(ctx, `Blabber: the session journal refused the change (${reason}). The session keeps polling room ${command.room} as before; the room may show the new nick or description until the next attach.`, "error");
        return;
      }
      // The session is in a room it has no record of: leave it again rather than run half enabled.
      try {
        await client.detach(new DetachRequest(command.room, sessionKey, undefined), signal);
      } catch {
        // The room drops the participant when its presence expires.
      }
      if (!alive(s)) return;
      leaveRuntime(s);
      const unsaved = previous.enabled ? recordDisabled(s, previous, entries) : null;
      say(ctx, `Blabber: could not enable: the session journal refused the state (${reason}). Left room ${command.room} again; this session is disabled.${unsaved === null ? "" : unsavedNote(unsaved)}`, "error");
      return;
    }
    // What the running poller of the same membership already handed to Pi is not pulled again; another account's is not this one's.
    const handedOver = s.poller === null || s.owner !== owner ? 0 : s.poller.cursor;
    stopPolling(s);
    if (!sameRoom) {
      s.waiting = 0;
      s.waitingDirect = 0;
    }
    s.client = client;
    s.owner = owner;
    s.baseCursor = base;
    s.halted = null;
    s.unsavedDisable = false;
    reconcileTool(true);
    startPoller(s, client, endpoint, command.room, false, Math.max(base, handedOver), owner);
    const own = result.participant;
    const others = result.roster.filter((participant) => !(participant.owner === own.owner && participant.nick === own.nick) && participant.presence !== Presence.Left).length;
    say(ctx, `Blabber: joined room ${command.room} as ${safeHandle(result.participant.handle)}; ${others === 0 ? "nobody else is here yet" : `${others} other ${others === 1 ? "participant" : "participants"}`}. `
      + `Wake ${s.state.wake}, accept ${s.state.accept}. The agent has the blabber tool; incoming messages appear in the transcript.`, "info");
  };

  const disable = async (s: Session, ctx: ExtensionCommandContext): Promise<void> => {
    const { room } = s.state;
    if (room === null || (!s.state.enabled && !s.unsavedDisable)) {
      say(ctx, "Blabber is not enabled in this session.", "info");
      return;
    }
    if (!s.state.enabled) {
      // An earlier disable could not be written; the runtime is disabled already.
      const unsaved = recordDisabled(s, s.state, ctx.sessionManager.getEntries());
      say(ctx, unsaved === null ? "Blabber: disabled; the change is saved now." : `Blabber: disabled for this run of the session only.${unsavedNote(unsaved)}`, unsaved === null ? "info" : "error");
      return;
    }
    const client = s.client;
    const from = s.state;
    leaveRuntime(s);
    const unsaved = recordDisabled(s, from, ctx.sessionManager.getEntries());
    const saved = unsaved === null ? "" : unsavedNote(unsaved);
    if (client === null) {
      say(ctx, `Blabber: disabled. Room ${room} was not told, because the connection settings are unusable; it shows this session until its presence expires.${saved}`, unsaved === null ? "warning" : "error");
      return;
    }
    try {
      await client.detach(new DetachRequest(room, sessionKeyFor(s.sessionId), undefined), s.lifetime.signal);
    } catch (error) {
      if (alive(s)) say(ctx, `Blabber: disabled. Detaching from room ${room} failed (${reasonOf(error)}); it shows this session until its presence expires.${saved}`, unsaved === null ? "warning" : "error");
      return;
    }
    if (alive(s)) say(ctx, `Blabber: disabled; left room ${room}.${saved}`, unsaved === null ? "info" : "error");
  };

  const accept = async (s: Session, ctx: ExtensionCommandContext, mode: AcceptMode): Promise<void> => {
    const { room, nick, endpoint } = s.state;
    const before = s.state.accept;
    if (!s.state.enabled || room === null || nick === null || endpoint === null) {
      // No room to tell: the value is a preference for the next enable.
      try {
        record(s, { ...s.state, accept: mode }, ctx.sessionManager.getEntries(), s.baseCursor);
      } catch (error) {
        say(ctx, `Blabber: accept stays ${before}: the session journal refused the change (${reasonOf(error)}).`, "error");
        return;
      }
      say(ctx, `Blabber: accept ${mode}: ${ACCEPT_TEXT[mode]}.`, "info");
      return;
    }
    const client = s.client;
    if (client === null || s.poller === null || s.poller.connection.kind === "stopped") {
      say(ctx, `Blabber: not connected, so the room cannot be told; run /blabber for details and /blabber enable ${room} to connect again.`, "error");
      return;
    }
    // A pull that is under way is answered by the old policy: it is withdrawn and whatever it still returns is not delivered.
    const cursor = s.poller.cursor;
    const cursorOwner = s.owner;
    stopPolling(s);
    let refused: string | null = null;
    let confirmed: { owner: string; cursor: number; base: number } | null = null;
    try {
      const { result, replaced } = await attachNow(s, client, room, nick, s.state.about, mode, s.lifetime.signal);
      if (replaced) credentialNotice(s, room);
      const owner = result.participant.owner;
      // Another account answered (the token changed): its own checkpoint, or the cursor it was given.
      const base = owner === cursorOwner ? s.baseCursor : enableCursor(ctx.sessionManager.getEntries(), { sessionId: s.sessionId, endpoint, owner, room }, result.cursor);
      confirmed = { owner, cursor: owner === cursorOwner ? cursor : base, base };
    } catch (error) {
      if (!alive(s)) return;
      refused = `could not change accept (${reasonOf(error)})`;
    }
    if (!alive(s)) return;
    if (confirmed !== null) {
      try {
        record(s, { ...s.state, accept: mode, owner: confirmed.owner }, ctx.sessionManager.getEntries(), confirmed.base);
        s.owner = confirmed.owner;
        s.baseCursor = confirmed.base;
      } catch (error) {
        refused = `the session journal refused the change (${reasonOf(error)})`;
      }
    }
    if (refused !== null) {
      // The room may hold either policy now: a lost answer does not say whether the change was made. The journal's
      // value stands, and the next poller attaches with it and pulls only once the room has confirmed it.
      startPoller(s, client, endpoint, room, true, cursor, cursorOwner);
      say(ctx, `Blabber: ${refused}. Accept stays ${before}; nothing is delivered until the room has confirmed that.`, "error");
      return;
    }
    startPoller(s, client, endpoint, room, false, confirmed!.cursor, confirmed!.owner);
    say(ctx, `Blabber: accept ${mode}: ${ACCEPT_TEXT[mode]}.`, "info");
  };

  const run = async (s: Session, ctx: ExtensionCommandContext, command: Exclude<Command, { kind: "invalid" }>): Promise<void> => {
    if (command.kind === "disable" && (s.state.enabled || s.unsavedDisable)) {
      await disable(s, ctx);
      return;
    }
    const settings = resolve();
    if (command.kind === "status") {
      say(ctx, statusText({
        settings, defaultsPath: deps.defaultsPath, state: s.state, handle: s.handle, connection: s.poller === null ? null : s.poller.connection,
        halted: s.halted, budget: s.budget, abortHold: s.abortHold, delivered: s.delivered,
        identity: identityOf(s), identityFailure: s.identityFailure, unsavedDisable: s.unsavedDisable,
      }), settings.kind === "error" ? "error" : "info");
      return;
    }
    if (settings.kind === "unconfigured") {
      say(ctx, configurationHelp(deps.defaultsPath), "info");
      return;
    }
    switch (command.kind) {
      case "disable":
        await disable(s, ctx);
        return;
      case "wake":
        try {
          record(s, { ...s.state, wake: command.mode }, ctx.sessionManager.getEntries(), s.baseCursor);
        } catch (error) {
          say(ctx, `Blabber: wake stays ${s.state.wake}: the session journal refused the change (${reasonOf(error)}).`, "error");
          return;
        }
        pokePoller(s);
        say(ctx, `Blabber: wake ${command.mode}: ${WAKE_TEXT[command.mode]}.`, "info");
        return;
      case "accept":
        await accept(s, ctx, command.mode);
        return;
      case "enable":
        if (settings.kind === "error") {
          say(ctx, `Blabber: the connection settings are invalid (${settings.code}: ${settings.detail}). Fix ${deps.defaultsPath} or the BLABBER_* variables.`, "error");
          return;
        }
        await enable(s, ctx, command, settings.connection);
        return;
    }
  };

  pi.registerCommand(COMMAND_NAME, {
    description: COMMAND_DESCRIPTION,
    getArgumentCompletions: (prefix) => completeBlabberArguments(prefix, session === null ? null : session.state.room),
    handler: async (args, ctx) => {
      const command = parseCommand(args);
      if (command.kind === "invalid") {
        say(ctx, `Blabber: ${command.message}`, "error");
        return;
      }
      const s = current(ctx);
      if (s === null) {
        say(ctx, "Blabber: this session is not initialized; /reload and try again.", "error");
        return;
      }
      try {
        await enqueue(s, () => run(s, ctx, command));
      } catch (error) {
        say(ctx, `Blabber: ${reasonOf(error)}`, "error");
      }
    },
  });
}

export default function blabberExtension(pi: ExtensionAPI): void {
  const defaultsPath = join(getAgentDir(), DEFAULTS_FILENAME);
  const marker = (): string => drawMarker((exclusiveMax) => randomInt(exclusiveMax));
  registerBlabber(pi, {
    defaultsPath,
    readDefaults: () => {
      try {
        return readFileSync(defaultsPath, "utf8");
      } catch (error) {
        if (error instanceof Error && "code" in error && error.code === "ENOENT") return null;
        throw error;
      }
    },
    env: process.env,
    readToken,
    connect: (connection, readTokenFor) => new HttpBlabberClient({
      endpoint: connection.endpoint, readToken: readTokenFor,
      fetch: (input, init) => fetch(input, init), timing: PRODUCTION_TIMING, scheduler: systemScheduler,
    }),
    timing: PRODUCTION_TIMING,
    scheduler: systemScheduler,
    nextMarker: marker,
    host: {
      username: () => {
        try {
          return userInfo().username;
        } catch {
          // No passwd entry for this uid (a container, a sandbox): the login variables are what is left.
          const name = process.env.USER || process.env.LOGNAME;
          return name === undefined || name === "" ? null : name;
        }
      },
      hostname: () => hostname(),
    },
  });
}
