/**
 * Jina AI backend — search via s.jina.ai (needs free API key).
 * Note: web_read uses Jina Reader (r.jina.ai) which is free and needs no key.
 */

import { providerJson, keyedSearch } from "../provider-response.js";
import { timeoutSignal, providerError } from "../utils.js";
import { parseJina } from "../../backends/parsers.js";
import type { SearchResult } from "../types.js";

export const searchJina = keyedSearch(async (
	query: string,
	numResults: number,
	apiKey?: string,
	signal?: AbortSignal,
): Promise<{ results: SearchResult[] }> => {
	const url = `https://s.jina.ai/?q=${encodeURIComponent(query)}&format=json`;
	const headers: Record<string, string> = {
		"Accept": "application/json",
	};
	if (apiKey) {
		headers["Authorization"] = `Bearer ${apiKey}`;
	}
	const response = await fetch(url, {
		signal: timeoutSignal(signal),
		headers,
	});

	if (!response.ok) {
		const text = await response.text().catch(() => "");
		throw new Error(`Jina AI ${providerError(response.status, text, apiKey)}`);
	}

	const data = await providerJson(response, apiKey, "search");
	return { results: parseJina(data, numResults) };
});
