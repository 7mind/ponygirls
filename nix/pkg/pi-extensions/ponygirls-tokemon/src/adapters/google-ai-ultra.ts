/**
 * Google AI Ultra plan pooled monthly allowance, ported from tokemon's
 * GoogleAiUltraQuota.
 *
 * Schema pinned against a live response (2026-12-14):
 *
 *     GET https://generativelanguage.googleapis.com/v1alpha:getUsagePerUserQuota
 *         Authorization: Bearer <access_token>, Accept: application/json
 *         {remainingPercentage: 0..100, resetTime?: "<RFC3339>",
 *          modelUsages?: [{modelId: "<id>", usedPercentage: 0..100}, ...]}
 *
 *     GET https://openidconnect.googleapis.com/v1/userinfo
 *         Authorization: Bearer <access_token>, Accept: application/json
 *         {sub, email?, name?, ...}
 *
 * `usesAccessToken` is true so pi resolves and DPoP-refreshes the OAuth access
 * token before the quota check; quota and userinfo requests use plain Bearer
 * auth without DPoP.
 */

import { bearer, getJson, TransportError, type Http } from "../http.ts";
import { QuotaFetchError, quotaWindow, type Credential, type QuotaAdapter, type QuotaSnapshot } from "../quota.ts";
import { isObject, optionalString, parseDate, requireObject, topLevelKeys } from "../values.ts";

export const GOOGLE_AI_ULTRA_USAGE_URL = "https://generativelanguage.googleapis.com/v1alpha:getUsagePerUserQuota";
export const GOOGLE_USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo";
const WINDOW_LABEL = "monthly (1mo)";
const PERCENT_MAX = 100;

function strictPercent(value: unknown): number | null {
  if (typeof value !== "number" || !Number.isFinite(value) || value < 0 || value > PERCENT_MAX) return null;
  return value;
}

function formatShare(share: number): string {
  return Number.isInteger(share) ? `${share}%` : `${share.toFixed(1)}%`;
}

function modelUsageNote(raw: unknown, used: number): string | null {
  if (used <= 0 || !Array.isArray(raw)) return null;
  const shares: Array<[string, number]> = [];
  for (const item of raw) {
    if (!isObject(item)) continue;
    const modelId = typeof item["modelId"] === "string" ? item["modelId"].trim() : "";
    const share = strictPercent(item["usedPercentage"]);
    if (!modelId || share === null) continue;
    const rounded = Math.round(share * 10) / 10;
    if (rounded > 0) shares.push([modelId, rounded]);
  }
  if (shares.length === 0) return null;
  shares.sort((a, b) => (b[1] !== a[1] ? b[1] - a[1] : a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0));
  return shares.map(([modelId, share]) => `${modelId} ${formatShare(share)}`).join(", ");
}

async function fetchIdentity(headers: Record<string, string>, http: Http): Promise<string | null> {
  try {
    const payload = await getJson(http, GOOGLE_USERINFO_URL, headers);
    if (!isObject(payload)) return null;
    return optionalString(payload["email"]) ?? optionalString(payload["name"]);
  } catch (error) {
    if (error instanceof QuotaFetchError || error instanceof TransportError) return null;
    throw error;
  }
}

export class GoogleAiUltraQuota implements QuotaAdapter {
  readonly usesAccessToken = true;

  async fetch(credential: Credential, http: Http): Promise<QuotaSnapshot> {
    if (credential.kind !== "oauth") return { plan: null, identity: null, windows: [], note: "API key: no plan quota endpoint" };
    const headers = { ...bearer(credential.secret), Accept: "application/json" };
    const body = requireObject(await getJson(http, GOOGLE_AI_ULTRA_USAGE_URL, headers), "google-ai-ultra usage");

    if (!("remainingPercentage" in body)) {
      throw new QuotaFetchError(`google-ai-ultra usage: no recognizable quota data (top-level keys: ${topLevelKeys(body)})`);
    }
    const remaining = strictPercent(body["remainingPercentage"]);
    if (remaining === null) {
      throw new QuotaFetchError(`google-ai-ultra usage: invalid remainingPercentage: ${JSON.stringify(body["remainingPercentage"])}`);
    }
    const used = Math.round((PERCENT_MAX - remaining) * 10) / 10 || 0;
    const window = quotaWindow(WINDOW_LABEL, used, PERCENT_MAX, "%", parseDate(body["resetTime"]));
    return {
      plan: null,
      identity: await fetchIdentity(headers, http),
      windows: [window],
      note: modelUsageNote(body["modelUsages"], used),
    };
  }
}
