/**
 * How long a model's wait may last before the provider's prompt cache of its conversation is gone.
 *
 * A provider keeps a cache entry for a fixed time from the start of the request that last read or wrote it. The
 * request after a wait that outlasts it writes the whole prompt to the cache again. On the governing sessions of
 * 16 November to 7 December 2026, requests that followed a `wait_agent` result more than five minutes after the
 * request before wrote 17% of all cache-write tokens; the tool waits at most five minutes, so the request that
 * called it had only to take a few seconds.
 */

import type { CacheRetention } from "@earendil-works/pi-ai";

export interface PromptCacheRequest {
  readonly startedAt: number;
  /** The option used by this request, not the current setting. Undefined leaves the provider default in force. */
  readonly cacheRetention: CacheRetention | undefined;
}

/** Anthropic's default lifetime of a cache entry. */
export const PROMPT_CACHE_LIFETIME_MS = 5 * 60_000;
/** The Anthropic lifetime requested by long retention, used for the wait heuristic. */
export const LONG_PROMPT_CACHE_LIFETIME_MS = 60 * 60_000;
/**
 * What is kept of the lifetime for the caller to start its next request after a wait returns: tool results,
 * boundary handlers, the context and the upload. Measured between a `wait_agent` result and the next request of
 * a governing session: 0.2 s at the median, 2.1 s at most (1,329 waits).
 */
export const PROMPT_CACHE_MARGIN_MS = 20_000;

/**
 * How long after the start of one provider request the next must start to find the prompt cache, by the value of
 * `PI_CACHE_RETENTION` in the environment of the process that sends the requests.
 */
export function promptCacheWindowMs(retention: string | undefined): number {
  return (retention === "long" ? LONG_PROMPT_CACHE_LIFETIME_MS : PROMPT_CACHE_LIFETIME_MS) - PROMPT_CACHE_MARGIN_MS;
}

/**
 * The time a wait may take for the request after it to start within the caller's cache window.
 * `requestStartedAt` is the start of the caller's latest provider request, null when none is known. A window that
 * has passed cannot be kept, so the wait then lasts as asked.
 */
export function cacheSafeWaitMs(askedMs: number, requestStartedAt: number | null, now: number, windowMs: number): number {
  if (requestStartedAt === null) return askedMs;
  const left = requestStartedAt + windowMs - now;
  return left <= 0 ? askedMs : Math.min(askedMs, left);
}
