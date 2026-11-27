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
import { BlabberFailure, requireSupportedVersion, sessionKeyFor, type BlabberClient } from "./src/client.ts";
import { COMMAND_DESCRIPTION, COMMAND_NAME, completeBlabberArguments, defaultNick, parseCommand, type Command } from "./src/commands.ts";
import { drawMarker, frame } from "./src/framing.ts";
import { HttpBlabberClient } from "./src/http-client.ts";
import { sameAgent, selfIdentity, type SelfIdentity } from "./src/identity.ts";
import { decideDelivery, isDirect, reportedActivity, splitBatches, WAKE_BUDGET } from "./src/policy.ts";
import { describeFailure, Poller, type PollFailure } from "./src/poller.ts";
import { configurationHelp, DEFAULTS_FILENAME, readToken, resolveConnection, type Connection, type SettingsEnvironment, type SettingsResolution } from "./src/settings.ts";
import { deliveredCount, enableCursor, journalCursor, MESSAGE_TYPE, reconstructState, resumeCursor, STATE_TYPE, STATE_VERSION, type AcceptMode, type BatchDetails, type BlabberState, type JournalEntry } from "./src/state.ts";
import { ACCEPT_TEXT, failureText, statusText, WAKE_TEXT } from "./src/status.ts";
import { PRODUCTION_TIMING, systemScheduler, type Scheduler, type Timing } from "./src/timing.ts";
import { runTool, TOOL_DESCRIPTION, TOOL_GUIDELINES, TOOL_NAME, TOOL_PARAMETERS } from "./src/tool.ts";

const UNSUPPORTED_SDK = "UNSUPPORTED_SDK: Blabber needs the Pi of this flake, whose retained-ingress patch provides pi.enqueueMessage; this Pi cannot deliver messages between turns.";
const STALE_CONTEXT = "This extension ctx is stale";
const NOT_ENABLED = "Blabber is not enabled in this session; the user enables it with /blabber enable <room>";

type NoticeLevel = "info" | "warning" | "error";

export interface BlabberDependencies {
  /** Path of the defaults file, for messages. */
  defaultsPath: string;
  /** Content of the defaults file; null when there is none. */
  readDefaults(): string | null;
  env: SettingsEnvironment;
  connect(connection: Connection): BlabberClient;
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
  /** This session's handle in the room, as the server reported it. */
  handle: string | null;
  /** The cursor of the current room that the journal, the recorded state or `attach` established. */
  baseCursor: number;
  budget: number;
  abortHold: boolean;
  delivered: number;
  /** Why an enabled session has no poller. */
  halted: PollFailure | null;
  /** The identification the room has for this session: that of the last successful attach. */
  reportedAgent: AgentInfo | null;
  /** Why a changed identification could not be sent. */
  identityFailure: PollFailure | null;
  identityTimer: unknown;
  /** Aborted when the runtime ends: cancels requests of commands and tool calls. */
  lifetime: AbortController;
  /** Commands run one at a time. */
  queue: Promise<void>;
}

function plain(text: string): string {
  return text.replace(/[\x00-\x08\x0b-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]/g, "");
}

