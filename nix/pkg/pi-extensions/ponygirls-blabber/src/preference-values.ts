import { DEFAULT_WAKE, WAKE_MODES, type WakeMode } from "./policy.ts";

export type AcceptMode = "room" | "own";
export const ACCEPT_MODES: readonly AcceptMode[] = ["room", "own"];
export const DEFAULT_ACCEPT: AcceptMode = "room";
export type ModelWakeLimit = "disabled" | "dm" | "all";
export const MODEL_WAKE_LIMITS: readonly ModelWakeLimit[] = ["disabled", "dm", "all"];

export interface RoomPreferences {
  wake: WakeMode;
  accept: AcceptMode;
}

export type RoomOverrides = Partial<RoomPreferences>;
export type FileOverrides = RoomOverrides & { autoJoin?: boolean };

export interface BlabberPreferencesValues extends RoomPreferences {
  modelLimit: ModelWakeLimit;
  autoJoin: boolean;
}

export type SessionPreferences = Partial<Omit<BlabberPreferencesValues, "autoJoin">>;

export const DEFAULT_PREFERENCES: Readonly<BlabberPreferencesValues> = { wake: DEFAULT_WAKE, accept: DEFAULT_ACCEPT, modelLimit: "disabled", autoJoin: false };

export function choose<T extends string>(choices: readonly T[], value: unknown, name: string): T {
  const found = choices.find((entry) => entry === value);
  if (found === undefined) throw new Error(`Invalid ${name}`);
  return found;
}

export function decodeRoomOverrides(value: unknown): RoomOverrides {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error("Expected a Blabber preferences object");
  const result: RoomOverrides = {};
  for (const [key, raw] of Object.entries(value)) {
    if (key === "wake") result.wake = choose(WAKE_MODES, raw, "wake mode");
    else if (key === "accept") result.accept = choose(ACCEPT_MODES, raw, "accept mode");
    else throw new Error("Unexpected Blabber preference");
  }
  return result;
}

export function resolveRoomPreferences(global: RoomOverrides, project: RoomOverrides, session: RoomOverrides): RoomPreferences {
  return { wake: session.wake ?? project.wake ?? global.wake ?? DEFAULT_WAKE,
    accept: session.accept ?? project.accept ?? global.accept ?? DEFAULT_ACCEPT };
}

export function modelWakeAllowed(limit: ModelWakeLimit | undefined, requested: WakeMode): boolean {
  return limit === "all" || (limit === "dm" && requested !== "all");
}
