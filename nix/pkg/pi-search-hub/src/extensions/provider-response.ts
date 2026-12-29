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
