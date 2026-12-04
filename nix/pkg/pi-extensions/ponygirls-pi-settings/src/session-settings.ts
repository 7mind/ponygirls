import type { SessionEntry } from "@earendil-works/pi-coding-agent";

/** The newest record of `customType` that belongs to this session, or null when `entries` hold none. */
export function findSessionSetting<T>(entries: readonly SessionEntry[], sessionId: string, customType: string, validate: (value: object) => T): { value: T } | null {
  // Session settings span branches; copied records must not configure a different session ID.
  for (let i = entries.length - 1; i >= 0; i--) {
    const entry = entries[i];
    if (entry.type !== "custom" || entry.customType !== customType) continue;
    const value: unknown = entry.data;
    if (typeof value !== "object" || value === null || Array.isArray(value) ||
        !("sessionId" in value) || typeof value.sessionId !== "string") {
      throw new Error("Invalid session setting: missing sessionId");
    }
    if (value.sessionId !== sessionId) continue;
    if (!("version" in value) || value.version !== 1) throw new Error("Invalid session setting: expected version 1");
    return { value: validate(value) };
  }
  return null;
}

export function sessionSetting<T>(entries: readonly SessionEntry[], sessionId: string, customType: string, validate: (value: object) => T): T | null {
  const found = findSessionSetting(entries, sessionId, customType, validate);
  return found === null ? null : found.value;
}

/** Validator of the `enabled` record: true, false, or null for an explicit inherit. */
export function enabledSetting(value: object): boolean | null {
  if (!("enabled" in value) || (value.enabled !== null && typeof value.enabled !== "boolean")) {
    throw new Error("Invalid session setting: expected enabled:boolean|null");
  }
  return value.enabled;
}

export function sessionEnabled(entries: readonly SessionEntry[], sessionId: string, customType: string): boolean | null {
  return sessionSetting(entries, sessionId, customType, enabledSetting);
}

export function sessionEnabledData(sessionId: string, enabled: boolean | null): { version: 1; sessionId: string; enabled: boolean | null } {
  return { version: 1, sessionId, enabled };
}
