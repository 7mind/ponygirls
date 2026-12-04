/**
 * ponygirls-tokemon — provider quotas inside pi (without external Claude,
 * Codex, or yolo profile discovery).
 *
 * - Tool `tokemon`: every provider this pi is configured for (auth.json
 *   logins and keys, API-key environment variables, models.json providers)
 *   with its plan, login, and quota windows; `include_models` adds each
 *   provider's available models with effort levels, hiding older generations
 *   unless `include_older_models` is true. Quota windows are
 *   included unless `include_quotas` is false; the calling session's
 *   context size and usage ride along unless `include_context` is false.
 *   Answers are cached for a minute; Anthropic quotas are shared across processes.
 * - Command `/tokemon`: the same data as a bottom panel replacing the editor
 *   (like /usage and /perf), auto-refreshing.
 * - Quota widget: the current provider's quota windows as short bars on the
 *   editor's top-right border, refreshed at each turn end and on model
 *   switches.
 *
 * Wire-up: listed in nix/hm/pi.nix `programs.pi.settings.extensions`.
 */

import { homedir } from "node:os";
import { defineTool, getAgentDir, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { getTerminalColorMode, parseColor, styleText } from "@earendil-works/pi-tui";
import { CustomViewToggle, PONY_ENTER, PONY_ORDER, providePonyEntry } from "@ponygirls/pi-ui";
import { Type } from "typebox";
import { getSupportedThinkingLevels } from "@earendil-works/pi-ai";
import { latestModelGenerations } from "../model-generations.ts";
import { readableProviderColor, type Appearance } from "./src/colors.ts";
import { discoverClaudeCodeTarget, discoverTargets } from "./src/discovery.ts";
import { FetchHttp } from "./src/http.ts";
import { secretOf } from "./src/pi-auth.ts";
import { PacedHttp, stateDbPath } from "./src/pacing.ts";
import { toolReport, type ModelReport } from "./src/report.ts";
import { QuotaService, type ProviderAuth, type QuotaReport } from "./src/service.ts";
import { quotaLine, quotaOverview, type QuotaLine } from "./src/status.ts";
import { buildTable, PLAIN_TABLE_STYLE, type TableStyle } from "./src/table.ts";
import { TokemonView } from "./src/view.ts";

/** How stale an answer to the agent tool may be. */
const TOOL_MAX_AGE_MS = 60_000;
/** Widget key for the quota line on the editor's top-right border. */
const STATUS_KEY = "tokemon";
/** The pane's auto-refresh interval (tokemon's default). */
const PANE_REFRESH_MS = 300_000;
const HTTP_TIMEOUT_MS = 15_000;
const STATUS_REDRAW_MS = 30_000;
/** The entry's glyph in the /pony overview; the quota line on the border has none. */
const OVERVIEW_GLYPH = "🔋";

/** Resolution failures (e.g. a failed OAuth refresh) propagate into the provider's row. */
function authOf(ctx: ExtensionContext): ProviderAuth {
  return {
    apiKey: async (provider) => {
      const result = await ctx.modelRegistry.getProviderAuth(provider);
      return result === undefined ? null : secretOf(result.auth);
    },
    claudeCodeTarget: async () => {
      try {
        if (!ctx.modelRegistry.getAvailable().some((model) => model.provider === "claude-code")) return null;
        const result = await ctx.modelRegistry.getProviderAuth("claude-code");
        return result === undefined ? null : discoverClaudeCodeTarget(homedir(), { ...process.env, ...result.env });
      } catch {
        return { provider: "claude-code", origin: "Claude Code", label: "Claude Code CLI", credential: null, note: "could not resolve the Claude Code profile" };
      }
    },
  };
}

/** Available models with their effort levels, by provider. */
function modelsOf(ctx: ExtensionContext, includeOlder: boolean): Map<string, ModelReport[]> {
  const available = ctx.modelRegistry.getAvailable();
  const byProvider = new Map<string, ModelReport[]>();
  for (const model of includeOlder ? available : latestModelGenerations(available)) {
    const models = byProvider.get(model.provider) ?? [];
    models.push({ id: model.id, efforts: getSupportedThinkingLevels(model) });
    byProvider.set(model.provider, models);
  }
  return byProvider;
}

interface ThemeColors {
  fg(color: "dim" | "success" | "warning" | "error", text: string): string;
  bold(text: string): string;
  readonly appearance: Appearance;
}

function tableStyle(theme: ThemeColors): TableStyle {
  const mode = getTerminalColorMode();
  return {
    provider: (provider, text) => styleText(text, { fg: parseColor(readableProviderColor(provider, theme.appearance)) }, mode),
    bold: (s) => theme.bold(s),
    dim: (s) => theme.fg("dim", s),
    success: (s) => theme.fg("success", s),
    warning: (s) => theme.fg("warning", s),
    error: (s) => theme.fg("error", s),
  };
}

interface BadgeRegistration {
  line: QuotaLine;
  active: boolean;
  requestRender: (() => void) | null;
}

export default function (pi: ExtensionAPI): void {
  const service = new QuotaService({
    discover: () => discoverTargets(getAgentDir(), homedir(), process.env),
    http: new PacedHttp(new FetchHttp(HTTP_TIMEOUT_MS), stateDbPath(homedir(), process.platform, process.env), () => new Date()),
    now: () => new Date(),
  });

  /**
   * Quota line on the editor's top-right border: the current provider's
   * windows as short bars. Published through setWidget as a one-line border
   * widget. Shared Anthropic values retain their original timestamp and show
   * a stale marker when refreshes fail or another process holds the lease.
   */
  let view = new CustomViewToggle();
  let statusContext: ExtensionContext | null = null;
  let statusReport: QuotaReport | null = null;
  let statusGeneration = 0;
  let badge: BadgeRegistration | null = null;
  const revokeBadge = (): void => {
    if (badge !== null) badge.active = false;
    badge = null;
  };
  let redrawTimer: ReturnType<typeof setInterval> | null = null;
  let refreshTimer: ReturnType<typeof setInterval> | null = null;
  const drawStatus = (ctx: ExtensionContext, owner: CustomViewToggle): void => {
    if (owner !== view) return;
    let provider: string | undefined;
    let ui: ExtensionContext["ui"];
    try {
      provider = ctx.model?.provider;
      ui = ctx.ui;
    } catch (error) {
      if (!stopStaleStatus(error, owner)) throw error;
      return;
    }
    const line = provider && statusReport !== null ? quotaLine(provider, statusReport.results, new Date()) : null;
    if (line === null) {
      revokeBadge();
      ui.setWidget(STATUS_KEY, undefined);
    } else if (badge !== null) {
      badge.line = line;
      if (badge.requestRender !== null) badge.requestRender();
    } else {
      const registration: BadgeRegistration = { line, active: true, requestRender: null };
      ui.setWidget(STATUS_KEY, (tui, theme) => {
        registration.requestRender = () => tui.requestRender();
        return {
          render: () => [registration.line(tableStyle(theme))], invalidate: () => {},
          dispose() {
            registration.active = false;
            if (badge === registration) badge = null;
          },
          handleMouse: (event) => {
            if (!registration.active || badge !== registration || view !== owner || event.type !== "click" || event.button !== "left") return undefined;
            void showView(ctx, owner, true).catch((error: unknown) => {
              if (owner !== view) return;
              if (!stopStaleStatus(error, owner)) ctx.ui.notify(`/tokemon: ${String(error)}`, "error");
            });
            return { handled: true };
          },
        };
      }, { placement: "borderTopRight" });
      badge = registration;
    }
  };
  const refreshStatus = (ctx: ExtensionContext, owner: CustomViewToggle): void => {
    if (owner !== view) return;
    let hasModel: boolean;
    try {
      if (ctx.mode !== "tui") return;
      hasModel = ctx.model !== undefined;
    } catch (error) {
      if (ctx !== statusContext && error instanceof Error && error.message.includes("This extension ctx is stale")) return;
      if (!stopStaleStatus(error, owner)) throw error;
      return;
    }
    statusContext = ctx;
    const generation = ++statusGeneration;
    if (!hasModel) {
      drawStatus(ctx, owner);
      return;
    }
    service.report(authOf(ctx), TOOL_MAX_AGE_MS).then(
      (report) => {
        if (generation !== statusGeneration || owner !== view) return;
        statusReport = report;
        drawStatus(ctx, owner);
      },
      () => {
        if (generation === statusGeneration && owner === view) drawStatus(ctx, owner);
      },
    );
  };
  const stopStatus = (): void => {
    revokeBadge();
    ++statusGeneration;
    if (redrawTimer !== null) clearInterval(redrawTimer);
    if (refreshTimer !== null) clearInterval(refreshTimer);
    redrawTimer = null;
    refreshTimer = null;
    statusContext = null;
    statusReport = null;
  };
  const stopStaleStatus = (error: unknown, owner: CustomViewToggle): boolean => {
    if (!(error instanceof Error) || !error.message.includes("This extension ctx is stale")) return false;
    owner.dispose();
    if (owner === view) stopStatus();
    return true;
  };
  pi.on("session_start", (_event, ctx) => {
    stopStatus();
    view.dispose();
    view = new CustomViewToggle();
    if (ctx.mode !== "tui") return;
    const owner = view;
    refreshStatus(ctx, owner);
    // Age/countdowns advance without network traffic; shared values refresh at the normal cadence.
    redrawTimer = setInterval(() => { if (statusContext !== null) drawStatus(statusContext, owner); }, STATUS_REDRAW_MS);
    refreshTimer = setInterval(() => { if (statusContext !== null) refreshStatus(statusContext, owner); }, PANE_REFRESH_MS);
  });
  pi.on("session_shutdown", () => { view.dispose(); stopStatus(); });
  pi.on("turn_end", (_event, ctx) => refreshStatus(ctx, view));
  pi.on("model_select", (_event, ctx) => refreshStatus(ctx, view));

  pi.registerTool(
    defineTool({
      name: "tokemon",
      label: "Provider quotas",
      description:
        "List the model providers this pi is configured for with each account's plan, login, and quota windows: used and limit with their unit, state (ok, low at 90%+, EXHAUSTED, unlimited), and reset time. Providers without a quota endpoint or whose query failed are listed with a note or error. Values can be cached; last known ones remain visible when stale: see each provider's fetchedAt, ageSeconds, stale, and nextRefreshAt. The top-level fetchedAt is the report assembly time.",
      parameters: Type.Object({
        include_models: Type.Optional(Type.Boolean({ description: "Also list each provider's latest available model generations with effort levels (default false)" })),
        include_older_models: Type.Optional(Type.Boolean({ description: "With include_models: the older generations too (default false)" })),
        include_quotas: Type.Optional(Type.Boolean({ description: "Include the quota windows (default true)" })),
        include_context: Type.Optional(Type.Boolean({ description: "Include the calling session's context size and usage (default true)" })),
      }),
      async execute(_toolCallId, params, _signal, _onUpdate, ctx) {
        try {
          const report = await service.report(authOf(ctx), TOOL_MAX_AGE_MS);
          const usage = params.include_context === false ? null : ctx.getContextUsage() ?? null;
          const body = toolReport(report, new Date(), {
            models: params.include_models === true ? modelsOf(ctx, params.include_older_models === true) : null,
            quotas: params.include_quotas !== false,
            context: usage,
          });
          return { content: [{ type: "text", text: JSON.stringify(body) }], details: {} };
        } catch (e) {
          return { content: [{ type: "text", text: `tokemon failed: ${(e as Error).message}` }], details: {}, isError: true };
        }
      },
    }),
  );

  // In place, replacing the editor, as /usage and /perf do. An overlay is a popup.
  const showView = async (ctx: ExtensionContext, controller: CustomViewToggle, toggle: boolean): Promise<void> => {
    if (ctx.mode !== "tui" || !ctx.hasUI) return;
    await controller[toggle ? "toggle" : "open"](ctx.ui, (tui, theme, _kb, done) =>
      new TokemonView({
        report: (maxAgeMs) => service.report(authOf(ctx), maxAgeMs),
        models: () => modelsOf(ctx, true),
        now: () => new Date(),
        rows: () => tui.terminal.rows,
        requestRender: () => tui.requestRender(),
        close: () => done(),
        style: tableStyle(theme),
        theme,
        refreshEveryMs: PANE_REFRESH_MS,
      }),
    );
  };

  pi.registerCommand("tokemon", {
    description: "Provider quotas and limits",
    handler: async (_args, ctx) => {
      if (ctx.mode !== "tui" || !ctx.hasUI) {
        try {
          const report = await service.report(authOf(ctx), TOOL_MAX_AGE_MS);
          const table = buildTable(report.results, new Date(), { showInvalid: false, width: null }, PLAIN_TABLE_STYLE);
          ctx.ui.notify([...table.lines, ...(table.caption ? [table.caption] : [])].join("\n"), "info");
        } catch (e) {
          ctx.ui.notify(`/tokemon: ${(e as Error).message}`, "error");
        }
        return;
      }
      await showView(ctx, view, false);
    },
  });

  // The /pony overview, when it is loaded, lists this entry; the command is the one registered above.
  providePonyEntry<ExtensionContext>(pi.events, {
    id: "quotas", title: "Quotas", glyph: OVERVIEW_GLYPH, order: PONY_ORDER.quotas,
    actions: [{ key: PONY_ENTER, label: "quotas", command: "tokemon" }],
    summary: () => quotaOverview(statusReport, new Date()),
  });
}
