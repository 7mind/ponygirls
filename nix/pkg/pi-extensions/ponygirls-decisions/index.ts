import { join } from "node:path";
import { Type } from "typebox";
import { defineTool, getAgentDir, CONFIG_DIR_NAME, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { FileTogglePreferenceStore, FileProjectTogglePreferenceStore, SharedScopedToggleConfiguration, ScopedSettingsController, scopedBooleanField, parseScopedToggleCommand, parseToggleCommand, sessionEnabledData, type ScopedToggleSnapshot, type ToggleDefaults, type TogglePreferenceStore } from "@ponygirls/pi-settings";
import { Box, Text } from "@earendil-works/pi-tui";
import { BORDER_ORDER, borderBadge, borderBadgeCompact, completeArgument, CustomViewToggle, ScopedSettingsView, type BorderBadge } from "@ponygirls/pi-ui";
import { projectDisplayName, resolveProject } from "./src/project.ts";
import { DECISION_LIMITS, SqliteDecisionStore, type Decision, type DecisionStore } from "./src/store.ts";
import { DecisionsPane, type RetainedAnswers } from "./src/pane.ts";
import { CONTEXT_TYPE, contextLine, summarizeContext } from "./src/context.ts";
import { completeDecisionArguments } from "./src/complete.ts";
import { currentSessionFirst } from "./src/order.ts";
import { decisionVersion, DeliveryLedger, fullToolVersion, indexMessage, NOTICE_LIMIT, NOTICE_TYPE, receipt, versionKey } from "./src/delivery.ts";

const POLL_MS = 1000;
const STATUS_KEY = "decisions";
const BADGE_GLYPH = "📥";
const PAGE_SIZE = 10;
const MAX_PAGE_SIZE = 50;
const PANE_CHROME_ROWS = 4;
const INBOX_SHORTCUT = { key: "ctrl+alt+d", label: "⌃⌥D" } as const;
export const SESSION_SETTING_TYPE = "ponygirls.decisions.setting";
export const PREFERENCE_FILENAME = "decisions.json";

type SettingsMode = { kind: "ready"; enabled: boolean; defaultEnabled: boolean; override: boolean | null; snapshot: ScopedToggleSnapshot } | { kind: "fault"; message: string };

function plain(text: string): string {
  return text.replace(/[\x00-\x08\x0b-\x1f\x7f-\x9f]/g, "");
}

interface MessageMetadata {
  project?: unknown;
  recipientSessionId?: unknown;
  id?: unknown;
  revision?: unknown;
  version?: unknown;
  kind?: unknown;
  records?: unknown;
}

function messageMetadata(value: unknown): MessageMetadata | null {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value as MessageMetadata : null;
}

function questionId(text: string): string {
  if (!/^q[1-9]\d*$/i.test(text)) throw new Error("Expected a question ID such as Q1");
  return text.toUpperCase();
}

function summary(q: Decision, sessionId: string): string {
  return `${q.id} [${q.status}] ${q.question}\nOrigin: ${q.sessionId === sessionId ? "current session" : "other session"}`;
}

function notice(q: Decision, sessionId: string): string {
  return [
    `Decision update\nProject: ${q.project}\nID: ${q.id}\nRevision: ${q.revision}\nStatus: ${q.status}\nOrigin: ${q.sessionId === sessionId ? "current session" : "other session"}`,
    `Question:\n${q.question}`,
    q.status === "answered" ? `User answer:\n${q.answer}` : q.status === "dismissed"
      ? "This question was dismissed without an answer. This is not approval."
      : "The user reopened this question. Any previous answer has been withdrawn; it is pending again.",
    "Apply this only to the question's scope. Do not treat an answer as broader authorization.",
  ].join("\n\n");
}

export interface DecisionsDependencies {
  databasePath: string;
  preferences: TogglePreferenceStore;
  openStore(path: string): DecisionStore;
  projectFor(cwd: string): string;
  watch(refresh: () => void): () => void;
}

interface BadgeRegistration {
  here: number;
  other: number;
  active: boolean;
  requestRender: (() => void) | null;
}

/** The project's questions as last read, reused until the store reports a change. */
interface Snapshot {
  generation: string;
  /** Store order: ascending number. */
  questions: readonly Decision[];
  /** Inbox order: this session's questions first. */
  ordered: readonly Decision[];
  /** Pending questions of this session and of the project's other sessions. */
  here: number;
  other: number;
  /** This session's questions that left their first revision: the only ones a notice can be owed for. */
  resolved: readonly Decision[];
}

interface Binding {
  ctx: ExtensionContext;
  project: string;
  sessionId: string;
  store: DecisionStore | null;
  snapshot: Snapshot | null;
  ledger: DeliveryLedger;
  /** Revisions whose notice this binding enqueued; the journal shows them only once pi has delivered them. */
  admitted: Set<string>;
  stop: () => void;
  repaint: (() => void) | null;
  pane: CustomViewToggle;
  retainedAnswers: RetainedAnswers;
  badge: BadgeRegistration | null;
  failure: string | null;
}

export function registerDecisions(pi: ExtensionAPI, deps: DecisionsDependencies): void {
  const configuration = new SharedScopedToggleConfiguration(pi, { defaultEnabled: true, filename: PREFERENCE_FILENAME, projectDirectory: CONFIG_DIR_NAME,
    customType: SESSION_SETTING_TYPE, global: deps.preferences, projectStore: path => new FileProjectTogglePreferenceStore(path) });
  let settingsView = new ScopedSettingsView();
  let binding: Binding | null = null;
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
      if (settingsWarning !== null) ctx.ui.notify("Decisions settings are available again.", "info");
      settingsWarning = null;
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      settings = { kind: "fault", message };
      if (settingsWarning !== message) ctx.ui.notify(`Decisions settings unavailable: ${plain(message)}. Automation disabled; stored questions have not been cleared. Check ${deps.preferences.path} and session setting records.`, "error");
      settingsWarning = message;
    }
    const enabled = settings.kind === "ready" && settings.enabled;
    const changed = visible !== enabled;
    if (changed) {
      pi.registerTool({ ...tool, exposure: enabled ? "direct" : "hidden" });
      visible = enabled;
    }
    if (changed || reconcileTools) {
      const active = pi.getActiveTools().filter((name) => name !== "decisions");
      pi.setActiveTools(enabled ? [...active, "decisions"] : active);
    }
    // setWidget repaints the whole interface: the badge is withdrawn when it is shown, not on every poll.
    if (!enabled && binding !== null && binding.badge !== null) {
      revokeBadge(binding);
      ctx.ui.setWidget(STATUS_KEY, undefined);
    }
    return enabled;
  };

  const storeFor = (b: Binding): DecisionStore => {
    if (b.store === null) {
      b.store = deps.openStore(deps.databasePath);
      b.snapshot = null;
    }
    return b.store;
  };

  /** Polls, key presses and frames all come here; the questions are read again only after a stored change. */
  const snapshot = (b: Binding): Snapshot => {
    const store = storeFor(b);
    // Read before the list: a commit between the two leaves a stale generation, which only costs another read.
    const generation = store.generation();
    if (b.snapshot === null || b.snapshot.generation !== generation) {
      const questions = store.list(b.project);
      for (const q of questions) { Object.freeze(q.options); Object.freeze(q); }
      const pending = questions.filter((q) => q.status === "pending");
      const here = pending.filter((q) => q.sessionId === b.sessionId).length;
      b.snapshot = {
        generation, here, other: pending.length - here,
        questions: Object.freeze(questions),
        ordered: Object.freeze(questions.toSorted(currentSessionFirst(b.sessionId))),
        resolved: Object.freeze(questions.filter((q) => q.sessionId === b.sessionId && q.revision !== 1)),
      };
    }
    return b.snapshot;
  };

  const listForSession = (b: Binding): readonly Decision[] => snapshot(b).ordered;

  const dispose = (b: Binding): void => {
    revokeBadge(b);
    b.pane.dispose();
    b.retainedAnswers.clear();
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
    if (b.failure !== message) b.ctx.ui.notify(`Decisions unavailable: ${plain(message)}. Stored questions have not been cleared.`, "error");
    b.failure = message;
  };

  const refreshState = (b: Binding, notifyAnswers: boolean): void => {
    if (binding !== b) return;
    try {
      if (!refreshSettings(b.ctx, false)) { b.repaint?.(); return; }
      const hasUI = b.ctx.hasUI;
      const { here, other, resolved } = snapshot(b);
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
          }, { placement: "borderBottomLeft", order: BORDER_ORDER.decisions });
          b.badge = badge;
        }
      }
      const delivered = b.ledger.read(b.ctx.sessionManager).full;
      let admitted = 0;
      for (const q of notifyAnswers ? resolved : []) {
        if (admitted >= NOTICE_LIMIT) break;
        const key = versionKey(q);
        if (delivered.has(key) || b.admitted.has(key)) continue;
        pi.enqueueMessage({
          customType: NOTICE_TYPE, content: notice(q, b.sessionId), display: true,
          details: { ...receipt(b.project, b.sessionId, "full", [q]), id: q.id, revision: q.revision, status: q.status },
        }, { triggerTurn: true, deliverAs: "steer" });
        b.admitted.add(key);
        admitted++;
      }
      b.repaint?.();
      if (b.failure !== null) b.ctx.ui.notify("Decisions storage is available again.", "info");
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
    if (b === null) throw new Error("Decisions is not initialized for this session; /reload and check storage errors");
    return b;
  };

  const openPane = async (b: Binding, id: string | null, action: "open" | "toggle"): Promise<void> => {
    if (b.pane.isDisposed) return;
    if (b.ctx.mode !== "tui") throw new Error("The decisions inbox requires terminal UI; use /decisions answer Q1 <text>, dismiss, or reopen");
    await b.pane[action](b.ctx.ui, (tui, theme, _keys, done) => {
      b.repaint = () => tui.requestRender();
      const pane = new DecisionsPane(theme, {
        tui,
        retainedAnswers: b.retainedAnswers,
        load: () => listForSession(b),
        resolve: (q, status, answer) => {
          storeFor(b).resolve(b.project, q.id, q.revision, status, answer);
          refresh(b);
        },
        close: () => done(),
        requestRender: () => tui.requestRender(),
      }, projectDisplayName(b.project), id, () => Math.max(1, tui.terminal.rows - PANE_CHROME_ROWS), b.sessionId);
      return Object.assign(pane, { dispose: () => { pane.retainAnswer(); b.repaint = null; } });
    });
  };

  pi.on("session_start", (_event, ctx) => {
    settingsView.dispose(); settingsView = new ScopedSettingsView();
    if (binding !== null) { dispose(binding); binding = null; }
    ctx.ui.setWidget(STATUS_KEY, undefined);
    refreshSettings(ctx, true);
    try {
      const project = deps.projectFor(ctx.cwd);
      const sessionId = ctx.sessionManager.getSessionId();
      const ledger = new DeliveryLedger(project, sessionId);
      // An invalid receipt in the journal fails the start, before anything is published.
      ledger.read(ctx.sessionManager);
      const b: Binding = { ctx, project, sessionId, store: null, snapshot: null, ledger, admitted: new Set(),
        stop: () => {}, repaint: null, pane: new CustomViewToggle(), retainedAnswers: new Map(), badge: null, failure: null };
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
    settingsView.dispose();
    ctx.ui.setWidget(STATUS_KEY, undefined);
    const b = binding;
    binding = null;
    if (b === null) return;
    dispose(b);
  });

  pi.on("context", (event, ctx) => {
    // Pi forwards the original messages when a context handler throws, so an unbound session fails closed here.
    const enabled = refreshSettings(ctx, false);
    const b = current(ctx);
    const messages = enabled ? event.messages : event.messages.filter((message) =>
      message.role !== "custom" || (message.customType !== NOTICE_TYPE && message.customType !== CONTEXT_TYPE));
    const lastNotice = new Map<string, number>();
    const readVersions = new Set<string>();
    for (const [index, message] of messages.entries()) {
      if (message.role === "custom" && message.customType === NOTICE_TYPE) {
        const data = messageMetadata(message.details);
        if (b !== null && data !== null && data.project === b.project && typeof data.id === "string") lastNotice.set(data.id, index);
      }
      if (b !== null && message.role === "toolResult") {
        const read = fullToolVersion(message, b.project);
        if (read !== null) readVersions.add(versionKey(read));
      }
    }
    return { messages: messages.flatMap((message, index) => {
      if (message.role === "custom" && message.customType === CONTEXT_TYPE) {
        const data = messageMetadata(message.details);
        if (b === null || data === null || data.version !== 1 || data.project !== b.project || data.recipientSessionId !== b.sessionId ||
            (data.kind !== "snapshot" && data.kind !== "changes") || !Array.isArray(data.records) || data.records.some(record => decisionVersion(record) === null)) return [];
      }
      if (message.role !== "custom" || message.customType !== NOTICE_TYPE) return [message];
      const data = messageMetadata(message.details);
      try {
        if (b === null || data === null || data.project !== b.project || typeof data.id !== "string") throw new Error("Unbound decision notification");
        if (lastNotice.get(data.id) !== index) return [];
        const q = storeFor(b).get(b.project, data.id);
        if (readVersions.has(versionKey(q))) return [];
        const content = data.revision === q.revision ? notice(q, b.sessionId) :
          `Decision ${q.id}: historical revision ${String(data.revision)} is superseded. Current status: ${q.status} (revision ${q.revision}). ${q.status === "pending" ? "Any previous answer has been withdrawn; it is pending again." : "Do not act on the historical answer."} Use decisions get for current details.`;
        return [{ ...message, content }];
      } catch {
        return [{ ...message, content: "Decision verification is unavailable. Historical answers in this notification are not current evidence. Do not act on them until decisions get succeeds." }];
      }
    }) };
  });

  pi.on("before_agent_start", (_event, ctx) => {
    if (!refreshSettings(ctx, false)) return;
    const b = active(ctx);
    const { questions } = snapshot(b);
    if (questions.length === 0) return;
    const update = indexMessage(questions, b.sessionId, b.ledger.read(ctx.sessionManager));
    if (update === null) return;
    return { message: {
      customType: CONTEXT_TYPE, display: true, content: update.content,
      details: receipt(b.project, b.sessionId, update.kind, update.records),
    } };
  });

  const tool = defineTool({
    name: "decisions", label: "Decisions",
    description: "Ask the user a persistent, asynchronous question in this project's decision inbox, read questions and answers, or record the user's explicit chat response. The user reads it in an inbox, apart from this conversation, so write question, context, options and recommendation in the third person: \"the assistant\" and \"the user\", never I, we or you. ask returns immediately with the question's id (Q1, Q2, etc.); it never waits for user input. list returns summaries; get retrieves full context and answer. answer and dismiss take the id and the current revision from list or get: on a conflict reread and reconcile, never blindly retry. Never invent a user answer; an unanswered or dismissed question is not approval.",
    promptGuidelines: [
      "Prefer decisions to a blocking ask-user dialog. When user input is needed, create a focused question with context and possible solutions, then continue only independent work. Read current decisions with list/get; do not repeatedly poll or assume an answer.",
      "When the user answers in chat instead of the inbox, record their explicit response yourself with decisions answer, or use dismiss when they explicitly dismiss the question or make it obsolete. Read the full question and current revision with get first; preserve the user's meaning and scope. Clarify ambiguous replies; never supply your own answer, infer approval from silence, dismiss an unresolved question for convenience, or overwrite a newer response without reconciling it with the user. Dismissal is not approval.",
    ],
    annotations: { readOnlyHint: false, destructiveHint: true, openWorldHint: false },
    // The store checks lengths and the revision's range itself (validateAsk, validateResolution): the declaration keeps
    // the budgets a model composes against and leaves the rest to it.
    parameters: Type.Object({
      action: Type.String({ enum: ["ask", "list", "get", "answer", "dismiss"] }),
      question: Type.Optional(Type.String({ maxLength: DECISION_LIMITS.question, description: "ask: the question text only, with no question IDs, status, or session-origin labels (the inbox adds them)" })),
      context: Type.Optional(Type.String({ maxLength: DECISION_LIMITS.context, description: "ask: background, constraints and tradeoffs; Markdown" })),
      options: Type.Optional(Type.Array(Type.String({ maxLength: DECISION_LIMITS.option }), { maxItems: DECISION_LIMITS.options, description: "ask: possible answers" })),
      recommendation: Type.Optional(Type.String({ maxLength: DECISION_LIMITS.recommendation, description: "ask: the answer you recommend, and why" })),
      id: Type.Optional(Type.String({ description: "get, answer, dismiss: the Q number" })),
      revision: Type.Optional(Type.Integer({ description: "answer, dismiss: the current revision from list or get; a stale one fails" })),
      answer: Type.Optional(Type.String({ maxLength: DECISION_LIMITS.answer, description: "answer: the user's explicit chat answer, with its meaning and scope preserved" })),
      status: Type.Optional(Type.String({ enum: ["pending", "answered", "dismissed", "all"], description: "list: which questions (default pending)" })),
      offset: Type.Optional(Type.Integer({ minimum: 0 })),
      limit: Type.Optional(Type.Integer({ minimum: 1, maximum: MAX_PAGE_SIZE, description: `list: page size (default ${PAGE_SIZE})` })),
    }),
    async execute(toolCallId, params, signal, _onUpdate, ctx) {
      if (signal?.aborted) throw new Error("Question operation cancelled");
      if (!refreshSettings(ctx, false)) throw new Error("Decisions is disabled; the user can enable it with /decisions on or inspect /decisions status");
      const b = active(ctx);
      if (params.action === "ask") {
        if (params.question === undefined) throw new Error("question is required for ask");
        const q = storeFor(b).ask(b.project, {
          question: params.question, context: params.context ?? "", options: params.options ?? [],
          recommendation: params.recommendation ?? "", sessionId: b.sessionId, toolCallId,
        });
        refreshState(b, false);
        return { content: [{ type: "text", text: `${q.id} created (${q.status}). The user can answer via /decisions or chat; record explicit chat responses with answer/dismiss. Continue independent work; this is not an answer or approval.` }], details: q };
      }
      if (params.action === "get") {
        if (params.id === undefined) throw new Error("id is required for get");
        const decision = storeFor(b).get(b.project, questionId(params.id));
        const q = { ...decision, isCurrentSession: decision.sessionId === b.sessionId };
        return { content: [{ type: "text", text: JSON.stringify(q, null, 2) }], details: { ...q, delivery: receipt(b.project, b.sessionId, "full", [q]) } };
      }
      if (params.action === "answer" || params.action === "dismiss") {
        if (params.id === undefined) throw new Error(`id is required for ${params.action}`);
        if (params.revision === undefined) throw new Error(`revision is required for ${params.action}; read the current question with get first`);
        if (params.action === "answer" && params.answer === undefined) throw new Error("answer is required for answer");
        if (params.action === "dismiss" && params.answer !== undefined) throw new Error("answer is only allowed for answer; dismissal records no answer");
        const decision = storeFor(b).resolve(b.project, questionId(params.id), params.revision,
          params.action === "answer" ? "answered" : "dismissed", params.answer === undefined ? null : params.answer);
        refreshState(b, false);
        const q = { ...decision, isCurrentSession: decision.sessionId === b.sessionId };
        return { content: [{ type: "text", text: JSON.stringify(q, null, 2) }], details: { ...q, delivery: receipt(b.project, b.sessionId, "full", [q]) } };
      }
      const status = params.status ?? "pending";
      const offset = params.offset ?? 0;
      const limit = params.limit ?? PAGE_SIZE;
      const all = listForSession(b).filter((q) => status === "all" || q.status === status);
      const questions = all.slice(offset, offset + limit).map((q) => ({
        id: q.id, question: q.question, status: q.status, revision: q.revision,
        sessionId: q.sessionId, isCurrentSession: q.sessionId === b.sessionId,
      }));
      const result = { project: b.project, total: all.length, questions, nextOffset: offset + questions.length < all.length ? offset + questions.length : null };
      return { content: [{ type: "text", text: JSON.stringify(result, null, 2) }], details: result };
    },
    renderCall(args, theme) { return new Text(theme.fg("toolTitle", theme.bold("decisions ")) + plain(String(args.action ?? "")), 0, 0); },
    renderResult(result, _options, _theme) {
      return new Text(plain(result.content.filter((part) => part.type === "text").map((part) => part.text).join("\n")), 0, 0);
    },
  });

  pi.registerTool({ ...tool, exposure: "hidden" });

  pi.registerMessageRenderer(NOTICE_TYPE, (message) => new Text(plain(String(message.content)), 0, 0));
  pi.registerMessageRenderer(CONTEXT_TYPE, (message, options, theme) => {
    if (options.expanded || typeof message.content !== "string") return undefined;
    const data = messageMetadata(message.details);
    const line = data !== null && data.version === 1 && Array.isArray(data.records)
      ? { lead: `? decisions · ${data.kind === "snapshot" ? "index" : "changes"}`, detail: ` · ${data.records.length} entries ▸ ctrl+o` }
      : contextLine(summarizeContext(message.content));
    const box = new Box(options.outputPad, 0, (text) => theme.bg("customMessageBg", text));
    box.addChild(new Text(theme.fg("warning", line.lead) + theme.fg("muted", plain(line.detail)), 0, 0));
    return box;
  });
  pi.registerCommand("decisions", {
    description: "Decision inbox: read, answer, dismiss, reopen; settings",
    getArgumentCompletions: (prefix) => {
      const toggles = completeArgument(prefix, (previous) => {
        const choice = (token: string, description: string, continues: boolean) => ({ token, label: token, description, continues });
        const switches = [choice("on", "Enable decision automation", false), choice("off", "Disable decision automation", false)];
        if (previous.length === 0) return [...switches, choice('settings', 'Open scoped settings', false), choice('project', 'Change project override', true), choice('session', 'Change session override', true), choice('global', 'Change global override', true), choice("inherit", "Use inherited enablement", false), choice("default", "Change global defaults", true), choice("status", "Show automation status", false)];
        if (previous.length === 1 && ['project', 'session', 'global'].includes(previous[0]!.toLowerCase())) return [...switches, choice('inherit', 'Remove this scope override', false)];
        return previous.length === 1 && previous[0]!.toLowerCase() === "default" ? switches : null;
      }) ?? [];
      try {
        const questions = binding === null ? [] : listForSession(binding);
        const items = [...toggles, ...(completeDecisionArguments(prefix, questions, plain) ?? [])];
        return items.length === 0 ? null : items;
      } catch (error) {
        if (binding !== null) report(binding, error);
        const items = [...toggles, ...(completeDecisionArguments(prefix, [], plain) ?? [])];
        return items.length === 0 ? null : items;
      }
    },
    handler: async (args, ctx) => {
      try {
        const text = args.trim();
        if (text.toLowerCase() === 'settings') {
          await settingsView.show(ctx, () => new ScopedSettingsController<ToggleDefaults>({
            fields: { enabled: scopedBooleanField('Automatic decisions assistance', 'Automatic context, notifications and model tool availability. The manual inbox and stored questions remain available while off.') }, order: ['enabled'], inactive: () => '',
            adapter: { read: () => configuration.read(ctx), apply: (scope, changes, signal) => {
              for (const change of changes) configuration.apply(ctx, scope, change.op === 'inherit' ? null : change.value, signal);
            }, applied: () => { refreshSettings(ctx, true); const b = current(ctx); if (b !== null) refresh(b); } },
          }), { title: 'Decisions settings' });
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
          const source = settings.kind === "fault" ? `settings error: ${settings.message}` : settings.snapshot.sources.enabled === 'project' ? 'project override' : settings.override === null
            ? "inherited global default" : `session override; global default ${settings.defaultEnabled ? "ON" : "OFF"}`;
          ctx.ui.notify(`Decisions: ${settings.kind === "fault" ? "ERROR" : enabled ? "ON" : "OFF"} (${source})\nGlobal defaults: ${deps.preferences.path}\nManual inbox remains available; stored questions are preserved.`, "info");
          return;
        }
        const b = active(ctx);
        const mutation = /^(answer|dismiss|reopen)\s+(q[1-9]\d*)(?:\s+([\s\S]+))?$/i.exec(text);
        if (mutation) {
          const action = mutation[1].toLowerCase();
          const q = storeFor(b).get(b.project, questionId(mutation[2]));
          if (action !== "answer" && mutation[3] !== undefined) throw new Error("dismiss/reopen take only a question ID");
          const saved = storeFor(b).resolve(b.project, q.id, q.revision,
            action === "answer" ? "answered" : action === "dismiss" ? "dismissed" : "pending",
            action === "answer" ? mutation[3] ?? "" : null);
          ctx.ui.notify(`${saved.id} ${saved.status}`, "info");
          refresh(b);
          return;
        }
        if (text !== "" && !/^q[1-9]\d*$/i.test(text)) throw new Error("Usage: /decisions [Qn] | answer Qn <text> | dismiss Qn | reopen Qn | on|off|inherit|default on|default off|status");
        const id = text === "" ? null : questionId(text);
        if (id !== null) storeFor(b).get(b.project, id);
        if (ctx.mode === "tui") await openPane(b, id, "open");
        else ctx.ui.notify(plain(id === null ? listForSession(b).map((q) => summary(q, b.sessionId)).join("\n") || "No project questions" : JSON.stringify(storeFor(b).get(b.project, id), null, 2)), "info");
      } catch (error) {
        ctx.ui.notify(`Decisions: ${plain(error instanceof Error ? error.message : String(error))}`, "error");
      }
    },
  });
  pi.registerShortcut(INBOX_SHORTCUT.key, { description: "Open decisions inbox", handler: async (ctx) => { await openPane(active(ctx), null, "open"); } });
}

export default function decisionsExtension(pi: ExtensionAPI): void {
  registerDecisions(pi, {
    databasePath: join(getAgentDir(), "decisions", "questions.sqlite"),
    preferences: new FileTogglePreferenceStore(join(getAgentDir(), PREFERENCE_FILENAME), true),
    openStore: (path) => new SqliteDecisionStore(path), projectFor: resolveProject,
    watch: (refresh) => {
      const timer = setInterval(refresh, POLL_MS);
      timer.unref();
      return () => clearInterval(timer);
    },
  });
}
