/**
 * Blabber for Pi: one session opts into one room, the agent gets a tool to
 * send and read, and incoming messages are handed to Pi between turns.
 * Without an enabled state of this session the extension does nothing: no
 * request, no timer, and the tool is hidden.
 */
import { randomInt } from "node:crypto";
import { readFileSync } from "node:fs";
import { homedir, hostname, userInfo } from "node:os";
import { join } from "node:path";
import { defineTool, getAgentDir, type ExtensionAPI, type ExtensionCommandContext, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { applyScopedSettingsChanges, type ScopedSettingChange, type ScopedSettingsScope } from "@ponygirls/pi-settings";
import { Type } from "typebox";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import type { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import type { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import type { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { BORDER_ORDER, borderBadge, CustomViewToggle, homeRelative, PONY_ENTER, PONY_ORDER, providePonyEntry, ScopedSettingsView } from "@ponygirls/pi-ui";
import { autoJoinRoom, canAutoJoin, projectRoot } from "./src/auto-join.ts";
import { blabberBadge, blabberBadgeCompact, blabberOverview, type BadgeInput, type OverviewInput } from "./src/badge.ts";
import { BlabberFailure, CLIENT_CODE, requireCoherentAttach, requireSupportedVersion, sessionKeyFor, type BlabberClient } from "./src/client.ts";
import { COMMAND_DESCRIPTION, COMMAND_NAME, completeBlabberArguments, defaultNick, parseCommand, type Command } from "./src/commands.ts";
import { drawMarker, frame, safeHandle, sanitizeNotice } from "./src/framing.ts";
import { HttpBlabberClient } from "./src/http-client.ts";
import { BlabberPane, type PaneAction, type PaneLink, type PaneModel } from "./src/pane.ts";
import { PaneFeed, type PaneSource } from "./src/pane-feed.ts";
import { sameAgent, selfIdentity, type SelfIdentity } from "./src/identity.ts";
import {
  afterOwnUserMessages, decideDelivery, isDirect, isEligible, isOwnUserMessageToSession, OWN_USER_MESSAGE_RULES, OWN_USER_MESSAGE_VARIANT, reportedActivity, splitBatches, WAKE_BUDGET,
  type OwnUserMessageRule, type WakeMode, WAKE_MODES,
} from "./src/policy.ts";
import { choose, DEFAULT_PREFERENCES, modelWakeAllowed, resolveRoomPreferences, type BlabberPreferencesValues, type FileOverrides, type RoomOverrides, type RoomPreferences, type SessionPreferences } from "./src/preference-values.ts";
import { PREFERENCE_ORDER, preferenceFields, showPreferences, type PreferencesSnapshot } from "./src/preferences-pane.ts";
import { filePreferences, type FileScope, type PreferenceStore } from "./src/preferences.ts";
import { describeFailure, Poller, type PollFailure } from "./src/poller.ts";
import {
  configurationHelp, DEFAULTS_FILENAME, readToken, requireUsableCredential, resolveConnection, savedEndpointUsable, type Connection, type Credential, type SettingsEnvironment,
  type SettingsResolution,
} from "./src/settings.ts";
import {
  deliveredCount, hasBlabberRecord, holdCauseAtStart, lastGrantedSeq, MESSAGE_TYPE, parseBatchDetails, positionAfterAttach, savedPosition, NOTICE_TYPE, reconstructState, reconstructWake, resumeCursor, STATE_TYPE, STATE_VERSION, WAKE_TYPE,
  type AcceptMode, type BlabberState, type CheckpointKey, type CursorChoice, type HoldCause, type JournalEntry, type WakeEntry, type WakeGrant, type WakeState,
} from "./src/state.ts";
import { ACCEPT_TEXT, failureText, statusText, WAKE_TEXT } from "./src/status.ts";
import { PRODUCTION_TIMING, systemScheduler, type Scheduler, type Timing } from "./src/timing.ts";
import { offeredModes, SearchMemory, type ToolSearchMode } from "./src/search.ts";
import { runTool, SEARCH_DROPPED, toolParametersFor, TOOL_DESCRIPTION, TOOL_GUIDELINES, TOOL_NAME, TOOL_UNAVAILABLE, toolError } from "./src/tool.ts";
import { GLYPH, parseBatchView, renderBatch, shownMessage, toolRenderers, type BatchView, type Held } from "./src/transcript.ts";

const UNSUPPORTED_SDK = "UNSUPPORTED_SDK: Blabber needs the Pi of this flake, whose retained-ingress patch provides pi.enqueueMessage; this Pi cannot deliver messages between turns.";
const STALE_CONTEXT = "This extension ctx is stale";
const NOT_ENABLED = "Blabber is not enabled in this session; the user enables it with /blabber enable <room>";
/** Why an enabled session has no poller: there are no connection settings at all. */
const HALT_UNCONFIGURED = "unconfigured";
/** Widget key of the border badge; its place on the border is BORDER_ORDER.blabber. */
const BADGE_KEY = "ponygirls-blabber";
const MODEL_WAKE_TOOL = "blabber_set_wake";

type NoticeLevel = "info" | "warning" | "error";
/** The transitions that leave a line in the transcript. */
type NoticeKind = "wake-budget-spent" | "outage" | "recovered" | "stopped" | "account-changed";

export interface BlabberDependencies {
  /** Path of the defaults file, for messages. */
  defaultsPath: string;
  /** The user's home directory: the status pane shows paths below it as `~/…`. */
  home: string;
  /** Content of the defaults file; null when there is none. */
  readDefaults(): string | null;
  env: SettingsEnvironment & { readonly PI_OFFLINE?: string };
  preferences: PreferenceStore;
  /** Reads the token now; throws `SettingsError` when it is unusable. Called at `/blabber enable` and at session start only. */
  readToken(credential: Credential): string;
  /** A client whose every request carries `token`; it does not read the token itself. */
  connect(connection: Connection, token: string): BlabberClient;
  timing: Timing;
  scheduler: Scheduler;
  /** A fresh framing marker. */
  nextMarker(): string;
  /** The operating-system account and the host this Pi runs on; null when it cannot be told. */
  host: { username(): string | null; hostname(): string | null };
  /** Whether a chat message of the session's own user counts as the user's next prompt for the wake limits (Q213). */
  ownUserMessage: OwnUserMessageRule;
}

/** One session runtime: its recorded state and, while enabled, its connection. */
interface Session {
  ctx: ExtensionContext;
  sessionId: string;
  state: BlabberState;
  /** The user's scope settings and a non-persistent model override. */
  preferences: SessionPreferences;
  modelWake: WakeMode | null;
  settingsView: ScopedSettingsView;
  /** The room membership while the session is enabled and connected; null otherwise. */
  membership: Membership | null;
  poller: Poller | null;
  /** The cursor of the current room that the journal, the recorded state or `attach` established. */
  baseCursor: number;
  /** Restored from the journal at session start; only the user's input refills it. */
  budget: number;
  /** Set by an aborted run, enabled or not, and by a start without proof of a clean stop; only the user's input lifts it. */
  abortHold: boolean;
  /** What set the hold, for the transcript line; meaningful while `abortHold` is set. */
  holdCause: HoldCause;
  /** The sequence of the own user's chat message that last restored the budget; null once the user's input did since. */
  budgetRestoredBy: number | null;
  /**
   * A position of this membership was discarded but the journal refused the
   * state entry that says so: only the journal after `index` counts for it, so
   * the discarded position is never merged back into a later state entry.
   */
  journalFloor: { key: string; index: number } | null;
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
  /** The status pane of this runtime: at most one open, closed when the runtime ends. */
  paneView: CustomViewToggle;
  /** The open status pane; null while it is closed. */
  pane: OpenPane | null;
}

/** What the extension tells the open status pane. */
interface OpenPane {
  /** Read the roster and the recent messages again, and redraw. */
  refresh(): void;
  /** Something the pane shows of the session's own state changed: redraw. */
  changed(): void;
}

/** What `w` in the status pane switches to: each wake mode in turn. */
const NEXT_WAKE: Readonly<Record<WakeMode, WakeMode>> = { dm: "all", all: "off", off: "dm" };

/**
 * What one read of the token makes: this session's membership of one room of
 * one instance under that token. The token is read at `/blabber enable` and at
 * session start and lives only in `client`; the file is not read again for
 * the membership, so a rotated file changes nothing until the next enable or
 * start. An enable replaces the membership as a whole.
 */
interface Membership {
  endpoint: string;
  room: string;
  /** Every request of the membership: pulls, posts, history, roster, detach and the extension's own attaches. */
  client: BlabberClient;
  /**
   * The account and handle an attach under this token confirmed. Null while a
   * resumed session's first attach is pending or has failed: nothing acts for
   * the membership then.
   */
  confirmed: { owner: string; handle: string } | null;
  /** What the tool's searches under this token remember: capabilities, the last Retry-After, ranking windows. */
  search: SearchMemory;
}

/** This session's handle in the room, as the server reported it; shown only through `safeHandle`. */
function handleOf(membership: Membership | null): string | null {
  return membership === null || membership.confirmed === null ? null : membership.confirmed.handle;
}

/** Settings whose token was read once; the token goes into a client and nowhere else. */
type ReadSettings = Exclude<SettingsResolution, { kind: "ready" }> | { kind: "ready"; connection: Connection; token: string };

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

/**
 * The notice of a poller that stopped. `forbidden` has two causes the server
 * does not tell apart: the session was removed, or the room was archived.
 */
function stopNotice(room: string, failure: PollFailure): string {
  const cause = `Blabber: polling of room ${room} stopped (${failureText(failure)}).`;
  if (failure.code === "forbidden") {
    return `${cause} This session was removed from the room, or the room was archived; the server does not say which. Run /blabber enable ${room} to join again; an archived room refuses until it is reopened.`;
  }
  if (failure.code === CLIENT_CODE.cursorNotOfRoom) {
    return `${cause} The room is not the one this session's position was taken in. Run /blabber enable ${room} to join it again from its present head.`;
  }
  return `${cause} Run /blabber enable ${room} again once this is resolved.`;
}

export function registerBlabber(pi: ExtensionAPI, deps: BlabberDependencies): void {
  let session: Session | null = null;
  let toolVisible = false;
  let modelToolVisible = false;
  const effectiveWake = (s: Session): WakeMode => s.modelWake !== null && modelWakeAllowed(s.preferences.modelLimit, s.modelWake)
    ? s.modelWake : s.state.wake;
  const trusted = (ctx: ExtensionContext): boolean => ctx.isProjectTrusted() && deps.preferences.projectTrusted(ctx.cwd);
  const fileLayer = (ctx: ExtensionContext, scope: FileScope): FileOverrides => scope === "project" && !trusted(ctx)
    ? {} : deps.preferences.read(scope, ctx.cwd);
  const roomPreferences = (ctx: ExtensionContext, overrides: RoomOverrides): RoomPreferences =>
    resolveRoomPreferences(fileLayer(ctx, "global"), fileLayer(ctx, "project"), overrides);
  const autoJoinOptIn = (ctx: ExtensionContext): boolean => trusted(ctx) && (deps.preferences.read("project", ctx.cwd).autoJoin
    ?? deps.preferences.read("global", ctx.cwd).autoJoin ?? DEFAULT_PREFERENCES.autoJoin);
  const autoJoinAllowed = (ctx: ExtensionContext, root: string): boolean => projectRoot(ctx.cwd) === root && autoJoinOptIn(ctx);
  /** The search modes the registered tool offers. */
  let offered: readonly ToolSearchMode[] = ["lexical"];

  /** The connection settings without the token. */
  const settingsOf = (): SettingsResolution => {
    let text: string | null;
    try {
      text = deps.readDefaults();
    } catch {
      return { kind: "error", code: "invalid-defaults", detail: "the defaults file cannot be read" };
    }
    return resolveConnection(text, deps.env);
  };

  const modelWakeTool = defineTool({
    name: MODEL_WAKE_TOOL, label: "Blabber wake mode", exposure: "hidden",
    description: "Set the temporary wake mode of this Blabber session within its user's explicit limit. Does not replay messages or modify permissions.",
    parameters: Type.Object({ mode: Type.Union([Type.Literal("off"), Type.Literal("dm"), Type.Literal("all")]) }, { additionalProperties: false }),
    async execute(_id, args, signal, _onUpdate, ctx) {
      const s = current(ctx);
      if (s === null) throw new Error("Blabber session is not available");
      const mode = choose(WAKE_MODES, args.mode, "wake mode");
      return enqueue(s, async () => {
        signal?.throwIfAborted();
        if (!alive(s) || !s.state.enabled || s.membership === null || !modelWakeAllowed(s.preferences.modelLimit, mode)) {
          throw new Error("This Blabber session has not granted that wake mode to the model");
        }
        s.modelWake = mode;
        pokePoller(s);
        s.pane?.changed();
        return { content: [{ type: "text" as const, text: `Blabber wake is temporarily ${mode} in this session.` }], details: { mode } };
      });
    },
  });

  function reconcileModelWakeTool(enabled: boolean): void {
    const limit = session?.preferences.modelLimit;
    const exposed = enabled && session !== null && limit !== undefined && limit !== "disabled";
    if (modelToolVisible !== exposed) {
      pi.registerTool({ ...modelWakeTool, exposure: exposed ? "direct" : "hidden" });
      modelToolVisible = exposed;
    }
    const active = pi.getActiveTools();
    if (active.includes(MODEL_WAKE_TOOL) !== exposed) {
      pi.setActiveTools(exposed ? [...active, MODEL_WAKE_TOOL] : active.filter((name) => name !== MODEL_WAKE_TOOL));
    }
  }

  /** The settings with the token, read once; the endpoint is checked against it before it is shown, requested or recorded. */
  const readSettings = (): ReadSettings => {
    const read: { token: string | null } = { token: null };
    const settings = requireUsableCredential(settingsOf(), (credential) => {
      read.token = deps.readToken(credential);
      return read.token;
    });
    if (settings.kind !== "ready") return settings;
    if (read.token === null) throw new Error("usable settings without a token read");
    return { kind: "ready", connection: settings.connection, token: read.token };
  };

  /** What `/blabber` shows: the settings without the token. */
  const shownSettings = (read: ReadSettings): SettingsResolution => (read.kind === "ready" ? { kind: "ready", connection: read.connection } : read);

  /** The search modes the current membership's capabilities list; Lexical, which the contract serves always, until they are read. */
  const modesNow = (): ToolSearchMode[] => (session === null || session.membership === null ? ["lexical"] : offeredModes(session.membership.search.capabilities));

  /**
   * The Decisions pattern: a hidden tool cannot be reached; the active set follows the exposure. The tool is registered
   * again when its exposure changes and when the modes it offers do.
   */
  const reconcileTool = (enabled: boolean): void => {
    const modes = modesNow();
    if (toolVisible !== enabled || modes.join() !== offered.join()) {
      pi.registerTool({ ...tool, parameters: toolParametersFor(modes), exposure: enabled ? "direct" : "hidden" });
      toolVisible = enabled;
      offered = modes;
    }
    const active = pi.getActiveTools();
    if (active.includes(TOOL_NAME) !== enabled) {
      pi.setActiveTools(enabled ? [...active, TOOL_NAME] : active.filter((name) => name !== TOOL_NAME));
    }
    reconcileModelWakeTool(enabled);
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
    s.paneView.dispose();
    s.settingsView.dispose();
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

  /** The token read at session start names another account than the saved state: said once, with the handle it acts under now. */
  const accountNotice = (s: Session, room: string, handle: string): void => {
    transcriptNotice(s, room, "account-changed",
      `Blabber: the token names another account than this session's saved state; it now acts in room ${room} as ${safeHandle(handle)}.`, "info");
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
    // What changes the badge (an outage, a recovery, a stop, waiting messages) the open pane shows as well.
    if (s.pane !== null) s.pane.changed();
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
    const key: CheckpointKey | null = known ? { sessionId: s.sessionId, endpoint: next.endpoint!, owner: next.owner, room: next.room! } : null;
    const checkpoint = key !== null ? resumeCursor(journalFor(s, key, entries), key) : 0;
    recordAt(s, next, known ? Math.max(base, checkpoint) : 0);
  };

  const keyText = (key: CheckpointKey): string => JSON.stringify([key.sessionId, key.endpoint, key.owner, key.room]);

  /** The journal as it counts for a membership: after a discard whose state entry was refused, only what followed it. */
  const journalFor = (s: Session, key: CheckpointKey, entries: readonly JournalEntry[]): readonly JournalEntry[] =>
    s.journalFloor !== null && s.journalFloor.key === keyText(key) ? entries.slice(s.journalFloor.index) : entries;

  /**
   * The one decision of every attach path (enable, accept, the attach of a
   * resume or after an outage, the report of a changed model): the saved and
   * the carried position against the head the attach reports.
   */
  const decidePosition = (s: Session, key: CheckpointKey, carried: number | null, result: AttachResult, entries: readonly JournalEntry[]): CursorChoice =>
    positionAfterAttach(savedPosition(journalFor(s, key, entries), key), carried, result.cursor, result.room.lastSeq);

  /**
   * Records a discarded position: a state entry with exactly the attach's
   * cursor, never merged with the old one. The journal floor keeps the old
   * position from counting again if the journal refuses the entry; what
   * `pi.appendEntry` throws is the caller's to handle.
   */
  const recordDiscard = (s: Session, key: CheckpointKey, next: BlabberState, cursor: number, entries: readonly JournalEntry[]): void => {
    s.journalFloor = { key: keyText(key), index: entries.length };
    recordAt(s, next, cursor);
  };

  /** Appends the state entry with exactly this cursor: the one that discards a checkpoint beyond the room's head. */
  const recordAt = (s: Session, next: BlabberState, cursor: number): void => {
    const preferences = next.preferences ?? s.preferences;
    const state: BlabberState = { ...next, preferences, cursor };
    pi.appendEntry(STATE_TYPE, state);
    if (preferences.wake !== s.preferences.wake || preferences.modelLimit !== s.preferences.modelLimit || state.wake !== s.state.wake) s.modelWake = null;
    s.state = state;
    s.preferences = preferences;
    s.tracked = true;
  };

  /**
   * Appends a wake record and says whether the journal took it. A refusal is
   * said once per streak; what it means is the caller's to decide, and every
   * caller decides for less authority, never for more.
   */
  const writeWake = (s: Session, wake: WakeState, sealed: boolean, grant: WakeGrant | null): boolean => {
    const entry: WakeEntry = { v: STATE_VERSION, sessionId: s.sessionId, budget: wake.budget, abortHold: wake.abortHold, sealed, ...(grant === null ? {} : { grant }) };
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
  const attachNow = async (s: Session, client: BlabberClient, room: string, nick: string, about: string, accept: AcceptMode, signal: AbortSignal): Promise<AttachResult> => {
    const { agent } = identityOf(s);
    const request = new AttachRequest(room, sessionKeyFor(s.sessionId), agent, nick, about, acceptOf(accept), undefined);
    const result = await client.attach(request, signal);
    // Before anything of it is used: its cursor may become a checkpoint.
    requireCoherentAttach(request, result);
    if (session === s) {
      s.reportedAgent = agent;
      s.identityFailure = null;
    }
    return result;
  };

  /** The room has an older identification than the current one: send it, unless nothing can be sent now. */
  const reportIdentity = async (s: Session): Promise<void> => {
    const { nick } = s.state;
    const membership = s.membership;
    if (session !== s || !s.state.enabled || nick === null || membership === null || s.poller === null) return;
    const { room, client, confirmed } = membership;
    // A stopped poller needs /blabber enable; before the first attach of a resumed session the poller's own attach carries the identity.
    if (s.poller.connection.kind === "stopped" || s.reportedAgent === null || confirmed === null) return;
    if (sameAgent(identityOf(s).agent, s.reportedAgent)) {
      s.identityFailure = null;
      return;
    }
    try {
      const result = await attachNow(s, client, room, nick, s.state.about, s.state.accept, s.lifetime.signal);
      if (session !== s || s.membership !== membership || s.poller === null) return;
      // Another account answered for the same token: its membership has a cursor of its own.
      if (result.participant.owner !== confirmed.owner) {
        reconfirm(s);
        return;
      }
      const key: CheckpointKey = { sessionId: s.sessionId, endpoint: membership.endpoint, owner: confirmed.owner, room };
      const choice = decidePosition(s, key, s.poller.cursor, result, withHost(s, [], () => s.ctx.sessionManager.getEntries()));
      if (choice.discarded) {
        discardCheckpoint(s, key, choice.cursor);
        stopPolling(s);
        s.baseCursor = choice.cursor;
        startPoller(s, membership, false, choice.cursor, confirmed.owner, deps.scheduler.now());
      }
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
    if (session !== s || !s.state.enabled || s.membership === null || s.poller === null) return;
    cancelIdentityTimer(s);
    s.identityTimer = deps.scheduler.setTimeout(() => {
      s.identityTimer = null;
      void enqueue(s, () => reportIdentity(s)).catch(() => undefined);
    }, deps.timing.identityDebounceMs);
  };

  const pokePoller = (s: Session): void => {
    s.poller?.activityChanged();
    // The activity, the budget, the hold or the wake mode may have changed: the open pane shows them.
    if (s.pane !== null) s.pane.changed();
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
    if (s.tracked) writeWake(s, { budget: s.budget, abortHold: true }, false, null);
    pokePoller(s);
  };

  /**
   * Q213: a message of the own user addressed to this session grants what the
   * selected answer gives, before the batch's own delivery is decided. One
   * grant per message: it is recorded in the wake journal, with the membership
   * and the newest sequence granted for, before it is applied, and a message at
   * or below the last sequence recorded grants nothing, so a batch delivered
   * again (a pull retried after Pi refused a later batch, a crash, a reload)
   * cannot grant twice. A grant the journal refuses is not applied. Says
   * whether the budget was restored.
   */
  const grantForOwnUser = (s: Session, membership: Membership, confirmed: { owner: string; handle: string }, batch: readonly Message[]): boolean => {
    const rule = deps.ownUserMessage;
    if (!rule.restoresBudget && !rule.liftsHolds) return false;
    const addressed = batch.filter((message) => isOwnUserMessageToSession(message, confirmed.owner, confirmed.handle));
    if (addressed.length === 0) return false;
    const key: CheckpointKey = { sessionId: s.sessionId, endpoint: membership.endpoint, owner: confirmed.owner, room: membership.room };
    const last = lastGrantedSeq(withHost(s, [], () => s.ctx.sessionManager.getEntries()), key);
    const fresh = addressed.filter((message) => last === null || message.seq > last);
    if (fresh.length === 0) return false;
    const granted = afterOwnUserMessages({ budget: s.budget, abortHold: s.abortHold }, fresh.length, rule);
    const grant: WakeGrant = { endpoint: membership.endpoint, owner: confirmed.owner, room: membership.room, seq: fresh[fresh.length - 1]!.seq };
    if (!writeWake(s, granted, false, grant)) return false;
    const restored = granted.budget > s.budget;
    if (restored) s.budgetRestoredBy = fresh[0]!.seq;
    s.budget = granted.budget;
    s.abortHold = granted.abortHold;
    return restored;
  };

  const deliver = (s: Session, membership: Membership, result: PullResult): void => {
    const { endpoint, room, confirmed } = membership;
    // The poller pulls only after an attach confirmed the account.
    if (confirmed === null) throw new Error("a pull result arrived for a membership no attach has confirmed");
    const owner = confirmed.owner;
    const running = withHost(s, false, () => !s.ctx.isIdle());
    splitBatches(result.messages).forEach((batch, index) => {
      const direct = batch.filter(isDirect).length;
      const omitted = index === 0 ? result.omitted : 0;
      const framed = frame({ kind: "incoming", room, self: confirmed.handle, owner, messages: batch, omitted }, deps.nextMarker);
      const restored = grantForOwnUser(s, membership, confirmed, batch);
      // The unit is debited in the journal before Pi is asked for the turn: a wake whose debit
      // cannot be written is not asked for, so no reload can find it unspent.
      const wake = effectiveWake(s);
      const triggerTurn = decideDelivery(direct, wake, s.budget, s.abortHold).triggerTurn
        && writeWake(s, { budget: s.budget - 1, abortHold: false }, false, null);
      if (triggerTurn) s.budget -= 1;
      // What kept the batch from asking for a turn, in the order decideDelivery weighs it; a refused debit last.
      const held: Held | null = triggerTurn ? null
        : !isEligible(direct, wake) ? "wake" : s.abortHold ? s.holdCause : s.budget === 0 ? "budget" : "unsaved";
      const details: BatchView = {
        v: STATE_VERSION, sessionId: s.sessionId, endpoint, owner, room, firstSeq: batch[0]!.seq, lastSeq: batch[batch.length - 1]!.seq,
        count: batch.length, omitted, direct, triggered: triggerTurn,
        self: confirmed.handle, running, held, restored, messages: batch.map((message) => shownMessage(message, owner)),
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
      // Pi took this batch: the open pane reads again (its feed folds the reads of one pull into one more).
      if (s.pane !== null) s.pane.refresh();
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
  const startPoller = (s: Session, membership: Membership, confirm: boolean, cursor: number, cursorOwner: string | null, contact: number | null): void => {
    const { endpoint, room, client } = membership;
    const poller: Poller = new Poller({
      client, timing: deps.timing, scheduler: deps.scheduler, room, sessionKey: sessionKeyFor(s.sessionId), cursor, contact,
      attach: !confirm ? null : (signal) => enqueue(s, async () => {
        const { nick } = s.state;
        // A command that ran first may have ended this poller, replaced the membership or changed what is to be sent.
        if (session !== s || s.poller !== poller || s.membership !== membership || !s.state.enabled || s.state.room !== room || nick === null) return null;
        const result = await attachNow(s, client, room, nick, s.state.about, s.state.accept, signal);
        if (session !== s || s.poller !== poller || s.membership !== membership) return null;
        const owner = result.participant.owner;
        const handle = result.participant.handle;
        membership.confirmed = { owner, handle };
        // The pane reads only for a confirmed membership: this one now is.
        if (s.pane !== null) s.pane.changed();
        if (s.state.owner !== owner) {
          // The token read at the start names another account than the saved state: said once, as the state in memory follows it.
          if (s.state.owner !== null) accountNotice(s, room, handle);
          // Kept in memory: every later state entry carries this account, and every start confirms it again.
          s.state = { ...s.state, owner };
        }
        const key: CheckpointKey = { sessionId: s.sessionId, endpoint, owner, room };
        const choice = decidePosition(s, key, owner === cursorOwner ? cursor : null, result, withHost(s, [], () => s.ctx.sessionManager.getEntries()));
        if (choice.discarded) discardCheckpoint(s, key, choice.cursor);
        if (owner === cursorOwner && !choice.discarded && choice.cursor === cursor) return null;
        s.baseCursor = choice.cursor;
        return choice.cursor;
      }),
      activity: () => withHost(s, Activity.Unknown, () => reportedActivity(!s.ctx.isIdle(), effectiveWake(s), s.budget, s.abortHold)),
      deliver: (result) => deliver(s, membership, result),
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
          transcriptNotice(s, room, "stopped", stopNotice(room, failure), "error");
        },
      },
    });
    s.poller = poller;
    s.outage = false;
    poller.start();
    refreshBadge(s);
  };

  /**
   * The checkpoint of the membership lies beyond the room's head: the room is
   * not the one it was taken in. A state entry with the attach's cursor makes
   * the journal forget it; if the journal refuses, the runtime pulls from the
   * attach's cursor all the same and the next start finds the stale checkpoint
   * and discards it again.
   */
  const discardCheckpoint = (s: Session, key: CheckpointKey, cursor: number): void => {
    try {
      recordDiscard(s, key, s.state, cursor, withHost(s, [], () => s.ctx.sessionManager.getEntries()));
    } catch (error) {
      if (isStale(error)) return;
      notify(s, `Blabber: room ${key.room} is behind this session's saved position, which was discarded for this run only: the session journal refused the change (${failureText(describeFailure(error))}).`, "warning");
    }
  };

  /**
   * The room may hold this membership otherwise than the session assumes: an
   * attach was answered by something that does not answer it, or by another
   * account. The running pull is withdrawn, and nothing is pulled until an
   * attach with the recorded state has been confirmed.
   */
  const reconfirm = (s: Session): void => {
    const { poller, membership } = s;
    if (poller === null || membership === null || poller.connection.kind === "stopped") return;
    const cursor = poller.cursor;
    stopPolling(s);
    startPoller(s, membership, true, cursor, membership.confirmed === null ? s.state.owner : membership.confirmed.owner, poller.lastContact);
  };

  const resume = (s: Session, endpoint: string, room: string, entries: readonly JournalEntry[]): void => {
    const halt = (failure: PollFailure, message: string): void => {
      s.halted = failure;
      reconcileTool(false);
      refreshBadge(s);
      notify(s, message, "error");
    };
    if (typeof pi.enqueueMessage !== "function") {
      halt({ code: "unsupported-sdk", detail: "this Pi has no pi.enqueueMessage", retryAfterMs: null, reason: null }, UNSUPPORTED_SDK);
      return;
    }
    const settings = readSettings();
    if (settings.kind !== "ready") {
      const failure: PollFailure = settings.kind === "error"
        ? { code: settings.code, detail: settings.detail, retryAfterMs: null, reason: null }
        : { code: HALT_UNCONFIGURED, detail: "no connection settings", retryAfterMs: null, reason: null };
      halt(failure, `Blabber: this session is enabled for room ${room}, but the connection settings are unusable (${failureText(failure)}). Nothing is polled; run /blabber for details.`);
      return;
    }
    if (!savedEndpointUsable(endpoint, settings.token)) {
      // Not shown: it may carry the token or fail another rule of today's.
      halt({ code: "endpoint-changed", detail: "the saved membership is of another endpoint than the settings name", retryAfterMs: null, reason: null },
        `Blabber: this session is enabled for room ${room} on another endpoint than the connection settings name. Nothing is polled; run /blabber enable ${room} to join there, or /blabber disable.`);
      return;
    }
    if (settings.connection.endpoint !== endpoint) {
      // A cursor of one service instance says nothing about a room of the same name on another.
      halt({ code: "endpoint-changed", detail: `the saved membership is of ${endpoint}; the settings now name ${settings.connection.endpoint}`, retryAfterMs: null, reason: null },
        `Blabber: this session is enabled for room ${room} on ${endpoint}, but the connection settings now name ${settings.connection.endpoint}. Nothing is polled; run /blabber enable ${room} to join there, or /blabber disable.`);
      return;
    }
    const membership: Membership = { endpoint, room, client: deps.connect(settings.connection, settings.token), confirmed: null, search: new SearchMemory() };
    s.membership = membership;
    // Provisional: the attach before the first pull confirms the account, and another account has another cursor.
    s.baseCursor = resumeCursor(entries, { sessionId: s.sessionId, endpoint, owner: s.state.owner, room });
    reconcileTool(true);
    startPoller(s, membership, true, s.baseCursor, s.state.owner, null);
  };

  pi.on("session_start", (event, ctx) => {
    const sessionId = ctx.sessionManager.getSessionId();
    const alreadyStarted = session?.sessionId === sessionId;
    if (session !== null) release(session);
    const entries: readonly JournalEntry[] = ctx.sessionManager.getEntries();
    const recorded = reconstructState(entries, sessionId);
    const tracked = hasBlabberRecord(entries, sessionId);
    const preferences: SessionPreferences = recorded.preferences
      ?? (tracked ? { wake: recorded.wake, accept: recorded.accept } : {});
    let state: BlabberState = recorded;
    let preferencesError: unknown = null;
    try { state = { ...recorded, ...roomPreferences(ctx, preferences) }; }
    catch (error) { preferencesError = error; }
    // The budget and the hold belong to the session, not to this run of it. A session that existed before carries
    // them over only with proof of a clean stop; a new one (a new session, a fork, a clone) starts full.
    const wake = reconstructWake(entries, sessionId, event.reason !== "new" && event.reason !== "fork");
    const s: Session = {
      ctx, sessionId, state, preferences, modelWake: null, settingsView: new ScopedSettingsView("fullscreen"),
      membership: null, poller: null, baseCursor: 0, budget: wake.budget, abortHold: wake.abortHold,
      holdCause: holdCauseAtStart(entries, sessionId), budgetRestoredBy: null, journalFloor: null, tracked,
      delivered: deliveredCount(entries, sessionId), halted: null, reportedAgent: null, identityFailure: null, identityTimer: null,
      unsavedDisable: false, wakeUnsaved: false, lifetime: new AbortController(), queue: Promise.resolve(),
      outage: false, waiting: 0, waitingDirect: 0, badge: null, paneView: new CustomViewToggle("fullscreen"), pane: null,
    };
    session = s;
    if (preferencesError !== null) withHost(s, undefined, () => ctx.ui.notify("Blabber preferences could not be read. Keeping this session's saved settings.", "warning"));
    if (state.enabled && state.room !== null && state.nick !== null && state.endpoint !== null) {
      resume(s, state.endpoint, state.room, entries);
    } else {
      reconcileTool(false);
      if (!tracked && !alreadyStarted && preferencesError === null && !/^(?:1|true|yes)$/i.test(deps.env.PI_OFFLINE ?? "")) {
        return enqueue(s, async () => {
          if (!alive(s) || !canAutoJoin(ctx, event.reason) || !autoJoinOptIn(ctx)) return;
          await enable(s, ctx, { kind: "auto-join", root: projectRoot(ctx.cwd) });
        }).catch((error: unknown) => {
          if (alive(s)) withHost(s, undefined, () => say(ctx, `Blabber: could not auto-join (${reasonOf(error)}).`, "warning"));
        });
      }
    }
  });

  pi.on("session_tree", (_event, ctx) => {
    const s = current(ctx);
    reconcileTool(s !== null && s.state.enabled && s.membership !== null);
  });

  pi.on("session_shutdown", () => {
    const s = session;
    if (s === null) return;
    // The seal: what the next start of this session may carry over. Only an idle session stops cleanly;
    // one that ends during a run leaves an open record, and the next start waits for the user's prompt.
    if (s.tracked) writeWake(s, { budget: s.budget, abortHold: s.abortHold }, withHost(s, false, () => s.ctx.isIdle()), null);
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
    s.budgetRestoredBy = null;
    if (s.budget === WAKE_BUDGET && !s.abortHold) return;
    s.budget = WAKE_BUDGET;
    s.abortHold = false;
    // A grant the journal refuses holds for this runtime only; each wake still needs its own debit written first.
    if (s.tracked) writeWake(s, { budget: s.budget, abortHold: false }, false, null);
    pokePoller(s);
  });

  // In `context_with_system`, not `context`: a `context` handler that returns another list makes Pi put the whole
  // prompt and every tool declaration into one leading system message, and a tool loaded later or a changed prompt
  // section then changes the beginning of the request (the provider's prompt cache is lost from there).
  pi.on("context_with_system", (event, ctx) => {
    // Pi forwards the original messages when the handler throws, so every path here returns.
    const s = current(ctx);
    const batches = s !== null && s.state.enabled;
    // The account a batch was delivered under must be the session's now: the confirmed membership's, or while a
    // resumed session's attach is pending, the recorded state's. An entry that records none predates the own-user block.
    const account = s === null ? null : s.membership !== null && s.membership.confirmed !== null ? s.membership.confirmed.owner : s.state.owner;
    const ofAccount = (details: unknown): boolean => {
      const batch = parseBatchDetails(details);
      return batch === null || batch.owner === null || batch.owner === account;
    };
    // Notices are for the user and never reach a provider; batches do while the session is enabled, under their account.
    const kept = event.messages.filter((message) => message.role !== "custom" || (message.customType !== NOTICE_TYPE
      && (message.customType !== MESSAGE_TYPE || (batches && ofAccount(message.details)))));
    return kept.length === event.messages.length ? undefined : { messages: kept };
  });

  const tool = defineTool({
    name: TOOL_NAME,
    label: "Blabber",
    description: TOOL_DESCRIPTION,
    promptGuidelines: [...TOOL_GUIDELINES],
    annotations: { readOnlyHint: false, destructiveHint: false, openWorldHint: true },
    parameters: toolParametersFor(["lexical"]),
    renderCall: (args, theme, context) => toolRenderers.renderCall(args, theme, context),
    renderResult: (result, options, theme, context) => toolRenderers.renderResult(result, options, theme, context),
    async execute(toolCallId, params, signal, _onUpdate, ctx) {
      const s = current(ctx);
      const membership = s === null ? null : s.membership;
      if (s === null || !s.state.enabled || membership === null) throw new Error(NOT_ENABLED);
      // The tool acts only for a confirmed membership; nothing is sent before.
      if (membership.confirmed === null) {
        throw new Error(`${TOOL_UNAVAILABLE}: this session is not attached to room ${membership.room} yet, so nothing was sent; it attaches on its own when the room can be reached, and /blabber shows why it has not`);
      }
      const combined = signal === undefined ? s.lifetime.signal : AbortSignal.any([signal, s.lifetime.signal]);
      const confirmed = membership.confirmed;
      try {
        const outcome = await runTool({
          client: membership.client, room: membership.room, sessionKey: sessionKeyFor(s.sessionId), self: membership.confirmed.handle, owner: membership.confirmed.owner,
          nextMarker: deps.nextMarker, search: { memory: membership.search, scheduler: deps.scheduler, timing: deps.timing },
        },
          toolCallId, params, combined);
        // What a search returned belongs to the membership it was made under: after a change meanwhile it is dropped.
        const now = s.membership;
        if (params.action === "search" && (session !== s || !s.state.enabled || now === null || now.confirmed === null || now.endpoint !== membership.endpoint
          || now.room !== membership.room || now.confirmed.owner !== confirmed.owner)) throw new Error(SEARCH_DROPPED);
        return { content: [{ type: "text", text: outcome.text }], details: outcome.details };
      } catch (error) {
        throw toolError(error);
      } finally {
        // A search may have read the capabilities: the tool offers the modes they list.
        if (params.action === "search" && session === s) reconcileTool(toolVisible);
      }
    },
  });

  pi.registerTool({ ...tool, exposure: "hidden" });

  // One line per delivered batch; an entry without the presentation fields keeps Pi's default rendering.
  pi.registerMessageRenderer(MESSAGE_TYPE, (message, options, theme) => {
    const view = parseBatchView(message.details);
    return view === null ? undefined : renderBatch(view, options.expanded, theme, options.outputPad);
  });

  const say = (ctx: ExtensionContext, message: string, level: NoticeLevel): void => ctx.ui.notify(sanitizeNotice(message), level);
  const alive = (s: Session): boolean => session === s && !s.lifetime.signal.aborted;
  const reasonOf = (error: unknown): string => failureText(describeFailure(error));

  /** The runtime of a session that is in no room: nothing polls, nothing can be sent, the tool is hidden. */
  const leaveRuntime = (s: Session): void => {
    stopPolling(s);
    s.modelWake = null;
    s.membership = null;
    s.halted = null;
    s.reportedAgent = null;
    s.identityFailure = null;
    s.outage = false;
    s.waiting = 0;
    s.waitingDirect = 0;
    reconcileTool(false);
    // The pane drops what it read for the membership at once, and its read in flight.
    if (s.pane !== null) s.pane.changed();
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

  /**
   * The running pull is withdrawn first and whatever it still returns is
   * dropped; then the token is read, and only an attach that confirmed room,
   * nick, owner and policy, and a state the journal took, replace the
   * membership as a whole.
   */
  const enable = async (s: Session, ctx: ExtensionContext,
    joinRequest: Extract<Command, { kind: "enable" }> | { kind: "auto-join"; root: string }): Promise<void> => {
    if (typeof pi.enqueueMessage !== "function") {
      say(ctx, UNSUPPORTED_SDK, "error");
      return;
    }
    const previous = s.state;
    const policies = roomPreferences(ctx, s.preferences);
    const old = s.membership;
    const oldPoller = s.poller;
    // What the running poller of the old membership already handed to Pi: not pulled again under the same account.
    const handedOver = oldPoller === null ? 0 : oldPoller.cursor;
    const running = oldPoller !== null && oldPoller.connection.kind !== "stopped";
    if (running) stopPolling(s);
    /** Nothing was given up: the old membership polls on as it did; `confirmFirst` when the room may now hold it otherwise. */
    const restore = (confirmFirst: boolean): void => {
      if (!running || old === null || !alive(s) || s.membership !== old || s.poller !== null) return;
      startPoller(s, old, confirmFirst || (oldPoller !== null && !oldPoller.attached), handedOver, old.confirmed === null ? previous.owner : old.confirmed.owner,
        oldPoller === null ? null : oldPoller.lastContact);
    };
    const read = readSettings();
    if (read.kind !== "ready") {
      say(ctx, read.kind === "unconfigured" ? configurationHelp(deps.defaultsPath)
        : `Blabber: the connection settings are invalid (${read.code}: ${read.detail}). Fix ${deps.defaultsPath} or the BLABBER_* variables.`, read.kind === "unconfigured" ? "info" : "error");
      restore(false);
      return;
    }
    const endpoint = read.connection.endpoint;
    const sessionKey = sessionKeyFor(s.sessionId);
    const signal = s.lifetime.signal;
    const client = deps.connect(read.connection, read.token);
    let command: Extract<Command, { kind: "enable" }>;
    let expectedOwner: string | null = null;
    try {
      await requireSupportedVersion(client, signal);
      if (!alive(s)) return;
      if (joinRequest.kind === "auto-join") {
        if (!autoJoinAllowed(ctx, joinRequest.root)) return;
        const identity = await client.whoami(signal);
        if (!alive(s) || !autoJoinAllowed(ctx, joinRequest.root)) return;
        const room = autoJoinRoom(identity.userId, joinRequest.root);
        if (room === null) {
          say(ctx, "Blabber: auto-join skipped: the account and project do not form a valid room id.", "warning");
          return;
        }
        command = { kind: "enable", room, nick: null, about: null };
        expectedOwner = identity.userId;
      } else command = joinRequest;
    } catch (error) {
      if (!alive(s)) return;
      say(ctx, `Blabber: cannot enable (${reasonOf(error)}). Nothing changed.`, "error");
      restore(false);
      return;
    }
    if (!alive(s)) return;
    // The same room of the same service instance: a room of that name elsewhere is another membership.
    const sameRoom = previous.room === command.room && previous.endpoint === endpoint;
    const nick = command.nick !== null ? command.nick : sameRoom && previous.nick !== null ? previous.nick : defaultNick(ctx.cwd, s.sessionId);
    const about = command.about !== null ? command.about : sameRoom ? previous.about : "";
    // Leaving another room comes first, with the old membership's own token.
    let leftPrevious = false;
    if (previous.enabled && previous.room !== null && !sameRoom) {
      leftPrevious = true;
      stopPolling(s);
      if (old !== null) {
        try {
          await old.client.detach(new DetachRequest(old.room, sessionKey, undefined), signal);
        } catch (error) {
          if (!alive(s)) return;
          say(ctx, `Blabber: could not detach from room ${old.room} (${reasonOf(error)}); it shows this session until its presence expires.`, "warning");
        }
        if (!alive(s)) return;
      }
    }
    let result: AttachResult;
    try {
      result = await attachNow(s, client, command.room, nick, about, policies.accept, signal);
      if (joinRequest.kind === "auto-join") {
        try {
          if (result.participant.owner !== expectedOwner || !autoJoinAllowed(ctx, joinRequest.root)) {
            throw new Error("Blabber account, project, trust, or Auto-join preference changed");
          }
        } catch (error) {
          try { await client.detach(new DetachRequest(command.room, sessionKey, undefined), signal); }
          catch {
            if (alive(s)) say(ctx, "Blabber: auto-join was not saved; detach did not confirm, and the room may show this session until presence expires.", "warning");
            return;
          }
          throw error;
        }
      }
    } catch (error) {
      if (!alive(s)) return;
      const reason = reasonOf(error);
      if (!leftPrevious) {
        if (previous.enabled && sameRoom && doesNotAnswer(error)) {
          restore(true);
          say(ctx, `Blabber: could not join room ${command.room} as ${nick} (${reason}). The recorded state stands; nothing is delivered until the room has confirmed it.`, "error");
          return;
        }
        restore(false);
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
    const handle = result.participant.handle;
    // The old membership of the same room under another account is left as well, with its own token.
    const oldOfOtherOwner = !leftPrevious && old !== null && old.confirmed !== null && old.confirmed.owner !== owner ? old : null;
    const leaveOldOwner = async (): Promise<void> => {
      if (oldOfOtherOwner === null) return;
      try {
        await oldOfOtherOwner.client.detach(new DetachRequest(oldOfOtherOwner.room, sessionKey, undefined), signal);
      } catch (error) {
        if (alive(s)) say(ctx, `Blabber: could not detach the previous account's participant from room ${oldOfOtherOwner.room} (${reasonOf(error)}); it shows until its presence expires.`, "warning");
      }
    };
    const entries = ctx.sessionManager.getEntries();
    const key: CheckpointKey = { sessionId: s.sessionId, endpoint, owner, room: command.room };
    // What the running poller of the same membership reached counts as well; another account's does not.
    const carried = sameRoom && oldPoller !== null && old !== null && old.confirmed !== null && old.confirmed.owner === owner ? handedOver : null;
    const choice = decidePosition(s, key, carried, result, entries);
    const base = choice.cursor;
    try {
      const next: BlabberState = { ...previous, ...policies, enabled: true, endpoint, owner, room: command.room, nick, about };
      if (choice.discarded) recordDiscard(s, key, next, base, entries);
      else record(s, next, entries, base);
    } catch (error) {
      const reason = reasonOf(error);
      // No membership without a record: the room is left again and nothing is polled.
      try {
        await client.detach(new DetachRequest(command.room, sessionKey, undefined), signal);
      } catch {
        // The room drops the participant when its presence expires.
      }
      if (!alive(s)) return;
      await leaveOldOwner();
      if (!alive(s)) return;
      leaveRuntime(s);
      const unsaved = previous.enabled ? recordDisabled(s, previous, entries) : null;
      say(ctx, `Blabber: could not enable: the session journal refused the state (${reason}). Left room ${command.room} again; this session is not enabled.${unsaved === null ? "" : unsavedNote(unsaved)}`, "error");
      return;
    }
    const membership: Membership = { endpoint, room: command.room, client, confirmed: { owner, handle }, search: new SearchMemory() };
    stopPolling(s);
    if (!sameRoom) {
      s.waiting = 0;
      s.waitingDirect = 0;
    }
    s.modelWake = null;
    s.membership = membership;
    s.baseCursor = base;
    s.halted = null;
    s.unsavedDisable = false;
    reconcileTool(true);
    // The attach just now is the membership's first answer of the server.
    startPoller(s, membership, false, base, owner, deps.scheduler.now());
    const others = result.roster.filter((participant) => !(participant.owner === owner && participant.nick === result.participant.nick) && participant.presence !== Presence.Left).length;
    const account = previous.owner !== null && previous.owner !== owner ? ` This session now acts as ${safeHandle(handle)}, under another account than before.` : "";
    say(ctx, `Blabber: joined room ${command.room} as ${safeHandle(handle)}; ${others === 0 ? "nobody else is here yet" : `${others} other ${others === 1 ? "participant" : "participants"}`}. `
      + `Wake ${s.state.wake}, accept ${s.state.accept}. The agent has the blabber tool; incoming messages appear in the transcript.${account}`, "info");
    await leaveOldOwner();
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
    // The membership's own token tells the room; a resumed session that never attached may still be held there.
    const client = s.membership === null ? null : s.membership.client;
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

  const accept = async (s: Session, ctx: ExtensionCommandContext, mode: AcceptMode,
    desired: Pick<BlabberState, "wake" | "preferences"> = { wake: s.state.wake, preferences: { ...s.preferences, accept: mode } },
    reportFailure = true): Promise<void> => {
    const { room, nick, endpoint } = s.state;
    const before = s.state.accept;
    const refuse = (message: string): void => {
      if (!reportFailure) throw new Error(message);
      say(ctx, `Blabber: ${message}`, "error");
    };
    if (!s.state.enabled || room === null || nick === null || endpoint === null || (!reportFailure && mode === before)) {
      // No room to tell: the value is a preference for the next enable.
      try {
        record(s, { ...s.state, ...desired, accept: mode }, ctx.sessionManager.getEntries(), s.baseCursor);
      } catch (error) {
        refuse(`accept stays ${before}: the session journal refused the change (${reasonOf(error)}).`);
        return;
      }
      if (reportFailure) say(ctx, `Blabber: accept ${mode}: ${ACCEPT_TEXT[mode]}.`, "info");
      return;
    }
    const membership = s.membership;
    // A resumed session whose first attach is pending may change it: this attach, with the membership's token, confirms it.
    if (membership === null || s.poller === null || s.poller.connection.kind === "stopped") {
      refuse(`not connected, so the room cannot be told; run /blabber for details and /blabber enable ${room} to connect again.`);
      return;
    }
    // A pull that is under way is answered by the old policy: it is withdrawn and whatever it still returns is not delivered.
    const cursor = s.poller.cursor;
    const contact = s.poller.lastContact;
    const cursorOwner = membership.confirmed === null ? s.state.owner : membership.confirmed.owner;
    stopPolling(s);
    let refused: string | null = null;
    let confirmed: { owner: string; handle: string; key: CheckpointKey; choice: CursorChoice; base: number } | null = null;
    try {
      const result = await attachNow(s, membership.client, room, nick, s.state.about, mode, s.lifetime.signal);
      const owner = result.participant.owner;
      const key: CheckpointKey = { sessionId: s.sessionId, endpoint, owner, room };
      // The live position counts for the same account; another account answered for the same token has its own.
      const choice = decidePosition(s, key, owner === cursorOwner ? cursor : null, result, ctx.sessionManager.getEntries());
      const base = choice.discarded || owner !== cursorOwner ? choice.cursor : s.baseCursor;
      confirmed = { owner, handle: result.participant.handle, key, choice, base };
    } catch (error) {
      if (!alive(s)) return;
      refused = `could not change accept (${reasonOf(error)})`;
    }
    if (!alive(s)) return;
    if (confirmed !== null) {
      try {
        const next: BlabberState = { ...s.state, ...desired, accept: mode, owner: confirmed.owner };
        if (confirmed.choice.discarded) recordDiscard(s, confirmed.key, next, confirmed.choice.cursor, ctx.sessionManager.getEntries());
        else record(s, next, ctx.sessionManager.getEntries(), confirmed.base);
        if (membership.confirmed === null && cursorOwner !== null && cursorOwner !== confirmed.owner) accountNotice(s, room, confirmed.handle);
        membership.confirmed = { owner: confirmed.owner, handle: confirmed.handle };
        if (s.pane !== null) s.pane.changed();
        s.baseCursor = confirmed.base;
      } catch (error) {
        refused = `the session journal refused the change (${reasonOf(error)})`;
      }
    }
    if (refused !== null) {
      // The room may hold either policy now: a lost answer does not say whether the change was made. The journal's
      // value stands, and the next poller attaches with it and pulls only once the room has confirmed it.
      startPoller(s, membership, true, cursor, cursorOwner, contact);
      refuse(`${refused}. Accept stays ${before}; nothing is delivered until the room has confirmed that.`);
      return;
    }
    startPoller(s, membership, false, confirmed!.choice.cursor, confirmed!.owner, deps.scheduler.now());
    if (reportFailure) say(ctx, `Blabber: accept ${mode}: ${ACCEPT_TEXT[mode]}.`, "info");
  };

  const preferencesSnapshot = (s: Session, ctx: ExtensionCommandContext): PreferencesSnapshot => {
    const unavailable: string[] = [];
    const read = (scope: FileScope): FileOverrides => {
      try { return deps.preferences.read(scope, ctx.cwd); }
      catch {
        unavailable.push(scope === "project" ? "Project defaults" : "Global defaults");
        return {};
      }
    };
    let target: string | null = null;
    try { if (trusted(ctx)) target = deps.preferences.path("project", ctx.cwd); }
    catch { unavailable.push("project trust or project location"); }
    return {
      defaults: DEFAULT_PREFERENCES, managed: {}, global: read("global"),
      project: target === null ? {} : read("project"), session: s.preferences, projectTrusted: target !== null, unavailable,
      targets: { session: "This Pi session", project: target ?? "Save trust with /trust at the project root",
        global: deps.preferences.path("global", ctx.cwd) },
    };
  };

  const applyPreferences = (s: Session, ctx: ExtensionCommandContext, scope: ScopedSettingsScope, target: string,
    changes: readonly ScopedSettingChange<BlabberPreferencesValues>[], signal: AbortSignal): Promise<void> => enqueue(s, async () => {
    signal.throwIfAborted();
    if (!alive(s)) throw new Error("This Blabber session has ended");
    if (scope === "session") {
      if (changes.some(({ key }) => key === "autoJoin")) throw new Error("Auto-join is a Project or Global setting for new sessions");
      const { autoJoin, ...preferences } = applyScopedSettingsChanges(preferenceFields(ctx), PREFERENCE_ORDER, s.preferences, changes);
      if (autoJoin !== undefined) throw new Error("Auto-join is not a session setting");
      const changed = (key: keyof SessionPreferences): boolean => changes.some((change) => change.key === key);
      const defaults = (changed("wake") && preferences.wake === undefined) || (changed("accept") && preferences.accept === undefined)
        ? roomPreferences(ctx, preferences) : DEFAULT_PREFERENCES;
      const wake = changed("wake") ? preferences.wake ?? defaults.wake : s.state.wake;
      const acceptance = changed("accept") ? preferences.accept ?? defaults.accept : s.state.accept;
      await accept(s, ctx, acceptance, { wake, preferences }, false);
      if (!alive(s)) return;
      if (changed("wake") || changed("modelLimit")) {
        s.modelWake = null;
        s.pane?.changed();
      }
      reconcileTool(toolVisible);
      pokePoller(s);
    } else {
      if (scope === "project" && !trusted(ctx)) throw new Error("Save trust with /trust at the project root before editing Project preferences");
      if (changes.some(({ key }) => key === "modelLimit")) throw new Error("Model wake control is a session setting");
      if (deps.preferences.path(scope, ctx.cwd) !== target) throw new Error("Blabber preferences target changed; reopen settings before saving");
      deps.preferences.update(scope, ctx.cwd, target, (current) => {
        const { modelLimit, ...saved } = applyScopedSettingsChanges(preferenceFields(ctx), PREFERENCE_ORDER, current, changes);
        if (modelLimit !== undefined) throw new Error("Model wake control is a session setting");
        return saved;
      });
    }
  });

  const openPreferences = (s: Session, ctx: ExtensionCommandContext): Promise<void> =>
    showPreferences(s.settingsView, ctx, () => preferencesSnapshot(s, ctx),
      (scope, target, changes, signal) => applyPreferences(s, ctx, scope, target, changes, signal),
      () => ({ wake: effectiveWake(s), accept: s.state.accept, modelWake: s.modelWake }));

  const run = async (s: Session, ctx: ExtensionCommandContext, command: Exclude<Command, { kind: "invalid" }>): Promise<void> => {
    if (command.kind === "disable" && (s.state.enabled || s.unsavedDisable)) {
      await disable(s, ctx);
      return;
    }
    if (command.kind === "status") {
      // The token is read here only to check the endpoint before it is shown; it is compared and dropped, and no request carries it.
      const shown = shownSettings(readSettings());
      say(ctx, statusText({
        settings: shown, defaultsPath: deps.defaultsPath, state: { ...s.state, wake: effectiveWake(s) }, handle: handleOf(s.membership), connection: s.poller === null ? null : s.poller.connection,
        halted: s.halted, budget: s.budget, abortHold: s.abortHold, budgetRestoredBy: s.budgetRestoredBy, delivered: s.delivered,
        identity: identityOf(s), identityFailure: s.identityFailure, unsavedDisable: s.unsavedDisable,
      }), shown.kind === "error" ? "error" : "info");
      return;
    }
    const settings = settingsOf();
    if (settings.kind === "unconfigured") {
      say(ctx, configurationHelp(deps.defaultsPath), "info");
      return;
    }
    switch (command.kind) {
      case "disable":
        await disable(s, ctx);
        return;
      case "settings":
        throw new Error("Open Blabber settings in an interactive Pi session.");
      case "wake":
        try {
          record(s, { ...s.state, wake: command.mode, preferences: { ...s.preferences, wake: command.mode } }, ctx.sessionManager.getEntries(), s.baseCursor);
        } catch (error) {
          say(ctx, `Blabber: wake stays ${s.state.wake}: the session journal refused the change (${reasonOf(error)}).`, "error");
          return;
        }
        s.modelWake = null;
        s.pane?.changed();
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
        await enable(s, ctx, command);
        return;
    }
  };

  /** A command in line with the session's other membership changes; what it throws is said, not rethrown. */
  const execute = async (s: Session, ctx: ExtensionCommandContext, command: Exclude<Command, { kind: "invalid" }>): Promise<void> => {
    try {
      await enqueue(s, () => run(s, ctx, command));
    } catch (error) {
      say(ctx, `Blabber: ${reasonOf(error)}`, "error");
    }
  };

  /** How the session's polling is doing, in the pane's terms. An outage is one the poller reported; a refused hand-over to Pi is not. */
  const paneLink = (s: Session): PaneLink => {
    if (s.halted !== null) return { kind: "stopped", failure: s.halted };
    const poller = s.poller;
    if (poller === null) return { kind: "connecting" };
    const connection = poller.connection;
    switch (connection.kind) {
      case "stopped": return { kind: "stopped", failure: connection.failure };
      case "retrying": return s.outage ? { kind: "offline", retryAt: connection.retryAt, lastContact: poller.lastContact } : { kind: "connected" };
      case "connecting": return { kind: "connecting" };
      case "connected": return { kind: "connected" };
    }
  };

  /** What the pane shows: the session's own state from the runtime, the room from the feed's last read. */
  const paneModel = (s: Session, settings: SettingsResolution, feed: PaneFeed): PaneModel => {
    const { state } = s;
    const defaultsPath = homeRelative(deps.defaultsPath, deps.home);
    if (state.enabled && state.room !== null) {
      if (s.halted !== null && s.halted.code === HALT_UNCONFIGURED) return { kind: "unconfigured", defaultsPath };
      const handle = handleOf(s.membership);
      const running = withHost(s, false, () => !s.ctx.isIdle());
      return {
        kind: "room", room: state.room, self: handle === null ? String(state.nick) : handle, selfHandle: handle, link: paneLink(s),
        wake: effectiveWake(s), accept: state.accept, budget: s.budget, hold: s.abortHold ? s.holdCause : null, waiting: s.waiting,
        activity: reportedActivity(running, effectiveWake(s), s.budget, s.abortHold), data: feed.dataFor(paneSource(s)),
      };
    }
    if (settings.kind === "unconfigured") return { kind: "unconfigured", defaultsPath };
    if (settings.kind === "error") return { kind: "invalid-settings", code: settings.code, detail: settings.detail, defaultsPath };
    return { kind: "off" };
  };

  /** The confirmed membership the pane reads for; null while there is none (disabled, not attached yet, no settings). */
  const paneSource = (s: Session): PaneSource | null => {
    const membership = s.membership;
    if (session !== s || !s.state.enabled || membership === null || membership.confirmed === null) return null;
    return { key: membership, owner: membership.confirmed.owner, handle: membership.confirmed.handle, client: membership.client, room: membership.room };
  };

  /**
   * A key of the pane runs the command of the same name, on the command's path
   * and in line with the other changes of the membership. What it does is
   * decided when its turn comes, from the state then: a key queued behind a
   * disable or a stop does nothing, and `w` and `a` switch from the mode that
   * the commands before them left. The pane reads again afterwards.
   */
  const paneAct = (s: Session, ctx: ExtensionCommandContext, action: PaneAction): void => {
    void enqueue(s, async () => {
      if (!alive(s) || !s.state.enabled || s.state.room === null || paneLink(s).kind === "stopped") return;
      const command: Exclude<Command, { kind: "invalid" }> = action === "wake" ? { kind: "wake", mode: NEXT_WAKE[effectiveWake(s)] }
        : action === "accept" ? { kind: "accept", mode: s.state.accept === "room" ? "own" : "room" }
        : { kind: "disable" };
      await run(s, ctx, command);
    }).catch((error: unknown) => say(ctx, `Blabber: ${reasonOf(error)}`, "error")).finally(() => {
      if (s.pane !== null) s.pane.refresh();
    });
  };

  /**
   * The status pane, in place of the editor until it is closed. It reads
   * through the membership's client while the session is in a room, and
   * nothing while it is not; closing it, and the end of the runtime, abandon
   * its read and its timer.
   */
  const openPane = async (s: Session, ctx: ExtensionCommandContext): Promise<void> => {
    let settings = settingsOf();
    let showSettings = false;
    await s.paneView.open(ctx.ui, (tui, theme, keys, done) => {
      let redraw = (): void => tui.requestRender();
      const feed: PaneFeed = new PaneFeed({
        scheduler: deps.scheduler, timing: deps.timing,
        source: () => paneSource(s),
        countdown: () => s.outage && s.poller !== null && s.poller.connection.kind === "retrying",
        changed: () => redraw(),
      });
      const handle: OpenPane = {
        refresh: () => {
          // A key of the pane may have disabled the session: what it shows then depends on the settings.
          if (!s.state.enabled) settings = settingsOf();
          feed.refresh();
          redraw();
        },
        changed: () => {
          feed.update();
          redraw();
        },
      };
      const pane = new BlabberPane({
        theme, keys, model: () => paneModel(s, settings, feed), now: () => deps.scheduler.now(),
        act: (action) => {
          if (action === "settings") { showSettings = true; done(); }
          else paneAct(s, ctx, action);
        }, close: done, requestRender: () => redraw(),
      });
      s.pane = handle;
      feed.start();
      return Object.assign(pane, {
        dispose: () => {
          feed.stop();
          redraw = () => {};
          if (s.pane === handle) s.pane = null;
        },
      });
    });
    if (showSettings && alive(s)) await openPreferences(s, ctx);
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
      // The terminal interface shows the pane; every other mode keeps the plain-text report.
      if ((command.kind === "status" || command.kind === "settings") && ctx.mode === "tui") {
        try {
          if (command.kind === "settings") await openPreferences(s, ctx);
          else await openPane(s, ctx);
        } catch (error) {
          say(ctx, `Blabber: ${reasonOf(error)}`, "error");
        }
        return;
      }
      await execute(s, ctx, command);
    },
  });

  /** What the /pony overview is told: what the badge shows, or why there is none, and why polling stopped. */
  const overviewInput = (s: Session): OverviewInput => {
    const badge = badgeInput(s);
    // No badge: an enabled session has no connection settings, any other is in no room.
    if (badge === null) return s.state.enabled && s.state.room !== null ? { kind: "unconfigured" } : { kind: "off" };
    const link = paneLink(s);
    return { kind: "room", badge, stopped: link.kind === "stopped" ? failureText(link.failure) : null };
  };

  // The /pony overview, when it is loaded, lists this entry; the command is the one registered above. The summary
  // reads this runtime's state and nothing else: a session in no room stays without a request and without a timer.
  providePonyEntry<ExtensionContext>(pi.events, {
    id: "blabber", title: "Blabber", glyph: GLYPH, order: PONY_ORDER.blabber,
    actions: [{ key: PONY_ENTER, label: "status", command: COMMAND_NAME }, { key: "s", label: "settings", command: `${COMMAND_NAME} settings` }],
    summary: (ctx) => {
      const s = current(ctx);
      if (s === null) throw new Error("Blabber is not initialized for this session; /reload and try again");
      return blabberOverview(overviewInput(s));
    },
  });
}

export default function blabberExtension(pi: ExtensionAPI): void {
  const defaultsPath = join(getAgentDir(), DEFAULTS_FILENAME);
  const marker = (): string => drawMarker((exclusiveMax) => randomInt(exclusiveMax));
  registerBlabber(pi, {
    defaultsPath,
    home: homedir(),
    readDefaults: () => {
      try {
        return readFileSync(defaultsPath, "utf8");
      } catch (error) {
        if (error instanceof Error && "code" in error && error.code === "ENOENT") return null;
        throw error;
      }
    },
    env: process.env,
    preferences: filePreferences(getAgentDir()),
    readToken,
    connect: (connection, token) => new HttpBlabberClient({
      endpoint: connection.endpoint, readToken: () => token,
      fetch: (input, init) => fetch(input, init), timing: PRODUCTION_TIMING, scheduler: systemScheduler,
    }),
    timing: PRODUCTION_TIMING,
    scheduler: systemScheduler,
    nextMarker: marker,
    ownUserMessage: OWN_USER_MESSAGE_RULES[OWN_USER_MESSAGE_VARIANT],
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