function acceptOf(mode: AcceptMode): Accept {
  return mode === "own" ? Accept.Own : Accept.Room;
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
    return resolveConnection(text, deps.env);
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

  /** Ends a session runtime's work without telling the server: a resumed session attaches again. */
  const release = (s: Session): void => {
    s.poller?.stop();
    s.poller = null;
    cancelIdentityTimer(s);
    s.lifetime.abort();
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
      if (error instanceof Error && error.message.includes(STALE_CONTEXT)) {
        release(s);
        return fallback;
      }
      throw error;
    }
  };

  const notify = (s: Session, message: string, level: NoticeLevel): void => {
    if (session !== s) return;
    withHost(s, undefined, () => s.ctx.ui.notify(plain(message), level));
  };

  const current = (ctx: ExtensionContext): Session | null =>
    session !== null && session.sessionId === ctx.sessionManager.getSessionId() ? session : null;

  const record = (s: Session, next: BlabberState, entries: readonly JournalEntry[]): void => {
    const delivered = next.room === null ? null : journalCursor(entries, s.sessionId, next.room);
    s.state = { ...next, cursor: next.room === null ? 0 : Math.max(s.baseCursor, delivered === null ? 0 : delivered) };
    pi.appendEntry(STATE_TYPE, s.state);
  };

  /** What this session reports about itself now. Model and thinking level are read from Pi at the time of the call. */
  const identityOf = (s: Session): SelfIdentity => {
    const { model, effort } = withHost(s, { model: null, effort: null }, () => {
      const current = s.ctx.model;
      const level = s.ctx.thinkingLevel;
      return { model: current === undefined ? null : `${current.provider}/${current.id}`, effort: level === undefined ? null : level };
    });
    return selfIdentity(s.sessionId, { username: deps.host.username(), hostname: deps.host.hostname(), model, effort });
  };

  const attachRequest = (s: Session, room: string, nick: string, about: string, accept: AcceptMode, agent: AgentInfo): AttachRequest =>
    new AttachRequest(room, sessionKeyFor(s.sessionId), agent, nick, about, acceptOf(accept), undefined);

  /** The room has an older identification than the current one: send it, unless nothing can be sent now. */
  const reportIdentity = async (s: Session): Promise<void> => {
    const { room, nick } = s.state;
    const client = s.client;
    if (session !== s || !s.state.enabled || room === null || nick === null || client === null || s.poller === null) return;
    // A stopped poller needs /blabber enable; before the first attach of a resumed session the poller's own attach carries the identity.
    if (s.poller.connection.kind === "stopped" || s.reportedAgent === null) return;
    const { agent } = identityOf(s);
    if (sameAgent(agent, s.reportedAgent)) {
      s.identityFailure = null;
      return;
    }
    try {
      const result = await client.attach(attachRequest(s, room, nick, s.state.about, s.state.accept, agent), s.lifetime.signal);
      if (session !== s) return;
      s.reportedAgent = agent;
      s.handle = result.participant.handle;
      s.identityFailure = null;
    } catch (error) {
      if (session !== s) return;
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
      s.queue = s.queue.then(() => reportIdentity(s)).catch(() => undefined);
    }, deps.timing.identityDebounceMs);
  };

  const pokePoller = (s: Session): void => {
    s.poller?.activityChanged();
  };

  const hold = (s: Session): void => {
    if (session !== s || !s.state.enabled || s.abortHold) return;
    s.abortHold = true;
    pokePoller(s);
  };

  const deliver = (s: Session, room: string, result: PullResult): void => {
    splitBatches(result.messages).forEach((batch, index) => {
      const direct = batch.filter(isDirect).length;
      const decision = decideDelivery(direct, s.state.wake, s.budget, s.abortHold);
      const omitted = index === 0 ? result.omitted : 0;
      const framed = frame({ kind: "incoming", room, self: s.handle, messages: batch, omitted }, deps.nextMarker);
      const details: BatchDetails = {
        v: STATE_VERSION, sessionId: s.sessionId, room, firstSeq: batch[0]!.seq, lastSeq: batch[batch.length - 1]!.seq,
        count: batch.length, omitted, direct, triggered: decision.triggerTurn,
      };
      try {
        pi.enqueueMessage({ customType: MESSAGE_TYPE, content: framed.text, display: true, details }, { triggerTurn: decision.triggerTurn, deliverAs: "steer" });
      } catch (error) {
        if (error instanceof Error && error.message.includes(STALE_CONTEXT)) release(s);
        throw error;
      }
      s.delivered += batch.length;
      if (!decision.triggerTurn) return;
      s.budget -= 1;
      if (s.budget === 0) {
        notify(s, `Blabber: the wake budget of ${WAKE_BUDGET} is spent. Further messages will wait for your next prompt; they are still added to the transcript.`, "warning");
      }
    });
  };

  /** `resumeNick`: the nick a resumed session attaches with before its first pull; null when the session attached just now. */
  const startPoller = (s: Session, client: BlabberClient, room: string, resumeNick: string | null, cursor: number): void => {
    let sent: AgentInfo | null = null;
    const poller = new Poller({
      client, timing: deps.timing, scheduler: deps.scheduler, room, sessionKey: sessionKeyFor(s.sessionId), cursor,
      attach: resumeNick === null ? null : () => {
        sent = identityOf(s).agent;
        return attachRequest(s, room, resumeNick, s.state.about, s.state.accept, sent);
      },
      activity: () => withHost(s, Activity.Unknown, () => reportedActivity(!s.ctx.isIdle(), s.state.wake, s.budget, s.abortHold)),
      deliver: (result) => deliver(s, room, result),
      attached: (result) => {
        s.handle = result.participant.handle;
        s.reportedAgent = sent;
        // The model may have changed while the attach was under way.
        if (sent !== null && !sameAgent(sent, identityOf(s).agent)) scheduleIdentity(s);
      },
      reporter: {
        failing: (kind, failure) => notify(s, kind === "outage"
          ? `Blabber: room ${room} is unreachable (${failureText(failure)}). Retrying; messages sent meanwhile arrive once it is back.`
          : `Blabber: messages of room ${room} could not be handed to Pi (${failureText(failure)}). Retrying.`, "warning"),
        recovered: (kind) => {
          notify(s, kind === "outage" ? `Blabber: room ${room} is reachable again.` : `Blabber: delivery of room ${room} resumed.`, "info");
          if (kind === "outage" && s.identityFailure !== null) scheduleIdentity(s);
        },
        stopped: (failure) => notify(s, `Blabber: polling of room ${room} stopped (${failureText(failure)}). Run /blabber enable ${room} again once this is resolved.`, "error"),
      },
    });
    s.poller = poller;
    poller.start();
  };

  const resume = (s: Session, room: string, nick: string, entries: readonly JournalEntry[]): void => {
    const halt = (failure: PollFailure, message: string): void => {
      s.halted = failure;
      reconcileTool(false);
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
        : { code: "unconfigured", detail: "no connection settings", retryAfterMs: null };
      halt(failure, `Blabber: this session is enabled for room ${room}, but the connection settings are unusable (${failureText(failure)}). Nothing is polled; run /blabber for details.`);
      return;
    }
    const client = deps.connect(settings.connection);
    s.client = client;
    s.baseCursor = resumeCursor(entries, s.sessionId, room);
    reconcileTool(true);
    startPoller(s, client, room, nick, s.baseCursor);
  };

  pi.on("session_start", (_event, ctx) => {
    if (session !== null) release(session);
    const sessionId = ctx.sessionManager.getSessionId();
    const entries: readonly JournalEntry[] = ctx.sessionManager.getEntries();
    const state = reconstructState(entries, sessionId);
    const s: Session = {
      ctx, sessionId, state, client: null, poller: null, handle: null, baseCursor: 0, budget: WAKE_BUDGET, abortHold: false,
      delivered: deliveredCount(entries, sessionId), halted: null, reportedAgent: null, identityFailure: null, identityTimer: null,
      lifetime: new AbortController(), queue: Promise.resolve(),
    };
    session = s;
    if (state.enabled && state.room !== null && state.nick !== null) resume(s, state.room, state.nick, entries);
    else reconcileTool(false);
  });

  pi.on("session_tree", (_event, ctx) => {
    const s = current(ctx);
    reconcileTool(s !== null && s.state.enabled && s.client !== null);
  });

  pi.on("session_shutdown", () => {
    if (session !== null) release(session);
  });

  pi.on("agent_start", (_event, ctx) => {
    const s = current(ctx);
    if (s === null || !s.state.enabled) return;
    // As ponygirls-bg-tasks: an abort skips agent_before_settle and may hit a tool rather than a model response.
    const signal = ctx.signal;
    if (signal !== undefined) {
      if (signal.aborted) hold(s);
      else signal.addEventListener("abort", () => hold(s), { once: true });
    }
    pokePoller(s);
  });

  pi.on("agent_end", (_event, ctx) => {
    const s = current(ctx);
    if (s !== null && s.state.enabled) pokePoller(s);
  });

  pi.on("agent_settled", (event, ctx) => {
    const s = current(ctx);
    if (s === null || !s.state.enabled) return;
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

  pi.on("input", (event, ctx) => {
    const s = current(ctx);
    if (s === null || !s.state.enabled || event.source === "extension") return;
    s.budget = WAKE_BUDGET;
    s.abortHold = false;
    pokePoller(s);
  });

  pi.on("context", (event, ctx) => {
    // Pi forwards the original messages when a context handler throws, so every path here returns.
    const s = current(ctx);
    if (s !== null && s.state.enabled) return;
    const kept = event.messages.filter((message) => message.role !== "custom" || message.customType !== MESSAGE_TYPE);
    return kept.length === event.messages.length ? undefined : { messages: kept };
  });

  const tool = defineTool({
    name: TOOL_NAME,
    label: "Blabber",
    description: TOOL_DESCRIPTION,
    promptGuidelines: [...TOOL_GUIDELINES],
    annotations: { readOnlyHint: false, destructiveHint: false, openWorldHint: true },
    parameters: TOOL_PARAMETERS,
    async execute(toolCallId, params, signal, _onUpdate, ctx) {
      const s = current(ctx);
      if (s === null || !s.state.enabled || s.client === null || s.state.room === null) throw new Error(NOT_ENABLED);
      const combined = signal === undefined ? s.lifetime.signal : AbortSignal.any([signal, s.lifetime.signal]);
      try {
        const outcome = await runTool({ client: s.client, room: s.state.room, sessionKey: sessionKeyFor(s.sessionId), self: s.handle, nextMarker: deps.nextMarker },
          toolCallId, params, combined);
        return { content: [{ type: "text", text: outcome.text }], details: outcome.details };
      } catch (error) {
        if (error instanceof BlabberFailure) throw new Error(plain(`${error.code}: ${error.detail}`));
        throw error;
      }
    },
  });

  pi.registerTool({ ...tool, exposure: "hidden" });

  const say = (ctx: ExtensionCommandContext, message: string, level: NoticeLevel): void => ctx.ui.notify(plain(message), level);
  const alive = (s: Session): boolean => session === s && !s.lifetime.signal.aborted;

  const enable = async (s: Session, ctx: ExtensionCommandContext, command: Extract<Command, { kind: "enable" }>, connection: Connection): Promise<void> => {
    if (typeof pi.enqueueMessage !== "function") {
      say(ctx, UNSUPPORTED_SDK, "error");
      return;
    }
    const previous = s.state;
    const sameRoom = previous.room === command.room;
    const nick = command.nick !== null ? command.nick : sameRoom && previous.nick !== null ? previous.nick : defaultNick(ctx.cwd, s.sessionId);
    const about = command.about !== null ? command.about : sameRoom ? previous.about : "";
    const sessionKey = sessionKeyFor(s.sessionId);
    const signal = s.lifetime.signal;
    const client = deps.connect(connection);
    const { agent } = identityOf(s);
    try {
      await requireSupportedVersion(client, signal);
    } catch (error) {
      if (alive(s)) say(ctx, `Blabber: cannot enable (${failureText(describeFailure(error))}). Nothing changed.`, "error");
      return;
    }
    if (!alive(s)) return;
    // Leaving another room comes first; a change within the same room keeps polling until the attach succeeded.
    let leftPrevious = false;
    if (previous.enabled && previous.room !== null && !sameRoom) {
      leftPrevious = true;
      s.poller?.stop();
      s.poller = null;
      if (s.client !== null) {
        try {
          await s.client.detach(new DetachRequest(previous.room, sessionKey, undefined), signal);
        } catch (error) {
          if (!alive(s)) return;
          say(ctx, `Blabber: could not detach from room ${previous.room} (${failureText(describeFailure(error))}); it shows this session until its presence expires.`, "warning");
        }
        if (!alive(s)) return;
      }
    }
    let result: AttachResult;
    try {
      result = await client.attach(attachRequest(s, command.room, nick, about, previous.accept, agent), signal);
    } catch (error) {
      if (!alive(s)) return;
      const reason = failureText(describeFailure(error));
      if (leftPrevious) {
        s.client = null;
        s.handle = null;
        s.reportedAgent = null;
        cancelIdentityTimer(s);
        record(s, { ...previous, enabled: false }, ctx.sessionManager.getEntries());
        reconcileTool(false);
        say(ctx, `Blabber: could not join room ${command.room} as ${nick} (${reason}). This session left room ${String(previous.room)} and is now disabled.`, "error");
      } else {
        say(ctx, `Blabber: could not join room ${command.room} as ${nick} (${reason}). Nothing changed.`, "error");
      }
      return;
    }
    if (!alive(s)) return;
    const entries = ctx.sessionManager.getEntries();
    // What the running poller of the same room already handed to Pi is not pulled again.
    const handedOver = s.poller === null ? 0 : s.poller.cursor;
    s.poller?.stop();
    s.poller = null;
    s.client = client;
    s.handle = result.participant.handle;
    s.reportedAgent = agent;
    s.identityFailure = null;
    s.baseCursor = enableCursor(entries, s.sessionId, command.room, result.cursor);
    s.budget = WAKE_BUDGET;
    s.abortHold = false;
    s.halted = null;
    record(s, { ...previous, enabled: true, room: command.room, nick, about }, entries);
    reconcileTool(true);
    startPoller(s, client, command.room, null, Math.max(s.baseCursor, handedOver));
    const others = result.roster.filter((participant) => participant.handle !== result.participant.handle && participant.presence !== Presence.Left).length;
    say(ctx, `Blabber: joined room ${command.room} as ${result.participant.handle}; ${others === 0 ? "nobody else is here yet" : `${others} other ${others === 1 ? "participant" : "participants"}`}. `
      + `Wake ${s.state.wake}, accept ${s.state.accept}. The agent has the blabber tool; incoming messages appear in the transcript.`, "info");
  };

  const disable = async (s: Session, ctx: ExtensionCommandContext): Promise<void> => {
    const { room } = s.state;
    if (!s.state.enabled || room === null) {
      say(ctx, "Blabber is not enabled in this session.", "info");
      return;
    }
    const client = s.client;
    s.poller?.stop();
    s.poller = null;
    cancelIdentityTimer(s);
    s.client = null;
    s.handle = null;
    s.halted = null;
    s.reportedAgent = null;
    s.identityFailure = null;
    record(s, { ...s.state, enabled: false }, ctx.sessionManager.getEntries());
    reconcileTool(false);
    if (client === null) {
      say(ctx, `Blabber: disabled. Room ${room} was not told, because the connection settings are unusable; it shows this session until its presence expires.`, "warning");
      return;
    }
    try {
      await client.detach(new DetachRequest(room, sessionKeyFor(s.sessionId), undefined), s.lifetime.signal);
    } catch (error) {
      if (alive(s)) say(ctx, `Blabber: disabled. Detaching from room ${room} failed (${failureText(describeFailure(error))}); it shows this session until its presence expires.`, "warning");
      return;
    }
    if (alive(s)) say(ctx, `Blabber: disabled; left room ${room}.`, "info");
  };

  const accept = async (s: Session, ctx: ExtensionCommandContext, mode: AcceptMode): Promise<void> => {
    const { room, nick } = s.state;
    if (s.state.enabled && room !== null && nick !== null) {
      if (s.client === null) {
        say(ctx, "Blabber: not connected, so the room cannot be told; run /blabber for details.", "error");
        return;
      }
      try {
        const { agent } = identityOf(s);
        const result = await s.client.attach(attachRequest(s, room, nick, s.state.about, mode, agent), s.lifetime.signal);
        if (!alive(s)) return;
        s.handle = result.participant.handle;
        s.reportedAgent = agent;
        s.identityFailure = null;
      } catch (error) {
        if (alive(s)) say(ctx, `Blabber: could not change accept (${failureText(describeFailure(error))}). Nothing changed.`, "error");
        return;
      }
    }
    record(s, { ...s.state, accept: mode }, ctx.sessionManager.getEntries());
    say(ctx, `Blabber: accept ${mode}: ${ACCEPT_TEXT[mode]}.`, "info");
  };

  const run = async (s: Session, ctx: ExtensionCommandContext, command: Exclude<Command, { kind: "invalid" }>): Promise<void> => {
    if (command.kind === "disable" && s.state.enabled) {
      await disable(s, ctx);
      return;
    }
    const settings = resolve();
    if (command.kind === "status") {
      say(ctx, statusText({
        settings, defaultsPath: deps.defaultsPath, state: s.state, handle: s.handle, connection: s.poller === null ? null : s.poller.connection,
        halted: s.halted, budget: s.budget, abortHold: s.abortHold, delivered: s.delivered,
        identity: identityOf(s), identityFailure: s.identityFailure,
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
        record(s, { ...s.state, wake: command.mode }, ctx.sessionManager.getEntries());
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
      const task = s.queue.then(() => run(s, ctx, command));
      s.queue = task.catch(() => undefined);
      try {
        await task;
      } catch (error) {
        say(ctx, `Blabber: ${error instanceof Error ? error.message : String(error)}`, "error");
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
    connect: (connection) => new HttpBlabberClient({
      endpoint: connection.endpoint, readToken: () => readToken(connection.credential),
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
