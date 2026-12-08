import { realpathSync } from "node:fs";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { parseScopedToggleCommand, parseToggleCommand } from "@ponygirls/pi-settings";
import { BORDER_ORDER, PONY_ENTER, PONY_ORDER, borderBadge, borderBadgeCompact, completeArgument, formatCount, providePonyEntry, type ArgumentChoice, type BorderBadge } from "@ponygirls/pi-ui";
import { getAgentDir, type ExtensionAPI, type ExtensionContext, type SessionEntry } from "@earendil-works/pi-coding-agent";
import { registerChildContext, requestChildContextEvidence, type ChildContextContributor, type ContextFile } from "../child-context/contract.ts";
import { createInstructionContributor, INSTRUCTION_CONTRIBUTOR_ID, instructionInventory } from "./child.ts";
import { DISCOVERY_OFF, isPathTool } from "./rules.ts";
import { hasNestedSnapshots, isNativePathAccess, MainTurn, nestedFiles, projectNested, SNAPSHOTS } from "./main.ts";
import { InstructionPreferences } from "./preferences.ts";

type Settings = ReturnType<InstructionPreferences["effective"]>;

const COMMAND = "context-junkie";
const GLYPH = "🗑️";
const USAGE = `/${COMMAND} [on|off|inherit|status|default on|default off|<session|project|global> <on|off|inherit>]`;
const SCOPES = ["session", "project", "global"];
const choice = (token: string, description: string, continues: boolean): ArgumentChoice => ({ token, label: token, description, continues });
const toggles = [choice("on", "Enable Context junkie", false), choice("off", "Disable Context junkie", false)];
const inherit = choice("inherit", "Remove this scope override", false);

function completeArguments(prefix: string) {
  return completeArgument(prefix, previous => {
    if (previous.length === 0) return [...toggles, inherit, choice("status", "Show Context junkie settings", false),
      choice("default", "Change the global default", true), ...SCOPES.map(scope => choice(scope, `Change ${scope} override`, true))];
    if (previous.length === 1) {
      const scope = previous[0].toLowerCase();
      if (scope === "default") return toggles;
      if (SCOPES.includes(scope)) return [...toggles, inherit];
    }
    return null;
  });
}

