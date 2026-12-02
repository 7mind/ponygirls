import { stripTerminalSequences, wrapTextWithAnsi } from "@earendil-works/pi-tui";
import { HINT, MARKER_WIDTH, ReadOnlyBodyPager, formatCount, frameRule, frameTitle, keyHints, operatorDisplay, type BodyPagerHost, type PanelParts, type UiTheme } from "@ponygirls/pi-ui";
import { sanitizeDisplay } from "./display.ts";
import type { AgentToolEntry, AgentToolsView } from "./supervisor.ts";

const LABEL_WIDTH = "Disabled".length + 2;
const MIN_VALUE_WIDTH = 16;
const BASIS_LABEL: Readonly<Record<AgentToolsView["basis"], string>> = { worker: "Worker loadout", configured: "Configured · no initialized worker", closed: "Closed" };
function indent(width: number): string {
  return width > MARKER_WIDTH ? " ".repeat(MARKER_WIDTH) : "";
}

function indentedLines(text: string, width: number): string[] {
  const gutter = indent(width);
  return wrapTextWithAnsi(text, width - gutter.length).map((line) => `${gutter}${line}`);
}

interface ToolsPaneOptions extends BodyPagerHost {
  inspect(): AgentToolsView;
  theme: UiTheme;
}

export class AgentToolsPane extends ReadOnlyBodyPager<ToolsPaneOptions> {
  private snapshot: AgentToolsView;

  constructor(options: ToolsPaneOptions) {
    super(options);
    this.snapshot = options.inspect();
  }

  refresh(): void {
    this.snapshot = this.options.inspect();
  }

  private entryLines(entry: AgentToolEntry, width: number): string[] {
    const t = this.options.theme;
    const label = entry.enabled ? "Enabled" : "Disabled";
    const state = t.fg(entry.enabled ? "success" : "muted", label);
    const name = /^[A-Za-z0-9_.-]+$/.test(entry.name) ? entry.name : operatorDisplay(entry.name);
    const value = !entry.enabled && entry.reason !== null ? `${name}${t.fg("muted", `  — ${entry.reason}`)}` : name;
    const gutter = indent(width);
    const valueWidth = width - gutter.length - LABEL_WIDTH;
    if (valueWidth < MIN_VALUE_WIDTH) return [...indentedLines(state, width), ...indentedLines(value, width)];
    const gap = " ".repeat(LABEL_WIDTH - label.length);
    const hanging = `${gutter}${" ".repeat(LABEL_WIDTH)}`;
    return wrapTextWithAnsi(value, valueWidth).map((line, i) => i === 0 ? `${gutter}${state}${gap}${line}` : `${hanging}${line}`);
  }

  protected override renderParts(width: number): PanelParts {
    const t = this.options.theme;
    const { path, basis, entries } = this.snapshot;
    const enabled = entries.filter((entry) => entry.enabled);
    const disabled = entries.filter((entry) => !entry.enabled);
    const summary = `${t.fg("success", `${formatCount(enabled.length)} enabled`)} · ${t.fg("muted", `${formatCount(disabled.length)} disabled`)} · ${BASIS_LABEL[basis]}`;
    const identity = sanitizeDisplay(path);
    const title = frameTitle(t, width, { title: "Tools", meta: identity }, "none").line;
    const fullPath = stripTerminalSequences(title).includes(identity) ? [] : [...indentedLines(identity, width), ""];
    return {
      header: [title, ...indentedLines(summary, width), ""],
      body: [...fullPath, ...enabled.flatMap((entry) => this.entryLines(entry, width)), ...disabled.flatMap((entry) => this.entryLines(entry, width))],
      footer: [frameRule(t, width), ...keyHints(t, width, [HINT.scroll, HINT.page, HINT.back]).lines],
    };
  }
}
