// A mockup, not a part of any extension: it shows the proposed rows of the note beside this directory through the
// panes that Pi's extensions really use. Nothing here reads or writes a switch file, a settings file or a journal:
// every value is a fixed one of the state that a command names.
//
//   /mock-archive-settings STATE   the archive's settings pane with the proposed row "Hybrid search (experiment)"
//   /mock-archive-status STATE     the archive's status pane with the proposed facts "Hybrid" and "Embedding"
//   /mock-historian-status STATE   the Historian's status pane with the proposed fact "Hybrid"
//   /mock-historian-settings       the alternative: the Historian's settings pane with a switch of its own
//
// The settings pane is the prototype copy that prototype-panel.py makes (a row may be closed in a scope); the
// controller is the real one of @ponygirls/pi-settings over layers held in memory, so staging and saving behave as
// they do in a real pane. The status panes are the real FactsView over the facts that the real extensions make,
// with the proposed facts added.
import { homedir } from "node:os";
import { join } from "node:path";
import { getAgentDir, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { ScopedSettingsController, scopedBooleanField, type ScopedSettingChange, type ScopedSettingsPort, type ScopedSettingsScope, type ScopedSettingsSnapshot, type ScopedSettingsState } from "@ponygirls/pi-settings";
import { CustomViewToggle, FactsView, type Fact, type FactGroup, type FactSegment } from "@ponygirls/pi-ui";
import { ScopedSettingsView } from "./pi-ui-src/scoped-settings.ts";

const SWITCH_FILE = "context-archive-hybrid.json";
const SERVICE_HOST = "embed.example.net";
const SETTINGS_OPTION = "programs.pi.search.embedding";

/** What the host's search settings say of an embedding service. */
type Service = { kind: "configured"; host: string } | { kind: "none" } | { kind: "faulty"; reason: string };
/** What stands at the path of the switch file. */
type SwitchFile = { kind: "absent" } | { kind: "set"; enabled: boolean } | { kind: "faulty"; reason: string } | { kind: "managed"; enabled: boolean };

interface ArchiveState {
  file: SwitchFile;
  service: Service;
  /** Whether the running session found the switch on when it started. */
  sessionOn: boolean;
}

const CONFIGURED: Service = { kind: "configured", host: SERVICE_HOST };
const ARCHIVE_STATES: Readonly<Record<string, ArchiveState>> = {
  off: { file: { kind: "absent" }, service: CONFIGURED, sessionOn: false },
  on: { file: { kind: "set", enabled: true }, service: CONFIGURED, sessionOn: true },
  "no-service": { file: { kind: "set", enabled: true }, service: { kind: "none" }, sessionOn: true },
  "off-no-service": { file: { kind: "absent" }, service: { kind: "none" }, sessionOn: false },
  faulty: { file: { kind: "faulty", reason: "it is no JSON" }, service: CONFIGURED, sessionOn: false },
  managed: { file: { kind: "managed", enabled: true }, service: CONFIGURED, sessionOn: true },
};

// ---- The archive's settings pane -------------------------------------------------------------------------------

interface Thresholds { highWatermark: number; lowWatermark: number }
interface ArchiveValues { enabled: boolean; thresholds: Thresholds; hybrid: boolean }

const HYBRID_LABEL = "Hybrid search (experiment)";
const ACCOUNT_ONLY = "One switch for the whole account: set it on the global tab.";
const MANAGED = `Set by the host's configuration: ${SWITCH_FILE} is a link into the Nix store and is not written here.`;

function hybridDescription(state: ArchiveState): string {
  const faulty = state.file.kind === "faulty" ? `Off: ${SWITCH_FILE} is faulty (${state.file.reason}); saving a value here replaces it. ` : "";
  const service = state.service.kind === "configured" ? ` (${state.service.host}).`
    : state.service.kind === "none" ? `. None is configured: ${SETTINGS_OPTION} names one; until then mode hybrid is refused.`
    : `. Its settings are refused (${state.service.reason}); until they are sound mode hybrid is refused.`;
  return `${faulty}Experiment: find gains mode=hybrid, which ranks archived passages by words and by meaning. While on, archived tool results and ` +
    `commands and each hybrid query are sent to the embedding service${service} Read when a session starts: a change applies after /reload and in new sessions.`;
}

/** The row's note: what the switch still needs, or how the running session differs from what is saved. */
function hybridNote(state: ArchiveState, saved: boolean): string {
  if (state.file.kind === "faulty" && !saved) return "switch file faulty";
  if (saved && state.service.kind === "none") return "needs an embedding service";
  if (saved && state.service.kind === "faulty") return "search settings refused";
  if (saved && !state.sessionOn) return "not in this session yet: /reload";
  if (!saved && state.sessionOn) return "this session keeps it until /reload";
  return "";
}

function archiveSettingsController(state: ArchiveState, ctx: ExtensionContext): ScopedSettingsPort {
  const target = join(getAgentDir(), SWITCH_FILE);
  const layers: { global: Partial<ArchiveValues>; project: Partial<ArchiveValues>; session: Partial<ArchiveValues> } = {
    global: state.file.kind === "set" ? { hybrid: state.file.enabled } : {}, project: {}, session: {},
  };
  const read = (): ScopedSettingsSnapshot<ArchiveValues> => ({
    defaults: { enabled: true, thresholds: { highWatermark: 0.7, lowWatermark: 0.5 }, hybrid: false },
    managed: state.file.kind === "managed" ? { hybrid: state.file.enabled } : {},
    global: { ...layers.global }, project: { ...layers.project }, session: { ...layers.session }, projectTrusted: true,
    targets: { global: join(getAgentDir(), "context-archive.json"), project: join(ctx.cwd, ".pi", "context-archive.json"), session: ctx.sessionManager.getSessionId() },
  });
  const controller = new ScopedSettingsController<ArchiveValues>({
    fields: {
      enabled: scopedBooleanField("Automatic context archival", "Selectively archive visible context at completed boundaries. Recall of retained history remains available while off."),
      thresholds: {
        kind: "value", label: "Archive watermarks", description: "High/low watermarks form one indivisible setting; percentages satisfy 0 <= low < high <= 100.",
        decode: (value) => value as Thresholds,
        equals: (left, right) => left.highWatermark === right.highWatermark && left.lowWatermark === right.lowWatermark,
        format: (value) => `${value.highWatermark * 100}% high / ${value.lowWatermark * 100}% low`,
        edit: async () => ({ kind: "cancel" }),
      },
      hybrid: {
        ...scopedBooleanField(HYBRID_LABEL, ""),
        get description(): string { return hybridDescription(state); },
        // The switch is a file of its own, not a member of the archive's defaults.
        targets: { global: target },
      },
    },
    order: ["enabled", "thresholds", "hybrid"],
    inactive: (key, effective) => key === "hybrid" ? hybridNote(state, effective.hybrid) : "",
    adapter: {
      read,
      apply(scope: ScopedSettingsScope, changes: readonly ScopedSettingChange<ArchiveValues>[]): void {
        const layer: Record<string, unknown> = { ...layers[scope] };
        for (const change of changes) {
          if (change.op === "inherit") delete layer[change.key];
          else layer[change.key] = change.value;
        }
        layers[scope] = layer;
        // A value saved over a faulty file replaces it.
        if (scope === "global" && state.file.kind === "faulty" && "hybrid" in layer) state.file = { kind: "set", enabled: layer.hybrid === true };
      },
      applied(): void {},
    },
  });
  // What the controller itself would do once a field can be closed in a scope: say so on the row, and stage nothing.
  const closed = (scope: ScopedSettingsScope): string => scope !== "global" ? ACCOUNT_ONLY : state.file.kind === "managed" ? MANAGED : "";
  const hybridSelected = (): string => {
    const current = controller.state();
    const row = current.rows[current.selectedIndex];
    return row !== undefined && row.id === "hybrid" ? closed(current.scope) : "";
  };
  // The reason already stands under the rows while the closed row is selected, and no key is offered: nothing happens.
  const refusing = (action: () => void) => (): void => {
    if (hybridSelected() === "") action();
  };
  return {
    get active() { return controller.active; },
    get busy() { return controller.busy; },
    state(): ScopedSettingsState {
      const current = controller.state();
      return { ...current, rows: current.rows.map((row) => row.id === "hybrid" && closed(current.scope) !== "" ? { ...row, closed: closed(current.scope) } : row) };
    },
    select: (index) => controller.select(index),
    selectScope: (scope) => controller.selectScope(scope),
    cycleScope: (delta) => controller.cycleScope(delta),
    toggleSelected: refusing(() => controller.toggleSelected()),
    inheritSelected: refusing(() => controller.inheritSelected()),
    reload: () => controller.reload(),
    beginEdit: () => controller.beginEdit(),
    beginApply: () => controller.beginApply(),
    setNotice: (message) => controller.setNotice(message),
    dispose: () => controller.dispose(),
  };
}

// ---- The archive's status pane ---------------------------------------------------------------------------------

/** What the session's hybrid half reports, as `ArchiveHybrid.statusLine()` words it today. */
type Session =
  | { kind: "none" }
  | { kind: "not-begun" }
  | { kind: "counts"; chunks: number; withVector: number; inGraph: number; unavailable: number; lastFailure: string | null }
  | { kind: "unconfigured" }
  | { kind: "failed"; reason: string };

interface ArchiveStatusState { file: SwitchFile; service: Service; session: Session; archived: number; tokens: number }

const ARCHIVE_STATUS_STATES: Readonly<Record<string, ArchiveStatusState>> = {
  off: { file: { kind: "absent" }, service: CONFIGURED, session: { kind: "none" }, archived: 14, tokens: 96_400 },
  "on-not-begun": { file: { kind: "set", enabled: true }, service: CONFIGURED, session: { kind: "not-begun" }, archived: 0, tokens: 12_300 },
  on: { file: { kind: "set", enabled: true }, service: CONFIGURED,
    session: { kind: "counts", chunks: 530, withVector: 412, inGraph: 380, unavailable: 0, lastFailure: null }, archived: 14, tokens: 96_400 },
  "on-request-failed": { file: { kind: "set", enabled: true }, service: CONFIGURED,
    session: { kind: "counts", chunks: 530, withVector: 412, inGraph: 412, unavailable: 6, lastFailure: "timeout" }, archived: 14, tokens: 96_400 },
  "no-service": { file: { kind: "set", enabled: true }, service: { kind: "none" }, session: { kind: "unconfigured" }, archived: 14, tokens: 96_400 },
  faulty: { file: { kind: "faulty", reason: "it is no JSON" }, service: CONFIGURED, session: { kind: "none" }, archived: 14, tokens: 96_400 },
  failed: { file: { kind: "set", enabled: true }, service: CONFIGURED,
    session: { kind: "failed", reason: "the search index was replaced by an empty one" }, archived: 14, tokens: 96_400 },
  "saved-on": { file: { kind: "set", enabled: true }, service: CONFIGURED, session: { kind: "none" }, archived: 14, tokens: 96_400 },
  "saved-off": { file: { kind: "set", enabled: false }, service: CONFIGURED,
    session: { kind: "counts", chunks: 530, withVector: 530, inGraph: 530, unavailable: 0, lastFailure: null }, archived: 14, tokens: 96_400 },
  managed: { file: { kind: "managed", enabled: true }, service: CONFIGURED,
    session: { kind: "counts", chunks: 530, withVector: 530, inGraph: 530, unavailable: 0, lastFailure: null }, archived: 14, tokens: 96_400 },
};

const count = (value: number): string => value.toLocaleString("en-US");

/** The proposed facts: the mode first, then the service it depends on while the switch is on. */
function hybridFacts(state: ArchiveStatusState): Fact[] {
  const { file, session } = state;
  const saved = (file.kind === "set" || file.kind === "managed") && file.enabled;
  const running = session.kind !== "none";
  const mode: FactSegment[] = [];
  if (file.kind === "faulty") {
    mode.push({ text: "off", state: "attention" }, { text: `${SWITCH_FILE} is faulty: ${file.reason}`, state: "attention" });
  } else if (session.kind === "failed") {
    mode.push({ text: "failed", state: "error" }, { text: session.reason, state: "error" }, { text: "mode hybrid is refused in this session" });
  } else if (session.kind === "unconfigured") {
    mode.push({ text: "on", state: "attention" }, { text: "mode hybrid is refused", state: "attention" });
  } else if (session.kind === "not-begun") {
    mode.push({ text: "on", state: "ok" }, { text: "the embedding has not begun in this session" });
  } else if (session.kind === "counts") {
    mode.push({ text: saved ? "on" : "on in this session", state: "ok" });
    if (session.withVector === session.chunks && session.inGraph === session.chunks) mode.push({ text: `${count(session.chunks)} passages embedded and ready to rank` });
    else mode.push({ text: `${count(session.withVector)} of ${count(session.chunks)} passages embedded` }, { text: `${count(session.inGraph)} ready to rank` });
    if (session.unavailable > 0) mode.push({ text: `${count(session.unavailable)} not of this branch or of an original that verifies` });
    if (!saved) mode.push({ text: "off after /reload and in new sessions" });
  } else if (saved) {
    mode.push({ text: "off in this session", state: "settled" }, { text: "on after /reload and in new sessions" });
  } else {
    mode.push({ text: "off", state: "settled" }, { text: "an experiment: /context-archive settings switches it on" });
  }
  if (file.kind === "managed") mode.push({ text: "set by the host's configuration" });
  const facts: Fact[] = [{ label: "Hybrid", value: mode }];
  if (!saved && !running) return facts;
  const service: FactSegment[] = state.service.kind === "configured" ? [{ text: state.service.host }]
    : state.service.kind === "none" ? [{ text: "not configured", state: "attention" }, { text: `${SETTINGS_OPTION} names one` }]
    : [{ text: "settings refused", state: "attention" }, { text: state.service.reason, state: "attention" }];
  if (session.kind === "counts" && session.lastFailure !== null) service.push({ text: `the last request failed (${session.lastFailure})`, state: "attention" });
  facts.push({ label: "Embedding", value: service });
  return facts;
}

// ---- The Historian's status pane -------------------------------------------------------------------------------

type Meaning =
  | { kind: "none" }
  | { kind: "faulty"; reason: string }
  | { kind: "unused" }
  | { kind: "ranked"; pending: number; unindexed: number }
  | { kind: "refused"; reason: string }
  | { kind: "failed"; reason: string };

const HISTORIAN_STATES: Readonly<Record<string, Meaning>> = {
  "no-service": { kind: "none" },
  "faulty-settings": { kind: "faulty", reason: "the search settings are refused: the file is no JSON in UTF-8" },
  available: { kind: "unused" },
  ranked: { kind: "ranked", pending: 3, unindexed: 0 },
  refused: { kind: "refused", reason: "the embedding service failed a request for the journal's texts (timeout); the engine asks it again after its wait" },
  failed: { kind: "failed", reason: "the embedding service answers under another identity than the one the index was bound to" },
};

/** The proposed fact: whether `historian_recall` has its mode hybrid, and why not where it has none. */
function meaningFact(meaning: Meaning): Fact {
  if (meaning.kind === "none") return { label: "Hybrid", value: [{ text: "unavailable", state: "settled" }, { text: `no embedding service is configured (${SETTINGS_OPTION})` }] };
  if (meaning.kind === "faulty") return { label: "Hybrid", value: [{ text: "unavailable", state: "attention" }, { text: meaning.reason, state: "attention" }] };
  if (meaning.kind === "failed") return { label: "Hybrid", value: [{ text: "failed", state: "error" }, { text: meaning.reason, state: "error" }, { text: "refused until the next session" }] };
  const value: FactSegment[] = [{ text: "available", state: "ok" }, { text: SERVICE_HOST }];
  if (meaning.kind === "unused") value.push({ text: "not used in this session" });
  else if (meaning.kind === "refused") value.push({ text: `the last find was refused (${meaning.reason})`, state: "attention" });
  else {
    value.push({ text: "the last find was ranked" });
    if (meaning.pending > 0) value.push({ text: `${count(meaning.pending)} passages pending` });
    if (meaning.unindexed > 0) value.push({ text: `${count(meaning.unindexed)} episodes unindexed` });
  }
  return { label: "Hybrid", value };
}

// ---- The alternative: a switch of the Historian's own ----------------------------------------------------------

interface HistorianValues { enabled: boolean; model: string; focus: string; upload: boolean; meaning: boolean }

function historianSettingsController(ctx: ExtensionContext): ScopedSettingsPort {
  const text = (label: string, description: string) => ({
    kind: "value" as const, label, description, decode: (value: unknown) => String(value), equals: (left: string, right: string) => left === right,
    format: (value: string) => value, edit: async () => ({ kind: "cancel" as const }),
  });
  return new ScopedSettingsController<HistorianValues>({
    fields: {
      enabled: scopedBooleanField("Historian capture", "Journals this session family: while on, the provider of the worker model receives its eligible evidence."),
      model: text("Worker model", "Edit one complete PROVIDER MODEL THINKING value."),
      focus: text("Journal focus", "Complete 1–4000 character objective focus."),
      upload: scopedBooleanField("Chronicle upload", "Only summaries committed while it is on are uploaded."),
      meaning: scopedBooleanField("Recall by meaning",
        `historian_recall gains mode=hybrid, which ranks titles and claims by words and by meaning. While on, a find of that mode sends titles and claims of this project's journal and its query to the embedding service (${SERVICE_HOST}). Nothing is sent outside such a find.`),
    },
    order: ["enabled", "model", "focus", "upload", "meaning"],
    inactive: () => "",
    adapter: {
      read: () => ({
        defaults: { enabled: false, model: "unconfigured", focus: "Significant research, experiments, external-system interactions, and decisions.", upload: false, meaning: true },
        managed: {}, global: {}, project: {}, session: {}, projectTrusted: true,
        targets: { global: join(getAgentDir(), "historian.json"), project: join(ctx.cwd, ".pi", "historian.json"), session: ctx.sessionManager.getSessionId() },
      }),
      apply(): void {},
      applied(): void {},
    },
  });
}

// ---- Commands --------------------------------------------------------------------------------------------------

export default async function (pi: ExtensionAPI): Promise<void> {
  const extensions = process.env.MOCK_EXTENSIONS;
  if (extensions === undefined) throw new Error("MOCK_EXTENSIONS must name the directory of the built extensions");
  // The facts of today's panes come from the extensions' own functions.
  const archive = await import(join(extensions, "ponygirls-context-archive", "index.ts"));
  const historian = await import(join(extensions, "ponygirls-historian", "src", "presentation.ts"));
  let settings = new ScopedSettingsView();
  let pane = new CustomViewToggle();
  const stateOf = <State>(states: Readonly<Record<string, State>>, name: string, ctx: ExtensionContext): State | null => {
    const state = states[name.trim()];
    if (state === undefined) ctx.ui.notify(`States: ${Object.keys(states).join(", ")}`, "warning");
    return state === undefined ? null : state;
  };

  pi.registerCommand("mock-archive-settings", {
    description: "Mockup: the archive's settings with the hybrid row",
    handler: async (args, ctx) => {
      const state = stateOf(ARCHIVE_STATES, args, ctx);
      if (state === null) return;
      settings.dispose(); settings = new ScopedSettingsView();
      // A copy: saving in the pane changes the state of this one opening only.
      await settings.show(ctx, () => archiveSettingsController({ ...state }, ctx), { title: "Context archive settings" });
    },
  });
  pi.registerCommand("mock-archive-status", {
    description: "Mockup: the archive's status with the hybrid facts",
    handler: async (args, ctx) => {
      const state = stateOf(ARCHIVE_STATUS_STATES, args, ctx);
      if (state === null) return;
      const agent = getAgentDir();
      const facts = archive.archiveStatusFacts({
        kind: "ready", enabled: true, enabledSource: "default", thresholds: { highWatermark: 0.7, lowWatermark: 0.5 }, thresholdsSource: "default",
        archived: state.archived, tokens: state.tokens, contextWindow: 200_000,
        globalPath: join(agent, "context-archive.json"), cwd: ctx.cwd, projectPath: join(ctx.cwd, ".pi", "context-archive.json"), projectTrusted: true,
      }, homedir()) as { state: { text: string; state: "ok" }; groups: FactGroup[] };
      const groups: FactGroup[] = [...facts.groups, hybridFacts(state)];
      pane.dispose(); pane = new CustomViewToggle();
      await pane.toggle(ctx.ui, (tui, theme, keys, done) => new FactsView({ title: "Context archive", state: facts.state, facts: () => groups,
        details: () => "(the complete status text, as today)", theme, keys, rows: () => tui.terminal.rows, requestRender: () => tui.requestRender(), close: done }));
    },
  });
  pi.registerCommand("mock-historian-status", {
    description: "Mockup: the Historian's status with the hybrid fact",
    handler: async (args, ctx) => {
      const meaning = stateOf(HISTORIAN_STATES, args, ctx);
      if (meaning === null) return;
      const agent = getAgentDir();
      const digest = "86d5bdc1a0dea41a7a8f5cfa5e50a6cc86d5bdc1a0dea41a7a8f5cfa5e50a6cc";
      const facts = historian.historianFacts({
        kind: "ready", enabled: true, enabledSource: "global", model: { provider: "scripted", id: "scripted", thinking: "low" },
        project: join(ctx.cwd, ".git"), journal: join(agent, "historian", "projects", digest, "journal.md"), projectDigest: digest,
        capturing: true, coverageNotices: 0, activity: "idle", pendingEvents: 0, lastCommit: new Date(Date.now() - 4 * 60_000).toISOString(),
        failures: 0, nextAttemptInMs: null,
        chronicle: { kind: "ready", enabled: false, source: "default", endpoint: "", uploading: false, queue: { pending: 0, stopped: 0, acknowledged: 0, otherDestinations: 0 }, error: null },
        attempts: { total: 3, validated: 3, failed: 0, recovered: 0, cancelled: 0, interrupted: 0, running: 0 }, error: null, projectionError: null,
      }, homedir(), Date.now()) as { state: { text: string; state: "ok" }; groups: FactGroup[] };
      // The fact joins the group of what the Historian does for the session, after the upload.
      const groups: FactGroup[] = facts.groups.map((group, index) => index === facts.groups.length - 1 ? [...group, meaningFact(meaning)] : group);
      pane.dispose(); pane = new CustomViewToggle();
      await pane.toggle(ctx.ui, (tui, theme, keys, done) => new FactsView({ title: "Historian", state: facts.state, facts: () => groups,
        details: () => "(the complete status text, as today)", theme, keys, rows: () => tui.terminal.rows, requestRender: () => tui.requestRender(), close: done }));
    },
  });
  pi.registerCommand("mock-historian-settings", {
    description: "Mockup: the Historian's settings with a switch of its own",
    handler: async (_args, ctx) => {
      settings.dispose(); settings = new ScopedSettingsView();
      await settings.show(ctx, () => historianSettingsController(ctx), { title: "Historian settings" });
    },
  });
  pi.on("session_shutdown", () => { settings.dispose(); pane.dispose(); });
}
