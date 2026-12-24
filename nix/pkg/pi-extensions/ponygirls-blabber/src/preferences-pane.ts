import type { ExtensionCommandContext } from "@earendil-works/pi-coding-agent";
import { scopedBooleanField, ScopedSettingsController, type ScopedSettingChange, type ScopedSettingFields, type ScopedSettingsScope, type ScopedSettingsSnapshot } from "@ponygirls/pi-settings";
import type { ScopedSettingsView } from "@ponygirls/pi-ui";
import { choose, type BlabberPreferencesValues, type RoomPreferences } from "./preference-values.ts";
import type { WakeMode } from "./policy.ts";

export const PREFERENCE_ORDER = ["wake", "accept", "modelLimit", "autoJoin"] as const;

export function preferenceFields(ctx: Pick<ExtensionCommandContext, "ui">): ScopedSettingFields<BlabberPreferencesValues> {
  function choice<const T extends string>(label: string, description: string, rows: ReadonlyArray<readonly [T, string]>) {
    const values = rows.map(([key]) => key);
    function format(value: T): string { return rows.find(([key]) => key === value)?.[1] ?? value; }
    return {
      kind: "value" as const, label, description,
      decode: (value: unknown) => choose(values, value, label),
      equals: (left: T, right: T) => left === right,
      format,
      async edit({ signal }: { signal: AbortSignal }) {
        const selected = await ctx.ui.select(label, values.map(format), { signal });
        const found = values.find((value) => format(value) === selected);
        return found === undefined ? { kind: "cancel" as const } : { kind: "set" as const, value: found };
      },
    };
  }
  return {
    wake: choice("Wake on", "Which messages may start a turn. Does not replay earlier messages.",
      [["off", "No messages"], ["dm", "Direct messages"], ["all", "Room and direct"]]),
    accept: choice("Accept from", "Whose messages this session accepts.", [["room", "Room members"], ["own", "Own account"]]),
    autoJoin: { ...scopedBooleanField("Auto-join", "New sessions only, in trusted projects. Example room: pavel-flakes (account + project folder)."),
      closed: { session: "Set this in Project or Global. It does not join or move this session." } },
    modelLimit: { ...choice("Model wake control", "Off by default. Allow changes in this session only, up to your selected limit.",
      [["disabled", "Off"], ["dm", "Up to direct messages"], ["all", "Up to room and direct"]]),
      closed: { global: "The model can change wake only after the user opts in for this session.",
        project: "This permission is set in Session, not by project settings." } },
  };
}

export interface PreferencesSnapshot extends ScopedSettingsSnapshot<BlabberPreferencesValues> {
  readonly unavailable: readonly string[];
}

export async function showPreferences(view: ScopedSettingsView, ctx: ExtensionCommandContext,
  read: () => PreferencesSnapshot,
  apply: (scope: ScopedSettingsScope, target: string, changes: readonly ScopedSettingChange<BlabberPreferencesValues>[], signal: AbortSignal) => Promise<void>,
  active: () => RoomPreferences & { modelWake: WakeMode | null }): Promise<void> {
  const fields = preferenceFields(ctx);
  await view.show(ctx, () => {
    let saved: PreferencesSnapshot;
    return new ScopedSettingsController<BlabberPreferencesValues>({
      fields, order: PREFERENCE_ORDER,
      inactive: (key, configured) => {
        const live = active();
        const notes: string[] = [];
        if (key === "wake" && live.modelWake !== null) notes.push(`Model’s temporary wake: ${fields.wake.format(live.wake)}.`);
        else if (key === "wake" && live.wake !== configured.wake) notes.push(`Current session: ${fields.wake.format(live.wake)}. Defaults apply on next start or join.`);
        else if (key === "accept" && live.accept !== configured.accept) notes.push(`Current session: ${fields.accept.format(live.accept)}. Defaults apply on next start or join.`);
        if (key !== "modelLimit" && saved.unavailable.length > 0) {
          notes.push(`Could not read ${saved.unavailable.join(" and ")}. Only readable defaults are shown.`);
        }
        return notes.join(" ");
      },
      adapter: {
        read: () => (saved = read()),
        // The controller refreshed and checked this target. Capture it before queuing the write.
        apply: (scope, changes, signal) => apply(scope, saved.targets[scope], changes, signal),
        applied: () => {},
      },
    });
  }, { title: "Blabber settings" });
}
