/**
 * Linkup backend — AI-native search, EU/GDPR, x402 crypto payment.
 * Endpoint: POST https://api.linkup.so/v1/search
 */

import { providerJson, keyedSearch } from "../provider-response.js";
import { timeoutSignal, providerError } from "../utils.js";
import { parseLinkup } from "../../backends/parsers.js";
import type { SearchResult } from "../types.js";

export const searchLinkup = keyedSearch(async (
	query: string,
	numResults: number,
	apiKey: string,
	signal?: AbortSignal,
	depth?: "standard" | "deep",
): Promise<{ results: SearchResult[] }> => {
	const body: Record<string, unknown> = {
		query,
		outputType: "searchResults",
		depth: depth || "standard",
	};

	const response = await fetch("https://api.linkup.so/v1/search", {
		method: "POST",
		headers: {
			"Content-Type": "application/json",
			"Authorization": `Bearer ${apiKey}`,
		},
		body: JSON.stringify(body),
		signal: timeoutSignal(signal),
	});
	if (!response.ok) {
		const text = await response.text().catch(() => "");
		throw new Error(`Linkup ${providerError(response.status, text, apiKey)}`);
	}
	const data = await providerJson(response, apiKey, "search");
	return { results: parseLinkup(data, numResults) };
});
