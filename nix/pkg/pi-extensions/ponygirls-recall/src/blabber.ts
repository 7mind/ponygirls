// Blabber's chat rooms, through the tool `blabber` of the extension ponygirls-blabber, action `search`.
import { errorReason, type RecallHit, type RecallSource, type SourceQuery, type SourceReading } from './source.ts';

export const BLABBER_TOOL = 'blabber';
/** The longest query the tool takes, in UTF-16 units. */
export const BLABBER_LONGEST_QUERY = 2_048;
/** The mode asked for where the caller chose none: no `mode` argument, so that the tool takes its own default. */
const OWN_DEFAULT = 'default';

// The tool answers in text that it frames for a model: every line of its own begins with "[blabber <marker>] ", every
// line of a message's text with "<marker>| ", and the marker is drawn anew for each answer. The lines read here are the
// first (how many hits, in which mode), each hit's header, the lines of its text, the count of a search by words, and
// the tool's own word that not everything was embedded. Its other lines are for a reader and are passed over.
const HEAD = /^\[blabber ([a-z2-7]{6})\] search results you asked for with the blabber tool: (\d+) hits?(?: of \d+ on this page)?(?: \(ranks \d+(?: to \d+)?\))?, (lexical|semantic|hybrid) search in /;
const HEADER = /^rank \d+ · room ([a-z0-9][a-z0-9._-]{0,62})( \(this session's room\))? · #(\d{1,15}) (.+), (\d{4}-\d{2}-\d{2}T\d{2}:\d{2}Z)(?:, reply to #\d+)?(?: · excerpt)?$/;
const COUNTED = /^(\d{1,15}) messages? match(?:es)? in all: /;
const NOT_EMBEDDED = / not yet embedded for semantic search/;

interface Found { readonly room: string; readonly own: boolean; readonly seq: number; readonly who: string; readonly time: string; readonly lines: string[] }

function hitOf(found: Found): RecallHit {
  const where = `message #${found.seq} of room ${found.room}`;
  const excerpt = found.lines.length === 0 ? null : found.lines.join('\n');
  // The tool reads the room this session is attached to, and no other.
  if (!found.own) return { what: `${where}, which only a session attached to that room can read whole: ${found.who}, ${found.time}`, excerpt, read: null };
  return { what: `${where} (this session's room): ${found.who}, ${found.time}`, excerpt, read: { tool: BLABBER_TOOL, args: { action: 'read', before: found.seq + 1, limit: 1 } } };
}

function read(text: string, query: SourceQuery): SourceReading {
  const lines = text.split('\n');
  const head = HEAD.exec(lines[0]);
  if (head === null) return { kind: 'unreadable' };
  const [, marker, count, mode] = head;
  // A chosen mode is answered in that mode or not read at all.
  if (query.mode !== OWN_DEFAULT && mode !== query.mode) return { kind: 'unreadable' };
  const own = `[blabber ${marker}] `, body = `${marker}| `;
  const found: Found[] = [];
  let total: number | null = null, partial: string | null = null;
  for (const line of lines.slice(1)) {
    if (line.startsWith(body)) {
      const current = found.at(-1);
      if (current === undefined) return { kind: 'unreadable' };
      current.lines.push(line.slice(body.length));
      continue;
    }
    if (!line.startsWith(own)) return { kind: 'unreadable' };
    const said = line.slice(own.length);
    if (said.startsWith('rank ')) {
      const header = HEADER.exec(said);
      if (header === null) return { kind: 'unreadable' };
      found.push({ room: header[1], own: header[2] !== undefined, seq: Number(header[3]), who: header[4], time: header[5], lines: [] });
      continue;
    }
    const counted = COUNTED.exec(said);
    if (counted !== null) total = Number(counted[1]);
    else if (NOT_EMBEDDED.test(said)) partial = said;
  }
  if (found.length !== Number(count)) return { kind: 'unreadable' };
  return { kind: 'hits', hits: found.map(hitOf), total, partial, mode };
}

export const BLABBER: RecallSource = {
  id: 'blabber',
  title: 'Blabber',
  holds: 'Blabber: the messages of the chat rooms of which the account of this session is a member',
  place: 'remote',
  tools: [BLABBER_TOOL],
  offered: 'the Blabber extension offers it while this session is attached to a room (/blabber enable <room>)',
  abilities: { modes: { lexical: 'lexical', semantic: 'semantic', hybrid: 'hybrid', literal: null }, project: false, dates: false, longestQuery: BLABBER_LONGEST_QUERY },
  ownMode: OWN_DEFAULT,
  plan: query => ({
    kind: 'call',
    call: { tool: BLABBER_TOOL, args: { action: 'search', query: query.query, ...(query.mode === OWN_DEFAULT ? {} : { mode: query.mode }), limit: query.limit } },
    searched: 'the messages of every room of which the account of this session is a member, archived rooms left out',
  }),
  read: (outcome, query) => outcome.isError ? { kind: 'failed', reason: errorReason(outcome.text) } : read(outcome.text, query),
};
