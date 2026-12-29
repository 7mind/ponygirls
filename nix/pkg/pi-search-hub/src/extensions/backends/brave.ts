/**
 * Brave Search backend — metered billing, needs API key.
 */

import { providerJson, keyedSearch } from "../provider-response.js";
import { timeoutSignal, providerError } from "../utils.js";
import { parseBrave } from "../../backends/parsers.js";
import type { SearchResult } from "../types.js";

export const searchBrave = keyedSearch(async (
	query: string,
	numResults: number,
	apiKey: string,
	signal?: AbortSignal,
): Promise<{ results: SearchResult[] }> => {
	const params = new URLSearchParams({ q: query, count: String(Math.min(numResults, 20)) });
	const response = await fetch(`https://api.search.brave.com/res/v1/web/search?${params}`, {
		method: "GET",
		headers: {
			"Accept": "application/json",
			"Accept-Encoding": "gzip",
			"X-Subscription-Token": apiKey,
		},
		signal: timeoutSignal(signal),
	});
	if (!response.ok) {
		const text = await response.text().catch(() => "");
		throw new Error(`Brave ${providerError(response.status, text, apiKey)}`);
	}
	const data = await providerJson(response, apiKey, "search");
	return { results: parseBrave(data, numResults) };
});
