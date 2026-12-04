import type { ExtensionContext, SessionEntry } from "@earendil-works/pi-coding-agent";
import { findSessionSetting } from "./session-settings.ts";

/** The part of pi's session manager a journal reader uses. */
export interface JournalSource {
  getSessionId(): string;
  /** The journal's header: another object once pi loaded or started another journal, also one with the same ids. */
  getHeader(): object | null;
  /** How many entries the journal holds. A journal is append-only, so this moves exactly when entries were added. */
  getEntryCount(): number;
  getEntries(): SessionEntry[];
}

/**
 * pi's session manager as a journal source. pi counts its entries without copying them (`getEntryCount`, which
 * its own footer uses) but leaves the method out of the type it hands to extensions, so its presence is checked
 * here instead of being assumed. Returns the manager itself.
 */
export function journalOf<M extends Pick<ExtensionContext["sessionManager"], "getSessionId" | "getHeader" | "getEntries">>(manager: M): M & JournalSource {
  if (!countsEntries(manager)) throw new Error("pi's session manager has no getEntryCount(): a journal reader cannot tell an unchanged journal from one that grew");
  return manager;
}

function countsEntries<M extends object>(manager: M): manager is M & Pick<JournalSource, "getEntryCount"> {
  return "getEntryCount" in manager && typeof manager.getEntryCount === "function";
}

export interface JournalAdvance {
  /** True when everything derived from earlier entries must be discarded: a first read, another session, or a journal that does not continue the one read before. */
  readonly restarted: boolean;
  /** Entries not returned before, oldest first; every entry after a restart. */
  readonly entries: readonly SessionEntry[];
}

const UNCHANGED: JournalAdvance = Object.freeze({ restarted: false, entries: Object.freeze([]) });

/**
 * Reads a session journal once, then only what was appended to it.
 *
 * pi's `getEntries()` copies the whole journal on every call, and long sessions hold tens of thousands of entries.
 * A reader on a timer or on a per-request path therefore keeps one JournalTail and folds the new entries into its
 * own state. What tells an unchanged journal, without copying it: the same manager, the same header object and
 * the same number of entries. The header object stands for the journal pi holds (a session loaded again, also
 * under the same ids, has another one), and a journal is append-only, so its count moves exactly when it grew.
 * The leaf is not such a signal: tree navigation moves it back to an earlier entry while the entries added in
 * between stay in the journal.
 *
 * Entries are returned once. A reader that can fail on an entry keeps that failure itself: the entry is not
 * returned again.
 */
export class JournalTail {
  private source: JournalSource | null = null;
  private header: object | null = null;
  private sessionId = "";
  private count = -1;
  private length = 0;
  private last: SessionEntry | undefined = undefined;

  advance(source: JournalSource): JournalAdvance {
    const sessionId = source.getSessionId();
    const header = source.getHeader();
    const count = source.getEntryCount();
    const known = this.source === source && this.header === header && this.sessionId === sessionId;
    if (known && this.count === count) return UNCHANGED;
    const all = source.getEntries();
    // The journal is append-only: the one read before must be a prefix of this one.
    const continues = known && all.length >= this.length && (this.length === 0 || all[this.length - 1] === this.last);
    const entries = continues ? all.slice(this.length) : all;
    this.source = source;
    this.header = header;
    this.sessionId = sessionId;
    this.count = count;
    this.length = all.length;
    this.last = all.at(-1);
    return { restarted: !continues, entries };
  }
}

type Outcome<T> = { readonly failed: false; readonly value: T | null } | { readonly failed: true; readonly error: unknown };

/**
 * The session's value of one setting type, kept current from the journal's new entries.
 * `read` returns or throws what `sessionSetting` over the whole journal would.
 */
export class SessionSettingReader<T> {
  private readonly tail = new JournalTail();
  private readonly customType: string;
  private readonly validate: (value: object) => T;
  private outcome: Outcome<T> = { failed: false, value: null };

  constructor(customType: string, validate: (value: object) => T) {
    this.customType = customType;
    this.validate = validate;
  }

  read(source: JournalSource): T | null {
    const { restarted, entries } = this.tail.advance(source);
    if (restarted) this.outcome = { failed: false, value: null };
    if (entries.length > 0) {
      // The newest record of this session decides; older ones, valid or not, no longer matter.
      try {
        const found = findSessionSetting(entries, source.getSessionId(), this.customType, this.validate);
        if (found !== null) this.outcome = { failed: false, value: found.value };
      } catch (error) {
        this.outcome = { failed: true, error };
      }
    }
    if (this.outcome.failed) throw this.outcome.error;
    return this.outcome.value;
  }
}

/** What tells one state of a session from another without copying it: the journal's signal and the leaf. */
export interface SessionStateSource extends JournalSource {
  /** The entry the branch ends at. Navigation moves it while the journal's count stays. */
  getLeafId(): string | null;
}

type Derived<T> = { readonly failed: false; readonly value: T } | { readonly failed: true; readonly error: unknown };

/**
 * A value derived from the session, computed once for each state of it.
 *
 * For what a status on a timer shows of the journal (a sum over every entry) or of the branch (what lies between
 * the root and the leaf): `getEntries()` and `getBranch()` copy what they return, and so does pi's own context
 * usage. The state is the one JournalTail tells by (manager, header object, session id, entry count) and the
 * leaf, which a navigation moves without adding an entry. `also` is what else the value depends on, compared by
 * identity: the selected model for a value that depends on its context window, null when there is nothing.
 *
 * `compute` must depend on nothing else. A failure is kept like a value: the next reading of the same state
 * throws it again without running `compute`.
 */
export class SessionMemo<T> {
  private source: SessionStateSource | null = null;
  private header: object | null = null;
  private sessionId = "";
  private count = -1;
  private leafId: string | null = null;
  private also: unknown = undefined;
  private derived: Derived<T> | null = null;

  read(source: SessionStateSource, also: unknown, compute: () => T): T {
    const header = source.getHeader(), sessionId = source.getSessionId(), count = source.getEntryCount(), leafId = source.getLeafId();
    const same = this.source === source && this.header === header && this.sessionId === sessionId && this.count === count &&
      this.leafId === leafId && Object.is(this.also, also);
    let derived = same ? this.derived : null;
    if (derived === null) {
      try { derived = { failed: false, value: compute() }; } catch (error) { derived = { failed: true, error }; }
      this.source = source; this.header = header; this.sessionId = sessionId; this.count = count; this.leafId = leafId; this.also = also;
      this.derived = derived;
    }
    if (derived.failed) throw derived.error;
    return derived.value;
  }
}
