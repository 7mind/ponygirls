import type { SessionEntry } from '@earendil-works/pi-coding-agent';
import { JournalTail, type JournalSource } from '@ponygirls/pi-settings';

/** The whole journal, kept current from what was appended: pi's `getEntries()` copies it on every call. */
export class JournalEntries {
  private readonly tail = new JournalTail();
  private entries: SessionEntry[] = [];

  /** The entries in journal order. The array is this object's own: the next read appends to it. */
  read(source: JournalSource): readonly SessionEntry[] {
    const { restarted, entries } = this.tail.advance(source);
    if (restarted) this.entries = [];
    for (const entry of entries) this.entries.push(entry);
    return this.entries;
  }
}
