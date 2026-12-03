/**
 * The compaction defaults file Home Manager writes into the agent directory, and the rule that
 * turns one of its thresholds into a compaction reserve.
 *
 * Two readers in two processes use this module: ponygirls-compaction (its managed layer) and
 * ponygirls-subagents (what a worker is given of the parent's settings). It has no imports, so
 * each reader reads the file with its own means and decodes the parsed content here.
 */

export const COMPACTION_DEFAULTS_FILENAME = "compaction-defaults.json";

/** Pi's built-in compaction reserve: Pi compacts above the window less the reserve. */
export const PI_DEFAULT_RESERVE_TOKENS = 16384;

function record(value: unknown, what: string): Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error(`Expected ${what} as an object`);
  return value as Record<string, unknown>;
}

/**
 * The file's parsed content: `{ "version": 1, "compactAtTokens": { "<model id>": 750000 } }`,
 * thresholds in tokens by model id. Throws on anything else.
 */
export function decodeCompactionDefaults(raw: unknown): Readonly<Record<string, number>> {
  const value = record(raw, "the file's content");
  for (const key of Object.keys(value)) if (key !== "version" && key !== "compactAtTokens") throw new Error(`Unknown field: ${key}`);
  if (value.version !== 1) throw new Error("Expected version 1");
  const result: Record<string, number> = {};
  for (const [model, tokens] of Object.entries(record(value.compactAtTokens, "compactAtTokens"))) {
    if (model === "" || typeof tokens !== "number" || !Number.isSafeInteger(tokens) || tokens < 1) {
      throw new Error(`Expected compactAtTokens["${model}"] as a positive whole number of tokens`);
    }
    result[model] = tokens;
  }
  return result;
}

/** The file's threshold for a model id, or undefined when it has none. */
export function thresholdFor(defaults: Readonly<Record<string, number>>, modelId: string): number | undefined {
  return Object.hasOwn(defaults, modelId) ? defaults[modelId] : undefined;
}

/** A context window is known when it is a finite number above zero. */
export function windowKnown(contextWindow: number): boolean {
  return Number.isFinite(contextWindow) && contextWindow > 0;
}

/** A token threshold applies to a model when the window holds it with Pi's built-in reserve left over. */
export function windowHolds(contextWindow: number, tokens: number): boolean {
  return tokens <= contextWindow - PI_DEFAULT_RESERVE_TOKENS;
}

/**
 * The reserve that makes Pi compact at `tokens` on a window: the window less the threshold.
 * Null when the threshold does not apply: the window is unknown or cannot hold it.
 */
export function reserveForThreshold(contextWindow: number, tokens: number): number | null {
  return windowKnown(contextWindow) && windowHolds(contextWindow, tokens) ? contextWindow - tokens : null;
}
