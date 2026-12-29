/**
 * LangSearch backend — genuinely free tier, needs API key.
 */

import { providerJson, keyedSearch } from "../provider-response.js";
import { timeoutSignal, providerError } from "../utils.js";
import { parseLangSearch } from "../../backends/parsers.js";
import type { SearchResult } from "../types.js";

export const searchLangSearch = keyedSearch(async (
	query: string,
	numResults: number,
	apiKey: string,
	signal?: AbortSignal,
): Promise<{ results: SearchResult[] }> => {
	const body = { query, max_results: Math.min(numResults, 20) };
	const response = await fetch("https://api.langsearch.com/v1/web-search", {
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
		throw new Error(`LangSearch ${providerError(response.status, text, apiKey)}`);
	}
	const data = await providerJson(response, apiKey, "search");
	return { results: parseLangSearch(data, numResults) };
});
