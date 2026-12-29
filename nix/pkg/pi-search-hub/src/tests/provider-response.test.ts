import { afterEach, describe, expect, it, vi } from "vitest";
import { BACKEND_DEFS } from "../extensions/backends/registry.js";
import { fetchExaContents, searchExa } from "../extensions/backends/exa.js";
import { DEFAULT_READER_FALLBACK, fetchWithFallback, fetchWithReader } from "../extensions/readers/dispatch.js";

const url = "https://example.org/page";
const key = "fixture12345678+privateTail/A?b=7";
const encoded = encodeURIComponent(key);
const keyed = Object.entries(BACKEND_DEFS).filter(([, def]) => def.needsKey || def.optionalKey);
const searches = keyed.map(([name, def]) => ({
	name: `search ${name}`,
	invoke: () => def.search("fixture", 1, { key, instanceUrl: "https://example.org" }),
}));
const readers = DEFAULT_READER_FALLBACK.filter(name => keyed.some(([backend]) => backend === name)).map(name => ({
	name: `read ${name}`,
	invoke: () => fetchWithReader(url, name, {}, undefined, { backends: { [name]: { apiKey: key } } }),
}));

afterEach(() => vi.restoreAllMocks());

describe.each([...searches, ...readers])("$name", ({ invoke }) => {
	it("keeps the HTTP failure but not the echoed credential", async () => {
		const transport = vi.spyOn(globalThis, "fetch").mockResolvedValue(Response.json(
			{ error: `Invalid API key: ${key} (${encoded}); Authorization: Bearer ${key}; api_key=${encoded}` }, { status: 401 },
		));
		const failure = await invoke().catch((error: Error) => error.message);
		expect(JSON.stringify(transport.mock.calls[0][1]?.headers)).toContain(key);
		expect(failure).toContain("401");
		expect(failure).not.toContain(key);
		expect(failure).not.toContain(encoded);
		expect(failure).not.toContain("privateTail");
	});

	it("removes a key echoed in a network error URL without rewriting unrelated escapes", async () => {
		const echo = encoded.replace("%2F", "%2f");
		vi.spyOn(globalThis, "fetch").mockRejectedValue(new Error(`unreachable ${url}?x=%2f&value=${echo} (${key})`));
		const failure = await invoke().catch((error: Error) => error.message);
		expect(failure).toContain(`${url}?x=%2f&value=`);
		expect(failure).not.toContain(key);
		expect(failure).not.toContain(echo);
	});
});

it.each([key, "q+7"])('removes all echoes of "%s" in a successful search and read', async credential => {
	const escaped = encodeURIComponent(credential);
	const body = { results: [{ title: `Title ${credential}`, url: `${url}?v=${escaped}`, text: `Text ${credential} ${escaped} ${credential}` }] };
	vi.spyOn(globalThis, "fetch").mockImplementation(async () => Response.json(body));
	const search = await searchExa("fixture", 1, credential);
	const read = await fetchExaContents(url, credential);
	for (const result of [search.results[0], read]) {
		expect(result.title).toContain("Title");
		expect(result.url).toContain(url);
		expect(JSON.stringify(result)).toContain("Text");
		expect(JSON.stringify(result)).not.toContain(credential);
		expect(JSON.stringify(result)).not.toContain(escaped);
	}
});

it("retains clean text and different credentials from unrelated requests byte for byte", async () => {
	const text = `unrelated %2f, ${key.toLowerCase()} and ${encoded.toLowerCase()}\r\n`;
	vi.spyOn(globalThis, "fetch").mockResolvedValue(new Response(text));
	const result = await fetchWithReader(url, "jina", {}, undefined, { backends: { jina: { apiKey: key } } });
	expect(result.content).toBe(text);
});