export default function contextJunkie(pi: ExtensionAPI): void {
  const agentDir = getAgentDir();
  const prefs = new InstructionPreferences(agentDir);
  let current: ExtensionContext | undefined;
  let id: string | undefined;
  let base: ContextFile[] = [];
  let runFiles: readonly ContextFile[] | undefined;
  let presented: ContextFile[] = [];
  let turn: MainTurn | undefined;
  let codemode: Set<string> | undefined;
  let pane: AbortController | undefined;
  let badgeCount: number | undefined;
  let retained = false;
  let settings: Settings | undefined;
  let diagnostic: string | undefined;
  let contributor: ChildContextContributor | undefined;
  let unregister: (() => void) | undefined;

  function clearTurn() { turn?.cancelDiscovery(); turn = undefined; codemode = undefined; }
  function reset() { clearTurn(); pane?.abort(); pane = undefined; presented = []; }
  function revokeContributor() { contributor = undefined; unregister?.(); unregister = undefined; }
  function matches(ctx: ExtensionContext) { return id === ctx.sessionManager.getSessionId() && current?.cwd === ctx.cwd; }

  function refreshBadge(ctx: ExtensionContext, settings: Settings | undefined) {
    if (ctx.mode !== "tui" || !ctx.hasUI) return;
    const count = settings?.enabled ? (retained ? nestedFiles(ctx, base).length : 0) : undefined;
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
    }), { placement: "borderBottomLeft", order: BORDER_ORDER.contextJunkie });
  }

  function syncContributor(ctx: ExtensionContext) {
    if (!retained && !settings?.enabled) { revokeContributor(); return; }
    if (contributor || id === undefined) return;
    const source = createInstructionContributor(() => {
      if (contributor !== source || !current || !matches(current)) return;
      const active = settings?.enabled ? refresh(current) : settings;
      if (!active?.enabled && !retained) return;
      const grants = active?.enabled ? { nested: active.nested, worktree: active.worktree, parent: active.parent, global: active.global } : DISCOVERY_OFF;
      return { grants, mainFiles: presented };
    }, agentDir);
    contributor = source;
    try {
      unregister = registerChildContext(pi.events, { rootSessionId: id, cwd: ctx.cwd }, source, reason => {
        const detail = `Context junkie: subagent discovery unavailable: ${reason}`;
        if (ctx.mode === "tui" || ctx.mode === "rpc") ctx.ui.notify(detail, "warning");
        else console.warn(detail);
      });
    } catch (error) { revokeContributor(); throw error; }
  }

  function refresh(ctx: ExtensionContext, entries?: readonly SessionEntry[]) {
    const wasEnabled = settings?.enabled;
    let next: Settings | undefined;
    try {
      next = prefs.effective(ctx, entries);
      diagnostic = undefined;
    } catch (error) {
      const reason = String(error);
      if (reason !== diagnostic) {
        const detail = `Context junkie discovery paused: ${reason}`;
        if (ctx.mode === "tui" || ctx.mode === "rpc") ctx.ui.notify(detail, "error");
        else console.warn(detail);
      }
      diagnostic = reason;
    }
    settings = next;
    if (!next?.mainNested) { turn?.cancelDiscovery(); turn = undefined; }
    if (!wasEnabled && next?.enabled && runFiles) base = runFiles.map(f => ({ ...f }));
    syncContributor(ctx);
    if (wasEnabled && !next?.enabled) refreshBadge(ctx, next);
    return next;
  }

  function settingsApplied(ctx: ExtensionContext) {
    const active = refresh(ctx);
    refreshBadge(ctx, active);
    return active;
  }

  pi.on("session_start", (_event, ctx) => {
    reset(); revokeContributor(); settings = undefined; diagnostic = undefined;
    current = ctx; id = ctx.sessionManager.getSessionId();
    const entries = ctx.sessionManager.getEntries();
    retained = hasNestedSnapshots(entries, id, ctx.cwd);
    base = []; runFiles = undefined;
    refreshBadge(ctx, refresh(ctx, entries));
  });
  pi.on("session_shutdown", (_event, ctx) => {
    reset(); revokeContributor(); current = undefined; id = undefined; base = []; runFiles = undefined;
    settings = undefined; diagnostic = undefined;
    if (badgeCount !== undefined) ctx.ui.setWidget(COMMAND, undefined);
    badgeCount = undefined;
  });
  pi.on("session_compact", (_event, ctx) => { if (matches(ctx)) { reset(); settingsApplied(ctx); } });
  pi.on("session_tree", (_event, ctx) => { if (matches(ctx)) { reset(); settingsApplied(ctx); } });
  pi.on("before_agent_start", (event, ctx) => {
    if (!matches(ctx)) return;
    current = ctx;
    clearTurn(); presented = [];
    runFiles = event.systemPromptOptions.contextFiles;
    const active = refresh(ctx);
    base = retained || active?.enabled ? runFiles.map(f => ({ ...f })) : [];
    refreshBadge(ctx, active);
  });
  pi.on("turn_start", () => { clearTurn(); });
  pi.on("tool_execution_start", (event, ctx) => {
    if (!matches(ctx)) return;
    if (event.toolName === "codemode") { (codemode ??= new Set()).add(event.toolCallId); return; }
    if (!settings?.mainNested || !isPathTool(event.toolName) || !isNativePathAccess(pi, event, codemode) || !refresh(ctx)?.mainNested) return;
    (turn ??= new MainTurn()).start(event);
  });
  pi.on("tool_result", (event, ctx) => {
    if (turn && matches(ctx) && refresh(ctx)?.mainNested) turn.stage(event, ctx);
  });
  pi.on("tool_execution_end", (event, ctx) => {
    if (!matches(ctx)) return;
    if (event.toolName === "codemode") codemode?.delete(event.toolCallId);
    turn?.finish(event);
  });
  pi.on("turn_end", async (event, ctx) => {
    const batch = turn;
    const discoverySignal = batch?.discoverySignal;
    if (!batch || !discoverySignal || !matches(ctx) || ctx.signal?.aborted || event.outcome !== "completed" || !refresh(ctx)?.mainNested) return;
    const leaf = ctx.sessionManager.getLeafId();
    const known = new Set([...base, ...(retained ? nestedFiles(ctx, base) : [])].map(f => f.path));
    const files = await batch.flush(ctx, known, discoverySignal, () => turn === batch && matches(ctx) && ctx.sessionManager.getLeafId() === leaf && refresh(ctx)?.mainNested === true);
    if (files.length && !discoverySignal.aborted && turn === batch && matches(ctx) && ctx.sessionManager.getLeafId() === leaf && !ctx.signal?.aborted) {
      const active = refresh(ctx);
      if (!active?.mainNested) return;
      pi.appendEntry(SNAPSHOTS, { sessionId: id, cwd: ctx.cwd, files });
      retained = true;
      refreshBadge(ctx, active);
    }
  });
  pi.on("agent_settled", () => { clearTurn(); presented = []; runFiles = undefined; });
  pi.on("context_with_system", (event, ctx) => {
    if (!retained || !matches(ctx)) return;
    const { files, messages } = projectNested(ctx, base, event.messages);
    presented = files;
    if (messages !== event.messages) return { messages };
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
          const active = settingsApplied(ctx);
          if (active) ctx.ui.notify(`Context junkie: ${active.enabled ? "ON" : "OFF"}`, "info");
        } catch (error) { ctx.ui.notify(`Context junkie: ${String(error)}`, "error"); }
        return;
      }
      if (ctx.mode !== "tui" || !ctx.hasUI) {
        if (args.trim()) {
          const active = settingsApplied(ctx);
          if (active) ctx.ui.notify(`Context junkie: ${active.enabled ? "ON" : "OFF"}`, "info");
        }
        return;
      }
      if (pane) { pane.abort(); return; }
      const rows = () => {
        const evidence = requestChildContextEvidence(pi.events, { rootSessionId: ctx.sessionManager.getSessionId(), cwd: ctx.cwd }, INSTRUCTION_CONTRIBUTOR_ID);
        return evidence && instructionInventory(evidence);
      };
      let controller: ReturnType<InstructionPreferences["controller"]>;
      try {
        controller = prefs.controller(pi, ctx, () => rows() !== undefined, () => { settingsApplied(ctx); });
      } catch (error) {
        ctx.ui.notify(`Cannot open Context junkie settings: ${String(error)}`, "error");
        return;
      }
      const dialog = pane = new AbortController();
      try {
        const { openContextJunkie } = await import("./view.ts");
        await openContextJunkie(ctx, controller, () => {
          const native = ctx.getSystemPromptOptions().contextFiles ?? [];
          const nested = nestedFiles(ctx, native);
          return { mainPaths: [...new Set([...native, ...nested].map(f => f.path))], subagents: rows() };
        }, dialog.signal);
      } finally {
        controller.dispose();
        if (pane === dialog) pane = undefined;
      }
    },
  });
  providePonyEntry<ExtensionContext>(pi.events, {
    id: COMMAND, title: "Context junkie", glyph: GLYPH, order: PONY_ORDER.contextJunkie,
    actions: [{ key: PONY_ENTER, label: "settings", command: COMMAND }],
    summary: ctx => {
      if (matches(ctx)) {
        if (diagnostic !== undefined) return { state: { text: "discovery paused", state: "error" }, facts: [[{ label: "Reason", value: [{ text: diagnostic }] }]] };
        if (settings?.enabled) return { state: { text: "on", state: "ok" }, facts: [[{ label: "Main nested discovery", value: [{ text: settings.mainNested ? "on" : "off" }] }]] };
      }
      return { state: { text: "off", state: "settled" }, facts: [] };
    },
  });
}
