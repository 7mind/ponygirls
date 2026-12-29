/**
 * Perplexity Sonar backend — citation-based answers, needs API key.
 */

import { providerJson, keyedSearch } from "../provider-response.js";
import { timeoutSignal, providerError } from "../utils.js";
import { parsePerplexity } from "../../backends/parsers.js";
import type { SearchResult } from "../types.js";

export const searchPerplexity = keyedSearch(async (
	query: string,
	numResults: number,
	apiKey: string,
	signal?: AbortSignal,
	model?: string,
): Promise<{ results: SearchResult[] }> => {
	const body = {
		model: model || "sonar",
		messages: [
			{
				role: "user",
				content: query,
			},
		],
		search_context_size: "high",
	};

	const response = await fetch("https://api.perplexity.ai/chat/completions", {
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
		throw new Error(`Perplexity ${providerError(response.status, text, apiKey)}`);
	}

	const data = await providerJson(response, apiKey, "search");
	return { results: parsePerplexity(data, query, numResults) };
});