it("uses the credential as transmitted after HTTP header normalization", async () => {
	const padded = ` \t${key} \r\n`;
	vi.spyOn(globalThis, "fetch").mockImplementation(async (_, init) => {
		const sent = new Headers(init?.headers).get("x-api-key");
		expect(sent).toBe(key);
		return Response.json({ results: [{ title: "fixture", url, text: `page ${sent}` }] });
	});
	const result = await searchExa("fixture", 1, padded);
	expect(result.results[0].snippet).toContain("page");
	expect(result.results[0].snippet).not.toContain(key);
});

it("removes a normalized Bearer credential from reader errors", async () => {
	vi.spyOn(globalThis, "fetch").mockImplementation(async (_, init) => {
		const sent = new Headers(init?.headers).get("Authorization")?.slice("Bearer ".length);
		expect(sent).toBe(key);
		return new Response(`rejected ${sent}`, { status: 401 });
	});
	const failure = await fetchWithReader(url, "jina", {}, undefined, { backends: { jina: { apiKey: `${key}\n` } } })
		.catch((error: Error) => error.message);
	expect(failure).toContain("rejected");
	expect(failure).not.toContain(key);
});

it.each([
	["fixture*7/a", "fixture%2A7%2Fa"],
	["ab/cd+ef=gh 12~34", "ab/cd%2bef%3Dgh+12~34"],
	["ab/fixture", "prefix%ab%2Ffixture"],
	["a%bc/a", "a%25bc%2fa"],
])("removes mixed escapes of %s from a page", async (apiKey, echo) => {
	vi.spyOn(globalThis, "fetch").mockResolvedValue(new Response(`before ${echo} after`));
	const page = await fetchWithReader(url, "jina", {}, undefined, { backends: { jina: { apiKey } } });
	expect(page.content).toContain("before");
	expect(page.content).toContain("after");
	expect(page.content).not.toContain(echo);
});

it("does not fold literal key bytes after a neighboring percent sign", async () => {
	const text = "prefix%ab%2Ffixture";
	vi.spyOn(globalThis, "fetch").mockResolvedValue(new Response(text));
	const page = await fetchWithReader(url, "jina", {}, undefined, { backends: { jina: { apiKey: "AB/fixture" } } });
	expect(page.content).toBe(text);
});

it("masks a complete echo before a search parser clips the snippet", async () => {
	const prefix = "x".repeat(492);
	vi.spyOn(globalThis, "fetch").mockResolvedValue(Response.json({ results: [{ title: "fixture", url, text: prefix + key }] }));
	const result = await searchExa("fixture", 1, key);
	expect(result.results[0].snippet).toContain(prefix);
	expect(result.results[0].snippet).not.toContain(key.slice(0, 8));
});

it("does not expose the start of a credential through a JSON syntax error", async () => {
	vi.spyOn(globalThis, "fetch").mockResolvedValue(new Response(`${key} is not valid JSON`));
	const failure = await searchExa("fixture", 1, key).catch(error => error);
	expect(failure).toBeInstanceOf(SyntaxError);
	expect(failure.message).not.toContain(key.slice(0, 8));
});

it("ignores deeply nested metadata outside the result rows", async () => {
	const depth = 50000;
	const metadata = "[".repeat(depth) + "0" + "]".repeat(depth);
	const row = { title: "good", url, text: "clean" };
	vi.spyOn(globalThis, "fetch").mockResolvedValue(new Response(`{"results":[${JSON.stringify(row)}],"metadata":${metadata}}`));
	const result = await searchExa("fixture", 1, key);
	expect(result.results).toEqual([{ title: row.title, url, snippet: row.text }]);
});

it("masks nested string leaves even when the enclosing field cannot render", async () => {
	const title = { toString: "label", nested: [{ note: [key, "safe"] }] };
	vi.spyOn(globalThis, "fetch").mockImplementation(async () => Response.json({ results: [{ title, url, text: "clean" }] }));
	const search = await searchExa("fixture", 1, key);
	const read = await fetchExaContents(url, key);
	for (const result of [search.results[0], read]) {
		expect(result.title).toEqual({ toString: "label", nested: [{ note: [expect.not.stringContaining(key), "safe"] }] });
	}
});

