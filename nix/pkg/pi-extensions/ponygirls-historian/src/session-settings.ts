import type { CustomEntry } from '@earendil-works/pi-coding-agent';
import { JournalTail, enabledSetting, findSessionSetting, type JournalSource } from '@ponygirls/pi-settings';
import { ENABLED_TYPE, FOCUS_TYPE, MODEL_TYPE, UPLOAD_TYPE, sessionFocus, sessionModel, type SessionPreferences } from './preferences.ts';

/** The session's settings as its journal records them. */
export interface SessionSettings extends SessionPreferences {
  /** The session's switch for Chronicle summary uploads; null where the journal records none or an explicit inherit. */
  upload: boolean | null;
  /** Position (index + 1) of the deciding record of each capture setting type that has one, sorted by type. The upload record has no part in it: it starts no capture boundary. */
  revisions: readonly [string, number][];
}

type Outcome<T> = { readonly failed: false; readonly value: T | null; readonly position: number } | { readonly failed: true; readonly error: unknown };

/** One setting type over the entries folded so far: what `sessionSetting` over them returns or throws. */
class Setting<T> {
  readonly customType: string;
  private readonly validate: (value: object) => T;
  private outcome: Outcome<T> = { failed: false, value: null, position: 0 };

  constructor(customType: string, validate: (value: object) => T) {
    this.customType = customType;
    this.validate = validate;
  }

  reset(): void {
    this.outcome = { failed: false, value: null, position: 0 };
  }

  /** Folds in a record of this type that stands at `position` (index + 1) in the journal. */
  record(entry: CustomEntry, position: number, sessionId: string): void {
    // The newest record that is this session's or names no session decides; older ones no longer matter.
    try {
      const found = findSessionSetting([entry], sessionId, this.customType, this.validate);
      if (found !== null) this.outcome = { failed: false, value: found.value, position };
    } catch (error) {
      this.outcome = { failed: true, error };
    }
  }

  decided(): { readonly value: T | null; readonly position: number } {
    if (this.outcome.failed) throw this.outcome.error;
    return this.outcome;
  }
}

/**
 * The session's Historian settings, kept current from what was appended to the journal.
 *
 * The configuration is read on a timer and for every status view, and a long session's journal holds tens of
 * thousands of entries: `read` copies the journal only after it grew and visits only the entries it has not
 * seen. It returns or throws what the scans of the whole journal would.
 */
export class SessionSettingsReader {
  private readonly tail = new JournalTail();
  private readonly enabled = new Setting(ENABLED_TYPE, enabledSetting);
  private readonly model = new Setting(MODEL_TYPE, sessionModel);
  private readonly focus = new Setting(FOCUS_TYPE, sessionFocus);
  private readonly upload = new Setting(UPLOAD_TYPE, enabledSetting);
  private readonly settings: ReadonlyMap<string, Setting<unknown>> = new Map(
    [this.enabled, this.model, this.focus, this.upload].map((setting): [string, Setting<unknown>] => [setting.customType, setting]));
  private length = 0;

  read(source: JournalSource): SessionSettings {
    const { restarted, entries } = this.tail.advance(source);
    if (restarted) {
      this.length = 0;
      for (const setting of this.settings.values()) setting.reset();
    }
    const sessionId = source.getSessionId();
    for (const entry of entries) {
      this.length++;
      if (entry.type !== 'custom') continue;
      const setting = this.settings.get(entry.customType);
      if (setting !== undefined) setting.record(entry, this.length, sessionId);
    }
    // A journal with several malformed records reports the fault of the type read first, in this order.
    const enabled = this.enabled.decided(), model = this.model.decided(), focus = this.focus.decided(), upload = this.upload.decided();
    const positions: [string, number][] = [[ENABLED_TYPE, enabled.position], [MODEL_TYPE, model.position], [FOCUS_TYPE, focus.position]];
    return { enabled: enabled.value, enabledRevision: enabled.position, model: model.value, focus: focus.value, upload: upload.value,
      revisions: positions.filter(([, position]) => position > 0).sort(([left], [right]) => left.localeCompare(right)) };
  }
}
