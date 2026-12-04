import type { SessionEntry } from "@earendil-works/pi-coding-agent";
import { findSessionSetting } from "./session-settings.ts";

/** The part of pi's session manager a journal reader uses. */
export interface JournalSource {
  getSessionId(): string;
  getLeafId(): string | null;
  getEntries(): SessionEntry[];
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
 * own state. The leaf id is the change signal: every append moves the leaf to a new id, and reading it is O(1).
 * Tree navigation moves the leaf without adding entries; that costs one copy and returns nothing.
 */
export class JournalTail {
  private source: JournalSource | null = null;
  private sessionId = "";
  private leafId: string | null = null;
  private length = 0;
  private last: SessionEntry | undefined = undefined;

  advance(source: JournalSource): JournalAdvance {
    const sessionId = source.getSessionId();
    const leafId = source.getLeafId();
    const known = this.source === source && this.sessionId === sessionId;
    if (known && this.leafId === leafId) return UNCHANGED;
    const all = source.getEntries();
    // The journal is append-only: the one read before must be a prefix of this one.
    const continues = known && all.length >= this.length && (this.length === 0 || all[this.length - 1] === this.last);
    const entries = continues ? all.slice(this.length) : all;
    this.source = source;
    this.sessionId = sessionId;
    this.leafId = leafId;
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
