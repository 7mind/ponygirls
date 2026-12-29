/**
 * Marginalia Search backend — anti-SEO, free with "public" key.
 */

import { headerCredential, providerJson, keyedSearch } from "../provider-response.js";
import { timeoutSignal, providerError } from "../utils.js";
import { parseMarginalia } from "../../backends/parsers.js";
import type { SearchResult } from "../types.js";

const PUBLIC_KEY = "public";

const search = keyedSearch(async (
	query: string,
	numResults: number,
	apiKey: string | undefined,
	signal?: AbortSignal,
): Promise<{ results: SearchResult[] }> => {
	const key = apiKey || PUBLIC_KEY;
	const response = await fetch(
		`https://api2.marginalia-search.com/search?${new URLSearchParams({ query, count: String(Math.min(numResults, 100)) })}`,
		{
			signal: timeoutSignal(signal),
			headers: {
				"Accept": "application/json",
				"API-Key": key,
			},
		},
	);

	if (!response.ok) {
		const text = await response.text().catch(() => "");
		throw new Error(`Marginalia ${providerError(response.status, text, apiKey)}`);
	}

	const data = await providerJson(response, apiKey, "search");
	return { results: parseMarginalia(data, numResults) };
});

export const searchMarginalia: typeof search = (query, numResults, key, signal) =>
	search(query, numResults, key !== undefined && headerCredential(key) === PUBLIC_KEY ? undefined : key, signal);
