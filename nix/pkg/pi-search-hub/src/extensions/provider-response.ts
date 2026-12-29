type Redact = (text: string) => string;

/** Match literal characters and percent escapes in any mixture. Only the hex
 * digits of an escape consumed by this match are case-insensitive. */
export function credentialRedactor(key: string): Redact {
	// Fetch strips HTTP whitespace from field values. Also cover the token
	// without padding when it follows the Bearer scheme.
	const token = key.replace(/^[ \t\r\n]+|[ \t\r\n]+$/g, "");
	if (!token) return text => text;
	const parts = Array.from(token, literal => ({
		literal,
		escape: Array.from(Buffer.from(literal), byte => `%${byte.toString(16).padStart(2, "0")}`).join("").toUpperCase(),
	}));
	// A separator outside the HTTP header alphabet cannot join two fragments into another match.
	const marker = "█";
	return text => {
		if (!text.includes("%") && !(token.includes(" ") && text.includes("+"))) return text.replaceAll(token, marker);
		let result = "";
		let start = 0;
		for (let index = 0; index <= text.length - token.length; index++) {
			if (text[index] !== token[0] && text[index] !== "%") continue;
			// A literal '%' and a %25 escape can start at the same offset.
			let positions = new Set([index]);
			for (const { literal, escape } of parts) {
				const next = new Set<number>();
				for (const pos of positions) {
					if (text.startsWith(literal, pos) || (literal === " " && text[pos] === "+")) next.add(pos + literal.length);
					if (text[pos] === "%" && text.slice(pos, pos + escape.length).toUpperCase() === escape) next.add(pos + escape.length);
				}
				positions = next;
				if (!positions.size) break;
			}
			if (!positions.size) continue;
			result += text.slice(start, index) + marker;
			start = Math.max(...positions);
			index = start - 1;
		}
		return start ? result + text.slice(start) : text;
	};
}

// The fresh JSON payload can include arbitrarily deep, unused metadata.
// Mask string values before parser clipping without walking it on the call stack.
function cleanPayload(data: unknown, redact: Redact): void {
	const pending = [data];
	while (pending.length) {
		const item = pending.pop();
		if (item === null || typeof item !== "object") continue;
		const fields = item as Record<string, unknown>;
		for (const [field, value] of Object.entries(fields)) {
			if (typeof value === "string") fields[field] = redact(value);
			else if (value !== null && typeof value === "object") pending.push(value);
		}
	}
}

// Adapter rows have fixed names. Their fields can be malformed JSON values:
// protect both the rendered form (including array joins) and structured data.
function clean(value: unknown, redact: Redact, insideField: boolean): unknown {
	if (typeof value === "string") return redact(value);
	if (insideField && value !== undefined) {
		const text = String(value);
		const safe = redact(text);
		if (text !== safe) return safe;
	}
	if (value === null || typeof value !== "object") return value;
	if (Array.isArray(value)) return value.map(item => clean(item, redact, insideField));
	return Object.fromEntries(Object.entries(value).map(([field, item]) => [
		insideField ? redact(field) : field, clean(item, redact, insideField || field !== "results"),
	]));
}

async function decodeJson(response: Response, redact: Redact): Promise<unknown> {
	if (!response.body) return response.json();
	const text = await response.text();
	try {
		return JSON.parse(text);
	} catch (error) {
		// V8 may quote a truncated credential in a JSON syntax error.
		if (redact(text) !== text) throw new SyntaxError("Invalid provider JSON");
		throw error;
	}
}

export async function providerJson(response: Response, key: string | undefined, role: "search" | "reader"): Promise<Record<string, unknown>> {
	if (!key) return await response.json() as Record<string, unknown>;
	const redact = credentialRedactor(key);
	const data = await decodeJson(response, redact);
	// Search parsers clip snippets. Readers need their unmodified per-URL
	// statuses and do not clip until after keyedRequest has cleaned the fields.
	if (role === "search") cleanPayload(data, redact);
	return data as Record<string, unknown>;
}

// Reader fallback must not depend on which characters a short key masks.
export class RedactedProviderError extends Error {
	readonly authentication: boolean;

	constructor(message: string, original: Error) {
		super(message);
		this.authentication = isAuthenticationError(original);
		if (original.name === "TimeoutError" || original.name === "AbortError") this.name = original.name;
	}
}

export function isAuthenticationError(error: Error): boolean {
	if (error instanceof RedactedProviderError) return error.authentication;
	return /\b(401|403)\b/.test(error.message) || /unauthorized|forbidden/i.test(error.message);
}

export async function keyedRequest<T>(key: string | undefined, request: () => Promise<T>): Promise<T> {
	if (!key) return request();
	const redact = credentialRedactor(key);
	try {
		return clean(await request(), redact, false) as T;
	} catch (error) {
		const message = error instanceof Error ? error.message : String(error);
		const safe = redact(message);
		if (safe === message) throw error;
		throw new RedactedProviderError(safe, error instanceof Error ? error : new Error(message));
	}
}

export function keyedSearch<Args extends [string, number, string?, ...unknown[]], T>(search: (...args: Args) => Promise<T>) {
	return (...args: Args) => keyedRequest(args[2], () => search(...args));
}

export function keyedReader<Args extends [string, string?, ...unknown[]], T>(read: (...args: Args) => Promise<T>) {
	return (...args: Args) => keyedRequest(args[1], () => read(...args));
}
