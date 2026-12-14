import { ARCHIVE_TYPE } from "../src/archive.ts";
import { DEFAULT_PREFERENCES, validatePreferences, validateOverrides, validateThresholds } from "../src/preferences.ts";

export class MemoryPreferences {
  path = "memory:context-archive";
  defaults = { ...DEFAULT_PREFERENCES };
  failure = null;
  overrides = {};
  readOverrides() { this.read(); return structuredClone(this.overrides); }
  updateOverrides(change) { this.writeOverrides(change(this.readOverrides())); }
  writeOverrides(value) { if (this.failure !== null) throw new Error(this.failure); this.overrides = validateOverrides(value); this.defaults = { enabled: this.overrides.enabled === undefined ? DEFAULT_PREFERENCES.enabled : this.overrides.enabled, ...(this.overrides.thresholds === undefined ? validateThresholds(DEFAULT_PREFERENCES) : this.overrides.thresholds) }; }
  read() { if (this.failure !== null) throw new Error(this.failure); return structuredClone(this.defaults); }
  write(defaults) { if (this.failure !== null) throw new Error(this.failure); this.defaults = validatePreferences(defaults); this.overrides = { enabled: this.defaults.enabled, thresholds: validateThresholds(this.defaults) }; }
}

/** Pi's event bus between extensions, for a hand-made `pi`: every listener of a channel hears what is emitted on it. */
export function eventBus() {
  const listeners = new Map();
  return {
    on: (channel, handler) => { listeners.set(channel, [...(listeners.get(channel) ?? []), handler]); return () => {}; },
    emit: (channel, data) => { for (const handler of listeners.get(channel) ?? []) handler(data); },
  };
}

/** The value, frozen with all it holds: a write to any of it throws. */
export function frozen(value) {
  if (typeof value !== "object" || value === null || Object.isFrozen(value)) return value;
  Object.freeze(value);
  for (const part of Object.values(value)) frozen(part);
  return value;
}

export const usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };
export function assistant(content, overrides = {}) {
  return { role: "assistant", content, api: "openai-completions", provider: "fixture", model: "fixture", usage, stopReason: content.some((p) => p.type === "toolCall") ? "toolUse" : "stop", timestamp: 1, ...overrides };
}
export function apply(manager, drafts) {
  for (const draft of drafts) {
    if (draft.type === "custom") manager.appendCustomEntry(draft.customType, draft.data);
    else if (draft.type === "context_edit") manager.appendContextEdit(draft.targetId, draft.replacement);
    else throw new Error(`Unexpected draft ${draft.type}`);
  }
}
export function productionHistory(manager) {
  manager.appendMessage({ role: "user", content: "Preserve authorization: only local fixture edits allowed.", timestamp: 1 });
  const input = manager.appendMessage(assistant([{ type: "toolCall", id: "old-call", name: "bash", arguments: { command: "# Historical invocation\n" + "s".repeat(100000) } }]));
  const output = manager.appendMessage({ role: "toolResult", toolCallId: "old-call", toolName: "bash", content: [{ type: "text", text: "OLD_OBSERVATION=17\n" + "o".repeat(100000) }], isError: false, timestamp: 2 });
  for (let i = 0; i < 7; i++) manager.appendMessage(assistant([{ type: "text", text: `Recent working state ${i}\n` + "t".repeat(12000) }], { timestamp: 3 + i }));
  return { input, output };
}

export const LARGE_PAYLOAD_CHARS = 20000;
/** One bash call and its large result; the command is large too when `commandChars` says so. */
export function toolGroup(manager, name, commandChars) {
  const input = manager.appendMessage(assistant([{ type: "toolCall", id: name, name: "bash", arguments: { command: `echo ${name} #` + "c".repeat(commandChars) } }]));
  const output = manager.appendMessage({ role: "toolResult", toolCallId: name, toolName: "bash", content: [{ type: "text", text: `${name} said\n` + "o".repeat(LARGE_PAYLOAD_CHARS) }], isError: false, timestamp: 2 });
  return { input, output };
}
export function recentTurns(manager) {
  for (let i = 0; i < 7; i++) manager.appendMessage(assistant([{ type: "text", text: `recent ${i}\n` + "t".repeat(12000) }]));
}
export const manifests = (entries) => entries.filter((entry) => entry.type === "custom" && entry.customType === ARCHIVE_TYPE);
