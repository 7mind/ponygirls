type Redact = (text: string) => string;

/** Only fold the case of percent escapes, never the key or the returned text. */
export function credentialRedactor(key: string): Redact {
	const encoded = new Set([encodeURIComponent(key), new URLSearchParams({ key }).toString().slice("key=".length)]);
	encoded.delete(key);
	// A separator outside the HTTP header alphabet cannot join two fragments into another match.
	const marker = "█";
	return text => {
		for (const value of encoded) {
			const folded = text.replace(/%[\da-f]{2}/gi, escape => escape.toUpperCase());
			let start = 0;
			let result = "";
			for (let index = folded.indexOf(value); index !== -1; index = folded.indexOf(value, start)) {
				result += text.slice(start, index) + marker;
				start = index + value.length;
			}
			if (start) text = result + text.slice(start);
		}
		return text.replaceAll(key, marker);
	};
}

// Adapter result and row names are fixed. Inside a field, even property names
// can be provider data: the parsers' casts do not validate malformed JSON rows.
function clean(value: unknown, redact: Redact, insideField: boolean): unknown {
	if (typeof value === "string") return redact(value);
	if (value === null || typeof value !== "object") return value;
	if (Array.isArray(value)) return value.map(item => clean(item, redact, insideField));
	return Object.fromEntries(Object.entries(value).map(([field, item]) => [
		insideField ? redact(field) : field, clean(item, redact, insideField || field !== "results"),
	]));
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
		throw new Error(safe);
	}
}

export function keyedSearch<Args extends [string, number, string?, ...unknown[]], T>(search: (...args: Args) => Promise<T>) {
	return (...args: Args) => keyedRequest(args[2], () => search(...args));
}

export function keyedReader<Args extends [string, string?, ...unknown[]], T>(read: (...args: Args) => Promise<T>) {
	return (...args: Args) => keyedRequest(args[1], () => read(...args));
}
