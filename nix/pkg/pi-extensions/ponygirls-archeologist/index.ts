import { realpathSync } from "node:fs";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { parseScopedToggleCommand, parseToggleCommand } from "@ponygirls/pi-settings";
import { BORDER_ORDER, borderBadge, borderBadgeCompact, completeArgument, formatCount, type ArgumentChoice, type BorderBadge } from "@ponygirls/pi-ui";
import { getAgentDir, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { ADMISSION_CHANNEL, requestInventory, type Admission, type BridgeRequest } from "../context-rules/bridge.ts";
import { type ContextFile } from "../context-rules/rules.ts";
import { MainTurn, nestedFiles, projectNested, SNAPSHOTS } from "./main.ts";
import { InstructionPreferences } from "./preferences.ts";

const COMMAND = "archeologist";
const GLYPH = "🏺";
const USAGE = "/archeologist [on|off|inherit|status|default on|default off|<session|project|global> <on|off|inherit>]";
const SCOPES = ["session", "project", "global"];
const choice = (token: string, description: string, continues: boolean): ArgumentChoice => ({ token, label: token, description, continues });
const toggles = [choice("on", "Enable Archeologist", false), choice("off", "Disable Archeologist", false)];
const inherit = choice("inherit", "Remove this scope override", false);

function completeArguments(prefix: string) {
  return completeArgument(prefix, previous => {
    if (previous.length === 0) return [...toggles, inherit, choice("status", "Show Archeologist settings", false),
      choice("default", "Change the global default", true), ...SCOPES.map(scope => choice(scope, `Change ${scope} override`, true))];
    if (previous.length === 1) {
      const scope = previous[0].toLowerCase();
      if (scope === "default") return toggles;
      if (SCOPES.includes(scope)) return [...toggles, inherit];
    }
    return null;
  });
}

export default function archeologist(pi: ExtensionAPI): void {
  const prefs = new InstructionPreferences(getAgentDir());
  let current: ExtensionContext | undefined;
  let id: string | undefined;
  let base: ContextFile[] = [];
  let presented: ContextFile[] = [];
  let turn: MainTurn | undefined;
  let pane: AbortController | undefined;
  let badgeCount: number | undefined;

  function clearTurn() { turn?.cancelDiscovery(); turn = undefined; }
  function reset() { clearTurn(); pane?.abort(); pane = undefined; presented = []; }
  function matches(ctx: ExtensionContext) { return id === ctx.sessionManager.getSessionId() && current?.cwd === ctx.cwd; }

  function refreshBadge(ctx: ExtensionContext, settings: ReturnType<InstructionPreferences["effective"]>) {
    if (ctx.mode !== "tui" || !ctx.hasUI) return;
    const count = settings.enabled ? (settings.mainNested ? nestedFiles(ctx, base).length : 0) : undefined;
    if (count === badgeCount) return;
    badgeCount = count;
    if (count === undefined) { ctx.ui.setWidget(COMMAND, undefined); return; }
    const badge: BorderBadge = { glyph: GLYPH, state: "settled", label: count ? formatCount(count) : "", compact: "" };
    ctx.ui.setWidget(COMMAND, (_tui, theme) => ({
      render: width => [borderBadge(theme, badge, width)],
      renderCompact: width => borderBadgeCompact(theme, badge, width),
      invalidate() {},
      handleMouse(event) {
        if (event.type !== "click" || event.button !== "left" || !matches(ctx) || badgeCount === undefined) return;
        const source = fileURLToPath(import.meta.url);
        const command = pi.getCommands().find(c => c.source === "extension" && (c.name === COMMAND || c.name.startsWith(`${COMMAND}:`))
          && realpathSync(resolve(ctx.cwd, c.sourceInfo.path)) === source);
        if (!command) return;
        pi.sendUserMessage(`/${command.name}`, { expandPromptTemplates: true });
        return { handled: true };
      },
    }), { placement: "borderBottomLeft", order: BORDER_ORDER.archeologist });
  }

  function settingsApplied(ctx: ExtensionContext) {
    const settings = prefs.effective(ctx);
    if (!settings.mainNested) { turn?.cancelDiscovery(); presented = []; }
    refreshBadge(ctx, settings);
    return settings;
  }

  pi.on("session_start", (_event, ctx) => {
    reset(); current = ctx; id = ctx.sessionManager.getSessionId(); base = [];
    refreshBadge(ctx, prefs.effective(ctx));
  });
  pi.on("session_shutdown", (_event, ctx) => {
    reset(); current = undefined; id = undefined; base = [];
    if (badgeCount !== undefined) ctx.ui.setWidget(COMMAND, undefined);
    badgeCount = undefined;
  });
  pi.on("session_compact", (_event, ctx) => { reset(); refreshBadge(ctx, prefs.effective(ctx)); });
  pi.on("session_tree", (_event, ctx) => { reset(); refreshBadge(ctx, prefs.effective(ctx)); });
  pi.on("before_agent_start", (event, ctx) => {
    if (!matches(ctx)) return;
    current = ctx;
    clearTurn(); presented = [];
    base = event.systemPromptOptions.contextFiles.map(f => ({ ...f }));
  });
  pi.on("turn_start", (_event, ctx) => {
    clearTurn();
    if (matches(ctx)) turn = new MainTurn();
  });
  pi.on("tool_execution_start", (event, ctx) => {
    if (matches(ctx) && turn) turn.start(event, pi, prefs.effective(ctx).mainNested);
  });
  pi.on("tool_result", (event, ctx) => {
    if (!matches(ctx) || !turn?.discoverySignal) return;
    if (prefs.effective(ctx).mainNested) turn.stage(event, ctx);
    else turn.cancelDiscovery();
  });
  pi.on("tool_execution_end", (event, ctx) => { if (matches(ctx)) turn?.finish(event); });
  pi.on("turn_end", async (event, ctx) => {
    const batch = turn;
    const discoverySignal = batch?.discoverySignal;
    if (!batch || !discoverySignal || !matches(ctx) || ctx.signal?.aborted || event.outcome !== "completed" || !prefs.effective(ctx).mainNested) return;
    const leaf = ctx.sessionManager.getLeafId();
    const known = new Set([...base, ...nestedFiles(ctx, base)].map(f => f.path));
    const files = await batch.flush(ctx, known, discoverySignal);
    if (files.length && !discoverySignal.aborted && turn === batch && matches(ctx) && ctx.sessionManager.getLeafId() === leaf && !ctx.signal?.aborted) {
      const settings = prefs.effective(ctx);
      if (!settings.mainNested) return;
      pi.appendEntry(SNAPSHOTS, { sessionId: id, cwd: ctx.cwd, files });
      refreshBadge(ctx, settings);
    }
  });
  pi.on("agent_settled", () => { clearTurn(); presented = []; });
  pi.on("context_with_system", (event, ctx) => {
    if (!matches(ctx)) { presented = []; return; }
    const settings = prefs.effective(ctx);
    refreshBadge(ctx, settings);
    if (!settings.mainNested) { presented = []; return; }
    const { files, messages } = projectNested(ctx, base, event.messages);
    presented = files;
    if (messages !== event.messages) return { messages };
  });
  pi.events.on(ADMISSION_CHANNEL, value => {
    const req = value as Partial<BridgeRequest<Admission>> | null;
    if (!current || !matches(current) || !req || req.rootSessionId !== id || req.cwd !== current.cwd || typeof req.respond !== "function") return;
    const { enabled: _enabled, mainNested, ...grants } = prefs.effective(current);
    req.respond({ grants, mainFiles: mainNested ? presented.map(f => ({ ...f })) : [] });
  });
  pi.registerCommand(COMMAND, {
    description: "Configure instruction discovery and inspect loaded files",
    getArgumentCompletions: completeArguments,
    handler: async (args, ctx) => {
      if (!matches(ctx)) return;
      const toggle = parseToggleCommand(args);
      const scoped = parseScopedToggleCommand(args);
      const action = scoped ?? (toggle?.kind === "session" ? { scope: "session" as const, enabled: toggle.enabled }
        : toggle?.kind === "default" ? { scope: "global" as const, enabled: toggle.enabled } : null);
      if (!action && !toggle) { ctx.ui.notify(`Usage: ${USAGE}`, "warning"); return; }
      if (action) {
        try {
          const change = action.enabled === null ? { key: "enabled", op: "inherit" } as const
            : { key: "enabled", op: "set", value: action.enabled } as const;
          prefs.apply(pi, ctx, action.scope, [change]);
          ctx.ui.notify(`Archeologist: ${settingsApplied(ctx).enabled ? "ON" : "OFF"}`, "info");
        } catch (error) { ctx.ui.notify(`Archeologist: ${String(error)}`, "error"); }
        return;
      }
      if (ctx.mode !== "tui" || !ctx.hasUI) {
        if (args.trim()) ctx.ui.notify(`Archeologist: ${prefs.effective(ctx).enabled ? "ON" : "OFF"}`, "info");
        return;
      }
      if (pane) { pane.abort(); return; }
      const dialog = pane = new AbortController();
      const rows = () => requestInventory(pi.events, { rootSessionId: ctx.sessionManager.getSessionId(), cwd: ctx.cwd });
      const controller = prefs.controller(pi, ctx, () => rows() !== undefined, () => { settingsApplied(ctx); });
      try {
        const { openArcheologist } = await import("./view.ts");
        await openArcheologist(ctx, controller, () => {
          const native = ctx.getSystemPromptOptions().contextFiles ?? [];
          const nested = prefs.effective(ctx).mainNested ? nestedFiles(ctx, native) : [];
          return { mainPaths: [...new Set([...native, ...nested].map(f => f.path))], subagents: rows() };
        }, dialog.signal);
      } finally {
        controller.dispose();
        if (pane === dialog) pane = undefined;
      }
    },
  });
}
