import { resolve } from "node:path";
import type { Api, Model } from "@earendil-works/pi-ai";
import { getAgentDir, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { ScopedSettingsController, type ScopedSettingFields } from "@ponygirls/pi-settings";
import { PONY_ENTER, PONY_ORDER, ScopedSettingsView, providePonyEntry, type PonySummary } from "@ponygirls/pi-ui";
import { PROMPT_CACHE_PREFERENCE, type PromptCachePreferenceRequest } from "../prompt-cache-preference.ts";
import { cacheControl, controlLabel, NO_RETENTION_CONTROL, providerControl, type ProviderControl } from "./capabilities.ts";
import { PREFERENCE_FILE, SESSION_SETTING, PromptCachePreferences, decodeRetention, filePreferences, type ProviderPreferences, type Retention } from "./settings.ts";

const COMMAND = "prompt-cache";
const VIRTUAL_MODEL_API = "pi-virtual";
const LONG = "Long";
const SHORT = "Provider default";
const CLOSED = { session: NO_RETENTION_CONTROL, project: NO_RETENTION_CONTROL, global: NO_RETENTION_CONTROL } as const;

interface ProviderRow {
  readonly id: string;
  readonly name: string;
  readonly control: ProviderControl;
}

function availableProviders(ctx: ExtensionContext): ProviderRow[] {
  const groups = new Map<string, Model<Api>[]>();
  const models = [...ctx.modelRegistry.getAvailable()];
  const selected = ctx.model;
  if (selected !== undefined && !models.some(model => model.provider === selected.provider && model.id === selected.id)) models.push(selected);
  for (const model of models) {
    if (model.api === VIRTUAL_MODEL_API) continue;
    const group = groups.get(model.provider);
    if (group === undefined) groups.set(model.provider, [model]);
    else group.push(model);
  }
  return Array.from(groups, ([id, group]) => ({ id, name: ctx.modelRegistry.getProviderDisplayName(id), control: providerControl(group) }))
    .sort((left, right) => left.name.localeCompare(right.name) || left.id.localeCompare(right.id));
}

function label(retention: Retention): string { return retention === "long" ? LONG : SHORT; }

function controller(ctx: ExtensionContext, rows: readonly ProviderRow[], preferences: PromptCachePreferences): ScopedSettingsController<ProviderPreferences> {
  const order = rows.map(row => row.id);
  const fields: ScopedSettingFields<ProviderPreferences> = Object.fromEntries(rows.map(row => [row.id, {
    kind: "value",
    label: row.name,
    description: `${row.id}: ${controlLabel(row.control)}.`,
    ...(row.control === "unsupported" ? { closed: CLOSED } : {}),
    decode: decodeRetention,
    equals: (left, right) => left === right,
    format: (value) => row.control === "unsupported" ? "Not supported" : value === "long" ? LONG : "Default",
    edit: async ({ signal }) => {
      const answer = await ctx.ui.select(`Prompt cache · ${row.name}`, [LONG, SHORT], { signal });
      if (answer === undefined || signal.aborted) return { kind: "cancel" };
      if (answer !== LONG && answer !== SHORT) throw new Error("Unrecognized prompt-cache choice");
      return { kind: "set", value: answer === LONG ? "long" : "short" };
    },
  } satisfies ScopedSettingFields<ProviderPreferences>[string]]));
  return new ScopedSettingsController({
    fields, order,
    inactive: id => {
      const control = rows.find(row => row.id === id)?.control;
      return control === "mixed" || control === "unknown" ? controlLabel(control) : "";
    },
    adapter: {
      read: () => preferences.snapshot(ctx, order),
      apply: (scope, changes, signal) => {
        const current = new Map(availableProviders(ctx).map(row => [row.id, row.control]));
        for (const change of changes) {
          const control = current.get(change.key);
          if (control === undefined || control === "unsupported") throw new Error(`Retention cannot be changed for ${change.key}`);
        }
        preferences.apply(ctx, scope, changes, signal);
      },
      applied() {},
    },
  });
}

function overview(ctx: ExtensionContext, preferences: PromptCachePreferences): PonySummary {
  const model = ctx.model;
  if (model === undefined) return { state: { text: "no model selected", state: "settled" }, facts: [] };
  if (model.api === VIRTUAL_MODEL_API) return {
    state: { text: "follows routed model", state: "settled" },
    facts: [[{ label: "Next request", value: [{ text: "Uses the routed provider's preference" }] }]],
  };
  const effective = preferences.effective(ctx, model.provider);
  const control = cacheControl(model);
  const next = control === "unsupported" || control === "unknown" ? controlLabel(control)
    : effective.value === "long" ? `requests ${control}` : "provider default";
  const state = control === "unsupported" || control === "unknown" ? "settled" : "ok";
  return {
    state: { state, text: control === "unsupported" ? "no retention control" : `${label(effective.value).toLowerCase()} · ${effective.origin}` },
    facts: [[{ label: "Next request", value: [{ text: ctx.modelRegistry.getProviderDisplayName(model.provider) }, { text: next }] }]],
  };
}

export default function promptCacheExtension(pi: ExtensionAPI): void {
  const env = process.env["PI_CACHE_RETENTION"];
  const preferences = new PromptCachePreferences(filePreferences, resolve(getAgentDir(), PREFERENCE_FILE), env === undefined ? undefined : env === "long" ? "long" : "short", entry => pi.appendEntry(SESSION_SETTING, entry));
  let pane = new ScopedSettingsView("fullscreen");
  const reset = () => { pane.dispose(); pane = new ScopedSettingsView("fullscreen"); };
  pi.on("session_start", reset);
  pi.on("session_tree", reset);
  pi.on("session_shutdown", () => pane.dispose());

  pi.on("prompt_cache_retention", (event, ctx) => {
    if (cacheControl(event.model) === "unsupported") return;
    const cacheRetention = preferences.request(ctx, event.model.provider);
    if (cacheRetention !== undefined) return { cacheRetention };
  });
  pi.events.on(PROMPT_CACHE_PREFERENCE, value => {
    const request = value as PromptCachePreferenceRequest;
    request.answer(preferences.request(request.context, request.provider));
  });

  pi.registerCommand(COMMAND, {
    description: "Configure prompt-cache retention by provider",
    handler: async (_args, ctx) => {
      const rows = availableProviders(ctx);
      if (rows.length === 0) {
        ctx.ui.notify("No model providers are available in this session.", "info");
        return;
      }
      await pane.show(ctx, () => controller(ctx, rows, preferences), { title: "Prompt cache settings" });
    },
  });
  providePonyEntry<ExtensionContext>(pi.events, {
    id: COMMAND, title: "Prompt cache", glyph: "⏳", order: PONY_ORDER.promptCache,
    actions: [{ key: PONY_ENTER, label: "settings", command: COMMAND }],
    summary: ctx => overview(ctx, preferences),
  });
}
