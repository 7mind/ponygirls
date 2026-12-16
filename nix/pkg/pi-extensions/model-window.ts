/** Distinguish an intentional session window from stale catalogue metadata.
 * Pi can load the picker and the metadata extension in separate module caches. */
const SESSION_WINDOW = Symbol.for("ponygirls.session-window");

interface Windowed {
	contextWindow: number;
	[SESSION_WINDOW]?: true;
}

export function sessionWindow(model: Windowed): number | undefined {
	return model[SESSION_WINDOW] ? model.contextWindow : undefined;
}

export function validWindow(tokens: number, maximum: number): boolean {
	return Number.isSafeInteger(tokens) && tokens > 0 && tokens <= maximum;
}

/** Only tag a copy of the active model. The registry remains the source for Auto. */
export function withSessionWindow<M extends Windowed>(catalogue: M, tokens: number | undefined): M {
	if (tokens === undefined) return catalogue;
	if (!validWindow(tokens, catalogue.contextWindow)) throw new RangeError("Invalid session context window");
	return { ...catalogue, contextWindow: tokens, [SESSION_WINDOW]: true };
}