it("preserves malformed fields without converting them to text", async () => {
	const titles = [123, ["one", false, null], { toString: "label", nested: [true] }];
	const results = titles.map(title => ({ title, url, text: "clean" }));
	vi.spyOn(globalThis, "fetch").mockResolvedValue(Response.json({ results }));
	const search = await searchExa("fixture", titles.length, "tru");
	expect(search.results.map(result => result.title)).toEqual(titles);
});

it.each([
	{ status: 401, body: "", apiKey: "40" },
	{ status: 403, body: "", apiKey: "40" },
	{ status: 400, body: "forbidden", apiKey: "bid" },
])("never sends a URL to a fallback reader when masking hides authentication failure $status", async ({ status, body, apiKey }) => {
	const transport = vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(new Response(body, { status }))
		.mockResolvedValueOnce(Response.json({ data: { markdown: "fallback" } }));
	const failure = await fetchWithFallback(url, ["jina", "firecrawl"], {}, undefined, { backends: { jina: { apiKey } } })
		.catch(error => error);
	expect(failure).toBeInstanceOf(Error);
	expect(failure.message).not.toContain(apiKey);
	expect(transport).toHaveBeenCalledTimes(1);
});

it.each([
	{ apiKey: "ear", body: "Bearer OtherSecret123" },
	{ apiKey: "a", body: "Bearer abcdefgh12345" },
	{ apiKey: "token", body: "token=OtherSecret123" },
])("keeps pattern protection when a request key overlaps $body", async ({ apiKey, body }) => {
	vi.spyOn(globalThis, "fetch").mockImplementation(async () => new Response(`rejected: ${body}`, { status: 401 }));
	const search = searchExa("fixture", 1, apiKey);
	const read = fetchWithReader(url, "jina", {}, undefined, { backends: { jina: { apiKey } } });
	for (const failure of await Promise.all([search.catch(error => error), read.catch(error => error)])) {
		expect(failure).toBeInstanceOf(Error);
		expect(failure.message).toContain("rejected:");
		expect(failure.message).not.toContain(apiKey);
		expect(failure.message).not.toContain("123");
	}
});

describe.each(["shadowed toString", "deep array"])("clean Exa title: %s", kind => {
	const depth = 50000;
	const title = kind === "deep array" ? "[".repeat(depth) + "0" + "]".repeat(depth) : '{"toString":"label"}';
	const body = `{"results":[{"title":${title},"url":"${url}","text":"clean"}]}`;

	it("keeps the successful read", async () => {
		vi.spyOn(globalThis, "fetch").mockResolvedValue(new Response(body));
		const page = await fetchWithReader(url, "exa", {}, undefined, { backends: { exa: { apiKey: key } } });
		expect(page.content).toBe("clean");
	});

	it("keeps the successful search", async () => {
		vi.spyOn(globalThis, "fetch").mockResolvedValue(new Response(body));
		const search = await searchExa("fixture", 1, key);
		expect(search.results[0].snippet).toBe("clean");
	});
});

it.each(["public", "public\n", " \tpublic "])("keeps public text when Marginalia sends the shared key from %j", async apiKey => {
	const title = "public records";
	const transport = vi.spyOn(globalThis, "fetch").mockResolvedValue(Response.json({ results: [{ title, url }] }));
	const search = await BACKEND_DEFS.marginalia.search("fixture", 1, { key: apiKey });
	expect(new Headers(transport.mock.calls[0][1]?.headers).get("API-Key")).toBe("public");
	expect(search.results[0].title).toBe(title);
});

it("still masks a private Marginalia credential in a result", async () => {
	vi.spyOn(globalThis, "fetch").mockResolvedValue(Response.json({ results: [{ title: `public records ${key}`, url }] }));
	const search = await BACKEND_DEFS.marginalia.search("fixture", 1, { key });
	expect(search.results[0].title).toContain("public records");
	expect(search.results[0].title).not.toContain(key);
});
