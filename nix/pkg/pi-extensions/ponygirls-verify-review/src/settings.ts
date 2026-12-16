import { join } from "node:path";
import { CONFIG_DIR_NAME, getAgentDir, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import {
  FileProjectTogglePreferenceStore, FileTogglePreferenceStore, SharedScopedToggleConfiguration,
  ScopedSettingsController, scopedBooleanField, type ToggleDefaults,
} from "@ponygirls/pi-settings";
import { PONY_ENTER, PONY_ORDER, ScopedSettingsView, cutText, providePonyEntry, type UiState } from "@ponygirls/pi-ui";
import { supported, TOOL } from "./plan.ts";

const COMMAND = "verify-review";
const TITLE = "Verify & review";
const FILENAME = "verify-review.json";
const DEFAULT_ENABLED = true;
export interface RunStatus { text: string; state: UiState }

export function preferences(pi: ExtensionAPI): SharedScopedToggleConfiguration {
  return new SharedScopedToggleConfiguration(pi, {
    defaultEnabled: DEFAULT_ENABLED, filename: FILENAME, projectDirectory: CONFIG_DIR_NAME,
    customType: "ponygirls.verify-review.setting", global: new FileTogglePreferenceStore(join(getAgentDir(), FILENAME), DEFAULT_ENABLED),
    projectStore: path => new FileProjectTogglePreferenceStore(path),
  });
}

export function registerSettings(pi: ExtensionAPI, configuration: SharedScopedToggleConfiguration,
  refresh: (ctx: ExtensionContext) => void, recent: () => RunStatus | undefined): void {
  let pane = new ScopedSettingsView("fullscreen");
  const reset = () => { pane.dispose(); pane = new ScopedSettingsView("fullscreen"); };
  pi.on("session_start", reset);
  pi.on("session_tree", reset);
  pi.on("session_shutdown", () => pane.dispose());
  pi.registerCommand(COMMAND, {
    description: "Configure bundled verification and review",
    handler: async (args, ctx) => {
      if (args.trim() !== "" && args.trim() !== "settings") {
        ctx.ui.notify(`Usage: /${COMMAND} settings`, "warning");
        return;
      }
      await pane.show(ctx, () => new ScopedSettingsController<ToggleDefaults>({
        fields: { enabled: scopedBooleanField(TITLE, "Offer verify_review on Sol and Fable. The author still decides what to submit.") },
        order: ["enabled"], inactive: () => "",
        adapter: {
          read: () => configuration.read(ctx),
          apply: (scope, changes, signal) => {
            if (changes.length !== 1) throw new Error("Expected one setting change");
            const change = changes[0];
            configuration.apply(ctx, scope, change.op === "inherit" ? null : change.value, signal);
          },
          applied: () => refresh(ctx),
        },
      }), { title: `${TITLE} settings` });
    },
  });
  providePonyEntry<ExtensionContext>(pi.events, {
    id: COMMAND, title: TITLE, glyph: "✓", order: PONY_ORDER.verifyReview,
    actions: [{ key: PONY_ENTER, label: "settings", command: `${COMMAND} settings` }],
    summary: ctx => {
      const config = configuration.read(ctx);
      const enabled = config.values.enabled;
      const active = pi.getActiveTools();
      const reason = !supported(ctx.model) ? "other model" : !active.includes("bash") ? "no Bash" : !active.includes(TOOL) ? "tool inactive" : "";
      const last = recent();
      const state: UiState = !enabled || reason ? "settled" : last?.state ?? "ok";
      return {
        state: { text: `${enabled ? "on" : "off"} · ${enabled && reason ? reason : config.sources.enabled}`, state },
        facts: [[{ label: "Model", value: [{ text: cutText(ctx.model?.id ?? "none", 80) }] },
          { label: "Last run", value: [last ?? { text: "none this session" }] }]],
      };
    },
  });
}
