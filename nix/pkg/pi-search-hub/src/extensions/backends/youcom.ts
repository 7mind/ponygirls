/**
 * You.com backend — web + news search, up to 100 results.
 * Endpoint: GET https://api.you.com/v1/search
 */

import { providerJson, keyedSearch } from "../provider-response.js";
import { timeoutSignal, providerError } from "../utils.js";
import { parseYoucom } from "../../backends/parsers.js";
import type { SearchResult } from "../types.js";

export const searchYoucom = keyedSearch(async (
	query: string,
	numResults: number,
	apiKey: string,
	signal?: AbortSignal,
): Promise<{ results: SearchResult[] }> => {
	const params = new URLSearchParams({
		query,
		num_web_results: String(Math.min(numResults, 100)),
	});

	const response = await fetch(`https://api.you.com/v1/search?${params}`, {
		method: "GET",
		headers: {
			"X-API-Key": apiKey,
		},
		signal: timeoutSignal(signal),
	});
	if (!response.ok) {
		const text = await response.text().catch(() => "");
		throw new Error(`You.com ${providerError(response.status, text, apiKey)}`);
	}
	const data = await providerJson(response, apiKey, "search");
	return { results: parseYoucom(data, numResults) };
});
