import { formatCount } from '@ponygirls/pi-ui';
import type { EpisodeHead } from './store.ts';

/**
 * What a recorded text may not hand to a terminal: the control characters, which move the cursor or restyle what is
 * drawn, the separators that end a line for some terminal, and the controls that reorder text. A model wrote the
 * titles and the claims, and of these characters the journal refuses only NUL.
 */
const ACTING = /[\u0000-\u001f\u007f-\u009f\u061c\u200e\u200f\u2028\u2029\u202a-\u202e\u2066-\u2069]/g;
const LINE_END = /\r\n?|\n/;
const TAB = ' '.repeat(4);
const escaped = (character: string): string => `\\u{${character.codePointAt(0)!.toString(16)}}`;

/** A recorded text on one line, safe to draw: a line end and a tab are blanks, and every other such character is its visible escape. */
export function shown(text: string): string {
  return text.split(LINE_END).join(' ').replaceAll('\t', ' ').replace(ACTING, escaped);
}
/** A recorded text as its lines, each safe to draw. */
export function shownLines(text: string): string[] {
  return text.split(LINE_END).map(line => line.replaceAll('\t', TAB).replace(ACTING, escaped));
}

/** What the journal's pane and listing say where nothing is recorded; `journal` is whether the project has a journal at all. */
export function nothingRecorded(journal: boolean, enabled: boolean): string {
  if (!journal) return enabled ? 'No journal yet. The Historian writes the first episode when this session has something to record.' : 'No journal for this project yet. /historian on starts recording.';
  return enabled ? 'No episode yet. The Historian writes the first one when this session has something to record.' : 'No episode yet. /historian on starts recording.';
}

/** How many episodes the notification of `/historian journal` lists where there is no pane. */
export const LISTED_EPISODES = 20;
const COLUMN_GAP = '  ';

/**
 * The notification of `/historian journal` where there is no pane: the newest episodes, a line each, and where every
 * revision is. `heads` are the episodes by their latest revision, the newest first, or null for a project without a journal;
 * `markdownCurrent` is false where the last writing of the Markdown file failed.
 */
export function journalListing(heads: readonly EpisodeHead[] | null, markdown: string, markdownCurrent: boolean, enabled: boolean): string {
  if (heads === null || heads.length === 0) return nothingRecorded(heads !== null, enabled);
  const listed = heads.slice(0, LISTED_EPISODES);
  const width = (cells: readonly string[]): number => Math.max(...cells.map(cell => cell.length));
  const status = width(listed.map(head => head.status)), kind = width(listed.map(head => head.kind)), revisions = width(listed.map(head => formatCount(head.revision)));
  const lines = listed.map(head => [head.recordedAt, head.status.padEnd(status), head.kind.padEnd(kind), formatCount(head.revision).padStart(revisions), shown(head.title)].join(COLUMN_GAP));
  const count = `${formatCount(heads.length)} ${heads.length === 1 ? 'episode' : 'episodes'}`;
  const which = heads.length > listed.length ? `${count}. The newest ${formatCount(listed.length)}, a line each` : `${count}, the newest first, a line each`;
  const stale = markdownCurrent ? '' : ' (not current: the last writing of it failed; /historian status says why)';
  return [`Historian journal: ${which} (recorded, status, kind, revisions, title):`, ...lines, `Every revision, with its claims and evidence references: ${markdown}${stale}`].join('\n');
}
