import { randomUUID } from "node:crypto";
import { statSync } from "node:fs";
import { join } from "node:path";
import { Type } from "typebox";
import { sessionIds } from "../model-ids.ts";
import { defineTool, getAgentDir, getMarkdownTheme, CONFIG_DIR_NAME, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { FileTogglePreferenceStore, FileProjectTogglePreferenceStore, SharedScopedToggleConfiguration, ScopedSettingsController, journalOf, scopedBooleanField, parseScopedToggleCommand, parseToggleCommand, sessionEnabledData, type ScopedToggleSnapshot, type ToggleDefaults, type TogglePreferenceStore } from "@ponygirls/pi-settings";
import { Box, Container, Markdown, Text } from "@earendil-works/pi-tui";
import { BORDER_ORDER, borderBadge, borderBadgeCompact, completeArgument, CustomViewToggle, cutText, formatCount, PONY_ENTER, PONY_ORDER, providePonyEntry, ScopedSettingsView, type BorderBadge, type Fact, type PonySummary, type UiState } from "@ponygirls/pi-ui";
import { projectDisplayName, resolveProject } from "./src/project.ts";
import { inboxOpener, storageKey } from "./src/backend.ts";
import { INBOX_LIMITS, InboxStoreError, awaitsMarker, blockerOf, isDecision, isWaiting, parseItemId, questionId, type Answer, type AskInput, type DiscussionUpdate, type InboxItem, type InboxStore, type MarkedAction, type Question, type QuestionRevision, type Resolution } from "./src/store.ts";
import { assistantTextBefore, locateQuestion, questionPrefix, type BranchEntry } from "./src/anchor.ts";
import { InboxPane, type RetainedDrafts } from "./src/pane.ts";
import { contextLine, summarizeContext } from "./src/context.ts";
import { completeInboxArguments } from "./src/complete.ts";
import { currentSessionFirst } from "./src/order.ts";
import { ANSWER_NOTICE_TYPE, ANSWER_OUTCOME_TYPE, DeliveryLedger, deliveryVersionOf, fullToolVersion, indexMessage, indexReceipt, INDEX_TYPE, isIndexType, isNoticeType, itemVersion, LEGACY_INDEX_TYPE, LEGACY_NOTICE_TYPE, NOTICE_LIMIT, NOTICE_TYPE, noticeVersion, OUTCOME_TYPE, outcomeRecord, receipt, TOOL_NAME, versionKey, type ItemVersion, type NoticeOutcome } from "./src/delivery.ts";
import { ACTIVITY_PAGE_SIZE, created, notice, summary, superseded, title, UNVERIFIED } from "./src/texts.ts";

const POLL_MS = 1000;
const STATUS_KEY = "inbox";
const BADGE_GLYPH = "📥";
const PAGE_SIZE = 10;
const MAX_PAGE_SIZE = 50;
const PANE_CHROME_ROWS = 4;
const INBOX_SHORTCUT = { key: "ctrl+alt+d", label: "⌃⌥D" } as const;
// Stored names from when the extension was called decisions: sessions and files that carry them keep their settings.
export const SESSION_SETTING_TYPE = "ponygirls.decisions.setting";
export const PREFERENCE_FILENAME = "decisions.json";
const DATABASE_PATH = ["decisions", "questions.sqlite"] as const;

type SettingsMode = { kind: "ready"; enabled: boolean; defaultEnabled: boolean; override: boolean | null; snapshot: ScopedToggleSnapshot } | { kind: "fault"; message: string };

function plain(text: string): string {
  return text.replace(/[\x00-\x08\x0b-\x1f\x7f-\x9f]/g, "");
}

interface MessageMetadata {
  project?: unknown;
  recipientSessionId?: unknown;
  id?: unknown;
  revision?: unknown;
  hasActivity?: unknown;
  version?: unknown;
  kind?: unknown;
  records?: unknown;
  counted?: unknown;
}

function messageMetadata(value: unknown): MessageMetadata | null {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value as MessageMetadata : null;
}

/** `q12`, `oa3` and `a7` as typed by a person or a model, in the store's spelling. */
function itemIdOf(text: string): string {
  const match = /^(q|oa|a)([1-9]\d*)$/i.exec(text);
  if (match === null) throw new Error("Expected an item ID such as Q1 (a question), OA1 (an operator action) or A1 (an answer)");
  return `${match[1]!.toUpperCase()}${match[2]}`;
}

/** A note as typed: surrounding whitespace is dropped and nothing left means no note. */
function noteOf(text: string | undefined): string | null {
  return text === undefined || text.trim() === "" ? null : text.trim();
}

export interface InboxDependencies {
  sessionReference(native: string): string;
  databasePath: string;
  preferences: TogglePreferenceStore;
  openStore(path: string): InboxStore;
  projectFor(cwd: string): string;
  deliveryProject(project: string, store: InboxStore | null): string;
  watch(refresh: () => void): () => void;
  /** Whether a marker is there as a file, as this process sees the path. */
  fileExists(path: string): boolean;
  /** Where a sandboxed session leaves scripts for the user to run; null when the session has no such directory. */
  exchangeDirectory: string | null;
}

/**
 * The script of the exchange directory that a request names, when it names one as the environment skill writes it.
 * The rule is this expression and nothing more: `<directory>/<name>.sh` with a name of letters, digits and `._@+-`,
 * where the directory is not preceded by a letter, a digit or one of `_./~-` (the tail of a longer path) and `.sh`
 * is not followed by a letter, a digit or one of `_@+-`, nor by a dot and one of those (`<name>.sh.bak`). What it
 * does not match (a name with a space, a subdirectory) is taken as every request was before markers; what it
 * matches by accident (the same path at the end of a URL) costs the caller a refusal that says what to pass.
 */
function exchangeScript(exchangeDirectory: string, texts: readonly string[]): string | null {
  const directory = exchangeDirectory.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const script = new RegExp(`(?<![\\w./~-])${directory}/[A-Za-z0-9._@+-]+?\\.sh(?![A-Za-z0-9_@+-]|\\.[A-Za-z0-9_@+-])`);
  for (const text of texts) {
    const found = script.exec(text);
    if (found !== null) return found[0];
  }
  return null;
}

interface BadgeRegistration {
  here: number;
  other: number;
  active: boolean;
  requestRender: (() => void) | null;
}

/** The project's items as last read, reused until the store reports a change. */
interface NoticeCandidate {
  item: InboxItem;
  version: ItemVersion;
}

interface Snapshot {
  generation: string;
  /** Store order: oldest first. */
  items: readonly InboxItem[];
  /** Inbox order: this session's items first. */
  ordered: readonly InboxItem[];
  /** Waiting items (open, or answers asked or unread) of this session and of the project's other sessions. */
  here: number;
  other: number;
  /** This session's updated questions and actions, and answers with follow-ups. */
  updated: readonly NoticeCandidate[];
  /** This session's operator actions that wait for their marker. */
  watched: readonly MarkedAction[];
}

interface Binding {
  identity: symbol;
  ctx: ExtensionContext;
  project: string;
  sessionId: string;
  store: InboxStore | null;
  snapshot: Snapshot | null;
  ledger: DeliveryLedger;
  /** Revisions whose notice this binding enqueued; the journal shows them only once pi has delivered them. */
  admitted: Set<string>;
  /** What this binding decided to send in a notice's place, by the notice's version: the journal holds the same unless a record could not be appended. */
  decided: Map<string, NoticeOutcome>;
  /** Whether the user was told that such a record could not be appended. */
  outcomeFault: boolean;
  stop: () => void;
  /** The open pane's poll, or null while no pane is open. */
  tick: (() => void) | null;
  pane: CustomViewToggle;
  retainedDrafts: RetainedDrafts;
  badge: BadgeRegistration | null;
  failure: string | null;
}

interface ProjectQuestions {
  readonly project: string;
  readonly storageKey: string;
  generation(): string;
  list(): Question[];
  get(id: string): Question;
  ask(input: AskInput): Question;
  askIfUnchanged(input: AskInput, guard: QuestionRevision): Question;
  resolve(id: string, revision: number, resolution: Extract<Resolution, { status: "answered" | "dismissed" }>): Question;
}

interface QuestionsRequest {
  cwd: string;
  sessionId: string;
  accept(api: { projectFor(directory: string): string; questions(): ProjectQuestions }): void;
}

function questionOf(item: InboxItem): Question {
  if (item.kind !== "question") throw new InboxStoreError("schema", "Expected a stored question");
  return item;
}

/** The tool's actions, and for each the arguments it takes. Every other argument of a call is refused. */
const TOOL_ARGUMENTS = {
  ask: ["question", "context", "options", "recommended", "recommendation"],
  request: ["request", "instructions", "context", "marker"],
  list: ["status", "offset", "limit"],
  get: ["id", "offset"],
  "follow-up": ["id", "revision", "comment"],
  comment: ["id", "revision", "comment"],
  block: ["id", "revision", "comment"],
  answer: ["id", "revision", "answer"],
  respond: ["id", "question", "answer"],
  done: ["id", "revision", "note"],
  dismiss: ["id", "revision", "note"],
} as const satisfies Record<string, readonly string[]>;
type ToolAction = keyof typeof TOOL_ARGUMENTS;
const TOOL_ACTIONS = Object.keys(TOOL_ARGUMENTS) as ToolAction[];
const isToolAction = (action: string): action is ToolAction => Object.hasOwn(TOOL_ARGUMENTS, action);
const TOOL_ARGUMENT_NAMES = [...new Set(Object.values(TOOL_ARGUMENTS).flat())];

/**
 * An argument that the action does not take would be dropped without a trace (an answer on a request, options on
 * a report): the call is refused instead, and names the actions the argument belongs to. An argument given as
 * null is one left out.
 */
function refuseForeignArguments(action: ToolAction, params: Readonly<Record<string, unknown>>): void {
  const own: readonly string[] = TOOL_ARGUMENTS[action];
  const given = TOOL_ARGUMENT_NAMES.filter((name) => params[name] != null && !own.includes(name));
  if (given.length === 0) return;
  const owners = [...new Set(given.flatMap((name) => TOOL_ACTIONS.filter((candidate) => (TOOL_ARGUMENTS[candidate] as readonly string[]).includes(name))))];
  const named = owners.length === 1 ? owners[0]! : `${owners.slice(0, -1).join(", ")} or ${owners.at(-1)!}`;
  throw new Error(`${given.join(", ")} ${given.length === 1 ? "belongs" : "belong"} to ${named}, not to ${action}`);
}

/** Where the automation setting comes from, as the `/inbox status` reply and the /pony overview say it. */
function settingsSource(settings: SettingsMode): string {
  return settings.kind === "fault" ? `settings error: ${settings.message}` : settings.snapshot.sources.enabled === 'project' ? 'project override' : settings.override === null
    ? "inherited global default" : `session override; global default ${settings.defaultEnabled ? "ON" : "OFF"}`;
}

/** Whether automation is on, and where that comes from. A fault of the settings switches it off. */
export interface InboxAutomation {
  state: "on" | "off" | "fault";
  source: string;
}

/** What the /pony overview is told of the stored items. */
export type InboxItemsState =
  /** Pending items of this session with the oldest of them, and pending items of the project's other sessions. */
  | { kind: "read"; here: number; first: InboxItem | null; other: number }
  /** The store, or the automation that reads it, fails. */
  | { kind: "failed"; message: string }
  /** Automation is off and this session has not opened the store. */
  | { kind: "unread" };

/** Characters of an item's or a failure's text that one fact of the /pony overview shows; the rest is cut. */
const OVERVIEW_TEXT_LIMIT = 80;

/** The row and the widget of the /pony overview: what waits, classified as the border badge is, then the automation. */
export function inboxOverview(automation: InboxAutomation, items: InboxItemsState): PonySummary {
  const pending = items.kind === "read" ? items.here + items.other : 0;
  const stored = items.kind === "failed" ? "unavailable" : items.kind === "unread" ? "not read" : pending === 0 ? "nothing pending" : `${formatCount(pending)} pending`;
  // Automation that is not on is said second, where the row otherwise says whose items wait.
  const origin = automation.state === "off" ? ["automation off"] : automation.state === "fault" ? ["settings error"]
    : items.kind !== "read" || pending === 0 ? [] : [items.here > 0 ? `${formatCount(items.here)} from this session` : "other sessions"];
  const state: UiState = items.kind === "failed" ? "error"
    : automation.state === "fault" || (items.kind === "read" && items.here > 0) ? "attention" : "settled";
  const facts: Fact[] = [];
  if (items.kind === "failed") facts.push({ label: "Error", value: [{ text: cutText(items.message, OVERVIEW_TEXT_LIMIT), state: "error" }] });
  if (items.kind === "unread") facts.push({ label: "Items", value: [{ text: "not read while automation is off" }, { text: "/inbox opens the inbox" }] });
  if (items.kind === "read" && items.first !== null) {
    facts.push({ label: "Here", value: [{ text: `${items.first.id} ${cutText(title(items.first), OVERVIEW_TEXT_LIMIT)}` }, ...(items.here > 1 ? [{ text: `+${formatCount(items.here - 1)} more` }] : [])] });
  }
  if (items.kind === "read" && items.other > 0) facts.push({ label: "Elsewhere", value: [{ text: `${formatCount(items.other)} from other sessions` }] });
  facts.push({ label: "Automation", value: [
    { text: automation.state === "on" ? "on" : "off", state: automation.state === "on" ? "ok" : automation.state === "off" ? "settled" : "attention" },
    { text: cutText(automation.source, OVERVIEW_TEXT_LIMIT) },
  ] });
  return { state: { text: [stored, ...origin].join(" · "), state }, facts: [facts] };
}

export function registerInbox(pi: ExtensionAPI, deps: InboxDependencies): void {
  const configuration = new SharedScopedToggleConfiguration(pi, { defaultEnabled: true, filename: PREFERENCE_FILENAME, projectDirectory: CONFIG_DIR_NAME,
    customType: SESSION_SETTING_TYPE, global: deps.preferences, projectStore: path => new FileProjectTogglePreferenceStore(path) });
  let settingsView = new ScopedSettingsView();
  let binding: Binding | null = null;
  // A consumer can request questions before our session_start, even on a reload with the same session ID.
  let nextBinding = Symbol();
  let settings: SettingsMode = { kind: "fault", message: "settings not loaded" };
  let visible = false;
  let settingsWarning: string | null = null;

  const revokeBadge = (b: Binding): void => {
    if (b.badge !== null) b.badge.active = false;
    b.badge = null;
  };

  const refreshSettings = (ctx: ExtensionContext, reconcileTools: boolean): boolean => {
    try {
      const snapshot = configuration.read(ctx);
      settings = { kind: "ready", enabled: snapshot.values.enabled, defaultEnabled: snapshot.global.enabled === undefined ? true : snapshot.global.enabled,
        override: snapshot.session.enabled === undefined ? null : snapshot.session.enabled, snapshot };
      if (settingsWarning !== null) ctx.ui.notify("Inbox settings are available again.", "info");
      settingsWarning = null;
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      settings = { kind: "fault", message };
      if (settingsWarning !== message) ctx.ui.notify(`Inbox settings unavailable: ${plain(message)}. Automation disabled; stored items have not been cleared. Check ${deps.preferences.path} and session setting records.`, "error");
      settingsWarning = message;
    }
    const enabled = settings.kind === "ready" && settings.enabled;
    const changed = visible !== enabled;
    if (changed) {
      pi.registerTool({ ...tool, exposure: enabled ? "direct" : "hidden" });
      visible = enabled;
    }
    if (changed || reconcileTools) {
      const active = pi.getActiveTools().filter((name) => name !== TOOL_NAME);
      pi.setActiveTools(enabled ? [...active, TOOL_NAME] : active);
    }
    // setWidget repaints the whole interface: the badge is withdrawn when it is shown, not on every poll.
    if (!enabled && binding !== null && binding.badge !== null) {
      revokeBadge(binding);
      ctx.ui.setWidget(STATUS_KEY, undefined);
    }
    return enabled;
  };

  const storeFor = (b: Binding): InboxStore => {
    if (b.store === null) {
      const store = deps.openStore(deps.databasePath);
      try {
        const scope = deps.deliveryProject(b.project, store);
        if (scope !== b.ledger.project) {
          const ledger = new DeliveryLedger(scope, b.sessionId);
          ledger.read(journalOf(b.ctx.sessionManager));
          b.ledger = ledger;
        }
        b.store = store;
        b.snapshot = null;
      } catch (error) { store.close(); throw error; }
    }
    return b.store;
  };

  /** Polls, key presses and frames all come here; the items are read again only after a stored change. */
  const snapshot = (b: Binding): Snapshot => {
    const store = storeFor(b);
    // Read before the list: a commit between the two leaves a stale generation, which only costs another read.
    const generation = store.generation();
    if (b.snapshot === null || b.snapshot.generation !== generation) {
      const items = store.list(b.project);
      const updated: NoticeCandidate[] = [];
      for (const item of items) {
        if (item.kind === "question") { Object.freeze(item.options); Object.freeze(item.recommended); }
        Object.freeze(item);
        if (item.sessionId === b.sessionId) {
          const version = deliveryVersionOf(item);
          if (version !== null && version.revision > 1) updated.push({ item, version });
        }
      }
      const pending = items.filter(isWaiting);
      const here = pending.filter((item) => item.sessionId === b.sessionId).length;
      b.snapshot = {
        generation, here, other: pending.length - here,
        items: Object.freeze(items),
        ordered: Object.freeze(items.toSorted(currentSessionFirst(b.sessionId))),
        updated: Object.freeze(updated),
        watched: Object.freeze(items.filter((item): item is MarkedAction => item.sessionId === b.sessionId && awaitsMarker(item))),
      };
    }
    return b.snapshot;
  };

  const listForSession = (b: Binding): readonly InboxItem[] => snapshot(b).ordered;

  /**
   * Closes this session's operator actions whose marker has appeared; the session then gets the notice of each as of
   * any resolution. An idle poll costs one file status call per action that waits for its marker. Every action is
   * tried; the first fault of a closing is returned, for the caller to report once the rest of its poll is done.
   */
  const closeOnMarkers = (b: Binding): { error: unknown } | null => {
    let fault: { error: unknown } | null = null;
    for (const item of snapshot(b).watched) {
      if (!deps.fileExists(item.marker)) continue;
      try { storeFor(b).closeOnMarker(b.project, item.id); } catch (error) {
        // A conflict: the user blocked or resolved it between the list and the write, and their word stands.
        if (!(error instanceof InboxStoreError && error.code === "conflict") && fault === null) fault = { error };
      }
    }
    return fault;
  };

  const dispose = (b: Binding): void => {
    revokeBadge(b);
    b.pane.dispose();
    b.retainedDrafts.clear();
    b.stop();
    if (b.store !== null) { b.store.close(); b.store = null; }
  };

  const report = (b: Binding, error: unknown): void => {
    if (error instanceof Error && error.message.includes("This extension ctx is stale")) {
      // SDK dispose invalidates contexts without emitting session_shutdown.
      dispose(b);
      if (binding === b) binding = null;
      return;
    }
    if (binding !== b) return;
    const message = error instanceof Error ? error.message : String(error);
    if (b.failure !== message) b.ctx.ui.notify(`Inbox unavailable: ${plain(message)}. Stored items have not been cleared.`, "error");
    b.failure = message;
  };

  const refreshState = (b: Binding, notifyUpdates: boolean): void => {
    if (binding !== b) return;
    try {
      if (!refreshSettings(b.ctx, false)) { b.tick?.(); return; }
      // A closing that fails must not keep what the store still gives from being shown and delivered.
      const closingFault = closeOnMarkers(b);
      const hasUI = b.ctx.hasUI;
      const { here, other, updated } = snapshot(b);
      if (hasUI) {
        if (here + other === 0) {
          if (b.badge !== null) {
            revokeBadge(b);
            b.ctx.ui.setWidget(STATUS_KEY, undefined);
          }
        } else if (b.badge !== null) {
          if (b.badge.here !== here || b.badge.other !== other) {
            b.badge.here = here;
            b.badge.other = other;
            if (b.badge.requestRender !== null) b.badge.requestRender();
          }
        } else {
          const badge: BadgeRegistration = { here, other, active: true, requestRender: null };
          const look = (): BorderBadge => {
            const waiting = String(badge.here + badge.other);
            return {
              glyph: BADGE_GLYPH, state: badge.here > 0 ? "attention" : "settled",
              label: waiting, compact: waiting,
              wideLabel: `${badge.here}+${badge.other}`, wideShortcut: INBOX_SHORTCUT.label,
            };
          };
          b.ctx.ui.setWidget(STATUS_KEY, (tui, theme) => {
            badge.requestRender = () => tui.requestRender();
            return {
              render: (width) => [borderBadge(theme, look(), width)],
              renderCompact: (width) => borderBadgeCompact(theme, look(), width),
              invalidate() {},
              dispose() {
                badge.active = false;
                if (b.badge === badge) b.badge = null;
              },
              handleMouse(event) {
                if (!badge.active || binding !== b || b.badge !== badge || event.type !== "click" || event.button !== "left") return;
                void openPane(b, null, "toggle").catch((error: unknown) => report(b, error));
                return { handled: true };
              },
            };
          }, { placement: "borderBottomLeft", order: BORDER_ORDER.inbox });
          b.badge = badge;
        }
      }
      const delivered = b.ledger.read(journalOf(b.ctx.sessionManager)).full;
      let admitted = 0;
      for (const { item, version } of notifyUpdates ? updated : []) {
        if (admitted >= NOTICE_LIMIT) break;
        const key = versionKey(version);
        if (delivered.has(key) || b.admitted.has(key)) continue;
        pi.enqueueMessage({
          customType: item.kind === "answer" ? ANSWER_NOTICE_TYPE : NOTICE_TYPE, content: notice(item, b.sessionId), display: true,
          details: { ...receipt(b.ledger.project, b.sessionId, "full", [version]), ...version },
        }, { triggerTurn: true, deliverAs: "steer" });
        b.admitted.add(key);
        admitted++;
      }
      b.tick?.();
      if (closingFault !== null) throw closingFault.error;
      if (b.failure !== null) b.ctx.ui.notify("Inbox storage is available again.", "info");
      b.failure = null;
    } catch (error) {
      report(b, error);
    }
  };

  const refresh = (b: Binding): void => refreshState(b, true);

  const current = (ctx: ExtensionContext): Binding | null =>
    binding !== null && binding.sessionId === ctx.sessionManager.getSessionId() && binding.ctx.cwd === ctx.cwd ? binding : null;

  const active = (ctx: ExtensionContext): Binding => {
    const b = current(ctx);
    if (b === null) throw new Error("The inbox is not initialized for this session; /reload and check storage errors");
    return b;
  };

  pi.events.on("ponygirls-inbox:questions:v1", value => {
    const request = value as Partial<QuestionsRequest> | null;
    if (!request || typeof request.accept !== "function" || typeof request.cwd !== "string" || typeof request.sessionId !== "string") return;
    const { cwd, sessionId } = request;
    const identity = binding === null ? nextBinding : binding.identity;
    const bound = (): Binding => {
      if (binding === null || binding.identity !== identity || binding.sessionId !== sessionId || binding.ctx.cwd !== cwd || current(binding.ctx) !== binding) {
        throw new Error("Inbox is not active for this session; /reload");
      }
      return binding;
    };
    let questions: ProjectQuestions | undefined;
    request.accept({
      projectFor(directory) {
        if (identity !== nextBinding) bound();
        return deps.projectFor(directory);
      },
      questions() {
        const { project } = bound();
        const store = () => storeFor(bound());
        return questions ??= {
          project, storageKey: storageKey(store(), deps.databasePath),
          generation: () => store().generation(),
          list: () => store().list(project).filter(item => item.kind === "question"),
          get: id => questionOf(store().get(project, questionId(id))),
          ask(input) {
            const b = bound();
            const saved = storeFor(b).ask(project, input);
            refreshState(b, false);
            return saved;
          },
          askIfUnchanged(input, guard) {
            const b = bound();
            const saved = storeFor(b).askIfUnchanged(project, input, guard);
            refreshState(b, false);
            return saved;
          },
          resolve(id, revision, resolution) {
            if (!resolution || typeof resolution !== "object") {
              throw new InboxStoreError("validation", "A resolution is required");
            }
            const { status } = resolution;
            if (status !== "answered" && status !== "dismissed") {
              throw new InboxStoreError("validation", "A question can only be answered or dismissed here");
            }
            const update: Resolution = status === "answered" ? { status, answer: resolution.answer } : { status, note: resolution.note };
            const b = bound();
            const saved = questionOf(storeFor(b).resolve(project, questionId(id), revision, update));
            refreshState(b, false);
            return saved;
          },
        };
      },
    });
  });

  const openPane = async (b: Binding, id: string | null, action: "open" | "toggle"): Promise<void> => {
    if (b.pane.isDisposed) return;
    if (b.ctx.mode !== "tui") throw new Error("The inbox pane requires terminal UI; use /inbox answer, done, dismiss, reopen, follow-up, block, or unblock");
    await b.pane[action](b.ctx.ui, (tui, theme, _keys, done) => {
      const pane = new InboxPane(theme, {
        tui,
        retainedDrafts: b.retainedDrafts,
        load: () => listForSession(b),
        resolve: (item, resolution) => {
          storeFor(b).resolve(b.project, item.id, item.revision, resolution);
          refresh(b);
        },
        discuss: (item, update) => {
          storeFor(b).discuss(b.project, item.id, item.revision, update);
          refresh(b);
        },
        reveal: (item) => {
          if (item.entryId === null) {
            return item.answer === null
              ? `${item.id}: its place in the chat is recorded when the model answers; the question is shown here.`
              : `${item.id}: the question was not found in the chat of the session that asked it; its text is shown here.`;
          }
          const outcome = b.ctx.ui.revealEntry(item.entryId);
          if (outcome === "revealed") { done(); return null; }
          return outcome === "unsupported"
            ? `${item.id}: this terminal mode cannot scroll to a message (fullscreen mode can); the question and what came before it are shown here.`
            : `${item.id}: the question is not in the rendered chat (another session, or compacted away); its text is shown here.`;
        },
        close: () => done(),
        requestRender: () => tui.requestRender(),
      }, projectDisplayName(b.project), id, () => Math.max(1, tui.terminal.rows - PANE_CHROME_ROWS), b.sessionId);
      // The pane asks for a frame itself, when what it shows changed: not on every poll.
      b.tick = () => pane.tick();
      return Object.assign(pane, { dispose: () => { pane.retainDraft(); b.tick = null; } });
    });
  };

  pi.on("session_start", (_event, ctx) => {
    const identity = nextBinding;
    nextBinding = Symbol();
    settingsView.dispose(); settingsView = new ScopedSettingsView();
    if (binding !== null) { dispose(binding); binding = null; }
    ctx.ui.setWidget(STATUS_KEY, undefined);
    refreshSettings(ctx, true);
    try {
      const project = deps.projectFor(ctx.cwd);
      const sessionId = ctx.sessionManager.getSessionId();
      const ledger = new DeliveryLedger(deps.deliveryProject(project, null), sessionId);
      // An invalid receipt in the journal fails the start, before anything is published.
      ledger.read(journalOf(ctx.sessionManager));
      const b: Binding = { identity, ctx, project, sessionId, store: null, snapshot: null, ledger, admitted: new Set(), decided: new Map(), outcomeFault: false,
        stop: () => {}, tick: null, pane: new CustomViewToggle("fullscreen"), retainedDrafts: new Map(), badge: null, failure: null };
      binding = b;
      refresh(b);
      b.stop = deps.watch(() => refresh(b));
    } catch (error) {
      if (binding !== null) { dispose(binding); binding = null; }
      throw error;
    }
  });

  pi.on("session_tree", (_event, ctx) => {
    settingsView.dispose(); settingsView = new ScopedSettingsView();
    refreshSettings(ctx, true);
    const b = current(ctx);
    if (b !== null) refresh(b);
  });

  pi.on("session_shutdown", (_event, ctx) => {
    nextBinding = Symbol();
    settingsView.dispose();
    ctx.ui.setWidget(STATUS_KEY, undefined);
    const b = binding;
    binding = null;
    if (b === null) return;
    dispose(b);
  });

  // In `context_with_system`, not `context`: a `context` handler that returns another message object makes Pi put the
  // whole prompt and every tool declaration into one leading system message, for every request while a notice is in
  // the context. A tool loaded later or a changed prompt section then changes the beginning of the request, and the
  // provider's prompt cache is lost from there.
  pi.on("context_with_system", (event, ctx) => {
    // Pi forwards the original messages when the handler throws, so an unbound session fails closed here.
    const enabled = refreshSettings(ctx, false);
    const b = current(ctx);
    const messages = enabled ? event.messages : event.messages.filter((message) =>
      message.role !== "custom" || (!isNoticeType(message.customType) && !isIndexType(message.customType)));
    const lastNotice = new Map<string, number>();
    const readVersions = new Set<string>();
    // Of several notices of one item version only the first counts: it is the one an earlier request may have
    // carried. The others are left out of every request, so they change nothing that was sent.
    const firstOfVersion = new Set<string>();
    const repeated = new Set<number>();
    for (const [index, message] of messages.entries()) {
      if (message.role === "custom" && isNoticeType(message.customType)) {
        const data = messageMetadata(message.details);
        const version = noticeVersion(message.details);
        if (b !== null && data !== null && data.project === b.ledger.project && version !== null) {
          const key = versionKey(version);
          if (firstOfVersion.has(key)) repeated.add(index);
          else { firstOfVersion.add(key); lastNotice.set(version.id, index); }
        }
      }
      if (b !== null && message.role === "toolResult") {
        const read = fullToolVersion(message, b.ledger.project);
        if (read !== null) readVersions.add(versionKey(read));
      }
    }
    // A notice is checked once, by the first request of the session that carries it: what that request sent in its
    // place every later request sends too, whatever the item has become. A change of an earlier message costs the
    // provider's prompt cache from that message on; what changes later reaches the model as a new message. A journal
    // that cannot be read verifies nothing.
    let recorded: ReadonlyMap<string, NoticeOutcome> | null = null;
    if (b !== null) {
      try { recorded = b.ledger.read(journalOf(ctx.sessionManager)).outcomes; } catch { recorded = null; }
    }
    const decide = (bound: Binding, message: { content: unknown }, noticed: NonNullable<ReturnType<typeof noticeVersion>>, index: number): NoticeOutcome => {
      if (lastNotice.get(noticed.id) !== index) return { kind: "earlier" };
      let item: InboxItem;
      try { item = storeFor(bound).get(bound.project, noticed.id); } catch { return { kind: "unverified", content: UNVERIFIED }; }
      const version = deliveryVersionOf(item);
      if (version === null) return { kind: "unverified", content: UNVERIFIED };
      if (readVersions.has(versionKey(version))) return { kind: "read" };
      if (noticed.revision !== version.revision || noticed.hasActivity !== version.hasActivity) return { kind: "superseded", content: superseded(item, noticed.revision) };
      // The update as this session reads it: in a fork the origin differs from what the notice was written with.
      const text = notice(item, bound.sessionId);
      return text === message.content ? { kind: "current" } : { kind: "current", content: text };
    };
    return { messages: messages.flatMap((message, index) => {
      if (message.role === "custom" && isIndexType(message.customType)) {
        const data = messageMetadata(message.details);
        if (b === null || data === null || data.version !== 1 || data.project !== b.ledger.project || data.recipientSessionId !== b.sessionId ||
            (data.kind !== "snapshot" && data.kind !== "changes") || !Array.isArray(data.records) || data.records.some(record => itemVersion(record) === null) ||
            (data.counted !== undefined && (!Array.isArray(data.counted) || data.counted.some(record => itemVersion(record) === null)))) return [];
      }
      if (message.role !== "custom" || !isNoticeType(message.customType)) return [message];
      const data = messageMetadata(message.details);
      const version = noticeVersion(message.details);
      // Nothing is decided for a notice that cannot be verified at all: it is the same warning in every request.
      if (b === null || recorded === null || data === null || data.project !== b.ledger.project || version === null) return [{ ...message, content: UNVERIFIED }];
      if (repeated.has(index)) return [];
      const key = versionKey(version);
      let outcome = recorded.get(key) ?? b.decided.get(key);
      if (outcome === undefined) {
        outcome = decide(b, message, version, index);
        b.decided.set(key, outcome);
        try {
          pi.appendEntry(message.customType === ANSWER_NOTICE_TYPE ? ANSWER_OUTCOME_TYPE : OUTCOME_TYPE, outcomeRecord(b.ledger.project, b.sessionId, version, outcome));
        } catch (error) {
          // The outcome holds while this binding lives; a reload checks the notice again.
          if (!b.outcomeFault) ctx.ui.notify(`Inbox: what a notice said to the model could not be recorded (${plain(error instanceof Error ? error.message : String(error))}); it is checked again after a reload.`, "warning");
          b.outcomeFault = true;
        }
      }
      if (outcome.kind === "read" || outcome.kind === "earlier") return [];
      return [outcome.content === undefined ? message : { ...message, content: outcome.content }];
    }) };
  });

  pi.on("before_agent_start", (_event, ctx) => {
    if (!refreshSettings(ctx, false)) return;
    const b = active(ctx);
    const { items } = snapshot(b);
    if (items.length === 0) return;
    const update = indexMessage(items.filter(isDecision), b.sessionId, b.ledger.read(journalOf(ctx.sessionManager)));
    if (update === null) return;
    return { message: {
      customType: INDEX_TYPE, display: true, content: update.content,
      details: indexReceipt(b.ledger.project, b.sessionId, update),
    } };
  });

  const full = (b: Binding, item: InboxItem, activityOffset: number, sessionId: string) => {
    const end = Math.max(0, item.activity.length - activityOffset);
    const start = Math.max(0, end - ACTIVITY_PAGE_SIZE);
    const shown = { ...item, isCurrentSession: item.sessionId === b.sessionId, blocker: blockerOf(item), activity: item.activity.slice(start, end),
      activityOffset, nextActivityOffset: start === 0 ? null : item.activity.length - start };
    const version = activityOffset === 0 ? deliveryVersionOf(item) : null;
    const delivery = version === null ? undefined : receipt(b.ledger.project, b.sessionId, "full", [version]);
    // The originating tool call is an internal deduplication key, not an inbox address.
    const { toolCallId, ...visible } = shown;
    const text = JSON.stringify({ ...visible, sessionId }, null, 2);
    return { content: [{ type: "text" as const, text }], details: { ...shown, delivery } };
  };

  const tool = defineTool({
    name: TOOL_NAME, label: "Inbox",
    description: "The user's persistent, asynchronous inbox for this project: ask a question the user has to decide (ask), request an action only the user can take (request), answer a question the user asked (respond), read items and their outcomes, or record the user's explicit chat response. The user reads the items in an inbox, apart from this conversation, so write every text in the third person: \"the assistant\" and \"the user\", never I, we or you. ask and request return immediately with the item's id (Q1, Q2, etc. for questions; OA1, OA2, etc. for operator actions; A1, A2, etc. for answers); they never wait for user input. list returns summaries; get retrieves the item with its answer or outcome, current blocker, and recent activity. Writes to an existing item take its id and current revision: on a conflict reread and reconcile, never blindly retry. Never invent a user response; a pending or blocked item, a follow-up, and a dismissal are not approval or a report of completion.",
    promptGuidelines: [
      `Prefer ${TOOL_NAME} to a blocking ask-user dialog. When the user has to decide something, ask a focused question with context and options, the most advisable option first, and name the options you recommend. When the user has to do something themselves (a merge, a login, a command outside the assistant's reach, a message to another team), request it as an operator action with exact instructions and what waits on it. Then continue only independent work. Read items with list/get; do not repeatedly poll or assume a response.`,
      `When the user responds in chat instead of the inbox, record their explicit response yourself: ${TOOL_NAME} answer for a question, done for an operator action they say they performed, dismiss when they explicitly dismiss the item or make it obsolete, follow-up to record discussion on any item without changing its status, and block only when they explicitly mark an open item blocked and give a reason. Read the item and current revision with get first; preserve the user's meaning and scope. Clarify ambiguous replies; never supply your own answer or report, infer approval from silence, dismiss an unresolved item for convenience, or overwrite a newer response without reconciling it with the user. Dismissal is not approval.`,
      `When the user asks a genuine question (wants information, an explanation or an opinion, not work done), answer it with ${TOOL_NAME} respond: question is the user's question as they asked it, answer the complete answer in Markdown. The user reads it in the inbox, possibly much later, and the chat shows the call with the answer: do not repeat the answer in your reply, name its entry. A user message beginning "${questionPrefix("A<n>")}" came from /question: answer it with respond and id A<n>, without question. Instructions and requests for work get no entry; in a message that mixes both, answer the question with respond and carry out the rest.`,
    ],
    annotations: { readOnlyHint: false, destructiveHint: true, openWorldHint: false },
    // The store checks lengths, option numbers and the revision's range itself: the declaration keeps the budgets a
    // model composes against and leaves the rest to it.
    parameters: Type.Object({
      action: Type.String({ enum: TOOL_ACTIONS }),
      question: Type.Optional(Type.String({ maxLength: INBOX_LIMITS.userQuestion, description: "ask: the question text only, with no question IDs, status, or session-origin labels (the inbox adds them); respond without id: the user's question as they asked it" })),
      request: Type.Optional(Type.String({ maxLength: INBOX_LIMITS.request, description: "request: what the user is asked to do, in one sentence, with no IDs or status" })),
      instructions: Type.Optional(Type.String({ maxLength: INBOX_LIMITS.instructions, description: "request: exact steps or commands for the user; Markdown" })),
      marker: Type.Optional(Type.String({ maxLength: INBOX_LIMITS.marker, description: "request: absolute path of a file that the action creates when it ends (the .done file of an exchange script); when it appears, the inbox closes the item and resumes this session, so no other watcher is needed" })),
      context: Type.Optional(Type.String({ maxLength: INBOX_LIMITS.context, description: "ask: background, constraints and tradeoffs; request: why it is needed and what waits on it; Markdown" })),
      options: Type.Optional(Type.Array(Type.String({ maxLength: INBOX_LIMITS.option }), { maxItems: INBOX_LIMITS.options, description: "ask: possible answers, the most advisable first" })),
      recommended: Type.Optional(Type.Array(Type.Integer(), { description: "ask: numbers of the options you recommend, counted from 1" })),
      recommendation: Type.Optional(Type.String({ maxLength: INBOX_LIMITS.recommendation, description: "ask: why those options, or the answer you recommend when it is not among them" })),
      id: Type.Optional(Type.String({ description: "the item's id (Q, OA or A and its number), for get or a write to an existing item; respond: the A id of a /question entry" })),
      revision: Type.Optional(Type.Integer({ description: "write to an existing item: the current revision from list or get; a stale one fails" })),
      answer: Type.Optional(Type.String({ maxLength: INBOX_LIMITS.response, description: "answer: the user's explicit chat answer, with its meaning and scope preserved; respond: your complete answer to the user's question, in Markdown" })),
      note: Type.Optional(Type.String({ maxLength: INBOX_LIMITS.note, description: "done, or dismiss of an operator action: what the user said about the outcome beyond done or no" })),
      comment: Type.Optional(Type.String({ minLength: 1, maxLength: INBOX_LIMITS.comment, description: "follow-up (alias: comment): the user's explicit discussion text on any item; block: the reason for blocking an open item. Neither resolves it." })),
      status: Type.Optional(Type.String({ enum: ["pending", "blocked", "answered", "done", "dismissed", "asked", "unread", "viewed", "all"], description: "list: pending includes blocked (the default); blocked, answered, done, dismissed, the answer states asked, unread and viewed, and all are also available" })),
      offset: Type.Optional(Type.Integer({ minimum: 0, maximum: Number.MAX_SAFE_INTEGER, description: "list: offset in items; get: offset from the latest activity (pass nextActivityOffset to read older activity)" })),
      limit: Type.Optional(Type.Integer({ minimum: 1, maximum: MAX_PAGE_SIZE, description: `list: page size (default ${PAGE_SIZE})` })),
    }),
    async execute(toolCallId, params, signal, _onUpdate, ctx) {
      if (signal?.aborted) throw new Error("Inbox operation cancelled");
      if (!refreshSettings(ctx, false)) throw new Error("The inbox is disabled; the user can enable it with /inbox on or inspect /inbox status");
      const b = active(ctx);
      if (!isToolAction(params.action)) throw new Error(`Unknown action ${JSON.stringify(params.action)}; one of ${TOOL_ACTIONS.join(", ")}`);
      // The first thing wrong with a call is said in the terms of what it tries to do: a call of the other kind,
      // or of an item of the other kind, is told which action is meant.
      if (params.action === "ask" && params.question == null) throw new Error("question is required for ask; an action for the user is requested with request");
      if (params.action === "request" && params.request == null) throw new Error("request is required for request; a question is asked with ask");
      refuseForeignArguments(params.action, params);
      if (params.action === "respond") {
        if (params.answer === undefined) throw new Error("answer is required for respond");
        const branch = ctx.sessionManager.getBranch() as readonly BranchEntry[];
        let saved: Answer;
        if (params.id !== undefined) {
          const id = itemIdOf(params.id);
          if (parseItemId(id).kind !== "answer") throw new Error(`${id} is not an answer entry: respond takes the A id that /question gave`);
          if (params.question !== undefined) throw new Error(`${id} holds the user's question already; respond with id takes no question`);
          saved = storeFor(b).respond(b.project, { id, answer: params.answer, entryId: locateQuestion(branch, { id }).entryId, sessionId: b.sessionId, toolCallId });
        } else {
          if (params.question === undefined) throw new Error("question is required for respond without id: the user's question as they asked it");
          const asked = locateQuestion(branch, { question: params.question });
          // Where the question was not found, nothing known came just before it.
          saved = storeFor(b).respond(b.project, { id: null, question: params.question, answer: params.answer, context: asked.entryId === null ? "" : assistantTextBefore(branch, asked.index),
            entryId: asked.entryId, sessionId: b.sessionId, toolCallId });
        }
        refreshState(b, false);
        // Only the terminal interface shows the call with its answer; elsewhere the reply has to carry it.
        return { content: [{ type: "text", text: created(saved, ctx.mode === "tui") }], details: saved };
      }
      if (params.action === "ask") {
        if (params.question === undefined) throw new Error("question is required for ask; an action for the user is requested with request");
        const question = storeFor(b).ask(b.project, {
          question: params.question, context: params.context ?? "", options: params.options ?? [], recommended: params.recommended ?? [],
          recommendation: params.recommendation ?? "", sessionId: b.sessionId, toolCallId,
        });
        refreshState(b, false);
        return { content: [{ type: "text", text: created(question, ctx.mode === "tui") }], details: question };
      }
      if (params.action === "request") {
        if (params.request === undefined) throw new Error("request is required for request; a question is asked with ask");
        const instructions = params.instructions ?? "", context = params.context ?? "", marker = params.marker ?? null;
        // A call that is replayed gets the item it created; what follows is said of a new request only.
        const replayed = snapshot(b).items.some((item) => item.kind === "action" && item.sessionId === b.sessionId && item.toolCallId === toolCallId);
        if (!replayed && marker !== null && deps.fileExists(marker)) {
          throw new Error(`${marker} exists already. A marker is a file that the action creates when it ends: use a fresh name for the script and its files`);
        }
        if (!replayed && marker === null && deps.exchangeDirectory !== null) {
          const script = exchangeScript(deps.exchangeDirectory, [params.request, instructions, context]);
          if (script !== null) {
            throw new Error(`This request names the exchange script ${script} and gives no marker. Pass marker with the file the script creates when it ends (${script.slice(0, -".sh".length)}.done by the environment skill): the inbox then closes the item and resumes this session when the script has ended, and no other watcher is needed`);
          }
        }
        const operatorAction = storeFor(b).request(b.project, { request: params.request, instructions, context, marker, sessionId: b.sessionId, toolCallId });
        refreshState(b, false);
        return { content: [{ type: "text", text: created(operatorAction, ctx.mode === "tui") }], details: operatorAction };
      }
      if (params.action === "get") {
        if (params.id === undefined) throw new Error("id is required for get");
        const item = storeFor(b).get(b.project, itemIdOf(params.id));
        return full(b, item, params.offset ?? 0, deps.sessionReference(item.sessionId));
      }
      if (params.action === "answer" || params.action === "done" || params.action === "dismiss" || params.action === "follow-up" || params.action === "comment" || params.action === "block") {
        if (params.id === undefined) throw new Error(`id is required for ${params.action}`);
        if (params.revision === undefined) throw new Error(`revision is required for ${params.action}; read the current item with get first`);
        const id = itemIdOf(params.id);
        // Origin is immutable. A failure to name it must not turn a committed update into an apparent failure.
        const origin = deps.sessionReference(storeFor(b).get(b.project, id).sessionId);
        if (params.action === "follow-up" || params.action === "comment" || params.action === "block") {
          if (params.comment === undefined) throw new Error(`comment is required for ${params.action}`);
          const saved = storeFor(b).discuss(b.project, id, params.revision, { kind: params.action === "block" ? "block" : "comment", comment: params.comment });
          refreshState(b, false);
          return full(b, saved, 0, origin);
        }
        const { kind } = parseItemId(id);
        if (kind === "answer") throw new Error(`${id} is an answer: the user marks it viewed; it takes no ${params.action}`);
        let resolution: Resolution;
        if (params.action === "answer") {
          if (kind !== "question") throw new Error(`${id} is an operator action: record the user's report with done, or dismiss`);
          if (params.answer === undefined) throw new Error("answer is required for answer");
          resolution = { status: "answered", answer: params.answer };
        } else {
          if (params.action === "done" && kind !== "action") throw new Error(`${id} is a question: record the user's answer with answer, or dismiss`);
          if (kind === "question" && params.note !== undefined) throw new Error("a dismissed question records no text; note is for operator actions");
          resolution = { status: params.action === "done" ? "done" : "dismissed", note: noteOf(params.note) };
        }
        const saved = storeFor(b).resolve(b.project, id, params.revision, resolution);
        refreshState(b, false);
        return full(b, saved, 0, origin);
      }
      const status = params.status ?? "pending";
      const offset = params.offset ?? 0;
      const limit = params.limit ?? PAGE_SIZE;
      const all = listForSession(b).filter((item) => status === "all" || (status === "pending" ? isWaiting(item) : item.status === status));
      const items = all.slice(offset, offset + limit).map((item) => ({
        id: item.id, kind: item.kind, ...(item.kind === "action" ? { request: item.request } : { question: item.question }),
        status: item.status, revision: item.revision, sessionId: item.sessionId, isCurrentSession: item.sessionId === b.sessionId,
      }));
      const result = { project: b.project, total: all.length, items, nextOffset: offset + items.length < all.length ? offset + items.length : null };
      const visible = items.map(item => ({ ...item, sessionId: deps.sessionReference(item.sessionId) }));
      return { content: [{ type: "text", text: JSON.stringify({ ...result, items: visible }, null, 2) }], details: result };
    },
    renderCall(args, theme) {
      const head = theme.fg("toolTitle", theme.bold(`${TOOL_NAME} `)) + plain(String(args.action ?? ""));
      if (args.action !== "respond" || typeof args.answer !== "string") return new Text(head, 0, 0);
      // The answer is written once, in this call: the chat shows it here, the inbox keeps it.
      const shown = new Container();
      shown.addChild(new Text(head + (typeof args.id === "string" ? ` ${plain(args.id)}` : ""), 0, 0));
      if (typeof args.question === "string") shown.addChild(new Text(theme.fg("muted", `Question: ${plain(args.question)}`), 0, 0));
      shown.addChild(new Markdown(plain(args.answer), 0, 0, getMarkdownTheme()));
      return shown;
    },
    renderResult(result, _options, theme) {
      // The answer itself is shown with the call; the model's instructions after it are not for the user.
      const saved = result.details as { kind?: unknown; id?: unknown; status?: unknown } | undefined;
      if (saved !== undefined && saved.kind === "answer" && typeof saved.id === "string" && typeof saved.status === "string") {
        return new Text(theme.fg("muted", `${plain(saved.id)} is in the inbox (${plain(saved.status)})`), 0, 0);
      }
      return new Text(plain(result.content.filter((part) => part.type === "text").map((part) => part.text).join("\n")), 0, 0);
    },
  });

  pi.registerTool({ ...tool, exposure: "hidden" });

  for (const type of [NOTICE_TYPE, LEGACY_NOTICE_TYPE, ANSWER_NOTICE_TYPE]) pi.registerMessageRenderer(type, (message) => new Text(plain(String(message.content)), 0, 0));
  for (const type of [INDEX_TYPE, LEGACY_INDEX_TYPE]) {
    pi.registerMessageRenderer(type, (message, options, theme) => {
      if (options.expanded || typeof message.content !== "string") return undefined;
      const data = messageMetadata(message.details);
      const line = data !== null && data.version === 1 && Array.isArray(data.records)
        ? { lead: `inbox · ${data.kind === "snapshot" ? "index" : "changes"}`, detail: ` · ${data.records.length} entries ▸ ctrl+o` }
        : contextLine(summarizeContext(message.content));
      const box = new Box(options.outputPad, 0, (text) => theme.bg("customMessageBg", text));
      box.addChild(new Text(theme.fg("warning", line.lead) + theme.fg("muted", plain(line.detail)), 0, 0));
      return box;
    });
  }
  pi.registerCommand("inbox", {
    description: "Inbox: questions, operator actions and answers; settings",
    getArgumentCompletions: (prefix) => {
      const toggles = completeArgument(prefix, (previous) => {
        const choice = (token: string, description: string, continues: boolean) => ({ token, label: token, description, continues });
        const switches = [choice("on", "Enable inbox automation", false), choice("off", "Disable inbox automation", false)];
        if (previous.length === 0) return [...switches, choice('settings', 'Open scoped settings', false), choice('project', 'Change project override', true), choice('session', 'Change session override', true), choice('global', 'Change global override', true), choice("inherit", "Use inherited enablement", false), choice("default", "Change global defaults", true), choice("status", "Show automation status", false)];
        if (previous.length === 1 && ['project', 'session', 'global'].includes(previous[0]!.toLowerCase())) return [...switches, choice('inherit', 'Remove this scope override', false)];
        return previous.length === 1 && previous[0]!.toLowerCase() === "default" ? switches : null;
      }) ?? [];
      try {
        const listed = binding === null ? [] : listForSession(binding);
        const items = [...toggles, ...(completeInboxArguments(prefix, listed, plain) ?? [])];
        return items.length === 0 ? null : items;
      } catch (error) {
        if (binding !== null) report(binding, error);
        const items = [...toggles, ...(completeInboxArguments(prefix, [], plain) ?? [])];
        return items.length === 0 ? null : items;
      }
    },
    handler: async (args, ctx) => {
      try {
        const text = args.trim();
        if (text.toLowerCase() === 'settings') {
          await settingsView.show(ctx, () => new ScopedSettingsController<ToggleDefaults>({
            fields: { enabled: scopedBooleanField('Automatic inbox assistance', 'Automatic context, notifications and model tool availability. The manual inbox and stored items remain available while off.') }, order: ['enabled'], inactive: () => '',
            adapter: { read: () => configuration.read(ctx), apply: (scope, changes, signal) => {
              for (const change of changes) configuration.apply(ctx, scope, change.op === 'inherit' ? null : change.value, signal);
            }, applied: () => { refreshSettings(ctx, true); const b = current(ctx); if (b !== null) refresh(b); } },
          }), { title: 'Inbox settings' });
          return;
        }
        const control = text === "" ? null : parseToggleCommand(text);
        const scoped = parseScopedToggleCommand(text);
        if (control !== null || scoped !== null) {
          if (control === null && scoped !== null) configuration.apply(ctx, scoped.scope, scoped.enabled, ctx.signal === undefined ? new AbortController().signal : ctx.signal);
          if (control !== null && control.kind === "session") pi.appendEntry(SESSION_SETTING_TYPE, sessionEnabledData(ctx.sessionManager.getSessionId(), control.enabled));
          if (control !== null && control.kind === "default") deps.preferences.write({ enabled: control.enabled });
          const enabled = refreshSettings(ctx, control === null || control.kind !== "status");
          if (binding !== null) refresh(binding);
          ctx.ui.notify(`Inbox: ${settings.kind === "fault" ? "ERROR" : enabled ? "ON" : "OFF"} (${settingsSource(settings)})\nGlobal defaults: ${deps.preferences.path}\nManual inbox remains available; stored items are preserved.`, "info");
          return;
        }
        const b = active(ctx);
        const mutation = /^(answer|done|dismiss|reopen|follow-up|comment|block|unblock|viewed|unread)\s+((?:q|oa|a)[1-9]\d*)(?:\s+([\s\S]+))?$/i.exec(text);
        if (mutation) {
          const action = mutation[1]!.toLowerCase();
          const item = storeFor(b).get(b.project, itemIdOf(mutation[2]!));
          const words = mutation[3];
          if (action === "block" || action === "follow-up" || action === "comment" || action === "unblock") {
            if (action === "unblock" && words !== undefined) throw new Error("unblock takes only an item ID");
            const update: DiscussionUpdate = action === "unblock" ? { kind: action } : { kind: action === "block" ? "block" : "comment", comment: words ?? "" };
            const saved = storeFor(b).discuss(b.project, item.id, item.revision, update);
            ctx.ui.notify(update.kind === "comment" ? `${saved.id} follow-up saved (${saved.status})` : `${saved.id} ${saved.status}`, "info");
            refresh(b);
            return;
          }
          if (item.kind === "answer" || action === "viewed" || action === "unread") {
            if (item.kind !== "answer") throw new Error(`${item.id} is not an answer; viewed and unread are for answers`);
            if (action !== "viewed" && action !== "unread") throw new Error(`${item.id} is an answer; use viewed ${item.id} or unread ${item.id}`);
            if (words !== undefined) throw new Error(`${action} takes only an answer ID`);
            const saved = storeFor(b).resolve(b.project, item.id, item.revision, { status: action });
            ctx.ui.notify(`${saved.id} ${saved.status}`, "info");
            refresh(b);
            return;
          }
          let resolution: Resolution;
          if (action === "answer") {
            if (item.kind !== "question") throw new Error(`${item.id} is an operator action; use done ${item.id} [note] or dismiss ${item.id} [note]`);
            resolution = { status: "answered", answer: words ?? "" };
          } else if (action === "done") {
            if (item.kind !== "action") throw new Error(`${item.id} is a question; use answer ${item.id} <text> or dismiss ${item.id}`);
            resolution = { status: "done", note: noteOf(words) };
          } else if (action === "dismiss") {
            if (item.kind === "question" && words !== undefined) throw new Error("dismiss takes only the ID of a question; a note is for operator actions");
            resolution = { status: "dismissed", note: noteOf(words) };
          } else {
            if (words !== undefined) throw new Error("reopen takes only an item ID");
            resolution = { status: "pending" };
          }
          const saved = storeFor(b).resolve(b.project, item.id, item.revision, resolution);
          ctx.ui.notify(`${saved.id} ${saved.status}`, "info");
          refresh(b);
          return;
        }
        if (text !== "" && !/^(?:q|oa|a)[1-9]\d*$/i.test(text)) throw new Error("Usage: /inbox [Qn|OAn|An] | answer Qn <text> | viewed An | unread An | done OAn [note] | dismiss Qn|OAn [note] | reopen Qn|OAn | follow-up Qn|OAn|An <text> | block Qn|OAn <reason> | unblock Qn|OAn | on|off|inherit|default on|default off|status");
        const id = text === "" ? null : itemIdOf(text);
        if (id !== null) storeFor(b).get(b.project, id);
        if (ctx.mode === "tui") await openPane(b, id, "open");
        else ctx.ui.notify(plain(id === null ? listForSession(b).map((item) => summary(item, b.sessionId)).join("\n") || "No items in this project" : JSON.stringify(storeFor(b).get(b.project, id), null, 2)), "info");
      } catch (error) {
        ctx.ui.notify(`Inbox: ${plain(error instanceof Error ? error.message : String(error))}`, "error");
      }
    },
  });
  pi.registerCommand("question", {
    description: "Ask the model a question; the answer arrives in the inbox",
    handler: async (args, ctx) => {
      try {
        const question = args.trim();
        if (question === "") throw new Error("Usage: /question <text>");
        if (!refreshSettings(ctx, false)) throw new Error("the inbox is disabled, so the model cannot answer into it; /inbox on enables it");
        const b = active(ctx);
        const branch = ctx.sessionManager.getBranch() as readonly BranchEntry[];
        const asked = storeFor(b).pose(b.project, { question, context: assistantTextBefore(branch, branch.length), sessionId: b.sessionId, toolCallId: `question:${randomUUID()}` });
        refresh(b);
        // A busy agent takes it after its current tool calls, as a steering message.
        pi.sendUserMessage(`${questionPrefix(asked.id)} ${question}`, ctx.isIdle() ? undefined : { deliverAs: "steer" });
        ctx.ui.notify(`${asked.id}: the answer will arrive in the inbox.`, "info");
      } catch (error) {
        ctx.ui.notify(`Question: ${plain(error instanceof Error ? error.message : String(error))}`, "error");
      }
    },
  });
  pi.registerShortcut(INBOX_SHORTCUT.key, { description: "Open the inbox", handler: async (ctx) => { await openPane(active(ctx), null, "open"); } });

  /**
   * What the /pony overview is told of the stored items. While automation is off the session may have no store open,
   * and the overview opens none: reading for it creates no database and migrates none.
   */
  const overviewItems = (b: Binding, automated: boolean): InboxItemsState => {
    // The automation's poll records a failure and clears it again; without automation nothing does.
    if (automated && b.failure !== null) return { kind: "failed", message: b.failure };
    if (!automated && b.store === null) return { kind: "unread" };
    try {
      const { here, other, ordered } = snapshot(b);
      // This session's items lead the inbox order, oldest first.
      const first = here === 0 ? undefined : ordered.find((item) => isWaiting(item) && item.sessionId === b.sessionId);
      return { kind: "read", here, first: first === undefined ? null : first, other };
    } catch (error) {
      return { kind: "failed", message: error instanceof Error ? error.message : String(error) };
    }
  };

  // The /pony overview, when it is loaded, lists this entry; the commands are the ones registered above.
  providePonyEntry<ExtensionContext>(pi.events, {
    id: "inbox", title: "Inbox", glyph: BADGE_GLYPH, order: PONY_ORDER.inbox,
    actions: [{ key: PONY_ENTER, label: "inbox", command: "inbox" }, { key: "s", label: "settings", command: "inbox settings" }],
    summary: (ctx) => {
      const b = active(ctx);
      const automation: InboxAutomation = { state: settings.kind === "fault" ? "fault" : settings.enabled ? "on" : "off", source: settingsSource(settings) };
      return inboxOverview(automation, overviewItems(b, automation.state === "on"));
    },
  });
}

export default function inboxExtension(pi: ExtensionAPI): void {
  const postgresConfig = process.env.PI_INBOX_POSTGRES_CONFIG;
  registerInbox(pi, {
    sessionReference: sessionIds(getAgentDir()).short,
    databasePath: join(getAgentDir(), ...DATABASE_PATH),
    preferences: new FileTogglePreferenceStore(join(getAgentDir(), PREFERENCE_FILENAME), true),
    openStore: inboxOpener(postgresConfig), projectFor: resolveProject,
    // A project path cannot contain NUL. Keep the legacy SQLite form, but
    // never claim a local receipt before a PostgreSQL connection is bound.
    deliveryProject: (project, store) => postgresConfig === undefined ? project :
      store === null ? "" : `${store.storeIdentity()}\0${project}`,
    // Any failure to look (no entry, no permission on the way) is a marker that is not there; a directory is not one.
    fileExists: (path) => { try { return statSync(path).isFile(); } catch { return false; } },
    exchangeDirectory: process.env.SMIND_EXCHANGE_DIR === undefined || process.env.SMIND_EXCHANGE_DIR === "" ? null : process.env.SMIND_EXCHANGE_DIR,
    watch: (refresh) => {
      const timer = setInterval(refresh, POLL_MS);
      timer.unref();
      return () => clearInterval(timer);
    },
  });
}
