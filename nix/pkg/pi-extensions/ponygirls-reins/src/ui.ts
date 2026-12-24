import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { matchesKey, TruncatedText, visibleWidth } from "@earendil-works/pi-tui";
import { ScopedSettingsController } from "@ponygirls/pi-settings";
import { completeArgument, CustomViewToggle, FactsView, frameRule, frameTitle, HINT, keyHints, PONY_ENTER, PONY_ORDER,
  providePonyEntry, ScopedSettingsView, type PanelParts, type PonySummary } from "@ponygirls/pi-ui";
import { ACTIVITY_ENTRY, actionLabel, readAction } from "./activity.ts";
import { GLYPH } from "./badge.ts";
import { TIMING, type Clock } from "./bridge.ts";
import { FIELDS, KEYS, permission, type Access, type ReinsSettings } from "./settings.ts";
import { presentation, type Reading } from "./status.ts";

const COMMAND = "reins";
const TITLE = "Reins";
const SETTINGS = "settings";

export interface ViewContext {
  readonly sessionId: string;
  readonly server: string | null;
  readonly clock: Clock;
  readonly settings: Pick<ReinsSettings, "apply" | "read">;
  current(): boolean;
  refresh(): void;
  reading(): Reading;
}

export class ReinsView {
  private readonly context: ViewContext;
  private readonly status = new CustomViewToggle("fullscreen");
  private readonly settings = new ScopedSettingsView("fullscreen");

  constructor(context: ViewContext) { this.context = context; }

  get sessionId(): string { return this.context.sessionId; }
  current(): boolean { return !this.status.isDisposed && this.context.current(); }
  overview(): PonySummary { return presentation(this.context.reading()).overview; }

  dispose(): void {
    this.status.dispose();
    this.settings.dispose();
  }

  private controller(): ScopedSettingsController<Access> {
    const context = this.context;
    const controller: ScopedSettingsController<Access> = new ScopedSettingsController<Access>({
      fields: FIELDS, order: KEYS,
      inactive: (key, values): string => {
        if (!values[key]) return "";
        if (permission(controller.preview(), key).blocked) return "Global access is blocked in this untrusted project. Set this session to on to allow it.";
        return context.server === null ? "Set PI_REINS_URL and PI_REINS_TOKEN_FILE before starting Pi." : "";
      },
      adapter: {
        read: () => context.settings.read(),
        apply: (scope, changes, signal) => context.settings.apply(scope, changes, signal),
        applied: () => context.refresh(),
      },
    });
    return controller;
  }

  async show(ctx: ExtensionContext, settings: boolean): Promise<void> {
    let edit = settings;
    if (!edit) await this.status.open(ctx.ui, (tui, theme, keys, done) => {
      const read = () => presentation(this.context.reading()).status;
      let snapshot = read();
      const narrow = (width: number) => visibleWidth(`── ${TITLE} ── ${snapshot.state.text} ──`) > width;
      const view = new class extends FactsView {
        protected override renderParts(width: number): PanelParts {
          const hints = keyHints(theme, width, [HINT.scroll, { key: "s", action: SETTINGS }, HINT.close]);
          const { header, body } = super.renderParts(width);
          return { header: narrow(width) ? [frameTitle(theme, width, { title: TITLE }, "none").line] : header,
            body, footer: [frameRule(theme, width), ...hints.lines] };
        }
        protected override handleBodyInput(data: string): void {
          if (matchesKey(data, "s")) { edit = true; done(); }
          else super.handleBodyInput(data);
        }
      }({ title: TITLE, get state() { return snapshot.state; }, details: null,
        facts: width => narrow(width) ? [[{ label: "State", value: [snapshot.state] }], ...snapshot.facts] : snapshot.facts,
        theme, keys, rows: () => tui.terminal.rows, requestRender: () => tui.requestRender(), close: done });
      const dispose = this.context.clock.every(TIMING.pollMs, () => {
        if (!this.current()) { done(); return; }
        snapshot = read();
        view.invalidate();
        tui.requestRender();
      });
      return Object.assign(view, { dispose });
    });
    if (edit && this.current()) await this.settings.show(ctx, () => this.controller(), { title: TITLE });
  }
}

export function registerUI(pi: ExtensionAPI, active: () => ReinsView | undefined): void {
  pi.registerEntryRenderer(ACTIVITY_ENTRY, (entry, { expanded }, theme) => {
    const view = active();
    if (!view?.current()) return undefined;
    const action = readAction(entry.data, view.sessionId);
    if (!action) return undefined;
    const timestamp = expanded ? action.at : `${action.at.slice(11, 16)} UTC`;
    return new TruncatedText(theme.fg("accent", "← Reins") + theme.fg("muted", ` · ${actionLabel(action)} from a browser`) +
      theme.fg("dim", ` · ${timestamp}`), 0, 0);
  });
  pi.registerCommand(COMMAND, {
    description: "Check remote access to this session and its inbox",
    getArgumentCompletions: prefix => completeArgument(prefix, previous => previous.length === 0
      ? [{ token: SETTINGS, label: SETTINGS, description: "Configure remote access", continues: false }] : null),
    handler: async (args, ctx) => {
      const command = args.trim();
      if (command !== "" && command !== SETTINGS) { ctx.ui.notify("Usage: /reins or /reins settings", "warning"); return; }
      const view = active();
      if (!view?.current()) { ctx.ui.notify("Reins requires an interactive Pi session.", "warning"); return; }
      await view.show(ctx, command === SETTINGS);
    },
  });
  providePonyEntry<ExtensionContext>(pi.events, {
    id: COMMAND, title: TITLE, glyph: GLYPH, order: PONY_ORDER.reins,
    actions: [{ key: PONY_ENTER, label: "status", command: COMMAND }, { key: "s", label: SETTINGS, command: `${COMMAND} ${SETTINGS}` }],
    summary: () => active()?.overview() ?? { state: { text: "off · not interactive", state: "settled" }, facts: [] },
  });
}
